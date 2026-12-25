/* 1024-slot hot-reload dynamic library table with isolated per-run shadow copies.
 * HARD RULE (BLD-001): never unload a Blood cdylib. Its runtime registers a thread-exit
 * destructor (FlsAlloc, pthread_key_create) and never unregisters it, so after FreeLibrary or
 * dlclose the next exit of a thread that ran the module jumps into unmapped code. The OS handle
 * is dropped once the symbols are resolved, so a retired module has nothing to unload. */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#include <limits.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#if !defined(__STDC_NO_ATOMICS__)
#include <stdatomic.h>
#endif

#ifdef _WIN32
#include <wchar.h>
#include <windows.h>
typedef HMODULE msys_lib_t;
typedef HANDLE msys_lock_t;
#define MSYS_INVALID_LOCK INVALID_HANDLE_VALUE
#define MSYS_LIB_EXT "dll"
#else
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <sys/stat.h>
#ifdef __APPLE__
#include <sys/sysctl.h>
#endif
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>
typedef void *msys_lib_t;
typedef int msys_lock_t;
#define MSYS_INVALID_LOCK (-1)
#ifdef __APPLE__
#define MSYS_LIB_EXT "dylib"
#else
#define MSYS_LIB_EXT "so"
#endif
#endif

#define MSYS_DYN_MAX_SLOTS 1024u
#define MSYS_DYN_PATH_CAP 1024u
#define MSYS_DYN_RUN_TAG_CAP 64u
#define MSYS_DYN_RUN_DIR_CAP (MSYS_DYN_PATH_CAP + MSYS_DYN_RUN_TAG_CAP)
#define MSYS_DYN_SHADOW_CAP (MSYS_DYN_RUN_DIR_CAP + 80u)
#define MSYS_DYN_MAX_RUN_DIRS 32u
#define MSYS_DYN_CREATE_ATTEMPTS 64u
#define MSYS_DYN_RUN_DIR_ATTEMPTS 16u
#define MSYS_DYN_LOCK_FILE "owner.lock"

#define BMOD_OP_ABI_VER 0ULL
#define BMOD_OP_INIT 1ULL
#define BMOD_OP_SHUTDOWN 2ULL
#define BMOD_OP_DESERIALIZE 5ULL
#define MSYS_DYN_DEFAULT_JOB_WAIT_MS 200u
#define MSYS_DYN_ERR_STALE (-100)

/* Process-wide BLD-001 cdylib TLS/FLS budget. Headroom below the OS limit is
 * reserved for the JVM, LWJGL, Vulkan/Metal drivers, and OpenAL. */
#if defined(_WIN32)
#define MSYS_DYN_OS_LIMIT 4080u
#define MSYS_DYN_WARN_LIMIT 1024u
#define MSYS_DYN_HARD_LIMIT 2048u
#elif defined(__APPLE__)
#define MSYS_DYN_OS_LIMIT 512u
#define MSYS_DYN_WARN_LIMIT 192u
#define MSYS_DYN_HARD_LIMIT 320u
#else
#define MSYS_DYN_OS_LIMIT 1024u
#define MSYS_DYN_WARN_LIMIT 384u
#define MSYS_DYN_HARD_LIMIT 640u
#endif

#if !defined(_WIN32) && (defined(__GNUC__) || defined(__clang__))
#define MSYS_DYN_HIDDEN __attribute__((visibility("hidden")))
#else
#define MSYS_DYN_HIDDEN
#endif

_Static_assert(MSYS_DYN_MAX_SLOTS > 0u, "MSYS_DYN_MAX_SLOTS must be non-zero");
_Static_assert(
    0u < MSYS_DYN_WARN_LIMIT &&
    MSYS_DYN_WARN_LIMIT < MSYS_DYN_HARD_LIMIT &&
    MSYS_DYN_HARD_LIMIT < MSYS_DYN_OS_LIMIT,
    "cdylib budget limits must satisfy 0 < warn < hard < os"
);

typedef int64_t (*bmod_entry_fn)(uint64_t op, uint64_t a0, uint64_t a1);
typedef int32_t (*bmod_thread_enter_fn)(void);
typedef void (*bmod_thread_leave_fn)(void);
typedef int32_t (*bmod_last_trap_fn)(void);
typedef const char *(*bmod_last_trap_msg_fn)(void);

#ifdef _WIN32
_Static_assert(sizeof(FARPROC) == sizeof(bmod_entry_fn), "function pointer size mismatch");
#else
_Static_assert(sizeof(void *) == sizeof(bmod_entry_fn), "function pointer size mismatch");
#endif

typedef struct MsysDynModule {
    uint32_t hook_refs;
    uint32_t job_refs;
    uint32_t gen;
    uint64_t shadow_gen;
    int retired;
    int init_failed;
    int shutdown_done;
    int shutdown_running;
    bmod_entry_fn entry;
    bmod_thread_enter_fn thread_enter;
    bmod_thread_leave_fn thread_leave;
    bmod_last_trap_fn last_trap;
    bmod_last_trap_msg_fn last_trap_msg;
#ifndef _WIN32
    char shadow_path[MSYS_DYN_SHADOW_CAP];
#endif
} MsysDynModule;

#if !defined(__STDC_NO_ATOMICS__)
typedef _Atomic uint32_t msys_dyn_atomic_u32;
#elif defined(_WIN32)
typedef volatile LONG msys_dyn_atomic_u32;
#elif defined(__GNUC__) || defined(__clang__)
typedef uint32_t msys_dyn_atomic_u32;
#else
#error "C11 atomics or platform 32-bit atomic intrinsics required"
#endif

/* Per-slot fast-path reader gate packed into MsysDynSlot.state.
 * Bit 31 (MSYS_DYN_SLOT_SLOW) diverts new msys_dyn_call callers to g_dyn_lock
 * while a load, retire, or init-failure transition is pending or draining.
 * Bits 0..30 count in-flight fast-path readers currently using fast_mod. */
#define MSYS_DYN_SLOT_SLOW 0x80000000u
#define MSYS_DYN_SLOT_COUNT_MASK 0x7FFFFFFFu

typedef struct MsysDynSlot {
    msys_dyn_atomic_u32 state;
    int fast_mod_pinned;     /* g_dyn_lock: 1 iff fast_mod holds 1 extra hook_ref */
    MsysDynModule *fast_mod; /* written only under g_dyn_lock while SLOW && count == 0 */
    MsysDynModule *mod;      /* g_dyn_lock: authoritative live module */
    uint32_t gen;
    uint32_t loading;
    uint64_t shadow_gen;
} MsysDynSlot;

typedef struct MsysDynFrame {
    const MsysDynModule *mod;
    struct MsysDynFrame *prev;
} MsysDynFrame;

typedef struct MsysDynRunDir {
    int used;
    char base_dir[MSYS_DYN_PATH_CAP];
    char run_tag[MSYS_DYN_RUN_TAG_CAP];
    msys_lock_t lock_handle;
} MsysDynRunDir;

/* Lock hierarchy: g_rundir_lock and g_dyn_lock are never nested, and neither
 * lock is ever held across any child module callback or OS loader call. */
#ifdef _WIN32
static SRWLOCK g_dyn_lock = SRWLOCK_INIT;
static CONDITION_VARIABLE g_dyn_cv = CONDITION_VARIABLE_INIT;
static SRWLOCK g_rundir_lock = SRWLOCK_INIT;
#else
static pthread_mutex_t g_dyn_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_dyn_cv = PTHREAD_COND_INITIALIZER;
static pthread_mutex_t g_rundir_lock = PTHREAD_MUTEX_INITIALIZER;
#endif

static MsysDynSlot g_slots[MSYS_DYN_MAX_SLOTS];
static MsysDynRunDir g_run_dirs[MSYS_DYN_MAX_RUN_DIRS];
static uint64_t g_run_nonce_state = 0u;
static _Thread_local MsysDynFrame *g_tls_frames = NULL;
#if !defined(__STDC_NO_ATOMICS__)
static _Atomic uint32_t g_total_cdylibs_loaded = 0u;
#elif defined(_WIN32)
static volatile LONG g_total_cdylibs_loaded = 0;
#else
static uint32_t g_total_cdylibs_loaded = 0u;
#endif

/* Shared with rt_host.c: atomically counts every successful LoadLibraryW or
 * dlopen of a Blood cdylib (saturates at UINT32_MAX, never decrements). */
MSYS_DYN_HIDDEN void msys_dyn_record_cdylib_loaded(void) {
#if !defined(__STDC_NO_ATOMICS__)
    uint32_t cur = atomic_load_explicit(&g_total_cdylibs_loaded, memory_order_relaxed);
    while (cur < UINT32_MAX) {
        if (atomic_compare_exchange_weak_explicit(
                &g_total_cdylibs_loaded, &cur, cur + 1u,
                memory_order_acq_rel, memory_order_relaxed)) {
            break;
        }
    }
#elif defined(_WIN32)
    for (;;) {
        LONG cur = InterlockedCompareExchange(&g_total_cdylibs_loaded, 0, 0);
        if ((uint32_t)cur == UINT32_MAX) break;
        LONG next = (LONG)((uint32_t)cur + 1u);
        if (InterlockedCompareExchange(&g_total_cdylibs_loaded, next, cur) == cur) break;
    }
#elif defined(__GNUC__) || defined(__clang__)
    uint32_t cur = __atomic_load_n(&g_total_cdylibs_loaded, __ATOMIC_RELAXED);
    while (cur < UINT32_MAX) {
        if (__atomic_compare_exchange_n(
                &g_total_cdylibs_loaded, &cur, cur + 1u, 1,
                __ATOMIC_ACQ_REL, __ATOMIC_RELAXED)) {
            break;
        }
    }
#else
#error "C11 atomics or platform 32-bit atomic intrinsics required"
#endif
}

