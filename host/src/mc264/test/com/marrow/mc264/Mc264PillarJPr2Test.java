package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.RegistryIdsCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Unit tests for Pillar J PR 2: {@link ClientVfxCodec}, per-mod zero-tax particle filtering and
 * interception, bounded client damage/block event rings, {@code PART_FLAG_*} / {@code ENTITY_FLAG_*}
 * / {@code PLAYER_FLAG_*} / {@code BLOCK_*} bit disjointness, {@code .bcfg} particle gating, and
 * (when full {@code 26.4.1} runtime jars are present) {@code minecraft:particle_type} in
 * {@link Mc264RegistryIds} and {@code DataComponents.ATTRIBUTE_MODIFIERS} lookup.
 */
public final class Mc264PillarJPr2Test {
    private static int checks;

    private Mc264PillarJPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarJPr2Test] " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        checks++;
        if (expected != actual) {
            throw new AssertionError("[Mc264PillarJPr2Test] " + msg + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        // 1. Flag bit disjointness.
        checkEq(1 << 24, BlockFactsCodec.BLOCK_SOLID_RENDER, "BLOCK_SOLID_RENDER bit 24");
        checkEq(1 << 25, BlockFactsCodec.BLOCK_AIR, "BLOCK_AIR bit 25");
        check((BlockFactsCodec.BLOCK_SOLID_RENDER & BlockFactsCodec.BLOCK_CONNECT_EXCEPTION) == 0, "no collision with bit 23");
        checkEq(1 << 15, PlayerInvSync.PLAYER_FLAG_UNDER_WATER, "PLAYER_FLAG_UNDER_WATER bit 15");
        check((PlayerInvSync.PLAYER_FLAG_UNDER_WATER & PlayerInvSync.PLAYER_FLAG_LEFT_HANDED) == 0, "no collision with LEFT_HANDED");
        checkEq(1 << 16, Mc264EntityInspect.ENTITY_FLAG_BABY, "ENTITY_FLAG_BABY bit 16");
        checkEq(1 << 17, Mc264EntityInspect.ENTITY_FLAG_POWERED, "ENTITY_FLAG_POWERED bit 17");
        checkEq(1 << 18, Mc264EntityInspect.ENTITY_FLAG_IN_WATER, "ENTITY_FLAG_IN_WATER bit 18");
        checkEq(1 << 19, Mc264EntityInspect.ENTITY_FLAG_IN_LAVA, "ENTITY_FLAG_IN_LAVA bit 19");
        checkEq(1 << 20, Mc264EntityInspect.ENTITY_FLAG_UNDER_WATER, "ENTITY_FLAG_UNDER_WATER bit 20");
        checkEq(1 << 21, Mc264EntityInspect.ENTITY_FLAG_PLAYER, "ENTITY_FLAG_PLAYER bit 21");
        check((Mc264EntityInspect.ENTITY_FLAG_PLAYER & ((1 << 21) - 1)) == 0, "ENTITY_FLAG_PLAYER disjoint from bits 0..20");
        check(!Mc264EntityInspect.isRealPlayer(null), "isRealPlayer(null) is false");
        checkPlayerFlagBytecodeContract();
        checkEq(1 << 3, McntDefs.PART_FLAG_FLAT_HORIZONTAL, "PART_FLAG_FLAT_HORIZONTAL");
        checkEq(1 << 4, McntDefs.PART_FLAG_RANDOM_SPRITE, "PART_FLAG_RANDOM_SPRITE");
        checkEq(1 << 5, McntDefs.PART_FLAG_FADE_HALF, "PART_FLAG_FADE_HALF");
        checkEq(1 << 6, McntDefs.PART_FLAG_BIOME_WATER_TINT, "PART_FLAG_BIOME_WATER_TINT");
        checkEq(1 << 7, McntDefs.PART_FLAG_TRANSLUCENT, "PART_FLAG_TRANSLUCENT");
        checkEq(1 << 8, McntDefs.PART_FLAG_BLOCK_STATE, "PART_FLAG_BLOCK_STATE");
        checkEq(1 << 9, McntDefs.PART_FLAG_BLOCK_TINT, "PART_FLAG_BLOCK_TINT");
        checkEq(1 << 10, McntDefs.PART_FLAG_CONFIG_GATED, "PART_FLAG_CONFIG_GATED");

        // 2. ClientVfxCodec flags, color conversion, and BiomeClimate encoding.
        check(ClientVfxCodec.isValidClientParticleFlags(0), "flags 0 valid");
        check(ClientVfxCodec.isValidClientParticleFlags(
            ClientVfxCodec.PARTICLE_FLAG_TINT | ClientVfxCodec.PARTICLE_FLAG_OVERRIDE_LIMITER | ClientVfxCodec.PARTICLE_FLAG_ALWAYS_SHOW),
            "tint+override+always valid");
        check(!ClientVfxCodec.isValidClientParticleFlags(
            ClientVfxCodec.PARTICLE_FLAG_ITEM | ClientVfxCodec.PARTICLE_FLAG_BLOCK), "item+block rejected");
        check(!ClientVfxCodec.isValidClientParticleFlags(
            ClientVfxCodec.PARTICLE_FLAG_BLOCK | ClientVfxCodec.PARTICLE_FLAG_TINT), "block+tint rejected");
        check(ClientVfxCodec.isValidClientParticleFlags(ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED), "wind-coupled flag valid");
        check(!ClientVfxCodec.isValidClientParticleFlags(1 << 6), "unknown flag rejected");
        checkEq(0xFF70922DL, Integer.toUnsignedLong(ClientVfxCodec.rgbaToArgb(0x70922DFF)), "rgbaToArgb");
        checkEq(0x70922DFFL, Integer.toUnsignedLong(ClientVfxCodec.argbToRgba(0xFF70922D)), "argbToRgba");

        byte[] bc = new byte[ClientVfxCodec.BIOME_CLIMATE_BYTES];
        ClientVfxCodec.encodeBiomeClimate(bc, 0, ClientVfxCodec.PRECIP_RAIN,
            ClientVfxCodec.CLIMATE_FLAG_WARM_ENOUGH_TO_RAIN | ClientVfxCodec.CLIMATE_FLAG_BLENDED_TINTS,
            Float.NaN, 63, 0xFF3F76E4, 0xFF77AB2F, 0xFF91BD59, 0xFFA38C45, 0x1122334455667788L);
        checkEq(ClientVfxCodec.PRECIP_RAIN, bc[0] & 0xFF, "bc precip");
        checkEq(0, PlayerOpsCodec.le32(bc, 4), "bc NaN temp sanitized");
        checkEq(63, PlayerOpsCodec.le32(bc, 8), "bc seaLevel");
        checkEq(0x3F76E4, PlayerOpsCodec.le32(bc, 12), "bc waterRgb masked");
        checkEq(0xA38C45, PlayerOpsCodec.le32(bc, 24), "bc dryFoliageRgb masked");
        checkEq(0x1122334455667788L, PlayerOpsCodec.le64(bc, 32), "bc biomeHash");

        // 3. .bcfg registerParticles gating parser.
        check(!Mc264BiomeClimate.bcfgDisablesParticles(""), "empty bcfg");
        check(!Mc264BiomeClimate.bcfgDisablesParticles("# registerParticles = false\nregisterParticles = true\n"), "commented false + true");
        check(Mc264BiomeClimate.bcfgDisablesParticles("enabled = true\nregisterParticles = false # LAN\n"), "registerParticles = false");
        check(Mc264BiomeClimate.bcfgDisablesParticles("register_particles = \"false\"\n"), "register_particles quoted false");
        check(!Mc264BiomeClimate.bcfgDisablesParticles("registerParticles = false\nregisterParticles = true\n"), "last wins true");

        // 4. Per-mod particle filter scoping, source_type_hash, intercept ring, and clearSlot.
        Mc264ClientParticles.reset();
        check(!Mc264ClientParticles.hasAnyFilter(), "starts empty");
        long cherry = Xxh64.hash("minecraft:cherry_leaves");
        long itemSlime = Xxh64.hash("minecraft:item_slime");
        long slimeType = Xxh64.hash("minecraft:slime");
        long magmaType = Xxh64.hash("minecraft:magma_cube");
        check(Mc264ClientParticles.setFilter(1, ClientVfxCodec.FILTER_MODE_SUPPRESS,
            ClientVfxCodec.FILTER_SCOPE_ANIMATE_TICK, 0L, new long[] { cherry }), "set leaf filter");
        check(Mc264ClientParticles.setFilter(2, ClientVfxCodec.FILTER_MODE_INTERCEPT,
            ClientVfxCodec.FILTER_SCOPE_ENTITY_TICK, slimeType, new long[] { itemSlime }), "set slime filter");
        check(Mc264ClientParticles.hasAnyFilter(), "hasAnyFilter true");

        // /particle cherry_leaves (outside animateTick) is NOT suppressed; inside animateTick IS suppressed.
        check(!Mc264ClientParticles.evaluateFilter(cherry, false, false, 0L, 0L, 0, 0, 0, 0, 1, 2, 3, 0, 0, 0),
            "cherry outside animateTick passes");
        check(Mc264ClientParticles.evaluateFilter(cherry, true, false, 0L, 0L, 0, 0, 0, 0, 1, 2, 3, 0, 0, 0),
            "cherry inside animateTick suppressed");

        // item_slime from SlimeBlock or MagmaCube passes; from Slime is intercepted with size, flags & coords.
        check(!Mc264ClientParticles.evaluateFilter(itemSlime, false, false, 0L, 0L, 0, 0, 0, 0, 4, 5, 6, 0, 0, 0),
            "slime block bounce passes");
        check(!Mc264ClientParticles.evaluateFilter(itemSlime, false, true, 99L, magmaType, 2, 0, 0, 0, 4, 5, 6, 0, 0, 0),
            "magma cube passes");
        int rawFlags = ClientVfxCodec.PARTICLE_FLAG_OVERRIDE_LIMITER | ClientVfxCodec.PARTICLE_FLAG_ALWAYS_SHOW
            | ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED | 0x80;
        check(Mc264ClientParticles.evaluateFilter(itemSlime, false, true, 42L, slimeType, 4, 0, 0, rawFlags, 4.5, 64.0, 6.25, 0.1, 0.2, 0.3),
            "slime landing intercepted");
        byte[] pollBuf = new byte[4 + 4 * ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES];
        checkEq(4, Mc264ClientParticles.pollIntercepted(1, 4, pollBuf, pollBuf.length), "slot 1 has 0 intercepts");
        checkEq(4 + ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES,
            Mc264ClientParticles.pollIntercepted(2, 4, pollBuf, pollBuf.length), "slot 2 has 1 intercept");
        checkEq(1, PlayerOpsCodec.le32(pollBuf, 0), "poll count 1");
        checkEq(itemSlime, PlayerOpsCodec.le64(pollBuf, 4 + 8), "intercept particle_hash");
        checkEq(42L, PlayerOpsCodec.le64(pollBuf, 4 + 16), "intercept source_entity");
        checkEq(slimeType, PlayerOpsCodec.le64(pollBuf, 4 + 24), "intercept source_type_hash");
        checkEq(4, PlayerOpsCodec.le32(pollBuf, 4 + 32), "intercept source_size");
        checkEq(ClientVfxCodec.PARTICLE_SRC_ENTITY_TICK, pollBuf[4 + 44] & 0xFF, "intercept srcKind");
        checkEq(ClientVfxCodec.PARTICLE_FLAG_OVERRIDE_LIMITER | ClientVfxCodec.PARTICLE_FLAG_ALWAYS_SHOW,
            pollBuf[4 + 45] & 0xFF, "intercept flags masked to overrideLimiter|alwaysShow");
        checkEq(0, pollBuf[4 + 46] & 0xFF, "intercept pad 46 zero");
        checkEq(0, pollBuf[4 + 47] & 0xFF, "intercept pad 47 zero");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(pollBuf, 4 + 48)) == 4.5, "intercept x");
        checkEq(4, Mc264ClientParticles.pollIntercepted(2, 4, pollBuf, pollBuf.length), "slot 2 drained");
        // Verify individual flag bits (none, overrideLimiter-only, alwaysShow-only) in byte 45.
        int[] flagCases = { 0, ClientVfxCodec.PARTICLE_FLAG_OVERRIDE_LIMITER, ClientVfxCodec.PARTICLE_FLAG_ALWAYS_SHOW };
        for (int fc : flagCases) {
            check(Mc264ClientParticles.evaluateFilter(itemSlime, false, true, 42L, slimeType, 1, 0, 0, fc, 0, 0, 0, 0, 0, 0),
                "intercept flag case " + fc);
        }
        checkEq(4 + 3 * ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES,
            Mc264ClientParticles.pollIntercepted(2, 4, pollBuf, pollBuf.length), "poll 3 flag cases");
        for (int i = 0; i < flagCases.length; i++) {
            int base = 4 + i * ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES;
            checkEq(flagCases[i], pollBuf[base + 45] & 0xFF, "intercept flag byte case " + i);
        }

        // Reject zero hash and invalid mode/scope.
        check(!Mc264ClientParticles.setFilter(3, ClientVfxCodec.FILTER_MODE_SUPPRESS, 0, 0L, new long[] { 0L }), "zero hash rejected");
        check(!Mc264ClientParticles.setFilter(3, 9, 0, 0L, new long[] { cherry }), "bad mode rejected");
        check(!Mc264ClientParticles.setFilter(3, 1, 8, 0L, new long[] { cherry }), "bad scope rejected");

        // clearSlot restores zero-tax state once all slots removed.
        Mc264ClientParticles.clearSlot(1);
        check(Mc264ClientParticles.hasAnyFilter(), "slot 2 still active");
        Mc264ClientParticles.clearSlot(2);
        check(!Mc264ClientParticles.hasAnyFilter(), "all cleared -> zero tax");

        // 5. Bounded ClientDamageEvent (128) and ClientBlockEvent (256) cursor rings + wrap + monotonic seq.
        Mc264BiomeClimate.clearRings();
        long firstDmg = Mc264BiomeClimate.pushDamageEvent(
            ClientVfxCodec.CLIENT_DMG_KIND_HURT_CLIENT, ClientVfxCodec.CLIENT_DMG_FLAG_TARGET_LIVING,
            10L, 20L, 30L, 1.0, 2.0, 3.0, 1.8f, 6.0f, 11L, 11L, 40L, 50L);
        long lastDmg = firstDmg;
        for (int i = 0; i < 140; i++) {
            lastDmg = Mc264BiomeClimate.pushDamageEvent(
                ClientVfxCodec.CLIENT_DMG_KIND_DAMAGE_EVENT, 0, 100L + i, 20L, 0L, 0, 0, 0, 1f, 0f, 0, 0, 0, 0);
        }
        byte[] dmgOut = new byte[4 + 2 * ClientVfxCodec.CLIENT_DMG_EVENT_BYTES];
        Mc264BiomeClimate.readDamageEvents(0L, 2, dmgOut, dmgOut.length);
        checkEq(2, PlayerOpsCodec.le32(dmgOut, 0), "dmg read 2");
        checkEq(lastDmg - ClientVfxCodec.CLIENT_DMG_RING_CAP + 1L, PlayerOpsCodec.le64(dmgOut, 4), "dmg ring capped at 128");
        Mc264BiomeClimate.readDamageEvents(lastDmg, 2, dmgOut, dmgOut.length);
        checkEq(0, PlayerOpsCodec.le32(dmgOut, 0), "dmg cursor at tail returns 0");

        long b1 = Mc264BiomeClimate.pushBlockEvent(0, 1, 64, 2, 77, ClientVfxCodec.CLIENT_BLK_EV_ATTACK_START, 1, ClientVfxCodec.CLIENT_BLK_FLAG_CREATIVE);
        long b2 = Mc264BiomeClimate.pushBlockEvent(0, 3, 70, 4, 88, ClientVfxCodec.CLIENT_BLK_EV_LEAF_DECAY, 255, 0);
        byte[] blkOut = new byte[4 + 4 * ClientVfxCodec.CLIENT_BLK_EVENT_BYTES];
        Mc264BiomeClimate.readBlockEvents(b1, 4, blkOut, blkOut.length);
        checkEq(1, PlayerOpsCodec.le32(blkOut, 0), "blk cursor after b1 returns 1");
        checkEq(b2, PlayerOpsCodec.le64(blkOut, 4), "blk seq == b2");
        checkEq(88, PlayerOpsCodec.le32(blkOut, 4 + 24), "blk state_id == 88");
        checkEq(ClientVfxCodec.CLIENT_BLK_EV_LEAF_DECAY, blkOut[4 + 28] & 0xFF, "blk kind leaf decay");
        Mc264BiomeClimate.clearRings();
        Mc264BiomeClimate.readBlockEvents(0L, 4, blkOut, blkOut.length);
        checkEq(0, PlayerOpsCodec.le32(blkOut, 0), "blk cleared");
        long b3 = Mc264BiomeClimate.pushBlockEvent(0, 0, 0, 0, 1, ClientVfxCodec.CLIENT_BLK_EV_DESTROY_LOCAL, 255, 0);
        check(b3 > b2, "blk seq stays monotonic across clearRings");
        Mc264BiomeClimate.clearRings();

        boolean booted = false;
        if (hasBootstrapDeps()) {
            BootstrapChecks.run();
            booted = true;
        }
        System.out.println("[Mc264PillarJPr2Test] PASS (" + checks + " checks"
            + (booted ? ", incl. bootstrap" : ", bootstrap skipped") + ")");
    }

    private static ClassModel readClassModel(String resource) {
        try (InputStream in = Mc264PillarJPr2Test.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new AssertionError("[Mc264PillarJPr2Test] missing class resource " + resource);
            }
            return ClassFile.of().parse(in.readAllBytes());
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264PillarJPr2Test] failed reading " + resource, e);
        }
    }

    private static void checkPlayerFlagBytecodeContract() {
        ClassModel ei = readClassModel("com/marrow/mc264/Mc264EntityInspect.class");
        boolean isRealChecksPlayer = false;
        boolean isRealChecksSynth = false;
        boolean extraCallsIsReal = false;
        for (MethodModel mm : ei.methods()) {
            String name = mm.methodName().stringValue();
            if ("isRealPlayer".equals(name) && mm.code().isPresent()) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof TypeCheckInstruction tc
                        && tc.opcode() == Opcode.INSTANCEOF
                        && "net/minecraft/world/entity/player/Player".equals(tc.type().asInternalName())) {
                        isRealChecksPlayer = true;
                    } else if (ce instanceof InvokeInstruction inv
                        && "com/marrow/mc264/Mc264FakePlayer".equals(inv.owner().asInternalName())
                        && "isSyntheticPlayer".equals(inv.name().stringValue())) {
                        isRealChecksSynth = true;
                    }
                }
            } else if ("extraEntityFlags".equals(name) && mm.code().isPresent()) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv
                        && "com/marrow/mc264/Mc264EntityInspect".equals(inv.owner().asInternalName())
                        && "isRealPlayer".equals(inv.name().stringValue())) {
                        extraCallsIsReal = true;
                    }
                }
            }
        }
        check(isRealChecksPlayer, "Mc264EntityInspect.isRealPlayer checks instanceof Player");
        check(isRealChecksSynth, "Mc264EntityInspect.isRealPlayer excludes Mc264FakePlayer.isSyntheticPlayer");
        check(extraCallsIsReal, "Mc264EntityInspect.extraEntityFlags delegates to isRealPlayer");

        ClassModel ad = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        boolean streamJoinedSkipsSynth = false;
        for (MethodModel mm : ad.methods()) {
            if ("streamJoinedPlayer".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv
                        && (("com/marrow/mc264/Mc264FakePlayer".equals(inv.owner().asInternalName())
                                && "isSyntheticPlayer".equals(inv.name().stringValue()))
                            || ("com/marrow/mc264/Mc264EntityInspect".equals(inv.owner().asInternalName())
                                && "isRealPlayer".equals(inv.name().stringValue())))) {
                        streamJoinedSkipsSynth = true;
                    }
                }
            }
        }
        check(streamJoinedSkipsSynth, "Mc264Adapter.streamJoinedPlayer skips synthetic players");
    }

    private static boolean hasBootstrapDeps() {
        try {
            Class.forName("com.mojang.logging.LogUtils");
            Class.forName("org.slf4j.LoggerFactory");
            Class.forName("io.netty.handler.codec.DecoderException");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final class BootstrapChecks {
        static void run() {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var reloadable = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (var p : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }
            checkEq(10, Mc264RegistryIds.STATIC_REGISTRY_COUNT, "STATIC_REGISTRY_COUNT == 10");
            byte[] mrg = Mc264RegistryIds.buildStaticMrg1(new HostDiagRing());
            check(mrg != null && mrg.length > 0, "MRG1 non-empty");
            long partHash = Xxh64.hash(RegistryIdsCodec.REG_PARTICLE_TYPE);
            ByteBuffer bb = ByteBuffer.wrap(mrg).order(ByteOrder.LITTLE_ENDIAN);
            int cnt = bb.getInt(8);
            boolean found = false;
            for (int i = 0; i < cnt; i++) {
                int at = RegistryIdsCodec.MRG1_HEADER_BYTES + i * RegistryIdsCodec.MRG1_ENTRY_BYTES;
                if (bb.getLong(at) == partHash) {
                    found = true;
                    break;
                }
            }
            check(found, "MRG1 includes minecraft:particle_type");

            long atkHash = Xxh64.hash("minecraft:attack_damage");
            net.minecraft.world.item.ItemStack sword = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD);
            double dmg = Mc264BiomeClimate.computeItemAttributeModifier(sword, atkHash, WearablesCodec.EQUIP_SLOT_MAINHAND);
            check(Double.isFinite(dmg) && Math.abs(dmg - 6.0) < 1e-6, "diamond sword mainhand attack_damage == 6.0, got " + dmg);
            double off = Mc264BiomeClimate.computeItemAttributeModifier(sword, atkHash, WearablesCodec.EQUIP_SLOT_OFFHAND);
            check(Double.isNaN(off), "diamond sword offhand has no attack_damage");
            net.minecraft.world.item.ItemStack stick = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK);
            check(Double.isNaN(Mc264BiomeClimate.computeItemAttributeModifier(stick, atkHash, ClientVfxCodec.ITEM_ATTR_SLOT_ANY)),
                "stick has no attack_damage");
        }
    }
}
