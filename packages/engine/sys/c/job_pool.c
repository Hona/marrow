/* Bounded, fair-scheduled, cross-platform C11 background job pool (msys_jp_*).
 *
 * Runs mod-defined long work (BMOD_OP_JOB = 8, or caller-specified op such as
 * BMOD_OP_TERRAIN_PREVIEW = 9) outside the frame and tick threads via
 * msys_dyn_call_job in dynload.c.
 *
 * Scheduling:
 *   - Deficit round-robin (DRR) across the 1024 mod slots, weighted by elapsed
 *     worker microseconds (quantum 10 ms, bounded deficit [-30 ms, +20 ms]).
 *   - Within each mod slot, a lazy binary min-heap orders queued jobs by
 *     (priority ASC [0 highest .. 255 lowest], id ASC [FIFO tie-break]).
 *   - Optional per-slot concurrency cap (max_threads: 0 = unlimited, 1..=32).
 *
 * Threads & OS priority:
 *   - Spawned lazily on first submit (or immediately when resizing a started
 *     pool) with a 4 MiB stack.
 *   - Default count: clamp(cpus / 2, 1, 8); explicit: 1..=32.
 *   - Priority: THREAD_PRIORITY_BELOW_NORMAL (Win32), QOS_CLASS_UTILITY (macOS),
 *     setpriority(PRIO_PROCESS, 0, 10) (Linux).
 *   - Shutdown waits up to wait_ms for workers to exit, then detaches any
 *     worker still stuck inside a job that ignores cancellation. The pool
 *     struct is reference-counted so a detached worker never touches freed
 *     memory when it eventually returns.
 *
 * Never unloads any dynamic library (BLD-001). */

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
#include <process.h>
#include <windows.h>
typedef SRWLOCK msys_jp_mutex_t;
typedef CONDITION_VARIABLE msys_jp_cond_t;
typedef HANDLE msys_jp_thread_t;
#define MSYS_JP_MUTEX_INIT SRWLOCK_INIT
#define MSYS_JP_COND_INIT CONDITION_VARIABLE_INIT
#else
#include <limits.h>
#include <pthread.h>
#include <time.h>
#include <unistd.h>
#if defined(__APPLE__)
#include <pthread/qos.h>
#elif defined(__linux__)
#include <sys/resource.h>
#endif
typedef pthread_mutex_t msys_jp_mutex_t;
typedef pthread_cond_t msys_jp_cond_t;
typedef pthread_t msys_jp_thread_t;
#define MSYS_JP_MUTEX_INIT PTHREAD_MUTEX_INITIALIZER
#define MSYS_JP_COND_INIT PTHREAD_COND_INITIALIZER
#endif

#if defined(_MSC_VER) && !defined(__clang__)
#define MSYS_JP_TLS __declspec(thread)
#else
#define MSYS_JP_TLS _Thread_local
#endif

/* Defined in dynload.c (same package: packages/engine/sys). */
extern int64_t msys_dyn_call_job(
    uint32_t slot,
    uint32_t expected_gen,
    uint64_t op,
    uint64_t desc_ptr,
    uint64_t slot_off,
    uint8_t *trap_out,
    size_t trap_len
);

/* Defined in ipc_win_posix.c (same package: packages/engine/sys). */
extern uint64_t msys_monotonic_ns(void);

#define MSYS_JP_MAX_SLOTS 1024u
_Static_assert((MSYS_JP_MAX_SLOTS & (MSYS_JP_MAX_SLOTS - 1u)) == 0u, "MSYS_JP_MAX_SLOTS must be a power of two");
#define MSYS_JP_MIN_THREADS 1u
#define MSYS_JP_MAX_THREADS 32u
#define MSYS_JP_AUTO_MAX_THREADS 8u
#define MSYS_JP_STACK_BYTES (4u * 1024u * 1024u)
#define MSYS_JP_NO_DYN_SLOT 0xFFFFFFFFu

#define MSYS_JP_MAX_QUEUED_PER_MOD 1024u
#define MSYS_JP_MAX_RETAINED_PER_MOD 4096u
#define MSYS_JP_MAX_IO_BYTES (16u * 1024u * 1024u)
#define MSYS_JP_MOD_BUDGET_BYTES (128ULL * 1024ULL * 1024ULL)
#define MSYS_JP_GLOBAL_BUDGET_BYTES (512ULL * 1024ULL * 1024ULL)

#define MSYS_JP_STATUS_OK 0u
#define MSYS_JP_STATUS_CANCELLED 1u
#define MSYS_JP_STATUS_TRAPPED 2u
#define MSYS_JP_STATUS_TOO_LARGE 3u
#define MSYS_JP_STATUS_FAILED 4u

#define MSYS_JP_FLAG_CANCEL_ON_DIM 1u
#define MSYS_JP_FLAG_CANCEL_ON_WORLD 2u
#define MSYS_JP_FLAG_SERIAL 4u
#define MSYS_JP_FLAG_VALID_MASK (MSYS_JP_FLAG_CANCEL_ON_DIM | MSYS_JP_FLAG_CANCEL_ON_WORLD | MSYS_JP_FLAG_SERIAL)

#define MSYS_JP_BMOD_OP_JOB 8ULL
#define MSYS_JP_BMOD_ERR_TOO_SMALL (-4)
#define MSYS_JP_DYN_ERR_STALE (-100)

#define MSYS_JP_DONE_WIRE_BYTES 24u
#define MSYS_JP_STATS_WIRE_BYTES 32u
#define MSYS_JP_TRAP_MSG_CAP 256u
#define MSYS_JP_TRAP_RING_CAP 256u
#define MSYS_JP_TRAP_HDR_BYTES 24u

#define MSYS_JP_DRR_QUANTUM_US 10000LL
#define MSYS_JP_DRR_MAX_DEFICIT_US (2LL * MSYS_JP_DRR_QUANTUM_US)
#define MSYS_JP_DRR_MIN_DEFICIT_US (-3LL * MSYS_JP_DRR_QUANTUM_US)
#define MSYS_JP_DRR_MAX_EXTRA_US (3LL * MSYS_JP_DRR_QUANTUM_US)

#define MSYS_JP_WORKER_EMPTY 0u
#define MSYS_JP_WORKER_ALIVE 1u
#define MSYS_JP_WORKER_EXITED 2u

#define MSYS_JP_REG_BITS 8u
#define MSYS_JP_REG_CAP (1u << MSYS_JP_REG_BITS)
#define MSYS_JP_REG_MASK (MSYS_JP_REG_CAP - 1u)
#define MSYS_JP_ALIGN_BITS 3u
#define MSYS_JP_ALIGN_MASK (((uint64_t)1u << MSYS_JP_ALIGN_BITS) - 1u)
#define MSYS_JP_GEN_SHIFT (MSYS_JP_REG_BITS + MSYS_JP_ALIGN_BITS)
#define MSYS_JP_GEN_MASK (UINT64_MAX >> MSYS_JP_GEN_SHIFT)

#if !defined(__STDC_NO_ATOMICS__)
typedef _Atomic uint32_t msys_jp_atomic_u32;
typedef _Atomic uint64_t msys_jp_atomic_u64;

static uint32_t msys_jp_load_u32(msys_jp_atomic_u32 *p) {
    return atomic_load_explicit(p, memory_order_acquire);
}
static void msys_jp_store_u32(msys_jp_atomic_u32 *p, uint32_t v) {
    atomic_store_explicit(p, v, memory_order_release);
}
static uint64_t msys_jp_load_u64(msys_jp_atomic_u64 *p) {
    return atomic_load_explicit(p, memory_order_acquire);
}
static void msys_jp_store_u64(msys_jp_atomic_u64 *p, uint64_t v) {
    atomic_store_explicit(p, v, memory_order_release);
}
#elif defined(__GNUC__) || defined(__clang__)
typedef uint32_t msys_jp_atomic_u32;
typedef uint64_t msys_jp_atomic_u64;

static uint32_t msys_jp_load_u32(const msys_jp_atomic_u32 *p) {
    return __atomic_load_n(p, __ATOMIC_ACQUIRE);
}
static void msys_jp_store_u32(msys_jp_atomic_u32 *p, uint32_t v) {
    __atomic_store_n(p, v, __ATOMIC_RELEASE);
}
static uint64_t msys_jp_load_u64(const msys_jp_atomic_u64 *p) {
    return __atomic_load_n(p, __ATOMIC_ACQUIRE);
}
static void msys_jp_store_u64(msys_jp_atomic_u64 *p, uint64_t v) {
    __atomic_store_n(p, v, __ATOMIC_RELEASE);
}
#elif defined(_WIN64)
typedef volatile LONG msys_jp_atomic_u32;
typedef volatile LONG64 msys_jp_atomic_u64;

static uint32_t msys_jp_load_u32(const msys_jp_atomic_u32 *p) {
    return (uint32_t)ReadAcquire((LONG const volatile *)p);
}
static void msys_jp_store_u32(msys_jp_atomic_u32 *p, uint32_t v) {
    WriteRelease((LONG volatile *)p, (LONG)v);
}
static uint64_t msys_jp_load_u64(const msys_jp_atomic_u64 *p) {
    return (uint64_t)ReadAcquire64((LONG64 const volatile *)p);
}
static void msys_jp_store_u64(msys_jp_atomic_u64 *p, uint64_t v) {
    WriteRelease64((LONG64 volatile *)p, (LONG64)v);
}
#else
#error "C11 atomics or platform acquire/release intrinsics required"
#endif

/* Exact 64-byte @repr(C) descriptor passed as a0 to bmod_entry(op, a0, slot_off). */
typedef struct MsysJobDesc {
    uint32_t kind;
    uint32_t flags;
    uint64_t in_ptr;
    uint64_t in_len;
    uint64_t cancel_ptr;
    uint64_t progress_ptr;
    uint64_t alloc_out_fn;
    uint64_t out_ptr;
    uint32_t out_len;
    uint32_t out_cap;
} MsysJobDesc;

_Static_assert(sizeof(MsysJobDesc) == 64u, "MsysJobDesc must be exactly 64 bytes");
_Static_assert(offsetof(MsysJobDesc, kind) == 0u, "JobDesc.kind offset");
_Static_assert(offsetof(MsysJobDesc, flags) == 4u, "JobDesc.flags offset");
_Static_assert(offsetof(MsysJobDesc, in_ptr) == 8u, "JobDesc.in_ptr offset");
_Static_assert(offsetof(MsysJobDesc, in_len) == 16u, "JobDesc.in_len offset");
_Static_assert(offsetof(MsysJobDesc, cancel_ptr) == 24u, "JobDesc.cancel_ptr offset");
_Static_assert(offsetof(MsysJobDesc, progress_ptr) == 32u, "JobDesc.progress_ptr offset");
_Static_assert(offsetof(MsysJobDesc, alloc_out_fn) == 40u, "JobDesc.alloc_out_fn offset");
_Static_assert(offsetof(MsysJobDesc, out_ptr) == 48u, "JobDesc.out_ptr offset");
_Static_assert(offsetof(MsysJobDesc, out_len) == 56u, "JobDesc.out_len offset");
_Static_assert(offsetof(MsysJobDesc, out_cap) == 60u, "JobDesc.out_cap offset");

typedef void (*msys_jp_guard_fn)(int32_t active);
typedef void (*msys_jp_job_ctx_fn)(int32_t entering, uint32_t mod_slot, uint64_t op, uint32_t dyn_gen);
typedef uint64_t (*msys_jp_alloc_fn)(uint64_t len);
typedef void (*msys_jp_purge_fn)(uint64_t handle, uint32_t mod_slot);

