// Async, symlink-refusing, CRC-32-checked sharded per-world mod cache (MCH1)
// for marrow.Cache (SVC 16) and `marrow cache list|clear`.
//
// Layout: <game_dir>/.marrow/mod-cache/<safe_mod_id>/<world_key>/s00.mch..sff.mch
// plus human-readable meta.txt. Stored outside saves/ so world backups stay
// small and local and remote worlds share one path layout.
//
// Record (32-byte LE header + payload):
//   [magic: u32 (0x3148434D "MCH1"), crc32: u32, ns: u64, key: u64,
//    val_len: u32 (0xFFFFFFFF = tombstone), flags: u32 (0), payload[val_len]]
// crc32 is IEEE 802.3 CRC-32 over header bytes [8..32) followed by payload.

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#if defined(__linux__) && !defined(_FILE_OFFSET_BITS)
#define _FILE_OFFSET_BITS 64
#endif

#include <limits.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#if !defined(_WIN32_WINNT) || _WIN32_WINNT < 0x0600
#undef _WIN32_WINNT
#define _WIN32_WINNT 0x0600
#endif
#include <process.h>
#include <windows.h>
typedef SRWLOCK mc_mutex_t;
typedef CONDITION_VARIABLE mc_cond_t;
typedef HANDLE mc_thread_t;
#define MC_MUTEX_INIT SRWLOCK_INIT
#define MC_COND_INIT CONDITION_VARIABLE_INIT
#else
#include <dirent.h>
#include <errno.h>
#include <stdio.h>
#include <fcntl.h>
#include <pthread.h>
#if defined(__APPLE__)
#include <pthread/qos.h>
#else
#include <sys/resource.h>
#endif
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <time.h>
#include <unistd.h>
typedef pthread_mutex_t mc_mutex_t;
typedef pthread_cond_t mc_cond_t;
typedef pthread_t mc_thread_t;
#define MC_MUTEX_INIT PTHREAD_MUTEX_INITIALIZER
#define MC_COND_INIT PTHREAD_COND_INITIALIZER
#endif

// ---------------------------------------------------------------------------
// Constants & status codes (matching marrow.Cache in packages/sdk)
// ---------------------------------------------------------------------------

#define MC_MAGIC 0x3148434Du
#define MC_REC_HDR_BYTES 32u
#define MC_TOMBSTONE_LEN 0xFFFFFFFFu
#define MC_SHARD_COUNT 256u

#define MC_MAX_ENTRY_BYTES (4u * 1024u * 1024u)
#define MC_COMPACT_MIN_DEAD (4ULL * 1024ULL * 1024ULL)
#define MC_DEFAULT_MOD_QUOTA (1024ULL * 1024ULL * 1024ULL)
#define MC_DEFAULT_TOTAL_QUOTA (4ULL * 1024ULL * 1024ULL * 1024ULL)
#define MC_MAX_QUOTA_BYTES (64ULL * 1024ULL * 1024ULL * 1024ULL)
#define MC_DEFAULT_MIN_FREE (2ULL * 1024ULL * 1024ULL * 1024ULL)
#define MC_MAX_PENDING_OPS 512u
#define MC_MAX_UNPOLLED_DONE 4096u
#define MC_MAX_UNCLAIMED_BYTES (64ULL * 1024ULL * 1024ULL)
#define MC_MAX_PENDING_PUT_BYTES (128ULL * 1024ULL * 1024ULL)
#define MC_WORKER_STACK_BYTES (4u * 1024u * 1024u)
#define MC_IO_SCRATCH_BYTES 65536u
#define MC_MAX_MOD_SLOTS 1024u

#define MC_MAX_GAME_DIR 3072u
#define MC_MAX_MOD_ID 64u
#define MC_WORLD_KEY_LEN 32u
#define MC_WPATH_CAP 4352u
#define MC_MAX_DIR_SCAN 65536u

#define MC_OP_GET 1u
#define MC_OP_PUT 2u
#define MC_OP_DELETE 3u
#define MC_OP_CLEAR 7u
#define MC_OP_FLUSH 8u
#define MC_OP_FLAG_HAS_NS (1u << 8u)

#define MC_STATUS_OK 0u
#define MC_STATUS_NOT_FOUND 1u
#define MC_STATUS_QUOTA 2u
#define MC_STATUS_DISK_LOW 3u
#define MC_STATUS_IO_ERR 4u
#define MC_STATUS_CORRUPT 5u
#define MC_STATUS_NO_WORLD 6u

#define MC_STATS_FLAG_ACTIVE (1u << 0u)
#define MC_STATS_FLAG_DISK_LOW (1u << 1u)

#define MC_DONE_WIRE_BYTES 24u
#define MC_STATS_WIRE_BYTES 56u

#define MC_TAKE_MISSING (-1)
#define MC_TAKE_TOO_SMALL (-4)

// Internal filesystem error codes (matching files_ro.c).
#define MC_FS_OK 0
#define MC_FS_NOT_FOUND (-1)
#define MC_FS_BAD_PATH (-2)
#define MC_FS_TOO_LARGE (-3)
#define MC_FS_SYMLINK (-4)
#define MC_FS_IO (-5)
#define MC_FS_NOT_DIR (-6)
#define MC_FS_NOT_FILE (-7)

// Handle table (generation-tagged, matching worker_pool.c).
#define MC_SLOT_BITS 6u
#define MC_MAX_STORES (1u << MC_SLOT_BITS)
#define MC_SLOT_MASK (MC_MAX_STORES - 1u)
#define MC_ALIGN_BITS 3u
#define MC_ALIGN_MASK ((1ULL << MC_ALIGN_BITS) - 1ULL)
#define MC_GEN_SHIFT (MC_SLOT_BITS + MC_ALIGN_BITS)
#define MC_GEN_MASK (UINT64_MAX >> MC_GEN_SHIFT)

// ---------------------------------------------------------------------------
// Endian, hashing, CRC-32, and formatting helpers
// ---------------------------------------------------------------------------

static void mc_put_u16_le(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xFFu);
    p[1] = (uint8_t)((v >> 8u) & 0xFFu);
}

static void mc_put_u32_le(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xFFu);
    p[1] = (uint8_t)((v >> 8u) & 0xFFu);
    p[2] = (uint8_t)((v >> 16u) & 0xFFu);
    p[3] = (uint8_t)((v >> 24u) & 0xFFu);
}

static void mc_put_u64_le(uint8_t *p, uint64_t v) {
    for (size_t i = 0u; i < 8u; i++) {
        p[i] = (uint8_t)((v >> (i * 8u)) & 0xFFu);
    }
}

static uint32_t mc_get_u32_le(const uint8_t *p) {
    return (uint32_t)p[0]
        | ((uint32_t)p[1] << 8u)
        | ((uint32_t)p[2] << 16u)
        | ((uint32_t)p[3] << 24u);
}

static uint64_t mc_get_u64_le(const uint8_t *p) {
    uint64_t v = 0u;
    for (size_t i = 0u; i < 8u; i++) {
        v |= ((uint64_t)p[i]) << (i * 8u);
    }
    return v;
}

static uint64_t mc_splitmix64(uint64_t x) {
    x += 0x9E3779B97F4A7C15ULL;
    x = (x ^ (x >> 30u)) * 0xBF58476D1CE4E5B9ULL;
    x = (x ^ (x >> 27u)) * 0x94D049BB133111EBULL;
    return x ^ (x >> 31u);
}

static uint8_t mc_shard_of(uint64_t ns, uint64_t key) {
    return (uint8_t)(mc_splitmix64(ns ^ key) & 0xFFu);
}

static uint64_t mc_key_hash(uint64_t ns, uint64_t key) {
    return mc_splitmix64(ns ^ mc_splitmix64(key));
}

static const uint32_t g_mc_crc32_tab[16] = {
    0x00000000u, 0x1DB71064u, 0x3B6E20C8u, 0x26D930ACu,
    0x76DC4190u, 0x6B6B51F4u, 0x4DB26158u, 0x5005713Cu,
    0xEDB88320u, 0xF00F9344u, 0xD6D6A3E8u, 0xCB61B38Cu,
    0x9B64C2B0u, 0x86D3D2D4u, 0xA00AE278u, 0xBDBDF21Cu
};

static uint32_t mc_crc32_update(uint32_t state, const uint8_t *data, size_t n) {
    uint32_t c = state;
    for (size_t i = 0u; i < n; i++) {
        c ^= (uint32_t)data[i];
        c = g_mc_crc32_tab[c & 0x0Fu] ^ (c >> 4u);
        c = g_mc_crc32_tab[c & 0x0Fu] ^ (c >> 4u);
    }
    return c;
}

static uint32_t mc_record_crc(const uint8_t hdr[MC_REC_HDR_BYTES], const uint8_t *payload, size_t plen) {
    uint32_t c = 0xFFFFFFFFu;
    c = mc_crc32_update(c, hdr + 8u, MC_REC_HDR_BYTES - 8u);
    if (plen > 0u && payload != NULL) {
        c = mc_crc32_update(c, payload, plen);
    }
    return c ^ 0xFFFFFFFFu;
}

static size_t mc_fmt_u64(char buf[24], uint64_t v) {
    char tmp[24];
    size_t n = 0u;
    do {
        tmp[n++] = (char)('0' + (v % 10ULL));
        v /= 10ULL;
    } while (v > 0u);
    for (size_t i = 0u; i < n; i++) {
        buf[i] = tmp[n - 1u - i];
    }
    buf[n] = '\0';
    return n;
}

static void mc_shard_name(uint8_t shard, int is_tmp, char out[16]) {
    static const char hex[17] = "0123456789abcdef";
    out[0] = 's';
    out[1] = hex[(shard >> 4u) & 0x0Fu];
    out[2] = hex[shard & 0x0Fu];
    out[3] = '.';
    out[4] = 'm';
    out[5] = 'c';
    out[6] = 'h';
    if (is_tmp) {
        out[7] = '.';
        out[8] = 't';
        out[9] = 'm';
        out[10] = 'p';
        out[11] = '\0';
    } else {
        out[7] = '\0';
    }
}

static int mc_hex_val_lower(uint8_t c) {
    if (c >= (uint8_t)'0' && c <= (uint8_t)'9') return (int)(c - (uint8_t)'0');
    if (c >= (uint8_t)'a' && c <= (uint8_t)'f') return (int)(c - (uint8_t)'a') + 10;
    return -1;
}

// Returns 1 if name is "sXX.mch" (sets *shard_out), 0 otherwise.
static int mc_parse_shard_name(const char *name, size_t n, uint8_t *shard_out) {
    if (n != 7u || name[0] != 's') return 0;
    int hi = mc_hex_val_lower((uint8_t)name[1]);
    int lo = mc_hex_val_lower((uint8_t)name[2]);
    if (hi < 0 || lo < 0) return 0;
    if (memcmp(name + 3u, ".mch", 4u) != 0) return 0;
    if (shard_out) *shard_out = (uint8_t)((hi << 4) | lo);
    return 1;
}

// Returns 1 if name is "sXX.mch", "sXX.mch.tmp", "meta.txt", or "meta.txt.tmp".
static int mc_is_managed_cache_file(const char *name, size_t n, int *is_shard_out) {
    if (is_shard_out) *is_shard_out = 0;
    if (mc_parse_shard_name(name, n, NULL)) {
        if (is_shard_out) *is_shard_out = 1;
        return 1;
    }
    if (n == 11u && mc_parse_shard_name(name, 7u, NULL) && memcmp(name + 7u, ".tmp", 4u) == 0) {
        return 1;
    }
    if (n == 8u && memcmp(name, "meta.txt", 8u) == 0) return 1;
    if (n == 12u && memcmp(name, "meta.txt.tmp", 12u) == 0) return 1;
    return 0;
}

static uint64_t mc_sat_add(uint64_t a, uint64_t b) {
    return (a > UINT64_MAX - b) ? UINT64_MAX : (a + b);
}

static uint64_t mc_sat_sub(uint64_t a, uint64_t b) {
    return (a > b) ? (a - b) : 0u;
}

// ---------------------------------------------------------------------------
// Strict identifier and path validation (matching files_ro.c)
// ---------------------------------------------------------------------------

static uint8_t mc_ascii_lower(uint8_t c) {
    return (c >= (uint8_t)'A' && c <= (uint8_t)'Z') ? (uint8_t)(c + 32u) : c;
}

static int mc_is_valid_utf8(const uint8_t *s, size_t n) {
    size_t i = 0u;
    while (i < n) {
        uint8_t b0 = s[i];
        if (b0 < 0x80u) {
            i += 1u;
        } else if (b0 >= 0xC2u && b0 <= 0xDFu) {
            if (i + 1u >= n || (s[i + 1u] & 0xC0u) != 0x80u) return 0;
            i += 2u;
        } else if (b0 >= 0xE0u && b0 <= 0xEFu) {
            if (i + 2u >= n) return 0;
            uint8_t b1 = s[i + 1u];
            uint8_t b2 = s[i + 2u];
            if ((b1 & 0xC0u) != 0x80u || (b2 & 0xC0u) != 0x80u) return 0;
            if (b0 == 0xE0u && b1 < 0xA0u) return 0;
            if (b0 == 0xEDu && b1 >= 0xA0u) return 0;
            i += 3u;
        } else if (b0 >= 0xF0u && b0 <= 0xF4u) {
            if (i + 3u >= n) return 0;
            uint8_t b1 = s[i + 1u];
            uint8_t b2 = s[i + 2u];
            uint8_t b3 = s[i + 3u];
            if ((b1 & 0xC0u) != 0x80u || (b2 & 0xC0u) != 0x80u || (b3 & 0xC0u) != 0x80u) return 0;
            if (b0 == 0xF0u && b1 < 0x90u) return 0;
            if (b0 == 0xF4u && b1 >= 0x90u) return 0;
            i += 4u;
        } else {
            return 0;
        }
    }
    return 1;
}

static int mc_has_ctrl(const uint8_t *s, size_t n) {
    for (size_t i = 0u; i < n; i++) {
        if (s[i] < 0x20u || s[i] == 0x7Fu) return 1;
    }
    return 0;
}

static int mc_eq_ci(const uint8_t *s, size_t n, const char *lit, size_t lit_n) {
    if (n != lit_n) return 0;
    for (size_t i = 0u; i < n; i++) {
        if (mc_ascii_lower(s[i]) != (uint8_t)lit[i]) return 0;
    }
    return 1;
}

static int mc_is_win_reserved(const uint8_t *seg, size_t n) {
    size_t stem = 0u;
    while (stem < n && seg[stem] != (uint8_t)'.') stem++;
    while (stem > 0u && seg[stem - 1u] == (uint8_t)' ') stem--;
    if (stem == 3u) {
        return mc_eq_ci(seg, 3u, "con", 3u)
            || mc_eq_ci(seg, 3u, "prn", 3u)
            || mc_eq_ci(seg, 3u, "aux", 3u)
            || mc_eq_ci(seg, 3u, "nul", 3u);
    }
    if (stem == 4u && seg[3u] >= (uint8_t)'1' && seg[3u] <= (uint8_t)'9') {
        return mc_eq_ci(seg, 3u, "com", 3u)
            || mc_eq_ci(seg, 3u, "lpt", 3u);
    }
    if (stem == 6u) return mc_eq_ci(seg, 6u, "conin$", 6u);
    if (stem == 7u) return mc_eq_ci(seg, 7u, "conout$", 7u);
    return 0;
}

static int mc_valid_mod_id(const uint8_t *id, size_t n) {
    if (!id || n == 0u || n > MC_MAX_MOD_ID) return 0;
    if (id[0u] == (uint8_t)'-') return 0;
    for (size_t i = 0u; i < n; i++) {
        uint8_t c = id[i];
        int ok = (c >= (uint8_t)'a' && c <= (uint8_t)'z')
            || (c >= (uint8_t)'0' && c <= (uint8_t)'9')
            || c == (uint8_t)'_'
            || c == (uint8_t)'-';
        if (!ok) return 0;
    }
    if (n == 6u && memcmp(id, "marrow", 6u) == 0) return 0;
    if (mc_is_win_reserved(id, n)) return 0;
    return 1;
}

static int mc_valid_world_key(const uint8_t *wk, size_t n) {
    if (!wk || n != MC_WORLD_KEY_LEN) return 0;
    int any_nz = 0;
    for (size_t i = 0u; i < n; i++) {
        int hv = mc_hex_val_lower(wk[i]);
        if (hv < 0) return 0;
        if (hv != 0) any_nz = 1;
    }
    return any_nz;
}

static int mc_valid_game_dir(const uint8_t *gdir, size_t n) {
    if (n == 0u) return MC_FS_NOT_FOUND;
    if (!gdir || n > MC_MAX_GAME_DIR) return MC_FS_BAD_PATH;
    if (mc_has_ctrl(gdir, n) || !mc_is_valid_utf8(gdir, n)) return MC_FS_BAD_PATH;
    return MC_FS_OK;
}

// ---------------------------------------------------------------------------
// Synchronization helpers
// ---------------------------------------------------------------------------

static int mc_mutex_init(mc_mutex_t *m) {
#ifdef _WIN32
    InitializeSRWLock(m);
    return 1;
#else
    return pthread_mutex_init(m, NULL) == 0;
#endif
}

static void mc_mutex_destroy(mc_mutex_t *m) {
#ifdef _WIN32
    (void)m;
#else
    (void)pthread_mutex_destroy(m);
#endif
}

static void mc_mutex_lock(mc_mutex_t *m) {
#ifdef _WIN32
    AcquireSRWLockExclusive(m);
#else
    (void)pthread_mutex_lock(m);
#endif
}

static void mc_mutex_unlock(mc_mutex_t *m) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(m);
#else
    (void)pthread_mutex_unlock(m);
#endif
}

static int mc_cond_init(mc_cond_t *c) {
#ifdef _WIN32
    InitializeConditionVariable(c);
    return 1;
#else
    return pthread_cond_init(c, NULL) == 0;
#endif
}

static void mc_cond_destroy(mc_cond_t *c) {
#ifdef _WIN32
    (void)c;
#else
    (void)pthread_cond_destroy(c);
#endif
}

static void mc_cond_wait(mc_cond_t *c, mc_mutex_t *m) {
#ifdef _WIN32
    (void)SleepConditionVariableSRW(c, m, INFINITE, 0u);
#else
    (void)pthread_cond_wait(c, m);
#endif
}

static void mc_cond_signal(mc_cond_t *c) {
#ifdef _WIN32
    WakeConditionVariable(c);
#else
    (void)pthread_cond_signal(c);
#endif
}

static void mc_cond_broadcast(mc_cond_t *c) {
#ifdef _WIN32
    WakeAllConditionVariable(c);
#else
    (void)pthread_cond_broadcast(c);
#endif
}

// Returns 1 if woken (or spurious), 0 on timeout.
static int mc_cond_wait_ms(mc_cond_t *c, mc_mutex_t *m, uint32_t wait_ms) {
#ifdef _WIN32
    if (SleepConditionVariableSRW(c, m, (DWORD)wait_ms, 0u)) return 1;
    return GetLastError() == ERROR_TIMEOUT ? 0 : 1;
#else
    struct timespec ts;
    if (clock_gettime(CLOCK_REALTIME, &ts) != 0) return 0;
    uint64_t add_sec = (uint64_t)wait_ms / 1000ULL;
    uint64_t add_nsec = ((uint64_t)wait_ms % 1000ULL) * 1000000ULL;
    uint64_t nsec = (uint64_t)ts.tv_nsec + add_nsec;
    ts.tv_sec += (time_t)(add_sec + nsec / 1000000000ULL);
    ts.tv_nsec = (long)(nsec % 1000000000ULL);
    int r = pthread_cond_timedwait(c, m, &ts);
    return r == ETIMEDOUT ? 0 : 1;
#endif
}

