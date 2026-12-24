#ifndef BS_ATMOSPHERE_GLSL
#define BS_ATMOSPHERE_GLSL

// Hillaire (EGSR 2020) physical atmosphere constants, phase functions,
// solar/lunar direct irradiance, and shared aerial perspective.
// Requires bs_common.glsl included first.

const float BS_R_BOTTOM_KM   = 6360.0;
const float BS_R_TOP_KM      = 6460.0;
const float BS_H_RAYLEIGH_KM = 8.0;
const float BS_H_MIE_KM      = 1.2;

float bsRaySphereExit(vec3 o, vec3 d, float rad) {
    float b = dot(o, d);
    float c = dot(o, o) - rad * rad;
    float disc = b * b - c;
    if (disc < 0.0) return -1.0;
    float s = sqrt(disc);
    float t0 = -b - s;
    float t1 = -b + s;
    return (t0 > 0.0) ? t0 : ((t1 > 0.0) ? t1 : -1.0);
}

bool bsHitsGround(vec3 o, vec3 d, float rad) {
    float b = dot(o, d);
    float c = dot(o, o) - rad * rad;
    float disc = b * b - c;
    if (disc < 0.0) return false;
    return (-b - sqrt(disc)) > 0.0;
}

float phaseRayleigh(float mu) {
    return (3.0 / (16.0 * BS_PI)) * (1.0 + mu * mu);
}

float phaseCornetteShanks(float mu, float g) {
    float g2 = g * g;
    float num = 3.0 * (1.0 - g2) * (1.0 + mu * mu);
    float denom = (8.0 * BS_PI) * (2.0 + g2) * pow(max(1.0 + g2 - 2.0 * g * mu, 1e-4), 1.5);
    return num / denom;
}

float phaseHG(float mu, float g) {
    float g2 = g * g;
    float denom = max(1.0 + g2 - 2.0 * g * mu, 1e-4);
    return (1.0 - g2) * BS_INV_FOUR_PI / (denom * sqrt(denom));
}

float phaseDualHG(float mu, float gFwd, float gBack, float wFwd) {
    return mix(phaseHG(mu, gBack), phaseHG(mu, gFwd), wFwd);
}

void bsSampleAtmosphereMedium(
    float hKm,
    float mieTurbidity,
    float ozoneScale,
    out vec3 sigScatR,
    out float sigScatM,
    out vec3 sigExt
) {
    float h = max(hKm, 0.0);
    float dR = exp(-h / BS_H_RAYLEIGH_KM);
    float dM = exp(-h / BS_H_MIE_KM);
    float dO = max(0.0, 1.0 - abs(h - 25.0) / 15.0);

    sigScatR = vec3(5.802e-3, 13.558e-3, 33.100e-3) * dR;
    sigScatM = (3.996e-3 * mieTurbidity) * dM;
    float sigAbsM = (4.400e-3 * mieTurbidity) * dM;
    vec3 sigAbsO = vec3(0.650e-3, 1.881e-3, 0.085e-3) * (dO * ozoneScale);
    sigExt = sigScatR + sigAbsO + vec3(sigScatM + sigAbsM);
}

vec3 bsEvalTransmittance(vec3 posKm, vec3 dir, float mieTurbidity, float ozoneScale, int steps) {
    if (bsHitsGround(posKm, dir, BS_R_BOTTOM_KM)) {
        return vec3(0.0);
    }
    float tMax = bsRaySphereExit(posKm, dir, BS_R_TOP_KM);
    if (tMax <= 0.0) {
        return vec3(1.0);
    }
    int n = clamp(steps, 1, 8);
    float dt = tMax / float(n);
    vec3 tau = vec3(0.0);
    for (int i = 0; i < n; i++) {
        vec3 sp = posKm + dir * ((float(i) + 0.5) * dt);
        float sh = length(sp) - BS_R_BOTTOM_KM;
        vec3 sr;
        float sm;
        vec3 se;
        bsSampleAtmosphereMedium(sh, mieTurbidity, ozoneScale, sr, sm, se);
        tau += se * dt;
    }
    return exp(-tau);
}