typedef struct MsysJpJob {
    uint64_t id;
    uint64_t op;
    uint64_t slot_epoch;
    uint32_t mod_slot;
    uint32_t dyn_slot;
    uint32_t dyn_gen;
    uint32_t slot_off;
    uint32_t kind;
    uint32_t flags;
    uint8_t priority;
    uint8_t status;
    uint8_t discard;
    uint8_t internal; /* 1 = runtime-owned (isolated from mod poll/take/cancel/stats) */
    uint32_t heap_idx;
    uint32_t elapsed_us;
    uint8_t *in_buf;
    uint32_t in_len;
    uint8_t *out_buf;
    uint32_t out_len;
    uint64_t charged_in;
    uint64_t charged_out;
    msys_jp_atomic_u32 cancel_flag;
    msys_jp_atomic_u64 progress; /* low 32: done, high 32: total */
    struct MsysJpJob *prev;
    struct MsysJpJob *next;
} MsysJpJob;

typedef struct MsysJpSlot {
    uint32_t dyn_slot;
    uint32_t dyn_gen;
    uint32_t slot_off;
    uint32_t max_threads; /* 0 = unlimited (up to pool target_workers) */
    uint64_t epoch;
    int64_t deficit;
    MsysJpJob **heap;
    uint32_t heap_len;
    uint32_t heap_cap;
    uint32_t running_count;
    uint32_t serial_queued_count;
    uint32_t serial_running;
    uint32_t done_count;
    uint32_t unclaimed_count;
    uint32_t int_queued_count;
    uint32_t int_running_count;
    uint32_t int_done_count;
    uint32_t int_unclaimed_count;
    uint64_t bytes;
    MsysJpJob *run_head;
    MsysJpJob *done_head;
    MsysJpJob *done_tail;
    MsysJpJob *unclaimed_head;
    MsysJpJob *int_done_head;
    MsysJpJob *int_done_tail;
    MsysJpJob *int_unclaimed_head;
} MsysJpSlot;

typedef struct MsysJpTrap {
    uint32_t mod_slot;
    uint32_t dyn_gen;
    uint64_t job_id;
    uint32_t kind;
    uint32_t msg_len;
    char msg[MSYS_JP_TRAP_MSG_CAP];
} MsysJpTrap;

struct MsysJpPool;

typedef struct MsysJpWorkerArg {
    struct MsysJpPool *pool;
    uint32_t idx;
} MsysJpWorkerArg;

typedef struct MsysJpPool {
    msys_jp_mutex_t lock;
    msys_jp_cond_t cv_work;
    msys_jp_cond_t cv_exit;
    uint32_t refs; /* 1 owner + 1 per live worker (protected by lock) */
    uint64_t pins; /* active API callers (protected by g_jp_reg_lock) */
    int destroying; /* protected by g_jp_reg_lock */
    int stopping;
    int started;
    uint32_t target_workers;
    uint32_t live_workers;
    uint32_t total_queued;
    uint32_t rr_cursor;
    uint32_t slot_high_water; /* one past highest bound mod_slot (protected by lock) */
    uint64_t next_id;
    uint64_t global_bytes;
    int has_dim;
    int32_t last_dim;
    msys_jp_guard_fn guard_fn;
    msys_jp_job_ctx_fn job_ctx_fn;
    msys_jp_thread_t workers[MSYS_JP_MAX_THREADS];
    uint8_t worker_state[MSYS_JP_MAX_THREADS];
    MsysJpWorkerArg worker_args[MSYS_JP_MAX_THREADS];
    MsysJpSlot slots[MSYS_JP_MAX_SLOTS];
    MsysJpTrap traps[MSYS_JP_TRAP_RING_CAP];
    uint32_t trap_head;
    uint32_t trap_tail;
    msys_jp_atomic_u32 trap_count;
} MsysJpPool;

typedef struct MsysJpRegEntry {
    MsysJpPool *pool;
    uint64_t gen;
    int reserved;
} MsysJpRegEntry;

/* Lock order: g_jp_reg_lock -> p->lock. Never hold either across msys_dyn_call_job
 * or OS thread join. */
static msys_jp_mutex_t g_jp_reg_lock = MSYS_JP_MUTEX_INIT;
static msys_jp_cond_t g_jp_reg_cv = MSYS_JP_COND_INIT;
static MsysJpRegEntry g_jp_reg[MSYS_JP_REG_CAP];

static MSYS_JP_TLS MsysJpPool *g_jp_tls_pool = NULL;
static MSYS_JP_TLS MsysJpJob *g_jp_tls_job = NULL;
static MSYS_JP_TLS uint8_t *g_jp_tls_out_ptr = NULL;
static MSYS_JP_TLS uint64_t g_jp_tls_out_cap = 0u;
static MSYS_JP_TLS int g_jp_tls_too_large = 0;
static MSYS_JP_TLS int g_jp_tls_oom = 0;

/* -------------------------------------------------------------------------
 * Sync & timing helpers
 * ------------------------------------------------------------------------- */

static void msys_jp_lock(msys_jp_mutex_t *m) {
#ifdef _WIN32
    AcquireSRWLockExclusive(m);
#else
    (void)pthread_mutex_lock(m);
#endif
}

static void msys_jp_unlock(msys_jp_mutex_t *m) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(m);
#else
    (void)pthread_mutex_unlock(m);
#endif
}

static void msys_jp_cv_wait(msys_jp_cond_t *cv, msys_jp_mutex_t *m) {
#ifdef _WIN32
    (void)SleepConditionVariableSRW(cv, m, INFINITE, 0u);
#else
    (void)pthread_cond_wait(cv, m);
#endif
}

static void msys_jp_cv_wait_ms(msys_jp_cond_t *cv, msys_jp_mutex_t *m, uint32_t ms) {
    if (ms == 0u) return;
#ifdef _WIN32
    (void)SleepConditionVariableSRW(cv, m, (DWORD)ms, 0u);
#elif defined(__APPLE__)
    struct timespec rel;
    rel.tv_sec = (time_t)(ms / 1000u);
    rel.tv_nsec = (long)((ms % 1000u) * 1000000u);
    (void)pthread_cond_timedwait_relative_np(cv, m, &rel);
#else
    uint32_t slice = ms > 50u ? 50u : ms;
    struct timespec ts;
    ts.tv_sec = 0;
    ts.tv_nsec = 0;
    if (clock_gettime(CLOCK_REALTIME, &ts) != 0) return;
    uint64_t add_ns = (uint64_t)slice * 1000000ULL;
    uint64_t total_ns = (uint64_t)ts.tv_nsec + add_ns;
    ts.tv_sec += (time_t)(total_ns / 1000000000ULL);
    ts.tv_nsec = (long)(total_ns % 1000000000ULL);
    (void)pthread_cond_timedwait(cv, m, &ts);
#endif
}

static void msys_jp_cv_wake_one(msys_jp_cond_t *cv) {
#ifdef _WIN32
    WakeConditionVariable(cv);
#else
    (void)pthread_cond_signal(cv);
#endif
}

static void msys_jp_cv_wake_all(msys_jp_cond_t *cv) {
#ifdef _WIN32
    WakeAllConditionVariable(cv);
#else
    (void)pthread_cond_broadcast(cv);
#endif
}

static int msys_jp_sync_init(MsysJpPool *p) {
#ifdef _WIN32
    InitializeSRWLock(&p->lock);
    InitializeConditionVariable(&p->cv_work);
    InitializeConditionVariable(&p->cv_exit);
    return 1;
#else
    if (pthread_mutex_init(&p->lock, NULL) != 0) return 0;
    if (pthread_cond_init(&p->cv_work, NULL) != 0) {
        (void)pthread_mutex_destroy(&p->lock);
        return 0;
    }
    if (pthread_cond_init(&p->cv_exit, NULL) != 0) {
        (void)pthread_cond_destroy(&p->cv_work);
        (void)pthread_mutex_destroy(&p->lock);
        return 0;
    }
    return 1;
#endif
}

static void msys_jp_sync_destroy(MsysJpPool *p) {
#ifdef _WIN32
    (void)p;
#else
    (void)pthread_cond_destroy(&p->cv_exit);
    (void)pthread_cond_destroy(&p->cv_work);
    (void)pthread_mutex_destroy(&p->lock);
#endif
}

static uint32_t msys_jp_cpu_count(void) {
#ifdef _WIN32
#if defined(ALL_PROCESSOR_GROUPS) && defined(_WIN32_WINNT) && (_WIN32_WINNT >= 0x0601)
    DWORD active_cpus = GetActiveProcessorCount(ALL_PROCESSOR_GROUPS);
    if (active_cpus > 0u) return (uint32_t)active_cpus;
#endif
    SYSTEM_INFO si;
    GetSystemInfo(&si);
    return si.dwNumberOfProcessors > 0u ? (uint32_t)si.dwNumberOfProcessors : 1u;
#else
    long n = sysconf(_SC_NPROCESSORS_ONLN);
    if (n <= 0L) return 1u;
    unsigned long un = (unsigned long)n;
    return un > (unsigned long)UINT32_MAX ? UINT32_MAX : (uint32_t)un;
#endif
}

static uint32_t msys_jp_resolve_threads(uint32_t requested) {
    if (requested == 0u) {
        uint32_t half = msys_jp_cpu_count() / 2u;
        if (half < MSYS_JP_MIN_THREADS) return MSYS_JP_MIN_THREADS;
        if (half > MSYS_JP_AUTO_MAX_THREADS) return MSYS_JP_AUTO_MAX_THREADS;
        return half;
    }
    if (requested < MSYS_JP_MIN_THREADS) return MSYS_JP_MIN_THREADS;
    if (requested > MSYS_JP_MAX_THREADS) return MSYS_JP_MAX_THREADS;
    return requested;
}

static void msys_jp_apply_worker_priority(void) {
#ifdef _WIN32
    (void)SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_BELOW_NORMAL);
#elif defined(__APPLE__)
    (void)pthread_set_qos_class_self_np(QOS_CLASS_UTILITY, 0);
#elif defined(__linux__)
    (void)setpriority(PRIO_PROCESS, 0, 10);
#endif
}

static void msys_jp_put_u16_le(uint8_t *dst, uint16_t v) {
    dst[0] = (uint8_t)(v & 0xFFu);
    dst[1] = (uint8_t)((v >> 8) & 0xFFu);
}

static void msys_jp_put_u32_le(uint8_t *dst, uint32_t v) {
    dst[0] = (uint8_t)(v & 0xFFu);
    dst[1] = (uint8_t)((v >> 8) & 0xFFu);
    dst[2] = (uint8_t)((v >> 16) & 0xFFu);
    dst[3] = (uint8_t)((v >> 24) & 0xFFu);
}

static void msys_jp_put_u64_le(uint8_t *dst, uint64_t v) {
    for (uint32_t i = 0u; i < 8u; i++) {
        dst[i] = (uint8_t)((v >> (i * 8u)) & 0xFFu);
    }
}

/* -------------------------------------------------------------------------
 * Generation-tagged handle registry
 * ------------------------------------------------------------------------- */

static uint64_t msys_jp_encode_handle(uint32_t idx, uint64_t gen) {
    return ((gen << MSYS_JP_REG_BITS) | (uint64_t)idx) << MSYS_JP_ALIGN_BITS;
}

static int msys_jp_decode_handle(uint64_t h, uint32_t *idx_out, uint64_t *gen_out) {
    if (h == 0u || (h & MSYS_JP_ALIGN_MASK) != 0u) return 0;
    uint64_t shifted = h >> MSYS_JP_ALIGN_BITS;
    uint32_t idx = (uint32_t)(shifted & (uint64_t)MSYS_JP_REG_MASK);
    uint64_t gen = shifted >> MSYS_JP_REG_BITS;
    if (gen == 0u) return 0;
    *idx_out = idx;
    *gen_out = gen;
    return 1;
}

