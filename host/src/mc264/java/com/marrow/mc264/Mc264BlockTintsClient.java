package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.color.block.BlockTintSources;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Client-only registrar for declarative {@code MEXT}/{@code MBTN} static and {@code MBTP}
 * procedural position-based HSB {@link BlockTintSource} entries on {@link BlockColors}. Only binds
 * to {@link MarrowBlockBases.MarrowBlockRef} blocks so vanilla block colors cannot be overwritten.
 *
 * <p>Procedural HSB sources perform pure arithmetic with zero heap allocations, zero AWT
 * dependencies, and zero FFM upcalls, so they are safe on async chunk-mesh worker threads.
 */
public final class Mc264BlockTintsClient {
    private static volatile BlockColors lastBlockColors;

    private Mc264BlockTintsClient() {}

    /** {@code tailFilterReturn} hook on {@link BlockColors#createDefault()}. */
    public static BlockColors onCreateDefault(BlockColors colors) {
        if (colors == null) return null;
        lastBlockColors = colors;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad != null && ad.runtime() != null) {
            apply(colors, ad.runtime().blockTintDefs(), ad.runtime().blockTintProcDefs());
        }
        return colors;
    }

    /** Re-applies all loaded {@code MBTN} and {@code MBTP} block tints to the active client {@link BlockColors}. */
    public static int applyFromAdapter(Mc264Adapter adapter) {
        if (adapter == null) return 0;
        HostCoreRuntime rt = adapter.runtime();
        if (rt == null || rt.isDedicatedServer()) return 0;
        McntExtDir.BlockTintDef[] defs = rt.blockTintDefs();
        McntExtDir.BlockTintProcDef[] procDefs = rt.blockTintProcDefs();
        if (defs.length == 0 && procDefs.length == 0) return 0;
        Minecraft mc = adapter.clientInstance();
        BlockColors colors = mc != null ? mc.getBlockColors() : lastBlockColors;
        if (colors == null) colors = lastBlockColors;
        if (colors == null) return 0;
        return apply(colors, defs, procDefs);
    }

    /** Registers static {@code MBTN} {@code defs} onto {@code colors}. */
    public static int apply(BlockColors colors, McntExtDir.BlockTintDef[] defs) {
        return apply(colors, defs, null);
    }

    /**
     * Registers static {@code MBTN} and procedural {@code MBTP} tint definitions onto
     * {@code colors}, grouping multi-layer {@code tintindex} entries per block.
     */
    public static int apply(
        BlockColors colors,
        McntExtDir.BlockTintDef[] defs,
        McntExtDir.BlockTintProcDef[] procDefs
    ) {
        if (colors == null) return 0;
        boolean hasStatic = defs != null && defs.length > 0;
        boolean hasProc = procDefs != null && procDefs.length > 0;
        if (!hasStatic && !hasProc) return 0;

        int cap = McntExtDir.BLOCK_TINT_MAX_INDEX + 1;
        HashMap<Long, BlockTintSource[]> byBlock = new HashMap<>();
        if (hasStatic) {
            for (McntExtDir.BlockTintDef d : defs) {
                if (d == null || d.blockHash() == 0L) continue;
                if (d.tintIndex() < 0 || d.tintIndex() > McntExtDir.BLOCK_TINT_MAX_INDEX) continue;
                BlockTintSource src = toTintSource(d.tintKind(), d.tintArgb());
                if (src == null) continue;
                BlockTintSource[] layers = byBlock.computeIfAbsent(
                    Long.valueOf(d.blockHash()), _ -> new BlockTintSource[cap]);
                layers[d.tintIndex()] = src;
            }
        }
        if (hasProc) {
            for (McntExtDir.BlockTintProcDef d : procDefs) {
                if (d == null || d.blockHash() == 0L) continue;
                if (d.tintIndex() < 0 || d.tintIndex() > McntExtDir.BLOCK_TINT_MAX_INDEX) continue;
                BlockTintSource src = toProcTintSource(d);
                if (src == null) continue;
                BlockTintSource[] layers = byBlock.computeIfAbsent(
                    Long.valueOf(d.blockHash()), _ -> new BlockTintSource[cap]);
                layers[d.tintIndex()] = src;
            }
        }
        if (byBlock.isEmpty()) return 0;
        int registered = 0;
        for (Block blk : BuiltInRegistries.BLOCK) {
            if (!(blk instanceof MarrowBlockBases.MarrowBlockRef)) continue;
            Identifier id = BuiltInRegistries.BLOCK.getKey(blk);
            if (id == null) continue;
            BlockTintSource[] layers = byBlock.get(Long.valueOf(Xxh64.hash(id.toString())));
            if (layers == null) continue;
            List<BlockTintSource> list = buildSourceList(layers);
            if (!list.isEmpty()) {
                colors.register(list, blk);
                registered++;
            }
        }
        return registered;
    }

    static List<BlockTintSource> buildLayerList(McntExtDir.BlockTintDef[] layers) {
        BlockTintSource[] srcs = new BlockTintSource[layers.length];
        for (int i = 0; i < layers.length; i++) {
            if (layers[i] != null) {
                srcs[i] = toTintSource(layers[i].tintKind(), layers[i].tintArgb());
            }
        }
        return buildSourceList(srcs);
    }

    static List<BlockTintSource> buildSourceList(BlockTintSource[] layers) {
        int maxIdx = -1;
        for (int i = 0; i < layers.length; i++) {
            if (layers[i] != null) {
                maxIdx = i;
            }
        }
        if (maxIdx < 0) return List.of();
        ArrayList<BlockTintSource> out = new ArrayList<>(maxIdx + 1);
        for (int i = 0; i <= maxIdx; i++) {
            BlockTintSource src = layers[i];
            BlockTintSource base = src != null ? src : BlockTintSources.constant(-1);
            out.add(new LayerOverrideTintSource(i, base));
        }
        return List.copyOf(out);
    }

    /** Wraps a static/procedural {@link BlockTintSource} with per-position layer overrides from {@link Mc264MimicModels}. */
    private record LayerOverrideTintSource(int layer, BlockTintSource base) implements BlockTintSource {
        @Override
        public int color(BlockState state) {
            return base.color(state);
        }

        @Override
        public int colorInWorld(BlockState state, BlockAndTintGetter getter, BlockPos pos) {
            if (Mc264MimicModels.hasAnyLayerTints && pos != null) {
                Mc264MimicModels.TintEntry ov = Mc264MimicModels.layerTintAtActive(pos, layer);
                if (ov != null) {
                    return ov.argb();
                }
            }
            return base.colorInWorld(state, getter, pos);
        }

        @Override
        public int colorAsTerrainParticle(BlockState state, BlockAndTintGetter getter, BlockPos pos) {
            return base.colorAsTerrainParticle(state, getter, pos);
        }
    }

    /** Maps an {@code MBTN} {@code tintKind} and {@code tintArgb} to a vanilla {@link BlockTintSource}. */
    static BlockTintSource toTintSource(int tintKind, int tintArgb) {
        return switch (tintKind) {
            case McntExtDir.BLOCK_TINT_GRASS -> BlockTintSources.grass();
            case McntExtDir.BLOCK_TINT_GRASS_BLOCK -> BlockTintSources.grassBlock();
            case McntExtDir.BLOCK_TINT_FOLIAGE -> BlockTintSources.foliage();
            case McntExtDir.BLOCK_TINT_DRY_FOLIAGE -> BlockTintSources.dryFoliage();
            case McntExtDir.BLOCK_TINT_WATER -> BlockTintSources.water();
            case McntExtDir.BLOCK_TINT_CONSTANT -> BlockTintSources.constant(tintArgb);
            default -> null;
        };
    }

    /** Maps an {@code MBTP} procedural HSB definition to a thread-safe {@link BlockTintSource}. */
    static BlockTintSource toProcTintSource(McntExtDir.BlockTintProcDef d) {
        if (d == null) return null;
        return switch (d.tintKind()) {
            case McntExtDir.BLOCK_TINT_HSB_LINEAR -> d.p3() == 0.0f ? null : new HsbLinearTintSource(
                d.defaultArgb(), d.p0(), d.p1(), d.p2(), d.p3(), d.hueOffset(), d.saturation(), d.brightness());
            case McntExtDir.BLOCK_TINT_HSB_SINE -> (d.p0() == 0.0f || d.p1() == 0.0f) ? null : new HsbSineTintSource(
                d.defaultArgb(), d.p0(), d.p1(), d.p2(), d.p3(), d.hueOffset(), d.saturation(), d.brightness());
            default -> null;
        };
    }

    /** Evaluates {@code BLOCK_TINT_HSB_LINEAR} at block coordinates {@code (x, y, z)}. */
    public static int evalHsbLinear(
        int x, int y, int z,
        double wx, double wy, double wz, double period,
        double hueOffset, float saturation, float brightness
    ) {
        double hue = (wx * x + wy * y + wz * z) / period + hueOffset;
        return hsbToArgb(hue, saturation, brightness);
    }

    /** Evaluates {@code BLOCK_TINT_HSB_SINE} at block coordinates {@code (x, z)}. */
    public static int evalHsbSine(
        int x, int z,
        double sx, double sz, double ampIn, double ampOut,
        double hueOffset, float saturation, float brightness
    ) {
        double hue = Math.sin(x / sx + Math.sin(((double) x + (double) z) / sz) * ampIn) * ampOut + hueOffset;
        return hsbToArgb(hue, saturation, brightness);
    }

    /**
     * Converts {@code (hue, saturation, brightness)} to opaque {@code 0xFFRRGGBB} matching
     * {@code java.awt.Color.HSBtoRGB} without loading AWT. Wraps arbitrary (including negative)
     * {@code hue} in double precision so large world coordinates keep smooth transitions.
     */
    public static int hsbToArgb(double hue, float saturation, float brightness) {
        float s = saturation < 0.0f ? 0.0f : (saturation > 1.0f ? 1.0f : saturation);
        float b = brightness < 0.0f ? 0.0f : (brightness > 1.0f ? 1.0f : brightness);
        if (s == 0.0f || !Double.isFinite(hue)) {
            int g = (int) (b * 255.0f + 0.5f);
            return 0xFF00_0000 | (g << 16) | (g << 8) | g;
        }
        double h = (hue - Math.floor(hue)) * 6.0;
        int sector = (int) h;
        float f = (float) (h - sector);
        float p = b * (1.0f - s);
        float q = b * (1.0f - s * f);
        float t = b * (1.0f - s * (1.0f - f));
        float rf;
        float gf;
        float bf;
        switch (sector) {
            case 0 -> { rf = b; gf = t; bf = p; }
            case 1 -> { rf = q; gf = b; bf = p; }
            case 2 -> { rf = p; gf = b; bf = t; }
            case 3 -> { rf = p; gf = q; bf = b; }
            case 4 -> { rf = t; gf = p; bf = b; }
            default -> { rf = b; gf = p; bf = q; }
        }
        int r = (int) (rf * 255.0f + 0.5f);
        int g = (int) (gf * 255.0f + 0.5f);
        int bl = (int) (bf * 255.0f + 0.5f);
        return 0xFF00_0000 | (r << 16) | (g << 8) | bl;
    }

    private record HsbLinearTintSource(
        int defaultArgb,
        double wx,
        double wy,
        double wz,
        double period,
        double hueOffset,
        float saturation,
        float brightness
    ) implements BlockTintSource {
        @Override
        public int color(BlockState state) {
            return defaultArgb;
        }

        @Override
        public int colorInWorld(BlockState state, BlockAndTintGetter level, BlockPos pos) {
            if (pos == null) return defaultArgb;
            return evalHsbLinear(pos.getX(), pos.getY(), pos.getZ(), wx, wy, wz, period, hueOffset, saturation, brightness);
        }
    }

    private record HsbSineTintSource(
        int defaultArgb,
        double sx,
        double sz,
        double ampIn,
        double ampOut,
        double hueOffset,
        float saturation,
        float brightness
    ) implements BlockTintSource {
        @Override
        public int color(BlockState state) {
            return defaultArgb;
        }

        @Override
        public int colorInWorld(BlockState state, BlockAndTintGetter level, BlockPos pos) {
            if (pos == null) return defaultArgb;
            return evalHsbSine(pos.getX(), pos.getZ(), sx, sz, ampIn, ampOut, hueOffset, saturation, brightness);
        }
    }
}