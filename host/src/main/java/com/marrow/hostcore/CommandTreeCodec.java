package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java strict, fail-closed decoder for {@code MCMD} v1 declarative Brigadier command trees
 * stored in {@code SECT_BIN_TABLES} ({@link #FOURCC_MCMD}) and returned by
 * {@link HostAbi#QUERY_CMD_TREE}.
 */
public final class CommandTreeCodec {
    public static final int FOURCC_MCMD = 0x444D_434D; // "MCMD"
    public static final int VERSION = 1;
    public static final int MAX_BYTES = 1_048_576;
    public static final int MAX_COMMANDS = 256;
    public static final int MAX_NODES = 2048;
    public static final int MAX_DEPTH = 16;
    public static final int MAX_ALIASES = 16;
    public static final int MAX_SUGGESTIONS = 128;
    public static final int MAX_STR_BYTES = 128;

    public static final int SIDE_CLIENT = 0;
    public static final int SIDE_SERVER = 1;

    public static final int FLAG_EXECUTABLE = 1 << 0;
    public static final int FLAG_HAS_MIN = 1 << 1;
    public static final int FLAG_HAS_MAX = 1 << 2;

    public static final int KIND_LITERAL = 0;
    public static final int KIND_BOOL = 1;
    public static final int KIND_INT = 2;
    public static final int KIND_LONG = 3;
    public static final int KIND_FLOAT = 4;
    public static final int KIND_DOUBLE = 5;
    public static final int KIND_WORD = 6;
    public static final int KIND_STRING = 7;
    public static final int KIND_GREEDY = 8;
    public static final int KIND_IDENT = 9;
    public static final int KIND_BLOCK_POS = 10;
    public static final int KIND_VEC3 = 11;
    public static final int KIND_PLAYER = 12;
    public static final int KIND_PLAYERS = 13;
    public static final int KIND_ENTITY = 14;
    public static final int KIND_ENTITIES = 15;
    public static final int KIND_UUID = 16;

    public static final int SUGGEST_NONE = 0;
    public static final int SUGGEST_ITEMS = 1;
    public static final int SUGGEST_ENTITIES = 2;
    public static final int SUGGEST_PLAYERS = 3;
    public static final int SUGGEST_BLOCKS = 4;

    private CommandTreeCodec() {}

    /**
     * Returns {@code true} when {@code kind} has no built-in client-side Brigadier suggestions and
     * therefore always attaches a host-backed provider for {@code Core.command_suggestions_set}.
     */
    public static boolean supportsDynamicSuggestions(int kind) {
        return switch (kind) {
            case KIND_INT, KIND_LONG, KIND_FLOAT, KIND_DOUBLE,
                 KIND_WORD, KIND_STRING, KIND_GREEDY, KIND_IDENT, KIND_UUID -> true;
            default -> false;
        };
    }

    /** One node inside a {@link CommandDef}'s flat pre-order arena ({@code parent == -1} for root). */
    public record NodeDef(
        int parent,
        String name,
        int kind,
        int permLevel,
        boolean executable,
        boolean hasMin,
        boolean hasMax,
        long minLong,
        long maxLong,
        double minDouble,
        double maxDouble,
        List<String> suggestions,
        int suggest
    ) {
        public NodeDef(
            int parent,
            String name,
            int kind,
            int permLevel,
            boolean executable,
            boolean hasMin,
            boolean hasMax,
            long minLong,
            long maxLong,
            double minDouble,
            double maxDouble,
            List<String> suggestions
        ) {
            this(parent, name, kind, permLevel, executable, hasMin, hasMax,
                minLong, maxLong, minDouble, maxDouble, suggestions, SUGGEST_NONE);
        }
    }

    /** One root declarative Brigadier command (server or client). */
    public record CommandDef(
        String ownerMod,
        int side,
        List<String> aliases,
        List<NodeDef> nodes
    ) {
        public String rootName() {
            return nodes.isEmpty() ? "" : nodes.get(0).name();
        }
    }

    public static boolean isValidToken(String s) {
        if (s == null || s.isEmpty() || s.length() > MAX_STR_BYTES) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || c == '_' || c == '-' || c == '.' || c == ':';
            if (!ok) return false;
        }
        return true;
    }

    public static boolean isReservedRoot(String s) {
        return "mod".equals(s) || "marrow".equals(s);
    }

    /** Strictly decodes an {@code MCMD} v1 payload, throwing {@link IllegalArgumentException} if malformed. */
    public static List<CommandDef> decode(byte[] raw) {
        if (raw == null || raw.length < 12 || raw.length > MAX_BYTES) {
            throw new IllegalArgumentException("invalid MCMD length");
        }
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.getInt() != FOURCC_MCMD) throw new IllegalArgumentException("bad MCMD magic");
        int ver = bb.getShort() & 0xFFFF;
        int rsv = bb.getShort() & 0xFFFF;
        if (ver != VERSION || rsv != 0) throw new IllegalArgumentException("unsupported MCMD version " + ver);
        int count = bb.getInt();
        if (count < 0 || count > MAX_COMMANDS) throw new IllegalArgumentException("bad MCMD command count");
        List<CommandDef> out = new ArrayList<>(count);
        int totalNodes = 0;
        for (int i = 0; i < count; i++) {
            if (bb.remaining() < 10) throw new IllegalArgumentException("truncated MCMD command");
            int side = bb.get() & 0xFF;
            int pad = bb.get() & 0xFF;
            int aliasCount = bb.getShort() & 0xFFFF;
            int nodeCount = bb.getInt();
            if ((side != SIDE_CLIENT && side != SIDE_SERVER) || pad != 0) {
                throw new IllegalArgumentException("bad MCMD side/pad");
            }
            if (aliasCount > MAX_ALIASES || nodeCount <= 0 || nodeCount > MAX_NODES - totalNodes) {
                throw new IllegalArgumentException("MCMD limits exceeded");
            }
            totalNodes += nodeCount;
            String owner = readStr(bb);
            List<String> aliases = new ArrayList<>(aliasCount);
            for (int a = 0; a < aliasCount; a++) {
                String al = readStr(bb);
                if (!isValidToken(al) || isReservedRoot(al)) {
                    throw new IllegalArgumentException("invalid MCMD alias: " + al);
                }
                aliases.add(al);
            }
            if (bb.remaining() < nodeCount * 12) throw new IllegalArgumentException("truncated MCMD nodes");
            List<NodeDef> nodes = new ArrayList<>(nodeCount);
            int[] depths = new int[nodeCount];
            for (int n = 0; n < nodeCount; n++) {
                if (bb.remaining() < 10) throw new IllegalArgumentException("truncated MCMD node");
                int parent = bb.getInt();
                int kind = bb.get() & 0xFF;
                int perm = bb.get() & 0xFF;
                int flags = bb.get() & 0xFF;
                int suggest = bb.get() & 0xFF;
                if (kind > KIND_UUID || perm > 4 || (flags & ~7) != 0
                    || suggest > SUGGEST_BLOCKS || (kind == KIND_LITERAL && suggest != SUGGEST_NONE)) {
                    throw new IllegalArgumentException("invalid MCMD node header");
                }
                String name = readStr(bb);
                if (!isValidToken(name)) throw new IllegalArgumentException("invalid MCMD node name");
                if (n == 0) {
                    if (parent != -1 || kind != KIND_LITERAL || isReservedRoot(name)) {
                        throw new IllegalArgumentException("invalid MCMD root node");
                    }
                    depths[0] = 1;
                } else {
                    if (parent < 0 || parent >= n || nodes.get(parent).kind() == KIND_GREEDY) {
                        throw new IllegalArgumentException("invalid MCMD parent index");
                    }
                    depths[n] = depths[parent] + 1;
                    if (depths[n] > MAX_DEPTH) throw new IllegalArgumentException("MCMD depth exceeded");
                }
                boolean hasMin = (flags & FLAG_HAS_MIN) != 0;
                boolean hasMax = (flags & FLAG_HAS_MAX) != 0;
                long minL = 0L, maxL = 0L;
                double minD = 0.0, maxD = 0.0;
                if (kind == KIND_INT || kind == KIND_LONG) {
                    if (hasMin) { require(bb, 8); minL = bb.getLong(); }
                    if (hasMax) { require(bb, 8); maxL = bb.getLong(); }
                    if (hasMin && hasMax && minL > maxL) throw new IllegalArgumentException("MCMD min > max");
                } else if (kind == KIND_FLOAT || kind == KIND_DOUBLE) {
                    if (hasMin) { require(bb, 8); minD = Double.longBitsToDouble(bb.getLong()); if (!Double.isFinite(minD)) throw new IllegalArgumentException("non-finite min"); }
                    if (hasMax) { require(bb, 8); maxD = Double.longBitsToDouble(bb.getLong()); if (!Double.isFinite(maxD)) throw new IllegalArgumentException("non-finite max"); }
                    if (hasMin && hasMax && minD > maxD) throw new IllegalArgumentException("MCMD min > max");
                } else if (hasMin || hasMax) {
                    throw new IllegalArgumentException("MCMD bounds on non-numeric node");
                }
                require(bb, 2);
                int sugCount = bb.getShort() & 0xFFFF;
                if (sugCount > MAX_SUGGESTIONS) throw new IllegalArgumentException("MCMD suggestions exceeded");
                List<String> sugs = new ArrayList<>(sugCount);
                for (int s = 0; s < sugCount; s++) {
                    String sg = readStr(bb);
                    if (!sg.isEmpty() && !hasControl(sg)) sugs.add(sg);
                }
                nodes.add(new NodeDef(
                    parent, name, kind, perm, (flags & FLAG_EXECUTABLE) != 0,
                    hasMin, hasMax, minL, maxL, minD, maxD, List.copyOf(sugs), suggest));
            }
            out.add(new CommandDef(owner, side, List.copyOf(aliases), List.copyOf(nodes)));
        }
        if (bb.hasRemaining()) throw new IllegalArgumentException("trailing MCMD bytes");
        return List.copyOf(out);
    }

    /** Extracts the leading command root token (stripping an optional leading {@code '/'}). */
    public static String extractRoot(String command) {
        if (command == null || command.isEmpty()) return "";
        int start = command.charAt(0) == '/' ? 1 : 0;
        while (start < command.length() && command.charAt(start) == ' ') start++;
        int end = start;
        while (end < command.length() && command.charAt(end) != ' ') end++;
        return command.substring(start, end);
    }

    private static void require(ByteBuffer bb, int n) {
        if (bb.remaining() < n) throw new IllegalArgumentException("truncated MCMD payload");
    }

    private static String readStr(ByteBuffer bb) {
        require(bb, 2);
        int len = bb.getShort() & 0xFFFF;
        if (len > MAX_STR_BYTES) throw new IllegalArgumentException("MCMD string too long");
        require(bb, len);
        byte[] b = new byte[len];
        bb.get(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    private static boolean hasControl(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) return true;
        }
        return false;
    }
}