static MsysJpPool *msys_jp_pin(uint64_t h) {
    uint32_t idx = 0u;
    uint64_t gen = 0u;
    if (!msys_jp_decode_handle(h, &idx, &gen)) return NULL;
    msys_jp_lock(&g_jp_reg_lock);
    MsysJpPool *p = NULL;
    if (g_jp_reg[idx].gen == gen && g_jp_reg[idx].pool != NULL && !g_jp_reg[idx].pool->destroying) {
        p = g_jp_reg[idx].pool;
        p->pins++;
    }
    msys_jp_unlock(&g_jp_reg_lock);
    return p;
}

static void msys_jp_unpin(MsysJpPool *p) {
    msys_jp_lock(&g_jp_reg_lock);
    if (p->pins > 0u) p->pins--;
    if (p->pins == 0u && p->destroying) {
        msys_jp_cv_wake_all(&g_jp_reg_cv);
    }
    msys_jp_unlock(&g_jp_reg_lock);
}

/* -------------------------------------------------------------------------
 * Budget, list, and per-slot priority min-heap helpers (caller holds p->lock)
 * ------------------------------------------------------------------------- */

static void msys_jp_release_bytes_locked(MsysJpPool *p, MsysJpSlot *s, uint64_t n) {
    if (n == 0u) return;
    s->bytes = (s->bytes >= n) ? (s->bytes - n) : 0u;
    p->global_bytes = (p->global_bytes >= n) ? (p->global_bytes - n) : 0u;
}

static int msys_jp_try_charge_locked(MsysJpPool *p, MsysJpSlot *s, uint64_t n) {
    if (n == 0u) return 1;
    if (n > MSYS_JP_MOD_BUDGET_BYTES || s->bytes > MSYS_JP_MOD_BUDGET_BYTES - n) return 0;
    if (n > MSYS_JP_GLOBAL_BUDGET_BYTES || p->global_bytes > MSYS_JP_GLOBAL_BUDGET_BYTES - n) return 0;
    s->bytes += n;
    p->global_bytes += n;
    return 1;
}

static void msys_jp_free_job_locked(MsysJpPool *p, MsysJpSlot *s, MsysJpJob *j) {
    if (!j) return;
    if (j->charged_in > 0u) {
        msys_jp_release_bytes_locked(p, s, j->charged_in);
        j->charged_in = 0u;
    }
    if (j->charged_out > 0u) {
        msys_jp_release_bytes_locked(p, s, j->charged_out);
        j->charged_out = 0u;
    }
    free(j->in_buf);
    free(j->out_buf);
    free(j);
}

static void msys_jp_free_job_input_locked(MsysJpPool *p, MsysJpSlot *s, MsysJpJob *j) {
    if (j->charged_in > 0u) {
        msys_jp_release_bytes_locked(p, s, j->charged_in);
        j->charged_in = 0u;
    }
    free(j->in_buf);
    j->in_buf = NULL;
    j->in_len = 0u;
}

static void msys_jp_free_job_output_locked(MsysJpPool *p, MsysJpSlot *s, MsysJpJob *j) {
    if (j->charged_out > 0u) {
        msys_jp_release_bytes_locked(p, s, j->charged_out);
        j->charged_out = 0u;
    }
    free(j->out_buf);
    j->out_buf = NULL;
    j->out_len = 0u;
}

static int msys_jp_job_less(const MsysJpJob *a, const MsysJpJob *b) {
    if (a->priority != b->priority) return a->priority < b->priority;
    return a->id < b->id;
}

static void msys_jp_heap_swap(MsysJpSlot *s, uint32_t i, uint32_t k) {
    MsysJpJob *tmp = s->heap[i];
    s->heap[i] = s->heap[k];
    s->heap[k] = tmp;
    s->heap[i]->heap_idx = i;
    s->heap[k]->heap_idx = k;
}

static void msys_jp_heap_sift_up(MsysJpSlot *s, uint32_t i) {
    while (i > 0u) {
        uint32_t parent = (i - 1u) / 2u;
        if (!msys_jp_job_less(s->heap[i], s->heap[parent])) break;
        msys_jp_heap_swap(s, i, parent);
        i = parent;
    }
}

static void msys_jp_heap_sift_down(MsysJpSlot *s, uint32_t i) {
    for (;;) {
        uint32_t left = i * 2u + 1u;
        uint32_t right = left + 1u;
        uint32_t best = i;
        if (left < s->heap_len && msys_jp_job_less(s->heap[left], s->heap[best])) best = left;
        if (right < s->heap_len && msys_jp_job_less(s->heap[right], s->heap[best])) best = right;
        if (best == i) break;
        msys_jp_heap_swap(s, i, best);
        i = best;
    }
}

static int msys_jp_heap_push(MsysJpSlot *s, MsysJpJob *j) {
    if (s->heap_len == s->heap_cap) {
        uint32_t next_cap = s->heap_cap == 0u ? 16u : (s->heap_cap * 2u);
        if (next_cap > MSYS_JP_MAX_QUEUED_PER_MOD) next_cap = MSYS_JP_MAX_QUEUED_PER_MOD;
        if (next_cap <= s->heap_len) return 0;
        MsysJpJob **grown = (MsysJpJob **)realloc(s->heap, (size_t)next_cap * sizeof(MsysJpJob *));
        if (!grown) return 0;
        s->heap = grown;
        s->heap_cap = next_cap;
    }
    uint32_t idx = s->heap_len++;
    s->heap[idx] = j;
    j->heap_idx = idx;
    if (j->internal) s->int_queued_count++;
    if ((j->flags & MSYS_JP_FLAG_SERIAL) != 0u) s->serial_queued_count++;
    msys_jp_heap_sift_up(s, idx);
    return 1;
}

static MsysJpJob *msys_jp_heap_remove_at(MsysJpSlot *s, uint32_t idx) {
    if (idx >= s->heap_len) return NULL;
    MsysJpJob *removed = s->heap[idx];
    s->heap_len--;
    if (removed->internal && s->int_queued_count > 0u) s->int_queued_count--;
    if ((removed->flags & MSYS_JP_FLAG_SERIAL) != 0u && s->serial_queued_count > 0u) s->serial_queued_count--;
    if (idx < s->heap_len) {
        s->heap[idx] = s->heap[s->heap_len];
        s->heap[idx]->heap_idx = idx;
        msys_jp_heap_sift_up(s, idx);
        msys_jp_heap_sift_down(s, idx);
    }
    removed->heap_idx = UINT32_MAX;
    return removed;
}

static void msys_jp_list_push_front(MsysJpJob **head, MsysJpJob *j) {
    j->prev = NULL;
    j->next = *head;
    if (*head) (*head)->prev = j;
    *head = j;
}

static void msys_jp_list_remove(MsysJpJob **head, MsysJpJob *j) {
    if (j->prev) j->prev->next = j->next;
    else *head = j->next;
    if (j->next) j->next->prev = j->prev;
    j->prev = NULL;
    j->next = NULL;
}

static void msys_jp_done_push_back(MsysJpSlot *s, MsysJpJob *j) {
    j->next = NULL;
    if (j->internal) {
        j->prev = s->int_done_tail;
        if (s->int_done_tail) s->int_done_tail->next = j;
        else s->int_done_head = j;
        s->int_done_tail = j;
        s->int_done_count++;
    } else {
        j->prev = s->done_tail;
        if (s->done_tail) s->done_tail->next = j;
        else s->done_head = j;
        s->done_tail = j;
        s->done_count++;
    }
}

static void msys_jp_done_remove(MsysJpSlot *s, MsysJpJob *j) {
    if (j->internal) {
        if (j->prev) j->prev->next = j->next;
        else s->int_done_head = j->next;
        if (j->next) j->next->prev = j->prev;
        else s->int_done_tail = j->prev;
        j->prev = NULL;
        j->next = NULL;
        if (s->int_done_count > 0u) s->int_done_count--;
    } else {
        if (j->prev) j->prev->next = j->next;
        else s->done_head = j->next;
        if (j->next) j->next->prev = j->prev;
        else s->done_tail = j->prev;
        j->prev = NULL;
        j->next = NULL;
        if (s->done_count > 0u) s->done_count--;
    }
}

static void msys_jp_push_trap_locked(
    MsysJpPool *p,
    uint32_t mod_slot,
    uint32_t dyn_gen,
    uint64_t job_id,
    uint32_t kind,
    const uint8_t *trap_buf
) {
    uint32_t cnt = msys_jp_load_u32(&p->trap_count);
    if (cnt >= MSYS_JP_TRAP_RING_CAP) {
        /* Drop oldest entry so the most recent traps stay visible. */
        p->trap_head = (p->trap_head + 1u) % MSYS_JP_TRAP_RING_CAP;
        cnt--;
    }
    MsysJpTrap *t = &p->traps[p->trap_tail];
    t->mod_slot = mod_slot;
    t->dyn_gen = dyn_gen;
    t->job_id = job_id;
    t->kind = kind;
    const char *src = (trap_buf && trap_buf[0] != 0u) ? (const char *)trap_buf : "trap";
    size_t n = strlen(src);
    if (n >= MSYS_JP_TRAP_MSG_CAP) n = MSYS_JP_TRAP_MSG_CAP - 1u;
    memcpy(t->msg, src, n);
    t->msg[n] = '\0';
    t->msg_len = (uint32_t)n;
    p->trap_tail = (p->trap_tail + 1u) % MSYS_JP_TRAP_RING_CAP;
    msys_jp_store_u32(&p->trap_count, cnt + 1u);
}

static uint32_t msys_jp_purge_slot_locked(MsysJpPool *p, uint32_t mod_slot) {
    MsysJpSlot *s = &p->slots[mod_slot];
    uint32_t affected = 0u;
    s->epoch++;
    while (s->heap_len > 0u) {
        MsysJpJob *j = msys_jp_heap_remove_at(s, s->heap_len - 1u);
        if (p->total_queued > 0u) p->total_queued--;
        msys_jp_free_job_locked(p, s, j);
        affected++;
    }
    for (MsysJpJob *j = s->run_head; j != NULL; j = j->next) {
        msys_jp_store_u32(&j->cancel_flag, 1u);
        j->discard = 1u;
        affected++;
    }
    while (s->done_head != NULL) {
        MsysJpJob *j = s->done_head;
        msys_jp_done_remove(s, j);
        msys_jp_free_job_locked(p, s, j);
        affected++;
    }
    while (s->unclaimed_head != NULL) {
        MsysJpJob *j = s->unclaimed_head;
        msys_jp_list_remove(&s->unclaimed_head, j);
        if (s->unclaimed_count > 0u) s->unclaimed_count--;
        msys_jp_free_job_locked(p, s, j);
        affected++;
    }
    while (s->int_done_head != NULL) {
        MsysJpJob *j = s->int_done_head;
        msys_jp_done_remove(s, j);
        msys_jp_free_job_locked(p, s, j);
        affected++;
    }
    while (s->int_unclaimed_head != NULL) {
        MsysJpJob *j = s->int_unclaimed_head;
        msys_jp_list_remove(&s->int_unclaimed_head, j);
        if (s->int_unclaimed_count > 0u) s->int_unclaimed_count--;
        msys_jp_free_job_locked(p, s, j);
        affected++;
    }
    if (s->running_count == 0u) {
        s->deficit = 0;
        if (affected > 0u) msys_jp_cv_wake_all(&p->cv_exit);
    }
    return affected;
}

/* Cancels and discards only mod-owned (internal_only == 0) or only runtime-owned
 * internal (internal_only != 0) jobs for mod_slot without disturbing the other class. */
