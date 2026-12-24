#version 450
// Persistent 16-byte distant-terrain LOD fragment shader (Marrow Gpu.lod_upsert).
// Compiled three ways:
// - default (no LOD_DITHER, no LOD_SEAM): zero discard so steady-state opaque LOD outside the
//   vanilla seam window keeps early-Z / TBDR HSR.
// - -DLOD_DITHER -DLOD_SEAM: 4x4 Bayer screen-door discard for opaque regions with 0 < fade < 0.999
//   plus zero-lag 128x256 RGBA8_UNORM compiled-section seam-mask discard (LOD_FLAG_AUTO_SEAM_MASK = 2).
// - -DLOD_SEAM: alpha-blended translucent pipeline (alpha * vFade) plus seam-mask discard;
//   also converts sRGB -> linear when uFrame.miscParams.z > 0.5 (Bloodstream v2 HDR forward pass).
layout(location = 0) in vec4 vColor;
layout(location = 1) in vec2 vLightUv;
layout(location = 2) in vec2 vFogDist; // (spherical, cylindrical)
layout(location = 3) in float vEmissive;
layout(location = 4) flat in float vFade;
#ifdef LOD_SEAM
layout(location = 5) in vec3 vSeamRel;
layout(location = 6) flat in uint vInstFlags;
#endif

layout(set = 0, binding = 0, std140) uniform MarrowLodFrame {
    mat4 viewProj;
    vec4 fogColor;
    vec4 fogParams;     // (envStart, envEnd, renderDistStart, renderDistEnd)
    vec4 shadeParams;   // (upShade, downShade, zShade, xShade)
    vec4 miscParams;    // (skyEnd, cloudEnd, linearOut, reserved)
    vec4 seamOriginRel; // xyz = camPos - (originCx*16, minSecY*16, originCz*16) (f64->f32), w = active (0/1)
    vec4 seamParams;    // (sectionCount, radius, reserved, reserved)
} uFrame;

layout(set = 0, binding = 1) uniform sampler2D MarrowLodLightmap;
#ifdef LOD_SEAM
layout(set = 0, binding = 2) uniform sampler2D MarrowLodSeamMask;
#endif

layout(location = 0) out vec4 outColor;

float linearFogValue(float dist, float fogStart, float fogEnd) {
    if (dist <= fogStart) {
        return 0.0;
    }
    if (dist >= fogEnd) {
        return 1.0;
    }
    return (dist - fogStart) / (fogEnd - fogStart);
}

vec3 lodSrgbToLinear(vec3 c) {
    vec3 s = clamp(c, vec3(0.0), vec3(1.0));
    vec3 lo = s * (1.0 / 12.92);
    vec3 hi = pow((s + vec3(0.055)) * (1.0 / 1.055), vec3(2.4));
    return mix(lo, hi, step(vec3(0.04045), s));
}

#ifdef LOD_SEAM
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
#endif

#ifdef LOD_DITHER
float bayer4x4(ivec2 p) {
    int x = p.x & 3;
    int y = p.y & 3;
    int idx = (y << 2) | x;
    const int m[16] = int[16](
         0,  8,  2, 10,
        12,  4, 14,  6,
         3, 11,  1,  9,
        15,  7, 13,  5
    );
    return (float(m[idx]) + 0.5) * (1.0 / 16.0);
}
#endif

void main() {
#ifdef LOD_DITHER
    if (vFade < 0.999 && vFade <= bayer4x4(ivec2(gl_FragCoord.xy))) {
        discard;
    }
    float outAlpha = vColor.a;
#else
    float outAlpha = vColor.a * vFade;
#endif
#ifdef LOD_SEAM
    if ((vInstFlags & 2u) != 0u && isSeamMasked(vSeamRel)) {
        discard;
    }
#endif
    vec2 lmUv = clamp(vLightUv, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
    vec3 lm = texture(MarrowLodLightmap, lmUv).rgb;
    vec3 light = mix(lm, vec3(1.0), clamp(vEmissive, 0.0, 1.0));
    vec3 lit = vColor.rgb * light;

    float envFog = linearFogValue(vFogDist.x, uFrame.fogParams.x, uFrame.fogParams.y);
    float rdFog = linearFogValue(vFogDist.y, uFrame.fogParams.z, uFrame.fogParams.w);
    float fogVal = max(envFog, rdFog);
    vec3 finalRgb = mix(lit, uFrame.fogColor.rgb, fogVal * uFrame.fogColor.a);
    if (uFrame.miscParams.z > 0.5) {
        finalRgb = lodSrgbToLinear(finalRgb);
    }
    outColor = vec4(finalRgb, outAlpha);
}
