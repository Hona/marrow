/* Minimal cross-platform C11 handle table, mutex, scratch buffer, 256-slot
 * bmod service vtable/trampoline backing, and OpenGL extension helpers for
 * marrow/runtime. Statically initialized so no DllMain teardown runs on exit. */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif

#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#if !defined(__STDC_NO_ATOMICS__)
#include <stdatomic.h>
#endif

#ifdef _WIN32
#include <windows.h>
static SRWLOCK g_mrt_lock = SRWLOCK_INIT;
#define MRT_GLAPI __stdcall
#else
#include <dlfcn.h>
#include <pthread.h>
static pthread_mutex_t g_mrt_lock = PTHREAD_MUTEX_INITIALIZER;
#define MRT_GLAPI
#endif

#define MRT_SLOT_COUNT 8u
#define MRT_SCRATCH_CAP 65536u
#define MRT_MOD_SLOTS 256u
#define MRT_VTABLE_WORDS 21u /* 21 * 8 = 168 bytes */
#define MRT_SVC_COUNT 13u
#define MRT_SVC_ERR_DENIED (-1)
#define MRT_SLOT_FLAG_ACTIVE 1u
#define MRT_SLOT_FLAG_QUARANTINED 2u

#if !defined(__STDC_NO_ATOMICS__)
typedef _Atomic uint64_t mrt_atomic_u64;
typedef _Atomic uint32_t mrt_atomic_u32;

static uint64_t mrt_load_u64_acq(mrt_atomic_u64 *p) {
    return atomic_load_explicit(p, memory_order_acquire);
}

static void mrt_store_u64_rel(mrt_atomic_u64 *p, uint64_t v) {
    atomic_store_explicit(p, v, memory_order_release);
}

static uint32_t mrt_load_u32_acq(mrt_atomic_u32 *p) {
    return atomic_load_explicit(p, memory_order_acquire);
}

static void mrt_store_u32_rel(mrt_atomic_u32 *p, uint32_t v) {
    atomic_store_explicit(p, v, memory_order_release);
}
#elif defined(__GNUC__) || defined(__clang__)
typedef uint64_t mrt_atomic_u64;
typedef uint32_t mrt_atomic_u32;

static uint64_t mrt_load_u64_acq(const mrt_atomic_u64 *p) {
    return __atomic_load_n(p, __ATOMIC_ACQUIRE);
}

static void mrt_store_u64_rel(mrt_atomic_u64 *p, uint64_t v) {
    __atomic_store_n(p, v, __ATOMIC_RELEASE);
}

static uint32_t mrt_load_u32_acq(const mrt_atomic_u32 *p) {
    return __atomic_load_n(p, __ATOMIC_ACQUIRE);
}

static void mrt_store_u32_rel(mrt_atomic_u32 *p, uint32_t v) {
    __atomic_store_n(p, v, __ATOMIC_RELEASE);
}
#elif defined(_WIN64)
typedef volatile LONG64 mrt_atomic_u64;
typedef volatile LONG mrt_atomic_u32;

static uint64_t mrt_load_u64_acq(const mrt_atomic_u64 *p) {
    return (uint64_t)ReadAcquire64((LONG64 const volatile *)p);
}

static void mrt_store_u64_rel(mrt_atomic_u64 *p, uint64_t v) {
    WriteRelease64((LONG64 volatile *)p, (LONG64)v);
}

static uint32_t mrt_load_u32_acq(const mrt_atomic_u32 *p) {
    return (uint32_t)ReadAcquire((LONG const volatile *)p);
}

static void mrt_store_u32_rel(mrt_atomic_u32 *p, uint32_t v) {
    WriteRelease((LONG volatile *)p, (LONG)v);
}
#else
#error "C11 atomics or platform acquire/release intrinsics required"
#endif

static mrt_atomic_u64 g_mrt_slots[MRT_SLOT_COUNT];
static _Thread_local uint64_t g_mrt_scratch[MRT_SCRATCH_CAP / 8u];
static uint64_t g_mrt_vtables[MRT_MOD_SLOTS][MRT_VTABLE_WORDS];
static mrt_atomic_u64 g_mrt_slot_caps[MRT_MOD_SLOTS];
static mrt_atomic_u32 g_mrt_slot_flags[MRT_MOD_SLOTS];
static _Thread_local int32_t g_mrt_entered = 0;

