/* Standalone runtime cdylib host loader (msys_rt_*) and bounded aligned
 * zero-initialized buffer allocator (msys_mem_alloc_zero / msys_mem_free).
 *
 * Lets lower-tier tools such as the marrow CLI load a compiled
 * marrow.dll / libmarrow.so / libmarrow.dylib without depending on the
 * runtime package or adding any marrow_* export.
 *
 * HARD RULE (BLD-001): never unload a Blood cdylib. Its runtime registers a
 * thread-exit destructor (FlsAlloc, pthread_key_create) and never unregisters
 * it, so the OS module handle is dropped once symbols are resolved and loaded
 * images remain mapped until process exit. */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#if !defined(_WIN32) && !defined(__APPLE__) && !defined(__linux__) && !defined(_POSIX_C_SOURCE)
#define _POSIX_C_SOURCE 200809L
#endif

#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#if !defined(__STDC_NO_ATOMICS__)
#include <stdatomic.h>
#endif

#ifdef _WIN32
#include <malloc.h>
#include <wchar.h>
#include <windows.h>
typedef HMODULE msys_rt_lib_t;
#else
#include <dlfcn.h>
#include <pthread.h>
typedef void *msys_rt_lib_t;
#endif

#include "stack_probe.h"

/* Keep host-loader and allocator entry points out of shared-library dynamic
 * export tables on ELF and Mach-O (PE/COFF hides them by default). */
#if !defined(_WIN32) && (defined(__GNUC__) || defined(__clang__))
#define MSYS_RT_HIDDEN __attribute__((visibility("hidden")))
#else
#define MSYS_RT_HIDDEN
#endif

/* Defined in dynload.c; atomically increments the process-wide BLD-001 count. */
extern MSYS_RT_HIDDEN void msys_dyn_record_cdylib_loaded(void);

#define MSYS_RT_MAX_HOSTS 64u
#define MSYS_RT_PATH_CAP 4096u
#define MSYS_RT_ERR_CAP 512u
#define MSYS_RT_HANDLE_TAG 0x4D52544800000000ULL /* "MRTH" << 32 */
#define MSYS_RT_HANDLE_TAG_MASK 0xFFFFFFFF00000000ULL
#define MSYS_RT_HANDLE_IDX_MASK 0x00000000FFFFFFFFULL

#define MSYS_RT_SLOT_EMPTY 0u
#define MSYS_RT_SLOT_LOADING 1u
#define MSYS_RT_SLOT_READY 2u

/* 128-byte alignment satisfies both 64-byte DualSpscRing buffers and 128-byte
 * HostFrame / ChunkBuf buffers (wire.HOST_FRAME_BYTES). */
#define MSYS_MEM_ALIGN 128u
#define MSYS_MEM_MAX_ALLOC_BYTES (256ULL * 1024ULL * 1024ULL)

_Static_assert(MSYS_RT_MAX_HOSTS > 0u, "MSYS_RT_MAX_HOSTS must be non-zero");
_Static_assert((MSYS_MEM_ALIGN & (MSYS_MEM_ALIGN - 1u)) == 0u, "MSYS_MEM_ALIGN must be a power of two");
_Static_assert(MSYS_MEM_ALIGN >= sizeof(void *), "MSYS_MEM_ALIGN must be at least sizeof(void *)");
_Static_assert(sizeof(uintptr_t) <= sizeof(uint64_t), "uintptr_t must fit in uint64_t");

typedef int32_t (*msys_rt_abi_version_fn)(void);
typedef int32_t (*msys_rt_init_fn)(uint64_t frame_addr, uint64_t gl_loader);
typedef void (*msys_rt_shutdown_fn)(void);
typedef uint32_t (*msys_rt_dispatch_fn)(uint64_t frame_addr, uint64_t hook_bit);
typedef void (*msys_rt_on_resize_fn)(uint64_t frame_addr, int32_t w, int32_t height);
typedef int32_t (*msys_rt_poll_control_fn)(uint64_t frame_addr);
typedef int32_t (*msys_rt_reload_mod_fn)(
    uint64_t slot,
    uint64_t dll_ptr,
    uint64_t dll_len,
    uint64_t shadow_ptr,
    uint64_t shadow_len
);
typedef int64_t (*msys_rt_mmap_clot_fn)(uint64_t slot, uint64_t path_ptr, uint64_t path_len);
typedef int64_t (*msys_rt_query_fn)(uint64_t kind, uint64_t arg, uint64_t out_ptr, uint64_t out_len);
typedef int32_t (*msys_rt_set_config_fn)(
    uint64_t flags,
    uint64_t key_ptr,
    uint64_t key_len,
    uint64_t val_ptr,
    uint64_t val_len
);
typedef int32_t (*msys_rt_thread_enter_fn)(void);
typedef void (*msys_rt_thread_leave_fn)(void);
typedef int32_t (*msys_rt_last_trap_fn)(void);

