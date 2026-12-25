/* 1024-slot thread-safe read-only 64-bit mmap table plus null-checked copy helpers. */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#if defined(__linux__) && !defined(_FILE_OFFSET_BITS)
#define _FILE_OFFSET_BITS 64
#endif
#include <stddef.h>
#include <stdint.h>
#include <string.h>

#if !defined(__STDC_NO_ATOMICS__)
#include <stdatomic.h>
#endif

#ifdef _WIN32
#include <windows.h>
#else
#include <fcntl.h>
#include <pthread.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

#include "stack_probe.h"

#define MSYS_MMAP_MAX_SLOTS 1024u
#define MSYS_MMAP_PATH_CAP 1024u
#define MSYS_MMAP_MAX_BYTES ((uint64_t)INT64_MAX)

_Static_assert(MSYS_MMAP_MAX_SLOTS > 0u, "MSYS_MMAP_MAX_SLOTS must be non-zero");
#if !defined(__STDC_NO_ATOMICS__)
_Static_assert(sizeof(_Atomic uint64_t) == sizeof(uint64_t), "_Atomic uint64_t size mismatch");
_Static_assert(_Alignof(_Atomic uint64_t) <= 8u, "_Atomic uint64_t alignment exceeds 8");
#endif
#ifdef _WIN32
_Static_assert(sizeof(SIZE_T) == sizeof(size_t), "SIZE_T size mismatch");
#endif

typedef struct MsysMmapSlot {
    void *addr;
    uint64_t len;
    uint64_t gen;
#ifdef _WIN32
    HANDLE file_handle;
    HANDLE map_handle;
#endif
} MsysMmapSlot;

#ifdef _WIN32
static SRWLOCK g_mmap_lock = SRWLOCK_INIT;
static volatile LONG g_mmap_active_count = 0;
#else
static pthread_rwlock_t g_mmap_lock = PTHREAD_RWLOCK_INITIALIZER;
static uint32_t g_mmap_active_count = 0u;
#endif

static MsysMmapSlot g_maps[MSYS_MMAP_MAX_SLOTS];
/* One past the highest currently active slot index (guarded by g_mmap_lock). */
static uint32_t g_mmap_high_water = 0u;

/* Lowest and highest address any mapping has had. The range only grows, so a
 * reader without the lock at worst takes the locked path for nothing. */
static uint64_t g_mmap_lo = UINT64_MAX;
static uint64_t g_mmap_hi = 0u;

static uint64_t msys_mmap_bound_load(uint64_t *p) {
#ifdef _WIN32
    return (uint64_t)InterlockedCompareExchange64((LONG64 volatile *)p, 0, 0);
#else
    return __atomic_load_n(p, __ATOMIC_ACQUIRE);
#endif
}

static void msys_mmap_bound_store(uint64_t *p, uint64_t v) {
#ifdef _WIN32
    (void)InterlockedExchange64((LONG64 volatile *)p, (LONG64)v);
#else
    __atomic_store_n(p, v, __ATOMIC_RELEASE);
#endif
}

/* Caller holds the write lock and has not handed out the address yet. */
static void msys_mmap_widen_locked(const MsysMmapSlot *m) {
    uint64_t lo = (uint64_t)(uintptr_t)m->addr;
    uint64_t hi = lo + (m->len - 1u);
    if (lo < msys_mmap_bound_load(&g_mmap_lo)) msys_mmap_bound_store(&g_mmap_lo, lo);
    if (hi > msys_mmap_bound_load(&g_mmap_hi)) msys_mmap_bound_store(&g_mmap_hi, hi);
}

/* False when `addr` cannot be inside any mapped file. */
static int msys_mmap_may_contain(uint64_t addr) {
    return addr >= msys_mmap_bound_load(&g_mmap_lo) && addr <= msys_mmap_bound_load(&g_mmap_hi);
}

