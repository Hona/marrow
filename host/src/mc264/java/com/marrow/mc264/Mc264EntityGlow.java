package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

/**
 * Client-only, per-mod-slot entity glowing outline overrides ({@code Gpu.set_entity_glow_overrides},
 * {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_GLOW_OVERRIDES}).
 *
 * <p>Backed by an immutable sorted {@code int[]} union snapshot and a {@code volatile boolean}
 * fast-path so {@code Minecraft.shouldEntityAppearGlowing} stays zero-allocation and lock-free.
 * Auto-cleared on slot disable/quarantine/trap/unload, world swap, disconnect, and shutdown.
 */
public final class Mc264EntityGlow {
    private static final int[] EMPTY_IDS = new int[0];
    private static final Object LOCK = new Object();
    private static final HashMap<Integer, int[]> BY_SLOT = new HashMap<>();
    private static volatile int[] unionSorted = EMPTY_IDS;
    private static volatile boolean hasAny;

    private Mc264EntityGlow() {}

    /** Lock-free, zero-allocation query called from {@code Minecraft.shouldEntityAppearGlowing}. */
    public static boolean shouldGlow(Entity entity) {
        if (!hasAny || entity == null) return false;
        return shouldGlowId(entity.getId());
    }

    /** Pure entity-ID lookup shared with unit tests (no Minecraft bootstrap needed). */
    static boolean shouldGlowId(int mcEntityId) {
        if (!hasAny) return false;
        int[] snap = unionSorted;
        return snap.length > 0 && Arrays.binarySearch(snap, mcEntityId) >= 0;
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

    /** Thread-check-free handler shared with unit tests. */
    static int syncSetEntityGlowOverridesUnchecked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 8 || out == null || outCap < 1) return -1;
        int slot = HostCallCodec.getLe32(in, 0);
        int count = HostCallCodec.getLe32(in, 4);
        if (count < 0 || count > ClientVfxCodec.ENTITY_GLOW_MAX_PER_SLOT || inLen != 8 + count * 8) {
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
            } else if (ad != null) {
                Entity resolved = ad.resolveClientEntityForGlow(bits);
                if (resolved != null) mcId = resolved.getId();
            }
            if (mcId != 0) {
                tmp[n++] = mcId;
            }
        }
        synchronized (LOCK) {
            if (n == 0) {
                BY_SLOT.remove(Integer.valueOf(slot));
            } else {
                int[] trimmed = n == tmp.length ? tmp : Arrays.copyOf(tmp, n);
                Arrays.sort(trimmed);
                BY_SLOT.put(Integer.valueOf(slot), trimmed);
            }
            rebuildLocked();
        }
        out[0] = 1;
        return 1;
    }

    /** Thread-safely clears one mod slot's glowing overrides. */
    static void clearSlot(int slot) {
        synchronized (LOCK) {
            if (BY_SLOT.remove(Integer.valueOf(slot)) != null) {
                rebuildLocked();
            }
        }
    }

    /** Thread-safely clears all mod slots' glowing overrides (world swap, disconnect, shutdown). */
    static void reset() {
        synchronized (LOCK) {
            if (!BY_SLOT.isEmpty() || hasAny) {
                BY_SLOT.clear();
                unionSorted = EMPTY_IDS;
                hasAny = false;
            }
        }
    }

    static int activeUnionSize() {
        return unionSorted.length;
    }

    private static void rebuildLocked() {
        if (BY_SLOT.isEmpty()) {
            unionSorted = EMPTY_IDS;
            hasAny = false;
            return;
        }
        HashSet<Integer> set = new HashSet<>();
        for (int[] arr : BY_SLOT.values()) {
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