#ifdef _WIN32
_Static_assert(sizeof(FARPROC) == sizeof(msys_rt_abi_version_fn), "function pointer size mismatch");
#else
_Static_assert(sizeof(void *) == sizeof(msys_rt_abi_version_fn), "function pointer size mismatch");
#endif

typedef struct MsysRtHost {
    msys_rt_abi_version_fn abi_version;
    msys_rt_init_fn init;
    msys_rt_shutdown_fn shutdown;
    msys_rt_dispatch_fn dispatch;
    msys_rt_on_resize_fn on_resize;
    msys_rt_poll_control_fn poll_control;
    msys_rt_reload_mod_fn reload_mod;
    msys_rt_mmap_clot_fn mmap_clot;
    msys_rt_query_fn query;
    msys_rt_set_config_fn set_config;
    msys_rt_thread_enter_fn thread_enter;
    msys_rt_thread_leave_fn thread_leave;
    msys_rt_last_trap_fn last_trap;
} MsysRtHost;

/* g_rt_lock is held only while reserving or releasing a slot index; it is
 * never held across OS loader calls or runtime entry points. Once a slot
 * transitions to MSYS_RT_SLOT_READY it is immutable for the process lifetime. */
#ifdef _WIN32
static SRWLOCK g_rt_lock = SRWLOCK_INIT;
#else
static pthread_mutex_t g_rt_lock = PTHREAD_MUTEX_INITIALIZER;
#endif

#if !defined(__STDC_NO_ATOMICS__)
static _Atomic uint32_t g_rt_state[MSYS_RT_MAX_HOSTS];
#elif defined(_WIN32)
static volatile LONG g_rt_state[MSYS_RT_MAX_HOSTS];
#else
static uint32_t g_rt_state[MSYS_RT_MAX_HOSTS];
#endif

static MsysRtHost g_rt_hosts[MSYS_RT_MAX_HOSTS];
static _Thread_local char g_rt_last_err[MSYS_RT_ERR_CAP];

static void msys_rt_lock(void) {
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_rt_lock);
#else
    (void)pthread_mutex_lock(&g_rt_lock);
#endif
}

static void msys_rt_unlock(void) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(&g_rt_lock);
#else
    (void)pthread_mutex_unlock(&g_rt_lock);
#endif
}

static uint32_t msys_rt_state_load_acq(uint32_t idx) {
#if !defined(__STDC_NO_ATOMICS__)
    return atomic_load_explicit(&g_rt_state[idx], memory_order_acquire);
#elif defined(_WIN32)
    return (uint32_t)InterlockedCompareExchange(&g_rt_state[idx], 0, 0);
#elif defined(__GNUC__) || defined(__clang__)
    return __atomic_load_n(&g_rt_state[idx], __ATOMIC_ACQUIRE);
#else
#error "C11 atomics or platform 32-bit atomic intrinsics required"
#endif
}

static void msys_rt_state_store_rel(uint32_t idx, uint32_t val) {
#if !defined(__STDC_NO_ATOMICS__)
    atomic_store_explicit(&g_rt_state[idx], val, memory_order_release);
#elif defined(_WIN32)
    (void)InterlockedExchange(&g_rt_state[idx], (LONG)val);
#elif defined(__GNUC__) || defined(__clang__)
    __atomic_store_n(&g_rt_state[idx], val, __ATOMIC_RELEASE);
#else
#error "C11 atomics or platform 32-bit atomic intrinsics required"
#endif
}

static void msys_rt_set_error(const char *msg) {
    if (!msg) {
        g_rt_last_err[0] = '\0';
        return;
    }
    size_t n = strlen(msg);
    if (n >= sizeof(g_rt_last_err)) n = sizeof(g_rt_last_err) - 1u;
    if (n > 0u) memcpy(g_rt_last_err, msg, n);
    g_rt_last_err[n] = '\0';
}

