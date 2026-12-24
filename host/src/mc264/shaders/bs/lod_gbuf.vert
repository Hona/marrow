#version 450

// Bloodstream v2 G-buffer vertex shader for persistent 16-byte LOD terrain (Gpu.lod_upsert).
// Uses TAA-jittered bs.viewProj (binding 0, BsFrame 1792 B) and preserves unshaded sRGB albedo
// so Bloodstream's deferred pass lights far terrain with the same sun/sky/atmosphere as near chunks.
#include "bs_common.glsl"

layout(location = 0) in uvec4 inVert;
layout(location = 1) in vec4 inOriginScaleXz;
layout(location = 2) in uvec4 inInstParam;

layout(location = 0) out vec4 vAlbedoAo;
layout(location = 1) out vec2 vLight;
layout(location = 2) out vec3 vNormal;
layout(location = 3) out vec3 vSeamRel;
layout(location = 4) out float vEmissive;
layout(location = 5) flat out float vFade;
layout(location = 6) flat out uint vPackedMeta; // bits 0..7 = instFlags, bits 8..11 = matKind

float lodDecodeSnorm8(uint byteVal) {
    int s = int(byteVal & 0xFFu);
    if (s >= 128) {
        s -= 256;
    }
    return clamp(float(s) * (1.0 / 127.0), -1.0, 1.0);
}

vec3 lodOctDecodeSigned(vec2 e) {
    vec3 v = vec3(e.xy, 1.0 - abs(e.x) - abs(e.y));
    if (v.z < 0.0) {
        vec2 s = vec2(v.x >= 0.0 ? 1.0 : -1.0, v.y >= 0.0 ? 1.0 : -1.0);
        v.xy = (1.0 - abs(v.yx)) * s;
    }
    return safeNormalize(v, vec3(0.0, 1.0, 0.0));
}

void main() {
    float lx = float(inVert.x & 0xFFFFu);
    float ly = float((inVert.x >> 16u) & 0xFFFFu);
    float lz = float(inVert.y & 0xFFFFu);

    float scaleXz = inOriginScaleXz.w;
    float scaleY = uintBitsToFloat(inInstParam.x);
    float fade = clamp(uintBitsToFloat(inInstParam.z), 0.0, 1.0);

    vec3 worldRel = inOriginScaleXz.xyz + vec3(lx * scaleXz, ly * scaleY, lz * scaleXz);
    gl_Position = bs.viewProj * vec4(worldRel, 1.0);

    vec2 oct = vec2(lodDecodeSnorm8(inVert.y >> 16u), lodDecodeSnorm8(inVert.y >> 24u));
    vec3 n = lodOctDecodeSigned(oct);

    vec3 rgb = vec3(
        float(inVert.z & 0xFFu),
        float((inVert.z >> 8u) & 0xFFu),
        float((inVert.z >> 16u) & 0xFFu)
    ) * (1.0 / 255.0);

    uint bl = inVert.w & 0xFu;
    uint sl = (inVert.w >> 4u) & 0xFu;
    float ao = float((inVert.w >> 8u) & 0xFFu) * (1.0 / 255.0);
    float emissive = float((inVert.w >> 16u) & 0xFu) * (1.0 / 15.0);
    uint matKind = (inVert.w >> 20u) & 0xFu;

    vAlbedoAo = vec4(rgb, ao);
    vLight = vec2(float(bl), float(sl)) * (1.0 / 15.0);
    vNormal = n;
    vSeamRel = worldRel - n * 0.005;
    vEmissive = emissive;
    vFade = fade;
    vPackedMeta = (inInstParam.w & 0xFFu) | (matKind << 8u);
}
