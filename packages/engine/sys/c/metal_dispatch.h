// Standalone C ABI for Marrow's native macOS Metal 3 backend (Renderpearl / rhi.GpuDispatch).
// Compiled only on macOS with: clang -fobjc-arc -framework Metal -framework QuartzCore -framework Foundation
#ifndef MARROW_METAL_DISPATCH_H
#define MARROW_METAL_DISPATCH_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// Status codes (0 = OK; negative values mirror rhi.RhiError).
#define MSYS_MTL_OK                   0
#define MSYS_MTL_ERR_NOT_READY       -1
#define MSYS_MTL_ERR_INVALID_HANDLE  -2
#define MSYS_MTL_ERR_INVALID_ARG     -3
#define MSYS_MTL_ERR_OUT_OF_BOUNDS   -4
#define MSYS_MTL_ERR_OVERLAP         -5
#define MSYS_MTL_ERR_UNSUPPORTED     -6
#define MSYS_MTL_ERR_MISSING_USAGE   -7
#define MSYS_MTL_ERR_PASS_ACTIVE     -8
#define MSYS_MTL_ERR_NO_ACTIVE_PASS  -9
#define MSYS_MTL_ERR_SHADER_COMPILE -10
#define MSYS_MTL_ERR_OUT_OF_MEMORY  -11
#define MSYS_MTL_ERR_BAD_STREAM     -12
#define MSYS_MTL_ERR_GPU_FAULT      -13

// MRHI v1 binary command-stream constants (matches packages/engine/rhi/cmd_buf.blood).
#define MSYS_MRHI_MAGIC   0x4948524Du
#define MSYS_MRHI_VERSION 1u

// Exact Minecraft 26.4.1 Renderpearl GpuBuffer usage bits (matches rhi.BUF_USAGE_*).
#define MSYS_MTL_BUF_MAP_READ         1u
#define MSYS_MTL_BUF_MAP_WRITE        2u
#define MSYS_MTL_BUF_CLIENT_STORAGE   4u
#define MSYS_MTL_BUF_COPY_DST         8u
#define MSYS_MTL_BUF_COPY_SRC        16u
#define MSYS_MTL_BUF_VERTEX          32u
#define MSYS_MTL_BUF_INDEX           64u
#define MSYS_MTL_BUF_UNIFORM        128u
#define MSYS_MTL_BUF_TEXEL_BUFFER   256u
#define MSYS_MTL_BUF_INDIRECT       512u
#define MSYS_MTL_BUF_ALL           1023u

// Exact Minecraft 26.4.1 Renderpearl GpuTexture usage bits (matches rhi.TEX_USAGE_*).
#define MSYS_MTL_TEX_COPY_DST          1u
#define MSYS_MTL_TEX_COPY_SRC          2u
#define MSYS_MTL_TEX_BINDING           4u
#define MSYS_MTL_TEX_RENDER_ATTACHMENT 8u
#define MSYS_MTL_TEX_CUBEMAP          16u
#define MSYS_MTL_TEX_ALL              31u

// Exact rhi.FEAT_* bits.
#define MSYS_MTL_FEAT_WIREFRAME           (1u << 1)
#define MSYS_MTL_FEAT_DRAW_PARAMS         (1u << 2)
#define MSYS_MTL_FEAT_MULTI_DRAW_DIRECT   (1u << 3)
#define MSYS_MTL_FEAT_MULTI_DRAW_INDIRECT (1u << 5)
#define MSYS_MTL_FEAT_DRAW_INDIRECT       (1u << 6)
#define MSYS_MTL_FEAT_FIRST_INSTANCE      (1u << 7)
#define MSYS_MTL_FEAT_PERSISTENT_MAP      (1u << 8)

// Reserved Metal buffer index for push constants (up to 128 bytes via set*Bytes).
#define MSYS_MTL_VBO_SLOT_BASE   16u
#define MSYS_MTL_PUSH_CONST_SLOT 30u
#define MSYS_MTL_MAX_PUSH_CONST  128u
#define MSYS_MTL_MAX_COLOR_ATTS  8u