static int msys_rt_reserve_slot(uint32_t *slot_out) {
    int found = 0;
    msys_rt_lock();
    for (uint32_t i = 0u; i < MSYS_RT_MAX_HOSTS; i++) {
        if (msys_rt_state_load_acq(i) == MSYS_RT_SLOT_EMPTY) {
            msys_rt_state_store_rel(i, MSYS_RT_SLOT_LOADING);
            *slot_out = i;
            found = 1;
            break;
        }
    }
    msys_rt_unlock();
    return found;
}

static void msys_rt_release_slot(uint32_t slot) {
    msys_rt_lock();
    msys_rt_state_store_rel(slot, MSYS_RT_SLOT_EMPTY);
    msys_rt_unlock();
}

static const MsysRtHost *msys_rt_lookup(uint64_t h) {
    if ((h & MSYS_RT_HANDLE_TAG_MASK) != MSYS_RT_HANDLE_TAG) return NULL;
    uint32_t one_based = (uint32_t)(h & MSYS_RT_HANDLE_IDX_MASK);
    if (one_based == 0u || one_based > MSYS_RT_MAX_HOSTS) return NULL;
    uint32_t idx = one_based - 1u;
    if (msys_rt_state_load_acq(idx) != MSYS_RT_SLOT_READY) return NULL;
    return &g_rt_hosts[idx];
}

static int msys_rt_resolve_sym(msys_rt_lib_t handle, const char *name, void *fn_out, size_t fn_size) {
#ifdef _WIN32
    FARPROC sym = GetProcAddress(handle, name);
    if (!sym || fn_size != sizeof(sym)) return 0;
    memcpy(fn_out, &sym, sizeof(sym));
    return 1;
#else
    (void)dlerror();
    void *sym = dlsym(handle, name);
    if (!sym || fn_size != sizeof(sym)) return 0;
    memcpy(fn_out, &sym, sizeof(sym));
    return 1;
#endif
}

MSYS_RT_HIDDEN uint64_t msys_rt_load(const uint8_t *path_ptr, size_t path_len) {
    g_rt_last_err[0] = '\0';
    if (!path_ptr || path_len == 0u || path_len >= MSYS_RT_PATH_CAP) {
        msys_rt_set_error("invalid runtime library path");
        return 0u;
    }
    for (size_t i = 0u; i < path_len; i++) {
        if (path_ptr[i] == 0u) {
            msys_rt_set_error("runtime library path contains embedded NUL");
            return 0u;
        }
    }

    uint32_t slot = 0u;
    if (!msys_rt_reserve_slot(&slot)) {
        msys_rt_set_error("runtime host handle table full");
        return 0u;
    }

#ifdef _WIN32
    wchar_t path_w[MSYS_RT_PATH_CAP];
    int wn = MultiByteToWideChar(
        CP_UTF8,
        MB_ERR_INVALID_CHARS,
        (const char *)path_ptr,
        (int)path_len,
        path_w,
        (int)(MSYS_RT_PATH_CAP - 1u)
    );
    if (wn <= 0 || (size_t)wn >= MSYS_RT_PATH_CAP) {
        msys_rt_set_error("runtime library path is not valid UTF-8");
        msys_rt_release_slot(slot);
        return 0u;
    }
    path_w[wn] = L'\0';
    for (int i = 0; i < wn; i++) {
        if (path_w[i] == L'/') path_w[i] = L'\\';
    }
    HMODULE handle = LoadLibraryW(path_w);
    if (!handle) {
        DWORD err = GetLastError();
        (void)snprintf(
            g_rt_last_err,
            sizeof(g_rt_last_err),
            "LoadLibraryW failed (win32 error %lu)",
            (unsigned long)err
        );
        msys_rt_release_slot(slot);
        return 0u;
    }
#else
    char path_buf[MSYS_RT_PATH_CAP];
    memcpy(path_buf, path_ptr, path_len);
    path_buf[path_len] = '\0';
    int flags = RTLD_NOW | RTLD_LOCAL;
#if defined(__linux__) && defined(RTLD_DEEPBIND)
    /* Prefer the loaded runtime's own symbols over the global scope so a
     * hosting Blood executable cannot interpose blood_* symbols on glibc. */
    flags |= RTLD_DEEPBIND;
#endif
    (void)dlerror();
    void *handle = dlopen(path_buf, flags);
    if (!handle) {
        const char *de = dlerror();
        (void)snprintf(
            g_rt_last_err,
            sizeof(g_rt_last_err),
            "dlopen failed: %s",
            (de && de[0] != '\0') ? de : "unknown error"
        );
        msys_rt_release_slot(slot);
        return 0u;
    }
#endif

    /* Count immediately: the image stays mapped for the lifetime of the
     * process (BLD-001) even if symbol resolution below fails closed. */
    msys_dyn_record_cdylib_loaded();

    MsysRtHost entry;
    memset(&entry, 0, sizeof(entry));

#define MSYS_RT_REQ_SYM(field, sym_name) do { \
    if (!msys_rt_resolve_sym(handle, (sym_name), &entry.field, sizeof(entry.field))) { \
        (void)snprintf( \
            g_rt_last_err, \
            sizeof(g_rt_last_err), \
            "missing required symbol: %s", \
            (sym_name) \
        ); \
        msys_rt_release_slot(slot); \
        return 0u; \
    } \
} while (0)

    MSYS_RT_REQ_SYM(abi_version, "marrow_abi_version");
    MSYS_RT_REQ_SYM(init, "marrow_init");
    MSYS_RT_REQ_SYM(shutdown, "marrow_shutdown");
    MSYS_RT_REQ_SYM(dispatch, "marrow_dispatch");
    MSYS_RT_REQ_SYM(on_resize, "marrow_on_resize");
    MSYS_RT_REQ_SYM(poll_control, "marrow_poll_control");
    MSYS_RT_REQ_SYM(reload_mod, "marrow_reload_mod");
    MSYS_RT_REQ_SYM(mmap_clot, "marrow_mmap_clot");
    MSYS_RT_REQ_SYM(query, "marrow_query");
    MSYS_RT_REQ_SYM(set_config, "marrow_set_config");
