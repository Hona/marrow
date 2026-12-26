package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.RegistryIdsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.WorldGenCodec;
import com.marrow.hostcore.Xxh64;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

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
        checkEq(1 << 22, Mc264EntityInspect.ENTITY_FLAG_JUMPING, "ENTITY_FLAG_JUMPING bit 22");
        check((Mc264EntityInspect.ENTITY_FLAG_JUMPING & ((1 << 22) - 1)) == 0, "ENTITY_FLAG_JUMPING disjoint from bits 0..21");
        checkEq(1 << 23, Mc264EntityInspect.ENTITY_FLAG_INVISIBLE_TO_LOCAL, "ENTITY_FLAG_INVISIBLE_TO_LOCAL bit 23");
        checkEq(1 << 24, Mc264EntityInspect.ENTITY_FLAG_NAME_TAG_HIDDEN, "ENTITY_FLAG_NAME_TAG_HIDDEN bit 24");
        check((Mc264EntityInspect.ENTITY_FLAG_INVISIBLE_TO_LOCAL & ((1 << 23) - 1)) == 0,
            "ENTITY_FLAG_INVISIBLE_TO_LOCAL disjoint from bits 0..22");
        check((Mc264EntityInspect.ENTITY_FLAG_NAME_TAG_HIDDEN & ((1 << 24) - 1)) == 0,
            "ENTITY_FLAG_NAME_TAG_HIDDEN disjoint from bits 0..23");
        checkEq(1 << 14, HudPhaseCodec.BAR_FLAG_BELOW_NAME, "BAR_FLAG_BELOW_NAME bit 14");
        checkEq((1 << 15) - 1, HudPhaseCodec.BAR_FLAG_MASK, "BAR_FLAG_MASK 15 bits");
        checkEq(0, Mc264EntityInspect.clientVisibilityFlags(null, null, Mc264EntityInspect.LocalViewSnapshot.NONE),
            "clientVisibilityFlags(null, null, NONE) is 0");
        check(!Mc264HudPhases.hasBelowNameObjective(null), "hasBelowNameObjective(null) is false");
        check(Mc264HudPhases.captureLocalView(null) == Mc264EntityInspect.LocalViewSnapshot.NONE,
            "captureLocalView(null) is NONE");
        check(Mc264Adapter.resolveServerViewPlayer(null, Mc264EntityInspect.LocalViewSnapshot.NONE) == null,
            "resolveServerViewPlayer(null, NONE) is null");
        check(!Mc264EntityInspect.isRealPlayer(null), "isRealPlayer(null) is false");
        check(!Mc264EntityInspect.isLivingJumping(null), "isLivingJumping(null) is false");
        checkPlayerFlagBytecodeContract();
        checkVisibilityAndBelowNameBytecodeContract();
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
        long b4 = Mc264BiomeClimate.pushBlockEvent(0, 5, 64, 6, 99, ClientVfxCodec.CLIENT_BLK_EV_PLACE_LOCAL, 255, ClientVfxCodec.CLIENT_BLK_FLAG_SNEAKING);
        Mc264BiomeClimate.readBlockEvents(b3, 4, blkOut, blkOut.length);
        checkEq(1, PlayerOpsCodec.le32(blkOut, 0), "blk cursor after b3 returns the placement");
        checkEq(b4, PlayerOpsCodec.le64(blkOut, 4), "blk seq == b4");
        checkEq(99, PlayerOpsCodec.le32(blkOut, 4 + 24), "blk placed state_id == 99");
        checkEq(4, blkOut[4 + 28] & 0xFF, "blk kind place local");
        checkClientPlaceBytecodeContract();
        Mc264BiomeClimate.clearRings();

        // 6. Issue #923: compile-only contract & invalid-input checks for heightmap_y / biome_climate_at.
        checkBiomeClimateChunkGenContract();

        // 7. Issue #1044: dust particle scale bounds parity and compile-only wiring contract.
        checkEq(Float.floatToRawIntBits(net.minecraft.core.particles.ScalableParticleOptionsBase.MIN_SCALE),
            Float.floatToRawIntBits(ServerEventCodec.DUST_PARTICLE_MIN_SCALE),
            "i1044: DUST_PARTICLE_MIN_SCALE matches ScalableParticleOptionsBase.MIN_SCALE");
        checkEq(Float.floatToRawIntBits(net.minecraft.core.particles.ScalableParticleOptionsBase.MAX_SCALE),
            Float.floatToRawIntBits(ServerEventCodec.DUST_PARTICLE_MAX_SCALE),
            "i1044: DUST_PARTICLE_MAX_SCALE matches ScalableParticleOptionsBase.MAX_SCALE");
        checkDustScaleBytecodeContract();

        // 8. Issue #1072: bounded demand-activated ClientEntityEvent (256) ring, TTL, wrap, and vanilla parity.
        checkEq(net.minecraft.world.entity.EntityEvent.PROTECTED_FROM_DEATH & 0xFF,
            ClientVfxCodec.ENTITY_EVENT_TOTEM_USED,
            "i1072: ENTITY_EVENT_TOTEM_USED matches EntityEvent.PROTECTED_FROM_DEATH");
        Mc264ClientParticles.reset();
        check(!Mc264BiomeClimate.isEntityEventsArmed(), "i1072: unarmed after reset");
        Mc264ClientParticles.onClientEntityEvent(null, null);
        checkEq(-1, Mc264BiomeClimate.readEntityEvents(0L, 4, null, 0), "i1072: null out rejected");
        checkEq(-1, Mc264BiomeClimate.readEntityEvents(0L, 4, new byte[3], 3), "i1072: short out rejected");
        check(!Mc264BiomeClimate.isEntityEventsArmed(), "i1072: invalid read does not arm");
        byte[] entOut = new byte[4 + 4 * ClientVfxCodec.CLIENT_ENT_EVENT_BYTES];
        checkEq(4, Mc264BiomeClimate.readEntityEvents(0L, 4, entOut, entOut.length), "i1072: empty read returns 4 B");
        checkEq(0, PlayerOpsCodec.le32(entOut, 0), "i1072: empty read count 0");
        check(Mc264BiomeClimate.isEntityEventsArmed(), "i1072: read arms entity event ring");
        for (int i = 0; i < ClientVfxCodec.CLIENT_EVENT_RING_ARM_TICKS - 1; i++) {
            Mc264ClientParticles.onClientTick();
        }
        check(Mc264BiomeClimate.isEntityEventsArmed(), "i1072: still armed on tick TTL-1");
        Mc264ClientParticles.onClientTick();
        check(!Mc264BiomeClimate.isEntityEventsArmed(), "i1072: disarms after TTL ticks without read");
        long e1 = Mc264BiomeClimate.pushEntityEvent(Mc264Adapter.liveEntityId(7), ClientVfxCodec.ENTITY_EVENT_TOTEM_USED);
        long e2 = Mc264BiomeClimate.pushEntityEvent(Mc264Adapter.liveEntityId(-5), 0xFE);
        checkEq(4 + ClientVfxCodec.CLIENT_ENT_EVENT_BYTES,
            Mc264BiomeClimate.readEntityEvents(e1, 4, entOut, entOut.length), "i1072: cursor read bytes");
        checkEq(1, PlayerOpsCodec.le32(entOut, 0), "i1072: cursor read count 1");
        checkEq(e2, PlayerOpsCodec.le64(entOut, 4), "i1072: seq == e2");
        checkEq(Mc264Adapter.liveEntityId(-5), PlayerOpsCodec.le64(entOut, 12), "i1072: entity id preserved");
        checkEq(0xFE, entOut[20] & 0xFF, "i1072: unsigned event_id preserved");
        long lastEnt = e2;
        for (int i = 0; i < 270; i++) {
            lastEnt = Mc264BiomeClimate.pushEntityEvent(Mc264Adapter.liveEntityId(100 + i), ClientVfxCodec.ENTITY_EVENT_TOTEM_USED);
        }
        Mc264BiomeClimate.readEntityEvents(0L, 2, entOut, entOut.length);
        checkEq(2, PlayerOpsCodec.le32(entOut, 0), "i1072: wrap read 2");
        checkEq(lastEnt - ClientVfxCodec.CLIENT_ENT_RING_CAP + 1L, PlayerOpsCodec.le64(entOut, 4), "i1072: ring capped at 256");
        Mc264ClientParticles.onWorldSwap();
        check(Mc264BiomeClimate.isEntityEventsArmed(), "i1072: world swap keeps ring armed");
        Mc264BiomeClimate.readEntityEvents(0L, 4, entOut, entOut.length);
        checkEq(0, PlayerOpsCodec.le32(entOut, 0), "i1072: world swap clears ring");
        long eAfter = Mc264BiomeClimate.pushEntityEvent(Mc264Adapter.liveEntityId(1), ClientVfxCodec.ENTITY_EVENT_TOTEM_USED);
        check(eAfter > lastEnt, "i1072: seq monotonic across world swap");
        Mc264ClientParticles.reset();
        check(!Mc264BiomeClimate.isEntityEventsArmed(), "i1072: reset disarms ring");
        Mc264BiomeClimate.readEntityEvents(0L, 4, entOut, entOut.length);
        checkEq(0, PlayerOpsCodec.le32(entOut, 0), "i1072: reset clears ring");
        checkEq(-1, Mc264ClientParticles.handleSyncCall(null, ClientVfxCodec.SYNC_OP_CLIENT_ENTITY_EVENTS, new byte[12], 12, entOut, entOut.length),
            "i1072: null adapter rejected");
        Mc264ClientParticles.reset();

        // 9. Issue #1078: bounded demand-activated ClientSoundEvent (256) ring, TTL, finite guards, and SoundSource parity.
        net.minecraft.sounds.SoundSource[] soundSources = net.minecraft.sounds.SoundSource.values();
        checkEq(com.marrow.hostcore.HudPhaseCodec.SOUND_SOURCE_COUNT, soundSources.length,
            "i1078: SoundSource count matches HudPhaseCodec.SOUND_SOURCE_COUNT");
        checkEq(0, net.minecraft.sounds.SoundSource.MASTER.ordinal(), "i1078: MASTER == 0");
        checkEq(4, net.minecraft.sounds.SoundSource.BLOCKS.ordinal(), "i1078: BLOCKS == 4");
        checkEq(7, net.minecraft.sounds.SoundSource.PLAYERS.ordinal(), "i1078: PLAYERS == 7");
        checkEq(10, net.minecraft.sounds.SoundSource.UI.ordinal(), "i1078: UI == 10");
        Mc264ClientParticles.reset();
        check(!Mc264BiomeClimate.isSoundEventsArmed(), "i1078: unarmed after reset");
        Mc264ClientParticles.onClientSoundEvent(null, null);
        Mc264ClientParticles.onClientSoundEntityEvent(null, null);
        checkEq(0L, Mc264ClientParticles.hashSoundHolder(null), "i1078: null holder hashes to 0");
        check(!Mc264ClientParticles.recordClientSound(null, null, 0, 0, 0, 1f, 1f), "i1078: null source rejected");
        check(!Mc264ClientParticles.recordClientSound(null, net.minecraft.sounds.SoundSource.PLAYERS, 0, 0, 0, 1f, 1f), "i1078: null holder rejected");
        check(!Mc264ClientParticles.recordClientSound(null, net.minecraft.sounds.SoundSource.PLAYERS, Double.NaN, 0, 0, 1f, 1f), "i1078: NaN x rejected");
        check(!Mc264ClientParticles.recordClientSound(null, net.minecraft.sounds.SoundSource.PLAYERS, 0, Double.POSITIVE_INFINITY, 0, 1f, 1f), "i1078: Inf y rejected");
        check(!Mc264ClientParticles.recordClientSound(null, net.minecraft.sounds.SoundSource.PLAYERS, 0, 0, Double.NEGATIVE_INFINITY, 1f, 1f), "i1078: -Inf z rejected");
        check(!Mc264ClientParticles.recordClientSound(null, net.minecraft.sounds.SoundSource.PLAYERS, 0, 0, 0, Float.NaN, 1f), "i1078: NaN volume rejected");
        check(!Mc264ClientParticles.recordClientSound(null, net.minecraft.sounds.SoundSource.PLAYERS, 0, 0, 0, 1f, Float.POSITIVE_INFINITY), "i1078: Inf pitch rejected");
        checkEq(-1, Mc264BiomeClimate.readSoundEvents(0L, 4, null, 0), "i1078: null out rejected");
        checkEq(-1, Mc264BiomeClimate.readSoundEvents(0L, 4, new byte[3], 3), "i1078: short out rejected");
        check(!Mc264BiomeClimate.isSoundEventsArmed(), "i1078: invalid read does not arm");
        byte[] sndOut = new byte[4 + 4 * ClientVfxCodec.CLIENT_SND_EVENT_BYTES];
        checkEq(4, Mc264BiomeClimate.readSoundEvents(0L, 4, sndOut, sndOut.length), "i1078: empty read returns 4 B");
        checkEq(0, PlayerOpsCodec.le32(sndOut, 0), "i1078: empty read count 0");
        check(Mc264BiomeClimate.isSoundEventsArmed(), "i1078: read arms sound event ring");
        check(!Mc264BiomeClimate.isEntityEventsArmed(), "i1078: sound read does not arm entity ring");
        for (int i = 0; i < ClientVfxCodec.CLIENT_EVENT_RING_ARM_TICKS - 1; i++) {
            Mc264ClientParticles.onClientTick();
        }
        check(Mc264BiomeClimate.isSoundEventsArmed(), "i1078: still armed on tick TTL-1");
        Mc264ClientParticles.onClientTick();
        check(!Mc264BiomeClimate.isSoundEventsArmed(), "i1078: disarms after TTL ticks without read");
        long shieldH = Xxh64.hash("minecraft:item.shield.break");
        long chestH = Xxh64.hash("minecraft:block.chest.open");
        long s1 = Mc264BiomeClimate.pushSoundEvent(shieldH, 7, 1.5, 64.0, -2.5, 0.8f, 1.0f);
        long s2 = Mc264BiomeClimate.pushSoundEvent(chestH, 4, 10.0, 65.5, 20.25, 0.5f, 1.1f);
        checkEq(4 + ClientVfxCodec.CLIENT_SND_EVENT_BYTES,
            Mc264BiomeClimate.readSoundEvents(s1, 4, sndOut, sndOut.length), "i1078: cursor read bytes");
        checkEq(1, PlayerOpsCodec.le32(sndOut, 0), "i1078: cursor read count 1");
        checkEq(s2, PlayerOpsCodec.le64(sndOut, 4), "i1078: seq == s2");
        checkEq(chestH, PlayerOpsCodec.le64(sndOut, 12), "i1078: sound_hash == chestH");
        checkEq(Double.doubleToRawLongBits(10.0), PlayerOpsCodec.le64(sndOut, 20), "i1078: x preserved");
        checkEq(Double.doubleToRawLongBits(65.5), PlayerOpsCodec.le64(sndOut, 28), "i1078: y preserved");
        checkEq(Double.doubleToRawLongBits(20.25), PlayerOpsCodec.le64(sndOut, 36), "i1078: z preserved");
        checkEq(Float.floatToRawIntBits(0.5f), PlayerOpsCodec.le32(sndOut, 44), "i1078: volume preserved");
        checkEq(Float.floatToRawIntBits(1.1f), PlayerOpsCodec.le32(sndOut, 48), "i1078: pitch preserved");
        checkEq(4, sndOut[52] & 0xFF, "i1078: category preserved");
        long lastSnd = s2;
        for (int i = 0; i < 270; i++) {
            lastSnd = Mc264BiomeClimate.pushSoundEvent(shieldH, 7, i, 64.0, 0.0, 1.0f, 1.0f);
        }
        Mc264BiomeClimate.readSoundEvents(0L, 2, sndOut, sndOut.length);
        checkEq(2, PlayerOpsCodec.le32(sndOut, 0), "i1078: wrap read 2");
        checkEq(lastSnd - ClientVfxCodec.CLIENT_SND_RING_CAP + 1L, PlayerOpsCodec.le64(sndOut, 4), "i1078: ring capped at 256");
        byte[] sndBig = new byte[4 + 80 * ClientVfxCodec.CLIENT_SND_EVENT_BYTES];
        Mc264BiomeClimate.readSoundEvents(0L, 80, sndBig, sndBig.length);
        checkEq(ClientVfxCodec.CLIENT_SND_POLL_MAX, PlayerOpsCodec.le32(sndBig, 0), "i1078: poll capped at 64");
        Mc264ClientParticles.onWorldSwap();
        check(Mc264BiomeClimate.isSoundEventsArmed(), "i1078: world swap keeps ring armed");
        Mc264BiomeClimate.readSoundEvents(0L, 4, sndOut, sndOut.length);
        checkEq(0, PlayerOpsCodec.le32(sndOut, 0), "i1078: world swap clears ring");
        long sAfter = Mc264BiomeClimate.pushSoundEvent(shieldH, 7, 0.0, 64.0, 0.0, 1.0f, 1.0f);
        check(sAfter > lastSnd, "i1078: seq monotonic across world swap");
        Mc264ClientParticles.reset();
        check(!Mc264BiomeClimate.isSoundEventsArmed(), "i1078: reset disarms ring");
        Mc264BiomeClimate.readSoundEvents(0L, 4, sndOut, sndOut.length);
        checkEq(0, PlayerOpsCodec.le32(sndOut, 0), "i1078: reset clears ring");
        checkEq(-1, Mc264ClientParticles.handleSyncCall(null, ClientVfxCodec.SYNC_OP_CLIENT_SOUND_EVENTS, new byte[12], 12, sndOut, sndOut.length),
            "i1078: null adapter rejected");
        Mc264ClientParticles.reset();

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
        boolean extraCallsIsLivingJumping = false;
        boolean jumpCallsLivingIsJumping = false;
        boolean jumpCallsLastClientInput = false;
        boolean jumpCallsInputJump = false;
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
            } else if ("isLivingJumping".equals(name) && mm.code().isPresent()) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String mname = inv.name().stringValue();
                        if ("net/minecraft/world/entity/LivingEntity".equals(owner) && "isJumping".equals(mname)) {
                            jumpCallsLivingIsJumping = true;
                        } else if ("net/minecraft/server/level/ServerPlayer".equals(owner)
                            && "getLastClientInput".equals(mname)) {
                            jumpCallsLastClientInput = true;
                        } else if ("net/minecraft/world/entity/player/Input".equals(owner) && "jump".equals(mname)) {
                            jumpCallsInputJump = true;
                        }
                    }
                }
            } else if ("extraEntityFlags".equals(name) && mm.code().isPresent()) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv
                        && "com/marrow/mc264/Mc264EntityInspect".equals(inv.owner().asInternalName())) {
                        if ("isRealPlayer".equals(inv.name().stringValue())) {
                            extraCallsIsReal = true;
                        } else if ("isLivingJumping".equals(inv.name().stringValue())) {
                            extraCallsIsLivingJumping = true;
                        }
                    }
                }
            }
        }
        check(isRealChecksPlayer, "Mc264EntityInspect.isRealPlayer checks instanceof Player");
        check(isRealChecksSynth, "Mc264EntityInspect.isRealPlayer excludes Mc264FakePlayer.isSyntheticPlayer");
        check(extraCallsIsReal, "Mc264EntityInspect.extraEntityFlags delegates to isRealPlayer");
        check(extraCallsIsLivingJumping, "Mc264EntityInspect.extraEntityFlags delegates to isLivingJumping");
        check(jumpCallsLivingIsJumping, "Mc264EntityInspect.isLivingJumping reads LivingEntity.isJumping");
        check(jumpCallsLastClientInput, "Mc264EntityInspect.isLivingJumping reads ServerPlayer.getLastClientInput");
        check(jumpCallsInputJump, "Mc264EntityInspect.isLivingJumping reads Input.jump");

        ClassModel ad = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        boolean streamJoinedSkipsSynth = false;
        boolean encodeCallsExtraFlags = false;
        for (MethodModel mm : ad.methods()) {
            String name = mm.methodName().stringValue();
            if ("streamJoinedPlayer".equals(name) && mm.code().isPresent()) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv
                        && (("com/marrow/mc264/Mc264FakePlayer".equals(inv.owner().asInternalName())
                                && "isSyntheticPlayer".equals(inv.name().stringValue()))
                            || ("com/marrow/mc264/Mc264EntityInspect".equals(inv.owner().asInternalName())
                                && "isRealPlayer".equals(inv.name().stringValue())))) {
                        streamJoinedSkipsSynth = true;
                    }
                }
            } else if ("encodeEntityMirrorRecord".equals(name) && mm.code().isPresent()) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv
                        && "com/marrow/mc264/Mc264EntityInspect".equals(inv.owner().asInternalName())
                        && "extraEntityFlags".equals(inv.name().stringValue())) {
                        encodeCallsExtraFlags = true;
                    }
                }
            }
        }
        check(streamJoinedSkipsSynth, "Mc264Adapter.streamJoinedPlayer skips synthetic players");
        check(encodeCallsExtraFlags, "Mc264Adapter.encodeEntityMirrorRecord includes extraEntityFlags");
    }

    private static void checkVisibilityAndBelowNameBytecodeContract() {
        ClassModel ei = readClassModel("com/marrow/mc264/Mc264EntityInspect.class");
        boolean extraCallsClientVis = false;
        boolean clientVisCallsIsInvisibleTo = false;
        boolean livingCallsTeamVis = false;
        for (MethodModel mm : ei.methods()) {
            String name = mm.methodName().stringValue();
            if (mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement ce : mm.code().get()) {
                if (ce instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String mname = inv.name().stringValue();
                    if ("extraEntityFlags".equals(name)
                        && "com/marrow/mc264/Mc264EntityInspect".equals(owner)
                        && "clientVisibilityFlags".equals(mname)) {
                        extraCallsClientVis = true;
                    } else if ("clientVisibilityFlags".equals(name)
                        && "net/minecraft/world/entity/Entity".equals(owner)
                        && "isInvisibleTo".equals(mname)) {
                        clientVisCallsIsInvisibleTo = true;
                    } else if ("livingShouldShowName".equals(name)
                        && "net/minecraft/world/scores/Team".equals(owner)
                        && "getNameTagVisibility".equals(mname)) {
                        livingCallsTeamVis = true;
                    }
                }
            }
        }
        check(!extraCallsClientVis, "extraEntityFlags never invokes clientVisibilityFlags");
        check(clientVisCallsIsInvisibleTo, "clientVisibilityFlags delegates to Entity.isInvisibleTo");
        check(livingCallsTeamVis, "livingShouldShowName reads Team.getNameTagVisibility");

        ClassModel ad = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        boolean encodeCallsClientVis = false;
        boolean streamServerChecksDedicated = false;
        boolean streamSingleChecksDedicated = false;
        boolean clientTickCapturesView = false;
        for (MethodModel mm : ad.methods()) {
            String name = mm.methodName().stringValue();
            if (mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement ce : mm.code().get()) {
                if (ce instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String mname = inv.name().stringValue();
                    if ("encodeEntityMirrorRecord".equals(name)
                        && "com/marrow/mc264/Mc264EntityInspect".equals(owner)
                        && "clientVisibilityFlags".equals(mname)) {
                        encodeCallsClientVis = true;
                    } else if ("streamEntityMirror".equals(name)
                        && "com/marrow/hostcore/HostCoreRuntime".equals(owner)
                        && "isDedicatedServer".equals(mname)) {
                        streamServerChecksDedicated = true;
                    } else if ("streamSingleEntity".equals(name)
                        && "com/marrow/hostcore/HostCoreRuntime".equals(owner)
                        && "isDedicatedServer".equals(mname)) {
                        streamSingleChecksDedicated = true;
                    } else if ("onClientTick".equals(name)
                        && "com/marrow/mc264/Mc264HudPhases".equals(owner)
                        && "captureLocalView".equals(mname)) {
                        clientTickCapturesView = true;
                    }
                }
            }
        }
        check(encodeCallsClientVis, "Mc264Adapter.encodeEntityMirrorRecord calls clientVisibilityFlags");
        check(streamServerChecksDedicated, "Mc264Adapter.streamEntityMirror guards localView with isDedicatedServer");
        check(streamSingleChecksDedicated, "Mc264Adapter.streamSingleEntity guards localView with isDedicatedServer");
        check(clientTickCapturesView, "Mc264Adapter.onClientTick calls Mc264HudPhases.captureLocalView");

        ClassModel hp = readClassModel("com/marrow/mc264/Mc264HudPhases.class");
        boolean publishCallsBelowName = false;
        boolean belowNameReadsSlot = false;
        boolean belowNameCallsGetObj = false;
        for (MethodModel mm : hp.methods()) {
            String name = mm.methodName().stringValue();
            if (mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement ce : mm.code().get()) {
                if ("publishBars".equals(name) && ce instanceof InvokeInstruction inv
                    && "com/marrow/mc264/Mc264HudPhases".equals(inv.owner().asInternalName())
                    && "hasBelowNameObjective".equals(inv.name().stringValue())) {
                    publishCallsBelowName = true;
                } else if ("hasBelowNameObjective".equals(name)) {
                    if (ce instanceof FieldInstruction fi
                        && "net/minecraft/world/scores/DisplaySlot".equals(fi.owner().asInternalName())
                        && "BELOW_NAME".equals(fi.name().stringValue())) {
                        belowNameReadsSlot = true;
                    } else if (ce instanceof InvokeInstruction inv
                        && "net/minecraft/world/scores/Scoreboard".equals(inv.owner().asInternalName())
                        && "getDisplayObjective".equals(inv.name().stringValue())) {
                        belowNameCallsGetObj = true;
                    }
                }
            }
        }
        check(publishCallsBelowName, "Mc264HudPhases.publishBars calls hasBelowNameObjective");
        check(belowNameReadsSlot, "hasBelowNameObjective reads DisplaySlot.BELOW_NAME");
        check(belowNameCallsGetObj, "hasBelowNameObjective calls Scoreboard.getDisplayObjective");
    }

    /** {@code BlockItem.place} on the client records the placement after {@code Block.setPlacedBy}. */
    private static void checkClientPlaceBytecodeContract() {
        boolean checksSide = false;
        boolean placedBy = false;
        boolean records = false;
        for (MethodModel mm : readClassModel("com/marrow/mc264/Mc264Adapter.class").methods()) {
            if (!"onBlockItemSetPlacedBy".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement ce : mm.code().get()) {
                if (!(ce instanceof InvokeInstruction inv)) {
                    continue;
                }
                String name = inv.name().stringValue();
                if ("isClientSide".equals(name)) {
                    checksSide = true;
                } else if ("setPlacedBy".equals(name) && checksSide) {
                    placedBy = true;
                } else if ("onClientBlockPlaced".equals(name)) {
                    records = placedBy;
                    break;
                }
            }
        }
        check(records, "onBlockItemSetPlacedBy records client placements after setPlacedBy");
        boolean readsLevel = false;
        for (MethodModel mm : readClassModel("com/marrow/mc264/Mc264BlockOpsClient.class").methods()) {
            if ("onClientBlockPlaced".equals(mm.methodName().stringValue()) && mm.code().isPresent()) {
                for (CodeElement ce : mm.code().get()) {
                    readsLevel |= ce instanceof InvokeInstruction inv && "getBlockState".equals(inv.name().stringValue());
                }
            }
        }
        check(readsLevel, "onClientBlockPlaced reads the placed state back from the level");
    }

    private static byte[] heightmapReq(int dim, int x, int z, int kind) {
        byte[] in = new byte[16];
        PlayerOpsCodec.putLe32(in, 0, dim);
        PlayerOpsCodec.putLe32(in, 4, x);
        PlayerOpsCodec.putLe32(in, 8, z);
        in[12] = (byte) kind;
        return in;
    }

    private static byte[] biomeClimateReq(int dim, int x, int y, int z) {
        byte[] in = new byte[16];
        PlayerOpsCodec.putLe32(in, 0, dim);
        PlayerOpsCodec.putLe32(in, 4, x);
        PlayerOpsCodec.putLe32(in, 8, y);
        PlayerOpsCodec.putLe32(in, 12, z);
        return in;
    }

    /**
     * Issue #923 compile-only contract: runs unconditionally on the 18-JAR {@code MARROW_MC264_CP}
     * without initializing {@code Heightmap} or {@code Bootstrap}.
     */
    private static void checkBiomeClimateChunkGenContract() {
        check(!Mc264BiomeClimate.isChunkLoaded(null, 0, 0), "i923: isChunkLoaded(null) false");
        check(Mc264BiomeClimate.resolveLoadedChunkForRead(null, null, false, 0, 0) == null,
            "i923: resolveLoadedChunkForRead(null) null");

        byte[] hmOut = new byte[5];
        byte[] hmIn = heightmapReq(0, 0, 0, ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE);
        checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y, null, 16, hmOut, 5),
            "i923: heightmap null in");
        checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y, hmIn, 15, hmOut, 5),
            "i923: heightmap short in");
        checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y, hmIn, 16, null, 5),
            "i923: heightmap null out");
        checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y, hmIn, 16, hmOut, 4),
            "i923: heightmap short out");

        for (int padIdx = 13; padIdx <= 15; padIdx++) {
            byte[] badPad = heightmapReq(0, 0, 0, ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE);
            badPad[padIdx] = 1;
            hmOut[0] = 1;
            checkEq(5, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y, badPad, 16, hmOut, 5),
                "i923: heightmap pad " + padIdx + " rc");
            checkEq(0, hmOut[0], "i923: heightmap pad " + padIdx + " returns None");
        }
        // *_WG (4, 5) belong to WorldGenCodec.sample_gen_columns only and must return None here.
        for (int badKind : new int[] {
            WorldGenCodec.HEIGHTMAP_WORLD_SURFACE_WG,
            WorldGenCodec.HEIGHTMAP_OCEAN_FLOOR_WG,
            99,
            255
        }) {
            byte[] bad = heightmapReq(0, 0, 0, badKind);
            hmOut[0] = 1;
            checkEq(5, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y, bad, 16, hmOut, 5),
                "i923: heightmap bad kind " + badKind + " rc");
            checkEq(0, hmOut[0], "i923: heightmap bad kind " + badKind + " returns None");
        }

        byte[] bcOut = new byte[1 + ClientVfxCodec.BIOME_CLIMATE_BYTES];
        byte[] bcIn = biomeClimateReq(0, 0, 64, 0);
        checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT, null, 16, bcOut, bcOut.length),
            "i923: biome null in");
        checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT, bcIn, 15, bcOut, bcOut.length),
            "i923: biome short in");
        checkEq(-1, Mc264BiomeClimate.handleSyncCall(null, null, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT, bcIn, 16, bcOut, bcOut.length - 1),
            "i923: biome short out");

        ClassModel cm = readClassModel("com/marrow/mc264/Mc264BiomeClimate.class");
        Set<String> checked = Set.of(
            "resolveLoadedChunkForRead",
            "readChunkHeight",
            "syncHeightmapY",
            "syncBiomeClimateAt"
        );
        Set<String> levelOwners = Set.of(
            "net/minecraft/world/level/Level",
            "net/minecraft/server/level/ServerLevel",
            "net/minecraft/world/level/LevelReader",
            "net/minecraft/world/level/LevelAccessor",
            "net/minecraft/world/level/chunk/ChunkSource",
            "net/minecraft/server/level/ServerChunkCache"
        );
        Set<String> forbidden = Set.of(
            "getChunk",
            "getChunkAt",
            "hasChunk",
            "hasChunkAt",
            "getHeight",
            "getHeightmapPos",
            "getBiome",
            "isRainingAt",
            "precipitationAt"
        );
        boolean resolveChecksTarget = false;
        boolean resolveCallsGetChunkNow = false;
        boolean readCallsChunkGetHeight = false;
        boolean readFlushesStaged = false;
        boolean hmUsesResolve = false;
        boolean hmUsesRead = false;
        boolean bcUsesResolve = false;
        boolean bcCallsChunkGetBiome = false;
        boolean bcUsesRead = false;
        for (MethodModel mm : cm.methods()) {
            String mn = mm.methodName().stringValue();
            if (!checked.contains(mn) || mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement ce : mm.code().get()) {
                if (!(ce instanceof InvokeInstruction inv)) {
                    continue;
                }
                String owner = inv.owner().asInternalName();
                String name = inv.name().stringValue();
                if (levelOwners.contains(owner)) {
                    check(!forbidden.contains(name),
                        "i923: Mc264BiomeClimate." + mn + " must not call " + owner + "." + name);
                }
                if ("resolveLoadedChunkForRead".equals(mn)) {
                    if ("com/marrow/mc264/Mc264Adapter".equals(owner) && "activeChunkGenTarget".equals(name)) {
                        resolveChecksTarget = true;
                    } else if ("getChunkNow".equals(name)) {
                        resolveCallsGetChunkNow = true;
                    }
                } else if ("readChunkHeight".equals(mn)) {
                    if ("net/minecraft/world/level/chunk/LevelChunk".equals(owner) && "getHeight".equals(name)) {
                        readCallsChunkGetHeight = true;
                    } else if ("com/marrow/mc264/Mc264StagedChunkGen".equals(owner)
                        && "finishFullChunkGen".equals(name)) {
                        readFlushesStaged = true;
                    }
                } else if ("syncHeightmapY".equals(mn)) {
                    if ("resolveLoadedChunkForRead".equals(name)) hmUsesResolve = true;
                    if ("readChunkHeight".equals(name)) hmUsesRead = true;
                } else if ("syncBiomeClimateAt".equals(mn)) {
                    if ("resolveLoadedChunkForRead".equals(name)) bcUsesResolve = true;
                    if ("net/minecraft/world/level/chunk/LevelChunk".equals(owner) && "getBiome".equals(name)) {
                        bcCallsChunkGetBiome = true;
                    }
                    if ("readChunkHeight".equals(name)) bcUsesRead = true;
                }
            }
        }
        check(resolveChecksTarget && resolveCallsGetChunkNow,
            "i923: resolveLoadedChunkForRead checks activeChunkGenTarget and getChunkNow");
        check(readCallsChunkGetHeight && readFlushesStaged,
            "i923: readChunkHeight calls LevelChunk.getHeight and flushes deferred staged priming");
        check(hmUsesResolve && hmUsesRead,
            "i923: syncHeightmapY uses resolveLoadedChunkForRead and readChunkHeight");
        check(bcUsesResolve && bcCallsChunkGetBiome && bcUsesRead,
            "i923: syncBiomeClimateAt uses resolveLoadedChunkForRead, LevelChunk.getBiome, and readChunkHeight");
    }

    private static void checkDustScaleBytecodeContract() {
        ClassModel ei = readClassModel("com/marrow/mc264/Mc264EntityInspect.class");
        boolean sawThreeArg = false;
        boolean sawTwoArg = false;
        boolean sawLushr = false;
        for (MethodModel mm : ei.methods()) {
            if (!"handleSpawnParticle".equals(mm.methodName().stringValue())) {
                continue;
            }
            for (CodeElement el : mm.code().orElseThrow()) {
                if (el instanceof java.lang.classfile.Instruction ins && ins.opcode() == Opcode.LUSHR) {
                    sawLushr = true;
                } else if (el instanceof InvokeInstruction inv
                    && "toParticleOptions".equals(inv.name().stringValue())) {
                    String desc = inv.typeSymbol().descriptorString();
                    if ("(Lnet/minecraft/core/particles/ParticleType;II)Lnet/minecraft/core/particles/ParticleOptions;".equals(desc)) {
                        sawThreeArg = true;
                    } else if ("(Lnet/minecraft/core/particles/ParticleType;I)Lnet/minecraft/core/particles/ParticleOptions;".equals(desc)) {
                        sawTwoArg = true;
                    }
                }
            }
        }
        check(sawThreeArg && !sawTwoArg && sawLushr,
            "i1044: Mc264EntityInspect.handleSpawnParticle passes high 32 bits of extra to 3-arg toParticleOptions");

        ClassModel cp = readClassModel("com/marrow/mc264/Mc264ClientParticles.class");
        boolean sawDelegate = false;
        boolean sawDirectTwoArg = false;
        for (MethodModel mm : cp.methods()) {
            if (!"resolveParticleOptions".equals(mm.methodName().stringValue())) {
                continue;
            }
            for (CodeElement el : mm.code().orElseThrow()) {
                if (el instanceof InvokeInstruction inv) {
                    if ("resolveTypedParticleOptions".equals(inv.name().stringValue())) {
                        sawDelegate = true;
                    } else if ("toParticleOptions".equals(inv.name().stringValue())) {
                        sawDirectTwoArg = true;
                    }
                }
            }
        }
        check(sawDelegate && !sawDirectTwoArg,
            "i1044: Mc264ClientParticles.resolveParticleOptions delegates to resolveTypedParticleOptions");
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
            // Issue #1078: real SoundEvent Holder hashing (direct + registered) and finite-check rejection.
            net.minecraft.resources.Identifier shieldId =
                net.minecraft.resources.Identifier.withDefaultNamespace("item.shield.break");
            net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> directShield =
                net.minecraft.core.Holder.direct(
                    net.minecraft.sounds.SoundEvent.createVariableRangeEvent(shieldId));
            long expectedShield = Xxh64.hash("minecraft:item.shield.break");
            checkEq(expectedShield, Mc264ClientParticles.hashSoundHolder(directShield),
                "i1078: direct SoundEvent holder hashes to xxh64(minecraft:item.shield.break)");
            java.util.Optional<net.minecraft.core.Holder.Reference<net.minecraft.sounds.SoundEvent>> regShield =
                net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.get(shieldId);
            check(regShield.isPresent(), "i1078: registered item.shield.break present");
            checkEq(expectedShield, Mc264ClientParticles.hashSoundHolder(regShield.get()),
                "i1078: registered SoundEvent holder hashes to xxh64(minecraft:item.shield.break)");
            Mc264ClientParticles.reset();
            check(!Mc264ClientParticles.recordClientSound(directShield, net.minecraft.sounds.SoundSource.PLAYERS, Double.NaN, 64.0, 0.0, 1f, 1f),
                "i1078: non-null holder with NaN x dropped");
            check(!Mc264ClientParticles.recordClientSound(directShield, net.minecraft.sounds.SoundSource.PLAYERS, 0.0, 64.0, 0.0, Float.NEGATIVE_INFINITY, 1f),
                "i1078: non-null holder with -Inf volume dropped");
            check(!Mc264ClientParticles.recordClientSound(directShield, net.minecraft.sounds.SoundSource.PLAYERS, 0.0, 64.0, 0.0, 1f, Float.NaN),
                "i1078: non-null holder with NaN pitch dropped");
            check(Mc264ClientParticles.recordClientSound(regShield.get(), net.minecraft.sounds.SoundSource.PLAYERS, 2.5, 64.0, -3.5, 0.8f, 1.0f),
                "i1078: valid registered SoundEvent recorded");
            byte[] bsOut = new byte[4 + 2 * ClientVfxCodec.CLIENT_SND_EVENT_BYTES];
            Mc264BiomeClimate.readSoundEvents(0L, 2, bsOut, bsOut.length);
            checkEq(1, PlayerOpsCodec.le32(bsOut, 0), "i1078: only valid sound recorded");
            checkEq(expectedShield, PlayerOpsCodec.le64(bsOut, 12), "i1078: recorded hash matches");
            checkEq(7, bsOut[52] & 0xFF, "i1078: recorded category PLAYERS (7)");
            Mc264ClientParticles.reset();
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

            testIssue1044DustParticleScale();

            try {
                testIssue923ChunkGenHeightmapAndBiome(worldLookup);
            } catch (Exception e) {
                throw new AssertionError("[Mc264PillarJPr2Test] i923 runtime check failed", e);
            }
        }

        private static long packDustExtra(int rgba, int scaleBits) {
            return (Integer.toUnsignedLong(scaleBits) << 32) | Integer.toUnsignedLong(rgba);
        }

        private static void checkDust(
            net.minecraft.core.particles.ParticleOptions opts,
            float expR, float expG, float expB, float expScale, String msg
        ) {
            check(opts instanceof net.minecraft.core.particles.DustParticleOptions, msg + ": is DustParticleOptions");
            var dust = (net.minecraft.core.particles.DustParticleOptions) opts;
            var col = dust.getColor();
            check(Math.abs(col.x - expR) < 1e-4f && Math.abs(col.y - expG) < 1e-4f && Math.abs(col.z - expB) < 1e-4f,
                msg + ": color=" + col.x + "," + col.y + "," + col.z);
            checkEq(Float.floatToRawIntBits(expScale), Float.floatToRawIntBits(dust.getScale()), msg + ": scale");
        }

        private static void testIssue1044DustParticleScale() {
            var dustType = net.minecraft.core.particles.ParticleTypes.DUST;
            float min = net.minecraft.core.particles.ScalableParticleOptionsBase.MIN_SCALE;
            float max = net.minecraft.core.particles.ScalableParticleOptionsBase.MAX_SCALE;

            // 2-arg overload keeps scale 1.0f (including 0xFFFF_FFFF without sign-extension).
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0xFF00_00FF), 1f, 0f, 0f, 1.0f, "i1044: 2-arg red");
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0xFFFF_FFFF), 1f, 1f, 1f, 1.0f, "i1044: 2-arg white");

            // 3-arg overload (used by WorldWrite.spawn_particle and Gpu.spawn_client_particle).
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0xFF00_00FF, 0), 1f, 0f, 0f, 1.0f, "i1044: 0 bits");
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0xFF00_0000, Float.floatToRawIntBits(3.0f)),
                1f, 0f, 0f, 3.0f, "i1044: scale 3.0 alpha ignored");
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0x00FF_00FF, Float.floatToRawIntBits(-0.0f)),
                0f, 1f, 0f, 1.0f, "i1044: -0.0 -> 1.0");
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0x00FF_00FF, Float.floatToRawIntBits(-2.0f)),
                0f, 1f, 0f, 1.0f, "i1044: -2.0 -> 1.0");
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0x00FF_00FF, Float.floatToRawIntBits(Float.NaN)),
                0f, 1f, 0f, 1.0f, "i1044: NaN -> 1.0");
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0x00FF_00FF, Float.floatToRawIntBits(Float.POSITIVE_INFINITY)),
                0f, 1f, 0f, 1.0f, "i1044: +Inf -> 1.0");
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0x00FF_00FF, Float.floatToRawIntBits(Float.NEGATIVE_INFINITY)),
                0f, 1f, 0f, 1.0f, "i1044: -Inf -> 1.0");
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0x0000_FFFF, Float.floatToRawIntBits(0.001f)),
                0f, 0f, 1f, min, "i1044: 0.001 -> MIN_SCALE");
            checkDust(Mc264Adapter.toParticleOptions(dustType, 0x0000_FFFF, Float.floatToRawIntBits(9.0f)),
                0f, 0f, 1f, max, "i1044: 9.0 -> MAX_SCALE");

            // Unhandled dust_color_transition stays null; other particles ignore dustScaleBits.
            check(Mc264Adapter.toParticleOptions(
                net.minecraft.core.particles.ParticleTypes.DUST_COLOR_TRANSITION,
                0xFF00_00FF, Float.floatToRawIntBits(2.0f)) == null,
                "i1044: dust_color_transition unchanged (null)");
            var ef = Mc264Adapter.toParticleOptions(
                net.minecraft.core.particles.ParticleTypes.EFFECT,
                0xFF00_00FF, Float.floatToRawIntBits(2.5f));
            check(ef instanceof net.minecraft.core.particles.SpellParticleOption spo && spo.getPower() == 1.0f,
                "i1044: EFFECT ignores dustScaleBits");

            // Client path: applied with or without PARTICLE_FLAG_TINT, skipped when PARTICLE_FLAG_WIND_COUPLED is set.
            long red3 = packDustExtra(0xFF00_00FF, Float.floatToRawIntBits(3.0f));
            long green25 = packDustExtra(0x00FF_00FF, Float.floatToRawIntBits(2.5f));
            checkDust(Mc264ClientParticles.resolveTypedParticleOptions(dustType, red3, 0),
                1f, 0f, 0f, 3.0f, "i1044: client flags=0");
            checkDust(Mc264ClientParticles.resolveTypedParticleOptions(dustType, green25, ClientVfxCodec.PARTICLE_FLAG_TINT),
                0f, 1f, 0f, 2.5f, "i1044: client TINT");
            checkDust(Mc264ClientParticles.resolveTypedParticleOptions(
                dustType, 0x0000_0000_0000_FFFFL, ClientVfxCodec.PARTICLE_FLAG_TINT),
                0f, 0f, 1f, 1.0f, "i1044: client TINT zero hi");
            int tintWind = ClientVfxCodec.PARTICLE_FLAG_TINT | ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED;
            checkDust(Mc264ClientParticles.resolveTypedParticleOptions(dustType, green25, tintWind),
                0f, 1f, 0f, 1.0f, "i1044: client TINT+WIND_COUPLED skips dust scale");
            checkEq(Float.floatToRawIntBits(2.5f),
                Float.floatToRawIntBits(ClientVfxCodec.decodeWindScale(green25, tintWind)),
                "i1044: client TINT+WIND_COUPLED keeps wind scale 2.5");
            checkDust(Mc264ClientParticles.resolveTypedParticleOptions(
                dustType, red3, ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED),
                1f, 0f, 0f, 1.0f, "i1044: client WIND_COUPLED skips dust scale");
            checkDust(Mc264ClientParticles.resolveTypedParticleOptions(
                dustType, packDustExtra(0xFF00_00FF, Float.floatToRawIntBits(Float.NaN)), ClientVfxCodec.PARTICLE_FLAG_TINT),
                1f, 0f, 0f, 1.0f, "i1044: client TINT NaN -> 1.0");
            checkDust(Mc264ClientParticles.resolveTypedParticleOptions(
                dustType, packDustExtra(0xFF00_00FF, Float.floatToRawIntBits(10.0f)), ClientVfxCodec.PARTICLE_FLAG_TINT),
                1f, 0f, 0f, max, "i1044: client TINT 10.0 -> MAX_SCALE");
            checkDust(Mc264ClientParticles.resolveTypedParticleOptions(
                dustType, packDustExtra(0xFF00_00FF, Float.floatToRawIntBits(0.001f)), ClientVfxCodec.PARTICLE_FLAG_TINT),
                1f, 0f, 0f, min, "i1044: client TINT 0.001 -> MIN_SCALE");
            var leaf = Mc264ClientParticles.resolveTypedParticleOptions(
                net.minecraft.core.particles.ParticleTypes.TINTED_LEAVES, green25, ClientVfxCodec.PARTICLE_FLAG_TINT);
            check(leaf instanceof net.minecraft.core.particles.ColorParticleOption cpo
                && cpo.getRed() == 0f && cpo.getGreen() == 1f && cpo.getBlue() == 0f && cpo.getAlpha() == 1f,
                "i1044: client TINTED_LEAVES ignores high bits");
            check(Mc264ClientParticles.resolveTypedParticleOptions(
                net.minecraft.core.particles.ParticleTypes.FLAME, red3, ClientVfxCodec.PARTICLE_FLAG_TINT) == null,
                "i1044: client TINT on FLAME stays null");
            check(Mc264ClientParticles.resolveTypedParticleOptions(null, red3, 0) == null,
                "i1044: client null type returns null");
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;
            boolean allowSyncGetChunk;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public boolean hasChunk(int cx, int cz) {
                if (!allowSyncGetChunk) {
                    throw new AssertionError("i923: unexpected hasChunk(" + cx + ", " + cz + ")");
                }
                return loaded.containsKey(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx,
                int cz,
                net.minecraft.world.level.chunk.status.ChunkStatus status,
                boolean load
            ) {
                if (!allowSyncGetChunk) {
                    throw new AssertionError("i923: unexpected synchronous getChunk(" + cx + ", " + cz + ")");
                }
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }
        }

        private static final class StubServerLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            StubChunkCache cache;
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            int minY;
            int height;
            int seaLevel;
            boolean raining;
            boolean skyVisible;
            boolean weatherEnabled;
            boolean allowVanillaGetHeight;

            StubServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public net.minecraft.server.MinecraftServer getServer() {
                return srv;
            }

            @Override
            public net.minecraft.server.level.ServerChunkCache getChunkSource() {
                return cache;
            }

            @Override
            public net.minecraft.world.level.chunk.PalettedContainerFactory palettedContainerFactory() {
                return pcf;
            }

            @Override
            public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() {
                return dimKey;
            }

            @Override
            public int getMinY() {
                return minY;
            }

            @Override
            public int getHeight() {
                return height;
            }

            @Override
            public int getSeaLevel() {
                return seaLevel;
            }

            @Override
            public boolean isRaining() {
                return raining;
            }

            @Override
            public boolean canSeeSky(net.minecraft.core.BlockPos pos) {
                return skyVisible;
            }

            @Override
            public boolean canHaveWeather() {
                return weatherEnabled;
            }

            @Override
            public int getHeight(net.minecraft.world.level.levelgen.Heightmap.Types type, int x, int z) {
                if (!allowVanillaGetHeight) {
                    throw new AssertionError("i923: unexpected Level.getHeight(" + type + ", " + x + ", " + z + ")");
                }
                return super.getHeight(type, x, z);
            }

            @Override
            public net.minecraft.core.BlockPos getHeightmapPos(
                net.minecraft.world.level.levelgen.Heightmap.Types type,
                net.minecraft.core.BlockPos pos
            ) {
                throw new AssertionError("i923: unexpected Level.getHeightmapPos(" + type + ", " + pos + ")");
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("i923: unexpected Level.getChunkAt(" + pos + ")");
            }

            @Override
            public net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> getBiome(int x, int y, int z) {
                throw new AssertionError("i923: unexpected Level.getBiome(" + x + ", " + y + ", " + z + ")");
            }

            @Override
            public boolean isRainingAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("i923: unexpected Level.isRainingAt(" + pos + ")");
            }

            @Override
            public net.minecraft.world.level.biome.Biome.Precipitation precipitationAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("i923: unexpected Level.precipitationAt(" + pos + ")");
            }
        }

        private static final class EmptyStubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            EmptyStubChunk(net.minecraft.world.level.Level lvl, net.minecraft.world.level.ChunkPos pos) {
                super(lvl, pos);
            }

            @Override
            public boolean isEmpty() {
                return true;
            }
        }

        private static void setHeightmapValues(
            net.minecraft.world.level.chunk.ChunkAccess chunk,
            net.minecraft.world.level.levelgen.Heightmap.Types type,
            int... lxLzFirstAvail
        ) {
            int bits = net.minecraft.util.Mth.ceillog2(chunk.getHeight() + 1);
            net.minecraft.util.SimpleBitStorage storage = new net.minecraft.util.SimpleBitStorage(bits, 256);
            int minY = chunk.getMinY();
            for (int i = 0; i < lxLzFirstAvail.length; i += 3) {
                int lx = lxLzFirstAvail[i];
                int lz = lxLzFirstAvail[i + 1];
                int firstAvail = lxLzFirstAvail[i + 2];
                storage.set(lx + lz * 16, firstAvail - minY);
            }
            chunk.setHeightmap(type, storage.getRaw());
        }

        private static void assertHeightmapSome(
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter ad,
            int dim,
            int x,
            int z,
            int kind,
            int expectedY,
            String msg
        ) {
            byte[] out = new byte[5];
            int rc = Mc264BiomeClimate.handleSyncCall(
                srv, ad, ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y, heightmapReq(dim, x, z, kind), 16, out, 5);
            checkEq(5, rc, msg + " rc");
            checkEq(1, out[0] & 0xFF, msg + " present");
            checkEq(expectedY, PlayerOpsCodec.le32(out, 1), msg + " y");
        }

        private static void assertHeightmapNone(
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter ad,
            int dim,
            int x,
            int z,
            int kind,
            String msg
        ) {
            byte[] out = new byte[5];
            out[0] = 1;
            int rc = Mc264BiomeClimate.handleSyncCall(
                srv, ad, ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y, heightmapReq(dim, x, z, kind), 16, out, 5);
            checkEq(5, rc, msg + " rc");
            checkEq(0, out[0] & 0xFF, msg + " absent");
            checkEq(0, PlayerOpsCodec.le32(out, 1), msg + " zeroed y");
        }

        private static void deleteRecursive(Path root) {
            if (root == null || !Files.exists(root)) return;
            try (Stream<Path> walk = Files.walk(root)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            } catch (IOException ignored) {}
        }

        private static void testIssue923ChunkGenHeightmapAndBiome(
            net.minecraft.core.HolderLookup.Provider worldLookup
        ) throws Exception {
            var biomeLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var biomeReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
            var plains = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.PLAINS,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            var forest = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.FOREST,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.FOREST).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            var snowy = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.SNOWY_PLAINS,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.SNOWY_PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            var desert = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.DESERT,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.DESERT).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            biomeReg.freeze();
            var pcf = net.minecraft.world.level.chunk.PalettedContainerFactory.create(biomeReg);

            Path tmp = Files.createTempDirectory("marrow-mc264-i923-hm-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field targetField = Mc264Adapter.class.getDeclaredField("activeChunkGenTarget");
            targetField.setAccessible(true);
            Field clientLookupField = Mc264BiomeClimate.class.getDeclaredField("clientLookup");
            clientLookupField.setAccessible(true);
            Object prevClientLookup = clientLookupField.get(null);
            Field fullModField = Mc264StagedChunkGen.class.getDeclaredField("FULL_CHUNK_MODIFIED");
            fullModField.setAccessible(true);
            @SuppressWarnings("unchecked")
            ThreadLocal<Boolean> fullChunkModified = (ThreadLocal<Boolean>) fullModField.get(null);
            try {
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                Field unsafeField = unsafeCls.getDeclaredField("theUnsafe");
                unsafeField.setAccessible(true);
                Object unsafe = unsafeField.get(null);
                Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

                var server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
                threadField.setAccessible(true);
                threadField.set(server, Thread.currentThread());

                StubChunkCache owCache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
                owCache.loaded = new HashMap<>();
                StubServerLevel overworld = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
                overworld.srv = server;
                overworld.cache = owCache;
                overworld.pcf = pcf;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;
                overworld.minY = -64;
                overworld.height = 384;
                overworld.seaLevel = 63;
                overworld.weatherEnabled = true;

                StubChunkCache netherCache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
                netherCache.loaded = new HashMap<>();
                StubServerLevel nether = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
                nether.srv = server;
                nether.cache = netherCache;
                nether.pcf = pcf;
                nether.dimKey = net.minecraft.world.level.Level.NETHER;
                nether.minY = 0;
                nether.height = 256;
                nether.seaLevel = 32;

                Map<Object, Object> levels = new LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
                levels.put(net.minecraft.world.level.Level.NETHER, nether);
                Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
                levelsField.setAccessible(true);
                levelsField.set(server, levels);
                serverField.set(adapter, server);

                // Promote a real ProtoChunk -> LevelChunk at negative coords (-3, -1): x in [-48,-33], z in [-16,-1].
                var cp = new net.minecraft.world.level.ChunkPos(-3, -1);
                var proto = new net.minecraft.world.level.chunk.ProtoChunk(
                    cp, net.minecraft.world.level.chunk.UpgradeData.EMPTY, overworld, pcf, null);
                var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
                proto.getSection(proto.getSectionIndex(63)).setBlockState(15, 63 & 15, 15, stone, false);
                proto.getSection(proto.getSectionIndex(70)).setBlockState(0, 70 & 15, 0, stone, false);
                net.minecraft.world.level.levelgen.Heightmap.primeHeightmaps(
                    proto, EnumSet.of(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE));
                // Set distinct primed values for the other 3 FINAL_HEIGHTMAPS (independent of unbound block tags).
                setHeightmapValues(proto, net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR,
                    15, 15, 58, 0, 0, 66);
                setHeightmapValues(proto, net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                    15, 15, 64, 0, 0, 75);
                setHeightmapValues(proto, net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                    15, 15, 61, 0, 0, 69);
                proto.fillBiomes((bx, by, bz) -> {
                    if (bx == -33 && bz == -1) return forest;
                    if (bx == -48 && bz == -16) return snowy;
                    if (bx == -40 && bz == -8) return desert;
                    return plains;
                });

                var promoting = new net.minecraft.world.level.chunk.LevelChunk(overworld, proto, null);
                for (var t : new net.minecraft.world.level.levelgen.Heightmap.Types[] {
                    net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,
                    net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR,
                    net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                    net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES
                }) {
                    check(promoting.hasPrimedHeightmap(t), "i923: promoted LevelChunk has primed " + t);
                }
                check(!promoting.hasPrimedHeightmap(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG),
                    "i923: promoted LevelChunk drops WORLD_SURFACE_WG");
                check(!promoting.hasPrimedHeightmap(net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG),
                    "i923: promoted LevelChunk drops OCEAN_FLOOR_WG");

                // 1. Before activeChunkGenTarget is set, promoting chunk is invisible to getChunkNow -> None.
                assertHeightmapNone(server, adapter, 0, -33, -1,
                    ClientVfxCodec.HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES, "i923: unloaded before HOOK_CHUNK_GEN");

                // 2. During HOOK_CHUNK_GEN (absent from getChunkNow): all 4 FINAL_HEIGHTMAPS + negative local coords.
                targetField.set(adapter, promoting);
                assertHeightmapSome(server, adapter, 0, -33, -1,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, 64, "i923: (-33,-1) WORLD_SURFACE");
                assertHeightmapSome(server, adapter, 0, -33, -1,
                    ClientVfxCodec.HEIGHTMAP_OCEAN_FLOOR, 58, "i923: (-33,-1) OCEAN_FLOOR");
                assertHeightmapSome(server, adapter, 0, -33, -1,
                    ClientVfxCodec.HEIGHTMAP_MOTION_BLOCKING, 64, "i923: (-33,-1) MOTION_BLOCKING");
                assertHeightmapSome(server, adapter, 0, -33, -1,
                    ClientVfxCodec.HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES, 61, "i923: (-33,-1) MOTION_BLOCKING_NO_LEAVES");
                assertHeightmapSome(server, adapter, 0, -48, -16,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, 71, "i923: (-48,-16) WORLD_SURFACE");
                assertHeightmapSome(server, adapter, 0, -48, -16,
                    ClientVfxCodec.HEIGHTMAP_OCEAN_FLOOR, 66, "i923: (-48,-16) OCEAN_FLOOR");
                assertHeightmapSome(server, adapter, 0, -48, -16,
                    ClientVfxCodec.HEIGHTMAP_MOTION_BLOCKING, 75, "i923: (-48,-16) MOTION_BLOCKING");
                assertHeightmapSome(server, adapter, 0, -48, -16,
                    ClientVfxCodec.HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES, 69, "i923: (-48,-16) MOTION_BLOCKING_NO_LEAVES");
                // All-air column returns minY (-64), matching Level.getHeight (getHeight == -65, +1 == -64).
                assertHeightmapSome(server, adapter, 0, -40, -8,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, -64, "i923: empty column returns minY");
                // *_WG kinds still return None during HOOK_CHUNK_GEN.
                assertHeightmapNone(server, adapter, 0, -33, -1,
                    WorldGenCodec.HEIGHTMAP_WORLD_SURFACE_WG, "i923: WORLD_SURFACE_WG rejected");
                assertHeightmapNone(server, adapter, 0, -33, -1,
                    WorldGenCodec.HEIGHTMAP_OCEAN_FLOOR_WG, "i923: OCEAN_FLOOR_WG rejected");

                // 3. Unloaded neighbor, loaded neighbor, and same (cx, cz) in a different dimension.
                assertHeightmapNone(server, adapter, 0, -32, -1,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, "i923: unloaded neighbor (-2,-1)");
                assertHeightmapNone(server, adapter, -1, -33, -1,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, "i923: different dim same chunk");

                var neighborPos = new net.minecraft.world.level.ChunkPos(-2, -1);
                var neighbor = new net.minecraft.world.level.chunk.LevelChunk(overworld, neighborPos);
                setHeightmapValues(neighbor, net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,
                    0, 15, 92);
                owCache.loaded.put(neighborPos.pack(), neighbor);
                assertHeightmapSome(server, adapter, 0, -32, -1,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, 92, "i923: loaded neighbor (-2,-1)");

                // 4. MAX_LEVEL_SIZE boundary matches Level.getHeight (seaLevel + 1).
                int edgeX = net.minecraft.world.level.Level.MAX_LEVEL_SIZE;
                var edgePos = new net.minecraft.world.level.ChunkPos(edgeX >> 4, 0);
                var edgeChunk = new net.minecraft.world.level.chunk.LevelChunk(overworld, edgePos);
                setHeightmapValues(edgeChunk, net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,
                    0, 0, 120);
                owCache.loaded.put(edgePos.pack(), edgeChunk);
                assertHeightmapSome(server, adapter, 0, edgeX, 0,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, 64, "i923: +MAX_LEVEL_SIZE returns seaLevel+1");
                int negEdgeX = -net.minecraft.world.level.Level.MAX_LEVEL_SIZE - 1;
                var negEdgePos = new net.minecraft.world.level.ChunkPos(negEdgeX >> 4, 0);
                var negEdgeChunk = new net.minecraft.world.level.chunk.LevelChunk(overworld, negEdgePos);
                owCache.loaded.put(negEdgePos.pack(), negEdgeChunk);
                assertHeightmapSome(server, adapter, 0, negEdgeX, 0,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, 64, "i923: -MAX_LEVEL_SIZE-1 returns seaLevel+1");

                // 5. Empty LevelChunk is treated as unloaded (both in getChunkNow and as target).
                var emptyPos = new net.minecraft.world.level.ChunkPos(5, 5);
                var emptyChunk = new EmptyStubChunk(overworld, emptyPos);
                owCache.loaded.put(emptyPos.pack(), emptyChunk);
                assertHeightmapNone(server, adapter, 0, 80, 80,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, "i923: empty loaded chunk -> None");
                targetField.set(adapter, emptyChunk);
                assertHeightmapNone(server, adapter, 0, 80, 80,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, "i923: empty active target -> None");
                targetField.set(adapter, promoting);

                // 6. syncBiomeClimateAt on activeChunkGenTarget (no Level.getBiome / isRainingAt / getHeight).
                byte[] bcOut = new byte[1 + ClientVfxCodec.BIOME_CLIMATE_BYTES];
                overworld.raining = true;
                overworld.skyVisible = true;
                // MOTION_BLOCKING at (-33, -1) is 64: y=64 is raining, y=63 is sheltered.
                int rc = Mc264BiomeClimate.handleSyncCall(
                    server, adapter, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT,
                    biomeClimateReq(0, -33, 64, -1), 16, bcOut, bcOut.length);
                checkEq(bcOut.length, rc, "i923: biome forest y=64 rc");
                checkEq(1, bcOut[0] & 0xFF, "i923: biome forest y=64 present");
                checkEq(ClientVfxCodec.PRECIP_RAIN, bcOut[1] & 0xFF, "i923: biome forest precip RAIN");
                int expectedFlags = ClientVfxCodec.CLIMATE_FLAG_WARM_ENOUGH_TO_RAIN
                    | ClientVfxCodec.CLIMATE_FLAG_HAS_PRECIPITATION
                    | ClientVfxCodec.CLIMATE_FLAG_IS_RAINING_AT
                    | ClientVfxCodec.CLIMATE_FLAG_CAN_HAVE_WEATHER;
                checkEq(expectedFlags, bcOut[2] & 0xFF, "i923: biome forest y=64 flags");
                checkEq(63, PlayerOpsCodec.le32(bcOut, 1 + 8), "i923: biome forest seaLevel");
                checkEq(Xxh64.hash("minecraft:forest"), PlayerOpsCodec.le64(bcOut, 1 + 32),
                    "i923: biome forest hash");

                rc = Mc264BiomeClimate.handleSyncCall(
                    server, adapter, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT,
                    biomeClimateReq(0, -33, 63, -1), 16, bcOut, bcOut.length);
                checkEq(bcOut.length, rc, "i923: biome forest y=63 rc");
                check((bcOut[2] & ClientVfxCodec.CLIMATE_FLAG_IS_RAINING_AT) == 0,
                    "i923: below MOTION_BLOCKING is not raining");

                overworld.skyVisible = false;
                Mc264BiomeClimate.handleSyncCall(
                    server, adapter, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT,
                    biomeClimateReq(0, -33, 64, -1), 16, bcOut, bcOut.length);
                check((bcOut[2] & ClientVfxCodec.CLIMATE_FLAG_IS_RAINING_AT) == 0,
                    "i923: !canSeeSky is not raining");

                overworld.skyVisible = true;
                overworld.raining = false;
                Mc264BiomeClimate.handleSyncCall(
                    server, adapter, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT,
                    biomeClimateReq(0, -33, 64, -1), 16, bcOut, bcOut.length);
                check((bcOut[2] & ClientVfxCodec.CLIMATE_FLAG_IS_RAINING_AT) == 0,
                    "i923: !isRaining is not raining");

                overworld.raining = true;
                Mc264BiomeClimate.handleSyncCall(
                    server, adapter, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT,
                    biomeClimateReq(0, -48, 100, -16), 16, bcOut, bcOut.length);
                checkEq(ClientVfxCodec.PRECIP_SNOW, bcOut[1] & 0xFF, "i923: snowy_plains precip SNOW");
                check((bcOut[2] & ClientVfxCodec.CLIMATE_FLAG_IS_RAINING_AT) == 0,
                    "i923: snowy_plains is not raining");
                checkEq(Xxh64.hash("minecraft:snowy_plains"), PlayerOpsCodec.le64(bcOut, 1 + 32),
                    "i923: snowy_plains hash");

                Mc264BiomeClimate.handleSyncCall(
                    server, adapter, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT,
                    biomeClimateReq(0, -40, 100, -8), 16, bcOut, bcOut.length);
                checkEq(ClientVfxCodec.PRECIP_NONE, bcOut[1] & 0xFF, "i923: desert precip NONE");
                check((bcOut[2] & ClientVfxCodec.CLIMATE_FLAG_IS_RAINING_AT) == 0,
                    "i923: desert is not raining");

                // Out-of-build-height Y clamps cleanly inside ChunkAccess.getBiome.
                for (int oobY : new int[] { -100, 500 }) {
                    rc = Mc264BiomeClimate.handleSyncCall(
                        server, adapter, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT,
                        biomeClimateReq(0, -33, oobY, -1), 16, bcOut, bcOut.length);
                    checkEq(bcOut.length, rc, "i923: biome oobY=" + oobY + " rc");
                    checkEq(Xxh64.hash("minecraft:forest"), PlayerOpsCodec.le64(bcOut, 1 + 32),
                        "i923: biome oobY=" + oobY + " clamped");
                }
                // Unloaded and cross-dimension biome_climate_at return None.
                checkEq(1, Mc264BiomeClimate.handleSyncCall(
                    server, adapter, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT,
                    biomeClimateReq(0, 160, 64, 0), 16, bcOut, bcOut.length), "i923: biome unloaded rc");
                checkEq(0, bcOut[0], "i923: biome unloaded None");
                checkEq(1, Mc264BiomeClimate.handleSyncCall(
                    server, adapter, ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT,
                    biomeClimateReq(-1, -33, 64, -1), 16, bcOut, bcOut.length), "i923: biome other dim rc");
                checkEq(0, bcOut[0], "i923: biome other dim None");

                // 7. Client-thread caller never reads server's activeChunkGenTarget.
                StubChunkCache clientCache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
                clientCache.loaded = new HashMap<>();
                StubServerLevel clientLvl = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
                clientLvl.cache = clientCache;
                clientLvl.pcf = pcf;
                clientLvl.minY = -64;
                clientLvl.height = 384;
                clientLvl.seaLevel = 63;
                threadField.set(server, new Thread("other-server-thread"));
                Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
                    @Override public boolean isClientThread() { return true; }
                    @Override public net.minecraft.world.level.Level clientLevelForDim(int d) {
                        return d == 0 ? overworld : clientLvl;
                    }
                    @Override public net.minecraft.world.entity.Entity clientEntityById(int id) { return null; }
                    @Override public int[] sampleBlendedBiomeColors(int d, net.minecraft.core.BlockPos p) {
                        return null;
                    }
                    @Override public boolean isNearLocalPlayer(int d, int x, int y, int z, double r2) {
                        return false;
                    }
                });
                // Even when clientLevelForDim returns the same Level reference, isClient=true ignores activeChunkGenTarget.
                assertHeightmapNone(server, adapter, 0, -33, -1,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, "i923: client thread ignores activeChunkGenTarget");
                assertHeightmapSome(server, adapter, 0, -32, -1,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, 92, "i923: client thread reads loaded chunk");
                threadField.set(server, Thread.currentThread());

                // 8. Exact parity with vanilla Level.getHeight once the chunk is published to getChunkNow.
                targetField.set(adapter, null);
                owCache.loaded.put(cp.pack(), promoting);
                owCache.allowSyncGetChunk = true;
                overworld.allowVanillaGetHeight = true;
                int[] kinds = {
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE,
                    ClientVfxCodec.HEIGHTMAP_OCEAN_FLOOR,
                    ClientVfxCodec.HEIGHTMAP_MOTION_BLOCKING,
                    ClientVfxCodec.HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES
                };
                var types = new net.minecraft.world.level.levelgen.Heightmap.Types[] {
                    net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,
                    net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR,
                    net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                    net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES
                };
                for (int i = 0; i < kinds.length; i++) {
                    int vanillaY = overworld.getHeight(types[i], -33, -1);
                    overworld.allowVanillaGetHeight = false;
                    owCache.allowSyncGetChunk = false;
                    assertHeightmapSome(server, adapter, 0, -33, -1, kinds[i], vanillaY,
                        "i923: parity with Level.getHeight for " + types[i]);
                    overworld.allowVanillaGetHeight = true;
                    owCache.allowSyncGetChunk = true;
                }
                int vanillaEmpty = overworld.getHeight(types[0], -40, -8);
                checkEq(-64, vanillaEmpty, "i923: vanilla empty column is -64");
                int vanillaEdge = overworld.getHeight(types[0], edgeX, 0);
                checkEq(64, vanillaEdge, "i923: vanilla +MAX_LEVEL_SIZE is seaLevel+1");
                overworld.allowVanillaGetHeight = false;
                owCache.allowSyncGetChunk = false;

                // 9. Deferred write_chunk_section heightmap priming flushes before reading activeChunkGenTarget.
                owCache.loaded.remove(cp.pack());
                targetField.set(adapter, promoting);
                promoting.getSection(promoting.getSectionIndex(80)).setBlockState(15, 80 & 15, 15, stone, false);
                fullChunkModified.set(Boolean.TRUE);
                assertHeightmapSome(server, adapter, 0, -33, -1,
                    ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE, 81, "i923: flushes deferred FULL_CHUNK_MODIFIED");
                check(!Boolean.TRUE.equals(fullChunkModified.get()),
                    "i923: FULL_CHUNK_MODIFIED cleared after flush");
            } finally {
                fullChunkModified.set(Boolean.FALSE);
                clientLookupField.set(null, prevClientLookup);
                targetField.set(adapter, null);
                serverField.set(adapter, null);
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }
    }
}
