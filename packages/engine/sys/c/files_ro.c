// Stateless, symlink-refusing, read-only per-mod folder access for marrow.Files.
// Confines every list and read to <game_dir>/config/<mod_id>/ or
// <game_dir>/exports/<mod_id>/ without following symlinks, junctions, or
// reparse points on <mod_id> or any child component (and, for exports, on
// the exports/ directory itself).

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
#include <windows.h>
#else
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

#define MSYS_FILES_ERR_NOT_FOUND (-1)
#define MSYS_FILES_ERR_BAD_PATH  (-2)
#define MSYS_FILES_ERR_TOO_LARGE (-3)
#define MSYS_FILES_ERR_SYMLINK   (-4)
#define MSYS_FILES_ERR_IO        (-5)
#define MSYS_FILES_ERR_NOT_DIR   (-6)
#define MSYS_FILES_ERR_NOT_FILE  (-7)
#define MSYS_FILES_ERR_BAD_EXT   (-8)

#define MSYS_FILES_MAX_GAME_DIR     3072u
#define MSYS_FILES_MAX_MOD_ID       64u
#define MSYS_FILES_MAX_REL_PATH     1024u
#define MSYS_FILES_MAX_EXPORT_DEPTH 32u
#define MSYS_FILES_MAX_RAW_SCAN  65536u
#define MSYS_FILES_WPATH_CAP     4352u
#define MSYS_FILES_DIR_BUF_BYTES 65536u

#define MSYS_FNV_OFFSET 14695981039346656037ULL
#define MSYS_FNV_PRIME  1099511628211ULL

static uint64_t msys_fnv_bytes(uint64_t h, const uint8_t *p, size_t n) {
    for (size_t i = 0u; i < n; i++) {
        h ^= (uint64_t)p[i];
        h *= MSYS_FNV_PRIME;
    }
    return h;
}

static uint64_t msys_fnv_u64(uint64_t h, uint64_t v) {
    uint8_t b[8];
    for (size_t i = 0u; i < 8u; i++) {
        b[i] = (uint8_t)((v >> (i * 8u)) & 0xFFu);
    }
    return msys_fnv_bytes(h, b, 8u);
}

static uint8_t msys_ascii_lower(uint8_t c) {
    return (c >= (uint8_t)'A' && c <= (uint8_t)'Z') ? (uint8_t)(c + 32u) : c;
}

