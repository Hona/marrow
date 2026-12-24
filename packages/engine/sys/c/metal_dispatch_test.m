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

    // 2b. Replay a batched MRHI v1 stream in ONE call (clear blue, scissor right half, draw red indirect).
    {
        uint8_t s[512];
        memset(s, 0, sizeof(s));
        uint64_t c = 16;
        uint32_t n = 0;
        #define WR_U16(o, v) do { uint16_t _v = (uint16_t)(v); memcpy(s + (o), &_v, 2); } while (0)
        #define WR_U32(o, v) do { uint32_t _v = (uint32_t)(v); memcpy(s + (o), &_v, 4); } while (0)
        #define WR_U64(o, v) do { uint64_t _v = (uint64_t)(v); memcpy(s + (o), &_v, 8); } while (0)
        #define WR_F32(o, v) do { float _v = (float)(v); memcpy(s + (o), &_v, 4); } while (0)
        #define BEG_REC(op, pl) WR_U16(c, op); WR_U16(c + 2, 0); WR_U32(c + 4, pl); uint64_t _p = c + 8; c += 8 + (((uint64_t)(pl) + 7u) & ~7ULL); n++

        { BEG_REC(3, 72); // CMD_BEGIN_PASS (1 color att, clear blue)
          WR_U32(_p + 8, 16); WR_U32(_p + 12, 16);
          s[_p + 24] = 2; s[_p + 25] = 1; s[_p + 27] = 1;
          WR_U64(_p + 40, view); s[_p + 48] = 1; s[_p + 49] = 0;
          WR_F32(_p + 56, 0.0f); WR_F32(_p + 60, 0.0f); WR_F32(_p + 64, 1.0f); WR_F32(_p + 68, 1.0f); }
        { BEG_REC(6, 8); WR_U64(_p, pipe); } // CMD_SET_PIPELINE
        { BEG_REC(13, 32); WR_U32(_p, 0); WR_U64(_p + 8, vbo); WR_U64(_p + 16, 0); WR_U64(_p + 24, sizeof(verts)); }
        { BEG_REC(14, 16); WR_U64(_p, ibo); WR_U32(_p + 8, 1); }
        { BEG_REC(9, 16); WR_F32(_p, 1.0f); WR_F32(_p + 4, 0.0f); WR_F32(_p + 8, 0.0f); WR_F32(_p + 12, 1.0f); }
        { BEG_REC(11, 16); WR_U32(_p, 8); WR_U32(_p + 4, 0); WR_U32(_p + 8, 8); WR_U32(_p + 12, 16); }
        { BEG_REC(18, 32); WR_U64(_p, ind); WR_U64(_p + 8, 0); WR_U64(_p + 16, 40); WR_U32(_p + 24, 1); }
        { BEG_REC(5, 0); (void)_p; } // CMD_END_PASS

        WR_U32(0, MSYS_MRHI_MAGIC); WR_U16(4, MSYS_MRHI_VERSION); WR_U16(6, 0);
        WR_U32(8, n); WR_U32(12, (uint32_t)c);

        // Malformed magic rejected cleanly.
        s[0] = 0;
        uint32_t exec_n = 99;
        assert(msys_mtl_replay_mrhi(s, c, &exec_n) == MSYS_MTL_ERR_BAD_STREAM && exec_n == 0);
        s[0] = 'M';

        assert(msys_mtl_replay_mrhi(s, c, &exec_n) == MSYS_MTL_OK && exec_n == 8);
        uint64_t f2 = 0;
        assert(msys_mtl_create_fence(&f2) == MSYS_MTL_OK);
        assert(msys_mtl_submit() == MSYS_MTL_OK);
        sig = 0;
        assert(msys_mtl_wait_fence(f2, 5000000000ULL, &sig) == MSYS_MTL_OK && sig == 1);
        assert(msys_mtl_destroy_fence(f2) == MSYS_MTL_OK);

        memset(px, 0, sizeof(px));
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        printf("[metal_test] MRHI replay (%u cmds, %llu B): left=(%u,%u,%u,%u) right=(%u,%u,%u,%u)\n",
               exec_n, (unsigned long long)c,
               left[0], left[1], left[2], left[3], right[0], right[1], right[2], right[3]);
        assert(left[0] == 0 && left[1] == 0 && left[2] == 255 && left[3] == 255);
        assert(right[0] == 255 && right[1] == 0 && right[2] == 0 && right[3] == 255);
        #undef WR_U16
        #undef WR_U32
        #undef WR_U64
        #undef WR_F32
        #undef BEG_REC
    }

    // 2b. Sub-rect RenderArea clear preserves pixels outside RenderArea and disableScissor stays clamped.
    {
        MsysMtlColorAtt sca = { view, 1, 0, { 0.0f, 1.0f, 0.0f, 1.0f } };
        MsysMtlRenderPassDesc srpd = { 0, 0, 8, 16, 0, 2, 1, 1.0, 0 };
        assert(msys_mtl_begin_render_pass(&srpd, &sca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_disable_scissor() == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        uint64_t f3 = 0;
        assert(msys_mtl_create_fence(&f3) == MSYS_MTL_OK);
        assert(msys_mtl_submit() == MSYS_MTL_OK);
        sig = 0;
        assert(msys_mtl_wait_fence(f3, 5000000000ULL, &sig) == MSYS_MTL_OK && sig == 1);
        assert(msys_mtl_destroy_fence(f3) == MSYS_MTL_OK);
        memset(px, 0, sizeof(px));
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        printf("[metal_test] subrect clear: left=(%u,%u,%u,%u) right=(%u,%u,%u,%u)\n",
               left[0], left[1], left[2], left[3], right[0], right[1], right[2], right[3]);
        assert(left[0] == 0 && left[1] == 255 && left[2] == 0 && left[3] == 255);
        assert(right[0] == 255 && right[1] == 0 && right[2] == 0 && right[3] == 255);
    }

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