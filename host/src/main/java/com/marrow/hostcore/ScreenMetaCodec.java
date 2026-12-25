package com.marrow.hostcore;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java binary codecs and strict validators for PR 2 screen-lifecycle and mod-update bridges:
 * {@code MSL1} (64-byte {@code HOOK_SCREEN_LIFECYCLE} mailbox), {@code MSA1} (native-to-JVM screen
 * actions), {@code MSN1} (JVM-to-native menu-button click and server screen notifications),
 * {@code MSC1} (server screens on the network), and {@code MUP1} (host-mediated cached mod update
 * index).
 */
public final class ScreenMetaCodec {
    public static final int MSL1_MAGIC = 0x314C_534D; // "MSL1"
    public static final int MSL1_MAILBOX_BYTES = 64;
    public static final int MSL1_OFF_REPLACE_ID = 44;
    public static final int MSL1_OFF_REPLACE_FLAGS = 48;
    public static final int MSL1_OFF_REPLACE_OWNER = 52;

    public static final int EVENT_OPEN_PRE = 1;
    public static final int EVENT_INIT_POST = 2;
    public static final int EVENT_OPEN_CONFIG = 3;
    public static final int EVENT_CLOSE = 4;
    public static final int EVENT_RECIPE_BOOK_TOGGLE = 5;

    public static final int KIND_OTHER = 0;
    public static final int KIND_TITLE = 1;
    public static final int KIND_PAUSE = 2;
    public static final int KIND_OPTIONS = 3;
    public static final int KIND_CONTROLS = 4;
    public static final int KIND_KEY_BINDS = 5;
    public static final int KIND_VIDEO_SETTINGS = 6;
    public static final int KIND_ADVANCEMENTS = 7;
    public static final int KIND_SELECT_WORLD = 8;
    public static final int KIND_MULTIPLAYER = 9;
    public static final int KIND_LANGUAGE = 10;
    public static final int KIND_PACK_SELECTION = 11;
    public static final int KIND_CREDITS = 12;
    public static final int KIND_MARROW = 13;
    public static final int KIND_CREATE_WORLD = 14;

    public static final int EV_HAS_PARENT = 1 << 0;
    public static final int EV_IN_WORLD = 1 << 1;
    public static final int EV_PAUSES = 1 << 2;
    public static final int EV_EXACT_CLASS = 1 << 3;
    public static final int EV_RECIPE_BOOK_OPEN = 1 << 4;

    public static final int SCREEN_FLAG_ALLOW_OVER_MENU = 1 << 0;
    public static final int SCREEN_FLAG_PAUSE = 1 << 1;
    public static final int SCREEN_FLAG_MENU_BG = 1 << 2;
    public static final int SCREEN_FLAG_NO_OVERLAYS = 1 << 3;
    public static final int SCREEN_FLAG_VALID_MASK =
        SCREEN_FLAG_ALLOW_OVER_MENU | SCREEN_FLAG_PAUSE | SCREEN_FLAG_MENU_BG | SCREEN_FLAG_NO_OVERLAYS;

    public static final int REPLACE_RETURN_TO_PARENT = 1 << 0;
    public static final int REPLACE_PAUSE = 1 << 1;
    public static final int REPLACE_MENU_BG = 1 << 2;
    public static final int REPLACE_NO_OVERLAYS = 1 << 3;
    public static final int REPLACE_VALID_MASK =
        REPLACE_RETURN_TO_PARENT | REPLACE_PAUSE | REPLACE_MENU_BG | REPLACE_NO_OVERLAYS;

    public static final int MSA1_MAGIC = 0x3141_534D; // "MSA1"
    public static final int MSA1_VERSION = 1;
    public static final int MSA1_HEADER_BYTES = 12;
    public static final int MSA1_MAX_RECORD_BYTES = 4096;

    public static final int ACT_SET_MENU_BUTTON = 1;
    public static final int ACT_CLEAR_MENU_BUTTON = 2;
    public static final int ACT_CLEAR_SLOT_MENU = 3;
    public static final int ACT_CLEAR_ALL_MENU = 4;
    public static final int ACT_SET_TITLE_SUFFIX = 5;
    public static final int ACT_CONFIRM_OPEN_URL = 6;
    public static final int ACT_OPEN_KNOWN_FOLDER = 7;
    public static final int ACT_OPEN_VANILLA_SCREEN = 8;
    public static final int ACT_SET_ACCEPT_MOD_DROP = 9;
    public static final int ACT_REQUEST_CURSOR = 10;

