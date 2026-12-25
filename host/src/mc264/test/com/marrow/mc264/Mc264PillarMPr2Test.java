package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WearablesCodec;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.util.Mth;
import org.joml.Vector3f;

/**
 * Unit tests for Pillar M PR 2: extended {@code TRAIT_*} bits ({@code 8..18}),
 * {@code TRAIT_STAT_*} per-mod-slot merging (multiplicative, additive, max), auto-reset on
 * {@code clearScalarsForSlot} / {@code removeEntity} / {@code resetServer} / {@code resetRemoteClient},
 * {@code MTR1} S2C codec + malformed-packet rejection, fishing lure cap, night-vision flicker-free
 * lerp, {@code MITX_FLAG_*} / {@code ITEM_RT_INDESTRUCTIBLE_*} constants, and {@code .LivingDamaged}.
 */
public final class Mc264PillarMPr2Test {
    private static int checks;

    private Mc264PillarMPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarMPr2Test] FAIL: " + msg);
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 1e-5f;
    }

    public static void main(String[] args) {
        // Constants and reserved channel.
        check(WearablesCodec.TRAIT_WALK_ON_WATER == (1 << 8), "TRAIT_WALK_ON_WATER");
        check(WearablesCodec.TRAIT_NO_WATER_MINE_PENALTY == (1 << 18), "TRAIT_NO_WATER_MINE_PENALTY");
        check(WearablesCodec.TRAIT_MASK == ((1 << 21) - 1), "TRAIT_MASK");
        check(WearablesCodec.SYNC_OP_ENTITY_TRAIT_SCALAR_SET == 314, "SYNC_OP 314");
        check(WearablesCodec.isAttrSyncOp(314), "314 in attr sync op");
        check(CombatEntityCodec.SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS_SNBT == 501, "SYNC_OP 501");
        check(McntDefs.DEFAULT_CHANNELS.contains(WearablesCodec.CHANNEL_TRAITS), "marrow:traits in DEFAULT_CHANNELS");
        check(WearablesCodec.isReservedChannel("marrow:traits"), "marrow:traits reserved");
        check(WearablesCodec.isReservedChannelHash(WearablesCodec.CHANNEL_TRAITS_HASH), "marrow:traits hash reserved");
        check(ItemExtras.FLAG_NO_BLOCK_TRANSFORM == (1 << 12), "FLAG_NO_BLOCK_TRANSFORM");
        check(ItemExtras.FLAG_UPRIGHT_SPEAR_HOLD == (1 << 13), "FLAG_UPRIGHT_SPEAR_HOLD");
        check(ItemExtras.FLAG_INDESTRUCTIBLE_AT_ONE == (1 << 14), "FLAG_INDESTRUCTIBLE_AT_ONE");
        check(ItemExtras.FLAGS_MASK == ((1 << 21) - 1), "ItemExtras.FLAGS_MASK");
        check(PlayerOpsCodec.ITEM_RT_INDESTRUCTIBLE_ON == 32 && PlayerOpsCodec.ITEM_RT_INDESTRUCTIBLE_OFF == 64, "ITEM_RT_INDESTRUCTIBLE");
        check(HostCoreRuntime.EXT_HOOK_ID_LIVING_DAMAGED == 11, "EXT_HOOK_ID_LIVING_DAMAGED == 11");
        check(HostCoreRuntime.LIVING_DAMAGED_MAGIC == 0x3144_4C4D, "MLD1 magic");

        // Multi-mod scalar merging and auto-reset.
        Mc264EntityTraits.resetServer();
        Mc264EntityTraits.resetRemoteClient();
        Mc264Attributes.clearAllTraitsForTest();
        try {
            check(!Mc264EntityTraits.setScalar(1, 0, 1, 2.0f), "reject entity 0");
            check(!Mc264EntityTraits.setScalar(1, 42, 0, 2.0f), "reject stat 0");
            check(!Mc264EntityTraits.setScalar(1, 42, WearablesCodec.TRAIT_STAT_MAX + 1, 2.0f), "reject stat > MAX");
            check(!Mc264EntityTraits.setScalar(1, 42, 1, Float.NaN), "reject NaN");

            // Slot 1 & slot 2 combine: swim mult (1.5 * 2.0 = 3.0), ice add (0.6 + 0.6 -> 1.0), tier max (2, 4 -> 4).
            check(Mc264EntityTraits.setScalar(1, 42, WearablesCodec.TRAIT_STAT_SWIM_SPEED_MULT, 1.5f), "s1 swim");
            check(Mc264EntityTraits.setScalar(2, 42, WearablesCodec.TRAIT_STAT_SWIM_SPEED_MULT, 2.0f), "s2 swim");
            check(Mc264EntityTraits.setScalar(1, 42, WearablesCodec.TRAIT_STAT_ICE_SLIP_RESISTANCE, 0.6f), "s1 ice");
            check(Mc264EntityTraits.setScalar(2, 42, WearablesCodec.TRAIT_STAT_ICE_SLIP_RESISTANCE, 0.6f), "s2 ice");
            check(Mc264EntityTraits.setScalar(1, 42, WearablesCodec.TRAIT_STAT_BASE_HARVEST_TIER, 2.0f), "s1 tier");
            check(Mc264EntityTraits.setScalar(2, 42, WearablesCodec.TRAIT_STAT_BASE_HARVEST_TIER, 4.0f), "s2 tier");
            check(Mc264EntityTraits.setScalar(1, 42, WearablesCodec.TRAIT_STAT_NIGHT_VISION_SCALE, 0.5f), "s1 nv");
            check(Mc264EntityTraits.setScalar(2, 42, WearablesCodec.TRAIT_STAT_BONUS_INVULN_TICKS, 10.0f), "s2 inv");

            Mc264EntityTraits.MergedScalars m = Mc264EntityTraits.serverScalarsOf(42);
            check(near(m.swimSpeedMult(), 3.0f), "merged swim 3.0");
            check(near(m.iceSlipResistance(), 1.0f), "merged ice clamped 1.0");
            check(m.baseHarvestTier() == 4, "merged tier max 4");
            check(near(m.nightVisionScale(), 0.5f), "merged nv 0.5");
            check(near(m.bonusInvulnTicks(), 10.0f), "merged inv 10");

            // MTR1 S2C round-trip + clear + malformed rejection.
            int mask = WearablesCodec.TRAIT_WALK_ON_WATER | WearablesCodec.TRAIT_SWIM_IN_AIR;
            byte[] pkt = Mc264EntityTraits.encodeMtr1(42, mask, m);
            check(pkt.length == WearablesCodec.MTR1_SET_BYTES, "MTR1 set 40 B");
            check(Mc264EntityTraits.onClientTraitsPayload(pkt), "MTR1 decode ok");
            check(Mc264EntityTraits.remoteTraitMaskOf(42) == mask, "remote trait mask matches");
            check(!Mc264EntityTraits.onClientTraitsPayload(new byte[5]), "reject truncated MTR1");
            byte[] badMagic = pkt.clone();
            badMagic[0] ^= 1;
            check(!Mc264EntityTraits.onClientTraitsPayload(badMagic), "reject bad MTR1 magic");
            byte[] clr = Mc264EntityTraits.encodeMtr1(42, 0, Mc264EntityTraits.MergedScalars.DEFAULT);
            check(clr.length == WearablesCodec.MTR1_CLEAR_BYTES, "MTR1 clear 12 B");
            check(Mc264EntityTraits.onClientTraitsPayload(clr), "MTR1 clear ok");
            check(Mc264EntityTraits.activeRemoteCount() == 0, "remote evicted on clear");

            // Auto-clear slot 2 leaves slot 1 intact; clearing slot 1 evicts entity 42.
            List<Integer> t2 = Mc264EntityTraits.clearScalarsForSlot(2);
            check(t2.size() == 1 && t2.get(0) == 42, "clear slot 2 touched 42");
            Mc264EntityTraits.MergedScalars m1 = Mc264EntityTraits.serverScalarsOf(42);
            check(near(m1.swimSpeedMult(), 1.5f) && near(m1.iceSlipResistance(), 0.6f) && m1.baseHarvestTier() == 2,
                "slot 1 preserved after slot 2 clear");
            Mc264EntityTraits.clearScalarsForSlot(1);
            check(Mc264EntityTraits.activeScalarCount() == 0, "entity 42 evicted after slot 1 clear");

            // Extended trait bits accepted in Mc264Attributes.
            check(Mc264Attributes.setTraitsForTest(1, 42, WearablesCodec.TRAIT_MASK, 0, 0, 0), "accept all 19 trait bits");
            check(Mc264Attributes.traitMaskOfId(42) == WearablesCodec.TRAIT_MASK, "all 19 trait bits stored");
            Mc264Attributes.clearTraitsForSlot(1);
            check(Mc264Attributes.traitMaskOfId(42) == 0, "traits cleared on slot clear");

            // Fishing lure cap & night-vision flicker-free lerp.
            check(near(Mc264EntityTraits.applyFishingLure(10.0f, 2.0f), 20.0f), "lure +10");
            check(near(Mc264EntityTraits.applyFishingLure(10.0f, 5.0f), 25.0f), "lure capped at 25");
            check(near(Mc264EntityTraits.applyFishingLure(30.0f, 1.0f), 35.0f), "lure preserves orig > 25");
            check(near(Mc264EntityTraitsClient.computeNightVisionScale(0.7f, 200.0f, 0.25f), 0.25f), "nv <= 11s uses target");
            check(near(Mc264EntityTraitsClient.computeNightVisionScale(1.0f, 230.0f, 0.25f), 0.625f), "nv 11.5s lerps");
            check(near(Mc264EntityTraitsClient.computeNightVisionScale(1.0f, 300.0f, 0.25f), 1.0f), "nv > 12s vanilla");

            // Issue #788: MITX_FLAG_UPRIGHT_SPEAR_HOLD matches SpearAnimations.thirdPersonHandUse
            // (-PI/2 + head.xRot + 0.8f) at head.xRot = -PI/4 so upright (+Y) models stay vertical.
            float expectedUprightXRot = -Mth.HALF_PI + (-Mth.PI * 0.25f) + 0.8f;
            check(near(Mc264EntityTraitsClient.UPRIGHT_SPEAR_X_ROT, expectedUprightXRot),
                "UPRIGHT_SPEAR_X_ROT includes -PI/4 offset");
            check(near(Mc264EntityTraitsClient.UPRIGHT_SPEAR_X_ROT, -1.5561945f),
                "UPRIGHT_SPEAR_X_ROT ~= -1.5561945 rad (-89.16 deg)");
            float uprightDeg = (float) Math.toDegrees(Mc264EntityTraitsClient.UPRIGHT_SPEAR_X_ROT);
            check(uprightDeg >= -120.0f && uprightDeg <= 30.0f,
                "UPRIGHT_SPEAR_X_ROT within SpearAnimations [-120, 30] deg clamp");

            ModelPart arm = new ModelPart(List.of(), Map.of());
            arm.xRot = 0.25f;
            arm.yRot = 0.5f;
            check(!Mc264EntityTraitsClient.onSpearThirdPersonHandUse(null, null, null, null, null),
                "spear hold ignores null arm");
            check(!Mc264EntityTraitsClient.onSpearThirdPersonHandUse(arm, null, null, null, null),
                "spear hold ignores null stack");
            check(near(arm.xRot, 0.25f) && near(arm.yRot, 0.5f),
                "spear hold leaves arm untouched when ignored");

            for (boolean rightArm : new boolean[] { true, false }) {
                Mc264EntityTraitsClient.applyUprightSpearPose(arm, rightArm);
                check(near(arm.xRot, expectedUprightXRot), "upright spear arm.xRot right=" + rightArm);
                check(near(arm.yRot, rightArm ? -0.1f : 0.1f), "upright spear arm.yRot right=" + rightArm);

                // Replay LivingEntityRenderer (bodyRot = 0, facing +Z) -> ModelPart -> ItemInHandLayer.
                PoseStack pose = new PoseStack();
                pose.rotateDegrees(Axis.YP, 180.0f);
                pose.scale(-1.0f, -1.0f, 1.0f);
                arm.translateAndRotate(pose);
                pose.rotateDegrees(Axis.XP, -90.0f);
                pose.rotateDegrees(Axis.YP, 180.0f);
                Vector3f worldUp = pose.last().pose().transformDirection(new Vector3f(0.0f, 1.0f, 0.0f));
                check(worldUp.y > 0.999f && Math.abs(worldUp.z) < 0.02f && Math.abs(worldUp.x) < 0.01f,
                    "upright item +Y stays vertical right=" + rightArm + " got=" + worldUp);
            }
        } finally {
            Mc264EntityTraits.resetServer();
            Mc264EntityTraits.resetRemoteClient();
            Mc264Attributes.clearAllTraitsForTest();
        }
        // Issue #733: WorldWrite.explode (SYNC_OP_EXPLODE = 502) constants, validation, and interaction mapping.
        check(CombatEntityCodec.SYNC_OP_EXPLODE == 502, "SYNC_OP_EXPLODE == 502");
        check(CombatEntityCodec.isCombatEntitySyncOp(502), "502 in CombatEntityCodec range");
        byte[] exReq = new byte[CombatEntityCodec.EXPLODE_REQ_BYTES];
        byte[] exOut = new byte[1];
        check(Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_EXPLODE, exReq, 43, exOut, 1) == -2, "explode short in");
        check(Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_EXPLODE, exReq, 44, exOut, 0) == -2, "explode short out");
        check(Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_EXPLODE, null, 44, exOut, 1) == -2, "explode null in");
        exOut[0] = 9;
        check(Mc264EntityCombat.handleSyncCall(null, null, CombatEntityCodec.SYNC_OP_EXPLODE, exReq, 44, exOut, 1) == 1 && exOut[0] == 0, "explode null server -> false");
        check(!Mc264EntityCombat.isMobAttributed(null), "null source not mob");

        int b = CombatEntityCodec.EXPLODE_BLOCKS;
        int f = CombatEntityCodec.EXPLODE_FIRE;
        int d = CombatEntityCodec.EXPLODE_DROPS;
        check(Mc264EntityCombat.resolveExplosionMode(0, false, true) == Mc264EntityCombat.ExplosionMode.NONE, "no flags -> NONE");
        check(Mc264EntityCombat.resolveExplosionMode(d | f, true, true) == Mc264EntityCombat.ExplosionMode.NONE, "drops without blocks -> NONE");
        check(Mc264EntityCombat.resolveExplosionMode(b, false, true) == Mc264EntityCombat.ExplosionMode.BLOCK, "blocks non-mob -> BLOCK");
        check(Mc264EntityCombat.resolveExplosionMode(b, false, false) == Mc264EntityCombat.ExplosionMode.BLOCK, "blocks non-mob ignores mobGriefing");
        check(Mc264EntityCombat.resolveExplosionMode(b, true, true) == Mc264EntityCombat.ExplosionMode.MOB, "blocks mob + griefing -> MOB");
        check(Mc264EntityCombat.resolveExplosionMode(b, true, false) == Mc264EntityCombat.ExplosionMode.MOB, "blocks mob + !griefing -> MOB (KEEP)");
        check(Mc264EntityCombat.resolveExplosionMode(b | d, true, false) == Mc264EntityCombat.ExplosionMode.MOB, "blocks+drops mob + !griefing -> MOB (KEEP)");
        check(Mc264EntityCombat.resolveExplosionMode(b | d, false, true) == Mc264EntityCombat.ExplosionMode.TNT, "blocks+drops non-mob -> TNT");
        check(Mc264EntityCombat.resolveExplosionMode(b | d, true, true) == Mc264EntityCombat.ExplosionMode.TNT, "blocks+drops mob + griefing -> TNT");
        if (Mc264PillarMPr2Test.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null) {
            check(Mc264EntityCombat.ExplosionMode.NONE.toVanilla() == net.minecraft.world.level.Level.ExplosionInteraction.NONE, "toVanilla NONE");
            check(Mc264EntityCombat.ExplosionMode.BLOCK.toVanilla() == net.minecraft.world.level.Level.ExplosionInteraction.BLOCK, "toVanilla BLOCK");
            check(Mc264EntityCombat.ExplosionMode.MOB.toVanilla() == net.minecraft.world.level.Level.ExplosionInteraction.MOB, "toVanilla MOB");
            check(Mc264EntityCombat.ExplosionMode.TNT.toVanilla() == net.minecraft.world.level.Level.ExplosionInteraction.TNT, "toVanilla TNT");
        }
        check(Mc264EntityCombat.resolveExplosionFire(f, false, false), "fire non-mob ignores mobGriefing");
        check(Mc264EntityCombat.resolveExplosionFire(f, true, true), "fire mob + griefing");
        check(!Mc264EntityCombat.resolveExplosionFire(f, true, false), "fire mob + !griefing suppressed");
        check(!Mc264EntityCombat.resolveExplosionFire(b, false, true), "no fire flag");
        check(!Mc264EntityCombat.requiresDirectDestroy(b | d, false, true, false), "no direct destroy when tnt decay false");
        check(Mc264EntityCombat.requiresDirectDestroy(b | d, false, true, true), "direct destroy when tnt decay true");
        check(Mc264EntityCombat.requiresDirectDestroy(b | d, true, true, true), "direct destroy mob + griefing + tnt decay true");
        check(!Mc264EntityCombat.requiresDirectDestroy(b | d, true, false, true), "no direct destroy when mob + !griefing");
        check(!Mc264EntityCombat.requiresDirectDestroy(b, false, true, true), "no direct destroy without EXPLODE_DROPS");
        check(!Mc264EntityCombat.requiresDirectDestroy(d, false, true, true), "no direct destroy without EXPLODE_BLOCKS");

        System.out.println("[Mc264PillarMPr2Test] PASS (" + checks + " checks)");
    }
}