static uint64_t mc_now_ms(void) {
#ifdef _WIN32
    return (uint64_t)GetTickCount64();
#else
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0u;
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)ts.tv_nsec / 1000000ULL;
#endif
}

// ---------------------------------------------------------------------------
// Cross-platform symlink-refusing directory and file primitives
// ---------------------------------------------------------------------------

typedef struct McListRow {
    char mod_id[MC_MAX_MOD_ID + 1u];
    char world_key[MC_WORLD_KEY_LEN + 1u];
    uint32_t shard_count;
    uint64_t shard_bytes;
    uint64_t total_bytes;
} McListRow;

typedef struct McListVec {
    McListRow *items;
    size_t len;
    size_t cap;
} McListVec;

static int mc_list_push(McListVec *v, const McListRow *row) {
    if (v->len >= MC_MAX_DIR_SCAN) return 0;
    if (v->len == v->cap) {
        size_t ncap = v->cap == 0u ? 16u : v->cap * 2u;
        if (ncap > MC_MAX_DIR_SCAN) ncap = MC_MAX_DIR_SCAN;
        McListRow *ni = (McListRow *)realloc(v->items, ncap * sizeof(McListRow));
        if (!ni) return 0;
        v->items = ni;
        v->cap = ncap;
    }
    v->items[v->len++] = *row;
    return 1;
}

static int mc_list_cmp(const void *a, const void *b) {
    const McListRow *ra = (const McListRow *)a;
    const McListRow *rb = (const McListRow *)b;
    int cm = strcmp(ra->mod_id, rb->mod_id);
    if (cm != 0) return cm;
    return strcmp(ra->world_key, rb->world_key);
}

#ifdef _WIN32

typedef struct McDir {
    HANDLE h;
    wchar_t *wpath;
    size_t wlen;
    wchar_t *final_path;
    size_t final_len;
    wchar_t *scratch;
} McDir;

typedef struct McFile {
    HANDLE h;
} McFile;

static int mc_win_map_err(DWORD e) {
    if (e == ERROR_FILE_NOT_FOUND || e == ERROR_PATH_NOT_FOUND) return MC_FS_NOT_FOUND;
    if (e == ERROR_DIRECTORY) return MC_FS_NOT_DIR;
    if (e == ERROR_INVALID_NAME || e == ERROR_BAD_PATHNAME || e == ERROR_FILENAME_EXCED_RANGE) {
        return MC_FS_BAD_PATH;
    }
    return MC_FS_IO;
}

static int mc_win_init_gdir(wchar_t *wbuf, size_t cap, size_t *wlen, const uint8_t *gdir, size_t gdir_len) {
    if (gdir_len == 0u || gdir_len > (size_t)INT_MAX) return 0;
    int written = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, (const char *)gdir, (int)gdir_len, wbuf, (int)(cap - 1u));
    if (written <= 0) return 0;
    size_t n = (size_t)written;
    for (size_t i = 0u; i < n; i++) {
        if (wbuf[i] == L'/') wbuf[i] = L'\\';
    }
    while (n > 1u && wbuf[n - 1u] == L'\\') {
        if (n == 3u && wbuf[1u] == L':') break;
        n--;
    }
    wbuf[n] = L'\0';
    *wlen = n;
    return 1;
}

static int mc_win_append_ascii(wchar_t *wbuf, size_t cap, size_t *wlen, const char *seg, size_t seg_len) {
    if (seg_len == 0u) return 0;
    size_t pos = *wlen;
    if (pos > 0u && wbuf[pos - 1u] != L'\\') {
        if (pos + 1u >= cap) return 0;
        wbuf[pos++] = L'\\';
    }
    if (pos + seg_len >= cap) return 0;
    for (size_t i = 0u; i < seg_len; i++) {
        uint8_t c = (uint8_t)seg[i];
        if (c >= 0x80u || c == 0u || c == (uint8_t)'/' || c == (uint8_t)'\\') return 0;
        wbuf[pos++] = (wchar_t)c;
    }
    wbuf[pos] = L'\0';
    *wlen = pos;
    return 1;
}

static int mc_win_join_ascii(const wchar_t *base, size_t base_len, const char *seg, size_t seg_len, wchar_t *out, size_t cap, size_t *out_len) {
    if (base_len >= cap) return 0;
    memcpy(out, base, base_len * sizeof(wchar_t));
    out[base_len] = L'\0';
    size_t n = base_len;
    if (!mc_win_append_ascii(out, cap, &n, seg, seg_len)) return 0;
    if (out_len) *out_len = n;
    return 1;
}

static int mc_win_get_final(HANDLE h, wchar_t *buf, size_t cap, size_t *out_len) {
    DWORD n = GetFinalPathNameByHandleW(h, buf, (DWORD)cap, FILE_NAME_NORMALIZED | VOLUME_NAME_DOS);
    if (n == 0u || (size_t)n >= cap) return 0;
    size_t len = (size_t)n;
    while (len > 0u && buf[len - 1u] == L'\\') len--;
    buf[len] = L'\0';
    *out_len = len;
    return 1;
}

static int mc_win_within(HANDLE h, const wchar_t *root_final, size_t root_len, wchar_t *scratch, size_t cap) {
    size_t cur_len = 0u;
    if (!mc_win_get_final(h, scratch, cap, &cur_len)) return 0;
    if (cur_len <= root_len) return 0;
    if (memcmp(scratch, root_final, root_len * sizeof(wchar_t)) != 0) return 0;
    return scratch[root_len] == L'\\';
}

