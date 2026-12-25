/* Loopback-only (127.0.0.1) non-blocking TCP IPC server, local HTTP helper,
 * and fail-closed owner-only atomic file write helper. */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#include <ctype.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <wchar.h>
typedef SOCKET msys_sock_t;
#define MSYS_INVALID_SOCK INVALID_SOCKET
#define msys_closesock(s) closesocket(s)
#define MSYS_SHUT_WR SD_SEND
#else
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <pthread.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <time.h>
#include <unistd.h>
typedef int msys_sock_t;
#define MSYS_INVALID_SOCK (-1)
#define msys_closesock(s) close(s)
#define MSYS_SHUT_WR SHUT_WR
#endif

#define MSYS_IPC_MAX_CLIENTS 8
#define MSYS_IPC_SLOT_BITS 3u
#define MSYS_IPC_SLOT_MASK ((1u << MSYS_IPC_SLOT_BITS) - 1u)
#define MSYS_IPC_GEN_MASK ((uint32_t)0x0FFFFFFFu)
#define MSYS_IPC_BUF_CAP 65536u
#define MSYS_IPC_MAX_INTR 16
#ifndef MSYS_IPC_IDLE_TIMEOUT_MS
#define MSYS_IPC_IDLE_TIMEOUT_MS 5000u
#endif
#ifndef MSYS_IPC_MAX_REQ_AGE_MS
#define MSYS_IPC_MAX_REQ_AGE_MS ((uint64_t)MSYS_IPC_IDLE_TIMEOUT_MS * 6u)
#endif
#define MSYS_IPC_PATH_CAP 4096u
#define MSYS_PRIV_TMP_CAP (MSYS_IPC_PATH_CAP + 96u)
#define MSYS_PRIV_TMP_ATTEMPTS 32u

_Static_assert(
    MSYS_IPC_MAX_CLIENTS == (1 << MSYS_IPC_SLOT_BITS),
    "MSYS_IPC_MAX_CLIENTS must equal 1 << MSYS_IPC_SLOT_BITS"
);
_Static_assert(
    ((MSYS_IPC_GEN_MASK << MSYS_IPC_SLOT_BITS) | MSYS_IPC_SLOT_MASK) == (uint32_t)INT32_MAX,
    "encoded IPC client_id must stay strictly within nonnegative int32_t"
);

static const char MSYS_HTTP_408[] =
    "HTTP/1.1 408 Request Timeout\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
static const char MSYS_HTTP_413[] =
    "HTTP/1.1 413 Payload Too Large\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";

typedef struct MsysIpcClient {
    msys_sock_t fd;
    int active;
    int waiting_resp;
    uint32_t gen;
    uint64_t accepted_at_ms;
    uint64_t last_activity_ms;
    size_t len;
    uint8_t buf[MSYS_IPC_BUF_CAP];
} MsysIpcClient;

typedef struct MsysIpcReject {
    msys_sock_t fd;
    const char *resp;
    size_t len;
} MsysIpcReject;

#ifdef _WIN32
static SRWLOCK g_ipc_lock = SRWLOCK_INIT;
static SRWLOCK g_wsa_lock = SRWLOCK_INIT;
static SRWLOCK g_advapi_lock = SRWLOCK_INIT;
static int g_wsa_ready = 0;
static volatile LONG g_priv_nonce = 0;
#else
static pthread_mutex_t g_ipc_lock = PTHREAD_MUTEX_INITIALIZER;
static uint64_t g_priv_nonce = 0u;
#endif

static msys_sock_t g_listen_fd = MSYS_INVALID_SOCK;
static MsysIpcClient g_clients[MSYS_IPC_MAX_CLIENTS];

static void msys_ipc_lock(void) {
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_ipc_lock);
#else
    (void)pthread_mutex_lock(&g_ipc_lock);
#endif
}

static void msys_ipc_unlock(void) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(&g_ipc_lock);
#else
    (void)pthread_mutex_unlock(&g_ipc_lock);
#endif
}

static int msys_sock_valid(msys_sock_t s) {
#ifdef _WIN32
    return s != INVALID_SOCKET;
#else
    return s >= 0;
#endif
}

static int32_t msys_clamp_i32(size_t n) {
    return n > (size_t)INT32_MAX ? INT32_MAX : (int32_t)n;
}

static int msys_net_init(void) {
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_wsa_lock);
    int ok = g_wsa_ready;
    if (!ok) {
        WSADATA wsa;
        if (WSAStartup(MAKEWORD(2, 2), &wsa) == 0) {
            g_wsa_ready = 1;
            ok = 1;
        }
    }
    ReleaseSRWLockExclusive(&g_wsa_lock);
    return ok;
#else
    return 1;
#endif
}

static int msys_set_nonblock(msys_sock_t s) {
    if (!msys_sock_valid(s)) return 0;
#ifdef _WIN32
    (void)SetHandleInformation((HANDLE)s, HANDLE_FLAG_INHERIT, 0u);
    u_long one = 1u;
    return ioctlsocket(s, (long)FIONBIO, &one) == 0;
#else
    int fd_fl = fcntl(s, F_GETFD, 0);
    if (fd_fl >= 0) {
        (void)fcntl(s, F_SETFD, fd_fl | FD_CLOEXEC);
    }
    int fl = fcntl(s, F_GETFL, 0);
    if (fl < 0) return 0;
    return fcntl(s, F_SETFL, fl | O_NONBLOCK) == 0;
#endif
}

static void msys_tune_sock(msys_sock_t s) {
    if (!msys_sock_valid(s)) return;
    int one = 1;
    (void)setsockopt(s, IPPROTO_TCP, TCP_NODELAY, (const char *)&one, (int)sizeof(one));
#ifdef __APPLE__
    (void)setsockopt(s, SOL_SOCKET, SO_NOSIGPIPE, &one, (socklen_t)sizeof(one));
#endif
}

static int msys_is_intr(void) {
#ifdef _WIN32
    return WSAGetLastError() == WSAEINTR;
#else
    return errno == EINTR;
#endif
}

static int msys_would_block(void) {
#ifdef _WIN32
    int e = WSAGetLastError();
    return e == WSAEWOULDBLOCK || e == WSAEINPROGRESS;
#else
    return errno == EAGAIN || errno == EWOULDBLOCK || errno == EINPROGRESS;
#endif
}

static uint64_t msys_now_ms(void) {
#ifdef _WIN32
    return (uint64_t)GetTickCount64();
#else
    struct timespec ts;
    ts.tv_sec = 0;
    ts.tv_nsec = 0;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0 || ts.tv_sec < 0) return 0u;
    return (uint64_t)ts.tv_sec * 1000u + (uint64_t)(ts.tv_nsec / 1000000L);
#endif
}

static uint64_t msys_elapsed_ms(uint64_t start) {
    uint64_t now = msys_now_ms();
    return now >= start ? (now - start) : 0u;
}