void mrt_lock(void) {
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_mrt_lock);
#else
    pthread_mutex_lock(&g_mrt_lock);
#endif
    g_mrt_entered = 1;
}

void mrt_unlock(void) {
    g_mrt_entered = 0;
#ifdef _WIN32
    ReleaseSRWLockExclusive(&g_mrt_lock);
#else
    pthread_mutex_unlock(&g_mrt_lock);
#endif
}

/* Fails fast with 0 on same-thread re-entry without deadlocking on g_mrt_lock.
 * Returns 1 after acquiring g_mrt_lock and marking this thread entered. */
int32_t mrt_try_enter(void) {
    if (g_mrt_entered != 0) {
        return 0;
    }
    mrt_lock();
    return 1;
}

/* Releases g_mrt_lock and clears the per-thread entry guard when entered. */
void mrt_leave(void) {
    if (g_mrt_entered == 0) {
        return;
    }
    mrt_unlock();
}

/* Returns 1 when the current thread currently holds the runtime entry guard. */
int32_t mrt_is_entered(void) {
    return g_mrt_entered;
}

/* Independent per-side runtime domain locks (0 = client, 1 = server) so client
 * rendering and integrated-server ticks can execute without sharing g_mrt_lock. */
#define MRT_DOMAIN_COUNT 2u
#ifdef _WIN32
static SRWLOCK g_mrt_domain_locks[MRT_DOMAIN_COUNT] = { SRWLOCK_INIT, SRWLOCK_INIT };
#else
static pthread_mutex_t g_mrt_domain_locks[MRT_DOMAIN_COUNT] = {
    PTHREAD_MUTEX_INITIALIZER,
    PTHREAD_MUTEX_INITIALIZER
};
#endif
static _Thread_local int32_t g_mrt_domain_entered[MRT_DOMAIN_COUNT] = { 0, 0 };

int32_t mrt_domain_try_enter(uint32_t domain) {
    if (domain >= MRT_DOMAIN_COUNT || g_mrt_domain_entered[domain] != 0) {
        return 0;
    }
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_mrt_domain_locks[domain]);
#else
    pthread_mutex_lock(&g_mrt_domain_locks[domain]);
#endif
    g_mrt_domain_entered[domain] = 1;
    return 1;
}

void mrt_domain_leave(uint32_t domain) {
    if (domain >= MRT_DOMAIN_COUNT || g_mrt_domain_entered[domain] == 0) {
        return;
    }
    g_mrt_domain_entered[domain] = 0;
#ifdef _WIN32
    ReleaseSRWLockExclusive(&g_mrt_domain_locks[domain]);
#else
    pthread_mutex_unlock(&g_mrt_domain_locks[domain]);
#endif
}

int32_t mrt_domain_is_entered(uint32_t domain) {
    if (domain >= MRT_DOMAIN_COUNT) {
        return 0;
    }
    return g_mrt_domain_entered[domain];
}

uint64_t mrt_slot_get(uint32_t idx) {
    if (idx >= MRT_SLOT_COUNT) return 0u;
    return mrt_load_u64_acq(&g_mrt_slots[idx]);
}

void mrt_slot_set(uint32_t idx, uint64_t val) {
    if (idx >= MRT_SLOT_COUNT) return;
    mrt_store_u64_rel(&g_mrt_slots[idx], val);
}

uint64_t mrt_scratch_addr(void) {
    return (uint64_t)(uintptr_t)g_mrt_scratch;
}

uint64_t mrt_scratch_cap(void) {
    return (uint64_t)MRT_SCRATCH_CAP;
}

uint64_t mrt_alloc_zero(uint64_t bytes) {
    if (bytes == 0u) return 0u;
#if UINT64_MAX > SIZE_MAX
    if (bytes > (uint64_t)SIZE_MAX) return 0u;
#endif
    void *p = calloc(1u, (size_t)bytes);
    return (uint64_t)(uintptr_t)p;
}

void mrt_free(uint64_t addr) {
    if (addr != 0u) free((void *)(uintptr_t)addr);
}

