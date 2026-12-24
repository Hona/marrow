#version 450
// Persistent 16-byte distant-terrain LOD vertex shader (Marrow Gpu.lod_upsert).
// Compiled with: glslc --target-env=vulkan1.0 -O -Werror lod_v16.vert
//
// Slot 0 (per-vertex, stride 16 B, RGBA32_UINT):
//   x: local_x:u16 (0..15) | local_y:u16 (16..31)
//   y: local_z:u16 (0..15) | oct_nx:i8 (16..23) | oct_ny:i8 (24..31)
//   z: rgba:u32 (sRGB R8G8B8A8, R in bits 0..7, A in bits 24..31)
//   w: bl:u4 (0..3) | sl:u4 (4..7) | ao:u8 (8..15) | emissive:u4 (16..19)
//      | mat_kind:u4 (20..23) | flags:u8 (24..31, bit 0 = NO_FACE_SHADE)
//
// Slot 1 (per-instance, stride 32 B):
//   loc 1 (RGBA32_FLOAT, offset 0):  xyz = origin_rel (f64-subtracted on CPU), w = scale_xz
//   loc 2 (RGBA32_UINT,  offset 16): x = scale_y bits, y = lod_level bits, z = fade bits, w = flags
layout(location = 0) in uvec4 inVert;
layout(location = 1) in vec4 inOriginScaleXz;
layout(location = 2) in uvec4 inInstParam;

layout(set = 0, binding = 0, std140) uniform MarrowLodFrame {
    mat4 viewProj;
    vec4 fogColor;
    vec4 fogParams;     // (envStart, envEnd, renderDistStart, renderDistEnd)
    vec4 shadeParams;   // (upShade, downShade, zShade, xShade)
    vec4 miscParams;    // (skyEnd, cloudEnd, linearOut, reserved)
    vec4 seamOriginRel; // xyz = camPos - (originCx*16, minSecY*16, originCz*16) (f64->f32), w = active (0/1)
    vec4 seamParams;    // (sectionCount, radius, reserved, reserved)
} uFrame;

layout(location = 0) out vec4 vColor;
layout(location = 1) out vec2 vLightUv;
layout(location = 2) out vec2 vFogDist; // (spherical, cylindrical)
layout(location = 3) out float vEmissive;
layout(location = 4) flat out float vFade;
layout(location = 5) out vec3 vSeamRel; // camera-relative pos nudged inward along normal for exact seam lookup
layout(location = 6) flat out uint vInstFlags;

vec3 octDecode(vec2 e) {
    vec3 v = vec3(e.xy, 1.0 - abs(e.x) - abs(e.y));
    if (v.z < 0.0) {
        vec2 s = vec2(v.x >= 0.0 ? 1.0 : -1.0, v.y >= 0.0 ? 1.0 : -1.0);
        v.xy = (1.0 - abs(v.yx)) * s;
    }
    float lenSq = dot(v, v);
    return lenSq > 0.0 ? v * inversesqrt(lenSq) : vec3(0.0, 1.0, 0.0);
}

float decodeSnorm8(uint byteVal) {
    int s = int(byteVal & 0xFFu);
    if (s >= 128) {
        s -= 256;
    }
    return clamp(float(s) * (1.0 / 127.0), -1.0, 1.0);
}

void main() {
    float lx = float(inVert.x & 0xFFFFu);
    float ly = float((inVert.x >> 16u) & 0xFFFFu);
    float lz = float(inVert.y & 0xFFFFu);

    float scaleXz = inOriginScaleXz.w;
    float scaleY = uintBitsToFloat(inInstParam.x);
    float fade = clamp(uintBitsToFloat(inInstParam.z), 0.0, 1.0);

    vec3 worldRel = inOriginScaleXz.xyz + vec3(lx * scaleXz, ly * scaleY, lz * scaleXz);
    gl_Position = uFrame.viewProj * vec4(worldRel, 1.0);

    vec2 oct = vec2(decodeSnorm8(inVert.y >> 16u), decodeSnorm8(inVert.y >> 24u));
    vec3 n = octDecode(oct);

    vec4 rgba = vec4(
        float(inVert.z & 0xFFu),
        float((inVert.z >> 8u) & 0xFFu),
        float((inVert.z >> 16u) & 0xFFu),
        float((inVert.z >> 24u) & 0xFFu)
    ) * (1.0 / 255.0);

    uint bl = inVert.w & 0xFu;
    uint sl = (inVert.w >> 4u) & 0xFu;
    float ao = float((inVert.w >> 8u) & 0xFFu) * (1.0 / 255.0);
    float emissive = float((inVert.w >> 16u) & 0xFu) * (1.0 / 15.0);
    uint vFlags = (inVert.w >> 24u) & 0xFFu;

    // Exact Minecraft cardinal face shading on all 6 axes, smooth for interpolated LOD normals.
    float shade = 1.0;
    if ((vFlags & 1u) == 0u) {
        vec3 n2 = n * n;
        float yShade = n.y >= 0.0 ? uFrame.shadeParams.x : uFrame.shadeParams.y;
        shade = n2.y * yShade + n2.z * uFrame.shadeParams.z + n2.x * uFrame.shadeParams.w;
    }

    vColor = vec4(rgba.rgb * (shade * ao), rgba.a);
    vLightUv = (vec2(float(bl), float(sl)) + vec2(0.5)) * (1.0 / 16.0);
    vFogDist = vec2(length(worldRel), max(length(worldRel.xz), abs(worldRel.y)));
    vEmissive = emissive;
    vFade = fade;
    // Nudge 5 mm inward along the face normal so boundary faces at x=16/y=64 test their owning section.
    vSeamRel = worldRel - n * 0.005;
    vInstFlags = inInstParam.w & 0xFFu;
}
