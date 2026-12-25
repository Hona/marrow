/* Minimal cross-platform C11 handle table, mutex, scratch buffer, 1024-slot
 * and bmod service vtable/trampoline backing for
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
#include <process.h>
static SRWLOCK g_mrt_lock = SRWLOCK_INIT;
#else
#include <dlfcn.h>
#include <pthread.h>
#include <sched.h>
#include <time.h>
static pthread_mutex_t g_mrt_lock = PTHREAD_MUTEX_INITIALIZER;
#endif

#define MRT_SLOT_COUNT 16u
#define MRT_SCRATCH_CAP 65536u
#define MRT_MOD_SLOTS 1024u
#define MRT_VTABLE_WORDS 25u // 25 * 8 = 200 bytes
#define MRT_SVC_COUNT 17u
#define MRT_SVC_CORE 0u
#define MRT_SVC_ASSETS 2u
#define MRT_SVC_NET 3u
#define MRT_SVC_AUDIO 13u
#define MRT_SVC_MIC 14u
#define MRT_BMOD_OP_JOB 8ULL
#define MRT_OP_CORE_JOB_STATE_TAKE 0x0026u
#define MRT_OP_CORE_JOB_STATE_PUT 0x0027u
#define MRT_OP_ASSETS_READ_ASSET 0x0201u
#define MRT_OP_ASSETS_LOCALIZE 0x0202u
#define MRT_OP_ASSETS_ASSET_EXISTS 0x0203u
#define MRT_OP_ASSETS_READ_ASSET_RANGE 0x0204u
#define MRT_SVC_ERR_DENIED (-1)
#define MRT_SLOT_FLAG_ACTIVE 1u
#define MRT_SLOT_FLAG_QUARANTINED 2u
#define MRT_SLOT_FLAG_HAS_JOBS 4u
#define MRT_SLOT_FLAG_GEN_PREVIEW 8u
#define MRT_SLOT_IDX_JOB_POOL 2u
#define MRT_SLOT_IDX_CACHE_STORE 8u

#if defined(_MSC_VER) && !defined(__clang__)
#define MRT_THREAD_LOCAL __declspec(thread)
#else
#define MRT_THREAD_LOCAL _Thread_local
#endif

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
static MRT_THREAD_LOCAL int32_t g_mrt_entered = 0;
static MRT_THREAD_LOCAL int32_t g_mrt_state_entered = 0;
static MRT_THREAD_LOCAL int32_t g_mrt_in_job_worker = 0;
static mrt_atomic_u64 g_mrt_job_purge_fn;
static mrt_atomic_u64 g_mrt_cache_drop_fn;

typedef int32_t (*mrt_blood_thread_enter_fn)(void);
typedef void (*mrt_blood_thread_leave_fn)(void);
static void mrt_resolve_self_sym(const char *name, void *dst, size_t dst_size);

/* Per-slot persistent background-job state handle and epoch table.
 * Guarded by g_mrt_job_state_lock (strict leaf mutex, level 7, below both
 * g_mrt_lock and job_pool.c's p->lock; NEVER acquires any other lock).
 * Sized by MRT_MOD_SLOTS and zero-initialized in BSS. */
typedef struct MrtJobStateSlot {
    uint64_t handle;
    uint64_t state_epoch;
    uint64_t svc_epoch;
    uint64_t owner_id;
    uint32_t dyn_gen;
    uint32_t held;
} MrtJobStateSlot;

#ifdef _WIN32
static SRWLOCK g_mrt_job_state_lock = SRWLOCK_INIT;
static void mrt_js_lock(void) { AcquireSRWLockExclusive(&g_mrt_job_state_lock); }
static void mrt_js_unlock(void) { ReleaseSRWLockExclusive(&g_mrt_job_state_lock); }
#else
static pthread_mutex_t g_mrt_job_state_lock = PTHREAD_MUTEX_INITIALIZER;
static void mrt_js_lock(void) { (void)pthread_mutex_lock(&g_mrt_job_state_lock); }
static void mrt_js_unlock(void) { (void)pthread_mutex_unlock(&g_mrt_job_state_lock); }
#endif

static MrtJobStateSlot g_mrt_job_state[MRT_MOD_SLOTS];
static uint64_t g_mrt_job_owner_seq = 0u;
static mrt_atomic_u32 g_mrt_job_draining;

static MRT_THREAD_LOCAL int32_t g_mrt_job_allow_svc = 0;
static MRT_THREAD_LOCAL uint32_t g_mrt_job_slot = UINT32_MAX;
static MRT_THREAD_LOCAL uint64_t g_mrt_job_state_epoch = 0u;
static MRT_THREAD_LOCAL uint64_t g_mrt_job_svc_epoch = 0u;
static MRT_THREAD_LOCAL uint64_t g_mrt_job_owner_id = 0u;
static MRT_THREAD_LOCAL int32_t g_mrt_jp_blood_entered = 0;
static MRT_THREAD_LOCAL int32_t g_mrt_jp_blood_failed = 0;
static MRT_THREAD_LOCAL mrt_blood_thread_leave_fn g_mrt_jp_blood_leave = NULL;

void mrt_set_job_worker_ctx(int32_t entering, uint32_t mod_slot, uint64_t op, uint32_t dyn_gen) {
    if (entering == 0) {
        if (g_mrt_job_slot < MRT_MOD_SLOTS && g_mrt_job_owner_id != 0u) {
            mrt_js_lock();
            MrtJobStateSlot *st = &g_mrt_job_state[g_mrt_job_slot];
            if (st->held != 0u
                && st->owner_id == g_mrt_job_owner_id
                && st->state_epoch == g_mrt_job_state_epoch
                && st->svc_epoch == g_mrt_job_svc_epoch) {
                /* Job returned or trapped while holding the lease: clear the
                 * handle and release the lease so later jobs never wedge. */
                st->handle = 0u;
                st->held = 0u;
                st->owner_id = 0u;
            }
            mrt_js_unlock();
        }
        g_mrt_job_allow_svc = 0;
        g_mrt_job_slot = UINT32_MAX;
        g_mrt_job_state_epoch = 0u;
        g_mrt_job_svc_epoch = 0u;
        g_mrt_job_owner_id = 0u;
        return;
    }
    g_mrt_job_allow_svc = 0;
    g_mrt_job_slot = UINT32_MAX;
    g_mrt_job_state_epoch = 0u;
    g_mrt_job_svc_epoch = 0u;
    g_mrt_job_owner_id = 0u;
    if (op != MRT_BMOD_OP_JOB || mod_slot >= MRT_MOD_SLOTS || mrt_load_u32_acq(&g_mrt_job_draining) != 0u) {
        return;
    }
    mrt_js_lock();
    MrtJobStateSlot *st = &g_mrt_job_state[mod_slot];
    if (st->dyn_gen == 0u || dyn_gen == 0u || st->dyn_gen == dyn_gen) {
        g_mrt_job_owner_seq++;
        if (g_mrt_job_owner_seq == 0u) g_mrt_job_owner_seq = 1u;
        g_mrt_job_owner_id = g_mrt_job_owner_seq;
        g_mrt_job_slot = mod_slot;
        g_mrt_job_state_epoch = st->state_epoch;
        g_mrt_job_svc_epoch = st->svc_epoch;
        g_mrt_job_allow_svc = 1;
    }
    mrt_js_unlock();
}

uint64_t mrt_job_worker_ctx_fn_addr(void) {
    void (*fn)(int32_t, uint32_t, uint64_t, uint32_t) = &mrt_set_job_worker_ctx;
    uintptr_t addr = 0u;
    memcpy(&addr, &fn, sizeof(addr));
    return (uint64_t)addr;
}

void mrt_set_in_job_worker(int32_t active) {
    if (active != 0) {
        g_mrt_in_job_worker = 1;
    } else {
        mrt_set_job_worker_ctx(0, UINT32_MAX, 0ULL, 0u);
        g_mrt_in_job_worker = 0;
    }
}

/* Worker-thread lifecycle hook passed to msys_jp_create. Attaches the raw OS
 * worker thread to the hosting Blood runtime so allowlisted mrt_svc_dispatch
 * callbacks (read-only Assets and Core.job_state_take/put) can execute safely. */
