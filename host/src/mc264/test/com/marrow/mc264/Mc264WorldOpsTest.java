package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.Lifecycle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Pure unit tests for {@link Mc264WorldOps} (SNBT lexical &amp; parsed-tag bounds, forbidden
 * entity/block-entity IDs, Marrow wrapper-key rejection, UTF-8 truncation, world-border wire
 * encoding, horizontal shape-box rotation, and additive {@code BLK_*} / {@code EV_FLAG_*} bits).
 */
public final class Mc264WorldOpsTest {
    private static int checks;

    private Mc264WorldOpsTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264WorldOpsTest] " + msg);
        }
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + " (expected=" + exp + " got=" + got + ")");
    }

    private static void checkNear(float exp, float got, String msg) {
        check(Math.abs(exp - got) < 1e-5f, msg + " (expected=" + exp + " got=" + got + ")");
    }

    public static void main(String[] args) {
        // 1. Additive BLK_* and EV_FLAG_ITEM_CRAFTED bits are disjoint.
        checkEq(1 << 18, McntDefs.BLK_UNBREAKABLE_WHEN_ACTIVE, "BLK_UNBREAKABLE_WHEN_ACTIVE");
        checkEq(1 << 19, McntDefs.BLK_BYPASS_SPAWN_PROTECTION, "BLK_BYPASS_SPAWN_PROTECTION");
        checkEq(1 << 20, McntDefs.BLK_PROTECT_FROM_END_PLATFORM, "BLK_PROTECT_FROM_END_PLATFORM");
        checkEq(1 << 13, HostCoreRuntime.EV_FLAG_ITEM_CRAFTED, "EV_FLAG_ITEM_CRAFTED");
        check((HostCoreRuntime.EV_FLAG_ITEM_CRAFTED & HostCoreRuntime.EV_FLAG_ITEM_STACK_ON_OTHER) == 0,
            "EV_FLAG_ITEM_CRAFTED disjoint");

        // 2. SNBT lexical depth & quote-aware pre-scan.
        check(PlayerOpsCodec.checkSnbtLexicalBounds("{}", 32), "empty compound");
        check(PlayerOpsCodec.checkSnbtLexicalBounds("{a:\"{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{\"}", 4),
            "braces inside quotes ignored");
        check(PlayerOpsCodec.checkSnbtLexicalBounds("{a:'\\\\\\\\',b:\"\\\"{\"}", 2),
            "escaped backslash and quote");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("{a:\"unclosed}", 32), "unclosed quote rejected");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("{{}", 32), "unbalanced open rejected");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("{}}", 32), "unbalanced close rejected");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("[1,2]", 32), "non-compound root rejected");
        String deep32 = "{a:".repeat(31) + "{}" + "}".repeat(31);
        String deep33 = "{a:".repeat(32) + "{}" + "}".repeat(32);
        check(PlayerOpsCodec.checkSnbtLexicalBounds(deep32, 32), "depth 32 allowed");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds(deep33, 32), "depth 33 rejected");

        // 3. Strict UTF-8 + forbidden entity/block-entity IDs (pure, no LogUtils needed).
        check(Mc264WorldOps.decodeStrictUtf8(new byte[] { (byte) 0xFF }, 0, 1) == null, "invalid utf8 rejected");
        check(Mc264WorldOps.isForbiddenEntityId("minecraft:player"), "forbid player");
        check(Mc264WorldOps.isForbiddenEntityId("player"), "forbid bare player");
        check(Mc264WorldOps.isForbiddenEntityId("minecraft:command_block_minecart"), "forbid cmd minecart");
        check(Mc264WorldOps.isForbiddenEntityId("minecraft:spawner_minecart"), "forbid spawner minecart");
        check(!Mc264WorldOps.isForbiddenEntityId("minecraft:zombie"), "allow zombie");
        check(Mc264WorldOps.isForbiddenBlockEntityId("minecraft:command_block"), "forbid cmd block BE");
        check(Mc264WorldOps.isForbiddenBlockEntityId("jigsaw"), "forbid bare jigsaw BE");
        check(!Mc264WorldOps.isForbiddenBlockEntityId("minecraft:chest"), "allow chest BE");

        // 4-5. CompoundTag / TagParser checks (require com.mojang.logging.LogUtils + slf4j on runtime CP).
        boolean ranNbt = false;
        if (hasRuntimeLogging()) {
            runNbtChecks(deep33);
            ranNbt = true;
        }

        // 6. UTF-8 boundary-safe truncation.
        byte[] cjk = "a\u5251b".getBytes(StandardCharsets.UTF_8); // 1 + 3 + 1 = 5 B
        checkEq(1, Mc264WorldOps.truncateUtf8(cjk, 2), "truncate mid-3byte -> 1");
        checkEq(1, Mc264WorldOps.truncateUtf8(cjk, 3), "truncate mid-3byte 3 -> 1");
        checkEq(4, Mc264WorldOps.truncateUtf8(cjk, 4), "truncate after 3byte -> 4");
        checkEq(5, Mc264WorldOps.truncateUtf8(cjk, 10), "truncate full -> 5");

        // 7. WorldBorderInfo wire encoding (80 B) + NaN sanitization.
        byte[] wb = new byte[PlayerOpsCodec.WORLD_BORDER_WIRE_BYTES];
        Mc264WorldOps.encodeWorldBorder(wb, 0, 10.5, -20.25, 100.0, -39.5, -70.25, 60.5, 29.75, Double.NaN, 5.0, 8, 15);
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(wb, 0)) == 10.5, "wb cx");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(wb, 16)) == 100.0, "wb size");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(wb, 56)) == 0.0, "wb NaN sanitized");
        checkEq(8, PlayerOpsCodec.le32(wb, 72), "wb warnBlocks");
        checkEq(15, PlayerOpsCodec.le32(wb, 76), "wb warnTime");

        // 8. BlockShapeBox validation & horizontal rotation.
        check(Mc264WorldOps.isValidShapeBox(0f, 0f, 0f, 1f, 1f, 1f), "unit box valid");
        check(!Mc264WorldOps.isValidShapeBox(0.5f, 0f, 0f, 0.5f, 1f, 1f), "degenerate box invalid");
        check(!Mc264WorldOps.isValidShapeBox(Float.NaN, 0f, 0f, 1f, 1f, 1f), "NaN box invalid");
        check(!Mc264WorldOps.isValidShapeBox(-1.5f, 0f, 0f, 1f, 1f, 1f), "out-of-range box invalid");
        float[] east = Mc264WorldOps.rotateBoxHorizontal(0.25f, 0f, 0f, 0.75f, 1f, 0.5f, 1);
        checkNear(0.5f, east[0], "east x0");
        checkNear(0.25f, east[2], "east z0");
        checkNear(1.0f, east[3], "east x1");
        checkNear(0.75f, east[5], "east z1");
        float[] south = Mc264WorldOps.rotateBoxHorizontal(0.25f, 0f, 0f, 0.75f, 1f, 0.5f, 2);
        checkNear(0.5f, south[2], "south z0");
        checkNear(1.0f, south[5], "south z1");

        // 9. Act.dig tag-filter wire decoding, Refusal ordinals, TagFilter, and DropBag (pure).
        runDigTagPureChecks();

        // 10. Real Minecraft 26.4.1 registry tag resolution and Digging block-state checks.
        boolean ranDigBoot = false;
        if (hasBootstrapRuntimeDeps()) {
            DigBootstrapChecks.run();
            ranDigBoot = true;
        }

        // 11. Pillar J PR 1: ITEM_DEFAULT_* equippable/fire-immune masks, sync ops, time-set parser,
        //    MITX_FLAG_NO_REEQUIP_ANIM, client option/pause flags, and Mc264DataResources.invalidateClient.
        checkEq(28, PlayerOpsCodec.SYNC_OP_OPEN_VANILLA_MENU, "SYNC_OP_OPEN_VANILLA_MENU == 28");
        checkEq(29, PlayerOpsCodec.SYNC_OP_COMPONENT_SET_CONTAINER, "SYNC_OP_COMPONENT_SET_CONTAINER == 29");
        checkEq(0, PlayerOpsCodec.VANILLA_MENU_ENDER_CHEST, "VANILLA_MENU_ENDER_CHEST == 0");
        checkEq(256, PlayerOpsCodec.CONTAINER_SET_MAX_SLOTS, "CONTAINER_SET_MAX_SLOTS == 256");
        checkEq(99, PlayerOpsCodec.CONTAINER_SET_MAX_COUNT, "CONTAINER_SET_MAX_COUNT == 99");
        checkEq(1 << 11, com.marrow.hostcore.ItemExtras.FLAG_NO_REEQUIP_ANIM, "FLAG_NO_REEQUIP_ANIM bit 11");
        checkEq(3, com.marrow.hostcore.DebugScreenCodec.OPT_PARTICLES, "OPT_PARTICLES == 3");
        checkEq(4, com.marrow.hostcore.DebugScreenCodec.OPT_BIOME_BLEND_RADIUS, "OPT_BIOME_BLEND_RADIUS == 4");
        checkEq(5, com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, "OPT_HIDE_LIGHTNING_FLASHES == 5");
        check(com.marrow.hostcore.DebugScreenCodec.isKnownClientOption(
            com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES), "OPT_HIDE_LIGHTNING_FLASHES known");
        check(!com.marrow.hostcore.DebugScreenCodec.isWritableClientOption(
            com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES), "OPT_HIDE_LIGHTNING_FLASHES read-only");
        checkEq(0, Mc264DebugScreen.encodeBooleanOption(Boolean.FALSE), "encodeBooleanOption(false) == 0");
        checkEq(1, Mc264DebugScreen.encodeBooleanOption(Boolean.TRUE), "encodeBooleanOption(true) == 1");
        checkEq(-1, Mc264DebugScreen.encodeBooleanOption(null), "encodeBooleanOption(null) == -1");
        byte[] hlfGet = new byte[] { (byte) com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0 };
        byte[] hlfOut4 = new byte[4];
        checkEq(-1, Mc264DebugScreen.handleOptionGet(null, hlfGet, 4, hlfOut4, 4), "handleOptionGet null mc fails closed");
        checkEq(-1, Mc264DebugScreen.handleOptionGet(null, hlfGet, 3, hlfOut4, 4), "handleOptionGet bad inLen");
        checkEq(-1, Mc264DebugScreen.handleOptionGet(null, hlfGet, 4, hlfOut4, 3), "handleOptionGet bad outCap");
        byte[] hlfSet0 = new byte[] { (byte) com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0, 0, 0, 0, 0 };
        byte[] hlfSet1 = new byte[] { (byte) com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0, 1, 0, 0, 0 };
        byte[] hlfOut1 = new byte[] { 1 };
        checkEq(1, Mc264DebugScreen.handleOptionSet(null, hlfSet0, 8, hlfOut1, 1), "handleOptionSet(0) reply len");
        checkEq(0, hlfOut1[0], "handleOptionSet(0) refused");
        hlfOut1[0] = 1;
        checkEq(1, Mc264DebugScreen.handleOptionSet(null, hlfSet1, 8, hlfOut1, 1), "handleOptionSet(1) reply len");
        checkEq(0, hlfOut1[0], "handleOptionSet(1) refused");
        checkEq(-1, Mc264DebugScreen.handleOptionSet(null, hlfSet0, 4, hlfOut1, 1), "handleOptionSet bad inLen");
        checkEq(-1, Mc264DebugScreen.handleOptionSet(null, hlfSet0, 8, hlfOut1, 0), "handleOptionSet bad outCap");
        try (java.io.InputStream is = Mc264DebugScreen.class.getResourceAsStream("Mc264DebugScreen.class")) {
            check(is != null, "Mc264DebugScreen.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean getCallsHide = false;
            boolean setCallsWritable = false;
            boolean setCallsHide = false;
            boolean resolveCallsHide = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!mn.equals("handleOptionGet") && !mn.equals("handleOptionSet") && !mn.equals("resolveIntOption")) {
                    continue;
                }
                if (mm.code().isEmpty()) {
                    continue;
                }
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        String desc = inv.type().stringValue();
                        boolean isHide = owner.equals("net/minecraft/client/Options")
                            && name.equals("hideLightningFlash")
                            && desc.equals("()Lnet/minecraft/client/OptionInstance;");
                        if (mn.equals("handleOptionGet") && isHide) {
                            getCallsHide = true;
                        } else if (mn.equals("handleOptionSet")) {
                            if (name.equals("hideLightningFlash")) {
                                setCallsHide = true;
                            }
                            if (owner.equals("com/marrow/hostcore/DebugScreenCodec")
                                && name.equals("isWritableClientOption")
                                && desc.equals("(I)Z")) {
                                setCallsWritable = true;
                            }
                        } else if (mn.equals("resolveIntOption") && name.equals("hideLightningFlash")) {
                            resolveCallsHide = true;
                        }
                    }
                }
            }
            check(getCallsHide, "handleOptionGet invokes Options.hideLightningFlash()");
            check(setCallsWritable, "handleOptionSet checks DebugScreenCodec.isWritableClientOption");
            check(!setCallsHide, "handleOptionSet never invokes hideLightningFlash");
            check(!resolveCallsHide, "resolveIntOption never invokes hideLightningFlash");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264DebugScreen.class", ioe);
        }
        checkEq(1 << 13, com.marrow.hostcore.HudPhaseCodec.BAR_FLAG_PAUSED, "BAR_FLAG_PAUSED bit 13");
        checkEq(64, com.marrow.hostcore.LodBridgeCodec.CAMERA_FLAG_PAUSED, "CAMERA_FLAG_PAUSED bit 6");
        check((com.marrow.hostcore.LodBridgeCodec.CAMERA_FLAG_VALID_MASK
            & com.marrow.hostcore.LodBridgeCodec.CAMERA_FLAG_PAUSED) != 0, "CAMERA_FLAG_PAUSED in valid mask");

        check(Mc264WorldOps.isValidItemDefaultMask(0), "mask 0 valid");
        check(Mc264WorldOps.isValidItemDefaultMask(
            PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE | PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE),
            "clear equippable + fire immune valid");
        check(Mc264WorldOps.isValidItemDefaultMask(
            PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE | PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE),
            "restore equippable + clear fire immune valid");
        check(!Mc264WorldOps.isValidItemDefaultMask(
            PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE | PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE),
            "clear+restore equippable rejected");
        check(!Mc264WorldOps.isValidItemDefaultMask(
            PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE | PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE),
            "fire+clear fire rejected");
        check(!Mc264WorldOps.isValidItemDefaultMask(1 << 6), "unknown item default bit rejected");

        checkEq(0L, Mc264WorldOps.parseTimeSetTicks("0"), "time 0");
        checkEq(6000L, Mc264WorldOps.parseTimeSetTicks("6000"), "time 6000");
        checkEq(6000L, Mc264WorldOps.parseTimeSetTicks("6000t"), "time 6000t");
        checkEq(200L, Mc264WorldOps.parseTimeSetTicks("10s"), "time 10s");
        checkEq(24000L, Mc264WorldOps.parseTimeSetTicks("1d"), "time 1d");
        checkEq(-1L, Mc264WorldOps.parseTimeSetTicks("noon"), "time noon is marker");
        checkEq(-1L, Mc264WorldOps.parseTimeSetTicks("-1"), "time -1 rejected");
        checkEq(-1L, Mc264WorldOps.parseTimeSetTicks("99999999999"), "time overflow rejected");
        checkEq(-1L, Mc264WorldOps.parseTimeSetTicks("100000d"), "time day overflow rejected");
        checkEq(-1L, Mc264WorldOps.parseTimeSetTicks("t"), "bare suffix rejected");

        // 11b. Issue #883: idempotent `/difficulty <level>` parser, matcher, and Mc264Adapter wiring
        //      (pure on compile-only 18-JAR MARROW_MC264_CP; avoids Difficulty.<clinit> -> authlib).
        checkEq(com.marrow.hostcore.WorldMetaCodec.DIFFICULTY_PEACEFUL,
            Mc264WorldOps.parseDifficultySetId("/difficulty peaceful"), "parse /difficulty peaceful");
        checkEq(com.marrow.hostcore.WorldMetaCodec.DIFFICULTY_EASY,
            Mc264WorldOps.parseDifficultySetId("/difficulty easy"), "parse /difficulty easy");
        checkEq(com.marrow.hostcore.WorldMetaCodec.DIFFICULTY_NORMAL,
            Mc264WorldOps.parseDifficultySetId("/difficulty normal"), "parse /difficulty normal");
        checkEq(com.marrow.hostcore.WorldMetaCodec.DIFFICULTY_HARD,
            Mc264WorldOps.parseDifficultySetId("/difficulty hard"), "parse /difficulty hard");
        checkEq(0, Mc264WorldOps.parseDifficultySetId("difficulty peaceful"), "parse bare difficulty peaceful");
        checkEq(1, Mc264WorldOps.parseDifficultySetId("difficulty easy"), "parse bare difficulty easy");
        checkEq(2, Mc264WorldOps.parseDifficultySetId("difficulty normal"), "parse bare difficulty normal");
        checkEq(3, Mc264WorldOps.parseDifficultySetId("difficulty hard"), "parse bare difficulty hard");
        String[] badDiffCmds = {
            null, "", "/difficulty", "difficulty", "/difficulty ", "/difficulty  normal",
            "/ difficulty normal", " /difficulty normal", "/difficulty normal ",
            "/difficulty normal extra", "//difficulty normal", "/difficulty NORMAL",
            "/difficulty hardcore", "/difficulty 2", "/difficulty\tnormal", "/time set 6000"
        };
        for (String bad : badDiffCmds) {
            checkEq(-1, Mc264WorldOps.parseDifficultySetId(bad), "reject difficulty cmd: " + bad);
            check(!Mc264WorldOps.isIdempotentDifficulty(2, bad), "not idempotent for bad cmd: " + bad);
            check(!Mc264WorldOps.isIdempotentDifficulty(-1, bad), "not idempotent for -1 current: " + bad);
        }
        check(Mc264WorldOps.isIdempotentDifficulty(2, "/difficulty normal"), "normal matches normal");
        check(Mc264WorldOps.isIdempotentDifficulty(0, "difficulty peaceful"), "peaceful matches peaceful");
        check(!Mc264WorldOps.isIdempotentDifficulty(2, "/difficulty hard"), "normal != hard");
        check(!Mc264WorldOps.isIdempotentDifficulty(3, "/difficulty normal"), "hard != normal");
        check(!Mc264WorldOps.isIdempotentDifficulty(-1, "/difficulty normal"), "invalid current != normal");
        check(!Mc264WorldOps.tryHandleIdempotentDifficulty(null, "/difficulty normal"), "null srv fails closed");
        check(!Mc264WorldOps.tryHandleIdempotentDifficulty(null, null), "null srv+cmd fails closed");
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264Adapter.class")) {
            check(is != null, "Mc264Adapter.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            int diffIdx = -1;
            int execIdx = -1;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("onServerCommand") || mm.code().isEmpty()) {
                    continue;
                }
                int pos = 0;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        String desc = inv.type().stringValue();
                        if (owner.equals("com/marrow/mc264/Mc264WorldOps")
                            && name.equals("tryHandleIdempotentDifficulty")
                            && desc.equals("(Lnet/minecraft/server/MinecraftServer;Ljava/lang/String;)Z")) {
                            diffIdx = pos;
                        } else if (owner.equals("net/minecraft/commands/Commands")
                            && name.equals("performPrefixedCommand") && execIdx < 0) {
                            execIdx = pos;
                        }
                    }
                    pos++;
                }
            }
            check(diffIdx >= 0, "onServerCommand invokes Mc264WorldOps.tryHandleIdempotentDifficulty");
            check(execIdx > diffIdx, "tryHandleIdempotentDifficulty runs before Commands.performPrefixedCommand");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264Adapter.class", ioe);
        }

        // Fail-closed sync calls with null server / bad padding.
        byte[] menuOut = new byte[1];
        checkEq(1, Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_OPEN_VANILLA_MENU,
            new byte[8], 8, menuOut, 1), "open_vanilla_menu null srv writes 1B");
        checkEq(0, menuOut[0], "open_vanilla_menu null srv returns false");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_OPEN_VANILLA_MENU,
            new byte[4], 4, menuOut, 1), "open_vanilla_menu short req rejected");
        byte[] contOut = new byte[4];
        checkEq(4, Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_COMPONENT_SET_CONTAINER,
            new byte[8], 8, contOut, 4), "component_set_container null srv writes 4B");
        checkEq(com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID,
            PlayerOpsCodec.le32(contOut, 0), "component_set_container null srv returns META_ID_INVALID");

        Mc264DataResources dr = new Mc264DataResources(() -> null, () -> null);
        long rev0 = dr.clientRevision();
        dr.invalidateClient();
        checkEq(rev0 + 1L, dr.clientRevision(), "invalidateClient bumps clientRevision");

        testSyncSpawnEntityNbtPure();
        testItemCraftedPure();
        testChunkBlockEntitiesPure();
        testContainerInUsePure();
        testContainerNamePure();
        testCampfireInfoPure();
        testTrialSpawnerCooldownPure();
        testSignIsWaxedPure();
        testChunkTicketsPure();
        testPlayerItemCooldownPure();
        testBlockDestroyInfoPure();
        if (ranDigBoot) {
            testChunkBlockEntitiesBootstrapped();
            ContainerInUseBootstrapChecks.run();
            ContainerNameBootstrapChecks.run();
            ChunkTicketBootstrapChecks.run();
            PlayerItemCooldownBootstrapChecks.run();
            CampfireInfoBootstrapChecks.run();
            TrialSpawnerCooldownBootstrapChecks.run();
            BlockDestroyInfoBootstrapChecks.run();
            SignIsWaxedBootstrapChecks.run();
        }

        System.out.println("[Mc264WorldOpsTest] PASS (" + checks + " checks"
            + (ranNbt ? ", incl. NBT" : "; NBT skipped on compile-only CP")
            + (ranDigBoot ? ", incl. DigBootstrap" : "; DigBootstrap skipped on compile-only CP") + ")");
    }

    private static byte[] blockDestroyReq(int playerId, int dim, int x, int y, int z) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_INFO_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, playerId);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 4, dim);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 8, x);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 12, y);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 16, z);
        return req;
    }

    private static void testBlockDestroyInfoPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_BLOCK_DESTROY_INFO;
        final int reqLen = com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_INFO_REQ_WIRE_BYTES;
        final int respLen = com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_INFO_RESP_WIRE_BYTES;
        checkEq(179, op, "bdi: HC_BLOCK_DESTROY_INFO == 179");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "bdi: in HostCallCodec range");
        checkEq(20, reqLen, "bdi: reqLen == 20");
        checkEq(10, respLen, "bdi: respLen == 10");

        byte[] req = blockDestroyReq(0, 0, 1, 64, 2);
        byte[] out = new byte[respLen];

        // Buffer-bound validation and unbound adapter.
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockDestroyInfo(null, null, reqLen, out, respLen), "bdi: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockDestroyInfo(null, req, reqLen, null, respLen), "bdi: null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockDestroyInfo(null, req, reqLen - 1, out, respLen), "bdi: short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockDestroyInfo(null, new byte[reqLen + 1], reqLen + 1, out, respLen), "bdi: long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockDestroyInfo(null, new byte[reqLen - 1], reqLen, out, respLen), "bdi: short backing in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcBlockDestroyInfo(null, req, reqLen, out, respLen - 1), "bdi: short outCap");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcBlockDestroyInfo(null, req, reqLen, new byte[respLen - 1], respLen), "bdi: short backing out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.hcBlockDestroyInfo(null, req, reqLen, out, respLen), "bdi: null ad direct");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.handleHostCall(null, op, req, reqLen, out, respLen), "bdi: null ad dispatch");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.encodeBlockDestroyInfo(null, null, null, null, out, respLen - 1), "bdi: encode short cap");
        out[0] = 1;
        checkEq(1, Mc264BlockOps.encodeBlockDestroyInfo(null, null, null, null, out, respLen), "bdi: encode null args len");
        checkEq(0, out[0], "bdi: encode null args absent");

        // Default ClientLookup.localPlayerGameMode() returns null (fail closed).
        Mc264BlockOps.ClientLookup stubLookup = new Mc264BlockOps.ClientLookup() {
            @Override public net.minecraft.world.level.Level levelForDim(int dim) { return null; }
            @Override public net.minecraft.world.entity.player.Player localPlayer() { return null; }
            @Override public boolean isClientThread() { return false; }
        };
        check(stubLookup.localPlayerGameMode() == null, "bdi: default localPlayerGameMode is null");

        // Bytecode contract: Mc264BlockOps & ClientLookup have zero net/minecraft/client/ refs,
        // handleHostCall dispatches hcBlockDestroyInfo, encodeBlockDestroyInfo uses getChunkNow +
        // blockActionRestricted + getDestroyProgress, and Mc264BlockOpsClient$1 calls getPlayerMode().
        for (String cls : new String[] { "Mc264BlockOps.class", "Mc264BlockOps$ClientLookup.class" }) {
            try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream(cls)) {
                check(is != null, "bdi: readable " + cls);
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean refsClient = false;
                for (java.lang.classfile.constantpool.PoolEntry pe : cm.constantPool()) {
                    if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce
                        && ce.asInternalName().startsWith("net/minecraft/client/")) {
                        refsClient = true;
                        break;
                    }
                }
                check(!refsClient, "bdi: " + cls + " has zero net/minecraft/client/ refs");
                if (cls.equals("Mc264BlockOps.class")) {
                    boolean dispatches = false;
                    boolean callsChunkNow = false;
                    boolean callsRestricted = false;
                    boolean callsProgress = false;
                    for (java.lang.classfile.MethodModel mm : cm.methods()) {
                        if (mm.code().isEmpty()) continue;
                        String mn = mm.methodName().stringValue();
                        for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                            if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                String name = inv.name().stringValue();
                                if (mn.equals("handleHostCall") && name.equals("hcBlockDestroyInfo")) {
                                    dispatches = true;
                                } else if (mn.equals("encodeBlockDestroyInfo")) {
                                    if (name.equals("getChunkNow")) callsChunkNow = true;
                                    if (name.equals("blockActionRestricted")) callsRestricted = true;
                                    if (name.equals("getDestroyProgress")) callsProgress = true;
                                }
                            }
                        }
                    }
                    check(dispatches, "bdi: handleHostCall dispatches hcBlockDestroyInfo");
                    check(callsChunkNow, "bdi: encodeBlockDestroyInfo calls getChunkNow");
                    check(callsRestricted, "bdi: encodeBlockDestroyInfo calls blockActionRestricted");
                    check(callsProgress, "bdi: encodeBlockDestroyInfo calls getDestroyProgress");
                }
            } catch (java.io.IOException ioe) {
                throw new AssertionError("[Mc264WorldOpsTest] failed reading " + cls, ioe);
            }
        }
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264BlockOpsClient$1.class")) {
            check(is != null, "bdi: readable Mc264BlockOpsClient$1.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean callsGetPlayerMode = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("localPlayerGameMode") || mm.code().isEmpty()) continue;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && inv.owner().asInternalName().equals("net/minecraft/client/multiplayer/MultiPlayerGameMode")
                        && inv.name().stringValue().equals("getPlayerMode")
                        && inv.type().stringValue().equals("()Lnet/minecraft/world/level/GameType;")) {
                        callsGetPlayerMode = true;
                    }
                }
            }
            check(callsGetPlayerMode, "bdi: Mc264BlockOpsClient$1.localPlayerGameMode calls getPlayerMode");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264BlockOpsClient$1.class", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads LocalPlayer, Blocks, or Bootstrap. */
    private static final class BlockDestroyInfoBootstrapChecks {
        private BlockDestroyInfoBootstrapChecks() {}

        private static final class StubFluidInteraction extends net.minecraft.world.entity.EntityFluidInteraction {
            boolean eyeInWater;

            @Override
            public boolean isEyeInFluid(net.minecraft.tags.TagKey<net.minecraft.world.level.material.Fluid> tag) {
                return eyeInWater && tag != null && Identifier.withDefaultNamespace("water").equals(tag.location());
            }
        }

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Map<net.minecraft.core.BlockPos, BlockState> states;
            boolean empty;

            StubChunk() {
                super(null, null);
            }

            @Override public boolean isEmpty() { return empty; }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public boolean hasChunk(int cx, int cz) {
                net.minecraft.world.level.chunk.LevelChunk c =
                    loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
                return c != null && !c.isEmpty();
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("BDI unexpected synchronous getChunk(" + cx + ", " + cz + ", load=" + load + ")");
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            StubChunkCache cache;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            @SuppressWarnings("deprecation")
            public boolean hasChunk(int cx, int cz) {
                return cache.hasChunk(cx, cz);
            }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                net.minecraft.world.level.chunk.LevelChunk c =
                    cache.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (c == null || c.isEmpty()) {
                    throw new AssertionError("BDI unexpected getBlockState on unloaded chunk at " + pos);
                }
                return c.getBlockState(pos);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("BDI unexpected getChunkAt(" + pos + ")");
            }
        }

        private static StubFluidInteraction initPlayer(
            net.minecraft.world.entity.player.Player p,
            int id,
            net.minecraft.world.level.Level level
        ) throws Exception {
            StubFluidInteraction fi = new StubFluidInteraction();
            net.minecraft.world.entity.player.PlayerEquipment eq =
                new net.minecraft.world.entity.player.PlayerEquipment(p);
            net.minecraft.world.entity.player.Inventory inv =
                new net.minecraft.world.entity.player.Inventory(p, eq);
            net.minecraft.world.entity.player.Abilities ab =
                new net.minecraft.world.entity.player.Abilities();
            ab.mayBuild = true;
            net.minecraft.world.entity.ai.attributes.AttributeMap attrs =
                new net.minecraft.world.entity.ai.attributes.AttributeMap(
                    net.minecraft.world.entity.player.Player.createAttributes().build());
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.Entity.class, "id", id);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.Entity.class, "level", level);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.Entity.class, "onGround", true);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.Entity.class, "removalReason", null);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.Entity.class, "fluidInteraction", fi);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.LivingEntity.class, "attributes", attrs);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.LivingEntity.class, "activeEffects", new HashMap<>());
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.LivingEntity.class, "equipment", eq);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.player.Player.class, "inventory", inv);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.player.Player.class, "abilities", ab);
            return fi;
        }

        private static void checkAbsent(Mc264Adapter ad, int pid, int dim, int x, int y, int z, String label) {
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_INFO_RESP_WIRE_BYTES];
            out[0] = 1;
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_BLOCK_DESTROY_INFO,
                blockDestroyReq(pid, dim, x, y, z), 20, out, out.length);
            checkEq(1, rc, label + " rc");
            checkEq(0, out[0] & 0xFF, label + " absent tag");
        }

        private static int checkPresent(
            Mc264Adapter ad, int pid, int dim, net.minecraft.core.BlockPos pos,
            BlockState expState, boolean expRestricted, boolean expNonpos, String label
        ) {
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_INFO_RESP_WIRE_BYTES];
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_BLOCK_DESTROY_INFO,
                blockDestroyReq(pid, dim, pos.getX(), pos.getY(), pos.getZ()), 20, out, out.length);
            checkEq(10, rc, label + " rc");
            checkEq(1, out[0] & 0xFF, label + " present tag");
            int expFlags = (expRestricted ? com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_FLAG_RESTRICTED : 0)
                | (expNonpos ? com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_FLAG_NONPOSITIVE : 0);
            checkEq(expFlags, out[1] & 0xFF, label + " flags");
            checkEq(Block.getId(expState), com.marrow.hostcore.HostCallCodec.getLe32(out, 2), label + " stateId");
            return com.marrow.hostcore.HostCallCodec.getLe32(out, 6);
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] BlockDestroyInfoBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            if (!Mc264BlockOps.areItemComponentsBound()) {
                net.minecraft.core.HolderLookup.Provider worldLookup =
                    net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
                net.minecraft.core.HolderLookup.Provider reloadable =
                    net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
                for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                    : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                    p.apply();
                }
            }

            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            java.nio.file.Path tmpClient = java.nio.file.Files.createTempDirectory("marrow-wops-bdi-c-");
            java.nio.file.Path tmpDed = java.nio.file.Files.createTempDirectory("marrow-wops-bdi-d-");
            HostCoreRuntime clientRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpClient, HostAbi.MC_26_4_1, true, false, false);
            HostCoreRuntime dedRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDed, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter clientAd = new Mc264Adapter(clientRt);
                Mc264Adapter dedAd = new Mc264Adapter(dedRt);

                net.minecraft.core.BlockPos stonePos = new net.minecraft.core.BlockPos(1, 64, 2);
                net.minecraft.core.BlockPos dirtPos = new net.minecraft.core.BlockPos(2, 64, 2);
                net.minecraft.core.BlockPos bedrockPos = new net.minecraft.core.BlockPos(3, 64, 2);
                net.minecraft.core.BlockPos torchPos = new net.minecraft.core.BlockPos(4, 64, 2);
                net.minecraft.core.BlockPos airPos = new net.minecraft.core.BlockPos(5, 64, 2);
                net.minecraft.core.BlockPos negPos = new net.minecraft.core.BlockPos(-1, 64, -1);

                BlockState stone = Blocks.STONE.defaultBlockState();
                BlockState dirt = Blocks.DIRT.defaultBlockState();
                BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
                BlockState torch = Blocks.TORCH.defaultBlockState();
                BlockState air = Blocks.AIR.defaultBlockState();

                StubChunk chunk00 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunk00.states = new HashMap<>();
                chunk00.states.put(stonePos, stone);
                chunk00.states.put(dirtPos, dirt);
                chunk00.states.put(bedrockPos, bedrock);
                chunk00.states.put(torchPos, torch);
                chunk00.states.put(airPos, air);

                StubChunk chunkNeg = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunkNeg.states = new HashMap<>();
                chunkNeg.states.put(negPos, stone);

                StubChunk emptyChunk = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                emptyChunk.states = new HashMap<>();
                emptyChunk.empty = true;

                StubChunkCache cache = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(-1, -1), chunkNeg);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), emptyChunk);

                StubLevel clientLevel = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
                clientLevel.cache = cache;
                clientLevel.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                StubLevel otherLevel = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
                otherLevel.cache = cache;
                otherLevel.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                net.minecraft.client.player.LocalPlayer lp =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.client.player.LocalPlayer.class);
                StubFluidInteraction lpFi = initPlayer(lp, 42, clientLevel);

                // Missing ClientLookup -> absent.
                Mc264BlockOps.setClientLookup(null);
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: no lookup");

                final boolean[] onClient = { false };
                final net.minecraft.world.entity.player.Player[] activeLp = { lp };
                final net.minecraft.world.level.Level[] activeLvl = { clientLevel };
                final net.minecraft.world.level.GameType[] activeMode = { null };
                Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                    @Override public net.minecraft.world.level.Level levelForDim(int dim) {
                        return dim == 0 ? activeLvl[0] : null;
                    }
                    @Override public net.minecraft.world.entity.player.Player localPlayer() { return activeLp[0]; }
                    @Override public boolean isClientThread() { return onClient[0]; }
                    @Override public net.minecraft.world.level.GameType localPlayerGameMode() { return activeMode[0]; }
                });

                // Off client thread, dedicated server off-thread, null GameType, null player, other player.
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: off client thread");
                onClient[0] = true;
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: null GameType");
                activeMode[0] = net.minecraft.world.level.GameType.SURVIVAL;
                checkAbsent(dedAd, 0, 0, 1, 64, 2, "bdi: dedicated server off-thread");
                activeLp[0] = null;
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: null localPlayer");
                activeLp[0] = lp;
                checkAbsent(clientAd, 99, 0, 1, 64, 2, "bdi: other player on client");

                // Removed player, mismatched dim, mismatched player.level(), OOB, empty & unloaded chunk.
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.Entity.class,
                    "removalReason", net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: removed player");
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.Entity.class,
                    "removalReason", null);
                checkAbsent(clientAd, 0, -1, 1, 64, 2, "bdi: mismatched dim -1");
                checkAbsent(clientAd, 0, 999, 1, 64, 2, "bdi: unknown dim 999");
                activeLvl[0] = otherLevel;
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: mismatched player.level()");
                activeLvl[0] = clientLevel;
                checkAbsent(clientAd, 0, 0, 1, -65, 2, "bdi: below minY");
                checkAbsent(clientAd, 0, 0, 1, 320, 2, "bdi: above maxY");
                checkAbsent(clientAd, 0, 0, 30_000_001, 64, 2, "bdi: OOB X");
                checkAbsent(clientAd, 0, 0, 1, 64, -30_000_001, "bdi: OOB Z");
                checkAbsent(clientAd, 0, 0, 32, 64, 0, "bdi: empty chunk");
                checkAbsent(clientAd, 0, 0, 160, 64, 160, "bdi: unloaded chunk");

                // Survival: normal stone (LOCAL_PLAYER_ID and explicit 42), negative coords, air, bedrock, 0-hardness torch.
                float expStoneBare = 1.0f / 1.5f / 100.0f;
                int bits0 = checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: surv stone local");
                checkNear(expStoneBare, Float.intBitsToFloat(bits0), "bdi: surv stone local prog");
                int bits42 = checkPresent(clientAd, 42, 0, stonePos, stone, false, false, "bdi: surv stone 42");
                checkNear(expStoneBare, Float.intBitsToFloat(bits42), "bdi: surv stone 42 prog");
                int bitsNeg = checkPresent(clientAd, 0, 0, negPos, stone, false, false, "bdi: surv neg coords");
                checkNear(expStoneBare, Float.intBitsToFloat(bitsNeg), "bdi: surv neg prog");
                int bitsBedrock = checkPresent(clientAd, 0, 0, bedrockPos, bedrock, false, true, "bdi: surv bedrock");
                checkEq(0, bitsBedrock, "bdi: bedrock +0.0 bits");
                int bitsTorch = checkPresent(clientAd, 0, 0, torchPos, torch, false, false, "bdi: surv torch");
                checkEq(0x7F80_0000, bitsTorch, "bdi: torch +Inf bits");
                int bitsAir = checkPresent(clientAd, 0, 0, airPos, air, false, false, "bdi: surv air");
                checkEq(0x7F80_0000, bitsAir, "bdi: air +Inf bits");

                // Survival: airborne (/ 5) and submerged (* SUBMERGED_MINING_SPEED = 0.2).
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.Entity.class, "onGround", false);
                int bitsAirborne = checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: airborne");
                checkNear(expStoneBare / 5.0f, Float.intBitsToFloat(bitsAirborne), "bdi: airborne prog");
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.Entity.class, "onGround", true);
                lpFi.eyeInWater = true;
                float subMult = (float) lp.getAttributeValue(
                    net.minecraft.world.entity.ai.attributes.Attributes.SUBMERGED_MINING_SPEED);
                int bitsWater = checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: underwater");
                checkNear(expStoneBare * subMult, Float.intBitsToFloat(bitsWater), "bdi: underwater prog");
                lpFi.eyeInWater = false;

                // Survival: custom DataComponents.TOOL patch (fast + correct, and zero-speed).
                net.minecraft.world.item.ItemStack fastStick =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK);
                fastStick.set(net.minecraft.core.component.DataComponents.TOOL,
                    new net.minecraft.world.item.component.Tool(
                        List.of(net.minecraft.world.item.component.Tool.Rule.minesAndDrops(
                            net.minecraft.core.HolderSet.direct(BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.STONE)),
                            9.0f)),
                        1.0f, 1, true));
                lp.getInventory().setSelectedItem(fastStick);
                int bitsTool = checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: custom TOOL");
                checkNear(9.0f / 1.5f / 30.0f, Float.intBitsToFloat(bitsTool), "bdi: custom TOOL prog");

                net.minecraft.world.item.ItemStack zeroStick =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK);
                zeroStick.set(net.minecraft.core.component.DataComponents.TOOL,
                    new net.minecraft.world.item.component.Tool(List.of(), 0.0f, 1, true));
                lp.getInventory().setSelectedItem(zeroStick);
                checkEq(0, checkPresent(clientAd, 0, 0, stonePos, stone, false, true, "bdi: zero TOOL"),
                    "bdi: zero TOOL +0.0 bits");
                lp.getInventory().setSelectedItem(net.minecraft.world.item.ItemStack.EMPTY);

                // Survival: zero BLOCK_BREAK_SPEED on stone (0.0) and 0-hardness torch (0/0 = NaN -> +0.0).
                net.minecraft.world.entity.ai.attributes.AttributeInstance breakSpeedAttr =
                    lp.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.BLOCK_BREAK_SPEED);
                check(breakSpeedAttr != null, "bdi: BLOCK_BREAK_SPEED attr present");
                breakSpeedAttr.setBaseValue(0.0);
                checkEq(0, checkPresent(clientAd, 0, 0, stonePos, stone, false, true, "bdi: zero speed stone"),
                    "bdi: zero speed stone +0.0 bits");
                check(Float.isNaN(torch.getDestroyProgress(lp, clientLevel, torchPos)),
                    "bdi: vanilla 0-hardness at 0 speed yields NaN");
                checkEq(0, checkPresent(clientAd, 0, 0, torchPos, torch, false, true, "bdi: zero speed torch"),
                    "bdi: zero speed torch NaN folded to +0.0 bits");
                breakSpeedAttr.setBaseValue(1.0);

                // Adventure: empty hand denied; CAN_BREAK(stone) allows stone and denies dirt; mayBuild allows.
                activeMode[0] = net.minecraft.world.level.GameType.ADVENTURE;
                lp.getAbilities().mayBuild = false;
                checkNear(expStoneBare, Float.intBitsToFloat(
                    checkPresent(clientAd, 0, 0, stonePos, stone, true, false, "bdi: adv empty stone")),
                    "bdi: adv empty stone prog");

                net.minecraft.world.item.ItemStack canBreakStone =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK);
                canBreakStone.set(net.minecraft.core.component.DataComponents.CAN_BREAK,
                    new net.minecraft.world.item.AdventureModePredicate(List.of(
                        net.minecraft.advancements.predicates.BlockPredicate.Builder.block()
                            .of(BuiltInRegistries.BLOCK, Blocks.STONE).build())));
                lp.getInventory().setSelectedItem(canBreakStone);
                checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: adv CAN_BREAK stone allowed");
                checkPresent(clientAd, 0, 0, dirtPos, dirt, true, false, "bdi: adv CAN_BREAK dirt denied");
                // Unloaded chunk with CAN_BREAK held still returns absent without loading chunks.
                checkAbsent(clientAd, 0, 0, 160, 64, 160, "bdi: adv CAN_BREAK unloaded");

                // Spectator: always restricted, even with matching CAN_BREAK.
                activeMode[0] = net.minecraft.world.level.GameType.SPECTATOR;
                checkPresent(clientAd, 0, 0, stonePos, stone, true, false, "bdi: spectator restricted");

                // Adventure with mayBuild = true and Creative with empty hand: unrestricted.
                lp.getInventory().setSelectedItem(net.minecraft.world.item.ItemStack.EMPTY);
                lp.getAbilities().mayBuild = true;
                activeMode[0] = net.minecraft.world.level.GameType.ADVENTURE;
                checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: adv mayBuild allowed");
                activeMode[0] = net.minecraft.world.level.GameType.CREATIVE;
                checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: creative allowed");

                // Integrated / dedicated server thread: resolves ServerPlayer 42 & 99, never wildcards 0,
                // handles null gameMode, removed player, mismatched level, and stopping/stopped server.
                StubLevel serverLevel = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
                serverLevel.cache = cache;
                serverLevel.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                net.minecraft.server.level.ServerPlayer sp42 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
                initPlayer(sp42, 42, serverLevel);
                net.minecraft.server.level.ServerPlayerGameMode gm42 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayerGameMode.class);
                ContainerInUseBootstrapChecks.setField(gm42, net.minecraft.server.level.ServerPlayerGameMode.class,
                    "gameModeForPlayer", net.minecraft.world.level.GameType.ADVENTURE);
                sp42.getAbilities().mayBuild = false;
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.server.level.ServerPlayer.class,
                    "gameMode", gm42);

                net.minecraft.server.level.ServerPlayer sp99 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
                initPlayer(sp99, 99, serverLevel);
                net.minecraft.server.level.ServerPlayerGameMode gm99 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayerGameMode.class);
                ContainerInUseBootstrapChecks.setField(gm99, net.minecraft.server.level.ServerPlayerGameMode.class,
                    "gameModeForPlayer", net.minecraft.world.level.GameType.SURVIVAL);
                ContainerInUseBootstrapChecks.setField(sp99, net.minecraft.server.level.ServerPlayer.class,
                    "gameMode", gm99);

                net.minecraft.server.dedicated.DedicatedPlayerList plist =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
                ContainerInUseBootstrapChecks.setField(plist, net.minecraft.server.players.PlayerList.class,
                    "players", List.of(sp42, sp99));

                net.minecraft.server.dedicated.DedicatedServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "playerList", plist);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "levels", Map.of(net.minecraft.world.level.Level.OVERWORLD, serverLevel));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-bdi-other-server"));
                ContainerInUseBootstrapChecks.setField(clientAd, Mc264Adapter.class, "server", srv);
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "server", srv);

                // Integrated server on client thread: reads LocalPlayer (Creative, unrestricted), hides sp99.
                checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: integ client reads lp");
                checkAbsent(clientAd, 99, 0, 1, 64, 2, "bdi: integ client hides sp99");
                checkAbsent(dedAd, 42, 0, 1, 64, 2, "bdi: ded off server thread");

                // Switch to server thread.
                onClient[0] = false;
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                checkPresent(dedAd, 42, 0, stonePos, stone, true, false, "bdi: srv sp42 adv restricted");
                checkPresent(dedAd, 99, 0, stonePos, stone, false, false, "bdi: srv sp99 surv allowed");
                checkAbsent(dedAd, 0, 0, 1, 64, 2, "bdi: srv 0 no wildcard");
                checkAbsent(dedAd, 777, 0, 1, 64, 2, "bdi: srv missing 777");

                // Null ServerPlayerGameMode / null gameModeForPlayer / mismatched level / removed.
                ContainerInUseBootstrapChecks.setField(gm99, net.minecraft.server.level.ServerPlayerGameMode.class,
                    "gameModeForPlayer", null);
                checkAbsent(dedAd, 99, 0, 1, 64, 2, "bdi: srv null gameModeForPlayer");
                ContainerInUseBootstrapChecks.setField(sp99, net.minecraft.server.level.ServerPlayer.class,
                    "gameMode", null);
                checkAbsent(dedAd, 99, 0, 1, 64, 2, "bdi: srv null gameMode");
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.Entity.class,
                    "level", otherLevel);
                checkAbsent(dedAd, 42, 0, 1, 64, 2, "bdi: srv mismatched level");
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.Entity.class,
                    "level", serverLevel);
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.Entity.class,
                    "removalReason", net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                checkAbsent(dedAd, 42, 0, 1, 64, 2, "bdi: srv removed player");
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.Entity.class,
                    "removalReason", null);

                // Stopping and stopped server -> absent.
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopping", true);
                checkAbsent(dedAd, 42, 0, 1, 64, 2, "bdi: srv stopping");
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopping", false);
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopped", true);
                checkAbsent(dedAd, 42, 0, 1, 64, 2, "bdi: srv stopped");
            } finally {
                Mc264BlockOps.setClientLookup(null);
                clientRt.shutdown();
                dedRt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpClient);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
                try {
                    java.nio.file.Files.deleteIfExists(tmpDed);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static byte[] cooldownReq(int mcId, int pad, long itemHash) {
        byte[] req = new byte[16];
        PlayerOpsCodec.putLe32(req, 0, mcId);
        PlayerOpsCodec.putLe32(req, 4, pad);
        PlayerOpsCodec.putLe64(req, 8, itemHash);
        return req;
    }

    private static void testPlayerItemCooldownPure() {
        final int op = PlayerOpsCodec.SYNC_OP_PLAYER_ITEM_COOLDOWN;
        final long shieldHash = Xxh64.hash("minecraft:shield");
        byte[] req = cooldownReq(0, 0, shieldHash);
        byte[] out = new byte[4];

        // Buffer-bound validation.
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, null, 16, out, 4), "cd: null in");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, req, 16, null, 4), "cd: null out");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, req, 15, out, 4), "cd: short inLen");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, new byte[17], 17, out, 4), "cd: long inLen");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, new byte[15], 16, out, 4), "cd: short backing in");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, req, 16, out, 3), "cd: short outCap");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, req, 16, new byte[3], 4), "cd: short backing out");

        // Null server + null adapter fails closed across both dispatchers.
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, req, 16, out, 4), "cd: null srv+adapter");
        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        checkEq(-1, ops.handleSyncCall(null, null, op, req, 16, out, 4), "cd: playerOps null srv+adapter");

        // ClientLookup helpers fail closed without a lookup or off the client thread.
        Mc264BlockOps.setClientLookup(null);
        try {
            check(!Mc264BlockOps.isClientThread(), "cd: no lookup not client thread");
            check(Mc264BlockOps.resolveClientLocalPlayer(0) == null, "cd: no lookup null player");
            final boolean[] onClient = { false };
            Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                @Override public net.minecraft.world.level.Level levelForDim(int dim) { return null; }
                @Override public net.minecraft.world.entity.player.Player localPlayer() { return null; }
                @Override public boolean isClientThread() { return onClient[0]; }
            });
            check(!Mc264BlockOps.isClientThread(), "cd: off client thread");
            check(Mc264BlockOps.resolveClientLocalPlayer(0) == null, "cd: off client thread null player");
            onClient[0] = true;
            check(Mc264BlockOps.isClientThread(), "cd: on client thread");
            check(Mc264BlockOps.resolveClientLocalPlayer(0) == null, "cd: null localPlayer");
        } finally {
            Mc264BlockOps.setClientLookup(null);
        }

        // Bytecode contract: Mc264PlayerOps.handleSyncCall routes SYNC_OP_PLAYER_ITEM_COOLDOWN before
        // MinecraftServer.isSameThread, and no shared handler references net/minecraft/client/.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264PlayerOps.class")) {
            check(is != null, "cd: readable Mc264PlayerOps.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            int cdIdx = -1;
            int sameThreadIdx = -1;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("handleSyncCall") || mm.code().isEmpty()) {
                    continue;
                }
                int idx = 0;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (cdIdx < 0 && owner.equals("com/marrow/mc264/Mc264WorldOps")
                            && name.equals("syncPlayerItemCooldown")) {
                            cdIdx = idx;
                        }
                        if (sameThreadIdx < 0 && name.equals("isSameThread")) {
                            sameThreadIdx = idx;
                        }
                    }
                    idx++;
                }
            }
            check(cdIdx >= 0, "cd: handleSyncCall invokes Mc264WorldOps.syncPlayerItemCooldown");
            check(sameThreadIdx > cdIdx, "cd: syncPlayerItemCooldown runs before isSameThread guard");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264PlayerOps.class", ioe);
        }
        for (String cls : new String[] { "Mc264PlayerOps.class", "Mc264WorldOps.class", "Mc264BlockOps.class" }) {
            try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream(cls)) {
                check(is != null, "cd: readable " + cls);
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean refsClient = false;
                for (java.lang.classfile.constantpool.PoolEntry pe : cm.constantPool()) {
                    if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce
                        && ce.asInternalName().startsWith("net/minecraft/client/")) {
                        refsClient = true;
                        break;
                    }
                }
                check(!refsClient, "cd: " + cls + " has zero net/minecraft/client/ class refs");
            } catch (java.io.IOException ioe) {
                throw new AssertionError("[Mc264WorldOpsTest] failed reading " + cls, ioe);
            }
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads LocalPlayer, Items, or Bootstrap. */
    private static final class PlayerItemCooldownBootstrapChecks {
        private PlayerItemCooldownBootstrapChecks() {}

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] PlayerItemCooldownBootstrapChecks failed", e);
            }
        }

        private static float readPct(
            Mc264PlayerOps ops,
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter adapter,
            int mcId,
            int pad,
            long itemHash,
            String label
        ) {
            byte[] out = new byte[] { 1, 2, 3, 4 };
            int rc = ops.handleSyncCall(
                srv, adapter, PlayerOpsCodec.SYNC_OP_PLAYER_ITEM_COOLDOWN,
                cooldownReq(mcId, pad, itemHash), 16, out, 4);
            checkEq(4, rc, label + " rc");
            return Float.intBitsToFloat(PlayerOpsCodec.le32(out, 0));
        }

        private static void runChecked() throws Exception {
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            java.nio.file.Path tmpClient = java.nio.file.Files.createTempDirectory("marrow-wops-cd-c-");
            java.nio.file.Path tmpDed = java.nio.file.Files.createTempDirectory("marrow-wops-cd-d-");
            HostCoreRuntime clientRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpClient, HostAbi.MC_26_4_1, true, false, false);
            HostCoreRuntime dedRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDed, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter clientAd = new Mc264Adapter(clientRt);
                Mc264Adapter dedAd = new Mc264Adapter(dedRt);
                Mc264PlayerOps clientOps = new Mc264PlayerOps(clientRt);
                Mc264PlayerOps dedOps = new Mc264PlayerOps(dedRt);

                final int op = PlayerOpsCodec.SYNC_OP_PLAYER_ITEM_COOLDOWN;
                final long shieldHash = Xxh64.hash("minecraft:shield");
                final long pearlHash = Xxh64.hash("minecraft:ender_pearl");
                final long airHash = Xxh64.hash("minecraft:air");
                final long unknownHash = Xxh64.hash("marrow_test:does_not_exist");
                byte[] out = new byte[4];

                // Without ClientLookup installed, client-thread call fails closed with -1.
                Mc264BlockOps.setClientLookup(null);
                checkEq(-1, clientOps.handleSyncCall(null, clientAd, op, cooldownReq(0, 0, shieldHash), 16, out, 4),
                    "cd boot: missing lookup rejected");

                // Real 26.4.1 LocalPlayer with real ItemCooldowns (remote vanilla server: srv == null).
                net.minecraft.client.player.LocalPlayer lp =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.client.player.LocalPlayer.class);
                net.minecraft.world.item.ItemCooldowns lpCds = new net.minecraft.world.item.ItemCooldowns();
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.Entity.class, "id", 42);
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.player.Player.class, "cooldowns", lpCds);

                final boolean[] onClient = { false };
                final net.minecraft.world.entity.player.Player[] activeLp = { lp };
                Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                    @Override public net.minecraft.world.level.Level levelForDim(int dim) { return null; }
                    @Override public net.minecraft.world.entity.player.Player localPlayer() { return activeLp[0]; }
                    @Override public boolean isClientThread() { return onClient[0]; }
                });

                // Off client thread -> -1.
                checkEq(-1, clientOps.handleSyncCall(null, clientAd, op, cooldownReq(0, 0, shieldHash), 16, out, 4),
                    "cd boot: off client thread rejected");

                onClient[0] = true;
                // Dedicated server rejects off-server-thread reads even if a ClientLookup is present.
                checkEq(-1, dedOps.handleSyncCall(null, dedAd, op, cooldownReq(0, 0, shieldHash), 16, out, 4),
                    "cd boot: dedicated server off-thread rejected");

                // Pre-bind item components fail closed to 0.0 without throwing.
                if (!Mc264BlockOps.areItemComponentsBound()) {
                    checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: pre-bind"),
                        "cd boot: pre-bind 0");
                    net.minecraft.core.HolderLookup.Provider worldLookup =
                        net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
                    net.minecraft.core.HolderLookup.Provider reloadable =
                        net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
                    for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                        : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                        p.apply();
                    }
                }

                // Ready before any cooldown.
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: ready"), "cd boot: ready");

                // 100-tick shield disable (axe hit), then 20 ticks elapsed -> 0.8 (80/100).
                lpCds.addCooldown(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHIELD), 100);
                checkNear(1.0f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: shield 100/100 local"),
                    "cd boot: shield 100/100 local");
                checkNear(1.0f, readPct(clientOps, null, clientAd, 42, 0, shieldHash, "cd boot: shield 100/100 id"),
                    "cd boot: shield 100/100 id");
                checkNear(0.0f, readPct(clientOps, null, clientAd, 99, 0, shieldHash, "cd boot: other player"),
                    "cd boot: other player 0");
                for (int i = 0; i < 20; i++) {
                    lpCds.tick();
                }
                checkNear(0.8f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: shield 80/100 local"),
                    "cd boot: shield 80/100 local");
                checkNear(0.8f, readPct(clientOps, null, clientAd, 42, 0, shieldHash, "cd boot: shield 80/100 id"),
                    "cd boot: shield 80/100 id");
                checkNear(0.0f, readPct(clientOps, null, clientAd, 99, 0, shieldHash, "cd boot: other player 80"),
                    "cd boot: other player still 0");

                // Cooldown inserted by Identifier (matching ClientPacketListener.handleItemCooldown).
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, pearlHash, "cd boot: pearl ready"),
                    "cd boot: pearl ready");
                lpCds.addCooldown(Identifier.withDefaultNamespace("ender_pearl"), 20);
                for (int i = 0; i < 5; i++) {
                    lpCds.tick();
                }
                checkNear(0.75f, readPct(clientOps, null, clientAd, 0, 0, pearlHash, "cd boot: pearl 15/20"),
                    "cd boot: pearl 15/20");
                checkNear(0.75f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: shield 75/100"),
                    "cd boot: shield 75/100");

                // Edge cases: air, unknown item, zero hash, non-zero pad, null localPlayer.
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, airHash, "cd boot: air"), "cd boot: air");
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, unknownHash, "cd boot: unknown"), "cd boot: unknown");
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, 0L, "cd boot: zero hash"), "cd boot: zero hash");
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 1, shieldHash, "cd boot: bad pad"), "cd boot: bad pad");
                activeLp[0] = null;
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: null lp"), "cd boot: null lp");
                activeLp[0] = lp;

                // Integrated server: client thread reads LocalPlayer (0.75) and never leaks ServerPlayer 99 (0.9);
                // server thread reads ServerPlayer 42 (0.5) and 99 (0.9) and never wildcards mcId == 0.
                net.minecraft.server.level.ServerPlayer sp42 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
                net.minecraft.world.item.ItemCooldowns sp42Cds = new net.minecraft.world.item.ItemCooldowns();
                sp42Cds.addCooldown(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHIELD), 10);
                for (int i = 0; i < 5; i++) {
                    sp42Cds.tick();
                }
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.Entity.class, "id", 42);
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.player.Player.class, "cooldowns", sp42Cds);

                net.minecraft.server.level.ServerPlayer sp99 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
                net.minecraft.world.item.ItemCooldowns sp99Cds = new net.minecraft.world.item.ItemCooldowns();
                sp99Cds.addCooldown(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHIELD), 10);
                sp99Cds.tick();
                ContainerInUseBootstrapChecks.setField(sp99, net.minecraft.world.entity.Entity.class, "id", 99);
                ContainerInUseBootstrapChecks.setField(sp99, net.minecraft.world.entity.player.Player.class, "cooldowns", sp99Cds);

                net.minecraft.server.dedicated.DedicatedPlayerList plist =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
                ContainerInUseBootstrapChecks.setField(
                    plist, net.minecraft.server.players.PlayerList.class, "players", List.of(sp42, sp99));

                net.minecraft.server.dedicated.DedicatedServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                ContainerInUseBootstrapChecks.setField(
                    srv, net.minecraft.server.MinecraftServer.class, "playerList", plist);
                ContainerInUseBootstrapChecks.setField(
                    srv, net.minecraft.server.MinecraftServer.class, "serverThread", new Thread("fake-server"));

                checkNear(0.75f, readPct(clientOps, srv, clientAd, 0, 0, shieldHash, "cd boot: integ client 0"),
                    "cd boot: integ client reads LocalPlayer for 0");
                checkNear(0.75f, readPct(clientOps, srv, clientAd, 42, 0, shieldHash, "cd boot: integ client 42"),
                    "cd boot: integ client reads LocalPlayer for 42");
                checkNear(0.0f, readPct(clientOps, srv, clientAd, 99, 0, shieldHash, "cd boot: integ client 99"),
                    "cd boot: integ client hides other player 99");

                // Switch to server thread.
                onClient[0] = false;
                ContainerInUseBootstrapChecks.setField(
                    srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
                checkNear(0.5f, readPct(dedOps, srv, dedAd, 42, 0, shieldHash, "cd boot: srv 42"),
                    "cd boot: srv 42 reads ServerPlayer");
                checkNear(0.9f, readPct(dedOps, srv, dedAd, 99, 0, shieldHash, "cd boot: srv 99"),
                    "cd boot: srv 99 reads ServerPlayer");
                checkNear(0.0f, readPct(dedOps, srv, dedAd, 0, 0, shieldHash, "cd boot: srv 0"),
                    "cd boot: srv 0 does not wildcard");
                checkNear(0.0f, readPct(dedOps, srv, dedAd, 777, 0, shieldHash, "cd boot: srv 777"),
                    "cd boot: srv missing 777");
                checkEq(4, Mc264WorldOps.handleSyncCall(srv, dedAd, op, cooldownReq(99, 0, shieldHash), 16, out, 4),
                    "cd boot: direct handleSyncCall rc");
                checkNear(0.9f, Float.intBitsToFloat(PlayerOpsCodec.le32(out, 0)),
                    "cd boot: direct handleSyncCall 99");
            } finally {
                Mc264BlockOps.setClientLookup(null);
                clientRt.shutdown();
                dedRt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpClient);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
                try {
                    java.nio.file.Files.deleteIfExists(tmpDed);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static void testChunkTicketsPure() {
        final int hcOp = com.marrow.hostcore.HostCallCodec.HC_CHUNK_TICKET;
        checkEq(173, hcOp, "HC_CHUNK_TICKET == 173");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(hcOp), "HC_CHUNK_TICKET in HostCallCodec range");
        checkEq(24, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_REQ_WIRE_BYTES, "chunk ticket req bytes");
        checkEq(4, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_MAX_RADIUS, "chunk ticket max radius");
        checkEq(1_200, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_MAX_TICKS, "chunk ticket max ticks");
        checkEq(1_875_000, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_MAX_COORD, "chunk ticket max coord");
        checkEq(64, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_MAX_PER_SLOT, "chunk ticket max per slot");
        checkEq(256, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_MAX_GLOBAL, "chunk ticket max global");
        // Compile-time flag constant: FLAG_LOADING (2) | FLAG_KEEP_DIMENSION_ACTIVE (8) = 10; never FLAG_PERSIST (1) or FLAG_SIMULATION (4).
        checkEq(10, Mc264ChunkTickets.TICKET_FLAGS, "TICKET_FLAGS == LOADING | KEEP_DIMENSION_ACTIVE");
        check((Mc264ChunkTickets.TICKET_FLAGS & 1) == 0, "TICKET_FLAGS omits FLAG_PERSIST");
        check((Mc264ChunkTickets.TICKET_FLAGS & 4) == 0, "TICKET_FLAGS omits FLAG_SIMULATION");
        check((Mc264ChunkTickets.TICKET_FLAGS & 16) == 0, "TICKET_FLAGS omits FLAG_CAN_EXPIRE_IF_UNLOADED");

        // Wire validation through Mc264CollisionPolicy.handleHostCall (no live server required).
        byte[] req = new byte[24];
        byte[] out = new byte[1];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, out, 0), "chunk ticket outCap 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, null, 1), "chunk ticket null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CollisionPolicy.handleHostCall(null, hcOp, null, 24, out, 1), "chunk ticket null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 23, out, 1), "chunk ticket short in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CollisionPolicy.handleHostCall(null, hcOp, new byte[25], 25, out, 1), "chunk ticket long in");
        for (int pad = 17; pad <= 19; pad++) {
            req[pad] = 1;
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, out, 1), "chunk ticket nonzero pad " + pad);
            req[pad] = 0;
        }
        // Unsigned ticks = 0xFFFF_FFFF, negative/overflow slot, null adapter -> clean bool false (1 byte).
        com.marrow.hostcore.HostCallCodec.putLe32(req, 20, -1);
        checkEq(1, Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, out, 1), "chunk ticket u32 max rc");
        checkEq(0, out[0], "chunk ticket u32 max returns false");
        com.marrow.hostcore.HostCallCodec.putLe32(req, 20, 10);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, 1024);
        checkEq(1, Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, out, 1), "chunk ticket slot 1024 rc");
        checkEq(0, out[0], "chunk ticket slot 1024 returns false");
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, 0);
        checkEq(1, Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, out, 1), "chunk ticket null ad rc");
        checkEq(0, out[0], "chunk ticket null ad returns false");

        // State machine: bounds, extend, add-before-remove, multi-slot sharing, expiry, deferred clearSlot, caps, stop.
        Mc264ChunkTickets.reset();
        List<String> ops = new ArrayList<>();
        boolean[] failAdd = { false };
        Mc264ChunkTickets.TicketSink sink = new Mc264ChunkTickets.TicketSink() {
            @Override
            public boolean add(int dim, int cx, int cz, int radius) {
                if (failAdd[0]) return false;
                ops.add("+" + dim + ":" + cx + "," + cz + ":r" + radius);
                return true;
            }
            @Override
            public boolean remove(int dim, int cx, int cz, int radius) {
                ops.add("-" + dim + ":" + cx + "," + cz + ":r" + radius);
                return true;
            }
        };
        try {
            check(!Mc264ChunkTickets.hasAny(), "initially idle");
            check(Mc264ChunkTickets.snapshotCoveredPredicate() == null, "idle snapshot is null");
            checkEq(0, Mc264ChunkTickets.tick(sink), "idle tick expires 0");

            // Invalid bounds (including Integer.MIN_VALUE and unsigned ticks overflow).
            check(!Mc264ChunkTickets.apply(-1, 0, 0, 0, 0, 10, sink), "reject slot -1");
            check(!Mc264ChunkTickets.apply(1024, 0, 0, 0, 0, 10, sink), "reject slot 1024");
            check(!Mc264ChunkTickets.apply(0, 0, Integer.MIN_VALUE, 0, 0, 10, sink), "reject cx MIN_VALUE");
            check(!Mc264ChunkTickets.apply(0, 0, 0, Integer.MIN_VALUE, 0, 10, sink), "reject cz MIN_VALUE");
            check(!Mc264ChunkTickets.apply(0, 0, Integer.MAX_VALUE, 0, 0, 10, sink), "reject cx MAX_VALUE");
            check(!Mc264ChunkTickets.apply(0, 0, 1_875_001, 0, 0, 10, sink), "reject cx > max");
            check(!Mc264ChunkTickets.apply(0, 0, -1_875_001, 0, 0, 10, sink), "reject cx < -max");
            check(!Mc264ChunkTickets.apply(0, 0, 0, 0, -1, 10, sink), "reject radius -1");
            check(!Mc264ChunkTickets.apply(0, 0, 0, 0, 5, 10, sink), "reject radius 5");
            check(!Mc264ChunkTickets.apply(0, 0, 0, 0, 0, 1_201, sink), "reject ticks 1201");
            check(!Mc264ChunkTickets.apply(0, 0, 0, 0, 0, -1, sink), "reject ticks 0xFFFFFFFF");
            check(ops.isEmpty() && !Mc264ChunkTickets.hasAny(), "rejected calls emit no sink ops");

            // Boundary coords and max radius/ticks accepted; release with ticks == 0.
            check(Mc264ChunkTickets.apply(0, -1, -1_875_000, 1_875_000, 4, 1_200, sink), "accept boundary coords");
            checkEq(4, Mc264ChunkTickets.installedRadius(-1, -1_875_000, 1_875_000), "boundary installed r4");
            var pred = Mc264ChunkTickets.snapshotCoveredPredicate();
            check(pred != null, "active snapshot non-null");
            check(pred.isForced(-1, -1_875_004, 1_875_004), "snapshot covers outer corner");
            check(!pred.isForced(-1, -1_875_005, 1_875_000), "snapshot excludes r+1");
            check(!pred.isForced(0, -1_875_000, 1_875_000), "snapshot respects dim");
            check(!pred.isForced(-1, Integer.MIN_VALUE, Integer.MAX_VALUE), "snapshot overflow-safe");
            check(Mc264ChunkTickets.apply(0, -1, -1_875_000, 1_875_000, 0, 0, sink), "release boundary ticket");
            check(Mc264ChunkTickets.apply(0, -1, -1_875_000, 1_875_000, 0, 0, sink), "idempotent release");
            check(!Mc264ChunkTickets.hasAny(), "idle after release");
            check(ops.equals(List.of("+-1:-1875000,1875000:r4", "--1:-1875000,1875000:r4")),
                "boundary add/remove ops: " + ops);
            ops.clear();

            // Multi-slot sharing, non-shortening extension, and add-before-remove on radius upgrade/downgrade.
            check(Mc264ChunkTickets.apply(1, 0, 5, -7, 1, 5, sink), "slot 1 r1 t5");
            // Same slot asks for shorter TTL and smaller radius: keeps r1 and expiry +5, zero sink churn.
            check(Mc264ChunkTickets.apply(1, 0, 5, -7, 0, 2, sink), "slot 1 shorter does not shrink");
            checkEq(1, ops.size(), "no sink churn on no-op extend");
            // Slot 2 joins with r3 for 2 ticks: adds r3 BEFORE removing r1.
            check(Mc264ChunkTickets.apply(2, 0, 5, -7, 3, 2, sink), "slot 2 r3 t2");
            check(ops.equals(List.of("+0:5,-7:r1", "+0:5,-7:r3", "-0:5,-7:r1")),
                "upgrade adds before removing: " + ops);
            checkEq(2, Mc264ChunkTickets.activeLeaseCount(), "2 active leases");
            ops.clear();

            // Tick 1: both still active. Tick 2: slot 2 expires, downgrades r3 -> r1 (add r1 before remove r3).
            checkEq(0, Mc264ChunkTickets.tick(sink), "tick 1 expires 0");
            check(ops.isEmpty(), "tick 1 no sink ops");
            checkEq(1, Mc264ChunkTickets.tick(sink), "tick 2 expires slot 2");
            check(ops.equals(List.of("+0:5,-7:r1", "-0:5,-7:r3")),
                "downgrade adds before removing: " + ops);
            checkEq(1, Mc264ChunkTickets.installedRadius(0, 5, -7), "slot 1 r1 remains installed");
            ops.clear();

            // At tick 2, slot 1 extends by 4 ticks (expiry = 6 > 5).
            check(Mc264ChunkTickets.apply(1, 0, 5, -7, 1, 4, sink), "slot 1 extends to tick 6");
            check(ops.isEmpty(), "extend same radius emits no sink op");
            checkEq(0, Mc264ChunkTickets.tick(sink), "tick 3");
            checkEq(0, Mc264ChunkTickets.tick(sink), "tick 4");
            checkEq(0, Mc264ChunkTickets.tick(sink), "tick 5 (extended past 5)");
            checkEq(1, Mc264ChunkTickets.tick(sink), "tick 6 expires slot 1");
            check(ops.equals(List.of("-0:5,-7:r1")), "tick 6 removes r1: " + ops);
            check(!Mc264ChunkTickets.hasAny(), "idle after expiry");
            ops.clear();

            // Deferred (off-thread / mid-chunk-gen) clearSlot leaves DIRTY until next server tick.
            check(Mc264ChunkTickets.apply(3, 0, 9, 9, 2, 100, sink), "slot 3 r2");
            check(Mc264ChunkTickets.apply(4, 0, 9, 9, 2, 100, sink), "slot 4 r2");
            check(Mc264ChunkTickets.apply(3, 0, 10, 10, 0, 100, sink), "slot 3 second chunk");
            ops.clear();
            checkEq(2, Mc264ChunkTickets.clearSlot(3, null), "deferred clearSlot(3) removes 2 leases");
            check(ops.isEmpty(), "deferred clearSlot emits no off-thread sink ops");
            checkEq(1, Mc264ChunkTickets.pendingDirtyCount(), "only (10,10) is dirty; (9,9) still held by slot 4");
            checkEq(0, Mc264ChunkTickets.tick(sink), "tick flushes deferred clear without expiring slot 4");
            check(ops.equals(List.of("-0:10,10:r0")), "deferred clear removed only (10,10): " + ops);
            checkEq(2, Mc264ChunkTickets.installedRadius(0, 9, 9), "slot 4 (9,9) untouched");
            checkEq(0, Mc264ChunkTickets.pendingDirtyCount(), "dirty drained");
            ops.clear();

            // Failed sink.add (unloaded dimension) rolls back lease and returns false.
            failAdd[0] = true;
            check(!Mc264ChunkTickets.apply(4, 99, 1, 1, 0, 20, sink), "failed sink.add returns false");
            failAdd[0] = false;
            checkEq(1, Mc264ChunkTickets.activeLeaseCount(), "failed add rolled back");
            checkEq(-1, Mc264ChunkTickets.installedRadius(99, 1, 1), "failed add not installed");

            // releaseAll removes installed tickets before server stop.
            checkEq(1, Mc264ChunkTickets.releaseAll(sink), "releaseAll removes 1 installed ticket");
            check(ops.equals(List.of("-0:9,9:r2")), "releaseAll removed (9,9): " + ops);
            check(!Mc264ChunkTickets.hasAny(), "idle after releaseAll");
            ops.clear();

            // Per-slot cap (64) and global cap (256), plus renewing an existing ticket while at cap.
            for (int s = 0; s < 4; s++) {
                for (int i = 0; i < 64; i++) {
                    check(Mc264ChunkTickets.apply(s, 0, s * 100 + i, 0, 0, 50, sink),
                        "fill slot " + s + " idx " + i);
                }
                check(!Mc264ChunkTickets.apply(s, 0, 9_999, s, 0, 50, sink), "slot " + s + " rejects 65th");
                check(Mc264ChunkTickets.apply(s, 0, s * 100, 0, 0, 60, sink), "slot " + s + " renews at cap");
            }
            checkEq(256, Mc264ChunkTickets.activeLeaseCount(), "global cap 256 reached");
            check(!Mc264ChunkTickets.apply(5, 0, 777, 777, 0, 50, sink), "slot 5 rejected at global cap");
            // Clearing slot 2 via Mc264CollisionPolicy.clearSlot (null adapter -> deferred) frees 64 slots.
            Mc264CollisionPolicy.clearSlot(null, 2);
            checkEq(192, Mc264ChunkTickets.activeLeaseCount(), "192 after clearing slot 2");
            checkEq(0, Mc264ChunkTickets.activeLeaseCountForSlot(2), "slot 2 count 0");
            check(Mc264ChunkTickets.apply(5, 0, 777, 777, 0, 50, sink), "slot 5 succeeds after slot 2 cleared");
            checkEq(0, Mc264ChunkTickets.pendingDirtyCount(), "apply flushed deferred slot 2 removals");
        } finally {
            Mc264ChunkTickets.reset();
        }

        // Bytecode audit: Mc264ChunkTickets (and its liveSink inner class) never blocks, reflects, or touches client classes.
        try {
            boolean sawAdd = false;
            boolean sawRemove = false;
            for (String res : new String[] {
                "com/marrow/mc264/Mc264ChunkTickets.class",
                "com/marrow/mc264/Mc264ChunkTickets$1.class"
            }) {
                try (java.io.InputStream is = Mc264ChunkTickets.class.getClassLoader().getResourceAsStream(res)) {
                    check(is != null, "class resource present: " + res);
                    var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                    for (var mm : cm.methods()) {
                        var codeOpt = mm.code();
                        if (codeOpt.isEmpty()) continue;
                        for (var el : codeOpt.get()) {
                            if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                String owner = inv.owner().asInternalName();
                                String name = inv.name().stringValue();
                                check(!owner.startsWith("java/lang/reflect/"), "no reflection in " + res + ": " + owner);
                                check(!owner.startsWith("net/minecraft/client/"), "no client class in " + res + ": " + owner);
                                check(!"getChunk".equals(name), "no blocking getChunk in " + res);
                                check(!"setChunkForced".equals(name), "no setChunkForced in " + res);
                                check(!"managedBlock".equals(name), "no managedBlock in " + res);
                                check(!"addTicketAndLoadWithRadius".equals(name), "no eager addTicketAndLoadWithRadius in " + res);
                                if ("net/minecraft/server/level/ServerChunkCache".equals(owner)) {
                                    if ("addTicketWithRadius".equals(name)) sawAdd = true;
                                    if ("removeTicketWithRadius".equals(name)) sawRemove = true;
                                }
                            }
                        }
                    }
                }
            }
            check(sawAdd, "Mc264ChunkTickets invokes ServerChunkCache.addTicketWithRadius");
            check(sawRemove, "Mc264ChunkTickets invokes ServerChunkCache.removeTicketWithRadius");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] bytecode audit failed", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never triggers TicketType/TicketStorage clinit. */
    private static final class ChunkTicketBootstrapChecks {
        private ChunkTicketBootstrapChecks() {}

        static void run() {
            net.minecraft.server.level.TicketType tt = Mc264ChunkTickets.ticketType();
            check(tt.doesLoad(), "marrow:chunk_ticket doesLoad");
            check(tt.shouldKeepDimensionActive(), "marrow:chunk_ticket keeps dimension active");
            check(!tt.persist(), "marrow:chunk_ticket never persists");
            check(!tt.doesSimulate(), "marrow:chunk_ticket does not simulate");
            check(!tt.canExpireIfUnloaded(), "marrow:chunk_ticket does not expire while unloaded");
            check(!tt.hasTimeout(), "marrow:chunk_ticket uses NO_TIMEOUT (host-managed TTL)");
            check(!tt.equals(net.minecraft.server.level.TicketType.FORCED), "distinct from FORCED");
            check(!tt.equals(net.minecraft.server.level.TicketType.PLAYER_LOADING), "distinct from PLAYER_LOADING");
            check(!tt.equals(net.minecraft.server.level.TicketType.DRAGON), "distinct from DRAGON");
            check(!tt.equals(net.minecraft.server.level.TicketType.ENDER_PEARL), "distinct from ENDER_PEARL");
            check(!tt.equals(net.minecraft.server.level.TicketType.PORTAL), "distinct from PORTAL");

            // Idempotent pre-freeze registration into a fresh MappedRegistry<TicketType>.
            MappedRegistry<net.minecraft.server.level.TicketType> reg =
                new MappedRegistry<>(Registries.TICKET_TYPE, Lifecycle.stable());
            net.minecraft.server.level.TicketType r1 = Mc264ChunkTickets.registerTypeInto(reg);
            net.minecraft.server.level.TicketType r2 = Mc264ChunkTickets.registerTypeInto(reg);
            check(r1 == r2, "registerTypeInto is idempotent before freeze");
            reg.freeze();
            net.minecraft.server.level.TicketType r3 = Mc264ChunkTickets.registerTypeInto(reg);
            check(r1 == r3, "registerTypeInto is idempotent after freeze");
            Identifier ttId = Identifier.fromNamespaceAndPath("marrow", "chunk_ticket");
            check(ttId.equals(reg.getKey(r1)), "registered under marrow:chunk_ticket");
            check(reg.getValue(ttId) == r1, "frozen registry resolves marrow:chunk_ticket");

            // Real TicketStorage: loading-only, non-forced, never serialized (even after deactivateTicketsOnClosing).
            net.minecraft.world.level.TicketStorage storage = new net.minecraft.world.level.TicketStorage();
            net.minecraft.world.level.ChunkPos pos = new net.minecraft.world.level.ChunkPos(12, -34);
            net.minecraft.world.level.ChunkPos forcedPos = new net.minecraft.world.level.ChunkPos(1, 2);
            storage.addTicketWithRadius(tt, pos, 2);
            check(storage.hasTickets(), "TicketStorage has temp ticket");
            check(storage.shouldKeepDimensionActive(), "TicketStorage keeps dim active");
            checkEq(31, storage.getTicketLevelAt(pos.pack(), false), "loading level == 33 - 2 = 31");
            check(storage.getTicketLevelAt(pos.pack(), true) > 33, "simulation level untouched");
            check(storage.getForceLoadedChunks().isEmpty(), "temp ticket not in force-loaded list");

            // Coexists with FORCED and is omitted from TicketStorage.CODEC output.
            check(storage.updateChunkForced(forcedPos, true), "FORCED added");
            var encoded = net.minecraft.world.level.TicketStorage.CODEC
                .encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, storage)
                .getOrThrow();
            var decoded = net.minecraft.world.level.TicketStorage.CODEC
                .parse(net.minecraft.nbt.NbtOps.INSTANCE, encoded)
                .getOrThrow();
            decoded.activateAllDeactivatedTickets();
            check(decoded.getTickets(pos.pack()).isEmpty(), "temp ticket never persisted while active");
            check(decoded.getForceLoadedChunks().contains(forcedPos.pack()), "FORCED still persisted");

            // Removing temp ticket leaves FORCED intact; deactivateTicketsOnClosing also never persists temp ticket.
            storage.removeTicketWithRadius(tt, pos, 2);
            check(storage.getTickets(pos.pack()).isEmpty(), "temp ticket removed cleanly");
            check(storage.getForceLoadedChunks().contains(forcedPos.pack()), "FORCED untouched by remove");
            storage.addTicketWithRadius(tt, pos, 0);
            storage.deactivateTicketsOnClosing();
            var encodedClosed = net.minecraft.world.level.TicketStorage.CODEC
                .encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, storage)
                .getOrThrow();
            var decodedClosed = net.minecraft.world.level.TicketStorage.CODEC
                .parse(net.minecraft.nbt.NbtOps.INSTANCE, encodedClosed)
                .getOrThrow();
            decodedClosed.activateAllDeactivatedTickets();
            check(decodedClosed.getTickets(pos.pack()).isEmpty(), "temp ticket never persisted after deactivate");
            check(decodedClosed.getForceLoadedChunks().contains(forcedPos.pack()), "FORCED persisted after deactivate");
        }
    }

    private static void testChunkBlockEntitiesPure() {
        checkEq(169, com.marrow.hostcore.HostCallCodec.HC_BLOCK_ENTITIES, "HC_BLOCK_ENTITIES == 169");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(com.marrow.hostcore.HostCallCodec.HC_BLOCK_ENTITIES),
            "HC_BLOCK_ENTITIES in HostCallCodec range");
        checkEq(16, com.marrow.hostcore.HostCallCodec.BLOCK_ENTITY_POS_WIRE_BYTES, "BE pos wire bytes");
        checkEq(20, com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_REQ_WIRE_BYTES, "BE req wire bytes");
        checkEq(16_384, com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH, "BE max batch");

        byte[] req = new byte[20];
        byte[] out = new byte[128];
        int op = com.marrow.hostcore.HostCallCodec.HC_BLOCK_ENTITIES;
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 20, out, out.length), "BE null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, null, 64), "BE null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 19, out, out.length), "BE short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[21], 21, out, out.length), "BE long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 20, out, out.length), "BE short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, out, 3), "BE outCap < 4");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, new byte[4], 16), "BE short out backing");

        // Null adapter returns 4 bytes with count = 0 (including unsigned max_out = 0xFFFF_FFFF).
        com.marrow.hostcore.HostCallCodec.putLe32(req, 12, 0xFFFF_FFFF);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 16, 0xFFFF_FFFF);
        com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 99);
        checkEq(4, Mc264PortBeOps.handleHostCall(null, op, req, 20, out, out.length), "BE null adapter len");
        checkEq(0, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "BE null adapter count");
        checkEq(4, Mc264PortBeOps.encodeChunkBlockEntities(null, 0, 0, 0L, 16, out, out.length), "BE null chunk");
        checkEq(0, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "BE null chunk count");

        // Sort order (y, z, x) across negative chunk (-1, -2), negative/zero/positive Y, and wide u32 state IDs.
        int[][] raw = {
            { -10, 319, -20, 70_001 },
            { -1, -64, -32, 11 },
            { -16, -64, -17, 22 },
            { -16, -64, -32, 0x8000_0005 },
            { -5, 0, -25, 44 },
            { -5, -1, -25, 33 },
        };
        long[] keys = new long[raw.length];
        int[] sids = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            keys[i] = com.marrow.hostcore.HostCallCodec.packChunkBlockEntitySortKey(raw[i][0], raw[i][1], raw[i][2], i);
            sids[i] = raw[i][3];
        }
        int[][] expected = {
            { -16, -64, -32, 0x8000_0005 },
            { -1, -64, -32, 11 },
            { -16, -64, -17, 22 },
            { -5, -1, -25, 33 },
            { -5, 0, -25, 44 },
            { -10, 319, -20, 70_001 },
        };
        int w = com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys.clone(), sids, 6, 0L, 16, out, out.length);
        checkEq(4 + 6 * 16, w, "BE full page len");
        checkEq(6, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "BE full page count");
        for (int i = 0; i < expected.length; i++) {
            int p = 4 + i * 16;
            checkEq(expected[i][0], com.marrow.hostcore.HostCallCodec.getLe32(out, p), "BE[" + i + "].x");
            checkEq(expected[i][1], com.marrow.hostcore.HostCallCodec.getLe32(out, p + 4), "BE[" + i + "].y");
            checkEq(expected[i][2], com.marrow.hostcore.HostCallCodec.getLe32(out, p + 8), "BE[" + i + "].z");
            checkEq(expected[i][3], com.marrow.hostcore.HostCallCodec.getLe32(out, p + 12), "BE[" + i + "].state_id");
        }
        // Pagination + outCap clamping (outCap = 39 fits 2 entries, not 3) + unsigned past-end offset.
        checkEq(4 + 2 * 16,
            com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys.clone(), sids, 6, 2L, 10, out, 39),
            "BE outCap-clamped page len");
        checkEq(2, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "BE clamped count");
        checkEq(22, com.marrow.hostcore.HostCallCodec.getLe32(out, 16), "BE page[0] sid");
        checkEq(33, com.marrow.hostcore.HostCallCodec.getLe32(out, 32), "BE page[1] sid");
        checkEq(4,
            com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys.clone(), sids, 6, 6L, 10, out, out.length),
            "BE offset == count");
        checkEq(4,
            com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys.clone(), sids, 6, 0xFFFF_FFFFL, 10, out, out.length),
            "BE offset == u32.MAX");
        checkEq(4,
            com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys.clone(), sids, 6, 0L, 0, out, out.length),
            "BE maxOut == 0");

        // Clamps to BLOCK_ENTITIES_MAX_BATCH even when caller buffer and maxOut are larger.
        int bigN = com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH + 1;
        long[] bigKeys = new long[bigN];
        int[] bigSids = new int[bigN];
        for (int i = 0; i < bigN; i++) {
            int y = i >> 8;
            int z = (i >> 4) & 15;
            int x = i & 15;
            bigKeys[i] = com.marrow.hostcore.HostCallCodec.packChunkBlockEntitySortKey(x, y, z, i);
            bigSids[i] = 100 + i;
        }
        byte[] bigOut = new byte[4 + bigN * 16];
        int bw = com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(
            0, 0, bigKeys, bigSids, bigN, 0L, Integer.MAX_VALUE, bigOut, bigOut.length);
        checkEq(4 + com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH * 16, bw, "BE max batch clamped len");
        checkEq(com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH,
            com.marrow.hostcore.HostCallCodec.getLe32(bigOut, 0), "BE max batch clamped count");
        int bw2 = com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(
            0, 0, bigKeys, bigSids, bigN, com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH,
            16, out, out.length);
        checkEq(20, bw2, "BE tail page len");
        checkEq(1, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "BE tail page count");
        checkEq(100 + com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH,
            com.marrow.hostcore.HostCallCodec.getLe32(out, 16), "BE tail page sid");
    }

    private static void testChunkBlockEntitiesBootstrapped() {
        net.minecraft.core.BlockPos pChest = new net.minecraft.core.BlockPos(-15, 64, -30);
        net.minecraft.core.BlockPos pFurnace = new net.minecraft.core.BlockPos(-2, -10, -18);
        net.minecraft.core.BlockPos pRemoved = new net.minecraft.core.BlockPos(-8, 20, -24);
        net.minecraft.core.BlockPos pPendingOk = new net.minecraft.core.BlockPos(-1, 64, -30);
        net.minecraft.core.BlockPos pPendingStale = new net.minecraft.core.BlockPos(-3, 64, -30);
        net.minecraft.core.BlockPos pOutside = new net.minecraft.core.BlockPos(0, 64, -30);

        BlockState chestSt = Blocks.CHEST.defaultBlockState();
        BlockState furnaceSt = Blocks.FURNACE.defaultBlockState();
        BlockState barrelSt = Blocks.BARREL.defaultBlockState();
        BlockState stoneSt = Blocks.STONE.defaultBlockState();

        net.minecraft.world.level.block.entity.ChestBlockEntity chestBe =
            new net.minecraft.world.level.block.entity.ChestBlockEntity(pChest, chestSt);
        net.minecraft.world.level.block.entity.FurnaceBlockEntity furnaceBe =
            new net.minecraft.world.level.block.entity.FurnaceBlockEntity(pFurnace, furnaceSt);
        net.minecraft.world.level.block.entity.ChestBlockEntity removedBe =
            new net.minecraft.world.level.block.entity.ChestBlockEntity(pRemoved, chestSt);
        removedBe.setRemoved();
        net.minecraft.world.level.block.entity.ChestBlockEntity outsideBe =
            new net.minecraft.world.level.block.entity.ChestBlockEntity(pOutside, chestSt);

        Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes = new HashMap<>();
        bes.put(pChest, chestBe);
        bes.put(pFurnace, furnaceBe);
        bes.put(pRemoved, removedBe);
        bes.put(pOutside, outsideBe);

        java.util.Set<net.minecraft.core.BlockPos> allPos = new java.util.HashSet<>(bes.keySet());
        allPos.add(pPendingOk);
        allPos.add(pPendingStale);

        Map<net.minecraft.core.BlockPos, BlockState> states = new HashMap<>();
        states.put(pChest, chestSt);
        states.put(pFurnace, furnaceSt);
        states.put(pRemoved, chestSt);
        states.put(pPendingOk, barrelSt);
        states.put(pPendingStale, stoneSt);
        states.put(pOutside, chestSt);

        byte[] out = new byte[128];
        int w = Mc264PortBeOps.encodeBlockEntitiesFromMaps(
            -1, -2, allPos, bes, states::get, 0L, 16, out, out.length);
        checkEq(4 + 3 * 16, w, "boot BE len (furnace, chest, pending barrel)");
        checkEq(3, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "boot BE count");
        // Strictly read-only: neither removed nor pending entries were mutated.
        checkEq(4, bes.size(), "boot BE map not mutated");
        checkEq(6, allPos.size(), "boot BE pos set not mutated");

        checkEq(-2, com.marrow.hostcore.HostCallCodec.getLe32(out, 4), "boot BE[0].x (furnace)");
        checkEq(-10, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "boot BE[0].y");
        checkEq(Block.getId(furnaceSt), com.marrow.hostcore.HostCallCodec.getLe32(out, 16), "boot BE[0].sid");
        checkEq(-15, com.marrow.hostcore.HostCallCodec.getLe32(out, 20), "boot BE[1].x (chest)");
        checkEq(Block.getId(chestSt), com.marrow.hostcore.HostCallCodec.getLe32(out, 32), "boot BE[1].sid");
        checkEq(-1, com.marrow.hostcore.HostCallCodec.getLe32(out, 36), "boot BE[2].x (pending barrel)");
        checkEq(Block.getId(barrelSt), com.marrow.hostcore.HostCallCodec.getLe32(out, 48), "boot BE[2].sid");

        // Offset past filtered live count (3) but < allPos.size() (6) returns 0.
        checkEq(4, Mc264PortBeOps.encodeBlockEntitiesFromMaps(
            -1, -2, allPos, bes, states::get, 3L, 16, out, out.length), "boot BE offset past live count");
        checkEq(0, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "boot BE offset past live count == 0");
    }

    private static net.minecraft.world.Container stubContainer(String label) {
        return (net.minecraft.world.Container) java.lang.reflect.Proxy.newProxyInstance(
            Mc264WorldOpsTest.class.getClassLoader(),
            new Class<?>[] { net.minecraft.world.Container.class },
            (proxy, method, args) -> switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> label;
                default -> throw new AssertionError("Unexpected Container call during in-use check: " + method.getName());
            }
        );
    }

    private static void testContainerInUsePure() {
        int prior = com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_HAS_LOOT_TABLE
            | com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_LOCKED
            | com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_CAN_OPEN
            | com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_IS_DOUBLE
            | com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_IS_SIDED;
        checkEq(0x1F, prior, "prior CONTAINER_FLAG_* mask == 0x1F");
        checkEq(1 << 5, com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_IN_USE, "CONTAINER_FLAG_IN_USE == 1 << 5");
        checkEq(0, prior & com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_IN_USE, "CONTAINER_FLAG_IN_USE disjoint");

        // HC_CONTAINER_INFO fails closed on bad arg, small out buffer, and null adapter (no server thread).
        int op = com.marrow.hostcore.HostCallCodec.HC_CONTAINER_INFO;
        byte[] req = new byte[20];
        byte[] out = new byte[32];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 19, out, out.length), "CI short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, out, 15), "CI outCap < 16");
        out[0] = 1;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 20, out, out.length), "CI null adapter len");
        checkEq(0, out[0], "CI null adapter absent");

        // Pure identity and CompoundContainer matching without invoking getItem/getContainerSize.
        net.minecraft.world.Container a = stubContainer("A");
        net.minecraft.world.Container b = stubContainer("B");
        net.minecraft.world.Container c = stubContainer("C");
        net.minecraft.world.CompoundContainer openAb = new net.minecraft.world.CompoundContainer(a, b);
        net.minecraft.world.CompoundContainer queryAb = new net.minecraft.world.CompoundContainer(a, b);
        net.minecraft.world.CompoundContainer openBc = new net.minecraft.world.CompoundContainer(b, c);

        check(!Mc264PortBeOps.containerMatches(null, a, a, null), "null slotContainer");
        check(!Mc264PortBeOps.containerMatches(a, null, null, null), "all-null targets");
        check(Mc264PortBeOps.containerMatches(a, a, a, null), "single exact match");
        check(!Mc264PortBeOps.containerMatches(c, a, a, null), "single mismatch");
        // Distinct CompoundContainer instances for the same double chest (ChestBlock.getContainer allocates fresh).
        check(Mc264PortBeOps.containerMatches(openAb, queryAb, a, b), "double open matches query on half A");
        check(Mc264PortBeOps.containerMatches(openAb, queryAb, b, a), "double open matches query on half B");
        check(Mc264PortBeOps.containerMatches(openAb, a, a, null), "double open matches unloaded-partner half A");
        check(Mc264PortBeOps.containerMatches(openAb, b, b, null), "double open matches unloaded-partner half B");
        check(!Mc264PortBeOps.containerMatches(openAb, c, c, null), "double open ignores unrelated chest C");
        // Single-half menu still open after pairing into a double chest.
        check(Mc264PortBeOps.containerMatches(a, queryAb, a, b), "single A open matches double query on A");
        check(Mc264PortBeOps.containerMatches(a, queryAb, b, a), "single A open matches double query on B");
        check(Mc264PortBeOps.containerMatches(b, queryAb, null, null), "target CompoundContainer contains slot B");
        check(!Mc264PortBeOps.containerMatches(c, queryAb, null, null), "target CompoundContainer excludes C");
        // Overlapping CompoundContainer sharing partner half B.
        check(Mc264PortBeOps.containerMatches(openBc, queryAb, a, b), "overlapping CompoundContainer matches partner B");

        // Null/empty level, player list, and menu guards.
        check(!Mc264PortBeOps.isContainerInUse((net.minecraft.server.level.ServerLevel) null, a, a, null), "null ServerLevel");
        check(!Mc264PortBeOps.isContainerInUse((List<net.minecraft.server.level.ServerPlayer>) null, a, a, null), "null players");
        check(!Mc264PortBeOps.isContainerInUse(List.of(), a, a, null), "empty players");
        check(!Mc264PortBeOps.menuUsesContainer(null, a, a, null), "null menu");
    }

    private static final class ContainerInUseBootstrapChecks {
        private ContainerInUseBootstrapChecks() {}

        private static Object getUnsafe() throws Exception {
            java.lang.reflect.Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            return uf.get(null);
        }

        private static <T> T alloc(Object unsafe, Class<T> cls) throws Exception {
            java.lang.reflect.Method m = unsafe.getClass().getMethod("allocateInstance", Class.class);
            return cls.cast(m.invoke(unsafe, cls));
        }

        private static void setField(Object target, Class<?> owner, String name, Object val) throws Exception {
            java.lang.reflect.Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, val);
        }

        @SuppressWarnings("unchecked")
        private static net.minecraft.network.syncher.EntityDataAccessor<Float> healthAccessor() throws Exception {
            java.lang.reflect.Field f = net.minecraft.world.entity.LivingEntity.class.getDeclaredField("DATA_HEALTH_ID");
            f.setAccessible(true);
            return (net.minecraft.network.syncher.EntityDataAccessor<Float>) f.get(null);
        }

        private static net.minecraft.server.level.ServerPlayer newTestPlayer(
            Object unsafe,
            net.minecraft.server.level.ServerLevel level,
            int id,
            net.minecraft.network.syncher.EntityDataAccessor<Float> healthKey
        ) throws Exception {
            net.minecraft.server.level.ServerPlayer sp = alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
            setField(sp, net.minecraft.world.entity.Entity.class, "id", id);
            setField(sp, net.minecraft.world.entity.Entity.class, "type", net.minecraft.world.entity.EntityTypes.PLAYER);
            setField(sp, net.minecraft.world.entity.Entity.class, "level", level);
            setField(sp, net.minecraft.world.entity.Entity.class, "blockPosition", new net.minecraft.core.BlockPos(0, 64, 0));
            net.minecraft.network.syncher.SynchedEntityData.Builder sb =
                new net.minecraft.network.syncher.SynchedEntityData.Builder(sp);
            sb.define(healthKey, 20.0f);
            java.lang.reflect.Field itemsField =
                net.minecraft.network.syncher.SynchedEntityData.Builder.class.getDeclaredField("itemsById");
            itemsField.setAccessible(true);
            Object itemsById = itemsField.get(sb);
            java.lang.reflect.Constructor<net.minecraft.network.syncher.SynchedEntityData> ctor =
                net.minecraft.network.syncher.SynchedEntityData.class.getDeclaredConstructor(
                    net.minecraft.network.syncher.SyncedDataHolder.class, itemsById.getClass());
            ctor.setAccessible(true);
            net.minecraft.network.syncher.SynchedEntityData data = ctor.newInstance(sp, itemsById);
            setField(sp, net.minecraft.world.entity.Entity.class, "entityData", data);
            net.minecraft.world.entity.EntityEquipment eq = new net.minecraft.world.entity.player.PlayerEquipment(sp);
            net.minecraft.world.entity.player.Inventory inv = new net.minecraft.world.entity.player.Inventory(sp, eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "equipment", eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "useItem", net.minecraft.world.item.ItemStack.EMPTY);
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventory", inv);
            setField(sp, net.minecraft.world.entity.player.Player.class, "abilities", new net.minecraft.world.entity.player.Abilities());
            net.minecraft.world.inventory.InventoryMenu invMenu =
                new net.minecraft.world.inventory.InventoryMenu(inv, false, sp);
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventoryMenu", invMenu);
            sp.containerMenu = invMenu;
            net.minecraft.server.level.ServerPlayerGameMode gm = new net.minecraft.server.level.ServerPlayerGameMode(sp);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm);
            return sp;
        }

        private static net.minecraft.world.inventory.AbstractContainerMenu slotMenu(
            net.minecraft.world.entity.player.Inventory inv,
            net.minecraft.world.Container container,
            net.minecraft.world.inventory.Slot.Section section
        ) {
            return new net.minecraft.world.inventory.AbstractContainerMenu(null, 99) {
                {
                    addSlot(new net.minecraft.world.inventory.Slot(container, 0, 0, 0, section));
                    addSlot(new net.minecraft.world.inventory.Slot(
                        inv, 0, 0, 18, net.minecraft.world.inventory.Slot.Section.INVENTORY));
                }

                @Override
                public net.minecraft.world.item.ItemStack quickMoveStack(
                    net.minecraft.world.entity.player.Player player, int index) {
                    return net.minecraft.world.item.ItemStack.EMPTY;
                }

                @Override
                public boolean stillValid(net.minecraft.world.entity.player.Player player) {
                    return true;
                }
            };
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] ContainerInUseBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            Object unsafe = getUnsafe();
            net.minecraft.network.syncher.EntityDataAccessor<Float> healthKey = healthAccessor();

            net.minecraft.server.level.ServerLevel overworld = alloc(unsafe, net.minecraft.server.level.ServerLevel.class);
            List<net.minecraft.server.level.ServerPlayer> owPlayers = new ArrayList<>();
            setField(overworld, net.minecraft.server.level.ServerLevel.class, "players", owPlayers);

            net.minecraft.server.level.ServerLevel nether = alloc(unsafe, net.minecraft.server.level.ServerLevel.class);
            List<net.minecraft.server.level.ServerPlayer> netherPlayers = new ArrayList<>();
            setField(nether, net.minecraft.server.level.ServerLevel.class, "players", netherPlayers);

            net.minecraft.server.level.ServerPlayer p1 = newTestPlayer(unsafe, overworld, 101, healthKey);
            net.minecraft.server.level.ServerPlayer p2 = newTestPlayer(unsafe, overworld, 102, healthKey);
            owPlayers.add(null);
            owPlayers.add(p1);
            owPlayers.add(p2);

            net.minecraft.core.BlockPos posA = new net.minecraft.core.BlockPos(0, 64, 0);
            net.minecraft.core.BlockPos posB = new net.minecraft.core.BlockPos(1, 64, 0);
            net.minecraft.core.BlockPos posC = new net.minecraft.core.BlockPos(2, 64, 0);
            net.minecraft.world.level.block.entity.ChestBlockEntity chestA =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(posA, Blocks.CHEST.defaultBlockState());
            net.minecraft.world.level.block.entity.ChestBlockEntity chestB =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(posB, Blocks.CHEST.defaultBlockState());
            net.minecraft.world.level.block.entity.ChestBlockEntity chestC =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(posC, Blocks.CHEST.defaultBlockState());
            net.minecraft.world.level.block.entity.BarrelBlockEntity barrel =
                new net.minecraft.world.level.block.entity.BarrelBlockEntity(posC, Blocks.BARREL.defaultBlockState());
            net.minecraft.world.level.block.entity.HopperBlockEntity hopper =
                new net.minecraft.world.level.block.entity.HopperBlockEntity(posC, Blocks.HOPPER.defaultBlockState());
            net.minecraft.world.level.block.entity.DispenserBlockEntity dispenser =
                new net.minecraft.world.level.block.entity.DispenserBlockEntity(posC, Blocks.DISPENSER.defaultBlockState());
            net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity shulker =
                new net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity(null, posC, Blocks.SHULKER_BOX.defaultBlockState());
            net.minecraft.world.level.block.entity.FurnaceBlockEntity furnace =
                new net.minecraft.world.level.block.entity.FurnaceBlockEntity(posC, Blocks.FURNACE.defaultBlockState());
            net.minecraft.world.level.block.entity.BrewingStandBlockEntity brewing =
                new net.minecraft.world.level.block.entity.BrewingStandBlockEntity(posC, Blocks.BREWING_STAND.defaultBlockState());
            net.minecraft.world.level.block.entity.CrafterBlockEntity crafter =
                new net.minecraft.world.level.block.entity.CrafterBlockEntity(posC, Blocks.CRAFTER.defaultBlockState());

            // Construct real vanilla menus while gameMode is SPECTATOR so startOpen skips level sound/tick calls
            // on these detached BlockEntities, then switch back to SURVIVAL before checking isContainerInUse.
            setField(p1.gameMode, net.minecraft.server.level.ServerPlayerGameMode.class,
                "gameModeForPlayer", net.minecraft.world.level.GameType.SPECTATOR);
            net.minecraft.world.inventory.AbstractContainerMenu singleChestMenu =
                net.minecraft.world.inventory.ChestMenu.threeRows(1, p1.getInventory(), chestA);
            net.minecraft.world.inventory.AbstractContainerMenu doubleChestMenu =
                net.minecraft.world.inventory.ChestMenu.sixRows(
                    2, p1.getInventory(), new net.minecraft.world.CompoundContainer(chestA, chestB));
            net.minecraft.world.inventory.AbstractContainerMenu barrelMenu =
                net.minecraft.world.inventory.ChestMenu.threeRows(3, p1.getInventory(), barrel);
            net.minecraft.world.inventory.AbstractContainerMenu hopperMenu =
                new net.minecraft.world.inventory.HopperMenu(4, p1.getInventory(), hopper);
            net.minecraft.world.inventory.AbstractContainerMenu dispenserMenu =
                new net.minecraft.world.inventory.DispenserMenu(5, p1.getInventory(), dispenser);
            net.minecraft.world.inventory.AbstractContainerMenu shulkerMenu =
                new net.minecraft.world.inventory.ShulkerBoxMenu(6, p1.getInventory(), shulker);
            net.minecraft.world.inventory.AbstractContainerMenu furnaceMenu =
                slotMenu(p1.getInventory(), furnace, net.minecraft.world.inventory.Slot.Section.INPUT);
            net.minecraft.world.inventory.AbstractContainerMenu brewingMenu =
                slotMenu(p1.getInventory(), brewing, net.minecraft.world.inventory.Slot.Section.CONTAINER);
            net.minecraft.world.inventory.AbstractContainerMenu crafterMenu =
                slotMenu(p1.getInventory(), crafter, net.minecraft.world.inventory.Slot.Section.INPUT);
            setField(p1.gameMode, net.minecraft.server.level.ServerPlayerGameMode.class,
                "gameModeForPlayer", net.minecraft.world.level.GameType.SURVIVAL);

            // Only inventoryMenu or null containerMenu open -> not in use.
            check(!Mc264PortBeOps.isContainerInUse(overworld, chestA, chestA, null), "inventoryMenu not in use");
            p1.containerMenu = null;
            check(!Mc264PortBeOps.isContainerInUse(overworld, chestA, chestA, null), "null containerMenu not in use");

            // Single chest open -> matches chestA, not chestC, and not another dimension.
            p1.containerMenu = singleChestMenu;
            check(Mc264PortBeOps.isContainerInUse(overworld, chestA, chestA, null), "single chest in use");
            check(!Mc264PortBeOps.isContainerInUse(overworld, chestC, chestC, null), "other chest not in use");
            check(!Mc264PortBeOps.isContainerInUse(nether, chestA, chestA, null), "other dim not in use");

            // Single-half menu open while querying newly paired double chest (either half).
            net.minecraft.world.CompoundContainer freshAb = new net.minecraft.world.CompoundContainer(chestA, chestB);
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "single A marks double A");
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestB, chestA), "single A marks double B");

            // Double chest menu open -> marks both halves with a freshly allocated CompoundContainer.
            p1.containerMenu = doubleChestMenu;
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "double marks half A");
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestB, chestA), "double marks half B");
            check(Mc264PortBeOps.isContainerInUse(overworld, chestB, chestB, null), "double marks single fallback B");
            check(!Mc264PortBeOps.isContainerInUse(overworld, chestC, chestC, null), "double ignores chest C");

            // Disconnected, removed, and dead players are skipped; a second live player still marks it in use.
            setField(p1, net.minecraft.server.level.ServerPlayer.class, "disconnected", true);
            check(!Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "disconnected skipped");
            p2.containerMenu = doubleChestMenu;
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "second live player matches");
            p2.containerMenu = p2.inventoryMenu;
            setField(p1, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);

            setField(p1, net.minecraft.world.entity.Entity.class, "removalReason",
                net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            check(!Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "removed skipped");
            setField(p1, net.minecraft.world.entity.Entity.class, "removalReason", null);

            p1.getEntityData().set(healthKey, 0.0f);
            check(!p1.isAlive(), "test player is dead at 0 HP");
            check(!Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "dead skipped");
            p1.getEntityData().set(healthKey, 20.0f);
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "alive again matches");

            // Other vanilla container types (including WorldlyContainer and containers without opener counts).
            net.minecraft.world.Container[] containers = { barrel, hopper, dispenser, shulker, furnace, brewing, crafter };
            net.minecraft.world.inventory.AbstractContainerMenu[] menus = {
                barrelMenu, hopperMenu, dispenserMenu, shulkerMenu, furnaceMenu, brewingMenu, crafterMenu
            };
            String[] names = { "barrel", "hopper", "dispenser", "shulker", "furnace", "brewing", "crafter" };
            for (int i = 0; i < containers.length; i++) {
                p1.containerMenu = menus[i];
                check(Mc264PortBeOps.isContainerInUse(overworld, containers[i], containers[i], null),
                    names[i] + " in use");
                check(!Mc264PortBeOps.isContainerInUse(overworld, chestA, chestA, null),
                    names[i] + " does not mark chestA");
            }
            p1.containerMenu = p1.inventoryMenu;
            check(!Mc264PortBeOps.isContainerInUse(overworld, crafter, crafter, null), "closed crafter not in use");
        }
    }

    private static String decodeContainerNameReply(byte[] out, int written, String label) {
        check(written >= 1, label + ": written >= 1");
        if (out[0] == 0) {
            checkEq(1, written, label + ": absent reply len == 1");
            return null;
        }
        checkEq(1, out[0] & 0xFF, label + ": present tag == 1");
        check(written >= 5, label + ": present written >= 5");
        int len = com.marrow.hostcore.HostCallCodec.getLe32(out, 1);
        checkEq(5 + len, written, label + ": exact 5 + len framing");
        check(len >= 0 && len <= com.marrow.hostcore.HostCallCodec.CONTAINER_NAME_MAX_BYTES,
            label + ": len within cap");
        return new String(out, 5, len, StandardCharsets.UTF_8);
    }

    private static void testContainerNamePure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_CONTAINER_NAME;
        final int cap = com.marrow.hostcore.HostCallCodec.CONTAINER_NAME_MAX_BYTES;
        checkEq(175, op, "HC_CONTAINER_NAME == 175");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "HC_CONTAINER_NAME in HostCallCodec range");
        checkEq(16, com.marrow.hostcore.HostCallCodec.CONTAINER_NAME_REQ_WIRE_BYTES, "CN req wire bytes == 16");
        checkEq(512, cap, "CN max bytes == 512");

        byte[] req = new byte[16];
        byte[] out = new byte[5 + cap];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 16, out, out.length), "CN null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, null, out.length), "CN null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 15, out, out.length), "CN short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[17], 17, out, out.length), "CN long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 16, out, out.length), "CN short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 0), "CN outCap == 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, new byte[4], 16), "CN short out backing");
        out[0] = 9;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 16, out, out.length), "CN null adapter len");
        checkEq(0, out[0], "CN null adapter absent");

        check(Mc264PortBeOps.singleContainerCustomName(null) == null, "CN single null");
        check(Mc264PortBeOps.resolveContainerCustomName(null, null) == null,
            "CN resolve null level");
        check(Mc264PortBeOps.CHEST_CUSTOM_NAME_COMBINER.acceptNone() == null, "CN combiner acceptNone");
        check(Mc264PortBeOps.CHEST_CUSTOM_NAME_COMBINER.acceptSingle(null) == null, "CN combiner acceptSingle null");
        check(Mc264PortBeOps.CHEST_CUSTOM_NAME_COMBINER.acceptDouble(null, null) == null,
            "CN combiner acceptDouble nulls");

        // encodeContainerName: null, empty, plain, styled, exact fit, too small, and UTF-8 boundary caps.
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeContainerName(null, null, 1), "CN encode null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeContainerName(null, out, 0), "CN encode outCap 0");
        check(decodeContainerNameReply(out, Mc264PortBeOps.encodeContainerName(null, out, 1), "CN absent") == null,
            "CN encode null -> absent");

        net.minecraft.network.chat.Component empty = net.minecraft.network.chat.Component.empty();
        check("".equals(decodeContainerNameReply(out, Mc264PortBeOps.encodeContainerName(empty, out, 5), "CN empty")),
            "CN encode empty -> Some(\"\")");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeContainerName(empty, out, 4), "CN encode empty outCap 4");

        net.minecraft.network.chat.Component ores = net.minecraft.network.chat.Component.literal("Ores");
        out[0] = 0x55;
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeContainerName(ores, out, 8), "CN encode Ores outCap 8");
        checkEq(0x55, out[0] & 0xFF, "CN encode too-small leaves out untouched");
        check("Ores".equals(decodeContainerNameReply(out, Mc264PortBeOps.encodeContainerName(ores, out, 9), "CN Ores")),
            "CN encode Ores exact fit");

        net.minecraft.network.chat.Component styled = net.minecraft.network.chat.Component.literal("Rare ")
            .withStyle(net.minecraft.ChatFormatting.GOLD, net.minecraft.ChatFormatting.BOLD)
            .append(net.minecraft.network.chat.Component.literal("Ores")
                .withStyle(net.minecraft.ChatFormatting.AQUA));
        check("Rare Ores".equals(decodeContainerNameReply(
            out, Mc264PortBeOps.encodeContainerName(styled, out, out.length), "CN styled")),
            "CN encode styled flattens to plain text");

        String ascii600 = "a".repeat(600);
        check("a".repeat(512).equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(ascii600), out, out.length),
            "CN ascii600")), "CN ascii truncated to 512");
        String twoSplit = "a".repeat(511) + "\u00E9";
        check("a".repeat(511).equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(twoSplit), out, out.length),
            "CN 2b split")), "CN 2-byte split drops char");
        String twoFit = "a".repeat(510) + "\u00E9";
        check(twoFit.equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(twoFit), out, out.length),
            "CN 2b fit")), "CN 2-byte exact fit");
        String threeSplit = "a".repeat(510) + "\u4E2D";
        check("a".repeat(510).equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(threeSplit), out, out.length),
            "CN 3b split")), "CN 3-byte split drops char");
        String threeFit = "a".repeat(509) + "\u4E2D";
        check(threeFit.equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(threeFit), out, out.length),
            "CN 3b fit")), "CN 3-byte exact fit");
        String emoji = "\uD83D\uDE00";
        for (int prefix : new int[] { 509, 510, 511 }) {
            String s = "a".repeat(prefix) + emoji;
            check("a".repeat(prefix).equals(decodeContainerNameReply(out,
                Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(s), out, out.length),
                "CN 4b split " + prefix)), "CN 4-byte split drops emoji at " + prefix);
        }
        String fourFit = "a".repeat(508) + emoji;
        check(fourFit.equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(fourFit), out, out.length),
            "CN 4b fit")), "CN 4-byte exact fit");
    }

    private static final class ContainerNameBootstrapChecks {
        private ContainerNameBootstrapChecks() {}

        private static void setCustomName(
            net.minecraft.world.level.block.entity.BlockEntity be,
            net.minecraft.network.chat.Component name
        ) {
            net.minecraft.core.component.DataComponentPatch.Builder b =
                net.minecraft.core.component.DataComponentPatch.builder();
            if (name != null) {
                b.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, name);
            }
            be.applyComponents(net.minecraft.core.component.DataComponentMap.EMPTY, b.build());
        }

        private static net.minecraft.world.level.LevelAccessor mapLevel(
            java.util.Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState> states,
            java.util.Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes
        ) {
            return (net.minecraft.world.level.LevelAccessor) java.lang.reflect.Proxy.newProxyInstance(
                Mc264WorldOpsTest.class.getClassLoader(),
                new Class<?>[] { net.minecraft.world.level.LevelAccessor.class },
                (proxy, method, args) -> {
                    String m = method.getName();
                    if ("getBlockState".equals(m) && args != null && args.length == 1) {
                        return states.getOrDefault(args[0], Blocks.AIR.defaultBlockState());
                    }
                    if ("getBlockEntity".equals(m) && args != null && args.length == 1) {
                        return bes.get(args[0]);
                    }
                    throw new UnsupportedOperationException("unexpected LevelAccessor call: " + m);
                }
            );
        }

        @SuppressWarnings("unchecked")
        private static net.minecraft.world.level.block.DoubleBlockCombiner.Combiner<
            net.minecraft.world.level.block.entity.ChestBlockEntity,
            java.util.Optional<net.minecraft.world.MenuProvider>
        > vanillaMenuCombiner() throws Exception {
            java.lang.reflect.Field f = net.minecraft.world.level.block.ChestBlock.class
                .getDeclaredField("MENU_PROVIDER_COMBINER");
            f.setAccessible(true);
            return (net.minecraft.world.level.block.DoubleBlockCombiner.Combiner<
                net.minecraft.world.level.block.entity.ChestBlockEntity,
                java.util.Optional<net.minecraft.world.MenuProvider>
            >) f.get(null);
        }

        private static net.minecraft.network.chat.Component combineChestName(
            net.minecraft.world.level.block.ChestBlock chestBlock,
            net.minecraft.world.level.block.state.BlockState state,
            net.minecraft.world.level.LevelAccessor level,
            net.minecraft.core.BlockPos pos
        ) {
            return net.minecraft.world.level.block.DoubleBlockCombiner.combineWithNeigbour(
                chestBlock.blockEntityType(),
                net.minecraft.world.level.block.ChestBlock::getBlockType,
                net.minecraft.world.level.block.ChestBlock::getConnectedDirection,
                net.minecraft.world.level.block.ChestBlock.FACING,
                state,
                level,
                pos,
                (lvl, p) -> false
            ).apply(Mc264PortBeOps.CHEST_CUSTOM_NAME_COMBINER);
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] ContainerNameBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(0, 64, 0);
            net.minecraft.world.level.block.Block copperBlock = Blocks.COPPER_CHEST.asList().get(0);
            check(copperBlock instanceof net.minecraft.world.level.block.ChestBlock, "copper chest is ChestBlock");
            net.minecraft.world.level.block.entity.BlockEntity copperBe =
                ((net.minecraft.world.level.block.ChestBlock) copperBlock)
                    .newBlockEntity(pos, copperBlock.defaultBlockState());

            // All vanilla BaseContainerBlockEntity types: unnamed -> null, named -> plain custom name.
            net.minecraft.world.level.block.entity.BlockEntity[] namedContainers = {
                new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, Blocks.CHEST.defaultBlockState()),
                new net.minecraft.world.level.block.entity.TrappedChestBlockEntity(pos, Blocks.TRAPPED_CHEST.defaultBlockState()),
                copperBe,
                new net.minecraft.world.level.block.entity.BarrelBlockEntity(pos, Blocks.BARREL.defaultBlockState()),
                new net.minecraft.world.level.block.entity.HopperBlockEntity(pos, Blocks.HOPPER.defaultBlockState()),
                new net.minecraft.world.level.block.entity.FurnaceBlockEntity(pos, Blocks.FURNACE.defaultBlockState()),
                new net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity(pos, Blocks.BLAST_FURNACE.defaultBlockState()),
                new net.minecraft.world.level.block.entity.SmokerBlockEntity(pos, Blocks.SMOKER.defaultBlockState()),
                new net.minecraft.world.level.block.entity.DispenserBlockEntity(pos, Blocks.DISPENSER.defaultBlockState()),
                new net.minecraft.world.level.block.entity.DropperBlockEntity(pos, Blocks.DROPPER.defaultBlockState()),
                new net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity(null, pos, Blocks.SHULKER_BOX.defaultBlockState()),
                new net.minecraft.world.level.block.entity.BrewingStandBlockEntity(pos, Blocks.BREWING_STAND.defaultBlockState()),
                new net.minecraft.world.level.block.entity.CrafterBlockEntity(pos, Blocks.CRAFTER.defaultBlockState()),
            };
            String[] labels = {
                "chest", "trapped_chest", "copper_chest", "barrel", "hopper", "furnace",
                "blast_furnace", "smoker", "dispenser", "dropper", "shulker_box", "brewing_stand", "crafter"
            };
            for (int i = 0; i < namedContainers.length; i++) {
                net.minecraft.world.level.block.entity.BlockEntity be = namedContainers[i];
                check(Mc264PortBeOps.singleContainerCustomName(be) == null, labels[i] + " unnamed -> null");
                String want = "Box:" + labels[i];
                setCustomName(be, net.minecraft.network.chat.Component.literal(want));
                net.minecraft.network.chat.Component got = Mc264PortBeOps.singleContainerCustomName(be);
                check(got != null && want.equals(got.getString()), labels[i] + " named -> " + want);
            }
            namedContainers[0].setRemoved();
            check(Mc264PortBeOps.singleContainerCustomName(namedContainers[0]) == null, "removed chest -> null");

            // Non-container Nameable block entities must return null even when named.
            net.minecraft.world.level.block.entity.BlockEntity[] nonContainers = {
                new net.minecraft.world.level.block.entity.BeaconBlockEntity(pos, Blocks.BEACON.defaultBlockState()),
                new net.minecraft.world.level.block.entity.EnchantingTableBlockEntity(pos, Blocks.ENCHANTING_TABLE.defaultBlockState()),
                new net.minecraft.world.level.block.entity.BannerBlockEntity(pos, Blocks.BANNER.asList().get(0).defaultBlockState()),
            };
            for (net.minecraft.world.level.block.entity.BlockEntity be : nonContainers) {
                setCustomName(be, net.minecraft.network.chat.Component.literal("NotAContainer"));
                check(Mc264PortBeOps.singleContainerCustomName(be) == null,
                    be.getClass().getSimpleName() + " excluded");
            }

            // Non-Nameable Container block entities must return null.
            net.minecraft.world.level.block.entity.BlockEntity[] unnamedContainers = {
                new net.minecraft.world.level.block.entity.ChiseledBookShelfBlockEntity(pos, Blocks.CHISELED_BOOKSHELF.defaultBlockState()),
                new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pos, Blocks.DECORATED_POT.defaultBlockState()),
                new net.minecraft.world.level.block.entity.JukeboxBlockEntity(pos, Blocks.JUKEBOX.defaultBlockState()),
            };
            for (net.minecraft.world.level.block.entity.BlockEntity be : unnamedContainers) {
                check(Mc264PortBeOps.singleContainerCustomName(be) == null,
                    be.getClass().getSimpleName() + " -> null");
            }

            // Never reads items, unpacks loot tables, or serializes NBT.
            final boolean[] armed = { false };
            net.minecraft.world.level.block.entity.ChestBlockEntity guarded =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, Blocks.CHEST.defaultBlockState()) {
                    @Override
                    public net.minecraft.world.item.ItemStack getItem(int slot) {
                        if (armed[0]) throw new AssertionError("getItem must not be called");
                        return super.getItem(slot);
                    }

                    @Override
                    protected net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> getItems() {
                        if (armed[0]) throw new AssertionError("getItems must not be called");
                        return super.getItems();
                    }

                    @Override
                    public boolean isEmpty() {
                        if (armed[0]) throw new AssertionError("isEmpty must not be called");
                        return super.isEmpty();
                    }

                    @Override
                    public void unpackLootTable(net.minecraft.world.entity.player.Player player) {
                        if (armed[0]) throw new AssertionError("unpackLootTable must not be called");
                        super.unpackLootTable(player);
                    }

                    @Override
                    protected void saveAdditional(net.minecraft.world.level.storage.ValueOutput output) {
                        if (armed[0]) throw new AssertionError("saveAdditional must not be called");
                        super.saveAdditional(output);
                    }
                };
            setCustomName(guarded, net.minecraft.network.chat.Component.literal("Vault"));
            armed[0] = true;
            byte[] out = new byte[64];
            check("Vault".equals(decodeContainerNameReply(out,
                Mc264PortBeOps.encodeContainerName(Mc264PortBeOps.singleContainerCustomName(guarded), out, out.length),
                "CN guarded")), "CN guarded reads name without touching items");

            // Double-chest parity with vanilla ChestBlock.MENU_PROVIDER_COMBINER across chest, trapped, and copper.
            var vanilla = vanillaMenuCombiner();
            net.minecraft.world.level.block.ChestBlock[] chestBlocks = {
                (net.minecraft.world.level.block.ChestBlock) Blocks.CHEST,
                (net.minecraft.world.level.block.ChestBlock) Blocks.TRAPPED_CHEST,
                (net.minecraft.world.level.block.ChestBlock) copperBlock,
            };
            for (net.minecraft.world.level.block.ChestBlock cb : chestBlocks) {
                net.minecraft.world.level.block.state.BlockState rightState = cb.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.RIGHT);
                net.minecraft.core.BlockPos rightPos = new net.minecraft.core.BlockPos(10, 64, 10);
                net.minecraft.core.BlockPos leftPos =
                    rightPos.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(rightState));
                net.minecraft.world.level.block.state.BlockState leftState = cb.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.LEFT);
                check(net.minecraft.world.level.block.ChestBlock.getBlockType(rightState)
                    == net.minecraft.world.level.block.DoubleBlockCombiner.BlockType.FIRST, "RIGHT is FIRST");
                check(net.minecraft.world.level.block.ChestBlock.getBlockType(leftState)
                    == net.minecraft.world.level.block.DoubleBlockCombiner.BlockType.SECOND, "LEFT is SECOND");

                net.minecraft.world.level.block.entity.ChestBlockEntity rightBe =
                    (net.minecraft.world.level.block.entity.ChestBlockEntity) cb.newBlockEntity(rightPos, rightState);
                net.minecraft.world.level.block.entity.ChestBlockEntity leftBe =
                    (net.minecraft.world.level.block.entity.ChestBlockEntity) cb.newBlockEntity(leftPos, leftState);
                java.util.Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState> states =
                    new java.util.HashMap<>();
                java.util.Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes =
                    new java.util.HashMap<>();
                states.put(rightPos, rightState);
                states.put(leftPos, leftState);
                bes.put(rightPos, rightBe);
                bes.put(leftPos, leftBe);
                net.minecraft.world.level.LevelAccessor lvl = mapLevel(states, bes);

                String[][] cases = {
                    { null, null, null },
                    { "Ores", null, "Ores" },
                    { null, "Food", "Food" },
                    { "Ores", "Food", "Ores" },
                };
                for (String[] tc : cases) {
                    setCustomName(rightBe, tc[0] != null ? net.minecraft.network.chat.Component.literal(tc[0]) : null);
                    setCustomName(leftBe, tc[1] != null ? net.minecraft.network.chat.Component.literal(tc[1]) : null);
                    net.minecraft.network.chat.Component fromRight = combineChestName(cb, rightState, lvl, rightPos);
                    net.minecraft.network.chat.Component fromLeft = combineChestName(cb, leftState, lvl, leftPos);
                    if (tc[2] == null) {
                        check(fromRight == null && fromLeft == null,
                            cb.getClass().getSimpleName() + " unnamed double -> null (not Large Chest)");
                    } else {
                        String vTitle = vanilla.acceptDouble(rightBe, leftBe).orElseThrow().getDisplayName().getString();
                        check(tc[2].equals(vTitle), "vanilla title matches " + tc[2]);
                        check(fromRight != null && vTitle.equals(fromRight.getString()),
                            cb.getClass().getSimpleName() + " fromRight == " + vTitle);
                        check(fromLeft != null && vTitle.equals(fromLeft.getString()),
                            cb.getClass().getSimpleName() + " fromLeft == " + vTitle);
                    }
                }
            }

            // Mismatched chest + trapped chest do not combine.
            net.minecraft.world.level.block.ChestBlock plainCb =
                (net.minecraft.world.level.block.ChestBlock) Blocks.CHEST;
            net.minecraft.world.level.block.ChestBlock trapCb =
                (net.minecraft.world.level.block.ChestBlock) Blocks.TRAPPED_CHEST;
            net.minecraft.world.level.block.state.BlockState pState = plainCb.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                    net.minecraft.world.level.block.state.properties.ChestType.LEFT);
            net.minecraft.core.BlockPos pPos = new net.minecraft.core.BlockPos(20, 64, 10);
            net.minecraft.core.BlockPos tPos =
                pPos.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(pState));
            net.minecraft.world.level.block.state.BlockState tState = trapCb.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                    net.minecraft.world.level.block.state.properties.ChestType.RIGHT);
            net.minecraft.world.level.block.entity.ChestBlockEntity pBe =
                (net.minecraft.world.level.block.entity.ChestBlockEntity) plainCb.newBlockEntity(pPos, pState);
            net.minecraft.world.level.block.entity.ChestBlockEntity tBe =
                (net.minecraft.world.level.block.entity.ChestBlockEntity) trapCb.newBlockEntity(tPos, tState);
            setCustomName(tBe, net.minecraft.network.chat.Component.literal("Trap"));
            net.minecraft.world.level.LevelAccessor mixLvl = mapLevel(
                java.util.Map.of(pPos, pState, tPos, tState),
                java.util.Map.of(pPos, pBe, tPos, tBe)
            );
            check(combineChestName(plainCb, pState, mixLvl, pPos) == null,
                "plain chest does not inherit adjacent trapped chest name");

            // Stopping, stopped, null-server, and off-thread Mc264Adapter calls fail closed to absent.
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            Mc264Adapter ad = ContainerInUseBootstrapChecks.alloc(unsafe, Mc264Adapter.class);
            byte[] req = new byte[16];
            int op = com.marrow.hostcore.HostCallCodec.HC_CONTAINER_NAME;
            out[0] = 1;
            checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, req, 16, out, out.length), "CN null server len");
            checkEq(0, out[0], "CN null server absent");

            net.minecraft.server.dedicated.DedicatedServer srv =
                ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
            ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                "serverThread", new Thread("marrow-cn-other-thread"));
            ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "server", srv);
            out[0] = 1;
            checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, req, 16, out, out.length), "CN off-thread len");
            checkEq(0, out[0], "CN off-thread absent");

            ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                "serverThread", Thread.currentThread());
            ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", true);
            out[0] = 1;
            checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, req, 16, out, out.length), "CN stopping len");
            checkEq(0, out[0], "CN stopping absent");

            ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", false);
            ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopped", true);
            out[0] = 1;
            checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, req, 16, out, out.length), "CN stopped len");
            checkEq(0, out[0], "CN stopped absent");
        }
    }
    private static byte[] campfireReq(int dim, int x, int y, int z) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.CAMPFIRE_INFO_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, dim);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 4, x);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 8, y);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 12, z);
        return req;
    }

    private static void checkCampfireSlot(
        byte[] out, int slot, long expHash, long expAmt, long expAux, int expProg, int expTime, String label
    ) {
        int off = 1 + slot * com.marrow.hostcore.HostCallCodec.CAMPFIRE_SLOT_WIRE_BYTES;
        checkEq(expHash, com.marrow.hostcore.HostCallCodec.getLe64(out, off), label + " slot " + slot + " hash");
        checkEq(expAmt, com.marrow.hostcore.HostCallCodec.getLe64(out, off + 8), label + " slot " + slot + " amount");
        checkEq(expAux, com.marrow.hostcore.HostCallCodec.getLe64(out, off + 16), label + " slot " + slot + " aux");
        checkEq(expProg, com.marrow.hostcore.HostCallCodec.getLe32(out, off + 24), label + " slot " + slot + " progress");
        checkEq(expTime, com.marrow.hostcore.HostCallCodec.getLe32(out, off + 28), label + " slot " + slot + " time");
    }

    private static void testCampfireInfoPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_CAMPFIRE_INFO;
        final int respBytes = com.marrow.hostcore.HostCallCodec.CAMPFIRE_INFO_RESP_WIRE_BYTES;
        checkEq(178, op, "HC_CAMPFIRE_INFO == 178");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "HC_CAMPFIRE_INFO in HostCallCodec range");
        checkEq(4, com.marrow.hostcore.HostCallCodec.CAMPFIRE_SLOTS, "CAMPFIRE_SLOTS == 4");
        checkEq(16, com.marrow.hostcore.HostCallCodec.CAMPFIRE_INFO_REQ_WIRE_BYTES, "CF req wire bytes == 16");
        checkEq(32, com.marrow.hostcore.HostCallCodec.CAMPFIRE_SLOT_WIRE_BYTES, "CF slot wire bytes == 32");
        checkEq(129, respBytes, "CF resp wire bytes == 129");

        byte[] req = campfireReq(0, 1, 64, 2);
        byte[] out = new byte[respBytes];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 16, out, out.length), "CF null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, null, out.length), "CF null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 15, out, out.length), "CF short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[17], 17, out, out.length), "CF long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 16, out, out.length), "CF short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 0), "CF outCap == 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, new byte[4], 16), "CF short out backing");
        out[0] = 9;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 16, out, out.length), "CF null adapter len");
        checkEq(0, out[0], "CF null adapter absent");

        check(Mc264PortBeOps.resolveCampfire(null, null) == null, "CF resolve null level");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeCampfireInfo(null, null, null, 1), "CF encode null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeCampfireInfo(null, null, out, 0), "CF encode outCap 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeCampfireInfo(null, null, new byte[2], 4), "CF encode short out backing");
        out[0] = 7;
        checkEq(1, Mc264PortBeOps.encodeCampfireInfo(null, null, out, 1), "CF encode null be len");
        checkEq(0, out[0], "CF encode null be absent");

        // Bytecode audit: resolveCampfire and encodeCampfireInfo stay non-blocking, NBT-free, and reflection-free.
        try (java.io.InputStream is = Mc264PortBeOps.class.getResourceAsStream("Mc264PortBeOps.class")) {
            check(is != null, "CF Mc264PortBeOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean sawGetChunkNow = false;
            boolean sawProgressAcc = false;
            boolean sawTimeAcc = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"resolveCampfire".equals(mn) && !"encodeCampfireInfo".equals(mn) && !"hcCampfireInfo".equals(mn)) {
                    continue;
                }
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "CF no reflection in " + mn + ": " + owner);
                        check(!"getChunk".equals(name) && !"getChunkAt".equals(name),
                            "CF no blocking chunk load in " + mn + ": " + name);
                        check(!name.startsWith("saveCustom") && !name.startsWith("saveWith")
                                && !"getUpdateTag".equals(name),
                            "CF no NBT serialization in " + mn + ": " + name);
                        if ("getChunkNow".equals(name)) sawGetChunkNow = true;
                        if ("marrow$getCookingProgress".equals(name)) sawProgressAcc = true;
                        if ("marrow$getCookingTime".equals(name)) sawTimeAcc = true;
                    }
                }
            }
            check(sawGetChunkNow, "CF resolveCampfire uses getChunkNow");
            check(sawProgressAcc && sawTimeAcc, "CF encodeCampfireInfo uses MarrowCampfireAccess getters");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] CF bytecode audit failed", e);
        }
    }

    private static final class CampfireInfoBootstrapChecks {
        private CampfireInfoBootstrapChecks() {}

        private static final class SingleClassLoader extends ClassLoader {
            SingleClassLoader(ClassLoader parent) {
                super(parent);
            }

            Class<?> define(String binaryName, byte[] bytes) {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }

        private static final class TestCampfire
            extends net.minecraft.world.level.block.entity.CampfireBlockEntity
            implements com.marrow.bridge.MarrowCampfireAccess {
            final int[] realProgress;
            final int[] realTime;
            int[] overrideProgress;
            int[] overrideTime;
            boolean useOverrides;

            TestCampfire(net.minecraft.core.BlockPos pos, BlockState state) throws Exception {
                super(pos, state);
                java.lang.reflect.Field fp =
                    net.minecraft.world.level.block.entity.CampfireBlockEntity.class
                        .getDeclaredField("cookingProgress");
                fp.setAccessible(true);
                this.realProgress = (int[]) fp.get(this);
                java.lang.reflect.Field ft =
                    net.minecraft.world.level.block.entity.CampfireBlockEntity.class
                        .getDeclaredField("cookingTime");
                ft.setAccessible(true);
                this.realTime = (int[]) ft.get(this);
            }

            @Override
            public int[] marrow$getCookingProgress() {
                return useOverrides ? overrideProgress : realProgress;
            }

            @Override
            public int[] marrow$getCookingTime() {
                return useOverrides ? overrideTime : realTime;
            }
        }

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Map<net.minecraft.core.BlockPos, BlockState> states;
            Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes;
            boolean empty;
            int checkCalls;

            StubChunk() {
                super(null, null);
            }

            @Override
            public boolean isEmpty() {
                return empty;
            }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(
                net.minecraft.core.BlockPos pos,
                net.minecraft.world.level.chunk.LevelChunk.EntityCreationType type
            ) {
                check(type == net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK,
                    "CF must use EntityCreationType.CHECK");
                checkCalls++;
                return bes.get(pos);
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("CF unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            StubChunkCache cache;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            int blockEntityChangedCalls;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            public void blockEntityChanged(net.minecraft.core.BlockPos pos) {
                blockEntityChangedCalls++;
            }

            @Override
            public void updateNeighbourForOutputSignal(net.minecraft.core.BlockPos pos, Block block) {
                // No-op in stub level for cooldownTick's setChanged.
            }
            @Override
            public void sendBlockUpdated(
                net.minecraft.core.BlockPos pos, BlockState oldState, BlockState newState, int flags
            ) {
                // No-op in stub level for SignBlockEntity.setWaxed.
            }


            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("CF unexpected getChunkAt(" + pos + ")");
            }
        }

        private static final class StubServer extends net.minecraft.server.dedicated.DedicatedServer {
            net.minecraft.core.RegistryAccess.Frozen regAccess;

            StubServer() {
                super(null, null, null, null, java.util.Optional.empty(), null, null, null, null, null);
            }

            @Override
            public net.minecraft.core.RegistryAccess.Frozen registryAccess() {
                return regAccess;
            }
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] CampfireInfoBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            if (!Mc264BlockOps.areItemComponentsBound()) {
                net.minecraft.core.HolderLookup.Provider worldLookup =
                    net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
                net.minecraft.core.HolderLookup.Provider reloadable =
                    net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
                for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                    : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                    p.apply();
                }
            }

            final int op = com.marrow.hostcore.HostCallCodec.HC_CAMPFIRE_INFO;
            final int respBytes = com.marrow.hostcore.HostCallCodec.CAMPFIRE_INFO_RESP_WIRE_BYTES;
            final long beefHash = Xxh64.hash("minecraft:beef");
            final long salmonHash = Xxh64.hash("minecraft:salmon");
            final long potatoHash = Xxh64.hash("minecraft:potato");
            final long kelpHash = Xxh64.hash("minecraft:kelp");
            final long invalidMeta = Integer.toUnsignedLong(com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID);

            // 1. Both normal and soul campfires produce CampfireBlockEntity in 26.4.1.
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(2, 64, 3);
            BlockState litNormal = Blocks.CAMPFIRE.defaultBlockState();
            BlockState litSoul = Blocks.SOUL_CAMPFIRE.defaultBlockState();
            BlockState unlitSoul = litSoul.setValue(net.minecraft.world.level.block.CampfireBlock.LIT, false);
            check(((net.minecraft.world.level.block.CampfireBlock) Blocks.CAMPFIRE).newBlockEntity(pos, litNormal)
                    instanceof net.minecraft.world.level.block.entity.CampfireBlockEntity,
                "CF normal campfire creates CampfireBlockEntity");
            check(((net.minecraft.world.level.block.CampfireBlock) Blocks.SOUL_CAMPFIRE).newBlockEntity(pos, litSoul)
                    instanceof net.minecraft.world.level.block.entity.CampfireBlockEntity,
                "CF soul campfire creates CampfireBlockEntity");

            // 2. Real Mc264Hooks-patched 26.4.1 CampfireBlockEntity exposes backing int[] fields via MarrowCampfireAccess.
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            byte[] rawCfBytes;
            ClassLoader baseCl = net.minecraft.world.level.block.entity.CampfireBlockEntity.class.getClassLoader();
            try (java.io.InputStream in = baseCl.getResourceAsStream(
                com.marrow.hostcore.Mc264Hooks.CLS_CAMPFIRE_BLOCK_ENTITY + ".class")) {
                check(in != null, "CF CampfireBlockEntity.class resource present");
                rawCfBytes = in.readAllBytes();
            }
            byte[] patchedCfBytes = com.marrow.hostcore.Mc264Hooks.patchClass(
                com.marrow.hostcore.Mc264Hooks.CLS_CAMPFIRE_BLOCK_ENTITY,
                rawCfBytes,
                true,
                com.marrow.hostcore.ClassFileHooker.resolverFor(baseCl));
            check(patchedCfBytes != null, "CF Mc264Hooks patches real CampfireBlockEntity on dedicated server");
            SingleClassLoader cfLoader = new SingleClassLoader(baseCl);
            Class<?> patchedCfCls = cfLoader.define(
                "net.minecraft.world.level.block.entity.CampfireBlockEntity", patchedCfBytes);
            Object patchedCf = patchedCfCls
                .getConstructor(net.minecraft.core.BlockPos.class, BlockState.class)
                .newInstance(pos, litNormal);
            check(patchedCf instanceof com.marrow.bridge.MarrowCampfireAccess,
                "CF patched CampfireBlockEntity implements MarrowCampfireAccess");
            com.marrow.bridge.MarrowCampfireAccess cfAcc = (com.marrow.bridge.MarrowCampfireAccess) patchedCf;
            checkEq(4, cfAcc.marrow$getCookingProgress().length, "CF patched cookingProgress len 4");
            checkEq(4, cfAcc.marrow$getCookingTime().length, "CF patched cookingTime len 4");
            int[] probeProg = { 12, 0, 345, 599 };
            int[] probeTime = { 600, 0, 600, 600 };
            ContainerInUseBootstrapChecks.setField(patchedCf, patchedCfCls, "cookingProgress", probeProg);
            ContainerInUseBootstrapChecks.setField(patchedCf, patchedCfCls, "cookingTime", probeTime);
            check(cfAcc.marrow$getCookingProgress() == probeProg, "CF patched getter returns exact cookingProgress");
            check(cfAcc.marrow$getCookingTime() == probeTime, "CF patched getter returns exact cookingTime");

            // 3. Real HostCoreRuntime + Mc264Adapter for meta_id interning and end-to-end handleHostCall.
            java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("marrow-wops-cf-");
            HostCoreRuntime rt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDir, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                byte[] out = new byte[respBytes];

                // Normal campfire: staggered slots, empty slot with stale 600/600 timers, patched salmon, progress > time.
                TestCampfire normalCf = new TestCampfire(pos, litNormal);
                net.minecraft.world.item.ItemStack beef =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BEEF, 1);
                net.minecraft.world.item.ItemStack namedSalmon =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SALMON, 1);
                namedSalmon.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Smoked Catch"));
                net.minecraft.world.item.ItemStack potato =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.POTATO, 1);
                normalCf.getItems().set(0, beef);
                normalCf.realProgress[0] = 180;
                normalCf.realTime[0] = 600;
                // Slot 1 left empty with stale timers (as left behind by vanilla cookTick).
                normalCf.realProgress[1] = 600;
                normalCf.realTime[1] = 600;
                normalCf.getItems().set(2, namedSalmon);
                normalCf.realProgress[2] = 25;
                normalCf.realTime[2] = 600;
                normalCf.getItems().set(3, potato);
                normalCf.realProgress[3] = 700;
                normalCf.realTime[3] = 600;

                // outCap 128 fails with HC_ERR_TOO_SMALL before interning.
                checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                    Mc264PortBeOps.encodeCampfireInfo(ad, normalCf, out, respBytes - 1),
                    "CF encode outCap 128 too small");
                checkEq(Mc264ServerState.META_ID_ABSENT, ad.lookupItemStackMeta(namedSalmon),
                    "CF too-small outCap does not intern meta_id");

                // Null adapter fails closed to META_ID_INVALID on patched stack (never claims plain 0).
                checkEq(respBytes, Mc264PortBeOps.encodeCampfireInfo(null, normalCf, out, respBytes),
                    "CF encode null adapter len");
                checkCampfireSlot(out, 2, salmonHash, 1L, invalidMeta, 25, 600, "CF null-ad patched");

                // With adapter: interns real meta_id and preserves backing arrays/items untouched.
                checkEq(respBytes, Mc264PortBeOps.encodeCampfireInfo(ad, normalCf, out, respBytes),
                    "CF encode normal len");
                checkEq(1, out[0] & 0xFF, "CF encode normal present tag");
                int expectedSalmonMeta = ad.internItemStackMeta(namedSalmon);
                check(expectedSalmonMeta != com.marrow.hostcore.ComponentInternBridge.META_ID_EMPTY
                        && expectedSalmonMeta != com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID,
                    "CF named salmon meta_id interned");
                checkCampfireSlot(out, 0, beefHash, 1L, 0L, 180, 600, "CF normal");
                checkCampfireSlot(out, 1, 0L, 0L, 0L, 0, 0, "CF normal empty-stale");
                checkCampfireSlot(out, 2, salmonHash, 1L, Integer.toUnsignedLong(expectedSalmonMeta), 25, 600, "CF normal");
                checkCampfireSlot(out, 3, potatoHash, 1L, 0L, 700, 600, "CF normal over");
                // Backing arrays and items are never mutated by encodeCampfireInfo.
                checkEq(600, normalCf.realProgress[1], "CF backing stale progress untouched");
                checkEq(600, normalCf.realTime[1], "CF backing stale time untouched");
                checkEq(1, normalCf.getItems().get(0).getCount(), "CF backing beef untouched");

                // Soul campfire at negative coords (-1, 64, -1): negative clamp, i32::MAX, cooldownTick, clearContent.
                net.minecraft.core.BlockPos soulPos = new net.minecraft.core.BlockPos(-1, 64, -1);
                TestCampfire soulCf = new TestCampfire(soulPos, unlitSoul);
                soulCf.getItems().set(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.KELP, 1));
                soulCf.realProgress[0] = 5;
                soulCf.realTime[0] = 600;
                soulCf.getItems().set(1, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BEEF, 1));
                soulCf.realProgress[1] = Integer.MIN_VALUE;
                soulCf.realTime[1] = -5;
                soulCf.getItems().set(3, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.POTATO, 1));
                soulCf.realProgress[3] = Integer.MAX_VALUE;
                soulCf.realTime[3] = Integer.MAX_VALUE;

                checkEq(respBytes, Mc264PortBeOps.encodeCampfireInfo(ad, soulCf, out, respBytes), "CF soul len");
                checkCampfireSlot(out, 0, kelpHash, 1L, 0L, 5, 600, "CF soul");
                checkCampfireSlot(out, 1, beefHash, 1L, 0L, 0, 0, "CF soul neg-clamp");
                checkCampfireSlot(out, 2, 0L, 0L, 0L, 0, 0, "CF soul empty");
                checkCampfireSlot(out, 3, potatoHash, 1L, 0L, Integer.MAX_VALUE, Integer.MAX_VALUE, "CF soul max");

                // Unpatched, null/short arrays, removed, and non-campfire block entities return 1 B absent.
                net.minecraft.world.level.block.entity.CampfireBlockEntity unpatched =
                    new net.minecraft.world.level.block.entity.CampfireBlockEntity(pos, litNormal);
                out[0] = 1;
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, unpatched, out, respBytes), "CF unpatched len");
                checkEq(0, out[0], "CF unpatched absent");

                TestCampfire badArrays = new TestCampfire(pos, litNormal);
                badArrays.useOverrides = true;
                badArrays.overrideProgress = null;
                badArrays.overrideTime = new int[4];
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, badArrays, out, 1), "CF null progress len");
                checkEq(0, out[0], "CF null progress absent");
                badArrays.overrideProgress = new int[3];
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, badArrays, out, 1), "CF short progress len");
                checkEq(0, out[0], "CF short progress absent");
                badArrays.overrideProgress = new int[4];
                badArrays.overrideTime = new int[3];
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, badArrays, out, 1), "CF short time len");
                checkEq(0, out[0], "CF short time absent");

                net.minecraft.world.level.block.entity.ChestBlockEntity chest =
                    new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, Blocks.CHEST.defaultBlockState());
                net.minecraft.world.level.block.entity.FurnaceBlockEntity furnace =
                    new net.minecraft.world.level.block.entity.FurnaceBlockEntity(pos, Blocks.FURNACE.defaultBlockState());
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, chest, out, respBytes), "CF chest len");
                checkEq(0, out[0], "CF chest absent");
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, furnace, out, respBytes), "CF furnace len");
                checkEq(0, out[0], "CF furnace absent");

                // 4. End-to-end Mc264BlockOps -> Mc264PortBeOps dispatch over stub ServerLevel (no sync chunk loads).
                StubChunk chunk00 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunk00.states = new HashMap<>();
                chunk00.bes = new HashMap<>();
                chunk00.states.put(pos, litNormal);
                chunk00.bes.put(pos, normalCf);
                net.minecraft.core.BlockPos stonePos = new net.minecraft.core.BlockPos(3, 64, 3);
                chunk00.states.put(stonePos, Blocks.STONE.defaultBlockState());
                net.minecraft.core.BlockPos chestPos = new net.minecraft.core.BlockPos(4, 64, 3);
                chunk00.states.put(chestPos, Blocks.CHEST.defaultBlockState());
                chunk00.bes.put(chestPos, chest);
                net.minecraft.core.BlockPos remPos = new net.minecraft.core.BlockPos(5, 64, 3);
                TestCampfire remCf = new TestCampfire(remPos, litNormal);
                remCf.setRemoved();
                chunk00.states.put(remPos, litNormal);
                chunk00.bes.put(remPos, remCf);

                StubChunk chunkNeg = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunkNeg.states = new HashMap<>();
                chunkNeg.bes = new HashMap<>();
                chunkNeg.states.put(soulPos, unlitSoul);
                chunkNeg.bes.put(soulPos, soulCf);

                StubChunk emptyChunk = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                emptyChunk.states = new HashMap<>();
                emptyChunk.bes = new HashMap<>();
                emptyChunk.empty = true;

                StubChunkCache cache = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(-1, -1), chunkNeg);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), emptyChunk);

                StubLevel overworld = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
                overworld.cache = cache;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                // Extinguished cooldownTick decrements progress by 2 and snapshot reflects the new server tick.
                net.minecraft.world.level.block.entity.CampfireBlockEntity.cooldownTick(
                    overworld, soulPos, unlitSoul, soulCf);
                checkEq(3, soulCf.realProgress[0], "CF cooldownTick 5 -> 3");
                net.minecraft.world.level.block.entity.CampfireBlockEntity.cooldownTick(
                    overworld, soulPos, unlitSoul, soulCf);
                checkEq(1, soulCf.realProgress[0], "CF cooldownTick 3 -> 1");

                // Null server -> absent.
                byte[] reqNormal = campfireReq(0, 2, 64, 3);
                out[0] = 1;
                checkEq(1, Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes), "CF null server len");
                checkEq(0, out[0], "CF null server absent");

                StubServer srv = ContainerInUseBootstrapChecks.alloc(unsafe, StubServer.class);
                srv.regAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "levels", Map.of(net.minecraft.world.level.Level.OVERWORLD, overworld));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-cf-other-thread"));
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "server", srv);

                // Off-thread -> absent.
                out[0] = 1;
                checkEq(1, Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes), "CF off-thread len");
                checkEq(0, out[0], "CF off-thread absent");

                // On server thread: normal + soul (negative coords) hit cleanly with zero blockEntityChanged calls.
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                int changedBefore = overworld.blockEntityChangedCalls;
                checkEq(respBytes, Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    "CF e2e normal len");
                checkCampfireSlot(out, 0, beefHash, 1L, 0L, 180, 600, "CF e2e normal");
                checkCampfireSlot(out, 2, salmonHash, 1L, Integer.toUnsignedLong(expectedSalmonMeta), 25, 600, "CF e2e normal");

                byte[] reqSoul = campfireReq(0, -1, 64, -1);
                checkEq(respBytes, Mc264BlockOps.handleHostCall(ad, op, reqSoul, 16, out, respBytes),
                    "CF e2e soul len");
                checkCampfireSlot(out, 0, kelpHash, 1L, 0L, 1, 600, "CF e2e soul cooled");
                checkEq(changedBefore, overworld.blockEntityChangedCalls, "CF read never marks BE changed");

                // clearContent() clears items; stale timers are normalized to (0, 0).
                soulCf.clearContent();
                checkEq(respBytes, Mc264BlockOps.handleHostCall(ad, op, reqSoul, 16, out, respBytes),
                    "CF e2e soul cleared len");
                for (int i = 0; i < 4; i++) {
                    checkCampfireSlot(out, i, 0L, 0L, 0L, 0, 0, "CF e2e soul cleared");
                }

                // Absent cases: air, stone, chest, removed campfire, empty chunk, unloaded chunk, OOB, unknown dims.
                int[][] absentCoords = {
                    { 0, 0, 64, 0 },          // air
                    { 0, 3, 64, 3 },          // stone
                    { 0, 4, 64, 3 },          // chest
                    { 0, 5, 64, 3 },          // removed campfire
                    { 0, 32, 64, 0 },         // empty chunk (2, 0)
                    { 0, 160, 64, 160 },      // unloaded chunk (10, 10)
                    { 0, 2, -65, 3 },         // below minY
                    { 0, 2, 320, 3 },         // at/above maxY
                    { 0, 30_000_001, 64, 3 }, // out-of-bounds X
                    { 0, 2, 64, -30_000_001 },// out-of-bounds Z
                    { -1, 2, 64, 3 },         // unregistered nether
                    { 999, 2, 64, 3 },        // unknown dim
                };
                for (int[] c : absentCoords) {
                    out[0] = 1;
                    checkEq(1, Mc264BlockOps.handleHostCall(ad, op, campfireReq(c[0], c[1], c[2], c[3]), 16, out, respBytes),
                        "CF absent len (" + c[0] + "," + c[1] + "," + c[2] + "," + c[3] + ")");
                    checkEq(0, out[0],
                        "CF absent tag (" + c[0] + "," + c[1] + "," + c[2] + "," + c[3] + ")");
                }

                // Stopping and stopped server -> absent.
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", true);
                out[0] = 1;
                checkEq(1, Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes), "CF stopping len");
                checkEq(0, out[0], "CF stopping absent");

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", false);
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopped", true);
                out[0] = 1;
                checkEq(1, Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes), "CF stopped len");
                checkEq(0, out[0], "CF stopped absent");
            } finally {
                rt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpDir);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static void testSignIsWaxedPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_SIGN_IS_WAXED;
        final int respBytes = com.marrow.hostcore.HostCallCodec.SIGN_IS_WAXED_RESP_WIRE_BYTES;
        checkEq(180, op, "HC_SIGN_IS_WAXED == 180");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "HC_SIGN_IS_WAXED in HostCallCodec range");
        checkEq(16, com.marrow.hostcore.HostCallCodec.SIGN_IS_WAXED_REQ_WIRE_BYTES, "SW req wire bytes == 16");
        checkEq(2, respBytes, "SW resp wire bytes == 2");

        byte[] req = campfireReq(0, 1, 64, 2);
        byte[] out = new byte[respBytes];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 16, out, out.length), "SW null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, null, out.length), "SW null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 15, out, out.length), "SW short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[17], 17, out, out.length), "SW long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 16, out, out.length), "SW short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 0), "SW outCap == 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 1), "SW outCap == 1");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, new byte[1], 2), "SW short out backing");
        out[0] = 9;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 16, out, out.length), "SW null adapter len");
        checkEq(0, out[0], "SW null adapter absent");

        check(Mc264PortBeOps.resolveSign(null, null) == null, "SW resolve null level");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeSignIsWaxed(null, null, 2), "SW encode null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeSignIsWaxed(null, out, 1), "SW encode outCap 1");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeSignIsWaxed(null, new byte[1], 2), "SW encode short out backing");
        out[0] = 7;
        checkEq(1, Mc264PortBeOps.encodeSignIsWaxed(null, out, 2), "SW encode null be len");
        checkEq(0, out[0], "SW encode null be absent");

        // Bytecode audit: resolveSign, encodeSignIsWaxed, and hcSignIsWaxed stay non-blocking,
        // NBT-free, sign-text-free, mutation-free, reflection-free, and dedicated-server safe.
        try (java.io.InputStream is = Mc264PortBeOps.class.getResourceAsStream("Mc264PortBeOps.class")) {
            check(is != null, "SW Mc264PortBeOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean sawGetChunkNow = false;
            boolean sawIsWaxed = false;
            boolean sawClientLevel = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof java.lang.classfile.constantpool.Utf8Entry ue) {
                    check(!ue.stringValue().contains("net/minecraft/client/"),
                        "SW Mc264PortBeOps has zero net/minecraft/client/ refs");
                }
            }
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"resolveSign".equals(mn) && !"encodeSignIsWaxed".equals(mn) && !"hcSignIsWaxed".equals(mn)) {
                    continue;
                }
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "SW no reflection in " + mn + ": " + owner);
                        check(!"getChunk".equals(name) && !"getChunkAt".equals(name) && !"hasChunk".equals(name),
                            "SW no blocking chunk load or hasChunk in " + mn + ": " + name);
                        check(!name.startsWith("saveCustom") && !name.startsWith("saveWith")
                                && !"getUpdateTag".equals(name) && !"getUpdatePacket".equals(name),
                            "SW no NBT serialization in " + mn + ": " + name);
                        check(!"getText".equals(name) && !"setText".equals(name)
                                && !"updateText".equals(name) && !"setWaxed".equals(name),
                            "SW no sign text read or mutation in " + mn + ": " + name);
                        if ("getChunkNow".equals(name)) sawGetChunkNow = true;
                        if ("net/minecraft/world/level/block/entity/SignBlockEntity".equals(owner)
                            && "isWaxed".equals(name) && "()Z".equals(ii.type().stringValue())) {
                            sawIsWaxed = true;
                        }
                        if ("com/marrow/mc264/Mc264BiomeClimate".equals(owner)
                            && "clientLevelOnClientThread".equals(name)) {
                            sawClientLevel = true;
                        }
                    }
                }
            }
            check(sawGetChunkNow, "SW resolveSign uses getChunkNow");
            check(sawIsWaxed, "SW encodeSignIsWaxed invokes SignBlockEntity.isWaxed()Z");
            check(sawClientLevel, "SW hcSignIsWaxed uses Mc264BiomeClimate.clientLevelOnClientThread");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] SW bytecode audit failed", e);
        }
    }

    private static final class SignIsWaxedBootstrapChecks {
        private SignIsWaxedBootstrapChecks() {}

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] SignIsWaxedBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            final int op = com.marrow.hostcore.HostCallCodec.HC_SIGN_IS_WAXED;
            final int respBytes = com.marrow.hostcore.HostCallCodec.SIGN_IS_WAXED_RESP_WIRE_BYTES;
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();

            CampfireInfoBootstrapChecks.StubChunk chunk00 =
                ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunk.class);
            chunk00.states = new HashMap<>();
            chunk00.bes = new HashMap<>();
            CampfireInfoBootstrapChecks.StubChunk chunkNeg =
                ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunk.class);
            chunkNeg.states = new HashMap<>();
            chunkNeg.bes = new HashMap<>();
            CampfireInfoBootstrapChecks.StubChunk emptyChunk =
                ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunk.class);
            emptyChunk.states = new HashMap<>();
            emptyChunk.bes = new HashMap<>();
            emptyChunk.empty = true;

            CampfireInfoBootstrapChecks.StubChunkCache cache =
                ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunkCache.class);
            cache.loaded = new HashMap<>();
            cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
            cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(-1, -1), chunkNeg);
            cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), emptyChunk);

            CampfireInfoBootstrapChecks.StubLevel overworld =
                ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubLevel.class);
            overworld.cache = cache;
            overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;

            // Standing (unwaxed), wall (waxed), hanging (unwaxed), and wall hanging (waxed, negative chunk).
            net.minecraft.core.BlockPos standPos = new net.minecraft.core.BlockPos(1, 64, 1);
            net.minecraft.core.BlockPos wallPos = new net.minecraft.core.BlockPos(2, 64, 1);
            net.minecraft.core.BlockPos hangPos = new net.minecraft.core.BlockPos(3, 64, 1);
            net.minecraft.core.BlockPos wallHangPos = new net.minecraft.core.BlockPos(-2, 64, -3);
            net.minecraft.core.BlockPos stonePos = new net.minecraft.core.BlockPos(4, 64, 1);
            net.minecraft.core.BlockPos chestPos = new net.minecraft.core.BlockPos(5, 64, 1);
            net.minecraft.core.BlockPos remPos = new net.minecraft.core.BlockPos(6, 64, 1);

            var standSign = new net.minecraft.world.level.block.entity.SignBlockEntity(
                standPos, Blocks.OAK_SIGN.defaultBlockState());
            standSign.setLevel(overworld);
            var wallSign = new net.minecraft.world.level.block.entity.SignBlockEntity(
                wallPos, Blocks.OAK_WALL_SIGN.defaultBlockState());
            wallSign.setLevel(overworld);
            check(wallSign.setWaxed(true), "SW wallSign setWaxed(true)");
            var hangSign = new net.minecraft.world.level.block.entity.HangingSignBlockEntity(
                hangPos, Blocks.OAK_HANGING_SIGN.defaultBlockState());
            hangSign.setLevel(overworld);
            var wallHangSign = new net.minecraft.world.level.block.entity.HangingSignBlockEntity(
                wallHangPos, Blocks.OAK_WALL_HANGING_SIGN.defaultBlockState());
            wallHangSign.setLevel(overworld);
            check(wallHangSign.setWaxed(true), "SW wallHangSign setWaxed(true)");
            var chest = new net.minecraft.world.level.block.entity.ChestBlockEntity(
                chestPos, Blocks.CHEST.defaultBlockState());
            var remSign = new net.minecraft.world.level.block.entity.SignBlockEntity(
                remPos, Blocks.OAK_SIGN.defaultBlockState());
            remSign.setRemoved();

            // Verify SignBlockEntity.getUpdateTag carries is_waxed for client sync (including hanging signs).
            var regAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            check(!standSign.getUpdateTag(regAccess).getBooleanOr("is_waxed", true), "SW updateTag unwaxed false");
            check(wallSign.getUpdateTag(regAccess).getBooleanOr("is_waxed", false), "SW updateTag waxed true");
            check(wallHangSign.getUpdateTag(regAccess).getBooleanOr("is_waxed", false), "SW hanging updateTag waxed true");

            chunk00.states.put(standPos, Blocks.OAK_SIGN.defaultBlockState());
            chunk00.bes.put(standPos, standSign);
            chunk00.states.put(wallPos, Blocks.OAK_WALL_SIGN.defaultBlockState());
            chunk00.bes.put(wallPos, wallSign);
            chunk00.states.put(hangPos, Blocks.OAK_HANGING_SIGN.defaultBlockState());
            chunk00.bes.put(hangPos, hangSign);
            chunk00.states.put(stonePos, Blocks.STONE.defaultBlockState());
            chunk00.states.put(chestPos, Blocks.CHEST.defaultBlockState());
            chunk00.bes.put(chestPos, chest);
            chunk00.states.put(remPos, Blocks.OAK_SIGN.defaultBlockState());
            chunk00.bes.put(remPos, remSign);
            chunkNeg.states.put(wallHangPos, Blocks.OAK_WALL_HANGING_SIGN.defaultBlockState());
            chunkNeg.bes.put(wallHangPos, wallHangSign);

            java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("marrow-wops-sw-");
            HostCoreRuntime dedRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDir, HostAbi.MC_26_4_1, true, false, true);
            java.nio.file.Path cliTmp = java.nio.file.Files.createTempDirectory("marrow-wops-sw-cli-");
            HostCoreRuntime cliRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                cliTmp, HostAbi.MC_26_4_1, true, false, false);
            java.lang.reflect.Field clF = Mc264BiomeClimate.class.getDeclaredField("clientLookup");
            clF.setAccessible(true);
            Object savedCl = clF.get(null);
            try {
                Mc264Adapter dedAd = new Mc264Adapter(dedRt);
                byte[] out = new byte[respBytes];

                // Null server on dedicated host -> absent.
                checkEq(1, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 1, 64, 1), 16, out, respBytes), "SW null srv len");
                checkEq(0, out[0], "SW null srv absent");

                CampfireInfoBootstrapChecks.StubServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubServer.class);
                srv.regAccess = regAccess;
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "levels", Map.of(net.minecraft.world.level.Level.OVERWORLD, overworld));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "server", srv);

                int changedBefore = overworld.blockEntityChangedCalls;
                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 1, 64, 1), 16, out, respBytes), "SW stand len");
                checkEq(1, out[0] & 0xFF, "SW stand present");
                checkEq(0, out[1] & 0xFF, "SW stand unwaxed");

                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW wall len");
                checkEq(1, out[0] & 0xFF, "SW wall present");
                checkEq(1, out[1] & 0xFF, "SW wall waxed");

                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 3, 64, 1), 16, out, respBytes), "SW hang len");
                checkEq(1, out[0] & 0xFF, "SW hang present");
                checkEq(0, out[1] & 0xFF, "SW hang unwaxed");

                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, -2, 64, -3), 16, out, respBytes), "SW wallHang len");
                checkEq(1, out[0] & 0xFF, "SW wallHang present");
                checkEq(1, out[1] & 0xFF, "SW wallHang waxed");
                checkEq(changedBefore, overworld.blockEntityChangedCalls, "SW read never marks BE changed");

                int[][] absentCoords = {
                    { 0, 0, 64, 0 },           // air
                    { 0, 4, 64, 1 },           // stone
                    { 0, 5, 64, 1 },           // chest
                    { 0, 6, 64, 1 },           // removed sign
                    { 0, 32, 64, 0 },          // empty chunk (2, 0)
                    { 0, 160, 64, 160 },       // unloaded chunk (10, 10)
                    { 0, 1, -65, 1 },          // below minY
                    { 0, 1, 320, 1 },          // at/above maxY
                    { 0, 30_000_001, 64, 1 },  // out-of-bounds X
                    { 0, 1, 64, -30_000_001 }, // out-of-bounds Z
                    { -1, 1, 64, 1 },          // unregistered nether
                    { 999, 1, 64, 1 },         // unknown dim
                };
                for (int[] c : absentCoords) {
                    out[0] = 1;
                    checkEq(1, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(c[0], c[1], c[2], c[3]), 16, out, respBytes),
                        "SW absent len (" + c[0] + "," + c[1] + "," + c[2] + "," + c[3] + ")");
                    checkEq(0, out[0], "SW absent tag");
                }

                // Stopping and stopped server -> absent.
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopping", true);
                checkEq(1, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW stopping len");
                checkEq(0, out[0], "SW stopping absent");
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopping", false);
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopped", true);
                checkEq(1, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW stopped len");
                checkEq(0, out[0], "SW stopped absent");
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopped", false);

                // Client-thread lookup via Mc264BiomeClimate.ClientLookup.
                boolean[] onCli = { true };
                int[] cliHits = { 0 };
                Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
                    @Override public boolean isClientThread() { return onCli[0]; }
                    @Override public net.minecraft.world.level.Level clientLevelForDim(int dim) {
                        cliHits[0]++;
                        return dim == 0 ? overworld : null;
                    }
                    @Override public net.minecraft.world.entity.Entity clientEntityById(int mcId) { return null; }
                    @Override public int[] sampleBlendedBiomeColors(int dim, net.minecraft.core.BlockPos pos) { return null; }
                    @Override public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) { return false; }
                });
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-sw-other-thread"));
                checkEq(1, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW ded off-thread len");
                checkEq(0, out[0], "SW ded off-thread absent");
                checkEq(0, cliHits[0], "SW ded never calls clientLookup");

                Mc264Adapter cliAd = new Mc264Adapter(cliRt);
                checkEq(2, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW client waxed len");
                checkEq(1, out[0] & 0xFF, "SW client waxed present");
                checkEq(1, out[1] & 0xFF, "SW client waxed true");
                checkEq(2, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(0, 3, 64, 1), 16, out, respBytes), "SW client hang unwaxed len");
                checkEq(0, out[1] & 0xFF, "SW client hang unwaxed false");
                checkEq(2, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(0, -2, 64, -3), 16, out, respBytes), "SW client wallHang waxed len");
                checkEq(1, out[1] & 0xFF, "SW client wallHang waxed true");
                checkEq(1, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(-1, 2, 64, 1), 16, out, respBytes), "SW client wrong dim len");
                checkEq(0, out[0], "SW client wrong dim absent");
                checkEq(1, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(0, 160, 64, 160), 16, out, respBytes), "SW client unloaded len");
                checkEq(0, out[0], "SW client unloaded absent");

                onCli[0] = false;
                int hitsBefore = cliHits[0];
                checkEq(1, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW off-client-thread len");
                checkEq(0, out[0], "SW off-client-thread absent");
                checkEq(hitsBefore, cliHits[0], "SW off-client-thread skips clientLevelForDim");
            } finally {
                clF.set(null, savedCl);
                cliRt.shutdown();
                dedRt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(cliTmp);
                    java.nio.file.Files.deleteIfExists(tmpDir);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static byte[] trialSpawnerReq(int dim, int x, int y, int z) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, dim);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 4, x);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 8, y);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 12, z);
        return req;
    }

    private static void testTrialSpawnerCooldownPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_TRIAL_SPAWNER_COOLDOWN_TICKS;
        final int respBytes = com.marrow.hostcore.HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_RESP_WIRE_BYTES;
        checkEq(181, op, "HC_TRIAL_SPAWNER_COOLDOWN_TICKS == 181");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "HC_TRIAL_SPAWNER_COOLDOWN_TICKS in HostCallCodec range");
        checkEq(16, com.marrow.hostcore.HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_REQ_WIRE_BYTES, "TS req wire bytes == 16");
        checkEq(5, respBytes, "TS resp wire bytes == 5");

        byte[] req = trialSpawnerReq(0, 1, 64, 2);
        byte[] out = new byte[respBytes];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 16, out, out.length), "TS null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, null, out.length), "TS null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 15, out, out.length), "TS short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[17], 17, out, out.length), "TS long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 16, out, out.length), "TS short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 0), "TS outCap == 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, new byte[2], 5), "TS short out backing");
        out[0] = 9;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 16, out, out.length), "TS null adapter len");
        checkEq(0, out[0], "TS null adapter absent");

        check(Mc264PortBeOps.resolveTrialSpawner(null, null) == null, "TS resolve null level");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(null, null, null, 1), "TS encode null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(null, null, out, 0), "TS encode outCap 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(null, null, new byte[2], 4), "TS encode short out backing");
        out[0] = 7;
        checkEq(1, Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(null, null, out, 1), "TS encode null sl/be len");
        checkEq(0, out[0], "TS encode null sl/be absent");

        // Overflow-safe remaining-tick boundary matrix across all signed 64-bit extremes.
        long[][] cases = {
            { 0L, 0L, 0L },
            { 100L, 100L, 0L },
            { 99L, 100L, 0L },
            { Long.MIN_VALUE, 0L, 0L },
            { Long.MIN_VALUE, Long.MAX_VALUE, 0L },
            { 101L, 100L, 1L },
            { 36_100L, 100L, 36_000L },
            { Integer.MAX_VALUE, 0L, Integer.MAX_VALUE },
            { (long) Integer.MAX_VALUE + 1L, 0L, 0L },
            { Long.MAX_VALUE, 0L, 0L },
            { Long.MAX_VALUE, Long.MAX_VALUE, 0L },
            { Long.MAX_VALUE, Long.MAX_VALUE - 1L, 1L },
            { Long.MAX_VALUE, Long.MAX_VALUE - Integer.MAX_VALUE, Integer.MAX_VALUE },
            { Long.MAX_VALUE, Long.MAX_VALUE - Integer.MAX_VALUE - 1L, 0L },
            { 5L, -10L, 15L },
            { -5L, -10L, 5L },
            { -10L, -10L, 0L },
            { -11L, -10L, 0L },
            { (long) Integer.MAX_VALUE - 1L, -1L, Integer.MAX_VALUE },
            { Integer.MAX_VALUE, -1L, 0L },
            { Long.MAX_VALUE, -1L, 0L },
            { Long.MAX_VALUE, Long.MIN_VALUE, 0L },
            { 0L, Long.MIN_VALUE, 0L },
            { Long.MIN_VALUE, Long.MIN_VALUE, 0L },
            { Long.MIN_VALUE + 1L, Long.MIN_VALUE, 1L },
            { Long.MIN_VALUE + Integer.MAX_VALUE, Long.MIN_VALUE, Integer.MAX_VALUE },
            { Long.MIN_VALUE + Integer.MAX_VALUE + 1L, Long.MIN_VALUE, 0L },
        };
        for (long[] c : cases) {
            checkEq((int) c[2], Mc264PortBeOps.computeRemainingCooldownTicks(c[0], c[1]),
                "TS diff(" + c[0] + ", " + c[1] + ")");
        }

        // Bytecode audit: non-blocking, CHECK-only, reflection-free, NBT-free, config-free, mutation-free.
        try (java.io.InputStream is = Mc264PortBeOps.class.getResourceAsStream("Mc264PortBeOps.class")) {
            check(is != null, "TS Mc264PortBeOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            java.util.Set<String> forbidden = java.util.Set.of(
                "getChunk", "getChunkAt", "getUpdateTag", "store", "load", "pack", "apply",
                "activeConfig", "normalConfig", "ominousConfig", "getTargetCooldownLength",
                "getRequiredPlayerRange", "getOrCreateNextSpawnData", "getOrCreateDisplayEntity",
                "getDispensingItems", "isOminous", "setState", "markUpdated", "applyOminous",
                "removeOminous", "reset", "resetStatistics", "tickServer", "tickClient",
                "spawnMob", "ejectReward", "overrideEntityToSpawn", "overridePeacefulAndMobSpawnRule",
                "setPlayerDetector", "setChanged"
            );
            boolean sawGetChunkNow = false;
            boolean sawCheckType = false;
            boolean sawCooldownAcc = false;
            boolean sawCanSpawn = false;
            boolean sawGetState = false;
            boolean sawGetStateData = false;
            boolean sawGetGameTime = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"resolveTrialSpawner".equals(mn)
                    && !"encodeTrialSpawnerCooldownTicks".equals(mn)
                    && !"hcTrialSpawnerCooldownTicks".equals(mn)
                    && !"computeRemainingCooldownTicks".equals(mn)) {
                    continue;
                }
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "TS no reflection in " + mn + ": " + owner);
                        check(!forbidden.contains(name)
                                && !name.startsWith("saveCustom")
                                && !name.startsWith("saveWith"),
                            "TS forbidden call in " + mn + ": " + owner + "." + name);
                        if ("getChunkNow".equals(name)) sawGetChunkNow = true;
                        if ("marrow$getCooldownEndsAt".equals(name)) sawCooldownAcc = true;
                        if ("canSpawnInLevel".equals(name)) sawCanSpawn = true;
                        if ("getState".equals(name)) sawGetState = true;
                        if ("getStateData".equals(name)) sawGetStateData = true;
                        if ("getGameTime".equals(name)) sawGetGameTime = true;
                    } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                        if ("net/minecraft/world/level/chunk/LevelChunk$EntityCreationType"
                                .equals(fi.owner().asInternalName())) {
                            check("CHECK".equals(fi.name().stringValue()),
                                "TS must only use EntityCreationType.CHECK, saw " + fi.name().stringValue());
                            sawCheckType = true;
                        }
                    }
                }
            }
            check(sawGetChunkNow, "TS resolveTrialSpawner uses getChunkNow");
            check(sawCheckType, "TS resolveTrialSpawner uses EntityCreationType.CHECK");
            check(sawCooldownAcc, "TS encode uses MarrowTrialSpawnerStateDataAccess getter");
            check(sawCanSpawn && sawGetState && sawGetStateData && sawGetGameTime,
                "TS encode checks getState, getStateData, canSpawnInLevel, and getGameTime");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] TS bytecode audit failed", e);
        }
    }

    private static final class TrialSpawnerCooldownBootstrapChecks {
        private TrialSpawnerCooldownBootstrapChecks() {}

        private static final class SingleClassLoader extends ClassLoader {
            SingleClassLoader(ClassLoader parent) {
                super(parent);
            }

            Class<?> define(String binaryName, byte[] bytes) {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }

        private static final class TestStateData
            extends net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerStateData
            implements com.marrow.bridge.MarrowTrialSpawnerStateDataAccess {
            long cooldownEndsAtVal;

            @Override
            public long marrow$getCooldownEndsAt() {
                return cooldownEndsAtVal;
            }
        }

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Map<net.minecraft.core.BlockPos, BlockState> states;
            Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes;
            boolean empty;

            StubChunk() {
                super(null, null);
            }

            @Override
            public boolean isEmpty() {
                return empty;
            }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(
                net.minecraft.core.BlockPos pos,
                net.minecraft.world.level.chunk.LevelChunk.EntityCreationType type
            ) {
                check(type == net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK,
                    "TS must use EntityCreationType.CHECK");
                return bes.get(pos);
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("TS unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            StubChunkCache cache;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            net.minecraft.world.level.gamerules.GameRules rules;
            net.minecraft.world.Difficulty difficulty;
            long gameTime;
            int blockEntityChangedCalls;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public net.minecraft.world.level.gamerules.GameRules getGameRules() { return rules; }
            @Override public net.minecraft.world.Difficulty getDifficulty() { return difficulty; }
            @Override public long getGameTime() { return gameTime; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            public void blockEntityChanged(net.minecraft.core.BlockPos pos) {
                blockEntityChangedCalls++;
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("TS unexpected getChunkAt(" + pos + ")");
            }
        }

        private static final class StubServer extends net.minecraft.server.dedicated.DedicatedServer {
            net.minecraft.core.RegistryAccess.Frozen regAccess;

            StubServer() {
                super(null, null, null, null, java.util.Optional.empty(), null, null, null, null, null);
            }

            @Override
            public net.minecraft.core.RegistryAccess.Frozen registryAccess() {
                return regAccess;
            }
        }

        private static net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity makeSpawner(
            net.minecraft.core.BlockPos pos, BlockState state, TestStateData data
        ) throws Exception {
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity be =
                new net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity(pos, state);
            ContainerInUseBootstrapChecks.setField(
                be.getTrialSpawner(),
                net.minecraft.world.level.block.entity.trialspawner.TrialSpawner.class,
                "data",
                data);
            return be;
        }

        private static void checkAbsent(int len, byte[] out, String label) {
            checkEq(1, len, label + " len");
            checkEq(0, out[0], label + " absent tag");
        }

        private static void checkPresent(int len, byte[] out, int expectedTicks, String label) {
            checkEq(com.marrow.hostcore.HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_RESP_WIRE_BYTES, len, label + " len");
            checkEq(1, out[0] & 0xFF, label + " present tag");
            checkEq(expectedTicks, com.marrow.hostcore.HostCallCodec.getLe32(out, 1), label + " ticks");
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] TrialSpawnerCooldownBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            final int op = com.marrow.hostcore.HostCallCodec.HC_TRIAL_SPAWNER_COOLDOWN_TICKS;
            final int respBytes = com.marrow.hostcore.HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_RESP_WIRE_BYTES;
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(2, 64, 3);
            BlockState cooldownState = Blocks.TRIAL_SPAWNER.defaultBlockState()
                .setValue(net.minecraft.world.level.block.TrialSpawnerBlock.STATE,
                    net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState.COOLDOWN);
            BlockState ominousCooldownState = cooldownState
                .setValue(net.minecraft.world.level.block.TrialSpawnerBlock.OMINOUS, true);

            // 1. Vanilla TrialSpawnerBlock produces TrialSpawnerBlockEntity.
            check(((net.minecraft.world.level.block.TrialSpawnerBlock) Blocks.TRIAL_SPAWNER)
                    .newBlockEntity(pos, cooldownState)
                    instanceof net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity,
                "TS block creates TrialSpawnerBlockEntity");

            // 2. Real Mc264Hooks-patched 26.4.1 TrialSpawnerStateData exposes cooldownEndsAt via bridge interface.
            ClassLoader baseCl =
                net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerStateData.class.getClassLoader();
            byte[] rawBytes;
            try (java.io.InputStream in = baseCl.getResourceAsStream(
                com.marrow.hostcore.Mc264Hooks.CLS_TRIAL_SPAWNER_STATE_DATA + ".class")) {
                check(in != null, "TS TrialSpawnerStateData.class resource present");
                rawBytes = in.readAllBytes();
            }
            byte[] patchedBytes = com.marrow.hostcore.Mc264Hooks.patchClass(
                com.marrow.hostcore.Mc264Hooks.CLS_TRIAL_SPAWNER_STATE_DATA,
                rawBytes,
                true,
                com.marrow.hostcore.ClassFileHooker.resolverFor(baseCl));
            check(patchedBytes != null, "TS Mc264Hooks patches real TrialSpawnerStateData on dedicated server");
            SingleClassLoader tsLoader = new SingleClassLoader(baseCl);
            Class<?> patchedCls = tsLoader.define(
                "net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerStateData", patchedBytes);
            Object patchedData = patchedCls.getConstructor().newInstance();
            check(patchedData instanceof com.marrow.bridge.MarrowTrialSpawnerStateDataAccess,
                "TS patched TrialSpawnerStateData implements MarrowTrialSpawnerStateDataAccess");
            com.marrow.bridge.MarrowTrialSpawnerStateDataAccess acc =
                (com.marrow.bridge.MarrowTrialSpawnerStateDataAccess) patchedData;
            for (long probe : new long[] { 0L, 1L, 36_000L, 1_234_567_890_123L, Long.MAX_VALUE, Long.MIN_VALUE }) {
                ContainerInUseBootstrapChecks.setField(patchedData, patchedCls, "cooldownEndsAt", probe);
                checkEq(probe, acc.marrow$getCooldownEndsAt(), "TS patched getter returns " + probe);
            }

            // 3. Direct encodeTrialSpawnerCooldownTicks + end-to-end handleHostCall over stub ServerLevel.
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            StubLevel overworld = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
            overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;
            overworld.rules = new net.minecraft.world.level.gamerules.GameRules(
                net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS);
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWNER_BLOCKS_WORK, Boolean.TRUE, null);
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, Boolean.TRUE, null);
            overworld.difficulty = net.minecraft.world.Difficulty.NORMAL;
            overworld.gameTime = 1_000L;

            TestStateData data = new TestStateData();
            data.cooldownEndsAtVal = 37_000L;
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity tsBe =
                makeSpawner(pos, cooldownState, data);
            byte[] out = new byte[respBytes];

            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, 36_000, "TS normal cooldown");
            checkEq(37_000L, data.cooldownEndsAtVal, "TS cooldownEndsAt untouched");
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes - 1),
                "TS outCap 4 too small when present");

            // Ominous cooldown at negative coords.
            net.minecraft.core.BlockPos negPos = new net.minecraft.core.BlockPos(-1, -16, -1);
            TestStateData negData = new TestStateData();
            negData.cooldownEndsAtVal = 1_001L;
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity ominousBe =
                makeSpawner(negPos, ominousCooldownState, negData);
            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, ominousBe, out, respBytes),
                out, 1, "TS ominous cooldown 1 tick");

            // Boundary, expired, and overflow intervals through encodeTrialSpawnerCooldownTicks.
            data.cooldownEndsAtVal = 1_000L + Integer.MAX_VALUE;
            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, Integer.MAX_VALUE, "TS max i32");
            data.cooldownEndsAtVal = 1_000L + Integer.MAX_VALUE + 1L;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, 1),
                out, "TS i32.MAX + 1");
            data.cooldownEndsAtVal = 1_000L;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, 1),
                out, "TS exact expiry");
            data.cooldownEndsAtVal = 999L;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, 1),
                out, "TS past expiry");
            overworld.gameTime = -10L;
            data.cooldownEndsAtVal = 5L;
            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, 15, "TS negative now crossing zero");
            data.cooldownEndsAtVal = Long.MAX_VALUE;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, "TS negative now overflow");
            overworld.gameTime = Long.MIN_VALUE;
            data.cooldownEndsAtVal = Long.MAX_VALUE;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, "TS MIN to MAX overflow");
            data.cooldownEndsAtVal = Long.MIN_VALUE + 7L;
            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, 7, "TS near Long.MIN_VALUE");
            overworld.gameTime = 1_000L;
            data.cooldownEndsAtVal = 37_000L;

            // Every non-COOLDOWN state returns absent.
            for (net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState st
                : net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState.values()) {
                if (st == net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState.COOLDOWN) {
                    continue;
                }
                BlockState otherState = Blocks.TRIAL_SPAWNER.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.TrialSpawnerBlock.STATE, st);
                net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity otherBe =
                    makeSpawner(pos, otherState, data);
                out[0] = 9;
                checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, otherBe, out, respBytes),
                    out, "TS state " + st);
            }

            // canSpawnInLevel gates: PEACEFUL, SPAWN_MOBS=false, SPAWNER_BLOCKS_WORK=false, and override.
            overworld.difficulty = net.minecraft.world.Difficulty.PEACEFUL;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, "TS peaceful");
            overworld.difficulty = net.minecraft.world.Difficulty.HARD;
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, Boolean.FALSE, null);
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, "TS SPAWN_MOBS false");

            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity overrideBe =
                makeSpawner(pos, cooldownState, data);
            ContainerInUseBootstrapChecks.setField(
                overrideBe.getTrialSpawner(),
                net.minecraft.world.level.block.entity.trialspawner.TrialSpawner.class,
                "overridePeacefulAndMobSpawnRule",
                Boolean.TRUE);
            overworld.difficulty = net.minecraft.world.Difficulty.PEACEFUL;
            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, overrideBe, out, respBytes),
                out, 36_000, "TS override peaceful and SPAWN_MOBS");
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWNER_BLOCKS_WORK, Boolean.FALSE, null);
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, overrideBe, out, respBytes),
                out, "TS SPAWNER_BLOCKS_WORK false even with override");
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWNER_BLOCKS_WORK, Boolean.TRUE, null);
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, Boolean.TRUE, null);
            overworld.difficulty = net.minecraft.world.Difficulty.NORMAL;

            // Unpatched, null data, null spawner, and wrong BE types return absent.
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity unpatched =
                new net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity(pos, cooldownState);
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, unpatched, out, respBytes),
                out, "TS unpatched");
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity nullDataBe =
                makeSpawner(pos, cooldownState, null);
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, nullDataBe, out, respBytes),
                out, "TS null data");
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity nullSpawnerBe =
                new net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity(pos, cooldownState);
            ContainerInUseBootstrapChecks.setField(nullSpawnerBe,
                net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity.class, "trialSpawner", null);
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, nullSpawnerBe, out, respBytes),
                out, "TS null spawner");
            net.minecraft.world.level.block.entity.ChestBlockEntity chest =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, Blocks.CHEST.defaultBlockState());
            net.minecraft.world.level.block.entity.SpawnerBlockEntity mobSpawner =
                new net.minecraft.world.level.block.entity.SpawnerBlockEntity(pos, Blocks.SPAWNER.defaultBlockState());
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, chest, out, respBytes),
                out, "TS chest");
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, mobSpawner, out, respBytes),
                out, "TS mob spawner");

            // End-to-end Mc264BlockOps -> Mc264PortBeOps dispatch.
            java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("marrow-wops-ts-");
            HostCoreRuntime rt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDir, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                StubChunk chunk00 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunk00.states = new HashMap<>();
                chunk00.bes = new HashMap<>();
                chunk00.states.put(pos, cooldownState);
                chunk00.bes.put(pos, tsBe);

                net.minecraft.core.BlockPos stonePos = new net.minecraft.core.BlockPos(3, 64, 3);
                chunk00.states.put(stonePos, Blocks.STONE.defaultBlockState());
                net.minecraft.core.BlockPos chestPos = new net.minecraft.core.BlockPos(4, 64, 3);
                chunk00.states.put(chestPos, Blocks.CHEST.defaultBlockState());
                chunk00.bes.put(chestPos, chest);
                net.minecraft.core.BlockPos spawnerPos = new net.minecraft.core.BlockPos(5, 64, 3);
                chunk00.states.put(spawnerPos, Blocks.SPAWNER.defaultBlockState());
                chunk00.bes.put(spawnerPos, mobSpawner);
                net.minecraft.core.BlockPos remPos = new net.minecraft.core.BlockPos(6, 64, 3);
                net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity remBe =
                    makeSpawner(remPos, cooldownState, data);
                remBe.setRemoved();
                chunk00.states.put(remPos, cooldownState);
                chunk00.bes.put(remPos, remBe);
                net.minecraft.core.BlockPos unpatchedPos = new net.minecraft.core.BlockPos(7, 64, 3);
                chunk00.states.put(unpatchedPos, cooldownState);
                chunk00.bes.put(unpatchedPos, unpatched);
                net.minecraft.core.BlockPos activePos = new net.minecraft.core.BlockPos(8, 64, 3);
                BlockState activeState = Blocks.TRIAL_SPAWNER.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.TrialSpawnerBlock.STATE,
                        net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState.ACTIVE);
                chunk00.states.put(activePos, activeState);
                chunk00.bes.put(activePos, makeSpawner(activePos, activeState, data));

                StubChunk chunkNeg = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunkNeg.states = new HashMap<>();
                chunkNeg.bes = new HashMap<>();
                chunkNeg.states.put(negPos, ominousCooldownState);
                chunkNeg.bes.put(negPos, ominousBe);

                StubChunk emptyChunk = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                emptyChunk.states = new HashMap<>();
                emptyChunk.bes = new HashMap<>();
                emptyChunk.empty = true;

                StubChunkCache cache = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(-1, -1), chunkNeg);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), emptyChunk);
                overworld.cache = cache;

                byte[] reqNormal = trialSpawnerReq(0, 2, 64, 3);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    out, "TS null server");

                StubServer srv = ContainerInUseBootstrapChecks.alloc(unsafe, StubServer.class);
                srv.regAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "levels", Map.of(net.minecraft.world.level.Level.OVERWORLD, overworld));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-ts-other-thread"));
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "server", srv);

                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    out, "TS off-thread");

                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                int changedBefore = overworld.blockEntityChangedCalls;
                checkPresent(Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    out, 36_000, "TS e2e normal");
                checkPresent(Mc264BlockOps.handleHostCall(ad, op, trialSpawnerReq(0, -1, -16, -1), 16, out, respBytes),
                    out, 1, "TS e2e negative coords");
                checkEq(changedBefore, overworld.blockEntityChangedCalls, "TS read never marks BE changed");

                int[][] absentCoords = {
                    { 0, 0, 64, 0 },           // air
                    { 0, 3, 64, 3 },           // stone
                    { 0, 4, 64, 3 },           // chest
                    { 0, 5, 64, 3 },           // regular mob spawner
                    { 0, 6, 64, 3 },           // removed trial spawner
                    { 0, 7, 64, 3 },           // unpatched trial spawner
                    { 0, 8, 64, 3 },           // ACTIVE trial spawner
                    { 0, 32, 64, 0 },          // empty chunk (2, 0)
                    { 0, 160, 64, 160 },       // unloaded chunk (10, 10)
                    { 0, 2, -65, 3 },          // below minY
                    { 0, 2, 320, 3 },          // at/above maxY
                    { 0, 30_000_001, 64, 3 },  // out-of-bounds X
                    { 0, 2, 64, -30_000_001 }, // out-of-bounds Z
                    { -1, 2, 64, 3 },          // unregistered nether
                    { 999, 2, 64, 3 },         // unknown dim
                };
                for (int[] c : absentCoords) {
                    out[0] = 9;
                    checkAbsent(Mc264BlockOps.handleHostCall(ad, op,
                            trialSpawnerReq(c[0], c[1], c[2], c[3]), 16, out, respBytes),
                        out, "TS absent (" + c[0] + "," + c[1] + "," + c[2] + "," + c[3] + ")");
                }

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", true);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    out, "TS stopping");

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", false);
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopped", true);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    out, "TS stopped");
            } finally {
                rt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpDir);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264WorldOpsTest.class.getClassLoader();
        String[] req = {
            "org/slf4j/LoggerFactory.class",
            "com/mojang/logging/LogUtils.class",
            "org/apache/logging/log4j/LogManager.class",
            "org/apache/commons/lang3/StringUtils.class",
            "com/mojang/authlib/GameProfile.class"
        };
        for (String res : req) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static byte[] encodeActPayload(int kind, int id, int flags, int crust,
                                           boolean extended, long only, long never, long drops) {
        int len = extended ? HostAbi.CMD_ACT_TAGGED_BYTES : HostAbi.CMD_ACT_BYTES;
        byte[] raw = new byte[len];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(7); // player_id
        bb.putInt(kind);
        bb.putInt(id);
        bb.putDouble(1.0).putDouble(64.0).putDouble(-2.0);
        bb.putFloat(0.0f).putFloat(1.0f).putFloat(0.0f);
        bb.putFloat(4.0f).putFloat(10.0f).putFloat(2.0f).putFloat(0.12f);
        bb.putFloat(0.0f).putFloat(0.0f).putFloat(0.0f).putFloat(0.0f);
        bb.putInt(0).putInt(flags).putInt(crust).putInt(3);
        if (extended) {
            bb.putLong(only).putLong(never).putLong(drops);
        }
        return raw;
    }

    private static void runDigTagPureChecks() {
        // Refusal enum ordinals match packages/sdk/act.blood (0..7 unchanged, UNKNOWN_TAG == 8).
        checkEq(0, WorldActs.No.NONE.ordinal(), "No.NONE == 0");
        checkEq(1, WorldActs.No.DEAD.ordinal(), "No.DEAD == 1");
        checkEq(2, WorldActs.No.TOO_FAR.ordinal(), "No.TOO_FAR == 2");
        checkEq(3, WorldActs.No.PROTECTED.ordinal(), "No.PROTECTED == 3");
        checkEq(4, WorldActs.No.BUSY.ordinal(), "No.BUSY == 4");
        checkEq(5, WorldActs.No.NOT_ALONE.ordinal(), "No.NOT_ALONE == 5");
        checkEq(6, WorldActs.No.MISSING.ordinal(), "No.MISSING == 6");
        checkEq(7, WorldActs.No.NO_ROOM.ordinal(), "No.NO_ROOM == 7");
        checkEq(8, WorldActs.No.UNKNOWN_TAG.ordinal(), "No.UNKNOWN_TAG == 8");

        // Payload length checks: normal accepts 96/120, cancel accepts only 96.
        check(WorldActs.isValidPayloadLength(0, 96), "normal 96 B valid");
        check(WorldActs.isValidPayloadLength(1, 120), "normal 120 B valid");
        check(!WorldActs.isValidPayloadLength(0, 95), "normal 95 B invalid");
        check(!WorldActs.isValidPayloadLength(0, 97), "normal 97 B invalid");
        check(!WorldActs.isValidPayloadLength(0, 119), "normal 119 B invalid");
        check(!WorldActs.isValidPayloadLength(0, 121), "normal 121 B invalid");
        check(WorldActs.isValidPayloadLength(WorldActs.FLAG_CANCEL, 96), "cancel 96 B valid");
        check(!WorldActs.isValidPayloadLength(WorldActs.FLAG_CANCEL, 120), "cancel 120 B invalid");

        // Default-zero resolveDigTags does not touch the registry; null registry fails closed on non-zero.
        check(WorldActs.resolveDigTags(null, 0L, 0L, 0L) == Digging.TagFilter.NONE, "all-zero -> NONE");
        check(WorldActs.resolveDigTags(null, 1L, 0L, 0L) == null, "null reg + only -> null");
        check(WorldActs.resolveDigTags(null, 0L, 1L, 0L) == null, "null reg + never -> null");
        check(WorldActs.resolveDigTags(null, 0L, 0L, 1L) == null, "null reg + drops -> null");

        // Legacy 96 B vs tagged 120 B Act.read (including NaN-like and high-bit-set u64 hashes).
        byte[] legacy = encodeActPayload(2, 5, 2, 1, false, 0L, 0L, 0L);
        ByteBuffer lbuf = ByteBuffer.wrap(legacy).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(7, lbuf.getInt(), "legacy player_id");
        WorldActs.Act la = WorldActs.Act.read(lbuf);
        check(la.isValid() && !la.extended(), "legacy dig valid and not extended");
        check(la.only() == 0L && la.never() == 0L && la.drops() == 0L, "legacy dig tags are 0");

        long hOnly = Xxh64.hash("minecraft:base_stone_overworld");
        long hNever = 0x7FF8_0000_0000_0001L;
        long hDrops = 0xFFFF_FFFF_FFFF_FFFFL;
        byte[] tagged = encodeActPayload(2, 6, 2, 1, true, hOnly, hNever, hDrops);
        ByteBuffer tbuf = ByteBuffer.wrap(tagged).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(7, tbuf.getInt(), "tagged player_id");
        WorldActs.Act ta = WorldActs.Act.read(tbuf);
        check(ta.isValid() && ta.extended(), "tagged dig valid and extended");
        checkEq(hOnly, ta.only(), "tagged only preserved");
        checkEq(hNever, ta.never(), "tagged never (NaN bits) preserved");
        checkEq(hDrops, ta.drops(), "tagged drops (all-ones) preserved");

        // Extended 120 B non-dig is rejected even when trailing 24 bytes are zero.
        byte[] badBolt = encodeActPayload(3, 0, 0, 0, true, 0L, 0L, 0L);
        ByteBuffer bbuf = ByteBuffer.wrap(badBolt).order(ByteOrder.LITTLE_ENDIAN);
        bbuf.getInt();
        check(!WorldActs.Act.read(bbuf).isValid(), "extended non-dig rejected");

        // Extended 120 B dig with all-zero tags is valid and equivalent to untagged.
        byte[] zeroExt = encodeActPayload(2, 8, 0, 0, true, 0L, 0L, 0L);
        ByteBuffer zbuf = ByteBuffer.wrap(zeroExt).order(ByteOrder.LITTLE_ENDIAN);
        zbuf.getInt();
        WorldActs.Act za = WorldActs.Act.read(zbuf);
        check(za.isValid() && za.only() == 0L && za.never() == 0L && za.drops() == 0L, "zero-ext dig valid");

        // TagFilter boolean matrix (default, only, never, only+never).
        check(Digging.TagFilter.allows(false, false, false), "no filter allows");
        check(!Digging.TagFilter.allows(false, false, true), "never excludes");
        check(Digging.TagFilter.allows(true, true, false), "only allows member");
        check(!Digging.TagFilter.allows(true, false, false), "only excludes non-member");
        check(!Digging.TagFilter.allows(true, true, true), "only+never: never wins");
        check(!Digging.TagFilter.allows(true, false, true), "only+never: outside and in never");

        // TagFilter dropMode and dropsDependent matrix.
        checkEq(Digging.DROP_NONE, Digging.TagFilter.dropMode(false, 3, true, true), "gamerule off -> none");
        checkEq(Digging.DROP_NONE, Digging.TagFilter.dropMode(true, 0, true, false), "no flags/tag -> none");
        checkEq(Digging.DROP_PRIORITY, Digging.TagFilter.dropMode(true, 0, false, true), "drops tag alone -> priority");
        checkEq(Digging.DROP_OTHER, Digging.TagFilter.dropMode(true, 2, true, false), "DIG_ORES ore -> other");
        checkEq(Digging.DROP_NONE, Digging.TagFilter.dropMode(true, 2, false, false), "DIG_ORES non-ore -> none");
        checkEq(Digging.DROP_PRIORITY, Digging.TagFilter.dropMode(true, 2, true, true), "DIG_ORES + drops -> priority");
        checkEq(Digging.DROP_PRIORITY, Digging.TagFilter.dropMode(true, 1, false, true), "DIG_DROPS + drops -> priority");
        checkEq(Digging.DROP_OTHER, Digging.TagFilter.dropMode(true, 1, false, false), "DIG_DROPS untagged -> other");
        check(!Digging.TagFilter.dropsDependent(true, false), "dependent untagged does not drop");
        check(Digging.TagFilter.dropsDependent(true, true), "dependent in drops tag drops");
        check(!Digging.TagFilter.dropsDependent(false, true), "dependent respects gamerule");

        // DropBag: drops-tagged items come first under the 48-stack cap, even if met after 50 stacks of stone.
        Digging.DropBag<String> bag = new Digging.DropBag<>();
        bag.add("cobblestone", 50 * 64, false);
        bag.add("oak_door", 2, true);
        bag.add("torch", 100, true); // 2 stacks of 64 + 36
        List<String> emitted = new ArrayList<>();
        int count = bag.emit(Digging.MOST_STACKS, k -> "oak_door".equals(k) ? 1 : 64,
            (k, n) -> emitted.add(k + ":" + n));
        checkEq(Digging.MOST_STACKS, count, "DropBag caps at 48 stacks");
        check("oak_door:1".equals(emitted.get(0)) && "oak_door:1".equals(emitted.get(1)),
            "DropBag emits prioritized doors first");
        check("torch:64".equals(emitted.get(2)) && "torch:36".equals(emitted.get(3)),
            "DropBag emits prioritized torches before stone");
        check("cobblestone:64".equals(emitted.get(4)) && "cobblestone:64".equals(emitted.get(47)),
            "DropBag fills remaining 44 stacks with cobblestone");

        // DropBag: 96 untagged kinds cannot crowd out a prioritized drops-tagged kind.
        bag.clear();
        check(bag.isEmpty(), "DropBag clear empties both buckets");
        for (int i = 0; i < Digging.MOST_KINDS + 10; i++) {
            bag.add("junk_" + i, 1, false);
        }
        bag.add("oak_door", 3, true);
        emitted.clear();
        int c2 = bag.emit(Digging.MOST_STACKS, k -> 64, (k, n) -> emitted.add(k + ":" + n));
        checkEq(Digging.MOST_STACKS, c2, "DropBag full bucket caps at 48");
        check("oak_door:3".equals(emitted.get(0)), "prioritized kind survives 96+ junk kinds");
        check("junk_0:1".equals(emitted.get(1)), "other bucket preserves encounter order");

        // DropBag: legacy parity when nothing is prioritized, plus per-item saturation.
        bag.clear();
        bag.add("a", Integer.MAX_VALUE, false);
        bag.add("a", Integer.MAX_VALUE, false);
        bag.add("b", 1, false);
        emitted.clear();
        int c3 = bag.emit(100, k -> 64, (k, n) -> emitted.add(k + ":" + n));
        checkEq(Digging.MOST_STACKS + 1, c3, "per-item count saturates at MOST_DROPS_PER_ITEM");
        check("b:1".equals(emitted.get(Digging.MOST_STACKS)), "second item follows saturated first");
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads Bootstrap or Blocks. */
    private static final class DigBootstrapChecks {
        private DigBootstrapChecks() {}

        static void run() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            // Cross-check parseDifficultySetId and 26.4.1 LevelSettings.DifficultySettings.CODEC
            // against every real vanilla Difficulty enum constant.
            for (net.minecraft.world.Difficulty d : net.minecraft.world.Difficulty.values()) {
                checkEq(d.getId(), Mc264WorldOps.parseDifficultySetId("/difficulty " + d.getSerializedName()),
                    "vanilla Difficulty id matches " + d.getSerializedName());
                CompoundTag ds = new CompoundTag();
                ds.putString("difficulty", d.getSerializedName());
                ds.putBoolean("hardcore", false);
                ds.putBoolean("locked", false);
                net.minecraft.world.level.LevelSettings.DifficultySettings parsed =
                    net.minecraft.world.level.LevelSettings.DifficultySettings.CODEC
                        .parse(net.minecraft.nbt.NbtOps.INSTANCE, ds)
                        .getOrThrow();
                check(parsed.difficulty() == d && !parsed.hardcore() && !parsed.locked(),
                    "DifficultySettings.CODEC roundtrip " + d.getSerializedName());
            }

            // Unbound MappedRegistry fails closed with null.
            MappedRegistry<Block> unbound = new MappedRegistry<>(Registries.BLOCK, Lifecycle.stable());
            check(WorldActs.resolveDigTags(unbound, Xxh64.hash("arcana:natural"), 0L, 0L) == null,
                "unbound registry fails closed");

            TagKey<Block> natural = TagKey.create(Registries.BLOCK, Identifier.parse("arcana:natural"));
            TagKey<Block> kept = TagKey.create(Registries.BLOCK, Identifier.parse("arcana:kept"));
            TagKey<Block> loot = TagKey.create(Registries.BLOCK, Identifier.parse("arcana:loot"));
            TagKey<Block> empty = TagKey.create(Registries.BLOCK, Identifier.parse("arcana:empty"));

            Holder<Block> stone = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.STONE);
            Holder<Block> sand = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.SAND);
            Holder<Block> ironOre = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.IRON_ORE);
            Holder<Block> planks = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.OAK_PLANKS);
            Holder<Block> door = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.OAK_DOOR);
            Holder<Block> torch = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.TORCH);
            Holder<Block> water = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.WATER);

            BuiltInRegistries.BLOCK.prepareTagReload(new TagLoader.LoadResult<>(
                Registries.BLOCK,
                Map.of(
                    natural, List.of(stone, sand, ironOre, torch, door),
                    kept, List.of(planks, torch, sand, water),
                    loot, List.of(door, torch),
                    empty, List.of()
                )
            )).apply();

            long hNatural = Xxh64.hash("arcana:natural");
            long hKept = Xxh64.hash("arcana:kept");
            long hLoot = Xxh64.hash("arcana:loot");
            long hEmpty = Xxh64.hash("arcana:empty");
            long hMissing = Xxh64.hash("arcana:typo_missing");
            long hWithHash = Xxh64.hash("#arcana:natural");

            // Exact hash parity with Mc264BlockOps.collectRegistryTags (backs Data.entry_tags / tag_name).
            Map<Long, String> names = new HashMap<>();
            Map<Long, long[]> collected = Mc264BlockOps.collectRegistryTags(BuiltInRegistries.BLOCK, names);
            check(collected.containsKey(hNatural) && "arcana:natural".equals(names.get(hNatural)),
                "hash matches collectRegistryTags for arcana:natural");
            check(collected.containsKey(hEmpty) && collected.get(hEmpty).length == 0,
                "empty tag present in collectRegistryTags");

            // Unknown tag in any of only / never / drops fails closed (returns null -> No.UNKNOWN_TAG).
            check(WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hMissing, 0L, 0L) == null, "unknown only -> null");
            check(WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, 0L, hMissing, 0L) == null, "unknown never -> null");
            check(WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, 0L, 0L, hMissing) == null, "unknown drops -> null");
            check(WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hNatural, hKept, hMissing) == null,
                "valid only+never with unknown drops -> null");
            check(WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hWithHash, 0L, 0L) == null,
                "leading '#' tag hash is not matched");

            // Known empty tag is accepted (not refused) and matches nothing.
            Digging.TagFilter emptyOnly = WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hEmpty, 0L, 0L);
            check(emptyOnly != null && !emptyOnly.allows(Blocks.STONE), "empty only allows nothing");
            Digging.TagFilter emptyNever = WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, 0L, hEmpty, 0L);
            check(emptyNever != null && emptyNever.allows(Blocks.STONE), "empty never allows stone");

            // Same tag in both only and never matches nothing (never wins).
            Digging.TagFilter same = WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hNatural, hNatural, 0L);
            check(same != null && !same.allows(Blocks.STONE), "only == never allows nothing");

            // Combined only + never + drops on real BlockStates (shared by dig, crust, fling, dependent, cone).
            Digging.TagFilter f = WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hNatural, hKept, hLoot);
            check(f != null, "valid only+never+drops resolves");
            BlockState stoneSt = Blocks.STONE.defaultBlockState();
            BlockState planksSt = Blocks.OAK_PLANKS.defaultBlockState();
            BlockState torchSt = Blocks.TORCH.defaultBlockState();
            BlockState doorSt = Blocks.OAK_DOOR.defaultBlockState();
            BlockState sandSt = Blocks.SAND.defaultBlockState();
            BlockState oreSt = Blocks.IRON_ORE.defaultBlockState();
            BlockState waterSt = Blocks.WATER.defaultBlockState();
            BlockState chestSt = Blocks.CHEST.defaultBlockState();
            BlockState furnaceSt = Blocks.FURNACE.defaultBlockState();
            BlockState bedrockSt = Blocks.BEDROCK.defaultBlockState();

            check(Digging.givesState(stoneSt, f, 10.0f, 1.5f), "stone allowed (in only, not in never)");
            check(Digging.givesState(doorSt, f, 10.0f, 3.0f), "door allowed (in only, not in never)");
            check(Digging.givesState(oreSt, f, 10.0f, 3.0f), "iron ore allowed");
            check(!Digging.givesState(planksSt, f, 10.0f, 2.0f), "planks spared (outside only and in never)");
            check(!Digging.givesState(torchSt, f, 10.0f, 0.0f), "torch spared (in only AND never)");
            check(!Digging.givesState(sandSt, f, 10.0f, 0.5f), "sand spared (in only AND never)");
            check(!Digging.canScheduleFall(sandSt, f), "protected sand not scheduled to fall");
            check(Digging.canScheduleFall(sandSt, Digging.TagFilter.NONE), "unfiltered sand may fall");
            check(!Digging.givesState(waterSt, f, 50.0f, 100.0f), "protected water spared even at force 50");
            check(Digging.givesState(waterSt, Digging.TagFilter.NONE, 50.0f, 100.0f), "unfiltered water dug at force 50");
            check(!Digging.givesState(chestSt, Digging.TagFilter.NONE, 100.0f, 2.5f), "chest (BE) always spared");
            check(!Digging.givesState(furnaceSt, Digging.TagFilter.NONE, 100.0f, 3.5f), "furnace (BE) always spared");
            check(!Digging.givesState(bedrockSt, Digging.TagFilter.NONE, 1200.0f, -1.0f), "bedrock always spared");

            // drops alone vs drops + DIG_ORES with real Digging.isOre.
            check(Digging.isOre(oreSt) && !Digging.isOre(stoneSt) && !Digging.isOre(doorSt), "isOre classification");
            checkEq(Digging.DROP_PRIORITY,
                Digging.TagFilter.dropMode(true, 0, Digging.isOre(doorSt), f.dropsTagged(Blocks.OAK_DOOR)),
                "door drops with priority from drops tag alone");
            checkEq(Digging.DROP_NONE,
                Digging.TagFilter.dropMode(true, 0, Digging.isOre(oreSt), f.dropsTagged(Blocks.IRON_ORE)),
                "ore does not drop with drops tag alone");
            checkEq(Digging.DROP_OTHER,
                Digging.TagFilter.dropMode(true, 2, Digging.isOre(oreSt), f.dropsTagged(Blocks.IRON_ORE)),
                "ore drops alongside drops tag when DIG_ORES is set");
            checkEq(Digging.DROP_NONE,
                Digging.TagFilter.dropMode(true, 2, Digging.isOre(stoneSt), f.dropsTagged(Blocks.STONE)),
                "stone does not drop under drops + DIG_ORES");
            check(Digging.TagFilter.dropsDependent(true, f.dropsTagged(Blocks.OAK_DOOR)),
                "detached door in drops tag drops");
            check(!Digging.TagFilter.dropsDependent(true, f.dropsTagged(Blocks.STONE)),
                "detached block outside drops tag does not drop");
        }
    }

    private static boolean hasRuntimeLogging() {
        try {
            Class.forName("com.mojang.logging.LogUtils");
            Class.forName("org.slf4j.LoggerFactory");
            Class.forName("com.mojang.authlib.properties.Property");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void runNbtChecks(String deep33) {
        byte[] empty = new byte[0];
        CompoundTag ec = Mc264WorldOps.parseBoundedSnbt(empty, 0, 0);
        check(ec != null && ec.isEmpty(), "empty snbt -> empty compound");
        byte[] okSnbt = "{foo:1,bar:[2,3],s:\"hi\"}".getBytes(StandardCharsets.UTF_8);
        CompoundTag okTag = Mc264WorldOps.parseBoundedSnbt(okSnbt, 0, okSnbt.length);
        check(okTag != null && okTag.contains("foo") && okTag.contains("bar"), "valid snbt parsed");
        byte[] badDepth = deep33.getBytes(StandardCharsets.UTF_8);
        check(Mc264WorldOps.parseBoundedSnbt(badDepth, 0, badDepth.length) == null, "deep33 parse rejected");
        byte[] huge = new byte[PlayerOpsCodec.SNBT_MAX_BYTES + 1];
        check(Mc264WorldOps.parseBoundedSnbt(huge, 0, huge.length) == null, "oversized snbt rejected");
        byte[] syntaxErr = "{foo:}".getBytes(StandardCharsets.UTF_8);
        check(Mc264WorldOps.parseBoundedSnbt(syntaxErr, 0, syntaxErr.length) == null, "syntax error rejected");

        CompoundTag bigArr = new CompoundTag();
        bigArr.put("x", new IntArrayTag(new int[100_000]));
        check(!Mc264WorldOps.checkTagBudget(bigArr, 32, 2048, 262_144), "big int array exceeds byte budget");
        ListTag many = new ListTag();
        for (int i = 0; i < 10; i++) {
            many.add(new CompoundTag());
        }
        check(!Mc264WorldOps.checkTagBudget(many, 32, 5, 262_144), "node cap enforced");
        check(Mc264WorldOps.checkTagBudget(many, 32, 11, 262_144), "node cap exact pass");

        CompoundTag wrap = new CompoundTag();
        wrap.putString("marrow:mcp1", "x");
        check(Mc264WorldOps.containsMarrowWrapperKey(wrap), "reject marrow:mcp1");
        CompoundTag patchBad = new CompoundTag();
        patchBad.put("minecraft:custom_data", wrap);
        check(!Mc264WorldOps.validateComponentPatchTag(patchBad), "reject patch with marrow:mcp1");
        CompoundTag bed = new CompoundTag();
        bed.putString("id", "minecraft:command_block");
        CompoundTag patchBed = new CompoundTag();
        patchBed.put("minecraft:block_entity_data", bed);
        check(!Mc264WorldOps.validateComponentPatchTag(patchBed), "reject patch with command_block BE");
        CompoundTag patchOk = new CompoundTag();
        CompoundTag cdOk = new CompoundTag();
        cdOk.putString("marrow_other_mcp1", "ok");
        patchOk.put("minecraft:custom_data", cdOk);
        check(Mc264WorldOps.validateComponentPatchTag(patchOk), "allow non-reserved custom_data key");

        // Issue #907: entity SNBT parser accepts 0..=64 KiB (with 4x node/byte budget) and rejects > 64 KiB.
        CompoundTag eEmpty = Mc264WorldOps.parseBoundedEntitySnbt(empty, 0, 0);
        check(eEmpty != null && eEmpty.isEmpty(), "entity empty snbt -> empty compound");
        for (int len : new int[] { 1024, 16_384, 16_385, 32_768, CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES }) {
            byte[] snbt = makeAsciiSnbt(len);
            CompoundTag parsed = Mc264WorldOps.parseBoundedEntitySnbt(snbt, 0, snbt.length);
            check(parsed != null, "entity snbt parsed len=" + len);
            checkEq(len - 6, parsed.getStringOr("a", "").length(), "entity snbt payload len=" + len);
        }
        byte[] snbt16kPlus = makeAsciiSnbt(PlayerOpsCodec.SNBT_MAX_BYTES + 1);
        check(Mc264WorldOps.parseBoundedSnbt(snbt16kPlus, 0, snbt16kPlus.length) == null,
            "component parseBoundedSnbt still rejects 16 KiB + 1");
        byte[] snbt64kPlus = makeAsciiSnbt(CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES + 1);
        check(Mc264WorldOps.parseBoundedEntitySnbt(snbt64kPlus, 0, snbt64kPlus.length) == null,
            "entity snbt rejects 64 KiB + 1");

        // Multi-byte UTF-8: cap is enforced on UTF-8 bytes, not UTF-16 char count.
        // 6 + 21843 * 3 + 1 = 65536 UTF-8 bytes; +1 byte = 65537 UTF-8 bytes.
        String cjkPad = "\u5251".repeat(21_843);
        byte[] utf8Exact = ("{a:\"" + cjkPad + "x\"}").getBytes(StandardCharsets.UTF_8);
        checkEq(65_536, utf8Exact.length, "utf8Exact is 65536 bytes");
        check(Mc264WorldOps.parseBoundedEntitySnbt(utf8Exact, 0, utf8Exact.length) != null,
            "entity snbt accepts exact 64 KiB multi-byte UTF-8");
        byte[] utf8Over = ("{a:\"" + cjkPad + "xx\"}").getBytes(StandardCharsets.UTF_8);
        checkEq(65_537, utf8Over.length, "utf8Over is 65537 bytes");
        check(Mc264WorldOps.parseBoundedEntitySnbt(utf8Over, 0, utf8Over.length) == null,
            "entity snbt rejects 64 KiB + 1 multi-byte UTF-8");

        // Malformed 32 KiB, invalid UTF-8, and depth 33 rejected; depth 32 accepted.
        byte[] bad32k = makeAsciiSnbt(32_768);
        bad32k[bad32k.length - 2] = 'x';
        check(Mc264WorldOps.parseBoundedEntitySnbt(bad32k, 0, bad32k.length) == null,
            "entity snbt rejects malformed 32 KiB");
        byte[] badUtf8 = makeAsciiSnbt(32_768);
        badUtf8[100] = (byte) 0xFF;
        check(Mc264WorldOps.parseBoundedEntitySnbt(badUtf8, 0, badUtf8.length) == null,
            "entity snbt rejects invalid UTF-8 in 32 KiB");
        String deep32 = "{a:".repeat(31) + "{}" + "}".repeat(31);
        byte[] deep32Bytes = deep32.getBytes(StandardCharsets.UTF_8);
        check(Mc264WorldOps.parseBoundedEntitySnbt(deep32Bytes, 0, deep32Bytes.length) != null,
            "entity snbt accepts depth 32");
        check(Mc264WorldOps.parseBoundedEntitySnbt(badDepth, 0, badDepth.length) == null,
            "entity snbt rejects depth 33");

        // Realistic multi-node inventory-style snapshot (> 2048 nodes, <= 8192 nodes, ~35 KiB).
        StringBuilder inv = new StringBuilder(40_000);
        inv.append("{Items:[");
        for (int i = 0; i < 700; i++) {
            if (i > 0) inv.append(',');
            inv.append("{slot:").append(i).append(",item:{id:\"minecraft:cobblestone\",count:64}}");
        }
        inv.append("]}");
        byte[] invBytes = inv.toString().getBytes(StandardCharsets.UTF_8);
        check(invBytes.length > PlayerOpsCodec.SNBT_MAX_BYTES
            && invBytes.length <= CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES,
            "inventory snbt in 16..64 KiB range: " + invBytes.length);
        CompoundTag invTag = Mc264WorldOps.parseBoundedEntitySnbt(invBytes, 0, invBytes.length);
        check(invTag != null, "entity snbt accepts 3502-node inventory snapshot");
        check(!Mc264WorldOps.checkTagBudget(invTag, 32, PlayerOpsCodec.SNBT_MAX_NODES, 262_144),
            "inventory snapshot exceeds legacy 2048-node cap");

        // Node cap (> 8192 total nodes: root compound + list + 8191 ints = 8193) and 1 MiB parsed-byte cap.
        StringBuilder tooMany = new StringBuilder(20_000);
        tooMany.append("{l:[");
        for (int i = 0; i < PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES - 1; i++) {
            if (i > 0) tooMany.append(',');
            tooMany.append('0');
        }
        tooMany.append("]}");
        byte[] tooManyBytes = tooMany.toString().getBytes(StandardCharsets.UTF_8);
        check(tooManyBytes.length <= CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES, "tooMany fits in 64 KiB");
        check(Mc264WorldOps.parseBoundedEntitySnbt(tooManyBytes, 0, tooManyBytes.length) == null,
            "entity snbt rejects 8193 nodes");
        StringBuilder compTooMany = new StringBuilder(8_000);
        compTooMany.append("{l:[");
        for (int i = 0; i < PlayerOpsCodec.SNBT_MAX_NODES - 1; i++) {
            if (i > 0) compTooMany.append(',');
            compTooMany.append('0');
        }
        compTooMany.append("]}");
        byte[] compTooManyBytes = compTooMany.toString().getBytes(StandardCharsets.UTF_8);
        check(Mc264WorldOps.parseBoundedSnbt(compTooManyBytes, 0, compTooManyBytes.length) == null,
            "component snbt still rejects 2049 nodes");
        CompoundTag hugeArr = new CompoundTag();
        hugeArr.put("x", new IntArrayTag(new int[300_000]));
        check(!Mc264WorldOps.checkTagBudget(hugeArr, 32, PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES, 1_048_576),
            "entity parsed-byte 1 MiB budget enforced");

        // sanitizeEntityTag on a 32 KiB compound: forces id, strips UUID/Pos, rejects forbidden/excess passengers.
        byte[] s32 = makeAsciiSnbt(32_768);
        CompoundTag clean32 = Mc264WorldOps.parseBoundedEntitySnbt(s32, 0, s32.length);
        clean32.putString("id", "minecraft:player");
        clean32.putIntArray("UUID", new int[] { 1, 2, 3, 4 });
        clean32.put("Pos", new ListTag());
        check(Mc264WorldOps.sanitizeEntityTag(clean32, "minecraft:villager", new int[] { 1 }, 0),
            "sanitize 32 KiB villager ok");
        check("minecraft:villager".equals(clean32.getStringOr("id", "")), "sanitize forces root id");
        check(!clean32.contains("UUID") && !clean32.contains("Pos"), "sanitize strips UUID and Pos");
        for (String forbidden : new String[] {
            "minecraft:player", "player", "minecraft:command_block_minecart", "minecraft:spawner_minecart", ""
        }) {
            CompoundTag root = Mc264WorldOps.parseBoundedEntitySnbt(s32, 0, s32.length);
            ListTag pass = new ListTag();
            CompoundTag p = new CompoundTag();
            p.putString("id", forbidden);
            pass.add(p);
            root.put("Passengers", pass);
            check(!Mc264WorldOps.sanitizeEntityTag(root, "minecraft:donkey", new int[] { 1 }, 0),
                "sanitize rejects forbidden passenger: " + forbidden);
        }
        CompoundTag badPassType = new CompoundTag();
        badPassType.putString("Passengers", "nope");
        check(!Mc264WorldOps.sanitizeEntityTag(badPassType, "minecraft:donkey", new int[] { 1 }, 0),
            "sanitize rejects non-list Passengers");
        CompoundTag badPassElem = new CompoundTag();
        ListTag nonComp = new ListTag();
        nonComp.add(new IntArrayTag(new int[] { 1 }));
        badPassElem.put("Passengers", nonComp);
        check(!Mc264WorldOps.sanitizeEntityTag(badPassElem, "minecraft:donkey", new int[] { 1 }, 0),
            "sanitize rejects non-compound passenger");
        CompoundTag overPass = new CompoundTag();
        ListTag onePass = new ListTag();
        CompoundTag zPass = new CompoundTag();
        zPass.putString("id", "minecraft:zombie");
        onePass.add(zPass);
        overPass.put("Passengers", onePass);
        check(!Mc264WorldOps.sanitizeEntityTag(
            overPass, "minecraft:donkey", new int[] { PlayerOpsCodec.SNBT_MAX_PASSENGERS_TOTAL }, 0),
            "sanitize rejects total entities > SNBT_MAX_PASSENGERS_TOTAL");
    }

    private static byte[] makeAsciiSnbt(int totalLen) {
        byte[] b = new byte[totalLen];
        java.util.Arrays.fill(b, (byte) 'x');
        b[0] = '{';
        b[1] = 'a';
        b[2] = ':';
        b[3] = '"';
        b[totalLen - 2] = '"';
        b[totalLen - 1] = '}';
        return b;
    }

    private static byte[] makeSyncSpawnReq(int snbtLen, long typeHash, double x, double y, double z) {
        int hdr = PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES;
        byte[] req = new byte[hdr + snbtLen];
        PlayerOpsCodec.putLe32(req, 0, 0);
        PlayerOpsCodec.putLe32(req, 4, snbtLen);
        PlayerOpsCodec.putLe64(req, 8, Double.doubleToRawLongBits(x));
        PlayerOpsCodec.putLe64(req, 16, Double.doubleToRawLongBits(y));
        PlayerOpsCodec.putLe64(req, 24, Double.doubleToRawLongBits(z));
        PlayerOpsCodec.putLe64(req, 32, typeHash);
        if (snbtLen >= 6) {
            byte[] snbt = makeAsciiSnbt(snbtLen);
            System.arraycopy(snbt, 0, req, hdr, snbtLen);
        }
        return req;
    }

    private static void testSyncSpawnEntityNbtPure() {
        int op = PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT;
        checkEq(32, op, "SYNC_OP_SPAWN_ENTITY_NBT == 32");
        checkEq(40, PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES, "sync spawn hdr == 40");
        checkEq(8, PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES, "sync spawn resp == 8");
        checkEq(16_384, PlayerOpsCodec.SNBT_MAX_BYTES, "SNBT_MAX_BYTES unchanged");
        checkEq(65_536, CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES, "ENTITY_SAVE_SNBT_MAX_BYTES == 65536");
        checkEq(8_192, PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES, "ENTITY_SPAWN_SNBT_MAX_NODES == 8192");

        // Lexical pre-scan accepts 32 KiB and exact 64 KiB compounds.
        check(PlayerOpsCodec.checkSnbtLexicalBounds(
            new String(makeAsciiSnbt(32_768), StandardCharsets.UTF_8), PlayerOpsCodec.SNBT_MAX_DEPTH),
            "lexical 32 KiB ok");
        check(PlayerOpsCodec.checkSnbtLexicalBounds(
            new String(makeAsciiSnbt(65_536), StandardCharsets.UTF_8), PlayerOpsCodec.SNBT_MAX_DEPTH),
            "lexical 64 KiB ok");

        long villagerHash = Xxh64.hash("minecraft:villager".getBytes(StandardCharsets.UTF_8), 0L);
        byte[] out = new byte[8];
        for (int slen : new int[] { 0, 1024, 16_384, 16_385, 32_768, 65_536 }) {
            byte[] req = makeSyncSpawnReq(slen, villagerHash, 1.0, 64.0, 2.0);
            PlayerOpsCodec.putLe64(out, 0, -1L);
            checkEq(8, Mc264WorldOps.handleSyncCall(null, null, op, req, req.length, out, 8),
                "sync spawn framing accepted slen=" + slen);
            checkEq(0L, PlayerOpsCodec.le64(out, 0), "sync spawn null srv writes 0L slen=" + slen);
        }

        // 64 KiB + 1 and malformed framing fail closed with -1 before inspecting server.
        byte[] over = makeSyncSpawnReq(65_537, villagerHash, 1.0, 64.0, 2.0);
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, over, over.length, out, 8),
            "sync spawn rejects 64 KiB + 1");
        byte[] ok = makeSyncSpawnReq(16, villagerHash, 1.0, 64.0, 2.0);
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, null, 40, out, 8), "sync spawn null in");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length, null, 8), "sync spawn null out");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, 39, out, 8), "sync spawn short hdr");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length - 1, out, 8), "sync spawn len mismatch");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length + 1, out, 8), "sync spawn inLen > len");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length, out, 7), "sync spawn short outCap");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length, new byte[7], 8), "sync spawn short out");
        PlayerOpsCodec.putLe32(ok, 4, -1);
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length, out, 8), "sync spawn neg snbtLen");
        PlayerOpsCodec.putLe32(ok, 4, Integer.MAX_VALUE);
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length, out, 8), "sync spawn overflow snbtLen");

        // Invalid typeHash / non-finite coords return 8 B with 0L (ENTITY_NULL).
        byte[] zeroType = makeSyncSpawnReq(16, 0L, 1.0, 64.0, 2.0);
        PlayerOpsCodec.putLe64(out, 0, -1L);
        checkEq(8, Mc264WorldOps.handleSyncCall(null, null, op, zeroType, zeroType.length, out, 8), "zero type rc");
        checkEq(0L, PlayerOpsCodec.le64(out, 0), "zero type -> 0L");
        byte[] nanPos = makeSyncSpawnReq(16, villagerHash, Double.NaN, 64.0, 2.0);
        PlayerOpsCodec.putLe64(out, 0, -1L);
        checkEq(8, Mc264WorldOps.handleSyncCall(null, null, op, nanPos, nanPos.length, out, 8), "NaN pos rc");
        checkEq(0L, PlayerOpsCodec.le64(out, 0), "NaN pos -> 0L");

        // Queued SUB_SPAWN_ENTITY_NBT fails closed on null server and OOB offset.
        check(!Mc264WorldOps.handleSpawnEntityNbt(null, null, new byte[56], 0, 56), "queued null srv rejected");
        check(!Mc264WorldOps.handleSpawnEntityNbt(null, null, new byte[56], -1, 56), "queued neg off rejected");
    }

    /**
     * Issue #999 pure checks (runs on the 18-JAR compile-only {@code MARROW_MC264_CP} without
     * initializing {@code Bootstrap}, {@code Item}, or {@code ItemStack}).
     */
    private static void testItemCraftedPure() {
        check(!Mc264WorldOps.isMarrowCraftedItem(null), "i999: null is not Marrow crafted item");
        checkEq(0L, Mc264WorldOps.marrowItemHash(null), "i999: null marrowItemHash == 0");
        check(!Mc264WorldOps.isMarrowCraftDispatchSuppressed(), "i999: suppression initially false");
        Mc264WorldOps.onItemStackCraftedBy(null, null, null, 4);
        Mc264WorldOps.onCraftingMenuQuickCraft(null, null, null);
        Mc264WorldOps.onCraftingMenuQuickCraft(null, null, null, null);
        check(!Mc264WorldOps.isMarrowCraftDispatchSuppressed(), "i999: suppression stays false after null calls");

        // Bytecode contract: hook targets are public static with exact descriptors and zero reflection.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264WorldOps.class")) {
            check(is != null, "i999: Mc264WorldOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean sawStackHook = false;
            boolean sawQuickHook = false;
            boolean sawReflect = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                String md = mm.methodType().stringValue();
                int flags = mm.flags().flagsMask();
                boolean pubStatic = (flags & (java.lang.classfile.ClassFile.ACC_PUBLIC
                    | java.lang.classfile.ClassFile.ACC_STATIC))
                    == (java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_STATIC);
                if (mn.equals("onItemStackCraftedBy")
                    && md.equals("(Lnet/minecraft/world/item/Item;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/player/Player;I)V")
                    && pubStatic) {
                    sawStackHook = true;
                } else if (mn.equals("onCraftingMenuQuickCraft")
                    && md.equals("(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)V")
                    && pubStatic) {
                    sawQuickHook = true;
                }
                if ((mn.equals("onItemStackCraftedBy") || mn.equals("onCraftingMenuQuickCraft")
                    || mn.equals("onItemCraftedBy") || mn.equals("dispatchItemCrafted")
                    || mn.equals("dispatchItemCraftedRaw")) && mm.code().isPresent()) {
                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            String owner = inv.owner().asInternalName();
                            if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")) {
                                sawReflect = true;
                            }
                        }
                    }
                }
            }
            check(sawStackHook, "i999: onItemStackCraftedBy public static signature");
            check(sawQuickHook, "i999: onCraftingMenuQuickCraft public static signature");
            check(!sawReflect, "i999: crafted hooks use zero reflection");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264WorldOps.class", ioe);
        }

        // Every Marrow item subclass that overrides onCraftedBy routes through Mc264WorldOps.onItemCraftedBy.
        String[] marrowItemClasses = {
            "MarrowItem.class",
            "MarrowBlockItem.class",
            "MarrowRangedItems$MarrowArrowItem.class",
            "MarrowRangedItems$MarrowBowItem.class",
            "MarrowRangedItems$MarrowCrossbowItem.class",
            "MarrowRangedItems$MarrowFishingRodItem.class",
            "MarrowRangedItems$MarrowShearsItem.class"
        };
        for (String cls : marrowItemClasses) {
            try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream(cls)) {
                check(is != null, "i999: readable " + cls);
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean delegates = false;
                for (java.lang.classfile.MethodModel mm : cm.methods()) {
                    if (!mm.methodName().stringValue().equals("onCraftedBy") || mm.code().isEmpty()) {
                        continue;
                    }
                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264WorldOps")
                            && inv.name().stringValue().equals("onItemCraftedBy")) {
                            delegates = true;
                        }
                    }
                }
                check(delegates, "i999: " + cls + " delegates onCraftedBy to Mc264WorldOps");
            } catch (java.io.IOException ioe) {
                throw new AssertionError("[Mc264WorldOpsTest] failed reading " + cls, ioe);
            }
        }

        // dispatchItemCraftedRaw gating, 4x4=16 torch accumulation, meta_id, and re-entrancy guard.
        java.nio.file.Path tmp;
        try {
            tmp = java.nio.file.Files.createTempDirectory("marrow-wops-craft-");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] temp dir failed", ioe);
        }
        StubCraftBackend be = new StubCraftBackend(com.marrow.hostcore.NativeBackend.create());
        HostCoreRuntime rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, true);
        try {
            check(rt.init(0L), "i999: runtime init");
            com.marrow.hostcore.OffHeapRegion fr = rt.hostFrame();
            long torchHash = Xxh64.hash("minecraft:torch");
            int[] calls = new int[1];
            int[] totalCount = new int[1];
            boolean[] reentrantBlocked = new boolean[1];
            byte[] setMetaReq = new byte[4];
            byte[] setMetaOut = new byte[1];
            be.onDispatch = hookBit -> {
                if (hookBit != HostAbi.HOOK_ITEM_ACTION) {
                    return 0;
                }
                calls[0]++;
                int c = fr.getInt(HostAbi.HF_HELD_STACK + 8L);
                checkEq(c, fr.getInt(HostAbi.HF_TARGET_BLOCK_ID), "i999: block_state_id matches count");
                checkEq(torchHash, fr.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "i999: item hash");
                checkEq(77L, fr.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "i999: actor");
                checkEq(55, fr.getInt(HostAbi.HF_HELD_STACK + 12L), "i999: meta_id");
                checkEq(-1, fr.getInt(HostAbi.HF_CLICKED_FACE), "i999: face -1");
                checkEq(HostCoreRuntime.EV_FLAG_ITEM_CRAFTED | com.marrow.hostcore.WorldEventGate.EV_FLAG_SNEAKING,
                    fr.getInt(HostAbi.HF_INTERACT_FLAGS), "i999: flags");
                checkEq(12, fr.getInt(HostAbi.HF_PLAYER_BLOCK_POS), "i999: x");
                checkEq(65, fr.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L), "i999: y");
                checkEq(-8, fr.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 8L), "i999: z");
                totalCount[0] += c;
                // Vanilla (allowSetMeta=false) rejects item_crafted_set_meta.
                setMetaOut[0] = 1;
                checkEq(1, Mc264WorldOps.handleSyncCall(
                    null, null, PlayerOpsCodec.SYNC_OP_ITEM_CRAFTED_SET_META, setMetaReq, 4, setMetaOut, 1),
                    "i999: set_meta sync len");
                checkEq(0, setMetaOut[0], "i999: set_meta rejected when allowSetMeta=false");
                // Re-entrant dispatch is blocked while inside native dispatch.
                reentrantBlocked[0] = !Mc264WorldOps.dispatchItemCraftedRaw(
                    rt, null, 77L, 0, 12, 65, -8, false, false, torchHash, 4, 0, false);
                return 0;
            };

            // Unsubscribed: zero dispatches.
            fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
            rt.syncHooksMask();
            check(!Mc264WorldOps.dispatchItemCraftedRaw(
                rt, null, 77L, 0, 12, 65, -8, true, false, torchHash, 4, 55, false),
                "i999: unsubscribed returns false");
            checkEq(0, calls[0], "i999: unsubscribed 0 calls");

            // Subscribed: non-positive count and zero hash are skipped.
            fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ITEM_ACTION);
            rt.syncHooksMask();
            check(!Mc264WorldOps.dispatchItemCraftedRaw(
                rt, null, 77L, 0, 12, 65, -8, true, false, torchHash, 0, 55, false),
                "i999: count 0 skipped");
            check(!Mc264WorldOps.dispatchItemCraftedRaw(
                rt, null, 77L, 0, 12, 65, -8, true, false, torchHash, -4, 55, false),
                "i999: negative count skipped");
            check(!Mc264WorldOps.dispatchItemCraftedRaw(
                rt, null, 77L, 0, 12, 65, -8, true, false, 0L, 4, 55, false),
                "i999: zero hash skipped");
            checkEq(0, calls[0], "i999: invalid calls skipped");

            // 4 shift-click iterations of 4 torches = 16.
            for (int i = 0; i < 4; i++) {
                check(Mc264WorldOps.dispatchItemCraftedRaw(
                    rt, null, 77L, 0, 12, 65, -8, true, false, torchHash, 4, 55, false),
                    "i999: torch craft " + i);
            }
            checkEq(4, calls[0], "i999: 4 dispatches");
            checkEq(16, totalCount[0], "i999: 16 torches total");
            check(reentrantBlocked[0], "i999: re-entrant dispatch skipped");
        } finally {
            rt.shutdown();
            try {
                java.nio.file.Files.deleteIfExists(tmp);
            } catch (java.io.IOException ignored) {
                // Best-effort temp directory cleanup (may contain runtime files).
            }
        }
    }

    private static final class StubCraftBackend implements com.marrow.hostcore.NativeBackend {
        private final com.marrow.hostcore.NativeBackend delegate;
        java.util.function.LongToIntFunction onDispatch = hookBit -> 0;

        StubCraftBackend(com.marrow.hostcore.NativeBackend delegate) {
            this.delegate = delegate;
        }

        @Override public String backendName() { return delegate.backendName(); }
        @Override public long hostCapBit() { return delegate.hostCapBit(); }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public com.marrow.hostcore.OffHeapRegion allocAligned(long bytes, long align) {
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
