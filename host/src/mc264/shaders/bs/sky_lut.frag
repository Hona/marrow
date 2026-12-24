#version 450

// Hillaire (EGSR 2020) Sky-View LUT (192x108 RGBA16_FLOAT).
// .rgb = linear HDR sky radiance, .a = observer solar transmittance scalar.
// Horizon-warped elevation: v = 0.5 + 0.5 * sign(sinT) * sqrt(abs(sinT)).
// Azimuth from sun:         u = acos(clamp(cosPhi, -1, 1)) / PI.
#include "bs_common.glsl"
#include "bs_atmosphere.glsl"

layout(set = 0, binding = 1) uniform sampler2D u1; // noiseTex (linear, repeat)

layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outSky;

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    float azim = uv.x * BS_PI;
    float l = uv.y * 2.0 - 1.0;
    float sinElRaw = (l >= 0.0 ? 1.0 : -1.0) * l * l;
    float belowHor = clamp(-sinElRaw, 0.0, 1.0);
    float sinEl = max(sinElRaw, 0.0025);
    float cosEl = sqrt(max(1.0 - sinEl * sinEl, 0.0));
    vec3 rayDir = safeNormalize(vec3(cosEl * cos(azim), sinEl, cosEl * sin(azim)), vec3(0.0, 1.0, 0.0));

    float t = bsTime();
    vec4 nSample = textureLod(u1, uv * vec2(2.0, 1.0) + vec2(t * 0.003, 0.0), 0.0);

    int dim = bsDimension();
    if (dim == 1) {
        vec3 base = max(bs.vanillaFogCol.rgb, vec3(0.05, 0.014, 0.009));
        float up = clamp(sinElRaw * 0.5 + 0.5, 0.0, 1.0);
        vec3 lowGlow = base * vec3(1.6, 1.05, 0.72) + vec3(0.04, 0.01, 0.003);
        vec3 highVault = base * vec3(0.45, 0.38, 0.48);
        vec3 col = mix(lowGlow, highVault, smoothstep(0.15, 0.92, up));
        outSky = vec4(sanitizeHdr(col * (0.88 + 0.24 * nSample.r), 16.0), 0.0);
        return;
    }
    if (dim == 2) {
        float flash = bsSaturate(bs.biomeWaterCol.w);
        float band = exp(-abs(sinElRaw - 0.14) * 5.5);
        vec3 col = mix(vec3(0.036, 0.018, 0.068), vec3(0.008, 0.004, 0.018), smoothstep(0.0, 0.65, abs(sinElRaw)));
        col += vec3(0.055, 0.020, 0.105) * band * (0.55 + 0.75 * nSample.r);
        col += vec3(0.55, 0.38, 0.88) * flash * (0.45 + 0.55 * (1.0 - abs(sinElRaw)));
        outSky = vec4(sanitizeHdr(col, 32.0), 0.35);
        return;
    }

    int skyMode = spSkyMode();
    float rain = bsSaturate(bs.env0.x);
    float thunder = bsSaturate(bs.env0.y);
    float lightning = bsSaturate(bs.env0.w);

    vec3 sunRaw = safeNormalize(bs.sunDir.xyz, vec3(0.0, 1.0, 0.0));
    float sunElev = clamp(sunRaw.y, -0.999, 0.999);
    vec3 sunLocal = safeNormalize(vec3(sqrt(max(1.0 - sunElev * sunElev, 1e-6)), sunElev, 0.0), vec3(0.0, 1.0, 0.0));
    vec3 moonLocal = -sunLocal;

    float obsAltKm = clamp((bs.camPosMod.y - 62.0) * 0.001 + 0.10, 0.04, 12.0);
    vec3 origKm = vec3(0.0, BS_R_BOTTOM_KM + obsAltKm, 0.0);

    float fogDens = clamp(ppFogDensity(), 0.0, 3.0);
    float warmth = clamp(ppWarmth(), -0.8, 0.8);
    // Crisp, deep photoreal Rayleigh sky with rich Chappuis ozone!
    float mieTurb = clamp(0.52 + fogDens * 0.36 + rain * 2.8 + thunder * 1.4, 0.36, 6.0);
    float ozoneScale = clamp(1.42 - warmth * 0.22, 0.70, 2.3);
    float mieG = mix(0.80, 0.66, rain);

    if (skyMode == SKY_VIVID) {
        mieTurb *= 0.72;
        ozoneScale *= 1.25;
    } else if (skyMode == SKY_DESERT_DUST) {
        mieTurb = clamp(mieTurb * 2.4 + 1.6, 1.8, 7.0);
        mieG = 0.72;
    } else if (skyMode == SKY_SMOG_NOIR) {
        mieTurb = clamp(mieTurb * 1.8 + 1.0, 1.3, 6.0);
    } else if (skyMode == SKY_ARCTIC_AURORA) {
        mieTurb *= 0.55;
        ozoneScale *= 1.50;
    }

    vec3 presetSun = srgbToLinear(ppSunSrgb());
    vec3 presetSky = srgbToLinear(ppSkySrgb());
    vec3 presetFog = srgbToLinear(ppFogSrgb());
    vec3 sunNorm = presetSun / max(max(presetSun.r, max(presetSun.g, presetSun.b)), 0.08);
    vec3 skyNorm = presetSky / max(max(presetSky.r, max(presetSky.g, presetSky.b)), 0.08);

    float stormDim = 1.0 - clamp(rain * 0.50 + thunder * 0.26, 0.0, 0.76);
    vec3 sunIrr = mix(vec3(1.0, 0.99, 0.96), sunNorm, 0.34) * (9.6 * stormDim);

    float dayVis = smoothstep(-0.10, 0.22, sunElev);
    // Broad golden morning/sunset envelope (sunDir.y in [-0.04, 0.48]) + rich twilight afterglow.
    float lowSun = smoothstep(-0.08, 0.04, sunElev) * (1.0 - smoothstep(0.14, 0.48, sunElev));
    float twT = (sunElev + 0.04) / 0.16;
    float twilight = exp(-twT * twT);
    float nightVis = 1.0 - smoothstep(-0.20, 0.06, sunElev);
    float moonBright = clamp(0.55 + 0.55 * max(bs.moonDir.w, 0.35), 0.60, 1.20);
    vec3 moonIrr = vec3(0.13, 0.20, 0.40) * (nightVis * moonBright * (1.0 - rain * 0.68));

    float tTop = bsRaySphereExit(origKm, rayDir, BS_R_TOP_KM);
    if (tTop <= 0.0) {
        outSky = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    float tMax = min(tTop, 280.0);

    float muSun = dot(rayDir, sunLocal);
    float muMoon = dot(rayDir, moonLocal);
    float pR = phaseRayleigh(muSun);
    float pM = phaseCornetteShanks(muSun, mieG);
    float pRMoon = phaseRayleigh(muMoon);
    float pMMoon = phaseCornetteShanks(muMoon, 0.74);

    const int STEPS = 20;
    vec3 trans = vec3(1.0);
    vec3 lum = vec3(0.0);
    float tPrev = 0.0;
    for (int i = 0; i < STEPS; i++) {
        float u1f = float(i + 1) / float(STEPS);
        float tCurr = tMax * u1f * u1f;
        float dt = max(tCurr - tPrev, 1e-4);
        float tMid = tPrev + dt * 0.45;
        tPrev = tCurr;

        vec3 p = origKm + rayDir * tMid;
        float h = length(p) - BS_R_BOTTOM_KM;
        vec3 sigR;
        float sigM;
        vec3 sigExt;
        bsSampleAtmosphereMedium(h, mieTurb, ozoneScale, sigR, sigM, sigExt);

        vec3 stepT = exp(-sigExt * dt);
        vec3 tSun = bsEvalTransmittance(p, sunLocal, mieTurb, ozoneScale, 6);
        vec3 singleScat = (sigR * pR + vec3(sigM * pM)) * tSun * sunIrr;

        if (nightVis > 0.004) {
            vec3 tMoon = bsEvalTransmittance(p, moonLocal, mieTurb, ozoneScale, 4);
            singleScat += (sigR * pRMoon + vec3(sigM * pMMoon)) * tMoon * moonIrr;
        }

        vec3 scat = sigR + vec3(sigM);
        vec3 albedo = scat / max(sigExt, vec3(1e-5));
        vec3 psiMs = (albedo / max(vec3(1.0) - albedo * 0.48, vec3(0.15))) * BS_INV_FOUR_PI;
        float upSun = clamp(dot(safeNormalize(p, vec3(0.0, 1.0, 0.0)), sunLocal) * 0.5 + 0.5, 0.0, 1.0);
        vec3 msSun = sunIrr * (pow(upSun, 2.2) * 0.44 * smoothstep(-0.24, 0.12, sunElev));
        vec3 multiScat = scat * psiMs * (msSun + moonIrr * 0.42);

        vec3 S = singleScat + multiScat;
        vec3 sInt = (S - S * stepT) / max(sigExt, vec3(1e-6));
        lum += trans * sInt;
        trans *= stepT;
    }

    float elev01 = clamp(sinEl, 0.0, 1.0);
    float horizBand = pow(max(1.0 - elev01, 0.0), 2.8);
    float sunSide = pow(max(muSun * 0.5 + 0.5, 0.0), 2.0);

    // Subtle preset sky-tint coupling + deeper, richer photoreal azure zenith!
    vec3 skyBias = mix(vec3(1.0), skyNorm * vec3(0.92, 0.99, 1.12), 0.28 * (1.0 - horizBand * 0.5));
    lum *= skyBias;
    if (skyMode == SKY_PHYSICAL) {
        vec3 zenDeep = mix(vec3(1.0), vec3(0.68, 0.88, 1.24), smoothstep(0.08, 0.68, elev01) * dayVis);
        lum *= zenDeep;
    }

    // Lush golden-peach morning/sunset horizon glow + indigo-violet-rose twilight afterglow!
    lum += vec3(0.78, 0.40, 0.18) * (lowSun * horizBand * (0.20 + 0.80 * sunSide) * 0.62 * stormDim);
    lum += vec3(0.62, 0.22, 0.10) * (twilight * horizBand * sunSide * 0.72 * stormDim);
    lum += mix(vec3(0.16, 0.10, 0.24), vec3(0.045, 0.06, 0.18), elev01) * (twilight * (0.45 + 0.55 * (1.0 - sunSide)) * 0.65 * stormDim);

    // Atmospheric deep sapphire-indigo night airglow (moody night, never dead black!).
    lum += mix(vec3(0.010, 0.018, 0.044), vec3(0.003, 0.0065, 0.022), smoothstep(0.0, 0.65, elev01)) * nightVis * (1.0 - rain * 0.55);

    // Distinct, art-directed sky_mode 0..7.
    if (skyMode == SKY_VIVID) {
        float l0 = bsLuma(lum);
        vec3 sat = max(mix(vec3(l0), lum, 1.32), vec3(0.0));
        vec3 zenDeep = sat * mix(vec3(1.04, 1.02, 1.0), vec3(0.64, 0.92, 1.30), smoothstep(0.05, 0.72, elev01));
        lum = mix(lum, zenDeep, 0.85) + vec3(0.08, 0.12, 0.16) * horizBand * dayVis * stormDim;
    } else if (skyMode == SKY_PASTEL) {
        // Luminous, crisp pearlescent peach / lavender / opal-mint sky (Prism, not muddy grey!).
        float energy = mix(0.22, 1.15, dayVis) + twilight * 0.35;
        vec3 pHor = mix(vec3(1.38, 0.68, 0.72), vec3(0.68, 1.18, 1.12), 0.5 - 0.5 * cos(azim));
        vec3 pMid = mix(vec3(1.06, 0.58, 1.24), vec3(0.56, 0.94, 1.28), 0.5 + 0.5 * sin(azim + elev01 * 2.2));
        vec3 pZen = vec3(0.32, 0.26, 0.98);
        vec3 pastel = mix(pHor, pMid, smoothstep(0.0, 0.30, elev01));
        pastel = mix(pastel, pZen, smoothstep(0.26, 0.85, elev01));
        pastel *= (0.94 + 0.12 * nSample.r) * energy * stormDim;
        pastel += vec3(1.35, 0.86, 0.88) * pow(max(muSun, 0.0), 6.0) * 0.42 * dayVis;
        lum = mix(lum, pastel, 0.84);
    } else if (skyMode == SKY_BLOOD_MOON) {
        // Brooding obsidian-crimson sky, rich deep-scarlet horizon (Ashen Hollow).
        float energy = mix(0.62, 1.05, dayVis) + twilight * 0.24;
        vec3 bZen = vec3(0.008, 0.0035, 0.012);
        vec3 bMid = vec3(0.11, 0.012, 0.018);
        vec3 bHor = vec3(0.58, 0.038, 0.028);
        vec3 blood = mix(bHor, bMid, smoothstep(0.0, 0.28, elev01));
        blood = mix(blood, bZen, smoothstep(0.24, 0.78, elev01));
        float keyGlow = max(pow(max(muSun, 0.0), 5.0) * dayVis, pow(max(muMoon, 0.0), 5.0) * nightVis);
        blood += vec3(0.95, 0.11, 0.06) * keyGlow * 0.70;
        blood *= (0.90 + 0.20 * nSample.r) * energy;
        lum = mix(lum * vec3(0.65, 0.16, 0.16), blood, 0.86);
    } else if (skyMode == SKY_ARCTIC_AURORA) {
        // Deep midnight sapphire-indigo dome so emerald-cyan-violet aurora & stars BLAZE!
        vec3 aZen = mix(vec3(0.0018, 0.0045, 0.024), vec3(0.045, 0.14, 0.52), dayVis * 0.68);
        vec3 aHor = mix(vec3(0.0075, 0.022, 0.058), vec3(0.22, 0.52, 0.82), dayVis * 0.72);
        vec3 arctic = mix(aHor, aZen, smoothstep(0.0, 0.46, elev01));
        arctic += vec3(0.003, 0.020, 0.024) * horizBand * (1.0 - dayVis * 0.7);
        lum = mix(lum * vec3(0.32, 0.48, 0.85), arctic, 0.90);
    } else if (skyMode == SKY_SMOG_NOIR) {
        // Luminous Blade Runner 2049 dark slate-teal upper sky & cyan/magenta-amber urban smog!
        float energy = mix(0.95, 1.25, dayVis);
        vec3 nZen = vec3(0.020, 0.048, 0.088);
        vec3 nMid = vec3(0.055, 0.135, 0.205);
        vec3 nHorA = vec3(0.36, 0.095, 0.30); // neon magenta-violet smog
        vec3 nHorB = vec3(0.075, 0.28, 0.38); // gleaming cyan-teal smog
        vec3 nHor = mix(nHorB, nHorA, 0.5 + 0.5 * cos(azim)) + vec3(0.20, 0.10, 0.035) * sunSide * 0.65;
        vec3 noir = mix(nHor, nMid, smoothstep(0.0, 0.30, elev01));
        noir = mix(noir, nZen, smoothstep(0.26, 0.78, elev01));
        noir *= (0.90 + 0.20 * nSample.r) * energy;
        lum = mix(lum * 0.30, noir, 0.88);
    } else if (skyMode == SKY_WOODBLOCK) {
        // Warm ivory-ochre washi paper horizon fading to Prussian indigo zenith (Sumi-e / Hokusai).
        float energy = mix(0.22, 1.12, dayVis) + twilight * 0.25;
        vec3 wHor = vec3(1.04, 0.86, 0.54);
        vec3 wMid = vec3(0.88, 0.82, 0.66);
        vec3 wZen = vec3(0.065, 0.17, 0.36);
        vec3 wood = mix(wHor, wMid, smoothstep(0.0, 0.26, elev01));
        wood = mix(wood, wZen, smoothstep(0.22, 0.72, elev01));
        wood += vec3(0.48, 0.13, 0.04) * (twilight + lowSun * 0.35) * horizBand * (0.35 + 0.65 * sunSide);
        wood *= (0.95 + 0.08 * nSample.r) * energy * stormDim;
        lum = mix(lum, wood, 0.90);
    } else if (skyMode == SKY_DESERT_DUST) {
        // Scorched Dune sky: bleached-gold horizon, burnt-amber mid, crisp dusty slate-blue zenith.
        float energy = mix(0.18, 1.22, dayVis) + twilight * 0.30;
        vec3 dHor = vec3(1.42, 0.92, 0.42);
        vec3 dMid = vec3(1.02, 0.70, 0.38);
        vec3 dZen = vec3(0.28, 0.38, 0.56);
        vec3 dust = mix(dHor, dMid, smoothstep(0.0, 0.28, elev01));
        dust = mix(dust, dZen, smoothstep(0.24, 0.82, elev01));
        dust += vec3(1.75, 1.24, 0.66) * pow(max(muSun, 0.0), 4.0) * 0.50 * dayVis;
        dust *= (0.93 + 0.14 * nSample.r) * energy * stormDim;
        lum = mix(lum, dust, 0.80);
    }

    if (rain > 0.01) {
        float lumGrey = bsLuma(lum);
        vec3 overcast = mix(vec3(lumGrey) * vec3(0.86, 0.92, 1.02), presetFog * max(lumGrey * 1.1, 0.03), 0.28);
        overcast *= (1.0 - thunder * 0.40);
        float w = rain * ((skyMode == SKY_SMOG_NOIR || skyMode == SKY_BLOOD_MOON) ? 0.28 : 0.72);
        lum = mix(lum, overcast, w);
    }

    if (lightning > 0.001) {
        lum += vec3(1.4, 1.65, 2.35) * lightning * (0.55 + 0.45 * elev01);
    }

    if (belowHor > 0.0) {
        vec3 lowerTint = (skyMode == SKY_DESERT_DUST) ? vec3(0.72, 0.58, 0.42)
                       : ((skyMode == SKY_BLOOD_MOON) ? vec3(0.45, 0.18, 0.18)
                       : vec3(0.62, 0.70, 0.82));
        lum = mix(lum, lum * lowerTint, smoothstep(0.0, 0.45, belowHor));
    }

    lum = max(lum + (nSample.a - 0.5) * 1e-4, vec3(0.0));
    vec3 obsSunT = bsEvalTransmittance(origKm, sunLocal, mieTurb, ozoneScale, 6);
    outSky = vec4(sanitizeHdr(lum, 48.0), clamp(bsLuma(obsSunT), 0.0, 1.0));
}