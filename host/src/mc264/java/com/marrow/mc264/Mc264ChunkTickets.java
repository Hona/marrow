package com.marrow.mc264;

import com.marrow.hostcore.ChunkIngestQueue;
import com.marrow.hostcore.HostCallCodec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/**
 * Bounded, non-blocking, non-persistent, per-mod-slot temporary chunk loading tickets for
 * {@code WorldWrite.chunk_ticket} ({@link HostCallCodec#HC_CHUNK_TICKET}).
 *
 * <p>Uses {@link ServerChunkCache#addTicketWithRadius} and
 * {@link ServerChunkCache#removeTicketWithRadius} with a dedicated {@code marrow:chunk_ticket}
 * {@link TicketType} ({@link TicketType#NO_TIMEOUT}, {@link TicketType#FLAG_LOADING} |
 * {@link TicketType#FLAG_KEEP_DIMENSION_ACTIVE}; never {@link TicketType#FLAG_PERSIST} and never
 * {@link TicketType#FLAG_SIMULATION}). Never calls {@code getChunk} or {@code setChunkForced}, and
 * never touches {@link TicketType#FORCED}.
 *
 * <p>Each {@code (slot, dim, cx, cz)} holds an independent lease with its own radius and expiry
 * tick. Multiple slots sharing {@code (dim, cx, cz)} coalesce into a single installed Minecraft
 * ticket at the maximum active radius; radius changes add the new ticket before removing the old
 * one so a chunk never briefly demotes.
 *
 * <p>Uses only common {@code net.minecraft.*} types so it is safe on a dedicated server. Does not
 * initialize {@link TicketType} in {@code <clinit>} so pure state-machine tests run on the
 * compile-only {@code MARROW_MC264_CP}.
 */
public final class Mc264ChunkTickets {
    /** Registry namespace for the temporary chunk ticket type. */
    public static final String TICKET_TYPE_NAMESPACE = "marrow";
    /** Registry path for the temporary chunk ticket type. */
    public static final String TICKET_TYPE_PATH = "chunk_ticket";

    /**
     * Compile-time {@link TicketType} flag mask: loads chunks to {@code FULL} and keeps an
     * otherwise-empty dimension active while held, without persisting to disk or simulating
     * block/entity ticks. Combined with {@link TicketType#NO_TIMEOUT} ({@code 0L}), this differs
     * from every vanilla {@link TicketType} under both identity and record equality.
     */
    static final int TICKET_FLAGS = TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE;

    /** Backend hook for installing and removing one coalesced radius ticket on the server thread. */
    interface TicketSink {
        boolean add(int dim, int cx, int cz, int radius);
        boolean remove(int dim, int cx, int cz, int radius);
    }

    record DimChunk(int dim, int cx, int cz) {}
    private record Lease(int radius, long expiresAtTick) {}

    private static final Object LOCK = new Object();
    private static final HashMap<DimChunk, HashMap<Integer, Lease>> LEASES = new HashMap<>();
    private static final HashMap<DimChunk, Integer> INSTALLED = new HashMap<>();
    private static final HashSet<DimChunk> DIRTY = new HashSet<>();
    private static final HashMap<Integer, Integer> SLOT_COUNTS = new HashMap<>();
    private static int totalLeases;
    private static long currentTick;
    private static volatile boolean hasAny;
    private static volatile TicketType ticketType;

    private Mc264ChunkTickets() {}

    /**
     * Idempotently registers {@code marrow:chunk_ticket} in {@link BuiltInRegistries#TICKET_TYPE}
     * before {@code BuiltInRegistries.freeze()}.
     */
    public static void registerType() {
        registerTypeInto(BuiltInRegistries.TICKET_TYPE);
    }

    /** Registers {@code marrow:chunk_ticket} into an unfrozen {@link TicketType} registry. */
    static TicketType registerTypeInto(Registry<TicketType> registry) {
        Identifier id = Identifier.fromNamespaceAndPath(TICKET_TYPE_NAMESPACE, TICKET_TYPE_PATH);
        if (registry.containsKey(id)) {
            if (registry == BuiltInRegistries.TICKET_TYPE && ticketType != null) {
                return ticketType;
            }
            // Standalone holders remain unbound until freeze(); avoid getValue() on unbound refs.
            var ref = registry.get(id);
            if (ref.isPresent() && ref.get().isBound()) {
                TicketType existing = ref.get().value();
                if (registry == BuiltInRegistries.TICKET_TYPE) {
                    ticketType = existing;
                }
                return existing;
            }
            return ticketType();
        }
        TicketType candidate = ticketType();
        TicketType registered = Registry.register(
            registry,
            ResourceKey.create(Registries.TICKET_TYPE, id),
            candidate
        );
        if (registry == BuiltInRegistries.TICKET_TYPE) {
            ticketType = registered;
        }
        return registered;
    }

