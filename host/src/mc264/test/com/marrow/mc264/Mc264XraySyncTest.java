package com.marrow.mc264;

import com.marrow.hostcore.PackSyncCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unit tests for {@link Mc264XraySync}: op/non-op {@code DENIED}, {@code allow_all} override,
 * radius clamping ({@code 8..48}), 4 Hz (every 5 ticks) broadcast cadence, zero-tax idle tick,
 * de-op eviction, unsubscribe/leave/stop cleanup, and {@code snap_build} / JSON parsing.
 */
public final class Mc264XraySyncTest {

    private Mc264XraySyncTest() {}

    public static void main(String[] args) {
        testPermissionAndDenied();
        testRadiusClampAndDomainMask();
        testFourHzCadenceAndZeroTax();
        testDeopEvictionAndCleanup();
        testMalformedAndDirectionRejection();
        testSnapBuildEncodingAndJsonParse();
        testMaxSubscribersCap();
        testAllowAllCacheAndLazyEval();
        testClientLateSnapshotAndSingleplayerDrop();
        testSyncRemoteSubscriptionCore();
        System.out.println("Mc264XraySyncTest: ALL PASSED (10/10)");
    }

    private static void testPermissionAndDenied() {
        Mc264XraySync sync = new Mc264XraySync();
        UUID nonOp = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID op = UUID.fromString("00000000-0000-0000-0000-000000000002");
        byte[] sub = PackSyncCodec.encodeXraySubscribe(true, 32, 0x0F);
        List<byte[]> replies = new ArrayList<>();

        // Permission levels 0 and 1 are denied when allowAll = false.
        for (int lvl = 0; lvl <= 1; lvl++) {
            replies.clear();
            Mc264XraySync.SubscribeOutcome out = sync.handleSubscribeBytes(nonOp, lvl, false, sub, replies::add, null);
            check(out == Mc264XraySync.SubscribeOutcome.DENIED, "expected DENIED for level " + lvl);
            check(sync.subscriberCount() == 0, "non-op must not be added");
            check(replies.size() == 1, "expected 1 DENIED reply");
            PackSyncCodec.Mxr1Message decoded = PackSyncCodec.decodeMxr1(replies.getFirst(), false);
            check(decoded instanceof PackSyncCodec.XrayDenied d && d.reason() == PackSyncCodec.MXR1_DENIED_REQUIRES_OP,
                "expected MXR1_DENIED_REQUIRES_OP");
        }

        // allowAll = true permits level 0.
        replies.clear();
        check(sync.handleSubscribeBytes(nonOp, 0, true, sub, replies::add, null) == Mc264XraySync.SubscribeOutcome.SUBSCRIBED,
            "allowAll should permit level 0");
        check(replies.isEmpty(), "no DENIED reply when allowed");

        // Permission level 2 is permitted when allowAll = false.
        check(sync.handleSubscribeBytes(op, 2, false, sub, replies::add, null) == Mc264XraySync.SubscribeOutcome.SUBSCRIBED,
            "op level 2 should be allowed");
        check(sync.subscriberCount() == 2, "expected 2 subscribers");
    }

    private static void testRadiusClampAndDomainMask() {
        Mc264XraySync sync = new Mc264XraySync();
        UUID op = UUID.fromString("00000000-0000-0000-0000-000000000003");

        byte[] tooBig = PackSyncCodec.encodeXraySubscribe(true, 128, 0x04);
        check(sync.handleSubscribeBytes(op, 4, false, tooBig, null, null) == Mc264XraySync.SubscribeOutcome.SUBSCRIBED, "sub big");
        Mc264XraySync.Subscription s1 = sync.subscriptionFor(op);
        check(s1 != null && s1.radius() == 48 && s1.domainMask() == 0x04, "radius must clamp to 48, got " + s1);

        byte[] tooSmall = PackSyncCodec.encodeXraySubscribe(true, 2, 0x00);
        check(sync.handleSubscribeBytes(op, 4, false, tooSmall, null, null) == Mc264XraySync.SubscribeOutcome.SUBSCRIBED, "sub small");
        Mc264XraySync.Subscription s2 = sync.subscriptionFor(op);
        check(s2 != null && s2.radius() == 8 && s2.domainMask() == 0x0F, "radius must clamp to 8 and mask 0 -> 0xF, got " + s2);
    }

