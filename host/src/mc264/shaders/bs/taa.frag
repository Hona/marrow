#version 450

// Temporal Anti-Aliasing (TAA): closest-depth 3x3 velocity, 5-tap Catmull-Rom history,
// YCoCg 3x3 variance AABB clipping, and Karis tonemap-weighted HDR blending.
// Output: taaTex[curr] (RGBA16_FLOAT, linear HDR, unjittered).
#include "bs_common.glsl"

layout(set = 0, binding = 1) uniform sampler2D u1; // hdrScene (linear, clamp)
layout(set = 0, binding = 2) uniform sampler2D u2; // taaTex[prev] (linear, clamp)
layout(set = 0, binding = 3) uniform sampler2D u3; // mainDepth (nearest, clamp, reversed-Z)
layout(set = 0, binding = 4) uniform sampler2D u4; // opaqueDepth (nearest, clamp, reversed-Z)
layout(set = 0, binding = 5) uniform sampler2D u5; // gbuf1 (nearest, clamp, layerMask in .a)

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outTaa;

vec3 rgbToYCoCg(vec3 c) {
    float co = c.r - c.b;
    float t = c.b + co * 0.5;
    float cg = c.g - t;
    float y = t + cg * 0.5;
    return vec3(y, co, cg);
}

vec3 yCoCgToRgb(vec3 c) {
    float t = c.x - c.z * 0.5;
    float g = c.z + t;
    float b = t - c.y * 0.5;
    float r = b + c.y;
    return max(vec3(r, g, b), vec3(0.0));
}

// Reversible Karis HDR compression to eliminate specular firefly flicker.
vec3 karisCompress(vec3 c) {
    return c / (1.0 + bsLuma(c));
}

vec3 karisDecompress(vec3 c) {
    return c / max(1.0 - bsLuma(c), 0.015);
}

// Clip `hist` toward AABB center `center` (avoids corner chroma bias of naive clamp).
vec3 clipAabb(vec3 aabbMin, vec3 aabbMax, vec3 hist) {
    vec3 center = 0.5 * (aabbMax + aabbMin);
    vec3 extent = 0.5 * (aabbMax - aabbMin) + vec3(1e-5);
    vec3 v = hist - center;
    vec3 u = abs(v / extent);
    float ma = max(u.x, max(u.y, u.z));
    return (ma > 1.0) ? (center + v / ma) : hist;
}

