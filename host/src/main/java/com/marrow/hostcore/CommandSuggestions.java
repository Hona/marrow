package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;

/**
 * Bounded, mod-slot-isolated cache of dynamic command-argument tab-completion words set via
 * {@code Core.command_suggestions_set} ({@code OP_CORE_COMMAND_SUGGESTIONS_SET = 0x002A}).
 *
 * <p>Brigadier suggestion providers read immutable snapshots directly from this table via
 * {@link #resolve} with zero native or mod calls per keystroke. Entries are keyed by
 * {@code (side, ownerMod, command, argument, playerId)} and additionally track the owning runtime
 * mod slot so one mod can never overwrite or spoof another mod's or vanilla's completions.
 *
 * <p>Locking: every mutable operation and lookup synchronizes on {@code this} as a strict leaf
 * lock. External callbacks (such as the online-player predicate in {@link #handleSyncCall}) are
 * always invoked outside the monitor, keeping lock order strictly
 * {@code mrt_state_lock -> CommandSuggestions.this}.
 */
public final class CommandSuggestions {
    /** Inclusive start of the reserved {@code CFG_HOST_SYNC_CALL} sub-range (inside {@code 800..899}). */
    public static final int SUGGEST_SYNC_OP_BASE = 805;
    /** Inclusive end of the reserved {@code CFG_HOST_SYNC_CALL} sub-range (inside {@code 800..899}). */
    public static final int SUGGEST_SYNC_OP_END = 809;
    /** Store or clear one suggestion override (28-byte LE header + UTF-8 fields -> 1-byte bool). */
    public static final int SYNC_OP_CMD_SUGGEST_SET = 805;
    /** Clear all suggestion overrides (both sides) for one mod slot: {@code slot:u32}. */
    public static final int SYNC_OP_CMD_SUGGEST_CLEAR_SLOT = 806;
    /** Clear all suggestion overrides across all mod slots and sides: empty request. */
    public static final int SYNC_OP_CMD_SUGGEST_CLEAR_ALL = 807;
    /** Clear all server-side suggestion overrides across all mod slots: empty request. */
    public static final int SYNC_OP_CMD_SUGGEST_CLEAR_SERVER = 808;

    /** Fixed little-endian header byte length for {@link #SYNC_OP_CMD_SUGGEST_SET}. */
    public static final int SET_REQ_HDR_BYTES = 28;
    /** Maximum mod slot count (matches runtime {@code MAX_MOD_SLOTS}). */
    public static final int MAX_MOD_SLOTS = 1024;
    /** Maximum suggestion words per entry (matches {@link CommandTreeCodec#MAX_SUGGESTIONS}). */
    public static final int MAX_WORDS = CommandTreeCodec.MAX_SUGGESTIONS;
    /** Maximum UTF-8 byte length of one suggestion word (matches {@link CommandTreeCodec#MAX_STR_BYTES}). */
    public static final int MAX_WORD_BYTES = CommandTreeCodec.MAX_STR_BYTES;
    /** Maximum raw UTF-8 byte length of the newline-separated {@code words} payload ({@code 128 * 130}). */
    public static final int MAX_WORDS_BYTES = MAX_WORDS * (MAX_WORD_BYTES + 2);
    /** Maximum UTF-8 byte length of {@code command} (root or space-separated ancestor path). */
    public static final int MAX_COMMAND_BYTES = 512;
    /** Maximum space-separated segments in {@code command} ({@link CommandTreeCodec#MAX_DEPTH} - 1). */
    public static final int MAX_COMMAND_SEGMENTS = CommandTreeCodec.MAX_DEPTH - 1;
    /** Maximum UTF-8 byte length of {@code argument}. */
    public static final int MAX_ARG_BYTES = CommandTreeCodec.MAX_STR_BYTES;
    /** Maximum UTF-8 byte length of {@code ownerMod}. */
    public static final int MAX_OWNER_BYTES = CommandTreeCodec.MAX_STR_BYTES;
    /** Maximum cached entries per mod slot. */
    public static final int MAX_ENTRIES_PER_SLOT = 512;
    /** Maximum cached entries across all mod slots. */
    public static final int MAX_ENTRIES_TOTAL = 4096;
    /** Maximum cached UTF-8 word bytes per mod slot (1 MiB). */
    public static final int MAX_BYTES_PER_SLOT = 1_048_576;
    /** Maximum cached UTF-8 word bytes across all mod slots (8 MiB). */
    public static final int MAX_BYTES_TOTAL = 8_388_608;

