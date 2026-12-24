#version 450

// Cutout terrain G-buffer fragment shader (alpha test < 0.5, two-sided foliage normals).
#define BS_FRAGMENT_STAGE
#include "bs_common.glsl"
#include "bs_terrain.glsl"

layout(set = 0, binding = 3) uniform sampler2D u3; // blockAtlas

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec4 vTintAo;
layout(location = 2) in vec2 vLight;
layout(location = 3) in vec3 vWorldRel;
layout(location = 4) flat in vec3 vGeoNormal;
layout(location = 5) flat in vec4 vTangent;
layout(location = 6) flat in vec4 vUvBounds;
layout(location = 7) flat in vec4 vMatData;

layout(location = 0) out vec4 outGbuf0;
layout(location = 1) out vec4 outGbuf1;
layout(location = 2) out vec4 outGbuf2;
layout(location = 3) out vec4 outGbuf3;

void main() {
    vec2 px = (bs.atlasInfo.x > 0.5 && bs.atlasInfo.y > 0.5)
        ? bs.atlasInfo.zw
        : (1.0 / max(vec2(textureSize(u3, 0)), vec2(1.0)));
    vec4 tex = bsSampleAtlasCrisp(u3, vUv, px);
    if (tex.a < 0.5) {
        discard;
    }
    bsEncodeTerrainGbuf(
        u3, tex, vUv, px, vTintAo, vLight, vWorldRel,
        vGeoNormal, vTangent, vUvBounds, vMatData,
        true, gl_FrontFacing,
        outGbuf0, outGbuf1, outGbuf2, outGbuf3
    );
}
