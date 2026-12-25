#version 450
layout(set = 0, binding = 1) uniform sampler2D u1; // uFont   (nearest; single-page ASCII or 8x4 tiled 512x512 Unicode)
layout(set = 0, binding = 2) uniform sampler2D u2; // uKit    (nearest)
layout(set = 0, binding = 3) uniform sampler2D u3; // uItem   (nearest; 64x64 grid of 64x64 baked icons)
layout(set = 0, binding = 4) uniform sampler2D u4; // uSprite (nearest; 2x2 tiled 2048x2048 custom 2D sprites)

layout(push_constant) uniform UiPush {
    vec4 viewport; // (logical_w, logical_h, gui_scale, font_tiled_flag)
} pc;

layout(location = 0) in vec2 vLocal;
layout(location = 1) in vec2 vPos;
layout(location = 2) in vec2 vUv;
layout(location = 3) flat in vec2 vSize;
layout(location = 4) flat in vec4 vColor;
layout(location = 5) flat in vec4 vColor1;
layout(location = 6) flat in vec4 vStyle;
layout(location = 7) flat in vec4 vAux;
layout(location = 8) flat in vec4 vUvRect;
layout(location = 9) flat in vec4 vClip;

layout(location = 0) out vec4 outColor;

float sdRoundedBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

vec4 sampleTileNearest(sampler2D samp, vec2 uv, ivec2 tileOrigin, ivec2 tileSz) {
    ivec2 texSz = textureSize(samp, 0);
    if (texSz.x <= 0 || texSz.y <= 0) return vec4(0.0);
    ivec2 effSz = min(tileSz, texSz);
    vec2 fSz = vec2(effSz);
    vec2 uvLo = min(vUvRect.xy, vUvRect.zw);
    vec2 uvHi = max(vUvRect.xy, vUvRect.zw);
    ivec2 tcMin = clamp(ivec2(floor(uvLo * fSz + 0.5)), ivec2(0), effSz - ivec2(1));
    ivec2 tcMax = clamp(ivec2(floor(uvHi * fSz + 0.5)) - ivec2(1), tcMin, effSz - ivec2(1));
    ivec2 tc = clamp(ivec2(floor(uv * fSz)), tcMin, tcMax);
    ivec2 p = clamp(tileOrigin + tc, ivec2(0), texSz - ivec2(1));
    return texelFetch(samp, p, 0);
}

vec4 sampleItemOrSprite(vec2 uv) {
    // ITEM_AUX1_SPRITE_ARRAY (bit 0 of aux1) selects the 2x2 tiled 2048x2048 uSprite mega-atlas.
    if ((int(vAux.y + 0.5) & 1) != 0) {
        int layer = int(vStyle.z + 0.5);
        if (layer < 0 || layer >= 4) return vec4(0.0);
        ivec2 origin = ivec2((layer & 1) * 2048, (layer >> 1) * 2048);
        return sampleTileNearest(u4, uv, origin, ivec2(2048));
    }
    ivec2 texSz = textureSize(u3, 0);
    return sampleTileNearest(u3, uv, ivec2(0), texSz);
}

