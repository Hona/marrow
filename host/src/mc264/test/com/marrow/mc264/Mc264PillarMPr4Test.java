package com.marrow.mc264;

import com.marrow.hostcore.BlockBaseAssets;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.Xxh64;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.resources.Identifier;

/**
 * Unit checks for Pillar M PR 4 ({@code .ItemPickup}, {@code .AnvilEval},
 * {@code EFF_FLAG_PREVENT_TELEPORT}, {@code BLOCK_BASE_SKULL}/{@code WALL_SKULL},
 * {@code MSKL}/{@code MSMT}, HUD suppress bits {@code 5..7}, and potion/use-state codecs).
 */
public final class Mc264PillarMPr4Test {
    private static int checks;

    private Mc264PillarMPr4Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarMPr4Test] FAIL: " + msg);
    }

    public static void main(String[] args) {
        // 1. Constants & disjoint sync-op range.
        check(HostCoreRuntime.EXT_HOOK_ID_ITEM_PICKUP == 13, "EXT_HOOK_ID_ITEM_PICKUP");
        check(HostCoreRuntime.EXT_HOOK_ID_ANVIL_EVAL == 14, "EXT_HOOK_ID_ANVIL_EVAL");
        check(HostCoreRuntime.ITEM_PICKUP_MAGIC == 0x3150_494D, "MIP1 magic");
        check(HostCoreRuntime.ANVIL_EVAL_MAGIC == 0x3156_414D, "MAV1 magic");
        check(CombatEntityCodec.SYNC_OP_ANVIL_SET_RESULT == 507, "sync 507");
        check(CombatEntityCodec.SYNC_OP_LOCAL_PLAYER_USE_STATE == 508, "sync 508");
        check(CombatEntityCodec.SYNC_OP_POTION_LIST == 509, "sync 509");
        check(CombatEntityCodec.SYNC_OP_POTION_ID == 510, "sync 510");
        check(CombatEntityCodec.isCombatEntitySyncOp(510), "510 in range");
        check(McntDefs.EFF_FLAG_PREVENT_TELEPORT == 2, "EFF_FLAG_PREVENT_TELEPORT");
        check(McntDefs.BLOCK_BASE_SKULL == 16 && McntDefs.BLOCK_BASE_WALL_SKULL == 17, "skull base ids");
        check(McntExtDir.ITEM_BASE_SMITHING_TEMPLATE == 4 && McntExtDir.ITEM_BASE_MAX == 6, "ITEM_BASE_SMITHING_TEMPLATE");
        check(McntExtDir.MSKL_MAGIC == 0x4C4B_534D && McntExtDir.STRIDE_SKULL_DEF == 40, "MSKL");
        check(McntExtDir.MSMT_MAGIC == 0x544D_534D && McntExtDir.STRIDE_SMITHING_TMPL == 56, "MSMT");

        // 2. HUD suppress bits 5..7.
        check(HudPhaseCodec.SUPPRESS_CROSSHAIR == (1 << 5), "SUPPRESS_CROSSHAIR");
        check(HudPhaseCodec.SUPPRESS_HOTBAR == (1 << 6), "SUPPRESS_HOTBAR");
        check(HudPhaseCodec.SUPPRESS_ALL_VANILLA == (1 << 7), "SUPPRESS_ALL_VANILLA");
        check((HudPhaseCodec.SUPPRESS_VALID_MASK & 0xFF) == 0xFF, "SUPPRESS_VALID_MASK keeps bits 0..7");
        check(HudPhaseCodec.SUPPRESS_VALID_MASK == 0x1FF, "SUPPRESS_VALID_MASK == 0x1FF");

        // 3. UTF-8 truncation never splits a multi-byte sequence.
        byte[] u = "ab\u00E9cd".getBytes(StandardCharsets.UTF_8);
        check(HostCoreRuntime.truncateUtf8Len(u, 3) == 2, "truncate before 2-byte char");
        check(HostCoreRuntime.truncateUtf8Len(u, 4) == 4, "truncate after 2-byte char");
        check(HostCoreRuntime.truncateUtf8Len(u, 128) == u.length, "no truncate when short");

        // 4. Anvil set-result fails closed outside active dispatch and on bad args.
        byte[] req = new byte[24];
        byte[] out = new byte[1];
        Mc264PickupAnvil.putLe64(req, 0, 0x1234L);
        Mc264PickupAnvil.putLe32(req, 12, 1);
        Mc264PickupAnvil.putLe32(req, 16, 2);
        Mc264PickupAnvil.putLe32(req, 20, 1);
        check(Mc264PickupAnvil.syncAnvilSetResult(req, 24, out, 1) == 1 && out[0] == 0,
            "anvil_set_result rejected outside dispatch");
        check(Mc264PickupAnvil.syncAnvilSetResult(req, 20, out, 1) == -1,
            "anvil_set_result rejects short req");
        Mc264PickupAnvil.putLe32(req, 16, -1);
        check(Mc264PickupAnvil.syncAnvilSetResult(req, 24, out, 1) == 1 && out[0] == 0,
            "anvil_set_result rejects negative xp");

        // 5. SmithingTemplateItem icon CSV parser (empty needs no Identifier.<clinit>; non-empty needs netty-codec).
        check(Mc264ItemProps.parseIconCsv("").isEmpty(), "parseIconCsv empty");
        check(Mc264ItemProps.parseIconCsv(null).isEmpty(), "parseIconCsv null");
        boolean hasNettyCodec = false;
        try {
            Class.forName("io.netty.handler.codec.DecoderException");
            hasNettyCodec = true;
        } catch (ClassNotFoundException ignored) {
            // compile-only MARROW_MC264_CP
        }
        if (hasNettyCodec) {
            List<Identifier> icons = Mc264ItemProps.parseIconCsv(
                "minecraft:container/slot/chestplate, , minecraft:container/slot/ingot, BAD!!ID");
            check(icons.size() == 2, "parseIconCsv keeps 2 valid ids");
            check(icons.get(0).toString().equals("minecraft:container/slot/chestplate"), "icon 0");
            check(icons.get(1).toString().equals("minecraft:container/slot/ingot"), "icon 1");
        }

        // 6. BlockBaseAssets synthesizes skull blockstate + 3D minecraft:head item def + skulls tag.
        McntDefs.BlockDef sk = new McntDefs.BlockDef(
            0, "sw:enderman_head", Xxh64.hash("sw:enderman_head"), 1.0f, 1.0f, 0, 0, 0,
            0, 0, 0, 0, 0, 0,
            new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SKULL, 0, "", 0));
        Map<String, String> assets = BlockBaseAssets.synthesizeClientAssets(sk, Set.of());
        check(assets.containsKey("blockstates/enderman_head.json"), "skull blockstate");
        check(assets.get("items/enderman_head.json").contains("\"kind\":\"sw:enderman_head\""), "skull 3D item def");
        check(BlockBaseAssets.isSynthesizedTagPath("tags/item/skulls.json"), "SYNTH_TAG_PATHS skulls");
        Map<String, String> tags = BlockBaseAssets.synthesizeDefaultTags(List.of(sk), Set.of("sw:enderman_head"));
        check(tags.containsKey("tags/item/skulls.json") && tags.get("tags/item/skulls.json").contains("sw:enderman_head"),
            "skull default item tag");

        // 7. Side targeting of new hooks.
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_ARROW, true), "server targets AbstractArrow");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ENDERMAN, true), "server targets Enderman");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SHULKER, true), "server targets Shulker");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_THROWN_ENDERPEARL, true), "server targets ThrownEnderpearl");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_TELEPORT_RANDOMLY_EFFECT, true), "server targets TeleportRandomlyConsumeEffect");
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SKULL_BLOCK_RENDERER, true), "server skips SkullBlockRenderer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SKULL_BLOCK_RENDERER, false), "client targets SkullBlockRenderer");

        // 8. Client-only use-state rejects malformed/NaN request without touching Minecraft.getInstance().
        byte[] usIn = new byte[4];
        byte[] usOut = new byte[20];
        Mc264PickupAnvil.putLe32(usIn, 0, Float.floatToRawIntBits(Float.NaN));
        check(Mc264EntityTraitsClient.syncLocalPlayerUseState(usIn, 4, usOut, 20) == -1, "use_state rejects NaN");
        check(Mc264EntityTraitsClient.syncLocalPlayerUseState(usIn, 3, usOut, 20) == -1, "use_state rejects short");

        System.out.println("[Mc264PillarMPr4Test] PASS (" + checks + " checks)");
    }
}