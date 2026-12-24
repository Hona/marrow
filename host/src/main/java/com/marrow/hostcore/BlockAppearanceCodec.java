package com.marrow.hostcore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.IntBinaryOperator;

/**
 * Deterministic little-endian codecs and color-baking math for client-only {@code MBA1} v1
 * block-state appearance snapshots and {@code MBT1} v1 biome-tint snapshots consumed by
 * {@code packages/engine/world_mirror/appearance.blood}.
 *
 * <p>All {@code face_rgba} and {@code face_tint_rgba} values use packed sRGB {@code 0xRRGGBBAA}.
 * All {@code BiomeTint} color values use packed sRGB {@code 0x00RRGGBB}. Faces are ordered
 * {@code D=0, U=1, N=2, S=3, W=4, E=5}.
 */
public final class BlockAppearanceCodec {
    /** Little-endian magic tag for {@code MBA1} v1 ({@code "MBA1"}). */
    public static final int MBA1_MAGIC = 0x3141_424D;
    /** {@code MBA1} format version ({@code 1}). */
    public static final int MBA1_VERSION = 1;
    /** Fixed byte length of the {@code MBA1} v1 header ({@code 32}). */
    public static final int MBA1_HEADER_BYTES = 32;
    /** Fixed byte length of one {@code BlockAppearance} record ({@code 64}). */
    public static final int MBA1_RECORD_BYTES = 64;
    /** Fixed byte length of one {@code (def_idx, state_id)} mod-map entry ({@code 8}). */
    public static final int MBA1_MOD_MAP_BYTES = 8;
    /** Maximum allowed {@code MBA1} payload size ({@code 32 MiB}). */
    public static final int MBA1_MAX_BYTES = 32 * 1024 * 1024;
    /** Maximum allowed {@code state_count} in {@code MBA1}. */
    public static final int MBA1_MAX_STATES = 524_288;
    /** Maximum allowed {@code mod_map_count} in {@code MBA1}. */
    public static final int MBA1_MAX_MOD_MAP = 262_144;

    /** Little-endian magic tag for {@code MBT1} v1 ({@code "MBT1"}). */
    public static final int MBT1_MAGIC = 0x3154_424D;
    /** {@code MBT1} format version ({@code 1}). */
    public static final int MBT1_VERSION = 1;
    /** Fixed byte length of the {@code MBT1} v1 header ({@code 32}). */
    public static final int MBT1_HEADER_BYTES = 32;
    /** Fixed byte length of one {@code BiomeTint} record ({@code 24}). */
    public static final int MBT1_RECORD_BYTES = 24;
    /** Maximum allowed {@code MBT1} payload size ({@code 2 MiB}). */
    public static final int MBT1_MAX_BYTES = 2 * 1024 * 1024;
    /** Maximum allowed {@code biome_count} in {@code MBT1}. */
    public static final int MBT1_MAX_BIOMES = 65_536;

    /** Maximum thumbnail width or height in texels ({@code 16}). */
    public static final int MAX_THUMB_DIM = 16;
    /** Maximum samples per axis inside one downsampled thumbnail cell. */
    private static final int MAX_CELL_SAMPLES = 4;

    /** Face indices matching {@code Direction.get3DDataValue()} ({@code D, U, N, S, W, E}). */
    public static final int FACE_DOWN = 0;
    public static final int FACE_UP = 1;
    public static final int FACE_NORTH = 2;
    public static final int FACE_SOUTH = 3;
    public static final int FACE_WEST = 4;
    public static final int FACE_EAST = 5;
    public static final int FACE_COUNT = 6;

    /** {@code face_tint_kind} values. */
    public static final int TINT_NONE = 0;
    public static final int TINT_GRASS = 1;
    public static final int TINT_FOLIAGE = 2;
    public static final int TINT_DRY_FOLIAGE = 3;
    public static final int TINT_WATER = 4;
    public static final int TINT_KIND_COUNT = 5;

    /** {@code render_kind} values. */
    public static final int RENDER_INVISIBLE = 0;
    public static final int RENDER_SOLID = 1;
    public static final int RENDER_CUTOUT = 2;
    public static final int RENDER_TRANSLUCENT = 3;
    public static final int RENDER_FLUID = 4;

    /** {@code shape_kind} values. */
    public static final int SHAPE_EMPTY = 0;
    public static final int SHAPE_FULL_CUBE = 1;
    public static final int SHAPE_SLAB_BOT = 2;
    public static final int SHAPE_SLAB_TOP = 3;
    public static final int SHAPE_STAIRS = 4;
    public static final int SHAPE_THIN = 5;
    public static final int SHAPE_CROSS_PLANT = 6;
    public static final int SHAPE_FLUID = 7;
    public static final int SHAPE_PARTIAL = 8;

