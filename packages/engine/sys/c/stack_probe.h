/* Windows FFM upcall stack-headroom probe (mitigates OpenJDK JDK-8394484).
 *
 * On Windows, native code grows the thread stack with __chkstk only down to
 * the current rsp, leaving as little as a few KiB above TEB.NtTib.StackLimit
 * and its 3-page (12 KiB) PAGE_GUARD. When an FFM upcall enters a compiled
 * Java method, HotSpot's stack bang (rsp - StackShadowPages * 4 KiB, 32 KiB by
 * default and up to 152 KiB at StackShadowPages=38) can jump straight over the
 * PAGE_GUARD into MEM_RESERVE. OpenJDK builds without JDK-8394484 then commit
 * the range with VirtualAlloc(MEM_COMMIT) without restoring PAGE_GUARD or
 * updating TEB.StackLimit, which breaks subsequent __chkstk probes and SEH
 * unwinding (exit 139 / 0xC0000005 or 134 / 0xC0000409, often with no hs_err).
 *
 * Before every FFM upcall (and on marrow_dispatch entry), ensure at least
 * 256 KiB of committed stack sits below the current stack pointer by stepping
 * downward one 4096-byte page at a time with read-only volatile loads. That
 * lets the Windows kernel grow the stack, slide PAGE_GUARD downward, and
 * advance TEB.StackLimit without writing or zeroing any stack bytes.
 */

#ifndef MARROW_SYS_STACK_PROBE_H
#define MARROW_SYS_STACK_PROBE_H

#ifdef _WIN32

#include <stdint.h>
#include <windows.h>

#if defined(_MSC_VER) && !defined(__clang__)
#define MSYS_STACK_NOINLINE __declspec(noinline)
#elif defined(__GNUC__) || defined(__clang__)
#define MSYS_STACK_NOINLINE __attribute__((noinline))
#else
#define MSYS_STACK_NOINLINE
#endif

/* 256 KiB covers HotSpot's max StackShadowPages=38 (152 KiB) plus 104 KiB of
 * UpcallStub and jvm.dll native frames before the first Java stack bang. */
#define MSYS_UPCALL_STACK_HEADROOM ((uintptr_t)(256u * 1024u))
#define MSYS_UPCALL_STACK_PAGE_SIZE ((uintptr_t)4096u)
/* Minimum untouched margin above DeallocationStack (low_limit). */
#define MSYS_UPCALL_STACK_FLOOR_MARGIN ((uintptr_t)(128u * 1024u))
/* Minimum MEM_RESERVE gap kept between the shifted Windows PAGE_GUARD and
 * whatever sits at the bottom of the stack (such as HotSpot's red/yellow/
 * reserved guard pages). */
#define MSYS_UPCALL_STACK_RESERVE_PAD ((uintptr_t)(64u * 1024u))