static uint32_t msys_dyn_load_u32_relaxed(msys_dyn_atomic_u32 *p) {
#if !defined(__STDC_NO_ATOMICS__)
    return atomic_load_explicit(p, memory_order_relaxed);
#elif defined(_WIN32)
    return (uint32_t)ReadAcquire((LONG const volatile *)p);
#else
    return __atomic_load_n(p, __ATOMIC_RELAXED);
#endif
}

static uint32_t msys_dyn_load_u32_acq(msys_dyn_atomic_u32 *p) {
#if !defined(__STDC_NO_ATOMICS__)
    return atomic_load_explicit(p, memory_order_acquire);
#elif defined(_WIN32)
    return (uint32_t)ReadAcquire((LONG const volatile *)p);
#else
    return __atomic_load_n(p, __ATOMIC_ACQUIRE);
#endif
}

static void msys_dyn_store_u32_rel(msys_dyn_atomic_u32 *p, uint32_t v) {
#if !defined(__STDC_NO_ATOMICS__)
    atomic_store_explicit(p, v, memory_order_release);
#elif defined(_WIN32)
    WriteRelease((LONG volatile *)p, (LONG)v);
#else
    __atomic_store_n(p, v, __ATOMIC_RELEASE);
#endif
}

static int msys_dyn_cas_weak_u32_acq(msys_dyn_atomic_u32 *p, uint32_t *expected, uint32_t desired) {
#if !defined(__STDC_NO_ATOMICS__)
    return atomic_compare_exchange_weak_explicit(
        p, expected, desired, memory_order_acquire, memory_order_relaxed
    ) ? 1 : 0;
#elif defined(_WIN32)
    LONG exp_v = (LONG)(*expected);
    LONG prev = InterlockedCompareExchange((LONG volatile *)p, (LONG)desired, exp_v);
    if (prev == exp_v) return 1;
    *expected = (uint32_t)prev;
    return 0;
#else
    return __atomic_compare_exchange_n(
        p, expected, desired, 1, __ATOMIC_ACQUIRE, __ATOMIC_RELAXED
    ) ? 1 : 0;
#endif
}

static uint32_t msys_dyn_fetch_or_u32_acq_rel(msys_dyn_atomic_u32 *p, uint32_t mask) {
#if !defined(__STDC_NO_ATOMICS__)
    return atomic_fetch_or_explicit(p, mask, memory_order_acq_rel);
#elif defined(_WIN32)
    return (uint32_t)InterlockedOr((LONG volatile *)p, (LONG)mask);
#else
    return __atomic_fetch_or(p, mask, __ATOMIC_ACQ_REL);
#endif
}

static uint32_t msys_dyn_fetch_sub_u32_acq_rel(msys_dyn_atomic_u32 *p, uint32_t delta) {
#if !defined(__STDC_NO_ATOMICS__)
    return atomic_fetch_sub_explicit(p, delta, memory_order_acq_rel);
#elif defined(_WIN32)
    return (uint32_t)InterlockedExchangeAdd((LONG volatile *)p, (LONG)(0u - delta));
#else
    return __atomic_fetch_sub(p, delta, __ATOMIC_ACQ_REL);
#endif
}

static void msys_dyn_lock(void) {
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_dyn_lock);
#else
    (void)pthread_mutex_lock(&g_dyn_lock);
#endif
}

static void msys_dyn_unlock(void) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(&g_dyn_lock);
#else
    (void)pthread_mutex_unlock(&g_dyn_lock);
#endif
}

static void msys_rundir_lock(void) {
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_rundir_lock);
#else
    (void)pthread_mutex_lock(&g_rundir_lock);
#endif
}

static void msys_rundir_unlock(void) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(&g_rundir_lock);
#else
    (void)pthread_mutex_unlock(&g_rundir_lock);
#endif
}

static void msys_dyn_cv_wait(void) {
#ifdef _WIN32
    (void)SleepConditionVariableSRW(&g_dyn_cv, &g_dyn_lock, INFINITE, 0u);
#else
    (void)pthread_cond_wait(&g_dyn_cv, &g_dyn_lock);
#endif
}

static uint64_t msys_dyn_mono_ms(void) {
#ifdef _WIN32
    return (uint64_t)GetTickCount64();
#else
    struct timespec ts;
    ts.tv_sec = 0;
    ts.tv_nsec = 0;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0u;
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)ts.tv_nsec / 1000000ULL;
#endif
}

static void msys_dyn_cv_wait_ms(uint32_t ms) {
    if (ms == 0u) return;
#ifdef _WIN32
    (void)SleepConditionVariableSRW(&g_dyn_cv, &g_dyn_lock, (DWORD)ms, 0u);
#elif defined(__APPLE__)
    struct timespec rel;
    rel.tv_sec = (time_t)(ms / 1000u);
    rel.tv_nsec = (long)((ms % 1000u) * 1000000u);
    (void)pthread_cond_timedwait_relative_np(&g_dyn_cv, &g_dyn_lock, &rel);
#else
    uint32_t slice = ms > 50u ? 50u : ms;
    struct timespec ts;
    ts.tv_sec = 0;
    ts.tv_nsec = 0;
    if (clock_gettime(CLOCK_REALTIME, &ts) != 0) return;
    uint64_t total_ns = (uint64_t)ts.tv_nsec + (uint64_t)slice * 1000000ULL;
    ts.tv_sec += (time_t)(total_ns / 1000000000ULL);
    ts.tv_nsec = (long)(total_ns % 1000000000ULL);
    (void)pthread_cond_timedwait(&g_dyn_cv, &g_dyn_lock, &ts);
#endif
}

static void msys_dyn_cv_wake_all(void) {
#ifdef _WIN32
    WakeAllConditionVariable(&g_dyn_cv);
#else
    (void)pthread_cond_broadcast(&g_dyn_cv);
#endif
}

static uint32_t msys_tls_count_refs(const MsysDynModule *mod) {
    uint32_t count = 0u;
    for (const MsysDynFrame *f = g_tls_frames; f != NULL; f = f->prev) {
        if (f->mod == mod) count++;
    }
    return count;
}

static uint32_t msys_next_nonzero_u32(uint32_t *counter) {
    uint32_t next = *counter + 1u;
    if (next == 0u) next = 1u;
    *counter = next;
    return next;
}

static uint64_t msys_next_nonzero_u64(uint64_t *counter) {
    uint64_t next = *counter + 1u;
    if (next == 0u) next = 1u;
    *counter = next;
    return next;
}

static uint64_t msys_splitmix64(uint64_t x) {
    x += 0x9E3779B97F4A7C15ULL;
    x = (x ^ (x >> 30)) * 0xBF58476D1CE4E5B9ULL;
    x = (x ^ (x >> 27)) * 0x94D049BB133111EBULL;
    return x ^ (x >> 31);
}

static uint64_t msys_current_pid(void) {
#ifdef _WIN32
    return (uint64_t)GetCurrentProcessId();
#else
    return (uint64_t)getpid();
#endif
}

/* Caller must hold g_rundir_lock. */
static uint64_t msys_next_run_nonce_locked(void) {
    if (g_run_nonce_state == 0u) {
        uint64_t seed = msys_current_pid() ^ (uint64_t)(uintptr_t)&g_run_nonce_state;
#ifdef _WIN32
        LARGE_INTEGER qpc;
        qpc.QuadPart = 0;
        (void)QueryPerformanceCounter(&qpc);
        seed ^= ((uint64_t)GetTickCount64() << 16) ^ (uint64_t)qpc.QuadPart ^
                ((uint64_t)GetCurrentThreadId() << 32);
#else
        struct timespec mono;
        struct timespec real;
        mono.tv_sec = 0;
        mono.tv_nsec = 0;
        real.tv_sec = 0;
        real.tv_nsec = 0;
        (void)clock_gettime(CLOCK_MONOTONIC, &mono);
        (void)clock_gettime(CLOCK_REALTIME, &real);
        seed ^= ((uint64_t)mono.tv_sec << 24) ^ (uint64_t)mono.tv_nsec ^
                ((uint64_t)real.tv_sec << 12) ^ ((uint64_t)real.tv_nsec << 3);
#endif
        g_run_nonce_state = msys_splitmix64(seed);
        if (g_run_nonce_state == 0u) g_run_nonce_state = 1u;
    } else {
        g_run_nonce_state = msys_splitmix64(g_run_nonce_state);
        if (g_run_nonce_state == 0u) g_run_nonce_state = 1u;
    }
    return g_run_nonce_state;
}

