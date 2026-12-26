package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.DebugScreenCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCallCodec.MbxBlockEntry;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WorldRenderCodec;
import com.marrow.hostcore.WorldRenderCodec.WorldItem;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderOwner;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.attribute.WeatherAttributes;
import net.minecraft.world.clock.ClockInstance;
import net.minecraft.world.clock.ClockManager;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.timeline.Timeline;

/**
 * Unit tests for Pillar K PR 3: weather suppression, particle tint rules, wind-coupled client
 * particles, {@code WORLD_ITEM_FLAG_BLOCK_STATE}, {@code MBX1} {@code mapColorId} + exact 62-entry
 * {@link MapColor} palette parity, and read-only {@code OPT_WEATHER_RADIUS}.
 */
public final class Mc264PillarKPrTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarKPrTest] FAIL: " + msg);
        }
    }

    private static void checkEq(long want, long got, String msg) {
        checks++;
        if (want != got) {
            throw new AssertionError("[Mc264PillarKPrTest] FAIL: " + msg + " (want=" + want + ", got=" + got + ")");
        }
    }

    private static final class DummyParticle extends Particle {
        DummyParticle(double vx, double vy, double vz) {
            this(0.0, 64.0, 0.0, vx, vy, vz);
        }

        DummyParticle(double x, double y, double z, double vx, double vy, double vz) {
            super(null, x, y, z);
            this.hasPhysics = false;
            this.xd = vx;
            this.yd = vy;
            this.zd = vz;
        }

        double px() { return this.x; }
        double py() { return this.y; }
        double pz() { return this.z; }
        double vx() { return this.xd; }
        double vy() { return this.yd; }
        double vz() { return this.zd; }

        @Override
        public ParticleRenderType getGroup() {
            return null;
        }
    }

    private static final class WallParticle extends Particle {
        int moveCalls;

        WallParticle(double x, double y, double z, double vx, double vy, double vz) {
            super(null, x, y, z);
            this.hasPhysics = false;
            this.xd = vx;
            this.yd = vy;
            this.zd = vz;
        }

        double vx() { return this.xd; }
        double vy() { return this.yd; }
        double vz() { return this.zd; }

        @Override
        public void move(double dx, double dy, double dz) {
            this.moveCalls++;
            // Simulate vanilla Particle.move zeroing xd/zd when blocked by a wall.
            this.xd = 0.0;
            this.zd = 0.0;
        }

        @Override
        public ParticleRenderType getGroup() {
            return null;
        }
    }

    private static final class DummyQuadParticle extends SingleQuadParticle {
        DummyQuadParticle() {
            super(null, 0.0, 64.0, 0.0, null);
        }

        float r() { return this.rCol; }
        float g() { return this.gCol; }
        float b() { return this.bCol; }

        @Override
        protected Layer getLayer() {
            return null;
        }
    }

    private static void testCodecAndWindScale() {
        checkEq(407, ClientVfxCodec.SYNC_OP_SET_WEATHER_SUPPRESS, "SYNC_OP_SET_WEATHER_SUPPRESS");
        checkEq(408, ClientVfxCodec.SYNC_OP_SET_PARTICLE_TINT_RULE, "SYNC_OP_SET_PARTICLE_TINT_RULE");
        checkEq(409, ClientVfxCodec.SYNC_OP_SET_CLIENT_PARTICLE_WIND, "SYNC_OP_SET_CLIENT_PARTICLE_WIND");
        for (int op = 400; op <= 409; op++) {
            check(ClientVfxCodec.isClientSyncOp(op), "isClientSyncOp " + op);
            check(!ClientVfxCodec.isCommonSyncOp(op), "!isCommonSyncOp " + op);
        }
        check(!ClientVfxCodec.isClientSyncOp(410), "!isClientSyncOp 410");
        check(ClientVfxCodec.isCommonSyncOp(410), "isCommonSyncOp 410");

        checkEq(1 << 5, ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED, "PARTICLE_FLAG_WIND_COUPLED");
        check(ClientVfxCodec.isValidClientParticleFlags(
            ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED | ClientVfxCodec.PARTICLE_FLAG_BLOCK),
            "wind+block valid");
        check(ClientVfxCodec.isValidClientParticleFlags(
            ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED | ClientVfxCodec.PARTICLE_FLAG_TINT),
            "wind+tint valid");
        check(!ClientVfxCodec.isValidClientParticleFlags(1 << 6), "bit 6 rejected");

        // decodeWindScale
        check(ClientVfxCodec.decodeWindScale(0L, ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED) == 1.0f,
            "0 bits -> 1.0");
        long low25 = Integer.toUnsignedLong(Float.floatToRawIntBits(2.5f));
        check(ClientVfxCodec.decodeWindScale(low25, ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED) == 2.5f,
            "low 32 bits scale");
        long hi05 = (Integer.toUnsignedLong(Float.floatToRawIntBits(0.5f)) << 32) | 0x12345678L;
        check(ClientVfxCodec.decodeWindScale(
            hi05, ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED | ClientVfxCodec.PARTICLE_FLAG_BLOCK) == 0.5f,
            "high 32 bits scale for BLOCK");
        check(ClientVfxCodec.decodeWindScale(
            hi05, ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED | ClientVfxCodec.PARTICLE_FLAG_TINT) == 0.5f,
            "high 32 bits scale for TINT");
        check(ClientVfxCodec.decodeWindScale(
            0x0000_0000_1234_5678L, ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED | ClientVfxCodec.PARTICLE_FLAG_TINT) == 1.0f,
            "zero high 32 bits -> 1.0 for TINT");
        check(ClientVfxCodec.decodeWindScale(
            hi05, ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED | ClientVfxCodec.PARTICLE_FLAG_ITEM) == 1.0f,
            "ITEM always 1.0");
        long nanBits = Integer.toUnsignedLong(Float.floatToRawIntBits(Float.NaN));
        check(ClientVfxCodec.decodeWindScale(nanBits, ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED) == 1.0f,
            "NaN -> 1.0");
        long hugeBits = Integer.toUnsignedLong(Float.floatToRawIntBits(999.0f));
        check(ClientVfxCodec.decodeWindScale(hugeBits, ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED)
            == ClientVfxCodec.PARTICLE_WIND_MAX_SCALE, "huge clamped");

        // Validators
        check(ClientVfxCodec.isValidParticleTintRule(0L, ClientVfxCodec.PARTICLE_TINT_CLEAR, Float.NaN),
            "CLEAR allows hash 0 and any mix");
        check(!ClientVfxCodec.isValidParticleTintRule(0L, ClientVfxCodec.PARTICLE_TINT_FIXED_RGB, 0.0f),
            "FIXED rejects hash 0");
        check(!ClientVfxCodec.isValidParticleTintRule(1L, 3, 0.5f), "mode 3 rejected");
        check(!ClientVfxCodec.isValidParticleTintRule(1L, 2, -0.01f), "mix < 0 rejected");
        check(!ClientVfxCodec.isValidParticleTintRule(1L, 2, 1.01f), "mix > 1 rejected");
        check(!ClientVfxCodec.isValidParticleTintRule(1L, 2, Float.NaN), "mix NaN rejected");
        check(ClientVfxCodec.isValidParticleWind(16.0f, -16.0f, 0.0f, ClientVfxCodec.PARTICLE_WIND_FLAG_MASK),
            "wind bounds valid");
        check(!ClientVfxCodec.isValidParticleWind(16.1f, 0.0f, 0.0f, 0), "wind > 16 rejected");
        check(!ClientVfxCodec.isValidParticleWind(Float.NaN, 0.0f, 0.0f, 0), "wind NaN rejected");
        check(!ClientVfxCodec.isValidParticleWind(0.0f, 0.0f, 0.0f, 1 << 2), "wind bad flag rejected");
    }

    private static void testWeatherSuppressAndSlotIsolation() {
        Mc264ClientParticles.reset();
        checkEq(0, Mc264WeatherControl.weatherSuppressMask(), "starts 0");

        byte[] req = new byte[8];
        byte[] out = new byte[1];
        checkEq(-1, Mc264WeatherControl.syncSetWeatherSuppress(req, 7, out, 1), "short req -> -1");
        PlayerOpsCodec.putLe32(req, 0, 1);
        PlayerOpsCodec.putLe32(req, 4, 0x10);
        checkEq(1, Mc264WeatherControl.syncSetWeatherSuppress(req, 8, out, 1), "bad mask rc");
        checkEq(0, out[0], "bad mask rejected");
        PlayerOpsCodec.putLe32(req, 0, 1024);
        PlayerOpsCodec.putLe32(req, 4, 1);
        checkEq(1, Mc264WeatherControl.syncSetWeatherSuppress(req, 8, out, 1), "bad slot rc");
        checkEq(0, out[0], "bad slot rejected");

        // Slot 1 suppresses rain render + splash; slot 2 suppresses snow render + rain sound.
        PlayerOpsCodec.putLe32(req, 0, 1);
        PlayerOpsCodec.putLe32(req, 4,
            ClientVfxCodec.WEATHER_SUPPRESS_RAIN_RENDER | ClientVfxCodec.WEATHER_SUPPRESS_SPLASH_PARTICLES);
        checkEq(1, Mc264WeatherControl.syncSetWeatherSuppress(req, 8, out, 1), "slot 1 rc");
        checkEq(1, out[0], "slot 1 ok");

        WeatherRenderState wrs = new WeatherRenderState();
        WeatherEffectRenderer.ColumnInstance col =
            new WeatherEffectRenderer.ColumnInstance(0, 0, 64, 74, 0f, 0f, 0);
        wrs.rainColumns.add(col);
        wrs.snowColumns.add(col);
        wrs.intensity = 1.0f;
        check(!Mc264WeatherControl.onWeatherExtractHead(wrs), "rain-only does not head-veto");
        Mc264WeatherControl.onWeatherExtractTail(wrs);
        checkEq(0, wrs.rainColumns.size(), "rain cleared");
        checkEq(1, wrs.snowColumns.size(), "snow kept");
        check(!Mc264WeatherControl.onTickWeatherEffectsHead(), "splash-only does not head-veto");

        check(Mc264WeatherControl.setWeatherSuppress(2,
            ClientVfxCodec.WEATHER_SUPPRESS_SNOW_RENDER | ClientVfxCodec.WEATHER_SUPPRESS_RAIN_SOUND), "slot 2 ok");
        checkEq(ClientVfxCodec.WEATHER_SUPPRESS_VALID_MASK, Mc264WeatherControl.weatherSuppressMask(), "OR composed");
        wrs.rainColumns.add(col);
        check(Mc264WeatherControl.onWeatherExtractHead(wrs), "both render -> head-veto");
        checkEq(0, wrs.rainColumns.size(), "head-veto resets rain");
        checkEq(0, wrs.snowColumns.size(), "head-veto resets snow");
        check(wrs.intensity == 0.0f, "head-veto resets intensity");
        check(Mc264WeatherControl.onTickWeatherEffectsHead(), "both tick -> head-veto");

        // Null-safe redirects.
        Mc264WeatherControl.onWeatherAddParticle(null, null, 0, 0, 0, 0, 0, 0);
        Mc264WeatherControl.onWeatherPlayLocalSound(null, null, null, null, 0.2f, 1.0f, false);

        // Turning off a particle filter on slot 1 must NOT wipe slot 1's weather suppression.
        check(Mc264ClientParticles.setFilter(1, ClientVfxCodec.FILTER_MODE_OFF, 0, 0L, new long[0]),
            "filter off ok");
        checkEq(ClientVfxCodec.WEATHER_SUPPRESS_VALID_MASK, Mc264WeatherControl.weatherSuppressMask(),
            "filter off preserves weather suppress");

        // clearSlot(1) removes only slot 1.
        Mc264ClientParticles.clearSlot(1);
        checkEq(ClientVfxCodec.WEATHER_SUPPRESS_SNOW_RENDER | ClientVfxCodec.WEATHER_SUPPRESS_RAIN_SOUND,
            Mc264WeatherControl.weatherSuppressMask(), "slot 2 remains");
        wrs.rainColumns.add(col);
        wrs.snowColumns.add(col);
        Mc264WeatherControl.onWeatherExtractTail(wrs);
        checkEq(1, wrs.rainColumns.size(), "rain kept when snow-only");
        checkEq(0, wrs.snowColumns.size(), "snow cleared when snow-only");

        Mc264ClientParticles.reset();
        checkEq(0, Mc264WeatherControl.weatherSuppressMask(), "reset clears all");
    }

    private static void testTintRules() {
        Mc264WeatherControl.reset();
        long rainHash = Xxh64.hash("minecraft:rain");
        long dripHash = Xxh64.hash("minecraft:dripping_water");

        byte[] req = new byte[24];
        byte[] out = new byte[1];
        checkEq(-1, Mc264WeatherControl.syncSetParticleTintRule(req, 23, out, 1), "short tint -> -1");
        PlayerOpsCodec.putLe32(req, 0, 1);
        req[4] = (byte) ClientVfxCodec.PARTICLE_TINT_FIXED_RGB;
        req[5] = 1; // non-zero pad
        PlayerOpsCodec.putLe64(req, 8, rainHash);
        PlayerOpsCodec.putLe32(req, 16, 0xFF112233);
        PlayerOpsCodec.putLe32(req, 20, Float.floatToRawIntBits(0.0f));
        checkEq(1, Mc264WeatherControl.syncSetParticleTintRule(req, 24, out, 1), "pad rc");
        checkEq(0, out[0], "non-zero pad rejected");

        req[5] = 0;
        checkEq(1, Mc264WeatherControl.syncSetParticleTintRule(req, 24, out, 1), "slot 1 rain rc");
        checkEq(1, out[0], "slot 1 rain ok");
        check(Mc264WeatherControl.hasAnyTintRule(), "hasAnyTintRule");
        Mc264WeatherControl.TintRule r1 = Mc264WeatherControl.findTintRule(rainHash);
        check(r1 != null && r1.rgb() == 0x00112233, "rgb masked to 24 bits");

        // Slot 2 overrides latest for rainHash; clearing slot 2 falls back to slot 1.
        check(Mc264WeatherControl.setParticleTintRule(2, rainHash,
            ClientVfxCodec.PARTICLE_TINT_BIOME_WATER_LERP, 0xB9D3FB, 0.5f), "slot 2 rain");
        check(Mc264WeatherControl.setParticleTintRule(1, dripHash,
            ClientVfxCodec.PARTICLE_TINT_FIXED_RGB, 0x445566, 0.0f), "slot 1 drip");
        checkEq(2, Mc264WeatherControl.findTintRule(rainHash).slot(), "latest rule wins");
        check(Mc264WeatherControl.setParticleTintRule(2, 0L,
            ClientVfxCodec.PARTICLE_TINT_CLEAR, 0, 0.0f), "clear all slot 2");
        checkEq(1, Mc264WeatherControl.findTintRule(rainHash).slot(), "slot 1 restored");
        checkEq(2, Mc264WeatherControl.tintRuleCount(), "slot 1 has 2 rules");

        // 64-rule cap per slot.
        for (int i = 0; i < ClientVfxCodec.PARTICLE_TINT_MAX_RULES_PER_SLOT; i++) {
            check(Mc264WeatherControl.setParticleTintRule(3, 1000L + i,
                ClientVfxCodec.PARTICLE_TINT_FIXED_RGB, i, 0.0f), "cap rule " + i);
        }
        check(!Mc264WeatherControl.setParticleTintRule(3, 9999L,
            ClientVfxCodec.PARTICLE_TINT_FIXED_RGB, 0, 0.0f), "65th rule rejected");
        // Updating an existing rule at the cap succeeds.
        check(Mc264WeatherControl.setParticleTintRule(3, 1000L,
            ClientVfxCodec.PARTICLE_TINT_FIXED_RGB, 0xABCDEF, 0.0f), "update at cap ok");

        // lerpRgb + SingleQuadParticle.setColor.
        checkEq(0x00102030, Mc264WeatherControl.lerpRgb(0.0f, 0x102030, 0x506070), "lerp 0");
        checkEq(0x00506070, Mc264WeatherControl.lerpRgb(1.0f, 0x102030, 0x506070), "lerp 1");
        checkEq(0x00304050, Mc264WeatherControl.lerpRgb(0.5f, 0x102030, 0x506070), "lerp 0.5");

        if (hasRuntimeDeps()) {
            DummyQuadParticle sqp = new DummyQuadParticle();
            Mc264WeatherControl.applyTintRule(sqp, new Mc264WeatherControl.TintRule(
                1, rainHash, ClientVfxCodec.PARTICLE_TINT_FIXED_RGB, 0xFF8000, 0.0f), 0, 64, 0);
            check(Math.abs(sqp.r() - 1.0f) < 1e-5f, "sqp r");
            check(Math.abs(sqp.g() - (0x80 / 255.0f)) < 1e-5f, "sqp g");
            check(Math.abs(sqp.b()) < 1e-5f, "sqp b");
        }

        Mc264WeatherControl.reset();
        check(!Mc264WeatherControl.hasAnyTintRule(), "tint reset");
    }

    private static void testWindTracking() {
        Mc264WeatherControl.reset();
        check(Mc264WeatherControl.hasVelocityHandles(), "Particle.xd/yd/zd VarHandles bound");

        byte[] req = new byte[20];
        byte[] out = new byte[1];
        checkEq(-1, Mc264WeatherControl.syncSetClientParticleWind(null, req, 19, out, 1), "short wind -> -1");
        PlayerOpsCodec.putLe32(req, 0, 5);
        PlayerOpsCodec.putLe32(req, 4, 0);
        PlayerOpsCodec.putLe32(req, 8, Float.floatToRawIntBits(0.25f));
        PlayerOpsCodec.putLe32(req, 12, Float.floatToRawIntBits(-0.1f));
        PlayerOpsCodec.putLe32(req, 16, Float.floatToRawIntBits(0.5f));
        checkEq(1, Mc264WeatherControl.syncSetClientParticleWind(null, req, 20, out, 1), "wind rc");
        checkEq(1, out[0], "wind ok");

        if (!hasRuntimeDeps()) {
            Mc264WeatherControl.reset();
            return;
        }
        DummyParticle p1 = new DummyParticle(1.0, 0.0, -1.0);
        DummyParticle p2 = new DummyParticle(0.0, 0.0, 0.0);
        Mc264WeatherControl.beginWindSpawn(5, 2.0f);
        try {
            check(Mc264WeatherControl.onParticleCreated(p1, null, 0, 64, 0) == p1, "returns p1");
            // Second particle in same bracket is not captured.
            Mc264WeatherControl.onParticleCreated(p2, null, 0, 64, 0);
        } finally {
            Mc264WeatherControl.endWindSpawn();
        }
        checkEq(1, Mc264WeatherControl.trackedCount(5), "slot 5 tracked 1");

        // Slot 6 particle is unaffected by slot 5 wind and CLEAR_TRACKED.
        DummyParticle p6 = new DummyParticle(0.0, 0.0, 0.0);
        Mc264WeatherControl.trackWindParticle(6, p6, 1.0f);

        Mc264WeatherControl.stepWindTick();
        check(Math.abs(p1.vx() - 1.5) < 1e-6, "p1 vx accelerated");
        check(Math.abs(p1.vy() - (-0.2)) < 1e-6, "p1 vy accelerated");
        check(Math.abs(p1.vz() - 0.0) < 1e-6, "p1 vz accelerated");
        check(p6.vx() == 0.0, "p6 unaffected");

        // CLEAR_TRACKED removes only slot 5's particle.
        check(Mc264WeatherControl.setClientParticleWind(null, 5, 0.0f, 0.0f, 0.0f,
            ClientVfxCodec.PARTICLE_WIND_FLAG_CLEAR_TRACKED), "clear tracked");
        check(!p1.isAlive(), "p1 removed");
        check(p6.isAlive(), "p6 still alive");
        checkEq(0, Mc264WeatherControl.trackedCount(5), "slot 5 empty");
        checkEq(1, Mc264WeatherControl.trackedCount(6), "slot 6 still 1");

        // Expiry at 6000 ticks (p6 already has age=1).
        for (int i = 1; i < ClientVfxCodec.PARTICLE_WIND_MAX_AGE_TICKS; i++) {
            Mc264WeatherControl.stepWindTick();
        }
        checkEq(1, Mc264WeatherControl.trackedCount(6), "p6 kept through tick 6000");
        Mc264WeatherControl.stepWindTick();
        checkEq(0, Mc264WeatherControl.trackedCount(6), "p6 expired after 6000 ticks");

        // Cap at 1024 per slot.
        ArrayList<DummyParticle> keepAlive = new ArrayList<>();
        for (int i = 0; i < ClientVfxCodec.PARTICLE_WIND_MAX_TRACKED_PER_SLOT + 10; i++) {
            DummyParticle dp = new DummyParticle(0, 0, 0);
            keepAlive.add(dp);
            Mc264WeatherControl.trackWindParticle(7, dp, 1.0f);
        }
        checkEq(ClientVfxCodec.PARTICLE_WIND_MAX_TRACKED_PER_SLOT,
            Mc264WeatherControl.trackedCount(7), "capped at 1024");
        check(keepAlive.size() > 1024, "keepAlive");

        // onWorldSwap clears tracked but preserves weather suppress.
        check(Mc264WeatherControl.setWeatherSuppress(7, ClientVfxCodec.WEATHER_SUPPRESS_RAIN_RENDER), "ws 7");
        Mc264WeatherControl.onWorldSwap();
        checkEq(0, Mc264WeatherControl.trackedCount(7), "world swap drops tracked");
        checkEq(ClientVfxCodec.WEATHER_SUPPRESS_RAIN_RENDER,
            Mc264WeatherControl.weatherSuppressMask(), "world swap keeps weather suppress");

        Mc264WeatherControl.reset();
    }

    private static void testWindField() {
        Mc264WeatherControl.reset();
        check(!Mc264WeatherControl.hasAnyWindField(), "wf initially empty");

        // Codec constants and validation.
        checkEq(419, ClientVfxCodec.SYNC_OP_SET_CLIENT_PARTICLE_WIND_FIELD, "SYNC_OP_SET_CLIENT_PARTICLE_WIND_FIELD");
        check(ClientVfxCodec.isClientSyncOp(419), "isClientSyncOp 419");
        check(!ClientVfxCodec.isCommonSyncOp(419), "!isCommonSyncOp 419");
        check(!ClientVfxCodec.isClientSyncOp(429), "!isClientSyncOp 429");
        checkEq(32, ClientVfxCodec.PARTICLE_WIND_FIELD_MAX_DIM, "wf max dim");
        checkEq(64, ClientVfxCodec.PARTICLE_WIND_FIELD_MAX_CELL, "wf max cell");
        checkEq(10, ClientVfxCodec.PARTICLE_WIND_FIELD_TTL_TICKS, "wf ttl");
        checkEq(24, ClientVfxCodec.SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_HDR_BYTES, "wf hdr bytes");
        checkEq(8216, ClientVfxCodec.SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_MAX_BYTES, "wf max bytes");
        check(ClientVfxCodec.isValidParticleWindField(0, 0, 0, new float[0]), "empty clears");
        check(ClientVfxCodec.isValidParticleWindField(4, 2, 2, null), "null clears");
        check(ClientVfxCodec.isValidParticleWindField(64, 1, 1, new float[] { 4.0f, -4.0f }), "max bounds ok");
        check(!ClientVfxCodec.isValidParticleWindField(0, 1, 1, new float[] { 0f, 0f }), "cell 0 rejected");
        check(!ClientVfxCodec.isValidParticleWindField(65, 1, 1, new float[] { 0f, 0f }), "cell 65 rejected");
        check(!ClientVfxCodec.isValidParticleWindField(-1, 1, 1, new float[] { 0f, 0f }), "cell -1 rejected");
        check(!ClientVfxCodec.isValidParticleWindField(4, 33, 1, new float[66]), "nx 33 rejected");
        check(!ClientVfxCodec.isValidParticleWindField(4, 1, 33, new float[66]), "nz 33 rejected");
        check(!ClientVfxCodec.isValidParticleWindField(4, 2, 2, new float[6]), "len mismatch rejected");
        check(!ClientVfxCodec.isValidParticleWindField(4, 1, 1, new float[] { 4.01f, 0f }), "flow > 4 rejected");
        check(!ClientVfxCodec.isValidParticleWindField(4, 1, 1, new float[] { Float.NaN, 0f }), "NaN rejected");
        check(!ClientVfxCodec.isValidParticleWindField(4, 1, 1, new float[] { 0f, Float.NEGATIVE_INFINITY }), "-Inf rejected");

        // Sync framing (including max 32x32 = 8216 B, short/overlong, truncated, bad slot, bad float, clear).
        byte[] out = new byte[1];
        byte[] req = new byte[32];
        checkEq(-1, Mc264WeatherControl.syncSetClientParticleWindField(null, req, 23, out, 1), "short wf -> -1");
        checkEq(-1, Mc264WeatherControl.syncSetClientParticleWindField(null, new byte[8217], 8217, out, 1), "overlong wf -> -1");
        PlayerOpsCodec.putLe32(req, 0, 2);
        PlayerOpsCodec.putLe32(req, 4, -10);
        PlayerOpsCodec.putLe32(req, 8, 10);
        PlayerOpsCodec.putLe32(req, 12, 4);
        PlayerOpsCodec.putLe32(req, 16, 1);
        PlayerOpsCodec.putLe32(req, 20, 1);
        PlayerOpsCodec.putLe32(req, 24, Float.floatToRawIntBits(2.0f));
        PlayerOpsCodec.putLe32(req, 28, Float.floatToRawIntBits(-1.0f));
        checkEq(1, Mc264WeatherControl.syncSetClientParticleWindField(null, req, 24, out, 1), "trunc wf rc");
        checkEq(0, out[0], "trunc wf rejected");
        checkEq(1, Mc264WeatherControl.syncSetClientParticleWindField(null, req, 32, out, 1), "1x1 wf rc");
        checkEq(1, out[0], "1x1 wf ok");
        check(Mc264WeatherControl.hasAnyWindField(), "hasAnyWindField true");
        checkEq(10, Mc264WeatherControl.windFieldRemainingTicks(2), "initial ttl 10");

        // 1x1 sampling with negative x0, half-cell smoothstep fade, boundary/outside/NaN = 0.
        double[] s = new double[2];
        check(Mc264WeatherControl.sampleWindField(2, -8.0, 12.0, s), "1x1 center hit");
        check(Math.abs(s[0] - 2.0) < 1e-9 && Math.abs(s[1] - (-1.0)) < 1e-9, "1x1 center exact");
        check(Mc264WeatherControl.sampleWindField(2, -9.0, 12.0, s), "1x1 half-edge hit");
        check(Math.abs(s[0] - 1.0) < 1e-9 && Math.abs(s[1] - (-0.5)) < 1e-9, "1x1 half-edge smoothstep 0.5");
        check(!Mc264WeatherControl.sampleWindField(2, -10.0, 12.0, s) && s[0] == 0.0 && s[1] == 0.0, "1x1 min edge 0");
        check(!Mc264WeatherControl.sampleWindField(2, -6.0, 12.0, s) && s[0] == 0.0 && s[1] == 0.0, "1x1 max edge 0");
        check(!Mc264WeatherControl.sampleWindField(2, Double.NaN, 12.0, s), "1x1 NaN 0");
        check(!Mc264WeatherControl.sampleWindField(99, -8.0, 12.0, s), "other slot 0");

        // Max 32x32 sync packet accepted.
        byte[] big = new byte[ClientVfxCodec.SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_MAX_BYTES];
        PlayerOpsCodec.putLe32(big, 0, 3);
        PlayerOpsCodec.putLe32(big, 12, 4);
        PlayerOpsCodec.putLe32(big, 16, 32);
        PlayerOpsCodec.putLe32(big, 20, 32);
        checkEq(1, Mc264WeatherControl.syncSetClientParticleWindField(null, big, big.length, out, 1), "32x32 rc");
        checkEq(1, out[0], "32x32 ok");

        // Bad float does not replace existing field.
        PlayerOpsCodec.putLe32(req, 24, Float.floatToRawIntBits(5.0f));
        checkEq(1, Mc264WeatherControl.syncSetClientParticleWindField(null, req, 32, out, 1), "bad float rc");
        checkEq(0, out[0], "bad float rejected");
        check(Mc264WeatherControl.sampleWindField(2, -8.0, 12.0, s) && Math.abs(s[0] - 2.0) < 1e-9, "prior field kept");

        // 10-tick TTL expires even with zero tracked particles.
        for (int i = 0; i < 9; i++) {
            Mc264WeatherControl.stepWindTick();
        }
        checkEq(1, Mc264WeatherControl.windFieldRemainingTicks(2), "ttl 1 after 9 ticks");
        Mc264WeatherControl.stepWindTick();
        checkEq(0, Mc264WeatherControl.windFieldRemainingTicks(2), "expired after 10 ticks");
        check(!Mc264WeatherControl.hasAnyWindField(), "hasAnyWindField false after expiry");

        // 4x4 bilinear interpolation + 1-cell smoothstep edge fade + sheltered zero cell.
        float[] g = new float[4 * 4 * 2];
        g[(1 * 4 + 1) * 2] = 1.0f;
        g[(1 * 4 + 2) * 2] = 3.0f;
        g[(2 * 4 + 1) * 2] = 1.0f;
        g[(2 * 4 + 1) * 2 + 1] = 2.0f;
        g[(2 * 4 + 2) * 2] = 3.0f;
        g[(2 * 4 + 2) * 2 + 1] = 2.0f;
        // Outer cell (0, 1) = (2, 0) to verify 1-cell edge fade (u=0.5 -> 0.5).
        g[(1 * 4 + 0) * 2] = 2.0f;
        check(Mc264WeatherControl.setClientParticleWindField(4, 0, 0, 4, 4, 4, g), "set 4x4");
        // Mutating caller array must not affect stored field.
        g[(1 * 4 + 1) * 2] = 0.0f;
        check(Mc264WeatherControl.sampleWindField(4, 7.0, 9.0, s), "4x4 interior bilinear");
        check(Math.abs(s[0] - 1.5) < 1e-9 && Math.abs(s[1] - 1.5) < 1e-9, "4x4 bilinear exact");
        check(Mc264WeatherControl.sampleWindField(4, 2.0, 6.0, s), "4x4 outer cell center");
        check(Math.abs(s[0] - 1.0) < 1e-9 && Math.abs(s[1]) < 1e-9, "4x4 1-cell edge fade 0.5");
        check(!Mc264WeatherControl.sampleWindField(4, 14.0, 6.0, s), "4x4 sheltered zero cell");

        // Empty sync clear drops only slot 4; clearSlot, onWorldSwap, and reset clear properly.
        check(Mc264WeatherControl.setClientParticleWindField(5, 0, 0, 4, 1, 1, new float[] { 1f, 0f }), "set slot 5");
        byte[] clr = new byte[24];
        PlayerOpsCodec.putLe32(clr, 0, 4);
        checkEq(1, Mc264WeatherControl.syncSetClientParticleWindField(null, clr, 24, out, 1), "clear rc");
        checkEq(1, out[0], "clear ok");
        checkEq(0, Mc264WeatherControl.windFieldRemainingTicks(4), "slot 4 cleared");
        checkEq(10, Mc264WeatherControl.windFieldRemainingTicks(5), "slot 5 untouched");
        Mc264WeatherControl.clearSlot(5);
        check(!Mc264WeatherControl.hasAnyWindField(), "clearSlot clears wind field");

        check(Mc264WeatherControl.setClientParticleWindField(5, 0, 0, 4, 1, 1, new float[] { 1f, 0f }), "set slot 5 again");
        Mc264WeatherControl.onWorldSwap();
        check(!Mc264WeatherControl.hasAnyWindField(), "onWorldSwap clears wind field");

        // Real Particle.move(dx, 0, dz) without altering xd/yd/zd (including wall-collision restore).
        if (hasRuntimeDeps()) {
            float[] uni = new float[4 * 4 * 2];
            for (int i = 0; i < 16; i++) {
                uni[i * 2] = 0.25f;
                uni[i * 2 + 1] = -0.125f;
            }
            check(Mc264WeatherControl.setClientParticleWindField(8, 0, 0, 10, 4, 4, uni), "set slot 8 uniform");
            DummyParticle p = new DummyParticle(20.0, 64.0, 20.0, 0.05, 0.07, -0.03);
            DummyParticle other = new DummyParticle(20.0, 64.0, 20.0, 0.0, 0.0, 0.0);
            WallParticle wall = new WallParticle(20.0, 64.0, 20.0, -0.05, 0.02, 0.04);
            Mc264WeatherControl.trackWindParticle(8, p, 2.0f);
            Mc264WeatherControl.trackWindParticle(9, other, 1.0f);
            Mc264WeatherControl.trackWindParticle(8, wall, 1.0f);

            // 10 ticks of drift (stays inside interior [10, 30] x [10, 30] with fade = 1.0).
            for (int t = 0; t < 10; t++) {
                Mc264WeatherControl.stepWindTick();
            }
            check(Math.abs(p.px() - 25.0) < 1e-6, "p moved +5.0 in X (got " + p.px() + ")");
            check(Math.abs(p.py() - 64.0) < 1e-6, "p Y unchanged");
            check(Math.abs(p.pz() - 17.5) < 1e-6, "p moved -2.5 in Z (got " + p.pz() + ")");
            check(p.vx() == 0.05 && p.vy() == 0.07 && p.vz() == -0.03, "p velocity unchanged");
            check(other.px() == 20.0 && other.pz() == 20.0, "slot 9 particle unaffected");
            check(wall.moveCalls == 10, "wall.move called 10 times");
            check(wall.vx() == -0.05 && wall.vy() == 0.02 && wall.vz() == 0.04, "wall collision preserves velocity");

            // Tick 11: field expired, no further movement.
            Mc264WeatherControl.stepWindTick();
            check(Math.abs(p.px() - 25.0) < 1e-6 && Math.abs(p.pz() - 17.5) < 1e-6, "no drift after expiry");
            check(wall.moveCalls == 10, "wall.move not called after expiry");
        }
        Mc264WeatherControl.reset();
        check(!Mc264WeatherControl.hasAnyWindField(), "reset clears wind field");
    }

    private static void putWorldItem(ByteBuffer bb, int idx, long hash, int metaId, int flags) {
        int o = WorldRenderCodec.HEADER_BYTES + idx * WorldRenderCodec.WORLD_ITEM_BYTES;
        bb.putLong(o, hash);
        bb.putInt(o + 8, metaId);
        bb.put(o + 12, (byte) 0);
        bb.put(o + 13, (byte) WorldRenderCodec.SPACE_WORLD);
        bb.put(o + 14, (byte) 15);
        bb.put(o + 15, (byte) 15);
        bb.putDouble(o + 16, 1.0);
        bb.putDouble(o + 24, 65.0);
        bb.putDouble(o + 32, 2.0);
        bb.putFloat(o + 40, 0.0f);
        bb.putFloat(o + 44, 0.0f);
        bb.putFloat(o + 48, 0.0f);
        bb.putFloat(o + 52, 1.0f);
        bb.putFloat(o + 56, 1.0f);
        bb.putFloat(o + 60, 1.0f);
        bb.putFloat(o + 64, 1.0f);
        bb.putShort(o + 68, (short) flags);
        bb.putShort(o + 70, (short) 0);
    }

    private static void testWorldRenderBlockStateFlags() {
        checkEq(1 << 5, WorldRenderCodec.ITEM_FLAG_BLOCK_STATE, "ITEM_FLAG_BLOCK_STATE");
        checkEq(1 << 6, WorldRenderCodec.ITEM_FLAG_BLOCK_CORNER_ORIGIN, "ITEM_FLAG_BLOCK_CORNER_ORIGIN");

        int n = 6;
        ByteBuffer bb = ByteBuffer.allocate(WorldRenderCodec.HEADER_BYTES + n * WorldRenderCodec.WORLD_ITEM_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_ITEMS);
        bb.putInt(4, n);
        // 0: valid block by stateId with hash=0
        putWorldItem(bb, 0, 0L, 42, WorldRenderCodec.ITEM_FLAG_BLOCK_STATE);
        // 1: valid block by hash with corner origin
        putWorldItem(bb, 1, 0xCAFEL, 0,
            WorldRenderCodec.ITEM_FLAG_BLOCK_STATE | WorldRenderCodec.ITEM_FLAG_BLOCK_CORNER_ORIGIN);
        // 2: invalid hash=0 + metaId=0 even with BLOCK_STATE
        putWorldItem(bb, 2, 0L, 0, WorldRenderCodec.ITEM_FLAG_BLOCK_STATE);
        // 3: invalid hash=0 + metaId=42 without BLOCK_STATE
        putWorldItem(bb, 3, 0L, 42, 0);
        // 4: invalid metaId=-1 with BLOCK_STATE
        putWorldItem(bb, 4, 0L, -1, WorldRenderCodec.ITEM_FLAG_BLOCK_STATE);
        // 5: invalid unknown flag bit 8
        putWorldItem(bb, 5, 0xCAFEL, 0, 1 << 8);

        ArrayList<WorldItem> world = new ArrayList<>();
        ArrayList<WorldItem> main = new ArrayList<>();
        ArrayList<WorldItem> off = new ArrayList<>();
        ArrayList<WorldItem> cam = new ArrayList<>();
        checkEq(2, WorldRenderCodec.decodeWorldItems(bb, world, main, off, cam), "2 valid block items");
        checkEq(0, cam.size(), "no camera items");
        checkEq(42, world.get(0).metaId(), "item 0 metaId");
        checkEq(0xCAFEL, world.get(1).itemHash(), "item 1 hash");
    }

    private static void testMbx1AndMapColorParity() throws Exception {
        MbxBlockEntry e0 = new MbxBlockEntry(11L, 12L, 13L, HostCallCodec.MBX1_HOST_SELF, "AirBlock", 0x05);
        MbxBlockEntry e1 = new MbxBlockEntry(21L, 22L, 23L, HostCallCodec.MBX1_HOST_SELF, "SandBlock", 0x03, 61);
        checkEq(0, e0.mapColorId(), "6-arg ctor default 0");
        byte[] mbx = HostCallCodec.encodeMbx1(List.of(e0, e1), List.of(), List.of(), List.of(), List.of());
        int w0 = PlayerOpsCodec.le32(mbx, 40 + 36);
        int w1 = PlayerOpsCodec.le32(mbx, 40 + 40 + 36);
        checkEq(0x05, w0, "e0 word +36");
        checkEq(0x03 | (61 << 8), w1, "e1 word +36 packs mapColorId 61");

        if (!hasRuntimeDeps()) {
            return;
        }
        // Verify 26.4.1 MapColor count (0..=61) and exact parity with packages/sdk/weather_vfx.blood.
        check(MapColor.byId(62) == MapColor.NONE, "MapColor 62 is NONE");
        check(MapColor.byId(63) == MapColor.NONE, "MapColor 63 is NONE");

        Path bloodFile = Path.of("packages/sdk/weather_vfx.blood");
        if (!Files.isRegularFile(bloodFile)) {
            bloodFile = Path.of("../../packages/sdk/weather_vfx.blood");
        }
        check(Files.isRegularFile(bloodFile), "found weather_vfx.blood");
        String src = Files.readString(bloodFile, StandardCharsets.UTF_8);
        int start = src.indexOf("MAP_COLOR_PALETTE: [u32; 62] = [");
        check(start >= 0, "MAP_COLOR_PALETTE marker");
        int end = src.indexOf("]", start + 32);
        Matcher m = Pattern.compile("(\\d+)u32").matcher(src.substring(start + 32, end));
        ArrayList<Integer> palette = new ArrayList<>();
        while (m.find()) {
            palette.add(Integer.valueOf(Integer.parseUnsignedInt(m.group(1))));
        }
        checkEq(62, palette.size(), "62 palette entries");

        int[] mods = { 180, 220, 255, 135 };
        MapColor.Brightness[] brs = {
            MapColor.Brightness.LOW,
            MapColor.Brightness.NORMAL,
            MapColor.Brightness.HIGH,
            MapColor.Brightness.LOWEST,
        };
        for (int id = 0; id < 62; id++) {
            MapColor mc = MapColor.byId(id);
            checkEq(id, mc.id, "MapColor.id " + id);
            int base = palette.get(id).intValue();
            checkEq(mc.col, base, "MapColor.col " + id);
            for (int bi = 0; bi < 4; bi++) {
                int want = mc.calculateARGBColor(brs[bi]);
                int got;
                if (id == 0) {
                    got = 0;
                } else {
                    int mod = mods[bi];
                    int r = (((base >>> 16) & 0xFF) * mod) / 255;
                    int g = (((base >>> 8) & 0xFF) * mod) / 255;
                    int b = ((base & 0xFF) * mod) / 255;
                    got = 0xFF00_0000 | (r << 16) | (g << 8) | b;
                }
                checkEq(Integer.toUnsignedLong(want), Integer.toUnsignedLong(got),
                    "MapColor.calculateARGBColor id=" + id + " b=" + bi);
            }
        }
    }

    private static void testWeatherRadiusOption() {
        checkEq(6, DebugScreenCodec.OPT_WEATHER_RADIUS, "OPT_WEATHER_RADIUS == 6");
        check(DebugScreenCodec.isKnownClientOption(DebugScreenCodec.OPT_WEATHER_RADIUS), "known");
        check(!DebugScreenCodec.isWritableClientOption(DebugScreenCodec.OPT_WEATHER_RADIUS), "read-only");
        byte[] setReq = new byte[8];
        PlayerOpsCodec.putLe32(setReq, 0, DebugScreenCodec.OPT_WEATHER_RADIUS);
        PlayerOpsCodec.putLe32(setReq, 4, 5);
        byte[] out = new byte[1];
        checkEq(1, Mc264DebugScreen.handleOptionSet(null, setReq, 8, out, 1), "handleOptionSet rc");
        checkEq(0, out[0], "handleOptionSet refuses OPT_WEATHER_RADIUS");
    }

    private static void checkNear(float want, float got, float eps, String msg) {
        checks++;
        if (!Float.isFinite(got) || Math.abs(want - got) > eps) {
            throw new AssertionError("[Mc264PillarKPrTest] FAIL: " + msg + " (want=" + want + ", got=" + got + ")");
        }
    }

    private static void putWeatherQuad(
        ByteBuffer buf, int base, int stride, int q,
        float x0, float x1, float topY, float bottomY, float z0, float z1, int tag
    ) {
        int o = base + q * stride * 4;
        float[][] verts = {
            { x0, topY, z0 },
            { x1, topY, z1 },
            { x1, bottomY, z1 },
            { x0, bottomY, z0 },
        };
        for (int v = 0; v < 4; v++) {
            int vo = o + v * stride;
            buf.putFloat(vo, verts[v][0]);
            buf.putFloat(vo + 4, verts[v][1]);
            buf.putFloat(vo + 8, verts[v][2]);
            for (int b = 12; b < stride; b += 4) {
                buf.putInt(vo + b, tag ^ (v * 31 + b));
            }
        }
    }

    private static void testWeatherLean() {
        Mc264ClientParticles.reset();
        check(!Mc264WeatherControl.isWeatherLeanActive(), "lean starts inactive");
        check(!Mc264WeatherControl.hasAnyWeatherLeanEntry(), "lean starts empty");

        // Codec checks.
        checkEq(420, ClientVfxCodec.SYNC_OP_SET_WEATHER_LEAN, "SYNC_OP_SET_WEATHER_LEAN");
        check(ClientVfxCodec.isClientSyncOp(420), "isClientSyncOp 420");
        check(!ClientVfxCodec.isCommonSyncOp(420), "!isCommonSyncOp 420");
        check(!ClientVfxCodec.isClientSyncOp(429), "!isClientSyncOp 429");
        checkNear(0.75f, ClientVfxCodec.WEATHER_LEAN_MAX, 0.0f, "WEATHER_LEAN_MAX");
        checkEq(10, ClientVfxCodec.WEATHER_LEAN_TTL_TICKS, "WEATHER_LEAN_TTL_TICKS");
        checkEq(20, ClientVfxCodec.SET_WEATHER_LEAN_SYNC_BYTES, "SET_WEATHER_LEAN_SYNC_BYTES");
        check(ClientVfxCodec.isValidWeatherLean(0.3f, -0.2f, 0.5f, -0.4f), "finite lean valid");
        check(!ClientVfxCodec.isValidWeatherLean(Float.NaN, 0f, 0f, 0f), "NaN rx rejected");
        check(!ClientVfxCodec.isValidWeatherLean(0f, Float.POSITIVE_INFINITY, 0f, 0f), "+Inf rz rejected");
        check(!ClientVfxCodec.isValidWeatherLean(0f, 0f, Float.NEGATIVE_INFINITY, 0f), "-Inf sx rejected");
        check(!ClientVfxCodec.isValidWeatherLean(0f, 0f, 0f, Float.NaN), "NaN sz rejected");
        checkEq(0, Float.floatToRawIntBits(ClientVfxCodec.clampWeatherLean(-0.0f)), "-0.0 normalized");
        checkNear(0.75f, ClientVfxCodec.clampWeatherLean(9.0f), 0.0f, "clamp hi");
        checkNear(-0.75f, ClientVfxCodec.clampWeatherLean(-9.0f), 0.0f, "clamp lo");

        // Zero-lean fast path leaves buffer untouched without loading Minecraft.
        WeatherRenderState wrs = new WeatherRenderState();
        wrs.rainColumns.add(new WeatherEffectRenderer.ColumnInstance(1, 2, 60, 70, 0f, 0f, 0));
        wrs.snowColumns.add(new WeatherEffectRenderer.ColumnInstance(3, 4, 62, 68, 0f, 0f, 0));
        ByteBuffer untouched = ByteBuffer.allocate(2 * 4 * 28).order(ByteOrder.nativeOrder());
        putWeatherQuad(untouched, 0, 28, 0, 1.0f, 2.0f, 10.0f, 0.0f, 3.0f, 3.0f, 0x1111);
        putWeatherQuad(untouched, 0, 28, 1, -1.0f, 0.0f, 6.0f, 0.0f, 2.0f, 2.0f, 0x2222);
        byte[] before = untouched.array().clone();
        Mc264WeatherControl.onWeatherPrepareHead(wrs);
        Mc264WeatherControl.onWeatherUploadHead(untouched);
        check(java.util.Arrays.equals(before, untouched.array()), "zero lean leaves buffer untouched");

        // Sync-op validation and per-slot clamp-before-sum + total clamp.
        byte[] req = new byte[20];
        byte[] out = new byte[1];
        checkEq(-1, Mc264WeatherControl.syncSetWeatherLean(null, req, 19, out, 1), "short lean -> -1");
        checkEq(-1, Mc264WeatherControl.syncSetWeatherLean(null, req, 21, out, 1), "long lean -> -1");
        checkEq(-1, Mc264WeatherControl.syncSetWeatherLean(null, req, 20, out, 0), "small out -> -1");
        PlayerOpsCodec.putLe32(req, 0, 1024);
        checkEq(1, Mc264WeatherControl.syncSetWeatherLean(null, req, 20, out, 1), "bad slot rc");
        checkEq(0, out[0], "bad slot rejected");
        PlayerOpsCodec.putLe32(req, 0, 1);
        PlayerOpsCodec.putLe32(req, 4, Float.floatToRawIntBits(Float.NaN));
        checkEq(1, Mc264WeatherControl.syncSetWeatherLean(null, req, 20, out, 1), "NaN rc");
        checkEq(0, out[0], "NaN rejected");
        check(!Mc264WeatherControl.isWeatherLeanActive(), "rejected calls stay inactive");

        // Slot 1: (1.0, 0.5, 0.25, -2.0) -> clamped (0.75, 0.5, 0.25, -0.75).
        PlayerOpsCodec.putLe32(req, 0, 1);
        PlayerOpsCodec.putLe32(req, 4, Float.floatToRawIntBits(1.0f));
        PlayerOpsCodec.putLe32(req, 8, Float.floatToRawIntBits(0.5f));
        PlayerOpsCodec.putLe32(req, 12, Float.floatToRawIntBits(0.25f));
        PlayerOpsCodec.putLe32(req, 16, Float.floatToRawIntBits(-2.0f));
        checkEq(1, Mc264WeatherControl.syncSetWeatherLean(null, req, 20, out, 1), "slot 1 rc");
        checkEq(1, out[0], "slot 1 ok");
        check(Mc264WeatherControl.isWeatherLeanActive(), "lean active after slot 1");

        // Slot 2: (-0.5, 0.5, 0.125, -0.5) -> sum (0.25, 0.75, 0.375, -0.75).
        check(Mc264WeatherControl.setWeatherLean(2, -0.5f, 0.5f, 0.125f, -0.5f), "slot 2 ok");
        float[] tgt = Mc264WeatherControl.weatherLeanTarget();
        checkNear(0.25f, tgt[0], 1e-6f, "sum rx (per-mod clamped before sum)");
        checkNear(0.75f, tgt[1], 1e-6f, "sum rz (total clamped hi)");
        checkNear(0.375f, tgt[2], 1e-6f, "sum sx");
        checkNear(-0.75f, tgt[3], 1e-6f, "sum sz (total clamped lo)");

        // 10-tick TTL expiry and refresh.
        for (int i = 0; i < 5; i++) {
            Mc264WeatherControl.stepWeatherLeanTick();
        }
        check(Mc264WeatherControl.setWeatherLean(2, -0.5f, 0.5f, 0.125f, -0.5f), "slot 2 refresh");
        for (int i = 0; i < 4; i++) {
            Mc264WeatherControl.stepWeatherLeanTick();
        }
        checkNear(0.25f, Mc264WeatherControl.weatherLeanTarget()[0], 1e-6f, "slot 1 alive at tick 9");
        Mc264WeatherControl.stepWeatherLeanTick();
        tgt = Mc264WeatherControl.weatherLeanTarget();
        checkNear(-0.5f, tgt[0], 1e-6f, "slot 1 expired at tick 10");
        checkNear(0.5f, tgt[1], 1e-6f, "slot 2 remains at tick 10");
        for (int i = 0; i < 5; i++) {
            Mc264WeatherControl.stepWeatherLeanTick();
        }
        check(!Mc264WeatherControl.hasAnyWeatherLeanEntry(), "slot 2 expired at tick 15");
        check(!Mc264WeatherControl.isWeatherLeanActive(), "inactive when target and cur both 0");

        // Frame-rate-independent easing: 60 Hz (6 steps) vs 120 Hz (12 steps) over 100 ms match.
        Mc264WeatherControl.clearWeatherLean();
        check(Mc264WeatherControl.setWeatherLean(1, 0.4f, 0.0f, 0.0f, -0.6f), "ease 60 set");
        long t0 = 1_000_000_000L;
        Mc264WeatherControl.stepWeatherLeanAt(t0);
        float first = Mc264WeatherControl.weatherLeanCurrent()[0];
        check(first > 0.0f && first < 0.4f, "first step eases smoothly without jumping");
        long dt60 = 16_666_666L;
        for (int i = 1; i <= 6; i++) {
            Mc264WeatherControl.stepWeatherLeanAt(t0 + i * dt60);
        }
        float at60 = Mc264WeatherControl.weatherLeanCurrent()[0];

        Mc264WeatherControl.clearWeatherLean();
        check(Mc264WeatherControl.setWeatherLean(1, 0.4f, 0.0f, 0.0f, -0.6f), "ease 120 set");
        Mc264WeatherControl.stepWeatherLeanAt(t0);
        long dt120 = 8_333_333L;
        for (int i = 1; i <= 12; i++) {
            Mc264WeatherControl.stepWeatherLeanAt(t0 + i * dt120);
        }
        float at120 = Mc264WeatherControl.weatherLeanCurrent()[0];
        checkNear(at60, at120, 1e-4f, "60 Hz and 120 Hz easing match");

        // Paused frame freezes eased value and advances anchor without jumping.
        Mc264WeatherControl.prepareWeatherLean(wrs, t0 + 5_000_000_000L, true);
        checkNear(at120, Mc264WeatherControl.weatherLeanCurrent()[0], 0.0f, "paused freezes lean");

        // Converges and snaps cleanly to target, then decays and snaps to 0 after clearSlot.
        long tn = t0 + 5_000_000_000L;
        for (int i = 1; i <= 20; i++) {
            Mc264WeatherControl.stepWeatherLeanAt(tn + i * 100_000_000L);
        }
        checkNear(0.4f, Mc264WeatherControl.weatherLeanCurrent()[0], 0.0f, "snaps to target rx");
        checkNear(-0.6f, Mc264WeatherControl.weatherLeanCurrent()[3], 0.0f, "snaps to target sz");

        Mc264ClientParticles.clearSlot(1);
        checkNear(0.0f, Mc264WeatherControl.weatherLeanTarget()[0], 0.0f, "clearSlot zeros target");
        check(Mc264WeatherControl.isWeatherLeanActive(), "still active while easing back to 0");
        tn += 2_000_000_000L;
        for (int i = 1; i <= 20; i++) {
            Mc264WeatherControl.stepWeatherLeanAt(tn + i * 100_000_000L);
        }
        checkNear(0.0f, Mc264WeatherControl.weatherLeanCurrent()[0], 0.0f, "decays and snaps to 0");
        check(!Mc264WeatherControl.isWeatherLeanActive(), "deactivates after snapping to 0");

        // Vertex buffer tilt: top vertices (0, 1) move against wind (-lean * height);
        // bottom vertices (2, 3), UVs/color/light, and buffer position/limit stay exact.
        int stride = 28;
        int lead = 16;
        ByteBuffer vb = ByteBuffer.allocate(lead + 2 * 4 * stride).order(ByteOrder.nativeOrder());
        putWeatherQuad(vb, lead, stride, 0, 1.0f, 2.0f, 10.0f, 0.0f, 3.0f, 3.5f, 0xAAAA);
        putWeatherQuad(vb, lead, stride, 1, -2.0f, -1.0f, 8.0f, 2.0f, 4.0f, 4.5f, 0x5555);
        vb.position(lead);
        int savedLimit = vb.limit();
        // Rain height = 10, lean = (0.3, -0.2) -> top delta = (-3.0, +2.0).
        // Snow height = 6,  lean = (-0.5, 0.25) -> top delta = (+3.0, -1.5).
        Mc264WeatherControl.applyWeatherLeanToBuffer(vb, stride, 0, 1, 1, 0.3f, -0.2f, -0.5f, 0.25f);
        checkEq(lead, vb.position(), "position preserved");
        checkEq(savedLimit, vb.limit(), "limit preserved");
        // Rain quad.
        checkNear(-2.0f, vb.getFloat(lead), 1e-5f, "rain v0.x");
        checkNear(10.0f, vb.getFloat(lead + 4), 0.0f, "rain v0.y");
        checkNear(5.0f, vb.getFloat(lead + 8), 1e-5f, "rain v0.z");
        checkNear(-1.0f, vb.getFloat(lead + stride), 1e-5f, "rain v1.x");
        checkNear(5.5f, vb.getFloat(lead + stride + 8), 1e-5f, "rain v1.z");
        checkNear(2.0f, vb.getFloat(lead + 2 * stride), 0.0f, "rain v2.x fixed");
        checkNear(0.0f, vb.getFloat(lead + 2 * stride + 4), 0.0f, "rain v2.y fixed");
        checkNear(3.5f, vb.getFloat(lead + 2 * stride + 8), 0.0f, "rain v2.z fixed");
        checkNear(1.0f, vb.getFloat(lead + 3 * stride), 0.0f, "rain v3.x fixed");
        checkNear(3.0f, vb.getFloat(lead + 3 * stride + 8), 0.0f, "rain v3.z fixed");
        checkEq(0xAAAA ^ 12, vb.getInt(lead + 12), "rain v0 attrs preserved");
        // Snow quad.
        int so = lead + 4 * stride;
        checkNear(1.0f, vb.getFloat(so), 1e-5f, "snow v0.x");
        checkNear(2.5f, vb.getFloat(so + 8), 1e-5f, "snow v0.z");
        checkNear(2.0f, vb.getFloat(so + stride), 1e-5f, "snow v1.x");
        checkNear(3.0f, vb.getFloat(so + stride + 8), 1e-5f, "snow v1.z");
        checkNear(-1.0f, vb.getFloat(so + 2 * stride), 0.0f, "snow v2.x fixed");
        checkNear(4.5f, vb.getFloat(so + 2 * stride + 8), 0.0f, "snow v2.z fixed");
        checkNear(-2.0f, vb.getFloat(so + 3 * stride), 0.0f, "snow v3.x fixed");
        checkNear(4.0f, vb.getFloat(so + 3 * stride + 8), 0.0f, "snow v3.z fixed");
        checkEq(0x5555 ^ 12, vb.getInt(so + 12), "snow v0 attrs preserved");

        // Read-only and undersized buffers are ignored safely.
        Mc264WeatherControl.applyWeatherLeanToBuffer(vb.asReadOnlyBuffer(), stride, 0, 1, 1, 0.5f, 0f, 0f, 0f);
        Mc264WeatherControl.applyWeatherLeanToBuffer(vb, stride, 0, 5, 5, 0.5f, 0f, 0f, 0f);
        checkNear(-2.0f, vb.getFloat(lead), 1e-5f, "undersized/ro ignored");

        // onWorldSwap clears and snaps lean immediately while preserving weatherSuppressMask.
        check(Mc264WeatherControl.setWeatherSuppress(3, ClientVfxCodec.WEATHER_SUPPRESS_SNOW_RENDER), "ws 3");
        check(Mc264WeatherControl.setWeatherLean(3, 0.5f, 0.25f, 0.0f, 0.0f), "lean 3");
        Mc264WeatherControl.stepWeatherLeanAt(10_000_000_000L);
        check(Mc264WeatherControl.weatherLeanCurrent()[0] > 0.0f, "cur nonzero before world swap");
        Mc264WeatherControl.onWorldSwap();
        check(!Mc264WeatherControl.isWeatherLeanActive(), "world swap clears leanActive");
        checkNear(0.0f, Mc264WeatherControl.weatherLeanCurrent()[0], 0.0f, "world swap snaps cur to 0");
        checkNear(0.0f, Mc264WeatherControl.weatherLeanTarget()[0], 0.0f, "world swap clears target");
        checkEq(ClientVfxCodec.WEATHER_SUPPRESS_SNOW_RENDER,
            Mc264WeatherControl.weatherSuppressMask(), "world swap keeps suppress");

        // All-zero clears slot; reset (disconnect/shutdown) snaps immediately.
        check(Mc264WeatherControl.setWeatherLean(3, 0.5f, 0f, 0f, 0f), "lean 3 again");
        check(Mc264WeatherControl.setWeatherLean(3, -0.0f, 0f, 0f, 0f), "lean 3 zero clear");
        check(!Mc264WeatherControl.hasAnyWeatherLeanEntry(), "zero removes slot");
        check(Mc264WeatherControl.setWeatherLean(4, 0.3f, 0.3f, 0.3f, 0.3f), "lean 4");
        Mc264WeatherControl.stepWeatherLeanAt(20_000_000_000L);
        Mc264ClientParticles.reset();
        check(!Mc264WeatherControl.isWeatherLeanActive(), "reset snaps lean inactive");
        checkNear(0.0f, Mc264WeatherControl.weatherLeanCurrent()[0], 0.0f, "reset snaps cur to 0");
    }

    private static void testSkyOverride() {
        Mc264ClientParticles.reset();
        check(!Mc264WeatherControl.isSkyOverrideActive(), "sky starts inactive");
        check(!Mc264WeatherControl.hasSkyDayTimeOverride(), "sky day_time starts inactive");
        checkEq(-1L, Mc264WeatherControl.skyOverrideDayTime(), "sky day_time starts -1");
        checkNear(-1.0f, Mc264WeatherControl.skyOverrideRain(), 0.0f, "sky rain starts -1");
        checkNear(-1.0f, Mc264WeatherControl.skyOverrideThunder(), 0.0f, "sky thunder starts -1");

        // Codec constants and normalization.
        checkEq(428, ClientVfxCodec.SYNC_OP_SET_SKY_OVERRIDE, "SYNC_OP_SET_SKY_OVERRIDE");
        check(ClientVfxCodec.isClientSyncOp(428), "isClientSyncOp 428");
        check(!ClientVfxCodec.isCommonSyncOp(428), "!isCommonSyncOp 428");
        check(!ClientVfxCodec.isClientSyncOp(429), "!isClientSyncOp 429");
        checkEq(-1L, ClientVfxCodec.SKY_OVERRIDE_TIME_INHERIT, "SKY_OVERRIDE_TIME_INHERIT");
        checkNear(-1.0f, ClientVfxCodec.SKY_OVERRIDE_WEATHER_INHERIT, 0.0f, "SKY_OVERRIDE_WEATHER_INHERIT");
        checkEq(192_000L, ClientVfxCodec.SKY_OVERRIDE_DAY_TIME_PERIOD, "SKY_OVERRIDE_DAY_TIME_PERIOD");
        checkEq(20, ClientVfxCodec.SET_SKY_OVERRIDE_SYNC_BYTES, "SET_SKY_OVERRIDE_SYNC_BYTES");
        check(ClientVfxCodec.isValidSkyOverride(-1.0f, 0.5f), "finite sky valid");
        check(!ClientVfxCodec.isValidSkyOverride(Float.NaN, 0.0f), "NaN rain rejected");
        check(!ClientVfxCodec.isValidSkyOverride(0.0f, Float.NaN), "NaN thunder rejected");
        check(!ClientVfxCodec.isValidSkyOverride(Float.POSITIVE_INFINITY, 0.0f), "+Inf rain rejected");
        check(!ClientVfxCodec.isValidSkyOverride(Float.NEGATIVE_INFINITY, 0.0f), "-Inf rain rejected");
        check(!ClientVfxCodec.isValidSkyOverride(0.0f, Float.POSITIVE_INFINITY), "+Inf thunder rejected");
        check(!ClientVfxCodec.isValidSkyOverride(0.0f, Float.NEGATIVE_INFINITY), "-Inf thunder rejected");
        checkEq(-1L, ClientVfxCodec.normalizeSkyDayTime(-1L), "day_time -1 -> -1");
        checkEq(-1L, ClientVfxCodec.normalizeSkyDayTime(Long.MIN_VALUE), "day_time MIN -> -1");
        checkEq(0L, ClientVfxCodec.normalizeSkyDayTime(0L), "day_time 0 -> 0");
        checkEq(6000L, ClientVfxCodec.normalizeSkyDayTime(6000L), "day_time 6000");
        checkEq(114_000L, ClientVfxCodec.normalizeSkyDayTime(114_000L), "day_time preserves moon phase");
        checkEq(0L, ClientVfxCodec.normalizeSkyDayTime(192_000L), "day_time wraps 192000 -> 0");
        checkEq(Long.MAX_VALUE % 192_000L, ClientVfxCodec.normalizeSkyDayTime(Long.MAX_VALUE), "day_time wraps MAX");
        checkNear(-1.0f, ClientVfxCodec.normalizeSkyWeather(-0.001f), 0.0f, "neg weather -> -1");
        checkNear(-1.0f, ClientVfxCodec.normalizeSkyWeather(-999.0f), 0.0f, "large neg weather -> -1");
        checkEq(0, Float.floatToRawIntBits(ClientVfxCodec.normalizeSkyWeather(-0.0f)), "-0.0 normalized to +0.0");
        checkNear(0.5f, ClientVfxCodec.normalizeSkyWeather(0.5f), 0.0f, "0.5 kept");
        checkNear(1.0f, ClientVfxCodec.normalizeSkyWeather(3.5f), 0.0f, ">1 clamped to 1");

        // Sync-call framing and validation.
        byte[] req = new byte[24];
        byte[] out = new byte[1];
        checkEq(-1, Mc264WeatherControl.syncSetSkyOverride(null, null, 20, out, 1), "null in -> -1");
        checkEq(-1, Mc264WeatherControl.syncSetSkyOverride(null, req, 19, out, 1), "short in -> -1");
        checkEq(-1, Mc264WeatherControl.syncSetSkyOverride(null, req, 21, out, 1), "long in -> -1");
        checkEq(-1, Mc264WeatherControl.syncSetSkyOverride(null, req, 20, out, 0), "small out -> -1");
        ByteBuffer bb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 1024).putLong(4, 6000L).putFloat(12, 0.0f).putFloat(16, 0.0f);
        checkEq(1, Mc264WeatherControl.syncSetSkyOverride(null, req, 20, out, 1), "bad slot rc");
        checkEq(0, out[0], "bad slot rejected");
        bb.putInt(0, -1);
        checkEq(1, Mc264WeatherControl.syncSetSkyOverride(null, req, 20, out, 1), "neg slot rc");
        checkEq(0, out[0], "neg slot rejected");
        bb.putInt(0, 1).putLong(4, 6000L).putFloat(12, Float.NaN).putFloat(16, 0.0f);
        checkEq(1, Mc264WeatherControl.syncSetSkyOverride(null, req, 20, out, 1), "NaN rc");
        checkEq(0, out[0], "NaN rejected");
        bb.putFloat(12, -1.0f).putFloat(16, Float.NEGATIVE_INFINITY);
        checkEq(1, Mc264WeatherControl.syncSetSkyOverride(null, req, 20, out, 1), "-Inf rc");
        checkEq(0, out[0], "-Inf rejected");
        check(!Mc264WeatherControl.isSkyOverrideActive(), "rejected calls stay inactive");

        // Valid sync call on slot 1 (day_time wrapped, rain clamped, thunder inherited).
        long ep0 = Mc264WeatherControl.skyOverrideEpoch();
        bb.putInt(0, 1).putLong(4, 198_000L).putFloat(12, 2.5f).putFloat(16, -5.0f);
        checkEq(1, Mc264WeatherControl.syncSetSkyOverride(null, req, 20, out, 1), "slot 1 rc");
        checkEq(1, out[0], "slot 1 ok");
        check(Mc264WeatherControl.isSkyOverrideActive(), "active after slot 1");
        check(Mc264WeatherControl.hasSkyDayTimeOverride(), "day_time active");
        checkEq(6000L, Mc264WeatherControl.skyOverrideDayTime(), "198000 wrapped to 6000");
        checkNear(1.0f, Mc264WeatherControl.skyOverrideRain(), 0.0f, "2.5 clamped to 1.0");
        checkNear(-1.0f, Mc264WeatherControl.skyOverrideThunder(), 0.0f, "thunder inherited");
        long ep1 = Mc264WeatherControl.skyOverrideEpoch();
        check(ep1 > ep0, "epoch bumped on change");

        // Idempotent refresh does not bump epoch; invalid call preserves existing entry.
        check(Mc264WeatherControl.setSkyOverride(1, 6000L, 1.0f, -1.0f), "idempotent refresh ok");
        checkEq(ep1, Mc264WeatherControl.skyOverrideEpoch(), "idempotent refresh keeps epoch");
        check(!Mc264WeatherControl.setSkyOverride(1, 12000L, Float.NaN, 0.0f), "NaN rejected with active");
        checkEq(6000L, Mc264WeatherControl.skyOverrideDayTime(), "rejected call keeps 6000");

        // Per-component latest-writer-wins composition across slots.
        check(Mc264WeatherControl.setSkyOverride(2, -1L, 0.25f, 0.75f), "slot 2 ok");
        checkEq(6000L, Mc264WeatherControl.skyOverrideDayTime(), "slot 1 time preserved");
        checkNear(0.25f, Mc264WeatherControl.skyOverrideRain(), 0.0f, "slot 2 rain wins");
        checkNear(0.75f, Mc264WeatherControl.skyOverrideThunder(), 0.0f, "slot 2 thunder wins");

        // Render-level resolution respects canHaveWeather and null-level guards.
        checkNear(0.25f, Mc264WeatherControl.resolveRainLevel(0.9f, true), 0.0f, "rain resolved when weather ok");
        checkNear(0.9f, Mc264WeatherControl.resolveRainLevel(0.9f, false), 0.0f, "rain unchanged when !canHaveWeather");
        checkNear(0.75f, Mc264WeatherControl.resolveThunderLevel(0.1f, true), 0.0f, "thunder resolved when weather ok");
        checkNear(0.1f, Mc264WeatherControl.resolveThunderLevel(0.1f, false), 0.0f, "thunder unchanged when !canHaveWeather");
        checkNear(0.25f, Mc264WeatherControl.onRenderRainLevel(null, 1.0f), 0.0f, "onRenderRainLevel null level");
        checkNear(0.75f, Mc264WeatherControl.onRenderThunderLevel(null, 1.0f), 0.0f, "onRenderThunderLevel null level");
        checkEq(6000L, Mc264WeatherControl.effectiveDayTime(null), "effectiveDayTime null level");

        // Interaction with set_weather_suppress: suppress still hides rain/snow columns & ticks.
        check(Mc264WeatherControl.setWeatherSuppress(3, ClientVfxCodec.WEATHER_SUPPRESS_VALID_MASK), "suppress all");
        WeatherRenderState wrs = new WeatherRenderState();
        wrs.intensity = 1.0f;
        check(Mc264WeatherControl.onWeatherExtractHead(wrs), "suppress vetoes even with sky rain override");
        check(Mc264WeatherControl.onTickWeatherEffectsHead(), "suppress vetoes weather tick even with sky rain override");
        checkNear(0.25f, Mc264WeatherControl.skyOverrideRain(), 0.0f, "sky rain override unaffected by suppress");
        check(Mc264WeatherControl.setWeatherSuppress(3, 0), "clear suppress");

        // Slot 2 overrides time too, then clearing slot 2 restores slot 1.
        check(Mc264WeatherControl.setSkyOverride(2, 18_000L, -1.0f, 0.5f), "slot 2 replaces own entry");
        checkEq(18_000L, Mc264WeatherControl.skyOverrideDayTime(), "slot 2 time wins");
        checkNear(1.0f, Mc264WeatherControl.skyOverrideRain(), 0.0f, "slot 1 rain restored when slot 2 inherits");
        checkNear(0.5f, Mc264WeatherControl.skyOverrideThunder(), 0.0f, "slot 2 thunder 0.5");
        Mc264ClientParticles.clearSlot(2);
        checkEq(6000L, Mc264WeatherControl.skyOverrideDayTime(), "clearSlot restores slot 1 time");
        checkNear(1.0f, Mc264WeatherControl.skyOverrideRain(), 0.0f, "clearSlot keeps slot 1 rain");
        checkNear(-1.0f, Mc264WeatherControl.skyOverrideThunder(), 0.0f, "clearSlot releases thunder");

        // All-negative clears own slot; -0.0f sets explicit clear 0.0f.
        check(Mc264WeatherControl.setSkyOverride(1, -1L, -0.0f, -1.0f), "slot 1 -0.0 rain");
        check(Mc264WeatherControl.isSkyOverrideActive(), "-0.0 rain counts as active 0.0");
        checkEq(0, Float.floatToRawIntBits(Mc264WeatherControl.skyOverrideRain()), "rain is +0.0");
        check(Mc264WeatherControl.setSkyOverride(1, -1L, -1.0f, -1.0f), "all-neg clears slot 1");
        check(!Mc264WeatherControl.isSkyOverrideActive(), "inactive after all-neg clear");
        checkNear(0.4f, Mc264WeatherControl.resolveRainLevel(0.4f, true), 0.0f, "vanilla rain when inactive");
        checkNear(0.3f, Mc264WeatherControl.resolveThunderLevel(0.3f, true), 0.0f, "vanilla thunder when inactive");

        // wrapClockManager delegates when day_time is unset and overrides matching/default clock when set.
        final long[] baseTicks = { 12_345L };
        ClockInstance baseInst = new ClockInstance() {
            @Override public long totalTicks() { return baseTicks[0]; }
            @Override public float partialTick() { return 0.5f; }
            @Override public float rate() { return 1.0f; }
            @Override public boolean isPaused() { return false; }
        };
        ClockManager wrappedNullDef = Mc264WeatherControl.wrapClockManager(c -> baseInst, null);
        checkEq(12_345L, wrappedNullDef.getInstance(null).totalTicks(), "clock delegates when unset");
        check(Mc264WeatherControl.setSkyOverride(5, 6000L, 1.0f, 1.0f), "slot 5 set");
        ClockInstance ovInst = wrappedNullDef.getInstance(null);
        checkEq(6000L, ovInst.totalTicks(), "default clock overridden to 6000");
        check(ovInst.isPaused() && ovInst.rate() == 0.0f && ovInst.partialTick() == 0.0f, "override clock paused");
        checkEq(12_345L, baseInst.totalTicks(), "base clock untouched");

        // onWorldSwap drops cached probe while keeping overrides; clearSkyOverride and reset clear all.
        Mc264WeatherControl.OverrideAttributeProbe probe = new Mc264WeatherControl.OverrideAttributeProbe();
        Mc264WeatherControl.seedCachedSkyProbeForTest(probe);
        check(Mc264WeatherControl.hasCachedSkyProbe(), "probe seeded");
        Mc264WeatherControl.onWorldSwap();
        check(!Mc264WeatherControl.hasCachedSkyProbe(), "world swap drops cached probe");
        check(Mc264WeatherControl.isSkyOverrideActive(), "world swap keeps sky override");
        checkEq(6000L, Mc264WeatherControl.skyOverrideDayTime(), "world swap keeps day_time");

        // Real 26.4.1 EnvironmentAttributeSystem + WeatherAttributes + Timeline + OverrideAttributeProbe.
        if (hasRuntimeDeps()) {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            HolderOwner<WorldClock> owner = new HolderOwner<>() {};
            Holder<WorldClock> defClock = Holder.Reference.createStandAlone(owner, WorldClocks.OVERWORLD);
            Holder<WorldClock> otherClock = Holder.Reference.createStandAlone(owner, WorldClocks.THE_END);
            ClockManager wrapped = Mc264WeatherControl.wrapClockManager(c -> baseInst, defClock);
            checkEq(6000L, wrapped.getInstance(defClock).totalTicks(), "overworld clock overridden");
            checkEq(12_345L, wrapped.getInstance(otherClock).totalTicks(), "unrelated clock delegates");
            Timeline tl = Timeline.builder(defClock)
                .setPeriodTicks(24_000)
                .addTrack(EnvironmentAttributes.SUN_ANGLE, b -> b.addKeyframe(0, 0.0f).addKeyframe(6000, 90.0f).addKeyframe(18000, 270.0f))
                .build();
            EnvironmentAttributeSystem.Builder eb = EnvironmentAttributeSystem.builder();
            eb.addTimelineLayer(Holder.direct(tl), wrapped);
            WeatherAttributes.addBuiltinLayers(eb, new WeatherAttributes.WeatherAccess() {
                @Override public float rainLevel() { return Mc264WeatherControl.resolveRainLevel(0.0f, true); }
                @Override public float thunderLevel() { return Mc264WeatherControl.resolveThunderLevel(0.0f, true); }
            });
            EnvironmentAttributeSystem env = eb.build();
            EnvironmentAttributeProbe vanillaProbe = new EnvironmentAttributeProbe();
            Mc264WeatherControl.OverrideAttributeProbe p = new Mc264WeatherControl.OverrideAttributeProbe();
            p.bindForTest(env, Vec3.ZERO, vanillaProbe, Mc264WeatherControl.skyOverrideEpoch());
            checkNear(90.0f, p.getValue(EnvironmentAttributes.SUN_ANGLE, 0.5f), 0.01f, "probe samples noon sun angle");
            float thunderSkyFactor = p.getValue(EnvironmentAttributes.SKY_LIGHT_FACTOR, 0.5f);
            // Switching to midnight + clear snaps immediately on next epoch without 1-tick stale lerp.
            check(Mc264WeatherControl.setSkyOverride(5, 18_000L, 0.0f, 0.0f), "slot 5 midnight clear");
            p.bindForTest(env, Vec3.ZERO, vanillaProbe, Mc264WeatherControl.skyOverrideEpoch());
            checkNear(270.0f, p.getValue(EnvironmentAttributes.SUN_ANGLE, 0.0f), 0.01f, "probe snaps to midnight at pt=0");
            float clearSkyFactor = p.getValue(EnvironmentAttributes.SKY_LIGHT_FACTOR, 0.5f);
            check(clearSkyFactor > thunderSkyFactor, "clear sky light factor brighter than thunder");
            // Music attribute delegates to vanilla probe.
            check(p.getValue(EnvironmentAttributes.MUSIC_VOLUME, 0.0f)
                .equals(vanillaProbe.getValue(EnvironmentAttributes.MUSIC_VOLUME, 0.0f)), "music delegates to vanilla");
            // Inheriting day_time interpolates across ticks from the base clock.
            baseTicks[0] = 0L;
            check(Mc264WeatherControl.setSkyOverride(5, -1L, 0.5f, 0.0f), "slot 5 inherit time");
            p.bindForTest(env, Vec3.ZERO, vanillaProbe, Mc264WeatherControl.skyOverrideEpoch());
            checkNear(0.0f, p.getValue(EnvironmentAttributes.SUN_ANGLE, 0.0f), 0.01f, "inherit time tick 0");
            // Step a small delta (200 ticks = 3 deg) so ANGLE_DEGREES partialTickLerp interpolates instead of snapping.
            baseTicks[0] = 200L;
            p.stepForTest(Vec3.ZERO);
            checkNear(1.5f, p.getValue(EnvironmentAttributes.SUN_ANGLE, 0.5f), 0.01f, "inherit time lerps pt=0.5");
        }

        // Pack-swap clear (clearSkyOverride) and disconnect clear (reset).
        Mc264WeatherControl.seedCachedSkyProbeForTest(probe);
        Mc264WeatherControl.clearSkyOverride();
        check(!Mc264WeatherControl.isSkyOverrideActive(), "clearSkyOverride clears active");
        check(!Mc264WeatherControl.hasCachedSkyProbe(), "clearSkyOverride drops probe");
        check(Mc264WeatherControl.setSkyOverride(6, 12_000L, 0.5f, 0.5f), "slot 6 set");
        Mc264ClientParticles.reset();
        check(!Mc264WeatherControl.isSkyOverrideActive(), "reset clears sky override");
        checkEq(-1L, Mc264WeatherControl.skyOverrideDayTime(), "reset restores -1 day_time");
    }

    public static void main(String[] args) throws Exception {
        testCodecAndWindScale();
        testWeatherSuppressAndSlotIsolation();
        testWeatherLean();
        testSkyOverride();
        testTintRules();
        testWindTracking();
        testWindField();
        testWorldRenderBlockStateFlags();
        testMbx1AndMapColorParity();
        testWeatherRadiusOption();
        System.out.println("[Mc264PillarKPrTest] PASS (" + checks + " checks"
            + (hasRuntimeDeps() ? ", incl. Particle+MapColor" : ", runtime classes skipped on compile-only CP") + ")");
    }

    private static boolean hasRuntimeDeps() {
        try {
            Class.forName("com.mojang.logging.LogUtils");
            Class.forName("org.slf4j.LoggerFactory");
            Class.forName("org.apache.commons.lang3.StringEscapeUtils");
            Class.forName("io.netty.handler.codec.DecoderException");
            Class.forName("com.mojang.util.UndashedUuid");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
