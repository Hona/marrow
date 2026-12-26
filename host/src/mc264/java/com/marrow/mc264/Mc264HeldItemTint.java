package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.EntityRenderStateAccess;
import com.marrow.hostcore.LayeredModelCodec;
import com.marrow.hostcore.WearablesCodec;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.IntPredicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.model.Model;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.client.resources.model.sprite.SpriteId;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;

/**
 * Client-only retained per-mod-slot multiplicative held-item tint table and scoped
 * {@link SubmitNodeCollector} wrapper for {@code Gpu.held_item_tint_set}
 * ({@link WearablesCodec#SYNC_OP_HELD_ITEM_TINT_SET}) on Minecraft {@code 26.4.1}.
 *
 * <p>All render hooks take a single {@code volatile boolean} fast-path branch when no mod holds an
 * active tint. When active, lookups binary-search an immutable sorted {@code long[]} snapshot with
 * zero locking and zero boxing. Each tinted {@link ItemStackRenderState#submit} call receives a
 * short-lived {@link SubmitNodeCollector} wrapper that multiplies colors on both regular item quads
 * (including untinted quads with {@code tintIndex == -1}) and special models (such as shields with
 * banner patterns, tridents, banners, chests, skulls, and decorated pots) before forwarding
 * standard submit nodes to the real collector, so tint never leaks across items or entities and
 * {@code FeatureRenderDispatcher} never observes the wrapper.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}; never loaded on a dedicated
 * server.
 */
public final class Mc264HeldItemTint {
    private static final int NO_TINT_ARGB = 0xFFFF_FFFF;
    private static final int PRUNE_INTERVAL_TICKS = 20;
    private static final int MAX_QUAD_CACHE = 256;
    private static final int MAX_VARIANTS_PER_QUAD = 4;

    private record Snapshot(long[] keys, int[] argb) {}

    private record CachedVariant(int fallbackIdx, boolean translucent, ItemQuads quads) {}

    private static final Snapshot EMPTY_SNAPSHOT = new Snapshot(new long[0], new int[0]);

    private static final Object LOCK = new Object();
    /** Maps packed {@code (mcEntityId, hand)} to insertion-ordered {@code modSlot -> argb} (last writer wins). */
    private static final HashMap<Long, LinkedHashMap<Integer, Integer>> BY_KEY = new HashMap<>();
    private static final HashMap<Integer, Integer> COUNT_BY_SLOT = new HashMap<>();
    private static int totalEntries;
    private static volatile Snapshot snapshot = EMPTY_SNAPSHOT;
    private static volatile boolean hasAny;
    private static int pruneTickCounter;

    private static final Object QUAD_CACHE_LOCK = new Object();
    private static final WeakHashMap<ItemQuads, CachedVariant[]> QUAD_CACHE = new WeakHashMap<>();

    private Mc264HeldItemTint() {}

    static long packKey(int mcEntityId, int hand) {
        return (Integer.toUnsignedLong(mcEntityId) << 1) | (hand & 1L);
    }

    private static int unpackEntityId(long key) {
        return (int) (key >>> 1);
    }

    /** Returns {@code true} when at least one held-item tint override is currently active. */
    static boolean hasAny() {
        return hasAny;
    }

    /** Returns the total number of retained {@code (modSlot, entity, hand)} entries. */
    static int totalEntryCount() {
        synchronized (LOCK) {
            return totalEntries;
        }
    }

    /** Returns the number of distinct active {@code (entity, hand)} keys. */
    static int activeKeyCount() {
        return snapshot.keys.length;
    }

    /** Returns the number of cached {@link ItemQuads} keys. */
    static int quadCacheSize() {
        synchronized (QUAD_CACHE_LOCK) {
            return QUAD_CACHE.size();
        }
    }

    /** Lock-free, zero-allocation lookup returning the effective {@code 0xAARRGGBB} tint, or {@code -1}. */
    static int lookupTintArgb(int mcEntityId, int hand) {
        if (!hasAny || mcEntityId == 0 || (hand != WearablesCodec.HELD_ITEM_TINT_HAND_MAIN
            && hand != WearablesCodec.HELD_ITEM_TINT_HAND_OFF)) {
            return NO_TINT_ARGB;
        }
        Snapshot s = snapshot;
        int idx = Arrays.binarySearch(s.keys, packKey(mcEntityId, hand));
        return idx >= 0 ? s.argb[idx] : NO_TINT_ARGB;
    }

