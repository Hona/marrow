// Native macOS Metal 3 backend shim for Marrow (Renderpearl / rhi.GpuDispatch).
// Bypasses OpenGL 4.1 and MoltenVK. Requires ARC (-fobjc-arc).

#import <Foundation/Foundation.h>
#import <Metal/Metal.h>
#import <QuartzCore/CAMetalLayer.h>
#include <objc/runtime.h>
#include <os/lock.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "metal_dispatch.h"

// ---------------------------------------------------------------------------
// Two-level generational C slot table (lock-free, zero-boxing, zero-ARC reads)
// ---------------------------------------------------------------------------
// Handle encoding: ((uint64_t)gen << 32) | idx, with idx >= 1 and gen >= 1.
// Chunks are never reallocated or freed until msys_mtl_shutdown(), so readers
// on the render thread (or worker threads) never observe a freed chunk array.

#define MSYS_SLOT_CHUNK_SHIFT 10u
#define MSYS_SLOT_CHUNK_SIZE  (1u << MSYS_SLOT_CHUNK_SHIFT)
#define MSYS_SLOT_CHUNK_MASK  (MSYS_SLOT_CHUNK_SIZE - 1u)
#define MSYS_SLOT_MAX_CHUNKS  1024u
#define MSYS_SLOT_MAX_INDEX   (MSYS_SLOT_MAX_CHUNKS * MSYS_SLOT_CHUNK_SIZE)

typedef struct MsysSlot {
    void * _Atomic ptr;
    _Atomic uint32_t gen;
    uint32_t next_free;
} MsysSlot;

typedef struct MsysSlotTable {
    MsysSlot * _Atomic chunks[MSYS_SLOT_MAX_CHUNKS];
    uint32_t next_idx;
    uint32_t free_head;
    uint32_t count;
} MsysSlotTable;

typedef void (*MsysDtorFn)(void *);

// ---------------------------------------------------------------------------
// Plain-C resource entries (no ObjC property getter / ARC churn on hot paths)
// ---------------------------------------------------------------------------

#define MSYS_TB_CACHE_SLOTS 16u

typedef struct MsysTbCacheSlot {
    uint64_t off;
    uint64_t len;
    uint32_t fmt;
    uint32_t stamp;
    void *tex; // CFBridgingRetain(id<MTLTexture>)
} MsysTbCacheSlot;

typedef struct MsysMtlBufEntry {
    void *buf;      // CFBridgingRetain(id<MTLBuffer>)
    void *contents; // cached [buf contents]
    uint32_t usage;
    uint32_t tb_clock;
    uint64_t size;
    uint64_t alloc_size;
    MsysTbCacheSlot tb[MSYS_TB_CACHE_SLOTS];
} MsysMtlBufEntry;

typedef struct MsysMtlTexEntry {
    void *tex;          // CFBridgingRetain(id<MTLTexture>)
    uint64_t parent_id; // owning texture handle for views; 0 for root textures
    uint32_t usage;
    uint32_t format;    // MsysMtlFormat
    uint32_t width;
    uint32_t height;
    uint32_t layers;
    uint32_t mips;
    uint32_t base_mip;
    MTLPixelFormat mtl_fmt;
} MsysMtlTexEntry;

typedef struct MsysMtlPipeEntry {
    void *pso; // CFBridgingRetain(id<MTLRenderPipelineState>)
    void *dss; // CFBridgingRetain(id<MTLDepthStencilState>)
    MTLCompareFunction depth_cmp;
    MTLPrimitiveType prim;
    MTLTriangleFillMode fill;
    MTLCullMode cull;
    uint32_t push_const_bytes;
    uint32_t stencil_ref_front;
    uint32_t stencil_ref_back;
    uint32_t vs_buf_mask;
    uint32_t fs_buf_mask;
    uint32_t vs_tex_mask;
    uint32_t fs_tex_mask;
    uint32_t vs_samp_mask;
    uint32_t fs_samp_mask;
    uint8_t depth_write;
    uint8_t has_stencil;
    uint8_t is_fan;
} MsysMtlPipeEntry;

// ---------------------------------------------------------------------------
// Deferred destruction, in-flight command buffers, and deferred clears
// ---------------------------------------------------------------------------

typedef struct MsysDeferredItem {
    uint64_t after_submit;
    void *ptr;
    MsysDtorFn dtor;
} MsysDeferredItem;

#define MSYS_INFLIGHT_RING 64u

typedef struct MsysInFlightCb {
    uint64_t submit_idx;
    void *cb; // CFBridgingRetain(id<MTLCommandBuffer>)
} MsysInFlightCb;

#define MSYS_MAX_PENDING_CLEARS 16u

typedef struct MsysPendingClear {
    uint64_t tex_id;
    uint8_t has_color;
    uint8_t has_depth;
    uint8_t has_stencil;
    uint8_t pad;
    float rgba[4];
    double depth;
    uint32_t stencil;
} MsysPendingClear;

// ---------------------------------------------------------------------------
// Per-render-encoder shadow state (dedup + set*BufferOffset + stage masking)
// ---------------------------------------------------------------------------

#define MSYS_MAX_SHADOW_TEX 32u

typedef struct MsysEncState {
    void *pso;
    void *dss;
    MTLTriangleFillMode fill;
    MTLCullMode cull;
    MTLWinding winding;
    uint32_t sref_f;
    uint32_t sref_b;
    float bias_c;
    float bias_s;
    float bias_clamp;
    uint8_t has_fill;
    uint8_t has_cull;
    uint8_t has_winding;
    uint8_t has_sref;
    uint8_t has_bias;
    uint8_t has_scissor;
    uint8_t has_vp;
    MTLScissorRect scissor;
    MTLViewport vp;

    // Desired uniform bindings (so pipeline switches bind newly-used stages).
    uint32_t want_ubo_vs_mask;
    uint32_t want_ubo_fs_mask;
    void *want_ubo_buf[MSYS_MTL_PUSH_CONST_SLOT];
    uint64_t want_ubo_off[MSYS_MTL_PUSH_CONST_SLOT];
    uint32_t want_tex_mask;
    void *want_tex[MSYS_MAX_SHADOW_TEX];
    uint32_t want_samp_mask;
    void *want_samp[MSYS_MAX_SHADOW_TEX];

    // Actually bound on g_enc.
    void *vs_buf[MSYS_MTL_PUSH_CONST_SLOT];
    uint64_t vs_buf_off[MSYS_MTL_PUSH_CONST_SLOT];
    void *fs_buf[MSYS_MTL_PUSH_CONST_SLOT];
    uint64_t fs_buf_off[MSYS_MTL_PUSH_CONST_SLOT];
    void *vs_tex[MSYS_MAX_SHADOW_TEX];
    void *fs_tex[MSYS_MAX_SHADOW_TEX];
    void *vs_samp[MSYS_MAX_SHADOW_TEX];
    void *fs_samp[MSYS_MAX_SHADOW_TEX];

    // Cached push constants for stage-masked replay on pipeline switch.
    uint8_t pc_data[MSYS_MTL_MAX_PUSH_CONST];
    uint32_t pc_len;
    uint32_t pc_seq;
    uint32_t vs_pc_seq;
    uint32_t fs_pc_seq;
} MsysEncState;

// Cached IMPs for tight multi-draw loops (refreshed if encoder class changes, e.g. MTL_DEBUG_LAYER).
typedef void (*MsysDrawIdxIndFn)(__unsafe_unretained id, SEL, MTLPrimitiveType, MTLIndexType,
                                 __unsafe_unretained id<MTLBuffer>, NSUInteger,
                                 __unsafe_unretained id<MTLBuffer>, NSUInteger);
typedef void (*MsysDrawIndFn)(__unsafe_unretained id, SEL, MTLPrimitiveType,
                              __unsafe_unretained id<MTLBuffer>, NSUInteger);
typedef void (*MsysDrawIdxFn)(__unsafe_unretained id, SEL, MTLPrimitiveType, NSUInteger, MTLIndexType,
                              __unsafe_unretained id<MTLBuffer>, NSUInteger, NSUInteger, NSInteger, NSUInteger);
typedef void (*MsysDrawFn)(__unsafe_unretained id, SEL, MTLPrimitiveType, NSUInteger, NSUInteger,
                           NSUInteger, NSUInteger);

// ---------------------------------------------------------------------------
// Global device & recording state
// ---------------------------------------------------------------------------

static id<MTLDevice> g_dev = nil;
static id<MTLCommandQueue> g_queue = nil;
static id<MTLBuffer> g_fan_ibo = nil;
static uint32_t g_fan_tris = 0;

static id<MTLCommandBuffer> g_cmd = nil;
static id<MTLRenderCommandEncoder> g_enc = nil;
static id<MTLBlitCommandEncoder> g_blit_enc = nil;
static id<MTLSharedEvent> g_event = nil;

static uint64_t g_cur_submit_idx = 1;
static uint64_t g_last_committed_idx = 0;
static uint64_t g_completed_cb_idx = 0;
static uint8_t g_cmd_active = 0;
static uint8_t g_cur_submit_needs_signal = 0;
static uint8_t g_cur_submit_has_deferred = 0;
static _Atomic uint64_t g_fault_submit_idx = 0;

static MsysInFlightCb g_inflight[MSYS_INFLIGHT_RING];
static MsysDeferredItem *g_deferred = NULL;
static size_t g_deferred_head = 0;
static size_t g_deferred_count = 0;
static size_t g_deferred_cap = 0;

static MsysPendingClear g_pending_clears[MSYS_MAX_PENDING_CLEARS];
static uint32_t g_pending_clear_count = 0;

static uint32_t g_pass_w = 0;
static uint32_t g_pass_h = 0;
static MTLScissorRect g_pass_area = { 0, 0, 0, 0 };
static MsysEncState g_es;
static MsysMtlPipeEntry *g_bound_pipe = NULL;
static void *g_bound_ibo = NULL; // unretained id<MTLBuffer>
static uint64_t g_bound_ibo_len = 0;
static MTLIndexType g_bound_index_type = MTLIndexTypeUInt32;

static Class g_enc_cls = Nil;
static SEL g_sel_draw_idx_ind = NULL;
static SEL g_sel_draw_ind = NULL;
static SEL g_sel_draw_idx = NULL;
static SEL g_sel_draw = NULL;
static MsysDrawIdxIndFn g_imp_draw_idx_ind = NULL;
static MsysDrawIndFn g_imp_draw_ind = NULL;
static MsysDrawIdxFn g_imp_draw_idx = NULL;
static MsysDrawFn g_imp_draw = NULL;

static id<MTLLibrary> g_clear_lib = nil;
static NSMutableDictionary<NSString *, id<MTLRenderPipelineState>> *g_clear_psos = nil;
static id<MTLDepthStencilState> g_clear_dss[4] = { nil, nil, nil, nil };
static id<MTLDepthStencilState> g_dss_cache[8][2];
static id<MTLRenderPipelineState> g_blit_pso = nil;
static MTLPixelFormat g_blit_pso_fmt = MTLPixelFormatInvalid;
static id<MTLSamplerState> g_blit_samp = nil;

static os_unfair_lock g_lock = OS_UNFAIR_LOCK_INIT;
static char g_last_err[512] = {0};

static int g_gpu_stats_on = -1;
static int g_gpu_stats_atexit = 0;
static uint64_t g_gpu_stats_n = 0;
static double g_gpu_stats_sum_ms = 0.0;
static double g_gpu_stats_min_ms = 1e30;
static double g_gpu_stats_max_ms = 0.0;

static uint64_t g_stat_blit_encs = 0;
static uint64_t g_stat_clear_encs = 0;
static uint64_t g_stat_clears_absorbed = 0;

static MsysSlotTable g_bufs;
static MsysSlotTable g_texs;
static MsysSlotTable g_views;
static MsysSlotTable g_samplers;
static MsysSlotTable g_libs;
static MsysSlotTable g_pipes;

// ---------------------------------------------------------------------------
// Error & GPU stats helpers
// ---------------------------------------------------------------------------

static void set_err_locked(const char *utf8) {
    if (!utf8) {
        g_last_err[0] = '\0';
        return;
    }
    size_t n = strlen(utf8);
    if (n >= sizeof(g_last_err)) n = sizeof(g_last_err) - 1;
    memcpy(g_last_err, utf8, n);
    g_last_err[n] = '\0';
}

static void set_err(NSString *msg) {
    const char *utf8 = msg ? [msg UTF8String] : NULL;
    os_unfair_lock_lock(&g_lock);
    set_err_locked(utf8);
    os_unfair_lock_unlock(&g_lock);
}

static void record_fault(uint64_t sub_idx, id<MTLCommandBuffer> cb) {
    NSString *msg = cb.error.localizedDescription ?: @"Metal command buffer GPU fault";
    const char *utf8 = [msg UTF8String];
    os_unfair_lock_lock(&g_lock);
    set_err_locked(utf8);
    uint64_t prev = atomic_load_explicit(&g_fault_submit_idx, memory_order_relaxed);
    if (prev == 0u || sub_idx < prev) {
        atomic_store_explicit(&g_fault_submit_idx, sub_idx, memory_order_release);
    }
    os_unfair_lock_unlock(&g_lock);
}

static void dump_gpu_stats(void) {
    os_unfair_lock_lock(&g_lock);
    int on = g_gpu_stats_on;
    uint64_t n = g_gpu_stats_n;
    double sum = g_gpu_stats_sum_ms;
    double mn = g_gpu_stats_min_ms;
    double mx = g_gpu_stats_max_ms;
    if (on == 1 && n > 0) {
        g_gpu_stats_n = 0;
        g_gpu_stats_sum_ms = 0.0;
        g_gpu_stats_min_ms = 1e30;
        g_gpu_stats_max_ms = 0.0;
    }
    os_unfair_lock_unlock(&g_lock);
    if (on == 1 && n > 0) {
        fprintf(stderr, "[marrow-metal] gpu_stats n=%llu avg_ms=%.3f min_ms=%.3f max_ms=%.3f\n",
                (unsigned long long)n, sum / (double)n, mn, mx);
        fflush(stderr);
    }
}

static void init_gpu_stats_flag(void) {
    os_unfair_lock_lock(&g_lock);
    if (g_gpu_stats_on < 0) {
        const char *ev = getenv("MARROW_MTL_GPU_STATS");
        g_gpu_stats_on = (ev && ev[0] == '1') ? 1 : 0;
        if (g_gpu_stats_on == 1 && !g_gpu_stats_atexit) {
            g_gpu_stats_atexit = 1;
            atexit(dump_gpu_stats);
        }
    }
    os_unfair_lock_unlock(&g_lock);
}

// ---------------------------------------------------------------------------
// Entry destructors & slot table operations
// ---------------------------------------------------------------------------

static void free_objc_ref(void *p) {
    if (p) (void)CFBridgingRelease((CFTypeRef)p);
}

static void free_buf_entry(void *p) {
    MsysMtlBufEntry *e = (MsysMtlBufEntry *)p;
    if (!e) return;
    if (e->tb_clock != 0u) {
        for (uint32_t i = 0; i < MSYS_TB_CACHE_SLOTS; i++) {
            if (e->tb[i].tex) {
                (void)CFBridgingRelease((CFTypeRef)e->tb[i].tex);
                e->tb[i].tex = NULL;
            }
        }
    }
    if (e->buf) (void)CFBridgingRelease((CFTypeRef)e->buf);
    free(e);
}

static void free_tex_entry(void *p) {
    MsysMtlTexEntry *e = (MsysMtlTexEntry *)p;
    if (!e) return;
    if (e->tex) (void)CFBridgingRelease((CFTypeRef)e->tex);
    free(e);
}

static void free_pipe_entry(void *p) {
    MsysMtlPipeEntry *e = (MsysMtlPipeEntry *)p;
    if (!e) return;
    if (e->pso) (void)CFBridgingRelease((CFTypeRef)e->pso);
    if (e->dss) (void)CFBridgingRelease((CFTypeRef)e->dss);
    free(e);
}

static void slot_table_init(MsysSlotTable *t) {
    for (uint32_t i = 0; i < MSYS_SLOT_MAX_CHUNKS; i++) {
        atomic_store_explicit(&t->chunks[i], NULL, memory_order_relaxed);
    }
    t->next_idx = 1u;
    t->free_head = 0u;
    t->count = 0u;
}

static void slot_table_destroy(MsysSlotTable *t, MsysDtorFn dtor) {
    for (uint32_t ci = 0; ci < MSYS_SLOT_MAX_CHUNKS; ci++) {
        MsysSlot *chunk = atomic_load_explicit(&t->chunks[ci], memory_order_relaxed);
        if (!chunk) continue;
        for (uint32_t si = 0; si < MSYS_SLOT_CHUNK_SIZE; si++) {
            void *p = atomic_load_explicit(&chunk[si].ptr, memory_order_relaxed);
            if (p && dtor) dtor(p);
        }
        free(chunk);
        atomic_store_explicit(&t->chunks[ci], NULL, memory_order_relaxed);
    }
    t->next_idx = 1u;
    t->free_head = 0u;
    t->count = 0u;
}

