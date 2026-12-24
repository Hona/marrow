#version 450

// Colored translucent shadow fragment shader (RGBA16_FLOAT + D32_FLOAT).
// Writes transmitted linear RGB tint in .rgb and reversed-Z gl_FragCoord.z in .a.
#define BS_NO_FRAME_UBO
#include "bs_common.glsl"

layout(set = 0, binding = 3) uniform sampler2D u3; // blockAtlas

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec3 vTint;
layout(location = 2) flat in uint vMatId;

layout(location = 0) out vec4 outTint;

void main() {
    // Water-only sections are skipped on the CPU (water absorption runs in water.frag/deferred.frag);
    // discard water here too so mixed water + ice/glass sections never create a 16-block tint seam.
    if (vMatId == MAT_WATER) {
        discard;
    }
    vec4 tex = texture(u3, vUv);
    if (tex.a < 0.05) {
        discard;
    }

    vec3 tint = vec3(1.0);
    if (vMatId == MAT_ICE) {
        tint = vec3(0.72, 0.88, 1.0);
    } else if (vMatId == MAT_GLASS_CLEAR) {
        if (tex.a < 0.35) {
            discard;
        }
        tint = vec3(0.92, 0.96, 1.0);
    } else if (vMatId == MAT_PORTAL) {
        tint = vec3(0.68, 0.24, 0.96);
    } else {
        // Stained glass, slime, honey, and other colored translucents.
        vec3 colLin = srgbToLinear(tex.rgb * vTint);
        float opacity = clamp(tex.a * 1.18, 0.0, 0.92);
        // Keep stained-glass projection vibrant and luminous rather than muddy dark.
        vec3 vivid = pow(max(colLin, vec3(0.004)), vec3(0.78));
        tint = mix(vec3(1.0), vivid, opacity);
    }

    outTint = vec4(bsSaturate3(tint), gl_FragCoord.z);
}