static int msys_rem_timeout_ms(uint64_t start, uint32_t timeout_ms) {
    uint64_t elapsed = msys_elapsed_ms(start);
    if (elapsed >= (uint64_t)timeout_ms) return 0;
    uint64_t rem = (uint64_t)timeout_ms - elapsed;
    return rem > (uint64_t)INT32_MAX ? INT32_MAX : (int)rem;
}

/* Wait for readability (want_write=0) or writability/connect failure (want_write=1).
 * Retries internally on EINTR/WSAEINTR until deadline.
 * Returns 1 if ready, 0 on timeout, -1 on error. */
static int msys_wait_sock(msys_sock_t s, int want_write, int timeout_ms) {
    if (!msys_sock_valid(s)) return -1;
    if (timeout_ms < 0) timeout_ms = 0;
    uint64_t start = msys_now_ms();
    uint32_t budget = (uint32_t)timeout_ms;
    int intr_count = 0;
    for (;;) {
        int rem = budget == 0u ? 0 : msys_rem_timeout_ms(start, budget);
#ifdef _WIN32
        fd_set set;
        fd_set err_set;
        FD_ZERO(&set);
        FD_SET(s, &set);
        FD_ZERO(&err_set);
        if (want_write) FD_SET(s, &err_set);
        struct timeval tv;
        tv.tv_sec = rem / 1000;
        tv.tv_usec = (rem % 1000) * 1000;
        int r = want_write
            ? select(0, NULL, &set, &err_set, &tv)
            : select(0, &set, NULL, NULL, &tv);
        if (r > 0) return 1;
        if (r == 0) return 0;
        if (msys_is_intr() && intr_count < MSYS_IPC_MAX_INTR && (rem > 0 || budget == 0u)) {
            intr_count++;
            if (budget == 0u) return 0;
            continue;
        }
        return -1;
#else
        struct pollfd pfd;
        pfd.fd = s;
        pfd.events = want_write ? POLLOUT : POLLIN;
        pfd.revents = 0;
        int r = poll(&pfd, 1, rem);
        if (r < 0) {
            if (msys_is_intr() && intr_count < MSYS_IPC_MAX_INTR) {
                intr_count++;
                if (budget == 0u || msys_rem_timeout_ms(start, budget) == 0) return 0;
                continue;
            }
            return -1;
        }
        if (r == 0) return 0;
        if ((pfd.revents & POLLNVAL) != 0) return -1;
        return 1;
#endif
    }
}

static uint32_t msys_ipc_bump_gen(uint32_t gen) {
    uint32_t next = (gen + 1u) & MSYS_IPC_GEN_MASK;
    if (next == 0u) next = 1u;
    return next;
}

static msys_sock_t msys_detach_client_locked(int idx) {
    if (idx < 0 || idx >= MSYS_IPC_MAX_CLIENTS) return MSYS_INVALID_SOCK;
    MsysIpcClient *c = &g_clients[idx];
    msys_sock_t fd = c->active ? c->fd : MSYS_INVALID_SOCK;
    if (c->active || c->waiting_resp) {
        c->gen = msys_ipc_bump_gen(c->gen);
    }
    c->fd = MSYS_INVALID_SOCK;
    c->active = 0;
    c->waiting_resp = 0;
    c->accepted_at_ms = 0u;
    c->last_activity_ms = 0u;
    c->len = 0u;
    return fd;
}

static size_t msys_ipc_detach_all_locked(msys_sock_t *out, size_t cap) {
    size_t n = 0u;
    for (int i = 0; i < MSYS_IPC_MAX_CLIENTS; i++) {
        msys_sock_t fd = msys_detach_client_locked(i);
        if (msys_sock_valid(fd)) {
            if (n < cap) {
                out[n++] = fd;
            } else {
                (void)msys_closesock(fd);
            }
        }
    }
    if (msys_sock_valid(g_listen_fd)) {
        msys_sock_t lfd = g_listen_fd;
        g_listen_fd = MSYS_INVALID_SOCK;
        if (n < cap) {
            out[n++] = lfd;
        } else {
            (void)msys_closesock(lfd);
        }
    } else {
        g_listen_fd = MSYS_INVALID_SOCK;
    }
    return n;
}

static void msys_close_socks(const msys_sock_t *socks, size_t count) {
    for (size_t i = 0u; i < count; i++) {
        if (msys_sock_valid(socks[i])) {
            (void)msys_closesock(socks[i]);
        }
    }
}

void msys_ipc_close(void) {
    msys_sock_t to_close[MSYS_IPC_MAX_CLIENTS + 1];
    msys_ipc_lock();
    size_t n = msys_ipc_detach_all_locked(to_close, MSYS_IPC_MAX_CLIENTS + 1);
    msys_ipc_unlock();
    msys_close_socks(to_close, n);
}

