#version 450

// Suppresses redirected draws into a single-color-target pass.
layout(location = 0) out vec4 outColor;

void main() {
    outColor = vec4(0.0);
    discard;
}
