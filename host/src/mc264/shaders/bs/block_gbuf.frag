#version 450

// Vanilla-redirected BLOCK / PARTICLE G-buffer fragment shader.
// Computes flat geometric world normal from screen derivatives and ensures it faces the camera.
#define BS_NO_FRAME_UBO
#include "bs_common.glsl"

layout(set = 0, binding = 1, std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(set = 0, binding = 2) uniform sampler2D Sampler0;

layout(location = 0) in vec4 vColor;
layout(location = 1) in vec2 vUv0;
layout(location = 2) in vec2 vLight;
layout(location = 3) in vec3 vWorldRel;

layout(location = 0) out vec4 outGbuf0;
layout(location = 1) out vec4 outGbuf1;
layout(location = 2) out vec4 outGbuf2;
layout(location = 3) out vec4 outGbuf3;

void main() {
    // Evaluate derivatives in uniform control flow before discard.
    vec3 nRaw = cross(dFdx(vWorldRel), dFdy(vWorldRel));
    vec4 col = texture(Sampler0, vUv0) * vColor * ColorModulator;
    if (col.a < 0.1) {
        discard;
    }

    vec3 n = safeNormalize(nRaw, vec3(0.0, 1.0, 0.0));
    // Orient toward camera (vWorldRel points camera -> fragment); immune to Vulkan/Metal dFdy sign.
    if (dot(n, vWorldRel) > 0.0) {
        n = -n;
    }

    outGbuf0 = vec4(bsSaturate3(col.rgb), 1.0);
    outGbuf1 = vec4(octEncode(n), 0.72, LAYER_ENTITY);
    outGbuf2 = vec4(clamp(vLight, vec2(0.0), vec2(1.0)), 0.0, 0.0);
    outGbuf3 = vec4(float(MAT_ENTITY) * (1.0 / 255.0), 0.15, 0.30, encodeFlatFace(n));
}