static void msys_mmap_rdlock(void) {
#ifdef _WIN32
    AcquireSRWLockShared(&g_mmap_lock);
#else
    (void)pthread_rwlock_rdlock(&g_mmap_lock);
#endif
}

static void msys_mmap_rdunlock(void) {
#ifdef _WIN32
    ReleaseSRWLockShared(&g_mmap_lock);
#else
    (void)pthread_rwlock_unlock(&g_mmap_lock);
#endif
}

static void msys_mmap_wrlock(void) {
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_mmap_lock);
#else
    (void)pthread_rwlock_wrlock(&g_mmap_lock);
#endif
}

static void msys_mmap_wrunlock(void) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(&g_mmap_lock);
#else
    (void)pthread_rwlock_unlock(&g_mmap_lock);
#endif
}

static void msys_mmap_active_inc(void) {
#ifdef _WIN32
    (void)InterlockedIncrement(&g_mmap_active_count);
#else
    (void)__atomic_fetch_add(&g_mmap_active_count, 1u, __ATOMIC_RELEASE);
#endif
}

static void msys_mmap_active_dec(void) {
#ifdef _WIN32
    (void)InterlockedDecrement(&g_mmap_active_count);
#else
    (void)__atomic_fetch_sub(&g_mmap_active_count, 1u, __ATOMIC_RELEASE);
#endif
}

static int msys_mmap_has_active(void) {
#ifdef _WIN32
    return InterlockedCompareExchange(&g_mmap_active_count, 0, 0) > 0;
#else
    return __atomic_load_n(&g_mmap_active_count, __ATOMIC_ACQUIRE) > 0u;
#endif
}

/* Error code -6 indicates an unrepresentable mapping length exceeding
 * min(INT64_MAX, SIZE_MAX). Pack-specific verification limits (such as the
 * 128 MiB .clot cap) are enforced by the runtime layer. */
static int msys_mmap_len_fits_address_space(uint64_t file_len) {
    if (file_len > MSYS_MMAP_MAX_BYTES) return 0;
#if UINT64_MAX > SIZE_MAX
    if (file_len > (uint64_t)SIZE_MAX) return 0;
#endif
    return 1;
}

static uint64_t msys_mmap_next_gen(uint64_t gen) {
    uint64_t next = gen + 1u;
    return next == 0u ? 1u : next;
}

static void msys_mmap_unmap_detached(MsysMmapSlot *m) {
    if (!m) return;
#ifdef _WIN32
    if (m->addr) (void)UnmapViewOfFile(m->addr);
    if (m->map_handle && m->map_handle != INVALID_HANDLE_VALUE) (void)CloseHandle(m->map_handle);
    if (m->file_handle && m->file_handle != INVALID_HANDLE_VALUE) (void)CloseHandle(m->file_handle);
#else
    if (m->addr && m->addr != MAP_FAILED && m->len > 0u) {
        (void)munmap(m->addr, (size_t)m->len);
    }
#endif
    memset(m, 0, sizeof(*m));
}

static void msys_mmap_detach_locked(uint32_t slot, MsysMmapSlot *out) {
    MsysMmapSlot *m = &g_maps[slot];
    *out = *m;
    if (m->addr != NULL) {
        msys_mmap_active_dec();
    }
    uint64_t next_gen = msys_mmap_next_gen(m->gen);
    memset(m, 0, sizeof(*m));
    m->gen = next_gen;
    if (slot + 1u == g_mmap_high_water) {
        while (g_mmap_high_water > 0u && g_maps[g_mmap_high_water - 1u].addr == NULL) {
            g_mmap_high_water--;
        }
    }
}

void msys_mmap_close(uint32_t slot) {
    if (slot >= MSYS_MMAP_MAX_SLOTS) return;
    MsysMmapSlot old;
    msys_mmap_wrlock();
    msys_mmap_detach_locked(slot, &old);
    msys_mmap_wrunlock();
    msys_mmap_unmap_detached(&old);
}

