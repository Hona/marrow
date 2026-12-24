package com.marrow.mc264;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector4d;

/**
 * Conservative-soundness fuzz and Hi-Z invariant test suite for {@link TerrainSwOccluder}.
 *
 * <p>Verifies zero false culls against exact double-precision ray-AABB intersections across
 * random reverse-Z perspective cameras, near-clipped boxes, 1/2/3 entry planes, grazing planes,
 * packed {@code 4x4} terrace grids (including elevated cameras exercising
 * {@code scanLevelRangeDown}), and {@code 8x8} Hi-Z tile boundary/pinhole cases.
 */
public final class TerrainSwOccluderTest {
    private static int checks;

    private TerrainSwOccluderTest() {}

    private record Box(double x0, double y0, double z0, double x1, double y1, double z1) {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    /** Builds a reverse-Z {@code [0, 1]} perspective projection (near -> 1, far -> 0). */
    private static Matrix4f reverseZPerspective(float fovYRad, float aspect, float zNear, float zFar) {
        float f = (float) (1.0 / Math.tan(fovYRad * 0.5));
        float a = zNear / (zFar - zNear);
        float b = (zFar * zNear) / (zFar - zNear);
        // Column-major: z_clip = a * z_view + b, w_clip = -z_view (right-handed, looking down -Z).
        return new Matrix4f(
            f / aspect, 0.0f, 0.0f, 0.0f,
            0.0f, f, 0.0f, 0.0f,
            0.0f, 0.0f, a, -1.0f,
            0.0f, 0.0f, b, 0.0f
        );
    }

    private static Matrix4f makeMvp(
        float fovDeg, float aspect, float zNear, float zFar,
        float yaw, float pitch, float roll,
        float bobX, float bobY, float bobZ
    ) {
        Matrix4f proj = reverseZPerspective((float) Math.toRadians(fovDeg), aspect, zNear, zFar);
        Matrix4f view = new Matrix4f()
            .rotateZ(roll)
            .rotateX(pitch)
            .rotateY(yaw)
            .translate(-bobX, -bobY, -bobZ);
        return proj.mul(view);
    }