static int msys_slice_to_path(char *dst, size_t cap, const uint8_t *src, size_t len) {
    if (!dst || cap == 0u || !src || len == 0u || len >= cap) return 0;
    for (size_t i = 0u; i < len; i++) {
        if (src[i] == 0u) return 0;
        dst[i] = (char)src[i];
    }
    dst[len] = '\0';
    return 1;
}

static size_t msys_trim_trailing_sep(char *path) {
    size_t len = strlen(path);
#ifdef _WIN32
    while (len > 1u && (path[len - 1u] == '\\' || path[len - 1u] == '/')) {
        if (len == 3u && path[1] == ':') break;
        path[--len] = '\0';
    }
#else
    while (len > 1u && path[len - 1u] == '/') {
        path[--len] = '\0';
    }
#endif
    return len;
}

static void msys_write_trap(uint8_t *out, size_t out_len, const char *msg) {
    if (!out || out_len == 0u) return;
    if (!msg || msg[0] == '\0') msg = "trap";
    size_t n = strlen(msg);
    if (n >= out_len) n = out_len - 1u;
    memcpy(out, msg, n);
    out[n] = 0u;
}

static int msys_is_hex_ascii(char ch) {
    return (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
}

/* Parses "bmod_r<pid>_<16hex>" run directory names into *out_pid. */
static int msys_parse_run_tag(const char *name, uint64_t *out_pid) {
    if (!name || !out_pid) return 0;
    const char *p = name;
    if (strncmp(p, "bmod_r", 6u) != 0) return 0;
    p += 6u;
    if (*p < '0' || *p > '9') return 0;
    uint64_t pid = 0u;
    while (*p >= '0' && *p <= '9') {
        uint64_t d = (uint64_t)(*p - '0');
        if (pid > (UINT64_MAX - d) / 10u) return 0;
        pid = pid * 10u + d;
        p++;
    }
    if (*p != '_') return 0;
    p++;
    for (size_t i = 0u; i < 16u; i++) {
        if (!msys_is_hex_ascii(p[i])) return 0;
    }
    if (p[16] != '\0') return 0;
    *out_pid = pid;
    return 1;
}

static int msys_is_own_run_tag(const char *tag) {
    if (!tag || tag[0] == '\0') return 0;
    int owned = 0;
    msys_rundir_lock();
    for (uint32_t i = 0u; i < MSYS_DYN_MAX_RUN_DIRS; i++) {
        if (g_run_dirs[i].used && strcmp(g_run_dirs[i].run_tag, tag) == 0) {
            owned = 1;
            break;
        }
    }
    msys_rundir_unlock();
    return owned;
}

#ifdef _WIN32
static int msys_utf8_to_wide(const char *src, wchar_t *dst, int dst_cap) {
    if (!src || !dst || dst_cap <= 0) return 0;
    int n = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, src, -1, dst, dst_cap);
    return n > 0 ? 1 : 0;
}

static int msys_wide_ascii_to_cstr(const wchar_t *src, char *dst, size_t cap) {
    if (!src || !dst || cap == 0u) return 0;
    size_t i = 0u;
    while (src[i] != L'\0') {
        if (src[i] > 0x7Fu || i + 1u >= cap) return 0;
        dst[i] = (char)src[i];
        i++;
    }
    dst[i] = '\0';
    return 1;
}

int32_t msys_pid_is_alive(uint64_t pid) {
    if (pid == 0u || pid > (uint64_t)MAXDWORD) return 0;
    if ((DWORD)pid == GetCurrentProcessId()) return 1;
    HANDLE h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | SYNCHRONIZE, FALSE, (DWORD)pid);
    if (h) {
        // WaitForSingleObject distinguishes a running process from one that exited
        // with status 259 (STILL_ACTIVE) while another handle remains open.
        DWORD waited = WaitForSingleObject(h, 0u);
        if (waited == WAIT_TIMEOUT) {
            (void)CloseHandle(h);
            return 1;
        }
        if (waited == WAIT_OBJECT_0) {
            (void)CloseHandle(h);
            return 0;
        }
        DWORD code = 0u;
        int32_t alive = (GetExitCodeProcess(h, &code) && code == STILL_ACTIVE) ? 1 : 0;
        (void)CloseHandle(h);
        return alive;
    }
    if (GetLastError() != ERROR_ACCESS_DENIED) return 0;
    // Elevated or protected processes may deny SYNCHRONIZE while still allowing
    // PROCESS_QUERY_LIMITED_INFORMATION.
    h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, (DWORD)pid);
    if (!h) {
        return GetLastError() == ERROR_ACCESS_DENIED ? 1 : 0;
    }
    DWORD code = 0u;
    int32_t alive = (GetExitCodeProcess(h, &code) && code == STILL_ACTIVE) ? 1 : 0;
    (void)CloseHandle(h);
    return alive;
}

static int msys_parse_shadow_name_w(const wchar_t *name, uint32_t *out_slot, uint64_t *out_gen) {
    if (!name || !out_slot || !out_gen) return 0;
    const wchar_t *p = name;
    if (wcsncmp(p, L"bmod_s", 6u) != 0) return 0;
    p += 6u;
    if (*p < L'0' || *p > L'9') return 0;
    uint32_t sv = 0u;
    while (*p >= L'0' && *p <= L'9') {
        uint32_t d = (uint32_t)(*p - L'0');
        if (sv > (UINT32_MAX - d) / 10u) return 0;
        sv = sv * 10u + d;
        p++;
    }
    if (p[0] != L'_' || p[1] != L'g') return 0;
    p += 2u;
    if (*p < L'0' || *p > L'9') return 0;
    uint64_t gv = 0u;
    while (*p >= L'0' && *p <= L'9') {
        uint64_t d = (uint64_t)(*p - L'0');
        if (gv > (UINT64_MAX - d) / 10u) return 0;
        gv = gv * 10u + d;
        p++;
    }
    if (_wcsicmp(p, L"." MSYS_LIB_EXT) != 0) return 0;
    *out_slot = sv;
    *out_gen = gv;
    return 1;
}

static void msys_sweep_flat_shadows_w(const wchar_t *dir_w, const wchar_t *sep_w) {
    wchar_t pat_w[MSYS_DYN_RUN_DIR_CAP + 40u];
    int pn = swprintf(
        pat_w, sizeof(pat_w) / sizeof(pat_w[0]),
        L"%ls%lsbmod_s*_g*." MSYS_LIB_EXT, dir_w, sep_w
    );
    if (pn <= 0 || (size_t)pn >= sizeof(pat_w) / sizeof(pat_w[0])) return;
    WIN32_FIND_DATAW fd;
    HANDLE hf = FindFirstFileW(pat_w, &fd);
    if (hf == INVALID_HANDLE_VALUE) return;
    do {
        uint32_t pslot = 0u;
        uint64_t pgen = 0u;
        if ((fd.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) != 0u) {
            continue;
        }
        if (!msys_parse_shadow_name_w(fd.cFileName, &pslot, &pgen)) continue;
        wchar_t full[MSYS_DYN_RUN_DIR_CAP + 280u];
        int fn = swprintf(
            full, sizeof(full) / sizeof(full[0]), L"%ls%ls%ls", dir_w, sep_w, fd.cFileName
        );
        if (fn > 0 && (size_t)fn < sizeof(full) / sizeof(full[0])) {
            (void)DeleteFileW(full);
        }
    } while (FindNextFileW(hf, &fd));
    (void)FindClose(hf);
}

static int msys_run_dir_is_dead_w(const wchar_t *sub_w, uint64_t pid) {
    wchar_t lock_w[MSYS_DYN_RUN_DIR_CAP + 32u];
    int ln = swprintf(lock_w, sizeof(lock_w) / sizeof(lock_w[0]), L"%ls\\" MSYS_DYN_LOCK_FILE, sub_w);
    if (ln <= 0 || (size_t)ln >= sizeof(lock_w) / sizeof(lock_w[0])) return 0;
    HANDLE lh = CreateFileW(
        lock_w,
        GENERIC_WRITE,
        0u,
        NULL,
        OPEN_EXISTING,
        FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT,
        NULL
    );
    if (lh != INVALID_HANDLE_VALUE) {
        (void)CloseHandle(lh);
        return 1;
    }
    DWORD err = GetLastError();
    if (err == ERROR_FILE_NOT_FOUND || err == ERROR_PATH_NOT_FOUND) {
        return !msys_pid_is_alive(pid);
    }
    return 0;
}