static uint32_t msys_jp_purge_slot_kind_locked(MsysJpPool *p, uint32_t mod_slot, uint8_t internal_only) {
    MsysJpSlot *s = &p->slots[mod_slot];
    uint8_t want = internal_only ? 1u : 0u;
    uint32_t affected = 0u;
    if (s->heap_len > 0u) {
        uint32_t keep = 0u;
        uint32_t orig_len = s->heap_len;
        for (uint32_t i = 0u; i < orig_len; i++) {
            MsysJpJob *j = s->heap[i];
            if (j->internal == want) {
                if (p->total_queued > 0u) p->total_queued--;
                if (j->internal && s->int_queued_count > 0u) s->int_queued_count--;
                if ((j->flags & MSYS_JP_FLAG_SERIAL) != 0u && s->serial_queued_count > 0u) s->serial_queued_count--;
                j->heap_idx = UINT32_MAX;
                msys_jp_free_job_locked(p, s, j);
                affected++;
            } else {
                s->heap[keep] = j;
                j->heap_idx = keep;
                keep++;
            }
        }
        if (keep != orig_len) {
            s->heap_len = keep;
            for (uint32_t k = keep / 2u; k > 0u; k--) {
                msys_jp_heap_sift_down(s, k - 1u);
            }
        }
    }
    for (MsysJpJob *j = s->run_head; j != NULL; j = j->next) {
        if (j->internal == want) {
            msys_jp_store_u32(&j->cancel_flag, 1u);
            j->discard = 1u;
            affected++;
        }
    }
    MsysJpJob **dhead = want ? &s->int_done_head : &s->done_head;
    while (*dhead != NULL) {
        MsysJpJob *j = *dhead;
        msys_jp_done_remove(s, j);
        msys_jp_free_job_locked(p, s, j);
        affected++;
    }
    MsysJpJob **uhead = want ? &s->int_unclaimed_head : &s->unclaimed_head;
    uint32_t *ucnt = want ? &s->int_unclaimed_count : &s->unclaimed_count;
    while (*uhead != NULL) {
        MsysJpJob *j = *uhead;
        msys_jp_list_remove(uhead, j);
        if (*ucnt > 0u) (*ucnt)--;
        msys_jp_free_job_locked(p, s, j);
        affected++;
    }
    if (s->heap_len == 0u && s->running_count == 0u) {
        s->deficit = 0;
        if (affected > 0u) msys_jp_cv_wake_all(&p->cv_exit);
    }
    return affected;
}

static void msys_jp_free_pool_storage(MsysJpPool *p) {
    for (uint32_t i = 0u; i < MSYS_JP_MAX_SLOTS; i++) {
        free(p->slots[i].heap);
        p->slots[i].heap = NULL;
    }
    msys_jp_sync_destroy(p);
    free(p);
}

/* -------------------------------------------------------------------------
 * Host-owned output allocator passed in JobDesc.alloc_out_fn
 * ------------------------------------------------------------------------- */

static uint64_t msys_jp_alloc_out(uint64_t len) {
    MsysJpPool *p = g_jp_tls_pool;
    MsysJpJob *j = g_jp_tls_job;
    if (len == 0u || !p || !j) return 0u;
    if (len > (uint64_t)MSYS_JP_MAX_IO_BYTES) {
        g_jp_tls_too_large = 1;
        return 0u;
    }
    uint32_t slot = j->mod_slot;
    msys_jp_lock(&p->lock);
    MsysJpSlot *s = &p->slots[slot];
    if (g_jp_tls_out_ptr != NULL) {
        free(g_jp_tls_out_ptr);
        g_jp_tls_out_ptr = NULL;
        msys_jp_release_bytes_locked(p, s, g_jp_tls_out_cap);
        g_jp_tls_out_cap = 0u;
    }
    if (p->stopping || j->discard || j->slot_epoch != s->epoch) {
        msys_jp_unlock(&p->lock);
        return 0u;
    }
    if (!msys_jp_try_charge_locked(p, s, len)) {
        msys_jp_unlock(&p->lock);
        g_jp_tls_too_large = 1;
        return 0u;
    }
    msys_jp_unlock(&p->lock);

    uint8_t *buf = (uint8_t *)malloc((size_t)len);
    if (!buf) {
        msys_jp_lock(&p->lock);
        msys_jp_release_bytes_locked(p, &p->slots[slot], len);
        msys_jp_unlock(&p->lock);
        g_jp_tls_oom = 1;
        return 0u;
    }
    g_jp_tls_out_ptr = buf;
    g_jp_tls_out_cap = len;
    return (uint64_t)(uintptr_t)buf;
}

/* -------------------------------------------------------------------------
 * Deficit round-robin picker & worker loop
 * ------------------------------------------------------------------------- */

static int msys_jp_slot_eligible(const MsysJpSlot *s) {
    if (s->heap_len == 0u) return 0;
    if (s->max_threads != 0u && s->running_count >= s->max_threads) return 0;
    if (s->serial_running > 0u && s->serial_queued_count >= s->heap_len) return 0;
    return 1;
}

static uint32_t msys_jp_best_runnable_idx(const MsysJpSlot *s) {
    if (s->serial_running == 0u) return 0u;
    uint32_t best = UINT32_MAX;
    for (uint32_t i = 0u; i < s->heap_len; i++) {
        const MsysJpJob *cand = s->heap[i];
        if ((cand->flags & MSYS_JP_FLAG_SERIAL) != 0u) continue;
        if (best == UINT32_MAX || msys_jp_job_less(cand, s->heap[best])) {
            best = i;
        }
    }
    return best;
}

static MsysJpJob *msys_jp_pick_next_locked(MsysJpPool *p) {
    if (p->total_queued == 0u) return NULL;
    /* Deficit is clamped to >= -3 * QUANTUM, so at most 4 passes guarantee a
     * positive deficit whenever at least one slot is eligible. */
    for (uint32_t pass = 0u; pass < 5u; pass++) {
        int any_eligible = 0;
        uint32_t hw = p->slot_high_water;
        if (hw == 0u) return NULL;
        uint32_t start = p->rr_cursor < hw ? p->rr_cursor : 0u;
        for (uint32_t off = 0u; off < hw; off++) {
            uint32_t idx = start + off;
            if (idx >= hw) idx -= hw;
            MsysJpSlot *s = &p->slots[idx];
            if (!msys_jp_slot_eligible(s)) continue;
            any_eligible = 1;
            s->deficit += MSYS_JP_DRR_QUANTUM_US;
            if (s->deficit > MSYS_JP_DRR_MAX_DEFICIT_US) {
                s->deficit = MSYS_JP_DRR_MAX_DEFICIT_US;
            }
            if (s->deficit > 0) {
                uint32_t pick_idx = msys_jp_best_runnable_idx(s);
                if (pick_idx == UINT32_MAX) continue;
                MsysJpJob *j = msys_jp_heap_remove_at(s, pick_idx);
                if (p->total_queued > 0u) p->total_queued--;
                s->deficit -= MSYS_JP_DRR_QUANTUM_US;
                if (s->deficit < MSYS_JP_DRR_MIN_DEFICIT_US) {
                    s->deficit = MSYS_JP_DRR_MIN_DEFICIT_US;
                }
                p->rr_cursor = (idx + 1u < hw) ? (idx + 1u) : 0u;
                msys_jp_list_push_front(&s->run_head, j);
                s->running_count++;
                if ((j->flags & MSYS_JP_FLAG_SERIAL) != 0u) s->serial_running++;
                if (j->internal) s->int_running_count++;
                return j;
            }
        }
        if (!any_eligible) return NULL;
    }
    return NULL;
}

static void msys_jp_run_worker(MsysJpPool *p, uint32_t worker_idx) {
    msys_jp_apply_worker_priority();
    msys_jp_guard_fn guard = p->guard_fn;
    if (guard != NULL) guard(1);
    g_jp_tls_pool = p;

    msys_jp_alloc_fn alloc_fn = &msys_jp_alloc_out;
    uintptr_t alloc_addr = 0u;
    memcpy(&alloc_addr, &alloc_fn, sizeof(alloc_addr));

    msys_jp_lock(&p->lock);
    for (;;) {
        if (p->stopping || p->live_workers > p->target_workers) {
            break;
        }
        MsysJpJob *j = msys_jp_pick_next_locked(p);
        if (!j) {
            msys_jp_cv_wait(&p->cv_work, &p->lock);
            continue;
        }
        uint32_t mod_slot = j->mod_slot;
        uint32_t dyn_slot = j->dyn_slot;
        uint32_t dyn_gen = j->dyn_gen;
        uint64_t slot_off = (uint64_t)j->slot_off;
        uint64_t op = j->op;
        uint64_t job_id = j->id;
        uint32_t kind = j->kind;
        uint32_t flags = j->flags;
        uint8_t *in_buf = j->in_buf;
        uint32_t in_len = j->in_len;
        uint8_t is_internal = j->internal;
        msys_jp_job_ctx_fn ctx_fn = p->job_ctx_fn;
        /* Snapshot per-job runtime epoch while holding p->lock so a concurrent
         * purge or world-change (which locks p->lock before bumping epochs)
         * cannot race between pick and context entry. ctx_fn takes only a
         * strict leaf mutex and never calls back into job_pool.c. */
        if (ctx_fn != NULL) {
            uint64_t ctx_op = (is_internal == 0u && j->discard == 0u) ? op : 0ULL;
            ctx_fn(1, mod_slot, ctx_op, dyn_gen);
        }
        msys_jp_unlock(&p->lock);

        MsysJobDesc desc;
        memset(&desc, 0, sizeof(desc));
        desc.kind = kind;
        desc.flags = flags;
        desc.in_ptr = (in_len > 0u && in_buf != NULL) ? (uint64_t)(uintptr_t)in_buf : 0u;
        desc.in_len = (uint64_t)in_len;
        desc.cancel_ptr = (uint64_t)(uintptr_t)&j->cancel_flag;
        desc.progress_ptr = (uint64_t)(uintptr_t)&j->progress;
        desc.alloc_out_fn = (uint64_t)alloc_addr;
        desc.out_ptr = 0u;
        desc.out_len = 0u;
        desc.out_cap = MSYS_JP_MAX_IO_BYTES;

        g_jp_tls_job = j;
        g_jp_tls_out_ptr = NULL;
        g_jp_tls_out_cap = 0u;
        g_jp_tls_too_large = 0;
        g_jp_tls_oom = 0;

        uint8_t trap_buf[MSYS_JP_TRAP_MSG_CAP];
        trap_buf[0] = 0u;
        uint64_t t0 = msys_monotonic_ns();
        int64_t rc = msys_dyn_call_job(
            dyn_slot,
            dyn_gen,
            op,
            (uint64_t)(uintptr_t)&desc,
            slot_off,
            trap_buf,
            sizeof(trap_buf)
        );
        if (ctx_fn != NULL) {
            ctx_fn(0, mod_slot, 0ULL, dyn_gen);
        }
        uint64_t t1 = msys_monotonic_ns();
        uint64_t dur_us_u64 = (t1 > t0) ? ((t1 - t0) / 1000ULL) : 0ULL;
        uint32_t dur_us = dur_us_u64 > (uint64_t)UINT32_MAX ? UINT32_MAX : (uint32_t)dur_us_u64;

        uint8_t *alloc_ptr = g_jp_tls_out_ptr;
        uint64_t alloc_cap = g_jp_tls_out_cap;
        int too_large = g_jp_tls_too_large;
        int oom = g_jp_tls_oom;
        g_jp_tls_job = NULL;
        g_jp_tls_out_ptr = NULL;
        g_jp_tls_out_cap = 0u;
        g_jp_tls_too_large = 0;
        g_jp_tls_oom = 0;

        int trapped = (trap_buf[0] != 0u);
        int cancelled = (msys_jp_load_u32(&j->cancel_flag) != 0u);

        msys_jp_lock(&p->lock);
        MsysJpSlot *s = &p->slots[mod_slot];
        msys_jp_list_remove(&s->run_head, j);
        if (s->running_count > 0u) s->running_count--;
        if ((flags & MSYS_JP_FLAG_SERIAL) != 0u && s->serial_running > 0u) s->serial_running--;
        if (j->internal && s->int_running_count > 0u) s->int_running_count--;

        /* Attach TLS-tracked output allocation to j so accounting stays exact. */
        j->out_buf = alloc_ptr;
        j->charged_out = alloc_cap;
        j->out_len = 0u;
        j->elapsed_us = dur_us;
        msys_jp_free_job_input_locked(p, s, j);

        /* Charge extra DRR deficit for jobs exceeding one quantum. */
        if (dur_us_u64 > (uint64_t)MSYS_JP_DRR_QUANTUM_US) {
            uint64_t extra_u = dur_us_u64 - (uint64_t)MSYS_JP_DRR_QUANTUM_US;
            int64_t extra = extra_u > (uint64_t)MSYS_JP_DRR_MAX_EXTRA_US
                ? MSYS_JP_DRR_MAX_EXTRA_US
                : (int64_t)extra_u;
            s->deficit -= extra;
            if (s->deficit < MSYS_JP_DRR_MIN_DEFICIT_US) {
                s->deficit = MSYS_JP_DRR_MIN_DEFICIT_US;
            }
        }
        if (s->heap_len == 0u && s->running_count == 0u) {
            s->deficit = 0;
        }

        int stale = (p->stopping || j->discard || j->slot_epoch != s->epoch || rc == MSYS_JP_DYN_ERR_STALE);
        if (stale) {
            msys_jp_free_job_locked(p, s, j);
        } else if (trapped) {
            msys_jp_free_job_output_locked(p, s, j);
            j->status = MSYS_JP_STATUS_TRAPPED;
            msys_jp_push_trap_locked(p, mod_slot, dyn_gen, job_id, kind, trap_buf);
            msys_jp_done_push_back(s, j);
        } else if (cancelled) {
            msys_jp_free_job_output_locked(p, s, j);
            j->status = MSYS_JP_STATUS_CANCELLED;
            msys_jp_done_push_back(s, j);
        } else if (too_large || (rc == MSYS_JP_BMOD_ERR_TOO_SMALL && !oom)) {
            msys_jp_free_job_output_locked(p, s, j);
            j->status = MSYS_JP_STATUS_TOO_LARGE;
            msys_jp_done_push_back(s, j);
        } else if (rc != 0 || oom) {
            msys_jp_free_job_output_locked(p, s, j);
            j->status = MSYS_JP_STATUS_FAILED;
            msys_jp_done_push_back(s, j);
        } else if (desc.out_len > 0u) {
            /* Only accept the exact buffer returned by msys_jp_alloc_out on this thread. */
            if (alloc_ptr == NULL
                || desc.out_ptr != (uint64_t)(uintptr_t)alloc_ptr
                || (uint64_t)desc.out_len > alloc_cap
                || desc.out_len > MSYS_JP_MAX_IO_BYTES) {
                msys_jp_free_job_output_locked(p, s, j);
                j->status = (desc.out_len > MSYS_JP_MAX_IO_BYTES)
                    ? MSYS_JP_STATUS_TOO_LARGE
                    : MSYS_JP_STATUS_FAILED;
            } else {
                if (alloc_cap > (uint64_t)desc.out_len) {
                    msys_jp_release_bytes_locked(p, s, alloc_cap - (uint64_t)desc.out_len);
                    j->charged_out = (uint64_t)desc.out_len;
                }
                j->out_len = desc.out_len;
                j->status = MSYS_JP_STATUS_OK;
            }
            msys_jp_done_push_back(s, j);
        } else {
            msys_jp_free_job_output_locked(p, s, j);
            j->status = MSYS_JP_STATUS_OK;
            msys_jp_done_push_back(s, j);
        }

        /* If this slot had queued work throttled by max_threads, wake another worker. */
        if (!p->stopping && s->heap_len > 0u && msys_jp_slot_eligible(s)) {
            msys_jp_cv_wake_one(&p->cv_work);
        }
        if (s->running_count == 0u) {
            msys_jp_cv_wake_all(&p->cv_exit);
        }
    }

    if (p->live_workers > 0u) p->live_workers--;
    p->worker_state[worker_idx] = MSYS_JP_WORKER_EXITED;
    msys_jp_cv_wake_all(&p->cv_exit);
    p->refs--;
    int do_free = (p->refs == 0u);
    msys_jp_unlock(&p->lock);

    g_jp_tls_pool = NULL;
    if (guard != NULL) guard(0);
    if (do_free) {
        msys_jp_free_pool_storage(p);
    }
}

