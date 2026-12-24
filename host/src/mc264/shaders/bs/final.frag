#version 450

// Final HDR -> sRGB Composite Pass (mainColor RGBA8_UNORM).
// Bindings b0..b12 (b12 = opaqueDepth for suppressing underwater seabed ink outlines
// and compositing faithful vanilla water in the live V split-screen wipe!).
#include "bs_common.glsl"
#include "bs_noise.glsl"
#include "bs_tonemap.glsl"

layout(set = 0, binding = 1)  uniform sampler2D u1;  // srcHdr (linear, clamp)
layout(set = 0, binding = 2)  uniform sampler2D u2;  // bloomTex[0] (linear, clamp)
layout(set = 0, binding = 3)  uniform sampler2D u3;  // exposureTex[curr] (nearest, clamp)
layout(set = 0, binding = 4)  uniform sampler2D u4;  // mainDepth (nearest, clamp)
layout(set = 0, binding = 5)  uniform sampler2D u5;  // gbuf0 (nearest, clamp)
layout(set = 0, binding = 6)  uniform sampler2D u6;  // gbuf1 (nearest, clamp)
layout(set = 0, binding = 7)  uniform sampler2D u7;  // gbuf2 (nearest, clamp)
layout(set = 0, binding = 8)  uniform sampler2D u8;  // gbuf3 (nearest, clamp)
layout(set = 0, binding = 9)  uniform sampler2D u9;  // prevFinalTex (linear, clamp)
layout(set = 0, binding = 10) uniform sampler2D u10; // noiseTex (linear, repeat)
layout(set = 0, binding = 11) uniform sampler2D u11; // bloomTex[2] (linear, clamp, wide halation)
layout(set = 0, binding = 12) uniform sampler2D u12; // opaqueDepth (nearest, clamp)

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outColor;

