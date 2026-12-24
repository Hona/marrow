#version 450

// Suppresses non-shadow-casting redirected draws in the depth-only shadow pass.
void main() {
    discard;
}