#ifdef _WIN32
static unsigned __stdcall msys_jp_thread_entry(void *arg) {
    MsysJpWorkerArg *wa = (MsysJpWorkerArg *)arg;
    msys_jp_run_worker(wa->pool, wa->idx);
    return 0u;
}
#else
static void *msys_jp_thread_entry(void *arg) {
    MsysJpWorkerArg *wa = (MsysJpWorkerArg *)arg;
    msys_jp_run_worker(wa->pool, wa->idx);
    return NULL;
}
#endif

static void msys_jp_join_handle(msys_jp_thread_t th) {
#ifdef _WIN32
    (void)WaitForSingleObject(th, INFINITE);
    (void)CloseHandle(th);
#else
    (void)pthread_join(th, NULL);
#endif
}

static void msys_jp_detach_handle(msys_jp_thread_t th) {
#ifdef _WIN32
    (void)CloseHandle(th);
#else
    (void)pthread_detach(th);
#endif
}

/* Reaps exited worker slots and spawns new workers up to p->target_workers.
 * Caller must hold p->lock. Returns 1 if at least one worker is live. */
static int msys_jp_ensure_workers_locked(MsysJpPool *p) {
    if (p->stopping) return 0;
    p->started = 1;
    for (uint32_t i = 0u; i < MSYS_JP_MAX_THREADS && p->live_workers < p->target_workers; i++) {
        if (p->worker_state[i] == MSYS_JP_WORKER_ALIVE) continue;
        if (p->worker_state[i] == MSYS_JP_WORKER_EXITED) {
            msys_jp_thread_t old_th = p->workers[i];
            p->worker_state[i] = MSYS_JP_WORKER_EMPTY;
            /* Worker already finished its loop and set EXITED; detach to avoid
             * blocking under p->lock while reclaiming its OS handle cleanly. */
            msys_jp_detach_handle(old_th);
        }
        p->worker_args[i].pool = p;
        p->worker_args[i].idx = i;
        p->worker_state[i] = MSYS_JP_WORKER_ALIVE;
        p->live_workers++;
        p->refs++;
        int ok = 0;
#ifdef _WIN32
        uintptr_t raw = _beginthreadex(
            NULL,
            (unsigned)MSYS_JP_STACK_BYTES,
            msys_jp_thread_entry,
            &p->worker_args[i],
            STACK_SIZE_PARAM_IS_A_RESERVATION,
            NULL
        );
        if (raw != 0u) {
            p->workers[i] = (HANDLE)raw;
            ok = 1;
        }
#else
        pthread_attr_t attr;
        if (pthread_attr_init(&attr) == 0) {
            size_t stack_sz = (size_t)MSYS_JP_STACK_BYTES;
#ifdef PTHREAD_STACK_MIN
            long pmin = (long)PTHREAD_STACK_MIN;
            if (pmin > 0L && stack_sz < (size_t)pmin) stack_sz = (size_t)pmin;
#endif
            (void)pthread_attr_setstacksize(&attr, stack_sz);
            if (pthread_create(&p->workers[i], &attr, msys_jp_thread_entry, &p->worker_args[i]) == 0) {
                ok = 1;
            }
            (void)pthread_attr_destroy(&attr);
        }
#endif
        if (!ok) {
            p->worker_state[i] = MSYS_JP_WORKER_EMPTY;
            p->live_workers--;
            p->refs--;
            break;
        }
    }
    return p->live_workers > 0u ? 1 : 0;
}

/* -------------------------------------------------------------------------
 * Public C11 API (msys_jp_*)
 * ------------------------------------------------------------------------- */

uint64_t msys_jp_create(uint32_t thread_count, uint64_t worker_guard_fn) {
    uint32_t reg_idx = MSYS_JP_REG_CAP;
    uint64_t reg_gen = 0u;
    msys_jp_lock(&g_jp_reg_lock);
    for (uint32_t i = 0u; i < MSYS_JP_REG_CAP; i++) {
        if (g_jp_reg[i].pool == NULL && !g_jp_reg[i].reserved) {
            g_jp_reg[i].reserved = 1;
            uint64_t next_gen = (g_jp_reg[i].gen + 1u) & MSYS_JP_GEN_MASK;
            if (next_gen == 0u) next_gen = 1u;
            g_jp_reg[i].gen = next_gen;
            reg_idx = i;
            reg_gen = next_gen;
            break;
        }
    }
    msys_jp_unlock(&g_jp_reg_lock);
    if (reg_idx >= MSYS_JP_REG_CAP) return 0u;

    MsysJpPool *p = (MsysJpPool *)calloc(1u, sizeof(*p));
    if (!p || !msys_jp_sync_init(p)) {
        free(p);
        msys_jp_lock(&g_jp_reg_lock);
        g_jp_reg[reg_idx].reserved = 0;
        msys_jp_unlock(&g_jp_reg_lock);
        return 0u;
    }
    p->refs = 1u;
    p->target_workers = msys_jp_resolve_threads(thread_count);
    p->next_id = 1u;
    if (worker_guard_fn != 0u) {
        uintptr_t addr = (uintptr_t)worker_guard_fn;
        memcpy(&p->guard_fn, &addr, sizeof(p->guard_fn));
    }
    for (uint32_t i = 0u; i < MSYS_JP_MAX_SLOTS; i++) {
        p->slots[i].dyn_slot = MSYS_JP_NO_DYN_SLOT;
    }
    msys_jp_store_u32(&p->trap_count, 0u);

    msys_jp_lock(&g_jp_reg_lock);
    g_jp_reg[reg_idx].pool = p;
    g_jp_reg[reg_idx].reserved = 0;
    msys_jp_unlock(&g_jp_reg_lock);
    return msys_jp_encode_handle(reg_idx, reg_gen);
}

void msys_jp_set_job_ctx_fn(uint64_t h, uint64_t fn_addr) {
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return;
    msys_jp_job_ctx_fn fn = NULL;
    if (fn_addr != 0u) {
        uintptr_t addr = (uintptr_t)fn_addr;
        memcpy(&fn, &addr, sizeof(fn));
    }
    msys_jp_lock(&p->lock);
    p->job_ctx_fn = fn;
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
}

uint32_t msys_jp_set_thread_count(uint64_t h, uint32_t thread_count) {
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;
    uint32_t resolved = msys_jp_resolve_threads(thread_count);
    msys_jp_lock(&p->lock);
    if (!p->stopping) {
        uint32_t prev = p->target_workers;
        p->target_workers = resolved;
        if (p->started) {
            if (resolved > p->live_workers) {
                (void)msys_jp_ensure_workers_locked(p);
                msys_jp_cv_wake_all(&p->cv_work);
            } else if (resolved < prev) {
                msys_jp_cv_wake_all(&p->cv_work);
            }
        }
    }
    uint32_t out = p->target_workers;
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return out;
}

uint32_t msys_jp_worker_count(uint64_t h) {
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;
    msys_jp_lock(&p->lock);
    uint32_t out = p->started ? p->live_workers : p->target_workers;
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return out;
}

void msys_jp_bind_slot(uint64_t h, uint32_t mod_slot, uint32_t dyn_slot, uint32_t dyn_gen, uint32_t slot_off) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS) return;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return;
    msys_jp_lock(&p->lock);
    MsysJpSlot *s = &p->slots[mod_slot];
    s->dyn_slot = dyn_slot;
    s->dyn_gen = dyn_gen;
    s->slot_off = slot_off;
    if (mod_slot + 1u > p->slot_high_water) p->slot_high_water = mod_slot + 1u;
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
}

