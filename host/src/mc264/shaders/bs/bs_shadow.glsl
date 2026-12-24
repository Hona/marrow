#ifndef BS_SHADOW_GLSL
#define BS_SHADOW_GLSL

// Reversed-Z Cascaded Shadow Maps (1/2/4 cascades, uniform atlas rect),
// texel-size-scaled bias (zero acne on 1024^2 Flash, razor-tight on 2048^2 Crimson/Overdrive),
// fast-accept/fast-reject PCSS & PCF (full kernel only on actual penumbra edges!),
// IGN-dithered cascade transitions under TAA, colored shadows, and contact shadows.
// Requires bs_common.glsl (with BsFrame) and bs_noise.glsl included first.

// Single-tap bilinear-filtered reversed-Z shadow test using textureGather (1 fetch = 4 texels).
// Returns 1.0 when LIT (recvZ + bias >= sampledShadowZ), 0.0 when SHADOWED.
float bsShadowGatherBilinear(
    sampler2D shadowAtlas,
    vec2 atlasUv,
    vec2 uvMin,
    vec2 uvMax,
    vec2 atlasSize,
    float recvZ,
    float bias
) {
    vec2 cuv = clamp(atlasUv, uvMin, uvMax);
    vec2 tc = cuv * atlasSize - 0.5;
    vec2 f = fract(tc);
    vec4 g = textureGather(shadowAtlas, (floor(tc) + 1.0) / atlasSize, 0);
    vec4 lit = step(g, vec4(recvZ + bias));
    return mix(mix(lit.w, lit.z, f.x), mix(lit.x, lit.y, f.x), f.y);
}

// Fast 1-tap shadow visibility for volumetric fog & underwater caustics.
float bsSampleShadowFast(sampler2D shadowAtlas, vec3 worldRel) {
    if (!bsHasFlag(BSV2_FLAG_FX_SHADOWS)) return 1.0;
    int count = clamp(int(floor(bs.shadowInfo.z + 0.5)), 0, 4);
    if (count <= 0) return 1.0;

    vec2 invAtlas = 1.0 / max(bs.shadowInfo.xy, vec2(1.0));
    for (int c = 0; c < count; c++) {
        vec4 clip = bs.shadowViewProj[c] * vec4(worldRel, 1.0);
        vec3 ndc = clip.xyz / max(abs(clip.w), 1e-6);
        if (abs(ndc.x) < 0.985 && abs(ndc.y) < 0.985 && ndc.z >= 0.0 && ndc.z <= 1.0) {
            vec4 rect = bs.shadowAtlasRect[c];
            vec2 uv = clamp(rect.xy + (ndc.xy * 0.5 + 0.5) * rect.zw, rect.xy + invAtlas, rect.xy + rect.zw - invAtlas);
            float sz = textureLod(shadowAtlas, uv, 0.0).r;
            return (ndc.z + 0.0010 >= sz) ? 1.0 : 0.0;
        }
    }
    return 1.0;
}

