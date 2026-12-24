#version 450

// Vanilla-redirected entity/item G-buffer vertex shader (DefaultVertexFormat.ENTITY).
// Uniform names match vanilla: Projection (b0), DynamicTransforms (b1), plus BsFrame (b4).
#define BS_FRAME_BINDING 4
#include "bs_common.glsl"

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1;
layout(location = 4) in ivec2 UV2;
layout(location = 5) in vec3 Normal;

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
layout(location = 2) flat out ivec2 vUv1;
layout(location = 3) out vec2 vLight;
layout(location = 4) out vec3 vWorldNormal;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vColor = Color;
    vUv0 = UV0;
    vUv1 = UV1;
    vLight = clamp(vec2(UV2) * (1.0 / 240.0), vec2(0.0), vec2(1.0));
    vec3 wn = mat3(bs.invViewMat) * (mat3(ModelViewMat) * Normal);
    vWorldNormal = safeNormalize(wn, vec3(0.0, 1.0, 0.0));
}