static void mrt_jp_worker_guard(int32_t active) {
    if (active != 0) {
        g_mrt_in_job_worker = 1;
        g_mrt_jp_blood_entered = 0;
        g_mrt_jp_blood_failed = 0;
        g_mrt_jp_blood_leave = NULL;
        mrt_blood_thread_enter_fn enter_fn = NULL;
        mrt_blood_thread_leave_fn leave_fn = NULL;
        mrt_resolve_self_sym("blood_thread_enter", &enter_fn, sizeof(enter_fn));
        mrt_resolve_self_sym("blood_thread_leave", &leave_fn, sizeof(leave_fn));
        if (enter_fn != NULL && leave_fn != NULL) {
            if (enter_fn() >= 0) {
                g_mrt_jp_blood_entered = 1;
                g_mrt_jp_blood_leave = leave_fn;
            } else {
                g_mrt_jp_blood_failed = 1;
            }
        }
    } else {
        mrt_set_job_worker_ctx(0, UINT32_MAX, 0ULL, 0u);
        g_mrt_in_job_worker = 0;
        if (g_mrt_jp_blood_entered != 0 && g_mrt_jp_blood_leave != NULL) {
            mrt_blood_thread_leave_fn leave_fn = g_mrt_jp_blood_leave;
            g_mrt_jp_blood_entered = 0;
            g_mrt_jp_blood_leave = NULL;
            leave_fn();
        }
        g_mrt_jp_blood_failed = 0;
    }
}

int32_t mrt_is_in_job_worker(void) {
    return g_mrt_in_job_worker;
}

uint64_t mrt_in_job_worker_setter_addr(void) {
    void (*fn)(int32_t) = &mrt_jp_worker_guard;
    uintptr_t addr = 0u;
    memcpy(&addr, &fn, sizeof(addr));
    return (uint64_t)addr;
}

void mrt_job_state_bind_gen(uint32_t slot, uint32_t dyn_gen) {
    if (slot >= MRT_MOD_SLOTS) return;
    mrt_js_lock();
    g_mrt_job_state[slot].dyn_gen = dyn_gen;
    mrt_js_unlock();
}

void mrt_job_state_set_draining(int32_t draining) {
    mrt_store_u32_rel(&g_mrt_job_draining, (draining != 0) ? 1u : 0u);
}

void mrt_job_state_clear_slot(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS) return;
    mrt_js_lock();
    MrtJobStateSlot *st = &g_mrt_job_state[slot];
    st->state_epoch++;
    st->handle = 0u;
    st->held = 0u;
    st->owner_id = 0u;
    mrt_js_unlock();
}

void mrt_job_state_clear_all(void) {
    mrt_js_lock();
    for (uint32_t i = 0u; i < MRT_MOD_SLOTS; i++) {
        MrtJobStateSlot *st = &g_mrt_job_state[i];
        st->state_epoch++;
        st->handle = 0u;
        st->held = 0u;
        st->owner_id = 0u;
    }
    mrt_js_unlock();
}

void mrt_job_state_invalidate_slot(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS) return;
    mrt_js_lock();
    MrtJobStateSlot *st = &g_mrt_job_state[slot];
    st->state_epoch++;
    st->svc_epoch++;
    st->handle = 0u;
    st->held = 0u;
    st->owner_id = 0u;
    mrt_js_unlock();
}

void mrt_job_state_invalidate_all(void) {
    mrt_js_lock();
    for (uint32_t i = 0u; i < MRT_MOD_SLOTS; i++) {
        MrtJobStateSlot *st = &g_mrt_job_state[i];
        st->state_epoch++;
        st->svc_epoch++;
        st->handle = 0u;
        st->held = 0u;
        st->owner_id = 0u;
        st->dyn_gen = 0u;
    }
    mrt_js_unlock();
}

uint64_t mrt_job_state_peek(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS) return 0u;
    mrt_js_lock();
    uint64_t h = g_mrt_job_state[slot].handle;
    mrt_js_unlock();
    return h;
}

int32_t mrt_job_worker_is_own_slot(uint32_t slot) {
    return (g_mrt_in_job_worker != 0
        && g_mrt_job_allow_svc != 0
        && g_mrt_jp_blood_failed == 0
        && slot < MRT_MOD_SLOTS
        && slot == g_mrt_job_slot) ? 1 : 0;
}

int32_t mrt_job_worker_is_current(uint32_t slot) {
    if (g_mrt_in_job_worker == 0
        || g_mrt_job_allow_svc == 0
        || g_mrt_jp_blood_failed != 0
        || slot >= MRT_MOD_SLOTS
        || slot != g_mrt_job_slot
        || mrt_load_u32_acq(&g_mrt_job_draining) != 0u) {
        return 0;
    }
    uint32_t flags = mrt_load_u32_acq(&g_mrt_slot_flags[slot]);
    if ((flags & MRT_SLOT_FLAG_ACTIVE) == 0u
        || (flags & MRT_SLOT_FLAG_QUARANTINED) != 0u
        || (flags & MRT_SLOT_FLAG_HAS_JOBS) == 0u) {
        return 0;
    }
    mrt_js_lock();
    int32_t ok = (g_mrt_job_state[slot].svc_epoch == g_mrt_job_svc_epoch) ? 1 : 0;
    mrt_js_unlock();
    return ok;
}

int32_t mrt_job_state_take(uint32_t slot, uint64_t *out_handle) {
    if (out_handle != NULL) *out_handle = 0u;
    if (out_handle == NULL
        || g_mrt_in_job_worker == 0
        || g_mrt_job_allow_svc == 0
        || g_mrt_jp_blood_failed != 0
        || slot >= MRT_MOD_SLOTS
        || slot != g_mrt_job_slot
        || g_mrt_job_owner_id == 0u
        || mrt_load_u32_acq(&g_mrt_job_draining) != 0u) {
        return 0;
    }
    uint32_t flags = mrt_load_u32_acq(&g_mrt_slot_flags[slot]);
    if ((flags & MRT_SLOT_FLAG_ACTIVE) == 0u
        || (flags & MRT_SLOT_FLAG_QUARANTINED) != 0u
        || (flags & MRT_SLOT_FLAG_HAS_JOBS) == 0u) {
        return 0;
    }
    mrt_js_lock();
    MrtJobStateSlot *st = &g_mrt_job_state[slot];
    if (st->svc_epoch != g_mrt_job_svc_epoch
        || st->state_epoch != g_mrt_job_state_epoch
        || st->held != 0u) {
        mrt_js_unlock();
        return 0;
    }
    st->held = 1u;
    st->owner_id = g_mrt_job_owner_id;
    *out_handle = st->handle;
    mrt_js_unlock();
    return 1;
}

int32_t mrt_job_state_put(uint32_t slot, uint64_t handle) {
    if (g_mrt_in_job_worker == 0
        || g_mrt_job_allow_svc == 0
        || g_mrt_jp_blood_failed != 0
        || slot >= MRT_MOD_SLOTS
        || slot != g_mrt_job_slot
        || g_mrt_job_owner_id == 0u
        || mrt_load_u32_acq(&g_mrt_job_draining) != 0u) {
        return 0;
    }
    uint32_t flags = mrt_load_u32_acq(&g_mrt_slot_flags[slot]);
    if ((flags & MRT_SLOT_FLAG_ACTIVE) == 0u
        || (flags & MRT_SLOT_FLAG_QUARANTINED) != 0u
        || (flags & MRT_SLOT_FLAG_HAS_JOBS) == 0u) {
        return 0;
    }
    mrt_js_lock();
    MrtJobStateSlot *st = &g_mrt_job_state[slot];
    if (st->svc_epoch != g_mrt_job_svc_epoch
        || st->state_epoch != g_mrt_job_state_epoch
        || st->held == 0u
        || st->owner_id != g_mrt_job_owner_id) {
        mrt_js_unlock();
        return 0;
    }
    st->handle = handle;
    st->held = 0u;
    st->owner_id = 0u;
    mrt_js_unlock();
    return 1;
}

static int32_t mrt_job_worker_svc_allowed(uint32_t svc_id, uint32_t mod_slot, uint32_t op) {
    if (g_mrt_job_allow_svc == 0
        || g_mrt_jp_blood_failed != 0
        || mod_slot >= MRT_MOD_SLOTS
        || mod_slot != g_mrt_job_slot) {
        return 0;
    }
    if (svc_id == MRT_SVC_CORE) {
        /* Allow job_state_take/put through even while draining so stale workers
         * receive .None/false cleanly and drop their std.hot box without trapping. */
        return (op == MRT_OP_CORE_JOB_STATE_TAKE
            || op == MRT_OP_CORE_JOB_STATE_PUT) ? 1 : 0;
    }
    if (svc_id == MRT_SVC_ASSETS && mrt_load_u32_acq(&g_mrt_job_draining) == 0u) {
        return (op == MRT_OP_ASSETS_READ_ASSET
            || op == MRT_OP_ASSETS_LOCALIZE
            || op == MRT_OP_ASSETS_ASSET_EXISTS
            || op == MRT_OP_ASSETS_READ_ASSET_RANGE) ? 1 : 0;
    }
    return 0;
}