// Compute cascade-projected shadow coords and texel-world-size-scaled biases.
void bsCascadeSetup(
    int c,
    vec3 worldRel,
    vec3 geoNormal,
    vec3 lightDir,
    float nDotL,
    bool isFoliage,
    out vec2 centerUv,
    out vec2 uvMin,
    out vec2 uvMax,
    out float recvZ,
    out float slopeBias,
    out bool inRange
) {
    vec2 atlasSize = max(bs.shadowInfo.xy, vec2(1.0));
    vec2 invAtlas = 1.0 / atlasSize;
    vec4 rect = bs.shadowAtlasRect[c];
    float tilePx = max(rect.z * atlasSize.x, 64.0);
    float radiusM = max(bs.shadowSplits[c], 8.0);
    // Exact cascade texel world size: ~0.188m on 1024^2 Flash, ~0.037m on 2048^2 Crimson c0.
    float texelWorldM = (2.0 * radiusM) / tilePx;

    float sinTheta = sqrt(max(1.0 - nDotL * nDotL, 0.0));
    float normalBias = texelWorldM * (isFoliage ? 0.42 : (0.78 + 1.15 * sinTheta));
    vec3 biasedPos = worldRel + geoNormal * normalBias + lightDir * (texelWorldM * 0.25);

    vec4 clip = bs.shadowViewProj[c] * vec4(biasedPos, 1.0);
    vec3 ndc = clip.xyz / max(abs(clip.w), 1e-6);
    inRange = (ndc.z >= 0.0 && ndc.z <= 1.0);
    recvZ = ndc.z;
    centerUv = rect.xy + (ndc.xy * 0.5 + 0.5) * rect.zw;
    uvMin = rect.xy + invAtlas * 1.5;
    uvMax = rect.xy + rect.zw - invAtlas * 1.5;

    // Scale receiver bias automatically by texelWorldM so 1024^2 Flash has zero acne!
    float texelScale = clamp(texelWorldM / 0.038, 0.80, 6.0);
    slopeBias = (0.00028 + 0.00072 * sinTheta) * texelScale;
    if (isFoliage) slopeBias *= 1.45;
}

// Cheap 4-tap bilinear PCF (used for backlit foliage SSS & non-TAA cascade cross-fade).
float bsEvalCascadePcf4(
    sampler2D shadowAtlas,
    int c,
    vec3 worldRel,
    vec3 geoNormal,
    vec3 lightDir,
    float nDotL,
    float rotPhi,
    bool isFoliage
) {
    vec2 centerUv, uvMin, uvMax;
    float recvZ, slopeBias;
    bool inRange;
    bsCascadeSetup(c, worldRel, geoNormal, lightDir, nDotL, isFoliage, centerUv, uvMin, uvMax, recvZ, slopeBias, inRange);
    if (!inRange) return 1.0;

    vec2 atlasSize = max(bs.shadowInfo.xy, vec2(1.0));
    vec2 invAtlas = 1.0 / atlasSize;
    float radPx = 1.25;
    float sum = 0.0;
    for (int i = 0; i < 4; i++) {
        vec2 off = vogelDisk(i, 4, rotPhi) * (radPx * invAtlas);
        sum += bsShadowGatherBilinear(shadowAtlas, centerUv + off, uvMin, uvMax, atlasSize, recvZ, slopeBias * 1.15);
    }
    return sum * 0.25;
}

