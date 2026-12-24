#version 450

// Zero-attribute, zero-binding degenerate vertex shader to suppress unwanted redirected draws.
void main() {
    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
}
