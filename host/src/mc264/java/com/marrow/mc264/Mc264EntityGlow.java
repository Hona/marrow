package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

/**
 * Client-only, per-mod-slot entity glowing outline and hidden render overrides
 * ({@code Gpu.set_entity_glow_overrides} / {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_GLOW_OVERRIDES}
 * and {@code Gpu.set_entity_hidden_overrides} /
 * {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES}).
 *
 * <p>Each override set is backed by an immutable sorted {@code int[]} union snapshot and a
 * {@code volatile boolean} fast-path so {@code Minecraft.shouldEntityAppearGlowing} and
 * {@code EntityRenderDispatcher.shouldRender} stay zero-allocation and lock-free.
 * Auto-cleared on slot disable/quarantine/trap/unload, world swap, disconnect, and shutdown.
 */
public final class Mc264EntityGlow {
    private static final int[] EMPTY_IDS = new int[0];
    private static final OverrideSet GLOW = new OverrideSet();
    private static final OverrideSet HIDDEN = new OverrideSet();

    private Mc264EntityGlow() {}

    /** Lock-free, zero-allocation query called from {@code Minecraft.shouldEntityAppearGlowing}. */
    public static boolean shouldGlow(Entity entity) {
        return GLOW.containsEntity(entity);
    }

    /** Pure glow entity-ID lookup shared with unit tests (no Minecraft bootstrap needed). */
    static boolean shouldGlowId(int mcEntityId) {
        return GLOW.containsId(mcEntityId);
    }

    /** Lock-free, zero-allocation query called from {@code EntityRenderDispatcher.shouldRender}. */
    public static boolean shouldHide(Entity entity) {
        return HIDDEN.containsEntity(entity);
    }

    /** Pure hidden entity-ID lookup shared with unit tests (no Minecraft bootstrap needed). */
    static boolean shouldHideId(int mcEntityId) {
        return HIDDEN.containsId(mcEntityId);
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_GLOW_OVERRIDES}. */
    static int syncSetEntityGlowOverrides(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1) return -1;
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        return syncSetEntityGlowOverridesUnchecked(ad, in, inLen, out, outCap);
    }

    /** Thread-check-free glow handler shared with unit tests. */
    static int syncSetEntityGlowOverridesUnchecked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        return GLOW.syncSetUnchecked(ad, ClientVfxCodec.ENTITY_GLOW_MAX_PER_SLOT, false, in, inLen, out, outCap);
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES}. */
    static int syncSetEntityHiddenOverrides(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1) return -1;
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        return syncSetEntityHiddenOverridesUnchecked(ad, in, inLen, out, outCap);
    }

    /** Thread-check-free hidden handler shared with unit tests. */
    static int syncSetEntityHiddenOverridesUnchecked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        return HIDDEN.syncSetUnchecked(ad, ClientVfxCodec.ENTITY_HIDDEN_MAX_PER_SLOT, true, in, inLen, out, outCap);
    }

    /** Thread-safely clears one mod slot's glowing and hidden overrides. */
    static void clearSlot(int slot) {
        GLOW.clearSlot(slot);
        HIDDEN.clearSlot(slot);
    }

    /** Thread-safely clears all mod slots' glowing and hidden overrides (world swap, disconnect, shutdown). */
    static void reset() {
        GLOW.reset();
        HIDDEN.reset();
    }

    static int activeUnionSize() {
        return GLOW.unionSorted.length;
    }

    static int activeHiddenUnionSize() {
        return HIDDEN.unionSorted.length;
    }

    private static final class OverrideSet {
        private final Object lock = new Object();
        private final HashMap<Integer, int[]> bySlot = new HashMap<>();
        private volatile int[] unionSorted = EMPTY_IDS;
        private volatile boolean hasAny;

        boolean containsEntity(Entity entity) {
            if (!hasAny || entity == null) return false;
            return containsId(entity.getId());
        }

        boolean containsId(int mcEntityId) {
            if (!hasAny) return false;
            int[] snap = unionSorted;
            return snap.length > 0 && Arrays.binarySearch(snap, mcEntityId) >= 0;
        }

        int syncSetUnchecked(
            Mc264Adapter ad, int maxPerSlot, boolean rejectNegativeSlot,
            byte[] in, int inLen, byte[] out, int outCap
        ) {
            if (in == null || inLen < 8 || out == null || outCap < 1) return -1;
            int slot = HostCallCodec.getLe32(in, 0);
            int count = HostCallCodec.getLe32(in, 4);
            if ((rejectNegativeSlot && slot < 0) || count < 0 || count > maxPerSlot || inLen != 8 + count * 8) {
                return -1;
            }
            if (count == 0) {
                clearSlot(slot);
                out[0] = 1;
                return 1;
            }
            int[] tmp = new int[count];
            int n = 0;
            for (int i = 0; i < count; i++) {
                long bits = HostCallCodec.getLe64(in, 8 + i * 8);
                if (bits == 0L) continue;
                long gen = bits >>> 32;
                int mcId = 0;
                if (gen == 1L) {
                    mcId = (int) bits;
                } else if (gen != 0L && ad != null) {
                    Entity resolved = ad.resolveClientEntityForGlow(bits);
                    if (resolved != null) mcId = resolved.getId();
                }
                if (mcId != 0) {
                    tmp[n++] = mcId;
                }
            }
            synchronized (lock) {
                if (n == 0) {
                    bySlot.remove(Integer.valueOf(slot));
                } else {
                    int[] trimmed = n == tmp.length ? tmp : Arrays.copyOf(tmp, n);
                    Arrays.sort(trimmed);
                    bySlot.put(Integer.valueOf(slot), trimmed);
                }
                rebuildLocked();
            }
            out[0] = 1;
            return 1;
        }

        void clearSlot(int slot) {
            synchronized (lock) {
                if (bySlot.remove(Integer.valueOf(slot)) != null) {
                    rebuildLocked();
                }
            }
        }

        void reset() {
            synchronized (lock) {
                if (!bySlot.isEmpty() || hasAny) {
                    bySlot.clear();
                    unionSorted = EMPTY_IDS;
                    hasAny = false;
                }
            }
        }

        private void rebuildLocked() {
            if (bySlot.isEmpty()) {
                unionSorted = EMPTY_IDS;
                hasAny = false;
                return;
            }
            HashSet<Integer> set = new HashSet<>();
            for (int[] arr : bySlot.values()) {
                for (int id : arr) set.add(Integer.valueOf(id));
            }
            if (set.isEmpty()) {
                unionSorted = EMPTY_IDS;
                hasAny = false;
                return;
            }
            int[] out = new int[set.size()];
            int i = 0;
            for (Integer id : set) out[i++] = id.intValue();
            Arrays.sort(out);
            unionSorted = out;
            hasAny = true;
        }
    }
}