void msys_jp_unbind_slot(uint64_t h, uint32_t mod_slot) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS) return;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return;
    msys_jp_lock(&p->lock);
    MsysJpSlot *s = &p->slots[mod_slot];
    s->dyn_slot = MSYS_JP_NO_DYN_SLOT;
    s->dyn_gen = 0u;
    s->slot_off = 0u;
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
}

void msys_jp_set_slot_max_threads(uint64_t h, uint32_t mod_slot, uint32_t max_threads) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS) return;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return;
    uint32_t clamped = max_threads > MSYS_JP_MAX_THREADS ? MSYS_JP_MAX_THREADS : max_threads;
    msys_jp_lock(&p->lock);
    MsysJpSlot *s = &p->slots[mod_slot];
    s->max_threads = clamped;
    if (!p->stopping && msys_jp_slot_eligible(s)) {
        msys_jp_cv_wake_all(&p->cv_work);
    }
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
}

static uint64_t msys_jp_submit_impl(
    uint64_t h,
    uint32_t mod_slot,
    uint64_t op,
    uint32_t kind,
    uint32_t priority,
    uint32_t flags,
    uint64_t in_addr,
    uint32_t in_len,
    uint8_t internal
) {
    if (g_jp_tls_pool != NULL) return 0u;
    if (mod_slot >= MSYS_JP_MAX_SLOTS) return 0u;
    if ((flags & ~MSYS_JP_FLAG_VALID_MASK) != 0u) return 0u;
    if (in_len > MSYS_JP_MAX_IO_BYTES) return 0u;
    if (in_len > 0u && in_addr == 0u) return 0u;
    if (op == 0u) op = MSYS_JP_BMOD_OP_JOB;

    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;

    msys_jp_lock(&p->lock);
    MsysJpSlot *s = &p->slots[mod_slot];
    if (p->stopping
        || s->dyn_slot == MSYS_JP_NO_DYN_SLOT
        || s->dyn_gen == 0u
        || s->heap_len >= MSYS_JP_MAX_QUEUED_PER_MOD
        || (internal ? (s->int_done_count + s->int_unclaimed_count) : (s->done_count + s->unclaimed_count)) >= MSYS_JP_MAX_RETAINED_PER_MOD
        || !msys_jp_try_charge_locked(p, s, (uint64_t)in_len)) {
        msys_jp_unlock(&p->lock);
        msys_jp_unpin(p);
        return 0u;
    }
    uint32_t dyn_slot = s->dyn_slot;
    uint32_t dyn_gen = s->dyn_gen;
    uint32_t slot_off = s->slot_off;
    uint64_t epoch = s->epoch;
    msys_jp_unlock(&p->lock);

    MsysJpJob *j = (MsysJpJob *)calloc(1u, sizeof(*j));
    uint8_t *in_copy = NULL;
    if (j && in_len > 0u) {
        in_copy = (uint8_t *)malloc((size_t)in_len);
        if (!in_copy) {
            free(j);
            j = NULL;
        } else {
            memcpy(in_copy, (const void *)(uintptr_t)in_addr, (size_t)in_len);
        }
    }
    if (!j) {
        msys_jp_lock(&p->lock);
        msys_jp_release_bytes_locked(p, &p->slots[mod_slot], (uint64_t)in_len);
        msys_jp_unlock(&p->lock);
        msys_jp_unpin(p);
        return 0u;
    }

    msys_jp_lock(&p->lock);
    s = &p->slots[mod_slot];
    if (p->stopping
        || s->epoch != epoch
        || s->dyn_slot != dyn_slot
        || s->dyn_gen != dyn_gen
        || s->heap_len >= MSYS_JP_MAX_QUEUED_PER_MOD
        || !msys_jp_ensure_workers_locked(p)) {
        msys_jp_release_bytes_locked(p, s, (uint64_t)in_len);
        msys_jp_unlock(&p->lock);
        free(in_copy);
        free(j);
        msys_jp_unpin(p);
        return 0u;
    }
    uint64_t id = p->next_id++;
    if (id == 0u) id = p->next_id++;
    j->id = id;
    j->op = op;
    j->slot_epoch = epoch;
    j->mod_slot = mod_slot;
    j->dyn_slot = dyn_slot;
    j->dyn_gen = dyn_gen;
    j->slot_off = slot_off;
    j->kind = kind;
    j->flags = flags;
    j->priority = (uint8_t)(priority & 0xFFu);
    j->internal = internal ? 1u : 0u;
    j->in_buf = in_copy;
    j->in_len = in_len;
    j->charged_in = (uint64_t)in_len;
    j->heap_idx = UINT32_MAX;
    msys_jp_store_u32(&j->cancel_flag, 0u);
    msys_jp_store_u64(&j->progress, 0u);

    if (!msys_jp_heap_push(s, j)) {
        msys_jp_release_bytes_locked(p, s, (uint64_t)in_len);
        msys_jp_unlock(&p->lock);
        free(in_copy);
        free(j);
        msys_jp_unpin(p);
        return 0u;
    }
    p->total_queued++;
    if (msys_jp_slot_eligible(s)) {
        msys_jp_cv_wake_one(&p->cv_work);
    }
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return id;
}

uint64_t msys_jp_submit_op_raw(
    uint64_t h,
    uint32_t mod_slot,
    uint64_t op,
    uint32_t kind,
    uint32_t priority,
    uint32_t flags,
    uint64_t in_addr,
    uint32_t in_len
) {
    return msys_jp_submit_impl(h, mod_slot, op, kind, priority, flags, in_addr, in_len, 0u);
}

uint64_t msys_jp_submit(
    uint64_t h,
    uint32_t mod_slot,
    uint32_t kind,
    uint32_t priority,
    uint32_t flags,
    const uint8_t *in_ptr,
    size_t in_len
) {
    if (in_len > (size_t)MSYS_JP_MAX_IO_BYTES) return 0u;
    uint64_t addr = (in_len > 0u && in_ptr != NULL) ? (uint64_t)(uintptr_t)in_ptr : 0u;
    return msys_jp_submit_impl(
        h, mod_slot, MSYS_JP_BMOD_OP_JOB, kind, priority, flags, addr, (uint32_t)in_len, 0u
    );
}

/* Submits a runtime-owned internal job (for example BMOD_OP_TERRAIN_PREVIEW = 9)
 * isolated from mod-visible poll/take/cancel/stats. Rejects op == 0. */
uint64_t msys_jp_submit_internal(
    uint64_t h,
    uint32_t mod_slot,
    uint64_t op,
    uint32_t kind,
    uint32_t priority,
    uint32_t flags,
    const uint8_t *in_ptr,
    size_t in_len
) {
    if (op == 0u || in_len > (size_t)MSYS_JP_MAX_IO_BYTES) return 0u;
    uint64_t addr = (in_len > 0u && in_ptr != NULL) ? (uint64_t)(uintptr_t)in_ptr : 0u;
    return msys_jp_submit_impl(
        h, mod_slot, op, kind, priority, flags, addr, (uint32_t)in_len, 1u
    );
}

int32_t msys_jp_cancel(uint64_t h, uint32_t mod_slot, uint64_t id) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS) return 0;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0;
    int32_t found = 0;
    msys_jp_lock(&p->lock);
    if (id == 0u) {
        found = msys_jp_purge_slot_kind_locked(p, mod_slot, 0u) > 0u ? 1 : 0;
        msys_jp_unlock(&p->lock);
        msys_jp_unpin(p);
        return found;
    }
    MsysJpSlot *s = &p->slots[mod_slot];
    for (uint32_t i = 0u; i < s->heap_len; i++) {
        if (!s->heap[i]->internal && s->heap[i]->id == id) {
            MsysJpJob *j = msys_jp_heap_remove_at(s, i);
            if (p->total_queued > 0u) p->total_queued--;
            msys_jp_free_job_input_locked(p, s, j);
            j->status = MSYS_JP_STATUS_CANCELLED;
            j->elapsed_us = 0u;
            msys_jp_done_push_back(s, j);
            if (s->heap_len == 0u && s->running_count == 0u) {
                s->deficit = 0;
                msys_jp_cv_wake_all(&p->cv_exit);
            }
            found = 1;
            break;
        }
    }
    if (!found) {
        for (MsysJpJob *j = s->run_head; j != NULL; j = j->next) {
            if (!j->internal && j->id == id) {
                msys_jp_store_u32(&j->cancel_flag, 1u);
                found = 1;
                break;
            }
        }
    }
    if (!found) {
        for (MsysJpJob *j = s->done_head; j != NULL; j = j->next) {
            if (j->id == id) {
                msys_jp_done_remove(s, j);
                msys_jp_free_job_locked(p, s, j);
                found = 1;
                break;
            }
        }
    }
    if (!found) {
        for (MsysJpJob *j = s->unclaimed_head; j != NULL; j = j->next) {
            if (j->id == id) {
                msys_jp_list_remove(&s->unclaimed_head, j);
                if (s->unclaimed_count > 0u) s->unclaimed_count--;
                msys_jp_free_job_locked(p, s, j);
                found = 1;
                break;
            }
        }
    }
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return found;
}

/* Cancels and discards a runtime-owned internal job (or all internal jobs on mod_slot when id == 0). */
int32_t msys_jp_cancel_internal(uint64_t h, uint32_t mod_slot, uint64_t id) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS) return 0;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0;
    int32_t found = 0;
    msys_jp_lock(&p->lock);
    if (id == 0u) {
        found = msys_jp_purge_slot_kind_locked(p, mod_slot, 1u) > 0u ? 1 : 0;
        msys_jp_unlock(&p->lock);
        msys_jp_unpin(p);
        return found;
    }
    MsysJpSlot *s = &p->slots[mod_slot];
    for (uint32_t i = 0u; i < s->heap_len; i++) {
        if (s->heap[i]->internal && s->heap[i]->id == id) {
            MsysJpJob *j = msys_jp_heap_remove_at(s, i);
            if (p->total_queued > 0u) p->total_queued--;
            msys_jp_free_job_locked(p, s, j);
            if (s->heap_len == 0u && s->running_count == 0u) {
                s->deficit = 0;
                msys_jp_cv_wake_all(&p->cv_exit);
            }
            found = 1;
            break;
        }
    }
    if (!found) {
        for (MsysJpJob *j = s->run_head; j != NULL; j = j->next) {
            if (j->internal && j->id == id) {
                msys_jp_store_u32(&j->cancel_flag, 1u);
                j->discard = 1u;
                found = 1;
                break;
            }
        }
    }
    if (!found) {
        for (MsysJpJob *j = s->int_done_head; j != NULL; j = j->next) {
            if (j->id == id) {
                msys_jp_done_remove(s, j);
                msys_jp_free_job_locked(p, s, j);
                found = 1;
                break;
            }
        }
    }
    if (!found) {
        for (MsysJpJob *j = s->int_unclaimed_head; j != NULL; j = j->next) {
            if (j->id == id) {
                msys_jp_list_remove(&s->int_unclaimed_head, j);
                if (s->int_unclaimed_count > 0u) s->int_unclaimed_count--;
                msys_jp_free_job_locked(p, s, j);
                found = 1;
                break;
            }
        }
    }
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return found;
}

/* Cancels and discards all runtime-owned internal jobs across all slots. */
uint32_t msys_jp_cancel_all_internal(uint64_t h) {
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;
    uint32_t total = 0u;
    msys_jp_lock(&p->lock);
    for (uint32_t si = 0u; si < MSYS_JP_MAX_SLOTS; si++) {
        total += msys_jp_purge_slot_kind_locked(p, si, 1u);
    }
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return total;
}

