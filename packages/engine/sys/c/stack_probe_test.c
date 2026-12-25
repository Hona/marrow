/* Unit test for packages/engine/sys/c/stack_probe.h and the three FFM upcall
 * entry points (msys_host_sync_call, msys_host_query_call,
 * msys_host_query_call_raw).
 *
 * Build & run on Windows (linked directly against mmap_file.c and rt_host.c):
 *   clang -std=c11 -O2 -Wall -Wextra -Wshadow -Wpedantic -Werror \
 *     -DWIN32_LEAN_AND_MEAN -DNOMINMAX \
 *     packages/engine/sys/c/stack_probe_test.c \
 *     packages/engine/sys/c/mmap_file.c \
 *     packages/engine/sys/c/rt_host.c \
 *     -o stack_probe_test.exe -lkernel32
 */

#ifdef _WIN32

#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <windows.h>

#include "stack_probe.h"

/* Stub for dynload.c symbol referenced by rt_host.c (msys_rt_load is unused here). */
void msys_dyn_record_cdylib_loaded(void) {}

extern int32_t msys_host_sync_call(
    uint64_t fn_addr,
    uint32_t op,
    const uint8_t *in_ptr,
    size_t in_len,
    uint8_t *out_ptr,
    size_t out_cap
);
extern void msys_host_query_set_fn(uint64_t fn_addr);
extern int64_t msys_host_query_call(
    uint32_t op,
    const uint8_t *in_ptr,
    size_t in_len,
    uint8_t *out_ptr,
    size_t out_len
);
extern int64_t msys_host_query_call_raw(
    uint32_t op,
    const uint8_t *in_ptr,
    size_t in_len,
    uint64_t out_addr,
    uint32_t out_cap
);
extern void msys_ensure_upcall_stack(void);

static int g_failures = 0;

static void check_cond(int cond, const char *msg, int line) {
    if (!cond) {
        fprintf(stderr, "FAIL line %d: %s\n", line, msg);
        g_failures++;
    }
}

#define CHECK(c) check_cond((c) != 0, #c, __LINE__)

static uintptr_t read_stack_limit(void) {
    const volatile NT_TIB *tib = (const volatile NT_TIB *)NtCurrentTeb();
    return (uintptr_t)tib->StackLimit;
}

static int has_guard_below(uintptr_t limit, uintptr_t *guard_base_out) {
    ULONG_PTR lo = 0, hi = 0;
    GetCurrentThreadStackLimits(&lo, &hi);
    uintptr_t cursor = (uintptr_t)lo;
    while (cursor < limit) {
        MEMORY_BASIC_INFORMATION mbi;
        if (VirtualQuery((const void *)cursor, &mbi, sizeof(mbi)) != sizeof(mbi) || mbi.RegionSize == 0u) {
            return 0;
        }
        uintptr_t rbase = (uintptr_t)mbi.BaseAddress;
        uintptr_t rend = rbase + (uintptr_t)mbi.RegionSize;
        if (rend >= limit) {
            if (guard_base_out) *guard_base_out = rbase;
            return mbi.State == MEM_COMMIT && (mbi.Protect & PAGE_GUARD) != 0u && rend == limit;
        }
        cursor = rend;
    }
    return 0;
}

static int has_reserve_below(uintptr_t addr) {
    MEMORY_BASIC_INFORMATION mbi;
    if (VirtualQuery((const void *)(addr - 4096u), &mbi, sizeof(mbi)) != sizeof(mbi)) {
        return 0;
    }
    return mbi.State == MEM_RESERVE;
}

/* 1. Direct probe on a fresh 8 MiB reserved thread: advances TEB.StackLimit
 *    past 256 KiB, keeps PAGE_GUARD intact, leaves live canary and pre-written
 *    committed bytes below sp untouched, survives simulated 32 KiB and 152 KiB
 *    stack bangs, and is idempotent. */
static MSYS_STACK_NOINLINE void paint_below_sp(uintptr_t *painted_lo, uintptr_t *painted_hi) {
    volatile uint8_t buf[8192];
    for (size_t i = 0; i < sizeof(buf); i++) {
        buf[i] = (uint8_t)(0x5Au ^ (i & 0xFFu));
    }
    *painted_lo = (uintptr_t)&buf[0];
    *painted_hi = (uintptr_t)&buf[sizeof(buf) - 1u] + 1u;
}

