package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-{@code java.base} little-endian codec for {@code CMD_MRHI_RESOURCE} sub-ops {@code 30..32}
 * ({@code Gpu.set_block_mimic}, {@code Gpu.set_block_materials}, {@code Gpu.clear_block_mimics})
 * and {@code marrow:materials} {@code MCP1} text payloads.
 *
 * <p>Matches {@code packages/sdk/mimic.blood} and {@code packages/runtime/mimic_bridge.blood}
 * byte-for-byte without changing {@link HostAbi#ABI_SCHEMA_HASH}.
 */
public final class MimicCodec {
    /** {@code CMD_MRHI_RESOURCE} sub-op: set or clear full {@code BlockState} mimic ({@code 32} B). */
    public static final int MRHI_RES_BLOCK_MIMIC = 30;
    /** {@code CMD_MRHI_RESOURCE} sub-op: set or clear multi-slot block materials ({@code 32 + n * 24} B). */
    public static final int MRHI_RES_BLOCK_MATERIALS = 31;
    /** {@code CMD_MRHI_RESOURCE} sub-op: clear mimic/material overrides for one mod slot or all ({@code 16} B). */
    public static final int MRHI_RES_BLOCK_MIMIC_CLEAR = 32;

    public static final int BLOCK_MIMIC_BYTES = 32;
    public static final int BLOCK_MATERIALS_HDR_BYTES = 32;
    public static final int BLOCK_MATERIAL_SLOT_BYTES = 24;
    public static final int BLOCK_MIMIC_CLEAR_BYTES = 16;

    public static final int MAX_SLOTS = 8;
    public static final int MAX_ENTRIES = 65_536;
    public static final int ALL_SLOTS = 0xFFFF_FFFF;
    public static final int MAX_OVERRIDES_TEXT_BYTES = 2048;

    public static final int MATCH_SPRITE = 0;
    public static final int MATCH_TINT_INDEX = 1;
    public static final int MATCH_ALL = 2;

    public static final int FACE_PARTICLE = 254;
    public static final int FACE_AUTO = 255;

    public static final int FLAG_ALLOW_TRANSLUCENT = 1;
    public static final int FLAG_VALID_MASK = FLAG_ALLOW_TRANSLUCENT;

    /** Canonical {@code custom_data} / {@code MCP1} key for per-slot material overrides. */
    public static final String KEY_MATERIALS = "marrow:materials";
    /** Canonical {@code custom_data} / {@code MCP1} key for full-block item mimic. */
    public static final String KEY_MIMIC = "marrow:mimic";

    private MimicCodec() {}

    /** Decoded {@code BlockMaterialSlot}. */
    public record MaterialSlot(
        long targetSpriteHash,
        long materialHash,
        int materialStateId,
        int matchKind,
        int matchArg,
        int sourceFace
    ) {}

    /** Decoded {@link #MRHI_RES_BLOCK_MIMIC} command. */
    public record SetMimicCmd(int modSlot, int dim, int x, int y, int z, int mimicStateId) {}

    /** Decoded {@link #MRHI_RES_BLOCK_MATERIALS} command. */
    public record SetMaterialsCmd(int modSlot, int dim, int x, int y, int z, int flags, List<MaterialSlot> slots) {}

    /** Remaps a single atlas UV coordinate linearly from {@code [src0, src1]} into {@code [dst0, dst1]}. */
    public static float remapUv(float uv, float src0, float src1, float dst0, float dst1) {
        float span = src1 - src0;
        if (!(Math.abs(span) > 1.0e-7f)) {
            return dst0;
        }
        float t = (uv - src0) / span;
        if (t < 0.0f) t = 0.0f;
        else if (t > 1.0f) t = 1.0f;
        return dst0 + t * (dst1 - dst0);
    }

    /** Decodes a 32-byte {@link #MRHI_RES_BLOCK_MIMIC} packet, or {@code null} if invalid. */
    public static SetMimicCmd decodeSetMimic(ByteBuffer src) {
        if (src == null) return null;
        ByteBuffer bb = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int b = bb.position();
        if (bb.remaining() != BLOCK_MIMIC_BYTES || bb.getInt(b) != MRHI_RES_BLOCK_MIMIC) return null;
        int slot = bb.getInt(b + 4);
        if (slot < 0 || slot >= HostCoreRuntime.MAX_CLOT_SLOTS) return null;
        int stateId = bb.getInt(b + 24);
        if (stateId == -1) return null;
        return new SetMimicCmd(slot, bb.getInt(b + 8), bb.getInt(b + 12), bb.getInt(b + 16), bb.getInt(b + 20), stateId);
    }

    /** Decodes an {@link #MRHI_RES_BLOCK_MATERIALS} packet, or {@code null} if invalid. */
    public static SetMaterialsCmd decodeSetMaterials(ByteBuffer src) {
        if (src == null) return null;
        ByteBuffer bb = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int b = bb.position();
        int rem = bb.remaining();
        if (rem < BLOCK_MATERIALS_HDR_BYTES || bb.getInt(b) != MRHI_RES_BLOCK_MATERIALS) return null;
        int modSlot = bb.getInt(b + 4);
        int flags = bb.getInt(b + 24);
        int count = bb.getInt(b + 28);
        if (modSlot < 0 || modSlot >= HostCoreRuntime.MAX_CLOT_SLOTS || (flags & ~FLAG_VALID_MASK) != 0 || count < 0 || count > MAX_SLOTS) {
            return null;
        }
        if (rem != BLOCK_MATERIALS_HDR_BYTES + count * BLOCK_MATERIAL_SLOT_BYTES) return null;
        if (count == 0) {
            return new SetMaterialsCmd(modSlot, bb.getInt(b + 8), bb.getInt(b + 12), bb.getInt(b + 16), bb.getInt(b + 20), flags, List.of());
        }
        MaterialSlot[] arr = new MaterialSlot[count];
        for (int i = 0; i < count; i++) {
            int o = b + BLOCK_MATERIALS_HDR_BYTES + i * BLOCK_MATERIAL_SLOT_BYTES;
            long targetHash = bb.getLong(o);
            long matHash = bb.getLong(o + 8);
            int matStateId = bb.getInt(o + 16);
            int kind = bb.get(o + 20) & 0xFF;
            int arg = bb.get(o + 21) & 0xFF;
            int face = bb.get(o + 22) & 0xFF;
            if (kind > MATCH_ALL || (kind == MATCH_SPRITE && targetHash == 0L)) return null;
            if (matStateId == -1 || (matHash == 0L && matStateId == 0)) return null;
            if (face > 5 && face != FACE_PARTICLE && face != FACE_AUTO) return null;
            arr[i] = new MaterialSlot(targetHash, matHash, matStateId, kind, arg, face);
        }
        return new SetMaterialsCmd(modSlot, bb.getInt(b + 8), bb.getInt(b + 12), bb.getInt(b + 16), bb.getInt(b + 20), flags, List.of(arr));
    }

    /**
     * Decodes a 16-byte {@link #MRHI_RES_BLOCK_MIMIC_CLEAR} packet.
     * Returns {@code modSlot} ({@code 0..1023}), {@link #ALL_SLOTS} ({@code -1}), or {@code Integer.MIN_VALUE} if invalid.
     */
    public static int decodeClearSlot(ByteBuffer src) {
        if (src == null) return Integer.MIN_VALUE;
        ByteBuffer bb = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int b = bb.position();
        if (bb.remaining() != BLOCK_MIMIC_CLEAR_BYTES || bb.getInt(b) != MRHI_RES_BLOCK_MIMIC_CLEAR) {
            return Integer.MIN_VALUE;
        }
        int slot = bb.getInt(b + 4);
        if (slot == ALL_SLOTS || (slot >= 0 && slot < HostCoreRuntime.MAX_CLOT_SLOTS)) return slot;
        return Integer.MIN_VALUE;
    }

    /**
     * Parses a canonical UTF-8 {@code "slot=ns:block\n..."} (or {@code ';'}-separated) payload
     * from an {@code MCP1} {@value #KEY_MATERIALS} entry (bounded to {@link #MAX_SLOTS} entries).
     */
    public static Map<String, String> parseMaterialOverridesText(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > MAX_OVERRIDES_TEXT_BYTES) {
            return Collections.emptyMap();
        }
        String text = new String(raw, StandardCharsets.UTF_8);
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        int len = text.length();
        int start = 0;
        while (start < len && out.size() < MAX_SLOTS) {
            int end = start;
            while (end < len) {
                char c = text.charAt(end);
                if (c == '\n' || c == '\r' || c == ';') break;
                end++;
            }
            if (end > start) {
                int eq = text.indexOf('=', start);
                if (eq > start && eq < end - 1) {
                    String k = text.substring(start, eq).trim();
                    String v = text.substring(eq + 1, end).trim();
                    if (!k.isEmpty() && !v.isEmpty() && k.length() <= 128 && v.length() <= 128) {
                        out.put(k, v);
                    }
                }
            }
            start = end + 1;
        }
        return out.isEmpty() ? Collections.emptyMap() : out;
    }

    /** Parses an optional {@code "@face"} suffix (for example {@code "minecraft:grass_block@up"}). */
    public static int parseFaceSuffix(String spec) {
        if (spec == null) return FACE_AUTO;
        int at = spec.indexOf('@');
        if (at < 0 || at == spec.length() - 1) return FACE_AUTO;
        return switch (spec.substring(at + 1)) {
            case "down" -> 0;
            case "up" -> 1;
            case "north" -> 2;
            case "south" -> 3;
            case "west" -> 4;
            case "east" -> 5;
            case "particle" -> FACE_PARTICLE;
            default -> FACE_AUTO;
        };
    }

    /** Strips an optional {@code "@face"} suffix from a material block ID string. */
    public static String stripFaceSuffix(String spec) {
        if (spec == null) return "";
        int at = spec.indexOf('@');
        return at >= 0 ? spec.substring(0, at) : spec;
    }
}
