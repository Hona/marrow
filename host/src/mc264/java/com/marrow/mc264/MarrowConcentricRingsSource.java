package com.marrow.mc264;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.atlas.SpriteResourceLoader;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Client-only {@code marrow:concentric_rings} {@link SpriteSource} registered in
 * {@code SpriteSources.bootstrap}. Expands a square {@code *_log_top} sprite (for example
 * {@code 16x16}) into a {@code scale}-times-larger concentric-ring sprite (default {@code 3x},
 * {@code 48x48}) at atlas-stitch time, preserving the outer bark border and mirror-tiling the
 * inner growth rings while respecting active resource packs.
 *
 * <p>Atlas JSON example ({@code assets/minecraft/atlases/blocks.json}):
 * <pre>{@code
 * {
 *   "type": "marrow:concentric_rings",
 *   "source": "minecraft:block/oak_log_top",
 *   "sprite": "mymod:block/oak_branch_rings_thick",
 *   "scale": 3,
 *   "border": 0
 * }
 * }</pre>
 */
public record MarrowConcentricRingsSource(
    Identifier source,
    Identifier sprite,
    int scale,
    int border
) implements SpriteSource {
    /** Registry ID for this sprite source. */
    public static final Identifier ID = Identifier.fromNamespaceAndPath("marrow", "concentric_rings");
    /** Minimum allowed expansion factor. */
    public static final int MIN_SCALE = 2;
    /** Maximum allowed expansion factor. */
    public static final int MAX_SCALE = 4;
    /** Default expansion factor ({@code 16x16 -> 48x48}). */
    public static final int DEFAULT_SCALE = 3;
    /** Minimum allowed square source sprite width/height in pixels. */
    public static final int MIN_SOURCE_SIZE = 8;
    /** Maximum allowed square source sprite width/height in pixels. */
    public static final int MAX_SOURCE_SIZE = 512;
    /** Maximum allowed synthesized output sprite width/height in pixels. */
    public static final int MAX_OUTPUT_SIZE = 1024;

    /** Codec registered under {@code marrow:concentric_rings}. */
    public static final MapCodec<MarrowConcentricRingsSource> MAP_CODEC = RecordCodecBuilder.mapCodec(
        inst -> inst.group(
            Identifier.CODEC.fieldOf("source").forGetter(MarrowConcentricRingsSource::source),
            Identifier.CODEC.fieldOf("sprite").forGetter(MarrowConcentricRingsSource::sprite),
            Codec.intRange(MIN_SCALE, MAX_SCALE).optionalFieldOf("scale", DEFAULT_SCALE)
                .forGetter(MarrowConcentricRingsSource::scale),
            Codec.intRange(0, 64).optionalFieldOf("border", 0)
                .forGetter(MarrowConcentricRingsSource::border)
        ).apply(inst, MarrowConcentricRingsSource::new)
    );

    /** Tail hook on {@code SpriteSources.bootstrap}: registers {@code marrow:concentric_rings}. */
    public static void onSpriteSourcesBootstrap(
        WritableRegistry<MapCodec<? extends SpriteSource>> registry
    ) {
        if (registry == null) return;
        Registry.register(registry, ID, MAP_CODEC);
    }

    @Override
    public void run(ResourceManager resourceManager, Output output) {
        if (resourceManager == null || output == null || source == null || sprite == null) {
            return;
        }
        Identifier fileId = TEXTURE_ID_CONVERTER.idToFile(source);
        Optional<Resource> resOpt = resourceManager.getResource(fileId);
        if (resOpt.isEmpty()) {
            return;
        }
        Resource res = resOpt.get();
        output.add(sprite, new RingsLoader(sprite, res, scale, border));
    }

    @Override
    public MapCodec<? extends SpriteSource> codec() {
        return MAP_CODEC;
    }

    private record RingsLoader(
        Identifier spriteId,
        Resource resource,
        int scale,
        int border
    ) implements DiscardableLoader {
        @Override
        public SpriteContents get(SpriteResourceLoader loader) {
            try (InputStream in = resource.open(); NativeImage src = NativeImage.read(in)) {
                int w = src.getWidth();
                int h = src.getHeight();
                // Animated log-top sprites (for example crimson/warped) stack square frames vertically;
                // take the top square frame when h is an integer multiple of w.
                if (w < MIN_SOURCE_SIZE || w > MAX_SOURCE_SIZE || h < w || (h % w) != 0) {
                    return null;
                }
                if (scale < MIN_SCALE || scale > MAX_SCALE || (long) w * scale > MAX_OUTPUT_SIZE) {
                    return null;
                }
                int[] srcPixels = new int[w * w];
                for (int y = 0; y < w; y++) {
                    int row = y * w;
                    for (int x = 0; x < w; x++) {
                        srcPixels[row + x] = src.getPixel(x, y);
                    }
                }
                int[] dstPixels = synthesizePixels(srcPixels, w, scale, border);
                if (dstPixels == null) {
                    return null;
                }
                int outSize = w * scale;
                NativeImage dst = new NativeImage(NativeImage.Format.RGBA, outSize, outSize, false);
                try {
                    for (int y = 0; y < outSize; y++) {
                        int row = y * outSize;
                        for (int x = 0; x < outSize; x++) {
                            dst.setPixel(x, y, dstPixels[row + x]);
                        }
                    }
                    return new SpriteContents(spriteId, new FrameSize(outSize, outSize), dst);
                } catch (RuntimeException e) {
                    dst.close();
                    return null;
                }
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }
    }

    /**
     * Pure-Java concentric-ring pixel synthesizer (no LWJGL dependency, safe for unit tests).
     *
     * <p>Preserves the outer {@code b}-pixel bark border (where {@code b = border > 0 ? border :
     * max(1, srcSize / 16)}, clamped to {@code [1, srcSize / 2 - 2]}), keeps the inner
     * {@code (srcSize - 2*b)} center pixel-for-pixel identical to {@code src}, and mirror-tiles
     * the growth-ring band outward to fill {@code (srcSize * scale)^2}.
     *
     * @return {@code outSize * outSize} pixel array, or {@code null} for invalid inputs.
     */
    public static int[] synthesizePixels(int[] src, int srcSize, int scale, int border) {
        if (src == null || srcSize < MIN_SOURCE_SIZE || srcSize > MAX_SOURCE_SIZE
            || (srcSize & 1) != 0 || src.length < srcSize * srcSize
            || scale < MIN_SCALE || scale > MAX_SCALE
            || (long) srcSize * scale > MAX_OUTPUT_SIZE) {
            return null;
        }
        int srcHalf = srcSize / 2;
        int maxBorder = srcHalf - 2;
        if (maxBorder < 1) return null;
        int b = border > 0 ? Math.min(border, maxBorder) : Math.clamp(srcSize / 16, 1, maxBorder);
        int innerMax = srcHalf - 1 - b; // >= 1
        int ringMin = Math.min(1, innerMax);
        int span = innerMax - ringMin;
        int outSize = srcSize * scale;
        int outHalf = outSize / 2;
        int[] dst = new int[outSize * outSize];

        for (int oy = 0; oy < outSize; oy++) {
            int row = oy * outSize;
            boolean topEdge = oy < b;
            boolean botEdge = oy >= outSize - b;
            for (int ox = 0; ox < outSize; ox++) {
                boolean leftEdge = ox < b;
                boolean rightEdge = ox >= outSize - b;
                int sx;
                int sy;
                if (topEdge || botEdge || leftEdge || rightEdge) {
                    sx = mapBorderCoord(ox, srcSize, outSize, b);
                    sy = mapBorderCoord(oy, srcSize, outSize, b);
                } else {
                    boolean negX = ox < outHalf;
                    boolean negY = oy < outHalf;
                    int dx = negX ? (outHalf - 1 - ox) : (ox - outHalf);
                    int dy = negY ? (outHalf - 1 - oy) : (oy - outHalf);
                    int r = Math.max(dx, dy);
                    int sr;
                    if (r <= innerMax) {
                        sr = r;
                    } else if (span <= 0) {
                        sr = innerMax;
                    } else {
                        // Ping-pong across [ringMin, innerMax] so rings alternate without repeating the pith.
                        int period = span * 2;
                        int m = (r - ringMin) % period;
                        sr = m <= span ? (ringMin + m) : (innerMax - (m - span));
                    }
                    int sdx;
                    int sdy;
                    if (r <= innerMax) {
                        sdx = dx;
                        sdy = dy;
                    } else if (dx >= dy) {
                        sdx = sr;
                        sdy = (dy * sr + (r >> 1)) / r;
                    } else {
                        sdy = sr;
                        sdx = (dx * sr + (r >> 1)) / r;
                    }
                    sx = negX ? (srcHalf - 1 - sdx) : (srcHalf + sdx);
                    sy = negY ? (srcHalf - 1 - sdy) : (srcHalf + sdy);
                }
                dst[row + ox] = src[sy * srcSize + sx];
            }
        }
        return dst;
    }

    private static int mapBorderCoord(int o, int srcSize, int outSize, int b) {
        if (o < b) return o;
        if (o >= outSize - b) return srcSize - (outSize - o);
        int inner = srcSize - 2 * b;
        return b + ((o - b) % inner);
    }
}