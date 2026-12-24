package com.marrow.mc264;

import java.util.Arrays;
import org.joml.Matrix4d;
import org.joml.Matrix4fc;

/**
 * Strictly conservative, zero-allocation CPU software occlusion culler for reverse-Z terrain.
 *
 * <p>Collects per-section {@code 4x4}-block opaque column spans into a camera-centered
 * {@code 64x64} grid ({@code 256x256} blocks), merges adjacent spans into overlapping
 * seam-free 3D terrace boxes, and inner-conservatively rasterizes each box's near-clipped
 * 2D convex hull into a {@code 128x72} reverse-Z depth buffer using exact affine entry-plane
 * depth equations derived from {@code MVP^-1}. Candidate section AABBs are tested
 * outer-conservatively, so a visible pixel can never be culled.
 */
final class TerrainSwOccluder {
    static final int W = 128;
    static final int H = 72;
    private static final int W_SHIFT = 7;
    private static final float HALF_W = W * 0.5f;
    private static final float HALF_H = H * 0.5f;

    private static final int GRID = 64;
    private static final int GRID_SHIFT = 6;
    private static final int GRID_HALF = 32;
    private static final int CELL_BLOCKS = 4;

    private static final float NEAR_W = 0.25f;
    private static final float TEST_NEAR_W = 0.1f;
    private static final float MAX_CLIPPED_Z = 0.95f;
    private static final float EDGE_EPS = 2.0e-3f;
    private static final float Z_REL_EPS = 2.0e-3f;
    private static final float Z_ABS_EPS = 2.0e-7f;
    private static final float MIN_TEST_DIST_SQ = 16.0f * 16.0f;
    private static final double MIN_PLANE_EYE_DIST = 0.02;
    private static final int MAX_OCC_BOXES = 256;
    private static final int SEEN_MASK = 255;

    static final long ALL_OPAQUE_PACKED = 0xF0F0F0F0F0F0F0F0L;

    // 12 edges of an axis-aligned box with corner index (xBit | (yBit << 1) | (zBit << 2)).
    private static final byte[] EDGE_A = { 0, 2, 4, 6, 0, 1, 4, 5, 0, 1, 2, 3 };
    private static final byte[] EDGE_B = { 1, 3, 5, 7, 2, 3, 6, 7, 4, 5, 6, 7 };

    private final float[] zbuf = new float[W * H];
    private final short[] cellBot = new short[GRID * GRID];
    private final short[] cellTop = new short[GRID * GRID];
    private final long[] cellValid = new long[GRID];
    private final long[] origMask = new long[GRID];
    private final long[] prevMask = new long[GRID];
    private final long[] remMask = new long[GRID];
    private final long[] seenBoxes = new long[SEEN_MASK + 1];

    private final Matrix4d mvpD = new Matrix4d();
    private final Matrix4d invD = new Matrix4d();

    // Cached column-major MVP entries for fast corner projection.
    private float m00, m01, m02, m03;
    private float m10, m11, m12, m13;
    private float m20, m21, m22, m23;
    private float m30, m31, m32, m33;

    // Pinhole camera origin in camera-relative coordinates (non-zero only under bob/warp).
    private double eyeX, eyeY, eyeZ;
    private double camX, camY, camZ;
    private int baseGx, baseGz;
    private int minGz, maxGz;
    private int minWorldY, maxWorldY;
    private int boxCount;
    private int planeCount;
    private float lastBoxMaxNz;
    private boolean active;
    private boolean hasZ;

    // Per-box scratch arrays (zero allocation, render-thread only).
    private final float[] cx = new float[8];
    private final float[] cy = new float[8];
    private final float[] cw = new float[8];
    private final double[] px = new double[20];
    private final double[] py = new double[20];
    private final double[] hx = new double[24];
    private final double[] hy = new double[24];
    private final double[] pA = new double[3];
    private final double[] pB = new double[3];
    private final double[] pCMin = new double[3];
    private final double[] pSpan = new double[3];
    private final double[] scanOut = new double[2];

