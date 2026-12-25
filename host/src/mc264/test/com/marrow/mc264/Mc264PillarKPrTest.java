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
import net.minecraft.world.level.material.MapColor;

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
        check(!ClientVfxCodec.isClientSyncOp(420), "!isClientSyncOp 420");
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
        // 5: invalid unknown flag bit 7
        putWorldItem(bb, 5, 0xCAFEL, 0, 1 << 7);

        ArrayList<WorldItem> world = new ArrayList<>();
        ArrayList<WorldItem> main = new ArrayList<>();
        ArrayList<WorldItem> off = new ArrayList<>();
        checkEq(2, WorldRenderCodec.decodeWorldItems(bb, world, main, off), "2 valid block items");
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

    public static void main(String[] args) throws Exception {
        testCodecAndWindScale();
        testWeatherSuppressAndSlotIsolation();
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
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