void msys_jp_purge_slot(uint64_t h, uint32_t mod_slot) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS) return;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return;
    msys_jp_lock(&p->lock);
    (void)msys_jp_purge_slot_locked(p, mod_slot);
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
}

uint64_t msys_jp_purge_slot_fn_addr(void) {
    msys_jp_purge_fn fn = &msys_jp_purge_slot;
    uintptr_t addr = 0u;
    memcpy(&addr, &fn, sizeof(addr));
    return (uint64_t)addr;
}

static uint32_t msys_jp_cancel_by_flags_locked(MsysJpPool *p, uint32_t flag_mask) {
    if (flag_mask == 0u) return 0u;
    uint32_t cancelled = 0u;
    for (uint32_t si = 0u; si < MSYS_JP_MAX_SLOTS; si++) {
        MsysJpSlot *s = &p->slots[si];
        if (s->heap_len > 0u) {
            uint32_t keep = 0u;
            uint32_t orig_len = s->heap_len;
            for (uint32_t i = 0u; i < orig_len; i++) {
                MsysJpJob *j = s->heap[i];
                if ((j->flags & flag_mask) != 0u) {
                    if (p->total_queued > 0u) p->total_queued--;
                    if (j->internal && s->int_queued_count > 0u) s->int_queued_count--;
                    if ((j->flags & MSYS_JP_FLAG_SERIAL) != 0u && s->serial_queued_count > 0u) s->serial_queued_count--;
                    j->heap_idx = UINT32_MAX;
                    msys_jp_free_job_input_locked(p, s, j);
                    j->status = MSYS_JP_STATUS_CANCELLED;
                    j->elapsed_us = 0u;
                    msys_jp_done_push_back(s, j);
                    cancelled++;
                } else {
                    s->heap[keep] = j;
                    j->heap_idx = keep;
                    keep++;
                }
            }
            if (keep != orig_len) {
                s->heap_len = keep;
                for (uint32_t k = keep / 2u; k > 0u; k--) {
                    msys_jp_heap_sift_down(s, k - 1u);
                }
            }
        }
        for (MsysJpJob *j = s->run_head; j != NULL; j = j->next) {
            if ((j->flags & flag_mask) != 0u) {
                msys_jp_store_u32(&j->cancel_flag, 1u);
                cancelled++;
            }
        }
        for (MsysJpJob *j = s->done_head; j != NULL; j = j->next) {
            if ((j->flags & flag_mask) != 0u && j->status == MSYS_JP_STATUS_OK) {
                msys_jp_free_job_output_locked(p, s, j);
                j->status = MSYS_JP_STATUS_CANCELLED;
                cancelled++;
            }
        }
        MsysJpJob *u = s->unclaimed_head;
        while (u != NULL) {
            MsysJpJob *next = u->next;
            if ((u->flags & flag_mask) != 0u) {
                msys_jp_list_remove(&s->unclaimed_head, u);
                if (s->unclaimed_count > 0u) s->unclaimed_count--;
                msys_jp_free_job_locked(p, s, u);
                cancelled++;
            }
            u = next;
        }
        for (MsysJpJob *j = s->int_done_head; j != NULL; j = j->next) {
            if ((j->flags & flag_mask) != 0u && j->status == MSYS_JP_STATUS_OK) {
                msys_jp_free_job_output_locked(p, s, j);
                j->status = MSYS_JP_STATUS_CANCELLED;
                cancelled++;
            }
        }
        MsysJpJob *iu = s->int_unclaimed_head;
        while (iu != NULL) {
            MsysJpJob *next = iu->next;
            if ((iu->flags & flag_mask) != 0u) {
                msys_jp_list_remove(&s->int_unclaimed_head, iu);
                if (s->int_unclaimed_count > 0u) s->int_unclaimed_count--;
                msys_jp_free_job_locked(p, s, iu);
                cancelled++;
            }
            iu = next;
        }
        if (s->heap_len == 0u && s->running_count == 0u) {
            s->deficit = 0;
        }
    }
    if (cancelled > 0u) msys_jp_cv_wake_all(&p->cv_exit);
    return cancelled;
}

uint32_t msys_jp_cancel_by_flags(uint64_t h, uint32_t flag_mask) {
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;
    msys_jp_lock(&p->lock);
    uint32_t n = msys_jp_cancel_by_flags_locked(p, flag_mask & MSYS_JP_FLAG_VALID_MASK);
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return n;
}

uint32_t msys_jp_observe_dim(uint64_t h, int32_t dim) {
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;
    uint32_t n = 0u;
    msys_jp_lock(&p->lock);
    if (!p->has_dim) {
        p->has_dim = 1;
        p->last_dim = dim;
    } else if (p->last_dim != dim) {
        p->last_dim = dim;
        n = msys_jp_cancel_by_flags_locked(p, MSYS_JP_FLAG_CANCEL_ON_DIM);
    }
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return n;
}

uint32_t msys_jp_on_world_change(uint64_t h) {
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;
    msys_jp_lock(&p->lock);
    p->has_dim = 0;
    p->last_dim = 0;
    uint32_t n = msys_jp_cancel_by_flags_locked(
        p, MSYS_JP_FLAG_CANCEL_ON_WORLD | MSYS_JP_FLAG_CANCEL_ON_DIM
    );
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return n;
}

static uint32_t msys_jp_poll_impl(uint64_t h, uint32_t mod_slot, uint64_t out_addr, uint32_t max_count, uint8_t internal) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS || max_count == 0u || out_addr == 0u) return 0u;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;
    uint8_t *dst = (uint8_t *)(uintptr_t)out_addr;
    uint32_t count = 0u;
    msys_jp_lock(&p->lock);
    MsysJpSlot *s = &p->slots[mod_slot];
    MsysJpJob **dhead = internal ? &s->int_done_head : &s->done_head;
    MsysJpJob **uhead = internal ? &s->int_unclaimed_head : &s->unclaimed_head;
    uint32_t *ucnt = internal ? &s->int_unclaimed_count : &s->unclaimed_count;
    while (count < max_count && *dhead != NULL) {
        MsysJpJob *j = *dhead;
        msys_jp_done_remove(s, j);
        uint8_t *rec = dst + (size_t)count * (size_t)MSYS_JP_DONE_WIRE_BYTES;
        msys_jp_put_u64_le(rec + 0u, j->id);
        msys_jp_put_u32_le(rec + 8u, j->kind);
        rec[12] = j->status;
        rec[13] = (uint8_t)(j->flags & 0xFFu);
        msys_jp_put_u16_le(rec + 14u, 0u);
        msys_jp_put_u32_le(rec + 16u, j->out_len);
        msys_jp_put_u32_le(rec + 20u, j->elapsed_us);
        if (j->status == MSYS_JP_STATUS_OK && j->out_len > 0u && j->out_buf != NULL) {
            msys_jp_list_push_front(uhead, j);
            (*ucnt)++;
        } else {
            msys_jp_free_job_locked(p, s, j);
        }
        count++;
    }
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return count;
}

/* Pops up to max_count mod-owned JobDone records (24 B LE each) directly into out_addr.
 * Non-empty payloads (out_len > 0) stay in unclaimed until msys_jp_take_raw or cancel.
 * Runtime-owned internal jobs are never returned here. */
uint32_t msys_jp_poll_raw(uint64_t h, uint32_t mod_slot, uint64_t out_addr, uint32_t max_count) {
    return msys_jp_poll_impl(h, mod_slot, out_addr, max_count, 0u);
}

uint32_t msys_jp_poll(uint64_t h, uint32_t mod_slot, uint8_t *out_ptr, size_t out_len) {
    if (!out_ptr || out_len < MSYS_JP_DONE_WIRE_BYTES) return 0u;
    size_t max_c = out_len / MSYS_JP_DONE_WIRE_BYTES;
    if (max_c > (size_t)UINT32_MAX) max_c = (size_t)UINT32_MAX;
    return msys_jp_poll_impl(h, mod_slot, (uint64_t)(uintptr_t)out_ptr, (uint32_t)max_c, 0u);
}

/* Pops completed runtime-owned internal JobDone records (24 B LE each) for mod_slot. */
uint32_t msys_jp_poll_internal(uint64_t h, uint32_t mod_slot, uint8_t *out_ptr, size_t out_len) {
    if (!out_ptr || out_len < MSYS_JP_DONE_WIRE_BYTES) return 0u;
    size_t max_c = out_len / MSYS_JP_DONE_WIRE_BYTES;
    if (max_c > (size_t)UINT32_MAX) max_c = (size_t)UINT32_MAX;
    return msys_jp_poll_impl(h, mod_slot, (uint64_t)(uintptr_t)out_ptr, (uint32_t)max_c, 1u);
}

static int64_t msys_jp_take_impl(
    uint64_t h,
    uint32_t mod_slot,
    uint64_t id,
    uint64_t out_addr,
    uint32_t out_cap,
    uint8_t *actual_len_out,
    size_t actual_len_cap,
    uint8_t internal
) {
    if (actual_len_out && actual_len_cap >= 4u) msys_jp_put_u32_le(actual_len_out, 0u);
    if (mod_slot >= MSYS_JP_MAX_SLOTS || id == 0u) return -1;
    if (out_cap > 0u && out_addr == 0u) return -1;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return -1;

    msys_jp_lock(&p->lock);
    MsysJpSlot *s = &p->slots[mod_slot];
    MsysJpJob **uhead = internal ? &s->int_unclaimed_head : &s->unclaimed_head;
    uint32_t *ucnt = internal ? &s->int_unclaimed_count : &s->unclaimed_count;
    MsysJpJob *dhead = internal ? s->int_done_head : s->done_head;
    MsysJpJob *found = NULL;
    int from_unclaimed = 0;
    for (MsysJpJob *j = *uhead; j != NULL; j = j->next) {
        if (j->id == id) {
            found = j;
            from_unclaimed = 1;
            break;
        }
    }
    if (!found) {
        for (MsysJpJob *j = dhead; j != NULL; j = j->next) {
            if (j->id == id && j->status == MSYS_JP_STATUS_OK && j->out_len > 0u) {
                found = j;
                break;
            }
        }
    }
    if (!found) {
        msys_jp_unlock(&p->lock);
        msys_jp_unpin(p);
        return -1;
    }
    uint32_t plen = found->out_len;
    if (actual_len_out && actual_len_cap >= 4u) msys_jp_put_u32_le(actual_len_out, plen);
    if (out_cap < plen) {
        msys_jp_unlock(&p->lock);
        msys_jp_unpin(p);
        return -4;
    }
    uint8_t *buf = found->out_buf;
    found->out_buf = NULL;
    found->out_len = 0u;
    if (found->charged_out > 0u) {
        msys_jp_release_bytes_locked(p, s, found->charged_out);
        found->charged_out = 0u;
    }
    if (from_unclaimed) {
        msys_jp_list_remove(uhead, found);
        if (*ucnt > 0u) (*ucnt)--;
        msys_jp_free_job_locked(p, s, found);
    }
    msys_jp_unlock(&p->lock);

    if (plen > 0u && buf != NULL) {
        memcpy((void *)(uintptr_t)out_addr, buf, (size_t)plen);
    }
    free(buf);
    msys_jp_unpin(p);
    return (int64_t)plen;
}

/* Copies and frees a completed mod-owned job's payload.
 * Returns >= 0 (bytes copied), -1 (missing), or -4 (out_cap too small; NOT freed).
 * Writes the actual payload length into actual_len_out (4 B LE) when non-null and found. */
int64_t msys_jp_take_raw(
    uint64_t h,
    uint32_t mod_slot,
    uint64_t id,
    uint64_t out_addr,
    uint32_t out_cap,
    uint8_t *actual_len_out,
    size_t actual_len_cap
) {
    return msys_jp_take_impl(h, mod_slot, id, out_addr, out_cap, actual_len_out, actual_len_cap, 0u);
}

