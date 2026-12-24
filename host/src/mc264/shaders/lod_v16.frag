#version 450
// Persistent 16-byte distant-terrain LOD fragment shader (Marrow Gpu.lod_upsert).
// Compiled twice:
// - default (no LOD_DITHER): zero discard so steady-state opaque LOD keeps early-Z / TBDR HSR;
//   also shared by the alpha-blended translucent pipeline (alpha multiplied by vFade).
// - -DLOD_DITHER: 4x4 Bayer screen-door discard for opaque regions with 0 < fade < 0.999.
layout(location = 0) in vec4 vColor;
layout(location = 1) in vec2 vLightUv;
layout(location = 2) in vec2 vFogDist; // (spherical, cylindrical)
layout(location = 3) in float vEmissive;
layout(location = 4) flat in float vFade;

layout(set = 0, binding = 0, std140) uniform MarrowLodFrame {
    mat4 viewProj;
    vec4 fogColor;
    vec4 fogParams;   // (envStart, envEnd, renderDistStart, renderDistEnd)
    vec4 shadeParams; // (upShade, downShade, zShade, xShade)
    vec4 miscParams;  // (skyEnd, cloudEnd, reserved, reserved)
} uFrame;

layout(set = 0, binding = 1) uniform sampler2D MarrowLodLightmap;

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
    vec2 lmUv = clamp(vLightUv, vec2(0.5 / 16.0), vec2(15.5 / 16.0));
    vec3 lm = texture(MarrowLodLightmap, lmUv).rgb;
    vec3 light = mix(lm, vec3(1.0), clamp(vEmissive, 0.0, 1.0));
    vec3 lit = vColor.rgb * light;

    float envFog = linearFogValue(vFogDist.x, uFrame.fogParams.x, uFrame.fogParams.y);
    float rdFog = linearFogValue(vFogDist.y, uFrame.fogParams.z, uFrame.fogParams.w);
    float fogVal = max(envFog, rdFog);
    vec3 finalRgb = mix(lit, uFrame.fogColor.rgb, fogVal * uFrame.fogColor.a);
    outColor = vec4(finalRgb, outAlpha);
}