#undef MSYS_RT_REQ_SYM

    (void)msys_rt_resolve_sym(handle, "blood_thread_enter", &entry.thread_enter, sizeof(entry.thread_enter));
    (void)msys_rt_resolve_sym(handle, "blood_thread_leave", &entry.thread_leave, sizeof(entry.thread_leave));
    (void)msys_rt_resolve_sym(handle, "blood_cdylib_last_trap", &entry.last_trap, sizeof(entry.last_trap));
    if (!entry.thread_enter != !entry.thread_leave) {
        msys_rt_set_error("mismatched blood_thread_enter and blood_thread_leave symbols");
        msys_rt_release_slot(slot);
        return 0u;
    }

    g_rt_hosts[slot] = entry;
    msys_rt_state_store_rel(slot, MSYS_RT_SLOT_READY);
    g_rt_last_err[0] = '\0';
    return MSYS_RT_HANDLE_TAG | (uint64_t)(slot + 1u);
}

MSYS_RT_HIDDEN uint32_t msys_rt_last_error(uint8_t *out, size_t out_len) {
    if (!out || out_len == 0u) return 0u;
    size_t n = strlen(g_rt_last_err);
    if (n >= out_len) n = out_len - 1u;
    if (n > 0u) memcpy(out, g_rt_last_err, n);
    out[n] = 0u;
    return (uint32_t)n;
}

MSYS_RT_HIDDEN int32_t msys_rt_abi_version(uint64_t h) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return -1;
    return rt->abi_version();
}

MSYS_RT_HIDDEN int32_t msys_rt_init(uint64_t h, uint64_t frame_addr, uint64_t gl_loader) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return -1;
    return rt->init(frame_addr, gl_loader);
}

MSYS_RT_HIDDEN void msys_rt_shutdown(uint64_t h) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return;
    rt->shutdown();
}

MSYS_RT_HIDDEN uint32_t msys_rt_dispatch(uint64_t h, uint64_t frame_addr, uint64_t hook_bit) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return 0u;
    return rt->dispatch(frame_addr, hook_bit);
}

MSYS_RT_HIDDEN void msys_rt_on_resize(uint64_t h, uint64_t frame_addr, int32_t w, int32_t height) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return;
    rt->on_resize(frame_addr, w, height);
}

MSYS_RT_HIDDEN int32_t msys_rt_poll_control(uint64_t h, uint64_t frame_addr) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return -1;
    return rt->poll_control(frame_addr);
}

MSYS_RT_HIDDEN int32_t msys_rt_reload_mod(
    uint64_t h,
    uint64_t slot,
    const uint8_t *dll_ptr,
    size_t dll_len,
    const uint8_t *shadow_ptr,
    size_t shadow_len
) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return -1;
    if ((!dll_ptr && dll_len > 0u) || (!shadow_ptr && shadow_len > 0u)) return -1;
    uint64_t dll_addr = dll_len > 0u ? (uint64_t)(uintptr_t)dll_ptr : 0u;
    uint64_t shadow_addr = shadow_len > 0u ? (uint64_t)(uintptr_t)shadow_ptr : 0u;
    return rt->reload_mod(slot, dll_addr, (uint64_t)dll_len, shadow_addr, (uint64_t)shadow_len);
}