    /**
     * Initializes a new occlusion frame for a reverse-Z {@code [0, 1]} perspective {@code mvp}.
     * Returns {@code false} when {@code mvp} is singular, orthographic, or not reverse-Z.
     */
    boolean begin(Matrix4fc mvp, double camX, double camY, double camZ) {
        active = false;
        hasZ = false;
        boxCount = 0;
        if (mvp == null || !loadAndInvert(mvp)) {
            return false;
        }
        this.camX = camX;
        this.camY = camY;
        this.camZ = camZ;
        this.baseGx = ((int) Math.floor(camX) >> 2) - GRID_HALF;
        this.baseGz = ((int) Math.floor(camZ) >> 2) - GRID_HALF;
        this.minGz = GRID;
        this.maxGz = -1;
        this.minWorldY = Short.MAX_VALUE;
        this.maxWorldY = Short.MIN_VALUE;
        Arrays.fill(cellValid, 0L);
        active = true;
        return true;
    }

    private boolean loadAndInvert(Matrix4fc m) {
        m00 = m.m00(); m01 = m.m01(); m02 = m.m02(); m03 = m.m03();
        m10 = m.m10(); m11 = m.m11(); m12 = m.m12(); m13 = m.m13();
        m20 = m.m20(); m21 = m.m21(); m22 = m.m22(); m23 = m.m23();
        m30 = m.m30(); m31 = m.m31(); m32 = m.m32(); m33 = m.m33();
        mvpD.set(m);
        double det = mvpD.determinant();
        if (!Double.isFinite(det) || Math.abs(det) < 1.0e-18) {
            return false;
        }
        mvpD.invert(invD);
        double i23 = invD.m23();
        if (!Double.isFinite(i23) || i23 <= 1.0e-6) {
            return false;
        }
        // In reverse-Z, w_clip = 1 / q.w decreases as ndcZ increases (q.w increases with ndcZ).
        double qwNear = 0.5 * i23 + invD.m33();
        double qwFar = 0.1 * i23 + invD.m33();
        if (!(qwNear > qwFar && qwFar > 0.0)) {
            return false;
        }
        eyeX = invD.m20() / i23;
        eyeY = invD.m21() / i23;
        eyeZ = invD.m22() / i23;
        return Double.isFinite(eyeX) && Double.isFinite(eyeY) && Double.isFinite(eyeZ);
    }

    /** Inserts a fully opaque {@code 16x16x16} section at block origin {@code (ox, oy, oz)}. */
    void addFullSection(int ox, int oy, int oz) {
        addSection(ox, oy, oz, (short) 0xFFFF, ALL_OPAQUE_PACKED, ALL_OPAQUE_PACKED, 0);
    }

    /**
     * Inserts a section's packed {@code 4x4} opaque column spans. Each set bit {@code col}
     * encodes {@code y0 = b & 15} and {@code y1 = ((b >>> 4) & 15) + 1} in section-local Y.
     * Columns with {@code y0 == 0} may extend downward by {@code extendDown} verified opaque blocks.
     */
    void addSection(int ox, int oy, int oz, short occMask, long occLo, long occHi, int extendDown) {
        int mask = occMask & 0xFFFF;
        if (!active || mask == 0) {
            return;
        }
        int sgx = (ox >> 2) - baseGx;
        int sgz = (oz >> 2) - baseGz;
        if (sgx + 4 <= 0 || sgx >= GRID || sgz + 4 <= 0 || sgz >= GRID) {
            return;
        }
        while (mask != 0) {
            int col = Integer.numberOfTrailingZeros(mask);
            mask &= mask - 1;
            int gx = sgx + (col & 3);
            int gz = sgz + (col >>> 2);
            if ((gx | gz) < 0 || gx >= GRID || gz >= GRID) {
                continue;
            }
            long word = col < 8 ? occLo : occHi;
            int packed = (int) (word >>> ((col & 7) << 3)) & 0xFF;
            int ly0 = packed & 15;
            int y0 = oy + ly0 - (ly0 == 0 ? extendDown : 0);
            int y1 = oy + (packed >>> 4) + 1;
            mergeCell(gx, gz, y0, y1);
        }
    }

