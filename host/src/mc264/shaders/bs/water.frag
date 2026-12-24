#version 450

// Forward HDR translucent shader (hdrScene RG11B10_FLOAT + mainDepth D32_FLOAT).
// Optimized: unified single-call SSR + sky/aurora reflection + GGX/BsLights specular
// (slashes SPIR-V size & VGPR pressure!), pre-projected clip-space SSR (c0 + cD * t, 110m),
// 2-tap dual-layer noiseTex.g Worley caustics with seabed-normal slope weighting (zero
// vertical cliff streaking!), profile-scaled wave octaves (3..6), deep glassy emerald-sapphire
// WATER_REALISTIC, subtle slope-gated lacy shoreline foam, and Hokusai Prussian-indigo WATER_WOODBLOCK.
#define BS_FRAGMENT_STAGE
#define BS_LIGHTS_BINDING 1
#include "bs_common.glsl"
#include "bs_noise.glsl"
#include "bs_atmosphere.glsl"
#include "bs_shadow.glsl"
#include "bs_terrain.glsl"

layout(set = 0, binding = 4)  uniform sampler2D u4;  // blockAtlas
layout(set = 0, binding = 5)  uniform sampler2D u5;  // hdrOpaque (linear, clamp)
layout(set = 0, binding = 6)  uniform sampler2D u6;  // opaqueDepth (nearest, clamp)
layout(set = 0, binding = 7)  uniform sampler2D u7;  // shadowAtlas (nearest, clamp)
layout(set = 0, binding = 8)  uniform sampler2D u8;  // skyLut (linear, clamp)
layout(set = 0, binding = 9)  uniform sampler2D u9;  // cloudTex[curr] (linear, clamp)
layout(set = 0, binding = 10) uniform sampler2D u10; // volFogTex[curr] (linear, clamp)
layout(set = 0, binding = 11) uniform sampler2D u11; // voxelLightTex (linear, clamp)
layout(set = 0, binding = 12) uniform sampler2D u12; // noiseTex (linear, repeat)
layout(set = 0, binding = 13) uniform sampler2D u13; // waterMask (R32F or 1x1 -1), or waterDepth (D32F) in BEHIND_WATER
layout(set = 0, binding = 14) uniform sampler2D u14; // giDepth[curr] (nearest, clamp, R16F linear Z or 1x1 60000)

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec3 vTint;
layout(location = 2) in vec2 vLight;
layout(location = 3) in vec3 vWorldRel;
layout(location = 4) flat in vec3 vGeoNormal;
layout(location = 5) flat in uint vMatId;
layout(location = 6) flat in uint vPassMode;

layout(location = 0) out vec4 outColor;

