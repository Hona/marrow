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
            boolean blocked = false;
            double bestAnyT = Double.POSITIVE_INFINITY;
            for (int i = 0, n = occluders.size(); i < n; i++) {
                double t = rayBoxEntry(ex, ey, ez, dx, dy, dz, occluders.get(i));
                if (t < bestAnyT) {
                    bestAnyT = t;
                }
                // Ignore near-clipped occluder hits; another occluder behind the near plane may block.
                if (t < 1.0 - 1.0e-6) {
                    v.set(ex + dx * t, ey + dy * t, ez + dz * t, 1.0);
                    mvpD.transform(v);
                    if (v.w > 0.0 && v.z / v.w <= 1.0 + 1.0e-6) {
                        blocked = true;
                        break;
                    }
                }
            }
            tested++;
            if (!blocked) {
                throw new AssertionError("FALSE CULL (" + tag + "): bestAnyT=" + bestAnyT
                    + " ndc=(" + nx + "," + ny + "," + nz + ") cand=" + cand);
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

    private static void checkSpirvHeader(byte[] spv, String label) {
        check(spv != null && spv.length >= 20 && (spv.length & 3) == 0, label + " length aligned >= 20");
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(spv).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        check(bb.getInt(0) == 0x0723_0203, label + " SPIR-V magic");
        check(bb.getInt(4) == 0x0001_0000, label + " SPIR-V 1.0 version");
        check(bb.getInt(12) > 0, label + " SPIR-V bound > 0");
    }

    private static com.marrow.hostcore.LodBridgeCodec.RegionDesc lodDesc(
        long id, int dim, int pass, int fmt, int flags,
        double ox, double oy, double oz, float minD, float maxD
    ) {
        return new com.marrow.hostcore.LodBridgeCodec.RegionDesc(
            id, dim, pass, fmt, 2, flags,
            ox, oy, oz, 1.0f, 1.0f,
            0.0f, 0.0f, 0.0f, 16.0f, 16.0f, 16.0f,
            minD, maxD
        );
    }

    private static void testLodRendererMathAndShaders() {
        // 1. Reversed-Z finite & infinite-far 6-plane frustum culling (looking down -Z, z in [0, 1]).
        Matrix4f revZ = new Matrix4f().setPerspective((float) Math.toRadians(90.0), 1.0f, 1000.0f, 0.1f, true);
        float[] planes = new float[24];
        Mc264LodRenderer.extractFrustumPlanes(revZ, true, planes);
        check(Mc264LodRenderer.isAabbInFrustum(planes, -8f, -8f, -100f, 8f, 8f, -80f), "lod frustum: ahead visible");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -8f, -8f, 10f, 8f, 8f, 30f), "lod frustum: behind culled");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, 200f, -8f, -100f, 220f, 8f, -80f), "lod frustum: right culled");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -220f, -8f, -100f, -200f, 8f, -80f), "lod frustum: left culled");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -8f, 200f, -100f, 8f, 220f, -80f), "lod frustum: top culled");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -8f, -220f, -100f, 8f, -200f, -80f), "lod frustum: bottom culled");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -8f, -8f, -1200f, 8f, 8f, -1050f), "lod frustum: beyond far culled");
        check(Mc264LodRenderer.isAabbInFrustum(planes, -8f, -8f, -10f, 8f, 8f, 10f), "lod frustum: straddling near kept");

        // Infinite reversed-Z far plane: row2 = (0, 0, 0, near).
        Matrix4f infRevZ = new Matrix4f(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 0f, -1f,
            0f, 0f, 0.05f, 0f
        );
        Mc264LodRenderer.extractFrustumPlanes(infRevZ, true, planes);
        check(Mc264LodRenderer.isAabbInFrustum(planes, -16f, -16f, -32000f, 16f, 16f, -31900f), "lod inf revZ: 32km visible");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -16f, -16f, 1f, 16f, 16f, 10f), "lod inf revZ: behind culled");

        // 2. Distance band (double precision, no overflow at 30M blocks).
        check(Mc264LodRenderer.isAabbInDistanceBand(100, 0, 0, 116, 16, 16, 50f, 200f), "lod dist: inside");
        check(!Mc264LodRenderer.isAabbInDistanceBand(250, 0, 0, 266, 16, 16, 50f, 200f), "lod dist: beyond max");
        check(!Mc264LodRenderer.isAabbInDistanceBand(0, 0, 0, 10, 10, 10, 50f, 200f), "lod dist: inside min");
        check(Mc264LodRenderer.isAabbInDistanceBand(3.0e7, 0, 0, 3.0e7 + 16, 16, 16, 50f, 0f), "lod dist: unbounded max at 30M");
        check(!Mc264LodRenderer.isAabbInDistanceBand(3.0e7, 0, 0, 3.0e7 + 16, 16, 16, 0f, 4096f), "lod dist: 30M culled");

        // 3. f64 camera-relative origin (zero jitter at 30,000,000 blocks) and 32 B instance packing.
        java.nio.ByteBuffer inst = java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        Mc264LodRenderer.putInstance32(
            inst, 29_999_990.125, 64.5, -29_999_990.25,
            29_999_990.0, 64.0, -29_999_990.0,
            4.0f, 2.0f, 5, 0.75f, com.marrow.hostcore.LodBridgeCodec.FLAG_DOUBLE_SIDED
        );
        check(inst.position() == 32, "lod instance size 32 B");
        check(inst.getFloat(0) == 0.125f, "lod f64 relX exact at 30M: " + inst.getFloat(0));
        check(inst.getFloat(4) == 0.5f, "lod f64 relY exact");
        check(inst.getFloat(8) == -0.25f, "lod f64 relZ exact at -30M: " + inst.getFloat(8));
        check(inst.getFloat(12) == 4.0f && inst.getFloat(16) == 2.0f, "lod instance scales");
        check(inst.getFloat(20) == 5.0f && inst.getFloat(24) == 0.75f, "lod instance lod/fade");
        check(inst.getInt(28) == com.marrow.hostcore.LodBridgeCodec.FLAG_DOUBLE_SIDED, "lod instance flags");

        // 4. Sequential u32 quad IBO (0, 1, 2, 2, 3, 0).
        java.nio.ByteBuffer ibo = java.nio.ByteBuffer.allocate(2 * 6 * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        Mc264LodRenderer.fillSequentialQuadIndices(ibo, 2);
        int[] expectIdx = { 0, 1, 2, 2, 3, 0, 4, 5, 6, 6, 7, 4 };
        for (int i = 0; i < expectIdx.length; i++) {
            check(ibo.getInt(i * 4) == expectIdx[i], "lod quad ibo[" + i + "]");
        }

        // 5. Graceful memory-info queries when neither Vulkan nor Metal is initialized.
        long[] mem3 = { 99L, 99L, 99L };
        check(!RenderpearlVulkanAccel.queryMemoryInfo(mem3) && mem3[0] == 0L && mem3[1] == 0L && mem3[2] == 0L,
            "vulkan queryMemoryInfo inactive zeroes out3");
        mem3[0] = 99L; mem3[1] = 99L; mem3[2] = 99L;
        check(!com.marrow.mc264.metal.MetalBackend.queryMemoryInfo(mem3) && mem3[0] == 0L && mem3[1] == 0L && mem3[2] == 0L,
            "metal queryMemoryInfo unloaded zeroes out3");

        // 6. Embedded SPIR-V header checks (always run) + shaderc compile/validate & MSL (when natives present).
        byte[] vsSpv = Mc264LodRenderer.lodV16VertSpv();
        byte[] fsSpv = Mc264LodRenderer.lodV16FragSpv();
        byte[] fdSpv = Mc264LodRenderer.lodV16DitherFragSpv();
        byte[] ftSpv = Mc264LodRenderer.lodV16TransFragSpv();
        byte[] bgvSpv = com.marrow.mc264.bloodstream.BloodstreamSpirv.lodGbufVert();
        byte[] bgfSpv = com.marrow.mc264.bloodstream.BloodstreamSpirv.lodGbufFrag();
        checkSpirvHeader(vsSpv, "lod_v16.vert");
        checkSpirvHeader(fsSpv, "lod_v16.frag");
        checkSpirvHeader(fdSpv, "lod_v16_dither.frag");
        checkSpirvHeader(ftSpv, "lod_v16_trans.frag");
        checkSpirvHeader(bgvSpv, "bs/lod_gbuf.vert");
        checkSpirvHeader(bgfSpv, "bs/lod_gbuf.frag");
        check(Mc264LodRenderer.FRAME_UBO_BYTES == 160, "MarrowLodFrame UBO is 160 B");

        try {
            var env = com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.TargetEnv.VULKAN_1_0;
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_v16.vert", vsSpv, env);
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_v16.frag", fsSpv, env);
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_v16_dither.frag", fdSpv, env);
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_v16_trans.frag", ftSpv, env);
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_gbuf.vert", bgvSpv, env);
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_gbuf.frag", bgfSpv, env);
            java.nio.file.Path vPath = java.nio.file.Path.of("host/src/mc264/shaders/lod_v16.vert");
            java.nio.file.Path fPath = java.nio.file.Path.of("host/src/mc264/shaders/lod_v16.frag");
            if (java.nio.file.Files.isRegularFile(vPath) && java.nio.file.Files.isRegularFile(fPath)) {
                String vSrc = java.nio.file.Files.readString(vPath, java.nio.charset.StandardCharsets.UTF_8);
                String fSrc = java.nio.file.Files.readString(fPath, java.nio.charset.StandardCharsets.UTF_8);
                String fdSrc = fSrc.replaceFirst("#version 450", "#version 450\n#define LOD_DITHER 1\n#define LOD_SEAM 1");
                String ftSrc = fSrc.replaceFirst("#version 450", "#version 450\n#define LOD_SEAM 1");
                byte[] cv = com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.compileSingle(
                    "lod_v16.vert", com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX, vSrc, null, env);
                byte[] cf = com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.compileSingle(
                    "lod_v16.frag", com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, fSrc, null, env);
                byte[] cfd = com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.compileSingle(
                    "lod_v16_dither.frag", com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, fdSrc, null, env);
                checkSpirvHeader(cv, "shaderc lod_v16.vert");
                checkSpirvHeader(cf, "shaderc lod_v16.frag");
                byte[] cft = com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.compileSingle(
                    "lod_v16_trans.frag", com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, ftSrc, null, env);
                checkSpirvHeader(cfd, "shaderc lod_v16_dither.frag");
                checkSpirvHeader(cft, "shaderc lod_v16_trans.frag");
                System.out.println("[TerrainSwOccluderTest] shaderc validated lod_v16 ("
                    + cv.length + "/" + cf.length + "/" + cfd.length + " B)");
            }
        } catch (UnsatisfiedLinkError | NoClassDefFoundError | ExceptionInInitializerError skip) {
            System.out.println("[TerrainSwOccluderTest] SKIP shaderc native validation: " + skip.getClass().getSimpleName());
        } catch (Exception ex) {
            throw new AssertionError("FAIL: lod_v16 shaderc validation failed", ex);
        }

        try {
            var mv = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(vsSpv), com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX, "main", "lod_v16.vert");
            var mf = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(fsSpv), com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, "main", "lod_v16.frag");
            var mfd = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(fdSpv), com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, "main", "lod_v16_dither.frag");
            var mft = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(ftSpv), com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, "main", "lod_v16_trans.frag");
            var mbgv = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(bgvSpv), com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX, "main", "lod_gbuf.vert");
            var mbgf = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(bgfSpv), com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, "main", "lod_gbuf.frag");
            check(!mv.source().isEmpty() && !mf.source().isEmpty() && !mfd.source().isEmpty()
                && !mft.source().isEmpty() && !mbgv.source().isEmpty() && !mbgf.source().isEmpty(), "spvc MSL non-empty");
            System.out.println("[TerrainSwOccluderTest] spvc MSL 3.0 translated lod_v16");
        } catch (UnsatisfiedLinkError | NoClassDefFoundError | ExceptionInInitializerError skip) {
            System.out.println("[TerrainSwOccluderTest] SKIP spvc native translation: " + skip.getClass().getSimpleName());
        }

        // 7. Full Mc264LodRenderer + vanilla TlsfAllocator lifecycle (requires LogUtils + slf4j on runtime CP).
        boolean hasLogging = TerrainSwOccluderTest.class.getClassLoader().getResource("org/slf4j/Logger.class") != null
            && TerrainSwOccluderTest.class.getClassLoader().getResource("com/mojang/logging/LogUtils.class") != null;
        if (!hasLogging) {
            System.out.println("[TerrainSwOccluderTest] SKIP TlsfAllocator lifecycle (slf4j/logging not on compile-only CP)");
            return;
        }
        testLodRendererLifecycle(revZ);
    }

    private static void testLodRendererLifecycle(Matrix4f revZ) {
        final int heapBytes = 4096;
        final int uploadBudget = 256;
        com.marrow.hostcore.NativeBackend nb = com.marrow.hostcore.NativeBackend.create();
        com.marrow.hostcore.DualSpscRing ring = com.marrow.hostcore.DualSpscRing.allocate(nb, 16384L);
        byte[] rec = new byte[2048];
        byte[] q192 = new byte[192]; // 3 quads
        byte[] q64 = new byte[64];   // 1 quad
        byte[] t48 = new byte[48];   // 1 tri

        try (Mc264LodRenderer lr = new Mc264LodRenderer(heapBytes, null, uploadBudget)) {
            lr.setLodBudgetForTest(4096L);
            // Queue 3 upserts (192 + 192 + 64) + set_visible + remove in FIFO order.
            int n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 1, lodDesc(0L, 0, 0, 0, 0, 3.0e7 - 8.0, -8.0, -3.0e7 - 100.0, 0f, 0f), q192, 0, q192.length);
            check(ring.tryPush(rec, 0, n), "push u1");
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 1, lodDesc(1L, 0, 0, 0, com.marrow.hostcore.LodBridgeCodec.FLAG_DOUBLE_SIDED,
                    3.0e7 - 8.0, -8.0, -3.0e7 - 120.0, 0f, 0f), q192, 0, q192.length);
            check(ring.tryPush(rec, 0, n), "push u2");
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 2, lodDesc(0L, 0, 1, 1, 0, 3.0e7 - 8.0, -8.0, -3.0e7 - 140.0, 0f, 0f), t48, 0, t48.length);
            check(ring.tryPush(rec, 0, n), "push u3");
            n = com.marrow.hostcore.LodBridgeCodec.encodeSetVisible(rec, 0, 1, 0L, true, 0.5f);
            check(ring.tryPush(rec, 0, n), "push sv");

            // Frame 1: upload budget 256 B accepts u1 (192 B), stops before u2 (192 + 192 > 256).
            check(lr.drainRingForTest(ring) == 1, "frame 1 drains 1 upsert within budget");
            check(lr.regionCountForTest() == 1 && lr.lodUsedBytesForTest() == 192L, "frame 1 accounting");
            check(lr.fadeForTest(1, 0L) == 1.0f, "sv stayed strictly FIFO behind u2");

            // Frame 2: u2 (192) + u3 (48) = 240 <= 256, plus control sv (0 upload bytes).
            lr.advanceFrameSlot();
            check(lr.drainRingForTest(ring) == 3, "frame 2 drains u2, u3, sv");
            check(lr.regionCountForTest() == 3 && lr.lodUsedBytesForTest() == 432L, "frame 2 accounting");
            check(lr.fadeForTest(1, 0L) == 0.5f, "sv applied after u2/u3");

            // Add wrong-dim and hidden regions.
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 2, lodDesc(9L, -1, 0, 0, 0, 3.0e7 - 8.0, -8.0, -3.0e7 - 100.0, 0f, 0f), q64, 0, q64.length);
            check(lr.applyCommand(rec, n, null, null) == 64, "upsert nether region");
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 2, lodDesc(10L, 0, 0, 0, com.marrow.hostcore.LodBridgeCodec.FLAG_HIDDEN,
                    3.0e7 - 8.0, -8.0, -3.0e7 - 100.0, 0f, 0f), q64, 0, q64.length);
            check(lr.applyCommand(rec, n, null, null) == 64, "upsert hidden region");

            // Cull at camera (3e7, 0, -3e7) in dim 0.
            int maxQ = lr.cullAndBucket(0, 3.0e7, 0.0, -3.0e7, revZ, true);
            check(maxQ == 3, "maxQuads == 3, got " + maxQ);
            check(lr.preparedVisCountForTest() == 3, "3 visible regions");
            check(lr.preparedOpaqueCountForTest() == 2 && lr.preparedTranslucentCountForTest() == 1, "2 opaque, 1 trans");
            check(lr.bucketCountForTest(Mc264LodRenderer.VAR_OPAQUE_DITHER_CULL, 0, 0) == 1, "dither quad bucket");
            check(lr.bucketCountForTest(Mc264LodRenderer.VAR_OPAQUE_DOUBLE, 0, 0) == 1, "double-sided quad bucket");
            check(lr.bucketCountForTest(Mc264LodRenderer.VAR_TRANS_CULL, 1, 0) == 1, "translucent tri bucket");
            check(lr.sortedRelXForTest(0) == -8.0f, "f64 camera-relative X exact at 30M");

            // 3-frame deferred-free ring: removing (1, 0) keeps its 192 B deferred for 2 advances, frees on 3rd.
            int fv0 = lr.firstVertexForTest(1, 0L);
            check(fv0 >= 0, "valid firstVertex");
            check(lr.removeRegion(1, 0L), "remove (1, 0)");
            check(lr.deferredFreeBytesForTest() == 192L, "deferred 192 B immediately after remove");
            lr.advanceFrameSlot();
            check(lr.deferredFreeBytesForTest() == 192L, "still deferred after 1 frame");
            lr.advanceFrameSlot();
            check(lr.deferredFreeBytesForTest() == 192L, "still deferred after 2 frames");
            lr.advanceFrameSlot();
            check(lr.deferredFreeBytesForTest() == 0L, "freed on 3rd frame advance");

            // Per-mod clearMod leaves mod 2 untouched.
            check(lr.clearMod(1) == 1, "clearMod(1) removed 1");
            check(lr.regionCountForTest() == 3, "mod 2's 3 regions remain");

            // OP_SEAM_SUBSCRIBE toggles CPU seam request and resets on world change.
            n = com.marrow.hostcore.LodBridgeCodec.encodeSeamSubscribe(rec, 0, true);
            check(lr.applyCommand(rec, n, null, null) == 0 && lr.seamMaskForTest().isCpuRequested(), "seam subscribe on");
            // AUTO_SEAM_MASK opaque region overlapping seam window routes to dither/seam variant; outside stays early-Z.
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 2, lodDesc(20L, 0, 0, 0, com.marrow.hostcore.LodBridgeCodec.FLAG_AUTO_SEAM_MASK,
                    -8.0, -8.0, -32.0, 0f, 0f), q64, 0, q64.length);
            check(lr.applyCommand(rec, n, null, null) == 64, "upsert near seam region");
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 2, lodDesc(21L, 0, 0, 0, com.marrow.hostcore.LodBridgeCodec.FLAG_AUTO_SEAM_MASK,
                    -8.0, -8.0, -500.0, 0f, 0f), q64, 0, q64.length);
            check(lr.applyCommand(rec, n, null, null) == 64, "upsert far seam region");
            lr.seamMaskForTest().setWindowForTest(1L, 0, 0, 0, -4, 24, 4);
            lr.cullAndBucket(0, 0.0, 0.0, 0.0, revZ, true);
            check(lr.bucketCountForTest(Mc264LodRenderer.VAR_OPAQUE_DITHER_CULL, 0, 0) == 1, "near AUTO_SEAM_MASK -> discard bucket");
            check(lr.bucketCountForTest(Mc264LodRenderer.VAR_OPAQUE_CULL, 0, 0) == 1, "far AUTO_SEAM_MASK -> early-Z bucket");
            n = com.marrow.hostcore.LodBridgeCodec.encodeSeamSubscribe(rec, 0, false);
            check(lr.applyCommand(rec, n, null, null) == 0 && !lr.seamMaskForTest().isCpuRequested(), "seam subscribe off");
            n = com.marrow.hostcore.LodBridgeCodec.encodeSeamSubscribe(rec, 0, true);
            lr.applyCommand(rec, n, null, null);

            // World change bumps epoch and clears all regions; deferred frees drain cleanly.
            int ep0 = lr.worldEpochForTest();
            lr.onWorldChanged(null);
            check(lr.worldEpochForTest() == ep0 + 1, "worldEpoch incremented");
            check(lr.regionCountForTest() == 0 && lr.lodUsedBytesForTest() == 0L, "world change cleared all");
            check(!lr.seamMaskForTest().isCpuRequested() && !lr.seamMaskForTest().isActive(), "world change reset seam mask");
            lr.advanceFrameSlot();
            lr.advanceFrameSlot();
            lr.advanceFrameSlot();
            check(lr.deferredFreeBytesForTest() == 0L, "all deferred frees drained after world change");
            System.out.println("[TerrainSwOccluderTest] Mc264LodRenderer + TlsfAllocator lifecycle PASS");
        }
    }

    private static void testIssue360AtmosphereAndSeamMask() {
        // 1. Far-plane override: bit-identical when 0, max with vanilla, respects cloudRange & BSZP skip.
        Mc264Atmosphere atmo = new Mc264Atmosphere();
        float vanilla = 768.0f;
        check(Float.floatToRawIntBits(atmo.applyDepthFar(vanilla, false)) == Float.floatToRawIntBits(vanilla),
            "i360: 0.0 far plane leaves vanilla bit-identical");

        java.nio.ByteBuffer pkt = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        pkt.putInt(0, com.marrow.hostcore.LodBridgeCodec.MRHI_RES_FAR_PLANE);
        pkt.putInt(4, 0);
        pkt.putFloat(8, Float.NaN);
        pkt.position(0).limit(16);
        check(!atmo.applyResourcePacket(pkt), "i360: NaN far rejected");
        pkt.putFloat(8, -5.0f);
        check(!atmo.applyResourcePacket(pkt), "i360: negative far rejected");
        pkt.putFloat(8, 32768.5f);
        check(!atmo.applyResourcePacket(pkt), "i360: >32768 far rejected");
        pkt.putFloat(8, 16384.0f);
        check(atmo.applyResourcePacket(pkt), "i360: 16384 far accepted");
        check(atmo.applyDepthFar(vanilla, false) == 16384.0f, "i360: active depthFar 16384");
        check(atmo.applyDepthFar(vanilla, true) == vanilla, "i360: BSZP keeps vanilla depthFar");
        pkt.putFloat(8, 512.0f);
        check(atmo.applyResourcePacket(pkt), "i360: 512 far accepted");
        check(atmo.applyDepthFar(vanilla, false) == vanilla, "i360: smaller override keeps vanilla max");

        // Cloud range packet clamps to 128 and extends depthFar to 128*16 = 2048.
        pkt.putInt(0, com.marrow.hostcore.LodBridgeCodec.MRHI_RES_CLOUD_RANGE);
        pkt.putInt(4, 0);
        pkt.putInt(8, 500);
        pkt.position(0).limit(16);
        check(atmo.applyResourcePacket(pkt), "i360: cloud range accepted");
        check(atmo.activeCloudRange() == 128, "i360: cloud range clamped to 128");
        check(atmo.applyDepthFar(vanilla, false) == 2048.0f, "i360: cloud range raises depthFar to 2048");

        // 2. FogOverride fluid + blindness/darkness preservation and per-field INCLUDE_FLUID.
        var ovClearOnly = new com.marrow.hostcore.LodBridgeCodec.FogOverrideSpec(
            com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_RD_RANGE
                | com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_COLOR,
            0,
            1000f, 4000f, 0f, 0f, 0f, 0f,
            1.0f, 0.0f, 0.0f, 1.0f, 0.5f
        );
        net.minecraft.client.renderer.fog.FogData fd = new net.minecraft.client.renderer.fog.FogData();
        fd.renderDistanceStart = 172f;
        fd.renderDistanceEnd = 192f;
        fd.environmentalStart = 0f;
        fd.environmentalEnd = 12f;
        fd.color = new org.joml.Vector4f(0.0f, 0.5f, 1.0f, 1.0f);

        // Water, lava, powder snow, blindness, and BSZP must NOT be modified without INCLUDE_FLUID.
        check(!Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.WATER, false, false),
            "i360: water fog preserved");
        check(!Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.LAVA, false, false),
            "i360: lava fog preserved");
        check(!Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.POWDER_SNOW, false, false),
            "i360: powder snow fog preserved");
        check(!Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.NONE, true, false),
            "i360: blindness/darkness fog preserved");
        check(!Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.NONE, false, true),
            "i360: BSZP fog preserved");
        check(fd.renderDistanceEnd == 192f && fd.color.x == 0.0f, "i360: untouched FogData");

        // Mixed per-field fluidMask: only COLOR has INCLUDE_FLUID -> underwater blends color, keeps RD fog.
        var ovMixed = new com.marrow.hostcore.LodBridgeCodec.FogOverrideSpec(
            com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_RD_RANGE
                | com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_COLOR
                | com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_INCLUDE_FLUID,
            com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_COLOR,
            1000f, 4000f, 0f, 0f, 0f, 0f,
            1.0f, 0.0f, 0.0f, 1.0f, 0.5f
        );
        check(Mc264Atmosphere.applyFogOverride(fd, ovMixed, net.minecraft.world.level.material.FogType.WATER, false, false),
            "i360: mixed fluid COLOR applies underwater");
        check(fd.renderDistanceEnd == 192f, "i360: mixed fluid keeps RD fog underwater");
        check(Math.abs(fd.color.x - 0.5f) < 1e-5f && Math.abs(fd.color.y - 0.25f) < 1e-5f,
            "i360: mixed fluid blended color");

        // Clear air applies both RD_RANGE and COLOR.
        check(Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.NONE, false, false),
            "i360: clear air applies override");
        check(fd.renderDistanceStart == 1000f && fd.renderDistanceEnd == 4000f, "i360: clear air RD updated");

        // Reset clears all overrides.
        atmo.reset(null);
        check(!atmo.hasAnyOverrideOrAppliedCloud() && atmo.activeFarPlane() == 0.0f && atmo.activeCloudRange() == 0,
            "i360: reset clears atmosphere overrides");

        // 3. Mc264SeamMask window overlap + bs_common.glsl reversed-Z guard.
        try (Mc264SeamMask sm = new Mc264SeamMask()) {
            check(!sm.isActive() && !sm.isCpuRequested() && sm.gpuBytes() == 0L, "i360: seam mask idle by default");
            sm.setWindowForTest(1L, 0, 10, -10, -4, 24, 2);
            check(sm.isActive() && sm.originCx() == 10 - 64 && sm.originCz() == -10 - 64, "i360: seam origin");
            check(sm.overlapsWorldXz(100, -150, 130, -140), "i360: seam overlap inside");
            check(!sm.overlapsWorldXz(0, -150, 127.9, -140), "i360: seam overlap outside X");
            check(!sm.overlapsWorldXz(150, 0, 160, 16), "i360: seam overlap outside Z");
            sm.setCpuRequested(true);
            sm.onWorldChanged(null);
            check(!sm.isActive() && !sm.isCpuRequested(), "i360: seam mask reset on world change");
        }

        try {
            java.nio.file.Path bsc = java.nio.file.Path.of("host/src/mc264/shaders/bs/bs_common.glsl");
            java.nio.file.Path gi = java.nio.file.Path.of("host/src/mc264/shaders/bs/gi.frag");
            if (java.nio.file.Files.isRegularFile(bsc) && java.nio.file.Files.isRegularFile(gi)) {
                String bscSrc = java.nio.file.Files.readString(bsc, java.nio.charset.StandardCharsets.UTF_8);
                String giSrc = java.nio.file.Files.readString(gi, java.nio.charset.StandardCharsets.UTF_8);
                check(bscSrc.contains("rawDepth <= 0.0 || denom <= 1e-9"), "i360: bs_common.glsl linearizeDepth guard");
                check(bscSrc.contains("BS_HALF_DEPTH_MAX        = 45000.0"), "i360: bs_common.glsl BS_HALF_DEPTH_MAX");
                check(giSrc.contains("BS_HALF_DEPTH_MAX"), "i360: gi.frag clamps non-sky giDepth below sky sentinel");
            }
        } catch (java.io.IOException ex) {
            throw new AssertionError("FAIL: reading bs shaders", ex);
        }

        check(Mc264Atmosphere.mapFogType(net.minecraft.world.level.material.FogType.NONE) == 0, "i360: NONE=0");
        check(Mc264Atmosphere.mapFogType(net.minecraft.world.level.material.FogType.WATER) == 1, "i360: WATER=1");
        check(Mc264Atmosphere.mapFogType(net.minecraft.world.level.material.FogType.LAVA) == 2, "i360: LAVA=2");
        check(Mc264Atmosphere.mapFogType(net.minecraft.world.level.material.FogType.POWDER_SNOW) == 3, "i360: POWDER_SNOW=3");
        check(Mc264Atmosphere.mapFogType(net.minecraft.world.level.material.FogType.ATMOSPHERIC) == 4, "i360: ATMOSPHERIC=4");
        System.out.println("[TerrainSwOccluderTest] issue 360 atmosphere, fog, seam mask & shader guards PASS");
    }
    public static void main(String[] args) {
        testInvalidMatricesAndEdgeCases();
        testRandomBoxFuzz();
        testTerraceGridFuzz();
        testLodRendererMathAndShaders();
        testIssue360AtmosphereAndSeamMask();
        for (String a : args) {
            if ("--bench".equals(a)) {
                runMicrobench();
            }
        }
        System.out.println("[TerrainSwOccluderTest] OK (" + checks + " checks)");
    }
}
