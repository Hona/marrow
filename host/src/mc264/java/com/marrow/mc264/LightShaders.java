package com.marrow.mc264;

/**
 * GLSL of {@link LightPass}, compiled by the game to SPIR-V for Vulkan and Metal 3.
 *
 * <p>Every light is a point, a line or an arc, so what it throws on a surface and into the air
 * has a closed form: inverse square for a point, the angle a line covers for a line, and the
 * airlight integral {@code (atan(b) - atan(a)) / d} along the view ray. Those are free of noise.
 * Only shadows need random rays, so only the ratio of shadowed to full light is denoised (Heitz
 * et al. 2018, "Combining Analytic Direct Illumination and Stochastic Shadows"). A light that
 * moves fast therefore keeps its exact brightness and leaves no trail.
 *
 * <p>Surfaces are lit once per 1/16 block pixel, so the light has the grain of the textures.
 */
final class LightShaders {
    private LightShaders() {}
    /** Preprocessor define enabling the extended {@code draw} variant (flags 10..14 and taper). */
    static final String EXT_DEFINE = "LIGHT_EXT";
    /** The frame and its lights, shared by all passes. */
    static final String UBO = """
        #version 330
        #extension GL_ARB_separate_shader_objects : require
        layout(std140) uniform LightUbo {
            mat4 uVP;       // camera-relative world to clip
            mat4 uInvVP;
            mat4 uPrevVP;
            vec4 uGrid;     // xyz: camera in the 64^3 block grid, w: 1 when the grid holds blocks
            vec4 uMove;     // xyz: camera movement since the last frame, w: 1 when the last frame counts
            vec4 uScreen;   // size, 1 / size
            vec4 uHalf;     // half size, 1 / half size
            vec4 uInfo;     // frame, seconds, lights, pixels per block at distance 1
            vec4 uLens;     // which lights are lenses, or below 0
            vec4 uL[1536];  // 6 for each light
        };
        """;

    /** Reads the depth buffer: places, faces, block pixels. */
    static final String SCENE = """
        uniform sampler2D uDepth;

        const float PI = 3.14159265;

        float hash(vec3 p) {
            p = fract(p * vec3(0.1031, 0.1030, 0.0973));
            p += dot(p, p.yxz + 33.33);
            return fract((p.x + p.y) * p.z);
        }

        float grain(vec2 px, float k) {
            return fract(52.9829189 * fract(dot(px + 5.588238 * k, vec2(0.06711056, 0.00583715))));
        }

        float depthAt(ivec2 px) {
            return texelFetch(uDepth, clamp(px, ivec2(0), ivec2(uScreen.xy) - 1), 0).r;
        }

        // Depth is reversed: 1 is near, 0 is the sky.
        vec3 clipOf(vec2 uv, float d) {
        #ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
            return vec3(uv * 2.0 - 1.0, d);
        #else
            return vec3(uv, d) * 2.0 - 1.0;
        #endif
        }

        // Camera-relative position of a pixel.
        vec3 placeOf(vec2 uv, float d) {
            vec4 h = uInvVP * vec4(clipOf(uv, d), 1.0);
            float w = abs(h.w) > 1e-7 ? h.w : (h.w < 0.0 ? -1e-7 : 1e-7);
            return h.xyz / w;
        }

        vec3 placeAt(ivec2 px) {
            return placeOf((vec2(px) + 0.5) * uScreen.zw, depthAt(px));
        }

        // Distance along the camera's forward axis.
        float viewDepth(vec2 uv, float d) {
            vec4 row = vec4(uInvVP[0].w, uInvVP[1].w, uInvVP[2].w, uInvVP[3].w);
            float w = dot(row, vec4(clipOf(uv, d), 1.0));
            return 1.0 / (abs(w) > 1e-7 ? w : 1e-7);
        }

        // The face a pixel is on. Takes the nearer neighbor on each side, so edges stay sharp, and
        // squares up what is almost straight, since blocks are.
        vec3 faceAt(ivec2 px, vec3 p) {
            vec3 l = p - placeAt(px - ivec2(1, 0)), r = placeAt(px + ivec2(1, 0)) - p;
            vec3 d = p - placeAt(px - ivec2(0, 1)), u = placeAt(px + ivec2(0, 1)) - p;
            vec3 x = dot(l, l) < dot(r, r) ? l : r;
            vec3 y = dot(d, d) < dot(u, u) ? d : u;
            vec3 n = cross(x, y);
            float len = length(n);
            if (len < 1e-12) return dot(p, p) > 1e-12 ? -normalize(p) : vec3(0.0, 1.0, 0.0);
            n /= len;
            if (dot(n, p) > 0.0) n = -n;
            vec3 a = abs(n);
            float m = max(a.x, max(a.y, a.z));
            return m > 0.97 ? sign(n) * step(vec3(m), a) : n;
        }

        bool square(vec3 n) {
            vec3 a = abs(n);
            return max(a.x, max(a.y, a.z)) > 0.9999;
        }

        // The middle of the 1/16 block pixel that `p` is on.
        vec3 toPixel(vec3 p, vec3 n) {
            if (!square(n)) return p;
            vec3 g = p + uGrid.xyz;
            return mix((floor(g * 16.0) + 0.5) / 16.0, g, abs(n)) - uGrid.xyz;
        }
        """;

