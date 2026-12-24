// Native macOS Metal 3 backend shim for Marrow (Renderpearl / rhi.GpuDispatch).
// Bypasses OpenGL 4.1 and MoltenVK. Requires ARC (-fobjc-arc).

#import <Foundation/Foundation.h>
#import <Metal/Metal.h>
#import <QuartzCore/CAMetalLayer.h>
#include <os/lock.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "metal_dispatch.h"

@interface MsysMtlBufEntry : NSObject
@property (nonatomic, strong) id<MTLBuffer> buf;
@property (nonatomic, assign) uint32_t usage;
@property (nonatomic, assign) uint64_t size;
@property (nonatomic, strong) id<MTLTexture> cachedTb;
@property (nonatomic, assign) uint64_t cachedTbOff;
@property (nonatomic, assign) uint64_t cachedTbLen;
@property (nonatomic, assign) uint32_t cachedTbFmt;
@end
@implementation MsysMtlBufEntry @end

@interface MsysMtlTexEntry : NSObject
@property (nonatomic, strong) id<MTLTexture> tex;
@property (nonatomic, assign) uint32_t usage;
@property (nonatomic, assign) uint32_t format;
@property (nonatomic, assign) uint32_t width;
@property (nonatomic, assign) uint32_t height;
@property (nonatomic, assign) uint32_t layers;
@property (nonatomic, assign) uint32_t mips;
@end
@implementation MsysMtlTexEntry @end

@interface MsysMtlPipeEntry : NSObject
@property (nonatomic, strong) id<MTLRenderPipelineState> pso;
@property (nonatomic, strong) id<MTLDepthStencilState> dss;
@property (nonatomic, assign) MTLCompareFunction depthCmp;
@property (nonatomic, assign) BOOL depthWrite;
@property (nonatomic, assign) BOOL hasStencil;
@property (nonatomic, assign) uint32_t stencilRefFront;
@property (nonatomic, assign) uint32_t stencilRefBack;
@property (nonatomic, assign) MTLPrimitiveType prim;
@property (nonatomic, assign) BOOL isFan;
@property (nonatomic, assign) MTLTriangleFillMode fill;
@property (nonatomic, assign) MTLCullMode cull;
@property (nonatomic, assign) uint32_t pushConstBytes;
@end
@implementation MsysMtlPipeEntry @end

@interface MsysMtlFenceEntry : NSObject
@property (nonatomic, assign) uint64_t targetValue;
@property (nonatomic, strong) id<MTLCommandBuffer> cmdBuf;
@end
@implementation MsysMtlFenceEntry @end

static id<MTLDevice> g_dev = nil;
static id<MTLCommandQueue> g_queue = nil;
static id<MTLBuffer> g_fan_ibo = nil;
static uint32_t g_fan_tris = 0;
static int g_gpu_stats_on = -1;
static uint64_t g_gpu_stats_n = 0;
static double g_gpu_stats_sum_ms = 0.0;
static double g_gpu_stats_min_ms = 1e30;
static double g_gpu_stats_max_ms = 0.0;

static void dump_gpu_stats(void) {
    if (g_gpu_stats_on == 1 && g_gpu_stats_n > 0) {
        fprintf(stderr, "[marrow-metal] gpu_stats n=%llu avg_ms=%.3f min_ms=%.3f max_ms=%.3f\n",
                (unsigned long long)g_gpu_stats_n,
                g_gpu_stats_sum_ms / (double)g_gpu_stats_n,
                g_gpu_stats_min_ms, g_gpu_stats_max_ms);
        fflush(stderr);
        g_gpu_stats_n = 0; g_gpu_stats_sum_ms = 0.0; g_gpu_stats_min_ms = 1e30; g_gpu_stats_max_ms = 0.0;
    }
}
static id<MTLCommandBuffer> g_cmd = nil;
static id<MTLRenderCommandEncoder> g_enc = nil;
static id<MTLSharedEvent> g_event = nil;
static uint64_t g_event_seq = 0;
static uint64_t g_next_id = 1;
static uint32_t g_pass_w = 0;
static uint32_t g_pass_h = 0;
static MTLScissorRect g_pass_area = { 0, 0, 0, 0 };
static id<MTLLibrary> g_clear_lib = nil;
static NSMutableDictionary<NSString *, id<MTLRenderPipelineState>> *g_clear_psos = nil;
static id<MTLDepthStencilState> g_clear_dss[4] = { nil, nil, nil, nil };
static MsysMtlPipeEntry *g_bound_pipe = nil;
static id<MTLBuffer> g_bound_ibo = nil;
static id<MTLRenderPipelineState> g_blit_pso = nil;
static id<MTLSamplerState> g_blit_samp = nil;
static MTLIndexType g_bound_index_type = MTLIndexTypeUInt32;
static os_unfair_lock g_lock = OS_UNFAIR_LOCK_INIT;
static char g_last_err[512] = {0};

static NSMutableDictionary<NSNumber *, MsysMtlBufEntry *> *g_bufs = nil;
static NSMutableDictionary<NSNumber *, MsysMtlTexEntry *> *g_texs = nil;
static NSMutableDictionary<NSNumber *, MsysMtlTexEntry *> *g_views = nil;
static NSMutableDictionary<NSNumber *, id<MTLSamplerState>> *g_samplers = nil;
static NSMutableDictionary<NSNumber *, id<MTLLibrary>> *g_libs = nil;
static NSMutableDictionary<NSNumber *, MsysMtlPipeEntry *> *g_pipes = nil;
static NSMutableDictionary<NSNumber *, MsysMtlFenceEntry *> *g_fences = nil;

static void set_err(NSString *msg) {
    os_unfair_lock_lock(&g_lock);
    if (!msg) { g_last_err[0] = '\0'; os_unfair_lock_unlock(&g_lock); return; }
    const char *utf8 = [msg UTF8String];
    if (!utf8) { g_last_err[0] = '\0'; os_unfair_lock_unlock(&g_lock); return; }
    size_t n = strlen(utf8);
    if (n >= sizeof(g_last_err)) n = sizeof(g_last_err) - 1;
    memcpy(g_last_err, utf8, n);
    g_last_err[n] = '\0';
    os_unfair_lock_unlock(&g_lock);
}

static uint64_t alloc_id(void) {
    return __atomic_fetch_add(&g_next_id, 1ULL, __ATOMIC_RELAXED);
}

static id dict_get(NSMutableDictionary *d, uint64_t key) {
    if (!d || key == 0) return nil;
    os_unfair_lock_lock(&g_lock);
    id v = d[@(key)];
    os_unfair_lock_unlock(&g_lock);
    return v;
}

static void dict_put(NSMutableDictionary *d, uint64_t key, id val) {
    os_unfair_lock_lock(&g_lock);
    d[@(key)] = val;
    os_unfair_lock_unlock(&g_lock);
}

static id dict_take(NSMutableDictionary *d, uint64_t key) {
    if (!d || key == 0) return nil;
    NSNumber *k = @(key);
    os_unfair_lock_lock(&g_lock);
    id v = d[k];
    if (v) [d removeObjectForKey:k];
    os_unfair_lock_unlock(&g_lock);
    return v;
}

static id<MTLCommandBuffer> ensure_cmd(void) {
    if (!g_cmd && g_queue) {
        g_cmd = [g_queue commandBuffer];
    }
    return g_cmd;
}

static MTLPixelFormat map_format(uint32_t fmt, uint32_t *out_bpp, int *out_depth, int *out_stencil) {
    uint32_t bpp = 0;
    int dep = 0, stn = 0;
    MTLPixelFormat pf = MTLPixelFormatInvalid;
    switch (fmt) {
        case MSYS_MTL_FMT_R8_UNORM:          pf = MTLPixelFormatR8Unorm; bpp = 1; break;
        case MSYS_MTL_FMT_RG8_UNORM:         pf = MTLPixelFormatRG8Unorm; bpp = 2; break;
        case MSYS_MTL_FMT_RGBA8_UNORM:       pf = MTLPixelFormatRGBA8Unorm; bpp = 4; break;
        case MSYS_MTL_FMT_BGRA8_UNORM:       pf = MTLPixelFormatBGRA8Unorm; bpp = 4; break;
        case MSYS_MTL_FMT_R16_FLOAT:         pf = MTLPixelFormatR16Float; bpp = 2; break;
        case MSYS_MTL_FMT_RG16_FLOAT:        pf = MTLPixelFormatRG16Float; bpp = 4; break;
        case MSYS_MTL_FMT_RGBA16_FLOAT:      pf = MTLPixelFormatRGBA16Float; bpp = 8; break;
        case MSYS_MTL_FMT_R32_FLOAT:         pf = MTLPixelFormatR32Float; bpp = 4; break;
        case MSYS_MTL_FMT_RG32_FLOAT:        pf = MTLPixelFormatRG32Float; bpp = 8; break;
        case MSYS_MTL_FMT_RGBA32_FLOAT:      pf = MTLPixelFormatRGBA32Float; bpp = 16; break;
        case MSYS_MTL_FMT_R32_UINT:          pf = MTLPixelFormatR32Uint; bpp = 4; break;
        case MSYS_MTL_FMT_RGBA32_UINT:       pf = MTLPixelFormatRGBA32Uint; bpp = 16; break;
        case MSYS_MTL_FMT_RGB10A2_UNORM:     pf = MTLPixelFormatRGB10A2Unorm; bpp = 4; break;
        case MSYS_MTL_FMT_RG11B10_FLOAT:     pf = MTLPixelFormatRG11B10Float; bpp = 4; break;
        case MSYS_MTL_FMT_D16_UNORM:         pf = MTLPixelFormatDepth16Unorm; bpp = 2; dep = 1; break;
        case MSYS_MTL_FMT_D32_FLOAT:         pf = MTLPixelFormatDepth32Float; bpp = 4; dep = 1; break;
        case MSYS_MTL_FMT_D32_FLOAT_S8_UINT: pf = MTLPixelFormatDepth32Float_Stencil8; bpp = 8; dep = 1; stn = 1; break;
        case MSYS_MTL_FMT_D24_UNORM_S8_UINT:
            // Unsupported on Apple Silicon and deprecated in macOS 27; callers use D32_FLOAT_S8_UINT.
            break;
        case MSYS_MTL_FMT_S8_UINT:           pf = MTLPixelFormatStencil8; bpp = 1; stn = 1; break;
        case MSYS_MTL_FMT_R32_SINT:          pf = MTLPixelFormatR32Sint; bpp = 4; break;
        case MSYS_MTL_FMT_RG32_UINT:         pf = MTLPixelFormatRG32Uint; bpp = 8; break;
        case MSYS_MTL_FMT_RG32_SINT:         pf = MTLPixelFormatRG32Sint; bpp = 8; break;
        case MSYS_MTL_FMT_RGBA32_SINT:       pf = MTLPixelFormatRGBA32Sint; bpp = 16; break;
        case MSYS_MTL_FMT_RGBA16_UINT:       pf = MTLPixelFormatRGBA16Uint; bpp = 8; break;
        case MSYS_MTL_FMT_RGBA16_SINT:       pf = MTLPixelFormatRGBA16Sint; bpp = 8; break;
        case MSYS_MTL_FMT_RGBA8_UINT:        pf = MTLPixelFormatRGBA8Uint; bpp = 4; break;
        case MSYS_MTL_FMT_RGBA8_SINT:        pf = MTLPixelFormatRGBA8Sint; bpp = 4; break;
        case MSYS_MTL_FMT_R16_UINT:          pf = MTLPixelFormatR16Uint; bpp = 2; break;
        case MSYS_MTL_FMT_R16_SINT:          pf = MTLPixelFormatR16Sint; bpp = 2; break;
        case MSYS_MTL_FMT_RG16_UINT:         pf = MTLPixelFormatRG16Uint; bpp = 4; break;
        case MSYS_MTL_FMT_RG16_SINT:         pf = MTLPixelFormatRG16Sint; bpp = 4; break;
        case MSYS_MTL_FMT_R8_UINT:           pf = MTLPixelFormatR8Uint; bpp = 1; break;
        case MSYS_MTL_FMT_R8_SINT:           pf = MTLPixelFormatR8Sint; bpp = 1; break;
        default: break;
    }
    if (out_bpp) *out_bpp = bpp;
    if (out_depth) *out_depth = dep;
    if (out_stencil) *out_stencil = stn;
    return pf;
}

static MTLLoadAction map_load(uint32_t op, int *ok) {
    *ok = 1;
    if (op == 0) return MTLLoadActionLoad;
    if (op == 1) return MTLLoadActionClear;
    if (op == 2) return MTLLoadActionDontCare;
    *ok = 0;
    return MTLLoadActionDontCare;
}

