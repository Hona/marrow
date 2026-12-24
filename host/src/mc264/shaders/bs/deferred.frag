#version 450

// Full-resolution Deferred HDR Lighting + Sky/Celestials/Aurora/Clouds + Wet-Surface SSR.
// Output: hdrOpaque (RG11B10_FLOAT / RGBA16_FLOAT, unsigned linear HDR in [0, 64]).
// Exact 16 bindings (set = 0, bindings 0..15) for Vulkan 1.0 + Metal 3.0.
#define BS_LIGHTS_BINDING 1
#include "bs_common.glsl"
#include "bs_noise.glsl"
#include "bs_atmosphere.glsl"
#include "bs_shadow.glsl"

layout(set = 0, binding = 2)  uniform sampler2D u2;  // gbuf0 (sRGB albedo, vanillaAO)
layout(set = 0, binding = 3)  uniform sampler2D u3;  // gbuf1 (octN, rough, layerMask)
layout(set = 0, binding = 4)  uniform sampler2D u4;  // gbuf2 (blockL, skyL, metal, emissive)
layout(set = 0, binding = 5)  uniform sampler2D u5;  // gbuf3 (matId, sss, porosity, flatFaceId)
layout(set = 0, binding = 6)  uniform sampler2D u6;  // opaqueDepth (nearest, clamp, reversed-Z)
layout(set = 0, binding = 7)  uniform sampler2D u7;  // shadowAtlas (nearest, clamp, reversed-Z)
layout(set = 0, binding = 8)  uniform sampler2D u8;  // colorShadowTex (nearest, clamp, RGBA16F)
layout(set = 0, binding = 9)  uniform sampler2D u9;  // prevHdr (linear, clamp, for SSR)
layout(set = 0, binding = 10) uniform sampler2D u10; // skyLut (linear, clamp)
layout(set = 0, binding = 11) uniform sampler2D u11; // giTex[curr] (linear, clamp)
layout(set = 0, binding = 12) uniform sampler2D u12; // cloudTex[curr] (linear, clamp)
layout(set = 0, binding = 13) uniform sampler2D u13; // volFogTex[curr] (linear, clamp)
layout(set = 0, binding = 14) uniform sampler2D u14; // voxelLightTex (linear, clamp)
layout(set = 0, binding = 15) uniform sampler2D u15; // noiseTex (linear, repeat)

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outHdr;

// ============================================================================
// BRDF Helpers (Cook-Torrance GGX + Height-Correlated Smith + Burley + Jimenez AO)
// ============================================================================
vec3 fresnelSchlick(float cosTheta, vec3 f0) {
    float x = clamp(1.0 - cosTheta, 0.0, 1.0);
    float x2 = x * x;
    return f0 + (vec3(1.0) - f0) * (x2 * x2 * x);
}

vec3 fresnelSchlickRoughness(float cosTheta, vec3 f0, float rough) {
    float x = clamp(1.0 - cosTheta, 0.0, 1.0);
    float x2 = x * x;
    return f0 + (max(vec3(1.0 - rough), f0) - f0) * (x2 * x2 * x);
}

float distGgx(float nDotH, float a2) {
    float d = (nDotH * nDotH) * (a2 - 1.0) + 1.0;
    return a2 / max(BS_PI * d * d, 1e-6);
}

float visSmithGgx(float nDotV, float nDotL, float a2) {
    float gv = nDotL * sqrt(max(nDotV * nDotV * (1.0 - a2) + a2, 1e-6));
    float gl = nDotV * sqrt(max(nDotL * nDotL * (1.0 - a2) + a2, 1e-6));
    return 0.5 / max(gv + gl, 1e-5);
}

float burleyDiffuse(float nDotV, float nDotL, float lDotH, float rough) {
    float fd90 = 0.5 + 2.0 * lDotH * lDotH * rough;
    float x = clamp(1.0 - nDotV, 0.0, 1.0);
    float y = clamp(1.0 - nDotL, 0.0, 1.0);
    float x2 = x * x;
    float y2 = y * y;
    float fv = 1.0 + (fd90 - 1.0) * (x2 * x2 * x);
    float fl = 1.0 + (fd90 - 1.0) * (y2 * y2 * y);
    return fv * fl * BS_INV_PI;
}

vec3 multiBounceAo(float vis, vec3 albedo) {
    vec3 a =  2.0404 * albedo - 0.3324;
    vec3 b = -4.7951 * albedo + 0.6417;
    vec3 c =  2.7552 * albedo + 0.6903;
    return max(vec3(vis), ((vis * a + b) * vis + c) * vis);
}

// ============================================================================
// Fused Half-Res Bilateral Upsamplers (1 shared 4-tap opaqueDepth read, rational weights!)
// ============================================================================
void upsampleSkyCloudAndVol(vec2 uv, bool wantCloud, bool wantVol, out vec4 outCloud, out vec4 outVol) {
    outCloud = vec4(0.0, 0.0, 0.0, 1.0);
    outVol = vec4(0.0, 0.0, 0.0, 1.0);
    if (!wantCloud && !wantVol) return;

    ivec2 hSz = wantCloud ? textureSize(u12, 0) : textureSize(u13, 0);
    if (hSz.x <= 2 || hSz.y <= 2) {
        if (wantCloud) outCloud = textureLod(u12, uv, 0.0);
        if (wantVol)   outVol   = textureLod(u13, uv, 0.0);
        return;
    }
    vec2 invHSz = 1.0 / vec2(hSz);
    vec2 tc = uv * vec2(hSz) - 0.5;
    ivec2 i0 = ivec2(floor(tc));
    vec2 f = tc - vec2(i0);
    float bw[4] = float[4]((1.0 - f.x) * (1.0 - f.y), f.x * (1.0 - f.y), (1.0 - f.x) * f.y, f.x * f.y);
    ivec2 offs[4] = ivec2[4](ivec2(0, 0), ivec2(1, 0), ivec2(0, 1), ivec2(1, 1));
    ivec2 hMax = hSz - 1;

    vec4 cSum = vec4(0.0);
    vec4 vSum = vec4(0.0);
    float wSum = 0.0;
    for (int i = 0; i < 4; i++) {
        ivec2 c = clamp(i0 + offs[i], ivec2(0), hMax);
        vec2 cuv = (vec2(c) + 0.5) * invHSz;
        if (textureLod(u6, cuv, 0.0).r <= 1e-6) {
            float w = bw[i] + 1e-4;
            if (wantCloud) cSum += texelFetch(u12, c, 0) * w;
            if (wantVol)   vSum += texelFetch(u13, c, 0) * w;
            wSum += w;
        }
    }
    if (wSum > 1e-5) {
        float invW = 1.0 / wSum;
        if (wantCloud) outCloud = cSum * invW;
        if (wantVol)   outVol   = vSum * invW;
    }
}

void upsampleGiAndVol(vec2 uv, float linZ, vec3 N, bool wantGi, bool wantVol, out vec4 outGi, out vec4 outVol) {
    outGi = vec4(0.0, 0.0, 0.0, 1.0);
    outVol = vec4(0.0, 0.0, 0.0, 1.0);
    if (!wantGi && !wantVol) return;

    ivec2 hSz = wantGi ? textureSize(u11, 0) : textureSize(u13, 0);
    if (hSz.x <= 2 || hSz.y <= 2) return;
    if (wantGi && wantVol) {
        ivec2 vSz = textureSize(u13, 0);
        if (vSz != hSz) wantVol = false;
    }

    vec2 invHSz = 1.0 / vec2(hSz);
    vec2 tc = uv * vec2(hSz) - 0.5;
    ivec2 i0 = ivec2(floor(tc));
    vec2 f = tc - vec2(i0);
    float bw[4] = float[4]((1.0 - f.x) * (1.0 - f.y), f.x * (1.0 - f.y), (1.0 - f.x) * f.y, f.x * f.y);
    ivec2 offs[4] = ivec2[4](ivec2(0, 0), ivec2(1, 0), ivec2(0, 1), ivec2(1, 1));
    ivec2 hMax = hSz - 1;
    float p32 = bs.projMat[3][2];
    float p22 = bs.projMat[2][2];
    float invZ = 1.0 / max(linZ, 0.25);

    vec4 gSum = vec4(0.0);
    float gW = 0.0;
    vec4 vSum = vec4(0.0);
    float vW = 0.0;
    float bestDiff = 1e9;
    ivec2 bestC = clamp(i0, ivec2(0), hMax);
    bool hasBest = false;

    for (int i = 0; i < 4; i++) {
        ivec2 c = clamp(i0 + offs[i], ivec2(0), hMax);
        vec2 cuv = (vec2(c) + 0.5) * invHSz;
        float rd = textureLod(u6, cuv, 0.0).r;
        if (rd <= 1e-6) continue;
        float sz = p32 / max(rd + p22, 1e-7);
        float rel = abs(sz - linZ) * invZ;
        if (rel < bestDiff) {
            bestDiff = rel;
            bestC = c;
            hasBest = true;
        }
        // Fast rational depth weight (replaces exp(-rel * 28.0), zero SFU exp!).
        float r = rel * 24.0;
        float wd = 1.0 / (1.0 + r * r);
        float wb = (bw[i] + 1e-3) * wd;
        if (wantVol) {
            vSum += texelFetch(u13, c, 0) * wb;
            vW += wb;
        }
        if (wantGi && wd > 0.01) {
            vec3 sn = octDecode(textureLod(u3, cuv, 0.0).rg);
            float dn = max(dot(N, sn), 0.0);
            float dn2 = dn * dn;
            float wg = wb * (dn2 * dn2 + 0.02);
            gSum += texelFetch(u11, c, 0) * wg;
            gW += wg;
        }
    }
    if (wantGi) {
        outGi = (gW > 1e-4) ? (gSum / gW) : (hasBest ? texelFetch(u11, bestC, 0) : vec4(0.0, 0.0, 0.0, 1.0));
    }
    if (wantVol) {
        outVol = (vW > 1e-4) ? (vSum / vW) : (hasBest ? texelFetch(u13, bestC, 0) : vec4(0.0, 0.0, 0.0, 1.0));
    }
}