void mrt_set_job_purge_fn(uint64_t fn_addr) {
    mrt_store_u64_rel(&g_mrt_job_purge_fn, fn_addr);
}

void mrt_job_purge_slot(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS) return;
    uint64_t h = mrt_load_u64_acq(&g_mrt_slots[MRT_SLOT_IDX_JOB_POOL]);
    uint64_t fn_raw = mrt_load_u64_acq(&g_mrt_job_purge_fn);
    if (h != 0u && fn_raw != 0u) {
        void (*fn)(uint64_t, uint32_t) = NULL;
        uintptr_t addr = (uintptr_t)fn_raw;
        memcpy(&fn, &addr, sizeof(fn));
        if (fn != NULL) fn(h, slot);
    }
    /* Invalidate after purging p->lock so any worker that already picked a job
     * sees the bumped svc_epoch/state_epoch and exits without blocking on g_mrt_lock. */
    mrt_job_state_invalidate_slot(slot);
}

void mrt_set_cache_drop_fn(uint64_t fn_addr) {
    mrt_store_u64_rel(&g_mrt_cache_drop_fn, fn_addr);
}

void mrt_cache_drop_slot(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS) return;
    uint64_t h = mrt_load_u64_acq(&g_mrt_slots[MRT_SLOT_IDX_CACHE_STORE]);
    uint64_t fn_raw = mrt_load_u64_acq(&g_mrt_cache_drop_fn);
    if (h == 0u || fn_raw == 0u) return;
    void (*fn)(uint64_t, uint32_t) = NULL;
    uintptr_t addr = (uintptr_t)fn_raw;
    memcpy(&fn, &addr, sizeof(fn));
    if (fn != NULL) fn(h, slot);
}

void mrt_cache_drop_all_slots(void) {
    uint64_t h = mrt_load_u64_acq(&g_mrt_slots[MRT_SLOT_IDX_CACHE_STORE]);
    uint64_t fn_raw = mrt_load_u64_acq(&g_mrt_cache_drop_fn);
    if (h == 0u || fn_raw == 0u) return;
    void (*fn)(uint64_t, uint32_t) = NULL;
    uintptr_t addr = (uintptr_t)fn_raw;
    memcpy(&fn, &addr, sizeof(fn));
    if (fn == NULL) return;
    for (uint32_t i = 0u; i < MRT_MOD_SLOTS; i++) {
        fn(h, i);
    }
}

/* Strict total lock order (never invert):
 *   1. g_mrt_domain_locks[0]    (client/render domain: hooks, resize, poll)
 *   2. g_mrt_domain_locks[1]    (server/worldgen domain: hooks)
 *   3. g_mrt_domain_locks[2]     (audio-tick domain: BMOD_OP_AUDIO_TICK timer)
 *   4. g_mrt_slot_locks[0..1023] (per-logical-slot hook lock for multi-domain mods;
 *                                at most one held per thread, acquired only while
 *                                g_mrt_lock is NOT held by this thread)
 *   5. g_mrt_lock               (short leaf state mutex guarding SLOT_CORE,
 *                                SLOT_BRIDGE, SLOT_UI, SLOT_RUNTIME_FLAGS,
 *                                SLOT_GL_AUX, SLOT_CACHE_STORE, chunk-ingest
 *                                drain, and mrt_svc_dispatch; NEVER held across
 *                                domain-dispatched bmod_entry calls)
 *   6. g_mrt_audio_ctl_lock     (leaf mutex guarding audio timer thread state;
 *                                NEVER held across join or any lock above)
 *   7. g_mrt_job_state_lock     (strict leaf mutex guarding per-slot persistent
 *                                on_job state handles and epochs; below both
 *                                g_mrt_lock and job_pool.c's p->lock; NEVER held
 *                                across any other lock or callback)
 *
 * Exclusive lifecycle callers (mrt_lock / mrt_try_enter) acquire 1 -> 2 -> 3 -> 5.
 * Because g_mrt_slot_locks[s] is only acquired while holding domain 0, 1, or 2,
 * holding all three domains excludes every in-flight slot lock automatically. */
#define MRT_DOMAIN_COUNT 3u
#define MRT_DOMAIN_AUDIO 2u
#define MRT_DOMAIN_NONE 255u

#ifdef _WIN32
static SRWLOCK g_mrt_domain_locks[MRT_DOMAIN_COUNT] = { SRWLOCK_INIT, SRWLOCK_INIT, SRWLOCK_INIT };
#define MRT_SLOT_MTX_4   SRWLOCK_INIT, SRWLOCK_INIT, SRWLOCK_INIT, SRWLOCK_INIT
#define MRT_SLOT_MTX_16  MRT_SLOT_MTX_4, MRT_SLOT_MTX_4, MRT_SLOT_MTX_4, MRT_SLOT_MTX_4
#define MRT_SLOT_MTX_64  MRT_SLOT_MTX_16, MRT_SLOT_MTX_16, MRT_SLOT_MTX_16, MRT_SLOT_MTX_16
#define MRT_SLOT_MTX_256 MRT_SLOT_MTX_64, MRT_SLOT_MTX_64, MRT_SLOT_MTX_64, MRT_SLOT_MTX_64
_Static_assert(MRT_MOD_SLOTS == 1024u, "g_mrt_slot_locks initializer expects 1024 slots");
static SRWLOCK g_mrt_slot_locks[MRT_MOD_SLOTS] = {
    MRT_SLOT_MTX_256, MRT_SLOT_MTX_256, MRT_SLOT_MTX_256, MRT_SLOT_MTX_256
};
#undef MRT_SLOT_MTX_256
#undef MRT_SLOT_MTX_64
#undef MRT_SLOT_MTX_16
#undef MRT_SLOT_MTX_4
static void mrt_raw_lock(SRWLOCK *lk) { AcquireSRWLockExclusive(lk); }
static int32_t mrt_raw_trylock(SRWLOCK *lk) { return TryAcquireSRWLockExclusive(lk) ? 1 : 0; }
static void mrt_raw_unlock(SRWLOCK *lk) { ReleaseSRWLockExclusive(lk); }
static void mrt_raw_pause(uint32_t iter) {
    if (iter < 32u) { SwitchToThread(); } else { Sleep(1); }
}
#else
static pthread_mutex_t g_mrt_domain_locks[MRT_DOMAIN_COUNT] = {
    PTHREAD_MUTEX_INITIALIZER,
    PTHREAD_MUTEX_INITIALIZER,
    PTHREAD_MUTEX_INITIALIZER
};
#define MRT_SLOT_MTX_4   PTHREAD_MUTEX_INITIALIZER, PTHREAD_MUTEX_INITIALIZER, \
                         PTHREAD_MUTEX_INITIALIZER, PTHREAD_MUTEX_INITIALIZER
#define MRT_SLOT_MTX_16  MRT_SLOT_MTX_4, MRT_SLOT_MTX_4, MRT_SLOT_MTX_4, MRT_SLOT_MTX_4
#define MRT_SLOT_MTX_64  MRT_SLOT_MTX_16, MRT_SLOT_MTX_16, MRT_SLOT_MTX_16, MRT_SLOT_MTX_16
#define MRT_SLOT_MTX_256 MRT_SLOT_MTX_64, MRT_SLOT_MTX_64, MRT_SLOT_MTX_64, MRT_SLOT_MTX_64
_Static_assert(MRT_MOD_SLOTS == 1024u, "g_mrt_slot_locks initializer expects 1024 slots");
static pthread_mutex_t g_mrt_slot_locks[MRT_MOD_SLOTS] = {
    MRT_SLOT_MTX_256, MRT_SLOT_MTX_256, MRT_SLOT_MTX_256, MRT_SLOT_MTX_256
};
#undef MRT_SLOT_MTX_256
#undef MRT_SLOT_MTX_64
#undef MRT_SLOT_MTX_16
#undef MRT_SLOT_MTX_4
static void mrt_raw_lock(pthread_mutex_t *lk) { (void)pthread_mutex_lock(lk); }
static int32_t mrt_raw_trylock(pthread_mutex_t *lk) { return pthread_mutex_trylock(lk) == 0 ? 1 : 0; }
static void mrt_raw_unlock(pthread_mutex_t *lk) { (void)pthread_mutex_unlock(lk); }
static void mrt_raw_pause(uint32_t iter) {
    if (iter < 32u) {
        (void)sched_yield();
    } else {
        struct timespec ts;
        ts.tv_sec = 0;
        ts.tv_nsec = 1000000L;
        (void)nanosleep(&ts, NULL);
    }
}
#endif

