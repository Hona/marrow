#version 450

// Minimal depth-only water prepass fragment shader (paired with water.vert in
// BS_TRANS_PASS_WATER_DEPTH mode, D32_FLOAT attachment only, no color output).
// water.vert collapses non-water quads outside clip space, so this stage only
// mirrors water.frag's reversed-Z waterMask discard (no BsFrame, BsLights, or SSR).
layout(set = 0, binding = 13) uniform sampler2D u13; // waterMask (nearest, clamp, R32F or 1x1 -1)

void main() {
    ivec2 wmSz = textureSize(u13, 0);
    if (wmSz.x > 1) {
        ivec2 px = clamp(ivec2(gl_FragCoord.xy), ivec2(0), wmSz - 1);
        float wmDepth = texelFetch(u13, px, 0).r;
        if (gl_FragCoord.z <= wmDepth) {
            discard;
        }
    }
}