    /** {@code BlockAppearance.flags} bits. */
    public static final int FLAG_FULL_FACE_MASK = 0x003F;
    public static final int FLAG_OCCLUDES = 1 << 6;
    public static final int FLAG_FOLIAGE = 1 << 7;
    public static final int FLAG_SMALL_PLANT = 1 << 8;
    public static final int FLAG_WATERLOGGED = 1 << 9;
    public static final int FLAG_ANIMATED = 1 << 10;
    public static final int FLAG_EMISSIVE = 1 << 11;
    public static final int FLAG_NO_SHADE = 1 << 12;
    public static final int FLAG_MASK = 0x1FFF;

    /** Primary opaque ARGB sentinels returned by the synthetic {@code BlockAndTintGetter} probe. */
    public static final int SENTINEL_GRASS = 0xFF13_579B;
    public static final int SENTINEL_FOLIAGE = 0xFF24_68AC;
    public static final int SENTINEL_DRY_FOLIAGE = 0xFF35_79BD;
    public static final int SENTINEL_WATER = 0xFF46_8ACE;

    /** Secondary opaque ARGB sentinels used to confirm a match is not a colliding constant tint. */
    public static final int SENTINEL_GRASS_ALT = 0xFFEC_A864;
    public static final int SENTINEL_FOLIAGE_ALT = 0xFFDB_9753;
    public static final int SENTINEL_DRY_FOLIAGE_ALT = 0xFFCA_8642;
    public static final int SENTINEL_WATER_ALT = 0xFFB9_7531;

    /** Exact {@code GrassColorModifier.SWAMP} RGB colors from Minecraft {@code 26.4.1}. */
    public static final int SWAMP_GRASS_RGB = 0x006A_7039;
    public static final int SWAMP_GRASS_ALT_RGB = 0x004C_763C;

    private static final double[] SRGB_TO_LINEAR = new double[256];

    static {
        for (int i = 0; i < 256; i++) {
            double c = i / 255.0;
            SRGB_TO_LINEAR[i] = c <= 0.04045 ? (c / 12.92) : Math.pow((c + 0.055) / 1.055, 2.4);
        }
    }

    private BlockAppearanceCodec() {}

    /** Converts an 8-bit sRGB channel ({@code 0..255}) to linear light ({@code 0..1}). */
    public static double srgbToLinear(int channel) {
        return SRGB_TO_LINEAR[channel & 0xFF];
    }

    /** Converts a linear-light channel ({@code 0..1}) to a rounded 8-bit sRGB byte ({@code 0..255}). */
    public static int linearToSrgbByte(double lin) {
        if (!(lin > 0.0)) {
            return 0;
        }
        if (lin >= 1.0) {
            return 255;
        }
        double s = lin <= 0.0031308 ? (lin * 12.92) : (1.055 * Math.pow(lin, 1.0 / 2.4) - 0.055);
        int v = (int) Math.round(s * 255.0);
        return Math.clamp(v, 0, 255);
    }

    /** Packs 8-bit sRGB {@code r, g, b, a} channels into {@code 0xRRGGBBAA}. */
    public static int packRgba(int r, int g, int b, int a) {
        return ((r & 0xFF) << 24) | ((g & 0xFF) << 16) | ((b & 0xFF) << 8) | (a & 0xFF);
    }

    /** Packs linear {@code r, g, b} and linear alpha {@code a} (each in {@code 0..1}) into sRGB {@code 0xRRGGBBAA}. */
    public static int packLinearRgba(double linR, double linG, double linB, double alpha) {
        if (!(alpha > 0.0)) {
            return 0;
        }
        int a = Math.clamp((int) Math.round(Math.min(alpha, 1.0) * 255.0), 0, 255);
        if (a == 0) {
            return 0;
        }
        return packRgba(linearToSrgbByte(linR), linearToSrgbByte(linG), linearToSrgbByte(linB), a);
    }

    /** Converts Minecraft {@code 0xAARRGGBB} (as returned by {@code NativeImage.getPixel}) to {@code 0xRRGGBBAA}. */
    public static int argbToRgba(int argb) {
        return ((argb & 0x00FF_FFFF) << 8) | (argb >>> 24);
    }