static uint64_t slot_put(MsysSlotTable *t, void *ptr) {
    if (!ptr) return 0u;
    os_unfair_lock_lock(&g_lock);
    uint32_t idx = 0u;
    MsysSlot *chunk = NULL;
    if (t->free_head != 0u) {
        idx = t->free_head;
        chunk = atomic_load_explicit(&t->chunks[idx >> MSYS_SLOT_CHUNK_SHIFT], memory_order_relaxed);
        t->free_head = chunk[idx & MSYS_SLOT_CHUNK_MASK].next_free;
    } else {
        if (t->next_idx >= MSYS_SLOT_MAX_INDEX) {
            os_unfair_lock_unlock(&g_lock);
            return 0u;
        }
        idx = t->next_idx;
        uint32_t ci = idx >> MSYS_SLOT_CHUNK_SHIFT;
        chunk = atomic_load_explicit(&t->chunks[ci], memory_order_relaxed);
        if (!chunk) {
            chunk = (MsysSlot *)calloc(MSYS_SLOT_CHUNK_SIZE, sizeof(MsysSlot));
            if (!chunk) {
                os_unfair_lock_unlock(&g_lock);
                return 0u;
            }
            atomic_store_explicit(&t->chunks[ci], chunk, memory_order_release);
        }
        t->next_idx = idx + 1u;
    }
    MsysSlot *sl = &chunk[idx & MSYS_SLOT_CHUNK_MASK];
    uint32_t gen = atomic_load_explicit(&sl->gen, memory_order_relaxed);
    if (gen == 0u) gen = 1u;
    sl->next_free = 0u;
    atomic_store_explicit(&sl->gen, gen, memory_order_relaxed);
    atomic_store_explicit(&sl->ptr, ptr, memory_order_release);
    t->count++;
    os_unfair_lock_unlock(&g_lock);
    return ((uint64_t)gen << 32) | (uint64_t)idx;
}

static inline void *slot_get(MsysSlotTable *t, uint64_t hid) {
    uint32_t idx = (uint32_t)hid;
    uint32_t gen = (uint32_t)(hid >> 32);
    if (idx == 0u || gen == 0u) return NULL;
    uint32_t ci = idx >> MSYS_SLOT_CHUNK_SHIFT;
    if (ci >= MSYS_SLOT_MAX_CHUNKS) return NULL;
    MsysSlot *chunk = atomic_load_explicit(&t->chunks[ci], memory_order_acquire);
    if (!chunk) return NULL;
    MsysSlot *sl = &chunk[idx & MSYS_SLOT_CHUNK_MASK];
    void *p = atomic_load_explicit(&sl->ptr, memory_order_acquire);
    if (!p) return NULL;
    if (atomic_load_explicit(&sl->gen, memory_order_acquire) != gen) return NULL;
    return p;
}

// Thread-safe retained lookup for cold cross-thread readers (e.g. compilePipeline).
static id slot_get_retained_objc(MsysSlotTable *t, uint64_t hid) {
    uint32_t idx = (uint32_t)hid;
    uint32_t gen = (uint32_t)(hid >> 32);
    if (idx == 0u || gen == 0u) return nil;
    uint32_t ci = idx >> MSYS_SLOT_CHUNK_SHIFT;
    if (ci >= MSYS_SLOT_MAX_CHUNKS) return nil;
    os_unfair_lock_lock(&g_lock);
    MsysSlot *chunk = atomic_load_explicit(&t->chunks[ci], memory_order_relaxed);
    id obj = nil;
    if (chunk) {
        MsysSlot *sl = &chunk[idx & MSYS_SLOT_CHUNK_MASK];
        void *p = atomic_load_explicit(&sl->ptr, memory_order_relaxed);
        if (p && atomic_load_explicit(&sl->gen, memory_order_relaxed) == gen) {
            obj = (__bridge id)p; // ARC retains while holding g_lock.
        }
    }
    os_unfair_lock_unlock(&g_lock);
    return obj;
}

static void *slot_take(MsysSlotTable *t, uint64_t hid) {
    uint32_t idx = (uint32_t)hid;
    uint32_t gen = (uint32_t)(hid >> 32);
    if (idx == 0u || gen == 0u) return NULL;
    uint32_t ci = idx >> MSYS_SLOT_CHUNK_SHIFT;
    if (ci >= MSYS_SLOT_MAX_CHUNKS) return NULL;
    os_unfair_lock_lock(&g_lock);
    MsysSlot *chunk = atomic_load_explicit(&t->chunks[ci], memory_order_relaxed);
    if (!chunk) {
        os_unfair_lock_unlock(&g_lock);
        return NULL;
    }
    MsysSlot *sl = &chunk[idx & MSYS_SLOT_CHUNK_MASK];
    void *p = atomic_load_explicit(&sl->ptr, memory_order_relaxed);
    if (!p || atomic_load_explicit(&sl->gen, memory_order_relaxed) != gen) {
        os_unfair_lock_unlock(&g_lock);
        return NULL;
    }
    uint32_t next_gen = gen + 1u;
    if (next_gen == 0u) next_gen = 1u;
    atomic_store_explicit(&sl->ptr, NULL, memory_order_release);
    atomic_store_explicit(&sl->gen, next_gen, memory_order_release);
    sl->next_free = t->free_head;
    t->free_head = idx;
    t->count--;
    os_unfair_lock_unlock(&g_lock);
    return p;
}

// ---------------------------------------------------------------------------
// Deferred destruction & in-flight command buffer reaping
// ---------------------------------------------------------------------------

static void defer_release(void *ptr, MsysDtorFn dtor) {
    if (!ptr || !dtor) return;
    os_unfair_lock_lock(&g_lock);
    uint64_t after = g_cmd_active ? g_cur_submit_idx : g_last_committed_idx;
    if (after <= g_completed_cb_idx) {
        os_unfair_lock_unlock(&g_lock);
        dtor(ptr);
        return;
    }
    if (g_cmd_active) g_cur_submit_has_deferred = 1u;
    if (g_deferred_count == g_deferred_cap) {
        size_t new_cap = g_deferred_cap < 64u ? 64u : g_deferred_cap * 2u;
        MsysDeferredItem *arr = (MsysDeferredItem *)malloc(new_cap * sizeof(MsysDeferredItem));
        if (!arr) {
            // Avoid leaking on OOM only if safe; keep old array intact.
            os_unfair_lock_unlock(&g_lock);
            return;
        }
        for (size_t i = 0; i < g_deferred_count; i++) {
            arr[i] = g_deferred[(g_deferred_head + i) % g_deferred_cap];
        }
        free(g_deferred);
        g_deferred = arr;
        g_deferred_head = 0;
        g_deferred_cap = new_cap;
    }
    size_t tail = (g_deferred_head + g_deferred_count) % g_deferred_cap;
    g_deferred[tail].after_submit = after;
    g_deferred[tail].ptr = ptr;
    g_deferred[tail].dtor = dtor;
    g_deferred_count++;
    os_unfair_lock_unlock(&g_lock);
}

static void reap_inflight_and_deferred(int force_all) {
    void *done_cbs[MSYS_INFLIGHT_RING];
    uint64_t done_cb_idx[MSYS_INFLIGHT_RING];
    uint32_t done_cb_n = 0u;
    uint64_t sig = g_event ? (uint64_t)g_event.signaledValue : 0u;

    os_unfair_lock_lock(&g_lock);
    while (g_completed_cb_idx < g_last_committed_idx) {
        uint64_t next = g_completed_cb_idx + 1u;
        MsysInFlightCb *slot = &g_inflight[next % MSYS_INFLIGHT_RING];
        if (slot->submit_idx != next || !slot->cb) {
            if (force_all || sig >= next) {
                g_completed_cb_idx = next;
                continue;
            }
            break;
        }
        __unsafe_unretained id<MTLCommandBuffer> cb =
            (__bridge __unsafe_unretained id<MTLCommandBuffer>)slot->cb;
        MTLCommandBufferStatus st = cb.status;
        if (force_all || st == MTLCommandBufferStatusCompleted || st == MTLCommandBufferStatusError) {
            done_cbs[done_cb_n] = slot->cb;
            done_cb_idx[done_cb_n] = next;
            done_cb_n++;
            slot->cb = NULL;
            slot->submit_idx = 0u;
            g_completed_cb_idx = next;
            if (done_cb_n == MSYS_INFLIGHT_RING) break;
        } else {
            break;
        }
    }
    uint64_t completed = g_completed_cb_idx;
    os_unfair_lock_unlock(&g_lock);

    for (uint32_t i = 0; i < done_cb_n; i++) {
        id<MTLCommandBuffer> cb = CFBridgingRelease((CFTypeRef)done_cbs[i]);
        if (cb.status == MTLCommandBufferStatusError) {
            record_fault(done_cb_idx[i], cb);
        }
    }

    // Drain deferred-destroy items in batches outside g_lock.
    MsysDeferredItem batch[64];
    for (;;) {
        size_t bn = 0;
        os_unfair_lock_lock(&g_lock);
        while (bn < 64u && g_deferred_count > 0u) {
            MsysDeferredItem *it = &g_deferred[g_deferred_head];
            if (!force_all && it->after_submit > completed) break;
            batch[bn++] = *it;
            g_deferred_head = (g_deferred_head + 1u) % g_deferred_cap;
            g_deferred_count--;
        }
        if (g_deferred_count == 0u) g_deferred_head = 0u;
        os_unfair_lock_unlock(&g_lock);
        if (bn == 0u) break;
        for (size_t i = 0; i < bn; i++) {
            batch[i].dtor(batch[i].ptr);
        }
    }
}

// ---------------------------------------------------------------------------
// Command buffer & coalesced blit encoder helpers
// ---------------------------------------------------------------------------

static id<MTLCommandBuffer> ensure_cmd(void) {
    if (!g_cmd && g_queue) {
        // Safe because every resource referenced by g_cmd stays alive via g_deferred
        // until its command buffer reaches MTLCommandBufferStatusCompleted (or Error).
        g_cmd = [g_queue commandBufferWithUnretainedReferences];
        if (g_cmd) {
            os_unfair_lock_lock(&g_lock);
            g_cmd_active = 1u;
            os_unfair_lock_unlock(&g_lock);
        }
    }
    return g_cmd;
}

static inline id<MTLBlitCommandEncoder> ensure_blit_enc(void) {
    if (!g_blit_enc) {
        id<MTLCommandBuffer> cb = ensure_cmd();
        if (!cb) return nil;
        g_blit_enc = [cb blitCommandEncoder];
        if (g_blit_enc) g_stat_blit_encs++;
    }
    return g_blit_enc;
}

static inline void end_blit_enc(void) {
    if (g_blit_enc) {
        [g_blit_enc endEncoding];
        g_blit_enc = nil;
    }
}

// ---------------------------------------------------------------------------
// Format & enum mapping
// ---------------------------------------------------------------------------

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
        case MSYS_MTL_FMT_R8_SNORM:          pf = MTLPixelFormatR8Snorm; bpp = 1; break;
        case MSYS_MTL_FMT_RG8_SNORM:         pf = MTLPixelFormatRG8Snorm; bpp = 2; break;
        case MSYS_MTL_FMT_RGBA8_SNORM:       pf = MTLPixelFormatRGBA8Snorm; bpp = 4; break;
        case MSYS_MTL_FMT_R16_UNORM:         pf = MTLPixelFormatR16Unorm; bpp = 2; break;
        case MSYS_MTL_FMT_R16_SNORM:         pf = MTLPixelFormatR16Snorm; bpp = 2; break;
        case MSYS_MTL_FMT_RG16_UNORM:        pf = MTLPixelFormatRG16Unorm; bpp = 4; break;
        case MSYS_MTL_FMT_RG16_SNORM:        pf = MTLPixelFormatRG16Snorm; bpp = 4; break;
        case MSYS_MTL_FMT_RGBA16_UNORM:      pf = MTLPixelFormatRGBA16Unorm; bpp = 8; break;
        case MSYS_MTL_FMT_RGBA16_SNORM:      pf = MTLPixelFormatRGBA16Snorm; bpp = 8; break;
        case MSYS_MTL_FMT_RG8_UINT:          pf = MTLPixelFormatRG8Uint; bpp = 2; break;
        case MSYS_MTL_FMT_RG8_SINT:          pf = MTLPixelFormatRG8Sint; bpp = 2; break;
        case MSYS_MTL_FMT_RGB10A2_UINT:      pf = MTLPixelFormatRGB10A2Uint; bpp = 4; break;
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

// ---------------------------------------------------------------------------
// Deferred clear table (single-mip textures, mip 0 / slice 0)
// ---------------------------------------------------------------------------

static int32_t find_pending_clear(uint64_t tex_id) {
    for (uint32_t i = 0; i < g_pending_clear_count; i++) {
        if (g_pending_clears[i].tex_id == tex_id) return (int32_t)i;
    }
    return -1;
}

static void remove_pending_clear_at(uint32_t idx) {
    if (idx >= g_pending_clear_count) return;
    g_pending_clear_count--;
    if (idx < g_pending_clear_count) {
        g_pending_clears[idx] = g_pending_clears[g_pending_clear_count];
    }
}

static void drop_pending_clear(uint64_t tex_id) {
    int32_t idx = find_pending_clear(tex_id);
    if (idx >= 0) remove_pending_clear_at((uint32_t)idx);
}

static int32_t flush_pending_clear_one(uint64_t tex_id) {
    int32_t idx = find_pending_clear(tex_id);
    if (idx < 0) return MSYS_MTL_OK;
    MsysPendingClear pc = g_pending_clears[idx];
    remove_pending_clear_at((uint32_t)idx);
    MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, pc.tex_id);
    if (!te) return MSYS_MTL_OK;
    __unsafe_unretained id<MTLTexture> tex = (__bridge __unsafe_unretained id<MTLTexture>)te->tex;
    end_blit_enc();
    MTLRenderPassDescriptor *rpd = [MTLRenderPassDescriptor renderPassDescriptor];
    if (pc.has_color) {
        rpd.colorAttachments[0].texture = tex;
        rpd.colorAttachments[0].level = 0;
        rpd.colorAttachments[0].slice = 0;
        rpd.colorAttachments[0].loadAction = MTLLoadActionClear;
        rpd.colorAttachments[0].storeAction = MTLStoreActionStore;
        rpd.colorAttachments[0].clearColor = MTLClearColorMake(pc.rgba[0], pc.rgba[1], pc.rgba[2], pc.rgba[3]);
    }
    if (pc.has_depth) {
        rpd.depthAttachment.texture = tex;
        rpd.depthAttachment.level = 0;
        rpd.depthAttachment.slice = 0;
        rpd.depthAttachment.loadAction = MTLLoadActionClear;
        rpd.depthAttachment.storeAction = MTLStoreActionStore;
        rpd.depthAttachment.clearDepth = pc.depth;
    }
    if (pc.has_stencil) {
        rpd.stencilAttachment.texture = tex;
        rpd.stencilAttachment.level = 0;
        rpd.stencilAttachment.slice = 0;
        rpd.stencilAttachment.loadAction = MTLLoadActionClear;
        rpd.stencilAttachment.storeAction = MTLStoreActionStore;
        rpd.stencilAttachment.clearStencil = pc.stencil & 0xFFu;
    }
    id<MTLCommandBuffer> cb = ensure_cmd();
    if (!cb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
    id<MTLRenderCommandEncoder> enc = [cb renderCommandEncoderWithDescriptor:rpd];
    if (!enc) return MSYS_MTL_ERR_OUT_OF_MEMORY;
    [enc endEncoding];
    g_stat_clear_encs++;
    return MSYS_MTL_OK;
}

// Flushes pending clears, combining matching-dimension color (up to 8 MRT / 32 B/px)
// and depth/stencil clears into a single MTLRenderCommandEncoder.
static int32_t flush_pending_clears(int only_sampleable) {
    if (g_pending_clear_count == 0u) return MSYS_MTL_OK;
    for (;;) {
        // Find first eligible entry.
        uint32_t seed = UINT32_MAX;
        uint32_t bw = 0u, bh = 0u;
        for (uint32_t i = 0; i < g_pending_clear_count; ) {
            MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, g_pending_clears[i].tex_id);
            if (!te) {
                remove_pending_clear_at(i);
                continue;
            }
            if (!only_sampleable || (te->usage & MSYS_MTL_TEX_BINDING) != 0u) {
                seed = i;
                bw = te->width;
                bh = te->height;
                break;
            }
            i++;
        }
        if (seed == UINT32_MAX) break;

        MTLRenderPassDescriptor *rpd = [MTLRenderPassDescriptor renderPassDescriptor];
        uint32_t color_n = 0u;
        uint32_t color_bpp_sum = 0u;
        int has_ds = 0;

        for (uint32_t i = seed; i < g_pending_clear_count; ) {
            MsysPendingClear *pc = &g_pending_clears[i];
            MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, pc->tex_id);
            if (!te) {
                remove_pending_clear_at(i);
                continue;
            }
            if (only_sampleable && (te->usage & MSYS_MTL_TEX_BINDING) == 0u) { i++; continue; }
            if (te->width != bw || te->height != bh) { i++; continue; }

            __unsafe_unretained id<MTLTexture> tex = (__bridge __unsafe_unretained id<MTLTexture>)te->tex;
            if (pc->has_color) {
                uint32_t bpp = 0u;
                map_format(te->format, &bpp, NULL, NULL);
                if (color_n < MSYS_MTL_MAX_COLOR_ATTS && (color_n == 0u || color_bpp_sum + bpp <= 32u)) {
                    rpd.colorAttachments[color_n].texture = tex;
                    rpd.colorAttachments[color_n].level = 0;
                    rpd.colorAttachments[color_n].slice = 0;
                    rpd.colorAttachments[color_n].loadAction = MTLLoadActionClear;
                    rpd.colorAttachments[color_n].storeAction = MTLStoreActionStore;
                    rpd.colorAttachments[color_n].clearColor =
                        MTLClearColorMake(pc->rgba[0], pc->rgba[1], pc->rgba[2], pc->rgba[3]);
                    color_n++;
                    color_bpp_sum += bpp;
                    pc->has_color = 0u;
                }
            }
            if ((pc->has_depth || pc->has_stencil) && !has_ds) {
                if (pc->has_depth) {
                    rpd.depthAttachment.texture = tex;
                    rpd.depthAttachment.level = 0;
                    rpd.depthAttachment.slice = 0;
                    rpd.depthAttachment.loadAction = MTLLoadActionClear;
                    rpd.depthAttachment.storeAction = MTLStoreActionStore;
                    rpd.depthAttachment.clearDepth = pc->depth;
                    pc->has_depth = 0u;
                }
                if (pc->has_stencil) {
                    rpd.stencilAttachment.texture = tex;
                    rpd.stencilAttachment.level = 0;
                    rpd.stencilAttachment.slice = 0;
                    rpd.stencilAttachment.loadAction = MTLLoadActionClear;
                    rpd.stencilAttachment.storeAction = MTLStoreActionStore;
                    rpd.stencilAttachment.clearStencil = pc->stencil & 0xFFu;
                    pc->has_stencil = 0u;
                }
                has_ds = 1;
            }
            if (!pc->has_color && !pc->has_depth && !pc->has_stencil) {
                remove_pending_clear_at(i);
            } else {
                i++;
            }
        }

        if (color_n > 0u || has_ds) {
            end_blit_enc();
            id<MTLCommandBuffer> cb = ensure_cmd();
            if (!cb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
            id<MTLRenderCommandEncoder> enc = [cb renderCommandEncoderWithDescriptor:rpd];
            if (!enc) return MSYS_MTL_ERR_OUT_OF_MEMORY;
            [enc endEncoding];
            g_stat_clear_encs++;
        }
    }
    return MSYS_MTL_OK;
}

