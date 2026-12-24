#version 450
layout(location = 0) in vec2 vUv;
layout(location = 1) in vec4 vColor;

layout(set = 0, binding = 1) uniform sampler2D u1;

layout(location = 0) out vec4 outColor;

void main() {
    outColor = texture(u1, vUv) * vColor;
}