package com.marrow.hostcore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Bounded, per-mod-slot result table for {@code Admin.exec_cmd_req} and {@code Admin.exec_cmd_take}.
 *
 * <p>The runtime reserves a non-zero request ID here under a per-slot, per-incarnation owner token
 * ({@code (gen << 16) | (slot + 1)}), then pushes a {@link HostAbi#CMD_EXEC} record flagged with
 * {@link #CMD_EXEC_FLAG_TRACKED} onto the server command ring so tracked commands keep strict FIFO
 * order with plain {@code Admin.exec_cmd} calls.
 *
 * <p>Vanilla may invoke {@code CommandResultCallback} multiple times (once per {@code execute as}
 * branch), later inside the same tick (when queued from an active command), or not at all (for
 * example a function without {@code return}). Started requests are therefore sealed by
 * {@link #sealFinished()} at the start of the following server tick.
 *
 * <p>Locking: every mutable operation synchronizes on {@code this} as a strict leaf lock. No method
 * calls out to external listeners, Minecraft, or native code while holding the monitor, so the lock
 * order with the native runtime lock is strictly {@code mrt_state_lock -> CommandResults.this}.
 */
public final class CommandResults {
    /** Inclusive start of the reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int COMMAND_SYNC_OP_BASE = 800;
    /** Inclusive end of the reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int COMMAND_SYNC_OP_END = 899;
    /** Reserve a request: {@code owner:u64} to {@code id:u64} ({@code 0} when refused). */
    public static final int SYNC_OP_EXEC_CMD_RESERVE = 800;
    /** Release a reserved request whose command could not be queued: {@code owner:u64, id:u64}. */
    public static final int SYNC_OP_EXEC_CMD_RELEASE = 801;
    /** Take a result: {@code owner:u64, id:u64} to {@code status:u8, pad:u8[3], value:i32, successes:u32}. */
    public static final int SYNC_OP_EXEC_CMD_TAKE = 802;
    /** Clear all requests (all generations) for one mod slot: {@code slot:u32}. */
    public static final int SYNC_OP_EXEC_CMD_CLEAR_SLOT = 803;
    /** Clear all requests across all mod slots: empty request. */
    public static final int SYNC_OP_EXEC_CMD_CLEAR_ALL = 804;

    /** {@link HostAbi#CMD_EXEC} flag indicating an {@code id:u64} LE prefix precedes the UTF-8 command. */
    public static final int CMD_EXEC_FLAG_TRACKED = 1;
    /** Byte length of the leading {@code id:u64} in a tracked {@link HostAbi#CMD_EXEC} payload. */
    public static final int TRACKED_ID_BYTES = 8;
    /** Maximum UTF-8 byte length of a tracked command string (matches {@code Admin.exec_cmd}). */
    public static final int MAX_CMD_TEXT_BYTES = 4096;
    /** Fixed byte length of one {@link #SYNC_OP_EXEC_CMD_TAKE} response. */
    public static final int RESULT_WIRE_BYTES = 12;
    /** Maximum mod slot count (matches runtime {@code MAX_MOD_SLOTS}). */
    public static final int MAX_MOD_SLOTS = 1024;
    /** Maximum queued, running, and untaken requests per mod slot. */
    public static final int MAX_PER_SLOT = 256;
    /** Maximum queued, running, and untaken requests across all mod slots combined. */
    public static final int MAX_TOTAL = 4096;
    /** Server-tick TTL for untaken sealed results and orphaned unstarted reservations (5 min at 20 TPS). */
    public static final long TTL_TICKS = 6_000L;

    public static final int STATUS_MISSING = 0;
    public static final int STATUS_PENDING = 1;
    public static final int STATUS_OK = 2;
    public static final int STATUS_FAILED = 3;
    public static final int STATUS_NO_RESULT = 4;
    public static final int STATUS_INVALID = 5;
    public static final int STATUS_VETOED = 6;

    private static final long OWNER_SLOT_MASK = 0xFFFFL;
    private static final long OWNER_GEN_MAX = 0x0000_FFFF_FFFF_FFFFL;

    /** One command result snapshot ({@code successes} stores an unsigned 32-bit count). */
    public record Result(int status, int value, int successes) {}

    private static final Result MISSING = new Result(STATUS_MISSING, 0, 0);
    private static final Result PENDING = new Result(STATUS_PENDING, 0, 0);

    private static final class Entry {
        final long owner;
        final int slot;
        boolean started;
        boolean reported;
        int value;
        int successes; // unsigned 32-bit, saturated at 0xFFFF_FFFF (-1)
        long deadlineTick;
        Result sealed;

        Entry(long owner, int slot, long deadlineTick) {
            this.owner = owner;
            this.slot = slot;
            this.deadlineTick = deadlineTick;
        }
    }

    private final Map<Long, Entry> entries = new HashMap<>();
    private final int[] perSlot = new int[MAX_MOD_SLOTS];
    private final List<Entry> running = new ArrayList<>();
    private long nextId = 1L;
    private long tick;
    private long nextExpiryTick = Long.MAX_VALUE;
    private boolean open = true;

    /** Returns {@code true} when {@code op} belongs to {@link CommandResults}. */
    public static boolean isCommandSyncOp(int op) {
        return op >= SYNC_OP_EXEC_CMD_RESERVE && op <= SYNC_OP_EXEC_CMD_CLEAR_ALL;
    }

    /** Packs a validated {@code (slot, gen)} pair into a non-zero owner token, or {@code 0L} if invalid. */
    public static long ownerToken(int slot, long gen) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || gen <= 0L || gen > OWNER_GEN_MAX) {
            return 0L;
        }
        return (gen << 16) | (slot + 1L);
    }

    /** Extracts the 0-based mod slot from {@code owner}, or {@code -1} when {@code owner} is invalid. */
    public static int slotOf(long owner) {
        if ((owner >>> 16) == 0L) {
            return -1;
        }
        int raw = (int) (owner & OWNER_SLOT_MASK);
        if (raw < 1 || raw > MAX_MOD_SLOTS) {
            return -1;
        }
        return raw - 1;
    }

    /**
     * Defense-in-depth check on the raw UTF-8 bytes of a tracked {@link HostAbi#CMD_EXEC} command.
     * Mirrors {@code marrow.cmd_req_text_is_valid} and runtime {@code is_safe_exec_cmd}.
     */
    public static boolean isValidTrackedCommandBytes(byte[] payload, int offset, int length) {
        if (payload == null || offset < 0 || length < 2 || length > MAX_CMD_TEXT_BYTES
            || offset > payload.length - length) {
            return false;
        }
        if (payload[offset] != (byte) '/') {
            return false;
        }
        int end = offset + length;
        for (int i = offset + 1; i < end; i++) {
            int c = payload[i] & 0xFF;
            if (c < 0x20 || c == 0x7F) {
                return false;
            }
            if (c == 0xC2 && i + 1 < end) {
                int next = payload[i + 1] & 0xFF;
                if (next >= 0x80 && next <= 0x9F) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Opens the table for new reservations (called when a server world loads or ticks). */
    public synchronized void open() {
        this.open = true;
    }

    /** Clears any prior-world entries and opens the table for a newly loading server world. */
    public synchronized void resetAndOpen() {
        clear();
        this.open = true;
    }

    /** Atomically closes the table to new reservations and clears all tracked entries. */
    public synchronized void closeAndClear() {
        this.open = false;
        clear();
    }

    /** Returns the current count of tracked (queued, running, or untaken) entries. */
    public synchronized int size() {
        return entries.size();
    }

    /**
     * Reserves a non-zero request ID for {@code owner}, or returns {@code 0L} when closed,
     * {@code owner} is invalid, the slot reached {@link #MAX_PER_SLOT}, or total entries reached
     * {@link #MAX_TOTAL}.
     */
    public synchronized long reserve(long owner) {
        int slot = slotOf(owner);
        if (!open || slot < 0 || perSlot[slot] >= MAX_PER_SLOT || entries.size() >= MAX_TOTAL) {
            return 0L;
        }
        long id = nextId;
        while (id == 0L || entries.containsKey(id)) {
            id++;
        }
        nextId = id + 1L;
        if (nextId == 0L) {
            nextId = 1L;
        }
        long deadline = saturatingDeadline(tick);
        entries.put(id, new Entry(owner, slot, deadline));
        perSlot[slot]++;
        if (deadline < nextExpiryTick) {
            nextExpiryTick = deadline;
        }
        return id;
    }

    /** Releases request {@code id} if it belongs to {@code owner}. */
    public synchronized boolean release(long owner, long id) {
        if (id == 0L || slotOf(owner) < 0) {
            return false;
        }
        Entry e = entries.get(id);
        if (e == null || e.owner != owner) {
            return false;
        }
        entries.remove(id);
        if (perSlot[e.slot] > 0) {
            perSlot[e.slot]--;
        }
        if (e.started) {
            running.remove(e);
        }
        if (entries.isEmpty()) {
            nextExpiryTick = Long.MAX_VALUE;
        }
        return true;
    }

    /**
     * Transitions an unstarted reservation to running when handed to Minecraft.
     * Returns {@code false} if the request is unknown (owner cleared, world closed, or expired),
     * already started (prevents duplicate execution), or already sealed.
     */
    public synchronized boolean start(long id) {
        if (id == 0L || !open) {
            return false;
        }
        Entry e = entries.get(id);
        if (e == null || e.started || e.sealed != null) {
            return false;
        }
        e.started = true;
        running.add(e);
        return true;
    }

    /** Records one vanilla {@code CommandResultCallback} report for a started, unsealed request. */
    public synchronized void report(long id, boolean success, int value) {
        if (id == 0L) {
            return;
        }
        Entry e = entries.get(id);
        if (e == null || !e.started || e.sealed != null) {
            return;
        }
        e.reported = true;
        if (success) {
            if (e.successes != -1) {
                e.successes++;
            }
            e.value = value;
        }
    }

    /** Immediately seals request {@code id} with a terminal non-OK status (such as invalid or vetoed). */
    public synchronized void reject(long id, int status) {
        if (id == 0L || status < STATUS_FAILED || status > STATUS_VETOED) {
            return;
        }
        Entry e = entries.get(id);
        if (e != null && e.sealed == null) {
            e.sealed = new Result(status, 0, 0);
            e.deadlineTick = saturatingDeadline(tick);
        }
    }

    /**
     * Advances the table's server-tick clock, seals every started request, and evicts entries whose
     * {@link #TTL_TICKS} deadline has elapsed. Call at the start of each server tick before mod hooks.
     */
    public synchronized void sealFinished() {
        if (tick != Long.MAX_VALUE) {
            tick++;
        }
        if (!running.isEmpty()) {
            long deadline = saturatingDeadline(tick);
            for (int i = 0, n = running.size(); i < n; i++) {
                Entry e = running.get(i);
                if (e.sealed == null) {
                    int status = e.successes != 0 ? STATUS_OK : (e.reported ? STATUS_FAILED : STATUS_NO_RESULT);
                    int val = status == STATUS_OK ? e.value : 0;
                    int cnt = status == STATUS_OK ? e.successes : 0;
                    e.sealed = new Result(status, val, cnt);
                    e.deadlineTick = deadline;
                }
            }
            running.clear();
        }
        if (entries.isEmpty()) {
            nextExpiryTick = Long.MAX_VALUE;
            return;
        }
        if (tick >= nextExpiryTick) {
            long min = Long.MAX_VALUE;
            for (Iterator<Entry> it = entries.values().iterator(); it.hasNext();) {
                Entry e = it.next();
                if (tick >= e.deadlineTick) {
                    it.remove();
                    if (perSlot[e.slot] > 0) {
                        perSlot[e.slot]--;
                    }
                } else if (e.deadlineTick < min) {
                    min = e.deadlineTick;
                }
            }
            nextExpiryTick = min;
        }
    }

    /**
     * Returns and removes the sealed result of {@code id} for {@code owner}, {@link #STATUS_PENDING}
     * if still in flight, or {@link #STATUS_MISSING} if unknown, already taken, or owned by another
     * slot or generation.
     */
    public synchronized Result take(long owner, long id) {
        if (id == 0L || slotOf(owner) < 0) {
            return MISSING;
        }
        Entry e = entries.get(id);
        if (e == null || e.owner != owner) {
            return MISSING;
        }
        if (e.sealed == null) {
            return PENDING;
        }
        Result out = e.sealed;
        entries.remove(id);
        if (perSlot[e.slot] > 0) {
            perSlot[e.slot]--;
        }
        if (e.started) {
            running.remove(e);
        }
        if (entries.isEmpty()) {
            nextExpiryTick = Long.MAX_VALUE;
        }
        return out;
    }

    /** Clears all requests (across every generation) belonging to {@code slot}. */
    public synchronized void clearSlot(int slot) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || perSlot[slot] == 0) {
            return;
        }
        for (Iterator<Entry> it = entries.values().iterator(); it.hasNext();) {
            if (it.next().slot == slot) {
                it.remove();
            }
        }
        perSlot[slot] = 0;
        if (!running.isEmpty()) {
            running.removeIf(e -> e.slot == slot);
        }
        if (entries.isEmpty()) {
            nextExpiryTick = Long.MAX_VALUE;
        }
    }

    /** Clears all tracked requests across all slots without resetting {@code nextId}. */
    public synchronized void clear() {
        if (!entries.isEmpty()) {
            entries.clear();
            Arrays.fill(perSlot, 0);
        }
        running.clear();
        nextExpiryTick = Long.MAX_VALUE;
    }

    /**
     * Handles one {@link HostCoreRuntime#CFG_HOST_SYNC_CALL} opcode in {@code 800..804}.
     *
     * <p>{@code canAccess} must be {@code true} only when a local server is active (not stopping or
     * stopped) and the caller is on the server thread. Release and clear opcodes remain allowed when
     * {@code canAccess} is {@code false} so unload, quarantine, and shutdown cleanup never stalls.
     */
    public int handleSyncCall(boolean canAccess, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case SYNC_OP_EXEC_CMD_RESERVE -> {
                if (in == null || inLen != 8 || in.length < 8 || out == null || outCap < 8 || out.length < 8) {
                    yield -1;
                }
                long id = canAccess ? reserve(PublishedSlotTable.getLe64(in, 0)) : 0L;
                PublishedSlotTable.putLe64(out, 0, id);
                yield 8;
            }
            case SYNC_OP_EXEC_CMD_RELEASE -> {
                if (in == null || inLen != 16 || in.length < 16) {
                    yield -1;
                }
                release(PublishedSlotTable.getLe64(in, 0), PublishedSlotTable.getLe64(in, 8));
                yield 0;
            }
            case SYNC_OP_EXEC_CMD_TAKE -> {
                if (in == null || inLen != 16 || in.length < 16
                    || out == null || outCap < RESULT_WIRE_BYTES || out.length < RESULT_WIRE_BYTES) {
                    yield -1;
                }
                Result r = canAccess
                    ? take(PublishedSlotTable.getLe64(in, 0), PublishedSlotTable.getLe64(in, 8))
                    : MISSING;
                PublishedSlotTable.putLe32(out, 0, r.status());
                PublishedSlotTable.putLe32(out, 4, r.value());
                PublishedSlotTable.putLe32(out, 8, r.successes());
                yield RESULT_WIRE_BYTES;
            }
            case SYNC_OP_EXEC_CMD_CLEAR_SLOT -> {
                if (in == null || inLen != 4 || in.length < 4) {
                    yield -1;
                }
                int slot = PublishedSlotTable.getLe32(in, 0);
                if (slot < 0 || slot >= MAX_MOD_SLOTS) {
                    yield -1;
                }
                clearSlot(slot);
                yield 0;
            }
            case SYNC_OP_EXEC_CMD_CLEAR_ALL -> {
                if (inLen != 0) {
                    yield -1;
                }
                clear();
                yield 0;
            }
            default -> -1;
        };
    }

    /** Package-private test helper to exercise 64-bit request ID wrap-around and 0-sentinel skipping. */
    synchronized void setNextIdForTest(long id) {
        this.nextId = id;
    }

    /** Package-private test helper to exercise unsigned 32-bit success-count saturation. */
    synchronized void setSuccessesForTest(long id, int unsignedCount) {
        Entry e = entries.get(id);
        if (e != null) {
            e.successes = unsignedCount;
        }
    }

    /** Package-private test helper returning the current number of entries in the running list. */
    synchronized int runningCountForTest() {
        return running.size();
    }

    private static long saturatingDeadline(long now) {
        return now > Long.MAX_VALUE - TTL_TICKS ? Long.MAX_VALUE : now + TTL_TICKS;
    }
}
