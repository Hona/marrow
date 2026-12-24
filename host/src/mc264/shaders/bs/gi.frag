#version 450

// Half-resolution Therrien et al. (2023) 32-bit Visibility-Bitmask GTAO + 1-bounce SSGI.
// Optimized: 2-MAD linear-depth view-pos reconstruction, Eberly fastAcos, deferred
// radiance/normal fetches (only on newlyOccluded != 0u), gbuf0/gbuf2 fallback only when
// !histValid or off-screen, monotonic out-of-bounds break, cache-friendly maxUvRad=0.16,
// and far-distance LOD (>100m reduced, >140m early-out).
// MRT0: giTex[curr]   RGBA16_FLOAT (rgb = linear HDR 1-bounce indirect, a = GTAO visibility 0..1)
// MRT1: giDepth[curr] R16_FLOAT    (linear view-space depth in meters; 60000.0 for sky)
#include "bs_common.glsl"

layout(set = 0, binding = 1) uniform sampler2D u1; // opaqueDepth (nearest, clamp)
layout(set = 0, binding = 2) uniform sampler2D u2; // gbuf1 (nearest, clamp: octN, rough, layerMask)
layout(set = 0, binding = 3) uniform sampler2D u3; // gbuf0 (nearest, clamp: sRGB albedo, vanillaAO)
layout(set = 0, binding = 4) uniform sampler2D u4; // gbuf2 (nearest, clamp: blockL, skyL, metal, emissive)
layout(set = 0, binding = 5) uniform sampler2D u5; // prevHdr (linear, clamp)
layout(set = 0, binding = 6) uniform sampler2D u6; // giTex[prev] (linear, clamp)
layout(set = 0, binding = 7) uniform sampler2D u7; // giDepth[prev] (nearest, clamp)
layout(set = 0, binding = 8) uniform sampler2D u8; // noiseTex (nearest, repeat)

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outGi;
layout(location = 1) out float outDepth;

// Eberly / Lagarde polynomial acos (max error ~0.00007 rad, ~5x faster than acos()).
float fastAcos(float x) {
    float ax = clamp(abs(x), 0.0, 1.0);
    float r = (((-0.0187293 * ax + 0.0742610) * ax - 0.2121144) * ax + 1.5707288) * sqrt(max(1.0 - ax, 0.0));
    return (x >= 0.0) ? r : (BS_PI - r);
}

