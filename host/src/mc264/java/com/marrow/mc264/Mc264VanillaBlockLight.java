package com.marrow.mc264;

import com.marrow.bridge.MarrowBlockStateLightAccess;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import java.lang.invoke.VarHandle;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Dedicated-server-safe, zero-reflection manager for declarative {@code MEXT}/{@code MVBL}
 * vanilla block light-emission overrides on Minecraft {@code 26.4.1}.
 *
 * <p>Mutates {@code BlockBehaviour$BlockStateBase.lightEmission} directly through the
 * {@link MarrowBlockStateLightAccess} interface injected by {@code Mc264Hooks}, adding zero
 * per-call overhead on the lighting hot path. Every modified {@link BlockState} has its original
 * {@code int} light level snapshotted once before mutation and restored cleanly on pack swap,
 * rollback, remote-vanilla suppression, disconnect, and unload.
 */
public final class Mc264VanillaBlockLight {
    private static final Object LOCK = new Object();
    private static final IdentityHashMap<BlockState, Integer> ORIGINAL_BY_STATE = new IdentityHashMap<>();
    private static final TreeMap<String, Integer> ACTIVE_BY_ID = new TreeMap<>();
    private static volatile boolean suppressedForRemoteVanilla;

    private Mc264VanillaBlockLight() {}

    /** Returns {@code true} when {@code BlockStateBase} carries {@link MarrowBlockStateLightAccess}. */
    public static boolean isInstrumented() {
        return Blocks.AIR.defaultBlockState() instanceof MarrowBlockStateLightAccess;
    }

    /** Returns {@code true} while local overrides are suppressed for a remote non-Marrow server. */
    public static boolean isSuppressedForRemoteVanilla() {
        return suppressedForRemoteVanilla;
    }

    /** Updates the remote-vanilla suppression flag without immediately applying overrides. */
    public static void setSuppressedForRemoteVanilla(boolean suppressed) {
        synchronized (LOCK) {
            suppressedForRemoteVanilla = suppressed;
            if (suppressed) {
                revertLocked();
            }
        }
    }

    /**
     * Suppresses local overrides and restores original vanilla light values for a remote server
     * that did not negotiate Marrow pack sync.
     *
     * @return {@code true} if any {@link BlockState} was restored or the flag changed.
     */
    public static boolean suppressForRemoteVanilla() {
        synchronized (LOCK) {
            boolean changed = !suppressedForRemoteVanilla;
            suppressedForRemoteVanilla = true;
            if (revertLocked() > 0) {
                changed = true;
            }
            return changed;
        }
    }

    /**
     * Clears remote-vanilla suppression and applies {@code defs} (for example after disconnecting
     * from a vanilla server or completing a same-pack Marrow handshake).
     *
     * @return number of distinct vanilla blocks with an active override after applying.
     */
    public static int clearRemoteVanillaSuppression(
        McntExtDir.VanillaBlockLightDef[] defs,
        HostDiagRing diag
    ) {
        synchronized (LOCK) {
            suppressedForRemoteVanilla = false;
            return applyLocked(defs, diag);
        }
    }

    /**
     * Reverts any previously applied overrides to their original per-state values and applies
     * {@code defs} (higher light value wins on duplicate block IDs). Leaves vanilla values intact
     * and returns {@code 0} while {@link #isSuppressedForRemoteVanilla()} is {@code true}.
     *
     * @return number of distinct vanilla blocks with an active override.
     */
    public static int apply(McntExtDir.VanillaBlockLightDef[] defs, HostDiagRing diag) {
        synchronized (LOCK) {
            return applyLocked(defs, diag);
        }
    }

    /**
     * Restores every modified {@link BlockState} to its snapshotted original light level.
     *
     * @return number of {@link BlockState} instances restored.
     */
    public static int revertToVanilla() {
        synchronized (LOCK) {
            return revertLocked();
        }
    }

    /** Clears remote-vanilla suppression and restores every modified {@link BlockState}. */
    public static void reset() {
        synchronized (LOCK) {
            suppressedForRemoteVanilla = false;
            revertLocked();
        }
    }