int64_t msys_jp_take(uint64_t h, uint32_t mod_slot, uint64_t id, uint8_t *out_ptr, size_t out_len) {
    uint32_t cap = out_len > (size_t)UINT32_MAX ? UINT32_MAX : (uint32_t)out_len;
    uint64_t addr = (cap > 0u && out_ptr != NULL) ? (uint64_t)(uintptr_t)out_ptr : 0u;
    return msys_jp_take_impl(h, mod_slot, id, addr, cap, NULL, 0u, 0u);
}

/* Copies and frees a completed runtime-owned internal job's payload. */
int64_t msys_jp_take_internal(uint64_t h, uint32_t mod_slot, uint64_t id, uint8_t *out_ptr, size_t out_len) {
    uint32_t cap = out_len > (size_t)UINT32_MAX ? UINT32_MAX : (uint32_t)out_len;
    uint64_t addr = (cap > 0u && out_ptr != NULL) ? (uint64_t)(uintptr_t)out_ptr : 0u;
    return msys_jp_take_impl(h, mod_slot, id, addr, cap, NULL, 0u, 1u);
}

/* Returns 1 when runtime-owned internal job id is still queued, running (not discarded),
 * done, or unclaimed on mod_slot; else 0. */
int32_t msys_jp_has_internal_job(uint64_t h, uint32_t mod_slot, uint64_t id) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS || id == 0u) return 0;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0;
    int32_t found = 0;
    msys_jp_lock(&p->lock);
    const MsysJpSlot *s = &p->slots[mod_slot];
    for (uint32_t i = 0u; i < s->heap_len; i++) {
        if (s->heap[i]->internal && s->heap[i]->id == id) {
            found = 1;
            break;
        }
    }
    if (!found) {
        for (const MsysJpJob *j = s->run_head; j != NULL; j = j->next) {
            if (j->internal && !j->discard && j->id == id) {
                found = 1;
                break;
            }
        }
    }
    if (!found) {
        for (const MsysJpJob *j = s->int_done_head; j != NULL; j = j->next) {
            if (j->id == id) {
                found = 1;
                break;
            }
        }
    }
    if (!found) {
        for (const MsysJpJob *j = s->int_unclaimed_head; j != NULL; j = j->next) {
            if (j->id == id) {
                found = 1;
                break;
            }
        }
    }
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return found;
}

/* Returns 1 when mod_slot is currently bound to a live (dyn_slot, dyn_gen) and the pool is active. */
int32_t msys_jp_is_slot_bound(uint64_t h, uint32_t mod_slot) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS) return 0;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0;
    msys_jp_lock(&p->lock);
    const MsysJpSlot *s = &p->slots[mod_slot];
    int32_t bound = (!p->stopping && s->dyn_slot != MSYS_JP_NO_DYN_SLOT && s->dyn_gen != 0u) ? 1 : 0;
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return bound;
}

/* Writes 32-byte LE JobStats into out_ptr (excluding runtime-owned internal job counts).
 * Returns 1 on success, 0 on invalid args. */
int32_t msys_jp_stats(uint64_t h, uint32_t mod_slot, uint8_t *out_ptr, size_t out_len) {
    if (!out_ptr || out_len < MSYS_JP_STATS_WIRE_BYTES || mod_slot >= MSYS_JP_MAX_SLOTS) return 0;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0;
    msys_jp_lock(&p->lock);
    const MsysJpSlot *s = &p->slots[mod_slot];
    uint32_t workers = p->started ? p->live_workers : p->target_workers;
    uint32_t queued = s->heap_len >= s->int_queued_count ? (s->heap_len - s->int_queued_count) : 0u;
    uint32_t running = s->running_count >= s->int_running_count ? (s->running_count - s->int_running_count) : 0u;
    msys_jp_put_u32_le(out_ptr + 0u, workers);
    msys_jp_put_u32_le(out_ptr + 4u, queued);
    msys_jp_put_u32_le(out_ptr + 8u, running);
    msys_jp_put_u32_le(out_ptr + 12u, s->done_count);
    msys_jp_put_u64_le(out_ptr + 16u, s->bytes);
    msys_jp_put_u64_le(out_ptr + 24u, MSYS_JP_MOD_BUDGET_BYTES);
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return 1;
}

/* Reads packed (done | (total << 32)) progress for a currently running mod-owned job, or 0. */
uint64_t msys_jp_progress(uint64_t h, uint32_t mod_slot, uint64_t id) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS || id == 0u) return 0u;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;
    uint64_t val = 0u;
    msys_jp_lock(&p->lock);
    for (MsysJpJob *j = p->slots[mod_slot].run_head; j != NULL; j = j->next) {
        if (!j->internal && j->id == id) {
            val = msys_jp_load_u64(&j->progress);
            break;
        }
    }
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return val;
}

uint32_t msys_jp_pending_traps(uint64_t h) {
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;
    uint32_t n = msys_jp_load_u32(&p->trap_count);
    msys_jp_unpin(p);
    return n;
}

/* Pops one pending trap notification into out_ptr:
 *   0..4: mod_slot (u32), 4..8: dyn_gen (u32), 8..16: job_id (u64),
 *   16..20: kind (u32), 20..24: msg_len (u32), 24..: UTF-8 msg bytes.
 * Returns total bytes written (> 0), or 0 when empty or buffer too small. */
uint32_t msys_jp_pop_trap(uint64_t h, uint8_t *out_ptr, size_t out_len) {
    if (!out_ptr || out_len < MSYS_JP_TRAP_HDR_BYTES) return 0u;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0u;
    if (msys_jp_load_u32(&p->trap_count) == 0u) {
        msys_jp_unpin(p);
        return 0u;
    }
    uint32_t written = 0u;
    msys_jp_lock(&p->lock);
    uint32_t cnt = msys_jp_load_u32(&p->trap_count);
    if (cnt > 0u) {
        const MsysJpTrap *t = &p->traps[p->trap_head];
        size_t avail = out_len - MSYS_JP_TRAP_HDR_BYTES;
        size_t copy_n = (size_t)t->msg_len < avail ? (size_t)t->msg_len : avail;
        msys_jp_put_u32_le(out_ptr + 0u, t->mod_slot);
        msys_jp_put_u32_le(out_ptr + 4u, t->dyn_gen);
        msys_jp_put_u64_le(out_ptr + 8u, t->job_id);
        msys_jp_put_u32_le(out_ptr + 16u, t->kind);
        msys_jp_put_u32_le(out_ptr + 20u, (uint32_t)copy_n);
        if (copy_n > 0u) memcpy(out_ptr + MSYS_JP_TRAP_HDR_BYTES, t->msg, copy_n);
        p->trap_head = (p->trap_head + 1u) % MSYS_JP_TRAP_RING_CAP;
        msys_jp_store_u32(&p->trap_count, cnt - 1u);
        written = (uint32_t)(MSYS_JP_TRAP_HDR_BYTES + copy_n);
    }
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return written;
}

/* Waits up to wait_ms for mod_slot to have 0 queued and 0 running jobs.
 * Returns 1 if idle, 0 on timeout or invalid args. */
int32_t msys_jp_wait_slot_idle(uint64_t h, uint32_t mod_slot, uint32_t wait_ms) {
    if (mod_slot >= MSYS_JP_MAX_SLOTS || g_jp_tls_pool != NULL) return 0;
    MsysJpPool *p = msys_jp_pin(h);
    if (!p) return 0;
    uint64_t start_ns = msys_monotonic_ns();
    uint64_t budget_ns = (uint64_t)wait_ms * 1000000ULL;
    msys_jp_lock(&p->lock);
    while (p->slots[mod_slot].heap_len > 0u || p->slots[mod_slot].running_count > 0u) {
        if (wait_ms == 0u) break;
        uint64_t now_ns = msys_monotonic_ns();
        uint64_t elapsed = now_ns > start_ns ? (now_ns - start_ns) : 0u;
        if (elapsed >= budget_ns) break;
        uint64_t rem_ns = budget_ns - elapsed;
        uint32_t rem_ms = (uint32_t)((rem_ns + 999999ULL) / 1000000ULL);
        msys_jp_cv_wait_ms(&p->cv_exit, &p->lock, rem_ms);
    }
    int32_t idle = (p->slots[mod_slot].heap_len == 0u && p->slots[mod_slot].running_count == 0u) ? 1 : 0;
    msys_jp_unlock(&p->lock);
    msys_jp_unpin(p);
    return idle;
}

/* Cancels all jobs, waits up to wait_ms for workers to exit, joins exited
 * workers, and detaches any stuck worker so process exit never hangs.
 * Returns the number of workers that had to be detached (0 when all joined). */
uint32_t msys_jp_destroy(uint64_t h, uint32_t wait_ms) {
    uint32_t idx = 0u;
    uint64_t gen = 0u;
    if (!msys_jp_decode_handle(h, &idx, &gen)) return 0u;

    msys_jp_lock(&g_jp_reg_lock);
    MsysJpPool *p = g_jp_reg[idx].pool;
    if (!p || g_jp_reg[idx].gen != gen || p->destroying || g_jp_tls_pool == p) {
        msys_jp_unlock(&g_jp_reg_lock);
        return 0u;
    }
    p->destroying = 1;
    g_jp_reg[idx].pool = NULL;
    while (p->pins > 0u) {
        msys_jp_cv_wait(&g_jp_reg_cv, &g_jp_reg_lock);
    }
    msys_jp_unlock(&g_jp_reg_lock);

    uint64_t start_ns = msys_monotonic_ns();
    uint64_t budget_ns = (uint64_t)wait_ms * 1000000ULL;

    msys_jp_lock(&p->lock);
    p->stopping = 1;
    for (uint32_t i = 0u; i < MSYS_JP_MAX_SLOTS; i++) {
        (void)msys_jp_purge_slot_locked(p, i);
    }
    p->trap_head = 0u;
    p->trap_tail = 0u;
    msys_jp_store_u32(&p->trap_count, 0u);
    msys_jp_cv_wake_all(&p->cv_work);

    while (p->live_workers > 0u && wait_ms > 0u) {
        uint64_t now_ns = msys_monotonic_ns();
        uint64_t elapsed = now_ns > start_ns ? (now_ns - start_ns) : 0u;
        if (elapsed >= budget_ns) break;
        uint64_t rem_ns = budget_ns - elapsed;
        uint32_t rem_ms = (uint32_t)((rem_ns + 999999ULL) / 1000000ULL);
        msys_jp_cv_wait_ms(&p->cv_exit, &p->lock, rem_ms);
    }

    uint8_t snap_state[MSYS_JP_MAX_THREADS];
    msys_jp_thread_t snap_th[MSYS_JP_MAX_THREADS];
    for (uint32_t i = 0u; i < MSYS_JP_MAX_THREADS; i++) {
        snap_state[i] = p->worker_state[i];
        snap_th[i] = p->workers[i];
        if (snap_state[i] == MSYS_JP_WORKER_EXITED) {
            p->worker_state[i] = MSYS_JP_WORKER_EMPTY;
        }
    }
    msys_jp_unlock(&p->lock);

    uint32_t detached = 0u;
    for (uint32_t i = 0u; i < MSYS_JP_MAX_THREADS; i++) {
        if (snap_state[i] == MSYS_JP_WORKER_EXITED) {
            msys_jp_join_handle(snap_th[i]);
        } else if (snap_state[i] == MSYS_JP_WORKER_ALIVE) {
            msys_jp_detach_handle(snap_th[i]);
            detached++;
        }
    }

    msys_jp_lock(&p->lock);
    p->refs--;
    int do_free = (p->refs == 0u);
    msys_jp_unlock(&p->lock);
    if (do_free) {
        msys_jp_free_pool_storage(p);
    }
    return detached;
}