static MsysPendingClear *get_or_add_pending_clear(uint64_t tex_id, int32_t *out_rc) {
    *out_rc = MSYS_MTL_OK;
    int32_t idx = find_pending_clear(tex_id);
    if (idx >= 0) return &g_pending_clears[idx];
    if (g_pending_clear_count >= MSYS_MAX_PENDING_CLEARS) {
        int32_t frc = flush_pending_clears(0);
        if (frc != MSYS_MTL_OK) { *out_rc = frc; return NULL; }
    }
    MsysPendingClear *pc = &g_pending_clears[g_pending_clear_count++];
    memset(pc, 0, sizeof(*pc));
    pc->tex_id = tex_id;
    return pc;
}

static int32_t emit_clear_all_mips(MsysMtlTexEntry *te, int do_color, const float *rgba,
                                   int do_depth, double depth, int do_stencil, uint32_t stencil) {
    end_blit_enc();
    id<MTLCommandBuffer> cb = ensure_cmd();
    if (!cb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
    __unsafe_unretained id<MTLTexture> tex = (__bridge __unsafe_unretained id<MTLTexture>)te->tex;
    for (uint32_t m = 0; m < te->mips; m++) {
        MTLRenderPassDescriptor *rpd = [MTLRenderPassDescriptor renderPassDescriptor];
        if (do_color) {
            rpd.colorAttachments[0].texture = tex;
            rpd.colorAttachments[0].level = m;
            rpd.colorAttachments[0].slice = 0;
            rpd.colorAttachments[0].loadAction = MTLLoadActionClear;
            rpd.colorAttachments[0].storeAction = MTLStoreActionStore;
            rpd.colorAttachments[0].clearColor = MTLClearColorMake(rgba[0], rgba[1], rgba[2], rgba[3]);
        }
        if (do_depth) {
            rpd.depthAttachment.texture = tex;
            rpd.depthAttachment.level = m;
            rpd.depthAttachment.slice = 0;
            rpd.depthAttachment.loadAction = MTLLoadActionClear;
            rpd.depthAttachment.storeAction = MTLStoreActionStore;
            rpd.depthAttachment.clearDepth = depth;
        }
        if (do_stencil) {
            rpd.stencilAttachment.texture = tex;
            rpd.stencilAttachment.level = m;
            rpd.stencilAttachment.slice = 0;
            rpd.stencilAttachment.loadAction = MTLLoadActionClear;
            rpd.stencilAttachment.storeAction = MTLStoreActionStore;
            rpd.stencilAttachment.clearStencil = stencil & 0xFFu;
        }
        id<MTLRenderCommandEncoder> enc = [cb renderCommandEncoderWithDescriptor:rpd];
        if (!enc) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        [enc endEncoding];
        g_stat_clear_encs++;
    }
    return MSYS_MTL_OK;
}

// ---------------------------------------------------------------------------
// Encoder shadow-state & IMP cache helpers
// ---------------------------------------------------------------------------

static inline void reset_enc_state(void) {
    memset(&g_es, 0, sizeof(g_es));
    g_bound_pipe = NULL;
    g_bound_ibo = NULL;
    g_bound_ibo_len = 0u;
}

static void refresh_enc_imps(__unsafe_unretained id<MTLRenderCommandEncoder> enc) {
    Class cls = object_getClass(enc);
    if (cls == g_enc_cls) return;
    g_enc_cls = cls;
    g_sel_draw_idx_ind = @selector(drawIndexedPrimitives:indexType:indexBuffer:indexBufferOffset:indirectBuffer:indirectBufferOffset:);
    g_sel_draw_ind = @selector(drawPrimitives:indirectBuffer:indirectBufferOffset:);
    g_sel_draw_idx = @selector(drawIndexedPrimitives:indexCount:indexType:indexBuffer:indexBufferOffset:instanceCount:baseVertex:baseInstance:);
    g_sel_draw = @selector(drawPrimitives:vertexStart:vertexCount:instanceCount:baseInstance:);
    g_imp_draw_idx_ind = (MsysDrawIdxIndFn)class_getMethodImplementation(cls, g_sel_draw_idx_ind);
    g_imp_draw_ind = (MsysDrawIndFn)class_getMethodImplementation(cls, g_sel_draw_ind);
    g_imp_draw_idx = (MsysDrawIdxFn)class_getMethodImplementation(cls, g_sel_draw_idx);
    g_imp_draw = (MsysDrawFn)class_getMethodImplementation(cls, g_sel_draw);
}

static inline void bind_vs_buf(uint32_t slot, void *buf_ptr, uint64_t off) {
    if (g_es.vs_buf[slot] == buf_ptr) {
        if (buf_ptr != NULL && g_es.vs_buf_off[slot] != off) {
            [g_enc setVertexBufferOffset:(NSUInteger)off atIndex:slot];
            g_es.vs_buf_off[slot] = off;
        }
        return;
    }
    __unsafe_unretained id<MTLBuffer> b = (__bridge __unsafe_unretained id<MTLBuffer>)buf_ptr;
    [g_enc setVertexBuffer:b offset:(NSUInteger)off atIndex:slot];
    g_es.vs_buf[slot] = buf_ptr;
    g_es.vs_buf_off[slot] = off;
}

static inline void bind_fs_buf(uint32_t slot, void *buf_ptr, uint64_t off) {
    if (g_es.fs_buf[slot] == buf_ptr) {
        if (g_es.fs_buf_off[slot] != off) {
            [g_enc setFragmentBufferOffset:(NSUInteger)off atIndex:slot];
            g_es.fs_buf_off[slot] = off;
        }
        return;
    }
    __unsafe_unretained id<MTLBuffer> b = (__bridge __unsafe_unretained id<MTLBuffer>)buf_ptr;
    [g_enc setFragmentBuffer:b offset:(NSUInteger)off atIndex:slot];
    g_es.fs_buf[slot] = buf_ptr;
    g_es.fs_buf_off[slot] = off;
}

static inline void bind_vs_tex(uint32_t slot, void *tex_ptr) {
    if (g_es.vs_tex[slot] == tex_ptr) return;
    __unsafe_unretained id<MTLTexture> t = (__bridge __unsafe_unretained id<MTLTexture>)tex_ptr;
    [g_enc setVertexTexture:t atIndex:slot];
    g_es.vs_tex[slot] = tex_ptr;
}

static inline void bind_fs_tex(uint32_t slot, void *tex_ptr) {
    if (g_es.fs_tex[slot] == tex_ptr) return;
    __unsafe_unretained id<MTLTexture> t = (__bridge __unsafe_unretained id<MTLTexture>)tex_ptr;
    [g_enc setFragmentTexture:t atIndex:slot];
    g_es.fs_tex[slot] = tex_ptr;
}

static inline void bind_vs_samp(uint32_t slot, void *samp_ptr) {
    if (g_es.vs_samp[slot] == samp_ptr) return;
    __unsafe_unretained id<MTLSamplerState> s = (__bridge __unsafe_unretained id<MTLSamplerState>)samp_ptr;
    [g_enc setVertexSamplerState:s atIndex:slot];
    g_es.vs_samp[slot] = samp_ptr;
}

static inline void bind_fs_samp(uint32_t slot, void *samp_ptr) {
    if (g_es.fs_samp[slot] == samp_ptr) return;
    __unsafe_unretained id<MTLSamplerState> s = (__bridge __unsafe_unretained id<MTLSamplerState>)samp_ptr;
    [g_enc setFragmentSamplerState:s atIndex:slot];
    g_es.fs_samp[slot] = samp_ptr;
}

// ---------------------------------------------------------------------------
// Device lifecycle and queries
// ---------------------------------------------------------------------------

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
        g_cur_submit_idx = 1u;
        g_last_committed_idx = 0u;
        g_completed_cb_idx = 0u;
        g_cmd_active = 0u;
        g_cur_submit_needs_signal = 0u;
        g_cur_submit_has_deferred = 0u;
        atomic_store_explicit(&g_fault_submit_idx, 0u, memory_order_relaxed);
        memset(g_inflight, 0, sizeof(g_inflight));
        g_pending_clear_count = 0u;
        g_stat_blit_encs = 0u;
        g_stat_clear_encs = 0u;
        g_stat_clears_absorbed = 0u;
        reset_enc_state();
        slot_table_init(&g_bufs);
        slot_table_init(&g_texs);
        slot_table_init(&g_views);
        slot_table_init(&g_samplers);
        slot_table_init(&g_libs);
        slot_table_init(&g_pipes);
        init_gpu_stats_flag();
        set_err(nil);
        return MSYS_MTL_OK;
    }
}

void msys_mtl_shutdown(void) {
    @autoreleasepool {
        if (g_enc) { [g_enc endEncoding]; g_enc = nil; }
        end_blit_enc();
        g_cmd = nil;
        g_pending_clear_count = 0u;
        reset_enc_state();

        // Wait for all committed command buffers before releasing unretained resources.
        for (uint32_t i = 0; i < MSYS_INFLIGHT_RING; i++) {
            id<MTLCommandBuffer> cb = nil;
            os_unfair_lock_lock(&g_lock);
            if (g_inflight[i].cb) {
                cb = (__bridge id<MTLCommandBuffer>)g_inflight[i].cb;
            }
            os_unfair_lock_unlock(&g_lock);
            if (cb && cb.status >= MTLCommandBufferStatusCommitted && cb.status < MTLCommandBufferStatusCompleted) {
                [cb waitUntilCompleted];
            }
        }
        reap_inflight_and_deferred(1);
        os_unfair_lock_lock(&g_lock);
        free(g_deferred);
        g_deferred = NULL;
        g_deferred_head = 0;
        g_deferred_count = 0;
        g_deferred_cap = 0;
        g_cmd_active = 0u;
        g_cur_submit_needs_signal = 0u;
        g_cur_submit_has_deferred = 0u;
        os_unfair_lock_unlock(&g_lock);

        dump_gpu_stats();
        g_fan_ibo = nil;
        g_fan_tris = 0;
        g_blit_pso = nil;
        g_blit_pso_fmt = MTLPixelFormatInvalid;
        g_blit_samp = nil;
        g_clear_psos = nil;
        g_clear_lib = nil;
        for (int i = 0; i < 4; i++) g_clear_dss[i] = nil;
        for (int c = 0; c < 8; c++) {
            g_dss_cache[c][0] = nil;
            g_dss_cache[c][1] = nil;
        }
        g_enc_cls = Nil;
        g_imp_draw_idx_ind = NULL;
        g_imp_draw_ind = NULL;
        g_imp_draw_idx = NULL;
        g_imp_draw = NULL;

        slot_table_destroy(&g_pipes, free_pipe_entry);
        slot_table_destroy(&g_libs, free_objc_ref);
        slot_table_destroy(&g_samplers, free_objc_ref);
        slot_table_destroy(&g_views, free_tex_entry);
        slot_table_destroy(&g_texs, free_tex_entry);
        slot_table_destroy(&g_bufs, free_buf_entry);

        g_event = nil;
        g_queue = nil;
        g_dev = nil;
        g_pass_w = g_pass_h = 0;
        g_pass_area = (MTLScissorRect){ 0, 0, 0, 0 };
    }
}

int32_t msys_mtl_ready(void) { return g_dev != nil ? 1 : 0; }

