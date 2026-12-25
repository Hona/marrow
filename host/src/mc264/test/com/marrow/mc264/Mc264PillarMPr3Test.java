package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/**
 * Unit tests for Pillar M PR 3: {@code MENB} projectile kinds/flags, {@code MEXT} {@code MPRJ}/{@code MIT2}/{@code MIAM}
 * constants, {@code MPJ1} {@code .ProjectileEvent} offset alignment, {@code CombatEntityCodec} 502..505,
 * {@code CRF1} brewing sub-kinds, velocity bounce reflection, extra supported enchantments,
 * {@code ED_FLAG_IS_PASSENGER}, and 26.4.1 canonical vanilla effects 40/41.
 */
public final class Mc264PillarMPr3Test {
    private static int checks;
    private Mc264PillarMPr3Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarMPr3Test] FAIL: " + msg);
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-5d; }

    public static void main(String[] args) {
        check(EntityBase.KIND_ARROW == 2 && EntityBase.KIND_THROWN_WEAPON == 3 && EntityBase.KIND_FUSED_THROWN == 4, "MENB kinds");
        check(EntityBase.KIND_MAX == 4 && EntityBase.FLAGS_MASK == 0x3F, "MENB max/mask");
        check(McntExtDir.MPRJ_MAGIC == 0x4A52_504D && McntExtDir.STRIDE_PROJ_EXTRA == 40, "MPRJ");
        check(McntExtDir.MIT2_MAGIC == 0x3254_494D && McntExtDir.STRIDE_ITEM_EXT2 == 64, "MIT2");
        check(McntExtDir.MIAM_MAGIC == 0x4D41_494D && McntExtDir.STRIDE_ITEM_ATTR_MOD == 48, "MIAM");
        check(ItemExtras.FLAG_CAN_SWEEP == (1 << 15) && ItemExtras.FLAG_EXPLICIT_START_USE == (1 << 16), "MITX 15/16");
        check(ServerEventCodec.ED_FLAG_IS_PASSENGER == (1 << 13), "ED_FLAG_IS_PASSENGER");
        check(PlayerOpsCodec.SUB_ENTITY_SET_INVULN_TIME == 28
            && PlayerOpsCodec.SUB_PLAYER_RESET_ATTACK_STRENGTH == 29, "SUB 28..29");
        check(CombatEntityCodec.SYNC_OP_SPAWN_PROJECTILE_EX == 503
            && CombatEntityCodec.SYNC_OP_PROJECTILE_SET_STATE == 504
            && CombatEntityCodec.SYNC_OP_PLAYER_ATTACK_STRENGTH == 505
            && CombatEntityCodec.SYNC_OP_PLAYER_START_USING_ITEM == 506, "SYNC_OP 503..506");
        check(HostCoreRuntime.EXT_HOOK_ID_PROJECTILE_EVENT == 12, "EXT_HOOK_ID_PROJECTILE_EVENT");
        check(HostCoreRuntime.PROJECTILE_EVENT_MAGIC == 0x314A_504D, "MPJ1 magic");
        check(HostAbi.HF_COMBAT_LOOT_OUT_AMT - HostAbi.HF_COMBAT_LOOT_MAILBOX == 28L, "MPJ1 out_damage aligns with OUT_AMT");
        check(HostCallCodec.CRAFT_KIND_CRAFTING == 0 && HostCallCodec.CRAFT_KIND_BREWING == 1
            && HostCallCodec.CRAFT_KIND_BREW_TAKE == 2, "CRAFT_KIND");
        check("minecraft:breath_of_the_nautilus".equals(HostCoreRuntime.canonicalVanillaEffectId(40)), "effect 40");
        check("minecraft:freezing".equals(HostCoreRuntime.canonicalVanillaEffectId(41)), "effect 41");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_SKELETON, true), "server hooks AbstractSkeleton");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_RANGED_BOW_ATTACK_GOAL, true), "server hooks RangedBowAttackGoal");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BREWING_POTION_SLOT, true), "server hooks PotionSlot");

        // Bounce reflection across X/Y/Z axes (Direction.<clinit> requires commons-lang3 from runtime CP).
        boolean hasRuntimeCp = false;
        try {
            Class.forName("org.apache.commons.lang3.StringEscapeUtils");
            hasRuntimeCp = true;
        } catch (ClassNotFoundException ignored) {}
        if (hasRuntimeCp) {
            Vec3 rY = Mc264Projectiles.reflectVelocity(new Vec3(1.0d, -2.0d, 0.5d), Direction.UP, 0.5f);
            check(near(rY.x, 0.8d) && near(rY.y, 1.0d) && near(rY.z, 0.4d), "reflect Y");
            Vec3 rX = Mc264Projectiles.reflectVelocity(new Vec3(2.0d, 1.0d, -1.0d), Direction.WEST, 0.25f);
            check(near(rX.x, -0.5d) && near(rX.y, 0.8d) && near(rX.z, -0.8d), "reflect X");
        }

        // Extra supported enchantments (Loyalty) + reset.
        long jav = Xxh64.hash("spartanweaponry:iron_javelin");
        long loy = Xxh64.hash("minecraft:loyalty");
        long rip = Xxh64.hash("minecraft:riptide");
        Mc264BlockEntityNbt.resetExtraSupportedEnchants();
        try {
            Mc264BlockEntityNbt.registerExtraSupportedEnchants(jav, "minecraft:loyalty", false);
            check(Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, false), "loyalty supported");
            check(!Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, true), "loyalty not primary unless flagged");
            check(!Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, rip, false), "riptide not granted");
            Mc264BlockEntityNbt.registerExtraSupportedEnchants(jav, "minecraft:loyalty", true);
            check(Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, true), "loyalty primary when flagged");
        } finally {
            Mc264BlockEntityNbt.resetExtraSupportedEnchants();
        }
        check(!Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, false), "extra enchants cleared on reset");

        // Full 100% armor pierce returns unreduced damage without calling CombatRules.
        check(near(Mc264Projectiles.splitArmorPierce(null, 10.0f, null, 20.0f, 8.0f, 1.0f), 10.0f), "100% armor pierce");

        System.out.println("[Mc264PillarMPr3Test] PASS (" + checks + " checks)");
    }
}
