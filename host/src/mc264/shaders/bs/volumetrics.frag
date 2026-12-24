#version 450

// Half-resolution Volumetric Clouds (4 distinct modes) + Volumetric Fog & God Rays.
// Calibrated to BloodstreamNoise.java (noiseTex.r = period-4 Perlin fBm normalized to [0, 1],
// noiseTex.g = period-6 inverted Worley F1, noiseTex.b = period-16/32/64 detail).
// MRT0: cloudTex[curr]  RGBA16_FLOAT (rgb = premultiplied in-scatter HDR, a = transmittance)
// MRT1: volFogTex[curr] RGBA16_FLOAT (rgb = premultiplied in-scatter HDR, a = transmittance)
#include "bs_common.glsl"
#include "bs_noise.glsl"
#include "bs_atmosphere.glsl"
#include "bs_shadow.glsl"

layout(set = 0, binding = 1) uniform sampler2D u1; // opaqueDepth (nearest, clamp)
layout(set = 0, binding = 2) uniform sampler2D u2; // skyLut (linear, clamp)
layout(set = 0, binding = 3) uniform sampler2D u3; // shadowAtlas (nearest, clamp)
layout(set = 0, binding = 4) uniform sampler2D u4; // noiseTex (linear, repeat)
layout(set = 0, binding = 5) uniform sampler2D u5; // voxelLightTex (linear, clamp)
layout(set = 0, binding = 6) uniform sampler2D u6; // cloudTex[prev] (linear, clamp)
layout(set = 0, binding = 7) uniform sampler2D u7; // volFogTex[prev] (linear, clamp)
layout(set = 0, binding = 8) uniform sampler2D u8; // giDepth[prev] (nearest, clamp)

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outCloud;
layout(location = 1) out vec4 outVolFog;

float intersectShellM(float rObs, vec3 dir, float rShell) {
    float b = rObs * dir.y;
    float c = rObs * rObs - rShell * rShell;
    float disc = b * b - c;
    if (disc < 0.0) return -1.0;
    float s = sqrt(disc);
    float t0 = -b - s;
    float t1 = -b + s;
    return (t0 > 0.0) ? t0 : ((t1 > 0.0) ? t1 : -1.0);
}

// BloodstreamNoise.R is normalized symmetrically around 0.5 to full [0, 1].
float stretchPerlin(float r) {
    return clamp((r - 0.06) * (1.0 / 0.88), 0.0, 1.0);
}

// ============================================================================
// Mode 1: 3D Blocky Voxel Clouds (Amanatides-Woo DDA, wide stepped clusters!)
// ============================================================================
float sampleBlockyCell(vec2 cell) {
    // Slightly anisotropic UV creates longer, wider, iconic floating Minecraft cloud slabs!
    float n0 = textureLod(u4, (cell + 0.5) * vec2(0.0115, 0.0205), 0.0).r;
    float n1 = textureLod(u4, (cell + 0.5) * vec2(0.024, 0.032) + vec2(0.41, 0.73), 0.0).r;
    return clamp(n0 * 0.68 + n1 * 0.32, 0.0, 1.0);
}