    public static final int TARGET_TITLE = 0;
    public static final int TARGET_PAUSE = 1;
    public static final int TARGET_CREATE_WORLD_MORE = 2;

    public static final int PLACE_ICON_ROW = 0;
    public static final int PLACE_FULL_ROW_AFTER_ICONS = 1;
    public static final int PLACE_CLASSIC_SHIFT_AFTER_KEY = 2;
    public static final int PLACE_REPLACE_BY_KEY = 3;
    public static final int PLACE_SPLIT_RIGHT_OF_KEY = 4;

    public static final int FOLDER_MODS = 0;
    public static final int FOLDER_CONFIG = 1;
    public static final int FOLDER_RESOURCEPACKS = 2;
    public static final int FOLDER_SHADERPACKS = 3;
    public static final int FOLDER_SCREENSHOTS = 4;
    public static final int FOLDER_MOD_EXPORTS = 5;
    public static final int FOLDER_MOD_CONFIG = 6;

    public static final int VANILLA_OPTIONS = 0;
    public static final int VANILLA_CREDITS = 1;
    public static final int VANILLA_KEY_BINDS = 2;
    public static final int VANILLA_INVENTORY = 3;
    public static final int VANILLA_CREATIVE_OR_INVENTORY = 4;
    public static final int VANILLA_RETURN_PARENT = 5;
    public static final int VANILLA_CONTROLS = 6;

    public static final int CURSOR_DEFAULT = 0;
    public static final int CURSOR_POINTING_HAND = 1;
    public static final int CURSOR_NOT_ALLOWED = 2;
    public static final int CURSOR_IBEAM = 3;
    public static final int CURSOR_CROSSHAIR = 4;
    public static final int CURSOR_RESIZE_NS = 5;
    public static final int CURSOR_RESIZE_EW = 6;
    public static final int CURSOR_RESIZE_ALL = 7;

    public static final int MSN1_MAGIC = 0x314E_534D; // "MSN1"
    public static final int MSN1_VERSION = 1;
    public static final int MSN1_MENU_BUTTON_CLICK = 1;
    public static final int MSN1_CLICK_BYTES = 20;
    public static final int MSN1_SERVER_SCREEN = 2;
    public static final int MSN1_SCREEN_BYTES = 32;

    public static final int MSC1_MAGIC = 0x3143_534D; // "MSC1"
    public static final int MSC1_VERSION = 2;
    public static final int MSC1_FRAME_BYTES = 36;
    /** First screen ID reserved for built-in runtime screens (never opened by a remote server). */
    public static final int BUILTIN_SCREEN_MIN = 0xFF00;

    public static final int MUP1_MAGIC = 0x3150_554D; // "MUP1"
    public static final int MUP1_VERSION = 1;
    public static final int MUP1_HEADER_BYTES = 12;
    public static final int MUP1_MAX_BYTES = 1_048_576;
    public static final int MUP1_MAX_ENTRIES = 2048;

    public static final int CHANNEL_ALPHA = 0;
    public static final int CHANNEL_BETA = 1;
    public static final int CHANNEL_RELEASE = 2;

    public static final int MAX_MENU_STR_BYTES = 256;
    public static final int MAX_TITLE_SUFFIX_BYTES = 128;
    public static final int MAX_URL_BYTES = 2048;

    private ScreenMetaCodec() {}

    /** Result of a synchronous {@code HOOK_SCREEN_LIFECYCLE} dispatch. */
    public record LifecycleResult(int outFlags, int replaceScreenId, int replaceFlags, int replaceOwnerSlot) {
        public static final LifecycleResult NONE = new LifecycleResult(0, 0, 0, -1);

        public boolean replaced() {
            return replaceScreenId > 0 && replaceScreenId < 0xFF00;
        }
    }

