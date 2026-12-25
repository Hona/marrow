package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.color.block.BlockTintSources;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;

/**
 * Client-only registrar for declarative {@code MEXT}/{@code MBTN} static {@link BlockTintSource}
 * entries on {@link BlockColors}. Only binds to {@link MarrowBlockBases.MarrowBlockRef} blocks so
 * vanilla block colors cannot be overwritten.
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
            apply(colors, ad.runtime().blockTintDefs());
        }
        return colors;
    }

    /** Re-applies all loaded {@code MBTN} block tints to the active client {@link BlockColors}. */
    public static int applyFromAdapter(Mc264Adapter adapter) {
        if (adapter == null) return 0;
        HostCoreRuntime rt = adapter.runtime();
        if (rt == null || rt.isDedicatedServer()) return 0;
        McntExtDir.BlockTintDef[] defs = rt.blockTintDefs();
        if (defs.length == 0) return 0;
        Minecraft mc = adapter.clientInstance();
        BlockColors colors = mc != null ? mc.getBlockColors() : lastBlockColors;
        if (colors == null) colors = lastBlockColors;
        if (colors == null) return 0;
        return apply(colors, defs);
    }

    /** Registers {@code defs} onto {@code colors}, grouping multi-layer {@code tintindex} entries per block. */
    public static int apply(BlockColors colors, McntExtDir.BlockTintDef[] defs) {
        if (colors == null || defs == null || defs.length == 0) return 0;
        HashMap<Long, McntExtDir.BlockTintDef[]> byBlock = new HashMap<>();
        for (McntExtDir.BlockTintDef d : defs) {
            if (d == null || d.blockHash() == 0L) continue;
            if (d.tintIndex() < 0 || d.tintIndex() > McntExtDir.BLOCK_TINT_MAX_INDEX) continue;
            McntExtDir.BlockTintDef[] layers = byBlock.computeIfAbsent(
                Long.valueOf(d.blockHash()), _ -> new McntExtDir.BlockTintDef[McntExtDir.BLOCK_TINT_MAX_INDEX + 1]);
            layers[d.tintIndex()] = d;
        }
        if (byBlock.isEmpty()) return 0;
        int registered = 0;
        for (Block blk : BuiltInRegistries.BLOCK) {
            if (!(blk instanceof MarrowBlockBases.MarrowBlockRef)) continue;
            Identifier id = BuiltInRegistries.BLOCK.getKey(blk);
            if (id == null) continue;
            McntExtDir.BlockTintDef[] layers = byBlock.get(Long.valueOf(Xxh64.hash(id.toString())));
            if (layers == null) continue;
            List<BlockTintSource> list = buildLayerList(layers);
            if (!list.isEmpty()) {
                colors.register(list, blk);
                registered++;
            }
        }
        return registered;
    }

    static List<BlockTintSource> buildLayerList(McntExtDir.BlockTintDef[] layers) {
        int maxIdx = -1;
        for (int i = 0; i < layers.length; i++) {
            if (layers[i] != null && toTintSource(layers[i].tintKind(), layers[i].tintArgb()) != null) {
                maxIdx = i;
            }
        }
        if (maxIdx < 0) return List.of();
        ArrayList<BlockTintSource> out = new ArrayList<>(maxIdx + 1);
        for (int i = 0; i <= maxIdx; i++) {
            McntExtDir.BlockTintDef d = layers[i];
            BlockTintSource src = d != null ? toTintSource(d.tintKind(), d.tintArgb()) : null;
            out.add(src != null ? src : BlockTintSources.constant(-1));
        }
        return List.copyOf(out);
    }

    /** Maps an {@code MBTN} {@code tintKind} and {@code tintArgb} to a vanilla {@link BlockTintSource}. */
    static BlockTintSource toTintSource(int tintKind, int tintArgb) {
        return switch (tintKind) {
            case McntExtDir.BLOCK_TINT_GRASS -> BlockTintSources.grass();
            case McntExtDir.BLOCK_TINT_FOLIAGE -> BlockTintSources.foliage();
            case McntExtDir.BLOCK_TINT_DRY_FOLIAGE -> BlockTintSources.dryFoliage();
            case McntExtDir.BLOCK_TINT_WATER -> BlockTintSources.water();
            case McntExtDir.BLOCK_TINT_CONSTANT -> BlockTintSources.constant(tintArgb);
            default -> null;
        };
    }
}
