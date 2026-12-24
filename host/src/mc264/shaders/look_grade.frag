#version 450

// Built-in fullscreen Bloodstream Look grading pass for Renderpearl (Vulkan and Metal 3).
// Paired with fullscreen.vert on a color-only RenderPassLayout (MAIN_COLOR attachment,
// no depth attachment) to avoid read-while-write hazards on MAIN_COLOR and MAIN_DEPTH.

layout(set = 0, binding = 0, std140) uniform FrameUbo {
    mat4 viewProj;
    vec4 camPosFov;
    vec4 viewportTimePt; // (width, height, timeSec, partialTick)
    vec4 camRotRd;       // (yaw, pitch, renderDistanceBlocks, 0)
    vec4 pad;
} u0;

layout(set = 0, binding = 1) uniform sampler2D u1; // MRHI_HANDLE_SCENE_COLOR_COPY (linear, clamp)
layout(set = 0, binding = 2) uniform sampler2D u2; // MRHI_HANDLE_MAIN_DEPTH (nearest, clamp, reversed-Z)

layout(push_constant) uniform LookPush {
    vec4 p0; // (warmth, exposure, bloom, contrast)
    vec4 p1; // (saturation, fog, vignette, tonemap_mode)
} pc;

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outColor;

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

vec3 sanitize01(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(1.0));
}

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

// Gentle inverse-Reinhard lift from vanilla's LDR RGBA8_UNORM target into HDR headroom
// so filmic tonemappers preserve bright whites instead of darkening them to grey.
vec3 liftLdrToHdr(vec3 lin) {
    return lin / max(vec3(1.0) - lin * 0.72, vec3(0.28));
}

vec3 brightExtract(vec3 lin) {
    const float threshold = 0.55;
    const float knee = 0.25;
    float br = max(lin.r, max(lin.g, lin.b));
    float rq = clamp(br - threshold + knee, 0.0, 2.0 * knee);
    rq = (rq * rq) / (4.0 * knee + 1e-5);
    float w = max(rq, br - threshold) / max(br, 1e-4);
    return lin * clamp(w, 0.0, 1.0);
}

// Stephen Hill ACES RRT + ODT fit (matches packages/engine/gpu/shader_tier_a.blood).
vec3 rrtAndOdtFit(vec3 v) {
    vec3 a = v * (v + vec3(0.0245786)) - vec3(0.000090537);
    vec3 b = v * (0.983729 * v + vec3(0.4329510)) + vec3(0.238081);
    return a / max(b, vec3(1e-5));
}

vec3 tonemapACES(vec3 x) {
    const mat3 acesIn = mat3(
        0.59719, 0.07600, 0.02840,
        0.35458, 0.90834, 0.13383,
        0.04823, 0.01566, 0.83777
    );
    const mat3 acesOut = mat3(
         1.60475, -0.10208, -0.00327,
        -0.53108,  1.10813, -0.07276,
        -0.07367, -0.00605,  1.07602
    );
    vec3 v = acesIn * (x * 1.02);
    v = rrtAndOdtFit(max(v, vec3(0.0)));
    return clamp(acesOut * v, vec3(0.0), vec3(1.0));
}

vec3 tonemapReinhardJodie(vec3 v) {
    vec3 s = v * 1.18;
    float l = luma(s);
    vec3 tv = s / (vec3(1.0) + s);
    return clamp(mix(s / (1.0 + l), tv, tv), vec3(0.0), vec3(1.0));
}

vec3 uncharted2Partial(vec3 x) {
    const float A = 0.15;
    const float B = 0.50;
    const float C = 0.10;
    const float D = 0.20;
    const float E = 0.02;
    const float F = 0.30;
    return ((x * (A * x + C * B) + D * E) / (x * (A * x + B) + D * F)) - E / F;
}

vec3 tonemapUncharted2(vec3 x) {
    vec3 curr = uncharted2Partial(x * 2.05);
    vec3 whiteScale = vec3(1.0) / uncharted2Partial(vec3(9.0));
    return clamp(curr * whiteScale, vec3(0.0), vec3(1.0));
}

// AgX display transform (matches packages/engine/gpu/shader_tier_a.blood).
vec3 tonemapAgX(vec3 x) {
    const mat3 agxMat = mat3(
        0.84247906, 0.04232824, 0.04237565,
        0.07843360, 0.87846864, 0.07843360,
        0.07922375, 0.07916613, 0.87914297
    );
    const mat3 agxInv = mat3(
         1.19687900, -0.05289685, -0.05297163,
        -0.09802088,  1.15190313, -0.09804345,
        -0.09902974, -0.09896118,  1.15107367
    );
    vec3 v = max(agxMat * (x * 0.96), vec3(1e-6));
    v = clamp((log2(v) + 12.47393) / (4.026069 + 12.47393), vec3(0.0), vec3(1.0));
    vec3 v2 = v * v;
    vec3 v4 = v2 * v2;
    vec3 e = 15.5 * v4 * v2 - 40.14 * v4 * v + 31.96 * v4 - 6.868 * v2 * v + 0.4298 * v2 + 0.1191 * v - 0.00232;
    vec3 outSrgb = clamp(agxInv * clamp(e, vec3(0.0), vec3(1.0)), vec3(0.0), vec3(1.0));
    outSrgb = pow(outSrgb, vec3(1.20));
    float sl = luma(outSrgb);
    outSrgb = clamp(mix(vec3(sl), outSrgb, 1.24), vec3(0.0), vec3(1.0));
    return srgbToLinear(outSrgb);
}