    /**
     * Classifies a single-pass {@code BlockTintSource.colorInWorld} result against the four primary
     * sentinels (ignoring the alpha byte). Returns {@link #TINT_NONE} for constant or state tints.
     */
    public static int classifyTint(int argb) {
        return switch (argb & 0x00FF_FFFF) {
            case SENTINEL_GRASS & 0x00FF_FFFF -> TINT_GRASS;
            case SENTINEL_FOLIAGE & 0x00FF_FFFF -> TINT_FOLIAGE;
            case SENTINEL_DRY_FOLIAGE & 0x00FF_FFFF -> TINT_DRY_FOLIAGE;
            case SENTINEL_WATER & 0x00FF_FFFF -> TINT_WATER;
            default -> TINT_NONE;
        };
    }

    /**
     * Confirms a two-pass sentinel probe so a constant tint that happens to equal a primary
     * sentinel is still classified as {@link #TINT_NONE}.
     */
    public static int classifyTintConfirmed(int primaryArgb, int altArgb) {
        int kind = classifyTint(primaryArgb);
        if (kind == TINT_NONE) {
            return TINT_NONE;
        }
        int expectedAlt = switch (kind) {
            case TINT_GRASS -> SENTINEL_GRASS_ALT;
            case TINT_FOLIAGE -> SENTINEL_FOLIAGE_ALT;
            case TINT_DRY_FOLIAGE -> SENTINEL_DRY_FOLIAGE_ALT;
            case TINT_WATER -> SENTINEL_WATER_ALT;
            default -> 0;
        };
        return (altArgb & 0x00FF_FFFF) == (expectedAlt & 0x00FF_FFFF) ? kind : TINT_NONE;
    }

    /** Compact frame-0 sprite thumbnail ({@code <= 16x16}, packed sRGB {@code 0xRRGGBBAA}). */
    public static final class SpriteThumb {
        public final int width;
        public final int height;
        public final int[] rgba;
        public final boolean animated;

        public SpriteThumb(int width, int height, int[] rgba, boolean animated) {
            if (width <= 0 || width > MAX_THUMB_DIM || height <= 0 || height > MAX_THUMB_DIM
                    || rgba == null || rgba.length != width * height) {
                throw new IllegalArgumentException("Invalid SpriteThumb dimensions " + width + "x" + height);
            }
            this.width = width;
            this.height = height;
            this.rgba = rgba;
            this.animated = animated;
        }
    }

    /**
     * Captures a {@code <= 16x16} frame-0 thumbnail from an {@code 0xAARRGGBB} pixel reader,
     * downsampling oversized sprites with alpha-weighted linear-RGB box filtering.
     */
    public static SpriteThumb captureThumbFromArgb(
        int srcW,
        int srcH,
        IntBinaryOperator argbAt,
        boolean animated
    ) {
        if (srcW <= 0 || srcH <= 0 || argbAt == null) {
            return null;
        }
        if (srcW <= MAX_THUMB_DIM && srcH <= MAX_THUMB_DIM) {
            int[] out = new int[srcW * srcH];
            int idx = 0;
            for (int y = 0; y < srcH; y++) {
                for (int x = 0; x < srcW; x++) {
                    out[idx++] = argbToRgba(argbAt.applyAsInt(x, y));
                }
            }
            return new SpriteThumb(srcW, srcH, out, animated);
        }
        int dstW = Math.min(srcW, MAX_THUMB_DIM);
        int dstH = Math.min(srcH, MAX_THUMB_DIM);
        int[] out = new int[dstW * dstH];
        for (int dy = 0; dy < dstH; dy++) {
            int y0 = (int) ((long) dy * srcH / dstH);
            int y1 = Math.max(y0 + 1, (int) ((long) (dy + 1) * srcH / dstH));
            int ny = Math.min(y1 - y0, MAX_CELL_SAMPLES);
            for (int dx = 0; dx < dstW; dx++) {
                int x0 = (int) ((long) dx * srcW / dstW);
                int x1 = Math.max(x0 + 1, (int) ((long) (dx + 1) * srcW / dstW));
                int nx = Math.min(x1 - x0, MAX_CELL_SAMPLES);
                double sumR = 0.0;
                double sumG = 0.0;
                double sumB = 0.0;
                double sumA = 0.0;
                int count = 0;
                for (int sy = 0; sy < ny; sy++) {
                    int py = y0 + (int) (((2L * sy + 1L) * (y1 - y0)) / (2L * ny));
                    if (py >= y1) {
                        py = y1 - 1;
                    }
                    for (int sx = 0; sx < nx; sx++) {
                        int px = x0 + (int) (((2L * sx + 1L) * (x1 - x0)) / (2L * nx));
                        if (px >= x1) {
                            px = x1 - 1;
                        }
                        int argb = argbAt.applyAsInt(px, py);
                        int aByte = argb >>> 24;
                        count++;
                        if (aByte == 0) {
                            continue;
                        }
                        double a = aByte / 255.0;
                        sumA += a;
                        sumR += a * SRGB_TO_LINEAR[(argb >>> 16) & 0xFF];
                        sumG += a * SRGB_TO_LINEAR[(argb >>> 8) & 0xFF];
                        sumB += a * SRGB_TO_LINEAR[argb & 0xFF];
                    }
                }
                if (sumA > 1e-12 && count > 0) {
                    out[dy * dstW + dx] = packLinearRgba(sumR / sumA, sumG / sumA, sumB / sumA, sumA / count);
                }
            }
        }
        return new SpriteThumb(dstW, dstH, out, animated);
    }