// Pixel format subset mapped from rhi.GpuFormat (0 = none/invalid).
typedef enum MsysMtlFormat {
    MSYS_MTL_FMT_NONE = 0,
    MSYS_MTL_FMT_R8_UNORM = 1,
    MSYS_MTL_FMT_RG8_UNORM = 2,
    MSYS_MTL_FMT_RGBA8_UNORM = 3,
    MSYS_MTL_FMT_BGRA8_UNORM = 4,
    MSYS_MTL_FMT_R16_FLOAT = 5,
    MSYS_MTL_FMT_RG16_FLOAT = 6,
    MSYS_MTL_FMT_RGBA16_FLOAT = 7,
    MSYS_MTL_FMT_R32_FLOAT = 8,
    MSYS_MTL_FMT_RG32_FLOAT = 9,
    MSYS_MTL_FMT_RGBA32_FLOAT = 10,
    MSYS_MTL_FMT_R32_UINT = 11,
    MSYS_MTL_FMT_RGBA32_UINT = 12,
    MSYS_MTL_FMT_RGB10A2_UNORM = 13,
    MSYS_MTL_FMT_RG11B10_FLOAT = 14,
    MSYS_MTL_FMT_D16_UNORM = 15,
    MSYS_MTL_FMT_D32_FLOAT = 16,
    MSYS_MTL_FMT_D32_FLOAT_S8_UINT = 17,
    MSYS_MTL_FMT_D24_UNORM_S8_UINT = 18,
    MSYS_MTL_FMT_S8_UINT = 19,
    MSYS_MTL_FMT_R32_SINT = 20,
    MSYS_MTL_FMT_RG32_UINT = 21,
    MSYS_MTL_FMT_RG32_SINT = 22,
    MSYS_MTL_FMT_RGBA32_SINT = 23,
    MSYS_MTL_FMT_RGBA16_UINT = 24,
    MSYS_MTL_FMT_RGBA16_SINT = 25,
    MSYS_MTL_FMT_RGBA8_UINT = 26,
    MSYS_MTL_FMT_RGBA8_SINT = 27,
    MSYS_MTL_FMT_R16_UINT = 28,
    MSYS_MTL_FMT_R16_SINT = 29,
    MSYS_MTL_FMT_RG16_UINT = 30,
    MSYS_MTL_FMT_RG16_SINT = 31,
    MSYS_MTL_FMT_R8_UINT = 32,
    MSYS_MTL_FMT_R8_SINT = 33,
    MSYS_MTL_FMT_R8_SNORM = 34,
    MSYS_MTL_FMT_RG8_SNORM = 35,
    MSYS_MTL_FMT_RGBA8_SNORM = 36,
    MSYS_MTL_FMT_R16_UNORM = 37,
    MSYS_MTL_FMT_R16_SNORM = 38,
    MSYS_MTL_FMT_RG16_UNORM = 39,
    MSYS_MTL_FMT_RG16_SNORM = 40,
    MSYS_MTL_FMT_RGBA16_UNORM = 41,
    MSYS_MTL_FMT_RGBA16_SNORM = 42,
    MSYS_MTL_FMT_RG8_UINT = 43,
    MSYS_MTL_FMT_RG8_SINT = 44,
    MSYS_MTL_FMT_RGB10A2_UINT = 45
} MsysMtlFormat;

typedef struct MsysMtlTextureDesc {
    uint32_t usage;
    uint32_t format;          // MsysMtlFormat
    uint32_t width;
    uint32_t height;
    uint32_t depth_or_layers;
    uint32_t mip_levels;
} MsysMtlTextureDesc;

typedef struct MsysMtlSamplerDesc {
    uint32_t address_u;       // 0 = Repeat, 1 = ClampToEdge
    uint32_t address_v;       // 0 = Repeat, 1 = ClampToEdge
    uint32_t min_filter;      // 0 = Nearest, 1 = Linear
    uint32_t mag_filter;      // 0 = Nearest, 1 = Linear
    uint32_t max_anisotropy;  // 1..16
    uint32_t has_max_lod;
    float max_lod;
} MsysMtlSamplerDesc;