// Fast 4-tap screen-space AO fallback for Flash profile (when GI pass is skipped).
float evalFastAo4(vec2 uv, float linZ, float rotPhi) {
    if (linZ > 48.0) return 1.0;
    float rad = clamp(0.45 / max(linZ, 0.5), 0.003, 0.042);
    float invAspect = 1.0 / max(bs.viewport.x * bs.viewport.w, 0.25);
    float p32 = bs.projMat[3][2];
    float p22 = bs.projMat[2][2];
    float occ = 0.0;
    for (int i = 0; i < 4; i++) {
        float a = rotPhi + float(i) * BS_HALF_PI;
        vec2 off = vec2(cos(a) * invAspect, sin(a)) * rad * (0.55 + 0.45 * float(i & 1));
        float rd = textureLod(u6, clamp(uv + off, vec2(0.001), vec2(0.999)), 0.0).r;
        if (rd <= 1e-6) continue;
        float dz = linZ - (p32 / max(rd + p22, 1e-7));
        if (dz > 0.08 && dz < 2.2) occ += (1.0 - dz * (1.0 / 2.2));
    }
    return clamp(1.0 - occ * 0.18, 0.32, 1.0);
}

// ============================================================================
// Celestials: Crisp Twinkling Stars, Milky Way, Sun, Moon (8-phase), End Nebula
// ============================================================================
vec3 evalStarfield(vec3 dir, float timeSec, float sunAngle, float strength, bool includeMilkyWay) {
    if (strength <= 0.005 || dir.y < -0.05) return vec3(0.0);
    float ca = cos(sunAngle);
    float sa = sin(sunAngle);
    vec3 rd = vec3(dir.x * ca - dir.y * sa, dir.x * sa + dir.y * ca, dir.z);

    vec3 col = vec3(0.0);
    for (int layer = 0; layer < 2; layer++) {
        float scale = (layer == 0) ? 140.0 : 240.0;
        vec3 p = rd * scale;
        vec3 cell = floor(p);
        vec3 rnd = bsHash33(cell + float(layer) * 71.0);
        float thresh = (layer == 0) ? 0.956 : 0.972;
        if (rnd.x > thresh) {
            vec3 starCenter = cell + 0.2 + 0.6 * bsHash33(cell + 19.7);
            float d = length(p - starCenter);
            float size = (layer == 0) ? 0.28 : 0.23;
            float b = 1.0 - smoothstep(0.0, size, d);
            b *= b;
            float twinkle = 0.65 + 0.35 * sin(timeSec * (2.4 + rnd.y * 4.8) + rnd.z * 60.0);
            float mag = pow((rnd.x - thresh) / (1.0 - thresh), 1.65) * ((layer == 0) ? 4.2 : 2.5);
            vec3 tint = mix(vec3(1.0, 0.72, 0.48), vec3(0.95, 0.97, 1.0), smoothstep(0.0, 0.52, rnd.y));
            tint = mix(tint, vec3(0.58, 0.80, 1.22), smoothstep(0.52, 1.0, rnd.y));
            col += tint * (b * mag * twinkle);
        }
    }

    if (includeMilkyWay) {
        vec3 galN = normalize(vec3(0.32, 0.68, -0.66));
        float gLat = dot(rd, galN);
        float band = exp(-gLat * gLat * 16.0);
        if (band > 0.01) {
            vec2 gUv = vec2(atan(rd.z, rd.x) * BS_INV_PI * 1.5, gLat * 2.0);
            float n0 = textureLod(u15, gUv + vec2(0.17, 0.43), 0.0).r;
            float n1 = textureLod(u15, gUv * 2.4 + vec2(n0 * 0.22), 0.0).g;
            float dust = smoothstep(0.38, 0.74, textureLod(u15, gUv * 1.8 + vec2(0.6, 0.1), 0.0).b);
            float mw = band * (0.30 + 1.15 * n0 * n1) * (1.0 - dust * 0.68 * exp(-gLat * gLat * 55.0));
            vec3 mwCol = mix(vec3(0.08, 0.14, 0.36), vec3(0.30, 0.18, 0.44), n0);
            mwCol += vec3(0.26, 0.22, 0.18) * exp(-gLat * gLat * 38.0) * n1;
            col += mwCol * mw * 0.68;
        }
    }

    return col * (smoothstep(-0.02, 0.16, dir.y) * strength);
}

vec2 celestialLocalUv(vec3 rayDir, vec3 cDir) {
    vec3 ref = abs(cDir.z) < 0.9 ? vec3(0.0, 0.0, 1.0) : vec3(1.0, 0.0, 0.0);
    vec3 right = safeNormalize(cross(ref, cDir), vec3(1.0, 0.0, 0.0));
    vec3 up = cross(cDir, right);
    return vec2(dot(rayDir, right), dot(rayDir, up));
}

