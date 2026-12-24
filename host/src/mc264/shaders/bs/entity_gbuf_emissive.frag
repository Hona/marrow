#version 450

// Vanilla-redirected emissive entity G-buffer fragment shader (eyes, beacon, glint, no Sampler1).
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
layout(location = 2) flat in ivec2 vUv1;
layout(location = 3) in vec2 vLight;
layout(location = 4) in vec3 vWorldNormal;

layout(location = 0) out vec4 outGbuf0;
layout(location = 1) out vec4 outGbuf1;
layout(location = 2) out vec4 outGbuf2;
layout(location = 3) out vec4 outGbuf3;

void main() {
    vec4 col = texture(Sampler0, vUv0) * vColor * ColorModulator;
    if (col.a < 0.05 || max(col.r, max(col.g, col.b)) < 0.02) {
        discard;
    }

    vec3 n = safeNormalize(vWorldNormal, vec3(0.0, 1.0, 0.0));
    if (!gl_FrontFacing) n = -n;

    outGbuf0 = vec4(bsSaturate3(col.rgb), 1.0);
    outGbuf1 = vec4(octEncode(n), 0.35, LAYER_ENTITY);
    outGbuf2 = vec4(max(vLight.x, 0.8), vLight.y, 0.0, 0.95);
    outGbuf3 = vec4(float(MAT_EMISSIVE_ENTITY) * (1.0 / 255.0), 0.0, 0.0, 6.0 / 7.0);
}