// Contrast-Adaptive Sharpening (RCAS) in compressed perceptual space (zero HDR ringing!).
vec3 sampleRcas(vec2 uv, vec2 texel, float strength) {
    vec3 e = sanitizeHdr(textureLod(u1, uv, 0.0).rgb, 64.0);
    if (strength <= 0.005) return e;

    vec3 b = sanitizeHdr(textureLod(u1, clamp(uv + vec2(0.0,  texel.y), vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0);
    vec3 d = sanitizeHdr(textureLod(u1, clamp(uv + vec2(-texel.x, 0.0), vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0);
    vec3 f = sanitizeHdr(textureLod(u1, clamp(uv + vec2( texel.x, 0.0), vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0);
    vec3 h = sanitizeHdr(textureLod(u1, clamp(uv + vec2(0.0, -texel.y), vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0);

    vec3 ec = e / (1.0 + e);
    vec3 bc = b / (1.0 + b);
    vec3 dc = d / (1.0 + d);
    vec3 fc = f / (1.0 + f);
    vec3 hc = h / (1.0 + h);

    vec3 mn = min(ec, min(min(bc, dc), min(fc, hc)));
    vec3 mx = max(ec, max(max(bc, dc), max(fc, hc)));
    vec3 hitMin = mn / max(4.0 * mx, vec3(1e-4));
    vec3 hitMax = (vec3(1.0) - mx) / min(4.0 * mn - vec3(4.0), vec3(-1e-4));
    vec3 lobeRgb = max(-hitMin, hitMax);
    float lobe = max(-0.1875, min(max(lobeRgb.r, max(lobeRgb.g, lobeRgb.b)), 0.0));
    lobe *= clamp(strength * 0.65, 0.0, 1.0);

    vec3 rcpL = vec3(1.0 / (4.0 * lobe + 1.0));
    vec3 outC = clamp((lobe * (bc + dc + fc + hc) + ec) * rcpL, vec3(0.0), vec3(0.985));
    return outC / max(vec3(1.0) - outC, vec3(0.015));
}

// Subtle procedural sun lens flare (occluded by mainDepth).
vec3 evalLensFlare(vec2 uv, float strength) {
    if (bsDimension() != 0 || bsFluidInCam() != 0) return vec3(0.0);
    vec3 sunDir = safeNormalize(bs.sunDir.xyz, vec3(0.0, 1.0, 0.0));
    if (sunDir.y < -0.02) return vec3(0.0);
    vec4 sc = bs.unjitteredViewProj * vec4(sunDir, 0.0);
    if (sc.w <= 0.05) return vec3(0.0);
    vec2 sunUv = (sc.xy / sc.w) * 0.5 + 0.5;
    if (sunUv.x < -0.05 || sunUv.x > 1.05 || sunUv.y < -0.05 || sunUv.y > 1.05) return vec3(0.0);

    // Evaluate cheap flare geometry first so ~85% of pixels skip the 5-tap depth occlusion test!
    float aspect = max(bs.viewport.x * bs.viewport.w, 0.25);
    vec2 p = (uv - 0.5) * vec2(aspect, 1.0);
    vec2 s = (sunUv - 0.5) * vec2(aspect, 1.0);

    vec3 flare = vec3(0.0);
    flare += vec3(1.0, 0.72, 0.42) * (1.0 - smoothstep(0.0, 0.085, length(p + s * 0.45))) * 0.35;
    flare += vec3(0.45, 0.85, 1.0) * (1.0 - smoothstep(0.0, 0.045, length(p + s * 0.95))) * 0.42;
    flare += vec3(1.0, 0.55, 0.78) * (1.0 - smoothstep(0.02, 0.12, length(p + s * 1.45))) * 0.24;
    float ringD = abs(length(p - s * 0.15) - 0.34);
    if (ringD < 0.09) {
        flare += vec3(0.85, 0.78, 1.0) * exp2(-ringD * ringD * (900.0 * BS_LOG2E)) * 0.18;
    }
    if (spAnamorphicBloom() > 0.05) {
        vec2 ds = p - s;
        if (abs(ds.y) < 0.12) {
            flare += vec3(0.45, 0.78, 1.25) * exp2((-abs(ds.y) * 58.0 - abs(ds.x) * 2.2) * BS_LOG2E) * 0.65;
        }
    }
    if (max(flare.r, max(flare.g, flare.b)) < 1e-4) return vec3(0.0);

    float vis = 0.0;
    const vec2 offs[5] = vec2[5](
        vec2(0.0, 0.0), vec2(0.008, 0.0), vec2(-0.008, 0.0), vec2(0.0, 0.012), vec2(0.0, -0.012)
    );
    for (int i = 0; i < 5; i++) {
        if (textureLod(u4, clamp(sunUv + offs[i], vec2(0.001), vec2(0.999)), 0.0).r <= 1e-6) vis += 0.2;
    }
    if (vis <= 0.01) return vec3(0.0);

    vec2 edge = min(sunUv, vec2(1.0) - sunUv);
    float amp = vis * smoothstep(-0.05, 0.18, min(edge.x, edge.y))
              * (1.0 - bsSaturate(bs.env0.x) * 0.95)
              * smoothstep(-0.02, 0.10, sunDir.y) * strength * 0.14;
    return flare * amp;
}

// Faithful vanilla-lit sRGB reconstruction for the live `V` split-screen wipe.
// Tracks bs.sunDir.y (so time_override matches on both halves!) and composites
// vanilla translucent blue water over the seabed whenever mainDepth > opaqueDepth.
vec3 reconstructVanillaSrgb(vec2 uv) {
    float mainD = textureLod(u4, uv, 0.0).r;
    float opD = textureLod(u12, uv, 0.0).r;
    int dim = bsDimension();
    vec3 sunDir = safeNormalize(bs.sunDir.xyz, vec3(0.0, 1.0, 0.0));
    float rain = bsSaturate(bs.env0.x);

    float day = smoothstep(-0.14, 0.18, sunDir.y);
    float ssT = (sunDir.y - 0.02) / 0.14;
    float sunset = exp(-ssT * ssT) * (1.0 - rain * 0.8);

    vec3 skySrgb = linearToSrgb(max(bs.vanillaSkyCol.rgb, vec3(0.0)));
    vec3 fogSrgb = linearToSrgb(max(bs.vanillaFogCol.rgb, vec3(0.0)));
    if (dim == 0) {
        // Compute sunDir.y-matched vanilla sky/fog so time_override never leaves a noon sky at night!
        vec3 daySky = (bsLuma(skySrgb) > 0.25) ? skySrgb : vec3(0.47, 0.655, 1.0);
        vec3 dayFog = (bsLuma(fogSrgb) > 0.35) ? fogSrgb : vec3(0.75, 0.84, 1.0);
        vec3 nightSky = vec3(0.025, 0.032, 0.075);
        vec3 nightFog = vec3(0.045, 0.055, 0.115);
        skySrgb = mix(nightSky, daySky, day);
        fogSrgb = mix(nightFog, dayFog, day);
        skySrgb = mix(skySrgb, vec3(0.32, 0.34, 0.56), sunset * 0.45);
        fogSrgb = mix(fogSrgb, vec3(0.78, 0.46, 0.34), sunset * 0.55);
        if (rain > 0.01) {
            skySrgb = mix(skySrgb, vec3(bsLuma(skySrgb) * 0.72), rain * 0.65);
            fogSrgb = mix(fogSrgb, vec3(bsLuma(fogSrgb) * 0.75), rain * 0.65);
        }
    }

    vec3 rd = reconstructRayDir(uv);
    if (mainD <= 1e-6) {
        vec3 sc = mix(fogSrgb, skySrgb, smoothstep(0.0, 0.36, max(rd.y, 0.0)));
        if (dim == 0 && sunset > 0.01) {
            float sunSide = pow(max(dot(rd, sunDir) * 0.5 + 0.5, 0.0), 3.0);
            float hBand = 1.0 - smoothstep(0.0, 0.32, abs(rd.y));
            sc = mix(sc, vec3(0.95, 0.48, 0.24), sunset * sunSide * hBand * 0.75);
        }
        return bsSaturate3(sc);
    }

    vec4 g0 = textureLod(u5, uv, 0.0);
    vec4 g1 = textureLod(u6, uv, 0.0);
    vec4 g2 = textureLod(u7, uv, 0.0);
    vec4 g3 = textureLod(u8, uv, 0.0);

    float dayLit = day * (1.0 - rain * 0.32);
    vec3 col = fogSrgb;
    if (g1.a >= 0.05 && opD > 1e-6) {
        vec3 n = decodeFlatFace(g3.a, octDecode(g1.rg));
        float card = 1.0;
        if (g1.a < 0.85) {
            if (n.y < -0.9) card = bs.cardinal.x;
            else if (n.y > 0.9) card = bs.cardinal.y;
            else if (abs(n.z) > 0.9) card = bs.cardinal.z;
            else if (abs(n.x) > 0.9) card = bs.cardinal.w;
        }
        float bl = clamp(g2.r, 0.0, 1.0);
        float sl = clamp(g2.g, 0.0, 1.0);
        float skyB = (dim == 0) ? mix(0.24, 1.0, dayLit) * (0.06 + 0.94 * sl) : 0.34;
        vec3 skyLm = vec3(skyB) * mix(vec3(0.76, 0.80, 1.0), vec3(1.0), dayLit);
        vec3 blkLm = vec3(1.0, 0.82, 0.56) * (bl * bl * 0.92 + bl * 0.08);
        vec3 lm = clamp(max(skyLm, blkLm) + vec3(0.045), vec3(0.045), vec3(1.0));
        if (g2.a > 0.5) lm = mix(lm, vec3(1.0), g2.a);
        // Match vanilla 00_off terrain brightness cleanly.
        col = g0.rgb * g0.a * card * lm;
    }

    // Composite faithful vanilla translucent blue water when mainDepth is closer than opaqueDepth!
    float mainZ = linearizeDepth(mainD);
    if (mainD > opD + 1e-5) {
        float opZ = (opD <= 1e-6) ? 1000.0 : linearizeDepth(opD);
        float waterThick = max(opZ - mainZ, 0.0);
        vec3 wBase = (bsLuma(bs.biomeWaterCol.rgb) > 0.002)
            ? linearToSrgb(bs.biomeWaterCol.rgb)
            : vec3(0.24, 0.45, 0.88);
        // Subtle vanilla-style pixelated water shimmer & sky lightmap shading.
        vec3 wRel = reconstructWorldRel(uv, mainD);
        vec2 wXz = floor((bs.camPosMod.xz + wRel.xz) * 8.0) * 0.125;
        float rip = textureLod(u10, wXz * 0.35 + vec2(bsTime() * 0.02), 0.0).b;
        vec3 wCol = wBase * (0.86 + 0.28 * rip);
        float wSkyB = (dim == 0) ? mix(0.26, 0.96, dayLit) : 0.35;
        wCol *= mix(vec3(0.76, 0.82, 1.0), vec3(1.0), dayLit) * wSkyB;
        float wAlpha = mix(0.62, 0.82, clamp(waterThick * 0.14, 0.0, 1.0));
        col = mix(col * 0.82, wCol, wAlpha);
    }

    float rDist = max(bs.env3.w, 64.0);
    float ff = smoothstep(rDist * 0.72, rDist * 0.98, mainZ);
    return bsSaturate3(mix(col, fogSrgb, ff));
}

// Depth + Normal + flatFaceId ink contour outlines.
// Suppresses opaque seabed gbuf1/gbuf3 outlines on top of water/translucents!
float evalInkOutline(vec2 uv, vec2 texel, int styleMode) {
    vec2 sUv = uv;
    float width = (styleMode == STYLE_COMIC_POP) ? 1.30 : 1.0;
    if (styleMode == STYLE_SUMI_E) {
        vec2 wn = textureLod(u10, uv * vec2(9.0, 5.0), 0.0).rg - 0.5;
        sUv = clamp(uv + wn * texel * 1.35, vec2(0.001), vec2(0.999));
        width = 0.85 + 0.70 * (wn.x + 0.5);
    }
    vec2 t = texel * width;

    float dC = textureLod(u4, sUv, 0.0).r;
    float d0 = textureLod(u4, clamp(sUv + vec2(-t.x, -t.y), vec2(0.0), vec2(1.0)), 0.0).r;
    float d1 = textureLod(u4, clamp(sUv + vec2( t.x,  t.y), vec2(0.0), vec2(1.0)), 0.0).r;
    float d2 = textureLod(u4, clamp(sUv + vec2( t.x, -t.y), vec2(0.0), vec2(1.0)), 0.0).r;
    float d3 = textureLod(u4, clamp(sUv + vec2(-t.x,  t.y), vec2(0.0), vec2(1.0)), 0.0).r;

    if (dC <= 1e-6 && d0 <= 1e-6 && d1 <= 1e-6 && d2 <= 1e-6 && d3 <= 1e-6) return 0.0;

    float zC = (dC <= 1e-6) ? 1000.0 : linearizeDepth(dC);
    float z0 = (d0 <= 1e-6) ? 1000.0 : linearizeDepth(d0);
    float z1 = (d1 <= 1e-6) ? 1000.0 : linearizeDepth(d1);
    float z2 = (d2 <= 1e-6) ? 1000.0 : linearizeDepth(d2);
    float z3 = (d3 <= 1e-6) ? 1000.0 : linearizeDepth(d3);

    float zMin = min(zC, min(min(z0, z1), min(z2, z3)));
    float dz = sqrt((z0 - z1) * (z0 - z1) + (z2 - z3) * (z2 - z3));
    float depthEdge = smoothstep(0.14, 0.42, dz / max(zMin, 0.5));

    // Check translucent/water status against opaqueDepth (u12).
    float opC = textureLod(u12, sUv, 0.0).r;
    bool isTransC = (dC > opC + 1e-5);
    float waterThick = isTransC ? max(((opC <= 1e-6) ? 1000.0 : linearizeDepth(opC)) - zC, 0.0) : 0.0;
    float transFade = isTransC ? (1.0 - smoothstep(0.0, 0.25, waterThick)) : 1.0;

    float normEdge = 0.0;
    if (dC > 1e-6 && zC < 72.0) {
        vec2 uvR = clamp(sUv + vec2(t.x, 0.0), vec2(0.0), vec2(1.0));
        vec2 uvU = clamp(sUv + vec2(0.0, t.y), vec2(0.0), vec2(1.0));
        bool isTransR = textureLod(u4, uvR, 0.0).r > textureLod(u12, uvR, 0.0).r + 1e-5;
        bool isTransU = textureLod(u4, uvU, 0.0).r > textureLod(u12, uvU, 0.0).r + 1e-5;

        // Clean subtle shoreline transition edge where water meets dry land.
        float shoreEdge = (isTransC != isTransR || isTransC != isTransU) ? 0.38 : 0.0;

        if (!isTransC || transFade > 0.01) {
            vec4 g1C = textureLod(u6, sUv, 0.0);
            vec3 nC = octDecode(g1C.rg);
            int fC = decodeFlatFaceId(textureLod(u8, sUv, 0.0).a);
            float nd = 0.0;
            float faceDiff = 0.0;
            if (!isTransR) {
                vec3 nR = octDecode(textureLod(u6, uvR, 0.0).rg);
                nd = max(nd, 1.0 - dot(nC, nR));
                int fR = decodeFlatFaceId(textureLod(u8, uvR, 0.0).a);
                if (fC < 6 && fC != fR) faceDiff = 0.72;
            }
            if (!isTransU) {
                vec3 nU = octDecode(textureLod(u6, uvU, 0.0).rg);
                nd = max(nd, 1.0 - dot(nC, nU));
                int fU = decodeFlatFaceId(textureLod(u8, uvU, 0.0).a);
                if (fC < 6 && fC != fU) faceDiff = 0.72;
            }
            float folGate = (g1C.a > 0.85) ? 0.22 : 1.0;
            normEdge = max(smoothstep(0.32, 0.72, nd), faceDiff) * folGate * transFade;
        }
        normEdge = max(normEdge, shoreEdge) * (1.0 - smoothstep(24.0, 72.0, zC));
    }

    // Also suppress grazing-angle flat-water depthEdge ripples (keep only true cliff/shore edges).
    if (isTransC) depthEdge *= 0.65;

    float farFade = 1.0 - smoothstep(65.0, 165.0, zMin);
    return clamp(max(depthEdge * farFade, normEdge * 0.78), 0.0, 1.0);
}

// Filmic S-curve contrast anchored at 0.0 and 1.0:
// NEVER crushes dark twilight/night pixels to RGB(0,0,0) and NEVER clips bright leaves to 255!
vec3 applyFilmicContrast(vec3 srgb, float contrast) {
    vec3 c = bsSaturate3(srgb);
    if (contrast >= 1.0) {
        vec3 s = c * c * (3.0 - 2.0 * c);
        float k = clamp((contrast - 1.0) * 1.15, 0.0, 0.85);
        return mix(c, s, k);
    }
    return bsSaturate3(mix(vec3(0.5), c, clamp(contrast, 0.5, 1.0)));
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec2 res = max(bs.viewport.xy, vec2(1.0));
    vec2 texel = 1.0 / res;
    int styleMode = spStyleMode();

    float pixScale = spPixelateScale();
    bool isPixelated = pixScale > 1.01;
    vec2 sUv = uv;
    ivec2 ditherPx = ivec2(gl_FragCoord.xy);
    if (isPixelated) {
        vec2 cell = floor(gl_FragCoord.xy / pixScale);
        ditherPx = ivec2(cell);
        sUv = clamp((cell + 0.5) * pixScale * texel, vec2(0.0005), vec2(0.9995));
    }

    float ca = spChromaAberration();
    vec3 hdr;
    if (ca > 0.001) {
        vec2 caOff;
        if (styleMode == STYLE_COMIC_POP) {
            // Crisp, restrained horizontal print-registration offset (~40% tighter!).
            caOff = vec2(ca * 0.0013, ca * 0.0003);
        } else {
            vec2 d = sUv - 0.5;
            caOff = d * dot(d, d) * (ca * 0.012);
        }
        vec3 base = isPixelated ? sanitizeHdr(textureLod(u1, sUv, 0.0).rgb, 64.0) : sampleRcas(sUv, texel, spSharpen());
        float r = sanitizeHdr(textureLod(u1, clamp(sUv + caOff, vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0).r;
        float b = sanitizeHdr(textureLod(u1, clamp(sUv - caOff, vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0).b;
        hdr = vec3(r, base.g, b);
    } else {
        hdr = isPixelated ? sanitizeHdr(textureLod(u1, sUv, 0.0).rgb, 64.0) : sampleRcas(sUv, texel, spSharpen());
    }

    // HDR Bloom + authentic red-orange 35mm film halation.
    if (bsHasFlag(BSV2_FLAG_FX_BLOOM)) {
        vec3 bloom0 = sanitizeHdr(textureLod(u2, sUv, 0.0).rgb, 32.0);
        float bStr = clamp(ppBloomStrength(), 0.0, 3.0);
        if (styleMode == STYLE_PRISM) bStr *= 0.62;
        if (styleMode == STYLE_DIORAMA) bStr *= 0.72;
        if (styleMode == STYLE_NEON_RAIN) bStr *= 0.65;
        if (bStr > 0.001) {
            if (styleMode == STYLE_PRISM) {
                vec2 bo = (sUv - 0.5) * 0.011;
                bloom0.r = sanitizeHdr(textureLod(u2, clamp(sUv + bo, vec2(0.0), vec2(1.0)), 0.0).rgb, 32.0).r;
                bloom0.b = sanitizeHdr(textureLod(u2, clamp(sUv - bo, vec2(0.0), vec2(1.0)), 0.0).rgb, 32.0).b;
            }
            hdr += bloom0 * (bStr * 0.18);
        }
        float hal = spHalationStrength();
        if (hal > 0.005) {
            vec3 bloomWide = sanitizeHdr(textureLod(u11, sUv, 0.0).rgb, 32.0);
            vec3 halo = max(bloomWide - bloom0 * 0.26, vec3(0.0));
            float halGain = (styleMode == STYLE_HALCYON_35) ? 0.62 : ((styleMode == STYLE_NEON_RAIN) ? 0.28 : 0.40);
            hdr += vec3(bsLuma(halo)) * vec3(1.0, 0.22, 0.05) * (hal * halGain);
        }
    }

    float lf = spLensFlare();
    if (bsHasFlag(BSV2_FLAG_FX_LENS_FLARE) && lf > 0.01) {
        hdr += evalLensFlare(sUv, lf);
    }

    float autoExp = bsHasFlag(BSV2_FLAG_FX_AUTO_EXPOSURE)
        ? sanitizeFloat(texelFetch(u3, ivec2(0, 0), 0).r, 0.55, 2.8)
        : 1.0;
    float expMul = autoExp * exp2(spAutoExposureBias()) * clamp(ppExposure(), 0.1, 6.0);
    if (styleMode == STYLE_DIORAMA) expMul *= 0.86;
    hdr *= expMul;

    // Purkinje scotopic shift + white balance + toe-safe gain/lift (NEVER crushes dark scenes!).
    hdr = applyPurkinje(hdr, spPurkinje());
    hdr = applyWhiteBalance(hdr, ppWarmth());
    float gain = clamp(ppGradeGain(), 0.25, 2.5);
    float lift = clamp(ppGradeLift(), -0.15, 0.15);
    float gamma = clamp(ppGradeGamma(), 0.5, 2.0);
    if (styleMode == STYLE_PRISM) lift *= 0.28;
    hdr *= gain;
    if (lift >= 0.0) {
        hdr += vec3(lift * 0.14);
    } else {
        // Gentle multiplicative toe deepening instead of subtracting dark pixels to zero!
        float toe = clamp(1.0 + lift * 2.5, 0.72, 1.0);
        hdr *= mix(vec3(toe), vec3(1.0), clamp(hdr * 4.0, vec3(0.0), vec3(1.0)));
    }

    // 6 HDR tonemappers (linear HDR -> linear [0, 1]).
    vec3 lin = applyTonemap(hdr, ppTonemapMode());
    if (abs(gamma - 1.0) > 0.002) {
        lin = pow(max(lin, vec3(0.0)), vec3(1.0 / gamma));
    }

    // Shadow/highlight split-toning.
    lin = applySplitTone(lin, spSplitShadowRgb(), spSplitHighRgb(), spSplitBalance());
    if (styleMode == STYLE_HALCYON_35) {
        // Subtle Kodak Vision3 lifted emerald-teal shadow toe + creamy warm-gold highlights.
        float hl = bsLuma(lin);
        lin += vec3(0.0015, 0.0055, 0.0065) * (1.0 - smoothstep(0.0, 0.22, hl));
        lin = bsSaturate3(lin);
    }

    vec3 srgb = linearToSrgb(lin);

    // Display-space filmic S-curve contrast & saturation.
    float contrast = clamp(ppContrast(), 0.5, 2.0);
    float sat = clamp(ppSat(), 0.0, 2.5);
    if (styleMode == STYLE_PRISM) {
        contrast *= 1.15;
        sat *= 1.16;
    } else if (styleMode == STYLE_SUMI_E) {
        // Preserve rich Hokusai Prussian-indigo water, pine-green trees & vermilion accents!
        sat = clamp(sat * 1.52, 0.0, 2.0);
    } else if (styleMode == STYLE_ASHEN_HOLLOW) {
        // Keep deep crimson sky & ember torches vivid while terrain stays desaturated slate-bone!
        sat = clamp(sat * 1.32, 0.0, 2.0);
        contrast *= 1.12;
    }
    srgb = applyFilmicContrast(srgb, contrast);
    float sl = bsLuma(srgb);
    srgb = bsSaturate3(mix(vec3(sl), srgb, sat));

    // ------------------------------------------------------------------------
    // Stylized Post-FX (each 0-cost behind uniform if!)
    // ------------------------------------------------------------------------
    // Diagonal ink cross-hatching in mid/deep shadows (Sumi-e).
    float hatchStr = spHatchStrength();
    if (hatchStr > 0.01) {
        float lum = bsLuma(srgb);
        vec2 p = gl_FragCoord.xy;
        float wn = textureLod(u10, p * (1.0 / 256.0), 0.0).r;
        float h1 = smoothstep(0.60, 0.88, sin((p.x * 0.72 + p.y * 0.69) * 1.10 + wn * 2.0));
        float h2 = smoothstep(0.62, 0.90, sin((p.x * 0.69 - p.y * 0.72) * 1.22 - wn * 1.8));
        float m1 = (1.0 - smoothstep(0.22, 0.50, lum)) * h1;
        float m2 = (1.0 - smoothstep(0.08, 0.30, lum)) * h2;
        float ink = clamp((m1 * 0.62 + m2 * 0.76) * hatchStr, 0.0, 0.80);
        srgb = mix(srgb, vec3(0.07, 0.065, 0.06), ink);
    }

    // Crisp angled Ben-Day halftone dots in shadow bands & bright sky (Comic Pop).
    float htStr = spHalftoneStrength();
    if (htStr > 0.01) {
        float lum = bsLuma(srgb);
        bool isSkyPx = textureLod(u4, sUv, 0.0).r <= 1e-6;
        const mat2 rot = mat2(0.866, -0.5, 0.5, 0.866); // 30 deg
        vec2 hp = rot * (gl_FragCoord.xy / 6.5);
        float d = length(fract(hp) - 0.5);
        float shRad = (1.0 - smoothstep(0.12, 0.50, lum)) * 0.36;
        float shDot = (shRad > 0.02) ? (1.0 - smoothstep(shRad - 0.035, shRad + 0.035, d)) : 0.0;
        float hiRad = (isSkyPx ? smoothstep(0.45, 0.90, lum) * 0.22 : smoothstep(0.74, 0.96, lum) * 0.20);
        float hiDot = (hiRad > 0.02) ? (1.0 - smoothstep(hiRad - 0.035, hiRad + 0.035, d)) : 0.0;
        srgb = mix(srgb, srgb * vec3(0.46, 0.44, 0.76), shDot * clamp(htStr * 0.72, 0.0, 0.75));
        vec3 hiTint = isSkyPx ? vec3(0.08, 0.14, 0.22) : vec3(0.14, 0.12, 0.06);
        srgb = mix(srgb, min(srgb + hiTint, vec3(1.0)), hiDot * clamp(htStr * 0.42, 0.0, 0.50));
    }

    // Ink contour outlines (Sunlit Meadow, Sumi-e, Comic Pop; underwater seabed suppressed!).
    float outStr = spOutlineStrength();
    if (outStr > 0.01) {
        float edge = evalInkOutline(sUv, texel, styleMode);
        srgb = mix(srgb, spOutlineRgb(), clamp(edge * outStr, 0.0, 0.95));
    }

    // Washi paper grain + gentle warm parchment edge wash (Sumi-e).
    float paper = spPaperGrain();
    if (paper > 0.01) {
        float f0 = textureLod(u10, uv * vec2(3.5, 2.0), 0.0).r;
        float f1 = textureLod(u10, uv * vec2(14.0, 8.0) + vec2(0.3, 0.7), 0.0).b;
        float fiber = (f0 * 0.55 + f1 * 0.45) - 0.5;
        vec3 washi = vec3(0.97, 0.93, 0.84);
        srgb = mix(srgb, srgb * washi, clamp(paper * 0.42, 0.0, 0.60));
        srgb = bsSaturate3(srgb + fiber * paper * 0.095);
        float edgeWash = smoothstep(0.42, 0.80, length(uv - 0.5));
        srgb = mix(srgb, washi * 0.88, edgeWash * clamp(paper * 0.18, 0.0, 0.26));
    }

    // Bayer 8x8 ordered dithering + bit-depth quantization (Cathode 98, 5-bit = 15-bit PSX).
    float dBits = spDitherBits();
    if (dBits >= 1.5) {
        float levels = max(exp2(floor(dBits + 0.5)) - 1.0, 2.0);
        float b = bayer8x8(ditherPx) - 0.5;
        srgb = bsSaturate3(floor(srgb * levels + b * 0.98 + 0.5) / levels);
    }

    // CRT scanlines + aperture-grille phosphor mask (Cathode 98, cozy & unmistakably visible!).
    float crt = spCrtStrength();
    if (crt > 0.01) {
        float scan = 0.5 + 0.5 * sin(gl_FragCoord.y * BS_PI / max(pixScale * 0.55, 1.0));
        int mx = int(gl_FragCoord.x) % 3;
        vec3 mask = (mx == 0) ? vec3(1.09, 0.92, 0.92)
                  : ((mx == 1) ? vec3(0.92, 1.09, 0.92) : vec3(0.92, 0.92, 1.09));
        float scanMul = mix(1.0, 0.68 + 0.36 * scan, clamp(crt * 1.15, 0.0, 1.0));
        srgb = bsSaturate3(srgb * scanMul * mix(vec3(1.0), mask, clamp(crt * 0.90, 0.0, 0.90)));
    }

    // Organic luminance-weighted 35mm film grain.
    float grain = spFilmGrain();
    if (grain > 0.001) {
        vec2 gUv = (gl_FragCoord.xy + r2Jitter(bs.camBlockPos.w) * 256.0) * (1.0 / 256.0);
        float g = textureLod(u10, gUv, 0.0).a - 0.5;
        float g2 = bsHash12(gl_FragCoord.xy + float(bs.camBlockPos.w & 127) * 17.3) - 0.5;
        float lum = bsLuma(srgb);
        float lWeight = (1.0 - smoothstep(0.55, 0.98, lum)) * (0.45 + 0.55 * smoothstep(0.0, 0.18, lum));
        srgb = bsSaturate3(srgb + (g * 0.6 + g2 * 0.4) * (grain * 0.085 * lWeight));
    }

    if (bsHasFlag(BSV2_FLAG_FX_VIGNETTE)) {
        float vig = clamp(ppVignette(), 0.0, 1.0);
        if (vig > 0.001) {
            vec2 d = (uv - 0.5) * vec2(1.15, 1.0);
            srgb *= (1.0 - smoothstep(0.28, 0.92, length(d)) * vig * 0.62);
        }
    }

    if (dBits < 1.5) {
        float d0 = ignTemporal(gl_FragCoord.xy, bs.camBlockPos.w);
        float d1 = ignTemporal(gl_FragCoord.xy + vec2(17.0, 31.0), bs.camBlockPos.w + 13);
        srgb = bsSaturate3(srgb + (d0 + d1 - 1.0) * (1.0 / 255.0));
    }

    // Live `V` Split-Screen Wipe (left = vanilla-lit reconstruction, right = shader).
    float splitPos = bs.transSplit.y;
    if (bsHasFlag(BSV2_FLAG_SPLIT_ENABLED) && splitPos > 0.0) {
        float dxPx = gl_FragCoord.x - splitPos * res.x;
        if (dxPx < 0.0) {
            srgb = reconstructVanillaSrgb(uv);
        }
        float adx = abs(dxPx);
        if (adx < 1.0) {
            srgb = vec3(0.949, 0.949, 0.937); // #F2F2EF
        } else if (adx < 2.0) {
            srgb = vec3(0.024, 0.024, 0.024); // #060606
        }
    }

    // 6-Mode Live Animated Transitions (prevFinalTex -> new frame).
    float rawP = clamp(bs.transSplit.x, 0.0, 1.0);
    if (bsHasFlag(BSV2_FLAG_TRANS_ACTIVE) && bs.prevJitter.w > 0.5 && rawP < 0.999) {
        vec3 colA = sanitize01(textureLod(u9, uv, 0.0).rgb);
        vec3 colB = srgb;
        int mode = clamp(int(bs.ctrl.z), 0, 5);
        // transProgress is already cubic-out eased in gpu.step_transition before BSV2 packing.
        float p = rawP;

        if (mode == TRANS_INSTANT) {
            srgb = (rawP >= 0.5) ? colB : colA;
        } else if (mode == TRANS_FADE) {
            srgb = linearToSrgb(mix(srgbToLinear(colA), srgbToLinear(colB), p));
        } else {
            vec2 px = uv * res;
            float sdPx = 0.0;
            if (mode == TRANS_WIPE) {
                sdPx = px.x - mix(-4.0, res.x + 4.0, p);
            } else if (mode == TRANS_DIAGONAL) {
                const vec2 n = vec2(0.9702957, -0.2419219);
                float dMin = dot(vec2(0.0, res.y), n) - 4.0;
                float dMax = dot(vec2(res.x, 0.0), n) + 4.0;
                sdPx = dot(px, n) - mix(dMin, dMax, p);
            } else if (mode == TRANS_IRIS) {
                vec2 c = res * 0.5;
                sdPx = length(px - c) - p * (length(c) + 4.0);
            } else {
                sdPx = abs(px.x - res.x * 0.5) - p * (res.x * 0.5 + 4.0);
            }

            float dpr = clamp(res.y / 720.0, 1.0, 2.2);
            float aa = 0.85 * dpr;
            srgb = mix(colA, colB, 1.0 - smoothstep(-aa, aa, sdPx));

            float edgeFade = smoothstep(0.0, 0.04, rawP) * (1.0 - smoothstep(0.95, 1.0, rawP));
            float absD = abs(sdPx);
            float seal = (1.0 - smoothstep(1.8 * dpr, 3.0 * dpr, absD)) * 0.35 * edgeFade;
            float glow = (1.0 - smoothstep(0.75 * dpr, 5.0 * dpr, absD)) * 0.28 * edgeFade;
            float core = (1.0 - smoothstep(0.45 * dpr, 1.15 * dpr, absD)) * 0.92 * edgeFade;
            srgb = mix(srgb, vec3(0.02, 0.02, 0.025), seal);
            srgb = bsSaturate3(srgb + vec3(0.95, 0.86, 0.72) * glow);
            srgb = mix(srgb, vec3(0.97, 0.97, 0.96), core);
        }
    }

    outColor = vec4(sanitize01(srgb), 1.0);
}