    /** The shape of a light and the closed forms of what it gives. */
    static final String LAMP = """
        layout(location = 0) flat in int vId;

        struct Lamp {
            int kind;
            bool pixel, shadow;
        #ifdef LIGHT_EXT
            bool evenFade, calm, softEdge, contact, join;
        #endif
            vec3 pos, right, up, normal;
            vec3 a, b;          // ends of a line
            vec4 path;
            vec3 color;
            float power, glow, width, reach, haze, soft, fade;
        #ifdef LIGHT_EXT
            float taper;
        #endif
        };

        Lamp lampOf(int id) {
            int i = id * 6;
            vec4 v0 = uL[i], v1 = uL[i + 1], v2 = uL[i + 2], v3 = uL[i + 3], v4 = uL[i + 4], v5 = uL[i + 5];
            int bits = int(v5.w);
            Lamp l;
            l.kind = bits & 255;
            l.pixel = (bits & 256) != 0;
            l.shadow = (bits & 512) == 0;
        #ifdef LIGHT_EXT
            l.evenFade = (bits & 1024) != 0;
            l.calm = (bits & 2048) != 0;
            l.softEdge = (bits & 4096) != 0;
            l.contact = (bits & 8192) != 0;
            l.join = (bits & 16384) != 0;
        #endif
            l.pos = v0.xyz;
            l.right = v1.xyz;
            l.normal = v2.xyz;
            l.up = cross(l.normal, l.right);
            l.path = v3;
            if (l.kind == 3) {
                l.path.x = max(l.path.x, 0.0);
                l.path.z = clamp(l.path.z, 0.0, 2.0 * PI);
            }
            l.color = clamp(v4.rgb, vec3(0.0), vec3(65000.0));
            l.power = clamp(v4.a, -65000.0, 65000.0);
            l.glow = clamp(v5.x, -65000.0, 65000.0);
            l.width = clamp(v0.w, 0.0, 65000.0);
            l.reach = clamp(v1.w, 0.0, 65000.0);
            l.haze = clamp(v2.w, 0.0, 65000.0);
            l.soft = clamp(v5.y, 0.0, 65000.0);
            l.fade = clamp(v5.z, 0.0, 1.0);
        #ifdef LIGHT_EXT
            l.taper = 1.0 - float((bits >> 16) & 255) / 255.0;
        #endif
            l.a = l.pos;
            l.b = l.pos;
            if (l.kind == 1) {
                l.b = l.pos + l.right;
            } else if (l.kind == 2) {
                l.a = l.pos + l.right * v3.x + l.up * v3.y;
                l.b = l.pos + l.right * v3.z + l.up * v3.w;
            }
            return l;
        }

        vec3 onLine(vec3 p, vec3 a, vec3 b) {
            vec3 d = b - a;
            return a + d * clamp(dot(p - a, d) / max(dot(d, d), 1e-8), 0.0, 1.0);
        }

        // Angle along the arc, held to the part that is drawn.
        float arcAngle(vec2 q, vec4 path) {
            float ang = dot(q, q) > 1e-12 ? atan(q.y, q.x) : 0.0;
            float rel = mod(ang - path.y, 2.0 * PI);
            if (rel > path.z) rel = rel - path.z < 2.0 * PI - rel ? path.z : 0.0;
            return path.y + rel;
        }

        vec3 onRing(Lamp l, vec3 p) {
            vec3 q = p - l.pos;
            float t = arcAngle(vec2(dot(q, l.right), dot(q, l.up)), l.path);
            return l.pos + (l.right * cos(t) + l.up * sin(t)) * l.path.x;
        }

        vec3 onLamp(Lamp l, vec3 p) {
            if (l.kind == 0) return l.pos;
            if (l.kind == 3) return onRing(l, p);
            return onLine(p, l.a, l.b);
        }

        // The point of the lamp that is nearest to the view ray.
        vec3 nearRay(Lamp l, vec3 rd) {
            if (l.kind == 0) return l.pos;
            if (l.kind == 3) {
                // Two starts, because the near and the far side of a ring can both be the nearest.
                vec3 best = l.pos;
                float d2 = 1e9;
                for (int s = 0; s < 2; s++) {
                    vec3 q = onRing(l, l.pos + (s == 0 ? 1.0 : -1.0) * (rd * dot(l.pos, rd) - l.pos) + rd * float(s) * 0.01);
                    for (int k = 0; k < 4; k++) q = onRing(l, rd * max(dot(q, rd), 0.0));
                    float e = dot(q, q) - dot(q, rd) * dot(q, rd);
                    if (e < d2) { d2 = e; best = q; }
                }
                return best;
            }
            vec3 d = l.b - l.a;
            float dd = max(dot(d, d), 1e-8), dr = dot(d, rd);
            float den = dd - dr * dr;
            float s = den > 1e-6 * dd ? (dr * dot(l.a, rd) - dot(l.a, d)) / den : 0.0;
            vec3 q = l.a + d * clamp(s, 0.0, 1.0);
            return q;
        }

        float lengthOf(Lamp l) {
            if (l.kind == 0) return 0.0;
            if (l.kind == 3) return max(l.path.x, 0.0) * max(l.path.z, 0.0);
            return length(l.b - l.a);
        }

        // Fades to nothing at the end of the reach, so a light has no edge.
        float within(float d, float reach) {
            float x = d / max(reach, 1e-3);
            x = clamp(1.0 - x * x * x * x, 0.0, 1.0);
            return x * x;
        }

        // Light on the surface `p` with normal `n`, and the point `src` to send a shadow ray to.
        // `xi` picks that point as often as it matters: evenly over the angle a line covers.
        float thrown(Lamp l, vec3 p, vec3 n, float xi, out vec3 src) {
            vec3 mid;
            float e;
            if (l.kind == 0) {
                vec3 d = l.pos - p;
                e = 1.0 / max(dot(d, d), max(l.width * l.width, 0.04));
                src = mid = l.pos;
            } else {
                vec3 a = l.a, b = l.b;
                if (l.kind == 3) {
                    // Near an arc it is a line along the arc, far from it a point.
                    vec3 q = onRing(l, p);
                    vec3 t = cross(l.normal, (q - l.pos) / max(l.path.x, 1e-4));
                    float h = l.path.x * min(l.path.z * 0.5, 1.57);
                    a = q - t * h;
                    b = q + t * h;
                }
                vec3 ab = b - a;
                float len = max(length(ab), 1e-3);
                ab /= len;
                float t0 = dot(p - a, ab);
                vec3 foot = a + ab * t0;
                float d = max(length(p - foot), max(l.width, 0.12));
                float th0 = atan(-t0, d), th1 = atan(len - t0, d);
                e = (th1 - th0) / (d * len);
                float thMid = clamp((th0 + th1) * 0.5, -1.5707, 1.5707);
                float thPick = clamp(mix(th0, th1, xi), -1.5707, 1.5707);
                mid = foot + ab * d * tan(thMid);
                vec3 pick = foot + ab * d * tan(thPick);
                src = l.kind == 3 ? onRing(l, pick) : pick;
            }
            float dist = length(mid - p);
            vec3 dir = (mid + n * (l.soft + 0.05) - p);
            float dlen = length(dir);
            float facing = dlen > 1e-6 ? max(dot(n, dir / dlen), 0.0) : 0.0;
            return abs(l.power) * e * facing * within(dist, l.reach);
        }

        // Light that the air sends to the eye along `rd` up to `far` (the airlight integral), from the
        // lamp's nearest point `c`. `xi` picks a place on the ray as often as it matters.
        float airlight(Lamp l, vec3 rd, float far, vec3 c, float xi, out float at) {
            float tc = dot(c, rd);
            float d = sqrt(max(dot(c, c) - tc * tc, 0.0));
            float s = max(d, l.width + l.soft * 0.5 + 0.03);
            float th0 = atan(-tc, s), th1 = atan(far - tc, s);
            at = clamp(tc + s * tan(clamp(mix(th0, th1, xi), -1.5707, 1.5707)), 0.0, far);
            float line = max(1.0 + lengthOf(l) / (2.0 * s), 1.0);
            // Air sends light on evenly in all directions: 1 / (4 pi) of it to the eye.
            return abs(l.power) * l.haze * (th1 - th0) / (4.0 * PI * s * line) * within(d, l.reach);
        }
        """;

    /** One triangle over the whole target. */
    static final String SCREEN_VERTEX = """
        void main() {
            vec2 uv = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);
            gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
        }
        """;

    /** One screen rectangle for each light. {@code ONLY_LIT} leaves out what throws no light. */
    static final String LIGHT_VERTEX = """
        layout(location = 0) flat out int vId;

        // One screen rectangle around what a light can touch: the box around it, cut at the near plane.
        void main() {
            int i = gl_InstanceIndex * 6;
            vec4 a = uL[i], b = uL[i + 1], n = uL[i + 2], s = uL[i + 3];
            int bits = int(uL[i + 5].w);
            int kind = bits & 255;
            float power = uL[i + 4].a;
            vId = gl_InstanceIndex;
            gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
            if (kind == 4 || (ONLY_LIT && power <= 0.0)) return;
            if (!ONLY_LIT) {
                // Split plain and extended lights across two draws in one additive render pass.
                // Mask matches LightPass.EXT_MASK (bits 10..14 and taper bits 16..23). A plain light
                // right before a LIGHT_JOIN light also takes the extended draw for rounded ends.
                bool ext = (bits & 0x00FF7C00) != 0;
                if (!ext && gl_InstanceIndex + 1 < clamp(int(uInfo.z), 0, 256)) {
                    int nb = int(uL[i + 11].w);
                    ext = (nb & 16384) != 0 && (nb & 255) < 4;
                }
        #ifdef LIGHT_EXT
                if (!ext) return;
        #else
                if (ext) return;
        #endif
            }

            float pad = max(power != 0.0 ? b.w : 0.0, glareEnd(a.w));
            vec3 c = a.xyz;
            vec3 x = vec3(pad, 0.0, 0.0), y = vec3(0.0, pad, 0.0), z = vec3(0.0, 0.0, pad);
            if (kind == 3) {
                float rad = max(s.x, 0.0) + pad;
                x = b.xyz * rad;
                y = cross(n.xyz, b.xyz) * rad;
                z = n.xyz * pad;
            } else if (kind != 0) {
                vec3 d = b.xyz;
                if (kind == 2) {
                    vec3 up = cross(n.xyz, b.xyz);
                    c += b.xyz * (s.x + s.z) * 0.5 + up * (s.y + s.w) * 0.5;
                    d = b.xyz * (s.z - s.x) + up * (s.w - s.y);
                } else {
                    c += d * 0.5;
                }
                float len = length(d);
                d = len > 1e-5 ? d / len : vec3(1.0, 0.0, 0.0);
                vec3 side = normalize(cross(d, abs(d.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0)));
                x = d * (len * 0.5 + pad);
                y = side * pad;
                z = cross(d, side) * pad;
            }

            vec4 at[8];
            for (int k = 0; k < 8; k++) {
                vec3 o = vec3(k & 1, (k >> 1) & 1, k >> 2) * 2.0 - 1.0;
                at[k] = uVP * vec4(c + x * o.x + y * o.y + z * o.z, 1.0);
            }
            const float NEAR = 0.02;
            vec2 lo = vec2(1.0), hi = vec2(-1.0);
            for (int k = 0; k < 8; k++) {
                for (int bit = 1; bit < 8; bit <<= 1) {
                    if ((k & bit) != 0) continue;
                    vec4 p = at[k], q = at[k | bit];
                    if (p.w < NEAR && q.w < NEAR) continue;
                    if (p.w < NEAR) p = mix(p, q, (NEAR - p.w) / (q.w - p.w));
                    if (q.w < NEAR) q = mix(q, p, (NEAR - q.w) / (p.w - q.w));
                    lo = min(lo, min(p.xy / p.w, q.xy / q.w));
                    hi = max(hi, max(p.xy / p.w, q.xy / q.w));
                }
            }
            lo = max(lo, vec2(-1.0));
            hi = min(hi, vec2(1.0));
            if (any(greaterThanEqual(lo, hi))) return;
            gl_Position = vec4(mix(lo, hi, vec2(gl_VertexIndex & 1, gl_VertexIndex >> 1)), 0.0, 1.0);
        }
        """;