    /** Handles {@link WearablesCodec#SYNC_OP_HELD_ITEM_TINT_SET} (20-byte LE request, 1-byte bool reply). */
    static int handleSyncSet(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WearablesCodec.HELD_ITEM_TINT_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        if (adapter != null) {
            Minecraft mc = adapter.clientInstance();
            if (mc != null && !mc.isSameThread()) {
                out[0] = 0;
                return 1;
            }
        }
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        int hand = in[12] & 0xFF;
        if (in[13] != 0 || in[14] != 0 || in[15] != 0) {
            out[0] = 0;
            return 1;
        }
        int rgba = WearablesCodec.le32(in, 16);
        if (modSlot < 0 || modSlot >= WearablesCodec.MAX_MOD_SLOTS
            || entityBits == 0L
            || (hand != WearablesCodec.HELD_ITEM_TINT_HAND_MAIN && hand != WearablesCodec.HELD_ITEM_TINT_HAND_OFF)) {
            out[0] = 0;
            return 1;
        }
        long gen = entityBits >>> 32;
        int mcId = 0;
        if (gen == 1L) {
            mcId = (int) entityBits;
        } else if (adapter != null) {
            Entity resolved = adapter.resolveClientEntityForGlow(entityBits);
            if (resolved != null) {
                mcId = resolved.getId();
            }
        }
        if (mcId == 0) {
            out[0] = 0;
            return 1;
        }
        out[0] = (byte) (setTint(modSlot, mcId, hand, rgba) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears one mod slot's {@code 0xRRGGBBAA} tint for {@code (mcEntityId, hand)}.
     * Passing {@code 0} or {@code 0xFFFFFFFF} clears the calling slot's entry.
     */
    static boolean setTint(int modSlot, int mcEntityId, int hand, int rgba) {
        if (modSlot < 0 || modSlot >= WearablesCodec.MAX_MOD_SLOTS
            || mcEntityId == 0
            || (hand != WearablesCodec.HELD_ITEM_TINT_HAND_MAIN && hand != WearablesCodec.HELD_ITEM_TINT_HAND_OFF)) {
            return false;
        }
        Long keyObj = Long.valueOf(packKey(mcEntityId, hand));
        Integer slotObj = Integer.valueOf(modSlot);
        if (WearablesCodec.isHeldItemTintClear(rgba)) {
            if (!hasAny) {
                return true;
            }
            synchronized (LOCK) {
                LinkedHashMap<Integer, Integer> owners = BY_KEY.get(keyObj);
                if (owners != null && owners.remove(slotObj) != null) {
                    decrementSlotLocked(slotObj);
                    if (owners.isEmpty()) {
                        BY_KEY.remove(keyObj);
                    }
                    rebuildLocked();
                }
            }
            return true;
        }
        int argb = ClientVfxCodec.rgbaToArgb(rgba);
        synchronized (LOCK) {
            LinkedHashMap<Integer, Integer> owners = BY_KEY.get(keyObj);
            if (owners != null && owners.containsKey(slotObj)) {
                Map.Entry<Integer, Integer> last = owners.lastEntry();
                if (last != null && last.getKey().intValue() == modSlot && last.getValue().intValue() == argb) {
                    return true;
                }
                owners.remove(slotObj);
                owners.put(slotObj, Integer.valueOf(argb));
                rebuildLocked();
                return true;
            }
            Integer curCountObj = COUNT_BY_SLOT.get(slotObj);
            int curCount = curCountObj != null ? curCountObj.intValue() : 0;
            if (curCount >= WearablesCodec.HELD_ITEM_TINT_MAX_PER_SLOT
                || totalEntries >= WearablesCodec.HELD_ITEM_TINT_MAX_GLOBAL) {
                return false;
            }
            if (owners == null) {
                owners = new LinkedHashMap<>();
                BY_KEY.put(keyObj, owners);
            }
            owners.put(slotObj, Integer.valueOf(argb));
            COUNT_BY_SLOT.put(slotObj, Integer.valueOf(curCount + 1));
            totalEntries++;
            rebuildLocked();
            return true;
        }
    }

    /** Thread-safely clears every held-item tint owned by {@code modSlot}. */
    static void clearSlot(int modSlot) {
        if (!hasAny) {
            return;
        }
        Integer slotObj = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            if (!COUNT_BY_SLOT.containsKey(slotObj)) {
                return;
            }
            boolean changed = false;
            Iterator<Map.Entry<Long, LinkedHashMap<Integer, Integer>>> it = BY_KEY.entrySet().iterator();
            while (it.hasNext()) {
                LinkedHashMap<Integer, Integer> owners = it.next().getValue();
                if (owners.remove(slotObj) != null) {
                    totalEntries--;
                    changed = true;
                    if (owners.isEmpty()) {
                        it.remove();
                    }
                }
            }
            COUNT_BY_SLOT.remove(slotObj);
            if (changed) {
                rebuildLocked();
            }
        }
    }

    /** Clears all held-item tints and cached remapped quads (disconnect, level change, pack swap, shutdown). */
    static void reset() {
        synchronized (LOCK) {
            if (!BY_KEY.isEmpty() || !COUNT_BY_SLOT.isEmpty() || totalEntries != 0 || hasAny) {
                BY_KEY.clear();
                COUNT_BY_SLOT.clear();
                totalEntries = 0;
                snapshot = EMPTY_SNAPSHOT;
                hasAny = false;
            }
            pruneTickCounter = 0;
        }
        clearQuadCache();
    }

    /** Clears the bounded remapped {@link ItemQuads} cache (for example after resource reload). */
    static void clearQuadCache() {
        synchronized (QUAD_CACHE_LOCK) {
            QUAD_CACHE.clear();
        }
    }

    /** Tail hook on {@code ClientLevel.removeEntity(int, Entity$RemovalReason)}: prunes removed entity tints. */
    public static void onEntityRemoved(int mcEntityId) {
        if (!hasAny || mcEntityId == 0) {
            return;
        }
        synchronized (LOCK) {
            boolean changed = removeKeyLocked(Long.valueOf(packKey(mcEntityId, WearablesCodec.HELD_ITEM_TINT_HAND_MAIN)));
            changed |= removeKeyLocked(Long.valueOf(packKey(mcEntityId, WearablesCodec.HELD_ITEM_TINT_HAND_OFF)));
            if (changed) {
                rebuildLocked();
            }
        }
    }

    /** Periodic client-tick sweep that prunes entities discarded without {@code ClientLevel.removeEntity}. */
    static void onClientTick(Minecraft mc) {
        if (!hasAny || mc == null) {
            return;
        }
        if (++pruneTickCounter < PRUNE_INTERVAL_TICKS) {
            return;
        }
        pruneTickCounter = 0;
        ClientLevel level = mc.level;
        if (level == null) {
            reset();
            return;
        }
        pruneMissing(eid -> {
            Entity e = level.getEntity(eid);
            return e != null && !e.isRemoved();
        });
    }

    /** Removes all entries whose entity ID fails {@code isAlive}; returns the number of removed keys. */
    static int pruneMissing(IntPredicate isAlive) {
        if (!hasAny || isAlive == null) {
            return 0;
        }
        long[] keys = snapshot.keys;
        int[] dead = null;
        int deadCount = 0;
        int lastChecked = 0;
        boolean lastAlive = true;
        for (int i = 0; i < keys.length; i++) {
            int eid = unpackEntityId(keys[i]);
            if (i == 0 || eid != lastChecked) {
                lastChecked = eid;
                lastAlive = isAlive.test(eid);
                if (!lastAlive) {
                    if (dead == null) {
                        dead = new int[keys.length - i];
                    }
                    dead[deadCount++] = eid;
                }
            }
        }
        if (deadCount == 0) {
            return 0;
        }
        int removedKeys = 0;
        synchronized (LOCK) {
            for (int i = 0; i < deadCount; i++) {
                int eid = dead[i];
                if (removeKeyLocked(Long.valueOf(packKey(eid, WearablesCodec.HELD_ITEM_TINT_HAND_MAIN)))) {
                    removedKeys++;
                }
                if (removeKeyLocked(Long.valueOf(packKey(eid, WearablesCodec.HELD_ITEM_TINT_HAND_OFF)))) {
                    removedKeys++;
                }
            }
            if (removedKeys > 0) {
                rebuildLocked();
            }
        }
        return removedKeys;
    }

    private static boolean removeKeyLocked(Long keyObj) {
        LinkedHashMap<Integer, Integer> owners = BY_KEY.remove(keyObj);
        if (owners == null) {
            return false;
        }
        for (Integer slotObj : owners.keySet()) {
            decrementSlotLocked(slotObj);
        }
        return true;
    }

    private static void decrementSlotLocked(Integer slotObj) {
        totalEntries--;
        Integer cur = COUNT_BY_SLOT.get(slotObj);
        if (cur == null || cur.intValue() <= 1) {
            COUNT_BY_SLOT.remove(slotObj);
        } else {
            COUNT_BY_SLOT.put(slotObj, Integer.valueOf(cur.intValue() - 1));
        }
    }

    private static void rebuildLocked() {
        int n = BY_KEY.size();
        if (n == 0) {
            snapshot = EMPTY_SNAPSHOT;
            hasAny = false;
            return;
        }
        long[] keys = new long[n];
        int i = 0;
        for (Long k : BY_KEY.keySet()) {
            keys[i++] = k.longValue();
        }
        Arrays.sort(keys);
        int[] vals = new int[n];
        for (int j = 0; j < n; j++) {
            LinkedHashMap<Integer, Integer> owners = BY_KEY.get(Long.valueOf(keys[j]));
            Map.Entry<Integer, Integer> last = owners != null ? owners.lastEntry() : null;
            vals[j] = last != null ? last.getValue().intValue() : NO_TINT_ARGB;
        }
        snapshot = new Snapshot(keys, vals);
        hasAny = true;
    }

    // -----------------------------------------------------------------------
    // ClassFileHooker callbacks (single volatile boolean read when inactive)
    // -----------------------------------------------------------------------

    /**
     * Redirect hook for {@code ItemStackRenderState.submit} inside
     * {@code FirstPersonHandsAndItemsRenderer.submitArmWithItem}.
     */
    public static void submitFirstPersonItem(
        ItemStackRenderState itemState,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int lightCoords,
        int overlayCoords,
        int outlineColor,
        PlayerRenderState playerState,
        InteractionHand hand
    ) {
        if (!hasAny || itemState == null || collector == null || hand == null) {
            if (itemState != null) {
                itemState.submit(poseStack, collector, lightCoords, overlayCoords, outlineColor);
            }
            return;
        }
        int eid = 0;
        if (playerState != null && playerState.avatarRenderState != null) {
            AvatarRenderState ars = playerState.avatarRenderState;
            if (ars instanceof EntityRenderStateAccess acc) {
                eid = acc.marrow$entityId();
            }
            if (eid == 0) {
                eid = ars.id;
            }
        }
        if (eid == 0) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                eid = mc.player.getId();
            }
        }
        int handIdx = hand == InteractionHand.OFF_HAND
            ? WearablesCodec.HELD_ITEM_TINT_HAND_OFF
            : WearablesCodec.HELD_ITEM_TINT_HAND_MAIN;
        submitWithTint(itemState, poseStack, collector, lightCoords, overlayCoords, outlineColor,
            lookupTintArgb(eid, handIdx));
    }

    /**
     * Redirect hook for {@code ItemStackRenderState.submit} inside
     * {@code ItemInHandLayer.submitArmWithItem} and {@code PlayerItemInHandLayer.renderItemHeldToEye}.
     */
    public static void submitThirdPersonItem(
        ItemStackRenderState itemState,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int lightCoords,
        int overlayCoords,
        int outlineColor,
        ArmedEntityRenderState entityState,
        HumanoidArm arm
    ) {
        if (!hasAny || itemState == null || collector == null || entityState == null || arm == null) {
            if (itemState != null) {
                itemState.submit(poseStack, collector, lightCoords, overlayCoords, outlineColor);
            }
            return;
        }
        int eid = 0;
        if (entityState instanceof EntityRenderStateAccess acc) {
            eid = acc.marrow$entityId();
        }
        if (eid == 0 && entityState instanceof AvatarRenderState ars) {
            eid = ars.id;
        }
        int handIdx = arm == entityState.mainArm
            ? WearablesCodec.HELD_ITEM_TINT_HAND_MAIN
            : WearablesCodec.HELD_ITEM_TINT_HAND_OFF;
        submitWithTint(itemState, poseStack, collector, lightCoords, overlayCoords, outlineColor,
            lookupTintArgb(eid, handIdx));
    }

    static void submitWithTint(
        ItemStackRenderState itemState,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int lightCoords,
        int overlayCoords,
        int outlineColor,
        int tintArgb
    ) {
        if (tintArgb == NO_TINT_ARGB) {
            itemState.submit(poseStack, collector, lightCoords, overlayCoords, outlineColor);
            return;
        }
        if ((tintArgb >>> 24) == 0) {
            return;
        }
        itemState.submit(poseStack, wrapCollector(collector, tintArgb), lightCoords, overlayCoords, outlineColor);
    }

    /** Wraps {@code delegate} so submitted items, models, and custom geometry are multiplied by {@code tintArgb}. */
    static SubmitNodeCollector wrapCollector(SubmitNodeCollector delegate, int tintArgb) {
        if (delegate == null || tintArgb == NO_TINT_ARGB) {
            return delegate;
        }
        return new TintedSubmitNodeCollector(delegate, tintArgb);
    }

    /**
     * Returns an {@link ItemQuads} copy where untinted (or out-of-range) quads point at
     * {@code fallbackIdx}, and when {@code forceTranslucent} is {@code true}, vanilla cutout item
     * sheets are upgraded to their translucent equivalents.
     */
    static ItemQuads remapQuads(ItemQuads src, int fallbackIdx, boolean forceTranslucent) {
        if (src == null || src.isEmpty()) {
            return src;
        }
        synchronized (QUAD_CACHE_LOCK) {
            CachedVariant[] existing = QUAD_CACHE.get(src);
            if (existing != null) {
                for (CachedVariant v : existing) {
                    if (v.fallbackIdx == fallbackIdx && v.translucent == forceTranslucent) {
                        return v.quads;
                    }
                }
            }
        }
        ItemQuads computed = buildRemappedQuads(src, fallbackIdx, forceTranslucent);
        synchronized (QUAD_CACHE_LOCK) {
            CachedVariant[] existing = QUAD_CACHE.get(src);
            CachedVariant entry = new CachedVariant(fallbackIdx, forceTranslucent, computed);
            if (existing == null) {
                if (QUAD_CACHE.size() >= MAX_QUAD_CACHE) {
                    QUAD_CACHE.clear();
                }
                QUAD_CACHE.put(src, new CachedVariant[] { entry });
            } else {
                for (CachedVariant v : existing) {
                    if (v.fallbackIdx == fallbackIdx && v.translucent == forceTranslucent) {
                        return v.quads;
                    }
                }
                if (existing.length < MAX_VARIANTS_PER_QUAD) {
                    CachedVariant[] next = Arrays.copyOf(existing, existing.length + 1);
                    next[existing.length] = entry;
                    QUAD_CACHE.put(src, next);
                } else {
                    CachedVariant[] next = Arrays.copyOf(existing, existing.length);
                    next[0] = entry;
                    QUAD_CACHE.put(src, next);
                }
            }
        }
        return computed;
    }

    private static ItemQuads buildRemappedQuads(ItemQuads src, int fallbackIdx, boolean forceTranslucent) {
        if (!forceTranslucent) {
            List<BakedQuad> solid = remapList(src.solid(), fallbackIdx, false);
            List<BakedQuad> trans = remapList(src.translucent(), fallbackIdx, false);
            if (solid == src.solid() && trans == src.translucent()) {
                return src;
            }
            if (trans.isEmpty()) {
                return new ItemQuads(solid, solid, List.of());
            }
            if (solid.isEmpty()) {
                return new ItemQuads(trans, List.of(), trans);
            }
            List<BakedQuad> all = remapList(src.all(), fallbackIdx, false);
            return new ItemQuads(all, solid, trans);
        }
        List<BakedQuad> all = src.all();
        List<BakedQuad> remapped = remapList(all, fallbackIdx, true);
        if (remapped == all) {
            return src;
        }
        List<BakedQuad> solid = new ArrayList<>();
        List<BakedQuad> trans = new ArrayList<>();
        for (int i = 0; i < remapped.size(); i++) {
            BakedQuad q = remapped.get(i);
            RenderType rt = q.materialInfo().itemRenderType();
            if (rt != null && rt.hasBlending()) {
                trans.add(q);
            } else {
                solid.add(q);
            }
        }
        if (trans.isEmpty()) {
            return new ItemQuads(remapped, remapped, List.of());
        }
        if (solid.isEmpty()) {
            return new ItemQuads(remapped, List.of(), remapped);
        }
        return new ItemQuads(remapped, List.copyOf(solid), List.copyOf(trans));
    }

    private static List<BakedQuad> remapList(List<BakedQuad> list, int fallbackIdx, boolean forceTranslucent) {
        int n = list.size();
        if (n == 0) {
            return list;
        }
        ArrayList<BakedQuad> out = null;
        for (int i = 0; i < n; i++) {
            BakedQuad q = list.get(i);
            BakedQuad mapped = remapQuad(q, fallbackIdx, forceTranslucent);
            if (mapped != q) {
                if (out == null) {
                    out = new ArrayList<>(n);
                    for (int j = 0; j < i; j++) {
                        out.add(list.get(j));
                    }
                }
                out.add(mapped);
            } else if (out != null) {
                out.add(q);
            }
        }
        return out != null ? List.copyOf(out) : list;
    }

    private static BakedQuad remapQuad(BakedQuad q, int fallbackIdx, boolean forceTranslucent) {
        BakedQuad.MaterialInfo mi = q.materialInfo();
        int ti = mi.tintIndex();
        int newTi = (!mi.isTinted() || ti < 0 || ti >= fallbackIdx) ? fallbackIdx : ti;
        RenderType rt = mi.itemRenderType();
        RenderType rtGlint = mi.itemGlintRenderType();
        RenderType rtGlintSpec = mi.itemGlintSpecialRenderType();
        if (forceTranslucent) {
            rt = toTranslucentItemRenderType(rt);
            rtGlint = toTranslucentItemRenderType(rtGlint);
            rtGlintSpec = toTranslucentItemRenderType(rtGlintSpec);
        }
        if (newTi == ti
            && rt == mi.itemRenderType()
            && rtGlint == mi.itemGlintRenderType()
            && rtGlintSpec == mi.itemGlintSpecialRenderType()) {
            return q;
        }
        BakedQuad.MaterialInfo newMi = new BakedQuad.MaterialInfo(
            mi.sprite(),
            mi.layer(),
            rt,
            rtGlint,
            rtGlintSpec,
            newTi,
            mi.shadeDirectionOverride(),
            mi.lightEmission()
        );
        return new BakedQuad(
            q.position0(),
            q.position1(),
            q.position2(),
            q.position3(),
            q.packedUV0(),
            q.packedUV1(),
            q.packedUV2(),
            q.packedUV3(),
            q.direction(),
            newMi
        );
    }

    static RenderType toTranslucentItemRenderType(RenderType rt) {
        if (rt == null || rt.hasBlending()) {
            return rt;
        }
        if (rt == Sheets.cutoutItemSheet()) return Sheets.translucentItemSheet();
        if (rt == Sheets.cutoutItemGlintSheet()) return Sheets.translucentItemGlintSheet();
        if (rt == Sheets.cutoutItemGlintSpecialSheet()) return Sheets.translucentItemGlintSpecialSheet();
        if (rt == Sheets.cutoutBlockItemSheet()) return Sheets.translucentBlockItemSheet();
        if (rt == Sheets.cutoutBlockItemGlintSheet()) return Sheets.translucentBlockItemGlintSheet();
        if (rt == Sheets.cutoutBlockItemGlintSpecialSheet()) return Sheets.translucentBlockItemGlintSpecialSheet();
        return rt;
    }

    private static int[] multiplyTintLayersWithFallback(int[] tintLayers, int tintArgb) {
        int baseLen = tintLayers != null ? tintLayers.length : 0;
        int[] out = new int[baseLen + 1];
        for (int i = 0; i < baseLen; i++) {
            out[i] = LayeredModelCodec.multiplyArgb(tintLayers[i], tintArgb);
        }
        out[baseLen] = tintArgb;
        return out;
    }

    private static class TintedOrderedCollector implements OrderedSubmitNodeCollector {
        private final OrderedSubmitNodeCollector delegate;
        final int tintArgb;
        private final boolean translucent;

        TintedOrderedCollector(OrderedSubmitNodeCollector delegate, int tintArgb) {
            this.delegate = delegate;
            this.tintArgb = tintArgb;
            this.translucent = (tintArgb >>> 24) < 0xFF;
        }

        @Override
        public void submitShadow(PoseStack poseStack, float radius, List<EntityRenderState.ShadowPiece> pieces) {
            delegate.submitShadow(poseStack, radius, pieces);
        }

        @Override
        public void submitNameTag(
            PoseStack poseStack, Vec3 pos, int yOffset, Component text,
            boolean seeThrough, int lightCoords, CameraRenderState camera
        ) {
            delegate.submitNameTag(poseStack, pos, yOffset, text, seeThrough, lightCoords, camera);
        }

        @Override
        public void submitText(
            PoseStack poseStack, float x, float y, FormattedCharSequence text, boolean dropShadow,
            Font.DisplayMode displayMode, int lightCoords, int color, int backgroundColor, int outlineColor
        ) {
            delegate.submitText(poseStack, x, y, text, dropShadow, displayMode, lightCoords,
                color, backgroundColor, outlineColor);
        }

        @Override
        public void submitTextBackground(
            PoseStack poseStack, float x0, float y0, float x1, float y1,
            int color, Font.DisplayMode displayMode, int lightCoords
        ) {
            delegate.submitTextBackground(poseStack, x0, y0, x1, y1, color, displayMode, lightCoords);
        }

        @Override
        public void submitFlame(PoseStack poseStack, EntityRenderState state, Quaternionf rotation) {
            delegate.submitFlame(poseStack, state, rotation);
        }

        @Override
        public void submitLeash(PoseStack poseStack, EntityRenderState.LeashState leashState) {
            delegate.submitLeash(poseStack, leashState);
        }

        @Override
        public <S> void submitModel(
            Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
            int lightCoords, int overlayCoords, int tintedColor, UvMapping uvMapping, int outlineColor
        ) {
            if (renderType != null && renderType.isOutline()) {
                delegate.submitModel(model, state, poseStack, renderType, lightCoords, overlayCoords,
                    tintedColor, uvMapping, outlineColor);
                return;
            }
            RenderType effectiveRt = renderType;
            if (translucent && effectiveRt != null) {
                if (effectiveRt == RenderTypes.bannerPattern(Sheets.SHIELD_SHEET)) {
                    effectiveRt = RenderTypes.entityTranslucent(Sheets.SHIELD_SHEET);
                } else if (effectiveRt == RenderTypes.bannerPattern(Sheets.BANNER_SHEET)) {
                    effectiveRt = RenderTypes.entityTranslucent(Sheets.BANNER_SHEET);
                }
            }
            int color = LayeredModelCodec.multiplyArgb(tintedColor, tintArgb);
            delegate.submitModel(model, state, poseStack, effectiveRt, lightCoords, overlayCoords,
                color, uvMapping, outlineColor);
        }

        @Override
        public <S> void submitModel(
            Model<? super S> model, S state, PoseStack poseStack, Identifier texture,
            int lightCoords, int overlayCoords, int outlineColor
        ) {
            if (translucent) {
                RenderType rt = model.renderType(texture);
                if (rt != null && !rt.hasBlending()) {
                    rt = RenderTypes.entityTranslucent(texture);
                }
                submitModel(model, state, poseStack, rt, lightCoords, overlayCoords,
                    NO_TINT_ARGB, null, outlineColor);
                return;
            }
            OrderedSubmitNodeCollector.super.submitModel(
                model, state, poseStack, texture, lightCoords, overlayCoords, outlineColor);
        }

        @Override
        public <S> void submitModel(
            Model<S> model, S state, PoseStack poseStack, int lightCoords, int overlayCoords,
            int tintedColor, SpriteId spriteId, SpriteGetter sprites, int outlineColor
        ) {
            if (translucent) {
                RenderType rt = spriteId.renderType(model.renderType());
                if (rt != null && !rt.hasBlending()) {
                    rt = RenderTypes.entityTranslucent(spriteId.atlasLocation());
                }
                submitModel(model, state, poseStack, rt, lightCoords, overlayCoords,
                    tintedColor, sprites.get(spriteId), outlineColor);
                return;
            }
            OrderedSubmitNodeCollector.super.submitModel(
                model, state, poseStack, lightCoords, overlayCoords, tintedColor, spriteId, sprites, outlineColor);
        }

        @Override
        public <S> void submitCrumblingOverlay(
            Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
            int lightCoords, int overlayCoords, int tintedColor,
            ModelFeatureRenderer.CrumblingOverlay crumblingOverlay
        ) {
            delegate.submitCrumblingOverlay(model, state, poseStack, renderType, lightCoords, overlayCoords,
                LayeredModelCodec.multiplyArgb(tintedColor, tintArgb), crumblingOverlay);
        }

        @Override
        public void submitMovingBlock(PoseStack poseStack, MovingBlockRenderState state, int lightCoords) {
            delegate.submitMovingBlock(poseStack, state, lightCoords);
        }

        @Override
        public void submitBlockModel(
            PoseStack poseStack, RenderType renderType, List<BlockStateModelPart> parts,
            int[] tintLayers, int lightCoords, int overlayCoords, int outlineColor
        ) {
            int[] outTints = tintLayers;
            if (tintLayers != null && tintLayers.length > 0) {
                outTints = new int[tintLayers.length];
                for (int i = 0; i < tintLayers.length; i++) {
                    outTints[i] = LayeredModelCodec.multiplyArgb(tintLayers[i], tintArgb);
                }
            }
            delegate.submitBlockModel(poseStack, renderType, parts, outTints, lightCoords, overlayCoords, outlineColor);
        }

        @Override
        public void submitBreakingBlockModel(
            PoseStack poseStack, List<BlockStateModelPart> parts, int progress, boolean flag
        ) {
            delegate.submitBreakingBlockModel(poseStack, parts, progress, flag);
        }

        @Override
        public void submitShapeOutline(
            PoseStack poseStack, VoxelShape shape, RenderType renderType, int color, float lineWidth, boolean flag
        ) {
            delegate.submitShapeOutline(poseStack, shape, renderType, color, lineWidth, flag);
        }

        @Override
        public void submitItem(
            PoseStack poseStack, ItemDisplayContext displayContext, int lightCoords, int overlayCoords,
            int outlineColor, int[] tintLayers, ItemQuads quads, ItemStackRenderState.FoilType foilType
        ) {
            if (quads == null || quads.isEmpty()) {
                delegate.submitItem(poseStack, displayContext, lightCoords, overlayCoords,
                    outlineColor, tintLayers, quads, foilType);
                return;
            }
            int fallbackIdx = tintLayers != null ? tintLayers.length : 0;
            int[] outTints = multiplyTintLayersWithFallback(tintLayers, tintArgb);
            ItemQuads outQuads = remapQuads(quads, fallbackIdx, translucent);
            delegate.submitItem(poseStack, displayContext, lightCoords, overlayCoords,
                outlineColor, outTints, outQuads, foilType);
        }

        @Override
        public void submitCustomGeometry(
            PoseStack poseStack, RenderType renderType, SubmitNodeCollector.CustomGeometryRenderer renderer
        ) {
            if (renderer == null || (renderType != null && renderType.isOutline())) {
                delegate.submitCustomGeometry(poseStack, renderType, renderer);
                return;
            }
            final int argb = this.tintArgb;
            delegate.submitCustomGeometry(poseStack, renderType,
                (pose, vc) -> renderer.render(pose, new TintedVertexConsumer(vc, argb)));
        }

        @Override
        public void submitQuadParticleGroup(QuadParticleRenderState state) {
            delegate.submitQuadParticleGroup(state);
        }

        @Override
        public void submitGizmoPrimitives(
            DrawableGizmoPrimitives.Group group, CameraRenderState camera, boolean flag
        ) {
            delegate.submitGizmoPrimitives(group, camera, flag);
        }
    }

    private static final class TintedSubmitNodeCollector extends TintedOrderedCollector implements SubmitNodeCollector {
        private final SubmitNodeCollector root;

        TintedSubmitNodeCollector(SubmitNodeCollector root, int tintArgb) {
            super(root, tintArgb);
            this.root = root;
        }

        @Override
        public OrderedSubmitNodeCollector order(int order) {
            return new TintedOrderedCollector(root.order(order), tintArgb);
        }
    }

    static final class TintedVertexConsumer implements VertexConsumer {
        private final VertexConsumer delegate;
        private final int tintArgb;
        private final int ta;
        private final int tr;
        private final int tg;
        private final int tb;

        TintedVertexConsumer(VertexConsumer delegate, int tintArgb) {
            this.delegate = delegate;
            this.tintArgb = tintArgb;
            this.ta = (tintArgb >>> 24) & 0xFF;
            this.tr = (tintArgb >>> 16) & 0xFF;
            this.tg = (tintArgb >>> 8) & 0xFF;
            this.tb = tintArgb & 0xFF;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            delegate.addVertex(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            delegate.setColor(
                ((r & 0xFF) * tr + 127) / 255,
                ((g & 0xFF) * tg + 127) / 255,
                ((b & 0xFF) * tb + 127) / 255,
                ((a & 0xFF) * ta + 127) / 255
            );
            return this;
        }

        @Override
        public VertexConsumer setColor(int argb) {
            delegate.setColor(LayeredModelCodec.multiplyArgb(argb, tintArgb));
            return this;
        }

        @Override
        public void addVertex(
            float x, float y, float z, int color, float u, float v,
            int overlayCoords, int lightCoords, float nx, float ny, float nz
        ) {
            delegate.addVertex(x, y, z, LayeredModelCodec.multiplyArgb(color, tintArgb),
                u, v, overlayCoords, lightCoords, nx, ny, nz);
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            delegate.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            delegate.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            delegate.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv3(float u, float v) {
            delegate.setUv3(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            delegate.setNormal(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            delegate.setLineWidth(width);
            return this;
        }
    }
}
