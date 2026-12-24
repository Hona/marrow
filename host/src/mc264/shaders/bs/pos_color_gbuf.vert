#version 450

// Vanilla-redirected untextured Position+Color G-buffer vertex shader (leashes, lines, etc.).
layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;

layout(set = 0, binding = 0, std140) uniform Projection {
    mat4 ProjMat;
};

layout(set = 0, binding = 1, std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(location = 0) out vec4 vColor;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vColor = Color;
}