static int msys_ensure_run_dir_w(
    const char *dir, const wchar_t *dir_w, const wchar_t *sep_w,
    wchar_t *out_w, size_t out_cap
) {
    int ok = 0;
    msys_rundir_lock();
    int free_idx = -1;
    for (uint32_t i = 0u; i < MSYS_DYN_MAX_RUN_DIRS; i++) {
        if (g_run_dirs[i].used && _stricmp(g_run_dirs[i].base_dir, dir) == 0) {
            wchar_t tag_w[MSYS_DYN_RUN_TAG_CAP];
            if (msys_utf8_to_wide(g_run_dirs[i].run_tag, tag_w, (int)MSYS_DYN_RUN_TAG_CAP)) {
                int n = swprintf(out_w, out_cap, L"%ls%ls%ls", dir_w, sep_w, tag_w);
                if (n > 0 && (size_t)n < out_cap) {
                    (void)CreateDirectoryW(dir_w, NULL);
                    (void)CreateDirectoryW(out_w, NULL);
                    ok = 1;
                }
            }
            msys_rundir_unlock();
            return ok;
        }
        if (!g_run_dirs[i].used && free_idx < 0) free_idx = (int)i;
    }

    (void)CreateDirectoryW(dir_w, NULL);
    unsigned long long pid = (unsigned long long)msys_current_pid();
    for (uint32_t attempt = 0u; attempt < MSYS_DYN_RUN_DIR_ATTEMPTS; attempt++) {
        unsigned long long nonce = (unsigned long long)msys_next_run_nonce_locked();
        char tag[MSYS_DYN_RUN_TAG_CAP];
        int tn = snprintf(tag, sizeof(tag), "bmod_r%llu_%016llx", pid, nonce);
        if (tn <= 0 || (size_t)tn >= sizeof(tag)) break;
        wchar_t tag_w[MSYS_DYN_RUN_TAG_CAP];
        if (!msys_utf8_to_wide(tag, tag_w, (int)MSYS_DYN_RUN_TAG_CAP)) break;
        int rn = swprintf(out_w, out_cap, L"%ls%ls%ls", dir_w, sep_w, tag_w);
        if (rn <= 0 || (size_t)rn >= out_cap) break;
        if (!CreateDirectoryW(out_w, NULL)) {
            if (GetLastError() == ERROR_ALREADY_EXISTS) continue;
            break;
        }
        if (free_idx >= 0) {
            HANDLE lh = INVALID_HANDLE_VALUE;
            wchar_t lock_w[MSYS_DYN_RUN_DIR_CAP + 32u];
            int ln = swprintf(
                lock_w, sizeof(lock_w) / sizeof(lock_w[0]), L"%ls\\" MSYS_DYN_LOCK_FILE, out_w
            );
            if (ln > 0 && (size_t)ln < sizeof(lock_w) / sizeof(lock_w[0])) {
                SECURITY_ATTRIBUTES sa;
                sa.nLength = (DWORD)sizeof(sa);
                sa.lpSecurityDescriptor = NULL;
                sa.bInheritHandle = FALSE;
                lh = CreateFileW(
                    lock_w,
                    GENERIC_WRITE,
                    0u,
                    &sa,
                    CREATE_NEW,
                    FILE_ATTRIBUTE_NORMAL | FILE_FLAG_DELETE_ON_CLOSE | FILE_FLAG_OPEN_REPARSE_POINT,
                    NULL
                );
            }
            if (lh != INVALID_HANDLE_VALUE) {
                g_run_dirs[free_idx].used = 1;
                size_t dlen = strlen(dir);
                if (dlen < sizeof(g_run_dirs[free_idx].base_dir)) {
                    memcpy(g_run_dirs[free_idx].base_dir, dir, dlen + 1u);
                }
                memcpy(g_run_dirs[free_idx].run_tag, tag, (size_t)tn + 1u);
                g_run_dirs[free_idx].lock_handle = lh;
            }
        }
        ok = 1;
        break;
    }
    msys_rundir_unlock();
    return ok;
}
#else
int32_t msys_pid_is_alive(uint64_t pid) {
    if (pid == 0u || pid > (uint64_t)INT_MAX) return 0;
    pid_t p = (pid_t)pid;
    if (p <= 0 || (uint64_t)p != pid) return 0;
    if (p == getpid()) return 1;
    if (kill(p, 0) != 0) {
        return errno == EPERM ? 1 : 0;
    }
    // kill(p, 0) still succeeds for unreaped zombies. Peek without reaping when
    // p is a direct child so callers can still collect its exit status.
    for (;;) {
        siginfo_t info;
        memset(&info, 0, sizeof(info));
        if (waitid(P_PID, (id_t)p, &info, WEXITED | WNOHANG | WNOWAIT) == 0) {
            return info.si_pid <= 0 ? 1 : 0;
        }
        if (errno != EINTR) break;
    }
#if defined(__linux__)
    // Non-child fallback: read /proc/<pid>/stat state without spawning ps.
    char stat_path[64];
    int pn = snprintf(stat_path, sizeof(stat_path), "/proc/%lld/stat", (long long)p);
    if (pn > 0 && (size_t)pn < sizeof(stat_path)) {
        int fd = open(stat_path, O_RDONLY | O_CLOEXEC);
        if (fd >= 0) {
            char buf[512];
            ssize_t nr = -1;
            do {
                nr = read(fd, buf, sizeof(buf) - 1u);
            } while (nr < 0 && errno == EINTR);
            (void)close(fd);
            if (nr > 0) {
                buf[nr] = '\0';
                const char *rp = strrchr(buf, ')');
                if (rp && rp[1] == ' ' && (rp[2] == 'Z' || rp[2] == 'X' || rp[2] == 'x')) {
                    return 0;
                }
            }
        }
    }
#elif defined(__APPLE__)
    // Non-child fallback: query kinfo_proc.kp_proc.p_stat without spawning ps.
    int mib[4] = { CTL_KERN, KERN_PROC, KERN_PROC_PID, (int)p };
    struct kinfo_proc kp;
    memset(&kp, 0, sizeof(kp));
    size_t kp_len = sizeof(kp);
    if (sysctl(mib, 4u, &kp, &kp_len, NULL, 0u) == 0) {
        if (kp_len == 0u || (kp_len >= sizeof(kp) && kp.kp_proc.p_stat == SZOMB)) {
            return 0;
        }
    }
#endif
    return 1;
}

static int msys_copy_file_posix_excl(const char *src, const char *dst, int *exists_out) {
    if (exists_out) *exists_out = 0;
    // O_NONBLOCK prevents blocking forever on a FIFO with no writer before fstat rejects it.
    int in_fd = open(src, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    if (in_fd < 0) return 0;
    struct stat in_st;
    if (fstat(in_fd, &in_st) != 0 || !S_ISREG(in_st.st_mode)) {
        (void)close(in_fd);
        return 0;
    }
    int out_fd = open(dst, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, (mode_t)0700);
    if (out_fd < 0) {
        if (errno == EEXIST && exists_out) *exists_out = 1;
        (void)close(in_fd);
        return 0;
    }
    uint8_t buf[16384];
    int ok = 1;
    for (;;) {
        ssize_t r = read(in_fd, buf, sizeof(buf));
        if (r == 0) break;
        if (r < 0) {
            if (errno == EINTR) continue;
            ok = 0;
            break;
        }
        ssize_t off = 0;
        while (off < r) {
            ssize_t w = write(out_fd, buf + off, (size_t)(r - off));
            if (w <= 0) {
                if (w < 0 && errno == EINTR) continue;
                ok = 0;
                break;
            }
            off += w;
        }
        if (!ok) break;
    }
    (void)close(in_fd);
    if (close(out_fd) != 0) ok = 0;
    if (!ok) (void)unlink(dst);
    return ok;
}

static int msys_parse_shadow_name(const char *name, uint32_t *out_slot, uint64_t *out_gen) {
    if (!name || !out_slot || !out_gen) return 0;
    const char *p = name;
    if (strncmp(p, "bmod_s", 6u) != 0) return 0;
    p += 6u;
    if (*p < '0' || *p > '9') return 0;
    uint32_t sv = 0u;
    while (*p >= '0' && *p <= '9') {
        uint32_t d = (uint32_t)(*p - '0');
        if (sv > (UINT32_MAX - d) / 10u) return 0;
        sv = sv * 10u + d;
        p++;
    }
    if (p[0] != '_' || p[1] != 'g') return 0;
    p += 2u;
    if (*p < '0' || *p > '9') return 0;
    uint64_t gv = 0u;
    while (*p >= '0' && *p <= '9') {
        uint64_t d = (uint64_t)(*p - '0');
        if (gv > (UINT64_MAX - d) / 10u) return 0;
        gv = gv * 10u + d;
        p++;
    }
    if (strcmp(p, "." MSYS_LIB_EXT) != 0) return 0;
    *out_slot = sv;
    *out_gen = gv;
    return 1;
}

static void msys_sweep_flat_shadows_posix(const char *dir, const char *sep) {
    DIR *d = opendir(dir);
    if (!d) return;
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        uint32_t pslot = 0u;
        uint64_t pgen = 0u;
        if (!msys_parse_shadow_name(ent->d_name, &pslot, &pgen)) continue;
        char full[MSYS_DYN_RUN_DIR_CAP + 280u];
        int fn = snprintf(full, sizeof(full), "%s%s%s", dir, sep, ent->d_name);
        if (fn > 0 && (size_t)fn < sizeof(full)) {
            struct stat st;
            if (lstat(full, &st) == 0 && S_ISREG(st.st_mode)) {
                (void)unlink(full);
            }
        }
    }
    (void)closedir(d);
}