    /** Returns an immutable snapshot of currently active {@code blockId -> light} overrides. */
    public static Map<String, Integer> activeOverrides() {
        synchronized (LOCK) {
            return ACTIVE_BY_ID.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new TreeMap<>(ACTIVE_BY_ID));
        }
    }

    /** Returns the number of {@link BlockState} instances currently holding a non-vanilla value. */
    public static int modifiedStateCount() {
        synchronized (LOCK) {
            return ORIGINAL_BY_STATE.size();
        }
    }

    private static int applyLocked(McntExtDir.VanillaBlockLightDef[] defs, HostDiagRing diag) {
        int reverted = revertLocked();
        if (suppressedForRemoteVanilla || defs == null || defs.length == 0) {
            return 0;
        }
        TreeMap<String, Integer> resolved = new TreeMap<>();
        for (McntExtDir.VanillaBlockLightDef d : defs) {
            if (d == null) {
                continue;
            }
            String idStr = d.blockId();
            int light = d.light();
            if (!McntExtDir.isValidVanillaBlockId(idStr)
                || light < 0
                || light > McntExtDir.VANILLA_BLOCK_LIGHT_MAX) {
                if (diag != null) {
                    diag.warn("MVBL_INVALID", "Skipping invalid vanilla block light override: " + idStr + "=" + light);
                }
                continue;
            }
            Integer prev = resolved.get(idStr);
            if (prev == null || light > prev.intValue()) {
                resolved.put(idStr, Integer.valueOf(light));
            }
        }
        if (resolved.isEmpty()) {
            return 0;
        }
        boolean warnedUninstrumented = false;
        int mutatedStates = 0;
        int appliedBlocks = 0;
        for (Map.Entry<String, Integer> entry : resolved.entrySet()) {
            String idStr = entry.getKey();
            int light = entry.getValue().intValue();
            Identifier id = Identifier.tryParse(idStr);
            // BuiltInRegistries.BLOCK is a DefaultedRegistry (returns AIR for missing keys);
            // always check containsKey so an unknown ID never mutates minecraft:air.
            if (id == null || !"minecraft".equals(id.getNamespace()) || !BuiltInRegistries.BLOCK.containsKey(id)) {
                if (diag != null) {
                    diag.warn("MVBL_UNKNOWN_BLOCK", "Skipping unknown vanilla block for light override: " + idStr);
                }
                continue;
            }
            Block block = BuiltInRegistries.BLOCK.getValue(id);
            boolean blockApplied = false;
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                if (!(state instanceof MarrowBlockStateLightAccess acc)) {
                    if (!warnedUninstrumented) {
                        warnedUninstrumented = true;
                        if (diag != null) {
                            diag.warn("MVBL_UNINSTRUMENTED",
                                "BlockStateBase lacks MarrowBlockStateLightAccess; skipping vanilla block light overrides");
                        }
                    }
                    continue;
                }
                blockApplied = true;
                int orig = state.getLightEmission();
                if (orig != light) {
                    ORIGINAL_BY_STATE.putIfAbsent(state, Integer.valueOf(orig));
                    acc.marrow$setLightEmission(light);
                    mutatedStates++;
                }
            }
            if (blockApplied) {
                ACTIVE_BY_ID.put(idStr, Integer.valueOf(light));
                appliedBlocks++;
            }
        }
        if (mutatedStates > 0 || reverted > 0) {
            VarHandle.fullFence();
        }
        return appliedBlocks;
    }

    private static int revertLocked() {
        ACTIVE_BY_ID.clear();
        if (ORIGINAL_BY_STATE.isEmpty()) {
            return 0;
        }
        int restored = 0;
        for (Map.Entry<BlockState, Integer> entry : ORIGINAL_BY_STATE.entrySet()) {
            BlockState state = entry.getKey();
            if (state instanceof MarrowBlockStateLightAccess acc) {
                acc.marrow$setLightEmission(entry.getValue().intValue());
                restored++;
            }
        }
        ORIGINAL_BY_STATE.clear();
        if (restored > 0) {
            VarHandle.fullFence();
        }
        return restored;
    }
}