int64_t msys_mmap_open_ex(uint32_t slot, const uint8_t *path, size_t path_len, uint64_t *gen_out) {
    if (gen_out) *gen_out = 0u;
    if (slot >= MSYS_MMAP_MAX_SLOTS || !path || path_len == 0u || path_len >= MSYS_MMAP_PATH_CAP) {
        return -1;
    }
    char cpath[MSYS_MMAP_PATH_CAP];
    for (size_t i = 0u; i < path_len; i++) {
        if (path[i] == 0u) return -1;
        cpath[i] = (char)path[i];
    }
    cpath[path_len] = '\0';

#ifdef _WIN32
    wchar_t wpath[MSYS_MMAP_PATH_CAP];
    if (MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, cpath, -1, wpath, (int)MSYS_MMAP_PATH_CAP) <= 0) {
        return -1;
    }
    msys_mmap_close(slot);
    HANDLE fh = CreateFileW(
        wpath, GENERIC_READ,
        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL
    );
    if (fh == INVALID_HANDLE_VALUE) return -2;
    if (GetFileType(fh) != FILE_TYPE_DISK) {
        (void)CloseHandle(fh);
        return -3;
    }
    LARGE_INTEGER sz;
    if (!GetFileSizeEx(fh, &sz) || sz.QuadPart < 0) {
        (void)CloseHandle(fh);
        return -3;
    }
    uint64_t file_len = (uint64_t)sz.QuadPart;
    if (file_len == 0u) {
        (void)CloseHandle(fh);
        return 0;
    }
    if (!msys_mmap_len_fits_address_space(file_len)) {
        (void)CloseHandle(fh);
        return -6;
    }
    uint64_t map_offset = 0u;
    DWORD size_hi = (DWORD)(file_len >> 32);
    DWORD size_lo = (DWORD)(file_len & 0xFFFFFFFFu);
    HANDLE mh = CreateFileMappingW(fh, NULL, PAGE_READONLY, size_hi, size_lo, NULL);
    if (!mh) {
        (void)CloseHandle(fh);
        return -4;
    }
    DWORD off_hi = (DWORD)(map_offset >> 32);
    DWORD off_lo = (DWORD)(map_offset & 0xFFFFFFFFu);
    void *view = MapViewOfFile(mh, FILE_MAP_READ, off_hi, off_lo, (SIZE_T)file_len);
    if (!view) {
        (void)CloseHandle(mh);
        (void)CloseHandle(fh);
        return -5;
    }
    MsysMmapSlot raced;
    msys_mmap_wrlock();
    msys_mmap_detach_locked(slot, &raced);
    g_maps[slot].file_handle = fh;
    g_maps[slot].map_handle = mh;
    g_maps[slot].addr = view;
    g_maps[slot].len = file_len;
    if (g_maps[slot].gen == 0u) g_maps[slot].gen = 1u;
    if (gen_out) *gen_out = g_maps[slot].gen;
    if (slot + 1u > g_mmap_high_water) g_mmap_high_water = slot + 1u;
    msys_mmap_widen_locked(&g_maps[slot]);
    msys_mmap_active_inc();
    msys_mmap_wrunlock();
    msys_mmap_unmap_detached(&raced);
    return (int64_t)file_len;