    /**
     * Computes the alpha-weighted linear-RGB average and mean alpha coverage over a normalized
     * sprite-local UV rectangle {@code [u0, u1] x [v0, v1]} using exact fractional texel overlap.
     *
     * <p>Writes {@code [linR, linG, linB, meanAlpha]} into {@code out4}.
     */
    public static void averageUvRectLinear(
        SpriteThumb thumb,
        float u0,
        float v0,
        float u1,
        float v1,
        double[] out4
    ) {
        out4[0] = 0.0;
        out4[1] = 0.0;
        out4[2] = 0.0;
        out4[3] = 0.0;
        if (thumb == null) {
            return;
        }
        double cu0 = clampUnit(u0);
        double cu1 = clampUnit(u1);
        double cv0 = clampUnit(v0);
        double cv1 = clampUnit(v1);
        if (cu0 > cu1) {
            double t = cu0;
            cu0 = cu1;
            cu1 = t;
        }
        if (cv0 > cv1) {
            double t = cv0;
            cv0 = cv1;
            cv1 = t;
        }
        int w = thumb.width;
        int h = thumb.height;
        double x0 = cu0 * w;
        double x1 = cu1 * w;
        double y0 = cv0 * h;
        double y1 = cv1 * h;
        if (x1 - x0 <= 1e-6) {
            int ix = Math.clamp((int) Math.floor(x0), 0, w - 1);
            x0 = ix;
            x1 = ix + 1.0;
        }
        if (y1 - y0 <= 1e-6) {
            int iy = Math.clamp((int) Math.floor(y0), 0, h - 1);
            y0 = iy;
            y1 = iy + 1.0;
        }
        int ix0 = Math.clamp((int) Math.floor(x0), 0, w - 1);
        int ix1 = Math.clamp((int) Math.ceil(x1), ix0 + 1, w);
        int iy0 = Math.clamp((int) Math.floor(y0), 0, h - 1);
        int iy1 = Math.clamp((int) Math.ceil(y1), iy0 + 1, h);

        double sumArea = 0.0;
        double sumAlpha = 0.0;
        double sumR = 0.0;
        double sumG = 0.0;
        double sumB = 0.0;
        int[] px = thumb.rgba;
        for (int y = iy0; y < iy1; y++) {
            double wy = Math.min(y + 1.0, y1) - Math.max(y, y0);
            if (wy <= 0.0) {
                continue;
            }
            int row = y * w;
            for (int x = ix0; x < ix1; x++) {
                double wx = Math.min(x + 1.0, x1) - Math.max(x, x0);
                if (wx <= 0.0) {
                    continue;
                }
                double wt = wx * wy;
                sumArea += wt;
                int rgba = px[row + x];
                int aByte = rgba & 0xFF;
                if (aByte == 0) {
                    continue;
                }
                double wa = wt * (aByte / 255.0);
                sumAlpha += wa;
                sumR += wa * SRGB_TO_LINEAR[(rgba >>> 24) & 0xFF];
                sumG += wa * SRGB_TO_LINEAR[(rgba >>> 16) & 0xFF];
                sumB += wa * SRGB_TO_LINEAR[(rgba >>> 8) & 0xFF];
            }
        }
        if (sumArea > 1e-12 && sumAlpha > 1e-12) {
            out4[0] = sumR / sumAlpha;
            out4[1] = sumG / sumAlpha;
            out4[2] = sumB / sumAlpha;
            out4[3] = Math.min(1.0, sumAlpha / sumArea);
        }
    }

    /** Convenience wrapper returning {@link #averageUvRectLinear} packed as sRGB {@code 0xRRGGBBAA}. */
    public static int averageUvRectRgba(SpriteThumb thumb, float u0, float v0, float u1, float v1) {
        double[] out = new double[4];
        averageUvRectLinear(thumb, u0, v0, u1, v1, out);
        return packLinearRgba(out[0], out[1], out[2], out[3]);
    }

