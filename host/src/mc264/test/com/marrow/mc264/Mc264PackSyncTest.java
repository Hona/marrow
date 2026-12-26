package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.marrow.hostcore.Blake3;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.PackSyncCodec;
import com.marrow.hostcore.VersionPolicy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.server.network.ConfigurationTask;

/**
 * Unit and contract tests for {@link TrustedServersStore}, {@link Mc264PackSync},
 * {@link Mc264DataClotTransfer}, {@link MarrowPackSyncTask}, {@link MarrowServerConfigSync},
 * and {@link HostCoreRuntime#syncMountedClotsAfterPackSwap}.
 *
 * <p>All pure tests run unconditionally on the 18-JAR compile-only {@code MARROW_MC264_CP}.
 * The real-packet {@link MarrowPackSyncTask#start} check runs when {@code MARROW_MC264_RUNTIME_CP}
 * provides Netty codec and logging classes, and reports {@code SKIPPED} otherwise.
 */
public final class Mc264PackSyncTest {
    private static final String[] REQUIRED_NET_RESOURCES = {
        "io/netty/handler/codec/EncoderException.class",
        "io/netty/handler/codec/DecoderException.class",
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class"
    };

    private static int passed;

    private Mc264PackSyncTest() {}

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static void checkThrows(Class<? extends Throwable> type, ThrowingRunnable r, String msg) {
        try {
            r.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) {
                passed++;
                return;
            }
            throw new AssertionError("FAIL: " + msg + " (expected " + type.getSimpleName() + ", got " + t + ")", t);
        }
        throw new AssertionError("FAIL: " + msg + " (did not throw " + type.getSimpleName() + ")");
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("marrow-pack-sync-test-");
        try {
            testTrustedServersStore(tmp.resolve("trust"));
            testClotInspectionAndRetention(tmp.resolve("clots"));
            testServerOfferBuilder(tmp.resolve("offer"));
            testSyncCliParsingAndSwapPlan(tmp.resolve("plan"));
            testDataClotTransfer(tmp.resolve("data"));
            testPackSyncTaskStateMachine(tmp.resolve("task"));
            testServerConfigSync(tmp.resolve("cfg"));
            testHostCoreRuntimeSwapSync(tmp.resolve("hcr"));
            testSamePackRemoteScope(tmp.resolve("samepack"));
            testTransferAddressSamePackSkipAndDisconnect(tmp.resolve("polish"));
            testConsentScreenOverlaySuppression();
            testOptInSourceModSync(tmp.resolve("source"));
            if (hasResources(REQUIRED_NET_RESOURCES)) {
                testRealPacketSink(tmp.resolve("pkt"));
            } else {
                System.out.println("[Mc264PackSyncTest] real packet sink: SKIPPED (compile-only classpath)");
            }
        } finally {
            deleteTree(tmp);
        }
        System.out.println("[Mc264PackSyncTest] OK: " + passed + " checks passed");
    }

    // -------------------------------------------------------------------------
    // 1. TrustedServersStore
    // -------------------------------------------------------------------------

    private static void testTrustedServersStore(Path dir) throws Exception {
        Files.createDirectories(dir);
        check("example.com:25565".equals(TrustedServersStore.normalizeServerKey("Example.COM.")),
            "normalize default port + lowercase + trailing dot");
        check("play.example.com:25570".equals(TrustedServersStore.normalizeServerKey("  PLAY.example.com:25570 ")),
            "normalize explicit port");
        check("[::1]:25565".equals(TrustedServersStore.normalizeServerKey("::1")),
            "normalize bare IPv6");
        check("[::1]:25566".equals(TrustedServersStore.normalizeServerKey("[::1]:25566")),
            "normalize bracketed IPv6");
        check("[2001:db8::1]:25565".equals(TrustedServersStore.normalizeServerKey("2001:DB8::1", 25565)),
            "normalize host+port IPv6");
        check(TrustedServersStore.normalizeServerKey("") == null, "reject empty host");
        check(TrustedServersStore.normalizeServerKey("example.com:0") == null, "reject port 0");
        check(TrustedServersStore.normalizeServerKey("example.com:65536") == null, "reject port 65536");
        check(TrustedServersStore.normalizeServerKey("https://example.com") == null, "reject URL");
        check(TrustedServersStore.normalizeServerKey("bad host:25565") == null, "reject whitespace");
        check(TrustedServersStore.normalizeServerKey("bad\nhost") == null, "reject control char");

        var cleanMod = new TrustedServersStore.PlannedModCaps(
            "enderio", "registry", 0x0003L, List.of("Render", "WorldRead"), List.of());
        var dataMod = new TrustedServersStore.PlannedModCaps(
            "smp-decor", "data_only", 0L, List.of(), List.of());
        var unlistedMod = new TrustedServersStore.PlannedModCaps(
            "priv-mod", "unlisted_binary", 0x0001L, List.of("Render"), List.of());
        var micMod = new TrustedServersStore.PlannedModCaps(
            "voice", "registry", TrustedServersStore.CAP_MIC, List.of("Mic"), List.of("Mic"));
        var micNameOnly = new TrustedServersStore.PlannedModCaps(
            "voice", "registry", 0x0001L, List.of("Render"), List.of("Mic"));
        var hostMod = new TrustedServersStore.PlannedModCaps(
            "evil", "registry", TrustedServersStore.CAP_HOST, List.of("Host"), List.of("Host"));
        var fsMod = new TrustedServersStore.PlannedModCaps(
            "evil", "registry", TrustedServersStore.CAP_FS, List.of("Fs"), List.of());
        var unknownBitMod = new TrustedServersStore.PlannedModCaps(
            "evil", "registry", 1L << 40, List.of(), List.of());

        check(TrustedServersStore.canOfferAlwaysTrust(List.of(cleanMod)), "clean Path A eligible");
        check(!TrustedServersStore.canOfferAlwaysTrust(List.of(cleanMod, dataMod)), "data_only blocks Always Trust");
        check(!TrustedServersStore.canOfferAlwaysTrust(List.of(unlistedMod)), "unlisted_binary blocks Always Trust");
        check(!TrustedServersStore.canOfferAlwaysTrust(List.of(micMod)), "CAP_MIC blocks Always Trust");
        check(!TrustedServersStore.canOfferAlwaysTrust(List.of(micNameOnly)), "sensitive cap name blocks Always Trust");
        check(!TrustedServersStore.canOfferAlwaysTrust(List.of(hostMod)), "CAP_HOST blocks Always Trust");
        check(!TrustedServersStore.canOfferAlwaysTrust(List.of(fsMod)), "CAP_FS blocks Always Trust");
        check(!TrustedServersStore.canOfferAlwaysTrust(List.of(unknownBitMod)), "unknown cap bit blocks Always Trust");

        TrustedServersStore store = new TrustedServersStore(dir, null);
        check(!store.evaluateAutoTrust("smp.example.com", 0x11L, 0x22L, List.of(cleanMod)).trusted(),
            "untrusted before putTrust");
        checkThrows(IllegalArgumentException.class,
            () -> store.putTrust("smp.example.com", 0x11L, 0x22L, List.of(micMod), true),
            "putTrust rejects sensitive cap");
        checkThrows(IllegalArgumentException.class,
            () -> store.putTrust("smp.example.com", 0x11L, 0x22L, List.of(dataMod), true),
            "putTrust rejects data_only");

        store.putTrust("SMP.Example.COM", 0x11L, 0x22L, List.of(cleanMod), false);
        check(Files.isRegularFile(store.filePath()), "trusted-servers.json created");

        // Reload from a fresh instance to verify atomic persistence.
        TrustedServersStore reloaded = new TrustedServersStore(dir, null);
        var okDec = reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(cleanMod));
        check(okDec.trusted() && !okDec.keepClientOnlyMods(), "exact match auto-trusted with saved keepClientOnlyMods");
        check(!reloaded.evaluateAutoTrust("smp.example.com:25565", 0x99L, 0x22L, List.of(cleanMod)).trusted(),
            "changed requiredPackHash re-prompts");
        check(!reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x99L, List.of(cleanMod)).trusted(),
            "changed canonicalContentHash re-prompts");
        var escalated = new TrustedServersStore.PlannedModCaps(
            "enderio", "registry", 0x0007L, List.of("Render", "WorldRead", "WorldWrite"), List.of());
        check(!reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(escalated)).trusted(),
            "per-mod cap escalation re-prompts");
        var added = new TrustedServersStore.PlannedModCaps(
            "laserio", "registry", 0x0001L, List.of("Render"), List.of());
        check(!reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(cleanMod, added)).trusted(),
            "newly added mod re-prompts");
        check(!reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(cleanMod, micMod)).trusted(),
            "newly added sensitive cap never auto-approved");

        // Tampered file containing CAP_MIC must fail closed.
        String tampered = Files.readString(store.filePath(), StandardCharsets.UTF_8)
            .replace("\"0x3\"", "\"0x4003\"");
        Files.writeString(store.filePath(), tampered, StandardCharsets.UTF_8);
        check(!reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(cleanMod)).trusted(),
            "tampered stored CAP_MIC fails closed");

        // Corrupt JSON fails closed.
        Files.writeString(store.filePath(), "{not valid json", StandardCharsets.UTF_8);
        check(!reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(cleanMod)).trusted(),
            "corrupt JSON fails closed");

        // Non-integer schema (1.5, 1.0, 1e0) fails closed.
        String b3a = "1".repeat(64);
        String b3b = "2".repeat(64);
        var pinned = new TrustedServersStore.PlannedModCaps(
            "enderio", "registry", 0x0003L, List.of("Render", "WorldRead"), List.of(), "0.0.5", b3a);
        store.putTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(pinned), true);
        check(reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(pinned)).trusted(),
            "pinned version+blake3 matches");
        var verDrift = new TrustedServersStore.PlannedModCaps(
            "enderio", "registry", 0x0003L, List.of("Render", "WorldRead"), List.of(), "0.0.6", b3a);
        var b3Drift = new TrustedServersStore.PlannedModCaps(
            "enderio", "registry", 0x0003L, List.of("Render", "WorldRead"), List.of(), "0.0.5", b3b);
        check(!reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(verDrift)).trusted(),
            "pinned version drift re-prompts");
        check(!reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(b3Drift)).trusted(),
            "pinned blake3 drift re-prompts");
        String validJson = Files.readString(store.filePath(), StandardCharsets.UTF_8);
        for (String badSchema : List.of("1.5", "1.0", "1e0", "\"1\"")) {
            Files.writeString(store.filePath(),
                validJson.replace("\"schema\": 1", "\"schema\": " + badSchema), StandardCharsets.UTF_8);
            check(!reloaded.evaluateAutoTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(pinned)).trusted(),
                "non-integer schema " + badSchema + " fails closed");
        }

        // Re-write and remove.
        store.putTrust("smp.example.com:25565", 0x11L, 0x22L, List.of(cleanMod), true);
        check(store.remove("smp.example.com"), "remove returns true");
        check(store.get("smp.example.com:25565") == null, "removed record is absent");
    }

    // -------------------------------------------------------------------------
    // 2. .clot inspection & client-only retention
    // -------------------------------------------------------------------------

    private static void testClotInspectionAndRetention(Path dir) throws Exception {
        Files.createDirectories(dir);
        Path bs = writeClot(dir.resolve("bloodstream.clot"), 0L,
            List.of(new ModSpec("bloodstream", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0x01L)),
            VersionPolicy.FOURCC_BWIN, false, true, null);
        Path vessel = writeClot(dir.resolve("vessel.clot"), 0L,
            List.of(new ModSpec("vessel", "0.1.0", Mc264PackSync.SIDE_BOTH, 0x01L, 0x01L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        Path clientWithMcnt = writeClot(dir.resolve("client-mcnt.clot"), 0L,
            List.of(new ModSpec("cblocks", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0x00L)),
            0, false, false, new byte[] { 1, 2, 3, 4 }); // Non-empty/unrecognized MCNT -> fail closed.
        Path clientWithReq = writeClot(dir.resolve("client-req.clot"), 0x42L,
            List.of(new ModSpec("creq", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0x00L)),
            0, false, false, null);
        Path clientWithPatch = writeClot(dir.resolve("client-patch.clot"), 0L,
            List.of(new ModSpec("cpatch", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0x00L)),
            0, true, false, null);
        Path mixed = writeClot(dir.resolve("mixed.clot"), 0L,
            List.of(
                new ModSpec("purec", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0L),
                new ModSpec("bothm", "0.1.0", Mc264PackSync.SIDE_BOTH, 0x01L, 0L)
            ),
            VersionPolicy.FOURCC_BLNX, false, false, null);

        var bsSum = Mc264PackSync.inspectClot(bs);
        check(bsSum.hasAnyBmod() && bsSum.hasShaderCache() && !bsSum.hasClassPatches() && !bsSum.hasNonEmptyMcnt(),
            "bloodstream summary flags");
        check(Mc264PackSync.isRetainableClientOnly(bsSum, Set.of("enderio")), "bloodstream retained");
        check(!Mc264PackSync.isRetainableClientOnly(bsSum, Set.of("bloodstream")), "colliding client mod skipped");
        check(!Mc264PackSync.isRetainableClientOnly(Mc264PackSync.inspectClot(vessel), Set.of()),
            "side .Both vessel excluded");
        check(!Mc264PackSync.isRetainableClientOnly(Mc264PackSync.inspectClot(clientWithMcnt), Set.of()),
            "client mod with MCNT excluded");
        check(!Mc264PackSync.isRetainableClientOnly(Mc264PackSync.inspectClot(clientWithReq), Set.of()),
            "client mod with non-zero requiredPackHash excluded");
        check(!Mc264PackSync.isRetainableClientOnly(Mc264PackSync.inspectClot(clientWithPatch), Set.of()),
            "client mod with SECT_CLASS_PATCHES excluded");
        check(!Mc264PackSync.isRetainableClientOnly(Mc264PackSync.inspectClot(mixed), Set.of()),
            "mixed .Client+.Both fused clot excluded");

        // Slot 10 (SECT_CONTENT_DEFS) MTAG v1 handling: marrow fuse --compile writes a 48-byte
        // 0-tag MTAG for zero-MCNT mods. Only valid 0-tag MTAG (or empty MCNT) is retainable.
        byte[] emptyMtag = buildEmptyMtagV1();
        byte[] oneTagMtag = buildOneItemTagMtagV1(null);
        byte[] namedMtag = buildOneItemTagMtagV1("c:ingots/iron".getBytes(StandardCharsets.UTF_8));
        byte[] customMtag = buildCustomTagMtagV1();
        byte[] badVerMtag = Arrays.copyOf(emptyMtag, emptyMtag.length);
        badVerMtag[4] = 2;
        byte[] truncMtag = Arrays.copyOf(emptyMtag, 47);
        byte[] trailingMtag = Arrays.copyOf(emptyMtag, 49);
        byte[] badFlagMtag = Arrays.copyOf(emptyMtag, emptyMtag.length);
        badFlagMtag[40] = 1 << 4;
        byte[] emptyCustomFlag = Arrays.copyOf(emptyMtag, emptyMtag.length);
        emptyCustomFlag[40] = 1 << 2;
        byte[] badCustomEnd = Arrays.copyOf(emptyMtag, emptyMtag.length);
        badCustomEnd[44] = 1;
        byte[] badKindOff0 = Arrays.copyOf(emptyMtag, emptyMtag.length);
        badKindOff0[16] = 1;
        byte[] badTagCount = Arrays.copyOf(emptyMtag, emptyMtag.length);
        badTagCount[8] = 1;
        byte[] orphanMemberMtag = Arrays.copyOf(emptyMtag, 56);
        orphanMemberMtag[12] = 1;
        byte[] unsortedMembers = Arrays.copyOf(oneTagMtag, oneTagMtag.length);
        ByteBuffer.wrap(unsortedMembers).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(64, 0x8000_0000_0000_0001L)
            .putLong(72, 0x10L);
        byte[] overlappingMembers = buildOverlappingMembersMtagV1();
        byte[] badUtf8Name = buildOneItemTagMtagV1(new byte[] { 'a', (byte) 0xFF });
        byte[] newlineName = buildOneItemTagMtagV1("a\nb".getBytes(StandardCharsets.UTF_8));
        byte[] badSpanName = Arrays.copyOf(namedMtag, namedMtag.length);
        badSpanName[80] = 1; // name_off != 0

        check(HostCoreRuntime.isValidMtagV1(emptyMtag) && HostCoreRuntime.isEmptyMtagV1(emptyMtag),
            "48 B empty MTAG v1 valid and empty");
        check(HostCoreRuntime.isValidMtagV1(oneTagMtag) && !HostCoreRuntime.isEmptyMtagV1(oneTagMtag),
            "non-empty MTAG v1 (unsigned-sorted members) valid and non-empty");
        check(HostCoreRuntime.isValidMtagV1(namedMtag) && !HostCoreRuntime.isEmptyMtagV1(namedMtag),
            "named MTAG v1 valid and non-empty");
        check(HostCoreRuntime.isValidMtagV1(customMtag) && !HostCoreRuntime.isEmptyMtagV1(customMtag),
            "custom-registry MTAG v1 valid and non-empty");
        check(!HostCoreRuntime.isEmptyMtagV1(orphanMemberMtag),
            "0-tag MTAG with orphan member is not empty");
        for (byte[] bad : List.of(
            badVerMtag, truncMtag, trailingMtag, badFlagMtag, emptyCustomFlag,
            badCustomEnd, badKindOff0, badTagCount, unsortedMembers,
            overlappingMembers, badUtf8Name, newlineName, badSpanName,
            new byte[] { 'J', 'U', 'N', 'K' }
        )) {
            check(!HostCoreRuntime.isValidMtagV1(bad) && !HostCoreRuntime.isEmptyMtagV1(bad),
                "corrupt/unknown MTAG rejected (len=" + bad.length + ")");
        }

        Path bsEmptyMtag = writeClot(dir.resolve("bs-empty-mtag.clot"), 0L,
            List.of(new ModSpec("bloodstream", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0x01L)),
            VersionPolicy.FOURCC_BWIN, false, true, emptyMtag);
        Path clientOneTag = writeClot(dir.resolve("client-one-tag.clot"), 0L,
            List.of(new ModSpec("ctags", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0L)),
            0, false, false, oneTagMtag);
        Path clientOrphan = writeClot(dir.resolve("client-orphan-mtag.clot"), 0L,
            List.of(new ModSpec("corphan", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0L)),
            0, false, false, orphanMemberMtag);
        Path clientBadMtag = writeClot(dir.resolve("client-bad-mtag.clot"), 0L,
            List.of(new ModSpec("cbad", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0L)),
            0, false, false, badVerMtag);
        Path clientTruncMtag = writeClot(dir.resolve("client-trunc-mtag.clot"), 0L,
            List.of(new ModSpec("ctrunc", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0L)),
            0, false, false, truncMtag);

        var bsMtagSum = Mc264PackSync.inspectClot(bsEmptyMtag);
        check(bsMtagSum.hasContentDefs() && !bsMtagSum.hasNonEmptyMcnt(),
            "48 B empty MTAG sets hasContentDefs=true, hasNonEmptyMcnt=false");
        check(Mc264PackSync.isRetainableClientOnly(bsMtagSum, Set.of("laserio")),
            "client-only mod with 48 B empty MTAG retained");
        check(!HostCoreRuntime.probeClotFile(bsEmptyMtag).hasMcnt(),
            "probeClotFile treats empty MTAG as hasMcnt=false");

        var oneTagSum = Mc264PackSync.inspectClot(clientOneTag);
        check(oneTagSum.hasNonEmptyMcnt() && !Mc264PackSync.isRetainableClientOnly(oneTagSum, Set.of()),
            "client-only mod with non-empty MTAG excluded from retention");
        check(!HostCoreRuntime.probeClotFile(clientOneTag).hasMcnt(),
            "probeClotFile treats valid non-empty MTAG as hasMcnt=false");

        check(!Mc264PackSync.isRetainableClientOnly(Mc264PackSync.inspectClot(clientOrphan), Set.of()),
            "client-only mod with orphan-member MTAG excluded from retention");
        check(!Mc264PackSync.isRetainableClientOnly(Mc264PackSync.inspectClot(clientBadMtag), Set.of()),
            "client-only mod with bad-version MTAG excluded from retention");

        // MVBL-only MCNT counts as non-empty so client-only retention rejects it and servers advertise it.
        byte[] tfBytes = "minecraft:torchflower".getBytes(StandardCharsets.UTF_8);
        int mvblPoolOff = com.marrow.hostcore.ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mvblOff = (mvblPoolOff + tfBytes.length + 7) & ~7;
        int mvblLen = 16 + com.marrow.hostcore.McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT;
        int mvblMextOff = (mvblOff + mvblLen + 7) & ~7;
        int mvblTotal = mvblMextOff + com.marrow.hostcore.McntExtDir.MEXT_HEADER_BYTES
            + com.marrow.hostcore.McntExtDir.MEXT_ENTRY_BYTES;
        byte[] mvblMcnt = new byte[mvblTotal];
        ByteBuffer mvblBb = ByteBuffer.wrap(mvblMcnt).order(ByteOrder.LITTLE_ENDIAN);
        mvblBb.putInt(0, com.marrow.hostcore.ItemDef88.MCNT_MAGIC);
        mvblBb.putInt(4, com.marrow.hostcore.ItemDef88.MCNT_VERSION);
        mvblBb.putInt(8, 1 | com.marrow.hostcore.McntExtDir.MCNT_FLAG_EXT_DIR);
        mvblBb.putInt(12, com.marrow.hostcore.ItemDef88.MCNT_TABLE_COUNT);
        mvblBb.putLong(16, mvblTotal);
        mvblBb.putInt(24, mvblPoolOff);
        mvblBb.putInt(28, tfBytes.length);
        System.arraycopy(tfBytes, 0, mvblMcnt, mvblPoolOff, tfBytes.length);
        mvblBb.putInt(com.marrow.hostcore.McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mvblMextOff);
        mvblBb.putInt(mvblOff, com.marrow.hostcore.McntExtDir.MVBL_MAGIC);
        mvblBb.putInt(mvblOff + 4, 1);
        mvblBb.putInt(mvblOff + 8, com.marrow.hostcore.McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT);
        mvblBb.putInt(mvblOff + 12, com.marrow.hostcore.McntExtDir.MVBL_VERSION);
        mvblBb.putLong(mvblOff + 16, com.marrow.hostcore.Xxh64.hash("minecraft:torchflower"));
        mvblBb.putInt(mvblOff + 24, 0);
        mvblBb.putInt(mvblOff + 28, tfBytes.length);
        mvblMcnt[mvblOff + 32] = 10;
        mvblBb.putInt(mvblMextOff, com.marrow.hostcore.McntExtDir.MEXT_MAGIC);
        mvblBb.putShort(mvblMextOff + 4, (short) com.marrow.hostcore.McntExtDir.MEXT_VERSION);
        mvblBb.putShort(mvblMextOff + 6, (short) 1);
        mvblBb.putInt(mvblMextOff + 16, com.marrow.hostcore.McntExtDir.MVBL_MAGIC);
        mvblBb.putInt(mvblMextOff + 20, mvblOff);
        mvblBb.putInt(mvblMextOff + 24, mvblLen);
        mvblBb.putShort(mvblMextOff + 28, (short) com.marrow.hostcore.McntExtDir.MVBL_VERSION);
        Path clientMvbl = writeClot(dir.resolve("client-mvbl.clot"), 0L,
            List.of(new ModSpec("cmvbl", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0L, 0L)),
            0, false, false, mvblMcnt);
        var mvblSum = Mc264PackSync.inspectClot(clientMvbl);
        check(mvblSum.hasContentDefs() && mvblSum.hasNonEmptyMcnt(),
            "MVBL-only MCNT sets hasNonEmptyMcnt=true");
        check(!Mc264PackSync.isRetainableClientOnly(mvblSum, Set.of()),
            "client-only mod with MVBL-only MCNT excluded from retention");
        var mvblOffer = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, dir, "MVBL", List.of(clientMvbl), mvblMcnt, 0L, 0L, null, null);
        check(mvblOffer.canonicalContentHash() != 0L && mvblOffer.manifest().entries().size() == 1,
            "server advertises MVBL-only data_only .clot with non-zero canonicalContentHash");
        check(HostCoreRuntime.probeClotFile(clientBadMtag).hasMcnt(),
            "probeClotFile fails closed (hasMcnt=true) on corrupt MTAG");
        check(!Mc264PackSync.isRetainableClientOnly(Mc264PackSync.inspectClot(clientTruncMtag), Set.of()),
            "client-only mod with truncated MTAG excluded from retention");
        check(HostCoreRuntime.probeClotFile(clientTruncMtag).hasMcnt(),
            "probeClotFile fails closed (hasMcnt=true) on truncated MTAG");
        check(HostCoreRuntime.probeClotFile(clientWithMcnt).hasMcnt(),
            "probeClotFile fails closed (hasMcnt=true) on unknown slot-10 magic");

        // Mc264RegistrySwap.parseMcnt and computeCanonicalContentHash treat valid MTAG as empty MCNT.
        check(Mc264RegistrySwap.parseMcnt(emptyMtag).isEmpty(), "parseMcnt accepts empty MTAG");
        check(Mc264RegistrySwap.parseMcnt(oneTagMtag).isEmpty(), "parseMcnt accepts non-empty MTAG");
        check(Mc264RegistrySwap.parseMcnt(namedMtag).isEmpty(), "parseMcnt accepts named MTAG");
        checkThrows(IllegalArgumentException.class, () -> Mc264RegistrySwap.parseMcnt(badVerMtag),
            "parseMcnt rejects bad-version MTAG");
        checkThrows(IllegalArgumentException.class, () -> Mc264RegistrySwap.parseMcnt(truncMtag),
            "parseMcnt rejects truncated MTAG");
        checkThrows(IllegalArgumentException.class, () -> Mc264RegistrySwap.parseMcnt(unsortedMembers),
            "parseMcnt rejects unsorted MTAG");
        checkThrows(IllegalArgumentException.class, () -> Mc264RegistrySwap.parseMcnt(new byte[] { 1, 2, 3, 4 }),
            "parseMcnt rejects unknown magic");

        check(Mc264RegistrySwap.computeCanonicalContentHash(List.of(), emptyMtag) == 0L,
            "canonical hash treats empty MTAG as empty MCNT");
        check(Mc264RegistrySwap.computeCanonicalContentHash(List.of(), oneTagMtag) == 0L,
            "canonical hash treats valid non-empty MTAG as empty MCNT");
        var bothOne = List.of(new Mc264RegistrySwap.ModIdVersion("echo", "0.1.0"));
        check(Mc264RegistrySwap.computeCanonicalContentHash(bothOne, emptyMtag)
                == Mc264RegistrySwap.computeCanonicalContentHash(bothOne, new byte[0]),
            "canonical hash matches between empty MTAG and absent MCNT");
        check(Mc264RegistrySwap.computeCanonicalContentHash(List.of(), badVerMtag) != 0L,
            "canonical hash still hashes corrupt MTAG");

        check("windows-x86_64".equals(Mc264PackSync.detectHostTarget("Windows 11", "amd64")), "target win x64");
        check("linux-x86_64".equals(Mc264PackSync.detectHostTarget("Linux", "x86_64")), "target linux x64");
        check("macos-arm64".equals(Mc264PackSync.detectHostTarget("Mac OS X", "aarch64")), "target macos arm64");
    }

    private static byte[] buildEmptyMtagV1() {
        ByteBuffer bb = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x4741544D);
        bb.putInt(4, 1);
        return bb.array();
    }

    private static byte[] buildOneItemTagMtagV1(byte[] nameBytes) {
        int trailer = nameBytes != null ? 8 + nameBytes.length : 0;
        ByteBuffer bb = ByteBuffer.allocate(48 + 16 + 16 + trailer).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x4741544D);
        bb.putInt(4, 1);
        bb.putInt(8, 1); // tag_count
        bb.putInt(12, 2); // member_count
        // kind_offs: Block [0,0), Item [0,1), Fluid..Biome [1,1).
        bb.putInt(16, 0);
        bb.putInt(20, 0);
        bb.putInt(24, 1);
        bb.putInt(28, 1);
        bb.putInt(32, 1);
        bb.putInt(36, 1);
        bb.putInt(40, nameBytes != null ? HostCoreRuntime.MTAG_FLAG_NAMES : 0);
        bb.putInt(44, 0);
        // TagDef 0: tag_hash, member_off=0, member_len=2.
        bb.putLong(48, 0x1122_3344_5566_7788L);
        bb.putInt(56, 0);
        bb.putInt(60, 2);
        // Members strictly ascending as unsigned u64 (second has MSB set).
        bb.putLong(64, 0x10L);
        bb.putLong(72, 0x8000_0000_0000_0001L);
        if (nameBytes != null) {
            bb.putInt(80, 0);
            bb.putInt(84, nameBytes.length);
            bb.position(88);
            bb.put(nameBytes);
        }
        return bb.array();
    }

    private static byte[] buildCustomTagMtagV1() {
        ByteBuffer bb = ByteBuffer.allocate(48 + 16 + 8).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x4741544D);
        bb.putInt(4, 1);
        bb.putInt(8, 1);
        bb.putInt(12, 1);
        bb.putInt(40, 1 << 2); // MTAG_FLAG_CUSTOM
        bb.putInt(44, 1); // custom_end
        bb.putLong(48, 0xAABB_CCDD_EEFF_0011L);
        bb.putInt(56, 0);
        bb.putInt(60, 1);
        bb.putLong(64, 0x42L);
        return bb.array();
    }

    private static byte[] buildOverlappingMembersMtagV1() {
        ByteBuffer bb = ByteBuffer.allocate(48 + 32 + 8).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x4741544D);
        bb.putInt(4, 1);
        bb.putInt(8, 2);
        bb.putInt(12, 1);
        bb.putInt(20, 2);
        bb.putInt(24, 2);
        bb.putInt(28, 2);
        bb.putInt(32, 2);
        bb.putInt(36, 2);
        bb.putLong(48, 1L);
        bb.putInt(56, 0);
        bb.putInt(60, 1);
        bb.putLong(64, 2L);
        bb.putInt(72, 0);
        bb.putInt(76, 1);
        bb.putLong(80, 0x99L);
        return bb.array();
    }

    // -------------------------------------------------------------------------
    // 3. Server manifest builder
    // -------------------------------------------------------------------------

    private static void testServerOfferBuilder(Path dir) throws Exception {
        Files.createDirectories(dir);
        String winB3 = "a".repeat(64);
        String lnxB3 = "b".repeat(64);
        String lockJson = """
            {
              "schema": 1,
              "mc": "26.4.1",
              "mods": [
                {
                  "id": "enderio",
                  "version": "0.0.5",
                  "needs_pc_access": false,
                  "layers": [
                    {"kind": "clot-windows-x86_64", "blake3": "%s", "size": 1024, "urls": ["https://evil.example/a.clot"]},
                    {"kind": "clot-linux-x86_64", "blake3": "%s", "size": 1024, "urls": ["https://evil.example/b.clot"]},
                    {"kind": "assets", "blake3": "%s", "size": 10, "urls": ["https://evil.example/c.zip"]}
                  ]
                },
                {
                  "id": "pcmod",
                  "version": "1.0.0",
                  "needs_pc_access": true,
                  "layers": []
                }
              ]
            }
            """.formatted(winB3, lnxB3, "c".repeat(64));
        Files.writeString(dir.resolve("marrow.lock.json"), lockJson, StandardCharsets.UTF_8);

        Path enderio = writeClot(dir.resolve("enderio.clot"), 0x1111L,
            List.of(new ModSpec("enderio", "0.0.5", Mc264PackSync.SIDE_BOTH, 0x03L, 0x01L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        Path decor = writeClot(dir.resolve("smp-decor.clot"), 0x2222L,
            List.of(new ModSpec("smp-decor", "1.0.0", Mc264PackSync.SIDE_BOTH, 0L, 0L)),
            0, false, false, null);
        Path privMod = writeClot(dir.resolve("priv-mod.clot"), 0x3333L,
            List.of(new ModSpec("priv-mod", "0.2.0", Mc264PackSync.SIDE_BOTH, 0x01L, 0L)),
            VersionPolicy.FOURCC_BMAC, false, false, null);
        Path shaderData = writeClot(dir.resolve("shader-data.clot"), 0x4444L,
            List.of(new ModSpec("shader-data", "0.1.0", Mc264PackSync.SIDE_BOTH, 0L, 0L)),
            0, false, true, null);
        Path pcMod = writeClot(dir.resolve("pcmod.clot"), 0x5555L,
            List.of(new ModSpec("pcmod", "1.0.0", Mc264PackSync.SIDE_BOTH, 0x01L, 0L)),
            VersionPolicy.FOURCC_BMOD, false, false, null);
        Path srvOnly = writeClot(dir.resolve("srv-only.clot"), 0L,
            List.of(new ModSpec("srv-only", "1.0.0", Mc264PackSync.SIDE_SERVER, 0x01L, 0L)),
            VersionPolicy.FOURCC_BLNX, false, false, null);
        Path cliOnly = writeClot(dir.resolve("cli-only.clot"), 0L,
            List.of(new ModSpec("bloodstream", "1.0.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);

        var offer = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1,
            dir,
            "\u00A7aExample SMP\nhttps://example.com",
            List.of(enderio, decor, privMod, shaderData, pcMod, srvOnly, cliOnly),
            new byte[] { 10, 20, 30 },
            0xABCDEFL,
            0x998877L,
            null,
            null
        );
        check(offer.requiresMarrow(), "modded server requires Marrow");
        check(!offer.manifestJson().contains("://")
            && !offer.manifestJson().contains("http")
            && !offer.manifestJson().contains("evil.example"), "manifest never contains URLs");
        check(!offer.manifestJson().contains("\"url"), "manifest never contains url/urls keys");
        check(!offer.manifestJson().contains("\"registry\":"), "manifest never contains registry key");
        check(offer.manifest().entries().size() == 5, "5 advertised entries (side-only skipped)");
        check("registry".equals(offer.manifest().entries().get(0).kind()), "enderio is registry");
        check(winB3.equals(offer.manifest().entries().get(0).targetBlake3().get("windows-x86_64")),
            "enderio target_blake3 win");
        check(lnxB3.equals(offer.manifest().entries().get(0).targetBlake3().get("linux-x86_64")),
            "enderio target_blake3 linux");
        check("data_only".equals(offer.manifest().entries().get(1).kind()), "smp-decor is data_only");
        check(offer.dataEntries().containsKey(1), "dataEntries contains index 1");
        check("unlisted_binary".equals(offer.manifest().entries().get(2).kind()), "priv-mod is unlisted_binary");
        check("0000000000003333".equals(offer.manifest().entries().get(2).requiredPackHash()), "priv-mod req hash");
        check("unlisted_binary".equals(offer.manifest().entries().get(3).kind()),
            "shader-cache clot is NOT advertised as data_only");
        check("unlisted_binary".equals(offer.manifest().entries().get(4).kind()),
            "needs_pc_access mod is NOT advertised as registry");
        check(offer.serverModIds().contains("enderio") && !offer.serverModIds().contains("smp-decor")
            && !offer.serverModIds().contains("srv-only") && !offer.serverModIds().contains("bloodstream"),
            "serverModIds excludes data_only and side-only mods");

        // Empty server does not require Marrow.
        var emptyOffer = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, dir, "Vanilla+", List.of(srvOnly), new byte[0], 0L, 0L, null, null);
        check(!emptyOffer.requiresMarrow() && emptyOffer.manifest().entries().isEmpty(),
            "server with only server-only mod allows vanilla");

        // Override manifest: valid with mounted data_only, rejected with URL or unmounted data_only.
        String decorB3 = Mc264PackSync.computeFileBlake3Hex(decor, Mc264DataClotTransfer.MAX_ENTRY_BYTES);
        long decorSz = Files.size(decor);
        Path goodOverride = dir.resolve("override-ok.json");
        Files.writeString(goodOverride,
            "{\"schema\":1,\"server_name\":\"Custom\",\"entries\":[{\"kind\":\"data_only\",\"id\":\"smp-decor\","
                + "\"version\":\"1.0.0\",\"blake3\":\"" + decorB3 + "\",\"size\":" + decorSz + "}]}",
            StandardCharsets.UTF_8);
        var ov = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, dir, "X", List.of(decor), new byte[0], 0L, 1L, goodOverride.toString(), null);
        check(ov.dataEntries().size() == 1 && ov.dataEntries().get(0).size() == decorSz,
            "override manifest binds mounted data_only clot");

        Path urlOverride = dir.resolve("override-url.json");
        Files.writeString(urlOverride,
            "{\"schema\":1,\"registry\":\"https://evil.example\",\"entries\":[]}", StandardCharsets.UTF_8);
        checkThrows(IllegalArgumentException.class,
            () -> Mc264PackSync.buildServerOffer(
                HostAbi.MC_26_4_1, dir, "X", List.of(), new byte[0], 0L, 0L, urlOverride.toString(), null),
            "override manifest rejects registry URL key");

        Path unmountedOverride = dir.resolve("override-missing.json");
        Files.writeString(unmountedOverride,
            "{\"schema\":1,\"entries\":[{\"kind\":\"data_only\",\"id\":\"ghost\",\"version\":\"1.0.0\","
                + "\"blake3\":\"" + "f".repeat(64) + "\",\"size\":320}]}",
            StandardCharsets.UTF_8);
        checkThrows(IllegalArgumentException.class,
            () -> Mc264PackSync.buildServerOffer(
                HostAbi.MC_26_4_1, dir, "X", List.of(decor), new byte[0], 0L, 0L, unmountedOverride.toString(), null),
            "override manifest rejects unmounted data_only clot");

        // Fused vs multi-.clot canonicalContentHash parity.
        Path fused = writeClot(dir.resolve("fused.clot"), 0x1L,
            List.of(
                new ModSpec("alpha", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L),
                new ModSpec("beta", "2.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)
            ), 0, false, false, null);
        Path a = writeClot(dir.resolve("a.clot"), 0x1L,
            List.of(new ModSpec("alpha", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)), 0, false, false, null);
        Path b = writeClot(dir.resolve("b.clot"), 0x1L,
            List.of(new ModSpec("beta", "2.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)), 0, false, false, null);
        byte[] mcnt = { 1, 2, 3, 4, 5 };
        long hFused = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, dir, "S", List.of(fused), mcnt, 1L, 2L, null, null).canonicalContentHash();
        long hSplit = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, dir, "S", List.of(b, a), mcnt, 1L, 2L, null, null).canonicalContentHash();
        check(hFused != 0L && hFused == hSplit, "fused and split .clots share canonicalContentHash");

        // Fused server .clot with SIDE_BOTH + SIDE_SERVER + SIDE_CLIENT puts ONLY SIDE_BOTH in serverModIds.
        Path fusedMixed = writeClot(dir.resolve("fused-mixed.clot"), 0x77L,
            List.of(
                new ModSpec("sharedmod", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L),
                new ModSpec("srvsecret", "1.0.0", Mc264PackSync.SIDE_SERVER, 1L, 0L),
                new ModSpec("clihud", "1.0.0", Mc264PackSync.SIDE_CLIENT, 1L, 0L)
            ), VersionPolicy.FOURCC_BWIN, false, false, null);
        var fmOffer = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, dir, "S", List.of(fusedMixed), new byte[0], 0x77L, 0L, null, null);
        check(fmOffer.serverModIds().equals(Set.of("sharedmod")),
            "serverModIds contains only SIDE_BOTH sub-mods of fused server .clot");

        // Override manifest aligns serverModIds strictly with advertised non-data_only entries.
        Path subsetOverride = dir.resolve("override-subset.json");
        Files.writeString(subsetOverride,
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"alpha\",\"version\":\"1.0.0\"}]}",
            StandardCharsets.UTF_8);
        var subOffer = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, dir, "S", List.of(a, b, decor), new byte[0], 1L, 0L, subsetOverride.toString(), null);
        check(subOffer.serverModIds().equals(Set.of("alpha")),
            "override manifest restricts serverModIds to advertised non-data_only entries");
        check(ov.serverModIds().isEmpty(), "data_only-only override manifest has empty serverModIds");
    }

    // -------------------------------------------------------------------------
    // 4. CLI parsing, argv, and RemoteSwapPlan
    // -------------------------------------------------------------------------

    private static void testSyncCliParsingAndSwapPlan(Path dir) throws Exception {
        Files.createDirectories(dir);
        Path cli = dir.resolve("marrow.exe");
        Path mf = dir.resolve("offer.json");
        List<String> noReg = Mc264PackSync.buildSyncCommand(cli, mf, false, null, dir, List.of());
        check(!noReg.contains("--registry") && noReg.contains("--plan") && noReg.contains("--strict-remote"),
            "buildSyncCommand omits --registry when unset");
        List<String> withReg = Mc264PackSync.buildSyncCommand(cli, mf, true, "  /tmp/reg ", dir, List.of(mf));
        check(withReg.contains("--registry") && withReg.contains("/tmp/reg") && withReg.contains("--apply")
            && withReg.contains("--local-clot"),
            "buildSyncCommand includes explicit --registry and --local-clot");

        // NDJSON progress + apply result (total_download_bytes stays at pre-apply total, per-mod resets to 0).
        String b3 = "d".repeat(64);
        String ndjson = "{\"event\":\"progress\",\"id\":\"voice\",\"phase\":\"download\",\"done_bytes\":500,\"total_bytes\":1000}\n"
            + "{\"event\":\"result\",\"ok\":true,\"mode\":\"apply\",\"server_name\":\"SMP\",\"pack_id\":\"\","
            + "\"pack_version\":\"\",\"total_download_bytes\":1000,\"total_size_bytes\":1000,\"total_data_bytes\":0,"
            + "\"mods\":[{\"id\":\"voice\",\"version\":\"1.0.0\",\"name\":\"Voice\",\"kind\":\"registry\","
            + "\"cached\":true,\"size\":1000,\"download_bytes\":0,\"blake3\":\"" + b3 + "\","
            + "\"clot_path\":\"" + dir.resolve("voice.clot").toString().replace("\\", "/") + "\","
            + "\"caps\":[\"Render\",\"Mic\",\"Cache\"],\"caps_mask_hex\":\"0x84001\","
            + "\"sensitive_caps\":[\"Mic\"],\"allowed_svc_mask_hex\":\"0x127ef\","
            + "\"sensitive_svc_mask_hex\":\"0x4000\",\"required_pack_hash\":\"\",\"local_match\":false}],\"errors\":[]}\n";
        var ev = Mc264PackSync.parseProgressLine(ndjson.split("\n")[0]);
        check(ev != null && "voice".equals(ev.id()) && ev.doneBytes() == 500L, "parseProgressLine");
        var res = Mc264PackSync.parseSyncResult(ndjson, 0, "apply");
        check(res.ok() && res.hasSensitiveCaps() && res.allSensitiveCaps().equals(List.of("Mic")),
            "parseSyncResult parses PascalCase sensitive caps");
        var vm = res.mods().get(0);
        check(vm.effectiveAllowedSvcMask(false) == 0x127efL, "unconsented excludes SVC_BIT_MIC, keeps SVC_BIT_CACHE");
        check(vm.effectiveAllowedSvcMask(true) == 0x167efL, "consented ORs SVC_BIT_MIC");

        // Reject SVC_BIT_ADMIN and unconsented sensitive bit inside allowed_svc_mask_hex.
        var badAdmin = Mc264PackSync.parseSyncResult(ndjson.replace("0x127ef", "0x127ff"), 0, "apply");
        check(!badAdmin.ok() && badAdmin.policyRejected(), "reject SVC_BIT_ADMIN in allowed_svc_mask_hex");
        var badSens = Mc264PackSync.parseSyncResult(ndjson.replace("0x127ef", "0x167ef"), 0, "apply");
        check(!badSens.ok() && badSens.policyRejected(), "reject sensitive bit leaked in allowed_svc_mask_hex");
        var badCap = Mc264PackSync.parseSyncResult(ndjson.replace("0x84001", "0x10001"), 0, "apply");
        check(!badCap.ok() && badCap.policyRejected(), "reject CAP_FS in caps_mask_hex");
        check(badCap.declineReasonCode() == PackSyncCodec.DECLINE_POLICY_REJECT,
            "policy-rejected SyncResult maps to DECLINE_POLICY_REJECT");

        // MPS1 DECLINE reason classification for CLI error strings (plan and apply).
        for (String policyErr : List.of(
            "evil@1.0.0: rejected due to remote-denied mod capabilities [.Host]",
            "evil@1.0.0: unknown capability 'Foo'",
            "evil@1.0.0: .clot requests remote-denied capabilities [.Fs]"
        )) {
            var pr = Mc264PackSync.parseSyncResult(syncErrJson("plan", policyErr), 1, "plan");
            check(!pr.ok() && pr.policyRejected()
                && pr.declineReasonCode() == PackSyncCodec.DECLINE_POLICY_REJECT,
                "policy error maps to DECLINE_POLICY_REJECT: " + policyErr);
        }
        for (String verifyErr : List.of(
            "alpha@1.0.0: target_blake3 mismatch for windows-x86_64 (manifest=aa, registry=bb)",
            "blake3 mismatch for clot layer (expected deadbeef)",
            ".clot failed embedded BLAKE3 digest validation",
            "decor@1.0.0: cached data-only .clot deadbeef is corrupt or tampered",
            "alpha@1.0.0: cached .clot failed strict-remote verification: bad section",
            "alpha@1.0.0: failed to verify archive",
            "size mismatch for clot layer (expected 10, got 9)",
            "clot layer failed .clot header validation"
        )) {
            var vr = Mc264PackSync.parseSyncResult(syncErrJson("apply", verifyErr), 1, "apply");
            check(!vr.ok() && !vr.policyRejected()
                && vr.declineReasonCode() == PackSyncCodec.DECLINE_VERIFY_FAIL,
                "verify error maps to DECLINE_VERIFY_FAIL: " + verifyErr);
        }
        for (String fetchErr : List.of(
            "download failed for 'https://example.invalid/alpha.clot' (exit=22)",
            "offline: missing layer deadbeef",
            "failed to write verified layer into 'store/v1/layers/de/deadbeef'"
        )) {
            var fr = Mc264PackSync.parseSyncResult(syncErrJson("plan", fetchErr), 1, "plan");
            check(!fr.ok() && !fr.policyRejected()
                && fr.declineReasonCode() == PackSyncCodec.DECLINE_FETCH_FAIL,
                "fetch/io error maps to DECLINE_FETCH_FAIL: " + fetchErr);
        }

        // buildRemoteSwapPlan: fused server sub-mods, data_only, retained bloodstream, colliding + vessel skipped.
        Path fusedSrv = writeClot(dir.resolve("fused-srv.clot"), 0x10L,
            List.of(
                new ModSpec("alpha", "1.0.0", Mc264PackSync.SIDE_BOTH, 0x01L, 0L),
                new ModSpec("alpha_sub", "1.0.0", Mc264PackSync.SIDE_BOTH, 0x02L, 0L)
            ), VersionPolicy.FOURCC_BWIN, false, false, null);
        Path dataSrv = writeClot(dir.resolve("decor.clot"), 0L,
            List.of(new ModSpec("decor", "1.0.0", Mc264PackSync.SIDE_BOTH, 0L, 0L)),
            0, false, false, null);
        Path localBs = writeClot(dir.resolve("bloodstream.clot"), 0L,
            List.of(new ModSpec("bloodstream", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, true, null);
        Path localCollide = writeClot(dir.resolve("alpha-sub-local.clot"), 0L,
            List.of(new ModSpec("alpha_sub", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0L)),
            0, false, false, null);
        Path localDecorCollide = writeClot(dir.resolve("decor-local.clot"), 0L,
            List.of(new ModSpec("decor", "0.1.0", Mc264PackSync.SIDE_CLIENT, 0x01L, 0L)),
            0, false, false, null);
        Path localVessel = writeClot(dir.resolve("vessel.clot"), 0L,
            List.of(new ModSpec("vessel", "0.1.0", Mc264PackSync.SIDE_BOTH, 0x01L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);

        var rAlpha = new Mc264PackSync.SyncModReport(
            "alpha", "1.0.0", "Alpha", "registry", true, Files.size(fusedSrv), 0L, b3,
            fusedSrv.toString(), List.of("Render"), 0x03L, List.of(), 0x127efL, 0L, "", false);
        var rDecor = new Mc264PackSync.SyncModReport(
            "decor", "1.0.0", "Decor", "data_only", false, Files.size(dataSrv), Files.size(dataSrv), b3,
            "", List.of(), 0L, List.of(), 0L, 0L, "", false);

        var plan = Mc264PackSync.buildRemoteSwapPlan(
            List.of(rAlpha, rDecor),
            Map.of(1, dataSrv),
            false,
            true,
            List.of(localBs, localCollide, localDecorCollide, localVessel)
        );
        check(plan.serverModIds().equals(List.of("alpha", "alpha_sub")),
            "server_mod_ids includes every fused sub-mod and excludes data_only + retained local");
        check(plan.localModIds().isEmpty(),
            "non-matching server .clot yields empty local_mod_ids even when mod_id collides with baseline");
        check(plan.retainedClientOnlyCount() == 1 && plan.slots().size() == 3,
            "only non-colliding bloodstream retained");
        check(!plan.slots().get(2).isServer() && plan.slots().get(2).allowedSvcMask() == null,
            "retained slot is !is_server and omits allowed_svc_mask_hex");

        String json = Mc264PackSync.buildSwapBeginJson(true, dir.resolve("rcfg"), plan.serverModIds(), plan.slots());
        JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
        check("remote".equals(parsed.get("mode").getAsString()), "swap_begin mode=remote");
        JsonArray slots = parsed.getAsJsonArray("slots");
        check("0x127ef".equals(slots.get(0).getAsJsonObject().get("allowed_svc_mask_hex").getAsString()),
            "slot 0 mask hex");
        check("0x0".equals(slots.get(1).getAsJsonObject().get("allowed_svc_mask_hex").getAsString()),
            "data_only slot mask is 0x0");
        check(!slots.get(2).getAsJsonObject().has("allowed_svc_mask_hex"),
            "retained local slot omits allowed_svc_mask_hex");
        check(!parsed.has("local_mod_ids"),
            "swap_begin omits local_mod_ids when empty");

        // Partial-overlap local_mod_ids: exact path + exact BLAKE3 copy match; mismatched hash,
        // non-local, SIDE_SERVER, and colliding unmatched server .clot all fail closed.
        Path baseEar = writeClot(dir.resolve("base-earshot.clot"), 0x91L,
            List.of(
                new ModSpec("earshot", "0.0.2", Mc264PackSync.SIDE_BOTH, 0x01L, 0L),
                new ModSpec("ear_srv", "0.0.2", Mc264PackSync.SIDE_SERVER, 0x01L, 0L)
            ), VersionPolicy.FOURCC_BWIN, false, false, null);
        Path casEarCopy = dir.resolve("cas-earshot-copy.clot");
        Files.copy(baseEar, casEarCopy);
        Path baseArc = writeClot(dir.resolve("base-arcana.clot"), 0x92L,
            List.of(new ModSpec("arcana", "0.0.1", Mc264PackSync.SIDE_BOTH, 0x01L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        Path srvArcDiff = writeClot(dir.resolve("srv-arcana-v2.clot"), 0x93L,
            List.of(new ModSpec("arcana", "0.0.2", Mc264PackSync.SIDE_BOTH, 0x01L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        Path basePriv = writeClot(dir.resolve("base-priv.clot"), 0x94L,
            List.of(new ModSpec("privmod", "1.0.0", Mc264PackSync.SIDE_BOTH, 0x01L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        Path srvOnly = writeClot(dir.resolve("srv-only.clot"), 0x95L,
            List.of(new ModSpec("srvonly", "1.0.0", Mc264PackSync.SIDE_BOTH, 0x01L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        var rEar = new Mc264PackSync.SyncModReport(
            "earshot", "0.0.2", "Earshot", "registry", true, Files.size(casEarCopy), 0L, b3,
            casEarCopy.toString(), List.of(), 0x01L, List.of(), 0x127efL, 0L, "", false);
        var rArc = new Mc264PackSync.SyncModReport(
            "arcana", "0.0.2", "Arcana", "registry", true, Files.size(srvArcDiff), 0L, b3,
            srvArcDiff.toString(), List.of(), 0x01L, List.of(), 0x127efL, 0L, "", false);
        var rPriv = new Mc264PackSync.SyncModReport(
            "privmod", "1.0.0", "Priv", "unlisted_binary", true, Files.size(basePriv), 0L, b3,
            basePriv.toString(), List.of(), 0x01L, List.of(), 0x127efL, 0L, "0000000000000094", true);
        var rSrvOnly = new Mc264PackSync.SyncModReport(
            "srvonly", "1.0.0", "SrvOnly", "registry", true, Files.size(srvOnly), 0L, b3,
            srvOnly.toString(), List.of(), 0x01L, List.of(), 0x127efL, 0L, "", false);
        var overlapPlan = Mc264PackSync.buildRemoteSwapPlan(
            List.of(rEar, rArc, rPriv, rSrvOnly),
            Map.of(),
            false,
            false,
            List.of(baseEar, baseArc, basePriv)
        );
        check(overlapPlan.localModIds().equals(List.of("earshot", "privmod")),
            "local_mod_ids includes exact BLAKE3 copy and exact path, excludes mismatch/non-local/SIDE_SERVER: "
                + overlapPlan.localModIds());
        String overlapJson = Mc264PackSync.buildSwapBeginJson(
            true, dir.resolve("rcfg"), overlapPlan.serverModIds(), overlapPlan.localModIds(), overlapPlan.slots());
        JsonArray localArr = JsonParser.parseString(overlapJson).getAsJsonObject().getAsJsonArray("local_mod_ids");
        check(localArr != null && localArr.size() == 2
            && "earshot".equals(localArr.get(0).getAsString())
            && "privmod".equals(localArr.get(1).getAsString()),
            "swap_begin serializes local_mod_ids when non-empty");
        String baseJson = Mc264PackSync.buildSwapBeginJson(
            false, null, overlapPlan.serverModIds(), overlapPlan.localModIds(), List.of());
        check(!JsonParser.parseString(baseJson).getAsJsonObject().has("local_mod_ids"),
            "baseline swap_begin never emits local_mod_ids");

        // An unmatched server .clot colliding on earshot revokes earshot from local_mod_ids.
        Path spoofEar = writeClot(dir.resolve("spoof-earshot.clot"), 0x96L,
            List.of(new ModSpec("earshot", "0.0.2", Mc264PackSync.SIDE_BOTH, 0x01L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        var rSpoofEar = new Mc264PackSync.SyncModReport(
            "earshot", "0.0.2", "Spoof", "registry", true, Files.size(spoofEar), 0L, b3,
            spoofEar.toString(), List.of(), 0x01L, List.of(), 0x127efL, 0L, "", false);
        var collidePlan = Mc264PackSync.buildRemoteSwapPlan(
            List.of(rEar, rSpoofEar), Map.of(), false, false, List.of(baseEar));
        check(collidePlan.localModIds().isEmpty(),
            "colliding unmatched server .clot revokes mod_id from local_mod_ids");

        // Reject data_only with shader cache or non-zero caps, and server mod with reserved id.
        Path badData = writeClot(dir.resolve("bad-data.clot"), 0L,
            List.of(new ModSpec("decor", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
            0, false, false, null);
        checkThrows(IllegalArgumentException.class,
            () -> Mc264PackSync.buildRemoteSwapPlan(List.of(rDecor), Map.of(0, badData), false, false, List.of()),
            "reject data_only with non-zero caps_mask");
        Path reservedSrv = writeClot(dir.resolve("res-srv.clot"), 0x1L,
            List.of(new ModSpec("bloodstream", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        var rRes = new Mc264PackSync.SyncModReport(
            "bloodstream", "1.0.0", "BS", "registry", true, Files.size(reservedSrv), 0L, b3,
            reservedSrv.toString(), List.of("Render"), 1L, List.of(), 0x127efL, 0L, "", false);
        checkThrows(IllegalArgumentException.class,
            () -> Mc264PackSync.buildRemoteSwapPlan(List.of(rRes), Map.of(), false, false, List.of()),
            "reject server .clot with reserved mod_id");
    }

    // -------------------------------------------------------------------------
    // 5. Mc264DataClotTransfer
    // -------------------------------------------------------------------------

    private static void testDataClotTransfer(Path dir) throws Exception {
        Files.createDirectories(dir);
        int size = Mc264DataClotTransfer.CHUNK_BYTES * 2 + 1234;
        byte[] payload = new byte[size];
        for (int i = 0; i < size; i++) {
            payload[i] = (byte) ((i * 31 + 7) ^ (i >>> 5));
        }
        Path src = dir.resolve("big-decor.clot");
        Files.write(src, payload);
        String b3 = Blake3.toHex(Blake3.hash(payload));

        var srvEntry = new Mc264DataClotTransfer.ServerDataEntry(2, "big-decor", src, b3, size);
        var limiter = new Mc264DataClotTransfer.ServerLimiter(2, 2, 20, size * 4L);
        Path tmpDir = dir.resolve("dl-tmp");
        var pending = new Mc264DataClotTransfer.PendingEntry(2, "big-decor", "1.0.0", b3, size);

        // Full 3-chunk transfer round-trip.
        try (var dl = new Mc264DataClotTransfer.ClientDownload(tmpDir, List.of(pending))) {
            Path completed = null;
            int chunks = 0;
            while (true) {
                var nr = dl.nextRequest();
                check(nr != null, "nextRequest present before complete");
                limiter.onTick();
                var sr = limiter.submit(77, new PackSyncCodec.DataReq(77, nr.entryIdx(), nr.offset()), srvEntry);
                check(sr.status() == Mc264DataClotTransfer.ServeStatus.SENT, "chunk served");
                var decoded = (PackSyncCodec.DataChunk) PackSyncCodec.decodeMps1(sr.encodedChunk(), false);
                var out = dl.acceptChunk(decoded);
                chunks++;
                if (out.status() == Mc264DataClotTransfer.ChunkStatus.ENTRY_COMPLETE) {
                    completed = out.tempFile();
                    break;
                }
                check(out.status() == Mc264DataClotTransfer.ChunkStatus.NEED_MORE, "chunk accepted");
            }
            check(chunks == 3, "expected 3 chunks for 1 MiB + 1234 B");
            check(Arrays.equals(payload, Files.readAllBytes(completed)), "downloaded bytes exact match");
            check(dl.markEntryVerified(2, completed) == null && dl.isDone(), "download done after verify");
            check(!Files.exists(completed), "temp file deleted after markEntryVerified");
        }

        // ServerLimiter validation & rate limiting.
        limiter.onTick();
        check(limiter.submit(77, new PackSyncCodec.DataReq(77, 2, 128), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.INVALID, "reject unaligned offset");
        check(limiter.submit(77, new PackSyncCodec.DataReq(77, 2, size), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.INVALID, "reject offset >= size");
        check(limiter.submit(77, new PackSyncCodec.DataReq(77, 9, 0), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.INVALID, "reject wrong entryIdx");
        // 2 immediate + 2 queued + 5th -> ABUSE.
        check(limiter.submit(77, new PackSyncCodec.DataReq(77, 2, 0), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.SENT, "burst 1 sent");
        check(limiter.submit(77, new PackSyncCodec.DataReq(77, 2, 0), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.SENT, "burst 2 sent");
        check(limiter.submit(77, new PackSyncCodec.DataReq(77, 2, 0), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.QUEUED, "burst 3 queued");
        check(limiter.submit(77, new PackSyncCodec.DataReq(77, 2, 0), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.QUEUED, "burst 4 queued");
        check(limiter.submit(77, new PackSyncCodec.DataReq(77, 2, 0), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.ABUSE, "burst 5 rejected as abuse");
        limiter.onTick();
        AtomicInteger drained = new AtomicInteger();
        check(limiter.drain(77, f -> drained.incrementAndGet()) == null && drained.get() == 2,
            "queued chunks drain on next tick");

        // ClientDownload deletes temp file on bad chunk & enforces 32/64 MiB caps.
        checkThrows(IllegalArgumentException.class,
            () -> new Mc264DataClotTransfer.PendingEntry(0, "x", "1.0.0", b3, Mc264DataClotTransfer.MAX_ENTRY_BYTES + 1),
            "reject >32 MiB entry");
        var e32a = new Mc264DataClotTransfer.PendingEntry(0, "a", "1.0.0", b3, Mc264DataClotTransfer.MAX_ENTRY_BYTES);
        var e32b = new Mc264DataClotTransfer.PendingEntry(1, "b", "1.0.0", b3, Mc264DataClotTransfer.MAX_ENTRY_BYTES);
        var e1 = new Mc264DataClotTransfer.PendingEntry(2, "c", "1.0.0", b3, 1);
        checkThrows(IllegalArgumentException.class,
            () -> {
                try (var _ = new Mc264DataClotTransfer.ClientDownload(tmpDir, List.of(e32a, e32b, e1))) {
                    // unreachable
                }
            },
            "reject >64 MiB total");

        Path errTmpDir = dir.resolve("err-tmp");
        try (var dl = new Mc264DataClotTransfer.ClientDownload(errTmpDir, List.of(pending))) {
            byte[] c0 = Arrays.copyOfRange(payload, 0, Mc264DataClotTransfer.CHUNK_BYTES);
            check(dl.acceptChunk(new PackSyncCodec.DataChunk(1, 2, 0, size, c0)).status()
                == Mc264DataClotTransfer.ChunkStatus.NEED_MORE, "first chunk written");
            // Wrong offset must fail and delete temp file.
            check(dl.acceptChunk(new PackSyncCodec.DataChunk(1, 2, 0, size, c0)).status()
                == Mc264DataClotTransfer.ChunkStatus.ERROR, "duplicate offset rejected");
        }
        try (Stream<Path> s = Files.list(errTmpDir)) {
            check(s.findAny().isEmpty(), "temp file cleaned up on chunk error");
        }

        // parseVerifyOutput checks.
        Path absStore = dir.resolve("stored.clot").toAbsolutePath().normalize();
        String okOut = "{\"event\":\"result\",\"ok\":true,\"mode\":\"verify_data_clot\",\"blake3\":\"" + b3
            + "\",\"size\":320,\"mc_code\":260401,\"assets\":1,\"stored\":true,\"clot_path\":\""
            + absStore.toString().replace("\\", "/") + "\",\"store_path\":\""
            + absStore.toString().replace("\\", "/") + "\",\"errors\":[]}\n";
        check(Mc264DataClotTransfer.parseVerifyOutput(okOut, 0, b3, 320).ok(), "parseVerifyOutput ok");
        check(!Mc264DataClotTransfer.parseVerifyOutput(okOut, 1, b3, 320).ok(), "parseVerifyOutput rejects exit 1");
        check(!Mc264DataClotTransfer.parseVerifyOutput(okOut, 0, b3, 321).ok(), "parseVerifyOutput rejects size mismatch");
        check(!Mc264DataClotTransfer.parseVerifyOutput(okOut.replace("\"stored\":true", "\"stored\":false"), 0, b3, 320).ok(),
            "parseVerifyOutput rejects stored=false");

        // verifyAndStore deletes temp file even when size mismatch / missing CLI fails.
        Path badTmp = dir.resolve("orphan.clot.part");
        Files.write(badTmp, new byte[10]);
        var vr = Mc264DataClotTransfer.verifyAndStore(
            dir.resolve("missing-marrow"), badTmp, b3, 999, Duration.ofSeconds(2), new AtomicReference<>(), () -> false);
        check(!vr.ok() && !Files.exists(badTmp), "verifyAndStore deletes temp file on failure");

        // Shared GlobalBudget throttles across concurrent connections and drains cleanly on next 50 ms window.
        long[] clock = { 1_000_000_000L };
        var sharedBudget = new Mc264DataClotTransfer.GlobalBudget(
            2, Mc264DataClotTransfer.CHUNK_BYTES * 2L, Mc264DataClotTransfer.GLOBAL_WINDOW_NANOS, () -> clock[0]);
        var limA = new Mc264DataClotTransfer.ServerLimiter(4, 4, 20, size * 4L, sharedBudget);
        var limB = new Mc264DataClotTransfer.ServerLimiter(4, 4, 20, size * 4L, sharedBudget);
        check(limA.submit(1, new PackSyncCodec.DataReq(1, 2, 0), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.SENT, "global budget chunk 1 (conn A) sent");
        check(limB.submit(2, new PackSyncCodec.DataReq(2, 2, 0), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.SENT, "global budget chunk 2 (conn B) sent");
        check(limB.submit(2, new PackSyncCodec.DataReq(2, 2, Mc264DataClotTransfer.CHUNK_BYTES), srvEntry).status()
            == Mc264DataClotTransfer.ServeStatus.QUEUED, "global budget chunk 3 deferred cleanly");
        AtomicInteger deferredDrain = new AtomicInteger();
        check(limB.drain(2, f -> deferredDrain.incrementAndGet()) == null && deferredDrain.get() == 0
            && limB.pendingCount() == 1, "drain stays deferred within same 50 ms window");
        clock[0] += Mc264DataClotTransfer.GLOBAL_WINDOW_NANOS;
        limB.onTick();
        check(limB.drain(2, f -> deferredDrain.incrementAndGet()) == null && deferredDrain.get() == 1
            && limB.pendingCount() == 0, "deferred chunk drains after 50 ms window resets");

        // IO_ERROR returns generic client-safe error without leaking server filesystem paths.
        Path missingPath = dir.resolve("secret-internal-subdir").resolve("gone.clot");
        var missingEntry = new Mc264DataClotTransfer.ServerDataEntry(0, "gone", missingPath, b3, 320);
        var missRes = limA.submit(1, new PackSyncCodec.DataReq(1, 0, 0), missingEntry);
        check(missRes.status() == Mc264DataClotTransfer.ServeStatus.IO_ERROR
            && !missRes.error().contains("secret-internal-subdir")
            && !missRes.error().contains("gone.clot")
            && missRes.internalDetail() != null && missRes.internalDetail().contains("gone.clot"),
            "IO_ERROR hides server path from client error while preserving internalDetail");
    }

    // -------------------------------------------------------------------------
    // 6. MarrowPackSyncTask state machine
    // -------------------------------------------------------------------------

    private static final class RecordingSink implements MarrowPackSyncTask.Sink {
        final List<String> order = new ArrayList<>();
        final List<byte[]> packSync = new ArrayList<>();
        final List<byte[]> cfgSync = new ArrayList<>();
        String disconnected;

        @Override public void sendPackSync(byte[] p) { order.add("PACK"); packSync.add(p); }
        @Override public void sendHandshake(byte[] p) { order.add("MHS1"); }
        @Override public void sendCfgSync(byte[] p) { order.add("CFG"); cfgSync.add(p); }
        @Override public void sendPing(int id) { order.add("PING:" + id); }
        @Override public void disconnect(String reason) { order.add("DISC"); disconnected = reason; }
    }

    private static void testPackSyncTaskStateMachine(Path dir) throws Exception {
        Files.createDirectories(dir);
        var emptyOffer = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, dir, "Empty", List.of(), new byte[0], 0L, 0L, null, null);
        Path modClot = writeClot(dir.resolve("alpha.clot"), 0xAA11L,
            List.of(new ModSpec("alpha", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        var moddedOffer = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, dir, "Modded", List.of(modClot), new byte[] { 7 }, 0xAA11L, 0xBB22L, null, null);

        // prependTask keeps MarrowPackSyncTask strictly first.
        Queue<ConfigurationTask> q = new ArrayDeque<>();
        ConfigurationTask dummy = new ConfigurationTask() {
            @Override public void start(java.util.function.Consumer<Packet<?>> s) {}
            @Override public Type type() { return new Type("minecraft:synchronize_registries"); }
        };
        q.add(dummy);
        var firstTask = new MarrowPackSyncTask(null, 42, emptyOffer, null, null, null, null);
        Mc264PackSync.prependTask(q, firstTask);
        check(q.peek() == firstTask && q.size() == 2, "prependTask inserts before SynchronizeRegistriesTask");

        // Vanilla on empty server -> 1-RTT DONE.
        RecordingSink s1 = new RecordingSink();
        firstTask.startWithSink(s1);
        check(s1.order.equals(List.of("PACK", "MHS1", "PING:42")), "1-RTT probe order OFFER, MHS1, PING");
        firstTask.handlePong(42);
        check(firstTask.state() == MarrowPackSyncTask.State.DONE && firstTask.tick() && s1.disconnected == null,
            "vanilla joins empty server in 1 RTT");

        // Vanilla on modded server -> 1-RTT clean disconnect.
        RecordingSink s2 = new RecordingSink();
        var t2 = new MarrowPackSyncTask(null, 43, moddedOffer, null, null, null, null);
        t2.startWithSink(s2);
        t2.handlePong(999); // Wrong nonce ignored.
        check(t2.state() == MarrowPackSyncTask.State.AWAITING_HELLO, "wrong pong nonce ignored");
        t2.handlePong(43);
        check(t2.state() == MarrowPackSyncTask.State.FAILED && !t2.tick()
            && s2.disconnected != null && s2.disconnected.contains("https://marrowmc.com"),
            "vanilla rejected cleanly on modded server");

        // Legacy 0.3.6 client: mismatch -> update message; match -> DONE.
        RecordingSink s3 = new RecordingSink();
        var t3 = new MarrowPackSyncTask(null, 44, moddedOffer, null, null, null, null);
        t3.startWithSink(s3);
        t3.handleLegacyHandshake(new VersionPolicy.Handshake(
            VersionPolicy.NET_ABI_VERSION, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION, 0L));
        check(t3.state() == MarrowPackSyncTask.State.AWAITING_HELLO, "MHS1 waits for PONG or HELLO");
        t3.handlePong(44);
        check(t3.state() == MarrowPackSyncTask.State.FAILED && s3.disconnected.contains("0.3.6"),
            "legacy 0.3.6 mismatched client gets update message");

        RecordingSink s4 = new RecordingSink();
        var t4 = new MarrowPackSyncTask(null, 45, moddedOffer, null, null, null, null);
        t4.startWithSink(s4);
        t4.handleLegacyHandshake(new VersionPolicy.Handshake(
            VersionPolicy.NET_ABI_VERSION, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION, 0xAA11L));
        t4.handlePong(45);
        check(t4.state() == MarrowPackSyncTask.State.DONE && t4.tick(), "legacy 0.3.6 matching pack allowed");

        // Full MPS1 happy path: READY before HELLO ignored, HELLO -> PROGRESS resets idle -> READY sends CFG SNAPSHOT.
        byte[] snap = PackSyncCodec.encodeMcs1(
            PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT, PackSyncCodec.MCS1_CFG_FLAG_FIRE_RELOAD, 1,
            List.of(new PackSyncCodec.Mcs1Entry("alpha.rate", "2")), List.of());
        AtomicInteger finished = new AtomicInteger();
        RecordingSink s5 = new RecordingSink();
        var t5 = new MarrowPackSyncTask(
            null, 50, moddedOffer, () -> snap, null, finished::incrementAndGet, null,
            5, 4, 10, new Mc264DataClotTransfer.ServerLimiter());
        t5.startWithSink(s5);
        t5.handleMessage(new PackSyncCodec.Ready(50, 0xAA11L, moddedOffer.canonicalContentHash(), 0xBB22L));
        check(t5.state() == MarrowPackSyncTask.State.AWAITING_HELLO, "READY before HELLO ignored");
        t5.handleLegacyHandshake(new VersionPolicy.Handshake(1, HostAbi.MC_26_4_1, 4, 0L));
        t5.handleMessage(new PackSyncCodec.Hello(
            50, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION,
            PackSyncCodec.HELLO_FLAG_SUPPORTS_DATA_ONLY, "windows-x86_64"));
        check(t5.state() == MarrowPackSyncTask.State.AWAITING_SYNC, "HELLO transitions to AWAITING_SYNC");
        t5.handlePong(50);
        check(t5.state() == MarrowPackSyncTask.State.AWAITING_SYNC, "PONG ignored after HELLO");
        for (int i = 0; i < 3; i++) {
            check(!t5.tick(), "not done yet");
        }
        t5.handleMessage(new PackSyncCodec.Progress(50, PackSyncCodec.PHASE_DOWNLOADING, 50));
        for (int i = 0; i < 3; i++) {
            check(!t5.tick(), "PROGRESS refreshed idle timeout past 4 ticks");
        }
        t5.handleMessage(new PackSyncCodec.Ready(50, 0xAA11L, moddedOffer.canonicalContentHash(), 0xBB22L));
        check(t5.state() == MarrowPackSyncTask.State.DONE && s5.cfgSync.size() == 1 && t5.tick() && finished.get() == 1,
            "READY sends MCS1 SNAPSHOT and finishes once");

        // Hard cap triggers even with continuous PROGRESS heartbeats.
        RecordingSink s6 = new RecordingSink();
        var t6 = new MarrowPackSyncTask(
            null, 51, moddedOffer, null, null, null, null,
            5, 4, 8, new Mc264DataClotTransfer.ServerLimiter());
        t6.startWithSink(s6);
        t6.handleMessage(new PackSyncCodec.Hello(51, HostAbi.MC_26_4_1, 4, 1, "linux-x86_64"));
        for (int i = 0; i < 10; i++) {
            t6.handleMessage(new PackSyncCodec.Progress(51, PackSyncCodec.PHASE_DOWNLOADING, i));
            t6.tick();
        }
        check(t6.state() == MarrowPackSyncTask.State.FAILED && s6.disconnected.contains("maximum"),
            "hard cap stops infinite PROGRESS heartbeat");

        // READY with mismatched registryIdDigest disconnects.
        RecordingSink s7 = new RecordingSink();
        var t7 = new MarrowPackSyncTask(null, 52, moddedOffer, null, null, null, null);
        t7.startWithSink(s7);
        t7.handleMessage(new PackSyncCodec.Hello(52, HostAbi.MC_26_4_1, 4, 1, "macos-arm64"));
        t7.handleMessage(new PackSyncCodec.Ready(52, 0xAA11L, moddedOffer.canonicalContentHash(), 0xDEADL));
        check(t7.state() == MarrowPackSyncTask.State.FAILED && s7.disconnected.contains("Registry ID digest"),
            "READY registryIdDigest mismatch rejected");

        // DECLINE sanitizes control chars and section sign; Netty backpressure cap works.
        RecordingSink s8 = new RecordingSink();
        var t8 = new MarrowPackSyncTask(null, 53, moddedOffer, null, null, null, null);
        t8.startWithSink(s8);
        for (int i = 0; i < MarrowPackSyncTask.MAX_QUEUED_NETTY_DATA_REQS; i++) {
            check(t8.tryReserveNettySlot(true), "reserve data slot " + i);
        }
        check(!t8.tryReserveNettySlot(true), "data slot cap enforced");
        t8.releaseNettySlot(true);
        check(t8.tryReserveNettySlot(true), "released data slot reusable");
        t8.handleMessage(new PackSyncCodec.Decline(53, PackSyncCodec.DECLINE_POLICY_REJECT, "bad\n\u00A74cap"));
        check(t8.state() == MarrowPackSyncTask.State.FAILED
            && !s8.disconnected.contains("\n") && !s8.disconnected.contains("\u00A7"),
            "DECLINE reason sanitized");

        // Split-.clot client joining fused-.clot server: PLAY-phase MHS1 matches READY-reported requiredPackHash.
        HostCoreRuntime hsRt = new HostCoreRuntime(
            NativeBackend.create(), dir, HostAbi.MC_26_4_1, true, false, true);
        try {
            Mc264PackSync coord = new Mc264PackSync(hsRt);
            Object connKey = new Object();
            long fusedServerHash = 0xAA11L;
            long splitClientHash = 0x5566L;
            RecordingSink s9 = new RecordingSink();
            var t9 = new MarrowPackSyncTask(
                null, 60, moddedOffer, null,
                rh -> coord.recordReadyPackHash(connKey, rh),
                null, null, null, new Mc264DataClotTransfer.GlobalBudget());
            t9.startWithSink(s9);
            t9.handleMessage(new PackSyncCodec.Hello(60, HostAbi.MC_26_4_1, 4, 1, "windows-x86_64"));
            t9.handleMessage(new PackSyncCodec.Ready(60, splitClientHash, moddedOffer.canonicalContentHash(), 0xBB22L));
            check(t9.state() == MarrowPackSyncTask.State.DONE, "split-clot READY accepted on matching canonical hash");
            var okPlay = coord.verifyPlayHandshakeForConnection(
                connKey, HostAbi.MC_26_4_1, fusedServerHash,
                new VersionPolicy.Handshake(VersionPolicy.NET_ABI_VERSION, HostAbi.MC_26_4_1, 4, splitClientHash));
            check(okPlay.ok(), "PLAY MHS1 accepts READY-reported split-clot requiredPackHash");
            // Entry was consumed on join completion; a second call falls back to server hash.
            var afterConsume = coord.verifyPlayHandshakeForConnection(
                connKey, HostAbi.MC_26_4_1, fusedServerHash,
                new VersionPolicy.Handshake(VersionPolicy.NET_ABI_VERSION, HostAbi.MC_26_4_1, 4, splitClientHash));
            check(!afterConsume.ok(), "READY pack hash cleared after PLAY MHS1 verification");

            // Still rejects mismatched mcCode, netAbi, or non-matching requiredPackHash (including 0L).
            coord.recordReadyPackHash(connKey, splitClientHash);
            check(!coord.verifyPlayHandshakeForConnection(
                connKey, HostAbi.MC_26_4_1, fusedServerHash,
                new VersionPolicy.Handshake(99, HostAbi.MC_26_4_1, 4, splitClientHash)).ok(),
                "PLAY MHS1 still rejects wrong netAbi");
            coord.recordReadyPackHash(connKey, splitClientHash);
            check(!coord.verifyPlayHandshakeForConnection(
                connKey, HostAbi.MC_26_4_1, fusedServerHash,
                new VersionPolicy.Handshake(1, HostAbi.MC_26_1_2, 4, splitClientHash)).ok(),
                "PLAY MHS1 still rejects wrong mcCode");
            coord.recordReadyPackHash(connKey, 0L);
            check(!coord.verifyPlayHandshakeForConnection(
                connKey, HostAbi.MC_26_4_1, fusedServerHash,
                new VersionPolicy.Handshake(1, HostAbi.MC_26_4_1, 4, 0x1234L)).ok(),
                "PLAY MHS1 strictly matches READY hash even when 0L");
            coord.recordReadyPackHash(connKey, splitClientHash);
            coord.onServerStop();
            check(!coord.verifyPlayHandshakeForConnection(
                connKey, HostAbi.MC_26_4_1, fusedServerHash,
                new VersionPolicy.Handshake(1, HostAbi.MC_26_4_1, 4, splitClientHash)).ok(),
                "onServerStop clears recorded READY pack hashes");
        } finally {
            hsRt.shutdown();
        }

        // Client S2C queue bounds and connecting-screen helper.
        AtomicInteger qf = new AtomicInteger();
        AtomicInteger qb = new AtomicInteger();
        check(Mc264PackSyncClient.tryReserveFramesAndBytes(qf, qb, 2, 100, 60), "S2C reserve 1");
        check(!Mc264PackSyncClient.tryReserveFramesAndBytes(qf, qb, 2, 100, 50), "S2C byte cap blocks reserve 2");
        check(qf.get() == 1 && qb.get() == 60, "failed byte reserve rolls back frame count");
        check(Mc264PackSyncClient.tryReserveFramesAndBytes(qf, qb, 2, 100, 40), "S2C reserve 2 fits");
        check(!Mc264PackSyncClient.tryReserveFramesAndBytes(qf, qb, 2, 100, 0), "S2C frame cap enforced");
        Mc264PackSyncClient.releaseFramesAndBytes(qf, qb, 60);
        Mc264PackSyncClient.releaseFramesAndBytes(qf, qb, 40);
        check(qf.get() == 0 && qb.get() == 0, "S2C queue released cleanly");
        check(Mc264PackSyncClient.isActiveConnectingScreen(null, true), "null screen with overlay stays connecting");
        check(!Mc264PackSyncClient.isActiveConnectingScreen(null, false), "null screen without overlay aborts transfer");
    }

    // -------------------------------------------------------------------------
    // 7. MarrowServerConfigSync
    // -------------------------------------------------------------------------

    private static void testServerConfigSync(Path dir) throws Exception {
        Path cfgDir = dir.resolve("config");
        Files.createDirectories(cfgDir);
        Files.writeString(cfgDir.resolve("enderio.bcfg"), """
            # Comment
            rate = 10 # inline
            color = #FF00AA
            label = "hello\\nworld"
            api_key = "super-secret"
            __ephemeral = 1
            [machine]
            speed = 2
            password = "nope"
            """, StandardCharsets.UTF_8);
        Files.writeString(cfgDir.resolve("jei.bcfg"), """
            search = "diamond"
            columns = 9
            """, StandardCharsets.UTF_8);
        Files.writeString(cfgDir.resolve("bloodstream.bcfg"), "exposure = 99\n", StandardCharsets.UTF_8);
        Files.writeString(cfgDir.resolve("marrow.bcfg"), "dev = 1\n", StandardCharsets.UTF_8);
        Files.writeString(cfgDir.resolve("unmounted.bcfg"), "foo = bar\n", StandardCharsets.UTF_8);

        Set<String> srvMods = Set.of("enderio", "jei", "bloodstream", "marrow", "clot_path_1");
        MarrowServerConfigSync sync = new MarrowServerConfigSync();
        byte[] snapRaw = sync.buildSnapshotFrame(dir, srvMods, true);
        var snap = PackSyncCodec.decodeMcs1(snapRaw);
        check(snap.msgType() == PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT && snap.fireReload() && snap.gen() == 1,
            "snapshot header");
        Map<String, String> cur = sync.currentSnapshot();
        check("10".equals(cur.get("enderio.rate")), "inline comment stripped");
        check("#FF00AA".equals(cur.get("enderio.color")), "hex color preserved");
        check("hello\nworld".equals(cur.get("enderio.label")), "quoted escape decoded");
        check("2".equals(cur.get("enderio.machine.speed")), "section flattened");
        check("9".equals(cur.get("jei.columns")), "jei.columns allowed");
        check(!cur.containsKey("enderio.api_key") && !cur.containsKey("enderio.machine.password"),
            "secrets excluded by default");
        check(!cur.containsKey("enderio.__ephemeral") && !cur.containsKey("jei.search"),
            "ephemeral keys excluded");
        check(!cur.containsKey("bloodstream.exposure") && !cur.containsKey("marrow.dev")
            && !cur.containsKey("unmounted.foo"),
            "denied and unmounted mod IDs excluded");

        // Unchanged reload emits 0 delta frames.
        var r0 = sync.reload(dir, srvMods);
        check(r0.deltaFrames().isEmpty() && r0.generation() == 1, "unchanged reload emits no delta");

        // Add explicit allowlist: only enderio.rate and jei.* (excluding jei.columns -> 0 jei keys).
        Files.writeString(cfgDir.resolve(MarrowServerConfigSync.ALLOWLIST_FILE_NAME), """
            enderio.rate = true
            enderio.bogus = maybe
            bloodstream.exposure = true
            [jei]
            * = true
            columns = false
            """, StandardCharsets.UTF_8);
        Files.writeString(cfgDir.resolve("enderio.bcfg"), "rate = 25\ncolor = #000000\n", StandardCharsets.UTF_8);
        var r1 = sync.reload(dir, srvMods);
        check(r1.generation() == 2 && r1.setCount() == 1 && r1.unsetCount() == 4 && r1.deltaFrames().size() == 1,
            "allowlist reload produces exact delta (1 set, 4 unsets)");
        var d1 = PackSyncCodec.decodeMcs1(r1.deltaFrames().get(0));
        check(d1.msgType() == PackSyncCodec.MCS1_CFG_MSG_DELTA && d1.fireReload(), "delta has FIRE_RELOAD");
        check(sync.currentSnapshot().equals(Map.of("enderio.rate", "25")), "only allowlisted key remains");

        // Tightened secret filter (camelCase, hyphen/underscore/dot normalization, path/dir suffixes).
        for (String sec : List.of(
            "api-key", "api_key", "apiKey", "private-key", "privatekey", "privkey",
            "botToken", "apiToken", "accessToken", "authToken", "refreshToken", "sessionToken",
            "passphrase", "pwd", "db_pass", "dbPass", "signing_key", "encryption_key",
            "master_key", "hmac_key", "license_key", "keystore", "dsn", "jdbc",
            "database_url", "db_url", "connection_string", "oauth", "tls.pem", "salt",
            "seed", "worldSeed", "log_path", "data_dir", "cachePath", "backupDir", "export-path"
        )) {
            check(MarrowServerConfigSync.isSecretSubkey(sec), "secret filter blocks: " + sec);
        }
        for (String ok : List.of("rate", "direction", "direct_mode", "empathy", "seeder", "columns", "machine.speed")) {
            check(!MarrowServerConfigSync.isSecretSubkey(ok), "secret filter allows: " + ok);
        }

        // Fail-closed allowlist parser: invalid enabled boolean & invalid [section] header.
        var badEnabled = MarrowServerConfigSync.parseAllowlist("enabled = flase\nenderio.rate = true\n");
        check(!badEnabled.enabled() && !badEnabled.allows("enderio", "rate"),
            "invalid enabled=flase fails closed");
        var badSec = MarrowServerConfigSync.parseAllowlist(
            "[enderio]\nrate = true\n[bad section\nspeed = true\n[jei]\ncolumns = true\n");
        check(badSec.allows("enderio", "rate"), "key before invalid section allowed");
        check(!badSec.allows("enderio", "speed"), "key after invalid section ignored (not attached to prior section)");
        check(badSec.allows("jei", "columns"), "key after next valid section allowed");

        // Oversized delta (> 256 KiB) splits into <= 256 KiB frames with FIRE_RELOAD only on the last.
        String bigVal = "x".repeat(16_000);
        List<PackSyncCodec.Mcs1Entry> bigSets = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            bigSets.add(new PackSyncCodec.Mcs1Entry("enderio.k" + i, bigVal));
        }
        List<byte[]> frames = MarrowServerConfigSync.encodeDeltaFrames(3, bigSets, List.of("enderio.old"));
        check(frames.size() >= 2, "320 KB delta splits across multiple frames");
        for (int i = 0; i < frames.size(); i++) {
            check(frames.get(i).length <= PackSyncCodec.MCS1_CFG_MAX_DELTA_BYTES, "delta frame <= 256 KiB");
            var df = PackSyncCodec.decodeMcs1(frames.get(i));
            check(df.fireReload() == (i == frames.size() - 1), "FIRE_RELOAD only on final delta frame");
            if (i == 0) {
                check(df.unsets().equals(List.of("enderio.old")), "unsets emitted in first delta frame");
            }
        }

        // MCFG v1 decoding + server-side exclusion of client_config keys (even if allowlisted).
        String longKey = "k".repeat(300);
        byte[] mcfgOk = encodeMcfg(List.of(
            Map.entry("earshot", List.of("volume", "reduce_flashes", longKey)),
            Map.entry("other", List.of("spoofed"))
        ));
        Set<String> decoded = MarrowServerConfigSync.decodeMcfgScopedKeys(mcfgOk, Set.of("earshot"));
        check(decoded.equals(Set.of("earshot.volume", "earshot.reduce_flashes", "earshot." + longKey)),
            "decodeMcfgScopedKeys binds to allowedModIds and accepts >256B valid keys: " + decoded);
        byte[] mcfgBadMagic = mcfgOk.clone();
        mcfgBadMagic[0] = 'X';
        check(MarrowServerConfigSync.decodeMcfgScopedKeys(mcfgBadMagic, Set.of("earshot")).isEmpty(),
            "decodeMcfgScopedKeys rejects bad magic");
        byte[] mcfgTrailing = java.util.Arrays.copyOf(mcfgOk, mcfgOk.length + 1);
        check(MarrowServerConfigSync.decodeMcfgScopedKeys(mcfgTrailing, Set.of("earshot")).isEmpty(),
            "decodeMcfgScopedKeys rejects trailing byte");
        byte[] mcfgDup = encodeMcfg(List.of(Map.entry("earshot", List.of("volume", "volume"))));
        check(MarrowServerConfigSync.decodeMcfgScopedKeys(mcfgDup, Set.of("earshot")).isEmpty(),
            "decodeMcfgScopedKeys rejects duplicate key");
        byte[] mcfgEphem = encodeMcfg(List.of(Map.entry("jei", List.of("search"))));
        check(MarrowServerConfigSync.decodeMcfgScopedKeys(mcfgEphem, Set.of("jei")).isEmpty(),
            "decodeMcfgScopedKeys rejects shared ephemeral jei.search");

        Path mcfgClot = writeClotWithMcfg(dir.resolve("earshot-mcfg.clot"), 0x11L,
            List.of(new ModSpec("earshot", "0.0.2", Mc264PackSync.SIDE_BOTH, 1L, 0L)), mcfgOk);
        Set<String> collected = Mc264PackSync.collectClientConfigKeys(List.of(mcfgClot));
        check(collected.contains("earshot.volume") && !collected.contains("other.spoofed"),
            "collectClientConfigKeys binds MCFG to each .clot's own SECT_MOD_TABLE");

        Path lanDir = dir.resolve("lan");
        Path lanCfg = lanDir.resolve("config");
        Files.createDirectories(lanCfg);
        Files.writeString(lanCfg.resolve("earshot.bcfg"), "volume = 25\nreduce_flashes = false\nmax_range = 48\n");
        // Default mode (no marrow-server-sync.bcfg, e.g. admin copied a client config/ folder).
        MarrowServerConfigSync defaultSync = new MarrowServerConfigSync();
        var defaultSnap = PackSyncCodec.decodeMcs1(
            defaultSync.buildSnapshotFrame(lanDir, Set.of("earshot"), collected, true));
        check(defaultSnap.sets().size() == 1
            && "earshot.max_range".equals(defaultSnap.sets().get(0).key())
            && "48".equals(defaultSnap.sets().get(0).value()),
            "default server MCS1 snapshot (no allowlist) omits copied client_config keys");
        // Also filters cached lastSnapshot if excludedClientKeys is supplied on a later call.
        MarrowServerConfigSync cachedSync = new MarrowServerConfigSync();
        cachedSync.buildSnapshotFrame(lanDir, Set.of("earshot"), Set.of(), false);
        var cachedFiltered = PackSyncCodec.decodeMcs1(
            cachedSync.buildSnapshotFrame(lanDir, Set.of("earshot"), collected, false));
        check(cachedFiltered.sets().size() == 1
            && "earshot.max_range".equals(cachedFiltered.sets().get(0).key()),
            "cached server MCS1 snapshot still omits newly excluded client_config keys");
        // Explicit allowlist still cannot force client_config keys onto the wire.
        Files.writeString(lanCfg.resolve(MarrowServerConfigSync.ALLOWLIST_FILE_NAME),
            "earshot.volume = true\nearshot.reduce_flashes = true\nearshot.max_range = true\n");
        MarrowServerConfigSync lanSync = new MarrowServerConfigSync();
        var lanSnap = PackSyncCodec.decodeMcs1(
            lanSync.buildSnapshotFrame(lanDir, Set.of("earshot"), collected, true));
        check(lanSnap.sets().size() == 1
            && "earshot.max_range".equals(lanSnap.sets().get(0).key())
            && "48".equals(lanSnap.sets().get(0).value()),
            "server MCS1 snapshot omits client_config keys even when explicitly allowlisted");
        Files.writeString(lanCfg.resolve("earshot.bcfg"), "volume = 90\nmax_range = 64\n");
        var lanReload = lanSync.reload(lanDir, Set.of("earshot"), collected);
        check(lanReload.setCount() == 1 && lanSync.currentSnapshot().equals(Map.of("earshot.max_range", "64")),
            "server MCS1 reload omits client_config keys");
    }

    // -------------------------------------------------------------------------
    // 8. HostCoreRuntime.syncMountedClotsAfterPackSwap
    // -------------------------------------------------------------------------

    private static void testHostCoreRuntimeSwapSync(Path dir) throws Exception {
        Files.createDirectories(dir);
        Path base = writeClot(dir.resolve("base.clot"), 0x100L,
            List.of(new ModSpec("base", "1.0.0", Mc264PackSync.SIDE_CLIENT, 1L, 0L)),
            0, false, false, null);
        Path remoteNoMcnt = writeClot(dir.resolve("remote.clot"), 0x200L,
            List.of(new ModSpec("remote", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
            0, false, false, null);
        Path remoteWithMcnt = writeClot(dir.resolve("remote-mcnt.clot"), 0x300L,
            List.of(new ModSpec("rmcnt", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
            0, false, false, new byte[] { 'M', 'C', 'N', 'T', 1, 0, 0, 0 });

        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), dir, HostAbi.MC_26_4_1, true, false, false);
        try {
            rt.mountClots(List.of(base));
            check(rt.localBaselineClots().equals(List.of(base.toAbsolutePath())), "baseline recorded");
            check(rt.requiredPackHash() == 0x100L, "baseline reqHash");

            // Swap to remote (no MCNT) preserves localBaselineClots and updates requiredPackHash.
            rt.getVirtualPack().clear();
            byte[] merged = rt.syncMountedClotsAfterPackSwap(List.of(remoteNoMcnt));
            check(merged.length == 0, "empty merged MCNT when no slot has SECT_CONTENT_DEFS");
            check(rt.requiredPackHash() == 0x200L, "swapped reqHash updated");
            check(rt.mountedClotPaths().equals(List.of(remoteNoMcnt.toAbsolutePath().normalize())),
                "mountedClotPaths updated");
            check(rt.localBaselineClots().equals(List.of(base.toAbsolutePath())),
                "localBaselineClots preserved across swap");

            // Pre-teardown clear + remountVirtualPackViews keeps mountedClotPaths and reqHash.
            rt.getVirtualPack().clear();
            rt.remountVirtualPackViews();
            check(rt.requiredPackHash() == 0x200L, "remountVirtualPackViews preserves reqHash");

            // Valid MTAG-only slots (empty and non-empty) swap cleanly without native MCNT merge.
            Path remoteEmptyMtag = writeClot(dir.resolve("remote-empty-mtag.clot"), 0L,
                List.of(new ModSpec("optic", "0.1.0", Mc264PackSync.SIDE_CLIENT, 1L, 0L)),
                0, false, false, buildEmptyMtagV1());
            Path remoteOneTagMtag = writeClot(dir.resolve("remote-one-tag.clot"), 0x250L,
                List.of(new ModSpec("tagonly", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
                0, false, false, buildOneItemTagMtagV1(null));
            byte[] mergedMtag = rt.syncMountedClotsAfterPackSwap(List.of(remoteEmptyMtag, remoteOneTagMtag));
            check(mergedMtag.length == 0, "empty merged MCNT when slots hold only valid MTAG v1");
            check(rt.requiredPackHash() == 0x250L, "swapped reqHash updated for MTAG-only pack");

            // Corrupt MTAG in slot 10 still fails closed when native QUERY_CLOT_SECTION is unavailable.
            byte[] badMtag = buildEmptyMtagV1();
            badMtag[4] = 9;
            Path remoteBadMtag = writeClot(dir.resolve("remote-bad-mtag.clot"), 0x260L,
                List.of(new ModSpec("badtag", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
                0, false, false, badMtag);
            checkThrows(IllegalStateException.class,
                () -> rt.syncMountedClotsAfterPackSwap(List.of(remoteBadMtag)),
                "syncMountedClotsAfterPackSwap fails closed on corrupt MTAG");

            // Fail closed when a slot has SECT_CONTENT_DEFS and native QUERY_CLOT_SECTION is unavailable.
            checkThrows(IllegalStateException.class,
                () -> rt.syncMountedClotsAfterPackSwap(List.of(remoteWithMcnt)),
                "syncMountedClotsAfterPackSwap fails closed without native merged MCNT");
            check(rt.mountedClotPaths().isEmpty() && rt.requiredPackHash() == 0L,
                "failed syncMountedClotsAfterPackSwap clears Java slot state");
            check(rt.countMappedNativeClotSlots() == 0, "countMappedNativeClotSlots returns 0 when unbound");
        } finally {
            rt.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // 8b. Same-pack 0 ms skip remote config scope (marrow.ctl.cfg.set_remote_scope)
    // -------------------------------------------------------------------------

    private static void testSamePackRemoteScope(Path dir) throws Exception {
        Files.createDirectories(dir);
        Path fused = writeClot(dir.resolve("fused.clot"), 0x55L,
            List.of(
                new ModSpec("alpha", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L),
                new ModSpec("alpha_sub", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L),
                new ModSpec("srvonly", "1.0.0", Mc264PackSync.SIDE_SERVER, 1L, 0L),
                new ModSpec("clionly", "1.0.0", Mc264PackSync.SIDE_CLIENT, 1L, 0L),
                new ModSpec("bloodstream", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)
            ), VersionPolicy.FOURCC_BWIN, false, false, null);
        Path regMod = writeClot(dir.resolve("beta.clot"), 0x66L,
            List.of(new ModSpec("beta", "2.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        Path unadv = writeClot(dir.resolve("gamma.clot"), 0x77L,
            List.of(new ModSpec("gamma", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        Path decor = writeClot(dir.resolve("decor.clot"), 0L,
            List.of(new ModSpec("decor", "1.0.0", Mc264PackSync.SIDE_BOTH, 0L, 0L)),
            0, false, false, null);
        String decorB3 = Mc264PackSync.computeFileBlake3Hex(decor, Mc264DataClotTransfer.MAX_ENTRY_BYTES);
        long decorSz = Files.size(decor);

        // Unlisted fused .clot + registry mod + data_only entry; local also has unadvertised gamma.
        String mfJson = "{\"schema\":1,\"entries\":["
            + "{\"kind\":\"unlisted_binary\",\"id\":\"alpha\",\"version\":\"1.0.0\",\"required_pack_hash\":\"0000000000000055\"},"
            + "{\"kind\":\"registry\",\"id\":\"beta\",\"version\":\"2.0.0\"},"
            + "{\"kind\":\"data_only\",\"id\":\"decor\",\"version\":\"1.0.0\",\"blake3\":\"" + decorB3 + "\",\"size\":" + decorSz + "}"
            + "]}";
        PackSyncCodec.OfferManifest mf = PackSyncCodec.parseManifestJson(mfJson);
        List<Path> mounted = List.of(fused, regMod, unadv, decor);
        List<String> ids = Mc264PackSyncClient.collectSamePackServerModIds(mf, mounted);
        check(ids.equals(List.of("alpha", "alpha_sub", "beta")),
            "same-pack server_mod_ids keeps only advertised SIDE_BOTH non-data_only non-denied mods: " + ids);

        // Override manifest listing only registry alpha excludes alpha_sub and beta.
        PackSyncCodec.OfferManifest subMf = PackSyncCodec.parseManifestJson(
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"alpha\",\"version\":\"1.0.0\"}]}");
        check(Mc264PackSyncClient.collectSamePackServerModIds(subMf, mounted).equals(List.of("alpha")),
            "same-pack registry subset excludes unadvertised sub-mods");

        // Empty and data_only-only manifests yield empty server_mod_ids.
        PackSyncCodec.OfferManifest emptyMf = PackSyncCodec.parseManifestJson("{\"schema\":1,\"entries\":[]}");
        check(Mc264PackSyncClient.collectSamePackServerModIds(emptyMf, mounted).isEmpty(),
            "empty manifest yields empty server_mod_ids");
        PackSyncCodec.OfferManifest dataOnlyMf = PackSyncCodec.parseManifestJson(
            "{\"schema\":1,\"entries\":[{\"kind\":\"data_only\",\"id\":\"decor\",\"version\":\"1.0.0\",\"blake3\":\""
                + decorB3 + "\",\"size\":" + decorSz + "}]}");
        check(Mc264PackSyncClient.collectSamePackServerModIds(dataOnlyMf, mounted).isEmpty(),
            "data_only-only manifest yields empty server_mod_ids");

        // applySamePackRemoteScope creates .marrow/servers/<key>/config and emits exact JSON.
        Path cfgDir = dir.resolve(".marrow").resolve("servers").resolve("srv-a").resolve("config");
        AtomicReference<String> gotKey = new AtomicReference<>();
        AtomicReference<String> gotVal = new AtomicReference<>();
        int rc = Mc264PackSyncClient.applySamePackRemoteScope(cfgDir, mf, mounted, (k, v) -> {
            gotKey.set(k);
            gotVal.set(v);
            return 0;
        });
        check(rc == 0 && Files.isDirectory(cfgDir), "applySamePackRemoteScope creates config dir and returns 0");
        check("marrow.ctl.cfg.set_remote_scope".equals(gotKey.get()), "uses marrow.ctl.cfg.set_remote_scope");
        JsonObject parsed = JsonParser.parseString(gotVal.get()).getAsJsonObject();
        check(parsed.size() == 3, "same-pack remote scope JSON has 3 fields (with local_mod_ids)");
        check(cfgDir.toAbsolutePath().normalize().toString().equals(parsed.get("remote_cfg_dir").getAsString()),
            "remote_cfg_dir matches normalized absolute path");
        JsonArray arr = parsed.getAsJsonArray("server_mod_ids");
        check(arr.size() == 3 && "alpha".equals(arr.get(0).getAsString())
            && "alpha_sub".equals(arr.get(1).getAsString()) && "beta".equals(arr.get(2).getAsString()),
            "server_mod_ids JSON array matches");
        JsonArray larr = parsed.getAsJsonArray("local_mod_ids");
        check(larr != null && larr.equals(arr),
            "same-pack local_mod_ids matches locally mounted server_mod_ids");
        JsonObject noLocal = JsonParser.parseString(
            Mc264PackSyncClient.buildRemoteScopeJson(cfgDir, List.of("alpha"))).getAsJsonObject();
        check(noLocal.size() == 2 && !noLocal.has("local_mod_ids"),
            "2-arg buildRemoteScopeJson omits local_mod_ids (fail-closed)");

        // Propagates negative native rc and rejects null remoteCfgDir.
        check(Mc264PackSyncClient.applySamePackRemoteScope(cfgDir, emptyMf, List.of(), (k, v) -> -3) == -3,
            "applySamePackRemoteScope propagates negative rc");
        checkThrows(IllegalArgumentException.class,
            () -> Mc264PackSyncClient.buildRemoteScopeJson(null, List.of()),
            "buildRemoteScopeJson rejects null path");

        // Bytecode check: completeSamePackSkip invokes applySamePackRemoteScope strictly before encodeReady.
        try (java.io.InputStream in = Mc264PackSyncTest.class.getClassLoader()
            .getResourceAsStream("com/marrow/mc264/Mc264PackSyncClient.class")) {
            check(in != null, "Mc264PackSyncClient.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            int scopeIdx = -1;
            int readyIdx = -1;
            for (java.lang.classfile.ClassElement ce : cm) {
                if (ce instanceof java.lang.classfile.MethodModel mm
                    && "completeSamePackSkip".equals(mm.methodName().stringValue())) {
                    int idx = 0;
                    for (java.lang.classfile.CodeElement el : mm.code().orElseThrow()) {
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            String name = inv.name().stringValue();
                            if ("applySamePackRemoteScope".equals(name) && scopeIdx < 0) {
                                scopeIdx = idx;
                            } else if ("encodeReady".equals(name) && readyIdx < 0) {
                                readyIdx = idx;
                            }
                        }
                        idx++;
                    }
                }
            }
            check(scopeIdx >= 0 && readyIdx > scopeIdx,
                "completeSamePackSkip calls applySamePackRemoteScope before encodeReady (scope="
                    + scopeIdx + ", ready=" + readyIdx + ")");
            boolean declineClears = false;
            boolean discClears = false;
            for (java.lang.classfile.ClassElement ce : cm) {
                if (ce instanceof java.lang.classfile.MethodModel mm) {
                    String mn = mm.methodName().stringValue();
                    if ("declineAndDisconnect".equals(mn) || "handleDisconnectedSession".equals(mn)) {
                        for (java.lang.classfile.CodeElement el : mm.code().orElseThrow()) {
                            if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                && "clearSamePackRemoteConfig".equals(inv.name().stringValue())) {
                                if ("declineAndDisconnect".equals(mn)) {
                                    declineClears = true;
                                } else {
                                    discClears = true;
                                }
                            }
                        }
                    }
                }
            }
            check(declineClears && discClears,
                "declineAndDisconnect and handleDisconnectedSession clear same-pack remote config");

            // Bytecode check: restoreBaselineNowOrDefer guards both swap/fullRebuild and
            // reloadResourcePacks with Minecraft.isRunning() so quitting never reloads packs.
            int firstIsRunning = -1;
            int lastIsRunning = -1;
            int firstSetControl = -1;
            int fullRebuildIdx = -1;
            int reloadIdx = -1;
            int publishAfterFirstGuard = -1;
            for (java.lang.classfile.ClassElement ce : cm) {
                if (ce instanceof java.lang.classfile.MethodModel mm
                    && "restoreBaselineNowOrDefer".equals(mm.methodName().stringValue())) {
                    int idx = 0;
                    for (java.lang.classfile.CodeElement el : mm.code().orElseThrow()) {
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            String name = inv.name().stringValue();
                            if ("isRunning".equals(name)) {
                                if (firstIsRunning < 0) {
                                    firstIsRunning = idx;
                                }
                                lastIsRunning = idx;
                            } else if ("publishSessionState".equals(name)
                                && firstIsRunning >= 0 && firstSetControl < 0 && publishAfterFirstGuard < 0) {
                                publishAfterFirstGuard = idx;
                            } else if ("setControl".equals(name) && firstSetControl < 0) {
                                firstSetControl = idx;
                            } else if ("fullRebuild".equals(name) && fullRebuildIdx < 0) {
                                fullRebuildIdx = idx;
                            } else if ("reloadResourcePacks".equals(name) && reloadIdx < 0) {
                                reloadIdx = idx;
                            }
                        }
                        idx++;
                    }
                }
            }
            check(firstIsRunning >= 0 && firstSetControl > firstIsRunning && fullRebuildIdx > firstIsRunning,
                "restoreBaselineNowOrDefer checks mc.isRunning() before swap_begin and fullRebuild (first="
                    + firstIsRunning + ", ctl=" + firstSetControl + ", rebuild=" + fullRebuildIdx + ")");
            check(publishAfterFirstGuard > firstIsRunning && publishAfterFirstGuard < firstSetControl,
                "restoreBaselineNowOrDefer preserves remote session state in early shutdown return");
            check(lastIsRunning > fullRebuildIdx && reloadIdx > lastIsRunning,
                "restoreBaselineNowOrDefer re-checks mc.isRunning() before reloadResourcePacks (last="
                    + lastIsRunning + ", reload=" + reloadIdx + ")");
        }
    }

    private static String syncErrJson(String mode, String err) {
        JsonObject obj = new JsonObject();
        obj.addProperty("event", "result");
        obj.addProperty("ok", false);
        obj.addProperty("mode", mode);
        JsonArray errs = new JsonArray();
        errs.add(err);
        obj.add("errors", errs);
        return obj.toString() + "\n";
    }

    private static boolean classMethodInvokes(String resourcePath, String methodName, String targetName)
        throws IOException {
        try (java.io.InputStream in = Mc264PackSyncTest.class.getClassLoader().getResourceAsStream(resourcePath)) {
            check(in != null, resourcePath + " readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            for (java.lang.classfile.ClassElement ce : cm) {
                if (ce instanceof java.lang.classfile.MethodModel mm
                    && methodName.equals(mm.methodName().stringValue())) {
                    for (java.lang.classfile.CodeElement el : mm.code().orElseThrow()) {
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && targetName.equals(inv.name().stringValue())) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // 8c. /transfer address resolution, split-vs-fused skip, disconnect pose
    // -------------------------------------------------------------------------

    private static void testTransferAddressSamePackSkipAndDisconnect(Path dir) throws Exception {
        Files.createDirectories(dir);

        // 1. /transfer address resolution prefers transferred host:port over stale ServerData.ip.
        InetSocketAddress sockB = InetSocketAddress.createUnresolved("127.0.0.1", 25662);
        String addrA = Mc264PackSyncClient.resolveRawAddress(null, "127.0.0.1:25661", sockB);
        String addrB = Mc264PackSyncClient.resolveRawAddress(" 127.0.0.1:25662 ", "127.0.0.1:25661", sockB);
        check("127.0.0.1:25661".equals(addrA), "null transferredAddr uses ServerData.ip");
        check("127.0.0.1:25662".equals(addrB), "transferredAddr overrides stale ServerData.ip and trims");
        check("127.0.0.1:25661".equals(Mc264PackSyncClient.resolveRawAddress("  ", " 127.0.0.1:25661 ", null)),
            "blank transferredAddr falls back to trimmed ServerData.ip");
        check("127.0.0.1:25662".equals(Mc264PackSyncClient.resolveRawAddress(null, "", sockB)),
            "empty ServerData.ip falls back to normalized SocketAddress");
        check("".equals(Mc264PackSyncClient.resolveRawAddress(null, null, null)),
            "all-null address inputs resolve to empty string");
        String keyA = HostCoreRuntime.remoteServerDirKey(addrA, "Server", false, false);
        String keyB = HostCoreRuntime.remoteServerDirKey(addrB, "Server", false, false);
        check(!keyA.equals(keyB) && keyA.contains("25661") && keyB.contains("25662"),
            "transferred server gets distinct remoteServerDirKey (" + keyA + " vs " + keyB + ")");

        check(classMethodInvokes("com/marrow/mc264/Mc264Adapter.class",
            "syncRemoteServerWorldDir", "resolveCurrentServerAddress"),
            "Mc264Adapter.syncRemoteServerWorldDir uses resolveCurrentServerAddress");
        check(classMethodInvokes("com/marrow/mc264/Mc264Adapter.class",
            "syncServerAddressMirror", "resolveCurrentServerAddress"),
            "Mc264Adapter.syncServerAddressMirror uses resolveCurrentServerAddress");
        check(classMethodInvokes("com/marrow/mc264/Mc264WorldIdentityClient.class",
            "onClientLogin", "resolveServerAddress"),
            "Mc264WorldIdentityClient.onClientLogin uses resolveServerAddress");
        check(classMethodInvokes("com/marrow/mc264/Mc264PackSyncClient.class",
            "resolveServerAddress", "transferredAddressFor"),
            "Mc264PackSyncClient.resolveServerAddress consults transferredAddressFor");
        check(classMethodInvokes("com/marrow/mc264/Mc264PackSyncClient.class",
            "onPlanFinished", "declineReasonCode"),
            "Mc264PackSyncClient.onPlanFinished uses declineReasonCode");
        check(classMethodInvokes("com/marrow/mc264/Mc264PackSyncClient.class",
            "onApplyFinished", "declineReasonCode"),
            "Mc264PackSyncClient.onApplyFinished uses declineReasonCode");

        // 2. canSkipSamePack accepts split-vs-fused equivalence via non-zero canonicalContentHash.
        Path splitAlpha = writeClot(dir.resolve("alpha.clot"), 0x11L,
            List.of(new ModSpec("alpha", "1.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        Path splitBeta = writeClot(dir.resolve("beta.clot"), 0x22L,
            List.of(new ModSpec("beta", "2.0.0", Mc264PackSync.SIDE_BOTH, 1L, 0L)),
            VersionPolicy.FOURCC_BWIN, false, false, null);
        Path decor = writeClot(dir.resolve("decor.clot"), 0L,
            List.of(new ModSpec("decor", "1.0.0", Mc264PackSync.SIDE_BOTH, 0L, 0L)),
            0, false, false, null);
        String decorB3 = Mc264PackSync.computeFileBlake3Hex(decor, Mc264DataClotTransfer.MAX_ENTRY_BYTES);
        long decorSz = Files.size(decor);
        List<Path> mounted = List.of(splitAlpha, splitBeta, decor);

        String regMfJson = "{\"schema\":1,\"entries\":["
            + "{\"kind\":\"registry\",\"id\":\"alpha\",\"version\":\"1.0.0\"},"
            + "{\"kind\":\"registry\",\"id\":\"beta\",\"version\":\"2.0.0\"},"
            + "{\"kind\":\"data_only\",\"id\":\"decor\",\"version\":\"1.0.0\",\"blake3\":\""
            + decorB3 + "\",\"size\":" + decorSz + "}"
            + "]}";
        PackSyncCodec.OfferManifest regMf = PackSyncCodec.parseManifestJson(regMfJson);
        long fusedReq = 0xF00DL;
        long splitReq = 0x33L;
        long canon = 0xCAFE_BABE_1234L;
        long regDig = 0x9988L;
        PackSyncCodec.Offer offer = new PackSyncCodec.Offer(
            1, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION,
            fusedReq, canon, regDig, VersionPolicy.SDK_SCHEMA_HASH, regMfJson, regMf
        );
        check(Mc264PackSyncClient.canSkipSamePack(offer, keyA, fusedReq, canon, regDig, false, false, null, mounted),
            "exact reqHash + canonHash + regDigest skips");
        check(Mc264PackSyncClient.canSkipSamePack(offer, keyA, splitReq, canon, regDig, false, false, null, mounted),
            "split-vs-fused reqHash skips when non-zero canonicalContentHash matches");
        check(!Mc264PackSyncClient.canSkipSamePack(offer, keyA, fusedReq, 0xBADL, regDig, false, false, null, mounted),
            "mismatched canonicalContentHash rejected even when reqHash matches");
        check(!Mc264PackSyncClient.canSkipSamePack(offer, keyA, fusedReq, 0L, regDig, false, false, null, mounted),
            "0L client canonicalContentHash rejected against non-zero offer");
        check(!Mc264PackSyncClient.canSkipSamePack(offer, keyA, splitReq, canon, 0xDEADL, false, false, null, mounted),
            "mismatched registryIdDigest rejected");
        check(!Mc264PackSyncClient.canSkipSamePack(offer, keyA, splitReq, canon, regDig, false, false, null, List.of()),
            "empty mounted list rejected");
        check(!Mc264PackSyncClient.canSkipSamePack(offer, keyA, splitReq, canon, regDig, false, false, null,
            List.of(splitAlpha, decor)),
            "missing advertised mod rejected");

        // Zero canonicalContentHash requires both curCanonHash == 0L and exact requiredPackHash.
        PackSyncCodec.Offer zeroCanonOffer = new PackSyncCodec.Offer(
            2, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION,
            fusedReq, 0L, regDig, VersionPolicy.SDK_SCHEMA_HASH, regMfJson, regMf
        );
        check(Mc264PackSyncClient.canSkipSamePack(zeroCanonOffer, keyA, fusedReq, 0L, regDig, false, false, null, mounted),
            "zero canonicalContentHash skips when reqHash matches");
        check(!Mc264PackSyncClient.canSkipSamePack(zeroCanonOffer, keyA, splitReq, 0L, regDig, false, false, null, mounted),
            "zero canonicalContentHash rejects differing reqHash");
        check(!Mc264PackSyncClient.canSkipSamePack(zeroCanonOffer, keyA, 0L, 0L, regDig, false, false, null, mounted),
            "zero canonicalContentHash rejects 0L vs non-zero reqHash");
        check(!Mc264PackSyncClient.canSkipSamePack(zeroCanonOffer, keyA, fusedReq, canon, regDig, false, false, null, mounted),
            "zero offer canonicalContentHash rejects non-zero client canonicalContentHash");

        // Wrong mod version, wrong data_only BLAKE3, and wrong unlisted_binary required_pack_hash fail closed.
        String badVerJson = regMfJson.replace("\"2.0.0\"", "\"2.0.1\"");
        PackSyncCodec.Offer badVer = new PackSyncCodec.Offer(
            3, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION,
            fusedReq, canon, regDig, VersionPolicy.SDK_SCHEMA_HASH, badVerJson, PackSyncCodec.parseManifestJson(badVerJson)
        );
        check(!Mc264PackSyncClient.canSkipSamePack(badVer, keyA, splitReq, canon, regDig, false, false, null, mounted),
            "mod version mismatch rejected");
        String badB3 = (decorB3.startsWith("0") ? "1" : "0") + decorB3.substring(1);
        String badB3Json = regMfJson.replace(decorB3, badB3);
        PackSyncCodec.Offer badData = new PackSyncCodec.Offer(
            4, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION,
            fusedReq, canon, regDig, VersionPolicy.SDK_SCHEMA_HASH, badB3Json, PackSyncCodec.parseManifestJson(badB3Json)
        );
        check(!Mc264PackSyncClient.canSkipSamePack(badData, keyA, splitReq, canon, regDig, false, false, null, mounted),
            "data_only BLAKE3 mismatch rejected");
        String unlJson = "{\"schema\":1,\"entries\":["
            + "{\"kind\":\"unlisted_binary\",\"id\":\"alpha\",\"version\":\"1.0.0\",\"required_pack_hash\":\"0000000000000099\"}"
            + "]}";
        PackSyncCodec.Offer badUnl = new PackSyncCodec.Offer(
            5, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION,
            fusedReq, canon, regDig, VersionPolicy.SDK_SCHEMA_HASH, unlJson, PackSyncCodec.parseManifestJson(unlJson)
        );
        check(!Mc264PackSyncClient.canSkipSamePack(badUnl, keyA, splitReq, canon, regDig, false, false, null, mounted),
            "unlisted_binary required_pack_hash mismatch rejected");

        // When swappedFromBaseline, only exact same serverDirKey with server_mod_ids scope may skip.
        check(Mc264PackSyncClient.canSkipSamePack(offer, keyA, splitReq, canon, regDig, true, true, keyA, mounted),
            "swapped same serverDirKey skips");
        check(!Mc264PackSyncClient.canSkipSamePack(offer, keyB, splitReq, canon, regDig, true, true, keyA, mounted),
            "swapped different serverDirKey does not skip");
        check(!Mc264PackSyncClient.canSkipSamePack(offer, keyA, splitReq, canon, regDig, true, false, keyA, mounted),
            "swapped without server_mod_ids scope does not skip");

        // 3. Disconnect clears HF_WORLD_TIME_TICKS, HF_CAM_POS, and RenderFrameSync camera pose.
        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), dir.resolve("rt"), HostAbi.MC_26_4_1, true, false, false);
        try {
            rt.renderFrameSync().setTargets(3, 11, 12);
            check(rt.renderFrameSync().setCamera(12.5, 64.25, -30.0, 90.0f, -15.0f), "seed camera");
            rt.flushRenderToHostFrame();
            OffHeapRegion frame = rt.hostFrame();
            frame.putLong(HostAbi.HF_WORLD_TIME_TICKS, 12250L);
            check(frame.getDouble(HostAbi.HF_CAM_POS) == 12.5
                && frame.getLong(HostAbi.HF_WORLD_TIME_TICKS) == 12250L,
                "pre-disconnect pose populated");

            rt.onDisconnect();
            check(frame.getLong(HostAbi.HF_WORLD_TIME_TICKS) == 0L, "onDisconnect clears HF_WORLD_TIME_TICKS");
            check(frame.getDouble(HostAbi.HF_CAM_POS) == 0.0
                && frame.getDouble(HostAbi.HF_CAM_POS + 8L) == 0.0
                && frame.getDouble(HostAbi.HF_CAM_POS + 16L) == 0.0,
                "onDisconnect clears HF_CAM_POS");
            check(frame.getDouble(HostAbi.HF_PREV_CAM_POS) == 0.0
                && frame.getDouble(HostAbi.HF_PREV_CAM_POS + 8L) == 0.0
                && frame.getDouble(HostAbi.HF_PREV_CAM_POS + 16L) == 0.0,
                "onDisconnect clears HF_PREV_CAM_POS");
            check(rt.renderFrameSync().getMainFboId() == 3, "clearCamera preserves render target IDs");

            // Subsequent menu-frame flush must not restore stale camera coordinates.
            rt.flushRenderToHostFrame();
            check(frame.getDouble(HostAbi.HF_CAM_POS) == 0.0
                && frame.getDouble(HostAbi.HF_CAM_POS + 8L) == 0.0
                && frame.getDouble(HostAbi.HF_CAM_POS + 16L) == 0.0,
                "post-disconnect flushRenderToHostFrame keeps HF_CAM_POS zero");
        } finally {
            rt.shutdown();
        }
        check(classMethodInvokes("com/marrow/mc264/Mc264Adapter.class",
            "onClientDisconnect", "clearWorldFramePose"),
            "Mc264Adapter.onClientDisconnect invokes clearWorldFramePose");
        check(classMethodInvokes("com/marrow/mc264/RenderpearlWorldBridge.class",
            "syncCamera", "clearCamera"),
            "RenderpearlWorldBridge.syncCamera clears camera when mc.level is null");
    }

    // -------------------------------------------------------------------------
    // 8e. Opt-in Path B remote .marrow source-mod sync (#680)
    // -------------------------------------------------------------------------

    private static void testOptInSourceModSync(Path dir) throws Exception {
        Files.createDirectories(dir);
        String hexA = "a".repeat(64);
        String hexB = "b".repeat(64);
        Path fakeBlood = Files.writeString(dir.resolve("blood.bin"), "fake-blood");
        Path fakeCli = dir.resolve("marrow-cli-does-not-exist");

        // 1. HELLO flag advertisement and offer gate: strictly off by default and requires blood.
        check(Mc264PackSync.computeClientHelloFlags(false, null) == PackSyncCodec.HELLO_FLAG_SUPPORTS_DATA_ONLY,
            "default client does not advertise ALLOW_SOURCE_MODS");
        check(Mc264PackSync.computeClientHelloFlags(false, fakeBlood) == PackSyncCodec.HELLO_FLAG_SUPPORTS_DATA_ONLY,
            "allowSourceMods=false hides ALLOW_SOURCE_MODS even when blood exists");
        check(Mc264PackSync.computeClientHelloFlags(true, null) == PackSyncCodec.HELLO_FLAG_SUPPORTS_DATA_ONLY,
            "missing blood hides ALLOW_SOURCE_MODS even when allowSourceMods=true");
        check(Mc264PackSync.computeClientHelloFlags(true, fakeBlood)
                == (PackSyncCodec.HELLO_FLAG_SUPPORTS_DATA_ONLY | PackSyncCodec.HELLO_FLAG_ALLOW_SOURCE_MODS),
            "allowSourceMods=true + blood advertises ALLOW_SOURCE_MODS");

        PackSyncCodec.OfferManifest srcMf = new PackSyncCodec.OfferManifest(
            1, "Dev SMP", "", "",
            List.of(PackSyncCodec.ManifestEntry.source("custom-mod", "0.1.0", hexA, 128, hexB, 64, List.of("Hud")))
        );
        PackSyncCodec.OfferManifest regMf = new PackSyncCodec.OfferManifest(
            1, "Pub SMP", "", "",
            List.of(PackSyncCodec.ManifestEntry.registry("enderio", "0.0.5", Map.of()))
        );
        check(Mc264PackSync.checkSourceOfferGate(regMf, false, null) == null,
            "non-source offer passes gate when source mods are off");
        String offErr = Mc264PackSync.checkSourceOfferGate(srcMf, false, fakeBlood);
        check(offErr != null && offErr.contains("-Dmarrow.allow-source-mods=true"),
            "source offer rejected when default-off: " + offErr);
        String noBloodErr = Mc264PackSync.checkSourceOfferGate(srcMf, true, null);
        check(noBloodErr != null && noBloodErr.contains("Blood toolchain"),
            "source offer rejected when blood toolchain is missing: " + noBloodErr);
        check(Mc264PackSync.checkSourceOfferGate(srcMf, true, fakeBlood) == null,
            "source offer passes gate when opted in and blood exists");

        // 2. Headless -Dmarrow.packsync.auto NEVER auto-accepts source-mod offers.
        for (String val : List.of("accept", "ACCEPT", "accept-sensitive", "accept-source", "accept-all", "true", "yes", "1", "all")) {
            check(Mc264PackSync.resolveHeadlessAutoConsent(true, val, false, true)
                    == Mc264PackSync.AutoConsentAction.REFUSE_SOURCE,
                "packsync.auto=" + val + " refused for source offer");
            check(Mc264PackSync.resolveHeadlessAutoConsent(true, val, true, true)
                    == Mc264PackSync.AutoConsentAction.REFUSE_SOURCE,
                "packsync.auto=" + val + " refused for sensitive source offer");
        }
        check(Mc264PackSync.resolveHeadlessAutoConsent(true, "decline", false, true)
                == Mc264PackSync.AutoConsentAction.DECLINE,
            "packsync.auto=decline still declines source offer");
        check(Mc264PackSync.resolveHeadlessAutoConsent(true, "", false, true)
                == Mc264PackSync.AutoConsentAction.PROMPT,
            "unset packsync.auto stays at PROMPT for source offer");
        check(Mc264PackSync.resolveHeadlessAutoConsent(false, "accept", false, true)
                == Mc264PackSync.AutoConsentAction.PROMPT,
            "non-headless ignores packsync.auto");
        check(Mc264PackSync.resolveHeadlessAutoConsent(true, "accept", false, false)
                == Mc264PackSync.AutoConsentAction.ACCEPT,
            "non-source accept unchanged");
        check(Mc264PackSync.resolveHeadlessAutoConsent(true, "accept", true, false)
                == Mc264PackSync.AutoConsentAction.PROMPT,
            "non-source sensitive requires accept-sensitive");
        check(Mc264PackSync.resolveHeadlessAutoConsent(true, "accept-sensitive", true, false)
                == Mc264PackSync.AutoConsentAction.ACCEPT_SENSITIVE,
            "non-source accept-sensitive unchanged");

        // 3. Consent screen Mode contract (no Screen.<clinit>) + TrustedServersStore refusal.
        for (MarrowPackConsentScreen.Mode mode : MarrowPackConsentScreen.Mode.values()) {
            check(!mode.canShowAlwaysTrust(true, false, true), mode + " hides Always Trust for source offers");
            check(!mode.canAlwaysTrust(false, true, false, true), mode + " disables Always Trust for source offers");
            check(!mode.canJoin(false, false, false, true, false), mode + " blocks Join without source consent");
            check(!mode.canJoin(false, true, true, true, false), mode + " blocks Join with sensitive-only consent");
            check(!mode.canJoin(false, true, false, true, true), mode + " blocks Join with source-only consent when sensitive");
            boolean isPrompt = mode == MarrowPackConsentScreen.Mode.PROMPT;
            check(mode.canJoin(false, false, false, true, true) == isPrompt, mode + " allows Join once source consented");
            check(mode.canJoin(false, true, true, true, true) == isPrompt, mode + " allows Join once both consented");
            check(!mode.canJoin(true, false, false, true, true), mode + " blocks duplicate Join after dispatch");
        }
        check(MarrowPackConsentScreen.Mode.PROMPT.canShowAlwaysTrust(true, false, false),
            "Always Trust still shown for plain registry offers");
        check(MarrowPackConsentScreen.Mode.PROMPT.canAlwaysTrust(false, true, false, false),
            "Always Trust still enabled for plain registry offers");
        check(classMethodInvokes("com/marrow/mc264/MarrowPackConsentScreen.class", "syncWidgetStates", "canJoin"),
            "MarrowPackConsentScreen.syncWidgetStates uses Mode.canJoin");
        check(classMethodInvokes("com/marrow/mc264/MarrowPackConsentScreen.class", "triggerJoin", "canJoin"),
            "MarrowPackConsentScreen.triggerJoin uses Mode.canJoin");
        check(classMethodInvokes("com/marrow/mc264/MarrowPackConsentScreen.class", "init", "canShowAlwaysTrust"),
            "MarrowPackConsentScreen.init uses Mode.canShowAlwaysTrust");
        check(classMethodInvokes("com/marrow/mc264/Mc264PackSyncClient.class", "onClientPackSyncPayload", "checkSourceOfferGate"),
            "Mc264PackSyncClient.onClientPackSyncPayload checks source gate");
        check(classMethodInvokes("com/marrow/mc264/Mc264PackSyncClient.class", "onClientPackSyncPayload", "computeClientHelloFlags"),
            "Mc264PackSyncClient.onClientPackSyncPayload computes gated HELLO flags");
        check(classMethodInvokes("com/marrow/mc264/Mc264PackSyncClient.class", "onPlanFinished", "resolveHeadlessAutoConsent"),
            "Mc264PackSyncClient.onPlanFinished uses resolveHeadlessAutoConsent");
        // Verify native-code warning constant is compiled into MarrowPackConsentScreen without loading Screen.
        try (java.io.InputStream in = Mc264PackSyncTest.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/MarrowPackConsentScreen.class")) {
            String cpText = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
            check(cpText.contains("runs native code on this PC") && cpText.contains("NOT a hard sandbox"),
                "MarrowPackConsentScreen embeds prominent native-code warning");
        }

        var srcPlanned = List.of(new TrustedServersStore.PlannedModCaps(
            "custom-mod", PackSyncCodec.ENTRY_KIND_SOURCE, 0L, List.of(), List.of(), "0.1.0", hexA));
        check(!TrustedServersStore.canOfferAlwaysTrust(srcPlanned), "TrustedServersStore rejects source Always Trust");
        TrustedServersStore ts = new TrustedServersStore(dir.resolve("trust-gd"), null);
        check(!ts.evaluateAutoTrust("friends.example:25565", 1L, 2L, srcPlanned).trusted(),
            "TrustedServersStore never auto-trusts source offers");

        // 4. buildSyncCommand and parseSyncResult fail-closed defaults.
        Path mfFile = dir.resolve("offer.json");
        check(!Mc264PackSync.buildSyncCommand(fakeCli, mfFile, false, null, dir, List.of()).contains("--allow-source-mods"),
            "6-arg buildSyncCommand omits --allow-source-mods");
        check(Mc264PackSync.buildSyncCommand(fakeCli, mfFile, false, null, dir, List.of(), true).contains("--allow-source-mods"),
            "7-arg buildSyncCommand appends --allow-source-mods when true");
        String srcPlanJson = "{\"event\":\"result\",\"ok\":true,\"mode\":\"plan\",\"server_name\":\"Dev\","
            + "\"pack_id\":\"\",\"pack_version\":\"\",\"total_download_bytes\":192,\"total_size_bytes\":192,"
            + "\"total_data_bytes\":192,\"mods\":[{\"id\":\"custom-mod\",\"version\":\"0.1.0\",\"name\":\"custom-mod\","
            + "\"kind\":\"source\",\"cached\":false,\"size\":192,\"download_bytes\":192,\"blake3\":\"" + hexA + "\","
            + "\"clot_path\":\"\",\"caps\":[\"Hud\"],\"caps_mask_hex\":\"0x10\",\"sensitive_caps\":[],"
            + "\"allowed_svc_mask_hex\":\"0x1\",\"sensitive_svc_mask_hex\":\"0x0\",\"required_pack_hash\":\"\","
            + "\"local_match\":false}],\"errors\":[]}";
        var defParsed = Mc264PackSync.parseSyncResult(srcPlanJson, 0, "plan");
        check(!defParsed.ok() && defParsed.policyRejected(), "3-arg parseSyncResult rejects source by default");
        var okParsed = Mc264PackSync.parseSyncResult(srcPlanJson, 0, "plan", true);
        check(okParsed.ok() && okParsed.hasSourceMods() && okParsed.mods().size() == 1,
            "4-arg parseSyncResult accepts source when opted in");
        String micPlanJson = srcPlanJson.replace("\"0x10\"", "\"0x4000\"");
        check(!Mc264PackSync.parseSyncResult(micPlanJson, 0, "plan", true).ok(),
            "parseSyncResult rejects source mod with CAP_MIC");
        String localMatchJson = srcPlanJson.replace("\"local_match\":false", "\"local_match\":true");
        check(!Mc264PackSync.parseSyncResult(localMatchJson, 0, "plan", true).ok(),
            "parseSyncResult rejects source mod claiming local_match=true");

        // 5. Server offer builder (auto marrow-sources/ + override manifest) & MarrowPackSyncTask.
        Path srvDir = Files.createDirectories(dir.resolve("server"));
        Path srcDir = Files.createDirectories(srvDir.resolve(Mc264PackSync.SOURCE_MODS_DIR_NAME));
        byte[] srcBytes = "MRW-SOURCE-ARCHIVE-PAYLOAD".getBytes(StandardCharsets.UTF_8);
        byte[] astBytes = "ZIP-ASSETS-ARCHIVE-PAYLOAD".getBytes(StandardCharsets.UTF_8);
        Path srcArch = Files.write(srcDir.resolve("custom-mod-0.1.0.marrow"), srcBytes);
        String srcB3 = Mc264PackSync.computeFileBlake3Hex(srcArch, Mc264DataClotTransfer.MAX_ENTRY_BYTES);
        Path astArch = Files.write(srcDir.resolve("custom-mod-assets-1234abcd.zip"), astBytes);
        String astB3 = Mc264PackSync.computeFileBlake3Hex(astArch, Mc264DataClotTransfer.MAX_ENTRY_BYTES);
        Path customClot = writeClot(srvDir.resolve("custom-mod.clot"), 0x5511L,
            List.of(new ModSpec("custom-mod", "0.1.0", Mc264PackSync.SIDE_BOTH, 1L << 4, 0L)),
            0x4E495742, false, false, null);
        // Host-cap mod with a .marrow in marrow-sources/ must NOT be advertised as source.
        Files.write(srcDir.resolve("host-mod-0.1.0.marrow"), srcBytes);
        Path hostClot = writeClot(srvDir.resolve("host-mod.clot"), 0x5522L,
            List.of(new ModSpec("host-mod", "0.1.0", Mc264PackSync.SIDE_BOTH, TrustedServersStore.CAP_HOST, 0L)),
            0x4E495742, false, false, null);
        var autoOffer = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, srvDir, "Dev SMP", List.of(customClot, hostClot), null, 0x5511L, 0x77L, null, null);
        check(autoOffer.hasSourceEntries(), "auto offer detects marrow-sources/");
        check(PackSyncCodec.ENTRY_KIND_SOURCE.equals(autoOffer.manifest().entries().get(0).kind()),
            "custom-mod advertised as source");
        check(autoOffer.manifest().entries().get(0).hasAssets()
                && List.of("Hud").equals(autoOffer.manifest().entries().get(0).caps()),
            "custom-mod carries companion assets and caps");
        check(PackSyncCodec.ENTRY_KIND_UNLISTED_BINARY.equals(autoOffer.manifest().entries().get(1).kind()),
            "CAP_HOST mod falls back to unlisted_binary, never source");
        check(autoOffer.sourceEntries().containsKey(0) && autoOffer.sourceEntries().containsKey(256),
            "sourceEntries keyed at 0 and 256");

        // Override manifest resolves both archives and rejects missing archive.
        Path ovFile = srvDir.resolve("override.json");
        Files.writeString(ovFile, PackSyncCodec.encodeManifestJson(new PackSyncCodec.OfferManifest(
            1, "Ov", "", "",
            List.of(PackSyncCodec.ManifestEntry.source("custom-mod", "0.1.0", srcB3, srcBytes.length, astB3, astBytes.length, List.of("Hud")))
        )));
        var ovOffer = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, srvDir, "Ov", List.of(customClot), null, 0x5511L, 0x77L, ovFile.toString(), null);
        check(ovOffer.sourceEntries().size() == 2, "override offer maps source + assets");
        Path badOv = srvDir.resolve("bad-override.json");
        Files.writeString(badOv, PackSyncCodec.encodeManifestJson(new PackSyncCodec.OfferManifest(
            1, "Ov", "", "", List.of(PackSyncCodec.ManifestEntry.source("missing", "0.1.0", hexA, 12)))));
        checkThrows(IllegalArgumentException.class,
            () -> Mc264PackSync.buildServerOffer(HostAbi.MC_26_4_1, srvDir, "Ov", List.of(), null, 0L, 0L, badOv.toString(), null),
            "override offer rejects missing .marrow archive");

        // MarrowPackSyncTask rejects client without ALLOW_SOURCE_MODS; serves 0 and 256 when opted in.
        RecordingSink sinkNo = new RecordingSink();
        var taskNo = new MarrowPackSyncTask(null, 90, ovOffer, null, null, null, null);
        taskNo.startWithSink(sinkNo);
        taskNo.handleMessage(new PackSyncCodec.Hello(
            90, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION,
            PackSyncCodec.HELLO_FLAG_SUPPORTS_DATA_ONLY, "windows-x86_64"));
        check(taskNo.state() == MarrowPackSyncTask.State.FAILED
                && sinkNo.disconnected != null && sinkNo.disconnected.contains("-Dmarrow.allow-source-mods=true"),
            "server rejects HELLO without ALLOW_SOURCE_MODS");

        RecordingSink sinkYes = new RecordingSink();
        var taskYes = new MarrowPackSyncTask(null, 91, ovOffer, null, null, null, null);
        taskYes.startWithSink(sinkYes);
        taskYes.handleMessage(new PackSyncCodec.Hello(
            91, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION,
            PackSyncCodec.HELLO_FLAG_SUPPORTS_DATA_ONLY | PackSyncCodec.HELLO_FLAG_ALLOW_SOURCE_MODS,
            "windows-x86_64"));
        check(taskYes.state() == MarrowPackSyncTask.State.AWAITING_SYNC, "server accepts opted-in HELLO");
        taskYes.handleMessage(new PackSyncCodec.DataReq(91, 0, 0));
        taskYes.handleMessage(new PackSyncCodec.DataReq(91, 256, 0));
        taskYes.handleMessage(new PackSyncCodec.Progress(91, PackSyncCodec.PHASE_COMPILING, 84));
        check(taskYes.lastPhase() == PackSyncCodec.PHASE_COMPILING && sinkYes.packSync.size() == 3,
            "server served source + assets chunks and accepted PHASE_COMPILING heartbeat");

        // 6. ClientDownload staging, env sanitization, digest-mismatch refusal, parseCompileSourceOutput.
        Path dlTmp = Files.createDirectories(dir.resolve("dl-tmp"));
        var c0 = (PackSyncCodec.DataChunk) PackSyncCodec.decodeMps1(sinkYes.packSync.get(1), false);
        var c1 = (PackSyncCodec.DataChunk) PackSyncCodec.decodeMps1(sinkYes.packSync.get(2), false);
        Path stagedSrc;
        Path stagedAst;
        try (var dl = new Mc264DataClotTransfer.ClientDownload(dlTmp, List.of(
            new Mc264DataClotTransfer.PendingEntry(0, "custom-mod", "0.1.0", srcB3, srcBytes.length,
                Mc264DataClotTransfer.EntryRole.SOURCE_CODE),
            new Mc264DataClotTransfer.PendingEntry(256, "custom-mod", "0.1.0", astB3, astBytes.length,
                Mc264DataClotTransfer.EntryRole.SOURCE_ASSETS)
        ))) {
            var o0 = dl.acceptChunk(c0);
            check(o0.status() == Mc264DataClotTransfer.ChunkStatus.ENTRY_COMPLETE, "source chunk complete");
            stagedSrc = o0.tempFile();
            var next = dl.markEntryStaged(0);
            check(next != null && next.entryIdx() == 256 && Files.exists(stagedSrc),
                "markEntryStaged retains .marrow.part while advancing to assets");
            var o1 = dl.acceptChunk(c1);
            check(o1.status() == Mc264DataClotTransfer.ChunkStatus.ENTRY_COMPLETE, "assets chunk complete");
            stagedAst = o1.tempFile();
        }
        check(!Files.exists(stagedSrc) && !Files.exists(stagedAst), "ClientDownload.close deletes staged source+assets");

        Map<String, String> env = new java.util.HashMap<>();
        env.put("MARROW_TOKEN", "s0");
        env.put("MARROW_AGENT_TOKEN", "s1");
        env.put("marrow_registry_token", "s2");
        env.put("BLOOD_OFFLINE", "0");
        env.put("ALSOFT_DRIVERS", "pulse");
        env.put("PATH", "/usr/bin");
        Mc264DataClotTransfer.sanitizeSandboxProcessEnv(env, fakeBlood);
        check(!env.containsKey("MARROW_TOKEN") && !env.containsKey("MARROW_AGENT_TOKEN")
                && !env.containsKey("marrow_registry_token"), "sanitizeSandboxProcessEnv strips MARROW_*_TOKEN");
        check("1".equals(env.get("BLOOD_OFFLINE")) && "0".equals(env.get("BLOOD_TOOLCHAIN_AUTO"))
                && "local".equals(env.get("BLOOD_TOOLCHAIN")) && "null".equals(env.get("ALSOFT_DRIVERS"))
                && fakeBlood.toAbsolutePath().normalize().toString().equals(env.get("MARROW_BLOOD")),
            "sanitizeSandboxProcessEnv pins offline/local/silent-audio/MARROW_BLOOD");

        Path tmpBad = Files.write(dir.resolve("bad.marrow.part"), srcBytes);
        var badDigestRes = Mc264DataClotTransfer.compileAndStoreSource(
            fakeCli, fakeBlood, tmpBad, hexA, srcBytes.length, "custom-mod", "0.1.0",
            null, null, 0, null, false, java.time.Duration.ofSeconds(5), null, null, null);
        check(!badDigestRes.ok() && badDigestRes.error().contains("BLAKE3") && !Files.exists(tmpBad),
            "compileAndStoreSource rejects BLAKE3 mismatch before spawning CLI and deletes temp file");

        Path tmpNoBlood = Files.write(dir.resolve("noblood.marrow.part"), srcBytes);
        var noBloodRes = Mc264DataClotTransfer.compileAndStoreSource(
            fakeCli, null, tmpNoBlood, srcB3, srcBytes.length, "custom-mod", "0.1.0",
            null, null, 0, null, false, java.time.Duration.ofSeconds(5), null, null, null);
        check(!noBloodRes.ok() && noBloodRes.error().contains("Blood toolchain") && !Files.exists(tmpNoBlood),
            "compileAndStoreSource rejects missing bloodExe and deletes temp file");

        String storePathJson = customClot.toAbsolutePath().normalize().toString().replace("\\", "/");
        String compOk = "{\"event\":\"result\",\"ok\":true,\"mode\":\"compile_source\",\"id\":\"custom-mod\","
            + "\"version\":\"0.1.0\",\"blake3\":\"" + srcB3 + "\",\"assets_blake3\":\"" + astB3 + "\","
            + "\"cache_key\":\"" + hexA + "\",\"clot_blake3\":\"" + hexB + "\",\"clot_size\":" + Files.size(customClot) + ","
            + "\"cached\":false,\"stored\":true,\"store_path\":\"" + storePathJson + "\","
            + "\"caps\":[\"Hud\"],\"caps_mask_hex\":\"0x10\",\"sensitive_caps\":[],"
            + "\"allowed_svc_mask_hex\":\"0x1\",\"sensitive_svc_mask_hex\":\"0x0\",\"errors\":[]}";
        var crOk = Mc264DataClotTransfer.parseCompileSourceOutput(
            compOk, 0, "custom-mod", "0.1.0", srcB3, astB3, 0x10L, false);
        check(crOk.ok() && crOk.capsMask() == 0x10L, "parseCompileSourceOutput happy path");
        check(!Mc264DataClotTransfer.parseCompileSourceOutput(
            compOk, 0, "custom-mod", "0.1.0", srcB3, astB3, 0x0L, false).ok(),
            "parseCompileSourceOutput rejects cap escalation beyond declaredCapsMask");
        check(!Mc264DataClotTransfer.parseCompileSourceOutput(
            compOk.replace("\"0x10\"", "\"0x400\""), 0, "custom-mod", "0.1.0", srcB3, astB3, null, false).ok(),
            "parseCompileSourceOutput rejects unconsented InputWrite");
        check(!Mc264DataClotTransfer.parseCompileSourceOutput(
            compOk.replace(storePathJson, "relative/out.clot"), 0, "custom-mod", "0.1.0", srcB3, astB3, 0x10L, false).ok(),
            "parseCompileSourceOutput rejects relative store_path");

        // 7. buildRemoteSwapPlan: strictly excludes source mods from local_mod_ids (even exact path & BLAKE3 match!),
        //    emits is_source:true, rejects when allowSourceMods=false, and canSkipSamePack always returns false.
        var srcReport = okParsed.mods().get(0);
        checkThrows(IllegalArgumentException.class,
            () -> Mc264PackSync.buildRemoteSwapPlan(List.of(srcReport), Map.of(0, customClot), false, true, List.of(customClot)),
            "5-arg buildRemoteSwapPlan rejects source mod by default");
        var srcSwap = Mc264PackSync.buildRemoteSwapPlan(
            List.of(srcReport), Map.of(0, customClot), Map.of(0, crOk), false, true, List.of(customClot), true);
        check(srcSwap.serverModIds().equals(List.of("custom-mod")), "source mod is in server_mod_ids");
        check(srcSwap.localModIds().isEmpty(),
            "source mod is strictly excluded from local_mod_ids even on exact baseline path/BLAKE3 match");
        check(srcSwap.slots().size() == 1 && srcSwap.slots().get(0).isSource(), "source slot marked isSource");
        String swapJson = Mc264PackSync.buildSwapBeginJson(
            true, dir.resolve("rcfg"), srcSwap.serverModIds(), srcSwap.localModIds(), srcSwap.slots());
        JsonObject swapObj = JsonParser.parseString(swapJson).getAsJsonObject();
        check(!swapObj.has("local_mod_ids"), "swap_begin omits local_mod_ids for source mod");
        check(swapObj.getAsJsonArray("slots").get(0).getAsJsonObject().get("is_source").getAsBoolean(),
            "swap_begin emits is_source:true for source slot");

        Path shClot = writeClot(dir.resolve("sh.clot"), 0x5511L,
            List.of(new ModSpec("custom-mod", "0.1.0", Mc264PackSync.SIDE_BOTH, 0L, 0L)),
            0x4E495742, false, true, null);
        checkThrows(IllegalArgumentException.class,
            () -> Mc264PackSync.buildRemoteSwapPlan(
                List.of(srcReport), Map.of(0, shClot), Map.of(), false, false, List.of(), true),
            "buildRemoteSwapPlan rejects source .clot with SECT_SHADER_CACHE");

        Path cpClot = writeClot(dir.resolve("cp.clot"), 0x5511L,
            List.of(new ModSpec("custom-mod", "0.1.0", Mc264PackSync.SIDE_BOTH, 0L, 0L)),
            0x4E495742, true, false, null);
        checkThrows(IllegalArgumentException.class,
            () -> Mc264PackSync.buildRemoteSwapPlan(
                List.of(srcReport), Map.of(0, cpClot), Map.of(), false, false, List.of(), true),
            "buildRemoteSwapPlan rejects source .clot with SECT_CLASS_PATCHES");

        Path micClot = writeClot(dir.resolve("mic.clot"), 0x5511L,
            List.of(new ModSpec("custom-mod", "0.1.0", Mc264PackSync.SIDE_BOTH, TrustedServersStore.CAP_MIC, 0L)),
            0x4E495742, false, false, null);
        checkThrows(IllegalArgumentException.class,
            () -> Mc264PackSync.buildRemoteSwapPlan(
                List.of(srcReport), Map.of(0, micClot), Map.of(), true, false, List.of(), true),
            "buildRemoteSwapPlan rejects source .clot with CAP_MIC even when sensitiveConsented");

        PackSyncCodec.Offer sameOffer = new PackSyncCodec.Offer(
            99, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION,
            0x5511L, ovOffer.canonicalContentHash(), 0x77L, VersionPolicy.SDK_SCHEMA_HASH,
            ovOffer.manifestJson(), ovOffer.manifest());
        check(!Mc264PackSyncClient.canSkipSamePack(
                sameOffer, "srv-a", 0x5511L, ovOffer.canonicalContentHash(), 0x77L, false, false, null, List.of(customClot)),
            "canSkipSamePack always returns false for offers containing ENTRY_KIND_SOURCE");
    }

    // -------------------------------------------------------------------------
    // 8d. MarrowPackConsentScreen overlay suppression (#689)
    // -------------------------------------------------------------------------

    private static void testConsentScreenOverlaySuppression() throws Exception {
        // Mode is a standalone nested enum, so these checks run on the 18-JAR compile-only
        // classpath without triggering Screen.<clinit> (which requires LogUtils).
        for (MarrowPackConsentScreen.Mode mode : MarrowPackConsentScreen.Mode.values()) {
            boolean expectBar = mode == MarrowPackConsentScreen.Mode.PLANNING
                || mode == MarrowPackConsentScreen.Mode.SYNCING;
            check(mode.showsProgressBar(false) == expectBar,
                mode + " showsProgressBar(false) == " + expectBar);
            check(!mode.showsProgressBar(true),
                mode + " hides progress bar while an overlay is active");

            for (boolean dispatched : new boolean[] { false, true }) {
                boolean expectTip = mode == MarrowPackConsentScreen.Mode.PROMPT && !dispatched;
                check(mode.showsButtonTooltips(dispatched, false) == expectTip,
                    mode + " showsButtonTooltips(dispatched=" + dispatched + ", overlay=false) == " + expectTip);
                check(!mode.showsButtonTooltips(dispatched, true),
                    mode + " suppresses button tooltips while an overlay is active (dispatched=" + dispatched + ")");
            }
        }

        // Bytecode contract on MarrowPackConsentScreen (no Screen.<clinit> needed).
        String res = "com/marrow/mc264/MarrowPackConsentScreen.class";
        try (java.io.InputStream in = Mc264PackSyncTest.class.getClassLoader().getResourceAsStream(res)) {
            check(in != null, res + " readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());

            boolean readsGuiField = false;
            boolean callsGuiOverlay = false;
            int overlayNullBranches = 0;
            boolean initCallsBuilderTooltip = false;
            boolean usesReflection = false;
            boolean syncWidgetsCallsSyncTips = false;
            boolean syncTipsCallsMode = false;
            boolean syncTipsCallsSetTooltip = false;

            int hasOverlayIdx = -1;
            int showsBarIdx = -1;
            java.lang.classfile.Label showsBarSkipTarget = null;
            int showsBarSkipTargetIdx = -1;
            int progressBarBoxIdx = -1;
            int crimsonFillIdx = -1;
            int syncTipsIdx = -1;
            int extractWithoutMouseIdx = -1;
            int superExtractIdx = -1;
            int recessedBoxCount = 0;

            for (java.lang.classfile.ClassElement ce : cm) {
                if (!(ce instanceof java.lang.classfile.MethodModel mm) || mm.code().isEmpty()) {
                    continue;
                }
                String mName = mm.methodName().stringValue();
                List<java.lang.classfile.CodeElement> elems = mm.code().get().elementList();
                for (int i = 0; i < elems.size(); i++) {
                    java.lang.classfile.CodeElement el = elems.get(i);
                    if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (owner.startsWith("java/lang/reflect/")
                            || ("java/lang/Class".equals(owner) && name.startsWith("getDeclared"))) {
                            usesReflection = true;
                        }
                        if ("hasActiveOverlay".equals(mName)
                            && "net/minecraft/client/gui/Gui".equals(owner)
                            && "overlay".equals(name)
                            && "()Lnet/minecraft/client/gui/screens/Overlay;".equals(inv.type().stringValue())) {
                            callsGuiOverlay = true;
                        } else if ("init".equals(mName)
                            && "net/minecraft/client/gui/components/Button$Builder".equals(owner)
                            && "tooltip".equals(name)) {
                            initCallsBuilderTooltip = true;
                        } else if ("syncWidgetStates".equals(mName) && "syncButtonTooltips".equals(name)) {
                            syncWidgetsCallsSyncTips = true;
                        } else if ("syncButtonTooltips".equals(mName)) {
                            if ("showsButtonTooltips".equals(name)) {
                                syncTipsCallsMode = true;
                            } else if ("setTooltip".equals(name)) {
                                syncTipsCallsSetTooltip = true;
                            }
                        } else if ("extractRenderState".equals(mName)) {
                            if ("hasActiveOverlay".equals(name) && hasOverlayIdx < 0) {
                                hasOverlayIdx = i;
                            } else if ("showsProgressBar".equals(name) && showsBarIdx < 0) {
                                showsBarIdx = i;
                            } else if ("drawRecessedBox".equals(name)) {
                                recessedBoxCount++;
                                if (recessedBoxCount == 2) {
                                    progressBarBoxIdx = i;
                                }
                            } else if ("syncButtonTooltips".equals(name) && syncTipsIdx < 0) {
                                syncTipsIdx = i;
                            } else if ("extractWithoutMouse".equals(name) && extractWithoutMouseIdx < 0) {
                                extractWithoutMouseIdx = i;
                            } else if ("net/minecraft/client/gui/screens/Screen".equals(owner)
                                && "extractRenderState".equals(name) && superExtractIdx < 0) {
                                superExtractIdx = i;
                            }
                        }
                    } else if (el instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                        if ("hasActiveOverlay".equals(mName)
                            && "net/minecraft/client/Minecraft".equals(fi.owner().asInternalName())
                            && "gui".equals(fi.name().stringValue())) {
                            readsGuiField = true;
                        }
                    } else if (el instanceof java.lang.classfile.instruction.BranchInstruction bi) {
                        if ("hasActiveOverlay".equals(mName)
                            && (bi.opcode() == java.lang.classfile.Opcode.IFNULL
                                || bi.opcode() == java.lang.classfile.Opcode.IFNONNULL)) {
                            overlayNullBranches++;
                        } else if ("extractRenderState".equals(mName)
                            && showsBarIdx >= 0 && showsBarSkipTarget == null
                            && bi.opcode() == java.lang.classfile.Opcode.IFEQ) {
                            showsBarSkipTarget = bi.target();
                        }
                    } else if (el instanceof java.lang.classfile.instruction.ConstantInstruction ci) {
                        if ("extractRenderState".equals(mName)
                            && ci.constantValue() instanceof Integer iv
                            && iv == 0xFFB81D34) {
                            crimsonFillIdx = i;
                        }
                    } else if (el instanceof java.lang.classfile.instruction.LabelTarget lt) {
                        if ("extractRenderState".equals(mName)
                            && showsBarSkipTarget != null
                            && lt.label().equals(showsBarSkipTarget)) {
                            showsBarSkipTargetIdx = i;
                        }
                    }
                }
            }

            check(!usesReflection, "MarrowPackConsentScreen uses zero reflection");
            check(readsGuiField && callsGuiOverlay && overlayNullBranches >= 3,
                "hasActiveOverlay null-guards mc, mc.gui, and mc.gui.overlay() (branches="
                    + overlayNullBranches + ")");
            check(!initCallsBuilderTooltip,
                "init delegates Always Trust tooltip attachment to syncButtonTooltips");
            check(syncWidgetsCallsSyncTips, "syncWidgetStates updates button tooltips");
            check(syncTipsCallsMode && syncTipsCallsSetTooltip,
                "syncButtonTooltips gates Button.setTooltip on Mode.showsButtonTooltips");
            check(hasOverlayIdx >= 0 && showsBarIdx > hasOverlayIdx,
                "extractRenderState queries hasActiveOverlay before showsProgressBar");
            check(progressBarBoxIdx > showsBarIdx && crimsonFillIdx > progressBarBoxIdx
                && showsBarSkipTargetIdx > crimsonFillIdx,
                "showsProgressBar false branch skips recessed progress bar and crimson fill (guard="
                    + showsBarIdx + ", box=" + progressBarBoxIdx + ", fill=" + crimsonFillIdx
                    + ", target=" + showsBarSkipTargetIdx + ")");
            check(syncTipsIdx > showsBarSkipTargetIdx
                && extractWithoutMouseIdx > syncTipsIdx
                && superExtractIdx > syncTipsIdx,
                "extractRenderState syncs tooltips before rendering child widgets and uses extractWithoutMouse");
        }
    }

    // -------------------------------------------------------------------------
    // 9. Optional real-packet sink check (requires MARROW_MC264_RUNTIME_CP)
    // -------------------------------------------------------------------------

    private static void testRealPacketSink(Path dir) throws Exception {
        Files.createDirectories(dir);
        var offer = Mc264PackSync.buildServerOffer(
            HostAbi.MC_26_4_1, dir, "RealPkt", List.of(), new byte[0], 0L, 0L, null, null);
        List<Packet<?>> sent = new ArrayList<>();
        var task = new MarrowPackSyncTask(null, 12345, offer, null, r -> {}, null, null);
        task.start(sent::add);
        check(sent.size() == 3, "start() sends 3 real packets");
        check(sent.get(0) instanceof ClientboundCustomPayloadPacket p0
            && p0.payload() instanceof MarrowPayload mp0
            && PackSyncCodec.CHANNEL_PACK_SYNC.equals(mp0.type().id().toString()),
            "packet 0 is marrow:pack_sync OFFER");
        check(sent.get(1) instanceof ClientboundCustomPayloadPacket p1
            && p1.payload() instanceof MarrowPayload mp1
            && VersionPolicy.HANDSHAKE_CHANNEL.equals(mp1.type().id().toString()),
            "packet 1 is marrow:handshake MHS1");
        check(sent.get(2) instanceof ClientboundPingPacket ping && ping.getId() == 12345,
            "packet 2 is ClientboundPingPacket(nonce)");
    }

    // -------------------------------------------------------------------------
    // Synthetic valid CLOTIMG1 v1 fixture writer (with real BLAKE3-256 digest)
    // -------------------------------------------------------------------------

    private record ModSpec(String id, String version, int side, long capsMask, long hooksMask) {}

    private static byte[] encodeMcfg(List<Map.Entry<String, List<String>>> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteBuffer hdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(MarrowServerConfigSync.FOURCC_MCFG);
        hdr.putShort((short) MarrowServerConfigSync.MCFG_FORMAT_VERSION);
        hdr.putShort((short) 0);
        hdr.putInt(entries.size());
        out.write(hdr.array());
        for (Map.Entry<String, List<String>> e : entries) {
            byte[] idb = e.getKey().getBytes(StandardCharsets.UTF_8);
            out.write(idb.length & 0xFF);
            out.write((idb.length >>> 8) & 0xFF);
            out.write(idb);
            int kc = e.getValue().size();
            out.write(kc & 0xFF);
            out.write((kc >>> 8) & 0xFF);
            for (String k : e.getValue()) {
                byte[] kb = k.getBytes(StandardCharsets.UTF_8);
                out.write(kb.length & 0xFF);
                out.write((kb.length >>> 8) & 0xFF);
                out.write(kb);
            }
        }
        return out.toByteArray();
    }

    private static Path writeClotWithMcfg(
        Path out,
        long requiredPackHash,
        List<ModSpec> mods,
        byte[] mcfgBytes
    ) throws IOException {
        return writeClot(out, requiredPackHash, mods, 0, false, false, null, mcfgBytes);
    }

    private static Path writeClot(
        Path out,
        long requiredPackHash,
        List<ModSpec> mods,
        int bmodFourcc,
        boolean withClassPatches,
        boolean withShaderCache,
        byte[] mcntBytes
    ) throws IOException {
        return writeClot(out, requiredPackHash, mods, bmodFourcc, withClassPatches, withShaderCache, mcntBytes, null);
    }

    private static Path writeClot(
        Path out,
        long requiredPackHash,
        List<ModSpec> mods,
        int bmodFourcc,
        boolean withClassPatches,
        boolean withShaderCache,
        byte[] mcntBytes,
        byte[] mcfgBytes
    ) throws IOException {
        ByteArrayOutputStream arena = new ByteArrayOutputStream();
        ByteBuffer mt = ByteBuffer.allocate(mods.size() * 32).order(ByteOrder.LITTLE_ENDIAN);
        for (ModSpec m : mods) {
            byte[] idb = m.id().getBytes(StandardCharsets.UTF_8);
            int idOff = arena.size();
            arena.write(idb);
            byte[] vb = m.version().getBytes(StandardCharsets.UTF_8);
            int vOff = arena.size();
            arena.write(vb);
            mt.putInt(idOff);
            mt.putShort((short) idb.length);
            mt.put((byte) m.side());
            mt.put((byte) 0);
            mt.putInt(vOff);
            mt.putInt(vb.length);
            mt.putLong(m.capsMask());
            mt.putLong(m.hooksMask());
        }
        byte[] arenaBytes = arena.toByteArray();
        byte[] mtBytes = mt.array();

        // MMET v1 (48 B header + version string).
        byte[] mver = VersionPolicy.MARROW_VERSION.getBytes(StandardCharsets.UTF_8);
        ByteBuffer mmet = ByteBuffer.allocate(48 + mver.length).order(ByteOrder.LITTLE_ENDIAN);
        mmet.putInt(VersionPolicy.FOURCC_MMET);
        mmet.putInt(VersionPolicy.MMET_FORMAT_VERSION);
        mmet.putInt(HostAbi.MC_26_4_1);
        mmet.putInt(VersionPolicy.BMOD_ABI_VERSION);
        mmet.putInt(3);
        mmet.putInt(VersionPolicy.NET_ABI_VERSION);
        mmet.putLong(VersionPolicy.SDK_SCHEMA_HASH);
        mmet.putLong(requiredPackHash);
        mmet.putInt(5141);
        mmet.putInt(mver.length);
        mmet.put(mver);
        byte[] mmetBytes = mmet.array();

        byte[] mcfg = mcfgBytes != null ? mcfgBytes : new byte[0];
        int subCount = 1 + (bmodFourcc != 0 ? 1 : 0) + (mcfg.length > 0 ? 1 : 0);
        int dirBytes = 16 + subCount * 16;
        byte[] bmodStub = bmodFourcc != 0 ? new byte[] { 0x7F, 'B', 'M', 'D' } : new byte[0];
        ByteBuffer bin = ByteBuffer.allocate(dirBytes + mmetBytes.length + bmodStub.length + mcfg.length)
            .order(ByteOrder.LITTLE_ENDIAN);
        bin.putInt(subCount);
        bin.putInt(0);
        bin.putLong(0L);
        int cur = dirBytes;
        bin.putInt(VersionPolicy.FOURCC_MMET);
        bin.putInt(cur);
        bin.putInt(mmetBytes.length);
        bin.putInt(0);
        cur += mmetBytes.length;
        if (bmodFourcc != 0) {
            bin.putInt(bmodFourcc);
            bin.putInt(cur);
            bin.putInt(bmodStub.length);
            bin.putInt(0);
            cur += bmodStub.length;
        }
        if (mcfg.length > 0) {
            bin.putInt(MarrowServerConfigSync.FOURCC_MCFG);
            bin.putInt(cur);
            bin.putInt(mcfg.length);
            bin.putInt(0);
        }
        bin.put(mmetBytes);
        bin.put(bmodStub);
        bin.put(mcfg);
        byte[] binBytes = bin.array();

        byte[] hdr = new byte[320];
        ByteBuffer hb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        hb.put("CLOTIMG1".getBytes(StandardCharsets.US_ASCII));
        hb.putInt(8, 1); // version
        hb.putInt(12, 1); // flags (LE, align64)
        int sectCount = mcntBytes != null ? 11 : 10;
        hb.putInt(28, sectCount);

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        putSection(hb, body, 0, mods.size(), mtBytes);
        putSection(hb, body, 5, subCount, binBytes);
        if (withClassPatches) {
            putSection(hb, body, 6, 1, new byte[28]);
        }
        if (withShaderCache) {
            putSection(hb, body, 8, 1, new byte[28]);
        }
        putSection(hb, body, 9, arenaBytes.length, arenaBytes);
        if (mcntBytes != null) {
            putSection(hb, body, 10, 0, mcntBytes);
        }

        byte[] bodyBytes = body.toByteArray();
        long total = 320L + bodyBytes.length;
        hb.putLong(16, total);

        Blake3.Hasher hasher = new Blake3.Hasher();
        hasher.update(hdr, 0, 32);
        hasher.update(hdr, 64, 320 - 64);
        hasher.update(bodyBytes, 0, bodyBytes.length);
        byte[] digest = hasher.digest();
        System.arraycopy(digest, 0, hdr, 32, 32);

        byte[] full = new byte[(int) total];
        System.arraycopy(hdr, 0, full, 0, 320);
        System.arraycopy(bodyBytes, 0, full, 320, bodyBytes.length);
        Files.write(out, full);
        return out;
    }

    private static void putSection(ByteBuffer hb, ByteArrayOutputStream body, int idx, int elemCount, byte[] data)
        throws IOException {
        if (data == null || data.length == 0) {
            return;
        }
        int off = 320 + body.size();
        int base = 64 + idx * 16;
        hb.putInt(base, off >>> 6);
        hb.putInt(base + 4, elemCount);
        hb.putLong(base + 8, data.length);
        body.write(data);
        int pad = (64 - (data.length & 63)) & 63;
        if (pad > 0) {
            body.write(new byte[pad]);
        }
    }

    private static boolean hasResources(String[] resources) {
        ClassLoader cl = Mc264PackSyncTest.class.getClassLoader();
        for (String r : resources) {
            if (cl.getResource(r) == null) {
                return false;
            }
        }
        return true;
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort cleanup.
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }
}