vec3 renderSky(vec2 uv, vec3 rayDir, vec3 sunDir, vec3 moonDir, vec3 sunIrr) {
    int dim = bsDimension();
    int fluid = bsFluidInCam();
    float timeSec = bsTime();

    if (fluid == 2) return vec3(1.45, 0.28, 0.03);
    if (fluid == 3) return vec3(0.42, 0.54, 0.68);

    vec3 col = sampleSkyLut(u10, rayDir, sunDir).rgb;
    if (dim == 1) return col;

    if (dim == 2) {
        float flash = bsSaturate(bs.biomeWaterCol.w);
        col += evalStarfield(rayDir, timeSec, 0.35, 1.0, false) * vec3(0.95, 0.80, 1.25);
        vec3 ringN = normalize(vec3(0.28, 0.86, -0.42));
        float rLat = abs(dot(rayDir, ringN));
        float ring = exp(-rLat * rLat * 220.0) * (0.6 + 0.4 * sin(rLat * 180.0));
        col += vec3(0.22, 0.09, 0.42) * ring * (0.65 + flash * 1.5);
        vec2 nUv = rayDir.xz / (abs(rayDir.y) + 0.45) * 0.45 + vec2(timeSec * 0.002);
        float neb = textureLod(u15, nUv, 0.0).r * textureLod(u15, nUv * 2.1, 0.0).g;
        col += vec3(0.14, 0.04, 0.26) * smoothstep(0.18, 0.68, neb) * (1.0 + flash * 2.0);
        return col;
    }

    int skyMode = spSkyMode();
    int styleMode = spStyleMode();
    int cloudMode = spCloudMode();
    int activePack = int(floor(bs.transSplit.z + 0.5));
    bool squareCelestial = (activePack == 32 || activePack == 44 || styleMode == STYLE_CATHODE_98
        || (cloudMode == CLOUD_BLOCKY && styleMode == STYLE_PBR && activePack == 1));

    float rain = bsSaturate(bs.env0.x);
    float clearSky = 1.0 - rain * 0.92;
    float nightVis = 1.0 - smoothstep(-0.16, 0.06, sunDir.y);

    float starStr = spStarStrength();
    float starVis = nightVis * clearSky * starStr;
    if (skyMode == SKY_ARCTIC_AURORA) {
        starVis = max(starVis * 1.35, (1.0 - smoothstep(-0.05, 0.30, sunDir.y)) * clearSky * 1.65);
    }
    if (skyMode == SKY_SMOG_NOIR) starVis *= 0.22;
    if (starVis > 0.005) {
        col += evalStarfield(rayDir, timeSec, bs.sunDir.w, starVis, skyMode != SKY_WOODBLOCK);
    }

    // Sweeping panoramic multi-curtain Aurora Borealis!
    float auroraStr = bsEvalAuroraStrength(sunDir);
    if (auroraStr > 0.005) {
        float aJit = ignTemporal(gl_FragCoord.xy, bs.camBlockPos.w);
        col += evalAurora(u15, rayDir, timeSec, auroraStr, 14, aJit);
    }

    // Sun disc + corona.
    float cosSun = dot(rayDir, sunDir);
    if (cosSun > 0.82 && rayDir.y > -0.04 && clearSky > 0.01) {
        float sunRad = 0.032 * spSunSize();
        if (skyMode == SKY_WOODBLOCK) sunRad *= 1.95;
        if (skyMode == SKY_DESERT_DUST) sunRad *= 2.15;
        if (skyMode == SKY_BLOOD_MOON) sunRad *= 1.45;

        vec2 luv = celestialLocalUv(rayDir, sunDir);
        float d = squareCelestial ? max(abs(luv.x), abs(luv.y)) : length(luv);
        float hMask = smoothstep(-0.03, 0.03, rayDir.y) * clearSky;
        vec3 sunCol = max(sunIrr, vec3(0.0));

        if (skyMode == SKY_BLOOD_MOON) {
            float core = 1.0 - smoothstep(sunRad * 0.90, sunRad * 0.98, d);
            float ringT = (d - sunRad * 1.01) / max(sunRad * 0.14, 1e-4);
            float ring = exp(-ringT * ringT);
            float outer = exp(-max(d - sunRad, 0.0) * 18.0) * (1.0 - core);
            col = mix(col, vec3(0.003, 0.001, 0.002), core * hMask);
            col += (vec3(11.0, 1.35, 0.55) * ring + vec3(1.8, 0.18, 0.10) * outer) * hMask;
        } else if (skyMode == SKY_WOODBLOCK) {
            float disc = 1.0 - smoothstep(sunRad * 0.96, sunRad * 1.02, d);
            col = mix(col, vec3(2.15, 0.18, 0.055), disc * hMask * 0.97);
        } else if (skyMode == SKY_DESERT_DUST) {
            float disc = 1.0 - smoothstep(sunRad * 0.72, sunRad * 1.08, d);
            float corona = exp(-d * 9.5) * 0.85 + exp(-d * 3.2) * 0.35;
            col += (vec3(7.5, 6.2, 4.0) * disc + vec3(2.2, 1.45, 0.72) * corona) * hMask;
        } else {
            float edgeSoft = squareCelestial ? (sunRad * 0.06) : (sunRad * 0.10);
            float disc = 1.0 - smoothstep(sunRad - edgeSoft, sunRad + edgeSoft, d);
            float rNorm = clamp(d / max(sunRad, 1e-4), 0.0, 1.0);
            float limb = squareCelestial ? 1.0 : mix(0.62, 1.0, sqrt(max(1.0 - rNorm * rNorm, 0.0)));
            float corona = exp(-d * 22.0) * 0.42 + exp(-d * 6.5) * 0.12;
            vec3 discCol = (bsLuma(sunCol) > 0.01 ? sunCol : vec3(2.5, 1.2, 0.5)) * (4.2 * limb);
            if (skyMode == SKY_SMOG_NOIR) discCol *= 0.35;
            col += (discCol * disc + sunCol * corona) * hMask;
        }
    }

    // Moon disc with real 8-phase illumination & crater shading.
    float cosMoon = dot(rayDir, moonDir);
    if (cosMoon > 0.85 && rayDir.y > -0.04 && clearSky > 0.01) {
        float moonRad = 0.036 * spMoonSize();
        if (skyMode == SKY_BLOOD_MOON) moonRad *= 1.55;
        vec2 luv = celestialLocalUv(rayDir, moonDir);
        float d = squareCelestial ? max(abs(luv.x), abs(luv.y)) : length(luv);
        float hMask = smoothstep(-0.03, 0.03, rayDir.y) * clearSky * (0.25 + 0.75 * nightVis);

        vec3 haloCol = (skyMode == SKY_BLOOD_MOON) ? vec3(1.25, 0.12, 0.07) : vec3(0.20, 0.30, 0.56);
        col += haloCol * exp(-d * 18.0) * (0.38 * hMask);

        if (d < moonRad * 1.06) {
            vec2 mp = luv / max(moonRad, 1e-4);
            if (squareCelestial) mp = (floor(mp * 4.0) + 0.5) / 4.0;
            float r2 = min(dot(mp, mp), 0.999);
            vec3 mN = vec3(mp.x, mp.y, sqrt(max(1.0 - r2, 0.0)));
            float phaseAng = (floor(bs.env4.x + 0.5) / 8.0) * BS_TWO_PI;
            vec3 mL = normalize(vec3(sin(phaseAng), 0.08, cos(phaseAng)));
            float lit = smoothstep(-0.08, 0.18, dot(mN, mL));
            if (skyMode == SKY_BLOOD_MOON) lit = max(lit, 0.88);

            float crater = textureLod(u15, mp * 0.35 + vec2(0.42, 0.29), 0.0).r;
            float maria = mix(0.62, 1.08, smoothstep(0.30, 0.72, crater));
            vec3 mTint = (skyMode == SKY_BLOOD_MOON) ? vec3(5.4, 0.44, 0.24)
                       : ((skyMode == SKY_ARCTIC_AURORA) ? vec3(2.4, 2.9, 3.6)
                       : vec3(2.5, 2.6, 2.95));
            float disc = 1.0 - smoothstep(moonRad * 0.94, moonRad * 1.03, d);
            col = mix(col, mTint * (lit * maria + 0.025), disc * hMask);
        }
    }

    bool wantCloud = bsHasFlag(BSV2_FLAG_FX_CLOUDS) && cloudMode != CLOUD_OFF;
    bool wantVol = bsHasFlag(BSV2_FLAG_FX_GODRAYS) && bs.quality1.y > 0.5;
    if (wantCloud || wantVol) {
        vec4 cl, vf;
        upsampleSkyCloudAndVol(uv, wantCloud, wantVol, cl, vf);
        if (wantCloud) col = col * clamp(cl.a, 0.0, 1.0) + sanitizeHdr(cl.rgb, 24.0);
        if (wantVol)   col = col * clamp(vf.a, 0.0, 1.0) + sanitizeHdr(vf.rgb, 12.0);
    }

    if (fluid == 1) {
        vec3 uw = vec3(0.015, 0.11, 0.20) * (0.25 + 0.75 * bs.env1.y);
        col = mix(uw, col * vec3(0.25, 0.65, 0.85), smoothstep(0.15, 0.85, rayDir.y) * 0.65);
    }

    return col;
}

