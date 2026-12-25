#ifndef BS_COMMON_GLSL
#define BS_COMMON_GLSL

// Bloodstream v2 shared constants, std140 UBO layouts, and math helpers.
// Target: GLSL 450, Vulkan 1.0 SPIR-V, and Metal 3.0 MSL via SPIRV-Cross.
// All world-space coordinates and matrices are camera-relative.

const float BS_PI = 3.14159265358979323846;
const float BS_TWO_PI = 6.28318530717958647692;
const float BS_HALF_PI = 1.57079632679489661923;
const float BS_INV_PI = 0.31830988618379067154;
const float BS_INV_FOUR_PI = 0.07957747154594766788;
const float BS_GOLDEN_ANGLE = 2.39996322972865332;

// BSV2 ctrl.x flag bitmask (matches CONTRACT.md Section 4).
const uint BSV2_FLAG_ACTIVE           = 1u << 0u;
const uint BSV2_FLAG_PEEK_VANILLA     = 1u << 1u;
const uint BSV2_FLAG_SPLIT_ENABLED    = 1u << 2u;
const uint BSV2_FLAG_DRAWER_OPEN      = 1u << 3u;
const uint BSV2_FLAG_TRANS_ACTIVE     = 1u << 4u;
const uint BSV2_FLAG_IS_ZIP_PACK      = 1u << 5u;
const uint BSV2_FLAG_FX_BLOOM         = 1u << 6u;
const uint BSV2_FLAG_FX_CLOUDS        = 1u << 7u;
const uint BSV2_FLAG_FX_GODRAYS       = 1u << 8u;
const uint BSV2_FLAG_FX_VIGNETTE      = 1u << 9u;
const uint BSV2_FLAG_FX_SHADOWS       = 1u << 10u;
const uint BSV2_FLAG_FX_GI            = 1u << 11u;
const uint BSV2_FLAG_FX_SSR           = 1u << 12u;
const uint BSV2_FLAG_FX_TAA           = 1u << 13u;
const uint BSV2_FLAG_FX_WAVING        = 1u << 14u;
const uint BSV2_FLAG_FX_COLORED_LIGHT = 1u << 15u;
const uint BSV2_FLAG_FX_PBR           = 1u << 16u;
const uint BSV2_FLAG_FX_AUTO_EXPOSURE = 1u << 17u;
const uint BSV2_FLAG_FX_PUDDLES       = 1u << 18u;
const uint BSV2_FLAG_FX_LENS_FLARE    = 1u << 19u;
const uint BSV2_FLAG_FX_SHADOW_CACHE  = 1u << 20u;
const uint BSV2_FLAG_FX_DOF           = 1u << 21u;
const uint BSV2_FLAG_FX_MOTION_BLUR   = 1u << 22u;
const uint BSV2_FLAG_FX_PROFILER_HUD  = 1u << 23u;
// Host-only ctrl.x bits set by BloodstreamEngine (never populated from BSV2 wire packets).
const uint BS_HOST_FLAG_HAS_EMITTERS   = 1u << 28u; // voxelLight valid and emitterCount > 0
const uint BS_HOST_FLAG_HAS_HALF_DEPTH = 1u << 29u; // giDepth[curr] holds valid R16_FLOAT linear depth
const uint BS_HOST_FLAG_COMPACT_QUAD   = 1u << 30u; // TerrainShaderAccel.compactQuadActive

// R16_FLOAT half-res linear depth sky sentinel (fits cleanly below FP16 max 65504.0).
const float BS_HALF_DEPTH_SKY        = 60000.0;
const float BS_HALF_DEPTH_SKY_THRESH = 50000.0;
// Upper clamp for non-sky R16_FLOAT giDepth (covers 32,768 m far clip while staying strictly below BS_HALF_DEPTH_SKY_THRESH).
const float BS_HALF_DEPTH_MAX        = 45000.0;
const float BS_LOG2E                 = 1.4426950408889634;