/* Only call after verifying msys_is_own_run_tag(tag) is false so we never open
 * and close an fd referring to our own process's fcntl-locked owner.lock. */
static int msys_run_dir_is_dead_posix(const char *sub, uint64_t pid) {
    char lock_path[MSYS_DYN_RUN_DIR_CAP + 32u];
    int ln = snprintf(lock_path, sizeof(lock_path), "%s/" MSYS_DYN_LOCK_FILE, sub);
    if (ln <= 0 || (size_t)ln >= sizeof(lock_path)) return 0;
    int fd = open(lock_path, O_RDWR | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) {
        if (errno == ENOENT) return !msys_pid_is_alive(pid);
        return 0;
    }
    struct flock fl;
    memset(&fl, 0, sizeof(fl));
    fl.l_type = (short)F_WRLCK;
    fl.l_whence = (short)SEEK_SET;
    fl.l_start = (off_t)0;
    fl.l_len = (off_t)0;
    int dead = (fcntl(fd, F_SETLK, &fl) == 0) ? 1 : 0;
    (void)close(fd);
    return dead;
}

static int msys_ensure_run_dir_posix(const char *dir, const char *sep, char *out, size_t out_cap) {
    int ok = 0;
    msys_rundir_lock();
    int free_idx = -1;
    for (uint32_t i = 0u; i < MSYS_DYN_MAX_RUN_DIRS; i++) {
        if (g_run_dirs[i].used && strcmp(g_run_dirs[i].base_dir, dir) == 0) {
            int n = snprintf(out, out_cap, "%s%s%s", dir, sep, g_run_dirs[i].run_tag);
            if (n > 0 && (size_t)n < out_cap) {
                (void)mkdir(dir, (mode_t)0755);
                (void)mkdir(out, (mode_t)0700);
                ok = 1;
            }
            msys_rundir_unlock();
            return ok;
        }
        if (!g_run_dirs[i].used && free_idx < 0) free_idx = (int)i;
    }

    (void)mkdir(dir, (mode_t)0755);
    unsigned long long pid = (unsigned long long)msys_current_pid();
    for (uint32_t attempt = 0u; attempt < MSYS_DYN_RUN_DIR_ATTEMPTS; attempt++) {
        unsigned long long nonce = (unsigned long long)msys_next_run_nonce_locked();
        char tag[MSYS_DYN_RUN_TAG_CAP];
        int tn = snprintf(tag, sizeof(tag), "bmod_r%llu_%016llx", pid, nonce);
        if (tn <= 0 || (size_t)tn >= sizeof(tag)) break;
        int rn = snprintf(out, out_cap, "%s%s%s", dir, sep, tag);
        if (rn <= 0 || (size_t)rn >= out_cap) break;
        if (mkdir(out, (mode_t)0700) != 0) {
            if (errno == EEXIST) continue;
            break;
        }
        if (free_idx >= 0) {
            char lock_path[MSYS_DYN_RUN_DIR_CAP + 32u];
            int ln = snprintf(lock_path, sizeof(lock_path), "%s/" MSYS_DYN_LOCK_FILE, out);
            int fd = -1;
            if (ln > 0 && (size_t)ln < sizeof(lock_path)) {
                fd = open(lock_path, O_RDWR | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, (mode_t)0600);
                if (fd >= 0) {
                    struct flock fl;
                    memset(&fl, 0, sizeof(fl));
                    fl.l_type = (short)F_WRLCK;
                    fl.l_whence = (short)SEEK_SET;
                    fl.l_start = (off_t)0;
                    fl.l_len = (off_t)0;
                    if (fcntl(fd, F_SETLK, &fl) != 0) {
                        (void)close(fd);
                        (void)unlink(lock_path);
                        fd = -1;
                    }
                }
            }
            if (fd >= 0) {
                g_run_dirs[free_idx].used = 1;
                size_t dlen = strlen(dir);
                if (dlen < sizeof(g_run_dirs[free_idx].base_dir)) {
                    memcpy(g_run_dirs[free_idx].base_dir, dir, dlen + 1u);
                }
                memcpy(g_run_dirs[free_idx].run_tag, tag, (size_t)tn + 1u);
                g_run_dirs[free_idx].lock_handle = fd;
            }
        }
        ok = 1;
        break;
    }
    msys_rundir_unlock();
    return ok;
}
#endif

/* Invokes mod->entry while keeping g_tls_frames pushed across entry, trap
 * checks, and thread lifecycle hooks. Pairs thread_enter/thread_leave strictly
 * around the outermost active frame for mod on this thread so idle threads
 * never retain stale registrations and same-slot nested replacements never
 * collide or duplicate registrations. Caller must hold a live reference to mod
 * and must NOT hold g_dyn_lock or g_rundir_lock. */
static int64_t msys_dyn_invoke_entry(
    MsysDynModule *mod,
    uint64_t op, uint64_t a0, uint64_t a1,
    uint8_t *trap_out, size_t trap_len,
    int *trapped_out
) {
    if (trapped_out) *trapped_out = 0;
    if (!mod || !mod->entry) return -1;

    int is_outermost = (msys_tls_count_refs(mod) == 0u);
    MsysDynFrame frame;
    frame.mod = mod;
    frame.prev = g_tls_frames;
    g_tls_frames = &frame;

    int did_enter = 0;
    if (is_outermost && mod->thread_enter) {
        if (mod->thread_enter() < 0) {
            if (trapped_out) *trapped_out = 1;
            msys_write_trap(trap_out, trap_len, "bmod_thread_enter failed");
            g_tls_frames = frame.prev;
            return -1;
        }
        did_enter = 1;
    }

    int64_t res = mod->entry(op, a0, a1);
    if (mod->last_trap && mod->last_trap() != 0) {
        if (trapped_out) *trapped_out = 1;
        const char *msg = mod->last_trap_msg ? mod->last_trap_msg() : NULL;
        msys_write_trap(trap_out, trap_len, msg);
        /* Nested call into the same fused module (e.g. cross-mod BMOD_OP_SERVICE_CALL):
         * run a trivial ABI_VER query to reset the module's per-thread last_trap flag
         * so the outer caller slot is not falsely blamed for the callee's trap. */
        if (!is_outermost && op != BMOD_OP_ABI_VER) {
            (void)mod->entry(BMOD_OP_ABI_VER, 0u, 0u);
        }
    }

    if (did_enter && mod->thread_leave) {
        mod->thread_leave();
    }
    g_tls_frames = frame.prev;
    return res;
}

static void msys_dyn_free_module(MsysDynModule *mod) {
    if (!mod) return;
#ifndef _WIN32
    if (mod->shadow_path[0] != '\0') {
        (void)unlink(mod->shadow_path);
    }
#endif
    free(mod);
}

/* Runs BMOD_OP_SHUTDOWN once (caller must have already set mod->shutdown_done = 1
 * and mod->shutdown_running = 1 under g_dyn_lock, and must NOT hold g_dyn_lock),
 * then frees mod if no hook_refs or job_refs remain. If a background job ignored
 * cancellation and still holds job_refs > 0, mod stays alive (and the library
 * stays mapped per BLD-001) until the last job_ref exits and frees mod without
 * calling BMOD_OP_SHUTDOWN again. */
static void msys_dyn_run_shutdown_and_release(MsysDynModule *mod, uint8_t *trap_out, size_t trap_len) {
    if (!mod) return;
    if (mod->entry && !mod->init_failed) {
        (void)msys_dyn_invoke_entry(mod, BMOD_OP_SHUTDOWN, 0u, 0u, trap_out, trap_len, NULL);
    }
    msys_dyn_lock();
    mod->shutdown_running = 0;
    int do_free = (mod->hook_refs == 0u && mod->job_refs == 0u);
    msys_dyn_unlock();
    if (do_free) {
        msys_dyn_free_module(mod);
    }
}

/* Caller must hold g_dyn_lock. Closes the per-slot fast path before mutating
 * s->mod. On the 0 -> SLOW transition, if any fast-path readers are active on
 * s->fast_mod, pins s->fast_mod with one hook_ref (reserved by keeping
 * slow-path hook_refs < UINT32_MAX - 1) so s->fast_mod stays alive and
 * immutable until the last in-flight fast-path reader exits. */
static void msys_dyn_slot_enter_slow_locked(MsysDynSlot *s) {
    uint32_t prev = msys_dyn_fetch_or_u32_acq_rel(&s->state, MSYS_DYN_SLOT_SLOW);
    if ((prev & MSYS_DYN_SLOT_SLOW) == 0u) {
        if ((prev & MSYS_DYN_SLOT_COUNT_MASK) > 0u && s->fast_mod != NULL) {
            s->fast_mod->hook_refs++;
            s->fast_mod_pinned = 1;
        }
    }
}

/* Caller must hold g_dyn_lock. If s is in SLOW mode and all in-flight
 * fast-path readers have exited, drops any pinned hook_ref on the previous
 * s->fast_mod, publishes the current live s->mod (or NULL) into s->fast_mod,
 * and reopens the fast path with a release store. Returns a module that the
 * caller must pass to msys_dyn_run_shutdown_and_release after unlocking
 * g_dyn_lock (when a deferred re-entrant retirement just dropped to 0 refs). */