static int mc_win_open_dir_handle(const wchar_t *wpath, DWORD access, int nofollow, HANDLE *out_h) {
    *out_h = INVALID_HANDLE_VALUE;
    DWORD flags = FILE_FLAG_BACKUP_SEMANTICS | (nofollow ? FILE_FLAG_OPEN_REPARSE_POINT : 0u);
    HANDLE h = CreateFileW(
        wpath, access,
        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        NULL, OPEN_EXISTING, flags, NULL
    );
    if (h == INVALID_HANDLE_VALUE) {
        DWORD e = GetLastError();
        if (e == ERROR_ACCESS_DENIED && nofollow && access != FILE_READ_ATTRIBUTES) {
            HANDLE probe = CreateFileW(
                wpath, FILE_READ_ATTRIBUTES,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                NULL, OPEN_EXISTING,
                FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, NULL
            );
            if (probe != INVALID_HANDLE_VALUE) {
                BY_HANDLE_FILE_INFORMATION pi;
                int prc = MC_FS_IO;
                if (GetFileType(probe) != FILE_TYPE_DISK) {
                    prc = MC_FS_NOT_DIR;
                } else if (GetFileInformationByHandle(probe, &pi)) {
                    if ((pi.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u) {
                        prc = MC_FS_SYMLINK;
                    } else if ((pi.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0u) {
                        prc = MC_FS_NOT_DIR;
                    }
                }
                (void)CloseHandle(probe);
                return prc;
            }
        }
        return mc_win_map_err(e);
    }
    if (GetFileType(h) != FILE_TYPE_DISK) {
        (void)CloseHandle(h);
        return MC_FS_NOT_DIR;
    }
    BY_HANDLE_FILE_INFORMATION info;
    if (!GetFileInformationByHandle(h, &info)) {
        (void)CloseHandle(h);
        return MC_FS_IO;
    }
    if (nofollow && (info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u) {
        (void)CloseHandle(h);
        return MC_FS_SYMLINK;
    }
    if ((info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0u) {
        (void)CloseHandle(h);
        return MC_FS_NOT_DIR;
    }
    *out_h = h;
    return MC_FS_OK;
}

static int mc_win_step_dir(
    wchar_t *wpath, size_t *wlen,
    wchar_t *parent_final, size_t *parent_final_len,
    wchar_t *scratch,
    const char *seg, size_t seg_len,
    int create_if_missing,
    HANDLE *io_h
) {
    if (!mc_win_append_ascii(wpath, MC_WPATH_CAP, wlen, seg, seg_len)) {
        return MC_FS_BAD_PATH;
    }
    HANDLE nh = INVALID_HANDLE_VALUE;
    int rc = mc_win_open_dir_handle(wpath, FILE_READ_ATTRIBUTES, 1, &nh);
    if (rc == MC_FS_NOT_FOUND && create_if_missing) {
        if (!CreateDirectoryW(wpath, NULL)) {
            DWORD e = GetLastError();
            if (e != ERROR_ALREADY_EXISTS) return mc_win_map_err(e);
        }
        rc = mc_win_open_dir_handle(wpath, FILE_READ_ATTRIBUTES, 1, &nh);
    }
    if (rc != MC_FS_OK) return rc;
    size_t cur_len = 0u;
    if (!mc_win_get_final(nh, scratch, MC_WPATH_CAP, &cur_len)
        || cur_len <= *parent_final_len
        || memcmp(scratch, parent_final, (*parent_final_len) * sizeof(wchar_t)) != 0
        || scratch[*parent_final_len] != L'\\') {
        (void)CloseHandle(nh);
        return MC_FS_SYMLINK;
    }
    memcpy(parent_final, scratch, (cur_len + 1u) * sizeof(wchar_t));
    *parent_final_len = cur_len;
    if (*io_h != INVALID_HANDLE_VALUE) (void)CloseHandle(*io_h);
    *io_h = nh;
    return MC_FS_OK;
}

static void mc_dir_close(McDir *d) {
    if (d->h != INVALID_HANDLE_VALUE && d->h != NULL) {
        (void)CloseHandle(d->h);
    }
    free(d->wpath);
    d->h = INVALID_HANDLE_VALUE;
    d->wpath = NULL;
    d->final_path = NULL;
    d->scratch = NULL;
    d->wlen = 0u;
    d->final_len = 0u;
}

static int mc_dir_open_root(const uint8_t *gdir, size_t gdir_len, int create_if_missing, McDir *out) {
    memset(out, 0, sizeof(*out));
    out->h = INVALID_HANDLE_VALUE;
    int grc = mc_valid_game_dir(gdir, gdir_len);
    if (grc != MC_FS_OK) return grc;

    wchar_t *bufs = (wchar_t *)malloc(3u * MC_WPATH_CAP * sizeof(wchar_t));
    if (!bufs) return MC_FS_IO;
    out->wpath = bufs;
    out->final_path = bufs + MC_WPATH_CAP;
    out->scratch = bufs + 2u * MC_WPATH_CAP;

    if (!mc_win_init_gdir(out->wpath, MC_WPATH_CAP, &out->wlen, gdir, gdir_len)) {
        mc_dir_close(out);
        return MC_FS_BAD_PATH;
    }
    int rc = mc_win_open_dir_handle(out->wpath, FILE_READ_ATTRIBUTES, 0, &out->h);
    if (rc != MC_FS_OK) {
        mc_dir_close(out);
        return rc;
    }
    if (!mc_win_get_final(out->h, out->final_path, MC_WPATH_CAP, &out->final_len)) {
        mc_dir_close(out);
        return MC_FS_IO;
    }
    rc = mc_win_step_dir(out->wpath, &out->wlen, out->final_path, &out->final_len, out->scratch, ".marrow", 7u, create_if_missing, &out->h);
    if (rc != MC_FS_OK) {
        mc_dir_close(out);
        return rc;
    }
    rc = mc_win_step_dir(out->wpath, &out->wlen, out->final_path, &out->final_len, out->scratch, "mod-cache", 9u, create_if_missing, &out->h);
    if (rc != MC_FS_OK) {
        mc_dir_close(out);
        return rc;
    }
    return MC_FS_OK;
}

static int mc_dir_open_world(
    const uint8_t *gdir, size_t gdir_len,
    const char *mod_id, size_t mod_len,
    const char *world_key,
    int create_if_missing,
    McDir *out
) {
    int rc = mc_dir_open_root(gdir, gdir_len, create_if_missing, out);
    if (rc != MC_FS_OK) return rc;
    rc = mc_win_step_dir(out->wpath, &out->wlen, out->final_path, &out->final_len, out->scratch, mod_id, mod_len, create_if_missing, &out->h);
    if (rc != MC_FS_OK) {
        mc_dir_close(out);
        return rc;
    }
    rc = mc_win_step_dir(out->wpath, &out->wlen, out->final_path, &out->final_len, out->scratch, world_key, MC_WORLD_KEY_LEN, create_if_missing, &out->h);
    if (rc != MC_FS_OK) {
        mc_dir_close(out);
        return rc;
    }
    return MC_FS_OK;
}

static int mc_dir_open_child(const McDir *parent, const char *seg, size_t seg_len, McDir *out) {
    memset(out, 0, sizeof(*out));
    out->h = INVALID_HANDLE_VALUE;
    wchar_t *bufs = (wchar_t *)malloc(3u * MC_WPATH_CAP * sizeof(wchar_t));
    if (!bufs) return MC_FS_IO;
    out->wpath = bufs;
    out->final_path = bufs + MC_WPATH_CAP;
    out->scratch = bufs + 2u * MC_WPATH_CAP;
    memcpy(out->wpath, parent->wpath, (parent->wlen + 1u) * sizeof(wchar_t));
    out->wlen = parent->wlen;
    memcpy(out->final_path, parent->final_path, (parent->final_len + 1u) * sizeof(wchar_t));
    out->final_len = parent->final_len;
    int rc = mc_win_step_dir(out->wpath, &out->wlen, out->final_path, &out->final_len, out->scratch, seg, seg_len, 0, &out->h);
    if (rc != MC_FS_OK) {
        mc_dir_close(out);
        return rc;
    }
    return MC_FS_OK;
}

// mode: 0 = read-only existing, 1 = read-write open-or-create, 2 = read-write create-and-truncate, 3 = read-write existing.
static int mc_file_open(McDir *d, const char *name, int mode, McFile *out, uint64_t *size_out) {
    out->h = INVALID_HANDLE_VALUE;
    if (size_out) *size_out = 0u;
    wchar_t *fp = (wchar_t *)malloc(MC_WPATH_CAP * sizeof(wchar_t));
    if (!fp) return MC_FS_IO;
    if (!mc_win_join_ascii(d->wpath, d->wlen, name, strlen(name), fp, MC_WPATH_CAP, NULL)) {
        free(fp);
        return MC_FS_BAD_PATH;
    }
    DWORD access = (mode == 0) ? (GENERIC_READ | FILE_READ_ATTRIBUTES) : (GENERIC_READ | GENERIC_WRITE | FILE_READ_ATTRIBUTES);
    DWORD disp = (mode == 0 || mode == 3) ? OPEN_EXISTING : OPEN_ALWAYS;
    HANDLE h = CreateFileW(
        fp, access,
        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        NULL, disp,
        FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT,
        NULL
    );
    free(fp);
    if (h == INVALID_HANDLE_VALUE) {
        return mc_win_map_err(GetLastError());
    }
    if (GetFileType(h) != FILE_TYPE_DISK) {
        (void)CloseHandle(h);
        return MC_FS_NOT_FILE;
    }
    BY_HANDLE_FILE_INFORMATION info;
    if (!GetFileInformationByHandle(h, &info)) {
        (void)CloseHandle(h);
        return MC_FS_IO;
    }
    if ((info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u) {
        (void)CloseHandle(h);
        return MC_FS_SYMLINK;
    }
    if ((info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0u) {
        (void)CloseHandle(h);
        return MC_FS_NOT_FILE;
    }
    if (!mc_win_within(h, d->final_path, d->final_len, d->scratch, MC_WPATH_CAP)) {
        (void)CloseHandle(h);
        return MC_FS_SYMLINK;
    }
    if (mode == 2) {
        LARGE_INTEGER z;
        z.QuadPart = 0;
        if (!SetFilePointerEx(h, z, NULL, FILE_BEGIN) || !SetEndOfFile(h)) {
            (void)CloseHandle(h);
            return MC_FS_IO;
        }
        if (size_out) *size_out = 0u;
    } else if (size_out) {
        *size_out = ((uint64_t)info.nFileSizeHigh << 32u) | (uint64_t)info.nFileSizeLow;
    }
    out->h = h;
    return MC_FS_OK;
}

static void mc_file_close(McFile *f) {
    if (f->h != INVALID_HANDLE_VALUE && f->h != NULL) {
        (void)CloseHandle(f->h);
    }
    f->h = INVALID_HANDLE_VALUE;
}

static int mc_file_pread(McFile *f, uint64_t off, uint8_t *buf, size_t n) {
    if (n == 0u) return MC_FS_OK;
    if (off > (uint64_t)INT64_MAX) return MC_FS_IO;
    LARGE_INTEGER li;
    li.QuadPart = (LONGLONG)off;
    if (!SetFilePointerEx(f->h, li, NULL, FILE_BEGIN)) return MC_FS_IO;
    size_t got = 0u;
    while (got < n) {
        size_t rem = n - got;
        DWORD chunk = rem > 0x40000000u ? 0x40000000u : (DWORD)rem;
        DWORD nr = 0u;
        if (!ReadFile(f->h, buf + got, chunk, &nr, NULL)) return MC_FS_IO;
        if (nr == 0u) return MC_FS_IO;
        got += (size_t)nr;
    }
    return MC_FS_OK;
}

static int mc_file_pwrite(McFile *f, uint64_t off, const uint8_t *buf, size_t n) {
    if (n == 0u) return MC_FS_OK;
    if (off > (uint64_t)INT64_MAX) return MC_FS_IO;
    LARGE_INTEGER li;
    li.QuadPart = (LONGLONG)off;
    if (!SetFilePointerEx(f->h, li, NULL, FILE_BEGIN)) return MC_FS_IO;
    size_t sent = 0u;
    while (sent < n) {
        size_t rem = n - sent;
        DWORD chunk = rem > 0x40000000u ? 0x40000000u : (DWORD)rem;
        DWORD nw = 0u;
        if (!WriteFile(f->h, buf + sent, chunk, &nw, NULL) || nw == 0u) return MC_FS_IO;
        sent += (size_t)nw;
    }
    return MC_FS_OK;
}

static int mc_file_truncate(McFile *f, uint64_t new_size) {
    if (new_size > (uint64_t)INT64_MAX) return MC_FS_IO;
    LARGE_INTEGER li;
    li.QuadPart = (LONGLONG)new_size;
    if (!SetFilePointerEx(f->h, li, NULL, FILE_BEGIN)) return MC_FS_IO;
    if (!SetEndOfFile(f->h)) return MC_FS_IO;
    return MC_FS_OK;
}

static int mc_file_sync(McFile *f) {
    return FlushFileBuffers(f->h) ? MC_FS_OK : MC_FS_IO;
}

static int mc_dir_unlink_file(McDir *d, const char *name, uint64_t *removed_bytes) {
    if (removed_bytes) *removed_bytes = 0u;
    wchar_t *fp = (wchar_t *)malloc(MC_WPATH_CAP * sizeof(wchar_t));
    if (!fp) return MC_FS_IO;
    if (!mc_win_join_ascii(d->wpath, d->wlen, name, strlen(name), fp, MC_WPATH_CAP, NULL)) {
        free(fp);
        return MC_FS_BAD_PATH;
    }
    HANDLE h = CreateFileW(
        fp, DELETE | FILE_READ_ATTRIBUTES,
        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        NULL, OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, NULL
    );
    free(fp);
    if (h == INVALID_HANDLE_VALUE) return mc_win_map_err(GetLastError());
    if (GetFileType(h) != FILE_TYPE_DISK) {
        (void)CloseHandle(h);
        return MC_FS_NOT_FILE;
    }
    BY_HANDLE_FILE_INFORMATION info;
    if (!GetFileInformationByHandle(h, &info)) {
        (void)CloseHandle(h);
        return MC_FS_IO;
    }
    if ((info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u) {
        (void)CloseHandle(h);
        return MC_FS_SYMLINK;
    }
    if ((info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0u) {
        (void)CloseHandle(h);
        return MC_FS_NOT_FILE;
    }
    if (!mc_win_within(h, d->final_path, d->final_len, d->scratch, MC_WPATH_CAP)) {
        (void)CloseHandle(h);
        return MC_FS_SYMLINK;
    }
    uint64_t sz = ((uint64_t)info.nFileSizeHigh << 32u) | (uint64_t)info.nFileSizeLow;
    FILE_DISPOSITION_INFO fdi;
    memset(&fdi, 0, sizeof(fdi));
    fdi.DeleteFile = TRUE;
    BOOL ok = SetFileInformationByHandle(h, FileDispositionInfo, &fdi, (DWORD)sizeof(fdi));
    (void)CloseHandle(h);
    if (!ok) return MC_FS_IO;
    if (removed_bytes) *removed_bytes = sz;
    return MC_FS_OK;
}

static int mc_dir_rmdir_empty(McDir *d, const char *name) {
    wchar_t *fp = (wchar_t *)malloc(MC_WPATH_CAP * sizeof(wchar_t));
    if (!fp) return MC_FS_IO;
    if (!mc_win_join_ascii(d->wpath, d->wlen, name, strlen(name), fp, MC_WPATH_CAP, NULL)) {
        free(fp);
        return MC_FS_BAD_PATH;
    }
    HANDLE h = CreateFileW(
        fp, DELETE | FILE_READ_ATTRIBUTES,
        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        NULL, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, NULL
    );
    free(fp);
    if (h == INVALID_HANDLE_VALUE) return mc_win_map_err(GetLastError());
    BY_HANDLE_FILE_INFORMATION info;
    if (GetFileType(h) != FILE_TYPE_DISK || !GetFileInformationByHandle(h, &info)) {
        (void)CloseHandle(h);
        return MC_FS_IO;
    }
    if ((info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u) {
        (void)CloseHandle(h);
        return MC_FS_SYMLINK;
    }
    if ((info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0u) {
        (void)CloseHandle(h);
        return MC_FS_NOT_DIR;
    }
    if (!mc_win_within(h, d->final_path, d->final_len, d->scratch, MC_WPATH_CAP)) {
        (void)CloseHandle(h);
        return MC_FS_SYMLINK;
    }
    FILE_DISPOSITION_INFO fdi;
    memset(&fdi, 0, sizeof(fdi));
    fdi.DeleteFile = TRUE;
    BOOL ok = SetFileInformationByHandle(h, FileDispositionInfo, &fdi, (DWORD)sizeof(fdi));
    (void)CloseHandle(h);
    return ok ? MC_FS_OK : MC_FS_IO;
}

static int mc_dir_rename_replace(McDir *d, const char *src_name, const char *dst_name) {
    // Refuse replacing an existing reparse point or directory.
    McFile probe;
    int prc = mc_file_open(d, dst_name, 0, &probe, NULL);
    if (prc == MC_FS_OK) {
        mc_file_close(&probe);
    } else if (prc != MC_FS_NOT_FOUND) {
        return prc;
    }
    wchar_t *bufs = (wchar_t *)malloc(2u * MC_WPATH_CAP * sizeof(wchar_t));
    if (!bufs) return MC_FS_IO;
    wchar_t *sp = bufs;
    wchar_t *dp = bufs + MC_WPATH_CAP;
    int ok = mc_win_join_ascii(d->wpath, d->wlen, src_name, strlen(src_name), sp, MC_WPATH_CAP, NULL)
        && mc_win_join_ascii(d->wpath, d->wlen, dst_name, strlen(dst_name), dp, MC_WPATH_CAP, NULL);
    if (!ok) {
        free(bufs);
        return MC_FS_BAD_PATH;
    }
    BOOL mv = MoveFileExW(sp, dp, MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH);
    free(bufs);
    return mv ? MC_FS_OK : MC_FS_IO;
}

static int mc_free_disk_bytes(const uint8_t *gdir, size_t gdir_len, uint64_t *out_free) {
    *out_free = 0u;
    wchar_t *wp = (wchar_t *)malloc(MC_WPATH_CAP * sizeof(wchar_t));
    if (!wp) return MC_FS_IO;
    size_t wlen = 0u;
    if (!mc_win_init_gdir(wp, MC_WPATH_CAP, &wlen, gdir, gdir_len)) {
        free(wp);
        return MC_FS_BAD_PATH;
    }
    ULARGE_INTEGER avail;
    ULARGE_INTEGER total;
    ULARGE_INTEGER total_free;
    BOOL ok = GetDiskFreeSpaceExW(wp, &avail, &total, &total_free);
    free(wp);
    if (!ok) return MC_FS_IO;
    *out_free = (uint64_t)avail.QuadPart;
    return MC_FS_OK;
}

static int mc_win_wname_to_ascii(const wchar_t *wn, char *out, size_t cap, size_t *out_len) {
    size_t i = 0u;
    while (wn[i] != L'\0') {
        if (i + 1u >= cap || wn[i] < 0x20 || wn[i] >= 0x7F) return 0;
        out[i] = (char)wn[i];
        i++;
    }
    out[i] = '\0';
    *out_len = i;
    return 1;
}

typedef int (*mc_dirent_cb)(void *ctx, const char *name, size_t nlen, int is_dir, int is_link, uint64_t fsize);

static int mc_dir_foreach(McDir *d, mc_dirent_cb cb, void *ctx) {
    wchar_t *pat = (wchar_t *)malloc(MC_WPATH_CAP * sizeof(wchar_t));
    if (!pat) return MC_FS_IO;
    if (!mc_win_join_ascii(d->wpath, d->wlen, "*", 1u, pat, MC_WPATH_CAP, NULL)) {
        free(pat);
        return MC_FS_BAD_PATH;
    }
    WIN32_FIND_DATAW fd;
    HANDLE fh = FindFirstFileW(pat, &fd);
    free(pat);
    if (fh == INVALID_HANDLE_VALUE) {
        DWORD e = GetLastError();
        if (e == ERROR_FILE_NOT_FOUND) return MC_FS_OK;
        return mc_win_map_err(e);
    }
    size_t seen = 0u;
    int rc = MC_FS_OK;
    do {
        if (fd.cFileName[0] == L'.' &&
            (fd.cFileName[1] == L'\0' || (fd.cFileName[1] == L'.' && fd.cFileName[2] == L'\0'))) {
            continue;
        }
        if (++seen > MC_MAX_DIR_SCAN) {
            rc = MC_FS_TOO_LARGE;
            break;
        }
        char ascii[MC_MAX_MOD_ID + 16u];
        size_t alen = 0u;
        if (!mc_win_wname_to_ascii(fd.cFileName, ascii, sizeof(ascii), &alen)) {
            continue;
        }
        int is_link = (fd.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u;
        int is_dir = !is_link && ((fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0u);
        uint64_t sz = ((uint64_t)fd.nFileSizeHigh << 32u) | (uint64_t)fd.nFileSizeLow;
        int crc = cb(ctx, ascii, alen, is_dir, is_link, sz);
        if (crc != MC_FS_OK) {
            rc = crc;
            break;
        }
    } while (FindNextFileW(fh, &fd));
    (void)FindClose(fh);
    return rc;
}

#else // POSIX (Linux / macOS)

typedef struct McDir {
    int fd;
} McDir;

typedef struct McFile {
    int fd;
} McFile;

static int mc_posix_map_err(int e) {
    if (e == ENOENT) return MC_FS_NOT_FOUND;
    if (e == ELOOP) return MC_FS_SYMLINK;
    if (e == ENOTDIR) return MC_FS_NOT_DIR;
    if (e == EISDIR) return MC_FS_NOT_FILE;
    if (e == ENAMETOOLONG || e == EINVAL) return MC_FS_BAD_PATH;
    return MC_FS_IO;
}

static int mc_posix_open_dir_nofollow(int parent_fd, const char *seg, int create_if_missing, int *out_fd) {
    *out_fd = -1;
    struct stat lst;
    if (fstatat(parent_fd, seg, &lst, AT_SYMLINK_NOFOLLOW) != 0) {
        int e = errno;
        if (e == ENOENT && create_if_missing) {
            if (mkdirat(parent_fd, seg, 0700) != 0 && errno != EEXIST) {
                return mc_posix_map_err(errno);
            }
            if (fstatat(parent_fd, seg, &lst, AT_SYMLINK_NOFOLLOW) != 0) {
                return mc_posix_map_err(errno);
            }
        } else {
            return mc_posix_map_err(e);
        }
    }
    if (S_ISLNK(lst.st_mode)) return MC_FS_SYMLINK;
    if (!S_ISDIR(lst.st_mode)) return MC_FS_NOT_DIR;

    int fd = openat(parent_fd, seg, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) {
        int e = errno;
        if (e == ENOTDIR) {
            struct stat re;
            if (fstatat(parent_fd, seg, &re, AT_SYMLINK_NOFOLLOW) == 0 && S_ISLNK(re.st_mode)) {
                return MC_FS_SYMLINK;
            }
        }
        return mc_posix_map_err(e);
    }
    struct stat st;
    if (fstat(fd, &st) != 0) {
        (void)close(fd);
        return MC_FS_IO;
    }
    if (!S_ISDIR(st.st_mode)) {
        (void)close(fd);
        return MC_FS_NOT_DIR;
    }
    *out_fd = fd;
    return MC_FS_OK;
}

static void mc_dir_close(McDir *d) {
    if (d->fd >= 0) (void)close(d->fd);
    d->fd = -1;
}

static int mc_dir_open_root(const uint8_t *gdir, size_t gdir_len, int create_if_missing, McDir *out) {
    out->fd = -1;
    int grc = mc_valid_game_dir(gdir, gdir_len);
    if (grc != MC_FS_OK) return grc;

    char *gc = (char *)malloc(gdir_len + 1u);
    if (!gc) return MC_FS_IO;
    memcpy(gc, gdir, gdir_len);
    gc[gdir_len] = '\0';
    int gfd = open(gc, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    int ge = errno;
    free(gc);
    if (gfd < 0) return mc_posix_map_err(ge);

    int mfd = -1;
    int rc = mc_posix_open_dir_nofollow(gfd, ".marrow", create_if_missing, &mfd);
    (void)close(gfd);
    if (rc != MC_FS_OK) return rc;

    int cfd = -1;
    rc = mc_posix_open_dir_nofollow(mfd, "mod-cache", create_if_missing, &cfd);
    (void)close(mfd);
    if (rc != MC_FS_OK) return rc;

    out->fd = cfd;
    return MC_FS_OK;
}

static int mc_dir_open_child(const McDir *parent, const char *seg, size_t seg_len, McDir *out) {
    out->fd = -1;
    if (seg_len == 0u || seg_len > MC_MAX_MOD_ID) return MC_FS_BAD_PATH;
    char buf[MC_MAX_MOD_ID + 1u];
    memcpy(buf, seg, seg_len);
    buf[seg_len] = '\0';
    return mc_posix_open_dir_nofollow(parent->fd, buf, 0, &out->fd);
}

static int mc_dir_open_world(
    const uint8_t *gdir, size_t gdir_len,
    const char *mod_id, size_t mod_len,
    const char *world_key,
    int create_if_missing,
    McDir *out
) {
    out->fd = -1;
    McDir root;
    int rc = mc_dir_open_root(gdir, gdir_len, create_if_missing, &root);
    if (rc != MC_FS_OK) return rc;
    char mbuf[MC_MAX_MOD_ID + 1u];
    memcpy(mbuf, mod_id, mod_len);
    mbuf[mod_len] = '\0';
    int mfd = -1;
    rc = mc_posix_open_dir_nofollow(root.fd, mbuf, create_if_missing, &mfd);
    mc_dir_close(&root);
    if (rc != MC_FS_OK) return rc;

    int wfd = -1;
    rc = mc_posix_open_dir_nofollow(mfd, world_key, create_if_missing, &wfd);
    (void)close(mfd);
    if (rc != MC_FS_OK) return rc;
    out->fd = wfd;
    return MC_FS_OK;
}

static int mc_file_open(McDir *d, const char *name, int mode, McFile *out, uint64_t *size_out) {
    out->fd = -1;
    if (size_out) *size_out = 0u;
    int flags = O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK;
    if (mode == 0) {
        flags |= O_RDONLY;
    } else if (mode == 1 || mode == 2) {
        flags |= O_RDWR | O_CREAT;
    } else {
        flags |= O_RDWR;
    }
    int fd = openat(d->fd, name, flags, 0600);
    if (fd < 0) return mc_posix_map_err(errno);
    struct stat st;
    if (fstat(fd, &st) != 0) {
        (void)close(fd);
        return MC_FS_IO;
    }
    if (S_ISLNK(st.st_mode)) {
        (void)close(fd);
        return MC_FS_SYMLINK;
    }
    if (!S_ISREG(st.st_mode)) {
        (void)close(fd);
        return MC_FS_NOT_FILE;
    }
    if (mode == 2) {
        if (ftruncate(fd, 0) != 0) {
            (void)close(fd);
            return MC_FS_IO;
        }
        if (size_out) *size_out = 0u;
    } else if (size_out) {
        *size_out = st.st_size >= 0 ? (uint64_t)st.st_size : 0u;
    }
    out->fd = fd;
    return MC_FS_OK;
}

static void mc_file_close(McFile *f) {
    if (f->fd >= 0) (void)close(f->fd);
    f->fd = -1;
}

static int mc_file_pread(McFile *f, uint64_t off, uint8_t *buf, size_t n) {
    if (n == 0u) return MC_FS_OK;
    if (off > (uint64_t)INT64_MAX) return MC_FS_IO;
    size_t got = 0u;
    while (got < n) {
        ssize_t r = pread(f->fd, buf + got, n - got, (off_t)(off + (uint64_t)got));
        if (r < 0) {
            if (errno == EINTR) continue;
            return MC_FS_IO;
        }
        if (r == 0) return MC_FS_IO;
        got += (size_t)r;
    }
    return MC_FS_OK;
}

static int mc_file_pwrite(McFile *f, uint64_t off, const uint8_t *buf, size_t n) {
    if (n == 0u) return MC_FS_OK;
    if (off > (uint64_t)INT64_MAX) return MC_FS_IO;
    size_t sent = 0u;
    while (sent < n) {
        ssize_t w = pwrite(f->fd, buf + sent, n - sent, (off_t)(off + (uint64_t)sent));
        if (w < 0) {
            if (errno == EINTR) continue;
            return MC_FS_IO;
        }
        if (w == 0) return MC_FS_IO;
        sent += (size_t)w;
    }
    return MC_FS_OK;
}

static int mc_file_truncate(McFile *f, uint64_t new_size) {
    if (new_size > (uint64_t)INT64_MAX) return MC_FS_IO;
    for (;;) {
        if (ftruncate(f->fd, (off_t)new_size) == 0) return MC_FS_OK;
        if (errno != EINTR) return MC_FS_IO;
    }
}

static int mc_file_sync(McFile *f) {
#if defined(__APPLE__) && defined(F_FULLFSYNC)
    if (fcntl(f->fd, F_FULLFSYNC) == 0) return MC_FS_OK;
#endif
    for (;;) {
        if (fsync(f->fd) == 0) return MC_FS_OK;
        if (errno != EINTR) return MC_FS_IO;
    }
}

static int mc_dir_unlink_file(McDir *d, const char *name, uint64_t *removed_bytes) {
    if (removed_bytes) *removed_bytes = 0u;
    struct stat st;
    if (fstatat(d->fd, name, &st, AT_SYMLINK_NOFOLLOW) != 0) {
        return mc_posix_map_err(errno);
    }
    if (S_ISLNK(st.st_mode)) return MC_FS_SYMLINK;
    if (!S_ISREG(st.st_mode)) return MC_FS_NOT_FILE;
    if (unlinkat(d->fd, name, 0) != 0) return mc_posix_map_err(errno);
    if (removed_bytes) *removed_bytes = st.st_size >= 0 ? (uint64_t)st.st_size : 0u;
    return MC_FS_OK;
}

static int mc_dir_rmdir_empty(McDir *d, const char *name) {
    struct stat st;
    if (fstatat(d->fd, name, &st, AT_SYMLINK_NOFOLLOW) != 0) {
        return mc_posix_map_err(errno);
    }
    if (S_ISLNK(st.st_mode)) return MC_FS_SYMLINK;
    if (!S_ISDIR(st.st_mode)) return MC_FS_NOT_DIR;
    if (unlinkat(d->fd, name, AT_REMOVEDIR) != 0) return mc_posix_map_err(errno);
    return MC_FS_OK;
}

static int mc_dir_rename_replace(McDir *d, const char *src_name, const char *dst_name) {
    struct stat st;
    if (fstatat(d->fd, dst_name, &st, AT_SYMLINK_NOFOLLOW) == 0) {
        if (S_ISLNK(st.st_mode)) return MC_FS_SYMLINK;
        if (!S_ISREG(st.st_mode)) return MC_FS_NOT_FILE;
    } else if (errno != ENOENT) {
        return mc_posix_map_err(errno);
    }
    if (renameat(d->fd, src_name, d->fd, dst_name) != 0) {
        return mc_posix_map_err(errno);
    }
    (void)fsync(d->fd);
    return MC_FS_OK;
}

static int mc_free_disk_bytes(const uint8_t *gdir, size_t gdir_len, uint64_t *out_free) {
    *out_free = 0u;
    char *gc = (char *)malloc(gdir_len + 1u);
    if (!gc) return MC_FS_IO;
    memcpy(gc, gdir, gdir_len);
    gc[gdir_len] = '\0';
    struct statvfs sv;
    int r = statvfs(gc, &sv);
    free(gc);
    if (r != 0) return MC_FS_IO;
    uint64_t bsize = sv.f_frsize > 0u ? (uint64_t)sv.f_frsize : (uint64_t)sv.f_bsize;
    uint64_t avail = (uint64_t)sv.f_bavail;
    if (bsize == 0u) {
        *out_free = 0u;
    } else if (avail > UINT64_MAX / bsize) {
        *out_free = UINT64_MAX;
    } else {
        *out_free = avail * bsize;
    }
    return MC_FS_OK;
}

typedef int (*mc_dirent_cb)(void *ctx, const char *name, size_t nlen, int is_dir, int is_link, uint64_t fsize);

static int mc_dir_foreach(McDir *d, mc_dirent_cb cb, void *ctx) {
    int dfd = dup(d->fd);
    if (dfd < 0) return MC_FS_IO;
    (void)fcntl(dfd, F_SETFD, FD_CLOEXEC);
    DIR *dp = fdopendir(dfd);
    if (!dp) {
        (void)close(dfd);
        return MC_FS_IO;
    }
    rewinddir(dp);
    size_t seen = 0u;
    int rc = MC_FS_OK;
    for (;;) {
        errno = 0;
        struct dirent *de = readdir(dp);
        if (!de) {
            if (errno != 0) rc = MC_FS_IO;
            break;
        }
        if (de->d_name[0] == '.' &&
            (de->d_name[1] == '\0' || (de->d_name[1] == '.' && de->d_name[2] == '\0'))) {
            continue;
        }
        if (++seen > MC_MAX_DIR_SCAN) {
            rc = MC_FS_TOO_LARGE;
            break;
        }
        size_t nlen = strlen(de->d_name);
        if (nlen > MC_MAX_MOD_ID + 15u) continue;
        struct stat st;
        if (fstatat(d->fd, de->d_name, &st, AT_SYMLINK_NOFOLLOW) != 0) {
            if (errno == ENOENT) continue;
            rc = MC_FS_IO;
            break;
        }
        int is_link = S_ISLNK(st.st_mode);
        int is_dir = !is_link && S_ISDIR(st.st_mode);
        if (!is_link && !is_dir && !S_ISREG(st.st_mode)) continue;
        uint64_t sz = (!is_link && !is_dir && st.st_size >= 0) ? (uint64_t)st.st_size : 0u;
        int crc = cb(ctx, de->d_name, nlen, is_dir, is_link, sz);
        if (crc != MC_FS_OK) {
            rc = crc;
            break;
        }
    }
    (void)closedir(dp);
    return rc;
}

#endif // _WIN32

// ---------------------------------------------------------------------------
// Shared directory scanning (for stats seeding and CLI list/clear)
// ---------------------------------------------------------------------------

typedef struct McWorldScanCtx {
    uint32_t shard_count;
    uint64_t shard_bytes;
    uint64_t total_bytes;
    uint64_t *per_shard; // optional [256]
    int has_meta;
} McWorldScanCtx;

static int mc_scan_world_cb(void *ctx, const char *name, size_t nlen, int is_dir, int is_link, uint64_t fsize) {
    McWorldScanCtx *s = (McWorldScanCtx *)ctx;
    if (is_dir || is_link) return MC_FS_OK;
    int is_shard = 0;
    if (!mc_is_managed_cache_file(name, nlen, &is_shard)) return MC_FS_OK;
    s->total_bytes = mc_sat_add(s->total_bytes, fsize);
    if (is_shard) {
        uint8_t si = 0u;
        if (mc_parse_shard_name(name, nlen, &si)) {
            s->shard_count += 1u;
            s->shard_bytes = mc_sat_add(s->shard_bytes, fsize);
            if (s->per_shard) s->per_shard[si] = fsize;
        }
    } else if (nlen == 8u && memcmp(name, "meta.txt", 8u) == 0) {
        s->has_meta = 1;
    }
    return MC_FS_OK;
}

typedef struct McModScanCtx {
    McDir *mod_dir;
    const char *mod_id;
    McListVec *rows; // optional
    uint64_t total_shard_bytes;
} McModScanCtx;

static int mc_scan_mod_cb(void *ctx, const char *name, size_t nlen, int is_dir, int is_link, uint64_t fsize) {
    (void)fsize;
    McModScanCtx *ms = (McModScanCtx *)ctx;
    if (is_link || !is_dir) return MC_FS_OK;
    if (!mc_valid_world_key((const uint8_t *)name, nlen)) return MC_FS_OK;
    McDir wd;
    int rc = mc_dir_open_child(ms->mod_dir, name, nlen, &wd);
    if (rc != MC_FS_OK) return MC_FS_OK; // skip vanished or link-raced dirs
    McWorldScanCtx ws;
    memset(&ws, 0, sizeof(ws));
    rc = mc_dir_foreach(&wd, mc_scan_world_cb, &ws);
    mc_dir_close(&wd);
    if (rc != MC_FS_OK) return rc;
    ms->total_shard_bytes = mc_sat_add(ms->total_shard_bytes, ws.shard_bytes);
    if (ms->rows) {
        McListRow row;
        memset(&row, 0, sizeof(row));
        size_t ml = strlen(ms->mod_id);
        memcpy(row.mod_id, ms->mod_id, ml + 1u);
        memcpy(row.world_key, name, MC_WORLD_KEY_LEN);
        row.world_key[MC_WORLD_KEY_LEN] = '\0';
        row.shard_count = ws.shard_count;
        row.shard_bytes = ws.shard_bytes;
        row.total_bytes = ws.total_bytes;
        if (!mc_list_push(ms->rows, &row)) return MC_FS_TOO_LARGE;
    }
    return MC_FS_OK;
}

typedef struct McRootScanCtx {
    McDir *root_dir;
    McListVec *rows; // optional
    uint64_t total_shard_bytes;
} McRootScanCtx;

static int mc_scan_root_cb(void *ctx, const char *name, size_t nlen, int is_dir, int is_link, uint64_t fsize) {
    (void)fsize;
    McRootScanCtx *rs = (McRootScanCtx *)ctx;
    if (is_link || !is_dir) return MC_FS_OK;
    if (!mc_valid_mod_id((const uint8_t *)name, nlen)) return MC_FS_OK;
    McDir md;
    int rc = mc_dir_open_child(rs->root_dir, name, nlen, &md);
    if (rc != MC_FS_OK) return MC_FS_OK;
    char mbuf[MC_MAX_MOD_ID + 1u];
    memcpy(mbuf, name, nlen);
    mbuf[nlen] = '\0';
    McModScanCtx ms;
    ms.mod_dir = &md;
    ms.mod_id = mbuf;
    ms.rows = rs->rows;
    ms.total_shard_bytes = 0u;
    rc = mc_dir_foreach(&md, mc_scan_mod_cb, &ms);
    mc_dir_close(&md);
    if (rc != MC_FS_OK) return rc;
    rs->total_shard_bytes = mc_sat_add(rs->total_shard_bytes, ms.total_shard_bytes);
    return MC_FS_OK;
}

// ---------------------------------------------------------------------------
// Per-shard open-addressed index (lazy, worker-owned)
// ---------------------------------------------------------------------------

typedef struct McIdxEntry {
    uint64_t ns;
    uint64_t key;
    uint64_t val_off; // byte offset of payload (header is at val_off - 32)
    uint32_t val_len;
    uint32_t crc32;
    uint8_t state; // 0 = empty, 1 = live, 2 = tomb
} McIdxEntry;

typedef struct McShard {
    McIdxEntry *tab;
    size_t cap;
    size_t live;
    size_t used; // live + tomb
    uint64_t file_bytes;
    uint64_t live_bytes;
    uint64_t dead_bytes;
    int loaded;
    int dirty;
} McShard;

static void mc_shard_free_index(McShard *sh) {
    free(sh->tab);
    sh->tab = NULL;
    sh->cap = 0u;
    sh->live = 0u;
    sh->used = 0u;
    sh->live_bytes = 0u;
    sh->dead_bytes = 0u;
}

static int mc_shard_rehash(McShard *sh, size_t new_cap) {
    if (new_cap < 16u) new_cap = 16u;
    if (new_cap > SIZE_MAX / sizeof(McIdxEntry)) return 0;
    McIdxEntry *nt = (McIdxEntry *)calloc(new_cap, sizeof(McIdxEntry));
    if (!nt) return 0;
    size_t mask = new_cap - 1u;
    for (size_t i = 0u; i < sh->cap; i++) {
        if (sh->tab[i].state != 1u) continue;
        size_t pos = (size_t)(mc_key_hash(sh->tab[i].ns, sh->tab[i].key) & (uint64_t)mask);
        while (nt[pos].state == 1u) pos = (pos + 1u) & mask;
        nt[pos] = sh->tab[i];
    }
    free(sh->tab);
    sh->tab = nt;
    sh->cap = new_cap;
    sh->used = sh->live;
    return 1;
}

static McIdxEntry *mc_shard_find(McShard *sh, uint64_t ns, uint64_t key) {
    if (sh->cap == 0u || sh->live == 0u) return NULL;
    size_t mask = sh->cap - 1u;
    size_t pos = (size_t)(mc_key_hash(ns, key) & (uint64_t)mask);
    for (size_t step = 0u; step < sh->cap; step++) {
        McIdxEntry *e = &sh->tab[pos];
        if (e->state == 0u) return NULL;
        if (e->state == 1u && e->ns == ns && e->key == key) return e;
        pos = (pos + 1u) & mask;
    }
    return NULL;
}

static int mc_shard_put_idx(McShard *sh, uint64_t ns, uint64_t key, uint64_t val_off, uint32_t val_len, uint32_t crc32_val) {
    if (sh->cap == 0u || (sh->used + 1u) * 10u >= sh->cap * 7u) {
        size_t ncap = sh->cap == 0u ? 16u : sh->cap;
        while ((sh->live + 1u) * 10u >= ncap * 5u) {
            if (ncap > SIZE_MAX / 2u) return 0;
            ncap *= 2u;
        }
        if (!mc_shard_rehash(sh, ncap)) return 0;
    }
    size_t mask = sh->cap - 1u;
    size_t pos = (size_t)(mc_key_hash(ns, key) & (uint64_t)mask);
    size_t first_tomb = SIZE_MAX;
    for (size_t step = 0u; step < sh->cap; step++) {
        McIdxEntry *e = &sh->tab[pos];
        if (e->state == 0u) {
            size_t dst = (first_tomb != SIZE_MAX) ? first_tomb : pos;
            if (first_tomb == SIZE_MAX) sh->used++;
            sh->tab[dst].ns = ns;
            sh->tab[dst].key = key;
            sh->tab[dst].val_off = val_off;
            sh->tab[dst].val_len = val_len;
            sh->tab[dst].crc32 = crc32_val;
            sh->tab[dst].state = 1u;
            sh->live++;
            sh->live_bytes = mc_sat_add(sh->live_bytes, (uint64_t)MC_REC_HDR_BYTES + (uint64_t)val_len);
            return 1;
        }
        if (e->state == 2u) {
            if (first_tomb == SIZE_MAX) first_tomb = pos;
        } else if (e->ns == ns && e->key == key) {
            uint64_t old_rec = (uint64_t)MC_REC_HDR_BYTES + (uint64_t)e->val_len;
            uint64_t new_rec = (uint64_t)MC_REC_HDR_BYTES + (uint64_t)val_len;
            sh->live_bytes = mc_sat_add(mc_sat_sub(sh->live_bytes, old_rec), new_rec);
            e->val_off = val_off;
            e->val_len = val_len;
            e->crc32 = crc32_val;
            return 1;
        }
        pos = (pos + 1u) & mask;
    }
    if (first_tomb != SIZE_MAX) {
        sh->tab[first_tomb].ns = ns;
        sh->tab[first_tomb].key = key;
        sh->tab[first_tomb].val_off = val_off;
        sh->tab[first_tomb].val_len = val_len;
        sh->tab[first_tomb].crc32 = crc32_val;
        sh->tab[first_tomb].state = 1u;
        sh->live++;
        sh->live_bytes = mc_sat_add(sh->live_bytes, (uint64_t)MC_REC_HDR_BYTES + (uint64_t)val_len);
        return 1;
    }
    return 0;
}

static int mc_shard_del_idx(McShard *sh, uint64_t ns, uint64_t key) {
    McIdxEntry *e = mc_shard_find(sh, ns, key);
    if (!e) return 0;
    uint64_t old_rec = (uint64_t)MC_REC_HDR_BYTES + (uint64_t)e->val_len;
    sh->live_bytes = mc_sat_sub(sh->live_bytes, old_rec);
    e->state = 2u;
    sh->live--;
    return 1;
}

// ---------------------------------------------------------------------------
// Store structures (queue, completions, unclaimed buffers, quotas, buckets)
// ---------------------------------------------------------------------------

typedef struct McRootUsage {
    char *game_dir;
    size_t game_dir_len;
    uint64_t total_bytes;
    struct McRootUsage *next;
} McRootUsage;

typedef struct McBucket {
    char *game_dir;
    size_t game_dir_len;
    char mod_id[MC_MAX_MOD_ID + 1u];
    size_t mod_len;
    char world_key[MC_WORLD_KEY_LEN + 1u];
    McRootUsage *root;
    McShard shards[MC_SHARD_COUNT];
    uint64_t used_bytes;  // mirrored under store->lock
    uint64_t entry_count; // mirrored under store->lock
    int has_meta;
    int scanned;
    struct McBucket *next;
} McBucket;

typedef struct McModState {
    char mod_id[MC_MAX_MOD_ID + 1u];
    uint64_t quota_bytes;
    int has_custom_quota;
    uint32_t pending_ops;
    uint32_t unpolled_done;
    uint64_t unclaimed_bytes;
    uint64_t pending_put_bytes;
    struct McModState *next;
} McModState;

typedef struct McReq {
    uint64_t id;
    uint32_t owner_slot;
    uint64_t slot_gen;
    uint8_t op;
    uint8_t has_ns;
    char *game_dir;
    size_t game_dir_len;
    char mod_id[MC_MAX_MOD_ID + 1u];
    size_t mod_len;
    char world_key[MC_WORLD_KEY_LEN + 1u];
    uint64_t world_epoch;
    uint64_t ns;
    uint64_t key;
    uint8_t *data;
    uint32_t data_len;
    struct McReq *next;
} McReq;

typedef struct McDoneNode {
    uint64_t id;
    uint64_t world_epoch;
    uint32_t owner_slot;
    uint64_t slot_gen;
    char mod_id[MC_MAX_MOD_ID + 1u];
    uint8_t op;
    uint8_t status;
    uint32_t len;
    struct McDoneNode *next;
} McDoneNode;

typedef struct McUnclaimed {
    uint64_t id;
    uint32_t owner_slot;
    uint64_t slot_gen;
    char mod_id[MC_MAX_MOD_ID + 1u];
    uint8_t *data;
    uint32_t len;
    struct McUnclaimed *next;
} McUnclaimed;

typedef struct McStore {
    mc_mutex_t lock;
    mc_cond_t cv_work;
    mc_cond_t cv_idle;
    mc_cond_t cv_exit;

    uint64_t next_id;
    uint64_t total_quota_bytes;
    uint64_t default_mod_quota_bytes;
    uint64_t min_free_disk_bytes;
    int disk_low;

    uint64_t slot_gen[MC_MAX_MOD_SLOTS];

    McReq *q_head;
    McReq *q_tail;
    uint32_t q_len;
    int active_op;

    McDoneNode *done_head;
    McDoneNode *done_tail;
    McUnclaimed *unclaimed_head;

    McModState *mods;
    McBucket *buckets;   // list mutated only under lock; shard internals owned by worker
    McRootUsage *roots;  // list mutated only under lock; total_bytes updated under lock

    uint8_t *io_scratch; // worker-only 64 KiB buffer

    mc_thread_t worker;
    int worker_started;
    int worker_exited;
    int stopping;
    int discarding;
    int detached;

    // Protected by g_mc_reg_lock.
    uint64_t pins;
    int destroying;
} McStore;

typedef struct McRegSlot {
    McStore *store;
    uint64_t gen;
} McRegSlot;

static mc_mutex_t g_mc_reg_lock = MC_MUTEX_INIT;
static mc_cond_t g_mc_reg_cv = MC_COND_INIT;
static McRegSlot g_mc_slots[MC_MAX_STORES];

static uint64_t mc_encode_handle(size_t idx, uint64_t gen) {
    return ((gen << MC_SLOT_BITS) | (uint64_t)idx) << MC_ALIGN_BITS;
}

static McStore *mc_pin(uint64_t handle) {
    if (handle == 0u || (handle & MC_ALIGN_MASK) != 0u) return NULL;
    uint64_t shifted = handle >> MC_ALIGN_BITS;
    size_t idx = (size_t)(shifted & MC_SLOT_MASK);
    uint64_t gen = shifted >> MC_SLOT_BITS;
    if (gen == 0u) return NULL;
    mc_mutex_lock(&g_mc_reg_lock);
    McStore *s = NULL;
    if (g_mc_slots[idx].gen == gen && g_mc_slots[idx].store != NULL && !g_mc_slots[idx].store->destroying) {
        s = g_mc_slots[idx].store;
        s->pins++;
    }
    mc_mutex_unlock(&g_mc_reg_lock);
    return s;
}

static void mc_unpin(McStore *s) {
    mc_mutex_lock(&g_mc_reg_lock);
    if (s->pins > 0u) s->pins--;
    if (s->pins == 0u && s->destroying) {
        mc_cond_broadcast(&g_mc_reg_cv);
    }
    mc_mutex_unlock(&g_mc_reg_lock);
}

static void mc_req_free(McReq *r) {
    if (!r) return;
    free(r->game_dir);
    free(r->data);
    free(r);
}

static void mc_store_free(McStore *s) {
    McReq *r = s->q_head;
    while (r) {
        McReq *nx = r->next;
        mc_req_free(r);
        r = nx;
    }
    McDoneNode *dn = s->done_head;
    while (dn) {
        McDoneNode *nx = dn->next;
        free(dn);
        dn = nx;
    }
    McUnclaimed *uc = s->unclaimed_head;
    while (uc) {
        McUnclaimed *nx = uc->next;
        free(uc->data);
        free(uc);
        uc = nx;
    }
    McModState *ms = s->mods;
    while (ms) {
        McModState *nx = ms->next;
        free(ms);
        ms = nx;
    }
    McBucket *bk = s->buckets;
    while (bk) {
        McBucket *nx = bk->next;
        for (size_t i = 0u; i < MC_SHARD_COUNT; i++) {
            mc_shard_free_index(&bk->shards[i]);
        }
        free(bk->game_dir);
        free(bk);
        bk = nx;
    }
    McRootUsage *ru = s->roots;
    while (ru) {
        McRootUsage *nx = ru->next;
        free(ru->game_dir);
        free(ru);
        ru = nx;
    }
    free(s->io_scratch);
    mc_cond_destroy(&s->cv_exit);
    mc_cond_destroy(&s->cv_idle);
    mc_cond_destroy(&s->cv_work);
    mc_mutex_destroy(&s->lock);
    free(s);
}

static McModState *mc_mod_find_locked(McStore *s, const char *mod_id) {
    for (McModState *m = s->mods; m != NULL; m = m->next) {
        if (strcmp(m->mod_id, mod_id) == 0) return m;
    }
    return NULL;
}

static McModState *mc_mod_get_or_add_locked(McStore *s, const char *mod_id) {
    McModState *m = mc_mod_find_locked(s, mod_id);
    if (m) return m;
    m = (McModState *)calloc(1u, sizeof(McModState));
    if (!m) return NULL;
    size_t n = strlen(mod_id);
    memcpy(m->mod_id, mod_id, n + 1u);
    m->quota_bytes = s->default_mod_quota_bytes;
    m->next = s->mods;
    s->mods = m;
    return m;
}

static McRootUsage *mc_root_find_locked(McStore *s, const char *gdir, size_t gdir_len) {
    for (McRootUsage *r = s->roots; r != NULL; r = r->next) {
        if (r->game_dir_len == gdir_len && memcmp(r->game_dir, gdir, gdir_len) == 0) return r;
    }
    return NULL;
}

static McBucket *mc_bucket_find_locked(McStore *s, const char *gdir, size_t gdir_len, const char *mod_id, const char *world_key) {
    for (McBucket *b = s->buckets; b != NULL; b = b->next) {
        if (b->game_dir_len == gdir_len
            && memcmp(b->game_dir, gdir, gdir_len) == 0
            && strcmp(b->mod_id, mod_id) == 0
            && memcmp(b->world_key, world_key, MC_WORLD_KEY_LEN) == 0) {
            return b;
        }
    }
    return NULL;
}

// ---------------------------------------------------------------------------
// Worker-side shard operations
// ---------------------------------------------------------------------------

static void mc_bucket_adjust_bytes(McStore *s, McBucket *b, uint64_t old_sz, uint64_t new_sz) {
    mc_mutex_lock(&s->lock);
    if (new_sz >= old_sz) {
        uint64_t delta = new_sz - old_sz;
        b->used_bytes = mc_sat_add(b->used_bytes, delta);
        if (b->root) b->root->total_bytes = mc_sat_add(b->root->total_bytes, delta);
    } else {
        uint64_t delta = old_sz - new_sz;
        b->used_bytes = mc_sat_sub(b->used_bytes, delta);
        if (b->root) b->root->total_bytes = mc_sat_sub(b->root->total_bytes, delta);
    }
    mc_mutex_unlock(&s->lock);
}

static void mc_bucket_sync_entries(McStore *s, McBucket *b) {
    uint64_t cnt = 0u;
    for (size_t i = 0u; i < MC_SHARD_COUNT; i++) {
        cnt += (uint64_t)b->shards[i].live;
    }
    mc_mutex_lock(&s->lock);
    b->entry_count = cnt;
    mc_mutex_unlock(&s->lock);
}

static McRootUsage *mc_worker_get_root(McStore *s, const char *gdir, size_t gdir_len) {
    mc_mutex_lock(&s->lock);
    McRootUsage *r = mc_root_find_locked(s, gdir, gdir_len);
    mc_mutex_unlock(&s->lock);
    if (r) return r;

    uint64_t scanned_total = 0u;
    McDir rd;
    if (mc_dir_open_root((const uint8_t *)gdir, gdir_len, 0, &rd) == MC_FS_OK) {
        McRootScanCtx rs;
        rs.root_dir = &rd;
        rs.rows = NULL;
        rs.total_shard_bytes = 0u;
        if (mc_dir_foreach(&rd, mc_scan_root_cb, &rs) == MC_FS_OK) {
            scanned_total = rs.total_shard_bytes;
        }
        mc_dir_close(&rd);
    }

    r = (McRootUsage *)calloc(1u, sizeof(McRootUsage));
    if (!r) return NULL;
    r->game_dir = (char *)malloc(gdir_len + 1u);
    if (!r->game_dir) {
        free(r);
        return NULL;
    }
    memcpy(r->game_dir, gdir, gdir_len);
    r->game_dir[gdir_len] = '\0';
    r->game_dir_len = gdir_len;
    r->total_bytes = scanned_total;

    mc_mutex_lock(&s->lock);
    r->next = s->roots;
    s->roots = r;
    mc_mutex_unlock(&s->lock);
    return r;
}

static McBucket *mc_worker_get_bucket(McStore *s, const McReq *req, int create_entry) {
    mc_mutex_lock(&s->lock);
    McBucket *b = mc_bucket_find_locked(s, req->game_dir, req->game_dir_len, req->mod_id, req->world_key);
    mc_mutex_unlock(&s->lock);
    if (b || !create_entry) return b;

    McRootUsage *root = mc_worker_get_root(s, req->game_dir, req->game_dir_len);
    if (!root) return NULL;

    b = (McBucket *)calloc(1u, sizeof(McBucket));
    if (!b) return NULL;
    b->game_dir = (char *)malloc(req->game_dir_len + 1u);
    if (!b->game_dir) {
        free(b);
        return NULL;
    }
    memcpy(b->game_dir, req->game_dir, req->game_dir_len);
    b->game_dir[req->game_dir_len] = '\0';
    b->game_dir_len = req->game_dir_len;
    memcpy(b->mod_id, req->mod_id, req->mod_len + 1u);
    b->mod_len = req->mod_len;
    memcpy(b->world_key, req->world_key, MC_WORLD_KEY_LEN + 1u);
    b->root = root;

    // Seed per-shard file sizes without reading shard payloads.
    McDir wd;
    if (mc_dir_open_world((const uint8_t *)b->game_dir, b->game_dir_len, b->mod_id, b->mod_len, b->world_key, 0, &wd) == MC_FS_OK) {
        uint64_t sizes[MC_SHARD_COUNT];
        memset(sizes, 0, sizeof(sizes));
        McWorldScanCtx ws;
        memset(&ws, 0, sizeof(ws));
        ws.per_shard = sizes;
        if (mc_dir_foreach(&wd, mc_scan_world_cb, &ws) == MC_FS_OK) {
            for (size_t i = 0u; i < MC_SHARD_COUNT; i++) {
                b->shards[i].file_bytes = sizes[i];
            }
            b->used_bytes = ws.shard_bytes;
            b->has_meta = ws.has_meta;
        }
        mc_dir_close(&wd);
    }
    b->scanned = 1;

    mc_mutex_lock(&s->lock);
    b->next = s->buckets;
    s->buckets = b;
    mc_mutex_unlock(&s->lock);
    return b;
}

static uint8_t *mc_worker_scratch(McStore *s) {
    if (!s->io_scratch) {
        s->io_scratch = (uint8_t *)malloc(MC_IO_SCRATCH_BYTES);
    }
    return s->io_scratch;
}

static void mc_worker_ensure_meta(McBucket *b, McDir *wd) {
    if (b->has_meta) return;
    McFile probe;
    int prc = mc_file_open(wd, "meta.txt", 0, &probe, NULL);
    if (prc == MC_FS_OK) {
        mc_file_close(&probe);
        b->has_meta = 1;
        return;
    }
    if (prc != MC_FS_NOT_FOUND) return;

    char txt[256];
    size_t pos = 0u;
    const char *p1 = "format=MCH1\nmod_id=";
    const char *p2 = "\nworld_key=";
    const char *p3 = "\nshards=256\nnote=Rebuildable Marrow mod cache. Safe to delete when closed.\n";
    size_t l1 = strlen(p1);
    size_t l2 = strlen(p2);
    size_t l3 = strlen(p3);
    if (l1 + b->mod_len + l2 + MC_WORLD_KEY_LEN + l3 >= sizeof(txt)) return;
    memcpy(txt + pos, p1, l1); pos += l1;
    memcpy(txt + pos, b->mod_id, b->mod_len); pos += b->mod_len;
    memcpy(txt + pos, p2, l2); pos += l2;
    memcpy(txt + pos, b->world_key, MC_WORLD_KEY_LEN); pos += MC_WORLD_KEY_LEN;
    memcpy(txt + pos, p3, l3); pos += l3;

    McFile tf;
    if (mc_file_open(wd, "meta.txt.tmp", 2, &tf, NULL) != MC_FS_OK) return;
    int wrc = mc_file_pwrite(&tf, 0u, (const uint8_t *)txt, pos);
    if (wrc == MC_FS_OK) wrc = mc_file_sync(&tf);
    mc_file_close(&tf);
    if (wrc == MC_FS_OK && mc_dir_rename_replace(wd, "meta.txt.tmp", "meta.txt") == MC_FS_OK) {
        b->has_meta = 1;
    } else {
        (void)mc_dir_unlink_file(wd, "meta.txt.tmp", NULL);
    }
}

// Lazily scans sXX.mch, builds in-memory index, and truncates any torn/bad-CRC tail.
static int mc_worker_load_shard(McStore *s, McBucket *b, McDir *wd, uint8_t si) {
    McShard *sh = &b->shards[si];
    if (sh->loaded) return MC_FS_OK;

    char sname[16];
    mc_shard_name(si, 0, sname);
    McFile f;
    uint64_t fsize = 0u;
    int rc = mc_file_open(wd, sname, 3, &f, &fsize);
    if (rc == MC_FS_NOT_FOUND) {
        uint64_t prev = sh->file_bytes;
        sh->file_bytes = 0u;
        sh->live_bytes = 0u;
        sh->dead_bytes = 0u;
        sh->loaded = 1;
        if (prev != 0u) mc_bucket_adjust_bytes(s, b, prev, 0u);
        return MC_FS_OK;
    }
    if (rc != MC_FS_OK) return rc;

    uint8_t *scratch = mc_worker_scratch(s);
    if (!scratch) {
        mc_file_close(&f);
        return MC_FS_IO;
    }

    mc_shard_free_index(sh);
    uint64_t off = 0u;
    uint8_t hdr[MC_REC_HDR_BYTES];
    int oom = 0;

    while (off < fsize) {
        if (fsize - off < (uint64_t)MC_REC_HDR_BYTES) break;
        if (mc_file_pread(&f, off, hdr, MC_REC_HDR_BYTES) != MC_FS_OK) {
            mc_file_close(&f);
            mc_shard_free_index(sh);
            return MC_FS_IO;
        }
        uint32_t magic = mc_get_u32_le(hdr + 0u);
        uint32_t want_crc = mc_get_u32_le(hdr + 4u);
        uint64_t ns = mc_get_u64_le(hdr + 8u);
        uint64_t key = mc_get_u64_le(hdr + 16u);
        uint32_t val_len = mc_get_u32_le(hdr + 24u);
        uint32_t flags = mc_get_u32_le(hdr + 28u);
        if (magic != MC_MAGIC || flags != 0u) break;
        if (val_len != MC_TOMBSTONE_LEN && val_len > MC_MAX_ENTRY_BYTES) break;
        uint64_t plen = (val_len == MC_TOMBSTONE_LEN) ? 0u : (uint64_t)val_len;
        if (fsize - off - (uint64_t)MC_REC_HDR_BYTES < plen) break;

        uint32_t c = mc_crc32_update(0xFFFFFFFFu, hdr + 8u, MC_REC_HDR_BYTES - 8u);
        uint64_t rem = plen;
        uint64_t poff = off + (uint64_t)MC_REC_HDR_BYTES;
        int read_err = 0;
        while (rem > 0u) {
            size_t chunk = rem > MC_IO_SCRATCH_BYTES ? MC_IO_SCRATCH_BYTES : (size_t)rem;
            if (mc_file_pread(&f, poff, scratch, chunk) != MC_FS_OK) {
                read_err = 1;
                break;
            }
            c = mc_crc32_update(c, scratch, chunk);
            poff += (uint64_t)chunk;
            rem -= (uint64_t)chunk;
        }
        if (read_err) {
            mc_file_close(&f);
            mc_shard_free_index(sh);
            return MC_FS_IO;
        }
        c ^= 0xFFFFFFFFu;
        if (c != want_crc) break;

        if (val_len == MC_TOMBSTONE_LEN) {
            (void)mc_shard_del_idx(sh, ns, key);
        } else {
            if (!mc_shard_put_idx(sh, ns, key, off + (uint64_t)MC_REC_HDR_BYTES, val_len, want_crc)) {
                oom = 1;
                break;
            }
        }
        off += (uint64_t)MC_REC_HDR_BYTES + plen;
    }

    if (oom) {
        mc_file_close(&f);
        mc_shard_free_index(sh);
        return MC_FS_IO;
    }

    if (off < fsize) {
        // Torn or corrupted tail: truncate cleanly to the last valid record boundary.
        if (mc_file_truncate(&f, off) != MC_FS_OK) {
            mc_file_close(&f);
            mc_shard_free_index(sh);
            return MC_FS_IO;
        }
        (void)mc_file_sync(&f);
        fsize = off;
    }
    mc_file_close(&f);

    uint64_t prev = sh->file_bytes;
    sh->file_bytes = fsize;
    sh->dead_bytes = mc_sat_sub(fsize, sh->live_bytes);
    sh->loaded = 1;
    sh->dirty = 0;
    if (prev != fsize) mc_bucket_adjust_bytes(s, b, prev, fsize);
    mc_bucket_sync_entries(s, b);
    return MC_FS_OK;
}

static int mc_worker_compact_shard(McStore *s, McBucket *b, McDir *wd, uint8_t si) {
    McShard *sh = &b->shards[si];
    if (!sh->loaded) return MC_FS_OK;

    char sname[16];
    char tname[16];
    mc_shard_name(si, 0, sname);
    mc_shard_name(si, 1, tname);

    if (sh->live == 0u) {
        int urc = mc_dir_unlink_file(wd, sname, NULL);
        if (urc != MC_FS_OK && urc != MC_FS_NOT_FOUND) return urc;
        uint64_t prev = sh->file_bytes;
        mc_shard_free_index(sh);
        sh->file_bytes = 0u;
        sh->dirty = 0;
        if (prev != 0u) mc_bucket_adjust_bytes(s, b, prev, 0u);
        mc_bucket_sync_entries(s, b);
        return MC_FS_OK;
    }

    uint8_t *scratch = mc_worker_scratch(s);
    if (!scratch) return MC_FS_IO;

    McFile src;
    uint64_t src_sz = 0u;
    int rc = mc_file_open(wd, sname, 0, &src, &src_sz);
    if (rc != MC_FS_OK) return rc;

    McFile dst;
    rc = mc_file_open(wd, tname, 2, &dst, NULL);
    if (rc != MC_FS_OK) {
        mc_file_close(&src);
        return rc;
    }

    McShard next_sh;
    memset(&next_sh, 0, sizeof(next_sh));
    uint64_t woff = 0u;
    uint8_t hdr[MC_REC_HDR_BYTES];
    int failed = 0;

    for (size_t i = 0u; i < sh->cap; i++) {
        const McIdxEntry *e = &sh->tab[i];
        if (e->state != 1u) continue;
        if (e->val_off < (uint64_t)MC_REC_HDR_BYTES || e->val_off > src_sz || src_sz - e->val_off < (uint64_t)e->val_len) {
            continue; // skip truncated/corrupt entry
        }
        uint64_t hoff = e->val_off - (uint64_t)MC_REC_HDR_BYTES;
        if (mc_file_pread(&src, hoff, hdr, MC_REC_HDR_BYTES) != MC_FS_OK) {
            failed = 1;
            break;
        }
        if (mc_get_u32_le(hdr + 0u) != MC_MAGIC
            || mc_get_u64_le(hdr + 8u) != e->ns
            || mc_get_u64_le(hdr + 16u) != e->key
            || mc_get_u32_le(hdr + 24u) != e->val_len
            || mc_get_u32_le(hdr + 28u) != 0u) {
            continue;
        }
        uint32_t want_crc = mc_get_u32_le(hdr + 4u);
        uint32_t c = mc_crc32_update(0xFFFFFFFFu, hdr + 8u, MC_REC_HDR_BYTES - 8u);
        if (mc_file_pwrite(&dst, woff, hdr, MC_REC_HDR_BYTES) != MC_FS_OK) {
            failed = 1;
            break;
        }
        uint64_t rem = (uint64_t)e->val_len;
        uint64_t roff = e->val_off;
        uint64_t dpoff = woff + (uint64_t)MC_REC_HDR_BYTES;
        while (rem > 0u) {
            size_t chunk = rem > MC_IO_SCRATCH_BYTES ? MC_IO_SCRATCH_BYTES : (size_t)rem;
            if (mc_file_pread(&src, roff, scratch, chunk) != MC_FS_OK
                || mc_file_pwrite(&dst, dpoff, scratch, chunk) != MC_FS_OK) {
                failed = 1;
                break;
            }
            c = mc_crc32_update(c, scratch, chunk);
            roff += (uint64_t)chunk;
            dpoff += (uint64_t)chunk;
            rem -= (uint64_t)chunk;
        }
        if (failed) break;
        if ((c ^ 0xFFFFFFFFu) != want_crc) {
            // Roll back the corrupt record from tmp and skip it.
            if (mc_file_truncate(&dst, woff) != MC_FS_OK) {
                failed = 1;
                break;
            }
            continue;
        }
        if (!mc_shard_put_idx(&next_sh, e->ns, e->key, woff + (uint64_t)MC_REC_HDR_BYTES, e->val_len, want_crc)) {
            failed = 1;
            break;
        }
        woff += (uint64_t)MC_REC_HDR_BYTES + (uint64_t)e->val_len;
    }

    if (!failed && mc_file_sync(&dst) != MC_FS_OK) failed = 1;
    mc_file_close(&dst);
    mc_file_close(&src);

    if (failed) {
        mc_shard_free_index(&next_sh);
        (void)mc_dir_unlink_file(wd, tname, NULL);
        return MC_FS_IO;
    }

    if (next_sh.live == 0u) {
        (void)mc_dir_unlink_file(wd, tname, NULL);
        int urc = mc_dir_unlink_file(wd, sname, NULL);
        if (urc != MC_FS_OK && urc != MC_FS_NOT_FOUND) {
            mc_shard_free_index(&next_sh);
            return urc;
        }
        woff = 0u;
    } else {
        rc = mc_dir_rename_replace(wd, tname, sname);
        if (rc != MC_FS_OK) {
            mc_shard_free_index(&next_sh);
            (void)mc_dir_unlink_file(wd, tname, NULL);
            return rc;
        }
    }

    uint64_t prev = sh->file_bytes;
    mc_shard_free_index(sh);
    *sh = next_sh;
    sh->file_bytes = woff;
    sh->dead_bytes = 0u;
    sh->loaded = 1;
    sh->dirty = 0;
    if (prev != woff) mc_bucket_adjust_bytes(s, b, prev, woff);
    mc_bucket_sync_entries(s, b);
    return MC_FS_OK;
}

static int mc_shard_needs_compact(const McShard *sh) {
    uint64_t thresh = sh->live_bytes > MC_COMPACT_MIN_DEAD ? sh->live_bytes : MC_COMPACT_MIN_DEAD;
    return sh->dead_bytes > thresh;
}

static uint8_t mc_exec_get(McStore *s, const McReq *req, uint8_t **out_data, uint32_t *out_len) {
    *out_data = NULL;
    *out_len = 0u;
    McDir wd;
    int rc = mc_dir_open_world((const uint8_t *)req->game_dir, req->game_dir_len, req->mod_id, req->mod_len, req->world_key, 0, &wd);
    if (rc == MC_FS_NOT_FOUND) return MC_STATUS_NOT_FOUND;
    if (rc != MC_FS_OK) return MC_STATUS_IO_ERR;

    McBucket *b = mc_worker_get_bucket(s, req, 1);
    if (!b) {
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }
    uint8_t si = mc_shard_of(req->ns, req->key);
    rc = mc_worker_load_shard(s, b, &wd, si);
    if (rc != MC_FS_OK) {
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }
    McIdxEntry *e = mc_shard_find(&b->shards[si], req->ns, req->key);
    if (!e) {
        mc_dir_close(&wd);
        return MC_STATUS_NOT_FOUND;
    }
    uint64_t val_off = e->val_off;
    uint32_t val_len = e->val_len;
    uint32_t idx_crc = e->crc32;

    char sname[16];
    mc_shard_name(si, 0, sname);
    McFile f;
    uint64_t fsize = 0u;
    rc = mc_file_open(&wd, sname, 0, &f, &fsize);
    mc_dir_close(&wd);
    if (rc == MC_FS_NOT_FOUND) return MC_STATUS_NOT_FOUND;
    if (rc != MC_FS_OK) return MC_STATUS_IO_ERR;

    if (val_off < (uint64_t)MC_REC_HDR_BYTES || val_off > fsize || fsize - val_off < (uint64_t)val_len) {
        mc_file_close(&f);
        return MC_STATUS_CORRUPT;
    }
    uint8_t hdr[MC_REC_HDR_BYTES];
    if (mc_file_pread(&f, val_off - (uint64_t)MC_REC_HDR_BYTES, hdr, MC_REC_HDR_BYTES) != MC_FS_OK) {
        mc_file_close(&f);
        return MC_STATUS_IO_ERR;
    }
    if (mc_get_u32_le(hdr + 0u) != MC_MAGIC
        || mc_get_u32_le(hdr + 4u) != idx_crc
        || mc_get_u64_le(hdr + 8u) != req->ns
        || mc_get_u64_le(hdr + 16u) != req->key
        || mc_get_u32_le(hdr + 24u) != val_len
        || mc_get_u32_le(hdr + 28u) != 0u) {
        mc_file_close(&f);
        return MC_STATUS_CORRUPT;
    }

    uint8_t *buf = NULL;
    if (val_len > 0u) {
        buf = (uint8_t *)malloc((size_t)val_len);
        if (!buf) {
            mc_file_close(&f);
            return MC_STATUS_IO_ERR;
        }
        if (mc_file_pread(&f, val_off, buf, (size_t)val_len) != MC_FS_OK) {
            free(buf);
            mc_file_close(&f);
            return MC_STATUS_IO_ERR;
        }
    }
    mc_file_close(&f);

    if (mc_record_crc(hdr, buf, (size_t)val_len) != idx_crc) {
        free(buf);
        return MC_STATUS_CORRUPT;
    }
    *out_data = buf;
    *out_len = val_len;
    return MC_STATUS_OK;
}

// True when this put would pass a quota. The record it replaces does not count.
static int mc_put_over_quota(McStore *s, McBucket *b, McShard *sh, const McReq *req,
                             uint64_t rec_bytes, uint64_t mod_quota, uint64_t total_quota) {
    mc_mutex_lock(&s->lock);
    uint64_t used = b->used_bytes;
    uint64_t total = b->root ? b->root->total_bytes : used;
    mc_mutex_unlock(&s->lock);
    McIdxEntry *old = mc_shard_find(sh, req->ns, req->key);
    if (old) {
        uint64_t old_bytes = (uint64_t)MC_REC_HDR_BYTES + (uint64_t)old->val_len;
        used = mc_sat_sub(used, old_bytes);
        total = mc_sat_sub(total, old_bytes);
    }
    return used > mod_quota || mod_quota - used < rec_bytes
        || total > total_quota || total_quota - total < rec_bytes;
}

static uint8_t mc_exec_put(McStore *s, const McReq *req) {
    if (req->data_len > MC_MAX_ENTRY_BYTES) return MC_STATUS_QUOTA;
    uint64_t rec_bytes = (uint64_t)MC_REC_HDR_BYTES + (uint64_t)req->data_len;

    // Check free disk space first (without creating directories on failure).
    uint64_t min_free = 0u;
    uint64_t mod_quota = 0u;
    uint64_t total_quota = 0u;
    mc_mutex_lock(&s->lock);
    min_free = s->min_free_disk_bytes;
    total_quota = s->total_quota_bytes;
    McModState *ms = mc_mod_find_locked(s, req->mod_id);
    mod_quota = (ms && ms->has_custom_quota) ? ms->quota_bytes : s->default_mod_quota_bytes;
    mc_mutex_unlock(&s->lock);

    uint64_t free_bytes = 0u;
    int frc = mc_free_disk_bytes((const uint8_t *)req->game_dir, req->game_dir_len, &free_bytes);
    if (frc != MC_FS_OK) return MC_STATUS_IO_ERR;
    if (free_bytes < min_free || free_bytes - min_free < rec_bytes) {
        mc_mutex_lock(&s->lock);
        s->disk_low = 1;
        mc_mutex_unlock(&s->lock);
        return MC_STATUS_DISK_LOW;
    }
    mc_mutex_lock(&s->lock);
    s->disk_low = 0;
    mc_mutex_unlock(&s->lock);

    if (rec_bytes > mod_quota || rec_bytes > total_quota) return MC_STATUS_QUOTA;

    McBucket *b = mc_worker_get_bucket(s, req, 1);
    if (!b) return MC_STATUS_IO_ERR;

    McDir wd;
    int rc = mc_dir_open_world((const uint8_t *)req->game_dir, req->game_dir_len, req->mod_id, req->mod_len, req->world_key, 1, &wd);
    if (rc != MC_FS_OK) return MC_STATUS_IO_ERR;

    uint8_t si = mc_shard_of(req->ns, req->key);
    rc = mc_worker_load_shard(s, b, &wd, si);
    if (rc != MC_FS_OK) {
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }
    McShard *sh = &b->shards[si];

    // If a quota is tight and this shard has dead bytes, compact it once first.
    int over = mc_put_over_quota(s, b, sh, req, rec_bytes, mod_quota, total_quota);
    if (over && sh->dead_bytes > 0u) {
        (void)mc_worker_compact_shard(s, b, &wd, si);
        over = mc_put_over_quota(s, b, sh, req, rec_bytes, mod_quota, total_quota);
    }
    if (over) {
        mc_dir_close(&wd);
        return MC_STATUS_QUOTA;
    }

    mc_worker_ensure_meta(b, &wd);

    uint8_t hdr[MC_REC_HDR_BYTES];
    mc_put_u32_le(hdr + 0u, MC_MAGIC);
    mc_put_u32_le(hdr + 4u, 0u);
    mc_put_u64_le(hdr + 8u, req->ns);
    mc_put_u64_le(hdr + 16u, req->key);
    mc_put_u32_le(hdr + 24u, req->data_len);
    mc_put_u32_le(hdr + 28u, 0u);
    uint32_t crc = mc_record_crc(hdr, req->data, (size_t)req->data_len);
    mc_put_u32_le(hdr + 4u, crc);

    char sname[16];
    mc_shard_name(si, 0, sname);
    McFile f;
    uint64_t fsize = 0u;
    rc = mc_file_open(&wd, sname, 1, &f, &fsize);
    if (rc != MC_FS_OK) {
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }
    uint64_t woff = fsize;
    int wrc = mc_file_pwrite(&f, woff, hdr, MC_REC_HDR_BYTES);
    if (wrc == MC_FS_OK && req->data_len > 0u) {
        wrc = mc_file_pwrite(&f, woff + (uint64_t)MC_REC_HDR_BYTES, req->data, (size_t)req->data_len);
    }
    if (wrc != MC_FS_OK) {
        (void)mc_file_truncate(&f, woff);
        mc_file_close(&f);
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }
    if (!mc_shard_put_idx(sh, req->ns, req->key, woff + (uint64_t)MC_REC_HDR_BYTES, req->data_len, crc)) {
        (void)mc_file_truncate(&f, woff);
        mc_file_close(&f);
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }
    mc_file_close(&f);

    uint64_t prev = sh->file_bytes;
    uint64_t next_sz = woff + rec_bytes;
    sh->file_bytes = next_sz;
    sh->dead_bytes = mc_sat_sub(next_sz, sh->live_bytes);
    sh->dirty = 1;
    mc_bucket_adjust_bytes(s, b, prev, next_sz);
    mc_bucket_sync_entries(s, b);

    if (mc_shard_needs_compact(sh)) {
        (void)mc_worker_compact_shard(s, b, &wd, si);
    }
    mc_dir_close(&wd);
    return MC_STATUS_OK;
}

static uint8_t mc_exec_delete(McStore *s, const McReq *req) {
    McDir wd;
    int rc = mc_dir_open_world((const uint8_t *)req->game_dir, req->game_dir_len, req->mod_id, req->mod_len, req->world_key, 0, &wd);
    if (rc == MC_FS_NOT_FOUND) return MC_STATUS_NOT_FOUND;
    if (rc != MC_FS_OK) return MC_STATUS_IO_ERR;

    McBucket *b = mc_worker_get_bucket(s, req, 1);
    if (!b) {
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }
    uint8_t si = mc_shard_of(req->ns, req->key);
    rc = mc_worker_load_shard(s, b, &wd, si);
    if (rc != MC_FS_OK) {
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }
    McShard *sh = &b->shards[si];
    if (!mc_shard_find(sh, req->ns, req->key)) {
        mc_dir_close(&wd);
        return MC_STATUS_NOT_FOUND;
    }

    char sname[16];
    mc_shard_name(si, 0, sname);
    if (sh->live == 1u) {
        int urc = mc_dir_unlink_file(&wd, sname, NULL);
        mc_dir_close(&wd);
        if (urc != MC_FS_OK && urc != MC_FS_NOT_FOUND) return MC_STATUS_IO_ERR;
        uint64_t prev = sh->file_bytes;
        mc_shard_free_index(sh);
        sh->file_bytes = 0u;
        sh->dirty = 0;
        mc_bucket_adjust_bytes(s, b, prev, 0u);
        mc_bucket_sync_entries(s, b);
        return MC_STATUS_OK;
    }

    uint8_t hdr[MC_REC_HDR_BYTES];
    mc_put_u32_le(hdr + 0u, MC_MAGIC);
    mc_put_u32_le(hdr + 4u, 0u);
    mc_put_u64_le(hdr + 8u, req->ns);
    mc_put_u64_le(hdr + 16u, req->key);
    mc_put_u32_le(hdr + 24u, MC_TOMBSTONE_LEN);
    mc_put_u32_le(hdr + 28u, 0u);
    mc_put_u32_le(hdr + 4u, mc_record_crc(hdr, NULL, 0u));

    McFile f;
    uint64_t fsize = 0u;
    rc = mc_file_open(&wd, sname, 3, &f, &fsize);
    if (rc != MC_FS_OK) {
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }
    if (mc_file_pwrite(&f, fsize, hdr, MC_REC_HDR_BYTES) != MC_FS_OK) {
        (void)mc_file_truncate(&f, fsize);
        mc_file_close(&f);
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }
    mc_file_close(&f);

    (void)mc_shard_del_idx(sh, req->ns, req->key);
    uint64_t prev = sh->file_bytes;
    uint64_t next_sz = fsize + (uint64_t)MC_REC_HDR_BYTES;
    sh->file_bytes = next_sz;
    sh->dead_bytes = mc_sat_sub(next_sz, sh->live_bytes);
    sh->dirty = 1;
    mc_bucket_adjust_bytes(s, b, prev, next_sz);
    mc_bucket_sync_entries(s, b);

    if (mc_shard_needs_compact(sh)) {
        (void)mc_worker_compact_shard(s, b, &wd, si);
    }
    mc_dir_close(&wd);
    return MC_STATUS_OK;
}

static uint8_t mc_exec_clear(McStore *s, const McReq *req) {
    McDir wd;
    int rc = mc_dir_open_world((const uint8_t *)req->game_dir, req->game_dir_len, req->mod_id, req->mod_len, req->world_key, 0, &wd);
    if (rc == MC_FS_NOT_FOUND) return MC_STATUS_OK;
    if (rc != MC_FS_OK) return MC_STATUS_IO_ERR;

    McBucket *b = mc_worker_get_bucket(s, req, 1);
    if (!b) {
        mc_dir_close(&wd);
        return MC_STATUS_IO_ERR;
    }

    uint8_t status = MC_STATUS_OK;
    for (uint32_t i = 0u; i < MC_SHARD_COUNT; i++) {
        uint8_t si = (uint8_t)i;
        McShard *sh = &b->shards[si];
        char sname[16];
        char tname[16];
        mc_shard_name(si, 0, sname);
        mc_shard_name(si, 1, tname);

        if (!req->has_ns) {
            int urc = mc_dir_unlink_file(&wd, sname, NULL);
            if (urc != MC_FS_OK && urc != MC_FS_NOT_FOUND) {
                status = MC_STATUS_IO_ERR;
                continue;
            }
            int trc = mc_dir_unlink_file(&wd, tname, NULL);
            if (trc != MC_FS_OK && trc != MC_FS_NOT_FOUND) {
                status = MC_STATUS_IO_ERR;
            }
            uint64_t prev = sh->file_bytes;
            mc_shard_free_index(sh);
            sh->file_bytes = 0u;
            sh->loaded = 1;
            sh->dirty = 0;
            if (prev != 0u) mc_bucket_adjust_bytes(s, b, prev, 0u);
            continue;
        }

        if (sh->loaded && sh->live == 0u) continue;
        if (!sh->loaded && sh->file_bytes == 0u) continue;
        if (mc_worker_load_shard(s, b, &wd, si) != MC_FS_OK) {
            status = MC_STATUS_IO_ERR;
            continue;
        }
        size_t match_cnt = 0u;
        for (size_t k = 0u; k < sh->cap; k++) {
            if (sh->tab[k].state == 1u && sh->tab[k].ns == req->ns) match_cnt++;
        }
        if (match_cnt == 0u) continue;

        if (match_cnt == sh->live) {
            int urc = mc_dir_unlink_file(&wd, sname, NULL);
            if (urc != MC_FS_OK && urc != MC_FS_NOT_FOUND) {
                status = MC_STATUS_IO_ERR;
                continue;
            }
            uint64_t prev = sh->file_bytes;
            mc_shard_free_index(sh);
            sh->file_bytes = 0u;
            sh->dirty = 0;
            if (prev != 0u) mc_bucket_adjust_bytes(s, b, prev, 0u);
            continue;
        }

        McFile f;
        uint64_t fsize = 0u;
        if (mc_file_open(&wd, sname, 3, &f, &fsize) != MC_FS_OK) {
            status = MC_STATUS_IO_ERR;
            continue;
        }
        uint64_t woff = fsize;
        int wfail = 0;
        uint8_t hdr[MC_REC_HDR_BYTES];
        for (size_t k = 0u; k < sh->cap; k++) {
            if (sh->tab[k].state != 1u || sh->tab[k].ns != req->ns) continue;
            mc_put_u32_le(hdr + 0u, MC_MAGIC);
            mc_put_u32_le(hdr + 4u, 0u);
            mc_put_u64_le(hdr + 8u, req->ns);
            mc_put_u64_le(hdr + 16u, sh->tab[k].key);
            mc_put_u32_le(hdr + 24u, MC_TOMBSTONE_LEN);
            mc_put_u32_le(hdr + 28u, 0u);
            mc_put_u32_le(hdr + 4u, mc_record_crc(hdr, NULL, 0u));
            if (mc_file_pwrite(&f, woff, hdr, MC_REC_HDR_BYTES) != MC_FS_OK) {
                (void)mc_file_truncate(&f, woff);
                wfail = 1;
                break;
            }
            woff += (uint64_t)MC_REC_HDR_BYTES;
            uint64_t old_rec = (uint64_t)MC_REC_HDR_BYTES + (uint64_t)sh->tab[k].val_len;
            sh->live_bytes = mc_sat_sub(sh->live_bytes, old_rec);
            sh->tab[k].state = 2u;
            sh->live--;
        }
        mc_file_close(&f);
        uint64_t prev = sh->file_bytes;
        sh->file_bytes = woff;
        sh->dead_bytes = mc_sat_sub(woff, sh->live_bytes);
        sh->dirty = 1;
        if (prev != woff) mc_bucket_adjust_bytes(s, b, prev, woff);
        if (wfail) {
            status = MC_STATUS_IO_ERR;
        } else if (mc_shard_needs_compact(sh)) {
            (void)mc_worker_compact_shard(s, b, &wd, si);
        }
    }

    mc_bucket_sync_entries(s, b);
    mc_dir_close(&wd);
    return status;
}

static uint8_t mc_flush_bucket(McBucket *b) {
    int any_dirty = 0;
    for (uint32_t i = 0u; i < MC_SHARD_COUNT; i++) {
        if (b->shards[i].dirty) {
            any_dirty = 1;
            break;
        }
    }
    if (!any_dirty) return MC_STATUS_OK;

    McDir wd;
    int rc = mc_dir_open_world((const uint8_t *)b->game_dir, b->game_dir_len, b->mod_id, b->mod_len, b->world_key, 0, &wd);
    if (rc == MC_FS_NOT_FOUND) {
        for (uint32_t i = 0u; i < MC_SHARD_COUNT; i++) b->shards[i].dirty = 0;
        return MC_STATUS_OK;
    }
    if (rc != MC_FS_OK) return MC_STATUS_IO_ERR;

    uint8_t status = MC_STATUS_OK;
    for (uint32_t i = 0u; i < MC_SHARD_COUNT; i++) {
        if (!b->shards[i].dirty) continue;
        char sname[16];
        mc_shard_name((uint8_t)i, 0, sname);
        McFile f;
        int orc = mc_file_open(&wd, sname, 3, &f, NULL);
        if (orc == MC_FS_NOT_FOUND) {
            b->shards[i].dirty = 0;
            continue;
        }
        if (orc != MC_FS_OK) {
            status = MC_STATUS_IO_ERR;
            continue;
        }
        if (mc_file_sync(&f) == MC_FS_OK) {
            b->shards[i].dirty = 0;
        } else {
            status = MC_STATUS_IO_ERR;
        }
        mc_file_close(&f);
    }
    mc_dir_close(&wd);
    return status;
}

static void mc_flush_all_buckets(McStore *s) {
    // Only the worker appends to s->buckets, so walking after copying head is safe.
    mc_mutex_lock(&s->lock);
    McBucket *b = s->buckets;
    mc_mutex_unlock(&s->lock);
    while (b) {
        (void)mc_flush_bucket(b);
        b = b->next;
    }
}

static void mc_set_low_priority(void) {
#ifdef _WIN32
    (void)SetThreadPriority(GetCurrentThread(), THREAD_PRIORITY_BELOW_NORMAL);
#elif defined(__APPLE__)
    (void)pthread_set_qos_class_self_np(QOS_CLASS_UTILITY, 0);
#else
    (void)setpriority(PRIO_PROCESS, 0, 10);
#endif
}

static void mc_worker_loop(McStore *s) {
    mc_set_low_priority();

    for (;;) {
        mc_mutex_lock(&s->lock);
        while (s->q_head == NULL && !s->stopping) {
            mc_cond_wait(&s->cv_work, &s->lock);
        }
        if (s->discarding || (s->q_head == NULL && s->stopping)) {
            int should_flush = !s->discarding;
            mc_mutex_unlock(&s->lock);
            if (should_flush) mc_flush_all_buckets(s);
            mc_mutex_lock(&s->lock);
            s->worker_exited = 1;
            int self_free = s->detached;
            mc_cond_broadcast(&s->cv_idle);
            mc_cond_broadcast(&s->cv_exit);
            mc_mutex_unlock(&s->lock);
            if (self_free) mc_store_free(s);
            return;
        }

        McReq *req = s->q_head;
        s->q_head = req->next;
        if (s->q_head == NULL) s->q_tail = NULL;
        req->next = NULL;
        s->q_len--;
        s->active_op = 1;
        int stale = (req->owner_slot >= MC_MAX_MOD_SLOTS) || (s->slot_gen[req->owner_slot] != req->slot_gen);
        int stopping_now = s->stopping;
        mc_mutex_unlock(&s->lock);

        uint8_t status = MC_STATUS_IO_ERR;
        uint8_t *got_data = NULL;
        uint32_t got_len = 0u;

        if (req->op == MC_OP_GET) {
            if (!stale && !stopping_now) {
                status = mc_exec_get(s, req, &got_data, &got_len);
            } else {
                status = MC_STATUS_NOT_FOUND;
            }
        } else if (req->op == MC_OP_PUT) {
            status = mc_exec_put(s, req);
            if (status == MC_STATUS_OK) got_len = req->data_len;
        } else if (req->op == MC_OP_DELETE) {
            status = mc_exec_delete(s, req);
        } else if (req->op == MC_OP_CLEAR) {
            status = mc_exec_clear(s, req);
        } else if (req->op == MC_OP_FLUSH) {
            McBucket *b = mc_worker_get_bucket(s, req, 0);
            status = b ? mc_flush_bucket(b) : MC_STATUS_OK;
        }

        mc_mutex_lock(&s->lock);
        McModState *ms = mc_mod_find_locked(s, req->mod_id);
        if (ms) {
            if (ms->pending_ops > 0u) ms->pending_ops--;
            if (req->op == MC_OP_PUT) {
                ms->pending_put_bytes = mc_sat_sub(ms->pending_put_bytes, (uint64_t)req->data_len);
            }
        }

        int deliver = !s->stopping
            && req->owner_slot < MC_MAX_MOD_SLOTS
            && s->slot_gen[req->owner_slot] == req->slot_gen;

        if (deliver && req->op == MC_OP_GET && status == MC_STATUS_OK) {
            uint64_t cur_uc = ms ? ms->unclaimed_bytes : 0u;
            if (cur_uc > MC_MAX_UNCLAIMED_BYTES || MC_MAX_UNCLAIMED_BYTES - cur_uc < (uint64_t)got_len) {
                free(got_data);
                got_data = NULL;
                got_len = 0u;
                status = MC_STATUS_QUOTA;
            } else {
                McUnclaimed *uc = (McUnclaimed *)calloc(1u, sizeof(McUnclaimed));
                if (!uc) {
                    free(got_data);
                    got_data = NULL;
                    got_len = 0u;
                    status = MC_STATUS_IO_ERR;
                } else {
                    uc->id = req->id;
                    uc->owner_slot = req->owner_slot;
                    uc->slot_gen = req->slot_gen;
                    memcpy(uc->mod_id, req->mod_id, req->mod_len + 1u);
                    uc->data = got_data;
                    uc->len = got_len;
                    uc->next = s->unclaimed_head;
                    s->unclaimed_head = uc;
                    got_data = NULL;
                    if (ms) ms->unclaimed_bytes = mc_sat_add(ms->unclaimed_bytes, (uint64_t)got_len);
                }
            }
        } else {
            free(got_data);
            got_data = NULL;
        }

        if (deliver) {
            McDoneNode *dn = (McDoneNode *)calloc(1u, sizeof(McDoneNode));
            if (dn) {
                dn->id = req->id;
                dn->world_epoch = req->world_epoch;
                dn->owner_slot = req->owner_slot;
                dn->slot_gen = req->slot_gen;
                memcpy(dn->mod_id, req->mod_id, req->mod_len + 1u);
                dn->op = req->op;
                dn->status = status;
                dn->len = got_len;
                if (s->done_tail) {
                    s->done_tail->next = dn;
                } else {
                    s->done_head = dn;
                }
                s->done_tail = dn;
                if (ms) ms->unpolled_done++;
            }
        }

        s->active_op = 0;
        if (s->q_head == NULL) {
            mc_cond_broadcast(&s->cv_idle);
        }
        mc_mutex_unlock(&s->lock);
        mc_req_free(req);
    }
}

#ifdef _WIN32
static unsigned __stdcall mc_worker_entry(void *arg) {
    mc_worker_loop((McStore *)arg);
    return 0u;
}
#else
static void *mc_worker_entry(void *arg) {
    mc_worker_loop((McStore *)arg);
    return NULL;
}
#endif

static int mc_ensure_worker_locked(McStore *s) {
    if (s->worker_started) return 1;
    if (s->stopping) return 0;
#ifdef _WIN32
    uintptr_t th = _beginthreadex(
        NULL,
        MC_WORKER_STACK_BYTES,
        mc_worker_entry,
        s,
        STACK_SIZE_PARAM_IS_A_RESERVATION,
        NULL
    );
    if (th == 0u) return 0;
    s->worker = (HANDLE)th;
#else
    pthread_attr_t attr;
    if (pthread_attr_init(&attr) != 0) return 0;
    (void)pthread_attr_setstacksize(&attr, (size_t)MC_WORKER_STACK_BYTES);
    int rc = pthread_create(&s->worker, &attr, mc_worker_entry, s);
    (void)pthread_attr_destroy(&attr);
    if (rc != 0) return 0;
#endif
    s->worker_started = 1;
    return 1;
}

// ---------------------------------------------------------------------------
// Exported FFI API (msys_cache_*)
// ---------------------------------------------------------------------------

uint64_t msys_cache_create(void) {
    McStore *s = (McStore *)calloc(1u, sizeof(McStore));
    if (!s) return 0u;
    if (!mc_mutex_init(&s->lock)) {
        free(s);
        return 0u;
    }
    if (!mc_cond_init(&s->cv_work)) {
        mc_mutex_destroy(&s->lock);
        free(s);
        return 0u;
    }
    if (!mc_cond_init(&s->cv_idle)) {
        mc_cond_destroy(&s->cv_work);
        mc_mutex_destroy(&s->lock);
        free(s);
        return 0u;
    }
    if (!mc_cond_init(&s->cv_exit)) {
        mc_cond_destroy(&s->cv_idle);
        mc_cond_destroy(&s->cv_work);
        mc_mutex_destroy(&s->lock);
        free(s);
        return 0u;
    }
    s->next_id = 1u;
    s->total_quota_bytes = MC_DEFAULT_TOTAL_QUOTA;
    s->default_mod_quota_bytes = MC_DEFAULT_MOD_QUOTA;
    s->min_free_disk_bytes = MC_DEFAULT_MIN_FREE;
    for (size_t i = 0u; i < MC_MAX_MOD_SLOTS; i++) s->slot_gen[i] = 1u;

    mc_mutex_lock(&g_mc_reg_lock);
    uint64_t handle = 0u;
    for (size_t i = 0u; i < MC_MAX_STORES; i++) {
        if (g_mc_slots[i].store == NULL) {
            uint64_t ng = (g_mc_slots[i].gen + 1u) & MC_GEN_MASK;
            if (ng == 0u) ng = 1u;
            g_mc_slots[i].gen = ng;
            g_mc_slots[i].store = s;
            handle = mc_encode_handle(i, ng);
            break;
        }
    }
    mc_mutex_unlock(&g_mc_reg_lock);
    if (handle == 0u) {
        mc_store_free(s);
    }
    return handle;
}

int32_t msys_cache_destroy(uint64_t handle, uint32_t timeout_ms) {
    if (handle == 0u || (handle & MC_ALIGN_MASK) != 0u) return -1;
    uint64_t shifted = handle >> MC_ALIGN_BITS;
    size_t idx = (size_t)(shifted & MC_SLOT_MASK);
    uint64_t gen = shifted >> MC_SLOT_BITS;
    if (gen == 0u) return -1;

    mc_mutex_lock(&g_mc_reg_lock);
    if (g_mc_slots[idx].gen != gen || g_mc_slots[idx].store == NULL || g_mc_slots[idx].store->destroying) {
        mc_mutex_unlock(&g_mc_reg_lock);
        return -1;
    }
    McStore *s = g_mc_slots[idx].store;
    s->destroying = 1;
    g_mc_slots[idx].store = NULL;
    while (s->pins > 0u) {
        mc_cond_wait(&g_mc_reg_cv, &g_mc_reg_lock);
    }
    mc_mutex_unlock(&g_mc_reg_lock);

    mc_mutex_lock(&s->lock);
    s->stopping = 1;
    if (!s->worker_started) {
        mc_mutex_unlock(&s->lock);
        mc_store_free(s);
        return 0;
    }
    mc_cond_broadcast(&s->cv_work);
    uint64_t start = mc_now_ms();
    while (!s->worker_exited) {
        uint64_t elapsed = mc_now_ms() - start;
        if (elapsed >= (uint64_t)timeout_ms) break;
        uint32_t rem = (uint32_t)((uint64_t)timeout_ms - elapsed);
        if (!mc_cond_wait_ms(&s->cv_exit, &s->lock, rem)) {
            if (!s->worker_exited) break;
        }
    }
    if (s->worker_exited) {
        mc_thread_t th = s->worker;
        mc_mutex_unlock(&s->lock);
#ifdef _WIN32
        (void)WaitForSingleObject(th, INFINITE);
        (void)CloseHandle(th);
#else
        (void)pthread_join(th, NULL);
#endif
        mc_store_free(s);
        return 0;
    }

    // Bounded timeout expired: let the worker discard remaining work and free s on exit.
    s->discarding = 1;
    s->detached = 1;
    mc_thread_t th = s->worker;
    mc_cond_broadcast(&s->cv_work);
    mc_mutex_unlock(&s->lock);
#ifdef _WIN32
    (void)CloseHandle(th);
#else
    (void)pthread_detach(th);
#endif
    return -2;
}

int32_t msys_cache_set_quota(uint64_t handle, const uint8_t *mod_id, size_t mod_id_len, uint64_t quota_bytes) {
    if (mod_id_len > 0u && !mc_valid_mod_id(mod_id, mod_id_len)) return -2;
    uint64_t clamped = quota_bytes > MC_MAX_QUOTA_BYTES ? MC_MAX_QUOTA_BYTES : quota_bytes;
    McStore *s = mc_pin(handle);
    if (!s) return -1;
    int32_t rc = 0;
    mc_mutex_lock(&s->lock);
    if (mod_id_len == 0u) {
        s->total_quota_bytes = clamped;
    } else {
        char mbuf[MC_MAX_MOD_ID + 1u];
        memcpy(mbuf, mod_id, mod_id_len);
        mbuf[mod_id_len] = '\0';
        McModState *ms = mc_mod_get_or_add_locked(s, mbuf);
        if (!ms) {
            rc = -5;
        } else {
            ms->quota_bytes = clamped;
            ms->has_custom_quota = 1;
        }
    }
    mc_mutex_unlock(&s->lock);
    mc_unpin(s);
    return rc;
}

int32_t msys_cache_set_min_free_bytes(uint64_t handle, uint64_t min_free_bytes) {
    McStore *s = mc_pin(handle);
    if (!s) return -1;
    mc_mutex_lock(&s->lock);
    s->min_free_disk_bytes = min_free_bytes;
    mc_mutex_unlock(&s->lock);
    mc_unpin(s);
    return 0;
}

uint64_t msys_cache_submit(
    uint64_t handle,
    uint32_t owner_slot,
    uint32_t op_flags,
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    const uint8_t *world_key, size_t world_key_len,
    uint64_t world_epoch,
    uint64_t ns,
    uint64_t key,
    const uint8_t *data, size_t data_len
) {
    uint8_t op = (uint8_t)(op_flags & 0xFFu);
    uint8_t has_ns = (op_flags & MC_OP_FLAG_HAS_NS) != 0u ? 1u : 0u;
    if (owner_slot >= MC_MAX_MOD_SLOTS) return 0u;
    if (op != MC_OP_GET && op != MC_OP_PUT && op != MC_OP_DELETE && op != MC_OP_CLEAR && op != MC_OP_FLUSH) {
        return 0u;
    }
    if (op == MC_OP_PUT) {
        if (data_len > (size_t)MC_MAX_ENTRY_BYTES) return 0u;
        if (data_len > 0u && !data) return 0u;
    } else if (data_len != 0u) {
        return 0u;
    }
    if (mc_valid_game_dir(game_dir, game_dir_len) != MC_FS_OK) return 0u;
    if (!mc_valid_mod_id(mod_id, mod_id_len)) return 0u;
    if (!mc_valid_world_key(world_key, world_key_len)) return 0u;

    McStore *s = mc_pin(handle);
    if (!s) return 0u;

    McReq *req = (McReq *)calloc(1u, sizeof(McReq));
    if (!req) {
        mc_unpin(s);
        return 0u;
    }
    req->game_dir = (char *)malloc(game_dir_len + 1u);
    if (!req->game_dir) {
        mc_req_free(req);
        mc_unpin(s);
        return 0u;
    }
    memcpy(req->game_dir, game_dir, game_dir_len);
    req->game_dir[game_dir_len] = '\0';
    req->game_dir_len = game_dir_len;
    memcpy(req->mod_id, mod_id, mod_id_len);
    req->mod_id[mod_id_len] = '\0';
    req->mod_len = mod_id_len;
    memcpy(req->world_key, world_key, MC_WORLD_KEY_LEN);
    req->world_key[MC_WORLD_KEY_LEN] = '\0';
    req->owner_slot = owner_slot;
    req->op = op;
    req->has_ns = has_ns;
    req->world_epoch = world_epoch;
    req->ns = ns;
    req->key = key;
    if (op == MC_OP_PUT && data_len > 0u) {
        req->data = (uint8_t *)malloc(data_len);
        if (!req->data) {
            mc_req_free(req);
            mc_unpin(s);
            return 0u;
        }
        memcpy(req->data, data, data_len);
        req->data_len = (uint32_t)data_len;
    }

    uint64_t id = 0u;
    mc_mutex_lock(&s->lock);
    if (!s->stopping) {
        McModState *ms = mc_mod_get_or_add_locked(s, req->mod_id);
        int ok = (ms != NULL)
            && (ms->pending_ops < MC_MAX_PENDING_OPS)
            && (ms->unpolled_done < MC_MAX_UNPOLLED_DONE);
        if (ok && op == MC_OP_GET && ms->unclaimed_bytes >= MC_MAX_UNCLAIMED_BYTES) {
            ok = 0;
        }
        if (ok && op == MC_OP_PUT && (ms->pending_put_bytes > MC_MAX_PENDING_PUT_BYTES || MC_MAX_PENDING_PUT_BYTES - ms->pending_put_bytes < (uint64_t)data_len)) {
            ok = 0;
        }
        if (ok && mc_ensure_worker_locked(s)) {
            id = s->next_id++;
            if (s->next_id == 0u) s->next_id = 1u;
            req->id = id;
            req->slot_gen = s->slot_gen[owner_slot];
            if (s->q_tail) {
                s->q_tail->next = req;
            } else {
                s->q_head = req;
            }
            s->q_tail = req;
            s->q_len++;
            ms->pending_ops++;
            if (op == MC_OP_PUT) {
                ms->pending_put_bytes = mc_sat_add(ms->pending_put_bytes, (uint64_t)data_len);
            }
            mc_cond_signal(&s->cv_work);
            req = NULL;
        }
    }
    mc_mutex_unlock(&s->lock);

    if (req) mc_req_free(req);
    mc_unpin(s);
    return id;
}

uint32_t msys_cache_poll(
    uint64_t handle,
    uint32_t owner_slot,
    const uint8_t *mod_id, size_t mod_id_len,
    uint32_t max_items,
    uint8_t *out, size_t out_len
) {
    if (owner_slot >= MC_MAX_MOD_SLOTS || max_items == 0u || !out) return 0u;
    if (!mc_valid_mod_id(mod_id, mod_id_len)) return 0u;
    size_t cap_items = out_len / MC_DONE_WIRE_BYTES;
    if (cap_items == 0u) return 0u;
    if ((size_t)max_items < cap_items) cap_items = (size_t)max_items;

    char mbuf[MC_MAX_MOD_ID + 1u];
    memcpy(mbuf, mod_id, mod_id_len);
    mbuf[mod_id_len] = '\0';

    McStore *s = mc_pin(handle);
    if (!s) return 0u;

    uint32_t written = 0u;
    mc_mutex_lock(&s->lock);
    uint64_t cur_gen = s->slot_gen[owner_slot];
    McModState *ms = mc_mod_find_locked(s, mbuf);
    McDoneNode *prev = NULL;
    McDoneNode *cur = s->done_head;
    while (cur != NULL && (size_t)written < cap_items) {
        McDoneNode *nx = cur->next;
        if (cur->owner_slot == owner_slot && cur->slot_gen == cur_gen && strcmp(cur->mod_id, mbuf) == 0) {
            uint8_t *dst = out + (size_t)written * MC_DONE_WIRE_BYTES;
            mc_put_u64_le(dst + 0u, cur->id);
            mc_put_u64_le(dst + 8u, cur->world_epoch);
            dst[16] = cur->op;
            dst[17] = cur->status;
            mc_put_u16_le(dst + 18u, 0u);
            mc_put_u32_le(dst + 20u, cur->len);
            written++;
            if (prev) prev->next = nx; else s->done_head = nx;
            if (s->done_tail == cur) s->done_tail = prev;
            if (ms && ms->unpolled_done > 0u) ms->unpolled_done--;
            free(cur);
        } else {
            prev = cur;
        }
        cur = nx;
    }
    mc_mutex_unlock(&s->lock);
    mc_unpin(s);
    return written;
}

static int64_t mc_take_impl(
    uint64_t handle,
    uint32_t owner_slot,
    const uint8_t *mod_id, size_t mod_id_len,
    uint64_t req_id,
    uint8_t *dst, size_t dst_cap,
    uint64_t *total_len_out
) {
    if (total_len_out) *total_len_out = 0u;
    if (owner_slot >= MC_MAX_MOD_SLOTS || req_id == 0u) return MC_TAKE_MISSING;
    if (dst_cap > 0u && !dst) return MC_TAKE_MISSING;
    if (!mc_valid_mod_id(mod_id, mod_id_len)) return MC_TAKE_MISSING;

    char mbuf[MC_MAX_MOD_ID + 1u];
    memcpy(mbuf, mod_id, mod_id_len);
    mbuf[mod_id_len] = '\0';

    McStore *s = mc_pin(handle);
    if (!s) return MC_TAKE_MISSING;

    int64_t res = MC_TAKE_MISSING;
    uint8_t *to_copy = NULL;
    uint32_t copy_len = 0u;

    mc_mutex_lock(&s->lock);
    uint64_t cur_gen = s->slot_gen[owner_slot];
    McUnclaimed *prev = NULL;
    McUnclaimed *cur = s->unclaimed_head;
    while (cur != NULL) {
        if (cur->id == req_id && cur->owner_slot == owner_slot && cur->slot_gen == cur_gen && strcmp(cur->mod_id, mbuf) == 0) {
            if (total_len_out) *total_len_out = (uint64_t)cur->len;
            if ((size_t)cur->len > dst_cap) {
                res = MC_TAKE_TOO_SMALL;
                break;
            }
            if (prev) prev->next = cur->next; else s->unclaimed_head = cur->next;
            McModState *ms = mc_mod_find_locked(s, mbuf);
            if (ms) ms->unclaimed_bytes = mc_sat_sub(ms->unclaimed_bytes, (uint64_t)cur->len);
            to_copy = cur->data;
            copy_len = cur->len;
            free(cur);
            res = (int64_t)copy_len;
            break;
        }
        prev = cur;
        cur = cur->next;
    }
    mc_mutex_unlock(&s->lock);
    mc_unpin(s);

    if (res > 0 && to_copy != NULL && copy_len > 0u) {
        memcpy(dst, to_copy, (size_t)copy_len);
    }
    free(to_copy);
    return res;
}

int64_t msys_cache_take(
    uint64_t handle,
    uint32_t owner_slot,
    const uint8_t *mod_id, size_t mod_id_len,
    uint64_t req_id,
    uint8_t *out, size_t out_len,
    uint64_t *total_len_out
) {
    return mc_take_impl(handle, owner_slot, mod_id, mod_id_len, req_id, out, out_len, total_len_out);
}

int64_t msys_cache_take_to_addr(
    uint64_t handle,
    uint32_t owner_slot,
    const uint8_t *mod_id, size_t mod_id_len,
    uint64_t req_id,
    uint64_t dst_addr,
    uint32_t dst_cap,
    uint64_t *total_len_out
) {
    if (dst_cap > 0u && (dst_addr == 0u || (uint64_t)(uintptr_t)dst_addr != dst_addr || dst_addr > UINT64_MAX - (uint64_t)dst_cap)) {
        if (total_len_out) *total_len_out = 0u;
        return MC_TAKE_MISSING;
    }
    uint8_t *dst = dst_cap > 0u ? (uint8_t *)(uintptr_t)dst_addr : NULL;
    return mc_take_impl(handle, owner_slot, mod_id, mod_id_len, req_id, dst, (size_t)dst_cap, total_len_out);
}

int32_t msys_cache_stats(
    uint64_t handle,
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    const uint8_t *world_key, size_t world_key_len,
    uint64_t world_epoch,
    uint8_t *out, size_t out_len
) {
    if (!out || out_len < MC_STATS_WIRE_BYTES) return -1;
    memset(out, 0, MC_STATS_WIRE_BYTES);

    int valid_mod = mc_valid_mod_id(mod_id, mod_id_len);
    int valid_gdir = mc_valid_game_dir(game_dir, game_dir_len) == MC_FS_OK;
    int valid_wk = mc_valid_world_key(world_key, world_key_len);

    McStore *s = mc_pin(handle);
    if (!s) {
        mc_put_u64_le(out + 8u, MC_DEFAULT_MOD_QUOTA);
        mc_put_u64_le(out + 24u, MC_DEFAULT_TOTAL_QUOTA);
        mc_put_u64_le(out + 40u, world_epoch);
        return -1;
    }

    uint64_t used = 0u;
    uint64_t quota = MC_DEFAULT_MOD_QUOTA;
    uint64_t total_used = 0u;
    uint64_t total_quota = MC_DEFAULT_TOTAL_QUOTA;
    uint64_t entries = 0u;
    uint32_t pending = 0u;
    uint32_t flags = 0u;

    mc_mutex_lock(&s->lock);
    quota = s->default_mod_quota_bytes;
    total_quota = s->total_quota_bytes;
    if (s->disk_low) flags |= MC_STATS_FLAG_DISK_LOW;

    char mbuf[MC_MAX_MOD_ID + 1u];
    if (valid_mod) {
        memcpy(mbuf, mod_id, mod_id_len);
        mbuf[mod_id_len] = '\0';
        McModState *ms = mc_mod_find_locked(s, mbuf);
        if (ms) {
            if (ms->has_custom_quota) quota = ms->quota_bytes;
            pending = ms->pending_ops;
        }
    }
    if (valid_gdir) {
        McRootUsage *ru = mc_root_find_locked(s, (const char *)game_dir, game_dir_len);
        if (ru) total_used = ru->total_bytes;
    }
    if (valid_gdir && valid_mod && valid_wk) {
        flags |= MC_STATS_FLAG_ACTIVE;
        char wbuf[MC_WORLD_KEY_LEN + 1u];
        memcpy(wbuf, world_key, MC_WORLD_KEY_LEN);
        wbuf[MC_WORLD_KEY_LEN] = '\0';
        McBucket *b = mc_bucket_find_locked(s, (const char *)game_dir, game_dir_len, mbuf, wbuf);
        if (b) {
            used = b->used_bytes;
            entries = b->entry_count;
        }
    }
    mc_mutex_unlock(&s->lock);
    mc_unpin(s);

    mc_put_u64_le(out + 0u, used);
    mc_put_u64_le(out + 8u, quota);
    mc_put_u64_le(out + 16u, total_used);
    mc_put_u64_le(out + 24u, total_quota);
    mc_put_u64_le(out + 32u, entries);
    mc_put_u64_le(out + 40u, world_epoch);
    mc_put_u32_le(out + 48u, pending);
    mc_put_u32_le(out + 52u, flags);
    return 0;
}

static void mc_drop_slot_locked(McStore *s, uint32_t slot, int all_slots) {
    if (all_slots) {
        for (size_t i = 0u; i < MC_MAX_MOD_SLOTS; i++) {
            s->slot_gen[i]++;
            if (s->slot_gen[i] == 0u) s->slot_gen[i] = 1u;
        }
    } else if (slot < MC_MAX_MOD_SLOTS) {
        s->slot_gen[slot]++;
        if (s->slot_gen[slot] == 0u) s->slot_gen[slot] = 1u;
    } else {
        return;
    }

    McDoneNode *dp = NULL;
    McDoneNode *dc = s->done_head;
    while (dc != NULL) {
        McDoneNode *nx = dc->next;
        if (all_slots || dc->owner_slot == slot) {
            if (dp) dp->next = nx; else s->done_head = nx;
            if (s->done_tail == dc) s->done_tail = dp;
            McModState *ms = mc_mod_find_locked(s, dc->mod_id);
            if (ms && ms->unpolled_done > 0u) ms->unpolled_done--;
            free(dc);
        } else {
            dp = dc;
        }
        dc = nx;
    }

    McUnclaimed *up = NULL;
    McUnclaimed *uc = s->unclaimed_head;
    while (uc != NULL) {
        McUnclaimed *nx = uc->next;
        if (all_slots || uc->owner_slot == slot) {
            if (up) up->next = nx; else s->unclaimed_head = nx;
            McModState *ms = mc_mod_find_locked(s, uc->mod_id);
            if (ms) ms->unclaimed_bytes = mc_sat_sub(ms->unclaimed_bytes, (uint64_t)uc->len);
            free(uc->data);
            free(uc);
        } else {
            up = uc;
        }
        uc = nx;
    }
}

void msys_cache_drop_slot(uint64_t handle, uint32_t owner_slot) {
    if (owner_slot >= MC_MAX_MOD_SLOTS) return;
    McStore *s = mc_pin(handle);
    if (!s) return;
    mc_mutex_lock(&s->lock);
    mc_drop_slot_locked(s, owner_slot, 0);
    mc_mutex_unlock(&s->lock);
    mc_unpin(s);
}

uint64_t msys_cache_drop_slot_addr(void) {
    void (*fn)(uint64_t, uint32_t) = &msys_cache_drop_slot;
    uintptr_t addr = 0u;
    memcpy(&addr, &fn, sizeof(addr));
    return (uint64_t)addr;
}

void msys_cache_drop_all_slots(uint64_t handle) {
    McStore *s = mc_pin(handle);
    if (!s) return;
    mc_mutex_lock(&s->lock);
    mc_drop_slot_locked(s, 0u, 1);
    mc_mutex_unlock(&s->lock);
    mc_unpin(s);
}

int32_t msys_cache_wait_idle(uint64_t handle, uint32_t timeout_ms) {
    McStore *s = mc_pin(handle);
    if (!s) return -1;
    int32_t rc = 0;
    mc_mutex_lock(&s->lock);
    uint64_t start = mc_now_ms();
    while ((s->q_head != NULL || s->active_op != 0) && !s->worker_exited) {
        uint64_t elapsed = mc_now_ms() - start;
        if (elapsed >= (uint64_t)timeout_ms) {
            rc = -2;
            break;
        }
        uint32_t rem = (uint32_t)((uint64_t)timeout_ms - elapsed);
        if (!mc_cond_wait_ms(&s->cv_idle, &s->lock, rem)) {
            if ((s->q_head != NULL || s->active_op != 0) && !s->worker_exited) {
                rc = -2;
                break;
            }
        }
    }
    mc_mutex_unlock(&s->lock);
    mc_unpin(s);
    return rc;
}

// ---------------------------------------------------------------------------
// Stateless CLI helpers: msys_cache_dir_list / msys_cache_dir_clear
// ---------------------------------------------------------------------------

static int mc_emit_span(const uint8_t *src, size_t n, uint64_t *total, uint64_t offset, uint8_t *out, size_t out_len) {
    if (*total > (uint64_t)INT64_MAX - (uint64_t)n) return 0;
    uint64_t start = *total;
    uint64_t end = start + (uint64_t)n;
    if (out_len > 0u && end > offset) {
        uint64_t win_end = offset > UINT64_MAX - (uint64_t)out_len ? UINT64_MAX : offset + (uint64_t)out_len;
        if (start < win_end) {
            uint64_t cs = start > offset ? start : offset;
            uint64_t ce = end < win_end ? end : win_end;
            memcpy(out + (size_t)(cs - offset), src + (size_t)(cs - start), (size_t)(ce - cs));
        }
    }
    *total = end;
    return 1;
}

int64_t msys_cache_dir_list(
    const uint8_t *game_dir, size_t game_dir_len,
    uint64_t offset,
    uint8_t *out, size_t out_len
) {
    if (out_len > 0u && !out) return MC_FS_BAD_PATH;
    int grc = mc_valid_game_dir(game_dir, game_dir_len);
    if (grc != MC_FS_OK) return grc;

    McDir root;
    int rc = mc_dir_open_root(game_dir, game_dir_len, 0, &root);
    if (rc == MC_FS_NOT_FOUND) return 0;
    if (rc != MC_FS_OK) return rc;

    McListVec rows;
    memset(&rows, 0, sizeof(rows));
    McRootScanCtx rs;
    rs.root_dir = &root;
    rs.rows = &rows;
    rs.total_shard_bytes = 0u;
    rc = mc_dir_foreach(&root, mc_scan_root_cb, &rs);
    mc_dir_close(&root);
    if (rc != MC_FS_OK) {
        free(rows.items);
        return rc;
    }

    if (rows.len > 1u) {
        qsort(rows.items, rows.len, sizeof(McListRow), mc_list_cmp);
    }

    uint64_t total = 0u;
    char line[MC_MAX_MOD_ID + MC_WORLD_KEY_LEN + 96u];
    char num[24];
    for (size_t i = 0u; i < rows.len; i++) {
        const McListRow *r = &rows.items[i];
        size_t pos = 0u;
        size_t ml = strlen(r->mod_id);
        memcpy(line + pos, r->mod_id, ml); pos += ml;
        line[pos++] = '\t';
        memcpy(line + pos, r->world_key, MC_WORLD_KEY_LEN); pos += MC_WORLD_KEY_LEN;
        line[pos++] = '\t';
        size_t n1 = mc_fmt_u64(num, (uint64_t)r->shard_count);
        memcpy(line + pos, num, n1); pos += n1;
        line[pos++] = '\t';
        size_t n2 = mc_fmt_u64(num, r->shard_bytes);
        memcpy(line + pos, num, n2); pos += n2;
        line[pos++] = '\t';
        size_t n3 = mc_fmt_u64(num, r->total_bytes);
        memcpy(line + pos, num, n3); pos += n3;
        line[pos++] = '\n';
        if (!mc_emit_span((const uint8_t *)line, pos, &total, offset, out, out_len)) {
            free(rows.items);
            return MC_FS_TOO_LARGE;
        }
    }
    free(rows.items);
    return (int64_t)total;
}

typedef struct McNameVec {
    char (*items)[MC_MAX_MOD_ID + 1u];
    size_t len;
    size_t cap;
} McNameVec;

static int mc_name_push(McNameVec *v, const char *name, size_t nlen) {
    if (nlen > MC_MAX_MOD_ID || v->len >= MC_MAX_DIR_SCAN) return 0;
    if (v->len == v->cap) {
        size_t ncap = v->cap == 0u ? 16u : v->cap * 2u;
        if (ncap > MC_MAX_DIR_SCAN) ncap = MC_MAX_DIR_SCAN;
        char (*ni)[MC_MAX_MOD_ID + 1u] = (char (*)[MC_MAX_MOD_ID + 1u])realloc(v->items, ncap * (MC_MAX_MOD_ID + 1u));
        if (!ni) return 0;
        v->items = ni;
        v->cap = ncap;
    }
    memcpy(v->items[v->len], name, nlen);
    v->items[v->len][nlen] = '\0';
    v->len++;
    return 1;
}

typedef struct McCollectCtx {
    McNameVec *names;
    int kind; // 0 = mod_id, 1 = world_key, 2 = managed file
    int saw_symlink;
} McCollectCtx;

static int mc_collect_cb(void *ctx, const char *name, size_t nlen, int is_dir, int is_link, uint64_t fsize) {
    (void)fsize;
    McCollectCtx *cc = (McCollectCtx *)ctx;
    int matches = 0;
    if (cc->kind == 0) {
        matches = mc_valid_mod_id((const uint8_t *)name, nlen);
    } else if (cc->kind == 1) {
        matches = mc_valid_world_key((const uint8_t *)name, nlen);
    } else {
        matches = mc_is_managed_cache_file(name, nlen, NULL);
    }
    if (!matches) return MC_FS_OK;
    if (is_link) {
        cc->saw_symlink = 1;
        return MC_FS_OK;
    }
    if (cc->kind < 2 && !is_dir) return MC_FS_OK;
    if (cc->kind == 2 && is_dir) return MC_FS_OK;
    if (!mc_name_push(cc->names, name, nlen)) return MC_FS_TOO_LARGE;
    return MC_FS_OK;
}

static int mc_clear_world_dir(
    McDir *mod_dir,
    const char *world_key,
    uint64_t *rm_files,
    uint64_t *rm_bytes,
    uint64_t *rm_worlds
) {
    McDir wd;
    int rc = mc_dir_open_child(mod_dir, world_key, MC_WORLD_KEY_LEN, &wd);
    if (rc == MC_FS_NOT_FOUND) return MC_FS_OK;
    if (rc != MC_FS_OK) return rc;

    McNameVec files;
    memset(&files, 0, sizeof(files));
    McCollectCtx cc;
    cc.names = &files;
    cc.kind = 2;
    cc.saw_symlink = 0;
    rc = mc_dir_foreach(&wd, mc_collect_cb, &cc);
    if (rc != MC_FS_OK) {
        free(files.items);
        mc_dir_close(&wd);
        return rc;
    }

    int err_rc = cc.saw_symlink ? MC_FS_SYMLINK : MC_FS_OK;
    uint64_t local_rm = 0u;
    for (size_t i = 0u; i < files.len; i++) {
        uint64_t sz = 0u;
        int urc = mc_dir_unlink_file(&wd, files.items[i], &sz);
        if (urc == MC_FS_OK) {
            local_rm++;
            *rm_files = mc_sat_add(*rm_files, 1u);
            *rm_bytes = mc_sat_add(*rm_bytes, sz);
        } else if (urc != MC_FS_NOT_FOUND && err_rc == MC_FS_OK) {
            err_rc = urc;
        }
    }
    free(files.items);
    mc_dir_close(&wd);

    int rrc = mc_dir_rmdir_empty(mod_dir, world_key);
    if (rrc == MC_FS_OK || local_rm > 0u) {
        *rm_worlds = mc_sat_add(*rm_worlds, 1u);
    } else if (rrc == MC_FS_SYMLINK && err_rc == MC_FS_OK) {
        err_rc = MC_FS_SYMLINK;
    }
    return err_rc;
}

static int mc_clear_mod_dir(
    McDir *root_dir,
    const char *mod_id,
    const char *world_filter, // NULL = all
    uint64_t *rm_files,
    uint64_t *rm_bytes,
    uint64_t *rm_worlds
) {
    McDir md;
    int rc = mc_dir_open_child(root_dir, mod_id, strlen(mod_id), &md);
    if (rc == MC_FS_NOT_FOUND) return MC_FS_OK;
    if (rc != MC_FS_OK) return rc;

    int err_rc = MC_FS_OK;
    if (world_filter != NULL) {
        err_rc = mc_clear_world_dir(&md, world_filter, rm_files, rm_bytes, rm_worlds);
    } else {
        McNameVec worlds;
        memset(&worlds, 0, sizeof(worlds));
        McCollectCtx cc;
        cc.names = &worlds;
        cc.kind = 1;
        cc.saw_symlink = 0;
        rc = mc_dir_foreach(&md, mc_collect_cb, &cc);
        if (rc != MC_FS_OK) {
            free(worlds.items);
            mc_dir_close(&md);
            return rc;
        }
        if (cc.saw_symlink) err_rc = MC_FS_SYMLINK;
        for (size_t i = 0u; i < worlds.len; i++) {
            int wrc = mc_clear_world_dir(&md, worlds.items[i], rm_files, rm_bytes, rm_worlds);
            if (wrc != MC_FS_OK && err_rc == MC_FS_OK) err_rc = wrc;
        }
        free(worlds.items);
    }
    mc_dir_close(&md);
    (void)mc_dir_rmdir_empty(root_dir, mod_id);
    return err_rc;
}

int32_t msys_cache_dir_clear(
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_filter, size_t mod_filter_len,
    const uint8_t *world_filter, size_t world_filter_len,
    uint64_t *removed_files_out,
    uint64_t *removed_bytes_out,
    uint64_t *removed_worlds_out
) {
    uint64_t rm_files = 0u;
    uint64_t rm_bytes = 0u;
    uint64_t rm_worlds = 0u;
    if (removed_files_out) *removed_files_out = 0u;
    if (removed_bytes_out) *removed_bytes_out = 0u;
    if (removed_worlds_out) *removed_worlds_out = 0u;

    int grc = mc_valid_game_dir(game_dir, game_dir_len);
    if (grc != MC_FS_OK) return grc;
    if (mod_filter_len > 0u && !mc_valid_mod_id(mod_filter, mod_filter_len)) return MC_FS_BAD_PATH;
    if (world_filter_len > 0u && !mc_valid_world_key(world_filter, world_filter_len)) return MC_FS_BAD_PATH;

    char mbuf[MC_MAX_MOD_ID + 1u];
    const char *mf = NULL;
    if (mod_filter_len > 0u) {
        memcpy(mbuf, mod_filter, mod_filter_len);
        mbuf[mod_filter_len] = '\0';
        mf = mbuf;
    }
    char wbuf[MC_WORLD_KEY_LEN + 1u];
    const char *wf = NULL;
    if (world_filter_len > 0u) {
        memcpy(wbuf, world_filter, MC_WORLD_KEY_LEN);
        wbuf[MC_WORLD_KEY_LEN] = '\0';
        wf = wbuf;
    }

    McDir root;
    int rc = mc_dir_open_root(game_dir, game_dir_len, 0, &root);
    if (rc == MC_FS_NOT_FOUND) return MC_FS_OK;
    if (rc != MC_FS_OK) return rc;

    int err_rc = MC_FS_OK;
    if (mf != NULL) {
        err_rc = mc_clear_mod_dir(&root, mf, wf, &rm_files, &rm_bytes, &rm_worlds);
    } else {
        McNameVec mods;
        memset(&mods, 0, sizeof(mods));
        McCollectCtx cc;
        cc.names = &mods;
        cc.kind = 0;
        cc.saw_symlink = 0;
        rc = mc_dir_foreach(&root, mc_collect_cb, &cc);
        if (rc != MC_FS_OK) {
            free(mods.items);
            mc_dir_close(&root);
            return rc;
        }
        if (cc.saw_symlink) err_rc = MC_FS_SYMLINK;
        for (size_t i = 0u; i < mods.len; i++) {
            int mrc = mc_clear_mod_dir(&root, mods.items[i], wf, &rm_files, &rm_bytes, &rm_worlds);
            if (mrc != MC_FS_OK && err_rc == MC_FS_OK) err_rc = mrc;
        }
        free(mods.items);
    }
    mc_dir_close(&root);

    if (removed_files_out) *removed_files_out = rm_files;
    if (removed_bytes_out) *removed_bytes_out = rm_bytes;
    if (removed_worlds_out) *removed_worlds_out = rm_worlds;
    return err_rc;
}