    /** Returns the singleton non-persistent {@link TicketType} used by temporary chunk tickets. */
    static TicketType ticketType() {
        TicketType cur = ticketType;
        if (cur != null) {
            return cur;
        }
        synchronized (LOCK) {
            cur = ticketType;
            if (cur == null) {
                cur = new TicketType(TicketType.NO_TIMEOUT, TICKET_FLAGS);
                ticketType = cur;
            }
            return cur;
        }
    }

    /** Returns {@code true} when any lease, installed ticket, or pending removal is tracked. */
    public static boolean hasAny() {
        return hasAny;
    }

    /** Returns the total number of active per-slot ticket leases across all dimensions. */
    static int activeLeaseCount() {
        synchronized (LOCK) {
            return totalLeases;
        }
    }

    /** Returns the number of active ticket leases owned by {@code slot}. */
    static int activeLeaseCountForSlot(int slot) {
        synchronized (LOCK) {
            Integer c = SLOT_COUNTS.get(Integer.valueOf(slot));
            return c != null ? c.intValue() : 0;
        }
    }

    /** Returns the currently installed Minecraft ticket radius at {@code (dim, cx, cz)}, or {@code -1}. */
    static int installedRadius(int dim, int cx, int cz) {
        synchronized (LOCK) {
            Integer r = INSTALLED.get(new DimChunk(dim, cx, cz));
            return r != null ? r.intValue() : -1;
        }
    }

    /** Returns the number of chunks awaiting server-thread ticket reconciliation. */
    static int pendingDirtyCount() {
        synchronized (LOCK) {
            return DIRTY.size();
        }
    }