vec4 renderBlockyClouds(
    vec3 origin,
    vec3 dir,
    vec3 lightDir,
    vec3 lightCol,
    vec3 skyZen,
    vec3 skyHor,
    float coverage,
    float density,
    float heightScale,
    float lowSun,
    float timeSec
) {
    float baseH = 225.0 * mix(0.88, 1.18, clamp(heightScale - 0.5, 0.0, 1.0));
    float thick = 24.0 * clamp(heightScale, 0.65, 1.45);
    float vBot = baseH;
    float vTop = baseH + thick;
    const float CELL_XZ = 32.0;

    float camY = clamp(origin.y, -64.0, 600.0);
    float tEnter = 0.0;
    float tExit = 0.0;
    vec3 faceN = vec3(0.0, -1.0, 0.0);

    if (camY < vBot) {
        if (dir.y <= 0.022) return vec4(0.0, 0.0, 0.0, 1.0);
        tEnter = (vBot - camY) / dir.y;
        tExit = (vTop - camY) / dir.y;
        faceN = vec3(0.0, -1.0, 0.0);
    } else if (camY > vTop) {
        if (dir.y >= -0.022) return vec4(0.0, 0.0, 0.0, 1.0);
        tEnter = (vTop - camY) / dir.y;
        tExit = (vBot - camY) / dir.y;
        faceN = vec3(0.0, 1.0, 0.0);
    } else {
        tEnter = 0.0;
        tExit = (dir.y >= 0.0)
            ? (vTop - camY) / max(dir.y, 0.022)
            : (vBot - camY) / min(dir.y, -0.022);
        faceN = -dir;
    }

    if (tExit <= tEnter + 0.1 || tEnter > 3200.0) return vec4(0.0, 0.0, 0.0, 1.0);
    tExit = min(tExit, tEnter + 920.0);

    // Calibrated for full [0,1] noiseTex.r: Aetherblock (cov~0.60) -> ~44%, Flashline (cov~0.40) -> ~24%!
    float thresh = clamp(0.84 - coverage * 0.54, 0.30, 0.74);
    vec2 wind = vec2(timeSec * 2.7, timeSec * 0.95);
    vec2 gStart = (origin.xz + dir.xz * tEnter + wind) / CELL_XZ;
    vec2 gVel = dir.xz / CELL_XZ;

    ivec2 cell = ivec2(floor(gStart));
    int stepX = (gVel.x >= 0.0) ? 1 : -1;
    int stepZ = (gVel.y >= 0.0) ? 1 : -1;
    float invVx = (abs(gVel.x) > 1e-5) ? abs(1.0 / gVel.x) : 1e6;
    float invVz = (abs(gVel.y) > 1e-5) ? abs(1.0 / gVel.y) : 1e6;
    float nextX = (gVel.x >= 0.0) ? (float(cell.x + 1) - gStart.x) : (gStart.x - float(cell.x));
    float nextZ = (gVel.y >= 0.0) ? (float(cell.y + 1) - gStart.y) : (gStart.y - float(cell.y));
    float tMaxX = tEnter + nextX * invVx;
    float tMaxZ = tEnter + nextZ * invVz;

    vec2 sunStep = safeNormalize2(lightDir.xz, vec2(1.0, 0.0));
    float cosTheta = dot(dir, lightDir);
    float silver = min(phaseDualHG(cosTheta, 0.76, -0.25, 0.78) * 3.0, 1.9);
    vec3 warmSun = lightCol * mix(vec3(1.02, 1.0, 0.96), vec3(1.18, 0.96, 0.76), lowSun);
    float skyL = max(bsLuma(skyHor), 0.03);
    vec3 coolBelly = mix(skyHor * vec3(0.68, 0.76, 0.98), vec3(0.56, 0.62, 0.96) * skyL * 1.15, 0.45);
    vec3 brightTop = skyZen * 0.65 + skyHor * 0.52;

    float tCur = tEnter;
    float trans = 1.0;
    vec3 accum = vec3(0.0);
    int maxDda = clamp(int(floor(bs.quality1.x * 1.6 + 10.0)), 16, 32);

    for (int i = 0; i < maxDda; i++) {
        if (tCur >= tExit || trans < 0.018) break;
        float tNext = min(min(tMaxX, tMaxZ), tExit);
        vec2 c2 = vec2(cell);
        float val = sampleBlockyCell(c2);

        if (val > thresh) {
            // 2-tier stepped blocky formations: thicker puffy core cells!
            float fill = clamp((val - thresh) / max(1.0 - thresh, 0.16), 0.0, 1.0);
            float cBot = vBot + (fill > 0.36 ? 0.0 : thick * 0.22);
            float cTop = vBot + (fill > 0.44 ? thick : thick * 0.66);

            float s0 = tCur;
            float s1 = tNext;
            vec3 hitN = faceN;
            if (abs(dir.y) > 1e-4) {
                float ty0 = (cBot - camY) / dir.y;
                float ty1 = (cTop - camY) / dir.y;
                float tyMin = min(ty0, ty1);
                float tyMax = max(ty0, ty1);
                if (tyMin > s0) {
                    s0 = tyMin;
                    hitN = (dir.y > 0.0) ? vec3(0.0, -1.0, 0.0) : vec3(0.0, 1.0, 0.0);
                }
                s1 = min(s1, tyMax);
            } else {
                float yA = camY + dir.y * tCur;
                if (yA < cBot || yA > cTop) s1 = s0;
            }

            float segLen = s1 - s0;
            if (segLen > 0.05) {
                float hFrac = clamp(((camY + dir.y * 0.5 * (s0 + s1)) - vBot) / thick, 0.0, 1.0);
                vec2 localXz = fract((origin.xz + dir.xz * s0 + wind) / CELL_XZ);
                float edgeDist = min(min(localXz.x, 1.0 - localXz.x), min(localXz.y, 1.0 - localXz.y));
                float bevel = smoothstep(0.0, 0.10, edgeDist);

                float occ1 = step(thresh, sampleBlockyCell(floor(c2 + sunStep * 1.1 + 0.5)));
                float occ2 = step(thresh, sampleBlockyCell(floor(c2 + sunStep * 2.2 + 0.5)));
                float sunOcc = occ1 * 0.58 + occ2 * 0.28;

                float isSide = 1.0 - step(0.5, abs(hitN.y));
                float nDotL = max(dot(hitN, lightDir), 0.0);
                float direct = (isSide > 0.5)
                    ? (0.20 + 0.96 * nDotL * (1.0 - 0.62 * sunOcc))
                    : ((hitN.y > 0.0) ? 1.12 : (0.18 + 0.24 * max(lightDir.y, 0.0) * (1.0 - 0.58 * sunOcc)));
                // Warm sunlit bevel rim + top-to-bottom shading gradient!
                direct *= mix(0.62, 1.14, hFrac) * mix(1.18, 0.94, bevel);

                vec3 amb = mix(coolBelly, brightTop, smoothstep(0.0, 0.85, hFrac));
                amb *= (1.0 - 0.18 * fill * (1.0 - hFrac));
                vec3 rim = warmSun * (silver * exp(-segLen * 0.10) * (1.0 - 0.42 * sunOcc) * 0.24);

                vec3 rad = amb * 0.88 + warmSun * (direct * 0.34) + rim;
                float ext = 0.22 * clamp(density, 0.45, 1.6);
                float stepT = exp(-segLen * ext);
                accum += trans * rad * (1.0 - stepT);
                trans *= stepT;
            }
        }

        tCur = tNext;
        if (tMaxX < tMaxZ) {
            tMaxX += invVx;
            cell.x += stepX;
            faceN = vec3(-float(stepX), 0.0, 0.0);
        } else {
            tMaxZ += invVz;
            cell.y += stepZ;
            faceN = vec3(0.0, 0.0, -float(stepZ));
        }
    }

    float fade = (1.0 - smoothstep(1400.0, 3100.0, tEnter)) * smoothstep(0.022, 0.14, abs(dir.y));
    float aer = smoothstep(700.0, 2800.0, tEnter) * 0.48;
    accum = mix(accum, skyHor * (1.0 - trans), aer);
    return vec4(accum * fade, mix(1.0, trans, fade));
}