static DWORD WINAPI thread_direct_probe(LPVOID param) {
    (void)param;
    volatile uint8_t canary[4096];
    for (size_t i = 0; i < sizeof(canary); i++) {
        canary[i] = (uint8_t)(0xA5u ^ (i & 0xFFu));
    }
    const uintptr_t sp = (uintptr_t)&canary[0];
    const uintptr_t before = read_stack_limit();
    CHECK(sp > before);
    CHECK((sp - before) < MSYS_UPCALL_STACK_HEADROOM);

    /* Paint 8 KiB in a callee frame (below sp); check the lowest 2 KiB stays
     * unmodified because msys_stack_probe_upcall only uses ~200 B of frame and
     * performs read-only volatile loads below StackLimit. */
    uintptr_t plo = 0u;
    uintptr_t phi = 0u;
    paint_below_sp(&plo, &phi);
    CHECK(phi > plo && (phi - plo) == 8192u);

    msys_ensure_upcall_stack();

    const uintptr_t after = read_stack_limit();
    CHECK(after < before);
    CHECK((sp - after) >= MSYS_UPCALL_STACK_HEADROOM);

    uintptr_t gbase = 0u;
    CHECK(has_guard_below(after, &gbase));
    CHECK(has_reserve_below(gbase));

    /* Verify live canary frame is untouched. */
    int canary_ok = 1;
    for (size_t i = 0; i < sizeof(canary); i++) {
        if (canary[i] != (uint8_t)(0xA5u ^ (i & 0xFFu))) {
            canary_ok = 0;
            break;
        }
    }
    CHECK(canary_ok);

    /* Verify previously committed bytes well below the probe's own frame were
     * not overwritten or zeroed. */
    int below_ok = 1;
    const volatile uint8_t *bp = (const volatile uint8_t *)plo;
    for (size_t i = 0; i < 2048u; i++) {
        if (bp[i] != (uint8_t)(0x5Au ^ (i & 0xFFu))) {
            below_ok = 0;
            break;
        }
    }
    CHECK(below_ok);

    /* Simulate HotSpot C2 stack bangs at 32 KiB (default StackShadowPages=8)
     * and 152 KiB (max StackShadowPages=38): both must land inside already
     * committed stack without shifting StackLimit or stripping PAGE_GUARD. */
    if ((sp - after) >= MSYS_UPCALL_STACK_HEADROOM) {
        volatile uint8_t *bang8 = (volatile uint8_t *)(sp - 0x8000u);
        volatile uint8_t *bang38 = (volatile uint8_t *)(sp - 0x26000u);
        *bang8 = 0x11u;
        *bang38 = 0x22u;
        CHECK(*bang8 == 0x11u && *bang38 == 0x22u);
    }
    CHECK(read_stack_limit() == after);
    CHECK(has_guard_below(after, NULL));

    /* Idempotence: second call hits fast path and does not move StackLimit. */
    msys_stack_probe_upcall();
    CHECK(read_stack_limit() == after);

    printf("  [ok] direct_probe: before_headroom=%llu after_headroom=%llu guard_span=%llu\n",
        (unsigned long long)(sp - before),
        (unsigned long long)(sp - after),
        (unsigned long long)(after - gbase));
    return 0;
}

typedef struct CallbackObs {
    uintptr_t caller_sp;
    uintptr_t cb_limit;
    int guard_ok;
} CallbackObs;

static int32_t fake_sync_cb(int32_t op, uint64_t in_addr, int32_t in_len, uint64_t out_addr, int32_t out_cap) {
    if (op != 42 || in_len != (int32_t)sizeof(uintptr_t) || out_cap < (int32_t)sizeof(CallbackObs)) {
        return -1;
    }
    uintptr_t caller_sp = 0u;
    memcpy(&caller_sp, (const void *)(uintptr_t)in_addr, sizeof(caller_sp));
    CallbackObs obs;
    obs.caller_sp = caller_sp;
    obs.cb_limit = read_stack_limit();
    obs.guard_ok = has_guard_below(obs.cb_limit, NULL);
    memcpy((void *)(uintptr_t)out_addr, &obs, sizeof(obs));
    return (int32_t)sizeof(obs);
}

static int64_t fake_query_cb(uint32_t op, uint64_t in_ptr, uint32_t in_len, uint64_t out_ptr, uint32_t out_cap) {
    if (op != 77u || in_len != (uint32_t)sizeof(uintptr_t) || out_cap < (uint32_t)sizeof(CallbackObs)) {
        return -1;
    }
    uintptr_t caller_sp = 0u;
    memcpy(&caller_sp, (const void *)(uintptr_t)in_ptr, sizeof(caller_sp));
    CallbackObs obs;
    obs.caller_sp = caller_sp;
    obs.cb_limit = read_stack_limit();
    obs.guard_ok = has_guard_below(obs.cb_limit, NULL);
    memcpy((void *)(uintptr_t)out_ptr, &obs, sizeof(obs));
    return (int64_t)sizeof(obs);
}

/* 2. msys_host_sync_call on a fresh thread AND from inside a 128 KiB deep
 *    native frame (matching fused_pack.bmod.dll's ~115 KiB __chkstk frame). */