    /**
     * Handles {@link HostCallCodec#HC_CHUNK_TICKET} ({@code 24 B -> 1 B} bool):
     * {@code slot: u32, dim: i32, cx: i32, cz: i32, radius: u8, pad: [u8; 3], ticks: u32}.
     */
    static int hcChunkTicket(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen != HostCallCodec.CHUNK_TICKET_REQ_WIRE_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (in[17] != 0 || in[18] != 0 || in[19] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int cx = HostCallCodec.getLe32(in, 8);
        int cz = HostCallCodec.getLe32(in, 12);
        int radius = in[16] & 0xFF;
        long ticks = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 20));
        if (slot < 0 || slot >= HostCallCodec.CHUNK_TICKET_MAX_SLOTS
            || !HostCallCodec.isValidChunkTicketArgs(cx, cz, radius, ticks)) {
            return replyBool(out, false);
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return replyBool(out, false);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return replyBool(out, false);
        }
        ServerLevel level = ad.levelForDim(dim);
        if (level == null) {
            if (ticks == 0L) {
                return replyBool(out, dropUnloadedLease(slot, dim, cx, cz));
            }
            return replyBool(out, false);
        }
        boolean ok = apply(slot, dim, cx, cz, radius, (int) ticks, liveSink(ad));
        return replyBool(out, ok);
    }

    private static int replyBool(byte[] out, boolean ok) {
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static TicketSink liveSink(Mc264Adapter ad) {
        return new TicketSink() {
            @Override
            public boolean add(int dim, int cx, int cz, int radius) {
                ServerLevel lvl = ad.levelForDim(dim);
                if (lvl == null) {
                    return false;
                }
                ServerChunkCache cache = lvl.getChunkSource();
                if (cache == null) {
                    return false;
                }
                cache.addTicketWithRadius(ticketType(), new ChunkPos(cx, cz), radius);
                return true;
            }

            @Override
            public boolean remove(int dim, int cx, int cz, int radius) {
                ServerLevel lvl = ad.levelForDim(dim);
                if (lvl == null) {
                    return false;
                }
                ServerChunkCache cache = lvl.getChunkSource();
                if (cache == null) {
                    return false;
                }
                cache.removeTicketWithRadius(ticketType(), new ChunkPos(cx, cz), radius);
                return true;
            }
        };
    }

    /**
     * Acquires, extends, or releases ({@code ticks == 0}) one slot-owned temporary chunk ticket on
     * the server thread and reconciles any dirty Minecraft tickets through {@code sink}.
     */
    static boolean apply(int slot, int dim, int cx, int cz, int radius, int ticks, TicketSink sink) {
        if (sink == null || slot < 0 || slot >= HostCallCodec.CHUNK_TICKET_MAX_SLOTS
            || !HostCallCodec.isValidChunkTicketArgs(cx, cz, radius, Integer.toUnsignedLong(ticks))) {
            return false;
        }
        DimChunk dc = new DimChunk(dim, cx, cz);
        Integer slotKey = Integer.valueOf(slot);
        synchronized (LOCK) {
            HashMap<Integer, Lease> bySlot = LEASES.get(dc);
            if (ticks == 0) {
                if (bySlot != null && bySlot.remove(slotKey) != null) {
                    decrementSlotCountLocked(slotKey);
                    totalLeases--;
                    if (bySlot.isEmpty()) {
                        LEASES.remove(dc);
                    }
                    markDirtyIfChangedLocked(dc);
                }
            } else {
                long newExpiry = saturatingAdd(currentTick, ticks);
                if (newExpiry <= currentTick) {
                    return false;
                }
                Lease existing = bySlot != null ? bySlot.get(slotKey) : null;
                if (existing != null) {
                    int mergedRadius = Math.max(existing.radius(), radius);
                    long mergedExpiry = Math.max(existing.expiresAtTick(), newExpiry);
                    bySlot.put(slotKey, new Lease(mergedRadius, mergedExpiry));
                    markDirtyIfChangedLocked(dc);
                } else {
                    int slotCount = SLOT_COUNTS.getOrDefault(slotKey, 0);
                    if (slotCount >= HostCallCodec.CHUNK_TICKET_MAX_PER_SLOT
                        || totalLeases >= HostCallCodec.CHUNK_TICKET_MAX_GLOBAL) {
                        return false;
                    }
                    if (bySlot == null) {
                        bySlot = new HashMap<>(2);
                        LEASES.put(dc, bySlot);
                    }
                    bySlot.put(slotKey, new Lease(radius, newExpiry));
                    SLOT_COUNTS.put(slotKey, Integer.valueOf(slotCount + 1));
                    totalLeases++;
                    markDirtyIfChangedLocked(dc);
                }
            }
            refreshHasAnyLocked();
        }
        boolean targetFailed = flushDirty(sink, ticks > 0 ? dc : null);
        return !targetFailed;
    }

    private static boolean dropUnloadedLease(int slot, int dim, int cx, int cz) {
        DimChunk dc = new DimChunk(dim, cx, cz);
        Integer slotKey = Integer.valueOf(slot);
        synchronized (LOCK) {
            HashMap<Integer, Lease> bySlot = LEASES.get(dc);
            boolean had = bySlot != null && bySlot.containsKey(slotKey);
            if (bySlot != null || INSTALLED.containsKey(dc) || DIRTY.contains(dc)) {
                dropAllLeasesForChunkLocked(dc);
                INSTALLED.remove(dc);
                DIRTY.remove(dc);
                refreshHasAnyLocked();
            }
            return had;
        }
    }

    /**
     * Thread-safely removes every temporary chunk ticket owned by {@code slot}. Reconciles
     * {@link ServerChunkCache} immediately when called on the server thread outside chunk
     * generation and shutdown; otherwise defers removal to the next server tick or ticket call.
     */
    public static void clearSlot(Mc264Adapter ad, int slot) {
        if (slot < 0 || !hasAny) {
            return;
        }
        TicketSink sink = null;
        if (ad != null && !ad.isServerStoppingOrStopped()) {
            MinecraftServer srv = ad.server();
            if (srv != null && srv.isSameThread() && !Mc264StagedChunkGen.isInChunkGen(ad)) {
                sink = liveSink(ad);
            }
        }
        clearSlot(slot, sink);
    }

    /** Removes every lease owned by {@code slot}; flushes immediately when {@code sink != null}. */
    static int clearSlot(int slot, TicketSink sink) {
        if (slot < 0) {
            return 0;
        }
        Integer slotKey = Integer.valueOf(slot);
        int removed = 0;
        synchronized (LOCK) {
            if (SLOT_COUNTS.containsKey(slotKey)) {
                Iterator<Map.Entry<DimChunk, HashMap<Integer, Lease>>> it = LEASES.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<DimChunk, HashMap<Integer, Lease>> entry = it.next();
                    HashMap<Integer, Lease> bySlot = entry.getValue();
                    if (bySlot.remove(slotKey) != null) {
                        removed++;
                        totalLeases--;
                        DimChunk dc = entry.getKey();
                        if (bySlot.isEmpty()) {
                            it.remove();
                        }
                        markDirtyIfChangedLocked(dc);
                    }
                }
                SLOT_COUNTS.remove(slotKey);
                refreshHasAnyLocked();
            }
        }
        if (sink != null && hasAny) {
            flushDirty(sink, null);
        }
        return removed;
    }

    /**
     * Advances the ticket clock by one server tick, expires elapsed leases, and flushes any
     * deferred off-thread slot-clear removals. Single volatile read when idle.
     */
    static void onServerTickBefore(Mc264Adapter ad, MinecraftServer srv) {
        if (!hasAny || ad == null || srv == null || !srv.isSameThread()
            || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return;
        }
        tick(liveSink(ad));
    }

    /** Advances the monotonic ticket clock by one tick, expires elapsed leases, and flushes. */
    static int tick(TicketSink sink) {
        if (!hasAny) {
            return 0;
        }
        int expired = 0;
        synchronized (LOCK) {
            if (totalLeases == 0 && INSTALLED.isEmpty() && DIRTY.isEmpty()) {
                hasAny = false;
                return 0;
            }
            if (currentTick < Long.MAX_VALUE) {
                currentTick++;
            }
            long now = currentTick;
            if (totalLeases > 0) {
                Iterator<Map.Entry<DimChunk, HashMap<Integer, Lease>>> it = LEASES.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<DimChunk, HashMap<Integer, Lease>> entry = it.next();
                    HashMap<Integer, Lease> bySlot = entry.getValue();
                    boolean chunkChanged = false;
                    Iterator<Map.Entry<Integer, Lease>> sit = bySlot.entrySet().iterator();
                    while (sit.hasNext()) {
                        Map.Entry<Integer, Lease> se = sit.next();
                        if (se.getValue().expiresAtTick() <= now) {
                            sit.remove();
                            decrementSlotCountLocked(se.getKey());
                            totalLeases--;
                            expired++;
                            chunkChanged = true;
                        }
                    }
                    if (chunkChanged) {
                        DimChunk dc = entry.getKey();
                        if (bySlot.isEmpty()) {
                            it.remove();
                        }
                        markDirtyIfChangedLocked(dc);
                    }
                }
            }
            refreshHasAnyLocked();
        }
        if (sink != null) {
            flushDirty(sink, null);
        }
        return expired;
    }

    /**
     * Releases all active temporary tickets before {@code MinecraftServer.stopServer()} saves and
     * closes levels.
     */
    static void onBeforeServerStop(Mc264Adapter ad, MinecraftServer srv) {
        if (!hasAny) {
            return;
        }
        TicketSink sink = (ad != null && srv != null && srv.isSameThread()) ? liveSink(ad) : null;
        releaseAll(sink);
    }

    /** Clears all leases and, when {@code sink != null}, removes every installed ticket. */
    static int releaseAll(TicketSink sink) {
        List<Map.Entry<DimChunk, Integer>> toRemove;
        synchronized (LOCK) {
            toRemove = (sink != null && !INSTALLED.isEmpty())
                ? new ArrayList<>(INSTALLED.entrySet())
                : List.of();
            LEASES.clear();
            INSTALLED.clear();
            DIRTY.clear();
            SLOT_COUNTS.clear();
            totalLeases = 0;
            currentTick = 0L;
            hasAny = false;
        }
        for (Map.Entry<DimChunk, Integer> e : toRemove) {
            DimChunk dc = e.getKey();
            sink.remove(dc.dim(), dc.cx(), dc.cz(), e.getValue().intValue());
        }
        return toRemove.size();
    }

    /** Drops all in-memory ticket tracking state (called on server stop, world load, and detach). */
    public static void reset() {
        synchronized (LOCK) {
            LEASES.clear();
            INSTALLED.clear();
            DIRTY.clear();
            SLOT_COUNTS.clear();
            totalLeases = 0;
            currentTick = 0L;
            hasAny = false;
        }
    }

    /**
     * Returns a lock-free snapshot predicate covering every chunk within an active ticket's
     * {@code (2 * radius + 1)} square so {@link ChunkIngestQueue} keeps preloaded destinations in
     * {@code world_mirror} under mirror-budget pressure, or {@code null} when no ticket is active.
     */
    static ChunkIngestQueue.ForcedColumnPredicate snapshotCoveredPredicate() {
        if (!hasAny) {
            return null;
        }
        final int[] snap;
        final int len;
        synchronized (LOCK) {
            if (LEASES.isEmpty()) {
                return null;
            }
            snap = new int[LEASES.size() * 4];
            int p = 0;
            for (Map.Entry<DimChunk, HashMap<Integer, Lease>> entry : LEASES.entrySet()) {
                int r = maxRadius(entry.getValue());
                if (r >= 0) {
                    DimChunk dc = entry.getKey();
                    snap[p++] = dc.dim();
                    snap[p++] = dc.cx();
                    snap[p++] = dc.cz();
                    snap[p++] = r;
                }
            }
            len = p;
        }
        if (len == 0) {
            return null;
        }
        return (dim, cx, cz) -> {
            for (int i = 0; i < len; i += 4) {
                if (snap[i] != dim) {
                    continue;
                }
                int tcx = snap[i + 1];
                int tcz = snap[i + 2];
                int r = snap[i + 3];
                if (cx >= tcx - r && cx <= tcx + r && cz >= tcz - r && cz <= tcz + r) {
                    return true;
                }
            }
            return false;
        };
    }

    /**
     * Reconciles every entry in {@link #DIRTY} on the server thread without holding {@link #LOCK}
     * across {@code sink} calls. Adds the new radius before removing the old radius so a chunk
     * never briefly demotes. Returns {@code true} when {@code watchTarget} failed to install.
     */
    private static boolean flushDirty(TicketSink sink, DimChunk watchTarget) {
        boolean watchFailed = false;
        while (true) {
            DimChunk dc;
            int oldR;
            int newR;
            synchronized (LOCK) {
                Iterator<DimChunk> it = DIRTY.iterator();
                if (!it.hasNext()) {
                    refreshHasAnyLocked();
                    return watchFailed;
                }
                dc = it.next();
                it.remove();
                Integer cur = INSTALLED.get(dc);
                oldR = cur != null ? cur.intValue() : -1;
                newR = desiredRadiusLocked(dc);
                if (oldR == newR) {
                    continue;
                }
            }
            boolean added = true;
            if (newR >= 0) {
                added = sink.add(dc.dim(), dc.cx(), dc.cz(), newR);
            }
            if (oldR >= 0 && (newR < 0 || added)) {
                sink.remove(dc.dim(), dc.cx(), dc.cz(), oldR);
            }
            synchronized (LOCK) {
                int nowInstalled;
                if (newR >= 0 && !added) {
                    dropAllLeasesForChunkLocked(dc);
                    INSTALLED.remove(dc);
                    nowInstalled = -1;
                    if (dc.equals(watchTarget)) {
                        watchFailed = true;
                    }
                } else if (newR >= 0) {
                    INSTALLED.put(dc, Integer.valueOf(newR));
                    nowInstalled = newR;
                } else {
                    INSTALLED.remove(dc);
                    nowInstalled = -1;
                }
                if (desiredRadiusLocked(dc) != nowInstalled) {
                    DIRTY.add(dc);
                }
                refreshHasAnyLocked();
            }
        }
    }

    private static void dropAllLeasesForChunkLocked(DimChunk dc) {
        HashMap<Integer, Lease> bySlot = LEASES.remove(dc);
        if (bySlot == null) {
            return;
        }
        for (Integer slotKey : bySlot.keySet()) {
            decrementSlotCountLocked(slotKey);
            totalLeases--;
        }
    }

    private static void decrementSlotCountLocked(Integer slotKey) {
        Integer cur = SLOT_COUNTS.get(slotKey);
        if (cur == null) {
            return;
        }
        int next = cur.intValue() - 1;
        if (next <= 0) {
            SLOT_COUNTS.remove(slotKey);
        } else {
            SLOT_COUNTS.put(slotKey, Integer.valueOf(next));
        }
    }

    private static int desiredRadiusLocked(DimChunk dc) {
        HashMap<Integer, Lease> bySlot = LEASES.get(dc);
        return bySlot != null ? maxRadius(bySlot) : -1;
    }

    private static int maxRadius(HashMap<Integer, Lease> bySlot) {
        int best = -1;
        for (Lease lease : bySlot.values()) {
            if (lease.radius() > best) {
                best = lease.radius();
            }
        }
        return best;
    }

    private static void markDirtyIfChangedLocked(DimChunk dc) {
        Integer cur = INSTALLED.get(dc);
        int oldR = cur != null ? cur.intValue() : -1;
        int newR = desiredRadiusLocked(dc);
        if (oldR != newR) {
            DIRTY.add(dc);
        } else {
            DIRTY.remove(dc);
        }
    }

    private static void refreshHasAnyLocked() {
        hasAny = totalLeases > 0 || !INSTALLED.isEmpty() || !DIRTY.isEmpty();
    }

    private static long saturatingAdd(long base, int delta) {
        long d = delta;
        if (d <= 0L) {
            return base;
        }
        return base > Long.MAX_VALUE - d ? Long.MAX_VALUE : base + d;
    }
}