// Fast closed-form optical-depth transmittance (Kasten-Young airmass, 0 loops!).
// Used for per-pixel sun/moon irradiance in deferred/water/volumetrics.
vec3 bsFastAirTransmittance(float sinElev, float mieTurbidity, float ozoneScale) {
    float s = max(sinElev, 0.015);
    float am = 1.0 / (s + 0.065 * exp(-s * 14.0));
    vec3 tauR = vec3(0.0464, 0.1085, 0.2648) * am;
    float tauM = 0.0101 * mieTurbidity * am;
    vec3 tauO = vec3(0.0098, 0.0282, 0.0013) * ozoneScale * min(am, 12.0);
    return exp(-(tauR + vec3(tauM) + tauO));
}

#ifndef BS_NO_FRAME_UBO

// Consistent physical + art-directed direct sun and moon irradiance (linear HDR, 0 loops!).
// Multiply by 1/PI for Lambertian diffuse reflectance.
void bsEvalSunMoonIrradiance(out vec3 sunIrr, out vec3 moonIrr) {
    int dim = bsDimension();
    if (dim == 1) {
        sunIrr = vec3(0.0);
        moonIrr = vec3(0.0);
        return;
    }
    if (dim == 2) {
        float flash = bsSaturate(bs.biomeWaterCol.w);
        sunIrr = vec3(0.72, 0.54, 1.02) * (1.0 + flash * 2.2);
        moonIrr = vec3(0.0);
        return;
    }

    float rain = bsSaturate(bs.env0.x);
    float thunder = bsSaturate(bs.env0.y);
    float storm = clamp(rain * 0.70 + thunder * 0.24, 0.0, 0.90);
    int skyMode = spSkyMode();
    int styleMode = spStyleMode();

    vec3 sunD = safeNormalize(bs.sunDir.xyz, vec3(0.0, 1.0, 0.0));
    vec3 moonD = safeNormalize(bs.moonDir.xyz, -sunD);

    float turb = clamp(0.62 + ppFogDensity() * 0.30 + rain * 2.2, 0.42, 4.2);
    if (skyMode == SKY_DESERT_DUST) turb = clamp(turb + 1.4, 1.1, 4.8);
    float ozone = clamp(1.32 - ppWarmth() * 0.20, 0.7, 1.95);

    // Rich golden-hour & sunset solar irradiance (stays luminous down to sunDir.y = -0.05!).
    vec3 sunT = bsFastAirTransmittance(max(sunD.y, 0.025), turb, ozone);
    float sunVis = smoothstep(-0.065, 0.075, sunD.y);
    float golden = (1.0 - smoothstep(0.02, 0.32, max(sunD.y, 0.0))) * sunVis;
    sunT = mix(sunT, max(sunT, vec3(0.68, 0.30, 0.11)) * vec3(1.24, 0.90, 0.64), golden * 0.72);

    vec3 presetSun = srgbToLinear(ppSunSrgb());
    vec3 sunNorm = presetSun / max(max(presetSun.r, max(presetSun.g, presetSun.b)), 0.08);
    vec3 sunTint = mix(vec3(1.02, 0.97, 0.90), sunNorm, 0.50);

    sunIrr = sunT * sunTint * (5.35 * sunVis * (1.0 - storm * 0.80));

    // Crisp, playable silver-sapphire moonlight (floor moonBrightness >= 0.35 even on new moon!).
    float moonVis = smoothstep(-0.06, 0.10, moonD.y) * (1.0 - smoothstep(-0.06, 0.08, sunD.y));
    float effMoon = max(bs.moonDir.w, 0.35);
    float moonBright = clamp(0.55 + 0.60 * effMoon, 0.65, 1.25);
    vec3 moonT = bsFastAirTransmittance(max(moonD.y, 0.08), turb * 0.65, ozone);
    moonIrr = moonT * vec3(0.44, 0.68, 1.24) * (0.62 * moonVis * moonBright * (1.0 - storm * 0.72));

    // Art-directed sky_mode / style key-light shifts.
    if (skyMode == SKY_BLOOD_MOON) {
        sunIrr = mix(sunIrr, vec3(bsLuma(sunIrr)) * vec3(1.45, 0.32, 0.26), 0.78) * 0.72;
        moonIrr = vec3(1.25, 0.22, 0.18) * (moonVis * 0.95 * (1.0 - storm * 0.5));
    } else if (skyMode == SKY_PASTEL) {
        sunIrr = mix(sunIrr, sunIrr * vec3(1.10, 0.96, 1.06), 0.55) * 1.04;
        moonIrr *= vec3(1.18, 0.92, 1.38);
    } else if (skyMode == SKY_ARCTIC_AURORA) {
        sunIrr *= vec3(0.88, 0.98, 1.14);
        moonIrr = moonIrr * vec3(0.74, 1.10, 1.35) * 1.05;
    } else if (skyMode == SKY_SMOG_NOIR) {
        sunIrr = sunIrr * vec3(0.74, 0.96, 1.14) * 0.68;
        moonIrr = moonIrr * vec3(0.62, 1.18, 1.48) * 1.25;
    } else if (skyMode == SKY_WOODBLOCK) {
        sunIrr = mix(sunIrr, vec3(bsLuma(sunIrr)) * vec3(1.18, 0.98, 0.76), 0.42) * 0.95;
    } else if (skyMode == SKY_DESERT_DUST) {
        sunIrr = mix(sunIrr, vec3(bsLuma(sunIrr)) * vec3(1.28, 0.98, 0.66), 0.48) * 1.18;
    } else if (skyMode == SKY_VIVID) {
        sunIrr *= (styleMode == STYLE_DIORAMA) ? 0.90 : 1.05;
    }
    if (styleMode == STYLE_HALCYON_35) {
        sunIrr *= vec3(1.12, 0.98, 0.80);
    }
}