int32_t msys_ipc_listen(uint32_t requested_port) {
    if (requested_port > 65535u) return -1;
    if (!msys_net_init()) return -2;

    msys_sock_t s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (!msys_sock_valid(s)) return -3;

    int one = 1;
#ifdef _WIN32
    (void)setsockopt(s, SOL_SOCKET, SO_EXCLUSIVEADDRUSE, (const char *)&one, (int)sizeof(one));
#else
    (void)setsockopt(s, SOL_SOCKET, SO_REUSEADDR, &one, (socklen_t)sizeof(one));
#endif
    msys_tune_sock(s);
    if (!msys_set_nonblock(s)) {
        (void)msys_closesock(s);
        return -4;
    }

    msys_sock_t prev_socks[MSYS_IPC_MAX_CLIENTS + 1];
    msys_ipc_lock();
    size_t prev_n = msys_ipc_detach_all_locked(prev_socks, MSYS_IPC_MAX_CLIENTS + 1);
    msys_ipc_unlock();
    msys_close_socks(prev_socks, prev_n);

    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    addr.sin_port = htons((uint16_t)requested_port);
    if (bind(s, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
        (void)msys_closesock(s);
        return -5;
    }
    if (listen(s, MSYS_IPC_MAX_CLIENTS) != 0) {
        (void)msys_closesock(s);
        return -6;
    }

    struct sockaddr_in bound;
    memset(&bound, 0, sizeof(bound));
#ifdef _WIN32
    int blen = (int)sizeof(bound);
#else
    socklen_t blen = (socklen_t)sizeof(bound);
#endif
    if (getsockname(s, (struct sockaddr *)&bound, &blen) != 0) {
        (void)msys_closesock(s);
        return -7;
    }
    uint16_t port = ntohs(bound.sin_port);
    if (port == 0u) {
        (void)msys_closesock(s);
        return -7;
    }
    msys_ipc_lock();
    prev_n = msys_ipc_detach_all_locked(prev_socks, MSYS_IPC_MAX_CLIENTS + 1);
    g_listen_fd = s;
    msys_ipc_unlock();
    msys_close_socks(prev_socks, prev_n);
    return (int32_t)port;
}

static int msys_http_is_digit(uint8_t c) {
    return c >= (uint8_t)'0' && c <= (uint8_t)'9';
}

// Validates RFC 9112 status-line: "HTTP/" DIGIT "." DIGIT SP 3DIGIT SP [ reason-phrase ].
static int msys_http_valid_status_line(const uint8_t *buf, size_t len) {
    if (len < 13u) return 0;
    if (memcmp(buf, "HTTP/", 5u) != 0) return 0;
    if (!msys_http_is_digit(buf[5]) || buf[6] != (uint8_t)'.' || !msys_http_is_digit(buf[7])) {
        return 0;
    }
    if (buf[8] != (uint8_t)' ') return 0;
    if (!msys_http_is_digit(buf[9]) || !msys_http_is_digit(buf[10]) || !msys_http_is_digit(buf[11])) {
        return 0;
    }
    if (buf[12] != (uint8_t)' ') return 0;
    for (size_t i = 13u; i < len; i++) {
        uint8_t c = buf[i];
        if ((c < 0x20u && c != (uint8_t)'\t') || c == 0x7Fu) {
            return 0;
        }
    }
    return 1;
}

// Returns 1 if buf[0..len] holds a complete HTTP message (sets *total_out),
// 0 if incomplete, -1 if malformed, -2 if oversized relative to max_cap.
// When is_response is non-zero, validates the HTTP response status line.
static int msys_http_complete(
    const uint8_t *buf, size_t len, size_t max_cap, int is_response,
    size_t *total_out, int *has_cl_out
) {
    if (has_cl_out) *has_cl_out = 0;
    if (!buf || !total_out) return -1;
    size_t hdr_end = 0u;
    if (len >= 4u) {
        size_t limit = len - 4u;
        for (size_t i = 0u; i <= limit; i++) {
            if (buf[i] == '\r' && buf[i + 1u] == '\n' && buf[i + 2u] == '\r' && buf[i + 3u] == '\n') {
                hdr_end = i + 4u;
                break;
            }
        }
    }
    if (hdr_end == 0u) {
        return len >= max_cap ? -2 : 0;
    }
    if (hdr_end > max_cap) return -2;

    /* Skip the request/status line; reject an empty start line. */
    size_t first_end = 0u;
    while (first_end + 1u < hdr_end && !(buf[first_end] == '\r' && buf[first_end + 1u] == '\n')) {
        first_end++;
    }
    if (first_end == 0u || first_end + 2u > hdr_end) return -1;
    if (is_response && !msys_http_valid_status_line(buf, first_end)) return -1;

    size_t content_len = 0u;
    int seen_cl = 0;
    int oversized = 0;
    const char *key = "content-length:";
    const size_t key_len = 15u;
    size_t pos = first_end + 2u;
    while (pos < hdr_end) {
        size_t line_end = pos;
        while (line_end + 1u < hdr_end && !(buf[line_end] == '\r' && buf[line_end + 1u] == '\n')) {
            line_end++;
        }
        size_t line_len = line_end - pos;
        if (line_len >= key_len) {
            int match = 1;
            for (size_t k = 0u; k < key_len; k++) {
                if (tolower((unsigned char)buf[pos + k]) != (unsigned char)key[k]) {
                    match = 0;
                    break;
                }
            }
            if (match) {
                size_t p = pos + key_len;
                while (p < line_end && (buf[p] == ' ' || buf[p] == '\t')) p++;
                size_t val = 0u;
                int digits = 0;
                int overflow = 0;
                while (p < line_end && isdigit((unsigned char)buf[p])) {
                    size_t d = (size_t)(buf[p] - '0');
                    if (!overflow) {
                        if (d > max_cap || val > (max_cap - d) / 10u) {
                            overflow = 1;
                        } else {
                            val = val * 10u + d;
                        }
                    }
                    digits = 1;
                    p++;
                }
                while (p < line_end && (buf[p] == ' ' || buf[p] == '\t')) p++;
                if (!digits || p != line_end) return -1;
                if (overflow) {
                    if (seen_cl && !oversized) return -1;
                    oversized = 1;
                } else {
                    if (oversized) return -1;
                    if (seen_cl && val != content_len) return -1;
                    content_len = val;
                }
                seen_cl = 1;
                if (has_cl_out) *has_cl_out = 1;
            }
        }
        if (line_end + 2u > hdr_end) break;
        pos = line_end + 2u;
    }

    if (oversized || content_len > max_cap - hdr_end) return -2;
    size_t total = hdr_end + content_len;
    if (len < total) return 0;
    *total_out = total;
    return 1;
}

static int msys_send_all(msys_sock_t s, const uint8_t *data, size_t len, uint32_t timeout_ms) {
    if (!msys_sock_valid(s) || (!data && len > 0u)) return -1;
    size_t sent = 0u;
    uint64_t start = msys_now_ms();
    int intr_count = 0;
    int flags = 0;
#if !defined(_WIN32) && !defined(__APPLE__)
    flags = MSG_NOSIGNAL;
#endif
    while (sent < len) {
        size_t chunk = len - sent;
        if (chunk > (size_t)INT32_MAX) chunk = (size_t)INT32_MAX;
#ifdef _WIN32
        int n = send(s, (const char *)(data + sent), (int)chunk, flags);
#else
        ssize_t n = send(s, data + sent, chunk, flags);
#endif
        if (n > 0) {
            sent += (size_t)n;
            intr_count = 0;
            continue;
        }
        if (n < 0 && msys_is_intr()) {
            intr_count++;
            if (intr_count > MSYS_IPC_MAX_INTR && msys_elapsed_ms(start) >= (uint64_t)timeout_ms) {
                return -1;
            }
            continue;
        }
        if (n < 0 && msys_would_block()) {
            int rem = msys_rem_timeout_ms(start, timeout_ms);
            if (rem <= 0) return -1;
            if (msys_wait_sock(s, 1, rem) <= 0) return -1;
            continue;
        }
        return -1;
    }
    return (int)msys_clamp_i32(sent);
}

static int msys_client_expired(const MsysIpcClient *c, uint64_t now) {
    if (now >= c->last_activity_ms &&
        (now - c->last_activity_ms) >= (uint64_t)MSYS_IPC_IDLE_TIMEOUT_MS) {
        return 1;
    }
    if ((uint64_t)MSYS_IPC_MAX_REQ_AGE_MS > 0u &&
        now >= c->accepted_at_ms &&
        (now - c->accepted_at_ms) >= (uint64_t)MSYS_IPC_MAX_REQ_AGE_MS) {
        return 1;
    }
    return 0;
}

static void msys_send_best_effort(msys_sock_t s, const uint8_t *data, size_t len) {
    if (!msys_sock_valid(s) || !data || len == 0u) return;
    int flags = 0;
#if !defined(_WIN32) && !defined(__APPLE__)
    flags = MSG_NOSIGNAL;
#endif
    int intr_count = 0;
    size_t chunk = len > (size_t)INT32_MAX ? (size_t)INT32_MAX : len;
    for (;;) {
#ifdef _WIN32
        int n = send(s, (const char *)data, (int)chunk, flags);
#else
        ssize_t n = send(s, data, chunk, flags);
#endif
        if (n < 0 && msys_is_intr() && intr_count < MSYS_IPC_MAX_INTR) {
            intr_count++;
            continue;
        }
        break;
    }
}

static void msys_flush_rejects(const MsysIpcReject *rejects, size_t count) {
    for (size_t i = 0u; i < count; i++) {
        msys_sock_t fd = rejects[i].fd;
        if (!msys_sock_valid(fd)) continue;
        if (rejects[i].resp && rejects[i].len > 0u) {
            msys_send_best_effort(fd, (const uint8_t *)rejects[i].resp, rejects[i].len);
            (void)shutdown(fd, MSYS_SHUT_WR);
        }
        (void)msys_closesock(fd);
    }
}

static void msys_queue_sock_close(
    msys_sock_t fd, const char *resp, size_t resp_len,
    MsysIpcReject *rejects, size_t *nrejects, size_t cap
) {
    if (!msys_sock_valid(fd)) return;
    if (*nrejects < cap) {
        rejects[*nrejects].fd = fd;
        rejects[*nrejects].resp = resp;
        rejects[*nrejects].len = resp_len;
        (*nrejects)++;
    } else {
        (void)msys_closesock(fd);
    }
}

static void msys_queue_reject_locked(
    int idx, const char *resp, size_t resp_len,
    MsysIpcReject *rejects, size_t *nrejects, size_t cap
) {
    msys_sock_t fd = msys_detach_client_locked(idx);
    msys_queue_sock_close(fd, resp, resp_len, rejects, nrejects, cap);
}

static int32_t msys_drain_client_locked(
    int i, size_t req_len, size_t effective_cap,
    uint8_t *client_id_out, uint8_t *req_out,
    MsysIpcReject *rejects, size_t *nrejects, size_t reject_cap
) {
    MsysIpcClient *c = &g_clients[i];
    if (!c->active || c->waiting_resp) return 0;
    if (!msys_sock_valid(c->fd)) {
        (void)msys_detach_client_locked(i);
        return 0;
    }

    int peer_closed = 0;
    int recv_intr = 0;
    while (c->len < MSYS_IPC_BUF_CAP) {
        size_t avail = MSYS_IPC_BUF_CAP - c->len;
#ifdef _WIN32
        int n = recv(c->fd, (char *)(c->buf + c->len), (int)avail, 0);
#else
        ssize_t n = recv(c->fd, c->buf + c->len, avail, 0);
#endif
        if (n > 0) {
            c->len += (size_t)n;
            c->last_activity_ms = msys_now_ms();
            recv_intr = 0;
            continue;
        }
        if (n == 0) {
            peer_closed = 1;
            break;
        }
        if (msys_is_intr()) {
            if (recv_intr < MSYS_IPC_MAX_INTR) {
                recv_intr++;
                continue;
            }
            break;
        }
        if (msys_would_block()) break;
        if (c->len > 0u) {
            peer_closed = 1;
            break;
        }
        msys_queue_reject_locked(i, NULL, 0u, rejects, nrejects, reject_cap);
        return 0;
    }

    size_t total = 0u;
    int st = msys_http_complete(c->buf, c->len, effective_cap, 0, &total, NULL);
    if (st == -2 || (st == 1 && total > req_len)) {
        msys_queue_reject_locked(
            i, MSYS_HTTP_413, sizeof(MSYS_HTTP_413) - 1u, rejects, nrejects, reject_cap
        );
        return 0;
    }
    if (st < 0) {
        msys_queue_reject_locked(i, NULL, 0u, rejects, nrejects, reject_cap);
        return 0;
    }
    if (st == 0) {
        if (peer_closed) {
            msys_queue_reject_locked(i, NULL, 0u, rejects, nrejects, reject_cap);
        } else if (msys_client_expired(c, msys_now_ms())) {
            msys_queue_reject_locked(
                i, MSYS_HTTP_408, sizeof(MSYS_HTTP_408) - 1u, rejects, nrejects, reject_cap
            );
        }
        return 0;
    }

    uint32_t id = ((c->gen & MSYS_IPC_GEN_MASK) << MSYS_IPC_SLOT_BITS) | (uint32_t)i;
    client_id_out[0] = (uint8_t)(id & 0xFFu);
    client_id_out[1] = (uint8_t)((id >> 8) & 0xFFu);
    client_id_out[2] = (uint8_t)((id >> 16) & 0xFFu);
    client_id_out[3] = (uint8_t)((id >> 24) & 0xFFu);
    memcpy(req_out, c->buf, total);
    /* Single-response Connection: close contract: discard any pipelined tail. */
    c->len = 0u;
    c->waiting_resp = 1;
    return msys_clamp_i32(total);
}

int32_t msys_ipc_poll_req(
    uint8_t *client_id_out, size_t cid_len,
    uint8_t *req_out, size_t req_len
) {
    if (!client_id_out || cid_len < 4u || !req_out || req_len == 0u) return -1;

    MsysIpcReject rejects[MSYS_IPC_MAX_CLIENTS * 3];
    size_t nrejects = 0u;
    const size_t reject_cap = sizeof(rejects) / sizeof(rejects[0]);
    size_t effective_cap = req_len < MSYS_IPC_BUF_CAP ? req_len : MSYS_IPC_BUF_CAP;
    int32_t result = 0;

    msys_ipc_lock();
    if (!msys_sock_valid(g_listen_fd)) {
        msys_ipc_unlock();
        return -1;
    }

    /* Drain readable clients before evicting idle ones so queued data is not
     * dropped when a poll runs late, and so expired silent slots free up
     * before accepting new connections. */
    for (int i = 0; i < MSYS_IPC_MAX_CLIENTS; i++) {
        int32_t got = msys_drain_client_locked(
            i, req_len, effective_cap, client_id_out, req_out, rejects, &nrejects, reject_cap
        );
        if (got > 0) {
            result = got;
            break;
        }
    }

    if (result == 0) {
        uint64_t now = msys_now_ms();
        uint32_t newly_accepted = 0u;
        int accept_intr = 0;
        for (int iter = 0; iter < MSYS_IPC_MAX_CLIENTS; iter++) {
            msys_sock_t cs = accept(g_listen_fd, NULL, NULL);
            if (!msys_sock_valid(cs)) {
                if (msys_is_intr() && accept_intr < MSYS_IPC_MAX_INTR) {
                    accept_intr++;
                    iter--;
                    continue;
                }
                break;
            }
            int slot = -1;
            for (int i = 0; i < MSYS_IPC_MAX_CLIENTS; i++) {
                if (!g_clients[i].active) {
                    slot = i;
                    break;
                }
            }
            if (slot < 0 || !msys_set_nonblock(cs)) {
                msys_queue_sock_close(cs, NULL, 0u, rejects, &nrejects, reject_cap);
                continue;
            }
            msys_tune_sock(cs);
            g_clients[slot].fd = cs;
            g_clients[slot].active = 1;
            g_clients[slot].waiting_resp = 0;
            g_clients[slot].accepted_at_ms = now;
            g_clients[slot].last_activity_ms = now;
            g_clients[slot].len = 0u;
            newly_accepted |= (1u << (uint32_t)slot);
        }

        for (int i = 0; i < MSYS_IPC_MAX_CLIENTS; i++) {
            if ((newly_accepted & (1u << (uint32_t)i)) == 0u) continue;
            int32_t got = msys_drain_client_locked(
                i, req_len, effective_cap, client_id_out, req_out, rejects, &nrejects, reject_cap
            );
            if (got > 0) {
                result = got;
                break;
            }
        }
    }

    msys_ipc_unlock();
    msys_flush_rejects(rejects, nrejects);
    return result;
}

int32_t msys_ipc_send_resp(int32_t client_id, const uint8_t *resp, size_t resp_len) {
    if (client_id < 0) return -1;
    if (!resp && resp_len > 0u) return -1;
    uint32_t uid = (uint32_t)client_id;
    uint32_t slot = uid & MSYS_IPC_SLOT_MASK;
    uint32_t gen = (uid >> MSYS_IPC_SLOT_BITS) & MSYS_IPC_GEN_MASK;
    if (slot >= (uint32_t)MSYS_IPC_MAX_CLIENTS) return -1;

    msys_ipc_lock();
    MsysIpcClient *c = &g_clients[slot];
    if (!c->active || !c->waiting_resp || c->gen != gen || !msys_sock_valid(c->fd)) {
        msys_ipc_unlock();
        return -1;
    }
    msys_sock_t fd = msys_detach_client_locked((int)slot);
    msys_ipc_unlock();

    int sent = 0;
    if (resp && resp_len > 0u) {
        sent = msys_send_all(fd, resp, resp_len, 250u);
    }
    (void)shutdown(fd, MSYS_SHUT_WR);
    (void)msys_closesock(fd);
    return (int32_t)sent;
}

/* Writes up to data_len bytes to an active waiting_resp client without blocking
 * and without closing the socket on success or EWOULDBLOCK/EAGAIN.
 * When data_len == 0, runs a non-blocking MSG_PEEK liveness probe: returns 0
 * while the peer stays open, or -1 (detaching and closing the slot) on EOF or
 * socket error. When data_len > 0, returns bytes sent (> 0, possibly partial),
 * 0 when the socket would block, or -1 (detaching and closing the slot) on an
 * invalid/stale client_id or socket error. */
int32_t msys_ipc_send_nonblock(int32_t client_id, const uint8_t *data, size_t data_len) {
    if (client_id < 0) return -1;
    if (!data && data_len > 0u) return -1;
    uint32_t uid = (uint32_t)client_id;
    uint32_t slot = uid & MSYS_IPC_SLOT_MASK;
    uint32_t gen = (uid >> MSYS_IPC_SLOT_BITS) & MSYS_IPC_GEN_MASK;
    if (slot >= (uint32_t)MSYS_IPC_MAX_CLIENTS) return -1;

    msys_sock_t close_fd = MSYS_INVALID_SOCK;
    int32_t rc = -1;

    msys_ipc_lock();
    MsysIpcClient *c = &g_clients[slot];
    if (!c->active || !c->waiting_resp || c->gen != gen || !msys_sock_valid(c->fd)) {
        msys_ipc_unlock();
        return -1;
    }

    if (data_len == 0u) {
        uint8_t probe = 0u;
        int intr_count = 0;
        for (;;) {
#ifdef _WIN32
            int n = recv(c->fd, (char *)&probe, 1, MSG_PEEK);
#else
            ssize_t n = recv(c->fd, &probe, 1u, MSG_PEEK);
#endif
            if (n > 0) {
                rc = 0;
                break;
            }
            if (n == 0) {
                close_fd = msys_detach_client_locked((int)slot);
                rc = -1;
                break;
            }
            if (msys_is_intr()) {
                if (intr_count < MSYS_IPC_MAX_INTR) {
                    intr_count++;
                    continue;
                }
                rc = 0;
                break;
            }
            if (msys_would_block()) {
                rc = 0;
                break;
            }
            close_fd = msys_detach_client_locked((int)slot);
            rc = -1;
            break;
        }
    } else {
        int flags = 0;
#if !defined(_WIN32) && !defined(__APPLE__)
        flags = MSG_NOSIGNAL;
#endif
        size_t chunk = data_len > (size_t)INT32_MAX ? (size_t)INT32_MAX : data_len;
        int intr_count = 0;
        for (;;) {
#ifdef _WIN32
            int n = send(c->fd, (const char *)data, (int)chunk, flags);
#else
            ssize_t n = send(c->fd, data, chunk, flags);
#endif
            if (n > 0) {
                c->last_activity_ms = msys_now_ms();
                rc = msys_clamp_i32((size_t)n);
                break;
            }
            if (n < 0 && msys_is_intr()) {
                if (intr_count < MSYS_IPC_MAX_INTR) {
                    intr_count++;
                    continue;
                }
                rc = 0;
                break;
            }
            if (n < 0 && msys_would_block()) {
                rc = 0;
                break;
            }
            close_fd = msys_detach_client_locked((int)slot);
            rc = -1;
            break;
        }
    }
    msys_ipc_unlock();

    if (msys_sock_valid(close_fd)) {
        (void)msys_closesock(close_fd);
    }
    return rc;
}

int32_t msys_http_get_local(
    uint32_t port,
    const uint8_t *req, size_t req_len,
    uint8_t *resp_out, size_t resp_len,
    uint32_t timeout_ms
) {
    if (port == 0u || port > 65535u) return -1;
    if ((!req && req_len > 0u) || (!resp_out && resp_len > 0u)) return -1;
    if (!msys_net_init()) return -2;

    msys_sock_t s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (!msys_sock_valid(s)) return -2;
    msys_tune_sock(s);
    if (!msys_set_nonblock(s)) {
        (void)msys_closesock(s);
        return -2;
    }

    uint64_t start = msys_now_ms();
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    addr.sin_port = htons((uint16_t)port);
    int cr = connect(s, (struct sockaddr *)&addr, sizeof(addr));
    if (cr != 0) {
        if (!msys_would_block() && !msys_is_intr()) {
            (void)msys_closesock(s);
            return -2;
        }
        int rem = msys_rem_timeout_ms(start, timeout_ms);
        if (msys_wait_sock(s, 1, rem) <= 0) {
            (void)msys_closesock(s);
            return -2;
        }
        int so_err = 0;
#ifdef _WIN32
        int elen = (int)sizeof(so_err);
#else
        socklen_t elen = (socklen_t)sizeof(so_err);
#endif
        if (getsockopt(s, SOL_SOCKET, SO_ERROR, (char *)&so_err, &elen) != 0 || so_err != 0) {
            (void)msys_closesock(s);
            return -2;
        }
    }

    if (req && req_len > 0u) {
        uint64_t elapsed = msys_elapsed_ms(start);
        uint32_t rem = elapsed < (uint64_t)timeout_ms ? (timeout_ms - (uint32_t)elapsed) : 0u;
        if (msys_send_all(s, req, req_len, rem) < 0) {
            (void)msys_closesock(s);
            return -3;
        }
    }

    if (resp_len == 0u) {
        (void)msys_closesock(s);
        return 0;
    }

    size_t got = 0u;
    int recv_intr = 0;
    int eof = 0;
    int last_st = 0;
    int last_has_cl = 0;
    size_t last_total = 0u;
    while (got < resp_len) {
        size_t avail = resp_len - got;
        if (avail > (size_t)INT32_MAX) avail = (size_t)INT32_MAX;
#ifdef _WIN32
        int n = recv(s, (char *)(resp_out + got), (int)avail, 0);
#else
        ssize_t n = recv(s, resp_out + got, avail, 0);
#endif
        if (n > 0) {
            got += (size_t)n;
            recv_intr = 0;
            last_total = 0u;
            last_has_cl = 0;
            last_st = msys_http_complete(resp_out, got, resp_len, 1, &last_total, &last_has_cl);
            if (last_st < 0) {
                (void)msys_closesock(s);
                return -5;
            }
            if (last_st == 1 && last_has_cl) {
                (void)msys_closesock(s);
                return msys_clamp_i32(last_total);
            }
            continue;
        }
        if (n == 0) {
            eof = 1;
            break;
        }
        if (msys_is_intr()) {
            recv_intr++;
            if (recv_intr > MSYS_IPC_MAX_INTR && msys_elapsed_ms(start) >= (uint64_t)timeout_ms) {
                (void)msys_closesock(s);
                return -4;
            }
            continue;
        }
        if (msys_would_block()) {
            int rem = msys_rem_timeout_ms(start, timeout_ms);
            if (rem <= 0) {
                (void)msys_closesock(s);
                return -4;
            }
            int wr = msys_wait_sock(s, 0, rem);
            if (wr == 0) {
                (void)msys_closesock(s);
                return -4;
            }
            if (wr < 0) {
                (void)msys_closesock(s);
                return -5;
            }
            continue;
        }
        (void)msys_closesock(s);
        return -5;
    }

    if (!eof) {
        /* Buffer filled without completing a Content-Length response. For a
         * close-delimited body with complete headers, confirm clean EOF so an
         * exact-fit response succeeds while an oversized one fails closed. */
        if (last_st != 1 || last_has_cl) {
            (void)msys_closesock(s);
            return -5;
        }
        recv_intr = 0;
        for (;;) {
            uint8_t extra = 0u;
#ifdef _WIN32
            int n = recv(s, (char *)&extra, 1, 0);
#else
            ssize_t n = recv(s, &extra, 1u, 0);
#endif
            if (n == 0) {
                eof = 1;
                break;
            }
            if (n > 0) {
                (void)msys_closesock(s);
                return -5;
            }
            if (msys_is_intr()) {
                recv_intr++;
                if (recv_intr > MSYS_IPC_MAX_INTR && msys_elapsed_ms(start) >= (uint64_t)timeout_ms) {
                    (void)msys_closesock(s);
                    return -4;
                }
                continue;
            }
            if (msys_would_block()) {
                int rem = msys_rem_timeout_ms(start, timeout_ms);
                if (rem <= 0) {
                    (void)msys_closesock(s);
                    return -4;
                }
                int wr = msys_wait_sock(s, 0, rem);
                if (wr == 0) {
                    (void)msys_closesock(s);
                    return -4;
                }
                if (wr < 0) {
                    (void)msys_closesock(s);
                    return -5;
                }
                continue;
            }
            (void)msys_closesock(s);
            return -5;
        }
    }

    (void)msys_closesock(s);
    if (!eof || got == 0u) return -5;
    last_total = 0u;
    last_has_cl = 0;
    last_st = msys_http_complete(resp_out, got, resp_len, 1, &last_total, &last_has_cl);
    if (last_st != 1) return -5;
    return msys_clamp_i32(last_has_cl ? last_total : got);
}

uint64_t msys_pid(void) {
#ifdef _WIN32
    return (uint64_t)GetCurrentProcessId();
#else
    return (uint64_t)getpid();
#endif
}

uint64_t msys_monotonic_ns(void) {
#ifdef _WIN32
    LARGE_INTEGER freq;
    LARGE_INTEGER now;
    if (!QueryPerformanceFrequency(&freq) || freq.QuadPart <= 0) {
        return 0u;
    }
    if (!QueryPerformanceCounter(&now) || now.QuadPart <= 0) {
        return 0u;
    }
    uint64_t ticks = (uint64_t)now.QuadPart;
    uint64_t hz = (uint64_t)freq.QuadPart;
    return (ticks / hz) * UINT64_C(1000000000)
        + ((ticks % hz) * UINT64_C(1000000000)) / hz;
#else
    struct timespec ts;
    ts.tv_sec = 0;
    ts.tv_nsec = 0;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0 || ts.tv_sec < 0 || ts.tv_nsec < 0) {
        return 0u;
    }
    return (uint64_t)ts.tv_sec * UINT64_C(1000000000) + (uint64_t)ts.tv_nsec;
#endif
}