    private record Key(int side, String ownerMod, String command, String argument, int playerId) {}

    private record Entry(int slot, List<String> words, int wordBytes) {}

    /** Validated result of {@link #parseWords(byte[], int, int)}. */
    public record ParsedWords(List<String> words, int wordBytes) {}

    private final Map<Key, Entry> entries = new HashMap<>();
    private final int[] slotEntries = new int[MAX_MOD_SLOTS];
    private final int[] slotBytes = new int[MAX_MOD_SLOTS];
    private int totalBytes;
    private Map<String, String> serverRootOwners = Map.of();
    private Map<String, String> clientRootOwners = Map.of();

    /** Returns {@code true} when {@code op} belongs to {@link CommandSuggestions}. */
    public static boolean isSuggestSyncOp(int op) {
        return op >= SYNC_OP_CMD_SUGGEST_SET && op <= SYNC_OP_CMD_SUGGEST_CLEAR_SERVER;
    }

    /**
     * Returns {@code true} when {@code command} is a valid canonical root command name or
     * single-space-separated ancestor path (no leading {@code '/'}, no empty segments, at most
     * {@link #MAX_COMMAND_SEGMENTS} valid tokens, total length {@code <= MAX_COMMAND_BYTES}, and a
     * non-reserved root).
     */
    public static boolean isValidCommandPath(String command) {
        if (command == null || command.isEmpty() || command.length() > MAX_COMMAND_BYTES) {
            return false;
        }
        int segs = 0;
        int start = 0;
        int n = command.length();
        for (int i = 0; i <= n; i++) {
            if (i == n || command.charAt(i) == ' ') {
                int len = i - start;
                if (len == 0 || len > MAX_ARG_BYTES) {
                    return false;
                }
                String seg = command.substring(start, i);
                if (!CommandTreeCodec.isValidToken(seg)) {
                    return false;
                }
                if (segs == 0 && CommandTreeCodec.isReservedRoot(seg)) {
                    return false;
                }
                segs++;
                if (segs > MAX_COMMAND_SEGMENTS) {
                    return false;
                }
                start = i + 1;
            }
        }
        return true;
    }

    /** Returns the leading root segment of {@code command} (up to the first space). */
    public static String rootOf(String command) {
        if (command == null || command.isEmpty()) {
            return "";
        }
        int sp = command.indexOf(' ');
        return sp < 0 ? command : command.substring(0, sp);
    }