void mrt_mem_copy_raw(uint64_t dst_addr, uint64_t src_addr, uint64_t len) {
    if (dst_addr == 0u || src_addr == 0u || len == 0u || dst_addr == src_addr) return;
#if UINT64_MAX > SIZE_MAX
    if (len > (uint64_t)SIZE_MAX) return;
#endif
    memmove((void *)(uintptr_t)dst_addr, (const void *)(uintptr_t)src_addr, (size_t)len);
}

/* -------------------------------------------------------------------------
 * 256-slot vtable backing & lock-free capability double-check state
 * ------------------------------------------------------------------------- */

uint64_t mrt_vtable_addr(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS) return 0u;
    return (uint64_t)(uintptr_t)&g_mrt_vtables[slot][0];
}

void mrt_slot_caps_set(uint32_t slot, uint64_t caps, uint32_t flags) {
    if (slot >= MRT_MOD_SLOTS) return;
    /* Publish caps before flags when activating so readers acquiring flags and
     * seeing ACTIVE observe the matching capability mask. Reverse the order on
     * deactivation or quarantine so readers fail closed immediately. */
    if ((flags & MRT_SLOT_FLAG_ACTIVE) != 0u && (flags & MRT_SLOT_FLAG_QUARANTINED) == 0u) {
        mrt_store_u64_rel(&g_mrt_slot_caps[slot], caps);
        mrt_store_u32_rel(&g_mrt_slot_flags[slot], flags);
    } else {
        mrt_store_u32_rel(&g_mrt_slot_flags[slot], flags);
        mrt_store_u64_rel(&g_mrt_slot_caps[slot], caps);
    }
}

uint64_t mrt_slot_caps_get(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS) return 0u;
    return mrt_load_u64_acq(&g_mrt_slot_caps[slot]);
}

uint32_t mrt_slot_flags_get(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS) return 0u;
    return mrt_load_u32_acq(&g_mrt_slot_flags[slot]);
}

void mrt_slot_caps_reset_all(void) {
    for (uint32_t i = 0u; i < MRT_MOD_SLOTS; i++) {
        mrt_store_u32_rel(&g_mrt_slot_flags[i], 0u);
        mrt_store_u64_rel(&g_mrt_slot_caps[i], 0u);
    }
    memset(g_mrt_vtables, 0, sizeof(g_mrt_vtables));
}

typedef int32_t (*mrt_svc_dispatch_fn)(
    uint32_t svc_id,
    uint64_t host_ctx,
    uint32_t mod_slot,
    uint32_t op,
    uint64_t in_ptr,
    uint32_t in_len,
    uint64_t out_ptr,
    uint32_t out_cap
);

static mrt_atomic_u64 g_mrt_svc_dispatch;

static mrt_svc_dispatch_fn mrt_resolve_svc_dispatch(void) {
    uint64_t cached = mrt_load_u64_acq(&g_mrt_svc_dispatch);
    if (cached != 0u) {
        uintptr_t addr = (uintptr_t)cached;
        mrt_svc_dispatch_fn fn = NULL;
        memcpy(&fn, &addr, sizeof(fn));
        return fn;
    }
    mrt_svc_dispatch_fn resolved = NULL;
#ifdef _WIN32
    HMODULE hm = NULL;
    if (GetModuleHandleExA(
        GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
        (LPCSTR)(uintptr_t)&mrt_resolve_svc_dispatch,
        &hm
    ) && hm != NULL) {
        FARPROC fp = GetProcAddress(hm, "mrt_svc_dispatch");
        if (fp != NULL) {
            memcpy(&resolved, &fp, sizeof(resolved));
        }
    }
#else
    void *sym = NULL;
    Dl_info info;
    if (dladdr((const void *)(uintptr_t)&mrt_resolve_svc_dispatch, &info) != 0 && info.dli_fname != NULL) {
        void *self = dlopen(info.dli_fname, RTLD_LAZY | RTLD_NOLOAD);
        if (self != NULL) {
            sym = dlsym(self, "mrt_svc_dispatch");
            (void)dlclose(self);
        }
    }
    if (sym == NULL) {
        sym = dlsym(RTLD_DEFAULT, "mrt_svc_dispatch");
    }
    if (sym != NULL) {
        memcpy(&resolved, &sym, sizeof(resolved));
    }
#endif
    if (resolved != NULL) {
        uintptr_t addr = 0u;
        memcpy(&addr, &resolved, sizeof(addr));
        mrt_store_u64_rel(&g_mrt_svc_dispatch, (uint64_t)addr);
    }
    return resolved;
}

