package com.marrow.hostcore;

/** Unit tests for {@link CommandResults}: isolation per mod, bounds, sealing, and cleanup. */
public final class CommandResultsTest {
    private static int checks;

    private CommandResultsTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[CommandResultsTest] " + msg);
        }
    }

    private static void checkResult(CommandResults.Result r, int status, int value, int successes, String msg) {
        check(r.equals(new CommandResults.Result(status, value, successes)), msg + ": got " + r);
    }

    public static void main(String[] args) {
        final long a = 0xA1L;
        final long b = 0xB2L;
        CommandResults t = new CommandResults();

        // A result stays pending until the tick after the command, and can be taken once, by its own mod only.
        long id = t.reserve(a);
        check(id != 0L, "reserve returns an ID");
        t.sealFinished();
        checkResult(t.take(a, id), CommandResults.STATUS_PENDING, 0, 0, "queued command is pending");
        check(t.start(id), "start known request");
        t.report(id, true, 7);
        checkResult(t.take(a, id), CommandResults.STATUS_PENDING, 0, 0, "running command is pending");
        t.sealFinished();
        checkResult(t.take(b, id), CommandResults.STATUS_MISSING, 0, 0, "other mod cannot take");
        checkResult(t.take(a, id), CommandResults.STATUS_OK, 7, 1, "owner takes");
        checkResult(t.take(a, id), CommandResults.STATUS_MISSING, 0, 0, "taken once");

        // Several reports: the last success wins and a late report after sealing is ignored.
        long multi = t.reserve(a);
        t.start(multi);
        t.report(multi, true, 3);
        t.report(multi, true, 5);
        t.report(multi, false, 0);
        long failed = t.reserve(a);
        t.start(failed);
        t.report(failed, false, 0);
        long silent = t.reserve(a);
        t.start(silent);
        long invalid = t.reserve(a);
        t.start(invalid);
        t.reject(invalid, CommandResults.STATUS_INVALID);
        t.sealFinished();
        t.report(multi, true, 99);
        checkResult(t.take(a, multi), CommandResults.STATUS_OK, 5, 2, "several branches");
        checkResult(t.take(a, failed), CommandResults.STATUS_FAILED, 0, 0, "failed");
        checkResult(t.take(a, silent), CommandResults.STATUS_NO_RESULT, 0, 0, "no report");
        checkResult(t.take(a, invalid), CommandResults.STATUS_INVALID, 0, 0, "rejected");

        // The bound counts untaken results, is per mod, and frees up when one is taken.
        long first = 0L;
        for (int i = 0; i < CommandResults.MAX_PER_OWNER; i++) {
            long n = t.reserve(a);
            check(n > invalid, "IDs increase");
            first = first == 0L ? n : first;
            t.start(n);
        }
        check(t.reserve(a) == 0L, "full mod gets 0");
        long other = t.reserve(b);
        check(other != 0L, "other mod is not affected");
        t.sealFinished();
        check(t.reserve(a) == 0L, "untaken results still count");
        checkResult(t.take(a, first), CommandResults.STATUS_NO_RESULT, 0, 0, "take one");
        check(t.reserve(a) != 0L, "room after a take");
        check(!t.release(a, other), "release checks the owner");
        check(t.release(b, other), "release");

        // An unloaded mod loses its requests, others keep theirs. A queued command is then no longer tracked.
        long keep = t.reserve(b);
        t.clearOwner(a);
        checkResult(t.take(a, first + 1), CommandResults.STATUS_MISSING, 0, 0, "cleared");
        check(!t.start(first + 1), "cleared request is not tracked");
        checkResult(t.take(b, keep), CommandResults.STATUS_PENDING, 0, 0, "kept");
        check(t.reserve(a) > keep, "cleared mod starts again");
        t.clear();
        checkResult(t.take(b, keep), CommandResults.STATUS_MISSING, 0, 0, "world close");
        check(t.reserve(b) > keep, "IDs are not reused after a world close");
        check(t.reserve(0L) == 0L, "owner is required");

        // Sync calls.
        byte[] in = new byte[16];
        byte[] out = new byte[12];
        PublishedSlotTable.putLe64(in, 0, a);
        check(t.handleSyncCall(false, CommandResults.SYNC_OP_EXEC_CMD_RESERVE, in, 8, out, 12) == 8
            && PublishedSlotTable.getLe64(out, 0) == 0L, "no server: 0");
        check(t.handleSyncCall(true, CommandResults.SYNC_OP_EXEC_CMD_RESERVE, in, 8, out, 12) == 8, "reserve call");
        long sid = PublishedSlotTable.getLe64(out, 0);
        PublishedSlotTable.putLe64(in, 8, sid);
        t.start(sid);
        t.report(sid, true, -4);
        t.sealFinished();
        check(t.handleSyncCall(true, CommandResults.SYNC_OP_EXEC_CMD_TAKE, in, 16, out, 12) == 12
            && out[0] == CommandResults.STATUS_OK && PublishedSlotTable.getLe32(out, 4) == -4
            && PublishedSlotTable.getLe32(out, 8) == 1, "take call");
        check(t.handleSyncCall(true, CommandResults.SYNC_OP_EXEC_CMD_TAKE, in, 15, out, 12) == -1, "short request");
        check(t.handleSyncCall(true, CommandResults.SYNC_OP_EXEC_CMD_TAKE, in, 16, out, 11) == -1, "short response");
        check(t.handleSyncCall(true, CommandResults.SYNC_OP_EXEC_CMD_RELEASE, in, 16, out, 0) == 0, "release call");

        System.out.println("[CommandResultsTest] PASS (" + checks + " checks)");
    }
}