    /** Decoded retained vanilla menu button specification. */
    public record MenuButton(
        int ownerSlot,
        long idHash,
        int target,
        int placement,
        boolean showBadge,
        int openScreenId,
        int actionId,
        String anchorKey,
        String label,
        String tooltip,
        String spriteEnabled,
        String spriteDisabled,
        String spriteFocused
    ) {}

    /** Decoded {@code MSA1} action record. */
    public record ScreenAction(
        int kind,
        int ownerSlot,
        long idHash,
        int byteArg,
        String text,
        MenuButton button
    ) {}

    /** One cached mod update entry for {@code MUP1} encoding. */
    public record UpdateEntry(
        String modId,
        boolean available,
        int channel,
        String version,
        String sourceName,
        String downloadUrl
    ) {}

    public static boolean isValidEventKind(int kind) {
        return kind >= EVENT_OPEN_PRE && kind <= EVENT_RECIPE_BOOK_TOGGLE;
    }

    /** Encodes the 64-byte {@code MSL1} mailbox (leaving bytes {@code 44..64} zeroed for native reply). */
    public static boolean encodeLifecycleMailbox(
        byte[] dst,
        int kind,
        int screenKind,
        int flags,
        int width,
        int height,
        long classHash,
        long parentClassHash,
        long targetModHash
    ) {
        if (dst == null || dst.length < MSL1_MAILBOX_BYTES || !isValidEventKind(kind)) {
            return false;
        }
        java.util.Arrays.fill(dst, 0, MSL1_MAILBOX_BYTES, (byte) 0);
        ByteBuffer bb = ByteBuffer.wrap(dst, 0, MSL1_MAILBOX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, MSL1_MAGIC);
        bb.putInt(4, kind);
        bb.putInt(8, screenKind);
        bb.putInt(12, flags);
        bb.putShort(16, (short) Math.max(0, Math.min(0xFFFF, width)));
        bb.putShort(18, (short) Math.max(0, Math.min(0xFFFF, height)));
        bb.putLong(20, classHash);
        bb.putLong(28, parentClassHash);
        bb.putLong(36, targetModHash);
        return true;
    }

    /** Encodes a 20-byte {@code MSN1_MENU_BUTTON_CLICK} record. */
    public static byte[] encodeMenuButtonClick(int ownerSlot, int actionId, int openScreenId, int flags) {
        byte[] out = new byte[MSN1_CLICK_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, MSN1_MAGIC);
        bb.putShort(4, (short) MSN1_VERSION);
        bb.putShort(6, (short) MSN1_MENU_BUTTON_CLICK);
        bb.putInt(8, ownerSlot);
        bb.putInt(12, actionId);
        bb.putShort(16, (short) (openScreenId & 0xFFFF));
        bb.putShort(18, (short) (flags & 0xFFFF));
        return out;
    }

    /** Encodes a 32-byte {@code MSN1_SERVER_SCREEN} record carrying {@code ownerModHash}. */
    public static byte[] encodeServerScreen(ScreenFrame f) {
        byte[] out = new byte[MSN1_SCREEN_BYTES];
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(MSN1_MAGIC)
            .putShort((short) MSN1_VERSION)
            .putShort((short) MSN1_SERVER_SCREEN)
            .putShort((short) (f.open() ? 1 : 0))
            .putShort((short) f.screenId())
            .putInt(f.dim())
            .putLong(f.pos64())
            .putLong(f.open() ? f.ownerModHash() : 0L);
        return out;
    }

    /**
     * One {@code MSC1} v2 frame on {@link PackSyncCodec#CHANNEL_SCREEN}. The server sends it to open or
     * close a mod screen, tagging opens with {@code ownerModHash = xxh64(mod_id, 0)} so client ownership
     * does not depend on matching slot indices. The client sends it back with {@code open = false} and
     * {@code ownerModHash = 0} once the player has closed the screen that came with {@code token}, and
     * with token {@code 0} after joining to say that it can show mod screens.
     */
    public record ScreenFrame(boolean open, int token, int screenId, int dim, long pos64, long ownerModHash) {
        /** Encodes this frame into its fixed 36 bytes. */
        public byte[] encode() {
            byte[] out = new byte[MSC1_FRAME_BYTES];
            ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(MSC1_MAGIC)
                .putShort((short) MSC1_VERSION)
                .putShort((short) (open ? 1 : 0))
                .putInt(token)
                .putShort((short) screenId)
                .putShort((short) 0)
                .putInt(dim)
                .putLong(pos64)
                .putLong(ownerModHash);
            return out;
        }

