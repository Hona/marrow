package com.marrow.hostcore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Results of commands submitted with {@code Admin.exec_cmd_req}, kept until the owning mod takes them.
 *
 * <p>The runtime reserves an ID here, then queues a {@link HostAbi#CMD_EXEC} record with
 * {@link #CMD_EXEC_FLAG_TRACKED} on the server command ring, so tracked commands keep their FIFO order with plain
 * {@code Admin.exec_cmd} commands. Vanilla may report a command several times (once for each {@code execute as} branch),
 * later than the call that ran it (when a command is queued from inside another one), or never (a function without
 * {@code return}). Results are therefore sealed by {@link #sealFinished()} at the start of the next server tick.
 *
 * <p>Thread-safe: hooks on the client thread may reserve and take while the server thread runs commands.
 */
public final class CommandResults {
    /** Inclusive start of the reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int COMMAND_SYNC_OP_BASE = 800;
    /** Inclusive end of the reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int COMMAND_SYNC_OP_END = 899;
    /** Reserve a request: {@code owner:u64} to {@code id:u64} ({@code 0} when full or without a server). */
    public static final int SYNC_OP_EXEC_CMD_RESERVE = 800;
    /** Give back a request whose command could not be queued: {@code owner:u64, id:u64}. */
    public static final int SYNC_OP_EXEC_CMD_RELEASE = 801;
    /** Take a result: {@code owner:u64, id:u64} to {@code status:u8, pad:u8[3], value:i32, successes:u32}. */
    public static final int SYNC_OP_EXEC_CMD_TAKE = 802;

    /** {@link HostAbi#CMD_EXEC} flag: an {@code id:u64} request ID precedes the command text. */
    public static final int CMD_EXEC_FLAG_TRACKED = 1;
    /** Byte length of the request ID in front of a tracked command. */
    public static final int TRACKED_ID_BYTES = 8;
    /** Byte length of one {@link #SYNC_OP_EXEC_CMD_TAKE} response. */
    public static final int RESULT_WIRE_BYTES = 12;
    /** Maximum queued, running, and untaken requests per mod. */
    public static final int MAX_PER_OWNER = 256;

    public static final int STATUS_MISSING = 0;
    public static final int STATUS_PENDING = 1;
    public static final int STATUS_OK = 2;
    public static final int STATUS_FAILED = 3;
    public static final int STATUS_NO_RESULT = 4;
    public static final int STATUS_INVALID = 5;
    public static final int STATUS_VETOED = 6;

    /** One taken result, or {@link #STATUS_MISSING} / {@link #STATUS_PENDING}. */
    public record Result(int status, int value, int successes) {}

    private static final Result MISSING = new Result(STATUS_MISSING, 0, 0);
    private static final Result PENDING = new Result(STATUS_PENDING, 0, 0);

    private static final class Entry {
        final long owner;
        boolean started;
        boolean reported;
        int value;
        int successes;
        Result sealed;

        Entry(long owner) {
            this.owner = owner;
        }
    }

    private final Map<Long, Entry> entries = new HashMap<>();
    private final Map<Long, Integer> perOwner = new HashMap<>();
    private final List<Entry> running = new ArrayList<>();
    private long nextId = 1L;

    /** Returns {@code true} when {@code op} belongs to this class. */
    public static boolean isCommandSyncOp(int op) {
        return op >= SYNC_OP_EXEC_CMD_RESERVE && op <= SYNC_OP_EXEC_CMD_TAKE;
    }

    /** Reserves a request for {@code owner}, or returns {@code 0} when it already has {@link #MAX_PER_OWNER}. */
    public synchronized long reserve(long owner) {
        if (owner == 0L || perOwner.getOrDefault(owner, 0) >= MAX_PER_OWNER) {
            return 0L;
        }
        long id = nextId++;
        entries.put(id, new Entry(owner));
        perOwner.merge(owner, 1, Integer::sum);
        return id;
    }

    /** Forgets request {@code id} of {@code owner}. */
    public synchronized boolean release(long owner, long id) {
        Entry e = entries.get(id);
        if (e == null || e.owner != owner) {
            return false;
        }
        entries.remove(id);
        perOwner.computeIfPresent(owner, (k, n) -> n > 1 ? n - 1 : null);
        return true;
    }

    /** Marks request {@code id} as handed to Minecraft. Returns {@code false} when nobody waits for it anymore. */
    public synchronized boolean start(long id) {
        Entry e = entries.get(id);
        if (e == null) {
            return false;
        }
        if (!e.started) {
            e.started = true;
            running.add(e);
        }
        return true;
    }

    /** Records one vanilla {@code CommandResultCallback} report for request {@code id}. */
    public synchronized void report(long id, boolean success, int value) {
        Entry e = entries.get(id);
        if (e == null || e.sealed != null) {
            return;
        }
        e.reported = true;
        if (success) {
            e.successes++;
            e.value = value;
        }
    }

    /** Ends request {@code id} with {@link #STATUS_INVALID} or {@link #STATUS_VETOED}, for a command that never ran. */
    public synchronized void reject(long id, int status) {
        Entry e = entries.get(id);
        if (e != null && e.sealed == null) {
            e.sealed = new Result(status, 0, 0);
        }
    }

    /** Seals every started request. Call at the start of a server tick, when no command can still be running. */
    public synchronized void sealFinished() {
        for (Entry e : running) {
            if (e.sealed == null) {
                int status = e.successes > 0 ? STATUS_OK : e.reported ? STATUS_FAILED : STATUS_NO_RESULT;
                e.sealed = new Result(status, e.value, e.successes);
            }
        }
        running.clear();
    }

    /** Returns the result of request {@code id} and frees it, unless it is missing or still pending. */
    public synchronized Result take(long owner, long id) {
        Entry e = entries.get(id);
        if (e == null || e.owner != owner) {
            return MISSING;
        }
        if (e.sealed == null) {
            return PENDING;
        }
        release(owner, id);
        return e.sealed;
    }

    /** Forgets all requests of an unloaded mod. Commands that are still queued run without being tracked. */
    public synchronized void clearOwner(long owner) {
        if (perOwner.remove(owner) == null) {
            return;
        }
        for (Iterator<Entry> it = entries.values().iterator(); it.hasNext();) {
            if (it.next().owner == owner) {
                it.remove();
            }
        }
    }

    /** Forgets all requests, for example when the world closes. IDs are never reused. */
    public synchronized void clear() {
        entries.clear();
        perOwner.clear();
        running.clear();
    }

    /** Handles one {@link HostCoreRuntime#CFG_HOST_SYNC_CALL} opcode of this class. */
    public int handleSyncCall(boolean hasServer, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (op == SYNC_OP_EXEC_CMD_RESERVE) {
            if (inLen != 8 || outCap < 8) {
                return -1;
            }
            PublishedSlotTable.putLe64(out, 0, hasServer ? reserve(PublishedSlotTable.getLe64(in, 0)) : 0L);
            return 8;
        }
        if (inLen != 16) {
            return -1;
        }
        long owner = PublishedSlotTable.getLe64(in, 0);
        long id = PublishedSlotTable.getLe64(in, 8);
        if (op == SYNC_OP_EXEC_CMD_RELEASE) {
            release(owner, id);
            return 0;
        }
        if (op != SYNC_OP_EXEC_CMD_TAKE || outCap < RESULT_WIRE_BYTES) {
            return -1;
        }
        Result r = take(owner, id);
        PublishedSlotTable.putLe32(out, 0, r.status());
        PublishedSlotTable.putLe32(out, 4, r.value());
        PublishedSlotTable.putLe32(out, 8, r.successes());
        return RESULT_WIRE_BYTES;
    }
}
