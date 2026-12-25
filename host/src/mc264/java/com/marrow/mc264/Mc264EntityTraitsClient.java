package com.marrow.mc264;

import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ShieldItem;

/**
 * Client-only hook targets for {@code TRAIT_STAT_NIGHT_VISION_SCALE},
 * {@code MITX_FLAG_NO_BLOCK_TRANSFORM}, and {@code MITX_FLAG_UPRIGHT_SPEAR_HOLD}.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264EntityTraitsClient {
    private static final int NV_FADE_START_TICKS = 12 * 20;
    private static final int NV_FADE_END_TICKS = 11 * 20;
    // SpearAnimations.thirdPersonHandUse computes -PI/2 + head.xRot + 0.8f.
    // Substitute head.xRot = -PI/4 so the arm rests near -89.2 deg and ItemInHandLayer's
    // -90 deg X rotation holds an upright-authored (+Y) item vertically instead of 45 deg forward.
    static final float UPRIGHT_SPEAR_X_ROT =
        -((float) Math.PI * 0.5f) - ((float) Math.PI * 0.25f) + 0.8f;

    private static int airJumpsUsed;
    private static boolean wasJumpPressed;

    private Mc264EntityTraitsClient() {}

    /** {@code LocalPlayer.itemUseSpeedMultiplier()} tailFilterReturn ({@code TRAIT_STAT_USE_ITEM_SPEED_MULT}). */
    public static float filterItemUseSpeedMultiplier(float orig, net.minecraft.client.player.LocalPlayer player) {
        Mc264EntityTraits.MergedScalars sc = Mc264EntityTraits.scalarsOf(player);
        if (sc == null || sc.useItemSpeedMult() == 1.0f) return orig;
        return Math.clamp(orig * sc.useItemSpeedMult(), 0.0f, 1.0f);
    }

    /** {@code LocalPlayer.aiStep()} tail hook granting bonus mid-air jumps ({@code TRAIT_STAT_JUMP_COUNT}). */
    public static void onLocalPlayerAiStep(net.minecraft.client.player.LocalPlayer player) {
        if (player == null || player.input == null) return;
        boolean jumpNow = player.input.keyPresses.jump();
        boolean grounded = player.onGround() || player.isInWater() || player.isInLava()
            || player.onClimbable() || player.isPassenger() || player.getAbilities().flying;
        if (grounded) {
            airJumpsUsed = 0;
            wasJumpPressed = jumpNow;
            return;
        }
        Mc264EntityTraits.MergedScalars sc = Mc264EntityTraits.scalarsOf(player);
        int bonus = sc != null ? sc.jumpCount() : 0;
        if (bonus > 0 && jumpNow && !wasJumpPressed && !player.isFallFlying() && airJumpsUsed < bonus) {
            player.jumpFromGround();
            player.resetFallDistance();
            airJumpsUsed++;
        }
        wasJumpPressed = jumpNow;
    }

    /**
     * {@code GameRenderer.nightVisionScale(LivingEntity, float)} tailFilterReturn.
     * Eliminates vanilla's sub-10s flicker when {@code TRAIT_STAT_NIGHT_VISION_SCALE > 0},
     * smoothly lerping from {@code 1.0} at 12s remaining down to {@code scale} at {@code <= 11s}.
     */
    public static float filterNightVisionScale(float orig, LivingEntity entity, float partialTick) {
        Mc264EntityTraits.MergedScalars sc = Mc264EntityTraits.scalarsOf(entity);
        if (sc == null || sc.nightVisionScale() <= 0.0f || entity == null) {
            return orig;
        }
        MobEffectInstance inst = entity.getEffect(MobEffects.NIGHT_VISION);
        if (inst == null || inst.isInfiniteDuration()) {
            return orig;
        }
        return computeNightVisionScale(orig, inst.getDuration() - partialTick, sc.nightVisionScale());
    }

    static float computeNightVisionScale(float orig, float remainingTicks, float targetScale) {
        if (targetScale <= 0.0f || remainingTicks > NV_FADE_START_TICKS) {
            return orig;
        }
        if (remainingTicks <= NV_FADE_END_TICKS) {
            return targetScale;
        }
        float t = (remainingTicks - NV_FADE_END_TICKS) / (float) (NV_FADE_START_TICKS - NV_FADE_END_TICKS);
        return targetScale + (1.0f - targetScale) * Math.clamp(t, 0.0f, 1.0f);
    }

    /**
     * Replaces {@code instanceof ShieldItem} inside
     * {@code FirstPersonHandsAndItemsRenderer.submitArmWithItem} so items carrying
     * {@code MITX_FLAG_NO_BLOCK_TRANSFORM} skip the extra non-shield blocking transform.
     */
    public static boolean isShieldOrNoBlockTransform(Object item) {
        if (item instanceof ShieldItem) return true;
        if (item instanceof MarrowItem mi) return mi.isNoBlockTransform();
        if (item instanceof MarrowBlockItem mbi) return mbi.isNoBlockTransform();
        return false;
    }

    /**
     * {@code SpearAnimations.thirdPersonHandUse} headVeto keeping items carrying
     * {@code MITX_FLAG_UPRIGHT_SPEAR_HOLD} at an upright rest angle instead of pitching with the head.
     */
    public static boolean onSpearThirdPersonHandUse(
        ModelPart arm, ModelPart head, HumanoidArm side, ItemStack stack, HumanoidRenderState state
    ) {
        if (arm == null || stack == null || stack.isEmpty()) return false;
        boolean upright = (stack.getItem() instanceof MarrowItem mi && mi.isUprightSpearHold())
            || (stack.getItem() instanceof MarrowBlockItem mbi && mbi.isUprightSpearHold());
        if (!upright) return false;
        applyUprightSpearPose(arm, side == HumanoidArm.RIGHT);
        return true;
    }

    static void applyUprightSpearPose(ModelPart arm, boolean rightArm) {
        int dir = rightArm ? 1 : -1;
        arm.yRot = -0.1f * dir;
        arm.xRot = UPRIGHT_SPEAR_X_ROT;
    }

    /**
     * Client-only handler for {@code CombatEntityCodec.SYNC_OP_LOCAL_PLAYER_USE_STATE}
     * ({@code 4 B partial_tick -> 20 B PlayerUseState}).
     */
    static int syncLocalPlayerUseState(byte[] in, int inLen, byte[] out, int outCap) {
        final int respLen = com.marrow.hostcore.CombatEntityCodec.PLAYER_USE_STATE_BYTES;
        if (in == null || out == null || inLen != 4 || in.length < 4 || outCap < respLen || out.length < respLen) {
            return -1;
        }
        float partialTick = Float.intBitsToFloat(Mc264PickupAnvil.le32(in, 0));
        if (!Float.isFinite(partialTick)) {
            return -1;
        }
        java.util.Arrays.fill(out, 0, respLen, (byte) 0);
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        net.minecraft.client.player.LocalPlayer lp = mc != null ? mc.player : null;
        if (lp == null || !lp.isUsingItem()) {
            return respLen;
        }
        ItemStack useItem = lp.getUseItem();
        if (useItem == null || useItem.isEmpty()) {
            return respLen;
        }
        float ticks = lp.getTicksUsingItem(Math.clamp(partialTick, 0.0f, 1.0f));
        int dur = useItem.getUseDuration(lp);
        long ih = Mc264PortBeOps.itemHashOf(useItem.getItem());
        out[0] = 1;
        out[1] = lp.getUsedItemHand() == net.minecraft.world.InteractionHand.OFF_HAND ? (byte) 1 : (byte) 0;
        Mc264PickupAnvil.putLe32(out, 4, Float.floatToRawIntBits(Float.isFinite(ticks) ? ticks : 0.0f));
        Mc264PickupAnvil.putLe32(out, 8, dur);
        Mc264PickupAnvil.putLe64(out, 12, ih);
        return respLen;
    }

    /** Returns {@code true} when the local client player currently carries {@code TRAIT_PHASE_WALLS}. */
    static boolean isLocalPlayerPhasing() {
        if (!Mc264EntityTraits.hasAnyPhasingEntity()) return false;
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        net.minecraft.client.player.LocalPlayer lp = mc != null ? mc.player : null;
        return lp != null && Mc264EntityTraits.hasPhaseWallsTrait(lp);
    }

    /**
     * Client-only {@code TAIL} hook on {@code GuiGraphicsExtractor.itemBar(ItemStack, int, int)}.
     * Draws an optional {@code MITD} v2 {@code BAR_FLAG_SECONDARY_ROW} fill bar at {@code y + 11}
     * when the primary bar is visible, or {@code y + 13} otherwise.
     */
    public static void onItemBarTail(
        net.minecraft.client.gui.GuiGraphicsExtractor gfx, ItemStack stack, int x, int y
    ) {
        if (!Mc264ItemDisplay.hasAnySecondaryBar() || gfx == null || stack == null || stack.isEmpty()) {
            return;
        }
        com.marrow.hostcore.ItemDisplay.BarDef sec = Mc264ItemDisplay.secondaryBarOf(stack.getItem());
        if (sec == null || sec.visMode() == com.marrow.hostcore.ItemDisplay.BAR_VIS_NONE
            || !Mc264ItemDisplay.isBarVisible(stack, sec)) {
            return;
        }
        int bx = x + 2;
        int by = stack.isBarVisible() ? y + 11 : y + 13;
        int w = Mc264ItemDisplay.getBarWidth(stack, sec);
        int rgb = Mc264ItemDisplay.getBarColor(stack, sec);
        gfx.fill(net.minecraft.client.gui.GuiPipeline.DEFAULT, bx, by, bx + 13, by + 2, 0xFF00_0000);
        gfx.fill(net.minecraft.client.gui.GuiPipeline.DEFAULT, bx, by, bx + w, by + 1, 0xFF00_0000 | (rgb & 0x00FF_FFFF));
    }
}