typedef struct MsysMtlPipelineDesc {
    uint64_t library_id;
    const char *vertex_entry;
    const char *fragment_entry;
    uint32_t color_format;    // MsysMtlFormat
    uint32_t depth_format;    // MsysMtlFormat (0 = none)
    uint32_t topology;        // 0 = Triangles, 1 = TriangleStrip, 2 = Lines, 3 = LineStrip, 4 = Points, 5 = TriangleFan
    uint32_t wireframe;       // 0 = Fill, 1 = Wireframe
    uint32_t cull_back;       // 0 = None, 1 = Back
    uint32_t depth_test;      // 0/1
    uint32_t depth_write;     // 0/1
    uint32_t depth_compare;   // 0=Always,1=Less,2=LessEq,3=Eq,4=NotEq,5=GreaterEq,6=Greater,7=Never
    uint32_t blend_enabled;   // 0/1 (standard srcAlpha / 1-srcAlpha when enabled and factors are 0)
    uint32_t write_mask;      // bit0=R, bit1=G, bit2=B, bit3=A
    uint32_t push_const_bytes;
    uint64_t fragment_library_id; // 0 = reuse library_id
} MsysMtlPipelineDesc;

typedef struct MsysMtlColorAtt {
    uint64_t view_id;
    uint32_t load_op;         // 0 = Load, 1 = Clear, 2 = DontCare
    uint32_t store_op;        // 0 = Store, 1 = DontCare
    float clear_rgba[4];
} MsysMtlColorAtt;

typedef struct MsysMtlRenderPassDesc {
    uint32_t x;
    uint32_t y;
    uint32_t width;
    uint32_t height;
    uint64_t depth_view_id;   // 0 = none
    uint32_t depth_load_op;   // 0 = Load, 1 = Clear, 2 = DontCare
    uint32_t depth_store_op;  // 0 = Store, 1 = DontCare
    double clear_depth;
    uint32_t clear_stencil;
} MsysMtlRenderPassDesc;

// Device lifecycle and queries.
int32_t  msys_mtl_init(void);
void     msys_mtl_shutdown(void);
int32_t  msys_mtl_ready(void);
int32_t  msys_mtl_device_name(char *out, uint64_t cap);
uint32_t msys_mtl_features_mask(void);
uint32_t msys_mtl_max_texture_size(void);
uint64_t msys_mtl_max_buffer_length(void);
uint32_t msys_mtl_min_uniform_alignment(void);
uint64_t msys_mtl_live_handle_count(void);
int32_t  msys_mtl_memory_info(uint64_t *out_budget, uint64_t *out_used, uint32_t *out_flags);
int32_t  msys_mtl_last_error(char *out, uint64_t cap);

// Buffers.
int32_t msys_mtl_create_buffer(uint32_t usage, uint64_t size, uint64_t *out_id);
int32_t msys_mtl_destroy_buffer(uint64_t id);
int32_t msys_mtl_write_buffer(uint64_t id, uint64_t off, const void *data, uint64_t len);
int32_t msys_mtl_read_buffer(uint64_t id, uint64_t off, void *out, uint64_t len);
int32_t msys_mtl_copy_buffer(uint64_t src_id, uint64_t src_off, uint64_t dst_id, uint64_t dst_off, uint64_t len);
void   *msys_mtl_buffer_contents(uint64_t id);