// ============================================================================
// Modes 2, 3, 4: Wide, Sculpted Spherical-Shell Clouds (Nubis / Painterly / Storm)
// ============================================================================
// Note: noiseTex.r has period 4 per [0,1] UV tile!
// So baseUv = p.xz * 0.00018 -> 1 tile = 5555 m -> 1 cloud wavelength = ~1390 m
// (individual cumulus 450-1100 m wide vs 150-195 m tall = 3-6x wider than tall!).
float evalCloudDensity(vec3 p, float hFrac, float coverage, int mode, int styleMode, float timeSec, bool withDetail) {
    if (hFrac <= 0.001 || hFrac >= 0.999) return 0.0;

    vec2 wind = vec2(timeSec * 4.8, timeSec * 1.7);

    if (mode == CLOUD_STORM && styleMode == STYLE_SUMI_E) {
        // Crisp horizontal stylized ukiyo-e kasumi floating cloud ribbons!
        vec2 uv = (p.xz + wind * 0.55) * vec2(0.000095, 0.00036);
        float n = stretchPerlin(textureLod(u4, uv, 0.0).r);
        float band = smoothstep(0.08, 0.35, hFrac) * (1.0 - smoothstep(0.62, 0.92, hFrac));
        float th = clamp(0.76 - coverage * 0.52, 0.28, 0.72);
        return smoothstep(th, th + 0.08, n) * band;
    }

    if (mode == CLOUD_STORM && styleMode == STYLE_MIRAGE) {
        // Delicate wispy wind-streaked horizontal desert dust veils.
        vec2 uv = (p.xz + wind * 1.3) * vec2(0.00011, 0.00028);
        float n = stretchPerlin(textureLod(u4, uv, 0.0).r);
        float prof = smoothstep(0.05, 0.38, hFrac) * (1.0 - smoothstep(0.58, 0.95, hFrac));
        return smoothstep(0.52, 0.86, n) * prof * 0.45;
    }

    if (mode == CLOUD_STORM) {
        // Wide dramatic horizontal layered stratus/storm deck (zero vertical streaks!).
        vec2 uv = (p.xz + wind * 0.8) * vec2(0.00013, 0.00020) + hFrac * vec2(0.028, -0.018);
        vec2 n0 = textureLod(u4, uv, 0.0).rg;
        float macro = stretchPerlin(n0.x);
        float prof = smoothstep(0.0, 0.20, hFrac) * (1.0 - smoothstep(0.55, 1.0, hFrac));
        float th = clamp(0.78 - coverage * 0.54, 0.22, 0.70);
        float shape = smoothstep(th, th + 0.22, macro * 0.74 + n0.y * 0.26) * prof;
        if (withDetail && shape > 0.01) {
            float det = textureLod(u4, uv * 4.2 + hFrac * vec2(0.14, -0.09), 0.0).b;
            shape = clamp(shape - (1.0 - det) * 0.24 * (1.0 - shape * 0.65), 0.0, 1.0);
        }
        return shape;
    }

    if (mode == CLOUD_PAINTERLY) {
        // Wide, iconic, billowing rounded Studio Ghibli cumulus banks!
        vec2 uv = (p.xz + wind * 0.75) * 0.00015;
        vec2 n0 = textureLod(u4, uv, 0.0).rg;
        float macro = stretchPerlin(n0.x);
        // Flat bottom, sculpted rounded dome top!
        float domeH = clamp(0.32 + macro * 0.76, 0.22, 0.98);
        float prof = smoothstep(0.0, 0.14, hFrac) * (1.0 - smoothstep(domeH * 0.28, domeH, hFrac));
        if (prof <= 0.005) return 0.0;
        float th = clamp(0.82 - coverage * 0.52, 0.26, 0.76);
        float base = macro * 0.68 + n0.y * 0.32;
        if (!withDetail) {
            return smoothstep(th, th + 0.16, base * (0.38 + 0.62 * prof)) * smoothstep(0.0, 0.10, prof);
        }
        // Exact upper-bound early-out: skip puff fetch if even puff == 1.0 cannot cross th!
        float pScale = 0.36 + 0.64 * prof;
        if ((base * 0.68 + 0.32) * pScale <= th) return 0.0;
        // 3D-offset cauliflower billows (puffy rounded edges, crisp yet soft!).
        float puff = textureLod(u4, uv * 2.8 + hFrac * vec2(0.09, -0.06), 0.0).g;
        float field = (base * 0.68 + puff * 0.32) * pScale;
        return smoothstep(th, th + 0.13, field) * smoothstep(0.0, 0.10, prof);
    }

    // CLOUD_NUBIS (2): crisp, sculpted, multi-scale cauliflower cumulus (zero extra texture taps!).
    vec2 uv = (p.xz + wind) * 0.00020;
    vec2 n0 = textureLod(u4, uv, 0.0).rg;
    float macro = stretchPerlin(n0.x);
    float topH = mix(0.38, 0.99, macro);
    float prof = smoothstep(0.0, 0.12, hFrac) * (1.0 - smoothstep(topH * 0.32, topH, hFrac));
    if (prof <= 0.005) return 0.0;

    // Slightly lower base threshold compensates for stronger cauliflower edge erosion (~40% sky cover).
    float th = clamp(0.80 - coverage * 0.56, 0.22, 0.75);
    float base = macro * 0.62 + n0.y * 0.38;
    float profScale = 0.34 + 0.66 * prof;
    if (!withDetail) {
        // Fast 1-tap coarse density for sun-march self-shadowing!
        return clamp((base * profScale - th) * 4.8, 0.0, 1.0) * smoothstep(0.0, 0.08, prof);
    }

    // Exact upper-bound early-out: skip billow fetch if even billow == 1.0 cannot cross th!
    if ((base * 0.56 + 0.44) * profScale <= th) return 0.0;

    // Stronger 3D-offset Worley cauliflower lobes break up smooth oval blobs.
    vec2 bUv = uv * 3.5 + hFrac * vec2(0.14, -0.095);
    float billow = textureLod(u4, bUv, 0.0).g;
    float rawField = (base * 0.56 + billow * 0.44) * profScale;
    float shape = smoothstep(th, th + 0.16, rawField);
    if (shape <= 0.004) return 0.0;

    // Read BOTH .g (Worley) and .b (Perlin-Worley) from ONE fetch for 2 crisp erosion scales!
    vec2 dUv = (p.xz + wind * 1.35) * 0.00155 + hFrac * vec2(0.24, -0.16);
    vec2 detGb = textureLod(u4, dUv, 0.0).gb;
    float det = detGb.x * 0.42 + detGb.y * 0.58;
    float erode = mix(1.0 - det, 1.0 - det * 0.85, hFrac) * 0.52;
    float remapped = clamp((shape - erode) / max(1.0 - erode, 0.25), 0.0, 1.0);
    return smoothstep(0.0, 0.46, remapped) * smoothstep(0.0, 0.07, prof);
}