    /**
     * Strictly parses and validates a newline-separated UTF-8 {@code words} slice. Splits on
     * {@code '\n'}, strips a single trailing {@code '\r'} per line, skips empty lines, and rejects
     * invalid UTF-8, C0/DEL/C1 control characters (including embedded {@code '\r'}), words over
     * {@link #MAX_WORD_BYTES} UTF-8 bytes, payloads over {@link #MAX_WORDS_BYTES} bytes, or more
     * than {@link #MAX_WORDS} non-empty lines. Returns {@code null} when invalid.
     */
    public static ParsedWords parseWords(byte[] raw, int offset, int length) {
        if (length < 0 || length > MAX_WORDS_BYTES) {
            return null;
        }
        if (length == 0) {
            return new ParsedWords(List.of(), 0);
        }
        if (raw == null || offset < 0 || offset > raw.length - length) {
            return null;
        }
        int limit = offset + length;
        int start = offset;
        int wordBytes = 0;
        List<String> out = new ArrayList<>();
        CharsetDecoder decoder = null;
        for (int i = offset; i <= limit; i++) {
            if (i == limit || raw[i] == (byte) '\n') {
                int end = (i > start && raw[i - 1] == (byte) '\r') ? i - 1 : i;
                int lineLen = end - start;
                if (lineLen > 0) {
                    if (lineLen > MAX_WORD_BYTES || out.size() >= MAX_WORDS) {
                        return null;
                    }
                    if (hasControlBytes(raw, start, end)) {
                        return null;
                    }
                    if (decoder == null) {
                        decoder = newStrictUtf8Decoder();
                    } else {
                        decoder.reset();
                    }
                    String word = decodeStrictUtf8(decoder, raw, start, lineLen);
                    if (word == null) {
                        return null;
                    }
                    out.add(word);
                    wordBytes += lineLen;
                }
                start = i + 1;
            }
        }
        return new ParsedWords(out.isEmpty() ? List.of() : List.copyOf(out), wordBytes);
    }

    /**
     * Records the registered canonical-root ownership map for {@code side} (mapping each root to
     * its winning {@code ownerMod}, or {@code ""} when rejected due to a conflict with vanilla or
     * an earlier command). Prunes any cached entries on {@code side} whose root belongs to a
     * different owner or was marked conflicted.
     */
    public synchronized void setRegisteredRoots(int side, Map<String, String> rootOwners) {
        if (side != CommandTreeCodec.SIDE_CLIENT && side != CommandTreeCodec.SIDE_SERVER) {
            return;
        }
        Map<String, String> copy = (rootOwners == null || rootOwners.isEmpty())
            ? Map.of()
            : Map.copyOf(rootOwners);
        if (side == CommandTreeCodec.SIDE_SERVER) {
            this.serverRootOwners = copy;
        } else {
            this.clientRootOwners = copy;
        }
        if (copy.isEmpty() || entries.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Key, Entry> me = it.next();
            Key k = me.getKey();
            if (k.side() != side) {
                continue;
            }
            String reg = copy.get(rootOf(k.command()));
            if (reg != null && !reg.equals(k.ownerMod())) {
                removeAccounting(me.getValue());
                it.remove();
            }
        }
    }

    /** Stores or clears a suggestion override from a newline-separated UTF-8 byte slice. */
    public boolean set(
        int slot,
        int side,
        String ownerMod,
        String command,
        String argument,
        int playerId,
        byte[] wordsUtf8,
        int wordsOff,
        int wordsLen
    ) {
        ParsedWords parsed = parseWords(wordsUtf8, wordsOff, wordsLen);
        if (parsed == null) {
            return false;
        }
        return setParsed(slot, side, ownerMod, command, argument, playerId, parsed);
    }

    /** Stores or clears a suggestion override from a newline-separated {@link String}. */
    public boolean set(
        int slot,
        int side,
        String ownerMod,
        String command,
        String argument,
        int playerId,
        String words
    ) {
        if (words == null) {
            return false;
        }
        byte[] raw = words.getBytes(StandardCharsets.UTF_8);
        return set(slot, side, ownerMod, command, argument, playerId, raw, 0, raw.length);
    }