int32_t msys_mtl_device_name(char *out, uint64_t cap) {
    @autoreleasepool {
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
}

uint32_t msys_mtl_features_mask(void) {
    if (!g_dev) return 0u;
    uint32_t m = MSYS_MTL_FEAT_WIREFRAME
               | MSYS_MTL_FEAT_DRAW_PARAMS
               | MSYS_MTL_FEAT_MULTI_DRAW_DIRECT
               | MSYS_MTL_FEAT_MULTI_DRAW_INDIRECT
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
    uint64_t total = (uint64_t)g_bufs.count + (uint64_t)g_texs.count + (uint64_t)g_views.count
                   + (uint64_t)g_samplers.count + (uint64_t)g_libs.count + (uint64_t)g_pipes.count;
    os_unfair_lock_unlock(&g_lock);
    return total;
}

int32_t msys_mtl_memory_info(uint64_t *out_budget, uint64_t *out_used, uint32_t *out_flags) {
    if (out_budget) *out_budget = 0u;
    if (out_used) *out_used = 0u;
    if (out_flags) *out_flags = 0u;
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    uint64_t mem_budget = (uint64_t)g_dev.recommendedMaxWorkingSetSize;
    uint64_t mem_used = (uint64_t)g_dev.currentAllocatedSize;
    uint32_t mem_flags = 0u;
    if (mem_budget > 0u) mem_flags |= 1u; // GPU_MEM_FLAG_OS_BUDGET
    if (g_dev.hasUnifiedMemory) mem_flags |= 2u; // GPU_MEM_FLAG_UNIFIED
    if (out_budget) *out_budget = mem_budget;
    if (out_used) *out_used = mem_used;
    if (out_flags) *out_flags = mem_flags;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_last_error(char *out, uint64_t cap) {
    os_unfair_lock_lock(&g_lock);
    size_t n = strlen(g_last_err);
    if (out && cap > 0) {
        size_t cp = n < (size_t)(cap - 1) ? n : (size_t)(cap - 1);
        memcpy(out, g_last_err, cp);
        out[cp] = '\0';
    }
    os_unfair_lock_unlock(&g_lock);
    return (int32_t)n;
}

// ---------------------------------------------------------------------------
// Buffers
// ---------------------------------------------------------------------------

int32_t msys_mtl_create_buffer(uint32_t usage, uint64_t size, uint64_t *out_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!out_id || size == 0 || usage == 0 || (usage & ~MSYS_MTL_BUF_ALL) != 0) return MSYS_MTL_ERR_INVALID_ARG;
        // Keep e->size equal to the caller's logical size while rounding the backing MTLBuffer:
        // - UNIFORM: 16-byte multiple (MSL pads std140 constant structs to 16 bytes).
        // - TEXEL_BUFFER: 256-byte multiple so aligned bytesPerRow never truncates tail texels.
        uint64_t alloc_size = size;
        if ((usage & MSYS_MTL_BUF_TEXEL_BUFFER) != 0 && alloc_size <= UINT64_MAX - 255ULL) {
            alloc_size = (alloc_size + 255ULL) & ~255ULL;
        } else if ((usage & MSYS_MTL_BUF_UNIFORM) != 0 && alloc_size <= UINT64_MAX - 15ULL) {
            alloc_size = (alloc_size + 15ULL) & ~15ULL;
        }
        if (alloc_size > (uint64_t)g_dev.maxBufferLength) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        id<MTLBuffer> b = [g_dev newBufferWithLength:(NSUInteger)alloc_size options:MTLResourceStorageModeShared];
        if (!b) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        MsysMtlBufEntry *e = (MsysMtlBufEntry *)calloc(1, sizeof(MsysMtlBufEntry));
        if (!e) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        e->contents = b.contents;
        e->buf = (void *)CFBridgingRetain(b);
        e->usage = usage;
        e->size = size;
        e->alloc_size = alloc_size;
        uint64_t hid = slot_put(&g_bufs, e);
        if (hid == 0u) {
            free_buf_entry(e);
            return MSYS_MTL_ERR_OUT_OF_MEMORY;
        }
        *out_id = hid;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_buffer(uint64_t hid) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        MsysMtlBufEntry *e = (MsysMtlBufEntry *)slot_take(&g_bufs, hid);
        if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
        if (g_bound_ibo == e->buf) {
            g_bound_ibo = NULL;
            g_bound_ibo_len = 0u;
        }
        defer_release(e, free_buf_entry);
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_write_buffer(uint64_t hid, uint64_t off, const void *data, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
    if (len > 0 && !data) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlBufEntry *e = (MsysMtlBufEntry *)slot_get(&g_bufs, hid);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e->usage & MSYS_MTL_BUF_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e->size || len > e->size - off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    if (len > 0) memcpy((uint8_t *)e->contents + off, data, (size_t)len);
    return MSYS_MTL_OK;
}

int32_t msys_mtl_read_buffer(uint64_t hid, uint64_t off, void *out, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
    if (len > 0 && !out) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlBufEntry *e = (MsysMtlBufEntry *)slot_get(&g_bufs, hid);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e->usage & (MSYS_MTL_BUF_MAP_READ | MSYS_MTL_BUF_COPY_SRC)) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e->size || len > e->size - off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    if (len > 0) memcpy(out, (const uint8_t *)e->contents + off, (size_t)len);
    return MSYS_MTL_OK;
}

int32_t msys_mtl_copy_buffer(uint64_t src_id, uint64_t src_off, uint64_t dst_id, uint64_t dst_off, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
    MsysMtlBufEntry *s = (MsysMtlBufEntry *)slot_get(&g_bufs, src_id);
    MsysMtlBufEntry *d = (MsysMtlBufEntry *)slot_get(&g_bufs, dst_id);
    if (!s || !d) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((s->usage & MSYS_MTL_BUF_COPY_SRC) == 0 || (d->usage & MSYS_MTL_BUF_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (src_off > s->size || len > s->size - src_off || dst_off > d->size || len > d->size - dst_off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    if (len == 0) return MSYS_MTL_OK;
    if (src_id == dst_id && src_off < dst_off + len && dst_off < src_off + len) return MSYS_MTL_ERR_OVERLAP;
    @autoreleasepool {
        id<MTLBlitCommandEncoder> blit = ensure_blit_enc();
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        __unsafe_unretained id<MTLBuffer> sb = (__bridge __unsafe_unretained id<MTLBuffer>)s->buf;
        __unsafe_unretained id<MTLBuffer> db = (__bridge __unsafe_unretained id<MTLBuffer>)d->buf;
        [blit copyFromBuffer:sb sourceOffset:(NSUInteger)src_off toBuffer:db destinationOffset:(NSUInteger)dst_off size:(NSUInteger)len];
        return MSYS_MTL_OK;
    }
}

void *msys_mtl_buffer_contents(uint64_t hid) {
    if (!g_dev) return NULL;
    MsysMtlBufEntry *e = (MsysMtlBufEntry *)slot_get(&g_bufs, hid);
    return e ? e->contents : NULL;
}

// ---------------------------------------------------------------------------
// Textures, views, and samplers
// ---------------------------------------------------------------------------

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
        // Private storage enables Apple Silicon lossless framebuffer/texture compression
        // for both color and depth/stencil textures. Uploads and readbacks go via blit.
        // Note: Renderpearl has no TRANSIENT_ATTACHMENT bit, so RENDER_ATTACHMENT-only
        // textures may still be loaded across passes; keep them Private (not Memoryless).
        td.storageMode = MTLStorageModePrivate;

        id<MTLTexture> t = [g_dev newTextureWithDescriptor:td];
        if (!t) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        MsysMtlTexEntry *e = (MsysMtlTexEntry *)calloc(1, sizeof(MsysMtlTexEntry));
        if (!e) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        e->tex = (void *)CFBridgingRetain(t);
        e->parent_id = 0u;
        e->usage = desc->usage;
        e->format = desc->format;
        e->width = desc->width;
        e->height = desc->height;
        e->layers = desc->depth_or_layers;
        e->mips = desc->mip_levels;
        e->base_mip = 0u;
        e->mtl_fmt = pf;
        uint64_t hid = slot_put(&g_texs, e);
        if (hid == 0u) {
            free_tex_entry(e);
            return MSYS_MTL_ERR_OUT_OF_MEMORY;
        }
        *out_id = hid;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_texture(uint64_t hid) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        MsysMtlTexEntry *e = (MsysMtlTexEntry *)slot_take(&g_texs, hid);
        if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
        drop_pending_clear(hid);
        defer_release(e, free_tex_entry);
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_create_texture_view(uint64_t tex_id, uint32_t base_mip, uint32_t mip_levels, uint64_t *out_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!out_id) return MSYS_MTL_ERR_INVALID_ARG;
        MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if (mip_levels == 0 || base_mip >= te->mips || mip_levels > te->mips - base_mip) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        id<MTLTexture> base_tex = (__bridge id<MTLTexture>)te->tex;
        id<MTLTexture> v = nil;
        if (base_mip == 0u && mip_levels == te->mips) {
            // Full-range identity view: reuse the underlying MTLTexture directly.
            v = base_tex;
        } else {
            NSRange levels = NSMakeRange(base_mip, mip_levels);
            NSRange slices = NSMakeRange(0, base_tex.textureType == MTLTextureTypeCube ? 6 : base_tex.arrayLength);
            v = [base_tex newTextureViewWithPixelFormat:te->mtl_fmt textureType:base_tex.textureType levels:levels slices:slices];
            if (!v) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        }
        MsysMtlTexEntry *ve = (MsysMtlTexEntry *)calloc(1, sizeof(MsysMtlTexEntry));
        if (!ve) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        ve->tex = (void *)CFBridgingRetain(v);
        ve->parent_id = tex_id;
        ve->usage = te->usage;
        ve->format = te->format;
        ve->width = mip_dim(te->width, base_mip);
        ve->height = mip_dim(te->height, base_mip);
        ve->layers = te->layers;
        ve->mips = mip_levels;
        ve->base_mip = base_mip;
        ve->mtl_fmt = te->mtl_fmt;
        uint64_t hid = slot_put(&g_views, ve);
        if (hid == 0u) {
            free_tex_entry(ve);
            return MSYS_MTL_ERR_OUT_OF_MEMORY;
        }
        *out_id = hid;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_texture_view(uint64_t hid) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        MsysMtlTexEntry *ve = (MsysMtlTexEntry *)slot_take(&g_views, hid);
        if (!ve) return MSYS_MTL_ERR_INVALID_HANDLE;
        defer_release(ve, free_tex_entry);
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_write_texture(uint64_t tex_id, uint32_t mip, uint32_t layer, uint32_t x, uint32_t y, uint32_t w, uint32_t h, const void *data, uint64_t len) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        if (!data || w == 0 || h == 0) return MSYS_MTL_ERR_INVALID_ARG;
        MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te->usage & MSYS_MTL_TEX_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        uint32_t bpp = 0;
        int dep = 0, stn = 0;
        map_format(te->format, &bpp, &dep, &stn);
        if (dep || stn || bpp == 0) return MSYS_MTL_ERR_UNSUPPORTED;
        if (mip >= te->mips || layer >= te->layers) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint32_t mw = mip_dim(te->width, mip), mh = mip_dim(te->height, mip);
        if (x > mw || w > mw - x || y > mh || h > mh - y) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint64_t row = (uint64_t)w * bpp;
        uint64_t total = row * h;
        if (len < total) return MSYS_MTL_ERR_OUT_OF_BOUNDS;

        if (mip == 0u && layer == 0u) {
            if (x == 0u && y == 0u && w == mw && h == mh) {
                drop_pending_clear(tex_id);
            } else {
                int32_t frc = flush_pending_clear_one(tex_id);
                if (frc != MSYS_MTL_OK) return frc;
            }
        }
        // Stage on the GPU timeline via the coalesced blit encoder (no WAR hazard, supports Private).
        id<MTLBuffer> stg = [g_dev newBufferWithBytes:data length:(NSUInteger)total options:MTLResourceStorageModeShared];
        if (!stg) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        id<MTLBlitCommandEncoder> blit = ensure_blit_enc();
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        __unsafe_unretained id<MTLTexture> dst = (__bridge __unsafe_unretained id<MTLTexture>)te->tex;
        [blit copyFromBuffer:stg sourceOffset:0 sourceBytesPerRow:(NSUInteger)row sourceBytesPerImage:(NSUInteger)total
                  sourceSize:MTLSizeMake(w, h, 1)
                   toTexture:dst destinationSlice:layer destinationLevel:mip destinationOrigin:MTLOriginMake(x, y, 0)];
        defer_release((void *)CFBridgingRetain(stg), free_objc_ref);
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_read_texture(uint64_t tex_id, uint32_t mip, uint32_t layer, uint32_t x, uint32_t y, uint32_t w, uint32_t h, void *out, uint64_t cap) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        if (!out || w == 0 || h == 0) return MSYS_MTL_ERR_INVALID_ARG;
        MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te->usage & MSYS_MTL_TEX_COPY_SRC) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        uint32_t bpp = 0;
        int dep = 0, stn = 0;
        map_format(te->format, &bpp, &dep, &stn);
        if (dep || stn || bpp == 0) return MSYS_MTL_ERR_UNSUPPORTED;
        if (mip >= te->mips || layer >= te->layers) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint32_t mw = mip_dim(te->width, mip), mh = mip_dim(te->height, mip);
        if (x > mw || w > mw - x || y > mh || h > mh - y) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint64_t row = (uint64_t)w * bpp;
        uint64_t total = row * h;
        if (cap < total) return MSYS_MTL_ERR_OUT_OF_BOUNDS;

        if (mip == 0u && layer == 0u) {
            int32_t frc = flush_pending_clear_one(tex_id);
            if (frc != MSYS_MTL_OK) return frc;
        }
        if (g_cmd || g_pending_clear_count > 0u) {
            int32_t src = msys_mtl_submit();
            if (src != MSYS_MTL_OK) return src;
        }
        id<MTLBuffer> tmp = [g_dev newBufferWithLength:(NSUInteger)total options:MTLResourceStorageModeShared];
        if (!tmp) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        id<MTLCommandBuffer> rcb = [g_queue commandBuffer];
        if (!rcb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        id<MTLBlitCommandEncoder> blit = [rcb blitCommandEncoder];
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        id<MTLTexture> src_tex = (__bridge id<MTLTexture>)te->tex;
        [blit copyFromTexture:src_tex sourceSlice:layer sourceLevel:mip sourceOrigin:MTLOriginMake(x, y, 0)
                   sourceSize:MTLSizeMake(w, h, 1)
                     toBuffer:tmp destinationOffset:0
        destinationBytesPerRow:(NSUInteger)row destinationBytesPerImage:(NSUInteger)total];
        [blit endEncoding];
        [rcb commit];
        [rcb waitUntilCompleted];
        if (rcb.status == MTLCommandBufferStatusError) {
            set_err(rcb.error.localizedDescription ?: @"Metal read_texture GPU fault");
            return MSYS_MTL_ERR_GPU_FAULT;
        }
        memcpy(out, tmp.contents, (size_t)total);
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_create_sampler(const MsysMtlSamplerDesc *desc, uint64_t *out_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!desc || !out_id || desc->max_anisotropy == 0 || desc->max_anisotropy > 16) return MSYS_MTL_ERR_INVALID_ARG;
        MTLSamplerDescriptor *sd = [MTLSamplerDescriptor new];
        sd.sAddressMode = desc->address_u == 0 ? MTLSamplerAddressModeRepeat : MTLSamplerAddressModeClampToEdge;
        sd.tAddressMode = desc->address_v == 0 ? MTLSamplerAddressModeRepeat : MTLSamplerAddressModeClampToEdge;
        sd.rAddressMode = MTLSamplerAddressModeRepeat;
        sd.minFilter = desc->min_filter == 0 ? MTLSamplerMinMagFilterNearest : MTLSamplerMinMagFilterLinear;
        sd.magFilter = desc->mag_filter == 0 ? MTLSamplerMinMagFilterNearest : MTLSamplerMinMagFilterLinear;
        // Match vanilla 26.4.1 VulkanGpuSampler:
        //   raw = maxLod.orElse(1000.0);
        //   mipmapMode = (raw > 0.25) ? LINEAR : NEAREST;
        //   maxLod = max(0.25f, (float)raw);
        float eff_max_lod = desc->has_max_lod ? desc->max_lod : 1000.0f;
        sd.mipFilter = (eff_max_lod > 0.25f) ? MTLSamplerMipFilterLinear : MTLSamplerMipFilterNearest;
        sd.lodMinClamp = 0.0f;
        sd.lodMaxClamp = (eff_max_lod >= 0.25f) ? eff_max_lod : 0.25f;
        sd.maxAnisotropy = desc->max_anisotropy;
        id<MTLSamplerState> ss = [g_dev newSamplerStateWithDescriptor:sd];
        if (!ss) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        void *ref = (void *)CFBridgingRetain(ss);
        uint64_t hid = slot_put(&g_samplers, ref);
        if (hid == 0u) {
            free_objc_ref(ref);
            return MSYS_MTL_ERR_OUT_OF_MEMORY;
        }
        *out_id = hid;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_sampler(uint64_t hid) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        void *ref = slot_take(&g_samplers, hid);
        if (!ref) return MSYS_MTL_ERR_INVALID_HANDLE;
        defer_release(ref, free_objc_ref);
        return MSYS_MTL_OK;
    }
}

// ---------------------------------------------------------------------------
// MSL libraries and pipelines
// ---------------------------------------------------------------------------

int32_t msys_mtl_create_msl_library(const char *msl_utf8, uint64_t len, uint64_t *out_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!msl_utf8 || len == 0 || !out_id) return MSYS_MTL_ERR_INVALID_ARG;
        NSString *src = [[NSString alloc] initWithBytes:msl_utf8 length:(NSUInteger)len encoding:NSUTF8StringEncoding];
        if (!src) return MSYS_MTL_ERR_INVALID_ARG;
        NSError *err = nil;
        MTLCompileOptions *opts = [MTLCompileOptions new];
        if (@available(macOS 13.0, *)) {
            opts.languageVersion = MTLLanguageVersion3_0;
        }
        id<MTLLibrary> lib = [g_dev newLibraryWithSource:src options:opts error:&err];
        if (!lib) {
            set_err(err.localizedDescription ?: @"MSL compile failed");
            return MSYS_MTL_ERR_SHADER_COMPILE;
        }
        void *ref = (void *)CFBridgingRetain(lib);
        uint64_t hid = slot_put(&g_libs, ref);
        if (hid == 0u) {
            free_objc_ref(ref);
            return MSYS_MTL_ERR_OUT_OF_MEMORY;
        }
        *out_id = hid;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_library(uint64_t hid) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        void *ref = slot_take(&g_libs, hid);
        if (!ref) return MSYS_MTL_ERR_INVALID_HANDLE;
        // MTLLibrary is not referenced by command buffers; compilePipeline retains under g_lock.
        free_objc_ref(ref);
        return MSYS_MTL_OK;
    }
}