static MsysDynModule *msys_dyn_slot_try_reopen_locked(MsysDynSlot *s) {
    uint32_t st = msys_dyn_load_u32_acq(&s->state);
    if ((st & MSYS_DYN_SLOT_SLOW) == 0u || (st & MSYS_DYN_SLOT_COUNT_MASK) != 0u) {
        return NULL;
    }
    MsysDynModule *to_shutdown = NULL;
    if (s->fast_mod_pinned) {
        MsysDynModule *fm = s->fast_mod;
        s->fast_mod_pinned = 0;
        s->fast_mod = NULL;
        fm->hook_refs--;
        if (fm->hook_refs > 0u && fm->retired) {
            msys_dyn_cv_wake_all();
        } else if (fm->hook_refs == 0u && !fm->shutdown_done) {
            fm->shutdown_done = 1;
            fm->shutdown_running = 1;
            to_shutdown = fm;
        }
    }
    MsysDynModule *cur = s->mod;
    s->fast_mod = (cur != NULL && !cur->retired && cur->entry != NULL) ? cur : NULL;
    msys_dyn_store_u32_rel(&s->state, 0u);
    return to_shutdown;
}

static void msys_dyn_slot_finish_drain(MsysDynSlot *s) {
    msys_dyn_lock();
    MsysDynModule *to_shutdown = msys_dyn_slot_try_reopen_locked(s);
    msys_dyn_unlock();
    if (to_shutdown) {
        msys_dyn_run_shutdown_and_release(to_shutdown, NULL, 0u);
    }
}

/* Caller must hold g_dyn_lock, own the slot's 1 hook_ref to old, and have
 * already detached old from g_slots[slot].mod with old->retired = 1.
 * Only top-level callers (g_tls_frames == NULL) wait synchronously for active
 * hook calls to drain and up to job_wait_ms for active job calls to drain; any
 * caller currently inside a module frame defers shutdown to the last hook_ref to
 * avoid AB-BA cross-slot retirement deadlocks. Always releases g_dyn_lock. */
static void msys_dyn_drain_and_finalize_locked(
    MsysDynModule *old,
    uint32_t job_wait_ms,
    uint8_t *trap_out,
    size_t trap_len
) {
    if (g_tls_frames == NULL) {
        while (old->hook_refs > 1u) {
            msys_dyn_cv_wait();
        }
        if (old->job_refs > 0u && job_wait_ms > 0u) {
            uint64_t start_ms = msys_dyn_mono_ms();
            while (old->job_refs > 0u) {
                uint64_t now_ms = msys_dyn_mono_ms();
                uint64_t elapsed = now_ms > start_ms ? (now_ms - start_ms) : 0u;
                if (elapsed >= (uint64_t)job_wait_ms) break;
                uint32_t rem = (uint32_t)((uint64_t)job_wait_ms - elapsed);
                msys_dyn_cv_wait_ms(rem);
            }
        }
    }
    old->hook_refs--;
    int do_shutdown = (old->hook_refs == 0u && !old->shutdown_done);
    if (do_shutdown) {
        old->shutdown_done = 1;
        old->shutdown_running = 1;
    }
    msys_dyn_unlock();
    if (do_shutdown) {
        msys_dyn_run_shutdown_and_release(old, trap_out, trap_len);
    }
}

void msys_dyn_sweep_stale(const uint8_t *shadow_dir, size_t dir_len) {
    char dir[MSYS_DYN_PATH_CAP];
    if (!msys_slice_to_path(dir, sizeof(dir), shadow_dir, dir_len)) return;
    size_t dlen = msys_trim_trailing_sep(dir);
    if (dlen == 0u) return;
#ifdef _WIN32
    const char *sep = (dir[dlen - 1u] == '\\' || dir[dlen - 1u] == '/') ? "" : "\\";
    const wchar_t *sep_w = (sep[0] == '\0') ? L"" : L"\\";
    wchar_t dir_w[MSYS_DYN_PATH_CAP];
    if (!msys_utf8_to_wide(dir, dir_w, (int)MSYS_DYN_PATH_CAP)) return;

    wchar_t pat_w[MSYS_DYN_PATH_CAP + 24u];
    int pn = swprintf(pat_w, sizeof(pat_w) / sizeof(pat_w[0]), L"%ls%lsbmod_r*", dir_w, sep_w);
    if (pn > 0 && (size_t)pn < sizeof(pat_w) / sizeof(pat_w[0])) {
        WIN32_FIND_DATAW fd;
        HANDLE hf = FindFirstFileW(pat_w, &fd);
        if (hf != INVALID_HANDLE_VALUE) {
            do {
                if ((fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0u) continue;
                if ((fd.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u) continue;
                char tag[MSYS_DYN_RUN_TAG_CAP];
                uint64_t pid = 0u;
                if (!msys_wide_ascii_to_cstr(fd.cFileName, tag, sizeof(tag))) continue;
                if (!msys_parse_run_tag(tag, &pid)) continue;
                if (msys_is_own_run_tag(tag)) continue;
                wchar_t sub_w[MSYS_DYN_RUN_DIR_CAP];
                int sn = swprintf(
                    sub_w, sizeof(sub_w) / sizeof(sub_w[0]), L"%ls%ls%ls", dir_w, sep_w, fd.cFileName
                );
                if (sn <= 0 || (size_t)sn >= sizeof(sub_w) / sizeof(sub_w[0])) continue;
                if (!msys_run_dir_is_dead_w(sub_w, pid)) continue;
                msys_sweep_flat_shadows_w(sub_w, L"\\");
                wchar_t lock_w[MSYS_DYN_RUN_DIR_CAP + 32u];
                int ln = swprintf(
                    lock_w, sizeof(lock_w) / sizeof(lock_w[0]),
                    L"%ls\\" MSYS_DYN_LOCK_FILE, sub_w
                );
                if (ln > 0 && (size_t)ln < sizeof(lock_w) / sizeof(lock_w[0])) {
                    (void)DeleteFileW(lock_w);
                }
                (void)RemoveDirectoryW(sub_w);
            } while (FindNextFileW(hf, &fd));
            (void)FindClose(hf);
        }
    }
    /* Remove any legacy flat bmod_s*_g*.dll files left by older runtimes. */
    msys_sweep_flat_shadows_w(dir_w, sep_w);
#else
    const char *sep = (dir[dlen - 1u] == '/') ? "" : "/";
    DIR *d = opendir(dir);
    if (!d) return;
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        uint64_t pid = 0u;
        if (!msys_parse_run_tag(ent->d_name, &pid)) continue;
        if (msys_is_own_run_tag(ent->d_name)) continue;
        char sub[MSYS_DYN_RUN_DIR_CAP];
        int sn = snprintf(sub, sizeof(sub), "%s%s%s", dir, sep, ent->d_name);
        if (sn <= 0 || (size_t)sn >= sizeof(sub)) continue;
        struct stat st;
        if (lstat(sub, &st) != 0 || !S_ISDIR(st.st_mode)) continue;
        if (!msys_run_dir_is_dead_posix(sub, pid)) continue;
        msys_sweep_flat_shadows_posix(sub, "/");
        char lock_path[MSYS_DYN_RUN_DIR_CAP + 32u];
        int ln = snprintf(lock_path, sizeof(lock_path), "%s/" MSYS_DYN_LOCK_FILE, sub);
        if (ln > 0 && (size_t)ln < sizeof(lock_path)) {
            (void)unlink(lock_path);
        }
        (void)rmdir(sub);
    }
    (void)closedir(d);
    /* Remove any legacy flat bmod_s*_g*.{so,dylib} files left by older runtimes. */
    msys_sweep_flat_shadows_posix(dir, sep);
#endif
}

/* Shuts the module in slot down and empties slot. trap_out receives the trap of
 * BMOD_OP_SHUTDOWN, unless another call still runs the module: then the last one
 * to leave shuts it down, and nobody is left to tell. */
void msys_dyn_retire_slot_wait(uint32_t slot, uint32_t job_wait_ms, uint8_t *trap_out, size_t trap_len) {
    if (trap_out && trap_len > 0u) trap_out[0] = 0u;
    if (slot >= MSYS_DYN_MAX_SLOTS) return;
    msys_dyn_lock();
    MsysDynSlot *s = &g_slots[slot];
    MsysDynModule *old = s->mod;
    if (!old) {
        msys_dyn_unlock();
        return;
    }
    msys_dyn_slot_enter_slow_locked(s);
    s->mod = NULL;
    old->retired = 1;
    MsysDynModule *reopen_shutdown = msys_dyn_slot_try_reopen_locked(s);
    msys_dyn_drain_and_finalize_locked(old, job_wait_ms, trap_out, trap_len);
    if (reopen_shutdown) {
        msys_dyn_run_shutdown_and_release(reopen_shutdown, NULL, 0u);
    }
}

void msys_dyn_retire_slot_ex(uint32_t slot, uint8_t *trap_out, size_t trap_len) {
    msys_dyn_retire_slot_wait(slot, MSYS_DYN_DEFAULT_JOB_WAIT_MS, trap_out, trap_len);
}

void msys_dyn_retire_slot(uint32_t slot) {
    msys_dyn_retire_slot_ex(slot, NULL, 0u);
}

/* Stages a dynamic library into an isolated per-run shadow directory with
 * exclusive file creation, requires both bmod_entry and bmod_cdylib_last_trap,
 * and optionally validates BMOD_OP_ABI_VER (when expected_abi != 0) and runs
 * init_op (BMOD_OP_INIT or BMOD_OP_DESERIALIZE) BEFORE replacing the live
 * module in slot. On any failure the previous live module and slot generation
 * remain untouched.
 * Returns 0 on success, -1 invalid args, -2 shadow dir/copy failed,
 * -3 load failed, -4 missing required export, -5 OOM, -6 ABI check failed,
 * -7 init/deserialize returned non-zero or trapped. */
int32_t msys_dyn_load_slot_ex(
    uint32_t slot,
    const uint8_t *dll_path, size_t dll_len,
    const uint8_t *shadow_dir, size_t dir_len,
    int64_t expected_abi,
    uint64_t init_op, uint64_t init_a0, uint64_t init_a1,
    uint8_t *trap_out, size_t trap_len
) {
    if (trap_out && trap_len > 0u) trap_out[0] = 0u;
    if (slot >= MSYS_DYN_MAX_SLOTS) return -1;
    if (init_op != 0u && init_op != BMOD_OP_INIT && init_op != BMOD_OP_DESERIALIZE) return -1;

    char src[MSYS_DYN_PATH_CAP];
    char dir[MSYS_DYN_PATH_CAP];
    if (!msys_slice_to_path(src, sizeof(src), dll_path, dll_len)) return -1;
    if (!msys_slice_to_path(dir, sizeof(dir), shadow_dir, dir_len)) return -1;
    size_t dlen = msys_trim_trailing_sep(dir);
    if (dlen == 0u) return -1;

    msys_dyn_lock();
    g_slots[slot].loading++;
    msys_dyn_unlock();

    msys_lib_t handle = NULL;
    uint64_t chosen_shadow = 0u;
#ifdef _WIN32
    const char *sep = (dir[dlen - 1u] == '\\' || dir[dlen - 1u] == '/') ? "" : "\\";
    const wchar_t *sep_w = (sep[0] == '\0') ? L"" : L"\\";
    wchar_t src_w[MSYS_DYN_PATH_CAP];
    wchar_t dir_w[MSYS_DYN_PATH_CAP];
    wchar_t run_dir_w[MSYS_DYN_RUN_DIR_CAP];
    wchar_t dst_w[MSYS_DYN_SHADOW_CAP];
    if (!msys_utf8_to_wide(src, src_w, (int)MSYS_DYN_PATH_CAP) ||
        !msys_utf8_to_wide(dir, dir_w, (int)MSYS_DYN_PATH_CAP)) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -1;
    }
    if (!msys_ensure_run_dir_w(dir, dir_w, sep_w, run_dir_w, MSYS_DYN_RUN_DIR_CAP)) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -2;
    }
    int copied = 0;
    for (uint32_t attempt = 0u; attempt < MSYS_DYN_CREATE_ATTEMPTS; attempt++) {
        msys_dyn_lock();
        uint64_t next_shadow = msys_next_nonzero_u64(&g_slots[slot].shadow_gen);
        msys_dyn_unlock();
        int dn = swprintf(
            dst_w, MSYS_DYN_SHADOW_CAP,
            L"%ls\\bmod_s%u_g%llu." MSYS_LIB_EXT,
            run_dir_w, (unsigned int)slot, (unsigned long long)next_shadow
        );
        if (dn <= 0 || (size_t)dn >= MSYS_DYN_SHADOW_CAP) {
            msys_dyn_lock();
            g_slots[slot].loading--;
            msys_dyn_unlock();
            return -1;
        }
        /* bFailIfExists = TRUE guarantees we never overwrite an existing image. */
        if (CopyFileW(src_w, dst_w, TRUE)) {
            chosen_shadow = next_shadow;
            copied = 1;
            break;
        }
        DWORD err = GetLastError();
        if (err != ERROR_FILE_EXISTS && err != ERROR_ALREADY_EXISTS) {
            break;
        }
    }
    if (!copied) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -2;
    }
    handle = LoadLibraryW(dst_w);
    if (!handle) {
        (void)DeleteFileW(dst_w);
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -3;
    }
    msys_dyn_record_cdylib_loaded();