    private static double clampUnit(float v) {
        if (!Float.isFinite(v) || v <= 0.0f) {
            return 0.0;
        }
        return v >= 1.0f ? 1.0 : v;
    }

    /**
     * Area-weighted linear-RGB accumulator for one block face, separating the untinted (or
     * constant-pre-tinted) base layer from biome-tinted overlay layers.
     */
    public static final class FaceAccumulator {
        private double baseArea;
        private double baseAlphaArea;
        private double baseR;
        private double baseG;
        private double baseB;
        private final double[] tintArea = new double[TINT_KIND_COUNT];
        private final double[] tintAlphaArea = new double[TINT_KIND_COUNT];
        private final double[] tintR = new double[TINT_KIND_COUNT];
        private final double[] tintG = new double[TINT_KIND_COUNT];
        private final double[] tintB = new double[TINT_KIND_COUNT];

        public void reset() {
            baseArea = 0.0;
            baseAlphaArea = 0.0;
            baseR = 0.0;
            baseG = 0.0;
            baseB = 0.0;
            Arrays.fill(tintArea, 0.0);
            Arrays.fill(tintAlphaArea, 0.0);
            Arrays.fill(tintR, 0.0);
            Arrays.fill(tintG, 0.0);
            Arrays.fill(tintB, 0.0);
        }

        public void addBase(double area, double linR, double linG, double linB, double alpha) {
            if (!(area > 0.0) || !Double.isFinite(area)) {
                return;
            }
            baseArea += area;
            if (alpha > 0.0) {
                double wa = area * Math.min(alpha, 1.0);
                baseAlphaArea += wa;
                baseR += wa * linR;
                baseG += wa * linG;
                baseB += wa * linB;
            }
        }

        public void addTinted(int tintKind, double area, double linR, double linG, double linB, double alpha) {
            if (tintKind <= TINT_NONE || tintKind >= TINT_KIND_COUNT || !(area > 0.0) || !Double.isFinite(area)) {
                return;
            }
            tintArea[tintKind] += area;
            if (alpha > 0.0) {
                double wa = area * Math.min(alpha, 1.0);
                tintAlphaArea[tintKind] += wa;
                tintR[tintKind] += wa * linR;
                tintG[tintKind] += wa * linG;
                tintB[tintKind] += wa * linB;
            }
        }

        public void addFrom(FaceAccumulator other) {
            baseArea += other.baseArea;
            baseAlphaArea += other.baseAlphaArea;
            baseR += other.baseR;
            baseG += other.baseG;
            baseB += other.baseB;
            for (int k = 1; k < TINT_KIND_COUNT; k++) {
                tintArea[k] += other.tintArea[k];
                tintAlphaArea[k] += other.tintAlphaArea[k];
                tintR[k] += other.tintR[k];
                tintG[k] += other.tintG[k];
                tintB[k] += other.tintB[k];
            }
        }

        public boolean hasAnyColor() {
            if (baseAlphaArea > 1e-12) {
                return true;
            }
            for (int k = 1; k < TINT_KIND_COUNT; k++) {
                if (tintAlphaArea[k] > 1e-12) {
                    return true;
                }
            }
            return false;
        }

        public int dominantTintKind() {
            int best = TINT_NONE;
            double bestW = 1e-12;
            for (int k = 1; k < TINT_KIND_COUNT; k++) {
                if (tintAlphaArea[k] > bestW) {
                    bestW = tintAlphaArea[k];
                    best = k;
                }
            }
            return best;
        }

        public int baseRgba() {
            if (baseArea <= 1e-12 || baseAlphaArea <= 1e-12) {
                return 0;
            }
            return packLinearRgba(
                baseR / baseAlphaArea,
                baseG / baseAlphaArea,
                baseB / baseAlphaArea,
                baseAlphaArea / baseArea
            );
        }

        public int tintRgba(int tintKind) {
            if (tintKind <= TINT_NONE || tintKind >= TINT_KIND_COUNT) {
                return 0;
            }
            double aa = tintAlphaArea[tintKind];
            double denom = Math.max(tintArea[tintKind], baseArea);
            if (aa <= 1e-12 || denom <= 1e-12) {
                return 0;
            }
            return packLinearRgba(
                tintR[tintKind] / aa,
                tintG[tintKind] / aa,
                tintB[tintKind] / aa,
                Math.min(1.0, aa / denom)
            );
        }