MSYS_RT_HIDDEN int64_t msys_rt_mmap_clot(
    uint64_t h,
    uint64_t slot,
    const uint8_t *path_ptr,
    size_t path_len
) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return -1;
    if (!path_ptr && path_len > 0u) return -1;
    uint64_t path_addr = path_len > 0u ? (uint64_t)(uintptr_t)path_ptr : 0u;
    return rt->mmap_clot(slot, path_addr, (uint64_t)path_len);
}

MSYS_RT_HIDDEN int64_t msys_rt_query(
    uint64_t h,
    uint64_t kind,
    uint64_t arg,
    uint8_t *out_ptr,
    size_t out_len
) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return -1;
    if (!out_ptr && out_len > 0u) return -1;
    uint64_t out_addr = out_len > 0u ? (uint64_t)(uintptr_t)out_ptr : 0u;
    return rt->query(kind, arg, out_addr, (uint64_t)out_len);
}

MSYS_RT_HIDDEN int32_t msys_rt_set_config(
    uint64_t h,
    uint64_t flags,
    const uint8_t *key_ptr,
    size_t key_len,
    const uint8_t *val_ptr,
    size_t val_len
) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return -1;
    if ((!key_ptr && key_len > 0u) || (!val_ptr && val_len > 0u)) return -1;
    uint64_t key_addr = key_len > 0u ? (uint64_t)(uintptr_t)key_ptr : 0u;
    uint64_t val_addr = val_len > 0u ? (uint64_t)(uintptr_t)val_ptr : 0u;
    return rt->set_config(flags, key_addr, (uint64_t)key_len, val_addr, (uint64_t)val_len);
}

MSYS_RT_HIDDEN int32_t msys_rt_thread_enter(uint64_t h) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return -1;
    if (!rt->thread_enter) return 0;
    return rt->thread_enter();
}

MSYS_RT_HIDDEN void msys_rt_thread_leave(uint64_t h) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt || !rt->thread_leave) return;
    rt->thread_leave();
}

MSYS_RT_HIDDEN int32_t msys_rt_last_trap(uint64_t h) {
    const MsysRtHost *rt = msys_rt_lookup(h);
    if (!rt) return -1;
    if (!rt->last_trap) return 0;
    return rt->last_trap();
}

MSYS_RT_HIDDEN uint64_t msys_mem_alloc_zero(uint64_t bytes) {
    if (bytes == 0u || bytes > MSYS_MEM_MAX_ALLOC_BYTES) return 0u;
#if UINT64_MAX > SIZE_MAX
    if (bytes > (uint64_t)SIZE_MAX) return 0u;
#endif
    size_t n = (size_t)bytes;
    if (n > SIZE_MAX - (size_t)(MSYS_MEM_ALIGN - 1u)) return 0u;
    void *p = NULL;
#ifdef _WIN32
    p = _aligned_malloc(n, (size_t)MSYS_MEM_ALIGN);
#else
    if (posix_memalign(&p, (size_t)MSYS_MEM_ALIGN, n) != 0) {
        p = NULL;
    }
#endif
    if (!p) return 0u;
    memset(p, 0, n);
    return (uint64_t)(uintptr_t)p;
}

MSYS_RT_HIDDEN void msys_mem_free(uint64_t addr) {
    if (addr == 0u || (uint64_t)(uintptr_t)addr != addr) return;
    if ((addr & (uint64_t)(MSYS_MEM_ALIGN - 1u)) != 0u) return;
#ifdef _WIN32
    _aligned_free((void *)(uintptr_t)addr);
#else
    free((void *)(uintptr_t)addr);
#endif
}

/* -------------------------------------------------------------------------
 * Synchronous bounded host-query upcall (registered via host-only
 * marrow.ctl.host_query_fn; never exported as a marrow_* C ABI symbol).
 * ------------------------------------------------------------------------- */

typedef int64_t (*msys_host_query_fn)(
    uint32_t op,
    uint64_t in_ptr,
    uint32_t in_len,
    uint64_t out_ptr,
    uint32_t out_cap
);