float ignDither(vec2 px) {
    return fract(52.9829189 * fract(dot(px, vec2(0.06711056, 0.00583715))));
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    float warmth = clamp(pc.p0.x, -0.8, 0.8);
    float exposure = clamp(pc.p0.y, 0.25, 3.0);
    float bloom = clamp(pc.p0.z, 0.0, 3.0);
    float contrast = clamp(pc.p0.w, 0.5, 2.0);
    float sat = clamp(pc.p1.x, 0.0, 2.5);
    float fog = clamp(pc.p1.y, 0.0, 3.0);
    float vignette = clamp(pc.p1.z, 0.0, 1.0);
    int tmMode = int(clamp(floor(pc.p1.w + 0.5), 0.0, 3.0));

    vec3 baseSrgb = sanitize01(textureLod(u1, uv, 0.0).rgb);
    vec3 lin = srgbToLinear(baseSrgb);

    // White-balance warmth shift (matches shader_tier_a.blood).
    vec3 wb = vec3(1.0 + warmth * 0.22, 1.0 + warmth * 0.03, 1.0 - warmth * 0.22);

    // Depth-aware atmospheric distance haze using Minecraft 26.4.1 reversed-Z depth (near=1, far=0).
    if (fog > 0.001) {
        float rawDepth = textureLod(u2, uv, 0.0).r;
        if (rawDepth > 1e-5 && rawDepth <= 1.0) {
            const float zNear = 0.05;
            float zFar = max(u0.camRotRd.z, 32.0);
            float dist = (zNear * zFar) / max(zNear + rawDepth * (zFar - zNear), 1e-5);
            float normDist = clamp((dist - 8.0) / max(zFar * 0.85, 16.0), 0.0, 1.0);
            float fogAmt = clamp((1.0 - exp(-normDist * normDist * fog * 1.15)) * 0.42, 0.0, 0.45);
            float sceneLum = luma(lin);
            // Keep dark caves and night scenes dark instead of filling them with bright grey haze.
            float hazeLum = clamp(sceneLum * 0.85 + 0.18 * smoothstep(0.01, 0.25, sceneLum), 0.0, 0.85);
            vec3 hazeTint = normalize(vec3(0.76, 0.82, 0.90) * wb) * 1.7320508;
            vec3 hazeCol = clamp(hazeTint * hazeLum, vec3(0.0), vec3(1.0));
            lin = mix(lin, hazeCol, fogAmt);
        }
    }

    vec3 hdr = liftLdrToHdr(lin);

    // Single-pass 12-tap dual-ring soft-knee bloom using the linear-filtered scene copy.
    if (bloom > 0.001) {
        vec2 vp = max(u0.viewportTimePt.xy, vec2(1.0));
        vec2 texel = 1.0 / vp;
        const vec2 inner[4] = vec2[4](
            vec2( 2.5,  1.5), vec2(-2.5,  1.5),
            vec2( 1.5, -2.5), vec2(-1.5, -2.5)
        );
        const vec2 outer[8] = vec2[8](
            vec2( 7.0,  0.0), vec2(-7.0,  0.0),
            vec2( 0.0,  7.0), vec2( 0.0, -7.0),
            vec2( 5.0,  5.0), vec2(-5.0,  5.0),
            vec2( 5.0, -5.0), vec2(-5.0, -5.0)
        );
        vec3 acc = vec3(0.0);
        for (int i = 0; i < 4; i++) {
            vec3 s = srgbToLinear(sanitize01(textureLod(u1, clamp(uv + inner[i] * texel, vec2(0.0), vec2(1.0)), 0.0).rgb));
            acc += brightExtract(s) * 0.14;
        }
        for (int i = 0; i < 8; i++) {
            vec3 s = srgbToLinear(sanitize01(textureLod(u1, clamp(uv + outer[i] * texel, vec2(0.0), vec2(1.0)), 0.0).rgb));
            acc += brightExtract(s) * 0.055;
        }
        hdr += liftLdrToHdr(acc) * bloom * 0.45;
    }

    vec3 col = max(hdr * exposure * wb, vec3(0.0));
    vec3 mapped;
    if (tmMode == 0) {
        // Blend out the deepest ACES toe on already-LDR input so dark caves stay readable.
        vec3 aces = tonemapACES(col);
        float toeBlend = 0.5 + 0.5 * smoothstep(0.0, 0.15, luma(lin));
        mapped = mix(clamp(lin * exposure * wb, vec3(0.0), vec3(1.0)), aces, toeBlend);
    } else if (tmMode == 1) {
        mapped = tonemapReinhardJodie(col);
    } else if (tmMode == 2) {
        mapped = tonemapUncharted2(col);
    } else {
        mapped = tonemapAgX(col);
    }

    vec3 srgb = linearToSrgb(mapped);

    // Display-space contrast and luminance-preserving saturation.
    srgb = clamp((srgb - vec3(0.5)) * contrast + vec3(0.5), vec3(0.0), vec3(1.0));
    float sl = luma(srgb);
    srgb = clamp(mix(vec3(sl), srgb, sat), vec3(0.0), vec3(1.0));

    if (vignette > 0.001) {
        vec2 centered = uv * 2.0 - 1.0;
        float dist2 = dot(centered, centered);
        float vig = clamp(1.0 - dist2 * vignette * 0.40, 0.25, 1.0);
        srgb *= vig;
    }

    // Deterministic triangular-PDF IGN dither reduces 8-bit sky banding without flickering.
    float triDither = ignDither(gl_FragCoord.xy) + ignDither(gl_FragCoord.xy + vec2(17.0, 29.0)) - 1.0;
    srgb = clamp(srgb + vec3(triDither / 255.0), vec3(0.0), vec3(1.0));

    outColor = vec4(srgb, 1.0);
}
