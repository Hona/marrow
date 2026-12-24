#version 450

// 1x1 R16_FLOAT restrained eye-adaptation pass.
// 6x6 = 36-tap center-weighted geometric-mean (log2) luminance.
// Range [0.55, 2.8] with fast snap-adaptation on large instant time_override jumps.
#include "bs_common.glsl"

layout(set = 0, binding = 1) uniform sampler2D u1; // taaOrHdr (linear, clamp)
layout(set = 0, binding = 2) uniform sampler2D u2; // exposureTex[prev] (nearest, clamp)

layout(location = 0) in vec2 vUv;
layout(location = 0) out float outExposure;

void main() {
    if (!bsHasFlag(BSV2_FLAG_FX_AUTO_EXPOSURE)) {
        outExposure = 1.0;
        return;
    }

    float logSum = 0.0;
    float wSum = 0.0;
    for (int y = 0; y < 6; y++) {
        for (int x = 0; x < 6; x++) {
            vec2 uv = (vec2(float(x), float(y)) + 0.5) * (1.0 / 6.0);
            vec2 d = uv - vec2(0.5);
            float w = exp(-dot(d, d) * 6.5);
            vec3 c = sanitizeHdr(textureLod(u1, uv, 0.0).rgb, 16.0);
            float lum = clamp(bsLuma(c), 0.006, 12.0);
            logSum += log2(lum) * w;
            wSum += w;
        }
    }

    float avgLum = exp2(logSum / max(wSum, 1e-4));
    float isNightOutdoors = (1.0 - smoothstep(-0.14, 0.12, bs.sunDir.y)) * smoothstep(0.25, 0.85, bs.env1.z);
    float maxExp = mix(2.6, 1.45, isNightOutdoors);
    float target = clamp(pow(0.34 / max(avgLum, 0.008), 0.42), 0.55, maxExp);

    if (bs.ctrl.w == 0u) {
        outExposure = target;
        return;
    }

    float prevExp = sanitizeFloat(texelFetch(u2, ivec2(0, 0), 0).r, 0.55, 2.8);
    float dt = clamp(bs.camDelta.w, 0.0005, 0.25);
    float evJump = abs(log2(target / max(prevExp, 0.05)));
    float speed = (target < prevExp) ? 3.2 : 1.6;
    float k = 1.0 - exp(-dt * speed);
    // Avoid lagging overly dark/bright after an instant time_override or preset jump.
    if (evJump > 1.2) {
        k = max(k, 1.0 - exp(-dt * 12.0));
        k = max(k, 0.45);
    } else if (evJump > 0.65) {
        k = max(k, 1.0 - exp(-dt * 6.0));
    }
    outExposure = clamp(mix(prevExp, target, k), 0.55, 2.8);
}