void main() {
    float px = max(max(abs(dFdx(vLocal.x)), abs(dFdy(vLocal.y))), 0.5 / max(pc.viewport.z, 1.0));
    if (vClip.z <= vClip.x || vClip.w <= vClip.y ||
        vPos.x < vClip.x || vPos.y < vClip.y ||
        vPos.x >= vClip.z || vPos.y >= vClip.w) {
        discard;
    }

    int flags = int(vStyle.w + 0.5);

    // FLAG_GLYPH (1): bitmap glyph from uFont (single-page ASCII, or 8x4 tiled 512x512 Unicode).
    if ((flags & 1) != 0) {
        vec4 gt;
        if (pc.viewport.w >= 0.5) {
            int page = int(vStyle.z + 0.5);
            if (page < 0 || page >= 32) discard;
            ivec2 origin = ivec2((page & 7) * 512, (page >> 3) * 512);
            gt = sampleTileNearest(u1, vUv, origin, ivec2(512));
        } else {
            gt = texture(u1, vUv);
        }
        if (gt.a <= 0.001) discard;
        outColor = vec4(vColor.rgb * gt.rgb, vColor.a * gt.a);
        return;
    }

    // FLAG_SHADOW (32): outer drop shadow (aux0 = spread px).
    if ((flags & 32) != 0) {
        vec2 halfSize = vSize * 0.5;
        float spread = max(vAux.x, 1.0);
        vec2 innerHalf = max(halfSize - vec2(spread), vec2(0.0));
        float radius = min(vStyle.x, min(innerHalf.x, innerHalf.y));
        float d = sdRoundedBox(vLocal - halfSize, innerHalf, radius);
        float t = clamp(1.0 - d / spread, 0.0, 1.0);
        float cov = t * t;
        if (cov <= 0.001) discard;
        outColor = vec4(vColor.rgb, vColor.a * cov);
        return;
    }

    // FLAG_COOLDOWN (128): clockwise radial sweep from 12 o'clock (aux0 = 0..255).
    if ((flags & 128) != 0) {
        float prog = vAux.x / 255.0;
        if (prog <= 0.001) discard;
        vec2 p = vLocal - vSize * 0.5;
        float norm = 0.0;
        if (dot(p, p) > 1.0e-8) {
            float angle = atan(p.x, -p.y);
            const float TWO_PI = 6.28318530718;
            norm = (angle < 0.0) ? ((angle + TWO_PI) / TWO_PI) : (angle / TWO_PI);
        }
        if (norm > prog) discard;
        outColor = vColor;
        return;
    }

    // FLAG_TILED (64): repeating sub-rect sprite from uKit (or uItem when FLAG_ITEM_TEX is set).
    if ((flags & 64) != 0) {
        vec2 tile = max(vAux.xy, vec2(1.0));
        vec2 uvSpan = vUvRect.zw - vUvRect.xy;
        vec2 localFrac = fract((vLocal + vec2(0.0, vAux.z)) / tile);
        vec2 tuv = vUvRect.xy + localFrac * uvSpan;
        vec4 texel = ((flags & 8) != 0) ? sampleItemOrSprite(tuv) : texture(u2, tuv);
        vec4 c = texel * vColor;
        if (c.a <= 0.001) discard;
        outColor = c;
        return;
    }

    // FLAG_KIT_TEX (4): crisp 9-slice pixel-art UI kit atlas quad.
    if ((flags & 4) != 0) {
        vec4 c = texture(u2, vUv) * vColor;
        if (c.a <= 0.001) discard;
        outColor = c;
        return;
    }

    // FLAG_ITEM_TEX (8): item/block icon or sprite with optional quarter-turn/flip transform and glint (vColor1).
    if ((flags & 8) != 0) {
        int aux1 = int(vAux.y + 0.5);
        int xform = (aux1 >> 1) & 15;
        vec2 sampleUv = vUv;
        if (xform != 0) {
            vec2 st = clamp(vLocal / max(vSize, vec2(1.0e-5)), vec2(0.0), vec2(1.0));
            int rot = xform & 3;
            vec2 uv01 = st;
            if (rot == 1) {
                uv01 = vec2(st.y, 1.0 - st.x);
            } else if (rot == 2) {
                uv01 = vec2(1.0 - st.x, 1.0 - st.y);
            } else if (rot == 3) {
                uv01 = vec2(1.0 - st.y, st.x);
            }
            if ((xform & 4) != 0) uv01.x = 1.0 - uv01.x;
            if ((xform & 8) != 0) uv01.y = 1.0 - uv01.y;
            sampleUv = mix(vUvRect.xy, vUvRect.zw, uv01);
        }
        vec4 texel = sampleItemOrSprite(sampleUv);
        vec4 c = texel * vColor;
        if (vColor1.a > 0.001 && texel.a > 0.001) {
            vec2 guv = vLocal / max(vSize, vec2(1.0));
            float ph = vAux.x / 255.0;
            float g1 = 0.5 + 0.5 * sin((guv.x + guv.y + ph) * 12.5663706);
            float g2 = 0.5 + 0.5 * sin((guv.x - guv.y - ph * 1.3) * 12.5663706);
            float glint = g1 * g2;
            c.rgb = clamp(c.rgb + vColor1.rgb * (vColor1.a * glint * glint), 0.0, 1.0);
        }
        if (c.a <= 0.001) discard;
        outColor = c;
        return;
    }

    // Default: crisp pixel-art box or border (radius == 0) with optional gradient (FLAG_GRADIENT_V = 16).
    vec4 baseCol = vColor;
    if ((flags & 16) != 0) {
        int gradMode = int(vAux.w + 0.5);
        float t = ((gradMode & 1) != 0)
            ? clamp(vLocal.x / max(vSize.x, 1.0), 0.0, 1.0)
            : clamp(vLocal.y / max(vSize.y, 1.0), 0.0, 1.0);
        baseCol = mix(vColor, vColor1, t);
    }

    vec2 halfSize = vSize * 0.5;
    float radius = min(vStyle.x, min(halfSize.x, halfSize.y));
    float d = sdRoundedBox(vLocal - halfSize, halfSize, radius);
    float aa = max(0.75 * px, 0.25);
    float cov;
    if (radius <= 0.001) {
        if ((flags & 2) != 0) {
            float bw = max(vStyle.y, 1.0);
            cov = (d <= 0.0 && d > -bw) ? 1.0 : 0.0;
        } else {
            cov = (d <= 0.0) ? 1.0 : 0.0;
        }
    } else if ((flags & 2) != 0) {
        float bw = max(vStyle.y, 1.0);
        cov = clamp((1.0 - smoothstep(-aa, aa, d)) - (1.0 - smoothstep(-aa, aa, d + bw)), 0.0, 1.0);
    } else {
        cov = 1.0 - smoothstep(-aa, aa, d);
    }
    if (cov <= 0.001) discard;
    outColor = vec4(baseCol.rgb, baseCol.a * cov);
}