uint bitRangeMask(int b0, int b1) {
    int lo = clamp(b0, 0, 32);
    int hi = clamp(b1, 0, 32);
    if (hi <= lo) return 0u;
    uint cnt = uint(hi - lo);
    uint m = (cnt >= 32u) ? 0xFFFFFFFFu : ((1u << cnt) - 1u);
    return m << uint(lo);
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    float rawDepth = textureLod(u1, uv, 0.0).r;
    if (rawDepth <= 0.0) {
        outGi = vec4(0.0, 0.0, 0.0, 1.0);
        outDepth = BS_HALF_DEPTH_SKY;
        return;
    }

    float p32 = bs.projMat[3][2];
    float p22 = bs.projMat[2][2];
    float linZ = clamp(p32 / max(rawDepth + p22, 1e-9), 0.01, BS_HALF_DEPTH_MAX);
    outDepth = linZ;

    // Far-distance early-out (keeps giDepth valid for volumetrics reprojection!).
    if (linZ > 140.0) {
        outGi = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    // Exact 2-MAD view-space reconstruction from jittered right-handed projMat:
    // clip.x = p00*xv + p20*zv, zv = -sz -> xv = (ndc.x + p20) / p00 * sz.
    vec2 invProjScale = vec2(1.0 / bs.projMat[0][0], 1.0 / bs.projMat[1][1]);
    vec2 uvToViewA = 2.0 * invProjScale;
    vec2 uvToViewB = (vec2(bs.projMat[2][0], bs.projMat[2][1]) - vec2(1.0)) * invProjScale;

    vec4 g1 = textureLod(u2, uv, 0.0);
    vec3 worldN = octDecode(g1.rg);
    bool isFoliage = g1.a > 0.85;
    bool isEntity = (g1.a > 0.50 && g1.a <= 0.85);

    vec3 P = vec3((uv * uvToViewA + uvToViewB) * linZ, -linZ);
    vec3 V = safeNormalize(-P, vec3(0.0, 0.0, 1.0));
    vec3 N = safeNormalize(mat3(bs.viewMat) * worldN, V);
    if (dot(N, V) < 0.0) N = -N;

    int frameIdx = bs.camBlockPos.w;
    float bn = textureLod(u8, (gl_FragCoord.xy + r2Jitter(frameIdx) * 256.0) * (1.0 / 256.0), 0.0).a;
    float noisePhi = fract(ignTemporal(gl_FragCoord.xy, frameIdx) + bn * 0.5);
    float noiseStep = fract(noisePhi * 1.6180339887 + float(frameIdx & 31) * 0.7548776662);

    vec2 fullTexel = max(bs.viewport.zw, vec2(1.0 / 4096.0));
    float invAspect = 1.0 / max(bs.viewport.x * fullTexel.y, 0.25);
    float projScale = max(abs(bs.projMat[1][1]), 0.5);

    // Cache-friendly 0.16 max UV radius gives crisp local AO + lush bounce at much higher L1/L2 hit rate.
    float worldRadius = mix(2.4, 8.8, clamp(linZ / 40.0, 0.0, 1.0));
    float maxUvRad = clamp((worldRadius * projScale * 0.5) / max(linZ, 0.25), fullTexel.y * 3.0, 0.16);
    float maxDist = worldRadius * 1.50;
    float maxDistSq = maxDist * maxDist;

    int sliceCount = clamp(int(floor(bs.quality0.z + 0.5)), 1, 4);
    int stepsPerSide = clamp(int(floor(bs.quality0.w + 0.5)), 2, 10);
    if (linZ > 105.0) {
        sliceCount = 1;
        stepsPerSide = min(stepsPerSide, 2);
    } else if (linZ > 68.0) {
        stepsPerSide = max(stepsPerSide - 2, 3);
    }

    bool histValid = (bs.ctrl.w == 1u);
    bool doSsgi = (bs.ctrl.y >= 2u) && (spGiStrength() > 0.005) && (linZ < 90.0);
    float emBoost = max(spEmissiveBoost(), 0.8);
    // Precomputed once per frame on CPU in BsFrame._reserved[0..4].
    mat4 viewToPrevClip = bsViewToPrevClip();
    vec4 camDeltaClip = bsCamDeltaClip();

    float invSlices = 1.0 / float(sliceCount);
    float invSteps = 1.0 / float(stepsPerSide);
    float aoSum = 0.0;
    vec3 bounceSum = vec3(0.0);
    vec3 bounceMax = vec3(0.0);

    for (int s = 0; s < sliceCount; s++) {
        float phi = (float(s) + noisePhi) * invSlices * BS_PI;
        vec2 omega = vec2(cos(phi), sin(phi));
        vec3 sliceDir = vec3(omega.x, omega.y, 0.0);
        vec3 orthoDir = sliceDir - dot(sliceDir, V) * V;
        vec3 axisDir = safeNormalize(cross(sliceDir, V), vec3(0.0, 0.0, 1.0));
        vec3 projN = N - axisDir * dot(N, axisDir);
        float projNLen = max(length(projN), 1e-4);
        float signN = (dot(orthoDir, projN) >= 0.0) ? 1.0 : -1.0;
        float nAng = signN * fastAcos(dot(projN, V) / projNLen);

        uint bitmask = 0u;
        vec2 stepVec = vec2(omega.x * invAspect, omega.y);

        for (int side = 0; side < 2; side++) {
            float sideSign = (side == 0) ? 1.0 : -1.0;
            vec2 dirUv = stepVec * sideSign;
            for (int k = 0; k < stepsPerSide; k++) {
                float tNorm = (float(k) + 0.25 + noiseStep * 0.75) * invSteps;
                float rUv = mix(fullTexel.y * 2.0, maxUvRad, tNorm * tNorm);
                vec2 sUv = uv + dirUv * rUv;
                // rUv is monotonically increasing -> break immediately when exiting screen!
                if (sUv.x <= 0.002 || sUv.x >= 0.998 || sUv.y <= 0.002 || sUv.y >= 0.998) {
                    break;
                }

                float sd = textureLod(u1, sUv, 0.0).r;
                if (sd <= 0.0) continue;

                float sz = p32 / max(sd + p22, 1e-9);
                vec3 Ps = vec3((sUv * uvToViewA + uvToViewB) * sz, -sz);
                vec3 delta = Ps - P;
                float distSq = dot(delta, delta);
                if (distSq < 0.0025 || distSq > maxDistSq) continue;

                float invDist = inversesqrt(distSq);
                float dist = distSq * invDist;
                // Adaptive thin-object thickness (no per-step gbuf1 fetch needed!).
                float thickness = 0.24 + 0.14 * dist;
                vec3 deltaBack = delta - V * thickness;
                float invDistBack = inversesqrt(max(dot(deltaBack, deltaBack), 1e-6));

                vec3 dirS = delta * invDist;
                float angF = sideSign * fastAcos(dot(dirS, V)) - nAng;
                float angB = sideSign * fastAcos(dot(deltaBack, V) * invDistBack) - nAng;
                float loAng = min(angF, angB);
                float hiAng = max(angF, angB);

                float falloff = 1.0 - smoothstep(worldRadius * 0.76, maxDist, dist);
                hiAng = mix(loAng, hiAng, falloff);

                int b0 = int(floor(((clamp(loAng, -BS_HALF_PI, BS_HALF_PI) + BS_HALF_PI) * BS_INV_PI) * 32.0 + 0.5));
                int b1 = int(floor(((clamp(hiAng, -BS_HALF_PI, BS_HALF_PI) + BS_HALF_PI) * BS_INV_PI) * 32.0 + 0.5));
                uint hitBits = bitRangeMask(b0, b1);
                uint newlyOcc = hitBits & (~bitmask);

                // Only fetch radiance/G-buffer when NEW hemisphere bits are occluded!
                if (newlyOcc != 0u && doSsgi) {
                    float nDotW = max(dot(N, dirS), 0.0);
                    if (nDotW > 0.02) {
                        float sectorFrac = float(bitCount(newlyOcc)) * (1.0 / 32.0);
                        vec3 sRad = vec3(0.0);
                        bool gotPrev = false;
                        if (histValid) {
                            vec4 pc = viewToPrevClip * vec4(Ps, 1.0) + camDeltaClip;
                            if (pc.w > 1e-4) {
                                vec2 puv = (pc.xy / pc.w) * 0.5 + 0.5;
                                if (puv.x >= 0.0 && puv.x <= 1.0 && puv.y >= 0.0 && puv.y <= 1.0) {
                                    // prevHdr already contains lit diffuse + emissive radiance!
                                    sRad = sanitizeHdr(textureLod(u5, puv, 0.0).rgb, 8.0);
                                    gotPrev = true;
                                }
                            }
                        }
                        // Fallback to gbuf0/gbuf2 ONLY when !histValid or reprojection went off-screen.
                        if (!gotPrev) {
                            vec4 sg2 = textureLod(u4, sUv, 0.0);
                            vec3 sRaw = textureLod(u3, sUv, 0.0).rgb;
                            vec3 sAlb = sRaw * sRaw; // fast 1-frame fallback (avoids pow in inner loop)
                            sRad = sAlb * (sg2.a * emBoost * 3.8 + sg2.g * sg2.g * 0.35 + sg2.r * sg2.r * 0.45);
                        }
                        vec3 contrib = sRad * (sectorFrac * nDotW * falloff * 1.25);
                        bounceSum += contrib;
                        bounceMax = max(bounceMax, sRad * 0.60);
                    }
                }
                bitmask |= hitBits;
            }
        }

        float sliceVis = 1.0 - float(bitCount(bitmask)) * (1.0 / 32.0);
        aoSum += mix(1.0, sliceVis, clamp(projNLen, 0.0, 1.0));
    }

    float currAo = clamp(aoSum * invSlices, 0.05, 1.0);
    if (isFoliage) currAo = mix(1.0, currAo, 0.58);
    vec3 currBounce = sanitizeHdr(bounceSum * invSlices, 12.0);

    // Smooth fade to neutral at 110..140 m.
    float farFade = 1.0 - smoothstep(110.0, 140.0, linZ);
    currAo = mix(1.0, currAo, farFade);
    currBounce *= farFade;

    vec4 result = vec4(currBounce, currAo);
    if (histValid) {
        vec4 pc = viewToPrevClip * vec4(P, 1.0) + camDeltaClip;
        if (pc.w > 1e-4) {
            vec2 puv = (pc.xy / pc.w) * 0.5 + 0.5;
            if (puv.x >= 0.0 && puv.x <= 1.0 && puv.y >= 0.0 && puv.y <= 1.0) {
                float prevZ = textureLod(u7, puv, 0.0).r;
                float relDiff = abs(prevZ - linZ) / max(linZ, 0.25);
                if (prevZ < BS_HALF_DEPTH_SKY_THRESH && relDiff < 0.10) {
                    vec4 hist = textureLod(u6, puv, 0.0);
                    hist.rgb = sanitizeHdr(hist.rgb, 12.0);
                    hist.a = sanitizeFloat(hist.a, 0.05, 1.0);
                    vec3 envHi = max(currBounce * 2.6 + vec3(0.35), bounceMax + vec3(0.15));
                    hist.rgb = clamp(hist.rgb, vec3(0.0), envHi);
                    hist.a = clamp(hist.a, currAo - 0.42, currAo + 0.42);
                    float motionPx = length((puv - uv) * bs.viewport.xy * 0.5);
                    float alpha = mix(0.12, 0.35, clamp(motionPx * 0.025 + relDiff * 5.0, 0.0, 1.0));
                    if (isEntity || isFoliage) alpha = max(alpha, 0.22);
                    result = mix(hist, result, alpha);
                }
            }
        }
    }

    outGi = vec4(sanitizeHdr(result.rgb, 12.0), clamp(result.a, 0.05, 1.0));
}