    private void mergeCell(int gx, int gz, int y0, int y1) {
        if (y0 < Short.MIN_VALUE + 1 || y1 > Short.MAX_VALUE - 1 || y1 <= y0) {
            return;
        }
        int idx = (gz << GRID_SHIFT) | gx;
        long bit = 1L << gx;
        if ((cellValid[gz] & bit) == 0L) {
            cellValid[gz] |= bit;
            cellBot[idx] = (short) y0;
            cellTop[idx] = (short) y1;
        } else {
            int cb = cellBot[idx];
            int ct = cellTop[idx];
            if (y0 <= ct && y1 >= cb) {
                y0 = Math.min(cb, y0);
                y1 = Math.max(ct, y1);
                cellBot[idx] = (short) y0;
                cellTop[idx] = (short) y1;
            } else if (preferSpan(y0, y1, cb, ct)) {
                cellBot[idx] = (short) y0;
                cellTop[idx] = (short) y1;
            } else {
                return;
            }
        }
        if (gz < minGz) minGz = gz;
        if (gz > maxGz) maxGz = gz;
        if (y0 < minWorldY) minWorldY = y0;
        if (y1 > maxWorldY) maxWorldY = y1;
    }

    private boolean preferSpan(int y0, int y1, int cb, int ct) {
        if (camY < cb && camY < y0) {
            return y0 < cb;
        }
        return y1 > ct;
    }

    /**
     * Merges the populated grid into overlapping 3D terrace boxes and rasterizes them,
     * scanning surface levels near {@code camY} first so the box budget is never spent
     * on deep underground slices before the terrain horizon is filled.
     */
    int buildAndRasterize() {
        if (!active || maxGz < minGz || maxWorldY <= minWorldY) {
            return 0;
        }
        Arrays.fill(prevMask, minGz, maxGz + 1, 0L);
        Arrays.fill(seenBoxes, 0L);
        int lo = minWorldY + 1;
        int hi = maxWorldY;
        int cy = (int) Math.floor(camY);
        int nearLo = Math.max(lo, cy - 8);
        int nearHi = Math.min(hi, cy + 12);
        // 1. Fine 2-block terraces across the near-camera surface band (base upward).
        if (nearLo <= nearHi) {
            scanLevelRange(nearLo, nearHi, 2);
        }
        // 2. Higher hills/cliffs above the near band (4-block terraces).
        if (nearHi < hi) {
            scanLevelRange(Math.max(lo, nearHi + 4), hi, 4);
        }
        // 3. Lower valleys/underground below the near band (6-block terraces, top-down).
        if (nearLo > lo) {
            scanLevelRangeDown(Math.min(hi, nearLo - 4), lo, 6);
        }
        return boxCount;
    }

    private void scanLevelRange(int start, int end, int step) {
        if (start > end) {
            start = end;
        }
        int level = start;
        while (boxCount < MAX_OCC_BOXES) {
            if (buildLevelMask(level)) {
                extractLevelBoxes();
            }
            if (level >= end) {
                break;
            }
            level = Math.min(end, level + step);
        }
    }

    private void scanLevelRangeDown(int start, int end, int step) {
        if (start < end) {
            start = end;
        }
        int level = start;
        while (boxCount < MAX_OCC_BOXES) {
            if (buildLevelMask(level)) {
                extractLevelBoxes();
            }
            if (level <= end) {
                break;
            }
            level = Math.max(end, level - step);
        }
    }

    private boolean buildLevelMask(int level) {
        boolean changed = false;
        boolean any = false;
        for (int gz = minGz; gz <= maxGz; gz++) {
            long valid = cellValid[gz];
            long mask = 0L;
            int row = gz << GRID_SHIFT;
            while (valid != 0L) {
                int gx = Long.numberOfTrailingZeros(valid);
                valid &= valid - 1L;
                int idx = row | gx;
                if (cellBot[idx] < level && cellTop[idx] >= level) {
                    mask |= (1L << gx);
                }
            }
            origMask[gz] = mask;
            remMask[gz] = mask;
            if (mask != prevMask[gz]) {
                prevMask[gz] = mask;
                changed = true;
            }
            if (mask != 0L) {
                any = true;
            }
        }
        return any && changed;
    }