static int32_t mrt_svc_forward(
    uint32_t svc_id,
    uint64_t host_ctx,
    uint32_t mod_slot,
    uint32_t op,
    uint64_t in_ptr,
    uint32_t in_len,
    uint64_t out_ptr,
    uint32_t out_cap
) {
    mrt_svc_dispatch_fn fn = mrt_resolve_svc_dispatch();
    if (fn == NULL) return MRT_SVC_ERR_DENIED;
    return fn(svc_id, host_ctx, mod_slot, op, in_ptr, in_len, out_ptr, out_cap);
}

#define MRT_DEFINE_SVC_TRAMP(ID)                                                      \
    static int32_t mrt_svc_tramp_##ID(                                                \
        uint64_t host_ctx, uint32_t mod_slot, uint32_t op,                            \
        uint64_t in_ptr, uint32_t in_len, uint64_t out_ptr, uint32_t out_cap          \
    ) {                                                                               \
        return mrt_svc_forward(ID##u, host_ctx, mod_slot, op, in_ptr, in_len, out_ptr, out_cap); \
    }

MRT_DEFINE_SVC_TRAMP(0)
MRT_DEFINE_SVC_TRAMP(1)
MRT_DEFINE_SVC_TRAMP(2)
MRT_DEFINE_SVC_TRAMP(3)
MRT_DEFINE_SVC_TRAMP(4)
MRT_DEFINE_SVC_TRAMP(5)
MRT_DEFINE_SVC_TRAMP(6)
MRT_DEFINE_SVC_TRAMP(7)
MRT_DEFINE_SVC_TRAMP(8)
MRT_DEFINE_SVC_TRAMP(9)
MRT_DEFINE_SVC_TRAMP(10)
MRT_DEFINE_SVC_TRAMP(11)
MRT_DEFINE_SVC_TRAMP(12)
#undef MRT_DEFINE_SVC_TRAMP

typedef int32_t (*mrt_svc_call_fn)(
    uint64_t, uint32_t, uint32_t, uint64_t, uint32_t, uint64_t, uint32_t
);

static const mrt_svc_call_fn g_mrt_svc_tramps[MRT_SVC_COUNT] = {
    mrt_svc_tramp_0,
    mrt_svc_tramp_1,
    mrt_svc_tramp_2,
    mrt_svc_tramp_3,
    mrt_svc_tramp_4,
    mrt_svc_tramp_5,
    mrt_svc_tramp_6,
    mrt_svc_tramp_7,
    mrt_svc_tramp_8,
    mrt_svc_tramp_9,
    mrt_svc_tramp_10,
    mrt_svc_tramp_11,
    mrt_svc_tramp_12,
};

uint64_t mrt_svc_trampoline_addr(uint32_t svc_id) {
    if (svc_id >= MRT_SVC_COUNT) return 0u;
    uintptr_t addr = 0u;
    mrt_svc_call_fn fn = g_mrt_svc_tramps[svc_id];
    memcpy(&addr, &fn, sizeof(addr));
    return (uint64_t)addr;
}

/* -------------------------------------------------------------------------
 * Minimal OpenGL extension helpers for GlDispatch methods absent from sys
 * (get_error, viewport, uniform_1f, uniform_2f, blit_fbo, read-FBO swap).
 * ------------------------------------------------------------------------- */

#define MRT_GL_SCISSOR_TEST 0x0C11u
#define MRT_GL_CURRENT_PROGRAM 0x8B8Du
#define MRT_GL_DRAW_FRAMEBUFFER_BINDING 0x8CA6u
#define MRT_GL_READ_FRAMEBUFFER 0x8CA8u
#define MRT_GL_DRAW_FRAMEBUFFER 0x8CA9u
#define MRT_GL_READ_FRAMEBUFFER_BINDING 0x8CAAu

typedef void *(*mrt_gl_loader_fn)(const char *name);
typedef uint32_t (MRT_GLAPI *mrt_gl_get_error_fn)(void);
typedef void (MRT_GLAPI *mrt_gl_viewport_fn)(int32_t x, int32_t y, int32_t w, int32_t h);
typedef int32_t (MRT_GLAPI *mrt_gl_get_unif_loc_fn)(uint32_t prog, const char *name);
typedef void (MRT_GLAPI *mrt_gl_get_integerv_fn)(uint32_t pname, int32_t *data);
typedef void (MRT_GLAPI *mrt_gl_use_program_fn)(uint32_t prog);
typedef void (MRT_GLAPI *mrt_gl_uniform1f_fn)(int32_t loc, float v0);
typedef void (MRT_GLAPI *mrt_gl_uniform2f_fn)(int32_t loc, float v0, float v1);
typedef void (MRT_GLAPI *mrt_gl_prog_uniform1f_fn)(uint32_t prog, int32_t loc, float v0);
typedef void (MRT_GLAPI *mrt_gl_prog_uniform2f_fn)(uint32_t prog, int32_t loc, float v0, float v1);
typedef void (MRT_GLAPI *mrt_gl_bind_fbo_fn)(uint32_t target, uint32_t fbo);
typedef uint8_t (MRT_GLAPI *mrt_gl_is_enabled_fn)(uint32_t cap);
typedef void (MRT_GLAPI *mrt_gl_enable_fn)(uint32_t cap);
typedef void (MRT_GLAPI *mrt_gl_disable_fn)(uint32_t cap);
typedef void (MRT_GLAPI *mrt_gl_blit_fbo_fn)(
    int32_t sx0, int32_t sy0, int32_t sx1, int32_t sy1,
    int32_t dx0, int32_t dy0, int32_t dx1, int32_t dy1,
    uint32_t mask, uint32_t filter
);

typedef struct MrtGlExt {
    int32_t ready;
    mrt_gl_get_error_fn GetError;
    mrt_gl_viewport_fn Viewport;
    mrt_gl_get_unif_loc_fn GetUniformLocation;
    mrt_gl_get_integerv_fn GetIntegerv;
    mrt_gl_use_program_fn UseProgram;
    mrt_gl_uniform1f_fn Uniform1f;
    mrt_gl_uniform2f_fn Uniform2f;
    mrt_gl_prog_uniform1f_fn ProgramUniform1f;
    mrt_gl_prog_uniform2f_fn ProgramUniform2f;
    mrt_gl_bind_fbo_fn BindFramebuffer;
    mrt_gl_is_enabled_fn IsEnabled;
    mrt_gl_enable_fn Enable;
    mrt_gl_disable_fn Disable;
    mrt_gl_blit_fbo_fn BlitFramebuffer;
} MrtGlExt;

static MrtGlExt g_mrt_gl_ext;

#ifdef _WIN32
typedef PROC (WINAPI *mrt_wgl_gpa_fn)(LPCSTR name);
#endif

static void *mrt_gl_resolve(const char *name, mrt_gl_loader_fn user_loader, void *aux, void *ogl) {
    void *p = NULL;
    if (user_loader != NULL) {
        p = user_loader(name);
        if (p != NULL) return p;
    }
#ifdef _WIN32
    if (aux != NULL) {
        mrt_wgl_gpa_fn wgl_gpa = NULL;
        memcpy(&wgl_gpa, &aux, sizeof(wgl_gpa));
        PROC wp = wgl_gpa(name);
        uintptr_t v = (uintptr_t)wp;
        if (v != 0u && v != 1u && v != 2u && v != 3u && v != (uintptr_t)-1) {
            return (void *)wp;
        }
    }
    if (ogl != NULL) {
        FARPROC fp = GetProcAddress((HMODULE)ogl, name);
        if (fp != NULL) return (void *)fp;
    }
#else
    if (aux != NULL) {
        mrt_gl_loader_fn glx_gpa = NULL;
        memcpy(&glx_gpa, &aux, sizeof(glx_gpa));
        p = glx_gpa(name);
        if (p != NULL) return p;
    }
    (void)ogl;
    p = dlsym(RTLD_DEFAULT, name);
#endif
    return p;
}

void mrt_gl_init_ext(uint64_t loader_fn, int32_t ok) {
    memset(&g_mrt_gl_ext, 0, sizeof(g_mrt_gl_ext));
    if (ok == 0) return;

    mrt_gl_loader_fn user_loader = NULL;
    if (loader_fn != 0u && (uint64_t)(uintptr_t)loader_fn == loader_fn) {
        uintptr_t addr = (uintptr_t)loader_fn;
        memcpy(&user_loader, &addr, sizeof(user_loader));
    }
    void *aux = NULL;
    void *ogl = NULL;
#ifdef _WIN32
    HMODULE hm = GetModuleHandleA("opengl32.dll");
    ogl = (void *)hm;
    if (hm != NULL) {
        FARPROC wp = GetProcAddress(hm, "wglGetProcAddress");
        if (wp != NULL) aux = (void *)wp;
    }
#elif !defined(__APPLE__)
    aux = dlsym(RTLD_DEFAULT, "glXGetProcAddressARB");
#endif

#define MRT_LOAD_GL(field, sym) do {                                   \
    void *fp_ = mrt_gl_resolve(sym, user_loader, aux, ogl);            \
    if (fp_ != NULL) memcpy(&g_mrt_gl_ext.field, &fp_, sizeof(fp_));   \
} while (0)
    MRT_LOAD_GL(GetError, "glGetError");
    MRT_LOAD_GL(Viewport, "glViewport");
    MRT_LOAD_GL(GetUniformLocation, "glGetUniformLocation");
    MRT_LOAD_GL(GetIntegerv, "glGetIntegerv");
    MRT_LOAD_GL(UseProgram, "glUseProgram");
    MRT_LOAD_GL(Uniform1f, "glUniform1f");
    MRT_LOAD_GL(Uniform2f, "glUniform2f");
    MRT_LOAD_GL(ProgramUniform1f, "glProgramUniform1f");
    MRT_LOAD_GL(ProgramUniform2f, "glProgramUniform2f");
    MRT_LOAD_GL(BindFramebuffer, "glBindFramebuffer");
    MRT_LOAD_GL(IsEnabled, "glIsEnabled");
    MRT_LOAD_GL(Enable, "glEnable");
    MRT_LOAD_GL(Disable, "glDisable");
    MRT_LOAD_GL(BlitFramebuffer, "glBlitFramebuffer");
#undef MRT_LOAD_GL
    g_mrt_gl_ext.ready = 1;
}