static MSYS_STACK_NOINLINE void call_sync_from_deep_frame(void) {
    volatile uint8_t big[128u * 1024u];
    for (size_t i = 0; i < sizeof(big); i += 4096u) {
        big[i] = (uint8_t)(0x3Cu ^ ((i >> 12) & 0xFFu));
    }
    uintptr_t sp = (uintptr_t)&big[0];
    CallbackObs obs;
    memset(&obs, 0, sizeof(obs));
    int32_t (*fp)(int32_t, uint64_t, int32_t, uint64_t, int32_t) = fake_sync_cb;
    uintptr_t raw = 0u;
    memcpy(&raw, &fp, sizeof(raw));
    int32_t rc = msys_host_sync_call(
        (uint64_t)raw, 42u,
        (const uint8_t *)&sp, sizeof(sp),
        (uint8_t *)&obs, sizeof(obs));
    CHECK(rc == (int32_t)sizeof(obs));
    CHECK(obs.caller_sp > obs.cb_limit);
    CHECK((obs.caller_sp - obs.cb_limit) >= MSYS_UPCALL_STACK_HEADROOM);
    CHECK(obs.guard_ok);

    int ok = 1;
    for (size_t i = 0; i < sizeof(big); i += 4096u) {
        if (big[i] != (uint8_t)(0x3Cu ^ ((i >> 12) & 0xFFu))) {
            ok = 0;
            break;
        }
    }
    CHECK(ok);
}

static DWORD WINAPI thread_sync_upcall(LPVOID param) {
    (void)param;
    volatile uint8_t anchor = 1u;
    uintptr_t sp = (uintptr_t)&anchor;
    (void)anchor;
    CHECK((sp - read_stack_limit()) < MSYS_UPCALL_STACK_HEADROOM);

    CallbackObs obs;
    memset(&obs, 0, sizeof(obs));
    int32_t (*fp)(int32_t, uint64_t, int32_t, uint64_t, int32_t) = fake_sync_cb;
    uintptr_t raw = 0u;
    memcpy(&raw, &fp, sizeof(raw));
    int32_t rc = msys_host_sync_call(
        (uint64_t)raw, 42u,
        (const uint8_t *)&sp, sizeof(sp),
        (uint8_t *)&obs, sizeof(obs));
    CHECK(rc == (int32_t)sizeof(obs));
    CHECK((obs.caller_sp - obs.cb_limit) >= MSYS_UPCALL_STACK_HEADROOM);
    CHECK(obs.guard_ok);

    call_sync_from_deep_frame();
    printf("  [ok] sync_upcall (fresh + 128 KiB deep frame): headroom=%llu\n",
        (unsigned long long)(obs.caller_sp - obs.cb_limit));
    return 0;
}

/* 3. msys_host_query_call and msys_host_query_call_raw on fresh threads. */
static DWORD WINAPI thread_query_upcall(LPVOID param) {
    const int use_raw = (param != NULL);
    volatile uint8_t anchor = 2u;
    uintptr_t sp = (uintptr_t)&anchor;
    (void)anchor;
    CHECK((sp - read_stack_limit()) < MSYS_UPCALL_STACK_HEADROOM);

    CallbackObs obs;
    memset(&obs, 0, sizeof(obs));
    int64_t rc = use_raw
        ? msys_host_query_call_raw(77u, (const uint8_t *)&sp, sizeof(sp), (uint64_t)(uintptr_t)&obs, (uint32_t)sizeof(obs))
        : msys_host_query_call(77u, (const uint8_t *)&sp, sizeof(sp), (uint8_t *)&obs, sizeof(obs));
    CHECK(rc == (int64_t)sizeof(obs));
    CHECK((obs.caller_sp - obs.cb_limit) >= MSYS_UPCALL_STACK_HEADROOM);
    CHECK(obs.guard_ok);
    printf("  [ok] query_upcall(raw=%d): headroom=%llu\n",
        use_raw, (unsigned long long)(obs.caller_sp - obs.cb_limit));
    return 0;
}

/* 4. Small 256 KiB reserved stack: must clamp safely above DeallocationStack +
 *    128 KiB without raising EXCEPTION_STACK_OVERFLOW. */
static DWORD WINAPI thread_small_stack(LPVOID param) {
    (void)param;
    ULONG_PTR lo = 0, hi = 0;
    GetCurrentThreadStackLimits(&lo, &hi);
    msys_stack_probe_upcall();
    uintptr_t after = read_stack_limit();
    CHECK(after >= (uintptr_t)lo + MSYS_UPCALL_STACK_FLOOR_MARGIN);
    CHECK(has_guard_below(after, NULL));
    printf("  [ok] small_stack: size=%llu after_above_low=%llu\n",
        (unsigned long long)(hi - lo),
        (unsigned long long)(after - (uintptr_t)lo));
    return 0;
}