static MTLVertexFormat map_vfmt(uint32_t f) {
    switch (f) {
        case MSYS_MTL_VF_FLOAT:             return MTLVertexFormatFloat;
        case MSYS_MTL_VF_FLOAT2:            return MTLVertexFormatFloat2;
        case MSYS_MTL_VF_FLOAT3:            return MTLVertexFormatFloat3;
        case MSYS_MTL_VF_FLOAT4:            return MTLVertexFormatFloat4;
        case MSYS_MTL_VF_UCHAR2_NORM:       return MTLVertexFormatUChar2Normalized;
        case MSYS_MTL_VF_UCHAR4_NORM:       return MTLVertexFormatUChar4Normalized;
        case MSYS_MTL_VF_CHAR4_NORM:        return MTLVertexFormatChar4Normalized;
        case MSYS_MTL_VF_UCHAR2:            return MTLVertexFormatUChar2;
        case MSYS_MTL_VF_UCHAR4:            return MTLVertexFormatUChar4;
        case MSYS_MTL_VF_CHAR4:             return MTLVertexFormatChar4;
        case MSYS_MTL_VF_SHORT2:            return MTLVertexFormatShort2;
        case MSYS_MTL_VF_USHORT2:           return MTLVertexFormatUShort2;
        case MSYS_MTL_VF_SHORT2_NORM:       return MTLVertexFormatShort2Normalized;
        case MSYS_MTL_VF_USHORT2_NORM:      return MTLVertexFormatUShort2Normalized;
        case MSYS_MTL_VF_SHORT4:            return MTLVertexFormatShort4;
        case MSYS_MTL_VF_USHORT4:           return MTLVertexFormatUShort4;
        case MSYS_MTL_VF_INT:               return MTLVertexFormatInt;
        case MSYS_MTL_VF_UINT:              return MTLVertexFormatUInt;
        case MSYS_MTL_VF_INT2:              return MTLVertexFormatInt2;
        case MSYS_MTL_VF_UINT2:             return MTLVertexFormatUInt2;
        case MSYS_MTL_VF_INT4:              return MTLVertexFormatInt4;
        case MSYS_MTL_VF_UINT4:             return MTLVertexFormatUInt4;
        case MSYS_MTL_VF_HALF2:             return MTLVertexFormatHalf2;
        case MSYS_MTL_VF_HALF4:             return MTLVertexFormatHalf4;
        case MSYS_MTL_VF_CHAR3_NORM:        return MTLVertexFormatChar3Normalized;
        case MSYS_MTL_VF_UCHAR3_NORM:       return MTLVertexFormatUChar3Normalized;
        case MSYS_MTL_VF_UCHAR:             return MTLVertexFormatUChar;
        case MSYS_MTL_VF_UCHAR_NORM:        return MTLVertexFormatUCharNormalized;
        case MSYS_MTL_VF_CHAR_NORM:         return MTLVertexFormatCharNormalized;
        case MSYS_MTL_VF_USHORT:            return MTLVertexFormatUShort;
        case MSYS_MTL_VF_SHORT:             return MTLVertexFormatShort;
        case MSYS_MTL_VF_INT3:              return MTLVertexFormatInt3;
        case MSYS_MTL_VF_UINT3:             return MTLVertexFormatUInt3;
        case MSYS_MTL_VF_SHORT3:            return MTLVertexFormatShort3;
        case MSYS_MTL_VF_USHORT3:           return MTLVertexFormatUShort3;
        case MSYS_MTL_VF_SHORT3_NORM:       return MTLVertexFormatShort3Normalized;
        case MSYS_MTL_VF_USHORT3_NORM:      return MTLVertexFormatUShort3Normalized;
        case MSYS_MTL_VF_SHORT4_NORM:       return MTLVertexFormatShort4Normalized;
        case MSYS_MTL_VF_USHORT4_NORM:      return MTLVertexFormatUShort4Normalized;
        case MSYS_MTL_VF_CHAR:              return MTLVertexFormatChar;
        case MSYS_MTL_VF_CHAR2:             return MTLVertexFormatChar2;
        case MSYS_MTL_VF_CHAR2_NORM:        return MTLVertexFormatChar2Normalized;
        case MSYS_MTL_VF_CHAR3:             return MTLVertexFormatChar3;
        case MSYS_MTL_VF_UCHAR3:            return MTLVertexFormatUChar3;
        case MSYS_MTL_VF_HALF:              return MTLVertexFormatHalf;
        case MSYS_MTL_VF_HALF3:             return MTLVertexFormatHalf3;
        case MSYS_MTL_VF_UINT1010102_NORM:  return MTLVertexFormatUInt1010102Normalized;
        case MSYS_MTL_VF_SHORT_NORM:        return MTLVertexFormatShortNormalized;
        case MSYS_MTL_VF_USHORT_NORM:       return MTLVertexFormatUShortNormalized;
        default:                            return MTLVertexFormatInvalid;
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

static id<MTLDepthStencilState> get_cached_dss(MTLCompareFunction cmp, BOOL write_en) {
    uint32_t ci = (uint32_t)cmp;
    uint32_t wi = write_en ? 1u : 0u;
    if (ci < 8u) {
        os_unfair_lock_lock(&g_lock);
        id<MTLDepthStencilState> cached = g_dss_cache[ci][wi];
        os_unfair_lock_unlock(&g_lock);
        if (cached) return cached;
    }
    MTLDepthStencilDescriptor *dsd = [MTLDepthStencilDescriptor new];
    dsd.depthCompareFunction = cmp;
    dsd.depthWriteEnabled = write_en;
    id<MTLDepthStencilState> created = [g_dev newDepthStencilStateWithDescriptor:dsd];
    if (ci < 8u && created) {
        os_unfair_lock_lock(&g_lock);
        if (!g_dss_cache[ci][wi]) {
            g_dss_cache[ci][wi] = created;
        } else {
            created = g_dss_cache[ci][wi];
        }
        os_unfair_lock_unlock(&g_lock);
    }
    return created;
}

API_AVAILABLE(macos(13.0))
static void collect_binding_masks(NSArray<id<MTLBinding>> *bindings,
                                  uint32_t *out_buf, uint32_t *out_tex, uint32_t *out_samp) {
    uint32_t bm = 0u, tm = 0u, sm = 0u;
    for (id<MTLBinding> b in bindings) {
        if (!b.isUsed) continue;
        NSUInteger idx = b.index;
        if (idx >= 32u) continue;
        uint32_t bit = 1u << (uint32_t)idx;
        switch (b.type) {
            case MTLBindingTypeBuffer:  bm |= bit; break;
            case MTLBindingTypeTexture: tm |= bit; break;
            case MTLBindingTypeSampler: sm |= bit; break;
            default: break;
        }
    }
    *out_buf = bm;
    *out_tex = tm;
    *out_samp = sm;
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
        id<MTLLibrary> vlib = slot_get_retained_objc(&g_libs, desc->library_id);
        uint64_t flib_id = desc->fragment_library_id != 0 ? desc->fragment_library_id : desc->library_id;
        id<MTLLibrary> flib = (flib_id == desc->library_id) ? vlib : slot_get_retained_objc(&g_libs, flib_id);
        if (!vlib || !flib) return MSYS_MTL_ERR_INVALID_HANDLE;
        id<MTLFunction> vf = [vlib newFunctionWithName:[NSString stringWithUTF8String:desc->vertex_entry]];
        id<MTLFunction> ff = [flib newFunctionWithName:[NSString stringWithUTF8String:desc->fragment_entry]];
        if (!vf || !ff) {
            set_err(@"Missing vertex or fragment entry point in MSL library");
            return MSYS_MTL_ERR_INVALID_ARG;
        }
        if (target_count > MSYS_MTL_MAX_COLOR_ATTS || (target_count > 0u && !targets)) return MSYS_MTL_ERR_INVALID_ARG;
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
        uint8_t is_fan = 0u;
        switch (desc->topology) {
            case 0: prim = MTLPrimitiveTypeTriangle; break;
            case 1: prim = MTLPrimitiveTypeTriangleStrip; break;
            case 2: prim = MTLPrimitiveTypeLine; break;
            case 3: prim = MTLPrimitiveTypeLineStrip; break;
            case 4: prim = MTLPrimitiveTypePoint; break;
            case 5: prim = MTLPrimitiveTypeTriangle; is_fan = 1u; break;
            default: return MSYS_MTL_ERR_INVALID_ARG;
        }

        NSError *err = nil;
        id<MTLRenderPipelineState> pso = nil;
        uint32_t vs_buf = 0xFFFFFFFFu, vs_tex = 0xFFFFFFFFu, vs_samp = 0xFFFFFFFFu;
        uint32_t fs_buf = 0xFFFFFFFFu, fs_tex = 0xFFFFFFFFu, fs_samp = 0xFFFFFFFFu;
        if (@available(macOS 13.0, *)) {
            MTLRenderPipelineReflection *refl = nil;
            pso = [g_dev newRenderPipelineStateWithDescriptor:pd
                                                      options:MTLPipelineOptionBindingInfo
                                                   reflection:&refl
                                                        error:&err];
            if (pso && refl) {
                collect_binding_masks(refl.vertexBindings, &vs_buf, &vs_tex, &vs_samp);
                collect_binding_masks(refl.fragmentBindings, &fs_buf, &fs_tex, &fs_samp);
            }
        } else {
            pso = [g_dev newRenderPipelineStateWithDescriptor:pd error:&err];
        }
        if (!pso) {
            set_err(err.localizedDescription ?: @"Pipeline compile failed");
            return MSYS_MTL_ERR_SHADER_COMPILE;
        }
        MTLCompareFunction eff_cmp = desc->depth_test ? cmp : MTLCompareFunctionAlways;
        BOOL eff_write = (desc->depth_test && desc->depth_write) ? YES : NO;
        id<MTLDepthStencilState> dss = get_cached_dss(eff_cmp, eff_write);

        MsysMtlPipeEntry *pe = (MsysMtlPipeEntry *)calloc(1, sizeof(MsysMtlPipeEntry));
        if (!pe) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        pe->pso = (void *)CFBridgingRetain(pso);
        pe->dss = dss ? (void *)CFBridgingRetain(dss) : NULL;
        pe->depth_cmp = eff_cmp;
        pe->depth_write = eff_write ? 1u : 0u;
        pe->prim = prim;
        pe->is_fan = is_fan;
        pe->fill = desc->wireframe ? MTLTriangleFillModeLines : MTLTriangleFillModeFill;
        pe->cull = desc->cull_back ? MTLCullModeBack : MTLCullModeNone;
        pe->push_const_bytes = desc->push_const_bytes;
        pe->vs_buf_mask = vs_buf;
        pe->fs_buf_mask = fs_buf;
        pe->vs_tex_mask = vs_tex;
        pe->fs_tex_mask = fs_tex;
        pe->vs_samp_mask = vs_samp;
        pe->fs_samp_mask = fs_samp;
        uint64_t hid = slot_put(&g_pipes, pe);
        if (hid == 0u) {
            free_pipe_entry(pe);
            return MSYS_MTL_ERR_OUT_OF_MEMORY;
        }
        *out_id = hid;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_pipeline(uint64_t hid) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        MsysMtlPipeEntry *pe = (MsysMtlPipeEntry *)slot_take(&g_pipes, hid);
        if (!pe) return MSYS_MTL_ERR_INVALID_HANDLE;
        if (g_bound_pipe == pe) g_bound_pipe = NULL;
        defer_release(pe, free_pipe_entry);
        return MSYS_MTL_OK;
    }
}

// ---------------------------------------------------------------------------
// Sub-rect clear & render pass recording
// ---------------------------------------------------------------------------

// Metal's MTLLoadActionClear always clears the entire attachment texture, ignoring
// Renderpearl's sub-rect RenderArea (used by GuiItemAtlas to clear a single item slot).
// For sub-rect passes that request CLEAR, we load the attachment (or apply a pending
// full-attachment clear) and draw a single scissored fullscreen triangle.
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
    float rgba[32];
    memset(rgba, 0, sizeof(rgba));
    for (uint32_t i = 0; i < color_count && i < 8u; i++) {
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
        MTLPixelFormat color_fmts[MSYS_MTL_MAX_COLOR_ATTS];
        MsysMtlTexEntry *color_views[MSYS_MTL_MAX_COLOR_ATTS];
        for (uint32_t i = 0; i < MSYS_MTL_MAX_COLOR_ATTS; i++) {
            color_fmts[i] = MTLPixelFormatInvalid;
            color_views[i] = NULL;
        }
        MTLPixelFormat depth_fmt = MTLPixelFormatInvalid;
        MsysMtlTexEntry *depth_view = NULL;
        uint32_t att_w = 0, att_h = 0;

        for (uint32_t i = 0; i < color_count; i++) {
            MsysMtlTexEntry *ve = (MsysMtlTexEntry *)slot_get(&g_views, colors[i].view_id);
            if (!ve) return MSYS_MTL_ERR_INVALID_HANDLE;
            if ((ve->usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
            if (att_w == 0 || ve->width < att_w) att_w = ve->width;
            if (att_h == 0 || ve->height < att_h) att_h = ve->height;
            color_views[i] = ve;
            color_fmts[i] = ve->mtl_fmt;
            int lok = 0, sok = 0;
            rpd.colorAttachments[i].texture = (__bridge __unsafe_unretained id<MTLTexture>)ve->tex;
            rpd.colorAttachments[i].loadAction = map_load(colors[i].load_op, &lok);
            rpd.colorAttachments[i].storeAction = map_store(colors[i].store_op, &sok);
            if (!lok || !sok) return MSYS_MTL_ERR_INVALID_ARG;
            rpd.colorAttachments[i].clearColor = MTLClearColorMake(
                colors[i].clear_rgba[0], colors[i].clear_rgba[1], colors[i].clear_rgba[2], colors[i].clear_rgba[3]);
        }
        int has_depth = 0, has_stencil = 0;
        if (desc->depth_view_id != 0) {
            MsysMtlTexEntry *de = (MsysMtlTexEntry *)slot_get(&g_views, desc->depth_view_id);
            if (!de) return MSYS_MTL_ERR_INVALID_HANDLE;
            if ((de->usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
            if (att_w == 0 || de->width < att_w) att_w = de->width;
            if (att_h == 0 || de->height < att_h) att_h = de->height;
            int lok = 0, sok = 0;
            MTLLoadAction la = map_load(desc->depth_load_op, &lok);
            MTLStoreAction sa = map_store(desc->depth_store_op, &sok);
            if (!lok || !sok) return MSYS_MTL_ERR_INVALID_ARG;
            depth_view = de;
            depth_fmt = de->mtl_fmt;
            __unsafe_unretained id<MTLTexture> dtex = (__bridge __unsafe_unretained id<MTLTexture>)de->tex;
            if (depth_fmt != MTLPixelFormatStencil8) {
                has_depth = 1;
                rpd.depthAttachment.texture = dtex;
                rpd.depthAttachment.loadAction = la;
                rpd.depthAttachment.storeAction = sa;
                rpd.depthAttachment.clearDepth = desc->clear_depth;
            }
            if (depth_fmt == MTLPixelFormatDepth32Float_Stencil8 || depth_fmt == MTLPixelFormatStencil8) {
                has_stencil = 1;
                rpd.stencilAttachment.texture = dtex;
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
                if (rpd.colorAttachments[i].storeAction == MTLStoreActionDontCare) {
                    rpd.colorAttachments[i].storeAction = MTLStoreActionStore;
                }
            }
            if (has_depth) {
                if (rpd.depthAttachment.loadAction == MTLLoadActionClear) {
                    rpd.depthAttachment.loadAction = MTLLoadActionLoad;
                    sub_clear_depth = 1;
                } else if (rpd.depthAttachment.loadAction == MTLLoadActionDontCare) {
                    rpd.depthAttachment.loadAction = MTLLoadActionLoad;
                }
                if (rpd.depthAttachment.storeAction == MTLStoreActionDontCare) {
                    rpd.depthAttachment.storeAction = MTLStoreActionStore;
                }
            }
            if (has_stencil) {
                if (rpd.stencilAttachment.loadAction == MTLLoadActionClear) {
                    rpd.stencilAttachment.loadAction = MTLLoadActionLoad;
                    sub_clear_stencil = 1;
                } else if (rpd.stencilAttachment.loadAction == MTLLoadActionDontCare) {
                    rpd.stencilAttachment.loadAction = MTLLoadActionLoad;
                }
                if (rpd.stencilAttachment.storeAction == MTLStoreActionDontCare) {
                    rpd.stencilAttachment.storeAction = MTLStoreActionStore;
                }
            }
        }

        // Absorb deferred clears targeting this pass's mip-0 / slice-0 attachments,
        // then flush any remaining deferred clears on sampleable textures (since Metal
        // cannot open a clear encoder once g_enc is active if a shader samples them).
        if (g_pending_clear_count > 0u) {
            for (uint32_t i = 0; i < color_count; i++) {
                MsysMtlTexEntry *ve = color_views[i];
                if (ve->base_mip != 0u) continue;
                int32_t pidx = find_pending_clear(ve->parent_id);
                if (pidx < 0 || !g_pending_clears[pidx].has_color) continue;
                MsysPendingClear *pc = &g_pending_clears[pidx];
                if (rpd.colorAttachments[i].loadAction == MTLLoadActionLoad) {
                    rpd.colorAttachments[i].loadAction = MTLLoadActionClear;
                    rpd.colorAttachments[i].clearColor =
                        MTLClearColorMake(pc->rgba[0], pc->rgba[1], pc->rgba[2], pc->rgba[3]);
                    if (is_subrect && (color_clear_mask & (1u << i))
                        && pc->rgba[0] == colors[i].clear_rgba[0]
                        && pc->rgba[1] == colors[i].clear_rgba[1]
                        && pc->rgba[2] == colors[i].clear_rgba[2]
                        && pc->rgba[3] == colors[i].clear_rgba[3]) {
                        color_clear_mask &= ~(1u << i);
                    }
                }
                // If loadAction was already Clear or DontCare (full-rect), drop pending clear.
                pc->has_color = 0u;
                g_stat_clears_absorbed++;
                if (!pc->has_depth && !pc->has_stencil) remove_pending_clear_at((uint32_t)pidx);
            }
            if (depth_view && depth_view->base_mip == 0u) {
                int32_t pidx = find_pending_clear(depth_view->parent_id);
                if (pidx >= 0) {
                    MsysPendingClear *pc = &g_pending_clears[pidx];
                    if (has_depth && pc->has_depth) {
                        if (rpd.depthAttachment.loadAction == MTLLoadActionLoad) {
                            rpd.depthAttachment.loadAction = MTLLoadActionClear;
                            rpd.depthAttachment.clearDepth = pc->depth;
                            if (is_subrect && sub_clear_depth && pc->depth == desc->clear_depth) {
                                sub_clear_depth = 0;
                            }
                        }
                        pc->has_depth = 0u;
                        g_stat_clears_absorbed++;
                    }
                    if (has_stencil && pc->has_stencil) {
                        if (rpd.stencilAttachment.loadAction == MTLLoadActionLoad) {
                            rpd.stencilAttachment.loadAction = MTLLoadActionClear;
                            rpd.stencilAttachment.clearStencil = pc->stencil & 0xFFu;
                            if (is_subrect && sub_clear_stencil && (pc->stencil & 0xFFu) == (desc->clear_stencil & 0xFFu)) {
                                sub_clear_stencil = 0;
                            }
                        }
                        pc->has_stencil = 0u;
                        g_stat_clears_absorbed++;
                    }
                    if (!pc->has_color && !pc->has_depth && !pc->has_stencil) {
                        remove_pending_clear_at((uint32_t)pidx);
                    }
                }
            }
            if (g_pending_clear_count > 0u) {
                int32_t frc = flush_pending_clears(1);
                if (frc != MSYS_MTL_OK) return frc;
            }
        }

        end_blit_enc();
        id<MTLCommandBuffer> cb = ensure_cmd();
        if (!cb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        id<MTLRenderCommandEncoder> enc = [cb renderCommandEncoderWithDescriptor:rpd];
        if (!enc) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        g_enc = enc;
        refresh_enc_imps(enc);
        g_pass_w = att_w;
        g_pass_h = att_h;
        g_pass_area = (MTLScissorRect){ ax, ay, aw, ah };
        // Match Renderpearl (VulkanRenderPass): default viewport covers the full attachment,
        // while RenderArea constrains the initial scissor (and sub-rect clears).
        MTLViewport vp = { 0.0, 0.0, (double)att_w, (double)att_h, 0.0, 1.0 };
        [enc setViewport:vp];
        [enc setScissorRect:g_pass_area];
        if (is_subrect && (color_clear_mask != 0 || sub_clear_depth || sub_clear_stencil)) {
            emit_subrect_clear(enc, color_fmts, colors, color_count, color_clear_mask,
                depth_fmt, sub_clear_depth, desc->clear_depth, sub_clear_stencil, desc->clear_stencil);
        }
        // Reset shadow state AFTER emit_subrect_clear so set*Bytes at slot 0 is never
        // mistaken for a bound MTLBuffer when calling set*BufferOffset:atIndex:.
        reset_enc_state();
        g_es.vp = vp;
        g_es.has_vp = 1u;
        g_es.scissor = g_pass_area;
        g_es.has_scissor = 1u;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_end_render_pass(void) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
        [g_enc endEncoding];
        g_enc = nil;
        g_bound_pipe = NULL;
        g_bound_ibo = NULL;
        g_bound_ibo_len = 0u;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_set_pipeline(uint64_t pipe_id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    MsysMtlPipeEntry *pe = (MsysMtlPipeEntry *)slot_get(&g_pipes, pipe_id);
    if (!pe) return MSYS_MTL_ERR_INVALID_HANDLE;
    if (g_bound_pipe == pe) return MSYS_MTL_OK;

    if (g_es.pso != pe->pso) {
        [g_enc setRenderPipelineState:(__bridge __unsafe_unretained id<MTLRenderPipelineState>)pe->pso];
        g_es.pso = pe->pso;
    }
    if (pe->dss && g_es.dss != pe->dss) {
        [g_enc setDepthStencilState:(__bridge __unsafe_unretained id<MTLDepthStencilState>)pe->dss];
        g_es.dss = pe->dss;
    }
    if (pe->has_stencil && (!g_es.has_sref || g_es.sref_f != pe->stencil_ref_front || g_es.sref_b != pe->stencil_ref_back)) {
        [g_enc setStencilFrontReferenceValue:pe->stencil_ref_front backReferenceValue:pe->stencil_ref_back];
        g_es.sref_f = pe->stencil_ref_front;
        g_es.sref_b = pe->stencil_ref_back;
        g_es.has_sref = 1u;
    }
    if (!g_es.has_fill || g_es.fill != pe->fill) {
        [g_enc setTriangleFillMode:pe->fill];
        g_es.fill = pe->fill;
        g_es.has_fill = 1u;
    }
    if (!g_es.has_cull || g_es.cull != pe->cull) {
        [g_enc setCullMode:pe->cull];
        g_es.cull = pe->cull;
        g_es.has_cull = 1u;
    }
    // SPVC_COMPILER_OPTION_FLIP_VERTEX_Y flips Vulkan CCW front-facing triangles to CW.
    if (!g_es.has_winding || g_es.winding != MTLWindingClockwise) {
        [g_enc setFrontFacingWinding:MTLWindingClockwise];
        g_es.winding = MTLWindingClockwise;
        g_es.has_winding = 1u;
    }

    // Sync any desired bindings used by the new pipeline's stages that differ from encoder state.
    uint32_t m = g_es.want_ubo_vs_mask & pe->vs_buf_mask;
    while (m) {
        uint32_t sl = (uint32_t)__builtin_ctz(m);
        m &= m - 1u;
        bind_vs_buf(sl, g_es.want_ubo_buf[sl], g_es.want_ubo_off[sl]);
    }
    m = g_es.want_ubo_fs_mask & pe->fs_buf_mask;
    while (m) {
        uint32_t sl = (uint32_t)__builtin_ctz(m);
        m &= m - 1u;
        bind_fs_buf(sl, g_es.want_ubo_buf[sl], g_es.want_ubo_off[sl]);
    }
    m = g_es.want_tex_mask & pe->vs_tex_mask;
    while (m) {
        uint32_t sl = (uint32_t)__builtin_ctz(m);
        m &= m - 1u;
        bind_vs_tex(sl, g_es.want_tex[sl]);
    }
    m = g_es.want_tex_mask & pe->fs_tex_mask;
    while (m) {
        uint32_t sl = (uint32_t)__builtin_ctz(m);
        m &= m - 1u;
        bind_fs_tex(sl, g_es.want_tex[sl]);
    }
    m = g_es.want_samp_mask & pe->vs_samp_mask;
    while (m) {
        uint32_t sl = (uint32_t)__builtin_ctz(m);
        m &= m - 1u;
        bind_vs_samp(sl, g_es.want_samp[sl]);
    }
    m = g_es.want_samp_mask & pe->fs_samp_mask;
    while (m) {
        uint32_t sl = (uint32_t)__builtin_ctz(m);
        m &= m - 1u;
        bind_fs_samp(sl, g_es.want_samp[sl]);
    }
    if (g_es.pc_len > 0u) {
        const uint32_t pc_bit = 1u << MSYS_MTL_PUSH_CONST_SLOT;
        if ((pe->vs_buf_mask & pc_bit) && g_es.vs_pc_seq != g_es.pc_seq) {
            [g_enc setVertexBytes:g_es.pc_data length:(NSUInteger)g_es.pc_len atIndex:MSYS_MTL_PUSH_CONST_SLOT];
            g_es.vs_pc_seq = g_es.pc_seq;
        }
        if ((pe->fs_buf_mask & pc_bit) && g_es.fs_pc_seq != g_es.pc_seq) {
            [g_enc setFragmentBytes:g_es.pc_data length:(NSUInteger)g_es.pc_len atIndex:MSYS_MTL_PUSH_CONST_SLOT];
            g_es.fs_pc_seq = g_es.pc_seq;
        }
    }

    g_bound_pipe = pe;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_uniform_buffer(uint32_t slot, uint64_t buf_id, uint64_t off, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (slot >= MSYS_MTL_PUSH_CONST_SLOT || (off & 255u) != 0) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlBufEntry *e = (MsysMtlBufEntry *)slot_get(&g_bufs, buf_id);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e->usage & MSYS_MTL_BUF_UNIFORM) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e->size || len > e->size - off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    uint32_t bit = 1u << slot;
    g_es.want_ubo_buf[slot] = e->buf;
    g_es.want_ubo_off[slot] = off;
    g_es.want_ubo_vs_mask |= bit;
    g_es.want_ubo_fs_mask |= bit;
    MsysMtlPipeEntry *pe = g_bound_pipe;
    if (!pe || (pe->vs_buf_mask & bit)) bind_vs_buf(slot, e->buf, off);
    if (!pe || (pe->fs_buf_mask & bit)) bind_fs_buf(slot, e->buf, off);
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_texel_buffer(uint32_t slot, uint64_t buf_id, uint64_t off, uint64_t len, uint32_t fmt) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    MsysMtlBufEntry *e = (MsysMtlBufEntry *)slot_get(&g_bufs, buf_id);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e->usage & MSYS_MTL_BUF_TEXEL_BUFFER) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e->size || len > e->size - off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;

    void *tb_ptr = NULL;
    uint32_t victim = 0u;
    uint32_t best_age = 0u;
    int found_empty = 0;
    uint32_t clk = e->tb_clock;
    for (uint32_t i = 0; i < MSYS_TB_CACHE_SLOTS; i++) {
        MsysTbCacheSlot *cs = &e->tb[i];
        if (!cs->tex) {
            if (!found_empty) { victim = i; found_empty = 1; }
            continue;
        }
        if (cs->off == off && cs->len == len && cs->fmt == fmt) {
            cs->stamp = ++e->tb_clock;
            if (e->tb_clock == 0u) cs->stamp = ++e->tb_clock;
            tb_ptr = cs->tex;
            break;
        }
        if (!found_empty) {
            uint32_t age = clk - cs->stamp;
            if (age >= best_age) { best_age = age; victim = i; }
        }
    }

    if (!tb_ptr) {
        @autoreleasepool {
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
            if (off + row > e->alloc_size) {
                NSUInteger avail = (NSUInteger)(e->alloc_size - off);
                row = (align > 1) ? (avail & ~(align - 1)) : avail;
                if (row < bpp) row = raw_row;
                td.width = row / bpp;
            }
            __unsafe_unretained id<MTLBuffer> buf = (__bridge __unsafe_unretained id<MTLBuffer>)e->buf;
            id<MTLTexture> tb = [buf newTextureWithDescriptor:td offset:(NSUInteger)off bytesPerRow:row];
            if (!tb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
            MsysTbCacheSlot *vs = &e->tb[victim];
            if (vs->tex) {
                // Keep evicted view alive until in-flight command buffers finish (also avoids ABA).
                defer_release(vs->tex, free_objc_ref);
            }
            tb_ptr = (void *)CFBridgingRetain(tb);
            vs->tex = tb_ptr;
            vs->off = off;
            vs->len = len;
            vs->fmt = fmt;
            vs->stamp = ++e->tb_clock;
            if (e->tb_clock == 0u) vs->stamp = ++e->tb_clock;
        }
    }

    if (slot < MSYS_MAX_SHADOW_TEX) {
        uint32_t bit = 1u << slot;
        g_es.want_tex[slot] = tb_ptr;
        g_es.want_tex_mask |= bit;
        MsysMtlPipeEntry *pe = g_bound_pipe;
        if (!pe || (pe->vs_tex_mask & bit)) bind_vs_tex(slot, tb_ptr);
        if (!pe || (pe->fs_tex_mask & bit)) bind_fs_tex(slot, tb_ptr);
    } else {
        __unsafe_unretained id<MTLTexture> tb = (__bridge __unsafe_unretained id<MTLTexture>)tb_ptr;
        [g_enc setVertexTexture:tb atIndex:slot];
        [g_enc setFragmentTexture:tb atIndex:slot];
    }
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_uniform_texture(uint32_t slot, uint64_t view_id, uint64_t sampler_id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    MsysMtlTexEntry *ve = (MsysMtlTexEntry *)slot_get(&g_views, view_id);
    void *ss_ptr = slot_get(&g_samplers, sampler_id);
    if (!ve || !ss_ptr) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((ve->usage & MSYS_MTL_TEX_BINDING) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (slot < MSYS_MAX_SHADOW_TEX) {
        uint32_t bit = 1u << slot;
        g_es.want_tex[slot] = ve->tex;
        g_es.want_tex_mask |= bit;
        g_es.want_samp[slot] = ss_ptr;
        g_es.want_samp_mask |= bit;
        MsysMtlPipeEntry *pe = g_bound_pipe;
        if (!pe || (pe->vs_tex_mask & bit)) bind_vs_tex(slot, ve->tex);
        if (!pe || (pe->fs_tex_mask & bit)) bind_fs_tex(slot, ve->tex);
        if (!pe || (pe->vs_samp_mask & bit)) bind_vs_samp(slot, ss_ptr);
        if (!pe || (pe->fs_samp_mask & bit)) bind_fs_samp(slot, ss_ptr);
    } else {
        __unsafe_unretained id<MTLTexture> t = (__bridge __unsafe_unretained id<MTLTexture>)ve->tex;
        __unsafe_unretained id<MTLSamplerState> ss = (__bridge __unsafe_unretained id<MTLSamplerState>)ss_ptr;
        [g_enc setVertexTexture:t atIndex:slot];
        [g_enc setFragmentTexture:t atIndex:slot];
        [g_enc setVertexSamplerState:ss atIndex:slot];
        [g_enc setFragmentSamplerState:ss atIndex:slot];
    }
    return MSYS_MTL_OK;
}

int32_t msys_mtl_push_constants(const void *data, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (!data || len == 0 || len > MSYS_MTL_MAX_PUSH_CONST || (len & 3u) != 0) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlPipeEntry *pe = g_bound_pipe;
    if (pe && len > pe->push_const_bytes) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    memcpy(g_es.pc_data, data, (size_t)len);
    g_es.pc_len = (uint32_t)len;
    uint32_t seq = ++g_es.pc_seq;
    if (seq == 0u) { seq = 1u; g_es.pc_seq = 1u; g_es.vs_pc_seq = 0u; g_es.fs_pc_seq = 0u; }
    const uint32_t pc_bit = 1u << MSYS_MTL_PUSH_CONST_SLOT;
    if (!pe || (pe->vs_buf_mask & pc_bit)) {
        [g_enc setVertexBytes:data length:(NSUInteger)len atIndex:MSYS_MTL_PUSH_CONST_SLOT];
        g_es.vs_pc_seq = seq;
    }
    if (!pe || (pe->fs_buf_mask & pc_bit)) {
        [g_enc setFragmentBytes:data length:(NSUInteger)len atIndex:MSYS_MTL_PUSH_CONST_SLOT];
        g_es.fs_pc_seq = seq;
    }
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_viewport(int32_t x, int32_t y, uint32_t w, uint32_t h) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (w == 0 || h == 0) return MSYS_MTL_ERR_INVALID_ARG;
    MTLViewport vp = { (double)x, (double)y, (double)w, (double)h, 0.0, 1.0 };
    if (g_es.has_vp && g_es.vp.originX == vp.originX && g_es.vp.originY == vp.originY
        && g_es.vp.width == vp.width && g_es.vp.height == vp.height) {
        return MSYS_MTL_OK;
    }
    [g_enc setViewport:vp];
    g_es.vp = vp;
    g_es.has_vp = 1u;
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
    if (g_es.has_scissor && g_es.scissor.x == sr.x && g_es.scissor.y == sr.y
        && g_es.scissor.width == sr.width && g_es.scissor.height == sr.height) {
        return MSYS_MTL_OK;
    }
    [g_enc setScissorRect:sr];
    g_es.scissor = sr;
    g_es.has_scissor = 1u;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_disable_scissor(void) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (g_es.has_scissor && g_es.scissor.x == g_pass_area.x && g_es.scissor.y == g_pass_area.y
        && g_es.scissor.width == g_pass_area.width && g_es.scissor.height == g_pass_area.height) {
        return MSYS_MTL_OK;
    }
    [g_enc setScissorRect:g_pass_area];
    g_es.scissor = g_pass_area;
    g_es.has_scissor = 1u;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_vertex_buffer(uint32_t slot, uint64_t buf_id, uint64_t off, uint64_t len) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (slot >= MSYS_MTL_PUSH_CONST_SLOT) return MSYS_MTL_ERR_INVALID_ARG;
    if (buf_id == 0u) {
        g_es.want_ubo_vs_mask &= ~(1u << slot);
        bind_vs_buf(slot, NULL, 0u);
        return MSYS_MTL_OK;
    }
    MsysMtlBufEntry *e = (MsysMtlBufEntry *)slot_get(&g_bufs, buf_id);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e->usage & MSYS_MTL_BUF_VERTEX) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e->size || len > e->size - off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    g_es.want_ubo_vs_mask &= ~(1u << slot);
    bind_vs_buf(slot, e->buf, off);
    return MSYS_MTL_OK;
}

int32_t msys_mtl_set_index_buffer(uint64_t buf_id, uint32_t index_type) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (index_type > 1u) return MSYS_MTL_ERR_INVALID_ARG;
    MsysMtlBufEntry *e = (MsysMtlBufEntry *)slot_get(&g_bufs, buf_id);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e->usage & MSYS_MTL_BUF_INDEX) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    g_bound_ibo = e->buf;
    g_bound_ibo_len = e->size;
    g_bound_index_type = index_type == 0u ? MTLIndexTypeUInt16 : MTLIndexTypeUInt32;
    return MSYS_MTL_OK;
}

// ---------------------------------------------------------------------------
// Draw & multi-draw commands
// ---------------------------------------------------------------------------

int32_t msys_mtl_draw(uint32_t vertex_count, uint32_t instance_count, uint32_t first_vertex, uint32_t first_instance) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    MsysMtlPipeEntry *pe = g_bound_pipe;
    if (!pe) return MSYS_MTL_ERR_INVALID_ARG;
    if (vertex_count == 0u || instance_count == 0u) return MSYS_MTL_OK;
    if (pe->is_fan) {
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
                if (g_fan_ibo) {
                    defer_release((void *)CFBridgingRetain(g_fan_ibo), free_objc_ref);
                }
                g_fan_ibo = fib;
                g_fan_tris = cap;
            }
        }
        g_imp_draw_idx(g_enc, g_sel_draw_idx, MTLPrimitiveTypeTriangle, tris * 3u, MTLIndexTypeUInt32,
                       g_fan_ibo, 0, instance_count, (NSInteger)first_vertex, first_instance);
        return MSYS_MTL_OK;
    }
    g_imp_draw(g_enc, g_sel_draw, pe->prim, first_vertex, vertex_count, instance_count, first_instance);
    return MSYS_MTL_OK;
}

int32_t msys_mtl_draw_indexed(uint32_t index_count, uint32_t instance_count, uint32_t first_index, int32_t vertex_offset, uint32_t first_instance) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    MsysMtlPipeEntry *pe = g_bound_pipe;
    if (!pe || !g_bound_ibo) return MSYS_MTL_ERR_INVALID_ARG;
    if (index_count == 0u || instance_count == 0u) return MSYS_MTL_OK;
    __unsafe_unretained id<MTLBuffer> ibo = (__bridge __unsafe_unretained id<MTLBuffer>)g_bound_ibo;
    NSUInteger stride = g_bound_index_type == MTLIndexTypeUInt16 ? 2u : 4u;
    if (pe->is_fan) {
        if (index_count < 3u) return MSYS_MTL_OK;
        uint64_t ibo_elems = g_bound_ibo_len / (uint64_t)stride;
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
            const uint8_t *base = (const uint8_t *)ibo.contents + (NSUInteger)first_index * stride;
            if (stride == 2u) {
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
            g_imp_draw_idx(g_enc, g_sel_draw_idx, MTLPrimitiveTypeTriangle, out_cnt, MTLIndexTypeUInt32,
                           fib, 0, instance_count, vertex_offset, first_instance);
            defer_release((void *)CFBridgingRetain(fib), free_objc_ref);
        }
        return MSYS_MTL_OK;
    }
    g_imp_draw_idx(g_enc, g_sel_draw_idx, pe->prim, index_count, g_bound_index_type,
                   ibo, (NSUInteger)first_index * stride, instance_count, vertex_offset, first_instance);
    return MSYS_MTL_OK;
}

int32_t msys_mtl_multi_draw(const uint32_t *cmds, uint32_t instance_count, uint32_t first_instance, uint32_t draw_count) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    MsysMtlPipeEntry *pe = g_bound_pipe;
    if (!pe || (draw_count > 0u && !cmds)) return MSYS_MTL_ERR_INVALID_ARG;
    if (draw_count == 0u || instance_count == 0u) return MSYS_MTL_OK;
    if (pe->is_fan) {
        for (uint32_t i = 0; i < draw_count; i++) {
            uint32_t fv = cmds[(size_t)i * 2u + 0u];
            uint32_t vc = cmds[(size_t)i * 2u + 1u];
            int32_t rc = msys_mtl_draw(vc, instance_count, fv, first_instance);
            if (rc != MSYS_MTL_OK) return rc;
        }
        return MSYS_MTL_OK;
    }
    __unsafe_unretained id enc = g_enc;
    SEL sel = g_sel_draw;
    MsysDrawFn fn = g_imp_draw;
    MTLPrimitiveType prim = pe->prim;
    for (uint32_t i = 0; i < draw_count; i++) {
        uint32_t fv = cmds[(size_t)i * 2u + 0u];
        uint32_t vc = cmds[(size_t)i * 2u + 1u];
        if (vc == 0u) continue;
        fn(enc, sel, prim, fv, vc, instance_count, first_instance);
    }
    return MSYS_MTL_OK;
}

int32_t msys_mtl_multi_draw_indexed(const uint32_t *cmds, uint32_t instance_count, uint32_t first_instance, uint32_t draw_count) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    MsysMtlPipeEntry *pe = g_bound_pipe;
    if (!pe || !g_bound_ibo || (draw_count > 0u && !cmds)) return MSYS_MTL_ERR_INVALID_ARG;
    if (draw_count == 0u || instance_count == 0u) return MSYS_MTL_OK;
    if (pe->is_fan) {
        for (uint32_t i = 0; i < draw_count; i++) {
            uint32_t fi = cmds[(size_t)i * 3u + 0u];
            uint32_t ic = cmds[(size_t)i * 3u + 1u];
            int32_t vo = (int32_t)cmds[(size_t)i * 3u + 2u];
            int32_t rc = msys_mtl_draw_indexed(ic, instance_count, fi, vo, first_instance);
            if (rc != MSYS_MTL_OK) return rc;
        }
        return MSYS_MTL_OK;
    }
    __unsafe_unretained id enc = g_enc;
    __unsafe_unretained id<MTLBuffer> ibo = (__bridge __unsafe_unretained id<MTLBuffer>)g_bound_ibo;
    SEL sel = g_sel_draw_idx;
    MsysDrawIdxFn fn = g_imp_draw_idx;
    MTLPrimitiveType prim = pe->prim;
    MTLIndexType itype = g_bound_index_type;
    NSUInteger stride = itype == MTLIndexTypeUInt16 ? 2u : 4u;
    for (uint32_t i = 0; i < draw_count; i++) {
        uint32_t fi = cmds[(size_t)i * 3u + 0u];
        uint32_t ic = cmds[(size_t)i * 3u + 1u];
        if (ic == 0u) continue;
        int32_t vo = (int32_t)cmds[(size_t)i * 3u + 2u];
        fn(enc, sel, prim, ic, itype, ibo, (NSUInteger)fi * stride, instance_count, vo, first_instance);
    }
    return MSYS_MTL_OK;
}

