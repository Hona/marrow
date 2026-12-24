#version 450

// Alpha-tested shadow fragment shader paired with entity_shadow.vert.
layout(set = 0, binding = 2) uniform sampler2D Sampler0;

layout(location = 0) in vec2 vUv0;

void main() {
    if (texture(Sampler0, vUv0).a < 0.1) {
        discard;
    }
}