// Material IDs (matches CONTRACT.md Section 6).
const uint MAT_DEFAULT         = 0u;
const uint MAT_STONE           = 1u;
const uint MAT_POLISHED        = 2u;
const uint MAT_WOOD            = 3u;
const uint MAT_DIRT_GRASS      = 4u;
const uint MAT_SAND            = 5u;
const uint MAT_SNOW            = 6u;
const uint MAT_METAL           = 7u;
const uint MAT_GOLD_COPPER     = 8u;
const uint MAT_CRYSTAL         = 9u;
const uint MAT_SOFT            = 10u;
const uint MAT_LEAVES          = 11u;
const uint MAT_PLANT_SHORT     = 12u;
const uint MAT_PLANT_TALL_BOT  = 13u;
const uint MAT_PLANT_TALL_TOP  = 14u;
const uint MAT_CROP            = 15u;
const uint MAT_VINE_HANGING    = 16u;
const uint MAT_LILY_PAD        = 17u;
const uint MAT_ORE_EMISSIVE    = 18u;
const uint MAT_EMISSIVE_FULL   = 19u;
const uint MAT_WATER           = 20u;
const uint MAT_ICE             = 21u;
const uint MAT_GLASS_CLEAR     = 22u;
const uint MAT_GLASS_STAINED   = 23u;
const uint MAT_PORTAL          = 24u;
const uint MAT_SLIME_HONEY     = 25u;
const uint MAT_ENTITY          = 26u;
const uint MAT_EMISSIVE_ENTITY = 27u;
const uint MAT_PARTICLE        = 28u;
const uint MAT_LANTERN_HANG    = 29u;
const uint MAT_BIOLUM          = 30u;
const uint MAT_WATER_FLOW      = 31u;
const uint MAT_WATER_OVERLAY   = 32u;

// Forward HDR translucent pass filter modes (WaterPc.passMode, matches BloodstreamPipelines).
const uint BS_TRANS_PASS_ALL          = 0u;
const uint BS_TRANS_PASS_WATER_DEPTH  = 1u;
const uint BS_TRANS_PASS_BEHIND_WATER = 2u;
const uint BS_TRANS_PASS_WATER        = 3u;
const uint BS_TRANS_PASS_FRONT_OTHER  = 4u;

// G-buffer gbuf1.a 2-bit layer mask (RGB10A2_UNORM).
const float LAYER_SKY     = 0.0;
const float LAYER_TERRAIN = 1.0 / 3.0;
const float LAYER_ENTITY  = 2.0 / 3.0;
const float LAYER_FOLIAGE = 1.0;

// Style modes (sp0.x).
const int STYLE_PBR           = 0;
const int STYLE_CEL_PAINTERLY = 1;
const int STYLE_NEON_RAIN     = 2;
const int STYLE_SUMI_E        = 3;
const int STYLE_BOREALIS      = 4;
const int STYLE_CATHODE_98    = 5;
const int STYLE_ASHEN_HOLLOW  = 6;
const int STYLE_HALCYON_35    = 7;
const int STYLE_DIORAMA       = 8;
const int STYLE_COMIC_POP     = 9;
const int STYLE_PRISM         = 10;
const int STYLE_MIRAGE        = 11;

// Cloud modes (sp0.y).
const int CLOUD_OFF       = 0;
const int CLOUD_BLOCKY    = 1;
const int CLOUD_NUBIS     = 2;
const int CLOUD_PAINTERLY = 3;
const int CLOUD_STORM     = 4;

// Sky modes (sp0.z).
const int SKY_PHYSICAL      = 0;
const int SKY_VIVID         = 1;
const int SKY_PASTEL        = 2;
const int SKY_BLOOD_MOON    = 3;
const int SKY_ARCTIC_AURORA = 4;
const int SKY_SMOG_NOIR     = 5;
const int SKY_WOODBLOCK     = 6;
const int SKY_DESERT_DUST   = 7;

// Water modes (sp0.w).
const int WATER_REALISTIC  = 0;
const int WATER_STYLIZED   = 1;
const int WATER_ANIME      = 2;
const int WATER_WOODBLOCK  = 3;
const int WATER_IRIDESCENT = 4;
const int WATER_ICY        = 5;