int32_t msys_mtl_draw_indirect(uint64_t args_buf, uint64_t off, uint64_t len, uint32_t draw_count) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    MsysMtlPipeEntry *pe = g_bound_pipe;
    if (!pe || (off & 3u) != 0) return MSYS_MTL_ERR_INVALID_ARG;
    if (pe->is_fan) return MSYS_MTL_ERR_UNSUPPORTED;
    MsysMtlBufEntry *e = (MsysMtlBufEntry *)slot_get(&g_bufs, args_buf);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e->usage & MSYS_MTL_BUF_INDIRECT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e->size || len > e->size - off || (uint64_t)draw_count * 16u > len) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    if (draw_count == 0u) return MSYS_MTL_OK;
    __unsafe_unretained id enc = g_enc;
    __unsafe_unretained id<MTLBuffer> ab = (__bridge __unsafe_unretained id<MTLBuffer>)e->buf;
    SEL sel = g_sel_draw_ind;
    MsysDrawIndFn fn = g_imp_draw_ind;
    MTLPrimitiveType prim = pe->prim;
    NSUInteger cur = (NSUInteger)off;
    for (uint32_t i = 0; i < draw_count; i++, cur += 16u) {
        fn(enc, sel, prim, ab, cur);
    }
    return MSYS_MTL_OK;
}