// Jimenez (2016) 5-tap bilinear-optimized Catmull-Rom filter (sharp, zero corner ringing).
vec3 sampleCatmullRom5(sampler2D tex, vec2 uv, vec2 texSize) {
    vec2 pos = uv * texSize;
    vec2 tc = floor(pos - 0.5) + 0.5;
    vec2 f = pos - tc;
    vec2 f2 = f * f;
    vec2 f3 = f2 * f;

    vec2 w0 = f2 - 0.5 * (f3 + f);
    vec2 w1 = 1.5 * f3 - 2.5 * f2 + 1.0;
    vec2 w3 = 0.5 * (f3 - f2);
    vec2 w2 = 1.0 - w0 - w1 - w3;

    vec2 w12 = w1 + w2;
    vec2 invSz = 1.0 / max(texSize, vec2(1.0));
    vec2 tc0 = (tc - 1.0) * invSz;
    vec2 tc12 = (tc + w2 / max(w12, vec2(1e-5))) * invSz;
    vec2 tc3 = (tc + 2.0) * invSz;

    float k0 = w12.x * w0.y;
    float k1 = w0.x * w12.y;
    float k2 = w12.x * w12.y;
    float k3 = w3.x * w12.y;
    float k4 = w12.x * w3.y;

    vec3 sum = sanitizeHdr(textureLod(tex, clamp(vec2(tc12.x, tc0.y),  vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0) * k0
             + sanitizeHdr(textureLod(tex, clamp(vec2(tc0.x,  tc12.y), vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0) * k1
             + sanitizeHdr(textureLod(tex, clamp(vec2(tc12.x, tc12.y), vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0) * k2
             + sanitizeHdr(textureLod(tex, clamp(vec2(tc3.x,  tc12.y), vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0) * k3
             + sanitizeHdr(textureLod(tex, clamp(vec2(tc12.x, tc3.y),  vec2(0.0), vec2(1.0)), 0.0).rgb, 64.0) * k4;
    float wSum = max(k0 + k1 + k2 + k3 + k4, 1e-4);
    return max(sum / wSum, vec3(0.0));
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec2 texSize = max(bs.viewport.xy, vec2(1.0));
    vec2 texel = 1.0 / texSize;

    vec3 currRgb = sanitizeHdr(textureLod(u1, uv, 0.0).rgb, 64.0);
    if (bs.ctrl.w == 0u || !bsHasFlag(BSV2_FLAG_FX_TAA)) {
        outTaa = vec4(currRgb, 1.0);
        return;
    }

    // 3x3 neighborhood stats in Karis-compressed YCoCg + closest-depth (max reversed-Z) pixel.
    vec3 m1 = vec3(0.0);
    vec3 m2 = vec3(0.0);
    vec3 cMin = vec3(1e9);
    vec3 cMax = vec3(-1e9);
    float closestDepth = -1.0;
    vec2 closestUv = uv;
    float centerMainD = 0.0;

    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            vec2 suv = clamp(uv + vec2(float(x), float(y)) * texel, vec2(0.0), vec2(1.0));
            vec3 s = (x == 0 && y == 0) ? currRgb : sanitizeHdr(textureLod(u1, suv, 0.0).rgb, 64.0);
            vec3 yc = rgbToYCoCg(karisCompress(s));
            m1 += yc;
            m2 += yc * yc;
            cMin = min(cMin, yc);
            cMax = max(cMax, yc);

            float d = textureLod(u3, suv, 0.0).r;
            if (x == 0 && y == 0) centerMainD = d;
            if (d > closestDepth) {
                closestDepth = d;
                closestUv = suv;
            }
        }
    }

    // Exact unjittered screen-space velocity from closest-depth pixel (zero wobble when still!).
    vec2 prevUv = uv;
    bool valid = true;
    if (closestDepth <= 1e-6) {
        vec3 rayDir = reconstructRayDir(closestUv);
        vec4 curC = bs.unjitteredViewProj * vec4(rayDir, 0.0);
        vec4 prvC = bs.prevViewProj * vec4(rayDir, 0.0);
        if (curC.w <= 1e-4 || prvC.w <= 1e-4) {
            valid = false;
        } else {
            vec2 curU = (curC.xy / curC.w) * 0.5 + 0.5;
            vec2 prvU = (prvC.xy / prvC.w) * 0.5 + 0.5;
            prevUv = uv - (curU - prvU);
        }
    } else {
        vec3 worldRel = reconstructWorldRel(closestUv, closestDepth);
        vec4 curC = bs.unjitteredViewProj * vec4(worldRel, 1.0);
        vec3 rp = reprojectPrevUv(worldRel);
        if (curC.w <= 1e-4 || rp.z < 0.5) {
            valid = false;
        } else {
            vec2 curU = (curC.xy / curC.w) * 0.5 + 0.5;
            prevUv = uv - (curU - rp.xy);
        }
    }

    if (!valid || prevUv.x < 0.0 || prevUv.x > 1.0 || prevUv.y < 0.0 || prevUv.y > 1.0) {
        outTaa = vec4(currRgb, 1.0);
        return;
    }

    float motionPx = length((uv - prevUv) * texSize);
    vec3 histRgb = (motionPx < 0.02)
        ? sanitizeHdr(textureLod(u2, prevUv, 0.0).rgb, 64.0)
        : sampleCatmullRom5(u2, prevUv, texSize);

    // 3x3 variance AABB (tighter on motion, slightly wider when still for crisp AA).
    vec3 mu = m1 * (1.0 / 9.0);
    vec3 sigma = sqrt(max(m2 * (1.0 / 9.0) - mu * mu, vec3(0.0)));
    float gamma = mix(1.25, 0.95, clamp(motionPx * 0.12, 0.0, 1.0));
    vec3 boxMin = max(cMin, mu - gamma * sigma);
    vec3 boxMax = min(cMax, mu + gamma * sigma);

    vec3 currYc = rgbToYCoCg(karisCompress(currRgb));
    vec3 histYc = rgbToYCoCg(karisCompress(histRgb));
    vec3 clippedYc = clipAabb(boxMin, boxMax, histYc);

    // Responsive alpha on water/translucents, entities/foliage, and fast camera motion.
    float centerOpD = textureLod(u4, uv, 0.0).r;
    bool isTranslucent = abs(centerMainD - centerOpD) > 1e-5;
    float layerMask = textureLod(u5, uv, 0.0).a;
    bool isDynamic = layerMask > 0.50; // entity (2/3) or foliage (1.0)

    float alpha = mix(0.085, 0.24, clamp(motionPx * 0.08, 0.0, 1.0));
    if (isDynamic) alpha = max(alpha, 0.20);
    if (isTranslucent) alpha = max(alpha, 0.28);

    // Slightly faster blend when history was heavily clipped (disocclusion).
    float clipDist = length(histYc - clippedYc);
    alpha = clamp(alpha + clipDist * 0.35, 0.08, 0.65);

    vec3 outComp = yCoCgToRgb(mix(clippedYc, currYc, alpha));
    vec3 outRgb = karisDecompress(outComp);
    outTaa = vec4(sanitizeHdr(outRgb, 64.0), 1.0);
}