    private void extractLevelBoxes() {
        // Visit rows nearest the camera first so close occluders populate zbuf before distant ones.
        int mid = Math.max(minGz, Math.min(maxGz, GRID_HALF));
        int maxDelta = Math.max(mid - minGz, maxGz - mid);
        for (int d = 0; d <= maxDelta && boxCount < MAX_OCC_BOXES; d++) {
            int g1 = mid + d;
            if (g1 <= maxGz) {
                extractRowBoxes(g1);
            }
            if (d > 0 && boxCount < MAX_OCC_BOXES) {
                int g0 = mid - d;
                if (g0 >= minGz) {
                    extractRowBoxes(g0);
                }
            }
        }
    }

    private void extractRowBoxes(int gz) {
        while (remMask[gz] != 0L && boxCount < MAX_OCC_BOXES) {
            int x0 = Long.numberOfTrailingZeros(remMask[gz]);
            long om = origMask[gz];
            int rLen = Long.numberOfTrailingZeros(~(om >>> x0));
            int xr = Math.min(GRID, x0 + rLen);
            int lLen = x0 == 0 ? 0 : Math.min(x0, Long.numberOfLeadingZeros((~om) << (GRID - x0)));
            int xl = x0 - lLen;
            int width = xr - xl;
            long runBits = width == GRID ? -1L : (((1L << width) - 1L) << xl);
            int z0 = gz;
            while (z0 > minGz && (origMask[z0 - 1] & runBits) == runBits) {
                z0--;
            }
            int z1 = gz;
            while (z1 < maxGz && (origMask[z1 + 1] & runBits) == runBits) {
                z1++;
            }
            for (int z = z0; z <= z1; z++) {
                remMask[z] &= ~runBits;
            }
            emitGridBox(xl, xr, z0, z1);
        }
    }

    private void emitGridBox(int xl, int xr, int z0, int z1) {
        int bBot = Short.MIN_VALUE;
        int bTop = Short.MAX_VALUE;
        for (int z = z0; z <= z1; z++) {
            int row = z << GRID_SHIFT;
            for (int x = xl; x < xr; x++) {
                int idx = row | x;
                int cb = cellBot[idx];
                int ct = cellTop[idx];
                if (cb > bBot) bBot = cb;
                if (ct < bTop) bTop = ct;
            }
        }
        if (bTop <= bBot) {
            return;
        }
        long key = ((long) xl)
            | ((long) xr << 6)
            | ((long) z0 << 13)
            | ((long) z1 << 19)
            | ((long) (bBot & 0xFFFF) << 25)
            | ((long) (bTop & 0xFFFF) << 41)
            | (1L << 62);
        int slot = (int) (key ^ (key >>> 17) ^ (key >>> 33)) & SEEN_MASK;
        if (seenBoxes[slot] == key) {
            return;
        }
        seenBoxes[slot] = key;
        float wx0 = (float) ((baseGx + xl) * CELL_BLOCKS - camX);
        float wx1 = (float) ((baseGx + xr) * CELL_BLOCKS - camX);
        float wz0 = (float) ((baseGz + z0) * CELL_BLOCKS - camZ);
        float wz1 = (float) ((baseGz + z1 + 1) * CELL_BLOCKS - camZ);
        rasterizeBox(wx0, (float) (bBot - camY), wz0, wx1, (float) (bTop - camY), wz1);
    }

    /** Inner-conservatively rasterizes one camera-relative strictly-opaque AABB. */
    void rasterizeBox(float x0, float y0, float z0, float x1, float y1, float z1) {
        if (!active || !buildEntryPlanes(x0, y0, z0, x1, y1, z1)) {
            return;
        }
        int clipInfo = projectBoxCorners(x0, y0, z0, x1, y1, z1);
        int inCount = clipInfo & 15;
        if (inCount == 0) {
            return;
        }
        boolean anyClipped = inCount < 8 || (clipInfo & 16) != 0;
        int ptCount = collectClippedPoints(inCount < 8);
        if (ptCount < 3) {
            return;
        }
        int hullN = buildConvexHull(ptCount);
        if (hullN < 3) {
            return;
        }
        if (fillHull(hullN, anyClipped)) {
            boxCount++;
        }
    }

