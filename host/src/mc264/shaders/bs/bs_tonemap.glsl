#ifndef BS_TONEMAP_GLSL
#define BS_TONEMAP_GLSL

// 6 HDR tonemappers, white balance, Purkinje scotopic shift, split-toning, and Bayer 8x8.
// Requires bs_common.glsl included first.

vec3 applyWhiteBalance(vec3 lin, float warmth) {
    float w = clamp(warmth, -0.8, 0.8);
    vec3 wb = vec3(1.0 + w * 0.22, 1.0 + w * 0.025, 1.0 - w * 0.22);
    // Preserve approximate luminance so warmth shifts color temperature cleanly.
    wb /= max(bsLuma(wb), 0.25);
    return lin * wb;
}

// Subtle scotopic Purkinje rod-vision shift in very dim night/cave lighting.
vec3 applyPurkinje(vec3 lin, float strength) {
    if (strength <= 0.001) return lin;
    // Rod sensitivity peaks near cyan-blue (~500 nm).
    float rod = dot(lin, vec3(0.06, 0.48, 0.46));
    float lum = bsLuma(lin);
    float scotopic = exp(-lum * 16.0) * clamp(strength, 0.0, 1.5) * 0.58;
    vec3 rodCol = vec3(rod) * vec3(0.56, 0.78, 1.28);
    return mix(lin, rodCol, clamp(scotopic, 0.0, 0.72));
}

// 0: Stephen Hill ACES RRT + ODT fit (linear in -> linear out [0,1]).
vec3 bsRrtAndOdtFit(vec3 v) {
    vec3 a = v * (v + vec3(0.0245786)) - vec3(0.000090537);
    vec3 b = v * (0.983729 * v + vec3(0.4329510)) + vec3(0.238081);
    return a / max(b, vec3(1e-5));
}

vec3 tonemapAcesHill(vec3 x) {
    const mat3 acesIn = mat3(
        0.59719, 0.07600, 0.02840,
        0.35458, 0.90834, 0.13383,
        0.04823, 0.01566, 0.83777
    );
    const mat3 acesOut = mat3(
         1.60475, -0.10208, -0.00327,
        -0.53108,  1.10813, -0.07276,
        -0.07367, -0.00605,  1.07602
    );
    vec3 v = acesIn * max(x * 1.05, vec3(0.0));
    v = bsRrtAndOdtFit(max(v, vec3(0.0)));
    return bsSaturate3(acesOut * v);
}

// 1: Luminance-preserving Reinhard-Jodie (linear in -> linear out [0,1]).
vec3 tonemapReinhardJodie(vec3 v) {
    vec3 s = max(v * 1.15, vec3(0.0));
    float l = bsLuma(s);
    vec3 tv = s / (vec3(1.0) + s);
    return bsSaturate3(mix(s / (1.0 + l), tv, tv));
}

// 2: Uncharted 2 / Hable filmic (linear in -> linear out [0,1]).
vec3 bsUncharted2Partial(vec3 x) {
    const float A = 0.15;
    const float B = 0.50;
    const float C = 0.10;
    const float D = 0.20;
    const float E = 0.02;
    const float F = 0.30;
    return ((x * (A * x + C * B) + D * E) / (x * (A * x + B) + D * F)) - E / F;
}

vec3 tonemapUncharted2(vec3 x) {
    vec3 curr = bsUncharted2Partial(max(x, vec3(0.0)) * 2.0);
    vec3 whiteScale = vec3(1.0) / bsUncharted2Partial(vec3(11.2));
    return bsSaturate3(curr * whiteScale);
}