    private static void testFourHzCadenceAndZeroTax() {
        Mc264XraySync sync = new Mc264XraySync();
        AtomicInteger builds = new AtomicInteger();
        AtomicInteger releases = new AtomicInteger();
        AtomicInteger lookups = new AtomicInteger();
        List<Long> sentTicks = new ArrayList<>();
        byte[] sampleSnap = PackSyncCodec.encodeXraySnapshot(100L, 0, List.of(), List.of());

        Mc264XraySync.SnapshotProvider provider = new Mc264XraySync.SnapshotProvider() {
            @Override
            public byte[] buildSnapshot(int dim, int x, int y, int z, int radius, int domainMask) {
                builds.incrementAndGet();
                check(radius == 48 && domainMask == 0x05, "unexpected sub params");
                return sampleSnap;
            }

            @Override
            public void releaseSnapshots() {
                releases.incrementAndGet();
            }
        };

        // Zero-tax when nobody subscribes (20 ticks -> 0 lookups, 0 builds).
        for (long t = 0; t < 20; t++) {
            int n = sync.tickSubscribers(t, false, id -> { lookups.incrementAndGet(); return null; }, provider, (id, f) -> {});
            check(n == 0, "idle tick must send 0");
        }
        check(lookups.get() == 0 && builds.get() == 0, "idle ticks must perform zero work");

        UUID op = UUID.fromString("00000000-0000-0000-0000-000000000004");
        sync.handleSubscribeBytes(op, 2, false, PackSyncCodec.encodeXraySubscribe(true, 96, 0x05), null, null);
        Mc264XraySync.PlayerPose pose = new Mc264XraySync.PlayerPose(op, 0, 10, 64, -20, 2);

        // Over 20 ticks (0..19), must send exactly 4 times: ticks 0, 5, 10, 15 (4 Hz).
        for (long t = 0; t < 20; t++) {
            final long cur = t;
            sync.tickSubscribers(t, false, id -> pose, provider, (id, f) -> sentTicks.add(cur));
        }
        check(sentTicks.equals(List.of(0L, 5L, 10L, 15L)), "expected 4 Hz ticks [0,5,10,15], got " + sentTicks);
        check(builds.get() == 4 && releases.get() == 0, "expected 4 builds, 0 releases");
    }

    private static void testDeopEvictionAndCleanup() {
        Mc264XraySync sync = new Mc264XraySync();
        UUID p1 = UUID.fromString("00000000-0000-0000-0000-000000000011");
        UUID p2 = UUID.fromString("00000000-0000-0000-0000-000000000012");
        UUID p3 = UUID.fromString("00000000-0000-0000-0000-000000000013");
        byte[] sub = PackSyncCodec.encodeXraySubscribe(true, 24, 0x0F);
        byte[] unsub = PackSyncCodec.encodeXraySubscribe(false, 24, 0x0F);
        AtomicInteger emptied = new AtomicInteger();

        sync.handleSubscribeBytes(p1, 2, false, sub, null, emptied::incrementAndGet);
        sync.handleSubscribeBytes(p2, 2, false, sub, null, emptied::incrementAndGet);
        sync.handleSubscribeBytes(p3, 3, false, sub, null, emptied::incrementAndGet);

        // Unsubscribe p1 -> still 2 active, must not release yet.
        check(sync.handleSubscribeBytes(p1, 2, false, unsub, null, emptied::incrementAndGet) == Mc264XraySync.SubscribeOutcome.UNSUBSCRIBED, "unsub p1");
        check(sync.subscriberCount() == 2 && emptied.get() == 0, "not empty yet");

        // p2 leaves -> still 1 active.
        check(sync.removeSubscriber(p2, emptied::incrementAndGet), "remove p2");
        check(sync.subscriberCount() == 1 && emptied.get() == 0, "still 1 active");

        // p3 gets de-opped before next 4 Hz tick -> evicted, receives DENIED, releases snapshots.
        Map<UUID, byte[]> sent = new HashMap<>();
        Mc264XraySync.SnapshotProvider provider = new Mc264XraySync.SnapshotProvider() {
            @Override
            public byte[] buildSnapshot(int dim, int x, int y, int z, int radius, int domainMask) {
                throw new AssertionError("must not build snapshot for de-opped player");
            }

            @Override
            public void releaseSnapshots() {
                emptied.incrementAndGet();
            }
        };
        int n = sync.tickSubscribers(5L, false, id -> new Mc264XraySync.PlayerPose(id, 0, 0, 64, 0, 0), provider, sent::put);
        check(n == 0 && sync.subscriberCount() == 0 && emptied.get() == 1, "de-op must evict and release");
        check(PackSyncCodec.decodeMxr1(sent.get(p3), false) instanceof PackSyncCodec.XrayDenied, "de-op must receive DENIED");

        // clearSubscribers releases once when non-empty and is a no-op when empty.
        sync.clearSubscribers(emptied::incrementAndGet);
        check(emptied.get() == 1, "clearing empty map must be no-op");
        sync.handleSubscribeBytes(p1, 2, false, sub, null, null);
        sync.clearSubscribers(emptied::incrementAndGet);
        check(sync.subscriberCount() == 0 && emptied.get() == 2, "clear must release");
    }