    /** How far the glare around a shape of half thickness {@code w} is seen. */
    static final String GLARE = """
        float glareEnd(float w) {
            return w > 0.0 ? w * 8.0 + 0.05 : 0.0;
        }
        """;
    /** One shadow ray to each light, and one from the air, at half size. */
    static final String TRACE = """
        uniform sampler2D uBlocks;
        layout(location = 0) out vec4 oFull;    // rgb: light on the surface, a: light in the air
        layout(location = 1) out vec4 oShown;   // the same with shadows

        bool solidAt(ivec3 c) {
            if (((c.x | c.y | c.z) & ~63) != 0) return false;
            int i = (c.y << 12) | (c.z << 6) | c.x;
            int w = i >> 5;
            int v = int(texelFetch(uBlocks, ivec2(w & 127, w >> 7), 0)[(i >> 3) & 3] * 255.0 + 0.5);
            return ((v >> (i & 7)) & 1) == 1;
        }

        // Walks the blocks between two camera-relative points.
        float throughBlocks(vec3 from, vec3 to) {
            if (uGrid.w < 0.5) return 1.0;
            vec3 p = from + uGrid.xyz;
            vec3 d = to - from;
            float len = length(d);
            if (len < 1e-3) return 1.0;
            d /= len;
            ivec3 c = ivec3(floor(p)), e = ivec3(floor(to + uGrid.xyz));
            vec3 sg = vec3(d.x < 0.0 ? -1.0 : 1.0, d.y < 0.0 ? -1.0 : 1.0, d.z < 0.0 ? -1.0 : 1.0);
            vec3 inv = 1.0 / max(abs(d), vec3(1e-5));
            vec3 side = (sg * (vec3(c) - p) + sg * 0.5 + 0.5) * inv;
            for (int k = 0; k < 56; k++) {
                if (c == e) return 1.0;
                float t = min(side.x, min(side.y, side.z));
                if (t > len) return 1.0;
                if (side.x == t) { side.x += inv.x; c.x += int(sg.x); }
                else if (side.y == t) { side.y += inv.y; c.y += int(sg.y); }
                else { side.z += inv.z; c.z += int(sg.z); }
                if (c != e && solidAt(c)) return 0.0;
            }
            return 1.0;
        }

        // The first block of the way on the screen: catches grass, fences, items and creatures.
        float throughScreen(vec3 p, vec3 to, float xi) {
            vec3 d = to - p;
            float len = length(d);
            d *= min(len * 0.85, 1.4) / max(len, 1e-3);
            for (int k = 0; k < 8; k++) {
                float s = (float(k) + xi) / 8.0;
                vec4 h = uVP * vec4(p + d * s * s, 1.0);
                if (h.w < 0.05) return 1.0;
                vec2 uv = h.xy / h.w * 0.5 + 0.5;
                if (uv != clamp(uv, 0.0, 1.0)) return 1.0;
                float gap = h.w - viewDepth(uv, depthAt(ivec2(uv * uScreen.xy)));
                if (gap > 0.03 + 0.006 * h.w && gap < 0.4) return 0.0;
            }
            return 1.0;
        }

        vec3 ball(float a, float b) {
            float z = a * 2.0 - 1.0, r = sqrt(max(1.0 - z * z, 0.0));
            return vec3(r * cos(b * 2.0 * PI), z, r * sin(b * 2.0 * PI));
        }

        void main() {
            Lamp l = lampOf(vId);
            ivec2 px = ivec2(gl_FragCoord.xy) * 2;
            float z = depthAt(px);
            vec3 p = placeAt(px);
            float far = z <= 0.0 ? 512.0 : length(p);
            vec3 rd = dot(p, p) > 1e-12 ? normalize(p) : vec3(0.0, 0.0, -1.0);
            float k = uInfo.x + float(vId) * 7.0;

            vec3 full = vec3(0.0), shown = vec3(0.0);
            if (z > 0.0 && l.reach > 0.0) {
                vec3 n = faceAt(px, p);
                vec3 q = toPixel(p, n);
                // The noise is fixed to the block's pixels, not to the screen.
                vec3 cell = square(n) ? floor((q + uGrid.xyz) * 16.0 + abs(n) * 0.5) : vec3(px, 7.0);
                float r1 = fract(hash(cell) + k * 0.61803399);
                float r2 = fract(hash(cell + 17.0) + k * 0.75487767);
                float r3 = fract(hash(cell + 41.0) + k * 0.56984029);
                vec3 src;
                float e = thrown(l, q, n, r1, src);
                if (e > 1e-5) {
                    full = l.color * e;
                    float seen = 1.0;
                    if (l.shadow) {
                        vec3 from = q + n * (0.02 + 0.002 * far);
                        src += ball(r2, r3) * l.soft;
                        seen = throughBlocks(from, src);
                        if (seen > 0.0) seen = throughScreen(from, src, r2);
                    }
                    shown = full * seen;
                }
            }

            float airFull = 0.0, airShown = 0.0;
            if (l.haze > 0.0 && l.reach > 0.0) {
                vec3 c = nearRay(l, rd);
                float at;
                airFull = airlight(l, rd, far, c, grain(gl_FragCoord.xy, mod(k, 64.0)), at);
                airShown = airFull;
                if (l.shadow && airFull > 1e-5) airShown *= throughBlocks(rd * at, onLamp(l, rd * at));
            }
            // Keep 256 stacked lights under RGBA16_FLOAT max (65504) while preserving shown / full.
            const float PER_LIGHT_MAX = 240.0;
            float peak = max(full.r, max(full.g, full.b));
            if (peak > PER_LIGHT_MAX) {
                float sc = PER_LIGHT_MAX / peak;
                full *= sc;
                shown *= sc;
            }
            if (airFull > PER_LIGHT_MAX) {
                float sc = PER_LIGHT_MAX / airFull;
                airFull = PER_LIGHT_MAX;
                airShown *= sc;
            }
            oFull = clamp(vec4(full, airFull), vec4(0.0), vec4(PER_LIGHT_MAX));
            oShown = clamp(vec4(shown, airShown), vec4(0.0), oFull);
        }
        """;