// Tonemap modes (pp6.w).
const int TONEMAP_ACES           = 0;
const int TONEMAP_REINHARD_JODIE = 1;
const int TONEMAP_UNCHARTED2     = 2;
const int TONEMAP_AGX            = 3;
const int TONEMAP_AGX_PUNCHY     = 4;
const int TONEMAP_PBR_NEUTRAL    = 5;

// Transition modes (ctrl.z).
const int TRANS_INSTANT  = 0;
const int TRANS_WIPE     = 1;
const int TRANS_DIAGONAL = 2;
const int TRANS_IRIS     = 3;
const int TRANS_CURTAIN  = 4;
const int TRANS_FADE     = 5;

// Exact 1,792-byte std140 BsFrame UBO (112 * 16 B, 256-byte aligned).
#ifndef BS_NO_FRAME_UBO
#ifndef BS_FRAME_BINDING
#define BS_FRAME_BINDING 0
#endif
layout(set = 0, binding = BS_FRAME_BINDING, std140) uniform BsFrame {
    mat4 viewMat;              // 0
    mat4 invViewMat;           // 64
    mat4 projMat;              // 128
    mat4 invProjMat;           // 192
    mat4 viewProj;             // 256
    mat4 invViewProj;          // 320
    mat4 unjitteredViewProj;   // 384
    mat4 prevViewProj;         // 448
    mat4 shadowViewProj[4];    // 512
    vec4 shadowAtlasRect[4];   // 768
    vec4 shadowSplits;         // 832
    vec4 shadowInfo;           // 848  (atlasW, atlasH, cascadeCount, shadowMaxDist)
    ivec4 camBlockPos;         // 864  (floorX, floorY, floorZ, frameIndex)
    vec4 camOffset;            // 880  (-fracX, -fracY, -fracZ, timeSec)
    vec4 camDelta;             // 896  (dx, dy, dz, dtSec)
    vec4 camPosMod;            // 912  (modX 4096, camY, modZ 4096, fovRad)
    vec4 viewport;             // 928  (w, h, 1/w, 1/h)
    vec4 jitterNearFar;        // 944  (jitterNdcX, jitterNdcY, zNear, zFar)
    vec4 sunDir;               // 960  (dx, dy, dz, sunAngleRad)
    vec4 moonDir;              // 976  (dx, dy, dz, moonBrightness)
    vec4 shadowLightDir;       // 992  (dx, dy, dz, isDay01)
    vec4 env0;                 // 1008 (rain, thunder, wetnessSmooth, lightningFlash)
    vec4 env1;                 // 1024 (eyeBlockLight, eyeSkyLight, eyeSkySmooth, shadowFade)
    vec4 env2;                 // 1040 (nightVision, blindness, darkness, fluidInCam)
    vec4 env3;                 // 1056 (dimension, biomeTemp, isSnowy, renderDistBlocks)
    vec4 env4;                 // 1072 (moonPhase, dayTime01, vanillaCloudHeight, waterVision)
    vec4 vanillaSkyCol;        // 1088 (linear rgb, starBrightness)
    vec4 vanillaFogCol;        // 1104 (linear rgb, hasColorShadow01)
    vec4 heldLight;            // 1120 (rgb, intensity01)
    vec4 atlasInfo;            // 1136 (w, h, 1/w, 1/h)
    vec4 voxelOrigin;          // 1152 (originRelX, originRelY, originRelZ, voxelValid01)
    uvec4 ctrl;                // 1168 (flags, profile, transMode, historyValid)
    vec4 transSplit;           // 1184 (transProgress, splitPos, activePack, colorShadowRadius)
    vec4 pp[7];                // 1200 (112 B)
    vec4 sp[16];               // 1312 (256 B)
    mat4 colorShadowViewProj;  // 1568 (64 B)
    vec4 quality0;             // 1632 (shadowTaps, usePcss, giSlices, giSteps)
    vec4 quality1;             // 1648 (cloudSteps, volSteps, ssrSteps, useContactShadow)
    vec4 cardinal;             // 1664 (down, up, northSouth, eastWest)
    vec4 biomeWaterCol;        // 1680 (linear rgb, endFlashIntensity)
    vec4 prevJitter;           // 1696 (prevJitterNdcX, prevJitterNdcY, prevSplitPos, hasPrevFinal01)
    // 1712 (80 B -> total 1792 B): [0..3] = mat4(prevViewProj * invViewMat), [4] = prevViewProj * vec4(camDelta.xyz, 0).
    vec4 _reserved[5];
} bs;
#endif

