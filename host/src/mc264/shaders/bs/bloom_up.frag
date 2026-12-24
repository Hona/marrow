#version 450

// 9-tap 3x3 tent-filter HDR bloom upsample (drawn with BlendFunction.ADDITIVE).
// Push constant: 16 bytes (srcTexelX, srcTexelY, weight, 0.0).
#define BS_NO_FRAME_UBO
#include "bs_common.glsl"

layout(set = 0, binding = 0) uniform sampler2D u0; // srcTex (linear, clamp)

layout(push_constant) uniform BloomUpPc {
    vec4 p0; // (srcTexelX, srcTexelY, weight, 0.0)
} pc;

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outColor;

vec3 s(vec2 off) {
    return sanitizeHdr(textureLod(u0, clamp(vUv + off, vec2(0.0), vec2(1.0)), 0.0).rgb, 32.0);
}

void main() {
    float x = pc.p0.x;
    float y = pc.p0.y;
    float weight = max(pc.p0.z, 0.0);

    vec3 acc = s(vec2(-x,  y)) + s(vec2(0.0,  y)) * 2.0 + s(vec2(x,  y))
             + s(vec2(-x, 0.0)) * 2.0 + s(vec2(0.0, 0.0)) * 4.0 + s(vec2(x, 0.0)) * 2.0
             + s(vec2(-x, -y)) + s(vec2(0.0, -y)) * 2.0 + s(vec2(x, -y));
    acc *= (1.0 / 16.0);

    outColor = vec4(sanitizeHdr(acc * weight, 32.0), 1.0);
}