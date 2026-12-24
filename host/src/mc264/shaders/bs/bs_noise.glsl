#ifndef BS_NOISE_GLSL
#define BS_NOISE_GLSL

// Procedural hashes, 2-tap Worley caustics, raindrop ripples, Vogel disk,
// Nyquist-clamped water waves, 2D cloud shadows, and panoramic Aurora Borealis curtains.
// Requires bs_common.glsl included first.

float bsHash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec2 bsHash22(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.xx + p3.yz) * p3.zy);
}

float bsHash13(vec3 p3) {
    p3 = fract(p3 * 0.1031);
    p3 += dot(p3, p3.zyx + 31.32);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 bsHash33(vec3 p3) {
    p3 = fract(p3 * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yxz + 33.33);
    return fract((p3.xxy + p3.yxx) * p3.zyx);
}

// Vogel disk sample in unit circle, rotated by `phi`.
vec2 vogelDisk(int idx, int count, float phi) {
    float r = sqrt((float(idx) + 0.5) / max(float(count), 1.0));
    float theta = float(idx) * BS_GOLDEN_ANGLE + phi;
    return vec2(cos(theta), sin(theta)) * r;
}

// Animated 2-layer concentric raindrop ripple gradient (dx, dz) in world XZ meters.
vec2 evalRainRippleLayer(vec2 uv, float t, float seed) {
    vec2 cell = floor(uv);
    vec2 f = fract(uv) - 0.5;
    vec2 rnd = bsHash22(cell + seed);
    float phase = fract(t * (0.95 + 0.35 * rnd.x) + rnd.y);
    vec2 center = (rnd - 0.5) * 0.55;
    vec2 d = f - center;
    float dist = length(d);
    float radius = phase * 0.48;
    float ring = dist - radius;
    float env = exp(-ring * ring * 260.0) * (1.0 - phase) * (1.0 - phase) * smoothstep(0.0, 0.04, dist);
    float wave = cos(ring * 58.0) * env;
    return (d / max(dist, 1e-4)) * wave;
}

vec2 evalRainRipples(vec2 worldXz, float timeSec) {
    vec2 r0 = evalRainRippleLayer(worldXz * 1.65, timeSec * 1.15, 11.3);
    vec2 r1 = evalRainRippleLayer(worldXz * 2.15 + vec2(3.7, 8.1), timeSec * 1.32, 47.9);
    return (r0 + r1 * 0.75) * 0.55;
}

// Ultra-fast 2-tap dual-layer scrolling Worley caustics using baked tileable noiseTex.g
// (noiseTex.g = inverted Worley F1 fBm, periods 6/12/24 -> 1.0 - g peaks on crisp cell ridges!).
float bsCausticScalar(sampler2D noiseTex, vec2 p0, vec2 p1) {
    float w0 = 1.0 - textureLod(noiseTex, p0, 0.0).g;
    float w1 = 1.0 - textureLod(noiseTex, p1, 0.0).g;
    // Crisp intersecting caustic web filaments with soft luminous shimmer.
    float r0 = smoothstep(0.30, 0.76, w0);
    float r1 = smoothstep(0.30, 0.76, w1);
    float ridge = r0 * r0 * 0.48 + r1 * r1 * 0.48 + r0 * r1 * 1.35;
    return ridge * ridge * 0.62 + ridge * 0.25;
}

vec3 evalCausticsFast(sampler2D noiseTex, vec2 xz, float timeSec, float dispersion) {
    const mat2 rot = mat2(0.80, -0.60, 0.60, 0.80);
    vec2 p0 = xz * 0.088 + vec2(timeSec * 0.016, -timeSec * 0.011);
    vec2 p1 = (rot * xz) * 0.118 + vec2(-timeSec * 0.013, timeSec * 0.015);
    if (dispersion <= 0.005) {
        return vec3(bsCausticScalar(noiseTex, p0, p1));
    }
    vec2 off = vec2(dispersion * 0.0055, dispersion * 0.0035);
    return vec3(
        bsCausticScalar(noiseTex, p0 + off, p1 - off),
        bsCausticScalar(noiseTex, p0, p1),
        bsCausticScalar(noiseTex, p0 - off, p1 + off)
    );
}

// Nyquist-clamped golden-angle animated wave normal (3..6 octaves by quality profile).
// Balances gentle broad organic swells with crisp fine ripples (no mid-distance sandpaper!).
vec3 evalWaterWaveNormal(
    sampler2D noiseTex,
    vec2 worldXz,
    float timeSec,
    float waveAmp,
    float pixelFootprintM,
    int waterMode,
    int maxOctaves
) {
    if (waveAmp <= 0.001) return vec3(0.0, 1.0, 0.0);

    vec2 grad = vec2(0.0);
    float freq = (waterMode == WATER_WOODBLOCK) ? 0.46 : ((waterMode == WATER_REALISTIC) ? 0.36 : 0.48);
    float amp = (waterMode == WATER_STYLIZED || waterMode == WATER_ANIME) ? 0.044
              : ((waterMode == WATER_ICY) ? 0.030 : 0.048);
    float speed = 1.28;
    vec2 dir = vec2(0.86, 0.51);
    const mat2 gRot = mat2(-0.73736888, -0.67549029, 0.67549029, -0.73736888);

    int octaves = clamp(maxOctaves, 2, 6);
    if (waterMode == WATER_ANIME || waterMode == WATER_WOODBLOCK) octaves = min(octaves, 4);

    for (int i = 0; i < octaves; i++) {
        // Aggressive Nyquist fade prevents high-frequency sandpaper shimmer at mid/far distance.
        float wavelength = BS_TWO_PI / freq;
        float nyquist = smoothstep(pixelFootprintM * 2.8, pixelFootprintM * 8.0, wavelength);
        if (nyquist <= 0.002) break;
        float phase = dot(worldXz, dir) * freq + timeSec * speed;
        float s = sin(phase);
        float c = cos(phase);
        float sharp = 0.38 + s * (0.36 + 0.26 * s); // fast exp(s-1) fit, zero SFU exp!
        grad += dir * (c * sharp * amp * nyquist);
        worldXz += dir * (c * amp * 0.55);
        dir = gRot * dir;
        freq *= 1.62;
        amp *= 0.60;
        speed *= 1.22;
    }

    // Gentle close-range tileable micro-ripple (fades out cleanly before mid-distance).
    float microFade = 1.0 - smoothstep(0.04, 0.28, pixelFootprintM);
    if (microFade > 0.01 && waterMode != WATER_WOODBLOCK && maxOctaves >= 5) {
        vec2 nuv = worldXz * 0.14 + vec2(timeSec * 0.024, -timeSec * 0.018);
        float n0 = textureLod(noiseTex, nuv, 0.0).b;
        float nx = textureLod(noiseTex, nuv + vec2(0.008, 0.0), 0.0).b;
        float nz = textureLod(noiseTex, nuv + vec2(0.0, 0.008), 0.0).b;
        grad += vec2(nx - n0, nz - n0) * (0.24 * microFade);
    }

    grad *= waveAmp;
    return safeNormalize(vec3(-grad.x, 1.0, -grad.y), vec3(0.0, 1.0, 0.0));
}

// Fast 2D analytical drifting cloud shadow factor (calibrated to normalized noiseTex.r [0, 1] period 4).
float evalCloudShadow2D(
    sampler2D noiseTex,
    vec3 worldPosMod,
    vec3 lightDir,
    float timeSec,
    float cloudDensity,
    float coverage,
    int cloudMode,
    float rain
) {
    if (cloudMode == CLOUD_OFF || cloudDensity <= 0.01 || lightDir.y <= 0.05) {
        return 1.0;
    }
    float cloudY = (cloudMode == CLOUD_BLOCKY) ? 235.0 : 380.0;
    float dy = max(cloudY - worldPosMod.y, 20.0);
    vec2 hitXz = worldPosMod.xz + lightDir.xz * (dy / max(lightDir.y, 0.26));
    vec2 wind = vec2(timeSec * 4.5, timeSec * 1.6);
    float effCov = clamp(coverage * (0.65 + 0.40 * cloudDensity) + rain * 0.32, 0.0, 0.94);
    if (cloudMode == CLOUD_BLOCKY) {
        vec2 cell = floor((hitXz + wind * 0.6) / 32.0);
        float n = textureLod(noiseTex, (cell + 0.5) * vec2(0.0115, 0.0205), 0.0).r;
        float th = clamp(0.84 - effCov * 0.54, 0.30, 0.74);
        float occ = smoothstep(th - 0.03, th + 0.06, n);
        return mix(1.0, 0.66, occ * clamp(cloudDensity, 0.0, 1.0));
    }
    vec2 uv = (hitXz + wind) * 0.00018;
    float n = textureLod(noiseTex, uv, 0.0).r;
    float thresh = clamp(0.84 - effCov * 0.56, 0.24, 0.78);
    float occ = smoothstep(thresh, thresh + 0.24, n);
    float strength = (cloudMode == CLOUD_STORM) ? 0.45 : 0.34;
    return mix(1.0, 1.0 - strength, occ * clamp(cloudDensity, 0.0, 1.2));
}

// Panoramic multi-curtain animated Aurora Borealis:
// emerald-green (#18ff9c) -> electric-cyan (#22d8ff) -> magenta-violet (#a84dff) vertical rays.
// Smoothly overlapping, temporally jittered slices eliminate all horizontal step banding!
vec3 evalAurora(sampler2D noiseTex, vec3 rayDir, float timeSec, float strength, int steps, float jitter) {
    if (strength <= 0.005 || rayDir.y <= 0.035) {
        return vec3(0.0);
    }
    float horizFade = smoothstep(0.035, 0.14, rayDir.y) * (1.0 - smoothstep(0.74, 0.98, rayDir.y) * 0.40);
    vec3 accum = vec3(0.0);
    int nSteps = clamp(steps, 1, 16);
    float invSteps = 1.0 / float(nSteps);
    float t = timeSec * 0.055;
    float invY = 1.0 / (rayDir.y + 0.24);

    // Linear-space vivid oxygen/nitrogen emission palette.
    const vec3 colEmerald = vec3(0.02, 1.50, 0.40); // #18ff9c
    const vec3 colCyan    = vec3(0.04, 0.92, 1.40); // #22d8ff
    const vec3 colViolet  = vec3(0.72, 0.12, 1.48); // #a84dff

    for (int i = 0; i < nSteps; i++) {
        float h = (float(i) + jitter) * invSteps; // 0 = bright emerald lower rim, 1 = violet crown
        // Tighter altitude span + softer ribbon Gaussian so adjacent slices overlap seamlessly!
        float alt = mix(0.95, 1.62, h);
        vec2 p = rayDir.xz * (alt * invY);

        float warp = textureLod(noiseTex, p * 0.09 + vec2(t * 0.26, -t * 0.13), 0.0).r - 0.5;
        float q1 = p.y * 0.68 + p.x * 0.26 + sin(p.x * 0.80 + warp * 4.2 + t * 1.3) * 0.72 + warp * 1.4;
        float q2 = p.x * 0.58 - p.y * 0.44 + cos(p.y * 0.70 - warp * 3.8 - t * 1.05 + 1.7) * 0.68;

        float b1 = abs(fract(q1 * 0.26 + 0.5) - 0.5);
        float b2 = abs(fract(q2 * 0.22 + 0.2) - 0.5);
        float ribbon1 = exp(-b1 * b1 * 72.0);
        float ribbon2 = exp(-b2 * b2 * 64.0) * 0.70;

        // Fine vertical ray striations aligned strictly along the curtain (no h-offset drift!).
        float rayCoord = p.x * 0.65 + p.y * 0.42 + warp * 0.75;
        float rays = textureLod(noiseTex, vec2(rayCoord * 0.52 + t * 0.16, 0.23), 0.0).b;
        float streak = smoothstep(0.22, 0.84, rays);

        // Continuous smooth vertical falloff: crisp luminous lower edge, feathery violet crown.
        float vProf = smoothstep(0.0, 0.22, h) * (1.0 - h) * (1.0 - h * 0.35);

        vec3 c = (h < 0.42)
            ? mix(colEmerald, colCyan, h * (1.0 / 0.42))
            : mix(colCyan, colViolet, (h - 0.42) * (1.0 / 0.58));

        accum += c * ((ribbon1 + ribbon2) * (0.28 + 1.45 * streak) * vProf);
    }

    return accum * (invSteps * 2.55 * horizFade * strength);
}

#endif // BS_NOISE_GLSL