    private synchronized boolean setParsed(
        int slot,
        int side,
        String ownerMod,
        String command,
        String argument,
        int playerId,
        ParsedWords parsed
    ) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return false;
        }
        if (side != CommandTreeCodec.SIDE_CLIENT && side != CommandTreeCodec.SIDE_SERVER) {
            return false;
        }
        if (side == CommandTreeCodec.SIDE_CLIENT && playerId != 0) {
            return false;
        }
        if (!isValidOwner(ownerMod) || !isValidCommandPath(command) || !CommandTreeCodec.isValidToken(argument)) {
            return false;
        }
        Map<String, String> owners = side == CommandTreeCodec.SIDE_SERVER ? serverRootOwners : clientRootOwners;
        String regOwner = owners.get(rootOf(command));
        if (regOwner != null && !regOwner.equals(ownerMod)) {
            return false;
        }
        Key key = new Key(side, ownerMod, command, argument, playerId);
        Entry prev = entries.get(key);
        if (prev != null && prev.slot() != slot) {
            return false;
        }
        if (parsed.words().isEmpty()) {
            if (prev != null) {
                entries.remove(key);
                removeAccounting(prev);
            }
            return true;
        }
        int addEntries = prev == null ? 1 : 0;
        int prevBytes = prev == null ? 0 : prev.wordBytes();
        int newBytes = parsed.wordBytes();
        if (slotEntries[slot] + addEntries > MAX_ENTRIES_PER_SLOT) {
            return false;
        }
        if (entries.size() + addEntries > MAX_ENTRIES_TOTAL) {
            return false;
        }
        if ((long) slotBytes[slot] - prevBytes + newBytes > MAX_BYTES_PER_SLOT) {
            return false;
        }
        if ((long) totalBytes - prevBytes + newBytes > MAX_BYTES_TOTAL) {
            return false;
        }
        entries.put(key, new Entry(slot, parsed.words(), newBytes));
        slotEntries[slot] += addEntries;
        slotBytes[slot] = slotBytes[slot] - prevBytes + newBytes;
        totalBytes = totalBytes - prevBytes + newBytes;
        return true;
    }

    /**
     * Resolves the effective immutable dynamic suggestion list for a registered Brigadier argument
     * node, or {@code null} when no dynamic override is set.
     *
     * <p>Precedence: {@code (parentPath, playerId)}, {@code (parentPath, 0)},
     * {@code (canonicalRoot, playerId)}, {@code (canonicalRoot, 0)}.
     */
    public synchronized List<String> resolve(
        int side,
        String ownerMod,
        String canonicalRoot,
        String parentPath,
        String argument,
        int playerId
    ) {
        if (entries.isEmpty() || ownerMod == null || ownerMod.isEmpty() || argument == null) {
            return null;
        }
        int pid = side == CommandTreeCodec.SIDE_CLIENT ? 0 : playerId;
        if (parentPath != null && !parentPath.isEmpty()) {
            if (pid != 0) {
                Entry e = entries.get(new Key(side, ownerMod, parentPath, argument, pid));
                if (e != null) {
                    return e.words();
                }
            }
            Entry e = entries.get(new Key(side, ownerMod, parentPath, argument, 0));
            if (e != null) {
                return e.words();
            }
        }
        if (canonicalRoot != null && !canonicalRoot.isEmpty() && !canonicalRoot.equals(parentPath)) {
            if (pid != 0) {
                Entry e = entries.get(new Key(side, ownerMod, canonicalRoot, argument, pid));
                if (e != null) {
                    return e.words();
                }
            }
            Entry e = entries.get(new Key(side, ownerMod, canonicalRoot, argument, 0));
            if (e != null) {
                return e.words();
            }
        }
        return null;
    }

    /** Clears all cached entries (both sides) owned by {@code slot}. */
    public synchronized void clearSlot(int slot) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || slotEntries[slot] == 0) {
            return;
        }
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Entry e = it.next().getValue();
            if (e.slot() == slot) {
                removeAccounting(e);
                it.remove();
            }
        }
    }

    /** Clears all server-side per-player overrides for {@code playerId} ({@code 0} is ignored). */
    public synchronized void clearPlayer(int playerId) {
        if (playerId == 0 || entries.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Key, Entry> me = it.next();
            Key k = me.getKey();
            if (k.side() == CommandTreeCodec.SIDE_SERVER && k.playerId() == playerId) {
                removeAccounting(me.getValue());
                it.remove();
            }
        }
    }

    /** Moves server-side per-player overrides if a respawning player's entity ID changes. */
    public synchronized void migratePlayer(int oldPlayerId, int newPlayerId) {
        if (oldPlayerId == 0 || newPlayerId == 0 || oldPlayerId == newPlayerId || entries.isEmpty()) {
            return;
        }
        List<Map.Entry<Key, Entry>> moved = null;
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Key, Entry> me = it.next();
            Key k = me.getKey();
            if (k.side() == CommandTreeCodec.SIDE_SERVER && k.playerId() == oldPlayerId) {
                if (moved == null) {
                    moved = new ArrayList<>();
                }
                moved.add(Map.entry(k, me.getValue()));
                it.remove();
            }
        }
        if (moved == null) {
            return;
        }
        for (Map.Entry<Key, Entry> me : moved) {
            Key k = me.getKey();
            Entry e = me.getValue();
            Key nk = new Key(k.side(), k.ownerMod(), k.command(), k.argument(), newPlayerId);
            Entry existing = entries.put(nk, e);
            if (existing != null) {
                removeAccounting(existing);
            }
        }
    }

    /** Clears all cached entries for {@code side} ({@code SIDE_CLIENT} or {@code SIDE_SERVER}). */
    public synchronized void clearSide(int side) {
        if (entries.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Key, Entry> me = it.next();
            if (me.getKey().side() == side) {
                removeAccounting(me.getValue());
                it.remove();
            }
        }
    }

    /** Clears all cached entries and registered-root ownership maps across both sides. */
    public synchronized void clearAll() {
        entries.clear();
        Arrays.fill(slotEntries, 0);
        Arrays.fill(slotBytes, 0);
        totalBytes = 0;
        serverRootOwners = Map.of();
        clientRootOwners = Map.of();
    }

    /** Returns the total number of cached entries across all slots and sides. */
    public synchronized int size() {
        return entries.size();
    }

    /** Returns the total cached UTF-8 word bytes across all slots and sides. */
    public synchronized int totalBytes() {
        return totalBytes;
    }

    /** Returns the number of cached entries owned by {@code slot}. */
    public synchronized int slotSize(int slot) {
        return (slot < 0 || slot >= MAX_MOD_SLOTS) ? 0 : slotEntries[slot];
    }

    /**
     * Dispatches a {@code CFG_HOST_SYNC_CALL} in {@code 805..808}.
     *
     * <p>Clear ops are always accepted (even when the server is stopping or offline) so runtime
     * teardown and quarantine clears never stall. {@code isPlayerOnline} is invoked outside this
     * instance's monitor and only for non-empty server-side overrides with {@code playerId != 0}.
     */
    public int handleSyncCall(
        boolean canAccessServer,
        boolean canAccessClient,
        IntPredicate isPlayerOnline,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (inLen < 0 || outCap < 0) {
            return -1;
        }
        if (inLen > 0 && (in == null || in.length < inLen)) {
            return -1;
        }
        if (outCap > 0 && (out == null || out.length < outCap)) {
            return -1;
        }
        switch (op) {
            case SYNC_OP_CMD_SUGGEST_CLEAR_ALL -> {
                if (inLen != 0) {
                    return -1;
                }
                clearAll();
                return 0;
            }
            case SYNC_OP_CMD_SUGGEST_CLEAR_SERVER -> {
                if (inLen != 0) {
                    return -1;
                }
                clearSide(CommandTreeCodec.SIDE_SERVER);
                return 0;
            }
            case SYNC_OP_CMD_SUGGEST_CLEAR_SLOT -> {
                if (inLen != 4) {
                    return -1;
                }
                int slot = PublishedSlotTable.getLe32(in, 0);
                if (slot < 0 || slot >= MAX_MOD_SLOTS) {
                    return -1;
                }
                clearSlot(slot);
                return 0;
            }
            case SYNC_OP_CMD_SUGGEST_SET -> {
                if (inLen < SET_REQ_HDR_BYTES || outCap < 1) {
                    return -1;
                }
                int slot = PublishedSlotTable.getLe32(in, 0);
                int side = PublishedSlotTable.getLe32(in, 4);
                int playerId = PublishedSlotTable.getLe32(in, 8);
                int ownerLen = PublishedSlotTable.getLe32(in, 12);
                int cmdLen = PublishedSlotTable.getLe32(in, 16);
                int argLen = PublishedSlotTable.getLe32(in, 20);
                int wordsLen = PublishedSlotTable.getLe32(in, 24);
                if (slot < 0 || slot >= MAX_MOD_SLOTS
                    || (side != CommandTreeCodec.SIDE_CLIENT && side != CommandTreeCodec.SIDE_SERVER)
                    || ownerLen <= 0 || ownerLen > MAX_OWNER_BYTES
                    || cmdLen <= 0 || cmdLen > MAX_COMMAND_BYTES
                    || argLen <= 0 || argLen > MAX_ARG_BYTES
                    || wordsLen < 0 || wordsLen > MAX_WORDS_BYTES) {
                    return -1;
                }
                long expected = (long) SET_REQ_HDR_BYTES + ownerLen + cmdLen + argLen + wordsLen;
                if (expected != inLen) {
                    return -1;
                }
                if ((side == CommandTreeCodec.SIDE_SERVER && !canAccessServer)
                    || (side == CommandTreeCodec.SIDE_CLIENT && !canAccessClient)) {
                    out[0] = 0;
                    return 1;
                }
                int off = SET_REQ_HDR_BYTES;
                CharsetDecoder dec = newStrictUtf8Decoder();
                String owner = decodeStrictUtf8(dec, in, off, ownerLen);
                off += ownerLen;
                dec.reset();
                String command = decodeStrictUtf8(dec, in, off, cmdLen);
                off += cmdLen;
                dec.reset();
                String argument = decodeStrictUtf8(dec, in, off, argLen);
                off += argLen;
                if (owner == null || command == null || argument == null) {
                    out[0] = 0;
                    return 1;
                }
                ParsedWords parsed = parseWords(in, off, wordsLen);
                if (parsed == null) {
                    out[0] = 0;
                    return 1;
                }
                if (side == CommandTreeCodec.SIDE_SERVER && playerId != 0 && !parsed.words().isEmpty()
                    && isPlayerOnline != null && !isPlayerOnline.test(playerId)) {
                    out[0] = 0;
                    return 1;
                }
                boolean ok = setParsed(slot, side, owner, command, argument, playerId, parsed);
                out[0] = ok ? (byte) 1 : (byte) 0;
                return 1;
            }
            default -> {
                return -1;
            }
        }
    }

    private void removeAccounting(Entry e) {
        int s = e.slot();
        if (s >= 0 && s < MAX_MOD_SLOTS) {
            slotEntries[s]--;
            slotBytes[s] -= e.wordBytes();
        }
        totalBytes -= e.wordBytes();
    }

    private static boolean isValidOwner(String ownerMod) {
        if (ownerMod == null || ownerMod.isEmpty()) {
            return false;
        }
        byte[] b = ownerMod.getBytes(StandardCharsets.UTF_8);
        return b.length <= MAX_OWNER_BYTES && !hasControlBytes(b, 0, b.length);
    }

    private static boolean hasControlBytes(byte[] raw, int start, int end) {
        for (int i = start; i < end; i++) {
            int c = raw[i] & 0xFF;
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
            if (c == 0xC2 && i + 1 < end) {
                int next = raw[i + 1] & 0xFF;
                if (next >= 0x80 && next <= 0x9F) {
                    return true;
                }
            }
        }
        return false;
    }

    private static CharsetDecoder newStrictUtf8Decoder() {
        return StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
    }

    private static String decodeStrictUtf8(CharsetDecoder decoder, byte[] raw, int offset, int length) {
        try {
            return decoder.decode(ByteBuffer.wrap(raw, offset, length)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }
}
