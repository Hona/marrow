#version 450

// Ultra-lean solid terrain shadow vertex shader: 0 outputs, no matLut fetch, 3 texelFetches.
#include "bs_common.glsl"
#include "bs_terrain.glsl"

layout(location = 0) in ivec3 ChunkPosition;
layout(location = 1) in float ChunkVisibility;
layout(location = 2) in ivec2 BufferStartOffsets;

layout(set = 0, binding = 1) uniform usamplerBuffer u1; // TerrainVertexBuffer (RGBA32_UINT)

layout(push_constant) uniform ShadowPc {
    uint cascadeIdx;
    uint isColorPass;
    float alphaCutoff;
    float pad;
} pc;

void main() {
    vec3 localPos = bsDecodeTerrainPosOnly(u1, BufferStartOffsets, gl_VertexIndex);
    vec3 worldRel = localPos + vec3(ChunkPosition - bs.camBlockPos.xyz) + bs.camOffset.xyz;
    uint c = min(pc.cascadeIdx, 3u);
    gl_Position = bs.shadowViewProj[c] * vec4(worldRel, 1.0);
}