    private boolean buildEntryPlanes(float x0, float y0, float z0, float x1, float y1, float z1) {
        int n = 0;
        if (eyeX < x0) {
            if (!setAxisPlane(n++, 0, x0, x0 - eyeX)) return false;
        } else if (eyeX > x1) {
            if (!setAxisPlane(n++, 0, x1, eyeX - x1)) return false;
        }
        if (eyeY < y0) {
            if (!setAxisPlane(n++, 1, y0, y0 - eyeY)) return false;
        } else if (eyeY > y1) {
            if (!setAxisPlane(n++, 1, y1, eyeY - y1)) return false;
        }
        if (eyeZ < z0) {
            if (!setAxisPlane(n++, 2, z0, z0 - eyeZ)) return false;
        } else if (eyeZ > z1) {
            if (!setAxisPlane(n++, 2, z1, eyeZ - z1)) return false;
        }
        if (n == 0) {
            return false; // Camera origin lies inside the box.
        }
        planeCount = n;
        for (int i = n; i < 3; i++) {
            pA[i] = 0.0f;
            pB[i] = 0.0f;
            pCMin[i] = 2.0f;
            pSpan[i] = 0.0f;
        }
        return true;
    }

    private boolean setAxisPlane(int slot, int axis, double c, double eyeDist) {
        if (eyeDist < MIN_PLANE_EYE_DIST) {
            return false;
        }
        double r0 = invD.get(0, axis) - c * invD.m03();
        double r1 = invD.get(1, axis) - c * invD.m13();
        double rg = invD.get(2, axis) - c * invD.m23();
        double r3 = invD.get(3, axis) - c * invD.m33();
        if (!Double.isFinite(rg) || Math.abs(rg) < 1.0e-12) {
            return false;
        }
        double invG = -1.0 / rg;
        double a = r0 * (2.0 / W) * invG;
        double b = r1 * (2.0 / H) * invG;
        double c0 = (r3 - r0 - r1) * invG;
        double cMin = c0 + (a < 0.0 ? a : 0.0) + (b < 0.0 ? b : 0.0);
        double span = Math.abs(a) + Math.abs(b);
        if (!Double.isFinite(a) || !Double.isFinite(b) || !Double.isFinite(cMin)) {
            return false;
        }
        double scale = 1.0 - Z_REL_EPS;
        pA[slot] = a * scale;
        pB[slot] = b * scale;
        pCMin[slot] = cMin * scale - Z_ABS_EPS;
        pSpan[slot] = span * scale;
        return true;
    }