static MTLStoreAction map_store(uint32_t op, int *ok) {
    *ok = 1;
    if (op == 0) return MTLStoreActionStore;
    if (op == 1) return MTLStoreActionDontCare;
    *ok = 0;
    return MTLStoreActionDontCare;
}

static MTLCompareFunction map_compare(uint32_t op, int *ok) {
    *ok = 1;
    switch (op) {
        case 0: return MTLCompareFunctionAlways;
        case 1: return MTLCompareFunctionLess;
        case 2: return MTLCompareFunctionLessEqual;
        case 3: return MTLCompareFunctionEqual;
        case 4: return MTLCompareFunctionNotEqual;
        case 5: return MTLCompareFunctionGreaterEqual;
        case 6: return MTLCompareFunctionGreater;
        case 7: return MTLCompareFunctionNever;
        default: *ok = 0; return MTLCompareFunctionAlways;
    }
}

static uint32_t mip_dim(uint32_t base, uint32_t mip) {
    if (mip >= 31u) return 1u;
    uint32_t d = base >> mip;
    return d == 0u ? 1u : d;
}

int32_t msys_mtl_init(void) {
    @autoreleasepool {
        if (g_dev) return MSYS_MTL_OK;
        id<MTLDevice> dev = MTLCreateSystemDefaultDevice();
        if (!dev) {
            set_err(@"MTLCreateSystemDefaultDevice returned nil");
            return MSYS_MTL_ERR_NOT_READY;
        }
        id<MTLCommandQueue> q = [dev newCommandQueue];
        id<MTLSharedEvent> ev = [dev newSharedEvent];
        if (!q || !ev) {
            set_err(@"Failed to create Metal command queue or shared event");
            return MSYS_MTL_ERR_OUT_OF_MEMORY;
        }
        g_dev = dev;
        g_queue = q;
        g_event = ev;
        g_event_seq = 0;
        g_next_id = 1;
        g_bufs = [NSMutableDictionary new];
        g_texs = [NSMutableDictionary new];
        g_views = [NSMutableDictionary new];
        g_samplers = [NSMutableDictionary new];
        g_libs = [NSMutableDictionary new];
        g_pipes = [NSMutableDictionary new];
        g_fences = [NSMutableDictionary new];
        set_err(nil);
        return MSYS_MTL_OK;
    }
}

void msys_mtl_shutdown(void) {
    @autoreleasepool {
        if (g_enc) { [g_enc endEncoding]; g_enc = nil; }
        g_cmd = nil;
        g_bound_pipe = nil;
        g_bound_ibo = nil;
        dump_gpu_stats();
        g_fan_ibo = nil;
        g_fan_tris = 0;
        g_blit_pso = nil;
        g_blit_samp = nil;
        g_fences = nil;
        g_pipes = nil;
        g_libs = nil;
        g_samplers = nil;
        g_views = nil;
        g_texs = nil;
        g_bufs = nil;
        g_event = nil;
        g_queue = nil;
        g_dev = nil;
        g_pass_w = g_pass_h = 0;
    g_pass_area = (MTLScissorRect){ 0, 0, 0, 0 };
    g_clear_psos = nil;
    g_clear_lib = nil;
    for (int i = 0; i < 4; i++) g_clear_dss[i] = nil;
    }
}

int32_t msys_mtl_ready(void) { return g_dev != nil ? 1 : 0; }

int32_t msys_mtl_device_name(char *out, uint64_t cap) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    const char *s = [g_dev.name UTF8String];
    if (!s) return 0;
    size_t n = strlen(s);
    if (out && cap > 0) {
        size_t cp = n < (size_t)(cap - 1) ? n : (size_t)(cap - 1);
        memcpy(out, s, cp);
        out[cp] = '\0';
    }
    return (int32_t)n;
}

uint32_t msys_mtl_features_mask(void) {
    if (!g_dev) return 0u;
    uint32_t m = MSYS_MTL_FEAT_WIREFRAME
               | MSYS_MTL_FEAT_DRAW_PARAMS
               | MSYS_MTL_FEAT_DRAW_INDIRECT
               | MSYS_MTL_FEAT_FIRST_INSTANCE;
    if (g_dev.hasUnifiedMemory) m |= MSYS_MTL_FEAT_PERSISTENT_MAP;
    return m;
}

uint32_t msys_mtl_max_texture_size(void) { return g_dev ? 16384u : 0u; }
uint64_t msys_mtl_max_buffer_length(void) { return g_dev ? (uint64_t)g_dev.maxBufferLength : 0u; }
uint32_t msys_mtl_min_uniform_alignment(void) { return 256u; }

uint64_t msys_mtl_live_handle_count(void) {
    if (!g_dev) return 0u;
    os_unfair_lock_lock(&g_lock);
    uint64_t total = (uint64_t)(g_bufs.count + g_texs.count + g_views.count
                              + g_samplers.count + g_libs.count + g_pipes.count + g_fences.count);
    os_unfair_lock_unlock(&g_lock);
    return total;
}

int32_t msys_mtl_last_error(char *out, uint64_t cap) {
    size_t n = strlen(g_last_err);
    if (out && cap > 0) {
        size_t cp = n < (size_t)(cap - 1) ? n : (size_t)(cap - 1);
        memcpy(out, g_last_err, cp);
        out[cp] = '\0';
    }
    return (int32_t)n;
}

int32_t msys_mtl_create_buffer(uint32_t usage, uint64_t size, uint64_t *out_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!out_id || size == 0 || usage == 0 || (usage & ~MSYS_MTL_BUF_ALL) != 0) return MSYS_MTL_ERR_INVALID_ARG;
        // MSL pads std140 constant-address-space structs to 16-byte multiples (e.g. 12->16, 40->48, 92->96).
        // Keep e.size equal to the caller's logical size while rounding the backing MTLBuffer up to 16 bytes.
        uint64_t alloc_size = size;
        if ((usage & MSYS_MTL_BUF_UNIFORM) != 0 && alloc_size <= UINT64_MAX - 15ULL) {
            alloc_size = (alloc_size + 15ULL) & ~15ULL;
        }
        if (alloc_size > (uint64_t)g_dev.maxBufferLength) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        id<MTLBuffer> b = [g_dev newBufferWithLength:(NSUInteger)alloc_size options:MTLResourceStorageModeShared];
        if (!b) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        MsysMtlBufEntry *e = [MsysMtlBufEntry new];
        e.buf = b; e.usage = usage; e.size = size;
        uint64_t id = alloc_id();
        dict_put(g_bufs, id, e);
        *out_id = id;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_buffer(uint64_t id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    MsysMtlBufEntry *e = dict_take(g_bufs, id);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if (g_bound_ibo == e.buf) g_bound_ibo = nil;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_write_buffer(uint64_t id, uint64_t off, const void *data, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
    if (len > 0 && !data) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlBufEntry *e = dict_get(g_bufs, id);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e.usage & MSYS_MTL_BUF_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e.size || len > e.size - off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    if (len > 0) memcpy((uint8_t *)e.buf.contents + off, data, (size_t)len);
    return MSYS_MTL_OK;
}

int32_t msys_mtl_read_buffer(uint64_t id, uint64_t off, void *out, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
    if (len > 0 && !out) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlBufEntry *e = dict_get(g_bufs, id);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e.usage & (MSYS_MTL_BUF_MAP_READ | MSYS_MTL_BUF_COPY_SRC)) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e.size || len > e.size - off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    if (len > 0) memcpy(out, (const uint8_t *)e.buf.contents + off, (size_t)len);
    return MSYS_MTL_OK;
}