// Textures, views, and samplers.
int32_t msys_mtl_create_texture(const MsysMtlTextureDesc *desc, uint64_t *out_id);
int32_t msys_mtl_destroy_texture(uint64_t id);
int32_t msys_mtl_create_texture_view(uint64_t tex_id, uint32_t base_mip, uint32_t mip_levels, uint64_t *out_id);
int32_t msys_mtl_destroy_texture_view(uint64_t id);
int32_t msys_mtl_write_texture(uint64_t tex_id, uint32_t mip, uint32_t layer, uint32_t x, uint32_t y, uint32_t w, uint32_t h, const void *data, uint64_t len);
int32_t msys_mtl_read_texture(uint64_t tex_id, uint32_t mip, uint32_t layer, uint32_t x, uint32_t y, uint32_t w, uint32_t h, void *out, uint64_t cap);
int32_t msys_mtl_create_sampler(const MsysMtlSamplerDesc *desc, uint64_t *out_id);
int32_t msys_mtl_destroy_sampler(uint64_t id);
int32_t msys_mtl_clear_color_texture(uint64_t tex_id, float r, float g, float b, float a);
int32_t msys_mtl_clear_depth_texture(uint64_t tex_id, double depth);
int32_t msys_mtl_clear_color_and_depth_textures(uint64_t color_tex_id, float r, float g, float b, float a, uint64_t depth_tex_id, double depth);
int32_t msys_mtl_clear_stencil_texture(uint64_t tex_id, uint32_t stencil);
int32_t msys_mtl_copy_texture_to_buffer(uint64_t tex_id, uint64_t buf_id, uint64_t buf_off, uint32_t mip, uint32_t x, uint32_t y, uint32_t w, uint32_t h);
int32_t msys_mtl_copy_buffer_to_texture(uint64_t buf_id, uint64_t buf_off, uint32_t row_bytes, uint64_t tex_id, uint32_t mip, uint32_t layer, uint32_t x, uint32_t y, uint32_t w, uint32_t h);
int32_t msys_mtl_copy_texture_to_texture(uint64_t src_id, uint64_t dst_id, uint32_t mip, uint32_t sx, uint32_t sy, uint32_t dx, uint32_t dy, uint32_t w, uint32_t h);
int32_t msys_mtl_generate_mipmaps(uint64_t tex_id);

// MSL libraries (fed by SPIRV-Cross / lwjgl-spvc) and pipelines.
int32_t msys_mtl_create_msl_library(const char *msl_utf8, uint64_t len, uint64_t *out_id);
int32_t msys_mtl_destroy_library(uint64_t id);
int32_t msys_mtl_compile_pipeline(const MsysMtlPipelineDesc *desc, uint64_t *out_id);
typedef enum MsysMtlVertexFormat {
    MSYS_MTL_VF_INVALID = 0,
    MSYS_MTL_VF_FLOAT = 1,
    MSYS_MTL_VF_FLOAT2 = 2,
    MSYS_MTL_VF_FLOAT3 = 3,
    MSYS_MTL_VF_FLOAT4 = 4,
    MSYS_MTL_VF_UCHAR2_NORM = 5,
    MSYS_MTL_VF_UCHAR4_NORM = 6,
    MSYS_MTL_VF_CHAR4_NORM = 7,
    MSYS_MTL_VF_UCHAR2 = 8,
    MSYS_MTL_VF_UCHAR4 = 9,
    MSYS_MTL_VF_CHAR4 = 10,
    MSYS_MTL_VF_SHORT2 = 11,
    MSYS_MTL_VF_USHORT2 = 12,
    MSYS_MTL_VF_SHORT2_NORM = 13,
    MSYS_MTL_VF_USHORT2_NORM = 14,
    MSYS_MTL_VF_SHORT4 = 15,
    MSYS_MTL_VF_USHORT4 = 16,
    MSYS_MTL_VF_INT = 17,
    MSYS_MTL_VF_UINT = 18,
    MSYS_MTL_VF_INT2 = 19,
    MSYS_MTL_VF_UINT2 = 20,
    MSYS_MTL_VF_INT4 = 21,
    MSYS_MTL_VF_UINT4 = 22,
    MSYS_MTL_VF_HALF2 = 23,
    MSYS_MTL_VF_HALF4 = 24,
    MSYS_MTL_VF_CHAR3_NORM = 25,
    MSYS_MTL_VF_UCHAR3_NORM = 26,
    MSYS_MTL_VF_UCHAR = 27,
    MSYS_MTL_VF_UCHAR_NORM = 28,
    MSYS_MTL_VF_CHAR_NORM = 29,
    MSYS_MTL_VF_USHORT = 30,
    MSYS_MTL_VF_SHORT = 31,
    MSYS_MTL_VF_INT3 = 32,
    MSYS_MTL_VF_UINT3 = 33,
    MSYS_MTL_VF_SHORT3 = 34,
    MSYS_MTL_VF_USHORT3 = 35,
    MSYS_MTL_VF_SHORT3_NORM = 36,
    MSYS_MTL_VF_USHORT3_NORM = 37,
    MSYS_MTL_VF_SHORT4_NORM = 38,
    MSYS_MTL_VF_USHORT4_NORM = 39,
    MSYS_MTL_VF_CHAR = 40,
    MSYS_MTL_VF_CHAR2 = 41,
    MSYS_MTL_VF_CHAR2_NORM = 42,
    MSYS_MTL_VF_CHAR3 = 43,
    MSYS_MTL_VF_UCHAR3 = 44,
    MSYS_MTL_VF_HALF = 45,
    MSYS_MTL_VF_HALF3 = 46,
    MSYS_MTL_VF_UINT1010102_NORM = 47,
    MSYS_MTL_VF_SHORT_NORM = 48,
    MSYS_MTL_VF_USHORT_NORM = 49
} MsysMtlVertexFormat;

