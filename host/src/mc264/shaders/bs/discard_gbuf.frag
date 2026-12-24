#version 450

// Suppresses redirected draws into the 4-MRT G-buffer pass (e.g. vanilla blob shadows).
layout(location = 0) out vec4 outGbuf0;
layout(location = 1) out vec4 outGbuf1;
layout(location = 2) out vec4 outGbuf2;
layout(location = 3) out vec4 outGbuf3;

void main() {
    outGbuf0 = vec4(0.0);
    outGbuf1 = vec4(0.0);
    outGbuf2 = vec4(0.0);
    outGbuf3 = vec4(0.0);
    discard;
}