vec4 renderVolumetricClouds(
    vec3 origin,
    vec3 dir,
    vec3 lightDir,
    vec3 lightCol,
    vec3 skyZen,
    vec3 skyHor,
    float coverage,
    float density,
    float heightScale,
    float lowSun,
    int mode,
    int styleMode,
    float jitter,
    float timeSec
) {
    const float R_PLANET = 65000.0;
    float hClamped = clamp(heightScale, 0.70, 1.28);
    float botAlt = (mode == CLOUD_STORM) ? 310.0 : ((mode == CLOUD_PAINTERLY) ? 330.0 : 350.0);
    float thick = (mode == CLOUD_STORM)
        ? ((styleMode == STYLE_SUMI_E) ? 62.0 : 115.0)
        : ((mode == CLOUD_PAINTERLY) ? 190.0 * hClamped : 160.0 * hClamped);
    float topAlt = botAlt + thick;

    float camAlt = clamp(origin.y, -64.0, 1200.0);
    if (camAlt < botAlt && dir.y <= 0.018) return vec4(0.0, 0.0, 0.0, 1.0);

    float rObs = R_PLANET + camAlt;
    float rBot = R_PLANET + botAlt;
    float rTop = R_PLANET + topAlt;

    float t0 = 0.0;
    float t1 = 0.0;
    if (camAlt < botAlt) {
        t0 = intersectShellM(rObs, dir, rBot);
        t1 = intersectShellM(rObs, dir, rTop);
    } else if (camAlt < topAlt) {
        t0 = 0.0;
        t1 = (dir.y < -0.05) ? intersectShellM(rObs, dir, rBot) : intersectShellM(rObs, dir, rTop);
    } else {
        if (dir.y >= -0.018) return vec4(0.0, 0.0, 0.0, 1.0);
        t0 = intersectShellM(rObs, dir, rTop);
        t1 = intersectShellM(rObs, dir, rBot);
    }

    if (t0 < 0.0 || t1 <= t0 + 1.0 || t0 > 8500.0) return vec4(0.0, 0.0, 0.0, 1.0);
    t1 = min(t1, t0 + 1850.0);

    int steps = clamp(int(floor(bs.quality1.x + 0.5)), 6, 24);
    // Keep Borealis wispy so the aurora & stars dominate the night sky!
    float densMul = clamp(density, 0.20, 1.8);
    bool isNubisRich = (mode == CLOUD_NUBIS) && (styleMode != STYLE_BOREALIS);
    if (styleMode == STYLE_BOREALIS) densMul *= 0.30;

    float dt = (t1 - t0) / float(steps);
    float cosTheta = dot(dir, lightDir);
    float extScale = ((mode == CLOUD_PAINTERLY) ? 0.046 : ((mode == CLOUD_STORM) ? 0.038 : 0.072)) * densMul;
    float extDtLog2 = -extScale * dt * BS_LOG2E;

    // Precompute 3-octave Wrenninge phase weights outside the march loop!
    float ph0 = phaseDualHG(cosTheta, isNubisRich ? 0.82 : 0.78, isNubisRich ? -0.30 : -0.28, isNubisRich ? 0.76 : 0.72);
    float ph1 = phaseDualHG(cosTheta, 0.43, -0.15, 0.72) * (isNubisRich ? 0.46 : 0.52);
    float ph2 = phaseDualHG(cosTheta, 0.24, -0.08, 0.72) * (isNubisRich ? 0.20 : 0.27);
    float backMask = clamp((isNubisRich ? 0.65 : 0.50) - 0.5 * cosTheta, 0.0, 1.0) * (isNubisRich ? 0.78 : 0.60);

    // Rich warm-ivory/golden sunlit tops + sculpted cool slate-blue/periwinkle undersides!
    float skyL = max(bsLuma(skyHor), 0.025);
    vec3 sunCloudCol = lightCol * mix(vec3(1.04, 1.0, 0.94), isNubisRich ? vec3(1.28, 0.92, 0.66) : vec3(1.22, 0.94, 0.72), lowSun);
    vec3 ambBot = isNubisRich
        ? mix(skyZen * vec3(0.42, 0.52, 0.88), vec3(0.24, 0.32, 0.64) * skyL, 0.55) * 0.78
        : mix(skyHor * vec3(0.56, 0.64, 0.88), vec3(0.46, 0.50, 0.78) * skyL * 1.15, 0.48);
    vec3 ambTop = isNubisRich ? (skyZen * 0.52 + skyHor * 0.56) : (skyZen * 0.58 + skyHor * 0.55);

    if (mode == CLOUD_PAINTERLY) {
        // Dreamy cerulean-lavender shaded bellies + creamy warm-ivory tops!
        ambBot = mix(ambBot, vec3(0.44, 0.50, 0.96) * skyL * 1.08, 0.65);
        ambTop = mix(ambTop, vec3(0.96, 0.92, 0.88) * skyL * 1.12, 0.35);
        sunCloudCol *= vec3(1.06, 1.00, 0.88);
    } else if (mode == CLOUD_STORM && styleMode == STYLE_SUMI_E) {
        ambBot = vec3(0.62, 0.62, 0.58) * skyL;
        ambTop = vec3(1.04, 0.96, 0.80) * skyL * 1.18;
    } else if (mode == CLOUD_STORM && styleMode == STYLE_ASHEN_HOLLOW) {
        ambBot = vec3(0.075, 0.014, 0.020) * max(skyL * 2.0, 0.22);
        ambTop = vec3(0.36, 0.042, 0.038) * max(skyL * 2.0, 0.26);
    } else if (mode == CLOUD_STORM && styleMode == STYLE_NEON_RAIN) {
        ambBot = vec3(0.08, 0.16, 0.24) * max(skyL * 2.0, 0.35);
        ambTop = vec3(0.22, 0.14, 0.28) * max(skyL * 2.0, 0.40);
    } else if (mode == CLOUD_STORM) {
        ambBot *= 0.48;
        ambTop *= 0.70;
    }

    // Clamp sun-march vertical component slightly so grazing sunset rays exit the slab fast!
    vec3 marchL = safeNormalize(vec3(lightDir.x, max(lightDir.y, 0.16), lightDir.z), vec3(0.0, 1.0, 0.0));
    float trans = 1.0;
    vec3 accum = vec3(0.0);
    float sStep = thick * 0.22;

    for (int i = 0; i < steps; i++) {
        if (trans < 0.015) break;
        float t = t0 + (float(i) + jitter) * dt;
        vec3 p = origin + dir * t;
        vec3 pShell = vec3(dir.x * t, rObs + dir.y * t, dir.z * t);
        float hFrac = clamp((length(pShell) - rBot) / thick, 0.0, 1.0);

        float d = evalCloudDensity(p, hFrac, coverage, mode, styleMode, timeSec, true);
        if (d > 0.005) {
            // Fast 3-step 1-tap sun-march self-shadowing (with early-out at high optical depth!).
            float sunTau = 0.0;
            for (int j = 0; j < 3; j++) {
                float st = (float(j) + 0.5) * sStep * (1.0 + float(j) * 0.55);
                vec3 spShell = pShell + marchL * st;
                float sh = (length(spShell) - rBot) / thick;
                if (sh >= 0.99) break;
                sunTau += evalCloudDensity(p + marchL * st, sh, coverage, mode, styleMode, timeSec, false) * sStep * extScale;
                if (sunTau > 4.2) break;
            }

            if (isNubisRich) {
                // Sculpted 3D optical-depth contrast between sunlit crowns and self-shadowed bellies.
                sunTau = sunTau * 1.35 + (1.0 - hFrac) * d * 0.95;
            }
            float tauL2 = -sunTau * BS_LOG2E;
            float msEnergy = exp2(tauL2) * ph0 + exp2(tauL2 * 0.46) * ph1 + exp2(tauL2 * 0.21) * ph2;
            float powder = isNubisRich
                ? mix(1.0, 0.32 + 1.25 * (1.0 - exp2(d * extDtLog2 * 2.8)), backMask)
                : mix(1.0, 1.0 - exp2(d * extDtLog2 * 2.8), backMask);
            float directGain = isNubisRich ? 2.15 : 1.85;
            if (mode == CLOUD_PAINTERLY) {
                float rim = smoothstep(0.08, 0.62, exp2(tauL2 * 0.85));
                msEnergy = mix(msEnergy, rim * (0.24 + 0.34 * min(ph0, 1.2)), 0.58);
                powder = 1.0;
                directGain = 1.18;
            }

            vec3 direct = sunCloudCol * (min(msEnergy, isNubisRich ? 1.65 : 1.45) * powder * directGain);
            float ambOcc = isNubisRich ? (0.40 + 0.60 * exp2(-d * 1.85)) : (0.58 + 0.42 * exp2(-d * (1.1 * BS_LOG2E)));
            vec3 amb = mix(ambBot, ambTop, smoothstep(isNubisRich ? 0.08 : 0.0, isNubisRich ? 0.82 : 0.88, hFrac)) * ambOcc;
            vec3 S = direct + amb;

            // Soft highlight rolloff on Painterly clouds so Diorama & Comic Pop (PBR Neutral)
            // keep sculpted creamy shading inside every cloud instead of clipping to flat white!
            if (mode == CLOUD_PAINTERLY) {
                S = S / (vec3(1.0) + S * 0.26);
            } else {
                S = S / (vec3(1.0) + S * 0.07);
            }

            float stepT = exp2(d * extDtLog2);
            accum += trans * S * (1.0 - stepT);
            trans *= stepT;
        }
    }

    // Delicate, feathery, high-altitude horizontal cirrus layer (y ~ 920 m).
    if ((mode == CLOUD_NUBIS || mode == CLOUD_PAINTERLY) && styleMode != STYLE_BOREALIS && trans > 0.06 && dir.y > 0.04) {
        float tCir = (920.0 - camAlt) / max(dir.y, 0.06);
        if (tCir > 0.0 && tCir < 9500.0) {
            vec2 cUv = (origin.xz + dir.xz * tCir + vec2(timeSec * 6.5, timeSec * 1.8)) * vec2(0.00010, 0.00032);
            float w = textureLod(u4, cUv * 0.65, 0.0).r - 0.5;
            float c0 = stretchPerlin(textureLod(u4, cUv + vec2(w * 0.30, 0.0), 0.0).r);
            float c1 = textureLod(u4, cUv * 2.8 + vec2(w * 0.45, 0.37), 0.0).b;
            float cir = smoothstep(0.58, 0.90, c0 * 0.68 + c1 * 0.32) * 0.24 * clamp(density, 0.0, 1.1);
            cir *= smoothstep(0.04, 0.20, dir.y) * (1.0 - smoothstep(4200.0, 9200.0, tCir));
            vec3 cirCol = ambTop * 0.92 + sunCloudCol * (0.18 + 0.38 * min(ph0, 1.2));
            accum += trans * cirCol * cir;
            trans *= (1.0 - cir);
        }
    }

    float fade = (1.0 - smoothstep(3400.0, 8200.0, t0)) * smoothstep(0.02, 0.14, abs(dir.y));
    float aer = smoothstep(1400.0, 7200.0, t0) * 0.55;
    accum = mix(accum, skyHor * (1.0 - trans), aer);
    return vec4(accum * fade, mix(1.0, trans, fade));
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    float rawDepth = textureLod(u1, uv, 0.0).r;
    bool isSky = rawDepth <= 1e-6;
    float linZ = isSky ? 1e6 : linearizeDepth(rawDepth);

    vec3 rayDir = reconstructRayDir(uv);
    vec3 worldRel = isSky ? (rayDir * 160.0) : reconstructWorldRel(uv, rawDepth);
    float sceneDist = isSky ? 1e5 : length(worldRel);

    vec3 sunDir = safeNormalize(bs.sunDir.xyz, vec3(0.0, 1.0, 0.0));
    vec3 lightDir;
    vec3 lightIrr = bsEvalActiveLightIrradiance(lightDir);

    int dim = bsDimension();
    int cloudMode = spCloudMode();
    int styleMode = spStyleMode();
    int fluid = bsFluidInCam();
    float rain = bsSaturate(bs.env0.x);
    float thunder = bsSaturate(bs.env0.y);
    float timeSec = bsTime();
    int frameIdx = bs.camBlockPos.w;
    float jitter = ignTemporal(gl_FragCoord.xy, frameIdx);
    bool histValid = (bs.ctrl.w == 1u);
    bool hasGiDepth = bsHasFlag(BSV2_FLAG_FX_GI) && (bs.ctrl.y > 0u) && (bs.quality0.z > 0.5) && (textureSize(u8, 0).x > 2);

    float lowSun = smoothstep(-0.10, 0.04, sunDir.y) * (1.0 - smoothstep(0.14, 0.48, sunDir.y));
    vec3 skyZen = sampleSkyLut(u2, vec3(0.0, 0.92, 0.0), sunDir).rgb;
    vec3 skyHor = sampleSkyLut(u2, safeNormalize(vec3(rayDir.x, 0.03, rayDir.z), vec3(1.0, 0.03, 0.0)), sunDir).rgb;

    // ------------------------------------------------------------------------
    // 1. Clouds (sky pixels ONLY -> instant skip on terrain!)
    // ------------------------------------------------------------------------
    vec4 cloudOut = vec4(0.0, 0.0, 0.0, 1.0);
    float cloudDens = ppCloudDensity();
    if (isSky && dim == 0 && fluid == 0 && bsHasFlag(BSV2_FLAG_FX_CLOUDS) && cloudMode != CLOUD_OFF && cloudDens > 0.01) {
        float cov = clamp(spCloudCoverage() * (0.72 + 0.36 * clamp(cloudDens, 0.0, 1.5)) + rain * 0.32 + thunder * 0.14, 0.08, 0.95);
        float hScale = spCloudHeightScale();
        vec3 cloudLight = lightIrr + vec3(1.8, 2.0, 2.8) * bsSaturate(bs.env0.w);

        if (cloudMode == CLOUD_BLOCKY) {
            cloudOut = renderBlockyClouds(bs.camPosMod.xyz, rayDir, lightDir, cloudLight, skyZen, skyHor, cov, cloudDens, hScale, lowSun, timeSec);
        } else {
            cloudOut = renderVolumetricClouds(bs.camPosMod.xyz, rayDir, lightDir, cloudLight, skyZen, skyHor, cov, cloudDens, hScale, lowSun, cloudMode, styleMode, jitter, timeSec);
        }
        cloudOut.rgb = sanitizeHdr(cloudOut.rgb, 24.0);
        cloudOut.a = clamp(cloudOut.a, 0.0, 1.0);

        if (histValid && cloudMode != CLOUD_BLOCKY) {
            vec3 rp = reprojectSkyUv(rayDir);
            if (rp.z > 0.5) {
                bool prevWasSky = !hasGiDepth || (textureLod(u8, rp.xy, 0.0).r >= BS_HALF_DEPTH_SKY_THRESH);
                if (prevWasSky) {
                    vec4 prevC = textureLod(u6, rp.xy, 0.0);
                    prevC.rgb = sanitizeHdr(prevC.rgb, 24.0);
                    prevC.a = sanitizeFloat(prevC.a, 0.0, 1.0);
                    float alpha = 0.16;
                    if (!hasGiDepth && prevC.a > 0.995 && cloudOut.a < 0.85) alpha = 0.60;
                    if (bs.env0.w > 0.05) alpha = 0.65;
                    cloudOut = mix(prevC, cloudOut, alpha);
                }
            }
        }
    }

    // ------------------------------------------------------------------------
    // 2. Volumetric Fog & Golden-Morning / Sunset Diagonal God Rays
    // ------------------------------------------------------------------------
    vec4 fogOut = vec4(0.0, 0.0, 0.0, 1.0);
    int volSteps = int(floor(bs.quality1.y + 0.5));
    if (bsHasFlag(BSV2_FLAG_FX_GODRAYS) && volSteps > 0 && fluid <= 1) {
        int steps = clamp(volSteps, 4, 20);
        float maxDist = (fluid == 1) ? min(sceneDist, 48.0) : min(sceneDist, 130.0);
        float tNear = 0.5;
        if (maxDist > tNear + 0.1) {
            float cosTheta = dot(rayDir, lightDir);
            float mieG = spFogMieG();
            float hg = min(phaseHG(cosTheta, mieG), 1.95);
            float godrayStr = clamp(ppGodrayStrength(), 0.0, 2.5);
            float hFogDens = spHeightFogDensity();
            float hFogY = spHeightFogY();
            bool useVoxel = bsHasFlag(BSV2_FLAG_FX_COLORED_LIGHT) && bsHasFlag(BS_HOST_FLAG_HAS_EMITTERS) && (bs.voxelOrigin.w > 0.5);
            float colLightStr = spColoredLightStrength();

            // Crisp diagonal golden-peach god rays at low sun (sunDir.y < 0.48), clean at noon!
            float moodBoost = 0.36 + 1.35 * lowSun + rain * 0.55;
            if (styleMode == STYLE_ASHEN_HOLLOW || styleMode == STYLE_NEON_RAIN) moodBoost *= 1.45;
            if (styleMode == STYLE_PRISM) moodBoost *= 0.50;

            float baseSigma = 0.00042 * ppFogDensity() + 0.00055 * godrayStr * moodBoost + rain * 0.0016;
            if (styleMode == STYLE_PRISM) baseSigma *= 0.48;
            if (dim == 1) baseSigma = 0.0022 + ppFogDensity() * 0.002;
            if (dim == 2) baseSigma = 0.0008 + ppFogDensity() * 0.001;

            // Hoist 1 coarse 2D cloud shadow factor at mid-ray (saves 16-20 texture taps/pixel!).
            float cSh = (dim == 0 && bsHasFlag(BSV2_FLAG_FX_CLOUDS))
                ? evalCloudShadow2D(u4, bs.camPosMod.xyz + rayDir * min(maxDist * 0.45, 45.0), lightDir, timeSec, cloudDens, spCloudCoverage(), cloudMode, rain)
                : 1.0;

            bool doSunShaft = (dim == 0) && (bsLuma(lightIrr) > 0.005) && (godrayStr > 0.01);
            vec3 warmShaftTint = mix(vec3(1.0, 0.96, 0.90), vec3(1.26, 0.86, 0.56), lowSun);
            float shaftPhase = (0.08 + hg * 1.65) * (0.45 + 1.15 * lowSun);
            float shaftCoeff = 0.00126 * godrayStr * (0.35 + 1.48 * lowSun) * (styleMode == STYLE_PRISM ? 0.55 : 1.0);

            vec3 ambFog = (dim == 1) ? max(bs.vanillaFogCol.rgb, vec3(0.03, 0.008, 0.005)) * 0.6 : skyHor * 0.42;
            if (styleMode == STYLE_ASHEN_HOLLOW) {
                // Brooding dark crimson-ash gothic valley mist (not milky dusty rose!).
                ambFog = mix(ambFog, vec3(0.13, 0.036, 0.044), 0.65);
            } else if (styleMode == STYLE_NEON_RAIN) {
                ambFog = mix(ambFog, vec3(0.04, 0.12, 0.18), 0.55);
            }

            const float EXP_K = 2.05;
            float spanNorm = (maxDist - tNear) / (exp2(EXP_K * BS_LOG2E) - 1.0);
            float expGrow = exp2((EXP_K * BS_LOG2E) / float(steps));
            float expCur = 1.0;
            float fTrans = 1.0;
            vec3 fAccum = vec3(0.0);
            vec3 localAccum = vec3(0.0);
            float tPrev = tNear;
            float eyeSky = mix(0.25, 1.0, smoothstep(0.05, 0.6, bs.env1.z));

            for (int i = 0; i < steps; i++) {
                if (fTrans < 0.05) break;
                expCur *= expGrow;
                float tNext = tNear + (expCur - 1.0) * spanNorm;
                float dt = max(tNext - tPrev, 0.01);
                float tMid = tPrev + dt * jitter;
                tPrev = tNext;

                vec3 sRel = rayDir * tMid;
                vec3 sWorld = bs.camPosMod.xyz + sRel;

                if (fluid == 1) {
                    float sh = (dim == 0) ? bsSampleShadowFast(u3, sRel) : 0.0;
                    vec2 shaftUv = (sWorld.xz - lightDir.xz * (sWorld.y * 0.35)) * 0.085 + vec2(timeSec * 0.025, -timeSec * 0.018);
                    float shimmer = textureLod(u4, shaftUv, 0.0).g;
                    shimmer = 0.35 + 1.15 * shimmer * shimmer;
                    float sigma = 0.024 / spWaterClarity();
                    vec3 shaftCol = lightIrr * vec3(0.16, 0.66, 0.86) * (sh * shimmer * (0.18 + hg * 0.65) * 0.38);
                    vec3 ambW = vec3(0.015, 0.085, 0.14) * (0.25 + 0.75 * bs.env1.y);
                    float stepT = exp(-sigma * dt);
                    fAccum += fTrans * (shaftCol + ambW) * (1.0 - stepT);
                    fTrans *= stepT;
                } else {
                    float hTerm = 0.0;
                    if (hFogDens > 0.005 && dim == 0) {
                        float hFall = exp(-max(sWorld.y - hFogY, 0.0) * 0.055);
                        float swirl = 1.0;
                        if (styleMode == STYLE_ASHEN_HOLLOW || styleMode == STYLE_NEON_RAIN || styleMode == STYLE_SUMI_E) {
                            swirl = 0.45 + 1.15 * stretchPerlin(textureLod(u4, sWorld.xz * 0.014 + vec2(timeSec * 0.014, -timeSec * 0.009), 0.0).r);
                        }
                        float hMul = (styleMode == STYLE_ASHEN_HOLLOW) ? 0.0068
                                   : ((styleMode == STYLE_NEON_RAIN) ? 0.0055
                                   : ((styleMode == STYLE_PRISM) ? 0.004 : 0.0095));
                        hTerm = hFogDens * hMul * hFall * swirl * (0.55 + 0.45 * lowSun);
                    }

                    // Keep Mirage/Ashen Hollow/Sumi-e/Neon Rain foreground crisp; push mist to mid/far!
                    float nearGate = (styleMode == STYLE_MIRAGE) ? smoothstep(18.0, 68.0, tMid)
                                   : ((styleMode == STYLE_ASHEN_HOLLOW) ? smoothstep(16.0, 56.0, tMid)
                                   : ((styleMode == STYLE_NEON_RAIN) ? smoothstep(8.0, 36.0, tMid)
                                   : ((styleMode == STYLE_SUMI_E) ? smoothstep(12.0, 48.0, tMid) : 1.0)));
                    float sigma = (baseSigma + hTerm) * eyeSky * nearGate;

                    vec3 shaftAdd = vec3(0.0);
                    if (doSunShaft && nearGate > 0.001) {
                        float sh = bsSampleShadowFast(u3, sRel);
                        if (sh > 0.0) {
                            float vis = sh * cSh * eyeSky * nearGate;
                            // Slightly stronger shaft contrast in valleys/gorges (low altitude).
                            float valley = 0.72 + 0.55 * exp2(-max(sWorld.y - 68.0, 0.0) * (0.025 * BS_LOG2E));
                            shaftAdd = lightIrr * warmShaftTint * (vis * shaftPhase * shaftCoeff * valley);
                        }
                    }

                    if (useVoxel && tMid < 36.0 && colLightStr > 0.01) {
                        vec4 vl = sampleVoxelLight(u5, sRel, bs.voxelOrigin.xyz);
                        // Tight vl.a^2 falloff hugs right around each lantern/torch (~6x tamer!).
                        float tight = vl.a * vl.a;
                        if (tight > 0.004) {
                            float styleMul = (styleMode == STYLE_NEON_RAIN) ? 1.40
                                           : ((styleMode == STYLE_ASHEN_HOLLOW) ? 1.25 : 1.0);
                            float haloGain = 0.0032 * styleMul * min(colLightStr, 1.30) * (1.0 + rain * 0.25);
                            localAccum += fTrans * vl.rgb * (tight * haloGain * dt);
                        }
                    }

                    float stepT = exp2(-sigma * dt * BS_LOG2E);
                    fAccum += fTrans * (ambFog * (1.0 - stepT) + shaftAdd * dt);
                    fTrans *= stepT;
                }
            }

            // Soft chroma-preserving cap (<= 0.26) so clustered lanterns never blow out to white fog!
            float locPeak = max(localAccum.r, max(localAccum.g, localAccum.b));
            if (locPeak > 1e-4) {
                fAccum += localAccum / (1.0 + locPeak * (1.0 / 0.26));
            }
            fogOut = vec4(sanitizeHdr(fAccum, 12.0), clamp(fTrans, 0.08, 1.0));
        }

        if (histValid) {
            vec3 rp = isSky ? reprojectSkyUv(rayDir) : reprojectPrevUv(worldRel);
            if (rp.z > 0.5) {
                bool ok = true;
                float alpha = 0.16;
                if (hasGiDepth) {
                    float prevZ = textureLod(u8, rp.xy, 0.0).r;
                    if (isSky) {
                        ok = prevZ >= BS_HALF_DEPTH_SKY_THRESH;
                    } else {
                        float rel = abs(prevZ - linZ) / max(linZ, 0.5);
                        ok = (prevZ < BS_HALF_DEPTH_SKY_THRESH) && (rel < 0.12);
                        alpha = mix(0.14, 0.40, clamp(rel * 6.0, 0.0, 1.0));
                    }
                } else {
                    alpha = 0.35;
                }
                if (ok) {
                    vec4 prevF = textureLod(u7, rp.xy, 0.0);
                    prevF.rgb = sanitizeHdr(prevF.rgb, 12.0);
                    prevF.a = sanitizeFloat(prevF.a, 0.08, 1.0);
                    fogOut = mix(prevF, fogOut, alpha);
                }
            }
        }
    }

    outCloud = vec4(sanitizeHdr(cloudOut.rgb, 24.0), clamp(cloudOut.a, 0.0, 1.0));
    outVolFog = vec4(sanitizeHdr(fogOut.rgb, 12.0), clamp(fogOut.a, 0.0, 1.0));
}