/* ---------------------------------------------------------------------------
 * Fail-closed owner-only atomic file write helper
 * --------------------------------------------------------------------------- */

#ifdef _WIN32
typedef BOOL (WINAPI *msys_open_proc_tok_fn)(HANDLE, DWORD, PHANDLE);
typedef BOOL (WINAPI *msys_open_thr_tok_fn)(HANDLE, DWORD, BOOL, PHANDLE);
typedef BOOL (WINAPI *msys_get_tok_info_fn)(HANDLE, TOKEN_INFORMATION_CLASS, LPVOID, DWORD, PDWORD);
typedef BOOL (WINAPI *msys_sid_to_str_fn)(PSID, LPSTR *);
typedef BOOL (WINAPI *msys_sddl_to_sd_fn)(LPCSTR, DWORD, PSECURITY_DESCRIPTOR *, PULONG);

typedef struct MsysAdvapi {
    int attempted;
    int ok;
    HMODULE mod;
    msys_open_proc_tok_fn open_proc_tok;
    msys_open_thr_tok_fn open_thr_tok;
    msys_get_tok_info_fn get_tok_info;
    msys_sid_to_str_fn sid_to_str;
    msys_sddl_to_sd_fn sddl_to_sd;
} MsysAdvapi;

static MsysAdvapi g_advapi;