static MRT_THREAD_LOCAL int32_t g_mrt_domain_entered[MRT_DOMAIN_COUNT] = { 0, 0, 0 };
static MRT_THREAD_LOCAL uint32_t g_mrt_active_domain = MRT_DOMAIN_NONE;
#define MRT_IPC_MAX_DEPTH 4u
static MRT_THREAD_LOCAL int32_t g_mrt_slot_lock_held = 0;
static MRT_THREAD_LOCAL uint32_t g_mrt_slot_lock_idx = MRT_MOD_SLOTS;
static MRT_THREAD_LOCAL uint32_t g_mrt_ipc_depth = 0u;
static MRT_THREAD_LOCAL uint32_t g_mrt_ipc_root = MRT_MOD_SLOTS;
static MRT_THREAD_LOCAL uint32_t g_mrt_ipc_stack[MRT_IPC_MAX_DEPTH];
static MRT_THREAD_LOCAL uint32_t g_mrt_ipc_lock_count = 0u;
static MRT_THREAD_LOCAL uint32_t g_mrt_ipc_locks[MRT_IPC_MAX_DEPTH];
static mrt_atomic_u32 g_mrt_domain_waiting_slot[MRT_DOMAIN_COUNT] = { MRT_MOD_SLOTS, MRT_MOD_SLOTS, MRT_MOD_SLOTS };
static mrt_atomic_u32 g_mrt_mounted_domain;

static int mrt_thread_holds_slot_lock(uint32_t slot) {
    if (g_mrt_slot_lock_held != 0 && g_mrt_slot_lock_idx == slot) return 1;
    for (uint32_t i = 0u; i < g_mrt_ipc_lock_count; i++) {
        if (g_mrt_ipc_locks[i] == slot) return 1;
    }
    return 0;
}

static int32_t mrt_any_guard_held(void) {
    return (g_mrt_entered != 0
        || g_mrt_state_entered != 0
        || g_mrt_domain_entered[0] != 0
        || g_mrt_domain_entered[1] != 0
        || g_mrt_domain_entered[2] != 0
        || g_mrt_slot_lock_held != 0
        || g_mrt_ipc_lock_count != 0u) ? 1 : 0;
}

void mrt_lock(void) {
    mrt_raw_lock(&g_mrt_domain_locks[0]);
    g_mrt_domain_entered[0] = 1;
    mrt_raw_lock(&g_mrt_domain_locks[1]);
    g_mrt_domain_entered[1] = 1;
    mrt_raw_lock(&g_mrt_domain_locks[2]);
    g_mrt_domain_entered[2] = 1;
    mrt_raw_lock(&g_mrt_lock);
    g_mrt_state_entered = 1;
    g_mrt_entered = 1;
    g_mrt_active_domain = MRT_DOMAIN_NONE;
}

void mrt_unlock(void) {
    g_mrt_entered = 0;
    g_mrt_active_domain = MRT_DOMAIN_NONE;
    g_mrt_state_entered = 0;
    mrt_raw_unlock(&g_mrt_lock);
    g_mrt_domain_entered[2] = 0;
    mrt_raw_unlock(&g_mrt_domain_locks[2]);
    g_mrt_domain_entered[1] = 0;
    mrt_raw_unlock(&g_mrt_domain_locks[1]);
    g_mrt_domain_entered[0] = 0;
    mrt_raw_unlock(&g_mrt_domain_locks[0]);
}

/* Fails fast with 0 on same-thread re-entry (including from either domain lock
 * or the leaf state lock) without deadlocking. Returns 1 after acquiring
 * domain 0 -> domain 1 -> g_mrt_lock in strict total order. */
int32_t mrt_try_enter(void) {
    if (mrt_any_guard_held() != 0) {
        return 0;
    }
    mrt_lock();
    return 1;
}

/* Releases the exclusive runtime locks and clears the per-thread entry guard. */
void mrt_leave(void) {
    if (g_mrt_entered == 0) {
        return;
    }
    mrt_unlock();
}

/* Returns 1 when the current thread holds the exclusive runtime entry guard. */
int32_t mrt_is_entered(void) {
    return g_mrt_entered;
}

/* Acquires one per-side domain lock (0 = client, 1 = server). Fails fast with 0
 * on invalid domain or any same-thread runtime re-entry (including cross-domain
 * re-entry, which would otherwise invert domain 0 -> domain 1). */
int32_t mrt_domain_try_enter(uint32_t domain) {
    if (domain >= MRT_DOMAIN_COUNT || mrt_any_guard_held() != 0) {
        return 0;
    }
    mrt_raw_lock(&g_mrt_domain_locks[domain]);
    g_mrt_domain_entered[domain] = 1;
    g_mrt_active_domain = domain;
    return 1;
}

/* Non-blocking variant of mrt_domain_try_enter (0 = client, 1 = server, 2 = audio).
 * Returns 1 when acquired, or 0 immediately on invalid domain, re-entry, or contention. */
int32_t mrt_domain_try_enter_nonblock(uint32_t domain) {
    if (domain >= MRT_DOMAIN_COUNT || mrt_any_guard_held() != 0) {
        return 0;
    }
    if (mrt_raw_trylock(&g_mrt_domain_locks[domain]) == 0) {
        return 0;
    }
    g_mrt_domain_entered[domain] = 1;
    g_mrt_active_domain = domain;
    return 1;
}

void mrt_domain_leave(uint32_t domain) {
    if (domain >= MRT_DOMAIN_COUNT || g_mrt_entered != 0 || g_mrt_domain_entered[domain] == 0) {
        return;
    }
    g_mrt_domain_entered[domain] = 0;
    if (g_mrt_active_domain == domain) {
        g_mrt_active_domain = MRT_DOMAIN_NONE;
    }
    mrt_raw_unlock(&g_mrt_domain_locks[domain]);
}

int32_t mrt_domain_is_entered(uint32_t domain) {
    if (domain >= MRT_DOMAIN_COUNT) {
        return 0;
    }
    return g_mrt_domain_entered[domain];
}

/* Upgrades a client-domain holder (domain 0) to also hold domains 1 and 2 for rare
 * exclusive agent reload/config-reload operations. Caller must NOT hold
 * g_mrt_lock or any slot lock (preserves domain 0 -> domain 1 -> domain 2 order). */
int32_t mrt_domain_upgrade_server(void) {
    if (g_mrt_entered != 0
        || g_mrt_domain_entered[0] == 0
        || g_mrt_domain_entered[1] != 0
        || g_mrt_domain_entered[2] != 0
        || g_mrt_active_domain != 0u
        || g_mrt_state_entered != 0
        || g_mrt_slot_lock_held != 0) {
        return 0;
    }
    mrt_raw_lock(&g_mrt_domain_locks[1]);
    g_mrt_domain_entered[1] = 1;
    mrt_raw_lock(&g_mrt_domain_locks[2]);
    g_mrt_domain_entered[2] = 1;
    return 1;
}

/* Releases domains 2 and 1 after a prior mrt_domain_upgrade_server on the client thread. */
void mrt_domain_downgrade_server(void) {
    if (g_mrt_entered != 0 || g_mrt_domain_entered[1] == 0 || g_mrt_active_domain != 0u) {
        return;
    }
    if (g_mrt_domain_entered[2] != 0) {
        g_mrt_domain_entered[2] = 0;
        mrt_raw_unlock(&g_mrt_domain_locks[2]);
    }
    g_mrt_domain_entered[1] = 0;
    mrt_raw_unlock(&g_mrt_domain_locks[1]);
}

/* Returns the calling thread's active dispatch domain (0 client, 1 server, 255 none). */
uint32_t mrt_active_domain(void) {
    return g_mrt_active_domain;
}

/* Acquires the short leaf state lock (g_mrt_lock). No-op if already held by this thread. */
void mrt_state_lock(void) {
    if (g_mrt_state_entered != 0) {
        return;
    }
    mrt_raw_lock(&g_mrt_lock);
    g_mrt_state_entered = 1;
}

/* Releases the short leaf state lock when held outside an exclusive mrt_try_enter. */
void mrt_state_unlock(void) {
    if (g_mrt_state_entered == 0 || g_mrt_entered != 0) {
        return;
    }
    g_mrt_state_entered = 0;
    mrt_raw_unlock(&g_mrt_lock);
}

/* Acquires g_mrt_lock only when not already held by this thread (for mrt_svc_dispatch).
 * Returns 1 when newly acquired (caller must call mrt_state_unlock), or 0 when already held. */
int32_t mrt_state_lock_if_needed(void) {
    if (g_mrt_state_entered != 0) {
        return 0;
    }
    mrt_raw_lock(&g_mrt_lock);
    g_mrt_state_entered = 1;
    return 1;
}

