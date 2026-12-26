package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Pure-{@code java.base} little-endian codec for {@code CMD_MRHI_RESOURCE} sub-ops {@code 26..28}
 * and {@code 38}: {@code Gpu.world_item_draw}, {@code Gpu.world_text_draw}, {@code Ui.entity}, and
 * {@code Gpu.player_arm_draw}.
 *
 * <p>Matches {@code packages/sdk/world_render.blood} and
 * {@code packages/runtime/world_render_bridge.blood} byte-for-byte without changing
 * {@link HostAbi#ABI_SCHEMA_HASH}.
 */
public final class WorldRenderCodec {
    /** {@code CMD_MRHI_RESOURCE} sub-op: batch of {@code WorldItemInstance} records ({@code 16 + n * 72} B). */
    public static final int MRHI_RES_WORLD_ITEMS = 26;
    /** {@code CMD_MRHI_RESOURCE} sub-op: batch of {@code WorldTextCmd} records + UTF-8 pool ({@code 16 + n * 64 + pool [+ n * 4]} B). */
    public static final int MRHI_RES_WORLD_TEXT = 27;
    /** {@code CMD_MRHI_RESOURCE} sub-op: single {@code Ui.entity} 3D preview ({@code 72} B). */
    public static final int MRHI_RES_UI_ENTITY = 28;
    /** {@code CMD_MRHI_RESOURCE} sub-op: single {@code Gpu.player_arm_draw} command ({@code 48} B). */
    public static final int MRHI_RES_PLAYER_ARM = 38;

    public static final int HEADER_BYTES = 16;
    public static final int WORLD_ITEM_BYTES = 72;
    public static final int WORLD_TEXT_BYTES = 64;
    public static final int WORLD_TEXT_OUTLINE_BYTES = 4;
    public static final int UI_ENTITY_BYTES = 72;
    public static final int PLAYER_ARM_BYTES = 48;

    /** {@link #MRHI_RES_PLAYER_ARM} flags bit 0: draw the player's main-hand arm ({@code 0} = off-hand). */
    public static final int PLAYER_ARM_FLAG_MAIN_HAND = 1;
    public static final int PLAYER_ARM_FLAG_VALID_MASK = PLAYER_ARM_FLAG_MAIN_HAND;

    /** {@link #MRHI_RES_WORLD_TEXT} header flag ({@code hdr[12..16]} bit 0): trailing {@code count * 4} B of {@code 0xRRGGBBAA} outline colors. */
    public static final int TEXT_HDR_FLAG_OUTLINES = 1;
    public static final int TEXT_HDR_FLAG_VALID_MASK = TEXT_HDR_FLAG_OUTLINES;

    public static final int MAX_WORLD_ITEMS_PER_FRAME = 4096;
    public static final int MAX_HAND_ITEMS_PER_FRAME = 64;
    public static final int MAX_WORLD_TEXTS_PER_FRAME = 4096;
    public static final int MAX_WORLD_TEXT_LEN = 512;
    public static final int MAX_WORLD_TEXT_POOL_BYTES = 262_144;
    public static final int MAX_UI_ENTITIES_PER_FRAME = 16;
    public static final int MAX_PLAYER_ARMS_PER_FRAME = 16;
    public static final float MAX_SCALE = 64.0f;
    public static final float MAX_UI_ENTITY_SCALE = 1024.0f;

    public static final int ITEM_DISPLAY_MAX = 9; // ON_SHELF
    public static final int SPACE_WORLD = 0;
    public static final int SPACE_FIRST_PERSON_MAIN_HAND = 1;
    public static final int SPACE_FIRST_PERSON_OFF_HAND = 2;
    public static final int SPACE_CAMERA = 3;

    public static final int ITEM_FLAG_FULLBRIGHT = 1;
    public static final int ITEM_FLAG_FLAT_LIGHT = 1 << 1;
    public static final int ITEM_FLAG_AUTO_LIGHT = 1 << 2;
    public static final int ITEM_FLAG_DEPTH_BIAS = 1 << 3;
    public static final int ITEM_FLAG_MIN_LIGHT = 1 << 4;
    public static final int ITEM_FLAG_BLOCK_STATE = 1 << 5;
    public static final int ITEM_FLAG_BLOCK_CORNER_ORIGIN = 1 << 6;
    public static final int ITEM_FLAG_ENTITY_PHASE = 1 << 7;
    public static final int ITEM_FLAG_VALID_MASK =
        ITEM_FLAG_FULLBRIGHT | ITEM_FLAG_FLAT_LIGHT | ITEM_FLAG_AUTO_LIGHT
            | ITEM_FLAG_DEPTH_BIAS | ITEM_FLAG_MIN_LIGHT
            | ITEM_FLAG_BLOCK_STATE | ITEM_FLAG_BLOCK_CORNER_ORIGIN | ITEM_FLAG_ENTITY_PHASE;
    private static final int ITEM_FLAGS_EXCLUSIVE = ITEM_FLAG_ENTITY_PHASE | ITEM_FLAG_FLAT_LIGHT;

    public static final int TEXT_ALIGN_MASK = 3;
    public static final int TEXT_ALIGN_LEFT = 0;
    public static final int TEXT_ALIGN_CENTER = 1;
    public static final int TEXT_ALIGN_RIGHT = 2;
    public static final int TEXT_FLAG_SHADOW = 1 << 2;
    public static final int TEXT_FLAG_FULLBRIGHT = 1 << 3;
    public static final int TEXT_FLAG_POLYGON_OFFSET = 1 << 4;
    public static final int TEXT_FLAG_SEE_THROUGH = 1 << 5;
    public static final int TEXT_FLAG_BILLBOARD = 1 << 6;
    public static final int TEXT_FLAG_VCENTER = 1 << 7;
    public static final int TEXT_FLAG_AUTO_LIGHT = 1 << 8;
    public static final int TEXT_FLAG_MIN_LIGHT = 1 << 9;
    public static final int TEXT_FLAG_VALID_MASK =
        TEXT_ALIGN_MASK | TEXT_FLAG_SHADOW | TEXT_FLAG_FULLBRIGHT | TEXT_FLAG_POLYGON_OFFSET
            | TEXT_FLAG_SEE_THROUGH | TEXT_FLAG_BILLBOARD | TEXT_FLAG_VCENTER
            | TEXT_FLAG_AUTO_LIGHT | TEXT_FLAG_MIN_LIGHT;

    private WorldRenderCodec() {}

    /** Decoded {@code WorldItemInstance}. */
    public record WorldItem(
        long itemHash, int metaId, int displayCtx, int space, int blockLight, int skyLight,
        double x, double y, double z,
        float qx, float qy, float qz, float qw,
        float sx, float sy, float sz,
        int flags
    ) {}

    /** Decoded {@code WorldTextCmd} with materialized UTF-8 string and optional 8-way outline ARGB ({@code 0} = none). */
    public record WorldText(
        double x, double y, double z,
        float qx, float qy, float qz, float qw,
        float scale, int argb, int bgArgb, int outlineArgb,
        int blockLight, int skyLight, int flags,
        String text
    ) {}

    /** Decoded {@code Ui.entity} preview command. */
    public record UiEntity(
        long entityBits, long typeHash,
        float rx, float ry, float rw, float rh,
        float cx, float cy, float cw, float ch,
        float scale, float yawDeg, float pitchDeg
    ) {}

    /** Decoded {@code Gpu.player_arm_draw} command in {@link #SPACE_CAMERA}. */
    public record PlayerArm(
        boolean mainHand,
        float x, float y, float z,
        float qx, float qy, float qz, float qw,
        float sx, float sy, float sz
    ) {}

    /** Converts canonical {@code 0xRRGGBBAA} into Minecraft {@code 0xAARRGGBB}. */
    public static int rgbaToArgb(int rgba) {
        return ((rgba & 0xFF) << 24) | (rgba >>> 8);
    }

    private static boolean quatValid(float qx, float qy, float qz, float qw) {
        if (!Float.isFinite(qx) || !Float.isFinite(qy) || !Float.isFinite(qz) || !Float.isFinite(qw)) {
            return false;
        }
        double lsq = (double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw;
        return Double.isFinite(lsq) && lsq > 1.0e-10;
    }

    private static boolean scaleValid(float s) {
        return Float.isFinite(s) && s != 0.0f && Math.abs(s) <= MAX_SCALE;
    }

    /**
     * Decodes an {@link #MRHI_RES_WORLD_ITEMS} packet into {@code worldOut}, {@code mainHandOut},
     * {@code offHandOut}, and {@code cameraOut}, honoring per-frame caps. Returns the number of
     * appended items, or {@code -1} on malformed framing.
     */
    public static int decodeWorldItems(
        ByteBuffer src,
        List<WorldItem> worldOut,
        List<WorldItem> mainHandOut,
        List<WorldItem> offHandOut,
        List<WorldItem> cameraOut
    ) {
        if (src == null) return -1;
        ByteBuffer bb = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int base = bb.position();
        int rem = bb.remaining();
        if (rem < HEADER_BYTES || bb.getInt(base) != MRHI_RES_WORLD_ITEMS) return -1;
        int count = bb.getInt(base + 4);
        if (count < 0 || count > MAX_WORLD_ITEMS_PER_FRAME) return -1;
        if (rem != HEADER_BYTES + count * WORLD_ITEM_BYTES) return -1;

        int added = 0;
        for (int i = 0; i < count; i++) {
            int handNow = mainHandOut.size() + offHandOut.size() + cameraOut.size();
            int totalNow = worldOut.size() + handNow;
            if (totalNow >= MAX_WORLD_ITEMS_PER_FRAME) break;
            int o = base + HEADER_BYTES + i * WORLD_ITEM_BYTES;
            long itemHash = bb.getLong(o);
            int metaId = bb.getInt(o + 8);
            int dctx = bb.get(o + 12) & 0xFF;
            int space = bb.get(o + 13) & 0xFF;
            int bl = Math.min(15, bb.get(o + 14) & 0xFF);
            int sl = Math.min(15, bb.get(o + 15) & 0xFF);
            double x = bb.getDouble(o + 16);
            double y = bb.getDouble(o + 24);
            double z = bb.getDouble(o + 32);
            float qx = bb.getFloat(o + 40);
            float qy = bb.getFloat(o + 44);
            float qz = bb.getFloat(o + 48);
            float qw = bb.getFloat(o + 52);
            float sx = bb.getFloat(o + 56);
            float sy = bb.getFloat(o + 60);
            float sz = bb.getFloat(o + 64);
            int flags = bb.getShort(o + 68) & 0xFFFF;
            boolean isBlockById = (flags & ITEM_FLAG_BLOCK_STATE) != 0 && metaId != 0;
            if ((itemHash == 0L && !isBlockById) || metaId == -1 || dctx > ITEM_DISPLAY_MAX
                || space > SPACE_CAMERA
                || (flags & ~ITEM_FLAG_VALID_MASK) != 0
                || (flags & ITEM_FLAGS_EXCLUSIVE) == ITEM_FLAGS_EXCLUSIVE
                || (space == SPACE_CAMERA && (flags & ITEM_FLAG_ENTITY_PHASE) != 0)
                || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !quatValid(qx, qy, qz, qw)
                || !scaleValid(sx) || !scaleValid(sy) || !scaleValid(sz)) {
                continue;
            }
            WorldItem item = new WorldItem(
                itemHash, metaId, dctx, space, bl, sl, x, y, z, qx, qy, qz, qw, sx, sy, sz, flags);
            if (space == SPACE_WORLD) {
                worldOut.add(item);
                added++;
            } else if (handNow < MAX_HAND_ITEMS_PER_FRAME) {
                if (space == SPACE_FIRST_PERSON_MAIN_HAND) {
                    mainHandOut.add(item);
                } else if (space == SPACE_FIRST_PERSON_OFF_HAND) {
                    offHandOut.add(item);
                } else {
                    cameraOut.add(item);
                }
                added++;
            }
        }
        return added;
    }

    /**
     * Decodes an {@link #MRHI_RES_WORLD_TEXT} packet into {@code out}, honoring
     * {@link #MAX_WORLD_TEXTS_PER_FRAME}. Returns the number of appended commands, or {@code -1}
     * on malformed framing.
     */
    public static int decodeWorldTexts(ByteBuffer src, List<WorldText> out) {
        if (src == null) return -1;
        ByteBuffer bb = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int base = bb.position();
        int rem = bb.remaining();
        if (rem < HEADER_BYTES || bb.getInt(base) != MRHI_RES_WORLD_TEXT) return -1;
        int count = bb.getInt(base + 4);
        int poolLen = bb.getInt(base + 8);
        int hdrFlags = bb.getInt(base + 12);
        if (count < 0 || count > MAX_WORLD_TEXTS_PER_FRAME
            || poolLen < 0 || poolLen > MAX_WORLD_TEXT_POOL_BYTES
            || (hdrFlags & ~TEXT_HDR_FLAG_VALID_MASK) != 0) {
            return -1;
        }
        boolean hasOutlines = (hdrFlags & TEXT_HDR_FLAG_OUTLINES) != 0;
        long expected = (long) HEADER_BYTES + (long) count * WORLD_TEXT_BYTES + poolLen
            + (hasOutlines ? (long) count * WORLD_TEXT_OUTLINE_BYTES : 0L);
        if (rem != expected) return -1;
        if (count == 0 || out.size() >= MAX_WORLD_TEXTS_PER_FRAME) return 0;

        int poolBase = base + HEADER_BYTES + count * WORLD_TEXT_BYTES;
        int outlinesBase = poolBase + poolLen;
        byte[] pool = new byte[poolLen];
        bb.position(poolBase);
        bb.get(pool, 0, poolLen);

        int added = 0;
        for (int i = 0; i < count && out.size() < MAX_WORLD_TEXTS_PER_FRAME; i++) {
            int o = base + HEADER_BYTES + i * WORLD_TEXT_BYTES;
            double x = bb.getDouble(o);
            double y = bb.getDouble(o + 8);
            double z = bb.getDouble(o + 16);
            float qx = bb.getFloat(o + 24);
            float qy = bb.getFloat(o + 28);
            float qz = bb.getFloat(o + 32);
            float qw = bb.getFloat(o + 36);
            float scale = bb.getFloat(o + 40);
            int rgba = bb.getInt(o + 44);
            int bgRgba = bb.getInt(o + 48);
            int textOff = bb.getInt(o + 52);
            int textLen = bb.getShort(o + 56) & 0xFFFF;
            int bl = Math.min(15, bb.get(o + 58) & 0xFF);
            int sl = Math.min(15, bb.get(o + 59) & 0xFF);
            int flags = bb.getShort(o + 60) & 0xFFFF;
            if ((flags & ~TEXT_FLAG_VALID_MASK) != 0 || (flags & TEXT_ALIGN_MASK) > TEXT_ALIGN_RIGHT) continue;
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) continue;
            if ((flags & TEXT_FLAG_BILLBOARD) == 0 && !quatValid(qx, qy, qz, qw)) continue;
            if (!Float.isFinite(scale) || scale <= 0.0f || scale > MAX_SCALE) continue;
            if (textLen <= 0 || textLen > MAX_WORLD_TEXT_LEN || textOff < 0 || textOff > poolLen - textLen) continue;
            int argb = rgbaToArgb(rgba);
            if ((argb >>> 24) == 0) continue;
            int outlineArgb = 0;
            if (hasOutlines) {
                int rawOutlineArgb = rgbaToArgb(bb.getInt(outlinesBase + i * WORLD_TEXT_OUTLINE_BYTES));
                if ((rawOutlineArgb >>> 24) != 0) {
                    outlineArgb = rawOutlineArgb;
                }
            }
            String text = new String(pool, textOff, textLen, StandardCharsets.UTF_8);
            out.add(new WorldText(x, y, z, qx, qy, qz, qw, scale, argb, rgbaToArgb(bgRgba), outlineArgb, bl, sl, flags, text));
            added++;
        }
        return added;
    }

    /** Decodes a single 72-byte {@link #MRHI_RES_UI_ENTITY} packet, or returns {@code null} if invalid. */
    public static UiEntity decodeUiEntity(ByteBuffer src) {
        if (src == null) return null;
        ByteBuffer bb = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int base = bb.position();
        if (bb.remaining() != UI_ENTITY_BYTES || bb.getInt(base) != MRHI_RES_UI_ENTITY) return null;
        long entityBits = bb.getLong(base + 8);
        long typeHash = bb.getLong(base + 16);
        if (entityBits == 0L && typeHash == 0L) return null;
        float rx = bb.getFloat(base + 24);
        float ry = bb.getFloat(base + 28);
        float rw = bb.getFloat(base + 32);
        float rh = bb.getFloat(base + 36);
        float cx = bb.getFloat(base + 40);
        float cy = bb.getFloat(base + 44);
        float cw = bb.getFloat(base + 48);
        float ch = bb.getFloat(base + 52);
        float scale = bb.getFloat(base + 56);
        float yaw = bb.getFloat(base + 60);
        float pitch = bb.getFloat(base + 64);
        if (!Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rw) || !Float.isFinite(rh)
            || rw <= 0.0f || rh <= 0.0f
            || !Float.isFinite(cx) || !Float.isFinite(cy) || !Float.isFinite(cw) || !Float.isFinite(ch)
            || cw <= 0.0f || ch <= 0.0f
            || !Float.isFinite(scale) || scale < 0.0f || scale > MAX_UI_ENTITY_SCALE
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return null;
        }
        return new UiEntity(entityBits, typeHash, rx, ry, rw, rh, cx, cy, cw, ch, scale, yaw, pitch);
    }

    /** Decodes a single 48-byte {@link #MRHI_RES_PLAYER_ARM} packet, or returns {@code null} if invalid. */
    public static PlayerArm decodePlayerArm(ByteBuffer src) {
        if (src == null) return null;
        ByteBuffer bb = src.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        int base = bb.position();
        if (bb.remaining() != PLAYER_ARM_BYTES || bb.getInt(base) != MRHI_RES_PLAYER_ARM) return null;
        int flags = bb.getInt(base + 4);
        if ((flags & ~PLAYER_ARM_FLAG_VALID_MASK) != 0) return null;
        float x = bb.getFloat(base + 8);
        float y = bb.getFloat(base + 12);
        float z = bb.getFloat(base + 16);
        float qx = bb.getFloat(base + 20);
        float qy = bb.getFloat(base + 24);
        float qz = bb.getFloat(base + 28);
        float qw = bb.getFloat(base + 32);
        float sx = bb.getFloat(base + 36);
        float sy = bb.getFloat(base + 40);
        float sz = bb.getFloat(base + 44);
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
            || !quatValid(qx, qy, qz, qw)
            || !scaleValid(sx) || !scaleValid(sy) || !scaleValid(sz)) {
            return null;
        }
        return new PlayerArm((flags & PLAYER_ARM_FLAG_MAIN_HAND) != 0, x, y, z, qx, qy, qz, qw, sx, sy, sz);
    }
}