int32_t msys_mtl_copy_buffer(uint64_t src_id, uint64_t src_off, uint64_t dst_id, uint64_t dst_off, uint64_t len) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlBufEntry *s = dict_get(g_bufs, src_id);
        MsysMtlBufEntry *d = dict_get(g_bufs, dst_id);
        if (!s || !d) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((s.usage & MSYS_MTL_BUF_COPY_SRC) == 0 || (d.usage & MSYS_MTL_BUF_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        if (src_off > s.size || len > s.size - src_off || dst_off > d.size || len > d.size - dst_off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        if (len == 0) return MSYS_MTL_OK;
        if (src_id == dst_id && src_off < dst_off + len && dst_off < src_off + len) return MSYS_MTL_ERR_OVERLAP;
        id<MTLCommandBuffer> cb = ensure_cmd();
        id<MTLBlitCommandEncoder> blit = [cb blitCommandEncoder];
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        [blit copyFromBuffer:s.buf sourceOffset:(NSUInteger)src_off toBuffer:d.buf destinationOffset:(NSUInteger)dst_off size:(NSUInteger)len];
        [blit endEncoding];
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_create_texture(const MsysMtlTextureDesc *desc, uint64_t *out_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!desc || !out_id) return MSYS_MTL_ERR_INVALID_ARG;
        if (desc->width == 0 || desc->height == 0 || desc->depth_or_layers == 0 || desc->mip_levels == 0) return MSYS_MTL_ERR_INVALID_ARG;
        if (desc->usage == 0 || (desc->usage & ~MSYS_MTL_TEX_ALL) != 0) return MSYS_MTL_ERR_INVALID_ARG;
        if (desc->width > 16384u || desc->height > 16384u) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        int dep = 0, stn = 0;
        MTLPixelFormat pf = map_format(desc->format, NULL, &dep, &stn);
        if (pf == MTLPixelFormatInvalid) return MSYS_MTL_ERR_UNSUPPORTED;

        MTLTextureDescriptor *td = [MTLTextureDescriptor new];
        td.pixelFormat = pf;
        td.width = desc->width;
        td.height = desc->height;
        td.mipmapLevelCount = desc->mip_levels;
        if (desc->usage & MSYS_MTL_TEX_CUBEMAP) {
            if (desc->depth_or_layers != 6 || desc->width != desc->height) return MSYS_MTL_ERR_INVALID_ARG;
            td.textureType = MTLTextureTypeCube;
        } else if (desc->depth_or_layers > 1) {
            td.textureType = MTLTextureType2DArray;
            td.arrayLength = desc->depth_or_layers;
        } else {
            td.textureType = MTLTextureType2D;
        }
        MTLTextureUsage mu = 0;
        if (desc->usage & MSYS_MTL_TEX_BINDING) mu |= MTLTextureUsageShaderRead;
        if (desc->usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) mu |= MTLTextureUsageRenderTarget;
        td.usage = mu;
        td.storageMode = (dep || stn) ? MTLStorageModePrivate : MTLStorageModeShared;

        id<MTLTexture> t = [g_dev newTextureWithDescriptor:td];
        if (!t) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        MsysMtlTexEntry *e = [MsysMtlTexEntry new];
        e.tex = t; e.usage = desc->usage; e.format = desc->format;
        e.width = desc->width; e.height = desc->height; e.layers = desc->depth_or_layers; e.mips = desc->mip_levels;
        uint64_t id = alloc_id();
        dict_put(g_texs, id, e);
        *out_id = id;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_texture(uint64_t id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!dict_take(g_texs, id)) return MSYS_MTL_ERR_INVALID_HANDLE;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_create_texture_view(uint64_t tex_id, uint32_t base_mip, uint32_t mip_levels, uint64_t *out_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!out_id) return MSYS_MTL_ERR_INVALID_ARG;
        MsysMtlTexEntry *te = dict_get(g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if (mip_levels == 0 || base_mip >= te.mips || mip_levels > te.mips - base_mip) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        NSRange levels = NSMakeRange(base_mip, mip_levels);
        NSRange slices = NSMakeRange(0, te.tex.textureType == MTLTextureTypeCube ? 6 : te.tex.arrayLength);
        id<MTLTexture> v = [te.tex newTextureViewWithPixelFormat:te.tex.pixelFormat textureType:te.tex.textureType levels:levels slices:slices];
        if (!v) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        MsysMtlTexEntry *ve = [MsysMtlTexEntry new];
        ve.tex = v; ve.usage = te.usage; ve.format = te.format;
        ve.width = mip_dim(te.width, base_mip); ve.height = mip_dim(te.height, base_mip);
        ve.layers = te.layers; ve.mips = mip_levels;
        uint64_t id = alloc_id();
        dict_put(g_views, id, ve);
        *out_id = id;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_texture_view(uint64_t id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!dict_take(g_views, id)) return MSYS_MTL_ERR_INVALID_HANDLE;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_write_texture(uint64_t tex_id, uint32_t mip, uint32_t layer, uint32_t x, uint32_t y, uint32_t w, uint32_t h, const void *data, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
    if (!data || w == 0 || h == 0) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlTexEntry *te = dict_get(g_texs, tex_id);
    if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((te.usage & MSYS_MTL_TEX_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (te.tex.storageMode == MTLStorageModePrivate) return MSYS_MTL_ERR_UNSUPPORTED;
    if (mip >= te.mips || layer >= te.layers) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    uint32_t mw = mip_dim(te.width, mip), mh = mip_dim(te.height, mip), bpp = 0;
    map_format(te.format, &bpp, NULL, NULL);
    if (x > mw || w > mw - x || y > mh || h > mh - y) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    uint64_t row = (uint64_t)w * bpp;
    if (len < row * h) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    [te.tex replaceRegion:MTLRegionMake2D(x, y, w, h) mipmapLevel:mip slice:layer withBytes:data bytesPerRow:(NSUInteger)row bytesPerImage:(NSUInteger)(row * h)];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_read_texture(uint64_t tex_id, uint32_t mip, uint32_t layer, uint32_t x, uint32_t y, uint32_t w, uint32_t h, void *out, uint64_t cap) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
    if (!out || w == 0 || h == 0) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlTexEntry *te = dict_get(g_texs, tex_id);
    if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((te.usage & MSYS_MTL_TEX_COPY_SRC) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (te.tex.storageMode == MTLStorageModePrivate) return MSYS_MTL_ERR_UNSUPPORTED;
    if (mip >= te.mips || layer >= te.layers) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    uint32_t mw = mip_dim(te.width, mip), mh = mip_dim(te.height, mip), bpp = 0;
    map_format(te.format, &bpp, NULL, NULL);
    if (x > mw || w > mw - x || y > mh || h > mh - y) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    uint64_t row = (uint64_t)w * bpp;
    if (cap < row * h) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    [te.tex getBytes:out bytesPerRow:(NSUInteger)row bytesPerImage:(NSUInteger)(row * h) fromRegion:MTLRegionMake2D(x, y, w, h) mipmapLevel:mip slice:layer];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_create_sampler(const MsysMtlSamplerDesc *desc, uint64_t *out_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!desc || !out_id || desc->max_anisotropy == 0 || desc->max_anisotropy > 16) return MSYS_MTL_ERR_INVALID_ARG;
        MTLSamplerDescriptor *sd = [MTLSamplerDescriptor new];
        sd.sAddressMode = desc->address_u == 0 ? MTLSamplerAddressModeRepeat : MTLSamplerAddressModeClampToEdge;
        sd.tAddressMode = desc->address_v == 0 ? MTLSamplerAddressModeRepeat : MTLSamplerAddressModeClampToEdge;
        sd.minFilter = desc->min_filter == 0 ? MTLSamplerMinMagFilterNearest : MTLSamplerMinMagFilterLinear;
        sd.magFilter = desc->mag_filter == 0 ? MTLSamplerMinMagFilterNearest : MTLSamplerMinMagFilterLinear;
        sd.mipFilter = desc->min_filter == 0 ? MTLSamplerMipFilterNearest : MTLSamplerMipFilterLinear;
        sd.maxAnisotropy = desc->max_anisotropy;
        if (desc->has_max_lod) sd.lodMaxClamp = desc->max_lod;
        id<MTLSamplerState> ss = [g_dev newSamplerStateWithDescriptor:sd];
        if (!ss) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        uint64_t id = alloc_id();
        dict_put(g_samplers, id, ss);
        *out_id = id;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_sampler(uint64_t id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!dict_take(g_samplers, id)) return MSYS_MTL_ERR_INVALID_HANDLE;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_create_msl_library(const char *msl_utf8, uint64_t len, uint64_t *out_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!msl_utf8 || len == 0 || !out_id) return MSYS_MTL_ERR_INVALID_ARG;
        NSString *src = [[NSString alloc] initWithBytes:msl_utf8 length:(NSUInteger)len encoding:NSUTF8StringEncoding];
        if (!src) return MSYS_MTL_ERR_INVALID_ARG;
        NSError *err = nil;
        MTLCompileOptions *opts = [MTLCompileOptions new];
        id<MTLLibrary> lib = [g_dev newLibraryWithSource:src options:opts error:&err];
        if (!lib) {
            set_err(err.localizedDescription ?: @"MSL compile failed");
            return MSYS_MTL_ERR_SHADER_COMPILE;
        }
        uint64_t id = alloc_id();
        os_unfair_lock_lock(&g_lock);
        g_libs[@(id)] = lib;
        os_unfair_lock_unlock(&g_lock);
        *out_id = id;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_library(uint64_t id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    NSNumber *k = @(id);
    os_unfair_lock_lock(&g_lock);
    if (!g_libs[k]) { os_unfair_lock_unlock(&g_lock); return MSYS_MTL_ERR_INVALID_HANDLE; }
    [g_libs removeObjectForKey:k];
    os_unfair_lock_unlock(&g_lock);
    return MSYS_MTL_OK;
}

static MTLVertexFormat map_vfmt(uint32_t f) {
    switch (f) {
        case MSYS_MTL_VF_FLOAT:        return MTLVertexFormatFloat;
        case MSYS_MTL_VF_FLOAT2:       return MTLVertexFormatFloat2;
        case MSYS_MTL_VF_FLOAT3:       return MTLVertexFormatFloat3;
        case MSYS_MTL_VF_FLOAT4:       return MTLVertexFormatFloat4;
        case MSYS_MTL_VF_UCHAR2_NORM:  return MTLVertexFormatUChar2Normalized;
        case MSYS_MTL_VF_UCHAR4_NORM:  return MTLVertexFormatUChar4Normalized;
        case MSYS_MTL_VF_CHAR4_NORM:   return MTLVertexFormatChar4Normalized;
        case MSYS_MTL_VF_UCHAR2:       return MTLVertexFormatUChar2;
        case MSYS_MTL_VF_UCHAR4:       return MTLVertexFormatUChar4;
        case MSYS_MTL_VF_CHAR4:        return MTLVertexFormatChar4;
        case MSYS_MTL_VF_SHORT2:       return MTLVertexFormatShort2;
        case MSYS_MTL_VF_USHORT2:      return MTLVertexFormatUShort2;
        case MSYS_MTL_VF_SHORT2_NORM:  return MTLVertexFormatShort2Normalized;
        case MSYS_MTL_VF_USHORT2_NORM: return MTLVertexFormatUShort2Normalized;
        case MSYS_MTL_VF_SHORT4:       return MTLVertexFormatShort4;
        case MSYS_MTL_VF_USHORT4:      return MTLVertexFormatUShort4;
        case MSYS_MTL_VF_INT:          return MTLVertexFormatInt;
        case MSYS_MTL_VF_UINT:         return MTLVertexFormatUInt;
        case MSYS_MTL_VF_INT2:         return MTLVertexFormatInt2;
        case MSYS_MTL_VF_UINT2:        return MTLVertexFormatUInt2;
        case MSYS_MTL_VF_INT4:         return MTLVertexFormatInt4;
        case MSYS_MTL_VF_UINT4:        return MTLVertexFormatUInt4;
        case MSYS_MTL_VF_HALF2:        return MTLVertexFormatHalf2;
        case MSYS_MTL_VF_HALF4:        return MTLVertexFormatHalf4;
        case MSYS_MTL_VF_CHAR3_NORM:   return MTLVertexFormatChar3Normalized;
        case MSYS_MTL_VF_UCHAR3_NORM:  return MTLVertexFormatUChar3Normalized;
        case MSYS_MTL_VF_UCHAR:        return MTLVertexFormatUChar;
        case MSYS_MTL_VF_UCHAR_NORM:   return MTLVertexFormatUCharNormalized;
        case MSYS_MTL_VF_CHAR_NORM:    return MTLVertexFormatCharNormalized;
        case MSYS_MTL_VF_USHORT:       return MTLVertexFormatUShort;
        case MSYS_MTL_VF_SHORT:           return MTLVertexFormatShort;
        case MSYS_MTL_VF_INT3:            return MTLVertexFormatInt3;
        case MSYS_MTL_VF_UINT3:           return MTLVertexFormatUInt3;
        case MSYS_MTL_VF_SHORT3:          return MTLVertexFormatShort3;
        case MSYS_MTL_VF_USHORT3:         return MTLVertexFormatUShort3;
        case MSYS_MTL_VF_SHORT3_NORM:     return MTLVertexFormatShort3Normalized;
        case MSYS_MTL_VF_USHORT3_NORM:    return MTLVertexFormatUShort3Normalized;
        case MSYS_MTL_VF_SHORT4_NORM:     return MTLVertexFormatShort4Normalized;
        case MSYS_MTL_VF_USHORT4_NORM:    return MTLVertexFormatUShort4Normalized;
        case MSYS_MTL_VF_CHAR:            return MTLVertexFormatChar;
        case MSYS_MTL_VF_CHAR2:           return MTLVertexFormatChar2;
        case MSYS_MTL_VF_CHAR2_NORM:      return MTLVertexFormatChar2Normalized;
        case MSYS_MTL_VF_CHAR3:           return MTLVertexFormatChar3;
        case MSYS_MTL_VF_UCHAR3:          return MTLVertexFormatUChar3;
        case MSYS_MTL_VF_HALF:            return MTLVertexFormatHalf;
        case MSYS_MTL_VF_HALF3:           return MTLVertexFormatHalf3;
        case MSYS_MTL_VF_UINT1010102_NORM:return MTLVertexFormatUInt1010102Normalized;
        case MSYS_MTL_VF_SHORT_NORM:      return MTLVertexFormatShortNormalized;
        case MSYS_MTL_VF_USHORT_NORM:     return MTLVertexFormatUShortNormalized;
        default:                          return MTLVertexFormatInvalid;
    }
}

static MTLBlendFactor map_bf(uint32_t f) {
    switch (f) {
        case 0:  return MTLBlendFactorBlendAlpha;
        case 1:  return MTLBlendFactorBlendColor;
        case 2:  return MTLBlendFactorDestinationAlpha;
        case 3:  return MTLBlendFactorDestinationColor;
        case 4:  return MTLBlendFactorOne;
        case 5:  return MTLBlendFactorOneMinusBlendAlpha;
        case 6:  return MTLBlendFactorOneMinusBlendColor;
        case 7:  return MTLBlendFactorOneMinusDestinationAlpha;
        case 8:  return MTLBlendFactorOneMinusDestinationColor;
        case 9:  return MTLBlendFactorOneMinusSourceAlpha;
        case 10: return MTLBlendFactorOneMinusSourceColor;
        case 11: return MTLBlendFactorSourceAlpha;
        case 12: return MTLBlendFactorSourceAlphaSaturated;
        case 13: return MTLBlendFactorSourceColor;
        case 14: return MTLBlendFactorZero;
        default: return MTLBlendFactorOne;
    }
}

static MTLBlendOperation map_bo(uint32_t op) {
    switch (op) {
        case 0: return MTLBlendOperationAdd;
        case 1: return MTLBlendOperationSubtract;
        case 2: return MTLBlendOperationReverseSubtract;
        case 3: return MTLBlendOperationMin;
        case 4: return MTLBlendOperationMax;
        default: return MTLBlendOperationAdd;
    }
}

int32_t msys_mtl_compile_pipeline(const MsysMtlPipelineDesc *desc, uint64_t *out_id) {
    return msys_mtl_compile_pipeline_ex(desc, NULL, 0, NULL, 0, NULL, out_id);
}

static void apply_color_target(MTLRenderPipelineColorAttachmentDescriptor *ca, MTLPixelFormat cpf, const MsysMtlBlendDesc *blend) {
    ca.pixelFormat = cpf;
    MTLColorWriteMask wm = MTLColorWriteMaskNone;
    if (blend->write_mask & 1u) wm |= MTLColorWriteMaskRed;
    if (blend->write_mask & 2u) wm |= MTLColorWriteMaskGreen;
    if (blend->write_mask & 4u) wm |= MTLColorWriteMaskBlue;
    if (blend->write_mask & 8u) wm |= MTLColorWriteMaskAlpha;
    ca.writeMask = wm;
    if (blend->enabled) {
        ca.blendingEnabled = YES;
        ca.sourceRGBBlendFactor = map_bf(blend->src_rgb);
        ca.destinationRGBBlendFactor = map_bf(blend->dst_rgb);
        ca.rgbBlendOperation = map_bo(blend->op_rgb);
        ca.sourceAlphaBlendFactor = map_bf(blend->src_alpha);
        ca.destinationAlphaBlendFactor = map_bf(blend->dst_alpha);
        ca.alphaBlendOperation = map_bo(blend->op_alpha);
    }
}

int32_t msys_mtl_compile_pipeline_ex(
    const MsysMtlPipelineDesc *desc,
    const MsysMtlVertexBuf *vbs, uint32_t vb_count,
    const MsysMtlVertexAttr *vas, uint32_t va_count,
    const MsysMtlBlendDesc *blend,
    uint64_t *out_id
) {
    if (!desc) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlColorTargetDesc ct;
    memset(&ct, 0, sizeof(ct));
    ct.format = desc->color_format;
    if (blend) {
        ct.blend = *blend;
    } else {
        ct.blend.write_mask = desc->write_mask;
        if (desc->blend_enabled) {
            ct.blend.enabled = 1;
            ct.blend.src_rgb = 11; // SrcAlpha
            ct.blend.dst_rgb = 9;  // OneMinusSrcAlpha
            ct.blend.op_rgb = 0;   // Add
            ct.blend.src_alpha = 4; // One
            ct.blend.dst_alpha = 9; // OneMinusSrcAlpha
            ct.blend.op_alpha = 0;
        }
    }
    return msys_mtl_compile_pipeline_mrt(desc, vbs, vb_count, vas, va_count,
                                         desc->color_format != MSYS_MTL_FMT_NONE ? &ct : NULL,
                                         desc->color_format != MSYS_MTL_FMT_NONE ? 1u : 0u,
                                         out_id);
}

int32_t msys_mtl_compile_pipeline_mrt(
    const MsysMtlPipelineDesc *desc,
    const MsysMtlVertexBuf *vbs, uint32_t vb_count,
    const MsysMtlVertexAttr *vas, uint32_t va_count,
    const MsysMtlColorTargetDesc *targets, uint32_t target_count,
    uint64_t *out_id
) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!desc || !out_id || !desc->vertex_entry || !desc->fragment_entry) return MSYS_MTL_ERR_INVALID_ARG;
        if (desc->push_const_bytes > MSYS_MTL_MAX_PUSH_CONST || (desc->push_const_bytes & 3u) != 0) return MSYS_MTL_ERR_INVALID_ARG;
        os_unfair_lock_lock(&g_lock);
        id<MTLLibrary> vlib = g_libs[@(desc->library_id)];
        uint64_t flib_id = desc->fragment_library_id != 0 ? desc->fragment_library_id : desc->library_id;
        id<MTLLibrary> flib = g_libs[@(flib_id)];
        os_unfair_lock_unlock(&g_lock);
        if (!vlib || !flib) return MSYS_MTL_ERR_INVALID_HANDLE;
        id<MTLFunction> vf = [vlib newFunctionWithName:[NSString stringWithUTF8String:desc->vertex_entry]];
        id<MTLFunction> ff = [flib newFunctionWithName:[NSString stringWithUTF8String:desc->fragment_entry]];
        if (!vf || !ff) {
            set_err(@"Missing vertex or fragment entry point in MSL library");
            return MSYS_MTL_ERR_INVALID_ARG;
        }
        if (target_count > 8u || (target_count > 0u && !targets)) return MSYS_MTL_ERR_INVALID_ARG;
        if (target_count == 0u && desc->depth_format == MSYS_MTL_FMT_NONE) return MSYS_MTL_ERR_INVALID_ARG;

        MTLRenderPipelineDescriptor *pd = [MTLRenderPipelineDescriptor new];
        pd.vertexFunction = vf;
        pd.fragmentFunction = ff;
        for (uint32_t ti = 0; ti < target_count; ti++) {
            int cdep = 0, cstn = 0;
            MTLPixelFormat cpf = map_format(targets[ti].format, NULL, &cdep, &cstn);
            if (cpf == MTLPixelFormatInvalid || cdep || cstn) return MSYS_MTL_ERR_INVALID_ARG;
            apply_color_target(pd.colorAttachments[ti], cpf, &targets[ti].blend);
        }
        if ((vb_count > 0 && vbs) || (va_count > 0 && vas)) {
            MTLVertexDescriptor *vd = [MTLVertexDescriptor vertexDescriptor];
            for (uint32_t i = 0; i < vb_count; i++) {
                uint32_t sl = vbs[i].slot;
                if (sl >= MSYS_MTL_PUSH_CONST_SLOT || vbs[i].stride == 0) return MSYS_MTL_ERR_INVALID_ARG;
                vd.layouts[sl].stride = vbs[i].stride;
                if (vbs[i].step_rate > 0) {
                    vd.layouts[sl].stepFunction = MTLVertexStepFunctionPerInstance;
                    vd.layouts[sl].stepRate = vbs[i].step_rate;
                } else {
                    vd.layouts[sl].stepFunction = MTLVertexStepFunctionPerVertex;
                    vd.layouts[sl].stepRate = 1;
                }
            }
            for (uint32_t i = 0; i < va_count; i++) {
                MTLVertexFormat mvf = map_vfmt(vas[i].format);
                if (mvf == MTLVertexFormatInvalid || vas[i].location >= 31u || vas[i].buffer_slot >= MSYS_MTL_PUSH_CONST_SLOT) {
                    set_err([NSString stringWithFormat:@"Unsupported vertex attr loc=%u fmt=%u", vas[i].location, vas[i].format]);
                    return MSYS_MTL_ERR_UNSUPPORTED;
                }
                vd.attributes[vas[i].location].format = mvf;
                vd.attributes[vas[i].location].offset = vas[i].offset;
                vd.attributes[vas[i].location].bufferIndex = vas[i].buffer_slot;
            }
            pd.vertexDescriptor = vd;
        }
        if (desc->depth_format != MSYS_MTL_FMT_NONE) {
            int ddep = 0, dstn = 0;
            MTLPixelFormat dpf = map_format(desc->depth_format, NULL, &ddep, &dstn);
            if (dpf == MTLPixelFormatInvalid || (!ddep && !dstn)) return MSYS_MTL_ERR_UNSUPPORTED;
            if (ddep) pd.depthAttachmentPixelFormat = dpf;
            if (dstn) pd.stencilAttachmentPixelFormat = dpf;
        }
        int cmp_ok = 0;
        MTLCompareFunction cmp = map_compare(desc->depth_compare, &cmp_ok);
        if (!cmp_ok) return MSYS_MTL_ERR_INVALID_ARG;

        MTLPrimitiveType prim = MTLPrimitiveTypeTriangle;
        BOOL is_fan = NO;
        switch (desc->topology) {
            case 0: prim = MTLPrimitiveTypeTriangle; break;
            case 1: prim = MTLPrimitiveTypeTriangleStrip; break;
            case 2: prim = MTLPrimitiveTypeLine; break;
            case 3: prim = MTLPrimitiveTypeLineStrip; break;
            case 4: prim = MTLPrimitiveTypePoint; break;
            case 5: prim = MTLPrimitiveTypeTriangle; is_fan = YES; break;
            default: return MSYS_MTL_ERR_INVALID_ARG;
        }

        NSError *err = nil;
        id<MTLRenderPipelineState> pso = [g_dev newRenderPipelineStateWithDescriptor:pd error:&err];
        if (!pso) {
            set_err(err.localizedDescription ?: @"Pipeline compile failed");
            return MSYS_MTL_ERR_SHADER_COMPILE;
        }
        MTLDepthStencilDescriptor *dsd = [MTLDepthStencilDescriptor new];
        dsd.depthCompareFunction = desc->depth_test ? cmp : MTLCompareFunctionAlways;
        dsd.depthWriteEnabled = (desc->depth_test && desc->depth_write) ? YES : NO;
        id<MTLDepthStencilState> dss = [g_dev newDepthStencilStateWithDescriptor:dsd];

        MsysMtlPipeEntry *pe = [MsysMtlPipeEntry new];
        pe.pso = pso;
        pe.dss = dss;
        pe.depthCmp = dsd.depthCompareFunction;
        pe.depthWrite = dsd.depthWriteEnabled;
        pe.prim = prim;
        pe.isFan = is_fan;
        pe.fill = desc->wireframe ? MTLTriangleFillModeLines : MTLTriangleFillModeFill;
        pe.cull = desc->cull_back ? MTLCullModeBack : MTLCullModeNone;
        pe.pushConstBytes = desc->push_const_bytes;
        uint64_t id = alloc_id();
        os_unfair_lock_lock(&g_lock);
        g_pipes[@(id)] = pe;
        os_unfair_lock_unlock(&g_lock);
        *out_id = id;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_pipeline(uint64_t id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    NSNumber *k = @(id);
    os_unfair_lock_lock(&g_lock);
    MsysMtlPipeEntry *pe = g_pipes[k];
    if (!pe) { os_unfair_lock_unlock(&g_lock); return MSYS_MTL_ERR_INVALID_HANDLE; }
    if (g_bound_pipe == pe) g_bound_pipe = nil;
    [g_pipes removeObjectForKey:k];
    os_unfair_lock_unlock(&g_lock);
    return MSYS_MTL_OK;
}

// Metal's MTLLoadActionClear always clears the entire attachment texture, ignoring
// Renderpearl's sub-rect RenderArea (used by GuiItemAtlas to clear a single item slot).
// For sub-rect passes that request CLEAR, we load the attachment and draw a single
// scissored fullscreen triangle inside the same render encoder.
static void emit_subrect_clear(
    id<MTLRenderCommandEncoder> enc,
    const MTLPixelFormat *color_fmts,
    const MsysMtlColorAtt *colors,
    uint32_t color_count,
    uint32_t color_clear_mask,
    MTLPixelFormat depth_fmt,
    int clear_depth,
    double clear_depth_val,
    int clear_stencil,
    uint32_t clear_stencil_val
) {
    if (color_clear_mask == 0 && !clear_depth && !clear_stencil) return;
    if (!g_clear_lib) {
        static NSString *const kSrc =
            @"#include <metal_stdlib>\n"
            @"using namespace metal;\n"
            @"struct ClearIn { float4 pos [[position]]; };\n"
            @"struct ClearColor { float4 c[8]; };\n"
            @"vertex ClearIn msys_clear_vs(uint vid [[vertex_id]], constant float &z [[buffer(0)]]) {\n"
            @"    float2 p = float2((vid == 1) ? 3.0 : -1.0, (vid == 2) ? 3.0 : -1.0);\n"
            @"    return { float4(p, z, 1.0) };\n"
            @"}\n"
            @"fragment float4 msys_clear_fs1(constant ClearColor &u [[buffer(0)]]) { return u.c[0]; }\n"
            @"struct ClearOut8 {\n"
            @"    float4 c0 [[color(0)]]; float4 c1 [[color(1)]]; float4 c2 [[color(2)]]; float4 c3 [[color(3)]];\n"
            @"    float4 c4 [[color(4)]]; float4 c5 [[color(5)]]; float4 c6 [[color(6)]]; float4 c7 [[color(7)]];\n"
            @"};\n"
            @"fragment ClearOut8 msys_clear_fs8(constant ClearColor &u [[buffer(0)]]) {\n"
            @"    return { u.c[0], u.c[1], u.c[2], u.c[3], u.c[4], u.c[5], u.c[6], u.c[7] };\n"
            @"}\n";
        NSError *err = nil;
        g_clear_lib = [g_dev newLibraryWithSource:kSrc options:nil error:&err];
        if (!g_clear_lib) return;
        g_clear_psos = [NSMutableDictionary new];
    }
    NSMutableString *key = [NSMutableString stringWithFormat:@"%u:%u:%lu",
        color_count, color_clear_mask, (unsigned long)depth_fmt];
    for (uint32_t i = 0; i < color_count; i++) {
        [key appendFormat:@":%lu", (unsigned long)color_fmts[i]];
    }
    id<MTLRenderPipelineState> pso = g_clear_psos[key];
    if (!pso) {
        MTLRenderPipelineDescriptor *pd = [MTLRenderPipelineDescriptor new];
        pd.vertexFunction = [g_clear_lib newFunctionWithName:@"msys_clear_vs"];
        if (color_clear_mask != 0) {
            pd.fragmentFunction = [g_clear_lib newFunctionWithName:(color_count <= 1 ? @"msys_clear_fs1" : @"msys_clear_fs8")];
        }
        for (uint32_t i = 0; i < color_count; i++) {
            pd.colorAttachments[i].pixelFormat = color_fmts[i];
            pd.colorAttachments[i].writeMask = (color_clear_mask & (1u << i)) ? MTLColorWriteMaskAll : MTLColorWriteMaskNone;
        }
        if (depth_fmt != MTLPixelFormatInvalid && depth_fmt != MTLPixelFormatStencil8) {
            pd.depthAttachmentPixelFormat = depth_fmt;
        }
        if (depth_fmt == MTLPixelFormatDepth32Float_Stencil8 || depth_fmt == MTLPixelFormatStencil8) {
            pd.stencilAttachmentPixelFormat = depth_fmt;
        }
        NSError *err = nil;
        pso = [g_dev newRenderPipelineStateWithDescriptor:pd error:&err];
        if (!pso) return;
        g_clear_psos[key] = pso;
    }
    int dss_idx = (clear_depth ? 1 : 0) | (clear_stencil ? 2 : 0);
    if (!g_clear_dss[dss_idx]) {
        MTLDepthStencilDescriptor *dd = [MTLDepthStencilDescriptor new];
        dd.depthCompareFunction = MTLCompareFunctionAlways;
        dd.depthWriteEnabled = clear_depth ? YES : NO;
        if (clear_stencil) {
            MTLStencilDescriptor *sd = [MTLStencilDescriptor new];
            sd.stencilCompareFunction = MTLCompareFunctionAlways;
            sd.stencilFailureOperation = MTLStencilOperationReplace;
            sd.depthFailureOperation = MTLStencilOperationReplace;
            sd.depthStencilPassOperation = MTLStencilOperationReplace;
            sd.readMask = 0xFFu;
            sd.writeMask = 0xFFu;
            dd.frontFaceStencil = sd;
            dd.backFaceStencil = sd;
        }
        g_clear_dss[dss_idx] = [g_dev newDepthStencilStateWithDescriptor:dd];
    }
    float zf = (float)clear_depth_val;
    float rgba[32] = { 0 };
    for (uint32_t i = 0; i < color_count && i < 8; i++) {
        rgba[i * 4 + 0] = colors[i].clear_rgba[0];
        rgba[i * 4 + 1] = colors[i].clear_rgba[1];
        rgba[i * 4 + 2] = colors[i].clear_rgba[2];
        rgba[i * 4 + 3] = colors[i].clear_rgba[3];
    }
    [enc setRenderPipelineState:pso];
    [enc setDepthStencilState:g_clear_dss[dss_idx]];
    [enc setCullMode:MTLCullModeNone];
    [enc setTriangleFillMode:MTLTriangleFillModeFill];
    [enc setDepthBias:0.0f slopeScale:0.0f clamp:0.0f];
    if (clear_stencil) [enc setStencilReferenceValue:(clear_stencil_val & 0xFFu)];
    [enc setVertexBytes:&zf length:sizeof(zf) atIndex:0];
    if (color_clear_mask != 0) {
        [enc setFragmentBytes:rgba length:sizeof(rgba) atIndex:0];
    }
    [enc drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
    if (dss_idx != 0) {
        if (!g_clear_dss[0]) {
            MTLDepthStencilDescriptor *nd = [MTLDepthStencilDescriptor new];
            nd.depthCompareFunction = MTLCompareFunctionAlways;
            nd.depthWriteEnabled = NO;
            g_clear_dss[0] = [g_dev newDepthStencilStateWithDescriptor:nd];
        }
        [enc setDepthStencilState:g_clear_dss[0]];
        if (clear_stencil) [enc setStencilReferenceValue:0];
    }
}
int32_t msys_mtl_begin_render_pass(const MsysMtlRenderPassDesc *desc, const MsysMtlColorAtt *colors, uint32_t color_count) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        if (!desc || desc->width == 0 || desc->height == 0 || color_count > MSYS_MTL_MAX_COLOR_ATTS) return MSYS_MTL_ERR_INVALID_ARG;
        if (color_count > 0 && !colors) return MSYS_MTL_ERR_INVALID_ARG;
        if (color_count == 0 && desc->depth_view_id == 0) return MSYS_MTL_ERR_INVALID_ARG;

        MTLRenderPassDescriptor *rpd = [MTLRenderPassDescriptor renderPassDescriptor];
        MTLPixelFormat color_fmts[MSYS_MTL_MAX_COLOR_ATTS] = { MTLPixelFormatInvalid };
        MTLPixelFormat depth_fmt = MTLPixelFormatInvalid;
        uint32_t att_w = 0, att_h = 0;
        for (uint32_t i = 0; i < color_count; i++) {
            MsysMtlTexEntry *ve = dict_get(g_views, colors[i].view_id);
            if (!ve) return MSYS_MTL_ERR_INVALID_HANDLE;
            if ((ve.usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
            uint32_t tw = (uint32_t)ve.tex.width;
            uint32_t th = (uint32_t)ve.tex.height;
            if (att_w == 0 || tw < att_w) att_w = tw;
            if (att_h == 0 || th < att_h) att_h = th;
            color_fmts[i] = ve.tex.pixelFormat;
            int lok = 0, sok = 0;
            rpd.colorAttachments[i].texture = ve.tex;
            rpd.colorAttachments[i].loadAction = map_load(colors[i].load_op, &lok);
            rpd.colorAttachments[i].storeAction = map_store(colors[i].store_op, &sok);
            if (!lok || !sok) return MSYS_MTL_ERR_INVALID_ARG;
            rpd.colorAttachments[i].clearColor = MTLClearColorMake(
                colors[i].clear_rgba[0], colors[i].clear_rgba[1], colors[i].clear_rgba[2], colors[i].clear_rgba[3]);
        }
        int has_depth = 0, has_stencil = 0;
        if (desc->depth_view_id != 0) {
            MsysMtlTexEntry *de = dict_get(g_views, desc->depth_view_id);
            if (!de) return MSYS_MTL_ERR_INVALID_HANDLE;
            if ((de.usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
            uint32_t tw = (uint32_t)de.tex.width;
            uint32_t th = (uint32_t)de.tex.height;
            if (att_w == 0 || tw < att_w) att_w = tw;
            if (att_h == 0 || th < att_h) att_h = th;
            int lok = 0, sok = 0;
            MTLLoadAction la = map_load(desc->depth_load_op, &lok);
            MTLStoreAction sa = map_store(desc->depth_store_op, &sok);
            if (!lok || !sok) return MSYS_MTL_ERR_INVALID_ARG;
            depth_fmt = de.tex.pixelFormat;
            if (depth_fmt != MTLPixelFormatStencil8) {
                has_depth = 1;
                rpd.depthAttachment.texture = de.tex;
                rpd.depthAttachment.loadAction = la;
                rpd.depthAttachment.storeAction = sa;
                rpd.depthAttachment.clearDepth = desc->clear_depth;
            }
            if (depth_fmt == MTLPixelFormatDepth32Float_Stencil8 || depth_fmt == MTLPixelFormatStencil8) {
                has_stencil = 1;
                rpd.stencilAttachment.texture = de.tex;
                rpd.stencilAttachment.loadAction = la;
                rpd.stencilAttachment.storeAction = sa;
                rpd.stencilAttachment.clearStencil = desc->clear_stencil & 0xFFu;
            }
        }
        NSUInteger ax = desc->x > att_w ? att_w : (NSUInteger)desc->x;
        NSUInteger ay = desc->y > att_h ? att_h : (NSUInteger)desc->y;
        NSUInteger aw = (desc->width > att_w - ax) ? (att_w - ax) : (NSUInteger)desc->width;
        NSUInteger ah = (desc->height > att_h - ay) ? (att_h - ay) : (NSUInteger)desc->height;
        int is_subrect = (ax != 0 || ay != 0 || aw != att_w || ah != att_h);
        uint32_t color_clear_mask = 0;
        int sub_clear_depth = 0, sub_clear_stencil = 0;
        if (is_subrect) {
            for (uint32_t i = 0; i < color_count; i++) {
                if (rpd.colorAttachments[i].loadAction == MTLLoadActionClear) {
                    rpd.colorAttachments[i].loadAction = MTLLoadActionLoad;
                    color_clear_mask |= (1u << i);
                } else if (rpd.colorAttachments[i].loadAction == MTLLoadActionDontCare) {
                    rpd.colorAttachments[i].loadAction = MTLLoadActionLoad;
                }
            }
            if (has_depth) {
                if (rpd.depthAttachment.loadAction == MTLLoadActionClear) {
                    rpd.depthAttachment.loadAction = MTLLoadActionLoad;
                    sub_clear_depth = 1;
                } else if (rpd.depthAttachment.loadAction == MTLLoadActionDontCare) {
                    rpd.depthAttachment.loadAction = MTLLoadActionLoad;
                }
            }
            if (has_stencil) {
                if (rpd.stencilAttachment.loadAction == MTLLoadActionClear) {
                    rpd.stencilAttachment.loadAction = MTLLoadActionLoad;
                    sub_clear_stencil = 1;
                } else if (rpd.stencilAttachment.loadAction == MTLLoadActionDontCare) {
                    rpd.stencilAttachment.loadAction = MTLLoadActionLoad;
                }
            }
        }
        id<MTLCommandBuffer> cb = ensure_cmd();
        id<MTLRenderCommandEncoder> enc = [cb renderCommandEncoderWithDescriptor:rpd];
        if (!enc) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        g_enc = enc;
        g_pass_w = att_w;
        g_pass_h = att_h;
        g_pass_area = (MTLScissorRect){ ax, ay, aw, ah };
        g_bound_pipe = nil;
        g_bound_ibo = nil;
        // Match Renderpearl (VulkanRenderPass): default viewport covers the full attachment,
        // while RenderArea constrains the initial scissor (and sub-rect clears).
        MTLViewport vp = { 0.0, 0.0, (double)att_w, (double)att_h, 0.0, 1.0 };
        [enc setViewport:vp];
        [enc setScissorRect:g_pass_area];
        if (is_subrect && (color_clear_mask != 0 || sub_clear_depth || sub_clear_stencil)) {
            emit_subrect_clear(enc, color_fmts, colors, color_count, color_clear_mask,
                depth_fmt, sub_clear_depth, desc->clear_depth, sub_clear_stencil, desc->clear_stencil);
        }
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_end_render_pass(void) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    [g_enc endEncoding];
    g_enc = nil;
    g_bound_pipe = nil;
    g_bound_ibo = nil;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_pipeline(uint64_t pipe_id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    os_unfair_lock_lock(&g_lock);
    MsysMtlPipeEntry *pe = g_pipes[@(pipe_id)];
    os_unfair_lock_unlock(&g_lock);
    if (!pe) return MSYS_MTL_ERR_INVALID_HANDLE;
    [g_enc setRenderPipelineState:pe.pso];
    if (pe.dss) [g_enc setDepthStencilState:pe.dss];
    if (pe.hasStencil) [g_enc setStencilFrontReferenceValue:pe.stencilRefFront backReferenceValue:pe.stencilRefBack];
    [g_enc setTriangleFillMode:pe.fill];
    [g_enc setCullMode:pe.cull];
    g_bound_pipe = pe;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_uniform_buffer(uint32_t slot, uint64_t buf_id, uint64_t off, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (slot >= MSYS_MTL_PUSH_CONST_SLOT || (off & 255u) != 0) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlBufEntry *e = dict_get(g_bufs, buf_id);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e.usage & MSYS_MTL_BUF_UNIFORM) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e.size || len > e.size - off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    [g_enc setVertexBuffer:e.buf offset:(NSUInteger)off atIndex:slot];
    [g_enc setFragmentBuffer:e.buf offset:(NSUInteger)off atIndex:slot];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_texel_buffer(uint32_t slot, uint64_t buf_id, uint64_t off, uint64_t len, uint32_t fmt) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
        MsysMtlBufEntry *e = dict_get(g_bufs, buf_id);
        if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((e.usage & MSYS_MTL_BUF_TEXEL_BUFFER) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        if (off > e.size || len > e.size - off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        id<MTLTexture> tb = nil;
        if (e.cachedTb && e.cachedTbOff == off && e.cachedTbLen == len && e.cachedTbFmt == fmt) {
            tb = e.cachedTb;
        } else {
            uint32_t bpp = 0;
            MTLPixelFormat pf = map_format(fmt, &bpp, NULL, NULL);
            if (pf == MTLPixelFormatInvalid || bpp == 0) return MSYS_MTL_ERR_UNSUPPORTED;
            NSUInteger align = [g_dev minimumLinearTextureAlignmentForPixelFormat:pf];
            if (align > 0 && (off % align) != 0) return MSYS_MTL_ERR_INVALID_ARG;
            NSUInteger count = (NSUInteger)(len / bpp);
            if (count == 0) count = 1;
            MTLTextureDescriptor *td = [MTLTextureDescriptor textureBufferDescriptorWithPixelFormat:pf
                                                                                              width:count
                                                                                    resourceOptions:MTLResourceStorageModeShared
                                                                                              usage:MTLTextureUsageShaderRead];
            NSUInteger raw_row = count * bpp;
            NSUInteger row = (align > 1) ? ((raw_row + align - 1) & ~(align - 1)) : raw_row;
            if (off + row > e.size) {
                NSUInteger avail = (NSUInteger)(e.size - off);
                row = (align > 1) ? (avail & ~(align - 1)) : avail;
                if (row < bpp) row = raw_row;
                td.width = row / bpp;
            }
            tb = [e.buf newTextureWithDescriptor:td offset:(NSUInteger)off bytesPerRow:row];
            if (!tb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
            e.cachedTb = tb;
            e.cachedTbOff = off;
            e.cachedTbLen = len;
            e.cachedTbFmt = fmt;
        }
        [g_enc setVertexTexture:tb atIndex:slot];
        [g_enc setFragmentTexture:tb atIndex:slot];
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_set_uniform_texture(uint32_t slot, uint64_t view_id, uint64_t sampler_id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    MsysMtlTexEntry *ve = dict_get(g_views, view_id);
    id<MTLSamplerState> ss = dict_get(g_samplers, sampler_id);
    if (!ve || !ss) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((ve.usage & MSYS_MTL_TEX_BINDING) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    [g_enc setVertexTexture:ve.tex atIndex:slot];
    [g_enc setFragmentTexture:ve.tex atIndex:slot];
    [g_enc setVertexSamplerState:ss atIndex:slot];
    [g_enc setFragmentSamplerState:ss atIndex:slot];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_push_constants(const void *data, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (!data || len == 0 || len > MSYS_MTL_MAX_PUSH_CONST || (len & 3u) != 0) return MSYS_MTL_ERR_INVALID_ARG;
    if (g_bound_pipe && len > g_bound_pipe.pushConstBytes) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    [g_enc setVertexBytes:data length:(NSUInteger)len atIndex:MSYS_MTL_PUSH_CONST_SLOT];
    [g_enc setFragmentBytes:data length:(NSUInteger)len atIndex:MSYS_MTL_PUSH_CONST_SLOT];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_viewport(int32_t x, int32_t y, uint32_t w, uint32_t h) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (w == 0 || h == 0) return MSYS_MTL_ERR_INVALID_ARG;
    MTLViewport vp = { (double)x, (double)y, (double)w, (double)h, 0.0, 1.0 };
    [g_enc setViewport:vp];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_enable_scissor(int32_t x, int32_t y, uint32_t w, uint32_t h) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    int64_t x0 = (int64_t)x, y0 = (int64_t)y;
    int64_t x1 = x0 + (int64_t)w, y1 = y0 + (int64_t)h;
    int64_t ax0 = (int64_t)g_pass_area.x, ay0 = (int64_t)g_pass_area.y;
    int64_t ax1 = ax0 + (int64_t)g_pass_area.width, ay1 = ay0 + (int64_t)g_pass_area.height;
    if (x0 < ax0) x0 = ax0;
    if (y0 < ay0) y0 = ay0;
    if (x1 > ax1) x1 = ax1;
    if (y1 > ay1) y1 = ay1;
    if (x1 < x0) x1 = x0;
    if (y1 < y0) y1 = y0;
    MTLScissorRect sr = { (NSUInteger)x0, (NSUInteger)y0, (NSUInteger)(x1 - x0), (NSUInteger)(y1 - y0) };
    [g_enc setScissorRect:sr];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_disable_scissor(void) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    [g_enc setScissorRect:g_pass_area];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_vertex_buffer(uint32_t slot, uint64_t buf_id, uint64_t off, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (slot >= MSYS_MTL_PUSH_CONST_SLOT) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlBufEntry *e = dict_get(g_bufs, buf_id);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e.usage & MSYS_MTL_BUF_VERTEX) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e.size || len > e.size - off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    [g_enc setVertexBuffer:e.buf offset:(NSUInteger)off atIndex:slot];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_index_buffer(uint64_t buf_id, uint32_t index_type) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (index_type > 1u) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlBufEntry *e = dict_get(g_bufs, buf_id);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e.usage & MSYS_MTL_BUF_INDEX) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    g_bound_ibo = e.buf;
    g_bound_index_type = index_type == 0u ? MTLIndexTypeUInt16 : MTLIndexTypeUInt32;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_draw(uint32_t vertex_count, uint32_t instance_count, uint32_t first_vertex, uint32_t first_instance) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (!g_bound_pipe) return MSYS_MTL_ERR_INVALID_ARG;
    if (g_bound_pipe.isFan) {
        if (vertex_count < 3u) return MSYS_MTL_OK;
        uint32_t tris = vertex_count - 2u;
        if (tris > (UINT32_MAX / 12u)) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        if (!g_fan_ibo || g_fan_tris < tris) {
            @autoreleasepool {
                uint32_t cap = g_fan_tris < 64u ? 64u : g_fan_tris;
                while (cap < tris && cap <= (UINT32_MAX / 24u)) cap *= 2u;
                if (cap < tris) cap = tris;
                id<MTLBuffer> fib = [g_dev newBufferWithLength:(NSUInteger)cap * 12u options:MTLResourceStorageModeShared];
                if (!fib) return MSYS_MTL_ERR_OUT_OF_MEMORY;
                uint32_t *dst = (uint32_t *)fib.contents;
                for (uint32_t t = 0; t < cap; t++) {
                    dst[t * 3u + 0u] = 0u;
                    dst[t * 3u + 1u] = t + 1u;
                    dst[t * 3u + 2u] = t + 2u;
                }
                g_fan_ibo = fib;
                g_fan_tris = cap;
            }
        }
        [g_enc drawIndexedPrimitives:MTLPrimitiveTypeTriangle indexCount:tris * 3u indexType:MTLIndexTypeUInt32
                         indexBuffer:g_fan_ibo indexBufferOffset:0 instanceCount:instance_count
                          baseVertex:(NSInteger)first_vertex baseInstance:first_instance];
        return MSYS_MTL_OK;
    }
    [g_enc drawPrimitives:g_bound_pipe.prim vertexStart:first_vertex vertexCount:vertex_count instanceCount:instance_count baseInstance:first_instance];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_draw_indexed(uint32_t index_count, uint32_t instance_count, uint32_t first_index, int32_t vertex_offset, uint32_t first_instance) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (!g_bound_pipe || !g_bound_ibo) return MSYS_MTL_ERR_INVALID_ARG;
    NSUInteger stride = g_bound_index_type == MTLIndexTypeUInt16 ? 2 : 4;
    if (g_bound_pipe.isFan) {
        if (index_count < 3u) return MSYS_MTL_OK;
        uint64_t ibo_elems = (uint64_t)g_bound_ibo.length / (uint64_t)stride;
        if ((uint64_t)first_index > ibo_elems || (uint64_t)index_count > ibo_elems - (uint64_t)first_index) {
            return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        }
        @autoreleasepool {
            uint32_t tris = index_count - 2u;
            if (tris > (UINT32_MAX / 12u)) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
            uint32_t out_cnt = tris * 3u;
            id<MTLBuffer> fib = [g_dev newBufferWithLength:(NSUInteger)out_cnt * 4u options:MTLResourceStorageModeShared];
            if (!fib) return MSYS_MTL_ERR_OUT_OF_MEMORY;
            uint32_t *dst = (uint32_t *)fib.contents;
            const uint8_t *base = (const uint8_t *)g_bound_ibo.contents + (NSUInteger)first_index * stride;
            if (stride == 2) {
                const uint16_t *src = (const uint16_t *)base;
                for (uint32_t t = 0; t < tris; t++) {
                    dst[t * 3u + 0u] = src[0];
                    dst[t * 3u + 1u] = src[t + 1u];
                    dst[t * 3u + 2u] = src[t + 2u];
                }
            } else {
                const uint32_t *src = (const uint32_t *)base;
                for (uint32_t t = 0; t < tris; t++) {
                    dst[t * 3u + 0u] = src[0];
                    dst[t * 3u + 1u] = src[t + 1u];
                    dst[t * 3u + 2u] = src[t + 2u];
                }
            }
            [g_enc drawIndexedPrimitives:MTLPrimitiveTypeTriangle indexCount:out_cnt indexType:MTLIndexTypeUInt32
                             indexBuffer:fib indexBufferOffset:0 instanceCount:instance_count
                              baseVertex:vertex_offset baseInstance:first_instance];
        }
        return MSYS_MTL_OK;
    }
    [g_enc drawIndexedPrimitives:g_bound_pipe.prim
                      indexCount:index_count
                       indexType:g_bound_index_type
                     indexBuffer:g_bound_ibo
               indexBufferOffset:(NSUInteger)first_index * stride
                   instanceCount:instance_count
                      baseVertex:vertex_offset
                    baseInstance:first_instance];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_draw_indirect(uint64_t args_buf, uint64_t off, uint64_t len, uint32_t draw_count) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (!g_bound_pipe || (off & 3u) != 0) return MSYS_MTL_ERR_INVALID_ARG;
    if (draw_count > 1u) return MSYS_MTL_ERR_UNSUPPORTED;
    MsysMtlBufEntry *e = dict_get(g_bufs, args_buf);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e.usage & MSYS_MTL_BUF_INDIRECT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e.size || len > e.size - off || (uint64_t)draw_count * 16u > len) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    if (draw_count == 1u) {
        [g_enc drawPrimitives:g_bound_pipe.prim indirectBuffer:e.buf indirectBufferOffset:(NSUInteger)off];
    }
    return MSYS_MTL_OK;
}

int32_t msys_mtl_draw_indexed_indirect(uint64_t args_buf, uint64_t off, uint64_t len, uint32_t draw_count) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (!g_bound_pipe || !g_bound_ibo || (off & 3u) != 0) return MSYS_MTL_ERR_INVALID_ARG;
    if (draw_count > 1u) return MSYS_MTL_ERR_UNSUPPORTED;
    MsysMtlBufEntry *e = dict_get(g_bufs, args_buf);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e.usage & MSYS_MTL_BUF_INDIRECT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e.size || len > e.size - off || (uint64_t)draw_count * 20u > len) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    if (draw_count == 1u) {
        [g_enc drawIndexedPrimitives:g_bound_pipe.prim
                           indexType:g_bound_index_type
                         indexBuffer:g_bound_ibo
                   indexBufferOffset:0
                      indirectBuffer:e.buf
                indirectBufferOffset:(NSUInteger)off];
    }
    return MSYS_MTL_OK;
}

int32_t msys_mtl_submit(void) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        if (g_cmd) {
            [g_cmd commit];
            g_cmd = nil;
        }
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_create_fence(uint64_t *out_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        if (!out_id) return MSYS_MTL_ERR_INVALID_ARG;
        id<MTLCommandBuffer> cb = ensure_cmd();
        if (!cb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        uint64_t val = ++g_event_seq;
        [cb encodeSignalEvent:g_event value:val];
        MsysMtlFenceEntry *fe = [MsysMtlFenceEntry new];
        fe.targetValue = val;
        fe.cmdBuf = cb;
        uint64_t id = alloc_id();
        dict_put(g_fences, id, fe);
        *out_id = id;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_wait_fence(uint64_t id, uint64_t timeout_ns, int32_t *out_signaled) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!out_signaled) return MSYS_MTL_ERR_INVALID_ARG;
        MsysMtlFenceEntry *fe = dict_get(g_fences, id);
        if (!fe) return MSYS_MTL_ERR_INVALID_HANDLE;
        if (g_event.signaledValue < fe.targetValue) {
            if (timeout_ns == 0) {
                *out_signaled = 0;
                return MSYS_MTL_OK;
            }
            if (fe.cmdBuf && fe.cmdBuf == g_cmd && !g_enc) {
                [g_cmd commit];
                g_cmd = nil;
            }
            if (fe.cmdBuf && fe.cmdBuf.status >= MTLCommandBufferStatusCommitted) {
                if (@available(macOS 15.0, *)) {
                    if (timeout_ns < (1ULL << 50)) {
                        uint64_t ms = (timeout_ns + 999999ULL) / 1000000ULL;
                        if (ms == 0ULL) ms = 1ULL;
                        (void)[g_event waitUntilSignaledValue:fe.targetValue timeoutMS:ms];
                    } else {
                        [fe.cmdBuf waitUntilCompleted];
                    }
                } else {
                    [fe.cmdBuf waitUntilCompleted];
                }
            }
        }
        if (fe.cmdBuf && fe.cmdBuf.status == MTLCommandBufferStatusError) {
            set_err(fe.cmdBuf.error.localizedDescription ?: @"Metal command buffer GPU fault");
            *out_signaled = 0;
            return MSYS_MTL_ERR_GPU_FAULT;
        }
        int32_t sig = (g_event.signaledValue >= fe.targetValue) ? 1 : 0;
        if (sig && fe.cmdBuf && timeout_ns > 0) {
            if (g_gpu_stats_on < 0) {
                const char *ev = getenv("MARROW_MTL_GPU_STATS");
                g_gpu_stats_on = (ev && ev[0] == '1') ? 1 : 0;
                if (g_gpu_stats_on == 1) atexit(dump_gpu_stats);
            }
            if (g_gpu_stats_on == 1) {
                if (fe.cmdBuf.status < MTLCommandBufferStatusCompleted) [fe.cmdBuf waitUntilCompleted];
                double gs = fe.cmdBuf.GPUStartTime, ge = fe.cmdBuf.GPUEndTime;
                if (ge > gs && gs > 0.0) {
                    double ms = (ge - gs) * 1000.0;
                    g_gpu_stats_n++;
                    g_gpu_stats_sum_ms += ms;
                    if (ms < g_gpu_stats_min_ms) g_gpu_stats_min_ms = ms;
                    if (ms > g_gpu_stats_max_ms) g_gpu_stats_max_ms = ms;
                }
            }
        }
        *out_signaled = sig;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_fence(uint64_t id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!dict_take(g_fences, id)) return MSYS_MTL_ERR_INVALID_HANDLE;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_configure_layer(void *ca_metal_layer, uint32_t width, uint32_t height, int32_t vsync) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!ca_metal_layer || width == 0 || height == 0) return MSYS_MTL_ERR_INVALID_ARG;
        CAMetalLayer *layer = (__bridge CAMetalLayer *)ca_metal_layer;
        layer.device = g_dev;
        layer.pixelFormat = MTLPixelFormatBGRA8Unorm;
        layer.drawableSize = CGSizeMake((CGFloat)width, (CGFloat)height);
        layer.maximumDrawableCount = 3;
        layer.framebufferOnly = NO;
        layer.displaySyncEnabled = vsync ? YES : NO;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_present_layer(void *ca_metal_layer, uint64_t src_tex_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        if (!ca_metal_layer) return MSYS_MTL_ERR_INVALID_ARG;
        MsysMtlTexEntry *te = dict_get(g_texs, src_tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        CAMetalLayer *layer = (__bridge CAMetalLayer *)ca_metal_layer;
        id<CAMetalDrawable> drawable = [layer nextDrawable];
        if (!drawable) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        id<MTLCommandBuffer> cb = ensure_cmd();
        if (te.tex.pixelFormat == drawable.texture.pixelFormat) {
            id<MTLBlitCommandEncoder> blit = [cb blitCommandEncoder];
            NSUInteger w = te.width < drawable.texture.width ? te.width : drawable.texture.width;
            NSUInteger h = te.height < drawable.texture.height ? te.height : drawable.texture.height;
            [blit copyFromTexture:te.tex sourceSlice:0 sourceLevel:0 sourceOrigin:MTLOriginMake(0, 0, 0)
                       sourceSize:MTLSizeMake(w, h, 1)
                        toTexture:drawable.texture destinationSlice:0 destinationLevel:0 destinationOrigin:MTLOriginMake(0, 0, 0)];
            [blit endEncoding];
        } else {
            if (!g_blit_pso) {
                NSString *src = @"#include <metal_stdlib>\nusing namespace metal;\n"
                    "struct O { float4 p [[position]]; float2 uv; };\n"
                    "vertex O bvs(uint i [[vertex_id]]) {\n"
                    "  float2 p = float2((i == 1) ? 3.0 : -1.0, (i == 2) ? 3.0 : -1.0);\n"
                    "  O o; o.p = float4(p, 0.0, 1.0); o.uv = float2((p.x + 1.0) * 0.5, (p.y + 1.0) * 0.5); return o;\n"
                    "}\n"
                    "fragment float4 bfs(O in [[stage_in]], texture2d<float> t [[texture(0)]], sampler s [[sampler(0)]]) {\n"
                    "  return t.sample(s, in.uv);\n"
                    "}\n";
                NSError *err = nil;
                id<MTLLibrary> bl = [g_dev newLibraryWithSource:src options:nil error:&err];
                if (!bl) { set_err(err.localizedDescription); return MSYS_MTL_ERR_SHADER_COMPILE; }
                MTLRenderPipelineDescriptor *bpd = [MTLRenderPipelineDescriptor new];
                bpd.vertexFunction = [bl newFunctionWithName:@"bvs"];
                bpd.fragmentFunction = [bl newFunctionWithName:@"bfs"];
                bpd.colorAttachments[0].pixelFormat = drawable.texture.pixelFormat;
                g_blit_pso = [g_dev newRenderPipelineStateWithDescriptor:bpd error:&err];
                if (!g_blit_pso) { set_err(err.localizedDescription); return MSYS_MTL_ERR_SHADER_COMPILE; }
                MTLSamplerDescriptor *sd = [MTLSamplerDescriptor new];
                sd.minFilter = MTLSamplerMinMagFilterNearest;
                sd.magFilter = MTLSamplerMinMagFilterNearest;
                g_blit_samp = [g_dev newSamplerStateWithDescriptor:sd];
            }
            MTLRenderPassDescriptor *rpd = [MTLRenderPassDescriptor renderPassDescriptor];
            rpd.colorAttachments[0].texture = drawable.texture;
            rpd.colorAttachments[0].loadAction = MTLLoadActionDontCare;
            rpd.colorAttachments[0].storeAction = MTLStoreActionStore;
            id<MTLRenderCommandEncoder> re = [cb renderCommandEncoderWithDescriptor:rpd];
            [re setRenderPipelineState:g_blit_pso];
            [re setFragmentTexture:te.tex atIndex:0];
            [re setFragmentSamplerState:g_blit_samp atIndex:0];
            [re drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
            [re endEncoding];
        }
        [cb presentDrawable:drawable];
        [cb commit];
        g_cmd = nil;
        return MSYS_MTL_OK;
    }
}
static uint16_t rd_u16_le(const uint8_t *p) {
    return (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

static uint32_t rd_u32_le(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

static uint64_t rd_u64_le(const uint8_t *p) {
    return (uint64_t)rd_u32_le(p) | ((uint64_t)rd_u32_le(p + 4) << 32);
}

static float rd_f32_le(const uint8_t *p) {
    uint32_t bits = rd_u32_le(p);
    float f = 0.0f;
    memcpy(&f, &bits, sizeof(f));
    return f;
}

static double rd_f64_le(const uint8_t *p) {
    uint64_t bits = rd_u64_le(p);
    double d = 0.0;
    memcpy(&d, &bits, sizeof(d));
    return d;
}

int32_t msys_mtl_replay_mrhi(const uint8_t *stream, uint64_t len, uint32_t *out_executed) {
    if (out_executed) *out_executed = 0;
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!stream || len < 16u) return MSYS_MTL_ERR_BAD_STREAM;
    if (rd_u32_le(stream) != MSYS_MRHI_MAGIC) return MSYS_MTL_ERR_BAD_STREAM;
    if (rd_u16_le(stream + 4) != MSYS_MRHI_VERSION) return MSYS_MTL_ERR_BAD_STREAM;
    if (rd_u16_le(stream + 6) != 0u) return MSYS_MTL_ERR_BAD_STREAM;
    uint32_t want_count = rd_u32_le(stream + 8);
    uint64_t total = (uint64_t)rd_u32_le(stream + 12);
    if (total < 16u || total > len || (total & 7u) != 0u) return MSYS_MTL_ERR_BAD_STREAM;

    uint64_t cur = 16u;
    uint32_t seen = 0u;
    MsysMtlColorAtt colors[MSYS_MTL_MAX_COLOR_ATTS];

    @autoreleasepool {
        while (cur < total) {
            if (total - cur < 8u) { if (out_executed) *out_executed = seen; return MSYS_MTL_ERR_BAD_STREAM; }
            const uint8_t *hdr = stream + cur;
            uint16_t op = rd_u16_le(hdr);
            uint16_t fl = rd_u16_le(hdr + 2);
            uint64_t plen = (uint64_t)rd_u32_le(hdr + 4);
            if (fl != 0u || plen > UINT64_MAX - 7u) { if (out_executed) *out_executed = seen; return MSYS_MTL_ERR_BAD_STREAM; }
            uint64_t padded = (plen + 7u) & ~7ULL;
            uint64_t p_off = cur + 8u;
            if (padded > total - p_off || seen >= want_count) {
                if (out_executed) *out_executed = seen;
                return MSYS_MTL_ERR_BAD_STREAM;
            }
            const uint8_t *p = stream + p_off;
            int32_t rc = MSYS_MTL_ERR_BAD_STREAM;

            switch (op) {
                case 1: { // CMD_WRITE_BUFFER
                    if (plen < 24u) break;
                    uint64_t buf = rd_u64_le(p);
                    uint64_t off = rd_u64_le(p + 8);
                    uint64_t slen = rd_u64_le(p + 16);
                    uint64_t dlen = plen - 24u;
                    if (dlen > slen) { rc = MSYS_MTL_ERR_OUT_OF_BOUNDS; break; }
                    rc = msys_mtl_write_buffer(buf, off, p + 24, dlen);
                    break;
                }
                case 2: // CMD_COPY_BUFFER
                    if (plen != 40u) break;
                    rc = msys_mtl_copy_buffer(rd_u64_le(p), rd_u64_le(p + 8), rd_u64_le(p + 16), rd_u64_le(p + 24), rd_u64_le(p + 32));
                    break;
                case 3: { // CMD_BEGIN_PASS
                    if (plen < 40u) break;
                    uint32_t cc = p[27];
                    if (cc > MSYS_MTL_MAX_COLOR_ATTS || plen != 40u + (uint64_t)cc * 32u) break;
                    MsysMtlRenderPassDesc rpd;
                    rpd.x = rd_u32_le(p);
                    rpd.y = rd_u32_le(p + 4);
                    rpd.width = rd_u32_le(p + 8);
                    rpd.height = rd_u32_le(p + 12);
                    rpd.depth_view_id = rd_u64_le(p + 16);
                    rpd.depth_load_op = p[24];
                    rpd.depth_store_op = p[25];
                    rpd.clear_stencil = p[26];
                    rpd.clear_depth = rd_f64_le(p + 32);
                    for (uint32_t i = 0; i < cc; i++) {
                        const uint8_t *cp = p + 40u + (uint64_t)i * 32u;
                        colors[i].view_id = rd_u64_le(cp);
                        colors[i].load_op = cp[8];
                        colors[i].store_op = cp[9];
                        colors[i].clear_rgba[0] = rd_f32_le(cp + 16);
                        colors[i].clear_rgba[1] = rd_f32_le(cp + 20);
                        colors[i].clear_rgba[2] = rd_f32_le(cp + 24);
                        colors[i].clear_rgba[3] = rd_f32_le(cp + 28);
                    }
                    rc = msys_mtl_begin_render_pass(&rpd, colors, cc);
                    break;
                }
                case 4: // CMD_NEXT_SUBPASS
                    if (plen != 0u) break;
                    rc = MSYS_MTL_ERR_UNSUPPORTED;
                    break;
                case 5: // CMD_END_PASS
                    if (plen != 0u) break;
                    rc = msys_mtl_end_render_pass();
                    break;
                case 6: // CMD_SET_PIPELINE
                    if (plen != 8u) break;
                    rc = msys_mtl_set_pipeline(rd_u64_le(p));
                    break;
                case 7: // CMD_SET_UNIFORM_BUFFER
                    if (plen != 32u) break;
                    rc = msys_mtl_set_uniform_buffer(rd_u32_le(p), rd_u64_le(p + 8), rd_u64_le(p + 16), rd_u64_le(p + 24));
                    break;
                case 8: // CMD_SET_UNIFORM_TEXTURE
                    if (plen != 24u) break;
                    rc = msys_mtl_set_uniform_texture(rd_u32_le(p), rd_u64_le(p + 8), rd_u64_le(p + 16));
                    break;
                case 9: // CMD_PUSH_CONSTANTS
                    if (plen > MSYS_MTL_MAX_PUSH_CONST) break;
                    rc = msys_mtl_push_constants(p, plen);
                    break;
                case 10: // CMD_SET_VIEWPORT
                    if (plen != 16u) break;
                    rc = msys_mtl_set_viewport((int32_t)rd_u32_le(p), (int32_t)rd_u32_le(p + 4), rd_u32_le(p + 8), rd_u32_le(p + 12));
                    break;
                case 11: // CMD_ENABLE_SCISSOR
                    if (plen != 16u) break;
                    rc = msys_mtl_enable_scissor((int32_t)rd_u32_le(p), (int32_t)rd_u32_le(p + 4), rd_u32_le(p + 8), rd_u32_le(p + 12));
                    break;
                case 12: // CMD_DISABLE_SCISSOR
                    if (plen != 0u) break;
                    rc = msys_mtl_disable_scissor();
                    break;
                case 13: // CMD_SET_VERTEX_BUFFER
                    if (plen != 32u) break;
                    rc = msys_mtl_set_vertex_buffer(rd_u32_le(p), rd_u64_le(p + 8), rd_u64_le(p + 16), rd_u64_le(p + 24));
                    break;
                case 14: // CMD_SET_INDEX_BUFFER
                    if (plen != 16u) break;
                    rc = msys_mtl_set_index_buffer(rd_u64_le(p), rd_u32_le(p + 8));
                    break;
                case 15: // CMD_DRAW
                    if (plen != 16u) break;
                    rc = msys_mtl_draw(rd_u32_le(p), rd_u32_le(p + 4), rd_u32_le(p + 8), rd_u32_le(p + 12));
                    break;
                case 16: // CMD_DRAW_INDEXED
                    if (plen != 24u) break;
                    rc = msys_mtl_draw_indexed(rd_u32_le(p), rd_u32_le(p + 4), rd_u32_le(p + 8), (int32_t)rd_u32_le(p + 12), rd_u32_le(p + 16));
                    break;
                case 17: // CMD_DRAW_INDIRECT
                    if (plen != 32u) break;
                    rc = msys_mtl_draw_indirect(rd_u64_le(p), rd_u64_le(p + 8), rd_u64_le(p + 16), rd_u32_le(p + 24));
                    break;
                case 18: // CMD_DRAW_INDEXED_INDIRECT
                    if (plen != 32u) break;
                    rc = msys_mtl_draw_indexed_indirect(rd_u64_le(p), rd_u64_le(p + 8), rd_u64_le(p + 16), rd_u32_le(p + 24));
                    break;
                case 19: // CMD_SUBMIT
                    if (plen != 0u) break;
                    rc = msys_mtl_submit();
                    break;
                default:
                    rc = MSYS_MTL_ERR_BAD_STREAM;
                    break;
            }
            if (rc != MSYS_MTL_OK) {
                if (out_executed) *out_executed = seen;
                return rc;
            }
            seen++;
            cur = p_off + padded;
        }
    }

    if (out_executed) *out_executed = seen;
    return seen == want_count ? MSYS_MTL_OK : MSYS_MTL_ERR_BAD_STREAM;
}

void *msys_mtl_buffer_contents(uint64_t id) {
    if (!g_dev) return NULL;
    MsysMtlBufEntry *e = dict_get(g_bufs, id);
    return e ? e.buf.contents : NULL;
}

int32_t msys_mtl_clear_color_texture(uint64_t tex_id, float r, float g, float b, float a) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *te = dict_get(g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te.usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        MTLRenderPassDescriptor *rpd = [MTLRenderPassDescriptor renderPassDescriptor];
        rpd.colorAttachments[0].texture = te.tex;
        rpd.colorAttachments[0].loadAction = MTLLoadActionClear;
        rpd.colorAttachments[0].storeAction = MTLStoreActionStore;
        rpd.colorAttachments[0].clearColor = MTLClearColorMake(r, g, b, a);
        id<MTLCommandBuffer> cb = ensure_cmd();
        id<MTLRenderCommandEncoder> enc = [cb renderCommandEncoderWithDescriptor:rpd];
        if (!enc) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        [enc endEncoding];
        return MSYS_MTL_OK;
    }
}

static MTLStencilOperation map_stencil_op(uint32_t op, int *ok) {
    *ok = 1;
    switch (op) {
        case 0: return MTLStencilOperationKeep;
        case 1: return MTLStencilOperationZero;
        case 2: return MTLStencilOperationReplace;
        case 3: return MTLStencilOperationIncrementClamp;
        case 4: return MTLStencilOperationDecrementClamp;
        case 5: return MTLStencilOperationInvert;
        case 6: return MTLStencilOperationIncrementWrap;
        case 7: return MTLStencilOperationDecrementWrap;
        default: *ok = 0; return MTLStencilOperationKeep;
    }
}

static MTLStencilDescriptor *make_stencil_desc(const MsysMtlStencilFace *f) {
    int ok1 = 0, ok2 = 0, ok3 = 0, ok4 = 0;
    MTLStencilDescriptor *sd = [MTLStencilDescriptor new];
    sd.stencilFailureOperation = map_stencil_op(f->fail_op, &ok1);
    sd.depthStencilPassOperation = map_stencil_op(f->pass_op, &ok2);
    sd.depthFailureOperation = map_stencil_op(f->depth_fail_op, &ok3);
    sd.stencilCompareFunction = map_compare(f->compare, &ok4);
    if (!ok1 || !ok2 || !ok3 || !ok4) return nil;
    sd.readMask = f->read_mask & 0xFFu;
    sd.writeMask = f->write_mask & 0xFFu;
    return sd;
}

int32_t msys_mtl_set_pipeline_stencil(uint64_t pipe_id, const MsysMtlStencilFace *front, const MsysMtlStencilFace *back) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!front || !back) return MSYS_MTL_ERR_INVALID_ARG;
        MsysMtlPipeEntry *pe = dict_get(g_pipes, pipe_id);
        if (!pe) return MSYS_MTL_ERR_INVALID_HANDLE;
        MTLStencilDescriptor *fs = make_stencil_desc(front);
        MTLStencilDescriptor *bs = make_stencil_desc(back);
        if (!fs || !bs) return MSYS_MTL_ERR_INVALID_ARG;
        MTLDepthStencilDescriptor *dsd = [MTLDepthStencilDescriptor new];
        dsd.depthCompareFunction = pe.depthCmp;
        dsd.depthWriteEnabled = pe.depthWrite;
        dsd.frontFaceStencil = fs;
        dsd.backFaceStencil = bs;
        id<MTLDepthStencilState> dss = [g_dev newDepthStencilStateWithDescriptor:dsd];
        if (!dss) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        pe.dss = dss;
        pe.hasStencil = YES;
        pe.stencilRefFront = front->reference & 0xFFu;
        pe.stencilRefBack = back->reference & 0xFFu;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_set_depth_bias(float depth_bias, float slope_scale, float clamp) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    [g_enc setDepthBias:depth_bias slopeScale:slope_scale clamp:clamp];
    return MSYS_MTL_OK;
}

int32_t msys_mtl_clear_stencil_texture(uint64_t tex_id, uint32_t stencil) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *te = dict_get(g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te.usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        MTLRenderPassDescriptor *rpd = [MTLRenderPassDescriptor renderPassDescriptor];
        rpd.stencilAttachment.texture = te.tex;
        rpd.stencilAttachment.loadAction = MTLLoadActionClear;
        rpd.stencilAttachment.storeAction = MTLStoreActionStore;
        rpd.stencilAttachment.clearStencil = stencil & 0xFFu;
        id<MTLCommandBuffer> cb = ensure_cmd();
        if (!cb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        id<MTLRenderCommandEncoder> enc = [cb renderCommandEncoderWithDescriptor:rpd];
        [enc endEncoding];
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_clear_depth_texture(uint64_t tex_id, double depth) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *te = dict_get(g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te.usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        MTLRenderPassDescriptor *rpd = [MTLRenderPassDescriptor renderPassDescriptor];
        rpd.depthAttachment.texture = te.tex;
        rpd.depthAttachment.loadAction = MTLLoadActionClear;
        rpd.depthAttachment.storeAction = MTLStoreActionStore;
        rpd.depthAttachment.clearDepth = depth;
        id<MTLCommandBuffer> cb = ensure_cmd();
        id<MTLRenderCommandEncoder> enc = [cb renderCommandEncoderWithDescriptor:rpd];
        if (!enc) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        [enc endEncoding];
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_copy_texture_to_buffer(uint64_t tex_id, uint64_t buf_id, uint64_t buf_off, uint32_t mip, uint32_t x, uint32_t y, uint32_t w, uint32_t h) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *te = dict_get(g_texs, tex_id);
        MsysMtlBufEntry *be = dict_get(g_bufs, buf_id);
        if (!te || !be) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te.usage & MSYS_MTL_TEX_COPY_SRC) == 0 || (be.usage & MSYS_MTL_BUF_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        if (mip >= te.mips || w == 0 || h == 0) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint32_t mw = mip_dim(te.width, mip), mh = mip_dim(te.height, mip), bpp = 0;
        map_format(te.format, &bpp, NULL, NULL);
        if (x > mw || w > mw - x || y > mh || h > mh - y) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint64_t row = (uint64_t)w * bpp;
        uint64_t total = row * h;
        if (buf_off > be.size || total > be.size - buf_off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        id<MTLCommandBuffer> cb = ensure_cmd();
        id<MTLBlitCommandEncoder> blit = [cb blitCommandEncoder];
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        [blit copyFromTexture:te.tex sourceSlice:0 sourceLevel:mip sourceOrigin:MTLOriginMake(x, y, 0)
                   sourceSize:MTLSizeMake(w, h, 1)
                     toBuffer:be.buf destinationOffset:(NSUInteger)buf_off
        destinationBytesPerRow:(NSUInteger)row destinationBytesPerImage:(NSUInteger)total];
        [blit endEncoding];
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_copy_buffer_to_texture(uint64_t buf_id, uint64_t buf_off, uint32_t row_bytes, uint64_t tex_id, uint32_t mip, uint32_t layer, uint32_t x, uint32_t y, uint32_t w, uint32_t h) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlBufEntry *be = dict_get(g_bufs, buf_id);
        MsysMtlTexEntry *te = dict_get(g_texs, tex_id);
        if (!be || !te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((be.usage & MSYS_MTL_BUF_COPY_SRC) == 0 || (te.usage & MSYS_MTL_TEX_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        if (mip >= te.mips || layer >= te.layers || w == 0 || h == 0) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint32_t mw = mip_dim(te.width, mip), mh = mip_dim(te.height, mip), bpp = 0;
        map_format(te.format, &bpp, NULL, NULL);
        if (x > mw || w > mw - x || y > mh || h > mh - y) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint64_t row = row_bytes > 0 ? (uint64_t)row_bytes : (uint64_t)w * bpp;
        uint64_t total = row * h;
        uint64_t need = (uint64_t)(h - 1u) * row + (uint64_t)w * bpp;
        if (buf_off > be.size || need > be.size - buf_off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        id<MTLCommandBuffer> cb = ensure_cmd();
        id<MTLBlitCommandEncoder> blit = [cb blitCommandEncoder];
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        [blit copyFromBuffer:be.buf sourceOffset:(NSUInteger)buf_off sourceBytesPerRow:(NSUInteger)row sourceBytesPerImage:(NSUInteger)total
                  sourceSize:MTLSizeMake(w, h, 1)
                   toTexture:te.tex destinationSlice:layer destinationLevel:mip destinationOrigin:MTLOriginMake(x, y, 0)];
        [blit endEncoding];
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_copy_texture_to_texture(uint64_t src_id, uint64_t dst_id, uint32_t mip, uint32_t sx, uint32_t sy, uint32_t dx, uint32_t dy, uint32_t w, uint32_t h) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *se = dict_get(g_texs, src_id);
        MsysMtlTexEntry *de = dict_get(g_texs, dst_id);
        if (!se || !de) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((se.usage & MSYS_MTL_TEX_COPY_SRC) == 0 || (de.usage & MSYS_MTL_TEX_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        if (mip >= se.mips || mip >= de.mips || w == 0 || h == 0) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        id<MTLCommandBuffer> cb = ensure_cmd();
        id<MTLBlitCommandEncoder> blit = [cb blitCommandEncoder];
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        [blit copyFromTexture:se.tex sourceSlice:0 sourceLevel:mip sourceOrigin:MTLOriginMake(sx, sy, 0)
                   sourceSize:MTLSizeMake(w, h, 1)
                    toTexture:de.tex destinationSlice:0 destinationLevel:mip destinationOrigin:MTLOriginMake(dx, dy, 0)];
        [blit endEncoding];
        return MSYS_MTL_OK;
    }
}