// Evaluate one cascade with fast-accept/fast-reject PCSS or Vogel-disk textureGather PCF.
float bsEvalCascadeShadow(
    sampler2D shadowAtlas,
    int c,
    vec3 worldRel,
    vec3 geoNormal,
    vec3 lightDir,
    float nDotL,
    float rotPhi,
    int taps,
    bool usePcss,
    float softness,
    bool isFoliage
) {
    vec2 centerUv, uvMin, uvMax;
    float recvZ, slopeBias;
    bool inRange;
    bsCascadeSetup(c, worldRel, geoNormal, lightDir, nDotL, isFoliage, centerUv, uvMin, uvMax, recvZ, slopeBias, inRange);
    if (!inRange) return 1.0;

    vec2 atlasSize = max(bs.shadowInfo.xy, vec2(1.0));
    vec2 invAtlas = 1.0 / atlasSize;
    float softMul = mix(0.65, 1.85, clamp(softness * 0.5, 0.0, 1.0));
    float filterPx = (1.30 + (taps > 8 ? 0.55 : 0.0)) * softMul / (1.0 + float(c) * 0.28);

    // Fernando (2005) PCSS with ALL-LIT and ALL-BLOCKED fast early-out!
    // Crimson c0 spans 38 m (2048^2); restrict PCSS to c==0 on Crimson, c<=1 on Overdrive.
    bool doPcss = usePcss && (c == 0 || (c == 1 && bs.ctrl.y >= 4u));
    if (doPcss) {
        float searchPx = clamp(5.2 * softMul / (1.0 + float(c) * 0.55), 2.0, 9.5);
        float blockerSum = 0.0;
        float blockerCnt = 0.0;
        float bThresh = recvZ + slopeBias * 1.4;
        const int BLOCKER_TAPS = 6;
        for (int i = 0; i < BLOCKER_TAPS; i++) {
            vec2 off = vogelDisk(i, BLOCKER_TAPS, rotPhi + 1.1) * (searchPx * invAtlas);
            float sz = textureLod(shadowAtlas, clamp(centerUv + off, uvMin, uvMax), 0.0).r;
            if (sz > bThresh) {
                blockerSum += sz;
                blockerCnt += 1.0;
            }
        }
        // Check center texel too so thin 1-block fence shadows are never skipped.
        float cSz = textureLod(shadowAtlas, clamp(centerUv, uvMin, uvMax), 0.0).r;
        if (cSz > bThresh) {
            blockerSum += cSz;
            blockerCnt += 1.0;
        }
        if (blockerCnt < 0.5) return 1.0; // Fully lit: skip entire 16-24 tap PCF!
        if (blockerCnt > 6.5) return 0.0; // Deep umbra: skip entire 16-24 tap PCF!

        float avgBlockerZ = blockerSum / blockerCnt;
        float penumbra = clamp(max(avgBlockerZ - recvZ, 0.0) * 145.0 * softMul, 0.0, 1.0);
        filterPx = mix(0.85, searchPx * 1.12, penumbra);
    }

    int nTaps = clamp(taps, 4, 24);

    // Fast-accept / fast-reject 4-tap outer probe for non-PCSS PCF when nTaps >= 8.
    if (!doPcss && nTaps >= 8) {
        float probe = 0.0;
        for (int i = 0; i < 4; i++) {
            float a = rotPhi + float(i) * BS_HALF_PI;
            vec2 off = vec2(cos(a), sin(a)) * (filterPx * 0.85 * invAtlas);
            probe += bsShadowGatherBilinear(shadowAtlas, centerUv + off, uvMin, uvMax, atlasSize, recvZ, slopeBias * 1.15);
        }
        if (probe >= 3.998) return 1.0;
        if (probe <= 0.002) return 0.0;
        float sum = probe;
        int rem = nTaps - 4;
        for (int i = 0; i < rem; i++) {
            vec2 d = vogelDisk(i, rem, rotPhi + 0.7);
            float tapBias = slopeBias * (1.0 + length(d) * filterPx * 0.12);
            sum += bsShadowGatherBilinear(shadowAtlas, centerUv + d * (filterPx * invAtlas), uvMin, uvMax, atlasSize, recvZ, tapBias);
        }
        return sum / float(nTaps);
    }

    float sum = 0.0;
    for (int i = 0; i < nTaps; i++) {
        vec2 d = vogelDisk(i, nTaps, rotPhi);
        float tapBias = slopeBias * (1.0 + length(d) * filterPx * 0.12);
        sum += bsShadowGatherBilinear(shadowAtlas, centerUv + d * (filterPx * invAtlas), uvMin, uvMax, atlasSize, recvZ, tapBias);
    }
    return sum / float(nTaps);
}