/* Acquires g_mrt_lock on behalf of an active BMOD_OP_JOB worker without ever
 * deadlocking or stalling against rt_reload_mod / rt_shutdown (which hold
 * g_mrt_lock while draining job_refs after bumping svc_epoch or setting
 * g_mrt_job_draining). Returns 1 when newly acquired (caller must call
 * mrt_state_unlock), 0 when already held on this thread, or -1 when the job
 * context is stale, cancelled/purged, or shutting down. */
int32_t mrt_state_lock_for_job(uint32_t slot) {
    if (mrt_job_worker_is_current(slot) == 0) {
        return -1;
    }
    if (g_mrt_state_entered != 0) {
        return 0;
    }
    uint32_t spins = 0u;
    for (;;) {
        if (mrt_job_worker_is_current(slot) == 0) {
            return -1;
        }
        if (mrt_raw_trylock(&g_mrt_lock) != 0) {
            g_mrt_state_entered = 1;
            if (mrt_job_worker_is_current(slot) == 0) {
                g_mrt_state_entered = 0;
                mrt_raw_unlock(&g_mrt_lock);
                return -1;
            }
            return 1;
        }
#ifdef _WIN32
        if (spins < 8u) {
            (void)SwitchToThread();
        } else {
            Sleep(1u);
        }
#else
        struct timespec ts;
        ts.tv_sec = 0;
        ts.tv_nsec = (spins < 8u) ? 50000L : 500000L;
        (void)nanosleep(&ts, NULL);
#endif
        if (spins < 1000u) spins++;
    }
}

/* Top-level leaf entry for rt_query / rt_set_config: fails fast with 0 on any
 * same-thread runtime re-entry, else acquires only g_mrt_lock without waiting
 * on an in-flight bmod_entry in either domain. */
int32_t mrt_state_try_enter(void) {
    if (mrt_any_guard_held() != 0) {
        return 0;
    }
    mrt_raw_lock(&g_mrt_lock);
    g_mrt_state_entered = 1;
    return 1;
}

/* Acquires the per-logical-slot hook mutex for a dual-domain mod slot.
 * Caller must NOT hold g_mrt_lock or another slot lock. Returns 1 when locked. */
int32_t mrt_slot_lock(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS || g_mrt_state_entered != 0 || g_mrt_slot_lock_held != 0) {
        return 0;
    }
    uint32_t dom = g_mrt_active_domain;
    if (dom < MRT_DOMAIN_COUNT) {
        mrt_store_u32_rel(&g_mrt_domain_waiting_slot[dom], slot);
    }
    mrt_raw_lock(&g_mrt_slot_locks[slot]);
    if (dom < MRT_DOMAIN_COUNT) {
        mrt_store_u32_rel(&g_mrt_domain_waiting_slot[dom], MRT_MOD_SLOTS);
    }
    g_mrt_slot_lock_held = 1;
    g_mrt_slot_lock_idx = slot;
    return 1;
}

/* Releases the per-logical-slot hook mutex acquired by mrt_slot_lock. */
void mrt_slot_unlock(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS || g_mrt_slot_lock_held == 0 || g_mrt_slot_lock_idx != slot) {
        return;
    }
    g_mrt_slot_lock_held = 0;
    g_mrt_slot_lock_idx = MRT_MOD_SLOTS;
    mrt_raw_unlock(&g_mrt_slot_locks[slot]);
}

/* Per-thread synchronous cross-mod IPC call-stack guard (depth <= 4, cycle-free). */
int32_t mrt_ipc_push(uint32_t caller_slot, uint32_t target_slot) {
    if (caller_slot >= MRT_MOD_SLOTS || target_slot >= MRT_MOD_SLOTS || caller_slot == target_slot) {
        return 0;
    }
    if (g_mrt_ipc_depth >= MRT_IPC_MAX_DEPTH) {
        return 0;
    }
    if (g_mrt_ipc_depth > 0u) {
        if (g_mrt_ipc_root == target_slot) return 0;
        for (uint32_t i = 0u; i < g_mrt_ipc_depth; i++) {
            if (g_mrt_ipc_stack[i] == target_slot) return 0;
        }
    } else {
        g_mrt_ipc_root = caller_slot;
    }
    g_mrt_ipc_stack[g_mrt_ipc_depth++] = target_slot;
    return 1;
}

void mrt_ipc_pop(uint32_t target_slot) {
    if (g_mrt_ipc_depth == 0u) return;
    if (g_mrt_ipc_stack[g_mrt_ipc_depth - 1u] != target_slot) return;
    g_mrt_ipc_depth--;
    if (g_mrt_ipc_depth == 0u) {
        g_mrt_ipc_root = MRT_MOD_SLOTS;
    }
}

int32_t mrt_ipc_contains(uint32_t slot) {
    if (g_mrt_ipc_depth == 0u || slot >= MRT_MOD_SLOTS) return 0;
    if (g_mrt_ipc_root == slot) return 1;
    for (uint32_t i = 0u; i < g_mrt_ipc_depth; i++) {
        if (g_mrt_ipc_stack[i] == slot) return 1;
    }
    return 0;
}

uint32_t mrt_ipc_depth(void) {
    return g_mrt_ipc_depth;
}

/* Deadlock-free nested per-slot lock for cross-mod IPC while g_mrt_lock is free.
 * Detects cross-domain AB-BA wait cycles immediately and bounds contention. */
int32_t mrt_slot_lock_ipc(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS || g_mrt_state_entered != 0 || g_mrt_ipc_lock_count >= MRT_IPC_MAX_DEPTH) {
        return 0;
    }
    if (mrt_thread_holds_slot_lock(slot)) {
        return 0;
    }
    if (mrt_raw_trylock(&g_mrt_slot_locks[slot])) {
        g_mrt_ipc_locks[g_mrt_ipc_lock_count++] = slot;
        return 1;
    }
    uint32_t dom = g_mrt_active_domain;
    if (dom < MRT_DOMAIN_COUNT) {
        mrt_store_u32_rel(&g_mrt_domain_waiting_slot[dom], slot);
    }
    int32_t ok = 0;
    for (uint32_t iter = 0u; iter < 80u; iter++) {
        if (dom < MRT_DOMAIN_COUNT) {
            int cycle = 0;
            for (uint32_t od = 0u; od < MRT_DOMAIN_COUNT; od++) {
                if (od == dom) continue;
                uint32_t other_wait = mrt_load_u32_acq(&g_mrt_domain_waiting_slot[od]);
                if (other_wait < MRT_MOD_SLOTS && mrt_thread_holds_slot_lock(other_wait)) {
                    cycle = 1;
                    break;
                }
            }
            if (cycle) break;
        }
        mrt_raw_pause(iter);
        if (mrt_raw_trylock(&g_mrt_slot_locks[slot])) {
            g_mrt_ipc_locks[g_mrt_ipc_lock_count++] = slot;
            ok = 1;
            break;
        }
    }
    if (dom < MRT_DOMAIN_COUNT) {
        mrt_store_u32_rel(&g_mrt_domain_waiting_slot[dom], MRT_MOD_SLOTS);
    }
    return ok;
}

void mrt_slot_unlock_ipc(uint32_t slot) {
    if (slot >= MRT_MOD_SLOTS || g_mrt_ipc_lock_count == 0u) return;
    if (g_mrt_ipc_locks[g_mrt_ipc_lock_count - 1u] != slot) return;
    g_mrt_ipc_lock_count--;
    mrt_raw_unlock(&g_mrt_slot_locks[slot]);
}

/* Tracks which domain's per-call context is currently mounted in HostBridge
 * (written only under g_mrt_lock) so mrt_svc_dispatch skips redundant box_take. */
uint32_t mrt_mounted_domain_get(void) {
    return mrt_load_u32_acq(&g_mrt_mounted_domain);
}

