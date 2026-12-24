#version 450
layout(location = 0) in vec2 vUv;
layout(location = 1) in vec3 vNormal;
layout(location = 2) in vec4 vTint;
layout(location = 3) in vec3 vWorldRel;

layout(set = 0, binding = 1) uniform sampler2D u1;

// Up to 16 camera-relative dynamic point lights (16 B header + 16 * 32 B = 528 B std140).
// Matches particle.DynamicLight: vec4(posRel, radius), vec4(color, intensity).
layout(set = 0, binding = 3, std140) uniform LightsUbo {
    uvec4 header; // x = active light count (0..16)
    vec4 data[32];
} u3;

layout(location = 0) out vec4 outColor;

void main() {
    vec3 n = normalize(vNormal);
    vec3 l0 = normalize(vec3(0.2, 1.0, -0.7));
    vec3 l1 = normalize(vec3(-0.2, 1.0, 0.7));
    vec3 lit = vec3(clamp(max(dot(n, l0), 0.0) * 0.6 + max(dot(n, l1), 0.0) * 0.35 + 0.38, 0.0, 1.0));
    uint cnt = min(u3.header.x, 16u);
    for (uint i = 0u; i < cnt; i++) {
        vec4 pr = u3.data[i * 2u];
        vec4 ci = u3.data[i * 2u + 1u];
        vec3 toL = pr.xyz - vWorldRel;
        float dist = length(toL);
        if (dist < pr.w && pr.w > 0.001) {
            float ndl = max(dot(n, toL / max(dist, 0.001)), 0.0);
            float att = 1.0 - (dist / pr.w);
            lit += ci.rgb * (ci.a * ndl * att * att);
        }
    }
    vec4 tex = texture(u1, vUv);
    outColor = vec4(tex.rgb * vTint.rgb * lit, tex.a * vTint.a);
}