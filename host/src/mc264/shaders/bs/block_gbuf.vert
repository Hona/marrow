#version 450

// Vanilla-redirected BLOCK / PARTICLE / POSITION_COLOR_TEX_LIGHTMAP G-buffer vertex shader.
#define BS_FRAME_BINDING 4
#include "bs_common.glsl"

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV2;

layout(set = 0, binding = 0, std140) uniform Projection {
    mat4 ProjMat;
};

layout(set = 0, binding = 1, std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(location = 0) out vec4 vColor;
layout(location = 1) out vec2 vUv0;
layout(location = 2) out vec2 vLight;
layout(location = 3) out vec3 vWorldRel;

void main() {
    vec4 viewPos = ModelViewMat * vec4(Position + ModelOffset, 1.0);
    gl_Position = ProjMat * viewPos;
    vColor = Color;
    vUv0 = UV0;
    vLight = clamp(vec2(UV2) * (1.0 / 240.0), vec2(0.0), vec2(1.0));
    vWorldRel = (bs.invViewMat * vec4(viewPos.xyz, 1.0)).xyz;
}
