#version 450
layout(location = 0) in vec4 aRect;   // RGBA32_FLOAT @0: (x, y, w, h) logical GUI px, top-left origin
layout(location = 1) in vec4 aUv;     // RGBA16_UNORM @16: (u0, v0, u1, v1)
layout(location = 2) in vec4 aColor;  // RGBA8_UNORM  @24: primary RGBA
layout(location = 3) in uvec4 aStyle; // RGBA8_UINT   @28: (radius_px, border_px, tex_layer, flags)
layout(location = 4) in vec4 aColor1; // RGBA8_UNORM  @32: secondary RGBA (gradient/glint)
layout(location = 5) in uvec4 aAux;   // RGBA8_UINT   @36: (aux0, aux1, aux2, aux3)
layout(location = 6) in uvec4 aClip;  // RGBA16_UINT  @40: (x0, y0, x1, y1) inline scissor

layout(push_constant) uniform UiPush {
    vec4 viewport; // (logical_w, logical_h, gui_scale, 0)
} pc;

layout(location = 0) out vec2 vLocal;
layout(location = 1) out vec2 vPos;
layout(location = 2) out vec2 vUv;
layout(location = 3) flat out vec2 vSize;
layout(location = 4) flat out vec4 vColor;
layout(location = 5) flat out vec4 vColor1;
layout(location = 6) flat out vec4 vStyle;
layout(location = 7) flat out vec4 vAux;
layout(location = 8) flat out vec4 vUvRect;
layout(location = 9) flat out vec4 vClip;

void main() {
    vec2 corner = vec2(float(gl_VertexIndex & 1), float((gl_VertexIndex >> 1) & 1));
    vec2 size = max(aRect.zw, vec2(0.0));
    vec2 pos = aRect.xy + corner * size;
    vec4 style = vec4(aStyle);
    vec4 aux = vec4(aAux);
    if ((aStyle.w & 1u) != 0u && aux.x > 0.0) {
        pos.x += (1.0 - corner.y) * aux.x;
    }
    vec2 vp = max(pc.viewport.xy, vec2(1.0));
    vec2 ndc = (pos / vp) * 2.0 - 1.0;
    // Renderpearl main color targets are bottom-up (ndc.y = +1 is top of screen).
    ndc.y = -ndc.y;
    gl_Position = vec4(ndc, 0.0, 1.0);

    vLocal = corner * size;
    vPos = pos;
    vUv = mix(aUv.xy, aUv.zw, corner);
    vSize = size;
    vColor = aColor;
    vColor1 = aColor1;
    vStyle = style;
    vAux = aux;
    vUvRect = aUv;
    vClip = vec4(aClip);
}