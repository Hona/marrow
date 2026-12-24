#version 450

// Alpha-tested cutout terrain shadow fragment shader (paired with shadow_terrain.vert).
layout(set = 0, binding = 3) uniform sampler2D u3; // blockAtlas

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec3 vTint;
layout(location = 2) flat in uint vMatId;

void main() {
    if (texture(u3, vUv).a < 0.5) {
        discard;
    }
}
