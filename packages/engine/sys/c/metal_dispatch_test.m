// Real-hardware test suite for metal_dispatch.m (run on macOS with Metal GPU,
// ideally with MTL_DEBUG_LAYER=1 to verify zero Metal validation errors).
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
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
    "}\n"
    // Fullscreen triangle sampling texture(0) with sampler(0) at explicit LOD from push constant.
    "struct FsOut { float4 pos [[position]]; float2 uv; };\n"
    "vertex FsOut vs_fs(uint vid [[vertex_id]]) {\n"
    "    float2 p = float2((vid == 1) ? 3.0 : -1.0, (vid == 2) ? 3.0 : -1.0);\n"
    "    FsOut o; o.pos = float4(p, 0.0, 1.0); o.uv = float2(0.5, 0.5); return o;\n"
    "}\n"
    "fragment float4 fs_sample_lod(FsOut in [[stage_in]],\n"
    "                              texture2d<float> t [[texture(0)]],\n"
    "                              sampler s [[sampler(0)]],\n"
    "                              constant float4 &pc [[buffer(30)]]) {\n"
    "    return t.sample(s, in.uv, level(pc.x));\n"
    "}\n"
    // Stage-mask + set*BufferOffset test: VS-only UBO vs FS-only UBO on buffer(1).
    "struct UboOut { float4 pos [[position]]; float4 col; };\n"
    "vertex UboOut vs_ubo(uint vid [[vertex_id]], constant float4 &u [[buffer(1)]]) {\n"
    "    float2 p = float2((vid == 1) ? 3.0 : -1.0, (vid == 2) ? 3.0 : -1.0);\n"
    "    return { float4(p, 0.0, 1.0), u };\n"
    "}\n"
    "fragment float4 fs_pass(UboOut in [[stage_in]]) { return in.col; }\n"
    "fragment float4 fs_ubo(constant float4 &u [[buffer(1)]]) { return u; }\n"
    // Multi-draw indirect + non-zero firstIndex/baseVertex/baseInstance verification.
    // Outputs (vertex_id of provoking vertex, instance_id, per-instance attr, 255) as RGBA8Unorm.
    "struct InstIn { uint tag [[attribute(0)]]; };\n"
    "struct MdiOut { float4 pos [[position]]; uint4 info [[flat]]; };\n"
    "vertex MdiOut vs_mdi(InstIn in [[stage_in]],\n"
    "                     uint vid [[vertex_id]],\n"
    "                     uint iid [[instance_id]],\n"
    "                     uint bi [[base_instance]],\n"
    "                     const device float2 *verts [[buffer(0)]]) {\n"
    "    MdiOut o;\n"
    "    o.pos = float4(verts[vid], 0.0, 1.0);\n"
    "    o.info = uint4(vid, iid, in.tag, bi);\n"
    "    return o;\n"
    "}\n"
    "fragment float4 fs_mdi(MdiOut in [[stage_in]]) {\n"
    "    return float4(in.info) / 255.0;\n"
    "}\n"
    // Texel buffer sampling test (16-slot LRU cache + tail texel alignment).
    "fragment float4 fs_tb(texture_buffer<uint> tb [[texture(2)]], constant uint4 &pc [[buffer(30)]]) {\n"
    "    uint4 v = tb.read(pc.x);\n"
    "    return float4(v) / 255.0;\n"
    "}\n";

static void submit_and_wait(void) {
    uint64_t f = 0;
    assert(msys_mtl_create_fence(&f) == MSYS_MTL_OK);
    assert(msys_mtl_submit() == MSYS_MTL_OK);
    int32_t sig = 0;
    assert(msys_mtl_wait_fence(f, 5000000000ULL, &sig) == MSYS_MTL_OK && sig == 1);
    assert(msys_mtl_signaled_value() >= f);
    assert(msys_mtl_destroy_fence(f) == MSYS_MTL_OK);
}

