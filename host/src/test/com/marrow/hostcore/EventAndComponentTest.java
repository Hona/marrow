package com.marrow.hostcore;

import com.marrow.hostcore.SyntheticMvmap.MvEntry;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.ComponentInternBridge.DecodedDelta;
import com.marrow.hostcore.ComponentInternBridge.DeltaSink;
import com.marrow.hostcore.ComponentInternBridge.EnchantmentEntry;
import com.marrow.hostcore.ComponentInternBridge.StackSerializer;
import com.marrow.hostcore.PlayerInvSync.ItemMaxStackResolver;
import com.marrow.hostcore.PlayerInvSync.MirrorStack;
import com.marrow.hostcore.PlayerInvSync.MutableSlot;
import com.marrow.hostcore.PlayerInvSync.PlayerHeader;
import com.marrow.hostcore.PlayerInvSync.RejectReason;
import com.marrow.hostcore.PlayerInvSync.SlotReader;
import com.marrow.hostcore.PlayerInvSync.ValidatedCommand;
import com.marrow.hostcore.WorldEventGate.DefIdResolver;
import com.marrow.hostcore.WorldEventGate.EventSink;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Standalone pure-Java-8 verification suite for {@link WorldEventGate},
 * {@link ComponentInternBridge}, and {@link PlayerInvSync}.
 */
public final class EventAndComponentTest {
    private static int checks;

    private EventAndComponentTest() {
    }

    public static void main(String[] args) {
        HostSuite.expectHostErrors("synthetic native shutdown failure");
        testWorldEventGateTripleFireAndDefId();
        testWorldEventGateDefIdUpgradeAndDedup();
        testWorldEventGateNonPlacementNoUpgrade();
        testWorldEventGateInvalidDefIdRejected();
        testWorldEventGateResolverReentry();
        testWorldEventGateStateMetaReentry();
        testWorldEventGateClientDropAndNonDedup();
        testWorldEventGateRingWraparound256();
        testWorldEventGateReleasedSlotReuseAndFifo();
        testWorldEventGatePassiveDestroyAndHelpers();
        testWorldEventGatePassiveFollowUpSuppressedByPlayer();
        testWorldEventGateEventFlagsAndCreative();

        testXxh64Vectors();
        testMcp1EmptyAndByteParity();
        testMcp1OrderIndependenceAndUnsignedHashSort();
        testMcp1DeduplicationTombstoneAndValidation();
        testTypedPayloadHelpers();
        testMcd1DeltaParityAndCorruption();
        testEnchantedPickaxeRoundTripAndFailClosed();
        testInternBridgeRefcountLruAndBounds();
        testInternBridgeMatchesAReferenceCountedLruModel();
        testInternBridgeBijectivityAndDeltaSinkRollback();
        testWorldEventGateServerEventParityAndMasking();
        testInternBridgeLookupZeroMutationAndEdgeBounds();
        testInternBridgeBloodCmd34SentinelsRehydrationAndClear();

        testPlayerInvSyncConstantsAndCapacity();
        testPlayerInvSyncSnapshotByteParityAndRoundTrip();
        testPlayerInvSyncInvGenDiffing();
        testPlayerInvSyncTwoPlayerIsolationAndCommands();
        testPlayerInvSyncCommandValidationEdgeCases();
        testHostDiagRingOverflowGuards();
        testHostDiagRingOversizedDedupe();
        testModernDfuEnchantmentsDecodeAndRoundTrip();

        System.out.println("[EventAndComponentTest] PASS (" + checks + " checks)");
    }

    // -----------------------------------------------------------------------
    // WorldEventGate tests
    // -----------------------------------------------------------------------

    private static final class RecordingSink implements EventSink {
        int count;
        long lastTick;
        int lastKind;
        long lastHookBit;
        long lastPlayer;
        int lastDim;
        long lastPos;
        int lastFace;
        int lastHand;
        boolean lastSneaking;
        int lastDefId;
        int lastStateMeta;
        Object lastHeld;
        int returnFlags;

        @Override
        public int onEvent(
                long serverTick,
                int eventKind,
                long hookBit,
                long playerEntityId,
                int dimId,
                long blockPos64,
                int face,
                int handOrdinal,
                boolean sneaking,
                int defId,
                int stateMeta,
                Object heldStack) {
            count++;
            lastTick = serverTick;
            lastKind = eventKind;
            lastHookBit = hookBit;
            lastPlayer = playerEntityId;
            lastDim = dimId;
            lastPos = blockPos64;
            lastFace = face;
            lastHand = handOrdinal;
            lastSneaking = sneaking;
            lastDefId = defId;
            lastStateMeta = stateMeta;
            lastHeld = heldStack;
            return returnFlags;
        }
    }

    private static final class FakeBlockState {
        final int defId;
        final int stateMeta;

        FakeBlockState(int defId, int stateMeta) {
            this.defId = defId;
            this.stateMeta = stateMeta;
        }
    }

    private static final DefIdResolver FAKE_RESOLVER = new DefIdResolver() {
        @Override
        public int resolveDefId(Object blockStateOrBlock) {
            return blockStateOrBlock instanceof FakeBlockState ? ((FakeBlockState) blockStateOrBlock).defId : 0;
        }

        @Override
        public int resolveStateMeta(Object blockStateOrBlock) {
            return blockStateOrBlock instanceof FakeBlockState ? ((FakeBlockState) blockStateOrBlock).stateMeta : 0;
        }
    };

    private static void testWorldEventGateTripleFireAndDefId() {
        eq(WorldEventGate.DEDUP_SLOTS, 256, "DEDUP_SLOTS == 256");
        WorldEventGate gate = new WorldEventGate();
        RecordingSink sink = new RecordingSink();
        sink.returnFlags = WorldEventGate.OUT_CANCEL_INTERACT;

        FakeBlockState proxy = new FakeBlockState(42, 7);
        long pos = WorldEventGate.packBlockPos(10, 64, -5);
        Object wrench = "laserio:wrench";

        // Simulate useItemOn + useWithoutItem + activateBlockOrUseItem in the same tick.
        int r1 = gate.fire(sink, FAKE_RESOLVER, false, false, 100L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 2, proxy, 0, true, wrench);
        int r2 = gate.fire(sink, FAKE_RESOLVER, false, false, 100L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 2, proxy, 0, true, wrench);
        int r3 = gate.fire(sink, FAKE_RESOLVER, false, false, 100L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 2, proxy, 0, true, wrench);

        eq(sink.count, 1, "INTERACT triple-fire deduped to count == 1");
        eq(r1, WorldEventGate.OUT_CANCEL_INTERACT, "first call returns sink outFlags");
        eq(r2, 0, "second duplicate returns 0");
        eq(r3, 0, "third duplicate returns 0");
        eq(sink.lastDefId, 42, "upfront proxy defId attached on first fire");
        eq(sink.lastStateMeta, 7, "upfront proxy stateMeta attached on first fire");
        eq(sink.lastHookBit, WorldEventGate.HOOK_BLOCK_INTERACT, "hookBit matches INTERACT");
        check(sink.lastSneaking && sink.lastFace == 2 && sink.lastHand == 0 && sink.lastHeld == wrench,
                "interact fields forwarded");

        // Triple-fire PLACE for the same tick/pos/player.
        sink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        gate.fire(sink, FAKE_RESOLVER, false, false, 100L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 1, proxy, 0, false, null);
        gate.fire(sink, FAKE_RESOLVER, false, false, 100L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 1, proxy, 0, false, null);
        gate.fire(sink, FAKE_RESOLVER, false, false, 100L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 1, proxy, 0, false, null);
        eq(sink.count, 2, "PLACE triple-fire deduped to single additional dispatch");
        eq(sink.lastHookBit, WorldEventGate.HOOK_BLOCK_PLACE, "hookBit matches PLACE");

        // Triple-fire BREAK for a vanilla block (defId == 0).
        FakeBlockState vanilla = new FakeBlockState(0, 99);
        gate.fireAt(sink, FAKE_RESOLVER, false, false, 100L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, 10, 64, -5, 1, vanilla, 0, false, null);
        gate.fireAt(sink, FAKE_RESOLVER, false, false, 100L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, 10, 64, -5, 1, vanilla, 0, false, null);
        gate.fireAt(sink, FAKE_RESOLVER, false, false, 100L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, 10, 64, -5, 1, vanilla, 0, false, null);
        eq(sink.count, 3, "BREAK triple-fire deduped to single additional dispatch");
        eq(sink.lastDefId, 0, "vanilla block gets defId == 0");
        eq(sink.lastStateMeta, 0, "vanilla block stateMeta forced to 0");
        eq(sink.lastHookBit, WorldEventGate.HOOK_BLOCK_BREAK, "hookBit matches BREAK");
        eq(gate.dispatchedCount(), 3L, "dispatchedCount == 3");
        eq(gate.droppedDedupCount(), 6L, "droppedDedupCount == 6");

        // Null block or resolver also attaches defId == 0.
        gate.fire(sink, null, false, false, 100L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, WorldEventGate.packBlockPos(1, 2, 3), 0, proxy, 0, false, null);
        eq(sink.count, 4, "null resolver still fires");
        eq(sink.lastDefId, 0, "null resolver yields defId == 0");
    }

