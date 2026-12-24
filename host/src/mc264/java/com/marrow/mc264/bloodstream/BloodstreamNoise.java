package com.marrow.mc264.bloodstream;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Deterministic, clean-room procedural {@code 256x256} tileable noise texture and {@code 1x1}
 * sentinel dummy textures shared across Bloodstream v2 passes.
 *
 * <p>{@code noiseTex} ({@code RGBA8_UNORM}, seamlessly tileable):
 * <ul>
 *   <li>{@code R}: 4-octave tileable 2D gradient/value fBm (cloud base, fog, puddles).</li>
 *   <li>{@code G}: tileable inverted Worley F1 (cloud billows, caustics).</li>
 *   <li>{@code B}: tileable high-frequency Perlin-Worley detail (cloud erosion, micro-ripples).</li>
 *   <li>{@code A}: tileable high-pass R2/blue-noise-like jitter (smooth dithering).</li>
 * </ul>
 */
final class BloodstreamNoise implements AutoCloseable {
    static final int NOISE_SIZE = 256;
    private static final int NOISE_MASK = NOISE_SIZE - 1;
    private static final int USAGE_STATIC = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST;

    private GpuTexture noiseTex;
    private GpuTextureView noiseView;

    private GpuTexture whiteRgba8Tex;
    private GpuTextureView whiteRgba8View;

    private GpuTexture blackRgba8Tex;
    private GpuTextureView blackRgba8View;

    private GpuTexture blackRgba16fTex;
    private GpuTextureView blackRgba16fView;

    private GpuTexture colorShadowDummyTex;
    private GpuTextureView colorShadowDummyView;

    private GpuTexture giDummyTex;
    private GpuTextureView giDummyView;

    private GpuTexture cloudDummyTex;
    private GpuTextureView cloudDummyView;

    private GpuTexture waterMaskDummyTex;
    private GpuTextureView waterMaskDummyView;

    private GpuTexture depthDummyTex;
    private GpuTextureView depthDummyView;

    private GpuTexture exposureDummyTex;
    private GpuTextureView exposureDummyView;

    private GpuTexture bloomDummyTex;
    private GpuTextureView bloomDummyView;

    private boolean initialized;

    void ensureInitialized(GpuDevice device, CommandEncoder encoder) {
        if (initialized) {
            return;
        }
        ByteBuffer noiseData = generateNoiseRgba8();
        noiseTex = device.createTexture("bs_noise_256", USAGE_STATIC, GpuFormat.RGBA8_UNORM, NOISE_SIZE, NOISE_SIZE, 1, 1);
        encoder.writeToTexture(noiseTex, noiseData, 0, 0, 0, 0, NOISE_SIZE, NOISE_SIZE);
        noiseView = device.createTextureView(noiseTex);

        whiteRgba8Tex = create1x1Rgba8(device, encoder, "bs_dummy_white_rgba8", 255, 255, 255, 255);
        whiteRgba8View = device.createTextureView(whiteRgba8Tex);

        blackRgba8Tex = create1x1Rgba8(device, encoder, "bs_dummy_black_rgba8", 0, 0, 0, 0);
        blackRgba8View = device.createTextureView(blackRgba8Tex);

        blackRgba16fTex = create1x1Rgba16f(device, encoder, "bs_dummy_black_rgba16f", 0.0f, 0.0f, 0.0f, 0.0f);
        blackRgba16fView = device.createTextureView(blackRgba16fTex);

        colorShadowDummyTex = create1x1Rgba16f(device, encoder, "bs_dummy_color_shadow", 1.0f, 1.0f, 1.0f, 0.0f);
        colorShadowDummyView = device.createTextureView(colorShadowDummyTex);

        giDummyTex = create1x1Rgba16f(device, encoder, "bs_dummy_gi", 0.0f, 0.0f, 0.0f, 1.0f);
        giDummyView = device.createTextureView(giDummyTex);

        cloudDummyTex = create1x1Rgba16f(device, encoder, "bs_dummy_cloud", 0.0f, 0.0f, 0.0f, 1.0f);
        cloudDummyView = device.createTextureView(cloudDummyTex);

        waterMaskDummyTex = create1x1R32f(device, encoder, "bs_dummy_water_mask", -1.0f);
        waterMaskDummyView = device.createTextureView(waterMaskDummyTex);

        depthDummyTex = create1x1R16f(device, encoder, "bs_dummy_depth_r16f", 60000.0f);
        depthDummyView = device.createTextureView(depthDummyTex);

        exposureDummyTex = create1x1R16f(device, encoder, "bs_dummy_exposure", 1.0f);
        exposureDummyView = device.createTextureView(exposureDummyTex);

        bloomDummyTex = create1x1Rg11b10fZero(device, encoder, "bs_dummy_bloom");
        bloomDummyView = device.createTextureView(bloomDummyTex);

        initialized = true;
    }

