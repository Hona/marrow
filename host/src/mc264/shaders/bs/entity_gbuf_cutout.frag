#version 450

// Vanilla-redirected cutout entity G-buffer fragment shader (alpha < 0.1 discard + Sampler1 overlay).
#define BS_NO_FRAME_UBO
#include "bs_common.glsl"

layout(set = 0, binding = 1, std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(set = 0, binding = 2) uniform sampler2D Sampler0;
layout(set = 0, binding = 3) uniform sampler2D Sampler1;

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
    vec4 tex = texture(Sampler0, vUv0);
    if (tex.a < 0.1) {
        discard;
    }
    vec4 col = tex * vColor * ColorModulator;
    if (col.a < 0.05) {
        discard;
    }
    ivec2 ovMax = max(textureSize(Sampler1, 0) - ivec2(1), ivec2(0));
    vec4 ov = texelFetch(Sampler1, clamp(vUv1, ivec2(0), ovMax), 0);
    col.rgb = mix(ov.rgb, col.rgb, ov.a);

    vec3 n = safeNormalize(vWorldNormal, vec3(0.0, 1.0, 0.0));
    if (!gl_FrontFacing) n = -n;

    outGbuf0 = vec4(bsSaturate3(col.rgb), 1.0);
    outGbuf1 = vec4(octEncode(n), 0.65, LAYER_ENTITY);
    outGbuf2 = vec4(clamp(vLight, vec2(0.0), vec2(1.0)), 0.0, (1.0 - ov.a) * 0.25);
    outGbuf3 = vec4(float(MAT_ENTITY) * (1.0 / 255.0), 0.25, 0.25, 6.0 / 7.0);
}