#define DYN_SYM(field, sym_name) do { \
    FARPROC sym_ptr = GetProcAddress(handle, sym_name); \
    memcpy(&ns.field, &sym_ptr, sizeof(ns.field)); \
} while (0)
#else
    const char *sep = (dir[dlen - 1u] == '/') ? "" : "/";
    char run_dir[MSYS_DYN_RUN_DIR_CAP];
    char dst[MSYS_DYN_SHADOW_CAP];
    size_t dst_len = 0u;
    if (!msys_ensure_run_dir_posix(dir, sep, run_dir, sizeof(run_dir))) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -2;
    }
    int copied = 0;
    for (uint32_t attempt = 0u; attempt < MSYS_DYN_CREATE_ATTEMPTS; attempt++) {
        msys_dyn_lock();
        uint64_t next_shadow = msys_next_nonzero_u64(&g_slots[slot].shadow_gen);
        msys_dyn_unlock();
        int dn = snprintf(
            dst, sizeof(dst),
            "%s/bmod_s%u_g%llu." MSYS_LIB_EXT,
            run_dir, (unsigned int)slot, (unsigned long long)next_shadow
        );
        if (dn <= 0 || (size_t)dn >= sizeof(dst)) {
            msys_dyn_lock();
            g_slots[slot].loading--;
            msys_dyn_unlock();
            return -1;
        }
        int exists = 0;
        if (msys_copy_file_posix_excl(src, dst, &exists)) {
            chosen_shadow = next_shadow;
            dst_len = (size_t)dn;
            copied = 1;
            break;
        }
        if (!exists) break;
    }
    if (!copied) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -2;
    }
    handle = dlopen(dst, RTLD_NOW | RTLD_LOCAL);
    if (!handle) {
        (void)unlink(dst);
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -3;
    }
    msys_dyn_record_cdylib_loaded();
#define DYN_SYM(field, sym_name) do { \
    void *sym_ptr = dlsym(handle, sym_name); \
    memcpy(&ns.field, &sym_ptr, sizeof(ns.field)); \
} while (0)
#endif

    MsysDynModule ns;
    memset(&ns, 0, sizeof(ns));
    ns.shadow_gen = chosen_shadow;
    DYN_SYM(entry, "bmod_entry");
    DYN_SYM(thread_enter, "bmod_thread_enter");
    DYN_SYM(thread_leave, "bmod_thread_leave");
    DYN_SYM(last_trap, "bmod_cdylib_last_trap");
    DYN_SYM(last_trap_msg, "bmod_last_trap_msg");
#undef DYN_SYM

    /* Require the prefixed trap-status hook so modules built without
     * --rt-prefix bmod cannot silently hide traps behind a zero return.
     * Do not increment g_slots[slot].gen on failure. */
    if (!ns.entry || !ns.last_trap || (!ns.thread_enter != !ns.thread_leave)) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
#ifndef _WIN32
        (void)unlink(dst);
#endif
        return -4;
    }

    MsysDynModule *mod = (MsysDynModule *)calloc(1u, sizeof(*mod));
    if (!mod) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
#ifndef _WIN32
        (void)unlink(dst);
#endif
        return -5;
    }
    *mod = ns;
    mod->hook_refs = 1u;
    mod->job_refs = 0u;
    mod->shutdown_done = 0;
    mod->shutdown_running = 0;
#ifndef _WIN32
    memcpy(mod->shadow_path, dst, dst_len + 1u);
#endif

    if (expected_abi != 0) {
        int trapped = 0;
        int64_t ver = msys_dyn_invoke_entry(
            mod, BMOD_OP_ABI_VER, 0u, 0u, trap_out, trap_len, &trapped
        );
        if (trapped || ver != expected_abi) {
            mod->init_failed = 1;
            mod->shutdown_done = 1;
            msys_dyn_lock();
            g_slots[slot].loading--;
            msys_dyn_unlock();
            msys_dyn_free_module(mod);
            return -6;
        }
    }

    if (init_op != 0u) {
        if (trap_out && trap_len > 0u) trap_out[0] = 0u;
        int trapped = 0;
        int64_t irc = msys_dyn_invoke_entry(
            mod, init_op, init_a0, init_a1, trap_out, trap_len, &trapped
        );
        if (trapped || irc != 0) {
            mod->init_failed = 1;
            mod->shutdown_done = 1;
            msys_dyn_lock();
            g_slots[slot].loading--;
            msys_dyn_unlock();
            msys_dyn_free_module(mod);
            return -7;
        }
    }

    for (;;) {
        msys_dyn_lock();
        MsysDynSlot *s = &g_slots[slot];
        MsysDynModule *old = s->mod;
        if (!old) {
            msys_dyn_slot_enter_slow_locked(s);
            mod->gen = msys_next_nonzero_u32(&s->gen);
            s->mod = mod;
            s->loading--;
            MsysDynModule *reopen_shutdown = msys_dyn_slot_try_reopen_locked(s);
            msys_dyn_unlock();
            if (reopen_shutdown) {
                msys_dyn_run_shutdown_and_release(reopen_shutdown, NULL, 0u);
            }
            return 0;
        }
        msys_dyn_slot_enter_slow_locked(s);
        s->mod = NULL;
        old->retired = 1;
        MsysDynModule *reopen_shutdown = msys_dyn_slot_try_reopen_locked(s);
        msys_dyn_drain_and_finalize_locked(old, MSYS_DYN_DEFAULT_JOB_WAIT_MS, NULL, 0u);
        if (reopen_shutdown) {
            msys_dyn_run_shutdown_and_release(reopen_shutdown, NULL, 0u);
        }
    }
}

