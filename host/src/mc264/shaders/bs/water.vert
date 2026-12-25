#version 450

// Forward HDR translucent terrain vertex shader (water, stained/clear glass, ice, slime/honey, portal).
// Paired with water.frag and water_depth.frag; uses CHUNK_DATA_INSTANCED VB0.
#include "bs_common.glsl"
#include "bs_terrain.glsl"

layout(location = 0) in ivec3 ChunkPosition;
layout(location = 1) in float ChunkVisibility;
layout(location = 2) in ivec2 BufferStartOffsets;

layout(set = 0, binding = 2) uniform usamplerBuffer u2; // TerrainVertexBuffer (RGBA32_UINT)
layout(set = 0, binding = 3) uniform sampler2D u3;      // matLut (nearest, clamp)

layout(push_constant) uniform WaterPc {
    uint passMode;
    uint pad0;
    uint pad1;
    uint pad2;
} pc;

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec3 vTint;
layout(location = 2) out vec2 vLight;
layout(location = 3) out vec3 vWorldRel;
layout(location = 4) flat out vec3 vGeoNormal;
layout(location = 5) flat out uint vMatId;
layout(location = 6) flat out uint vPassMode;

void main() {
    BsTerrainVertex tv = bsDecodeTerrainFull(u2, BufferStartOffsets, gl_VertexIndex);
    vec4 ml = textureLod(u3, clamp(tv.midUv, vec2(0.0), vec2(1.0)), 0.0);
    uint matId = uint(clamp(floor(ml.r * 255.0 + 0.5), 0.0, 255.0));

    uint mode = pc.passMode;
    bool isWater = isWaterMat(matId);
    bool wantWaterOnly = (mode == BS_TRANS_PASS_WATER_DEPTH || mode == BS_TRANS_PASS_WATER);
    bool wantOtherOnly = (mode == BS_TRANS_PASS_BEHIND_WATER || mode == BS_TRANS_PASS_FRONT_OTHER);
    if ((wantWaterOnly && !isWater) || (wantOtherOnly && isWater)) {
        // All 4 corners of a quad share tv.midUv, so the whole quad collapses outside clip space.
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        vUv = vec2(0.0);
        vTint = vec3(1.0);
        vLight = vec2(0.0);
        vWorldRel = vec3(0.0);
        vGeoNormal = vec3(0.0, 1.0, 0.0);
        vMatId = matId;
        vPassMode = mode;
        return;
    }

    vec3 worldRel = tv.localPos + vec3(ChunkPosition - bs.camBlockPos.xyz) + bs.camOffset.xyz;
    worldRel += bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel));

    gl_Position = bs.viewProj * vec4(worldRel, 1.0);
    vUv = tv.uv;
    vTint = tv.tint;
    vLight = tv.light;
    vWorldRel = worldRel;
    vGeoNormal = tv.geoNormal;
    vMatId = matId;
    vPassMode = mode;
}