// 3 & 4: Troy Sobotka AgX (minimal 6th-order sigmoid fit, linear in -> linear out [0,1]).
vec3 tonemapAgx(vec3 x, bool punchy) {
    const mat3 agxInset = mat3(
        0.842479062253094, 0.0423280722610123, 0.0423756549057051,
        0.0784335999999992, 0.878468636469772, 0.0784336,
        0.0792237451477643, 0.0791661274605434, 0.879142973793104
    );
    const mat3 agxOutset = mat3(
         1.19687900512017, -0.0528968517574562, -0.0529716355144438,
        -0.0980208811483368, 1.15190312990417, -0.0980434501171241,
        -0.0990297440797205, -0.0989611768448433, 1.15107367264116
    );
    const float minEv = -12.47393;
    const float maxEv = 4.026069;

    vec3 v = max(agxInset * max(x, vec3(0.0)), vec3(1e-10));
    v = clamp((log2(v) - minEv) / (maxEv - minEv), vec3(0.0), vec3(1.0));

    // Default contrast sigmoid approximation (IOLITE / Sobotka).
    vec3 v2 = v * v;
    vec3 v4 = v2 * v2;
    vec3 e = 15.5 * v4 * v2
           - 40.14 * v4 * v
           + 31.96 * v4
           - 6.868 * v2 * v
           + 0.4298 * v2
           + 0.1191 * v
           - 0.00232;
    e = bsSaturate3(e);

    // Optional AgX Punchy look in AgX log/sigmoid display space (before outset).
    if (punchy) {
        e = pow(max(e, vec3(0.0)), vec3(1.28));
        float l = bsLuma(e);
        e = bsSaturate3(vec3(l) + 1.32 * (e - vec3(l)));
    } else {
        e = pow(max(e, vec3(0.0)), vec3(1.08));
        float l = bsLuma(e);
        e = bsSaturate3(vec3(l) + 1.12 * (e - vec3(l)));
    }

    vec3 outDisp = bsSaturate3(agxOutset * e);
    // AgX sigmoid output is encoded at gamma 2.2; return linear so final.frag applies exact IEC sRGB.
    return pow(max(outDisp, vec3(0.0)), vec3(2.2));
}

// 5: Khronos PBR Neutral Tone Mapper (exact official specification, linear in -> linear out [0,1]).
vec3 tonemapPbrNeutral(vec3 color) {
    const float startCompression = 0.8 - 0.04;
    color = max(color, vec3(0.0));
    float x = min(color.r, min(color.g, color.b));
    float offset = x < 0.08 ? x - 6.25 * x * x : 0.04;
    color -= offset;

    float peak = max(color.r, max(color.g, color.b));
    if (peak < startCompression) {
        return bsSaturate3(color);
    }

    const float d = 1.0 - startCompression;
    float newPeak = 1.0 - d * d / (peak + d - startCompression);
    color *= newPeak / max(peak, 1e-6);

    float g = 1.0 - 1.0 / (0.15 * (peak - newPeak) + 1.0);
    return bsSaturate3(mix(color, vec3(newPeak), g));
}

vec3 applyTonemap(vec3 hdr, int mode) {
    if (mode == TONEMAP_ACES)           return tonemapAcesHill(hdr);
    if (mode == TONEMAP_REINHARD_JODIE) return tonemapReinhardJodie(hdr);
    if (mode == TONEMAP_UNCHARTED2)     return tonemapUncharted2(hdr);
    if (mode == TONEMAP_AGX)            return tonemapAgx(hdr, false);
    if (mode == TONEMAP_AGX_PUNCHY)     return tonemapAgx(hdr, true);
    return tonemapPbrNeutral(hdr);
}

// Luminance-preserving shadow/highlight split-toning in post-tonemap linear [0,1].
// Achromatic inputs (0,0,0), (0.5,0.5,0.5), and (1,1,1) are exact no-ops.
vec3 bsSplitTintMul(vec3 c) {
    float hi = max(c.r, max(c.g, c.b));
    float lo = min(c.r, min(c.g, c.b));
    float chroma = hi - lo;
    if (chroma < 0.005) return vec3(1.0);
    float lum = max(bsLuma(c), 0.12);
    vec3 norm = clamp(c / lum, vec3(0.35), vec3(1.85));
    float amt = clamp(chroma * 1.85, 0.0, 0.85);
    return mix(vec3(1.0), norm, amt);
}

vec3 applySplitTone(vec3 lin01, vec3 shadowRgb, vec3 highRgb, float balance) {
    vec3 shMul = bsSplitTintMul(shadowRgb);
    vec3 hiMul = bsSplitTintMul(highRgb);
    float l = bsLuma(lin01);
    float pivot = clamp(0.45 - balance * 0.25, 0.12, 0.88);
    float wHi = smoothstep(max(pivot - 0.35, 0.0), min(pivot + 0.35, 1.0), l);
    float wSh = (1.0 - wHi) * smoothstep(0.0, 0.06, l);
    vec3 mul = mix(vec3(1.0), shMul, wSh);
    mul = mix(mul, hiMul, wHi * 0.85);
    return bsSaturate3(lin01 * mul);
}

// Branchless 8x8 Bayer ordered dither threshold in [0, 1).
float bayer8x8(ivec2 p) {
    uint x = uint(p.x) & 7u;
    uint y = uint(p.y) & 7u;
    uint m = x ^ y;
    uint v = ((m & 1u) << 5u) | ((y & 1u) << 4u)
           | ((m & 2u) << 2u) | ((y & 2u) << 1u)
           | ((m & 4u) >> 1u) | ((y & 4u) >> 2u);
    return (float(v) + 0.5) * (1.0 / 64.0);
}

#endif // BS_TONEMAP_GLSL