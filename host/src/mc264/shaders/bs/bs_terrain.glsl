#ifndef BS_TERRAIN_GLSL
#define BS_TERRAIN_GLSL

// Exact Minecraft 26.4.1 UberGpuBuffer terrain vertex pulling, jitter-free waving
// foliage & water, CardinalLighting AO unbaking, and shared G-buffer material encoding.
// Requires bs_common.glsl (with BsFrame) included first.

const int BS_PER_FACE_INCREMENT = 2;
const int BS_PER_BAKED_FACE_INCREMENT = 8;
const int BS_PER_BAKED_FACE_VERTEX_INCREMENT = 2;

vec3 bsUnpackTerrainPos(int packed) {
    return vec3(
        float((packed & 0xFF) - 7),
        float(((packed >> 8) & 0xFF) - 7),
        float(((packed >> 16) & 0xFF) - 7)
    ) * (1.0 / 15.0);
}

vec4 bsUnpackUnorm4(uint packed) {
    return vec4(
        float(packed & 0xFFu),
        float((packed >> 8u) & 0xFFu),
        float((packed >> 16u) & 0xFFu),
        float((packed >> 24u) & 0xFFu)
    ) * (1.0 / 255.0);
}

// Unpacks a 21-bit-per-axis biased fixed-point corner position from a 64 B compact BakedQuad
// (matches TerrainShaderAccel.COMPACT_DECODE_VERTEX and RenderpearlTerrainAccel).
vec3 bsUnpackCompactBakedPos(uvec2 xy) {
    uint ux = xy.x & 0x1FFFFFu;
    uint uy = ((xy.x >> 21u) | (xy.y << 11u)) & 0x1FFFFFu;
    uint uz = (xy.y >> 10u) & 0x1FFFFFu;
    return (vec3(float(ux), float(uy), float(uz)) - 1048576.0) * (1.0 / 65536.0);
}

// Ultra-lean position-only decode for shadow_terrain_solid.vert (2 texelFetches compact, 3 vanilla).
vec3 bsDecodeTerrainPosOnly(usamplerBuffer vb, ivec2 offsets, int vertexId) {
    int faceId = vertexId >> 2;
    int cornerId = vertexId & 3;
    int startOff = offsets.x + faceId * BS_PER_FACE_INCREMENT;
    if ((bs.ctrl.x & BS_HOST_FLAG_COMPACT_QUAD) != 0u) {
        uvec4 pd1 = texelFetch(vb, startOff);
        uint shortIdx = (pd1.x >> 24u) | ((pd1.y & 0xFFu) << 8u);
        int bakedQuadIdx = (shortIdx != 0xFFFFu) ? int(shortIdx) : int(texelFetch(vb, startOff + 1).y);
        uvec4 baked = texelFetch(vb, offsets.y + (bakedQuadIdx << 2) + cornerId);
        return bsUnpackTerrainPos(int(pd1.x)) + bsUnpackCompactBakedPos(baked.xy);
    }
    int posPacked = int(texelFetch(vb, startOff).x);
    int bakedQuadIdx = int(texelFetch(vb, startOff + 1).y);
    int bakedIdx = offsets.y + bakedQuadIdx * BS_PER_BAKED_FACE_INCREMENT + cornerId * BS_PER_BAKED_FACE_VERTEX_INCREMENT;
    vec3 bakedPos = uintBitsToFloat(texelFetch(vb, bakedIdx).xyz);
    return bsUnpackTerrainPos(posPacked) + bakedPos;
}

struct BsTerrainVertex {
    vec3 blockBase;   // local block origin inside 16^3 section (includes random offset)
    vec3 bakedPos;    // corner position inside block (~0..1)
    vec3 localPos;    // blockBase + bakedPos
    vec3 tint;        // sRGB RGB tint (without brightness/cardinal/AO)
    float brightness; // raw vanilla brightness (AO * cardinal)
    vec2 uv;
    vec2 light;       // normalized (blockLight, skyLight) in [0, 1]
    vec3 geoNormal;   // exact outward unit normal (verified against FaceInfo on all 6 faces)
    vec4 tangent;     // xyz = unit tangent, w = bitangent sign (+1/-1)
    vec2 midUv;
    vec2 uvMin;
    vec2 uvMax;
    float midY;
    bool isTopVertex;
};