#else
    msys_mmap_close(slot);
    int fd = open(cpath, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return -2;
    struct stat st;
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size < 0) {
        (void)close(fd);
        return -3;
    }
    uint64_t file_len = (uint64_t)st.st_size;
    if (file_len == 0u) {
        (void)close(fd);
        return 0;
    }
    if (!msys_mmap_len_fits_address_space(file_len)) {
        (void)close(fd);
        return -6;
    }
    void *view = mmap(NULL, (size_t)file_len, PROT_READ, MAP_PRIVATE, fd, (off_t)0);
    (void)close(fd);
    if (view == MAP_FAILED || view == NULL) return -5;
    MsysMmapSlot raced;
    msys_mmap_wrlock();
    msys_mmap_detach_locked(slot, &raced);
    g_maps[slot].addr = view;
    g_maps[slot].len = file_len;
    if (g_maps[slot].gen == 0u) g_maps[slot].gen = 1u;
    if (gen_out) *gen_out = g_maps[slot].gen;
    if (slot + 1u > g_mmap_high_water) g_mmap_high_water = slot + 1u;
    msys_mmap_widen_locked(&g_maps[slot]);
    msys_mmap_active_inc();
    msys_mmap_wrunlock();
    msys_mmap_unmap_detached(&raced);
    return (int64_t)file_len;
#endif
}

int64_t msys_mmap_open(uint32_t slot, const uint8_t *path, size_t path_len) {
    return msys_mmap_open_ex(slot, path, path_len, NULL);
}

uint64_t msys_mmap_addr(uint32_t slot) {
    if (slot >= MSYS_MMAP_MAX_SLOTS) return 0u;
    msys_mmap_rdlock();
    void *addr = g_maps[slot].addr;
    msys_mmap_rdunlock();
    return addr ? (uint64_t)(uintptr_t)addr : 0u;
}

uint64_t msys_mmap_len(uint32_t slot) {
    if (slot >= MSYS_MMAP_MAX_SLOTS) return 0u;
    msys_mmap_rdlock();
    uint64_t len = g_maps[slot].addr ? g_maps[slot].len : 0u;
    msys_mmap_rdunlock();
    return len;
}

/* Returns the active non-zero mapping generation for slot, or 0 if closed. */
uint64_t msys_mmap_gen(uint32_t slot) {
    if (slot >= MSYS_MMAP_MAX_SLOTS) return 0u;
    msys_mmap_rdlock();
    uint64_t gen = g_maps[slot].addr ? g_maps[slot].gen : 0u;
    msys_mmap_rdunlock();
    return gen;
}

/* Atomically snapshots (addr, len, gen) for slot under one shared lock.
 * Returns 1 if slot holds an active mapping, 0 otherwise. */
int32_t msys_mmap_info(uint32_t slot, uint64_t *addr_out, uint64_t *len_out, uint64_t *gen_out) {
    if (addr_out) *addr_out = 0u;
    if (len_out) *len_out = 0u;
    if (gen_out) *gen_out = 0u;
    if (slot >= MSYS_MMAP_MAX_SLOTS) return 0;
    msys_mmap_rdlock();
    const MsysMmapSlot *m = &g_maps[slot];
    int32_t active = (m->addr != NULL && m->gen != 0u) ? 1 : 0;
    if (active) {
        if (addr_out) *addr_out = (uint64_t)(uintptr_t)m->addr;
        if (len_out) *len_out = m->len;
        if (gen_out) *gen_out = m->gen;
    }
    msys_mmap_rdunlock();
    return active;
}

/* Generation-checked copy from a mapped slot under one shared read lock.
 * Prevents concurrent close/remap from unmapping or reusing pages mid-copy.
 * Returns bytes copied (>= 0), or -1 (bad args), -2 (closed or stale gen),
 * -3 (offset/length out of bounds). */
int64_t msys_mmap_copy(uint32_t slot, uint64_t gen, uint64_t offset, uint8_t *dst, size_t dst_len) {
    if (slot >= MSYS_MMAP_MAX_SLOTS || gen == 0u || (!dst && dst_len > 0u)) return -1;
    if ((uint64_t)dst_len > MSYS_MMAP_MAX_BYTES) return -1;
    msys_mmap_rdlock();
    const MsysMmapSlot *m = &g_maps[slot];
    if (!m->addr || m->gen != gen) {
        msys_mmap_rdunlock();
        return -2;
    }
    if (offset > m->len || (uint64_t)dst_len > m->len - offset) {
        msys_mmap_rdunlock();
        return -3;
    }
    if (dst_len > 0u) {
        const uint8_t *src = (const uint8_t *)m->addr + (size_t)offset;
        memmove(dst, src, dst_len);
    }
    msys_mmap_rdunlock();
    return (int64_t)dst_len;
}

