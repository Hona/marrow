package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;

/**
 * Client-only Minecraft {@code 26.4.1} handler for per-mod-slot vanilla weather suppression
 * ({@code Gpu.set_weather_suppress}), {@link SingleQuadParticle} creation tint rules
 * ({@code Gpu.set_particle_tint_rule}), and per-tick wind acceleration on
 * {@code PARTICLE_FLAG_WIND_COUPLED} particles ({@code Gpu.set_client_particle_wind}).
 *
 * <p>All overrides are owned per mod slot ({@code 0..1023}) and cleared via
 * {@link #clearSlot(int)} on disable/quarantine/unload and {@link #reset()} on
 * disconnect/shutdown. Hot-path hooks guard on a single volatile read when unused.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES} so dedicated servers never
 * load {@code net.minecraft.client.*} classes.
 */
public final class Mc264WeatherControl {
    private static final int MAX_MOD_SLOTS = 1024;
    private static final int SUPPRESS_BOTH_RENDER =
        ClientVfxCodec.WEATHER_SUPPRESS_RAIN_RENDER | ClientVfxCodec.WEATHER_SUPPRESS_SNOW_RENDER;
    private static final int SUPPRESS_BOTH_TICK =
        ClientVfxCodec.WEATHER_SUPPRESS_SPLASH_PARTICLES | ClientVfxCodec.WEATHER_SUPPRESS_RAIN_SOUND;

    private static final VarHandle VH_XD;
    private static final VarHandle VH_YD;
    private static final VarHandle VH_ZD;

    static {
        VarHandle xd = null;
        VarHandle yd = null;
        VarHandle zd = null;
        try {
            MethodHandles.Lookup lk = MethodHandles.privateLookupIn(Particle.class, MethodHandles.lookup());
            xd = lk.findVarHandle(Particle.class, "xd", double.class);
            yd = lk.findVarHandle(Particle.class, "yd", double.class);
            zd = lk.findVarHandle(Particle.class, "zd", double.class);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            xd = null;
            yd = null;
            zd = null;
        }
        VH_XD = xd;
        VH_YD = yd;
        VH_ZD = zd;
    }

    record TintRule(int slot, long particleHash, int mode, int rgb, float mix) {}

    private record WindVec(float ax, float ay, float az) {}

    private static final class WindField {
        final int x0;
        final int z0;
        final int cell;
        final int nx;
        final int nz;
        final float[] flow;
        int remainingTicks;

        WindField(int x0, int z0, int cell, int nx, int nz, float[] flow, int remainingTicks) {
            this.x0 = x0;
            this.z0 = z0;
            this.cell = cell;
            this.nx = nx;
            this.nz = nz;
            this.flow = flow;
            this.remainingTicks = remainingTicks;
        }

        boolean sample(double x, double z, double[] out) {
            double cf = this.cell;
            double u = (x - (double) this.x0) / cf;
            double v = (z - (double) this.z0) / cf;
            if (!(u > 0.0 && u < this.nx && v > 0.0 && v < this.nz)) {
                out[0] = 0.0;
                out[1] = 0.0;
                return false;
            }
            double fade = edgeFade(u, this.nx) * edgeFade(v, this.nz);
            if (fade <= 0.0) {
                out[0] = 0.0;
                out[1] = 0.0;
                return false;
            }
            double gx = u - 0.5;
            int ix0;
            int ix1;
            double tx;
            if (this.nx == 1 || gx <= 0.0) {
                ix0 = 0;
                ix1 = 0;
                tx = 0.0;
            } else if (gx >= this.nx - 1) {
                ix0 = this.nx - 1;
                ix1 = ix0;
                tx = 0.0;
            } else {
                ix0 = (int) Math.floor(gx);
                ix1 = ix0 + 1;
                tx = gx - ix0;
            }
            double gz = v - 0.5;
            int iz0;
            int iz1;
            double tz;
            if (this.nz == 1 || gz <= 0.0) {
                iz0 = 0;
                iz1 = 0;
                tz = 0.0;
            } else if (gz >= this.nz - 1) {
                iz0 = this.nz - 1;
                iz1 = iz0;
                tz = 0.0;
            } else {
                iz0 = (int) Math.floor(gz);
                iz1 = iz0 + 1;
                tz = gz - iz0;
            }
            int i00 = (iz0 * this.nx + ix0) * 2;
            int i10 = (iz0 * this.nx + ix1) * 2;
            int i01 = (iz1 * this.nx + ix0) * 2;
            int i11 = (iz1 * this.nx + ix1) * 2;
            float[] f = this.flow;
            double fx0 = f[i00] + ((double) f[i10] - f[i00]) * tx;
            double fx1 = f[i01] + ((double) f[i11] - f[i01]) * tx;
            double fz0 = f[i00 + 1] + ((double) f[i10 + 1] - f[i00 + 1]) * tx;
            double fz1 = f[i01 + 1] + ((double) f[i11 + 1] - f[i01 + 1]) * tx;
            out[0] = (fx0 + (fx1 - fx0) * tz) * fade;
            out[1] = (fz0 + (fz1 - fz0) * tz) * fade;
            return out[0] != 0.0 || out[1] != 0.0;
        }
    }