uint32_t mrt_gl_get_error(void) {
    if (!g_mrt_gl_ext.ready || !g_mrt_gl_ext.GetError) return 0u;
    return g_mrt_gl_ext.GetError();
}

void mrt_gl_viewport(int32_t x, int32_t y, int32_t w, int32_t h) {
    if (!g_mrt_gl_ext.ready || !g_mrt_gl_ext.Viewport || w < 0 || h < 0) return;
    g_mrt_gl_ext.Viewport(x, y, w, h);
}

static int32_t mrt_gl_unif_loc(uint32_t prog, const uint8_t *name, size_t name_len) {
    if (!g_mrt_gl_ext.ready || !g_mrt_gl_ext.GetUniformLocation) return -1;
    if (prog == 0u || !name || name_len == 0u || name_len >= 256u) return -1;
    char buf[256];
    for (size_t i = 0u; i < name_len; i++) {
        if (name[i] == 0u) return -1;
        buf[i] = (char)name[i];
    }
    buf[name_len] = '\0';
    return g_mrt_gl_ext.GetUniformLocation(prog, buf);
}

void mrt_gl_uniform1f(uint32_t prog, const uint8_t *name, size_t name_len, float val) {
    int32_t loc = mrt_gl_unif_loc(prog, name, name_len);
    if (loc < 0) return;
    if (g_mrt_gl_ext.ProgramUniform1f) {
        g_mrt_gl_ext.ProgramUniform1f(prog, loc, val);
    } else if (g_mrt_gl_ext.Uniform1f && g_mrt_gl_ext.UseProgram && g_mrt_gl_ext.GetIntegerv) {
        int32_t prev = 0;
        g_mrt_gl_ext.GetIntegerv(MRT_GL_CURRENT_PROGRAM, &prev);
        uint32_t prev_u = prev > 0 ? (uint32_t)prev : 0u;
        if (prev_u != prog) g_mrt_gl_ext.UseProgram(prog);
        g_mrt_gl_ext.Uniform1f(loc, val);
        if (prev_u != prog) g_mrt_gl_ext.UseProgram(prev_u);
    }
}