int main(void) {
    assert(msys_mtl_ready() == 0);
    assert(msys_mtl_init() == MSYS_MTL_OK);
    assert(msys_mtl_ready() == 1);

    char name[128] = {0};
    assert(msys_mtl_device_name(name, sizeof(name)) > 0);
    uint32_t feats = msys_mtl_features_mask();
    printf("[metal_test] device=%s features=0x%x max_tex=%u max_buf=%llu\n",
           name, feats, msys_mtl_max_texture_size(),
           (unsigned long long)msys_mtl_max_buffer_length());
    assert((feats & MSYS_MTL_FEAT_MULTI_DRAW_INDIRECT) != 0u);
    assert((feats & MSYS_MTL_FEAT_MULTI_DRAW_DIRECT) != 0u);

    // 1. Buffer write, coalesced GPU blit copies, overlap/usage/OOB checks, and coalesced fences.
    uint64_t buf = 0, ro = 0, f0 = 0, f0b = 0;
    assert(msys_mtl_create_buffer(MSYS_MTL_BUF_COPY_SRC | MSYS_MTL_BUF_COPY_DST | MSYS_MTL_BUF_MAP_READ, 128, &buf) == MSYS_MTL_OK);
    assert(msys_mtl_create_buffer(MSYS_MTL_BUF_VERTEX, 64, &ro) == MSYS_MTL_OK);
    const uint8_t src[8] = { 11, 22, 33, 44, 55, 66, 77, 88 };
    assert(msys_mtl_write_buffer(ro, 0, src, 8) == MSYS_MTL_ERR_MISSING_USAGE);
    assert(msys_mtl_write_buffer(buf, 124, src, 8) == MSYS_MTL_ERR_OUT_OF_BOUNDS);
    assert(msys_mtl_write_buffer(buf, 0, src, 8) == MSYS_MTL_OK);
    assert(msys_mtl_copy_buffer(buf, 0, buf, 4, 8) == MSYS_MTL_ERR_OVERLAP);

    uint64_t blits_before = 0, blits_after = 0;
    msys_mtl_debug_counters(&blits_before, NULL, NULL);
    assert(msys_mtl_copy_buffer(buf, 0, buf, 32, 8) == MSYS_MTL_OK);
    assert(msys_mtl_copy_buffer(buf, 0, buf, 48, 8) == MSYS_MTL_OK);
    assert(msys_mtl_copy_buffer(buf, 0, buf, 64, 8) == MSYS_MTL_OK);
    assert(msys_mtl_copy_buffer(buf, 0, buf, 80, 8) == MSYS_MTL_OK);
    msys_mtl_debug_counters(&blits_after, NULL, NULL);
    assert(blits_after - blits_before == 1u);

    // Two create_fence calls in the same submit must coalesce to the same submit index.
    assert(msys_mtl_create_fence(&f0) == MSYS_MTL_OK);
    assert(msys_mtl_create_fence(&f0b) == MSYS_MTL_OK);
    assert(f0 == f0b && f0 == msys_mtl_current_submit_index());
    int32_t sig = 1;
    assert(msys_mtl_wait_fence(f0, 0, &sig) == MSYS_MTL_OK && sig == 0);
    assert(msys_mtl_submit() == MSYS_MTL_OK);
    assert(msys_mtl_current_submit_index() == f0 + 1u);
    assert(msys_mtl_wait_fence(f0, 5000000000ULL, &sig) == MSYS_MTL_OK && sig == 1);
    assert(msys_mtl_wait_fence(f0b, 0, &sig) == MSYS_MTL_OK && sig == 1);
    uint8_t dst[8] = {0};
    for (uint64_t off = 32; off <= 80; off += 16) {
        memset(dst, 0, sizeof(dst));
        assert(msys_mtl_read_buffer(buf, off, dst, 8) == MSYS_MTL_OK);
        assert(memcmp(src, dst, 8) == 0);
    }
    // Empty submit with fence (g_cmd == nil) and auto-commit on wait_fence.
    {
        uint64_t fe = msys_mtl_acquire_fence();
        assert(fe == msys_mtl_current_submit_index());
        assert(msys_mtl_submit() == MSYS_MTL_OK);
        sig = 0;
        assert(msys_mtl_wait_fence(fe, 5000000000ULL, &sig) == MSYS_MTL_OK && sig == 1);

        uint64_t fa = msys_mtl_acquire_fence();
        sig = 0;
        assert(msys_mtl_wait_fence(fa, 5000000000ULL, &sig) == MSYS_MTL_OK && sig == 1);
        assert(msys_mtl_wait_fence(0, 0, &sig) == MSYS_MTL_ERR_INVALID_HANDLE);
        assert(msys_mtl_wait_fence(fa + 100u, 0, &sig) == MSYS_MTL_ERR_INVALID_HANDLE);
    }
    printf("[metal_test] OK coalesced blit (4 copies -> 1 encoder) + coalesced fences\n");

    // 1b. Two-level generational slot table (> 1024 handles spans chunk 0 and chunk 1, stale gen rejected).
    {
        const uint32_t kN = 1100u;
        uint64_t *ids = (uint64_t *)calloc(kN, sizeof(uint64_t));
        assert(ids != NULL);
        for (uint32_t i = 0; i < kN; i++) {
            assert(msys_mtl_create_buffer(MSYS_MTL_BUF_COPY_DST, 16, &ids[i]) == MSYS_MTL_OK);
            assert((uint32_t)ids[i] >= 1u);
            assert((uint32_t)(ids[i] >> 32) >= 1u);
            assert(msys_mtl_buffer_contents(ids[i]) != NULL);
        }
        uint64_t stale = ids[kN - 1u];
        uint32_t stale_idx = (uint32_t)stale;
        uint32_t stale_gen = (uint32_t)(stale >> 32);
        assert(stale_idx >= 1024u); // proved chunk 1 allocation
        assert(msys_mtl_destroy_buffer(stale) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_buffer(stale) == MSYS_MTL_ERR_INVALID_HANDLE);
        assert(msys_mtl_buffer_contents(stale) == NULL);
        uint64_t recycled = 0;
        assert(msys_mtl_create_buffer(MSYS_MTL_BUF_COPY_DST, 16, &recycled) == MSYS_MTL_OK);
        assert((uint32_t)recycled == stale_idx);
        assert((uint32_t)(recycled >> 32) == stale_gen + 1u);
        assert(msys_mtl_buffer_contents(stale) == NULL);
        assert(msys_mtl_write_buffer(stale, 0, src, 4) == MSYS_MTL_ERR_INVALID_HANDLE);
        assert(msys_mtl_destroy_buffer(recycled) == MSYS_MTL_OK);
        for (uint32_t i = 0; i + 1u < kN; i++) {
            assert(msys_mtl_destroy_buffer(ids[i]) == MSYS_MTL_OK);
        }
        free(ids);
        printf("[metal_test] OK two-level generational slot array (%u handles, chunk>0, gen bump)\n", kN);
    }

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

    MsysMtlTextureDesc td = {
        MSYS_MTL_TEX_RENDER_ATTACHMENT | MSYS_MTL_TEX_COPY_SRC | MSYS_MTL_TEX_COPY_DST,
        MSYS_MTL_FMT_RGBA8_UNORM, 16, 16, 1, 1
    };
    uint64_t tex = 0, view = 0;
    assert(msys_mtl_create_texture(&td, &tex) == MSYS_MTL_OK);
    assert(msys_mtl_create_texture_view(tex, 0, 1, &view) == MSYS_MTL_OK);

    const float verts[6] = { -1.0f, -1.0f, 3.0f, -1.0f, -1.0f, 3.0f };
    const uint32_t idx[3] = { 0, 1, 2 };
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
    uint64_t f_pre = msys_mtl_acquire_fence();
    assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_ERR_NO_ACTIVE_PASS);
    assert(msys_mtl_begin_render_pass(&rpd, &ca, 1) == MSYS_MTL_OK);
    assert(msys_mtl_submit() == MSYS_MTL_ERR_PASS_ACTIVE);
    assert(msys_mtl_wait_fence(f_pre, 1000000ULL, &sig) == MSYS_MTL_ERR_PASS_ACTIVE);
    assert(msys_mtl_set_pipeline(pipe) == MSYS_MTL_OK);
    assert(msys_mtl_set_pipeline(pipe) == MSYS_MTL_OK); // redundant skip
    assert(msys_mtl_set_vertex_buffer(0, vbo, 0, sizeof(verts)) == MSYS_MTL_OK);
    assert(msys_mtl_set_index_buffer(ibo, 1) == MSYS_MTL_OK);
    const float green[4] = { 0.0f, 1.0f, 0.0f, 1.0f };
    assert(msys_mtl_push_constants(green, sizeof(green)) == MSYS_MTL_OK);
    assert(msys_mtl_enable_scissor(0, 0, 8, 16) == MSYS_MTL_OK);
    assert(msys_mtl_draw_indexed_indirect(ind, 0, 40, 3) == MSYS_MTL_ERR_OUT_OF_BOUNDS);
    assert(msys_mtl_draw_indexed_indirect(ind, 0, 40, 1) == MSYS_MTL_OK);
    assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
    submit_and_wait();

    uint8_t px[16 * 16 * 4] = {0};
    assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
    const uint8_t *left = &px[(2 * 16 + 2) * 4];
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

        { BEG_REC(3, 72);
          WR_U32(_p + 8, 16); WR_U32(_p + 12, 16);
          s[_p + 24] = 2; s[_p + 25] = 1; s[_p + 27] = 1;
          WR_U64(_p + 40, view); s[_p + 48] = 1; s[_p + 49] = 0;
          WR_F32(_p + 56, 0.0f); WR_F32(_p + 60, 0.0f); WR_F32(_p + 64, 1.0f); WR_F32(_p + 68, 1.0f); }
        { BEG_REC(6, 8); WR_U64(_p, pipe); }
        { BEG_REC(13, 32); WR_U32(_p, 0); WR_U64(_p + 8, vbo); WR_U64(_p + 16, 0); WR_U64(_p + 24, sizeof(verts)); }
        { BEG_REC(14, 16); WR_U64(_p, ibo); WR_U32(_p + 8, 1); }
        { BEG_REC(9, 16); WR_F32(_p, 1.0f); WR_F32(_p + 4, 0.0f); WR_F32(_p + 8, 0.0f); WR_F32(_p + 12, 1.0f); }
        { BEG_REC(11, 16); WR_U32(_p, 8); WR_U32(_p + 4, 0); WR_U32(_p + 8, 8); WR_U32(_p + 12, 16); }
        { BEG_REC(18, 32); WR_U64(_p, ind); WR_U64(_p + 8, 0); WR_U64(_p + 16, 40); WR_U32(_p + 24, 1); }
        { BEG_REC(5, 0); (void)_p; }

        WR_U32(0, MSYS_MRHI_MAGIC); WR_U16(4, MSYS_MRHI_VERSION); WR_U16(6, 0);
        WR_U32(8, n); WR_U32(12, (uint32_t)c);

        s[0] = 0;
        uint32_t exec_n = 99;
        assert(msys_mtl_replay_mrhi(s, c, &exec_n) == MSYS_MTL_ERR_BAD_STREAM && exec_n == 0);
        s[0] = 'M';

        assert(msys_mtl_replay_mrhi(s, c, &exec_n) == MSYS_MTL_OK && exec_n == 8);
        submit_and_wait();

        memset(px, 0, sizeof(px));
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        assert(left[0] == 0 && left[1] == 0 && left[2] == 255 && left[3] == 255);
        assert(right[0] == 255 && right[1] == 0 && right[2] == 0 && right[3] == 255);
        #undef WR_U16
        #undef WR_U32
        #undef WR_U64
        #undef WR_F32
        #undef BEG_REC
        printf("[metal_test] OK MRHI replay (%u cmds)\n", exec_n);
    }

    // 2c. Sub-rect RenderArea clear preserves pixels outside RenderArea.
    {
        MsysMtlColorAtt sca = { view, 1, 0, { 0.0f, 1.0f, 0.0f, 1.0f } };
        MsysMtlRenderPassDesc srpd = { 0, 0, 8, 16, 0, 2, 1, 1.0, 0 };
        assert(msys_mtl_begin_render_pass(&srpd, &sca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_disable_scissor() == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        submit_and_wait();
        memset(px, 0, sizeof(px));
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        assert(left[0] == 0 && left[1] == 255 && left[2] == 0 && left[3] == 255);
        assert(right[0] == 255 && right[1] == 0 && right[2] == 0 && right[3] == 255);
        printf("[metal_test] OK subrect clear\n");
    }

    // 3. Multi-draw indirect (draw_count == 2) with non-zero firstIndex, baseVertex, baseInstance,
    //    plus draw_indirect (draw_count == 2) and multi_draw_indexed / multi_draw.
    {
        MsysMtlPipelineDesc mpd = {0};
        mpd.library_id = lib;
        mpd.vertex_entry = "vs_mdi";
        mpd.fragment_entry = "fs_mdi";
        mpd.color_format = MSYS_MTL_FMT_RGBA8_UNORM;
        mpd.write_mask = 0xFu;
        MsysMtlVertexBuf mvb = { MSYS_MTL_VBO_SLOT_BASE, 4u, 1u }; // per-instance uint tag
        MsysMtlVertexAttr mva = { 0u, MSYS_MTL_VBO_SLOT_BASE, 0u, MSYS_MTL_VF_UINT };
        uint64_t mpipe = 0;
        assert(msys_mtl_compile_pipeline_ex(&mpd, &mvb, 1, &mva, 1, NULL, &mpipe) == MSYS_MTL_OK);

        // 16 vertices: [0..3] unused, [4..9] left-half quad (2 tris), [10..15] right-half quad (2 tris).
        const float qverts[16 * 2] = {
            0,0, 0,0, 0,0, 0,0,
            // 4..9: left half x in [-1, 0], y in [-1, 1]
            -1,-1,  0,-1, -1, 1,
             0,-1,  0, 1, -1, 1,
            // 10..15: right half x in [0, 1], y in [-1, 1]
             0,-1,  1,-1,  0, 1,
             1,-1,  1, 1,  0, 1,
        };
        // Indices: [0..1] padding, [2..7] = 0..5 (draw 0), [8..13] = 0..5 (draw 1).
        const uint32_t qidx[14] = { 99, 99, 0,1,2,3,4,5, 0,1,2,3,4,5 };
        // Per-instance tags: tag[i] = 10 + i * 10.
        const uint32_t tags[8] = { 10, 20, 30, 40, 50, 60, 70, 80 };
        // 2x 20-byte MTLDrawIndexedPrimitivesIndirectArguments:
        // draw 0: indexCount=6, instanceCount=1, firstIndex=2, baseVertex=4,  baseInstance=3 (tag=40)
        // draw 1: indexCount=6, instanceCount=1, firstIndex=8, baseVertex=10, baseInstance=5 (tag=60)
        const uint32_t mdi[10] = {
            6, 1, 2,  4, 3,
            6, 1, 8, 10, 5,
        };
        uint64_t qvbo = 0, qibo = 0, tbuf = 0, mbuf = 0;
        assert(msys_mtl_create_buffer(MSYS_MTL_BUF_VERTEX | MSYS_MTL_BUF_COPY_DST, sizeof(qverts), &qvbo) == MSYS_MTL_OK);
        assert(msys_mtl_create_buffer(MSYS_MTL_BUF_INDEX | MSYS_MTL_BUF_COPY_DST, sizeof(qidx), &qibo) == MSYS_MTL_OK);
        assert(msys_mtl_create_buffer(MSYS_MTL_BUF_VERTEX | MSYS_MTL_BUF_COPY_DST, sizeof(tags), &tbuf) == MSYS_MTL_OK);
        assert(msys_mtl_create_buffer(MSYS_MTL_BUF_INDIRECT | MSYS_MTL_BUF_COPY_DST, sizeof(mdi), &mbuf) == MSYS_MTL_OK);
        assert(msys_mtl_write_buffer(qvbo, 0, qverts, sizeof(qverts)) == MSYS_MTL_OK);
        assert(msys_mtl_write_buffer(qibo, 0, qidx, sizeof(qidx)) == MSYS_MTL_OK);
        assert(msys_mtl_write_buffer(tbuf, 0, tags, sizeof(tags)) == MSYS_MTL_OK);
        assert(msys_mtl_write_buffer(mbuf, 0, mdi, sizeof(mdi)) == MSYS_MTL_OK);

        MsysMtlColorAtt mca = { view, 1, 0, { 0, 0, 0, 0 } };
        assert(msys_mtl_begin_render_pass(&rpd, &mca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_set_pipeline(mpipe) == MSYS_MTL_OK);
        assert(msys_mtl_set_vertex_buffer(0, qvbo, 0, sizeof(qverts)) == MSYS_MTL_OK);
        assert(msys_mtl_set_vertex_buffer(MSYS_MTL_VBO_SLOT_BASE, tbuf, 0, sizeof(tags)) == MSYS_MTL_OK);
        assert(msys_mtl_set_index_buffer(qibo, 1) == MSYS_MTL_OK);
        assert(msys_mtl_draw_indexed_indirect(mbuf, 0, sizeof(mdi), 2) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        submit_and_wait();

        memset(px, 0, sizeof(px));
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        printf("[metal_test] MDI left(vid,iid,tag,bi)=(%u,%u,%u,%u) right=(%u,%u,%u,%u)\n",
               left[0], left[1], left[2], left[3], right[0], right[1], right[2], right[3]);
        // [[vertex_id]] includes baseVertex: [4..9] on left, [10..15] on right.
        assert(left[0] >= 4 && left[0] <= 9);
        assert(right[0] >= 10 && right[0] <= 15);
        // Per-instance [[stage_in]] attribute uses baseInstance (3 -> 40, 5 -> 60).
        assert(left[2] == 40 && right[2] == 60);
        // [[base_instance]] matches baseInstance (3, 5).
        assert(left[3] == 3 && right[3] == 5);
        // [[instance_id]] in Metal (verify whether it includes baseInstance).
        assert(left[1] == 3 && right[1] == 5);

        // Non-indexed draw_indirect (draw_count == 2).
        const uint32_t di[8] = {
            6, 1,  4, 2, // left, baseInstance=2 (tag=30)
            6, 1, 10, 6, // right, baseInstance=6 (tag=70)
        };
        uint64_t dbuf = 0;
        assert(msys_mtl_create_buffer(MSYS_MTL_BUF_INDIRECT | MSYS_MTL_BUF_COPY_DST, sizeof(di), &dbuf) == MSYS_MTL_OK);
        assert(msys_mtl_write_buffer(dbuf, 0, di, sizeof(di)) == MSYS_MTL_OK);
        assert(msys_mtl_begin_render_pass(&rpd, &mca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_set_pipeline(mpipe) == MSYS_MTL_OK);
        assert(msys_mtl_set_vertex_buffer(0, qvbo, 0, sizeof(qverts)) == MSYS_MTL_OK);
        assert(msys_mtl_set_vertex_buffer(MSYS_MTL_VBO_SLOT_BASE, tbuf, 0, sizeof(tags)) == MSYS_MTL_OK);
        assert(msys_mtl_draw_indirect(dbuf, 0, sizeof(di), 2) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        submit_and_wait();
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        assert(left[2] == 30 && right[2] == 70);

        // Direct interleaved multi_draw_indexed (firstIndex, indexCount, vertexOffset).
        const uint32_t md_idx[6] = { 2, 6, 4,  8, 6, 10 };
        assert(msys_mtl_begin_render_pass(&rpd, &mca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_set_pipeline(mpipe) == MSYS_MTL_OK);
        assert(msys_mtl_set_vertex_buffer(0, qvbo, 0, sizeof(qverts)) == MSYS_MTL_OK);
        assert(msys_mtl_set_vertex_buffer(MSYS_MTL_VBO_SLOT_BASE, tbuf, 0, sizeof(tags)) == MSYS_MTL_OK);
        assert(msys_mtl_set_index_buffer(qibo, 1) == MSYS_MTL_OK);
        assert(msys_mtl_multi_draw_indexed(md_idx, 1, 1, 2) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        submit_and_wait();
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        assert(left[0] >= 4 && left[0] <= 9 && left[2] == 20);
        assert(right[0] >= 10 && right[0] <= 15 && right[2] == 20);

        // Direct interleaved multi_draw (firstVertex, vertexCount).
        const uint32_t md_dir[4] = { 4, 6,  10, 6 };
        assert(msys_mtl_begin_render_pass(&rpd, &mca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_set_pipeline(mpipe) == MSYS_MTL_OK);
        assert(msys_mtl_set_vertex_buffer(0, qvbo, 0, sizeof(qverts)) == MSYS_MTL_OK);
        assert(msys_mtl_set_vertex_buffer(MSYS_MTL_VBO_SLOT_BASE, tbuf, 0, sizeof(tags)) == MSYS_MTL_OK);
        assert(msys_mtl_multi_draw(md_dir, 1, 4, 2) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        submit_and_wait();
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        assert(left[2] == 50 && right[2] == 50);

        assert(msys_mtl_destroy_buffer(dbuf) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_buffer(mbuf) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_buffer(tbuf) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_buffer(qibo) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_buffer(qvbo) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_pipeline(mpipe) == MSYS_MTL_OK);
        printf("[metal_test] OK draw_indexed_indirect / draw_indirect / multi_draw* (draw_count=2)\n");
    }

    // 4. Sampler mipFilter & lodMaxClamp parity with vanilla VulkanGpuSampler (even when min_filter == NEAREST).
    uint64_t samp_pipe = 0;
    {
        MsysMtlPipelineDesc spd = {0};
        spd.library_id = lib;
        spd.vertex_entry = "vs_fs";
        spd.fragment_entry = "fs_sample_lod";
        spd.color_format = MSYS_MTL_FMT_RGBA8_UNORM;
        spd.write_mask = 0xFu;
        spd.push_const_bytes = 16;
        assert(msys_mtl_compile_pipeline(&spd, &samp_pipe) == MSYS_MTL_OK);

        MsysMtlTextureDesc mtd = {
            MSYS_MTL_TEX_BINDING | MSYS_MTL_TEX_COPY_DST,
            MSYS_MTL_FMT_RGBA8_UNORM, 2, 2, 1, 2
        };
        uint64_t mtex = 0, mview = 0;
        assert(msys_mtl_create_texture(&mtd, &mtex) == MSYS_MTL_OK);
        assert(msys_mtl_create_texture_view(mtex, 0, 2, &mview) == MSYS_MTL_OK);
        const uint8_t mip0[16] = { 0,0,0,255, 0,0,0,255, 0,0,0,255, 0,0,0,255 };
        const uint8_t mip1[4]  = { 255,255,255,255 };
        assert(msys_mtl_write_texture(mtex, 0, 0, 0, 0, 2, 2, mip0, sizeof(mip0)) == MSYS_MTL_OK);
        assert(msys_mtl_write_texture(mtex, 1, 0, 0, 0, 1, 1, mip1, sizeof(mip1)) == MSYS_MTL_OK);

        // min=NEAREST, has_max_lod=0 -> eff 1000.0 -> LINEAR mipFilter.
        MsysMtlSamplerDesc sd_lin_def = { 1, 1, 0, 0, 1, 0, 0.0f };
        // min=NEAREST, has_max_lod=1, max_lod=0.0 -> NEAREST mipFilter, lodMaxClamp=0.25.
        MsysMtlSamplerDesc sd_near = { 1, 1, 0, 0, 1, 1, 0.0f };
        // min=NEAREST, has_max_lod=1, max_lod=4.0 -> LINEAR mipFilter.
        MsysMtlSamplerDesc sd_lin4 = { 1, 1, 0, 0, 1, 1, 4.0f };
        uint64_t s_def = 0, s_near = 0, s_lin4 = 0;
        assert(msys_mtl_create_sampler(&sd_lin_def, &s_def) == MSYS_MTL_OK);
        assert(msys_mtl_create_sampler(&sd_near, &s_near) == MSYS_MTL_OK);
        assert(msys_mtl_create_sampler(&sd_lin4, &s_lin4) == MSYS_MTL_OK);

        const float lod_half[4] = { 0.5f, 0, 0, 0 };
        const float lod_one[4]  = { 1.0f, 0, 0, 0 };
        MsysMtlColorAtt sca = { view, 1, 0, { 0, 0, 0, 1 } };
        assert(msys_mtl_begin_render_pass(&rpd, &sca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_set_pipeline(samp_pipe) == MSYS_MTL_OK);
        // Left [0..4): s_def at lod 0.5 -> ~128
        assert(msys_mtl_enable_scissor(0, 0, 4, 16) == MSYS_MTL_OK);
        assert(msys_mtl_set_uniform_texture(0, mview, s_def) == MSYS_MTL_OK);
        assert(msys_mtl_push_constants(lod_half, 16) == MSYS_MTL_OK);
        assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_OK);
        // Mid [4..8): s_near at lod 1.0 -> clamped to 0.25, nearest mip 0 -> 0
        assert(msys_mtl_enable_scissor(4, 0, 4, 16) == MSYS_MTL_OK);
        assert(msys_mtl_set_uniform_texture(0, mview, s_near) == MSYS_MTL_OK);
        assert(msys_mtl_push_constants(lod_one, 16) == MSYS_MTL_OK);
        assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_OK);
        // Right [8..16): s_lin4 at lod 0.5 -> ~128
        assert(msys_mtl_enable_scissor(8, 0, 8, 16) == MSYS_MTL_OK);
        assert(msys_mtl_set_uniform_texture(0, mview, s_lin4) == MSYS_MTL_OK);
        assert(msys_mtl_push_constants(lod_half, 16) == MSYS_MTL_OK);
        assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        submit_and_wait();

        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        uint8_t v_def = px[(2 * 16 + 1) * 4];
        uint8_t v_near = px[(2 * 16 + 5) * 4];
        uint8_t v_lin4 = px[(2 * 16 + 10) * 4];
        printf("[metal_test] mipFilter def=%u near(lod=1.0,max=0)=%u lin4=%u\n", v_def, v_near, v_lin4);
        assert(v_def >= 120 && v_def <= 136);
        assert(v_near == 0);
        assert(v_lin4 >= 120 && v_lin4 <= 136);

        assert(msys_mtl_destroy_sampler(s_def) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_sampler(s_near) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_sampler(s_lin4) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_texture_view(mview) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_texture(mtex) == MSYS_MTL_OK);
        printf("[metal_test] OK sampler mipFilter & lodMaxClamp parity\n");
    }

    // 5. Deferred & combined clears (LOAD absorb, CLEAR drop, DONT_CARE drop, sub-rect, combined color+depth,
    //    sampleable flush, copy_texture_to_buffer flush, partial write_texture flush, destroy drop).
    {
        uint64_t ce0 = 0, ca0 = 0, ce1 = 0, ca1 = 0;
        msys_mtl_debug_counters(NULL, &ce0, &ca0);

        // 5a. clear -> LOAD pass (absorbed, 0 clear encoders).
        assert(msys_mtl_clear_color_texture(tex, 1.0f, 0.0f, 1.0f, 1.0f) == MSYS_MTL_OK);
        MsysMtlColorAtt lca = { view, 0 /* LOAD */, 0, { 0, 0, 0, 0 } };
        assert(msys_mtl_begin_render_pass(&rpd, &lca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        msys_mtl_debug_counters(NULL, &ce1, &ca1);
        assert(ce1 == ce0 && ca1 == ca0 + 1u);
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        assert(left[0] == 255 && left[1] == 0 && left[2] == 255 && left[3] == 255);

        // 5b. clear(red) -> CLEAR(cyan) pass (dropped, 0 clear encoders).
        msys_mtl_debug_counters(NULL, &ce0, &ca0);
        assert(msys_mtl_clear_color_texture(tex, 1.0f, 0.0f, 0.0f, 1.0f) == MSYS_MTL_OK);
        MsysMtlColorAtt cca = { view, 1 /* CLEAR */, 0, { 0, 1, 1, 1 } };
        assert(msys_mtl_begin_render_pass(&rpd, &cca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        msys_mtl_debug_counters(NULL, &ce1, &ca1);
        assert(ce1 == ce0 && ca1 == ca0 + 1u);
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        assert(left[0] == 0 && left[1] == 255 && left[2] == 255 && left[3] == 255);

        // 5c. clear(red) -> DONT_CARE pass (dropped, 0 clear encoders).
        msys_mtl_debug_counters(NULL, &ce0, &ca0);
        assert(msys_mtl_clear_color_texture(tex, 1.0f, 0.0f, 0.0f, 1.0f) == MSYS_MTL_OK);
        MsysMtlColorAtt dca = { view, 2 /* DONT_CARE */, 1 /* DONT_CARE */, { 0, 0, 0, 0 } };
        assert(msys_mtl_begin_render_pass(&rpd, &dca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        msys_mtl_debug_counters(NULL, &ce1, &ca1);
        assert(ce1 == ce0 && ca1 == ca0 + 1u);

        // 5d. clear(blue) -> sub-rect CLEAR(green, left half) (absorbed, 0 clear encoders, left=green, right=blue).
        msys_mtl_debug_counters(NULL, &ce0, &ca0);
        assert(msys_mtl_clear_color_texture(tex, 0.0f, 0.0f, 1.0f, 1.0f) == MSYS_MTL_OK);
        MsysMtlColorAtt sca = { view, 1, 0, { 0, 1, 0, 1 } };
        MsysMtlRenderPassDesc srpd = { 0, 0, 8, 16, 0, 2, 1, 1.0, 0 };
        assert(msys_mtl_begin_render_pass(&srpd, &sca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        msys_mtl_debug_counters(NULL, &ce1, &ca1);
        assert(ce1 == ce0 && ca1 == ca0 + 1u);
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        assert(left[0] == 0 && left[1] == 255 && left[2] == 0);
        assert(right[0] == 0 && right[1] == 0 && right[2] == 255);

        // 5e. Combined clear_color_and_depth_textures + submit -> 1 clear encoder (not 2).
        MsysMtlTextureDesc dtd = { MSYS_MTL_TEX_RENDER_ATTACHMENT, MSYS_MTL_FMT_D32_FLOAT, 16, 16, 1, 1 };
        uint64_t dtex = 0;
        assert(msys_mtl_create_texture(&dtd, &dtex) == MSYS_MTL_OK);
        msys_mtl_debug_counters(NULL, &ce0, &ca0);
        assert(msys_mtl_clear_color_and_depth_textures(tex, 1.0f, 1.0f, 0.0f, 1.0f, dtex, 0.5) == MSYS_MTL_OK);
        submit_and_wait();
        msys_mtl_debug_counters(NULL, &ce1, &ca1);
        assert(ce1 == ce0 + 1u);
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        assert(left[0] == 255 && left[1] == 255 && left[2] == 0);
        assert(msys_mtl_destroy_texture(dtex) == MSYS_MTL_OK);

        // 5f. Sampleable texture with pending clear sampled inside another pass -> flushed before pass.
        MsysMtlTextureDesc std = {
            MSYS_MTL_TEX_RENDER_ATTACHMENT | MSYS_MTL_TEX_BINDING | MSYS_MTL_TEX_COPY_SRC | MSYS_MTL_TEX_COPY_DST,
            MSYS_MTL_FMT_RGBA8_UNORM, 4, 4, 1, 1
        };
        uint64_t stex = 0, sview = 0, ss = 0;
        assert(msys_mtl_create_texture(&std, &stex) == MSYS_MTL_OK);
        assert(msys_mtl_create_texture_view(stex, 0, 1, &sview) == MSYS_MTL_OK);
        MsysMtlSamplerDesc ssd = { 1, 1, 0, 0, 1, 1, 0.0f };
        assert(msys_mtl_create_sampler(&ssd, &ss) == MSYS_MTL_OK);
        assert(msys_mtl_clear_color_texture(stex, 0.0f, 1.0f, 0.0f, 1.0f) == MSYS_MTL_OK);
        const float lod0[4] = { 0, 0, 0, 0 };
        MsysMtlColorAtt oca = { view, 1, 0, { 0, 0, 0, 1 } };
        assert(msys_mtl_begin_render_pass(&rpd, &oca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_set_pipeline(samp_pipe) == MSYS_MTL_OK);
        assert(msys_mtl_set_uniform_texture(0, sview, ss) == MSYS_MTL_OK);
        assert(msys_mtl_push_constants(lod0, 16) == MSYS_MTL_OK);
        assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);
        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        assert(left[0] == 0 && left[1] == 255 && left[2] == 0 && left[3] == 255);

        // 5g. Pending clear -> partial write_texture -> copy_texture_to_buffer (Private -> Shared).
        uint64_t rbuf = 0;
        assert(msys_mtl_create_buffer(MSYS_MTL_BUF_COPY_DST | MSYS_MTL_BUF_MAP_READ, 4 * 4 * 4, &rbuf) == MSYS_MTL_OK);
        assert(msys_mtl_clear_color_texture(stex, 1.0f, 0.0f, 0.0f, 1.0f) == MSYS_MTL_OK);
        const uint8_t one_blue[4] = { 0, 0, 255, 255 };
        assert(msys_mtl_write_texture(stex, 0, 0, 0, 0, 1, 1, one_blue, 4) == MSYS_MTL_OK);
        assert(msys_mtl_copy_texture_to_buffer(stex, rbuf, 0, 0, 0, 0, 4, 4) == MSYS_MTL_OK);
        submit_and_wait();
        uint8_t rpx[64] = {0};
        assert(msys_mtl_read_buffer(rbuf, 0, rpx, sizeof(rpx)) == MSYS_MTL_OK);
        assert(rpx[0] == 0 && rpx[1] == 0 && rpx[2] == 255 && rpx[3] == 255);
        assert(rpx[4] == 255 && rpx[5] == 0 && rpx[6] == 0 && rpx[7] == 255);
        assert(msys_mtl_destroy_buffer(rbuf) == MSYS_MTL_OK);

        // 5h. Pending clear -> destroy_texture drops without opening a clear encoder.
        msys_mtl_debug_counters(NULL, &ce0, &ca0);
        assert(msys_mtl_clear_color_texture(stex, 0.5f, 0.5f, 0.5f, 1.0f) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_texture_view(sview) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_texture(stex) == MSYS_MTL_OK);
        assert(msys_mtl_submit() == MSYS_MTL_OK);
        msys_mtl_debug_counters(NULL, &ce1, &ca1);
        assert(ce1 == ce0);
        assert(msys_mtl_destroy_sampler(ss) == MSYS_MTL_OK);
        printf("[metal_test] OK deferred & combined clears + Private texture readback\n");
    }

    // 6. Stage-masked UBO replay across pipeline switch + set*BufferOffset + 16-slot texel-buffer LRU + deferred destroy.
    {
        MsysMtlPipelineDesc p_vs = {0}, p_fs = {0}, p_tb = {0};
        p_vs.library_id = lib; p_vs.vertex_entry = "vs_ubo"; p_vs.fragment_entry = "fs_pass";
        p_vs.color_format = MSYS_MTL_FMT_RGBA8_UNORM; p_vs.write_mask = 0xFu;
        p_fs.library_id = lib; p_fs.vertex_entry = "vs_fs"; p_fs.fragment_entry = "fs_ubo";
        p_fs.color_format = MSYS_MTL_FMT_RGBA8_UNORM; p_fs.write_mask = 0xFu;
        p_tb.library_id = lib; p_tb.vertex_entry = "vs_fs"; p_tb.fragment_entry = "fs_tb";
        p_tb.color_format = MSYS_MTL_FMT_RGBA8_UNORM; p_tb.write_mask = 0xFu; p_tb.push_const_bytes = 16;
        uint64_t pipe_vs = 0, pipe_fs = 0, pipe_tb = 0;
        assert(msys_mtl_compile_pipeline(&p_vs, &pipe_vs) == MSYS_MTL_OK);
        assert(msys_mtl_compile_pipeline(&p_fs, &pipe_fs) == MSYS_MTL_OK);
        assert(msys_mtl_compile_pipeline(&p_tb, &pipe_tb) == MSYS_MTL_OK);

        uint64_t ubo = 0;
        assert(msys_mtl_create_buffer(MSYS_MTL_BUF_UNIFORM | MSYS_MTL_BUF_COPY_DST, 512, &ubo) == MSYS_MTL_OK);
        const float c_red[4] = { 1, 0, 0, 1 };
        const float c_grn[4] = { 0, 1, 0, 1 };
        assert(msys_mtl_write_buffer(ubo, 0, c_red, 16) == MSYS_MTL_OK);
        assert(msys_mtl_write_buffer(ubo, 256, c_grn, 16) == MSYS_MTL_OK);

        // 20 distinct 256-byte-aligned texel-buffer slices (forces eviction of 16-slot LRU cache),
        // plus non-256-multiple tail size (20 * 256 + 16 + 16 = 5152) to verify no tail truncation.
        uint64_t tbb = 0;
        const uint64_t tb_size = 20u * 256u + 32u;
        assert(msys_mtl_create_buffer(MSYS_MTL_BUF_TEXEL_BUFFER | MSYS_MTL_BUF_COPY_DST, tb_size, &tbb) == MSYS_MTL_OK);
        for (uint32_t i = 0; i < 20u; i++) {
            const uint32_t v[4] = { i * 10u, 100u, 200u, 255u };
            assert(msys_mtl_write_buffer(tbb, (uint64_t)i * 256u, v, 16) == MSYS_MTL_OK);
        }
        const uint32_t tail_v[4] = { 77u, 88u, 99u, 255u };
        assert(msys_mtl_write_buffer(tbb, 20u * 256u + 16u, tail_v, 16) == MSYS_MTL_OK);

        MsysMtlColorAtt uca = { view, 1, 0, { 0, 0, 0, 1 } };
        assert(msys_mtl_begin_render_pass(&rpd, &uca, 1) == MSYS_MTL_OK);
        // Bind UBO@0 while VS-only pipeline is active -> left [0..4) red.
        assert(msys_mtl_set_pipeline(pipe_vs) == MSYS_MTL_OK);
        assert(msys_mtl_set_uniform_buffer(1, ubo, 0, 16) == MSYS_MTL_OK);
        assert(msys_mtl_enable_scissor(0, 0, 4, 16) == MSYS_MTL_OK);
        assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_OK);
        // Rebind same UBO at offset 256 (setVertexBufferOffset) -> [4..8) green.
        assert(msys_mtl_set_uniform_buffer(1, ubo, 256, 16) == MSYS_MTL_OK);
        assert(msys_mtl_enable_scissor(4, 0, 4, 16) == MSYS_MTL_OK);
        assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_OK);
        // Switch to FS-only pipeline WITHOUT re-calling set_uniform_buffer -> [8..12) MUST still be green!
        assert(msys_mtl_set_pipeline(pipe_fs) == MSYS_MTL_OK);
        assert(msys_mtl_enable_scissor(8, 0, 4, 16) == MSYS_MTL_OK);
        assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_OK);
        // Exercise 20 texel-buffer views + tail texel at index 1 -> [12..16) = (77,88,99,255).
        assert(msys_mtl_set_pipeline(pipe_tb) == MSYS_MTL_OK);
        assert(msys_mtl_enable_scissor(12, 0, 4, 16) == MSYS_MTL_OK);
        const uint32_t pc0[4] = { 0, 0, 0, 0 };
        assert(msys_mtl_push_constants(pc0, 16) == MSYS_MTL_OK);
        for (uint32_t i = 0; i < 20u; i++) {
            assert(msys_mtl_set_texel_buffer(2, tbb, (uint64_t)i * 256u, 16, MSYS_MTL_FMT_RGBA32_UINT) == MSYS_MTL_OK);
            assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_OK);
        }
        const uint32_t pc1[4] = { 1, 0, 0, 0 };
        assert(msys_mtl_push_constants(pc1, 16) == MSYS_MTL_OK);
        assert(msys_mtl_set_texel_buffer(2, tbb, 20u * 256u, 32, MSYS_MTL_FMT_RGBA32_UINT) == MSYS_MTL_OK);
        assert(msys_mtl_draw(3, 1, 0, 0) == MSYS_MTL_OK);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);

        // Destroy resources immediately BEFORE submit/wait to exercise deferred destruction
        // with commandBufferWithUnretainedReferences under MTL_DEBUG_LAYER=1.
        uint64_t fd = msys_mtl_acquire_fence();
        assert(msys_mtl_destroy_buffer(ubo) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_buffer(tbb) == MSYS_MTL_OK);
        assert(msys_mtl_submit() == MSYS_MTL_OK);
        assert(msys_mtl_destroy_pipeline(pipe_vs) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_pipeline(pipe_fs) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_pipeline(pipe_tb) == MSYS_MTL_OK);
        sig = 0;
        assert(msys_mtl_wait_fence(fd, 5000000000ULL, &sig) == MSYS_MTL_OK && sig == 1);

        assert(msys_mtl_read_texture(tex, 0, 0, 0, 0, 16, 16, px, sizeof(px)) == MSYS_MTL_OK);
        const uint8_t *p0 = &px[(2 * 16 + 1) * 4];
        const uint8_t *p1 = &px[(2 * 16 + 5) * 4];
        const uint8_t *p2 = &px[(2 * 16 + 9) * 4];
        const uint8_t *p3 = &px[(2 * 16 + 13) * 4];
        assert(p0[0] == 255 && p0[1] == 0 && p0[2] == 0);
        assert(p1[0] == 0 && p1[1] == 255 && p1[2] == 0);
        assert(p2[0] == 0 && p2[1] == 255 && p2[2] == 0);
        assert(p3[0] == 77 && p3[1] == 88 && p3[2] == 99 && p3[3] == 255);
        printf("[metal_test] OK stage-mask replay + set*BufferOffset + 16-slot TB LRU + deferred destroy\n");
    }

    // 6b. Hardware mipmap generation (msys_mtl_generate_mipmaps): RGBA8_UNORM, RGBA16_FLOAT,
    //     clear-before-mipgen, 1-mip no-op, invalid handle, active render pass, depth/int rejection.
    {
        const uint32_t rt_usage = MSYS_MTL_TEX_RENDER_ATTACHMENT | MSYS_MTL_TEX_BINDING
            | MSYS_MTL_TEX_COPY_SRC | MSYS_MTL_TEX_COPY_DST;

        // Invalid handles.
        assert(msys_mtl_generate_mipmaps(0u) == MSYS_MTL_ERR_INVALID_HANDLE);
        assert(msys_mtl_generate_mipmaps(0xDEADBEEFULL) == MSYS_MTL_ERR_INVALID_HANDLE);

        // 4x4 RGBA8_UNORM (3 mips): 4 solid 2x2 quadrants -> exact mip 1 & averaged mip 2.
        MsysMtlTextureDesc d8 = { rt_usage, MSYS_MTL_FMT_RGBA8_UNORM, 4, 4, 1, 3 };
        uint64_t t8 = 0;
        assert(msys_mtl_create_texture(&d8, &t8) == MSYS_MTL_OK);
        uint8_t src8[4 * 4 * 4];
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                uint8_t *p = &src8[(y * 4 + x) * 4];
                if (x < 2 && y < 2)      { p[0] = 255; p[1] = 0;   p[2] = 0;   p[3] = 255; }
                else if (x >= 2 && y < 2){ p[0] = 0;   p[1] = 255; p[2] = 0;   p[3] = 255; }
                else if (x < 2)          { p[0] = 0;   p[1] = 0;   p[2] = 255; p[3] = 255; }
                else                     { p[0] = 255; p[1] = 255; p[2] = 255; p[3] = 255; }
            }
        }
        assert(msys_mtl_write_texture(t8, 0, 0, 0, 0, 4, 4, src8, sizeof(src8)) == MSYS_MTL_OK);
        assert(msys_mtl_generate_mipmaps(t8) == MSYS_MTL_OK);
        uint8_t m1[2 * 2 * 4] = {0};
        uint8_t m2[4] = {0};
        assert(msys_mtl_read_texture(t8, 1, 0, 0, 0, 2, 2, m1, sizeof(m1)) == MSYS_MTL_OK);
        assert(msys_mtl_read_texture(t8, 2, 0, 0, 0, 1, 1, m2, sizeof(m2)) == MSYS_MTL_OK);
        assert(m1[0] == 255 && m1[1] == 0   && m1[2] == 0   && m1[3] == 255);
        assert(m1[4] == 0   && m1[5] == 255 && m1[6] == 0   && m1[7] == 255);
        assert(m1[8] == 0   && m1[9] == 0   && m1[10] == 255 && m1[11] == 255);
        assert(m1[12] == 255 && m1[13] == 255 && m1[14] == 255 && m1[15] == 255);
        assert(m2[0] >= 126 && m2[0] <= 129);
        assert(m2[1] >= 126 && m2[1] <= 129);
        assert(m2[2] >= 126 && m2[2] <= 129);
        assert(m2[3] == 255);

        // Clear before mipgen propagates clear color into mip 1 and mip 2.
        assert(msys_mtl_clear_color_texture(t8, 0.25f, 0.5f, 0.75f, 1.0f) == MSYS_MTL_OK);
        assert(msys_mtl_generate_mipmaps(t8) == MSYS_MTL_OK);
        memset(m1, 0, sizeof(m1));
        memset(m2, 0, sizeof(m2));
        assert(msys_mtl_read_texture(t8, 1, 0, 0, 0, 2, 2, m1, sizeof(m1)) == MSYS_MTL_OK);
        assert(msys_mtl_read_texture(t8, 2, 0, 0, 0, 1, 1, m2, sizeof(m2)) == MSYS_MTL_OK);
        assert(m1[0] >= 62 && m1[0] <= 65 && m1[1] >= 126 && m1[1] <= 129 && m1[2] >= 190 && m1[2] <= 193 && m1[3] == 255);
        assert(m2[0] >= 62 && m2[0] <= 65 && m2[1] >= 126 && m2[1] <= 129 && m2[2] >= 190 && m2[2] <= 193 && m2[3] == 255);

        // Active render pass must fail with MSYS_MTL_ERR_PASS_ACTIVE.
        MsysMtlColorAtt mca = { view, 0, 0, { 0, 0, 0, 1 } };
        assert(msys_mtl_begin_render_pass(&rpd, &mca, 1) == MSYS_MTL_OK);
        assert(msys_mtl_generate_mipmaps(t8) == MSYS_MTL_ERR_PASS_ACTIVE);
        assert(msys_mtl_end_render_pass() == MSYS_MTL_OK);

        // 4x4 RGBA16_FLOAT (3 mips): quadrants 1.0, 3.0, 0.0, 4.0 -> mip 2 == 2.0 (0x4000).
        MsysMtlTextureDesc d16 = { rt_usage, MSYS_MTL_FMT_RGBA16_FLOAT, 4, 4, 1, 3 };
        uint64_t t16 = 0;
        assert(msys_mtl_create_texture(&d16, &t16) == MSYS_MTL_OK);
        uint16_t src16[4 * 4 * 4];
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) {
                uint16_t hv = (x < 2 && y < 2) ? 0x3C00u
                    : (x >= 2 && y < 2) ? 0x4200u
                    : (x < 2) ? 0x0000u : 0x4400u;
                uint16_t *p = &src16[(y * 4 + x) * 4];
                p[0] = hv; p[1] = hv; p[2] = hv; p[3] = 0x3C00u;
            }
        }
        assert(msys_mtl_write_texture(t16, 0, 0, 0, 0, 4, 4, src16, sizeof(src16)) == MSYS_MTL_OK);
        assert(msys_mtl_generate_mipmaps(t16) == MSYS_MTL_OK);
        uint16_t h1[2 * 2 * 4] = {0};
        uint16_t h2[4] = {0};
        assert(msys_mtl_read_texture(t16, 1, 0, 0, 0, 2, 2, h1, sizeof(h1)) == MSYS_MTL_OK);
        assert(msys_mtl_read_texture(t16, 2, 0, 0, 0, 1, 1, h2, sizeof(h2)) == MSYS_MTL_OK);
        assert(h1[0] == 0x3C00u && h1[4] == 0x4200u && h1[8] == 0x0000u && h1[12] == 0x4400u);
        assert(h2[0] == 0x4000u && h2[1] == 0x4000u && h2[2] == 0x4000u && h2[3] == 0x3C00u);

        // Additional filterable color formats (RG11B10_FLOAT, RGBA8_SNORM, RGBA16_UNORM).
        const uint32_t ok_fmts[3] = {
            MSYS_MTL_FMT_RG11B10_FLOAT, MSYS_MTL_FMT_RGBA8_SNORM, MSYS_MTL_FMT_RGBA16_UNORM
        };
        for (int i = 0; i < 3; i++) {
            MsysMtlTextureDesc df = { rt_usage, ok_fmts[i], 4, 4, 1, 3 };
            uint64_t tf = 0;
            assert(msys_mtl_create_texture(&df, &tf) == MSYS_MTL_OK);
            assert(msys_mtl_generate_mipmaps(tf) == MSYS_MTL_OK);
            assert(msys_mtl_destroy_texture(tf) == MSYS_MTL_OK);
        }

        // mips == 1 is a no-op and preserves a deferred pending clear without opening a blit encoder.
        MsysMtlTextureDesc d1 = { rt_usage, MSYS_MTL_FMT_RGBA8_UNORM, 4, 4, 1, 1 };
        uint64_t t1 = 0;
        assert(msys_mtl_create_texture(&d1, &t1) == MSYS_MTL_OK);
        assert(msys_mtl_clear_color_texture(t1, 1.0f, 0.0f, 0.5f, 1.0f) == MSYS_MTL_OK);
        uint64_t be0 = 0, ce0 = 0, ca0 = 0, be1 = 0, ce1 = 0, ca1 = 0;
        msys_mtl_debug_counters(&be0, &ce0, &ca0);
        assert(msys_mtl_generate_mipmaps(t1) == MSYS_MTL_OK);
        msys_mtl_debug_counters(&be1, &ce1, &ca1);
        assert(be1 == be0 && ce1 == ce0);
        uint8_t p1[4] = {0};
        assert(msys_mtl_read_texture(t1, 0, 0, 0, 0, 1, 1, p1, sizeof(p1)) == MSYS_MTL_OK);
        assert(p1[0] == 255 && p1[1] == 0 && p1[2] >= 126 && p1[2] <= 129 && p1[3] == 255);

        // Depth and integer formats return MSYS_MTL_ERR_UNSUPPORTED.
        const uint32_t bad_fmts[4] = {
            MSYS_MTL_FMT_D32_FLOAT, MSYS_MTL_FMT_RGBA8_UINT,
            MSYS_MTL_FMT_R32_SINT, MSYS_MTL_FMT_RGB10A2_UINT
        };
        for (int i = 0; i < 4; i++) {
            MsysMtlTextureDesc db = { rt_usage, bad_fmts[i], 4, 4, 1, 3 };
            uint64_t tb = 0;
            assert(msys_mtl_create_texture(&db, &tb) == MSYS_MTL_OK);
            assert(msys_mtl_generate_mipmaps(tb) == MSYS_MTL_ERR_UNSUPPORTED);
            assert(msys_mtl_destroy_texture(tb) == MSYS_MTL_OK);
        }

        assert(msys_mtl_destroy_texture(t1) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_texture(t16) == MSYS_MTL_OK);
        assert(msys_mtl_destroy_texture(t8) == MSYS_MTL_OK);
        assert(msys_mtl_generate_mipmaps(t8) == MSYS_MTL_ERR_INVALID_HANDLE);
        submit_and_wait();
        printf("[metal_test] OK msys_mtl_generate_mipmaps (RGBA8, RGBA16F, clear, 1-mip, errors, depth/int)\n");
    }

    // 7. GPU stats reset/get API sanity.
    {
        uint64_t gn = 0;
        double gavg = 0, gmin = 0, gmax = 0;
        msys_mtl_get_gpu_stats(&gn, &gavg, &gmin, &gmax);
        printf("[metal_test] gpu_stats before reset: n=%llu avg=%.3f\n", (unsigned long long)gn, gavg);
        msys_mtl_reset_gpu_stats();
        msys_mtl_get_gpu_stats(&gn, &gavg, &gmin, &gmax);
        assert(gn == 0u && gavg == 0.0 && gmin == 0.0 && gmax == 0.0);
    }

    // 8. Clean teardown & zero-leak check.
    assert(msys_mtl_destroy_pipeline(samp_pipe) == MSYS_MTL_OK);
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