    private int projectBoxCorners(float x0, float y0, float z0, float x1, float y1, float z1) {
        int inCount = 0;
        int nearFlag = 0;
        float maxNz = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            float x = (i & 1) == 0 ? x0 : x1;
            float y = (i & 2) == 0 ? y0 : y1;
            float z = (i & 4) == 0 ? z0 : z1;
            float wx = m00 * x + m10 * y + m20 * z + m30;
            float wy = m01 * x + m11 * y + m21 * z + m31;
            float wz = m02 * x + m12 * y + m22 * z + m32;
            float ww = m03 * x + m13 * y + m23 * z + m33;
            cx[i] = wx;
            cy[i] = wy;
            cw[i] = ww;
            if (ww >= NEAR_W) {
                inCount++;
                float nz = wz / ww;
                if (nz > maxNz) maxNz = nz;
                if (nz > MAX_CLIPPED_Z) {
                    nearFlag = 16;
                }
            }
        }
        lastBoxMaxNz = maxNz;
        return inCount | nearFlag;
    }

    private int collectClippedPoints(boolean needClip) {
        int n = 0;
        double minU = Double.POSITIVE_INFINITY, maxU = Double.NEGATIVE_INFINITY;
        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            float w = cw[i];
            if (w >= NEAR_W) {
                double invW = 1.0 / w;
                double u = (cx[i] * invW + 1.0) * HALF_W;
                double v = (cy[i] * invW + 1.0) * HALF_H;
                px[n] = u; py[n] = v; n++;
                if (u < minU) minU = u;
                if (u > maxU) maxU = u;
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
            }
        }
        if (needClip) {
            n = appendEdgeClips(n);
            for (int i = 0; i < n; i++) {
                double u = px[i], v = py[i];
                if (u < minU) minU = u;
                if (u > maxU) maxU = u;
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
            }
        }
        if (maxU <= 0.0 || minU >= W || maxV <= 0.0 || minV >= H
            || (maxU - minU) < 2.0 || (maxV - minV) < 2.0) {
            return 0;
        }
        // Skip occluder boxes already completely behind closer occluders in zbuf.
        if (!needClip && hasZ && isRectOccluded((float) minU, (float) maxU, (float) minV, (float) maxV, lastBoxMaxNz)) {
            return 0;
        }
        return n;
    }

    private int appendEdgeClips(int n) {
        double invNear = 1.0 / NEAR_W;
        for (int e = 0; e < 12; e++) {
            int a = EDGE_A[e];
            int b = EDGE_B[e];
            float wa = cw[a];
            float wb = cw[b];
            if ((wa >= NEAR_W) == (wb >= NEAR_W)) {
                continue;
            }
            double t = (NEAR_W - wa) / (double) (wb - wa);
            double ix = cx[a] + (cx[b] - cx[a]) * t;
            double iy = cy[a] + (cy[b] - cy[a]) * t;
            px[n] = (ix * invNear + 1.0) * HALF_W;
            py[n] = (iy * invNear + 1.0) * HALF_H;
            n++;
        }
        return n;
    }

    /** Andrew's monotone chain 2D convex hull on {@code px/py[0..n-1]} (n <= 20). */
    private int buildConvexHull(int n) {
        sortPoints(n);
        int k = 0;
        for (int i = 0; i < n; i++) {
            double x = px[i], y = py[i];
            while (k >= 2 && cross(hx[k - 2], hy[k - 2], hx[k - 1], hy[k - 1], x, y) <= 0.0) {
                k--;
            }
            hx[k] = x;
            hy[k] = y;
            k++;
        }
        int lower = k + 1;
        for (int i = n - 2; i >= 0; i--) {
            double x = px[i], y = py[i];
            while (k >= lower && cross(hx[k - 2], hy[k - 2], hx[k - 1], hy[k - 1], x, y) <= 0.0) {
                k--;
            }
            hx[k] = x;
            hy[k] = y;
            k++;
        }
        return k - 1;
    }

    private void sortPoints(int n) {
        for (int i = 1; i < n; i++) {
            double x = px[i], y = py[i];
            int j = i - 1;
            while (j >= 0 && (px[j] > x || (px[j] == x && py[j] > y))) {
                px[j + 1] = px[j];
                py[j + 1] = py[j];
                j--;
            }
            px[j + 1] = x;
            py[j + 1] = y;
        }
    }

    private static double cross(double ox, double oy, double ax, double ay, double bx, double by) {
        return (ax - ox) * (by - oy) - (ay - oy) * (bx - ox);
    }

    private boolean fillHull(int hn, boolean anyClipped) {
        double minV = hy[0], maxV = hy[0];
        for (int i = 1; i < hn; i++) {
            double v = hy[i];
            if (v < minV) minV = v;
            if (v > maxV) maxV = v;
        }
        int iy0 = Math.max(0, (int) Math.ceil(minV + EDGE_EPS));
        int iy1 = Math.min(H - 1, (int) Math.floor(maxV - EDGE_EPS) - 1);
        if (iy0 > iy1) {
            return false;
        }
        if (!hasZ) {
            Arrays.fill(zbuf, 0.0f);
            hasZ = true;
        }
        boolean wrote = false;
        intersectScanline(hn, iy0);
        double l0 = scanOut[0], r0 = scanOut[1];
        for (int iy = iy0; iy <= iy1; iy++) {
            intersectScanline(hn, iy + 1);
            double l1 = scanOut[0], r1 = scanOut[1];
            double lo = Math.max(l0, l1);
            double hi = Math.min(r0, r1);
            if (hi - lo > 1.0) {
                int sx = Math.max(0, (int) Math.ceil(lo + EDGE_EPS));
                int ex = Math.min(W - 1, (int) Math.floor(hi - EDGE_EPS) - 1);
                if (sx <= ex) {
                    wrote |= fillSpan(iy, sx, ex, anyClipped);
                }
            }
            l0 = l1;
            r0 = r1;
        }
        return wrote;
    }

    private void intersectScanline(int hn, double y) {
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        int prev = hn - 1;
        for (int i = 0; i < hn; i++) {
            double x0 = hx[prev], y0 = hy[prev];
            double x1 = hx[i], y1 = hy[i];
            if (y0 == y) {
                if (x0 < lo) lo = x0;
                if (x0 > hi) hi = x0;
            } else if ((y0 < y && y1 > y) || (y0 > y && y1 < y)) {
                double x = x0 + (y - y0) * (x1 - x0) / (y1 - y0);
                if (x < lo) lo = x;
                if (x > hi) hi = x;
            }
            prev = i;
        }
        scanOut[0] = lo;
        scanOut[1] = hi;
    }

    private boolean fillSpanTwo(int iy, int sx, int ex) {
        double a0 = pA[0], a1 = pA[1];
        double z0 = pCMin[0] + pB[0] * iy + a0 * sx;
        double z1 = pCMin[1] + pB[1] * iy + a1 * sx;
        int row = iy << W_SHIFT;
        boolean wrote = false;
        for (int ix = sx; ix <= ex; ix++) {
            float z = (float) Math.min(z0, z1);
            int idx = row + ix;
            if (z > zbuf[idx]) {
                zbuf[idx] = z;
                wrote = true;
            }
            z0 += a0; z1 += a1;
        }
        return wrote;
    }

    private boolean fillSpan(int iy, int sx, int ex, boolean anyClipped) {
        if (!anyClipped) {
            if (planeCount == 1) return fillSpanOne(iy, sx, ex);
            if (planeCount == 2) return fillSpanTwo(iy, sx, ex);
        }
        double a0 = pA[0], a1 = pA[1], a2 = pA[2];
        double z0 = pCMin[0] + pB[0] * iy + a0 * sx;
        double z1 = pCMin[1] + pB[1] * iy + a1 * sx;
        double z2 = pCMin[2] + pB[2] * iy + a2 * sx;
        int row = iy << W_SHIFT;
        boolean wrote = false;
        if (!anyClipped) {
            for (int ix = sx; ix <= ex; ix++) {
                float z = (float) Math.min(z0, Math.min(z1, z2));
                int idx = row + ix;
                if (z > zbuf[idx]) {
                    zbuf[idx] = z;
                    wrote = true;
                }
                z0 += a0; z1 += a1; z2 += a2;
            }
            return wrote;
        }
        double s0 = pSpan[0], s1 = pSpan[1], s2 = pSpan[2];
        double maxClip = MAX_CLIPPED_Z * (1.0 - Z_REL_EPS) - Z_ABS_EPS;
        for (int ix = sx; ix <= ex; ix++) {
            double zMax = Math.min(z0 + s0, Math.min(z1 + s1, z2 + s2));
            if (zMax <= maxClip) {
                float z = (float) Math.min(z0, Math.min(z1, z2));
                int idx = row + ix;
                if (z > zbuf[idx]) {
                    zbuf[idx] = z;
                    wrote = true;
                }
            }
            z0 += a0; z1 += a1; z2 += a2;
        }
        return wrote;
    }

    private boolean fillSpanOne(int iy, int sx, int ex) {
        double a0 = pA[0];
        double z0 = pCMin[0] + pB[0] * iy + a0 * sx;
        int row = iy << W_SHIFT;
        boolean wrote = false;
        for (int ix = sx; ix <= ex; ix++) {
            float z = (float) z0;
            int idx = row + ix;
            if (z > zbuf[idx]) {
                zbuf[idx] = z;
                wrote = true;
            }
            z0 += a0;
        }
        return wrote;
    }

    /** Returns {@code true} when at least one occluder wrote into the depth buffer. */
    boolean hasOccluders() {
        return hasZ;
    }

    /**
     * Outer-conservative occlusion test for a camera-relative tight geometry AABB.
     * Returns {@code true} only when every screen-space cell overlapping the AABB is strictly
     * closer in {@link #zbuf} than the AABB's nearest corner.
     */
    boolean isOccluded(float x0, float y0, float z0, float x1, float y1, float z1) {
        if (!hasZ || minDistSqToEye(x0, y0, z0, x1, y1, z1) <= MIN_TEST_DIST_SQ) {
            return false;
        }
        float minU = Float.POSITIVE_INFINITY, maxU = Float.NEGATIVE_INFINITY;
        float minV = Float.POSITIVE_INFINITY, maxV = Float.NEGATIVE_INFINITY;
        float maxNz = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            float x = (i & 1) == 0 ? x0 : x1;
            float y = (i & 2) == 0 ? y0 : y1;
            float z = (i & 4) == 0 ? z0 : z1;
            float ww = m03 * x + m13 * y + m23 * z + m33;
            if (!(ww > TEST_NEAR_W) || !Float.isFinite(ww)) {
                return false;
            }
            float wz = m02 * x + m12 * y + m22 * z + m32;
            if (wz > ww) {
                return false;
            }
            float invW = 1.0f / ww;
            float u = ((m00 * x + m10 * y + m20 * z + m30) * invW + 1.0f) * HALF_W;
            float v = ((m01 * x + m11 * y + m21 * z + m31) * invW + 1.0f) * HALF_H;
            float nz = wz * invW;
            if (u < minU) minU = u;
            if (u > maxU) maxU = u;
            if (v < minV) minV = v;
            if (v > maxV) maxV = v;
            if (nz > maxNz) maxNz = nz;
        }
        return isRectOccluded(minU, maxU, minV, maxV, maxNz);
    }

    private float minDistSqToEye(float x0, float y0, float z0, float x1, float y1, float z1) {
        float ex = (float) eyeX, ey = (float) eyeY, ez = (float) eyeZ;
        float dx = ex < x0 ? x0 - ex : (ex > x1 ? ex - x1 : 0.0f);
        float dy = ey < y0 ? y0 - ey : (ey > y1 ? ey - y1 : 0.0f);
        float dz = ez < z0 ? z0 - ez : (ez > z1 ? ez - z1 : 0.0f);
        return dx * dx + dy * dy + dz * dz;
    }

    private boolean isRectOccluded(float minU, float maxU, float minV, float maxV, float maxNz) {
        if (maxU < 0.0f || minU >= W || maxV < 0.0f || minV >= H || !Float.isFinite(maxNz)) {
            return false;
        }
        float nearestZ = Math.max(0.0f, maxNz) * (1.0f + Z_REL_EPS) + Z_ABS_EPS;
        if (nearestZ >= 1.0f) {
            return false;
        }
        int ix0 = Math.max(0, (int) Math.floor(minU - EDGE_EPS));
        int ix1 = Math.min(W - 1, (int) Math.floor(maxU + EDGE_EPS));
        int iy0 = Math.max(0, (int) Math.floor(minV - EDGE_EPS));
        int iy1 = Math.min(H - 1, (int) Math.floor(maxV + EDGE_EPS));
        // Fast-reject on the 4 corners before scanning the interior.
        int r0 = iy0 << W_SHIFT;
        int r1 = iy1 << W_SHIFT;
        if (zbuf[r0 + ix0] <= nearestZ || zbuf[r0 + ix1] <= nearestZ
            || zbuf[r1 + ix0] <= nearestZ || zbuf[r1 + ix1] <= nearestZ) {
            return false;
        }
        for (int iy = iy0; iy <= iy1; iy++) {
            int row = iy << W_SHIFT;
            for (int ix = ix0; ix <= ix1; ix++) {
                if (zbuf[row + ix] <= nearestZ) {
                    return false;
                }
            }
        }
        return true;
    }
}
