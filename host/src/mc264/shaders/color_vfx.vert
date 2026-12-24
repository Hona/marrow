#version 450
layout(location = 0) in vec3 inPos;
layout(location = 1) in vec2 inUv;
layout(location = 2) in vec4 inColor;

layout(set = 0, binding = 0, std140) uniform FrameUbo {
    mat4 viewProj;
    vec4 camPosFov;
    vec4 viewportTimePt;
    vec4 camRotRd;
    vec4 pad;
} u0;

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec4 vColor;

void main() {
    gl_Position = u0.viewProj * vec4(inPos, 1.0);
    vUv = inUv;
    vColor = inColor;
}