// Exact 1,024-byte std140 BsLights UBO (only emitted when BS_LIGHTS_BINDING is defined).
#ifdef BS_LIGHTS_BINDING
struct BsLight {
    vec4 posRadius;      // xyz = camera-relative world pos, w = radius (m)
    vec4 colorIntensity; // rgb = linear RGB, w = intensity
};

layout(set = 0, binding = BS_LIGHTS_BINDING, std140) uniform BsLights {
    uvec4 lightHeader;   // 0..15   (x = count 0..31)
    BsLight lights[31];  // 16..1007 (31 * 32 = 992 B)
    vec4 _pad;           // 1008..1023 (total 1024 B)
} bsLights;
#endif

// Pure math & color-space utilities (available even when BS_NO_FRAME_UBO is set).
float bsLuma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

float bsSaturate(float x) {
    return clamp(x, 0.0, 1.0);
}

vec3 bsSaturate3(vec3 x) {
    return clamp(x, vec3(0.0), vec3(1.0));
}

vec3 safeNormalize(vec3 v, vec3 fallback) {
    float l2 = dot(v, v);
    if (isnan(l2) || isinf(l2) || l2 < 1e-10) {
        return fallback;
    }
    return v * inversesqrt(l2);
}

vec2 safeNormalize2(vec2 v, vec2 fallback) {
    float l2 = dot(v, v);
    if (isnan(l2) || isinf(l2) || l2 < 1e-10) {
        return fallback;
    }
    return v * inversesqrt(l2);
}

float sanitizeFloat(float x, float lo, float hi) {
    if (isnan(x) || isinf(x)) return lo;
    return clamp(x, lo, hi);
}

vec3 sanitizeHdr(vec3 c, float maxVal) {
    vec3 cl = clamp(c, vec3(0.0), vec3(maxVal));
    cl = mix(cl, vec3(0.0), isnan(c));
    return mix(cl, vec3(0.0), isinf(c));
}

vec3 sanitizeHdr(vec3 c) {
    return sanitizeHdr(c, 64.0);
}

vec3 sanitize01(vec3 c) {
    return sanitizeHdr(c, 1.0);
}

// Exact IEC 61966-2-1 sRGB <-> linear transfer functions.
vec3 srgbToLinear(vec3 c) {
    vec3 s = clamp(c, vec3(0.0), vec3(1.0));
    vec3 lo = s * (1.0 / 12.92);
    vec3 hi = pow((s + vec3(0.055)) * (1.0 / 1.055), vec3(2.4));
    return mix(lo, hi, step(vec3(0.04045), s));
}

vec3 linearToSrgb(vec3 c) {
    vec3 s = clamp(c, vec3(0.0), vec3(1.0));
    vec3 lo = s * 12.92;
    vec3 hi = 1.055 * pow(max(s, vec3(1e-6)), vec3(1.0 / 2.4)) - vec3(0.055);
    return mix(lo, hi, step(vec3(0.0031308), s));
}