    /** The full light, without shadows, and the glowing shapes, at full size. */
    static final String DRAW = """
        layout(location = 0) out vec4 oSurface; // rgb: light on the surface, a: light taken from it
        layout(location = 1) out vec4 oAir;     // rgb: light in the air, a: light taken from it
        layout(location = 2) out vec4 oCore;    // rgb: the shapes themselves, a: light taken by them

        const float PER_LIGHT_MAX = 240.0;

        // Three steps from the hot middle to the edge.
        float bands(float x) {
            return x < 0.45 ? 1.0 : (x < 0.8 ? 0.5 : 0.22);
        }

        #ifdef LIGHT_EXT
        // Smooth C1 falloff from 1 at the middle to 0 at the edge (LIGHT_SOFT_EDGE).
        float softBands(float x) {
            float u = clamp(1.0 - x * x, 0.0, 1.0);
            return u * u;
        }
        #endif

        // How much of a pixel `fw` blocks wide is within `w` of a shape at distance `d`.
        float cover(float d, float w, float fw) {
            return clamp((w - d) / fw + 0.5, 0.0, 1.0) * min(1.0, 2.0 * w / fw);
        }

        float lump(vec3 p) {
            vec3 i = floor(p), f = p - i;
            f = f * f * (3.0 - 2.0 * f);
            vec4 a = vec4(hash(i), hash(i + vec3(1, 0, 0)), hash(i + vec3(0, 1, 0)), hash(i + vec3(1, 1, 0)));
            vec4 b = vec4(hash(i + vec3(0, 0, 1)), hash(i + vec3(1, 0, 1)), hash(i + vec3(0, 1, 1)), hash(i + vec3(1, 1, 1)));
            a = mix(a, b, f.z);
            a.xy = mix(a.xy, a.zw, f.y);
            return mix(a.x, a.y, f.x);
        }

        // A big body is not one flat light: it boils. Bright veins, darker cells between them.
        float boil(vec3 p, float speed) {
            float t = uInfo.y * speed;
            float n = lump(p * 2.3 + vec3(0.0, -t, t * 0.6)) * 0.6 + lump(p * 5.9 + vec3(t * 0.9, t * 1.7, 0.0)) * 0.4;
            n = 1.0 - abs(n * 2.0 - 1.0);
            return floor(n * n * 5.0 + 0.5) / 5.0;
        }

        float sdLine(vec2 p, vec2 a, vec2 b) {
            vec2 d = b - a;
            return length(p - a - d * clamp(dot(p - a, d) / max(dot(d, d), 1e-8), 0.0, 1.0));
        }

        #ifdef LIGHT_EXT
        // Exact parameter in [0, 1] minimizing |p0 + s * pd| / mix(r0, r1, s) for r0 >= r1 >= 0.
        // The quadratic terms in the derivative cancel, leaving one linear root (round cone).
        float taperParam(float A, float B, float C, float C1, float dd, float r0, float r1) {
            float k = r0 - r1;
            float denom = A * r0 + B * k;
            if (denom > max(1e-8 * dd * r0, 1e-20)) {
                return clamp(-(B * r0 + C * k) / denom, 0.0, 1.0);
            }
            return C * r1 * r1 <= C1 * r0 * r0 ? 0.0 : 1.0;
        }

        // Closest parameter s in [0, 1] along a calm or joined beam, plus the frontmost ray
        // entry into the swept-sphere capsule so end-on beams stay solid in front of terrain.
        float beamParam(
            Lamp l, vec3 rd, out bool tClamped, out bool hasEntry, out float tEntry, out float tFront
        ) {
            vec3 d = l.b - l.a;
            float dd = max(dot(d, d), 1e-8);
            float ta = dot(l.a, rd);
            float dr = dot(d, rd);
            float tb = ta + dr;
            vec3 p0 = l.a - rd * ta;
            vec3 pd = d - rd * dr;
            float A = dot(pd, pd);
            float B = dot(p0, pd);
            float C = dot(p0, p0);
            float r0 = l.width;
            float r1 = l.taper < 1.0 ? l.width * l.taper : r0;
            float k = r0 - r1;

            float s;
            if (k > 0.0) {
                vec3 p1 = p0 + pd;
                s = taperParam(A, B, C, dot(p1, p1), dd, r0, r1);
            } else {
                float sPar = abs(dr) > 1e-6 ? clamp((0.05 - ta) / dr, 0.0, 1.0) : 0.0;
                float sRaw = A > 1e-8 * dd ? clamp(-B / A, 0.0, 1.0) : sPar;
                s = mix(sPar, sRaw, smoothstep(1e-6 * dd, 1e-4 * dd, A));
            }
            tClamped = false;
            if (ta + s * dr < 0.05 && max(ta, tb) > 0.05 && abs(dr) > 1e-6) {
                s = clamp((0.05 - ta) / dr, 0.0, 1.0);
                tClamped = true;
            }

            hasEntry = false;
            tEntry = 0.0;
            tFront = 0.0;
            float qa = A - k * k;
            float qb = B + r0 * k;
            float qc = C - r0 * r0;
            float lo = 1.0;
            float hi = 0.0;
            if (qa > 1e-12) {
                float disc = qb * qb - qa * qc;
                if (disc >= 0.0) {
                    float rt = sqrt(disc);
                    lo = max((-qb - rt) / qa, 0.0);
                    hi = min((-qb + rt) / qa, 1.0);
                }
            } else if (qa < -1e-12) {
                float disc = qb * qb - qa * qc;
                if (disc <= 0.0) {
                    lo = 0.0;
                    hi = 1.0;
                } else {
                    // Since r0 - k * s >= 0 on [0, 1], the upper root is >= r0 / k >= 1.
                    lo = 0.0;
                    hi = min((-qb + sqrt(disc)) / qa, 1.0);
                }
            } else if (qb > 1e-12) {
                lo = 0.0;
                hi = min(-qc / (2.0 * qb), 1.0);
            } else if (qb < -1e-12) {
                lo = max(-qc / (2.0 * qb), 0.0);
                hi = 1.0;
            } else if (qc <= 0.0) {
                lo = 0.0;
                hi = 1.0;
            }
            if (lo <= hi) {
                float sNear = dr >= 0.0 ? lo : hi;
                float sFar = dr >= 0.0 ? hi : lo;
                float tNear = ta + sNear * dr;
                float tFar = ta + sFar * dr;
                if (tFar > 0.0) {
                    if (tNear < 0.05 && tFar > 0.05 && abs(dr) > 1e-6) {
                        sNear = clamp((0.05 - ta) / dr, lo, hi);
                        tNear = ta + sNear * dr;
                    }
                    if (tNear > 0.0) {
                        vec3 qNear = p0 + pd * sNear;
                        float wNear = r0 - k * sNear;
                        float rNear = sqrt(max(wNear * wNear - dot(qNear, qNear), 0.0));
                        hasEntry = true;
                        tFront = tNear;
                        tEntry = tNear - rNear;
                    }
                }
            }
            return s;
        }

        // Conservative bounding-sphere test to skip distant earlier segments in a LIGHT_JOIN run.
        bool mayTouchRay(int k, int kKind, vec4 v0, vec4 v1, vec3 rd) {
            float kw = clamp(v0.w, 0.0, 65000.0);
            float rad = glareEnd(kw);
            vec3 sc = v0.xyz;
            if (kKind == 1) {
                sc += v1.xyz * 0.5;
                rad += length(v1.xyz) * 0.5;
            } else if (kKind == 2) {
                vec3 kn = uL[k * 6 + 2].xyz;
                vec4 ks = uL[k * 6 + 3];
                vec3 kup = cross(kn, v1.xyz);
                vec3 ka = v0.xyz + v1.xyz * ks.x + kup * ks.y;
                vec3 kb = v0.xyz + v1.xyz * ks.z + kup * ks.w;
                sc = (ka + kb) * 0.5;
                rad += length(kb - ka) * 0.5;
            } else if (kKind == 3) {
                vec3 kn = uL[k * 6 + 2].xyz;
                float kr = max(uL[k * 6 + 3].x, 0.0);
                rad += kr * max(length(v1.xyz), length(cross(kn, v1.xyz)));
            }
            float tc = dot(sc, rd);
            float sr = rad + 0.5 * max(tc + rad, 0.05) / uInfo.w + 0.0625;
            if (tc + sr <= 0.0) return false;
            vec3 perp = sc - rd * tc;
            return dot(perp, perp) <= sr * sr;
        }

        vec4 evalCore(Lamp l, vec3 c, bool inJoin, vec3 rd, float z, float far, vec3 surfN) {
            bool hasTaper = l.taper < 1.0 && l.kind >= 1 && l.kind <= 3;
            bool roundEnds = l.kind == 1 && (l.calm || inJoin);
            vec3 cCore = c;
            float sBeam = 0.0;
            bool tClamped = false;
            bool hasEntry = false;
            float tEntry = 0.0;
            float tFront = 0.0;
            float w = l.width;
            float wGlare = l.width;
            if (roundEnds) {
                sBeam = beamParam(l, rd, tClamped, hasEntry, tEntry, tFront);
                cCore = l.a + (l.b - l.a) * sBeam;
                if (hasTaper) {
                    wGlare = l.width * mix(1.0, l.taper, sBeam);
                }
            } else if (hasTaper) {
                if (l.kind == 3) {
                    vec3 cq = cCore - l.pos;
                    float ca = arcAngle(vec2(dot(cq, l.right), dot(cq, l.up)), l.path);
                    float ug = l.path.z > 1e-5 ? clamp((ca - l.path.y) / l.path.z, 0.0, 1.0) : 0.0;
                    wGlare = l.width * mix(1.0, l.taper, ug);
                } else {
                    vec3 ba = l.b - l.a;
                    float ug = clamp(dot(cCore - l.a, ba) / max(dot(ba, ba), 1e-8), 0.0, 1.0);
                    wGlare = l.width * mix(1.0, l.taper, ug);
                }
            }

            float t = dot(cCore, rd);       // where the ray passes it
            bool inside = (l.kind == 0 && dot(cCore, cCore) < l.width * l.width)
                || (roundEnds && dot(cCore, cCore) < wGlare * wGlare);
        #else
        vec4 evalCore(Lamp l, vec3 c, vec3 rd, float far) {
            float t = dot(c, rd);           // where the ray passes it
            bool inside = l.kind == 0 && dot(c, c) < l.width * l.width;
        #endif
            if (inside) t = max(t, 0.05);   // the eye is in it: it is on all sides
            float d = 1e3;                  // distance to its middle line, on whole pixels
            vec3 cell = vec3(0.0);          // which of its own pixels this is
            float fw;
            vec3 skin = vec3(0.0);          // place on the surface of a big body, one across
            float tight = 0.02 + 0.002 * far;
        #ifdef LIGHT_EXT
            float contact = 1.0;
            float tMin = hasEntry ? min(t - l.width, tEntry) : (t - l.width);
        #endif
            if (l.kind >= 2) {
                float den = dot(rd, l.normal);
                float h = abs(den) > 1e-4 ? dot(l.pos, l.normal) / den : -1.0;
                if (h > 0.0 && h < far + tight) {
                    fw = h / uInfo.w;
                    float lod = l.pixel ? smoothstep(0.4, 0.9, fw * 16.0) : 1.0;
                    vec3 q = rd * h - l.pos;
                    vec2 xy = vec2(dot(q, l.right), dot(q, l.up));
                    cell = vec3(floor(xy * 16.0), 3.0);
                    xy = mix((cell.xy + 0.5) / 16.0, xy, lod);
                    if (l.kind == 2) {
        #ifdef LIGHT_EXT
                        if (hasTaper) {
                            vec2 p0 = l.path.xy - xy;
                            vec2 pd = l.path.zw - l.path.xy;
                            vec2 p1 = p0 + pd;
                            float A = dot(pd, pd);
                            float r0 = l.width;
                            float r1 = l.width * l.taper;
                            float u = taperParam(A, dot(p0, pd), dot(p0, p0), dot(p1, p1), max(A, 1e-8), r0, r1);
                            d = length(p0 + pd * u);
                            w = mix(r0, r1, u);
                        } else {
                            d = sdLine(xy, l.path.xy, l.path.zw);
                        }
        #else
                        d = sdLine(xy, l.path.xy, l.path.zw);
        #endif
                    } else {
                        float a = arcAngle(xy, l.path);
                        d = length(xy - l.path.x * vec2(cos(a), sin(a)));
        #ifdef LIGHT_EXT
                        if (hasTaper) {
                            float u = l.path.z > 1e-5 ? clamp((a - l.path.y) / l.path.z, 0.0, 1.0) : 0.0;
                            w = l.width * mix(1.0, l.taper, u);
                        }
        #endif
                    }
        #ifdef LIGHT_EXT
                    if (l.contact && z > 0.0) {
                        // Marks lying flat on a surface keep full brightness; planar shapes
                        // slicing across terrain soften using the existing depth read.
                        float nlen = length(l.normal);
                        if (nlen > 1e-5 && dot(surfN, surfN) > 0.25) {
                            float aligned = abs(dot(surfN, l.normal / nlen));
                            float cut = 1.0 - smoothstep(0.5, 0.85, aligned);
                            float soft = smoothstep(-tight, max(w, 0.125), far - h);
                            contact = mix(1.0, soft, cut);
                        }
                    }
        #endif
                }
                fw = max(h, 0.05) / uInfo.w;
        #ifdef LIGHT_EXT
            } else if (inside || (t > 0.0 && tMin < far)) {
                float tFw = hasEntry ? min(t, tFront) : t;
                fw = tFw / uInfo.w;
                float lod = l.pixel ? smoothstep(0.4, 0.9, fw * 16.0) : 1.0;
                vec3 q = rd * t - cCore;
        #else
            } else if (inside || (t > 0.0 && t - l.width < far)) {
                fw = t / uInfo.w;
                float lod = l.pixel ? smoothstep(0.4, 0.9, fw * 16.0) : 1.0;
                vec3 q = rd * t - c;
        #endif
                if (l.kind == 0) {
                    // A flat sprite that faces the eye.
                    float plen = length(l.pos);
                    vec3 f = plen > 1e-5 ? l.pos / plen : rd;
                    vec3 r = normalize(cross(f, abs(f.y) > 0.99 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0)));
                    vec2 xy = vec2(dot(q, r), dot(q, cross(r, f)));
                    cell = vec3(floor(xy * 16.0), 5.0);
                    vec2 on = (floor(xy * 16.0 / max(1.0, l.width)) + 0.5) / 16.0 * max(1.0, l.width) / l.width;
                    skin = r * on.x + cross(r, f) * on.y - f * sqrt(max(1.0 - dot(on, on), 0.0));
                    d = length(mix((cell.xy + 0.5) / 16.0, xy, lod));
                    // Seen flat, a ray at a right angle to the orb looks like one through its middle.
                    float edge = l.width + 0.05 + fw;
                    if (dot(q, q) > 2.0 * edge * edge) d = 1e3;
        #ifdef LIGHT_EXT
                } else if (roundEnds) {
                    vec3 ba = l.b - l.a;
                    float blen = length(ba);
                    vec3 dir = blen > 1e-5 ? ba / blen : vec3(1.0, 0.0, 0.0);
                    float along = sBeam * blen;
                    float r0 = l.width;
                    float r1 = hasTaper ? l.width * l.taper : r0;
                    w = wGlare;
                    if (lod >= 1.0) {
                        d = length(q);
                        vec3 sVec = cross(dir, rd);
                        float slen = length(sVec);
                        float qSide = slen > 1e-4 ? dot(q, sVec) / slen : d;
                        cell = vec3(floor(vec2(along, qSide) * 16.0), 9.0);
                        skin = vec3(qSide / max(w, 1e-4) * 0.8, floor(along * 2.0) * 0.14 - uInfo.y * 9.0, 4.0);
                    } else {
                        // Anchor the end-on check to the beam's nearest point to the eye so a beam
                        // seen end-on right next to the camera uses one steady Cartesian 1/16 grid.
                        vec3 cNear = onLine(vec3(0.0), l.a, l.b);
                        float cNearLen = length(cNear);
                        vec3 fView = cNearLen > 1e-5 ? cNear / cNearLen : dir;
                        float viewSin = length(cross(dir, fView));
                        vec3 sVec = cross(dir, rd);
                        float slen = length(sVec);
                        float gridSin = min(viewSin, slen);
                        float dEnd = 0.0;
                        vec2 endCell = vec2(0.0);
                        float endX = 0.0;
                        if (gridSin < 0.25) {
                            vec3 ref = abs(dir.y) > 0.9 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
                            vec3 b0 = normalize(cross(dir, ref));
                            vec3 b1 = cross(dir, b0);
                            vec2 raw = vec2(dot(q, b0), dot(q, b1));
                            float rLen = length(raw);
                            float qLen = length(q);
                            vec2 endXy = rLen > 1e-6 ? raw * (qLen / rLen) : vec2(qLen, 0.0);
                            endCell = floor(endXy * 16.0);
                            dEnd = length(mix((endCell + 0.5) / 16.0, endXy, lod));
                            endX = endXy.x;
                        }
                        float dSide = dEnd;
                        float wSide = w;
                        vec2 sideCell = endCell;
                        float qSide = endX;
                        if (gridSin > 0.05) {
                            vec3 side = sVec / slen;
                            vec3 ax = cross(rd, side);
                            qSide = dot(q, side);
                            float qAx = dot(q, ax);
                            if (hasTaper && blen > 1e-5 && !tClamped) {
                                vec3 p0 = l.a - rd * dot(l.a, rd);
                                vec3 pd = ba - rd * dot(ba, rd);
                                float sAxis = clamp(-dot(p0, pd) / max(dot(pd, pd), 1e-16), 0.0, 1.0);
                                vec3 qAxis = -(p0 + pd * sAxis);
                                vec2 uv = vec2(sAxis * blen + dot(qAxis, ax), dot(qAxis, side));
                                sideCell = floor(uv * 16.0);
                                vec2 puv = (sideCell + 0.5) / 16.0;
                                vec2 p1 = vec2(blen - puv.x, -puv.y);
                                float b2 = blen * blen;
                                float s2 = taperParam(b2, -puv.x * blen, dot(puv, puv), dot(p1, p1), max(b2, 1e-8), r0, r1);
                                dSide = mix(length(vec2(puv.x - s2 * blen, puv.y)), length(q), lod);
                                wSide = mix(mix(r0, r1, s2), w, lod);
                            } else if (hasTaper && tClamped) {
                                vec2 uv = vec2(along + qAx, qSide);
                                sideCell = floor(uv * 16.0);
                                float py = mix((sideCell.y + 0.5) / 16.0, qSide, lod);
                                dSide = length(vec2(qAx, py));
                            } else {
                                vec2 uv = vec2(along + qAx, qSide);
                                sideCell = floor(uv * 16.0);
                                vec2 puv = mix((sideCell + 0.5) / 16.0, uv, lod);
                                float pOver = tClamped ? qAx : (puv.x - clamp(puv.x, 0.0, blen));
                                dSide = length(vec2(pOver, puv.y));
                            }
                        }
                        float gBlend = smoothstep(0.05, 0.25, gridSin);
                        d = mix(dEnd, dSide, gBlend);
                        w = mix(w, wSide, gBlend);
                        cell = vec3(gridSin < 0.15 ? endCell : sideCell, 9.0);
                        skin = vec3(qSide / max(w, 1e-4) * 0.8, floor(along * 2.0) * 0.14 - uInfo.y * 9.0, 4.0);
                    }
                    if (hasTaper && !inside && !l.contact) {
                        float tCull = hasEntry ? min(t - w, tEntry) : (t - w);
                        if (tCull >= far) d = 1e3;
                    }
        #endif
                } else {
                    vec3 ba = l.b - l.a;
                    float blen = length(ba);
                    vec3 dir = blen > 1e-5 ? ba / blen : vec3(1.0, 0.0, 0.0);
        #ifdef LIGHT_EXT
                    float along = dot(cCore - l.a, dir);
        #else
                    float along = dot(c - l.a, dir);
        #endif
                    vec3 s = cross(dir, rd);
                    float off = dot(q, s) / max(length(s), 1e-4);
                    cell = vec3(floor(vec2(along, off) * 16.0), 9.0);
        #ifdef LIGHT_EXT
                    if (hasTaper) {
                        float uAlong = mix((cell.x + 0.5) / 16.0, along, lod);
                        w = l.width * mix(1.0, l.taper, clamp(uAlong / max(blen, 1e-5), 0.0, 1.0));
                    }
                    float skinW = hasTaper ? max(w, 1e-4) : l.width;
                    skin = vec3(off / skinW * 0.8, floor(along * 2.0) * 0.14 - uInfo.y * 9.0, 4.0);
        #else
                    skin = vec3(off / l.width * 0.8, floor(along * 2.0) * 0.14 - uInfo.y * 9.0, 4.0);
        #endif
                    d = abs(mix((cell.y + 0.5) / 16.0, off, lod));
                    float over = length(q) * length(q) - off * off;
        #ifdef LIGHT_EXT
                    if (over > w * w) d = 1e3;
                    if (hasTaper && !inside && !l.contact && t - w >= far) d = 1e3;
                }
                if (l.contact && z > 0.0) {
                    float rDepth = sqrt(max(w * w - d * d, 0.0));
                    float tHit = hasEntry ? min(t - rDepth, tEntry) : (t - rDepth);
                    contact = smoothstep(tHit, tHit + max(2.0 * rDepth, 0.125), far);
                }
        #else
                    if (over > l.width * l.width) d = 1e3;
                }
        #endif
            } else {
                fw = 0.01;
            }

            float seed = hash(cell + 11.0);
            float lodAll = l.pixel ? smoothstep(0.4, 0.9, fw * 16.0) : 1.0;
        #ifdef LIGHT_EXT
            float body = 0.0;
            if (hasTaper ? (w > 1e-6) : (w > 0.0)) {
                float cov = mix(d <= w ? 1.0 : 0.0, cover(d, w, fw), lodAll);
                float prof = l.softEdge ? softBands(d / (w + 0.5 * fw * lodAll)) : bands(d / w);
                body = cov * prof * ((l.pixel && !l.calm) ? 0.86 + 0.28 * seed : 1.0);
            }
            float postMul = 1.0;
            if (l.fade > 0.0) {
                if (l.evenFade) {
                    postMul *= 1.0 - l.fade;
                } else {
                    // Pixels go one by one, and flare up just before.
                    float left = seed - l.fade;
                    body *= left < 0.0 ? 0.0 : 1.0 + 1.8 * (1.0 - smoothstep(0.0, 0.16, left));
                }
            }
            if (l.contact) {
                postMul *= contact;
            }

            float near;
            float nearGlare;
            if (l.calm) {
                // Smooth and monotonic in distance and width, with no jump at width 0.35.
                near = mix(smoothstep(0.05, 0.2, fw * uInfo.w), 1.0, smoothstep(0.1, 0.35, w));
                float tGlareDist = max(hasEntry ? min(t, tFront) : t, 0.05);
                nearGlare = mix(smoothstep(0.05, 0.2, tGlareDist), 1.0, smoothstep(0.1, 0.35, wGlare));
            } else {
                // A spark that flies past the eye must not fill the picture.
                near = l.width >= 0.35 ? 1.0 : smoothstep(4.0, 10.0, fw * uInfo.w / max(l.width, 0.03125));
                nearGlare = near;
            }
            body *= near;

            // Glare: what the eye spreads around something this bright.
            float glare = 0.0;
            if (hasTaper ? (wGlare > 1e-6) : (wGlare > 0.0)) {
                float off = inside ? 0.0 : (roundEnds ? length(cCore - rd * t) : sqrt(max(dot(cCore, cCore) - t * t, 0.0)));
                float gDen = (hasTaper ? max(wGlare, fw * 0.25) : wGlare) + off * 1.6;
                float g = wGlare / gDen;
                float tOpen = hasEntry ? min(t, tFront) : t;
                float open = smoothstep(-0.25, 0.1, far - tOpen) * step(0.0, tOpen);
                float gEnd = glareEnd(wGlare);
                float rim = clamp(1.0 - off * off / (gEnd * gEnd), 0.0, 1.0);
                glare = g * g * g * 0.16 * rim * rim * (1.0 - l.fade) * open * nearGlare;
            }

            if (l.glow < 0.0) {
                return vec4(0.0, 0.0, 0.0, clamp(-l.glow * (body * postMul + glare), 0.0, PER_LIGHT_MAX));
            }
            // Its veins stay hot and the cells between them show its color.
            float big = l.calm ? 0.0 : smoothstep(0.35, 0.8, l.width) * step(float(l.kind), 1.5);
        #else
            float cov = mix(d <= l.width ? 1.0 : 0.0, cover(d, l.width, fw), lodAll);
            float body = cov * bands(d / l.width) * (l.pixel ? 0.86 + 0.28 * seed : 1.0);
            if (l.fade > 0.0) {
                // Pixels go one by one, and flare up just before.
                float left = seed - l.fade;
                body *= left < 0.0 ? 0.0 : 1.0 + 1.8 * (1.0 - smoothstep(0.0, 0.16, left));
            }

            // A spark that flies past the eye must not fill the picture.
            float near = l.width >= 0.35 ? 1.0 : smoothstep(4.0, 10.0, fw * uInfo.w / max(l.width, 0.03125));
            body *= near;

            // Glare: what the eye spreads around something this bright.
            float off = inside ? 0.0 : sqrt(max(dot(c, c) - t * t, 0.0));
            float g = l.width / (l.width + off * 1.6);
            float open = smoothstep(-0.25, 0.1, far - t) * step(0.0, t);
            float rim = clamp(1.0 - off * off / (glareEnd(l.width) * glareEnd(l.width)), 0.0, 1.0);
            float glare = g * g * g * 0.16 * rim * rim * (1.0 - l.fade) * open * near;

            if (l.glow < 0.0) {
                return vec4(0.0, 0.0, 0.0, clamp(-l.glow * (body + glare), 0.0, PER_LIGHT_MAX));
            }
            // Its veins stay hot and the cells between them show its color.
            float big = smoothstep(0.35, 0.8, l.width) * step(float(l.kind), 1.5);
        #endif
            if (big > 0.0) body *= mix(1.0, 0.16 + 1.1 * boil(skin * (1.0 + 0.35 * min(l.width, 6.0)), 0.5), big);
            float hot = max(0.0, max(l.color.r, max(l.color.g, l.color.b)));
            // The hot middle is brighter in every channel but keeps its hue: orange goes to gold.
        #ifdef LIGHT_EXT
            float hotMix = l.softEdge ? smoothstep(0.45, 0.95, body) : step(0.8, body);
            vec3 tint = mix(l.color, sqrt(max(l.color * hot, vec3(0.0))), 0.7 * hotMix);
            body *= postMul;
        #else
            vec3 tint = mix(l.color, sqrt(max(l.color * hot, vec3(0.0))), 0.7 * step(0.8, body));
        #endif
            return vec4(clamp(l.glow * (tint * body + l.color * glare), vec3(0.0), vec3(PER_LIGHT_MAX)), 0.0);
        }

        void main() {
            Lamp l = lampOf(vId);
            ivec2 px = ivec2(gl_FragCoord.xy);
            float z = depthAt(px);
            vec3 p = placeAt(px);
            float far = z <= 0.0 ? 512.0 : length(p);
            vec3 rd = dot(p, p) > 1e-12 ? normalize(p) : vec3(0.0, 0.0, -1.0);
            bool takes = l.power < 0.0;

        #ifdef LIGHT_EXT
            int lightCount = clamp(int(uInfo.z), 0, 256);
            bool joinsPrev = false;
            if (l.join && vId > 0 && l.kind < 4) {
                joinsPrev = (int(uL[(vId - 1) * 6 + 5].w) & 255) < 4;
            }
            bool nextJoins = false;
            if (vId + 1 < lightCount && l.kind < 4) {
                int nb = int(uL[(vId + 1) * 6 + 5].w);
                nextJoins = (nb & 16384) != 0 && (nb & 255) < 4;
            }
            bool inJoin = joinsPrev || nextJoins;
            bool hasCore = l.width > 0.0 && l.glow != 0.0;

            // Dynamically uniform across each 2x2 quad (depends only on flat vId and LightUbo).
            // Gives planar LIGHT_CONTACT a surface normal with zero extra depth reads.
            vec3 surfN = vec3(0.0);
            if (hasCore && ((l.contact && l.kind >= 2) || joinsPrev)) {
                vec3 dpdx = dFdx(p);
                vec3 dpdy = dFdy(p);
                float maxStep = clamp(6.0 * far / uInfo.w, 0.05, 0.5);
                if (z > 0.0 && dot(dpdx, dpdx) < maxStep * maxStep && dot(dpdy, dpdy) < maxStep * maxStep) {
                    vec3 cn = cross(dpdx, dpdy);
                    float clen = length(cn);
                    if (clen > 1e-10) surfN = cn / clen;
                }
            }
        #endif

            oSurface = vec4(0.0);
            if (z > 0.0 && l.power != 0.0 && l.reach > 0.0) {
                vec3 n = faceAt(px, p);
                vec3 src;
                float e = thrown(l, toPixel(p, n), n, 0.5, src);
                oSurface = takes ? vec4(0.0, 0.0, 0.0, e) : vec4(l.color * e, 0.0);
            }

            vec3 c = nearRay(l, rd);
            oAir = vec4(0.0);
            if (l.haze > 0.0 && l.power != 0.0 && l.reach > 0.0) {
                float at;
                float e = airlight(l, rd, far, c, 0.5, at);
                oAir = takes ? vec4(0.0, 0.0, 0.0, e) : vec4(l.color * e, 0.0);
            }
            oSurface = clamp(oSurface, vec4(0.0), vec4(PER_LIGHT_MAX));
            oAir = clamp(oAir, vec4(0.0), vec4(PER_LIGHT_MAX));

            oCore = vec4(0.0);
        #ifdef LIGHT_EXT
            if (!hasCore) return;

            // Single evalCore call site avoids duplicating the inlined body in SPIR-V.
            // Under additive blending, emitting max(C_j - max_{k < j} C_k, 0) sums to
            // max_k C_k across the whole joined run without expanding any bounding box.
            // Re-read lampOf(k) so the full Lamp struct for vId does not stay live across the loop.
            bool canDiscard = l.power == 0.0 && (l.glow >= 0.0 || joinsPrev);
            vec4 mine = vec4(0.0);
            vec4 prevMax = vec4(0.0);
            for (int k = vId; k >= 0; k--) {
                bool isSelf = k == vId;
                int kBits = 0;
                if (!isSelf) {
                    int ki = k * 6;
                    vec4 kv5 = uL[ki + 5];
                    kBits = int(kv5.w);
                    int kKind = kBits & 255;
                    if (kKind >= 4) break;
                    vec4 kv0 = uL[ki];
                    if (kv0.w <= 0.0 || kv5.x == 0.0 || !mayTouchRay(k, kKind, kv0, uL[ki + 1], rd)) {
                        if ((kBits & 16384) == 0) break;
                        continue;
                    }
                }
                Lamp lk = lampOf(k);
                vec3 ck = isSelf ? c : (lk.kind == 1 ? lk.pos : nearRay(lk, rd));
                vec4 cur = evalCore(lk, ck, isSelf ? inJoin : true, rd, z, far, surfN);
                if (isSelf) {
                    mine = cur;
                    if (!joinsPrev || max(max(mine.r, mine.g), max(mine.b, mine.a)) < 1e-5) break;
                } else {
                    prevMax = max(prevMax, cur);
                    if (all(greaterThanEqual(prevMax, mine)) || (kBits & 16384) == 0) break;
                }
            }
            oCore = joinsPrev ? max(mine - prevMax, vec4(0.0)) : mine;
            // Most of a thin shape's rectangle is empty, and mixing nothing into three targets costs.
            if (canDiscard && max(max(oCore.r, oCore.g), max(oCore.b, oCore.a)) < 1e-5) discard;
        #else
            if (l.width <= 0.0 || l.glow == 0.0) return;
            oCore = evalCore(l, c, rd, far);
            // Most of a thin shape's rectangle is empty, and mixing nothing into three targets costs.
            if (l.glow >= 0.0 && l.power == 0.0 && max(oCore.r, max(oCore.g, oCore.b)) < 1e-5) discard;
        #endif
        }
        """;

