#version 450

// Terrain G-buffer vertex shader (UberGpuBuffer vertex pulling + 4-corner quad decode).
#include "bs_common.glsl"
#include "bs_terrain.glsl"

layout(location = 0) in ivec3 ChunkPosition;
layout(location = 1) in float ChunkVisibility;
layout(location = 2) in ivec2 BufferStartOffsets;

layout(set = 0, binding = 1) uniform usamplerBuffer u1; // TerrainVertexBuffer (RGBA32_UINT)
layout(set = 0, binding = 2) uniform sampler2D u2;      // matLut (nearest, clamp)

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec4 vTintAo;
layout(location = 2) out vec2 vLight;
layout(location = 3) out vec3 vWorldRel;
layout(location = 4) flat out vec3 vGeoNormal;
layout(location = 5) flat out vec4 vTangent;
layout(location = 6) flat out vec4 vUvBounds;
layout(location = 7) flat out vec4 vMatData;

void main() {
    BsTerrainVertex tv = bsDecodeTerrainFull(u1, BufferStartOffsets, gl_VertexIndex);
    vec4 ml = textureLod(u2, clamp(tv.midUv, vec2(0.0), vec2(1.0)), 0.0);
    uint matId = uint(clamp(floor(ml.r * 255.0 + 0.5), 0.0, 255.0));

    vec3 worldRel = tv.localPos + vec3(ChunkPosition - bs.camBlockPos.xyz) + bs.camOffset.xyz;
    worldRel += bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel));

    float vanillaAo = bsUnbakeCardinalAo(tv.brightness, tv.geoNormal, matId);

    gl_Position = bs.viewProj * vec4(worldRel, 1.0);
    vUv = tv.uv;
    vTintAo = vec4(tv.tint, vanillaAo);
    vLight = tv.light;
    vWorldRel = worldRel;
    vGeoNormal = tv.geoNormal;
    vTangent = tv.tangent;
    vUvBounds = vec4(tv.uvMin, tv.uvMax);
    vMatData = vec4(float(matId), ml.g, ml.b, ml.a);
}