        /** Strictly decodes one v2 frame, returning {@code null} on any malformed input. */
        public static ScreenFrame decode(byte[] buf) {
            if (buf == null || buf.length != MSC1_FRAME_BYTES) {
                return null;
            }
            ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            if (bb.getInt() != MSC1_MAGIC || (bb.getShort() & 0xFFFF) != MSC1_VERSION) {
                return null;
            }
            int flags = bb.getShort() & 0xFFFF;
            int token = bb.getInt();
            int screenId = bb.getShort() & 0xFFFF;
            int pad = bb.getShort() & 0xFFFF;
            int dim = bb.getInt();
            long pos64 = bb.getLong();
            long ownerModHash = bb.getLong();
            if (pad != 0 || flags > 1) {
                return null;
            }
            if (flags == 1) {
                // WorldWrite.open_screen accepts screenId == 0; 0xFF00+ are reserved built-in runtime screens.
                if (token == 0 || screenId >= BUILTIN_SCREEN_MIN) {
                    return null;
                }
            } else if (screenId != 0 || dim != 0 || pos64 != 0L || ownerModHash != 0L) {
                return null;
            }
            return new ScreenFrame(flags == 1, token, screenId, dim, pos64, ownerModHash);
        }
    }

    /** Strictly decodes one {@code MSA1} record, returning {@code null} on any malformed input. */
    public static ScreenAction decodeAction(byte[] buf, int len) {
        if (buf == null || len < MSA1_HEADER_BYTES || len > buf.length || len > MSA1_MAX_RECORD_BYTES) {
            return null;
        }
        ByteBuffer bb = ByteBuffer.wrap(buf, 0, len).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt() != MSA1_MAGIC || (bb.getShort() & 0xFFFF) != MSA1_VERSION) {
            return null;
        }
        int kind = bb.getShort() & 0xFFFF;
        int ownerSlot = bb.getInt();
        return switch (kind) {
            case ACT_SET_MENU_BUTTON -> {
                if (bb.remaining() < 44) yield null;
                long idHash = bb.getLong();
                int target = bb.get() & 0xFF;
                int placement = bb.get() & 0xFF;
                int badge = bb.get() & 0xFF;
                bb.get(); // pad0
                int openScreenId = bb.getShort() & 0xFFFF;
                bb.getShort(); // pad1
                int actionId = bb.getInt();
                if (idHash == 0L || badge > 1 || openScreenId >= 0xFF00) yield null;
                if (openScreenId == 0 && actionId == 0) yield null;
                if (!isValidTargetPlacement(target, placement)) yield null;
                String anchor = readStr(bb, MAX_MENU_STR_BYTES);
                String label = readStr(bb, MAX_MENU_STR_BYTES);
                String tooltip = readStr(bb, MAX_MENU_STR_BYTES);
                String spEn = readStr(bb, MAX_MENU_STR_BYTES);
                String spDis = readStr(bb, MAX_MENU_STR_BYTES);
                String spFoc = readStr(bb, MAX_MENU_STR_BYTES);
                if (anchor == null || label == null || tooltip == null
                    || spEn == null || spDis == null || spFoc == null || bb.hasRemaining()) {
                    yield null;
                }
                if ((placement == PLACE_CLASSIC_SHIFT_AFTER_KEY
                    || placement == PLACE_REPLACE_BY_KEY
                    || placement == PLACE_SPLIT_RIGHT_OF_KEY) && anchor.isEmpty()) {
                    yield null;
                }
                yield new ScreenAction(kind, ownerSlot, idHash, 0, "", new MenuButton(
                    ownerSlot, idHash, target, placement, badge != 0, openScreenId, actionId,
                    anchor, label, tooltip, spEn, spDis, spFoc));
            }
            case ACT_CLEAR_MENU_BUTTON -> {
                if (bb.remaining() != 8) yield null;
                yield new ScreenAction(kind, ownerSlot, bb.getLong(), 0, "", null);
            }
            case ACT_CLEAR_SLOT_MENU, ACT_CLEAR_ALL_MENU -> {
                if (bb.hasRemaining()) yield null;
                yield new ScreenAction(kind, ownerSlot, 0L, 0, "", null);
            }
            case ACT_SET_TITLE_SUFFIX -> {
                String s = readStr(bb, MAX_TITLE_SUFFIX_BYTES);
                if (s == null || bb.hasRemaining() || hasControlChars(s)) yield null;
                yield new ScreenAction(kind, ownerSlot, 0L, 0, s, null);
            }
            case ACT_CONFIRM_OPEN_URL -> {
                String u = readStr(bb, MAX_URL_BYTES);
                if (u == null || bb.hasRemaining() || parseSafeConfirmUri(u) == null) yield null;
                yield new ScreenAction(kind, ownerSlot, 0L, 0, u, null);
            }
            case ACT_OPEN_KNOWN_FOLDER -> {
                if (bb.remaining() < 4) yield null;
                int arg = bb.get() & 0xFF;
                bb.get();
                bb.getShort();
                if (arg == FOLDER_MOD_EXPORTS || arg == FOLDER_MOD_CONFIG) {
                    String modId = readStr(bb, ModExportWriter.MAX_MOD_ID_BYTES);
                    if (modId == null || bb.hasRemaining() || !ModExportWriter.isValidModId(modId)) yield null;
                    yield new ScreenAction(kind, ownerSlot, 0L, arg, modId, null);
                }
                if (bb.hasRemaining()) yield null;
                yield new ScreenAction(kind, ownerSlot, 0L, arg, "", null);
            }
            case ACT_OPEN_VANILLA_SCREEN, ACT_SET_ACCEPT_MOD_DROP, ACT_REQUEST_CURSOR -> {
                if (bb.remaining() != 4) yield null;
                int arg = bb.get() & 0xFF;
                yield new ScreenAction(kind, ownerSlot, 0L, arg, "", null);
            }
            default -> null;
        };
    }

    public static boolean isValidTargetPlacement(int target, int placement) {
        if (target == TARGET_TITLE) {
            return placement == PLACE_ICON_ROW
                || placement == PLACE_CLASSIC_SHIFT_AFTER_KEY
                || placement == PLACE_REPLACE_BY_KEY
                || placement == PLACE_SPLIT_RIGHT_OF_KEY;
        }
        if (target == TARGET_PAUSE || target == TARGET_CREATE_WORLD_MORE) {
            return placement == PLACE_ICON_ROW || placement == PLACE_FULL_ROW_AFTER_ICONS;
        }
        return false;
    }

    /**
     * Strictly parses a URL for {@code ConfirmLinkScreen}: allows only {@code https}, {@code http},
     * and {@code mailto}; rejects whitespace, control characters, backslashes, {@code http(s)}
     * userinfo {@code @}, and payloads over 2048 UTF-8 bytes.
     */
    public static URI parseSafeConfirmUri(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_URL_BYTES) {
            return null;
        }
        for (byte b : bytes) {
            int c = b & 0xFF;
            if (c <= 0x20 || c == 0x7F || c == '\\') {
                return null;
            }
        }
        final URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException e) {
            return null;
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            return null;
        }
        String lower = scheme.toLowerCase(Locale.ROOT);
        if ("https".equals(lower) || "http".equals(lower)) {
            if (uri.getRawUserInfo() != null) {
                return null;
            }
            String auth = uri.getRawAuthority();
            if (auth == null || auth.isEmpty() || auth.indexOf('@') >= 0) {
                return null;
            }
            String host = uri.getHost();
            return (host != null && !host.isEmpty()) ? uri : null;
        }
        if ("mailto".equals(lower)) {
            if (!uri.isOpaque()) {
                return null;
            }
            String ssp = uri.getRawSchemeSpecificPart();
            if (ssp == null || ssp.isEmpty() || ssp.startsWith("/")) {
                return null;
            }
            int q = ssp.indexOf('?');
            String addr = q >= 0 ? ssp.substring(0, q) : ssp;
            int at = addr.indexOf('@');
            if (at <= 0 || at != addr.lastIndexOf('@') || at + 1 >= addr.length()) {
                return null;
            }
            return uri;
        }
        return null;
    }

    /** Maps a {@code FOLDER_*} enum byte to its fixed subdirectory name under {@code gameDir}. */
    public static String knownFolderName(int kind) {
        return switch (kind) {
            case FOLDER_MODS -> "mods";
            case FOLDER_CONFIG -> "config";
            case FOLDER_RESOURCEPACKS -> "resourcepacks";
            case FOLDER_SHADERPACKS -> "shaderpacks";
            case FOLDER_SCREENSHOTS -> "screenshots";
            case FOLDER_MOD_EXPORTS -> ModExportWriter.EXPORTS_DIR_NAME;
            case FOLDER_MOD_CONFIG -> ModExportWriter.CONFIG_DIR_NAME;
            default -> null;
        };
    }

    /** Encodes validated {@link UpdateEntry} records into an {@code MUP1} v1 byte array. */
    public static byte[] encodeMup1(List<UpdateEntry> entries) {
        List<UpdateEntry> kept = new ArrayList<>();
        int total = MUP1_HEADER_BYTES;
        if (entries != null) {
            for (UpdateEntry e : entries) {
                if (kept.size() >= MUP1_MAX_ENTRIES) break;
                if (e == null || e.modId == null || e.modId.isEmpty() || e.version == null || e.version.isEmpty()) {
                    continue;
                }
                if (e.channel < CHANNEL_ALPHA || e.channel > CHANNEL_RELEASE) continue;
                String src = e.sourceName != null ? e.sourceName : "";
                String url = e.downloadUrl != null ? e.downloadUrl : "";
                if (!url.isEmpty()) {
                    URI u = parseSafeConfirmUri(url);
                    if (u == null || "mailto".equalsIgnoreCase(u.getScheme())) continue;
                }
                byte[] idB = e.modId.getBytes(StandardCharsets.UTF_8);
                byte[] vB = e.version.getBytes(StandardCharsets.UTF_8);
                byte[] sB = src.getBytes(StandardCharsets.UTF_8);
                byte[] uB = url.getBytes(StandardCharsets.UTF_8);
                if (idB.length > 256 || vB.length > 256 || sB.length > 256 || uB.length > MAX_URL_BYTES) continue;
                int recLen = 4 + 16 + idB.length + vB.length + sB.length + uB.length;
                if (total + recLen > MUP1_MAX_BYTES) break;
                total += recLen;
                kept.add(new UpdateEntry(e.modId, e.available, e.channel, e.version, src, url));
            }
        }
        byte[] out = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(MUP1_MAGIC);
        bb.putShort((short) MUP1_VERSION);
        bb.putShort((short) 0);
        bb.putInt(kept.size());
        for (UpdateEntry e : kept) {
            bb.put((byte) (e.available ? 1 : 0));
            bb.put((byte) e.channel);
            bb.putShort((short) 0);
            writeStr(bb, e.modId);
            writeStr(bb, e.version);
            writeStr(bb, e.sourceName);
            writeStr(bb, e.downloadUrl);
        }
        return out;
    }

    /**
     * Parses the optional offline {@code .marrow/update-cache.json} file written by the launcher/CLI
     * (zero network I/O, zero external dependencies). Accepts
     * {@code {"version":1,"updates":[{"id":"...","channel":"release","version":"...","source":"...","url":"..."}]}}.
     */
    public static List<UpdateEntry> parseUpdateCacheJson(String json) {
        List<UpdateEntry> out = new ArrayList<>();
        if (json == null || json.isEmpty() || json.length() > MUP1_MAX_BYTES) {
            return out;
        }
        int arrKey = json.indexOf("\"updates\"");
        if (arrKey < 0) return out;
        int lb = json.indexOf('[', arrKey + 9);
        if (lb < 0) return out;
        int pos = lb + 1;
        int n = json.length();
        while (pos < n && out.size() < MUP1_MAX_ENTRIES) {
            pos = skipWs(json, pos);
            if (pos >= n || json.charAt(pos) == ']') break;
            if (json.charAt(pos) == ',') { pos++; continue; }
            if (json.charAt(pos) != '{') break;
            pos++;
            String id = "";
            String ver = "";
            String chStr = "release";
            String src = "Marrow Registry";
            String url = "";
            boolean avail = true;
            while (pos < n) {
                pos = skipWs(json, pos);
                if (pos >= n) return out;
                char c = json.charAt(pos);
                if (c == '}') { pos++; break; }
                if (c == ',') { pos++; continue; }
                if (c != '"') return out;
                int[] next = new int[1];
                String key = readJsonString(json, pos, next);
                if (key == null) return out;
                pos = skipWs(json, next[0]);
                if (pos >= n || json.charAt(pos) != ':') return out;
                pos = skipWs(json, pos + 1);
                if (pos >= n) return out;
                if (json.charAt(pos) == '"') {
                    String val = readJsonString(json, pos, next);
                    if (val == null) return out;
                    pos = next[0];
                    switch (key) {
                        case "id" -> id = val;
                        case "version" -> ver = val;
                        case "channel" -> chStr = val;
                        case "source", "source_name" -> src = val;
                        case "url", "download_url" -> url = val;
                        default -> {}
                    }
                } else if (json.startsWith("true", pos)) {
                    if ("available".equals(key)) avail = true;
                    pos += 4;
                } else if (json.startsWith("false", pos)) {
                    if ("available".equals(key)) avail = false;
                    pos += 5;
                } else {
                    int end = skipJsonScalar(json, pos);
                    if (end <= pos) return out;
                    pos = end;
                }
            }
            int ch = switch (chStr.toLowerCase(Locale.ROOT)) {
                case "alpha", "0" -> CHANNEL_ALPHA;
                case "beta", "1" -> CHANNEL_BETA;
                case "release", "stable", "2" -> CHANNEL_RELEASE;
                default -> -1;
            };
            if (!id.isEmpty() && !ver.isEmpty() && ch >= 0) {
                out.add(new UpdateEntry(id, avail, ch, ver, src, url));
            }
        }
        return out;
    }

    /** Returns {@code true} when {@code header} (first 4 bytes) matches a {@code .clot} or {@code .marrow} (ZIP) file. */
    public static boolean isValidModDropMagic(String fileName, byte[] header, int len) {
        if (fileName == null || header == null || len < 4) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".clot")) {
            return len >= 8
                && header[0] == 'C' && header[1] == 'L' && header[2] == 'O' && header[3] == 'T'
                && header[4] == 'I' && header[5] == 'M' && header[6] == 'G' && header[7] == '1';
        }
        if (lower.endsWith(".marrow")) {
            return header[0] == 'P' && header[1] == 'K' && header[2] == 3 && header[3] == 4;
        }
        return false;
    }

    private static int skipWs(String s, int i) {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n') break;
            i++;
        }
        return i;
    }

    private static int skipJsonScalar(String s, int i) {
        int n = s.length();
        char c = s.charAt(i);
        if (c == '{' || c == '[') return i;
        while (i < n) {
            char ch = s.charAt(i);
            if (ch == ',' || ch == '}' || ch == ']' || ch <= ' ') break;
            i++;
        }
        return i;
    }

    private static String readJsonString(String s, int start, int[] nextOut) {
        StringBuilder sb = new StringBuilder();
        int i = start + 1;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i++);
            if (c == '"') {
                nextOut[0] = i;
                return sb.toString();
            }
            if (c == '\\') {
                if (i >= n) return null;
                char e = s.charAt(i++);
                switch (e) {
                    case '"', '\\', '/' -> sb.append(e);
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (i + 4 > n) return null;
                        try {
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        } catch (NumberFormatException ex) {
                            return null;
                        }
                        i += 4;
                    }
                    default -> { return null; }
                }
            } else if (c < 0x20) {
                return null;
            } else {
                sb.append(c);
            }
            if (sb.length() > MAX_URL_BYTES) return null;
        }
        return null;
    }

    private static boolean hasControlChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) return true;
        }
        return false;
    }

    private static String readStr(ByteBuffer bb, int maxBytes) {
        if (bb.remaining() < 4) return null;
        int len = bb.getInt();
        if (len < 0 || len > maxBytes || bb.remaining() < len) return null;
        byte[] tmp = new byte[len];
        bb.get(tmp);
        return new String(tmp, StandardCharsets.UTF_8);
    }

    private static void writeStr(ByteBuffer bb, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        bb.putInt(b.length);
        bb.put(b);
    }
}