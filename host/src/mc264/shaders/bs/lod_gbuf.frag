#version 450

// Bloodstream v2 4-MRT G-buffer fragment shader for persistent 16-byte LOD terrain (Gpu.lod_upsert).
// Supports 4x4 Bayer fade-in/out and zero-lag 128x256 RGBA8_UNORM compiled-section seam masking.
#define BS_NO_FRAME_UBO
#include "bs_common.glsl"

layout(set = 0, binding = 1, std140) uniform MarrowLodFrame {
    mat4 viewProj;
    vec4 fogColor;
    vec4 fogParams;
    vec4 shadeParams;
    vec4 miscParams;
    vec4 seamOriginRel; // xyz = camPos - (originCx*16, minSecY*16, originCz*16) (f64->f32), w = active (0/1)
    vec4 seamParams;    // (sectionCount, radius, reserved, reserved)
} uFrame;

layout(set = 0, binding = 2) uniform sampler2D MarrowLodSeamMask;

layout(location = 0) in vec4 vAlbedoAo;
layout(location = 1) in vec2 vLight;
layout(location = 2) in vec3 vNormal;
layout(location = 3) in vec3 vSeamRel;
layout(location = 4) in float vEmissive;
layout(location = 5) flat in float vFade;
layout(location = 6) flat in uint vPackedMeta;

layout(location = 0) out vec4 outGbuf0;
layout(location = 1) out vec4 outGbuf1;
layout(location = 2) out vec4 outGbuf2;
layout(location = 3) out vec4 outGbuf3;

float bayer4x4(ivec2 p) {
    int idx = ((p.y & 3) << 2) | (p.x & 3);
    const int m[16] = int[16](
         0,  8,  2, 10,
        12,  4, 14,  6,
         3, 11,  1,  9,
        15,  7, 13,  5
    );
    return (float(m[idx]) + 0.5) * (1.0 / 16.0);
}

bool isSeamMasked(vec3 seamRel) {
    if (uFrame.seamOriginRel.w < 0.5) {
        return false;
    }
    vec3 p = seamRel + uFrame.seamOriginRel.xyz;
    ivec3 sec = ivec3(floor(p * (1.0 / 16.0)));
    int secCount = int(uFrame.seamParams.x + 0.5);
    if (sec.x < 0 || sec.x >= 128 || sec.z < 0 || sec.z >= 128 || sec.y < 0 || sec.y >= secCount) {
        return false;
    }
    int rad = int(uFrame.seamParams.y + 0.5);
    if (abs(sec.x - 64) > rad || abs(sec.z - 64) > rad) {
        return false;
    }
    int row = (sec.z << 1) + (sec.y >= 32 ? 1 : 0);
    vec4 t = texelFetch(MarrowLodSeamMask, ivec2(sec.x, row), 0);
    uint bitInWord = uint(sec.y & 31);
    uint ch = bitInWord >> 3u;
    float c = (ch == 0u) ? t.r : ((ch == 1u) ? t.g : ((ch == 2u) ? t.b : t.a));
    uint byteVal = uint(clamp(floor(c * 255.0 + 0.5), 0.0, 255.0));
    return ((byteVal >> (bitInWord & 7u)) & 1u) != 0u;
}

void main() {
    if (vFade < 0.999 && vFade <= bayer4x4(ivec2(gl_FragCoord.xy))) {
        discard;
    }
    uint instFlags = vPackedMeta & 0xFFu;
    if ((instFlags & 2u) != 0u && isSeamMasked(vSeamRel)) {
        discard;
    }

    vec3 n = safeNormalize(vNormal, vec3(0.0, 1.0, 0.0));
    if (!gl_FrontFacing) {
        n = -n;
    }

    uint matKind = (vPackedMeta >> 8u) & 0xFu;
    uint matId = MAT_DIRT_GRASS;
    float rough = 0.86;
    float metal = 0.0;
    float sss = 0.05;
    float porosity = 0.45;
    float emissive = clamp(vEmissive, 0.0, 1.0);
    float layerMask = LAYER_TERRAIN;

    if (matKind == 1u) {
        // LOD_MAT_FOLIAGE
        matId = MAT_LEAVES;
        rough = 0.72;
        sss = 0.65;
        porosity = 0.35;
        layerMask = LAYER_FOLIAGE;
    } else if (matKind == 2u) {
        // LOD_MAT_WATER
        matId = MAT_WATER;
        rough = 0.08;
        sss = 0.20;
        porosity = 0.0;
    } else if (matKind == 3u) {
        // LOD_MAT_TRANSLUCENT
        matId = MAT_GLASS_CLEAR;
        rough = 0.12;
        sss = 0.10;
        porosity = 0.0;
    } else if (matKind == 4u) {
        // LOD_MAT_LAVA
        matId = MAT_EMISSIVE_FULL;
        rough = 0.55;
        sss = 0.0;
        porosity = 0.0;
        emissive = max(emissive, 0.90);
    } else if (matKind == 5u) {
        // LOD_MAT_SNOW_ICE
        matId = MAT_SNOW;
        rough = 0.62;
        sss = 0.45;
        porosity = 0.25;
    } else if (matKind == 6u) {
        // LOD_MAT_STONE_METAL
        matId = MAT_STONE;
        rough = 0.78;
        metal = 0.10;
        sss = 0.0;
        porosity = 0.30;
    }

    outGbuf0 = vec4(clamp(vAlbedoAo.rgb, vec3(0.0), vec3(1.0)), clamp(vAlbedoAo.a, 0.0, 1.0));
    outGbuf1 = vec4(octEncode(n), rough, layerMask);
    outGbuf2 = vec4(clamp(vLight.x, 0.0, 1.0), clamp(vLight.y, 0.0, 1.0), metal, emissive);
    outGbuf3 = vec4(float(matId) * (1.0 / 255.0), sss, porosity, encodeFlatFace(n));
}