static MSYS_STACK_NOINLINE void msys_win_grow_stack_slow(uintptr_t sp, uintptr_t headroom) {
    const uintptr_t page_size = MSYS_UPCALL_STACK_PAGE_SIZE;
    const uintptr_t page_mask = page_size - 1u;
    const volatile NT_TIB *tib = (const volatile NT_TIB *)NtCurrentTeb();
    if (tib == NULL) return;

    ULONG_PTR low_raw = 0;
    ULONG_PTR high_raw = 0;
    GetCurrentThreadStackLimits(&low_raw, &high_raw);
    const uintptr_t low_limit = (uintptr_t)low_raw;
    const uintptr_t high_limit = (uintptr_t)high_raw;
    if (low_limit == 0u || high_limit <= low_limit) return;

    /* Passing 0 queries the current thread's guaranteed stack bytes without
     * modifying it. */
    ULONG guarantee_raw = 0;
    (void)SetThreadStackGuarantee(&guarantee_raw);
    uintptr_t guar = (uintptr_t)guarantee_raw;
    if (guar > UINTPTR_MAX - page_mask) return;
    guar = (guar + page_mask) & ~page_mask;

    uintptr_t cur_limit = (uintptr_t)tib->StackLimit;
    uintptr_t stack_base = (uintptr_t)tib->StackBase;
    if (cur_limit == 0u || (cur_limit & page_mask) != 0u) return;
    if (cur_limit <= low_limit || sp <= cur_limit || sp > stack_base || sp > high_limit) return;

    if (MSYS_UPCALL_STACK_FLOOR_MARGIN > high_limit - low_limit) return;
    uintptr_t min_floor = low_limit + MSYS_UPCALL_STACK_FLOOR_MARGIN;
    if (guar > high_limit - min_floor) return;
    min_floor += guar;
    if (cur_limit <= min_floor) return;

    uintptr_t target = (sp > headroom) ? ((sp - headroom) & ~page_mask) : 0u;
    if (target < min_floor) target = min_floor;
    if (cur_limit <= target) return;

    /* Walk regions forward from DeallocationStack to TEB.StackLimit (typically
     * 2-3 regions: optional HotSpot bottom guard, MEM_RESERVE, and Windows'
     * 1-3 page PAGE_GUARD). VirtualQuery reports BaseAddress at the queried
     * page rather than the region start, so walking forward finds both the
     * exact PAGE_GUARD base and the exact MEM_RESERVE base above any HotSpot
     * red/yellow/reserved guard zone. If an earlier JDK-8394484 fault already
     * stripped PAGE_GUARD, bail out instead of walking into MEM_RESERVE. */
    uintptr_t cursor = low_limit;
    uintptr_t res_base = 0u;
    DWORD prev_state = 0u;
    uintptr_t guard_base = 0u;
    int found_guard = 0;
    for (unsigned r = 0u; r < 16u && cursor < cur_limit; r++) {
        MEMORY_BASIC_INFORMATION mbi;
        if (VirtualQuery((const void *)cursor, &mbi, sizeof(mbi)) != sizeof(mbi)) return;
        if (mbi.RegionSize == 0u) return;
        const uintptr_t rbase = (uintptr_t)mbi.BaseAddress;
        if (rbase != cursor || (uintptr_t)mbi.RegionSize > UINTPTR_MAX - rbase) return;
        const uintptr_t rend = rbase + (uintptr_t)mbi.RegionSize;
        /* Re-read cur_limit in case VirtualQuery itself crossed a guard page. */
        cur_limit = (uintptr_t)tib->StackLimit;
        if ((cur_limit & page_mask) != 0u || sp <= cur_limit) return;
        if (rend >= cur_limit) {
            if (mbi.State == MEM_COMMIT
                && (mbi.Protect & PAGE_GUARD) != 0u
                && (mbi.Protect & PAGE_NOACCESS) == 0u
                && rend == cur_limit
                && prev_state == MEM_RESERVE) {
                guard_base = rbase;
                found_guard = 1;
            }
            break;
        }
        res_base = rbase;
        prev_state = mbi.State;
        cursor = rend;
    }
    if (!found_guard || res_base < low_limit || res_base >= guard_base || guard_base >= cur_limit) {
        return;
    }

    const uintptr_t guard_span = cur_limit - guard_base;
    uintptr_t res_floor = res_base;
    if (guard_span > high_limit - res_floor) return;
    res_floor += guard_span;
    if (MSYS_UPCALL_STACK_RESERVE_PAD > high_limit - res_floor) return;
    res_floor += MSYS_UPCALL_STACK_RESERVE_PAD;
    if (guar > high_limit - res_floor) return;
    res_floor += guar;
    if (res_floor > target) target = res_floor;

    /* Re-read StackLimit in case VirtualQuery itself crossed a guard page. */
    cur_limit = (uintptr_t)tib->StackLimit;
    if (cur_limit <= target || (cur_limit & page_mask) != 0u || sp <= cur_limit) return;

    const uintptr_t max_iters = (headroom / page_size) + 4u;
    uintptr_t iters = 0u;
    while (cur_limit > target && iters < max_iters) {
        const uintptr_t probe = cur_limit - page_size;
        /* Read-only volatile touch: never writes or zeroes live/unused stack
         * bytes, and cannot be removed or coalesced by MSVC or Clang. */
        volatile uint8_t sink = *(const volatile uint8_t *)probe;
        (void)sink;
        const uintptr_t next_limit = (uintptr_t)tib->StackLimit;
        if (next_limit >= cur_limit || (next_limit & page_mask) != 0u) {
            /* Kernel did not advance TEB.StackLimit; stop immediately so we
             * never step past a missing PAGE_GUARD into MEM_RESERVE. */
            break;
        }
        cur_limit = next_limit;
        iters++;
    }
}

static MSYS_STACK_NOINLINE void msys_stack_probe_upcall(void) {
    volatile uint8_t anchor = 0u;
    const uintptr_t sp = (uintptr_t)&anchor;
    (void)anchor;
    const volatile NT_TIB *tib = (const volatile NT_TIB *)NtCurrentTeb();
    if (tib == NULL) return;
    const uintptr_t cur_limit = (uintptr_t)tib->StackLimit;
    const uintptr_t stack_base = (uintptr_t)tib->StackBase;
    if (cur_limit == 0u || sp <= cur_limit || sp > stack_base) return;
    if ((sp - cur_limit) >= MSYS_UPCALL_STACK_HEADROOM) return;
    msys_win_grow_stack_slow(sp, MSYS_UPCALL_STACK_HEADROOM);
}

#else

static inline void msys_stack_probe_upcall(void) {}

#endif /* _WIN32 */

#endif /* MARROW_SYS_STACK_PROBE_H */
