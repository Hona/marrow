#version 450

// Scissored reversed-Z depth-clear helper (clears dirty shadowAtlas cascade rect to 0.0).
// Paired with fullscreen.vert (gl_Position.z == 0.0), CompareOp.ALWAYS_PASS, writeDepth = true.
// Avoids writing gl_FragDepth so hardware Early-Z / Hi-Z stays enabled.
layout(early_fragment_tests) in;
void main() {
}