static int msys_load_advapi(MsysAdvapi *out) {
    AcquireSRWLockExclusive(&g_advapi_lock);
    if (!g_advapi.attempted) {
        g_advapi.attempted = 1;
        /* Always load from System32 with LoadLibraryW so this table owns a
         * counted module reference and avoids CWD DLL hijacking. Kept loaded
         * for process lifetime (never unloaded). */
        HMODULE hm = NULL;
        wchar_t sysdir[MAX_PATH];
        UINT slen = GetSystemDirectoryW(sysdir, (UINT)MAX_PATH);
        if (slen > 0u && slen < (UINT)MAX_PATH) {
            wchar_t full[MAX_PATH + 32];
            const wchar_t *sep = (sysdir[slen - 1u] == L'\\') ? L"" : L"\\";
            int fn = swprintf(
                full, sizeof(full) / sizeof(full[0]), L"%ls%lsadvapi32.dll", sysdir, sep
            );
            if (fn > 0 && (size_t)fn < sizeof(full) / sizeof(full[0])) {
                hm = LoadLibraryW(full);
            }
        }
        if (hm) {
            FARPROC p_open_proc = GetProcAddress(hm, "OpenProcessToken");
            FARPROC p_open_thr = GetProcAddress(hm, "OpenThreadToken");
            FARPROC p_get_info = GetProcAddress(hm, "GetTokenInformation");
            FARPROC p_sid_str = GetProcAddress(hm, "ConvertSidToStringSidA");
            FARPROC p_sddl_sd = GetProcAddress(hm, "ConvertStringSecurityDescriptorToSecurityDescriptorA");
            if (p_open_proc && p_get_info && p_sid_str && p_sddl_sd) {
                g_advapi.mod = hm;
                memcpy(&g_advapi.open_proc_tok, &p_open_proc, sizeof(p_open_proc));
                if (p_open_thr) {
                    memcpy(&g_advapi.open_thr_tok, &p_open_thr, sizeof(p_open_thr));
                }
                memcpy(&g_advapi.get_tok_info, &p_get_info, sizeof(p_get_info));
                memcpy(&g_advapi.sid_to_str, &p_sid_str, sizeof(p_sid_str));
                memcpy(&g_advapi.sddl_to_sd, &p_sddl_sd, sizeof(p_sddl_sd));
                g_advapi.ok = 1;
            }
        }
    }
    *out = g_advapi;
    ReleaseSRWLockExclusive(&g_advapi_lock);
    return out->ok;
}

