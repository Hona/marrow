#version 450

// Scissored reversed-Z depth-clear helper (clears cascade 0 of shadowAtlas to 0.0).
// Paired with fullscreen.vert, CompareOp.ALWAYS_PASS, writeDepth = true.
void main() {
    gl_FragDepth = 0.0;
}