int32_t msys_dyn_load_slot(
    uint32_t slot,
    const uint8_t *dll_path, size_t dll_len,
    const uint8_t *shadow_dir, size_t dir_len
) {
    return msys_dyn_load_slot_ex(
        slot, dll_path, dll_len, shadow_dir, dir_len, 0, 0u, 0u, 0u, NULL, 0u
    );
}

int64_t msys_dyn_call(
    uint32_t slot, uint64_t op, uint64_t a0, uint64_t a1,
    uint8_t *trap_out, size_t trap_len
) {
    if (trap_out && trap_len > 0u) trap_out[0] = 0u;
    if (slot >= MSYS_DYN_MAX_SLOTS) return -1;
    /* Reserve BMOD_OP_SHUTDOWN strictly for msys_dyn_finalize_module so direct
     * calls cannot bypass retirement ordering or double-shut-down a module. */
    if (op == BMOD_OP_SHUTDOWN) return -1;

    MsysDynSlot *s = &g_slots[slot];
    /* Fast path for steady-state calls: acquire a per-slot reader count with
     * zero g_dyn_lock traffic. INIT/DESERIALIZE take the slow path because a
     * failure detaches s->mod. While SLOW is clear, s->fast_mod is immutable
     * and only its immutable function-pointer fields are read during invoke. */
    if (op != BMOD_OP_INIT && op != BMOD_OP_DESERIALIZE) {
        uint32_t st = msys_dyn_load_u32_relaxed(&s->state);
        while ((st & MSYS_DYN_SLOT_SLOW) == 0u && st < MSYS_DYN_SLOT_COUNT_MASK) {
            if (msys_dyn_cas_weak_u32_acq(&s->state, &st, st + 1u)) {
                MsysDynModule *fast_mod = s->fast_mod;
                int64_t fast_res = -1;
                if (fast_mod != NULL) {
                    fast_res = msys_dyn_invoke_entry(
                        fast_mod, op, a0, a1, trap_out, trap_len, NULL
                    );
                }
                uint32_t prev = msys_dyn_fetch_sub_u32_acq_rel(&s->state, 1u);
                if (prev == (MSYS_DYN_SLOT_SLOW | 1u)) {
                    msys_dyn_slot_finish_drain(s);
                }
                return fast_res;
            }
        }
    }

    msys_dyn_lock();
    MsysDynModule *mod = s->mod;
    /* Reserve 1 hook_ref below UINT32_MAX for msys_dyn_slot_enter_slow_locked. */
    if (!mod || !mod->entry || mod->retired || mod->hook_refs >= UINT32_MAX - 1u) {
        msys_dyn_unlock();
        return -1;
    }
    mod->hook_refs++;
    msys_dyn_unlock();

    int trapped = 0;
    int64_t res = msys_dyn_invoke_entry(mod, op, a0, a1, trap_out, trap_len, &trapped);
    int init_fail = ((op == BMOD_OP_INIT || op == BMOD_OP_DESERIALIZE) && (trapped || res != 0));

    msys_dyn_lock();
    MsysDynModule *reopen_shutdown = NULL;
    if (init_fail) {
        mod->init_failed = 1;
        if (s->mod == mod && !mod->retired) {
            msys_dyn_slot_enter_slow_locked(s);
            s->mod = NULL;
            mod->retired = 1;
            mod->hook_refs--;
            reopen_shutdown = msys_dyn_slot_try_reopen_locked(s);
        }
    }
    mod->hook_refs--;
    uint32_t rem = mod->hook_refs;
    if (rem > 0u && mod->retired) {
        msys_dyn_cv_wake_all();
    }
    int do_shutdown = (rem == 0u && !mod->shutdown_done);
    if (do_shutdown) {
        mod->shutdown_done = 1;
        mod->shutdown_running = 1;
    }
    msys_dyn_unlock();

    if (do_shutdown) {
        msys_dyn_run_shutdown_and_release(mod, NULL, 0u);
    }
    if (reopen_shutdown) {
        msys_dyn_run_shutdown_and_release(reopen_shutdown, NULL, 0u);
    }
    return res;
}

/* Invokes a background worker opcode (for example BMOD_OP_JOB = 8 or
 * BMOD_OP_TERRAIN_PREVIEW = 9) on slot iff it is still loaded with generation
 * expected_gen. Holds a job_ref (separate from hook_refs) so retirement waits
 * briefly and then runs BMOD_OP_SHUTDOWN on the retiring thread and detaches
 * any job that ignores cancellation; the last detached job_ref frees mod
 * without calling BMOD_OP_SHUTDOWN and without unloading the library (BLD-001).
 * Returns MSYS_DYN_ERR_STALE (-100) if the slot is empty, retired, or at a
 * different generation (or retired while the job ran). */
int64_t msys_dyn_call_job(
    uint32_t slot,
    uint32_t expected_gen,
    uint64_t op,
    uint64_t desc_ptr,
    uint64_t slot_off,
    uint8_t *trap_out,
    size_t trap_len
) {
    if (trap_out && trap_len > 0u) trap_out[0] = 0u;
    if (slot >= MSYS_DYN_MAX_SLOTS || expected_gen == 0u || desc_ptr == 0u) {
        return MSYS_DYN_ERR_STALE;
    }
    if (op == BMOD_OP_SHUTDOWN || op == BMOD_OP_INIT || op == BMOD_OP_DESERIALIZE) {
        return -1;
    }

    msys_dyn_lock();
    MsysDynModule *mod = g_slots[slot].mod;
    if (!mod || !mod->entry || mod->retired || mod->init_failed
        || mod->gen != expected_gen || mod->job_refs == UINT32_MAX) {
        msys_dyn_unlock();
        return MSYS_DYN_ERR_STALE;
    }
    mod->job_refs++;
    msys_dyn_unlock();

    int trapped = 0;
    int64_t res = msys_dyn_invoke_entry(mod, op, desc_ptr, slot_off, trap_out, trap_len, &trapped);

    msys_dyn_lock();
    mod->job_refs--;
    int was_retired = mod->retired;
    if (was_retired && mod->job_refs == 0u) {
        msys_dyn_cv_wake_all();
    }
    int do_free = (was_retired && mod->hook_refs == 0u && mod->job_refs == 0u
        && mod->shutdown_done && !mod->shutdown_running);
    msys_dyn_unlock();

    if (do_free) {
        msys_dyn_free_module(mod);
    }
    if (was_retired) {
        return MSYS_DYN_ERR_STALE;
    }
    return res;
}

uint32_t msys_dyn_job_refs(uint32_t slot) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return 0u;
    msys_dyn_lock();
    uint32_t refs = (g_slots[slot].mod != NULL) ? g_slots[slot].mod->job_refs : 0u;
    msys_dyn_unlock();
    return refs;
}

int32_t msys_dyn_is_loaded(uint32_t slot) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return 0;
    msys_dyn_lock();
    int32_t loaded = (g_slots[slot].mod != NULL && !g_slots[slot].mod->retired) ? 1 : 0;
    msys_dyn_unlock();
    return loaded;
}

uint32_t msys_dyn_gen(uint32_t slot) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return 0u;
    msys_dyn_lock();
    uint32_t gen = g_slots[slot].gen;
    msys_dyn_unlock();
    return gen;
}

MSYS_DYN_HIDDEN uint32_t msys_dyn_total_loaded(void) {
#if !defined(__STDC_NO_ATOMICS__)
    return atomic_load_explicit(&g_total_cdylibs_loaded, memory_order_acquire);
#elif defined(_WIN32)
    return (uint32_t)InterlockedCompareExchange(&g_total_cdylibs_loaded, 0, 0);
#elif defined(__GNUC__) || defined(__clang__)
    return __atomic_load_n(&g_total_cdylibs_loaded, __ATOMIC_ACQUIRE);
#else
#error "C11 atomics or platform 32-bit atomic intrinsics required"
#endif
}

MSYS_DYN_HIDDEN uint32_t msys_dyn_warn_limit(void) {
    return MSYS_DYN_WARN_LIMIT;
}

MSYS_DYN_HIDDEN uint32_t msys_dyn_hard_limit(void) {
    return MSYS_DYN_HARD_LIMIT;
}

MSYS_DYN_HIDDEN uint32_t msys_dyn_os_limit(void) {
    return MSYS_DYN_OS_LIMIT;
}