static int msys_sid_string_safe(const char *sid) {
    if (!sid || sid[0] != 'S' || sid[1] != '-') return 0;
    size_t len = 2u;
    int digits = 0;
    while (sid[len] != '\0') {
        char ch = sid[len];
        if (ch >= '0' && ch <= '9') {
            digits = 1;
        } else if (ch != '-') {
            return 0;
        }
        len++;
        if (len >= 256u) return 0;
    }
    return digits;
}

static PSECURITY_DESCRIPTOR msys_build_user_only_sd(void) {
    MsysAdvapi api;
    if (!msys_load_advapi(&api)) return NULL;

    HANDLE tok = NULL;
    BOOL opened = FALSE;
    if (api.open_thr_tok) {
        opened = api.open_thr_tok(GetCurrentThread(), TOKEN_QUERY, TRUE, &tok);
        if (!opened && GetLastError() != ERROR_NO_TOKEN) {
            return NULL;
        }
    }
    if (!opened) {
        if (!api.open_proc_tok(GetCurrentProcess(), TOKEN_QUERY, &tok)) {
            return NULL;
        }
    }

    DWORD needed = 0u;
    (void)api.get_tok_info(tok, TokenUser, NULL, 0u, &needed);
    if (GetLastError() != ERROR_INSUFFICIENT_BUFFER || needed < (DWORD)sizeof(TOKEN_USER)) {
        (void)CloseHandle(tok);
        return NULL;
    }

    uint8_t *tok_buf = (uint8_t *)malloc((size_t)needed);
    if (!tok_buf) {
        (void)CloseHandle(tok);
        return NULL;
    }
    if (!api.get_tok_info(tok, TokenUser, tok_buf, needed, &needed)) {
        free(tok_buf);
        (void)CloseHandle(tok);
        return NULL;
    }
    (void)CloseHandle(tok);

    TOKEN_USER *tu = (TOKEN_USER *)(void *)tok_buf;
    LPSTR sid_str = NULL;
    if (!tu->User.Sid || !api.sid_to_str(tu->User.Sid, &sid_str) || !sid_str) {
        free(tok_buf);
        return NULL;
    }
    free(tok_buf);

    if (!msys_sid_string_safe(sid_str)) {
        (void)LocalFree(sid_str);
        return NULL;
    }

    /* Protected DACL (no inherited ACEs) granting FILE_ALL_ACCESS solely to the
     * current token user SID. */
    char sddl[300];
    int sn = snprintf(sddl, sizeof(sddl), "D:P(A;;FA;;;%s)", sid_str);
    (void)LocalFree(sid_str);
    if (sn <= 0 || (size_t)sn >= sizeof(sddl)) return NULL;

    PSECURITY_DESCRIPTOR sd = NULL;
    if (!api.sddl_to_sd(sddl, 1u, &sd, NULL) || !sd) {
        return NULL;
    }
    return sd;
}
#endif

