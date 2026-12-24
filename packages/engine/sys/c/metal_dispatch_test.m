// Real-hardware smoke test for metal_dispatch.m (run on macOS with Metal GPU).
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include "metal_dispatch.h"

static const char *kMsl =
    "#include <metal_stdlib>\n"
    "using namespace metal;\n"
    "struct VOut { float4 pos [[position]]; };\n"
    "vertex VOut vs_main(uint vid [[vertex_id]], const device float2 *verts [[buffer(0)]]) {\n"
    "    VOut o; o.pos = float4(verts[vid], 0.0, 1.0); return o;\n"
    "}\n"
    "fragment float4 fs_main(constant float4 &color [[buffer(30)]]) {\n"
    "    return color;\n"
    "}\n";

int main(void) {
    assert(msys_mtl_ready() == 0);
    assert(msys_mtl_init() == MSYS_MTL_OK);
    assert(msys_mtl_ready() == 1);

    char name[128] = {0};
    assert(msys_mtl_device_name(name, sizeof(name)) > 0);
    printf("[metal_test] device=%s features=0x%x max_tex=%u max_buf=%llu\n",
           name, msys_mtl_features_mask(), msys_mtl_max_texture_size(),
           (unsigned long long)msys_mtl_max_buffer_length());

    // 1. Buffer write, GPU blit copy, overlap/usage/OOB checks, and fence wait.
    uint64_t buf = 0, ro = 0, f0 = 0;
    assert(msys_mtl_create_buffer(MSYS_MTL_BUF_COPY_SRC | MSYS_MTL_BUF_COPY_DST | MSYS_MTL_BUF_MAP_READ, 64, &buf) == MSYS_MTL_OK);
    assert(msys_mtl_create_buffer(MSYS_MTL_BUF_VERTEX, 64, &ro) == MSYS_MTL_OK);
    const uint8_t src[8] = { 11, 22, 33, 44, 55, 66, 77, 88 };
    assert(msys_mtl_write_buffer(ro, 0, src, 8) == MSYS_MTL_ERR_MISSING_USAGE);
    assert(msys_mtl_write_buffer(buf, 60, src, 8) == MSYS_MTL_ERR_OUT_OF_BOUNDS);
    assert(msys_mtl_write_buffer(buf, 0, src, 8) == MSYS_MTL_OK);
    assert(msys_mtl_copy_buffer(buf, 0, buf, 4, 8) == MSYS_MTL_ERR_OVERLAP);
    assert(msys_mtl_copy_buffer(buf, 0, buf, 32, 8) == MSYS_MTL_OK);
    assert(msys_mtl_create_fence(&f0) == MSYS_MTL_OK);
    assert(msys_mtl_submit() == MSYS_MTL_OK);
    int32_t sig = 0;
    assert(msys_mtl_wait_fence(f0, 5000000000ULL, &sig) == MSYS_MTL_OK && sig == 1);
    uint8_t dst[8] = {0};
    assert(msys_mtl_read_buffer(buf, 32, dst, 8) == MSYS_MTL_OK);
    assert(memcmp(src, dst, 8) == 0);
    printf("[metal_test] OK GPU blit copy_buffer + MTLSharedEvent fence\n");

    // 2. Compile real MSL shader and render a fullscreen triangle via draw_indexed_indirect (20 B).
    uint64_t lib = 0, pipe = 0;
    int32_t lrc = msys_mtl_create_msl_library(kMsl, strlen(kMsl), &lib);
    if (lrc != MSYS_MTL_OK) {
        char err[512] = {0}; msys_mtl_last_error(err, sizeof(err));
        fprintf(stderr, "MSL error: %s\n", err);
        return 1;
    }
    MsysMtlPipelineDesc pd = {0};
    pd.library_id = lib;
    pd.vertex_entry = "vs_main";
    pd.fragment_entry = "fs_main";
    pd.color_format = MSYS_MTL_FMT_RGBA8_UNORM;
    pd.write_mask = 0xFu;
    pd.push_const_bytes = 16;
    assert(msys_mtl_compile_pipeline(&pd, &pipe) == MSYS_MTL_OK);

    MsysMtlTextureDesc td = { MSYS_MTL_TEX_RENDER_ATTACHMENT | MSYS_MTL_TEX_COPY_SRC, MSYS_MTL_FMT_RGBA8_UNORM, 16, 16, 1, 1 };
    uint64_t tex = 0, view = 0;
    assert(msys_mtl_create_texture(&td, &tex) == MSYS_MTL_OK);
    assert(msys_mtl_create_texture_view(tex, 0, 1, &view) == MSYS_MTL_OK);

    const float verts[6] = { -1.0f, -1.0f, 3.0f, -1.0f, -1.0f, 3.0f };
    const uint32_t idx[3] = { 0, 1, 2 };
    // 20-byte MTLDrawIndexedPrimitivesIndirectArguments: indexCount=3, instanceCount=1, indexStart=0, baseVertex=0, baseInstance=0
    const uint32_t ind_args[5] = { 3, 1, 0, 0, 0 };
    uint64_t vbo = 0, ibo = 0, ind = 0;
    assert(msys_mtl_create_buffer(MSYS_MTL_BUF_VERTEX | MSYS_MTL_BUF_COPY_DST, sizeof(verts), &vbo) == MSYS_MTL_OK);
    assert(msys_mtl_create_buffer(MSYS_MTL_BUF_INDEX | MSYS_MTL_BUF_COPY_DST, sizeof(idx), &ibo) == MSYS_MTL_OK);
    assert(msys_mtl_create_buffer(MSYS_MTL_BUF_INDIRECT | MSYS_MTL_BUF_COPY_DST, 40, &ind) == MSYS_MTL_OK);
    assert(msys_mtl_write_buffer(vbo, 0, verts, sizeof(verts)) == MSYS_MTL_OK);
    assert(msys_mtl_write_buffer(ibo, 0, idx, sizeof(idx)) == MSYS_MTL_OK);
    assert(msys_mtl_write_buffer(ind, 0, ind_args, sizeof(ind_args)) == MSYS_MTL_OK);

    MsysMtlColorAtt ca = { view, 1, 0, { 0.0f, 0.0f, 1.0f, 1.0f } };
    MsysMtlRenderPassDesc rpd = { 0, 0, 16, 16, 0, 2, 1, 1.0, 0 };
    assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_ERR_NO_ACTIVE_PASS);
    assert(msys_mtl_begin_render_pass(&rpd, &ca, 1) == MSYS_MTL_OK);
    assert(msys_mtl_submit() == MSYS_MTL_ERR_PASS_ACTIVE);
    assert(msys_mtl_set_pipeline(pipe) == MSYS_MTL_OK);
    assert(msys_mtl_set_vertex_buffer(0, vbo, 0, sizeof(verts)) == MSYS_MTL_OK);
    assert(msys_mtl_set_index_buffer(ibo, 1) == MSYS_MTL_OK);
    const float green[4] = { 0.0f, 1.0f, 0.0f, 1.0f };
    assert(msys_mtl_push_constants(green, sizeof(green)) == MSYS_MTL_OK);
    // Scissor to left half (0..8) so right half stays cleared blue!
    assert(msys_mtl_enable_scissor(0, 0, 8, 16) == MSYS_MTL_OK);
    assert(msys_mtl_draw_indexed_indirect(ind, 0, 40, 2) == MSYS_MTL_ERR_UNSUPPORTED);
    assert(msys_mtl_draw_indexed_indirect(ind, 0, 40, 1) == MSYS_MTL_OK);
    assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);

    uint64_t f1 = 0;
    assert(msys_mtl_create_fence(&f1) == MSYS_MTL_OK);
    assert(msys_mtl_submit() == MSYS_MTL_OK);
    sig = 0;
    assert(msys_mtl_wait_fence(f1, 5000000000ULL, &sig) == MSYS_MTL_OK && sig == 1);

    uint8_t px[16 * 16 * 4] = {0};
    assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
    // Pixel (2, 2) is inside scissor -> green (0, 255, 0, 255).
    const uint8_t *left = &px[(2 * 16 + 2) * 4];
    // Pixel (12, 2) is outside scissor -> cleared blue (0, 0, 255, 255).
    const uint8_t *right = &px[(2 * 16 + 12) * 4];
    printf("[metal_test] left=(%u,%u,%u,%u) right=(%u,%u,%u,%u)\n",
           left[0], left[1], left[2], left[3], right[0], right[1], right[2], right[3]);
    assert(left[0] == 0 && left[1] == 255 && left[2] == 0 && left[3] == 255);
    assert(right[0] == 0 && right[1] == 0 && right[2] == 255 && right[3] == 255);

    // 3. Clean teardown & zero-leak check.
    assert(msys_mtl_destroy_fence(f1) == MSYS_MTL_OK);
    assert(msys_mtl_destroy_fence(f0) == MSYS_MTL_OK);
    assert(msys_mtl_destroy_buffer(ind) == MSYS_MTL_OK);
    assert(msys_mtl_destroy_buffer(ibo) == MSYS_MTL_OK);
    assert(msys_mtl_destroy_buffer(vbo) == MSYS_MTL_OK);
    assert(msys_mtl_destroy_buffer(ro) == MSYS_MTL_OK);
    assert(msys_mtl_destroy_buffer(buf) == MSYS_MTL_OK);
    assert(msys_mtl_destroy_texture_view(view) == MSYS_MTL_OK);
    assert(msys_mtl_destroy_texture(tex) == MSYS_MTL_OK);
    assert(msys_mtl_destroy_pipeline(pipe) == MSYS_MTL_OK);
    assert(msys_mtl_destroy_library(lib) == MSYS_MTL_OK);
    assert(msys_mtl_live_handle_count() == 0);
    msys_mtl_shutdown();
    printf("[metal_test] ALL PASSED (0 leaked handles)\n");
    return 0;
}