// Full CSM shadow evaluation with deep-cave & back-face early-outs and 10% cascade transition.
float bsSampleCsmShadow(
    sampler2D shadowAtlas,
    vec3 worldRel,
    vec3 geoNormal,
    vec3 lightDir,
    float skyLight,
    float jitter,
    bool isFoliage
) {
    // Deep-cave early-out (prevents ceiling leaks and saves all shadow fetches underground!).
    if (skyLight < 0.015) return 0.0;

    if (!bsHasFlag(BSV2_FLAG_FX_SHADOWS)) {
        return smoothstep(0.15, 0.92, skyLight);
    }
    int count = clamp(int(floor(bs.shadowInfo.z + 0.5)), 0, 4);
    if (count <= 0) {
        return smoothstep(0.15, 0.92, skyLight);
    }

    float nDotL = max(dot(geoNormal, lightDir), 0.0);
    if (!isFoliage && nDotL <= 0.0005) {
        return 0.0;
    }

    // Pick tightest cascade containing worldRel.
    int c0 = -1;
    float edge0 = 1.0;
    for (int c = 0; c < count; c++) {
        vec4 clip = bs.shadowViewProj[c] * vec4(worldRel, 1.0);
        vec2 ndc = clip.xy / max(abs(clip.w), 1e-6);
        float m = max(abs(ndc.x), abs(ndc.y));
        if (m < 0.97) {
            c0 = c;
            edge0 = m;
            break;
        }
    }

    float farFallback = smoothstep(0.35, 0.95, skyLight);
    if (c0 < 0) return farFallback;

    float rotPhi = jitter * BS_TWO_PI;
    float caveGate = smoothstep(0.015, 0.085, skyLight);

    // Backlit foliage SSS only needs a cheap 4-tap PCF (never 16/24-tap PCSS!).
    if (isFoliage && nDotL <= 0.02) {
        return bsEvalCascadePcf4(shadowAtlas, c0, worldRel, geoNormal, lightDir, 0.25, rotPhi, true) * caveGate;
    }

    int taps = int(floor(bs.quality0.x + 0.5));
    bool usePcss = (bs.quality0.y > 0.5) && !isFoliage;
    if (isFoliage) taps = min(taps, 6);
    float softness = spShadowSoftness();

    // 10% cascade transition band: IGN-dithered under TAA (zero double-PCSS!).
    float blend = smoothstep(0.87, 0.97, edge0);
    bool taaOn = bsHasFlag(BSV2_FLAG_FX_TAA) && (bs.ctrl.y > 0u);
    bool ditheredNext = false;
    if (taaOn && blend > 0.005 && c0 + 1 < count) {
        if (jitter < blend) {
            c0 += 1;
            ditheredNext = true;
        }
        blend = 0.0;
    }

    float s0 = bsEvalCascadeShadow(shadowAtlas, c0, worldRel, geoNormal, lightDir, nDotL, rotPhi, taps, usePcss && !ditheredNext, softness, isFoliage);

    if (blend > 0.005) {
        if (c0 + 1 < count) {
            float s1 = bsEvalCascadePcf4(shadowAtlas, c0 + 1, worldRel, geoNormal, lightDir, nDotL, rotPhi + 2.3, isFoliage);
            s0 = mix(s0, s1, blend);
        } else {
            s0 = mix(s0, farFallback, blend);
        }
    }

    float maxDist = max(bs.shadowInfo.w, 32.0);
    float distFade = smoothstep(maxDist * 0.85, maxDist, length(worldRel));
    return mix(s0, farFallback, distFade) * caveGate;
}