/* Atomically writes data[0..data_len) to path[0..path_len) with strict
 * current-user-only permissions (protected NTFS DACL on Windows, mode 0600 with
 * O_CREAT|O_EXCL|O_NOFOLLOW temp + rename on POSIX). Fails closed on any ACL
 * or I/O error with zero fallback to default permissions.
 * Returns 0 on success, or negative error code (-1 args, -2 ACL/security,
 * -3 temp create, -4 write/sync/close, -5 atomic replace). */
int32_t msys_write_file_private(
    const uint8_t *path, size_t path_len,
    const uint8_t *data, size_t data_len
) {
    if (!path || path_len == 0u || path_len >= MSYS_IPC_PATH_CAP) return -1;
    if (!data && data_len > 0u) return -1;

    char cpath[MSYS_IPC_PATH_CAP];
    for (size_t i = 0u; i < path_len; i++) {
        if (path[i] == 0u) return -1;
        cpath[i] = (char)path[i];
    }
    cpath[path_len] = '\0';

#ifdef _WIN32
    wchar_t dst_w[MSYS_IPC_PATH_CAP];
    if (MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, cpath, -1, dst_w, (int)MSYS_IPC_PATH_CAP) <= 0) {
        return -1;
    }
    DWORD dst_attr = GetFileAttributesW(dst_w);
    if (dst_attr != INVALID_FILE_ATTRIBUTES &&
        (dst_attr & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) != 0u) {
        return -5;
    }

    PSECURITY_DESCRIPTOR sd = msys_build_user_only_sd();
    if (!sd) return -2;

    SECURITY_ATTRIBUTES sa;
    sa.nLength = (DWORD)sizeof(sa);
    sa.lpSecurityDescriptor = sd;
    sa.bInheritHandle = FALSE;

    DWORD pid = GetCurrentProcessId();
    LARGE_INTEGER qpc;
    qpc.QuadPart = 0;
    (void)QueryPerformanceCounter(&qpc);
    wchar_t tmp_w[MSYS_PRIV_TMP_CAP];
    HANDLE fh = INVALID_HANDLE_VALUE;
    for (uint32_t attempt = 0u; attempt < MSYS_PRIV_TMP_ATTEMPTS; attempt++) {
        unsigned long seq = (unsigned long)InterlockedIncrement(&g_priv_nonce);
        unsigned long long stamp = ((unsigned long long)GetTickCount64() << 16) ^
                                   (unsigned long long)qpc.QuadPart ^
                                   (unsigned long long)attempt;
        int tn = swprintf(
            tmp_w, sizeof(tmp_w) / sizeof(tmp_w[0]),
            L"%ls.tmp.%lu.%lu.%llu",
            dst_w, (unsigned long)pid, seq, stamp
        );
        if (tn <= 0 || (size_t)tn >= sizeof(tmp_w) / sizeof(tmp_w[0])) {
            (void)LocalFree(sd);
            return -1;
        }
        fh = CreateFileW(
            tmp_w,
            GENERIC_WRITE | DELETE | FILE_READ_ATTRIBUTES,
            0u,
            &sa,
            CREATE_NEW,
            FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OPEN_REPARSE_POINT,
            NULL
        );
        if (fh != INVALID_HANDLE_VALUE) break;
        if (GetLastError() != ERROR_FILE_EXISTS) break;
    }
    (void)LocalFree(sd);
    if (fh == INVALID_HANDLE_VALUE) return -3;

    DWORD fs_flags = 0u;
    if (!GetVolumeInformationByHandleW(fh, NULL, 0u, NULL, NULL, &fs_flags, NULL, 0u) ||
        (fs_flags & FILE_PERSISTENT_ACLS) == 0u) {
        (void)CloseHandle(fh);
        (void)DeleteFileW(tmp_w);
        return -2;
    }
    size_t off = 0u;
    int io_ok = 1;
    while (off < data_len) {
        size_t rem = data_len - off;
        DWORD chunk = rem > (size_t)0x40000000u ? (DWORD)0x40000000u : (DWORD)rem;
        DWORD wrote = 0u;
        if (!WriteFile(fh, data + off, chunk, &wrote, NULL) || wrote == 0u) {
            io_ok = 0;
            break;
        }
        off += (size_t)wrote;
    }
    if (io_ok && !FlushFileBuffers(fh)) {
        io_ok = 0;
    }
    if (!CloseHandle(fh)) {
        io_ok = 0;
    }
    if (!io_ok) {
        (void)DeleteFileW(tmp_w);
        return -4;
    }

    dst_attr = GetFileAttributesW(dst_w);
    if (dst_attr != INVALID_FILE_ATTRIBUTES &&
        (dst_attr & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) != 0u) {
        (void)DeleteFileW(tmp_w);
        return -5;
    }
    if (!MoveFileExW(tmp_w, dst_w, MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) {
        (void)DeleteFileW(tmp_w);
        return -5;
    }
    return 0;
#else
    struct stat dst_st;
    if (lstat(cpath, &dst_st) == 0 &&
        (S_ISDIR(dst_st.st_mode) || S_ISLNK(dst_st.st_mode))) {
        return -5;
    }

    unsigned long long pid = (unsigned long long)getpid();
    struct timespec ts;
    ts.tv_sec = 0;
    ts.tv_nsec = 0;
    (void)clock_gettime(CLOCK_MONOTONIC, &ts);
    unsigned long long base_stamp =
        ((unsigned long long)ts.tv_sec * 1000000000ULL) ^ (unsigned long long)ts.tv_nsec;

    char tmp_path[MSYS_PRIV_TMP_CAP];
    int fd = -1;
    for (uint32_t attempt = 0u; attempt < MSYS_PRIV_TMP_ATTEMPTS; attempt++) {
        unsigned long long seq = (unsigned long long)__atomic_fetch_add(
            &g_priv_nonce, 1u, __ATOMIC_RELAXED
        );
        int tn = snprintf(
            tmp_path, sizeof(tmp_path),
            "%s.tmp.%llu.%llu.%llu",
            cpath, pid, seq, base_stamp ^ (unsigned long long)attempt
        );
        if (tn <= 0 || (size_t)tn >= sizeof(tmp_path)) return -1;
        for (;;) {
            fd = open(tmp_path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, (mode_t)0600);
            if (fd < 0 && errno == EINTR) continue;
            break;
        }
        if (fd >= 0) break;
        if (errno != EEXIST) break;
    }
    if (fd < 0) return -3;

    struct stat tmp_st;
    if (fstat(fd, &tmp_st) != 0 || !S_ISREG(tmp_st.st_mode)) {
        (void)close(fd);
        (void)unlink(tmp_path);
        return -2;
    }
    for (;;) {
        if (fchmod(fd, (mode_t)0600) == 0) break;
        if (errno == EINTR) continue;
        (void)close(fd);
        (void)unlink(tmp_path);
        return -2;
    }

    size_t off = 0u;
    int io_ok = 1;
    while (off < data_len) {
        size_t rem = data_len - off;
        size_t chunk = rem > (size_t)SSIZE_MAX ? (size_t)SSIZE_MAX : rem;
        ssize_t wrote = write(fd, data + off, chunk);
        if (wrote < 0) {
            if (errno == EINTR) continue;
            io_ok = 0;
            break;
        }
        if (wrote == 0) {
            io_ok = 0;
            break;
        }
        off += (size_t)wrote;
    }
    if (io_ok) {
        for (;;) {
            if (fsync(fd) == 0) break;
            if (errno == EINTR) continue;
            io_ok = 0;
            break;
        }
    }
    if (close(fd) != 0) {
        io_ok = 0;
    }
    if (!io_ok) {
        (void)unlink(tmp_path);
        return -4;
    }

    if (lstat(cpath, &dst_st) == 0 &&
        (S_ISDIR(dst_st.st_mode) || S_ISLNK(dst_st.st_mode))) {
        (void)unlink(tmp_path);
        return -5;
    }
    if (rename(tmp_path, cpath) != 0) {
        (void)unlink(tmp_path);
        return -5;
    }
    return 0;
#endif
}