void mrt_gl_uniform2f(uint32_t prog, const uint8_t *name, size_t name_len, float x, float y) {
    int32_t loc = mrt_gl_unif_loc(prog, name, name_len);
    if (loc < 0) return;
    if (g_mrt_gl_ext.ProgramUniform2f) {
        g_mrt_gl_ext.ProgramUniform2f(prog, loc, x, y);
    } else if (g_mrt_gl_ext.Uniform2f && g_mrt_gl_ext.UseProgram && g_mrt_gl_ext.GetIntegerv) {
        int32_t prev = 0;
        g_mrt_gl_ext.GetIntegerv(MRT_GL_CURRENT_PROGRAM, &prev);
        uint32_t prev_u = prev > 0 ? (uint32_t)prev : 0u;
        if (prev_u != prog) g_mrt_gl_ext.UseProgram(prog);
        g_mrt_gl_ext.Uniform2f(loc, x, y);
        if (prev_u != prog) g_mrt_gl_ext.UseProgram(prev_u);
    }
}

void mrt_gl_blit_fbo(
    uint32_t src_fbo, uint32_t dst_fbo,
    int32_t sx0, int32_t sy0, int32_t sx1, int32_t sy1,
    int32_t dx0, int32_t dy0, int32_t dx1, int32_t dy1,
    uint32_t mask, uint32_t filter
) {
    if (!g_mrt_gl_ext.ready || !g_mrt_gl_ext.BlitFramebuffer ||
        !g_mrt_gl_ext.BindFramebuffer || !g_mrt_gl_ext.GetIntegerv) {
        return;
    }
    int32_t prev_read = 0;
    int32_t prev_draw = 0;
    g_mrt_gl_ext.GetIntegerv(MRT_GL_READ_FRAMEBUFFER_BINDING, &prev_read);
    g_mrt_gl_ext.GetIntegerv(MRT_GL_DRAW_FRAMEBUFFER_BINDING, &prev_draw);
    uint8_t sc = g_mrt_gl_ext.IsEnabled ? g_mrt_gl_ext.IsEnabled(MRT_GL_SCISSOR_TEST) : 0u;
    if (sc && g_mrt_gl_ext.Disable) g_mrt_gl_ext.Disable(MRT_GL_SCISSOR_TEST);
    g_mrt_gl_ext.BindFramebuffer(MRT_GL_READ_FRAMEBUFFER, src_fbo);
    g_mrt_gl_ext.BindFramebuffer(MRT_GL_DRAW_FRAMEBUFFER, dst_fbo);
    g_mrt_gl_ext.BlitFramebuffer(sx0, sy0, sx1, sy1, dx0, dy0, dx1, dy1, mask, filter);
    if (sc && g_mrt_gl_ext.Enable) g_mrt_gl_ext.Enable(MRT_GL_SCISSOR_TEST);
    g_mrt_gl_ext.BindFramebuffer(MRT_GL_READ_FRAMEBUFFER, prev_read > 0 ? (uint32_t)prev_read : 0u);
    g_mrt_gl_ext.BindFramebuffer(MRT_GL_DRAW_FRAMEBUFFER, prev_draw > 0 ? (uint32_t)prev_draw : 0u);
}

uint32_t mrt_gl_swap_read_fbo(uint32_t fbo) {
    if (!g_mrt_gl_ext.ready || !g_mrt_gl_ext.BindFramebuffer || !g_mrt_gl_ext.GetIntegerv) {
        return 0u;
    }
    int32_t prev = 0;
    g_mrt_gl_ext.GetIntegerv(MRT_GL_READ_FRAMEBUFFER_BINDING, &prev);
    uint32_t prev_u = prev > 0 ? (uint32_t)prev : 0u;
    if (prev_u != fbo) {
        g_mrt_gl_ext.BindFramebuffer(MRT_GL_READ_FRAMEBUFFER, fbo);
    }
    return prev_u;
}