// Colored translucent shadow tint (stained glass, water, ice) from RGBA16_FLOAT colorShadowTex.
vec3 bsSampleColorShadow(sampler2D colorShadowTex, vec3 worldRel, vec3 geoNormal) {
    if (bs.vanillaFogCol.w <= 0.5 || !bsHasFlag(BSV2_FLAG_FX_SHADOWS)) {
        return vec3(1.0);
    }
    vec3 p = worldRel + geoNormal * 0.08;
    vec4 clip = bs.colorShadowViewProj * vec4(p, 1.0);
    vec3 ndc = clip.xyz / max(abs(clip.w), 1e-6);
    if (abs(ndc.x) >= 0.985 || abs(ndc.y) >= 0.985 || ndc.z < 0.0 || ndc.z > 1.0) {
        return vec3(1.0);
    }
    ivec2 sz = textureSize(colorShadowTex, 0);
    if (sz.x <= 1) return vec3(1.0);

    vec2 uv = ndc.xy * 0.5 + 0.5;
    vec2 tc = uv * vec2(sz) - 0.5;
    ivec2 i0 = clamp(ivec2(floor(tc)), ivec2(0), sz - 2);
    vec2 f = clamp(tc - vec2(i0), vec2(0.0), vec2(1.0));
    float recvZ = ndc.z + 0.0012;

    vec4 c00 = texelFetch(colorShadowTex, i0, 0);
    vec4 c10 = texelFetch(colorShadowTex, i0 + ivec2(1, 0), 0);
    vec4 c01 = texelFetch(colorShadowTex, i0 + ivec2(0, 1), 0);
    vec4 c11 = texelFetch(colorShadowTex, i0 + ivec2(1, 1), 0);

    vec3 t00 = (c00.a > recvZ) ? c00.rgb : vec3(1.0);
    vec3 t10 = (c10.a > recvZ) ? c10.rgb : vec3(1.0);
    vec3 t01 = (c01.a > recvZ) ? c01.rgb : vec3(1.0);
    vec3 t11 = (c11.a > recvZ) ? c11.rgb : vec3(1.0);

    vec3 tint = mix(mix(t00, t10, f.x), mix(t01, t11, f.x), f.y);
    float edgeFade = 1.0 - smoothstep(0.88, 0.985, max(abs(ndc.x), abs(ndc.y)));
    return mix(vec3(1.0), bsSaturate3(tint), edgeFade);
}

// Short-range screen-space contact shadow (8 steps, crisp grass/fence/stair grounding).
float bsEvalContactShadow(
    sampler2D opaqueDepth,
    vec3 worldRel,
    vec3 lightDir,
    float linZ,
    float jitter
) {
    if (bs.quality1.w <= 0.5 || linZ > 38.0) return 1.0;

    float rayLen = mix(0.45, 1.30, clamp(linZ / 34.0, 0.0, 1.0));
    float thickness = mix(0.14, 0.40, clamp(linZ / 34.0, 0.0, 1.0));
    vec3 startPos = worldRel + lightDir * 0.03;
    vec4 c0 = bs.viewProj * vec4(startPos, 1.0);
    vec4 c1 = bs.viewProj * vec4(startPos + lightDir * rayLen, 1.0);
    if (c0.w <= 0.05 || c1.w <= 0.05) return 1.0;

    vec2 uv0 = (c0.xy / c0.w) * 0.5 + 0.5;
    vec2 uv1 = (c1.xy / c1.w) * 0.5 + 0.5;
    float iz0 = 1.0 / c0.w;
    float iz1 = 1.0 / c1.w;
    float p32 = bs.projMat[3][2];
    float p22 = bs.projMat[2][2];

    float occ = 0.0;
    const int STEPS = 8;
    for (int i = 0; i < STEPS; i++) {
        float t = (float(i) + 0.25 + jitter * 0.75) * (1.0 / float(STEPS));
        vec2 suv = mix(uv0, uv1, t);
        if (suv.x <= 0.002 || suv.x >= 0.998 || suv.y <= 0.002 || suv.y >= 0.998) break;
        float rawD = textureLod(opaqueDepth, suv, 0.0).r;
        if (rawD <= 1e-6) continue;
        float sampleZ = p32 / max(rawD + p22, 1e-7);
        float rayZ = 1.0 / mix(iz0, iz1, t);
        float diff = rayZ - sampleZ;
        if (diff > 0.025 && diff < thickness) {
            float edge = 1.0 - smoothstep(0.65, 1.0, t);
            float thickFade = 1.0 - smoothstep(thickness * 0.5, thickness, diff);
            occ = max(occ, edge * thickFade);
            if (occ > 0.90) break;
        }
    }
    float distFade = 1.0 - smoothstep(24.0, 38.0, linZ);
    return 1.0 - occ * 0.72 * distFade;
}

#endif // BS_SHADOW_GLSL