typedef struct MsysMtlVertexBuf {
    uint32_t slot;
    uint32_t stride;
    uint32_t step_rate;  // 0 = per-vertex, >=1 = per-instance
} MsysMtlVertexBuf;

typedef struct MsysMtlVertexAttr {
    uint32_t location;
    uint32_t buffer_slot;
    uint32_t offset;
    uint32_t format;      // MsysMtlVertexFormat
} MsysMtlVertexAttr;

typedef struct MsysMtlBlendDesc {
    uint32_t enabled;
    uint32_t src_rgb;     // Renderpearl BlendFactor ordinal (0..14)
    uint32_t dst_rgb;
    uint32_t op_rgb;      // Renderpearl BlendOp ordinal (0..4)
    uint32_t src_alpha;
    uint32_t dst_alpha;
    uint32_t op_alpha;
    uint32_t write_mask;
} MsysMtlBlendDesc;

int32_t msys_mtl_compile_pipeline_ex(
    const MsysMtlPipelineDesc *desc,
    const MsysMtlVertexBuf *vbs, uint32_t vb_count,
    const MsysMtlVertexAttr *vas, uint32_t va_count,
    const MsysMtlBlendDesc *blend,
    uint64_t *out_id);
typedef struct MsysMtlColorTargetDesc {
    uint32_t format; // MsysMtlFormat
    MsysMtlBlendDesc blend;
} MsysMtlColorTargetDesc;

int32_t msys_mtl_compile_pipeline_mrt(
    const MsysMtlPipelineDesc *desc,
    const MsysMtlVertexBuf *vbs, uint32_t vb_count,
    const MsysMtlVertexAttr *vas, uint32_t va_count,
    const MsysMtlColorTargetDesc *targets, uint32_t target_count,
    uint64_t *out_id);
typedef struct MsysMtlStencilFace {
    uint32_t fail_op;       // 0=Keep,1=Zero,2=Replace,3=IncClamp,4=DecClamp,5=Invert,6=IncWrap,7=DecWrap
    uint32_t pass_op;
    uint32_t depth_fail_op;
    uint32_t compare;       // 0=Always..7=Never (matches depth_compare)
    uint32_t read_mask;
    uint32_t write_mask;
    uint32_t reference;
} MsysMtlStencilFace;

int32_t msys_mtl_set_pipeline_stencil(uint64_t pipe_id, const MsysMtlStencilFace *front, const MsysMtlStencilFace *back);
int32_t msys_mtl_set_depth_bias(float depth_bias, float slope_scale, float clamp);
int32_t msys_mtl_destroy_pipeline(uint64_t id);