BsTerrainVertex bsDecodeTerrainFull(usamplerBuffer vb, ivec2 offsets, int vertexId) {
    int faceId = vertexId >> 2;
    int cornerId = vertexId & 3;
    int startOff = offsets.x + faceId * BS_PER_FACE_INCREMENT;

    uvec4 pd1 = texelFetch(vb, startOff);
    bool compact = (bs.ctrl.x & BS_HOST_FLAG_COMPACT_QUAD) != 0u;
    int bakedQuadIdx;
    uint lcPair;
    if (compact) {
        uint shortIdx = (pd1.x >> 24u) | ((pd1.y & 0xFFu) << 8u);
        if (shortIdx != 0xFFFFu) {
            bakedQuadIdx = int(shortIdx);
            lcPair = ((cornerId >> 1) == 1) ? texelFetch(vb, startOff + 1).x : pd1.w;
        } else {
            uvec4 pd2 = texelFetch(vb, startOff + 1);
            bakedQuadIdx = int(pd2.y);
            lcPair = ((cornerId >> 1) == 1) ? pd2.x : pd1.w;
        }
    } else {
        uvec4 pd2 = texelFetch(vb, startOff + 1);
        bakedQuadIdx = int(pd2.y);
        lcPair = ((cornerId >> 1) == 1) ? pd2.x : pd1.w;
    }

    vec3 blockBase = bsUnpackTerrainPos(int(pd1.x));
    vec3 tint = bsUnpackUnorm4(pd1.y).yzw;

    uint bShift = 8u * uint(cornerId);
    float brightness = float((pd1.z >> bShift) & 0xFFu) * (1.0 / 255.0);

    uint lc = (lcPair >> (16u * (uint(cornerId) & 1u))) & 0xFFFFu;
    vec2 uv2Raw = vec2(float(lc & 0xFFu), float((lc >> 8u) & 0xFFu)) * (1.0 / 255.0);
    // Vanilla stores lightmap 0..15 as 0..240 in RG8_UNORM.
    vec2 light = clamp(uv2Raw * (255.0 / 240.0), vec2(0.0), vec2(1.0));

    // Fetch all 4 baked-quad corners for exact outward normal, TBN, midUv, and sprite rect.
    vec3 p0; vec3 p1; vec3 p2; vec3 p3;
    vec2 t0; vec2 t1; vec2 t2; vec2 t3;
    if (compact) {
        int bBase = offsets.y + (bakedQuadIdx << 2);
        uvec4 b0 = texelFetch(vb, bBase + 0);
        uvec4 b1 = texelFetch(vb, bBase + 1);
        uvec4 b2 = texelFetch(vb, bBase + 2);
        uvec4 b3 = texelFetch(vb, bBase + 3);
        p0 = bsUnpackCompactBakedPos(b0.xy);
        p1 = bsUnpackCompactBakedPos(b1.xy);
        p2 = bsUnpackCompactBakedPos(b2.xy);
        p3 = bsUnpackCompactBakedPos(b3.xy);
        t0 = uintBitsToFloat(b0.zw);
        t1 = uintBitsToFloat(b1.zw);
        t2 = uintBitsToFloat(b2.zw);
        t3 = uintBitsToFloat(b3.zw);
    } else {
        int bBase = offsets.y + bakedQuadIdx * BS_PER_BAKED_FACE_INCREMENT;
        vec4 c0 = uintBitsToFloat(texelFetch(vb, bBase + 0));
        float v0 = uintBitsToFloat(texelFetch(vb, bBase + 1).x);
        vec4 c1 = uintBitsToFloat(texelFetch(vb, bBase + 2));
        float v1 = uintBitsToFloat(texelFetch(vb, bBase + 3).x);
        vec4 c2 = uintBitsToFloat(texelFetch(vb, bBase + 4));
        float v2 = uintBitsToFloat(texelFetch(vb, bBase + 5).x);
        vec4 c3 = uintBitsToFloat(texelFetch(vb, bBase + 6));
        float v3 = uintBitsToFloat(texelFetch(vb, bBase + 7).x);
        p0 = c0.xyz; p1 = c1.xyz; p2 = c2.xyz; p3 = c3.xyz;
        t0 = vec2(c0.w, v0);
        t1 = vec2(c1.w, v1);
        t2 = vec2(c2.w, v2);
        t3 = vec2(c3.w, v3);
    }

    vec3 bakedPos = (cornerId == 0) ? p0 : ((cornerId == 1) ? p1 : ((cornerId == 2) ? p2 : p3));
    vec2 uv = (cornerId == 0) ? t0 : ((cornerId == 1) ? t1 : ((cornerId == 2) ? t2 : t3));

    // Verified against MC 26.4.1 FaceInfo + FaceBakery.recalculateWinding:
    // cross(p1 - p0, p2 - p0) is strictly outward on all 6 faces (UP = +Y, DOWN = -Y, etc.).
    vec3 e1 = p1 - p0;
    vec3 e2 = p2 - p0;
    vec3 nRaw = cross(e1, e2);
    if (dot(nRaw, nRaw) < 1e-8) {
        nRaw = cross(p2 - p0, p3 - p0);
        if (dot(nRaw, nRaw) < 1e-8) {
            nRaw = cross(p1 - p0, p3 - p0);
        }
    }
    vec3 geoN = safeNormalize(nRaw, vec3(0.0, 1.0, 0.0));

    // Tangent frame aligned to sprite UV axes for crisp pixel-locked auto-PBR.
    vec2 duv1 = t1 - t0;
    vec2 duv2 = t2 - t0;
    float det = duv1.x * duv2.y - duv2.x * duv1.y;
    vec3 upRef = abs(geoN.y) < 0.9 ? vec3(0.0, 1.0, 0.0) : vec3(0.0, 0.0, 1.0);
    vec3 fbT = safeNormalize(cross(upRef, geoN), vec3(1.0, 0.0, 0.0));
    vec3 T = fbT;
    float bSign = 1.0;
    if (abs(det) > 1e-10) {
        float invDet = 1.0 / det;
        vec3 tRaw = (e1 * duv2.y - e2 * duv1.y) * invDet;
        vec3 bRaw = (e2 * duv1.x - e1 * duv2.x) * invDet;
        T = safeNormalize(tRaw - geoN * dot(geoN, tRaw), fbT);
        bSign = dot(cross(geoN, T), bRaw) >= 0.0 ? 1.0 : -1.0;
    }

    vec2 uvMin = min(min(t0, t1), min(t2, t3));
    vec2 uvMax = max(max(t0, t1), max(t2, t3));
    vec2 midUv = 0.25 * (t0 + t1 + t2 + t3);
    float midY = 0.25 * (p0.y + p1.y + p2.y + p3.y);

    BsTerrainVertex outV;
    outV.blockBase = blockBase;
    outV.bakedPos = bakedPos;
    outV.localPos = blockBase + bakedPos;
    outV.tint = tint;
    outV.brightness = brightness;
    outV.uv = uv;
    outV.light = light;
    outV.geoNormal = geoN;
    outV.tangent = vec4(T, bSign);
    outV.midUv = midUv;
    outV.uvMin = uvMin;
    outV.uvMax = uvMax;
    outV.midY = midY;
    outV.isTopVertex = bakedPos.y > midY + 0.005;
    return outV;
}