    GpuTextureView noise() { return noiseView; }
    GpuTextureView whiteRgba8() { return whiteRgba8View; }
    GpuTextureView blackRgba8() { return blackRgba8View; }
    GpuTextureView blackRgba16f() { return blackRgba16fView; }
    GpuTextureView colorShadowDummy() { return colorShadowDummyView; }
    GpuTextureView giDummy() { return giDummyView; }
    GpuTextureView cloudDummy() { return cloudDummyView; }
    GpuTextureView waterMaskDummy() { return waterMaskDummyView; }
    GpuTextureView depthDummy() { return depthDummyView; }
    GpuTextureView exposureDummy() { return exposureDummyView; }
    GpuTextureView bloomDummy() { return bloomDummyView; }

    private static GpuTexture create1x1Rgba8(
        GpuDevice device, CommandEncoder encoder, String name, int r, int g, int b, int a
    ) {
        GpuTexture tex = device.createTexture(name, USAGE_STATIC, GpuFormat.RGBA8_UNORM, 1, 1, 1, 1);
        ByteBuffer buf = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) r).put((byte) g).put((byte) b).put((byte) a).flip();
        encoder.writeToTexture(tex, buf, 0, 0, 0, 0, 1, 1);
        return tex;
    }

    private static GpuTexture create1x1Rgba16f(
        GpuDevice device, CommandEncoder encoder, String name, float r, float g, float b, float a
    ) {
        GpuTexture tex = device.createTexture(name, USAGE_STATIC, GpuFormat.RGBA16_FLOAT, 1, 1, 1, 1);
        ByteBuffer buf = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort(Float.floatToFloat16(r));
        buf.putShort(Float.floatToFloat16(g));
        buf.putShort(Float.floatToFloat16(b));
        buf.putShort(Float.floatToFloat16(a));
        buf.flip();
        encoder.writeToTexture(tex, buf, 0, 0, 0, 0, 1, 1);
        return tex;
    }

    private static GpuTexture create1x1R32f(
        GpuDevice device, CommandEncoder encoder, String name, float v
    ) {
        GpuTexture tex = device.createTexture(name, USAGE_STATIC, GpuFormat.R32_FLOAT, 1, 1, 1, 1);
        ByteBuffer buf = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(Float.floatToRawIntBits(v)).flip();
        encoder.writeToTexture(tex, buf, 0, 0, 0, 0, 1, 1);
        return tex;
    }

    private static GpuTexture create1x1R16f(
        GpuDevice device, CommandEncoder encoder, String name, float v
    ) {
        GpuTexture tex = device.createTexture(name, USAGE_STATIC, GpuFormat.R16_FLOAT, 1, 1, 1, 1);
        ByteBuffer buf = ByteBuffer.allocateDirect(2).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort(Float.floatToFloat16(v)).flip();
        encoder.writeToTexture(tex, buf, 0, 0, 0, 0, 1, 1);
        return tex;
    }

    private static GpuTexture create1x1Rg11b10fZero(
        GpuDevice device, CommandEncoder encoder, String name
    ) {
        GpuTexture tex = device.createTexture(name, USAGE_STATIC, GpuFormat.RG11B10_FLOAT, 1, 1, 1, 1);
        ByteBuffer buf = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(0).flip();
        encoder.writeToTexture(tex, buf, 0, 0, 0, 0, 1, 1);
        return tex;
    }

    private static ByteBuffer generateNoiseRgba8() {
        int n = NOISE_SIZE;
        float[] white = new float[n * n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                // Seed with R2 low-discrepancy sequence mixed with deterministic hash.
                double r2 = (0.5 + x * 0.7548776662466927 + y * 0.5698402909980532);
                float r2f = (float) (r2 - Math.floor(r2));
                float h = hash2(x, y, 0x9E37_79B9);
                white[y * n + x] = 0.65f * h + 0.35f * r2f;
            }
        }

        // Two-pass separable toroidal Gaussian blur to form a tileable high-pass blue-noise-like channel,
        // then histogram-equalize via 1024-bin CDF so values are strictly uniform on [0, 1].
        float[] tmp = new float[n * n];
        float[] blur = new float[n * n];
        float[] kernel = { 0.06136f, 0.24477f, 0.38774f, 0.24477f, 0.06136f };
        for (int y = 0; y < n; y++) {
            int row = y * n;
            for (int x = 0; x < n; x++) {
                float s = 0.0f;
                for (int k = -2; k <= 2; k++) {
                    s += white[row + ((x + k) & NOISE_MASK)] * kernel[k + 2];
                }
                tmp[row + x] = s;
            }
        }
        for (int y = 0; y < n; y++) {
            int row = y * n;
            for (int x = 0; x < n; x++) {
                float s = 0.0f;
                for (int k = -2; k <= 2; k++) {
                    s += tmp[((y + k) & NOISE_MASK) * n + x] * kernel[k + 2];
                }
                blur[row + x] = s;
            }
        }
        int bins = 1024;
        int[] hist = new int[bins];
        float[] hp = new float[n * n];
        for (int i = 0; i < hp.length; i++) {
            float v = clamp01(0.5f + (white[i] - blur[i]) * 1.35f);
            hp[i] = v;
            int b = Math.min(bins - 1, (int) (v * (bins - 1)));
            hist[b]++;
        }
        float[] cdf = new float[bins];
        int acc = 0;
        float invTotal = 1.0f / (n * n);
        for (int b = 0; b < bins; b++) {
            acc += hist[b];
            cdf[b] = acc * invTotal;
        }

        // Precompute R channel (4-octave tileable gradient Perlin fBm, periods 4, 8, 16, 32)
        // and normalize symmetrically around 0.5 to full [0, 1] (raw fBm only spans ~[-0.59, +0.55]).
        float[] fbmBuf = new float[n * n];
        float invN = 1.0f / n;
        float maxAbsFbm = 1.0e-4f;
        for (int y = 0; y < n; y++) {
            float v = y * invN;
            int row = y * n;
            for (int x = 0; x < n; x++) {
                float u = x * invN;
                float fbm = 0.50f * perlinTile(u, v, 4, 101)
                    + 0.25f * perlinTile(u, v, 8, 211)
                    + 0.15f * perlinTile(u, v, 16, 307)
                    + 0.10f * perlinTile(u, v, 32, 401);
                fbmBuf[row + x] = fbm;
                float a = Math.abs(fbm);
                if (a > maxAbsFbm) {
                    maxAbsFbm = a;
                }
            }
        }
        float fbmScale = 0.5f / maxAbsFbm;

        ByteBuffer out = ByteBuffer.allocateDirect(n * n * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int y = 0; y < n; y++) {
            float v = y * invN;
            for (int x = 0; x < n; x++) {
                float u = x * invN;

                // R: full-range [0, 1] tileable 4-octave Perlin fBm (midpoint stays 0.5).
                float r = clamp01(0.5f + fbmBuf[y * n + x] * fbmScale);

                // G: tileable inverted Worley F1 fBm (periods 6, 12, 24).
                float w0 = 1.0f - worleyF1Tile(u, v, 6, 503);
                float w1 = 1.0f - worleyF1Tile(u, v, 12, 607);
                float w2 = 1.0f - worleyF1Tile(u, v, 24, 709);
                float g = clamp01(w0 * 0.625f + w1 * 0.25f + w2 * 0.125f);

                // B: high-frequency tileable Perlin-Worley detail (periods 16, 32, 64).
                float pHi = 0.5f + 0.5f * (0.55f * perlinTile(u, v, 16, 809)
                    + 0.30f * perlinTile(u, v, 32, 907)
                    + 0.15f * perlinTile(u, v, 64, 1009));
                float wHi = 1.0f - (0.65f * worleyF1Tile(u, v, 16, 1103) + 0.35f * worleyF1Tile(u, v, 32, 1201));
                float b = clamp01(remap(pHi, 1.0f - wHi, 1.0f, 0.0f, 1.0f) * 0.6f + wHi * 0.4f);

                // A: equalized tileable high-pass blue-noise-like jitter.
                int bin = Math.min(bins - 1, (int) (hp[y * n + x] * (bins - 1)));
                float a = clamp01(cdf[bin]);

                out.put((byte) Math.round(r * 255.0f));
                out.put((byte) Math.round(g * 255.0f));
                out.put((byte) Math.round(b * 255.0f));
                out.put((byte) Math.round(a * 255.0f));
            }
        }
        out.flip();
        return out;
    }

    private static float perlinTile(float u, float v, int period, int seed) {
        float x = u * period;
        float y = v * period;
        int x0 = (int) Math.floor(x);
        int y0 = (int) Math.floor(y);
        float fx = x - x0;
        float fy = y - y0;
        int ix0 = Math.floorMod(x0, period);
        int iy0 = Math.floorMod(y0, period);
        int ix1 = (ix0 + 1) % period;
        int iy1 = (iy0 + 1) % period;

        float n00 = gradDot(ix0, iy0, seed, fx, fy);
        float n10 = gradDot(ix1, iy0, seed, fx - 1.0f, fy);
        float n01 = gradDot(ix0, iy1, seed, fx, fy - 1.0f);
        float n11 = gradDot(ix1, iy1, seed, fx - 1.0f, fy - 1.0f);

        float sx = fade(fx);
        float sy = fade(fy);
        float nx0 = n00 + (n10 - n00) * sx;
        float nx1 = n01 + (n11 - n01) * sx;
        return (nx0 + (nx1 - nx0) * sy) * 1.4142f;
    }

    private static float gradDot(int ix, int iy, int seed, float dx, float dy) {
        int h = mixHash(ix, iy, seed) & 7;
        return switch (h) {
            case 0 -> dx;
            case 1 -> -dx;
            case 2 -> dy;
            case 3 -> -dy;
            case 4 -> (dx + dy) * 0.70710678f;
            case 5 -> (-dx + dy) * 0.70710678f;
            case 6 -> (dx - dy) * 0.70710678f;
            default -> (-dx - dy) * 0.70710678f;
        };
    }

    private static float worleyF1Tile(float u, float v, int period, int seed) {
        float x = u * period;
        float y = v * period;
        int cx = (int) Math.floor(x);
        int cy = (int) Math.floor(y);
        float fx = x - cx;
        float fy = y - cy;
        float bestSq = 4.0f;
        for (int dy = -1; dy <= 1; dy++) {
            int ny = Math.floorMod(cy + dy, period);
            for (int dx = -1; dx <= 1; dx++) {
                int nx = Math.floorMod(cx + dx, period);
                float px = dx + hash2(nx, ny, seed);
                float py = dy + hash2(nx, ny, seed ^ 0x51F1_5EED);
                float ddx = px - fx;
                float ddy = py - fy;
                float d2 = ddx * ddx + ddy * ddy;
                if (d2 < bestSq) {
                    bestSq = d2;
                }
            }
        }
        return clamp01((float) Math.sqrt(bestSq));
    }

    private static int mixHash(int x, int y, int seed) {
        int h = x * 0x27D4_EB2D ^ y * 0x1656_67B1 ^ seed * 0x9E37_79B1;
        h ^= h >>> 15;
        h *= 0x85EB_CA6B;
        h ^= h >>> 13;
        h *= 0xC2B2_AE35;
        h ^= h >>> 16;
        return h;
    }

    private static float hash2(int x, int y, int seed) {
        return (mixHash(x, y, seed) >>> 8) * (1.0f / 16777216.0f);
    }

    private static float fade(float t) {
        return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f);
    }

    private static float remap(float v, float inMin, float inMax, float outMin, float outMax) {
        float denom = inMax - inMin;
        if (Math.abs(denom) < 1.0e-5f) {
            return outMin;
        }
        return outMin + ((v - inMin) / denom) * (outMax - outMin);
    }

    private static float clamp01(float v) {
        return v < 0.0f ? 0.0f : Math.min(v, 1.0f);
    }

    @Override
    public void close() {
        noiseView = closeView(noiseView);
        noiseTex = closeTex(noiseTex);
        whiteRgba8View = closeView(whiteRgba8View);
        whiteRgba8Tex = closeTex(whiteRgba8Tex);
        blackRgba8View = closeView(blackRgba8View);
        blackRgba8Tex = closeTex(blackRgba8Tex);
        blackRgba16fView = closeView(blackRgba16fView);
        blackRgba16fTex = closeTex(blackRgba16fTex);
        colorShadowDummyView = closeView(colorShadowDummyView);
        colorShadowDummyTex = closeTex(colorShadowDummyTex);
        giDummyView = closeView(giDummyView);
        giDummyTex = closeTex(giDummyTex);
        cloudDummyView = closeView(cloudDummyView);
        cloudDummyTex = closeTex(cloudDummyTex);
        waterMaskDummyView = closeView(waterMaskDummyView);
        waterMaskDummyTex = closeTex(waterMaskDummyTex);
        depthDummyView = closeView(depthDummyView);
        depthDummyTex = closeTex(depthDummyTex);
        exposureDummyView = closeView(exposureDummyView);
        exposureDummyTex = closeTex(exposureDummyTex);
        bloomDummyView = closeView(bloomDummyView);
        bloomDummyTex = closeTex(bloomDummyTex);
        initialized = false;
    }

    private static GpuTextureView closeView(GpuTextureView v) {
        if (v != null && !v.isClosed()) {
            v.close();
        }
        return null;
    }

    private static GpuTexture closeTex(GpuTexture t) {
        if (t != null && !t.isClosed()) {
            t.close();
        }
        return null;
    }
}