/* Generation-checked raw-destination copy from a mapped slot under one shared
 * read lock. Returns bytes copied (>= 0), or -1 (bad args), -2 (closed or stale
 * gen), -3 (offset/length out of bounds). dst_addr may be 0 only when dst_len == 0. */
int64_t msys_mmap_copy_to(uint32_t slot, uint64_t gen, uint64_t offset, uint64_t dst_addr, uint64_t dst_len) {
    if (slot >= MSYS_MMAP_MAX_SLOTS || gen == 0u || dst_len > MSYS_MMAP_MAX_BYTES) return -1;
    if (dst_len > 0u && (dst_addr == 0u || (uint64_t)(uintptr_t)dst_addr != dst_addr)) return -1;
    msys_mmap_rdlock();
    const MsysMmapSlot *m = &g_maps[slot];
    if (!m->addr || m->gen != gen) {
        msys_mmap_rdunlock();
        return -2;
    }
    if (offset > m->len || dst_len > m->len - offset) {
        msys_mmap_rdunlock();
        return -3;
    }
    if (dst_len > 0u) {
        memmove((void *)(uintptr_t)dst_addr, (const uint8_t *)m->addr + (size_t)offset, (size_t)dst_len);
    }
    msys_mmap_rdunlock();
    return (int64_t)dst_len;
}

/* Raw copy helper for separately owned memory. When src_addr falls inside an
 * active mapped slot, holds the shared table lock across the copy. Concurrent
 * callers reading mapped files should use msys_mmap_copy with (slot, gen) so
 * lookup and copy share one lock without a unmap-before-lock gap. */
void msys_mem_copy(uint64_t src_addr, uint8_t *dst, size_t dst_len) {
    if (src_addr == 0u || (uint64_t)(uintptr_t)src_addr != src_addr || !dst || dst_len == 0u) return;
    uintptr_t src_u = (uintptr_t)src_addr;
    if (msys_mmap_has_active() && msys_mmap_may_contain(src_addr)) {
        /* Hold the shared table lock while copying from an active mapped range
         * so a concurrent msys_mmap_close cannot unmap pages mid-copy. */
        msys_mmap_rdlock();
        uint32_t hw = g_mmap_high_water;
        for (uint32_t i = 0u; i < hw; i++) {
            void *base = g_maps[i].addr;
            uint64_t mlen = g_maps[i].len;
            if (!base || mlen == 0u) continue;
            uintptr_t base_u = (uintptr_t)base;
            if (src_u >= base_u && (uint64_t)(src_u - base_u) < mlen) {
                uint64_t off = (uint64_t)(src_u - base_u);
                if ((uint64_t)dst_len <= mlen - off) {
                    memmove(dst, (const void *)src_u, dst_len);
                }
                msys_mmap_rdunlock();
                return;
            }
        }
        msys_mmap_rdunlock();
    }
    memmove(dst, (const void *)src_u, dst_len);
}

void msys_mem_write(uint64_t dst_addr, const uint8_t *src, size_t src_len) {
    if (dst_addr == 0u || (uint64_t)(uintptr_t)dst_addr != dst_addr || !src || src_len == 0u) return;
    memmove((void *)(uintptr_t)dst_addr, src, src_len);
}

/* Invokes a host-registered synchronous FFM upcall on the calling thread:
 *   int32_t (*fn)(int32_t op, uint64_t in_addr, int32_t in_len, uint64_t out_addr, int32_t out_cap)
 * Bounded to 1 MiB per buffer; returns -1 when unbound or out of bounds. */