// Render pass recording.
int32_t msys_mtl_begin_render_pass(const MsysMtlRenderPassDesc *desc, const MsysMtlColorAtt *colors, uint32_t color_count);
int32_t msys_mtl_end_render_pass(void);
int32_t msys_mtl_set_pipeline(uint64_t pipe_id);
int32_t msys_mtl_set_uniform_buffer(uint32_t slot, uint64_t buf_id, uint64_t off, uint64_t len);
int32_t msys_mtl_set_texel_buffer(uint32_t slot, uint64_t buf_id, uint64_t off, uint64_t len, uint32_t fmt);
int32_t msys_mtl_set_uniform_texture(uint32_t slot, uint64_t view_id, uint64_t sampler_id);
int32_t msys_mtl_push_constants(const void *data, uint64_t len);
int32_t msys_mtl_set_viewport(int32_t x, int32_t y, uint32_t w, uint32_t h);
int32_t msys_mtl_enable_scissor(int32_t x, int32_t y, uint32_t w, uint32_t h);
int32_t msys_mtl_disable_scissor(void);
int32_t msys_mtl_set_vertex_buffer(uint32_t slot, uint64_t buf_id, uint64_t off, uint64_t len);
int32_t msys_mtl_set_index_buffer(uint64_t buf_id, uint32_t index_type); // 0 = u16, 1 = u32
int32_t msys_mtl_draw(uint32_t vertex_count, uint32_t instance_count, uint32_t first_vertex, uint32_t first_instance);
int32_t msys_mtl_draw_indexed(uint32_t index_count, uint32_t instance_count, uint32_t first_index, int32_t vertex_offset, uint32_t first_instance);
// Interleaved direct multi-draw matching VkMultiDrawInfoEXT (2x u32: firstVertex, vertexCount)
// and VkMultiDrawIndexedInfoEXT (3x u32/i32: firstIndex, indexCount, vertexOffset).
int32_t msys_mtl_multi_draw(const uint32_t *cmds, uint32_t instance_count, uint32_t first_instance, uint32_t draw_count);
int32_t msys_mtl_multi_draw_indexed(const uint32_t *cmds, uint32_t instance_count, uint32_t first_instance, uint32_t draw_count);
int32_t msys_mtl_draw_indirect(uint64_t args_buf, uint64_t off, uint64_t len, uint32_t draw_count);
int32_t msys_mtl_draw_indexed_indirect(uint64_t args_buf, uint64_t off, uint64_t len, uint32_t draw_count);

// Submission, coalesced submit-index fences, GPU stats, and CAMetalLayer presentation.
// Fences are coalesced to one MTLSharedEvent signal per msys_mtl_submit(); fence IDs are submit indices (>= 1).
int32_t  msys_mtl_submit(void);
uint64_t msys_mtl_current_submit_index(void);
uint64_t msys_mtl_acquire_fence(void);
uint64_t msys_mtl_signaled_value(void);
int32_t  msys_mtl_create_fence(uint64_t *out_id);
int32_t  msys_mtl_wait_fence(uint64_t id, uint64_t timeout_ns, int32_t *out_signaled);
int32_t  msys_mtl_destroy_fence(uint64_t id);
void     msys_mtl_reset_gpu_stats(void);
void     msys_mtl_get_gpu_stats(uint64_t *out_n, double *out_avg_ms, double *out_min_ms, double *out_max_ms);
void     msys_mtl_debug_counters(uint64_t *out_blit_encs, uint64_t *out_clear_encs, uint64_t *out_clears_absorbed);
int32_t msys_mtl_configure_layer(void *ca_metal_layer, uint32_t width, uint32_t height, int32_t vsync);
int32_t msys_mtl_present_layer(void *ca_metal_layer, uint64_t src_tex_id);

// Validates and replays an entire MRHI v1 binary command stream in one call.
// On success returns MSYS_MTL_OK and stores the executed command count in *out_executed (if non-NULL).
// On failure stops at the first bad record or Metal error and stores the count completed before it.
int32_t msys_mtl_replay_mrhi(const uint8_t *stream, uint64_t len, uint32_t *out_executed);

#ifdef __cplusplus
}
#endif

#endif