#version 450
layout(location = 0) in vec2 vUv;
layout(location = 1) in vec4 vColor;

layout(set = 0, binding = 1) uniform sampler2D u1;

layout(location = 0) out vec4 outColor;

void main() {
    outColor = texture(u1, vUv) * vColor;
#ifdef VFX_DASH
    // Dashes sit on the whole numbers of vUv.x / vUv.y. With the depth as a factor in both, the dashes are even on
    // the screen, with 1.0 in vUv.y they are even along the line.
    if (abs(fract(vUv.x / vUv.y) - 0.5) < 0.25) discard;
#endif
}