// Pre-projected clip-space SSR (1 vec4 MAD/step, up to 110m for full hillside/tree reflections!).
vec4 traceWaterSsr(vec3 worldRel, vec3 R, float jitter, int maxSteps, int binSteps, bool hasHalfDepth) {
    int steps = clamp(maxSteps, 4, 24);
    const float maxDist = 110.0;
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
        float u = (float(i) + 0.25 + jitter * 0.75) * invSteps;
        float t = maxDist * u * u + 0.06;
        vec4 clip = c0 + cD * t;
        if (clip.w <= 0.08) break;
        vec2 suv = (clip.xy / clip.w) * 0.5 + 0.5;
        if (suv.x <= 0.001 || suv.x >= 0.999 || suv.y <= 0.001 || suv.y >= 0.999) break;

        // Coarse march against half-res R16_FLOAT linear depth (8x smaller L2 footprint, no divide!).
        float sz;
        if (hasHalfDepth) {
            sz = textureLod(u14, suv, 0.0).r;
        } else {
            float rd = textureLod(u6, suv, 0.0).r;
            sz = (rd > 0.0) ? (p32 / max(rd + p22, 1e-9)) : BS_HALF_DEPTH_SKY;
        }
        if (sz < BS_HALF_DEPTH_SKY_THRESH) {
            float dz = clip.w - sz;
            float thick = max((t - tPrev) * 1.85, 0.42) + sz * 0.05;
            if (dz > 0.008 && dz < thick) {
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
    for (int b = 0; b < binSteps; b++) {
        float mid = 0.5 * (lo + hi);
        vec4 clip = c0 + cD * mid;
        if (clip.w <= 0.08) break;
        vec2 suv = (clip.xy / clip.w) * 0.5 + 0.5;
        float rd = textureLod(u6, clamp(suv, vec2(0.0), vec2(1.0)), 0.0).r;
        float sz = (rd > 0.0) ? (p32 / max(rd + p22, 1e-9)) : 1e6;
        if (clip.w > sz) {
            hi = mid;
            hitUv = suv;
        } else {
            lo = mid;
        }
    }

    vec2 edge = min(hitUv, vec2(1.0) - hitUv);
    float edgeFade = smoothstep(0.0, 0.085, min(edge.x, edge.y));
    float distFade = 1.0 - smoothstep(maxDist * 0.72, maxDist, hi);
    vec3 col = sanitizeHdr(textureLod(u5, clamp(hitUv, vec2(0.001), vec2(0.999)), 0.0).rgb, 24.0);
    return vec4(col, edgeFade * distFade);
}

void main() {
    // vMatId and vPassMode are flat (constant across every triangle & 2x2 pixel quad -> uniform control flow!).
    bool isWater = isWaterMat(vMatId);
    bool isWaterFlow = (vMatId == MAT_WATER_FLOW);
    vec2 rawScreenUv = gl_FragCoord.xy * bs.viewport.zw;
    vec2 screenUv = clamp(rawScreenUv, vec2(0.0005), vec2(0.9995));
    float opRawZ = textureLod(u6, rawScreenUv, 0.0).r;
    vec4 tex = vec4(1.0);
    vec3 bedRel0 = vec3(0.0);
    vec3 dxBed = vec3(0.0);
    vec3 dyBed = vec3(0.0);

    if (isWater) {
        // Water skips the 16x16 blockAtlas fetch entirely! Flash and depth-only skip seabed derivatives.
        if (vPassMode != BS_TRANS_PASS_WATER_DEPTH && bs.ctrl.y > 0u) {
            bedRel0 = reconstructWorldRel(screenUv, max(opRawZ, 1e-5));
            dxBed = dFdx(bedRel0);
            dyBed = dFdy(bedRel0);
        }
        ivec2 wmSz = textureSize(u13, 0);
        if (wmSz.x > 1) {
            float wmDepth = texelFetch(u13, clamp(ivec2(gl_FragCoord.xy), ivec2(0), wmSz - 1), 0).r;
            if (gl_FragCoord.z <= wmDepth) discard;
        }
        if (vPassMode == BS_TRANS_PASS_WATER_DEPTH) {
            outColor = vec4(0.0);
            return;
        }
    } else {
        vec2 atlasPx = (bs.atlasInfo.x > 0.5 && bs.atlasInfo.y > 0.5)
            ? bs.atlasInfo.zw
            : (1.0 / max(vec2(textureSize(u4, 0)), vec2(1.0)));
        // Sample in uniform control flow before any per-pixel discard (uses dFdx/dFdy).
        tex = bsSampleAtlasCrisp(u4, vUv, atlasPx);
        if (vPassMode == BS_TRANS_PASS_BEHIND_WATER) {
            float waterRawZ = textureLod(u13, rawScreenUv, 0.0).r;
            if (gl_FragCoord.z >= waterRawZ) discard;
        }
        if (tex.a < 0.05) discard;
    }

    float surfLinZ = linearizeDepth(gl_FragCoord.z);
    float opLinZ = (opRawZ > 0.0) ? linearizeDepth(opRawZ) : 1e5;

    float dist = length(vWorldRel);
    vec3 V = safeNormalize(-vWorldRel, vec3(0.0, 0.0, 1.0));
    vec3 rawGeoN = safeNormalize(vGeoNormal, vec3(0.0, 1.0, 0.0));
    vec3 geoN = (dot(rawGeoN, V) >= 0.0) ? rawGeoN : -rawGeoN;
    vec3 worldPosMod = bs.camPosMod.xyz + vWorldRel;

    vec3 sunDir = safeNormalize(bs.sunDir.xyz, vec3(0.0, 1.0, 0.0));
    vec3 lightDir;
    vec3 lightIrr = bsEvalActiveLightIrradiance(lightDir);
    float isDay = bsSaturate(bs.shadowLightDir.w);
    float timeSec = bsTime();
    int dim = bsDimension();
    int fluid = bsFluidInCam();
    int waterMode = spWaterMode();
    int styleMode = spStyleMode();
    uint profile = bs.ctrl.y;
    bool hasHalfDepth = bsHasFlag(BS_HOST_FLAG_HAS_HALF_DEPTH);
    int ssrCap = (profile == 0u) ? 0 : ((profile == 1u) ? 8 : ((profile == 2u) ? 12 : ((profile == 3u) ? 16 : 22)));
    int ssrSteps = min(int(floor(bs.quality1.z + 0.5)), ssrCap);
    int binSteps = (profile <= 2u) ? 2 : 3;
    float jitter = ignTemporal(gl_FragCoord.xy, bs.camBlockPos.w);
    float skyLight = clamp(vLight.y, 0.0, 1.0);
    float blockLight = clamp(vLight.x, 0.0, 1.0);
    float skyVis = pow(skyLight, 1.4);

    // Local colored blocklight.
    vec3 localBl = vec3(1.0, 0.56, 0.21) * (blockLight * blockLight * 0.65);
    if (bsHasFlag(BSV2_FLAG_FX_COLORED_LIGHT) && bsHasFlag(BS_HOST_FLAG_HAS_EMITTERS) && bs.voxelOrigin.w > 0.5 && blockLight > 0.01) {
        vec4 vl = sampleVoxelLight(u11, vWorldRel + geoN * 0.25, bs.voxelOrigin.xyz);
        float vm = max(vl.r, max(vl.g, vl.b));
        if (vm > 0.002) {
            localBl = mix(localBl, (vl.rgb / vm) * (blockLight * blockLight * 0.85), smoothstep(0.003, 0.05, vm));
        }
    }

    // Nether portal: fast self-contained HDR path (no SSR/spec).
    if (vMatId == MAT_PORTAL) {
        vec2 pUv = (worldPosMod.xy + vec2(worldPosMod.z, 0.0)) * 0.45;
        float sw = textureLod(u12, pUv + vec2(timeSec * 0.08, -timeSec * 0.11), 0.0).r;
        float sw2 = textureLod(u12, pUv * 1.9 - vec2(sw * 0.45, timeSec * 0.14), 0.0).g;
        vec2 refrUv = clamp(screenUv + vec2(sw - 0.5, sw2 - 0.5) * 0.035, vec2(0.001), vec2(0.999));
        vec3 bg = sanitizeHdr(textureLod(u5, refrUv, 0.0).rgb, 16.0);
        vec3 pTex = srgbToLinear(tex.rgb * vTint);
        vec3 glow = mix(vec3(0.45, 0.04, 1.15), vec3(1.45, 0.22, 1.85), smoothstep(0.25, 0.82, sw * 0.6 + sw2 * 0.5));
        vec3 pCol = bg * vec3(0.32, 0.10, 0.45) + (pTex * 2.2 + glow * 2.4) * max(spEmissiveBoost(), 0.85);
        outColor = vec4(sanitizeHdr(pCol, 64.0), 0.92);
        return;
    }

    vec3 skyAmb = sampleSkyLut(u8, vec3(0.0, 0.65, 0.0), sunDir).rgb;
    float surfSh = (dim == 0 && bsLuma(lightIrr) > 0.004 && skyLight > 0.02)
        ? bsSampleShadowFast(u7, vWorldRel + geoN * 0.06)
        : ((dim == 0) ? 0.0 : 0.8);

    // Unified shading parameters (evaluated once below to avoid 4x inlined SSR/spec/aurora loops!).
    vec3 N = geoN;
    vec3 baseCol = vec3(0.0);
    float fresnel = 0.0;
    float specRough = 0.06;
    float specF0 = 0.025;
    float outAlpha = 1.0;
    int reqSsrSteps = 0;
    bool isSnell = false;
    bool doRefl = false;
    bool doSpec = true;
    vec4 foamOverlay = vec4(0.0);

    if (isWater) {
        bool isHoriz = abs(rawGeoN.y) > 0.65;
        float waveAmp = spWaterWaveAmp();
        float pixelFootprintM = max(dist * 2.0 * bs.viewport.w / max(abs(bs.projMat[1][1]), 0.5), 0.005);
        int waveOct = (profile == 0u) ? 2 : ((profile == 1u) ? 4 : ((profile == 2u) ? 5 : 6));

        if (isHoriz) {
            vec3 wn = evalWaterWaveNormal(u12, worldPosMod.xz, timeSec, waveAmp, pixelFootprintM, waterMode, waveOct);
            float rain = bsSaturate(bs.env0.x);
            float ripAmt = max(rain, (styleMode == STYLE_NEON_RAIN) ? 0.65 : 0.0);
            if (ripAmt > 0.02 && dist < 34.0 && skyLight > 0.5) {
                vec2 rg = evalRainRipples(worldPosMod.xz, timeSec) * (0.22 * ripAmt * (1.0 - smoothstep(14.0, 34.0, dist)));
                wn = safeNormalize(wn + vec3(-rg.x, 0.0, -rg.y), wn);
            }
            N = (geoN.y >= 0.0) ? wn : vec3(wn.x, -wn.y, wn.z);
        } else if (isWaterFlow) {
            vec2 fUv = vec2(worldPosMod.x + worldPosMod.z, worldPosMod.y + timeSec * 3.8) * 0.35;
            float fn = textureLod(u12, fUv, 0.0).b - 0.5;
            N = safeNormalize(geoN + vec3(fn * 0.22, fn * 0.14, -fn * 0.22), geoN);
        } else {
            // Still vertical water (water_overlay against glass/leaves, or vertical water_still):
            // keep the surface flat with no downward-scrolling waterfall ripple.
            N = geoN;
        }

        // Seabed geometric normal (eliminates vertical-cliff caustic streaks & steep-bank foam!).
        vec3 seabedN = vec3(0.0, 1.0, 0.0);
        if (profile > 0u && opRawZ > 0.0) {
            float maxDerivSq = max(dot(dxBed, dxBed), dot(dyBed, dyBed));
            if (maxDerivSq < 6.0) {
                vec3 sn = safeNormalize(cross(dxBed, dyBed), vec3(0.0, 1.0, 0.0));
                if (dot(sn, bedRel0) > 0.0) sn = -sn;
                seabedN = sn;
            } else {
                seabedN = vec3(0.0, 0.25, 0.0);
            }
        }

        float waterDepth = max(opLinZ - surfLinZ, 0.0);
        float nDotV = max(dot(N, V), 1e-3);

        // True depth-based refraction (rejects foreground samples in front of water).
        float refrScale = clamp(waterDepth * 0.32, 0.0, 1.0) * (0.026 / (1.0 + dist * 0.035));
        vec2 refrOff = (N.xz - geoN.xz) * refrScale;
        vec2 refrUv = clamp(screenUv + refrOff, vec2(0.001), vec2(0.999));
        float refrRawZ = textureLod(u6, refrUv, 0.0).r;
        float refrLinZ = (refrRawZ > 0.0) ? linearizeDepth(refrRawZ) : 1e5;
        if (refrLinZ < surfLinZ + 0.01) {
            refrUv = screenUv;
            refrRawZ = opRawZ;
            refrLinZ = opLinZ;
        }
        float optDepth = max(refrLinZ - surfLinZ, 0.0);

        vec3 refrCol;
        if (waterMode == WATER_IRIDESCENT) {
            vec2 disp = refrOff * 0.55 + vec2(0.0018, 0.0008) * clamp(optDepth * 0.4, 0.0, 1.0);
            vec2 uvR = clamp(refrUv + disp, vec2(0.001), vec2(0.999));
            vec2 uvB = clamp(refrUv - disp, vec2(0.001), vec2(0.999));
            refrCol.r = textureLod(u5, linearizeDepth(textureLod(u6, uvR, 0.0).r) >= surfLinZ ? uvR : refrUv, 0.0).r;
            refrCol.g = textureLod(u5, refrUv, 0.0).g;
            refrCol.b = textureLod(u5, linearizeDepth(textureLod(u6, uvB, 0.0).r) >= surfLinZ ? uvB : refrUv, 0.0).b;
        } else {
            refrCol = textureLod(u5, refrUv, 0.0).rgb;
        }
        refrCol = sanitizeHdr(refrCol, 32.0);

        if (fluid == 1 && isHoriz && V.y < 0.0) {
            // Looking UP from underwater: Snell's window (~48.6 deg critical angle; covers UP & backward-UP faces).
            isSnell = true;
            baseCol = refrCol * vec3(0.78, 0.96, 1.05);
            fresnel = 1.0 - smoothstep(0.60, 0.72, nDotV);
            doRefl = true;
            doSpec = false;
            reqSsrSteps = (ssrSteps > 0) ? max(ssrSteps / 2, 4) : 0;
        } else {
            // 2-tap dual-layer Worley caustics projected along refracted light ray,
            // weighted by seabedN (ZERO vertical cliff stretching!) and skipped on Flash.
            float causStr = spWaterCaustics();
            if (profile > 0u && causStr > 0.01 && refrRawZ > 0.0 && optDepth < 18.0 && dist < 52.0 && dim == 0) {
                float slopeW = clamp(seabedN.y * 0.85 + 0.15, 0.0, 1.0)
                             * smoothstep(0.0, 0.35, max(dot(seabedN, lightDir), 0.0));
                if (slopeW > 0.01 && (surfSh > 0.01 || (optDepth > 3.0 && profile >= 2u))) {
                    vec3 bedRel = (refrUv == screenUv) ? bedRel0 : reconstructWorldRel(refrUv, refrRawZ);
                    float bedSh = (optDepth < 2.5 || profile <= 1u) ? surfSh : bsSampleShadowFast(u7, bedRel + vec3(0.0, 0.10, 0.0));
                    if (bedSh > 0.01) {
                        vec3 bedWorld = bs.camPosMod.xyz + bedRel;
                        float dyBelow = bedWorld.y - worldPosMod.y;
                        vec2 cXz = bedWorld.xz - lightDir.xz * (dyBelow / max(lightDir.y, 0.35));
                        vec3 caus = evalCausticsFast(u12, cXz, timeSec, waterMode == WATER_IRIDESCENT ? 1.15 : 0.0);
                        float dayGate = mix(0.14 * clamp(bs.moonDir.w, 0.2, 1.0), 1.0, isDay);
                        float cFade = smoothstep(0.08, 0.65, optDepth) * exp(-optDepth * 0.18)
                                    * (1.0 - smoothstep(28.0, 52.0, dist)) * slopeW * dayGate;
                        float cGain = (waterMode == WATER_REALISTIC) ? 0.16 : 0.22;
                        refrCol += lightIrr * caus * (bedSh * skyVis * cFade * causStr * cGain);
                    }
                }
            }

            // Beer-Lambert spectral absorption: crystal-clear turquoise shallows -> deep emerald-sapphire!
            float clarity = spWaterClarity() * 1.45;
            vec3 presetWt = srgbToLinear(ppWaterTintSrgb());
            vec3 biomeWt = (bsLuma(bs.biomeWaterCol.rgb) > 0.002) ? bs.biomeWaterCol.rgb : vec3(0.06, 0.32, 0.62);
            vec3 wt = mix(biomeWt, presetWt, 0.55);
            vec3 wtNorm = wt / max(max(wt.r, max(wt.g, wt.b)), 0.10);

            vec3 sigma = (vec3(0.46, 0.135, 0.075) + (vec3(1.0) - wtNorm) * 0.16) / clarity;
            vec3 scatterCol = mix(vec3(0.008, 0.062, 0.105), wtNorm * 0.095, 0.42); // rich deep emerald-sapphire!

            if (styleMode == STYLE_MIRAGE) {
                // Rich deep oasis-teal contrasting against scorched golden cliffs!
                sigma = vec3(0.62, 0.18, 0.11) / clarity;
                scatterCol = vec3(0.010, 0.18, 0.22);
            } else if (waterMode == WATER_ANIME || waterMode == WATER_STYLIZED) {
                sigma = (vec3(0.38, 0.105, 0.055) + (vec3(1.0) - wtNorm) * 0.14) / clarity;
                scatterCol = mix(vec3(0.025, 0.26, 0.38), wtNorm * 0.24, 0.45);
            } else if (waterMode == WATER_WOODBLOCK) {
                // Authentic Hokusai Prussian-indigo (#1a3c5e) mineral wash!
                sigma = vec3(1.95, 1.05, 0.48) / max(clarity, 0.45);
                scatterCol = vec3(0.010, 0.088, 0.32);
            } else if (waterMode == WATER_ICY) {
                sigma = vec3(0.36, 0.12, 0.055) / clarity;
                scatterCol = vec3(0.018, 0.11, 0.20);
            } else if (waterMode == WATER_IRIDESCENT) {
                sigma = vec3(0.34, 0.12, 0.065) / clarity;
                scatterCol = vec3(0.09, 0.19, 0.34);
            }

            vec3 trans = exp(-sigma * optDepth);
            vec3 waterAmb = skyAmb * skyVis * 1.10 + lightIrr * (0.075 * skyVis) + localBl * 0.65;
            if (waterMode == WATER_WOODBLOCK) {
                waterAmb = vec3(max(bsLuma(skyAmb), 0.25) * 1.55 + bsLuma(lightIrr) * 0.16) * max(skyVis, 0.25);
            } else if (styleMode == STYLE_NEON_RAIN) {
                waterAmb = max(waterAmb, vec3(0.08, 0.22, 0.32) * skyVis);
            } else if (styleMode == STYLE_ASHEN_HOLLOW) {
                waterAmb = max(waterAmb, vec3(0.22, 0.08, 0.10) * skyVis);
            }
            baseCol = refrCol * trans + (scatterCol * waterAmb) * (vec3(1.0) - trans);

            if (!isHoriz && isWaterFlow) {
                float wf = smoothstep(0.35, 0.80, textureLod(u12, vec2(worldPosMod.x + worldPosMod.z, worldPosMod.y + timeSec * 4.2) * 0.45, 0.0).r);
                baseCol = mix(baseCol, (skyAmb * 0.9 + lightIrr * 0.22) * vec3(0.88, 0.95, 1.0), wf * 0.42);
            }

            // Glassy, mirror-like Fresnel reflection (sand, trees, hillside, clouds reflect cleanly!).
            float f0 = (waterMode == WATER_ICY) ? 0.045 : ((waterMode == WATER_REALISTIC) ? 0.032 : 0.025);
            float fPow = (waterMode == WATER_REALISTIC) ? 3.5 : ((waterMode == WATER_ICY) ? 3.1 : 4.2);
            fresnel = f0 + (1.0 - f0) * pow(clamp(1.0 - nDotV, 0.0, 1.0), fPow);
            if (styleMode == STYLE_NEON_RAIN || styleMode == STYLE_ASHEN_HOLLOW) fresnel = clamp(fresnel * 1.25 + 0.06, 0.0, 0.96);
            if (waterMode == WATER_WOODBLOCK) fresnel *= 0.20;
            if (waterMode == WATER_IRIDESCENT) fresnel = clamp(fresnel + 0.12, 0.0, 0.96);

            specRough = (waterMode == WATER_ICY) ? 0.042 : 0.062;
            specF0 = f0;
            doRefl = true;
            reqSsrSteps = (waterMode == WATER_WOODBLOCK) ? 0 : ssrSteps;

            // Shoreline contact foam + stylized ukiyo-e wave crests!
            float foamStr = spWaterFoam();
            if (foamStr > 0.01 && isHoriz && (waterMode == WATER_WOODBLOCK || waterDepth < 0.65)) {
                float fn = textureLod(u12, worldPosMod.xz * 0.22 + vec2(timeSec * 0.025, -timeSec * 0.018), 0.0).r;
                float foam = 0.0;
                if (waterMode == WATER_ANIME || waterMode == WATER_STYLIZED) {
                    float ring1 = smoothstep(0.0, 0.03, waterDepth) * (1.0 - smoothstep(0.06, 0.22, waterDepth + (fn - 0.5) * 0.14));
                    float ring2T = (waterDepth - (0.44 + 0.08 * sin(timeSec * 2.2 + fn * 6.0))) / 0.055;
                    float ring2 = exp(-ring2T * ring2T) * 0.58;
                    foam = clamp(max(ring1, ring2) * (0.35 + 0.65 * clamp(seabedN.y, 0.0, 1.0)), 0.0, 1.0);
                } else if (waterMode == WATER_WOODBLOCK) {
                    // Crisp stylized curved white Hokusai ukiyo-e wave-crest lines!
                    float shore = (1.0 - smoothstep(0.08, 0.26, waterDepth + (fn - 0.5) * 0.10)) * 0.85;
                    vec2 wp = worldPosMod.xz * 0.34;
                    float arc = sin(wp.y * 2.6 + sin(wp.x * 1.45 + timeSec * 0.65) * 1.35 + fn * 2.8 + timeSec * 0.9);
                    float crest = smoothstep(0.84, 0.95, arc) * smoothstep(0.30, 0.68, fn) * (1.0 - smoothstep(45.0, 110.0, dist));
                    foam = clamp(max(shore, crest * 0.95), 0.0, 1.0);
                } else {
                    // WATER_REALISTIC / ICY / IRIDESCENT: very subtle, organic, lacy noise-broken foam!
                    // Almost invisible on steep vertical dirt banks; soft wisps on gentle shallow slopes.
                    float gentleSlope = smoothstep(0.45, 0.95, seabedN.y);
                    float band = smoothstep(0.0, 0.06, waterDepth) * (1.0 - smoothstep(0.04, 0.60, waterDepth));
                    float lace = textureLod(u12, worldPosMod.xz * 0.48 - vec2(timeSec * 0.03, timeSec * 0.02), 0.0).g;
                    foam = smoothstep(0.42, 0.78, band * 0.75 + fn * 0.45 + (1.0 - lace) * 0.30) * band * gentleSlope * 0.52;
                }
                vec3 foamCol = (skyAmb * skyVis * 0.92 + lightIrr * (0.24 * (0.35 + 0.65 * surfSh)) + localBl) * vec3(0.95, 0.97, 1.0);
                if (waterMode == WATER_WOODBLOCK) {
                    foamCol = vec3(0.96, 0.92, 0.82) * max(bsLuma(skyAmb) * 1.15 + 0.42, 0.35);
                }
                foamOverlay = vec4(foamCol, clamp(foam * foamStr * 0.82, 0.0, 0.90));
            }
        }
    } else if (vMatId == MAT_ICE) {
        vec2 iceUv = worldPosMod.xz * 0.55 + worldPosMod.y * 0.4;
        float fn0 = textureLod(u12, iceUv, 0.0).b;
        float fn1 = textureLod(u12, iceUv + vec2(0.03, 0.0), 0.0).b;
        N = safeNormalize(geoN + vec3((fn1 - fn0) * 0.32, 0.0, (fn0 - 0.5) * 0.12), geoN);
        vec2 refrUv = clamp(screenUv + (N.xy - geoN.xy) * 0.024, vec2(0.001), vec2(0.999));
        if (linearizeDepth(textureLod(u6, refrUv, 0.0).r) < surfLinZ) refrUv = screenUv;
        vec3 bg = sanitizeHdr(textureLod(u5, refrUv, 0.0).rgb, 16.0);
        vec3 alb = srgbToLinear(tex.rgb * vTint);
        vec3 sss = alb * vec3(0.65, 0.92, 1.15) * (lightIrr * (0.22 * surfSh) + skyAmb * skyVis * 0.75 + localBl);
        baseCol = mix(bg * mix(vec3(1.0), alb * 1.15, 0.55), sss, 0.38);
        float nDotV = max(dot(N, V), 1e-3);
        float fx = clamp(1.0 - nDotV, 0.0, 1.0);
        float fx2 = fx * fx;
        fresnel = (0.04 + 0.96 * (fx2 * fx2 * fx)) * 0.85;
        specRough = 0.10;
        specF0 = 0.04;
        doRefl = true;
        reqSsrSteps = (ssrSteps > 0) ? max(ssrSteps / 2, 4) : 0;
    } else if (vMatId == MAT_SLIME_HONEY) {
        vec2 refrUv = clamp(screenUv + geoN.xy * 0.008, vec2(0.001), vec2(0.999));
        if (linearizeDepth(textureLod(u6, refrUv, 0.0).r) < surfLinZ) refrUv = screenUv;
        vec3 bg = sanitizeHdr(textureLod(u5, refrUv, 0.0).rgb, 16.0);
        vec3 alb = srgbToLinear(tex.rgb * vTint);
        float wrap = clamp((dot(geoN, lightDir) + 0.6) / 1.6, 0.0, 1.0);
        vec3 body = alb * (lightIrr * (wrap * 0.38 * (0.3 + 0.7 * surfSh)) + skyAmb * skyVis * 0.75 + localBl);
        baseCol = mix(bg * mix(vec3(1.0), alb, 0.75), body, clamp(tex.a * 0.85, 0.35, 0.88));
        specRough = 0.16;
        specF0 = 0.04;
    } else {
        // MAT_GLASS_CLEAR, MAT_GLASS_STAINED, and other translucent terrain.
        vec2 refrUv = clamp(screenUv + geoN.xy * 0.004, vec2(0.001), vec2(0.999));
        if (linearizeDepth(textureLod(u6, refrUv, 0.0).r) < surfLinZ) refrUv = screenUv;
        vec3 bg = sanitizeHdr(textureLod(u5, refrUv, 0.0).rgb, 24.0);
        vec3 alb = srgbToLinear(tex.rgb * vTint);
        float nDotV = max(dot(geoN, V), 1e-3);
        float fx = clamp(1.0 - nDotV, 0.0, 1.0);
        float fx2 = fx * fx;
        float fr = 0.04 + 0.96 * (fx2 * fx2 * fx);
        if (vMatId == MAT_GLASS_CLEAR) {
            float op = clamp(tex.a, 0.0, 1.0);
            vec3 frameCol = alb * (lightIrr * 0.25 * surfSh + skyAmb * skyVis * 0.65 + localBl);
            baseCol = mix(bg, frameCol, op * 0.65);
            fresnel = fr * 0.72;
            outAlpha = clamp(op * 0.75 + fr * 0.65, 0.15, 1.0);
        } else {
            // Rich, saturated, jewel-toned stained glass (no pale/frosted diffuse whiteout!).
            vec3 jewel = pow(max(alb, vec3(0.002)), vec3(0.92));
            jewel = max(mix(vec3(bsLuma(jewel)), jewel, 1.32), vec3(0.0));
            vec3 tint = mix(vec3(1.0), jewel, clamp(0.62 + tex.a * 0.38, 0.65, 0.95));
            vec3 body = jewel * (lightIrr * 0.07 * surfSh + skyAmb * skyVis * 0.10 + localBl * 0.16);
            baseCol = bg * tint + body * 0.35;
            fresnel = fr * 0.40;
            outAlpha = clamp(0.86 + tex.a * 0.12, 0.86, 0.98);
        }
        specRough = 0.05;
        specF0 = 0.04;
        doRefl = true;
        reqSsrSteps = (ssrSteps > 0) ? max(ssrSteps / 2, 4) : 0;
    }

    // ------------------------------------------------------------------------
    // SINGLE shared SSR + Sky/Cloud/Aurora reflection evaluation
    // ------------------------------------------------------------------------
    vec3 col = baseCol;
    if (doRefl && fresnel > 0.005) {
        vec3 R = reflect(-V, N);
        vec3 reflCol;
        if (isSnell) {
            reflCol = vec3(0.015, 0.095, 0.17) * (0.25 + 0.75 * skyLight);
        } else {
            vec3 rDir = safeNormalize(vec3(R.x, max(R.y, 0.015), R.z), vec3(0.0, 1.0, 0.0));
            reflCol = sampleSkyLut(u8, rDir, sunDir).rgb;
            if (dim == 0) {
                if ((sunDir.y < 0.10 || styleMode == STYLE_BOREALIS) && rDir.y > 0.04) {
                    float auroraStr = bsEvalAuroraStrength(sunDir);
                    if (auroraStr > 0.01) {
                        reflCol += evalAurora(u12, rDir, timeSec, auroraStr * 1.15, (profile == 0u) ? 3 : 5, jitter);
                    }
                }
                if (bsHasFlag(BSV2_FLAG_FX_CLOUDS) && spCloudMode() != CLOUD_OFF && rDir.y > 0.03) {
                    vec4 rc = bs.viewProj * vec4(rDir, 0.0);
                    if (rc.w > 0.05) {
                        vec2 ruv = (rc.xy / rc.w) * 0.5 + 0.5;
                        if (ruv.x > 0.002 && ruv.x < 0.998 && ruv.y > 0.002 && ruv.y < 0.998
                            && (hasHalfDepth ? (textureLod(u14, ruv, 0.0).r >= BS_HALF_DEPTH_SKY_THRESH)
                                             : (textureLod(u6, ruv, 0.0).r <= 0.0))) {
                            vec4 cl = textureLod(u9, ruv, 0.0);
                            reflCol = reflCol * clamp(cl.a, 0.0, 1.0) + sanitizeHdr(cl.rgb, 24.0);
                        }
                    }
                }
                reflCol *= skyVis;
            }
        }

        if (bsHasFlag(BSV2_FLAG_FX_SSR) && reqSsrSteps > 0 && fresnel >= 0.05 && dist <= 145.0 && (isSnell || R.y > -0.02)) {
            vec4 ssr = traceWaterSsr(vWorldRel, R, jitter, reqSsrSteps, binSteps, hasHalfDepth);
            reflCol = mix(reflCol, ssr.rgb, ssr.a * (isSnell ? 0.65 : 1.0));
        }

        if (isWater && waterMode == WATER_IRIDESCENT && !isSnell) {
            float nDotV = max(dot(N, V), 1e-3);
            vec3 sheen = bsIridescence(nDotV * 2.2 + dot(N.xz, vec2(2.6, -2.0)) + timeSec * 0.08);
            reflCol = mix(reflCol, reflCol * (0.60 + sheen * 1.15) + sheen * 0.22 * skyVis, 0.68);
        }

        col = mix(col, reflCol, clamp(fresnel, 0.0, 0.96));
    }

    // ------------------------------------------------------------------------
    // SINGLE shared GGX Sun/Moon + BsLights specular evaluation
    // ------------------------------------------------------------------------
    if (doSpec) {
        float a = max(specRough * specRough, 0.0018);
        float a2 = a * a;
        vec3 H = safeNormalize(lightDir + V, N);
        float nDotH = max(dot(N, H), 0.0);
        float nDotL = max(dot(N, lightDir), 0.0);
        float nDotV = max(dot(N, V), 1e-3);
        float lDotH = max(dot(lightDir, H), 0.0);
        float d = nDotH * nDotH * (a2 - 1.0) + 1.0;
        float D = a2 / max(BS_PI * d * d, 1e-6);
        float F = specF0 + (1.0 - specF0) * pow(clamp(1.0 - lDotH, 0.0, 1.0), 5.0);
        float Vis = 0.25 / max(nDotL * nDotV + 0.08, 1e-3);
        float shGate = surfSh * smoothstep(0.0, 0.12, skyLight);
        vec3 spec = lightIrr * (min(D * Vis * F, 22.0) * nDotL * shGate);

        if (isWater && waterMode == WATER_ANIME) {
            float gl = smoothstep(0.85, 1.65, bsLuma(spec));
            spec = mix(spec * 0.6, lightIrr * 2.6 * vec3(1.0, 0.99, 0.94), gl * 0.65);
        } else if (isWater && waterMode == WATER_WOODBLOCK) {
            spec *= 0.25;
        }

        uint cnt = min(bsLights.lightHeader.x, 31u);
        if (cnt > 0u && bsHasFlag(BSV2_FLAG_FX_COLORED_LIGHT) && (blockLight > 0.01 || dist < 40.0)) {
            bool isGlass = (vMatId == MAT_GLASS_STAINED || vMatId == MAT_GLASS_CLEAR);
            float colStr = max(spColoredLightStrength(), 0.5) * ((styleMode == STYLE_NEON_RAIN) ? 1.45 : 1.0);
            if (isGlass) colStr *= 0.30;
            // Tight crisp pinpoint lantern glints on glass (no giant milky blobs!).
            float pa2 = isGlass ? 0.0012 : max(a2, 0.0045);
            float specCap = isGlass ? 4.0 : 10.0;
            for (uint i = 0u; i < cnt; i++) {
                vec4 pr = bsLights.lights[i].posRadius;
                vec3 toL = pr.xyz - vWorldRel;
                float d2 = dot(toL, toL);
                float rad = max(pr.w * 1.45, 1.0);
                if (d2 >= rad * rad || d2 < 1e-4) continue;
                vec3 L = toL * inversesqrt(d2);
                float pNdL = max(dot(N, L), 0.0);
                if (pNdL <= 0.001) continue;
                float rn2 = d2 / (rad * rad);
                float win = max(1.0 - rn2 * rn2, 0.0);
                float atten = (win * win) / (1.0 + d2 * 0.22);
                vec3 pH = safeNormalize(L + V, N);
                float pNdH = max(dot(N, pH), 0.0);
                float pd = pNdH * pNdH * (pa2 - 1.0) + 1.0;
                float pD = pa2 / max(BS_PI * pd * pd, 1e-6);
                vec4 ci = bsLights.lights[i].colorIntensity;
                spec += max(ci.rgb, vec3(0.0)) * (ci.w * atten * colStr * min(pD * 0.24, specCap) * pNdL);
            }
        }
        col += spec;
    }

    if (foamOverlay.a > 0.001) {
        col = mix(col, foamOverlay.rgb, foamOverlay.a);
    }

    // Avoid double-applying volFog/aerial onto already-fogged hdrOpaque behind clear/stained glass!
    if (fluid == 0 && vMatId != MAT_GLASS_STAINED && vMatId != MAT_GLASS_CLEAR) {
        bool hasVol = bsHasFlag(BSV2_FLAG_FX_GODRAYS) && (bs.quality1.y > 0.5);
        col = bsApplyAerialPerspective(col, vWorldRel, u8, sunDir, !hasVol);
        if (hasVol) {
            vec4 vf = textureLod(u10, screenUv, 0.0);
            // Fade in past close pools so shallow transparent water isn't double-fogged over hdrOpaque.
            float vfW = isWater ? smoothstep(6.0, 28.0, dist) : 0.5;
            col = mix(col, col * clamp(vf.a, 0.0, 1.0) + sanitizeHdr(vf.rgb, 12.0), vfW);
        }
    }

    outColor = vec4(sanitizeHdr(col, 64.0), outAlpha);
}