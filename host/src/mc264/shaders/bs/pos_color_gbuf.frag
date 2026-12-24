#version 450

// Vanilla-redirected untextured Position+Color G-buffer fragment shader.
#define BS_NO_FRAME_UBO
#include "bs_common.glsl"

layout(set = 0, binding = 1, std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(location = 0) in vec4 vColor;

layout(location = 0) out vec4 outGbuf0;
layout(location = 1) out vec4 outGbuf1;
layout(location = 2) out vec4 outGbuf2;
layout(location = 3) out vec4 outGbuf3;

void main() {
    vec4 col = vColor * ColorModulator;
    if (col.a <= 0.001) {
        discard;
    }
    outGbuf0 = vec4(bsSaturate3(col.rgb), 1.0);
    outGbuf1 = vec4(octEncode(vec3(0.0, 1.0, 0.0)), 0.78, LAYER_ENTITY);
    outGbuf2 = vec4(0.25, 0.85, 0.0, 0.0);
    outGbuf3 = vec4(float(MAT_ENTITY) * (1.0 / 255.0), 0.1, 0.3, 6.0 / 7.0);
}