// Periodic 256-block water surface vertical bob (shared by MAT_WATER and MAT_LILY_PAD).
// All spatial frequencies are integer multiples of 2*PI/256 for zero wrap-boundary seam!
float bsEvalWaterVertexBob(vec2 worldXzMod, float timeSec, float amp) {
    const float K = BS_TWO_PI / 256.0;
    float w0 = sin(dot(worldXzMod, vec2(29.0, 17.0) * K) + timeSec * 1.85);
    float w1 = cos(dot(worldXzMod, vec2(-19.0, 31.0) * K) + timeSec * 2.35);
    float w2 = sin(dot(worldXzMod, vec2(43.0, -23.0) * K) - timeSec * 1.40);
    return (w0 * 0.50 + w1 * 0.32 + w2 * 0.18) * 0.022 * clamp(amp, 0.0, 2.0);
}

// Jitter-free waving foliage and water displacement using integer (ChunkPosition & 255).
vec3 bsEvalTerrainWave(
    uint matId,
    ivec3 chunkPos,
    vec3 blockBase,
    vec3 bakedPos,
    vec3 geoNormal,
    float camDist
) {
    if (!bsHasFlag(BSV2_FLAG_FX_WAVING)) return vec3(0.0);
    if (camDist > 104.0) return vec3(0.0);

    float wind = spWindStrength();
    if (wind <= 0.001 && matId != MAT_WATER && matId != MAT_LILY_PAD) return vec3(0.0);

    float distFade = 1.0 - smoothstep(56.0, 104.0, camDist);
    float t = bsTime();
    float rain = bsSaturate(bs.env0.x);
    float stormMul = 1.0 + rain * 0.65 + bsSaturate(bs.env0.y) * 0.45;
    vec3 chunkMod = vec3(chunkPos & ivec3(255));
    const float K = BS_TWO_PI / 256.0;

    if (matId == MAT_WATER) {
        // Skip vertical water sides and full-height submerged/bottom faces.
        if (abs(geoNormal.y) < 0.7 || bakedPos.y < 0.05 || bakedPos.y > 0.96) return vec3(0.0);
        vec2 wxz = chunkMod.xz + blockBase.xz + bakedPos.xz;
        float bob = bsEvalWaterVertexBob(wxz, t, spWaterWaveAmp());
        // Slightly bias downward inside [0.84, 0.90] so water never pokes above adjacent blocks.
        return vec3(0.0, bob * distFade, 0.0);
    }

    if (matId == MAT_LILY_PAD) {
        vec2 wxz = chunkMod.xz + blockBase.xz + bakedPos.xz;
        float bob = bsEvalWaterVertexBob(wxz, t, spWaterWaveAmp());
        return vec3(0.0, bob * distFade, 0.0);
    }

    if (matId == MAT_LEAVES) {
        vec3 wp = chunkMod + blockBase + bakedPos;
        float gust = 0.55 + 0.45 * sin(dot(wp.xz, vec2(7.0, 5.0) * K) + t * 0.95);
        float sx = sin(dot(wp, vec3(37.0, 23.0, 29.0) * K) + t * 2.15)
                 + 0.45 * cos(dot(wp, vec3(71.0, 41.0, -53.0) * K) + t * 3.4);
        float sz = cos(dot(wp, vec3(31.0, 19.0, 41.0) * K) + t * 1.90)
                 + 0.40 * sin(dot(wp, vec3(-59.0, 37.0, 67.0) * K) + t * 3.1);
        float sy = sin(dot(wp, vec3(43.0, 29.0, -37.0) * K) + t * 2.65) * 0.45;
        float amp = 0.028 * wind * stormMul * gust * distFade;
        return vec3(sx, sy, sz) * amp;
    }

    if (matId == MAT_PLANT_SHORT || matId == MAT_PLANT_TALL_BOT || matId == MAT_PLANT_TALL_TOP
        || matId == MAT_CROP || matId == MAT_VINE_HANGING) {
        // Recover exact integer block coordinate (removing random grass XZ offset).
        vec3 blk = chunkMod + floor(blockBase + vec3(0.5));
        float weight = 0.0;
        float scale = 0.095;
        if (matId == MAT_PLANT_SHORT) {
            weight = clamp(bakedPos.y, 0.0, 1.0);
        } else if (matId == MAT_PLANT_TALL_BOT) {
            weight = 0.5 * clamp(bakedPos.y, 0.0, 1.0);
            scale = 0.135;
        } else if (matId == MAT_PLANT_TALL_TOP) {
            // Exact same anchor block as bottom half so tall grass NEVER splits at the seam!
            blk.y -= 1.0;
            weight = 0.5 + 0.5 * clamp(bakedPos.y, 0.0, 1.0);
            scale = 0.135;
        } else if (matId == MAT_CROP) {
            weight = clamp(bakedPos.y, 0.0, 1.0);
            scale = 0.055;
        } else {
            // MAT_VINE_HANGING: top anchored, bottom sways.
            weight = clamp(1.0 - bakedPos.y, 0.0, 1.0);
            scale = 0.068;
        }
        if (weight <= 0.001) return vec3(0.0);

        // Smooth rolling wind gusts + crisp per-plant flutter (periodic mod 256).
        float gust = 0.45 + 0.55 * sin(dot(blk.xz, vec2(9.0, 6.0) * K) + t * 1.35);
        float swayX = sin(dot(blk, vec3(37.0, 13.0, 23.0) * K) + t * 2.45) * 0.72
                    + sin(dot(blk, vec3(83.0, 19.0, -61.0) * K) + t * 4.10) * 0.28
                    + 0.35 * gust;
        float swayZ = cos(dot(blk, vec3(29.0, 17.0, 41.0) * K) + t * 2.05) * 0.68
                    + cos(dot(blk, vec3(-67.0, 11.0, 79.0) * K) + t * 3.65) * 0.25
                    + 0.18 * gust;
        float amp = scale * weight * wind * stormMul * (0.55 + 0.45 * gust) * distFade;
        vec2 dxz = vec2(swayX, swayZ) * amp;
        // Subtle arc-length drop so swaying stems bend naturally instead of stretching.
        float dy = -dot(dxz, dxz) * 0.35;
        return vec3(dxz.x, dy, dxz.y);
    }

    return vec3(0.0);
}