void mrt_mounted_domain_set(uint32_t domain) {
    mrt_store_u32_rel(&g_mrt_mounted_domain, domain);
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
 * 1024-slot vtable backing & lock-free capability double-check state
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
    mrt_job_state_invalidate_all();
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

static void mrt_resolve_self_sym(const char *name, void *dst, size_t dst_size) {
    if (name == NULL || dst == NULL || dst_size == 0u) return;
    memset(dst, 0, dst_size);
#ifdef _WIN32
    HMODULE hm = NULL;
    if (GetModuleHandleExA(
        GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
        (LPCSTR)(uintptr_t)&mrt_resolve_self_sym,
        &hm
    ) && hm != NULL) {
        FARPROC fp = GetProcAddress(hm, name);
        if (fp != NULL && dst_size == sizeof(fp)) {
            memcpy(dst, &fp, sizeof(fp));
        }
    }
#else
    void *sym = NULL;
    Dl_info info;
    if (dladdr((const void *)(uintptr_t)&mrt_resolve_self_sym, &info) != 0 && info.dli_fname != NULL) {
        void *self = dlopen(info.dli_fname, RTLD_LAZY | RTLD_NOLOAD);
        if (self != NULL) {
            sym = dlsym(self, name);
            (void)dlclose(self);
        }
    }
    if (sym == NULL) {
        sym = dlsym(RTLD_DEFAULT, name);
    }
    if (sym != NULL && dst_size == sizeof(sym)) {
        memcpy(dst, &sym, sizeof(sym));
    }
#endif
}

static mrt_atomic_u64 g_mrt_svc_dispatch;

void mrt_set_svc_dispatch_fn(uint64_t fn_addr) {
    mrt_store_u64_rel(&g_mrt_svc_dispatch, fn_addr);
}

static mrt_svc_dispatch_fn mrt_resolve_svc_dispatch(void) {
    uint64_t cached = mrt_load_u64_acq(&g_mrt_svc_dispatch);
    if (cached != 0u) {
        uintptr_t addr = (uintptr_t)cached;
        mrt_svc_dispatch_fn fn = NULL;
        memcpy(&fn, &addr, sizeof(fn));
        return fn;
    }
    mrt_svc_dispatch_fn resolved = NULL;
    mrt_resolve_self_sym("mrt_svc_dispatch", &resolved, sizeof(resolved));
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
    if (g_mrt_in_job_worker != 0 && mrt_job_worker_svc_allowed(svc_id, mod_slot, op) == 0) {
        return MRT_SVC_ERR_DENIED;
    }
    if (g_mrt_active_domain == MRT_DOMAIN_AUDIO
        && svc_id != MRT_SVC_CORE
        && svc_id != MRT_SVC_NET
        && svc_id != MRT_SVC_AUDIO
        && svc_id != MRT_SVC_MIC) {
        return MRT_SVC_ERR_DENIED;
    }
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
MRT_DEFINE_SVC_TRAMP(13)
MRT_DEFINE_SVC_TRAMP(14)
MRT_DEFINE_SVC_TRAMP(15)
MRT_DEFINE_SVC_TRAMP(16)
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
    mrt_svc_tramp_13,
    mrt_svc_tramp_14,
    mrt_svc_tramp_15,
    mrt_svc_tramp_16,
};

uint64_t mrt_svc_trampoline_addr(uint32_t svc_id) {
    if (svc_id >= MRT_SVC_COUNT) return 0u;
    uintptr_t addr = 0u;
    mrt_svc_call_fn fn = g_mrt_svc_tramps[svc_id];
    memcpy(&addr, &fn, sizeof(addr));
    return (uint64_t)addr;
}

/* -------------------------------------------------------------------------
 * Dedicated steady client-side audio-tick timer thread (BMOD_OP_AUDIO_TICK)
 *
 * Zero-tax: spawned only when mrt_audio_thread_set_desired(1, ms) is followed
 * by mrt_audio_thread_reconcile() (i.e. at least one active, enabled,
 * non-quarantined .AudioTick mod on a connected client).
 *
 * Lock order: g_mrt_audio_ctl_lock is a strict leaf (level 6, below g_mrt_lock)
 * and is NEVER held across thread join, domain locks, slot locks, g_mrt_lock,
 * or the Blood step callback. The timer thread acquires domain 2 exclusively
 * via mrt_domain_try_enter_nonblock(MRT_DOMAIN_AUDIO), so callers holding
 * domain 2 (rt_shutdown, rt_reload_mod) or holding neither g_mrt_lock nor any
 * slot lock can join a stopping timer thread without deadlock.
 * ------------------------------------------------------------------------- */

#define MRT_AUDIO_TICK_DEFAULT_MS 20u
#define MRT_AUDIO_TICK_MIN_MS 10u
#define MRT_AUDIO_TICK_MAX_MS 20u
#define MRT_AUDIO_THREAD_STACK_BYTES (4u * 1024u * 1024u)
#define MRT_NS_PER_MS 1000000ULL
#define MRT_NS_PER_SEC 1000000000ULL

#if defined(_WIN32) && !defined(CREATE_WAITABLE_TIMER_HIGH_RESOLUTION)
#define CREATE_WAITABLE_TIMER_HIGH_RESOLUTION 0x00000002u
#endif

typedef int32_t (*mrt_audio_tick_fn)(uint32_t dt_ms);

typedef struct MrtAudioThread {
    mrt_atomic_u32 stop;
    int32_t exited;
    mrt_audio_tick_fn step_fn;
#ifdef _WIN32
    HANDLE thread;
    HANDLE wake_event;
    HANDLE timer;
#else
    pthread_t thread;
    pthread_cond_t cv;
    int32_t cv_init;
#endif
} MrtAudioThread;

#ifdef _WIN32
static SRWLOCK g_mrt_audio_ctl_lock = SRWLOCK_INIT;
static CONDITION_VARIABLE g_mrt_audio_join_cv = CONDITION_VARIABLE_INIT;
#else
static pthread_mutex_t g_mrt_audio_ctl_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_mrt_audio_join_cv = PTHREAD_COND_INITIALIZER;
#endif

static MrtAudioThread *g_mrt_at_cur = NULL;
static int32_t g_mrt_at_joining = 0;
static uint32_t g_mrt_at_want_run = 0u;
static uint32_t g_mrt_at_interval_ms = MRT_AUDIO_TICK_DEFAULT_MS;
static mrt_atomic_u32 g_mrt_at_dirty;
static mrt_atomic_u32 g_mrt_at_spawn_count;
static mrt_atomic_u64 g_mrt_audio_tick_fn;
static MRT_THREAD_LOCAL MrtAudioThread *g_mrt_at_self = NULL;

static uint32_t mrt_at_clamp_ms(uint32_t ms) {
    if (ms == 0u) return MRT_AUDIO_TICK_DEFAULT_MS;
    if (ms < MRT_AUDIO_TICK_MIN_MS) return MRT_AUDIO_TICK_MIN_MS;
    if (ms > MRT_AUDIO_TICK_MAX_MS) return MRT_AUDIO_TICK_MAX_MS;
    return ms;
}

static uint64_t mrt_at_mono_ns(void) {
#ifdef _WIN32
    static mrt_atomic_u64 s_freq;
    uint64_t freq = mrt_load_u64_acq(&s_freq);
    if (freq == 0u) {
        LARGE_INTEGER f;
        if (!QueryPerformanceFrequency(&f) || f.QuadPart <= 0) {
            return (uint64_t)GetTickCount64() * MRT_NS_PER_MS;
        }
        freq = (uint64_t)f.QuadPart;
        mrt_store_u64_rel(&s_freq, freq);
    }
    LARGE_INTEGER c;
    if (!QueryPerformanceCounter(&c) || c.QuadPart <= 0) {
        return 0u;
    }
    uint64_t ticks = (uint64_t)c.QuadPart;
    uint64_t sec = ticks / freq;
    uint64_t rem = ticks % freq;
    return sec * MRT_NS_PER_SEC + (rem * MRT_NS_PER_SEC) / freq;
#else
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        return 0u;
    }
    return (uint64_t)ts.tv_sec * MRT_NS_PER_SEC + (uint64_t)ts.tv_nsec;
#endif
}

static void mrt_at_signal_locked(MrtAudioThread *t) {
    if (t == NULL) return;
#ifdef _WIN32
    if (t->wake_event != NULL) {
        (void)SetEvent(t->wake_event);
    }
#else
    if (t->cv_init != 0) {
        (void)pthread_cond_signal(&t->cv);
    }
#endif
}

/* Waits up to wait_ns nanoseconds, waking promptly on stop or interval change.
 * Caller must NOT hold g_mrt_audio_ctl_lock. */