static int msys_is_valid_utf8(const uint8_t *s, size_t n) {
    size_t i = 0u;
    while (i < n) {
        uint8_t b0 = s[i];
        if (b0 < 0x80u) {
            i += 1u;
        } else if (b0 >= 0xC2u && b0 <= 0xDFu) {
            if (i + 1u >= n) return 0;
            if ((s[i + 1u] & 0xC0u) != 0x80u) return 0;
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

static int msys_has_ctrl(const uint8_t *s, size_t n) {
    for (size_t i = 0u; i < n; i++) {
        if (s[i] < 0x20u || s[i] == 0x7Fu) return 1;
    }
    return 0;
}

static int msys_eq_ci(const uint8_t *s, size_t n, const char *lit, size_t lit_n) {
    if (n != lit_n) return 0;
    for (size_t i = 0u; i < n; i++) {
        if (msys_ascii_lower(s[i]) != (uint8_t)lit[i]) return 0;
    }
    return 1;
}

static int msys_is_win_reserved(const uint8_t *seg, size_t n) {
    size_t stem = 0u;
    while (stem < n && seg[stem] != (uint8_t)'.') {
        stem++;
    }
    while (stem > 0u && seg[stem - 1u] == (uint8_t)' ') {
        stem--;
    }
    if (stem == 3u) {
        return msys_eq_ci(seg, 3u, "con", 3u)
            || msys_eq_ci(seg, 3u, "prn", 3u)
            || msys_eq_ci(seg, 3u, "aux", 3u)
            || msys_eq_ci(seg, 3u, "nul", 3u);
    }
    if (stem == 4u && seg[3u] >= (uint8_t)'1' && seg[3u] <= (uint8_t)'9') {
        return msys_eq_ci(seg, 3u, "com", 3u)
            || msys_eq_ci(seg, 3u, "lpt", 3u);
    }
    if (stem == 6u) {
        return msys_eq_ci(seg, 6u, "conin$", 6u);
    }
    if (stem == 7u) {
        return msys_eq_ci(seg, 7u, "conout$", 7u);
    }
    return 0;
}

static int msys_valid_mod_id(const uint8_t *id, size_t n) {
    if (!id || n == 0u || n > MSYS_FILES_MAX_MOD_ID) return 0;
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
    if (msys_is_win_reserved(id, n)) return 0;
    return 1;
}

static int msys_valid_segment(const uint8_t *seg, size_t n) {
    if (n == 0u) return 0;
    if (n == 1u && seg[0u] == (uint8_t)'.') return 0;
    if (n == 2u && seg[0u] == (uint8_t)'.' && seg[1u] == (uint8_t)'.') return 0;
    uint8_t last = seg[n - 1u];
    if (last == (uint8_t)'.' || last == (uint8_t)' ') return 0;
    if (msys_is_win_reserved(seg, n)) return 0;
    return 1;
}

static int msys_valid_rel_path(const uint8_t *rel, size_t n, int allow_empty) {
    if (n == 0u) return allow_empty;
    if (!rel || n > MSYS_FILES_MAX_REL_PATH) return 0;
    if (rel[0u] == (uint8_t)'/' || rel[n - 1u] == (uint8_t)'/') return 0;
    if (!msys_is_valid_utf8(rel, n)) return 0;
    size_t start = 0u;
    for (size_t i = 0u; i < n; i++) {
        uint8_t c = rel[i];
        if (c < 0x20u || c == 0x7Fu || c == (uint8_t)'\\' || c == (uint8_t)':') {
            return 0;
        }
        if (c == (uint8_t)'/') {
            if (!msys_valid_segment(rel + start, i - start)) return 0;
            start = i + 1u;
        }
    }
    return msys_valid_segment(rel + start, n - start);
}

static int msys_is_export_forbidden_char(uint8_t c) {
    return c == (uint8_t)'<' || c == (uint8_t)'>' || c == (uint8_t)'"'
        || c == (uint8_t)'|' || c == (uint8_t)'?' || c == (uint8_t)'*'
        || c == (uint8_t)':' || c == (uint8_t)'\\';
}

static int msys_has_export_ext(const uint8_t *leaf, size_t n) {
    if (n > 4u) {
        const uint8_t *e4 = leaf + (n - 4u);
        if (msys_eq_ci(e4, 4u, ".png", 4u)
            || msys_eq_ci(e4, 4u, ".txt", 4u)
            || msys_eq_ci(e4, 4u, ".csv", 4u)) {
            return 1;
        }
    }
    if (n > 5u && msys_eq_ci(leaf + (n - 5u), 5u, ".json", 5u)) {
        return 1;
    }
    return 0;
}

static int msys_validate_export_rel_path(const uint8_t *rel, size_t n, int allow_empty, int require_ext) {
    if (!msys_valid_rel_path(rel, n, allow_empty)) return MSYS_FILES_ERR_BAD_PATH;
    if (n == 0u) return require_ext ? MSYS_FILES_ERR_BAD_PATH : 0;
    size_t leaf_start = 0u;
    size_t depth = 1u;
    for (size_t i = 0u; i < n; i++) {
        uint8_t c = rel[i];
        if (msys_is_export_forbidden_char(c)) return MSYS_FILES_ERR_BAD_PATH;
        if (c == (uint8_t)'/') {
            leaf_start = i + 1u;
            depth += 1u;
            if (depth > MSYS_FILES_MAX_EXPORT_DEPTH) return MSYS_FILES_ERR_BAD_PATH;
        }
    }
    if (require_ext && !msys_has_export_ext(rel + leaf_start, n - leaf_start)) {
        return MSYS_FILES_ERR_BAD_EXT;
    }
    return 0;
}

static int msys_valid_export_entry(const uint8_t *name, size_t n, char kind) {
    if (n == 0u || n > MSYS_FILES_MAX_REL_PATH) return 0;
    for (size_t i = 0u; i < n; i++) {
        if (name[i] == (uint8_t)'/' || msys_is_export_forbidden_char(name[i])) return 0;
    }
    if (!msys_valid_segment(name, n)) return 0;
    if (kind == 'f' && !msys_has_export_ext(name, n)) return 0;
    return 1;
}

static int msys_valid_game_dir(const uint8_t *gdir, size_t n) {
    if (n == 0u) return MSYS_FILES_ERR_NOT_FOUND;
    if (!gdir || n > MSYS_FILES_MAX_GAME_DIR) return MSYS_FILES_ERR_BAD_PATH;
    if (msys_has_ctrl(gdir, n) || !msys_is_valid_utf8(gdir, n)) {
        return MSYS_FILES_ERR_BAD_PATH;
    }
    return 0;
}

typedef struct MsysFileEntry {
    char *name;
    size_t name_len;
    uint64_t size;
    uint64_t mtime_ms;
    char kind;
} MsysFileEntry;

typedef struct MsysEntryVec {
    MsysFileEntry *items;
    size_t len;
    size_t cap;
} MsysEntryVec;

static void msys_entries_free(MsysEntryVec *v) {
    if (!v) return;
    for (size_t i = 0u; i < v->len; i++) {
        free(v->items[i].name);
    }
    free(v->items);
    v->items = NULL;
    v->len = 0u;
    v->cap = 0u;
}

static int msys_entries_push(
    MsysEntryVec *v,
    uint32_t max_entries,
    char kind,
    uint64_t size,
    uint64_t mtime_ms,
    const char *name,
    size_t name_len
) {
    if (v->len >= (size_t)max_entries) {
        return MSYS_FILES_ERR_TOO_LARGE;
    }
    if (v->len == v->cap) {
        size_t next = v->cap == 0u ? 16u : v->cap * 2u;
        if (next > (size_t)max_entries) next = (size_t)max_entries;
        if (next <= v->cap || next > SIZE_MAX / sizeof(MsysFileEntry)) {
            return MSYS_FILES_ERR_IO;
        }
        MsysFileEntry *grown = (MsysFileEntry *)realloc(v->items, next * sizeof(MsysFileEntry));
        if (!grown) return MSYS_FILES_ERR_IO;
        v->items = grown;
        v->cap = next;
    }
    char *copy = (char *)malloc(name_len + 1u);
    if (!copy) return MSYS_FILES_ERR_IO;
    if (name_len > 0u) memcpy(copy, name, name_len);
    copy[name_len] = '\0';
    v->items[v->len].name = copy;
    v->items[v->len].name_len = name_len;
    v->items[v->len].size = size;
    v->items[v->len].mtime_ms = mtime_ms;
    v->items[v->len].kind = kind;
    v->len += 1u;
    return 0;
}

static int msys_entry_cmp(const void *pa, const void *pb) {
    const MsysFileEntry *a = (const MsysFileEntry *)pa;
    const MsysFileEntry *b = (const MsysFileEntry *)pb;
    size_t m = a->name_len < b->name_len ? a->name_len : b->name_len;
    if (m > 0u) {
        int c = memcmp(a->name, b->name, m);
        if (c != 0) return c;
    }
    if (a->name_len < b->name_len) return -1;
    if (a->name_len > b->name_len) return 1;
    return 0;
}

static size_t msys_fmt_u64(char buf[24], uint64_t v) {
    char tmp[24];
    size_t n = 0u;
    do {
        tmp[n++] = (char)('0' + (v % 10u));
        v /= 10u;
    } while (v != 0u);
    for (size_t i = 0u; i < n; i++) {
        buf[i] = tmp[n - 1u - i];
    }
    return n;
}

static int msys_emit_span(
    const uint8_t *src,
    size_t src_len,
    uint64_t *total,
    uint64_t *stamp,
    uint64_t offset,
    uint8_t *out,
    size_t out_len
) {
    if (src_len == 0u) return 1;
    if ((uint64_t)src_len > (uint64_t)INT64_MAX - *total) return 0;
    *stamp = msys_fnv_bytes(*stamp, src, src_len);
    uint64_t pos = *total;
    uint64_t end = pos + (uint64_t)src_len;
    if (out_len > 0u && out != NULL && end > offset) {
        uint64_t out_end = (offset > UINT64_MAX - (uint64_t)out_len)
            ? UINT64_MAX
            : offset + (uint64_t)out_len;
        if (pos < out_end) {
            uint64_t cs = pos > offset ? pos : offset;
            uint64_t ce = end < out_end ? end : out_end;
            if (ce > cs) {
                memcpy(out + (size_t)(cs - offset), src + (size_t)(cs - pos), (size_t)(ce - cs));
            }
        }
    }
    *total = end;
    return 1;
}

static int64_t msys_entries_format(
    MsysEntryVec *v,
    uint64_t offset,
    uint8_t *out,
    size_t out_len,
    uint64_t *stamp_out
) {
    if (v->len > 1u) {
        qsort(v->items, v->len, sizeof(MsysFileEntry), msys_entry_cmp);
    }
    uint64_t total = 0u;
    uint64_t stamp = MSYS_FNV_OFFSET;
    char prefix[64];
    char num[24];
    const uint8_t nl = (uint8_t)'\n';
    for (size_t i = 0u; i < v->len; i++) {
        const MsysFileEntry *e = &v->items[i];
        size_t pn = 0u;
        prefix[pn++] = e->kind;
        prefix[pn++] = '\t';
        size_t sn = msys_fmt_u64(num, e->size);
        memcpy(prefix + pn, num, sn);
        pn += sn;
        prefix[pn++] = '\t';
        size_t mn = msys_fmt_u64(num, e->mtime_ms);
        memcpy(prefix + pn, num, mn);
        pn += mn;
        prefix[pn++] = '\t';
        if (!msys_emit_span((const uint8_t *)prefix, pn, &total, &stamp, offset, out, out_len)) {
            return MSYS_FILES_ERR_TOO_LARGE;
        }
        if (!msys_emit_span((const uint8_t *)e->name, e->name_len, &total, &stamp, offset, out, out_len)) {
            return MSYS_FILES_ERR_TOO_LARGE;
        }
        if (!msys_emit_span(&nl, 1u, &total, &stamp, offset, out, out_len)) {
            return MSYS_FILES_ERR_TOO_LARGE;
        }
    }
    if (stamp_out) *stamp_out = stamp;
    return (int64_t)total;
}

#ifdef _WIN32

static int msys_win_map_err(DWORD err) {
    if (err == ERROR_FILE_NOT_FOUND || err == ERROR_PATH_NOT_FOUND) {
        return MSYS_FILES_ERR_NOT_FOUND;
    }
    if (err == ERROR_DIRECTORY) {
        return MSYS_FILES_ERR_NOT_DIR;
    }
    if (err == ERROR_INVALID_NAME || err == ERROR_BAD_PATHNAME || err == ERROR_FILENAME_EXCED_RANGE) {
        return MSYS_FILES_ERR_BAD_PATH;
    }
    return MSYS_FILES_ERR_IO;
}

static uint64_t msys_win_ft_to_unix_ms(uint64_t ticks_100ns) {
    const uint64_t epoch_diff = 116444736000000000ULL;
    if (ticks_100ns <= epoch_diff) return 0u;
    return (ticks_100ns - epoch_diff) / 10000ULL;
}

static uint64_t msys_win_file_stamp(const BY_HANDLE_FILE_INFORMATION *info, uint64_t fsize) {
    uint64_t h = MSYS_FNV_OFFSET;
    h = msys_fnv_u64(h, (uint64_t)info->dwVolumeSerialNumber);
    h = msys_fnv_u64(h, ((uint64_t)info->nFileIndexHigh << 32u) | (uint64_t)info->nFileIndexLow);
    h = msys_fnv_u64(h, fsize);
    h = msys_fnv_u64(h, ((uint64_t)info->ftLastWriteTime.dwHighDateTime << 32u) | (uint64_t)info->ftLastWriteTime.dwLowDateTime);
    return h;
}

static int msys_win_append_utf8(wchar_t *wbuf, size_t cap, size_t *wlen, const uint8_t *seg, size_t seg_len) {
    if (seg_len == 0u || seg_len > (size_t)INT_MAX) return 0;
    size_t pos = *wlen;
    if (pos > 0u && wbuf[pos - 1u] != L'\\') {
        if (pos + 1u >= cap) return 0;
        wbuf[pos++] = L'\\';
    }
    if (pos >= cap) return 0;
    int avail = (int)(cap - pos - 1u);
    if (avail <= 0) return 0;
    int written = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, (const char *)seg, (int)seg_len, wbuf + pos, avail);
    if (written <= 0) return 0;
    pos += (size_t)written;
    wbuf[pos] = L'\0';
    *wlen = pos;
    return 1;
}

static int msys_win_init_gdir(wchar_t *wbuf, size_t cap, size_t *wlen, const uint8_t *gdir, size_t gdir_len) {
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

static int msys_win_open_dir(const wchar_t *wpath, DWORD access, int nofollow, HANDLE *out_h) {
    *out_h = INVALID_HANDLE_VALUE;
    DWORD flags = FILE_FLAG_BACKUP_SEMANTICS | (nofollow ? FILE_FLAG_OPEN_REPARSE_POINT : 0u);
    HANDLE h = CreateFileW(
        wpath,
        access,
        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        NULL,
        OPEN_EXISTING,
        flags,
        NULL
    );
    if (h == INVALID_HANDLE_VALUE) {
        DWORD err = GetLastError();
        if (err == ERROR_ACCESS_DENIED && nofollow && access != FILE_READ_ATTRIBUTES) {
            HANDLE probe = CreateFileW(
                wpath,
                FILE_READ_ATTRIBUTES,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                NULL,
                OPEN_EXISTING,
                FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT,
                NULL
            );
            if (probe != INVALID_HANDLE_VALUE) {
                BY_HANDLE_FILE_INFORMATION pi;
                int rc = MSYS_FILES_ERR_IO;
                if (GetFileType(probe) != FILE_TYPE_DISK) {
                    rc = MSYS_FILES_ERR_NOT_DIR;
                } else if (GetFileInformationByHandle(probe, &pi)) {
                    if ((pi.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u) {
                        rc = MSYS_FILES_ERR_SYMLINK;
                    } else if ((pi.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0u) {
                        rc = MSYS_FILES_ERR_NOT_DIR;
                    }
                }
                (void)CloseHandle(probe);
                return rc;
            }
        }
        return msys_win_map_err(err);
    }
    if (GetFileType(h) != FILE_TYPE_DISK) {
        (void)CloseHandle(h);
        return MSYS_FILES_ERR_NOT_DIR;
    }
    BY_HANDLE_FILE_INFORMATION info;
    if (!GetFileInformationByHandle(h, &info)) {
        (void)CloseHandle(h);
        return MSYS_FILES_ERR_IO;
    }
    if (nofollow && (info.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u) {
        (void)CloseHandle(h);
        return MSYS_FILES_ERR_SYMLINK;
    }
    if ((info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0u) {
        (void)CloseHandle(h);
        return MSYS_FILES_ERR_NOT_DIR;
    }
    *out_h = h;
    return 0;
}

static int msys_win_get_final(HANDLE h, wchar_t *buf, size_t cap, size_t *out_len) {
    DWORD n = GetFinalPathNameByHandleW(h, buf, (DWORD)cap, FILE_NAME_NORMALIZED | VOLUME_NAME_DOS);
    if (n == 0u || (size_t)n >= cap) return 0;
    size_t len = (size_t)n;
    while (len > 0u && buf[len - 1u] == L'\\') {
        len--;
    }
    buf[len] = L'\0';
    *out_len = len;
    return 1;
}

static int msys_win_within_root(HANDLE h, const wchar_t *root_final, size_t root_len, wchar_t *scratch, size_t cap) {
    size_t cur_len = 0u;
    if (!msys_win_get_final(h, scratch, cap, &cur_len)) return 0;
    if (cur_len < root_len) return 0;
    if (memcmp(scratch, root_final, root_len * sizeof(wchar_t)) != 0) return 0;
    return cur_len == root_len || scratch[root_len] == L'\\';
}

static int msys_win_strict_child(
    HANDLE h,
    const wchar_t *parent_final,
    size_t parent_len,
    wchar_t *out_final,
    size_t cap,
    size_t *out_len
) {
    size_t cur_len = 0u;
    if (!msys_win_get_final(h, out_final, cap, &cur_len)) return 0;
    if (cur_len <= parent_len) return 0;
    if (memcmp(out_final, parent_final, parent_len * sizeof(wchar_t)) != 0) return 0;
    if (out_final[parent_len] != L'\\') return 0;
    *out_len = cur_len;
    return 1;
}

// Opens <game_dir>\config\<mod_id> or <game_dir>\exports\<mod_id> (nofollow) and
// populates wpath and root_final. For exports, exports\ itself is also opened
// nofollow and each opened handle is verified strictly inside its parent's final path.
static int msys_win_open_mod_root(
    const uint8_t *gdir, size_t gdir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    int is_exports,
    DWORD root_access,
    wchar_t *wpath, size_t *wlen,
    wchar_t *root_final, size_t *root_final_len,
    wchar_t *scratch,
    HANDLE *out_root
) {
    *out_root = INVALID_HANDLE_VALUE;
    if (!msys_win_init_gdir(wpath, MSYS_FILES_WPATH_CAP, wlen, gdir, gdir_len)) {
        return MSYS_FILES_ERR_BAD_PATH;
    }
    int rc = 0;
    size_t sub_final_len = 0u;
    if (is_exports) {
        HANDLE h_base = INVALID_HANDLE_VALUE;
        rc = msys_win_open_dir(wpath, FILE_READ_ATTRIBUTES, 0, &h_base);
        if (rc != 0) return rc;
        size_t base_final_len = 0u;
        int got_base = msys_win_get_final(h_base, root_final, MSYS_FILES_WPATH_CAP, &base_final_len);
        (void)CloseHandle(h_base);
        if (!got_base) return MSYS_FILES_ERR_IO;

        if (!msys_win_append_utf8(wpath, MSYS_FILES_WPATH_CAP, wlen, (const uint8_t *)"exports", 7u)) {
            return MSYS_FILES_ERR_BAD_PATH;
        }
        HANDLE h_exp = INVALID_HANDLE_VALUE;
        rc = msys_win_open_dir(wpath, FILE_READ_ATTRIBUTES, 1, &h_exp);
        if (rc != 0) return rc;
        int inside_base = msys_win_strict_child(h_exp, root_final, base_final_len, scratch, MSYS_FILES_WPATH_CAP, &sub_final_len);
        (void)CloseHandle(h_exp);
        if (!inside_base) return MSYS_FILES_ERR_SYMLINK;
        memcpy(root_final, scratch, (sub_final_len + 1u) * sizeof(wchar_t));
    } else {
        if (!msys_win_append_utf8(wpath, MSYS_FILES_WPATH_CAP, wlen, (const uint8_t *)"config", 6u)) {
            return MSYS_FILES_ERR_BAD_PATH;
        }
        HANDLE h_cfg = INVALID_HANDLE_VALUE;
        rc = msys_win_open_dir(wpath, FILE_READ_ATTRIBUTES, 0, &h_cfg);
        if (rc != 0) return rc;
        (void)CloseHandle(h_cfg);
    }

    if (!msys_win_append_utf8(wpath, MSYS_FILES_WPATH_CAP, wlen, mod_id, mod_id_len)) {
        return MSYS_FILES_ERR_BAD_PATH;
    }
    HANDLE h_root = INVALID_HANDLE_VALUE;
    rc = msys_win_open_dir(wpath, root_access, 1, &h_root);
    if (rc != 0) return rc;
    if (is_exports) {
        size_t mod_final_len = 0u;
        if (!msys_win_strict_child(h_root, root_final, sub_final_len, scratch, MSYS_FILES_WPATH_CAP, &mod_final_len)) {
            (void)CloseHandle(h_root);
            return MSYS_FILES_ERR_SYMLINK;
        }
        memcpy(root_final, scratch, (mod_final_len + 1u) * sizeof(wchar_t));
        *root_final_len = mod_final_len;
    } else if (!msys_win_get_final(h_root, root_final, MSYS_FILES_WPATH_CAP, root_final_len)) {
        (void)CloseHandle(h_root);
        return MSYS_FILES_ERR_IO;
    }
    *out_root = h_root;
    return 0;
}

static int64_t msys_files_list_impl(
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    const uint8_t *rel_dir, size_t rel_dir_len,
    uint32_t max_entries,
    uint64_t offset,
    uint8_t *out, size_t out_len,
    uint64_t *stamp_out,
    int is_exports
) {
    if (stamp_out) *stamp_out = 0u;
    if (out_len > 0u && !out) return MSYS_FILES_ERR_BAD_PATH;
    if (is_exports) {
        int prc = msys_validate_export_rel_path(rel_dir, rel_dir_len, 1, 0);
        if (prc != 0) return prc;
    } else if (!msys_valid_rel_path(rel_dir, rel_dir_len, 1)) {
        return MSYS_FILES_ERR_BAD_PATH;
    }
    if (!msys_valid_mod_id(mod_id, mod_id_len)) return MSYS_FILES_ERR_BAD_PATH;
    int grc = msys_valid_game_dir(game_dir, game_dir_len);
    if (grc != 0) return grc;

    wchar_t *wbufs = (wchar_t *)malloc(3u * MSYS_FILES_WPATH_CAP * sizeof(wchar_t));
    if (!wbufs) return MSYS_FILES_ERR_IO;
    wchar_t *wpath = wbufs;
    wchar_t *root_final = wbufs + MSYS_FILES_WPATH_CAP;
    wchar_t *scratch = wbufs + 2u * MSYS_FILES_WPATH_CAP;
    size_t wlen = 0u;
    size_t root_final_len = 0u;

    const DWORD list_access = FILE_LIST_DIRECTORY | FILE_READ_ATTRIBUTES | SYNCHRONIZE;
    HANDLE h_root = INVALID_HANDLE_VALUE;
    int rc = msys_win_open_mod_root(
        game_dir, game_dir_len, mod_id, mod_id_len, is_exports,
        rel_dir_len == 0u ? list_access : FILE_READ_ATTRIBUTES,
        wpath, &wlen, root_final, &root_final_len, scratch, &h_root
    );
    if (rc != 0) {
        free(wbufs);
        return rc;
    }

    HANDLE h_dir = h_root;
    if (rel_dir_len > 0u) {
        size_t pos = 0u;
        while (pos < rel_dir_len) {
            size_t end = pos;
            while (end < rel_dir_len && rel_dir[end] != (uint8_t)'/') end++;
            int is_last = (end == rel_dir_len);
            if (!msys_win_append_utf8(wpath, MSYS_FILES_WPATH_CAP, &wlen, rel_dir + pos, end - pos)) {
                rc = MSYS_FILES_ERR_BAD_PATH;
                break;
            }
            HANDLE h_next = INVALID_HANDLE_VALUE;
            rc = msys_win_open_dir(wpath, is_last ? list_access : FILE_READ_ATTRIBUTES, 1, &h_next);
            if (rc != 0) break;
            if (!msys_win_within_root(h_next, root_final, root_final_len, scratch, MSYS_FILES_WPATH_CAP)) {
                (void)CloseHandle(h_next);
                rc = MSYS_FILES_ERR_SYMLINK;
                break;
            }
            if (h_dir != h_root) (void)CloseHandle(h_dir);
            h_dir = h_next;
            pos = end + 1u;
        }
        if (rc != 0) {
            if (h_dir != h_root) (void)CloseHandle(h_dir);
            (void)CloseHandle(h_root);
            free(wbufs);
            return rc;
        }
    }

    uint8_t *dir_buf = (uint8_t *)malloc(MSYS_FILES_DIR_BUF_BYTES);
    if (!dir_buf) {
        if (h_dir != h_root) (void)CloseHandle(h_dir);
        (void)CloseHandle(h_root);
        free(wbufs);
        return MSYS_FILES_ERR_IO;
    }

    MsysEntryVec entries = { NULL, 0u, 0u };
    char name_utf8[2048];
    uint32_t raw_seen = 0u;
    int64_t result = 0;

    for (;;) {
        BOOL ok = GetFileInformationByHandleEx(h_dir, FileIdBothDirectoryInfo, dir_buf, MSYS_FILES_DIR_BUF_BYTES);
        if (!ok) {
            DWORD err = GetLastError();
            if (err == ERROR_NO_MORE_FILES) break;
            result = MSYS_FILES_ERR_IO;
            break;
        }
        size_t off = 0u;
        const size_t hdr_sz = offsetof(FILE_ID_BOTH_DIR_INFO, FileName);
        for (;;) {
            if (off > MSYS_FILES_DIR_BUF_BYTES - hdr_sz) {
                result = MSYS_FILES_ERR_IO;
                break;
            }
            const FILE_ID_BOTH_DIR_INFO *fi = (const FILE_ID_BOTH_DIR_INFO *)(dir_buf + off);
            if ((size_t)fi->FileNameLength > MSYS_FILES_DIR_BUF_BYTES - off - hdr_sz ||
                (fi->FileNameLength % sizeof(WCHAR)) != 0u) {
                result = MSYS_FILES_ERR_IO;
                break;
            }
            size_t wnchars = (size_t)fi->FileNameLength / sizeof(WCHAR);
            int is_dot = (wnchars == 1u && fi->FileName[0u] == L'.')
                || (wnchars == 2u && fi->FileName[0u] == L'.' && fi->FileName[1u] == L'.');
            if (!is_dot && wnchars > 0u) {
                raw_seen++;
                if (raw_seen > MSYS_FILES_MAX_RAW_SCAN) {
                    result = MSYS_FILES_ERR_TOO_LARGE;
                    break;
                }
                DWORD attrs = fi->FileAttributes;
                if ((attrs & (FILE_ATTRIBUTE_REPARSE_POINT | FILE_ATTRIBUTE_DEVICE)) == 0u) {
                    int ulen = WideCharToMultiByte(
                        CP_UTF8, WC_ERR_INVALID_CHARS,
                        fi->FileName, (int)wnchars,
                        name_utf8, (int)sizeof(name_utf8),
                        NULL, NULL
                    );
                    if (ulen > 0 && !msys_has_ctrl((const uint8_t *)name_utf8, (size_t)ulen)) {
                        char kind = (attrs & FILE_ATTRIBUTE_DIRECTORY) != 0u ? 'd' : 'f';
                        if (!is_exports || msys_valid_export_entry((const uint8_t *)name_utf8, (size_t)ulen, kind)) {
                            uint64_t sz = (kind == 'f' && fi->EndOfFile.QuadPart > 0)
                                ? (uint64_t)fi->EndOfFile.QuadPart
                                : 0u;
                            uint64_t ft = fi->LastWriteTime.QuadPart > 0
                                ? (uint64_t)fi->LastWriteTime.QuadPart
                                : 0u;
                            uint64_t mtime_ms = msys_win_ft_to_unix_ms(ft);
                            int prc = msys_entries_push(&entries, max_entries, kind, sz, mtime_ms, name_utf8, (size_t)ulen);
                            if (prc != 0) {
                                result = prc;
                                break;
                            }
                        }
                    }
                }
            }
            if (fi->NextEntryOffset == 0u) break;
            if ((size_t)fi->NextEntryOffset > MSYS_FILES_DIR_BUF_BYTES - off) {
                result = MSYS_FILES_ERR_IO;
                break;
            }
            off += (size_t)fi->NextEntryOffset;
        }
        if (result != 0) break;
    }

    free(dir_buf);
    if (h_dir != h_root) (void)CloseHandle(h_dir);
    (void)CloseHandle(h_root);
    free(wbufs);

    if (result == 0) {
        result = msys_entries_format(&entries, offset, out, out_len, stamp_out);
    }
    msys_entries_free(&entries);
    return result;
}

static int64_t msys_files_read_impl(
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    const uint8_t *rel_path, size_t rel_path_len,
    uint64_t max_bytes,
    uint64_t offset,
    uint8_t *out, size_t out_len,
    uint64_t *stamp_out,
    int is_exports
) {
    if (stamp_out) *stamp_out = 0u;
    if (out_len > 0u && !out) return MSYS_FILES_ERR_BAD_PATH;
    if (is_exports) {
        int prc = msys_validate_export_rel_path(rel_path, rel_path_len, 0, 1);
        if (prc != 0) return prc;
    } else if (!msys_valid_rel_path(rel_path, rel_path_len, 0)) {
        return MSYS_FILES_ERR_BAD_PATH;
    }
    if (!msys_valid_mod_id(mod_id, mod_id_len)) return MSYS_FILES_ERR_BAD_PATH;
    int grc = msys_valid_game_dir(game_dir, game_dir_len);
    if (grc != 0) return grc;
    if (max_bytes > (uint64_t)INT64_MAX) max_bytes = (uint64_t)INT64_MAX;

    wchar_t *wbufs = (wchar_t *)malloc(3u * MSYS_FILES_WPATH_CAP * sizeof(wchar_t));
    if (!wbufs) return MSYS_FILES_ERR_IO;
    wchar_t *wpath = wbufs;
    wchar_t *root_final = wbufs + MSYS_FILES_WPATH_CAP;
    wchar_t *scratch = wbufs + 2u * MSYS_FILES_WPATH_CAP;
    size_t wlen = 0u;
    size_t root_final_len = 0u;

    HANDLE h_root = INVALID_HANDLE_VALUE;
    int rc = msys_win_open_mod_root(
        game_dir, game_dir_len, mod_id, mod_id_len, is_exports,
        FILE_READ_ATTRIBUTES,
        wpath, &wlen, root_final, &root_final_len, scratch, &h_root
    );
    if (rc != 0) {
        free(wbufs);
        return rc;
    }

    size_t pos = 0u;
    while (pos < rel_path_len) {
        size_t end = pos;
        while (end < rel_path_len && rel_path[end] != (uint8_t)'/') end++;
        if (!msys_win_append_utf8(wpath, MSYS_FILES_WPATH_CAP, &wlen, rel_path + pos, end - pos)) {
            rc = MSYS_FILES_ERR_BAD_PATH;
            break;
        }
        if (end == rel_path_len) break;
        HANDLE h_seg = INVALID_HANDLE_VALUE;
        rc = msys_win_open_dir(wpath, FILE_READ_ATTRIBUTES, 1, &h_seg);
        if (rc != 0) break;
        int inside = msys_win_within_root(h_seg, root_final, root_final_len, scratch, MSYS_FILES_WPATH_CAP);
        (void)CloseHandle(h_seg);
        if (!inside) {
            rc = MSYS_FILES_ERR_SYMLINK;
            break;
        }
        pos = end + 1u;
    }
    if (rc != 0) {
        (void)CloseHandle(h_root);
        free(wbufs);
        return rc;
    }

    HANDLE fh = CreateFileW(
        wpath,
        GENERIC_READ,
        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        NULL,
        OPEN_EXISTING,
        FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT,
        NULL
    );
    if (fh == INVALID_HANDLE_VALUE) {
        DWORD err = GetLastError();
        int64_t out_rc = msys_win_map_err(err);
        if (err == ERROR_ACCESS_DENIED) {
            HANDLE probe = CreateFileW(
                wpath,
                FILE_READ_ATTRIBUTES,
                FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                NULL,
                OPEN_EXISTING,
                FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT,
                NULL
            );
            if (probe != INVALID_HANDLE_VALUE) {
                BY_HANDLE_FILE_INFORMATION pi;
                if (GetFileType(probe) != FILE_TYPE_DISK) {
                    out_rc = MSYS_FILES_ERR_NOT_FILE;
                } else if (GetFileInformationByHandle(probe, &pi)) {
                    if ((pi.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u) {
                        out_rc = MSYS_FILES_ERR_SYMLINK;
                    } else if ((pi.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_DEVICE)) != 0u) {
                        out_rc = MSYS_FILES_ERR_NOT_FILE;
                    }
                }
                (void)CloseHandle(probe);
            }
        }
        (void)CloseHandle(h_root);
        free(wbufs);
        return out_rc;
    }

    int64_t result = MSYS_FILES_ERR_IO;
    BY_HANDLE_FILE_INFORMATION info1;
    if (GetFileType(fh) != FILE_TYPE_DISK) {
        result = MSYS_FILES_ERR_NOT_FILE;
        goto done;
    }
    if (!GetFileInformationByHandle(fh, &info1)) {
        result = MSYS_FILES_ERR_IO;
        goto done;
    }
    if ((info1.dwFileAttributes & FILE_ATTRIBUTE_REPARSE_POINT) != 0u) {
        result = MSYS_FILES_ERR_SYMLINK;
        goto done;
    }
    if ((info1.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_DEVICE)) != 0u) {
        result = MSYS_FILES_ERR_NOT_FILE;
        goto done;
    }
    if (!msys_win_within_root(fh, root_final, root_final_len, scratch, MSYS_FILES_WPATH_CAP)) {
        result = MSYS_FILES_ERR_SYMLINK;
        goto done;
    }

    uint64_t fsize = ((uint64_t)info1.nFileSizeHigh << 32u) | (uint64_t)info1.nFileSizeLow;
    if (fsize > max_bytes) {
        result = MSYS_FILES_ERR_TOO_LARGE;
        goto done;
    }
    uint64_t stamp1 = msys_win_file_stamp(&info1, fsize);

    if (out_len > 0u && offset < fsize) {
        uint64_t want = fsize - offset;
        if (want > (uint64_t)out_len) want = (uint64_t)out_len;
        if (offset > 0u) {
            LARGE_INTEGER li;
            li.QuadPart = (LONGLONG)offset;
            if (!SetFilePointerEx(fh, li, NULL, FILE_BEGIN)) {
                result = MSYS_FILES_ERR_IO;
                goto done;
            }
        }
        uint64_t got = 0u;
        while (got < want) {
            uint64_t rem = want - got;
            DWORD chunk = rem > 0x40000000ULL ? 0x40000000u : (DWORD)rem;
            DWORD nread = 0u;
            if (!ReadFile(fh, out + (size_t)got, chunk, &nread, NULL)) {
                result = MSYS_FILES_ERR_IO;
                goto done;
            }
            if (nread == 0u) break;
            got += (uint64_t)nread;
            if (offset + got > max_bytes) {
                result = MSYS_FILES_ERR_TOO_LARGE;
                goto done;
            }
        }
        if (got < want) {
            result = MSYS_FILES_ERR_IO;
            goto done;
        }
        if (offset + got == fsize) {
            uint8_t probe = 0u;
            DWORD nread = 0u;
            if (!ReadFile(fh, &probe, 1u, &nread, NULL)) {
                result = MSYS_FILES_ERR_IO;
                goto done;
            }
            if (nread > 0u) {
                result = fsize >= max_bytes ? MSYS_FILES_ERR_TOO_LARGE : MSYS_FILES_ERR_IO;
                goto done;
            }
        }
    } else if (fsize == 0u) {
        uint8_t probe = 0u;
        DWORD nread = 0u;
        if (!ReadFile(fh, &probe, 1u, &nread, NULL)) {
            result = MSYS_FILES_ERR_IO;
            goto done;
        }
        if (nread > 0u) {
            result = max_bytes == 0u ? MSYS_FILES_ERR_TOO_LARGE : MSYS_FILES_ERR_IO;
            goto done;
        }
    }

    BY_HANDLE_FILE_INFORMATION info2;
    if (!GetFileInformationByHandle(fh, &info2)) {
        result = MSYS_FILES_ERR_IO;
        goto done;
    }
    uint64_t fsize2 = ((uint64_t)info2.nFileSizeHigh << 32u) | (uint64_t)info2.nFileSizeLow;
    if (fsize2 > max_bytes) {
        result = MSYS_FILES_ERR_TOO_LARGE;
        goto done;
    }
    if (msys_win_file_stamp(&info2, fsize2) != stamp1) {
        result = MSYS_FILES_ERR_IO;
        goto done;
    }

    if (stamp_out) *stamp_out = stamp1;
    result = (int64_t)fsize;

done:
    (void)CloseHandle(fh);
    (void)CloseHandle(h_root);
    free(wbufs);
    return result;
}

#else

static int msys_posix_map_err(int err) {
    if (err == ENOENT) return MSYS_FILES_ERR_NOT_FOUND;
    if (err == ELOOP) return MSYS_FILES_ERR_SYMLINK;
    if (err == ENOTDIR) return MSYS_FILES_ERR_NOT_DIR;
    if (err == ENAMETOOLONG || err == EINVAL) return MSYS_FILES_ERR_BAD_PATH;
    return MSYS_FILES_ERR_IO;
}

static void msys_posix_mtime_parts(const struct stat *st, int64_t *sec_out, int64_t *nsec_out) {
#if defined(__APPLE__)
    *sec_out = (int64_t)st->st_mtimespec.tv_sec;
    *nsec_out = (int64_t)st->st_mtimespec.tv_nsec;
#else
    *sec_out = (int64_t)st->st_mtim.tv_sec;
    *nsec_out = (int64_t)st->st_mtim.tv_nsec;
#endif
}

static uint64_t msys_posix_mtime_ms(const struct stat *st) {
    int64_t sec = 0;
    int64_t nsec = 0;
    msys_posix_mtime_parts(st, &sec, &nsec);
    if (sec < 0) return 0u;
    uint64_t us = (uint64_t)sec;
    uint64_t ms_part = nsec > 0 ? (uint64_t)nsec / 1000000ULL : 0u;
    if (us > (UINT64_MAX - ms_part) / 1000ULL) return UINT64_MAX;
    return us * 1000ULL + ms_part;
}

static uint64_t msys_posix_file_stamp(const struct stat *st) {
    int64_t sec = 0;
    int64_t nsec = 0;
    msys_posix_mtime_parts(st, &sec, &nsec);
    uint64_t h = MSYS_FNV_OFFSET;
    h = msys_fnv_u64(h, (uint64_t)st->st_dev);
    h = msys_fnv_u64(h, (uint64_t)st->st_ino);
    h = msys_fnv_u64(h, st->st_size >= 0 ? (uint64_t)st->st_size : 0u);
    h = msys_fnv_u64(h, (uint64_t)sec);
    h = msys_fnv_u64(h, (uint64_t)nsec);
    return h;
}

static int msys_posix_open_dir_nofollow(int parent_fd, const char *seg, int *out_fd) {
    *out_fd = -1;
    struct stat lst;
    if (fstatat(parent_fd, seg, &lst, AT_SYMLINK_NOFOLLOW) != 0) {
        return msys_posix_map_err(errno);
    }
    if (S_ISLNK(lst.st_mode)) return MSYS_FILES_ERR_SYMLINK;
    if (!S_ISDIR(lst.st_mode)) return MSYS_FILES_ERR_NOT_DIR;

    int fd = openat(parent_fd, seg, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) {
        int err = errno;
        if (err == ENOTDIR) {
            struct stat re;
            if (fstatat(parent_fd, seg, &re, AT_SYMLINK_NOFOLLOW) == 0 && S_ISLNK(re.st_mode)) {
                return MSYS_FILES_ERR_SYMLINK;
            }
        }
        return msys_posix_map_err(err);
    }
    struct stat st;
    if (fstat(fd, &st) != 0) {
        (void)close(fd);
        return MSYS_FILES_ERR_IO;
    }
    if (!S_ISDIR(st.st_mode)) {
        (void)close(fd);
        return MSYS_FILES_ERR_NOT_DIR;
    }
    *out_fd = fd;
    return 0;
}

static int msys_posix_open_mod_root(
    const uint8_t *gdir, size_t gdir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    int is_exports,
    int *out_fd
) {
    *out_fd = -1;
    char gdir_c[MSYS_FILES_MAX_GAME_DIR + 1u];
    memcpy(gdir_c, gdir, gdir_len);
    gdir_c[gdir_len] = '\0';

    int gfd = open(gdir_c, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (gfd < 0) return msys_posix_map_err(errno);

    int cfd = -1;
    if (is_exports) {
        int src = msys_posix_open_dir_nofollow(gfd, "exports", &cfd);
        (void)close(gfd);
        if (src != 0) return src;
    } else {
        cfd = openat(gfd, "config", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
        int cerr = errno;
        (void)close(gfd);
        if (cfd < 0) return msys_posix_map_err(cerr);
    }

    char mod_c[MSYS_FILES_MAX_MOD_ID + 1u];
    memcpy(mod_c, mod_id, mod_id_len);
    mod_c[mod_id_len] = '\0';

    int mfd = -1;
    int rc = msys_posix_open_dir_nofollow(cfd, mod_c, &mfd);
    (void)close(cfd);
    if (rc != 0) return rc;
    *out_fd = mfd;
    return 0;
}

static ssize_t msys_posix_read_retry(int fd, uint8_t *buf, size_t n) {
    for (;;) {
        ssize_t r = read(fd, buf, n);
        if (r < 0 && errno == EINTR) continue;
        return r;
    }
}

static int64_t msys_files_list_impl(
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    const uint8_t *rel_dir, size_t rel_dir_len,
    uint32_t max_entries,
    uint64_t offset,
    uint8_t *out, size_t out_len,
    uint64_t *stamp_out,
    int is_exports
) {
    if (stamp_out) *stamp_out = 0u;
    if (out_len > 0u && !out) return MSYS_FILES_ERR_BAD_PATH;
    if (is_exports) {
        int prc = msys_validate_export_rel_path(rel_dir, rel_dir_len, 1, 0);
        if (prc != 0) return prc;
    } else if (!msys_valid_rel_path(rel_dir, rel_dir_len, 1)) {
        return MSYS_FILES_ERR_BAD_PATH;
    }
    if (!msys_valid_mod_id(mod_id, mod_id_len)) return MSYS_FILES_ERR_BAD_PATH;
    int grc = msys_valid_game_dir(game_dir, game_dir_len);
    if (grc != 0) return grc;

    int cur_fd = -1;
    int rc = msys_posix_open_mod_root(game_dir, game_dir_len, mod_id, mod_id_len, is_exports, &cur_fd);
    if (rc != 0) return rc;

    char seg[MSYS_FILES_MAX_REL_PATH + 1u];
    size_t pos = 0u;
    while (pos < rel_dir_len) {
        size_t end = pos;
        while (end < rel_dir_len && rel_dir[end] != (uint8_t)'/') end++;
        size_t slen = end - pos;
        memcpy(seg, rel_dir + pos, slen);
        seg[slen] = '\0';
        int next_fd = -1;
        rc = msys_posix_open_dir_nofollow(cur_fd, seg, &next_fd);
        (void)close(cur_fd);
        if (rc != 0) return rc;
        cur_fd = next_fd;
        pos = end + 1u;
    }

    DIR *dp = fdopendir(cur_fd);
    if (!dp) {
        (void)close(cur_fd);
        return MSYS_FILES_ERR_IO;
    }
    int dfd = dirfd(dp);
    if (dfd < 0) {
        (void)closedir(dp);
        return MSYS_FILES_ERR_IO;
    }

    MsysEntryVec entries = { NULL, 0u, 0u };
    uint32_t raw_seen = 0u;
    int64_t result = 0;

    for (;;) {
        errno = 0;
        struct dirent *ent = readdir(dp);
        if (!ent) {
            if (errno != 0) result = MSYS_FILES_ERR_IO;
            break;
        }
        const char *name = ent->d_name;
        if (name[0] == '.' && (name[1] == '\0' || (name[1] == '.' && name[2] == '\0'))) {
            continue;
        }
        raw_seen++;
        if (raw_seen > MSYS_FILES_MAX_RAW_SCAN) {
            result = MSYS_FILES_ERR_TOO_LARGE;
            break;
        }
        size_t nlen = strlen(name);
        if (nlen == 0u || msys_has_ctrl((const uint8_t *)name, nlen) || !msys_is_valid_utf8((const uint8_t *)name, nlen)) {
            continue;
        }
        struct stat st;
        if (fstatat(dfd, name, &st, AT_SYMLINK_NOFOLLOW) != 0) {
            if (errno == ENOENT) continue;
            result = MSYS_FILES_ERR_IO;
            break;
        }
        if (S_ISLNK(st.st_mode)) continue;
        char kind = 0;
        uint64_t sz = 0u;
        if (S_ISREG(st.st_mode)) {
            kind = 'f';
            sz = st.st_size > 0 ? (uint64_t)st.st_size : 0u;
        } else if (S_ISDIR(st.st_mode)) {
            kind = 'd';
            sz = 0u;
        } else {
            continue;
        }
        if (is_exports && !msys_valid_export_entry((const uint8_t *)name, nlen, kind)) {
            continue;
        }
        uint64_t mtime_ms = msys_posix_mtime_ms(&st);
        int prc = msys_entries_push(&entries, max_entries, kind, sz, mtime_ms, name, nlen);
        if (prc != 0) {
            result = prc;
            break;
        }
    }

    (void)closedir(dp);
    if (result == 0) {
        result = msys_entries_format(&entries, offset, out, out_len, stamp_out);
    }
    msys_entries_free(&entries);
    return result;
}

static int64_t msys_files_read_impl(
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    const uint8_t *rel_path, size_t rel_path_len,
    uint64_t max_bytes,
    uint64_t offset,
    uint8_t *out, size_t out_len,
    uint64_t *stamp_out,
    int is_exports
) {
    if (stamp_out) *stamp_out = 0u;
    if (out_len > 0u && !out) return MSYS_FILES_ERR_BAD_PATH;
    if (is_exports) {
        int prc = msys_validate_export_rel_path(rel_path, rel_path_len, 0, 1);
        if (prc != 0) return prc;
    } else if (!msys_valid_rel_path(rel_path, rel_path_len, 0)) {
        return MSYS_FILES_ERR_BAD_PATH;
    }
    if (!msys_valid_mod_id(mod_id, mod_id_len)) return MSYS_FILES_ERR_BAD_PATH;
    int grc = msys_valid_game_dir(game_dir, game_dir_len);
    if (grc != 0) return grc;
    if (max_bytes > (uint64_t)INT64_MAX) max_bytes = (uint64_t)INT64_MAX;

    int cur_fd = -1;
    int rc = msys_posix_open_mod_root(game_dir, game_dir_len, mod_id, mod_id_len, is_exports, &cur_fd);
    if (rc != 0) return rc;

    char seg[MSYS_FILES_MAX_REL_PATH + 1u];
    size_t pos = 0u;
    while (pos < rel_path_len) {
        size_t end = pos;
        while (end < rel_path_len && rel_path[end] != (uint8_t)'/') end++;
        size_t slen = end - pos;
        memcpy(seg, rel_path + pos, slen);
        seg[slen] = '\0';
        if (end == rel_path_len) break;
        int next_fd = -1;
        rc = msys_posix_open_dir_nofollow(cur_fd, seg, &next_fd);
        (void)close(cur_fd);
        if (rc != 0) return rc;
        cur_fd = next_fd;
        pos = end + 1u;
    }

    // Pre-check with AT_SYMLINK_NOFOLLOW so FIFOs, sockets, and devices are never opened.
    struct stat lst;
    if (fstatat(cur_fd, seg, &lst, AT_SYMLINK_NOFOLLOW) != 0) {
        int err = errno;
        (void)close(cur_fd);
        return msys_posix_map_err(err);
    }
    if (S_ISLNK(lst.st_mode)) {
        (void)close(cur_fd);
        return MSYS_FILES_ERR_SYMLINK;
    }
    if (!S_ISREG(lst.st_mode)) {
        (void)close(cur_fd);
        return MSYS_FILES_ERR_NOT_FILE;
    }

    int fd = openat(cur_fd, seg, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC);
    int oerr = errno;
    (void)close(cur_fd);
    if (fd < 0) {
        if (oerr == EISDIR) return MSYS_FILES_ERR_NOT_FILE;
        return msys_posix_map_err(oerr);
    }

    int64_t result = MSYS_FILES_ERR_IO;
    struct stat st1;
    if (fstat(fd, &st1) != 0) {
        result = MSYS_FILES_ERR_IO;
        goto done;
    }
    if (S_ISLNK(st1.st_mode)) {
        result = MSYS_FILES_ERR_SYMLINK;
        goto done;
    }
    if (!S_ISREG(st1.st_mode)) {
        result = MSYS_FILES_ERR_NOT_FILE;
        goto done;
    }
    if (st1.st_size < 0) {
        result = MSYS_FILES_ERR_IO;
        goto done;
    }
    uint64_t fsize = (uint64_t)st1.st_size;
    if (fsize > max_bytes) {
        result = MSYS_FILES_ERR_TOO_LARGE;
        goto done;
    }
    uint64_t stamp1 = msys_posix_file_stamp(&st1);

    if (out_len > 0u && offset < fsize) {
        uint64_t want = fsize - offset;
        if (want > (uint64_t)out_len) want = (uint64_t)out_len;
        if (offset > 0u) {
            if (lseek(fd, (off_t)offset, SEEK_SET) < 0) {
                result = MSYS_FILES_ERR_IO;
                goto done;
            }
        }
        uint64_t got = 0u;
        while (got < want) {
            uint64_t rem = want - got;
            size_t chunk = rem > 0x40000000ULL ? 0x40000000u : (size_t)rem;
            ssize_t r = msys_posix_read_retry(fd, out + (size_t)got, chunk);
            if (r < 0) {
                result = MSYS_FILES_ERR_IO;
                goto done;
            }
            if (r == 0) break;
            got += (uint64_t)r;
            if (offset + got > max_bytes) {
                result = MSYS_FILES_ERR_TOO_LARGE;
                goto done;
            }
        }
        if (got < want) {
            result = MSYS_FILES_ERR_IO;
            goto done;
        }
        if (offset + got == fsize) {
            uint8_t probe = 0u;
            ssize_t pr = msys_posix_read_retry(fd, &probe, 1u);
            if (pr < 0) {
                result = MSYS_FILES_ERR_IO;
                goto done;
            }
            if (pr > 0) {
                result = fsize >= max_bytes ? MSYS_FILES_ERR_TOO_LARGE : MSYS_FILES_ERR_IO;
                goto done;
            }
        }
    } else if (fsize == 0u) {
        uint8_t probe = 0u;
        ssize_t pr = msys_posix_read_retry(fd, &probe, 1u);
        if (pr < 0) {
            result = MSYS_FILES_ERR_IO;
            goto done;
        }
        if (pr > 0) {
            result = max_bytes == 0u ? MSYS_FILES_ERR_TOO_LARGE : MSYS_FILES_ERR_IO;
            goto done;
        }
    }

    struct stat st2;
    if (fstat(fd, &st2) != 0 || st2.st_size < 0) {
        result = MSYS_FILES_ERR_IO;
        goto done;
    }
    if ((uint64_t)st2.st_size > max_bytes) {
        result = MSYS_FILES_ERR_TOO_LARGE;
        goto done;
    }
    if (msys_posix_file_stamp(&st2) != stamp1) {
        result = MSYS_FILES_ERR_IO;
        goto done;
    }

    if (stamp_out) *stamp_out = stamp1;
    result = (int64_t)fsize;

done:
    (void)close(fd);
    return result;
}

#endif

int64_t msys_files_list(
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    const uint8_t *rel_dir, size_t rel_dir_len,
    uint32_t max_entries,
    uint64_t offset,
    uint8_t *out, size_t out_len,
    uint64_t *stamp_out
) {
    return msys_files_list_impl(
        game_dir, game_dir_len, mod_id, mod_id_len, rel_dir, rel_dir_len,
        max_entries, offset, out, out_len, stamp_out, 0
    );
}

int64_t msys_files_read(
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    const uint8_t *rel_path, size_t rel_path_len,
    uint64_t max_bytes,
    uint64_t offset,
    uint8_t *out, size_t out_len,
    uint64_t *stamp_out
) {
    return msys_files_read_impl(
        game_dir, game_dir_len, mod_id, mod_id_len, rel_path, rel_path_len,
        max_bytes, offset, out, out_len, stamp_out, 0
    );
}

int64_t msys_files_list_exports(
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    const uint8_t *rel_dir, size_t rel_dir_len,
    uint32_t max_entries,
    uint64_t offset,
    uint8_t *out, size_t out_len,
    uint64_t *stamp_out
) {
    return msys_files_list_impl(
        game_dir, game_dir_len, mod_id, mod_id_len, rel_dir, rel_dir_len,
        max_entries, offset, out, out_len, stamp_out, 1
    );
}

int64_t msys_files_read_export(
    const uint8_t *game_dir, size_t game_dir_len,
    const uint8_t *mod_id, size_t mod_id_len,
    const uint8_t *rel_path, size_t rel_path_len,
    uint64_t max_bytes,
    uint64_t offset,
    uint8_t *out, size_t out_len,
    uint64_t *stamp_out
) {
    return msys_files_read_impl(
        game_dir, game_dir_len, mod_id, mod_id_len, rel_path, rel_path_len,
        max_bytes, offset, out, out_len, stamp_out, 1
    );
}