// ============================================================================
// Wet-Puddle / Metal / Crystal SSR (pre-projected clip-space ray: 1 MAD/step!)
// ============================================================================
vec4 traceOpaqueSsr(vec3 worldRel, vec3 R, float rough, float jitter, int maxSteps) {
    int steps = clamp(maxSteps, 8, 20);
    float maxDist = mix(38.0, 16.0, clamp(rough / 0.28, 0.0, 1.0));
    vec3 start = worldRel + R * 0.08;
    vec4 c0 = bs.viewProj * vec4(start, 1.0);
    vec4 cD = bs.viewProj * vec4(R, 0.0);
    float p32 = bs.projMat[3][2];
    float p22 = bs.projMat[2][2];
    float invSteps = 1.0 / float(steps);

    float tPrev = 0.0;
    float tHit = 0.0;
    bool hit = false;
    vec2 hitUv = vec2(0.0);

    for (int i = 0; i < steps; i++) {
        float u = (float(i) + 0.3 + jitter * 0.7) * invSteps;
        float t = maxDist * u * u + 0.06;
        vec4 clip = c0 + cD * t;
        if (clip.w <= 0.08) break;
        vec2 suv = (clip.xy / clip.w) * 0.5 + 0.5;
        if (suv.x <= 0.002 || suv.x >= 0.998 || suv.y <= 0.002 || suv.y >= 0.998) break;

        float rd = textureLod(u6, suv, 0.0).r;
        if (rd > 1e-6) {
            float sz = p32 / max(rd + p22, 1e-7);
            float dz = clip.w - sz;
            float thick = max((t - tPrev) * 1.50, 0.28) + sz * 0.035;
            if (dz > 0.01 && dz < thick) {
                hit = true;
                tHit = t;
                hitUv = suv;
                break;
            }
        }
        tPrev = t;
    }

    if (!hit) return vec4(0.0);

    float lo = tPrev;
    float hi = tHit;
    for (int b = 0; b < 3; b++) {
        float mid = 0.5 * (lo + hi);
        vec4 clip = c0 + cD * mid;
        if (clip.w <= 0.08) break;
        vec2 suv = (clip.xy / clip.w) * 0.5 + 0.5;
        float rd = textureLod(u6, clamp(suv, vec2(0.0), vec2(1.0)), 0.0).r;
        float sz = (rd > 1e-6) ? (p32 / max(rd + p22, 1e-7)) : 1e6;
        if (clip.w > sz) {
            hi = mid;
            hitUv = suv;
        } else {
            lo = mid;
        }
    }

    vec3 rp = reprojectPrevUv(start + R * hi);
    if (rp.z < 0.5) return vec4(0.0);

    vec2 edge = min(hitUv, vec2(1.0) - hitUv);
    float conf = smoothstep(0.0, 0.10, min(edge.x, edge.y))
               * (1.0 - smoothstep(maxDist * 0.65, maxDist, hi))
               * (1.0 - smoothstep(0.12, 0.28, rough));
    if (conf <= 0.005) return vec4(0.0);

    return vec4(sanitizeHdr(textureLod(u9, rp.xy, 0.0).rgb, 16.0), conf);
}