    private static double edgeFade(double coord, int n) {
        double dist = Math.min(coord, n - coord);
        double margin = n == 1 ? 0.5 : 1.0;
        if (dist >= margin) {
            return 1.0;
        }
        if (dist <= 0.0) {
            return 0.0;
        }
        double t = dist / margin;
        return t * t * (3.0 - 2.0 * t);
    }

    private static final class TrackedParticle {
        final WeakReference<Particle> ref;
        final float scale;
        int age;

        TrackedParticle(Particle p, float scale) {
            this.ref = new WeakReference<>(p);
            this.scale = scale;
        }
    }

    private static final Object LOCK = new Object();
    private static final HashMap<Integer, Integer> WEATHER_BY_SLOT = new HashMap<>();
    private static volatile int weatherSuppressMask;

    private static final ArrayList<TintRule> TINT_RULES = new ArrayList<>();
    private static volatile TintRule[] tintSnapshot = new TintRule[0];
    private static volatile boolean hasAnyTintRule;

    private static final HashMap<Integer, WindVec> WIND_BY_SLOT = new HashMap<>();
    private static final HashMap<Integer, WindField> WIND_FIELD_BY_SLOT = new HashMap<>();
    private static final HashMap<Integer, ArrayList<TrackedParticle>> TRACKED_BY_SLOT = new HashMap<>();
    private static final double[] FLOW_SCRATCH = new double[2];
    private static volatile boolean hasAnyTracked;
    private static volatile boolean hasAnyWindField;

    // Client-thread-only bracket around ClientLevel.addParticle when PARTICLE_FLAG_WIND_COUPLED is set.
    private static int pendingWindSlot = -1;
    private static float pendingWindScale = 1.0f;
    private static BlockPos.MutableBlockPos tintPosScratch;

    private Mc264WeatherControl() {}

    static boolean hasVelocityHandles() {
        return VH_XD != null && VH_YD != null && VH_ZD != null;
    }

    static int weatherSuppressMask() {
        return weatherSuppressMask;
    }

    static boolean hasAnyTintRule() {
        return hasAnyTintRule;
    }

    static int tintRuleCount() {
        return tintSnapshot.length;
    }

    static int trackedCount(int slot) {
        synchronized (LOCK) {
            ArrayList<TrackedParticle> list = TRACKED_BY_SLOT.get(Integer.valueOf(slot));
            return list != null ? list.size() : 0;
        }
    }

    static boolean hasAnyWindField() {
        return hasAnyWindField;
    }

    static int windFieldRemainingTicks(int slot) {
        synchronized (LOCK) {
            WindField wf = WIND_FIELD_BY_SLOT.get(Integer.valueOf(slot));
            return wf != null ? wf.remainingTicks : 0;
        }
    }

    static boolean sampleWindField(int slot, double x, double z, double[] out) {
        synchronized (LOCK) {
            WindField wf = WIND_FIELD_BY_SLOT.get(Integer.valueOf(slot));
            if (wf == null || wf.remainingTicks <= 0) {
                out[0] = 0.0;
                out[1] = 0.0;
                return false;
            }
            return wf.sample(x, z, out);
        }
    }

    /** Begins tracking the next particle created by {@code ParticleEngine.createParticle} on the client thread. */
    static void beginWindSpawn(int slot, float scale) {
        pendingWindSlot = (slot >= 0 && slot < MAX_MOD_SLOTS) ? slot : -1;
        pendingWindScale = scale;
    }

    /** Ends the {@link #beginWindSpawn(int, float)} bracket on the client thread. */
    static void endWindSpawn() {
        pendingWindSlot = -1;
        pendingWindScale = 1.0f;
    }