static void mrt_at_wait_ns(MrtAudioThread *self, uint64_t wait_ns) {
    if (wait_ns == 0u || mrt_load_u32_acq(&self->stop) != 0u) {
        return;
    }
#ifdef _WIN32
    if (self->timer != NULL && self->wake_event != NULL) {
        uint64_t units100 = (wait_ns + 99ULL) / 100ULL;
        if (units100 == 0ULL) units100 = 1ULL;
        if (units100 > 10000000ULL) units100 = 10000000ULL; /* cap 1 s */
        LARGE_INTEGER due;
        due.QuadPart = -(LONGLONG)units100;
        if (SetWaitableTimer(self->timer, &due, 0, NULL, NULL, FALSE)) {
            HANDLE handles[2];
            handles[0] = self->wake_event;
            handles[1] = self->timer;
            (void)WaitForMultipleObjects(2u, handles, FALSE, 1000u);
            return;
        }
    }
    DWORD ms = (DWORD)((wait_ns + MRT_NS_PER_MS - 1ULL) / MRT_NS_PER_MS);
    if (ms == 0u) ms = 1u;
    if (ms > 1000u) ms = 1000u;
    if (self->wake_event != NULL) {
        (void)WaitForSingleObject(self->wake_event, ms);
    } else {
        Sleep(ms);
    }
#else
    if (wait_ns > MRT_NS_PER_SEC) wait_ns = MRT_NS_PER_SEC;
    mrt_raw_lock(&g_mrt_audio_ctl_lock);
    if (mrt_load_u32_acq(&self->stop) == 0u && self->cv_init != 0) {
#if defined(__APPLE__)
        struct timespec rel;
        rel.tv_sec = (time_t)(wait_ns / MRT_NS_PER_SEC);
        rel.tv_nsec = (long)(wait_ns % MRT_NS_PER_SEC);
        (void)pthread_cond_timedwait_relative_np(&self->cv, &g_mrt_audio_ctl_lock, &rel);
#else
        struct timespec abs_ts;
        if (clock_gettime(CLOCK_MONOTONIC, &abs_ts) == 0) {
            uint64_t nsec = (uint64_t)abs_ts.tv_nsec + (wait_ns % MRT_NS_PER_SEC);
            abs_ts.tv_sec += (time_t)(wait_ns / MRT_NS_PER_SEC + nsec / MRT_NS_PER_SEC);
            abs_ts.tv_nsec = (long)(nsec % MRT_NS_PER_SEC);
            (void)pthread_cond_timedwait(&self->cv, &g_mrt_audio_ctl_lock, &abs_ts);
        }
#endif
    }
    mrt_raw_unlock(&g_mrt_audio_ctl_lock);
#endif
}

static void mrt_at_destroy_sync(MrtAudioThread *t) {
    if (t == NULL) return;
#ifdef _WIN32
    if (t->timer != NULL) {
        (void)CloseHandle(t->timer);
        t->timer = NULL;
    }
    if (t->wake_event != NULL) {
        (void)CloseHandle(t->wake_event);
        t->wake_event = NULL;
    }
#else
    if (t->cv_init != 0) {
        (void)pthread_cond_destroy(&t->cv);
        t->cv_init = 0;
    }
#endif
}

static void mrt_at_run(MrtAudioThread *self) {
    g_mrt_at_self = self;
    mrt_blood_thread_enter_fn enter_fn = NULL;
    mrt_blood_thread_leave_fn leave_fn = NULL;
    mrt_resolve_self_sym("blood_thread_enter", &enter_fn, sizeof(enter_fn));
    mrt_resolve_self_sym("blood_thread_leave", &leave_fn, sizeof(leave_fn));
    int32_t did_enter = 0;
    if (enter_fn != NULL && leave_fn != NULL) {
        if (enter_fn() >= 0) {
            did_enter = 1;
        }
    }

    mrt_raw_lock(&g_mrt_audio_ctl_lock);
    uint32_t interval_ms = g_mrt_at_interval_ms;
    mrt_raw_unlock(&g_mrt_audio_ctl_lock);

    uint64_t last_tick_ns = mrt_at_mono_ns();
    uint64_t next_due_ns = last_tick_ns + (uint64_t)interval_ms * MRT_NS_PER_MS;

    if (enter_fn == NULL || leave_fn == NULL || did_enter != 0) {
        for (;;) {
            if (mrt_load_u32_acq(&self->stop) != 0u) {
                break;
            }
            mrt_raw_lock(&g_mrt_audio_ctl_lock);
            uint32_t cur_ms = g_mrt_at_interval_ms;
            uint32_t want = g_mrt_at_want_run;
            if (mrt_load_u32_acq(&self->stop) != 0u || want == 0u) {
                self->exited = 1;
                mrt_store_u32_rel(&g_mrt_at_dirty, 1u);
                mrt_raw_unlock(&g_mrt_audio_ctl_lock);
                break;
            }
            mrt_raw_unlock(&g_mrt_audio_ctl_lock);

            if (cur_ms != interval_ms) {
                interval_ms = cur_ms;
                uint64_t cand = last_tick_ns + (uint64_t)interval_ms * MRT_NS_PER_MS;
                if (cand < next_due_ns) {
                    next_due_ns = cand;
                }
            }

            uint64_t now_ns = mrt_at_mono_ns();
            if (now_ns < next_due_ns) {
                mrt_at_wait_ns(self, next_due_ns - now_ns);
                continue;
            }

            uint64_t elapsed_ns = (now_ns > last_tick_ns) ? (now_ns - last_tick_ns) : 0ULL;
            uint64_t dt_u64 = (elapsed_ns + (MRT_NS_PER_MS / 2ULL)) / MRT_NS_PER_MS;
            if (dt_u64 == 0ULL) dt_u64 = 1ULL;
            if (dt_u64 > 1000ULL) dt_u64 = 1000ULL;

            int32_t rc = self->step_fn((uint32_t)dt_u64);
            if (rc == 0) {
                /* Domain 2 is briefly held by an exclusive caller (reload/shutdown). */
                mrt_at_wait_ns(self, MRT_NS_PER_MS);
                continue;
            }
            if (rc < 0) {
                mrt_raw_lock(&g_mrt_audio_ctl_lock);
                if (mrt_load_u32_acq(&self->stop) != 0u || g_mrt_at_want_run == 0u) {
                    self->exited = 1;
                    mrt_store_u32_rel(&g_mrt_at_dirty, 1u);
                    mrt_raw_unlock(&g_mrt_audio_ctl_lock);
                    break;
                }
                mrt_raw_unlock(&g_mrt_audio_ctl_lock);
                mrt_at_wait_ns(self, MRT_NS_PER_MS);
                continue;
            }

            last_tick_ns = now_ns;
            uint64_t period_ns = (uint64_t)interval_ms * MRT_NS_PER_MS;
            next_due_ns += period_ns;
            uint64_t after_ns = mrt_at_mono_ns();
            if (next_due_ns <= after_ns) {
                next_due_ns = after_ns + period_ns;
            }
        }
    }

    if (did_enter != 0 && leave_fn != NULL) {
        leave_fn();
    }
    mrt_raw_lock(&g_mrt_audio_ctl_lock);
    self->exited = 1;
    mrt_store_u32_rel(&g_mrt_at_dirty, 1u);
    mrt_raw_unlock(&g_mrt_audio_ctl_lock);
    g_mrt_at_self = NULL;
}

#ifdef _WIN32
static unsigned __stdcall mrt_at_thread_entry(void *arg) {
    mrt_at_run((MrtAudioThread *)arg);
    return 0u;
}
#else
static void *mrt_at_thread_entry(void *arg) {
    mrt_at_run((MrtAudioThread *)arg);
    return NULL;
}
#endif

void mrt_set_audio_tick_fn(uint64_t fn_addr) {
    mrt_store_u64_rel(&g_mrt_audio_tick_fn, fn_addr);
}

static mrt_audio_tick_fn mrt_resolve_audio_tick_fn(void) {
    uint64_t cached = mrt_load_u64_acq(&g_mrt_audio_tick_fn);
    if (cached != 0u) {
        uintptr_t addr = (uintptr_t)cached;
        mrt_audio_tick_fn fn = NULL;
        memcpy(&fn, &addr, sizeof(fn));
        return fn;
    }
    mrt_audio_tick_fn resolved = NULL;
    mrt_resolve_self_sym("mrt_audio_tick_step", &resolved, sizeof(resolved));
    if (resolved != NULL) {
        uintptr_t addr = 0u;
        memcpy(&addr, &resolved, sizeof(addr));
        mrt_store_u64_rel(&g_mrt_audio_tick_fn, (uint64_t)addr);
    }
    return resolved;
}

/* Non-blocking update of the desired audio-tick timer thread state.
 * Safe to call while holding any runtime lock (including g_mrt_lock) or from
 * the audio thread itself. Never joins or spawns; pair with
 * mrt_audio_thread_reconcile() when safe to join/spawn. */
void mrt_audio_thread_set_desired(int32_t want_run, uint32_t interval_ms) {
    uint32_t want = (want_run != 0) ? 1u : 0u;
    uint32_t ms = mrt_at_clamp_ms(interval_ms);
    mrt_raw_lock(&g_mrt_audio_ctl_lock);
    uint32_t prev_ms = g_mrt_at_interval_ms;
    g_mrt_at_want_run = want;
    g_mrt_at_interval_ms = ms;
    if (g_mrt_at_cur != NULL) {
        if (want == 0u) {
            mrt_store_u32_rel(&g_mrt_at_cur->stop, 1u);
            mrt_at_signal_locked(g_mrt_at_cur);
            mrt_store_u32_rel(&g_mrt_at_dirty, 1u);
        } else if (mrt_load_u32_acq(&g_mrt_at_cur->stop) != 0u || g_mrt_at_cur->exited != 0) {
            mrt_store_u32_rel(&g_mrt_at_dirty, 1u);
        } else if (ms != prev_ms) {
            mrt_at_signal_locked(g_mrt_at_cur);
        }
    } else if (want != 0u) {
        mrt_store_u32_rel(&g_mrt_at_dirty, 1u);
    } else if (g_mrt_at_joining == 0) {
        mrt_store_u32_rel(&g_mrt_at_dirty, 0u);
    }
    mrt_raw_unlock(&g_mrt_audio_ctl_lock);
}

