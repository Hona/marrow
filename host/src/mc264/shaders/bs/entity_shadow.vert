#version 450

// Generic shadow vertex shader for any VertexFormat with Position (loc0) + UV0 (loc1).
layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;

layout(set = 0, binding = 0, std140) uniform Projection {
    mat4 ProjMat;
};

layout(set = 0, binding = 1, std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};

layout(location = 0) out vec2 vUv0;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position + ModelOffset, 1.0);
    vUv0 = UV0;
}