/* 5. Simulated HotSpot bottom guard zone (192 KiB committed PAGE_GUARD at
 *    low_limit on a 512 KiB stack): probe must stop >= 64 KiB + guard_span
 *    above the bottom guard zone and never touch it. */
static DWORD WINAPI thread_bottom_guard(LPVOID param) {
    (void)param;
    ULONG_PTR lo = 0, hi = 0;
    GetCurrentThreadStackLimits(&lo, &hi);
    const size_t hs_guard_bytes = 192u * 1024u;
    void *p = VirtualAlloc((void *)lo, hs_guard_bytes, MEM_COMMIT, PAGE_READWRITE | PAGE_GUARD);
    CHECK(p != NULL);
    if (p == NULL) return 1;

    msys_stack_probe_upcall();
    uintptr_t after = read_stack_limit();
    uintptr_t gbase = 0u;
    CHECK(has_guard_below(after, &gbase));
    CHECK(gbase >= (uintptr_t)lo + hs_guard_bytes + MSYS_UPCALL_STACK_RESERVE_PAD);

    /* Confirm the simulated HotSpot bottom guard is still intact. */
    MEMORY_BASIC_INFORMATION mbi;
    CHECK(VirtualQuery((const void *)lo, &mbi, sizeof(mbi)) == sizeof(mbi));
    CHECK(mbi.State == MEM_COMMIT && (mbi.Protect & PAGE_GUARD) != 0u);
    CHECK(mbi.RegionSize >= hs_guard_bytes);
    printf("  [ok] bottom_guard: gap_above_hs_guard=%llu\n",
        (unsigned long long)(gbase - ((uintptr_t)lo + hs_guard_bytes)));
    return 0;
}

/* 6. Already-stripped PAGE_GUARD (simulating a prior JDK-8394484 fault):
 *    probe must bail out cleanly without touching MEM_RESERVE. */
static DWORD WINAPI thread_missing_guard(LPVOID param) {
    (void)param;
    const uintptr_t before = read_stack_limit();
    uintptr_t gbase = 0u;
    CHECK(has_guard_below(before, &gbase));
    const size_t gsize = (size_t)(before - gbase);
    DWORD old_prot = 0;
    CHECK(VirtualProtect((void *)gbase, gsize, PAGE_READWRITE, &old_prot));

    msys_stack_probe_upcall();
    CHECK(read_stack_limit() == before);

    /* Restore PAGE_GUARD so thread teardown remains completely normal. */
    DWORD ignored = 0;
    (void)VirtualProtect((void *)gbase, gsize, old_prot, &ignored);
    printf("  [ok] missing_guard: bailed out cleanly at StackLimit\n");
    return 0;
}

static void run_thread(LPTHREAD_START_ROUTINE fn, LPVOID param, SIZE_T reserve_bytes, const char *name) {
    HANDLE h = CreateThread(NULL, reserve_bytes, fn, param, STACK_SIZE_PARAM_IS_A_RESERVATION, NULL);
    if (h == NULL) {
        fprintf(stderr, "FAIL: CreateThread(%s) failed (%lu)\n", name, (unsigned long)GetLastError());
        g_failures++;
        return;
    }
    DWORD w = WaitForSingleObject(h, 15000u);
    CHECK(w == WAIT_OBJECT_0);
    DWORD code = 1u;
    CHECK(GetExitCodeThread(h, &code));
    CHECK(code == 0u);
    CloseHandle(h);
}

int main(void) {
    printf("stack_probe_test (Windows):\n");
    int64_t (*qfp)(uint32_t, uint64_t, uint32_t, uint64_t, uint32_t) = fake_query_cb;
    uintptr_t qraw = 0u;
    memcpy(&qraw, &qfp, sizeof(qraw));
    msys_host_query_set_fn((uint64_t)qraw);

    run_thread(thread_direct_probe, NULL, 8u * 1024u * 1024u, "direct_probe");
    run_thread(thread_sync_upcall, NULL, 8u * 1024u * 1024u, "sync_upcall");
    run_thread(thread_query_upcall, NULL, 8u * 1024u * 1024u, "query_upcall");
    run_thread(thread_query_upcall, (LPVOID)(uintptr_t)1u, 8u * 1024u * 1024u, "query_upcall_raw");
    run_thread(thread_small_stack, NULL, 256u * 1024u, "small_stack");
    run_thread(thread_bottom_guard, NULL, 512u * 1024u, "bottom_guard");
    run_thread(thread_missing_guard, NULL, 2u * 1024u * 1024u, "missing_guard");

    msys_host_query_set_fn(0u);
    if (g_failures != 0) {
        fprintf(stderr, "stack_probe_test FAILED (%d failures)\n", g_failures);
        return 1;
    }
    printf("stack_probe_test PASSED (all 7 threads)\n");
    return 0;
}

#else

int main(void) {
    return 0;
}

#endif /* _WIN32 */
