package com.marrow.mc264;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FlowerPotBlock;

/**
 * Dedicated-server-safe tracker for {@link FlowerPotBlock}'s static {@code POTTED_BY_CONTENT} map
 * (captured via a bytecode tail hook on {@code FlowerPotBlock.<clinit>}, zero reflection) so
 * {@link Mc264RegistrySwap} cleanly restores vanilla entries and removes unloaded
 * {@code BLOCK_BASE_FLOWER_POT} mappings on full rebuild or rollback.
 */
public final class Mc264FlowerPots {
    private static volatile Map<Block, Block> pottedByContent;
    private static volatile Map<Block, Block> vanillaSnapshot;

    private Mc264FlowerPots() {}

    /** Tail hook on {@code FlowerPotBlock.<clinit>} capturing the backing {@code POTTED_BY_CONTENT} map. */
    @SuppressWarnings("unchecked")
    public static void onFlowerPotClinit(Map<?, ?> map) {
        if (map != null) {
            pottedByContent = (Map<Block, Block>) map;
        }
    }

    /** Captures the vanilla {@code POTTED_BY_CONTENT} entries once before Marrow registers mod blocks. */
    static void captureVanillaOnce() {
        if (vanillaSnapshot != null) return;
        Map<Block, Block> map = pottedByContent;
        if (map == null) return;
        synchronized (Mc264FlowerPots.class) {
            if (vanillaSnapshot == null) {
                vanillaSnapshot = new IdentityHashMap<>(map);
            }
        }
    }

    /** Reverts {@code POTTED_BY_CONTENT} to its captured vanilla snapshot (or removes Marrow pots). */
    static void revertToVanilla() {
        Map<Block, Block> map = pottedByContent;
        if (map == null) return;
        Map<Block, Block> snap = vanillaSnapshot;
        if (snap != null) {
            map.clear();
            map.putAll(snap);
        } else {
            map.entrySet().removeIf(e -> e.getValue() instanceof MarrowBlockBases.MarrowFlowerPotBlock);
        }
    }

    /** Returns the currently mapped potted block for {@code plant}, or {@code null} (for tests/diagnostics). */
    static Block lookupPotted(Block plant) {
        Map<Block, Block> map = pottedByContent;
        return map != null ? map.get(plant) : null;
    }
}