        /** Returns Porter-Duff combined coverage ({@code ov.a + base.a * (1 - ov.a)}) in {@code 0..1}. */
        public double effectiveAlpha() {
            double ba = (baseArea > 1e-12) ? Math.min(1.0, baseAlphaArea / baseArea) : 0.0;
            int tk = dominantTintKind();
            double ta = 0.0;
            if (tk != TINT_NONE) {
                double denom = Math.max(tintArea[tk], baseArea);
                if (denom > 1e-12) {
                    ta = Math.min(1.0, tintAlphaArea[tk] / denom);
                }
            }
            return ta + ba * (1.0 - ta);
        }
    }

    /** One baked 64-byte {@code BlockAppearance} record. */
    public static final class StateAppearance {
        public final int[] faceRgba = new int[FACE_COUNT];
        public final int[] faceTintRgba = new int[FACE_COUNT];
        public final byte[] faceTintKind = new byte[FACE_COUNT];
        public int renderKind;
        public int shapeKind;
        public int lightEmission;
        public int lightBlock;
        public int opacity;
        public int yMin16;
        public int yMax16;
        public int flags;

        public StateAppearance() {}

        public void reset() {
            Arrays.fill(faceRgba, 0);
            Arrays.fill(faceTintRgba, 0);
            Arrays.fill(faceTintKind, (byte) 0);
            renderKind = 0;
            shapeKind = 0;
            lightEmission = 0;
            lightBlock = 0;
            opacity = 0;
            yMin16 = 0;
            yMax16 = 0;
            flags = 0;
        }
    }

    /** One baked 24-byte {@code BiomeTint} record (all colors packed {@code 0x00RRGGBB}). */
    public record BiomeTintEntry(
        int biomeId,
        int grassRgb,
        int grassAltRgb,
        int foliageRgb,
        int dryFoliageRgb,
        int waterRgb
    ) {}

    /** Writes one 64-byte {@code BlockAppearance} record at {@code dst[off..off+64]}. */
    public static void writeAppearance(byte[] dst, int off, StateAppearance a) {
        if (a == null) {
            Arrays.fill(dst, off, off + MBA1_RECORD_BYTES, (byte) 0);
            return;
        }
        for (int f = 0; f < FACE_COUNT; f++) {
            Xxh64.putLe32(dst, off + f * 4, a.faceRgba[f]);
            int tk = a.faceTintKind[f] & 0xFF;
            if (tk > TINT_WATER) {
                tk = TINT_NONE;
            }
            int tr = tk == TINT_NONE ? 0 : a.faceTintRgba[f];
            Xxh64.putLe32(dst, off + 24 + f * 4, tr);
            dst[off + 48 + f] = (byte) tk;
        }
        int rk = (a.renderKind >= 0 && a.renderKind <= RENDER_FLUID) ? a.renderKind : RENDER_INVISIBLE;
        int sk = (a.shapeKind >= 0 && a.shapeKind <= SHAPE_PARTIAL) ? a.shapeKind : SHAPE_EMPTY;
        int y0 = Math.clamp(a.yMin16, 0, 16);
        int y1 = Math.clamp(a.yMax16, y0, 16);
        dst[off + 54] = (byte) rk;
        dst[off + 55] = (byte) sk;
        dst[off + 56] = (byte) Math.clamp(a.lightEmission, 0, 15);
        dst[off + 57] = (byte) Math.clamp(a.lightBlock, 0, 15);
        dst[off + 58] = (byte) Math.clamp(a.opacity, 0, 255);
        dst[off + 59] = (byte) y0;
        dst[off + 60] = (byte) y1;
        dst[off + 61] = 0;
        int fl = a.flags & FLAG_MASK;
        dst[off + 62] = (byte) (fl & 0xFF);
        dst[off + 63] = (byte) ((fl >>> 8) & 0xFF);
    }

    /** Decodes one 64-byte {@code BlockAppearance} record from {@code src[off..off+64]}. */
    public static StateAppearance decodeAppearance(byte[] src, int off) {
        StateAppearance a = new StateAppearance();
        for (int f = 0; f < FACE_COUNT; f++) {
            a.faceRgba[f] = Xxh64.le32(src, off + f * 4);
            a.faceTintRgba[f] = Xxh64.le32(src, off + 24 + f * 4);
            a.faceTintKind[f] = src[off + 48 + f];
        }
        a.renderKind = src[off + 54] & 0xFF;
        a.shapeKind = src[off + 55] & 0xFF;
        a.lightEmission = src[off + 56] & 0xFF;
        a.lightBlock = src[off + 57] & 0xFF;
        a.opacity = src[off + 58] & 0xFF;
        a.yMin16 = src[off + 59] & 0xFF;
        a.yMax16 = src[off + 60] & 0xFF;
        a.flags = (src[off + 62] & 0xFF) | ((src[off + 63] & 0xFF) << 8);
        return a;
    }