    private static void testMalformedAndDirectionRejection() {
        Mc264XraySync sync = new Mc264XraySync();
        UUID op = UUID.fromString("00000000-0000-0000-0000-000000000021");
        byte[] s2cSnap = PackSyncCodec.encodeXraySnapshot(1L, 0, List.of(), List.of());
        byte[] s2cDenied = PackSyncCodec.encodeXrayDenied(PackSyncCodec.MXR1_DENIED_REQUIRES_OP);
        check(sync.handleSubscribeBytes(op, 4, true, s2cSnap, null, null) == Mc264XraySync.SubscribeOutcome.INVALID, "reject S2C SNAPSHOT as C2S");
        check(sync.handleSubscribeBytes(op, 4, true, s2cDenied, null, null) == Mc264XraySync.SubscribeOutcome.INVALID, "reject S2C DENIED as C2S");
        check(sync.handleSubscribeBytes(op, 4, true, new byte[] {1, 2, 3}, null, null) == Mc264XraySync.SubscribeOutcome.INVALID, "reject truncated");
        check(sync.handleSubscribeBytes(null, 4, true, PackSyncCodec.encodeXraySubscribe(true, 16, 1), null, null) == Mc264XraySync.SubscribeOutcome.INVALID, "reject null uuid");
        check(sync.subscriberCount() == 0, "no subscriber added on invalid frames");
    }

    private static void testSnapBuildEncodingAndJsonParse() {
        byte[] req = Mc264XraySync.encodeSnapBuildRequest(-1, 100, 64, -200, 120, 0x0A);
        check(req.length == 24, "req len 24");
        ByteBuffer bb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN);
        check(bb.getInt(0) == -1 && bb.getInt(4) == 100 && bb.getInt(8) == 64 && bb.getInt(12) == -200, "coords");
        check(bb.getInt(16) == 48 && bb.getInt(20) == 0x0A, "clamped radius and mask");