    /** Drops transient tracked particles and world-space wind fields on dimension swap while preserving active per-slot rules. */
    static void onWorldSwap() {
        pendingWindSlot = -1;
        pendingWindScale = 1.0f;
        synchronized (LOCK) {
            TRACKED_BY_SLOT.clear();
            hasAnyTracked = false;
            WIND_FIELD_BY_SLOT.clear();
            hasAnyWindField = false;
        }
    }

    /** Thread-safely clears all weather, tint, wind, and tracked-particle state for one mod slot. */
    static void clearSlot(int slot) {
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (WEATHER_BY_SLOT.remove(key) != null) {
                recomputeWeatherMaskLocked();
            }
            if (removeTintRulesLocked(slot, 0L)) {
                rebuildTintSnapshotLocked();
            }
            WIND_BY_SLOT.remove(key);
            if (WIND_FIELD_BY_SLOT.remove(key) != null) {
                hasAnyWindField = !WIND_FIELD_BY_SLOT.isEmpty();
            }
            if (TRACKED_BY_SLOT.remove(key) != null) {
                hasAnyTracked = !TRACKED_BY_SLOT.isEmpty();
            }
        }
    }

    /** Clears all per-mod weather, tint, wind, and tracked-particle state (disconnect/shutdown). */
    static void reset() {
        pendingWindSlot = -1;
        pendingWindScale = 1.0f;
        synchronized (LOCK) {
            WEATHER_BY_SLOT.clear();
            weatherSuppressMask = 0;
            TINT_RULES.clear();
            tintSnapshot = new TintRule[0];
            hasAnyTintRule = false;
            WIND_BY_SLOT.clear();
            WIND_FIELD_BY_SLOT.clear();
            hasAnyWindField = false;
            TRACKED_BY_SLOT.clear();
            hasAnyTracked = false;
        }
    }

    /** Applies per-slot wind acceleration and 2D wind fields to tracked particles and prunes expired state. */
    static void onClientTick() {
        if (!hasAnyTracked && !hasAnyWindField) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.isPaused()) {
            return;
        }
        stepWindTick();
    }

    static void stepWindTick() {
        boolean canAccel = VH_XD != null && VH_YD != null && VH_ZD != null;
        synchronized (LOCK) {
            boolean anyField = !WIND_FIELD_BY_SLOT.isEmpty();
            if (!TRACKED_BY_SLOT.isEmpty()) {
                Iterator<Map.Entry<Integer, ArrayList<TrackedParticle>>> it = TRACKED_BY_SLOT.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<Integer, ArrayList<TrackedParticle>> entry = it.next();
                    Integer key = entry.getKey();
                    ArrayList<TrackedParticle> list = entry.getValue();
                    WindVec wind = canAccel ? WIND_BY_SLOT.get(key) : null;
                    WindField field = anyField ? WIND_FIELD_BY_SLOT.get(key) : null;
                    if (field != null && field.remainingTicks <= 0) {
                        field = null;
                    }
                    int write = 0;
                    for (int i = 0, n = list.size(); i < n; i++) {
                        TrackedParticle tp = list.get(i);
                        Particle p = tp.ref.get();
                        if (p == null || !p.isAlive() || tp.age >= ClientVfxCodec.PARTICLE_WIND_MAX_AGE_TICKS) {
                            continue;
                        }
                        tp.age++;
                        if (wind != null) {
                            double s = tp.scale;
                            double vx = (double) VH_XD.get(p) + wind.ax * s;
                            double vy = (double) VH_YD.get(p) + wind.ay * s;
                            double vz = (double) VH_ZD.get(p) + wind.az * s;
                            if (Double.isFinite(vx) && Double.isFinite(vy) && Double.isFinite(vz)) {
                                VH_XD.set(p, vx);
                                VH_YD.set(p, vy);
                                VH_ZD.set(p, vz);
                            }
                        }
                        if (field != null) {
                            AABB bb = p.getBoundingBox();
                            if (bb != null) {
                                double px = (bb.minX + bb.maxX) * 0.5;
                                double pz = (bb.minZ + bb.maxZ) * 0.5;
                                if (field.sample(px, pz, FLOW_SCRATCH)) {
                                    double s = tp.scale;
                                    double dx = FLOW_SCRATCH[0] * s;
                                    double dz = FLOW_SCRATCH[1] * s;
                                    if ((dx != 0.0 || dz != 0.0) && Double.isFinite(dx) && Double.isFinite(dz)) {
                                        if (canAccel) {
                                            double savedXd = (double) VH_XD.get(p);
                                            double savedYd = (double) VH_YD.get(p);
                                            double savedZd = (double) VH_ZD.get(p);
                                            p.move(dx, 0.0, dz);
                                            if ((double) VH_XD.get(p) != savedXd) {
                                                VH_XD.set(p, savedXd);
                                            }
                                            if ((double) VH_YD.get(p) != savedYd) {
                                                VH_YD.set(p, savedYd);
                                            }
                                            if ((double) VH_ZD.get(p) != savedZd) {
                                                VH_ZD.set(p, savedZd);
                                            }
                                        } else {
                                            p.move(dx, 0.0, dz);
                                        }
                                    }
                                }
                            }
                        }
                        list.set(write++, tp);
                    }
                    if (write == 0) {
                        it.remove();
                    } else if (write < list.size()) {
                        list.subList(write, list.size()).clear();
                    }
                }
            }
            hasAnyTracked = !TRACKED_BY_SLOT.isEmpty();
            if (anyField) {
                Iterator<Map.Entry<Integer, WindField>> fit = WIND_FIELD_BY_SLOT.entrySet().iterator();
                while (fit.hasNext()) {
                    WindField wf = fit.next().getValue();
                    if (--wf.remainingTicks <= 0) {
                        fit.remove();
                    }
                }
                hasAnyWindField = !WIND_FIELD_BY_SLOT.isEmpty();
            } else {
                hasAnyWindField = false;
            }
        }
    }

    // ---- Sync-op handlers (407..409) ----

    static int syncSetWeatherSuppress(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.SET_WEATHER_SUPPRESS_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int mask = PlayerOpsCodec.le32(in, 4);
        out[0] = setWeatherSuppress(slot, mask) ? (byte) 1 : (byte) 0;
        return 1;
    }

    static int syncSetParticleTintRule(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.SET_PARTICLE_TINT_RULE_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        if (in[5] != 0 || in[6] != 0 || in[7] != 0) {
            out[0] = 0;
            return 1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int mode = in[4] & 0xFF;
        long particleHash = PlayerOpsCodec.le64(in, 8);
        int rgb = PlayerOpsCodec.le32(in, 16) & 0x00FF_FFFF;
        float mix = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 20));
        out[0] = setParticleTintRule(slot, particleHash, mode, rgb, mix) ? (byte) 1 : (byte) 0;
        return 1;
    }

    static int syncSetClientParticleWind(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.SET_CLIENT_PARTICLE_WIND_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int flags = PlayerOpsCodec.le32(in, 4);
        float ax = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 8));
        float ay = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 12));
        float az = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 16));
        out[0] = setClientParticleWind(mc, slot, ax, ay, az, flags) ? (byte) 1 : (byte) 0;
        return 1;
    }

    static int syncSetClientParticleWindField(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null
            || inLen < ClientVfxCodec.SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_HDR_BYTES
            || inLen > ClientVfxCodec.SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_MAX_BYTES
            || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int x0 = PlayerOpsCodec.le32(in, 4);
        int z0 = PlayerOpsCodec.le32(in, 8);
        int cell = PlayerOpsCodec.le32(in, 12);
        int nx = PlayerOpsCodec.le32(in, 16);
        int nz = PlayerOpsCodec.le32(in, 20);
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            out[0] = 0;
            return 1;
        }
        if (nx == 0 && nz == 0) {
            if (inLen != ClientVfxCodec.SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_HDR_BYTES) {
                out[0] = 0;
                return 1;
            }
            out[0] = setClientParticleWindFieldOwned(slot, 0, 0, 0, 0, 0, null) ? (byte) 1 : (byte) 0;
            return 1;
        }
        if (!ClientVfxCodec.isValidParticleWindFieldDims(cell, nx, nz)) {
            out[0] = 0;
            return 1;
        }
        int nFloats = nx * nz * 2;
        if (ClientVfxCodec.SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_HDR_BYTES + nFloats * 4 != inLen) {
            out[0] = 0;
            return 1;
        }
        float[] flow = new float[nFloats];
        for (int i = 0; i < nFloats; i++) {
            float v = Float.intBitsToFloat(
                PlayerOpsCodec.le32(in, ClientVfxCodec.SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_HDR_BYTES + i * 4));
            if (!ClientVfxCodec.isValidParticleWindFieldComponent(v)) {
                out[0] = 0;
                return 1;
            }
            flow[i] = v;
        }
        out[0] = setClientParticleWindFieldOwned(slot, x0, z0, cell, nx, nz, flow) ? (byte) 1 : (byte) 0;
        return 1;
    }

    static boolean setClientParticleWindField(int slot, int x0, int z0, int cell, int nx, int nz, float[] flow) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS
            || !ClientVfxCodec.isValidParticleWindField(cell, nx, nz, flow)) {
            return false;
        }
        float[] copy = (flow == null || flow.length == 0) ? null : Arrays.copyOf(flow, flow.length);
        return setClientParticleWindFieldOwned(slot, x0, z0, cell, nx, nz, copy);
    }

    private static boolean setClientParticleWindFieldOwned(
        int slot, int x0, int z0, int cell, int nx, int nz, float[] ownedFlow
    ) {
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (ownedFlow == null || ownedFlow.length == 0) {
                if (WIND_FIELD_BY_SLOT.remove(key) != null) {
                    hasAnyWindField = !WIND_FIELD_BY_SLOT.isEmpty();
                }
            } else {
                WIND_FIELD_BY_SLOT.put(key, new WindField(
                    x0, z0, cell, nx, nz, ownedFlow, ClientVfxCodec.PARTICLE_WIND_FIELD_TTL_TICKS));
                hasAnyWindField = true;
            }
        }
        return true;
    }

    static boolean setWeatherSuppress(int slot, int mask) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || (mask & ~ClientVfxCodec.WEATHER_SUPPRESS_VALID_MASK) != 0) {
            return false;
        }
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (mask == 0) {
                WEATHER_BY_SLOT.remove(key);
            } else {
                WEATHER_BY_SLOT.put(key, Integer.valueOf(mask));
            }
            recomputeWeatherMaskLocked();
        }
        return true;
    }

    static boolean setParticleTintRule(int slot, long particleHash, int mode, int rgb, float mix) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS
            || !ClientVfxCodec.isValidParticleTintRule(particleHash, mode, mix)) {
            return false;
        }
        synchronized (LOCK) {
            boolean changed = removeTintRulesLocked(slot, particleHash);
            if (mode == ClientVfxCodec.PARTICLE_TINT_CLEAR) {
                if (changed) {
                    rebuildTintSnapshotLocked();
                }
                return true;
            }
            int slotCount = 0;
            for (int i = 0, n = TINT_RULES.size(); i < n; i++) {
                if (TINT_RULES.get(i).slot == slot) {
                    slotCount++;
                }
            }
            if (slotCount >= ClientVfxCodec.PARTICLE_TINT_MAX_RULES_PER_SLOT) {
                if (changed) {
                    rebuildTintSnapshotLocked();
                }
                return false;
            }
            TINT_RULES.add(new TintRule(slot, particleHash, mode, rgb & 0x00FF_FFFF, mix));
            rebuildTintSnapshotLocked();
        }
        return true;
    }

    static boolean setClientParticleWind(Minecraft mc, int slot, float ax, float ay, float az, int flags) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || !ClientVfxCodec.isValidParticleWind(ax, ay, az, flags)) {
            return false;
        }
        boolean clearAll = (flags & ClientVfxCodec.PARTICLE_WIND_FLAG_CLEAR_ALL) != 0;
        boolean clearTracked = (flags & ClientVfxCodec.PARTICLE_WIND_FLAG_CLEAR_TRACKED) != 0;
        ArrayList<TrackedParticle> toRemove = null;
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            if (ax == 0.0f && ay == 0.0f && az == 0.0f) {
                WIND_BY_SLOT.remove(key);
            } else {
                WIND_BY_SLOT.put(key, new WindVec(ax, ay, az));
            }
            if (clearAll) {
                TRACKED_BY_SLOT.clear();
                hasAnyTracked = false;
            } else if (clearTracked) {
                toRemove = TRACKED_BY_SLOT.remove(key);
                hasAnyTracked = !TRACKED_BY_SLOT.isEmpty();
            }
        }
        boolean onClientThread = mc == null || mc.isSameThread();
        if (clearAll) {
            if (mc != null && onClientThread && mc.particleEngine != null) {
                mc.particleEngine.clearParticles();
            }
        } else if (toRemove != null && onClientThread) {
            for (int i = 0, n = toRemove.size(); i < n; i++) {
                Particle p = toRemove.get(i).ref.get();
                if (p != null) {
                    p.remove();
                }
            }
        }
        return true;
    }

    static void trackWindParticle(int slot, Particle p, float scale) {
        if (p == null || slot < 0 || slot >= MAX_MOD_SLOTS) {
            return;
        }
        float safeScale = Float.isFinite(scale)
            ? Math.clamp(scale, -ClientVfxCodec.PARTICLE_WIND_MAX_SCALE, ClientVfxCodec.PARTICLE_WIND_MAX_SCALE)
            : 1.0f;
        Integer key = Integer.valueOf(slot);
        synchronized (LOCK) {
            ArrayList<TrackedParticle> list = TRACKED_BY_SLOT.computeIfAbsent(key, k -> new ArrayList<>());
            if (list.size() >= ClientVfxCodec.PARTICLE_WIND_MAX_TRACKED_PER_SLOT) {
                int write = 0;
                for (int i = 0, n = list.size(); i < n; i++) {
                    TrackedParticle tp = list.get(i);
                    Particle cur = tp.ref.get();
                    if (cur != null && cur.isAlive() && tp.age < ClientVfxCodec.PARTICLE_WIND_MAX_AGE_TICKS) {
                        list.set(write++, tp);
                    }
                }
                if (write < list.size()) {
                    list.subList(write, list.size()).clear();
                }
                if (list.size() >= ClientVfxCodec.PARTICLE_WIND_MAX_TRACKED_PER_SLOT) {
                    list.remove(0);
                }
            }
            list.add(new TrackedParticle(p, safeScale));
            hasAnyTracked = true;
        }
    }

    static TintRule findTintRule(long particleHash) {
        TintRule[] snap = tintSnapshot;
        for (int i = snap.length - 1; i >= 0; i--) {
            if (snap[i].particleHash == particleHash) {
                return snap[i];
            }
        }
        return null;
    }

    static void applyTintRule(SingleQuadParticle sqp, TintRule rule, double x, double y, double z) {
        int rgb = rule.rgb;
        if (rule.mode == ClientVfxCodec.PARTICLE_TINT_BIOME_WATER_LERP) {
            Minecraft mc = Minecraft.getInstance();
            ClientLevel lvl = mc != null ? mc.level : null;
            if (lvl != null) {
                BlockPos pos;
                if (mc.isSameThread()) {
                    BlockPos.MutableBlockPos scratch = tintPosScratch;
                    if (scratch == null) {
                        scratch = new BlockPos.MutableBlockPos();
                        tintPosScratch = scratch;
                    }
                    scratch.set(Mth.floor(x), Mth.floor(y), Mth.floor(z));
                    pos = scratch;
                } else {
                    pos = BlockPos.containing(x, y, z);
                }
                int waterRgb = BiomeColors.getAverageWaterColor(lvl, pos) & 0x00FF_FFFF;
                rgb = lerpRgb(rule.mix, rule.rgb, waterRgb);
            }
        }
        sqp.setColor(
            ((rgb >>> 16) & 0xFF) / 255.0f,
            ((rgb >>> 8) & 0xFF) / 255.0f,
            (rgb & 0xFF) / 255.0f
        );
    }

    /** Linearly interpolates {@code 0x00RRGGBB} colors as {@code lerp(mix, baseRgb, targetRgb)}. */
    static int lerpRgb(float mix, int baseRgb, int targetRgb) {
        float t = Math.clamp(mix, 0.0f, 1.0f);
        int r0 = (baseRgb >>> 16) & 0xFF;
        int g0 = (baseRgb >>> 8) & 0xFF;
        int b0 = baseRgb & 0xFF;
        int r1 = (targetRgb >>> 16) & 0xFF;
        int g1 = (targetRgb >>> 8) & 0xFF;
        int b1 = targetRgb & 0xFF;
        int r = Math.clamp(Math.round(r0 + (r1 - r0) * t), 0, 255);
        int g = Math.clamp(Math.round(g0 + (g1 - g0) * t), 0, 255);
        int b = Math.clamp(Math.round(b0 + (b1 - b0) * t), 0, 255);
        return (r << 16) | (g << 8) | b;
    }

    private static void recomputeWeatherMaskLocked() {
        int acc = 0;
        for (Integer v : WEATHER_BY_SLOT.values()) {
            acc |= v.intValue();
        }
        weatherSuppressMask = acc;
    }

    private static boolean removeTintRulesLocked(int slot, long particleHash) {
        boolean removed = false;
        for (int i = TINT_RULES.size() - 1; i >= 0; i--) {
            TintRule r = TINT_RULES.get(i);
            if (r.slot == slot && (particleHash == 0L || r.particleHash == particleHash)) {
                TINT_RULES.remove(i);
                removed = true;
            }
        }
        return removed;
    }

    private static void rebuildTintSnapshotLocked() {
        if (TINT_RULES.isEmpty()) {
            tintSnapshot = new TintRule[0];
            hasAnyTintRule = false;
        } else {
            tintSnapshot = TINT_RULES.toArray(new TintRule[0]);
            hasAnyTintRule = true;
        }
    }

    // ---- Bytecode hooks (CLIENT_HOOKS only) ----

    /**
     * Head veto on {@code WeatherEffectRenderer.extractRenderState}: resets and skips extraction
     * completely when both rain and snow column rendering are suppressed.
     */
    public static boolean onWeatherExtractHead(WeatherRenderState state) {
        if ((weatherSuppressMask & SUPPRESS_BOTH_RENDER) == SUPPRESS_BOTH_RENDER) {
            if (state != null) {
                state.reset();
            }
            return true;
        }
        return false;
    }

    /**
     * Tail hook on {@code WeatherEffectRenderer.extractRenderState}: clears whichever of
     * {@code rainColumns} / {@code snowColumns} is suppressed.
     */
    public static void onWeatherExtractTail(WeatherRenderState state) {
        int m = weatherSuppressMask;
        if ((m & SUPPRESS_BOTH_RENDER) == 0 || state == null) {
            return;
        }
        if ((m & ClientVfxCodec.WEATHER_SUPPRESS_RAIN_RENDER) != 0) {
            state.rainColumns.clear();
        }
        if ((m & ClientVfxCodec.WEATHER_SUPPRESS_SNOW_RENDER) != 0) {
            state.snowColumns.clear();
        }
    }

    /**
     * Head veto on {@code ClientLevel.tickWeatherEffects}: skips the entire tick when both splash
     * particles and rain sounds are suppressed.
     */
    public static boolean onTickWeatherEffectsHead() {
        return (weatherSuppressMask & SUPPRESS_BOTH_TICK) == SUPPRESS_BOTH_TICK;
    }

    /** Redirect for {@code ClientLevel.addParticle} inside {@code ClientLevel.tickWeatherEffects}. */
    public static void onWeatherAddParticle(
        ClientLevel level, ParticleOptions opts,
        double x, double y, double z, double xd, double yd, double zd
    ) {
        if ((weatherSuppressMask & ClientVfxCodec.WEATHER_SUPPRESS_SPLASH_PARTICLES) != 0 || level == null) {
            return;
        }
        level.addParticle(opts, x, y, z, xd, yd, zd);
    }

    /** Redirect for {@code ClientLevel.playLocalSound} inside {@code ClientLevel.tickWeatherEffects}. */
    public static void onWeatherPlayLocalSound(
        ClientLevel level, BlockPos pos, SoundEvent sound, SoundSource source,
        float volume, float pitch, boolean distanceDelay
    ) {
        if ((weatherSuppressMask & ClientVfxCodec.WEATHER_SUPPRESS_RAIN_SOUND) != 0 || level == null) {
            return;
        }
        level.playLocalSound(pos, sound, source, volume, pitch, distanceDelay);
    }

    /**
     * Tail return filter on {@code ParticleEngine.createParticle}: records wind-coupled particles
     * spawned via {@code Gpu.spawn_client_particle} and applies matching per-mod tint rules to
     * {@link SingleQuadParticle} instances.
     */
    public static Particle onParticleCreated(
        Particle created, ParticleOptions opts, double x, double y, double z
    ) {
        if (created == null) {
            return null;
        }
        int ws = pendingWindSlot;
        if (ws >= 0) {
            pendingWindSlot = -1;
            trackWindParticle(ws, created, pendingWindScale);
        }
        if (hasAnyTintRule && opts != null && created instanceof SingleQuadParticle sqp) {
            long h = Mc264ClientParticles.hashOfParticleType(opts.getType());
            if (h != 0L) {
                TintRule rule = findTintRule(h);
                if (rule != null) {
                    applyTintRule(sqp, rule, x, y, z);
                }
            }
        }
        return created;
    }
}