    /**
     * Allocates a pre-sized {@code MBA1} v1 buffer with its header and sorted {@code mod_map}
     * written; callers fill the {@code stateCount} 64-byte records starting at
     * {@link #MBA1_HEADER_BYTES} via {@link #writeAppearance}.
     */
    public static byte[] allocateMba1(long epoch, int stateCount, Map<Integer, Integer> modDefToStateId) {
        if (epoch == 0L || stateCount < 0 || stateCount > MBA1_MAX_STATES) {
            return null;
        }
        List<long[]> modPairs = collectSortedModMap(modDefToStateId, stateCount);
        int modCount = modPairs.size();
        if (modCount > MBA1_MAX_MOD_MAP) {
            return null;
        }
        long total = MBA1_HEADER_BYTES
            + (long) stateCount * MBA1_RECORD_BYTES
            + (long) modCount * MBA1_MOD_MAP_BYTES;
        if (total > MBA1_MAX_BYTES) {
            return null;
        }
        byte[] out = new byte[(int) total];
        Xxh64.putLe32(out, 0, MBA1_MAGIC);
        Xxh64.putLe32(out, 4, MBA1_VERSION);
        Xxh64.putLe32(out, 8, (int) total);
        Xxh64.putLe32(out, 12, stateCount);
        Xxh64.putLe32(out, 16, modCount);
        Xxh64.putLe32(out, 20, 0);
        putLe64(out, 24, epoch);
        int mp = MBA1_HEADER_BYTES + stateCount * MBA1_RECORD_BYTES;
        for (int i = 0; i < modCount; i++) {
            long[] pair = modPairs.get(i);
            Xxh64.putLe32(out, mp, (int) pair[0]);
            Xxh64.putLe32(out, mp + 4, (int) pair[1]);
            mp += MBA1_MOD_MAP_BYTES;
        }
        return out;
    }

    /** Encodes {@code states} and {@code modDefToStateId} into a deterministic {@code MBA1} v1 snapshot. */
    public static byte[] encodeMba1(
        long epoch,
        List<StateAppearance> states,
        Map<Integer, Integer> modDefToStateId
    ) {
        if (states == null) {
            return null;
        }
        int stateCount = states.size();
        byte[] out = allocateMba1(epoch, stateCount, modDefToStateId);
        if (out == null) {
            return null;
        }
        for (int i = 0; i < stateCount; i++) {
            writeAppearance(out, MBA1_HEADER_BYTES + i * MBA1_RECORD_BYTES, states.get(i));
        }
        return out;
    }

    private static List<long[]> collectSortedModMap(Map<Integer, Integer> modDefToStateId, int stateCount) {
        if (modDefToStateId == null || modDefToStateId.isEmpty()) {
            return List.of();
        }
        List<long[]> pairs = new ArrayList<>(modDefToStateId.size());
        for (Map.Entry<Integer, Integer> e : modDefToStateId.entrySet()) {
            Integer k = e.getKey();
            Integer v = e.getValue();
            if (k == null || v == null) {
                continue;
            }
            int defIdx = k.intValue();
            int sid = v.intValue();
            if (defIdx < 0 || (defIdx & ~HostCoreRuntime.MOD_BLOCK_STATE_MASK) != 0) {
                continue;
            }
            if (sid < 0 || sid >= stateCount) {
                continue;
            }
            pairs.add(new long[] { defIdx, sid });
        }
        pairs.sort(Comparator.comparingLong(p -> p[0]));
        return pairs;
    }

    /** Validates the 32-byte {@code MBA1} v1 header and exact payload size. */
    public static boolean hasValidMba1Header(byte[] bytes) {
        if (bytes == null || bytes.length < MBA1_HEADER_BYTES || bytes.length > MBA1_MAX_BYTES) {
            return false;
        }
        if (Xxh64.le32(bytes, 0) != MBA1_MAGIC || Xxh64.le32(bytes, 4) != MBA1_VERSION) {
            return false;
        }
        if (Xxh64.le32(bytes, 8) != bytes.length) {
            return false;
        }
        long stateCount = Integer.toUnsignedLong(Xxh64.le32(bytes, 12));
        long modCount = Integer.toUnsignedLong(Xxh64.le32(bytes, 16));
        if (Xxh64.le32(bytes, 20) != 0 || Xxh64.le64(bytes, 24) == 0L) {
            return false;
        }
        if (stateCount > MBA1_MAX_STATES || modCount > MBA1_MAX_MOD_MAP) {
            return false;
        }
        long expected = MBA1_HEADER_BYTES + stateCount * MBA1_RECORD_BYTES + modCount * MBA1_MOD_MAP_BYTES;
        return expected == bytes.length;
    }