    private static void testWorldEventGateDefIdUpgradeAndDedup() {
        WorldEventGate gate = new WorldEventGate();
        RecordingSink sink = new RecordingSink();
        sink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        final int[] resolveCalls = new int[1];
        DefIdResolver countingResolver = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                resolveCalls[0]++;
                return FAKE_RESOLVER.resolveDefId(blockStateOrBlock);
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                return FAKE_RESOLVER.resolveStateMeta(blockStateOrBlock);
            }
        };

        long pos = WorldEventGate.packBlockPos(12, 65, -8);
        FakeBlockState air = new FakeBlockState(0, 0);
        FakeBlockState modded = new FakeBlockState(42, 5);
        FakeBlockState otherModded = new FakeBlockState(99, 1);

        // Simulate BlockItem.place HEAD (defId == 0) followed by ProxyBlock.setPlacedBy (defId == 42).
        int rHead = gate.fire(sink, countingResolver, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos, 1, air, 0, false, null);
        eq(rHead, WorldEventGate.OUT_CANCEL_EVENT, "HEAD placeholder defId=0 fires");
        eq(sink.count, 1, "HEAD dispatch count == 1");
        eq(sink.lastDefId, 0, "HEAD defId == 0");
        eq(gate.ringCount(), 1, "HEAD uses one dedup slot");
        eq(gate.droppedDedupCount(), 0L, "HEAD not dropped");
        eq(resolveCalls[0], 1, "resolver called once for HEAD");

        // Follow-up with non-zero defId upgrades the existing slot in place.
        int rUpgrade = gate.fire(sink, countingResolver, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos, 0, modded, 0, false, "mod:block");
        eq(rUpgrade, WorldEventGate.OUT_CANCEL_EVENT, "0 -> 42 upgrade returns sink outFlags");
        eq(sink.count, 2, "0 -> 42 upgrade dispatches");
        eq(sink.lastDefId, 42, "upgraded defId == 42");
        eq(sink.lastStateMeta, 5, "upgraded stateMeta == 5");
        eq(gate.ringCount(), 1, "upgrade updates existing ring slot in place");
        eq(gate.droppedDedupCount(), 0L, "upgrade does not increment droppedDedupCount");
        eq(resolveCalls[0], 2, "resolver called for upgrade check");

        // Once upgraded to non-zero, repeated same, zero, and different non-zero calls drop without resolving.
        eq(gate.fire(sink, countingResolver, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos, 0, modded, 0, false, null), 0, "duplicate 42 dropped");
        eq(gate.fire(sink, countingResolver, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos, 0, air, 0, false, null), 0, "downgrade 42 -> 0 dropped");
        eq(gate.fire(sink, countingResolver, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos, 0, otherModded, 0, false, null), 0, "second non-zero 42 -> 99 dropped");
        eq(sink.count, 2, "no extra dispatch after upgrade");
        eq(gate.droppedDedupCount(), 3L, "three follow-ups dropped");
        eq(resolveCalls[0], 2, "resolver skipped once slot holds non-zero defId");

        // fire(0) -> fireWithDefId(77) upgrades in place, then suppresses duplicates and downgrades.
        long pos2 = WorldEventGate.packBlockPos(13, 65, -8);
        gate.fire(sink, FAKE_RESOLVER, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos2, 1, air, 0, false, null);
        int rFwd = gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos2, 1, 77, 3, 0, false, null);
        eq(rFwd, WorldEventGate.OUT_CANCEL_EVENT, "fire(0) -> fireWithDefId(77) upgrades");
        eq(sink.count, 4, "fire(0) + fireWithDefId(77) dispatched");
        eq(sink.lastDefId, 77, "upgraded fireWithDefId == 77");
        eq(sink.lastStateMeta, 3, "upgraded fireWithDefId stateMeta == 3");
        eq(gate.ringCount(), 2, "pos2 occupies single slot");
        eq(gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos2, 1, 77, 3, 0, false, null), 0, "duplicate fireWithDefId(77) dropped");
        eq(gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos2, 1, 0, 0, 0, false, null), 0, "downgrade fireWithDefId(0) dropped");
        eq(gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos2, 1, 88, 0, 0, false, null), 0, "second non-zero fireWithDefId(88) dropped");

        // Repeated 0 calls stay deduplicated (including sorted index 0 sentinel), then upgrade once to non-zero.
        long pos3 = WorldEventGate.packBlockPos(14, 65, -8);
        gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos3, 1, 0, 0, 0, false, null);
        eq(gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos3, 1, 0, 0, 0, false, null), 0, "repeated 0 suppressed");
        eq(sink.count, 5, "only one dispatch for repeated 0");
        eq(gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos3, 1, 15, 2, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "upgrade after suppressed 0 fires");
        eq(sink.count, 6, "upgraded 15 dispatched");
        eq(sink.lastDefId, 15, "upgraded defId == 15");
        eq(gate.ringCount(), 3, "pos3 occupies single slot");
        eq(gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos3, 1, 15, 2, 0, false, null), 0, "duplicate 15 dropped");

        // Non-zero first never downgrades to 0.
        long pos4 = WorldEventGate.packBlockPos(15, 65, -8);
        gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos4, 1, 21, 0, 0, false, null);
        eq(gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos4, 1, 0, 0, 0, false, null), 0, "21 -> 0 dropped");
        eq(sink.count, 7, "only initial 21 dispatched");

        // tryAcquire(6-arg) records defId == 0 and allows one upgrade via fireWithDefId.
        long pos5 = WorldEventGate.packBlockPos(16, 65, -8);
        check(gate.tryAcquire(false, false, 200L, WorldEventGate.EV_BLOCK_PLACE, 7L, pos5),
                "first tryAcquire succeeds");
        check(!gate.tryAcquire(false, false, 200L, WorldEventGate.EV_BLOCK_PLACE, 7L, pos5),
                "second tryAcquire suppressed");
        eq(gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos5, 0, 33, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "fireWithDefId(33) upgrades tryAcquire placeholder");
        eq(sink.count, 8, "upgraded tryAcquire dispatched");

        // fireWithDefId(0) -> fire(55) also upgrades in place.
        long pos6 = WorldEventGate.packBlockPos(17, 65, -8);
        gate.fireWithDefId(sink, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos6, 0, 0, 0, 0, false, null);
        eq(gate.fire(sink, FAKE_RESOLVER, false, false, 200L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos6, 0, new FakeBlockState(55, 1), 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "fireWithDefId(0) -> fire(55) upgrades");
        eq(sink.count, 10, "fireWithDefId(0) + fire(55) dispatched");
        eq(sink.lastDefId, 55, "upgraded defId == 55");

        // Next tick accepts the same position fresh again.
        eq(gate.fire(sink, FAKE_RESOLVER, false, false, 201L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos, 0, air, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "next tick accepts defId=0 fresh");
        eq(gate.fire(sink, FAKE_RESOLVER, false, false, 201L, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, pos, 0, modded, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "next tick upgrades 0 -> 42 fresh");
        eq(sink.count, 12, "next tick dispatches both");

        // Wraparound overwrites ringDefId cleanly (evicted slot can re-enter at 0 and upgrade).
        gate.reset();
        sink.count = 0;
        long wrapPos = WorldEventGate.packBlockPos(0, 80, 0);
        gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, wrapPos, 0, 42, 0, 0, false, null);
        for (int i = 1; i <= WorldEventGate.DEDUP_SLOTS; i++) {
            gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_PLACE,
                    1L, 0, WorldEventGate.packBlockPos(i, 80, 0), 0, 100 + i, 0, 0, false, null);
        }
        eq(sink.count, WorldEventGate.DEDUP_SLOTS + 1, "wraparound fills and evicts slot 0");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, wrapPos, 0, 0, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "evicted slot re-enters with defId=0");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, wrapPos, 0, 42, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "re-entered slot upgrades 0 -> 42");
    }

    private static void testWorldEventGateNonPlacementNoUpgrade() {
        int[] nonPlacementKinds = {
            WorldEventGate.EV_BLOCK_BREAK,
            WorldEventGate.EV_BLOCK_INTERACT,
            WorldEventGate.EV_NEIGHBOR_CHANGED,
            WorldEventGate.EV_CHUNK_LOAD,
            WorldEventGate.EV_CHUNK_UNLOAD,
            WorldEventGate.EV_INVENTORY_DELTA
        };
        FakeBlockState air = new FakeBlockState(0, 0);
        FakeBlockState modded = new FakeBlockState(42, 3);

        for (int i = 0; i < nonPlacementKinds.length; i++) {
            int kind = nonPlacementKinds[i];
            WorldEventGate gate = new WorldEventGate();
            RecordingSink sink = new RecordingSink();
            sink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
            long posFwd = WorldEventGate.packBlockPos(10 + i, 64, 0);
            long posFire = WorldEventGate.packBlockPos(10 + i, 64, 1);
            long posAcq = WorldEventGate.packBlockPos(10 + i, 64, 2);

            // fireWithDefId: 0 -> 42 must deduplicate cleanly (passive suppression inactive).
            eq(gate.fireWithDefId(sink, false, false, 300L, kind, 7L, 0, posFwd, 1, 0, 0, 0, false, null),
                    WorldEventGate.OUT_CANCEL_EVENT, "non-place fireWithDefId(0) fires kind=" + kind);
            eq(gate.fireWithDefId(sink, false, false, 300L, kind, 7L, 0, posFwd, 1, 42, 3, 0, false, null),
                    0, "non-place fireWithDefId(42) deduped kind=" + kind);
            eq(sink.count, 1, "non-place fireWithDefId count == 1 kind=" + kind);
            eq(sink.lastDefId, 0, "non-place fireWithDefId kept defId == 0 kind=" + kind);
            eq(gate.ringCount(), 1, "non-place fireWithDefId single slot kind=" + kind);
            eq(gate.droppedDedupCount(), 1L, "non-place fireWithDefId droppedDedup == 1 kind=" + kind);

            // fire: 0 -> 42 must fast-reject before invoking resolver.
            final int[] resolveCalls = new int[1];
            DefIdResolver counting = new DefIdResolver() {
                @Override
                public int resolveDefId(Object blockStateOrBlock) {
                    resolveCalls[0]++;
                    return FAKE_RESOLVER.resolveDefId(blockStateOrBlock);
                }

                @Override
                public int resolveStateMeta(Object blockStateOrBlock) {
                    return FAKE_RESOLVER.resolveStateMeta(blockStateOrBlock);
                }
            };
            eq(gate.fire(sink, counting, false, false, 300L, kind, 7L, 0, posFire, 1, air, 0, false, null),
                    WorldEventGate.OUT_CANCEL_EVENT, "non-place fire(0) fires kind=" + kind);
            eq(gate.fire(sink, counting, false, false, 300L, kind, 7L, 0, posFire, 1, modded, 0, false, null),
                    0, "non-place fire(42) deduped kind=" + kind);
            eq(sink.count, 2, "non-place fire count == 2 kind=" + kind);
            eq(resolveCalls[0], 1, "non-place fire skips resolver on duplicate kind=" + kind);
            eq(gate.droppedDedupCount(), 2L, "non-place fire droppedDedup == 2 kind=" + kind);

            // tryAcquire -> fireWithDefId(42) must also stay deduplicated for non-placement events.
            check(gate.tryAcquire(false, false, 300L, kind, 7L, posAcq),
                    "non-place tryAcquire succeeds kind=" + kind);
            eq(gate.fireWithDefId(sink, false, false, 300L, kind, 7L, 0, posAcq, 1, 42, 0, 0, false, null),
                    0, "non-place tryAcquire -> fireWithDefId(42) deduped kind=" + kind);
            eq(sink.count, 2, "non-place tryAcquire follow-up did not dispatch kind=" + kind);
            eq(gate.droppedDedupCount(), 3L, "non-place tryAcquire droppedDedup == 3 kind=" + kind);
        }

        // Different event kinds on the same tuple remain independent; only EV_BLOCK_PLACE upgrades 0 -> 42.
        WorldEventGate gate = new WorldEventGate();
        RecordingSink sink = new RecordingSink();
        sink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        long sharedPos = WorldEventGate.packBlockPos(20, 70, -3);
        int[] sharedKinds = {
            WorldEventGate.EV_BLOCK_INTERACT,
            WorldEventGate.EV_BLOCK_BREAK,
            WorldEventGate.EV_NEIGHBOR_CHANGED,
            WorldEventGate.EV_BLOCK_PLACE
        };
        for (int i = 0; i < sharedKinds.length; i++) {
            eq(gate.fireWithDefId(sink, false, false, 301L, sharedKinds[i], 9L, 0, sharedPos, 0, 0, 0, 0, false, null),
                    WorldEventGate.OUT_CANCEL_EVENT, "shared tuple initial 0 fires kind=" + sharedKinds[i]);
        }
        eq(sink.count, 4, "all four event kinds fire independently at defId 0");
        eq(gate.fireWithDefId(sink, false, false, 301L, WorldEventGate.EV_BLOCK_INTERACT,
                9L, 0, sharedPos, 0, 42, 0, 0, false, null), 0, "shared INTERACT 0 -> 42 blocked");
        eq(gate.fireWithDefId(sink, false, false, 301L, WorldEventGate.EV_BLOCK_BREAK,
                9L, 0, sharedPos, 0, 42, 0, 0, false, null), 0, "shared BREAK 0 -> 42 blocked");
        eq(gate.fireWithDefId(sink, false, false, 301L, WorldEventGate.EV_NEIGHBOR_CHANGED,
                9L, 0, sharedPos, 0, 42, 0, 0, false, null), 0, "shared NEIGHBOR 0 -> 42 blocked");
        eq(gate.fireWithDefId(sink, false, false, 301L, WorldEventGate.EV_BLOCK_PLACE,
                9L, 0, sharedPos, 0, 42, 4, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "shared PLACE 0 -> 42 upgrades");
        eq(sink.count, 5, "only PLACE upgraded on shared tuple");
        eq(sink.lastKind, WorldEventGate.EV_BLOCK_PLACE, "last dispatched kind is PLACE");
        eq(sink.lastDefId, 42, "last dispatched defId is 42");
        eq(gate.ringCount(), 4, "shared tuple uses one slot per kind");
        eq(gate.droppedDedupCount(), 3L, "three non-place upgrades counted as dedup drops");
    }

    private static void testWorldEventGateInvalidDefIdRejected() {
        WorldEventGate gate = new WorldEventGate();
        RecordingSink sink = new RecordingSink();
        sink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        long pos1 = WorldEventGate.packBlockPos(30, 64, 1);

        // Placement sequence: 0, invalid IDs (-1, MIN_VALUE, 1<<20, MAX_VALUE), repeated 0, then 42.
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, 0, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "initial placement 0 accepted");
        int[] invalidBlockIds = { -1, Integer.MIN_VALUE, WorldEventGate.DEF_ID_MASK + 1, Integer.MAX_VALUE };
        for (int i = 0; i < invalidBlockIds.length; i++) {
            eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_BLOCK_PLACE,
                    1L, 0, pos1, 0, invalidBlockIds[i], 2, 0, false, null), 0,
                    "invalid placement fireWithDefId rejected: " + invalidBlockIds[i]);
        }
        eq(sink.count, 1, "invalid IDs did not dispatch");
        eq(gate.ringCount(), 1, "invalid IDs did not add slots");
        eq(gate.droppedDedupCount(), 0L, "invalid IDs did not increment droppedDedupCount");
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, 0, 0, 0, false, null), 0, "duplicate 0 after invalid IDs dropped");
        eq(gate.droppedDedupCount(), 1L, "duplicate 0 incremented droppedDedupCount");
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, 42, 6, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "42 upgrades slot after rejected invalid IDs");
        eq(sink.count, 2, "42 dispatched after rejected invalid IDs");
        eq(sink.lastDefId, 42, "upgraded defId == 42");
        eq(gate.ringCount(), 1, "slot upgraded in place");

        // Same placement sequence through resolver path; resolveStateMeta skipped on invalid IDs.
        long pos2 = WorldEventGate.packBlockPos(31, 64, 1);
        final int[] metaCalls = new int[1];
        DefIdResolver metaTracking = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return FAKE_RESOLVER.resolveDefId(blockStateOrBlock);
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                metaCalls[0]++;
                return FAKE_RESOLVER.resolveStateMeta(blockStateOrBlock);
            }
        };
        eq(gate.fire(sink, metaTracking, false, false, 400L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos2, 0, new FakeBlockState(0, 0), 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "resolver placement 0 accepted");
        eq(gate.fire(sink, metaTracking, false, false, 400L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos2, 0, new FakeBlockState(-1, 9), 0, false, null), 0,
                "resolver placement -1 rejected");
        eq(gate.fire(sink, metaTracking, false, false, 400L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos2, 0, new FakeBlockState(1 << 20, 9), 0, false, null), 0,
                "resolver placement 1<<20 rejected");
        eq(metaCalls[0], 0, "resolveStateMeta skipped for 0 and invalid IDs");
        eq(gate.fire(sink, metaTracking, false, false, 400L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos2, 0, new FakeBlockState(42, 8), 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "resolver placement 42 upgrades after invalid IDs");
        eq(metaCalls[0], 1, "resolveStateMeta called once for valid 42");
        eq(sink.lastDefId, 42, "resolver upgraded defId == 42");
        eq(sink.lastStateMeta, 8, "resolver upgraded stateMeta == 8");

        // Fresh tuple rejected on invalid defId must not occupy a slot (blocks later valid call otherwise).
        long posFresh = WorldEventGate.packBlockPos(32, 64, 1);
        int ringBefore = gate.ringCount();
        int countBefore = sink.count;
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, posFresh, 0, -1, 0, 0, false, null), 0, "fresh invalid fireWithDefId(-1) rejected");
        eq(gate.fire(sink, metaTracking, false, false, 400L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, posFresh, 0, new FakeBlockState(1 << 20, 1), 0, false, null), 0,
                "fresh invalid fire(1<<20) rejected");
        eq(gate.ringCount(), ringBefore, "fresh invalid IDs did not insert into ring");
        eq(sink.count, countBefore, "fresh invalid IDs did not dispatch");
        eq(metaCalls[0], 1, "fresh invalid fire did not call resolveStateMeta");
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, posFresh, 0, WorldEventGate.DEF_ID_MASK, 1, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "max 20-bit block defId accepted after fresh invalid drops");
        eq(sink.lastDefId, WorldEventGate.DEF_ID_MASK, "max 20-bit defId forwarded");

        // EV_BLOCK_BREAK also enforces 20-bit wire width.
        long posBreak = WorldEventGate.packBlockPos(33, 64, 1);
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posBreak, 0, 0x00100000, 0, 0, false, null), 0, "BREAK rejects 21-bit defId");
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posBreak, 0, 0x000FFFFF, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "BREAK accepts max 20-bit defId");

        // EV_NEIGHBOR_CHANGED enforces 24-bit unsigned wire width (accepts 21..24 bits, rejects >= 1<<24 and < 0).
        long posNb = WorldEventGate.packBlockPos(34, 64, 1);
        int nbRingBefore = gate.ringCount();
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_NEIGHBOR_CHANGED,
                1L, 0, posNb, 0, -1, 0, 0, false, null), 0, "NEIGHBOR rejects -1");
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_NEIGHBOR_CHANGED,
                1L, 0, posNb, 0, 0x01000000, 0, 0, false, null), 0, "NEIGHBOR rejects 1<<24");
        eq(gate.ringCount(), nbRingBefore, "invalid NEIGHBOR IDs did not insert into ring");
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_NEIGHBOR_CHANGED,
                1L, 0, posNb, 0, 0x00FFFFFF, 5, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "NEIGHBOR accepts max 24-bit defId");
        eq(sink.lastDefId, 0x00FFFFFF, "NEIGHBOR max 24-bit defId forwarded");
        long posNbMid = WorldEventGate.packBlockPos(35, 64, 1);
        eq(gate.fireWithDefId(sink, false, false, 400L, WorldEventGate.EV_NEIGHBOR_CHANGED,
                1L, 0, posNbMid, 0, 0x00100000, 3, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "NEIGHBOR accepts 1<<20");

        // Client-side and active-destroy guards still take precedence over defId validation.
        eq(gate.fireWithDefId(sink, true, false, 400L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, posFresh, 0, -1, 0, 0, false, null), 0, "client-side invalid dropped");
        eq(gate.droppedClientCount(), 1L, "client-side counter incremented before defId check");
        gate.enterPlayerDestroy();
        eq(gate.fireWithDefId(sink, false, true, 400L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posFresh, 0, -1, 0, 0, false, null), 0, "passive invalid dropped");
        gate.exitPlayerDestroy();
        eq(gate.droppedPassiveCount(), 1L, "passive counter incremented before defId check");
    }

    private static void testWorldEventGateResolverReentry() {
        // 1. Fresh tuple: resolveDefId calls fireWithDefId(42) and returns 42 -> one slot, one dispatch.
        final WorldEventGate gate1 = new WorldEventGate();
        final RecordingSink sink1 = new RecordingSink();
        sink1.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        final long pos1 = WorldEventGate.packBlockPos(40, 64, 0);
        final int[] metaCalls1 = new int[1];
        DefIdResolver reentrant1 = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                eq(gate1.fireWithDefId(sink1, false, false, 500L, WorldEventGate.EV_BLOCK_INTERACT,
                        1L, 0, pos1, 0, 42, 7, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                        "nested fireWithDefId(42) dispatches");
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                metaCalls1[0]++;
                return 9;
            }
        };
        eq(gate1.fire(sink1, reentrant1, false, false, 500L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos1, 0, "state", 0, false, null), 0, "outer INTERACT drops after reentrant insert");
        eq(sink1.count, 1, "reentrant fresh INTERACT dispatches once");
        eq(sink1.lastDefId, 42, "reentrant fresh INTERACT defId == 42");
        eq(sink1.lastStateMeta, 7, "reentrant fresh INTERACT kept inner stateMeta");
        eq(metaCalls1[0], 0, "outer skipped resolveStateMeta after reentrant drop");
        eq(gate1.ringCount(), 1, "reentrant fresh INTERACT uses one slot");
        eq(gate1.dispatchedCount(), 1L, "reentrant fresh INTERACT dispatchedCount == 1");
        eq(gate1.droppedDedupCount(), 1L, "reentrant fresh INTERACT droppedDedupCount == 1");

        // 2. Fresh EV_BLOCK_PLACE: resolveDefId calls fireWithDefId(42) and returns 42 -> one slot, one dispatch.
        final WorldEventGate gate2 = new WorldEventGate();
        final RecordingSink sink2 = new RecordingSink();
        sink2.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver reentrantPlace = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                gate2.fireWithDefId(sink2, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                        1L, 0, pos1, 0, 42, 1, 0, false, null);
                return 42;
            }
        };
        eq(gate2.fire(sink2, reentrantPlace, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, "state", 0, false, null), 0, "outer PLACE drops after reentrant 42");
        eq(sink2.count, 1, "reentrant fresh PLACE dispatches once");
        eq(gate2.ringCount(), 1, "reentrant fresh PLACE uses one slot");

        // 3. Existing PLACE slot at 0: resolveDefId consumes the upgrade with 99, outer returning 42 drops.
        final WorldEventGate gate3 = new WorldEventGate();
        final RecordingSink sink3 = new RecordingSink();
        sink3.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        gate3.fireWithDefId(sink3, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, 0, 0, 0, false, null);
        DefIdResolver consumeUpgrade = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                eq(gate3.fireWithDefId(sink3, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                        1L, 0, pos1, 0, 99, 2, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                        "nested upgrade 0 -> 99 succeeds");
                return 42;
            }
        };
        eq(gate3.fire(sink3, consumeUpgrade, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, "state", 0, false, null), 0, "outer PLACE 42 drops after nested upgrade");
        eq(sink3.count, 2, "only initial 0 and nested 99 dispatched");
        eq(sink3.lastDefId, 99, "nested 99 won the single upgrade");
        eq(gate3.ringCount(), 1, "single slot retained");
        eq(gate3.droppedDedupCount(), 1L, "outer counted as dedup drop");

        // 4. Fresh tuple: resolveDefId inserts 0 and returns 42 -> PLACE upgrades in place, INTERACT drops.
        final WorldEventGate gate4 = new WorldEventGate();
        final RecordingSink sink4 = new RecordingSink();
        sink4.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver nestedZeroPlace = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                gate4.fireWithDefId(sink4, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                        1L, 0, pos1, 0, 0, 0, 0, false, null);
                return 42;
            }
        };
        eq(gate4.fire(sink4, nestedZeroPlace, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, "state", 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "outer PLACE 42 upgrades nested 0");
        eq(sink4.count, 2, "nested 0 + upgraded PLACE 42 dispatched");
        eq(sink4.lastDefId, 42, "outer PLACE 42 recorded");
        eq(gate4.ringCount(), 1, "PLACE nested 0 + upgrade shares one slot");

        final WorldEventGate gate5 = new WorldEventGate();
        final RecordingSink sink5 = new RecordingSink();
        sink5.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver nestedZeroInteract = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                gate5.fireWithDefId(sink5, false, false, 500L, WorldEventGate.EV_BLOCK_INTERACT,
                        1L, 0, pos1, 0, 0, 0, 0, false, null);
                return 42;
            }
        };
        eq(gate5.fire(sink5, nestedZeroInteract, false, false, 500L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos1, 0, "state", 0, false, null), 0, "outer INTERACT 42 blocked after nested 0");
        eq(sink5.count, 1, "only nested INTERACT 0 dispatched");
        eq(sink5.lastDefId, 0, "INTERACT kept defId == 0");
        eq(gate5.ringCount(), 1, "INTERACT uses one slot");
        eq(gate5.droppedDedupCount(), 1L, "outer INTERACT counted as dedup drop");

        // 5. Resolver calls reset() while upgrading a PLACE 0 slot -> outer reinserts cleanly.
        final WorldEventGate gate6 = new WorldEventGate();
        final RecordingSink sink6 = new RecordingSink();
        sink6.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        gate6.fireWithDefId(sink6, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, 0, 0, 0, false, null);
        DefIdResolver resetDuringResolve = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                gate6.reset();
                return 42;
            }
        };
        eq(gate6.fire(sink6, resetDuringResolve, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, "state", 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "outer reinserts cleanly after reentrant reset");
        eq(gate6.ringCount(), 1, "ringCount == 1 after reentrant reset and reinsert");
        eq(gate6.fireWithDefId(sink6, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, 42, 0, 0, false, null), 0, "reinserted tuple suppresses duplicate");

        // 6. Resolver evicts the PLACE 0 slot by filling all 256 slots -> outer inserts without corrupting slot 0.
        final WorldEventGate gate7 = new WorldEventGate();
        final RecordingSink sink7 = new RecordingSink();
        sink7.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        gate7.fireWithDefId(sink7, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, 0, 0, 0, false, null);
        DefIdResolver evictDuringResolve = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                for (int i = 1; i <= WorldEventGate.DEDUP_SLOTS; i++) {
                    gate7.fireWithDefId(sink7, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                            1L, 0, WorldEventGate.packBlockPos(100 + i, 64, 0), 0, 100 + i, 0, 0, false, null);
                }
                return 42;
            }
        };
        eq(gate7.fire(sink7, evictDuringResolve, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, "state", 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "outer reinserts cleanly after reentrant eviction");
        eq(gate7.fireWithDefId(sink7, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, 42, 0, 0, false, null), 0, "post-eviction tuple suppresses duplicate");
        eq(gate7.fireWithDefId(sink7, false, false, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, WorldEventGate.packBlockPos(100 + WorldEventGate.DEDUP_SLOTS, 64, 0), 0,
                100 + WorldEventGate.DEDUP_SLOTS, 0, 0, false, null), 0,
                "slot 0 occupant from eviction remains intact");

        // 7. Resolver enters player destroy during a passive PLACE upgrade -> outer dropped without upgrading.
        final WorldEventGate gate8 = new WorldEventGate();
        final RecordingSink sink8 = new RecordingSink();
        sink8.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        gate8.fireWithDefId(sink8, false, true, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, 0, 0, 0, false, null);
        DefIdResolver enterDestroy = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                gate8.enterPlayerDestroy();
                return 42;
            }
        };
        eq(gate8.fire(sink8, enterDestroy, false, true, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, "state", 0, false, null), 0,
                "outer passive PLACE dropped when resolver enters player destroy");
        eq(gate8.droppedPassiveCount(), 1L, "passive drop counted after resolver reentry");
        eq(sink8.count, 1, "passive upgrade did not dispatch while inside destroy");
        gate8.exitPlayerDestroy();
        eq(gate8.fireWithDefId(sink8, false, true, 500L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos1, 0, 42, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "PLACE slot still upgrades after exiting destroy");
    }

    private static void testWorldEventGateStateMetaReentry() {
        final long pos = WorldEventGate.packBlockPos(50, 64, 0);

        // 1. reset() + reentrant fireWithDefId(42) inside resolveStateMeta -> single dispatch.
        final WorldEventGate gate1 = new WorldEventGate();
        final RecordingSink sink1 = new RecordingSink();
        sink1.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver resetAndRefire = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate1.reset();
                eq(gate1.fireWithDefId(sink1, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                        1L, 0, pos, 0, 42, 7, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                        "meta reset+refire inner fireWithDefId(42) dispatches");
                return 9;
            }
        };
        eq(gate1.fire(sink1, resetAndRefire, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "meta reset+refire outer INTERACT drops after reacquire");
        eq(sink1.count, 1, "meta reset+refire dispatches once");
        eq(sink1.lastDefId, 42, "meta reset+refire defId == 42");
        eq(sink1.lastStateMeta, 7, "meta reset+refire preserved inner stateMeta");
        eq(gate1.ringCount(), 1, "meta reset+refire keeps single slot");
        eq(gate1.dispatchedCount(), 1L, "meta reset+refire dispatchedCount == 1");
        eq(gate1.droppedDedupCount(), 1L, "meta reset+refire droppedDedupCount == 1");

        // 2. Reentrant fireWithDefId(42) inside resolveStateMeta without reset() -> inner deduped, outer dispatches.
        final WorldEventGate gate2 = new WorldEventGate();
        final RecordingSink sink2 = new RecordingSink();
        sink2.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver refireNoReset = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                eq(gate2.fireWithDefId(sink2, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                        1L, 0, pos, 0, 42, 7, 0, false, null), 0,
                        "meta refire without reset is deduped by preserved reservation");
                return 9;
            }
        };
        eq(gate2.fire(sink2, refireNoReset, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 0, "state", 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "meta refire without reset outer dispatches");
        eq(sink2.count, 1, "meta refire without reset dispatches once");
        eq(sink2.lastStateMeta, 9, "meta refire without reset kept outer stateMeta");
        eq(gate2.ringCount(), 1, "meta refire without reset keeps single slot");
        eq(gate2.dispatchedCount(), 1L, "meta refire without reset dispatchedCount == 1");
        eq(gate2.droppedDedupCount(), 1L, "meta refire without reset droppedDedupCount == 1");

        // 3. reset() only inside resolveStateMeta -> outer reacquires and suppresses later duplicate.
        final WorldEventGate gate3 = new WorldEventGate();
        final RecordingSink sink3 = new RecordingSink();
        sink3.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver resetOnly = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate3.reset();
                return 5;
            }
        };
        eq(gate3.fire(sink3, resetOnly, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 0, "state", 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "meta reset-only outer reacquires and dispatches");
        eq(sink3.count, 1, "meta reset-only dispatches once");
        eq(sink3.lastStateMeta, 5, "meta reset-only forwards resolved stateMeta");
        eq(gate3.ringCount(), 1, "meta reset-only reinserts one slot");
        eq(gate3.dispatchedCount(), 1L, "meta reset-only dispatchedCount == 1");
        eq(gate3.fireWithDefId(sink3, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 0, 42, 0, 0, false, null), 0,
                "meta reset-only follow-up duplicate suppressed");

        // 4. Eviction (256 inserts) + reentrant refire inside resolveStateMeta -> outer drops after reacquire.
        final WorldEventGate gate4 = new WorldEventGate();
        final RecordingSink sink4 = new RecordingSink();
        sink4.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver evictAndRefire = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                for (int i = 1; i <= WorldEventGate.DEDUP_SLOTS; i++) {
                    gate4.fireWithDefId(sink4, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                            1L, 0, WorldEventGate.packBlockPos(200 + i, 64, 0), 0, 200 + i, 0, 0, false, null);
                }
                eq(gate4.fireWithDefId(sink4, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                        1L, 0, pos, 0, 42, 11, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                        "meta evict+refire inner dispatches after eviction");
                return 13;
            }
        };
        eq(gate4.fire(sink4, evictAndRefire, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "meta evict+refire outer drops after eviction and refire");
        eq(sink4.count, WorldEventGate.DEDUP_SLOTS + 1, "meta evict+refire dispatched target tuple once");
        eq(sink4.lastStateMeta, 11, "meta evict+refire kept inner stateMeta");
        eq(gate4.droppedDedupCount(), 1L, "meta evict+refire counted outer dedup drop");

        // 5. Eviction only (256 distinct inserts) inside resolveStateMeta -> outer reacquires and dispatches.
        final WorldEventGate gate5 = new WorldEventGate();
        final RecordingSink sink5 = new RecordingSink();
        sink5.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver evictOnly = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                for (int i = 1; i <= WorldEventGate.DEDUP_SLOTS; i++) {
                    gate5.fireWithDefId(sink5, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                            1L, 0, WorldEventGate.packBlockPos(300 + i, 64, 0), 0, 300 + i, 0, 0, false, null);
                }
                return 15;
            }
        };
        eq(gate5.fire(sink5, evictOnly, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 0, "state", 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "meta evict-only outer reacquires and dispatches");
        eq(sink5.count, WorldEventGate.DEDUP_SLOTS + 1, "meta evict-only dispatched outer once");
        eq(sink5.lastStateMeta, 15, "meta evict-only forwarded outer stateMeta");
        eq(gate5.fireWithDefId(sink5, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 0, 42, 0, 0, false, null), 0,
                "meta evict-only follow-up duplicate suppressed");

        // 6. reset() + other slot + refire at different slot -> outer drops.
        final WorldEventGate gate6 = new WorldEventGate();
        final RecordingSink sink6 = new RecordingSink();
        sink6.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        final long otherPos = WorldEventGate.packBlockPos(51, 64, 0);
        DefIdResolver resetShiftRefire = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate6.reset();
                gate6.fireWithDefId(sink6, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                        1L, 0, otherPos, 0, 77, 0, 0, false, null);
                gate6.fireWithDefId(sink6, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                        1L, 0, pos, 0, 42, 3, 0, false, null);
                return 4;
            }
        };
        eq(gate6.fire(sink6, resetShiftRefire, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "meta reset+shift+refire outer drops");
        eq(sink6.count, 2, "meta reset+shift+refire dispatched other and inner only");
        eq(gate6.ringCount(), 2, "meta reset+shift+refire has 2 distinct slots");

        // 7. reset() + refire defId 0: INTERACT drops (no upgrade), PLACE upgrades 0 -> 42 in place.
        final WorldEventGate gate7 = new WorldEventGate();
        final RecordingSink sink7 = new RecordingSink();
        sink7.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver resetRefireZeroInteract = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate7.reset();
                gate7.fireWithDefId(sink7, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                        1L, 0, pos, 0, 0, 0, 0, false, null);
                return 6;
            }
        };
        eq(gate7.fire(sink7, resetRefireZeroInteract, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "meta reset+refire(0) INTERACT outer 42 blocked");
        eq(sink7.count, 1, "meta reset+refire(0) INTERACT dispatches once");
        eq(sink7.lastDefId, 0, "meta reset+refire(0) INTERACT kept defId 0");

        final WorldEventGate gate8 = new WorldEventGate();
        final RecordingSink sink8 = new RecordingSink();
        sink8.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver resetRefireZeroPlace = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate8.reset();
                gate8.fireWithDefId(sink8, false, false, 600L, WorldEventGate.EV_BLOCK_PLACE,
                        1L, 0, pos, 0, 0, 0, 0, false, null);
                return 6;
            }
        };
        eq(gate8.fire(sink8, resetRefireZeroPlace, false, false, 600L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 0, "state", 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "meta reset+refire(0) PLACE outer 42 upgrades in place");
        eq(sink8.count, 2, "meta reset+refire(0) PLACE dispatched 0 and upgraded 42");
        eq(sink8.lastDefId, 42, "meta reset+refire(0) PLACE upgraded defId == 42");
        eq(gate8.ringCount(), 1, "meta reset+refire(0) PLACE shares single slot");

        // 8. EV_NEIGHBOR_CHANGED with defId == 0 also calls resolveStateMeta: reset+refire deduplicates.
        final WorldEventGate gate9 = new WorldEventGate();
        final RecordingSink sink9 = new RecordingSink();
        sink9.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver resetNeighborZero = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 0;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate9.reset();
                gate9.fireWithDefId(sink9, false, false, 600L, WorldEventGate.EV_NEIGHBOR_CHANGED,
                        1L, 0, pos, 0, 0, 12, 0, false, null);
                return 14;
            }
        };
        eq(gate9.fire(sink9, resetNeighborZero, false, false, 600L, WorldEventGate.EV_NEIGHBOR_CHANGED,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "meta reset+refire NEIGHBOR(0) outer drops");
        eq(sink9.count, 1, "meta reset+refire NEIGHBOR(0) dispatches once");

        // 9. Entering player destroy during resolveStateMeta drops passive removal without dispatch.
        final WorldEventGate gate10 = new WorldEventGate();
        final RecordingSink sink10 = new RecordingSink();
        sink10.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver enterDestroyMeta = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate10.enterPlayerDestroy();
                return 2;
            }
        };
        eq(gate10.fire(sink10, enterDestroyMeta, false, true, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "meta enterPlayerDestroy drops passive removal");
        eq(sink10.count, 0, "meta enterPlayerDestroy did not dispatch");
        eq(gate10.droppedPassiveCount(), 1L, "meta enterPlayerDestroy incremented passive drop count");
        eq(gate10.ringCount(), 0, "meta enterPlayerDestroy released dropped passive slot");
        gate10.exitPlayerDestroy();
        eq(gate10.fireWithDefId(sink10, false, false, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, 42, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "non-passive break after dropped passive removal dispatches");
        eq(sink10.count, 1, "non-passive break after dropped passive removal dispatched once");
        eq(gate10.ringCount(), 1, "non-passive break occupies one slot");
        eq(gate10.fireWithDefId(sink10, false, false, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, 42, 0, 0, false, null), 0,
                "follow-up duplicate non-passive break suppressed");

        // 10. Passive PLACE upgrade (0 -> 42) dropped on destroy entry during resolveStateMeta restores defId 0.
        final WorldEventGate gate11 = new WorldEventGate();
        final RecordingSink sink11 = new RecordingSink();
        sink11.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        eq(gate11.fireWithDefId(sink11, false, true, 600L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 0, 0, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "initial passive PLACE defId 0 dispatches");
        DefIdResolver upgradeDestroyMeta = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate11.enterPlayerDestroy();
                return 3;
            }
        };
        eq(gate11.fire(sink11, upgradeDestroyMeta, false, true, 600L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "passive PLACE upgrade dropped on meta destroy entry");
        eq(gate11.droppedPassiveCount(), 1L, "passive PLACE upgrade drop counted");
        eq(gate11.ringCount(), 1, "passive PLACE upgrade keeps original slot");
        gate11.exitPlayerDestroy();
        eq(gate11.fireWithDefId(sink11, false, false, 600L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 0, 0, 0, 0, false, null), 0,
                "prior PLACE defId 0 remains deduplicated after dropped upgrade");
        eq(gate11.fireWithDefId(sink11, false, false, 600L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 0, 42, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "restored PLACE slot upgrades 0 -> 42 on subsequent event");
        eq(sink11.count, 2, "restored PLACE upgrade dispatched");
        eq(sink11.lastDefId, 42, "restored PLACE upgrade defId == 42");
        eq(gate11.ringCount(), 1, "restored PLACE upgrade shares single slot");
        eq(gate11.fireWithDefId(sink11, false, false, 600L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 0, 42, 0, 0, false, null), 0,
                "upgraded PLACE slot suppresses follow-up duplicate");

        // 11. Dropped passive removal with a reentrant distinct insert invalidates only its own slot.
        final WorldEventGate gate12 = new WorldEventGate();
        final RecordingSink sink12 = new RecordingSink();
        sink12.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver writeAndDestroyMeta = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                eq(gate12.fireWithDefId(sink12, false, false, 600L, WorldEventGate.EV_BLOCK_BREAK,
                        1L, 0, otherPos, 0, 77, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                        "reentrant distinct break dispatches during meta");
                gate12.enterPlayerDestroy();
                return 4;
            }
        };
        eq(gate12.fire(sink12, writeAndDestroyMeta, false, true, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "outer passive break dropped after reentrant distinct write and destroy entry");
        eq(gate12.ringCount(), 1, "only reentrant distinct slot remains occupied");
        gate12.exitPlayerDestroy();
        eq(gate12.fireWithDefId(sink12, false, false, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, otherPos, 0, 77, 0, 0, false, null), 0,
                "reentrant distinct break stays deduplicated");
        eq(gate12.fireWithDefId(sink12, false, false, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, 42, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "non-passive break at released slot dispatches");
        eq(sink12.count, 2, "reentrant distinct break and subsequent non-passive break dispatched");
        eq(gate12.ringCount(), 2, "both breaks now occupy the ring");

        // 12. Reset + reentrant refire at same slot + destroy entry preserves the reentrant slot.
        final WorldEventGate gate13 = new WorldEventGate();
        final RecordingSink sink13 = new RecordingSink();
        sink13.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver resetRefireDestroyMeta = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate13.reset();
                eq(gate13.fireWithDefId(sink13, false, false, 600L, WorldEventGate.EV_BLOCK_BREAK,
                        1L, 0, pos, 0, 42, 5, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                        "reentrant break after reset dispatches");
                gate13.enterPlayerDestroy();
                return 6;
            }
        };
        eq(gate13.fire(sink13, resetRefireDestroyMeta, false, true, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "outer passive break dropped after reset and destroy entry");
        eq(gate13.droppedPassiveCount(), 1L, "outer passive break after reset counted passive drop");
        eq(gate13.ringCount(), 1, "reentrant slot after reset stays occupied");
        gate13.exitPlayerDestroy();
        eq(gate13.fireWithDefId(sink13, false, false, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, 42, 0, 0, false, null), 0,
                "reentrant break after reset stays deduplicated");

        // 13. Reset + reentrant PLACE(42) + destroy entry during passive upgrade does not downgrade inner defId.
        final WorldEventGate gate14 = new WorldEventGate();
        final RecordingSink sink14 = new RecordingSink();
        sink14.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        gate14.fireWithDefId(sink14, false, true, 600L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 0, 0, 0, 0, false, null);
        DefIdResolver resetUpgradeDestroyMeta = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate14.reset();
                gate14.fireWithDefId(sink14, false, false, 600L, WorldEventGate.EV_BLOCK_PLACE,
                        1L, 0, pos, 0, 42, 7, 0, false, null);
                gate14.enterPlayerDestroy();
                return 8;
            }
        };
        eq(gate14.fire(sink14, resetUpgradeDestroyMeta, false, true, 600L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "outer passive upgrade dropped after reset and destroy entry");
        gate14.exitPlayerDestroy();
        eq(gate14.fireWithDefId(sink14, false, false, 600L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pos, 0, 42, 0, 0, false, null), 0,
                "reentrant PLACE(42) after reset was not downgraded to 0");

        // 14. Eviction (256 inserts) + destroy entry preserves the new occupant at slot 0.
        final WorldEventGate gate15 = new WorldEventGate();
        final RecordingSink sink15 = new RecordingSink();
        sink15.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver evictDestroyMeta = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                for (int i = 1; i <= WorldEventGate.DEDUP_SLOTS; i++) {
                    gate15.fireWithDefId(sink15, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                            1L, 0, WorldEventGate.packBlockPos(400 + i, 64, 0), 0, 400 + i, 0, 0, false, null);
                }
                gate15.enterPlayerDestroy();
                return 9;
            }
        };
        eq(gate15.fire(sink15, evictDestroyMeta, false, true, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "outer passive break dropped after eviction and destroy entry");
        eq(gate15.droppedPassiveCount(), 1L, "evicted passive break counted passive drop");
        eq(gate15.ringCount(), WorldEventGate.DEDUP_SLOTS, "ring remains full with 256 reentrant occupants");
        eq(gate15.fireWithDefId(sink15, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, WorldEventGate.packBlockPos(400 + WorldEventGate.DEDUP_SLOTS, 64, 0), 0,
                400 + WorldEventGate.DEDUP_SLOTS, 0, 0, false, null), 0,
                "slot 0 occupant after eviction stays deduplicated");
        gate15.exitPlayerDestroy();
        eq(gate15.fireWithDefId(sink15, false, false, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, 42, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "non-passive break dispatches after evicted passive break dropped");

        // 15. Dropping a passive removal at tail of a full ring rewinds cursor without evicting slot 1.
        final WorldEventGate gate16 = new WorldEventGate();
        final RecordingSink sink16 = new RecordingSink();
        sink16.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        for (int i = 0; i < WorldEventGate.DEDUP_SLOTS; i++) {
            gate16.fireWithDefId(sink16, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                    1L, 0, WorldEventGate.packBlockPos(700 + i, 64, 0), 0, 700 + i, 0, 0, false, null);
        }
        DefIdResolver fullRingDestroyMeta = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 42;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate16.enterPlayerDestroy();
                return 10;
            }
        };
        eq(gate16.fire(sink16, fullRingDestroyMeta, false, true, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "passive break dropped on full ring");
        eq(gate16.ringCount(), WorldEventGate.DEDUP_SLOTS - 1, "full ring drop leaves 255 occupied slots");
        gate16.exitPlayerDestroy();
        eq(gate16.fireWithDefId(sink16, false, false, 600L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, 42, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "non-passive break reuses rewound slot 0");
        eq(gate16.ringCount(), WorldEventGate.DEDUP_SLOTS, "ring returns to 256 occupied slots");
        eq(gate16.fireWithDefId(sink16, false, false, 600L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, WorldEventGate.packBlockPos(701, 64, 0), 0, 701, 0, 0, false, null), 0,
                "slot 1 occupant was not evicted");

        // 16. Passive EV_NEIGHBOR_CHANGED with defId 0 also releases its slot on destroy entry during resolveStateMeta.
        final WorldEventGate gate17 = new WorldEventGate();
        final RecordingSink sink17 = new RecordingSink();
        sink17.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        DefIdResolver neighborZeroDestroyMeta = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 0;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate17.enterPlayerDestroy();
                return 12;
            }
        };
        eq(gate17.fire(sink17, neighborZeroDestroyMeta, false, true, 600L, WorldEventGate.EV_NEIGHBOR_CHANGED,
                1L, 0, pos, 0, "state", 0, false, null), 0,
                "passive NEIGHBOR(0) dropped on meta destroy entry");
        eq(gate17.ringCount(), 0, "passive NEIGHBOR(0) released its slot");
        gate17.exitPlayerDestroy();
        eq(gate17.fireWithDefId(sink17, false, false, 600L, WorldEventGate.EV_NEIGHBOR_CHANGED,
                1L, 0, pos, 0, 0, 12, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "non-passive NEIGHBOR(0) dispatches after drop");
    }

    private static void testWorldEventGateClientDropAndNonDedup() {
        WorldEventGate gate = new WorldEventGate();
        RecordingSink sink = new RecordingSink();
        sink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        long pos = WorldEventGate.packBlockPos(5, 70, 9);

        // Zero-tuple on fresh ring must fire once (not collide with uninitialized zeros).
        gate.fireWithDefId(sink, false, false, 0L, 0, 0L, 0, 0L, 0, 0, 0, 0, false, null);
        gate.fireWithDefId(sink, false, false, 0L, 0, 0L, 0, 0L, 0, 0, 0, 0, false, null);
        eq(sink.count, 1, "zero tuple fires once on fresh ring");

        // Client-side event is dropped and must NOT pollute dedup ring for the server event.
        int cr = gate.fireWithDefId(sink, true, false, 50L, WorldEventGate.EV_BLOCK_INTERACT,
                10L, 0, pos, 0, 9, 0, 0, false, null);
        eq(cr, 0, "client-side event returns 0");
        eq(sink.count, 1, "client-side event dropped");
        eq(gate.droppedClientCount(), 1L, "droppedClientCount == 1");

        int sr = gate.fireWithDefId(sink, false, false, 50L, WorldEventGate.EV_BLOCK_INTERACT,
                10L, 0, pos, 0, 9, 0, 0, false, null);
        eq(sr, WorldEventGate.OUT_CANCEL_EVENT, "server event after client drop fires");
        eq(sink.count, 2, "server event count incremented");

        // Cross-tick non-dedup.
        gate.fireWithDefId(sink, false, false, 51L, WorldEventGate.EV_BLOCK_INTERACT,
                10L, 0, pos, 0, 9, 0, 0, false, null);
        eq(sink.count, 3, "next tick fires");

        // Cross-player non-dedup, including 64-bit IDs sharing low 28 bits.
        long pHighA = 0x0000_0001_0000_000AL;
        long pHighB = 0x0000_0002_0000_000AL;
        gate.fireWithDefId(sink, false, false, 51L, WorldEventGate.EV_BLOCK_INTERACT,
                pHighA, 0, pos, 0, 9, 0, 0, false, null);
        gate.fireWithDefId(sink, false, false, 51L, WorldEventGate.EV_BLOCK_INTERACT,
                pHighB, 0, pos, 0, 9, 0, 0, false, null);
        gate.fireWithDefId(sink, false, false, 51L, WorldEventGate.EV_BLOCK_INTERACT,
                pHighB, 0, pos, 0, 9, 0, 0, false, null);
        eq(sink.count, 5, "distinct 64-bit players do not collide");

        // Cross-position non-dedup.
        gate.fireWithDefId(sink, false, false, 51L, WorldEventGate.EV_BLOCK_INTERACT,
                10L, 0, WorldEventGate.packBlockPos(6, 70, 9), 0, 9, 0, 0, false, null);
        eq(sink.count, 6, "different position fires");

        // Reset clears ring.
        gate.reset();
        eq(gate.ringCount(), 0, "reset clears ringCount");
        gate.fireWithDefId(sink, false, false, 51L, WorldEventGate.EV_BLOCK_INTERACT,
                10L, 0, pos, 0, 9, 0, 0, false, null);
        eq(sink.count, 7, "event fires again after reset");
    }

    private static void testWorldEventGateRingWraparound256() {
        WorldEventGate gate = new WorldEventGate();
        RecordingSink sink = new RecordingSink();

        for (int i = 0; i < 256; i++) {
            long pos = WorldEventGate.packBlockPos(i, 64, 0);
            gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_INTERACT,
                    1L, 0, pos, 0, i + 1, 0, 0, false, null);
        }
        eq(sink.count, 256, "256 distinct events accepted");
        eq(gate.ringCount(), 256, "ringCount capped at 256");

        // All 256 remain deduplicated.
        for (int i = 0; i < 256; i++) {
            long pos = WorldEventGate.packBlockPos(i, 64, 0);
            gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_INTERACT,
                    1L, 0, pos, 0, i + 1, 0, 0, false, null);
        }
        eq(sink.count, 256, "all 256 events remain deduplicated");

        // 257th distinct event overwrites slot 0.
        long pos256 = WorldEventGate.packBlockPos(256, 64, 0);
        gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, pos256, 0, 300, 0, 0, false, null);
        eq(sink.count, 257, "257th event accepted");
        eq(gate.ringCount(), 256, "ringCount stays 256");

        // Slot 1 is still deduped; slot 0 was evicted and fires again.
        gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, WorldEventGate.packBlockPos(1, 64, 0), 0, 2, 0, 0, false, null);
        eq(sink.count, 257, "entry 1 still deduped");
        gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, WorldEventGate.packBlockPos(0, 64, 0), 0, 1, 0, 0, false, null);
        eq(sink.count, 258, "evicted entry 0 fires again");
    }

    private static void testWorldEventGateReleasedSlotReuseAndFifo() {
        // 1. Released interior slot is reused before evicting A, preserving a 256-entry FIFO window.
        final WorldEventGate gate = new WorldEventGate();
        final RecordingSink sink = new RecordingSink();
        sink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        final long posA = WorldEventGate.packBlockPos(10, 64, 0);
        final long posB = WorldEventGate.packBlockPos(11, 64, 0);
        final long posC = WorldEventGate.packBlockPos(12, 64, 0);

        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posA, 0, 1, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "A accepted at slot 0");
        DefIdResolver acceptCThenDestroy = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 2;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                        1L, 0, posC, 0, 3, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                        "C accepted while passive B is reserved");
                gate.enterPlayerDestroy();
                return 1;
            }
        };
        eq(gate.fire(sink, acceptCThenDestroy, false, true, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posB, 0, "stateB", 0, false, null), 0,
                "passive B dropped after entering player destroy");
        eq(gate.ringCount(), 2, "only A and C remain occupied after B drops");
        eq(gate.droppedPassiveCount(), 1L, "passive B drop counted");
        gate.exitPlayerDestroy();

        for (int i = 0; i < 254; i++) {
            long posD = WorldEventGate.packBlockPos(100 + i, 64, 0);
            eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                    1L, 0, posD, 0, 100 + i, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                    "distinct break D_" + i + " accepted");
        }
        eq(gate.ringCount(), 256, "256 live keys occupy the ring after reusing B's slot");
        eq(sink.count, 256, "256 distinct breaks dispatched");

        // A, C, D_0 (reused slot 1), and D_253 must all remain deduplicated.
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posA, 0, 1, 0, 0, false, null), 0,
                "A remains suppressed at full 256-key capacity");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posC, 0, 3, 0, 0, false, null), 0,
                "C remains suppressed at full capacity");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, WorldEventGate.packBlockPos(100, 64, 0), 0, 100, 0, 0, false, null), 0,
                "D_0 (reused slot) remains suppressed");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, WorldEventGate.packBlockPos(353, 64, 0), 0, 353, 0, 0, false, null), 0,
                "D_253 remains suppressed");
        eq(gate.droppedDedupCount(), 4L, "all four retries counted as dedup drops");

        // 257th key evicts A (oldest), 258th evicts C (not D_0 which reused slot 1).
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posB, 0, 2, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "retried B accepted and evicts A");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posC, 0, 3, 0, 0, false, null), 0,
                "C still deduplicated after only A was evicted");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posA, 0, 1, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "evicted A fires again and evicts C");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, WorldEventGate.packBlockPos(100, 64, 0), 0, 100, 0, 0, false, null), 0,
                "D_0 stays deduplicated after C is evicted (FIFO preserved)");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, posC, 0, 3, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "evicted C fires again and evicts D_0");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, WorldEventGate.packBlockPos(101, 64, 0), 0, 101, 0, 0, false, null), 0,
                "D_1 stays deduplicated after D_0 is evicted");
        eq(gate.fireWithDefId(sink, false, false, 1L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, WorldEventGate.packBlockPos(100, 64, 0), 0, 100, 0, 0, false, null),
                WorldEventGate.OUT_CANCEL_EVENT,
                "evicted D_0 fires again");

        // 2. Nested passive reservation stays pinned while an inner slot is released and reused.
        final WorldEventGate gate2 = new WorldEventGate();
        final RecordingSink sink2 = new RecordingSink();
        sink2.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        final long nA = WorldEventGate.packBlockPos(1, 70, 0);
        final long nB = WorldEventGate.packBlockPos(2, 70, 0);
        final long nC = WorldEventGate.packBlockPos(3, 70, 0);
        final long nD = WorldEventGate.packBlockPos(4, 70, 0);
        final long nE = WorldEventGate.packBlockPos(5, 70, 0);
        final long nF = WorldEventGate.packBlockPos(6, 70, 0);
        gate2.fireWithDefId(sink2, false, false, 2L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, nA, 0, 1, 0, 0, false, null);
        final DefIdResolver innerD = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 4;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate2.fireWithDefId(sink2, false, false, 2L, WorldEventGate.EV_BLOCK_BREAK,
                        1L, 0, nE, 0, 5, 0, 0, false, null);
                gate2.enterPlayerDestroy();
                return 2;
            }
        };
        DefIdResolver outerB = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 2;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                gate2.fireWithDefId(sink2, false, false, 2L, WorldEventGate.EV_BLOCK_BREAK,
                        1L, 0, nC, 0, 3, 0, 0, false, null);
                eq(gate2.fire(sink2, innerD, false, true, 2L, WorldEventGate.EV_BLOCK_BREAK,
                        1L, 0, nD, 0, "stateD", 0, false, null), 0,
                        "inner passive D dropped");
                gate2.exitPlayerDestroy();
                // F reuses D's released slot while outer B's reservation remains live.
                eq(gate2.fireWithDefId(sink2, false, false, 2L, WorldEventGate.EV_BLOCK_BREAK,
                        1L, 0, nF, 0, 6, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                        "F accepted while outer B is reserved");
                gate2.enterPlayerDestroy();
                return 3;
            }
        };
        eq(gate2.fire(sink2, outerB, false, true, 2L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, nB, 0, "stateB", 0, false, null), 0,
                "outer passive B dropped");
        gate2.exitPlayerDestroy();
        eq(gate2.ringCount(), 4, "A, C, E, F remain occupied after D and B drop");
        for (int i = 0; i < 252; i++) {
            gate2.fireWithDefId(sink2, false, false, 2L, WorldEventGate.EV_BLOCK_BREAK,
                    1L, 0, WorldEventGate.packBlockPos(1000 + i, 70, 0), 0, 1000 + i, 0, 0, false, null);
        }
        eq(gate2.ringCount(), 256, "all 256 slots filled including reused B and D slots");
        eq(gate2.fireWithDefId(sink2, false, false, 2L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, nA, 0, 1, 0, 0, false, null), 0, "nA still suppressed");
        eq(gate2.fireWithDefId(sink2, false, false, 2L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, nC, 0, 3, 0, 0, false, null), 0, "nC still suppressed");
        eq(gate2.fireWithDefId(sink2, false, false, 2L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, nE, 0, 5, 0, 0, false, null), 0, "nE still suppressed");
        eq(gate2.fireWithDefId(sink2, false, false, 2L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, nF, 0, 6, 0, 0, false, null), 0, "nF still suppressed");

        // 3. Full-ring non-tail release reuses the freed slot without evicting the next oldest live key.
        final WorldEventGate gate3 = new WorldEventGate();
        final RecordingSink sink3 = new RecordingSink();
        sink3.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        for (int i = 0; i < 256; i++) {
            gate3.fireWithDefId(sink3, false, false, 3L, WorldEventGate.EV_BLOCK_INTERACT,
                    1L, 0, WorldEventGate.packBlockPos(2000 + i, 64, 0), 0, i + 1, 0, 0, false, null);
        }
        final long fB = WorldEventGate.packBlockPos(3000, 64, 0);
        final long fC = WorldEventGate.packBlockPos(3001, 64, 0);
        final long fD = WorldEventGate.packBlockPos(3002, 64, 0);
        final long fE = WorldEventGate.packBlockPos(3003, 64, 0);
        DefIdResolver fullRingInterior = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 50;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                // Evicts K_1 (slot 1) while B occupies K_0's old slot (slot 0).
                gate3.fireWithDefId(sink3, false, false, 3L, WorldEventGate.EV_BLOCK_INTERACT,
                        1L, 0, fC, 0, 51, 0, 0, false, null);
                gate3.enterPlayerDestroy();
                return 1;
            }
        };
        eq(gate3.fire(sink3, fullRingInterior, false, true, 3L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, fB, 0, "stateFB", 0, false, null), 0,
                "full-ring passive B dropped after fC evicts K_1");
        eq(gate3.ringCount(), 255, "255 live entries remain after dropping fB");
        gate3.exitPlayerDestroy();
        eq(gate3.fireWithDefId(sink3, false, false, 3L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, fD, 0, 52, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "fD reuses fB's freed slot");
        eq(gate3.ringCount(), 256, "ring back to 256 live entries");
        eq(gate3.fireWithDefId(sink3, false, false, 3L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, WorldEventGate.packBlockPos(2002, 64, 0), 0, 3, 0, 0, false, null), 0,
                "K_2 was not evicted when fD reused fB's freed slot");
        eq(gate3.fireWithDefId(sink3, false, false, 3L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, fE, 0, 53, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "fE evicts K_2 as the oldest remaining entry");
        eq(gate3.fireWithDefId(sink3, false, false, 3L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, fD, 0, 52, 0, 0, false, null), 0,
                "fD remains suppressed after fE evicts K_2");
        eq(gate3.fireWithDefId(sink3, false, false, 3L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, WorldEventGate.packBlockPos(2002, 64, 0), 0, 3, 0, 0, false, null),
                WorldEventGate.OUT_CANCEL_EVENT,
                "evicted K_2 fires again");

        // 4. In-place EV_BLOCK_PLACE 0 -> defId upgrade preserves original FIFO eviction position.
        final WorldEventGate gate4 = new WorldEventGate();
        final RecordingSink sink4 = new RecordingSink();
        sink4.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        final long uA = WorldEventGate.packBlockPos(4000, 64, 0);
        final long uB = WorldEventGate.packBlockPos(4001, 64, 0);
        gate4.fireWithDefId(sink4, false, false, 4L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, uA, 0, 0, 0, 0, false, null);
        gate4.fireWithDefId(sink4, false, false, 4L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, uB, 0, 7, 0, 0, false, null);
        eq(gate4.fireWithDefId(sink4, false, false, 4L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, uA, 0, 42, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "uA upgraded 0 -> 42 in place");
        for (int i = 0; i < 254; i++) {
            gate4.fireWithDefId(sink4, false, false, 4L, WorldEventGate.EV_BLOCK_BREAK,
                    1L, 0, WorldEventGate.packBlockPos(4100 + i, 64, 0), 0, 10 + i, 0, 0, false, null);
        }
        eq(gate4.ringCount(), 256, "gate4 full with 256 entries");
        // 257th key evicts uA (original oldest), keeping uB suppressed.
        gate4.fireWithDefId(sink4, false, false, 4L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, WorldEventGate.packBlockPos(4999, 64, 0), 0, 99, 0, 0, false, null);
        eq(gate4.fireWithDefId(sink4, false, false, 4L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, uB, 0, 7, 0, 0, false, null), 0,
                "uB stays suppressed because upgraded uA kept its original FIFO position");
        eq(gate4.fireWithDefId(sink4, false, false, 4L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, uA, 0, 42, 0, 0, false, null), WorldEventGate.OUT_CANCEL_EVENT,
                "evicted uA fires again");
    }
    private static void testWorldEventGatePassiveDestroyAndHelpers() {
        WorldEventGate gate = new WorldEventGate();
        RecordingSink sink = new RecordingSink();
        long pos = WorldEventGate.packBlockPos(3, 4, 5);

        gate.enterPlayerDestroy();
        gate.enterPlayerDestroy();
        eq(gate.activeDestroyDepth(), 2, "nested destroy depth == 2");
        check(gate.isInPlayerDestroy(), "isInPlayerDestroy true");

        gate.fireWithDefId(sink, false, true, 10L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, 5, 0, 0, false, null);
        eq(sink.count, 0, "passive removal suppressed during player destroy");
        eq(gate.droppedPassiveCount(), 1L, "droppedPassiveCount == 1");

        // Non-passive break at same pos is NOT polluted by suppressed passive removal.
        gate.fireWithDefId(sink, false, false, 10L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pos, 0, 5, 0, 0, false, null);
        eq(sink.count, 1, "active player break fires");

        gate.exitPlayerDestroy();
        check(gate.isInPlayerDestroy(), "still inside destroy at depth 1");
        gate.exitPlayerDestroy();
        gate.exitPlayerDestroy();
        eq(gate.activeDestroyDepth(), 0, "exit clamps at 0");

        // Passive removal (e.g. explosion) fires once outside player destroy.
        long pos2 = WorldEventGate.packBlockPos(8, 9, 10);
        gate.fireWithDefId(sink, false, true, 10L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, pos2, 0, 5, 0, 0, false, null);
        eq(sink.count, 2, "passive removal fires outside player destroy");

        check(!WorldEventGate.isVetoed(0), "0 not vetoed");
        check(!WorldEventGate.isVetoed(1 << 3), "unrelated flag not vetoed");
        check(WorldEventGate.isVetoed(WorldEventGate.OUT_CANCEL_EVENT), "OUT_CANCEL_EVENT vetoed");
        check(WorldEventGate.isVetoed(WorldEventGate.OUT_CANCEL_INTERACT), "OUT_CANCEL_INTERACT vetoed");

        eq(WorldEventGate.packInteractMods(5, 1, true), 5 | (1 << 3) | (1 << 4), "packInteractMods");
        eq(WorldEventGate.packStatePayload(0, 12), 0, "packStatePayload vanilla == 0");
        eq(WorldEventGate.packStatePayload(42, 3), 42 | (3 << 20), "packStatePayload proxy");
        eq(WorldEventGate.hookBitForEvent(999), 0L, "unknown event hookBit == 0");

        int[] xs = { 0, -1, -1, -12, -12345, 33554431, -33554432 };
        int[] ys = { 0, -64, -1, -64, 319, 2047, -2048 };
        int[] zs = { 0, -1, -1, 340, 987654, -33554432, 33554431 };
        for (int i = 0; i < xs.length; i++) {
            long p = WorldEventGate.packBlockPos(xs[i], ys[i], zs[i]);
            eq(WorldEventGate.unpackX(p), xs[i], "unpackX #" + i);
            eq(WorldEventGate.unpackY(p), ys[i], "unpackY #" + i);
            eq(WorldEventGate.unpackZ(p), zs[i], "unpackZ #" + i);
        }
    }

    private static final class FlagRecordingSink implements EventSink {
        int legacyCount;
        int flagCount;
        int lastKind;
        long lastHookBit;
        long lastPos;
        int lastHand;
        boolean lastSneaking;
        int lastDefId;
        int lastStateMeta;
        Object lastHeld;
        int lastEventFlags = -1;
        int returnFlags;

        @Override
        public int onEvent(
                long serverTick,
                int eventKind,
                long hookBit,
                long playerEntityId,
                int dimId,
                long blockPos64,
                int face,
                int handOrdinal,
                boolean sneaking,
                int defId,
                int stateMeta,
                Object heldStack) {
            legacyCount++;
            return returnFlags;
        }

        @Override
        public int onEvent(
                long serverTick,
                int eventKind,
                long hookBit,
                long playerEntityId,
                int dimId,
                long blockPos64,
                int face,
                int handOrdinal,
                boolean sneaking,
                int defId,
                int stateMeta,
                Object heldStack,
                int eventFlags) {
            flagCount++;
            lastKind = eventKind;
            lastHookBit = hookBit;
            lastPos = blockPos64;
            lastHand = handOrdinal;
            lastSneaking = sneaking;
            lastDefId = defId;
            lastStateMeta = stateMeta;
            lastHeld = heldStack;
            lastEventFlags = eventFlags;
            return returnFlags;
        }
    }

    private static void testWorldEventGatePassiveFollowUpSuppressedByPlayer() {
        WorldEventGate gate = new WorldEventGate();
        RecordingSink sink = new RecordingSink();
        sink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        final int[] resolveCalls = new int[1];
        DefIdResolver countingResolver = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                resolveCalls[0]++;
                return FAKE_RESOLVER.resolveDefId(blockStateOrBlock);
            }
        };

        long tick = 700L;
        long posBreak = WorldEventGate.packBlockPos(11, 64, -4);
        long posBreak2 = WorldEventGate.packBlockPos(12, 64, -4);
        long posPlace = WorldEventGate.packBlockPos(13, 64, -4);
        long posPlaceZero = WorldEventGate.packBlockPos(14, 64, -4);
        long posOther = WorldEventGate.packBlockPos(15, 64, -4);
        FakeBlockState proxy = new FakeBlockState(42, 0);

        // Authoritative player event suppresses same-tick passive playerId=0 follow-up (fireWithDefId).
        eq(gate.fireWithDefId(sink, false, false, tick, WorldEventGate.EV_BLOCK_BREAK,
                7L, 0, posBreak, 0, 42, 0, 0, false, null),
                WorldEventGate.OUT_CANCEL_EVENT, "authoritative player break fires");
        eq(gate.ringCount(), 1, "authoritative break inserts one slot");
        eq(gate.fireWithDefId(sink, false, true, tick, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, posBreak, 0, 42, 0, 0, false, null),
                0, "passive playerId=0 break follow-up suppressed");
        eq(sink.count, 1, "suppressed passive follow-up does not dispatch");
        eq(gate.ringCount(), 1, "suppressed passive follow-up does not insert slot");
        eq(gate.droppedDedupCount(), 1L, "suppressed passive follow-up increments droppedDedupCount");
        check(!gate.tryAcquire(false, true, tick, WorldEventGate.EV_BLOCK_BREAK, 0L, posBreak),
                "tryAcquire rejects passive playerId=0 follow-up");
        eq(gate.droppedDedupCount(), 2L, "tryAcquire passive suppression increments droppedDedupCount");

        // Same check through fire(): resolver must not run on suppressed passive follow-up.
        eq(gate.fire(sink, countingResolver, false, false, tick, WorldEventGate.EV_BLOCK_BREAK,
                7L, 0, posBreak2, 0, proxy, 0, false, null),
                WorldEventGate.OUT_CANCEL_EVENT, "authoritative fire() break fires");
        eq(resolveCalls[0], 1, "resolver ran once for authoritative break");
        eq(gate.fire(sink, countingResolver, false, true, tick, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, posBreak2, 0, proxy, 0, false, null),
                0, "fire() passive playerId=0 follow-up suppressed");
        eq(resolveCalls[0], 1, "resolver skipped for suppressed passive follow-up");
        eq(gate.droppedDedupCount(), 3L, "fire() passive suppression increments droppedDedupCount");

        // EV_BLOCK_PLACE: passive playerId=0 follow-up is suppressed for both non-zero and zero player slots.
        eq(gate.fireWithDefId(sink, false, false, tick, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, posPlace, 1, 42, 0, 0, false, "stack"),
                WorldEventGate.OUT_CANCEL_EVENT, "authoritative place(42) fires");
        eq(gate.fireWithDefId(sink, false, true, tick, WorldEventGate.EV_BLOCK_PLACE,
                0L, 0, posPlace, 1, 42, 0, 0, false, null),
                0, "passive place(42) playerId=0 follow-up suppressed");
        eq(gate.fireWithDefId(sink, false, false, tick, WorldEventGate.EV_BLOCK_PLACE,
                7L, 0, posPlaceZero, 1, 0, 0, 0, false, null),
                WorldEventGate.OUT_CANCEL_EVENT, "authoritative place(0) fires");
        eq(gate.fireWithDefId(sink, false, true, tick, WorldEventGate.EV_BLOCK_PLACE,
                0L, 0, posPlaceZero, 1, 42, 0, 0, false, null),
                0, "passive place(42) playerId=0 does not duplicate or upgrade player 7 slot");
        eq(gate.droppedDedupCount(), 5L, "both passive place follow-ups counted as dedup drops");

        // Distinct player, non-passive 0L, different kind, different pos, and next tick still fire.
        eq(gate.fireWithDefId(sink, false, false, tick, WorldEventGate.EV_BLOCK_BREAK,
                8L, 0, posBreak, 0, 42, 0, 0, false, null),
                WorldEventGate.OUT_CANCEL_EVENT, "distinct player 8 still fires");
        eq(gate.fireWithDefId(sink, false, false, tick, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, posBreak, 0, 42, 0, 0, false, null),
                WorldEventGate.OUT_CANCEL_EVENT, "non-passive playerId=0 still fires");
        eq(gate.fireWithDefId(sink, false, true, tick, WorldEventGate.EV_BLOCK_INTERACT,
                0L, 0, posBreak, 0, 42, 0, 0, false, null),
                WorldEventGate.OUT_CANCEL_EVENT, "different event kind still fires");
        eq(gate.fireWithDefId(sink, false, true, tick, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, posOther, 0, 42, 0, 0, false, null),
                WorldEventGate.OUT_CANCEL_EVENT, "different position still fires");
        eq(gate.fireWithDefId(sink, false, true, tick + 1L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, posBreak, 0, 42, 0, 0, false, null),
                WorldEventGate.OUT_CANCEL_EVENT, "next tick passive break still fires");

        // Reentrant authoritative player event during resolveDefId suppresses outer passive 0L call.
        final WorldEventGate reGate = new WorldEventGate();
        final RecordingSink reSink = new RecordingSink();
        reSink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        final long rePos = WorldEventGate.packBlockPos(21, 64, -4);
        DefIdResolver reentrantPlayer = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                eq(reGate.fireWithDefId(reSink, false, false, tick, WorldEventGate.EV_BLOCK_BREAK,
                        7L, 0, rePos, 0, 42, 0, 0, false, null),
                        WorldEventGate.OUT_CANCEL_EVENT, "reentrant authoritative player break fires");
                return 42;
            }
        };
        eq(reGate.fire(reSink, reentrantPlayer, false, true, tick, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, rePos, 0, "blk", 0, false, null),
                0, "outer passive playerId=0 break suppressed after reentrant player event");
        eq(reSink.count, 1, "only reentrant authoritative event dispatched");
        eq(reSink.lastPlayer, 7L, "dispatched event belongs to player 7");
        eq(reGate.droppedDedupCount(), 1L, "outer passive suppression counted once");
    }

    private static void testWorldEventGateEventFlagsAndCreative() {
        eq(WorldEventGate.EV_FLAG_SNEAKING, 1, "EV_FLAG_SNEAKING == 1");
        eq(WorldEventGate.EV_FLAG_OFFHAND, 2, "EV_FLAG_OFFHAND == 2");
        eq(WorldEventGate.EV_FLAG_CREATIVE, 4, "EV_FLAG_CREATIVE == 4");
        eq(WorldEventGate.EV_FLAG_COMMITTED, 8, "EV_FLAG_COMMITTED == 8");
        eq(WorldEventGate.EV_FLAG_SNEAKING & WorldEventGate.EV_FLAG_OFFHAND, 0, "sneaking/offhand disjoint");
        eq(WorldEventGate.EV_FLAG_SNEAKING & WorldEventGate.EV_FLAG_CREATIVE, 0, "sneaking/creative disjoint");
        eq(WorldEventGate.EV_FLAG_OFFHAND & WorldEventGate.EV_FLAG_CREATIVE, 0, "offhand/creative disjoint");
        eq(WorldEventGate.EV_FLAG_SNEAKING & WorldEventGate.EV_FLAG_COMMITTED, 0, "sneaking/committed disjoint");
        eq(WorldEventGate.EV_FLAG_OFFHAND & WorldEventGate.EV_FLAG_COMMITTED, 0, "offhand/committed disjoint");
        eq(WorldEventGate.EV_FLAG_CREATIVE & WorldEventGate.EV_FLAG_COMMITTED, 0, "creative/committed disjoint");
        int breakExtraMask = WorldEventGate.EV_FLAG_CREATIVE | WorldEventGate.EV_FLAG_COMMITTED;
        eq(breakExtraMask, 0x0C, "break extra flags mask == 0x0C");
        eq(WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND | breakExtraMask,
                0x0F, "combined event flags == 0x0F");

        // Truth table for EV_BLOCK_BREAK across all (hand, sneaking, creative, committed) combinations.
        for (int hand = 0; hand <= 1; hand++) {
            for (int sneak = 0; sneak <= 1; sneak++) {
                boolean isSneak = sneak != 0;
                int base = (isSneak ? WorldEventGate.EV_FLAG_SNEAKING : 0)
                        | (hand != 0 ? WorldEventGate.EV_FLAG_OFFHAND : 0);
                eq(WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_BREAK, hand, isSneak, 0),
                        base, "packEventFlags break base h=" + hand + " s=" + isSneak);
                eq(WorldEventGate.packEventFlags(
                                WorldEventGate.EV_BLOCK_BREAK, hand, isSneak, WorldEventGate.EV_FLAG_CREATIVE),
                        base | WorldEventGate.EV_FLAG_CREATIVE,
                        "packEventFlags break creative h=" + hand + " s=" + isSneak);
                eq(WorldEventGate.packEventFlags(
                                WorldEventGate.EV_BLOCK_BREAK, hand, isSneak, WorldEventGate.EV_FLAG_COMMITTED),
                        base | WorldEventGate.EV_FLAG_COMMITTED,
                        "packEventFlags break committed h=" + hand + " s=" + isSneak);
                eq(WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_BREAK, hand, isSneak, breakExtraMask),
                        base | breakExtraMask,
                        "packEventFlags break creative|committed h=" + hand + " s=" + isSneak);
                eq(WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_BREAK, hand, isSneak, -1),
                        base | breakExtraMask,
                        "packEventFlags break allows only 0x0C from extraFlags h=" + hand + " s=" + isSneak);
                eq(WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_BREAK, hand, isSneak, ~breakExtraMask),
                        base,
                        "packEventFlags break masks all non-0x0C extraFlags h=" + hand + " s=" + isSneak);
            }
        }
        // Single-bit sweep confirming bits 0..1 and 4..31 never leak from extraFlags.
        for (int bit = 0; bit < 32; bit++) {
            int expected = (bit == 2 || bit == 3) ? (1 << bit) : 0;
            eq(WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_BREAK, 0, false, 1 << bit),
                    expected, "packEventFlags break single bit " + bit);
        }
        // Non-canonical hand ordinals mask to low bit matching packInteractMods.
        eq(WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_BREAK, 2, false, WorldEventGate.EV_FLAG_CREATIVE),
                WorldEventGate.EV_FLAG_CREATIVE, "handOrdinal 2 treated as main hand");
        eq(WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_BREAK, 3, false, WorldEventGate.EV_FLAG_CREATIVE),
                WorldEventGate.EV_FLAG_OFFHAND | WorldEventGate.EV_FLAG_CREATIVE,
                "handOrdinal 3 treated as offhand");
        eq(WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_BREAK, -1, true, 0),
                WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND,
                "handOrdinal -1 treated as offhand");

        // Non-break events never receive EV_FLAG_CREATIVE, EV_FLAG_COMMITTED, or stray upper bits.
        int[] nonBreakKinds = {
            WorldEventGate.EV_BLOCK_PLACE,
            WorldEventGate.EV_BLOCK_INTERACT,
            WorldEventGate.EV_CHUNK_LOAD,
            WorldEventGate.EV_CHUNK_UNLOAD,
            WorldEventGate.EV_NEIGHBOR_CHANGED,
            WorldEventGate.EV_INVENTORY_DELTA,
            99
        };
        for (int i = 0; i < nonBreakKinds.length; i++) {
            int kind = nonBreakKinds[i];
            eq(WorldEventGate.packEventFlags(kind, 0, false, WorldEventGate.EV_FLAG_CREATIVE),
                    0, "non-break kind " + kind + " strips creative");
            eq(WorldEventGate.packEventFlags(kind, 0, false, WorldEventGate.EV_FLAG_COMMITTED),
                    0, "non-break kind " + kind + " strips committed");
            eq(WorldEventGate.packEventFlags(kind, 0, false, breakExtraMask),
                    0, "non-break kind " + kind + " strips creative|committed");
            eq(WorldEventGate.packEventFlags(kind, 1, true, -1),
                    WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND,
                    "non-break kind " + kind + " preserves sneak/offhand and strips extra flags");
        }

        WorldEventGate gate = new WorldEventGate();
        FlagRecordingSink sink = new FlagRecordingSink();
        sink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        FakeBlockState proxy = new FakeBlockState(42, 7);
        Object tool = "marrow:pick";

        // Existing fire / fireAt / fireWithDefId overloads keep EV_FLAG_CREATIVE clear (0).
        long p1 = WorldEventGate.packBlockPos(1, 64, 1);
        eq(gate.fire(sink, FAKE_RESOLVER, false, false, 10L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, p1, 1, proxy, 1, true, tool),
                WorldEventGate.OUT_CANCEL_EVENT, "legacy fire returns sink outFlags");
        eq(sink.lastEventFlags, WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND,
                "legacy fire keeps creative 0 and preserves sneak/offhand");
        eq(sink.lastEventFlags & WorldEventGate.EV_FLAG_CREATIVE, 0, "legacy fire creative bit 0");

        gate.fireAt(sink, FAKE_RESOLVER, false, false, 10L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, 2, 64, 1, 1, proxy, 0, false, null);
        eq(sink.lastEventFlags, 0, "legacy fireAt keeps flags 0");

        long p3 = WorldEventGate.packBlockPos(3, 64, 1);
        gate.fireWithDefId(sink, false, false, 10L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, p3, 1, 42, 7, 1, false, null);
        eq(sink.lastEventFlags, WorldEventGate.EV_FLAG_OFFHAND, "legacy fireWithDefId keeps creative 0");

        // New overloads forward EV_FLAG_CREATIVE cleanly on EV_BLOCK_BREAK across all 3 entry points.
        long p4 = WorldEventGate.packBlockPos(4, 64, 1);
        gate.fire(sink, FAKE_RESOLVER, false, false, 10L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, p4, 2, proxy, 1, true, tool, WorldEventGate.EV_FLAG_CREATIVE);
        eq(sink.lastEventFlags,
                WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND | WorldEventGate.EV_FLAG_CREATIVE,
                "fire forwards creative + sneak + offhand");
        eq(sink.lastDefId, 42, "fire creative preserves defId");
        eq(sink.lastStateMeta, 7, "fire creative preserves stateMeta");
        check(sink.lastHeld == tool && sink.lastSneaking && sink.lastHand == 1,
                "fire creative preserves held/sneaking/hand");

        gate.fireAt(sink, FAKE_RESOLVER, false, false, 10L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, 5, 64, 1, 0, proxy, 0, false, null, WorldEventGate.EV_FLAG_CREATIVE);
        eq(sink.lastEventFlags, WorldEventGate.EV_FLAG_CREATIVE, "fireAt forwards creative only");

        long p6 = WorldEventGate.packBlockPos(6, 64, 1);
        gate.fireWithDefId(sink, false, false, 10L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, p6, 3, 42, 7, 0, true, null, -1);
        eq(sink.lastEventFlags, WorldEventGate.EV_FLAG_SNEAKING | breakExtraMask,
                "fireWithDefId forwards creative|committed and masks stray bits");

        // Same (tick, player, pos) with EV_BLOCK_PLACE and EV_BLOCK_INTERACT never collides with creative bit.
        gate.fire(sink, FAKE_RESOLVER, false, false, 10L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, p4, 2, proxy, 1, true, tool, WorldEventGate.EV_FLAG_CREATIVE);
        eq(sink.lastEventFlags, WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND,
                "fire PLACE strips creative at same pos");
        gate.fireAt(sink, FAKE_RESOLVER, false, false, 10L, WorldEventGate.EV_BLOCK_INTERACT,
                1L, 0, 4, 64, 1, 2, proxy, 0, false, null, -1);
        eq(sink.lastEventFlags, 0, "fireAt INTERACT strips creative and stray bits at same pos");
        gate.fireWithDefId(sink, false, false, 10L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, p6, 3, 42, 7, 0, false, null, WorldEventGate.EV_FLAG_CREATIVE);
        eq(sink.lastEventFlags, 0, "fireWithDefId PLACE strips creative");
        eq(sink.legacyCount, 0, "flag-aware sink never falls back to 12-arg onEvent");
        eq(sink.flagCount, 9, "flag-aware sink saw all 9 dispatches");

        // Dedup still collapses duplicate EV_BLOCK_BREAK even when extraFlags differs.
        long beforeDedup = gate.droppedDedupCount();
        eq(gate.fireWithDefId(sink, false, false, 10L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, p4, 2, 42, 7, 0, false, null, 0),
                0, "duplicate break without creative dropped after creative break");
        eq(gate.droppedDedupCount(), beforeDedup + 1L, "droppedDedupCount incremented");
        eq(sink.flagCount, 9, "dropped duplicate does not invoke sink");

        // EV_BLOCK_PLACE 0 -> defId upgrade strips EV_FLAG_CREATIVE on both triggers.
        long pUp = WorldEventGate.packBlockPos(7, 64, 1);
        gate.fireWithDefId(sink, false, false, 10L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pUp, 0, 0, 0, 1, false, null, WorldEventGate.EV_FLAG_CREATIVE);
        eq(sink.lastEventFlags, WorldEventGate.EV_FLAG_OFFHAND, "initial PLACE(0) strips creative");
        gate.fireWithDefId(sink, false, false, 10L, WorldEventGate.EV_BLOCK_PLACE,
                1L, 0, pUp, 0, 55, 2, 1, false, null, WorldEventGate.EV_FLAG_CREATIVE);
        eq(sink.lastEventFlags, WorldEventGate.EV_FLAG_OFFHAND, "upgraded PLACE(55) strips creative");
        eq(sink.lastDefId, 55, "upgraded PLACE defId == 55");

        // Reentrant passive-destroy releaseReservation still drops and frees slot with extraFlags set.
        final WorldEventGate reGate = new WorldEventGate();
        long pRe = WorldEventGate.packBlockPos(8, 64, 1);
        DefIdResolver enterDuringMeta = new DefIdResolver() {
            @Override
            public int resolveDefId(Object blockStateOrBlock) {
                return 9;
            }

            @Override
            public int resolveStateMeta(Object blockStateOrBlock) {
                reGate.enterPlayerDestroy();
                return 3;
            }
        };
        eq(reGate.fire(sink, enterDuringMeta, false, true, 20L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pRe, 0, "blk", 0, false, null, WorldEventGate.EV_FLAG_CREATIVE),
                0, "passive creative break entering destroy during resolveStateMeta dropped");
        eq(reGate.ringCount(), 0, "released reservation leaves ring empty");
        eq(reGate.droppedPassiveCount(), 1L, "droppedPassiveCount == 1");
        reGate.exitPlayerDestroy();
        eq(reGate.fire(sink, FAKE_RESOLVER, false, false, 20L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, pRe, 0, proxy, 0, false, null, WorldEventGate.EV_FLAG_CREATIVE),
                WorldEventGate.OUT_CANCEL_EVENT, "active creative break succeeds after released reservation");
        eq(sink.lastEventFlags, WorldEventGate.EV_FLAG_CREATIVE,
                "active break carries creative flag without committed");

        // Explicit EV_FLAG_COMMITTED (non-passive) and automatic EV_FLAG_COMMITTED (fromPassiveRemoval == true).
        WorldEventGate comGate = new WorldEventGate();
        FlagRecordingSink comSink = new FlagRecordingSink();
        comSink.returnFlags = WorldEventGate.OUT_CANCEL_EVENT;
        long c0 = WorldEventGate.packBlockPos(10, 64, 1);
        long c1 = WorldEventGate.packBlockPos(11, 64, 1);
        long c2 = WorldEventGate.packBlockPos(12, 64, 1);
        long c3 = WorldEventGate.packBlockPos(13, 64, 1);
        long c4 = WorldEventGate.packBlockPos(14, 64, 1);
        long c5 = WorldEventGate.packBlockPos(15, 64, 1);
        long c6 = WorldEventGate.packBlockPos(16, 64, 1);
        long c7 = WorldEventGate.packBlockPos(17, 64, 1);

        // Non-passive explicit EV_FLAG_COMMITTED forwarded on EV_BLOCK_BREAK; active without bit stays clear.
        comGate.fire(comSink, FAKE_RESOLVER, false, false, 30L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, c0, 0, proxy, 0, false, null, WorldEventGate.EV_FLAG_COMMITTED);
        eq(comSink.lastEventFlags, WorldEventGate.EV_FLAG_COMMITTED,
                "active fire forwards explicit EV_FLAG_COMMITTED");
        comGate.fireAt(comSink, FAKE_RESOLVER, false, false, 30L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, 11, 64, 1, 0, proxy, 1, true, null, ~breakExtraMask);
        eq(comSink.lastEventFlags, WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND,
                "active fireAt with ~0x0C keeps creative and committed clear");

        // Passive EV_BLOCK_BREAK automatically sets EV_FLAG_COMMITTED across all 6 overloads.
        long c1Passive = WorldEventGate.packBlockPos(18, 64, 1);
        comGate.fire(comSink, FAKE_RESOLVER, false, true, 30L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, c1Passive, 0, proxy, 0, false, null);
        eq(comSink.lastEventFlags, WorldEventGate.EV_FLAG_COMMITTED,
                "passive 14-arg fire sets EV_FLAG_COMMITTED on EV_BLOCK_BREAK");

        comGate.fire(comSink, FAKE_RESOLVER, false, true, 30L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, c2, 0, proxy, 1, true, null, WorldEventGate.EV_FLAG_CREATIVE);
        eq(comSink.lastEventFlags,
                WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND | breakExtraMask,
                "passive 15-arg fire ORs EV_FLAG_COMMITTED with EV_FLAG_CREATIVE");

        comGate.fireAt(comSink, FAKE_RESOLVER, false, true, 30L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, 13, 64, 1, 0, proxy, 0, true, null);
        eq(comSink.lastEventFlags, WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_COMMITTED,
                "passive 16-arg fireAt sets EV_FLAG_COMMITTED on EV_BLOCK_BREAK");

        comGate.fireAt(comSink, FAKE_RESOLVER, false, true, 30L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, 14, 64, 1, 0, proxy, 0, false, null, ~breakExtraMask);
        eq(comSink.lastEventFlags, WorldEventGate.EV_FLAG_COMMITTED,
                "passive 17-arg fireAt sets EV_FLAG_COMMITTED and strips stray bits");

        comGate.fireWithDefId(comSink, false, true, 30L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, c5, 0, 42, 7, 1, false, null);
        eq(comSink.lastEventFlags, WorldEventGate.EV_FLAG_OFFHAND | WorldEventGate.EV_FLAG_COMMITTED,
                "passive 14-arg fireWithDefId sets EV_FLAG_COMMITTED on EV_BLOCK_BREAK");

        comGate.fireWithDefId(comSink, false, true, 30L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, c6, 0, 0, 99, 0, false, null, WorldEventGate.EV_FLAG_CREATIVE | (1 << 19));
        eq(comSink.lastEventFlags, breakExtraMask,
                "passive 15-arg fireWithDefId ORs EV_FLAG_COMMITTED, preserves creative, strips stray bits");
        eq(comSink.lastStateMeta, 0, "passive 15-arg fireWithDefId still normalizes vanilla stateMeta");

        // Passive flag does not bypass per-tick dedup for same (tick, player, pos).
        int hitsBeforeDup = comSink.flagCount;
        eq(comGate.fireWithDefId(comSink, false, false, 30L, WorldEventGate.EV_BLOCK_BREAK,
                0L, 0, c5, 0, 42, 7, 0, false, null, 0),
                0, "duplicate active break after passive committed break is deduplicated");
        eq(comSink.flagCount, hitsBeforeDup, "deduplicated break does not invoke sink");

        // Passive EV_BLOCK_BREAK is still suppressed during active player destroy and never sets committed on later active break.
        comGate.enterPlayerDestroy();
        eq(comGate.fireAt(comSink, FAKE_RESOLVER, false, true, 30L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, 17, 64, 1, 0, proxy, 0, false, null, WorldEventGate.EV_FLAG_COMMITTED),
                0, "passive break during active destroy is still suppressed");
        comGate.exitPlayerDestroy();
        comGate.fireAt(comSink, FAKE_RESOLVER, false, false, 30L, WorldEventGate.EV_BLOCK_BREAK,
                1L, 0, 17, 64, 1, 0, proxy, 0, false, null, 0);
        eq(comSink.lastEventFlags, 0, "active break after suppressed passive break has committed clear");

        // fromPassiveRemoval == true NEVER sets EV_FLAG_COMMITTED on non-break events (PLACE, INTERACT, etc.).
        for (int i = 0; i < nonBreakKinds.length; i++) {
            int kind = nonBreakKinds[i];
            comGate.fire(comSink, FAKE_RESOLVER, false, true, 31L, kind,
                    0L, 0, c0, 0, proxy, 0, false, null);
            eq(comSink.lastEventFlags, 0, "passive 14-arg fire strips committed on kind " + kind);
            comGate.fire(comSink, FAKE_RESOLVER, false, true, 31L, kind,
                    0L, 0, c1, 0, proxy, 1, true, null, -1);
            eq(comSink.lastEventFlags, WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND,
                    "passive 15-arg fire strips committed on kind " + kind);
            comGate.fireAt(comSink, FAKE_RESOLVER, false, true, 31L, kind,
                    0L, 0, 12, 64, 1, 0, proxy, 0, false, null);
            eq(comSink.lastEventFlags, 0, "passive 16-arg fireAt strips committed on kind " + kind);
            comGate.fireAt(comSink, FAKE_RESOLVER, false, true, 31L, kind,
                    0L, 0, 15, 64, 1, 0, proxy, 0, false, null, WorldEventGate.EV_FLAG_COMMITTED);
            eq(comSink.lastEventFlags, 0, "passive 17-arg fireAt strips committed on kind " + kind);
            comGate.fireWithDefId(comSink, false, true, 31L, kind,
                    0L, 0, c3, 0, 42, 7, 1, false, null);
            eq(comSink.lastEventFlags, WorldEventGate.EV_FLAG_OFFHAND,
                    "passive 14-arg fireWithDefId strips committed on kind " + kind);
            comGate.fireWithDefId(comSink, false, true, 31L, kind,
                    0L, 0, c4, 0, 42, 7, 0, true, null, breakExtraMask);
            eq(comSink.lastEventFlags, WorldEventGate.EV_FLAG_SNEAKING,
                    "passive 15-arg fireWithDefId strips committed on kind " + kind);
        }
        // Passive EV_BLOCK_PLACE 0 -> defId upgrade strips both EV_FLAG_CREATIVE and EV_FLAG_COMMITTED.
        comGate.fireWithDefId(comSink, false, true, 31L, WorldEventGate.EV_BLOCK_PLACE,
                0L, 0, c7, 0, 0, 0, 0, false, null, -1);
        eq(comSink.lastEventFlags, 0, "passive PLACE(0) strips creative and committed");
        comGate.fireWithDefId(comSink, false, true, 31L, WorldEventGate.EV_BLOCK_PLACE,
                0L, 0, c7, 0, 55, 2, 0, false, null, -1);
        eq(comSink.lastEventFlags, 0, "passive upgraded PLACE(55) strips creative and committed");
        eq(comSink.lastDefId, 55, "passive upgraded PLACE defId == 55");

        // Legacy 12-arg EventSink and lambda EventSink remain compatible via default 13-arg bridge.
        RecordingSink legacySink = new RecordingSink();
        legacySink.returnFlags = WorldEventGate.OUT_CANCEL_INTERACT;
        eq(gate.fire(legacySink, FAKE_RESOLVER, false, false, 11L, WorldEventGate.EV_BLOCK_BREAK,
                2L, 0, p1, 4, proxy, 1, true, tool, WorldEventGate.EV_FLAG_CREATIVE),
                WorldEventGate.OUT_CANCEL_INTERACT, "legacy sink receives fire(..., extraFlags)");
        eq(legacySink.count, 1, "legacy sink count == 1");
        check(legacySink.lastSneaking && legacySink.lastHand == 1 && legacySink.lastDefId == 42
                && legacySink.lastStateMeta == 7 && legacySink.lastHeld == tool,
                "legacy sink args intact");
        final int[] lambdaHits = { 0 };
        EventSink lambdaSink = (tick, kind, hook, player, dim, pos, face, hand, sneak, defId, meta, held) -> {
            lambdaHits[0]++;
            return 0;
        };
        gate.fireWithDefId(lambdaSink, false, false, 11L, WorldEventGate.EV_BLOCK_BREAK,
                2L, 0, p3, 0, 42, 0, 0, false, null, WorldEventGate.EV_FLAG_CREATIVE);
        eq(lambdaHits[0], 1, "lambda EventSink remains valid SAM");
    }

    // -----------------------------------------------------------------------
    // ComponentInternBridge tests
    // -----------------------------------------------------------------------

    private static void testXxh64Vectors() {
        eq(ComponentInternBridge.xxh64(""), 0xEF46DB3751D8E999L, "xxh64 empty");
        eq(ComponentInternBridge.xxh64("a"), 0xD24EC4F1A98C6E5BL, "xxh64 'a'");
        // Canonical XXH64 reference vector (>= 32 bytes, tests 4-lane stripe loop).
        String rep = "Nobody inspects the spammish repetition";
        eq(ComponentInternBridge.xxh64(rep), 0xFBCEA83C8A378BF1L, "xxh64 39-byte vector");

        byte[] padded = ("XXX" + rep + "YYY").getBytes(StandardCharsets.UTF_8);
        eq(ComponentInternBridge.xxh64(padded, 3, rep.length(), 0L), 0xFBCEA83C8A378BF1L, "xxh64 slice parity");
        check(ComponentInternBridge.xxh64(padded, 3, rep.length(), 1L) != 0xFBCEA83C8A378BF1L, "xxh64 seed alters hash");

        // Bounds checks on xxh64 slice overload (prevent signed int overflow).
        boolean threwNpe = false;
        try {
            ComponentInternBridge.xxh64(null, 0, 0, 0L);
        } catch (NullPointerException expected) {
            threwNpe = true;
        }
        check(threwNpe, "xxh64(null, ...) throws NPE");
        int[][] badSlices = {
            { Integer.MAX_VALUE, 1 }, { Integer.MAX_VALUE - 1, 0 }, { Integer.MAX_VALUE - 7, 8 },
            { -1, 1 }, { 0, -1 }, { padded.length + 1, 0 }, { padded.length, 1 }
        };
        for (int i = 0; i < badSlices.length; i++) {
            boolean threwOob = false;
            try {
                ComponentInternBridge.xxh64(padded, badSlices[i][0], badSlices[i][1], 0L);
            } catch (IndexOutOfBoundsException expected) {
                threwOob = true;
            }
            check(threwOob, "xxh64 rejects bad slice (" + badSlices[i][0] + "," + badSlices[i][1] + ")");
        }

        // Tail-length parity across 0..64 bytes at non-zero offsets and empty tail slice.
        eq(ComponentInternBridge.xxh64(padded, padded.length, 0, 0L), 0xEF46DB3751D8E999L, "xxh64 empty end slice");
        byte[] sample = new byte[96];
        for (int i = 0; i < sample.length; i++) {
            sample[i] = (byte) (i * 31 + 7);
        }
        int[] offsets = { 0, 1, 3, 7, 8, 15, 16, 31 };
        for (int oi = 0; oi < offsets.length; oi++) {
            int off = offsets[oi];
            for (int len = 0; len <= 64; len++) {
                byte[] copy = Arrays.copyOfRange(sample, off, off + len);
                eq(ComponentInternBridge.xxh64(sample, off, len, 0x1234L),
                        ComponentInternBridge.xxh64(copy, 0, len, 0x1234L),
                        "xxh64 slice parity off=" + off + " len=" + len);
            }
        }
    }

    private static void testHostDiagRingOverflowGuards() {
        eq(HostDiagRing.nextIndex(0, 1), 0, "HostDiagRing.nextIndex wraps cap=1");
        eq(HostDiagRing.nextIndex(2, 3), 0, "HostDiagRing.nextIndex wraps cap=3");
        eq(HostDiagRing.nextIndex(1, 3), 2, "HostDiagRing.nextIndex advances");
        eq(HostDiagRing.nextIndex(Integer.MAX_VALUE - 2, Integer.MAX_VALUE), Integer.MAX_VALUE - 1,
                "HostDiagRing.nextIndex near INT_MAX");
        eq(HostDiagRing.nextIndex(Integer.MAX_VALUE - 1, Integer.MAX_VALUE), 0,
                "HostDiagRing.nextIndex wraps at INT_MAX without negative overflow");

        eq(HostDiagRing.estimateJsonCapacity(0), 128, "estimateJsonCapacity(0) == 128");
        eq(HostDiagRing.estimateJsonCapacity(-10), 128, "estimateJsonCapacity(-10) == 128");
        eq(HostDiagRing.estimateJsonCapacity(10), 128 + 960, "estimateJsonCapacity(10)");
        eq(HostDiagRing.estimateJsonCapacity(30_000_000), HostDiagRing.MAX_INITIAL_JSON_CAPACITY,
                "estimateJsonCapacity caps int-overflowing count");
        eq(HostDiagRing.estimateJsonCapacity(Integer.MAX_VALUE), HostDiagRing.MAX_INITIAL_JSON_CAPACITY,
                "estimateJsonCapacity caps Integer.MAX_VALUE");

        // Wrapped ring snapshotSince and toJsonSince preserve order and advance index past skipped entries.
        HostDiagRing ring = new HostDiagRing(4, 0L, () -> 1000L, () -> 1000L);
        for (int i = 1; i <= 10; i++) {
            ring.info("C" + i, "msg" + i);
        }
        List<HostDiagRing.Entry> snap = ring.snapshotSince(9L);
        eq(snap.size(), 2, "wrapped snapshotSince returns 2 newest entries");
        check("C9".equals(snap.get(0).code()) && "C10".equals(snap.get(1).code()),
                "wrapped snapshotSince preserves oldest-to-newest order");
        String json = ring.toJsonSince(9L);
        check(!json.contains("C7") && !json.contains("C8")
                && json.indexOf("C9") > 0 && json.indexOf("C10") > json.indexOf("C9"),
                "wrapped toJsonSince skips older entries and preserves order");
    }

    private static String repeatCharForDiag(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static void testHostDiagRingOversizedDedupe() {
        final long[] monoNs = new long[] { 1_000_000L };
        HostDiagRing ring = new HostDiagRing(32, 5_000L, () -> 10_000L, () -> monoNs[0]);

        String prefix4096 = repeatCharForDiag('a', 4096);
        String msgA = prefix4096 + "A";
        String msgB = prefix4096 + "B";

        check(ring.info("OVER", msgA), "first oversized message A recorded");
        check(ring.info("OVER", msgB), "distinct oversized message B recorded instead of suppressed");
        eq(ring.size(), 2, "both distinct oversized messages retained");
        eq(ring.totalRecorded(), 2L, "totalRecorded == 2 for distinct oversized messages");
        eq(ring.totalSuppressed(), 0L, "totalSuppressed == 0 for distinct oversized messages");

        List<HostDiagRing.Entry> snap = ring.snapshot();
        eq(snap.get(0).message().length(), 4096, "displayed message A remains capped at 4096 chars");
        eq(snap.get(1).message().length(), 4096, "displayed message B remains capped at 4096 chars");
        check(snap.get(0).message().endsWith("...") && snap.get(1).message().endsWith("..."),
                "displayed oversized messages end with ellipsis");

        // Exact repeat within window is still deduplicated against A only.
        check(!ring.info("OVER", msgA), "exact repeat of oversized message A suppressed");
        eq(ring.totalSuppressed(), 1L, "totalSuppressed == 1 after repeat");
        snap = ring.snapshot();
        eq(snap.get(0).suppressed(), 1L, "entry A suppressed count incremented");
        eq(snap.get(1).suppressed(), 0L, "entry B suppressed count unchanged");

        // Exact-length message ending in "..." does not collide with a truncated longer message.
        String exactEllipsis = repeatCharForDiag('e', 4093) + "...";
        String longerSamePrefix = repeatCharForDiag('e', 4097);
        check(ring.info("ELL", exactEllipsis), "exact 4096 message ending in ellipsis recorded");
        check(ring.info("ELL", longerSamePrefix), "4097 message truncating to same prefix recorded separately");

        // Differences beyond multiple 1024-char fingerprint chunks are still distinguished.
        String longTailPrefix = repeatCharForDiag('x', 4096 + 3000);
        check(ring.info("TAIL", longTailPrefix + "1"), "long-tail message 1 recorded");
        check(ring.info("TAIL", longTailPrefix + "2"), "long-tail message 2 recorded");
        check(!ring.info("TAIL", longTailPrefix + "1"), "long-tail message 1 repeat suppressed");

        // Oversized codes sharing the same truncated prefix are also distinguished.
        String codePrefix = repeatCharForDiag('C', 4096);
        check(ring.info(codePrefix + "1", "same"), "oversized code 1 recorded");
        check(ring.info(codePrefix + "2", "same"), "oversized code 2 recorded");
        check(!ring.info(codePrefix + "1", "same"), "oversized code 1 repeat suppressed");
        List<HostDiagRing.Entry> afterCodes = ring.snapshot();
        HostDiagRing.Entry lastCodeEntry = afterCodes.get(afterCodes.size() - 1);
        eq(lastCodeEntry.code().length(), 4096, "displayed oversized code remains capped at 4096 chars");
        check(lastCodeEntry.code().endsWith("..."), "displayed oversized code ends with ellipsis");

        // Surrogate-pair truncation (cut at 4092 -> displayed length 4095) still distinguishes tails.
        String surPrefix = repeatCharForDiag('s', 4092);
        check(ring.info("SUR", surPrefix + "\uD83D\uDE00AAA"), "surrogate boundary message 1 recorded");
        check(ring.info("SUR", surPrefix + "\uD83D\uDE01AAA"), "surrogate boundary message 2 recorded");
        List<HostDiagRing.Entry> afterSur = ring.snapshot();
        eq(afterSur.get(afterSur.size() - 1).message().length(), 4095,
                "surrogate-boundary displayed message truncated to 4095 chars");

        // Distinct unpaired surrogates past truncation stay distinct (raw UTF-16 code units hashed).
        check(ring.info("UNP", repeatCharForDiag('u', 4096) + "\uD800"), "unpaired surrogate D800 recorded");
        check(ring.info("UNP", repeatCharForDiag('u', 4096) + "\uD801"), "unpaired surrogate D801 recorded");

        // Advancing past the deduplication window records the oversized message again.
        monoNs[0] += 5_000_000_000L;
        check(ring.info("OVER", msgA), "oversized message A recorded again after window expires");
    }

    private static void testMcp1EmptyAndByteParity() {
        byte[] empty = ComponentInternBridge.emptyPatchBytes();
        byte[] expectedEmpty = { 0x4D, 0x43, 0x50, 0x31, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00 };
        check(Arrays.equals(empty, expectedEmpty), "empty MCP1 matches exact 12 bytes");
        check(ComponentInternBridge.isEmptyCanonicalPatch(empty, 0, empty.length), "isEmptyCanonicalPatch true");
        check(ComponentInternBridge.isValidCanonicalPatch(empty, 0, empty.length), "empty MCP1 is valid");

        byte[] fromNull = ComponentInternBridge.encodePatchChecked(null);
        check(Arrays.equals(fromNull, expectedEmpty), "encodePatchChecked(null) -> empty MCP1");

        // Mutating returned empty copy must not affect subsequent calls.
        empty[0] = 0;
        check(Arrays.equals(ComponentInternBridge.emptyPatchBytes(), expectedEmpty), "empty copy is defensive");

        // Single-entry MCP1 byte-level inspection.
        byte[] dmgPayload = ComponentInternBridge.encodeI32Payload(123);
        byte[] encoded = ComponentInternBridge.encodePatchChecked(
                Collections.singletonList(ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, dmgPayload)));
        check(encoded != null, "single-entry encode succeeded");
        byte[] keyBytes = ComponentInternBridge.KEY_DAMAGE.getBytes(StandardCharsets.UTF_8);
        eq(encoded.length, 12 + 16 + keyBytes.length + 4, "single-entry total byte length");

        ByteBuffer bb = ByteBuffer.wrap(encoded).order(ByteOrder.LITTLE_ENDIAN);
        eq(bb.getInt(0), 0x3150434D, "MCP1 magic");
        eq(bb.getShort(4) & 0xFFFF, 1, "MCP1 version 1");
        eq(bb.getShort(6) & 0xFFFF, 0, "MCP1 flags 0");
        eq(bb.getInt(8), 1, "MCP1 entry count 1");
        eq(bb.getLong(12), ComponentInternBridge.xxh64(ComponentInternBridge.KEY_DAMAGE), "entry key_hash");
        eq(bb.getShort(20) & 0xFFFF, keyBytes.length, "entry key_len");
        eq(bb.get(22) & 0xFF, 0, "entry flags 0");
        eq(bb.get(23) & 0xFF, 0, "entry reserved 0");
        eq(bb.getInt(24), 4, "entry payload_len 4");
        check(Arrays.equals(Arrays.copyOfRange(encoded, 28, 28 + keyBytes.length), keyBytes), "entry key bytes");
        eq(bb.getInt(28 + keyBytes.length), 123, "entry payload value 123");
    }

    private static void testMcp1OrderIndependenceAndUnsignedHashSort() {
        ComponentEntry e1 = ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE,
                ComponentInternBridge.encodeI32Payload(45));
        ComponentEntry e2 = ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_NAME,
                "Starforged".getBytes(StandardCharsets.UTF_8));
        ComponentEntry e3 = ComponentEntry.present(ComponentInternBridge.KEY_ENCHANTMENTS,
                ComponentInternBridge.encodeEnchantmentsPayload(Arrays.asList(
                        EnchantmentEntry.named("minecraft:unbreaking", 3),
                        EnchantmentEntry.named("minecraft:efficiency", 5))));
        ComponentEntry e4 = ComponentEntry.present(ComponentInternBridge.KEY_LORE,
                ComponentInternBridge.encodeLorePayload(Arrays.asList("Line A", "Line B")));

        byte[] pA = ComponentInternBridge.encodePatchChecked(Arrays.asList(e1, e2, e3, e4));
        byte[] pB = ComponentInternBridge.encodePatchChecked(Arrays.asList(e4, e3, e2, e1));
        byte[] pC = ComponentInternBridge.encodePatchChecked(Arrays.asList(e3, e1, e4, e2));
        check(Arrays.equals(pA, pB) && Arrays.equals(pB, pC), "MCP1 bytes identical across permutations");
        check(ComponentInternBridge.isValidCanonicalPatch(pA, 0, pA.length), "permuted MCP1 valid");

        // Verify entries are strictly sorted by UNSIGNED u64 xxh64(key_id, 0).
        // Confirm our key set spans both sign bits (negative signed long > positive signed long as u64).
        String highKey = null;
        String lowKey = null;
        for (int i = 0; i < 64 && (highKey == null || lowKey == null); i++) {
            String k = "marrow:k" + i;
            long h = ComponentInternBridge.xxh64(k);
            if (h < 0L) {
                highKey = k;
            } else {
                lowKey = k;
            }
        }
        check(highKey != null && lowKey != null, "found keys with opposite sign bit in xxh64");
        byte[] pair = ComponentInternBridge.encodePatchChecked(Arrays.asList(
                ComponentEntry.present(highKey, new byte[] { 1 }),
                ComponentEntry.present(lowKey, new byte[] { 2 })));
        List<ComponentEntry> decoded = ComponentInternBridge.decodePatch(pair, 0, pair.length);
        check(decoded != null && decoded.size() == 2, "decoded 2 entries");
        check(decoded.get(0).keyId().equals(lowKey) && decoded.get(1).keyId().equals(highKey),
                "unsigned u64 hash sort places positive-signed hash before negative-signed hash");

        // Verify identical intern meta_id regardless of input order.
        ComponentInternBridge bridge = new ComponentInternBridge();
        int idA = bridge.internPatch(Arrays.asList(e1, e2, e3, e4));
        int idB = bridge.internPatch(Arrays.asList(e4, e2, e1, e3));
        eq(idA, idB, "internPatch order-independent meta_id");
        eq(bridge.refCount(idA), 2, "refCount incremented on duplicate intern");
    }

    private static void testMcp1DeduplicationTombstoneAndValidation() {
        // Last-write-wins deduplication, empty key dropped, removed clears payload.
        byte[] encoded = ComponentInternBridge.encodePatchChecked(Arrays.asList(
                ComponentEntry.present("", new byte[] { 9 }),
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(10)),
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(99)),
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_NAME, "old".getBytes(StandardCharsets.UTF_8)),
                ComponentEntry.removed(ComponentInternBridge.KEY_CUSTOM_NAME)));
        List<ComponentEntry> decoded = ComponentInternBridge.decodePatch(encoded, 0, encoded.length);
        check(decoded != null && decoded.size() == 2, "empty key dropped and duplicate collapsed");
        boolean sawDamage = false;
        boolean sawRemovedName = false;
        for (ComponentEntry e : decoded) {
            if (e.keyId().equals(ComponentInternBridge.KEY_DAMAGE)) {
                sawDamage = !e.isRemoved() && Integer.valueOf(99).equals(ComponentInternBridge.decodeI32Payload(e.payload()));
            } else if (e.keyId().equals(ComponentInternBridge.KEY_CUSTOM_NAME)) {
                sawRemovedName = e.isRemoved() && e.payload().length == 0;
            }
        }
        check(sawDamage && sawRemovedName, "last-write-wins and removed tombstone verified");

        // Only empty keys -> canonical 12-byte empty patch.
        byte[] onlyEmpty = ComponentInternBridge.encodePatchChecked(
                Collections.singletonList(ComponentEntry.present("", new byte[] { 1 })));
        check(ComponentInternBridge.isEmptyCanonicalPatch(onlyEmpty, 0, onlyEmpty.length), "only-empty -> empty MCP1");

        // Lone UTF-16 surrogate rejected by encoder.
        check(ComponentInternBridge.encodePatchChecked(
                Collections.singletonList(ComponentEntry.present("bad\uD800key", new byte[0]))) == null,
                "lone surrogate rejected");

        byte[] longestKey = new byte[ComponentInternBridge.MAX_KEY_BYTES];
        Arrays.fill(longestKey, (byte) 'k');
        String longest = new String(longestKey, StandardCharsets.UTF_8);
        byte[] withLongestKey = ComponentInternBridge.encodePatchChecked(
                Collections.singletonList(ComponentEntry.removed(longest)));
        check(ComponentInternBridge.isValidCanonicalPatch(withLongestKey, 0, withLongestKey.length),
                "a key of MAX_KEY_BYTES is allowed");
        check(ComponentInternBridge.encodePatchChecked(
                Collections.singletonList(ComponentEntry.removed(longest + "k"))) == null,
                "a key over MAX_KEY_BYTES is refused");

        // Truncated header.
        check(!ComponentInternBridge.isValidCanonicalPatch(new byte[11], 0, 11), "reject len 11");

        // Bad magic, version, flags.
        byte[] badMagic = ComponentInternBridge.emptyPatchBytes();
        badMagic[0] = 0;
        check(!ComponentInternBridge.isValidCanonicalPatch(badMagic, 0, badMagic.length), "reject bad magic");
        byte[] badVer = ComponentInternBridge.emptyPatchBytes();
        badVer[4] = 2;
        check(!ComponentInternBridge.isValidCanonicalPatch(badVer, 0, badVer.length), "reject bad version");
        byte[] badFlags = ComponentInternBridge.emptyPatchBytes();
        badFlags[6] = 1;
        check(!ComponentInternBridge.isValidCanonicalPatch(badFlags, 0, badFlags.length), "reject non-zero header flags");

        // Allocation bomb entry count (0xFFFFFFFF).
        byte[] bomb = ComponentInternBridge.emptyPatchBytes();
        ComponentInternBridge.putI32Le(bomb, 8, 0xFFFFFFFF);
        check(!ComponentInternBridge.isValidCanonicalPatch(bomb, 0, bomb.length), "reject entry count bomb");

        // Build valid 1-entry base ("a" -> [0x42]) for mutation checks.
        byte[] valid = ComponentInternBridge.encodePatchChecked(
                Collections.singletonList(ComponentEntry.present("a", new byte[] { 0x42 })));
        check(ComponentInternBridge.isValidCanonicalPatch(valid, 0, valid.length), "base valid");

        // Forged key_hash.
        byte[] forged = Arrays.copyOf(valid, valid.length);
        forged[12] ^= 0x01;
        check(!ComponentInternBridge.isValidCanonicalPatch(forged, 0, forged.length), "reject forged key_hash");

        // Reserved entry flag bit 0x02.
        byte[] badEflag = Arrays.copyOf(valid, valid.length);
        badEflag[22] = 0x02;
        check(!ComponentInternBridge.isValidCanonicalPatch(badEflag, 0, badEflag.length), "reject reserved eflag");

        // Non-zero reserved byte.
        byte[] badResv = Arrays.copyOf(valid, valid.length);
        badResv[23] = 0x01;
        check(!ComponentInternBridge.isValidCanonicalPatch(badResv, 0, badResv.length), "reject non-zero reserved byte");

        // Removed flag with non-empty payload.
        byte[] remWithPayload = Arrays.copyOf(valid, valid.length);
        remWithPayload[22] = 0x01;
        check(!ComponentInternBridge.isValidCanonicalPatch(remWithPayload, 0, remWithPayload.length),
                "reject removed entry with non-empty payload");

        // Trailing byte.
        byte[] trailing = Arrays.copyOf(valid, valid.length + 1);
        check(!ComponentInternBridge.isValidCanonicalPatch(trailing, 0, trailing.length), "reject trailing byte");

        // Payload length bomb.
        byte[] pbomb = Arrays.copyOf(valid, valid.length);
        ComponentInternBridge.putI32Le(pbomb, 24, 0x7FFFFFFF);
        check(!ComponentInternBridge.isValidCanonicalPatch(pbomb, 0, pbomb.length), "reject payload_len overflow");

        for (byte[] bk : Utf8Samples.MALFORMED) {
            byte[] buf = new byte[12 + 16 + bk.length];
            ComponentInternBridge.putI32Le(buf, 0, ComponentInternBridge.PATCH_MAGIC);
            ComponentInternBridge.putU16Le(buf, 4, 1);
            ComponentInternBridge.putI32Le(buf, 8, 1);
            ComponentInternBridge.putI64Le(buf, 12, ComponentInternBridge.xxh64(bk, 0, bk.length, 0L));
            ComponentInternBridge.putU16Le(buf, 20, bk.length);
            System.arraycopy(bk, 0, buf, 28, bk.length);
            check(!ComponentInternBridge.isValidCanonicalPatch(buf, 0, buf.length), "reject key bytes " + Arrays.toString(bk));
        }

        // Unsorted keys rejected.
        long ha = ComponentInternBridge.xxh64("a");
        long hb = ComponentInternBridge.xxh64("b");
        byte firstByte = Long.compareUnsigned(ha, hb) > 0 ? (byte) 'a' : (byte) 'b';
        byte secondByte = firstByte == 'a' ? (byte) 'b' : (byte) 'a';
        byte[] unsorted = new byte[12 + 2 * 17];
        ComponentInternBridge.putI32Le(unsorted, 0, ComponentInternBridge.PATCH_MAGIC);
        ComponentInternBridge.putU16Le(unsorted, 4, 1);
        ComponentInternBridge.putI32Le(unsorted, 8, 2);
        ComponentInternBridge.putI64Le(unsorted, 12, ComponentInternBridge.xxh64(new byte[] { firstByte }, 0, 1, 0L));
        ComponentInternBridge.putU16Le(unsorted, 20, 1);
        unsorted[28] = firstByte;
        ComponentInternBridge.putI64Le(unsorted, 29, ComponentInternBridge.xxh64(new byte[] { secondByte }, 0, 1, 0L));
        ComponentInternBridge.putU16Le(unsorted, 37, 1);
        unsorted[45] = secondByte;
        check(!ComponentInternBridge.isValidCanonicalPatch(unsorted, 0, unsorted.length), "reject unsorted keys");
    }

    private static void testTypedPayloadHelpers() {
        eq(ComponentInternBridge.decodeI32Payload(ComponentInternBridge.encodeI32Payload(-42)).intValue(), -42, "i32 round-trip");
        check(ComponentInternBridge.decodeI32Payload(new byte[3]) == null, "i32 short rejected");

        check(Boolean.TRUE.equals(ComponentInternBridge.decodeBoolPayload(ComponentInternBridge.encodeBoolPayload(true))), "bool true");
        check(Boolean.FALSE.equals(ComponentInternBridge.decodeBoolPayload(ComponentInternBridge.encodeBoolPayload(false))), "bool false");
        check(Boolean.TRUE.equals(ComponentInternBridge.decodeBoolPayload(new byte[0])), "bool empty -> true");
        check(ComponentInternBridge.decodeBoolPayload(new byte[2]) == null, "bool len 2 rejected");

        List<String> lore = Arrays.asList("First line", "", "Third line");
        byte[] loreBytes = ComponentInternBridge.encodeLorePayload(lore);
        check(lore.equals(ComponentInternBridge.decodeLorePayload(loreBytes)), "lore round-trip");

        char[] chars = new char[ComponentInternBridge.MAX_PAYLOAD_BYTES - 8];
        Arrays.fill(chars, 'x');
        String fullLine = new String(chars);
        byte[] fullLore = ComponentInternBridge.encodeLorePayload(Collections.singletonList(fullLine));
        check(fullLore != null && Collections.singletonList(fullLine).equals(
                ComponentInternBridge.decodeLorePayload(fullLore)), "lore may fill the payload limit exactly");
        check(ComponentInternBridge.encodeLorePayload(Collections.singletonList(fullLine + "x")) == null,
                "lore one byte over the payload limit is refused");
        check(ComponentInternBridge.encodeEnchantmentsPayload(
                Collections.singletonList(EnchantmentEntry.named("bad\uD800id", 1))) == null,
                "enchantment id with a lone surrogate is refused");

        // Enchantment ordering: numeric before named, sorted by id then level.
        List<EnchantmentEntry> eFwd = Arrays.asList(
                EnchantmentEntry.named("minecraft:unbreaking", 3),
                EnchantmentEntry.numeric(32, 5),
                EnchantmentEntry.named("minecraft:efficiency", 5),
                EnchantmentEntry.numeric(16, 4));
        List<EnchantmentEntry> eRev = new ArrayList<EnchantmentEntry>(eFwd);
        Collections.reverse(eRev);
        byte[] eb1 = ComponentInternBridge.encodeEnchantmentsPayload(eFwd);
        byte[] eb2 = ComponentInternBridge.encodeEnchantmentsPayload(eRev);
        check(Arrays.equals(eb1, eb2), "enchantment payload order-independent");
        List<EnchantmentEntry> eDec = ComponentInternBridge.decodeEnchantmentsPayload(eb1);
        check(eDec != null && eDec.size() == 4
                && !eDec.get(0).isNamed() && eDec.get(0).numericId() == 16
                && !eDec.get(1).isNamed() && eDec.get(1).numericId() == 32
                && eDec.get(2).isNamed() && eDec.get(2).namedId().equals("minecraft:efficiency")
                && eDec.get(3).isNamed() && eDec.get(3).namedId().equals("minecraft:unbreaking"),
                "enchantment canonical sort order");
    }

    private static void testMcd1DeltaParityAndCorruption() {
        byte[] canon = ComponentInternBridge.encodePatchChecked(
                Collections.singletonList(ComponentEntry.present(
                        ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(17))));

        // Tiny output buffer stays untouched.
        byte[] tiny = new byte[8];
        Arrays.fill(tiny, (byte) 0xAA);
        eq(ComponentInternBridge.encodeInternDelta(7, canon, 0, canon.length, tiny, 0), 0, "tiny delta buffer rejected");
        eq(tiny[0] & 0xFF, 0xAA, "tiny delta buffer untouched");

        byte[] frame = new byte[256];
        eq(ComponentInternBridge.encodeInternDelta(0, canon, 0, canon.length, frame, 0), 0, "META_ID_EMPTY rejected");
        eq(ComponentInternBridge.encodeInternDelta(0xFFFFFFFF, canon, 0, canon.length, frame, 0), 0, "0xFFFFFFFF rejected");
        byte[] empty = ComponentInternBridge.emptyPatchBytes();
        eq(ComponentInternBridge.encodeInternDelta(7, empty, 0, empty.length, frame, 0), 0, "empty patch rejected");

        int written = ComponentInternBridge.encodeInternDelta(7, canon, 0, canon.length, frame, 4);
        eq(written, ComponentInternBridge.DELTA_HEADER_BYTES + canon.length, "MCD1 exact length");

        ByteBuffer bb = ByteBuffer.wrap(frame, 4, written).slice().order(ByteOrder.LITTLE_ENDIAN);
        eq(bb.getInt(0), 0x3144434D, "MCD1 magic");
        eq(bb.getShort(4) & 0xFFFF, 1, "MCD1 version");
        eq(bb.getShort(6) & 0xFFFF, 0, "MCD1 flags");
        eq(bb.getInt(8), 7, "MCD1 meta_id");
        eq(bb.getInt(12), canon.length, "MCD1 payload_len");
        eq(bb.getLong(16), ComponentInternBridge.xxh64(canon, 0, canon.length, 0L), "MCD1 xxh64 checksum");

        DecodedDelta dec = ComponentInternBridge.decodeInternDelta(frame, 4, written);
        check(dec != null && dec.metaId() == 7 && dec.payloadOffset() == 28 && dec.payloadLength() == canon.length,
                "MCD1 decode slice parity");

        // In-place overlapping buffers (including offset 0) must preserve payload bytes.
        check(canon.length > ComponentInternBridge.DELTA_HEADER_BYTES, "MCD1 test payload exceeds header length");
        byte[] refFrame = Arrays.copyOfRange(frame, 4, 4 + written);
        int[][] overlapPairs = new int[][] {
                { 0, 0 }, { 4, 0 }, { 0, 4 },
                { ComponentInternBridge.DELTA_HEADER_BYTES, 0 },
                { ComponentInternBridge.DELTA_HEADER_BYTES + 4, 4 }
        };
        for (int i = 0; i < overlapPairs.length; i++) {
            int cOff = overlapPairs[i][0];
            int oOff = overlapPairs[i][1];
            byte[] shared = new byte[Math.max(cOff + canon.length, oOff + written) + 8];
            Arrays.fill(shared, (byte) 0x5A);
            System.arraycopy(canon, 0, shared, cOff, canon.length);
            int ow = ComponentInternBridge.encodeInternDelta(7, shared, cOff, canon.length, shared, oOff);
            eq(ow, written, "MCD1 overlap length cOff=" + cOff + " oOff=" + oOff);
            check(Arrays.equals(Arrays.copyOfRange(shared, oOff, oOff + ow), refFrame),
                    "MCD1 overlap bytes match reference cOff=" + cOff + " oOff=" + oOff);
            DecodedDelta odec = ComponentInternBridge.decodeInternDelta(shared, oOff, ow);
            check(odec != null && odec.metaId() == 7 && odec.payloadLength() == canon.length,
                    "MCD1 overlap decodes cleanly cOff=" + cOff + " oOff=" + oOff);
        }

        // Bit flip in payload fails xxh64 check.
        frame[4 + ComponentInternBridge.DELTA_HEADER_BYTES + 1] ^= 0x01;
        check(ComponentInternBridge.decodeInternDelta(frame, 4, written) == null, "MCD1 bit flip rejected");
        frame[4 + ComponentInternBridge.DELTA_HEADER_BYTES + 1] ^= 0x01;

        // Trailing byte and truncation rejected.
        check(ComponentInternBridge.decodeInternDelta(frame, 4, written + 1) == null, "MCD1 trailing byte rejected");
        check(ComponentInternBridge.decodeInternDelta(frame, 4, written - 1) == null, "MCD1 truncation rejected");

        // Non-zero flags rejected.
        frame[4 + 6] = 1;
        check(ComponentInternBridge.decodeInternDelta(frame, 4, written) == null, "MCD1 non-zero flags rejected");
        frame[4 + 6] = 0;

        // Boundary checks for JVM vs Blood meta_id ranges.
        check(!ComponentInternBridge.isJvmMetaId(0) && !ComponentInternBridge.isBloodMetaId(0), "0 neither JVM nor Blood");
        check(ComponentInternBridge.isJvmMetaId(1) && ComponentInternBridge.isJvmMetaId(0x7FFFFFFF), "JVM range ends");
        check(!ComponentInternBridge.isJvmMetaId(0x80000000), "0x80000000 not JVM");
        check(ComponentInternBridge.isBloodMetaId(0x80000000) && ComponentInternBridge.isBloodMetaId(0xFFFFFFFE), "Blood range ends");
        check(!ComponentInternBridge.isBloodMetaId(0xFFFFFFFF), "0xFFFFFFFF not Blood");

        // Blood-originated high-bit meta_id (0x80000001) round-trips cleanly.
        int bloodId = 0x80000001;
        int bw = ComponentInternBridge.encodeInternDelta(bloodId, canon, 0, canon.length, frame, 0);
        check(bw > 0, "Blood meta_id MCD1 encode succeeded");
        ComponentInternBridge receiver = new ComponentInternBridge();
        eq(receiver.applyInternDelta(frame, 0, bw), bloodId, "Blood meta_id MCD1 applied");
        check(Arrays.equals(receiver.lookupBytes(bloodId), canon), "Blood meta_id lookup matches");
        eq(receiver.lookupIdByBytes(canon, 0, canon.length), bloodId, "lookupIdByBytes matches");
        eq(receiver.lookupHash(bloodId).longValue(), ComponentInternBridge.xxh64(canon, 0, canon.length, 0L), "lookupHash matches");
        byte[] reencoded = new byte[256];
        int rw = receiver.encodeInternDeltaForId(bloodId, reencoded, 0);
        eq(rw, bw, "encodeInternDeltaForId length matches");
        check(Arrays.equals(Arrays.copyOf(reencoded, rw), Arrays.copyOf(frame, bw)), "encodeInternDeltaForId byte-identical");
        eq(receiver.encodeInternDeltaForId(0, reencoded, 0), 0, "encodeInternDeltaForId rejects META_ID_EMPTY");
        eq(receiver.encodeInternDeltaForId(99999, reencoded, 0), 0, "encodeInternDeltaForId rejects unknown");

        // META_ID_EMPTY and invalid patch contracts.
        eq(receiver.internCanonical(null), 0, "intern null -> 0");
        eq(receiver.internCanonical(new byte[0]), 0, "intern empty -> 0");
        eq(receiver.internCanonical(empty), 0, "intern empty MCP1 -> 0");
        eq(receiver.internCanonical(new byte[] { 1, 2, 3 }), ComponentInternBridge.META_ID_INVALID, "intern invalid -> INVALID");
        check(receiver.contains(0) && receiver.retain(0) && !receiver.release(0), "META_ID_EMPTY lifecycle");
        eq(receiver.refCount(0), 0, "META_ID_EMPTY refCount == 0");
        eq(receiver.lookupHash(0).longValue(), ComponentInternBridge.EMPTY_PATCH_HASH, "META_ID_EMPTY hash");
    }

    private static final class MockItemStack {
        final long itemHash;
        final int count;
        final int damage;
        final String customName;
        final List<EnchantmentEntry> enchantments;
        final List<String> lore;

        MockItemStack(
                long itemHash,
                int count,
                int damage,
                String customName,
                List<EnchantmentEntry> enchantments,
                List<String> lore) {
            this.itemHash = itemHash;
            this.count = count;
            this.damage = damage;
            this.customName = customName;
            this.enchantments = enchantments == null ? Collections.<EnchantmentEntry>emptyList() : enchantments;
            this.lore = lore == null ? Collections.<String>emptyList() : lore;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof MockItemStack)) {
                return false;
            }
            MockItemStack other = (MockItemStack) o;
            return itemHash == other.itemHash
                    && count == other.count
                    && damage == other.damage
                    && Objects.equals(customName, other.customName)
                    && enchantments.equals(other.enchantments)
                    && lore.equals(other.lore);
        }

        @Override
        public int hashCode() {
            return Objects.hash(Long.valueOf(itemHash), Integer.valueOf(count), Integer.valueOf(damage),
                    customName, enchantments, lore);
        }
    }

    private static final class MockStackSerializer implements StackSerializer<MockItemStack> {
        int decodeCalls;

        @Override
        public byte[] encodeComponents(MockItemStack stack) {
            List<ComponentEntry> entries = new ArrayList<ComponentEntry>();
            if (stack.damage != 0) {
                entries.add(ComponentEntry.present(
                        ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(stack.damage)));
            }
            if (stack.customName != null) {
                entries.add(ComponentEntry.present(
                        ComponentInternBridge.KEY_CUSTOM_NAME, stack.customName.getBytes(StandardCharsets.UTF_8)));
            }
            if (!stack.enchantments.isEmpty()) {
                entries.add(ComponentEntry.present(
                        ComponentInternBridge.KEY_ENCHANTMENTS,
                        ComponentInternBridge.encodeEnchantmentsPayload(stack.enchantments)));
            }
            if (!stack.lore.isEmpty()) {
                entries.add(ComponentEntry.present(
                        ComponentInternBridge.KEY_LORE, ComponentInternBridge.encodeLorePayload(stack.lore)));
            }
            return ComponentInternBridge.encodePatchChecked(entries);
        }

        @Override
        public MockItemStack decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
            decodeCalls++;
            List<ComponentEntry> entries = ComponentInternBridge.decodePatch(canonicalMcp1, 0, canonicalMcp1.length);
            if (entries == null) {
                return null;
            }
            int damage = 0;
            String name = null;
            List<EnchantmentEntry> enchs = Collections.emptyList();
            List<String> lore = Collections.emptyList();
            for (ComponentEntry e : entries) {
                if (e.isRemoved()) {
                    continue;
                }
                if (ComponentInternBridge.KEY_DAMAGE.equals(e.keyId())) {
                    damage = ComponentInternBridge.decodeI32Payload(e.payload()).intValue();
                } else if (ComponentInternBridge.KEY_CUSTOM_NAME.equals(e.keyId())) {
                    name = new String(e.payload(), StandardCharsets.UTF_8);
                } else if (ComponentInternBridge.KEY_ENCHANTMENTS.equals(e.keyId())) {
                    enchs = ComponentInternBridge.decodeEnchantmentsPayload(e.payload());
                } else if (ComponentInternBridge.KEY_LORE.equals(e.keyId())) {
                    lore = ComponentInternBridge.decodeLorePayload(e.payload());
                }
            }
            return new MockItemStack(itemHash, count, damage, name, enchs, lore);
        }
    }

    private static void testEnchantedPickaxeRoundTripAndFailClosed() {
        final List<byte[]> emitted = new ArrayList<byte[]>();
        ComponentInternBridge jvmBridge = new ComponentInternBridge(new DeltaSink() {
            @Override
            public boolean onDelta(long channelHash, int metaId, byte[] frame, int offset, int length) {
                eq(channelHash, ComponentInternBridge.INTERN_DELTA_CHANNEL_HASH, "delta channel hash matches");
                check(ComponentInternBridge.isJvmMetaId(metaId), "emitted meta_id is in JVM range");
                emitted.add(Arrays.copyOfRange(frame, offset, offset + length));
                return true;
            }
        });
        ComponentInternBridge peerBridge = new ComponentInternBridge();
        MockStackSerializer serializer = new MockStackSerializer();

        long pickHash = ComponentInternBridge.xxh64("minecraft:diamond_pickaxe");
        MockItemStack pick = new MockItemStack(
                pickHash,
                1,
                312,
                "Tunnel Bore",
                Arrays.asList(
                        EnchantmentEntry.named("minecraft:efficiency", 5),
                        EnchantmentEntry.named("minecraft:fortune", 3),
                        EnchantmentEntry.named("minecraft:mending", 1),
                        EnchantmentEntry.named("minecraft:unbreaking", 3)),
                Arrays.asList("Forged in Marrow", "Deep slate breaker"));

        // Plain stack maps to META_ID_EMPTY with zero deltas emitted.
        MockItemStack plain = new MockItemStack(pickHash, 1, 0, null, null, null);
        eq(jvmBridge.internStack(plain, serializer), ComponentInternBridge.META_ID_EMPTY, "plain pick -> meta_id 0");
        eq(emitted.size(), 0, "plain pick emits 0 deltas");

        // Enchanted pickaxe allocates JVM meta_id and emits 1 MCD1 delta.
        int metaId = jvmBridge.internStack(pick, serializer);
        check(ComponentInternBridge.isJvmMetaId(metaId), "enchanted pick gets JVM meta_id");
        eq(emitted.size(), 1, "1 MCD1 delta emitted");

        // Apply MCD1 delta on peer bridge (simulating Blood side).
        byte[] delta = emitted.get(0);
        eq(peerBridge.applyInternDelta(delta, 0, delta.length), metaId, "peer accepted MCD1");

        // Re-interning the same pickaxe emits no duplicate delta.
        int metaIdAgain = jvmBridge.internStack(pick, serializer);
        eq(metaIdAgain, metaId, "re-intern returns same meta_id");
        eq(emitted.size(), 1, "no duplicate delta emitted on hit");

        // Reconstruct via peerBridge and verify zero component loss and same meta_id.
        MockItemStack restored = peerBridge.decodeStack(pickHash, 1, metaId, serializer);
        check(pick.equals(restored), "enchanted/damaged/renamed/lored pickaxe preserved 100%");
        eq(jvmBridge.internStack(restored, serializer), metaId, "restored pickaxe re-interns to exact same meta_id");

        // Unknown meta_id fails closed without invoking serializer.
        int callsBefore = serializer.decodeCalls;
        check(jvmBridge.decodeStack(pickHash, 1, 0x00BEEF, serializer) == null, "unknown meta_id returns null");
        check(jvmBridge.decodeStack(pickHash, 1, ComponentInternBridge.META_ID_INVALID, serializer) == null,
                "META_ID_INVALID returns null");
        eq(serializer.decodeCalls, callsBefore, "serializer never called for unknown meta_id");
    }

    private static byte[] makePatch(String key, int val) {
        return ComponentInternBridge.encodePatchChecked(
                Collections.singletonList(ComponentEntry.present(key, ComponentInternBridge.encodeI32Payload(val))));
    }

    private static void testInternBridgeRefcountLruAndBounds() {
        ComponentInternBridge defaults = new ComponentInternBridge();
        eq(defaults.maxEntries(), 65_536, "default maxEntries == 65,536");
        eq(defaults.maxBytes(), 16L * 1024L * 1024L, "default maxBytes == 16 MiB");

        ComponentInternBridge bridge = new ComponentInternBridge(3, 4096L);
        byte[] a = makePatch("marrow:a", 1);
        byte[] b = makePatch("marrow:b", 2);
        byte[] c = makePatch("marrow:c", 3);
        byte[] d = makePatch("marrow:d", 4);

        int idA = bridge.internCanonical(a);
        int idB = bridge.internCanonical(b);
        int idC = bridge.internCanonical(c);
        eq(bridge.size(), 3, "size == 3");
        eq(bridge.pinnedCount(), 3, "pinnedCount == 3");

        // Full and all pinned -> fails closed without evicting.
        eq(bridge.internCanonical(d), ComponentInternBridge.META_ID_INVALID, "full pinned table rejects D");
        check(bridge.contains(idA) && bridge.contains(idB) && bridge.contains(idC), "pinned A/B/C kept intact");

        // Retain/release tracking.
        check(bridge.retain(idA), "retain A");
        eq(bridge.refCount(idA), 2, "refCount A == 2");
        check(bridge.release(idA), "release A (2 -> 1)");
        eq(bridge.refCount(idA), 1, "refCount A == 1");
        check(bridge.release(idA), "release A (1 -> 0)");
        eq(bridge.refCount(idA), 0, "refCount A == 0");
        check(!bridge.release(idA), "release A at 0 returns false");
        check(bridge.release(idB), "release B (1 -> 0)");
        eq(bridge.pinnedCount(), 1, "pinnedCount == 1");
        eq(bridge.unreferencedCount(), 2, "unreferencedCount == 2");

        // Touch A so B becomes LRU and A becomes MRU.
        check(Arrays.equals(bridge.lookupBytes(idA), a), "lookup A touches LRU");
        int idD = bridge.internCanonical(d);
        check(ComponentInternBridge.isJvmMetaId(idD), "D inserted by evicting LRU B");
        check(!bridge.contains(idB), "B was evicted");
        check(bridge.contains(idA) && bridge.contains(idC) && bridge.contains(idD), "A, C, D remain");
        eq(bridge.evictedCount(), 1L, "evictedCount == 1");

        // Resurrect A via retain so it is no longer unreferenced.
        check(bridge.retain(idA), "resurrect A");
        eq(bridge.refCount(idA), 1, "A refCount == 1");
        eq(bridge.unreferencedCount(), 0, "unreferencedCount == 0");

        // Explicit evictUnreferenced.
        bridge.release(idD);
        eq(bridge.evictUnreferenced(), 1, "evictUnreferenced removed 1");
        check(!bridge.contains(idD), "D evicted");

        // Byte-budget eviction and oversized atomic failure.
        int entryLen = a.length;
        ComponentInternBridge byteBridge = new ComponentInternBridge(10, entryLen * 2L);
        int ba = byteBridge.internCanonical(a);
        int bb = byteBridge.internCanonical(b);
        byteBridge.release(ba);
        byteBridge.release(bb);
        byte[] huge = ComponentInternBridge.encodePatchChecked(
                Collections.singletonList(ComponentEntry.present("marrow:huge", new byte[entryLen * 2])));
        eq(byteBridge.internCanonical(huge), ComponentInternBridge.META_ID_INVALID, "oversized entry rejected");
        check(byteBridge.contains(ba) && byteBridge.contains(bb), "oversized failure does not evict cache");

        int bc = byteBridge.internCanonical(c);
        check(ComponentInternBridge.isJvmMetaId(bc), "byte budget evicts oldest to fit C");
        check(!byteBridge.contains(ba) && byteBridge.contains(bb) && byteBridge.contains(bc), "ba evicted, bb+bc kept");

        // Pinned entry consumes half the budget, leaving bb unreferenced; inserting a patch that
        // fits maxBytes alone but exceeds (maxBytes - pinnedBytes) must NOT evict bb.
        byte[] twoEntrySized = ComponentInternBridge.encodePatchChecked(
                Collections.singletonList(ComponentEntry.present("marrow:m", new byte[entryLen - 28 + 4])));
        check(twoEntrySized.length > entryLen && twoEntrySized.length <= entryLen * 2, "twoEntrySized in (1x, 2x]");
        eq(byteBridge.internCanonical(twoEntrySized), ComponentInternBridge.META_ID_INVALID, "insufficient pinned headroom rejects");
        check(byteBridge.contains(bb) && byteBridge.contains(bc), "unreferenced bb preserved on failed insert");
    }

    // Compares 20,000 random operations with a plain model: pinned entries by reference count, and released
    // entries in the order they were last used.
    private static void testInternBridgeMatchesAReferenceCountedLruModel() {
        final int capacity = 6;
        final int patchCount = 12;
        ComponentInternBridge bridge = new ComponentInternBridge(capacity, 1L << 20);
        byte[][] patches = new byte[patchCount][];
        for (int i = 0; i < patchCount; i++) {
            patches[i] = makePatch("marrow:model" + i, i);
        }
        int[] ids = new int[patchCount];
        int[] references = new int[patchCount];
        List<Integer> released = new ArrayList<Integer>();
        int pinned = 0;
        Random random = new Random(20260L);
        for (int step = 0; step < 20_000; step++) {
            int p = random.nextInt(patchCount);
            Integer key = Integer.valueOf(p);
            boolean resident = references[p] > 0 || released.contains(key);
            String at = "model step " + step + " patch " + p;
            // Releases outnumber the operations that pin, so the table keeps evicting.
            switch (random.nextInt(6)) {
                case 0: {
                    int id = bridge.internCanonical(patches[p]);
                    if (!resident && pinned == capacity) {
                        eq(id, ComponentInternBridge.META_ID_INVALID, at + ": intern refused while all are pinned");
                        break;
                    }
                    if (!resident) {
                        if (pinned + released.size() == capacity) {
                            released.remove(0);
                        }
                    } else {
                        eq(id, ids[p], at + ": resident patch keeps its id");
                        released.remove(key);
                    }
                    ids[p] = id;
                    pinned += references[p]++ == 0 ? 1 : 0;
                    break;
                }
                case 1:
                    if (!resident) {
                        break;
                    }
                    check(bridge.retain(ids[p]), at + ": retain");
                    released.remove(key);
                    pinned += references[p]++ == 0 ? 1 : 0;
                    break;
                default:
                    if (!resident) {
                        break;
                    }
                    eq(bridge.release(ids[p]) ? 1 : 0, references[p] > 0 ? 1 : 0, at + ": release");
                    if (references[p] > 0 && --references[p] == 0) {
                        pinned--;
                        released.add(key);
                    }
                    break;
                case 3:
                    if (!resident) {
                        break;
                    }
                    check(Arrays.equals(bridge.lookupBytes(ids[p]), patches[p]), at + ": lookup");
                    if (released.remove(key)) {
                        released.add(key);
                    }
                    break;
            }
            for (int i = 0; i < patchCount; i++) {
                boolean live = references[i] > 0 || released.contains(Integer.valueOf(i));
                int id = bridge.lookupIdByBytes(patches[i], 0, patches[i].length);
                if (id != (live ? ids[i] : ComponentInternBridge.META_ID_INVALID)
                        || (live && bridge.refCount(id) != references[i])) {
                    check(false, at + ": patch " + i + " id " + id + ", expected references " + references[i]);
                }
            }
            eq(bridge.pinnedCount(), pinned, at + ": pinned entries");
            eq(bridge.unreferencedCount(), released.size(), at + ": released entries");
        }
        check(bridge.evictedCount() > 500L, "the model run evicts often (" + bridge.evictedCount() + ")");
    }

    private static void testInternBridgeBijectivityAndDeltaSinkRollback() {
        final boolean[] accept = { false };
        ComponentInternBridge bridge = new ComponentInternBridge(16, 4096L, new DeltaSink() {
            @Override
            public boolean onDelta(long channelHash, int metaId, byte[] frame, int offset, int length) {
                return accept[0];
            }
        });
        byte[] a = makePatch("marrow:a", 1);
        byte[] b = makePatch("marrow:b", 2);

        eq(bridge.internCanonical(a), ComponentInternBridge.META_ID_INVALID, "rejected deltaSink aborts intern");
        eq(bridge.size(), 0, "size stays 0 after deltaSink rejection");

        accept[0] = true;
        int idA = bridge.internCanonical(a);
        check(ComponentInternBridge.isJvmMetaId(idA), "accepted deltaSink commits intern");

        check(!bridge.insertWithId(ComponentInternBridge.META_ID_INVALID, b, 0, b.length),
                "the invalid id never becomes an entry");

        // Bijectivity conflict against pinned entry.
        check(!bridge.insertWithId(idA, b, 0, b.length), "conflict on pinned meta_id rejected");
        check(!bridge.insertWithId(idA + 100, a, 0, a.length), "conflict on pinned content rejected");
        // Idempotent re-insert succeeds and bumps refCount.
        check(bridge.insertWithId(idA, a, 0, a.length), "idempotent re-insert succeeds");
        eq(bridge.refCount(idA), 2, "idempotent re-insert bumped refCount");

        // Release both refs -> unreferenced entry may be replaced on peer ID reuse.
        bridge.release(idA);
        bridge.release(idA);
        check(bridge.insertWithId(idA, b, 0, b.length), "unreferenced meta_id replaced on peer reuse");
        check(Arrays.equals(bridge.lookupBytes(idA), b), "replaced bytes active");
    }

    private static void testWorldEventGateServerEventParityAndMasking() {
        eq(WorldEventGate.EV_BLOCK_BREAK, HostAbi.EV_BLOCK_BREAK, "EV_BLOCK_BREAK");
        eq(WorldEventGate.EV_BLOCK_PLACE, HostAbi.EV_BLOCK_PLACE, "EV_BLOCK_PLACE");
        eq(WorldEventGate.EV_CHUNK_LOAD, HostAbi.EV_CHUNK_LOAD, "EV_CHUNK_LOAD");
        eq(WorldEventGate.EV_CHUNK_UNLOAD, HostAbi.EV_CHUNK_UNLOAD, "EV_CHUNK_UNLOAD");
        eq(WorldEventGate.EV_BLOCK_INTERACT, HostAbi.EV_BLOCK_INTERACT, "EV_BLOCK_INTERACT");
        eq(WorldEventGate.EV_NEIGHBOR_CHANGED, HostAbi.EV_NEIGHBOR_CHANGED, "EV_NEIGHBOR_CHANGED");
        eq(WorldEventGate.EV_INVENTORY_DELTA, HostAbi.EV_INVENTORY_DELTA, "EV_INVENTORY_DELTA");
        eq(WorldEventGate.HOOK_BLOCK_PLACE, HostAbi.HOOK_BLOCK_PLACE, "HOOK_BLOCK_PLACE");
        eq(WorldEventGate.HOOK_BLOCK_BREAK, HostAbi.HOOK_BLOCK_BREAK, "HOOK_BLOCK_BREAK");
        eq(WorldEventGate.HOOK_BLOCK_INTERACT, HostAbi.HOOK_BLOCK_INTERACT, "HOOK_BLOCK_INTERACT");
        eq(WorldEventGate.HOOK_CHUNK_LOAD, HostAbi.HOOK_CHUNK_LOAD, "HOOK_CHUNK_LOAD");
        eq(WorldEventGate.HOOK_CHUNK_UNLOAD, HostAbi.HOOK_CHUNK_UNLOAD, "HOOK_CHUNK_UNLOAD");

        eq(WorldEventGate.hookBitForEvent(WorldEventGate.EV_BLOCK_PLACE), WorldEventGate.HOOK_BLOCK_PLACE, "hook place");
        eq(WorldEventGate.hookBitForEvent(WorldEventGate.EV_BLOCK_BREAK), WorldEventGate.HOOK_BLOCK_BREAK, "hook break");
        eq(WorldEventGate.hookBitForEvent(WorldEventGate.EV_BLOCK_INTERACT), WorldEventGate.HOOK_BLOCK_INTERACT, "hook interact");
        eq(WorldEventGate.hookBitForEvent(WorldEventGate.EV_CHUNK_LOAD), WorldEventGate.HOOK_CHUNK_LOAD, "hook chunk load");
        eq(WorldEventGate.hookBitForEvent(WorldEventGate.EV_CHUNK_UNLOAD), WorldEventGate.HOOK_CHUNK_UNLOAD, "hook chunk unload");
        eq(WorldEventGate.hookBitForEvent(WorldEventGate.EV_NEIGHBOR_CHANGED), 0L, "hook neighbor == 0");
        eq(WorldEventGate.hookBitForEvent(WorldEventGate.EV_INVENTORY_DELTA), 0L, "hook inventory == 0");

        // defId upper 12 bits must never bleed into stateMeta (matching rt_decode_server_event).
        int packed = WorldEventGate.packStatePayload(0xABC12345, 0x05A);
        eq(packed & 0x000FFFFF, 0x12345, "packStatePayload masks defId to 20 bits");
        eq((packed >>> 20) & 0x0FFF, 0x05A, "packStatePayload keeps 12-bit stateMeta");
        int negDef = WorldEventGate.packStatePayload(-1, 7);
        eq(negDef & 0x000FFFFF, 0x000FFFFF, "packStatePayload negative defId masked");
        eq((negDef >>> 20) & 0x0FFF, 7, "packStatePayload negative defId does not corrupt meta");

        // EV_NEIGHBOR_CHANGED: redstone:4 | face:4 | neighborDefId:24.
        int nb = WorldEventGate.packNeighborPayload(0x1F, 0x25, 0xFF123456);
        eq(nb & 0x0F, 0x0F, "neighbor redstone 4-bit");
        eq((nb >>> 4) & 0x0F, 0x05, "neighbor face 4-bit");
        eq((nb >>> 8) & 0x00FFFFFF, 0x123456, "neighbor defId 24-bit");

        // (lo, hi) LE pair split/reconstruct matches rt_i32_pair_to_u64 + rt_unpack_pos64 on negatives.
        int[][] coords = {
            { -1, -1, -1 },
            { -33554432, -2048, -33554432 },
            { 33554431, 2047, 33554431 },
            { -17, -64, 99999 },
            { 123456, 319, -765432 }
        };
        for (int i = 0; i < coords.length; i++) {
            long pos = WorldEventGate.packBlockPos(coords[i][0], coords[i][1], coords[i][2]);
            int lo = WorldEventGate.packPosLo(pos);
            int hi = WorldEventGate.packPosHi(pos);
            long round = WorldEventGate.unpackPos64(lo, hi);
            eq(round, pos, "pos64 lo/hi round-trip #" + i);
            eq(WorldEventGate.unpackX(round), coords[i][0], "sign-extended X #" + i);
            eq(WorldEventGate.unpackY(round), coords[i][1], "sign-extended Y #" + i);
            eq(WorldEventGate.unpackZ(round), coords[i][2], "sign-extended Z #" + i);
        }
    }

    private static void testInternBridgeLookupZeroMutationAndEdgeBounds() {
        final int[] sinkCalls = { 0 };
        final int[] lastAssigned = { -1 };
        final boolean[] accept = { true };
        ComponentInternBridge bridge = new ComponentInternBridge(2, 4096L, new DeltaSink() {
            @Override
            public boolean onDelta(long channelHash, int metaId, byte[] frame, int offset, int length) {
                sinkCalls[0]++;
                lastAssigned[0] = metaId;
                return accept[0];
            }
        });
        byte[] a = makePatch("marrow:za", 1);
        byte[] b = makePatch("marrow:zb", 2);
        byte[] c = makePatch("marrow:zc", 3);

        // lookupIdByBytes on absent entry performs zero mutations and never calls deltaSink.
        eq(bridge.lookupIdByBytes(a, 0, a.length), ComponentInternBridge.META_ID_INVALID, "absent lookup invalid");
        eq(bridge.size(), 0, "size unchanged after absent lookup");
        eq(sinkCalls[0], 0, "deltaSink not called on absent lookup");

        int idA = bridge.internCanonical(a);
        int idB = bridge.internCanonical(b);
        check(bridge.release(idA), "release A to 0");
        check(bridge.release(idB), "release B to 0");
        // Underflow guard: repeated releases return false and keep counts exact.
        check(!bridge.release(idA), "repeat release A returns false");
        check(!bridge.release(ComponentInternBridge.META_ID_EMPTY), "release EMPTY returns false");
        check(!bridge.release(ComponentInternBridge.META_ID_INVALID), "release INVALID returns false");
        check(!bridge.release(0x70000001), "release unknown returns false");
        eq(bridge.refCount(idA), 0, "refCount A stays 0");
        eq(bridge.pinnedCount(), 0, "pinnedCount stays 0");
        eq(bridge.unreferencedCount(), 2, "unreferencedCount stays 2");

        // lookupIdByBytes on unreferenced A must NOT increment refCount or touch LRU recency.
        int callsBefore = sinkCalls[0];
        long bytesBefore = bridge.liveBytes();
        eq(bridge.lookupIdByBytes(a, 0, a.length), idA, "lookupIdByBytes finds unreferenced A");
        eq(bridge.refCount(idA), 0, "lookupIdByBytes leaves refCount at 0");
        eq(bridge.pinnedCount(), 0, "lookupIdByBytes leaves pinnedCount at 0");
        eq(bridge.unreferencedCount(), 2, "lookupIdByBytes leaves unreferencedCount at 2");
        eq(bridge.liveBytes(), bytesBefore, "lookupIdByBytes leaves liveBytes unchanged");
        eq(sinkCalls[0], callsBefore, "lookupIdByBytes does not invoke deltaSink");

        // Inserting C must evict A (still LRU because lookupIdByBytes did not touch it), not B.
        int idC = bridge.internCanonical(c);
        check(ComponentInternBridge.isJvmMetaId(idC), "insert C succeeds");
        check(!bridge.contains(idA), "A evicted first (LRU untouched by lookupIdByBytes)");
        check(bridge.contains(idB) && bridge.contains(idC), "B and C remain");

        // Rejected deltaSink rolls back nextJvmId so the next accepted intern reuses that ID.
        accept[0] = false;
        eq(bridge.internCanonical(a), ComponentInternBridge.META_ID_INVALID, "rejected deltaSink returns INVALID");
        int rejectedId = lastAssigned[0];
        accept[0] = true;
        int retriedId = bridge.internCanonical(a);
        eq(retriedId, rejectedId, "nextJvmId preserved across deltaSink rejection");

        // Invalid offset with len == 0 must fail closed (META_ID_INVALID), valid offset returns META_ID_EMPTY.
        eq(bridge.lookupIdByBytes(a, -1, 0), ComponentInternBridge.META_ID_INVALID, "lookup neg off len 0");
        eq(bridge.lookupIdByBytes(a, a.length + 1, 0), ComponentInternBridge.META_ID_INVALID, "lookup oob off len 0");
        eq(bridge.lookupIdByBytes(a, a.length, 0), ComponentInternBridge.META_ID_EMPTY, "lookup end off len 0");
        eq(bridge.internCanonical(a, -1, 0), ComponentInternBridge.META_ID_INVALID, "intern neg off len 0");
        eq(bridge.internCanonical(a, a.length + 1, 0), ComponentInternBridge.META_ID_INVALID, "intern oob off len 0");
        eq(bridge.internCanonical(a, a.length, 0), ComponentInternBridge.META_ID_EMPTY, "intern end off len 0");

        // Integer.MAX_VALUE / Long.MAX_VALUE limits do not overflow headroom math.
        ComponentInternBridge maxBridge = new ComponentInternBridge(Integer.MAX_VALUE, Long.MAX_VALUE);
        int mid = maxBridge.internCanonical(a);
        check(ComponentInternBridge.isJvmMetaId(mid), "max-limit bridge interns cleanly");
    }

    private static void testInternBridgeBloodCmd34SentinelsRehydrationAndClear() {
        eq(HostAbi.CMD_COMPONENT_INTERN, 34, "CMD_COMPONENT_INTERN == 34");
        eq(HostCoreRuntime.CMD_COMPONENT_INTERN_HEADER_BYTES, 16, "CMD_COMPONENT_INTERN header == 16 B");

        final int[] sinkCalls = { 0 };
        ComponentInternBridge bridge = new ComponentInternBridge(4, 8192L, new DeltaSink() {
            @Override
            public boolean onDelta(long channelHash, int metaId, byte[] frame, int offset, int length) {
                sinkCalls[0]++;
                return true;
            }
        });

        // Build stateful drop MCP1 blobs using mod keys (marrow:energy, minecraft:damage, minecraft:custom_data).
        byte[] energyPayload = McComponentSerializers.encodeEnergyTyped(JavaNbtMutf8.TAG_LONG, 500_000L);
        byte[] blobMin = ComponentInternBridge.encodePatchChecked(Arrays.asList(
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(7)),
                ComponentEntry.present(ComponentInternBridge.KEY_ENERGY, energyPayload)));
        byte[] blobMid = makePatch(ComponentInternBridge.KEY_FLUID, 4000);
        byte[] blobMax = makePatch(ComponentInternBridge.KEY_BLOCK_ENTITY_DATA, 99);
        byte[] blobAlt = makePatch(ComponentInternBridge.KEY_CUSTOM_DATA, 1234);
        check(blobMin != null && blobMid != null && blobMax != null && blobAlt != null, "encoded MCP1 blobs");

        // Sentinel metaId rejections: 0 (META_ID_EMPTY) and 0xFFFF_FFFF (META_ID_INVALID).
        check(!bridge.insertWithId(ComponentInternBridge.META_ID_EMPTY, blobMin, 0, blobMin.length),
                "insertWithId rejects 0");
        check(!bridge.insertWithId(ComponentInternBridge.META_ID_INVALID, blobMin, 0, blobMin.length),
                "insertWithId rejects 0xFFFF_FFFF");
        check(!ComponentInternBridge.isBloodMetaId(ComponentInternBridge.META_ID_EMPTY), "0 not blood id");
        check(!ComponentInternBridge.isBloodMetaId(ComponentInternBridge.META_ID_INVALID), "-1 not blood id");
        check(bridge.containsMetaId(ComponentInternBridge.META_ID_EMPTY), "containsMetaId(0) is true");
        check(!bridge.containsMetaId(ComponentInternBridge.META_ID_INVALID), "containsMetaId(-1) is false");
        check(bridge.lookupBytes(ComponentInternBridge.META_ID_INVALID) == null, "lookupBytes(-1) is null");
        check(bridge.lookupHash(ComponentInternBridge.META_ID_INVALID) == null, "lookupHash(-1) is null");
        check(!bridge.retain(ComponentInternBridge.META_ID_INVALID), "retain(-1) is false");
        check(!bridge.release(ComponentInternBridge.META_ID_INVALID), "release(-1) is false");
        eq(bridge.encodeInternDeltaForId(ComponentInternBridge.META_ID_INVALID, new byte[256], 0), 0,
                "encodeInternDeltaForId(-1) == 0");

        // Insert Blood-originated IDs across the full [0x8000_0000 .. 0xFFFF_FFFE] range via CMD_COMPONENT_INTERN framing.
        int idMin = ComponentInternBridge.BLOOD_META_ID_MIN;
        int idMid = 0x8000_0042;
        int idMax = ComponentInternBridge.BLOOD_META_ID_MAX;
        check(ComponentInternBridge.isBloodMetaId(idMin) && ComponentInternBridge.isBloodMetaId(idMax),
                "Blood boundary IDs recognized");

        byte[] frameMin = HostCoreRuntime.encodeComponentInternPayload(idMin, 0, blobMin);
        eq(Xxh64.le32(frameMin, 0), idMin, "frame header meta_id matches");
        eq(Xxh64.le32(frameMin, 4), 0, "frame header codec_flags == 0");
        long headerHash = ComponentInternBridge.getI64Le(frameMin, 8);
        eq(headerHash, Xxh64.hash(blobMin, 0L), "frame hash matches Xxh64");
        eq(headerHash, ComponentInternBridge.xxh64(blobMin, 0, blobMin.length, 0L), "Xxh64 matches bridge xxh64");

        check(bridge.insertWithId(idMin, frameMin, 16, blobMin.length), "insert BLOOD_META_ID_MIN slice");
        // Mutating the caller frame after insert must not corrupt stored bytes.
        Arrays.fill(frameMin, (byte) 0x5A);
        check(Arrays.equals(bridge.lookupBytes(idMin), blobMin), "stored bytes isolated from frame mutation");

        check(bridge.insertWithId(idMid, blobMid, 0, blobMid.length), "insert mid Blood ID");
        check(bridge.insertWithId(idMax, blobMax, 0, blobMax.length), "insert BLOOD_META_ID_MAX");
        eq(bridge.size(), 3, "size == 3 after Blood inserts");
        eq(bridge.pinnedCount(), 3, "Blood inserts start pinned");
        eq(sinkCalls[0], 0, "insertWithId does not emit JVM delta frames");
        check(bridge.containsMetaId(idMin) && bridge.containsMetaId(idMid) && bridge.containsMetaId(idMax),
                "containsMetaId matches all Blood IDs");
        check(!bridge.containsMetaId(0x8000_0999), "containsMetaId absent Blood ID is false");
        eq(bridge.lookupHash(idMin).longValue(), headerHash, "lookupHash matches Blood blob");

        // Content-hash deduplication and bijectivity.
        check(bridge.insertWithId(idMin, blobMin, 0, blobMin.length), "idempotent Blood re-insert");
        eq(bridge.refCount(idMin), 2, "idempotent Blood re-insert bumps refCount");
        eq(bridge.size(), 3, "size unchanged on idempotent re-insert");
        eq(bridge.internCanonical(blobMin), idMin, "JVM internCanonical deduplicates onto existing Blood ID");
        eq(bridge.refCount(idMin), 3, "internCanonical hit bumps Blood refCount");
        eq(sinkCalls[0], 0, "internCanonical hit on Blood ID emits no delta");
        check(!bridge.insertWithId(idMin, blobAlt, 0, blobAlt.length), "conflicting pinned Blood ID rejected");
        check(!bridge.insertWithId(0x8000_0099, blobMin, 0, blobMin.length), "conflicting pinned content rejected");

        // Empty, malformed, and oversized MCP1 blobs rejected via insertWithId.
        check(!bridge.insertWithId(0x8000_0100, null, 0, 0), "null rejected");
        check(!bridge.insertWithId(0x8000_0100, new byte[0], 0, 0), "empty array rejected");
        byte[] emptyPatch = ComponentInternBridge.emptyPatchBytes();
        check(!bridge.insertWithId(0x8000_0100, emptyPatch, 0, emptyPatch.length), "12-byte empty MCP1 rejected");
        byte[] badMagic = blobMid.clone();
        badMagic[0] ^= 0x01;
        check(!bridge.insertWithId(0x8000_0100, badMagic, 0, badMagic.length), "bad magic rejected");
        byte[] badVersion = blobMid.clone();
        badVersion[4] = 2;
        check(!bridge.insertWithId(0x8000_0100, badVersion, 0, badVersion.length), "bad version rejected");
        byte[] badReserved = blobMid.clone();
        badReserved[6] = 1;
        check(!bridge.insertWithId(0x8000_0100, badReserved, 0, badReserved.length), "non-zero reserved rejected");
        byte[] trailing = Arrays.copyOf(blobMid, blobMid.length + 1);
        check(!bridge.insertWithId(0x8000_0100, trailing, 0, trailing.length), "trailing byte rejected");
        byte[] badKeyHash = blobMid.clone();
        badKeyHash[12] ^= (byte) 0x80;
        check(!bridge.insertWithId(0x8000_0100, badKeyHash, 0, badKeyHash.length), "corrupt key xxh64 rejected");
        byte[] badFlags = blobMid.clone();
        badFlags[22] = 0x02;
        check(!bridge.insertWithId(0x8000_0100, badFlags, 0, badFlags.length), "reserved entry flag rejected");
        byte[] oversized = new byte[ComponentInternBridge.MAX_PATCH_BYTES + 1];
        System.arraycopy(blobMid, 0, oversized, 0, blobMid.length);
        check(!bridge.insertWithId(0x8000_0100, oversized, 0, oversized.length), "oversized > 1 MiB rejected");

        // Rehydration via 1.7.10 Legacy1710Serializer and 1.21.1/26.1.2 ModernComponentSerializer.
        McComponentSerializers.Legacy1710Serializer legacySer = new McComponentSerializers.Legacy1710Serializer();
        McComponentSerializers.LegacyStack legacy = bridge.decodeStack(100L, 1, idMin, legacySer);
        check(legacy != null && legacy.damage() == 7 && legacy.hasTag(), "1.7.10 rehydrates damage + NBT");
        check(bridge.decodeStack(100L, 1, 0x8000_0999, legacySer) == null, "1.7.10 fails closed on unknown ID");
        check(bridge.decodeStack(100L, 1, ComponentInternBridge.META_ID_INVALID, legacySer) == null,
                "1.7.10 fails closed on -1");

        McComponentSerializers.ModernComponentSerializer modernSer = new McComponentSerializers.ModernComponentSerializer();
        McComponentSerializers.ModernStack modern = bridge.decodeStack(100L, 1, idMin, modernSer);
        check(modern != null && modern.isPresent(ComponentInternBridge.KEY_ENERGY)
                && modern.isPresent(ComponentInternBridge.KEY_DAMAGE), "1.21.1/26.1.2 rehydrates entries");
        JavaNbtMutf8.LongTag energyTag =
                (JavaNbtMutf8.LongTag) modern.getEntry(ComponentInternBridge.KEY_ENERGY).get();
        eq(energyTag.value(), 500_000L, "rehydrated marrow:energy == 500,000");
        check(bridge.decodeStack(100L, 1, 0x8000_0999, modernSer) == null, "modern fails closed on unknown ID");

        // Unreferenced dual-conflict replacement and bounded capacity checks.
        check(bridge.release(idMid), "release idMid");
        check(bridge.release(idMax), "release idMax");
        // Both idMid (unreferenced, blobMid) and idMax (unreferenced, blobMax) are dropped atomically.
        check(bridge.insertWithId(idMid, blobMax, 0, blobMax.length), "replace dual unreferenced entries");
        check(!bridge.containsMetaId(idMax), "old content holder evicted");
        check(Arrays.equals(bridge.lookupBytes(idMid), blobMax), "idMid now holds blobMax");
        eq(bridge.size(), 2, "size == 2 after dual replacement");

        // JVM allocation skips an explicitly inserted JVM-range ID (1) and capacity enforces bounds.
        check(bridge.insertWithId(1, blobMid, 0, blobMid.length), "insert explicit id 1");
        int jvmId = bridge.internCanonical(blobAlt);
        eq(jvmId, 2, "JVM allocator skips occupied id 1");
        eq(bridge.size(), 4, "table now full (4/4)");
        byte[] blobExtra = makePatch("marrow:extra", 7);
        check(!bridge.insertWithId(0x8000_0200, blobExtra, 0, blobExtra.length), "full pinned table rejects insert");

        // Zero-limit bridge fails closed.
        ComponentInternBridge zeroBridge = new ComponentInternBridge(0, 0L);
        check(!zeroBridge.insertWithId(idMin, blobMin, 0, blobMin.length), "zero-limit bridge rejects insert");

        // evictUnreferenced leaves pinned entries; clear() wipes pinned + unreferenced and resets nextJvmId.
        check(bridge.release(idMid), "make idMid unreferenced before evict");
        eq(bridge.evictUnreferenced(), 1, "evictUnreferenced removes only 1 unreferenced entry");
        eq(bridge.size(), 3, "3 pinned entries survive evictUnreferenced");
        long evictedBeforeClear = bridge.evictedCount();

        check(bridge.release(jvmId), "make jvmId unreferenced before clear");
        bridge.clear();
        eq(bridge.size(), 0, "size == 0 after clear");
        eq(bridge.pinnedCount(), 0, "pinnedCount == 0 after clear");
        eq(bridge.unreferencedCount(), 0, "unreferencedCount == 0 after clear");
        eq(bridge.liveBytes(), 0L, "liveBytes == 0 after clear");
        eq(bridge.evictUnreferenced(), 0, "LRU empty after clear");
        eq(bridge.evictedCount(), evictedBeforeClear, "evictedCount preserved across clear");
        check(bridge.containsMetaId(ComponentInternBridge.META_ID_EMPTY), "0 remains live after clear");
        check(!bridge.containsMetaId(ComponentInternBridge.META_ID_INVALID), "-1 stays invalid after clear");
        check(!bridge.containsMetaId(idMin) && !bridge.containsMetaId(1) && !bridge.containsMetaId(jvmId),
                "stale entries gone after clear");
        check(bridge.lookupBytes(idMin) == null, "lookupBytes null after clear");
        eq(bridge.lookupIdByBytes(blobMin, 0, blobMin.length), ComponentInternBridge.META_ID_INVALID,
                "lookupIdByBytes invalid after clear");

        // After clear(), old Blood ID can bind new bytes, and JVM allocator restarts at 1 with DeltaSink intact.
        check(bridge.insertWithId(idMin, blobAlt, 0, blobAlt.length), "re-bind old Blood ID after clear");
        int sinkBefore = sinkCalls[0];
        int freshJvmId = bridge.internCanonical(blobMin);
        eq(freshJvmId, ComponentInternBridge.JVM_META_ID_MIN, "nextJvmId reset to 1 after clear");
        eq(sinkCalls[0], sinkBefore + 1, "DeltaSink preserved across clear");
    }

    // -----------------------------------------------------------------------
    // PlayerInvSync tests
    // -----------------------------------------------------------------------

    private static void testPlayerInvSyncConstantsAndCapacity() {
        eq(PlayerInvSync.MAX_PLAYERS, 256, "MAX_PLAYERS == 256");
        eq(PlayerInvSync.PLAYER_INV_SLOTS, 41, "PLAYER_INV_SLOTS == 41");
        eq(PlayerInvSync.PLAYER_CARRIED_SLOT, 41, "PLAYER_CARRIED_SLOT == 41");
        eq(PlayerInvSync.PLAYER_TOTAL_SLOTS, 42, "PLAYER_TOTAL_SLOTS == 42");
        eq(PlayerInvSync.PLAYER_SLOT_BYTES, 24, "PLAYER_SLOT_BYTES == 24");
        eq(PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES, 1008, "PLAYER_INV_SNAPSHOT_BYTES == 1008");
        eq(PlayerInvSync.PLAYER_SNAPSHOT_HEADER_BYTES, 136, "PLAYER_SNAPSHOT_HEADER_BYTES == 136");
        eq(PlayerInvSync.PLAYER_SNAPSHOT_FULL_BYTES, 1144, "PLAYER_SNAPSHOT_FULL_BYTES == 1144");

        PlayerInvSync sync = new PlayerInvSync();
        check(!sync.registerPlayer(0L), "entityId 0 rejected");
        check(!sync.upsertPlayer(1L, 0, 0, "p", 0, Double.NaN, 0, 0, 0, 0, 0, 0), "NaN pose rejected");
        check(!sync.upsertPlayer(1L, 0, 0, "p", 0, 0, Double.POSITIVE_INFINITY, 0, 0, 0, 0, 0), "Inf pose rejected");
        check(!sync.upsertPlayer(1L, 0, 0, "p", 0, 0, 0, 0, Float.NaN, 0, 0, 0), "NaN yaw rejected");

        // Fill all 256 players using full 64-bit IDs including negative signed longs.
        for (int i = 0; i < 256; i++) {
            long id = (i % 2 == 0) ? (0x1000_0000_0000_0000L + i + 1L) : (0x8000_0000_0000_0000L + i + 1L);
            check(sync.registerPlayer(id), "register player #" + i);
        }
        eq(sync.playerCount(), 256, "256 players registered");
        check(!sync.registerPlayer(999_999L), "257th player rejected");

        // Remove one and verify a new player can take the freed slot.
        long victim = 0x1000_0000_0000_0001L;
        check(sync.removePlayer(victim), "remove player 0");
        check(!sync.hasPlayer(victim), "removed player absent");
        eq(sync.playerCount(), 255, "255 players remain");
        check(sync.registerPlayer(999_999L), "replacement player accepted");
        eq(sync.playerCount(), 256, "256 players again");

        // Dimension clear and clearAll.
        sync.upsertPlayer(999_999L, 0, 0, "nether", -1, 0, 0, 0, 0, 0, 0, 0);
        eq(sync.clearPlayersDim(-1), 1, "clearPlayersDim(-1) removed 1");
        sync.clearAll();
        eq(sync.playerCount(), 0, "clearAll emptied mirror");
    }

    private static void testPlayerInvSyncSnapshotByteParityAndRoundTrip() {
        PlayerInvSync src = new PlayerInvSync();
        long pid = 0x0001_0002_0003_0004L;
        long uuidHi = 0x1122334455667788L;
        long uuidLo = 0x99AABBCCDDEEFF00L;
        // 62 ASCII bytes + 4-byte emoji = 66 bytes -> must clamp cleanly to 62 bytes without splitting UTF-8.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 62; i++) {
            sb.append('A');
        }
        sb.append("\uD83D\uDE80");
        check(src.upsertPlayer(pid, uuidHi, uuidLo, sb.toString(), -1, 12.5, 64.25, -99.75, 45.5f, -15.25f, 99, 99),
                "upsert player with clamped slot/mode/name");

        long diaHash = ComponentInternBridge.xxh64("minecraft:diamond");
        long pickHash = ComponentInternBridge.xxh64("minecraft:diamond_pickaxe");
        int highMeta = 0x80000005;
        check(src.syncSlot(pid, 0, diaHash, 32, 64, 0), "set slot 0");
        check(src.syncSlot(pid, 40, pickHash, 1, 1, highMeta), "set offhand slot 40");
        check(src.syncSlot(pid, 41, diaHash, 5, 0, 77), "set carried slot 41 with maxStack 0 -> 64");

        // Undersized buffer returns 0.
        eq(src.encodePlayerSnapshot(pid, true, new byte[1143], 0), 0, "undersized full snapshot rejected");
        eq(src.encodePlayerSnapshot(pid, false, new byte[135], 0), 0, "undersized header snapshot rejected");

        byte[] buf = new byte[PlayerInvSync.PLAYER_SNAPSHOT_FULL_BYTES];
        eq(src.encodePlayerSnapshot(pid, true, buf, 0), 1144, "full snapshot == 1144 bytes");

        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        eq(bb.getLong(0), pid, "hdr entity_id");
        eq(bb.getLong(8), uuidHi, "hdr uuid_hi");
        eq(bb.getLong(16), uuidLo, "hdr uuid_lo");
        eq(bb.getDouble(24), 12.5, "hdr x");
        eq(bb.getDouble(32), 64.25, "hdr y");
        eq(bb.getDouble(40), -99.75, "hdr z");
        eq(bb.getFloat(48), 45.5f, "hdr yaw");
        eq(bb.getFloat(52), -15.25f, "hdr pitch");
        eq(bb.getInt(56), -1, "hdr dim");
        eq(bb.getInt(60), 3, "hdr inv_gen");
        eq(bb.get(64) & 0xFF, 8, "hdr selected_slot clamped to 8");
        eq(bb.get(65) & 0xFF, 0, "hdr game_mode clamped to 0");
        eq(bb.get(66) & 0xFF, 62, "hdr name_len clamped cleanly before 4-byte emoji");
        eq(bb.get(67) & 0xFF, PlayerInvSync.PLAYER_SNAP_HAS_INV, "hdr flags HAS_INV");
        eq(bb.get(68 + 62) & 0xFF, 0, "hdr name zero-padded");
        eq(bb.getInt(132), 0, "hdr reserved 0");

        // Slot 0 @ 136
        eq(bb.getLong(136), diaHash, "slot 0 item_hash");
        eq(bb.getInt(144), 32, "slot 0 count");
        eq(bb.getInt(148), 64, "slot 0 max_stack");
        eq(bb.getInt(152), 0, "slot 0 meta_id");
        eq(bb.getInt(156), 0, "slot 0 reserved");

        // Slot 40 @ 136 + 40 * 24 = 1096
        int s40 = 136 + 40 * 24;
        eq(bb.getLong(s40), pickHash, "slot 40 item_hash");
        eq(bb.getInt(s40 + 8), 1, "slot 40 count");
        eq(bb.getInt(s40 + 12), 1, "slot 40 max_stack");
        eq(bb.getInt(s40 + 16), highMeta, "slot 40 unsigned meta_id preserved");
        eq(bb.getInt(s40 + 20), 0, "slot 40 reserved");

        // Slot 41 (carried) @ 136 + 41 * 24 = 1120
        int s41 = 136 + 41 * 24;
        eq(bb.getLong(s41), diaHash, "slot 41 item_hash");
        eq(bb.getInt(s41 + 8), 5, "slot 41 count");
        eq(bb.getInt(s41 + 12), 64, "slot 41 max_stack normalized to 64");
        eq(bb.getInt(s41 + 16), 77, "slot 41 meta_id");
        eq(bb.getInt(s41 + 20), 0, "slot 41 reserved");

        // Round-trip into fresh PlayerInvSync.
        PlayerInvSync dst = new PlayerInvSync();
        check(!dst.decodePlayerSnapshot(buf, 0, 200), "truncated HAS_INV snapshot rejected");
        check(dst.decodePlayerSnapshot(buf, 0, buf.length), "full snapshot decoded");
        PlayerHeader hdr = dst.getPlayerHeader(pid);
        check(hdr != null && hdr.name().length() == 62 && hdr.dim() == -1 && hdr.invGen() == 3, "header round-trip");
        check(MirrorStack.of(diaHash, 32, 64, 0).equals(dst.getSlot(pid, 0)), "slot 0 round-trip");
        check(MirrorStack.of(pickHash, 1, 1, highMeta).equals(dst.getSlot(pid, 40)), "slot 40 round-trip");
        check(MirrorStack.of(diaHash, 5, 64, 77).equals(dst.getCarried(pid)), "carried round-trip");

        // Standalone 1,008-byte inventory snapshot matches slice [136..1144).
        byte[] invOnly = new byte[1008];
        eq(src.encodeInventorySnapshot(pid, invOnly, 0), 1008, "encodeInventorySnapshot == 1008");
        check(Arrays.equals(invOnly, Arrays.copyOfRange(buf, 136, 1144)), "inv snapshot matches full snapshot tail");

        // Header-only snapshot preserves existing slots on decode.
        byte[] hdrOnly = new byte[136];
        eq(src.encodePlayerSnapshot(pid, false, hdrOnly, 0), 136, "header-only == 136");
        check(dst.decodePlayerSnapshot(hdrOnly, 0, 136), "header-only decode succeeds");
        check(MirrorStack.of(pickHash, 1, 1, highMeta).equals(dst.getSlot(pid, 40)), "header-only preserves slots");

        // Matching non-zero invGen deduplicates snapshot inventory on decode; invGen == 0 forces apply.
        byte[] stale = Arrays.copyOf(buf, buf.length);
        PlayerInvSync.encodeStackLe(stale, 136, 0L, 0, 0, 0);
        check(dst.decodePlayerSnapshot(stale, 0, stale.length), "stale-gen header accepted");
        check(MirrorStack.of(diaHash, 32, 64, 0).equals(dst.getSlot(pid, 0)), "matching invGen skipped slot overwrite");
        ComponentInternBridge.putI32Le(stale, 60, 0);
        check(dst.decodePlayerSnapshot(stale, 0, stale.length), "unversioned invGen=0 applied");
        check(dst.getSlot(pid, 0).isEmpty(), "invGen=0 overwrote slot 0");

        // listPlayerIds & decodeStackLe bounds.
        long[] ids = new long[4];
        eq(dst.listPlayerIds(ids), 1, "listPlayerIds count == 1");
        eq(ids[0], pid, "listPlayerIds entry matches pid");
        check(PlayerInvSync.decodeStackLe(new byte[23], 0).isEmpty(), "short decodeStackLe -> EMPTY");
    }

    private static void testPlayerInvSyncInvGenDiffing() {
        PlayerInvSync sync = new PlayerInvSync();
        long pid = 77L;
        sync.registerPlayer(pid);
        eq(sync.getInvGen(pid), 0, "initial invGen == 0");

        final long[] hashes = new long[42];
        final int[] counts = new int[42];
        final int[] maxStacks = new int[42];
        final int[] metas = new int[42];
        SlotReader reader = new SlotReader() {
            @Override
            public void read(int slot, MutableSlot out) {
                out.set(hashes[slot], counts[slot], maxStacks[slot], metas[slot]);
            }
        };

        // Syncing all empty does not bump invGen.
        check(!sync.syncInventory(pid, reader), "empty sync reports no change");
        eq(sync.getInvGen(pid), 0, "invGen still 0");

        // Change two slots in one batch -> invGen bumps once.
        long pickHash = ComponentInternBridge.xxh64("minecraft:diamond_pickaxe");
        long coalHash = ComponentInternBridge.xxh64("minecraft:coal");
        hashes[0] = pickHash; counts[0] = 1; maxStacks[0] = 1; metas[0] = 10;
        hashes[1] = coalHash; counts[1] = 16; maxStacks[1] = 64; metas[1] = 0;
        check(sync.syncInventory(pid, reader), "batch change detected");
        eq(sync.getInvGen(pid), 1, "invGen bumped once for multi-slot change");
        check(sync.isInvDirty(pid), "invDirty set");
        sync.clearInvDirty(pid);

        // Identical re-sync does not bump invGen.
        check(!sync.syncInventory(pid, reader), "identical re-sync reports no change");
        eq(sync.getInvGen(pid), 1, "invGen unchanged at 1");
        check(!sync.isInvDirty(pid), "invDirty stays false");

        // Changing ONLY meta_id (same item_hash, count, max_stack) MUST bump invGen.
        metas[0] = 11;
        check(sync.syncInventory(pid, reader), "meta_id change detected");
        eq(sync.getInvGen(pid), 2, "invGen bumped to 2 on meta_id change");

        // Changing ONLY max_stack bumps invGen.
        maxStacks[1] = 32;
        check(sync.syncInventory(pid, reader), "max_stack change detected");
        eq(sync.getInvGen(pid), 3, "invGen bumped to 3");

        // Changing ONLY carried slot 41 bumps invGen.
        hashes[41] = coalHash; counts[41] = 2; maxStacks[41] = 64; metas[41] = 0;
        check(sync.syncInventory(pid, reader), "carried change detected");
        eq(sync.getInvGen(pid), 4, "invGen bumped to 4");

        // Pose update preserves slots and does NOT bump invGen.
        sync.upsertPlayer(pid, 1, 2, "Alex", 0, 5, 6, 7, 1f, 2f, 3, 0);
        eq(sync.getInvGen(pid), 4, "pose update does not bump invGen");
        eq(sync.getSlot(pid, 0).metaId(), 11, "pose update preserves slot meta_id");

        // nextInvGen skips 0 on u32 wrap.
        eq(PlayerInvSync.nextInvGen(0), 1, "nextInvGen(0) == 1");
        eq(PlayerInvSync.nextInvGen(0xFFFFFFFE), 0xFFFFFFFF, "nextInvGen(max-1) == max");
        eq(PlayerInvSync.nextInvGen(0xFFFFFFFF), 1, "nextInvGen(max) wraps to 1, skipping 0");
    }

    private static void testPlayerInvSyncTwoPlayerIsolationAndCommands() {
        ComponentInternBridge bridge = new ComponentInternBridge();
        MockStackSerializer serializer = new MockStackSerializer();
        PlayerInvSync sync = new PlayerInvSync();

        final long p1 = 101L;
        final long p2 = 202L;
        final long pickHash = ComponentInternBridge.xxh64("minecraft:diamond_pickaxe");
        final long pearlHash = ComponentInternBridge.xxh64("minecraft:ender_pearl");
        final long diaHash = ComponentInternBridge.xxh64("minecraft:diamond");
        final ItemMaxStackResolver maxStacks = new ItemMaxStackResolver() {
            @Override
            public int maxStackForItem(long itemHash) {
                if (itemHash == pickHash) {
                    return 1;
                }
                if (itemHash == pearlHash) {
                    return 16;
                }
                if (itemHash == diaHash) {
                    return 64;
                }
                return 0;
            }
        };

        sync.upsertPlayer(p1, 1, 1, "Player1", 0, 0, 64, 0, 0, 0, 0, 0);
        sync.upsertPlayer(p2, 2, 2, "Player2", 0, 10, 64, 0, 0, 0, 0, 0);
        sync.syncSlot(p1, 0, diaHash, 10, 64, 0);
        int p1GenBefore = sync.getInvGen(p1);

        MockItemStack pick = new MockItemStack(
                pickHash, 1, 88, "P2 Pick",
                Collections.singletonList(EnchantmentEntry.named("minecraft:silk_touch", 1)),
                Collections.singletonList("Owned by P2"));
        int pickMeta = bridge.internStack(pick, serializer);

        // Player 2 click sends CMD_SET_PLAYER_SLOT targeting p2 (amount 99 -> clamped to 1).
        byte[] cmdP2 = PlayerInvSync.encodeSetPlayerSlotCmd(0, 99, pickHash, p2, pickMeta);

        // Validating p2's command against p1 MUST fail closed with PLAYER_MISMATCH.
        ValidatedCommand wrongPlayer = sync.validateCommandForTrackedPlayer(
                PlayerInvSync.CMD_SET_PLAYER_SLOT, p1, cmdP2, 0, cmdP2.length, bridge, maxStacks);
        check(!wrongPlayer.isAccepted() && wrongPlayer.rejectReason() == RejectReason.PLAYER_MISMATCH,
                "p2 command rejected against p1");
        check(!sync.applyCommandToMirror(wrongPlayer), "rejected command does not apply");

        // Validating against p2 succeeds, clamps count to 1, and preserves pickMeta.
        ValidatedCommand okP2 = sync.validateCommandForTrackedPlayer(
                PlayerInvSync.CMD_SET_PLAYER_SLOT, p2, cmdP2, 0, cmdP2.length, bridge, maxStacks);
        check(okP2.isAccepted(), "p2 command accepted");
        eq(okP2.playerEntityId(), p2, "target player is p2");
        eq(okP2.slot(), 0, "slot is 0");
        eq(okP2.count(), 1, "count clamped 99 -> 1");
        eq(okP2.maxStack(), 1, "maxStack == 1");
        eq(okP2.metaId(), pickMeta, "meta_id preserved");
        MockItemStack rebuilt = bridge.decodeStack(okP2.itemHash(), okP2.count(), okP2.metaId(), serializer);
        check(pick.equals(rebuilt), "reconstructed p2 pick matches 100%");

        check(sync.applyCommandToMirror(okP2), "applied to p2 mirror");
        // Player 1 is completely untouched.
        check(MirrorStack.of(diaHash, 10, 64, 0).equals(sync.getSlot(p1, 0)), "p1 slot 0 untouched");
        eq(sync.getInvGen(p1), p1GenBefore, "p1 invGen untouched");
        check(MirrorStack.of(pickHash, 1, 1, pickMeta).equals(sync.getSlot(p2, 0)), "p2 slot 0 updated");
        eq(sync.getInvGen(p2), 1, "p2 invGen bumped to 1");

        // Player 2 CMD_SET_CARRIED clamps 50 pearls -> 16 and leaves p1 carried empty.
        byte[] carCmd = PlayerInvSync.encodeSetCarriedCmd(50, 0, pearlHash, p2);
        ValidatedCommand okCar = sync.validateCommandForTrackedPlayer(
                PlayerInvSync.CMD_SET_CARRIED, p2, carCmd, 0, carCmd.length, bridge, maxStacks);
        check(okCar.isAccepted() && okCar.slot() == 41 && okCar.count() == 16, "carried clamped to 16");
        check(sync.applyCommandToMirror(okCar), "carried applied to p2");
        check(sync.getCarried(p1).isEmpty(), "p1 carried still empty");
        eq(sync.getCarried(p2).count(), 16, "p2 carried count == 16");

        // Player 2 CMD_DROP_ITEM clamps 99 pearls -> 16 and does not alter mirror slots.
        byte[] dropCmd = PlayerInvSync.encodeDropItemCmd(99, pickMeta, pearlHash, p2);
        int p2GenBeforeDrop = sync.getInvGen(p2);
        ValidatedCommand okDrop = sync.validateCommandForTrackedPlayer(
                PlayerInvSync.CMD_DROP_ITEM, p2, dropCmd, 0, dropCmd.length, bridge, maxStacks);
        check(okDrop.isAccepted() && okDrop.slot() == -1 && okDrop.count() == 16 && okDrop.metaId() == pickMeta,
                "drop clamped and kept meta_id");
        check(sync.applyCommandToMirror(okDrop), "drop accepted for tracked player");
        eq(sync.getInvGen(p2), p2GenBeforeDrop, "drop does not alter mirror slots");
    }

    private static void testPlayerInvSyncCommandValidationEdgeCases() {
        ComponentInternBridge bridge = new ComponentInternBridge(4, 4096L);
        PlayerInvSync sync = new PlayerInvSync();
        long pid = 55L;
        long diaHash = ComponentInternBridge.xxh64("minecraft:diamond");
        sync.registerPlayer(pid);

        // Unknown meta_id fails closed across all three opcodes.
        byte[] badMetaSlot = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, diaHash, pid, 0x12345);
        ValidatedCommand r1 = PlayerInvSync.validateCommand(
                PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, badMetaSlot, 0, badMetaSlot.length, bridge, 64);
        check(!r1.isAccepted() && r1.rejectReason() == RejectReason.UNKNOWN_META_ID && r1.canonicalMcp1() == null,
                "SET_PLAYER_SLOT unknown meta_id rejected fail-closed");

        byte[] badMetaCar = PlayerInvSync.encodeSetCarriedCmd(1, 0x12345, diaHash, pid);
        ValidatedCommand r2 = PlayerInvSync.validateCommand(
                PlayerInvSync.CMD_SET_CARRIED, pid, badMetaCar, 0, badMetaCar.length, bridge, 64);
        check(!r2.isAccepted() && r2.rejectReason() == RejectReason.UNKNOWN_META_ID,
                "SET_CARRIED unknown meta_id rejected fail-closed");

        byte[] badMetaDrop = PlayerInvSync.encodeDropItemCmd(1, 0x12345, diaHash, pid);
        ValidatedCommand r3 = PlayerInvSync.validateCommand(
                PlayerInvSync.CMD_DROP_ITEM, pid, badMetaDrop, 0, badMetaDrop.length, bridge, 64);
        check(!r3.isAccepted() && r3.rejectReason() == RejectReason.UNKNOWN_META_ID,
                "DROP_ITEM unknown meta_id rejected fail-closed");

        // Evicted meta_id also fails closed.
        int tempMeta = bridge.internCanonical(makePatch("marrow:temp", 1));
        bridge.release(tempMeta);
        bridge.evictUnreferenced();
        byte[] evictedCmd = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, diaHash, pid, tempMeta);
        ValidatedCommand rEv = PlayerInvSync.validateCommand(
                PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, evictedCmd, 0, evictedCmd.length, bridge, 64);
        check(!rEv.isAccepted() && rEv.rejectReason() == RejectReason.UNKNOWN_META_ID,
                "evicted meta_id rejected fail-closed");

        // Null bridge with non-zero meta_id rejected fail-closed.
        ValidatedCommand rNullBridge = PlayerInvSync.validateCommand(
                PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, badMetaSlot, 0, badMetaSlot.length, null, 64);
        check(!rNullBridge.isAccepted() && rNullBridge.rejectReason() == RejectReason.UNKNOWN_META_ID,
                "null bridge rejects non-zero meta_id");

        // Slot bounds for CMD_SET_PLAYER_SLOT (0..40).
        int[] badSlots = { -1, 41, 99, Integer.MIN_VALUE };
        for (int s : badSlots) {
            byte[] bs = PlayerInvSync.encodeSetPlayerSlotCmd(s, 1, diaHash, pid, 0);
            ValidatedCommand rs = PlayerInvSync.validateCommand(
                    PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, bs, 0, bs.length, bridge, 64);
            check(!rs.isAccepted() && rs.rejectReason() == RejectReason.INVALID_SLOT, "bad slot rejected: " + s);
        }

        // Legacy truncated 16 B / 12 B payloads and trailing bytes rejected.
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, new byte[16], 0, 16, bridge, 64)
                .rejectReason() == RejectReason.INVALID_PAYLOAD_LENGTH, "16 B SET_PLAYER_SLOT rejected");
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, new byte[29], 0, 29, bridge, 64)
                .rejectReason() == RejectReason.INVALID_PAYLOAD_LENGTH, "29 B SET_PLAYER_SLOT rejected");
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_SET_CARRIED, pid, new byte[12], 0, 12, bridge, 64)
                .rejectReason() == RejectReason.INVALID_PAYLOAD_LENGTH, "12 B SET_CARRIED rejected");
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_DROP_ITEM, pid, new byte[25], 0, 25, bridge, 64)
                .rejectReason() == RejectReason.INVALID_PAYLOAD_LENGTH, "25 B DROP_ITEM rejected");

        // Unsupported opcode, playerEntityId == 0, unknown tracked player.
        check(PlayerInvSync.validateCommand(28, pid, new byte[24], 0, 24, bridge, 64)
                .rejectReason() == RejectReason.UNSUPPORTED_OPCODE, "unsupported opcode rejected");
        byte[] zeroCmdPlayer = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, diaHash, 0L, 0);
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, zeroCmdPlayer, 0, 28, bridge, 64)
                .rejectReason() == RejectReason.INVALID_PLAYER_ID, "cmd player 0 rejected");
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_SET_PLAYER_SLOT, 0L, zeroCmdPlayer, 0, 28, bridge, 64)
                .rejectReason() == RejectReason.INVALID_PLAYER_ID, "target player 0 rejected");
        byte[] untrackedCmd = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, diaHash, 999L, 0);
        check(sync.validateCommandForTrackedPlayer(PlayerInvSync.CMD_SET_PLAYER_SLOT, 999L, untrackedCmd, 0, 28, bridge,
                new ItemMaxStackResolver() {
                    @Override
                    public int maxStackForItem(long itemHash) {
                        return 64;
                    }
                }).rejectReason() == RejectReason.UNKNOWN_PLAYER, "untracked player rejected");

        // Clear slot (amount <= 0 or itemHash == 0) accepted for SET_PLAYER_SLOT / SET_CARRIED.
        byte[] clearNeg = PlayerInvSync.encodeSetPlayerSlotCmd(5, Integer.MIN_VALUE, diaHash, pid, 0);
        ValidatedCommand rc = PlayerInvSync.validateCommand(
                PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, clearNeg, 0, 28, bridge, 64);
        check(rc.isAccepted() && rc.isEmptyStack() && rc.count() == 0 && rc.itemHash() == 0L && rc.metaId() == 0,
                "negative amount clears slot");
        byte[] clearCar = PlayerInvSync.encodeSetCarriedCmd(0, 0, diaHash, pid);
        ValidatedCommand rcc = PlayerInvSync.validateCommand(
                PlayerInvSync.CMD_SET_CARRIED, pid, clearCar, 0, 24, bridge, 64);
        check(rcc.isAccepted() && rcc.isEmptyStack() && rcc.slot() == 41, "zero amount clears carried");

        // DROP_ITEM with amount <= 0 or itemHash == 0 rejected as EMPTY_DROP.
        byte[] dropZero = PlayerInvSync.encodeDropItemCmd(0, 0, diaHash, pid);
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_DROP_ITEM, pid, dropZero, 0, 24, bridge, 64)
                .rejectReason() == RejectReason.EMPTY_DROP, "drop 0 rejected");
        byte[] dropAir = PlayerInvSync.encodeDropItemCmd(5, 0, 0L, pid);
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_DROP_ITEM, pid, dropAir, 0, 24, bridge, 64)
                .rejectReason() == RejectReason.EMPTY_DROP, "drop air rejected");

        // Unknown item (maxStack <= 0) rejected.
        byte[] unknownItem = PlayerInvSync.encodeSetPlayerSlotCmd(0, 5, 0xCAFEBABEL, pid, 0);
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, unknownItem, 0, 28, bridge, 0)
                .rejectReason() == RejectReason.UNKNOWN_ITEM, "unknown item rejected");
    }

    // -----------------------------------------------------------------------
    // JniNativeBackend concurrent shutdown regression test
    // -----------------------------------------------------------------------

    // -----------------------------------------------------------------------
    // Modern DFU enchantment decode regression test (1.21.1 and 26.1.2)
    // -----------------------------------------------------------------------

    private static volatile DfuTestHarness activeDfuHarness;

    public static Object newDfuJavaOpsForTest() {
        return Objects.requireNonNull(activeDfuHarness, "activeDfuHarness").javaOpsProxy;
    }

    public static Object newDfuEmptyPatchForTest() {
        return Objects.requireNonNull(activeDfuHarness, "activeDfuHarness").newPatchProxy(
                Collections.<Object, Optional<Object>>emptyMap());
    }

    public static Object newDfuPatchBuilderForTest() {
        return Objects.requireNonNull(activeDfuHarness, "activeDfuHarness").newBuilderProxy();
    }

    public static Object getDfuMinecraftForTest() {
        DfuTestHarness h = activeDfuHarness;
        return h == null ? null : h.mcProxy;
    }

    public static final class DfuStubResLoc {
        public final String value;

        private DfuStubResLoc(String value) {
            this.value = value;
        }

        public static DfuStubResLoc tryParse(String s) {
            return (s == null || s.indexOf(':') <= 0) ? null : new DfuStubResLoc(s);
        }

        @Override
        public String toString() {
            return value;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof DfuStubResLoc) && value.equals(((DfuStubResLoc) o).value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }
    }

    public static final class DfuStubRegistry {
        private final Map<Object, DfuStubResLoc> toKey = new HashMap<Object, DfuStubResLoc>();
        private final Map<DfuStubResLoc, Object> toType = new HashMap<DfuStubResLoc, Object>();

        void register(String key, Object type) {
            DfuStubResLoc rl = DfuStubResLoc.tryParse(key);
            toKey.put(type, rl);
            toType.put(rl, type);
        }

        public DfuStubResLoc getKey(Object type) {
            return toKey.get(type);
        }

        public Object get(DfuStubResLoc id) {
            return toType.get(id);
        }

        public Object getValue(DfuStubResLoc id) {
            return toType.get(id);
        }
    }

    private static final class DecodedEnchantments {
        final Map<String, Integer> levels;

        DecodedEnchantments(Map<String, Integer> levels) {
            this.levels = Collections.unmodifiableMap(new LinkedHashMap<String, Integer>(levels));
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof DecodedEnchantments) && levels.equals(((DecodedEnchantments) o).levels);
        }

        @Override
        public int hashCode() {
            return levels.hashCode();
        }
    }

    private static final class MiniInterfaceWriter {
        private final ByteArrayOutputStream cpBytes = new ByteArrayOutputStream();
        private final DataOutputStream cp = new DataOutputStream(cpBytes);
        private final Map<String, Integer> cpIndex = new HashMap<String, Integer>();
        private int cpCount = 1;
        private final String thisName;
        private final List<String> interfaces = new ArrayList<String>();
        private final List<String[]> fields = new ArrayList<String[]>();
        private final List<String[]> abstractMethods = new ArrayList<String[]>();
        private String clinitField;
        private String clinitDesc;
        private String clinitType;
        private String clinitHelper;
        private String staticMethodName;
        private String staticMethodDesc;
        private String staticMethodType;
        private String staticMethodHelper;

        MiniInterfaceWriter(String thisName) {
            this.thisName = thisName;
        }

        MiniInterfaceWriter addInterface(String iface) {
            interfaces.add(iface);
            return this;
        }

        MiniInterfaceWriter addAbstractMethod(String name, String desc) {
            abstractMethods.add(new String[] { name, desc });
            return this;
        }

        MiniInterfaceWriter addStaticFinalFromHelper(String name, String typeInternal, String helperName) {
            String desc = "L" + typeInternal + ";";
            fields.add(new String[] { name, desc });
            this.clinitField = name;
            this.clinitDesc = desc;
            this.clinitType = typeInternal;
            this.clinitHelper = helperName;
            return this;
        }

        MiniInterfaceWriter addStaticMethodFromHelper(String name, String typeInternal, String helperName) {
            this.staticMethodName = name;
            this.staticMethodDesc = "()L" + typeInternal + ";";
            this.staticMethodType = typeInternal;
            this.staticMethodHelper = helperName;
            return this;
        }

        private int utf8(String s) throws IOException {
            String k = "U:" + s;
            Integer existing = cpIndex.get(k);
            if (existing != null) {
                return existing.intValue();
            }
            int idx = cpCount++;
            cp.writeByte(1);
            cp.writeUTF(s);
            cpIndex.put(k, Integer.valueOf(idx));
            return idx;
        }

        private int cls(String internal) throws IOException {
            String k = "C:" + internal;
            Integer existing = cpIndex.get(k);
            if (existing != null) {
                return existing.intValue();
            }
            int u = utf8(internal);
            int idx = cpCount++;
            cp.writeByte(7);
            cp.writeShort(u);
            cpIndex.put(k, Integer.valueOf(idx));
            return idx;
        }

        private int nat(String name, String desc) throws IOException {
            String k = "N:" + name + ":" + desc;
            Integer existing = cpIndex.get(k);
            if (existing != null) {
                return existing.intValue();
            }
            int n = utf8(name);
            int d = utf8(desc);
            int idx = cpCount++;
            cp.writeByte(12);
            cp.writeShort(n);
            cp.writeShort(d);
            cpIndex.put(k, Integer.valueOf(idx));
            return idx;
        }

        private int ref(int tag, String owner, String name, String desc) throws IOException {
            String k = tag + ":" + owner + ":" + name + ":" + desc;
            Integer existing = cpIndex.get(k);
            if (existing != null) {
                return existing.intValue();
            }
            int c = cls(owner);
            int nt = nat(name, desc);
            int idx = cpCount++;
            cp.writeByte(tag);
            cp.writeShort(c);
            cp.writeShort(nt);
            cpIndex.put(k, Integer.valueOf(idx));
            return idx;
        }

        byte[] toByteArray() throws IOException {
            String owner = EventAndComponentTest.class.getName().replace('.', '/');
            int thisIdx = cls(thisName);
            int superIdx = cls("java/lang/Object");
            int[] ifaceIdx = new int[interfaces.size()];
            for (int i = 0; i < interfaces.size(); i++) {
                ifaceIdx[i] = cls(interfaces.get(i));
            }
            int[][] fieldIdx = new int[fields.size()][2];
            for (int i = 0; i < fields.size(); i++) {
                fieldIdx[i][0] = utf8(fields.get(i)[0]);
                fieldIdx[i][1] = utf8(fields.get(i)[1]);
            }
            int[][] absIdx = new int[abstractMethods.size()][2];
            for (int i = 0; i < abstractMethods.size(); i++) {
                absIdx[i][0] = utf8(abstractMethods.get(i)[0]);
                absIdx[i][1] = utf8(abstractMethods.get(i)[1]);
            }
            int codeAttrIdx = (clinitField != null || staticMethodName != null) ? utf8("Code") : 0;
            int clinitNameIdx = 0;
            int clinitDescIdx = 0;
            int clinitCallIdx = 0;
            int clinitCastIdx = 0;
            int clinitPutIdx = 0;
            if (clinitField != null) {
                clinitNameIdx = utf8("<clinit>");
                clinitDescIdx = utf8("()V");
                clinitCallIdx = ref(10, owner, clinitHelper, "()Ljava/lang/Object;");
                clinitCastIdx = cls(clinitType);
                clinitPutIdx = ref(9, thisName, clinitField, clinitDesc);
            }
            int smNameIdx = 0;
            int smDescIdx = 0;
            int smCallIdx = 0;
            int smCastIdx = 0;
            if (staticMethodName != null) {
                smNameIdx = utf8(staticMethodName);
                smDescIdx = utf8(staticMethodDesc);
                smCallIdx = ref(10, owner, staticMethodHelper, "()Ljava/lang/Object;");
                smCastIdx = cls(staticMethodType);
            }

            cp.flush();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(out);
            dos.writeInt(0xCAFEBABE);
            dos.writeShort(0);
            dos.writeShort(52);
            dos.writeShort(cpCount);
            dos.write(cpBytes.toByteArray());
            dos.writeShort(0x0601);
            dos.writeShort(thisIdx);
            dos.writeShort(superIdx);
            dos.writeShort(ifaceIdx.length);
            for (int i = 0; i < ifaceIdx.length; i++) {
                dos.writeShort(ifaceIdx[i]);
            }
            dos.writeShort(fieldIdx.length);
            for (int i = 0; i < fieldIdx.length; i++) {
                dos.writeShort(0x0019);
                dos.writeShort(fieldIdx[i][0]);
                dos.writeShort(fieldIdx[i][1]);
                dos.writeShort(0);
            }
            int methodCount = absIdx.length + (clinitField != null ? 1 : 0) + (staticMethodName != null ? 1 : 0);
            dos.writeShort(methodCount);
            for (int i = 0; i < absIdx.length; i++) {
                dos.writeShort(0x0401);
                dos.writeShort(absIdx[i][0]);
                dos.writeShort(absIdx[i][1]);
                dos.writeShort(0);
            }
            if (clinitField != null) {
                dos.writeShort(0x0008);
                dos.writeShort(clinitNameIdx);
                dos.writeShort(clinitDescIdx);
                dos.writeShort(1);
                dos.writeShort(codeAttrIdx);
                dos.writeInt(22);
                dos.writeShort(1);
                dos.writeShort(0);
                dos.writeInt(10);
                dos.writeByte(0xB8);
                dos.writeShort(clinitCallIdx);
                dos.writeByte(0xC0);
                dos.writeShort(clinitCastIdx);
                dos.writeByte(0xB3);
                dos.writeShort(clinitPutIdx);
                dos.writeByte(0xB1);
                dos.writeShort(0);
                dos.writeShort(0);
            }
            if (staticMethodName != null) {
                dos.writeShort(0x0009);
                dos.writeShort(smNameIdx);
                dos.writeShort(smDescIdx);
                dos.writeShort(1);
                dos.writeShort(codeAttrIdx);
                dos.writeInt(19);
                dos.writeShort(1);
                dos.writeShort(0);
                dos.writeInt(7);
                dos.writeByte(0xB8);
                dos.writeShort(smCallIdx);
                dos.writeByte(0xC0);
                dos.writeShort(smCastIdx);
                dos.writeByte(0xB0);
                dos.writeShort(0);
                dos.writeShort(0);
            }
            dos.writeShort(0);
            dos.flush();
            return out.toByteArray();
        }
    }

    private static final class DfuTestHarness {
        private static final String I_OPS = "com/mojang/serialization/DynamicOps";
        private static final String I_DR = "com/mojang/serialization/DataResult";
        private static final String I_CODEC = "com/mojang/serialization/Codec";
        private static final String I_JAVA_OPS = "com/mojang/serialization/JavaOps";
        private static final String I_TYPE = "com/marrow/hostcore/DfuStubCompType";
        private static final String I_PATCH = "com/marrow/hostcore/DfuStubPatch";
        private static final String I_BUILDER = "com/marrow/hostcore/DfuStubBuilder";
        private static final String I_STACK = "com/marrow/hostcore/DfuStubStack";
        private static final String I_REG_OPS = "com/marrow/hostcore/DfuStubRegistryOps";
        private static final String I_HOLDERS_21 = "com/marrow/hostcore/DfuStubHolders21";
        private static final String I_HOLDERS_26 = "com/marrow/hostcore/DfuStubHolders26";
        private static final String I_SRV_21 = "com/marrow/hostcore/DfuStubServer21";
        private static final String I_SRV_26 = "com/marrow/hostcore/DfuStubServer26";
        private static final String I_CONN_21 = "com/marrow/hostcore/DfuStubConn21";
        private static final String I_CONN_26 = "com/marrow/hostcore/DfuStubConn26";
        private static final String I_MC = "com/marrow/hostcore/DfuStubMinecraft";

        final ClassLoader loader;
        final Class<?> drCls;
        final Class<?> codecCls;
        final Class<?> typeCls;
        final Class<?> patchCls;
        final Class<?> builderCls;
        final Class<?> stackCls;
        final Class<?> regOpsCls;
        final Class<?> holders21Cls;
        final Class<?> holders26Cls;
        final Class<?> srv21Cls;
        final Class<?> srv26Cls;
        final Class<?> conn21Cls;
        final Class<?> conn26Cls;
        final Class<?> mcCls;
        final Object javaOpsProxy;
        final Object mcProxy;
        final DfuStubRegistry registry = new DfuStubRegistry();
        final Map<Object, Map<Object, Optional<Object>>> patchMaps =
                new java.util.IdentityHashMap<Object, Map<Object, Optional<Object>>>();
        final Map<Object, Object> regOpsOwners = new java.util.IdentityHashMap<Object, Object>();
        final Map<Object, java.util.Set<String>> providerEnchantments = new java.util.IdentityHashMap<Object, java.util.Set<String>>();
        final AtomicInteger parseCalls = new AtomicInteger();
        final AtomicInteger encodeCalls = new AtomicInteger();
        final AtomicInteger createContextCalls = new AtomicInteger();
        final AtomicReference<Object> lastParsedInput = new AtomicReference<Object>();
        final AtomicReference<Object> lastParsedOps = new AtomicReference<Object>();
        final AtomicReference<Object> lastEncodedOps = new AtomicReference<Object>();
        final boolean isModern26;
        volatile Object activeServerProvider;
        volatile Object activeConnProvider;
        volatile Object activeServerProxy;
        volatile Object activeConnProxy;
        volatile Object requiredEncodeOwner;

        DfuTestHarness(boolean isModern26, DfuTestHarness shared) throws Exception {
            this.isModern26 = isModern26;
            if (shared != null) {
                this.loader = shared.loader;
                this.drCls = shared.drCls;
                this.codecCls = shared.codecCls;
                this.typeCls = shared.typeCls;
                this.patchCls = shared.patchCls;
                this.builderCls = shared.builderCls;
                this.stackCls = shared.stackCls;
                this.regOpsCls = shared.regOpsCls;
                this.holders21Cls = shared.holders21Cls;
                this.holders26Cls = shared.holders26Cls;
                this.srv21Cls = shared.srv21Cls;
                this.srv26Cls = shared.srv26Cls;
                this.conn21Cls = shared.conn21Cls;
                this.conn26Cls = shared.conn26Cls;
                this.mcCls = shared.mcCls;
                this.javaOpsProxy = shared.javaOpsProxy;
                this.mcProxy = newMinecraftProxy();
                this.patchMaps.putAll(shared.patchMaps);
                return;
            }
            final Map<String, byte[]> defs = new HashMap<String, byte[]>();
            defs.put(I_OPS.replace('/', '.'), new MiniInterfaceWriter(I_OPS).toByteArray());
            defs.put(I_DR.replace('/', '.'), new MiniInterfaceWriter(I_DR)
                    .addAbstractMethod("result", "()Ljava/util/Optional;")
                    .toByteArray());
            defs.put(I_CODEC.replace('/', '.'), new MiniInterfaceWriter(I_CODEC)
                    .addAbstractMethod("parse", "(L" + I_OPS + ";Ljava/lang/Object;)L" + I_DR + ";")
                    .addAbstractMethod("encodeStart", "(L" + I_OPS + ";Ljava/lang/Object;)L" + I_DR + ";")
                    .toByteArray());
            defs.put(I_JAVA_OPS.replace('/', '.'), new MiniInterfaceWriter(I_JAVA_OPS)
                    .addInterface(I_OPS)
                    .addStaticFinalFromHelper("INSTANCE", I_OPS, "newDfuJavaOpsForTest")
                    .toByteArray());
            defs.put(I_TYPE.replace('/', '.'), new MiniInterfaceWriter(I_TYPE)
                    .addAbstractMethod("codec", "()L" + I_CODEC + ";")
                    .toByteArray());
            defs.put(I_PATCH.replace('/', '.'), new MiniInterfaceWriter(I_PATCH)
                    .addStaticFinalFromHelper("EMPTY", I_PATCH, "newDfuEmptyPatchForTest")
                    .addStaticMethodFromHelper("builder", I_BUILDER, "newDfuPatchBuilderForTest")
                    .addAbstractMethod("isEmpty", "()Z")
                    .addAbstractMethod("entrySet", "()Ljava/util/Set;")
                    .toByteArray());
            defs.put(I_BUILDER.replace('/', '.'), new MiniInterfaceWriter(I_BUILDER)
                    .addAbstractMethod("set", "(L" + I_TYPE + ";Ljava/lang/Object;)L" + I_BUILDER + ";")
                    .addAbstractMethod("remove", "(L" + I_TYPE + ";)L" + I_BUILDER + ";")
                    .addAbstractMethod("build", "()L" + I_PATCH + ";")
                    .toByteArray());
            defs.put(I_STACK.replace('/', '.'), new MiniInterfaceWriter(I_STACK)
                    .addAbstractMethod("getComponentsPatch", "()L" + I_PATCH + ";")
                    .toByteArray());
            defs.put(I_REG_OPS.replace('/', '.'), new MiniInterfaceWriter(I_REG_OPS)
                    .addInterface(I_OPS)
                    .toByteArray());
            // Obfuscated-style method names for 1.21.1 structural discovery.
            defs.put(I_HOLDERS_21.replace('/', '.'), new MiniInterfaceWriter(I_HOLDERS_21)
                    .addAbstractMethod("a", "(L" + I_OPS + ";)L" + I_REG_OPS + ";")
                    .toByteArray());
            defs.put(I_SRV_21.replace('/', '.'), new MiniInterfaceWriter(I_SRV_21)
                    .addAbstractMethod("bc", "()L" + I_HOLDERS_21 + ";")
                    .toByteArray());
            defs.put(I_CONN_21.replace('/', '.'), new MiniInterfaceWriter(I_CONN_21)
                    .addAbstractMethod("v", "()L" + I_HOLDERS_21 + ";")
                    .toByteArray());
            // Unobfuscated Mojang method names for 26.1.2 discovery.
            defs.put(I_HOLDERS_26.replace('/', '.'), new MiniInterfaceWriter(I_HOLDERS_26)
                    .addAbstractMethod("createSerializationContext", "(L" + I_OPS + ";)L" + I_REG_OPS + ";")
                    .toByteArray());
            defs.put(I_SRV_26.replace('/', '.'), new MiniInterfaceWriter(I_SRV_26)
                    .addAbstractMethod("registryAccess", "()L" + I_HOLDERS_26 + ";")
                    .toByteArray());
            defs.put(I_CONN_26.replace('/', '.'), new MiniInterfaceWriter(I_CONN_26)
                    .addAbstractMethod("registryAccess", "()L" + I_HOLDERS_26 + ";")
                    .toByteArray());
            defs.put(I_MC.replace('/', '.'), new MiniInterfaceWriter(I_MC)
                    .addStaticMethodFromHelper("getInstance", I_MC, "getDfuMinecraftForTest")
                    .addAbstractMethod("getSingleplayerServer", "()Ljava/lang/Object;")
                    .addAbstractMethod("getConnection", "()Ljava/lang/Object;")
                    .toByteArray());

            this.loader = new ClassLoader(EventAndComponentTest.class.getClassLoader()) {
                @Override
                protected Class<?> findClass(String name) throws ClassNotFoundException {
                    byte[] raw = defs.get(name);
                    if (raw == null) {
                        throw new ClassNotFoundException(name);
                    }
                    return defineClass(name, raw, 0, raw.length);
                }
            };
            Class<?> opsCls = Class.forName(I_OPS.replace('/', '.'), false, loader);
            this.drCls = Class.forName(I_DR.replace('/', '.'), false, loader);
            this.codecCls = Class.forName(I_CODEC.replace('/', '.'), false, loader);
            this.typeCls = Class.forName(I_TYPE.replace('/', '.'), false, loader);
            this.patchCls = Class.forName(I_PATCH.replace('/', '.'), false, loader);
            this.builderCls = Class.forName(I_BUILDER.replace('/', '.'), false, loader);
            this.stackCls = Class.forName(I_STACK.replace('/', '.'), false, loader);
            this.regOpsCls = Class.forName(I_REG_OPS.replace('/', '.'), false, loader);
            this.holders21Cls = Class.forName(I_HOLDERS_21.replace('/', '.'), false, loader);
            this.holders26Cls = Class.forName(I_HOLDERS_26.replace('/', '.'), false, loader);
            this.srv21Cls = Class.forName(I_SRV_21.replace('/', '.'), false, loader);
            this.srv26Cls = Class.forName(I_SRV_26.replace('/', '.'), false, loader);
            this.conn21Cls = Class.forName(I_CONN_21.replace('/', '.'), false, loader);
            this.conn26Cls = Class.forName(I_CONN_26.replace('/', '.'), false, loader);
            this.mcCls = Class.forName(I_MC.replace('/', '.'), false, loader);
            this.javaOpsProxy = newProxy(opsCls, "JavaOps", null);
            this.mcProxy = newMinecraftProxy();
        }

        private Object newMinecraftProxy() {
            return newProxy(mcCls, "Minecraft", new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if ("getSingleplayerServer".equals(method.getName())) {
                        return activeServerProxy;
                    }
                    if ("getConnection".equals(method.getName())) {
                        return activeConnProxy;
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
            });
        }

        Object newHolderProvider(final String label, String... knownEnchantments) {
            final java.util.Set<String> known = new java.util.HashSet<String>(Arrays.asList(knownEnchantments));
            Class<?> cls = isModern26 ? holders26Cls : holders21Cls;
            final Object provider = newProxy(cls, "HolderProvider(" + label + ")", new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if (args != null && args.length == 1 && args[0] == javaOpsProxy) {
                        createContextCalls.incrementAndGet();
                        Object rops = newProxy(regOpsCls, "RegistryOps(" + label + ")", null);
                        regOpsOwners.put(rops, proxy);
                        return rops;
                    }
                    throw new UnsupportedOperationException(label + "." + method.getName());
                }
            });
            providerEnchantments.put(provider, known);
            return provider;
        }

        void setActiveServerProvider(final Object provider) {
            this.activeServerProvider = provider;
            if (provider == null) {
                this.activeServerProxy = null;
                return;
            }
            Class<?> cls = isModern26 ? srv26Cls : srv21Cls;
            this.activeServerProxy = newProxy(cls, "MinecraftServer", new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    return provider;
                }
            });
        }

        void setActiveConnProvider(final Object provider) {
            this.activeConnProvider = provider;
            if (provider == null) {
                this.activeConnProxy = null;
                return;
            }
            Class<?> cls = isModern26 ? conn26Cls : conn21Cls;
            this.activeConnProxy = newProxy(cls, "ClientPacketListener", new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    return provider;
                }
            });
        }

        Object registerPlainType(final String key) {
            final Object codec = newProxy(codecCls, "Codec(" + key + ")", new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if ("parse".equals(method.getName())) {
                        lastParsedOps.set(args[0]);
                        if (args[0] != javaOpsProxy) {
                            return dataResult(Optional.empty(), "DataResult.error(expected JavaOps)");
                        }
                        return dataResult(Optional.of(args[1]), "DataResult.success");
                    }
                    if ("encodeStart".equals(method.getName())) {
                        lastEncodedOps.set(args[0]);
                        if (args[0] != javaOpsProxy) {
                            return dataResult(Optional.empty(), "DataResult.error(expected JavaOps)");
                        }
                        return dataResult(Optional.of(args[1]), "DataResult.success");
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
            });
            Object type = newProxy(typeCls, "CompType(" + key + ")", new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    return codec;
                }
            });
            registry.register(key, type);
            return type;
        }

        private Object newProxy(Class<?> iface, final String label, final InvocationHandler body) {
            return Proxy.newProxyInstance(loader, new Class<?>[] { iface }, new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                    String name = method.getName();
                    if ("hashCode".equals(name) && method.getParameterCount() == 0) {
                        return Integer.valueOf(System.identityHashCode(proxy));
                    }
                    if ("equals".equals(name) && method.getParameterCount() == 1) {
                        return Boolean.valueOf(proxy == args[0]);
                    }
                    if ("toString".equals(name) && method.getParameterCount() == 0) {
                        return label;
                    }
                    if (body == null) {
                        throw new UnsupportedOperationException(label + "." + name);
                    }
                    return body.invoke(proxy, method, args);
                }
            });
        }

        private Object dataResult(final Optional<Object> opt, String desc) {
            return newProxy(drCls, desc, new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    return opt;
                }
            });
        }

        Object registerEnchantmentType(final String key) {
            final Object codec = newProxy(codecCls, "Codec(" + key + ")", new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    Object ops = args[0];
                    Object owner = regOpsOwners.get(ops);
                    if ("parse".equals(method.getName())) {
                        parseCalls.incrementAndGet();
                        lastParsedOps.set(ops);
                        Object input = args[1];
                        lastParsedInput.set(input);
                        if (!(input instanceof Map<?, ?>)) {
                            return dataResult(Optional.empty(), "DataResult.error(expected map)");
                        }
                        Map<?, ?> top = (Map<?, ?>) input;
                        Map<?, ?> levelsRaw;
                        if (isModern26) {
                            if (top.containsKey("levels")) {
                                return dataResult(Optional.empty(), "DataResult.error(26.1.2 expects flat map)");
                            }
                            levelsRaw = top;
                        } else {
                            if (top.size() != 1 || !(top.get("levels") instanceof Map<?, ?>)) {
                                return dataResult(Optional.empty(), "DataResult.error(1.21.1 expects levels map)");
                            }
                            levelsRaw = (Map<?, ?>) top.get("levels");
                        }
                        if (!levelsRaw.isEmpty() && owner == null) {
                            return dataResult(Optional.empty(), "DataResult.error(Can't access registry)");
                        }
                        java.util.Set<String> known = owner == null ? Collections.<String>emptySet() : providerEnchantments.get(owner);
                        Map<String, Integer> parsed = new LinkedHashMap<String, Integer>();
                        for (Map.Entry<?, ?> e : levelsRaw.entrySet()) {
                            if (!(e.getKey() instanceof String) || !(e.getValue() instanceof Integer)) {
                                return dataResult(Optional.empty(), "DataResult.error(expected string->int)");
                            }
                            String eid = (String) e.getKey();
                            if (known == null || !known.contains(eid)) {
                                return dataResult(Optional.empty(), "DataResult.error(Unknown enchantment: " + eid + ")");
                            }
                            parsed.put(eid, (Integer) e.getValue());
                        }
                        return dataResult(Optional.<Object>of(new DecodedEnchantments(parsed)), "DataResult.success");
                    }
                    if ("encodeStart".equals(method.getName())) {
                        encodeCalls.incrementAndGet();
                        lastEncodedOps.set(ops);
                        if (!(args[1] instanceof DecodedEnchantments)) {
                            return dataResult(Optional.empty(), "DataResult.error(expected DecodedEnchantments)");
                        }
                        DecodedEnchantments de = (DecodedEnchantments) args[1];
                        if (!de.levels.isEmpty()) {
                            if (owner == null) {
                                return dataResult(Optional.empty(), "DataResult.error(Can't access registry)");
                            }
                            Object reqOwner = requiredEncodeOwner;
                            if (reqOwner != null && owner != reqOwner) {
                                return dataResult(Optional.empty(), "DataResult.error(wrong holder owner)");
                            }
                        }
                        if (isModern26) {
                            return dataResult(Optional.<Object>of(new LinkedHashMap<String, Integer>(de.levels)),
                                    "DataResult.success");
                        }
                        Map<String, Object> wrapped = new LinkedHashMap<String, Object>();
                        wrapped.put("levels", new LinkedHashMap<String, Integer>(de.levels));
                        wrapped.put("show_in_tooltip", Boolean.TRUE);
                        return dataResult(Optional.<Object>of(wrapped), "DataResult.success");
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
            });
            Object type = newProxy(typeCls, "CompType(" + key + ")", new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    return codec;
                }
            });
            registry.register(key, type);
            return type;
        }

        Object newPatchProxy(Map<Object, Optional<Object>> entries) {
            final Map<Object, Optional<Object>> copy = new LinkedHashMap<Object, Optional<Object>>(entries);
            Object proxy = newProxy(patchCls, "Patch", new InvocationHandler() {
                @Override
                public Object invoke(Object p, Method method, Object[] args) {
                    if ("isEmpty".equals(method.getName())) {
                        return Boolean.valueOf(copy.isEmpty());
                    }
                    if ("entrySet".equals(method.getName())) {
                        return copy.entrySet();
                    }
                    throw new UnsupportedOperationException(method.getName());
                }
            });
            patchMaps.put(proxy, copy);
            return proxy;
        }

        Object newBuilderProxy() {
            final Map<Object, Optional<Object>> map = new LinkedHashMap<Object, Optional<Object>>();
            return newProxy(builderCls, "Builder", new InvocationHandler() {
                @Override
                public Object invoke(Object p, Method method, Object[] args) {
                    String name = method.getName();
                    if ("set".equals(name)) {
                        map.put(args[0], Optional.of(args[1]));
                        return p;
                    }
                    if ("remove".equals(name)) {
                        map.put(args[0], Optional.<Object>empty());
                        return p;
                    }
                    if ("build".equals(name)) {
                        return newPatchProxy(map);
                    }
                    throw new UnsupportedOperationException(name);
                }
            });
        }

        Object newStackProxy(final Object patch) {
            return newProxy(stackCls, "Stack", new InvocationHandler() {
                @Override
                public Object invoke(Object p, Method method, Object[] args) {
                    return patch;
                }
            });
        }

        SymbolTable buildSymbols(int mcCode) {
            String pRes = DfuStubResLoc.class.getName().replace('.', '/');
            String pReg = DfuStubRegistry.class.getName().replace('.', '/');
            String idMojang = isModern26
                    ? McComponentSerializers.MOJANG_IDENTIFIER
                    : McComponentSerializers.MOJANG_RESOURCE_LOCATION;
            String lookupMethod = isModern26 ? "getValue" : "get";
            List<MvEntry> rows = new ArrayList<MvEntry>();
            rows.add(new MvEntry("C\t" + idMojang, pRes, "", SymbolTable.KIND_CLASS));
            rows.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_TYPE, I_TYPE, "",
                    SymbolTable.KIND_CLASS));
            rows.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_REGISTRY, pReg, "",
                    SymbolTable.KIND_CLASS));
            rows.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH, I_PATCH, "",
                    SymbolTable.KIND_CLASS));
            rows.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER, I_BUILDER, "",
                    SymbolTable.KIND_CLASS));
            rows.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_ITEM_STACK, I_STACK, "",
                    SymbolTable.KIND_CLASS));
            rows.add(new MvEntry("F\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tEMPTY", "EMPTY",
                    "L" + I_PATCH + ";", SymbolTable.KIND_FIELD | SymbolTable.FLAG_STATIC));
            rows.add(new MvEntry(
                    "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_TYPE + "\tcodec\t()L" + I_CODEC + ";",
                    "codec", "()L" + I_CODEC + ";", SymbolTable.KIND_METHOD));
            rows.add(new MvEntry(
                    "M\t" + McComponentSerializers.MOJANG_ITEM_STACK + "\tgetComponentsPatch\t()L"
                            + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + ";",
                    "getComponentsPatch", "()L" + I_PATCH + ";", SymbolTable.KIND_METHOD));
            rows.add(new MvEntry(
                    "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tisEmpty\t()Z",
                    "isEmpty", "()Z", SymbolTable.KIND_METHOD));
            rows.add(new MvEntry(
                    "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tentrySet\t()Ljava/util/Set;",
                    "entrySet", "()Ljava/util/Set;", SymbolTable.KIND_METHOD));
            rows.add(new MvEntry(
                    "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tbuilder\t()L"
                            + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";",
                    "builder", "()L" + I_BUILDER + ";",
                    SymbolTable.KIND_METHOD | SymbolTable.FLAG_STATIC));
            rows.add(new MvEntry(
                    "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + "\tset\t(L"
                            + McComponentSerializers.MOJANG_DATA_COMPONENT_TYPE + ";Ljava/lang/Object;)L"
                            + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";",
                    "set", "(L" + I_TYPE + ";Ljava/lang/Object;)L" + I_BUILDER + ";",
                    SymbolTable.KIND_METHOD));
            rows.add(new MvEntry(
                    "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + "\tremove\t(L"
                            + McComponentSerializers.MOJANG_DATA_COMPONENT_TYPE + ";)L"
                            + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";",
                    "remove", "(L" + I_TYPE + ";)L" + I_BUILDER + ";", SymbolTable.KIND_METHOD));
            rows.add(new MvEntry(
                    "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + "\tbuild\t()L"
                            + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + ";",
                    "build", "()L" + I_PATCH + ";", SymbolTable.KIND_METHOD));
            rows.add(new MvEntry(
                    "M\t" + McComponentSerializers.MOJANG_REGISTRY + "\tgetKey\t(Ljava/lang/Object;)L" + idMojang + ";",
                    "getKey", "(Ljava/lang/Object;)L" + pRes + ";", SymbolTable.KIND_METHOD));
            rows.add(new MvEntry(
                    "M\t" + McComponentSerializers.MOJANG_REGISTRY + "\t" + lookupMethod + "\t(L" + idMojang
                            + ";)Ljava/lang/Object;",
                    lookupMethod, "(L" + pRes + ";)Ljava/lang/Object;", SymbolTable.KIND_METHOD));
            rows.add(new MvEntry(
                    "M\t" + idMojang + "\ttryParse\t(Ljava/lang/String;)L" + idMojang + ";",
                    "tryParse", "(Ljava/lang/String;)L" + pRes + ";",
                    SymbolTable.KIND_METHOD | SymbolTable.FLAG_STATIC));
            String iHolders = isModern26 ? I_HOLDERS_26 : I_HOLDERS_21;
            String iSrv = isModern26 ? I_SRV_26 : I_SRV_21;
            String iConn = isModern26 ? I_CONN_26 : I_CONN_21;
            rows.add(new MvEntry("C\tnet/minecraft/core/HolderLookup$Provider", iHolders, "",
                    SymbolTable.KIND_CLASS));
            rows.add(new MvEntry("C\tnet/minecraft/client/Minecraft", I_MC, "",
                    SymbolTable.KIND_CLASS));
            rows.add(new MvEntry("C\tnet/minecraft/server/MinecraftServer", iSrv, "",
                    SymbolTable.KIND_CLASS));
            rows.add(new MvEntry("C\tnet/minecraft/client/multiplayer/ClientPacketListener", iConn, "",
                    SymbolTable.KIND_CLASS));
            rows.add(new MvEntry(
                    "M\tnet/minecraft/client/Minecraft\tgetInstance\t()Lnet/minecraft/client/Minecraft;",
                    "getInstance", "()L" + I_MC + ";",
                    SymbolTable.KIND_METHOD | SymbolTable.FLAG_STATIC));
            rows.add(new MvEntry(
                    "M\tnet/minecraft/client/Minecraft\tgetSingleplayerServer\t()Lnet/minecraft/client/server/IntegratedServer;",
                    "getSingleplayerServer", "()Ljava/lang/Object;",
                    SymbolTable.KIND_METHOD));
            rows.add(new MvEntry(
                    "M\tnet/minecraft/client/Minecraft\tgetConnection\t()Lnet/minecraft/client/multiplayer/ClientPacketListener;",
                    "getConnection", "()Ljava/lang/Object;",
                    SymbolTable.KIND_METHOD));
            return SymbolTable.parse(SyntheticMvmap.encode(mcCode, rows));
        }
    }

    private static void testModernDfuEnchantmentsDecodeAndRoundTrip() {
        try {
            // Share one child ClassLoader so Java 8 publicLookup loader constraints stay consistent across versions.
            DfuTestHarness shared = new DfuTestHarness(false, null);
            runModernDfuEnchantmentsCase(SymbolTable.MC_1_21_1, false, shared);
            runModernDfuEnchantmentsCase(SymbolTable.MC_26_1_2, true, shared);
        } catch (Exception e) {
            throw new AssertionError("Modern DFU enchantment test failed", e);
        }
    }

    private static void runModernDfuEnchantmentsCase(int mcCode, boolean isModern26, DfuTestHarness shared)
            throws Exception {
        final String tag = isModern26 ? "26.1.2" : "1.21.1";
        final DfuTestHarness h = new DfuTestHarness(isModern26, shared);
        Object tEnch = h.registerEnchantmentType(ComponentInternBridge.KEY_ENCHANTMENTS);
        Object tStored = h.registerEnchantmentType(ComponentInternBridge.KEY_STORED_ENCHANTMENTS);
        Object tDamage = h.registerPlainType(ComponentInternBridge.KEY_DAMAGE);
        Object serverProvider = h.newHolderProvider(
                tag + "-server", "minecraft:sharpness", "minecraft:unbreaking", "minecraft:mending");
        h.setActiveServerProvider(serverProvider);
        HostDiagRing diag = new HostDiagRing();
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        SymbolTable sym = h.buildSymbols(mcCode);

        activeDfuHarness = h;
        try {
            McComponentSerializers.ComponentTypeResolver resolver = isModern26
                    ? McComponentSerializers.SymbolTableComponentTypeResolver.bind26(
                            sym, h.loader, lookup, h.registry, diag)
                    : McComponentSerializers.SymbolTableComponentTypeResolver.bind121(
                            sym, h.loader, lookup, h.registry, diag);
            McComponentSerializers.SymbolTablePatchBridge bridge =
                    McComponentSerializers.SymbolTablePatchBridge.bind(
                            sym, h.loader, lookup, resolver,
                            new McComponentSerializers.HostStackFactory() {
                                @Override
                                public Object createStack(long itemHash, int count, Object hostPatch) {
                                    return h.newStackProxy(hostPatch);
                                }
                            },
                            diag);
            check(bridge.hasDfuCodec(), tag + ": DFU codec bound");
            McComponentSerializers.ModernComponentSerializer ser =
                    new McComponentSerializers.ModernComponentSerializer(
                            McComponentSerializers.NbtOpsCodec.DEFAULT, bridge, diag);

            // 1. Named minecraft:enchantments (sharpness 3) decodes and round-trips to identical MCP1.
            byte[] mcpSharp = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentEntry.present(ComponentInternBridge.KEY_ENCHANTMENTS,
                            ComponentInternBridge.encodeEnchantmentsPayload(Collections.singletonList(
                                    EnchantmentEntry.named("minecraft:sharpness", 3))))));
            McComponentSerializers.ModernStack decSharp = ser.decodeStack(42L, 1, 1, mcpSharp);
            check(decSharp != null && decSharp.hostPatch() != null && decSharp.hostStack() != null,
                    tag + ": sharpness 3 decoded into host stack");
            Map<Object, Optional<Object>> patchSharp = h.patchMaps.get(decSharp.hostPatch());
            DecodedEnchantments expectedSharp = new DecodedEnchantments(
                    Collections.singletonMap("minecraft:sharpness", Integer.valueOf(3)));
            check(expectedSharp.equals(patchSharp.get(tEnch).get()), tag + ": host patch retains sharpness 3");
            check(h.lastParsedInput.get() instanceof Map<?, ?>
                    && ((Map<?, ?>) h.lastParsedInput.get()).containsKey("levels") != isModern26,
                    tag + ": DFU codec received target version map shape");
            check(expectedSharp.equals(decSharp.getEntry(ComponentInternBridge.KEY_ENCHANTMENTS).get()),
                    tag + ": ModernStack entry retains sharpness 3");
            byte[] reencSharp = ser.encodeComponents(McComponentSerializers.ModernStack.ofHostStack(
                    42L, 1, decSharp.hostStack()));
            check(Arrays.equals(mcpSharp, reencSharp), tag + ": sharpness 3 MCP1 wire format unchanged");

            // Unbound decodeEntries keeps returning the ListTag representation.
            Map<String, Optional<Object>> unbound = McComponentSerializers.ModernComponentSerializer.INSTANCE
                    .decodeEntries(mcpSharp);
            check(unbound != null && unbound.get(ComponentInternBridge.KEY_ENCHANTMENTS).get()
                    instanceof JavaNbtMutf8.ListTag, tag + ": unbound decodeEntries retains ListTag");

            // 2. Named minecraft:stored_enchantments (multiple entries) decodes and round-trips.
            byte[] mcpStored = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentEntry.present(ComponentInternBridge.KEY_STORED_ENCHANTMENTS,
                            ComponentInternBridge.encodeEnchantmentsPayload(Arrays.asList(
                                    EnchantmentEntry.named("minecraft:unbreaking", 2),
                                    EnchantmentEntry.named("minecraft:sharpness", 3))))));
            McComponentSerializers.ModernStack decStored = ser.decodeStack(43L, 1, 2, mcpStored);
            check(decStored != null && decStored.hostPatch() != null,
                    tag + ": stored_enchantments decoded into host stack");
            Map<String, Integer> expectedStoredMap = new LinkedHashMap<String, Integer>();
            expectedStoredMap.put("minecraft:sharpness", Integer.valueOf(3));
            expectedStoredMap.put("minecraft:unbreaking", Integer.valueOf(2));
            DecodedEnchantments expectedStored = new DecodedEnchantments(expectedStoredMap);
            check(expectedStored.equals(h.patchMaps.get(decStored.hostPatch()).get(tStored).get()),
                    tag + ": host patch retains stored_enchantments");
            byte[] reencStored = ser.encodeComponents(McComponentSerializers.ModernStack.ofHostStack(
                    43L, 1, decStored.hostStack()));
            check(Arrays.equals(mcpStored, reencStored), tag + ": stored_enchantments MCP1 wire format unchanged");

            // 3. Empty enchantment list maps to {"levels":{}} on 1.21.1 and {} on 26.1.2.
            byte[] mcpEmpty = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentEntry.present(ComponentInternBridge.KEY_ENCHANTMENTS,
                            ComponentInternBridge.encodeEnchantmentsPayload(
                                    Collections.<EnchantmentEntry>emptyList()))));
            McComponentSerializers.ModernStack decEmpty = ser.decodeStack(44L, 1, 3, mcpEmpty);
            check(decEmpty != null && new DecodedEnchantments(Collections.<String, Integer>emptyMap())
                    .equals(h.patchMaps.get(decEmpty.hostPatch()).get(tEnch).get()),
                    tag + ": empty enchantments decoded to empty map");
            check(bridge.decodeHostTag(ComponentInternBridge.KEY_ENCHANTMENTS,
                    JavaNbtMutf8.ListTag.empty(JavaNbtMutf8.TAG_END)) instanceof DecodedEnchantments,
                    tag + ": empty TAG_END enchantment list decoded");

            // 4. Already-mapped CompoundTag passed directly to decodeHostTag still succeeds.
            JavaNbtMutf8.CompoundTag levels = new JavaNbtMutf8.CompoundTag().putInt("minecraft:mending", 1);
            JavaNbtMutf8.CompoundTag direct = isModern26
                    ? levels
                    : new JavaNbtMutf8.CompoundTag().put("levels", levels);
            check(new DecodedEnchantments(Collections.singletonMap("minecraft:mending", Integer.valueOf(1)))
                    .equals(bridge.decodeHostTag(ComponentInternBridge.KEY_ENCHANTMENTS, direct)),
                    tag + ": direct map CompoundTag passes through decodeHostTag");

            // 5. Numeric, mixed, and duplicate named entries fail closed before DFU parse.
            int callsBefore = h.parseCalls.get();
            byte[] mcpNumeric = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentEntry.present(ComponentInternBridge.KEY_ENCHANTMENTS,
                            ComponentInternBridge.encodeEnchantmentsPayload(Collections.singletonList(
                                    EnchantmentEntry.numeric(16, 3))))));
            check(ser.decodeStack(45L, 1, 4, mcpNumeric) == null, tag + ": numeric enchantment fails closed");

            byte[] mcpMixed = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentEntry.present(ComponentInternBridge.KEY_STORED_ENCHANTMENTS,
                            ComponentInternBridge.encodeEnchantmentsPayload(Arrays.asList(
                                    EnchantmentEntry.numeric(16, 3),
                                    EnchantmentEntry.named("minecraft:sharpness", 3))))));
            check(ser.decodeStack(46L, 1, 5, mcpMixed) == null, tag + ": mixed enchantments fail closed");

            byte[] mcpDup = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentEntry.present(ComponentInternBridge.KEY_ENCHANTMENTS,
                            ComponentInternBridge.encodeEnchantmentsPayload(Arrays.asList(
                                    EnchantmentEntry.named("minecraft:sharpness", 1),
                                    EnchantmentEntry.named("minecraft:sharpness", 3))))));
            check(ser.decodeStack(47L, 1, 6, mcpDup) == null, tag + ": duplicate named enchantments fail closed");
            eq(h.parseCalls.get(), callsBefore, tag + ": invalid enchantment lists rejected before DFU parse");

            // 6. Both parse and encode used RegistryOps (cached per provider) and non-enchantment keeps JavaOps.
            check(h.regOpsOwners.get(h.lastParsedOps.get()) == serverProvider,
                    tag + ": enchantment parse received server RegistryOps");
            check(h.regOpsOwners.get(h.lastEncodedOps.get()) == serverProvider,
                    tag + ": enchantment encode received server RegistryOps");
            eq(h.createContextCalls.get(), 1, tag + ": RegistryOps cached for unchanged server provider");
            byte[] mcpDmg = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE,
                            ComponentInternBridge.encodeI32Payload(5))));
            McComponentSerializers.ModernStack decDmg = ser.decodeStack(48L, 1, 7, mcpDmg);
            check(decDmg != null && h.patchMaps.get(decDmg.hostPatch()).containsKey(tDamage),
                    tag + ": non-enchantment component decodes cleanly");
            check(h.lastParsedOps.get() == h.javaOpsProxy, tag + ": non-enchantment uses plain JavaOps");

            // Minecraft reads marker components as an empty map, and "show_in_tooltip" as a boolean. The plain
            // stub codec answers with the exact input it was given.
            String[] markers = {
                ComponentInternBridge.KEY_UNBREAKABLE, "minecraft:hide_tooltip",
                "minecraft:hide_additional_tooltip", "minecraft:intangible_projectile",
                "minecraft:creative_slot_lock", "minecraft:glider", "minecraft:fire_resistant"
            };
            for (String marker : markers) {
                h.registerPlainType(marker);
                check(Collections.emptyMap().equals(bridge.decodeHostTag(marker, JavaNbtMutf8.ByteTag.of((byte) 1))),
                        tag + ": " + marker + " is a marker");
            }
            Map<String, Object> unbreakable = new HashMap<String, Object>();
            unbreakable.put("show_in_tooltip", Boolean.FALSE);
            unbreakable.put("other", Byte.valueOf((byte) 5));
            check(unbreakable.equals(bridge.decodeHostTag(ComponentInternBridge.KEY_UNBREAKABLE,
                    new JavaNbtMutf8.CompoundTag().putByte("show_in_tooltip", (byte) 0).putByte("other", (byte) 5))),
                    tag + ": only show_in_tooltip becomes a boolean");

            // 7. Unknown enchantment fails closed via registry lookup.
            byte[] mcpUnknown = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentEntry.present(ComponentInternBridge.KEY_ENCHANTMENTS,
                            ComponentInternBridge.encodeEnchantmentsPayload(Collections.singletonList(
                                    EnchantmentEntry.named("minecraft:not_a_real_enchant", 1))))));
            check(ser.decodeStack(49L, 1, 8, mcpUnknown) == null, tag + ": unknown enchantment fails closed");

            // 8. Encoding falls back to secondary connection RegistryOps when holder owner matches connection.
            Object connProvider = h.newHolderProvider(tag + "-conn", "minecraft:sharpness", "minecraft:looting");
            h.setActiveConnProvider(connProvider);
            h.requiredEncodeOwner = connProvider;
            byte[] reencConnOwner = ser.encodeComponents(McComponentSerializers.ModernStack.ofHostStack(
                    42L, 1, decSharp.hostStack()));
            check(Arrays.equals(mcpSharp, reencConnOwner),
                    tag + ": encode falls back to connection RegistryOps for client-owned holder");
            h.requiredEncodeOwner = null;

            // 9. Client-only connection (no integrated server) resolves enchantments via connection RegistryOps.
            h.setActiveServerProvider(null);
            byte[] mcpLoot = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentEntry.present(ComponentInternBridge.KEY_STORED_ENCHANTMENTS,
                            ComponentInternBridge.encodeEnchantmentsPayload(Collections.singletonList(
                                    EnchantmentEntry.named("minecraft:looting", 2))))));
            McComponentSerializers.ModernStack decLoot = ser.decodeStack(50L, 1, 9, mcpLoot);
            check(decLoot != null, tag + ": client-only connection RegistryOps decodes stored enchantment");
            check(h.regOpsOwners.get(h.lastParsedOps.get()) == connProvider,
                    tag + ": client-only decode used connection RegistryOps");

            // 10. With no active world provider, non-empty enchantments fail closed while empty still decodes.
            h.setActiveConnProvider(null);
            check(ser.decodeStack(51L, 1, 10, mcpSharp) == null,
                    tag + ": non-empty enchantment fails closed without active RegistryOps");
            check(ser.decodeStack(52L, 1, 11, mcpStored) == null,
                    tag + ": non-empty stored enchantment fails closed without active RegistryOps");
            check(ser.decodeStack(53L, 1, 12, mcpEmpty) != null,
                    tag + ": empty enchantment still decodes without active RegistryOps");
        } finally {
            activeDfuHarness = null;
        }
    }

    // -----------------------------------------------------------------------
    // Minimal assertion helpers
    // -----------------------------------------------------------------------

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void eq(int actual, int expected, String msg) {
        checks++;
        if (actual != expected) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
    }

    private static void eq(long actual, long expected, String msg) {
        checks++;
        if (actual != expected) {
            throw new AssertionError("FAIL: " + msg + " (expected 0x" + Long.toHexString(expected)
                    + ", got 0x" + Long.toHexString(actual) + ")");
        }
    }

    private static void eq(double actual, double expected, String msg) {
        checks++;
        if (Double.doubleToRawLongBits(actual) != Double.doubleToRawLongBits(expected)) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
    }

    private static void eq(float actual, float expected, String msg) {
        checks++;
        if (Float.floatToRawIntBits(actual) != Float.floatToRawIntBits(expected)) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
    }
}