    /** Joins this frame's shadows with those of the frames before. */
    static final String HISTORY = """
        uniform sampler2D uFull;
        uniform sampler2D uShown;
        uniform sampler2D uPast;
        layout(location = 0) out vec4 oRatio;

        vec4 ratioAt(ivec2 px) {
            px = clamp(px, ivec2(0), ivec2(uHalf.xy) - 1);
            vec4 f = clamp(texelFetch(uFull, px, 0), vec4(0.0), vec4(65000.0));
            vec4 s = clamp(texelFetch(uShown, px, 0), vec4(0.0), f);
            vec4 r = mix(vec4(1.0), clamp(s / max(f, vec4(1e-6)), 0.0, 1.0), step(vec4(2e-5), f));
            return clamp(r, vec4(0.0), vec4(1.0));
        }

        void main() {
            ivec2 px = ivec2(gl_FragCoord.xy);
            vec3 p = placeAt(px * 2);
            // All of a block pixel shares its rays, so look at the block pixels around, not at the
            // screen pixels: up close those are all the same one and would show no noise.
            int far = depthAt(px * 2) <= 0.0 ? 1 : int(clamp(uInfo.w / (32.0 * length(p)) + 0.5, 1.0, 32.0));
            vec4 mid = ratioAt(px), sum = vec4(0.0), sq = vec4(0.0);
            for (int y = -1; y <= 1; y++) {
                for (int x = -1; x <= 1; x++) {
                    vec4 r = ratioAt(px + ivec2(x, y) * far);
                    sum += r;
                    sq += r * r;
                }
            }
            vec4 mean = sum / 9.0;
            vec4 dev = sqrt(max(sq / 9.0 - mean * mean, 0.0));
            vec4 now = mix(mid, mean, vec4(vec3(far > 1 ? 0.0 : 0.4), 0.4));
            oRatio = now;
            if (uMove.w < 0.5) return;

            vec4 h = uPrevVP * vec4(p + uMove.xyz, 1.0);
            if (h.w < 0.05) return;
            vec2 uv = h.xy / h.w * 0.5 + 0.5;
            if (uv != clamp(uv, 0.0, 1.0)) return;
            // What the last frames say has to fit in what the pixels around show now.
            vec4 past = clamp(textureLod(uPast, uv, 0.0), mean - dev * 1.4 - 0.03, mean + dev * 1.4 + 0.03);
            oRatio = clamp(mix(past, now, 0.09), vec4(0.0), vec4(1.0));
        }
        """;

