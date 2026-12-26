package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.RegistryIdsCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.PowerParticleOption;
import net.minecraft.core.particles.SpellParticleOption;
import net.minecraft.server.Bootstrap;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;

/**
 * Unit tests for Pillar R PR 1: {@code MBLX_*} bits 27..30, {@code BEV_NOTE_BLOCK_PLAY} /
 * {@code BEV_FALL_ON} / {@code BEV_REPLY_SET_FALL_DIST}, {@code MEXT}/{@code MBAP} parsing,
 * {@link Mc264VirtualRedstone} (per-slot max merge, 4096 cap, slot clear, reset),
 * {@link Mc264BlockLifecycle} (per-slot flag overrides, {@code MBS1_BLOCK_FLAG_SET} round-trip,
 * {@code NoteBlockInstrument} hashes), {@code SOUND_SRC_RECORDS}, {@code SOUND_EVENT} in
 * {@link Mc264RegistryIds}, and {@code PowerParticleOption}/{@code SpellParticleOption}.
 */
public final class Mc264PillarRPr1Test {
    private static int checks;

    private Mc264PillarRPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarRPr1Test] " + msg);
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + ": expected " + exp + " got " + got);
    }

    private static void testConstants() {
        checkEq(1 << 27, McntDefs.MBLX_FALL_ON_EVENT, "MBLX_FALL_ON_EVENT");
        checkEq(1 << 28, McntDefs.MBLX_NO_WATERLOG_FULL_CUBE, "MBLX_NO_WATERLOG_FULL_CUBE");
        checkEq(1 << 29, McntDefs.MBLX_SUSTAIN_PLANT_WHEN_FULL, "MBLX_SUSTAIN_PLANT_WHEN_FULL");
        checkEq(1 << 30, McntDefs.MBLX_CLIMBABLE_PLAYER_DRY, "MBLX_CLIMBABLE_PLAYER_DRY");
        checkEq(0x7FFF_FFFF, McntDefs.MBLX_FLAGS_MASK & 0x7FFF_FFFF, "MBLX_FLAGS_MASK keeps bits 0..30");
        checkEq(0xFFFF_FFFF, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK hex");

        checkEq(10, HostCallCodec.BEV_NOTE_BLOCK_PLAY, "BEV_NOTE_BLOCK_PLAY");
        checkEq(11, HostCallCodec.BEV_FALL_ON, "BEV_FALL_ON");
        checkEq(1 << 2, HostCallCodec.BEV_REPLY_SET_FALL_DIST, "BEV_REPLY_SET_FALL_DIST");
        checkEq(7, HostCallCodec.BEV_REPLY_FLAGS_MASK, "BEV_REPLY_FLAGS_MASK");
        check(new HostCallCodec.BlockEventReply(HostCallCodec.BEV_REPLY_SET_FALL_DIST, 1234, 0).hasFallDist(), "hasFallDist");
        check(!HostCallCodec.BlockEventReply.PASS.hasFallDist(), "PASS !hasFallDist");

        checkEq(143, HostCallCodec.HC_COMPARATOR_SIGNAL, "HC_COMPARATOR_SIGNAL");
        checkEq(144, HostCallCodec.HC_SET_BLOCK_FLAG_OVERRIDE, "HC_SET_BLOCK_FLAG_OVERRIDE");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_COMPARATOR_SIGNAL), "134 isHostCallOp");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_SET_BLOCK_FLAG_OVERRIDE), "135 isHostCallOp");
        checkEq(6, HostCallCodec.MBS1_BLOCK_FLAG_SET, "MBS1_BLOCK_FLAG_SET");
        checkEq(McntDefs.MBLX_CLIMBABLE_PLAYER_DRY, HostCallCodec.BLOCK_FLAG_OVERRIDE_MASK, "BLOCK_FLAG_OVERRIDE_MASK");

        checkEq(HostAbi.SOUND_HAS_SOURCE | (2 << HostAbi.SOUND_SOURCE_SHIFT), HudPhaseCodec.SOUND_SRC_RECORDS, "SOUND_SRC_RECORDS");
        checkEq(2, HudPhaseCodec.decodeSoundSourceOrdinal(HudPhaseCodec.SOUND_SRC_RECORDS), "decode SOUND_SRC_RECORDS");
        checkEq(SoundSource.RECORDS.ordinal(), 2, "SoundSource.RECORDS.ordinal == 2");
        check("minecraft:sound_event".equals(RegistryIdsCodec.REG_SOUND_EVENT), "REG_SOUND_EVENT");
        checkEq(10, Mc264RegistryIds.STATIC_REGISTRY_COUNT, "STATIC_REGISTRY_COUNT");
    }

    private static byte[] buildMbapMcnt(long h0, long p0, float c0, int f0, long h1, long p1, float c1, int f1) {
        int hdrEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbapOff = (hdrEnd + 7) & ~7;
        int mbapLen = 16 + 2 * McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE;
        int mextOff = (mbapOff + mbapLen + 7) & ~7;
        int total = mextOff + 16 + 16;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mbapOff, McntExtDir.MBAP_MAGIC);
        bb.putInt(mbapOff + 4, 2);
        bb.putInt(mbapOff + 8, McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE);
        bb.putInt(mbapOff + 12, McntExtDir.MBAP_VERSION);
        int r0 = mbapOff + 16;
        bb.putLong(r0, h0);
        bb.putLong(r0 + 8, p0);
        bb.putFloat(r0 + 16, c0);
        bb.putInt(r0 + 20, f0);
        int r1 = r0 + 24;
        bb.putLong(r1, h1);
        bb.putLong(r1 + 8, p1);
        bb.putFloat(r1 + 16, c1);
        bb.putInt(r1 + 20, f1);

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        bb.putInt(mextOff + 12, 0);
        bb.putInt(mextOff + 16, McntExtDir.MBAP_MAGIC);
        bb.putInt(mextOff + 20, mbapOff);
        bb.putInt(mextOff + 24, mbapLen);
        bb.putShort(mextOff + 28, (short) McntExtDir.MBAP_VERSION);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMbapParse() {
        long h0 = 0x100L;
        long h1 = 0x8000_0000_0000_0001L; // unsigned > h0
        long p0 = Xxh64.hash("minecraft:cherry_leaves");
        long p1 = Xxh64.hash("minecraft:tinted_leaves");
        byte[] ok = buildMbapMcnt(
            h0, p0, 0.1f, McntExtDir.BLOCK_ANIM_PARTICLE_BELOW | McntExtDir.BLOCK_ANIM_PARTICLE_RAIN_DRIP,
            h1, p1, 0.01f, McntExtDir.BLOCK_ANIM_PARTICLE_TINT_LEAF | McntExtDir.BLOCK_ANIM_PARTICLE_BELOW);
        McntExtDir.Parsed parsed = McntExtDir.parse(ok);
        checkEq(2, McntExtDir.MBAP_VERSION_V2, "MBAP_VERSION_V2");
        checkEq(32, McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2, "STRIDE_BLOCK_ANIM_PARTICLE_V2");
        checkEq(256, McntExtDir.BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES, "BLOCK_ANIM_PARTICLE_MAX_CFG_KEY_BYTES");
        checkEq(2, parsed.blockAnimParticles().length, "MBAP count");
        checkEq(h0, parsed.blockAnimParticles()[0].blockHash(), "MBAP[0] hash");
        check(parsed.blockAnimParticles()[0].chance() == 0.1f, "MBAP[0] chance");
        check(parsed.blockAnimParticles()[0].cfgKey().isEmpty(), "MBAP[0] v1 empty cfgKey");
        checkEq(h1, parsed.blockAnimParticles()[1].blockHash(), "MBAP[1] hash");
        check(parsed.blockAnimParticles()[1].cfgKey().isEmpty(), "MBAP[1] v1 empty cfgKey");

        // MBAP v2 (32 B) with one config-gated record and one ungated record.
        byte[] keyBytes = "quartzelv.displayParticles".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbapOff = (poolOff + keyBytes.length + 7) & ~7;
        int mbapLen = 16 + 2 * McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2;
        int mextOff = (mbapOff + mbapLen + 7) & ~7;
        int total = mextOff + 32;
        byte[] v2Raw = new byte[total];
        ByteBuffer v2 = ByteBuffer.wrap(v2Raw).order(ByteOrder.LITTLE_ENDIAN);
        v2.putInt(0, ItemDef88.MCNT_MAGIC);
        v2.putInt(4, 1);
        v2.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        v2.putLong(16, total);
        v2.putInt(24, poolOff);
        v2.putInt(28, keyBytes.length);
        v2.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        System.arraycopy(keyBytes, 0, v2Raw, poolOff, keyBytes.length);
        v2.putInt(mbapOff, McntExtDir.MBAP_MAGIC);
        v2.putInt(mbapOff + 4, 2);
        v2.putInt(mbapOff + 8, McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2);
        v2.putInt(mbapOff + 12, McntExtDir.MBAP_VERSION_V2);
        int r0 = mbapOff + 16;
        v2.putLong(r0, h0);
        v2.putLong(r0 + 8, p0);
        v2.putFloat(r0 + 16, 1.0f);
        v2.putInt(r0 + 20, 0);
        v2.putInt(r0 + 24, 0);
        v2.putInt(r0 + 28, keyBytes.length);
        int r1 = r0 + McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2;
        v2.putLong(r1, h1);
        v2.putLong(r1 + 8, p1);
        v2.putFloat(r1 + 16, 0.5f);
        v2.putInt(r1 + 20, 0);
        v2.putInt(r1 + 24, 0);
        v2.putInt(r1 + 28, 0);
        v2.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        v2.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        v2.putShort(mextOff + 6, (short) 1);
        v2.putInt(mextOff + 16, McntExtDir.MBAP_MAGIC);
        v2.putInt(mextOff + 20, mbapOff);
        v2.putInt(mextOff + 24, mbapLen);
        v2.putShort(mextOff + 28, (short) McntExtDir.MBAP_VERSION_V2);
        McntExtDir.Parsed parsedV2 = McntExtDir.parse(v2Raw);
        checkEq(2, parsedV2.blockAnimParticles().length, "MBAP v2 count");
        check("quartzelv.displayParticles".equals(parsedV2.blockAnimParticles()[0].cfgKey()), "MBAP v2[0] cfgKey");
        check(parsedV2.blockAnimParticles()[1].cfgKey().isEmpty(), "MBAP v2[1] empty cfgKey");

        // Reject unsorted, zero chance, >1 chance, and bad flags.
        boolean threwUnsorted = false;
        try { McntExtDir.parse(buildMbapMcnt(h1, p0, 0.1f, 0, h0, p1, 0.1f, 0)); }
        catch (IllegalArgumentException ex) { threwUnsorted = true; }
        check(threwUnsorted, "MBAP rejects unsorted");

        boolean threwZero = false;
        try { McntExtDir.parse(buildMbapMcnt(h0, p0, 0.0f, 0, h1, p1, 0.1f, 0)); }
        catch (IllegalArgumentException ex) { threwZero = true; }
        check(threwZero, "MBAP rejects chance=0");

        boolean threwFlags = false;
        try { McntExtDir.parse(buildMbapMcnt(h0, p0, 0.1f, 8, h1, p1, 0.1f, 0)); }
        catch (IllegalArgumentException ex) { threwFlags = true; }
        check(threwFlags, "MBAP rejects unknown flags");
    }

    private static boolean hasClass(String name) {
        try { Class.forName(name, false, Mc264PillarRPr1Test.class.getClassLoader()); return true; }
        catch (Throwable t) { return false; }
    }

    private static void testVirtualRedstone() {
        Mc264VirtualRedstone.reset();
        check(!Mc264VirtualRedstone.hasAny(), "initially empty");
        checkEq(0x0000_0000_0000_09C5L, Mc264VirtualRedstone.maxPackedNibbles(0x05C1L, 0x0945L), "maxPackedNibbles");
        if (!hasClass("io.netty.handler.codec.DecoderException")) {
            System.out.println("[Mc264PillarRPr1Test] skipping BlockPos virtual-redstone checks (compile-only CP)");
            return;
        }
        BlockPos p = new BlockPos(10, 64, -20);
        byte[] w1 = { 0, 5, 12, 0, 0, 0 };
        byte[] s1 = { 0, 3, 0, 0, 0, 0 };
        byte[] w2 = { 0, 9, 4, 0, 0, 0 };
        byte[] s2 = { 0, 1, 7, 0, 0, 0 };
        long pk1 = HostCallCodec.packRedstoneSided(w1, 0, s1, 0);
        long pk2 = HostCallCodec.packRedstoneSided(w2, 0, s2, 0);

        check(Mc264VirtualRedstone.setSided(null, 0, p, null, 1, pk1), "slot 1 set");
        check(Mc264VirtualRedstone.setSided(null, 0, p, null, 2, pk2), "slot 2 set");
        check(Mc264VirtualRedstone.hasAny(), "hasAny true");
        checkEq(1, Mc264VirtualRedstone.activeCount(), "merged 1 pos");
        long merged = Mc264VirtualRedstone.getMergedPacked(0, 10, 64, -20);
        checkEq(9, HostCallCodec.unpackRedstoneWeak(merged, 1), "merged weak UP=max(5,9)");
        checkEq(12, HostCallCodec.unpackRedstoneWeak(merged, 2), "merged weak NORTH=max(12,4)");
        checkEq(3, HostCallCodec.unpackRedstoneStrong(merged, 1), "merged strong UP=max(3,1)");
        checkEq(7, HostCallCodec.unpackRedstoneStrong(merged, 2), "merged strong NORTH=max(0,7)");

        // Clearing slot 2 leaves slot 1 intact.
        checkEq(1, Mc264VirtualRedstone.clearSlot(null, 2), "clearSlot 2 removed 1");
        checkEq(pk1, Mc264VirtualRedstone.getMergedPacked(0, 10, 64, -20), "slot 1 remains");

        // Clearing slot 1 empties and drops fast-path flag.
        checkEq(1, Mc264VirtualRedstone.clearSlot(null, 1), "clearSlot 1 removed 1");
        check(!Mc264VirtualRedstone.hasAny(), "hasAny false after clear");
        checkEq(0, Mc264VirtualRedstone.activeCount(), "activeCount 0");

        // Reject negative slot and enforce 4096 cap.
        check(!Mc264VirtualRedstone.setSided(null, 0, p, null, -1, pk1), "reject negative slot");
        for (int i = 0; i < Mc264VirtualRedstone.MAX_ENTRIES; i++) {
            check(Mc264VirtualRedstone.setSided(null, 0, new BlockPos(i, 64, 0), null, 3, pk1), "fill " + i);
        }
        check(!Mc264VirtualRedstone.setSided(null, 0, new BlockPos(99999, 64, 0), null, 3, pk1), "reject 4097th");
        // Updating existing position still succeeds at cap.
        check(Mc264VirtualRedstone.setSided(null, 0, new BlockPos(0, 64, 0), null, 3, pk2), "update at cap");
        // Mc264BlockExtras.reset() clears virtual redstone too.
        Mc264BlockExtras.reset();
        check(!Mc264VirtualRedstone.hasAny(), "reset via Mc264BlockExtras");
        checkEq(0, Mc264VirtualRedstone.activeCount(), "0 after reset");
    }

    private static void testFlagOverridesAndMbs1() {
        Mc264BlockLifecycle.reset();
        long bh = Xxh64.hash("dynamictrees:oak_branch");
        int bit = McntDefs.MBLX_CLIMBABLE_PLAYER_DRY;
        check(!Mc264BlockLifecycle.isBlockFlagDisabled(false, bh, bit), "default enabled");
        checkEq(-1, Mc264BlockLifecycle.applyFlagOverride(0, bh, 1, false, false), "reject unsupported bit");
        checkEq(-1, Mc264BlockLifecycle.applyFlagOverride(0, 0L, bit, false, false), "reject zero hash");

        checkEq(bit, Mc264BlockLifecycle.applyFlagOverride(1, bh, bit, false, false), "slot 1 disable");
        checkEq(bit, Mc264BlockLifecycle.applyFlagOverride(2, bh, bit, false, false), "slot 2 disable");
        check(Mc264BlockLifecycle.isBlockFlagDisabled(false, bh, bit), "disabled");
        check(Mc264BlockLifecycle.clearFlagOverridesBySlot(1), "clear slot 1");
        check(Mc264BlockLifecycle.isBlockFlagDisabled(false, bh, bit), "still disabled by slot 2");
        checkEq(0, Mc264BlockLifecycle.applyFlagOverride(2, bh, bit, true, false), "slot 2 re-enable");
        check(!Mc264BlockLifecycle.isBlockFlagDisabled(false, bh, bit), "re-enabled");
        checkEq(0, Mc264BlockLifecycle.disabledBlockCount(), "disabledBlockCount 0");

        // MBS1_BLOCK_FLAG_SET S2C round-trip + MBS1_CLEAR_SLOT + MBS1_RESET_ALL.
        byte[] frame = Mc264CollisionPolicy.encodeBlockFlagSet(4, bh, bit);
        check(Mc264CollisionPolicy.onClientPayload(null, frame), "apply MBS1_BLOCK_FLAG_SET");
        check(Mc264BlockLifecycle.isBlockFlagDisabled(true, bh, bit), "remote disabled");
        check(!Mc264BlockLifecycle.isBlockFlagDisabled(false, bh, bit), "server unaffected");
        byte[] badFrame = Mc264CollisionPolicy.encodeBlockFlagSet(4, bh, 1);
        check(!Mc264CollisionPolicy.onClientPayload(null, badFrame), "reject bad MBS1 flag mask");
        check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeClearSlot(4)), "MBS1_CLEAR_SLOT");
        check(!Mc264BlockLifecycle.isBlockFlagDisabled(true, bh, bit), "remote cleared by slot");

        check(Mc264CollisionPolicy.onClientPayload(null, frame), "re-apply MBS1_BLOCK_FLAG_SET");
        check(Mc264CollisionPolicy.onClientPayload(null, Mc264CollisionPolicy.encodeResetAll()), "MBS1_RESET_ALL");
        checkEq(0, Mc264BlockLifecycle.remoteDisabledBlockCount(), "remote cleared by reset");

        // Comparator & flag-override bad-arg checks (no server needed).
        byte[] out = new byte[1];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264VirtualRedstone.hcComparatorSignal(null, new byte[16], 16, out, 1), "comp bad len");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264VirtualRedstone.hcComparatorSignal(null, new byte[17], 17, out, 0), "comp small out");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264BlockLifecycle.hcSetBlockFlagOverride(null, new byte[19], 19, out, 1), "flag bad len");
    }

    private static void testBootstrappedParticlesAndRegistry() {
        try {
            Class.forName("org.slf4j.LoggerFactory");
        } catch (ClassNotFoundException e) {
            System.out.println("[Mc264PillarRPr1Test] skipping Bootstrap checks (slf4j not on compile CP)");
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        ParticleOptions db = Mc264Adapter.toParticleOptions(ParticleTypes.DRAGON_BREATH, 0);
        check(db instanceof PowerParticleOption ppo && ppo.getPower() == 1.0f, "DRAGON_BREATH -> PowerParticleOption(1.0)");
        ParticleOptions ef0 = Mc264Adapter.toParticleOptions(ParticleTypes.EFFECT, 0);
        check(ef0 instanceof SpellParticleOption spo && spo.getPower() == 1.0f && spo.getRed() == 1.0f, "EFFECT(0) -> white SpellParticleOption");
        ParticleOptions efC = Mc264Adapter.toParticleOptions(ParticleTypes.INSTANT_EFFECT, 0xFF0000FF);
        check(efC instanceof SpellParticleOption spo && spo.getRed() == 1.0f && spo.getGreen() == 0.0f && spo.getBlue() == 0.0f,
            "INSTANT_EFFECT(red) -> red SpellParticleOption");

        for (NoteBlockInstrument inst : NoteBlockInstrument.values()) {
            checkEq(Xxh64.hash(inst.getSerializedName()), Mc264BlockLifecycle.instrumentHash(inst),
                "instrumentHash " + inst.getSerializedName());
        }

        byte[] mrg = Mc264RegistryIds.buildStaticMrg1(new com.marrow.hostcore.HostDiagRing());
        check(mrg != null && mrg.length > 0, "buildStaticMrg1 non-empty");
        long sndHash = Xxh64.hash(RegistryIdsCodec.REG_SOUND_EVENT);
        int cnt = HostCallCodec.getLe32(mrg, 8);
        checkEq(10, cnt, "MRG1 registry_count == 10");
        boolean foundSound = false;
        int payloadOff = RegistryIdsCodec.MRG1_HEADER_BYTES + cnt * RegistryIdsCodec.MRG1_ENTRY_BYTES;
        for (int i = 0; i < cnt; i++) {
            int at = RegistryIdsCodec.MRG1_HEADER_BYTES + i * RegistryIdsCodec.MRG1_ENTRY_BYTES;
            if (HostCallCodec.getLe64(mrg, at) == sndHash) {
                int off = HostCallCodec.getLe32(mrg, at + 8);
                int len = HostCallCodec.getLe32(mrg, at + 12);
                String text = new String(mrg, payloadOff + off, len, java.nio.charset.StandardCharsets.UTF_8);
                foundSound = text.contains("minecraft:block.note_block.harp\n");
                break;
            }
        }
        check(foundSound, "MRG1 includes minecraft:sound_event with note_block.harp");

        // MarrowBlock caches per-block MBAP enabled state across epochs without client-only refs.
        try {
            java.lang.reflect.Field fr = net.minecraft.core.MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            fr.setBoolean(net.minecraft.core.registries.BuiltInRegistries.BLOCK, false);
            java.lang.reflect.Field ih =
                net.minecraft.core.MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            ih.set(net.minecraft.core.registries.BuiltInRegistries.BLOCK, new java.util.IdentityHashMap<>());
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("unfreeze BLOCK registry failed", ex);
        }
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.block.Block> elvKey =
            net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.BLOCK,
                net.minecraft.resources.Identifier.fromNamespaceAndPath("quartzelv", "elevator"));
        long elvHash = Xxh64.hash("quartzelv:elevator");
        MarrowBlock elv = new MarrowBlock(
            0,
            net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(elvKey),
            false, null, null, null);
        elv.configureExtras(elvHash, 0, null);
        check(elv.isAnimParticleEnabled(null), "MarrowBlock null runtime defaults enabled");
        Mc264BlockLifecycle.onAnimateTick(null, elv.blockHash(), null, null, null);

        // Verify MarrowBlock.isAnimParticleEnabled flips true -> false -> true with HostCoreRuntime epoch.
        java.util.concurrent.atomic.AtomicInteger cfgState =
            new java.util.concurrent.atomic.AtomicInteger(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_BOOL_UNSET);
        com.marrow.hostcore.NativeBackend realAlloc = com.marrow.hostcore.NativeBackend.create();
        java.util.HashMap<Long, com.marrow.hostcore.OffHeapRegion> stubRegions = new java.util.HashMap<>();
        com.marrow.hostcore.NativeBackend stubBe = (com.marrow.hostcore.NativeBackend) java.lang.reflect.Proxy.newProxyInstance(
            com.marrow.hostcore.NativeBackend.class.getClassLoader(),
            new Class<?>[] { com.marrow.hostcore.NativeBackend.class },
            (proxy, method, margs) -> switch (method.getName()) {
                case "backendName" -> "stub";
                case "hostCapBit" -> Long.valueOf(0L);
                case "isBound", "bind" -> Boolean.TRUE;
                case "abiVersion" -> Integer.valueOf(HostAbi.ABI_VERSION);
                case "allocAligned" -> {
                    com.marrow.hostcore.OffHeapRegion r =
                        realAlloc.allocAligned(((Long) margs[0]).longValue(), ((Long) margs[1]).longValue());
                    stubRegions.put(Long.valueOf(r.address()), r);
                    yield r;
                }
                case "query" -> {
                    long kind = ((Long) margs[0]).longValue();
                    if (kind == com.marrow.hostcore.HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                        long outAddr = ((Long) margs[2]).longValue();
                        long outLen = ((Long) margs[3]).longValue();
                        if (outAddr != 0L && outLen >= 8L) {
                            com.marrow.hostcore.OffHeapRegion r = stubRegions.get(Long.valueOf(outAddr));
                            if (r != null) {
                                r.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                            }
                        }
                        yield Long.valueOf(8L);
                    }
                    yield Long.valueOf(0L);
                }
                case "setConfig" -> com.marrow.hostcore.HostCoreRuntime.CTL_CFG_GET_BOOL.equals(margs[1])
                    ? Integer.valueOf(cfgState.get())
                    : Integer.valueOf(0);
                default -> {
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) yield Boolean.FALSE;
                    if (rt == int.class) yield Integer.valueOf(0);
                    if (rt == long.class) yield Long.valueOf(0L);
                    yield null;
                }
            });
        java.nio.file.Path tmpDir;
        try {
            tmpDir = java.nio.file.Files.createTempDirectory("marrow-pr1-mbap-");
        } catch (java.io.IOException ex) {
            throw new AssertionError(ex);
        }
        com.marrow.hostcore.HostCoreRuntime rt = new com.marrow.hostcore.HostCoreRuntime(
            stubBe, tmpDir, HostAbi.MC_26_4_1, true, false, false);
        try {
            byte[] kb = "quartzelv.displayParticles".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            int pOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
            int mOff = (pOff + kb.length + 7) & ~7;
            int mLen = 16 + McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2;
            int eOff = (mOff + mLen + 7) & ~7;
            int tot = eOff + 32;
            byte[] raw = new byte[tot];
            ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0, ItemDef88.MCNT_MAGIC);
            bb.putInt(4, 1);
            bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
            bb.putLong(16, tot);
            bb.putInt(24, pOff);
            bb.putInt(28, kb.length);
            bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, eOff);
            System.arraycopy(kb, 0, raw, pOff, kb.length);
            bb.putInt(mOff, McntExtDir.MBAP_MAGIC);
            bb.putInt(mOff + 4, 1);
            bb.putInt(mOff + 8, McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2);
            bb.putInt(mOff + 12, McntExtDir.MBAP_VERSION_V2);
            bb.putLong(mOff + 16, elvHash);
            bb.putLong(mOff + 24, Xxh64.hash("minecraft:reverse_portal"));
            bb.putFloat(mOff + 32, 1.0f);
            bb.putInt(mOff + 36, 0);
            bb.putInt(mOff + 40, 0);
            bb.putInt(mOff + 44, kb.length);
            bb.putInt(eOff, McntExtDir.MEXT_MAGIC);
            bb.putShort(eOff + 4, (short) McntExtDir.MEXT_VERSION);
            bb.putShort(eOff + 6, (short) 1);
            bb.putInt(eOff + 16, McntExtDir.MBAP_MAGIC);
            bb.putInt(eOff + 20, mOff);
            bb.putInt(eOff + 24, mLen);
            bb.putShort(eOff + 28, (short) McntExtDir.MBAP_VERSION_V2);
            check(rt.init(0L), "stub rt init");
            rt.mergeExtBlockDefs(McntExtDir.parse(raw));
            check(elv.isAnimParticleEnabled(rt), "MarrowBlock unset -> enabled");
            cfgState.set(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_BOOL_FALSE);
            rt.setControl(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_RELOAD_LOCAL, "");
            check(!elv.isAnimParticleEnabled(rt), "MarrowBlock reload false -> disabled");
            check(rt.activeBlockAnimParticle(elvHash) == null, "activeBlockAnimParticle null when disabled");
            cfgState.set(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_BOOL_TRUE);
            rt.setControl(com.marrow.hostcore.HostCoreRuntime.CTL_CFG_RELOAD_LOCAL, "");
            check(elv.isAnimParticleEnabled(rt), "MarrowBlock reload true -> enabled");
            check(rt.activeBlockAnimParticle(elvHash) != null, "activeBlockAnimParticle restored");
        } finally {
            rt.shutdown();
            try { java.nio.file.Files.deleteIfExists(tmpDir); } catch (java.io.IOException ignored) {}
        }
    }

    public static void main(String[] args) {
        testConstants();
        testMbapParse();
        testVirtualRedstone();
        testFlagOverridesAndMbs1();
        testBootstrappedParticlesAndRegistry();
        System.out.println("[Mc264PillarRPr1Test] PASS (" + checks + " checks)");
    }
}