#if !defined(__STDC_NO_ATOMICS__)
static _Atomic uint64_t g_msys_host_query_fn = 0u;
static uint64_t msys_hq_load(void) {
    return atomic_load_explicit(&g_msys_host_query_fn, memory_order_acquire);
}
static void msys_hq_store(uint64_t v) {
    atomic_store_explicit(&g_msys_host_query_fn, v, memory_order_release);
}
#elif defined(__GNUC__) || defined(__clang__)
static uint64_t g_msys_host_query_fn = 0u;
static uint64_t msys_hq_load(void) {
    return __atomic_load_n(&g_msys_host_query_fn, __ATOMIC_ACQUIRE);
}
static void msys_hq_store(uint64_t v) {
    __atomic_store_n(&g_msys_host_query_fn, v, __ATOMIC_RELEASE);
}
#elif defined(_WIN64)
static volatile LONG64 g_msys_host_query_fn = 0;
static uint64_t msys_hq_load(void) {
    return (uint64_t)ReadAcquire64((LONG64 const volatile *)&g_msys_host_query_fn);
}
static void msys_hq_store(uint64_t v) {
    WriteRelease64((LONG64 volatile *)&g_msys_host_query_fn, (LONG64)v);
}
#else
#error "C11 atomics or platform acquire/release intrinsics required"
#endif

#if defined(_MSC_VER) && !defined(__clang__)
static __declspec(thread) int32_t g_msys_in_host_query = 0;
#else
static _Thread_local int32_t g_msys_in_host_query = 0;
#endif

#define MSYS_HQ_MAX_BYTES (16u * 1024u * 1024u)

MSYS_RT_HIDDEN void msys_host_query_set_fn(uint64_t fn_addr) {
    msys_hq_store(fn_addr);
}

MSYS_RT_HIDDEN uint64_t msys_host_query_get_fn(void) {
    return msys_hq_load();
}

MSYS_RT_HIDDEN int64_t msys_host_query_call(
    uint32_t op,
    const uint8_t *in_ptr,
    size_t in_len,
    uint8_t *out_ptr,
    size_t out_len
) {
    if (g_msys_in_host_query != 0) return -1;
    if ((!in_ptr && in_len > 0u) || (!out_ptr && out_len > 0u)) return -1;
    if (in_len > (size_t)MSYS_HQ_MAX_BYTES || out_len > (size_t)MSYS_HQ_MAX_BYTES) return -1;
    uint64_t raw = msys_hq_load();
    if (raw == 0u || (uint64_t)(uintptr_t)raw != raw) return -1;
    msys_host_query_fn fn = NULL;
    uintptr_t addr = (uintptr_t)raw;
    memcpy(&fn, &addr, sizeof(fn));
    if (!fn) return -1;
    uint64_t in_addr = in_len > 0u ? (uint64_t)(uintptr_t)in_ptr : 0u;
    uint64_t out_addr = out_len > 0u ? (uint64_t)(uintptr_t)out_ptr : 0u;
    msys_stack_probe_upcall();
    g_msys_in_host_query = 1;
    int64_t rc = fn(op, in_addr, (uint32_t)in_len, out_addr, (uint32_t)out_len);
    g_msys_in_host_query = 0;
    return rc;
}

MSYS_RT_HIDDEN int64_t msys_host_query_call_raw(
    uint32_t op,
    const uint8_t *in_ptr,
    size_t in_len,
    uint64_t out_addr,
    uint32_t out_cap
) {
    if (g_msys_in_host_query != 0) return -1;
    if ((!in_ptr && in_len > 0u) || (out_addr == 0u && out_cap > 0u)) return -1;
    if (in_len > (size_t)MSYS_HQ_MAX_BYTES || out_cap > MSYS_HQ_MAX_BYTES) return -1;
    uint64_t raw = msys_hq_load();
    if (raw == 0u || (uint64_t)(uintptr_t)raw != raw) return -1;
    msys_host_query_fn fn = NULL;
    uintptr_t addr = (uintptr_t)raw;
    memcpy(&fn, &addr, sizeof(fn));
    if (!fn) return -1;
    uint64_t in_addr = in_len > 0u ? (uint64_t)(uintptr_t)in_ptr : 0u;
    msys_stack_probe_upcall();
    g_msys_in_host_query = 1;
    int64_t rc = fn(op, in_addr, (uint32_t)in_len, out_addr, out_cap);
    g_msys_in_host_query = 0;
    return rc;
}

/* Pre-commits 256 KiB of stack headroom on Windows before entering JVM/FFM
 * paths (no-op on macOS and Linux). Never exported as a marrow_* symbol. */
MSYS_RT_HIDDEN void msys_ensure_upcall_stack(void) {
    msys_stack_probe_upcall();
}