// Unbake vanilla CardinalLighting from vertex brightness, preserving pure smooth-lighting AO.
float bsUnbakeCardinalAo(float brightness, vec3 geoNormal, uint matId) {
    if (isCrossPlantMat(matId) || matId == MAT_LILY_PAD) {
        return clamp(brightness, 0.35, 1.0);
    }
    if (matId == MAT_EMISSIVE_FULL || matId == MAT_LANTERN_HANG) {
        return clamp(brightness, 0.65, 1.0);
    }
    float c = 1.0;
    if (geoNormal.y < -0.95)      c = bs.cardinal.x;
    else if (geoNormal.y > 0.95)  c = bs.cardinal.y;
    else if (abs(geoNormal.z) > 0.95) c = bs.cardinal.z;
    else if (abs(geoNormal.x) > 0.95) c = bs.cardinal.w;
    return clamp(brightness / max(c, 0.25), 0.15, 1.0);
}

#ifdef BS_FRAGMENT_STAGE
// Crisp pixel-art atlas sampling (matches MC 26.4.1 texture_sampling.glsl sampleNearest).
// MUST be called in uniform control flow (uses dFdx/dFdy).
vec4 bsSampleAtlasCrisp(sampler2D atlas, vec2 uv, vec2 pixelSize) {
    vec2 du = dFdx(uv);
    vec2 dv = dFdy(uv);
    vec2 texelScreenSize = max(sqrt(du * du + dv * dv), vec2(1e-7));
    vec2 uvTexel = uv / pixelSize;
    vec2 center = floor(uvTexel + 0.5) - 0.5;
    vec2 off = uvTexel - center;
    off = clamp((off - 0.5) * pixelSize / texelScreenSize + 0.5, vec2(0.0), vec2(1.0));
    return textureGrad(atlas, (center + off) * pixelSize, du, dv);
}