// ============================================================================
// Main
// ============================================================================
void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    ivec2 px = clamp(ivec2(gl_FragCoord.xy), ivec2(0), max(textureSize(u6, 0) - 1, ivec2(0)));
    float rawDepth = texelFetch(u6, px, 0).r;

    vec3 sunDir = safeNormalize(bs.sunDir.xyz, vec3(0.0, 1.0, 0.0));
    vec3 moonDir = safeNormalize(bs.moonDir.xyz, -sunDir);
    float blindness = bsSaturate(bs.env2.y);
    float darkness = bsSaturate(bs.env2.z);

    // Evaluate sun/moon irradiance ONCE (0 loops!).
    vec3 sunIrr;
    vec3 moonIrr;
    bsEvalSunMoonIrradiance(sunIrr, moonIrr);

    if (rawDepth <= 1e-6) {
        vec3 rayDir = reconstructRayDir(uv);
        vec3 sky = renderSky(uv, rayDir, sunDir, moonDir, sunIrr);
        sky *= (1.0 - max(blindness, darkness * 0.92));
        outHdr = vec4(sanitizeHdr(sky, 64.0), 1.0);
        return;
    }

    vec4 g0 = texelFetch(u2, px, 0);
    vec4 g1 = texelFetch(u3, px, 0);
    vec4 g2 = texelFetch(u4, px, 0);
    vec4 g3 = texelFetch(u5, px, 0);

    vec3 albedoLin = srgbToLinear(g0.rgb);
    float vanillaAo = clamp(g0.a, 0.15, 1.0);
    vec3 N = octDecode(g1.rg);
    float rough = clamp(g1.b, 0.04, 1.0);
    bool isFoliage = g1.a > 0.85;
    bool isEntity = (g1.a > 0.50 && g1.a <= 0.85);
    float blockLight = clamp(g2.r, 0.0, 1.0);
    float skyLight = clamp(g2.g, 0.0, 1.0);
    float metal = clamp(g2.b, 0.0, 1.0);
    float emissive = clamp(g2.a, 0.0, 1.0);
    uint matId = uint(clamp(floor(g3.r * 255.0 + 0.5), 0.0, 255.0));
    float sss = clamp(g3.g, 0.0, 1.0);
    float porosity = clamp(g3.b, 0.0, 1.0);
    vec3 geoN = decodeFlatFace(g3.a, N);

    float linZ = linearizeDepth(rawDepth);
    vec3 worldRel = reconstructWorldRel(uv, rawDepth);
    float dist = length(worldRel);
    vec3 V = safeNormalize(-worldRel, vec3(0.0, 0.0, 1.0));
    if (dot(N, V) < -0.15 && isFoliage) N = -N;
    vec3 worldPosMod = bs.camPosMod.xyz + worldRel;

    int dim = bsDimension();
    int styleMode = spStyleMode();
    int fluid = bsFluidInCam();
    float timeSec = bsTime();
    float rain = bsSaturate(bs.env0.x);
    int frameIdx = bs.camBlockPos.w;
    float jitter = ignTemporal(gl_FragCoord.xy, frameIdx);
    float rotPhi = jitter * BS_TWO_PI;

    // ------------------------------------------------------------------------
    // Style-specific material & pigment art direction
    // ------------------------------------------------------------------------
    if (styleMode == STYLE_SUMI_E) {
        // Rich Hokusai / ukiyo-e mineral pigments (pine green, warm ochre, slate, Prussian indigo, vermilion).
        float al = bsLuma(albedoLin);
        vec3 pig = mix(vec3(al) * vec3(1.06, 1.00, 0.88), albedoLin, 0.88);
        if (isFoliage || (albedoLin.g > albedoLin.r * 1.05 && albedoLin.g > albedoLin.b * 1.08)) {
            // Vivid pine-green mineral wash!
            pig = mix(pig, vec3(0.055, 0.28, 0.145) * (al * 3.6 + 0.22), 0.68);
        } else if (matId != MAT_DIRT_GRASS && matId != MAT_WOOD && matId != MAT_SAND && matId != MAT_STONE
                   && albedoLin.r > albedoLin.g * 2.35 && albedoLin.r > albedoLin.b * 2.5 && albedoLin.r > 0.18) {
            pig = mix(pig, vec3(0.78, 0.14, 0.06) * (al * 2.8 + 0.22), 0.52); // true vermilion accents
        } else if (albedoLin.b > albedoLin.r * 1.15) {
            pig = mix(pig, vec3(0.05, 0.16, 0.36) * (al * 3.4 + 0.18), 0.58); // Prussian indigo
        } else if (albedoLin.r > albedoLin.b * 1.20) {
            // Authentic muted warm earthy ochre / sienna wash (never bright terracotta-orange!).
            vec3 ochre = vec3(0.30, 0.22, 0.13) * (al * 2.85 + 0.12);
            pig = mix(vec3(al) * vec3(1.10, 0.98, 0.80), ochre, 0.62);
        }
        albedoLin = bsSaturate3(pig);
        rough = mix(rough, 0.90, 0.45);
    } else if (styleMode == STYLE_ASHEN_HOLLOW) {
        // Cold desaturated slate-bone/ash while preserving & amplifying warm ember-red/crimson!
        float al = bsLuma(albedoLin);
        float isWarmEmber = smoothstep(0.10, 0.32, albedoLin.r - max(albedoLin.g * 1.25, albedoLin.b * 1.40));
        float keep = clamp(max(emissive * 1.2, isWarmEmber * 0.72), 0.0, 1.0);
        vec3 slateBone = vec3(al * 1.18 + 0.012) * vec3(0.86, 0.90, 1.00);
        vec3 ember = albedoLin * vec3(1.32, 0.86, 0.68);
        albedoLin = mix(mix(slateBone, albedoLin, 0.18), ember, keep);
    } else if (styleMode == STYLE_DIORAMA) {
        // Handcrafted painted tabletop miniature (keep foliage matte-satin so leaves never clip white!).
        float targetR = isFoliage ? 0.58 : 0.38;
        rough = mix(rough, targetR, 0.42 * (1.0 - metal));
        sss = isFoliage ? min(sss, 0.55) : max(sss, 0.24);
    }

    // ------------------------------------------------------------------------
    // Rain Puddles & Wet Surfaces
    // ------------------------------------------------------------------------
    float puddle = 0.0;
    float wetness = bsWetness();
    if (bsHasFlag(BSV2_FLAG_FX_PUDDLES) && wetness > 0.01 && dim == 0 && fluid == 0 && !isEntity && emissive < 0.25) {
        float skyMask = smoothstep(0.50, 0.90, skyLight);
        float damp = wetness * skyMask;
        // Keep Neon Rain wet surfaces rich & sleek, not crushed black!
        float darkAmt = (styleMode == STYLE_NEON_RAIN) ? 0.38 : 0.62;
        vec3 wetAlb = mix(albedoLin, albedoLin * albedoLin * 0.78 + albedoLin * 0.18, porosity * darkAmt);
        albedoLin = mix(albedoLin, wetAlb, damp);
        rough = mix(rough, max(rough * 0.48, 0.12), damp * (1.0 - metal * 0.5));

        if (!isFoliage && geoN.y > 0.75 && matId != MAT_SNOW && matId != MAT_SOFT) {
            float pn0 = textureLod(u15, worldPosMod.xz * 0.055, 0.0).r;
            float pn1 = textureLod(u15, worldPosMod.xz * 0.18 + vec2(0.37, 0.61), 0.0).g;
            float pField = pn0 * 0.68 + pn1 * 0.32;
            float thresh = mix(0.84, 0.30, wetness);
            puddle = smoothstep(thresh, thresh + 0.16, pField) * skyMask * smoothstep(0.75, 0.98, geoN.y);
            if (puddle > 0.005) {
                vec3 pN = vec3(0.0, 1.0, 0.0);
                float ripAmt = max(rain, (styleMode == STYLE_NEON_RAIN) ? 0.75 : 0.0);
                if (ripAmt > 0.02 && dist < 34.0) {
                    float rFade = (1.0 - smoothstep(14.0, 34.0, dist)) * ripAmt;
                    vec2 rg = evalRainRipples(worldPosMod.xz, timeSec) * (0.26 * rFade);
                    pN = safeNormalize(vec3(-rg.x, 1.0, -rg.y), vec3(0.0, 1.0, 0.0));
                }
                N = safeNormalize(mix(N, pN, puddle * 0.92), vec3(0.0, 1.0, 0.0));
                rough = mix(rough, 0.04, puddle);
                albedoLin = mix(albedoLin, albedoLin * 0.74, puddle * porosity * 0.45);
            }
        }
    }

    // ------------------------------------------------------------------------
    // Direct Sun / Moon Lighting + CSM Shadows + Color Shadow + Contact Shadow
    // ------------------------------------------------------------------------
    vec3 lightDir = safeNormalize(bs.shadowLightDir.xyz, vec3(0.0, 1.0, 0.0));
    float isDay = bsSaturate(bs.shadowLightDir.w);
    float lightFade = clamp(max(bs.env1.w, smoothstep(-0.06, 0.06, lightDir.y) * 0.75), 0.0, 1.0);
    vec3 lightIrr = mix(moonIrr, sunIrr, isDay) * lightFade;

    float nDotV = max(dot(N, V), 1e-3);
    float nDotL = max(dot(N, lightDir), 0.0);

    vec3 shadowRgb = vec3(0.0);
    float shadowVis = 0.0;
    if (dim != 1 && bsLuma(lightIrr) > 0.002) {
        if (dim == 0) {
            shadowVis = bsSampleCsmShadow(u7, worldRel, geoN, lightDir, skyLight, jitter, isFoliage);
            if (shadowVis > 0.01 && bsHasFlag(BSV2_FLAG_FX_CLOUDS)) {
                shadowVis *= evalCloudShadow2D(u15, worldPosMod, lightDir, timeSec, ppCloudDensity(), spCloudCoverage(), spCloudMode(), rain);
            }
            if (shadowVis > 0.02) {
                float cs = bsEvalContactShadow(u6, worldRel + geoN * 0.02, lightDir, linZ, jitter);
                shadowVis *= isFoliage ? mix(1.0, cs, 0.45) : cs;
            }
            vec3 cTint = (shadowVis > 0.01) ? bsSampleColorShadow(u8, worldRel, geoN) : vec3(1.0);
            shadowRgb = cTint * shadowVis;
        } else {
            shadowVis = 0.85;
            shadowRgb = vec3(shadowVis);
        }
    }

    // Fresnel F0 + thin-film iridescence (Prism: gated to smooth/grazing so matte dirt stays crisp!).
    vec3 f0 = mix(vec3(matId == MAT_CRYSTAL ? 0.08 : 0.04), albedoLin, metal);
    f0 = mix(f0, vec3(0.032), puddle * (1.0 - metal));
    float irid = spIridescence();
    if (irid > 0.01) {
        vec3 iridCol = bsIridescence(nDotV * 1.65 + (worldPosMod.x + worldPosMod.z) * 0.028 + timeSec * 0.04);
        float graze = (1.0 - nDotV) * (1.0 - nDotV);
        float iridMask = (1.0 - rough * 0.68) * (0.28 + 0.72 * graze);
        f0 = mix(f0, clamp(f0 + iridCol * 0.28, vec3(0.04), vec3(0.92)), clamp(irid * iridMask, 0.0, 0.75));
    }

    float a = max(rough * rough, 0.0025);
    float a2 = a * a;
    vec3 H = safeNormalize(lightDir + V, N);
    float nDotH = max(dot(N, H), 0.0);
    float lDotH = max(dot(lightDir, H), 0.0);

    vec3 F = fresnelSchlick(lDotH, f0);
    vec3 kD = (vec3(1.0) - F) * (1.0 - metal);

    float celBands = spCelBands();
    vec3 directDiff = vec3(0.0);
    vec3 directSpec = vec3(0.0);

    if (celBands > 0.5) {
        float bands = max(floor(celBands + 0.5), 2.0);
        float scaled = (nDotL * shadowVis) * bands;
        float idx = floor(scaled);
        float fr = fract(scaled);
        float soft = (styleMode == STYLE_COMIC_POP) ? 0.08 : 0.22;
        float qLit = (idx + smoothstep(0.5 - soft, 0.5 + soft, fr)) / bands;
        vec3 sChroma = (shadowVis > 1e-3) ? (shadowRgb / shadowVis) : vec3(1.0);
        vec3 warmKey = (styleMode == STYLE_CEL_PAINTERLY) ? vec3(1.10, 1.02, 0.88) : vec3(1.0);
        directDiff = kD * albedoLin * BS_INV_PI * lightIrr * warmKey * sChroma * qLit;

        float specRaw = pow(nDotH, mix(64.0, 8.0, rough)) * shadowVis;
        float specBand = smoothstep(0.45, 0.58, specRaw) * (1.0 - rough * 0.78);
        directSpec = F * lightIrr * sChroma * (specBand * 0.85);
    } else {
        float fd = burleyDiffuse(nDotV, nDotL, lDotH, rough);
        directDiff = kD * albedoLin * (fd * nDotL) * lightIrr * shadowRgb;

        if (shadowVis > 0.001 && nDotL > 0.001) {
            float D = distGgx(nDotH, a2);
            float Vis = visSmithGgx(nDotV, nDotL, a2);
            vec3 specBrdf = min(D * Vis * F, vec3(16.0));
            float pbrSpecScale = bsHasFlag(BSV2_FLAG_FX_PBR) ? mix(0.32, 1.0, clamp(spPbrStrength(), 0.0, 1.5)) : 0.22;
            if (styleMode == STYLE_DIORAMA) pbrSpecScale *= (isFoliage ? 0.28 : 0.62);
            if (puddle > 0.01 || metal > 0.2) pbrSpecScale = max(pbrSpecScale, 1.0);
            directSpec = specBrdf * (nDotL * pbrSpecScale) * lightIrr * shadowRgb;
        }
    }

    // Snow & sand crisp micro-sparkle in direct sunlight.
    if ((matId == MAT_SNOW || matId == MAT_SAND) && shadowVis > 0.2 && nDotL > 0.1 && dist < 26.0) {
        vec3 spCell = floor(worldPosMod * 22.0);
        if (bsHash13(spCell) > 0.965) {
            vec3 spN = safeNormalize(bsHash33(spCell + 5.1) * 2.0 - 1.0 + N * 1.4, N);
            float glint = pow(max(dot(spN, H), 0.0), 96.0);
            float sFade = (1.0 - smoothstep(10.0, 26.0, dist)) * (matId == MAT_SNOW ? 2.2 : 0.85);
            directSpec += lightIrr * (glint * sFade * shadowVis);
        }
    }

    // Wrap-diffuse + backlit Subsurface Scattering.
    vec3 sssCol = vec3(0.0);
    float sssStr = spSssStrength();
    if (styleMode == STYLE_DIORAMA) sssStr *= 0.48;
    if (sss > 0.01 && sssStr > 0.01 && bsLuma(lightIrr) > 0.002) {
        float wrap = clamp((dot(N, lightDir) + 0.46) / 1.46, 0.0, 1.0);
        float back = pow(clamp(dot(V, -lightDir), 0.0, 1.0), isFoliage ? 3.2 : 4.5);
        vec3 sssTint = isFoliage ? (albedoLin * vec3(1.16, 1.28, 0.62))
                     : ((matId == MAT_SNOW || matId == MAT_ICE) ? vec3(0.55, 0.82, 1.0) * albedoLin
                     : albedoLin * vec3(1.16, 0.92, 0.78));
        float sssVis = isFoliage ? mix(0.24 * skyLight * skyLight, 1.0, shadowVis) : shadowVis;
        sssCol = sssTint * lightIrr * ((wrap * 0.14 + back * 0.36) * sss * sssStr * sssVis);
    }

    // ------------------------------------------------------------------------
    // Ambient, GTAO/SSGI & Playable Twilight/Night Sky-Hemisphere IBL
    // ------------------------------------------------------------------------
    bool wantGi = bsHasFlag(BSV2_FLAG_FX_GI) && bsHasFlag(BS_HOST_FLAG_HAS_HALF_DEPTH) && bs.ctrl.y > 0u;
    bool hasVol = bsHasFlag(BSV2_FLAG_FX_GODRAYS) && (bs.quality1.y > 0.5) && (fluid <= 1);
    vec4 gi = vec4(0.0, 0.0, 0.0, 1.0);
    vec4 volFogUp = vec4(0.0, 0.0, 0.0, 1.0);
    if (wantGi || hasVol) {
        upsampleGiAndVol(uv, linZ, N, wantGi, hasVol, gi, volFogUp);
        if (wantGi) {
            gi.rgb = sanitizeHdr(gi.rgb, 12.0);
            gi.a = sanitizeFloat(gi.a, 0.05, 1.0);
        }
    }
    if (!wantGi && bsHasFlag(BSV2_FLAG_FX_GI)) {
        gi.a = evalFastAo4(uv, linZ, rotPhi);
    }

    // Richer GTAO + vanillaAO in stepped block corners for sculpted 3D cliff relief!
    float aoStr = clamp(ppAoStrength(), 0.0, 2.5);
    if (styleMode == STYLE_DIORAMA) aoStr *= 1.25;
    if (styleMode == STYLE_PRISM)   aoStr = max(aoStr, 0.68);
    if (styleMode == STYLE_MIRAGE)  aoStr *= 1.18;
    float rawAo = pow(gi.a, 1.22) * mix(1.0, vanillaAo, 0.82);
    float combinedAo = clamp(mix(1.0, rawAo, clamp(aoStr * 0.92, 0.0, 1.0)), 0.08, 1.0);
    vec3 aoRgb = multiBounceAo(combinedAo, albedoLin);

    vec3 skyAmb = vec3(0.0);
    float skyVis = pow(max(skyLight, 0.0), 1.4);
    float hemi = clamp(N.y * 0.5 + 0.5, 0.0, 1.0);

    if (dim == 1) {
        vec3 nBase = max(bs.vanillaFogCol.rgb, vec3(0.065, 0.020, 0.014));
        skyAmb = mix(nBase * vec3(1.6, 1.0, 0.7) + vec3(0.05, 0.015, 0.006), nBase * 0.9 + vec3(0.04, 0.02, 0.02), hemi) * 1.45;
    } else if (dim == 2) {
        float flash = bsSaturate(bs.biomeWaterCol.w);
        skyAmb = mix(vec3(0.055, 0.036, 0.085), vec3(0.11, 0.072, 0.18), hemi) * (1.0 + flash * 1.8);
    } else {
        vec3 skyUp = sampleSkyLut(u10, vec3(0.0, 0.88, 0.0), sunDir).rgb;
        vec3 skyN = sampleSkyLut(u10, safeNormalize(vec3(N.x, max(N.y, 0.08), N.z), vec3(0.0, 1.0, 0.0)), sunDir).rgb;
        vec3 skyHor = sampleSkyLut(u10, safeNormalize(vec3(N.x + 0.001, 0.06, N.z), vec3(1.0, 0.06, 0.0)), sunDir).rgb;
        vec3 groundBounce = (skyHor * 0.24 + lightIrr * 0.042) * vec3(0.74, 0.76, 0.66);
        vec3 hemiSky = mix(groundBounce, mix(skyN, skyUp, 0.48) * 0.72, smoothstep(0.0, 1.0, hemi));

        // Rich, luminous, playable golden-hour, twilight, and night sky-hemisphere floors
        // so the sun->moon handoff and night terrain NEVER crush to RGB(0,0,0)!
        float goldenW = smoothstep(-0.08, 0.04, sunDir.y) * (1.0 - smoothstep(0.12, 0.30, sunDir.y));
        float twT = (sunDir.y + 0.06) / 0.16;
        float twilightW = exp(-twT * twT);
        float nightW = 1.0 - smoothstep(-0.18, 0.06, sunDir.y);

        vec3 goldenFill = mix(vec3(0.26, 0.18, 0.17), vec3(0.15, 0.19, 0.36), hemi);
        vec3 twilightFill = mix(vec3(0.13, 0.09, 0.17), vec3(0.08, 0.10, 0.23), hemi);
        // True moody, readable deep-sapphire moonlit night (~50% darker than v3!).
        vec3 nightFill = mix(vec3(0.030, 0.046, 0.098), vec3(0.044, 0.072, 0.155), hemi);
        vec3 minSkyFill = nightFill * nightW + twilightFill * (twilightW * 0.72) + goldenFill * (goldenW * 0.60);

        // Per-style ambient floors (sleek Blade Runner / brooding Bloodborne / PSX / Kodak Vision3!).
        if (styleMode == STYLE_NEON_RAIN) {
            vec3 noirFloor = mix(vec3(0.11, 0.05, 0.15), vec3(0.055, 0.16, 0.25), hemi);
            minSkyFill = max(minSkyFill, noirFloor);
        } else if (styleMode == STYLE_ASHEN_HOLLOW) {
            // Dark slate-charcoal shadows so crimson sky & rim light sculpt dramatically!
            vec3 ashFloor = mix(vec3(0.068, 0.046, 0.058), vec3(0.095, 0.102, 0.140), hemi);
            minSkyFill = max(minSkyFill * 0.65, ashFloor);
        } else if (styleMode == STYLE_CATHODE_98) {
            vec3 psxFloor = mix(vec3(0.10, 0.13, 0.22), vec3(0.15, 0.19, 0.30), hemi);
            minSkyFill = max(minSkyFill, psxFloor);
        } else if (styleMode == STYLE_HALCYON_35) {
            vec3 filmFloor = mix(vec3(0.08, 0.15, 0.18), vec3(0.11, 0.20, 0.25), hemi);
            minSkyFill = max(minSkyFill, filmFloor * (0.45 + 0.55 * max(twilightW, nightW)));
        } else if (styleMode == STYLE_BOREALIS) {
            vec3 borFloor = mix(vec3(0.042, 0.092, 0.140), vec3(0.050, 0.125, 0.205), hemi);
            minSkyFill = max(minSkyFill * 0.75, borFloor * nightW);
        }
        hemiSky = max(hemiSky, minSkyFill);

        // Shadow contrast & cool-vs-warm shadow tinting (never muddy grey!).
        float shBoost = clamp(ppShadowBoost(), 0.0, 2.0);
        float ambScale = mix(1.16, 0.64, clamp(shBoost * 0.65, 0.0, 1.0)) * spAmbientBoost();
        if (styleMode == STYLE_MIRAGE) ambScale *= 0.62;
        if (styleMode == STYLE_PRISM)  ambScale *= 0.76;
        if (styleMode == STYLE_ASHEN_HOLLOW) ambScale = clamp(ambScale * 0.72, 0.48, 0.72);
        if (styleMode == STYLE_NEON_RAIN) ambScale = clamp(ambScale * 0.85, 0.58, 0.88);

        if (celBands > 0.5 || spShadowTintStrength() > 0.01) {
            vec3 coolTint = (styleMode == STYLE_CEL_PAINTERLY) ? vec3(0.68, 0.72, 1.34) // soft periwinkle-lavender
                          : ((styleMode == STYLE_PRISM) ? vec3(0.72, 0.58, 1.36)        // rich lavender-indigo
                          : ((styleMode == STYLE_SUMI_E) ? vec3(0.70, 0.80, 1.18)
                          : ((styleMode == STYLE_COMIC_POP) ? vec3(0.62, 0.66, 1.38)
                          : ((styleMode == STYLE_MIRAGE) ? vec3(0.96, 0.62, 0.42)       // deep burnt-umber!
                          : ((styleMode == STYLE_HALCYON_35) ? vec3(0.68, 1.02, 1.12)   // Kodak Vision3 emerald-teal!
                          : vec3(0.76, 0.88, 1.24))))));                                // crisp cool sky-blue (Solstice!)
            float stAmt = clamp(max(spShadowTintStrength() * 0.58, celBands > 0.5 ? 0.52 : 0.0), 0.0, 0.78);
            if (styleMode == STYLE_NEON_RAIN || styleMode == STYLE_ASHEN_HOLLOW) stAmt *= 0.45;
            hemiSky = mix(hemiSky, vec3(bsLuma(hemiSky)) * coolTint, stAmt * (1.0 - shadowVis * 0.70));
        }

        // Sculpted 3D directional relief on shaded cliffs (+Y > N/S > E/W > -Y + subtle warm/cool bounce!).
        float faceRead = 1.0;
        vec3 faceTint = vec3(1.0);
        if (!isFoliage) {
            float upW = clamp(geoN.y, 0.0, 1.0);
            float dnW = clamp(-geoN.y, 0.0, 1.0);
            float sideBase = mix(0.68, 0.86, abs(geoN.z)); // crisp N/S vs E/W block-step separation
            faceRead = mix(sideBase, 1.14, upW);
            faceRead = mix(faceRead, 0.54, dnW);
            vec2 sunHor = safeNormalize2(sunDir.xz, vec2(1.0, 0.0));
            float towardSun = dot(geoN.xz, sunHor);
            faceRead *= (1.0 + 0.10 * towardSun);
            faceTint = mix(vec3(0.93, 0.97, 1.06), vec3(1.06, 1.00, 0.93), towardSun * 0.5 + 0.5);
        } else {
            faceRead = 0.86 + 0.24 * hemi;
        }

        skyAmb = hemiSky * faceTint * (skyVis * ambScale * faceRead);

        // Minimal playable cave ambient (moody yet readable!).
        skyAmb += vec3(0.011, 0.014, 0.022) * (0.65 + 0.35 * hemi);
    }

    float nv = bsSaturate(bs.env2.x);
    if (nv > 0.001) skyAmb += vec3(0.32, 0.42, 0.38) * nv;

    vec3 ambientDiff = albedoLin * (1.0 - metal) * (skyAmb * aoRgb + gi.rgb * (spGiStrength() * 0.72));

    // ------------------------------------------------------------------------
    // Real Colored Voxel Blocklight + Handheld Light + BsLights (up to 31)
    // ------------------------------------------------------------------------
    float colLightStr = spColoredLightStrength();
    if (styleMode == STYLE_NEON_RAIN) colLightStr *= 1.45;

    vec3 warmTorch = vec3(1.0, 0.56, 0.21);
    vec3 blChroma = warmTorch;
    if (bsHasFlag(BSV2_FLAG_FX_COLORED_LIGHT) && bsHasFlag(BS_HOST_FLAG_HAS_EMITTERS) && bs.voxelOrigin.w > 0.5 && blockLight > 0.005) {
        vec4 vl = sampleVoxelLight(u14, worldRel + geoN * 0.35, bs.voxelOrigin.xyz);
        float vlMax = max(vl.r, max(vl.g, vl.b));
        if (vlMax > 0.002) {
            float w = smoothstep(0.003, 0.055, vlMax) * clamp(colLightStr, 0.0, 1.0);
            blChroma = mix(warmTorch, vl.rgb / vlMax, w);
        }
    }
    float bl2 = blockLight * blockLight;
    float blIntensity = bl2 * (0.36 + 2.05 * bl2) * max(colLightStr, 0.35);
    if (styleMode == STYLE_ASHEN_HOLLOW) {
        blChroma = mix(blChroma, blChroma * vec3(1.36, 0.68, 0.48), 0.55);
        blIntensity *= 1.45;
    }
    vec3 blockDiff = albedoLin * (1.0 - metal) * blChroma * blIntensity * mix(vec3(1.0), aoRgb, 0.55);

    if (bs.heldLight.w > 0.005 && dist < 16.0) {
        float rNorm = dist * (1.0 / 16.0);
        float rn2 = rNorm * rNorm;
        float win = max(1.0 - rn2 * rn2, 0.0);
        float atten = (win * win) / (1.0 + dist * dist * 0.14);
        blockDiff += albedoLin * (1.0 - metal) * max(bs.heldLight.rgb, vec3(0.0)) * (bs.heldLight.w * 2.4 * atten * (0.25 + 0.75 * nDotV));
    }

    vec3 pointSpec = vec3(0.0);
    vec3 pointDiff = vec3(0.0);
    uint lightCount = min(bsLights.lightHeader.x, 31u);
    if (lightCount > 0u && bsHasFlag(BSV2_FLAG_FX_COLORED_LIGHT) && (blockLight > 0.01 || dist < 28.0) && (rough <= 0.85 || dist < 16.0)) {
        float wallGate = clamp(0.18 + blockLight * 1.15, 0.18, 1.0);
        float pa2 = max(a2, 0.006);
        bool wantSpec = rough < 0.58;
        for (uint i = 0u; i < lightCount; i++) {
            vec4 pr = bsLights.lights[i].posRadius;
            vec3 toL = pr.xyz - worldRel;
            float d2 = dot(toL, toL);
            float rad = max(pr.w, 0.5);
            float r2 = rad * rad;
            if (d2 >= r2 || d2 < 1e-4) continue;
            float rn2 = d2 / r2;
            if (!wantSpec && rn2 > 0.45) continue;
            vec3 L = toL * inversesqrt(d2);
            float pNdL = max(dot(N, L), 0.0);
            if (pNdL <= 0.001) continue;

            float win = max(1.0 - rn2 * rn2, 0.0);
            float atten = (win * win) / (1.0 + d2 * 0.35);
            vec4 ci = bsLights.lights[i].colorIntensity;
            vec3 lRad = max(ci.rgb, vec3(0.0)) * (ci.w * atten * colLightStr * wallGate);
            // voxelLight already provides broad diffuse; keep only a crisp close diffuse kick.
            if (rn2 < 0.45) {
                pointDiff += albedoLin * (1.0 - metal) * lRad * (pNdL * 0.30);
            }

            if (wantSpec) {
                vec3 pH = safeNormalize(L + V, N);
                float pD = distGgx(max(dot(N, pH), 0.0), pa2);
                float pV = visSmithGgx(nDotV, pNdL, pa2);
                vec3 pF = fresnelSchlick(max(dot(L, pH), 0.0), f0);
                pointSpec += min(pD * pV * pF, vec3(10.0)) * lRad * (pNdL * 1.35);
            }
        }
    }

    // ------------------------------------------------------------------------
    // Specular IBL + Wet-Puddle / Metal / Crystal SSR
    // ------------------------------------------------------------------------
    vec3 envSpec = vec3(0.0);
    // Softly increase effective roughness at far distance to prevent 1px grazing cliff glints.
    float envRough = clamp(rough + smoothstep(70.0, 170.0, dist) * 0.35, 0.04, 1.0);
    if (envRough < 0.60 || metal > 0.15 || puddle > 0.01) {
        vec3 R = reflect(-V, N);
        vec3 Fenv = fresnelSchlickRoughness(nDotV, f0, envRough);
        float maxF = max(Fenv.r, max(Fenv.g, Fenv.b));
        vec3 skyRefl = vec3(0.0);
        if (dim == 0) {
            vec3 rSky = safeNormalize(vec3(R.x, max(R.y, 0.02), R.z), vec3(0.0, 1.0, 0.0));
            skyRefl = sampleSkyLut(u10, rSky, sunDir).rgb;
            if (R.y > 0.04 && bsHasFlag(BSV2_FLAG_FX_CLOUDS) && spCloudMode() != CLOUD_OFF) {
                vec4 rc = bs.viewProj * vec4(R, 0.0);
                if (rc.w > 0.05) {
                    vec2 ruv = (rc.xy / rc.w) * 0.5 + 0.5;
                    if (ruv.x > 0.0 && ruv.x < 1.0 && ruv.y > 0.0 && ruv.y < 1.0 && textureLod(u6, ruv, 0.0).r <= 1e-6) {
                        vec4 cl = textureLod(u12, ruv, 0.0);
                        skyRefl = skyRefl * cl.a + sanitizeHdr(cl.rgb, 16.0);
                    }
                }
            }
            if (styleMode == STYLE_NEON_RAIN) skyRefl *= 1.65;
            skyRefl *= skyVis;
        } else {
            skyRefl = skyAmb * 0.85;
        }
        skyRefl += blChroma * (blIntensity * 0.20 * (1.0 - skyVis * 0.6));

        int ssrSteps = int(floor(bs.quality1.z + 0.5));
        if (bsHasFlag(BSV2_FLAG_FX_SSR) && envRough < 0.26 && maxF >= 0.05 && dist < 80.0 && bs.ctrl.w == 1u && ssrSteps >= 12) {
            int wetSteps = (bs.ctrl.y <= 2u) ? 8 : ((bs.ctrl.y == 3u) ? 12 : 16);
            vec4 ssr = traceOpaqueSsr(worldRel + geoN * 0.03, R, envRough, jitter, min(ssrSteps, wetSteps));
            skyRefl = mix(skyRefl, ssr.rgb, ssr.a);
        }

        float specOcc = clamp(pow(nDotV + combinedAo, exp2(-16.0 * envRough - 1.0)) - 1.0 + combinedAo, 0.1, 1.0);
        float smoothGate = (1.0 - envRough * envRough) * ((puddle > 0.01 || styleMode == STYLE_NEON_RAIN) ? 1.35 : 0.82);
        if (styleMode == STYLE_DIORAMA && isFoliage) smoothGate *= 0.35;
        envSpec = skyRefl * Fenv * (specOcc * smoothGate);
    }

    // ------------------------------------------------------------------------
    // Fresnel Rim Lighting (Ashen Hollow, Neon Rain, Borealis, Sunlit Meadow, Comic Pop)
    // ------------------------------------------------------------------------
    vec3 rimCol = vec3(0.0);
    float rimStr = spRimStrength();
    if (rimStr > 0.01 && dist < 130.0 && (isEntity || isFoliage || styleMode == STYLE_ASHEN_HOLLOW || styleMode == STYLE_NEON_RAIN || styleMode == STYLE_BOREALIS || celBands > 0.5)) {
        float rim = pow(clamp(1.0 - nDotV, 0.0, 1.0), 3.0);
        if (celBands > 0.5) rim = smoothstep(0.38, 0.62, rim);
        float distGate = 1.0 - smoothstep(55.0, 130.0, dist);
        float rimGate = (isEntity ? 1.0 : ((styleMode == STYLE_ASHEN_HOLLOW || styleMode == STYLE_NEON_RAIN) ? 0.58 : 0.36))
                      * (0.30 + 0.70 * max(skyLight, shadowVis)) * distGate;
        vec3 rTint = spRimRgb();
        if (max(rTint.r, max(rTint.g, rTint.b)) < 0.01) rTint = vec3(0.9, 0.92, 1.0);
        float rimEnergy = (styleMode == STYLE_ASHEN_HOLLOW || styleMode == STYLE_NEON_RAIN) ? 0.62 : (0.28 + 0.28 * bsLuma(lightIrr));
        if (styleMode == STYLE_DIORAMA) rimEnergy *= 0.45;
        rimCol = srgbToLinear(rTint) * (rim * rimStr * rimGate * rimEnergy);
    }

    // ------------------------------------------------------------------------
    // Emissive HDR & Bioluminescence
    // ------------------------------------------------------------------------
    float emBoost = spEmissiveBoost();
    float emScale = (styleMode == STYLE_NEON_RAIN) ? 4.8 : ((styleMode == STYLE_ASHEN_HOLLOW) ? 6.2 : 4.6);
    vec3 emissiveCol = albedoLin * (emissive * emBoost * emScale);
    if (matId == MAT_ORE_EMISSIVE && emissive > 0.05) {
        emissiveCol *= (0.88 + 0.18 * sin(timeSec * 2.1 + worldPosMod.x * 0.7 + worldPosMod.z * 0.5)) * 0.80;
    }

    float biolum = spBiolumStrength();
    if (styleMode == STYLE_BOREALIS) biolum = max(biolum, 1.0);
    if (biolum > 0.01) {
        float pulse = 0.72 + 0.28 * sin(timeSec * 1.9 + dot(worldPosMod, vec3(0.45, 0.3, 0.52)));
        float nightOnly = 1.0 - smoothstep(-0.12, 0.16, sunDir.y);
        vec3 bioTint = mix(vec3(0.06, 0.98, 0.82), vec3(0.55, 0.22, 1.08), 0.5 + 0.5 * sin(worldPosMod.x * 0.3 + timeSec));
        if (matId == MAT_BIOLUM) {
            vec3 glowCol = (styleMode == STYLE_BOREALIS) ? mix(albedoLin * 1.4, bioTint, 0.65) : mix(albedoLin * 1.6, bioTint, 0.25);
            emissiveCol += glowCol * (biolum * pulse * max(emissive, 0.35) * 2.2);
        } else if (matId == MAT_ORE_EMISSIVE && emissive > 0.08) {
            vec3 oreGlow = (styleMode == STYLE_BOREALIS) ? mix(albedoLin * 1.6, bioTint, 0.52) : albedoLin * 1.5;
            emissiveCol += oreGlow * (biolum * pulse * emissive * 1.8);
        } else if (isFoliage && (styleMode == STYLE_BOREALIS || (biolum > 0.65 && nightOnly > 0.05))) {
            // Subtle nocturnal bioluminescent shimmer (never washes out daytime Prism leaves!).
            float shimmer = pow(clamp(1.0 - nDotV, 0.0, 1.0), 2.6) * smoothstep(0.48, 0.86, textureLod(u15, worldPosMod.xz * 0.14, 0.0).g);
            float fGain = (styleMode == STYLE_BOREALIS) ? 0.34 : 0.16;
            emissiveCol += vec3(0.05, 0.78, 0.86) * (shimmer * biolum * pulse * max(nightOnly, styleMode == STYLE_BOREALIS ? 0.35 : 0.0) * fGain);
        }
    }

    vec3 col = directDiff + directSpec + sssCol + ambientDiff + blockDiff + pointDiff + pointSpec + envSpec + rimCol + emissiveCol;

    // ------------------------------------------------------------------------
    // Submerged / Fluid-in-Camera Fog & 2-Tap Caustics, OR Aerial + VolFog
    // ------------------------------------------------------------------------
    if (fluid == 1) {
        float causStr = spWaterCaustics();
        if (causStr > 0.01 && dim == 0 && skyLight > 0.05 && dist < 42.0) {
            vec2 cPos = worldPosMod.xz - lightDir.xz * (worldPosMod.y / max(lightDir.y, 0.35));
            vec3 caus = evalCausticsFast(u15, cPos, timeSec, spWaterMode() == WATER_IRIDESCENT ? 1.0 : 0.0);
            float dayGate = mix(0.14 * clamp(bs.moonDir.w, 0.2, 1.0), 1.0, isDay);
            float cMask = clamp(geoN.y * 0.85 + 0.15, 0.0, 1.0) * smoothstep(0.0, 0.35, max(dot(geoN, lightDir), 0.0))
                        * skyVis * (0.20 + 0.80 * shadowVis) * (1.0 - smoothstep(22.0, 42.0, dist)) * dayGate;
            col += albedoLin * lightIrr * caus * (cMask * causStr * 0.48);
        }
        float clarity = spWaterClarity() * 1.45 * (0.75 + 0.45 * bsSaturate(bs.env4.w));
        vec3 transW = exp(-(vec3(0.28, 0.095, 0.052) / clarity) * dist);
        vec3 uwFog = vec3(0.012, 0.085, 0.15) * (0.25 + 0.75 * bs.env1.y) * (0.35 + 0.65 * isDay);
        col = col * transW + uwFog * (vec3(1.0) - transW);
        if (hasVol) {
            col = col * clamp(volFogUp.a, 0.0, 1.0) + sanitizeHdr(volFogUp.rgb, 12.0);
        }
    } else if (fluid == 2) {
        col = mix(col, vec3(1.45, 0.28, 0.03), 1.0 - exp(-dist * 1.15));
    } else if (fluid == 3) {
        col = mix(col, vec3(0.42, 0.54, 0.68), 1.0 - exp(-dist * 0.72));
    } else {
        col = bsApplyAerialPerspective(col, worldRel, u10, sunDir, !hasVol);
        if (hasVol) {
            col = col * clamp(volFogUp.a, 0.0, 1.0) + sanitizeHdr(volFogUp.rgb, 12.0);
        }
    }

    if (blindness > 0.001) col *= (1.0 - smoothstep(1.5, 5.5, dist) * blindness);
    if (darkness > 0.001)  col *= (1.0 - smoothstep(4.0, 16.0, dist) * darkness * 0.92);

    outHdr = vec4(sanitizeHdr(col, 64.0), 1.0);
}