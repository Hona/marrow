package com.marrow.mc264;

import com.marrow.hostcore.BlockBaseAssets;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.Xxh64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongToIntFunction;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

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

    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarMPr4Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static byte[] anvilReq(long ih, int meta, int count, int xp, int mat) {
        byte[] b = new byte[CombatEntityCodec.ANVIL_SET_RESULT_REQ_BYTES];
        Mc264PickupAnvil.putLe64(b, 0, ih);
        Mc264PickupAnvil.putLe32(b, 8, meta);
        Mc264PickupAnvil.putLe32(b, 12, count);
        Mc264PickupAnvil.putLe32(b, 16, xp);
        Mc264PickupAnvil.putLe32(b, 20, mat);
        return b;
    }

    public static void main(String[] args) throws Exception {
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
        check(HudPhaseCodec.SUPPRESS_VALID_MASK == 0xFFFF, "SUPPRESS_VALID_MASK == 0xFFFF");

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

        // 9. Issue #901: syncAnvilSetResult canonical veto, malformed-tuple rejection, and precedence.
        testAnvilEvalVetoSyncOp();

        if (hasBootstrapRuntimeDeps()) {
            BootstrapRunner.run();
            System.out.println("[Mc264PillarMPr4Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarMPr4Test] PASS (" + checks + " checks; bootstrap skipped on compile-only CP)");
        }
    }

    private static void testAnvilEvalVetoSyncOp() throws Exception {
        byte[] out = new byte[1];
        byte[] vetoReq = anvilReq(0L, ComponentInternBridge.META_ID_EMPTY, 0, 0, 0);
        check(Mc264PickupAnvil.syncAnvilSetResult(vetoReq, 24, out, 1) == 1 && out[0] == 0,
            "i901: veto rejected outside active dispatch");
        check(Mc264PickupAnvil.applyAnvilEvalResult(null, null, null, null) == -1,
            "i901: applyAnvilEvalResult null returns -1");
        check(Mc264PickupAnvil.applyAnvilEvalResult(null, HostCoreRuntime.AnvilEvalResult.VETO, null, null) == -1,
            "i901: applyAnvilEvalResult null slots returns -1");

        Path tmp = Files.createTempDirectory("marrow-pm4-anvil-");
        try {
            StubAnvilBackend be = new StubAnvilBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i901: stub runtime init");
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.syncHooksMask();

                // Malformed empty/zero-count/invalid-meta/non-zero-cost/over-99 tuples are rejected.
                byte[][] bad = {
                    anvilReq(0L, 0, 1, 0, 0),
                    anvilReq(0x1234L, 0, 0, 0, 0),
                    anvilReq(0L, 5, 0, 0, 0),
                    anvilReq(0L, ComponentInternBridge.META_ID_INVALID, 0, 0, 0),
                    anvilReq(0L, 0, 0, 1, 0),
                    anvilReq(0L, 0, 0, 0, 1),
                    anvilReq(0L, 0, 0, -1, 0),
                    anvilReq(0L, 0, 0, 0, -1),
                    anvilReq(0x1234L, 0, 100, 0, 0),
                    anvilReq(0x1234L, ComponentInternBridge.META_ID_INVALID, 1, 0, 0),
                };
                be.onDispatch = hb -> {
                    for (int i = 0; i < bad.length; i++) {
                        out[0] = 1;
                        check(Mc264PickupAnvil.syncAnvilSetResult(bad[i], 24, out, 1) == 1 && out[0] == 0,
                            "i901: bad tuple rejected #" + i);
                    }
                    return 0;
                };
                check(rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "") == null,
                    "i901: rejected tuples pass to vanilla");

                // Custom override via sync op.
                byte[] ovReq = anvilReq(0x1234L, 0, 1, 3, 2);
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: override accepted");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalResult ov =
                    rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(ov != null && !ov.isVeto() && ov.itemHash() == 0x1234L && ov.xpCost() == 3 && ov.materialCost() == 2,
                    "i901: override result preserved");

                // Canonical empty veto via sync op.
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(vetoReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: canonical veto accepted");
                    return 0;
                };
                HostCoreRuntime.AnvilEvalResult v1 =
                    rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "");
                check(v1 != null && v1.isVeto(), "i901: canonical veto returned");

                // Multi-mod precedence: veto then override -> veto; override then veto -> veto; override + cancel -> veto.
                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(vetoReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: veto first");
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: override second");
                    return 0;
                };
                check(HostCoreRuntime.AnvilEvalResult.VETO.equals(
                    rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "")),
                    "i901: veto beats later override");

                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: override first");
                    check(Mc264PickupAnvil.syncAnvilSetResult(vetoReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: veto second");
                    return 0;
                };
                check(HostCoreRuntime.AnvilEvalResult.VETO.equals(
                    rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "")),
                    "i901: veto beats earlier override");

                be.onDispatch = hb -> {
                    check(Mc264PickupAnvil.syncAnvilSetResult(ovReq, 24, out, 1) == 1 && out[0] == 1,
                        "i901: override before cancel");
                    return HostAbi.OUT_CANCEL_EVENT;
                };
                check(HostCoreRuntime.AnvilEvalResult.VETO.equals(
                    rt.dispatchAnvilEval(1, 1L, 0, 0xAAAL, 0, 1, 0xBBBL, 0, 1, "")),
                    "i901: OUT_CANCEL_EVENT beats sync override");
            } finally {
                rt.shutdown();
            }
        } finally {
            deleteDir(tmp);
        }
    }

    private static void deleteDir(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static final class BootstrapRunner {
        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> p
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }

            Path tmp = Files.createTempDirectory("marrow-pm4-anvil-bs-");
            try {
                StubAnvilBackend be = new StubAnvilBackend(NativeBackend.create());
                HostCoreRuntime rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, true);
                try {
                    check(rt.init(0L), "i901/bs: runtime init");
                    Mc264Adapter ad = new Mc264Adapter(rt);
                    ResultContainer resultSlots = new ResultContainer();
                    DataSlot cost = DataSlot.standalone();
                    long swordHash = Xxh64.hash("minecraft:diamond_sword");

                    // 1. Pass (null) returns -1 and leaves existing slot/cost untouched for vanilla.
                    resultSlots.setItem(0, new ItemStack(Items.IRON_SWORD));
                    cost.set(7);
                    check(Mc264PickupAnvil.applyAnvilEvalResult(ad, null, resultSlots, cost) == -1,
                        "i901/bs: pass returns -1");
                    check(resultSlots.getItem(0).is(Items.IRON_SWORD) && cost.get() == 7,
                        "i901/bs: pass leaves slot and cost unchanged");

                    // 2. Veto clears populated resultSlots[0], sets cost = 0, returns repairItemCountCost = 0,
                    //    and does not mark cost as a zero-cost pickup.
                    int vetoRc = Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, HostCoreRuntime.AnvilEvalResult.VETO, resultSlots, cost);
                    check(vetoRc == 0, "i901/bs: veto returns repairItemCountCost=0");
                    check(resultSlots.getItem(0).isEmpty(), "i901/bs: veto clears resultSlots[0]");
                    check(cost.get() == 0, "i901/bs: veto sets cost=0");
                    check(!Mc264PickupAnvil.isZeroCostAnvil(cost), "i901/bs: veto not in ZERO_COST_ANVILS");

                    // 3. Custom override populates output, cost, and repairItemCountCost.
                    int ovRc = Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, new HostCoreRuntime.AnvilEvalResult(swordHash, 0, 1, 4, 2), resultSlots, cost);
                    check(ovRc == 2, "i901/bs: override returns materialCost=2");
                    check(resultSlots.getItem(0).is(Items.DIAMOND_SWORD) && resultSlots.getItem(0).getCount() == 1,
                        "i901/bs: override sets diamond_sword");
                    check(cost.get() == 4, "i901/bs: override sets cost=4");
                    check(!Mc264PickupAnvil.isZeroCostAnvil(cost), "i901/bs: non-zero override not in ZERO_COST_ANVILS");

                    // 4. Zero-cost custom override marks ZERO_COST_ANVILS; subsequent veto clears it.
                    int zcRc = Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, new HostCoreRuntime.AnvilEvalResult(swordHash, 0, 1, 0, 1), resultSlots, cost);
                    check(zcRc == 1 && cost.get() == 0 && Mc264PickupAnvil.isZeroCostAnvil(cost),
                        "i901/bs: zero-cost override sets ZERO_COST_ANVILS");
                    int vetoAfterZc = Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, HostCoreRuntime.AnvilEvalResult.VETO, resultSlots, cost);
                    check(vetoAfterZc == 0 && resultSlots.getItem(0).isEmpty() && cost.get() == 0,
                        "i901/bs: veto after zero-cost clears output and cost");
                    check(!Mc264PickupAnvil.isZeroCostAnvil(cost),
                        "i901/bs: veto clears prior ZERO_COST_ANVILS entry");

                    // 5. Malformed non-veto records return -1 instead of clearing.
                    resultSlots.setItem(0, new ItemStack(Items.IRON_SWORD));
                    cost.set(3);
                    check(Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, new HostCoreRuntime.AnvilEvalResult(0L, 0, 1, 0, 0), resultSlots, cost) == -1,
                        "i901/bs: malformed zero-hash returns -1");
                    check(Mc264PickupAnvil.applyAnvilEvalResult(
                        ad, new HostCoreRuntime.AnvilEvalResult(swordHash, 0, 0, 0, 0), resultSlots, cost) == -1,
                        "i901/bs: malformed zero-count returns -1");
                    check(resultSlots.getItem(0).is(Items.IRON_SWORD) && cost.get() == 3,
                        "i901/bs: malformed records leave slot unchanged");
                } finally {
                    rt.shutdown();
                }
            } finally {
                deleteDir(tmp);
            }
        }
    }

    private static final class StubAnvilBackend implements NativeBackend {
        private final NativeBackend delegate;
        LongToIntFunction onDispatch = hookBit -> 0;

        StubAnvilBackend(NativeBackend delegate) {
            this.delegate = delegate;
        }

        @Override public String backendName() { return delegate.backendName(); }
        @Override public long hostCapBit() { return delegate.hostCapBit(); }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public OffHeapRegion allocAligned(long bytes, long align) {
            return delegate.allocAligned(bytes, align);
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) {
            return onDispatch.applyAsInt(hookBit);
        }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 0L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) { return 0; }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                delegate.storeLongRelease(outAddr, HostAbi.ABI_SCHEMA_HASH);
                return 8L;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() { delegate.releaseFence(); }
        @Override public void acquireFence() { delegate.acquireFence(); }
        @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
        @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
    }
}