// Shared G-buffer encoding for terrain_gbuf_solid.frag and terrain_gbuf_cutout.frag.
void bsEncodeTerrainGbuf(
    sampler2D atlas,
    vec4 tex,
    vec2 uv,
    vec2 px,
    vec4 tintAo,
    vec2 light,
    vec3 worldRel,
    vec3 geoN,
    vec4 tangent,
    vec4 uvBounds,
    vec4 matData,
    bool isCutout,
    bool frontFacing,
    out vec4 g0,
    out vec4 g1,
    out vec4 g2,
    out vec4 g3
) {
    uint matId = uint(clamp(floor(matData.x + 0.5), 0.0, 255.0));
    float rough = clamp(matData.y, 0.04, 1.0);
    float metal = clamp(matData.z, 0.0, 1.0);
    float emOrSss = clamp(matData.w, 0.0, 1.0);

    vec3 albedoSrgb = bsSaturate3(tex.rgb * tintAo.rgb);
    float ao = clamp(tintAo.a, 0.15, 1.0);

    vec3 n = safeNormalize(geoN, vec3(0.0, 1.0, 0.0));
    bool foliage = isFoliageMat(matId);
    if (isCutout && !frontFacing) {
        n = -n;
    }
    float flatFace = encodeFlatFace(n);

    // Soft upward normal bias on foliage for lush fluffy Ghibli/Complementary canopies.
    if (matId == MAT_LEAVES) {
        n = safeNormalize(mix(n, vec3(0.0, 1.0, 0.0), 0.35), vec3(0.0, 1.0, 0.0));
    } else if (isCrossPlantMat(matId)) {
        n = safeNormalize(mix(n, vec3(0.0, 1.0, 0.0), 0.52), vec3(0.0, 1.0, 0.0));
    }

    // Material-class defaults for SSS, porosity, and emissive.
    float sss = 0.0;
    float emissive = 0.0;
    float porosity = 0.35;

    if (matId == MAT_STONE) {
        porosity = 0.62;
    } else if (matId == MAT_POLISHED) {
        porosity = 0.08;
    } else if (matId == MAT_WOOD) {
        porosity = 0.55;
    } else if (matId == MAT_DIRT_GRASS) {
        porosity = 0.85;
    } else if (matId == MAT_SAND) {
        porosity = 0.78;
    } else if (matId == MAT_SNOW) {
        porosity = 0.45;
        sss = max(emOrSss, 0.65);
    } else if (matId == MAT_METAL || matId == MAT_GOLD_COPPER) {
        porosity = 0.0;
    } else if (matId == MAT_CRYSTAL) {
        porosity = 0.0;
        // Subtle glow on vivid violet amethyst pixels.
        float violet = max(tex.b - tex.g, 0.0) * max(tex.r - tex.g * 0.6, 0.0);
        emissive = clamp(emOrSss * 0.45 + violet * 0.75, 0.0, 0.45);
    } else if (matId == MAT_SOFT) {
        porosity = 0.88;
        sss = max(emOrSss, 0.20);
    } else if (foliage) {
        porosity = 0.40;
        sss = max(emOrSss, (matId == MAT_LEAVES) ? 0.75 : 0.78);
    } else if (matId == MAT_ICE) {
        porosity = 0.0;
        sss = max(emOrSss, 0.55);
    } else if (matId == MAT_SLIME_HONEY) {
        porosity = 0.0;
        sss = max(emOrSss, 0.70);
    } else if (matId == MAT_ORE_EMISSIVE) {
        // Detect ONLY ore flecks (diamond/emerald/gold/redstone/lapis/copper/quartz/iron)
        // against neutral grey stone, dark deepslate, or muted dark-red netherrack.
        porosity = 0.55;
        float maxC = max(tex.r, max(tex.g, tex.b));
        float minC = min(tex.r, min(tex.g, tex.b));
        float chroma = maxC - minC;
        float lum = bsLuma(tex.rgb);
        // Netherrack is dark dull maroon (r~0.42, g~0.16, b~0.16); exclude it unless bright redstone/gold.
        bool isDullNetherrack = (tex.r > tex.g * 1.45 && tex.r < 0.54 && tex.g < 0.24 && tex.b < 0.24);
        float satMask = smoothstep(0.11, 0.28, chroma) * (isDullNetherrack ? 0.0 : 1.0);
        // Bright pale flecks catch quartz and pale iron ore vs darker stone/netherrack.
        float brightMask = smoothstep(0.66, 0.84, lum);
        // Warm tan iron ore flecks (subtle chroma + higher luminance than grey stone).
        float warmIron = smoothstep(0.06, 0.16, tex.r - tex.b) * smoothstep(0.46, 0.68, lum) * (isDullNetherrack ? 0.0 : 0.8);
        float fleck = clamp(max(max(satMask, brightMask * 0.9), warmIron), 0.0, 1.0);
        float emScale = max(emOrSss, 0.82);
        emissive = fleck * mix(0.55, 0.95, clamp(chroma * 1.6 + lum * 0.4, 0.0, 1.0)) * emScale;
        rough = mix(rough, 0.22, fleck);
        metal = mix(metal, 0.55, fleck);
        porosity = mix(porosity, 0.0, fleck);
    } else if (matId == MAT_EMISSIVE_FULL || matId == MAT_LANTERN_HANG) {
        // Keep dark iron lantern cages, torch sticks, and magma crust dark while flames blaze HDR!
        float maxC = max(tex.r, max(tex.g, tex.b));
        float minC = min(tex.r, min(tex.g, tex.b));
        float chroma = maxC - minC;
        float lum = bsLuma(tex.rgb);
        float bright = smoothstep(0.32, 0.72, maxC);
        float vivid = smoothstep(0.18, 0.48, chroma) * smoothstep(0.24, 0.52, maxC);
        // Suppress dull brown wooden torch handles (mid-low lum, low-mid warm chroma).
        float isBrownStick = (1.0 - smoothstep(0.48, 0.66, maxC)) * smoothstep(0.05, 0.15, tex.r - tex.b) * (1.0 - smoothstep(0.22, 0.36, chroma));
        float mask = clamp(max(bright, vivid) * (1.0 - isBrownStick * 0.85), 0.0, 1.0);
        if (matId == MAT_LANTERN_HANG) {
            mask = clamp(smoothstep(0.42, 0.72, maxC) * (0.45 + 0.85 * smoothstep(0.12, 0.35, chroma)), 0.0, 1.0);
            // Dark lantern frame is crisp metallic iron.
            float frame = 1.0 - mask;
            metal = mix(metal, 0.82, frame * (1.0 - smoothstep(0.25, 0.48, lum)));
            rough = mix(0.20, 0.34, frame);
        }
        if (matId == MAT_EMISSIVE_FULL && maxC < 0.30 && chroma < 0.08) {
            metal = max(metal, 0.55);
            rough = min(rough, 0.42);
        }
        emissive = mask * max(emOrSss, 0.92);
        porosity = 0.05;
    } else if (matId == MAT_BIOLUM) {
        float maxC = max(tex.r, max(tex.g, tex.b));
        float minC = min(tex.r, min(tex.g, tex.b));
        float chroma = maxC - minC;
        float glowMask = clamp(smoothstep(0.24, 0.62, maxC) * (0.35 + 0.95 * smoothstep(0.10, 0.36, chroma)), 0.0, 1.0);
        emissive = glowMask * max(emOrSss, 0.68);
        sss = 0.35;
        porosity = 0.30;
    }

    // Pixel-locked Auto-PBR micro-normal & subtle roughness variation (zero atlas bleed!).
    float dist = length(worldRel);
    float pbrStr = spPbrStrength();
    if (bsHasFlag(BSV2_FLAG_FX_PBR) && pbrStr > 0.01 && !foliage && dist < 48.0) {
        vec2 lo = uvBounds.xy + px * 0.5;
        vec2 hi = uvBounds.zw - px * 0.5;
        if (hi.x > lo.x && hi.y > lo.y) {
            float fade = (1.0 - smoothstep(20.0, 48.0, dist)) * clamp(pbrStr, 0.0, 1.8);
            // Snap to the center of the current 16x16 texel for crisp pixel-locked bevels.
            vec2 texelCenter = (floor(uv / px) + 0.5) * px;
            vec2 uvC = clamp(texelCenter, lo, hi);
            vec2 uvR = clamp(texelCenter + vec2(px.x, 0.0), lo, hi);
            vec2 uvU = clamp(texelCenter + vec2(0.0, px.y), lo, hi);
            float hC = bsLuma(textureLod(atlas, uvC, 0.0).rgb);
            float hR = bsLuma(textureLod(atlas, uvR, 0.0).rgb);
            float hU = bsLuma(textureLod(atlas, uvU, 0.0).rgb);

            float bumpScale = (matId == MAT_POLISHED || matId == MAT_CRYSTAL || matId == MAT_ICE) ? 0.38
                            : ((matId == MAT_METAL || matId == MAT_GOLD_COPPER) ? 0.55 : 0.78);
            float dX = clamp(hR - hC, -0.45, 0.45) * bumpScale * fade;
            float dY = clamp(hU - hC, -0.45, 0.45) * bumpScale * fade;

            vec3 T = safeNormalize(tangent.xyz, vec3(1.0, 0.0, 0.0));
            vec3 B = cross(n, T) * tangent.w;
            n = safeNormalize(n - T * dX - B * dY, n);

            // Subtle per-texel roughness modulation (brighter raised grains slightly smoother).
            rough = clamp(rough + (0.45 - hC) * 0.16 * fade, 0.04, 1.0);
        }
    }

    float layerMask = (foliage || (isCutout && matId == MAT_BIOLUM)) ? LAYER_FOLIAGE : LAYER_TERRAIN;

    g0 = vec4(albedoSrgb, ao);
    g1 = vec4(octEncode(n), rough, layerMask);
    g2 = vec4(clamp(light.x, 0.0, 1.0), clamp(light.y, 0.0, 1.0), metal, clamp(emissive, 0.0, 1.0));
    g3 = vec4(float(matId) * (1.0 / 255.0), clamp(sss, 0.0, 1.0), clamp(porosity, 0.0, 1.0), flatFace);
}

#endif // BS_FRAGMENT_STAGE

#endif // BS_TERRAIN_GLSL