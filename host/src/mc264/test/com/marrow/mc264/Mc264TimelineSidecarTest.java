package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PortMirrorContainer;
import com.marrow.hostcore.WorldEventGate;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Unit and direct-typed Minecraft {@code 26.4.1} tests for {@link Mc264TimelineSidecar}.
 *
 * <p>Core state-machine tests (zero-tax polling, {@code Q28} parsing and singleplayer gating,
 * {@code 25 ms} slice pumping, bounded {@code flush_step} with {@code -5} retry-then-yield and
 * non-retryable error abort, {@code 16,384}-entry block delta ring overflow fail-closed, CoW
 * sharing/refcounting/budget overflow, {@code packEpoch} reset, and {@code onWorldLoad}
 * prompt/auto/off/headless handling) always execute, including on the compile-only 18-JAR
 * {@code MARROW_MC264_CP}. The {@link Bootstrap}-backed {@link ItemStack} / {@link BlockState}
 * sub-suite runs when {@code MARROW_MC264_RUNTIME_CP} is supplied and skips cleanly otherwise.
 */
public final class Mc264TimelineSidecarTest {

    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private Mc264TimelineSidecarTest() {}

    public static void main(String[] args) {
        int passed = 0;
        testRewindBlockFlags(); passed++;
        testZeroTaxPollingAndPostCloseWindow(); passed++;
        testActionAndStatusJsonParsing(); passed++;
        testWorldLoadAndSaveLifecycle(); passed++;
        testSlicePumpAndCancel(); passed++;
        testFlushStepBoundedAndYieldOnRingFull(); passed++;
        testFlushStepNonRetryableAndBusy(); passed++;
        testTickActionDispatchAndSingleplayerGate(); passed++;
        testSnapshotRingEvictionAndPackEpochClear(); passed++;
        testBlockDeltaOverflowFailsClosed(); passed++;
        testContainerCowSharingRefcountAndOverflow(); passed++;
        testItemEntityOverflowAndCloseModScreen(); passed++;
        testOpenToLanClearsSnapshotsKeepsFlushPending(); passed++;
        testCatchupModePropReappliedAfterPackSwap(); passed++;

        if (hasBootstrapRuntimeDeps()) {
            BootstrapSuite.run();
            passed += 6;
            System.out.println("Mc264TimelineSidecarTest: ALL PASSED (" + passed + "/" + passed + ", incl. Bootstrap)");
        } else {
            System.out.println(
                "Mc264TimelineSidecarTest: PASSED (" + passed + "/" + passed
                    + "); Bootstrap sub-suite SKIPPED (compile-only MARROW_MC264_CP)"
            );
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264TimelineSidecarTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static void testRewindBlockFlags() {
        int f = Mc264TimelineSidecar.REWIND_BLOCK_FLAGS;
        check((f & Block.UPDATE_CLIENTS) != 0, "REWIND_BLOCK_FLAGS must include UPDATE_CLIENTS");
        check((f & Block.UPDATE_NEIGHBORS) == 0, "REWIND_BLOCK_FLAGS must omit UPDATE_NEIGHBORS");
        check((f & Block.UPDATE_SKIP_ON_PLACE) != 0, "REWIND_BLOCK_FLAGS must include UPDATE_SKIP_ON_PLACE");
        check((f & Block.UPDATE_SUPPRESS_DROPS) != 0, "REWIND_BLOCK_FLAGS must include UPDATE_SUPPRESS_DROPS");
        check((f & Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS) != 0,
            "REWIND_BLOCK_FLAGS must include UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS");
        check((f & Block.UPDATE_MOVE_BY_PISTON) == 0, "REWIND_BLOCK_FLAGS must omit UPDATE_MOVE_BY_PISTON");
        check("00000000deadbeef".equals(Mc264TimelineSidecar.formatPackHash(0xDEADBEEFL)), "formatPackHash");
        check(!Mc264TimelineSidecar.isSingleplayerAllowed(null), "null server must be denied");
    }

    private static void testZeroTaxPollingAndPostCloseWindow() {
        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
        check(!sc.shouldPollActions(false, false), "bare 0-mod closed must not poll");
        check(sc.shouldPollActions(true, false), "server-tick mods should poll");
        check(!sc.shouldPollActions(false, false), "still 0-tax when no mods and closed");

        // Opening 0xFF02 arms a short post-close drain window so Skip/Snapshot before close is claimed.
        check(sc.shouldPollActions(false, true), "open 0xFF02 must poll");
        for (int i = 0; i < 4; i++) {
            check(sc.shouldPollActions(false, false), "post-close tick " + i + " must poll");
        }
        check(!sc.shouldPollActions(false, false), "must return to 0-tax after post-close window");

        // Active job / flushPending / snapshot keeps polling alive.
        sc.notifyFlushPending();
        check(sc.shouldPollActions(false, false), "flushPending must poll");
        sc.clear();
        check(!sc.shouldPollActions(false, false), "clear resets polling");
    }

    private static void testActionAndStatusJsonParsing() {
        Mc264TimelineSidecar.TimelineAction a = Mc264TimelineSidecar.parseActionJson(
            "{\"op\":\"snapshot\",\"label\":\"  before \\\"reactor\\\"\\u0007 \"}".getBytes(StandardCharsets.UTF_8)
        );
        check(a != null && "snapshot".equals(a.op()), "snapshot op");
        check("before \"reactor\"".equals(a.label()), "sanitized label: " + a.label());

        Mc264TimelineSidecar.TimelineAction ff = Mc264TimelineSidecar.parseActionJson(
            "{\"op\":\"catchup_start\",\"ticks\":72000,\"max_ms\":5000,\"exact\":true}".getBytes(StandardCharsets.UTF_8)
        );
        check(ff != null && "catchup_start".equals(ff.op()) && ff.ticks() == 72000L
            && ff.maxMs() == 5000L && ff.exact(), "catchup_start parsed");

        // Malformed / negative / wrong-type payloads rejected cleanly.
        check(Mc264TimelineSidecar.parseActionJson(null) == null, "null rejected");
        check(Mc264TimelineSidecar.parseActionJson(new byte[0]) == null, "empty rejected");
        check(Mc264TimelineSidecar.parseActionJson("[]".getBytes(StandardCharsets.UTF_8)) == null, "array rejected");
        check(Mc264TimelineSidecar.parseActionJson("{}".getBytes(StandardCharsets.UTF_8)) == null, "missing op");
        check(Mc264TimelineSidecar.parseActionJson("{\"op\":\"rewind\",\"id\":-1}".getBytes(StandardCharsets.UTF_8)) == null,
            "negative id rejected");
        check(Mc264TimelineSidecar.parseActionJson("{\"op\":\"ff\",\"exact\":\"yes\"}".getBytes(StandardCharsets.UTF_8)) == null,
            "string exact rejected");
        check(Mc264TimelineSidecar.parseActionJson("{bad".getBytes(StandardCharsets.UTF_8)) == null, "bad json");

        // UTF-8 byte clamping for sanitizeLabel (never splits a multi-byte codepoint).
        StringBuilder longLbl = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            longLbl.append('\u00E9'); // 2 UTF-8 bytes each
        }
        String clamped = Mc264TimelineSidecar.sanitizeLabel(longLbl.toString());
        check(clamped.getBytes(StandardCharsets.UTF_8).length == 256, "label clamped to 256 UTF-8 bytes");

        Mc264TimelineSidecar.TimelineStatus st = Mc264TimelineSidecar.parseTimelineStatus(
            ("{\"snapshots\":[{\"id\":2},{\"id\":5}],\"pending_flush_cmds\":3,"
                + "\"active_job\":{\"ticks_run\":10},"
                + "\"pending_catchup\":{\"ticks\":18000,\"mode\":\"prompt\",\"pack_hash_changed\":false}}")
                .getBytes(StandardCharsets.UTF_8)
        );
        check(st != null && st.snapshotIds().equals(Set.of(2L, 5L)), "snapshot ids");
        check(st.pendingTicks() == 18000L && "prompt".equals(st.pendingMode()) && !st.pendingPackHashChanged(),
            "pending catchup");
        check(st.hasActiveJob() && st.pendingFlushCmds() == 3L, "active job and flush count");
    }

    private static void testWorldLoadAndSaveLifecycle() {
        FakeOps ops = new FakeOps();
        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();

        // Prompt mode on singleplayer load with explicit -Dmarrow.catchup.mode=prompt.
        ops.worldTimeRc = 1;
        ops.timelineJson = "{\"snapshots\":[],\"pending_catchup\":{\"ticks\":18000,\"mode\":\"prompt\",\"pack_hash_changed\":false}}";
        Mc264TimelineSidecar.WorldLoadOutcome out = sc.onWorldLoadWith(
            ops, 1_766_620_800_000L, false, false, true, "deadbeef00112233", "prompt"
        );
        check(out == Mc264TimelineSidecar.WorldLoadOutcome.PROMPT_OPENED, "expected PROMPT_OPENED");
        check(ops.configs.contains("marrow.catchup.mode=prompt"), "forwarded catchup mode prop");
        check(ops.controls.contains("marrow.ctl.sim.world_time_ms:load=1766620800000;dedicated=0;headless=1;pack_hash=deadbeef00112233"),
            "world_time_ms payload: " + ops.controls);
        check(ops.controls.contains("marrow.ctl.ui.open_builtin:0xFF02"), "opened 0xFF02");

        // Published LAN or dedicated server never opens prompt even if native returned 1.
        ops.controls.clear();
        check(sc.onWorldLoadWith(ops, 100L, false, true, false, "00", null) == Mc264TimelineSidecar.WorldLoadOutcome.NONE,
            "published must not prompt");
        check(sc.onWorldLoadWith(ops, 100L, true, false, false, "00", null) == Mc264TimelineSidecar.WorldLoadOutcome.NONE,
            "dedicated must not prompt");
        check(ops.controls.stream().noneMatch(s -> s.startsWith("marrow.ctl.ui.open_builtin:")),
            "no open_builtin for LAN/dedicated");

        // Auto mode starts catch-up job immediately.
        ops.controls.clear();
        ops.timelineJson = "{\"snapshots\":[],\"pending_catchup\":{\"ticks\":2400,\"mode\":\"auto\",\"pack_hash_changed\":false}}";
        check(sc.onWorldLoadWith(ops, 200L, false, false, false, "not-hex!", null)
            == Mc264TimelineSidecar.WorldLoadOutcome.AUTO_STARTED, "expected AUTO_STARTED");
        check(sc.isJobActive(), "jobActive after auto start");
        check(ops.controls.stream().anyMatch(s -> s.contains("pack_hash=0000000000000000")),
            "invalid pack_hash sanitized");

        // Save skipped on dedicated, emitted on singleplayer.
        ops.controls.clear();
        sc.onServerSaveWith(ops, 500L, true, "abcd");
        check(ops.controls.isEmpty(), "dedicated save skipped");
        sc.onServerSaveWith(ops, 500L, false, "abcd");
        check(ops.controls.contains("marrow.ctl.sim.world_time_ms:save=500;dedicated=0;pack_hash=abcd"),
            "singleplayer save emitted");
    }

    private static void testSlicePumpAndCancel() {
        FakeOps ops = new FakeOps();
        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
        check(sc.startFastForwardWith(ops, 999_999L, 0L, 25, true, "ff") == 0, "start ff");
        check(sc.isJobActive(), "jobActive true");
        check(ops.controls.getLast().contains("\"ticks\":576000"), "clamped to MAX_TICKS");
        check(sc.startFastForwardWith(ops, 100L, 0L, 25, false, "ff") == -1, "busy while active");

        ops.stepRcs.add(1);
        ops.stepRcs.add(0);
        check(sc.pumpSlice(ops) == 1 && sc.isJobActive() && !sc.isFlushPending(), "slice 1 running");
        check(sc.pumpSlice(ops) == 0 && !sc.isJobActive() && sc.isFlushPending(), "slice 2 done -> flushPending");
        ops.flushRcs.add(0);
        sc.pumpFlush(ops);
        check(!sc.isFlushPending(), "flush drained");

        // Cancel transitions active job -> flushPending.
        check(sc.startFastForwardWith(ops, 1000L, 5000L, 25, false, "catchup") == 0, "start catchup");
        sc.cancelFastForwardWith(ops);
        check(!sc.isJobActive() && sc.isFlushPending(), "cancel sets flushPending");

        // Mod trap (-7) stops job, warns, and still schedules flush of prior ticks.
        sc.clear();
        ops.warnings.clear();
        check(sc.startFastForwardWith(ops, 1000L, 5000L, 25, false, "ff") == 0, "start ff 2");
        ops.stepRcs.add(Mc264TimelineSidecar.SIM_ERR_MOD_TRAP);
        check(sc.pumpSlice(ops) == -7 && !sc.isJobActive() && sc.isFlushPending(), "trap -> flushPending");
        check(ops.warnings.stream().anyMatch(w -> w.startsWith("TIMELINE_MOD_TRAP:")), "trap warned");
    }

    private static void testFlushStepBoundedAndYieldOnRingFull() {
        FakeOps ops = new FakeOps();
        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();

        // 1. -5 retries once after drainServerCommands(), then yields if still -5 (never spins!).
        sc.notifyFlushPending();
        ops.flushRcs.add(12);
        ops.flushRcs.add(-5);
        ops.flushRcs.add(-5);
        ops.flushRcs.add(99); // must NOT be consumed on this tick
        int pushed = sc.pumpFlush(ops);
        check(pushed == 12, "pushed 12 before yielding, got " + pushed);
        check(ops.drainCount == 2, "expected 2 drains (after +12 and first -5), got " + ops.drainCount);
        check(sc.isFlushPending(), "must stay flushPending after yielding on -5");
        check(ops.flushRcs.size() == 1, "must not spin past second -5");

        // 2. Next tick: 99 pushed, then -5, retry succeeds with 4, then 0 completes.
        ops.drainCount = 0;
        ops.flushRcs.add(-5);
        ops.flushRcs.add(4);
        ops.flushRcs.add(0);
        int pushed2 = sc.pumpFlush(ops);
        check(pushed2 == 103, "expected 103, got " + pushed2);
        check(!sc.isFlushPending(), "flush complete after 0");
        check(ops.drainCount == 3, "expected 3 drains, got " + ops.drainCount);

        // 3. Hard bound of MAX_FLUSH_ITERS_PER_TICK (64) per tick.
        ops.drainCount = 0;
        sc.notifyFlushPending();
        for (int i = 0; i < 100; i++) {
            ops.flushRcs.add(1);
        }
        int pushed3 = sc.pumpFlush(ops);
        check(pushed3 == Mc264TimelineSidecar.MAX_FLUSH_ITERS_PER_TICK, "bounded to 64 iters, got " + pushed3);
        check(ops.drainCount == Mc264TimelineSidecar.MAX_FLUSH_ITERS_PER_TICK, "drained each batch");
        check(sc.isFlushPending(), "remains pending when capped at 64");
    }

    private static void testFlushStepNonRetryableAndBusy() {
        for (int errRc : new int[] {
            Mc264TimelineSidecar.SIM_FLUSH_ERR_NO_RING,
            Mc264TimelineSidecar.SIM_ERR_TOO_LARGE,
            -2
        }) {
            FakeOps ops = new FakeOps();
            Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
            sc.notifyFlushPending();
            ops.flushRcs.add(errRc);
            check(sc.pumpFlush(ops) == 0, "0 pushed on rc=" + errRc);
            check(!sc.isFlushPending(), "non-retryable rc=" + errRc + " clears flushPending");
            check(ops.warnings.stream().anyMatch(w -> w.startsWith("TIMELINE_FLUSH_FAILED:")), "warned on " + errRc);
        }

        // -1 with NO active job is non-retryable (must never stall HOOK_SERVER_TICK forever).
        FakeOps opsIdle = new FakeOps();
        Mc264TimelineSidecar scIdle = new Mc264TimelineSidecar();
        scIdle.notifyFlushPending();
        opsIdle.flushRcs.add(-1);
        check(scIdle.pumpFlush(opsIdle) == 0, "0 pushed on -1 when idle");
        check(!scIdle.isFlushPending(), "-1 without active job clears flushPending");
        check(opsIdle.warnings.stream().anyMatch(w -> w.startsWith("TIMELINE_FLUSH_FAILED:")),
            "-1 without active job emits TIMELINE_FLUSH_FAILED");

        // -1 while a tracked job IS active yields cleanly without clearing flushPending.
        FakeOps opsBusy = new FakeOps();
        Mc264TimelineSidecar scBusy = new Mc264TimelineSidecar();
        scBusy.notifyExternalJobStarted();
        scBusy.notifyFlushPending();
        opsBusy.flushRcs.add(-1);
        check(scBusy.pumpFlush(opsBusy) == 0 && scBusy.isFlushPending() && opsBusy.warnings.isEmpty(),
            "-1 yields cleanly while jobActive");
    }

    private static void testTickActionDispatchAndSingleplayerGate() {
        FakeOps ops = new FakeOps();
        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();

        // Denied when not singleplayer (dedicated / published LAN).
        ops.actions.add("{\"op\":\"snapshot\",\"label\":\"nope\"}");
        ops.actions.add("{\"op\":\"ff\",\"ticks\":100}");
        sc.tickWith(null, ops, null, false, 1000L);
        check(sc.snapshotCount() == 0 && !sc.isJobActive(), "denied actions must not execute");
        check(ops.warnings.stream().filter(w -> w.startsWith("TIMELINE_DENIED:")).count() == 2L, "2 denied warnings");

        // Allowed in singleplayer: snapshot, forecast, ff (1 slice + flush), skip.
        ops.warnings.clear();
        ops.nextSnapId = 1;
        ops.timelineJson = "{\"snapshots\":[{\"id\":1}]}";
        ops.actions.add("{\"op\":\"snapshot\",\"label\":\"s1\"}");
        ops.actions.add("{\"op\":\"forecast\",\"ticks\":1200,\"max_ms\":500,\"exact\":false}");
        ops.actions.add("{\"op\":\"ff\",\"ticks\":600,\"max_ms\":5000,\"exact\":true}");
        ops.actions.add("{\"op\":\"catchup_skip\"}");
        ops.stepRcs.add(0);
        ops.flushRcs.add(5);
        ops.flushRcs.add(0);
        sc.tickWith(null, ops, null, true, 2000L);
        check(sc.snapshotCount() == 1, "snapshot #1 registered");
        check(!sc.isJobActive() && !sc.isFlushPending(), "ff finished and flushed");
        check(ops.controls.contains("marrow.ctl.sim.skip_catchup:2000"), "skip_catchup sent");

        // Publishing to LAN mid-job cancels the running job.
        ops.actions.add("{\"op\":\"ff\",\"ticks\":5000}");
        ops.stepRcs.add(1);
        sc.tickWith(null, ops, null, true, 3000L);
        check(sc.isJobActive(), "job running");
        ops.flushRcs.add(0);
        sc.tickWith(null, ops, null, false, 3050L);
        check(!sc.isJobActive(), "job cancelled on LAN publish");
    }

    private static void testSnapshotRingEvictionAndPackEpochClear() {
        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
        for (long i = 1; i <= 40; i++) {
            sc.registerSidecarSnapshot(i, Map.of());
        }
        check(sc.snapshotCount() == Mc264TimelineSidecar.MAX_SNAPSHOTS, "capped at 32");
        FakeOps ops = new FakeOps();
        check(sc.rewindToSnapshotWith(null, ops, null, 1L, true).status()
            == Mc264TimelineSidecar.RewindStatus.NOT_FOUND, "oldest evicted");
        check(sc.rewindToSnapshotWith(null, ops, null, 9L, true).status()
            == Mc264TimelineSidecar.RewindStatus.OK, "id 9 retained");

        // Native eviction sync (e.g. 64 MiB cap evicted older snapshots).
        sc.retainOnlySnapshots(Set.of(39L, 40L));
        check(sc.snapshotCount() == 2 && sc.hasSnapshots(), "synced to native live IDs");

        // packEpoch change clears everything.
        check(!sc.syncPackEpoch(1L), "initial epoch");
        check(!sc.syncPackEpoch(1L), "same epoch");
        check(sc.syncPackEpoch(2L), "epoch changed");
        check(sc.snapshotCount() == 0 && !sc.hasSnapshots(), "cleared on packEpoch change");
    }

    private static void testBlockDeltaOverflowFailsClosed() {
        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
        FakeOps ops = new FakeOps();
        sc.registerSidecarSnapshot(1L, Map.of());
        for (int i = 0; i < 100; i++) {
            sc.appendBlockDelta(0, WorldEventGate.packBlockPos(i, 64, 0), null, null);
        }
        sc.registerSidecarSnapshot(2L, Map.of());
        for (int i = 100; i < Mc264TimelineSidecar.MAX_BLOCK_DELTAS; i++) {
            sc.appendBlockDelta(0, WorldEventGate.packBlockPos(i, 64, 0), null, null);
        }
        check(!sc.isBlockDeltaOverflow(1L), "exact 16,384 must not overflow");
        check(!sc.isBlockDeltaOverflow(2L), "snap 2 ok");

        // 16,385th entry evicts seq 0 -> marks snap 1 overflowed, leaves snap 2 (blockSeq=100) intact!
        sc.appendBlockDelta(0, WorldEventGate.packBlockPos(0, 65, 0), null, null);
        check(sc.blockDeltaCount() == Mc264TimelineSidecar.MAX_BLOCK_DELTAS, "ring bounded at 16,384");
        check(sc.isBlockDeltaOverflow(1L), "snap 1 marked overflowed");
        check(!sc.isBlockDeltaOverflow(2L), "snap 2 still valid");

        // Rewind to snap 1 fails closed WITHOUT invoking marrow.ctl.sim.restore!
        Mc264TimelineSidecar.RewindResult r1 = sc.rewindToSnapshotWith(null, ops, null, 1L, true);
        check(r1.status() == Mc264TimelineSidecar.RewindStatus.BLOCK_DELTA_OVERFLOW, "fail closed on overflow");
        check(ops.controls.stream().noneMatch(s -> s.startsWith("marrow.ctl.sim.restore:")),
            "must NOT call native restore on overflow");

        // Rewind to snap 2 succeeds!
        Mc264TimelineSidecar.RewindResult r2 = sc.rewindToSnapshotWith(null, ops, null, 2L, true);
        check(r2.status() == Mc264TimelineSidecar.RewindStatus.OK, "snap 2 rewind ok");
    }

    private static void testContainerCowSharingRefcountAndOverflow() {
        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
        sc.registerSidecarSnapshot(1L, Map.of());
        sc.registerSidecarSnapshot(2L, Map.of());
        PortMirrorContainer.SyncTracker.BlockKey k = new PortMirrorContainer.SyncTracker.BlockKey(0, 42L);
        ItemStack[] copy27 = new ItemStack[27];
        check(sc.attachContainerCopy(k, copy27), "attached shared CoW copy");
        check(sc.totalCowSlots() == 27, "shared copy counted once, got " + sc.totalCowSlots());
        check(sc.containerSnapshotForTest(1L, 0, 42L) == sc.containerSnapshotForTest(2L, 0, 42L),
            "both snapshots share same ContainerSnapshot");
        check(sc.containerSnapshotForTest(1L, 0, 42L).refCount == 2, "refCount == 2");

        // Evicting snap 1 keeps the shared copy alive for snap 2.
        sc.retainOnlySnapshots(Set.of(2L));
        check(sc.totalCowSlots() == 27, "still 27 while snap 2 holds ref");
        check(sc.containerSnapshotForTest(2L, 0, 42L).refCount == 1, "refCount == 1");

        // Exceeding MAX_COW_TOTAL_SLOTS marks snapshot overflowed and fails rewind closed.
        PortMirrorContainer.SyncTracker.BlockKey kBig = new PortMirrorContainer.SyncTracker.BlockKey(0, 99L);
        check(!sc.attachContainerCopy(kBig, new ItemStack[Mc264TimelineSidecar.MAX_COW_TOTAL_SLOTS]),
            "over-budget copy rejected");
        check(sc.isContainerCowOverflow(2L), "snap 2 marked containerCowOverflow");
        FakeOps ops = new FakeOps();
        check(sc.rewindToSnapshotWith(null, ops, null, 2L, true).status()
            == Mc264TimelineSidecar.RewindStatus.CONTAINER_COW_OVERFLOW, "rewind fails closed on CoW overflow");
        check(ops.controls.isEmpty(), "native restore not called");

        // Evicting snap 2 frees all accounted slots.
        sc.retainOnlySnapshots(Set.of());
        check(sc.totalCowSlots() == 0 && !sc.hasSnapshots(), "all CoW slots released");
    }

    private static void testOpenToLanClearsSnapshotsKeepsFlushPending() {
        FakeOps ops = new FakeOps();
        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
        sc.registerSidecarSnapshot(1L, Map.of());
        sc.appendBlockDelta(0, WorldEventGate.packBlockPos(1, 64, 1), null, null);
        sc.attachContainerCopy(new PortMirrorContainer.SyncTracker.BlockKey(0, 7L), new ItemStack[27]);
        check(sc.startFastForwardWith(ops, 5000L, 5000L, 25, false, "ff") == 0, "start ff");
        check(sc.hasSnapshots() && sc.blockDeltaCount() == 1 && sc.totalCowSlots() == 27, "seeded");

        // Publish to LAN while job is active and flush_step returns -5 twice (still draining).
        ops.flushRcs.add(-5);
        ops.flushRcs.add(-5);
        sc.tickWith(null, ops, null, false, 4000L);
        check(!sc.isJobActive(), "job cancelled on LAN publish");
        check(!sc.hasSnapshots() && sc.snapshotCount() == 0, "snapshots cleared on LAN publish");
        check(sc.blockDeltaCount() == 0 && sc.totalCowSlots() == 0, "deltas and CoW cleared on LAN publish");
        check(sc.isFlushPending(), "flushPending kept so cancelled job finishes draining");

        // Next tick finishes draining.
        ops.flushRcs.add(3);
        ops.flushRcs.add(0);
        sc.tickWith(null, ops, null, false, 4050L);
        check(!sc.isFlushPending(), "flush completed after LAN publish");
    }

    private static void testCatchupModePropReappliedAfterPackSwap() {
        FakeOps ops = new FakeOps();
        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
        sc.syncPackEpoch(1L);
        ops.worldTimeRc = 0;
        sc.onWorldLoadWith(ops, 1000L, false, false, true, "00", "prompt");
        check(ops.configs.size() == 1 && "marrow.catchup.mode=prompt".equals(ops.configs.getFirst()),
            "applied on first load");

        // Same packEpoch does not re-send.
        sc.onWorldLoadWith(ops, 2000L, false, false, true, "00", "prompt");
        check(ops.configs.size() == 1, "not re-sent within same packEpoch");

        // Pack swap (epoch 1 -> 2) drops native SLOT_TIMELINE, so next load must re-apply.
        check(sc.syncPackEpoch(2L), "epoch changed");
        sc.onWorldLoadWith(ops, 3000L, false, false, true, "11", "prompt");
        check(ops.configs.size() == 2 && "marrow.catchup.mode=prompt".equals(ops.configs.get(1)),
            "re-applied after packEpoch change");
    }

    private static void testItemEntityOverflowAndCloseModScreen() {
        check(Mc264TimelineSidecar.MAX_SNAPSHOT_ITEM_ENTITIES == 4_096, "cap is 4096");
        List<Mc264TimelineSidecar.ItemEntitySnap> exact = new ArrayList<>();
        for (int i = 0; i < Mc264TimelineSidecar.MAX_SNAPSHOT_ITEM_ENTITIES; i++) {
            exact.add(new Mc264TimelineSidecar.ItemEntitySnap(
                null, 0, i, 64.0, 0.0, 0.0, 0.0, 0.0, null, i % 100, 10, null, null));
        }
        Mc264TimelineSidecar.ItemEntityCapture capOk = Mc264TimelineSidecar.collectBoundedItemEntities(exact);
        check(!capOk.overflow() && capOk.items().size() == 4_096, "exact 4096 fits without overflow");

        exact.add(new Mc264TimelineSidecar.ItemEntitySnap(
            null, 0, 9999.0, 64.0, 0.0, 0.0, 0.0, 0.0, null, 0, 0, null, null));
        Mc264TimelineSidecar.ItemEntityCapture capOvf = Mc264TimelineSidecar.collectBoundedItemEntities(exact);
        check(capOvf.overflow() && capOvf.items().isEmpty(), "4097 overflows and drops retained list");

        Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
        FakeOps ops = new FakeOps();
        sc.registerSidecarSnapshot(1L, Map.of(), capOvf.items(), capOvf.overflow());
        sc.registerSidecarSnapshot(2L, Map.of(), List.of(capOk.items().getFirst()), false);
        check(sc.isItemEntityOverflow(1L), "snap 1 marked itemEntityOverflow");
        check(!sc.isItemEntityOverflow(2L), "snap 2 not overflowed");

        int[] discards = { 0 };
        int[] spawns = { 0 };
        int[] closeCalls = { 0 };
        boolean[] sawReplaying = { false };
        Mc264TimelineSidecar.ItemEntityWorld world = new Mc264TimelineSidecar.ItemEntityWorld() {
            @Override public void discardAllLoaded() {
                discards[0]++;
                sawReplaying[0] = sc.isReplaying();
            }
            @Override public boolean isChunkLoaded(Mc264TimelineSidecar.ItemEntitySnap snap) { return true; }
            @Override public void spawnCopy(Mc264TimelineSidecar.ItemEntitySnap snap) { spawns[0]++; }
        };
        Mc264TimelineSidecar.WorldHooks hooks = new Mc264TimelineSidecar.WorldHooks() {
            @Override public net.minecraft.server.level.ServerLevel levelForDim(int dim) { return null; }
            @Override public void scanLoadedChunks(Mc264TimelineSidecar.ChunkScanner scanner) {}
            @Override public void capturePublishedAndOpenContainers(net.minecraft.server.MinecraftServer s, long id) {}
            @Override public void republishPlayerInventory(net.minecraft.server.level.ServerPlayer p) {}
            @Override public void reconcileContainerPort(int d, net.minecraft.core.BlockPos p, net.minecraft.server.level.ServerLevel l) {}
            @Override public void drainDirtyContainerPorts(net.minecraft.server.MinecraftServer s) {}
            @Override public void clearEmittedRedstone(int d, int x, int y, int z) {}
            @Override public void closeOpenModScreen() { closeCalls[0]++; }
        };

        // Overflowed snapshot fails closed BEFORE native restore, item discard, or closing mod screen.
        Mc264TimelineSidecar.RewindResult r1 = sc.rewindToSnapshotWith(null, ops, hooks, 1L, true, world);
        check(r1.status() == Mc264TimelineSidecar.RewindStatus.ITEM_ENTITY_OVERFLOW, "item overflow status");
        check(r1.nativeRc() == Mc264TimelineSidecar.SIM_ERR_TOO_LARGE, "item overflow rc=-8");
        check(ops.controls.stream().noneMatch(s -> s.startsWith("marrow.ctl.sim.restore:")),
            "must NOT call native restore on item overflow");
        check(discards[0] == 0 && spawns[0] == 0 && closeCalls[0] == 0,
            "no side effects on item overflow");
        String msg = Mc264TimelineSidecar.formatRewindFailure(r1);
        check(msg.contains("4096") && msg.contains("dropped item entities"), "clear overflow message: " + msg);

        // Valid snapshot closes open mod screen and replays item entities inside replaying=true.
        Mc264TimelineSidecar.RewindResult r2 = sc.rewindToSnapshotWith(null, ops, hooks, 2L, true, world);
        check(r2.status() == Mc264TimelineSidecar.RewindStatus.OK, "snap 2 rewind ok");
        check(discards[0] == 1 && spawns[0] == 1 && sawReplaying[0], "replayed inside replaying=true");
        check(!sc.isReplaying(), "replaying cleared after rewind");
        check(closeCalls[0] == 1, "closeOpenModScreen invoked once on rewind");
    }

    /** Isolated nested class so {@link Bootstrap} types are only linked when runtime deps exist. */
    private static final class BootstrapSuite {
        static void run() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadableLookup = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> pending
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadableLookup)) {
                pending.apply();
            }
            testItemStackDeepCopyAndComponents();
            testContainerCowLazyAndReusable();
            testBranchingContainerCowSameBlockSeq();
            testEagerSnapshotContainerDedupAndNoBackfill();
            testBlockDeltaReverseDedupAndBranching();
            testItemEntitySnapshotBranchingAndNoDupe();
        }

        private static void testItemStackDeepCopyAndComponents() {
            PlayerEnderChestContainer ender = new PlayerEnderChestContainer();
            ItemStack sword = new ItemStack(Items.DIAMOND_SWORD, 1);
            sword.set(DataComponents.CUSTOM_NAME, Component.literal("Factory Blade"));
            sword.set(DataComponents.DAMAGE, 42);
            ender.setItem(0, sword);
            ender.setItem(5, new ItemStack(Items.DIAMOND, 64));

            ItemStack[] snap = Mc264TimelineSidecar.copyContainerSlots(ender);
            // Mutate live container after snapshot.
            ender.getItem(0).set(DataComponents.DAMAGE, 999);
            ender.setItem(5, ItemStack.EMPTY);
            ender.setItem(10, new ItemStack(Items.DIRT, 12));

            // Restore and verify 100% DataComponentPatch fidelity.
            Mc264TimelineSidecar.restoreContainerSlots(ender, snap);
            check(ender.getItem(0).get(DataComponents.DAMAGE) == 42, "damage restored");
            check("Factory Blade".equals(ender.getItem(0).get(DataComponents.CUSTOM_NAME).getString()),
                "custom name restored");
            check(ender.getItem(5).is(Items.DIAMOND) && ender.getItem(5).getCount() == 64, "64 diamonds restored");
            check(ender.getItem(10).isEmpty(), "post-snapshot slot cleared");

            // Mutate restored stack and restore a second time (snapshot must remain immutable!).
            ender.getItem(5).setCount(1);
            Mc264TimelineSidecar.restoreContainerSlots(ender, snap);
            check(ender.getItem(5).getCount() == 64, "snapshot remains reusable across repeated restores");
        }

        private static void testContainerCowLazyAndReusable() {
            Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
            SimpleContainer chest = new SimpleContainer(27);
            chest.setItem(0, new ItemStack(Items.IRON_INGOT, 32));
            long pos64 = WorldEventGate.packBlockPos(10, 64, -5);

            // No snapshot -> zero-tax no-op.
            check(!sc.captureContainerIfAbsent(0, pos64, chest), "no snapshot -> skip");
            check(sc.totalCowSlots() == 0, "0 slots");

            sc.registerSidecarSnapshot(1L, Map.of());
            check(sc.totalCowSlots() == 0, "idle chest costs 0 slots at snapshot time");

            // First mutation captures pre-mutation contents; second mutation is a no-op.
            check(sc.captureContainerIfAbsent(0, pos64, chest), "first capture");
            chest.setItem(0, new ItemStack(Items.IRON_INGOT, 10));
            check(!sc.captureContainerIfAbsent(0, pos64, chest), "second capture skipped");

            // Snapshot 2 taken after mutation gets 10 when mutated again; snapshot 1 still has 32!
            sc.registerSidecarSnapshot(2L, Map.of());
            check(sc.captureContainerIfAbsent(0, pos64, chest), "snap 2 captures 10");
            chest.setItem(0, ItemStack.EMPTY);

            check(sc.containerSnapshotForTest(1L, 0, pos64).slots[0].getCount() == 32, "snap 1 kept 32");
            check(sc.containerSnapshotForTest(2L, 0, pos64).slots[0].getCount() == 10, "snap 2 kept 10");
        }

        private static void testBranchingContainerCowSameBlockSeq() {
            // Regression: S1 -> move 64 diamonds from chest to inv (no MarrowBlock change, same
            // blockSeq!) -> S2 -> rewind S1 -> rewind S2 must keep total diamonds == 64.
            Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
            SimpleContainer chest = new SimpleContainer(27);
            chest.setItem(0, new ItemStack(Items.DIAMOND, 64));
            long pos64 = WorldEventGate.packBlockPos(4, 64, 4);
            PortMirrorContainer.SyncTracker.BlockKey key = new PortMirrorContainer.SyncTracker.BlockKey(0, pos64);

            Mc264TimelineSidecar.SidecarSnapshot s1 = sc.registerSidecarSnapshot(1L, Map.of());
            // Pre-mutation capture before player moves 64 diamonds out of chest.
            check(sc.captureContainerIfAbsent(0, pos64, chest), "s1 captures 64 diamonds");
            chest.setItem(0, ItemStack.EMPTY);

            // S2 taken with identical blockSeq (no MarrowBlock changed) and chest not yet in S2.
            Mc264TimelineSidecar.SidecarSnapshot s2 = sc.registerSidecarSnapshot(2L, Map.of());
            check(s1.blockSeq == s2.blockSeq, "same blockSeq");
            check(sc.containerSnapshotForTest(2L, 0, pos64) == null, "s2 initially lacks lazy chest");

            // Rewind to S1: preserveContainersBeforeRewind MUST record live empty chest into S2!
            sc.preserveContainersBeforeRewind(s1, k -> k.equals(key) ? chest : null);
            Mc264TimelineSidecar.restoreContainerSlots(chest, sc.containerSnapshotForTest(1L, 0, pos64).slots);
            check(chest.getItem(0).is(Items.DIAMOND) && chest.getItem(0).getCount() == 64, "s1 chest has 64");

            // Rewind to S2: chest MUST return to empty (no 64-diamond dupe!).
            Mc264TimelineSidecar.ContainerSnapshot s2Cs = sc.containerSnapshotForTest(2L, 0, pos64);
            check(s2Cs != null, "s2 captured empty chest before s1 overwrite");
            Mc264TimelineSidecar.restoreContainerSlots(chest, s2Cs.slots);
            check(chest.getItem(0).isEmpty(), "s2 chest is empty (no dupe)");
        }

        private static void testEagerSnapshotContainerDedupAndNoBackfill() {
            Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
            SimpleContainer chest = new SimpleContainer(27);
            chest.setItem(0, new ItemStack(Items.GOLD_INGOT, 16));
            long p1 = WorldEventGate.packBlockPos(2, 64, 2);
            long p2 = WorldEventGate.packBlockPos(3, 64, 3);

            sc.registerSidecarSnapshot(1L, Map.of());
            check(sc.captureContainerForSnapshot(1L, 0, p1, chest), "eager s1 p1");
            check(sc.totalCowSlots() == 27, "27 slots after s1");

            // S2 with unchanged chest reuses S1's ContainerSnapshot (0 extra slots!).
            sc.registerSidecarSnapshot(2L, Map.of());
            check(sc.captureContainerForSnapshot(2L, 0, p1, chest), "eager s2 p1");
            check(sc.totalCowSlots() == 27, "unchanged chest deduped to 27 slots");
            check(sc.containerSnapshotForTest(1L, 0, p1) == sc.containerSnapshotForTest(2L, 0, p1),
                "shared ContainerSnapshot instance");
            check(sc.containerSnapshotForTest(1L, 0, p1).refCount == 2, "refCount == 2");

            // Newly tracked p2 at S2 must NOT backfill into older S1.
            check(sc.captureContainerForSnapshot(2L, 0, p2, chest), "eager s2 p2");
            check(sc.containerSnapshotForTest(1L, 0, p2) == null, "s1 not backfilled");
            check(sc.totalCowSlots() == 54, "54 slots total");

            // Mutate p1 (simulating vanilla hopper between S2 and S3): S1/S2 stay at 16, S3 gets 15.
            chest.setItem(0, new ItemStack(Items.GOLD_INGOT, 15));
            sc.registerSidecarSnapshot(3L, Map.of());
            check(sc.captureContainerForSnapshot(3L, 0, p1, chest), "eager s3 p1");
            check(sc.containerSnapshotForTest(1L, 0, p1).slots[0].getCount() == 16, "s1 still 16");
            check(sc.containerSnapshotForTest(2L, 0, p1).slots[0].getCount() == 16, "s2 still 16");
            check(sc.containerSnapshotForTest(3L, 0, p1).slots[0].getCount() == 15, "s3 has 15");
            check(sc.totalCowSlots() == 81, "81 slots total");

            // Verify ComposterBlock is a WorldlyContainerHolder (excluded from resolveSingleContainer).
            check(Blocks.COMPOSTER instanceof net.minecraft.world.WorldlyContainerHolder, "composter is WCH");
        }

        private static void testBlockDeltaReverseDedupAndBranching() {
            Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
            BlockState air = Blocks.AIR.defaultBlockState();
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState gold = Blocks.GOLD_BLOCK.defaultBlockState();
            long p1 = WorldEventGate.packBlockPos(1, 64, 1);
            PortMirrorContainer.SyncTracker.BlockKey k1 = new PortMirrorContainer.SyncTracker.BlockKey(0, p1);

            Mc264TimelineSidecar.SidecarSnapshot s1 = sc.registerSidecarSnapshot(1L, Map.of());
            sc.appendBlockDelta(0, p1, air, stone);
            Mc264TimelineSidecar.SidecarSnapshot s2 = sc.registerSidecarSnapshot(2L, Map.of());
            sc.appendBlockDelta(0, p1, stone, gold);

            LinkedHashMap<PortMirrorContainer.SyncTracker.BlockKey, BlockState> t1 =
                sc.collectBlockRewindTargets(s1.blockSeq);
            check(t1.get(k1) == air, "s1 restores earliest oldState (air)");

            // Simulate appending inverse delta (gold -> air) when rewinding to s1 while s2 exists.
            sc.appendBlockDelta(0, p1, gold, air);
            LinkedHashMap<PortMirrorContainer.SyncTracker.BlockKey, BlockState> t2 =
                sc.collectBlockRewindTargets(s2.blockSeq);
            check(t2.get(k1) == stone, "s2 still restores stone after branching rewind to s1");
            LinkedHashMap<PortMirrorContainer.SyncTracker.BlockKey, BlockState> t1Again =
                sc.collectBlockRewindTargets(s1.blockSeq);
            check(t1Again.get(k1) == air, "s1 still restores air");
        }

        private static void testItemEntitySnapshotBranchingAndNoDupe() {
            Mc264TimelineSidecar sc = new Mc264TimelineSidecar();
            FakeOps ops = new FakeOps();
            List<Mc264TimelineSidecar.ItemEntitySnap> live = new ArrayList<>();

            // S1: clean floor (0 dropped ItemEntities).
            sc.registerSidecarSnapshot(1L, Map.of(), List.of(), false);

            // Player drops 64 diamonds + named damaged sword, plus one drop in an unloaded chunk.
            ItemStack diamonds = new ItemStack(Items.DIAMOND, 64);
            ItemStack sword = new ItemStack(Items.DIAMOND_SWORD, 1);
            sword.set(DataComponents.CUSTOM_NAME, Component.literal("Infuser Drop"));
            sword.set(DataComponents.DAMAGE, 17);
            net.minecraft.nbt.CompoundTag swordTag = new net.minecraft.nbt.CompoundTag();
            swordTag.putShort("Age", (short) 120);
            swordTag.putShort("PickupDelay", (short) 25);
            java.util.UUID swordUuid = java.util.UUID.fromString("00000000-0000-0000-0000-000000000042");

            Mc264TimelineSidecar.ItemEntitySnap dSnap = new Mc264TimelineSidecar.ItemEntitySnap(
                net.minecraft.world.level.Level.OVERWORLD, 0, 2.5, 64.25, -3.5, 0.1, 0.2, -0.1,
                diamonds.copy(), 40, 10, java.util.UUID.randomUUID(), null);
            Mc264TimelineSidecar.ItemEntitySnap sSnap = new Mc264TimelineSidecar.ItemEntitySnap(
                net.minecraft.world.level.Level.OVERWORLD, 0, 3.0, 64.0, -3.0, 0.0, 0.0, 0.0,
                sword.copy(), 120, 25, swordUuid, swordTag.copy());
            Mc264TimelineSidecar.ItemEntitySnap unloadedSnap = new Mc264TimelineSidecar.ItemEntitySnap(
                net.minecraft.world.level.Level.OVERWORLD, 0, 10_000.0, 64.0, 0.0, 0.0, 0.0, 0.0,
                new ItemStack(Items.GOLD_INGOT, 8), 5, 0, java.util.UUID.randomUUID(), null);

            // Mutate source stacks/tag after snapshot S2 to prove independence.
            sc.registerSidecarSnapshot(2L, Map.of(), List.of(dSnap, sSnap, unloadedSnap), false);
            diamonds.setCount(1);
            sword.set(DataComponents.DAMAGE, 999);
            swordTag.putShort("Age", (short) 999);
            live.add(dSnap);
            live.add(sSnap);

            Mc264TimelineSidecar.ItemEntityWorld world = new Mc264TimelineSidecar.ItemEntityWorld() {
                @Override public void discardAllLoaded() { live.clear(); }
                @Override public boolean isChunkLoaded(Mc264TimelineSidecar.ItemEntitySnap snap) {
                    return Math.abs(snap.x) < 1_000.0;
                }
                @Override public void spawnCopy(Mc264TimelineSidecar.ItemEntitySnap snap) {
                    live.add(new Mc264TimelineSidecar.ItemEntitySnap(
                        snap.dimension, snap.dim, snap.x, snap.y, snap.z, snap.vx, snap.vy, snap.vz,
                        snap.item.copy(), snap.age, snap.pickupDelay, snap.uuid,
                        snap.nbt != null ? snap.nbt.copy() : null));
                }
            };

            // Rewind S1 -> drops are discarded (no 2x dupe!).
            check(sc.rewindToSnapshotWith(null, ops, null, 1L, true, world).status()
                == Mc264TimelineSidecar.RewindStatus.OK, "rewind S1 ok");
            check(live.isEmpty(), "S1 discards post-snapshot dropped ItemEntities");

            // Branch forward to S2 -> restores both loaded drops, skips unloaded chunk.
            check(sc.rewindToSnapshotWith(null, ops, null, 2L, true, world).status()
                == Mc264TimelineSidecar.RewindStatus.OK, "rewind S2 ok");
            check(live.size() == 2, "S2 restores 2 loaded drops and skips unloaded chunk");
            check(live.get(0).item.is(Items.DIAMOND) && live.get(0).item.getCount() == 64, "64 diamonds restored");
            check(live.get(0).x == 2.5 && live.get(0).vy == 0.2 && live.get(0).age == 40, "pos/vel/age preserved");
            check(live.get(1).item.get(DataComponents.DAMAGE) == 17, "sword damage preserved");
            check("Infuser Drop".equals(live.get(1).item.get(DataComponents.CUSTOM_NAME).getString()), "sword name preserved");
            check(live.get(1).pickupDelay == 25 && live.get(1).nbt.getShortOr("Age", (short) 0) == 120,
                "pickupDelay and NBT Age preserved");
            check(swordUuid.equals(live.get(1).uuid), "uuid preserved");

            // Mutate spawned copy, then rewind S1 -> S2 again (snapshot remains immutable).
            live.get(0).item.setCount(3);
            live.get(1).nbt.putShort("Age", (short) 1);
            check(sc.rewindToSnapshotWith(null, ops, null, 1L, true, world).status()
                == Mc264TimelineSidecar.RewindStatus.OK, "rewind S1 again ok");
            check(live.isEmpty(), "S1 empty again");
            check(sc.rewindToSnapshotWith(null, ops, null, 2L, true, world).status()
                == Mc264TimelineSidecar.RewindStatus.OK, "rewind S2 again ok");
            check(live.size() == 2 && live.get(0).item.getCount() == 64
                && live.get(1).nbt.getShortOr("Age", (short) 0) == 120,
                "S2 remains reusable across repeated branching rewinds");
        }
    }

    private static final class FakeOps implements Mc264TimelineSidecar.NativeOps {
        final List<String> controls = new ArrayList<>();
        final List<String> configs = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final ArrayDeque<String> actions = new ArrayDeque<>();
        final ArrayDeque<Integer> stepRcs = new ArrayDeque<>();
        final ArrayDeque<Integer> flushRcs = new ArrayDeque<>();
        int worldTimeRc;
        int nextSnapId = 1;
        int drainCount;
        String timelineJson = "{\"snapshots\":[]}";

        @Override
        public int setControl(String key, String value) {
            controls.add(key + ":" + value);
            return switch (key) {
                case Mc264TimelineSidecar.CTL_WORLD_TIME_MS -> worldTimeRc;
                case Mc264TimelineSidecar.CTL_SNAPSHOT -> nextSnapId++;
                case Mc264TimelineSidecar.CTL_RESTORE -> 1;
                case Mc264TimelineSidecar.CTL_STEP_FF -> stepRcs.isEmpty() ? 0 : stepRcs.removeFirst();
                case Mc264TimelineSidecar.CTL_FLUSH_STEP -> flushRcs.isEmpty() ? 0 : flushRcs.removeFirst();
                default -> 0;
            };
        }

        @Override
        public int setConfig(String key, String value) {
            configs.add(key + "=" + value);
            return 0;
        }

        @Override
        public byte[] queryBytes(long kind, long arg) {
            if (kind == HostCoreRuntime.QUERY_TIMELINE_ACTION) {
                String next = actions.pollFirst();
                return next != null ? next.getBytes(StandardCharsets.UTF_8) : null;
            }
            if (kind == HostCoreRuntime.QUERY_TIMELINE_JSON) {
                return timelineJson != null ? timelineJson.getBytes(StandardCharsets.UTF_8) : null;
            }
            return null;
        }

        @Override
        public void drainServerCommands() {
            drainCount++;
        }

        @Override
        public void warn(String code, String message) {
            warnings.add(code + ":" + message);
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Mc264TimelineSidecarTest failure: " + msg);
        }
    }
}
