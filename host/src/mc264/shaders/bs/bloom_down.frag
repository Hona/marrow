#version 450

// Jimenez (2014) 13-tap HDR bloom downsample with optional soft-knee threshold,
// Karis 5-group partial average (mip 0, zero fireflies), and anamorphic streak widening.
// Push constant: 32 bytes (p0 = srcTexelX, srcTexelY, threshold, isFirst; p1 = anamorphic, knee, 0, 0).
#define BS_NO_FRAME_UBO
#include "bs_common.glsl"

layout(set = 0, binding = 0) uniform sampler2D u0; // srcTex (linear, clamp)

layout(push_constant) uniform BloomDownPc {
    vec4 p0; // (srcTexelX, srcTexelY, threshold, isFirst)
    vec4 p1; // (anamorphic, knee, 0, 0)
} pc;

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outColor;

vec3 softThreshold(vec3 c, float threshold, float knee) {
    float br = max(c.r, max(c.g, c.b));
    float k = max(knee, 1e-4);
    float rq = clamp(br - threshold + k, 0.0, 2.0 * k);
    rq = (rq * rq) / (4.0 * k + 1e-5);
    float w = max(rq, br - threshold) / max(br, 1e-4);
    return c * clamp(w, 0.0, 1.0);
}

float karisWeight(vec3 c) {
    return 1.0 / (1.0 + bsLuma(c));
}

vec3 fetchSrc(vec2 uv, bool isFirst, float threshold, float knee) {
    vec3 c = sanitizeHdr(textureLod(u0, clamp(uv, vec2(0.0), vec2(1.0)), 0.0).rgb, 32.0);
    return isFirst ? softThreshold(c, threshold, knee) : c;
}

void main() {
    float anam = clamp(pc.p1.x, 0.0, 2.0);
    vec2 tx = pc.p0.xy;
    if (anam > 0.01) {
        tx.x *= (1.0 + anam * 2.2);
        tx.y *= max(1.0 - anam * 0.22, 0.55);
    }
    float threshold = max(pc.p0.z, 0.0);
    bool isFirst = pc.p0.w > 0.5;
    float knee = (pc.p1.y > 0.0001) ? pc.p1.y : max(threshold * 0.45, 0.20);

    vec2 uv = vUv;
    float x = tx.x;
    float y = tx.y;

    // 13-tap Jimenez footprint:
    // a - b - c
    // - j - k -
    // d - e - f
    // - l - m -
    // g - h - i
    vec3 a = fetchSrc(uv + vec2(-2.0 * x,  2.0 * y), isFirst, threshold, knee);
    vec3 b = fetchSrc(uv + vec2( 0.0,      2.0 * y), isFirst, threshold, knee);
    vec3 c = fetchSrc(uv + vec2( 2.0 * x,  2.0 * y), isFirst, threshold, knee);

    vec3 d = fetchSrc(uv + vec2(-2.0 * x,  0.0),     isFirst, threshold, knee);
    vec3 e = fetchSrc(uv,                             isFirst, threshold, knee);
    vec3 f = fetchSrc(uv + vec2( 2.0 * x,  0.0),     isFirst, threshold, knee);

    vec3 g = fetchSrc(uv + vec2(-2.0 * x, -2.0 * y), isFirst, threshold, knee);
    vec3 h = fetchSrc(uv + vec2( 0.0,     -2.0 * y), isFirst, threshold, knee);
    vec3 i = fetchSrc(uv + vec2( 2.0 * x, -2.0 * y), isFirst, threshold, knee);

    vec3 j = fetchSrc(uv + vec2(-x,  y), isFirst, threshold, knee);
    vec3 k = fetchSrc(uv + vec2( x,  y), isFirst, threshold, knee);
    vec3 l = fetchSrc(uv + vec2(-x, -y), isFirst, threshold, knee);
    vec3 m = fetchSrc(uv + vec2( x, -y), isFirst, threshold, knee);

    vec3 g0 = (a + b + d + e) * 0.25;
    vec3 g1 = (b + c + e + f) * 0.25;
    vec3 g2 = (d + e + g + h) * 0.25;
    vec3 g3 = (e + f + h + i) * 0.25;
    vec3 g4 = (j + k + l + m) * 0.25;

    vec3 res;
    if (isFirst) {
        // Karis partial-average across the 5 overlapping 2x2 boxes.
        float w0 = karisWeight(g0) * 0.125;
        float w1 = karisWeight(g1) * 0.125;
        float w2 = karisWeight(g2) * 0.125;
        float w3 = karisWeight(g3) * 0.125;
        float w4 = karisWeight(g4) * 0.500;
        res = (g0 * w0 + g1 * w1 + g2 * w2 + g3 * w3 + g4 * w4) / max(w0 + w1 + w2 + w3 + w4, 1e-5);
    } else {
        res = g4 * 0.5 + (g0 + g1 + g2 + g3) * 0.125;
    }

    outColor = vec4(sanitizeHdr(res, 32.0), 1.0);
}