    /** Returns entry {@code t} in {@code [0, maxT]} for ray {@code o + t * d}, or {@code +Inf}. */
    private static double rayBoxEntry(
        double ox, double oy, double oz,
        double dx, double dy, double dz,
        Box b
    ) {
        double tMin = 0.0;
        double tMax = Double.POSITIVE_INFINITY;
        if (Math.abs(dx) < 1.0e-15) {
            if (ox < b.x0 || ox > b.x1) return Double.POSITIVE_INFINITY;
        } else {
            double inv = 1.0 / dx;
            double t0 = (b.x0 - ox) * inv;
            double t1 = (b.x1 - ox) * inv;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; }
            tMin = Math.max(tMin, t0);
            tMax = Math.min(tMax, t1);
            if (tMin > tMax) return Double.POSITIVE_INFINITY;
        }
        if (Math.abs(dy) < 1.0e-15) {
            if (oy < b.y0 || oy > b.y1) return Double.POSITIVE_INFINITY;
        } else {
            double inv = 1.0 / dy;
            double t0 = (b.y0 - oy) * inv;
            double t1 = (b.y1 - oy) * inv;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; }
            tMin = Math.max(tMin, t0);
            tMax = Math.min(tMax, t1);
            if (tMin > tMax) return Double.POSITIVE_INFINITY;
        }
        if (Math.abs(dz) < 1.0e-15) {
            if (oz < b.z0 || oz > b.z1) return Double.POSITIVE_INFINITY;
        } else {
            double inv = 1.0 / dz;
            double t0 = (b.z0 - oz) * inv;
            double t1 = (b.z1 - oz) * inv;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; }
            tMin = Math.max(tMin, t0);
            tMax = Math.min(tMax, t1);
            if (tMin > tMax) return Double.POSITIVE_INFINITY;
        }
        return tMin;
    }

    private static int verifyOccludedCandidate(
        Matrix4d mvpD, double ex, double ey, double ez,
        List<Box> occluders, Box cand, SplittableRandom rng, int samples, String tag
    ) {
        Vector4d v = new Vector4d();
        int tested = 0;
        for (int s = 0; s < samples; s++) {
            double px;
            double py;
            double pz;
            if (s < 8) {
                px = (s & 1) == 0 ? cand.x0 : cand.x1;
                py = (s & 2) == 0 ? cand.y0 : cand.y1;
                pz = (s & 4) == 0 ? cand.z0 : cand.z1;
            } else {
                px = cand.x0 + rng.nextDouble() * (cand.x1 - cand.x0);
                py = cand.y0 + rng.nextDouble() * (cand.y1 - cand.y0);
                pz = cand.z0 + rng.nextDouble() * (cand.z1 - cand.z0);
            }
            v.set(px, py, pz, 1.0);
            mvpD.transform(v);
            if (!(v.w > 1.0e-6)) {
                continue;
            }
            double nx = v.x / v.w;
            double ny = v.y / v.w;
            double nz = v.z / v.w;
            if (nx < -1.0 || nx > 1.0 || ny < -1.0 || ny > 1.0 || nz < 0.0 || nz > 1.0) {
                continue;
            }
            double dx = px - ex;
            double dy = py - ey;
            double dz = pz - ez;
            double bestT = Double.POSITIVE_INFINITY;
            for (int i = 0, n = occluders.size(); i < n; i++) {
                double t = rayBoxEntry(ex, ey, ez, dx, dy, dz, occluders.get(i));
                if (t < bestT) {
                    bestT = t;
                }
            }
            tested++;
            // Point p is at t = 1.0; an occluder must block strictly in front of (or at) p.
            if (!(bestT < 1.0 - 1.0e-6)) {
                throw new AssertionError("FALSE CULL (" + tag + "): bestT=" + bestT
                    + " ndc=(" + nx + "," + ny + "," + nz + ") cand=" + cand);
            }
            // Also verify the blocking hit is not clipped behind the near plane (nz <= 1.0).
            v.set(ex + dx * bestT, ey + dy * bestT, ez + dz * bestT, 1.0);
            mvpD.transform(v);
            double hitNz = v.w > 0.0 ? v.z / v.w : 2.0;
            if (!(hitNz <= 1.0 + 1.0e-6)) {
                throw new AssertionError("FALSE CULL near-clipped (" + tag + "): hitNz=" + hitNz
                    + " bestT=" + bestT + " cand=" + cand);
            }
        }
        return tested;
    }

    private static void testInvalidMatricesAndEdgeCases() {
        TerrainSwOccluder occ = new TerrainSwOccluder();
        check(!occ.begin(null, 0, 0, 0), "null mvp rejected");
        check(!occ.begin(new Matrix4f().zero(), 0, 0, 0), "singular mvp rejected");
        check(!occ.begin(new Matrix4f().ortho(-10, 10, -10, 10, 0.1f, 100f, true), 0, 0, 0),
            "ortho mvp rejected");
        // Standard forward-Z [0, 1] must be rejected.
        Matrix4f fwd = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 512f, true);
        check(!occ.begin(fwd, 0, 0, 0), "forward-Z mvp rejected");

        // Valid reverse-Z: big wall at z in [-12, -10] occludes a box at z in [-40, -30].
        Matrix4f mvp = makeMvp(70f, 16f / 9f, 0.05f, 512f, 0f, 0f, 0f, 0f, 0f, 0f);
        check(occ.begin(mvp, 0, 64, 0), "reverse-Z mvp accepted");
        check(!occ.hasOccluders(), "initially empty");
        check(occ.verifyHiZInvariant(), "empty Hi-Z valid");
        occ.rasterizeBox(-30f, -20f, -12f, 30f, 20f, -10f);
        check(occ.hasOccluders(), "wall wrote zbuf");
        check(occ.verifyHiZInvariant(), "dirty Hi-Z invariant holds after wall");
        check(occ.isOccluded(-4f, -4f, -40f, 4f, 4f, -30f), "box behind wall occluded");
        check(occ.verifyHiZInvariant(), "Hi-Z invariant holds after query");
        // Too close (<= 16 blocks from eye) must never cull.
        check(!occ.isOccluded(-1f, -1f, -15f, 1f, 1f, -13f), "near box not culled");
        // In front of wall must never cull.
        check(!occ.isOccluded(-1f, -1f, -9f, 1f, 1f, -8f), "front box not culled");
        // NaN/Inf coordinates must never cull.
        check(!occ.isOccluded(Float.NaN, -1f, -40f, 1f, 1f, -30f), "NaN x0 not culled");
        check(!occ.isOccluded(-1f, -1f, -40f, Float.POSITIVE_INFINITY, 1f, -30f), "Inf x1 not culled");

        // Pinhole gap between two walls inside an 8x8 tile must NOT cull a box spanning the gap.
        check(occ.begin(mvp, 0, 64, 0), "begin pinhole test");
        occ.rasterizeBox(-30f, -20f, -12f, -0.05f, 20f, -10f);
        occ.rasterizeBox(0.05f, -20f, -12f, 30f, 20f, -10f);
        check(occ.verifyHiZInvariant(), "pinhole Hi-Z invariant");
        check(!occ.isOccluded(-8f, -8f, -40f, 8f, 8f, -30f), "box spanning narrow gap not culled");
        check(occ.isOccluded(4f, -4f, -40f, 10f, 4f, -30f), "box fully right of gap occluded");
        check(occ.verifyHiZInvariant(), "pinhole Hi-Z invariant after queries");

        // Eye inside occluder box must be safely ignored.
        check(occ.begin(mvp, 0, 64, 0), "begin eye-inside test");
        occ.rasterizeBox(-5f, -5f, -5f, 5f, 5f, 5f);
        check(!occ.hasOccluders(), "eye-inside box ignored");
    }

    private static void testRandomBoxFuzz() {
        SplittableRandom rng = new SplittableRandom(0x5EED31A7L);
        TerrainSwOccluder occ = new TerrainSwOccluder();
        int totalBoxes = 0;
        int totalCands = 0;
        int totalCulled = 0;
        int totalRays = 0;
        int cameras = 180;
        for (int c = 0; c < cameras; c++) {
            float fov = 50f + (float) rng.nextDouble() * 60f;
            float aspect = 1.2f + (float) rng.nextDouble() * 1.2f;
            float zNear = 0.05f + (float) rng.nextDouble() * 0.2f;
            float zFar = 256f + (float) rng.nextDouble() * 768f;
            float yaw = (float) (rng.nextDouble() * Math.PI * 2.0);
            float pitch = (float) ((rng.nextDouble() - 0.5) * Math.PI * 0.85);
            float roll = (c % 3 == 0) ? (float) ((rng.nextDouble() - 0.5) * 0.4) : 0.0f;
            float bobX = (c % 4 == 0) ? (float) ((rng.nextDouble() - 0.5) * 0.2) : 0.0f;
            float bobY = (c % 4 == 0) ? (float) ((rng.nextDouble() - 0.5) * 0.2) : 0.0f;
            float bobZ = (c % 4 == 0) ? (float) ((rng.nextDouble() - 0.5) * 0.2) : 0.0f;
            Matrix4f mvp = makeMvp(fov, aspect, zNear, zFar, yaw, pitch, roll, bobX, bobY, bobZ);
            Matrix4d mvpD = new Matrix4d(mvp);
            Matrix4d invD = new Matrix4d(mvpD).invert();
            double ex = invD.m20() / invD.m23();
            double ey = invD.m21() / invD.m23();
            double ez = invD.m22() / invD.m23();
            check(occ.begin(mvp, 0, 0, 0), "fuzz begin cam " + c);

            // Forward direction in camera-relative world space (from view inverse).
            Vector4d fwd = new Vector4d(0, 0, 0.01, 1);
            invD.transform(fwd);
            double fx = fwd.x / fwd.w - ex;
            double fy = fwd.y / fwd.w - ey;
            double fz = fwd.z / fwd.w - ez;
            double fl = Math.sqrt(fx * fx + fy * fy + fz * fz);
            fx /= fl; fy /= fl; fz /= fl;

            List<Box> boxes = new ArrayList<>(48);
            int nOcc = 35;
            for (int i = 0; i < nOcc; i++) {
                double dist = (i < 5) ? (0.3 + rng.nextDouble() * 4.0) : (4.0 + rng.nextDouble() * 45.0);
                double spread = dist * 0.8 + 4.0;
                double cx = ex + fx * dist + (rng.nextDouble() - 0.5) * spread;
                double cy = ey + fy * dist + (rng.nextDouble() - 0.5) * spread;
                double cz = ez + fz * dist + (rng.nextDouble() - 0.5) * spread;
                double hx = 1.5 + rng.nextDouble() * 14.0;
                double hy = 1.5 + rng.nextDouble() * 12.0;
                double hz = 1.5 + rng.nextDouble() * 14.0;
                float x0 = (float) (cx - hx), x1 = (float) (cx + hx);
                float y0 = (float) (cy - hy), y1 = (float) (cy + hy);
                float z0 = (float) (cz - hz), z1 = (float) (cz + hz);
                // Force occasional grazing planes near eye axis.
                if (i == 6) {
                    x0 = (float) (ex + 0.025);
                    x1 = x0 + 12.0f;
                }
                if (ex >= x0 && ex <= x1 && ey >= y0 && ey <= y1 && ez >= z0 && ez <= z1) {
                    continue;
                }
                occ.rasterizeBox(x0, y0, z0, x1, y1, z1);
                boxes.add(new Box(x0, y0, z0, x1, y1, z1));
                totalBoxes++;
                if ((i & 7) == 7) {
                    check(occ.verifyHiZInvariant(), "Hi-Z invariant mid-frame cam=" + c + " i=" + i);
                }
            }
            check(occ.verifyHiZInvariant(), "Hi-Z invariant end-frame cam=" + c);

            for (int j = 0; j < 60; j++) {
                double dist = 18.0 + rng.nextDouble() * 120.0;
                double spread = dist * 0.7;
                double cx = ex + fx * dist + (rng.nextDouble() - 0.5) * spread;
                double cy = ey + fy * dist + (rng.nextDouble() - 0.5) * spread;
                double cz = ez + fz * dist + (rng.nextDouble() - 0.5) * spread;
                double hx = 0.5 + rng.nextDouble() * 8.0;
                double hy = 0.5 + rng.nextDouble() * 8.0;
                double hz = 0.5 + rng.nextDouble() * 8.0;
                float x0 = (float) (cx - hx), x1 = (float) (cx + hx);
                float y0 = (float) (cy - hy), y1 = (float) (cy + hy);
                float z0 = (float) (cz - hz), z1 = (float) (cz + hz);
                totalCands++;
                if (occ.isOccluded(x0, y0, z0, x1, y1, z1)) {
                    totalCulled++;
                    totalRays += verifyOccludedCandidate(
                        mvpD, ex, ey, ez, boxes, new Box(x0, y0, z0, x1, y1, z1),
                        rng, 24, "box cam=" + c + " j=" + j);
                }
            }
            check(occ.verifyHiZInvariant(), "Hi-Z invariant post-query cam=" + c);
        }
        check(totalBoxes + totalCands >= 15_000, "enough boxes tested: " + (totalBoxes + totalCands));
        check(totalCulled >= 1_000, "enough candidates actually culled: " + totalCulled);
        check(totalRays >= 25_000, "enough rays verified: " + totalRays);
        System.out.println("[TerrainSwOccluderTest] boxFuzz: occ=" + totalBoxes
            + " cand=" + totalCands + " culled=" + totalCulled + " rays=" + totalRays + " fp=0");
    }

    private static void testTerraceGridFuzz() {
        SplittableRandom rng = new SplittableRandom(0xC0FFEE31L);
        TerrainSwOccluder occ = new TerrainSwOccluder();
        int totalCulled = 0;
        int totalRays = 0;
        int totalBuilt = 0;
        for (int t = 0; t < 24; t++) {
            double camX = -329.5 + (rng.nextDouble() - 0.5) * 40.0;
            // Alternate surface (y~74) and elevated fly (y~110) cameras to hit scanLevelRangeDown.
            double camY = (t & 1) == 0 ? 74.0 + rng.nextDouble() * 8.0 : 110.0 + rng.nextDouble() * 12.0;
            double camZ = 92.5 + (rng.nextDouble() - 0.5) * 40.0;
            float yaw = (float) (rng.nextDouble() * Math.PI * 2.0);
            float pitch = (t & 1) == 0
                ? (float) ((rng.nextDouble() - 0.5) * 0.4)
                : (float) (0.2 + rng.nextDouble() * 0.5);
            Matrix4f mvp = makeMvp(70f, 16f / 9f, 0.05f, 512f, yaw, pitch, 0f, 0f, 0f, 0f);
            Matrix4d mvpD = new Matrix4d(mvp);
            check(occ.begin(mvp, camX, camY, camZ), "grid begin " + t);

            List<Box> cols = new ArrayList<>(2048);
            int baseSx = ((int) Math.floor(camX)) >> 4;
            int baseSz = ((int) Math.floor(camZ)) >> 4;
            for (int dsz = -4; dsz <= 4; dsz++) {
                for (int dsx = -4; dsx <= 4; dsx++) {
                    int ox = (baseSx + dsx) << 4;
                    int oz = (baseSz + dsz) << 4;
                    int oy = 64;
                    int mask = 0;
                    long lo = 0L;
                    long hi = 0L;
                    int extendDown = rng.nextInt(3) * 16;
                    for (int col = 0; col < 16; col++) {
                        if (rng.nextDouble() < 0.08) {
                            continue; // leave occasional holes/caves
                        }
                        int ly0 = rng.nextDouble() < 0.8 ? 0 : rng.nextInt(6);
                        int ly1 = Math.min(15, ly0 + 4 + rng.nextInt(12));
                        int packed = ly0 | (ly1 << 4);
                        mask |= (1 << col);
                        if (col < 8) {
                            lo |= ((long) packed) << (col << 3);
                        } else {
                            hi |= ((long) packed) << ((col - 8) << 3);
                        }
                        double wx0 = ox + (col & 3) * 4 - camX;
                        double wz0 = oz + (col >>> 2) * 4 - camZ;
                        double wy0 = oy + ly0 - (ly0 == 0 ? extendDown : 0) - camY;
                        double wy1 = oy + ly1 + 1 - camY;
                        cols.add(new Box(wx0, wy0, wz0, wx0 + 4.0, wy1, wz0 + 4.0));
                    }
                    occ.addSection(ox, oy, oz, (short) mask, lo, hi, extendDown);
                }
            }
            // Add a couple of full sections beneath the terrain.
            occ.addFullSection(baseSx << 4, 48, (baseSz + 1) << 4);
            double fx0 = (baseSx << 4) - camX;
            double fz0 = ((baseSz + 1) << 4) - camZ;
            cols.add(new Box(fx0, 48 - camY, fz0, fx0 + 16.0, 64 - camY, fz0 + 16.0));

            int built = occ.buildAndRasterize();
            totalBuilt += built;
            check(occ.verifyHiZInvariant(), "grid Hi-Z exact after buildAndRasterize t=" + t);

            // Test underground and behind-hill candidate sections.
            for (int dsz = -6; dsz <= 6; dsz++) {
                for (int dsx = -6; dsx <= 6; dsx++) {
                    for (int sy = 2; sy <= 4; sy++) {
                        float x0 = (float) (((baseSx + dsx) << 4) - camX);
                        float y0 = (float) ((sy << 4) - camY);
                        float z0 = (float) (((baseSz + dsz) << 4) - camZ);
                        if (occ.isOccluded(x0, y0, z0, x0 + 16f, y0 + 16f, z0 + 16f)) {
                            totalCulled++;
                            totalRays += verifyOccludedCandidate(
                                mvpD, 0.0, 0.0, 0.0, cols,
                                new Box(x0, y0, z0, x0 + 16.0, y0 + 16.0, z0 + 16.0),
                                rng, 12, "grid t=" + t + " s=(" + dsx + "," + sy + "," + dsz + ")");
                        }
                    }
                }
            }
        }
        check(totalBuilt > 0 && totalCulled >= 50, "grid culled=" + totalCulled + " built=" + totalBuilt);
        System.out.println("[TerrainSwOccluderTest] gridFuzz: built=" + totalBuilt
            + " culled=" + totalCulled + " rays=" + totalRays + " fp=0");
    }

    private static void runMicrobench() {
        SplittableRandom rng = new SplittableRandom(42L);
        int secs = 16 * 16;
        int[] ox = new int[secs];
        int[] oz = new int[secs];
        short[] masks = new short[secs];
        long[] los = new long[secs];
        long[] his = new long[secs];
        int idx = 0;
        for (int sz = -8; sz < 8; sz++) {
            for (int sx = -8; sx < 8; sx++) {
                ox[idx] = sx << 4;
                oz[idx] = sz << 4;
                int m = 0;
                long lo = 0L;
                long hi = 0L;
                for (int col = 0; col < 16; col++) {
                    if (rng.nextDouble() < 0.05) continue;
                    int h = 4 + (int) (5.0 * (1.0 + Math.sin((sx * 4 + (col & 3)) * 0.15)
                        * Math.cos((sz * 4 + (col >>> 2)) * 0.15)));
                    h = Math.max(1, Math.min(15, h));
                    m |= 1 << col;
                    long p = (long) (h << 4);
                    if (col < 8) lo |= p << (col << 3);
                    else hi |= p << ((col - 8) << 3);
                }
                masks[idx] = (short) m;
                los[idx] = lo;
                his[idx] = hi;
                idx++;
            }
        }
        TerrainSwOccluder occ = new TerrainSwOccluder();
        Matrix4f mvp = makeMvp(70f, 16f / 9f, 0.05f, 512f, 0.3f, 0.26f, 0f, 0f, 0f, 0f);
        for (double camY : new double[] { 78.0, 110.0 }) {
            int sink = 0;
            for (int it = 0; it < 3000; it++) {
                occ.begin(mvp, 0.5, camY, 0.5);
                for (int i = 0; i < secs; i++) {
                    occ.addSection(ox[i], 64, oz[i], masks[i], los[i], his[i], 32);
                }
                sink += occ.buildAndRasterize();
            }
            int iters = 2000;
            long t0 = System.nanoTime();
            int boxes = 0;
            int culled = 0;
            for (int it = 0; it < iters; it++) {
                occ.begin(mvp, 0.5, camY, 0.5);
                for (int i = 0; i < secs; i++) {
                    occ.addSection(ox[i], 64, oz[i], masks[i], los[i], his[i], 32);
                }
                boxes = occ.buildAndRasterize();
                culled = 0;
                for (int i = 0; i < secs; i++) {
                    if (occ.isOccluded(ox[i] - 0.5f, (float) (32 - camY), oz[i] - 0.5f,
                        ox[i] + 15.5f, (float) (48 - camY), oz[i] + 15.5f)) {
                        culled++;
                    }
                }
                sink += boxes + culled;
            }
            double us = (System.nanoTime() - t0) / 1000.0 / iters;
            System.out.printf("[TerrainSwOccluderTest] bench camY=%.0f: %.1f us/frame (boxes=%d culled=%d sink=%d)%n",
                camY, us, boxes, culled, sink);
        }
    }

    public static void main(String[] args) {
        testInvalidMatricesAndEdgeCases();
        testRandomBoxFuzz();
        testTerraceGridFuzz();
        for (String a : args) {
            if ("--bench".equals(a)) {
                runMicrobench();
            }
        }
        System.out.println("[TerrainSwOccluderTest] OK (" + checks + " checks)");
    }
}