int32_t msys_host_sync_call(
    uint64_t fn_addr,
    uint32_t op,
    const uint8_t *in_ptr,
    size_t in_len,
    uint8_t *out_ptr,
    size_t out_cap
) {
    const size_t max_bytes = 1024u * 1024u;
    if (fn_addr == 0u || (uint64_t)(uintptr_t)fn_addr != fn_addr) return -1;
    if (in_len > max_bytes || out_cap > max_bytes) return -1;
    if (in_len > 0u && in_ptr == NULL) return -1;
    if (out_cap > 0u && out_ptr == NULL) return -1;
    typedef int32_t (*msys_sync_fn_t)(int32_t, uint64_t, int32_t, uint64_t, int32_t);
    msys_sync_fn_t fn = NULL;
    uintptr_t raw = (uintptr_t)fn_addr;
    memcpy(&fn, &raw, sizeof(fn));
    if (fn == NULL) return -1;
    uint64_t in_addr = in_len > 0u ? (uint64_t)(uintptr_t)in_ptr : 0u;
    uint64_t out_addr = out_cap > 0u ? (uint64_t)(uintptr_t)out_ptr : 0u;
    msys_stack_probe_upcall();
    return fn((int32_t)op, in_addr, (int32_t)in_len, out_addr, (int32_t)out_cap);
}

/* Acquire-ordered atomic 64-bit load from an 8-byte-aligned address.
 * Uses only read-only loads so it is safe on read-only mapped pages.
 * Fails closed by returning 0 when addr is null, misaligned, or unrepresentable. */
uint64_t msys_atomic_load_u64_acq(uint64_t addr) {
    if (addr == 0u || (addr & 7u) != 0u || (uint64_t)(uintptr_t)addr != addr) return 0u;
#if !defined(__STDC_NO_ATOMICS__)
    return atomic_load_explicit(
        (_Atomic uint64_t *)(void *)(uintptr_t)addr,
        memory_order_acquire
    );
#elif defined(__GNUC__) || defined(__clang__)
    return __atomic_load_n((const uint64_t *)(const void *)(uintptr_t)addr, __ATOMIC_ACQUIRE);
#elif defined(_WIN64)
    return (uint64_t)ReadAcquire64((LONG64 const volatile *)(const void *)(uintptr_t)addr);
#elif defined(_WIN32)
    /* Do not fall back to InterlockedCompareExchange64: it issues a write-capable
     * RMW that faults on read-only mmap pages. Marrow targets 64-bit ABIs
     * (Windows x86_64, macOS arm64, Linux x86_64). */
#error "32-bit Windows without <stdatomic.h> or __atomic_load_n lacks a read-only 64-bit acquire load"
#else
#error "C11 atomics or platform acquire/release 64-bit intrinsics required"
#endif
}

/* Release-ordered atomic 64-bit store to an 8-byte-aligned address.
 * Fails closed as a no-op when addr is null, misaligned, or unrepresentable. */
void msys_atomic_store_u64_rel(uint64_t addr, uint64_t val) {
    if (addr == 0u || (addr & 7u) != 0u || (uint64_t)(uintptr_t)addr != addr) return;
#if !defined(__STDC_NO_ATOMICS__)
    atomic_store_explicit(
        (_Atomic uint64_t *)(void *)(uintptr_t)addr,
        val,
        memory_order_release
    );
#elif defined(_WIN32)
#if defined(_WIN64)
    WriteRelease64((LONG64 volatile *)(void *)(uintptr_t)addr, (LONG64)val);
#else
    (void)InterlockedExchange64((LONG64 volatile *)(void *)(uintptr_t)addr, (LONG64)val);
#endif
#elif defined(__GNUC__) || defined(__clang__)
    __atomic_store_n((uint64_t *)(void *)(uintptr_t)addr, val, __ATOMIC_RELEASE);
#else
#error "C11 atomics or platform acquire/release 64-bit intrinsics required"
#endif
}