vec3 bsEvalActiveLightIrradiance(out vec3 lightDir) {
    vec3 sunIrr;
    vec3 moonIrr;
    bsEvalSunMoonIrradiance(sunIrr, moonIrr);
    lightDir = safeNormalize(bs.shadowLightDir.xyz, vec3(0.0, 1.0, 0.0));
    float isDay = bsSaturate(bs.shadowLightDir.w);
    // Keep a gentle floor during horizon handoff so sunset/moonrise never abruptly snaps to 0.
    float fade = clamp(max(bs.env1.w, smoothstep(-0.06, 0.06, lightDir.y) * 0.75), 0.0, 1.0);
    return mix(moonIrr, sunIrr, isDay) * fade;
}

// Shared sky-matched aerial perspective & render-distance border blend.
vec3 bsApplyAerialPerspective(
    vec3 col,
    vec3 worldRel,
    sampler2D skyLut,
    vec3 sunDir,
    bool includeAnalyticHeightFog
) {
    float dist = length(worldRel);
    float cylDist = max(length(worldRel.xz), abs(worldRel.y) * 0.65);
    vec3 rayDir = worldRel / max(dist, 1e-4);
    int dim = bsDimension();
    int skyMode = spSkyMode();
    int styleMode = spStyleMode();

    float fogDens = clamp(ppFogDensity(), 0.0, 3.0);
    float rain = bsSaturate(bs.env0.x);
    float thunder = bsSaturate(bs.env0.y);
    float renderDist = max(bs.env3.w, 64.0);

    vec3 skyRay = safeNormalize(vec3(rayDir.x, max(rayDir.y, 0.012), rayDir.z), vec3(1.0, 0.012, 0.0));
    vec3 skyFogCol = sampleSkyLut(skyLut, skyRay, sunDir).rgb;

    if (dim == 1) {
        vec3 nFog = max(bs.vanillaFogCol.rgb, vec3(0.045, 0.012, 0.008));
        float nf = 1.0 - exp(-dist * (0.0085 + fogDens * 0.009));
        float border = smoothstep(renderDist * 0.62, renderDist * 0.98, cylDist);
        return mix(col, nFog, clamp(max(nf, border), 0.0, 1.0));
    }
    if (dim == 2) {
        vec3 eFog = max(skyFogCol, vec3(0.014, 0.008, 0.028));
        float ef = 1.0 - exp(-dist * (0.0022 + fogDens * 0.003));
        float border = smoothstep(renderDist * 0.72, renderDist * 0.99, cylDist);
        return mix(col, eFog, clamp(max(ef, border), 0.0, 1.0));
    }

    vec3 presetFog = srgbToLinear(ppFogSrgb());
    float skyLum = bsLuma(skyFogCol);
    vec3 hazeCol = mix(skyFogCol, presetFog * max(skyLum * 1.08, 0.03), 0.20);
    float hazeStart = 14.0;
    float baseCoeff = 0.00105 * fogDens + rain * 0.0036 + thunder * 0.0020;

    if (skyMode == SKY_DESERT_DUST || styleMode == STYLE_MIRAGE) {
        // True Dune look: crisp high-contrast foreground, sweeping golden dust in mid/far distance!
        hazeCol = mix(hazeCol, vec3(1.28, 0.86, 0.42) * max(skyLum, 0.10), 0.52);
        hazeStart = 36.0;
        baseCoeff = 0.0028 + fogDens * 0.0022;
    } else if (skyMode == SKY_WOODBLOCK || styleMode == STYLE_SUMI_E) {
        // Layered misty warm-ivory washi mountain silhouettes (keep foreground crisp!).
        hazeCol = mix(skyFogCol, vec3(0.86, 0.79, 0.64) * max(skyLum * 1.05, 0.08), 0.48);
        hazeStart = 28.0;
        baseCoeff = 0.0024 + fogDens * 0.0014;
    } else if (skyMode == SKY_BLOOD_MOON || styleMode == STYLE_ASHEN_HOLLOW) {
        // Brooding deep-crimson & charcoal gothic mist (high-contrast foreground!).
        hazeCol = mix(skyFogCol, vec3(0.24, 0.036, 0.044) * max(skyLum * 1.8, 0.20), 0.58);
        hazeStart = 28.0;
        baseCoeff = 0.0018 + fogDens * 0.0010;
    } else if (skyMode == SKY_SMOG_NOIR || styleMode == STYLE_NEON_RAIN) {
        // Luminous Blade Runner teal-cyan & subtle magenta-violet urban smog.
        vec3 noirHaze = mix(vec3(0.06, 0.20, 0.28), vec3(0.18, 0.07, 0.22), 0.5 + 0.5 * rayDir.x);
        hazeCol = mix(skyFogCol, noirHaze * max(skyLum * 2.2, 0.55), 0.52);
        hazeStart = 14.0;
        baseCoeff = 0.0028 + fogDens * 0.0014;
    } else if (styleMode == STYLE_PRISM) {
        // Crisp, luminous pastel dreamcore (never milky grey!).
        hazeCol = mix(skyFogCol, vec3(0.76, 0.62, 1.05) * max(skyLum, 0.12), 0.32);
        hazeStart = 28.0;
        baseCoeff *= 0.48;
    } else if (styleMode == STYLE_CATHODE_98) {
        hazeCol = mix(skyFogCol, vec3(0.16, 0.20, 0.34) * max(skyLum * 1.6, 0.35), 0.38);
        hazeStart = 12.0;
        baseCoeff += 0.0034;
    }

    float outdoorGate = mix(0.22, 1.0, smoothstep(0.05, 0.55, bs.env1.z));
    float effD = max(dist - hazeStart, 0.0);
    float hazeAmt = (1.0 - exp(-effD * baseCoeff)) * outdoorGate;
    if (styleMode == STYLE_MIRAGE) {
        // Smooth quadratic onset so 0..45m stays razor-crisp and 90m+ sweeps into golden dust.
        hazeAmt *= smoothstep(28.0, 95.0, dist);
    }

    if (includeAnalyticHeightFog) {
        float hDens = spHeightFogDensity();
        if (hDens > 0.005) {
            const float yFloor = -12.0;
            float y0 = bs.camPosMod.y - spHeightFogY();
            float y1 = y0 + worldRel.y;
            float k = 0.055;
            float yLo = min(y0, y1);
            float yHi = max(y0, y1);
            float span = yHi - yLo;
            float cLo = max(yLo, yFloor);
            float cHi = max(yHi, yFloor);
            float cSpan = cHi - cLo;
            // Exact continuous average of exp(-max(y, yFloor) * k) over [yLo, yHi].
            float eLo = exp(-cLo * k);
            float eHi = exp(-cHi * k);
            float kd = cSpan * k;
            float expAvg = (kd > 1e-3) ? ((eLo - eHi) / kd) : (eLo * (1.0 - 0.5 * kd));
            float flatSpan = max(min(yHi, yFloor) - yLo, 0.0);
            float intH = (span > 1e-4) ? ((flatSpan * exp(-yFloor * k) + cSpan * expAvg) / span) : eLo;
            float hAmt = 1.0 - exp(-max(dist - hazeStart * 0.6, 0.0) * clamp(intH, 0.0, 1.8) * hDens * 0.009);
            hazeAmt = clamp(1.0 - (1.0 - hazeAmt) * (1.0 - hAmt * outdoorGate), 0.0, 0.94);
        }
    }

    if ((skyMode == SKY_PHYSICAL || skyMode == SKY_VIVID) && dist > 40.0) {
        // Subtle warm golden-morning/sunset aerial perspective in distant valleys (keeps scene crisp!).
        float lowSun = smoothstep(-0.04, 0.06, sunDir.y) * (1.0 - smoothstep(0.18, 0.48, sunDir.y));
        float sunFwd = clamp(dot(rayDir, sunDir) * 0.5 + 0.5, 0.0, 1.0);
        float valley = 1.0 - smoothstep(0.0, 0.28, max(rayDir.y, 0.0));
        float warmW = lowSun * (sunFwd * sunFwd) * valley * smoothstep(40.0, 145.0, dist) * (1.0 - rain * 0.85);
        hazeCol = mix(hazeCol, hazeCol * vec3(1.22, 1.02, 0.82) + vec3(0.14, 0.075, 0.03), warmW * 0.55);
    }
    col = mix(col, hazeCol, clamp(hazeAmt, 0.0, 0.92));

    // Smooth chunk render-distance border dissolve into exact sky LUT color (prevents jagged far specks).
    float borderStart = renderDist * 0.70;
    float borderEnd = renderDist * 0.96;
    float borderFade = smoothstep(borderStart, borderEnd, cylDist);
    vec3 borderCol = mix(vec3(0.006, 0.008, 0.012), skyFogCol, outdoorGate);
    return mix(col, borderCol, borderFade * borderFade);
}

// Effective aurora visibility (blazing in Borealis at night/dusk/dawn, soft in cold nights).
float bsEvalAuroraStrength(vec3 sunDir) {
    if (bsDimension() != 0) return 0.0;
    float rain = bsSaturate(bs.env0.x);
    int skyMode = spSkyMode();
    int styleMode = spStyleMode();
    float base = spAuroraStrength();
    bool isBorealis = (skyMode == SKY_ARCTIC_AURORA || styleMode == STYLE_BOREALIS);
    if (isBorealis) {
        float vis = 1.0 - smoothstep(-0.02, 0.42, sunDir.y) * 0.60;
        return max(base, 1.45) * vis * (1.0 - rain * 0.75);
    }
    float night = 1.0 - smoothstep(-0.18, 0.04, sunDir.y);
    float cold = clamp(bs.env3.z + (1.0 - smoothstep(-0.05, 0.32, bs.env3.y)) * 0.65, 0.0, 1.0);
    return max(base, cold * 0.42) * night * (1.0 - rain * 0.85);
}

#endif // BS_NO_FRAME_UBO

#endif // BS_ATMOSPHERE_GLSL