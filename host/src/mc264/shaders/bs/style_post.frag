#version 450

// Optional HDR Stylized Post Pass (only dispatched when active):
// 1. Heat-haze shimmer (Mirage)
// 2. Fast single-pass circular 4-sector Kuwahara painterly filter (Sunlit Meadow, zero duplicate taps!)
// 3. 20-tap golden-angle Vogel-disk Bokeh DoF & Tilt-Shift (Diorama / Photo Mode)
// 4. 8-tap per-pixel camera motion blur (FX_MOTION_BLUR)
#include "bs_common.glsl"
#include "bs_noise.glsl"

layout(set = 0, binding = 1) uniform sampler2D u1; // srcHdr (linear, clamp)
layout(set = 0, binding = 2) uniform sampler2D u2; // mainDepth (nearest, clamp)
layout(set = 0, binding = 3) uniform sampler2D u3; // gbuf1 (nearest, clamp)
layout(set = 0, binding = 4) uniform sampler2D u4; // noiseTex (linear, repeat)

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outHdr;

float evalCocPx(vec2 uv, float rawD, float tiltShift, bool useDof, float focusDist, float aperture, float resY) {
    float scale = resY / 1080.0;
    float coc = 0.0;
    if (tiltShift > 0.01) {
        float band = abs(uv.y - 0.48);
        float ts = smoothstep(0.11, 0.46, band);
        coc = max(coc, ts * ts * tiltShift * 13.5 * scale);
    }
    if (useDof && aperture > 0.005) {
        float z = (rawD <= 1e-6) ? 400.0 : linearizeDepth(rawD);
        float rel = abs(z - focusDist) / max(z, 0.35);
        float dCoc = clamp(rel * aperture * 22.0, 0.0, 16.0) * scale;
        dCoc *= smoothstep(0.04, 0.18, rel);
        coc = max(coc, dCoc);
    }
    return coc;
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec2 res = max(bs.viewport.xy, vec2(1.0));
    vec2 texel = 1.0 / res;
    float timeSec = bsTime();
    float p32 = bs.projMat[3][2];
    float p22 = bs.projMat[2][2];

    float rawDepth = textureLod(u2, uv, 0.0).r;
    bool isSky = rawDepth <= 1e-6;
    float linZ = isSky ? 1e5 : clamp(p32 / max(rawDepth + p22, 1e-7), 0.01, 1e5);

    // 1. Heat-haze shimmer (Mirage): rising animated depth-weighted UV distortion.
    float haze = spHeatHaze();
    vec2 workUv = uv;
    if (haze > 0.01) {
        float distMask = isSky ? 0.65 : smoothstep(10.0, 48.0, linZ);
        float horizMask = 0.35 + 0.65 * (1.0 - smoothstep(0.0, 0.42, abs(uv.y - 0.46)));
        vec2 nUv = uv * vec2(5.5, 9.0) + vec2(0.0, -timeSec * 0.42);
        vec2 n0 = textureLod(u4, nUv, 0.0).rg - 0.5;
        vec2 n1 = textureLod(u4, nUv * 2.1 + vec2(timeSec * 0.12, -timeSec * 0.65), 0.0).rg - 0.5;
        vec2 off = (n0 * 0.65 + n1 * 0.35) * vec2(0.0038, 0.0025) * (haze * distMask * horizMask);
        vec2 cand = clamp(uv + off, vec2(0.001), vec2(0.999));
        float cd = textureLod(u2, cand, 0.0).r;
        float cz = (cd <= 1e-6) ? 1e5 : (p32 / max(cd + p22, 1e-7));
        if (cz >= linZ * 0.80 || isSky) workUv = cand;
    }

    vec3 col = sanitizeHdr(textureLod(u1, workUv, 0.0).rgb, 64.0);

    // 2. Fast single-pass 4-sector circular Kuwahara painterly filter (Sunlit Meadow).
    //    Visits each tap ONCE (21 taps at r=2 instead of 64x3=192!), scalar luma variance,
    //    zero exp/pow/gbuf1 fetches inside the loop!
    float kuwR = spKuwaharaRadius();
    if (kuwR > 0.5 && !isSky) {
        int rReq = clamp(int(floor(kuwR + 0.5)), 1, 3);
        int r = min(rReq, 2);
        // Bilinear stride widens r=3 smoothly without jumping from 21 to 49 taps!
        vec2 stride = texel * ((rReq >= 3) ? 1.38 : 1.05);

        float layerMask = textureLod(u3, workUv, 0.0).a;
        float paintAmt = (layerMask > 0.85) ? 0.88 : mix(0.56, 0.82, smoothstep(4.0, 28.0, linZ));
        paintAmt *= (1.0 - smoothstep(140.0, 260.0, linZ) * 0.4);

        float depthTol = max(linZ * 0.09, 0.22);
        float invTol = 1.0 / depthTol;

        vec3 mRgb[4] = vec3[4](vec3(0.0), vec3(0.0), vec3(0.0), vec3(0.0));
        float mL1[4] = float[4](0.0, 0.0, 0.0, 0.0);
        float mL2[4] = float[4](0.0, 0.0, 0.0, 0.0);
        float ws[4]  = float[4](0.0, 0.0, 0.0, 0.0);

        for (int j = -r; j <= r; j++) {
            for (int i = -r; i <= r; i++) {
                // Skip 4 extreme corners for a rounder, less blocky brushstroke (21 taps at r=2).
                if (r == 2 && abs(i) == 2 && abs(j) == 2) continue;

                vec3 sc;
                float w = 1.0;
                if (i == 0 && j == 0) {
                    sc = min(col, vec3(16.0));
                } else {
                    vec2 suv = clamp(workUv + vec2(float(i), float(j)) * stride, vec2(0.0), vec2(1.0));
                    float sd = textureLod(u2, suv, 0.0).r;
                    if (sd <= 1e-6) continue;
                    float sz = p32 / max(sd + p22, 1e-7);
                    w = clamp(1.0 - abs(sz - linZ) * invTol, 0.0, 1.0);
                    if (w <= 0.02) continue;
                    sc = min(max(textureLod(u1, suv, 0.0).rgb, vec3(0.0)), vec3(16.0));
                }

                // Fast compressed scalar luma for variance (no pow/srgb!).
                float rawL = bsLuma(sc);
                float lum = rawL / (1.0 + rawL);
                vec3 wSc = sc * w;
                float wL = lum * w;
                float wL2 = lum * lum * w;

                // Accumulate into every overlapping quadrant (axis samples shared with zero re-fetch!).
                if (i <= 0 && j <= 0) { mRgb[0] += wSc; mL1[0] += wL; mL2[0] += wL2; ws[0] += w; }
                if (i >= 0 && j <= 0) { mRgb[1] += wSc; mL1[1] += wL; mL2[1] += wL2; ws[1] += w; }
                if (i <= 0 && j >= 0) { mRgb[2] += wSc; mL1[2] += wL; mL2[2] += wL2; ws[2] += w; }
                if (i >= 0 && j >= 0) { mRgb[3] += wSc; mL1[3] += wL; mL2[3] += wL2; ws[3] += w; }
            }
        }

        vec3 bestMean = col;
        float bestVar = 1e9;
        vec3 softSum = vec3(0.0);
        float softW = 0.0;
        for (int q = 0; q < 4; q++) {
            if (ws[q] > 0.25) {
                float invW = 1.0 / ws[q];
                vec3 mean = mRgb[q] * invW;
                float mu = mL1[q] * invW;
                float v = max(mL2[q] * invW - mu * mu, 0.0);
                float vs = v * 280.0;
                float qw = 1.0 / (1.0 + vs * vs);
                softSum += mean * qw;
                softW += qw;
                if (v < bestVar) {
                    bestVar = v;
                    bestMean = mean;
                }
            }
        }
        if (softW > 1e-4) {
            vec3 kRgb = mix(bestMean, softSum / softW, 0.50);
            col = mix(col, kRgb, paintAmt);
        }
    }

    // 3. Golden-angle 20-tap Vogel-disk Bokeh DoF & Tilt-Shift.
    float tiltShift = spDofTiltShift();
    bool useDof = bsHasFlag(BSV2_FLAG_FX_DOF);
    float aperture = spDofAperture();
    float focusDist = spDofFocusDist();
    if (tiltShift > 0.01 || (useDof && aperture > 0.005)) {
        float centerCoc = evalCocPx(workUv, rawDepth, tiltShift, useDof, focusDist, aperture, res.y);
        if (centerCoc > 0.45) {
            float phi = ignTemporal(gl_FragCoord.xy, bs.camBlockPos.w) * BS_TWO_PI;
            // Gentle highlight boost on tilt-shift so Diorama sunlit leaves & clouds never clip white!
            float hiGain = (tiltShift > 0.01) ? 0.12 : 0.36;
            float cHi = 1.0 + min(bsLuma(col), 4.0) * hiGain;
            vec3 acc = col * cHi;
            float wSum = cHi;
            const int TAPS = 20;
            for (int i = 0; i < TAPS; i++) {
                vec2 d = vogelDisk(i, TAPS, phi);
                vec2 suv = clamp(workUv + d * (centerCoc * texel), vec2(0.001), vec2(0.999));
                float sd = textureLod(u2, suv, 0.0).r;
                float sCoc = evalCocPx(suv, sd, tiltShift, useDof, focusDist, aperture, res.y);
                float sz = (sd <= 1e-6) ? 1e5 : (p32 / max(sd + p22, 1e-7));
                float tapR = length(d) * centerCoc;
                float w = (sz < linZ - 0.15 && tiltShift <= 0.01)
                    ? smoothstep(tapR - 1.0, tapR + 1.0, sCoc)
                    : smoothstep(0.0, 1.0, min(sCoc, centerCoc) + 0.5);
                if (w > 0.005) {
                    vec3 sc = sanitizeHdr(textureLod(u1, suv, 0.0).rgb, 16.0);
                    float hi = 1.0 + min(bsLuma(sc), 4.0) * hiGain;
                    acc += sc * (w * hi);
                    wSum += w * hi;
                }
            }
            col = acc / max(wSum, 1e-4);
        }
    }

    // 4. Per-pixel camera motion blur (8-tap, clamped radius, skipped on sky/tiny motion).
    if (bsHasFlag(BSV2_FLAG_FX_MOTION_BLUR) && !isSky && bs.ctrl.w == 1u) {
        vec3 worldRel = reconstructWorldRel(workUv, rawDepth);
        vec4 curC = bs.unjitteredViewProj * vec4(worldRel, 1.0);
        vec3 rp = reprojectPrevUv(worldRel);
        if (curC.w > 1e-3 && rp.z > 0.5) {
            vec2 curU = (curC.xy / curC.w) * 0.5 + 0.5;
            vec2 vel = (curU - rp.xy) * 0.48;
            float velPx = length(vel * res);
            if (velPx > 1.2) {
                float maxPx = 22.0 * (res.y / 1080.0);
                if (velPx > maxPx) vel *= (maxPx / velPx);
                float jit = ignTemporal(gl_FragCoord.xy, bs.camBlockPos.w) - 0.5;
                vec3 acc = col;
                float wSum = 1.0;
                for (int i = 0; i < 8; i++) {
                    float t = ((float(i) + 0.5 + jit * 0.5) / 8.0) - 0.5;
                    vec2 suv = clamp(workUv + vel * t, vec2(0.001), vec2(0.999));
                    float sd = textureLod(u2, suv, 0.0).r;
                    if (sd <= 1e-6) continue;
                    float sz = p32 / max(sd + p22, 1e-7);
                    float w = (sz >= linZ * 0.75) ? 1.0 : 0.2;
                    acc += sanitizeHdr(textureLod(u1, suv, 0.0).rgb, 32.0) * w;
                    wSum += w;
                }
                col = acc / wSum;
            }
        }
    }

    outHdr = vec4(sanitizeHdr(col, 64.0), 1.0);
}