int32_t msys_mtl_draw_indexed_indirect(uint64_t args_buf, uint64_t off, uint64_t len, uint32_t draw_count) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    MsysMtlPipeEntry *pe = g_bound_pipe;
    if (!pe || !g_bound_ibo || (off & 3u) != 0) return MSYS_MTL_ERR_INVALID_ARG;
    if (pe->is_fan) return MSYS_MTL_ERR_UNSUPPORTED;
    MsysMtlBufEntry *e = (MsysMtlBufEntry *)slot_get(&g_bufs, args_buf);
    if (!e) return MSYS_MTL_ERR_INVALID_HANDLE;
    if ((e->usage & MSYS_MTL_BUF_INDIRECT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
    if (off > e->size || len > e->size - off || (uint64_t)draw_count * 20u > len) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
    if (draw_count == 0u) return MSYS_MTL_OK;
    // Do not read indirect args on the CPU to skip zero-count draws: the buffer may have
    // been populated by an earlier blit/compute command in the same uncommitted cmdbuf.
    __unsafe_unretained id enc = g_enc;
    __unsafe_unretained id<MTLBuffer> ibo = (__bridge __unsafe_unretained id<MTLBuffer>)g_bound_ibo;
    __unsafe_unretained id<MTLBuffer> ab = (__bridge __unsafe_unretained id<MTLBuffer>)e->buf;
    SEL sel = g_sel_draw_idx_ind;
    MsysDrawIdxIndFn fn = g_imp_draw_idx_ind;
    MTLPrimitiveType prim = pe->prim;
    MTLIndexType itype = g_bound_index_type;
    NSUInteger cur = (NSUInteger)off;
    for (uint32_t i = 0; i < draw_count; i++, cur += 20u) {
        fn(enc, sel, prim, itype, ibo, 0, ab, cur);
    }
    return MSYS_MTL_OK;
}

// ---------------------------------------------------------------------------
// Submission, coalesced fences, GPU stats, and CAMetalLayer presentation
// ---------------------------------------------------------------------------

uint64_t msys_mtl_current_submit_index(void) {
    return g_dev ? g_cur_submit_idx : 0u;
}

uint64_t msys_mtl_acquire_fence(void) {
    if (!g_dev || g_enc) return 0u;
    g_cur_submit_needs_signal = 1u;
    return g_cur_submit_idx;
}

uint64_t msys_mtl_signaled_value(void) {
    return g_event ? (uint64_t)g_event.signaledValue : 0u;
}

int32_t msys_mtl_submit(void) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        int32_t frc = flush_pending_clears(0);
        if (frc != MSYS_MTL_OK) return frc;
        end_blit_enc();

        if (!g_cmd && !g_cur_submit_needs_signal && !g_cur_submit_has_deferred) {
            reap_inflight_and_deferred(0);
            return MSYS_MTL_OK;
        }

        id<MTLCommandBuffer> cb = ensure_cmd();
        if (!cb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        uint64_t sub_idx = g_cur_submit_idx;

        // Reap completed CBs; if the 64-deep ring slot is still busy, drain it so we
        // never drop tracking or exceed MTLCommandQueue's default 64-CB capacity.
        reap_inflight_and_deferred(0);
        id<MTLCommandBuffer> old_cb = nil;
        os_unfair_lock_lock(&g_lock);
        MsysInFlightCb *slot = &g_inflight[sub_idx % MSYS_INFLIGHT_RING];
        if (slot->cb) old_cb = (__bridge id<MTLCommandBuffer>)slot->cb;
        os_unfair_lock_unlock(&g_lock);
        if (old_cb) {
            if (old_cb.status < MTLCommandBufferStatusCompleted) [old_cb waitUntilCompleted];
            old_cb = nil;
            reap_inflight_and_deferred(0);
        }

        [cb encodeSignalEvent:g_event value:sub_idx];

        const int record_stats = (g_gpu_stats_on == 1);
        [cb addCompletedHandler:^(id<MTLCommandBuffer> done_cb) {
            MTLCommandBufferStatus st = done_cb.status;
            if (st == MTLCommandBufferStatusError) {
                record_fault(sub_idx, done_cb);
            } else if (record_stats && st == MTLCommandBufferStatusCompleted) {
                double gs = done_cb.GPUStartTime;
                double ge = done_cb.GPUEndTime;
                if (ge > gs && gs > 0.0) {
                    double ms = (ge - gs) * 1000.0;
                    os_unfair_lock_lock(&g_lock);
                    g_gpu_stats_n++;
                    g_gpu_stats_sum_ms += ms;
                    if (ms < g_gpu_stats_min_ms) g_gpu_stats_min_ms = ms;
                    if (ms > g_gpu_stats_max_ms) g_gpu_stats_max_ms = ms;
                    os_unfair_lock_unlock(&g_lock);
                }
            }
        }];

        os_unfair_lock_lock(&g_lock);
        slot->submit_idx = sub_idx;
        slot->cb = (void *)CFBridgingRetain(cb);
        g_last_committed_idx = sub_idx;
        g_cur_submit_idx = sub_idx + 1u;
        g_cmd_active = 0u;
        g_cur_submit_needs_signal = 0u;
        g_cur_submit_has_deferred = 0u;
        os_unfair_lock_unlock(&g_lock);

        g_cmd = nil;
        [cb commit];
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_create_fence(uint64_t *out_id) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
    if (!out_id) return MSYS_MTL_ERR_INVALID_ARG;
    g_cur_submit_needs_signal = 1u;
    *out_id = g_cur_submit_idx;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_wait_fence(uint64_t target, uint64_t timeout_ns, int32_t *out_signaled) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (!out_signaled) return MSYS_MTL_ERR_INVALID_ARG;
        if (target == 0u || target > g_cur_submit_idx) return MSYS_MTL_ERR_INVALID_HANDLE;

        uint64_t fault = atomic_load_explicit(&g_fault_submit_idx, memory_order_acquire);
        if (fault != 0u && fault <= target) {
            *out_signaled = 0;
            return MSYS_MTL_ERR_GPU_FAULT;
        }
        if ((uint64_t)g_event.signaledValue >= target) {
            reap_inflight_and_deferred(0);
            *out_signaled = 1;
            return MSYS_MTL_OK;
        }
        if (timeout_ns == 0u) {
            *out_signaled = 0;
            return MSYS_MTL_OK;
        }
        if (target == g_cur_submit_idx) {
            if (g_enc) {
                set_err(@"Cannot wait on a fence for the current submit while a render pass is active");
                *out_signaled = 0;
                return MSYS_MTL_ERR_PASS_ACTIVE;
            }
            g_cur_submit_needs_signal = 1u;
            int32_t src = msys_mtl_submit();
            if (src != MSYS_MTL_OK) {
                *out_signaled = 0;
                return src;
            }
        }

        id<MTLCommandBuffer> cb = nil;
        os_unfair_lock_lock(&g_lock);
        MsysInFlightCb *slot = &g_inflight[target % MSYS_INFLIGHT_RING];
        if (slot->submit_idx == target && slot->cb) {
            cb = (__bridge id<MTLCommandBuffer>)slot->cb;
        }
        os_unfair_lock_unlock(&g_lock);

        if ((uint64_t)g_event.signaledValue < target) {
            if (@available(macOS 15.0, *)) {
                if (timeout_ns < (1ULL << 50)) {
                    uint64_t rem_ms = (timeout_ns + 999999ULL) / 1000000ULL;
                    if (rem_ms == 0ULL) rem_ms = 1ULL;
                    while (rem_ms > 0ULL) {
                        uint64_t step = rem_ms > 50ULL ? 50ULL : rem_ms;
                        if ([g_event waitUntilSignaledValue:target timeoutMS:step]) break;
                        if ((uint64_t)g_event.signaledValue >= target) break;
                        fault = atomic_load_explicit(&g_fault_submit_idx, memory_order_acquire);
                        if ((fault != 0u && fault <= target) || (cb && cb.status == MTLCommandBufferStatusError)) break;
                        rem_ms -= step;
                    }
                } else if (cb) {
                    [cb waitUntilCompleted];
                } else {
                    while ((uint64_t)g_event.signaledValue < target) {
                        if ([g_event waitUntilSignaledValue:target timeoutMS:50ULL]) break;
                        fault = atomic_load_explicit(&g_fault_submit_idx, memory_order_acquire);
                        if (fault != 0u && fault <= target) break;
                    }
                }
            } else if (cb) {
                [cb waitUntilCompleted];
            }
        }

        if (cb && cb.status == MTLCommandBufferStatusError) {
            record_fault(target, cb);
            cb = nil;
            reap_inflight_and_deferred(0);
            *out_signaled = 0;
            return MSYS_MTL_ERR_GPU_FAULT;
        }
        fault = atomic_load_explicit(&g_fault_submit_idx, memory_order_acquire);
        if (fault != 0u && fault <= target) {
            cb = nil;
            reap_inflight_and_deferred(0);
            *out_signaled = 0;
            return MSYS_MTL_ERR_GPU_FAULT;
        }
        int32_t sig = ((uint64_t)g_event.signaledValue >= target) ? 1 : 0;
        cb = nil;
        if (sig) reap_inflight_and_deferred(0);
        *out_signaled = sig;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_destroy_fence(uint64_t target) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (target == 0u || target > g_cur_submit_idx) return MSYS_MTL_ERR_INVALID_HANDLE;
        return MSYS_MTL_OK;
    }
}

void msys_mtl_reset_gpu_stats(void) {
    os_unfair_lock_lock(&g_lock);
    g_gpu_stats_n = 0u;
    g_gpu_stats_sum_ms = 0.0;
    g_gpu_stats_min_ms = 1e30;
    g_gpu_stats_max_ms = 0.0;
    os_unfair_lock_unlock(&g_lock);
}

void msys_mtl_get_gpu_stats(uint64_t *out_n, double *out_avg_ms, double *out_min_ms, double *out_max_ms) {
    os_unfair_lock_lock(&g_lock);
    uint64_t n = g_gpu_stats_n;
    double sum = g_gpu_stats_sum_ms;
    double mn = g_gpu_stats_min_ms;
    double mx = g_gpu_stats_max_ms;
    os_unfair_lock_unlock(&g_lock);
    if (out_n) *out_n = n;
    if (out_avg_ms) *out_avg_ms = n > 0u ? (sum / (double)n) : 0.0;
    if (out_min_ms) *out_min_ms = n > 0u ? mn : 0.0;
    if (out_max_ms) *out_max_ms = n > 0u ? mx : 0.0;
}

void msys_mtl_debug_counters(uint64_t *out_blit_encs, uint64_t *out_clear_encs, uint64_t *out_clears_absorbed) {
    if (out_blit_encs) *out_blit_encs = g_stat_blit_encs;
    if (out_clear_encs) *out_clear_encs = g_stat_clear_encs;
    if (out_clears_absorbed) *out_clears_absorbed = g_stat_clears_absorbed;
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
        // Always presented via g_blit_pso render pass (never blitted/read back),
        // keeping the drawable eligible for lossless framebuffer compression.
        layer.framebufferOnly = YES;
        layer.displaySyncEnabled = vsync ? YES : NO;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_present_layer(void *ca_metal_layer, uint64_t src_tex_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        if (!ca_metal_layer) return MSYS_MTL_ERR_INVALID_ARG;
        MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, src_tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te->usage & MSYS_MTL_TEX_BINDING) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        id<MTLTexture> src_tex = (__bridge id<MTLTexture>)te->tex;

        if (g_cmd || g_pending_clear_count > 0u || g_cur_submit_needs_signal) {
            int32_t src = msys_mtl_submit();
            if (src != MSYS_MTL_OK) return src;
        }
        CAMetalLayer *layer = (__bridge CAMetalLayer *)ca_metal_layer;
        id<CAMetalDrawable> drawable = [layer nextDrawable];
        if (!drawable) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        MTLPixelFormat dfmt = drawable.texture.pixelFormat;
        if (!g_blit_pso || g_blit_pso_fmt != dfmt) {
            NSString *msl = @"#include <metal_stdlib>\nusing namespace metal;\n"
                "struct O { float4 p [[position]]; float2 uv; };\n"
                "vertex O bvs(uint i [[vertex_id]]) {\n"
                "  float2 p = float2((i == 1) ? 3.0 : -1.0, (i == 2) ? 3.0 : -1.0);\n"
                "  O o; o.p = float4(p, 0.0, 1.0); o.uv = float2((p.x + 1.0) * 0.5, (p.y + 1.0) * 0.5); return o;\n"
                "}\n"
                "fragment float4 bfs(O in [[stage_in]], texture2d<float> t [[texture(0)]], sampler s [[sampler(0)]]) {\n"
                "  return t.sample(s, in.uv);\n"
                "}\n";
            NSError *err = nil;
            id<MTLLibrary> bl = [g_dev newLibraryWithSource:msl options:nil error:&err];
            if (!bl) { set_err(err.localizedDescription); return MSYS_MTL_ERR_SHADER_COMPILE; }
            MTLRenderPipelineDescriptor *bpd = [MTLRenderPipelineDescriptor new];
            bpd.vertexFunction = [bl newFunctionWithName:@"bvs"];
            bpd.fragmentFunction = [bl newFunctionWithName:@"bfs"];
            bpd.colorAttachments[0].pixelFormat = dfmt;
            g_blit_pso = [g_dev newRenderPipelineStateWithDescriptor:bpd error:&err];
            if (!g_blit_pso) { set_err(err.localizedDescription); return MSYS_MTL_ERR_SHADER_COMPILE; }
            g_blit_pso_fmt = dfmt;
            if (!g_blit_samp) {
                MTLSamplerDescriptor *sd = [MTLSamplerDescriptor new];
                sd.minFilter = MTLSamplerMinMagFilterNearest;
                sd.magFilter = MTLSamplerMinMagFilterNearest;
                g_blit_samp = [g_dev newSamplerStateWithDescriptor:sd];
            }
        }
        // Use a retained command buffer for the 1-triangle present pass so Metal
        // retains drawable.texture and src_tex until presentation finishes.
        id<MTLCommandBuffer> pcb = [g_queue commandBuffer];
        if (!pcb) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        MTLRenderPassDescriptor *rpd = [MTLRenderPassDescriptor renderPassDescriptor];
        rpd.colorAttachments[0].texture = drawable.texture;
        rpd.colorAttachments[0].loadAction = MTLLoadActionDontCare;
        rpd.colorAttachments[0].storeAction = MTLStoreActionStore;
        id<MTLRenderCommandEncoder> re = [pcb renderCommandEncoderWithDescriptor:rpd];
        if (!re) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        [re setRenderPipelineState:g_blit_pso];
        [re setFragmentTexture:src_tex atIndex:0];
        [re setFragmentSamplerState:g_blit_samp atIndex:0];
        [re drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
        [re endEncoding];
        [pcb presentDrawable:drawable];
        [pcb commit];
        return MSYS_MTL_OK;
    }
}