    /** Smooths the shadows along surfaces but not across their edges. */
    static final String SMOOTH = """
        uniform sampler2D uRatio;
        layout(location = 0) out vec4 oRatio;

        void main() {
            ivec2 px = ivec2(gl_FragCoord.xy);
            vec3 p = placeAt(px * 2);
            vec3 n = faceAt(px * 2, p);
            float dist = length(p);
            vec4 sum = vec4(0.0);
            vec2 weight = vec2(0.0);
            for (int y = -1; y <= 1; y++) {
                for (int x = -1; x <= 1; x++) {
                    ivec2 q = px + ivec2(x, y) * STEP;
                    if (q != clamp(q, ivec2(0), ivec2(uHalf.xy) - 1)) continue;
                    float k = (x == 0 ? 2.0 : 1.0) * (y == 0 ? 2.0 : 1.0);
                    // Off the plane of this surface means another surface.
                    float away = abs(dot(n, placeAt(q * 2) - p));
                    vec2 w = k * vec2(exp(-away * 24.0 / (1.0 + dist * 0.12)), 1.0);
                    vec4 r = texelFetch(uRatio, q, 0);
                    sum += vec4(r.rgb * w.x, r.a * w.y);
                    weight += w;
                }
            }
            oRatio = vec4(sum.rgb / weight.x, sum.a / weight.y);
        }
        """;

