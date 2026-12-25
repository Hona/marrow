package com.marrow.mc264;

import com.marrow.hostcore.HostQueryCodec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Dedicated-server-safe handler for {@link HostQueryCodec#OP_DATA_LIST_RESOURCES} and
 * {@link HostQueryCodec#OP_DATA_READ_RESOURCE}, exposing {@link ResourceManager#listResourceStacks}
 * and {@link ResourceManager#getResourceStack} with bounded chunked reads and a small LRU cache.
 *
 * <p>Never imports {@code net.minecraft.client.*}; client {@link ResourceManager} access is supplied
 * lazily by {@link Mc264Adapter} only on non-dedicated hosts.
 */
final class Mc264DataResources implements HostQueryCodec.Handler {
    static final int DOMAIN_SERVER = 0;
    static final int DOMAIN_CLIENT = 1;
    static final int MAX_PREFIX_BYTES = 256;
    static final int MAX_SUFFIX_BYTES = 64;
    static final int MAX_ID_BYTES = 512;
    static final int MAX_RESOURCE_BYTES = 1_048_576;
    static final int MAX_LISTING_BYTES = 4 * 1_048_576;
    static final int RESP_HDR_BYTES = 20;
    static final int MAX_CHUNK_BYTES = 65_504;
    private static final int LIST_CACHE_CAP = 8;
    private static final int READ_CACHE_CAP = 8;

    private record CachedBytes(ResourceManager owner, long stamp, byte[] data) {}

    private final Supplier<ResourceManager> serverRm;
    private final Supplier<ResourceManager> clientRm;
    private final AtomicLong serverRevision = new AtomicLong(0L);
    private final AtomicLong clientRevision = new AtomicLong(1L);
    private volatile ResourceManager lastClientRm;

    private final Object cacheLock = new Object();
    private final Map<String, CachedBytes> listCache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CachedBytes> eldest) {
            return size() > LIST_CACHE_CAP;
        }
    };
    private final Map<String, CachedBytes> readCache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CachedBytes> eldest) {
            return size() > READ_CACHE_CAP;
        }
    };

    Mc264DataResources(Supplier<ResourceManager> serverRm, Supplier<ResourceManager> clientRm) {
        this.serverRm = serverRm;
        this.clientRm = clientRm;
    }

    /** Increments and returns the monotonic server datapack revision, clearing cached snapshots. */
    long bumpServerRevision() {
        long next = serverRevision.incrementAndGet();
        synchronized (cacheLock) {
            listCache.clear();
            readCache.clear();
        }
        return next;
    }

    /** Returns the current monotonic server datapack revision. */
    long serverRevision() {
        return serverRevision.get();
    }

    /** Returns the current monotonic client resource-cache revision. */
    long clientRevision() {
        return clientRevision.get();
    }

    /** Clears cached listings and resource bytes (for example on disconnect or client reload). */
    void invalidateClient() {
        clientRevision.incrementAndGet();
        synchronized (cacheLock) {
            listCache.clear();
            readCache.clear();
        }
    }

    @Override
    public long handle(int op, byte[] in, byte[] out) {
        return switch (op) {
            case HostQueryCodec.OP_DATA_LIST_RESOURCES -> handleList(in, out);
            case HostQueryCodec.OP_DATA_READ_RESOURCE -> handleRead(in, out);
            default -> HostQueryCodec.ERR_NOT_FOUND;
        };
    }

    private ResourceManager resolveManager(int domain) {
        if (domain == DOMAIN_SERVER) {
            return serverRm != null ? serverRm.get() : null;
        }
        if (domain == DOMAIN_CLIENT) {
            ResourceManager rm = clientRm != null ? clientRm.get() : null;
            if (rm != null && rm != lastClientRm) {
                lastClientRm = rm;
                clientRevision.incrementAndGet();
            }
            return rm;
        }
        return null;
    }

    private long stampFor(int domain, ResourceManager rm) {
        long rev = domain == DOMAIN_SERVER ? Math.max(1L, serverRevision.get()) : clientRevision.get();
        return (rev << 32) ^ Integer.toUnsignedLong(System.identityHashCode(rm));
    }

    private long handleList(byte[] in, byte[] out) {
        if (in == null || out == null || in.length < 16 || out.length < RESP_HDR_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int domain = in[0] & 0xFF;
        if (domain > DOMAIN_CLIENT || in[1] != 0 || le16u(in, 2) != 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        long offset = Integer.toUnsignedLong(le32(in, 4));
        int maxBytes = le32(in, 8);
        int pLen = le16u(in, 12);
        int sLen = le16u(in, 14);
        if (maxBytes < 0 || pLen <= 0 || pLen > MAX_PREFIX_BYTES || sLen > MAX_SUFFIX_BYTES
            || 16 + pLen + sLen != in.length) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        String prefix = new String(in, 16, pLen, StandardCharsets.UTF_8);
        String suffix = sLen == 0 ? "" : new String(in, 16 + pLen, sLen, StandardCharsets.UTF_8);
        if (!isValidPrefix(prefix) || suffix.indexOf('\0') >= 0 || suffix.indexOf('\\') >= 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        ResourceManager rm = resolveManager(domain);
        if (rm == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        long stamp = stampFor(domain, rm);
        String cacheKey = domain + "\0" + prefix + "\0" + suffix;
        byte[] listing = null;
        synchronized (cacheLock) {
            CachedBytes hit = listCache.get(cacheKey);
            if (hit != null && hit.owner == rm && hit.stamp == stamp) {
                listing = hit.data;
            }
        }
        if (listing == null) {
            Map<Identifier, List<Resource>> stacks;
            try {
                stacks = rm.listResourceStacks(prefix, id -> id != null && id.getPath().endsWith(suffix));
            } catch (RuntimeException e) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            List<String> keys = new ArrayList<>(stacks.size());
            Map<String, Integer> depths = new java.util.HashMap<>(stacks.size() * 2 + 1);
            for (Map.Entry<Identifier, List<Resource>> e : stacks.entrySet()) {
                Identifier id = e.getKey();
                List<Resource> list = e.getValue();
                if (id == null || list == null || list.isEmpty()) {
                    continue;
                }
                String s = id.toString();
                keys.add(s);
                depths.put(s, list.size());
            }
            Collections.sort(keys);
            ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.min(4096, keys.size() * 48));
            for (int i = 0; i < keys.size(); i++) {
                String k = keys.get(i);
                int d = depths.get(k);
                byte[] line = (k + "\t" + d + "\n").getBytes(StandardCharsets.UTF_8);
                if (bos.size() + line.length > MAX_LISTING_BYTES) {
                    return HostQueryCodec.ERR_OVERSIZED;
                }
                bos.write(line, 0, line.length);
            }
            listing = bos.toByteArray();
            synchronized (cacheLock) {
                listCache.put(cacheKey, new CachedBytes(rm, stamp, listing));
            }
        }
        return writeChunk(listing, stamp, offset, maxBytes, out);
    }

    private long handleRead(byte[] in, byte[] out) {
        if (in == null || out == null || in.length < 16 || out.length < RESP_HDR_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int domain = in[0] & 0xFF;
        int idLen = le16u(in, 2);
        int stackIndex = le32(in, 4);
        long offset = Integer.toUnsignedLong(le32(in, 8));
        int maxBytes = le32(in, 12);
        if (domain > DOMAIN_CLIENT || in[1] != 0 || stackIndex < 0 || maxBytes < 0
            || idLen < 3 || idLen > MAX_ID_BYTES || 16 + idLen != in.length) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        String rawId = new String(in, 16, idLen, StandardCharsets.UTF_8);
        if (rawId.indexOf('\0') >= 0 || rawId.indexOf('\\') >= 0 || rawId.indexOf(':') <= 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Identifier id = Identifier.tryParse(rawId);
        if (id == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        ResourceManager rm = resolveManager(domain);
        if (rm == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        long stamp = stampFor(domain, rm);
        String cacheKey = domain + "\0" + stackIndex + "\0" + id;
        byte[] data = null;
        synchronized (cacheLock) {
            CachedBytes hit = readCache.get(cacheKey);
            if (hit != null && hit.owner == rm && hit.stamp == stamp) {
                data = hit.data;
            }
        }
        if (data == null) {
            List<Resource> stack;
            try {
                stack = rm.getResourceStack(id);
            } catch (RuntimeException e) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            if (stack == null || stackIndex >= stack.size()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            Resource res = stack.get(stackIndex);
            if (res == null) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            try (InputStream is = res.open()) {
                data = readBounded(is, MAX_RESOURCE_BYTES);
            } catch (IOException | RuntimeException e) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            if (data == null) {
                return HostQueryCodec.ERR_OVERSIZED;
            }
            synchronized (cacheLock) {
                readCache.put(cacheKey, new CachedBytes(rm, stamp, data));
            }
        }
        return writeChunk(data, stamp, offset, maxBytes, out);
    }

    private static byte[] readBounded(InputStream is, int maxBytes) throws IOException {
        if (is == null) {
            return new byte[0];
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream(1024);
        byte[] buf = new byte[8192];
        int total = 0;
        while (true) {
            int n = is.read(buf);
            if (n < 0) {
                break;
            }
            if (n > maxBytes - total) {
                return null;
            }
            bos.write(buf, 0, n);
            total += n;
        }
        return bos.toByteArray();
    }

    private static long writeChunk(byte[] data, long stamp, long offset, int maxBytes, byte[] out) {
        int fit = Math.min(out.length - RESP_HDR_BYTES, Math.min(maxBytes, MAX_CHUNK_BYTES));
        int copyN = 0;
        if (offset < data.length && fit > 0) {
            copyN = (int) Math.min(fit, data.length - offset);
            System.arraycopy(data, (int) offset, out, RESP_HDR_BYTES, copyN);
        }
        putLe64(out, 0, data.length);
        putLe64(out, 8, stamp);
        putLe32(out, 16, copyN);
        return RESP_HDR_BYTES + copyN;
    }

    static boolean isValidPrefix(String p) {
        if (p == null || p.isEmpty() || p.charAt(0) == '/' || p.charAt(p.length() - 1) == '/') {
            return false;
        }
        if (p.indexOf('\0') >= 0 || p.indexOf('\\') >= 0 || p.indexOf(':') >= 0 || p.contains("//")) {
            return false;
        }
        int start = 0;
        while (start <= p.length()) {
            int slash = p.indexOf('/', start);
            int end = slash < 0 ? p.length() : slash;
            if (end - start == 2 && p.charAt(start) == '.' && p.charAt(start + 1) == '.') {
                return false;
            }
            if (slash < 0) {
                break;
            }
            start = slash + 1;
        }
        return true;
    }

    private static int le16u(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    private static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    private static void putLe64(byte[] b, int off, long v) {
        putLe32(b, off, (int) v);
        putLe32(b, off + 4, (int) (v >>> 32));
    }
}