// ---------------------------------------------------------------------------
// MRHI v1 binary command-stream replay
// ---------------------------------------------------------------------------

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

// ---------------------------------------------------------------------------
// Stencil, depth bias, clears, and coalesced texture/buffer copies
// ---------------------------------------------------------------------------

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
        MsysMtlPipeEntry *pe = (MsysMtlPipeEntry *)slot_get(&g_pipes, pipe_id);
        if (!pe) return MSYS_MTL_ERR_INVALID_HANDLE;
        MTLStencilDescriptor *fs = make_stencil_desc(front);
        MTLStencilDescriptor *bs = make_stencil_desc(back);
        if (!fs || !bs) return MSYS_MTL_ERR_INVALID_ARG;
        MTLDepthStencilDescriptor *dsd = [MTLDepthStencilDescriptor new];
        dsd.depthCompareFunction = pe->depth_cmp;
        dsd.depthWriteEnabled = pe->depth_write ? YES : NO;
        dsd.frontFaceStencil = fs;
        dsd.backFaceStencil = bs;
        id<MTLDepthStencilState> dss = [g_dev newDepthStencilStateWithDescriptor:dsd];
        if (!dss) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        void *old_dss = pe->dss;
        pe->dss = (void *)CFBridgingRetain(dss);
        pe->has_stencil = 1u;
        pe->stencil_ref_front = front->reference & 0xFFu;
        pe->stencil_ref_back = back->reference & 0xFFu;
        if (old_dss) defer_release(old_dss, free_objc_ref);
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_set_depth_bias(float depth_bias, float slope_scale, float clamp) {
    if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
    if (!g_enc) return MSYS_MTL_ERR_NO_ACTIVE_PASS;
    if (g_es.has_bias && g_es.bias_c == depth_bias && g_es.bias_s == slope_scale && g_es.bias_clamp == clamp) {
        return MSYS_MTL_OK;
    }
    [g_enc setDepthBias:depth_bias slopeScale:slope_scale clamp:clamp];
    g_es.bias_c = depth_bias;
    g_es.bias_s = slope_scale;
    g_es.bias_clamp = clamp;
    g_es.has_bias = 1u;
    return MSYS_MTL_OK;
}

int32_t msys_mtl_clear_color_texture(uint64_t tex_id, float r, float g, float b, float a) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te->usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        int dep = 0, stn = 0;
        map_format(te->format, NULL, &dep, &stn);
        if (dep || stn) return MSYS_MTL_ERR_INVALID_ARG;
        if (te->mips > 1u) {
            const float rgba[4] = { r, g, b, a };
            return emit_clear_all_mips(te, 1, rgba, 0, 0.0, 0, 0u);
        }
        int32_t rc = MSYS_MTL_OK;
        MsysPendingClear *pc = get_or_add_pending_clear(tex_id, &rc);
        if (!pc) return rc;
        pc->has_color = 1u;
        pc->rgba[0] = r; pc->rgba[1] = g; pc->rgba[2] = b; pc->rgba[3] = a;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_clear_depth_texture(uint64_t tex_id, double depth) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te->usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        int dep = 0;
        map_format(te->format, NULL, &dep, NULL);
        if (!dep) return MSYS_MTL_ERR_INVALID_ARG;
        if (te->mips > 1u) {
            return emit_clear_all_mips(te, 0, NULL, 1, depth, 0, 0u);
        }
        int32_t rc = MSYS_MTL_OK;
        MsysPendingClear *pc = get_or_add_pending_clear(tex_id, &rc);
        if (!pc) return rc;
        pc->has_depth = 1u;
        pc->depth = depth;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_clear_color_and_depth_textures(uint64_t color_tex_id, float r, float g, float b, float a,
                                                uint64_t depth_tex_id, double depth) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *ce = (MsysMtlTexEntry *)slot_get(&g_texs, color_tex_id);
        MsysMtlTexEntry *de = (MsysMtlTexEntry *)slot_get(&g_texs, depth_tex_id);
        if (!ce || !de) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((ce->usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0 || (de->usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) {
            return MSYS_MTL_ERR_MISSING_USAGE;
        }
        int cdep = 0, cstn = 0, ddep = 0;
        map_format(ce->format, NULL, &cdep, &cstn);
        map_format(de->format, NULL, &ddep, NULL);
        if (cdep || cstn || !ddep) return MSYS_MTL_ERR_INVALID_ARG;
        if (ce->mips == 1u && de->mips == 1u) {
            // Keep both in the same pending-clear batch so they combine into 1 encoder if flushed.
            if (g_pending_clear_count + 2u > MSYS_MAX_PENDING_CLEARS
                && (find_pending_clear(color_tex_id) < 0 || find_pending_clear(depth_tex_id) < 0)) {
                int32_t frc = flush_pending_clears(0);
                if (frc != MSYS_MTL_OK) return frc;
            }
            int32_t rc = MSYS_MTL_OK;
            MsysPendingClear *cpc = get_or_add_pending_clear(color_tex_id, &rc);
            if (!cpc) return rc;
            cpc->has_color = 1u;
            cpc->rgba[0] = r; cpc->rgba[1] = g; cpc->rgba[2] = b; cpc->rgba[3] = a;
            MsysPendingClear *dpc = get_or_add_pending_clear(depth_tex_id, &rc);
            if (!dpc) return rc;
            dpc->has_depth = 1u;
            dpc->depth = depth;
            return MSYS_MTL_OK;
        }
        int32_t rc = msys_mtl_clear_color_texture(color_tex_id, r, g, b, a);
        if (rc != MSYS_MTL_OK) return rc;
        return msys_mtl_clear_depth_texture(depth_tex_id, depth);
    }
}

int32_t msys_mtl_clear_stencil_texture(uint64_t tex_id, uint32_t stencil) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te->usage & MSYS_MTL_TEX_RENDER_ATTACHMENT) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        int stn = 0;
        map_format(te->format, NULL, NULL, &stn);
        if (!stn) return MSYS_MTL_ERR_INVALID_ARG;
        if (te->mips > 1u) {
            return emit_clear_all_mips(te, 0, NULL, 0, 0.0, 1, stencil);
        }
        int32_t rc = MSYS_MTL_OK;
        MsysPendingClear *pc = get_or_add_pending_clear(tex_id, &rc);
        if (!pc) return rc;
        pc->has_stencil = 1u;
        pc->stencil = stencil & 0xFFu;
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_copy_texture_to_buffer(uint64_t tex_id, uint64_t buf_id, uint64_t buf_off, uint32_t mip, uint32_t x, uint32_t y, uint32_t w, uint32_t h) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, tex_id);
        MsysMtlBufEntry *be = (MsysMtlBufEntry *)slot_get(&g_bufs, buf_id);
        if (!te || !be) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((te->usage & MSYS_MTL_TEX_COPY_SRC) == 0 || (be->usage & MSYS_MTL_BUF_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        if (mip >= te->mips || w == 0 || h == 0) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint32_t mw = mip_dim(te->width, mip), mh = mip_dim(te->height, mip), bpp = 0;
        map_format(te->format, &bpp, NULL, NULL);
        if (x > mw || w > mw - x || y > mh || h > mh - y) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint64_t row = (uint64_t)w * bpp;
        uint64_t total = row * h;
        if (buf_off > be->size || total > be->size - buf_off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        if (mip == 0u) {
            int32_t frc = flush_pending_clear_one(tex_id);
            if (frc != MSYS_MTL_OK) return frc;
        }
        id<MTLBlitCommandEncoder> blit = ensure_blit_enc();
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        __unsafe_unretained id<MTLTexture> src = (__bridge __unsafe_unretained id<MTLTexture>)te->tex;
        __unsafe_unretained id<MTLBuffer> dst = (__bridge __unsafe_unretained id<MTLBuffer>)be->buf;
        [blit copyFromTexture:src sourceSlice:0 sourceLevel:mip sourceOrigin:MTLOriginMake(x, y, 0)
                   sourceSize:MTLSizeMake(w, h, 1)
                     toBuffer:dst destinationOffset:(NSUInteger)buf_off
        destinationBytesPerRow:(NSUInteger)row destinationBytesPerImage:(NSUInteger)total];
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_copy_buffer_to_texture(uint64_t buf_id, uint64_t buf_off, uint32_t row_bytes, uint64_t tex_id, uint32_t mip, uint32_t layer, uint32_t x, uint32_t y, uint32_t w, uint32_t h) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlBufEntry *be = (MsysMtlBufEntry *)slot_get(&g_bufs, buf_id);
        MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, tex_id);
        if (!be || !te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((be->usage & MSYS_MTL_BUF_COPY_SRC) == 0 || (te->usage & MSYS_MTL_TEX_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        if (mip >= te->mips || layer >= te->layers || w == 0 || h == 0) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint32_t mw = mip_dim(te->width, mip), mh = mip_dim(te->height, mip), bpp = 0;
        map_format(te->format, &bpp, NULL, NULL);
        if (x > mw || w > mw - x || y > mh || h > mh - y) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint64_t row = row_bytes > 0 ? (uint64_t)row_bytes : (uint64_t)w * bpp;
        if (row < (uint64_t)w * bpp) return MSYS_MTL_ERR_INVALID_ARG;
        uint64_t total = row * h;
        uint64_t need = (uint64_t)(h - 1u) * row + (uint64_t)w * bpp;
        if (buf_off > be->size || need > be->size - buf_off) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        if (mip == 0u && layer == 0u) {
            if (x == 0u && y == 0u && w == mw && h == mh) {
                drop_pending_clear(tex_id);
            } else {
                int32_t frc = flush_pending_clear_one(tex_id);
                if (frc != MSYS_MTL_OK) return frc;
            }
        }
        id<MTLBlitCommandEncoder> blit = ensure_blit_enc();
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        __unsafe_unretained id<MTLBuffer> src = (__bridge __unsafe_unretained id<MTLBuffer>)be->buf;
        __unsafe_unretained id<MTLTexture> dst = (__bridge __unsafe_unretained id<MTLTexture>)te->tex;
        [blit copyFromBuffer:src sourceOffset:(NSUInteger)buf_off sourceBytesPerRow:(NSUInteger)row sourceBytesPerImage:(NSUInteger)total
                  sourceSize:MTLSizeMake(w, h, 1)
                   toTexture:dst destinationSlice:layer destinationLevel:mip destinationOrigin:MTLOriginMake(x, y, 0)];
        return MSYS_MTL_OK;
    }
}

int32_t msys_mtl_copy_texture_to_texture(uint64_t src_id, uint64_t dst_id, uint32_t mip, uint32_t sx, uint32_t sy, uint32_t dx, uint32_t dy, uint32_t w, uint32_t h) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *se = (MsysMtlTexEntry *)slot_get(&g_texs, src_id);
        MsysMtlTexEntry *de = (MsysMtlTexEntry *)slot_get(&g_texs, dst_id);
        if (!se || !de) return MSYS_MTL_ERR_INVALID_HANDLE;
        if ((se->usage & MSYS_MTL_TEX_COPY_SRC) == 0 || (de->usage & MSYS_MTL_TEX_COPY_DST) == 0) return MSYS_MTL_ERR_MISSING_USAGE;
        if (mip >= se->mips || mip >= de->mips || w == 0 || h == 0) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        uint32_t smw = mip_dim(se->width, mip), smh = mip_dim(se->height, mip);
        uint32_t dmw = mip_dim(de->width, mip), dmh = mip_dim(de->height, mip);
        if (sx > smw || w > smw - sx || sy > smh || h > smh - sy) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        if (dx > dmw || w > dmw - dx || dy > dmh || h > dmh - dy) return MSYS_MTL_ERR_OUT_OF_BOUNDS;
        if (mip == 0u) {
            int32_t frc = flush_pending_clear_one(src_id);
            if (frc != MSYS_MTL_OK) return frc;
            if (dst_id != src_id) {
                if (dx == 0u && dy == 0u && w == dmw && h == dmh) {
                    drop_pending_clear(dst_id);
                } else {
                    frc = flush_pending_clear_one(dst_id);
                    if (frc != MSYS_MTL_OK) return frc;
                }
            }
        }
        id<MTLBlitCommandEncoder> blit = ensure_blit_enc();
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        __unsafe_unretained id<MTLTexture> src = (__bridge __unsafe_unretained id<MTLTexture>)se->tex;
        __unsafe_unretained id<MTLTexture> dst = (__bridge __unsafe_unretained id<MTLTexture>)de->tex;
        [blit copyFromTexture:src sourceSlice:0 sourceLevel:mip sourceOrigin:MTLOriginMake(sx, sy, 0)
                   sourceSize:MTLSizeMake(w, h, 1)
                    toTexture:dst destinationSlice:0 destinationLevel:mip destinationOrigin:MTLOriginMake(dx, dy, 0)];
        return MSYS_MTL_OK;
    }
}

static int fmt_supports_mipgen(uint32_t fmt, id<MTLDevice> dev) {
    // Metal generateMipmapsForTexture: requires a color-renderable and filterable pixel format.
    switch (fmt) {
        case MSYS_MTL_FMT_R8_UNORM:
        case MSYS_MTL_FMT_RG8_UNORM:
        case MSYS_MTL_FMT_RGBA8_UNORM:
        case MSYS_MTL_FMT_BGRA8_UNORM:
        case MSYS_MTL_FMT_R16_FLOAT:
        case MSYS_MTL_FMT_RG16_FLOAT:
        case MSYS_MTL_FMT_RGBA16_FLOAT:
        case MSYS_MTL_FMT_RGB10A2_UNORM:
        case MSYS_MTL_FMT_RG11B10_FLOAT:
        case MSYS_MTL_FMT_R8_SNORM:
        case MSYS_MTL_FMT_RG8_SNORM:
        case MSYS_MTL_FMT_RGBA8_SNORM:
        case MSYS_MTL_FMT_R16_UNORM:
        case MSYS_MTL_FMT_R16_SNORM:
        case MSYS_MTL_FMT_RG16_UNORM:
        case MSYS_MTL_FMT_RG16_SNORM:
        case MSYS_MTL_FMT_RGBA16_UNORM:
        case MSYS_MTL_FMT_RGBA16_SNORM:
            return 1;
        case MSYS_MTL_FMT_R32_FLOAT:
        case MSYS_MTL_FMT_RG32_FLOAT:
        case MSYS_MTL_FMT_RGBA32_FLOAT:
            return (dev && dev.supports32BitFloatFiltering) ? 1 : 0;
        default:
            return 0;
    }
}

int32_t msys_mtl_generate_mipmaps(uint64_t tex_id) {
    @autoreleasepool {
        if (!g_dev) return MSYS_MTL_ERR_NOT_READY;
        if (g_enc) return MSYS_MTL_ERR_PASS_ACTIVE;
        MsysMtlTexEntry *te = (MsysMtlTexEntry *)slot_get(&g_texs, tex_id);
        if (!te) return MSYS_MTL_ERR_INVALID_HANDLE;
        if (te->mips <= 1u) return MSYS_MTL_OK;
        if (!fmt_supports_mipgen(te->format, g_dev)) return MSYS_MTL_ERR_UNSUPPORTED;
        int32_t frc = flush_pending_clear_one(tex_id);
        if (frc != MSYS_MTL_OK) return frc;
        id<MTLBlitCommandEncoder> blit = ensure_blit_enc();
        if (!blit) return MSYS_MTL_ERR_OUT_OF_MEMORY;
        __unsafe_unretained id<MTLTexture> tex = (__bridge __unsafe_unretained id<MTLTexture>)te->tex;
        [blit generateMipmapsForTexture:tex];
        return MSYS_MTL_OK;
    }
}