// Octahedral unit-normal encoding (matches CONTRACT.md Section 9).
vec2 octEncode(vec3 n) {
    n /= max(abs(n.x) + abs(n.y) + abs(n.z), 1e-6);
    vec2 e = n.z >= 0.0
        ? n.xy
        : (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
    return e * 0.5 + 0.5;
}

vec3 octDecode(vec2 f) {
    f = f * 2.0 - 1.0;
    vec3 n = vec3(f.x, f.y, 1.0 - abs(f.x) - abs(f.y));
    float t = max(-n.z, 0.0);
    n.x += n.x >= 0.0 ? -t : t;
    n.y += n.y >= 0.0 ? -t : t;
    return safeNormalize(n, vec3(0.0, 1.0, 0.0));
}

// Flat cardinal face ID packed into gbuf3.a: 0=-Y, 1=+Y, 2=-Z, 3=+Z, 4=-X, 5=+X, 6=non-axis.
float encodeFlatFace(vec3 n) {
    vec3 a = abs(n);
    if (a.y > 0.992) return (n.y < 0.0 ? 0.0 : 1.0) / 7.0;
    if (a.z > 0.992) return (n.z < 0.0 ? 2.0 : 3.0) / 7.0;
    if (a.x > 0.992) return (n.x < 0.0 ? 4.0 : 5.0) / 7.0;
    return 6.0 / 7.0;
}

int decodeFlatFaceId(float encoded) {
    return clamp(int(floor(encoded * 7.0 + 0.5)), 0, 7);
}

vec3 decodeFlatFace(float encoded, vec3 fallbackNormal) {
    int id = decodeFlatFaceId(encoded);
    if (id == 0) return vec3(0.0, -1.0, 0.0);
    if (id == 1) return vec3(0.0,  1.0, 0.0);
    if (id == 2) return vec3(0.0,  0.0, -1.0);
    if (id == 3) return vec3(0.0,  0.0,  1.0);
    if (id == 4) return vec3(-1.0, 0.0, 0.0);
    if (id == 5) return vec3( 1.0, 0.0, 0.0);
    return fallbackNormal;
}

bool isFoliageMat(uint m) {
    return m >= MAT_LEAVES && m <= MAT_LILY_PAD;
}

bool isCrossPlantMat(uint m) {
    return m >= MAT_PLANT_SHORT && m <= MAT_VINE_HANGING;
}

bool isWaterMat(uint m) {
    return m == MAT_WATER || m == MAT_WATER_FLOW || m == MAT_WATER_OVERLAY;
}

// Interleaved Gradient Noise (Jimenez 2014) + golden-ratio / R2 temporal animation.
float ign(vec2 px) {
    return fract(52.9829189 * fract(dot(px, vec2(0.06711056, 0.00583715))));
}

float ignTemporal(vec2 px, int frameIndex) {
    float f = float(frameIndex & 63);
    return ign(px + 5.588238 * f);
}

vec2 r2Jitter(int frameIndex) {
    float f = float(frameIndex & 255);
    return fract(vec2(0.5) + f * vec2(0.7548776662466927, 0.5698402909980532));
}

// Trilinear sample of 64x32x64 colored blocklight packed in 512x256 (8x4 tiles of 64x64).
// Stored as sqrt(linear) RGB with A = max(r, g, b); clamped to [0.5, 63.5] per tile.
vec4 sampleVoxelLight(sampler2D tex, vec3 worldRel, vec3 originRel) {
    vec3 p = worldRel - originRel;
    if (any(lessThan(p, vec3(0.0))) || any(greaterThan(p, vec3(64.0, 32.0, 64.0)))) {
        return vec4(0.0);
    }
    vec3 edge = min(p, vec3(64.0, 32.0, 64.0) - p);
    float fade = clamp(min(min(edge.x, edge.z) / 6.0, edge.y / 4.0), 0.0, 1.0);
    float yf = clamp(p.y - 0.5, 0.0, 31.0);
    int y0 = int(floor(yf));
    int y1 = min(y0 + 1, 31);
    float fy = yf - float(y0);
    vec2 xz = clamp(p.xz, vec2(0.5), vec2(63.5));
    vec2 uv0 = (vec2(float(y0 & 7) * 64.0, float(y0 >> 3) * 64.0) + xz) / vec2(512.0, 256.0);
    vec2 uv1 = (vec2(float(y1 & 7) * 64.0, float(y1 >> 3) * 64.0) + xz) / vec2(512.0, 256.0);
    vec4 s = mix(textureLod(tex, uv0, 0.0), textureLod(tex, uv1, 0.0), fy);
    return vec4(s.rgb * s.rgb, s.a) * fade;
}

// Hillaire 2020 horizon-warped Sky-View LUT lookup (192x108).
// v = 0.5 + 0.5 * sign(sinT) * sqrt(abs(sinT)), u = acos(cosPhi) / PI.
vec4 sampleSkyLut(sampler2D skyLut, vec3 dir, vec3 sunDir) {
    vec3 d = safeNormalize(dir, vec3(0.0, 1.0, 0.0));
    float sinT = clamp(d.y, -1.0, 1.0);
    float v = 0.5 + 0.5 * (sinT >= 0.0 ? 1.0 : -1.0) * sqrt(abs(sinT));
    vec2 dHor = d.xz;
    vec2 sHor = sunDir.xz;
    float dLen = length(dHor);
    float sLen = length(sHor);
    float cosPhi = (dLen > 1e-4 && sLen > 1e-4)
        ? clamp(dot(dHor, sHor) / (dLen * sLen), -1.0, 1.0)
        : 1.0;
    float u = acos(cosPhi) * BS_INV_PI;
    // Clamp half-texel inside 192x108 for clean horizon/pole interpolation.
    vec2 uv = clamp(vec2(u, v), vec2(0.5 / 192.0, 0.5 / 108.0), vec2(1.0 - 0.5 / 192.0, 1.0 - 0.5 / 108.0));
    return textureLod(skyLut, uv, 0.0);
}

// Cosine spectral palette for thin-film iridescence (Prism).
vec3 bsIridescence(float phase) {
    return 0.5 + 0.5 * cos(BS_TWO_PI * (phase + vec3(0.0, 0.33, 0.67)));
}

// Accessors and projection helpers requiring BsFrame.
#ifndef BS_NO_FRAME_UBO

bool bsHasFlag(uint bit) {
    return (bs.ctrl.x & bit) != 0u;
}

mat4 bsViewToPrevClip() {
    return mat4(bs._reserved[0], bs._reserved[1], bs._reserved[2], bs._reserved[3]);
}

vec4 bsCamDeltaClip() {
    return bs._reserved[4];
}

// PackParams (pp[0..6])
float ppExposure()       { return bs.pp[0].x; }
float ppBloomStrength()  { return bs.pp[0].y; }
float ppBloomThreshold() { return bs.pp[0].z; }
float ppSat()            { return bs.pp[0].w; }
float ppContrast()       { return bs.pp[1].x; }
float ppWarmth()         { return bs.pp[1].y; }
float ppFogDensity()     { return bs.pp[1].z; }
float ppShadowBoost()    { return bs.pp[1].w; }
vec3  ppSunSrgb()        { return bs.pp[2].xyz; }
float ppAoStrength()     { return bs.pp[2].w; }
vec3  ppSkySrgb()        { return bs.pp[3].xyz; }
float ppGodrayStrength() { return bs.pp[3].w; }
vec3  ppFogSrgb()        { return bs.pp[4].xyz; }
float ppCloudDensity()   { return bs.pp[4].w; }
vec3  ppWaterTintSrgb()  { return bs.pp[5].xyz; }
float ppVignette()       { return bs.pp[5].w; }
float ppGradeLift()      { return bs.pp[6].x; }
float ppGradeGamma()     { return bs.pp[6].y; }
float ppGradeGain()      { return bs.pp[6].z; }
int   ppTonemapMode()    { return clamp(int(floor(bs.pp[6].w + 0.5)), 0, 5); }

// StyleParams (sp[0..15])
int   spStyleMode()            { return clamp(int(floor(bs.sp[0].x + 0.5)), 0, 11); }
int   spCloudMode()            { return clamp(int(floor(bs.sp[0].y + 0.5)), 0, 4); }
int   spSkyMode()              { return clamp(int(floor(bs.sp[0].z + 0.5)), 0, 7); }
int   spWaterMode()            { return clamp(int(floor(bs.sp[0].w + 0.5)), 0, 5); }
float spShadowSoftness()       { return clamp(bs.sp[1].x, 0.0, 4.0); }
float spSssStrength()          { return clamp(bs.sp[1].y, 0.0, 3.0); }
float spPbrStrength()          { return clamp(bs.sp[1].z, 0.0, 2.5); }
float spEmissiveBoost()        { return clamp(bs.sp[1].w, 0.0, 6.0); }
float spColoredLightStrength() { return clamp(bs.sp[2].x, 0.0, 4.0); }
float spWetnessOverride()      { return bs.sp[2].y; }
float spAuroraStrength()       { return clamp(bs.sp[2].z, 0.0, 3.0); }
float spStarStrength()         { return clamp(bs.sp[2].w, 0.0, 3.0); }
float spBiolumStrength()       { return clamp(bs.sp[3].x, 0.0, 3.0); }
float spOutlineStrength()      { return clamp(bs.sp[3].y, 0.0, 2.5); }
float spCelBands()             { return clamp(bs.sp[3].z, 0.0, 8.0); }
float spKuwaharaRadius()       { return clamp(bs.sp[3].w, 0.0, 5.0); }
vec3  spOutlineRgb()           { return bsSaturate3(bs.sp[4].xyz); }
float spHatchStrength()        { return clamp(bs.sp[4].w, 0.0, 2.0); }
float spPaperGrain()           { return clamp(bs.sp[5].x, 0.0, 2.0); }
float spHalftoneStrength()     { return clamp(bs.sp[5].y, 0.0, 2.0); }
float spPixelateScale()        { return clamp(bs.sp[5].z, 0.0, 8.0); }
float spDitherBits()           { return clamp(bs.sp[5].w, 0.0, 8.0); }
float spCrtStrength()          { return clamp(bs.sp[6].x, 0.0, 1.5); }
float spHalationStrength()     { return clamp(bs.sp[6].y, 0.0, 2.5); }
float spAnamorphicBloom()      { return clamp(bs.sp[6].z, 0.0, 2.0); }
float spChromaAberration()     { return clamp(bs.sp[6].w, 0.0, 2.0); }
float spFilmGrain()            { return clamp(bs.sp[7].x, 0.0, 2.0); }
float spDofTiltShift()         { return clamp(bs.sp[7].y, 0.0, 2.0); }
float spDofFocusDist()         { return clamp(bs.sp[7].z, 0.5, 250.0); }
float spDofAperture()          { return clamp(bs.sp[7].w, 0.0, 1.5); }
float spHeatHaze()             { return clamp(bs.sp[8].x, 0.0, 2.0); }
float spIridescence()          { return clamp(bs.sp[8].y, 0.0, 2.0); }
float spLensFlare()            { return clamp(bs.sp[8].z, 0.0, 2.5); }
float spSharpen()              { return clamp(bs.sp[8].w, 0.0, 2.0); }
float spPurkinje()             { return clamp(bs.sp[9].x, 0.0, 2.0); }
float spWaterWaveAmp()         { return clamp(bs.sp[9].y, 0.0, 3.0); }
float spWaterClarity()         { return bs.sp[9].z > 0.001 ? clamp(bs.sp[9].z, 0.15, 4.0) : 1.0; }
float spWaterFoam()            { return clamp(bs.sp[9].w, 0.0, 3.0); }
float spWaterCaustics()        { return clamp(bs.sp[10].x, 0.0, 3.0); }
float spHeightFogDensity()     { return clamp(bs.sp[10].y, 0.0, 3.0); }
float spHeightFogY()           { return bs.sp[10].z; }
float spWindStrength()         { return clamp(bs.sp[10].w, 0.0, 3.0); }
float spSunSize()              { return bs.sp[11].x > 0.001 ? clamp(bs.sp[11].x, 0.25, 5.0) : 1.0; }
float spMoonSize()             { return bs.sp[11].y > 0.001 ? clamp(bs.sp[11].y, 0.25, 5.0) : 1.0; }
float spRimStrength()          { return clamp(bs.sp[11].z, 0.0, 3.0); }
float spAutoExposureBias()     { return clamp(bs.sp[11].w, -3.0, 3.0); }
vec3  spRimRgb()               { return bsSaturate3(bs.sp[12].xyz); }
float spShadowTintStrength()   { return clamp(bs.sp[12].w, 0.0, 2.0); }
vec3  spSplitShadowRgb()       { return max(bs.sp[13].xyz, vec3(0.0)); }
float spSplitBalance()         { return clamp(bs.sp[13].w, -1.0, 1.0); }
vec3  spSplitHighRgb()         { return max(bs.sp[14].xyz, vec3(0.0)); }
float spCloudCoverage()        { return bs.sp[14].w > 0.001 ? clamp(bs.sp[14].w, 0.05, 0.98) : 0.48; }
float spCloudHeightScale()     { return bs.sp[15].x > 0.01 ? clamp(bs.sp[15].x, 0.35, 2.5) : 1.0; }
float spFogMieG()              { return bs.sp[15].y > 0.001 ? clamp(bs.sp[15].y, 0.05, 0.92) : 0.72; }
float spAmbientBoost()         { return bs.sp[15].z > 0.001 ? clamp(bs.sp[15].z, 0.1, 3.0) : 1.0; }
float spGiStrength()           { return clamp(bs.sp[15].w, 0.0, 3.0); }

int bsDimension()  { return clamp(int(floor(bs.env3.x + 0.5)), 0, 2); }
int bsFluidInCam() { return clamp(int(floor(bs.env2.w + 0.5)), 0, 3); }
float bsWetness()  { return spWetnessOverride() >= 0.0 ? bsSaturate(spWetnessOverride()) : bsSaturate(bs.env0.z); }
float bsTime()     { return bs.camOffset.w; }

// Reversed-Z [1..0] linear view-space depth in positive meters (matches vanilla oit_common.glsl).
float linearizeDepth(float rawDepth) {
    float denom = rawDepth + bs.projMat[2][2];
    if (rawDepth <= 0.0 || denom <= 1e-9) {
        return max(bs.jitterNearFar.w, 1024.0);
    }
    return clamp(bs.projMat[3][2] / denom, 0.01, 1e5);
}

// Reconstruct camera-relative world position from screen UV [0,1] and reversed-Z depth.
vec3 reconstructWorldRel(vec2 uv, float rawDepth) {
    vec4 ndc = vec4(uv * 2.0 - 1.0, rawDepth, 1.0);
    vec4 wp = bs.invViewProj * ndc;
    return wp.xyz / max(abs(wp.w), 1e-9) * (wp.w >= 0.0 ? 1.0 : -1.0);
}

// Reconstruct view-space position (right-handed, -Z forward).
vec3 reconstructViewPos(vec2 uv, float rawDepth) {
    vec4 ndc = vec4(uv * 2.0 - 1.0, rawDepth, 1.0);
    vec4 vp = bs.invProjMat * ndc;
    return vp.xyz / max(abs(vp.w), 1e-9) * (vp.w >= 0.0 ? 1.0 : -1.0);
}

// Unit world-space view ray for a sky pixel (uses mid-depth 0.5 to avoid w=0 at infinity).
vec3 reconstructRayDir(vec2 uv) {
    vec4 ndc = vec4(uv * 2.0 - 1.0, 0.5, 1.0);
    vec4 wp = bs.invViewProj * ndc;
    vec3 p = wp.xyz / max(abs(wp.w), 1e-7) * (wp.w >= 0.0 ? 1.0 : -1.0);
    return safeNormalize(p, vec3(0.0, 0.0, -1.0));
}

// Temporal reprojection from current camera-relative world position to previous frame UV.
// Returns vec3(prevUv.x, prevUv.y, valid01).
vec3 reprojectPrevUv(vec3 worldRel) {
    vec3 prevRel = worldRel + bs.camDelta.xyz;
    vec4 prevClip = bs.prevViewProj * vec4(prevRel, 1.0);
    if (prevClip.w <= 1e-4) {
        return vec3(-1.0, -1.0, 0.0);
    }
    vec2 puv = (prevClip.xy / prevClip.w) * 0.5 + 0.5;
    bool inside = puv.x >= 0.0 && puv.x <= 1.0 && puv.y >= 0.0 && puv.y <= 1.0;
    return vec3(puv, inside ? 1.0 : 0.0);
}

// Pure rotational reprojection for sky and distant clouds.
vec3 reprojectSkyUv(vec3 rayDir) {
    vec4 prevClip = bs.prevViewProj * vec4(rayDir, 0.0);
    if (prevClip.w <= 1e-4) {
        return vec3(-1.0, -1.0, 0.0);
    }
    vec2 puv = (prevClip.xy / prevClip.w) * 0.5 + 0.5;
    bool inside = puv.x >= 0.0 && puv.x <= 1.0 && puv.y >= 0.0 && puv.y <= 1.0;
    return vec3(puv, inside ? 1.0 : 0.0);
}

#endif // BS_NO_FRAME_UBO

#endif // BS_COMMON_GLSL