        String json = "{\"enabled\":true,\"domain_mask\":4,\"radius\":64,\"key\":297,\"allow_all\":true,\"remote_view\":false,\"totals\":{\"items_per_s\":0},\"mods\":[{\"enabled\":false}]}";
        Mc264XraySync.ClientState st = Mc264XraySync.parseClientStateJson(json.getBytes(StandardCharsets.UTF_8));
        check(st != null && st.enabled() && st.domainMask() == 4 && st.radius() == 64 && st.keyCode() == 297 && st.allowAll(),
            "parsed state mismatch: " + st);
    }

    private static void testMaxSubscribersCap() {
        Mc264XraySync sync = new Mc264XraySync();
        byte[] sub = PackSyncCodec.encodeXraySubscribe(true, 16, 0x0F);
        UUID first = null;
        for (int i = 0; i < Mc264XraySync.MAX_SUBSCRIBERS; i++) {
            UUID id = new UUID(0L, 1000L + i);
            if (i == 0) {
                first = id;
            }
            check(sync.handleSubscribeBytes(id, 2, false, sub, null, null) == Mc264XraySync.SubscribeOutcome.SUBSCRIBED,
                "expected SUBSCRIBED for slot " + i);
        }
        check(sync.subscriberCount() == Mc264XraySync.MAX_SUBSCRIBERS, "expected full cap");

        // Existing subscriber can still update radius/domainMask at capacity.
        byte[] upd = PackSyncCodec.encodeXraySubscribe(true, 32, 0x02);
        check(sync.handleSubscribeBytes(first, 2, false, upd, null, null) == Mc264XraySync.SubscribeOutcome.SUBSCRIBED,
            "existing subscriber update must succeed at cap");
        check(sync.subscriptionFor(first).radius() == 32 && sync.subscriptionFor(first).domainMask() == 0x02,
            "updated subscription params");

        // New subscriber past MAX_SUBSCRIBERS is refused and receives MXR1 DENIED.
        UUID overflow = new UUID(0L, 99999L);
        List<byte[]> replies = new ArrayList<>();
        check(sync.handleSubscribeBytes(overflow, 4, true, sub, replies::add, null) == Mc264XraySync.SubscribeOutcome.CAPACITY_FULL,
            "expected CAPACITY_FULL past cap");
        check(sync.subscriberCount() == Mc264XraySync.MAX_SUBSCRIBERS, "count must stay capped");
        check(replies.size() == 1 && PackSyncCodec.decodeMxr1(replies.getFirst(), false) instanceof PackSyncCodec.XrayDenied,
            "overflow subscriber must receive DENIED");
    }

    private static void testAllowAllCacheAndLazyEval() {
        Mc264XraySync sync = new Mc264XraySync();
        AtomicInteger queries = new AtomicInteger();
        long t0 = 10_000_000_000L;
        check(!sync.isAllowAllCached(t0, () -> { queries.incrementAndGet(); return false; }), "initial false");
        for (int i = 0; i < 20; i++) {
            check(!sync.isAllowAllCached(t0 + 500_000_000L, () -> { queries.incrementAndGet(); return true; }), "cached false");
        }
        check(queries.get() == 1, "expected 1 query within TTL, got " + queries.get());
        check(sync.isAllowAllCached(t0 + Mc264XraySync.ALLOW_ALL_CACHE_NS + 1L, () -> { queries.incrementAndGet(); return true; }),
            "refreshed true after TTL");
        check(queries.get() == 2, "expected 2 queries after TTL");

        // Op subscribe and non-op unsubscribe must never evaluate allowAllSupplier.
        AtomicInteger lazyCalls = new AtomicInteger();
        UUID id = new UUID(0L, 4242L);
        PackSyncCodec.XraySubscribe on = new PackSyncCodec.XraySubscribe(true, 16, 0x0F);
        PackSyncCodec.XraySubscribe off = new PackSyncCodec.XraySubscribe(false, 16, 0x0F);
        check(sync.handleSubscribe(id, 2, () -> { lazyCalls.incrementAndGet(); return false; }, on, null, null)
            == Mc264XraySync.SubscribeOutcome.SUBSCRIBED, "op sub");
        check(sync.handleSubscribe(id, 0, () -> { lazyCalls.incrementAndGet(); return false; }, off, null, null)
            == Mc264XraySync.SubscribeOutcome.UNSUBSCRIBED, "non-op unsub");
        check(lazyCalls.get() == 0, "allowAllSupplier must not run for op or unsubscribe");
    }

    private static void testClientLateSnapshotAndSingleplayerDrop() {
        Mc264XraySync sync = new Mc264XraySync();
        PackSyncCodec.Mxr1Message snap = PackSyncCodec.decodeMxr1(
            PackSyncCodec.encodeXraySnapshot(10L, 0, List.of(), List.of()), false);
        PackSyncCodec.Mxr1Message denied = PackSyncCodec.decodeMxr1(
            PackSyncCodec.encodeXrayDenied(PackSyncCodec.MXR1_DENIED_REQUIRES_OP), false);
        AtomicInteger applied = new AtomicInteger();
        AtomicInteger deniedCalls = new AtomicInteger();

        // Unsubscribed remote -> ignored.
        check(sync.applyClientPayloadCore(snap, true, () -> { applied.incrementAndGet(); return 0; }, deniedCalls::incrementAndGet)
            == Mc264XraySync.ClientPayloadOutcome.IGNORED, "unsubscribed snap ignored");
        // Subscribed, but singleplayer (isRemote = false) -> ignored.
        sync.setClientSubscribedRemoteForTest(true);
        check(sync.applyClientPayloadCore(snap, false, () -> { applied.incrementAndGet(); return 0; }, deniedCalls::incrementAndGet)
            == Mc264XraySync.ClientPayloadOutcome.IGNORED, "singleplayer snap ignored");
        // Subscribed and remote -> applied.
        check(sync.applyClientPayloadCore(snap, true, () -> { applied.incrementAndGet(); return 0; }, deniedCalls::incrementAndGet)
            == Mc264XraySync.ClientPayloadOutcome.APPLIED_SNAPSHOT, "remote subscribed snap applied");
        check(applied.get() == 1, "applied once");
        // DENIED clears subscription and subsequent late snapshot is ignored.
        check(sync.applyClientPayloadCore(denied, true, () -> 0, deniedCalls::incrementAndGet)
            == Mc264XraySync.ClientPayloadOutcome.DENIED_REQUIRES_OP, "denied handled");
        check(!sync.isClientSubscribedRemote() && deniedCalls.get() == 1, "subscription cleared on DENIED");
        check(sync.applyClientPayloadCore(snap, true, () -> { applied.incrementAndGet(); return 0; }, deniedCalls::incrementAndGet)
            == Mc264XraySync.ClientPayloadOutcome.IGNORED, "late snap after DENIED ignored");
        check(applied.get() == 1, "still applied only once");
    }

    private static void testSyncRemoteSubscriptionCore() {
        Mc264XraySync sync = new Mc264XraySync();
        List<PackSyncCodec.XraySubscribe> sent = new ArrayList<>();
        AtomicInteger clears = new AtomicInteger();

        // Singleplayer refreshes keyCode without sending MXR1.
        sync.syncRemoteSubscriptionCore(
            new Mc264XraySync.ClientState(true, 32, 0x01, 298, false),
            false,
            f -> sent.add(Mc264XraySync.decodeServerSubscribe(f)),
            clears::incrementAndGet
        );
        check(sync.keyCode() == 298 && sent.isEmpty() && !sync.isClientSubscribedRemote(), "local updates key only");

        // Remote disabled while unsubscribed is a no-op.
        sync.syncRemoteSubscriptionCore(
            new Mc264XraySync.ClientState(false, 32, 0x0F, 298, false),
            true,
            f -> sent.add(Mc264XraySync.decodeServerSubscribe(f)),
            clears::incrementAndGet
        );
        check(sent.isEmpty() && clears.get() == 0, "remote off while unsubscribed is no-op");

        // Remote enabled subscribes (mask 0 normalizes to 0x0F, radius clamps to 8..48).
        sync.syncRemoteSubscriptionCore(
            new Mc264XraySync.ClientState(true, 128, 0, 298, false),
            true,
            f -> sent.add(Mc264XraySync.decodeServerSubscribe(f)),
            clears::incrementAndGet
        );
        check(sync.isClientSubscribedRemote() && sent.size() == 1
            && sent.getLast().enabled() && sent.getLast().radius() == 48 && sent.getLast().domainMask() == 0x0F,
            "remote enable sends clamped SUBSCRIBE");

        // Apply snapshot, then disable -> sends unsubscribe and clears remote view once.
        PackSyncCodec.Mxr1Message snap = PackSyncCodec.decodeMxr1(
            PackSyncCodec.encodeXraySnapshot(2L, 0, List.of(), List.of()), false);
        check(sync.applyClientPayloadCore(snap, true, () -> 0, () -> {})
            == Mc264XraySync.ClientPayloadOutcome.APPLIED_SNAPSHOT, "apply snap");
        sync.syncRemoteSubscriptionCore(
            new Mc264XraySync.ClientState(false, 20, 0x02, 298, false),
            true,
            f -> sent.add(Mc264XraySync.decodeServerSubscribe(f)),
            clears::incrementAndGet
        );
        check(!sync.isClientSubscribedRemote() && sent.size() == 2 && !sent.getLast().enabled() && clears.get() == 1,
            "remote disable unsubscribes and clears view");
        sync.syncRemoteSubscriptionCore(
            new Mc264XraySync.ClientState(false, 20, 0x02, 298, false),
            true,
            f -> sent.add(Mc264XraySync.decodeServerSubscribe(f)),
            clears::incrementAndGet
        );
        check(sent.size() == 2 && clears.get() == 1, "repeat disable is idempotent");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }
}