    /** Puts the light on the picture. */
    static final String BLEND = """
        uniform sampler2D uColor;
        uniform sampler2D uSurface;
        uniform sampler2D uAir;
        uniform sampler2D uCore;
        uniform sampler2D uRatio;
        layout(location = 0) out vec4 oColor;

        vec3 toLinear(vec3 c) {
            return mix(c / 12.92, pow(max((c + 0.055) / 1.055, vec3(0.0)), vec3(2.4)), step(vec3(0.04045), c));
        }

        vec3 toScreen(vec3 c) {
            return mix(c * 12.92, 1.055 * pow(max(c, vec3(0.0031308)), vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), c));
        }

        float luma(vec3 c) {
            return dot(c, vec3(0.2126, 0.7152, 0.0722));
        }

        const vec2 AROUND[8] = vec2[8](
            vec2(1.0, 0.0), vec2(-1.0, 0.0), vec2(0.0, 1.0), vec2(0.0, -1.0),
            vec2(0.5, 0.5), vec2(-0.5, 0.5), vec2(0.5, -0.5), vec2(-0.5, -0.5)
        );

        // Where a pixel's light comes from when lenses bend it, in blocks off the straight way.
        // xy: shift on the screen.
        vec2 bent(vec2 uv, float z) {
            vec2 sum = vec2(0.0);
            vec3 p = placeOf(uv, max(z, 1e-6));
            float far = z <= 0.0 ? 1e4 : length(p);
            vec3 rd = normalize(p);
            for (int i = 0; i < 4; i++) {
                int id = int(uLens[i]);
                if (id < 0) break;
                vec4 a = uL[id * 6], s = uL[id * 6 + 5];
                float t = dot(a.xyz, rd);
                if (t < 0.2 || t > far + a.w * 0.5) continue;
                vec3 o = rd * t - a.xyz;
                float d = max(length(o), 1e-3);
                float x = (d - a.w) / max(s.y, 1e-3);
                float w = s.x * exp(-x * x);
                if (abs(w) < 1e-3) continue;
                vec4 h = uVP * vec4(rd * t - o / d * w, 1.0);
                if (h.w > 0.05) sum += h.xy / h.w * 0.5 + 0.5 - uv;
            }
            // Bends die out at the edge of the picture: there is nothing to see beyond it.
            vec2 e = min(uv, 1.0 - uv);
            return sum * smoothstep(0.0, 0.06, min(e.x, e.y));
        }

        // The surface's own color. The picture has the game's light in it already, so divide by how
        // bright the surface is around here; what is left is the texture.
        vec3 ownColor(ivec2 px, vec3 lin, float depth) {
            float r = clamp(uInfo.w * 0.75 / depth, 3.0, 90.0);
            float sum = luma(lin), weight = 1.0;
            for (int i = 0; i < 8; i++) {
                ivec2 q = clamp(px + ivec2(AROUND[i] * r), ivec2(0), ivec2(uScreen.xy) - 1);
                float z = viewDepth((vec2(q) + 0.5) * uScreen.zw, depthAt(q));
                float w = exp(-abs(z - depth) * 3.0 / (1.0 + depth * 0.15));
                sum += luma(toLinear(texelFetch(uColor, q, 0).rgb)) * w;
                weight += w;
            }
            float around = sum / weight;
            return min((lin + 0.0025) / (around + 0.0035) * 0.3, vec3(0.9));
        }

        // Reads the half-size shadows at the block pixel's middle, from the same surface only.
        vec3 shadowAt(vec3 p, vec3 n, vec2 uv) {
            vec4 h = uVP * vec4(toPixel(p, n), 1.0);
            vec2 at = h.w > 0.05 ? h.xy / h.w * 0.5 + 0.5 : uv;
            if (at != clamp(at, 0.0, 1.0)) at = uv;
            vec2 f = at * uHalf.xy - 0.5;
            ivec2 b = ivec2(floor(f));
            f -= vec2(b);
            vec3 sum = vec3(0.0);
            float weight = 0.0;
            for (int i = 0; i < 4; i++) {
                ivec2 o = ivec2(i & 1, i >> 1);
                ivec2 q = clamp(b + o, ivec2(0), ivec2(uHalf.xy) - 1);
                vec2 k = mix(1.0 - f, f, vec2(o));
                float w = (k.x * k.y + 1e-3) * (exp(-abs(dot(n, placeAt(q * 2) - p)) * 30.0) + 1e-4);
                sum += texelFetch(uRatio, q, 0).rgb * w;
                weight += w;
            }
            return sum / weight;
        }

        void main() {
            ivec2 px = ivec2(gl_FragCoord.xy);
            vec4 surf = texelFetch(uSurface, px, 0);
            vec4 air = texelFetch(uAir, px, 0);
            vec4 core = texelFetch(uCore, px, 0);
            float all = max(max(surf.r, surf.g), max(surf.b, surf.a)) + max(max(air.r, air.g), max(air.b, air.a))
                + max(max(core.r, core.g), max(core.b, core.a));
            vec2 uv = (vec2(px) + 0.5) * uScreen.zw;
            float z = depthAt(px);
            vec2 off = uLens.x >= 0.0 ? bent(uv, z) : vec2(0.0);
            bool bends = dot(off * uScreen.xy, off * uScreen.xy) > 0.2;
            // Leave every pixel that no light touches exactly as the game drew it.
            if (!(all > 2e-4) && !bends) discard;

            vec4 src = texelFetch(uColor, px, 0);
            if (bends) {
                // Red is bent least and violet most, so strong bends have a seam of color.
                ivec2 top = ivec2(uScreen.xy) - 1;
                src.r = texelFetch(uColor, clamp(ivec2(clamp(uv + off * 0.90, 0.0, 1.0) * uScreen.xy), ivec2(0), top), 0).r;
                src.g = texelFetch(uColor, clamp(ivec2(clamp(uv + off, 0.0, 1.0) * uScreen.xy), ivec2(0), top), 0).g;
                src.b = texelFetch(uColor, clamp(ivec2(clamp(uv + off * 1.10, 0.0, 1.0) * uScreen.xy), ivec2(0), top), 0).b;
            }
            vec3 lin = toLinear(src.rgb);

            // What takes light out of the way to the eye takes the new light too.
            float through = exp(-max(air.a + core.a, 0.0));
            vec3 add = max(air.rgb, vec3(0.0)) * clamp(textureLod(uRatio, uv, 0.0).a, 0.0, 1.0) + max(core.rgb, vec3(0.0));
            if (z > 0.0 && max(surf.r, max(surf.g, surf.b)) > 1e-4) {
                vec3 p = placeOf(uv, z);
                vec3 n = faceAt(px, p);
                add += through * max(surf.rgb, vec3(0.0)) * clamp(shadowAt(p, n, uv), vec3(0.0), vec3(1.0)) * ownColor(px, lin, viewDepth(uv, z));
            }
            lin *= through * exp(-max(surf.a, 0.0));
            // Fills what is left up to white, so strong light goes white by itself and never clips.
            lin = 1.0 - (1.0 - lin) * exp(-max(add, vec3(0.0)));
            vec3 enc = toScreen(clamp(lin, 0.0, 1.0));
            float noise = grain(vec2(px), uInfo.x) + grain(vec2(px) + 47.0, uInfo.x) - 1.0;
            oColor = vec4(enc + noise / 255.0, src.a);
        }
        """;
}
