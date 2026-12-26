package com.marrow.mc264;

import com.marrow.hostcore.EntityRenderStateAccess;
import com.marrow.hostcore.MountScreenAccess;
import com.marrow.hostcore.WearablesCodec;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import com.marrow.hostcore.ScreenMetaCodec;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractMountInventoryScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HeadedModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.object.equipment.ElytraModel;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EquineRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.entity.state.WolfRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.equipment.Equippable;

/**
 * Client-only retained 3D bone-attached worn-accessory renderer, cosmetic equipment override table,
 * {@code Ui.open_vanilla_screen} driver, and {@code Ui.menu_mount_entity} lookup for Minecraft
 * {@code 26.4.1}.
 *
 * <p>All render hooks take a single {@code volatile int == 0} fast-path branch when no mod has
 * registered attachments or cosmetic overrides. Listed in
 * {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264Wearables {
    private static final int FULL_BRIGHT = 0x00F0_00F0;
    private static volatile ItemDisplayContext[] displayContexts;

    private static ItemDisplayContext displayContext(int idx) {
        ItemDisplayContext[] arr = displayContexts;
        if (arr == null) {
            arr = ItemDisplayContext.values();
            displayContexts = arr;
        }
        return (idx >= 0 && idx < arr.length) ? arr[idx] : ItemDisplayContext.NONE;
    }

    record Attachment(
        int bone,
        int kind,
        int displayCtx,
        int flags,
        long itemHash,
        int metaId,
        float tx, float ty, float tz,
        float rx, float ry, float rz,
        float sx, float sy, float sz,
        int tintRgba
    ) {}

    record EquipOverride(int ownerSlot, int mode, long itemHash, int metaId) {}

    private static final class EntityWearableState {
        final TreeMap<Integer, Attachment[]> byMod = new TreeMap<>();
        final EquipOverride[] overrides = new EquipOverride[WearablesCodec.EQUIP_SLOT_COUNT];
        volatile Attachment[] merged = new Attachment[0];
        volatile boolean hideCape;
        volatile boolean hasOverrides;

        void rebuild() {
            List<Attachment> list = new ArrayList<>();
            boolean hc = false;
            for (Attachment[] arr : byMod.values()) {
                for (Attachment a : arr) {
                    list.add(a);
                    if ((a.flags & WearablesCodec.ATTACH_FLAG_HIDE_CAPE) != 0) {
                        hc = true;
                    }
                }
            }
            this.merged = list.toArray(new Attachment[0]);
            this.hideCape = hc;
            boolean ov = false;
            for (EquipOverride eo : overrides) {
                if (eo != null) {
                    ov = true;
                    break;
                }
            }
            this.hasOverrides = ov;
        }

        boolean isEmpty() {
            return merged.length == 0 && !hasOverrides;
        }
    }

    private static final ConcurrentHashMap<Integer, EntityWearableState> STATES = new ConcurrentHashMap<>();
    private static volatile int activeEntityCount;
    private static volatile Mc264Adapter boundAdapter;

    private static volatile ItemModelResolver cachedItemResolver;
    private static volatile EquipmentLayerRenderer cachedEquipRenderer;
    private static volatile EntityModelSet cachedModelSet;
    private static ElytraModel cachedElytraModel;
    private static ElytraModel cachedElytraBabyModel;
    private static EntityModelSet elytraModelOwner;

    private static volatile WeakReference<Screen> lastParentScreen = new WeakReference<>(null);

    private Mc264Wearables() {}

    static void bind(Mc264Adapter adapter) {
        boundAdapter = adapter;
    }

    static void reset() {
        Mc264EntityTraits.resetRemoteClient();
        Mc264HeldItemTint.reset();
        STATES.clear();
        activeEntityCount = 0;
        lastParentScreen = new WeakReference<>(null);
    }

    static void captureParentScreen(Screen current) {
        if (current != null && !MarrowScreen.isInstance(current)) {
            lastParentScreen = new WeakReference<>(current);
        }
    }

    static void clearSlot(int modSlot) {
        Mc264HeldItemTint.clearSlot(modSlot);
        clearWearablesOnly(modSlot);
    }

    private static void clearWearablesOnly(int modSlot) {
        if (activeEntityCount == 0) {
            return;
        }
        Integer key = Integer.valueOf(modSlot);
        for (Map.Entry<Integer, EntityWearableState> e : STATES.entrySet()) {
            EntityWearableState st = e.getValue();
            synchronized (st) {
                boolean changed = st.byMod.remove(key) != null;
                for (int i = 0; i < st.overrides.length; i++) {
                    EquipOverride eo = st.overrides[i];
                    if (eo != null && eo.ownerSlot == modSlot) {
                        st.overrides[i] = null;
                        changed = true;
                    }
                }
                if (changed) {
                    st.rebuild();
                    if (st.isEmpty()) {
                        STATES.remove(e.getKey(), st);
                    }
                }
            }
        }
        activeEntityCount = STATES.size();
    }

    static int activeEntityCount() {
        return activeEntityCount;
    }

    static int handleSyncCall(Mc264Adapter adapter, int op, byte[] in, int inLen, byte[] out, int outCap) {
        boundAdapter = adapter;
        return switch (op) {
            case WearablesCodec.SYNC_OP_ATTACHMENTS_SET -> opAttachmentsSet(in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_EQUIP_OVERRIDE -> opEquipOverride(in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_ATTACHMENTS_CLEAR -> opAttachmentsClear(in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_WEARABLES_CLEAR_SLOT -> {
                if (inLen != 4) yield -1;
                clearSlot(WearablesCodec.le32(in, 0));
                yield replyBool(out, outCap, true);
            }
            case WearablesCodec.SYNC_OP_MENU_MOUNT_ENTITY -> opMenuMountEntity(adapter, out, outCap);
            case WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET -> Mc264HeldItemTint.handleSyncSet(adapter, in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (outCap < 1) return -1;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    static Attachment decodeAttachment(byte[] in, int off) {
        int bone = in[off] & 0xFF;
        int kind = in[off + 1] & 0xFF;
        int dctx = in[off + 2] & 0xFF;
        int flags = in[off + 3] & 0xFF;
        if (bone > WearablesCodec.BONE_MAX
            || (kind != WearablesCodec.ATTACH_KIND_ITEM
                && kind != WearablesCodec.ATTACH_KIND_WINGS
                && kind != WearablesCodec.ATTACH_KIND_HEAD_BANNER)
            || dctx > WearablesCodec.DISPLAY_CTX_MAX
            || (flags & ~WearablesCodec.ATTACH_FLAG_MASK) != 0) {
            return null;
        }
        int metaId = WearablesCodec.le32(in, off + 4);
        long itemHash = WearablesCodec.le64(in, off + 8);
        float tx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 16));
        float ty = Float.intBitsToFloat(WearablesCodec.le32(in, off + 20));
        float tz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 24));
        float rx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 28));
        float ry = Float.intBitsToFloat(WearablesCodec.le32(in, off + 32));
        float rz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 36));
        float sx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 40));
        float sy = Float.intBitsToFloat(WearablesCodec.le32(in, off + 44));
        float sz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 48));
        int tint = WearablesCodec.le32(in, off + 52);
        if (!Float.isFinite(tx) || !Float.isFinite(ty) || !Float.isFinite(tz)
            || !Float.isFinite(rx) || !Float.isFinite(ry) || !Float.isFinite(rz)
            || !Float.isFinite(sx) || !Float.isFinite(sy) || !Float.isFinite(sz)) {
            return null;
        }
        if (Math.abs(sx) > 16.0f || Math.abs(sy) > 16.0f || Math.abs(sz) > 16.0f
            || Math.abs(tx) > 16.0f || Math.abs(ty) > 16.0f || Math.abs(tz) > 16.0f) {
            return null;
        }
        return new Attachment(bone, kind, dctx, flags, itemHash, metaId, tx, ty, tz, rx, ry, rz, sx, sy, sz, tint);
    }

    private static int opAttachmentsSet(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 16) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        int count = WearablesCodec.le32(in, 12);
        if (entityBits == 0L || count < 0 || count > WearablesCodec.MAX_ATTACHMENTS_PER_ENTITY_MOD
            || inLen != 16 + count * WearablesCodec.ATTACHMENT_BYTES) {
            return replyBool(out, outCap, false);
        }
        int eid = (int) entityBits;
        if (count == 0) {
            removeModAttachments(eid, modSlot);
            return replyBool(out, outCap, true);
        }
        Attachment[] arr = new Attachment[count];
        for (int i = 0; i < count; i++) {
            Attachment a = decodeAttachment(in, 16 + i * WearablesCodec.ATTACHMENT_BYTES);
            if (a == null) {
                return replyBool(out, outCap, false);
            }
            arr[i] = a;
        }
        Integer eKey = Integer.valueOf(eid);
        if (!STATES.containsKey(eKey) && STATES.size() >= WearablesCodec.MAX_TRACKED_ENTITIES) {
            return replyBool(out, outCap, false);
        }
        EntityWearableState st = STATES.computeIfAbsent(eKey, k -> new EntityWearableState());
        synchronized (st) {
            st.byMod.put(Integer.valueOf(modSlot), arr);
            st.rebuild();
        }
        activeEntityCount = STATES.size();
        return replyBool(out, outCap, true);
    }

    private static void removeModAttachments(int eid, int modSlot) {
        Integer eKey = Integer.valueOf(eid);
        EntityWearableState st = STATES.get(eKey);
        if (st == null) return;
        synchronized (st) {
            if (st.byMod.remove(Integer.valueOf(modSlot)) != null) {
                st.rebuild();
                if (st.isEmpty()) {
                    STATES.remove(eKey, st);
                }
            }
        }
        activeEntityCount = STATES.size();
    }

    private static int opEquipOverride(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 28) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        int eqSlot = in[12] & 0xFF;
        int mode = in[13] & 0xFF;
        long itemHash = WearablesCodec.le64(in, 16);
        int metaId = WearablesCodec.le32(in, 24);
        if (entityBits == 0L || eqSlot < WearablesCodec.EQUIP_SLOT_FEET || eqSlot >= WearablesCodec.EQUIP_SLOT_COUNT
            || mode > WearablesCodec.EQUIP_OVERRIDE_REPLACE) {
            return replyBool(out, outCap, false);
        }
        Integer eKey = Integer.valueOf((int) entityBits);
        if (mode == WearablesCodec.EQUIP_OVERRIDE_CLEAR) {
            EntityWearableState st = STATES.get(eKey);
            if (st != null) {
                synchronized (st) {
                    EquipOverride cur = st.overrides[eqSlot];
                    if (cur != null && cur.ownerSlot == modSlot) {
                        st.overrides[eqSlot] = null;
                        st.rebuild();
                        if (st.isEmpty()) STATES.remove(eKey, st);
                    }
                }
                activeEntityCount = STATES.size();
            }
            return replyBool(out, outCap, true);
        }
        if (!STATES.containsKey(eKey) && STATES.size() >= WearablesCodec.MAX_TRACKED_ENTITIES) {
            return replyBool(out, outCap, false);
        }
        EntityWearableState st = STATES.computeIfAbsent(eKey, k -> new EntityWearableState());
        synchronized (st) {
            st.overrides[eqSlot] = new EquipOverride(modSlot, mode, itemHash, metaId);
            st.rebuild();
        }
        activeEntityCount = STATES.size();
        return replyBool(out, outCap, true);
    }

    private static int opAttachmentsClear(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 12) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        if (entityBits == 0L) {
            clearWearablesOnly(modSlot);
        } else {
            Integer eKey = Integer.valueOf((int) entityBits);
            EntityWearableState st = STATES.get(eKey);
            if (st != null) {
                synchronized (st) {
                    st.byMod.remove(Integer.valueOf(modSlot));
                    for (int i = 0; i < st.overrides.length; i++) {
                        if (st.overrides[i] != null && st.overrides[i].ownerSlot == modSlot) {
                            st.overrides[i] = null;
                        }
                    }
                    st.rebuild();
                    if (st.isEmpty()) STATES.remove(eKey, st);
                }
                activeEntityCount = STATES.size();
            }
        }
        return replyBool(out, outCap, true);
    }

    private static int opMenuMountEntity(Mc264Adapter adapter, byte[] out, int outCap) {
        if (outCap < 9) return -1;
        out[0] = 0;
        WearablesCodec.putLe64(out, 1, 0L);
        Minecraft mc = adapter != null ? adapter.clientInstance() : Minecraft.getInstance();
        if (mc != null && mc.gui != null && mc.gui.screen() instanceof AbstractMountInventoryScreen<?> ams
            && ams instanceof MountScreenAccess acc
            && acc.marrow$mount() instanceof LivingEntity mount) {
            out[0] = 1;
            WearablesCodec.putLe64(out, 1, Mc264Adapter.liveEntityId(mount.getId()));
        }
        return 9;
    }

    /** Opens an inventory or parent-return vanilla screen for {@code Ui.open_vanilla_screen}, replacing any active {@link MarrowScreen}. */
    static void openReplacingVanillaScreen(Minecraft mc, Mc264Adapter adapter, int kind) {
        if (mc == null || mc.gui == null) {
            return;
        }
        if (kind == ScreenMetaCodec.VANILLA_RETURN_PARENT) {
            Screen fallback = lastParentScreen.get();
            lastParentScreen = new WeakReference<>(null);
            if (MarrowScreen.isInstance(mc.gui.screen())) {
                if (!MarrowScreen.close(mc) && fallback != null && !MarrowScreen.isInstance(fallback)) {
                    mc.gui.setScreen(fallback);
                }
                if (adapter != null) adapter.syncScreenOpenFlag(mc);
            }
            return;
        }
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        Screen target;
        if (kind == ScreenMetaCodec.VANILLA_CREATIVE_OR_INVENTORY
            && player.hasInfiniteMaterials() && player.connection != null) {
            target = new CreativeModeInventoryScreen(
                player,
                player.connection.enabledFeatures(),
                Boolean.TRUE.equals(mc.options.operatorItemsTab().get())
            );
        } else {
            target = new InventoryScreen(player);
        }
        lastParentScreen = new WeakReference<>(null);
        mc.gui.setScreen(target);
        if (adapter != null) adapter.syncScreenOpenFlag(mc);
    }

    // -----------------------------------------------------------------------
    // ClassFileHooker callbacks (all zero-tax when activeEntityCount == 0)
    // -----------------------------------------------------------------------

    /** Tail hook on {@code LivingEntityRenderer.<init>}: captures shared client render helpers. */
    public static void onLivingRendererInit(EntityRendererProvider.Context ctx) {
        if (ctx == null) return;
        cachedItemResolver = ctx.getItemModelResolver();
        cachedEquipRenderer = ctx.getEquipmentRenderer();
        cachedModelSet = ctx.getModelSet();
    }

    /** Head hook on {@code LivingEntityRenderer.submit}: applies cosmetic equipment overrides & cape hide. */
    public static void onBeforeLivingSubmit(LivingEntityRenderState state) {
        if (activeEntityCount == 0 || !(state instanceof EntityRenderStateAccess acc)) {
            return;
        }
        EntityWearableState st = STATES.get(Integer.valueOf(acc.marrow$entityId()));
        if (st == null) {
            return;
        }
        if (st.hideCape && state instanceof AvatarRenderState ars) {
            ars.showCape = false;
        }
        if (!st.hasOverrides) {
            return;
        }
        Mc264Adapter ad = boundAdapter;
        if (state instanceof HumanoidRenderState hrs) {
            applyHumanoidOverride(ad, st.overrides[WearablesCodec.EQUIP_SLOT_FEET], hrs, WearablesCodec.EQUIP_SLOT_FEET);
            applyHumanoidOverride(ad, st.overrides[WearablesCodec.EQUIP_SLOT_LEGS], hrs, WearablesCodec.EQUIP_SLOT_LEGS);
            applyHumanoidOverride(ad, st.overrides[WearablesCodec.EQUIP_SLOT_CHEST], hrs, WearablesCodec.EQUIP_SLOT_CHEST);
            EquipOverride headOv = st.overrides[WearablesCodec.EQUIP_SLOT_HEAD];
            if (headOv != null) {
                ItemStack rep = resolveOverrideStack(ad, headOv);
                hrs.headEquipment = rep;
                state.wornHeadType = null;
                state.wornHeadProfile = null;
                state.headItem.clear();
                if (!rep.isEmpty() && cachedItemResolver != null) {
                    Equippable eq = rep.get(DataComponents.EQUIPPABLE);
                    if (eq == null || eq.assetId().isEmpty()) {
                        Minecraft mc = Minecraft.getInstance();
                        cachedItemResolver.updateForTopItem(
                            state.headItem, rep, ItemDisplayContext.HEAD,
                            mc != null ? mc.level : null, null, acc.marrow$entityId());
                    }
                }
            }
        }
        if (state instanceof EquineRenderState ers) {
            EquipOverride bodyOv = st.overrides[WearablesCodec.EQUIP_SLOT_BODY];
            if (bodyOv != null) ers.bodyArmorItem = resolveOverrideStack(ad, bodyOv);
            EquipOverride sadOv = st.overrides[WearablesCodec.EQUIP_SLOT_SADDLE];
            if (sadOv != null) ers.saddle = resolveOverrideStack(ad, sadOv);
        } else if (state instanceof WolfRenderState wrs) {
            EquipOverride bodyOv = st.overrides[WearablesCodec.EQUIP_SLOT_BODY];
            if (bodyOv != null) wrs.bodyArmorItem = resolveOverrideStack(ad, bodyOv);
        }
    }

    private static void applyHumanoidOverride(Mc264Adapter ad, EquipOverride ov, HumanoidRenderState hrs, int slot) {
        if (ov == null) return;
        ItemStack rep = resolveOverrideStack(ad, ov);
        switch (slot) {
            case WearablesCodec.EQUIP_SLOT_FEET -> hrs.feetEquipment = rep;
            case WearablesCodec.EQUIP_SLOT_LEGS -> hrs.legsEquipment = rep;
            case WearablesCodec.EQUIP_SLOT_CHEST -> hrs.chestEquipment = rep;
            default -> {}
        }
    }

    private static ItemStack resolveOverrideStack(Mc264Adapter ad, EquipOverride ov) {
        if (ov.mode == WearablesCodec.EQUIP_OVERRIDE_HIDE || ov.itemHash == 0L || ad == null) {
            return ItemStack.EMPTY;
        }
        return resolveStack(ad, ov.itemHash, ov.metaId);
    }

    private static ItemStack resolveStack(Mc264Adapter ad, long itemHash, int metaId) {
        if (ad == null || itemHash == 0L) return ItemStack.EMPTY;
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) return ItemStack.EMPTY;
        ItemStack stack = ad.buildItemStack(item, itemHash, 1, metaId, "WEARABLE_META");
        return stack != null ? stack : new ItemStack(item);
    }

    /**
     * Hook immediately before {@code PoseStack.popPose()} in {@code LivingEntityRenderer.submit}:
     * renders retained bone-attached 3D accessories inside the entity's transformed model space.
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    public static void onSubmitLivingAttachments(
        LivingEntityRenderState state,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        EntityModel model,
        List<?> layers
    ) {
        if (activeEntityCount == 0 || !(state instanceof EntityRenderStateAccess acc)) {
            return;
        }
        if (state instanceof AvatarRenderState ars && ars.isSpectator) {
            return;
        }
        int eid = acc.marrow$entityId();
        EntityWearableState st = STATES.get(Integer.valueOf(eid));
        if (st == null) return;
        Attachment[] list = st.merged;
        if (list.length == 0) return;
        Mc264Adapter ad = boundAdapter;
        ItemModelResolver resolver = cachedItemResolver;
        Minecraft mc = Minecraft.getInstance();
        if (ad == null || mc == null) return;
        if (resolver == null) {
            resolver = mc.getItemModelResolver();
            cachedItemResolver = resolver;
        }
        if (model != null && layers != null && layers.isEmpty()) {
            model.setupAnim(state);
        }
        // Non-player humanoid mobs (zombies, skeletons) have no AvatarRenderState skin model and use wide arms.
        boolean isSlim = state instanceof AvatarRenderState ars
            && ars.skin != null
            && ars.skin.model() == PlayerModelType.SLIM;
        for (int i = 0; i < list.length; i++) {
            Attachment a = list[i];
            if ((a.tintRgba & 0xFF) == 0 || !matchesSkinModel(a.flags, isSlim)) continue;
            int light = computeLight(state.lightCoords, a.flags, a.tintRgba);
            poseStack.pushPose();
            try {
                applyBoneTransform(poseStack, model, a.bone);
                applyLocalTransform(poseStack, a);
                submitAttachment(ad, mc, resolver, state, eid, a, poseStack, collector, light);
            } finally {
                poseStack.popPose();
            }
        }
    }

    /** Tail hook on {@code AvatarRenderer.submitHand}: renders first-person arm accessories. */
    public static void onSubmitFirstPersonHand(
        AvatarRenderer<?> renderer,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int packedLight,
        ModelPart arm
    ) {
        if (activeEntityCount == 0 || renderer == null || arm == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Mc264Adapter ad = boundAdapter;
        if (mc == null || mc.player == null || ad == null) return;
        int eid = mc.player.getId();
        EntityWearableState st = STATES.get(Integer.valueOf(eid));
        if (st == null) return;
        Attachment[] list = st.merged;
        if (list.length == 0) return;
        PlayerModel pm = renderer.getModel();
        int targetBone = (pm != null && arm == pm.leftArm)
            ? WearablesCodec.BONE_LEFT_ARM
            : WearablesCodec.BONE_RIGHT_ARM;
        ItemModelResolver resolver = cachedItemResolver != null ? cachedItemResolver : mc.getItemModelResolver();
        if (resolver == null) return;
        boolean isSlim = mc.player.getSkin() != null && mc.player.getSkin().model() == PlayerModelType.SLIM;
        for (int i = 0; i < list.length; i++) {
            Attachment a = list[i];
            if ((a.flags & WearablesCodec.ATTACH_FLAG_FIRST_PERSON_ARM) == 0 || a.bone != targetBone) continue;
            if (a.kind != WearablesCodec.ATTACH_KIND_ITEM || (a.tintRgba & 0xFF) == 0) continue;
            if (!matchesSkinModel(a.flags, isSlim)) continue;
            ItemStack stack = resolveStack(ad, a.itemHash, a.metaId);
            if (stack.isEmpty()) continue;
            int light = computeLight(packedLight, a.flags, a.tintRgba);
            poseStack.pushPose();
            try {
                arm.translateAndRotate(poseStack);
                applyLocalTransform(poseStack, a);
                ItemStackRenderState isrs = new ItemStackRenderState();
                resolver.updateForTopItem(isrs, stack, displayContext(a.displayCtx), mc.level, null, eid);
                isrs.submit(poseStack, collector, light, OverlayTexture.NO_OVERLAY, 0);
            } finally {
                poseStack.popPose();
            }
        }
    }

    private static void submitAttachment(
        Mc264Adapter ad,
        Minecraft mc,
        ItemModelResolver resolver,
        LivingEntityRenderState state,
        int eid,
        Attachment a,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int light
    ) {
        if (a.kind == WearablesCodec.ATTACH_KIND_WINGS) {
            if (!(state instanceof HumanoidRenderState hrs)) return;
            EquipmentLayerRenderer eqr = cachedEquipRenderer;
            EntityModelSet ms = cachedModelSet;
            if (eqr == null || ms == null) return;
            if (elytraModelOwner != ms || cachedElytraModel == null) {
                cachedElytraModel = new ElytraModel(ms.bakeLayer(ModelLayers.ELYTRA));
                cachedElytraBabyModel = new ElytraModel(ms.bakeLayer(ModelLayers.ELYTRA_BABY));
                elytraModelOwner = ms;
            }
            ItemStack stack = a.itemHash != 0L ? resolveStack(ad, a.itemHash, a.metaId) : new ItemStack(Items.ELYTRA);
            if (stack.isEmpty()) return;
            Equippable eq = stack.get(DataComponents.EQUIPPABLE);
            if (eq == null || eq.assetId().isEmpty()) {
                eq = Items.ELYTRA.components().get(DataComponents.EQUIPPABLE);
                if (eq == null || eq.assetId().isEmpty()) return;
            }
            Identifier playerTex = null;
            if (hrs instanceof AvatarRenderState ars && ars.skin != null) {
                if (ars.skin.elytra() != null) {
                    playerTex = ars.skin.elytra().texturePath();
                } else if (ars.skin.cape() != null && ars.showCape) {
                    playerTex = ars.skin.cape().texturePath();
                }
            }
            ElytraModel em = hrs.isBaby ? cachedElytraBabyModel : cachedElytraModel;
            poseStack.translate(0.0f, 0.0f, 0.125f);
            eqr.renderLayers(
                EquipmentClientInfo.LayerType.WINGS,
                eq.assetId().get(),
                em,
                hrs,
                stack,
                poseStack,
                collector,
                light,
                playerTex,
                hrs.outlineColor,
                0
            );
            return;
        }
        if (resolver == null) return;
        ItemStack stack = resolveStack(ad, a.itemHash, a.metaId);
        if (stack.isEmpty()) return;
        ItemDisplayContext ctx = displayContext(a.displayCtx);
        if (a.kind == WearablesCodec.ATTACH_KIND_HEAD_BANNER) {
            CustomHeadLayer.translateToHead(poseStack, CustomHeadLayer.Transforms.DEFAULT);
            ctx = ItemDisplayContext.HEAD;
        }
        ItemStackRenderState isrs = new ItemStackRenderState();
        resolver.updateForTopItem(isrs, stack, ctx, mc.level, null, eid);
        int overlay = (a.flags & WearablesCodec.ATTACH_FLAG_HURT_OVERLAY) != 0
            ? LivingEntityRenderer.getOverlayCoords(state, 0.0f)
            : OverlayTexture.NO_OVERLAY;
        isrs.submit(poseStack, collector, light, overlay, state.outlineColor);
    }

    private static void applyBoneTransform(PoseStack poseStack, EntityModel<?> model, int bone) {
        if (bone == WearablesCodec.BONE_ROOT || model == null) return;
        if (model instanceof HumanoidModel<?> hm) {
            ModelPart part = switch (bone) {
                case WearablesCodec.BONE_HEAD -> hm.head;
                case WearablesCodec.BONE_BODY -> hm.body;
                case WearablesCodec.BONE_RIGHT_ARM -> hm.rightArm;
                case WearablesCodec.BONE_LEFT_ARM -> hm.leftArm;
                case WearablesCodec.BONE_RIGHT_LEG -> hm.rightLeg;
                case WearablesCodec.BONE_LEFT_LEG -> hm.leftLeg;
                default -> null;
            };
            if (part != null) {
                part.translateAndRotate(poseStack);
            }
        } else if (bone == WearablesCodec.BONE_HEAD && model instanceof HeadedModel headed) {
            ModelPart head = headed.getHead();
            if (head != null) {
                head.translateAndRotate(poseStack);
            }
        }
    }

    private static void applyLocalTransform(PoseStack poseStack, Attachment a) {
        if (a.tx != 0.0f || a.ty != 0.0f || a.tz != 0.0f) {
            poseStack.translate(a.tx, a.ty, a.tz);
        }
        if (a.rx != 0.0f) poseStack.rotateDegrees(Axis.XP, a.rx);
        if (a.ry != 0.0f) poseStack.rotateDegrees(Axis.YP, a.ry);
        if (a.rz != 0.0f) poseStack.rotateDegrees(Axis.ZP, a.rz);
        if (a.sx != 1.0f || a.sy != 1.0f || a.sz != 1.0f) {
            poseStack.scale(a.sx, a.sy, a.sz);
        }
    }

    /** Returns {@code true} when {@code ATTACH_FLAG_SLIM_ONLY}/{@code WIDE_ONLY} match {@code isSlim}. */
    static boolean matchesSkinModel(int flags, boolean isSlim) {
        if ((flags & WearablesCodec.ATTACH_FLAG_SLIM_ONLY) != 0 && !isSlim) return false;
        if ((flags & WearablesCodec.ATTACH_FLAG_WIDE_ONLY) != 0 && isSlim) return false;
        return true;
    }

    static int computeLight(int baseLight, int flags, int tintRgba) {
        int light = (flags & WearablesCodec.ATTACH_FLAG_FULLBRIGHT) != 0 ? FULL_BRIGHT : baseLight;
        if ((tintRgba & 0xFFFF_FF00) == 0xFFFF_FF00) {
            return light;
        }
        int r = (tintRgba >>> 24) & 0xFF;
        int g = (tintRgba >>> 16) & 0xFF;
        int b = (tintRgba >>> 8) & 0xFF;
        int luma = (r * 77 + g * 150 + b * 29) >> 8;
        int block = ((light & 0xFFFF) * luma) / 255;
        int sky = (((light >>> 16) & 0xFFFF) * luma) / 255;
        return (Math.min(240, sky) << 16) | Math.min(240, block);
    }
}