    /** Encodes {@code biomes} sorted by unsigned {@code biomeId} into a deterministic {@code MBT1} v1 snapshot. */
    public static byte[] encodeMbt1(long epoch, List<BiomeTintEntry> biomes) {
        if (epoch == 0L || biomes == null || biomes.size() > MBT1_MAX_BIOMES) {
            return null;
        }
        List<BiomeTintEntry> sorted = new ArrayList<>(biomes.size());
        for (BiomeTintEntry e : biomes) {
            if (e != null) {
                sorted.add(e);
            }
        }
        sorted.sort((a, b) -> Integer.compareUnsigned(a.biomeId(), b.biomeId()));
        // Deduplicate by keeping the last entry for any duplicate biomeId so output is strictly ascending.
        int count = 0;
        for (int i = 0; i < sorted.size(); i++) {
            BiomeTintEntry cur = sorted.get(i);
            if (count > 0 && sorted.get(count - 1).biomeId() == cur.biomeId()) {
                sorted.set(count - 1, cur);
            } else {
                sorted.set(count++, cur);
            }
        }
        long total = MBT1_HEADER_BYTES + (long) count * MBT1_RECORD_BYTES;
        if (total > MBT1_MAX_BYTES) {
            return null;
        }
        byte[] out = new byte[(int) total];
        Xxh64.putLe32(out, 0, MBT1_MAGIC);
        Xxh64.putLe32(out, 4, MBT1_VERSION);
        Xxh64.putLe32(out, 8, (int) total);
        Xxh64.putLe32(out, 12, count);
        Xxh64.putLe32(out, 16, 0);
        Xxh64.putLe32(out, 20, 0);
        putLe64(out, 24, epoch);
        int p = MBT1_HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            BiomeTintEntry e = sorted.get(i);
            Xxh64.putLe32(out, p, e.biomeId());
            Xxh64.putLe32(out, p + 4, e.grassRgb() & 0x00FF_FFFF);
            Xxh64.putLe32(out, p + 8, e.grassAltRgb() & 0x00FF_FFFF);
            Xxh64.putLe32(out, p + 12, e.foliageRgb() & 0x00FF_FFFF);
            Xxh64.putLe32(out, p + 16, e.dryFoliageRgb() & 0x00FF_FFFF);
            Xxh64.putLe32(out, p + 20, e.waterRgb() & 0x00FF_FFFF);
            p += MBT1_RECORD_BYTES;
        }
        return out;
    }

    /** Decodes one 24-byte {@code BiomeTint} record from {@code src[off..off+24]}. */
    public static BiomeTintEntry decodeBiomeTint(byte[] src, int off) {
        return new BiomeTintEntry(
            Xxh64.le32(src, off),
            Xxh64.le32(src, off + 4),
            Xxh64.le32(src, off + 8),
            Xxh64.le32(src, off + 12),
            Xxh64.le32(src, off + 16),
            Xxh64.le32(src, off + 20)
        );
    }

    /** Validates the 32-byte {@code MBT1} v1 header and exact payload size. */
    public static boolean hasValidMbt1Header(byte[] bytes) {
        if (bytes == null || bytes.length < MBT1_HEADER_BYTES || bytes.length > MBT1_MAX_BYTES) {
            return false;
        }
        if (Xxh64.le32(bytes, 0) != MBT1_MAGIC || Xxh64.le32(bytes, 4) != MBT1_VERSION) {
            return false;
        }
        if (Xxh64.le32(bytes, 8) != bytes.length) {
            return false;
        }
        long count = Integer.toUnsignedLong(Xxh64.le32(bytes, 12));
        if (Xxh64.le32(bytes, 16) != 0 || Xxh64.le32(bytes, 20) != 0 || Xxh64.le64(bytes, 24) == 0L) {
            return false;
        }
        if (count > MBT1_MAX_BIOMES) {
            return false;
        }
        return MBT1_HEADER_BYTES + count * MBT1_RECORD_BYTES == bytes.length;
    }

    private static void putLe64(byte[] dst, int off, long v) {
        Xxh64.putLe32(dst, off, (int) v);
        Xxh64.putLe32(dst, off + 4, (int) (v >>> 32));
    }
}