int32_t mrt_audio_thread_is_dirty(void) {
    return mrt_load_u32_acq(&g_mrt_at_dirty) != 0u ? 1 : 0;
}

int32_t mrt_audio_thread_is_running(void) {
    mrt_raw_lock(&g_mrt_audio_ctl_lock);
    int32_t running = (g_mrt_at_cur != NULL
        && mrt_load_u32_acq(&g_mrt_at_cur->stop) == 0u
        && g_mrt_at_cur->exited == 0) ? 1 : 0;
    mrt_raw_unlock(&g_mrt_audio_ctl_lock);
    return running;
}

int32_t mrt_audio_thread_has_handle(void) {
    mrt_raw_lock(&g_mrt_audio_ctl_lock);
    int32_t has = (g_mrt_at_cur != NULL || g_mrt_at_joining != 0) ? 1 : 0;
    mrt_raw_unlock(&g_mrt_audio_ctl_lock);
    return has;
}

uint32_t mrt_audio_thread_spawn_count(void) {
    return mrt_load_u32_acq(&g_mrt_at_spawn_count);
}

int32_t mrt_audio_thread_stop_requested(void) {
    MrtAudioThread *self = g_mrt_at_self;
    if (self == NULL) return 0;
    return mrt_load_u32_acq(&self->stop) != 0u ? 1 : 0;
}

static int32_t mrt_at_can_join_here(void) {
    if (g_mrt_at_self != NULL) {
        return 0;
    }
    if (g_mrt_domain_entered[MRT_DOMAIN_AUDIO] != 0) {
        /* Audio thread only acquires domain 2 via non-blocking trylock, so it
         * cannot be inside domain 2 or blocked waiting on any runtime lock. */
        return 1;
    }
    return (g_mrt_state_entered == 0 && g_mrt_slot_lock_held == 0) ? 1 : 0;
}

static void mrt_at_join_cv_wait(void) {
#ifdef _WIN32
    (void)SleepConditionVariableSRW(&g_mrt_audio_join_cv, &g_mrt_audio_ctl_lock, INFINITE, 0u);
#else
    (void)pthread_cond_wait(&g_mrt_audio_join_cv, &g_mrt_audio_ctl_lock);
#endif
}

static void mrt_at_join_cv_wake_all(void) {
#ifdef _WIN32
    WakeAllConditionVariable(&g_mrt_audio_join_cv);
#else
    (void)pthread_cond_broadcast(&g_mrt_audio_join_cv);
#endif
}

/* Reconciles the live audio-tick timer thread with the last desired state:
 * joins any stopped/exited thread (when safe for the caller's held locks) and
 * spawns a new thread when want_run == 1 and none is running. */
void mrt_audio_thread_reconcile(void) {
    int32_t can_join = mrt_at_can_join_here();
    for (;;) {
        mrt_raw_lock(&g_mrt_audio_ctl_lock);
        if (g_mrt_at_joining != 0) {
            if (!can_join) {
                mrt_raw_unlock(&g_mrt_audio_ctl_lock);
                return;
            }
            while (g_mrt_at_joining != 0) {
                mrt_at_join_cv_wait();
            }
        }
        MrtAudioThread *cur = g_mrt_at_cur;
        if (cur != NULL && (g_mrt_at_want_run == 0u || mrt_load_u32_acq(&cur->stop) != 0u || cur->exited != 0)) {
            mrt_store_u32_rel(&cur->stop, 1u);
            mrt_at_signal_locked(cur);
            if (!can_join) {
                mrt_store_u32_rel(&g_mrt_at_dirty, 1u);
                mrt_raw_unlock(&g_mrt_audio_ctl_lock);
                return;
            }
            g_mrt_at_cur = NULL;
            g_mrt_at_joining = 1;
            mrt_raw_unlock(&g_mrt_audio_ctl_lock);

#ifdef _WIN32
            if (cur->thread != NULL) {
                (void)WaitForSingleObject(cur->thread, INFINITE);
                (void)CloseHandle(cur->thread);
                cur->thread = NULL;
            }
#else
            (void)pthread_join(cur->thread, NULL);
#endif
            mrt_at_destroy_sync(cur);
            free(cur);

            mrt_raw_lock(&g_mrt_audio_ctl_lock);
            g_mrt_at_joining = 0;
            mrt_at_join_cv_wake_all();
            mrt_raw_unlock(&g_mrt_audio_ctl_lock);
            continue;
        }

        if (cur != NULL || g_mrt_at_want_run == 0u) {
            mrt_store_u32_rel(&g_mrt_at_dirty, 0u);
            mrt_raw_unlock(&g_mrt_audio_ctl_lock);
            return;
        }
        mrt_raw_unlock(&g_mrt_audio_ctl_lock);

        mrt_audio_tick_fn step_fn = mrt_resolve_audio_tick_fn();
        if (step_fn == NULL) {
            return;
        }
        MrtAudioThread *nt = (MrtAudioThread *)calloc(1u, sizeof(MrtAudioThread));
        if (nt == NULL) {
            return;
        }
        nt->step_fn = step_fn;
        mrt_store_u32_rel(&nt->stop, 0u);
#ifdef _WIN32
        nt->wake_event = CreateEventW(NULL, FALSE, FALSE, NULL);
        if (nt->wake_event == NULL) {
            free(nt);
            return;
        }
        nt->timer = CreateWaitableTimerExW(
            NULL, NULL, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, TIMER_ALL_ACCESS
        );
        if (nt->timer == NULL) {
            nt->timer = CreateWaitableTimerW(NULL, FALSE, NULL);
        }
#else
        pthread_condattr_t cattr;
        int32_t cattr_ok = (pthread_condattr_init(&cattr) == 0) ? 1 : 0;
#if !defined(__APPLE__)
        if (cattr_ok != 0) {
            (void)pthread_condattr_setclock(&cattr, CLOCK_MONOTONIC);
        }
#endif
        int cv_rc = pthread_cond_init(&nt->cv, cattr_ok != 0 ? &cattr : NULL);
        if (cattr_ok != 0) {
            (void)pthread_condattr_destroy(&cattr);
        }
        if (cv_rc != 0) {
            free(nt);
            return;
        }
        nt->cv_init = 1;
#endif

        mrt_raw_lock(&g_mrt_audio_ctl_lock);
        if (g_mrt_at_cur != NULL || g_mrt_at_joining != 0 || g_mrt_at_want_run == 0u) {
            mrt_raw_unlock(&g_mrt_audio_ctl_lock);
            mrt_at_destroy_sync(nt);
            free(nt);
            continue;
        }
#ifdef _WIN32
        uintptr_t raw = _beginthreadex(
            NULL,
            MRT_AUDIO_THREAD_STACK_BYTES,
            mrt_at_thread_entry,
            nt,
            STACK_SIZE_PARAM_IS_A_RESERVATION,
            NULL
        );
        if (raw == 0u) {
            mrt_raw_unlock(&g_mrt_audio_ctl_lock);
            mrt_at_destroy_sync(nt);
            free(nt);
            return;
        }
        nt->thread = (HANDLE)raw;
#else
        pthread_attr_t attr;
        int32_t attr_ok = (pthread_attr_init(&attr) == 0) ? 1 : 0;
        if (attr_ok != 0) {
            (void)pthread_attr_setstacksize(&attr, (size_t)MRT_AUDIO_THREAD_STACK_BYTES);
        }
        int th_rc = pthread_create(&nt->thread, attr_ok != 0 ? &attr : NULL, mrt_at_thread_entry, nt);
        if (attr_ok != 0) {
            (void)pthread_attr_destroy(&attr);
        }
        if (th_rc != 0) {
            mrt_raw_unlock(&g_mrt_audio_ctl_lock);
            mrt_at_destroy_sync(nt);
            free(nt);
            return;
        }
#endif
        g_mrt_at_cur = nt;
        uint32_t sc = mrt_load_u32_acq(&g_mrt_at_spawn_count);
        if (sc < UINT32_MAX) {
            mrt_store_u32_rel(&g_mrt_at_spawn_count, sc + 1u);
        }
        mrt_store_u32_rel(&g_mrt_at_dirty, 0u);
        mrt_raw_unlock(&g_mrt_audio_ctl_lock);
        return;
    }
}

