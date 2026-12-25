package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure Java 8 unit tests for {@link HostCoreRuntime}, {@link ItemDef88}, and
 * {@link ProxyItemFactory} covering N2 cumulative {@code baseDefIndex}, 1.7.10
 * {@code gl_loader == 0} font missing diagnostics and stale-glyph clearing, N8 depth snapshot FBO
 * and shader frame boundary helpers, {@link VanillaRegistryCatalog} publishing and deduplication,
 * and {@code portBusBridge()} / {@code shaderGbufferBridge()} getters.
 */
public final class HostCoreRuntimeTest {
    private static int passed;

    private HostCoreRuntimeTest() {}

    /** Runs all HostCoreRuntime unit tests and exits cleanly on success. */
    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("marrow-hc-rt-test-");
        try {
            testServerTickUpdatesWallTimeAndRespectsStepMode(tmp);
            testIssues20And21S2cPollVanillaEffectsAndWarnOnce(tmp);
            testIssues151And152BlockStateResolverAndCommandNames();
            testIssue266PortMirrorGatingBackpressureAndSyncTracker(tmp);
            testTrackV4TerrainHelpersAndFogEncoding(tmp);
            testOnWorldSaveSyncsWorldDirConfig(tmp);
            testClotSlotLimit256AndOrderIndependentPackHash(tmp);
            testEncodeVcatV1DeterministicAndValidated();
            testIssue155LiveSdkHostBridges(tmp);
            testIssue153CmdNetSendRoutingAndRoundTrip(tmp);
            testIssues172And173RemoteClientAndInventoryMirror(tmp);
            testIssue163AgentBlockStateProbes(tmp);
            testIssue294AgentAssetReload(tmp);
            testIssue341AgentAssetReloadErrors(tmp);
            testIssue684AgentDataReload(tmp);
            testIssue193Mem1PlayerNameEncoding();
            testIssue199PlayerInvWritesAndForceRepublish(tmp);
            testIssue200Mem1PlayerVitalsAndEffectsEncoding();
            testIssue228BlockFactsAndToolTableRegions(tmp);
            testIssue338BlockFactsOutlineShapes();
            testIssue255ItemDetailsCodecAndRings(tmp);
            testIssue329EntityExtrasCodecAndSummary(tmp);
            testIssue534EntityAliasCodecAndTracker(tmp);
            testIssue286ClientRecipesCodecAndRegion(tmp);
            testIssue306RegistryIdsCodecAndRegions(tmp);
            testIssue314WorldMetaAndServerAddress(tmp);
            testIssue351BlockAcksCodecTrackerAndGating(tmp);
            testIssue368WorldIdentityCodecPersistenceAndSpoofBlock(tmp);
            testIssue359LodBridgeCodecRingsAndProps(tmp);
            testIssue369BulkNetSchedulerAndPolicy(tmp);
            testIssue452LossyNetUdpAndFallback(tmp);
            testIssue362BlockAppearanceCodecAndGating(tmp);
            testIssue361ChunkSnapshotCodecAndIngestFlags();
            testIssue360AtmosphereMrs2AndSeamMask(tmp);
            testIssue363And364WorldQueryCodecMcaAndQueue(tmp);
            testIssue336ClientCommandHookAndIsolation(tmp);
            testScreenMouseHookAndMenuScreenCodec(tmp);
            testIssue476EntityEventHookAndDamageLimit(tmp);
            testHudPhaseAndStateRegions(tmp);
            testDebugKeyHook(tmp);
            testIssue663HideLightningFlashesSyncCall(tmp);
            testIssue453AudioTickPumpAndOffThreadC2s(tmp);
            testIssue454PlayerDeathAndRespawnExtHooks(tmp);
            testServerEventMailboxAndXpOrbHook(tmp);
            testKeybindCodecMcntAndGating(tmp);
            testScreenMetaCodecAndLifecycleHook(tmp);
            testIssue195ImmediateC2sDrain(tmp);
            testIssue254LoadFailureDiagnosticsAndNotices(tmp);
            testIssue342ShaderZipErrorDiagnostics(tmp);
            testIssue354ModLogsAndHostWarnOutput(tmp);
            testIssue470ChunkMirrorMaxSectionsAndOverflow(tmp);
            testChunkGenEntityTickAndWorldSeed(tmp);
            testSurvivalBlockInteractAndSaveLifecycle(tmp);
            testComponentSerializerBindingAndEpoch(tmp);
            testIssue489ComponentInternGraceEvictionAndChurn(tmp);
            testPackSyncCodecRoundTripBoundsAndFuzz();
            testHostSpineCompatFfmMountCliAndControls(tmp);
            testIssue410ZeroCopyClotMountAndShutdownOrder(tmp);
            testIssue477PlayerMirrorCapAndDiagWiring(tmp);
            testIssue411ConcurrentServerTickAndChunkGenDoNotStallClient(tmp);
            testIssue411ReentrantDispatchSkipsEventContextLock(tmp);
            testDevClotConfinementSingleSlotMountAndNotices(tmp);
            testStreamMinecraftFontsIncludesAccentedSheet(tmp);
            testServerCommandsOfOneHook(tmp);
            testIssue676DropItemExBatchMetaPoisonAndFlags(tmp);
            testIssue733ServerDrainActionsOrderingCapAndReset(tmp);
            testIssue855DeferRingPublishDuringDispatchAndHostCall(tmp);
            testIssue901AnvilEvalVetoAndPrecedence(tmp);
            testIssue903DeferredPostDispatchIterativeAndUnlocked(tmp);
            System.out.println("[HostCoreRuntimeTest] PASS (" + passed + " checks)");
        } finally {
            deleteRecursive(tmp);
        }
    }

    private static void testKeybindCodecMcntAndGating(Path tmp) throws Exception {
        // 1. McntDefs keyMappingName & parseKeybindCategory.
        checkEq("key.logical_zoom.zoom", McntDefs.keyMappingName("logical_zoom:zoom"), "keyMappingName basic");
        checkEq("key.demo.sub.act", McntDefs.keyMappingName("demo:sub/act"), "keyMappingName slash");
        checkEq("key.jei.showRecipe", McntDefs.keyMappingName("jei:showRecipe"), "keyMappingName camelCase");
        checkEq("key.jei.sub.showUses", McntDefs.keyMappingName("jei:sub/showUses"), "keyMappingName camelCase slash");
        checkEq("", McntDefs.keyMappingName("invalid"), "keyMappingName invalid");

        String[] c1 = McntDefs.parseKeybindCategory("key.category.logicalzoom.logical_zoom", "logical_zoom");
        check(c1 != null && "logicalzoom".equals(c1[0]) && "logical_zoom".equals(c1[1]), "category key.category.<ns>.<path>");
        String[] c2 = McntDefs.parseKeybindCategory("key.categories.misc", "modmenu");
        check(c2 != null && "minecraft".equals(c2[0]) && "misc".equals(c2[1]), "category legacy vanilla misc");
        String[] c3 = McntDefs.parseKeybindCategory("key.categories.enderio", "enderio");
        check(c3 != null && "enderio".equals(c3[0]) && "enderio".equals(c3[1]), "category legacy mod");
        String[] c4 = McntDefs.parseKeybindCategory("minecraft:gameplay", "toms_storage");
        check(c4 != null && "minecraft".equals(c4[0]) && "gameplay".equals(c4[1]), "category ns:path");
        String[] c5 = McntDefs.parseKeybindCategory("JEI", "jei");
        check(c5 != null && "jei".equals(c5[0]) && "jei".equals(c5[1]), "category bare mixed-case");
        check(McntDefs.parseKeybindCategory("  ", "demo") == null, "category blank rejected");

        // 2. McntDefs.parseKeybinds (TBL_KEYBIND = 13, stride 32) with dedup, empty-category skip, and camelCase ID.
        byte[] sId1 = "demo:zoom".getBytes(StandardCharsets.UTF_8);
        byte[] sCat1 = "key.category.demo.main".getBytes(StandardCharsets.UTF_8);
        byte[] sId2 = "demo:bad".getBytes(StandardCharsets.UTF_8);
        byte[] sId3 = "jei:showRecipe".getBytes(StandardCharsets.UTF_8);
        byte[] sCat3 = "jei".getBytes(StandardCharsets.UTF_8);
        int offId2 = sId1.length + sCat1.length;
        int offId3 = offId2 + sId2.length;
        int offCat3 = offId3 + sId3.length;
        int poolLen = offCat3 + sCat3.length;
        int tableCount = McntDefs.MCNT_TABLE_COUNT;
        int tblOff = McntDefs.MCNT_HEADER_BYTES + tableCount * McntDefs.MCNT_DIR_ENTRY_BYTES;
        int recCount = 4;
        int poolOff = tblOff + recCount * McntDefs.STRIDE_KEYBIND;
        byte[] mcnt = new byte[poolOff + poolLen];
        ByteBuffer bb = ByteBuffer.wrap(mcnt).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, McntDefs.MCNT_VERSION);
        bb.putInt(8, 0);
        bb.putInt(12, tableCount);
        bb.putLong(16, mcnt.length);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        int dirAt = McntDefs.MCNT_HEADER_BYTES + McntDefs.TBL_KEYBIND * McntDefs.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(dirAt, tblOff);
        bb.putInt(dirAt + 4, recCount);
        bb.putInt(dirAt + 8, McntDefs.STRIDE_KEYBIND);
        System.arraycopy(sId1, 0, mcnt, poolOff, sId1.length);
        System.arraycopy(sCat1, 0, mcnt, poolOff + sId1.length, sCat1.length);
        System.arraycopy(sId2, 0, mcnt, poolOff + offId2, sId2.length);
        System.arraycopy(sId3, 0, mcnt, poolOff + offId3, sId3.length);
        System.arraycopy(sCat3, 0, mcnt, poolOff + offCat3, sCat3.length);
        // rec 0: demo:zoom (C = 67, SHIFT, INGAME)
        bb.putLong(tblOff, Xxh64.hash("demo:zoom"));
        bb.putInt(tblOff + 8, 0);
        bb.putInt(tblOff + 12, sId1.length);
        bb.putInt(tblOff + 16, sId1.length);
        bb.putInt(tblOff + 20, sCat1.length);
        bb.putShort(tblOff + 24, (short) 67);
        bb.putShort(tblOff + 26, (short) McntDefs.KEYMOD_SHIFT);
        mcnt[tblOff + 28] = (byte) McntDefs.KEYCTX_INGAME;
        // rec 1: duplicate demo:zoom (skipped, keeping first)
        int r1 = tblOff + 32;
        bb.putLong(r1, Xxh64.hash("demo:zoom"));
        bb.putInt(r1 + 8, 0);
        bb.putInt(r1 + 12, sId1.length);
        bb.putInt(r1 + 16, sId1.length);
        bb.putInt(r1 + 20, sCat1.length);
        bb.putShort(r1 + 24, (short) 68);
        // rec 2: demo:bad with empty category (skipped, but recorded in seen)
        int r2 = tblOff + 64;
        bb.putLong(r2, Xxh64.hash("demo:bad"));
        bb.putInt(r2 + 8, offId2);
        bb.putInt(r2 + 12, sId2.length);
        bb.putInt(r2 + 16, 0);
        bb.putInt(r2 + 20, 0);
        // rec 3: jei:showRecipe (camelCase ID, bare category, R = 82, GUI)
        int r3 = tblOff + 96;
        bb.putLong(r3, Xxh64.hash("jei:showRecipe"));
        bb.putInt(r3 + 8, offId3);
        bb.putInt(r3 + 12, sId3.length);
        bb.putInt(r3 + 16, offCat3);
        bb.putInt(r3 + 20, sCat3.length);
        bb.putShort(r3 + 24, (short) 82);
        bb.putShort(r3 + 26, (short) 0);
        mcnt[r3 + 28] = (byte) McntDefs.KEYCTX_GUI;
        java.util.Set<Long> seen = new java.util.LinkedHashSet<>();
        McntDefs.KeybindDef[] parsed = McntDefs.parseKeybinds(mcnt, 0, seen);
        checkEq(2, parsed.length, "parseKeybinds keeps 2 valid unique entries");
        checkEq("demo:zoom", parsed[0].id(), "parseKeybinds id");
        checkEq(67, parsed[0].defaultKey(), "parseKeybinds keeps first defaultKey");
        checkEq(McntDefs.KEYMOD_SHIFT, parsed[0].modMask(), "parseKeybinds modMask");
        checkEq("jei:showRecipe", parsed[1].id(), "parseKeybinds preserves camelCase id");
        checkEq("key.jei.showRecipe", McntDefs.keyMappingName(parsed[1].id()), "parseKeybinds camelCase mappingName");
        checkEq("jei", parsed[1].category(), "parseKeybinds bare category");
        checkEq(82, parsed[1].defaultKey(), "parseKeybinds camelCase defaultKey");
        checkEq(McntDefs.KEYCTX_GUI, parsed[1].context(), "parseKeybinds camelCase context");
        check(seen.contains(Xxh64.hash("demo:bad")), "parseKeybinds records empty-cat hash in seen");

        // 3. KeybindCodec MKB1 / MKS1 / MKA1 round-trip & validation.
        KeybindCodec.KeybindEntry ke = new KeybindCodec.KeybindEntry(
            Xxh64.hash("key.demo.zoom"), Xxh64.hash("demo:zoom"), Xxh64.hash("key.category.demo.main"),
            KeybindCodec.FLAG_DEFAULT | KeybindCodec.FLAG_MOD | KeybindCodec.FLAG_SUPPORTS_MODS,
            8, 0, 6, 6, 0, 0, KeybindCodec.KEY_TYPE_KEYBOARD, KeybindCodec.KEY_TYPE_KEYBOARD,
            McntDefs.KEYCTX_INGAME,
            "key.demo.zoom", "Zoom", "key.category.demo.main", "Demo",
            "key.keyboard.c", "C", "key.keyboard.c", "C"
        );
        KeybindCodec.KnownKeyEntry kke = new KeybindCodec.KnownKeyEntry(
            Xxh64.hash("key.mouse.4"), 4, KeybindCodec.KEY_TYPE_MOUSE, 0, "key.mouse.4", "Button 4"
        );
        check(KeybindCodec.encodeMkb1(0L, List.of(ke), List.of(kke)) == null, "MKB1 rejects rev 0");
        byte[] mkb1 = KeybindCodec.encodeMkb1(1L, List.of(ke), List.of(kke));
        check(KeybindCodec.hasValidMkb1Header(mkb1), "MKB1 valid header");
        byte[] mks = new byte[KeybindCodec.MKS1_HEADER_BYTES + 2];
        int mksLen = KeybindCodec.encodeMks1(1L, 1, new byte[] { 1 }, new byte[] { 1 }, mks);
        check(mksLen == mks.length && KeybindCodec.hasValidMks1(mks, 0, mksLen), "MKS1 valid");
        byte[] mka = KeybindCodec.encodeMka1(KeybindCodec.MKA1_OP_SET, 42L, KeybindCodec.KEY_TYPE_MOUSE, 5, McntDefs.KEYMOD_CTRL);
        KeybindCodec.Action dec = KeybindCodec.decodeMka1(mka, mka.length);
        check(dec != null && dec.op() == KeybindCodec.MKA1_OP_SET && dec.idHash() == 42L && dec.keyCode() == 5 && dec.modMask() == McntDefs.KEYMOD_CTRL, "MKA1 round-trip");
        byte[] badMka = KeybindCodec.encodeMka1(KeybindCodec.MKA1_OP_SET, 42L, KeybindCodec.KEY_TYPE_MOUSE, 0, 0);
        check(KeybindCodec.decodeMka1(badMka, badMka.length) == null, "MKA1 rejects mouse button 0");
        check(!KeybindCodec.contextsOverlap(McntDefs.KEYCTX_INGAME, McntDefs.KEYCTX_GUI), "INGAME/GUI disjoint");

        // 4. HostCoreRuntime gating (client CAP_INPUT / CAP_INPUT_WRITE vs dedicated server).
        Path gd = Files.createDirectories(tmp.resolve("kb-gating"));
        HostCoreRuntime cli = new HostCoreRuntime(new MockBackend(), gd, HostAbi.MC_26_4_1, true, false, false);
        try {
            check(!cli.isKeybindMirrorActive() && !cli.isKeybindWriteActive(), "keybind mirror inactive without caps");
            check(!cli.publishKeybindsRegion(mkb1), "publishKeybindsRegion denied without cap");
            cli.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_INPUT);
            cli.syncHooksMask();
            check(cli.isKeybindMirrorActive() && !cli.isKeybindWriteActive(), "CAP_INPUT enables read mirror only");
            check(cli.publishKeybindsRegion(mkb1) && cli.hasKeybindsRegion(), "publishKeybindsRegion succeeds with CAP_INPUT");
            check(cli.publishKeybindState(mks, 0, mksLen), "publishKeybindState succeeds with CAP_INPUT");
            cli.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_INPUT_WRITE);
            cli.syncHooksMask();
            check(cli.isKeybindMirrorActive() && cli.isKeybindWriteActive(), "CAP_INPUT_WRITE enables mirror and write");
            check(cli.keybindActionRing() != null, "keybindActionRing allocates on client");
        } finally {
            cli.shutdown();
        }
        HostCoreRuntime srv = new HostCoreRuntime(new MockBackend(), gd, HostAbi.MC_26_4_1, true, false, true);
        try {
            srv.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) (HostAbi.CAP_INPUT | HostAbi.CAP_INPUT_WRITE));
            srv.syncHooksMask();
            check(!srv.isKeybindMirrorActive() && !srv.isKeybindWriteActive(), "dedicated server disables keybind mirror/write");
            check(!srv.publishKeybindsRegion(mkb1), "dedicated server rejects publishKeybindsRegion");
            check(srv.keybindActionRing() == null, "dedicated server returns null keybindActionRing");
        } finally {
            srv.shutdown();
        }
    }

    public static final class FakeFontId {
        public final String full;
        private FakeFontId(String full) { this.full = full; }
        public static FakeFontId fromNamespaceAndPath(String ns, String path) { return new FakeFontId(ns + ":" + path); }
    }

    public static final class FakeFontResource {
        private final byte[] data;
        public FakeFontResource(byte[] data) { this.data = data; }
        public InputStream open() { return new ByteArrayInputStream(data); }
    }

    public static final class FakeFontResourceManager {
        public final Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        public Optional<FakeFontResource> getResource(FakeFontId id) {
            byte[] d = id == null ? null : entries.get(id.full);
            return d == null ? Optional.<FakeFontResource>empty() : Optional.of(new FakeFontResource(d));
        }
    }

    public static final class FakeMcClient {
        private final FakeFontResourceManager rm;
        public FakeMcClient(FakeFontResourceManager rm) { this.rm = rm; }
        public FakeFontResourceManager getResourceManager() { return rm; }
    }

    public static final class FakeVcatLoc {
        private final String ns, path;
        public FakeVcatLoc(String ns, String path) { this.ns = ns; this.path = path; }
        public String ns() { return ns; }
        public String path() { return path; }
    }

    public static final class FakeVcatKey {
        private final FakeVcatLoc loc;
        public FakeVcatKey(String path) { this.loc = new FakeVcatLoc("minecraft", path); }
        public FakeVcatLoc loc() { return loc; }
    }

    public static final class FakeVcatComp {
        private final String text;
        public FakeVcatComp(String text) { this.text = text; }
        public String str() { return text; }
    }

    public static final class FakeVcatStack {
        private final FakeVcatItem item;
        public FakeVcatStack(FakeVcatItem item) { this.item = item; }
        public FakeVcatItem item() { return item; }
        public int maxStack() { return item.maxStack; }
        public int maxDmg() { return 0; }
    }

    public static final class FakeVcatItem {
        final int maxStack;
        final String name;
        public FakeVcatItem(int maxStack, String name) { this.maxStack = maxStack; this.name = name; }
        public int maxStack() { return maxStack; }
        public FakeVcatStack defStack() { return new FakeVcatStack(this); }
        public FakeVcatComp desc() { return new FakeVcatComp(name); }
    }

    public static final class FakeVcatFluid {
        final String name;
        public FakeVcatFluid(String name) { this.name = name; }
        public FakeVcatComp desc() { return new FakeVcatComp(name); }
    }

    public static final class FakeVcatReg<T> implements Iterable<T> {
        private final FakeVcatKey key;
        private final LinkedHashMap<FakeVcatLoc, T> map = new LinkedHashMap<FakeVcatLoc, T>();
        public FakeVcatReg(String path) { this.key = new FakeVcatKey(path); }
        public void add(String ns, String path, T val) { map.put(new FakeVcatLoc(ns, path), val); }
        public FakeVcatKey regKey() { return key; }
        public Set<FakeVcatLoc> keys() { return map.keySet(); }
        public Object getVal(FakeVcatLoc loc) { return map.get(loc); }
        @Override public Iterator<T> iterator() { return map.values().iterator(); }
    }

    public static final class FakeVcatBuiltIn {
        public static FakeVcatReg<FakeVcatItem> ITEMS;
        public static FakeVcatReg<FakeVcatFluid> FLUIDS;
    }

    private static byte[] buildMcnt(String[] ids) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[ids.length];
        int[] lens = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itemOff = poolOff + poolBytes.length;
        int total = itemOff + ids.length * ItemDef88.STRIDE;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolBytes.length);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, itemOff);
        Xxh64.putLe32(raw, dirBase + 4, ids.length);
        Xxh64.putLe32(raw, dirBase + 8, ItemDef88.STRIDE);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        for (int i = 0; i < ids.length; i++) {
            ItemDef88 def = new ItemDef88(
                i, ids[i], Xxh64.hash(ids[i]), offs[i], lens[i],
                64, 0, 0, ItemDef88.RARITY_COMMON, ItemDef88.ITEM_PLAIN,
                0, ItemDef88.ARMOR_NONE, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0
            );
            def.encodeRecord(raw, itemOff + i * ItemDef88.STRIDE);
        }
        return raw;
    }

    private static byte[] buildClotWithMcnt(byte[] mcnt) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int offGran = out.size() >>> 6;
        out.write(mcnt);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, HostCoreRuntime.SECT_CONTENT_DEFS + 1);
        int base = HostCoreRuntime.CLOT_HEADER_BYTES + HostCoreRuntime.SECT_CONTENT_DEFS * 16;
        Xxh64.putLe32(img, base, offGran);
        Xxh64.putLe32(img, base + 4, 1);
        HostCoreRuntime.putLe64(img, base + 8, mcnt.length);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static void pad64(ByteArrayOutputStream out) {
        int rem = out.size() & 63;
        if (rem != 0) {
            byte[] zeros = new byte[64 - rem];
            out.write(zeros, 0, zeros.length);
        }
    }

    private static final class Rec {
        final long hash;
        final byte[] key, name, desc;
        final int flags;
        Rec(long hash, byte[] key, byte[] name, byte[] desc, int flags) {
            this.hash = hash; this.key = key; this.name = name; this.desc = desc; this.flags = flags;
        }
    }

    public static final class V11Gs17 { public boolean hideGUI; public int guiScale = 1; }
    public static final class V11Prov17 { public int dimensionId = 0; }
    public static final class V11World17 {
        public final V11Prov17 provider = new V11Prov17();
        public final boolean isRemote = false;
        public final List<Object> spawned = new ArrayList<Object>();
        public boolean spawnEntityInWorld(Object e) { spawned.add(e); return true; }
    }
    public static final class V11Chunk17 {
        public final V11World17 worldObj;
        public final int xPosition;
        public final int zPosition;
        public final Object[] storageArrays = new Object[16];
        public int storageReads;
        public V11Chunk17(V11World17 w, int cx, int cz) { this.worldObj = w; this.xPosition = cx; this.zPosition = cz; }
        public Object[] getBlockStorageArray() { storageReads++; return storageArrays; }
    }
    public static final class V11Net17 {
        public double x, y, z; public float yaw, pitch; public int calls;
        public void setPlayerLocation(double x, double y, double z, float yaw, float pitch) {
            this.x = x; this.y = y; this.z = z; this.yaw = yaw; this.pitch = pitch; this.calls++;
        }
    }
    public static final class V11Player17 {
        public final V11World17 worldObj;
        public final V11Net17 playerNetServerHandler = new V11Net17();
        public V11Player17(V11World17 w) { this.worldObj = w; }
        public int getEntityId() { return 7; }
    }
    public static final class V11Cfg17 { public final List<Object> playerEntityList = new ArrayList<Object>(); }
    public static final class V11Srv17 {
        public final V11Cfg17 cfg = new V11Cfg17();
        public V11World17 ow;
        public V11Cfg17 getConfigurationManager() { return cfg; }
        public V11World17 worldServerForDimension(int d) { return d == 0 ? ow : null; }
    }
    public static final class V11Item17 {}
    public static final class V11Stack17 {
        public int stackSize; public int damage; public final V11Item17 item;
        public V11Stack17(V11Item17 item, int count, int dmg) { this.item = item; this.stackSize = count; this.damage = dmg; }
        public V11Stack17(V11Item17 item, int count) { this(item, count, 0); }
        public int getMaxStackSize() { return 64; }
    }
    public static final class V11EntityItem17 {
        public final V11Stack17 stack; public int delayBeforeCanPickup;
        public double motionX, motionY, motionZ;
        public V11EntityItem17(V11World17 w, double x, double y, double z, V11Stack17 s) { this.stack = s; }
    }

    private static final class HeapRegion implements OffHeapRegion {
        private volatile long addr;
        private final byte[] data;
        private final ByteBuffer buf;
        HeapRegion(long addr, int size) {
            this.addr = addr;
            this.data = new byte[size];
            this.buf = ByteBuffer.wrap(this.data).order(ByteOrder.LITTLE_ENDIAN);
        }
        @Override public long address() { return addr; }
        @Override public long byteSize() { return data.length; }
        @Override public synchronized byte getByte(long o) { return buf.get((int) o); }
        @Override public synchronized short getShort(long o) { return buf.getShort((int) o); }
        @Override public synchronized int getInt(long o) { return buf.getInt((int) o); }
        @Override public synchronized long getLong(long o) { return buf.getLong((int) o); }
        @Override public synchronized float getFloat(long o) { return buf.getFloat((int) o); }
        @Override public synchronized double getDouble(long o) { return buf.getDouble((int) o); }
        @Override public synchronized void putByte(long o, byte v) { buf.put((int) o, v); }
        @Override public synchronized void putShort(long o, short v) { buf.putShort((int) o, v); }
        @Override public synchronized void putInt(long o, int v) { buf.putInt((int) o, v); }
        @Override public synchronized void putLong(long o, long v) { buf.putLong((int) o, v); }
        @Override public synchronized void putFloat(long o, float v) { buf.putFloat((int) o, v); }
        @Override public synchronized void putDouble(long o, double v) { buf.putDouble((int) o, v); }
        @Override public synchronized void getBytes(long o, byte[] dst, int dOff, int len) { System.arraycopy(data, (int) o, dst, dOff, len); }
        @Override public synchronized void putBytes(long o, byte[] src, int sOff, int len) { System.arraycopy(src, sOff, data, (int) o, len); }
        @Override public synchronized long loadLongAcquire(long o) { return buf.getLong((int) o); }
        @Override public synchronized void storeLongRelease(long o, long v) { buf.putLong((int) o, v); }
        @Override public synchronized void fillZero(long o, long len) { Arrays.fill(data, (int) o, (int) (o + len), (byte) 0); }
    }

    private static final class MockBackend implements NativeBackend {
        private long nextAddr = 0x20000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        final Map<String, String> configs = Collections.synchronizedMap(new LinkedHashMap<String, String>());
        final Map<String, byte[]> configBytes = Collections.synchronizedMap(new LinkedHashMap<String, byte[]>());
        final Map<Long, String> mappedClots = Collections.synchronizedMap(new LinkedHashMap<Long, String>());
        final List<String> configOrder = new CopyOnWriteArrayList<String>();
        final List<Long> dispatchedHooks = new CopyOnWriteArrayList<Long>();
        final AtomicInteger setConfigCalls = new AtomicInteger();
        final AtomicInteger lastTrapCalls = new AtomicInteger();
        final AtomicInteger pollControlCalls = new AtomicInteger();
        volatile int nextDispatchRc;
        volatile int nextTrapCode;
        volatile long hooksMask;
        volatile boolean bound = true;
        volatile byte[] shaderStateResponse;
        final AtomicInteger shaderStateQueries = new AtomicInteger();
        volatile byte[] shaderStageFbosResponse;
        final AtomicInteger shaderStageFbosQueries = new AtomicInteger();
        volatile byte[] shaderPackMetaResponse;
        final AtomicInteger shaderPackMetaQueries = new AtomicInteger();
        volatile byte[] agentProbeBlocksResponse;
        volatile long agentProbeBlocksOverrideStatus = Long.MIN_VALUE;
        final AtomicInteger agentProbeBlocksQueries = new AtomicInteger();
        volatile byte[] agentDigTargetResponse;
        volatile long agentDigTargetOverrideStatus = Long.MIN_VALUE;
        final AtomicInteger agentDigTargetQueries = new AtomicInteger();
        volatile byte[] agentAssetReloadResponse;
        final AtomicInteger agentAssetReloadQueries = new AtomicInteger();
        volatile byte[] shaderBlockEntityLutResponse;
        volatile long shaderBlockEntityLutOverrideProbe = Long.MIN_VALUE;
        final AtomicInteger shaderBlockEntityLutProbeQueries = new AtomicInteger();
        final AtomicInteger shaderBlockEntityLutCopyQueries = new AtomicInteger();
        volatile RuntimeException dispatchThrow;
        volatile byte[] clotSectionResponse;
        volatile String rejectConfigKey;
        volatile int rejectConfigRc = -2;
        volatile Runnable onDispatch;
        volatile java.util.function.LongBinaryOperator onDispatchHook;
        volatile Runnable onInit;
        volatile int nextInitRc;
        volatile HostSyncCallHandler boundSyncHandler;
        volatile Runnable onMmapClot;
        volatile Runnable onPollControl;
        volatile Runnable onShutdown;
        volatile Runnable onSetConfig;
        volatile boolean verifiesDigest;
        volatile java.util.function.IntFunction<ClotSlotView> clotViewSupplier;
        final AtomicInteger sessionStateInFlight = new AtomicInteger();
        final AtomicInteger sessionStateMaxInFlight = new AtomicInteger();

        @Override public String backendName() { return "mock"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { bound = true; return true; }
        @Override public boolean isBound() { return bound; }
        @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
            long rem = nextAddr % align;
            if (rem != 0L) nextAddr += (align - rem);
            long addr = nextAddr;
            nextAddr += ((bytes + align - 1L) / align) * align;
            HeapRegion r = new HeapRegion(addr, (int) bytes);
            regions.put(Long.valueOf(addr), r);
            return r;
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public synchronized int init(long frameAddr, long glLoaderAddr) {
            HeapRegion f = regions.get(Long.valueOf(frameAddr));
            if (f != null && hooksMask != 0L) {
                f.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask);
            }
            Runnable cb = onInit;
            if (cb != null) {
                cb.run();
            }
            return nextInitRc;
        }
        @Override public long bindHostSyncCall(HostSyncCallHandler handler) {
            this.boundSyncHandler = handler;
            return handler != null ? 0x51C0_0000L : 0L;
        }
        @Override public void shutdown() {
            Runnable cb = onShutdown;
            if (cb != null) {
                cb.run();
            }
        }
        @Override public boolean verifiesClotDigest() { return verifiesDigest; }
        @Override public ClotSlotView openClotSlotView(int slot) {
            java.util.function.IntFunction<ClotSlotView> fn = clotViewSupplier;
            return fn != null ? fn.apply(slot) : null;
        }
        synchronized HeapRegion regionAt(long addr) {
            return regions.get(Long.valueOf(addr));
        }
        @Override public int dispatch(long frameAddr, long hookBit) {
            dispatchedHooks.add(Long.valueOf(hookBit));
            java.util.function.LongBinaryOperator hcb = onDispatchHook;
            int hookRc = 0;
            if (hcb != null) {
                hookRc = (int) hcb.applyAsLong(frameAddr, hookBit);
            }
            Runnable cb = onDispatch;
            if (cb != null) {
                cb.run();
            }
            RuntimeException ex = dispatchThrow;
            if (ex != null) {
                throw ex;
            }
            return hcb != null ? hookRc : nextDispatchRc;
        }
        @Override public int pollControl(long frameAddr) {
            pollControlCalls.incrementAndGet();
            Runnable cb = onPollControl;
            if (cb != null) {
                cb.run();
            }
            return 0;
        }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) {
            mappedClots.put(Long.valueOf(slot), clotPath);
            Runnable cb = onMmapClot;
            if (cb != null) {
                cb.run();
            }
            return 4096L;
        }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) {
            Runnable sc = onSetConfig;
            if (sc != null) {
                sc.run();
            }
            boolean isSession = HostCoreRuntime.CTL_SESSION_STATE.equals(key);
            if (isSession) {
                int cur = sessionStateInFlight.incrementAndGet();
                sessionStateMaxInFlight.accumulateAndGet(cur, Math::max);
            }
            try {
                setConfigCalls.incrementAndGet();
                configOrder.add(key);
                String rk = rejectConfigKey;
                if (rk != null && rk.equals(key)) {
                    return rejectConfigRc;
                }
                configs.put(key, val);
                return 0;
            } finally {
                if (isSession) {
                    sessionStateInFlight.decrementAndGet();
                }
            }
        }
        @Override public int setConfigBytes(long flags, String key, byte[] val) {
            setConfigCalls.incrementAndGet();
            configOrder.add(key);
            String rk = rejectConfigKey;
            if (rk != null && rk.equals(key)) {
                return rejectConfigRc;
            }
            configBytes.put(key, val == null ? new byte[0] : val.clone());
            return 0;
        }
        @Override public synchronized long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= 8L) {
                    dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                }
                return 8L;
            }
            if (kind == HostAbi.QUERY_CLOT_SECTION && arg == HostCoreRuntime.SECT_RECIPE_GRAPH) {
                byte[] resp = clotSectionResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_STATE) {
                shaderStateQueries.incrementAndGet();
                byte[] resp = shaderStateResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_STAGE_FBOS) {
                shaderStageFbosQueries.incrementAndGet();
                byte[] resp = shaderStageFbosResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostCoreRuntime.QUERY_AGENT_ASSET_RELOAD) {
                agentAssetReloadQueries.incrementAndGet();
                byte[] resp = agentAssetReloadResponse;
                if (resp == null) {
                    return 0L;
                }
                if (outAddr != 0L && outCap >= resp.length) {
                    HeapRegion dst = regions.get(Long.valueOf(outAddr));
                    if (dst != null) {
                        dst.putBytes(0L, resp, 0, resp.length);
                        agentAssetReloadResponse = null;
                    }
                }
                return resp.length;
            }
            if (kind == HostCoreRuntime.QUERY_AGENT_PROBE_BLOCKS) {
                agentProbeBlocksQueries.incrementAndGet();
                long ov = agentProbeBlocksOverrideStatus;
                if (ov != Long.MIN_VALUE) {
                    return ov;
                }
                byte[] resp = agentProbeBlocksResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostCoreRuntime.QUERY_AGENT_DIG_TARGET) {
                agentDigTargetQueries.incrementAndGet();
                long ov = agentDigTargetOverrideStatus;
                if (ov != Long.MIN_VALUE) {
                    return ov;
                }
                byte[] resp = agentDigTargetResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_PACK_META) {
                shaderPackMetaQueries.incrementAndGet();
                byte[] resp = shaderPackMetaResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_BLOCK_ENTITY_LUT) {
                long overrideProbe = shaderBlockEntityLutOverrideProbe;
                if (outAddr == 0L && outCap == 0L) {
                    shaderBlockEntityLutProbeQueries.incrementAndGet();
                    if (overrideProbe != Long.MIN_VALUE) {
                        return overrideProbe;
                    }
                    byte[] resp = shaderBlockEntityLutResponse;
                    return resp == null ? 0L : resp.length;
                }
                shaderBlockEntityLutCopyQueries.incrementAndGet();
                byte[] resp = shaderBlockEntityLutResponse;
                if (resp == null) {
                    return 0L;
                }
                if (outCap < resp.length) {
                    return resp.length;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() {
            lastTrapCalls.incrementAndGet();
            return nextTrapCode;
        }
        @Override public void releaseFence() {}
        @Override public void acquireFence() {}
        @Override public long loadLongAcquire(long addr) { return 0L; }
        @Override public void storeLongRelease(long addr, long value) {}
    }

    private static boolean hasDiag(HostDiagRing ring, HostDiagRing.Severity sev, String code) {
        for (HostDiagRing.Entry e : ring.snapshot()) {
            if (e.severity() == sev && code.equals(e.code())) {
                return true;
            }
        }
        return false;
    }

    private static int countDiag(HostDiagRing ring, String code) {
        int count = 0;
        for (HostDiagRing.Entry e : ring.snapshot()) {
            if (code.equals(e.code())) {
                count++;
            }
        }
        return count;
    }

    private static void expectIllegalArg(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError("FAIL: " + msg + " (expected IllegalArgumentException)");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void checkEq(int expected, int actual, String msg) {
        if (expected != actual) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }

    private static void checkEq(float expected, float actual, String msg) {
        if (Float.compare(expected, actual) != 0) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }

    private static void checkEq(long expected, long actual, String msg) {
        if (expected != actual) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }

    private static void checkEq(String expected, String actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " expected='" + expected + "' actual='" + actual + "'");
        }
        passed++;
    }

    // -------------------------------------------------------------------------
    // 10. V13: VesselRuntime lifecycle, HOOK_WORLD_GBUFFER, font include, JEI & PacketArena
    // -------------------------------------------------------------------------

    private static int countHook(MockBackend b, long hookBit) {
        int n = 0;
        for (int i = 0; i < b.dispatchedHooks.size(); i++) {
            if (b.dispatchedHooks.get(i).longValue() == hookBit) {
                n++;
            }
        }
        return n;
    }

    private static void testServerTickUpdatesWallTimeAndRespectsStepMode(Path tmp) throws Exception {
        HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("srv-wall-time"), HostAbi.MC_1_21_1, true, false, true);
        try {
            rt.init(0L);
            checkEq(0L, rt.hostFrame().getLong(HostAbi.HF_WALL_TIME_NS), "HF_WALL_TIME_NS starts at 0 before first server tick");
            long tBefore = System.nanoTime();
            int spins = 0;
            while (System.nanoTime() == tBefore && spins < 10_000_000) {
                spins++;
                Thread.yield();
            }
            rt.onServerTick();
            long t1 = rt.hostFrame().getLong(HostAbi.HF_WALL_TIME_NS);
            check(t1 > 0L, "dedicated server onServerTick populates HF_WALL_TIME_NS");
            long tMid = System.nanoTime();
            spins = 0;
            while (System.nanoTime() == tMid && spins < 10_000_000) {
                spins++;
                Thread.yield();
            }
            rt.onServerTick();
            long t2 = rt.hostFrame().getLong(HostAbi.HF_WALL_TIME_NS);
            check(t2 > t1, "dedicated server onServerTick advances HF_WALL_TIME_NS across ticks");

            rt.hostFrame().putInt(HostAbi.HF_CLOCK_MODE, HostAbi.CLOCK_MODE_STEP);
            rt.hostFrame().putLong(HostAbi.HF_WALL_TIME_NS, 42_000_000L);
            rt.onServerTick();
            checkEq(42_000_000L, rt.hostFrame().getLong(HostAbi.HF_WALL_TIME_NS),
                "onServerTick preserves HF_WALL_TIME_NS in CLOCK_MODE_STEP");
        } finally {
            rt.shutdown();
        }
    }

    private static byte[] buildSignedMrcpSingleShaped(int recipeId, long plankHash, long stickHash) {
        int recOff = 128;
        int outOff = 192;
        int patOff = 256;
        int total = 384;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x3243524D);
        bb.putInt(4, 2);
        bb.putInt(8, 1);
        bb.putInt(12, 1);
        bb.putLong(16, total);
        bb.putInt(24, 0);
        bb.putInt(28, 1);
        bb.putInt(32, recOff);
        bb.putInt(36, 0);
        bb.putInt(40, outOff);
        bb.putInt(44, patOff);
        bb.putInt(48, 1);
        bb.putInt(recOff, recipeId);
        buf[recOff + 14] = 0; // shaped
        bb.putShort(recOff + 38, (short) 1);
        bb.putInt(recOff + 40, 0);
        bb.putInt(recOff + 44, 0);
        bb.putLong(outOff, stickHash);
        bb.putLong(outOff + 8, 4L);
        buf[patOff] = 1;
        buf[patOff + 1] = 2;
        bb.putLong(patOff + 8, plankHash);
        bb.putLong(patOff + 16, plankHash);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(buf, 0, 96);
        h.update(buf, 128, total - 128);
        System.arraycopy(h.digest(), 0, buf, 96, Blake3.DIGEST_LEN);
        return buf;
    }

    private static byte[] buildCompactMrcpSingleShapeless(long idHash, long itemHash) {
        // 64 hdr + 56 rec + 8 slot + 16 atom + 16 out + 0 shaped + 4 okOff + 4 ikOff = 168 bytes
        int total = 168;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x3243524D);
        bb.putInt(4, 2);
        bb.putInt(8, 1); // rn
        bb.putInt(12, 1); // sln
        bb.putInt(16, 1); // an
        bb.putInt(20, 1); // on
        bb.putInt(24, 0); // shn
        bb.putInt(56, 64); // recipesOff
        bb.putInt(60, total); // payloadOff
        int ro = 64;
        bb.putLong(ro, idHash);
        bb.putLong(ro + 8, Xxh64.hash("minecraft:crafting_shapeless"));
        bb.putInt(ro + 16, 0); // inOff
        bb.putInt(ro + 20, 0); // outOff
        bb.putInt(ro + 24, 0xFFFFFFFF); // shapedIdx
        buf[ro + 48] = 1; // shapeless
        buf[ro + 49] = 1; // inLen
        buf[ro + 50] = 1; // outLen
        int so = ro + 56;
        bb.putInt(so, 0); // atomOff
        bb.putShort(so + 4, (short) 1); // atomLen
        buf[so + 6] = 0; // slotIdx
        int ao = so + 8;
        bb.putLong(ao, itemHash);
        buf[ao + 8] = 0; // item atom
        bb.putInt(ao + 12, 2); // count
        int oo = ao + 16;
        bb.putLong(oo, itemHash);
        bb.putInt(oo + 8, 1);
        buf[oo + 14] = 0;
        return buf;
    }

    private static byte[] buildClotWithSection(int sectionId, byte[] payload) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int offGran = out.size() >>> 6;
        out.write(payload);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, sectionId + 1);
        int base = HostCoreRuntime.CLOT_HEADER_BYTES + sectionId * 16;
        Xxh64.putLe32(img, base, offGran);
        Xxh64.putLe32(img, base + 4, 1);
        HostCoreRuntime.putLe64(img, base + 8, payload.length);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static byte[] buildCompactMrcpInvalidSecondRecipe(long firstIdHash, long itemHash) {
        // 64 hdr + 2*56 rec + 8 slot + 16 atom + 16 out + 0 shaped + 4 okOff + 4 ikOff = 224 bytes
        int total = 224;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x3243524D);
        bb.putInt(4, 2);
        bb.putInt(8, 2); // rn = 2
        bb.putInt(12, 1); // sln = 1
        bb.putInt(16, 1); // an = 1
        bb.putInt(20, 1); // on = 1
        bb.putInt(24, 0); // shn = 0
        bb.putInt(56, 64); // recipesOff
        bb.putInt(60, total); // payloadOff
        int r0 = 64;
        bb.putLong(r0, firstIdHash);
        bb.putLong(r0 + 8, Xxh64.hash("minecraft:crafting_shapeless"));
        bb.putInt(r0 + 16, 0);
        bb.putInt(r0 + 20, 0);
        bb.putInt(r0 + 24, 0xFFFFFFFF);
        buf[r0 + 48] = 1;
        buf[r0 + 49] = 1;
        buf[r0 + 50] = 1;
        int r1 = 64 + 56;
        bb.putLong(r1, Xxh64.hash("bad:second"));
        bb.putLong(r1 + 8, Xxh64.hash("minecraft:crafting_shapeless"));
        bb.putInt(r1 + 16, 99); // OOB inOff triggers IllegalArgumentException on 2nd recipe
        bb.putInt(r1 + 20, 0);
        bb.putInt(r1 + 24, 0xFFFFFFFF);
        buf[r1 + 48] = 1;
        buf[r1 + 49] = 1;
        buf[r1 + 50] = 1;
        int so = 64 + 112;
        bb.putInt(so, 0);
        bb.putShort(so + 4, (short) 1);
        buf[so + 6] = 0;
        int ao = so + 8;
        bb.putLong(ao, itemHash);
        buf[ao + 8] = 0;
        bb.putInt(ao + 12, 3);
        int oo = ao + 16;
        bb.putLong(oo, itemHash);
        bb.putInt(oo + 8, 1);
        return buf;
    }

    private static byte[] encodeStageFbos(int[] fbos) {
        byte[] raw = new byte[HostAbi.SHADER_STAGE_FBOS_BYTES];
        for (int i = 0; i < HostAbi.SHADER_STAGE_FBOS_COUNT; i++) {
            Xxh64.putLe32(raw, i * 4, (fbos != null && i < fbos.length) ? fbos[i] : 0);
        }
        return raw;
    }

    private static byte[] buildMcntWithEffects(String[] ids, long[] hashes) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[ids.length];
        int[] lens = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = McntDefs.MCNT_HEADER_AND_DIR_BYTES;
        int effOff = poolOff + poolBytes.length;
        int total = effOff + ids.length * McntDefs.STRIDE_EFFECT;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, McntDefs.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, McntDefs.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, McntDefs.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolBytes.length);
        int dirBase = McntDefs.MCNT_HEADER_BYTES
            + McntDefs.TBL_EFFECT * McntDefs.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, effOff);
        Xxh64.putLe32(raw, dirBase + 4, ids.length);
        Xxh64.putLe32(raw, dirBase + 8, McntDefs.STRIDE_EFFECT);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        for (int i = 0; i < ids.length; i++) {
            int at = effOff + i * McntDefs.STRIDE_EFFECT;
            HostCoreRuntime.putLe64(raw, at, hashes[i]);
            Xxh64.putLe32(raw, at + 8, offs[i]);
            Xxh64.putLe32(raw, at + 12, lens[i]);
            Xxh64.putLe32(raw, at + 16, 0xFF3366FF);
            raw[at + 20] = 0;
            raw[at + 21] = 0;
            Xxh64.putLe32(raw, at + 24, 20);
        }
        return raw;
    }

    public static final class FakeLevelRenderer21 {
        public int rebuilds;
        public boolean shouldThrow;

        public void f() {
            if (shouldThrow) {
                throw new IllegalStateException("boom");
            }
            rebuilds++;
        }
    }

    public static final class FakeMc21 {
        public Object r;
        public final FakeLevelRenderer21 f = new FakeLevelRenderer21();
    }

    public static final class FakeRenderGlobal17 {
        public int rebuilds;

        public void a() {
            rebuilds++;
        }
    }

    public static final class FakeMc17 {
        public Object f;
        public final FakeRenderGlobal17 g = new FakeRenderGlobal17();
    }

    private static void testTrackV4TerrainHelpersAndFogEncoding(Path tmp) throws Exception {
        checkEq(0x1F3L, HostAbi.HF_TERRAIN_REQ_PASS_MASK, "HF_TERRAIN_REQ_PASS_MASK == 0x1F3");
        checkEq(0xCE0L, HostAbi.HF_UBO + HostCoreRuntime.UBO_EXTRA_TERRAIN_FOG_COLOR, "fog color at 0xCE0");
        checkEq(0xCF0L, HostAbi.HF_UBO + HostCoreRuntime.UBO_EXTRA_TERRAIN_FOG_RANGE, "fog range at 0xCF0");
        MockBackend b = new MockBackend();
        b.hooksMask = 0L;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v4-rt"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.init(1L);
            check(!rt.isTerrainDrawActive(), "isTerrainDrawActive false when bit 41 clear");
            check(!rt.isTerrainIngestActive(), "isTerrainIngestActive false when hooks and caps clear");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
            rt.syncHooksMask();
            check(rt.isTerrainIngestActive(), "isTerrainIngestActive true when CAP_WORLD_READ set");
            check(!rt.isTerrainDrawActive(), "isTerrainDrawActive stays false with only CAP_WORLD_READ");
            check(rt.isEntityMirrorActive(), "isEntityMirrorActive true when CAP_WORLD_READ set");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_WRITE);
            rt.syncHooksMask();
            check(!rt.isTerrainIngestActive(), "isTerrainIngestActive false with only CAP_WORLD_WRITE");
            check(rt.isEntityMirrorActive(), "isEntityMirrorActive true when CAP_WORLD_WRITE set");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, 0);
            long perfOnly = HostAbi.HOOK_TERRAIN_REBUILD | HostAbi.HOOK_TERRAIN_DRAW
                | HostAbi.HOOK_ENTITY_CULL | HostAbi.HOOK_HUD_CACHE | HostAbi.HOOK_STATE_DEDUP;
            rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, perfOnly);
            rt.syncHooksMask();
            check(!rt.isTerrainIngestActive(), "isTerrainIngestActive false for perf hooks without CAP_WORLD_READ");
            check(!rt.isEntityMirrorActive(), "isEntityMirrorActive false for perf hooks without world caps");
            check(!rt.isRenderFrameActive(), "isRenderFrameActive false for tick-dispatched perf hooks 40..44");
            rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_TERRAIN_DRAW);
            rt.syncHooksMask();
            check(rt.isTerrainDrawActive(), "isTerrainDrawActive true when bit 41 set");

            OffHeapRegion hf = rt.hostFrame();
            hf.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, 0);
            check(!HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw fails open when draw mask is 0");
            hf.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, HostAbi.TERRAIN_PASS_BIT_SOLID);
            check(!HostCoreRuntime.didTerrainPassDraw(hf, 0, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw fails open without OUT_CANCEL_EVENT");
            check(HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw true on matching bit + OUT_CANCEL_EVENT");
            check(!HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_TRANSLUCENT),
                "didTerrainPassDraw false when requested layer bit is absent");
            check(HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT,
                HostAbi.TERRAIN_PASS_BIT_SOLID | HostAbi.TERRAIN_PASS_BIT_CUTOUT_MIPPED | HostAbi.TERRAIN_PASS_BIT_CUTOUT),
                "didTerrainPassDraw true for 26.1.2 OPAQUE group when Solid drew");
            check(!HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, 0),
                "didTerrainPassDraw false for passBit 0");
            check(!HostCoreRuntime.didTerrainPassDraw(null, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw false for null frame");

            HostCoreRuntime.writeTerrainFogParams(hf, -0.5f, 0.25f, 1.8f, 0.9f, 16.0f, 192.0f,
                HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, true);
            checkEq(0.0f, hf.getFloat(0xCE0L), "fog r clamped to 0");
            checkEq(0.25f, hf.getFloat(0xCE4L), "fog g written");
            checkEq(1.0f, hf.getFloat(0xCE8L), "fog b clamped to 1");
            checkEq(0.9f, hf.getFloat(0xCECL), "fog a written");
            checkEq(16.0f, hf.getFloat(0xCF0L), "fog start written");
            checkEq(192.0f, hf.getFloat(0xCF4L), "fog end written");
            checkEq(HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, hf.getInt(0xCF8L), "fog shape cylindrical");
            checkEq(1, hf.getInt(0xCFCL), "fog valid = 1");

            HostCoreRuntime.writeTerrainFogParams(hf, 0.1f, 0.2f, 0.3f, 1.0f, -8.0f, 64.0f, 99, true);
            checkEq(HostCoreRuntime.TERRAIN_FOG_SHAPE_SPHERICAL, hf.getInt(0xCF8L), "unknown fog shape normalizes spherical");
            checkEq(1, hf.getInt(0xCFCL), "fog valid = 1 for spherical");

            HostCoreRuntime.writeTerrainFogParams(hf, Float.NaN, 0.2f, 0.3f, 1.0f, 1.0f, 10.0f,
                HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, true);
            checkEq(0, hf.getInt(0xCFCL), "NaN fog clears valid = 0");
            checkEq(0.0f, hf.getFloat(0xCE4L), "NaN fog clears color");
            HostCoreRuntime.writeTerrainFogParams(hf, 0.1f, 0.2f, 0.3f, 1.0f, 1.0f, 10.0f,
                HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, false);
            checkEq(0, hf.getInt(0xCFCL), "valid=false clears valid = 0");
            HostCoreRuntime.writeTerrainFogParams(null, 0.1f, 0.2f, 0.3f, 1.0f, 1.0f, 10.0f, 0, true);
        } finally {
            rt.shutdown();
        }
    }

    private static void testIssues20And21S2cPollVanillaEffectsAndWarnOnce(Path tmp) throws Exception {
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_NET_S2C;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("i2021-sp"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.init(0L);
            OffHeapRegion arena = rt.packetArena();
            check(arena != null, "i20: packetArena allocated");
            checkEq(0, countHook(b, HostAbi.HOOK_NET_S2C), "i20: no dispatch when S2C ring empty");
            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(0, countHook(b, HostAbi.HOOK_NET_S2C), "i20: client tick idle on empty S2C ring");

            // Push packet 1 directly to PACKET_S2C_OFF without setting pendingS2cNotify.
            long ch = Xxh64.hash("demo:sp_raw");
            long base0 = HostAbi.PACKET_S2C_OFF + HostAbi.RING_DATA_OFF;
            arena.putLong(base0, ch);
            arena.putInt(base0 + 8L, 0);
            arena.putInt(base0 + 12L, 3);
            arena.putBytes(base0 + HostAbi.PACKET_HEADER_BYTES, new byte[] { 1, 2, 3 }, 0, 3);
            long step = HostAbi.PACKET_HEADER_BYTES + 8L;
            arena.storeLongRelease(HostAbi.PACKET_S2C_OFF + HostAbi.RING_WRITE_OFF, step);

            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(1, countHook(b, HostAbi.HOOK_NET_S2C), "i20: raw S2C write triggers HOOK_NET_S2C on client tick");
            rt.onFrameBegin();
            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(1, countHook(b, HostAbi.HOOK_NET_S2C), "i20: unread S2C packet does not spin HOOK_NET_S2C");

            // Push packet 2 directly to PACKET_S2C_OFF; fires again on next frame.
            long base1 = base0 + step;
            arena.putLong(base1, ch);
            arena.putInt(base1 + 8L, 0);
            arena.putInt(base1 + 12L, 2);
            arena.putBytes(base1 + HostAbi.PACKET_HEADER_BYTES, new byte[] { 4, 5 }, 0, 2);
            arena.storeLongRelease(HostAbi.PACKET_S2C_OFF + HostAbi.RING_WRITE_OFF, step * 2L);
            rt.onFrameBegin();
            checkEq(2, countHook(b, HostAbi.HOOK_NET_S2C), "i20: second raw S2C write triggers HOOK_NET_S2C again");

            check(rt.popNetS2c("demo:sp_raw") != null, "i20: pop packet 1");
            check(rt.popNetS2c("demo:sp_raw") != null, "i20: pop packet 2");
            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(2, countHook(b, HostAbi.HOOK_NET_S2C), "i20: drained S2C ring does not fire");

            // Unhandled server and client opcodes warn once per opcode (suppressed == 0, not repeated).
            rt.setServerCommandListener(null);
            rt.setClientCommandListener(null);
            byte[] chat = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHAT, 0, new byte[] { 'h', 'i' }, 0, 2);
            byte[] exec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, new byte[] { 'o', 'k' }, 0, 2);
            rt.rings().serverCmd.tryPush(chat, 0, chat.length);
            rt.rings().serverCmd.tryPush(chat, 0, chat.length);
            rt.rings().serverCmd.tryPush(exec, 0, exec.length);
            rt.drainServerCommands();
            rt.rings().clientCmd.tryPush(chat, 0, chat.length);
            rt.rings().clientCmd.tryPush(chat, 0, chat.length);
            rt.drainClientCommands();

            int srvChatWarn = 0;
            int srvExecWarn = 0;
            int cliChatWarn = 0;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("CMD_SERVER_UNHANDLED".equals(e.code())) {
                    check(e.severity() == HostDiagRing.Severity.WARN, "i21: CMD_SERVER_UNHANDLED severity WARN");
                    checkEq(0L, e.suppressed(), "i21: CMD_SERVER_UNHANDLED logged once per opcode without repeat");
                    if (e.message().contains("opcode=" + HostAbi.CMD_CHAT)) {
                        check(e.message().contains("CMD_CHAT"), "i152: server unhandled includes CMD_CHAT name");
                        srvChatWarn++;
                    } else if (e.message().contains("opcode=" + HostAbi.CMD_EXEC)) {
                        check(e.message().contains("CMD_EXEC"), "i152: server unhandled includes CMD_EXEC name");
                        srvExecWarn++;
                    }
                } else if ("CMD_CLIENT_UNHANDLED".equals(e.code())) {
                    check(e.severity() == HostDiagRing.Severity.WARN, "i21: CMD_CLIENT_UNHANDLED severity WARN");
                    checkEq(0L, e.suppressed(), "i21: CMD_CLIENT_UNHANDLED logged once per opcode without repeat");
                    if (e.message().contains("opcode=" + HostAbi.CMD_CHAT)) {
                        check(e.message().contains("CMD_CHAT"), "i152: client unhandled includes CMD_CHAT name");
                        cliChatWarn++;
                    }
                }
            }
            checkEq(1, srvChatWarn, "i21: server CMD_CHAT unhandled warned once");
            checkEq(1, srvExecWarn, "i21: server CMD_EXEC unhandled warned once");
            checkEq(1, cliChatWarn, "i21: client CMD_CHAT unhandled warned once");

            // Client-only CMD_SYNTH_KEY is rejected on serverCmd with CMD_WRONG_DOMAIN and forwarded on clientCmd.
            final int[] srvSynthKeySeen = { 0 };
            final int[] cliSynthKeySeen = { 0 };
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int op, int fl, byte[] p, int off, int len) {
                    if (op == HostAbi.CMD_SYNTH_KEY) {
                        srvSynthKeySeen[0]++;
                    }
                    return true;
                }
            });
            rt.setClientCommandListener((op, fl, p, off, len) -> {
                if (op == HostAbi.CMD_SYNTH_KEY && len == HostAbi.CMD_SYNTH_KEY_BYTES) {
                    cliSynthKeySeen[0]++;
                    return true;
                }
                return false;
            });
            byte[] skPayload = new byte[HostAbi.CMD_SYNTH_KEY_BYTES];
            skPayload[0] = 69; // 'E'
            skPayload[4] = (byte) HostAbi.SYNTH_KEY_ACTION_DOWN;
            byte[] skRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SYNTH_KEY, 0, skPayload, 0, skPayload.length);
            check(rt.rings().serverCmd.tryPush(skRec, 0, skRec.length), "push CMD_SYNTH_KEY to serverCmd");
            rt.drainServerCommands();
            checkEq(0, srvSynthKeySeen[0], "CMD_SYNTH_KEY never forwarded to server listener");
            boolean sawWrongDomain = false;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("CMD_WRONG_DOMAIN".equals(e.code()) && e.message().contains("CMD_SYNTH_KEY")) {
                    sawWrongDomain = true;
                }
            }
            check(sawWrongDomain, "CMD_SYNTH_KEY on serverCmd logs CMD_WRONG_DOMAIN");
            check(rt.rings().clientCmd.tryPush(skRec, 0, skRec.length), "push CMD_SYNTH_KEY to clientCmd");
            rt.drainClientCommands();
            checkEq(1, cliSynthKeySeen[0], "CMD_SYNTH_KEY forwarded to client listener");

            // Server-only CMD_ENTITY_SYNC is rejected on clientCmd with CMD_WRONG_DOMAIN.
            final int[] cliEntitySyncSeen = { 0 };
            rt.setClientCommandListener((op, fl, p, off, len) -> {
                if (op == HostAbi.CMD_ENTITY_SYNC) {
                    cliEntitySyncSeen[0]++;
                    return true;
                }
                return false;
            });
            byte[] esPayload = new byte[28];
            esPayload[4] = 0x00;
            esPayload[5] = 0x08; // SYNC_ENTITY_VELOCITY
            byte[] esRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_ENTITY_SYNC, 0, esPayload, 0, esPayload.length);
            check(rt.rings().clientCmd.tryPush(esRec, 0, esRec.length), "push CMD_ENTITY_SYNC to clientCmd");
            rt.drainClientCommands();
            checkEq(0, cliEntitySyncSeen[0], "CMD_ENTITY_SYNC never forwarded to client listener");
            boolean sawEsWrongDomain = false;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("CMD_WRONG_DOMAIN".equals(e.code()) && e.message().contains("opcode=" + HostAbi.CMD_ENTITY_SYNC)) {
                    sawEsWrongDomain = true;
                }
            }
            check(sawEsWrongDomain, "CMD_ENTITY_SYNC on clientCmd logs CMD_WRONG_DOMAIN");

            // Server-only CMD_ACT accepts 96 B (legacy/untagged) and 120 B (tagged Act.dig),
            // rejects 95/97/119/121 B on serverCmd, and rejects both 96 B and 120 B on clientCmd.
            final List<Integer> srvActLens = new ArrayList<>();
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int op, int fl, byte[] p, int off, int len) {
                    if (op == HostAbi.CMD_ACT) {
                        srvActLens.add(len);
                        return true;
                    }
                    return false;
                }
            });
            for (int actLen : new int[] { 95, 96, 97, 119, 120, 121 }) {
                byte[] actPayload = new byte[actLen];
                byte[] actRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_ACT, 0, actPayload, 0, actLen);
                check(rt.rings().serverCmd.tryPush(actRec, 0, actRec.length), "push CMD_ACT len=" + actLen);
            }
            rt.drainServerCommands();
            checkEq(2, srvActLens.size(), "CMD_ACT forwards only 96 B and 120 B");
            checkEq(HostAbi.CMD_ACT_BYTES, srvActLens.get(0).intValue(), "CMD_ACT forwards legacy 96 B");
            checkEq(HostAbi.CMD_ACT_TAGGED_BYTES, srvActLens.get(1).intValue(), "CMD_ACT forwards tagged 120 B");
            boolean sawActShort = false;
            int actBadLenCount = 0;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("CMD_SHORT_PAYLOAD".equals(e.code()) && e.message().contains("opcode=" + HostAbi.CMD_ACT + " ")) {
                    sawActShort = true;
                }
                if ("CMD_BAD_LENGTH".equals(e.code()) && e.message().contains("CMD_ACT payload=")) {
                    actBadLenCount++;
                }
            }
            check(sawActShort, "CMD_ACT 95 B logs CMD_SHORT_PAYLOAD");
            checkEq(3, actBadLenCount, "CMD_ACT 97/119/121 B each log CMD_BAD_LENGTH");

            final int[] cliActSeen = { 0 };
            rt.setClientCommandListener((op, fl, p, off, len) -> {
                if (op == HostAbi.CMD_ACT) {
                    cliActSeen[0]++;
                    return true;
                }
                return false;
            });
            for (int actLen : new int[] { HostAbi.CMD_ACT_BYTES, HostAbi.CMD_ACT_TAGGED_BYTES }) {
                rt.diagnostics().clear();
                byte[] actPayload = new byte[actLen];
                byte[] actRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_ACT, 0, actPayload, 0, actLen);
                check(rt.rings().clientCmd.tryPush(actRec, 0, actRec.length), "push CMD_ACT to clientCmd len=" + actLen);
                rt.drainClientCommands();
                boolean sawActWrongDomain = false;
                for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                    if ("CMD_WRONG_DOMAIN".equals(e.code()) && e.message().contains("opcode=" + HostAbi.CMD_ACT + " ")) {
                        sawActWrongDomain = true;
                    }
                }
                check(sawActWrongDomain, "CMD_ACT len=" + actLen + " on clientCmd logs CMD_WRONG_DOMAIN");
            }
            checkEq(0, cliActSeen[0], "CMD_ACT (96/120 B) never forwarded to client listener");
        } finally {
            rt.shutdown();
        }
    }

    private static void testIssues151And152BlockStateResolverAndCommandNames() {
        // Every known opcode in 1..CMD_DROP_BLOCK_LOOT and CMD_WRAP maps to a distinct CMD_* name.
        for (int op = HostAbi.CMD_SET_BLOCK; op <= HostAbi.CMD_DROP_BLOCK_LOOT; op++) {
            String name = HostCoreRuntime.commandName(op);
            check(name.startsWith("CMD_") && !"CMD_UNKNOWN".equals(name), "i152: commandName(" + op + ")=" + name);
        }
        check("CMD_BLOCK_BATCH".equals(HostCoreRuntime.commandName(HostAbi.CMD_BLOCK_BATCH)), "i152: CMD_BLOCK_BATCH");
        check("CMD_DROP_ITEMS".equals(HostCoreRuntime.commandName(HostAbi.CMD_DROP_ITEMS)), "i152: CMD_DROP_ITEMS");
        check("CMD_DROP_ITEM".equals(HostCoreRuntime.commandName(HostAbi.CMD_DROP_ITEM)), "i152: CMD_DROP_ITEM");
        check("CMD_STORAGE_TRANSFER".equals(HostCoreRuntime.commandName(HostAbi.CMD_STORAGE_TRANSFER)), "i152: CMD_STORAGE_TRANSFER");
        check("CMD_SOUND".equals(HostCoreRuntime.commandName(HostAbi.CMD_SOUND)), "i152: CMD_SOUND");
        check("CMD_PARTICLE_BATCH".equals(HostCoreRuntime.commandName(HostAbi.CMD_PARTICLE_BATCH)), "i152: CMD_PARTICLE_BATCH");
        check("CMD_CLIPBOARD".equals(HostCoreRuntime.commandName(HostAbi.CMD_CLIPBOARD)), "i152: CMD_CLIPBOARD");
        check("CMD_ACT".equals(HostCoreRuntime.commandName(HostAbi.CMD_ACT)), "i152: CMD_ACT");
        check(HostAbi.CMD_ACT == 41 && HostAbi.CMD_ACT_BYTES == 96 && HostAbi.CMD_ACT_TAGGED_BYTES == 120,
            "CMD_ACT opcode, base size, and tagged size");
        check(HostAbi.cmdMinPayloadBytes(HostAbi.CMD_ACT) == HostAbi.CMD_ACT_BYTES, "CMD_ACT min payload bytes");
        check((HostAbi.CMD_WIRED_MASK & (1L << HostAbi.CMD_ACT)) != 0L, "CMD_ACT is wired");
        check((HostAbi.CMD_DOMAIN_SERVER_MASK & (1L << HostAbi.CMD_ACT)) != 0L, "CMD_ACT is server domain");
        check((HostAbi.CMD_DOMAIN_CLIENT_MASK & (1L << HostAbi.CMD_ACT)) == 0L, "CMD_ACT is not client domain");
        check("CMD_SYNTH_KEY".equals(HostCoreRuntime.commandName(HostAbi.CMD_SYNTH_KEY)), "CMD_SYNTH_KEY name");
        check(HostAbi.CMD_SYNTH_KEY == 42 && HostAbi.CMD_SYNTH_KEY_BYTES == 16, "CMD_SYNTH_KEY opcode and size");
        check(HostAbi.isCmdWired(HostAbi.CMD_SYNTH_KEY), "CMD_SYNTH_KEY marked Wired");
        check(HostAbi.isCmdWired(HostAbi.CMD_SYNTH_MOUSE), "CMD_SYNTH_MOUSE marked Wired");
        check(HostAbi.isCmdWired(HostAbi.CMD_SELECT_HOTBAR), "CMD_SELECT_HOTBAR marked Wired");
        checkEq(16, HostAbi.cmdMinPayloadBytes(HostAbi.CMD_SYNTH_KEY), "CMD_SYNTH_KEY min payload 16 B");
        check("CMD_PLAYER_XP".equals(HostCoreRuntime.commandName(HostAbi.CMD_PLAYER_XP)), "CMD_PLAYER_XP name");
        check(HostAbi.CMD_PLAYER_XP == 43 && HostAbi.CMD_PLAYER_XP_BYTES == 12, "CMD_PLAYER_XP opcode and size");
        check(HostAbi.isCmdWired(HostAbi.CMD_PLAYER_XP), "CMD_PLAYER_XP marked Wired");
        check((HostAbi.CMD_DOMAIN_SERVER_MASK & (1L << HostAbi.CMD_PLAYER_XP)) != 0L, "CMD_PLAYER_XP server domain");
        check((HostAbi.CMD_DOMAIN_CLIENT_MASK & (1L << HostAbi.CMD_PLAYER_XP)) == 0L, "CMD_PLAYER_XP not client domain");
        checkEq(12, HostAbi.cmdMinPayloadBytes(HostAbi.CMD_PLAYER_XP), "CMD_PLAYER_XP min payload 12 B");
        check("CMD_SERVER_SOUND".equals(HostCoreRuntime.commandName(HostAbi.CMD_SERVER_SOUND)), "CMD_SERVER_SOUND name");
        check(HostAbi.CMD_SERVER_SOUND == 44 && HostAbi.CMD_SERVER_SOUND_BYTES == 32, "CMD_SERVER_SOUND opcode and size");
        check(HostAbi.isCmdWired(HostAbi.CMD_SERVER_SOUND), "CMD_SERVER_SOUND marked Wired");
        check((HostAbi.CMD_DOMAIN_SERVER_MASK & (1L << HostAbi.CMD_SERVER_SOUND)) != 0L, "CMD_SERVER_SOUND server domain");
        check((HostAbi.CMD_DOMAIN_CLIENT_MASK & (1L << HostAbi.CMD_SERVER_SOUND)) == 0L, "CMD_SERVER_SOUND not client domain");
        checkEq(32, HostAbi.cmdMinPayloadBytes(HostAbi.CMD_SERVER_SOUND), "CMD_SERVER_SOUND min payload 32 B");
        check("CMD_DROP_BLOCK_LOOT".equals(HostCoreRuntime.commandName(HostAbi.CMD_DROP_BLOCK_LOOT)), "CMD_DROP_BLOCK_LOOT name");
        check(HostAbi.CMD_DROP_BLOCK_LOOT == 46 && HostAbi.CMD_DROP_BLOCK_LOOT_BYTES == 48, "CMD_DROP_BLOCK_LOOT opcode and size");
        check(HostAbi.isCmdWired(HostAbi.CMD_DROP_BLOCK_LOOT), "CMD_DROP_BLOCK_LOOT marked Wired");
        check((HostAbi.CMD_DOMAIN_SERVER_MASK & (1L << HostAbi.CMD_DROP_BLOCK_LOOT)) != 0L, "CMD_DROP_BLOCK_LOOT server domain");
        check((HostAbi.CMD_DOMAIN_CLIENT_MASK & (1L << HostAbi.CMD_DROP_BLOCK_LOOT)) == 0L, "CMD_DROP_BLOCK_LOOT not client domain");
        checkEq(48, HostAbi.cmdMinPayloadBytes(HostAbi.CMD_DROP_BLOCK_LOOT), "CMD_DROP_BLOCK_LOOT min payload 48 B");
        checkEq(25, HostAbi.EV_BLOCK_ATTACK, "EV_BLOCK_ATTACK opcode 25");
        checkEq(HostAbi.HOOK_BLOCK_ATTACK, WorldEventGate.hookBitForEvent(HostAbi.EV_BLOCK_ATTACK), "EV_BLOCK_ATTACK -> HOOK_BLOCK_ATTACK");
        checkEq(WorldEventGate.EV_FLAG_CREATIVE | WorldEventGate.EV_FLAG_SNEAKING,
            WorldEventGate.packEventFlags(HostAbi.EV_BLOCK_ATTACK, 0, true, WorldEventGate.EV_FLAG_CREATIVE | WorldEventGate.EV_FLAG_COMMITTED),
            "EV_BLOCK_ATTACK keeps CREATIVE and strips COMMITTED");
        check(WorldEventGate.EV_FLAG_USE_FIRST == (1 << 10) && (WorldEventGate.EV_FLAG_USE_FIRST & (WorldEventGate.EV_FLAG_CAN_HARVEST | HostCoreRuntime.EV_FLAG_ITEM_FINISH_USE | HostCoreRuntime.EV_FLAG_ITEM_USE_TICK | HostCoreRuntime.EV_FLAG_ITEM_RELEASE_USE)) == 0,
            "EV_FLAG_USE_FIRST disjoint from EV_FLAG_CAN_HARVEST");
        check(McntDefs.BLK_ATTACK_INTERACT == (1 << 11) && (McntDefs.BLK_ATTACK_INTERACT & (McntDefs.BLK_DOUBLE_TALL | McntDefs.BLK_AIR)) == 0,
            "BLK_ATTACK_INTERACT disjoint from BLK_DOUBLE_TALL");
        check(ItemDef88.ITEM_USE_FIRST == (1 << 8) && ItemDef88.ITEM_NO_CREATIVE_BREAK == (1 << 9),
            "ITEM_USE_FIRST and ITEM_NO_CREATIVE_BREAK bits");
        // Named MTAG v1 round-trip header + flag + contiguous trailer
        long planksH = Xxh64.hash("minecraft:planks");
        byte[] namedMtag = HostCoreRuntime.encodeMtagV1Named(
            null, Map.of(planksH, new long[] { Xxh64.hash("minecraft:oak_planks") }),
            null, null, null, Map.of(planksH, "minecraft:planks"));
        checkEq(HostCoreRuntime.MTAG_FLAG_NAMES, HostCallCodec.getLe32(namedMtag, 40), "MTAG_FLAG_NAMES set");
        checkEq(48 + 16 + 8 + 8 + 16, namedMtag.length, "named MTAG exact byte length");
        checkEq(0, HostCallCodec.getLe32(namedMtag, 72), "named MTAG span off 0");
        checkEq(16, HostCallCodec.getLe32(namedMtag, 76), "named MTAG span len 16");
        // MBX1 header & WorldMetaCodec.encodeBreakProgressSet
        byte[] mbx = HostCallCodec.encodeMbx1(
            List.of(new HostCallCodec.MbxBlockEntry(1L, 2L, 3L, HostCallCodec.MBX1_HOST_SELF, "CropBlock", HostCallCodec.BLOCK_META_PLANT)),
            List.of(new HostCallCodec.MbxStateEntry(0, 7, HostCallCodec.MBX1_STATE_KNOWN, 0)),
            List.of(),
            List.of(new HostCallCodec.MbxPlantEntry(0, 0, 7, 7, HostCallCodec.PLANT_CROP, HostCallCodec.MBX1_PLANT_MATURE)),
            List.of(new HostCallCodec.MbxItemMapEntry(2L, 0)));
        check(HostCallCodec.hasValidMbx1Header(mbx), "MBX1 valid header");
        byte[] bp = new byte[WorldMetaCodec.BREAK_PROGRESS_SET_BYTES];
        checkEq(28, WorldMetaCodec.encodeBreakProgressSet(bp, 0, true, 1, 64, -2, 0.5f), "break progress encoded");
        checkEq(WorldMetaCodec.OP_BREAK_PROGRESS_SET, HostCallCodec.getLe32(bp, 4), "break progress op");
        checkEq(1, HostCallCodec.getLe32(bp, 8), "break progress active");
        checkEq(28, WorldMetaCodec.encodeBreakProgressSet(bp, 0, true, 1, 64, -2, 0.0f), "zero progress clears");
        checkEq(0, HostCallCodec.getLe32(bp, 8), "zero progress inactive");
        checkEq(16, HostAbi.SOUND_SRC_PLAYERS, "SOUND_SRC_PLAYERS bit 4");
        check("CMD_PLAYER_OP".equals(HostCoreRuntime.commandName(HostAbi.CMD_PLAYER_OP)), "CMD_PLAYER_OP name");
        check(HostAbi.CMD_PLAYER_OP == 45 && HostAbi.CMD_PLAYER_OP_MIN_BYTES == 8, "CMD_PLAYER_OP opcode and min size");
        checkEq(8, HostAbi.cmdMinPayloadBytes(HostAbi.CMD_PLAYER_OP), "CMD_PLAYER_OP min payload 8 B");
        check((HostAbi.CMD_WIRED_MASK & (1L << HostAbi.CMD_PLAYER_OP)) != 0L, "CMD_PLAYER_OP is wired");
        check((HostAbi.CMD_DOMAIN_SERVER_MASK & (1L << HostAbi.CMD_PLAYER_OP)) != 0L, "CMD_PLAYER_OP is server domain");
        check((HostAbi.CMD_DOMAIN_CLIENT_MASK & (1L << HostAbi.CMD_PLAYER_OP)) == 0L, "CMD_PLAYER_OP is not client domain");
        check("CMD_WRAP".equals(HostCoreRuntime.commandName(HostAbi.CMD_WRAP)), "i152: CMD_WRAP");
        check("CMD_UNKNOWN".equals(HostCoreRuntime.commandName(0)), "i152: opcode 0 unknown");
        check("CMD_UNKNOWN".equals(HostCoreRuntime.commandName(999)), "i152: opcode 999 unknown");

        // Block state resolver: valid vanilla (including 0 = air) and valid mod-tagged IDs succeed;
        // negative, out-of-range, unmapped-hole, and unregistered mod defIdx fail loud with null.
        String[] vanilla = new String[] { "minecraft:air", "minecraft:stone", null, "minecraft:dirt" };
        Map<Integer, String> modBlocks = new LinkedHashMap<Integer, String>();
        modBlocks.put(0, "demo:machine");
        modBlocks.put(7, "demo:cable");
        HostDiagRing diag = new HostDiagRing(64, 0L);

        check("minecraft:air".equals(HostCoreRuntime.resolveBlockState(
            0, modBlocks::get, vanilla.length, i -> vanilla[i], diag, "test")), "i151: stateId 0 resolves to air");
        check("minecraft:stone".equals(HostCoreRuntime.resolveBlockState(
            1, modBlocks::get, vanilla.length, i -> vanilla[i], diag, "test")), "i151: stateId 1 resolves to stone");
        check("demo:machine".equals(HostCoreRuntime.resolveBlockState(
            HostCoreRuntime.MOD_BLOCK_STATE_BIT | 0, modBlocks::get, vanilla.length, i -> vanilla[i], diag, "test")),
            "i151: mod_block_state(0) resolves to demo:machine");
        check("demo:cable".equals(HostCoreRuntime.resolveBlockState(
            HostCoreRuntime.MOD_BLOCK_STATE_BIT | 7, modBlocks::get, vanilla.length, i -> vanilla[i], diag, "test")),
            "i151: mod_block_state(7) resolves to demo:cable");
        checkEq(0, diag.size(), "i151: valid lookups emit no diagnostics");

        int[] invalid = new int[] {
            -1,
            Integer.MIN_VALUE,
            0xC000_0000, // bit 31 + MOD_BLOCK_STATE_BIT must NOT decode as defIdx 0
            HostCoreRuntime.MOD_BLOCK_STATE_BIT | 1, // unregistered mod defIdx
            HostCoreRuntime.MOD_BLOCK_STATE_BIT | HostCoreRuntime.MOD_BLOCK_STATE_MASK,
            2, // null hole inside registry bounds
            vanilla.length, // exact upper bound
            0x3FFF_FFFF, // max untagged
        };
        for (int bad : invalid) {
            String got = HostCoreRuntime.resolveBlockState(
                bad, modBlocks::get, vanilla.length, i -> vanilla[i], diag, "CMD_SET_BLOCK");
            check(got == null, "i151: invalid stateId=0x" + Integer.toHexString(bad) + " must return null, got " + got);
        }
        int errCount = 0;
        for (HostDiagRing.Entry e : diag.snapshot()) {
            if ("CMD_BLOCK_STATE_UNKNOWN".equals(e.code()) && e.severity() == HostDiagRing.Severity.ERROR) {
                errCount++;
            }
        }
        checkEq(invalid.length, errCount, "i151: every invalid stateId logs CMD_BLOCK_STATE_UNKNOWN ERROR");

        // foldResourceId28 stays in 1..0x0FFFFFFF and never returns 0.
        checkEq(1, HostCoreRuntime.foldResourceId28(0L), "i152: foldResourceId28(0) == 1");
        checkEq(1, HostCoreRuntime.foldResourceId28(0x0000_0000_1000_0001L), "i152: cancelling fold == 1");
        int folded = HostCoreRuntime.foldResourceId28(Xxh64.hash("minecraft:iron_ingot"));
        check(folded > 0 && (folded & ~0x0FFF_FFFF) == 0, "i152: folded iron_ingot fits non-zero 28 bits");
    }

    private static void testIssue266PortMirrorGatingBackpressureAndSyncTracker(Path tmp) throws Exception {
        // 1. Capability gating on both client and dedicated server.
        for (boolean dedicated : new boolean[] { false, true }) {
            MockBackend b = new MockBackend();
            b.hooksMask = 0L;
            HostCoreRuntime rt = new HostCoreRuntime(
                b, tmp.resolve(dedicated ? "i266-srv" : "i266-cli"), HostAbi.MC_26_4_1, true, false, dedicated
            );
            try {
                rt.init(1L);
                check(!rt.isPortMirrorActive(), "i266: port mirror inactive by default (ded=" + dedicated + ")");
                check(rt.portMirrorRingIfAllocated() == null, "i266: ring not allocated while inactive");
                rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_HUD);
                rt.syncHooksMask();
                check(!rt.isPortMirrorActive(), "i266: CAP_HUD alone does not activate port mirror");
                rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
                rt.syncHooksMask();
                check(rt.isPortMirrorActive(), "i266: CAP_WORLD_READ activates port mirror");
                rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_WRITE);
                rt.syncHooksMask();
                check(rt.isPortMirrorActive(), "i266: CAP_WORLD_WRITE alone activates port mirror");
                rt.hostFrame().putInt(
                    HostCoreRuntime.HF_ACTIVE_CAPS_MASK,
                    (int) (HostAbi.CAP_WORLD_READ | HostAbi.CAP_WORLD_WRITE)
                );
                rt.syncHooksMask();
                check(rt.isPortMirrorActive(), "i266: CAP_WORLD_READ|WRITE activates port mirror");

                if (!dedicated) {
                    // 2. Publish 27-slot FACE_NONE chest at (0, 5, 120, 3) with 5 diamonds and verify ring framing.
                    long diamondHash = Xxh64.hash("minecraft:diamond");
                    checkEq(0x7D7F_43B6_93A7_FBA7L, diamondHash, "i266: xxh64(minecraft:diamond) matches Blood");
                    PortMirrorContainer.Slot[] chest = new PortMirrorContainer.Slot[27];
                    for (int i = 0; i < 27; i++) {
                        chest[i] = PortMirrorContainer.Slot.item(i, PortMirrorContainer.PORT_DIR_BOTH, 0L, 0L, 64L, 0);
                    }
                    chest[0] = PortMirrorContainer.Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, diamondHash, 5L, 64L, 0);
                    long pos64 = WorldEventGate.packBlockPos(5, 120, 3);
                    check(rt.tryPublishPortMirrorSync(
                        0, PortMirrorContainer.FACE_NONE, PortMirrorContainer.PORT_KIND_ITEM, pos64, 1L, 0, chest
                    ), "i266: tryPublishPortMirrorSync succeeds");
                    String cfg = b.configs.get(HostCoreRuntime.CFG_PORT_MIRROR_RING);
                    check(cfg != null && cfg.contains(":"), "i266: CFG_PORT_MIRROR_RING published");
                    DualSpscRing ring = rt.portMirrorSpscRing();
                    check(ring != null, "i266: ring allocated");
                    byte[] popped = new byte[1200];
                    int n = ring.tryPop(popped);
                    checkEq(24 + 27 * 40, n, "i266: 27-slot snapshot byte length");
                    ByteBuffer bb = ByteBuffer.wrap(popped, 0, n).order(ByteOrder.LITTLE_ENDIAN);
                    checkEq(0, bb.getInt(0), "i266: dim=0");
                    checkEq(PortMirrorContainer.FACE_NONE, popped[4] & 0xFF, "i266: face=FACE_NONE");
                    checkEq(27, bb.getShort(6) & 0xFFFF, "i266: slot_count=27");
                    checkEq(pos64, bb.getLong(8), "i266: pos64");
                    PortMirrorContainer.Slot s0 = PortMirrorContainer.Slot.decodeLe(popped, 24);
                    checkEq(diamondHash, s0.resourceHash, "i266: slot 0 diamond hash");
                    checkEq(5L, s0.amount, "i266: slot 0 count=5");
                    checkEq(64L, s0.capacity, "i266: slot 0 cap=64");

                    // 3. Backpressure: tryPublishPortMirrorSync returns false without dropping or warning.
                    int pushed = 0;
                    while (rt.tryPublishPortMirrorSync(
                        0, PortMirrorContainer.FACE_NONE, PortMirrorContainer.PORT_KIND_ITEM, pos64, pushed + 2L, 0, chest
                    )) {
                        pushed++;
                    }
                    check(pushed > 200 && pushed < 260, "i266: filled 256 KiB ring cleanly (pushed=" + pushed + ")");
                    checkEq(0L, ring.dropped(), "i266: tryPublishPortMirrorSync does not increment dropped");
                    int fullWarns = 0;
                    for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                        if ("PORT_MIRROR_RING_FULL".equals(e.code())) {
                            fullWarns++;
                        }
                    }
                    checkEq(0, fullWarns, "i266: tryPublishPortMirrorSync does not emit PORT_MIRROR_RING_FULL");

                    // publishPortMirrorSync still warns when full.
                    check(!rt.publishPortMirrorSync(
                        0, PortMirrorContainer.FACE_NONE, PortMirrorContainer.PORT_KIND_ITEM, pos64, 999L, 0, chest
                    ), "i266: publishPortMirrorSync returns false when full");
                    for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                        if ("PORT_MIRROR_RING_FULL".equals(e.code())) {
                            fullWarns++;
                        }
                    }
                    checkEq(1, fullWarns, "i266: publishPortMirrorSync warns once when full");

                    // onBeforeWorldLoad and onServerStop clear unread snapshots.
                    rt.onBeforeWorldLoad();
                    check(ring.isEmpty(), "i266: onBeforeWorldLoad clears portMirrorRing");
                    check(rt.tryPublishPortMirrorSync(
                        0, PortMirrorContainer.FACE_NONE, PortMirrorContainer.PORT_KIND_ITEM, pos64, 1000L,
                        HostCoreRuntime.PORT_SYNC_FLAG_REMOVE, null
                    ), "i266: removal snapshot pushed");
                    check(!ring.isEmpty(), "i266: ring non-empty before onServerStop");
                    rt.onServerStop();
                    check(ring.isEmpty(), "i266: onServerStop clears portMirrorRing");

                    // #549: MPF1 verdict, invalidate, reload/world-unload epoch bump + CLEAR_ALL.
                    checkEq(4, HostCoreRuntime.STORAGE_FLAG_PROBE, "i549: STORAGE_FLAG_PROBE");
                    int ep0 = rt.portFilterEpoch();
                    check(rt.publishPortFilterVerdict(
                        1, PortMirrorContainer.FACE_NORTH, 0, diamondHash, 0,
                        PortMirrorContainer.PORT_FILTER_ALLOW_INSERT | PortMirrorContainer.PORT_FILTER_ALLOW_MERGE, 64
                    ), "i549: publish verdict");
                    byte[] vRaw = ring.tryPop();
                    PortMirrorContainer.FilterRecord vDec = PortMirrorContainer.decodeFilterRecord(vRaw, 0, vRaw.length);
                    check(vDec != null && vDec.op() == PortMirrorContainer.PORT_FILTER_OP_SET && vDec.epoch() == ep0,
                        "i549: decoded verdict matches epoch");
                    check(rt.publishPortFilterInvalidate(
                        1, PortMirrorContainer.FACE_NORTH, PortMirrorContainer.PORT_FILTER_SLOT_ALL, diamondHash, 0
                    ), "i549: publish invalidate");
                    byte[] iRaw = ring.tryPop();
                    PortMirrorContainer.FilterRecord iDec = PortMirrorContainer.decodeFilterRecord(iRaw, 0, iRaw.length);
                    check(iDec != null && iDec.op() == PortMirrorContainer.PORT_FILTER_OP_INVALIDATE
                        && iDec.slot() == PortMirrorContainer.PORT_FILTER_SLOT_ALL, "i549: decoded wildcard invalidate");
                    check(rt.invalidatePortFilterCache(), "i549: invalidatePortFilterCache");
                    int ep1 = rt.portFilterEpoch();
                    check(ep1 == ep0 + 1, "i549: epoch incremented on reload invalidate");
                    byte[] cRaw = ring.tryPop();
                    PortMirrorContainer.FilterRecord cDec = PortMirrorContainer.decodeFilterRecord(cRaw, 0, cRaw.length);
                    check(cDec != null && cDec.op() == PortMirrorContainer.PORT_FILTER_OP_CLEAR_ALL && cDec.epoch() == ep1,
                        "i549: CLEAR_ALL carries new epoch");
                    rt.onWorldUnload();
                    int ep2 = rt.portFilterEpoch();
                    check(ep2 == ep1 + 1, "i549: onWorldUnload bumps epoch");
                    byte[] uRaw = ring.tryPop();
                    PortMirrorContainer.FilterRecord uDec = PortMirrorContainer.decodeFilterRecord(uRaw, 0, uRaw.length);
                    check(uDec != null && uDec.op() == PortMirrorContainer.PORT_FILTER_OP_CLEAR_ALL && uDec.epoch() == ep2,
                        "i549: onWorldUnload publishes CLEAR_ALL");
                    rt.onBeforeWorldLoad();
                    check(rt.portFilterEpoch() == ep2 + 1, "i549: onBeforeWorldLoad bumps epoch");
                }
            } finally {
                rt.shutdown();
            }
        }

        // 4. PortMirrorContainer.SyncTracker lifecycle, late-mount scan, chunk unload, and backpressure.
        checkEq(PortMirrorContainer.FACE_MASK_NONE, PortMirrorContainer.faceBit(PortMirrorContainer.FACE_NONE), "i266: faceBit NONE");
        checkEq(1 << 1, PortMirrorContainer.faceBit(PortMirrorContainer.FACE_UP), "i266: faceBit UP");
        checkEq(0, PortMirrorContainer.faceBit(6), "i266: faceBit invalid 6");
        checkEq(PortMirrorContainer.FACE_NONE, PortMirrorContainer.faceFromBitIndex(6), "i266: faceFromBitIndex 6");

        PortMirrorContainer.SyncTracker tr = new PortMirrorContainer.SyncTracker();
        long pA = WorldEventGate.packBlockPos(5, 120, 3);    // chunk (0, 0)
        long pB = WorldEventGate.packBlockPos(20, 64, -4);   // chunk (1, -1)
        tr.onChunkLoaded(0, 0, 0);
        tr.onChunkLoaded(0, 1, -1);
        check(tr.isChunkLoaded(0, 0, 0) && tr.loadedChunkCount() == 2, "i266: tracks loaded chunks while inactive");
        check(!tr.updateActive(false), "i266: inactive stays no-scan");
        check(tr.updateActive(true), "i266: false->true requests one-time scan");
        check(!tr.updateActive(true), "i266: subsequent active ticks do not rescan");
        checkEq(2, tr.snapshotLoadedChunks().size(), "i266: snapshotLoadedChunks includes pre-loaded chunks");

        // Dirty dedup, publish, same-tick remove+replace, and requeue backpressure.
        check(tr.markDirty(0, pA) && tr.markDirty(0, pA), "i266: markDirty deduplicates");
        checkEq(1, tr.dirtyCount(), "i266: dirtyCount=1");
        PortMirrorContainer.SyncTracker.BlockKey kA = tr.pollDirty();
        check(kA != null && kA.pos64() == pA && !tr.hasPending(), "i266: pollDirty returns pA");
        tr.requeueDirty(kA);
        checkEq(1, tr.dirtyCount(), "i266: requeueDirty restores pA");
        check(tr.pollDirty() != null, "i266: pollDirty again");
        tr.setPublishedMask(0, pA, PortMirrorContainer.FACE_MASK_NONE);
        tr.setPublishedMask(0, pB, PortMirrorContainer.FACE_MASK_SIDED);
        check(tr.isPublished(0, pA) && tr.publishedCount() == 2, "i266: both published");

        tr.markRemoved(0, pA);
        checkEq(1, tr.pendingRemovalCount(), "i266: markRemoved queues published pA");
        tr.markDirty(0, pA);
        checkEq(0, tr.pendingRemovalCount(), "i266: same-tick markDirty cancels pending removal");
        checkEq(1, tr.dirtyCount(), "i266: pA now dirty");
        tr.recordFacePublished(0, pA, PortMirrorContainer.FACE_UP, true);
        checkEq(PortMirrorContainer.FACE_MASK_NONE | (1 << 1), tr.publishedMask(0, pA), "i266: recordFacePublished sets bit");
        tr.recordFacePublished(0, pA, PortMirrorContainer.FACE_NONE, false);
        checkEq(1 << 1, tr.publishedMask(0, pA), "i266: recordFacePublished clears bit");

        // Chunk unload only queues removals for published ports in that chunk.
        tr.onChunkUnloaded(0, 0, 0);
        check(!tr.isChunkLoaded(0, 0, 0), "i266: chunk (0,0) unloaded");
        checkEq(0, tr.dirtyCount(), "i266: unload drops dirty pA");
        checkEq(1, tr.pendingRemovalCount(), "i266: unload queues only pA (not pB)");
        PortMirrorContainer.SyncTracker.BlockKey rmA = tr.pollRemoval();
        check(rmA != null && rmA.pos64() == pA, "i266: pollRemoval returns pA");
        tr.markDirty(0, pA);
        tr.requeueRemoval(rmA);
        checkEq(0, tr.pendingRemovalCount(), "i266: requeueRemoval skipped when re-dirtied");
        tr.setPublishedMask(0, pA, 0);
        check(!tr.isPublished(0, pA) && tr.publishedCount() == 1, "i266: clearing mask removes pA");

        // Deactivation drops dirty and queues removals for remaining published ports; reactivation rescans.
        check(!tr.updateActive(false), "i266: true->false returns false");
        checkEq(0, tr.dirtyCount(), "i266: deactivation clears dirty");
        checkEq(1, tr.pendingRemovalCount(), "i266: deactivation queues pB removal");
        check(tr.updateActive(true), "i266: reactivation requests one-time scan");

        // World load preserves loadedChunks and dirty while clearing published and arming scan.
        tr.markDirty(0, pB);
        tr.requestFullScanAfterWorldLoad();
        checkEq(0, tr.publishedCount(), "i266: world load clears published");
        checkEq(0, tr.pendingRemovalCount(), "i266: world load clears pendingRemovals");
        checkEq(1, tr.dirtyCount(), "i266: world load keeps dirty from loadLevel");
        checkEq(1, tr.loadedChunkCount(), "i266: world load keeps loadedChunks");
        check(tr.updateActive(true), "i266: world load arms one-time scan");

        // drainAllForStop returns immutable snapshot and clears everything.
        tr.setPublishedMask(0, pB, PortMirrorContainer.FACE_MASK_NONE);
        List<Map.Entry<PortMirrorContainer.SyncTracker.BlockKey, Integer>> stopped = tr.drainAllForStop();
        checkEq(1, stopped.size(), "i266: drainAllForStop returns pB");
        checkEq(PortMirrorContainer.FACE_MASK_NONE, stopped.get(0).getValue().intValue(), "i266: stopped mask");
        check(!tr.hasPending() && !tr.hasPublished() && !tr.isActive() && tr.loadedChunkCount() == 0,
            "i266: drainAllForStop resets tracker");
    }

    private static void testOnWorldSaveSyncsWorldDirConfig(Path tmp) throws Exception {
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_WORLD_SAVE;
        final List<String> worldDirAtSave = new ArrayList<String>();
        b.onDispatch = new Runnable() {
            @Override
            public void run() {
                worldDirAtSave.add(b.configs.get("world_dir"));
            }
        };
        Path dirA = tmp.resolve("save-world-a").toAbsolutePath();
        Path dirB = tmp.resolve("save-world-b").toAbsolutePath();
        Path dirC = tmp.resolve("save-world-c").toAbsolutePath();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("save-game"), HostAbi.MC_26_1_2, true, false, false);
        try {
            check(rt.init(0L), "save sync: init succeeds");
            int callsBefore = b.setConfigCalls.get();

            // Unset worldDir: syncs dirA before dispatching HOOK_WORLD_SAVE.
            rt.onWorldSave(dirA);
            checkEq(dirA.toString(), String.valueOf(rt.worldDir()), "save sync: worldDir updated to dirA");
            checkEq(dirA.toString(), b.configs.get("world_dir"), "save sync: config set to dirA");
            checkEq(1, worldDirAtSave.size(), "save sync: HOOK_WORLD_SAVE dispatched for dirA");
            checkEq(dirA.toString(), worldDirAtSave.get(0), "save sync: dirA visible before HOOK_WORLD_SAVE");
            int callsAfterA = b.setConfigCalls.get();
            checkEq(callsBefore + 1, callsAfterA, "save sync: exactly 1 setConfig call for dirA");

            // Same worldDir or null target: no duplicate world_dir setConfig write.
            rt.onWorldSave(dirA);
            rt.onWorldSave((Path) null);
            checkEq(callsAfterA, b.setConfigCalls.get(), "save sync: repeat/null onWorldSave skips redundant setConfig");
            checkEq(3, worldDirAtSave.size(), "save sync: HOOK_WORLD_SAVE still dispatched for repeat/null");

            // Changed worldDir: syncs dirB before dispatching HOOK_WORLD_SAVE.
            rt.onWorldSave(dirB);
            checkEq(dirB.toString(), String.valueOf(rt.worldDir()), "save sync: worldDir updated to dirB");
            checkEq(dirB.toString(), b.configs.get("world_dir"), "save sync: config set to dirB");
            checkEq(4, worldDirAtSave.size(), "save sync: HOOK_WORLD_SAVE dispatched for dirB");
            checkEq(dirB.toString(), worldDirAtSave.get(3), "save sync: dirB visible before HOOK_WORLD_SAVE");
            int callsAfterB = b.setConfigCalls.get();
            checkEq(callsAfterA + 1, callsAfterB, "save sync: exactly 1 setConfig call for dirB");

            // Unbound backend: updates worldDir without calling setConfig.
            b.bound = false;
            rt.onWorldSave(dirC);
            checkEq(dirC.toString(), String.valueOf(rt.worldDir()), "save sync: unbound backend still updates worldDir");
            checkEq(callsAfterB, b.setConfigCalls.get(), "save sync: unbound backend skips setConfig");
            b.bound = true;
        } finally {
            rt.shutdown();
        }
    }

    private static void testEncodeVcatV1DeterministicAndValidated() {
        byte[] empty = HostCoreRuntime.encodeVcatV1(List.of());
        ByteBuffer eb = ByteBuffer.wrap(empty).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(16, empty.length, "empty VCAT length");
        checkEq(0x54414356, eb.getInt(0), "empty VCAT magic");
        checkEq(1, eb.getShort(4) & 0xFFFF, "empty VCAT version");
        checkEq(0, eb.getShort(6) & 0xFFFF, "empty VCAT flags");
        checkEq(0, eb.getInt(8), "empty VCAT count");
        checkEq(16, eb.getInt(12), "empty VCAT total_bytes");

        List<HostCoreRuntime.VcatEntry> in = List.of(
            new HostCoreRuntime.VcatEntry(HostCoreRuntime.VCAT_KIND_FLUID, 0, -5, "minecraft:water", "Water", ""),
            new HostCoreRuntime.VcatEntry(HostCoreRuntime.VCAT_KIND_ITEM, 1, 1561, "minecraft:diamond_sword", "Diamond Sword", "minecraft:combat"),
            new HostCoreRuntime.VcatEntry(HostCoreRuntime.VCAT_KIND_ITEM, 500, -1, "minecraft:apple", "Apple", null),
            new HostCoreRuntime.VcatEntry((byte) 9, 64, 0, "minecraft:bad_kind", "Bad", ""),
            new HostCoreRuntime.VcatEntry(HostCoreRuntime.VCAT_KIND_ITEM, 64, 0, "", "Empty", "")
        );
        byte[] raw = HostCoreRuntime.encodeVcatV1(in);
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(0x54414356, bb.getInt(0), "VCAT magic");
        checkEq(1, bb.getShort(4) & 0xFFFF, "VCAT version");
        checkEq(0, bb.getShort(6) & 0xFFFF, "VCAT flags");
        checkEq(3, bb.getInt(8), "VCAT valid entry count");
        checkEq(raw.length, bb.getInt(12), "VCAT total_bytes");
        // Sorted by (kind, id): apple, diamond_sword, water.
        int p = 16;
        checkEq(0, bb.get(p) & 0xFF, "entry0 kind item");
        checkEq(255, bb.get(p + 1) & 0xFF, "entry0 maxStack clamped to 255");
        int id0 = bb.getShort(p + 2) & 0xFFFF;
        int nm0 = bb.getShort(p + 4) & 0xFFFF;
        int tb0 = bb.getShort(p + 6) & 0xFFFF;
        checkEq(0, bb.getInt(p + 8), "entry0 maxDamage clamped to 0");
        checkEq(Xxh64.hash("minecraft:apple"), bb.getLong(p + 12), "entry0 xxh64");
        checkEq("minecraft:apple", new String(raw, p + 20, id0, StandardCharsets.UTF_8), "entry0 id");
        checkEq("Apple", new String(raw, p + 20 + id0, nm0, StandardCharsets.UTF_8), "entry0 name");
        checkEq(0, tb0, "entry0 empty tab");
        p += 20 + id0 + nm0 + tb0;
        int id1 = bb.getShort(p + 2) & 0xFFFF;
        int nm1 = bb.getShort(p + 4) & 0xFFFF;
        int tb1 = bb.getShort(p + 6) & 0xFFFF;
        checkEq(1561, bb.getInt(p + 8), "entry1 maxDamage");
        checkEq("minecraft:combat", new String(raw, p + 20 + id1 + nm1, tb1, StandardCharsets.UTF_8), "entry1 tab");
        p += 20 + id1 + nm1 + tb1;
        checkEq(1, bb.get(p) & 0xFF, "entry2 kind fluid");
        checkEq(1, bb.get(p + 1) & 0xFF, "entry2 maxStack clamped to 1");
        int id2 = bb.getShort(p + 2) & 0xFFFF;
        int nm2 = bb.getShort(p + 4) & 0xFFFF;
        int tb2 = bb.getShort(p + 6) & 0xFFFF;
        checkEq(raw.length, p + 20 + id2 + nm2 + tb2, "VCAT no trailing bytes");
        checkEq(Xxh64.hash("minecraft:smithing"), HostCoreRuntime.vanillaRecipeCategoryHash(7), "smithing category hash");

        String legacyOre = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":9,\"discard_chance_on_air_exposure\":0.0,"
            + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:stone_ore_replaceables\"},"
            + "\"state\":{\"Name\":\"mekanism:osmium_ore\"}}]}}";
        String translated = new String(
            VirtualPackV2.translateConfiguredFeature264(legacyOre.getBytes(StandardCharsets.UTF_8)),
            StandardCharsets.UTF_8
        );
        check(!translated.contains("\"config\""), "26.4 feature flattens config wrapper");
        check(translated.contains("\"size\":9"), "26.4 feature preserves size");
        check(translated.contains("\"state\":\"mekanism:osmium_ore\""), "26.4 feature collapses bare Name state");
        String withProps = "{\"type\":\"minecraft:ore\",\"state\":{\"Name\":\"minecraft:oak_log\",\"Properties\":{\"axis\":\"y\"}}}";
        String keptProps = new String(
            VirtualPackV2.translateConfiguredFeature264(withProps.getBytes(StandardCharsets.UTF_8)),
            StandardCharsets.UTF_8
        );
        check(keptProps.contains("\"Properties\""), "26.4 feature keeps state with Properties");
    }

    private static byte[] buildClotWithMmet(int mcCode, long requiredPackHash) throws IOException {
        byte[] ver = "0.3.3".getBytes(StandardCharsets.UTF_8);
        ByteBuffer mmet = ByteBuffer.allocate(VersionPolicy.MMET_HEADER_BYTES + ver.length)
            .order(ByteOrder.LITTLE_ENDIAN);
        mmet.putInt(0, VersionPolicy.FOURCC_MMET);
        mmet.putInt(4, VersionPolicy.MMET_FORMAT_VERSION);
        mmet.putInt(8, mcCode);
        mmet.putInt(12, VersionPolicy.BMOD_ABI_VERSION);
        mmet.putInt(16, 3);
        mmet.putInt(20, VersionPolicy.NET_ABI_VERSION);
        mmet.putLong(24, VersionPolicy.SDK_SCHEMA_HASH);
        mmet.putLong(32, requiredPackHash);
        mmet.putInt(40, 5141);
        mmet.putInt(44, ver.length);
        mmet.position(VersionPolicy.MMET_HEADER_BYTES);
        mmet.put(ver);
        byte[] mmetBytes = mmet.array();

        // SECT_BIN_TABLES: 16-byte header (count=1) + 16-byte entry (fourcc, off, len, pad) + payload.
        int entryOff = 32;
        byte[] binSec = new byte[entryOff + mmetBytes.length];
        Xxh64.putLe32(binSec, 0, 1);
        Xxh64.putLe32(binSec, 16, VersionPolicy.FOURCC_MMET);
        Xxh64.putLe32(binSec, 20, entryOff);
        Xxh64.putLe32(binSec, 24, mmetBytes.length);
        System.arraycopy(mmetBytes, 0, binSec, entryOff, mmetBytes.length);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int offGran = out.size() >>> 6;
        out.write(binSec);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, HostCoreRuntime.CLOT_MIN_SECTIONS);
        int base = HostCoreRuntime.CLOT_HEADER_BYTES + HostCoreRuntime.SECT_BIN_TABLES * 16;
        Xxh64.putLe32(img, base, offGran);
        Xxh64.putLe32(img, base + 4, 1);
        HostCoreRuntime.putLe64(img, base + 8, binSec.length);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static void testClotSlotLimit256AndOrderIndependentPackHash(Path tmp) throws Exception {
        checkEq(1024, HostCoreRuntime.MAX_CLOT_SLOTS, "MAX_CLOT_SLOTS is 1024");
        checkEq(1024, VirtualPackV2.MAX_SLOTS, "VirtualPackV2.MAX_SLOTS matches MAX_CLOT_SLOTS");
        checkEq(1024, LodBridgeCodec.MAX_MOD_SLOTS, "LodBridgeCodec.MAX_MOD_SLOTS matches MAX_CLOT_SLOTS");

        Path dir = Files.createDirectories(tmp.resolve("clot-slots-1024"));
        byte[] baseClot = buildClotWithMmet(HostAbi.MC_26_4_1, 0L);
        List<Path> all1026 = new ArrayList<Path>(1026);
        for (int i = 0; i < 1026; i++) {
            Path p = dir.resolve(String.format(Locale.ROOT, "mod-%04d.clot", i));
            Files.write(p, baseClot);
            all1026.add(p);
        }

        // 1. Mounting 20 (> 16), 300 (> 256), and 1024 .clot files succeeds without dropping any.
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, dir.resolve("game"), HostAbi.MC_26_4_1, true, false, false);
        try {
            List<Path> first20 = all1026.subList(0, 20);
            checkEq(20, rt.mountClots(first20), "mountClots mounts all 20 .clot files");
            checkEq(20, rt.mountedClotCount(), "mountedClotCount == 20");
            checkEq(20, rt.discoveredClotCount(), "discoveredClotCount == 20");
            checkEq(first20.get(0).toAbsolutePath().toString(), b.mappedClots.get(0L), "slot 0 mapped via mmapClot");
            checkEq(first20.get(19).toAbsolutePath().toString(), b.mappedClots.get(19L), "slot 19 mapped via mmapClot");
            check(!b.configs.containsKey("clot_path") && !b.configs.containsKey("clot_path.19"),
                "mountClots skips redundant clot_path[.N] setConfig double-mount");

            List<Path> first300 = all1026.subList(0, 300);
            checkEq(300, rt.mountClots(first300), "mountClots mounts all 300 .clot files");
            checkEq(300, rt.mountedClotCount(), "mountedClotCount == 300");
            checkEq(first300.get(299).toAbsolutePath().toString(), b.mappedClots.get(299L), "slot 299 mapped via mmapClot");

            List<Path> first1024 = all1026.subList(0, 1024);
            checkEq(1024, rt.mountClots(first1024), "mountClots mounts all 1024 .clot files");
            checkEq(1024, rt.mountedClotCount(), "mountedClotCount == 1024");
            checkEq(first1024.get(1023).toAbsolutePath().toString(), b.mappedClots.get(1023L), "slot 1023 mapped via mmapClot");
            check(!b.configs.containsKey("clot_path.1023"), "slot 1023 skips clot_path.1023 setConfig");
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                check(!"CLOT_SLOT_LIMIT".equals(e.code()), "no CLOT_SLOT_LIMIT at <= 1024 slots");
            }

            // 2. Mounting 1026 (> 1024) fails closed with CLOT_SLOT_LIMIT ERROR naming every skipped file.
            java.io.PrintStream prevErr = System.err;
            ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
            IllegalStateException caught = null;
            System.setErr(new java.io.PrintStream(errBuf, true, StandardCharsets.UTF_8));
            try {
                rt.mountClots(all1026);
            } catch (IllegalStateException ise) {
                caught = ise;
            } finally {
                System.setErr(prevErr);
            }
            String errText = new String(errBuf.toByteArray(), StandardCharsets.UTF_8);
            check(caught != null, "mountClots(1026) throws IllegalStateException");
            check(caught.getMessage().contains("1026")
                && caught.getMessage().contains("mod-1024.clot")
                && caught.getMessage().contains("mod-1025.clot"),
                "exception names total count and both skipped files");
            check(errText.contains("[Marrow] ERROR:")
                && errText.contains("CLOT_SLOT_LIMIT")
                && errText.contains("mod-1024.clot")
                && errText.contains("mod-1025.clot"),
                "stderr prints [Marrow] ERROR naming both skipped files");
            HostDiagRing.Entry limitEntry = null;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("CLOT_SLOT_LIMIT".equals(e.code())) {
                    limitEntry = e;
                }
            }
            check(limitEntry != null && limitEntry.severity() == HostDiagRing.Severity.ERROR,
                "CLOT_SLOT_LIMIT recorded at ERROR severity");
            check(limitEntry.message().contains("1026")
                && limitEntry.message().contains("mod-1024.clot")
                && limitEntry.message().contains("mod-1025.clot"),
                "CLOT_SLOT_LIMIT diagnostic names total count and both skipped files");
            checkEq(0, rt.mountedClotCount(), "overflow leaves mountedClotCount == 0");
            checkEq(0, rt.discoveredClotCount(), "overflow leaves discoveredClotCount == 0");
            checkEq(0L, rt.requiredPackHash(), "overflow leaves requiredPackHash == 0");

            // 3. requiredPackHash is independent of mount order and distinct for different sets/duplicates.
            long hashA = 0x1111_2222_3333_4444L;
            long hashB = 0xF000_0000_0000_0001L; // high bit set to exercise unsigned sort
            long hashC = 0x0123_4567_89AB_CDEFL;
            Path clotA = dir.resolve("hash-a.clot");
            Path clotB = dir.resolve("hash-b.clot");
            Path clotC = dir.resolve("hash-c.clot");
            Path clotClient = dir.resolve("hash-client.clot");
            Files.write(clotA, buildClotWithMmet(HostAbi.MC_26_4_1, hashA));
            Files.write(clotB, buildClotWithMmet(HostAbi.MC_26_4_1, hashB));
            Files.write(clotC, buildClotWithMmet(HostAbi.MC_26_4_1, hashC));
            Files.write(clotClient, buildClotWithMmet(HostAbi.MC_26_4_1, 0L));

            rt.mountClots(Collections.singletonList(clotA));
            long hA = rt.requiredPackHash();
            checkEq(hashA, hA, "single .clot preserves exact requiredPackHash");

            rt.mountClots(Arrays.asList(clotA, clotB, clotC));
            long hAbc = rt.requiredPackHash();
            rt.mountClots(Arrays.asList(clotC, clotA, clotB));
            long hCab = rt.requiredPackHash();
            rt.mountClots(Arrays.asList(clotB, clotC, clotA));
            long hBca = rt.requiredPackHash();
            rt.mountClots(Arrays.asList(clotB, clotClient, clotA, clotC));
            long hWithClient = rt.requiredPackHash();
            check(hAbc != 0L, "combined requiredPackHash is non-zero");
            checkEq(hAbc, hCab, "requiredPackHash [a,b,c] == [c,a,b]");
            checkEq(hAbc, hBca, "requiredPackHash [a,b,c] == [b,c,a]");
            checkEq(hAbc, hWithClient, "client-only .clot (hash 0) does not alter requiredPackHash");

            rt.mountClots(Arrays.asList(clotA, clotA));
            long hAa = rt.requiredPackHash();
            check(hAa != hA && hAa != 0L, "requiredPackHash [a,a] differs from [a] and is non-zero");

            rt.mountClots(Arrays.asList(clotA, clotB));
            long hAb = rt.requiredPackHash();
            rt.mountClots(Arrays.asList(clotA, clotC));
            long hAc = rt.requiredPackHash();
            check(hAb != hAc, "requiredPackHash [a,b] differs from [a,c]");

            long hAllOnesDup = HostCoreRuntime.combineRequiredPackHashes(new long[] { -1L, -1L }, 2);
            check(hAllOnesDup != 0L && hAllOnesDup != -1L, "[-1L, -1L] does not fold to 0L or -1L");
        } finally {
            rt.shutdown();
        }
    }
    private static void testIssues172And173RemoteClientAndInventoryMirror(Path tmp) throws Exception {
        // 1. Remote server key normalization and path-traversal/Windows-safety.
        String k1 = HostCoreRuntime.remoteServerDirKey("Play.Example.COM", "Srv", false, false);
        String k2 = HostCoreRuntime.remoteServerDirKey("play.example.com:25565", "Other", false, false);
        String k3 = HostCoreRuntime.remoteServerDirKey("  play.example.com.  ", null, false, false);
        String k4 = HostCoreRuntime.remoteServerDirKey("play.example.com:25566", "Srv", false, false);
        checkEq(k1, k2, "remote key: default port 25565 and case normalized");
        checkEq(k1, k3, "remote key: trailing DNS dot and whitespace normalized");
        check(!k1.equals(k4), "remote key: distinct port produces distinct key");

        String v6a = HostCoreRuntime.remoteServerDirKey("[2001:db8::1]", null, false, false);
        String v6b = HostCoreRuntime.remoteServerDirKey("[2001:DB8::1]:25565", null, false, false);
        String v6c = HostCoreRuntime.remoteServerDirKey("2001:db8::1", null, false, false);
        String v6d = HostCoreRuntime.remoteServerDirKey("[2001:db8::1]:25566", null, false, false);
        checkEq(v6a, v6b, "remote key: bracketed IPv6 default port normalized");
        checkEq(v6a, v6c, "remote key: unbracketed IPv6 matches bracketed default port");
        check(!v6a.equals(v6d), "remote key: IPv6 distinct port produces distinct key");
        check(v6a.indexOf(':') < 0, "remote key: IPv6 contains no colons");

        String kLan = HostCoreRuntime.remoteServerDirKey("192.168.1.10:54321", "LAN", true, false);
        String kDed = HostCoreRuntime.remoteServerDirKey("192.168.1.10:54321", "LAN", false, false);
        String kRealm = HostCoreRuntime.remoteServerDirKey("", "My Realm", false, true);
        String kLanFallback = HostCoreRuntime.remoteServerDirKey(null, "My Realm", true, false);
        check(!kLan.equals(kDed), "remote key: LAN scoped separately from dedicated");
        check(!kRealm.equals(kLanFallback), "remote key: Realm scoped separately from LAN");

        Path gameDir = tmp.resolve("remote-game").toAbsolutePath().normalize();
        Path serversRoot = gameDir.resolve(".marrow").resolve("servers").toAbsolutePath().normalize();
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_WORLD_LOAD | HostAbi.HOOK_WORLD_SAVE;
        final List<String> saveDirs = new ArrayList<String>();
        final List<String> loadDirs = new ArrayList<String>();
        b.onDispatch = new Runnable() {
            @Override
            public void run() {
                int sz = b.dispatchedHooks.size();
                if (sz == 0) {
                    return;
                }
                long hook = b.dispatchedHooks.get(sz - 1).longValue();
                if (hook == HostAbi.HOOK_WORLD_SAVE) {
                    saveDirs.add(b.configs.get("world_dir"));
                } else if (hook == HostAbi.HOOK_WORLD_LOAD) {
                    loadDirs.add(b.configs.get("world_dir"));
                }
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, gameDir, HostAbi.MC_26_4_1, true, false, false);
        try {
            String[] hostile = new String[] {
                "../../etc/passwd",
                "..\\..\\saves\\MyWorld",
                "..",
                ".",
                "CON",
                "NUL.txt",
                "a/b\\c:d*e?f\"g<h>i|j",
                "[::1]:25565",
                "   ",
                null,
                "x".repeat(300) + ":25565"
            };
            for (String h : hostile) {
                String key = HostCoreRuntime.remoteServerDirKey(h, "../fallback", false, false);
                check(key.matches("^[a-z0-9][a-z0-9_-]*-[0-9a-f]{16}$"), "remote key safe pattern: " + key);
                check(!key.contains("..") && key.indexOf('/') < 0 && key.indexOf('\\') < 0 && key.indexOf(':') < 0,
                    "remote key has no traversal or colon: " + key);
                Path resolved = rt.remoteServerWorldDir(h, "../fallback", false, false);
                check(resolved.startsWith(serversRoot) && !resolved.equals(serversRoot),
                    "remoteServerWorldDir stays inside servers root: " + resolved);
                checkEq(serversRoot.toString(), resolved.getParent().toString(),
                    "remoteServerWorldDir is direct child of servers root");
            }

            // 2. SP -> onServerStop -> onDisconnect -> remote A -> onDisconnect -> remote B isolation.
            check(rt.init(0L), "remote lifecycle: init succeeds");
            Path spDir = gameDir.resolve("saves").resolve("sp1").toAbsolutePath();
            Files.createDirectories(spDir);
            rt.onWorldLoad(spDir);
            checkEq(spDir.toString(), String.valueOf(rt.worldDir()), "SP worldDir active");
            checkEq(1, loadDirs.size(), "SP HOOK_WORLD_LOAD fired");

            rt.onServerStop(spDir);
            check(rt.worldDir() == null, "onServerStop clears worldDir");
            checkEq("", b.configs.get("world_dir"), "onServerStop sends empty world_dir");
            checkEq(1, saveDirs.size(), "onServerStop flushes HOOK_WORLD_SAVE once");
            checkEq(spDir.toString(), saveDirs.get(0), "onServerStop flushed while SP world_dir still set");

            // Tail hook on Minecraft.disconnect after SP stop must not double-flush or re-send world_dir.
            int cfgBeforeDisc = b.setConfigCalls.get();
            rt.onDisconnect();
            checkEq(1, saveDirs.size(), "post-SP onDisconnect does not double-flush");
            checkEq(cfgBeforeDisc, b.setConfigCalls.get(), "post-SP onDisconnect skips redundant world_dir clear");

            Path remoteA = rt.remoteServerWorldDir("alpha.example.com:25565", "Alpha", false, false);
            Path remoteB = rt.remoteServerWorldDir("beta.example.com:25565", "Beta", false, false);
            check(!remoteA.equals(spDir) && !remoteA.equals(remoteB), "remote dirs isolated from SP and each other");
            Files.createDirectories(remoteA);
            rt.onWorldLoad(remoteA);
            checkEq(remoteA.toString(), b.configs.get("world_dir"), "remote A world_dir bound");
            checkEq(remoteA.toString(), loadDirs.get(1), "remote A HOOK_WORLD_LOAD saw remote A dir");

            // 3. Local player inventory mirror (HF_PLAYER_INV_ADDR / HF_PLAYER_INV_GEN).
            check(!rt.publishPlayerInventory(null, 0), "publishPlayerInventory rejects null");
            check(!rt.publishPlayerInventory(new byte[100], 0), "publishPlayerInventory rejects short buffer");
            byte[] inv = new byte[PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES];
            check(PlayerInvSync.encodeStackLe(inv, 0, 0xCAFEBABEL, 12, 64, 0), "encode slot 0");
            check(PlayerInvSync.encodeStackLe(inv, 41 * PlayerInvSync.PLAYER_SLOT_BYTES, 0x1234L, 1, 1, 5), "encode carried");
            check(rt.publishPlayerInventory(inv, 0), "first publishPlayerInventory succeeds");
            OffHeapRegion frame = rt.hostFrame();
            long invAddr = frame.loadLongAcquire(HostAbi.HF_PLAYER_INV_ADDR);
            check(invAddr != 0L, "HF_PLAYER_INV_ADDR published");
            checkEq(1, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "HF_PLAYER_INV_GEN == 1");
            byte[] readBack = new byte[PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES];
            rt.playerInvRegion().getBytes(0L, readBack, 0, readBack.length);
            PlayerInvSync.MirrorStack s0 = PlayerInvSync.decodeStackLe(readBack, 0);
            check(s0.itemHash() == 0xCAFEBABEL && s0.count() == 12 && s0.maxStack() == 64, "slot 0 round-trip");
            PlayerInvSync.MirrorStack s41 = PlayerInvSync.decodeStackLe(readBack, 41 * PlayerInvSync.PLAYER_SLOT_BYTES);
            check(s41.itemHash() == 0x1234L && s41.count() == 1 && s41.metaId() == 5, "carried slot round-trip");

            check(!rt.publishPlayerInventory(inv, 0), "identical inventory deduplicated");
            checkEq(1, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "HF_PLAYER_INV_GEN unchanged on duplicate");

            check(PlayerInvSync.encodeStackLe(inv, 0, 0xCAFEBABEL, 13, 64, 0), "update slot 0");
            check(rt.publishPlayerInventory(inv, 0), "changed inventory published");
            checkEq(2, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "HF_PLAYER_INV_GEN bumped to 2");

            // Disconnect from remote A flushes remote A, clears world_dir, and clears inventory mirror.
            rt.onDisconnect();
            check(rt.worldDir() == null, "remote A disconnect clears worldDir");
            checkEq("", b.configs.get("world_dir"), "remote A disconnect sends empty world_dir");
            checkEq(2, saveDirs.size(), "remote A disconnect flushes HOOK_WORLD_SAVE");
            checkEq(remoteA.toString(), saveDirs.get(1), "remote A disconnect flushed remote A dir");
            checkEq(0L, frame.loadLongAcquire(HostAbi.HF_PLAYER_INV_ADDR), "disconnect clears HF_PLAYER_INV_ADDR");
            checkEq(0, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "disconnect clears HF_PLAYER_INV_GEN");

            // Re-publishing the same snapshot in a new world uses monotonic gen 3 (never collides with 2).
            check(rt.publishPlayerInventory(inv, 0), "re-publish after disconnect succeeds");
            checkEq(3, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "HF_PLAYER_INV_GEN stays monotonic across worlds");

            // 4. Mc264Hooks registers Minecraft.disconnect tail hook on client only.
            boolean sawDisconnect = false;
            for (ClassFileHooker.Hook hk : Mc264Hooks.hooksFor(Mc264Hooks.CLS_MINECRAFT, false)) {
                if ("disconnect".equals(hk.methodName())
                    && "(Lnet/minecraft/client/gui/screens/Screen;ZZ)V".equals(hk.methodDesc())
                    && "onClientDisconnect".equals(hk.targetName())) {
                    sawDisconnect = true;
                }
            }
            check(sawDisconnect, "Mc264Hooks wires Minecraft.disconnect -> onClientDisconnect on client");
            check(Mc264Hooks.hooksFor(Mc264Hooks.CLS_MINECRAFT, true).isEmpty(),
                "Mc264Hooks skips Minecraft hooks on dedicated server");
        } finally {
            rt.shutdown();
        }
    }

    private static void testIssue199PlayerInvWritesAndForceRepublish(Path tmp) throws Exception {
        check(HostAbi.isCmdWired(HostAbi.CMD_SET_PLAYER_SLOT), "i199: CMD_SET_PLAYER_SLOT marked Wired");
        check(HostAbi.isCmdWired(HostAbi.CMD_SET_CARRIED), "i199: CMD_SET_CARRIED marked Wired");
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i199: ABI_SCHEMA_HASH preserved");

        Path gameDir = tmp.resolve("i199-game").toAbsolutePath().normalize();
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, gameDir, HostAbi.MC_26_4_1, true, false, false);
        try {
            check(rt.init(0L), "i199: init succeeds");
            long localPid = (1L << 32) | 17L;
            long remotePid = (1L << 32) | 33L;
            long cobbleHash = Xxh64.hash("minecraft:cobblestone");
            long pearlHash = Xxh64.hash("minecraft:ender_pearl");

            OffHeapRegion frame = rt.hostFrame();
            frame.putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, localPid);

            check(rt.playerInvSync().registerPlayer(localPid), "i199: register local player");
            check(rt.playerInvSync().registerPlayer(remotePid), "i199: register remote player");
            rt.playerInvSync().syncSlot(localPid, 0, cobbleHash, 64, 64, 0);
            rt.playerInvSync().syncSlot(localPid, PlayerInvSync.PLAYER_CARRIED_SLOT, pearlHash, 4, 16, 0);
            rt.playerInvSync().syncSlot(remotePid, 0, cobbleHash, 32, 64, 0);

            byte[] inv = new byte[PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES];
            check(PlayerInvSync.encodeStackLe(inv, 0, cobbleHash, 64, 64, 0), "i199: encode slot 0");
            check(rt.publishPlayerInventory(inv, 0), "i199: initial publish");
            checkEq(1, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "i199: gen 1");
            check(!rt.publishPlayerInventory(inv, 0), "i199: duplicate suppressed");

            // Explicit force=true bypasses dedup without changing snapshot bytes.
            check(rt.publishPlayerInventory(inv, 0, true), "i199: force publish bypasses dedup");
            checkEq(2, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "i199: gen 2");
            check(!rt.publishPlayerInventory(inv, 0), "i199: duplicate suppressed after force");

            // invalidatePlayerInventory keeps HF_PLAYER_INV_ADDR mapped and forces next publish.
            long addrBefore = frame.loadLongAcquire(HostAbi.HF_PLAYER_INV_ADDR);
            rt.invalidatePlayerInventory();
            checkEq(addrBefore, frame.loadLongAcquire(HostAbi.HF_PLAYER_INV_ADDR), "i199: addr stays mapped");
            check(rt.publishPlayerInventory(inv, 0), "i199: publish after invalidate succeeds");
            checkEq(3, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "i199: gen 3");

            final boolean[] accept = new boolean[] { false };
            final List<String> rejected = new ArrayList<String>();
            final List<Integer> appliedOps = new ArrayList<Integer>();
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onApplyInventoryCommand(PlayerInvSync.ValidatedCommand command) {
                    appliedOps.add(Integer.valueOf(command.opcode()));
                    return accept[0];
                }

                @Override
                public void onInventoryCommandRejected(int opcode, long playerEntityId) {
                    rejected.add(opcode + ":" + playerEntityId);
                }
            });

            // 1. Validation rejection (META_ID_INVALID) on local player invalidates local dedup & notifies listener.
            byte[] badMeta = PlayerInvSync.encodeSetPlayerSlotCmd(
                0, 32, cobbleHash, localPid, ComponentInternBridge.META_ID_INVALID);
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, badMeta, 0, badMeta.length)),
                "i199: push badMeta");
            rt.drainServerCommands();
            checkEq(0, appliedOps.size(), "i199: badMeta never reached listener");
            checkEq(1, rejected.size(), "i199: badMeta notified rejection");
            checkEq(HostAbi.CMD_SET_PLAYER_SLOT + ":" + localPid, rejected.get(0), "i199: badMeta reject key");
            checkEq(64, rt.playerInvSync().getSlot(localPid, 0).count(), "i199: badMeta kept mirror");
            check(rt.publishPlayerInventory(inv, 0), "i199: badMeta invalidated local dedup");
            checkEq(4, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "i199: gen 4");

            // 2. Listener rejection for CMD_SET_PLAYER_SLOT, CMD_SET_CARRIED, and CMD_DROP_ITEM.
            byte[] clearSlot = PlayerInvSync.encodeSetPlayerSlotCmd(0, 0, 0L, localPid, 0);
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, clearSlot, 0, clearSlot.length)),
                "i199: push clearSlot");
            rt.drainServerCommands();
            checkEq(2, rejected.size(), "i199: rejected set_slot notified");
            checkEq(64, rt.playerInvSync().getSlot(localPid, 0).count(), "i199: rejected set_slot kept mirror");
            check(rt.publishPlayerInventory(inv, 0), "i199: rejected set_slot invalidated local dedup");
            checkEq(5, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "i199: gen 5");

            byte[] clearCarried = PlayerInvSync.encodeSetCarriedCmd(0, 0, 0L, localPid);
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_CARRIED, 0, clearCarried, 0, clearCarried.length)),
                "i199: push clearCarried");
            rt.drainServerCommands();
            checkEq(3, rejected.size(), "i199: rejected set_carried notified");
            checkEq(4, rt.playerInvSync().getCarried(localPid).count(), "i199: rejected set_carried kept mirror");
            check(rt.publishPlayerInventory(inv, 0), "i199: rejected set_carried invalidated local dedup");
            checkEq(6, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "i199: gen 6");

            byte[] dropCmd = PlayerInvSync.encodeDropItemCmd(1, 0, cobbleHash, localPid);
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_DROP_ITEM, 0, dropCmd, 0, dropCmd.length)),
                "i199: push dropCmd");
            rt.drainServerCommands();
            checkEq(4, rejected.size(), "i199: rejected drop notified");
            check(rt.publishPlayerInventory(inv, 0), "i199: rejected drop invalidated local dedup");
            checkEq(7, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "i199: gen 7");

            // 3. Remote player rejection notifies listener without invalidating local player dedup.
            byte[] remoteClear = PlayerInvSync.encodeSetPlayerSlotCmd(0, 0, 0L, remotePid, 0);
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, remoteClear, 0, remoteClear.length)),
                "i199: push remoteClear");
            rt.drainServerCommands();
            checkEq(5, rejected.size(), "i199: remote reject notified");
            checkEq(HostAbi.CMD_SET_PLAYER_SLOT + ":" + remotePid, rejected.get(4), "i199: remote reject key");
            checkEq(32, rt.playerInvSync().getSlot(remotePid, 0).count(), "i199: remote mirror untouched");
            check(!rt.publishPlayerInventory(inv, 0), "i199: remote reject did not invalidate local dedup");

            // 4. Out-of-range slot 41 on CMD_SET_PLAYER_SLOT is rejected (41 is carried, not Inventory BODY).
            byte[] badSlot = PlayerInvSync.encodeSetPlayerSlotCmd(41, 1, cobbleHash, localPid, 0);
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, badSlot, 0, badSlot.length)),
                "i199: push badSlot 41");
            rt.drainServerCommands();
            checkEq(6, rejected.size(), "i199: slot 41 rejected");
            check(rt.publishPlayerInventory(inv, 0), "i199: slot 41 reject invalidated local dedup");
            checkEq(8, frame.getInt(HostAbi.HF_PLAYER_INV_GEN), "i199: gen 8");

            // 5. Accepted CMD_SET_PLAYER_SLOT (empty & offhand slot 40) and CMD_SET_CARRIED commit cleanly.
            accept[0] = true;
            byte[] setOffhand = PlayerInvSync.encodeSetPlayerSlotCmd(40, 8, pearlHash, localPid, 0);
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, clearSlot, 0, clearSlot.length)),
                "i199: push accepted clearSlot");
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, setOffhand, 0, setOffhand.length)),
                "i199: push accepted setOffhand");
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_CARRIED, 0, clearCarried, 0, clearCarried.length)),
                "i199: push accepted clearCarried");
            rt.drainServerCommands();
            checkEq(6, rejected.size(), "i199: accepted commands did not trigger rejection");
            check(rt.playerInvSync().getSlot(localPid, 0).isEmpty(), "i199: slot 0 cleared");
            checkEq(8, rt.playerInvSync().getSlot(localPid, 40).count(), "i199: offhand slot 40 set");
            checkEq(pearlHash, rt.playerInvSync().getSlot(localPid, 40).itemHash(), "i199: offhand itemHash");
            check(rt.playerInvSync().getCarried(localPid).isEmpty(), "i199: carried cleared");
        } finally {
            rt.shutdown();
        }
    }
    private static void testIssue255ItemDetailsCodecAndRings(Path tmp) throws Exception {
        // 1. Control records and invalid argument rejection.
        byte[] ctrl = new byte[ItemDetailsCodec.MID1_HEADER_BYTES];
        checkEq(0, ItemDetailsCodec.encodeControl(new byte[19], 0, ItemDetailsCodec.OP_CLEAR_ALL, 0L, 0), "i255: short ctrl rejected");
        checkEq(0, ItemDetailsCodec.encodeControl(ctrl, 0, ItemDetailsCodec.OP_SET, 1L, 0), "i255: OP_SET rejected in encodeControl");
        checkEq(0, ItemDetailsCodec.encodeControl(ctrl, 0, ItemDetailsCodec.OP_CLEAR_SLOT, 1L, -1), "i255: negative slot rejected");
        checkEq(20, ItemDetailsCodec.encodeControl(ctrl, 0, ItemDetailsCodec.OP_CLEAR_SLOT, 0x1_0000_0007L, 41), "i255: CLEAR_SLOT 20B");
        checkEq(ItemDetailsCodec.MID1_MAGIC, Xxh64.le32(ctrl, 0), "i255: ctrl magic");
        checkEq(1, ctrl[4] & 0xFF, "i255: ctrl version");
        checkEq(ItemDetailsCodec.OP_CLEAR_SLOT, ctrl[5], "i255: ctrl op");
        checkEq(0x1_0000_0007L, Xxh64.le64(ctrl, 8), "i255: ctrl owner_id");
        checkEq(41, Xxh64.le32(ctrl, 16), "i255: ctrl slot");

        // 2. Full OP_SET encoding: sword/book/potion metadata, exact LE layout, and damage clamping.
        byte[] buf = new byte[ItemDetailsCodec.MID1_MAX_RECORD_BYTES];
        long sharp = Xxh64.hash("minecraft:sharpness");
        long mend = Xxh64.hash("minecraft:mending");
        long pot = Xxh64.hash("minecraft:strong_healing");
        int flags = ItemDetailsCodec.FLAG_CUSTOM_NAME | ItemDetailsCodec.FLAG_UNBREAKABLE | ItemDetailsCodec.FLAG_STORED_ENCHANTS;
        int len = ItemDetailsCodec.encodeSet(
            buf, 0x1_0000_002AL, 3, 1, 9999, 1561, flags | (ItemDetailsCodec.FLAG_MASK + 1), pot,
            new long[] { sharp, mend }, new int[] { 5, 1 }, 2,
            "Dawnbreaker", "Dawnbreaker", "Chronicle", "Alex",
            List.of("Line one", "Line two"), List.of("Page 1", "", "Page 3"),
            null, false, false
        );
        int expectedLen = 20 + 40 + 2 * 12 + (2 + 3) * 2 + 11 + 11 + 9 + 4 + 8 + 8 + 6 + 0 + 6;
        checkEq(expectedLen, len, "i255: OP_SET exact byte length");
        checkEq(ItemDetailsCodec.MID1_MAGIC, Xxh64.le32(buf, 0), "i255: set magic");
        checkEq(ItemDetailsCodec.OP_SET, buf[5], "i255: set op");
        checkEq(0x1_0000_002AL, Xxh64.le64(buf, 8), "i255: set owner");
        checkEq(3, Xxh64.le32(buf, 16), "i255: set slot");
        checkEq(1, Xxh64.le32(buf, 20), "i255: max_stack");
        checkEq(1561, Xxh64.le32(buf, 24), "i255: damage clamped to max_damage");
        checkEq(1561, Xxh64.le32(buf, 28), "i255: max_damage");
        checkEq(flags, Xxh64.le32(buf, 32), "i255: unknown flag bits masked off");
        checkEq(pot, Xxh64.le64(buf, 36), "i255: potion_hash");
        checkEq(2, (buf[44] & 0xFF) | ((buf[45] & 0xFF) << 8), "i255: enchant_count");
        checkEq(2, (buf[46] & 0xFF) | ((buf[47] & 0xFF) << 8), "i255: lore_count");
        checkEq(3, (buf[48] & 0xFF) | ((buf[49] & 0xFF) << 8), "i255: page_count");
        checkEq(sharp, Xxh64.le64(buf, 60), "i255: ench[0].hash");
        checkEq(5, Xxh64.le32(buf, 68), "i255: ench[0].level");
        checkEq(mend, Xxh64.le64(buf, 72), "i255: ench[1].hash");
        checkEq(1, Xxh64.le32(buf, 80), "i255: ench[1].level");
        checkEq(0, ItemDetailsCodec.encodeSet(new byte[len - 1], 1L, 0, 1, 0, 0, 0, 0L,
            new long[] { sharp, mend }, new int[] { 5, 1 }, 2,
            "Dawnbreaker", "Dawnbreaker", "Chronicle", "Alex",
            List.of("Line one", "Line two"), List.of("Page 1", "", "Page 3"), null, false, false), "i255: short dst rejected");

        // 3. UTF-8 boundary-safe truncation (3-byte CJK + 4-byte surrogate pair) and 100-page malicious book cap.
        String cjk = "\u4E2D".repeat(200); // 600 UTF-8 bytes > MAX_NAME_BYTES (512); 170 * 3 = 510
        String emoji = "\uD83D\uDD25".repeat(200); // 800 UTF-8 bytes > 512; 128 * 4 = 512 (and 256 for title)
        int uLen = ItemDetailsCodec.encodeSet(
            buf, 1L, 0, 1, 0, 0, 0, 0L, null, null, 0,
            cjk, "a" + emoji, emoji, "", List.of(), List.of(), null, false, false
        );
        check(uLen > 60 && uLen <= ItemDetailsCodec.MID1_MAX_RECORD_BYTES, "i255: utf8 set encoded");
        checkEq(ItemDetailsCodec.FLAG_HAS_OTHER, Xxh64.le32(buf, 32), "i255: truncation sets FLAG_HAS_OTHER");
        int dispLen = (buf[50] & 0xFF) | ((buf[51] & 0xFF) << 8);
        int custLen = (buf[52] & 0xFF) | ((buf[53] & 0xFF) << 8);
        int titleLen = (buf[54] & 0xFF) | ((buf[55] & 0xFF) << 8);
        checkEq(510, dispLen, "i255: 3-byte UTF-8 floored to 510");
        checkEq(509, custLen, "i255: 1 + 127*4 = 509 does not split 4-byte emoji");
        checkEq(256, titleLen, "i255: title 64*4 = 256");
        java.nio.charset.CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
        dec.decode(ByteBuffer.wrap(buf, 60, dispLen));
        dec.reset().decode(ByteBuffer.wrap(buf, 60 + dispLen, custLen));
        dec.reset().decode(ByteBuffer.wrap(buf, 60 + dispLen + custLen, titleLen));

        ArrayList<String> hugePages = new ArrayList<>();
        String hugePage = "\u4E2D".repeat(12_000); // 36 KiB per page x 120 pages
        for (int i = 0; i < 120; i++) {
            hugePages.add(hugePage);
        }
        int bLen = ItemDetailsCodec.encodeSet(
            buf, 9L, 0, 1, 0, 0, 0, 0L, null, null, 0,
            "Big Book", "", "Big Book", "Evil", List.of(), hugePages, null, false, false
        );
        check(bLen > 60 && bLen <= ItemDetailsCodec.MID1_MAX_RECORD_BYTES, "i255: huge book bounded <= 36 KiB");
        checkEq(ItemDetailsCodec.FLAG_HAS_OTHER, Xxh64.le32(buf, 32), "i255: huge book sets FLAG_HAS_OTHER");
        int keptPages = (buf[48] & 0xFF) | ((buf[49] & 0xFF) << 8);
        check(keptPages > 0 && keptPages <= ItemDetailsCodec.MAX_BOOK_PAGES, "i255: keptPages in (0, 100]");
        int textStart = 60 + keptPages * 2;
        int totalText = bLen - textStart;
        check(totalText <= ItemDetailsCodec.MAX_TOTAL_TEXT_BYTES, "i255: totalText <= 32 KiB");
        int pCur = textStart + 8 + 8 + 4;
        for (int i = 0; i < keptPages; i++) {
            int pl = (buf[60 + i * 2] & 0xFF) | ((buf[60 + i * 2 + 1] & 0xFF) << 8);
            check(pl > 0 && pl <= ItemDetailsCodec.MAX_BOOK_PAGE_BYTES, "i255: page len bounded");
            dec.reset().decode(ByteBuffer.wrap(buf, pCur, pl));
            pCur += pl;
        }
        checkEq(bLen, pCur, "i255: huge book exact end offset");

        // Custom data is the last text, and is written whole or marked as too large.
        String snbt = "{\"id\":\"\u4E2D\"}";
        int budget = ItemDetailsCodec.MAX_TOTAL_TEXT_BYTES - 5;
        for (String data : new String[] {
            snbt, "x".repeat(budget), "x".repeat(budget + 1), "\u4E2D".repeat(budget / 3 + 1), null
        }) {
            int dLen = ItemDetailsCodec.encodeSet(
                buf, 1L, 0, 1, 0, 0, 0, 0L, null, null, 0,
                "Stone", "", "", "", List.of(), List.of(), data, false, false
            );
            byte[] utf8 = data == null ? new byte[0] : data.getBytes(StandardCharsets.UTF_8);
            boolean fits = utf8.length <= budget;
            checkEq(65 + (fits ? utf8.length : 0), dLen, "custom data: record length for " + utf8.length + " bytes");
            checkEq(fits ? utf8.length : ItemDetailsCodec.CUSTOM_DATA_TOO_LARGE,
                (buf[58] & 0xFF) | ((buf[59] & 0xFF) << 8), "custom data: length field for " + utf8.length + " bytes");
            checkEq(fits ? 0 : ItemDetailsCodec.FLAG_HAS_OTHER, Xxh64.le32(buf, 32), "custom data: too large sets HAS_OTHER");
            check(!fits || java.util.Arrays.equals(utf8, java.util.Arrays.copyOfRange(buf, 65, dLen)), "custom data: bytes");
        }
        int ovLen = ItemDetailsCodec.encodeSet(
            buf, 1L, 0, 1, 0, 0, 0, 0L, null, null, 0,
            "Stone", "", "", "", List.of(), List.of(), null, true, false
        );
        checkEq(65, ovLen, "custom data: explicit tooLarge emits no payload bytes");
        checkEq(ItemDetailsCodec.CUSTOM_DATA_TOO_LARGE, (buf[58] & 0xFF) | ((buf[59] & 0xFF) << 8),
            "custom data: explicit tooLarge marker");
        checkEq(ItemDetailsCodec.FLAG_HAS_OTHER, Xxh64.le32(buf, 32),
            "custom data: explicit tooLarge sets HAS_OTHER");

        // 4. Lazy SidebandRing publish, isUiActive/isWorldReadActive, disconnect CLEAR_ALL, shutdown clear.
        for (boolean dedicated : new boolean[] { true, false }) {
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(be, tmp.resolve(dedicated ? "i255-srv" : "i255-cli"), HostAbi.MC_26_4_1, true, false, dedicated);
            check(rt.init(0L), "i255: init dedicated=" + dedicated);
            check(!rt.isWorldReadActive() && !rt.isHudMirrorActive(), "i255: caps default false");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_HUD);
            rt.syncHooksMask();
            check(rt.isHudMirrorActive() == !dedicated && !rt.isWorldReadActive(), "i255: isHudMirrorActive tracks CAP_HUD on client");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) (HostAbi.CAP_HUD | HostAbi.CAP_WORLD_READ));
            rt.syncHooksMask();
            check(rt.isHudMirrorActive() == !dedicated && rt.isWorldReadActive(), "i255: both caps active");

            // Lazy: unallocated before first publish, and disconnect does not allocate.
            checkEq(0L, rt.playerItemDetailsRingAddress(), "i255: player ring lazy");
            checkEq(0L, rt.menuItemDetailsRingAddress(), "i255: menu ring lazy");
            rt.onDisconnect();
            checkEq(0L, rt.playerItemDetailsRingAddress(), "i255: disconnect keeps player ring unallocated");
            check(!rt.publishPlayerItemDetails(new byte[10], 0, 10), "i255: short player record rejected");
            check(!rt.publishMenuItemDetails(new byte[ItemDetailsCodec.MID1_MAX_RECORD_BYTES + 1], 0,
                ItemDetailsCodec.MID1_MAX_RECORD_BYTES + 1), "i255: oversized menu record rejected");

            check(rt.publishPlayerItemDetails(buf, 0, bLen), "i255: publish player MID1");
            check(rt.publishMenuItemDetails(ctrl, 0, 20), "i255: publish menu MID1");
            OffHeapRegion pReg = rt.playerItemDetailsRingForTest();
            OffHeapRegion mReg = rt.menuItemDetailsRingForTest();
            check(pReg != null && mReg != null, "i255: rings allocated");
            check(be.configs.get(HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING).startsWith(Long.toUnsignedString(pReg.address()) + ":"),
                "i255: player ring cfg published");
            check(be.configs.get(HostCoreRuntime.CFG_MENU_ITEM_DETAILS_RING).startsWith(Long.toUnsignedString(mReg.address()) + ":"),
                "i255: menu ring cfg published");

            // Disconnect drops stale queued records and leaves a single 20-byte MID1_OP_CLEAR_ALL.
            rt.onDisconnect();
            DualSpscRing pRing = DualSpscRing.attach(pReg);
            DualSpscRing mRing = DualSpscRing.attach(mReg);
            byte[] popped = new byte[64];
            checkEq(20, pRing.tryPop(popped), "i255: player ring has CLEAR_ALL after disconnect");
            checkEq(ItemDetailsCodec.OP_CLEAR_ALL, popped[5], "i255: player CLEAR_ALL op");
            checkEq(-1, pRing.tryPop(popped), "i255: player ring otherwise empty");
            checkEq(20, mRing.tryPop(popped), "i255: menu ring has CLEAR_ALL after disconnect");
            checkEq(ItemDetailsCodec.OP_CLEAR_ALL, popped[5], "i255: menu CLEAR_ALL op");
            checkEq(-1, mRing.tryPop(popped), "i255: menu ring otherwise empty");

            rt.shutdown();
            checkEq("", be.configs.get(HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING), "i255: player ring cleared on shutdown");
            checkEq("", be.configs.get(HostCoreRuntime.CFG_MENU_ITEM_DETAILS_RING), "i255: menu ring cleared on shutdown");
            check(rt.playerItemDetailsRingForTest() == null && rt.menuItemDetailsRingForTest() == null, "i255: rings released");
        }
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i255: ABI_SCHEMA_HASH preserved");
    }

    private static void testIssue329EntityExtrasCodecAndSummary(Path tmp) throws Exception {
        // 1. Header and remove validation.
        byte[] hdr = new byte[EntityExtrasCodec.HEADER_BYTES];
        checkEq(0, EntityExtrasCodec.encodeHeader(new byte[15], 0, 0, 0, 1), "i329: short header rejected");
        checkEq(0, EntityExtrasCodec.encodeHeader(hdr, 0, 2, 0, 1), "i329: unknown flag rejected");
        checkEq(0, EntityExtrasCodec.encodeHeader(hdr, 0, 0, EntityExtrasCodec.MAX_RECORDS_PER_BATCH + 1, 1),
            "i329: excess record count rejected");
        checkEq(16, EntityExtrasCodec.encodeHeader(hdr, 0, EntityExtrasCodec.FLAG_CLEAR_ALL, 0, 7), "i329: clear header");
        checkEq(EntityExtrasCodec.EEX1_MAGIC, Xxh64.le32(hdr, 0), "i329: EEX1 magic");
        checkEq(EntityExtrasCodec.EEX1_VERSION, hdr[4], "i329: EEX1 version");
        checkEq(EntityExtrasCodec.FLAG_CLEAR_ALL, hdr[5], "i329: EEX1 flags");
        checkEq(7, Xxh64.le32(hdr, 12), "i329: EEX1 tick");

        byte[] rm = new byte[EntityExtrasCodec.RECORD_HEADER_BYTES];
        checkEq(0, EntityExtrasCodec.encodeRemove(rm, 0, 0L), "i329: zero eid remove rejected");
        checkEq(0, EntityExtrasCodec.encodeRemove(new byte[11], 0, 5L), "i329: short remove rejected");
        checkEq(12, EntityExtrasCodec.encodeRemove(rm, 0, 0x1_0000_002AL), "i329: remove 12B");
        checkEq(EntityExtrasCodec.OP_REMOVE, rm[8], "i329: remove op");

        // 2. ItemDetailsCodec.copySummaryFromMid1Set and encodeSummary clamping.
        byte[] mid1 = new byte[ItemDetailsCodec.MID1_MAX_RECORD_BYTES];
        int mLen = ItemDetailsCodec.encodeSet(
            mid1, 0L, 0, 1, 42, 250,
            ItemDetailsCodec.FLAG_CUSTOM_NAME | ItemDetailsCodec.FLAG_UNBREAKABLE,
            0x0102_0304_0506_0708L,
            new long[] { 11L, 22L }, new int[] { 1, 5 }, 2,
            "Blade", "Blade", "", "", java.util.List.of("line1"), java.util.List.of(), null, false, false
        );
        check(mLen >= 60, "i329: mid1 encoded");
        byte[] sum = new byte[ItemDetailsCodec.SUMMARY_BYTES];
        checkEq(0, ItemDetailsCodec.copySummaryFromMid1Set(mid1, 59, sum, 0), "i329: short mid1 rejected");
        checkEq(36, ItemDetailsCodec.copySummaryFromMid1Set(mid1, mLen, sum, 0), "i329: summary 36B");
        checkEq(1, Xxh64.le32(sum, 0), "i329: summary maxStack");
        checkEq(42, Xxh64.le32(sum, 4), "i329: summary damage");
        checkEq(250, Xxh64.le32(sum, 8), "i329: summary maxDamage");
        checkEq(ItemDetailsCodec.FLAG_CUSTOM_NAME | ItemDetailsCodec.FLAG_UNBREAKABLE, Xxh64.le32(sum, 12), "i329: summary flags");
        checkEq(0x0506_0708, Xxh64.le32(sum, 16), "i329: summary potion lo");
        checkEq(0x0102_0304, Xxh64.le32(sum, 20), "i329: summary potion hi");
        checkEq(2, Xxh64.le32(sum, 24), "i329: summary ench count");
        checkEq(1, Xxh64.le32(sum, 28), "i329: summary lore lines");
        checkEq(0, Xxh64.le32(sum, 32), "i329: summary book pages");

        byte[] clamped = new byte[ItemDetailsCodec.SUMMARY_BYTES];
        checkEq(36, ItemDetailsCodec.encodeSummary(clamped, 0, 64, 999, 100, 0xFFFF_FFFF, 0L, 99, 0, 0), "i329: clamped summary");
        checkEq(100, Xxh64.le32(clamped, 4), "i329: damage clamped");
        checkEq(ItemDetailsCodec.MAX_ENCHANTMENTS, Xxh64.le32(clamped, 24), "i329: ench clamped");
        checkEq(ItemDetailsCodec.FLAG_MASK, Xxh64.le32(clamped, 12), "i329: flags masked + HAS_OTHER");

        // 3. UTF-8 boundary-safe custom name encoding (including surrogate pair at offset 511).
        check(EntityExtrasCodec.encodeCustomName(null) == null, "i329: null custom name stays null");
        checkEq(0, EntityExtrasCodec.encodeCustomName("").length, "i329: empty custom name is 0B");
        String surr = "a".repeat(511) + "\uD83D\uDE00";
        byte[] surrBytes = EntityExtrasCodec.encodeCustomName(surr);
        checkEq(511, surrBytes.length, "i329: surrogate pair at 511 dropped cleanly");
        String threeByte = "\u4E2D".repeat(200); // 600 UTF-8 bytes -> 170 * 3 = 510 bytes
        byte[] tbBytes = EntityExtrasCodec.encodeCustomName(threeByte);
        checkEq(510, tbBytes.length, "i329: 3-byte UTF-8 truncated on boundary");

        // 4. Compact 28B unnamed/empty-handed record + full record with stack & summary.
        byte[] batch = new byte[1024];
        int pos = EntityExtrasCodec.HEADER_BYTES;
        int wCompact = EntityExtrasCodec.encodeSet(
            batch, pos, 0x1_0000_0001L, true, 0x11L, 0x22L, null, null, null, null, null
        );
        checkEq(28, wCompact, "i329: unnamed empty-handed is 28B");
        checkEq(EntityExtrasCodec.HAS_UUID, batch[pos + 9], "i329: compact mask is HAS_UUID only");
        pos += wCompact;

        byte[] stack24 = new byte[PlayerInvSync.PLAYER_SLOT_BYTES];
        check(PlayerInvSync.encodeStackLe(stack24, 0, 0xABCDL, 1, 1, 55), "i329: encodeStackLe");
        checkEq(0, EntityExtrasCodec.encodeSet(batch, pos, 0x1_0000_0002L, false, 0L, 0L, null, stack24, null, null, null),
            "i329: missing summary rejected for non-empty stack");
        int wFull = EntityExtrasCodec.encodeSet(
            batch, pos, 0x1_0000_0002L, true, 0x33L, 0x44L,
            tbBytes, stack24, sum, new byte[24], null
        );
        checkEq(12 + 16 + 60 + 510, wFull, "i329: full record omits empty off-hand");
        checkEq(EntityExtrasCodec.HAS_UUID | EntityExtrasCodec.HAS_CUSTOM_NAME | EntityExtrasCodec.HAS_MAIN_ITEM,
            batch[pos + 9], "i329: full record mask");
        pos += wFull;

        int wEmptyName = EntityExtrasCodec.encodeSet(
            batch, pos, 0x1_0000_0003L, false, 0L, 0L, new byte[0], null, null, null, null
        );
        checkEq(12, wEmptyName, "i329: explicit empty name is 12B");
        checkEq(EntityExtrasCodec.HAS_CUSTOM_NAME, batch[pos + 9], "i329: explicit empty name sets HAS_CUSTOM_NAME");
        pos += wEmptyName;

        // 4b. Issue #455: trailing 8-byte server-side attack target (HAS_TARGET = 16).
        checkEq(1029, EntityExtrasCodec.MAX_RECORD_BYTES, "i455: MAX_RECORD_BYTES is 1029");
        checkEq(36, EntityExtrasCodec.setRecordSize(true, -1, false, false, true), "i455: uuid+target size");
        checkEq(20, EntityExtrasCodec.setRecordSize(false, -1, false, false, true), "i455: target-only size");
        checkEq(0, EntityExtrasCodec.encodeSet(
            new byte[35], 0, 0x1_0000_0004L, true, 0x55L, 0x66L, null, null, null, null, null, 0x1_0000_0099L
        ), "i455: short target buffer rejected");
        int wZeroTarget = EntityExtrasCodec.encodeSet(
            new byte[64], 0, 0x1_0000_0004L, true, 0x55L, 0x66L, null, null, null, null, null, 0L
        );
        checkEq(28, wZeroTarget, "i455: zero target omits HAS_TARGET");
        byte[] name4 = EntityExtrasCodec.encodeCustomName("Grim");
        long wantTarget = 0x1_0000_0099L;
        int wTarget = EntityExtrasCodec.encodeSet(
            batch, pos, 0x1_0000_0004L, true, 0x55L, 0x66L, name4, stack24, sum, null, null, wantTarget
        );
        checkEq(12 + 16 + 60 + 4 + 8, wTarget, "i455: full record with trailing target");
        checkEq(EntityExtrasCodec.HAS_UUID | EntityExtrasCodec.HAS_CUSTOM_NAME
                | EntityExtrasCodec.HAS_MAIN_ITEM | EntityExtrasCodec.HAS_TARGET,
            batch[pos + 9] & 0xFF, "i455: HAS_TARGET mask bit set");
        long gotTarget = ByteBuffer.wrap(batch, pos + wTarget - 8, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
        checkEq(wantTarget, gotTarget, "i455: trailing LE target entity ID");
        pos += wTarget;
        checkEq(16, EntityExtrasCodec.encodeHeader(batch, 0, 0, 4, 9), "i329: batch header");

        // 4c. Worn item slots (HAS_WORN_ITEMS = 32, trailing 1-byte bitmap + 60 B per set slot).
        byte[] worn = new byte[EntityExtrasCodec.MAX_RECORD_BYTES];
        byte[][] stacks = new byte[EntityExtrasCodec.ITEM_SLOTS][PlayerInvSync.PLAYER_SLOT_BYTES];
        byte[][] summaries = new byte[EntityExtrasCodec.ITEM_SLOTS][];
        for (int slot = 0; slot < EntityExtrasCodec.ITEM_SLOTS; slot++) {
            summaries[slot] = sum;
            check(PlayerInvSync.encodeStackLe(stacks[slot], 0, 0x100L + slot, 1, 1, 0), "worn: encodeStackLe " + slot);
        }
        byte[] longestName = "n".repeat(EntityExtrasCodec.MAX_CUSTOM_NAME_BYTES).getBytes(StandardCharsets.UTF_8);
        checkEq(EntityExtrasCodec.MAX_RECORD_BYTES,
            EntityExtrasCodec.encodeSet(worn, 0, 5L, true, 1L, 2L, longestName, stacks, summaries, 9L),
            "worn: every field at its longest fills MAX_RECORD_BYTES");
        checkEq(0x3F, worn[9] & 0xFF, "worn: every mask bit set");
        int wornAt = 28 + 2 * EntityExtrasCodec.ITEM_BYTES + longestName.length + EntityExtrasCodec.TARGET_BYTES;
        checkEq(0xFC, worn[wornAt] & 0xFF, "worn: slot bitmap follows the target");
        for (int slot = 0; slot < EntityExtrasCodec.ITEM_SLOTS; slot++) {
            int at = slot < 2 ? 28 + slot * EntityExtrasCodec.ITEM_BYTES
                : wornAt + 1 + (slot - 2) * EntityExtrasCodec.ITEM_BYTES;
            checkEq(0x100 + slot, Xxh64.le32(worn, at), "worn: slot order " + slot);
        }
        checkEq(0, EntityExtrasCodec.encodeSet(new byte[EntityExtrasCodec.MAX_RECORD_BYTES - 1], 0, 5L, true, 1L, 2L,
            longestName, stacks, summaries, 9L), "worn: short buffer rejected");
        summaries[5] = null;
        checkEq(0, EntityExtrasCodec.encodeSet(worn, 0, 5L, false, 0L, 0L, null, stacks, summaries, 0L),
            "worn: missing summary rejected");
        summaries[5] = sum;
        for (int slot = 0; slot < EntityExtrasCodec.ITEM_SLOTS; slot++) {
            stacks[slot] = slot == 5 ? stacks[slot] : null;
        }
        checkEq(12 + 1 + 60, EntityExtrasCodec.encodeSet(worn, 0, 5L, false, 0L, 0L, null, stacks, summaries, 0L),
            "worn: helmet only is 73B");
        checkEq(EntityExtrasCodec.HAS_WORN_ITEMS, worn[9] & 0xFF, "worn: helmet only mask");
        checkEq(1 << 5, worn[12] & 0xFF, "worn: helmet only slot bitmap");
        checkEq(0, EntityExtrasCodec.setRecordSize(false, -1, null, false), "worn: null stacks size rejected");
        checkEq(0, EntityExtrasCodec.setRecordSize(false, -1, new byte[2][], false), "worn: short stacks size rejected");
        checkEq(0, EntityExtrasCodec.encodeSet(worn, 0, 5L, false, 0L, 0L, null, null, summaries, 0L),
            "worn: null stacks rejected");
        checkEq(0, EntityExtrasCodec.encodeSet(worn, 0, 5L, false, 0L, 0L, null, stacks, null, 0L),
            "worn: null summaries rejected");
        checkEq(0, EntityExtrasCodec.encodeSet(worn, 0, 5L, false, 0L, 0L, null, new byte[2][], summaries, 0L),
            "worn: wrong stack slot count rejected");
        checkEq(0, EntityExtrasCodec.encodeSet(worn, 0, 5L, false, 0L, 0L, null, stacks, new byte[2][], 0L),
            "worn: wrong summary slot count rejected");

        // 4d. ComponentInternBridge.emittedDeltaBytes stays monotonic across insert, eviction, reject, and clear.
        boolean[] acceptDelta = { true };
        long[] seenDeltaBytes = { 0L };
        ComponentInternBridge deltaBridge = new ComponentInternBridge(1, 4096L, (ch, id, f, o, l) -> {
            if (!acceptDelta[0]) {
                return false;
            }
            seenDeltaBytes[0] += l;
            return true;
        });
        byte[] dp1 = ComponentInternBridge.encodePatchChecked(List.of(
            ComponentInternBridge.ComponentEntry.present(
                ComponentInternBridge.KEY_CUSTOM_NAME, "one".getBytes(StandardCharsets.UTF_8))));
        byte[] dp2 = ComponentInternBridge.encodePatchChecked(List.of(
            ComponentInternBridge.ComponentEntry.present(
                ComponentInternBridge.KEY_CUSTOM_NAME, "two".getBytes(StandardCharsets.UTF_8))));
        byte[] dp3 = ComponentInternBridge.encodePatchChecked(List.of(
            ComponentInternBridge.ComponentEntry.present(
                ComponentInternBridge.KEY_CUSTOM_NAME, "six".getBytes(StandardCharsets.UTF_8))));
        int dm1 = deltaBridge.internCanonical(dp1);
        check(ComponentInternBridge.isJvmMetaId(dm1), "deltaBytes: intern 1");
        long after1 = deltaBridge.emittedDeltaBytes();
        checkEq(seenDeltaBytes[0], after1, "deltaBytes: matches insert 1");
        check(deltaBridge.release(dm1), "deltaBytes: release 1");
        int dm2 = deltaBridge.internCanonical(dp2);
        check(ComponentInternBridge.isJvmMetaId(dm2), "deltaBytes: intern 2 evicts 1");
        long after2 = deltaBridge.emittedDeltaBytes();
        checkEq(after1 + ComponentInternBridge.DELTA_HEADER_BYTES + ComponentInternBridge.DELTA_HEADER_BYTES + dp2.length,
            after2, "deltaBytes: grows across eviction even while liveBytes stays flat");
        checkEq(seenDeltaBytes[0], after2, "deltaBytes: matches sink total");
        check(deltaBridge.release(dm2), "deltaBytes: release 2");
        acceptDelta[0] = false;
        checkEq(ComponentInternBridge.META_ID_INVALID, deltaBridge.internCanonical(dp3), "deltaBytes: rejected");
        checkEq(after2, deltaBridge.emittedDeltaBytes(), "deltaBytes: unchanged on rejected delta");
        deltaBridge.clear();
        checkEq(after2, deltaBridge.emittedDeltaBytes(), "deltaBytes: monotonic across clear");

        // 5. Publish onto entity_mirror_ring and verify disconnect clears ring & bumps componentBridgeEpoch.
        MockBackend be = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(be, tmp.resolve("i329-srv"), HostAbi.MC_26_4_1, true, false, true);
        check(rt.init(0L), "i329: init");
        try {
            long ep0 = rt.componentBridgeEpoch();
            check(rt.publishEntityMirrorBatch(batch, 0, pos), "i329: publish EEX1 batch");
            OffHeapRegion reg = rt.entityMirrorRing();
            check(reg != null, "i329: entity mirror ring allocated");
            rt.onDisconnect();
            check(rt.componentBridgeEpoch() > ep0, "i329: disconnect bumps componentBridgeEpoch");
            DualSpscRing ring = DualSpscRing.attach(reg);
            checkEq(-1, ring.tryPop(new byte[64]), "i329: disconnect clears entity mirror ring");
        } finally {
            rt.shutdown();
        }
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i329: ABI_SCHEMA_HASH preserved");
    }
    private static void testIssue534EntityAliasCodecAndTracker(Path tmp) throws Exception {
        // 1. Header and record encoding + validation.
        long t1 = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 1L;
        long t2 = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 2L;
        long t3 = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 3L;
        long t4 = (EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32) | 4L;
        long tZero = EntityAliasCodec.TRANSIENT_ENTITY_GEN << 32;
        long l1 = EntityAliasCodec.liveEntityId(0x13E);
        long l2 = EntityAliasCodec.liveEntityId(0x13F);
        check(EntityAliasCodec.isTransientId(t1), "i534: t1 transient");
        check(!EntityAliasCodec.isTransientId(0L) && !EntityAliasCodec.isTransientId(tZero)
            && !EntityAliasCodec.isTransientId(l1), "i534: non-transient rejected");
        check(EntityAliasCodec.isValidLiveId(l1), "i534: l1 valid live");
        check(!EntityAliasCodec.isValidLiveId(0L) && !EntityAliasCodec.isValidLiveId(1L << 32)
            && !EntityAliasCodec.isValidLiveId(t1), "i534: invalid live rejected");

        byte[] hdr = new byte[EntityAliasCodec.BATCH_HEADER_BYTES];
        checkEq(0, EntityAliasCodec.encodeBatchHeader(new byte[19], 0, 0, 0, 1), "i534: short header");
        checkEq(0, EntityAliasCodec.encodeBatchHeader(hdr, 0, 2, 0, 1), "i534: unknown flag");
        checkEq(0, EntityAliasCodec.encodeBatchHeader(hdr, 0, 0, EntityAliasCodec.MAX_RECORDS_PER_BATCH + 1, 1),
            "i534: over-cap count");
        checkEq(20, EntityAliasCodec.encodeBatchHeader(hdr, 0, EntityAliasCodec.FLAG_CLEAR_ALL, 2, 42),
            "i534: valid header");
        ByteBuffer hb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(EntityAliasCodec.MEM1_MAGIC, hb.getInt(0), "i534: MEM1 magic");
        checkEq(EntityAliasCodec.MEM1_FLAG_HAS_ENTITY_ALIASES, hb.getShort(4) & 0xFFFF, "i534: bit 11 flag");
        checkEq(0, hb.getShort(6) & 0xFFFF, "i534: player_count 0");
        checkEq(0, hb.getInt(8), "i534: entity_count 0");
        checkEq(42, hb.getInt(12), "i534: tick");
        checkEq(2, hb.getShort(16) & 0xFFFF, "i534: alias count");
        checkEq(EntityAliasCodec.FLAG_CLEAR_ALL, hb.getShort(18) & 0xFFFF, "i534: alias flags");

        byte[] rec = new byte[EntityAliasCodec.RECORD_BYTES];
        checkEq(0, EntityAliasCodec.encodeRecord(new byte[15], 0, t1, l1), "i534: short record");
        checkEq(0, EntityAliasCodec.encodeRecord(rec, 0, l1, l2), "i534: non-transient key");
        checkEq(0, EntityAliasCodec.encodeRecord(rec, 0, t1, t2), "i534: transient target");
        checkEq(0, EntityAliasCodec.encodeRecord(rec, 0, t1, 1L << 32), "i534: zero low32 target");
        checkEq(16, EntityAliasCodec.encodeRecord(rec, 0, t1, 0L), "i534: removal record");
        checkEq(16, EntityAliasCodec.encodeRecord(rec, 0, t1, l1), "i534: bind record");

        // 2. Tracker: validation, unpublished bind+unbind cancellation, cap/overflow, 1:1 rebind.
        EntityAliasCodec.Tracker tr = new EntityAliasCodec.Tracker(3);
        check(!tr.bind(tZero, 10) && !tr.bind(l1, 10) && !tr.bind(t1, 0), "i534: invalid binds rejected");
        check(tr.bind(t1, 10), "i534: bind t1");
        check(tr.unbind(t1), "i534: unbind unpublished t1");
        checkEq(0, tr.pendingCount(), "i534: unpublished unbind cancels pending delta");
        check(!tr.hasPending(), "i534: nothing pending after cancel");

        check(tr.bind(t1, 0x13E), "i534: bind t1->0x13E");
        check(tr.bind(t2, 0x13F), "i534: bind t2->0x13F");
        check(tr.bind(t3, 0x140), "i534: bind t3->0x140");
        check(!tr.bind(t4, 0x141), "i534: 4th bind rejected at cap 3");
        checkEq(0x13E, tr.getMcId(t1), "i534: getMcId t1");
        checkEq(0, tr.getMcId(t4), "i534: getMcId t4 absent");
        check(!tr.unbindIfMatches(t1, 999), "i534: unbindIfMatches mismatch");

        // 3. Ring-full retry and partial multi-batch flush (buffer fits 2 records = 52 B).
        byte[] smallBuf = new byte[EntityAliasCodec.BATCH_HEADER_BYTES + 2 * EntityAliasCodec.RECORD_BYTES];
        java.util.ArrayList<byte[]> sent = new java.util.ArrayList<>();
        checkEq(0, tr.flush((b, o, l) -> false, smallBuf, 1), "i534: full ring sends 0");
        checkEq(3, tr.pendingCount(), "i534: all 3 retained on ring-full");
        checkEq(0, tr.publishedCount(), "i534: none marked published on ring-full");

        // Accept first batch (2 records), reject second batch (1 record).
        int[] calls = new int[1];
        checkEq(1, tr.flush((b, o, l) -> {
            if (calls[0]++ == 0) {
                sent.add(Arrays.copyOfRange(b, o, o + l));
                return true;
            }
            return false;
        }, smallBuf, 2), "i534: partial flush sends 1 batch");
        checkEq(2, tr.publishedCount(), "i534: 2 published");
        checkEq(1, tr.pendingCount(), "i534: 1 retained for retry");
        checkEq(1, tr.flush((b, o, l) -> {
            sent.add(Arrays.copyOfRange(b, o, o + l));
            return true;
        }, smallBuf, 3), "i534: retry flushes remainder");
        checkEq(3, tr.publishedCount(), "i534: all 3 published");
        check(!tr.hasPending(), "i534: drained");

        // 4. Prune removes dead entries and queues removal BEFORE subsequent bind in FIFO order.
        checkEq(1, tr.prune(id -> id != 0x13F), "i534: prune removes 0x13F");
        checkEq(0, tr.getMcId(t2), "i534: t2 removed");
        check(tr.bind(t4, 0x141), "i534: t4 fits after prune");
        sent.clear();
        byte[] buf = new byte[256];
        checkEq(1, tr.flush((b, o, l) -> {
            sent.add(Arrays.copyOfRange(b, o, o + l));
            return true;
        }, buf, 4), "i534: flush removal + bind");
        ByteBuffer fb = ByteBuffer.wrap(sent.get(0)).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(2, fb.getShort(16) & 0xFFFF, "i534: 2 records");
        checkEq(t2, fb.getLong(20), "i534: removal emitted first");
        checkEq(0L, fb.getLong(28), "i534: removal liveId is 0");
        checkEq(t4, fb.getLong(36), "i534: bind emitted second");
        checkEq(EntityAliasCodec.liveEntityId(0x141), fb.getLong(44), "i534: bind liveId");

        // 1:1 rebind of an existing mcId unbinds the old transient ID and stays at cap.
        check(tr.bind(t2, 0x13E), "i534: rebind mcId 0x13E to t2");
        checkEq(0, tr.getMcId(t1), "i534: old t1 evicted on mcId rebind");
        checkEq(0x13E, tr.getMcId(t2), "i534: t2 owns 0x13E");
        check(tr.unbindByMcId(0x140), "i534: unbindByMcId t3");
        checkEq(0, tr.getMcId(t3), "i534: t3 gone");

        // 5. onInactive emits CLEAR_ALL (retrying on ring-full) and republishes live entries later.
        check(!tr.onInactive((b, o, l) -> false, buf, 5), "i534: onInactive ring-full");
        check(tr.isPendingClearAll(), "i534: clear-all stays pending");
        sent.clear();
        check(tr.onInactive((b, o, l) -> {
            sent.add(Arrays.copyOfRange(b, o, o + l));
            return true;
        }, buf, 6), "i534: onInactive clear-all sent");
        checkEq(EntityAliasCodec.BATCH_HEADER_BYTES, sent.get(0).length, "i534: 20B clear-all");
        check(!tr.onInactive((b, o, l) -> { throw new AssertionError("unexpected"); }, buf, 7),
            "i534: repeated onInactive is idle");
        checkEq(2, tr.pendingCount(), "i534: 2 live bindings queued for reactivation");
        checkEq(1, tr.flush((b, o, l) -> true, buf, 8), "i534: republish on reactivation");
        checkEq(2, tr.publishedCount(), "i534: 2 republished");

        // 6. clear(true) queues CLEAR_ALL; clear(false) clears silently; HostCoreRuntime ring publish.
        tr.clear(true);
        check(tr.isEmpty() && tr.isPendingClearAll(), "i534: clear(true) queues CLEAR_ALL");
        MockBackend be = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(be, tmp.resolve("i534-srv"), HostAbi.MC_26_4_1, true, false, true);
        check(rt.init(0L), "i534: init");
        try {
            check(tr.bind(t1, 0x13E), "i534: bind new world t1");
            checkEq(1, tr.flush(rt::publishEntityMirrorBatch, buf, 9), "i534: publish to entity_mirror_ring");
            OffHeapRegion reg = rt.entityMirrorRing();
            check(reg != null, "i534: ring allocated");
            DualSpscRing ring = DualSpscRing.attach(reg);
            byte[] popped = new byte[64];
            int got = ring.tryPop(popped);
            checkEq(36, got, "i534: popped 36B MEM1 alias batch");
            ByteBuffer pb = ByteBuffer.wrap(popped, 0, got).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(EntityAliasCodec.FLAG_CLEAR_ALL, pb.getShort(18) & 0xFFFF, "i534: CLEAR_ALL carried");
            checkEq(t1, pb.getLong(20), "i534: popped tid");
            checkEq(l1, pb.getLong(28), "i534: popped lid");
            check(tr.bind(t2, 0x13F), "i534: bind t2 before disconnect");
            checkEq(1, tr.flush(rt::publishEntityMirrorBatch, buf, 10), "i534: publish t2");
            rt.onDisconnect();
            tr.clear(false);
            check(!tr.hasPending() && tr.isEmpty(), "i534: clear(false) silent");
            checkEq(-1, ring.tryPop(popped), "i534: disconnect clears ring");
        } finally {
            rt.shutdown();
        }
        checkEq(HostCoreRuntime.COMPILED_ABI_SCHEMA_HASH, HostAbi.ABI_SCHEMA_HASH, "i534: ABI_SCHEMA_HASH preserved");
    }
    private static void testIssue306RegistryIdsCodecAndRegions(Path tmp) throws Exception {
        checkEq("marrow.registry_ids_static_region", HostCoreRuntime.CFG_REGISTRY_IDS_STATIC_REGION,
            "i306: static cfg key");
        checkEq("marrow.registry_ids_dynamic_region", HostCoreRuntime.CFG_REGISTRY_IDS_DYNAMIC_REGION,
            "i306: dynamic cfg key");

        // 1. LineBuffer / encodeLines: preserves exact order, enforces caps, rejects invalid IDs.
        byte[] itemLines = RegistryIdsCodec.encodeLines(
            java.util.List.of("minecraft:air", "minecraft:stone", "mekanism:osmium_ingot"),
            4096, 16
        );
        check(itemLines != null, "i306: item lines encoded");
        checkEq("minecraft:air\nminecraft:stone\nmekanism:osmium_ingot\n",
            new String(itemLines, StandardCharsets.UTF_8), "i306: exact order and LF");
        byte[] emptyLines = RegistryIdsCodec.encodeLines(java.util.List.of(), 0, 0);
        check(emptyLines != null && emptyLines.length == 0, "i306: empty registry lines");
        check(RegistryIdsCodec.encodeLines(java.util.List.of("minecraft:air"), 13, 16) == null,
            "i306: byte cap enforced (needs 14 B with LF)");
        check(RegistryIdsCodec.encodeLines(java.util.List.of("minecraft:air"), 14, 16) != null,
            "i306: exact byte cap accepted");
        check(RegistryIdsCodec.encodeLines(java.util.List.of("a:b", "c:d"), 64, 1) == null,
            "i306: entry cap enforced");
        check(RegistryIdsCodec.encodeLines(java.util.List.of(""), 64, 4) == null, "i306: empty id rejected");
        check(RegistryIdsCodec.encodeLines(java.util.List.of("a:b\nc:d"), 64, 4) == null, "i306: LF rejected");
        check(RegistryIdsCodec.encodeLines(java.util.List.of("a:b\r"), 64, 4) == null, "i306: CR rejected");
        check(RegistryIdsCodec.encodeLines(java.util.List.of("a:b\0"), 64, 4) == null, "i306: NUL rejected");
        String hugeId = "m:" + "x".repeat(RegistryIdsCodec.MAX_ID_UTF8_BYTES);
        check(RegistryIdsCodec.encodeLines(java.util.List.of(hugeId), 16_384, 4) == null,
            "i306: oversized id rejected");

        // 2. MRG1 encoding: unsigned u64 sort, binary-search lookup, empty registry, duplicate rejection.
        long hHigh = -2L; // 0xFFFF_FFFF_FFFF_FFFE (unsigned largest)
        long hLow = 5L;
        long hItem = Xxh64.hash(RegistryIdsCodec.REG_ITEM);
        byte[] staticMrg1 = RegistryIdsCodec.encode(java.util.List.of(
            new RegistryIdsCodec.RegistryEntry(hHigh, "mod:z\n".getBytes(StandardCharsets.UTF_8)),
            new RegistryIdsCodec.RegistryEntry(hItem, itemLines),
            new RegistryIdsCodec.RegistryEntry(hLow, new byte[0])
        ));
        check(staticMrg1 != null && RegistryIdsCodec.hasValidHeader(staticMrg1), "i306: static MRG1 valid");
        checkEq(RegistryIdsCodec.MRG1_MAGIC, Xxh64.le32(staticMrg1, 0), "i306: magic");
        checkEq(1, Xxh64.le32(staticMrg1, 4), "i306: version");
        checkEq(3, Xxh64.le32(staticMrg1, 8), "i306: count");
        checkEq(hLow, Xxh64.le64(staticMrg1, 16), "i306: sorted[0] lowest unsigned");
        checkEq(hHigh, Xxh64.le64(staticMrg1, 16 + 2 * 16), "i306: sorted[2] highest unsigned");
        check(Arrays.equals(itemLines, RegistryIdsCodec.findPayload(staticMrg1, hItem)), "i306: find item");
        byte[] foundEmpty = RegistryIdsCodec.findPayload(staticMrg1, hLow);
        check(foundEmpty != null && foundEmpty.length == 0, "i306: find empty registry");
        check(RegistryIdsCodec.findPayload(staticMrg1, 999L) == null, "i306: find missing");
        check(RegistryIdsCodec.encode(java.util.List.of(
            new RegistryIdsCodec.RegistryEntry(hItem, itemLines)
        ), 32) == null, "i306: encode returns null when exceeding maxBytes");

        boolean dupThrew = false;
        try {
            RegistryIdsCodec.encode(java.util.List.of(
                new RegistryIdsCodec.RegistryEntry(hItem, itemLines),
                new RegistryIdsCodec.RegistryEntry(hItem, itemLines)
            ));
        } catch (IllegalArgumentException expected) {
            dupThrew = true;
        }
        check(dupThrew, "i306: duplicate hash throws");

        // 3. Header/directory validation negatives.
        byte[] badMagic = staticMrg1.clone();
        badMagic[0] = 0;
        check(!RegistryIdsCodec.hasValidHeader(badMagic), "i306: bad magic rejected");
        byte[] badVer = staticMrg1.clone();
        Xxh64.putLe32(badVer, 4, 2);
        check(!RegistryIdsCodec.hasValidHeader(badVer), "i306: bad version rejected");
        byte[] badRsv = staticMrg1.clone();
        Xxh64.putLe32(badRsv, 12, 1);
        check(!RegistryIdsCodec.hasValidHeader(badRsv), "i306: non-zero reserved rejected");
        byte[] badTrail = Arrays.copyOf(staticMrg1, staticMrg1.length + 1);
        check(!RegistryIdsCodec.hasValidHeader(badTrail), "i306: trailing byte rejected");
        byte[] badLf = staticMrg1.clone();
        badLf[badLf.length - 1] = (byte) 'x';
        check(!RegistryIdsCodec.hasValidHeader(badLf), "i306: missing trailing LF rejected");
        byte[] badOrder = staticMrg1.clone();
        Xxh64.putLe32(badOrder, 16, -1);
        Xxh64.putLe32(badOrder, 20, -1);
        check(!RegistryIdsCodec.hasValidHeader(badOrder), "i306: unsorted directory rejected");

        // Dynamic cap (4 MiB) rejects a valid >4 MiB MRG1 while static cap (16 MiB) accepts it.
        int overDynPayloadLen = RegistryIdsCodec.MRG1_MAX_DYNAMIC_BYTES;
        byte[] overDynPayload = new byte[overDynPayloadLen];
        Arrays.fill(overDynPayload, (byte) 'a');
        overDynPayload[overDynPayloadLen - 1] = (byte) '\n';
        byte[] overDynMrg1 = RegistryIdsCodec.encode(java.util.List.of(
            new RegistryIdsCodec.RegistryEntry(Xxh64.hash(RegistryIdsCodec.REG_ENCHANTMENT), overDynPayload)
        ), RegistryIdsCodec.MRG1_MAX_BYTES);
        check(overDynMrg1 != null && overDynMrg1.length > RegistryIdsCodec.MRG1_MAX_DYNAMIC_BYTES,
            "i306: >4 MiB MRG1 built");
        check(RegistryIdsCodec.hasValidHeader(overDynMrg1, RegistryIdsCodec.MRG1_MAX_BYTES),
            "i306: >4 MiB accepted under static cap");
        check(!RegistryIdsCodec.hasValidHeader(overDynMrg1, RegistryIdsCodec.MRG1_MAX_DYNAMIC_BYTES),
            "i306: >4 MiB rejected under dynamic cap");

        byte[] dynMrg1 = RegistryIdsCodec.encode(java.util.List.of(
            new RegistryIdsCodec.RegistryEntry(
                Xxh64.hash(RegistryIdsCodec.REG_ENCHANTMENT),
                "minecraft:sharpness\nminecraft:mending\n".getBytes(StandardCharsets.UTF_8)),
            new RegistryIdsCodec.RegistryEntry(
                Xxh64.hash(RegistryIdsCodec.REG_BIOME),
                "minecraft:plains\n".getBytes(StandardCharsets.UTF_8))
        ), RegistryIdsCodec.MRG1_MAX_DYNAMIC_BYTES);
        check(dynMrg1 != null, "i306: dynamic MRG1 built");

        // 4. Both client AND dedicated server publish static + dynamic; disconnect/stop clears only dynamic.
        for (boolean dedicated : new boolean[] { true, false }) {
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                be, tmp.resolve(dedicated ? "i306-srv" : "i306-cli"), HostAbi.MC_26_4_1, true, false, dedicated
            );
            check(rt.init(0L), "i306: init dedicated=" + dedicated);
            check(!rt.hasRegistryIdsStaticRegion() && !rt.hasRegistryIdsDynamicRegion(), "i306: initially empty");
            check(!rt.publishRegistryIdsStaticRegion(badMagic), "i306: static rejects bad magic");
            check(!rt.publishRegistryIdsDynamicRegion(badMagic), "i306: dynamic rejects bad magic");
            check(!rt.publishRegistryIdsDynamicRegion(overDynMrg1), "i306: dynamic rejects >4 MiB");
            check(rt.publishRegistryIdsStaticRegion(staticMrg1), "i306: static published dedicated=" + dedicated);
            check(rt.publishRegistryIdsDynamicRegion(dynMrg1), "i306: dynamic published dedicated=" + dedicated);
            OffHeapRegion sReg = rt.registryIdsStaticRegionForTest();
            OffHeapRegion dReg = rt.registryIdsDynamicRegionForTest();
            check(sReg != null && dReg != null, "i306: both regions retained");
            checkEq(Long.toUnsignedString(sReg.address()) + ":" + staticMrg1.length,
                be.configs.get(HostCoreRuntime.CFG_REGISTRY_IDS_STATIC_REGION), "i306: static descriptor");
            checkEq(Long.toUnsignedString(dReg.address()) + ":" + dynMrg1.length,
                be.configs.get(HostCoreRuntime.CFG_REGISTRY_IDS_DYNAMIC_REGION), "i306: dynamic descriptor");

            if (dedicated) {
                rt.onServerStop();
            } else {
                rt.onDisconnect();
            }
            check(rt.hasRegistryIdsStaticRegion(), "i306: static survives stop/disconnect");
            check(!rt.hasRegistryIdsDynamicRegion(), "i306: dynamic cleared on stop/disconnect");
            checkEq("", be.configs.get(HostCoreRuntime.CFG_REGISTRY_IDS_DYNAMIC_REGION),
                "i306: dynamic empty cfg on stop/disconnect");

            // Republish dynamic on next world, then verify shutdown clears both.
            check(rt.publishRegistryIdsDynamicRegion(dynMrg1), "i306: dynamic republished");
            rt.shutdown();
            check(!rt.hasRegistryIdsStaticRegion() && !rt.hasRegistryIdsDynamicRegion(),
                "i306: both cleared on shutdown");
            checkEq("", be.configs.get(HostCoreRuntime.CFG_REGISTRY_IDS_STATIC_REGION),
                "i306: static empty cfg on shutdown");
            checkEq("", be.configs.get(HostCoreRuntime.CFG_REGISTRY_IDS_DYNAMIC_REGION),
                "i306: dynamic empty cfg on shutdown");
            check(!rt.publishRegistryIdsStaticRegion(staticMrg1), "i306: static rejected after shutdown");
            check(!rt.publishRegistryIdsDynamicRegion(dynMrg1), "i306: dynamic rejected after shutdown");
        }
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i306: ABI_SCHEMA_HASH preserved");
    }

    private static byte[] encodeApplyDamageCmd(int targetId, float amount, long damageTypeHash, long attackerBits) {
        byte[] p = new byte[24];
        ByteBuffer bb = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, targetId);
        bb.putFloat(4, amount);
        bb.putLong(8, damageTypeHash);
        bb.putLong(16, attackerBits);
        return HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_APPLY_DAMAGE, 0, p, 0, p.length);
    }

    private static long countDiagCode(HostCoreRuntime rt, String code) {
        long n = 0L;
        for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
            if (code.equals(e.code())) {
                n += 1L + e.suppressed();
            }
        }
        return n;
    }

    private static void testIssue476EntityEventHookAndDamageLimit(Path tmp) throws Exception {
        checkEq(0L, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT & HostAbi.HOOK_VALID_MASK, "i476: EXT_HOOK_ACTIVE_BIT disjoint from HOOK_VALID_MASK");
        checkEq(HostCoreRuntime.COMPILED_ABI_SCHEMA_HASH, HostAbi.ABI_SCHEMA_HASH, "i476: ABI_SCHEMA_HASH preserved");
        checkEq(1L << 62, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, "i476: EXT_HOOK_ACTIVE_BIT");
        checkEq(1L << 62, HostCoreRuntime.EXT_HOOK_DISPATCH_TAG, "i476: EXT_HOOK_DISPATCH_TAG");
        checkEq(3, HostCoreRuntime.EXT_HOOK_ID_ENTITY_EVENT, "i476: EXT_HOOK_ID_ENTITY_EVENT=3");
        checkEq(24, HostCoreRuntime.ENTITY_EVENT_KIND_SHIFT, "i476: kind shift");
        checkEq(0x0F000000, HostCoreRuntime.ENTITY_EVENT_KIND_MASK, "i476: kind mask");
        checkEq(1, HostCoreRuntime.ENTITY_EVENT_HURT, "i476: HURT=1");
        checkEq(2, HostCoreRuntime.ENTITY_EVENT_DEATH, "i476: DEATH=2");
        checkEq(3, HostCoreRuntime.ENTITY_EVENT_REMOVED, "i476: REMOVED=3");
        checkEq(4, HostCoreRuntime.ENTITY_EVENT_LOADED, "i476: LOADED=4");
        checkEq(5, HostCoreRuntime.ENTITY_EVENT_ITEM_IN_FLUID, "ITEM_IN_FLUID=5");
        checkEq(16, HostCoreRuntime.MAX_ENTITY_EVENT_DAMAGES_PER_DRAIN, "i476: damage cap 16");
        checkEq("ENTITY_EVENT_DAMAGE_LIMIT", HostCoreRuntime.DIAG_ENTITY_EVENT_DAMAGE_LIMIT, "i476: diag code");
        final long wantDispatchWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ENTITY_EVENT;

        MockBackend be = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(
            be, tmp.resolve("i476-srv"), HostAbi.MC_26_4_1, true, false, true
        );
        try {
            check(rt.init(0L), "i476: dedicated init");
            check(!rt.hasActiveExtHooks(), "i476: no ext hooks initially");
            check(!rt.beginEntityEventHit(), "i476: beginEntityEventHit false when unsubscribed");
            check(rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_HURT, 10L, 0, 0, 0L, 0L, 0, 0L, 5.0f, 0) == 5.0f,
                "i476: unsubscribed HURT returns safe amount");

            // Advertise EXT_HOOK_ACTIVE_BIT and refresh cached mask.
            OffHeapRegion frame = rt.hostFrame();
            be.hooksMask = HostCoreRuntime.EXT_HOOK_ACTIVE_BIT;
            frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
            rt.dispatch(HostAbi.HOOK_SERVER_TICK);
            check(rt.hasActiveExtHooks(), "i476: ext hooks active");
            int before = be.dispatchedHooks.size();

            // Invalid kinds are rejected without dispatching.
            check(rt.dispatchEntityEvent(0, 10L, 0, 0, 0L, 0L, 0, 0L, 5.0f, 0) == 0.0f, "i476: kind 0 skipped");
            check(rt.dispatchEntityEvent(6, 10L, 0, 0, 0L, 0L, 0, 0L, 5.0f, 0) == 0.0f, "i476: kind 6 skipped");
            check(rt.dispatchEntityEvent(-1, 10L, 0, 0, 0L, 0L, 0, 0L, 5.0f, 0) == 0.0f, "i476: kind -1 skipped");
            checkEq(before, be.dispatchedHooks.size(), "i476: invalid kinds do not dispatch");

            // Seed sentinel frame values to confirm full save/restore in finally.
            frame.putLong(HostAbi.HF_COMBAT_LOOT_ACTOR, 0x1111L);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_TARGET, 0x2222L);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_HASH, 0x3333L);
            frame.putFloat(HostAbi.HF_COMBAT_LOOT_IN_AMT, 41.0f);
            frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, 42.0f);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_POS64, 0x4444L);
            frame.putByte(HostAbi.HF_COMBAT_LOOT_FLAGS, (byte) 0x5A);
            frame.putInt(HostAbi.HF_COMBAT_LOOT_DROPS, 777);
            frame.putInt(HostAbi.HF_DIMENSION_ID, 1);
            frame.putInt(HostAbi.HF_TARGET_BLOCK_ID, 888);
            frame.putInt(HostAbi.HF_INTERACT_FLAGS, 0x03);

            long eid = (1L << 32) | 404L;
            long playerEid = (1L << 32) | 17L;
            long mobEid = (1L << 32) | 88L;
            long dtHash = 0xCAFEBABE12345678L;
            long pos64 = WorldEventGate.packBlockPos(-12, 64, 30);

            // 1. HURT populates mailbox, uses EXT_HOOK_DISPATCH_TAG | 3, honors rewrite, and restores all 11 fields.
            be.onDispatch = () -> {
                checkEq(wantDispatchWord, be.dispatchedHooks.get(be.dispatchedHooks.size() - 1).longValue(),
                    "i476: dispatch word");
                checkEq(playerEid, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "i476: HURT actor");
                checkEq(eid, frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET), "i476: HURT target");
                checkEq(dtHash, frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "i476: HURT damage type hash");
                check(frame.getFloat(HostAbi.HF_COMBAT_LOOT_IN_AMT) == 8.0f, "i476: HURT in_amt");
                check(frame.getFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT) == 8.0f, "i476: HURT out_amt seeded");
                checkEq(pos64, frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64), "i476: HURT pos64");
                checkEq(5, frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) & 0xFF, "i476: HURT combat flags");
                checkEq(17, frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS), "i476: HURT playerId");
                checkEq(-1, frame.getInt(HostAbi.HF_DIMENSION_ID), "i476: HURT dim");
                checkEq(3, frame.getInt(HostAbi.HF_TARGET_BLOCK_ID), "i476: HURT defId");
                checkEq(1 << 24, frame.getInt(HostAbi.HF_INTERACT_FLAGS), "i476: HURT kind bits 24..27");
                frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, 2.5f);
            };
            float rewritten = rt.dispatchEntityEvent(
                HostCoreRuntime.ENTITY_EVENT_HURT, eid, 3, -1, pos64, playerEid, 17, dtHash, 8.0f, 5
            );
            check(rewritten == 2.5f, "i476: HURT returns rewritten amount");
            checkEq(0x1111L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "i476: restored actor");
            checkEq(0x2222L, frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET), "i476: restored target");
            checkEq(0x3333L, frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "i476: restored hash");
            check(frame.getFloat(HostAbi.HF_COMBAT_LOOT_IN_AMT) == 41.0f, "i476: restored in_amt");
            check(frame.getFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT) == 42.0f, "i476: restored out_amt");
            checkEq(0x4444L, frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64), "i476: restored pos64");
            checkEq(0x5A, frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) & 0xFF, "i476: restored flags");
            checkEq(777, frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS), "i476: restored drops");
            checkEq(1, frame.getInt(HostAbi.HF_DIMENSION_ID), "i476: restored dim");
            checkEq(888, frame.getInt(HostAbi.HF_TARGET_BLOCK_ID), "i476: restored target block");
            checkEq(0x03, frame.getInt(HostAbi.HF_INTERACT_FLAGS), "i476: restored interact flags");

            // 2. Zero damage rewrite passes through as 0.0f (not -1.0f); NaN sanitizes to 0.0f; cancel returns -1.0f.
            be.onDispatch = () -> frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, 0.0f);
            check(rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_HURT, eid, 0, 0, 0L, mobEid, 0, dtHash, 6.0f, 0) == 0.0f,
                "i476: HURT zero damage stays 0.0f");
            be.onDispatch = () -> frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, Float.NaN);
            check(rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_HURT, eid, 0, 0, 0L, mobEid, 0, dtHash, 6.0f, 0) == 0.0f,
                "i476: HURT NaN out sanitizes to 0.0f");
            be.onDispatch = () -> checkEq(0, frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS), "i476: mob attacker playerId=0");
            be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            check(rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_HURT, eid, 0, 0, 0L, mobEid, 0, dtHash, 6.0f, 0) == -1.0f,
                "i476: HURT cancel returns -1.0f");

            // 3. DEATH carries attacker + damage type, 0.0f amount, ignores cancel and out_amt.
            be.onDispatch = () -> {
                checkEq(mobEid, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "i476: DEATH actor");
                checkEq(dtHash, frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "i476: DEATH hash");
                check(frame.getFloat(HostAbi.HF_COMBAT_LOOT_IN_AMT) == 0.0f, "i476: DEATH in_amt 0");
                checkEq(2 << 24, frame.getInt(HostAbi.HF_INTERACT_FLAGS), "i476: DEATH kind");
                frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, 9.0f);
            };
            check(rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_DEATH, eid, 0, 0, pos64, mobEid, 0, dtHash, 9.0f, 2) == 0.0f,
                "i476: DEATH ignores cancel/out_amt");

            // 4. REMOVED and LOADED clear combat mailbox fields and playerId.
            be.nextDispatchRc = 0;
            for (int kind : new int[] { HostCoreRuntime.ENTITY_EVENT_REMOVED, HostCoreRuntime.ENTITY_EVENT_LOADED }) {
                final int expectKind = kind;
                be.onDispatch = () -> {
                    checkEq(0L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "i476: non-combat actor 0");
                    checkEq(0L, frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "i476: non-combat hash 0");
                    checkEq(0, frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) & 0xFF, "i476: non-combat flags 0");
                    checkEq(0, frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS), "i476: non-combat playerId 0");
                    checkEq(expectKind << 24, frame.getInt(HostAbi.HF_INTERACT_FLAGS), "i476: kind " + expectKind);
                };
                check(rt.dispatchEntityEvent(kind, eid, 2, 0, pos64, playerEid, 17, dtHash, 5.0f, 7) == 0.0f,
                    "i476: non-combat returns 0.0f");
            }

            // 5. Deferred drain until endEntityEventHit + burst cap of 16 with ENTITY_EVENT_DAMAGE_LIMIT.
            final List<Integer> damagedTargets = new ArrayList<>();
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int op, int fl, byte[] p, int off, int len) {
                    if (op == HostAbi.CMD_APPLY_DAMAGE) {
                        damagedTargets.add(Xxh64.le32(p, off));
                    }
                    return true;
                }
            });
            be.onDispatch = () -> {
                for (int i = 1; i <= 20; i++) {
                    byte[] rec = encodeApplyDamageCmd(1000 + i, 1.0f, dtHash, eid);
                    check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "i476: push burst dmg " + i);
                }
            };
            long diagBefore = countDiagCode(rt, HostCoreRuntime.DIAG_ENTITY_EVENT_DAMAGE_LIMIT);
            check(rt.beginEntityEventHit(), "i476: enter hit scope");
            rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_HURT, eid, 0, 0, pos64, playerEid, 17, dtHash, 4.0f, 1);
            checkEq(0, damagedTargets.size(), "i476: queued damage deferred while hit is active");
            checkEq(0, rt.drainServerCommands(), "i476: explicit drain deferred while hit is active");
            rt.endEntityEventHit(playerEid);
            checkEq(16, damagedTargets.size(), "i476: burst capped at 16 damages per drain");
            checkEq(1001, damagedTargets.get(0).intValue(), "i476: FIFO first damage");
            checkEq(1016, damagedTargets.get(15).intValue(), "i476: FIFO 16th damage");
            checkEq(diagBefore + 4L, countDiagCode(rt, HostCoreRuntime.DIAG_ENTITY_EVENT_DAMAGE_LIMIT),
                "i476: 4 excess burst damages logged ENTITY_EVENT_DAMAGE_LIMIT");

            damagedTargets.clear();
            be.onDispatch = () -> {
                byte[] rec = encodeApplyDamageCmd(1, 1.0f, dtHash, eid);
                check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "i476: push event dmg");
            };
            check(rt.beginEntityEventHit(), "i476: enter hit scope with other commands");
            check(rt.isDrainingServerCommands(), "i476: a hit scope holds commands back");
            for (int i = 0; i < 1500; i++) {
                rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_HURT, eid, 0, 0, pos64, playerEid, 17, dtHash, 4.0f, 1);
                byte[] rec = encodeApplyDamageCmd(3000 + i, 1.0f, dtHash, eid);
                check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "i476: push ordinary dmg " + i);
            }
            rt.endEntityEventHit(playerEid);
            checkEq(1500 + 16, damagedTargets.size(), "i476: the limit counts only damages of the events");
            checkEq(4499, damagedTargets.get(1515).intValue(), "i476: ordinary damage stays the last");

            // 6. Recursive chain (HURT -> CMD_APPLY_DAMAGE -> HURT -> ...) stops at 16 in the enclosing drain.
            damagedTargets.clear();
            final int[] chainSeq = { 0 };
            be.onDispatch = () -> {
                int id = 2000 + (++chainSeq[0]);
                byte[] rec = encodeApplyDamageCmd(id, 1.0f, dtHash, eid);
                check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "i476: push chain dmg " + id);
            };
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int op, int fl, byte[] p, int off, int len) {
                    if (op == HostAbi.CMD_APPLY_DAMAGE) {
                        damagedTargets.add(Xxh64.le32(p, off));
                        if (rt.beginEntityEventHit()) {
                            try {
                                rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_HURT, eid, 0, 0, pos64, eid, 0, dtHash, 1.0f, 0);
                            } finally {
                                rt.endEntityEventHit(0L);
                            }
                        }
                    }
                    return true;
                }
            });
            diagBefore = countDiagCode(rt, HostCoreRuntime.DIAG_ENTITY_EVENT_DAMAGE_LIMIT);
            check(rt.beginEntityEventHit(), "i476: enter chain root hit");
            rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_HURT, eid, 0, 0, pos64, playerEid, 17, dtHash, 1.0f, 1);
            rt.endEntityEventHit(playerEid);
            checkEq(16, damagedTargets.size(), "i476: recursive chain capped at 16");
            checkEq(diagBefore + 1L, countDiagCode(rt, HostCoreRuntime.DIAG_ENTITY_EVENT_DAMAGE_LIMIT),
                "i476: 17th recursive damage dropped with ENTITY_EVENT_DAMAGE_LIMIT");

            // 7. Non-entity-event damages in the same drain are NOT counted against the 16-damage cap.
            damagedTargets.clear();
            final boolean[] triggered = { false };
            be.onDispatch = () -> {
                for (int i = 1; i <= 20; i++) {
                    byte[] rec = encodeApplyDamageCmd(4000 + i, 1.0f, dtHash, eid);
                    check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "i476: push mixed ee dmg " + i);
                }
            };
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int op, int fl, byte[] p, int off, int len) {
                    if (op == HostAbi.CMD_APPLY_DAMAGE) {
                        int tid = Xxh64.le32(p, off);
                        damagedTargets.add(tid);
                        if (tid == 3001 && !triggered[0]) {
                            triggered[0] = true;
                            if (rt.beginEntityEventHit()) {
                                try {
                                    rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_HURT, eid, 0, 0, pos64, playerEid, 17, dtHash, 2.0f, 1);
                                } finally {
                                    rt.endEntityEventHit(playerEid);
                                }
                            }
                        }
                    }
                    return true;
                }
            });
            for (int i = 1; i <= 25; i++) {
                byte[] rec = encodeApplyDamageCmd(3000 + i, 2.0f, dtHash, playerEid);
                check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "i476: push tick dmg " + i);
            }
            diagBefore = countDiagCode(rt, HostCoreRuntime.DIAG_ENTITY_EVENT_DAMAGE_LIMIT);
            rt.drainServerCommands();
            checkEq(25 + 16, damagedTargets.size(), "i476: all 25 tick damages + 16 entity-event damages executed");
            checkEq(3025, damagedTargets.get(24).intValue(), "i476: 25th tick damage executed before queued ee damages");
            checkEq(4001, damagedTargets.get(25).intValue(), "i476: first ee damage after tick batch");
            checkEq(4016, damagedTargets.get(40).intValue(), "i476: 16th ee damage executed");
            checkEq(diagBefore + 4L, countDiagCode(rt, HostCoreRuntime.DIAG_ENTITY_EVENT_DAMAGE_LIMIT),
                "i476: only the 4 excess ee damages dropped");

            // 8. Subsequent drain starts with a fresh budget of 16.
            damagedTargets.clear();
            be.onDispatch = () -> {
                byte[] rec = encodeApplyDamageCmd(5001, 1.0f, dtHash, eid);
                check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "i476: push fresh dmg");
            };
            rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_REMOVED, eid, 0, 0, pos64, 0L, 0, 0L, 0.0f, 0);
            checkEq(1, damagedTargets.size(), "i476: fresh drain executes queued damage");
            be.onDispatch = null;
        } finally {
            rt.shutdown();
        }
    }

    private static void testScreenMouseHookAndMenuScreenCodec(Path tmp) throws Exception {
        checkEq("marrow.screen_mouse_region", HostCoreRuntime.CFG_SCREEN_MOUSE_REGION, "sm: cfg key");
        checkEq(48, HostCoreRuntime.SCREEN_MOUSE_MAILBOX_BYTES, "sm: mailbox size 48");
        checkEq(1L << 46, HostAbi.HOOK_SCREEN_MOUSE, "sm: hook bit 46");
        checkEq(1 << 14, HostAbi.OUT_MENU_CONTINUE, "sm: OUT_MENU_CONTINUE bit 14");
        check((HostAbi.HOOK_DOMAIN_CLIENT_MASK & HostAbi.HOOK_SCREEN_MOUSE) != 0L, "sm: client domain");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_SCREEN_MOUSE) == 0L, "sm: not server domain");
        check(HostAbi.isHookWired(46), "sm: wired on 26.4.1");
        checkEq(HostAbi.CAP_INPUT, HostAbi.hookRequiredCaps(46), "sm: requires CAP_INPUT");
        checkEq("ScreenMouse", HostAbi.hookName(46), "sm: hookName(46)");
        checkEq(16976, MenuScreenCodec.MMS1_MAX_RECORD_BYTES, "mms1: max record bytes");

        // Codec bounds and UTF-8 clamping.
        byte[] msm = new byte[MenuScreenCodec.MSM1_MAILBOX_BYTES];
        check(!MenuScreenCodec.encodeScreenMouseMailbox(msm, -1, 0, 0, 0, 0, 0, 0, 0), "msm1: reject kind -1");
        check(!MenuScreenCodec.encodeScreenMouseMailbox(msm, 6, 0, 0, 0, 0, 0, 0, 0), "msm1: reject kind 6");
        check(!MenuScreenCodec.encodeScreenMouseMailbox(msm, 0, -2, 0, 0, 0, 0, 0, 0), "msm1: reject button -2");
        check(!MenuScreenCodec.encodeScreenMouseMailbox(msm, 0, 32, 0, 0, 0, 0, 0, 0), "msm1: reject button 32");
        check(MenuScreenCodec.encodeScreenMouseMailbox(
            msm, MenuScreenCodec.KIND_DRAG_PRE, 1, 0xFF, 0xFF, Double.NaN, 12.5, Double.POSITIVE_INFINITY, -3.25
        ), "msm1: encode valid with non-finite sanitized");
        checkEq(MenuScreenCodec.MSM1_MAGIC, Xxh64.le32(msm, 0), "msm1: magic");
        checkEq(0, Xxh64.le32(msm, 4), "msm1: reserved");
        checkEq(MenuScreenCodec.KIND_DRAG_PRE, msm[8] & 0xFF, "msm1: kind");
        checkEq(InputDpiNormalizer.MOD_MASK, msm[9] & 0xFF, "msm1: mods masked");
        checkEq(MenuScreenCodec.EVENT_FLAG_MASK, msm[10] & 0xFF, "msm1: flags masked");
        checkEq(1, Xxh64.le32(msm, 12), "msm1: button");
        checkEq(0L, ByteBuffer.wrap(msm, 16, 8).order(ByteOrder.LITTLE_ENDIAN).getLong(), "msm1: NaN x -> 0");
        checkEq(Double.doubleToRawLongBits(12.5),
            ByteBuffer.wrap(msm, 24, 8).order(ByteOrder.LITTLE_ENDIAN).getLong(), "msm1: y");
        checkEq(0L, ByteBuffer.wrap(msm, 32, 8).order(ByteOrder.LITTLE_ENDIAN).getLong(), "msm1: Inf dx -> 0");
        checkEq(Double.doubleToRawLongBits(-3.25),
            ByteBuffer.wrap(msm, 40, 8).order(ByteOrder.LITTLE_ENDIAN).getLong(), "msm1: dy");

        byte[] utf = new byte[16];
        // "A" (1 B) + U+00E9 (2 B) + U+2603 (3 B) = 6 B; clamping to 5 must stop at 3 (no split U+2603).
        int clamped = MenuScreenCodec.putClampedUtf8(utf, 0, "A\u00E9\u2603", 5);
        checkEq(3, clamped, "mms1: utf8 clamp avoids splitting 3-byte char");
        checkEq(16, MenuScreenCodec.encodeClear(utf), "mms1: clear record len");
        checkEq(MenuScreenCodec.MMS1_MAGIC, Xxh64.le32(utf, 0), "mms1: clear magic");
        checkEq(0, Xxh64.le32(utf, 4), "mms1: clear flags");

        // Dedicated server never dispatches or allocates mailbox, and menu-meta mirror stays off.
        {
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_SCREEN_MOUSE;
            HostCoreRuntime srv = new HostCoreRuntime(
                be, tmp.resolve("sm-srv"), HostAbi.MC_26_4_1, true, false, true
            );
            check(srv.init(0L), "sm: dedicated init");
            be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            checkEq(0, srv.dispatchScreenMouse(MenuScreenCodec.KIND_PRESS_PRE, 0, 0, 0, 10, 20, 0, 0),
                "sm: dedicated skips");
            check(srv.screenMouseRegionForTest() == null, "sm: dedicated no mailbox");
            check(!srv.isMenuMetaMirrorActive(), "sm: dedicated menu meta inactive");
            srv.shutdown();
        }

        // Client zero-tax, mailbox write/clear, re-entrancy guard, OUT_CANCEL_EVENT | OUT_MENU_CONTINUE, and cap gate.
        {
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                be, tmp.resolve("sm-cli"), HostAbi.MC_26_4_1, true, false, false
            );
            checkEq(0, rt.dispatchScreenMouse(0, 0, 0, 0, 1, 2, 0, 0), "sm: skipped before init");
            check(rt.init(0L), "sm: client init");
            check(!rt.isMenuMetaMirrorActive(), "sm: menu meta inactive by default");
            checkEq(0, rt.dispatchScreenMouse(0, 0, 0, 0, 1, 2, 0, 0), "sm: skipped when unsubscribed");
            check(rt.screenMouseRegionForTest() == null, "sm: no mailbox when unsubscribed");

            OffHeapRegion frame = rt.hostFrame();
            frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_SCREEN_MOUSE);
            be.hooksMask = HostAbi.HOOK_SCREEN_MOUSE;
            rt.syncHooksMask();

            checkEq(0, rt.dispatchScreenMouse(99, 0, 0, 0, 1, 2, 0, 0), "sm: invalid kind skipped");
            checkEq(0, rt.dispatchScreenMouse(0, -5, 0, 0, 1, 2, 0, 0), "sm: invalid button skipped");
            check(rt.screenMouseRegionForTest() == null, "sm: invalid args do not allocate");

            be.rejectConfigKey = HostCoreRuntime.CFG_SCREEN_MOUSE_REGION;
            be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            checkEq(0, rt.dispatchScreenMouse(0, 0, 0, 0, 1, 2, 0, 0), "sm: rejected cfg fails closed");
            be.rejectConfigKey = null;

            final int[] seenMagic = new int[1];
            final int[] seenKind = new int[1];
            final int[] seenBtn = new int[1];
            final int[] nestedRc = new int[1];
            final double[] seenDy = new double[1];
            be.onDispatch = () -> {
                long last = be.dispatchedHooks.get(be.dispatchedHooks.size() - 1);
                if (last != HostAbi.HOOK_SCREEN_MOUSE) {
                    return;
                }
                OffHeapRegion mb = rt.screenMouseRegionForTest();
                byte[] snap = new byte[MenuScreenCodec.MSM1_MAILBOX_BYTES];
                mb.getBytes(0L, snap, 0, snap.length);
                seenMagic[0] = Xxh64.le32(snap, 0);
                seenKind[0] = snap[8] & 0xFF;
                seenBtn[0] = Xxh64.le32(snap, 12);
                seenDy[0] = Double.longBitsToDouble(
                    ByteBuffer.wrap(snap, 40, 8).order(ByteOrder.LITTLE_ENDIAN).getLong());
                nestedRc[0] = rt.dispatchScreenMouse(MenuScreenCodec.KIND_PRESS_PRE, 0, 0, 0, 9, 9, 0, 0);
                checkEq(MenuScreenCodec.MSM1_MAGIC, mb.getInt(0L), "sm: re-entry preserves outer mailbox");
            };
            int wantOut = HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_MENU_CONTINUE;
            be.nextDispatchRc = wantOut;
            int got = rt.dispatchScreenMouse(
                MenuScreenCodec.KIND_SCROLL_POST, -1, InputDpiNormalizer.MOD_SHIFT,
                MenuScreenCodec.EVENT_FLAG_CONSUMED, 120.5, 88.25, 0.0, -2.0
            );
            checkEq(wantOut, got, "sm: returns OUT_CANCEL_EVENT | OUT_MENU_CONTINUE");
            checkEq(0, nestedRc[0], "sm: re-entry suppressed");
            checkEq(MenuScreenCodec.MSM1_MAGIC, seenMagic[0], "sm: mailbox magic seen");
            checkEq(MenuScreenCodec.KIND_SCROLL_POST, seenKind[0], "sm: mailbox kind seen");
            checkEq(-1, seenBtn[0], "sm: mailbox button seen");
            check(seenDy[0] == -2.0, "sm: mailbox dy seen");
            OffHeapRegion mbAfter = rt.screenMouseRegionForTest();
            checkEq(0, mbAfter.getInt(0L), "sm: mailbox magic cleared after dispatch");
            checkEq(0, mbAfter.getInt(12L), "sm: mailbox button cleared after dispatch");
            rt.shutdown();
            check(rt.screenMouseRegionForTest() == null, "sm: mailbox cleared on shutdown");
        }
    }

    private static void testDebugKeyHook(Path tmp) throws Exception {
        checkEq(1L << 53, HostAbi.HOOK_DEBUG_KEY, "dk: hook bit 53");
        check((HostAbi.HOOK_DOMAIN_CLIENT_MASK & HostAbi.HOOK_DEBUG_KEY) != 0L, "dk: client domain");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_DEBUG_KEY) == 0L, "dk: not server domain");
        check(HostAbi.isHookWired(53), "dk: wired on 26.4.1");

        {
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_DEBUG_KEY;
            HostCoreRuntime srv = new HostCoreRuntime(
                be, tmp.resolve("dk-srv"), HostAbi.MC_26_4_1, true, false, true
            );
            check(srv.init(0L), "dk: dedicated init");
            be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            checkEq(0, srv.dispatchDebugKey(70, 9, 0), "dk: dedicated skips");
            check(srv.debugKeyRegionForTest() == null, "dk: dedicated no mailbox");
            srv.shutdown();
        }

        {
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                be, tmp.resolve("dk-cli"), HostAbi.MC_26_4_1, true, false, false
            );
            checkEq(0, rt.dispatchDebugKey(70, 9, 0), "dk: skipped before init");
            check(rt.init(0L), "dk: client init");
            checkEq(0, rt.dispatchDebugKey(70, 9, 0), "dk: skipped when unsubscribed");
            check(rt.debugKeyRegionForTest() == null, "dk: no mailbox when unsubscribed");

            OffHeapRegion frame = rt.hostFrame();
            frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_DEBUG_KEY);
            be.hooksMask = HostAbi.HOOK_DEBUG_KEY;
            rt.syncHooksMask();

            checkEq(0, rt.dispatchDebugKey(-1, 0, 0), "dk: negative key skipped");
            check(rt.debugKeyRegionForTest() == null, "dk: invalid key does not allocate");

            be.rejectConfigKey = HostCoreRuntime.CFG_DEBUG_KEY_REGION;
            be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            checkEq(0, rt.dispatchDebugKey(70, 9, 0), "dk: rejected cfg fails closed");
            be.rejectConfigKey = null;

            final int[] seen = new int[5];
            be.onDispatch = () -> {
                long last = be.dispatchedHooks.get(be.dispatchedHooks.size() - 1);
                if (last != HostAbi.HOOK_DEBUG_KEY) {
                    return;
                }
                OffHeapRegion mb = rt.debugKeyRegionForTest();
                byte[] snap = new byte[DebugScreenCodec.DEBUG_KEY_MAILBOX_BYTES];
                mb.getBytes(0L, snap, 0, snap.length);
                seen[0] = Xxh64.le32(snap, 0);
                seen[1] = Xxh64.le32(snap, 8);
                seen[2] = Xxh64.le32(snap, 12);
                seen[3] = snap[16] & 0xFF;
                seen[4] = rt.dispatchDebugKey(77, 16, 0);
                checkEq(DebugScreenCodec.MDK1_MAGIC, mb.getInt(0L), "dk: re-entry preserves outer mailbox");
            };
            be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            int got = rt.dispatchDebugKey(70, 9, InputDpiNormalizer.MOD_SHIFT);
            checkEq(HostAbi.OUT_CANCEL_EVENT, got, "dk: returns OUT_CANCEL_EVENT");
            checkEq(DebugScreenCodec.MDK1_MAGIC, seen[0], "dk: magic seen");
            checkEq(70, seen[1], "dk: key seen");
            checkEq(9, seen[2], "dk: scancode seen");
            checkEq(InputDpiNormalizer.MOD_SHIFT, seen[3], "dk: mods seen");
            checkEq(0, seen[4], "dk: re-entry suppressed");
            OffHeapRegion mbAfter = rt.debugKeyRegionForTest();
            checkEq(0, mbAfter.getInt(0L), "dk: magic cleared after dispatch");
            checkEq(0, mbAfter.getInt(8L), "dk: key cleared after dispatch");
            rt.shutdown();
            check(rt.debugKeyRegionForTest() == null, "dk: mailbox cleared on shutdown");
        }
    }

    private static void testIssue663HideLightningFlashesSyncCall(Path tmp) throws Exception {
        // 1. Client publishes CFG_HOST_SYNC_CALL before backend.init so on_init can read the live
        //    option before frame 1; toggles show on the next read; writes are refused before the adapter.
        {
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                be, tmp.resolve("i663-cli"), HostAbi.MC_26_4_1, true, false, false
            );
            AtomicInteger hideFlashes = new AtomicInteger(1);
            AtomicInteger renderDist = new AtomicInteger(12);
            AtomicInteger setCallsSeen = new AtomicInteger();
            rt.setHostSyncCallHandler((op, in, inLen, out, outCap) -> {
                if (op == DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_GET && inLen == 4 && outCap >= 4) {
                    int id = Xxh64.le32(in, 0);
                    if (id == DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES) {
                        int v = hideFlashes.get();
                        out[0] = (byte) v;
                        out[1] = 0;
                        out[2] = 0;
                        out[3] = 0;
                        return 4;
                    }
                    return -1;
                }
                if (op == DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_SET && inLen == 8 && outCap >= 1) {
                    setCallsSeen.incrementAndGet();
                    int id = Xxh64.le32(in, 0);
                    if (id == DebugScreenCodec.OPT_RENDER_DISTANCE) {
                        renderDist.set(Xxh64.le32(in, 4));
                        out[0] = 1;
                        return 1;
                    }
                    // Even a buggy adapter would mutate here; HostCoreRuntime must block it first.
                    hideFlashes.set(Xxh64.le32(in, 4));
                    out[0] = 1;
                    return 1;
                }
                return -1;
            });

            byte[] getReq = new byte[] { (byte) DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0 };
            byte[] setOff = new byte[] { (byte) DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0, 0, 0, 0, 0 };
            byte[] setOn = new byte[] { (byte) DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0, 1, 0, 0, 0 };
            int[] initObserved = new int[] { -1, -1, -1 };
            be.onInit = () -> {
                String cfg = be.configs.get(HostCoreRuntime.CFG_HOST_SYNC_CALL);
                checkEq(Long.toUnsignedString(0x51C0_0000L), cfg, "i663: sync call published before backend.init");
                NativeBackend.HostSyncCallHandler h = be.boundSyncHandler;
                check(h != null, "i663: sync handler bound during backend.init");
                byte[] out4 = new byte[4];
                if (h.onHostSyncCall(DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_GET, getReq, 4, out4, 4) == 4) {
                    initObserved[0] = Xxh64.le32(out4, 0);
                }
                byte[] out1 = new byte[] { (byte) 0x7F };
                initObserved[1] = h.onHostSyncCall(DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_SET, setOff, 8, out1, 1);
                initObserved[2] = out1[0];
            };

            check(rt.init(0L), "i663: client init");
            checkEq(1, initObserved[0], "i663: on_init reads enabled (1) before frame 1");
            checkEq(1, initObserved[1], "i663: on_init set reply len");
            checkEq(0, initObserved[2], "i663: on_init set refused (false)");
            checkEq(0, setCallsSeen.get(), "i663: adapter never called for read-only set");
            checkEq(1, hideFlashes.get(), "i663: option unchanged after refused set");
            long syncPubCount = be.configOrder.stream()
                .filter(HostCoreRuntime.CFG_HOST_SYNC_CALL::equals).count();
            checkEq(1L, syncPubCount, "i663: sync call published once on init");

            NativeBackend.HostSyncCallHandler h = be.boundSyncHandler;
            byte[] out4 = new byte[4];
            byte[] out1 = new byte[1];
            hideFlashes.set(0);
            checkEq(4, h.onHostSyncCall(DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_GET, getReq, 4, out4, 4),
                "i663: get after toggle off");
            checkEq(0, Xxh64.le32(out4, 0), "i663: reads 0 immediately after toggle off");
            out1[0] = 1;
            checkEq(1, h.onHostSyncCall(DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_SET, setOn, 8, out1, 1),
                "i663: set 1 reply len");
            checkEq(0, out1[0], "i663: set 1 refused");
            checkEq(0, hideFlashes.get(), "i663: stays 0 after refused set 1");
            checkEq(0, setCallsSeen.get(), "i663: adapter still not called");
            checkEq(-1, h.onHostSyncCall(DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_SET, setOn, 4, out1, 1),
                "i663: short set payload rejected");
            checkEq(-1, h.onHostSyncCall(DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_SET, setOn, 8, out1, 0),
                "i663: zero outCap rejected");

            hideFlashes.set(1);
            checkEq(4, h.onHostSyncCall(DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_GET, getReq, 4, out4, 4),
                "i663: get after toggle on");
            checkEq(1, Xxh64.le32(out4, 0), "i663: reads 1 immediately after toggle on");

            // Writable option still reaches adapter handler.
            byte[] setRd = new byte[] { (byte) DebugScreenCodec.OPT_RENDER_DISTANCE, 0, 0, 0, 16, 0, 0, 0 };
            checkEq(1, h.onHostSyncCall(DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_SET, setRd, 8, out1, 1),
                "i663: writable set reply len");
            checkEq(1, out1[0], "i663: writable set accepted");
            checkEq(16, renderDist.get(), "i663: render distance updated");
            checkEq(1, setCallsSeen.get(), "i663: adapter called once for writable option");

            rt.shutdown();
            check(be.boundSyncHandler == null, "i663: unbound on shutdown");
            checkEq("", be.configs.get(HostCoreRuntime.CFG_HOST_SYNC_CALL), "i663: cfg cleared on shutdown");
        }

        // 2. Dedicated server denies both GET and SET before invoking the adapter handler.
        {
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                be, tmp.resolve("i663-srv"), HostAbi.MC_26_4_1, true, false, true
            );
            AtomicInteger calls = new AtomicInteger();
            rt.setHostSyncCallHandler((op, in, inLen, out, outCap) -> {
                calls.incrementAndGet();
                return 4;
            });
            check(rt.init(0L), "i663: server init");
            NativeBackend.HostSyncCallHandler h = be.boundSyncHandler;
            byte[] getReq = new byte[] { (byte) DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0 };
            byte[] setReq = new byte[] { (byte) DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0, 0, 0, 0, 0 };
            checkEq(-1, h.onHostSyncCall(DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_GET, getReq, 4, new byte[4], 4),
                "i663: dedicated server denies GET");
            checkEq(-1, h.onHostSyncCall(DebugScreenCodec.SYNC_OP_CLIENT_OPTION_INT_SET, setReq, 8, new byte[1], 1),
                "i663: dedicated server denies SET");
            checkEq(0, calls.get(), "i663: dedicated server never invokes adapter handler");
            rt.shutdown();
        }

        // 3. Failed backend.init unbinds and clears pre-published CFG_HOST_SYNC_CALL.
        {
            MockBackend be = new MockBackend();
            be.nextInitRc = -7;
            HostCoreRuntime rt = new HostCoreRuntime(
                be, tmp.resolve("i663-fail"), HostAbi.MC_26_4_1, true, false, false
            );
            rt.setHostSyncCallHandler((op, in, inLen, out, outCap) -> -1);
            boolean threw = false;
            try {
                rt.init(0L);
            } catch (IllegalStateException expected) {
                threw = true;
            }
            check(threw, "i663: failed init throws");
            check(be.boundSyncHandler == null, "i663: failed init unbinds sync handler");
            checkEq("", be.configs.get(HostCoreRuntime.CFG_HOST_SYNC_CALL), "i663: failed init clears cfg");
            rt.shutdown();
        }
    }

    private static void testScreenMetaCodecAndLifecycleHook(Path tmp) throws Exception {
        checkEq(1L << 55, HostAbi.HOOK_SCREEN_LIFECYCLE, "sl: hook bit 55");
        check((HostAbi.HOOK_DOMAIN_CLIENT_MASK & HostAbi.HOOK_SCREEN_LIFECYCLE) != 0L, "sl: client domain");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_SCREEN_LIFECYCLE) == 0L, "sl: not server domain");
        check(HostAbi.isHookWired(55), "sl: wired on 26.4.1");
        checkEq(HostAbi.CAP_HUD, HostAbi.hookRequiredCaps(55), "sl: requires CAP_HUD");
        checkEq("ScreenLifecycle", HostAbi.hookName(55), "sl: hookName(55)");

        // Strict URL validation.
        check(ScreenMetaCodec.parseSafeConfirmUri("https://marrowmc.com/mods") != null, "url: https ok");
        check(ScreenMetaCodec.parseSafeConfirmUri("http://example.com/a/@b") != null, "url: http path @ ok");
        check(ScreenMetaCodec.parseSafeConfirmUri("mailto:dev@example.com") != null, "url: mailto ok");
        check(ScreenMetaCodec.parseSafeConfirmUri("file:///etc/passwd") == null, "url: file rejected");
        check(ScreenMetaCodec.parseSafeConfirmUri("javascript:alert(1)") == null, "url: js rejected");
        check(ScreenMetaCodec.parseSafeConfirmUri("https://user:pw@example.com/") == null, "url: userinfo rejected");
        check(ScreenMetaCodec.parseSafeConfirmUri("https://example.com/a\\b") == null, "url: backslash rejected");
        check(ScreenMetaCodec.parseSafeConfirmUri("https://example.com/a b") == null, "url: space rejected");
        check(ScreenMetaCodec.parseSafeConfirmUri("mailto://a@b.com") == null, "url: mailto // rejected");

        // Mod drop magic validation.
        check(ScreenMetaCodec.isValidModDropMagic("demo.clot", "CLOTIMG1".getBytes(StandardCharsets.UTF_8), 8), "drop: clot ok");
        check(!ScreenMetaCodec.isValidModDropMagic("demo.clot", "CLOT0000".getBytes(StandardCharsets.UTF_8), 8), "drop: bad clot");
        check(ScreenMetaCodec.isValidModDropMagic("demo.marrow", new byte[] {'P', 'K', 3, 4}, 4), "drop: marrow ok");
        check(!ScreenMetaCodec.isValidModDropMagic("demo.jar", new byte[] {'P', 'K', 3, 4}, 4), "drop: jar rejected");

        // Offline update-cache.json -> MUP1.
        String json = "{\"version\":1,\"updates\":[{\"id\":\"alpha\",\"channel\":\"release\",\"version\":\"1.2.0\",\"source\":\"Marrow Registry\",\"url\":\"https://marrowmc.com/mods/alpha\"},{\"id\":\"bad\",\"channel\":\"release\",\"version\":\"1.0\",\"url\":\"file:///x\"}]}";
        List<ScreenMetaCodec.UpdateEntry> parsed = ScreenMetaCodec.parseUpdateCacheJson(json);
        checkEq(2, parsed.size(), "mup1: parsed 2");
        byte[] mup1 = ScreenMetaCodec.encodeMup1(parsed);
        checkEq(ScreenMetaCodec.MUP1_MAGIC, Xxh64.le32(mup1, 0), "mup1: magic");
        checkEq(1, Xxh64.le32(mup1, 8), "mup1: filtered unsafe url");

        // MSA1 decode checks.
        byte[] badMsa = new byte[12];
        check(ScreenMetaCodec.decodeAction(badMsa, 12) == null, "msa1: bad magic");
        ByteBuffer setUrl = ByteBuffer.allocate(12 + 4 + 20).order(ByteOrder.LITTLE_ENDIAN);
        setUrl.putInt(ScreenMetaCodec.MSA1_MAGIC).putShort((short) 1).putShort((short) ScreenMetaCodec.ACT_CONFIRM_OPEN_URL).putInt(3);
        byte[] u = "https://marrowmc.com".getBytes(StandardCharsets.UTF_8);
        setUrl.putInt(u.length).put(u);
        ScreenMetaCodec.ScreenAction act = ScreenMetaCodec.decodeAction(setUrl.array(), setUrl.position());
        check(act != null && act.kind() == ScreenMetaCodec.ACT_CONFIRM_OPEN_URL && act.ownerSlot() == 3, "msa1: url ok");

        // Dedicated server never allocates or dispatches HOOK_SCREEN_LIFECYCLE.
        MockBackend srvBe = new MockBackend();
        srvBe.hooksMask = HostAbi.HOOK_SCREEN_LIFECYCLE;
        HostCoreRuntime srv = new HostCoreRuntime(srvBe, tmp.resolve("sl-srv"), HostAbi.MC_26_4_1, true, false, true);
        check(srv.init(0L), "sl: srv init");
        check(!srv.dispatchScreenLifecycle(ScreenMetaCodec.EVENT_OPEN_PRE, ScreenMetaCodec.KIND_KEY_BINDS, 0, 0, 0, 1L, 0L, 0L).replaced(), "sl: srv skipped");
        check(srv.screenEventRegionForTest() == null, "sl: srv no region");
        check(srv.screenActionRing() == null, "sl: srv no action ring");
        srv.shutdown();

        // Client OPEN_PRE replacement round-trip through MSL1 mailbox + zeroed in finally.
        final HostCoreRuntime[] ref = new HostCoreRuntime[1];
        MockBackend cliBe = new MockBackend();
        cliBe.onDispatch = () -> {
            if (ref[0] != null) {
                OffHeapRegion mb = ref[0].screenEventRegionForTest();
                if (mb != null && mb.getInt(0L) == ScreenMetaCodec.MSL1_MAGIC) {
                    mb.putInt(ScreenMetaCodec.MSL1_OFF_REPLACE_ID, 77);
                    mb.putInt(ScreenMetaCodec.MSL1_OFF_REPLACE_FLAGS,
                        ScreenMetaCodec.REPLACE_RETURN_TO_PARENT
                            | ScreenMetaCodec.REPLACE_MENU_BG
                            | ScreenMetaCodec.REPLACE_NO_OVERLAYS
                            | (1 << 4));
                    mb.putInt(ScreenMetaCodec.MSL1_OFF_REPLACE_OWNER, 2);
                }
            }
        };
        cliBe.hooksMask = HostAbi.HOOK_SCREEN_LIFECYCLE;
        HostCoreRuntime cli = new HostCoreRuntime(cliBe, tmp.resolve("sl-cli"), HostAbi.MC_26_4_1, true, false, false);
        ref[0] = cli;
        check(cli.init(0L), "sl: cli init");
        cli.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_SCREEN_LIFECYCLE);
        cli.syncHooksMask();
        ScreenMetaCodec.LifecycleResult res = cli.dispatchScreenLifecycle(
            ScreenMetaCodec.EVENT_OPEN_PRE, ScreenMetaCodec.KIND_KEY_BINDS,
            ScreenMetaCodec.EV_HAS_PARENT | ScreenMetaCodec.EV_EXACT_CLASS, 0, 0, 11L, 22L, 0L);
        check(res.replaced() && res.replaceScreenId() == 77 && res.replaceOwnerSlot() == 2, "sl: replaced 77");
        checkEq(
            ScreenMetaCodec.REPLACE_RETURN_TO_PARENT
                | ScreenMetaCodec.REPLACE_MENU_BG
                | ScreenMetaCodec.REPLACE_NO_OVERLAYS,
            res.replaceFlags(),
            "sl: REPLACE_NO_OVERLAYS kept and unknown bit stripped"
        );
        checkEq(0, cli.screenEventRegionForTest().getInt(0L), "sl: mailbox cleared");
        check(cli.publishModUpdates(mup1), "sl: publish mup1");
        cli.shutdown();
    }

    private static void testHudPhaseAndStateRegions(Path tmp) throws Exception {
        checkEq(1L << 47, HostAbi.HOOK_HUD_PHASE, "hp: hook bit 47");
        check((HostAbi.HOOK_DOMAIN_CLIENT_MASK & HostAbi.HOOK_HUD_PHASE) != 0L, "hp: client domain");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_HUD_PHASE) == 0L, "hp: not server domain");
        check(HostAbi.isHookWired(47), "hp: wired on 26.4.1");
        checkEq(HostAbi.CAP_HUD, HostAbi.hookRequiredCaps(47), "hp: requires CAP_HUD");
        checkEq("HudPhase", HostAbi.hookName(47), "hp: hookName(47)");

        byte[] ctx = new byte[HudPhaseCodec.HUD_PHASE_CONTEXT_BYTES];
        check(HudPhaseCodec.encodePhaseContext(ctx, 0, HudPhaseCodec.PHASE_PRE_FOOD, 0,
            640, 360, 12, 411, 321, 10, -1, 20, 20, 0, 0, 20.0f, 0.25f), "hp: encode ctx");
        byte[] bars = new byte[HudPhaseCodec.HUD_BARS_INFO_BYTES];
        check(HudPhaseCodec.encodeHudBars(bars, 0, HudPhaseCodec.BAR_FLAG_CAMERA_IS_PLAYER,
            12, 640, 360, 2, 229, 338, 229, 321, 10, -1, 20, 20, 0, 20.0f,
            229, 311, 0, 411, 321, 311, 0, 1.0f,
            HudPhaseCodec.MAIN_ARM_RIGHT, HudPhaseCodec.ATTACK_INDICATOR_CROSSHAIR, 7L), "hp: encode bars");

        // Dedicated server never allocates or dispatches.
        {
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_HUD_PHASE;
            HostCoreRuntime srv = new HostCoreRuntime(be, tmp.resolve("hp-srv"), HostAbi.MC_26_4_1, true, false, true);
            check(srv.init(0L), "hp: srv init");
            srv.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_HUD);
            srv.syncHooksMask();
            check(!srv.publishHudBars(bars), "hp: srv rejects publishHudBars");
            checkEq(0, srv.dispatchHudPhase(ctx, (b, n, c, d) -> { throw new AssertionError("srv callback"); }), "hp: srv skips");
            check(srv.hudStateRegionForTest() == null && srv.hudPhaseRegionForTest() == null, "hp: srv no regions");
            checkEq(0, srv.hudSuppressMask(), "hp: srv suppress 0");
            srv.shutdown();
        }

        // Client: MHB1 seqlock, MHC1 suppress/inset + clearHudMirror reset, MHP1 stream + re-entrancy.
        {
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_HUD_PHASE;
            HostCoreRuntime rt = new HostCoreRuntime(be, tmp.resolve("hp-cli"), HostAbi.MC_26_4_1, true, false, false);
            check(rt.init(0L), "hp: cli init");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_HUD);
            rt.syncHooksMask();
            check(rt.publishHudBars(bars), "hp: publish bars");
            OffHeapRegion st = rt.hudStateRegionForTest();
            check(st != null, "hp: state region allocated");
            checkEq(HudPhaseCodec.MHB1_MAGIC, st.getInt(HudPhaseCodec.MHB1_OFF), "hp: MHB1 magic");
            checkEq(2, st.getInt(HudPhaseCodec.MHB1_SEQ_OFF), "hp: MHB1 even seq");

            // Simulate native writing MHC1 (including an unknown bit and oversized inset).
            st.putInt(HudPhaseCodec.MHC1_SUPPRESS_OFF, HudPhaseCodec.SUPPRESS_BOSSBAR | (1 << 20));
            st.putInt(HudPhaseCodec.MHC1_INSET_BOSSBAR_OFF, 36);
            st.putInt(HudPhaseCodec.MHC1_INSET_EFFECTS_OFF, 9999);
            st.putInt(HudPhaseCodec.MHC1_INSET_SUBTITLES_OFF, -5);
            st.putInt(HudPhaseCodec.MHC1_OFF, HudPhaseCodec.MHC1_MAGIC);
            checkEq(HudPhaseCodec.SUPPRESS_BOSSBAR, rt.hudSuppressMask(), "hp: suppress masked");
            checkEq(36, rt.hudInsetPx(HudPhaseCodec.INSET_BOSSBAR_TOP), "hp: inset bossbar");
            checkEq(2048, rt.hudInsetPx(HudPhaseCodec.INSET_EFFECTS_TOP), "hp: inset clamped");
            checkEq(0, rt.hudInsetPx(HudPhaseCodec.INSET_SUBTITLES_BOTTOM), "hp: inset neg clamped");

            // Disconnect clears MHB1/MHC1 and bumps reset_seq even when hudMirror ring is unallocated.
            rt.clearHudMirror();
            checkEq(0, st.getInt(HudPhaseCodec.MHB1_OFF), "hp: MHB1 cleared");
            checkEq(0, rt.hudSuppressMask(), "hp: suppress cleared on disconnect");
            checkEq(0, rt.hudInsetPx(HudPhaseCodec.INSET_BOSSBAR_TOP), "hp: inset cleared on disconnect");
            checkEq(1, st.getInt(HudPhaseCodec.MHB1_RESET_SEQ_OFF), "hp: reset seq bumped");

            final int[] nested = new int[1];
            final int[] gotCount = new int[1];
            final int[] gotBytes = new int[1];
            be.onDispatch = () -> {
                long last = be.dispatchedHooks.get(be.dispatchedHooks.size() - 1);
                if (last != HostAbi.HOOK_HUD_PHASE) return;
                OffHeapRegion ph = rt.hudPhaseRegionForTest();
                checkEq(HudPhaseCodec.MHP1_MAGIC, ph.getInt(0L), "hp: MHP1 magic");
                checkEq(HudPhaseCodec.PHASE_PRE_FOOD, ph.getByte(HudPhaseCodec.MHP1_CTX_OFF) & 0xFF, "hp: phase");
                nested[0] = rt.dispatchHudPhase(ctx, null);
                // Emit one 8-byte POP_CLIP record.
                ph.putByte(HudPhaseCodec.MHP1_STREAM_DATA_OFF, (byte) HudPhaseCodec.CMD_POP_CLIP);
                ph.putByte(HudPhaseCodec.MHP1_STREAM_DATA_OFF + 1L, (byte) 0);
                ph.putShort(HudPhaseCodec.MHP1_STREAM_DATA_OFF + 2L, (short) 0);
                ph.putInt(HudPhaseCodec.MHP1_STREAM_DATA_OFF + 4L, 8);
                ph.putInt(HudPhaseCodec.MHP1_STREAM_HDR_OFF, 1);
                ph.putInt(HudPhaseCodec.MHP1_STREAM_HDR_OFF + 4L, 8);
                ph.putInt(HudPhaseCodec.MHP1_STREAM_HDR_OFF + 8L, 0);
            };
            rt.dispatchHudPhase(ctx, (buf, n, c, d) -> {
                gotBytes[0] = n;
                gotCount[0] = c;
                checkEq(1, HudPhaseCodec.validateStream(buf, n, c), "hp: stream valid");
            });
            checkEq(0, nested[0], "hp: re-entry suppressed");
            checkEq(1, gotCount[0], "hp: consumer count");
            checkEq(8, gotBytes[0], "hp: consumer bytes");
            checkEq(0, rt.hudPhaseRegionForTest().getInt(0L), "hp: MHP1 magic cleared");
            rt.shutdown();
            check(rt.hudStateRegionForTest() == null && rt.hudPhaseRegionForTest() == null, "hp: cleared on shutdown");
        }
    }

    private static void testIssue453AudioTickPumpAndOffThreadC2s(Path tmp) throws Exception {
        checkEq(1L << 61, HostCoreRuntime.AUDIO_TICK_ACTIVE_BIT, "i453: AUDIO_TICK_ACTIVE_BIT");
        checkEq(0L, HostCoreRuntime.AUDIO_TICK_ACTIVE_BIT & HostCoreRuntime.EXT_HOOK_ACTIVE_BIT,
            "i453: disjoint from EXT_HOOK_ACTIVE_BIT");
        checkEq(0L, HostCoreRuntime.AUDIO_TICK_ACTIVE_BIT & ((1L << HostAbi.HOOK_ACTIVE_COUNT) - 1L),
            "i453: disjoint from canonical HOOK_* bits");

        // Dedicated server never spawns the client audio pump.
        MockBackend srvBe = new MockBackend();
        HostCoreRuntime srv = new HostCoreRuntime(
            srvBe, tmp.resolve("i453-srv"), HostAbi.MC_26_4_1, true, false, true
        );
        check(srv.init(0L), "i453: srv init");
        try {
            srv.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.AUDIO_TICK_ACTIVE_BIT);
            srv.syncHooksMask();
            srv.setClientAudioConnected(true);
            check(!srv.hasActiveAudioTick(), "i453: dedicated server ignores AUDIO_TICK_ACTIVE_BIT");
            check(!srv.isClientAudioPumpRunning(), "i453: dedicated server never starts pump");
        } finally {
            srv.shutdown();
        }

        // Client: zero-tax when unsubscribed, pumps callback + C2S while no drainClientCommands runs,
        // skips C2S when local-only/cannot send off-thread, and stops/joins on disconnect, unsubscribe, shutdown.
        MockBackend cliBe = new MockBackend();
        HostCoreRuntime cli = new HostCoreRuntime(
            cliBe, tmp.resolve("i453-cli"), HostAbi.MC_26_4_1, true, false, false
        );
        check(cli.init(0L), "i453: cli init");
        try {
            java.util.concurrent.atomic.AtomicInteger pumpTicks = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicBoolean allowOffThread = new java.util.concurrent.atomic.AtomicBoolean(false);
            java.util.concurrent.CopyOnWriteArrayList<byte[]> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
            cli.setClientAudioPump(pumpTicks::incrementAndGet);
            cli.installDefaultNetC2sSender(new HostCoreRuntime.NetC2sSender() {
                @Override
                public boolean sendC2s(String channel, byte[] payload, int off, int len) {
                    throw new AssertionError("i453: render-thread sendC2s must not be called off-thread");
                }

                @Override
                public boolean canSendOffThread() {
                    return allowOffThread.get();
                }

                @Override
                public boolean sendC2sOffThread(String channel, byte[] payload, int off, int len) {
                    sent.add(java.util.Arrays.copyOfRange(payload, off, off + len));
                    return true;
                }
            });

            // Unsubscribed: zero setConfig traffic and zero pump thread.
            cli.setClientAudioConnected(true);
            check(!cli.hasActiveAudioTick(), "i453: inactive when unsubscribed");
            check(!cli.isClientAudioPumpRunning(), "i453: no pump when unsubscribed");
            check(!cliBe.configs.containsKey(HostCoreRuntime.CFG_AUDIO_CONNECTED),
                "i453: no config write when unsubscribed");

            // Subscribe and connect: pump runs without any HOOK_FRAME_BEGIN or drainClientCommands.
            cliBe.hooksMask = HostCoreRuntime.AUDIO_TICK_ACTIVE_BIT;
            cli.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, cliBe.hooksMask);
            cli.syncHooksMask();
            cli.setClientAudioConnected(true);
            check(cli.hasActiveAudioTick(), "i453: active after sync");
            check(cli.isClientAudioPumpRunning(), "i453: pump started");
            check("true".equals(cliBe.configs.get(HostCoreRuntime.CFG_AUDIO_CONNECTED)),
                "i453: published connected=true");

            // While canSendOffThread is false (e.g. singleplayer/connecting), C2S stays in PacketArena.
            byte[] p1 = new byte[] { 1, 2, 3, 4 };
            byte[] p2 = new byte[] { 5, 6, 7 };
            check(cli.pushNetC2s(7L, "earshot:voice", p1, 0, p1.length), "i453: push p1");
            check(cli.pushNetC2s(7L, "earshot:voice", p2, 0, p2.length), "i453: push p2");
            long deadline = System.nanoTime() + 1_000_000_000L;
            while (pumpTicks.get() < 3 && System.nanoTime() < deadline) {
                Thread.sleep(10L);
            }
            check(pumpTicks.get() >= 3, "i453: pump ticked steadily (got " + pumpTicks.get() + ")");
            checkEq(0, sent.size(), "i453: C2S not drained when canSendOffThread=false");
            check(cli.hasPendingNetC2s(), "i453: C2S retained in PacketArena");

            // Enable off-thread remote send: pump drains both packets in FIFO order with no render tick.
            allowOffThread.set(true);
            deadline = System.nanoTime() + 1_000_000_000L;
            while (sent.size() < 2 && System.nanoTime() < deadline) {
                Thread.sleep(10L);
            }
            checkEq(2, sent.size(), "i453: both C2S packets flushed off-thread");
            check(!cli.hasPendingNetC2s(), "i453: PacketArena C2S drained");
            checkEq((int) HostAbi.PACKET_HEADER_BYTES + 4, sent.get(0).length, "i453: p1 FIFO order");
            checkEq((int) HostAbi.PACKET_HEADER_BYTES + 3, sent.get(1).length, "i453: p2 FIFO order");

            // Disconnect stops and joins pump and publishes connected=false.
            cli.setClientAudioConnected(false);
            check(!cli.isClientAudioPumpRunning(), "i453: pump stopped on disconnect");
            check("false".equals(cliBe.configs.get(HostCoreRuntime.CFG_AUDIO_CONNECTED)),
                "i453: published connected=false");

            // Reconnect, then unsubscribe -> pump stops and joins.
            cli.setClientAudioConnected(true);
            check(cli.isClientAudioPumpRunning(), "i453: pump restarted on reconnect");
            cliBe.hooksMask = 0L;
            cli.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
            cli.syncHooksMask();
            check(!cli.isClientAudioPumpRunning(), "i453: pump stopped on unsubscribe");

            // Restart and verify shutdown stops and joins cleanly.
            cliBe.hooksMask = HostCoreRuntime.AUDIO_TICK_ACTIVE_BIT;
            cli.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, cliBe.hooksMask);
            cli.syncHooksMask();
            check(cli.isClientAudioPumpRunning(), "i453: pump restarted before shutdown");
        } finally {
            cli.shutdown();
        }
        check(!cli.isClientAudioPumpRunning(), "i453: pump stopped on shutdown");
    }
    private static void testIssue454PlayerDeathAndRespawnExtHooks(Path tmp) throws Exception {
        checkEq(56, HostAbi.HOOK_ACTIVE_COUNT, "i454: HOOK_ACTIVE_COUNT");
        checkEq(1L << 62, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT, "i454: EXT_HOOK_ACTIVE_BIT");
        checkEq(1L << 62, HostCoreRuntime.EXT_HOOK_DISPATCH_TAG, "i454: EXT_HOOK_DISPATCH_TAG");
        checkEq(72, HostCoreRuntime.PLAYER_LIFE_BYTES, "i454: PLAYER_LIFE_BYTES");
        check(HostCoreRuntime.PLAYER_LIFE_BYTES <= HostAbi.HF_COMBAT_LOOT_MAILBOX_BYTES, "i454: fits mailbox");

        MockBackend be = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(
            be, tmp.resolve("i454-srv"), HostAbi.MC_26_4_1, true, false, true
        );
        check(rt.init(0L), "i454: dedicated init");
        try {
            check(!rt.hasActiveExtHooks(), "i454: inactive by default");
            int before = be.dispatchedHooks.size();
            checkEq(0, rt.dispatchPlayerDeath((1L << 32) | 42L, 0, 1, 2, 3, 99L, 0L, 0L, 0),
                "i454: death skipped when unsubscribed");
            checkEq(0, rt.dispatchPlayerRespawn((1L << 32) | 42L, (1L << 32) | 42L, 0, 0, 1, 2, 3, 0),
                "i454: respawn skipped when unsubscribed");
            checkEq(before, be.dispatchedHooks.size(), "i454: zero FFM calls when unsubscribed");

            OffHeapRegion frame = rt.hostFrame();
            be.hooksMask = HostCoreRuntime.EXT_HOOK_ACTIVE_BIT;
            frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, be.hooksMask);
            rt.syncHooksMask();
            check(rt.hasActiveExtHooks(), "i454: active after sync");

            // Ensure extended hook low ID bits never trip preGlDispatchHook (even for id == 16 == HOOK_FRAME_BEGIN).
            final int[] preGlCalls = new int[1];
            rt.setPreGlDispatchHook(() -> preGlCalls[0]++);
            rt.dispatch(HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostAbi.HOOK_FRAME_BEGIN);
            checkEq(0, preGlCalls[0], "i454: ext hook never triggers preGlDispatchHook");

            // Seed all 72 mailbox bytes with a sentinel pattern to verify exact save/restore.
            final long base = HostAbi.HF_COMBAT_LOOT_MAILBOX;
            for (int i = 0; i < 9; i++) {
                frame.putLong(base + i * 8L, 0xA500_0000_0000_0000L | (i + 1L));
            }
            final byte[] seen = new byte[HostCoreRuntime.PLAYER_LIFE_BYTES];
            final long[] seenHook = new long[1];
            be.onDispatch = () -> {
                seenHook[0] = be.dispatchedHooks.get(be.dispatchedHooks.size() - 1);
                frame.getBytes(base, seen, 0, seen.length);
            };

            long dtHash = Xxh64.hash("minecraft:arrow");
            long attacker = (1L << 32) | 77L;
            {
                long direct = (1L << 32) | 901L;
                int rawFlags = HostCoreRuntime.PLAYER_DEATH_FLAG_PROJECTILE
                    | HostCoreRuntime.PLAYER_DEATH_FLAG_KEEP_INVENTORY
                    | 0xFF00;
                rt.dispatchPlayerDeath(
                    (1L << 32) | 42L, -1, -12.25, Double.NaN, 1024.75, dtHash, attacker, direct, rawFlags
                );
                checkEq(HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_PLAYER_DEATH,
                    seenHook[0], "i454: death dispatch tag+id");
                ByteBuffer bb = ByteBuffer.wrap(seen).order(ByteOrder.LITTLE_ENDIAN);
                checkEq(HostCoreRuntime.PLAYER_LIFE_MAGIC, bb.getInt(0), "i454: death magic");
                checkEq('M', seen[0] & 0xFF, "i454: MPL1[0]");
                checkEq('P', seen[1] & 0xFF, "i454: MPL1[1]");
                checkEq('L', seen[2] & 0xFF, "i454: MPL1[2]");
                checkEq('1', seen[3] & 0xFF, "i454: MPL1[3]");
                checkEq(1, bb.getShort(4) & 0xFFFF, "i454: death version");
                checkEq(1, bb.getShort(6) & 0xFFFF, "i454: death kind");
                checkEq(HostCoreRuntime.PLAYER_DEATH_FLAG_PROJECTILE
                    | HostCoreRuntime.PLAYER_DEATH_FLAG_KEEP_INVENTORY, bb.getInt(8), "i454: death flags masked");
                checkEq(-1, bb.getInt(12), "i454: death dim");
                checkEq(42, bb.getInt(16), "i454: death player_id");
                checkEq(0, bb.getInt(20), "i454: death old_player_id zero");
                check(bb.getDouble(24) == -12.25, "i454: death x");
                check(bb.getDouble(32) == 0.0, "i454: death NaN y sanitized");
                check(bb.getDouble(40) == 1024.75, "i454: death z");
                checkEq(dtHash, bb.getLong(48), "i454: death damage_type_hash");
                checkEq(attacker, bb.getLong(56), "i454: death attacker");
                checkEq(direct, bb.getLong(64), "i454: death direct");
                for (int i = 0; i < 9; i++) {
                    checkEq(0xA500_0000_0000_0000L | (i + 1L), frame.getLong(base + i * 8L),
                        "i454: death restores mailbox word " + i);
                }
            }

            // Respawn from Nether (-1) to Overworld (0) checks from_dim and zeroed reserved tail.
            rt.dispatchPlayerRespawn(
                (1L << 32) | 42L, (1L << 32) | 41L, 0, -1, 0.5, 65.0, Double.POSITIVE_INFINITY,
                HostCoreRuntime.PLAYER_RESPAWN_FLAG_ALIVE
                    | HostCoreRuntime.PLAYER_RESPAWN_FLAG_KEEP_INVENTORY
                    | 0x80
            );
            checkEq(HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_PLAYER_RESPAWN,
                seenHook[0], "i454: respawn dispatch tag+id");
            ByteBuffer rb = ByteBuffer.wrap(seen).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(HostCoreRuntime.PLAYER_LIFE_MAGIC, rb.getInt(0), "i454: respawn magic");
            checkEq(1, rb.getShort(4) & 0xFFFF, "i454: respawn version");
            checkEq(2, rb.getShort(6) & 0xFFFF, "i454: respawn kind");
            checkEq(HostCoreRuntime.PLAYER_RESPAWN_FLAG_ALIVE
                | HostCoreRuntime.PLAYER_RESPAWN_FLAG_KEEP_INVENTORY, rb.getInt(8), "i454: respawn flags masked");
            checkEq(0, rb.getInt(12), "i454: respawn dim");
            checkEq(42, rb.getInt(16), "i454: respawn player_id");
            checkEq(41, rb.getInt(20), "i454: respawn old_player_id");
            check(rb.getDouble(24) == 0.5 && rb.getDouble(32) == 65.0 && rb.getDouble(40) == 0.0,
                "i454: respawn pos + Inf z sanitized");
            checkEq(-1, rb.getInt(48), "i454: respawn from_dim");
            checkEq(0, rb.getInt(52), "i454: respawn reserved0 zero");
            checkEq(0L, rb.getLong(56), "i454: respawn reserved1 zero");
            checkEq(0L, rb.getLong(64), "i454: respawn reserved2 zero");
            for (int i = 0; i < 9; i++) {
                checkEq(0xA500_0000_0000_0000L | (i + 1L), frame.getLong(base + i * 8L),
                    "i454: respawn restores mailbox word " + i);
            }
            checkEq(0, preGlCalls[0], "i454: death/respawn never trigger preGlDispatchHook");

            // Re-entrant dispatchPlayerDeath inside CMD_EXEC (/kill) drains the death hook's own
            // commands before returning (prior to vanilla dropAllDeathLoot), returns
            // OUT_SUPPRESS_VANILLA_DROPS, keeps serverCmdScratch and the outer actor intact, and
            // runs previously queued trailing commands afterwards in strict FIFO order.
            final List<String> deathOrder = new ArrayList<>();
            final String[] killScratchAfter = new String[1];
            final int[] deathRc = new int[1];
            final long[] deathActor = new long[1];
            final long[] outerActorAfter = new long[1];
            final long dyingEid = (1L << 32) | 42L;
            be.nextDispatchRc = HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
            be.onDispatch = () -> {
                long last = be.dispatchedHooks.get(be.dispatchedHooks.size() - 1);
                if (last == (HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_PLAYER_DEATH)) {
                    for (String dc : List.of("/clear-inv", "/clear-xp")) {
                        byte[] db = dc.getBytes(StandardCharsets.UTF_8);
                        byte[] drec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, db, 0, db.length);
                        check(rt.rings().serverCmd.tryPush(drec, 0, drec.length), "death-drain: push " + dc);
                    }
                }
            };
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    if (opcode == HostAbi.CMD_EXEC) {
                        String cmd = new String(payload, offset, length, StandardCharsets.UTF_8);
                        deathOrder.add(cmd);
                        if ("/kill".equals(cmd)) {
                            deathRc[0] = rt.dispatchPlayerDeath(dyingEid, 0, 0, 64, 0, dtHash, 0L, 0L, 0);
                            deathOrder.add("dropAllDeathLoot");
                            killScratchAfter[0] = new String(payload, offset, length, StandardCharsets.UTF_8);
                            outerActorAfter[0] = rt.activeServerCommandActor();
                        } else if ("/clear-inv".equals(cmd)) {
                            deathActor[0] = rt.activeServerCommandActor();
                        }
                        return true;
                    }
                    return false;
                }
            });
            for (String c : List.of("/kill", "/after1", "/after2")) {
                byte[] cb = c.getBytes(StandardCharsets.UTF_8);
                byte[] rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, cb, 0, cb.length);
                check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "death-drain: push " + c);
            }
            int outerDrained = rt.drainServerCommandsForActor(77L);
            checkEq(3, outerDrained, "death-drain: outer loop ran /kill, /after1, /after2");
            checkEq(HostAbi.OUT_SUPPRESS_VANILLA_DROPS, deathRc[0], "death-drain: returns OUT_SUPPRESS_VANILLA_DROPS");
            check(List.of("/kill", "/clear-inv", "/clear-xp", "dropAllDeathLoot", "/after1", "/after2").equals(deathOrder),
                "death-drain: death cmds run before dropAllDeathLoot and before deferred tail, got " + deathOrder);
            checkEq("/kill", killScratchAfter[0], "death-drain: serverCmdScratch preserved");
            checkEq(dyingEid, deathActor[0], "death-drain: death cmds bound to dying player actor");
            checkEq(77L, outerActorAfter[0], "death-drain: outer actor restored");
            checkEq(0L, rt.activeServerCommandActor(), "death-drain: actor cleared after drain");
            be.nextDispatchRc = 0;

            // Pre-damage slot snapshots preserve the tool state seen by CMD_DROP_BLOCK_LOOT records
            // queued before a synchronous hurtAndBreak upcall without draining inside dispatch.
            check(!rt.hasPendingServerCommands(), "snap: empty ring");
            rt.recordPreDamageSlotSnapshot(42, 0, "ignored-when-empty");
            final List<Object> seenTools = new ArrayList<>();
            final List<Object> seenOther = new ArrayList<>();
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    if (opcode == HostAbi.CMD_DROP_BLOCK_LOOT) {
                        seenTools.add(rt.lookupPreDamageSlotSnapshot(42, 0));
                        seenOther.add(rt.lookupPreDamageSlotSnapshot(42, 1));
                        return true;
                    }
                    if (opcode == HostAbi.CMD_EXEC) {
                        rt.invalidatePreDamageSlotSnapshot(42, 0);
                        return true;
                    }
                    return false;
                }
            });
            byte[] lootPayload = new byte[HostAbi.CMD_DROP_BLOCK_LOOT_BYTES];
            byte[] lootRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_DROP_BLOCK_LOOT, 0, lootPayload, 0, lootPayload.length);
            check(rt.rings().serverCmd.tryPush(lootRec, 0, lootRec.length), "snap: push loot #1");
            check(rt.hasPendingServerCommands(), "snap: pending after push");
            rt.recordPreDamageSlotSnapshot(42, 0, "fortune-dur2");
            rt.recordPreDamageSlotSnapshot(42, 0, "fortune-dur1-same-head");
            check(rt.rings().serverCmd.tryPush(lootRec, 0, lootRec.length), "snap: push loot #2");
            rt.recordPreDamageSlotSnapshot(42, 0, "fortune-dur1");
            check(rt.rings().serverCmd.tryPush(lootRec, 0, lootRec.length), "snap: push loot #3");
            checkEq(3, rt.drainServerCommands(), "snap: drain 3 loot cmds");
            checkEq("fortune-dur2", String.valueOf(seenTools.get(0)), "snap: loot #1 sees earliest pre-damage tool");
            checkEq("fortune-dur1", String.valueOf(seenTools.get(1)), "snap: loot #2 sees second pre-damage tool");
            check(seenTools.get(2) == null, "snap: loot #3 queued after break sees live slot");
            check(seenOther.get(0) == null && seenOther.get(1) == null, "snap: other slot unaffected");
            check(rt.lookupPreDamageSlotSnapshot(42, 0) == null, "snap: cleared after drain");

            // Invalidation when a queued slot write runs before a later queued loot roll.
            seenTools.clear();
            byte[] invBytes = "setslot".getBytes(StandardCharsets.UTF_8);
            byte[] invRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, invBytes, 0, invBytes.length);
            check(rt.rings().serverCmd.tryPush(lootRec, 0, lootRec.length), "snap-inv: push loot before");
            check(rt.rings().serverCmd.tryPush(invRec, 0, invRec.length), "snap-inv: push setslot");
            check(rt.rings().serverCmd.tryPush(lootRec, 0, lootRec.length), "snap-inv: push loot after");
            rt.recordPreDamageSlotSnapshot(42, 0, "old-hoe");
            checkEq(3, rt.drainServerCommands(), "snap-inv: drain 3");
            checkEq("old-hoe", String.valueOf(seenTools.get(0)), "snap-inv: loot before setslot sees old-hoe");
            check(seenTools.get(1) == null, "snap-inv: loot after setslot sees live slot");
            rt.setServerCommandListener(null);
            be.onDispatch = null;
        } finally {
            rt.shutdown();
        }
    }

    private static void testServerEventMailboxAndXpOrbHook(Path tmp) throws Exception {
        checkEq("marrow.server_event_region", HostCoreRuntime.CFG_SERVER_EVENT_REGION, "mse1: cfg key");
        checkEq(256, HostCoreRuntime.SERVER_EVENT_MAILBOX_BYTES, "mse1: mailbox size 256");
        MockBackend be = new MockBackend();
        HostCoreRuntime srv = new HostCoreRuntime(
            be, tmp.resolve("mse1-srv"), HostAbi.MC_26_4_1, true, false, true
        );
        byte[] payload = new byte[ServerEventCodec.XP_ORB_EVENT_BYTES];
        int plen = ServerEventCodec.encodeXpOrbEvent(
            payload, 0, ServerEventCodec.XP_ORB_EV_PICKUP, ServerEventCodec.REMOVAL_UNKNOWN,
            ServerEventCodec.XP_ORB_FLAG_PLAYER_ALIVE, -1, 7, 0x1_0000_002AL, 0L,
            1.5, 64.0, -2.5, 180_600, 1, 10, 0, 0, 0, 2, 5
        );
        checkEq(88, plen, "mse1: encoded len");
        checkEq(0, srv.dispatchServerEvent(HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, payload, plen, -1, 1, 64, -3),
            "mse1: skipped before init");
        check(srv.init(0L), "mse1: dedicated server init");
        checkEq(0, srv.dispatchServerEvent(HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, payload, plen, -1, 1, 64, -3),
            "mse1: skipped when unsubscribed");
        check(srv.serverEventRegionForTest() == null, "mse1: no mailbox when unsubscribed");

        OffHeapRegion frame = srv.hostFrame();
        frame.putInt(HostAbi.HF_DIMENSION_ID, 0);
        frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_XP_ORB);
        be.hooksMask = HostAbi.HOOK_XP_ORB;
        srv.syncHooksMask();

        checkEq(0, srv.dispatchServerEvent(HostAbi.HOOK_XP_ORB, 0, payload, plen, -1, 1, 64, -3), "mse1: reject kind 0");
        checkEq(0, srv.dispatchServerEvent(HostAbi.HOOK_XP_ORB, 1, new byte[241], 241, -1, 1, 64, -3), "mse1: reject >240 B");
        be.rejectConfigKey = HostCoreRuntime.CFG_SERVER_EVENT_REGION;
        be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
        checkEq(0, srv.dispatchServerEvent(HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, payload, plen, -1, 1, 64, -3),
            "mse1: rejected cfg fails closed");
        be.rejectConfigKey = null;

        final int[] seen = new int[5];
        be.onDispatch = () -> {
            long last = be.dispatchedHooks.get(be.dispatchedHooks.size() - 1);
            if (last != HostAbi.HOOK_XP_ORB) {
                return;
            }
            OffHeapRegion mb = srv.serverEventRegionForTest();
            seen[0] = mb.getInt(0L);
            seen[1] = mb.getInt(4L);
            seen[2] = mb.getInt(8L);
            seen[3] = frame.getInt(HostAbi.HF_DIMENSION_ID);
            seen[4] = srv.dispatchServerEvent(HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, payload, plen, 1, 1, 64, -3);
            checkEq(ServerEventCodec.MSE1_MAGIC, mb.getInt(0L), "mse1: re-entry preserves outer mailbox");
        };
        be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
        int got = srv.dispatchServerEvent(HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, payload, plen, -1, 1, 64, -3);
        checkEq(HostAbi.OUT_CANCEL_EVENT, got, "mse1: returns OUT_CANCEL_EVENT");
        checkEq(ServerEventCodec.MSE1_MAGIC, seen[0], "mse1: magic");
        checkEq(ServerEventCodec.KIND_XP_ORB, seen[1], "mse1: kind");
        checkEq(88, seen[2], "mse1: len");
        checkEq(-1, seen[3], "mse1: dim set during dispatch");
        checkEq(0, seen[4], "mse1: re-entry suppressed");
        checkEq(0, frame.getInt(HostAbi.HF_DIMENSION_ID), "mse1: dim restored");
        checkEq(0, srv.serverEventRegionForTest().getInt(0L), "mse1: magic cleared");
        checkEq(0, srv.serverEventRegionForTest().getInt(4L), "mse1: kind cleared");

        // The runtime reads the event position from HF_PLAYER_BLOCK_POS: here the block of the orb, not what was left there.
        int[] before = {7, 8, 9};
        for (int k = 0; k < 3; k++) {
            frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k, before[k]);
        }
        final int[] seenPos = new int[3];
        be.onDispatch = () -> {
            for (int k = 0; k < 3; k++) {
                seenPos[k] = frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k);
            }
        };
        for (int[] at : new int[][] {{120, 70, -45}, {-30000000, 3000, 29999999}, {5, -3000, 5}, {0, 0, 0}}) {
            srv.dispatchServerEvent(HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, payload, plen, 0, at[0], at[1], at[2]);
            for (int k = 0; k < 3; k++) {
                checkEq(at[k], seenPos[k], "mse1: event position, axis " + k);
                checkEq(before[k], frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k), "mse1: position restored, axis " + k);
            }
        }
        be.dispatchThrow = new IllegalStateException("boom");
        try {
            srv.dispatchServerEvent(HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, payload, plen, 0, 1, 2, 3);
        } catch (IllegalStateException expected) {
            // The frame matters here, not who reports the error.
        } finally {
            be.dispatchThrow = null;
        }
        for (int k = 0; k < 3; k++) {
            checkEq(before[k], frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k), "mse1: position restored after a throw, axis " + k);
        }

        // Negative native rc must never look like OUT_CANCEL_EVENT.
        be.onDispatch = null;
        be.nextDispatchRc = -1;
        checkEq(0, srv.dispatchServerEvent(HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, payload, plen, 0, 1, 64, -3),
            "mse1: negative rc clamped to 0");
        srv.shutdown();
        check(srv.serverEventRegionForTest() == null, "mse1: cleared on shutdown");
    }

    private static void testIssue336ClientCommandHookAndIsolation(Path tmp) throws Exception {
        checkEq("marrow.client_command_region", HostCoreRuntime.CFG_CLIENT_COMMAND_REGION, "i336: cfg key");
        checkEq(768, HostCoreRuntime.CLIENT_COMMAND_MAILBOX_BYTES, "i336: mailbox size 4 + 764");
        checkEq(1L << 45, HostAbi.HOOK_CLIENT_COMMAND, "i336: hook bit 45");
        checkEq(56, HostAbi.HOOK_ACTIVE_COUNT, "i336: HOOK_ACTIVE_COUNT");
        checkEq(1L << 54, HostAbi.HOOK_ENTITY_SPAWN, "spawn: hook bit 54");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_ENTITY_SPAWN) != 0L, "spawn: server domain");
        check((HostAbi.HOOK_DOMAIN_CLIENT_MASK & HostAbi.HOOK_ENTITY_SPAWN) == 0L, "spawn: not client domain");
        checkEq(1L << 48, HostAbi.HOOK_XP_ORB, "xp: hook bit 48");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_XP_ORB) != 0L, "xp: server domain");
        check((HostAbi.HOOK_DOMAIN_CLIENT_MASK & HostAbi.HOOK_XP_ORB) == 0L, "xp: not client domain");
        check(HostAbi.isHookWired(48), "xp: wired on 26.4.1");
        checkEq(HostAbi.CAP_WORLD_READ, HostAbi.hookRequiredCaps(48), "xp: requires CAP_WORLD_READ");
        checkEq("XpOrb", HostAbi.hookName(48), "xp: hookName(48)");
        checkEq(1L << 49, HostAbi.HOOK_BLOCK_ATTACK, "pillar-e: HOOK_BLOCK_ATTACK bit 49");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_BLOCK_ATTACK) != 0L, "pillar-e: block attack server domain");
        check((HostAbi.HOOK_DOMAIN_CLIENT_MASK & HostAbi.HOOK_BLOCK_ATTACK) == 0L, "pillar-e: block attack not client domain");
        checkEq(1L << 50, HostAbi.HOOK_ITEM_TOOLTIP, "tt: hook bit 50");
        check((HostAbi.HOOK_DOMAIN_CLIENT_MASK & HostAbi.HOOK_ITEM_TOOLTIP) != 0L, "tt: client domain");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_ITEM_TOOLTIP) == 0L, "tt: not server domain");
        check(HostAbi.isHookWired(50), "tt: wired on 26.4.1");
        checkEq(HostAbi.CAP_HUD, HostAbi.hookRequiredCaps(50), "tt: requires CAP_HUD");
        checkEq("ItemTooltip", HostAbi.hookName(50), "tt: hookName(50)");
        checkEq(1 << 11, HostCoreRuntime.EV_FLAG_ITEM_STACK_ON_ME, "sc: EV_FLAG_ITEM_STACK_ON_ME");
        checkEq(1 << 12, HostCoreRuntime.EV_FLAG_ITEM_STACK_ON_OTHER, "sc: EV_FLAG_ITEM_STACK_ON_OTHER");
        {
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_ITEM_TOOLTIP;
            HostCoreRuntime srv = new HostCoreRuntime(be, tmp.resolve("tt-srv"), HostAbi.MC_26_4_1, true, false, true);
            check(srv.init(0L), "tt: srv init");
            be.nextDispatchRc = 7;
            checkEq(0, srv.dispatchItemTooltip(0x1234L, 1, 0, HostQueryCodec.TT_FLAG_SHIFT), "tt: dedicated skips");
            srv.shutdown();
        }
        {
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(be, tmp.resolve("tt-cli"), HostAbi.MC_26_4_1, true, false, false);
            checkEq(0, rt.dispatchItemTooltip(0x1234L, 1, 0, 0), "tt: pre-init skips");
            check(rt.init(0L), "tt: cli init");
            checkEq(0, rt.dispatchItemTooltip(0x1234L, 1, 0, 0), "tt: unsubscribed skips");
            OffHeapRegion fr = rt.hostFrame();
            fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ITEM_TOOLTIP);
            be.hooksMask = HostAbi.HOOK_ITEM_TOOLTIP;
            rt.syncHooksMask();
            checkEq(0, rt.dispatchItemTooltip(0L, 1, 0, 0), "tt: zero hash skips");
            fr.putLong(HostAbi.HF_HELD_STACK, 0x9999L);
            fr.putInt(HostAbi.HF_HELD_STACK + 8L, 3);
            fr.putInt(HostAbi.HF_HELD_STACK + 12L, 77);
            fr.putInt(HostAbi.HF_INTERACT_FLAGS, 0x55);
            final long[] seen = new long[4];
            final int[] nested = new int[] { -1 };
            be.onDispatch = () -> {
                seen[0] = fr.getLong(HostAbi.HF_HELD_STACK);
                seen[1] = fr.getInt(HostAbi.HF_HELD_STACK + 8L);
                seen[2] = fr.getInt(HostAbi.HF_HELD_STACK + 12L);
                seen[3] = fr.getInt(HostAbi.HF_INTERACT_FLAGS);
                nested[0] = rt.dispatchItemTooltip(0xAAAAL, 2, 5, 0);
            };
            be.nextDispatchRc = 1;
            checkEq(1, rt.dispatchItemTooltip(0x1234L, 16, 42, HostQueryCodec.TT_FLAG_SHIFT | 0x8000_0000), "tt: dispatched");
            checkEq(0x1234L, seen[0], "tt: held hash set");
            checkEq(16L, seen[1], "tt: held count set");
            checkEq(42L, seen[2], "tt: held meta set");
            checkEq((long) HostQueryCodec.TT_FLAG_SHIFT, seen[3], "tt: flags masked");
            checkEq(0, nested[0], "tt: re-entry blocked");
            checkEq(0x9999L, fr.getLong(HostAbi.HF_HELD_STACK), "tt: held hash restored");
            checkEq(3, fr.getInt(HostAbi.HF_HELD_STACK + 8L), "tt: held count restored");
            checkEq(77, fr.getInt(HostAbi.HF_HELD_STACK + 12L), "tt: held meta restored");
            checkEq(0x55, fr.getInt(HostAbi.HF_INTERACT_FLAGS), "tt: flags restored");
            rt.shutdown();
        }
        checkEq(1L << 51, HostAbi.HOOK_LIVING_DEATH, "ld: hook bit 51");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_LIVING_DEATH) != 0L, "ld: server domain");
        check(HostAbi.isHookWired(51), "ld: wired on 26.4.1");
        checkEq(HostAbi.CAP_WORLD_READ, HostAbi.hookRequiredCaps(51), "ld: requires CAP_WORLD_READ");
        checkEq("LivingDeath", HostAbi.hookName(51), "ld: hookName(51)");
        checkEq(1L << 52, HostAbi.HOOK_ENTITY_INTERACT, "ei: hook bit 52");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_ENTITY_INTERACT) != 0L, "ei: server domain");
        check(HostAbi.isHookWired(52), "ei: wired on 26.4.1");
        checkEq(HostAbi.CAP_WORLD_READ, HostAbi.hookRequiredCaps(52), "ei: requires CAP_WORLD_READ");
        checkEq("EntityInteract", HostAbi.hookName(52), "ei: hookName(52)");
        check((HostAbi.HOOK_DOMAIN_CLIENT_MASK & HostAbi.HOOK_CLIENT_COMMAND) != 0L, "i336: client domain");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_CLIENT_COMMAND) == 0L, "i336: not server domain");
        check(HostAbi.isHookWired(45), "i336: wired on 26.4.1");
        checkEq(HostAbi.CAP_INPUT, HostAbi.hookRequiredCaps(45), "i336: requires CAP_INPUT");
        checkEq("ClientCommand", HostAbi.hookName(45), "i336: hookName(45)");

        // 1. Dedicated server never dispatches or allocates the client command mailbox.
        {
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_CLIENT_COMMAND;
            HostCoreRuntime srv = new HostCoreRuntime(
                be, tmp.resolve("i336-srv"), HostAbi.MC_26_4_1, true, false, true
            );
            check(srv.init(0L), "i336: dedicated init");
            be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            check(!srv.dispatchClientCommand("mymod list"), "i336: dedicated skips dispatch");
            check(srv.clientCommandRegionForTest() == null, "i336: dedicated never allocates mailbox");
            check(!be.dispatchedHooks.contains(HostAbi.HOOK_CLIENT_COMMAND), "i336: dedicated never calls backend");
            srv.shutdown();
        }

        // 2. Client gating, mailbox reuse, isolation from server HF_STATUS_*, UTF-8 clamping,
        //    double-slash preservation, cancel vs negative rc, suppression, re-entrancy, and shutdown.
        {
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                be, tmp.resolve("i336-cli"), HostAbi.MC_26_4_1, true, false, false
            );
            check(!rt.dispatchClientCommand("mymod list"), "i336: skipped before init");
            check(rt.init(0L), "i336: client init");

            // Inactive hook: zero overhead, no mailbox allocated, no dispatch.
            check(!rt.dispatchClientCommand("mymod list"), "i336: skipped when hook inactive");
            check(rt.clientCommandRegionForTest() == null, "i336: no mailbox when inactive");
            check(!be.dispatchedHooks.contains(HostAbi.HOOK_CLIENT_COMMAND), "i336: no dispatch when inactive");

            // Activate HOOK_CLIENT_COMMAND and HOOK_COMMAND_EXEC.
            OffHeapRegion frame = rt.hostFrame();
            frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_CLIENT_COMMAND | HostAbi.HOOK_COMMAND_EXEC);
            be.hooksMask = HostAbi.HOOK_CLIENT_COMMAND | HostAbi.HOOK_COMMAND_EXEC;
            rt.syncHooksMask();

            // Null/empty commands are ignored.
            check(!rt.dispatchClientCommand(null), "i336: null ignored");
            check(!rt.dispatchClientCommand(""), "i336: empty ignored");
            check(rt.clientCommandRegionForTest() == null, "i336: empty does not allocate mailbox");

            // Rejecting CFG_CLIENT_COMMAND_REGION fails closed without dispatching.
            be.rejectConfigKey = HostCoreRuntime.CFG_CLIENT_COMMAND_REGION;
            be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            check(!rt.dispatchClientCommand("mymod list"), "i336: rejected cfg fails closed");
            check(rt.clientCommandRegionForTest() == null, "i336: rejected cfg retains nothing");
            check(!be.dispatchedHooks.contains(HostAbi.HOOK_CLIENT_COMMAND), "i336: rejected cfg skips dispatch");
            be.rejectConfigKey = null;

            // Seed server mailbox to prove client dispatch never touches HF_STATUS_* or HF_COMBAT_LOOT_*.
            byte[] srvSentinel = "server secret".getBytes(StandardCharsets.UTF_8);
            frame.putInt(HostAbi.HF_STATUS_LEN, srvSentinel.length);
            frame.putBytes(HostAbi.HF_STATUS_DATA, srvSentinel, 0, srvSentinel.length);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_ACTOR, 0x1122L);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_HASH, 0x3344L);
            frame.putByte(HostAbi.HF_COMBAT_LOOT_FLAGS, (byte) 3);

            final String[] seenText = new String[1];
            final int[] seenSrvLen = new int[1];
            final boolean[] nestedResult = new boolean[1];
            final boolean[] tryReenter = new boolean[1];
            be.onDispatch = () -> {
                long last = be.dispatchedHooks.get(be.dispatchedHooks.size() - 1);
                if (last != HostAbi.HOOK_CLIENT_COMMAND) {
                    return;
                }
                OffHeapRegion mb = rt.clientCommandRegionForTest();
                int len = mb.getInt(0L);
                byte[] buf = new byte[len];
                mb.getBytes(4L, buf, 0, len);
                seenText[0] = new String(buf, StandardCharsets.UTF_8);
                seenSrvLen[0] = frame.getInt(HostAbi.HF_STATUS_LEN);
                if (tryReenter[0]) {
                    nestedResult[0] = rt.dispatchClientCommand("nested loop");
                    checkEq(len, mb.getInt(0L), "i336: re-entry keeps outer mailbox len");
                }
            };

            // Cancelled command.
            be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            tryReenter[0] = true;
            int beforeCount = be.dispatchedHooks.size();
            check(rt.dispatchClientCommand("mymod list"), "i336: OUT_CANCEL_EVENT vetoes send");
            check(!nestedResult[0], "i336: re-entrant dispatchClientCommand suppressed");
            checkEq(beforeCount + 1, be.dispatchedHooks.size(), "i336: fired exactly once despite re-entry");
            checkEq("mymod list", seenText[0], "i336: mailbox text matches");
            checkEq(srvSentinel.length, seenSrvLen[0], "i336: server HF_STATUS_LEN untouched during dispatch");
            tryReenter[0] = false;

            OffHeapRegion mb = rt.clientCommandRegionForTest();
            check(mb != null, "i336: mailbox retained");
            long firstAddr = mb.address();
            checkEq(Long.toUnsignedString(firstAddr) + ":768",
                be.configs.get(HostCoreRuntime.CFG_CLIENT_COMMAND_REGION), "i336: descriptor published");
            checkEq(0, mb.getInt(0L), "i336: mailbox len cleared in finally");
            byte[] after = new byte[10];
            mb.getBytes(4L, after, 0, after.length);
            for (byte b : after) {
                checkEq(0, b, "i336: mailbox bytes zeroed in finally");
            }
            // Server mailbox untouched after dispatch.
            checkEq(srvSentinel.length, frame.getInt(HostAbi.HF_STATUS_LEN), "i336: server len preserved");
            byte[] srvRead = new byte[srvSentinel.length];
            frame.getBytes(HostAbi.HF_STATUS_DATA, srvRead, 0, srvRead.length);
            checkEq("server secret", new String(srvRead, StandardCharsets.UTF_8), "i336: server data preserved");
            checkEq(0x1122L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "i336: actor preserved");
            checkEq(0x3344L, frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "i336: hash preserved");
            checkEq(3, frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS), "i336: flags preserved");

            // Uncancelled command and double-slash preservation; reuses same mailbox with no extra setConfig.
            int cfgCallsBefore = be.setConfigCalls.get();
            be.nextDispatchRc = 0;
            check(!rt.dispatchClientCommand("/set stone"), "i336: uncancelled passes through");
            checkEq("/set stone", seenText[0], "i336: double-slash keeps second slash");
            checkEq(firstAddr, rt.clientCommandRegionForTest().address(), "i336: mailbox reused");
            checkEq(cfgCallsBefore, be.setConfigCalls.get(), "i336: no extra setConfig per command");

            // Negative dispatch return (error/re-entrant) never vetoes the player's command.
            be.nextDispatchRc = -1;
            check(!rt.dispatchClientCommand("help"), "i336: negative rc does not cancel");

            // Outer mailbox contents are saved and restored if pre-populated.
            byte[] outer = "outer cmd".getBytes(StandardCharsets.UTF_8);
            mb.putBytes(4L, outer, 0, outer.length);
            mb.putInt(0L, outer.length);
            be.nextDispatchRc = 0;
            check(!rt.dispatchClientCommand("inner"), "i336: inner dispatch");
            checkEq("inner", seenText[0], "i336: inner text seen");
            checkEq(outer.length, mb.getInt(0L), "i336: outer len restored");
            byte[] outerRead = new byte[outer.length];
            mb.getBytes(4L, outerRead, 0, outerRead.length);
            checkEq("outer cmd", new String(outerRead, StandardCharsets.UTF_8), "i336: outer bytes restored");
            mb.putInt(0L, 0);
            mb.fillZero(4L, outer.length);

            // Multi-byte UTF-8 truncation stays on a complete codepoint boundary (763 'a' + 2-byte U+00E9 -> 763).
            String longCmd = "a".repeat(763) + "\u00E9";
            check(!rt.dispatchClientCommand(longCmd), "i336: long utf8 dispatch");
            checkEq(763, seenText[0].getBytes(StandardCharsets.UTF_8).length, "i336: utf8 clamped on boundary");

            // Explicit suppression (used by Ui.send_chat("/...")) skips dispatch and restores on exit.
            be.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            int supBefore = be.dispatchedHooks.size();
            rt.enterClientCommandSuppress();
            try {
                check(!rt.dispatchClientCommand("mymod list"), "i336: suppressed send_chat skips hook");
            } finally {
                rt.exitClientCommandSuppress();
            }
            checkEq(supBefore, be.dispatchedHooks.size(), "i336: suppressed send_chat made 0 dispatches");
            check(rt.dispatchClientCommand("mymod list"), "i336: dispatch resumes after exitClientCommandSuppress");

            // Re-entrant drainClientCommands returns 0 immediately without clobbering clientCmdScratch.
            final int[] nestedCliDrain = new int[1];
            final List<String> cliOrder = new ArrayList<>();
            rt.setClientCommandListener(new HostCoreRuntime.ClientCommandListener() {
                @Override
                public void onOpenScreen(int player, int screenId, int dim, long pos64, boolean open) {}

                @Override
                public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    if (opcode == HostAbi.CMD_CHAT) {
                        String before = new String(payload, offset, length, StandardCharsets.UTF_8);
                        nestedCliDrain[0] += rt.drainClientCommands();
                        String afterDrain = new String(payload, offset, length, StandardCharsets.UTF_8);
                        checkEq(before, afterDrain, "i336: clientCmdScratch intact across nested drain");
                        cliOrder.add(before);
                        return true;
                    }
                    return false;
                }
            });
            byte[] c1 = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHAT, 0, "/one".getBytes(StandardCharsets.UTF_8), 0, 4);
            byte[] c2 = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHAT, 0, "/two".getBytes(StandardCharsets.UTF_8), 0, 4);
            check(rt.rings().clientCmd.tryPush(c1, 0, c1.length), "i336: push c1");
            check(rt.rings().clientCmd.tryPush(c2, 0, c2.length), "i336: push c2");
            checkEq(2, rt.drainClientCommands(), "i336: drained both client cmds");
            checkEq(0, nestedCliDrain[0], "i336: nested drainClientCommands returned 0");
            check(cliOrder.equals(List.of("/one", "/two")), "i336: client cmd FIFO preserved");

            // 3. Concurrent server dispatchCommandExec and client dispatchClientCommand never clobber each other.
            frame.putInt(HostAbi.HF_STATUS_LEN, 0);
            be.nextDispatchRc = 0;
            final AtomicInteger srvOk = new AtomicInteger();
            final AtomicInteger cliOk = new AtomicInteger();
            final List<String> raceErrors = new CopyOnWriteArrayList<>();
            be.onDispatch = () -> {
                long last = be.dispatchedHooks.get(be.dispatchedHooks.size() - 1);
                if (last == HostAbi.HOOK_COMMAND_EXEC) {
                    int sl = frame.getInt(HostAbi.HF_STATUS_LEN);
                    byte[] sb = new byte[sl];
                    frame.getBytes(HostAbi.HF_STATUS_DATA, sb, 0, sl);
                    String s = new String(sb, StandardCharsets.UTF_8);
                    if (!s.startsWith("srv-")) {
                        raceErrors.add("server saw: " + s);
                    } else if (frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) != 2) {
                        raceErrors.add("server saw perm level: " + frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS));
                    } else if (mb.getInt(0L) != 0) {
                        raceErrors.add("server saw non-empty client mailbox: " + mb.getInt(0L));
                    } else {
                        srvOk.incrementAndGet();
                    }
                } else if (last == HostAbi.HOOK_CLIENT_COMMAND) {
                    int cl = mb.getInt(0L);
                    byte[] cb = new byte[cl];
                    mb.getBytes(4L, cb, 0, cl);
                    String s = new String(cb, StandardCharsets.UTF_8);
                    if (!s.startsWith("cli-")) {
                        raceErrors.add("client saw: " + s);
                    } else if (frame.getInt(HostAbi.HF_STATUS_LEN) != 0) {
                        raceErrors.add("client saw non-empty server mailbox: " + frame.getInt(HostAbi.HF_STATUS_LEN));
                    } else {
                        cliOk.incrementAndGet();
                    }
                }
            };
            final int iters = 100;
            Thread tSrv = new Thread(() -> {
                for (int i = 0; i < iters; i++) {
                    rt.dispatchCommandExec(42L, 2, "/srv-" + i);
                }
            }, "i336-srv-thread");
            Thread tCli = new Thread(() -> {
                for (int i = 0; i < iters; i++) {
                    rt.dispatchClientCommand("cli-" + i);
                }
            }, "i336-cli-thread");
            tSrv.start();
            tCli.start();
            tSrv.join(10_000L);
            tCli.join(10_000L);
            check(!tSrv.isAlive() && !tCli.isAlive(), "i336: concurrent threads finished");
            check(raceErrors.isEmpty(), "i336: no cross-thread mailbox race: " + raceErrors);
            checkEq(iters, srvOk.get(), "i336: all server commands observed cleanly");
            checkEq(iters, cliOk.get(), "i336: all client commands observed cleanly");

            // Shutdown clears and unpublishes the client command mailbox.
            be.onDispatch = null;
            rt.shutdown();
            check(rt.clientCommandRegionForTest() == null, "i336: mailbox cleared on shutdown");
            checkEq("", be.configs.get(HostCoreRuntime.CFG_CLIENT_COMMAND_REGION), "i336: empty cfg on shutdown");
            check(!rt.dispatchClientCommand("mymod list"), "i336: skipped after shutdown");
        }
    }

    private static void testIssue286ClientRecipesCodecAndRegion(Path tmp) throws Exception {
        checkEq("marrow.client_recipes_region", HostCoreRuntime.CFG_CLIENT_RECIPES_REGION, "i286: cfg key");
        checkEq(0x3142_524D, RecipeBookCodec.MRB1_MAGIC, "i286: MRB1 magic");
        checkEq(24, RecipeBookCodec.MRB1_HEADER_BYTES, "i286: MRB1 header bytes");
        checkEq(32, RecipeBookCodec.RECIPE_INFO_BYTES, "i286: RecipeInfo wire bytes");

        // 1. Empty snapshot encodes a valid 24-byte header.
        byte[] empty = RecipeBookCodec.encode(List.of());
        checkEq(24, empty.length, "i286: empty MRB1 length");
        check(RecipeBookCodec.hasValidHeader(empty), "i286: empty MRB1 header valid");
        check(!RecipeBookCodec.hasValidHeader(new byte[23]), "i286: short header rejected");
        byte[] badMagic = empty.clone();
        badMagic[0] ^= 1;
        check(!RecipeBookCodec.hasValidHeader(badMagic), "i286: bad magic rejected");
        byte[] badLen = new byte[25];
        System.arraycopy(empty, 0, badLen, 0, 24);
        check(!RecipeBookCodec.hasValidHeader(badLen), "i286: trailing byte rejected");

        // 2. Large dedup (> 32 entries) skips 0L, preserves first-seen order, and caps cleanly.
        long[] many = new long[100];
        for (int i = 0; i < 100; i++) {
            many[i] = (i % 10 == 0) ? 0L : (long) ((i % 45) + 1);
        }
        long[] dedup = RecipeBookCodec.dedupHashes(many);
        check(dedup.length > 32 && dedup.length <= 45, "i286: large dedup size=" + dedup.length);
        for (int i = 0; i < dedup.length; i++) {
            check(dedup[i] != 0L, "i286: dedup skips 0L");
            for (int j = i + 1; j < dedup.length; j++) {
                check(dedup[i] != dedup[j], "i286: dedup unique");
            }
        }
        checkEq(2L, dedup[0], "i286: dedup first-seen order (i=1 -> 2)");

        // 3. Unsigned ID sorting, duplicate ID drop, invalid entry skip, non-shaped w/h zeroing,
        //    and interning of identical deduplicated ingredient slices.
        long[] planksA = new long[] { 0L, 11L, 22L, 11L };
        long[] planksB = new long[] { 11L, 22L };
        long[] stick = new long[] { 33L };
        byte[] mrb1 = RecipeBookCodec.encode(List.of(
            // Negative signed int -> 0xFFFF_FFFEu32, must sort LAST.
            new RecipeBookCodec.RecipeEntry(-2, RecipeBookCodec.KIND_SMITHING, 9, 9, 900L, 1, 800L,
                new long[][] { new long[] { 44L }, planksB, new long[0] }),
            // Shaped 2x2 with empty cell and duplicate planks.
            new RecipeBookCodec.RecipeEntry(5, RecipeBookCodec.KIND_SHAPED, 2, 2, 500L, 4, 700L,
                new long[][] { planksA, new long[0], stick, planksB }),
            // Duplicate ID 5 (must be ignored).
            new RecipeBookCodec.RecipeEntry(5, RecipeBookCodec.KIND_SHAPELESS, 0, 0, 999L, 1, 700L,
                new long[][] { stick }),
            // Invalid shaped grid mismatch (2x2 != 3) and invalid kind (must be ignored).
            new RecipeBookCodec.RecipeEntry(6, RecipeBookCodec.KIND_SHAPED, 2, 2, 600L, 1, 700L,
                new long[][] { stick, stick, stick }),
            new RecipeBookCodec.RecipeEntry(7, RecipeBookCodec.KIND_COUNT, 0, 0, 600L, 1, 700L,
                new long[][] { stick }),
            // Furnace recipe with ID 2 (must sort FIRST).
            new RecipeBookCodec.RecipeEntry(2, RecipeBookCodec.KIND_FURNACE, 3, 3, 200L, 1, 701L,
                new long[][] { stick })
        ));
        check(RecipeBookCodec.hasValidHeader(mrb1), "i286: encoded MRB1 valid header");
        int rc = Xxh64.le32(mrb1, 8);
        int ic = Xxh64.le32(mrb1, 12);
        int kc = Xxh64.le32(mrb1, 16);
        checkEq(3, rc, "i286: 3 valid unique recipes");
        checkEq(1 + 4 + 3, ic, "i286: 8 total ingredient slots");
        // Interned unique slices: [33] (1) + [11, 22] (2) + [44] (1) = 4 pooled u64s!
        checkEq(4, kc, "i286: identical ingredient slices interned to 4 items");
        checkEq(2, Xxh64.le32(mrb1, 24), "i286: sorted[0].id == 2");
        checkEq(0, mrb1[24 + 5] & 0xFF, "i286: furnace width zeroed");
        checkEq(0, mrb1[24 + 6] & 0xFF, "i286: furnace height zeroed");
        checkEq(5, Xxh64.le32(mrb1, 24 + 32), "i286: sorted[1].id == 5");
        checkEq(500L, Xxh64.le64(mrb1, 24 + 32 + 8), "i286: duplicate id kept first");
        checkEq(2, mrb1[24 + 32 + 5] & 0xFF, "i286: shaped width == 2");
        checkEq(2, mrb1[24 + 32 + 6] & 0xFF, "i286: shaped height == 2");
        checkEq(-2, Xxh64.le32(mrb1, 24 + 64), "i286: sorted[2].id == 0xFFFFFFFE (unsigned last)");
        checkEq(0, mrb1[24 + 64 + 5] & 0xFF, "i286: smithing width zeroed");
        int ingsOff = 24 + rc * 36;
        // Recipe 5 (ing_start=1): slot 0 (planksA) and slot 3 (planksB) and recipe -2 slot 1 share exact item_start!
        int p0Start = Xxh64.le32(mrb1, ingsOff + 1 * 8);
        int p0Len = Xxh64.le32(mrb1, ingsOff + 1 * 8 + 4);
        int p3Start = Xxh64.le32(mrb1, ingsOff + 4 * 8);
        int sm1Start = Xxh64.le32(mrb1, ingsOff + 6 * 8);
        checkEq(2, p0Len, "i286: planks dedup len 2");
        checkEq(p0Start, p3Start, "i286: planks interned within recipe");
        checkEq(p0Start, sm1Start, "i286: planks interned across recipes");
        checkEq(0, Xxh64.le32(mrb1, ingsOff + 2 * 8 + 4), "i286: shaped empty cell len 0");

        // 4. CAP_HUD gating, dedicated-server rejection, disconnect clear, republish, and shutdown clear.
        for (boolean dedicated : new boolean[] { true, false }) {
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                be, tmp.resolve(dedicated ? "i286-srv" : "i286-cli"), HostAbi.MC_26_4_1, true, false, dedicated
            );
            check(rt.init(0L), "i286: init dedicated=" + dedicated);
            check(!rt.hasClientRecipesRegion(), "i286: unallocated before publish");
            check(!rt.publishClientRecipesRegion(mrb1), "i286: rejected without CAP_HUD");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_HUD);
            rt.syncHooksMask();
            if (dedicated) {
                check(!rt.publishClientRecipesRegion(mrb1), "i286: rejected on dedicated server");
                check(!rt.hasClientRecipesRegion(), "i286: dedicated server retains nothing");
            } else {
                check(!rt.publishClientRecipesRegion(badMagic), "i286: bad magic rejected");
                check(rt.publishClientRecipesRegion(mrb1), "i286: client publishes MRB1 with CAP_HUD");
                OffHeapRegion reg = rt.clientRecipesRegionForTest();
                check(reg != null && rt.hasClientRecipesRegion(), "i286: region retained");
                checkEq(Long.toUnsignedString(reg.address()) + ":" + mrb1.length,
                    be.configs.get(HostCoreRuntime.CFG_CLIENT_RECIPES_REGION), "i286: descriptor");
                rt.onDisconnect();
                check(!rt.hasClientRecipesRegion(), "i286: cleared on disconnect");
                checkEq("", be.configs.get(HostCoreRuntime.CFG_CLIENT_RECIPES_REGION), "i286: empty cfg on disconnect");
                // Republish after reconnect, then verify shutdown clears cleanly.
                check(rt.publishClientRecipesRegion(mrb1), "i286: republish after reconnect");
                check(rt.hasClientRecipesRegion(), "i286: retained after republish");
            }
            rt.shutdown();
            check(!rt.hasClientRecipesRegion(), "i286: released on shutdown");
            if (!dedicated) {
                checkEq("", be.configs.get(HostCoreRuntime.CFG_CLIENT_RECIPES_REGION), "i286: empty cfg on shutdown");
            }
        }
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i286: ABI_SCHEMA_HASH preserved");
    }

    private static void testIssue338BlockFactsOutlineShapes() {
        float[] cubeA = new float[] { 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f };
        float[] cubeB = new float[] { -0.0f, 0.0f, -0.0f, 1.0f, 1.0f, 1.0f };
        float[] slab = new float[] { 0.0f, 0.0f, 0.0f, 1.0f, 0.5f, 1.0f };
        float[] fenceCol = new float[] { 0.375f, 0.0f, 0.375f, 0.625f, 1.5f, 0.625f };
        float[] fenceOut = new float[] { 0.375f, 0.0f, 0.375f, 0.625f, 1.0f, 0.625f };
        float[] grassOut = new float[] { 0.125f, 0.0f, 0.125f, 0.875f, 0.8125f, 0.875f };
        float[] nanOut = new float[] { 0.0f, 0.0f, Float.NaN, 1.0f, 1.0f, 1.0f };
        float[] empty = new float[0];
        List<BlockFactsCodec.StateEntry> states = Arrays.asList(
            new BlockFactsCodec.StateEntry(BlockFactsCodec.BLOCK_KNOWN, 1.5f, 0, cubeA, cubeB, "minecraft:stone", true),
            new BlockFactsCodec.StateEntry(BlockFactsCodec.BLOCK_KNOWN, 2.0f, 1, slab, slab, "minecraft:stone_slab[type=bottom]", true),
            new BlockFactsCodec.StateEntry(BlockFactsCodec.BLOCK_KNOWN, 2.0f, 2, fenceCol, fenceOut, "minecraft:oak_fence", true),
            new BlockFactsCodec.StateEntry(BlockFactsCodec.BLOCK_KNOWN | BlockFactsCodec.BLOCK_SHAPE_VARIES, 0.0f, 3, empty, grassOut, "minecraft:short_grass", true),
            new BlockFactsCodec.StateEntry(BlockFactsCodec.BLOCK_KNOWN | BlockFactsCodec.BLOCK_FLUID_WATER, 100.0f, 4, null, null, "minecraft:water", true),
            new BlockFactsCodec.StateEntry(BlockFactsCodec.BLOCK_KNOWN, 1.0f, 5, cubeA, nanOut, "minecraft:custom_nan_outline", true),
            null
        );
        byte[] mbf1 = BlockFactsCodec.encodeMbf1(6, states, Map.of(Integer.valueOf(2), Integer.valueOf(3)));
        check(mbf1 != null, "i338: MBF1 encoded");
        int sc = Xxh64.le32(mbf1, 12);
        int totalBoxes = Xxh64.le32(mbf1, 20);
        int defCount = Xxh64.le32(mbf1, 24);
        int modCount = Xxh64.le32(mbf1, 28);
        int nameBytes = Xxh64.le32(mbf1, 32);
        int indexCap = Xxh64.le32(mbf1, 36);
        checkEq(7, sc, "i338: state_count");
        checkEq(5, totalBoxes, "i338: shared pool deduplicates cube/slab and stores fenceCol/fenceOut/grassOut");
        checkEq(1, defCount, "i338: default_count for stone_slab");
        checkEq(1, modCount, "i338: mod_count");
        checkEq(BlockFactsCodec.MBF1_FLAG_HAS_OUTLINES, Xxh64.le32(mbf1, 40), "i338: MBF1_FLAG_HAS_OUTLINES");
        checkEq(0, Xxh64.le32(mbf1, 44), "i338: reserved=0");

        int factsOff = BlockFactsCodec.MBF1_HEADER_BYTES;
        int boxesOff = factsOff + sc * 16 + sc * 4;
        int spansOff = boxesOff + totalBoxes * 24;
        int defaultsOff = spansOff + sc * 8;
        int modOff = defaultsOff + defCount * 12;
        int indexOff = modOff + modCount * 8;
        int outlinesOff = indexOff + indexCap * 4;
        int namesOff = outlinesOff + sc * 8;
        checkEq(mbf1.length, namesOff + nameBytes, "i338: exact MBF1 total length with outlines");
        checkEq(0, outlinesOff & 3, "i338: outlines section 4-byte aligned");

        // stone: outline shares box 0 with collision (cubeB -0.0f normalized to cubeA).
        checkEq(0, Xxh64.le32(mbf1, factsOff + 8), "i338: stone col first_box");
        checkEq(1, Xxh64.le32(mbf1, factsOff + 12), "i338: stone col box_count");
        checkEq(0, Xxh64.le32(mbf1, outlinesOff), "i338: stone outline shares box 0");
        checkEq(1, Xxh64.le32(mbf1, outlinesOff + 4), "i338: stone outline box_count");
        // stone_slab: outline shares box 1 with collision.
        checkEq(1, Xxh64.le32(mbf1, outlinesOff + 1 * 8), "i338: slab outline first_box");
        checkEq(1, Xxh64.le32(mbf1, outlinesOff + 1 * 8 + 4), "i338: slab outline box_count");
        // oak_fence: collision box 2 (maxY=1.5), outline box 3 (maxY=1.0).
        checkEq(2, Xxh64.le32(mbf1, factsOff + 2 * 16 + 8), "i338: fence col first_box");
        checkEq(3, Xxh64.le32(mbf1, outlinesOff + 2 * 8), "i338: fence outline first_box");
        checkEq(1, Xxh64.le32(mbf1, outlinesOff + 2 * 8 + 4), "i338: fence outline box_count");
        checkEq(Float.floatToRawIntBits(1.5f), Xxh64.le32(mbf1, boxesOff + 2 * 24 + 16), "i338: fence col maxY=1.5");
        checkEq(Float.floatToRawIntBits(1.0f), Xxh64.le32(mbf1, boxesOff + 3 * 24 + 16), "i338: fence outline maxY=1.0");
        // short_grass: collision empty, outline box 4.
        checkEq(0, Xxh64.le32(mbf1, factsOff + 3 * 16 + 12), "i338: grass col empty");
        checkEq(4, Xxh64.le32(mbf1, outlinesOff + 3 * 8), "i338: grass outline first_box");
        checkEq(1, Xxh64.le32(mbf1, outlinesOff + 3 * 8 + 4), "i338: grass outline box_count");
        // water: both empty.
        checkEq(0, Xxh64.le32(mbf1, outlinesOff + 4 * 8 + 4), "i338: water outline empty");
        // NaN outline: sets BLOCK_SHAPE_VARIES, preserves valid collision box 0, drops outline.
        checkEq(BlockFactsCodec.BLOCK_KNOWN | BlockFactsCodec.BLOCK_SHAPE_VARIES,
            Xxh64.le32(mbf1, factsOff + 5 * 16), "i338: NaN outline sets BLOCK_SHAPE_VARIES");
        checkEq(0, Xxh64.le32(mbf1, factsOff + 5 * 16 + 8), "i338: NaN outline keeps col first_box");
        checkEq(1, Xxh64.le32(mbf1, factsOff + 5 * 16 + 12), "i338: NaN outline keeps col box_count");
        checkEq(0, Xxh64.le32(mbf1, outlinesOff + 5 * 8 + 4), "i338: NaN outline dropped");
        // null state: zero outline span.
        checkEq(0, Xxh64.le32(mbf1, outlinesOff + 6 * 8), "i338: null outline first_box=0");
        checkEq(0, Xxh64.le32(mbf1, outlinesOff + 6 * 8 + 4), "i338: null outline box_count=0");

        // Name pool and Xxh64 name_index remain aligned after outlines section.
        int gOff = Xxh64.le32(mbf1, spansOff + 3 * 8);
        int gLen = Xxh64.le32(mbf1, spansOff + 3 * 8 + 4);
        String gName = new String(mbf1, namesOff + gOff, gLen, java.nio.charset.StandardCharsets.UTF_8);
        checkEq("minecraft:short_grass", gName, "i338: grass name after outlines section");
        long gh = Xxh64.hash(mbf1, namesOff + gOff, gLen, 0L);
        int mask = indexCap - 1;
        int slot = (int) (gh & mask);
        boolean found = false;
        for (int probe = 0; probe < indexCap; probe++) {
            int v = Xxh64.le32(mbf1, indexOff + slot * 4);
            if (v == BlockFactsCodec.MBF1_INDEX_EMPTY) {
                break;
            }
            if (v == 3) {
                found = true;
                break;
            }
            slot = (slot + 1) & mask;
        }
        check(found, "i338: name_index locates short_grass after outlines section");
    }

    private static void testIssue228BlockFactsAndToolTableRegions(Path tmp) throws Exception {
        // 1. MBF1 encoding: box dedup (including -0.0f normalization), non-finite guards,
        // shared-prefix default entries, sorted mod_map filtering, and Xxh64 name index.
        float[] cubeA = new float[] { 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f };
        float[] cubeB = new float[] { -0.0f, 0.0f, -0.0f, 1.0f, 1.0f, 1.0f };
        float[] nanBox = new float[] { 0.0f, Float.NaN, 0.0f, 1.0f, 1.0f, 1.0f };
        List<BlockFactsCodec.StateEntry> states = Arrays.asList(
            new BlockFactsCodec.StateEntry(BlockFactsCodec.BLOCK_KNOWN | BlockFactsCodec.BLOCK_REPLACEABLE, 0.0f, 0, null, "minecraft:air", true),
            new BlockFactsCodec.StateEntry(BlockFactsCodec.BLOCK_KNOWN | BlockFactsCodec.BLOCK_NEEDS_TOOL, 1.5f, 1, cubeA, "minecraft:stone", true),
            new BlockFactsCodec.StateEntry(BlockFactsCodec.BLOCK_KNOWN, Float.POSITIVE_INFINITY, 2, cubeB, "minecraft:bedrock", true),
            new BlockFactsCodec.StateEntry(BlockFactsCodec.BLOCK_KNOWN, 2.0f, 3, nanBox, "minecraft:oak_stairs[facing=north,half=bottom]", true),
            null
        );
        Map<Integer, Integer> modMap = new LinkedHashMap<>();
        modMap.put(Integer.valueOf(7), Integer.valueOf(3));
        modMap.put(Integer.valueOf(0), Integer.valueOf(1));
        modMap.put(Integer.valueOf(-1), Integer.valueOf(1)); // rejected
        modMap.put(Integer.valueOf(9), Integer.valueOf(99)); // rejected (out of range)
        byte[] mbf1 = BlockFactsCodec.encodeMbf1(4, states, modMap);
        check(mbf1 != null && mbf1.length >= BlockFactsCodec.MBF1_HEADER_BYTES, "i228: MBF1 encoded");
        checkEq(BlockFactsCodec.MBF1_MAGIC, Xxh64.le32(mbf1, 0), "i228: MBF1 magic");
        checkEq(1, Xxh64.le32(mbf1, 4), "i228: MBF1 version");
        checkEq(mbf1.length, Xxh64.le32(mbf1, 8), "i228: MBF1 total_bytes");
        checkEq(5, Xxh64.le32(mbf1, 12), "i228: MBF1 state_count");
        checkEq(4, Xxh64.le32(mbf1, 16), "i228: MBF1 block_count");
        checkEq(1, Xxh64.le32(mbf1, 20), "i228: MBF1 deduplicates cubeA and cubeB (-0.0f)");
        checkEq(1, Xxh64.le32(mbf1, 24), "i228: MBF1 default_count for oak_stairs");
        checkEq(2, Xxh64.le32(mbf1, 28), "i228: MBF1 mod_map filters invalid entries");
        int indexCap = Xxh64.le32(mbf1, 36);
        check(indexCap >= 10 && (indexCap & (indexCap - 1)) == 0, "i228: MBF1 index_cap power of two");
        checkEq(BlockFactsCodec.MBF1_FLAG_HAS_OUTLINES, Xxh64.le32(mbf1, 40), "i228: MBF1 outline flag set");
        checkEq(0, Xxh64.le32(mbf1, 44), "i228: MBF1 reserved zero");
        // State 2 (+Inf hardness -> -1.0f, shares first_box=0).
        checkEq(Float.floatToRawIntBits(-1.0f), Xxh64.le32(mbf1, 48 + 2 * 16 + 4), "i228: +Inf hardness -> -1.0f");
        checkEq(0, Xxh64.le32(mbf1, 48 + 2 * 16 + 8), "i228: bedrock shares box 0");
        // State 3 (NaN box -> BLOCK_SHAPE_VARIES, box_count=0).
        checkEq(BlockFactsCodec.BLOCK_KNOWN | BlockFactsCodec.BLOCK_SHAPE_VARIES, Xxh64.le32(mbf1, 48 + 3 * 16), "i228: NaN box sets BLOCK_SHAPE_VARIES");
        checkEq(0, Xxh64.le32(mbf1, 48 + 3 * 16 + 12), "i228: NaN box dropped");
        // State 4 (null -> flags=0).
        checkEq(0, Xxh64.le32(mbf1, 48 + 4 * 16), "i228: null state flags=0");
        // mod_map sorted ascending (0 -> 1, 7 -> 3).
        int modOff = 48 + 5 * 16 + 5 * 4 + 1 * 24 + 5 * 8 + 1 * 12;
        checkEq(0, Xxh64.le32(mbf1, modOff), "i228: mod_map[0].defIdx");
        checkEq(1, Xxh64.le32(mbf1, modOff + 4), "i228: mod_map[0].stateId");
        checkEq(7, Xxh64.le32(mbf1, modOff + 8), "i228: mod_map[1].defIdx");
        checkEq(3, Xxh64.le32(mbf1, modOff + 12), "i228: mod_map[1].stateId");

        // 2. MTL1 encoding: unsigned sort, duplicate dedup, bitset dedup + trailing bit mask.
        long hi = 0xF000_0000_0000_0001L;
        long lo = 0x0000_0000_0000_0010L;
        long[] bitsA = new long[] { 0b10L | (1L << 60) }; // bit 60 must be masked off for blockCount=4
        long[] bitsB = new long[] { 0b10L };
        byte[] mtl1 = BlockFactsCodec.encodeMtl1(4, Arrays.asList(
            new BlockFactsCodec.ToolItemEntry(hi, 1.0f, true, List.of(
                new BlockFactsCodec.ToolRuleEntry(bitsA, true, 8.0f, true, true))),
            new BlockFactsCodec.ToolItemEntry(lo, 1.0f, false, List.of(
                new BlockFactsCodec.ToolRuleEntry(bitsB, true, 2.0f, true, false))),
            new BlockFactsCodec.ToolItemEntry(lo, 9.0f, true, List.of()), // duplicate skipped
            new BlockFactsCodec.ToolItemEntry(0L, 1.0f, true, List.of())  // zero hash skipped
        ));
        check(mtl1 != null, "i228: MTL1 encoded");
        checkEq(BlockFactsCodec.MTL1_MAGIC, Xxh64.le32(mtl1, 0), "i228: MTL1 magic");
        checkEq(2, Xxh64.le32(mtl1, 20), "i228: MTL1 item_count");
        checkEq(2, Xxh64.le32(mtl1, 24), "i228: MTL1 rule_count");
        checkEq(1, Xxh64.le32(mtl1, 28), "i228: MTL1 bitset dedup after mask");
        checkEq(lo, Xxh64.le64(mtl1, 32), "i228: MTL1 unsigned sort puts lo first");
        checkEq(hi, Xxh64.le64(mtl1, 56), "i228: MTL1 unsigned sort puts hi second");
        checkEq(0b10L, Xxh64.le64(mtl1, 32 + 2 * 24 + 2 * 12), "i228: MTL1 trailing bits masked");

        // 3. MEM1 player mining encoders.
        byte[] mb = new byte[64];
        checkEq(0, PlayerInvSync.encodePlayerMiningEntryHeader(mb, 0, 1L, Float.NaN, 1.0f, 0), "i228: NaN baseEff rejected");
        checkEq(0, PlayerInvSync.encodePlayerMiningEntryHeader(mb, 0, 1L, 0.0f, 1.0f, 43), "i228: overrideCount>42 rejected");
        checkEq(20, PlayerInvSync.encodePlayerMiningEntryHeader(mb, 0, 42L, 1.5f, 2.0f, 1), "i228: mining header 20B");
        checkEq(0, PlayerInvSync.encodePlayerMiningSlot(mb, 20, 42, 26.0f, 1.0f), "i228: slot 42 rejected");
        checkEq(12, PlayerInvSync.encodePlayerMiningSlot(mb, 20, 3, 26.0f, 1.25f), "i228: mining slot 12B");
        checkEq(42L, Xxh64.le64(mb, 0), "i228: mining eid");
        checkEq(3, mb[20] & 0xFF, "i228: mining slot idx");
        checkEq(Float.floatToRawIntBits(26.0f), Xxh64.le32(mb, 24), "i228: mining slot eff");
        checkEq(Float.floatToRawIntBits(1.25f), Xxh64.le32(mb, 28), "i228: mining slot speed");

        // 4. Publish + republish + shutdown clear on BOTH dedicated server and client runtimes.
        for (boolean dedicated : new boolean[] { true, false }) {
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(be, tmp.resolve(dedicated ? "i228-srv" : "i228-cli"), HostAbi.MC_26_4_1, dedicated, false, true);
            check(rt.init(0L), "i228: init dedicated=" + dedicated);
            check(!rt.publishBlockFactsRegion(new byte[16]), "i228: truncated MBF1 rejected");
            check(!rt.publishToolTableRegion(new byte[8]), "i228: truncated MTL1 rejected");
            check(rt.publishBlockFactsRegion(mbf1), "i228: publishBlockFactsRegion dedicated=" + dedicated);
            check(rt.publishToolTableRegion(mtl1), "i228: publishToolTableRegion dedicated=" + dedicated);
            OffHeapRegion bfReg = rt.blockFactsRegionForTest();
            OffHeapRegion ttReg = rt.toolTableRegionForTest();
            check(bfReg != null && ttReg != null, "i228: regions retained");
            checkEq(Long.toUnsignedString(bfReg.address()) + ":" + mbf1.length,
                be.configs.get(HostCoreRuntime.CFG_BLOCK_FACTS_REGION), "i228: MBF1 descriptor");
            checkEq(Long.toUnsignedString(ttReg.address()) + ":" + mtl1.length,
                be.configs.get(HostCoreRuntime.CFG_TOOL_TABLE_REGION), "i228: MTL1 descriptor");
            // Republish replaces region cleanly.
            check(rt.publishToolTableRegion(mtl1), "i228: republish MTL1");
            rt.shutdown();
            checkEq("", be.configs.get(HostCoreRuntime.CFG_BLOCK_FACTS_REGION), "i228: MBF1 cleared on shutdown");
            checkEq("", be.configs.get(HostCoreRuntime.CFG_TOOL_TABLE_REGION), "i228: MTL1 cleared on shutdown");
            check(rt.blockFactsRegionForTest() == null && rt.toolTableRegionForTest() == null, "i228: regions released");
        }
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i228: ABI_SCHEMA_HASH preserved");
    }

    private static void testIssue200Mem1PlayerVitalsAndEffectsEncoding() {
        byte[] buf = new byte[256];
        checkEq(0, PlayerInvSync.encodePlayerVitalsRecord(
            null, 0, 1L, 20f, 20f, 0f, 20, 5f, 300, 300, 0,
            0, 0, 0, 0, 0, 0L, 0, 0, 0, 0, 0, 0, 0, 255, 0L), "vitals null dst rejected");
        checkEq(0, PlayerInvSync.encodePlayerVitalsRecord(
            buf, -1, 1L, 20f, 20f, 0f, 20, 5f, 300, 300, 0,
            0, 0, 0, 0, 0, 0L, 0, 0, 0, 0, 0, 0, 0, 255, 0L), "vitals negative off rejected");
        checkEq(0, PlayerInvSync.encodePlayerVitalsRecord(
            new byte[127], 0, 1L, 20f, 20f, 0f, 20, 5f, 300, 300, 0,
            0, 0, 0, 0, 0, 0L, 0, 0, 0, 0, 0, 0, 0, 255, 0L), "vitals undersized dst rejected");

        long eid = (1L << 32) | 7L;
        long veh = (1L << 32) | 55L;
        long hitEnt = (1L << 32) | 99L;
        int flags = PlayerInvSync.PLAYER_FLAG_ON_GROUND
            | PlayerInvSync.PLAYER_FLAG_SNEAKING
            | PlayerInvSync.PLAYER_FLAG_JUMPING;
        int w = PlayerInvSync.encodePlayerVitalsRecord(
            buf, 4, eid, 14.5f, 20.0f, 2.5f, 17, 3.25f, -15, 300, 12,
            0.25, -0.5, 0.75, flags, 2, veh,
            PlayerInvSync.TARGET_BLOCK, 10.5, 64.0, -3.5, 10, 63, -4, 1, hitEnt);
        checkEq(128, w, "vitals record is 128 bytes");
        checkEq(eid, Xxh64.le64(buf, 4), "vitals entity_id");
        int p = 12;
        checkEq(Float.floatToRawIntBits(14.5f), Xxh64.le32(buf, p), "vitals health");
        checkEq(Float.floatToRawIntBits(20.0f), Xxh64.le32(buf, p + 4), "vitals max_health");
        checkEq(Float.floatToRawIntBits(2.5f), Xxh64.le32(buf, p + 8), "vitals absorption");
        checkEq(17, Xxh64.le32(buf, p + 12), "vitals food");
        checkEq(Float.floatToRawIntBits(3.25f), Xxh64.le32(buf, p + 16), "vitals saturation");
        checkEq(-15, Xxh64.le32(buf, p + 20), "vitals air signed");
        checkEq(300, Xxh64.le32(buf, p + 24), "vitals max_air");
        checkEq(12, Xxh64.le32(buf, p + 28), "vitals armor");
        checkEq(Double.doubleToRawLongBits(0.25), Xxh64.le64(buf, p + 32), "vitals vx");
        checkEq(Double.doubleToRawLongBits(-0.5), Xxh64.le64(buf, p + 40), "vitals vy");
        checkEq(Double.doubleToRawLongBits(0.75), Xxh64.le64(buf, p + 48), "vitals vz");
        checkEq(flags, Xxh64.le32(buf, p + 56), "vitals flags");
        checkEq(2, buf[p + 60] & 0xFF, "vitals game_mode");
        checkEq(PlayerInvSync.TARGET_BLOCK, buf[p + 61] & 0xFF, "vitals target_kind");
        checkEq(1, buf[p + 62] & 0xFF, "vitals target_face");
        checkEq(0, buf[p + 63] & 0xFF, "vitals pad");
        checkEq(veh, Xxh64.le64(buf, p + 64), "vitals vehicle");
        checkEq(Double.doubleToRawLongBits(10.5), Xxh64.le64(buf, p + 72), "vitals target_x");
        checkEq(Double.doubleToRawLongBits(64.0), Xxh64.le64(buf, p + 80), "vitals target_y");
        checkEq(Double.doubleToRawLongBits(-3.5), Xxh64.le64(buf, p + 88), "vitals target_z");
        checkEq(10, Xxh64.le32(buf, p + 96), "vitals target_bx");
        checkEq(63, Xxh64.le32(buf, p + 100), "vitals target_by");
        checkEq(-4, Xxh64.le32(buf, p + 104), "vitals target_bz");
        checkEq(0, Xxh64.le32(buf, p + 108), "vitals pad2");
        checkEq(hitEnt, Xxh64.le64(buf, p + 112), "vitals target_entity");

        // Clamping and normalization of out-of-range fields.
        checkEq(128, PlayerInvSync.encodePlayerVitalsRecord(
            buf, 0, eid, 1f, 20f, 0f, -5, 0f, 0, 300, -3,
            0, 0, 0, 0, 99, 0L, 7, 0, 0, 0, 0, 0, 0, 9, 0L), "vitals norm write");
        checkEq(0, Xxh64.le32(buf, 8 + 12), "negative food clamped to 0");
        checkEq(0, Xxh64.le32(buf, 8 + 28), "negative armor clamped to 0");
        checkEq(PlayerInvSync.GAME_MODE_UNKNOWN, buf[8 + 60] & 0xFF, "unknown game_mode normalized");
        checkEq(PlayerInvSync.TARGET_NONE, buf[8 + 61] & 0xFF, "unknown target_kind normalized");
        checkEq(PlayerInvSync.FACE_NONE, buf[8 + 62] & 0xFF, "unknown target_face normalized");

        // Effects entry header and record encoding.
        checkEq(0, PlayerInvSync.encodePlayerEffectsEntryHeader(buf, 0, eid, -1), "negative eff count rejected");
        checkEq(0, PlayerInvSync.encodePlayerEffectsEntryHeader(buf, 0, eid, 65), "over-cap eff count rejected");
        checkEq(0, PlayerInvSync.encodePlayerEffectsEntryHeader(new byte[11], 0, eid, 0), "undersized eff hdr rejected");
        checkEq(12, PlayerInvSync.encodePlayerEffectsEntryHeader(buf, 0, eid, 64), "max 64 eff hdr ok");
        checkEq(eid, Xxh64.le64(buf, 0), "eff hdr entity_id");
        checkEq(64, (buf[8] & 0xFF) | ((buf[9] & 0xFF) << 8), "eff hdr count");
        checkEq(0, (buf[10] & 0xFF) | ((buf[11] & 0xFF) << 8), "eff hdr pad");

        long speedHash = Xxh64.hash("minecraft:speed", 0L);
        checkEq(0, PlayerInvSync.encodePlayerEffect(new byte[15], 0, speedHash, 0, -1), "undersized eff rejected");
        checkEq(16, PlayerInvSync.encodePlayerEffect(buf, 12, speedHash, -2, -1), "eff encode ok");
        checkEq(speedHash, Xxh64.le64(buf, 12), "eff hash");
        checkEq(0, Xxh64.le32(buf, 20), "negative amplifier clamped to 0");
        checkEq(-1, Xxh64.le32(buf, 24), "infinite duration -1 preserved");
    }

    private static void testIssue193Mem1PlayerNameEncoding() {
        byte[] buf = new byte[128];
        checkEq(0, PlayerInvSync.encodePlayerName("Steve", null, 0), "null dst rejected");
        checkEq(0, PlayerInvSync.encodePlayerName("Steve", buf, -1), "negative off rejected");
        checkEq(0, PlayerInvSync.encodePlayerName("Steve", buf, buf.length), "oob off rejected");
        checkEq(0, PlayerInvSync.encodePlayerName("Steve", new byte[5], 0), "undersized dst rejected");

        checkEq(1, PlayerInvSync.encodePlayerName(null, buf, 0), "null name encodes empty");
        checkEq(0, buf[0] & 0xFF, "null name len is 0");
        checkEq(1, PlayerInvSync.encodePlayerName("", buf, 3), "empty name encodes 1 byte");
        checkEq(0, buf[3] & 0xFF, "empty name len is 0");

        int w = PlayerInvSync.encodePlayerName("Alex_42", buf, 10);
        checkEq(8, w, "ASCII name encodes 1 + 7 bytes");
        checkEq(7, buf[10] & 0xFF, "ASCII name len is 7");
        checkEq("Alex_42", new String(buf, 11, 7, StandardCharsets.UTF_8), "ASCII name round-trip");

        String exact64 = "a".repeat(64);
        checkEq(65, PlayerInvSync.encodePlayerName(exact64, buf, 0), "64-byte name fits exactly");
        checkEq(64, buf[0] & 0xFF, "64-byte name len is 64");
        checkEq(exact64, new String(buf, 1, 64, StandardCharsets.UTF_8), "64-byte name round-trip");

        // 62 ASCII bytes + 4-byte emoji (U+1F525) must clamp cleanly to 62 bytes.
        String overEmoji = "b".repeat(62) + "\uD83D\uDD25";
        checkEq(63, PlayerInvSync.encodePlayerName(overEmoji, buf, 0), "emoji at boundary clamped");
        checkEq(62, buf[0] & 0xFF, "emoji clamped len is 62");
        checkEq("b".repeat(62), new String(buf, 1, 62, StandardCharsets.UTF_8), "emoji clamped prefix intact");

        // Lone UTF-16 surrogates are stripped.
        String lone = "St\uD800eve\uDC00";
        checkEq(6, PlayerInvSync.encodePlayerName(lone, buf, 0), "lone surrogates stripped");
        checkEq("Steve", new String(buf, 1, 5, StandardCharsets.UTF_8), "sanitized name matches");
    }

    private static void testIssue155LiveSdkHostBridges(Path tmp) throws Exception {
        // 1. Host service capability masks for dedicated, remote client-only, and integrated hosts.
        checkEq(0x1879DL, HostCoreRuntime.computeHostServiceCapsMask(true, false), "dedicated server excludes client-only SVC bits");
        checkEq(0x1879DL, HostCoreRuntime.computeHostServiceCapsMask(true, true), "dedicated server ignores hasLocalServer");
        checkEq(0x1FEEFL, HostCoreRuntime.computeHostServiceCapsMask(false, false), "remote client excludes Admin and WorldWrite");
        checkEq(0x1FFFFL, HostCoreRuntime.computeHostServiceCapsMask(false, true), "integrated host advertises SVC_ALL_MASK");

        MockBackend srvBackend = new MockBackend();
        HostCoreRuntime srvRt = new HostCoreRuntime(srvBackend, tmp.resolve("i155-srv"), HostAbi.MC_26_4_1, true, false, true);
        try {
            check(srvRt.init(0L), "i155 dedicated init succeeds");
            checkEq(Long.toUnsignedString(HostCoreRuntime.SVC_DEDICATED_SERVER_MASK),
                srvBackend.configs.get(HostCoreRuntime.CFG_HOST_SVC_CAPS_MASK),
                "dedicated init publishes 0x1879D host_svc_caps_mask");
            int callsBefore = srvBackend.setConfigCalls.get();
            check(srvRt.publishHostServiceCapsMask(HostCoreRuntime.SVC_DEDICATED_SERVER_MASK), "repeat publish returns true");
            checkEq(callsBefore, srvBackend.setConfigCalls.get(), "repeat publish skips redundant setConfig");
            check(!srvRt.publishHostServiceCapsMask(1L << 20), "out-of-range SVC bit rejected");
            check(srvRt.publishHostServiceCapsMask(HostCoreRuntime.SVC_CLIENT_REMOTE_MASK), "mask transition accepted");
            checkEq(Long.toUnsignedString(HostCoreRuntime.SVC_CLIENT_REMOTE_MASK),
                srvBackend.configs.get(HostCoreRuntime.CFG_HOST_SVC_CAPS_MASK),
                "updated mask forwarded to backend");

            // 2. Emitted redstone table clamping, clearing, and MRS1 sideband ring roundtrip.
            checkEq(0, srvRt.getEmittedRedstone(0, 1, 64, 2), "emitted redstone defaults to 0");
            checkEq(0, srvRt.setEmittedRedstone(0, 1, 64, 2, 22), "first set returns prev 0");
            checkEq(15, srvRt.getEmittedRedstone(0, 1, 64, 2), "emitted redstone clamps to 15");
            checkEq(0, srvRt.getEmittedRedstone(-1, 1, 64, 2), "emitted redstone is dimension-scoped");
            checkEq(15, srvRt.setEmittedRedstone(0, 1, 64, 2, 0), "clearing returns prev 15");
            checkEq(0, srvRt.getEmittedRedstone(0, 1, 64, 2), "cleared redstone reads 0");
            // Pillar E PR 2: sided weak/strong redstone, comparator, modItemPorts, keepPerSlot, PIO1.
            check(McntDefs.BLK_HAS_COMPARATOR == (1 << 12) && (McntDefs.BLK_HAS_COMPARATOR & McntDefs.BLK_ATTACK_INTERACT) == 0,
                "BLK_HAS_COMPARATOR bit 12 disjoint");
            byte[] wk = new byte[] { 15, 15, 15, 15, 15, 15 };
            byte[] st = new byte[] { 0, 12, 0, 0, 0, 0 };
            long pk = HostCallCodec.packRedstoneSided(wk, 0, st, 0);
            checkEq(0L, srvRt.setEmittedRedstoneSided(0, 2, 64, 3, pk), "sided first set prev 0");
            checkEq(15, srvRt.getEmittedRedstoneWeak(0, 2, 64, 3, 0), "sided weak DOWN=15");
            checkEq(0, srvRt.getEmittedRedstoneStrong(0, 2, 64, 3, 0), "sided strong DOWN=0");
            checkEq(12, srvRt.getEmittedRedstoneStrong(0, 2, 64, 3, 1), "sided strong UP=12");
            checkEq(15, srvRt.getEmittedRedstone(0, 2, 64, 3), "sided max=15");
            check(!srvRt.hasModItemPort(0, 2, 64, 3), "modItemPort initially absent");
            srvRt.markModItemPort(0, 2, 64, 3, 1, 1);
            srvRt.markModItemPort(0, 2, 64, 3, PortMirrorContainer.FACE_NONE, 1);
            check(srvRt.hasModItemPort(0, 2, 64, 3), "modItemPort present after add");
            srvRt.markModItemPort(0, 2, 64, 3, 1, 0);
            check(srvRt.hasModItemPort(0, 2, 64, 3), "modItemPort stays while FACE_NONE remains");
            srvRt.markModItemPort(0, 2, 64, 3, PortMirrorContainer.FACE_NONE, 0);
            check(!srvRt.hasModItemPort(0, 2, 64, 3), "modItemPort removed when mask empty");
            srvRt.markModItemPort(0, 2, 64, 3, 0, 1);
            srvRt.clearEmittedRedstone();
            checkEq(0, srvRt.getEmittedRedstone(0, 2, 64, 3), "clearEmittedRedstone clears sided");
            check(!srvRt.hasModItemPort(0, 2, 64, 3), "clearEmittedRedstone clears modItemPorts");
            int[] kCounts = new int[] { 3, 2, 1 };
            ContainerTransfer.ExternalSlotView kView = new ContainerTransfer.ExternalSlotView() {
                @Override public boolean isEmpty(int sl) { return kCounts[sl] <= 0; }
                @Override public boolean matchesTemplate(int sl) { return true; }
                @Override public int count(int sl) { return kCounts[sl]; }
                @Override public int maxStack(int sl) { return 64; }
                @Override public boolean canInsert(int sl) { return true; }
                @Override public boolean canExtract(int sl) { return true; }
                @Override public void grow(int sl, int a) { kCounts[sl] += a; }
                @Override public void setTemplate(int sl, int a) { kCounts[sl] = a; }
                @Override public int remove(int sl, int a) { int t = Math.min(kCounts[sl], a); kCounts[sl] -= t; return t; }
                @Override public void markChanged() {}
            };
            checkEq(-3L, ContainerTransfer.applyDelta(kView, new int[] { 0, 1, 2 }, -10L, 1, true), "keepPerSlot sim leaves 1/slot");
            checkEq(3, kCounts[0], "keepPerSlot sim did not mutate");
            checkEq(-3L, ContainerTransfer.applyDelta(kView, new int[] { 0, 1, 2 }, -10L, 1, false), "keepPerSlot commit leaves 1/slot");
            check(kCounts[0] == 1 && kCounts[1] == 1 && kCounts[2] == 1, "keepPerSlot left exactly 1 in each slot");
            checkEq(5, HostCoreRuntime.EXT_HOOK_ID_PORT_IO, "EXT_HOOK_ID_PORT_IO == 5");
            // Pillar E PR 3: EXT_HOOK_IDs, BLK_* 13..17, CRF1/BEV1, mining overrides, sign BlockBaseAssets.
            checkEq(6, HostCoreRuntime.EXT_HOOK_ID_CRAFT_EVAL, "EXT_HOOK_ID_CRAFT_EVAL == 6");
            checkEq(7, HostCoreRuntime.EXT_HOOK_ID_BLOCK_EVENT, "EXT_HOOK_ID_BLOCK_EVENT == 7");
            check(McntDefs.BLK_FACE_CLICKED_OUTWARD == (1 << 13)
                && McntDefs.BLK_NO_SUFFOCATE == (1 << 14)
                && McntDefs.BLK_NO_REDSTONE_CONDUCT == (1 << 15)
                && McntDefs.BLK_ALWAYS_WATERLOGGED == (1 << 16)
                && McntDefs.BLK_DISPENSER_TARGET == (1 << 17), "PR 3 BLK_* bits 13..17");
            check(McntDefs.BLOCK_BASE_MAX == 18
                && McntDefs.blockBaseUsesOf(McntDefs.BLOCK_BASE_FLOWER_POT)
                && McntDefs.blockBaseRefsBlock(McntDefs.BLOCK_BASE_FLOWER_POT)
                && !McntDefs.blockBaseUsesOf(McntDefs.BLOCK_BASE_SKULL)
                && McntDefs.blockBaseUsesOf(McntDefs.BLOCK_BASE_WALL_SKULL)
                && McntDefs.blockBaseRefsBlock(McntDefs.BLOCK_BASE_WALL_SKULL)
                && McntDefs.blockBaseUsesOf(McntDefs.BLOCK_BASE_STANDING_SIGN)
                && !McntDefs.blockBaseRefsBlock(McntDefs.BLOCK_BASE_STANDING_SIGN)
                && McntDefs.blockBaseRefsBlock(McntDefs.BLOCK_BASE_WALL_SIGN)
                && McntDefs.blockBaseRefsBlock(McntDefs.BLOCK_BASE_WALL_HANGING_SIGN)
                && McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_STANDING_SIGN, 0x80, 0)
                && !McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_STANDING_SIGN, 0x90, 0)
                && !McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_WALL_SIGN, 0x80, 0),
                "MBLB sign helpers");
            {
                OffHeapRegion crf = new HeapRegion(0x1000L, HostCallCodec.CRAFT_EVAL_MAILBOX_BYTES);
                HostCallCodec.writeCraftEvalRequest(crf, 0xCAFE1234L, 2, 1, new HostCallCodec.CraftStack[] {
                    new HostCallCodec.CraftStack(11L, 1, 0),
                    new HostCallCodec.CraftStack(22L, 1, 5),
                });
                check(!HostCallCodec.readCraftEvalResult(crf, 2).matched(), "CRF1 default NO_MATCH");
                crf.putByte(10L, (byte) HostCallCodec.CRAFT_STATUS_MATCHED);
                crf.putByte(11L, (byte) 1);
                crf.putLongLE(HostCallCodec.CRAFT_OUT_RESULT_OFF, 33L);
                crf.putIntLE(HostCallCodec.CRAFT_OUT_RESULT_OFF + 8L, 3);
                crf.putIntLE(HostCallCodec.CRAFT_OUT_RESULT_OFF + 12L, 7);
                crf.putLongLE(HostCallCodec.CRAFT_OUT_REM_OFF + 16L, 22L);
                crf.putIntLE(HostCallCodec.CRAFT_OUT_REM_OFF + 24L, 1);
                crf.putIntLE(HostCallCodec.CRAFT_OUT_REM_OFF + 28L, 5);
                HostCallCodec.CraftEvalResult cr = HostCallCodec.readCraftEvalResult(crf, 2);
                check(cr.matched() && cr.hasRemainders() && cr.result().itemHash() == 33L && cr.result().count() == 3
                    && cr.remainders()[0].isEmpty() && cr.remainders()[1].itemHash() == 22L, "CRF1 round-trip");
            }
            {
                OffHeapRegion bev = new HeapRegion(0x2000L, HostCallCodec.BLOCK_EVENT_MAILBOX_BYTES);
                HostCallCodec.writeBlockEventRequest(bev, HostCallCodec.BEV_DISPENSE, 2, 4, 0, 0,
                    0, 1, 64, 2, 1, 64, 3, 5, 99, 0x99L, 0L, 0x77L, 1, 0);
                check(!HostCallCodec.readBlockEventReply(bev).cancelled(), "BEV1 default PASS");
                bev.putIntLE(104L, HostCallCodec.BEV_REPLY_CANCEL | HostCallCodec.BEV_REPLY_SILENT);
                bev.putIntLE(108L, 2);
                bev.putIntLE(112L, 1);
                bev.putIntLE(116L, 1);
                HostCallCodec.BlockEventReply br = HostCallCodec.readBlockEventReply(bev);
                check(br.cancelled() && br.silent() && br.damage() == 2 && br.shrink() == 1, "BEV1 round-trip");
            }
            McntDefs.BlockDef signBd = new McntDefs.BlockDef(
                0, "mymod:canvas_sign", Xxh64.hash("mymod:canvas_sign"), 1.0f, 1.0f, 0, 0, 0,
                McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_STANDING_SIGN, 0, "mymod:canvas", 0x80));
            checkEq(0, signBd.base().defaultTextColorId(), "sign defaultTextColorId white=0");
            java.util.Map<String, String> sa = BlockBaseAssets.synthesizeClientAssets(
                signBd, java.util.Set.of("textures/block/canvas_sign.png", "textures/item/canvas_sign.png"));
            check(sa.containsKey("blockstates/canvas_sign.json")
                && sa.containsKey("models/block/canvas_sign_rot_0.json")
                && sa.containsKey("models/block/canvas_sign_rot_3.json")
                && sa.containsKey("items/canvas_sign.json"), "sign client assets synthesized");
            java.util.Map<String, String> stags = BlockBaseAssets.synthesizeDefaultTags(
                java.util.List.of(signBd), java.util.Set.of("mymod:canvas_sign"));
            check(stags.containsKey("tags/block/standing_signs.json")
                && stags.containsKey("tags/item/signs.json"), "sign default tags synthesized");
            srvRt.setBlockMiningOverride(0xBEEFL, new HostCoreRuntime.BlockMiningOverride(-1.0f, 2, 1, true, true));
            check(srvRt.getBlockMiningOverride(0xBEEFL).hardness() == -1.0f, "block mining override set");
            srvRt.setPosMiningOverride(0, 3, 64, 4, new HostCoreRuntime.PosMiningOverride(0.0f, 2, true));
            check(srvRt.getPosMiningOverride(0, 3, 64, 4).speedMult() == 0.0f, "pos mining override set");
            srvRt.setPosMiningOverride(0, 3, 64, 4, null);
            check(srvRt.getPosMiningOverride(0, 3, 64, 4) == null, "pos mining override cleared");
            srvRt.setBlockMiningOverride(0xBEEFL, null);
            check(srvRt.getBlockMiningOverride(0xBEEFL) == null, "block mining override cleared");

            OffHeapRegion mirrorReg = srvRt.redstoneMirrorRing();
            OffHeapRegion actionReg = srvRt.redstoneActionRing();
            check(mirrorReg != null && actionReg != null, "redstone sideband rings allocated");
            check(srvBackend.configs.get(HostCoreRuntime.CFG_REDSTONE_MIRROR_RING) != null, "redstone mirror ring cfg published");
            check(srvBackend.configs.get(HostCoreRuntime.CFG_REDSTONE_ACTION_RING) != null, "redstone action ring cfg published");

            // 2b. Audio/Mic MAU1/MAM1 sideband rings, codec, headless guard, and WAV fixture parser (#192).
            check(!AudioBridgeCodec.canUseRealAudioDevice(true, false), "headless blocks real audio device");
            check(!AudioBridgeCodec.canUseRealAudioDevice(false, true), "dedicated server blocks real audio device");
            check(!AudioBridgeCodec.canUseRealAudioDevice(true, true), "headless dedicated blocks real audio device");
            check(AudioBridgeCodec.canUseRealAudioDevice(false, false), "interactive client allows real audio device");
            checkEq(0, Float.compare(2.0f, AudioBridgeCodec.effectiveGain(10.0f, 0.5f)), "effectiveGain clamps and scales by MASTER*VOICE");
            checkEq(0, Float.compare(0.0f, AudioBridgeCodec.effectiveGain(Float.NaN, 1.0f)), "effectiveGain rejects NaN");

            OffHeapRegion amReg = srvRt.audioMirrorRing();
            OffHeapRegion acReg = srvRt.audioCmdRing();
            check(amReg != null && acReg != null, "audio sideband rings allocated");
            check(srvBackend.configs.get(HostCoreRuntime.CFG_AUDIO_MIRROR_RING) != null, "audio mirror ring cfg published");
            check(srvBackend.configs.get(HostCoreRuntime.CFG_AUDIO_CMD_RING) != null, "audio cmd ring cfg published");

            byte[] mbuf = new byte[AudioBridgeCodec.MAM1_MAX_RECORD_BYTES];
            int plen = AudioBridgeCodec.encodeStreamProgress(mbuf, 7, 4800L);
            checkEq(20, plen, "MAM1_OP_STREAM_PROGRESS len");
            check(srvRt.publishAudioMirrorRecord(mbuf, 0, plen), "publish MAM1 stream progress");
            int dlen = AudioBridgeCodec.encodeMicDevices(mbuf, java.util.List.of("Mic A", "Mic B"));
            check(dlen > 12 && srvRt.publishAudioMirrorRecord(mbuf, 0, dlen), "publish MAM1 mic devices");
            short[] samplePcm = new short[] { 100, -200, Short.MAX_VALUE, Short.MIN_VALUE };
            int pcmLen = AudioBridgeCodec.encodeMicPcm(mbuf, samplePcm, 0, samplePcm.length);
            checkEq(20, pcmLen, "MAM1_OP_MIC_PCM len");
            check(srvRt.publishAudioMirrorRecord(mbuf, 0, pcmLen), "publish MAM1 mic pcm");
            DualSpscRing amView = DualSpscRing.attach(amReg);
            byte[] amOut = new byte[128];
            checkEq(20, amView.tryPop(amOut), "pop MAM1 progress");
            checkEq(AudioBridgeCodec.MAM1_MAGIC, AudioBridgeCodec.getLe32(amOut, 0), "MAM1 magic");
            checkEq(7, AudioBridgeCodec.getLe32(amOut, 8), "MAM1 progress streamId");
            checkEq(4800L, AudioBridgeCodec.getLe64(amOut, 12), "MAM1 progress playedTotal");
            checkEq(dlen, amView.tryPop(amOut), "pop MAM1 devices");
            checkEq(2, AudioBridgeCodec.getLe32(amOut, 8), "MAM1 device count");
            checkEq(20, amView.tryPop(amOut), "pop MAM1 pcm");

            DualSpscRing acView = DualSpscRing.attach(acReg);
            byte[] wcmd = new byte[20];
            AudioBridgeCodec.putLe32(wcmd, 0, AudioBridgeCodec.MAU1_MAGIC);
            AudioBridgeCodec.putLe32(wcmd, 4, AudioBridgeCodec.MAU1_OP_STREAM_WRITE);
            AudioBridgeCodec.putLe32(wcmd, 8, 9);
            AudioBridgeCodec.putLe32(wcmd, 12, 2);
            wcmd[16] = (byte) 0x00; wcmd[17] = (byte) 0x80; // -32768
            wcmd[18] = (byte) 0xFF; wcmd[19] = (byte) 0x7F; // 32767
            check(acView.tryPush(wcmd, 0, wcmd.length), "push MAU1 write");
            byte[] acOut = new byte[AudioBridgeCodec.MAU1_MAX_RECORD_BYTES];
            int gotCmd = srvRt.pollAudioCommand(acOut);
            checkEq(20, gotCmd, "poll MAU1 write");
            AudioBridgeCodec.Command dec = AudioBridgeCodec.decodeCommand(acOut, gotCmd);
            check(dec != null && dec.op() == AudioBridgeCodec.MAU1_OP_STREAM_WRITE && dec.streamId() == 9, "decode MAU1 write");
            check(dec.pcm().length == 2 && dec.pcm()[0] == Short.MIN_VALUE && dec.pcm()[1] == Short.MAX_VALUE, "decode MAU1 PCM16");

            byte[] badPlace = new byte[44];
            AudioBridgeCodec.putLe32(badPlace, 0, AudioBridgeCodec.MAU1_MAGIC);
            AudioBridgeCodec.putLe32(badPlace, 4, AudioBridgeCodec.MAU1_OP_STREAM_PLACE);
            AudioBridgeCodec.putLe32(badPlace, 8, 9);
            AudioBridgeCodec.putLe64(badPlace, 12, Double.doubleToRawLongBits(Double.NaN));
            check(AudioBridgeCodec.decodeCommand(badPlace, 44) == null, "MAU1 place rejects NaN");

            byte[] spread = new byte[20];
            AudioBridgeCodec.putLe32(spread, 0, AudioBridgeCodec.MAU1_MAGIC);
            AudioBridgeCodec.putLe32(spread, 4, AudioBridgeCodec.MAU1_OP_STREAM_SPREAD);
            AudioBridgeCodec.putLe32(spread, 8, 9);
            AudioBridgeCodec.putLe32(spread, 12, Float.floatToRawIntBits(500.0f));
            AudioBridgeCodec.Command wide = AudioBridgeCodec.decodeCommand(spread, 16);
            check(wide != null && wide.streamId() == 9 && wide.spread() == AudioBridgeCodec.MAX_SPREAD, "MAU1 spread clamps high");
            AudioBridgeCodec.putLe32(spread, 12, Float.floatToRawIntBits(-10.0f));
            AudioBridgeCodec.Command negSpread = AudioBridgeCodec.decodeCommand(spread, 16);
            check(negSpread != null && Float.floatToRawIntBits(negSpread.spread()) == 0, "MAU1 spread clamps negative to +0.0");
            AudioBridgeCodec.putLe32(spread, 12, Float.floatToRawIntBits(-0.0f));
            AudioBridgeCodec.Command negZero = AudioBridgeCodec.decodeCommand(spread, 16);
            check(negZero != null && Float.floatToRawIntBits(negZero.spread()) == 0, "MAU1 spread normalizes -0.0 to +0.0");
            check(AudioBridgeCodec.decodeCommand(spread, 12) == null, "MAU1 spread rejects a short record");
            check(AudioBridgeCodec.decodeCommand(spread, 20) == null, "MAU1 spread rejects a long record");
            AudioBridgeCodec.putLe32(spread, 8, 0);
            check(AudioBridgeCodec.decodeCommand(spread, 16) == null, "MAU1 spread rejects streamId 0");
            AudioBridgeCodec.putLe32(spread, 8, 9);
            AudioBridgeCodec.putLe32(spread, 12, Float.floatToRawIntBits(Float.NaN));
            check(AudioBridgeCodec.decodeCommand(spread, 16) == null, "MAU1 spread rejects NaN");
            AudioBridgeCodec.putLe32(spread, 12, Float.floatToRawIntBits(Float.POSITIVE_INFINITY));
            check(AudioBridgeCodec.decodeCommand(spread, 16) == null, "MAU1 spread rejects +Inf");
            AudioBridgeCodec.putLe32(spread, 12, Float.floatToRawIntBits(Float.NEGATIVE_INFINITY));
            check(AudioBridgeCodec.decodeCommand(spread, 16) == null, "MAU1 spread rejects -Inf");
            check(AudioBridgeCodec.spreadRadius(0.0f, 5.0) == 0.0f, "no spread is a point");
            check(AudioBridgeCodec.spreadRadius(-10.0f, 5.0) == 0.0f, "negative spread is a point");
            check(AudioBridgeCodec.spreadRadius(Float.NaN, 5.0) == 0.0f, "NaN spread is a point");
            check(AudioBridgeCodec.spreadRadius(Float.POSITIVE_INFINITY, 5.0) == 0.0f, "+Inf spread is a point");
            check(AudioBridgeCodec.spreadRadius(Float.NEGATIVE_INFINITY, 5.0) == 0.0f, "-Inf spread is a point");
            check(AudioBridgeCodec.spreadRadius(120.0f, 0.0) == 0.0f, "zero distance is zero radius");
            check(AudioBridgeCodec.spreadRadius(120.0f, -5.0) == 0.0f, "negative distance is zero radius");
            check(AudioBridgeCodec.spreadRadius(120.0f, Double.NaN) == 0.0f, "NaN distance is zero radius");
            check(AudioBridgeCodec.spreadRadius(120.0f, Double.POSITIVE_INFINITY) == 0.0f, "Inf distance is zero radius");
            check(AudioBridgeCodec.spreadRadius(120.0f, 1.0e100) == Float.MAX_VALUE, "huge finite distance clamps to Float.MAX_VALUE");
            check(Math.abs(AudioBridgeCodec.spreadRadius(60.0f, 5.0) - 2.5f) < 1.0e-4f, "60 degrees is half the distance");
            check(Math.abs(AudioBridgeCodec.spreadRadius(180.0f, 5.0) - 5.0f) < 1.0e-4f, "180 degrees is the whole distance");
            check(Math.abs(AudioBridgeCodec.spreadRadius(500.0f, 5.0) - 5.0f) < 1.0e-4f, "over-180 degrees clamps to whole distance");

            // MAU1_OP_STREAM_CATEGORY (16 B) roundtrip and bounds (#759).
            byte[] catRec = new byte[20];
            AudioBridgeCodec.putLe32(catRec, 0, AudioBridgeCodec.MAU1_MAGIC);
            AudioBridgeCodec.putLe32(catRec, 4, AudioBridgeCodec.MAU1_OP_STREAM_CATEGORY);
            AudioBridgeCodec.putLe32(catRec, 8, 9);
            for (int c = 0; c < AudioBridgeCodec.AUDIO_CAT_COUNT; c++) {
                check(AudioBridgeCodec.isValidCategory(c), "category valid " + c);
                AudioBridgeCodec.putLe32(catRec, 12, c);
                AudioBridgeCodec.Command cc = AudioBridgeCodec.decodeCommand(catRec, 16);
                check(cc != null && cc.op() == AudioBridgeCodec.MAU1_OP_STREAM_CATEGORY
                    && cc.streamId() == 9 && cc.category() == c, "MAU1 category " + c);
            }
            check(AudioBridgeCodec.AUDIO_CAT_VOICE == 0 && AudioBridgeCodec.AUDIO_CAT_UI == 9
                && AudioBridgeCodec.AUDIO_CAT_COUNT == 10, "AUDIO_CAT bounds");
            check(!AudioBridgeCodec.isValidCategory(-1) && !AudioBridgeCodec.isValidCategory(10)
                && !AudioBridgeCodec.isValidCategory(255), "invalid categories rejected");
            check(AudioBridgeCodec.decodeCommand(catRec, 12) == null, "MAU1 category rejects short record");
            check(AudioBridgeCodec.decodeCommand(catRec, 20) == null, "MAU1 category rejects long record");
            AudioBridgeCodec.putLe32(catRec, 12, AudioBridgeCodec.AUDIO_CAT_COUNT);
            check(AudioBridgeCodec.decodeCommand(catRec, 16) == null, "MAU1 category rejects 10");
            AudioBridgeCodec.putLe32(catRec, 12, 255);
            check(AudioBridgeCodec.decodeCommand(catRec, 16) == null, "MAU1 category rejects 255");
            AudioBridgeCodec.putLe32(catRec, 12, 0x100);
            check(AudioBridgeCodec.decodeCommand(catRec, 16) == null, "MAU1 category rejects non-zero high bytes");
            AudioBridgeCodec.putLe32(catRec, 12, -1);
            check(AudioBridgeCodec.decodeCommand(catRec, 16) == null, "MAU1 category rejects negative");
            AudioBridgeCodec.putLe32(catRec, 8, 0);
            AudioBridgeCodec.putLe32(catRec, 12, AudioBridgeCodec.AUDIO_CAT_AMBIENT);
            check(AudioBridgeCodec.decodeCommand(catRec, 16) == null, "MAU1 category rejects streamId 0");
            check(dec.category() == AudioBridgeCodec.AUDIO_CAT_VOICE, "non-category MAU1 defaults to VOICE");

            // Minimal 48 kHz mono PCM16 WAV fixture roundtrip (no audio device touched).
            Path wavPath = tmp.resolve("mic-fixture.wav");
            ByteBuffer wav = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN);
            wav.putInt(0x4646_4952).putInt(40).putInt(0x4556_4157);
            wav.putInt(0x2074_6D66).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(48_000).putInt(96_000).putShort((short) 2).putShort((short) 16);
            wav.putInt(0x6174_6164).putInt(4).putShort((short) -1234).putShort((short) 5678);
            Files.write(wavPath, wav.array());
            short[] loadedWav = AudioBridgeCodec.readWavMono16At48k(wavPath);
            check(loadedWav.length == 2 && loadedWav[0] == -1234 && loadedWav[1] == 5678, "WAV fixture decoded");
            check(srvRt.publishRedstoneSignal(-1, 10, 64, -5, 19), "publishRedstoneSignal pushes MRS1 record");
            DualSpscRing mirrorView = DualSpscRing.attach(mirrorReg);
            byte[] popped = new byte[HostCoreRuntime.REDSTONE_REC_BYTES];
            checkEq(HostCoreRuntime.REDSTONE_REC_BYTES, mirrorView.tryPop(popped), "MRS1 mirror record length is 20");
            ByteBuffer bb = ByteBuffer.wrap(popped).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(-1, bb.getInt(0), "MRS1 dim");
            checkEq(10, bb.getInt(4), "MRS1 x");
            checkEq(64, bb.getInt(8), "MRS1 y");
            checkEq(-5, bb.getInt(12), "MRS1 z");
            checkEq(HostCoreRuntime.REDSTONE_OP_MIRROR, popped[16], "MRS1 op mirror");
            checkEq(15, popped[17] & 0xFF, "MRS1 power clamped to 15");

            DualSpscRing actionView = DualSpscRing.attach(actionReg);
            byte[] act = new byte[HostCoreRuntime.REDSTONE_REC_BYTES];
            HostCoreRuntime.encodeRedstoneRecord(act, 0, 1, -3, 70, 9, HostCoreRuntime.REDSTONE_OP_SET, 11);
            check(actionView.tryPush(act, 0, act.length), "push MRS1 SET action");
            byte[] actOut = new byte[HostCoreRuntime.REDSTONE_REC_BYTES];
            checkEq(HostCoreRuntime.REDSTONE_REC_BYTES, srvRt.pollRedstoneAction(actOut), "pollRedstoneAction returns 20");
            check(Arrays.equals(act, actOut), "MRS1 SET action roundtrips byte-for-byte");

            // 2b. MRS1 COMPARATOR_SET opcode, clamping, defId tracking, and chunk eviction.
            checkEq(3, HostCoreRuntime.REDSTONE_OP_COMPARATOR_SET, "REDSTONE_OP_COMPARATOR_SET == 3");
            check(!srvRt.hasEmittedComparator(), "comparator empty initially");
            checkEq(0, srvRt.setEmittedComparator(0, -1, 64, -1, 42, 7), "comparator set prev 0");
            checkEq(15, srvRt.getEmittedComparator(0, -1, 64, -1), "comparator clamped to 15");
            checkEq(7, srvRt.getEmittedComparatorDefId(0, -1, 64, -1), "comparator defId tracked");
            checkEq(0, srvRt.setEmittedComparator(0, -16, 64, -16, 5, 7), "comparator same neg chunk");
            checkEq(0, srvRt.setEmittedComparator(0, 16, 64, 0, 9, 8), "comparator other chunk");
            checkEq(2, srvRt.evictEmittedComparatorChunk(0, -1, -1), "comparator evicts neg chunk (-1,-1)");
            checkEq(0, srvRt.getEmittedComparator(0, -1, 64, -1), "comparator evicted (-1,64,-1)");
            checkEq(9, srvRt.getEmittedComparator(0, 16, 64, 0), "comparator other chunk kept");
            checkEq(9, srvRt.setEmittedComparator(0, 16, 64, 0, 0), "comparator clear returns prev");
            check(!srvRt.hasEmittedComparator(), "comparator empty after clear");
            checkEq(0, srvRt.setEmittedComparator(0, 1, 64, 1, -5), "comparator negative clamped to 0");
            check(!srvRt.hasEmittedComparator(), "comparator still empty after negative");
            srvRt.setEmittedComparator(0, 1, 64, 1, 6);
            srvRt.clearEmittedComparator();
            check(!srvRt.hasEmittedComparator(), "clearEmittedComparator resets state");

            // 3. Multi-kind MTAG v1 encoding and publishVanillaTagsMtag.
            Map<Long, long[]> blockTags = Collections.singletonMap(Long.valueOf(0x20L), new long[] { 0x200L, 0x100L, 0x200L });
            Map<Long, long[]> itemTags = Collections.singletonMap(Long.valueOf(0x10L), new long[] { 0xF000_0000_0000_0001L, 0x05L });
            Map<Long, long[]> fluidTags = Collections.singletonMap(Long.valueOf(0x30L), new long[] { 0x300L });
            byte[] mtag = HostCoreRuntime.encodeMtagV1(blockTags, itemTags, fluidTags, null, null);
            ByteBuffer mb = ByteBuffer.wrap(mtag).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(0x4741544D, mb.getInt(0), "MTAG magic");
            checkEq(1, mb.getInt(4), "MTAG version");
            checkEq(3, mb.getInt(8), "MTAG total tag count");
            checkEq(5, mb.getInt(12), "MTAG deduplicated member count");
            checkEq(0, mb.getInt(16), "MTAG kind_offs[0] Block start");
            checkEq(1, mb.getInt(20), "MTAG kind_offs[1] Item start");
            checkEq(2, mb.getInt(24), "MTAG kind_offs[2] Fluid start");
            checkEq(3, mb.getInt(28), "MTAG kind_offs[3] EntityType start");
            checkEq(3, mb.getInt(36), "MTAG kind_offs[5] end");
            // Unsigned sort in Item members: 0x05 before 0xF000_0000_0000_0001L.
            int memBase = 48 + 3 * 16;
            checkEq(0x05L, mb.getLong(memBase + 2 * 8), "MTAG item member[0] unsigned sorted");
            checkEq(0xF000_0000_0000_0001L, mb.getLong(memBase + 3 * 8), "MTAG item member[1] unsigned sorted");
            check(srvRt.publishVanillaTagsMtag(mtag), "publishVanillaTagsMtag succeeds");
            String hex = srvBackend.configs.get(HostCoreRuntime.CFG_VANILLA_TAGS_MTAG_HEX);
            check(hex != null && hex.length() == mtag.length * 2, "published MTAG hex length matches");
            check(!srvRt.publishVanillaTagsMtag(new byte[8]), "truncated MTAG rejected");
            srvRt.clearVanillaTagsMtag();
            checkEq("", srvBackend.configs.get(HostCoreRuntime.CFG_VANILLA_TAGS_MTAG_HEX), "vanilla tags emptied");
            long structRegH = Xxh64.hash("minecraft:worldgen/structure");
            long enchRegH = Xxh64.hash("minecraft:enchantment");
            long villageH = Xxh64.hash("minecraft:village");
            long villageCkey = HostCoreRuntime.mtagCustomTagKey(structRegH, villageH);
            long enchTagH = Xxh64.hash("minecraft:in_enchanting_table");
            byte[] customNamedMtag = HostCoreRuntime.encodeMtagV1Named(
                null, null, null, null, null,
                Map.of(Long.valueOf(villageCkey), "minecraft:village"),
                Map.of(
                    Long.valueOf(structRegH), Map.of(Long.valueOf(villageH), new long[] {
                        Xxh64.hash("minecraft:village_plains"), Xxh64.hash("minecraft:village_desert")
                    }),
                    Long.valueOf(enchRegH), Map.of(Long.valueOf(enchTagH), new long[] {
                        Xxh64.hash("minecraft:mending")
                    })
                )
            );
            check(HostCoreRuntime.isValidMtagV1(customNamedMtag), "named custom structure+enchantment MTAG valid");
            checkEq((1 << 2) | HostCoreRuntime.MTAG_FLAG_NAMES, HostCallCodec.getLe32(customNamedMtag, 40),
                "MTAG_FLAG_CUSTOM | MTAG_FLAG_NAMES set");
            check(srvRt.publishVanillaTagsMtag(customNamedMtag), "publishVanillaTagsMtag accepts custom named MTAG");

            // 4. Recipes are those of one world: stopping the local server empties the setting.
            byte[] mrc2 = new byte[72];
            check(srvRt.publishVanillaRecipesMrc2(mrc2), "publishVanillaRecipesMrc2 succeeds");
            checkEq(2 * mrc2.length, srvBackend.configs.get(HostCoreRuntime.CFG_VANILLA_RECIPES_MRC2_HEX).length(),
                "published MRC2 hex length matches");
            srvRt.clearVanillaRecipesMrc2();
            checkEq("", srvBackend.configs.get(HostCoreRuntime.CFG_VANILLA_RECIPES_MRC2_HEX), "recipes emptied");
        } finally {
            srvRt.shutdown();
        }
        checkEq(0L, srvRt.redstoneMirrorRingAddress(), "redstone mirror ring cleared on shutdown");
        checkEq(0L, srvRt.redstoneActionRingAddress(), "redstone action ring cleared on shutdown");
    }

    private static void pushRawPacketArena(
        OffHeapRegion arena, long halfOff, long chanHash, int senderOrTarget, byte[] body
    ) {
        long dataBytes = HostAbi.PACKET_RING_DATA_BYTES;
        long w = arena.loadLongAcquire(halfOff + HostAbi.RING_WRITE_OFF);
        long dataBase = halfOff + HostAbi.RING_DATA_OFF;
        long pos = Long.remainderUnsigned(w, dataBytes);
        byte[] hdr = new byte[(int) HostAbi.PACKET_HEADER_BYTES];
        ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(0, chanHash)
            .putInt(8, senderOrTarget)
            .putInt(12, body.length);
        for (int i = 0; i < hdr.length; i++) {
            arena.putByte(dataBase + ((pos + i) % dataBytes), hdr[i]);
        }
        long pPos = pos + hdr.length;
        for (int i = 0; i < body.length; i++) {
            arena.putByte(dataBase + ((pPos + i) % dataBytes), body[i]);
        }
        long step = HostAbi.PACKET_HEADER_BYTES + ((body.length + 7L) & ~7L);
        arena.storeLongRelease(halfOff + HostAbi.RING_WRITE_OFF, w + step);
    }

    private static byte[] encodeTrackingPayload(int dim, int cx, int cz) {
        byte[] out = new byte[HostCoreRuntime.NET_SEND_TRACKING_BYTES];
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, dim)
            .putInt(4, cx)
            .putInt(8, cz);
        return out;
    }

    private static boolean hasDiag(HostCoreRuntime rt, String code, HostDiagRing.Severity sev) {
        for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
            if (code.equals(e.code()) && e.severity() == sev) {
                return true;
            }
        }
        return false;
    }

    private static void testIssue153CmdNetSendRoutingAndRoundTrip(Path tmp) throws Exception {
        final class SentS2c {
            final boolean tracking;
            final long playerId;
            final int dim;
            final int cx;
            final int cz;
            final String channel;
            final byte[] data;
            SentS2c(boolean tracking, long playerId, int dim, int cx, int cz, String channel, byte[] data) {
                this.tracking = tracking;
                this.playerId = playerId;
                this.dim = dim;
                this.cx = cx;
                this.cz = cz;
                this.channel = channel;
                this.data = data;
            }
        }
        final class SentC2s {
            final String channel;
            final byte[] data;
            SentC2s(String channel, byte[] data) {
                this.channel = channel;
                this.data = data;
            }
        }

        byte[] empty = new byte[0];
        byte[] bell0 = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_NET_SEND, 0, empty, 0, 0);

        // 1. Dedicated server S2C + remote client C2S routing and full round-trip framing.
        MockBackend srvB = new MockBackend();
        srvB.hooksMask = HostAbi.HOOK_NET_C2S;
        MockBackend cliB = new MockBackend();
        cliB.hooksMask = HostAbi.HOOK_NET_S2C;
        HostCoreRuntime srv = new HostCoreRuntime(srvB, tmp.resolve("i153-srv"), HostAbi.MC_26_4_1, true, false, true);
        HostCoreRuntime cli = new HostCoreRuntime(cliB, tmp.resolve("i153-cli"), HostAbi.MC_26_4_1, true, false, false);
        try {
            srv.init(0L);
            cli.init(0L);

            // 1a. No sender installed -> ERROR diagnostic and false return (never silently dropped).
            check(!srv.handleServerNetSendCommand(0, empty, 0, 0), "i153: server CMD_NET_SEND without sender returns false");
            check(hasDiag(srv, "NET_S2C_NO_SENDER", HostDiagRing.Severity.ERROR), "i153: NET_S2C_NO_SENDER logged as ERROR");
            check(!cli.handleClientNetSendCommand(0, empty, 0, 0), "i153: client CMD_NET_SEND without sender returns false");
            check(hasDiag(cli, "NET_C2S_NO_SENDER", HostDiagRing.Severity.ERROR), "i153: NET_C2S_NO_SENDER logged as ERROR");

            // 1b. Default sender install/clear does not clobber explicit sender.
            List<SentS2c> s2cSent = new ArrayList<>();
            HostCoreRuntime.NetS2cSender s2cDefault = new HostCoreRuntime.NetS2cSender() {
                @Override
                public boolean sendS2c(long playerEntityId, String channel, byte[] payload, int off, int len) {
                    s2cSent.add(new SentS2c(false, playerEntityId, 0, 0, 0, channel,
                        Arrays.copyOfRange(payload, off, off + len)));
                    return true;
                }
                @Override
                public boolean sendS2cTracking(int dim, int cx, int cz, String channel, byte[] payload, int off, int len) {
                    s2cSent.add(new SentS2c(true, 0L, dim, cx, cz, channel,
                        Arrays.copyOfRange(payload, off, off + len)));
                    return true;
                }
            };
            HostCoreRuntime.NetS2cSender s2cOther = (p, ch, b, o, l) -> true;
            srv.setNetS2cSender(s2cOther);
            srv.installDefaultNetS2cSender(s2cDefault);
            check(srv.netS2cSender() == s2cOther, "i153: installDefaultNetS2cSender preserves explicit sender");
            srv.clearDefaultNetS2cSender(s2cDefault);
            check(srv.netS2cSender() == s2cOther, "i153: clearDefaultNetS2cSender preserves explicit sender");
            srv.setNetS2cSender(null);
            srv.installDefaultNetS2cSender(s2cDefault);
            check(srv.netS2cSender() == s2cDefault, "i153: installDefaultNetS2cSender installs when unset");

            List<SentC2s> c2sSent = new ArrayList<>();
            HostCoreRuntime.NetC2sSender c2sDefault = (channel, payload, off, len) -> {
                c2sSent.add(new SentC2s(channel, Arrays.copyOfRange(payload, off, off + len)));
                return true;
            };
            cli.installDefaultNetC2sSender(c2sDefault);
            check(cli.netC2sSender() == c2sDefault, "i153: installDefaultNetC2sSender installs when unset");

            // 1c. Interleaved S2C: player(7), tracking(-1,12,-34), tracking(1,-5,99), all(0), broadcast(-1), direct channel.
            long chA = Xxh64.hash("demo:alpha");
            long chB = Xxh64.hash("demo:beta");
            long chCt = Xxh64.hash(ContainerTransfer.CHANNEL);
            OffHeapRegion srvArena = srv.packetArena();
            pushRawPacketArena(srvArena, HostAbi.PACKET_S2C_OFF, chA, 7, "p7".getBytes(StandardCharsets.UTF_8));
            pushRawPacketArena(srvArena, HostAbi.PACKET_S2C_OFF, chB, HostCoreRuntime.NET_TARGET_TRACKING, "t1".getBytes(StandardCharsets.UTF_8));
            pushRawPacketArena(srvArena, HostAbi.PACKET_S2C_OFF, chB, HostCoreRuntime.NET_TARGET_TRACKING, "t2".getBytes(StandardCharsets.UTF_8));
            pushRawPacketArena(srvArena, HostAbi.PACKET_S2C_OFF, chA, 0, "all0".getBytes(StandardCharsets.UTF_8));
            pushRawPacketArena(srvArena, HostAbi.PACKET_S2C_OFF, chA, HostCoreRuntime.NET_TARGET_BROADCAST, "allF".getBytes(StandardCharsets.UTF_8));
            pushRawPacketArena(srvArena, HostAbi.PACKET_S2C_OFF, chCt, 9, "ct".getBytes(StandardCharsets.UTF_8));

            byte[] trk1 = encodeTrackingPayload(-1, 12, -34);
            byte[] trk2 = encodeTrackingPayload(1, -5, 99);
            byte[] bellT1 = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_NET_SEND, HostCoreRuntime.NET_SEND_FLAG_TRACKING, trk1, 0, trk1.length);
            byte[] bellT2 = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_NET_SEND, HostCoreRuntime.NET_SEND_FLAG_TRACKING, trk2, 0, trk2.length);
            check(srv.rings().serverCmd.tryPush(bell0, 0, bell0.length), "i153: push bell0");
            check(srv.rings().serverCmd.tryPush(bellT1, 0, bellT1.length), "i153: push bellT1");
            check(srv.rings().serverCmd.tryPush(bellT2, 0, bellT2.length), "i153: push bellT2");
            check(srv.rings().serverCmd.tryPush(bell0, 0, bell0.length), "i153: push bell0 (all0)");
            check(srv.rings().serverCmd.tryPush(bell0, 0, bell0.length), "i153: push bell0 (allF)");
            check(srv.rings().serverCmd.tryPush(bell0, 0, bell0.length), "i153: push bell0 (ct)");
            srv.drainServerCommands();

            checkEq(6, s2cSent.size(), "i153: all 6 S2C packets dispatched");
            check(!s2cSent.get(0).tracking && s2cSent.get(0).playerId == 7L
                && HostCoreRuntime.CHANNEL_MARROW_RAW.equals(s2cSent.get(0).channel), "i153: pkt0 player 7 marrow:raw");
            check(s2cSent.get(1).tracking && s2cSent.get(1).dim == -1 && s2cSent.get(1).cx == 12 && s2cSent.get(1).cz == -34,
                "i153: pkt1 tracking (-1, 12, -34)");
            check(s2cSent.get(2).tracking && s2cSent.get(2).dim == 1 && s2cSent.get(2).cx == -5 && s2cSent.get(2).cz == 99,
                "i153: pkt2 tracking (1, -5, 99)");
            check(!s2cSent.get(3).tracking && s2cSent.get(3).playerId == 0L, "i153: pkt3 broadcast 0");
            check(!s2cSent.get(4).tracking && s2cSent.get(4).playerId == 0L, "i153: pkt4 broadcast NET_TARGET_BROADCAST -> 0");
            check(!s2cSent.get(5).tracking && s2cSent.get(5).playerId == 9L
                && ContainerTransfer.CHANNEL.equals(s2cSent.get(5).channel)
                && Arrays.equals("ct".getBytes(StandardCharsets.UTF_8), s2cSent.get(5).data),
                "i153: pkt5 direct ContainerTransfer channel");

            // Round-trip S2C frames into client via decodeAndEnqueueRemotePayload (Mc264Adapter.onClientCustomPayload path).
            for (SentS2c s : s2cSent) {
                check(cli.decodeAndEnqueueRemotePayload(true, 0L, s.channel, s.data), "i153: client decode S2C " + s.channel);
            }
            cli.onClientTick(null, HostAbi.MC_26_4_1);
            checkEq(1, countHook(cliB, HostAbi.HOOK_NET_S2C), "i153: decoded S2C triggers HOOK_NET_S2C");

            long[] meta = new long[3];
            String[] expBodies = { "p7", "t1", "t2", "all0", "allF", "ct" };
            long[] expChans = { chA, chB, chB, chA, chA, chCt };
            long[] expPeers = { 7L, 0L, 0L, 0L, 0L, 0L };
            for (int i = 0; i < expBodies.length; i++) {
                byte[] got = cli.popAnyPacketArena(true, meta);
                check(got != null && Arrays.equals(expBodies[i].getBytes(StandardCharsets.UTF_8), got),
                    "i153: client decoded body #" + i);
                checkEq(expChans[i], meta[2], "i153: client decoded chanHash #" + i);
                checkEq(expPeers[i], meta[0], "i153: client decoded peer #" + i);
            }
            check(cli.popAnyPacketArena(true, meta) == null, "i153: client S2C ring drained");

            // 1d. C2S round-trip with authoritative sender override and 32,767 B wire limit.
            OffHeapRegion cliArena = cli.packetArena();
            pushRawPacketArena(cliArena, HostAbi.PACKET_C2S_OFF, chA, 999, "hello-srv".getBytes(StandardCharsets.UTF_8));
            check(cli.rings().clientCmd.tryPush(bell0, 0, bell0.length), "i153: push client bell0");
            cli.drainClientCommands();
            checkEq(1, c2sSent.size(), "i153: 1 C2S packet sent");
            check(HostCoreRuntime.CHANNEL_MARROW_RAW.equals(c2sSent.get(0).channel), "i153: C2S uses marrow:raw");
            check(srv.decodeAndEnqueueRemotePayload(false, 42L, c2sSent.get(0).channel, c2sSent.get(0).data),
                "i153: server decodes C2S marrow:raw");
            byte[] srvGot = srv.popAnyPacketArena(false, meta);
            check(Arrays.equals("hello-srv".getBytes(StandardCharsets.UTF_8), srvGot), "i153: server decoded C2S body");
            checkEq(chA, meta[2], "i153: server decoded C2S chanHash");
            checkEq(42L, meta[0], "i153: server overwrites spoofed sender 999 with 42");

            // Exact C2S max wire boundary: 32,751 B body + 16 B header = 32,767 B (accepted); 32,752 B body (rejected).
            c2sSent.clear();
            byte[] maxBody = new byte[HostCoreRuntime.MAX_C2S_PAYLOAD_BYTES - (int) HostAbi.PACKET_HEADER_BYTES];
            Arrays.fill(maxBody, (byte) 0x5A);
            pushRawPacketArena(cliArena, HostAbi.PACKET_C2S_OFF, chA, 1, maxBody);
            check(cli.handleClientNetSendCommand(0, empty, 0, 0), "i153: exact 32,767 B C2S wire accepted");
            checkEq(1, c2sSent.size(), "i153: exact max C2S sent");
            checkEq(HostCoreRuntime.MAX_C2S_PAYLOAD_BYTES, c2sSent.get(0).data.length, "i153: exact max C2S wire len");

            c2sSent.clear();
            byte[] overBody = new byte[maxBody.length + 1];
            pushRawPacketArena(cliArena, HostAbi.PACKET_C2S_OFF, chA, 1, overBody);
            check(!cli.handleClientNetSendCommand(0, empty, 0, 0), "i153: 32,768 B C2S wire rejected");
            checkEq(0, c2sSent.size(), "i153: oversized C2S not passed to sender");
            check(hasDiag(cli, "NET_C2S_TOO_LARGE", HostDiagRing.Severity.ERROR), "i153: NET_C2S_TOO_LARGE ERROR");

            // 1e. Malformed CMD_NET_SEND and sender failure diagnostics.
            check(!srv.handleServerNetSendCommand(0x4, empty, 0, 0), "i153: unknown S2C flags rejected");
            check(hasDiag(srv, "NET_S2C_BAD_FLAGS", HostDiagRing.Severity.ERROR), "i153: NET_S2C_BAD_FLAGS ERROR");
            check(!srv.handleServerNetSendCommand(HostCoreRuntime.NET_SEND_FLAG_TRACKING, new byte[8], 0, 8),
                "i153: short tracking payload rejected");
            check(hasDiag(srv, "NET_S2C_BAD_TRACKING", HostDiagRing.Severity.ERROR), "i153: NET_S2C_BAD_TRACKING ERROR");
            check(!srv.handleServerNetSendCommand(HostCoreRuntime.NET_SEND_FLAG_TRACKING, trk1, 0, trk1.length),
                "i153: tracking CMD_NET_SEND without queued packet rejected");
            check(hasDiag(srv, "NET_S2C_TRACKING_MISSING", HostDiagRing.Severity.ERROR), "i153: NET_S2C_TRACKING_MISSING ERROR");
            check(!cli.handleClientNetSendCommand(1, empty, 0, 0), "i153: client non-zero flags rejected");
            check(hasDiag(cli, "NET_C2S_BAD_CMD", HostDiagRing.Severity.ERROR), "i153: NET_C2S_BAD_CMD ERROR");

            srv.setNetS2cSender((p, ch, b, o, l) -> false);
            pushRawPacketArena(srvArena, HostAbi.PACKET_S2C_OFF, chA, 7, "fail".getBytes(StandardCharsets.UTF_8));
            check(!srv.handleServerNetSendCommand(0, empty, 0, 0), "i153: sender returning false returns false");
            check(hasDiag(srv, "NET_S2C_SEND_FAIL", HostDiagRing.Severity.ERROR), "i153: NET_S2C_SEND_FAIL ERROR");

            srv.setNetS2cSender((p, ch, b, o, l) -> { throw new IllegalStateException("boom"); });
            pushRawPacketArena(srvArena, HostAbi.PACKET_S2C_OFF, chA, 7, "boom".getBytes(StandardCharsets.UTF_8));
            check(!srv.handleServerNetSendCommand(0, empty, 0, 0), "i153: throwing sender returns false");
            check(hasDiag(srv, "NET_S2C_SENDER_FAIL", HostDiagRing.Severity.ERROR), "i153: NET_S2C_SENDER_FAIL ERROR");

            cli.clearDefaultNetC2sSender(c2sDefault);
            check(cli.netC2sSender() == null, "i153: clearDefaultNetC2sSender clears default");
        } finally {
            srv.shutdown();
            cli.shutdown();
        }

        // 2. Singleplayer (isLocalOnly == true): no wire send, no double delivery.
        MockBackend spB = new MockBackend();
        spB.hooksMask = HostAbi.HOOK_NET_S2C;
        HostCoreRuntime sp = new HostCoreRuntime(spB, tmp.resolve("i153-sp"), HostAbi.MC_26_4_1, true, false, false);
        try {
            sp.init(0L);
            AtomicInteger wireS2c = new AtomicInteger();
            AtomicInteger wireC2s = new AtomicInteger();
            sp.installDefaultNetS2cSender(new HostCoreRuntime.NetS2cSender() {
                @Override
                public boolean sendS2c(long p, String ch, byte[] b, int o, int l) { wireS2c.incrementAndGet(); return true; }
                @Override
                public boolean isLocalOnly() { return true; }
                @Override
                public boolean sharesLocalPacketArena() { return true; }
            });
            sp.installDefaultNetC2sSender(new HostCoreRuntime.NetC2sSender() {
                @Override
                public boolean sendC2s(String ch, byte[] b, int o, int l) { wireC2s.incrementAndGet(); return true; }
                @Override
                public boolean isLocalOnly() { return true; }
            });
            long ch = Xxh64.hash("demo:sp");
            pushRawPacketArena(sp.packetArena(), HostAbi.PACKET_S2C_OFF, ch, 1, "sp-s2c".getBytes(StandardCharsets.UTF_8));
            check(sp.handleServerNetSendCommand(0, empty, 0, 0), "i153: sp S2C local-only ok");
            checkEq(0, wireS2c.get(), "i153: sp S2C skips wire");
            check(Arrays.equals("sp-s2c".getBytes(StandardCharsets.UTF_8), sp.popNetS2c("demo:sp")), "i153: sp S2C delivered once");
            check(sp.popNetS2c("demo:sp") == null, "i153: sp S2C not duplicated");

            check(sp.sendNetS2c(1L, "demo:sp", "api".getBytes(StandardCharsets.UTF_8)), "i153: sp sendNetS2c local-only ok");
            checkEq(0, wireS2c.get(), "i153: sp sendNetS2c skips wire");
            check(Arrays.equals("api".getBytes(StandardCharsets.UTF_8), sp.popNetS2c("demo:sp")), "i153: sp sendNetS2c delivered once");

            pushRawPacketArena(sp.packetArena(), HostAbi.PACKET_C2S_OFF, ch, 1, "sp-c2s".getBytes(StandardCharsets.UTF_8));
            check(sp.handleClientNetSendCommand(0, empty, 0, 0), "i153: sp C2S local-only ok");
            checkEq(0, wireC2s.get(), "i153: sp C2S skips wire");
            long[] meta = new long[3];
            check(Arrays.equals("sp-c2s".getBytes(StandardCharsets.UTF_8), sp.popAnyPacketArena(false, meta)), "i153: sp C2S delivered once");
            check(sp.popAnyPacketArena(false, meta) == null, "i153: sp C2S not duplicated");

            // 3. Integrated server opened to LAN (sharesLocalPacketArena == true, isLocalOnly == false):
            // forwards each record once without advancing RING_READ_OFF so local client still reads it once.
            List<SentS2c> lanSent = new ArrayList<>();
            sp.setNetS2cSender(new HostCoreRuntime.NetS2cSender() {
                @Override
                public boolean sendS2c(long p, String c, byte[] b, int o, int l) {
                    lanSent.add(new SentS2c(false, p, 0, 0, 0, c, Arrays.copyOfRange(b, o, o + l)));
                    return true;
                }
                @Override
                public boolean sendS2cTracking(int d, int x, int z, String c, byte[] b, int o, int l) {
                    lanSent.add(new SentS2c(true, 0L, d, x, z, c, Arrays.copyOfRange(b, o, o + l)));
                    return true;
                }
                @Override
                public boolean sharesLocalPacketArena() { return true; }
            });
            long rBefore = sp.packetArena().loadLongAcquire(HostAbi.PACKET_S2C_OFF + HostAbi.RING_READ_OFF);
            pushRawPacketArena(sp.packetArena(), HostAbi.PACKET_S2C_OFF, ch, 0, "lan1".getBytes(StandardCharsets.UTF_8));
            pushRawPacketArena(sp.packetArena(), HostAbi.PACKET_S2C_OFF, ch, HostCoreRuntime.NET_TARGET_TRACKING, "lan2".getBytes(StandardCharsets.UTF_8));
            byte[] lanTrk = encodeTrackingPayload(0, 4, -8);
            check(sp.handleServerNetSendCommand(0, empty, 0, 0), "i153: lan forward non-tracking");
            check(sp.handleServerNetSendCommand(HostCoreRuntime.NET_SEND_FLAG_TRACKING, lanTrk, 0, lanTrk.length), "i153: lan forward tracking");
            check(sp.handleServerNetSendCommand(0, empty, 0, 0), "i153: lan repeat doorbell no-op");
            checkEq(2, lanSent.size(), "i153: lan forwarded each packet exactly once");
            check(!lanSent.get(0).tracking && lanSent.get(1).tracking && lanSent.get(1).cx == 4 && lanSent.get(1).cz == -8,
                "i153: lan tracking coords preserved");
            long rAfter = sp.packetArena().loadLongAcquire(HostAbi.PACKET_S2C_OFF + HostAbi.RING_READ_OFF);
            checkEq(rBefore, rAfter, "i153: lan scan does not advance SPSC RING_READ_OFF");
            check(Arrays.equals("lan1".getBytes(StandardCharsets.UTF_8), sp.popNetS2c("demo:sp")), "i153: lan local reads lan1");
            check(Arrays.equals("lan2".getBytes(StandardCharsets.UTF_8), sp.popNetS2c("demo:sp")), "i153: lan local reads lan2");
            check(sp.popNetS2c("demo:sp") == null, "i153: lan local ring empty");

            long limitOff = HostAbi.PACKET_S2C_OFF + HostAbi.RING_LIMIT_OFF;
            long wOff = HostAbi.PACKET_S2C_OFF + HostAbi.RING_WRITE_OFF;
            long sentTo = sp.packetArena().loadLongAcquire(wOff);
            checkEq(sentTo | 1L, sp.packetArena().loadLongAcquire(limitOff), "lan client may read what was forwarded");
            pushRawPacketArena(sp.packetArena(), HostAbi.PACKET_S2C_OFF, ch, 9, "lan3".getBytes(StandardCharsets.UTF_8));
            checkEq(sentTo | 1L, sp.packetArena().loadLongAcquire(limitOff), "lan client may not read ahead of the forwarder");
            check(sp.handleServerNetSendCommand(0, empty, 0, 0), "lan forward to one guest");
            checkEq(sp.packetArena().loadLongAcquire(wOff) | 1L, sp.packetArena().loadLongAcquire(limitOff), "limit follows the forwarder");
            sp.onServerStop();
            checkEq(0L, sp.packetArena().loadLongAcquire(limitOff), "closing the world lifts the limit");
            sp.packetArena().storeLongRelease(limitOff, 1L);
            check(sp.pushNetS2c("demo:sp", new byte[] {1}, 0, 1), "a packet from a remote server");
            checkEq(0L, sp.packetArena().loadLongAcquire(limitOff), "a remote client has no limit");

            // Real inbound remote S2C path (decodeAndEnqueueRemotePayload -> pushRemotePacketLocked)
            // clears a stale RING_LIMIT_OFF, while inbound C2S leaves a LAN host's limit intact.
            byte[] rawFrame = ByteBuffer.allocate(16 + 2).order(ByteOrder.LITTLE_ENDIAN)
                .putLong(ch).putInt(0).putInt(2).put((byte) 'r').put((byte) 'm').array();
            long curW = sp.packetArena().loadLongAcquire(wOff);
            sp.packetArena().storeLongRelease(limitOff, curW | 1L);
            check(sp.decodeAndEnqueueRemotePayload(false, 9L, HostCoreRuntime.CHANNEL_MARROW_RAW, rawFrame),
                "i222: inbound guest C2S accepted");
            checkEq(curW | 1L, sp.packetArena().loadLongAcquire(limitOff),
                "i222: inbound C2S preserves LAN S2C read limit");
            check(sp.decodeAndEnqueueRemotePayload(true, 0L, HostCoreRuntime.CHANNEL_MARROW_RAW, rawFrame),
                "i222: inbound remote S2C accepted");
            checkEq(0L, sp.packetArena().loadLongAcquire(limitOff),
                "i222: inbound remote S2C clears RING_LIMIT_OFF");
        } finally {
            sp.shutdown();
        }

        // 4. Open-to-LAN transition race, peek arming at offset 0, misaligned w guard,
        //    send_tracking local-owner skip (including wrap boundary), pollPendingNetS2cNotify,
        //    and sendNetS2c alignment with RING_LIMIT_OFF.
        MockBackend lanB = new MockBackend();
        lanB.hooksMask = HostAbi.HOOK_PLAYER_JOIN | HostAbi.HOOK_SERVER_TICK | HostAbi.HOOK_NET_S2C;
        HostCoreRuntime lan = new HostCoreRuntime(lanB, tmp.resolve("i222-lan"), HostAbi.MC_26_4_1, true, false, false);
        try {
            lan.init(0L);
            AtomicBoolean localOnly = new AtomicBoolean(true);
            AtomicBoolean ownerTracking = new AtomicBoolean(true);
            List<SentS2c> sent = new ArrayList<>();
            lan.installDefaultNetS2cSender(new HostCoreRuntime.NetS2cSender() {
                @Override
                public boolean sendS2c(long p, String c, byte[] b, int o, int l) {
                    sent.add(new SentS2c(false, p, 0, 0, 0, c, Arrays.copyOfRange(b, o, o + l)));
                    return true;
                }
                @Override
                public boolean sendS2cTracking(int d, int x, int z, String c, byte[] b, int o, int l) {
                    sent.add(new SentS2c(true, 0L, d, x, z, c, Arrays.copyOfRange(b, o, o + l)));
                    return true;
                }
                @Override
                public boolean isLocalOnly() { return localOnly.get(); }
                @Override
                public boolean sharesLocalPacketArena() { return true; }
                @Override
                public boolean isLocalOwnerTracking(int d, int x, int z) { return ownerTracking.get(); }
            });
            OffHeapRegion arena = lan.packetArena();
            long rOff = HostAbi.PACKET_S2C_OFF + HostAbi.RING_READ_OFF;
            long wOff = HostAbi.PACKET_S2C_OFF + HostAbi.RING_WRITE_OFF;
            long limitOff = HostAbi.PACKET_S2C_OFF + HostAbi.RING_LIMIT_OFF;
            long ch = Xxh64.hash("demo:lan");

            // 4a. While local-only, s2cForwardedWriteOff tracks w so unread pre-LAN packets are not forwarded.
            pushRawPacketArena(arena, HostAbi.PACKET_S2C_OFF, ch, 0, "pre".getBytes(StandardCharsets.UTF_8));
            check(lan.handleServerNetSendCommand(0, empty, 0, 0), "i222: pre-LAN local-only ok");
            checkEq(0L, arena.loadLongAcquire(limitOff), "i222: local-only keeps limit 0");
            long preW = arena.loadLongAcquire(wOff);
            check(lan.pollPendingNetS2cNotify(), "i222: pre-LAN notify fires");

            // 4b. Flip isLocalOnly -> false and dispatch HOOK_PLAYER_JOIN without drainServerCommands():
            //     RING_LIMIT_OFF must already be armed to preW | 1L before the hook runs and pushes join sync.
            localOnly.set(false);
            long[] seenLimit = new long[] { -1L };
            lanB.onDispatch = () -> {
                seenLimit[0] = arena.loadLongAcquire(limitOff);
                pushRawPacketArena(arena, HostAbi.PACKET_S2C_OFF, ch, 9, "join".getBytes(StandardCharsets.UTF_8));
            };
            lan.dispatchIfActive(HostAbi.HOOK_PLAYER_JOIN);
            lanB.onDispatch = null;
            checkEq(preW | 1L, seenLimit[0], "i222: HOOK_PLAYER_JOIN sees RING_LIMIT_OFF armed at preW");
            checkEq(preW | 1L, arena.loadLongAcquire(limitOff), "i222: join packet stays behind limit");

            // A subsequent server hook must not bump RING_LIMIT_OFF past the unforwarded join packet,
            // and pollPendingNetS2cNotify must not wake the client for unforwarded bytes.
            lan.onServerTick();
            checkEq(preW | 1L, arena.loadLongAcquire(limitOff), "i222: onServerTick keeps unforwarded join behind limit");
            check(!lan.pollPendingNetS2cNotify(), "i222: unforwarded packet does not trigger S2C notify");

            // Forward only the join packet (not the unread pre-LAN packet), then notify wakes the client.
            check(lan.handleServerNetSendCommand(0, empty, 0, 0), "i222: forward join packet");
            checkEq(1, sent.size(), "i222: pre-LAN packet not re-forwarded");
            checkEq(9L, sent.get(0).playerId, "i222: forwarded join packet target");
            long afterJoinW = arena.loadLongAcquire(wOff);
            checkEq(afterJoinW | 1L, arena.loadLongAcquire(limitOff), "i222: limit advances past join");
            check(lan.pollPendingNetS2cNotify(), "i222: forwarded packet triggers S2C notify");
            check(Arrays.equals("pre".getBytes(StandardCharsets.UTF_8), lan.popNetS2c("demo:lan")), "i222: pop pre");
            check(Arrays.equals("join".getBytes(StandardCharsets.UTF_8), lan.popNetS2c("demo:lan")), "i222: pop join");
            check(!lan.pollPendingNetS2cNotify(), "i222: empty ring does not notify");

            // 4c. sendNetS2c on LAN advances RING_LIMIT_OFF when caught up (no double send),
            //     and refuses to jump past an unforwarded packet ahead of it.
            sent.clear();
            check(lan.sendNetS2c(0L, "demo:lan", "api1".getBytes(StandardCharsets.UTF_8)), "i222: lan sendNetS2c ok");
            checkEq(1, sent.size(), "i222: lan sendNetS2c sent once on wire");
            long afterApi1W = arena.loadLongAcquire(wOff);
            checkEq(afterApi1W | 1L, arena.loadLongAcquire(limitOff), "i222: lan sendNetS2c advances limit when caught up");
            check(lan.handleServerNetSendCommand(0, empty, 0, 0), "i222: doorbell after sendNetS2c");
            checkEq(1, sent.size(), "i222: lan sendNetS2c not double-forwarded");
            check(Arrays.equals("api1".getBytes(StandardCharsets.UTF_8), lan.popNetS2c("demo:lan")), "i222: pop api1");

            pushRawPacketArena(arena, HostAbi.PACKET_S2C_OFF, ch, 9, "queued".getBytes(StandardCharsets.UTF_8));
            check(lan.sendNetS2c(0L, "demo:lan", "api2".getBytes(StandardCharsets.UTF_8)), "i222: lan sendNetS2c behind queued");
            checkEq(afterApi1W | 1L, arena.loadLongAcquire(limitOff),
                "i222: lan sendNetS2c does not skip unforwarded queued packet");
            check(lan.handleServerNetSendCommand(0, empty, 0, 0), "i222: drain queued + api2");
            check(lan.popNetS2c("demo:lan") != null && lan.popNetS2c("demo:lan") != null, "i222: drain local");

            // 4d. send_tracking marks untracked records NET_TARGET_SKIP_LOCAL before advancing limit,
            //     including when the 16-byte header wraps at PACKET_RING_DATA_BYTES - 8.
            sent.clear();
            byte[] trk = encodeTrackingPayload(0, 10, 20);
            ownerTracking.set(true);
            pushRawPacketArena(arena, HostAbi.PACKET_S2C_OFF, ch, HostCoreRuntime.NET_TARGET_TRACKING,
                "near".getBytes(StandardCharsets.UTF_8));
            check(lan.handleServerNetSendCommand(HostCoreRuntime.NET_SEND_FLAG_TRACKING, trk, 0, trk.length),
                "i222: forward tracked chunk");
            long[] meta = new long[3];
            check(Arrays.equals("near".getBytes(StandardCharsets.UTF_8), lan.popAnyPacketArena(true, meta)),
                "i222: pop tracked");
            checkEq(HostCoreRuntime.NET_TARGET_TRACKING, (int) meta[0], "i222: tracked keeps NET_TARGET_TRACKING");

            ownerTracking.set(false);
            long wrapPos = HostAbi.PACKET_RING_DATA_BYTES - 8L;
            arena.storeLongRelease(rOff, wrapPos);
            arena.storeLongRelease(wOff, wrapPos);
            arena.storeLongRelease(limitOff, wrapPos | 1L);
            pushRawPacketArena(arena, HostAbi.PACKET_S2C_OFF, ch, HostCoreRuntime.NET_TARGET_TRACKING,
                "far".getBytes(StandardCharsets.UTF_8));
            check(lan.handleServerNetSendCommand(HostCoreRuntime.NET_SEND_FLAG_TRACKING, trk, 0, trk.length),
                "i222: forward untracked wrapped chunk");
            checkEq(2, sent.size(), "i222: untracked chunk still forwarded to remote guests");
            checkEq(arena.loadLongAcquire(wOff) | 1L, arena.loadLongAcquire(limitOff),
                "i222: limit advances past wrapped untracked chunk");
            check(Arrays.equals("far".getBytes(StandardCharsets.UTF_8), lan.popAnyPacketArena(true, meta)),
                "i222: pop wrapped untracked");
            checkEq(HostCoreRuntime.NET_TARGET_SKIP_LOCAL, (int) meta[0],
                "i222: wrapped untracked marked NET_TARGET_SKIP_LOCAL");

            // 4e. Corrupt odd/misaligned w must not be masked by w | 1L.
            long goodLimit = arena.loadLongAcquire(limitOff);
            arena.storeLongRelease(wOff, arena.loadLongAcquire(rOff) + 9L);
            check(lan.handleServerNetSendCommand(0, empty, 0, 0), "i222: misaligned w handled safely");
            checkEq(goodLimit, arena.loadLongAcquire(limitOff), "i222: misaligned w does not overwrite limit");
            arena.storeLongRelease(limitOff, 0L);
            lan.syncS2cReadLimitForServer();
            checkEq(0L, arena.loadLongAcquire(limitOff), "i222: sync ignores misaligned w");
        } finally {
            lan.shutdown();
        }

        // 4f. peekOutboundS2cMeta arms RING_LIMIT_OFF even when s2cForwardedWriteOff == r == 0.
        MockBackend zeroB = new MockBackend();
        HostCoreRuntime zero = new HostCoreRuntime(zeroB, tmp.resolve("i222-zero"), HostAbi.MC_26_4_1, true, false, false);
        try {
            zero.init(0L);
            zero.setNetS2cSender(new HostCoreRuntime.NetS2cSender() {
                @Override
                public boolean sendS2c(long p, String c, byte[] b, int o, int l) { return true; }
                @Override
                public boolean sharesLocalPacketArena() { return true; }
            });
            OffHeapRegion arena = zero.packetArena();
            long limitOff = HostAbi.PACKET_S2C_OFF + HostAbi.RING_LIMIT_OFF;
            long ch = Xxh64.hash("demo:zero");
            pushRawPacketArena(arena, HostAbi.PACKET_S2C_OFF, ch, HostCoreRuntime.NET_TARGET_TRACKING,
                "t0".getBytes(StandardCharsets.UTF_8));
            checkEq(0L, arena.loadLongAcquire(limitOff), "i222: starts unarmed at 0");
            // Non-tracking doorbell peeks the tracking record at offset 0 and breaks before reading it.
            check(zero.handleServerNetSendCommand(0, empty, 0, 0), "i222: peek tracking at offset 0");
            checkEq(1L, arena.loadLongAcquire(limitOff), "i222: peek arms RING_LIMIT_OFF to 0 | 1");
            check(!zero.pollPendingNetS2cNotify(), "i222: stalled tracking record does not notify client");
        } finally {
            zero.shutdown();
        }
    }

    private static void testIssue163AgentBlockStateProbes(Path tmp) throws Exception {
        // 1. Coordinate bounds and packed LE decoding.
        check(HostCoreRuntime.isValidProbeCoord(0, -60, 3), "valid overworld coord");
        check(HostCoreRuntime.isValidProbeCoord(30_000_000, 2047, -30_000_000), "valid upper/lower boundary");
        check(HostCoreRuntime.isValidProbeCoord(-30_000_000, -2048, 30_000_000), "valid min-y boundary");
        check(!HostCoreRuntime.isValidProbeCoord(30_000_001, 0, 0), "reject x > 30M");
        check(!HostCoreRuntime.isValidProbeCoord(0, -2049, 0), "reject y < -2048");
        check(!HostCoreRuntime.isValidProbeCoord(0, 2048, 0), "reject y > 2047");
        check(!HostCoreRuntime.isValidProbeCoord(0, 0, -30_000_001), "reject z < -30M");

        check(HostCoreRuntime.decodeAgentProbeBlocks(null) == null, "null payload -> null");
        List<HostCoreRuntime.ProbeBlockPos> emptyDec = HostCoreRuntime.decodeAgentProbeBlocks(new byte[0]);
        check(emptyDec != null && emptyDec.isEmpty(), "empty payload -> empty list");
        check(HostCoreRuntime.decodeAgentProbeBlocks(new byte[15]) == null, "misaligned payload rejected");
        check(HostCoreRuntime.decodeAgentProbeBlocks(new byte[(HostCoreRuntime.MAX_AGENT_PROBE_BLOCKS + 1) * 16]) == null, "oversized payload rejected");

        byte[] badCoord = new byte[16];
        ByteBuffer.wrap(badCoord).order(ByteOrder.LITTLE_ENDIAN).putInt(0).putInt(0).putInt(5000).putInt(0);
        check(HostCoreRuntime.decodeAgentProbeBlocks(badCoord) == null, "out-of-range y payload rejected");

        byte[] two = new byte[32];
        ByteBuffer.wrap(two).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0).putInt(0).putInt(-60).putInt(3)
            .putInt(-1).putInt(-128).putInt(70).putInt(256);

        // 2. Agent-disabled runtime skips querying native backend entirely.
        MockBackend offBackend = new MockBackend();
        HostCoreRuntime offRt = new HostCoreRuntime(offBackend, tmp.resolve("i163-off"), HostAbi.MC_26_4_1, true, false, false);
        try {
            check(offRt.init(0L), "i163 agent-off init succeeds");
            check(offRt.pollAgentProbeBlocks() == null, "agent-off poll returns null");
            checkEq(0, offBackend.agentProbeBlocksQueries.get(), "agent-off issues zero probe queries");
            int offCfg = offBackend.setConfigCalls.get();
            check(!offRt.publishClientStateJson("{\"ready\":true}"), "agent-off skips client state publish");
            check(!offRt.publishServerStateJson("{\"tick\":1}"), "agent-off skips server state publish");
            check(offRt.pollAgentDigTarget() == null, "agent-off dig target poll returns null");
            checkEq(0, offBackend.agentDigTargetQueries.get(), "agent-off issues zero dig target queries");
            check(!offRt.publishAgentDigState(1L, 0, 0, 64, 2, 10), "agent-off skips dig state publish");
            checkEq(offCfg, offBackend.setConfigCalls.get(), "agent-off issues zero state setConfig calls");
        } finally {
            offRt.shutdown();
        }

        // 3. Agent-enabled runtime distinguishes empty (0), busy (-4), invalid, and valid payloads.
        MockBackend onBackend = new MockBackend();
        HostCoreRuntime onRt = new HostCoreRuntime(onBackend, tmp.resolve("i163-on"), HostAbi.MC_26_4_1, true, true, false);
        try {
            check(onRt.init(0L), "i163 agent-on init succeeds");
            List<HostCoreRuntime.ProbeBlockPos> p0 = onRt.pollAgentProbeBlocks();
            check(p0 != null && p0.isEmpty(), "0-byte query returns empty list");

            onBackend.agentProbeBlocksOverrideStatus = -4L;
            check(onRt.pollAgentProbeBlocks() == null, "re-entrant -4 returns null");
            onBackend.agentProbeBlocksOverrideStatus = 17L;
            check(onRt.pollAgentProbeBlocks() == null, "misaligned probe length returns null");
            onBackend.agentProbeBlocksOverrideStatus = Long.MIN_VALUE;

            onBackend.agentProbeBlocksResponse = two;
            List<HostCoreRuntime.ProbeBlockPos> p2 = onRt.pollAgentProbeBlocks();
            check(p2 != null && p2.size() == 2, "two probe positions decoded");
            check(new HostCoreRuntime.ProbeBlockPos(0, 0, -60, 3).equals(p2.get(0)), "probe[0]");
            check(new HostCoreRuntime.ProbeBlockPos(-1, -128, 70, 256).equals(p2.get(1)), "probe[1]");

            // 4. publishWorldProbeJson deduplicates, handles rejection, and resets on stop/disconnect.
            String snap = "{\"blocks\":[{\"dim\":0,\"pos\":[0,-60,3],\"block\":\"minecraft:stone\"}]}";
            check(onRt.publishWorldProbeJson(snap), "first publish succeeds");
            checkEq(snap, onBackend.configs.get(HostCoreRuntime.CFG_AGENT_WORLD_PROBE_JSON), "config stored");
            int calls = onBackend.setConfigCalls.get();
            check(onRt.publishWorldProbeJson(snap), "duplicate publish returns true");
            checkEq(calls, onBackend.setConfigCalls.get(), "duplicate publish skips setConfig");

            onBackend.rejectConfigKey = HostCoreRuntime.CFG_AGENT_WORLD_PROBE_JSON;
            String snap2 = "{\"blocks\":[{\"dim\":0,\"pos\":[0,-60,3],\"block\":\"minecraft:dirt\"}]}";
            check(!onRt.publishWorldProbeJson(snap2), "rejected publish returns false");
            onBackend.rejectConfigKey = null;
            check(onRt.publishWorldProbeJson(snap2), "retry after rejection forwards and succeeds");
            checkEq(snap2, onBackend.configs.get(HostCoreRuntime.CFG_AGENT_WORLD_PROBE_JSON), "updated config stored");

            onRt.onServerStop();
            int beforeStop = onBackend.setConfigCalls.get();
            check(onRt.publishWorldProbeJson(snap2), "publish after onServerStop succeeds");
            checkEq(beforeStop + 1, onBackend.setConfigCalls.get(), "onServerStop clears dedup cache");

            onRt.onDisconnect();
            int beforeDisc = onBackend.setConfigCalls.get();
            check(onRt.publishWorldProbeJson(snap2), "publish after onDisconnect succeeds");
            checkEq(beforeDisc + 1, onBackend.setConfigCalls.get(), "onDisconnect clears dedup cache");

            // 4b. publishClientStateJson and publishServerStateJson deduplicate and respect rejection / stop.
            String cSnap = "{\"ready\":true,\"synth_queue_len\":0}";
            check(onRt.publishClientStateJson(cSnap), "first client state publish succeeds");
            checkEq(cSnap, onBackend.configs.get(HostCoreRuntime.CFG_AGENT_CLIENT_STATE_JSON), "client state stored");
            int cCalls = onBackend.setConfigCalls.get();
            check(onRt.publishClientStateJson(cSnap), "duplicate client state returns true");
            checkEq(cCalls, onBackend.setConfigCalls.get(), "duplicate client state skips setConfig");

            String sSnap = "{\"level_id\":\"bench264\",\"tick\":1,\"player_count\":0,\"player\":null,\"dropped_items\":[]}";
            check(onRt.publishServerStateJson(sSnap), "first server state publish succeeds");
            checkEq(sSnap, onBackend.configs.get(HostCoreRuntime.CFG_AGENT_SERVER_STATE_JSON), "server state stored");
            int sCalls = onBackend.setConfigCalls.get();
            check(onRt.publishServerStateJson(sSnap), "duplicate server state returns true");
            checkEq(sCalls, onBackend.setConfigCalls.get(), "duplicate server state skips setConfig");
            onRt.onServerStop();
            int afterSrvStop = onBackend.setConfigCalls.get();
            check(onRt.publishServerStateJson(sSnap), "server state republishes after onServerStop");
            checkEq(afterSrvStop + 1, onBackend.setConfigCalls.get(), "onServerStop clears server state dedup cache");
            int afterSrvStopClient = onBackend.setConfigCalls.get();
            check(onRt.publishClientStateJson(cSnap), "client state republishes after onServerStop");
            checkEq(afterSrvStopClient + 1, onBackend.setConfigCalls.get(), "onServerStop clears client state dedup cache");

            // 4c. QUERY_AGENT_DIG_TARGET (34) and CFG_AGENT_DIG_STATE ("agent.dig_state") (#632).
            checkEq(34L, HostCoreRuntime.QUERY_AGENT_DIG_TARGET, "QUERY_AGENT_DIG_TARGET opcode");
            checkEq(16, HostCoreRuntime.AGENT_DIG_TARGET_BYTES, "AGENT_DIG_TARGET_BYTES");
            check(HostCoreRuntime.decodeAgentDigTarget(null, 16) == null, "null dig target rejected");
            check(HostCoreRuntime.decodeAgentDigTarget(new byte[12], 12) == null, "short dig target rejected");
            check(HostCoreRuntime.decodeAgentDigTarget(new byte[16], 16) == null, "zero jobId dig target rejected");

            check(onRt.pollAgentDigTarget() == null, "idle dig target returns null");
            onBackend.agentDigTargetOverrideStatus = -4L;
            check(onRt.pollAgentDigTarget() == null, "busy -4 dig target returns null");
            onBackend.agentDigTargetOverrideStatus = 12L;
            check(onRt.pollAgentDigTarget() == null, "short status dig target returns null");
            onBackend.agentDigTargetOverrideStatus = 17L;
            check(onRt.pollAgentDigTarget() == null, "long status dig target returns null");
            onBackend.agentDigTargetOverrideStatus = Long.MIN_VALUE;

            byte[] oobDig = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(7).putInt(30_000_001).putInt(64).putInt(0).array();
            onBackend.agentDigTargetResponse = oobDig;
            check(onRt.pollAgentDigTarget() == null, "out-of-range dig target rejected");

            byte[] okDig = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0x8000_0001).putInt(-128).putInt(-59).putInt(256).array();
            onBackend.agentDigTargetResponse = okDig;
            HostCoreRuntime.DigTarget dt = onRt.pollAgentDigTarget();
            check(new HostCoreRuntime.DigTarget(0x8000_0001L, -128, -59, 256).equals(dt), "unsigned jobId and signed coords decoded");

            int digCfg0 = onBackend.setConfigCalls.get();
            check(!onRt.publishAgentDigState(0L, 0, 0, 64, 0, 1), "jobId 0 rejected");
            check(!onRt.publishAgentDigState(0x1_0000_0000L, 0, 0, 64, 0, 1), "jobId > u32 rejected");
            check(!onRt.publishAgentDigState(1L, 0, 0, 64, 0, -1), "negative stateId rejected");
            check(!onRt.publishAgentDigState(1L, 0, 0, 2048, 0, 1), "out-of-range y rejected");
            checkEq(digCfg0, onBackend.setConfigCalls.get(), "invalid dig state skips setConfig");

            check(onRt.publishAgentDigState(0x8000_0001L, -1, -128, -59, 256, 42), "first dig state publish");
            checkEq("2147483649,-1,-128,-59,256,42", onBackend.configs.get(HostCoreRuntime.CFG_AGENT_DIG_STATE), "dig state formatted");
            int digCfg1 = onBackend.setConfigCalls.get();
            check(onRt.publishAgentDigState(0x8000_0001L, -1, -128, -59, 256, 42), "duplicate dig state returns true");
            checkEq(digCfg1, onBackend.setConfigCalls.get(), "duplicate dig state skips setConfig");

            // New jobId at the exact same pos and state must not be deduplicated.
            check(onRt.publishAgentDigState(0x8000_0002L, -1, -128, -59, 256, 42), "new jobId publishes");
            checkEq(digCfg1 + 1, onBackend.setConfigCalls.get(), "new jobId forwards setConfig");
            // Dimension change and state change forward; rejection is retried.
            check(onRt.publishAgentDigState(0x8000_0002L, 0, -128, -59, 256, 42), "new dim publishes");
            onBackend.rejectConfigKey = HostCoreRuntime.CFG_AGENT_DIG_STATE;
            check(!onRt.publishAgentDigState(0x8000_0002L, 0, -128, -59, 256, 0), "rejected dig state returns false");
            onBackend.rejectConfigKey = null;
            check(onRt.publishAgentDigState(0x8000_0002L, 0, -128, -59, 256, 0), "retry after rejection succeeds");
            checkEq("2147483650,0,-128,-59,256,0", onBackend.configs.get(HostCoreRuntime.CFG_AGENT_DIG_STATE), "updated dig state stored");

            onRt.onServerStop();
            int digAfterStop = onBackend.setConfigCalls.get();
            check(onRt.publishAgentDigState(0x8000_0002L, 0, -128, -59, 256, 0), "dig state republishes after onServerStop");
            checkEq(digAfterStop + 1, onBackend.setConfigCalls.get(), "onServerStop clears dig state dedup cache");

            onRt.onDisconnect();
            int digAfterDisc = onBackend.setConfigCalls.get();
            check(onRt.publishAgentDigState(0x8000_0002L, 0, -128, -59, 256, 0), "dig state republishes after onDisconnect");
            checkEq(digAfterDisc + 1, onBackend.setConfigCalls.get(), "onDisconnect clears dig state dedup cache");
        } finally {
            onRt.shutdown();
        }

        // 5. JSON formatting helpers: prefix, null block fallback, typed props, and escaping.
        StringBuilder sb = new StringBuilder();
        HostCoreRuntime.appendWorldProbeBlockPrefix(sb, -1, 4, 64, 2, "minecraft:furnace");
        sb.append(",\"props\":{\"lit\":");
        HostCoreRuntime.appendWorldProbePropValue(sb, Boolean.TRUE, "true");
        sb.append(",\"age\":");
        HostCoreRuntime.appendWorldProbePropValue(sb, Integer.valueOf(7), "7");
        sb.append(",\"facing\":");
        HostCoreRuntime.appendWorldProbePropValue(sb, "NORTH", "north");
        sb.append(",\"weird\":");
        HostCoreRuntime.appendJsonString(sb, "a\"b\\c\n\u0001");
        sb.append("}}");
        checkEq(
            "{\"dim\":-1,\"pos\":[4,64,2],\"block\":\"minecraft:furnace\",\"props\":{\"lit\":true,\"age\":7,\"facing\":\"north\",\"weird\":\"a\\\"b\\\\c\\n\\u0001\"}}",
            sb.toString(),
            "formatted block probe JSON"
        );
        StringBuilder airSb = new StringBuilder();
        HostCoreRuntime.appendWorldProbeBlockPrefix(airSb, 0, 0, 0, 0, null);
        airSb.append('}');
        checkEq("{\"dim\":0,\"pos\":[0,0,0],\"block\":\"minecraft:air\"}", airSb.toString(), "null block defaults to air");
    }

    private static void testIssue195ImmediateC2sDrain(Path tmp) throws Exception {
        final String chan = "demo:ping";
        final long chanHash = Xxh64.hash(chan);
        final byte[] empty = new byte[0];
        final byte[] bell0 = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_NET_SEND, 0, empty, 0, 0);

        // 1. Immediate HOOK_NET_C2S + serverCmd drain (reply leaves without onServerTick),
        //    coalescing, re-entrancy guard, no-progress non-spinning, bounded flood yield,
        //    rejected executor recovery, canRun guard, onServerStop invalidation, and shutdown no-op.
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_NET_C2S;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("i195-srv"), HostAbi.MC_26_4_1, true, false, true);
        try {
            ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
            AtomicBoolean canRun = new AtomicBoolean(true);

            // Before init: no-op.
            check(!rt.drainPendingNetC2s(), "i195: drainPendingNetC2s before init is no-op");
            check(!rt.scheduleNetC2sDrain(queue::add, canRun::get), "i195: schedule before init is no-op");

            rt.init(0L);
            check(rt.registerNetChannel(chan), "i195: register channel");
            check(!rt.hasPendingNetC2s(), "i195: empty ring not pending");
            check(!rt.drainPendingNetC2s(), "i195: empty drain is no-op");
            check(!rt.scheduleNetC2sDrain(queue::add, canRun::get), "i195: empty schedule is no-op");

            List<String> received = new ArrayList<>();
            AtomicInteger repliesSent = new AtomicInteger();
            AtomicBoolean reentrantResult = new AtomicBoolean(true);
            rt.setNetS2cSender((playerId, ch, payload, off, len) -> {
                repliesSent.incrementAndGet();
                return true;
            });
            b.onDispatch = () -> {
                if (b.dispatchedHooks.get(b.dispatchedHooks.size() - 1).longValue() != HostAbi.HOOK_NET_C2S) {
                    return;
                }
                // Re-entrant drain during HOOK_NET_C2S must be ignored.
                reentrantResult.set(rt.drainPendingNetC2s());
                long[] meta = new long[3];
                byte[] pkt;
                while ((pkt = rt.popAnyPacketArena(false, meta)) != null) {
                    received.add(new String(pkt, StandardCharsets.UTF_8));
                    pushRawPacketArena(rt.packetArena(), HostAbi.PACKET_S2C_OFF, chanHash, (int) meta[1], pkt);
                    rt.rings().serverCmd.tryPush(bell0, 0, bell0.length);
                }
            };

            // 1a. Coalescing: 3 enqueues submit only 1 task, and 1 run drains all 3 + replies.
            for (int i = 0; i < 3; i++) {
                byte[] body = ("m" + i).getBytes(StandardCharsets.UTF_8);
                check(rt.decodeAndEnqueueRemotePayload(false, 7L, chan, body), "i195: enqueue m" + i);
                boolean scheduled = rt.scheduleNetC2sDrain(queue::add, canRun::get);
                check(scheduled == (i == 0), "i195: coalesce enqueue " + i);
            }
            checkEq(1, queue.size(), "i195: exactly one drain task queued");
            checkEq(0, countHook(b, HostAbi.HOOK_NET_C2S), "i195: not dispatched before task runs");

            queue.poll().run();
            check(!reentrantResult.get(), "i195: re-entrant drainPendingNetC2s returned false");
            checkEq(1, countHook(b, HostAbi.HOOK_NET_C2S), "i195: HOOK_NET_C2S dispatched once without tick");
            check(Arrays.asList("m0", "m1", "m2").equals(received),
                "i195: all 3 payloads delivered in order, got " + received);
            checkEq(3, repliesSent.get(), "i195: serverCmd replies drained immediately");
            check(!rt.hasPendingNetC2s(), "i195: ring empty after drain");
            check(queue.isEmpty(), "i195: no extra follow-up task queued when ring is empty");

            // 1b. Bounded flood: producer enqueues inside onDispatch; single task stops at MAX_C2S_DRAIN_PASSES
            //     and re-schedules instead of starving the server thread.
            AtomicInteger floodRemaining = new AtomicInteger(HostCoreRuntime.MAX_C2S_DRAIN_PASSES + 2);
            int hooksBeforeFlood = countHook(b, HostAbi.HOOK_NET_C2S);
            b.onDispatch = () -> {
                long[] meta = new long[3];
                while (rt.popAnyPacketArena(false, meta) != null) {
                    // consume
                }
                if (floodRemaining.decrementAndGet() > 0) {
                    byte[] next = "f".getBytes(StandardCharsets.UTF_8);
                    rt.decodeAndEnqueueRemotePayload(false, 7L, chan, next);
                }
            };
            check(rt.decodeAndEnqueueRemotePayload(false, 7L, chan, "f0".getBytes(StandardCharsets.UTF_8)),
                "i195: enqueue flood seed");
            check(rt.scheduleNetC2sDrain(queue::add, canRun::get), "i195: schedule flood seed");
            queue.poll().run();
            checkEq(hooksBeforeFlood + HostCoreRuntime.MAX_C2S_DRAIN_PASSES,
                countHook(b, HostAbi.HOOK_NET_C2S), "i195: single task bounded to MAX_C2S_DRAIN_PASSES");
            check(rt.hasPendingNetC2s(), "i195: remaining flood packet still pending");
            checkEq(1, queue.size(), "i195: follow-up task re-scheduled after bound");
            queue.poll().run();
            check(!rt.hasPendingNetC2s(), "i195: follow-up task drained remaining flood packets");
            check(queue.isEmpty(), "i195: queue empty after flood finishes");

            // 1c. No-progress guard: mod leaves packet unread -> must not spin-reschedule.
            b.onDispatch = null;
            int hooksBeforeUnread = countHook(b, HostAbi.HOOK_NET_C2S);
            check(rt.decodeAndEnqueueRemotePayload(false, 7L, chan, "stay".getBytes(StandardCharsets.UTF_8)),
                "i195: enqueue unread packet");
            check(rt.scheduleNetC2sDrain(queue::add, canRun::get), "i195: schedule unread packet");
            queue.poll().run();
            checkEq(hooksBeforeUnread + 1, countHook(b, HostAbi.HOOK_NET_C2S),
                "i195: unread packet dispatched once without spinning");
            check(queue.isEmpty(), "i195: unread packet does not re-schedule");
            check(rt.hasPendingNetC2s(), "i195: unread packet retained for safety net");

            // 1d. onServerTick safety net still drains leftover pending C2S packets.
            b.onDispatch = () -> {
                long[] meta = new long[3];
                while (rt.popAnyPacketArena(false, meta) != null) {
                    // consume
                }
            };
            rt.onServerTick();
            check(!rt.hasPendingNetC2s(), "i195: onServerTick safety net drained leftover packet");

            // 1e. Rejected executor clears coalescing flag so a later schedule succeeds.
            check(rt.decodeAndEnqueueRemotePayload(false, 7L, chan, "rej".getBytes(StandardCharsets.UTF_8)),
                "i195: enqueue before reject");
            check(!rt.scheduleNetC2sDrain(r -> { throw new RejectedExecutionException("stop"); }, canRun::get),
                "i195: rejected executor returns false");
            check(rt.scheduleNetC2sDrain(queue::add, canRun::get),
                "i195: schedule succeeds after rejected executor");

            // 1f. canRun == false (e.g. inline execution on wrong thread during stop race) is a no-op
            //     and clears the coalescing flag.
            canRun.set(false);
            int hooksBeforeBlocked = countHook(b, HostAbi.HOOK_NET_C2S);
            queue.poll().run();
            checkEq(hooksBeforeBlocked, countHook(b, HostAbi.HOOK_NET_C2S),
                "i195: canRun=false skips dispatch");
            canRun.set(true);

            // 1g. onServerStop invalidates already-queued task and allows fresh scheduling afterward.
            check(rt.scheduleNetC2sDrain(queue::add, canRun::get), "i195: schedule before onServerStop");
            Runnable staleStopTask = queue.poll();
            rt.onServerStop();
            staleStopTask.run();
            checkEq(hooksBeforeBlocked, countHook(b, HostAbi.HOOK_NET_C2S),
                "i195: stale task from before onServerStop is a no-op");
            check(rt.scheduleNetC2sDrain(queue::add, canRun::get),
                "i195: fresh schedule succeeds after onServerStop");
            queue.poll().run();
            checkEq(hooksBeforeBlocked + 1, countHook(b, HostAbi.HOOK_NET_C2S),
                "i195: fresh task after onServerStop dispatches");
            check(!rt.hasPendingNetC2s(), "i195: ring drained after restart");

            // 1h. Shutdown invalidates queued task and turns schedule/drain into no-ops.
            check(rt.decodeAndEnqueueRemotePayload(false, 7L, chan, "bye".getBytes(StandardCharsets.UTF_8)),
                "i195: enqueue before shutdown");
            check(rt.scheduleNetC2sDrain(queue::add, canRun::get), "i195: schedule before shutdown");
            Runnable staleShutdownTask = queue.poll();
            int hooksBeforeShutdown = countHook(b, HostAbi.HOOK_NET_C2S);
            rt.shutdown();
            staleShutdownTask.run();
            check(!rt.drainPendingNetC2s(), "i195: drainPendingNetC2s after shutdown is no-op");
            check(!rt.scheduleNetC2sDrain(queue::add, canRun::get), "i195: schedule after shutdown is no-op");
            check(!rt.hasPendingNetC2s(), "i195: hasPendingNetC2s after shutdown is false");
            checkEq(hooksBeforeShutdown, countHook(b, HostAbi.HOOK_NET_C2S),
                "i195: no HOOK_NET_C2S dispatched after shutdown");
        } finally {
            rt.shutdown();
        }

        // 2. Inactive HOOK_NET_C2S does not schedule or dispatch.
        MockBackend idleB = new MockBackend();
        idleB.hooksMask = 0L;
        HostCoreRuntime idleRt = new HostCoreRuntime(idleB, tmp.resolve("i195-idle"), HostAbi.MC_26_4_1, true, false, true);
        try {
            idleRt.init(0L);
            check(idleRt.registerNetChannel(chan), "i195-idle: register channel");
            check(idleRt.decodeAndEnqueueRemotePayload(false, 1L, chan, "x".getBytes(StandardCharsets.UTF_8)),
                "i195-idle: enqueue");
            ConcurrentLinkedQueue<Runnable> q = new ConcurrentLinkedQueue<>();
            check(!idleRt.scheduleNetC2sDrain(q::add, () -> true), "i195-idle: no schedule when hook inactive");
            check(!idleRt.drainPendingNetC2s(), "i195-idle: no drain when hook inactive");
            check(q.isEmpty(), "i195-idle: queue stays empty");
        } finally {
            idleRt.shutdown();
        }

        // 3. Concurrent multi-producer stress: no enqueue is stranded without calling onServerTick.
        MockBackend concB = new MockBackend();
        concB.hooksMask = HostAbi.HOOK_NET_C2S;
        HostCoreRuntime concRt = new HostCoreRuntime(concB, tmp.resolve("i195-conc"), HostAbi.MC_26_4_1, true, false, true);
        try {
            concRt.init(0L);
            check(concRt.registerNetChannel(chan), "i195-conc: register channel");
            final int producers = 4;
            final int perProducer = 200;
            final int total = producers * perProducer;
            ConcurrentLinkedQueue<Runnable> srvQueue = new ConcurrentLinkedQueue<>();
            AtomicInteger consumed = new AtomicInteger();
            AtomicInteger enqueued = new AtomicInteger();
            AtomicInteger tasksSubmitted = new AtomicInteger();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(producers);
            concB.onDispatch = () -> {
                long[] meta = new long[3];
                while (concRt.popAnyPacketArena(false, meta) != null) {
                    consumed.incrementAndGet();
                }
            };
            Thread[] threads = new Thread[producers];
            for (int p = 0; p < producers; p++) {
                final int pid = p;
                threads[p] = new Thread(() -> {
                    try {
                        start.await();
                        byte[] payload = new byte[] { (byte) pid, 1, 2, 3 };
                        for (int i = 0; i < perProducer; i++) {
                            while (!concRt.decodeAndEnqueueRemotePayload(false, pid + 1L, chan, payload)) {
                                Thread.onSpinWait();
                            }
                            enqueued.incrementAndGet();
                            if (concRt.scheduleNetC2sDrain(srvQueue::add, () -> true)) {
                                tasksSubmitted.incrementAndGet();
                            }
                        }
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    } finally {
                        done.countDown();
                    }
                }, "i195-prod-" + pid);
                threads[p].start();
            }
            start.countDown();
            long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while ((done.getCount() > 0 || !srvQueue.isEmpty()) && System.nanoTime() < deadlineNs) {
                Runnable task = srvQueue.poll();
                if (task != null) {
                    task.run();
                } else {
                    Thread.onSpinWait();
                }
            }
            for (Thread t : threads) {
                t.join(2000L);
            }
            check(failure.get() == null, "i195-conc: no producer failure: " + failure.get());
            checkEq(total, enqueued.get(), "i195-conc: all packets enqueued");
            checkEq(total, consumed.get(), "i195-conc: all packets drained without onServerTick");
            check(!concRt.hasPendingNetC2s(), "i195-conc: no stranded C2S packets");
            check(tasksSubmitted.get() > 0 && tasksSubmitted.get() <= total,
                "i195-conc: valid submitted task count " + tasksSubmitted.get());
        } finally {
            concRt.shutdown();
        }
    }
    private static byte[] buildBmodClotWithMmet(int mcCode, int bmodAbi, long sdkSchemaHash, String marrowVer)
        throws IOException {
        byte[] ver = marrowVer.getBytes(StandardCharsets.UTF_8);
        ByteBuffer mmet = ByteBuffer.allocate(VersionPolicy.MMET_HEADER_BYTES + ver.length)
            .order(ByteOrder.LITTLE_ENDIAN);
        mmet.putInt(0, VersionPolicy.FOURCC_MMET);
        mmet.putInt(4, VersionPolicy.MMET_FORMAT_VERSION);
        mmet.putInt(8, mcCode);
        mmet.putInt(12, bmodAbi);
        mmet.putInt(16, 3);
        mmet.putInt(20, VersionPolicy.NET_ABI_VERSION);
        mmet.putLong(24, sdkSchemaHash);
        mmet.putLong(32, 0L);
        mmet.putInt(40, 5141);
        mmet.putInt(44, ver.length);
        mmet.position(VersionPolicy.MMET_HEADER_BYTES);
        mmet.put(ver);
        byte[] mmetBytes = mmet.array();
        byte[] bmodBytes = "fake-bmod".getBytes(StandardCharsets.US_ASCII);

        int mmetOff = 48;
        int bmodOff = mmetOff + mmetBytes.length;
        byte[] binSec = new byte[bmodOff + bmodBytes.length];
        Xxh64.putLe32(binSec, 0, 2);
        Xxh64.putLe32(binSec, 16, VersionPolicy.FOURCC_MMET);
        Xxh64.putLe32(binSec, 20, mmetOff);
        Xxh64.putLe32(binSec, 24, mmetBytes.length);
        Xxh64.putLe32(binSec, 32, VersionPolicy.FOURCC_BMOD);
        Xxh64.putLe32(binSec, 36, bmodOff);
        Xxh64.putLe32(binSec, 40, bmodBytes.length);
        System.arraycopy(mmetBytes, 0, binSec, mmetOff, mmetBytes.length);
        System.arraycopy(bmodBytes, 0, binSec, bmodOff, bmodBytes.length);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int offGran = out.size() >>> 6;
        out.write(binSec);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, HostCoreRuntime.CLOT_MIN_SECTIONS);
        int base = HostCoreRuntime.CLOT_HEADER_BYTES + HostCoreRuntime.SECT_BIN_TABLES * 16;
        Xxh64.putLe32(img, base, offGran);
        Xxh64.putLe32(img, base + 4, 2);
        HostCoreRuntime.putLe64(img, base + 8, binSec.length);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static void testIssue254LoadFailureDiagnosticsAndNotices(Path tmp) throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("i254"));
        String msgLp = "lightprobe did not start: bmod SDK schema requires Gpu op count 25, host provides 24"
            + " (built with Marrow 0.3.6; this host is Marrow 0.3.5)."
            + " Update Marrow to 0.3.6 or newer, or rebuild the mod for Marrow 0.3.5.";
        String msgOther = "otherprobe did not start: bmod SDK schema requires Ui op count 99, host provides 40.";
        String msgBroken = "broken.bmod.dll did not start: load_bmod_file: msys_dyn_load_slot failed (-3).";

        // 1. Client with agentEnabled=false (-Dmarrow.agent=false): init drains every distinct load failure
        //    to diagRing, stderr (once per distinct failure, no duplicates), and client notice queue.
        MockBackend bOff = new MockBackend();
        HostCoreRuntime rtOff = new HostCoreRuntime(bOff, dir.resolve("client-no-agent"), HostAbi.MC_26_4_1, true, false, false);
        java.io.PrintStream prevErr = System.err;
        try {
            bOff.onInit = () -> {
                rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, 0, "MOD_SDK_MISMATCH", msgLp));
                rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, 0, "MOD_SDK_MISMATCH", msgLp));
                rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, 1, "MOD_SDK_MISMATCH", msgOther));
                rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, -1, "MOD_LOAD_FAILED", msgBroken));
                // Non-load-failure errors keep echo-once-per-code behavior.
                rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, 2, "MOD_OOM", "first oom"));
                rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, 2, "MOD_OOM", "second oom"));
            };
            ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(errBuf, true, StandardCharsets.UTF_8));
            try {
                check(rtOff.init(0L), "i254: init succeeds with agentEnabled=false");
            } finally {
                System.setErr(prevErr);
            }
            String errText = errBuf.toString(StandardCharsets.UTF_8);
            checkEq(2, countDiag(rtOff.diagnostics(), "MOD_SDK_MISMATCH"), "i254: 2 distinct MOD_SDK_MISMATCH, dup dropped");
            checkEq(1, countDiag(rtOff.diagnostics(), "MOD_LOAD_FAILED"), "i254: 1 MOD_LOAD_FAILED");
            check(hasDiag(rtOff.diagnostics(), HostDiagRing.Severity.ERROR, "MOD_SDK_MISMATCH"), "i254: MOD_SDK_MISMATCH ERROR");
            check(hasDiag(rtOff.diagnostics(), HostDiagRing.Severity.ERROR, "MOD_LOAD_FAILED"), "i254: MOD_LOAD_FAILED ERROR");
            checkEq(1, countOccurrences(errText, "[Marrow ERROR] MOD_SDK_MISMATCH: " + msgLp),
                "i254: lightprobe echoed to stderr exactly once: " + errText);
            checkEq(1, countOccurrences(errText, "[Marrow ERROR] MOD_SDK_MISMATCH: " + msgOther),
                "i254: second MOD_SDK_MISMATCH also echoed to stderr once: " + errText);
            checkEq(1, countOccurrences(errText, "[Marrow ERROR] MOD_LOAD_FAILED: " + msgBroken),
                "i254: MOD_LOAD_FAILED echoed to stderr once: " + errText);
            checkEq(1, countOccurrences(errText, "[Marrow ERROR] MOD_OOM:"),
                "i254: non-load-failure ERROR still echoes once per code: " + errText);
            check(!bOff.configs.containsKey(HostCoreRuntime.CFG_HOST_DIAG),
                "i254: host.diag not pushed when agentEnabled=false");

            check(rtOff.hasPendingLoadFailureNotices(), "i254: client notices queued");
            List<String> notices = rtOff.drainPendingLoadFailureNotices();
            check(Arrays.asList(msgLp, msgOther, msgBroken).equals(notices),
                "i254: notices drained in order without duplicates or MOD_OOM, got " + notices);
            check(!rtOff.hasPendingLoadFailureNotices(), "i254: notices flag cleared after drain");
            check(rtOff.drainPendingLoadFailureNotices().isEmpty(), "i254: second drain is empty");
        } finally {
            System.setErr(prevErr);
            rtOff.shutdown();
        }

        // 2. Client with agentEnabled=true: init, post-init mountClots, CLOT_ABI_MISMATCH, and hot reload
        //    all drain immediately and publish host.diag; older ABI 4 prefix schema hash is still accepted.
        Path oldPrefixClot = dir.resolve("older-abi4.clot");
        Files.write(oldPrefixClot, buildBmodClotWithMmet(
            HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION, 0x57A83DF823EDF11FL, "0.3.4"));
        Path oldAbiClot = dir.resolve("jei-abi3.clot");
        Files.write(oldAbiClot, buildBmodClotWithMmet(HostAbi.MC_26_4_1, 3, 0L, "0.3.3"));

        MockBackend bOn = new MockBackend();
        HostCoreRuntime rtOn = new HostCoreRuntime(bOn, dir.resolve("client-agent"), HostAbi.MC_26_4_1, true, true, false);
        try {
            bOn.onInit = () -> rtOn.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                HostDiagRing.Severity.ERROR, 0, "MOD_SDK_MISMATCH", msgLp));
            ByteArrayOutputStream initErr = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(initErr, true, StandardCharsets.UTF_8));
            try {
                check(rtOn.init(0L), "i254-on: init succeeds");
            } finally {
                System.setErr(prevErr);
            }
            String initDiag = String.valueOf(bOn.configs.get(HostCoreRuntime.CFG_HOST_DIAG));
            check(initDiag.contains("\"MOD_SDK_MISMATCH\"") && initDiag.contains("lightprobe"),
                "i254-on: init publishes MOD_SDK_MISMATCH to host.diag before first tick: " + initDiag);
            checkEq(1, rtOn.drainPendingLoadFailureNotices().size(), "i254-on: init notice queued");

            String postMsg = "postprobe did not start: bmod SDK schema hash mismatch: got 1, expected 2.";
            bOn.onMmapClot = () -> rtOn.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                HostDiagRing.Severity.ERROR, 1, "MOD_SDK_MISMATCH", postMsg));
            ByteArrayOutputStream mountErr = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(mountErr, true, StandardCharsets.UTF_8));
            int mounted;
            try {
                mounted = rtOn.mountClots(Arrays.asList(oldPrefixClot, oldAbiClot));
            } finally {
                System.setErr(prevErr);
            }
            checkEq(1, mounted, "i254-on: ABI 4 older-schema clot accepted, ABI 3 clot refused");
            String mountErrText = mountErr.toString(StandardCharsets.UTF_8);
            checkEq(1, countOccurrences(mountErrText, "[Marrow ERROR] MOD_SDK_MISMATCH: " + postMsg),
                "i254-on: mountClots drains post-init MOD_SDK_MISMATCH immediately to stderr: " + mountErrText);
            checkEq(1, countOccurrences(mountErrText, "[Marrow ERROR] CLOT_ABI_MISMATCH:"),
                "i254-on: CLOT_ABI_MISMATCH echoed once: " + mountErrText);
            String mountDiag = String.valueOf(bOn.configs.get(HostCoreRuntime.CFG_HOST_DIAG));
            check(mountDiag.contains("postprobe") && mountDiag.contains("\"CLOT_ABI_MISMATCH\""),
                "i254-on: mountClots publishes host.diag immediately: " + mountDiag);
            List<String> mountNotices = rtOn.drainPendingLoadFailureNotices();
            checkEq(2, mountNotices.size(), "i254-on: both CLOT_ABI_MISMATCH and post-init MOD_SDK_MISMATCH queued");
            check(mountNotices.get(0).contains("jei-abi3.clot") && mountNotices.get(1).equals(postMsg),
                "i254-on: mount notice contents: " + mountNotices);

            // Hot reload failure emitted during pollControl is drained on the same client tick.
            String reloadMsg = "lightprobe reload failed: the mod is stopped, it saved no state: bmod SDK schema requires Gpu op count 26, host provides 25.";
            bOn.onPollControl = () -> rtOn.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                HostDiagRing.Severity.ERROR, 0, "MOD_SDK_MISMATCH", reloadMsg));
            ByteArrayOutputStream reloadErr = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(reloadErr, true, StandardCharsets.UTF_8));
            try {
                rtOn.onClientTick();
            } finally {
                System.setErr(prevErr);
            }
            String reloadErrText = reloadErr.toString(StandardCharsets.UTF_8);
            checkEq(1, countOccurrences(reloadErrText, "[Marrow ERROR] MOD_SDK_MISMATCH: " + reloadMsg),
                "i254-on: hot reload failure echoed once on client tick: " + reloadErrText);
            check(String.valueOf(bOn.configs.get(HostCoreRuntime.CFG_HOST_DIAG)).contains("Gpu op count 26"),
                "i254-on: hot reload failure published to host.diag");
            check(Collections.singletonList(reloadMsg).equals(rtOn.drainPendingLoadFailureNotices()),
                "i254-on: hot reload failure queued as one-time notice");
        } finally {
            System.setErr(prevErr);
            rtOn.shutdown();
        }

        // 3. Dedicated server with agentEnabled=false: drains to diagRing + stderr, never queues client notices.
        MockBackend bSrv = new MockBackend();
        HostCoreRuntime rtSrv = new HostCoreRuntime(bSrv, dir.resolve("ded-srv"), HostAbi.MC_26_4_1, true, false, true);
        try {
            bSrv.onInit = () -> rtSrv.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                HostDiagRing.Severity.ERROR, 0, "MOD_SDK_MISMATCH", msgLp));
            ByteArrayOutputStream srvErr = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(srvErr, true, StandardCharsets.UTF_8));
            try {
                check(rtSrv.init(0L), "i254-srv: init succeeds");
                rtSrv.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, -1, "MOD_LOAD_FAILED", msgBroken));
                rtSrv.onServerTick();
            } finally {
                System.setErr(prevErr);
            }
            String srvErrText = srvErr.toString(StandardCharsets.UTF_8);
            checkEq(1, countOccurrences(srvErrText, "[Marrow ERROR] MOD_SDK_MISMATCH: " + msgLp),
                "i254-srv: init MOD_SDK_MISMATCH echoed once: " + srvErrText);
            checkEq(1, countOccurrences(srvErrText, "[Marrow ERROR] MOD_LOAD_FAILED: " + msgBroken),
                "i254-srv: tick MOD_LOAD_FAILED echoed once: " + srvErrText);
            check(!rtSrv.hasPendingLoadFailureNotices(), "i254-srv: dedicated server skips client notices");
            check(rtSrv.drainPendingLoadFailureNotices().isEmpty(), "i254-srv: drain returns empty");
        } finally {
            System.setErr(prevErr);
            rtSrv.shutdown();
        }
    }

    private static void testIssue342ShaderZipErrorDiagnostics(Path tmp) throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("i342"));
        String lowerMsg = "photon-v1-4: core pass 'deferred' failed to lower: "
            + "unsupported interface variable type CloudsParameters on clouds_params";
        String ctrlRaw = "bad-pack: line1 \r\n line2\t\u001b[31mred\u0000mid\u007fend\u0085nel\u2028ls\u2029ps\r\n";
        String ctrlClean = "bad-pack: line1 line2 [31mred mid end nel ls ps";
        String noPackMsg = "zip pack index 1099 out of range (discovered 1)";
        String missingMsg = "DoesNotExist.zip: shaderpack not found: DoesNotExist.zip";
        String oversized = "huge-pack: " + "x".repeat(900);

        // 1. Client with agentEnabled=false (-Dmarrow.agent=false): init, onFrameBegin, and onClientTick
        //    drain SHADER_ZIP_ERROR into diagnostics() and print a single sanitized [bloodstream-zip] ERROR
        //    line to stderr with no [Marrow ERROR] duplicate and no repeated-record spam.
        MockBackend bOff = new MockBackend();
        bOff.hooksMask = HostAbi.HOOK_FRAME_BEGIN;
        HostCoreRuntime rtOff = new HostCoreRuntime(
            bOff, dir.resolve("client-no-agent"), HostAbi.MC_26_4_1, true, false, false);
        java.io.PrintStream prevErr = System.err;
        try {
            bOff.onInit = () -> {
                rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, -1, HostCoreRuntime.DIAG_SHADER_ZIP_ERROR, lowerMsg));
                rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, -1, HostCoreRuntime.DIAG_SHADER_ZIP_ERROR, lowerMsg));
            };
            ByteArrayOutputStream initBuf = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(initBuf, true, StandardCharsets.UTF_8));
            try {
                check(rtOff.init(0L), "i342: init succeeds with agentEnabled=false");
            } finally {
                System.setErr(prevErr);
            }
            String initErr = initBuf.toString(StandardCharsets.UTF_8);
            checkEq(1, countDiag(rtOff.diagnostics(), "SHADER_ZIP_ERROR"), "i342: init records 1, drops dup");
            check(hasDiag(rtOff.diagnostics(), HostDiagRing.Severity.ERROR, "SHADER_ZIP_ERROR"),
                "i342: SHADER_ZIP_ERROR severity ERROR");
            checkEq(1, countOccurrences(initErr, "[bloodstream-zip] ERROR " + lowerMsg),
                "i342: init prints [bloodstream-zip] ERROR once: " + initErr);
            checkEq(0, countOccurrences(initErr, "[Marrow ERROR]"),
                "i342: no redundant [Marrow ERROR] line: " + initErr);
            check(!bOff.configs.containsKey(HostCoreRuntime.CFG_HOST_DIAG),
                "i342: host.diag not pushed when agentEnabled=false");
            check(!rtOff.hasPendingLoadFailureNotices(),
                "i342: shader zip error does not queue mod load failure notice");

            // Frame 1: HOOK_FRAME_BEGIN pushes a message with CR/LF and control chars; drained immediately.
            bOff.onDispatch = () -> {
                rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, -1, "SHADER_ZIP_ERROR", ctrlRaw));
                // Same error after sanitization is also deduplicated.
                rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.ERROR, -1, "SHADER_ZIP_ERROR", ctrlClean));
            };
            ByteArrayOutputStream frameBuf = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(frameBuf, true, StandardCharsets.UTF_8));
            try {
                rtOff.onFrameBegin();
            } finally {
                System.setErr(prevErr);
                bOff.onDispatch = null;
            }
            String frameErr = frameBuf.toString(StandardCharsets.UTF_8);
            String expectedFrameLine = "[bloodstream-zip] ERROR " + ctrlClean;
            check(frameErr.equals(expectedFrameLine + System.lineSeparator()),
                "i342: onFrameBegin prints exactly one sanitized line, got: " + frameErr);
            checkEq(2, countDiag(rtOff.diagnostics(), "SHADER_ZIP_ERROR"),
                "i342: sanitized duplicate dropped in diagRing");

            // Client tick: empty-pack error, oversized error, and blank/control-only error.
            rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                HostDiagRing.Severity.ERROR, -1, "SHADER_ZIP_ERROR", noPackMsg));
            rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                HostDiagRing.Severity.ERROR, -1, "SHADER_ZIP_ERROR", oversized));
            rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                HostDiagRing.Severity.ERROR, -1, "SHADER_ZIP_ERROR", "\r\n\t  "));
            ByteArrayOutputStream tickBuf = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(tickBuf, true, StandardCharsets.UTF_8));
            try {
                rtOff.onClientTick();
            } finally {
                System.setErr(prevErr);
            }
            String tickErr = tickBuf.toString(StandardCharsets.UTF_8);
            String[] tickLines = tickErr.split("\\R");
            checkEq(3, tickLines.length, "i342: 3 single-line stderr records on tick: " + tickErr);
            check(tickLines[0].equals("[bloodstream-zip] ERROR " + noPackMsg),
                "i342: empty-pack format: " + tickLines[0]);
            String prefix = "[bloodstream-zip] ERROR ";
            check(tickLines[1].startsWith(prefix + "huge-pack: ")
                && tickLines[1].endsWith("...")
                && tickLines[1].length() == prefix.length() + 640,
                "i342: oversized message bounded to 640 chars: len=" + tickLines[1].length());
            check(tickLines[2].equals("[bloodstream-zip] ERROR unknown error"),
                "i342: blank/control-only becomes unknown error: " + tickLines[2]);
            checkEq(0, countOccurrences(tickErr, "[Marrow ERROR]"),
                "i342: no [Marrow ERROR] on tick: " + tickErr);

            // Surrogate-safe truncation and non-truncating trailing whitespace/newlines.
            String exact640 = "a".repeat(640);
            check(HostCoreRuntime.sanitizeShaderZipError(exact640 + "\r\n   ").equals(exact640),
                "i342: trailing CR/LF/spaces do not truncate exact 640-char message");
            String surr = "a".repeat(636) + "\uD83D\uDE00" + "zzzz";
            String surrOut = HostCoreRuntime.sanitizeShaderZipError(surr);
            check(surrOut.equals("a".repeat(636) + "..."),
                "i342: truncation does not split UTF-16 surrogate pair: " + surrOut);
        } finally {
            System.setErr(prevErr);
            rtOff.shutdown();
        }

        // 2. Client with agentEnabled=true: onFrameBegin drains SHADER_ZIP_ERROR and publishes host.diag.
        MockBackend bOn = new MockBackend();
        bOn.hooksMask = HostAbi.HOOK_FRAME_BEGIN;
        HostCoreRuntime rtOn = new HostCoreRuntime(
            bOn, dir.resolve("client-agent"), HostAbi.MC_26_4_1, true, true, false);
        try {
            check(rtOn.init(0L), "i342-on: init succeeds");
            rtOn.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                HostDiagRing.Severity.ERROR, -1, "SHADER_ZIP_ERROR", missingMsg));
            ByteArrayOutputStream onBuf = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(onBuf, true, StandardCharsets.UTF_8));
            try {
                rtOn.onFrameBegin();
            } finally {
                System.setErr(prevErr);
            }
            String onErr = onBuf.toString(StandardCharsets.UTF_8);
            checkEq(1, countOccurrences(onErr, "[bloodstream-zip] ERROR " + missingMsg),
                "i342-on: echoed once on frame begin: " + onErr);
            checkEq(0, countOccurrences(onErr, "[Marrow ERROR]"),
                "i342-on: no [Marrow ERROR] duplicate: " + onErr);
            String hostDiag = String.valueOf(bOn.configs.get(HostCoreRuntime.CFG_HOST_DIAG));
            check(hostDiag.contains("\"SHADER_ZIP_ERROR\"") && hostDiag.contains(missingMsg),
                "i342-on: host.diag published immediately: " + hostDiag);
        } finally {
            System.setErr(prevErr);
            rtOn.shutdown();
        }

        // 3. Dedicated server with agentEnabled=false: drains safely without client notices.
        MockBackend bSrv = new MockBackend();
        HostCoreRuntime rtSrv = new HostCoreRuntime(
            bSrv, dir.resolve("ded-srv"), HostAbi.MC_26_4_1, true, false, true);
        try {
            check(rtSrv.init(0L), "i342-srv: init succeeds");
            rtSrv.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                HostDiagRing.Severity.ERROR, -1, "SHADER_ZIP_ERROR", noPackMsg));
            ByteArrayOutputStream srvBuf = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(srvBuf, true, StandardCharsets.UTF_8));
            try {
                rtSrv.onServerTick();
            } finally {
                System.setErr(prevErr);
            }
            String srvErr = srvBuf.toString(StandardCharsets.UTF_8);
            checkEq(1, countOccurrences(srvErr, "[bloodstream-zip] ERROR " + noPackMsg),
                "i342-srv: echoed once on server tick: " + srvErr);
            check(!rtSrv.hasPendingLoadFailureNotices(), "i342-srv: no client notices queued");
        } finally {
            System.setErr(prevErr);
            rtSrv.shutdown();
        }

        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i342: ABI_SCHEMA_HASH preserved");
    }

    private static void testIssue470ChunkMirrorMaxSectionsAndOverflow(Path tmp) throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("i470"));
        String prevProp = System.getProperty(ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS);
        java.io.PrintStream origErr = System.err;
        try {
            System.clearProperty(ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS);

            // 1. Defaults: 131,072 on client, 524,288 on dedicated server, forwarded before backend.init().
            for (boolean isServer : new boolean[] { false, true }) {
                int expected = isServer
                    ? ChunkIngestQueue.DEFAULT_SERVER_MAX_MIRROR_SECTIONS
                    : ChunkIngestQueue.DEFAULT_MAX_MIRROR_SECTIONS;
                MockBackend b = new MockBackend();
                final String[] seenAtInit = new String[1];
                b.onInit = () -> seenAtInit[0] = b.configs.get(HostCoreRuntime.CFG_CHUNK_MIRROR_MAX_SECTIONS);
                HostCoreRuntime rt = new HostCoreRuntime(
                    b, dir.resolve(isServer ? "def-srv" : "def-cli"), HostAbi.MC_26_4_1, true, false, isServer);
                try {
                    checkEq(expected, rt.chunkMirrorMaxSections(), "i470: default cap server=" + isServer);
                    check(rt.init(0L), "i470: init succeeds server=" + isServer);
                    checkEq(Integer.toString(expected), seenAtInit[0],
                        "i470: default forwarded before backend.init server=" + isServer);
                    checkEq(0, countDiag(rt.diagnostics(), "IGNORED_PROPERTY"), "i470: no IGNORED_PROPERTY");
                } finally {
                    rt.shutdown();
                }
            }

            // 2. -Dmarrow.chunk_mirror.max_sections forwarded before backend.init() without forwardSystemProperties().
            System.setProperty(ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS, " 262144 ");
            MockBackend bSys = new MockBackend();
            final String[] seenSys = new String[1];
            bSys.onInit = () -> seenSys[0] = bSys.configs.get(HostCoreRuntime.CFG_CHUNK_MIRROR_MAX_SECTIONS);
            HostCoreRuntime rtSys = new HostCoreRuntime(
                bSys, dir.resolve("sys-prop"), HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rtSys.init(0L), "i470: sys-prop init succeeds");
                checkEq(262_144, rtSys.chunkMirrorMaxSections(), "i470: sys-prop updates runtime budget");
                checkEq("262144", seenSys[0], "i470: sys-prop forwarded before backend.init");
                checkEq(0, countDiag(rtSys.diagnostics(), "IGNORED_PROPERTY"), "i470: sys-prop no IGNORED_PROPERTY");
            } finally {
                rtSys.shutdown();
            }

            // 3. Explicit forwardSystemProperties(props) wins over System.getProperty and accepts exact bounds.
            String[][] valids = new String[][] {
                { "1024", "1024" },
                { " 300000 ", "300000" },
                { "2097152", "2097152" }
            };
            for (int i = 0; i < valids.length; i++) {
                MockBackend b = new MockBackend();
                final String[] seen = new String[1];
                b.onInit = () -> seen[0] = b.configs.get(HostCoreRuntime.CFG_CHUNK_MIRROR_MAX_SECTIONS);
                HostCoreRuntime rt = new HostCoreRuntime(
                    b, dir.resolve("valid-" + i), HostAbi.MC_26_4_1, true, false, true);
                try {
                    java.util.Properties p = new java.util.Properties();
                    p.setProperty(ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS, valids[i][0]);
                    rt.forwardSystemProperties(p);
                    checkEq(valids[i][1], b.configs.get(HostCoreRuntime.CFG_CHUNK_MIRROR_MAX_SECTIONS),
                        "i470: forwarded valid " + valids[i][0]);
                    checkEq(Integer.parseInt(valids[i][1]), rt.chunkMirrorMaxSections(),
                        "i470: runtime budget matches " + valids[i][0]);
                    check(rt.init(0L), "i470: valid init " + i);
                    checkEq(valids[i][1], seen[0], "i470: explicit value preserved across init " + i);
                    checkEq(0, countDiag(rt.diagnostics(), "IGNORED_PROPERTY"), "i470: valid no IGNORED_PROPERTY");
                    checkEq(0, countDiag(rt.diagnostics(), "CONFIG_BAD_CHUNK_MIRROR_MAX_SECTIONS"),
                        "i470: valid no CONFIG_BAD_CHUNK_MIRROR_MAX_SECTIONS");
                } finally {
                    rt.shutdown();
                }
            }
            System.clearProperty(ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS);

            // 4. Invalid and out-of-range values are rejected once (no IGNORED_PROPERTY, default forwarded on init).
            String[] bads = new String[] {
                "", "   ", "-1", "+1024", "0", "1023", "2097153", "999999999999", "abc", "2048a"
            };
            for (int i = 0; i < bads.length; i++) {
                System.setProperty(ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS, bads[i]);
                MockBackend b = new MockBackend();
                final String[] seen = new String[1];
                b.onInit = () -> seen[0] = b.configs.get(HostCoreRuntime.CFG_CHUNK_MIRROR_MAX_SECTIONS);
                HostCoreRuntime rt = new HostCoreRuntime(
                    b, dir.resolve("bad-" + i), HostAbi.MC_26_4_1, true, false, true);
                ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
                System.setErr(new java.io.PrintStream(errBuf, true, StandardCharsets.UTF_8));
                try {
                    java.util.Properties p = new java.util.Properties();
                    p.setProperty(ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS, bads[i]);
                    rt.forwardSystemProperties(p);
                    check(!b.configs.containsKey(HostCoreRuntime.CFG_CHUNK_MIRROR_MAX_SECTIONS),
                        "i470: invalid value not forwarded: " + bads[i]);
                    checkEq(ChunkIngestQueue.DEFAULT_SERVER_MAX_MIRROR_SECTIONS, rt.chunkMirrorMaxSections(),
                        "i470: default kept on invalid: " + bads[i]);
                    check(rt.init(0L), "i470: init still succeeds after invalid " + i);
                    checkEq("524288", seen[0], "i470: default forwarded on init after invalid " + i);
                } finally {
                    System.setErr(origErr);
                    rt.shutdown();
                    System.clearProperty(ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS);
                }
                String errText = errBuf.toString(StandardCharsets.UTF_8);
                checkEq(1, countDiag(rt.diagnostics(), "CONFIG_BAD_CHUNK_MIRROR_MAX_SECTIONS"),
                    "i470: single CONFIG_BAD_CHUNK_MIRROR_MAX_SECTIONS for " + bads[i]);
                checkEq(1, countOccurrences(errText, "CONFIG_BAD_CHUNK_MIRROR_MAX_SECTIONS"),
                    "i470: single stderr line for " + bads[i] + ": " + errText);
                checkEq(0, countDiag(rt.diagnostics(), "IGNORED_PROPERTY"),
                    "i470: no IGNORED_PROPERTY for invalid " + bads[i]);
            }

            // 5. Typo in marrow.chunk_mirror.* emits IGNORED_PROPERTY and is not forwarded.
            MockBackend bTypo = new MockBackend();
            HostCoreRuntime rtTypo = new HostCoreRuntime(
                bTypo, dir.resolve("typo"), HostAbi.MC_26_4_1, true, false, false);
            ByteArrayOutputStream typoErr = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(typoErr, true, StandardCharsets.UTF_8));
            try {
                java.util.Properties p = new java.util.Properties();
                p.setProperty("marrow.chunk_mirror.max_section", "262144");
                rtTypo.forwardSystemProperties(p);
                check(!bTypo.configs.containsKey("chunk_mirror.max_section"), "i470: typo not forwarded");
                checkEq(1, countDiag(rtTypo.diagnostics(), "IGNORED_PROPERTY"), "i470: typo triggers IGNORED_PROPERTY");
            } finally {
                System.setErr(origErr);
                rtTypo.shutdown();
            }

            // 6. ChunkIngestQueue.OverflowTracker: edge-triggered start + quiet burst + recovery summary + resets.
            HostDiagRing diag = new HostDiagRing(64, 0L);
            ChunkIngestQueue.OverflowTracker tracker = new ChunkIngestQueue.OverflowTracker();
            check(!tracker.observe(524_288, 100, 0, 0L, 0L, diag), "i470-ot: idle");
            // Burst-only deferred columns (no eviction or budget-deferral event) do not trigger CHUNK_MIRROR_FULL.
            check(!tracker.observe(524_288, 100, 12, 0L, 0L, diag), "i470-ot: pending-burst only stays idle");
            checkEq(0, countDiag(diag, ChunkIngestQueue.DIAG_CHUNK_MIRROR_FULL), "i470-ot: 0 diags while idle");

            // Episode 1 starts: 1 warning with actual budget (524288).
            check(tracker.observe(524_288, 524_288, 3, 2L, 1L, diag), "i470-ot: ep1 starts");
            checkEq(1, countDiag(diag, ChunkIngestQueue.DIAG_CHUNK_MIRROR_FULL), "i470-ot: 1 start diag");
            String startMsg = diag.snapshot().get(0).message();
            check(startMsg.contains("524288-section budget") && startMsg.contains("force-loaded last")
                && startMsg.contains("-Dmarrow.chunk_mirror.max_sections"), "i470-ot: start msg: " + startMsg);

            // 200 more drains with rising evictions/deferrals stay completely silent.
            for (int d = 1; d <= 200; d++) {
                check(tracker.observe(524_288, 524_288, d, 2L + d * 10L, 1L + d * 5L, diag), "i470-ot: ep1 active");
            }
            // Steady drain with no new events but deferred columns still held stays silent and active.
            check(tracker.observe(524_288, 524_288, 1, 2002L, 1001L, diag), "i470-ot: ep1 held");
            checkEq(1, countDiag(diag, ChunkIngestQueue.DIAG_CHUNK_MIRROR_FULL), "i470-ot: no spam during burst");
            checkEq(200, tracker.peakDeferredColumns(), "i470-ot: peak deferred tracked");
            checkEq(202L, tracker.overflowDrains(), "i470-ot: overflow drains tracked");

            // Recovery once deferredColumns == 0 and no new events.
            check(!tracker.observe(524_288, 400_000, 0, 2002L, 1001L, diag), "i470-ot: ep1 recovers");
            checkEq(2, countDiag(diag, ChunkIngestQueue.DIAG_CHUNK_MIRROR_FULL), "i470-ot: 1 recovery diag");
            String recMsg = diag.snapshot().get(1).message();
            check(recMsg.contains("Chunk mirror recovered: 400000/524288")
                && recMsg.contains("episodeEvictedColumns=2002")
                && recMsg.contains("episodeDeferredColumns=1001")
                && recMsg.contains("peakDeferredColumns=200")
                && recMsg.contains("overflowDrains=202"), "i470-ot: recovery msg: " + recMsg);
            check(!tracker.observe(524_288, 400_000, 0, 2002L, 1001L, diag), "i470-ot: stays idle");
            checkEq(2, countDiag(diag, ChunkIngestQueue.DIAG_CHUNK_MIRROR_FULL), "i470-ot: no repeat recovery");

            // Episode 2 reports only its own delta.
            check(tracker.observe(524_288, 524_288, 4, 2005L, 1002L, diag), "i470-ot: ep2 starts");
            check(!tracker.observe(524_288, 500_000, 0, 2005L, 1002L, diag), "i470-ot: ep2 recovers");
            checkEq(4, countDiag(diag, ChunkIngestQueue.DIAG_CHUNK_MIRROR_FULL), "i470-ot: ep2 start+recovery");
            String rec2 = diag.snapshot().get(3).message();
            check(rec2.contains("episodeEvictedColumns=3") && rec2.contains("episodeDeferredColumns=1")
                && rec2.contains("totalEvictedColumns=2005"), "i470-ot: ep2 delta msg: " + rec2);

            // reset() clears active episode silently without emitting recovery.
            check(tracker.observe(524_288, 524_288, 2, 2006L, 1002L, diag), "i470-ot: ep3 starts");
            tracker.reset();
            check(!tracker.isOverflowing() && tracker.peakDeferredColumns() == 0 && tracker.overflowDrains() == 0L,
                "i470-ot: reset clears state");
            check(!tracker.observe(524_288, 0, 0, 0L, 0L, diag), "i470-ot: idle after reset");
            checkEq(5, countDiag(diag, ChunkIngestQueue.DIAG_CHUNK_MIRROR_FULL), "i470-ot: no recovery on reset");

            // resetEpisode(queue) clears active episode silently without re-triggering on prior cumulative counts.
            ChunkIngestQueue q = new ChunkIngestQueue(16, 16, 2);
            NativeBackend nb = NativeBackend.create();
            OffHeapRegion ring = ChunkIngestBridge.allocateRing(nb, 16_384L);
            ChunkIngestBridge.SectionEncoder enc = new ChunkIngestBridge.SectionEncoder();
            q.enqueueColumnLoad(0, 0, 0, 0, 1);
            q.enqueueColumnLoad(0, 10, 0, 0, 1);
            q.drain(ring, 16, 16, List.of(), (r, d, sx, sy, sz, g, pe) ->
                enc.writeUniformIfFits(r, d, sx, sy, sz, g, pe, 1, 15, 0, null, null, null)
                    ? ChunkIngestQueue.WriteOutcome.WRITTEN
                    : ChunkIngestQueue.WriteOutcome.RING_FULL);
            check(tracker.observe(q, diag), "i470-ot: queue ep starts");
            q.unloadAllTracked();
            tracker.resetEpisode(q);
            check(!tracker.isOverflowing(), "i470-ot: resetEpisode clears overflowing");
            check(!tracker.observe(q, diag), "i470-ot: resetEpisode does not re-trigger on old counters");
            checkEq(6, countDiag(diag, ChunkIngestQueue.DIAG_CHUNK_MIRROR_FULL), "i470-ot: no spurious diag");
        } finally {
            System.setErr(origErr);
            if (prevProp != null) {
                System.setProperty(ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS, prevProp);
            } else {
                System.clearProperty(ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS);
            }
        }
    }

    private static void testIssue354ModLogsAndHostWarnOutput(Path tmp) throws Exception {
        Path dir = Files.createDirectories(tmp.resolve("i354"));
        java.io.PrintStream prevOut = System.out;
        java.io.PrintStream prevErr = System.err;
        String prevLevel = System.getProperty(HostDiagRing.PROP_LOG_LEVEL);
        try {
            System.clearProperty(HostDiagRing.PROP_LOG_LEVEL);

            // 1. Client + integrated server with agentEnabled=false (-Dmarrow.agent=false):
            //    init, onClientTick, onServerTick, onFrameBegin, and shutdown all drain MOD_LOG
            //    without polluting or evicting HostDiagRing (capacity 2).
            MockBackend bOff = new MockBackend();
            HostDiagRing tinyDiag = new HostDiagRing(2, 5_000L);
            HostCoreRuntime rtOff = new HostCoreRuntime(
                bOff, dir.resolve("client-no-agent"), HostAbi.MC_26_4_1, true, false, false,
                65_536L, 65_536L, 16_384L, tinyDiag);
            try {
                bOff.onInit = () -> {
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.INFO, -1, HostCoreRuntime.DIAG_MOD_LOG, "logprobe\tLGP init info"));
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.WARN, -1, HostCoreRuntime.DIAG_MOD_LOG, "logprobe\tLGP init warn"));
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.ERROR, -1, HostCoreRuntime.DIAG_MOD_LOG, "logprobe\tLGP init error"));
                };
                ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
                ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
                System.setOut(new java.io.PrintStream(outBuf, true, StandardCharsets.UTF_8));
                System.setErr(new java.io.PrintStream(errBuf, true, StandardCharsets.UTF_8));
                try {
                    check(rtOff.init(0L), "i354: init succeeds with agentEnabled=false");
                    tinyDiag.warn("ENTITY_MOUNT_FAIL", "vehicle not found");
                    tinyDiag.error("MOD_SDK_MISMATCH", "needs newer SDK");
                    long recBefore = tinyDiag.totalRecorded();

                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.INFO, -1, "MOD_LOG", "logprobe\tLGP client info"));
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.WARN, -1, "MOD_LOG", "logprobe\tLGP client warn"));
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.ERROR, -1, "MOD_LOG", "logprobe\tLGP client error"));
                    rtOff.onClientTick();

                    // Integrated server tick drains immediately without waiting for onClientTick.
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.INFO, -1, "MOD_LOG", "logprobe\tLGP server info"));
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.WARN, -1, "MOD_LOG", "logprobe\tLGP server warn"));
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.ERROR, -1, "MOD_LOG", "logprobe\tLGP server error"));
                    rtOff.onServerTick();

                    // onFrameBegin drains too, plus sanitization, truncation, blank skip, and spoof attempts.
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.ERROR, -1, "MOD_LOG",
                        "evil]\r\n[bloodstream-zip\tline1\r\n[bloodstream-zip] ERROR fake\t\u001b[31m\u0000\u007f\u0085\u2028\u2029end"));
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.INFO, -1, "MOD_LOG", "   \t  \r\n\t "));
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.INFO, -1, "MOD_LOG", "no-tab-payload"));
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.INFO, -1, "MOD_LOG", "   \tblank-id"));
                    String longId = "a".repeat(100);
                    String longMsg = "x".repeat(1500);
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.WARN, -1, "MOD_LOG", longId + "\t" + longMsg));
                    rtOff.onFrameBegin();

                    // MOD_LOG never touches or evicts HostDiagRing entries.
                    checkEq(recBefore, tinyDiag.totalRecorded(), "i354: MOD_LOG does not increment totalRecorded");
                    checkEq(0, countDiag(tinyDiag, "MOD_LOG"), "i354: MOD_LOG not stored in HostDiagRing");
                    check(hasDiag(tinyDiag, HostDiagRing.Severity.WARN, "ENTITY_MOUNT_FAIL"),
                        "i354: ENTITY_MOUNT_FAIL not evicted by MOD_LOG");
                    check(hasDiag(tinyDiag, HostDiagRing.Severity.ERROR, "MOD_SDK_MISMATCH"),
                        "i354: MOD_SDK_MISMATCH not evicted by MOD_LOG");

                    // Shutdown drains remaining MOD_LOG.
                    rtOff.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.INFO, -1, "MOD_LOG", "logprobe\tLGP shutdown info"));
                    rtOff.shutdown();
                } finally {
                    System.setOut(prevOut);
                    System.setErr(prevErr);
                }
                String outText = outBuf.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
                String errText = errBuf.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");

                checkEq(1, countOccurrences(outText, "[Marrow/logprobe INFO] LGP init info\n"), "i354: init info");
                checkEq(1, countOccurrences(errText, "[Marrow/logprobe WARN] LGP init warn\n"), "i354: init warn");
                checkEq(1, countOccurrences(errText, "[Marrow/logprobe ERROR] LGP init error\n"), "i354: init error");
                checkEq(1, countOccurrences(outText, "[Marrow/logprobe INFO] LGP client info\n"), "i354: client info");
                checkEq(1, countOccurrences(errText, "[Marrow/logprobe WARN] LGP client warn\n"), "i354: client warn");
                checkEq(1, countOccurrences(errText, "[Marrow/logprobe ERROR] LGP client error\n"), "i354: client error");
                checkEq(1, countOccurrences(outText, "[Marrow/logprobe INFO] LGP server info\n"), "i354: server info");
                checkEq(1, countOccurrences(errText, "[Marrow/logprobe WARN] LGP server warn\n"), "i354: server warn");
                checkEq(1, countOccurrences(errText, "[Marrow/logprobe ERROR] LGP server error\n"), "i354: server error");
                checkEq(1, countOccurrences(outText, "[Marrow/logprobe INFO] LGP shutdown info\n"), "i354: shutdown info");
                checkEq(1, countOccurrences(errText, "[Marrow WARN] ENTITY_MOUNT_FAIL: vehicle not found\n"),
                    "i354: host WARN echoed");
                checkEq(1, countOccurrences(outText, "[Marrow/unknown INFO] no-tab-payload\n"), "i354: missing tab");
                checkEq(1, countOccurrences(outText, "[Marrow/unknown INFO] blank-id\n"), "i354: blank mod_id");
                checkEq(1, countOccurrences(errText,
                    "[Marrow/evil____bloodstream-zip ERROR] line1 [bloodstream-zip] ERROR fake [31m end\n"),
                    "i354: sanitized control chars and mod_id: " + errText);
                String expectedLongPrefix = "[Marrow/" + "a".repeat(HostCoreRuntime.MAX_MOD_LOG_ID_CHARS) + " WARN] ";
                String expectedLongLine = expectedLongPrefix + "x".repeat(HostCoreRuntime.MAX_MOD_LOG_CHARS - 3) + "...\n";
                checkEq(1, countOccurrences(errText, expectedLongLine), "i354: bounded id and 1024-char msg");

                // No line in stdout or stderr may start with [bloodstream-zip], and no blank-only MOD_LOG line.
                for (String ln : (outText + errText).split("\n")) {
                    if (ln.isEmpty()) {
                        continue;
                    }
                    check(!ln.startsWith("[bloodstream-zip]"), "i354: cannot spoof [bloodstream-zip]: " + ln);
                    check(!ln.equals("[Marrow/unknown INFO] "), "i354: blank MOD_LOG skipped");
                    check(ln.indexOf('\r') < 0 && ln.indexOf('\u001b') < 0
                        && ln.indexOf('\u2028') < 0 && ln.indexOf('\u2029') < 0,
                        "i354: no control chars in emitted line");
                }
            } finally {
                rtOff.shutdown();
            }

            // 2. Dedicated server + -Dmarrow.log.level filtering (info/warn/error/off/invalid).
            MockBackend bSrv = new MockBackend();
            HostCoreRuntime rtSrv = new HostCoreRuntime(
                bSrv, dir.resolve("ded-srv"), HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rtSrv.init(0L), "i354-srv: init succeeds");
                String[] levels = new String[] { null, " WARN ", "Error", "OFF", "bogus" };
                boolean[][] expect = new boolean[][] {
                    { true,  true,  true,  true  }, // default -> info (mod I/W/E, host W)
                    { false, true,  true,  true  }, // warn
                    { false, false, true,  false }, // error
                    { false, false, false, false }, // off
                    { true,  true,  true,  true  }, // invalid -> info
                };
                for (int i = 0; i < levels.length; i++) {
                    if (levels[i] == null) {
                        System.clearProperty(HostDiagRing.PROP_LOG_LEVEL);
                    } else {
                        System.setProperty(HostDiagRing.PROP_LOG_LEVEL, levels[i]);
                    }
                    rtSrv.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.INFO, -1, "MOD_LOG", "srvmod\ti-" + i));
                    rtSrv.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.WARN, -1, "MOD_LOG", "srvmod\tw-" + i));
                    rtSrv.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.ERROR, -1, "MOD_LOG", "srvmod\te-" + i));
                    ByteArrayOutputStream ob = new ByteArrayOutputStream();
                    ByteArrayOutputStream eb = new ByteArrayOutputStream();
                    System.setOut(new java.io.PrintStream(ob, true, StandardCharsets.UTF_8));
                    System.setErr(new java.io.PrintStream(eb, true, StandardCharsets.UTF_8));
                    try {
                        rtSrv.onServerTick();
                        rtSrv.diagnostics().warn("LVL_WARN_" + i, "hw-" + i);
                        if ("OFF".equals(levels[i])) {
                            rtSrv.diagnostics().error("LVL_ERR_OFF", "critical stays visible");
                        }
                    } finally {
                        System.setOut(prevOut);
                        System.setErr(prevErr);
                    }
                    String ot = ob.toString(StandardCharsets.UTF_8);
                    String et = eb.toString(StandardCharsets.UTF_8);
                    checkEq(expect[i][0] ? 1 : 0, countOccurrences(ot, "[Marrow/srvmod INFO] i-" + i),
                        "i354-lvl[" + levels[i] + "] info");
                    checkEq(expect[i][1] ? 1 : 0, countOccurrences(et, "[Marrow/srvmod WARN] w-" + i),
                        "i354-lvl[" + levels[i] + "] warn");
                    checkEq(expect[i][2] ? 1 : 0, countOccurrences(et, "[Marrow/srvmod ERROR] e-" + i),
                        "i354-lvl[" + levels[i] + "] error");
                    checkEq(expect[i][3] ? 1 : 0, countOccurrences(et, "[Marrow WARN] LVL_WARN_" + i + ": hw-" + i),
                        "i354-lvl[" + levels[i] + "] host warn");
                    if ("OFF".equals(levels[i])) {
                        checkEq(1, countOccurrences(et, "[Marrow ERROR] LVL_ERR_OFF: critical stays visible"),
                            "i354-lvl[OFF] host ERROR stays visible");
                    }
                }
                System.clearProperty(HostDiagRing.PROP_LOG_LEVEL);

                // marrow.log.level is forwarded normalized (no IGNORED_PROPERTY); typo warns once (no dup).
                java.util.Properties props = new java.util.Properties();
                props.setProperty("marrow.log.level", " WARN ");
                props.setProperty("marrow.log.levle", "warn");
                ByteArrayOutputStream pb = new ByteArrayOutputStream();
                System.setErr(new java.io.PrintStream(pb, true, StandardCharsets.UTF_8));
                try {
                    rtSrv.forwardSystemProperties(props);
                } finally {
                    System.setErr(prevErr);
                }
                String pt = pb.toString(StandardCharsets.UTF_8);
                checkEq("warn", bSrv.configs.get("log.level"), "i354: marrow.log.level forwarded normalized");
                check(!bSrv.configs.containsKey("log.levle"), "i354: marrow.log.levle typo not forwarded");
                check(!pt.contains("marrow.log.level"), "i354: marrow.log.level does not trigger IGNORED_PROPERTY");
                checkEq(1, countOccurrences(pt, "IGNORED_PROPERTY"),
                    "i354: IGNORED_PROPERTY printed once without duplicate: " + pt);

                // Invalid and other valid values normalize cleanly to info/error/off.
                for (String[] pair : new String[][] { { "Error", "error" }, { "OFF", "off" }, { "bogus", "info" } }) {
                    java.util.Properties np = new java.util.Properties();
                    np.setProperty("marrow.log.level", pair[0]);
                    rtSrv.forwardSystemProperties(np);
                    checkEq(pair[1], bSrv.configs.get("log.level"), "i354: log.level normalized " + pair[0]);
                }

                // AGENT_PORT_FALLBACK keeps its single [Marrow] WARN: line with no [Marrow WARN] duplicate.
                rtSrv.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.WARN, -1, "AGENT_PORT_FALLBACK", "bound to 41234"));
                ByteArrayOutputStream fb = new ByteArrayOutputStream();
                System.setErr(new java.io.PrintStream(fb, true, StandardCharsets.UTF_8));
                try {
                    rtSrv.onServerTick();
                } finally {
                    System.setErr(prevErr);
                }
                String ft = fb.toString(StandardCharsets.UTF_8);
                checkEq(1, countOccurrences(ft, "[Marrow] WARN: AGENT_PORT_FALLBACK: bound to 41234"),
                    "i354: AGENT_PORT_FALLBACK single line: " + ft);
                checkEq(0, countOccurrences(ft, "[Marrow WARN] AGENT_PORT_FALLBACK"),
                    "i354: no duplicate [Marrow WARN] AGENT_PORT_FALLBACK: " + ft);
            } finally {
                rtSrv.shutdown();
            }

            // 3. #343 asset reload log scanner cannot be spoofed by MOD_LOG or redirected STDOUT/STDERR lines.
            String spoofLog =
                "[12:00:00] [Render thread/INFO]: [STDERR]: [Marrow/evil ERROR] Failed to load model devprobe:models/block/cube.json\n"
                + "[12:00:00] [Render thread/ERROR]: [STDERR]: [Marrow/evil ERROR] Failed to load model devprobe:models/block/cube.json\n"
                + "[12:00:00] [Render thread/WARN]: [STDERR]: [Marrow/evil WARN] Invalid Ogg devprobe:sounds/boom.ogg\n"
                + "[12:00:00] [Render thread/WARN]: [STDOUT]: [Marrow/evil INFO] Invalid Ogg devprobe:sounds/boom.ogg\n"
                + "[12:00:00] [Render thread/WARN]: [STDERR]@.(HostCoreRuntime.java:1): [Marrow/evil WARN] Invalid Ogg devprobe:sounds/boom.ogg\n"
                + "[Marrow/evil ERROR] [x]: Failed to load model devprobe:models/block/cube.json\n"
                + "[Marrow WARN] [x]: Failed to load model devprobe:models/block/cube.json\n"
                + "[12:00:00] [Render thread/ERROR]: [Marrow/evil ERROR] Invalid Ogg devprobe:sounds/boom.ogg\n"
                + "[12:00:00] [Worker-Main-1/ERROR]: Failed to load model devprobe:models/block/real.json\n";
            java.util.TreeMap<String, String> hits = HostCoreRuntime.matchAssetReloadLogErrors(
                spoofLog,
                List.of(
                    "assets/devprobe/models/block/cube.json",
                    "assets/devprobe/sounds/boom.ogg",
                    "assets/devprobe/models/block/real.json"
                ),
                Map.of()
            );
            check(!hits.containsKey("assets/devprobe/models/block/cube.json"), "i354: scanner ignores spoofed model error");
            check(!hits.containsKey("assets/devprobe/sounds/boom.ogg"), "i354: scanner ignores spoofed ogg warning");
            check(hits.containsKey("assets/devprobe/models/block/real.json"), "i354: scanner still catches real vanilla error");

            // 4. HostDiagRing WARN per-code rate limiting, suppressed summary, sanitization, and bounded map.
            final long[] nowNs = new long[] { 1_000_000_000L };
            HostDiagRing ring = new HostDiagRing(64, 5_000L, () -> 1_000L, () -> nowNs[0]);
            ByteArrayOutputStream wb = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(wb, true, StandardCharsets.UTF_8));
            try {
                for (int i = 0; i < 12; i++) {
                    ring.warn("ENTITY_MOUNT_FAIL", "rider=" + i + "\r\n\u001b[31m");
                }
                ring.warn("OTHER_WARN", "independent");
                ring.recordWithoutEcho(HostDiagRing.Severity.WARN, "SILENT_WARN", -1, "must not echo");
                // Oversized warning is bounded to MAX_ECHO_WARN_CHARS.
                ring.warn("BIG_WARN", "w".repeat(1400));

                // Advance past 10 s window: summary for 7 suppressed + new warning.
                nowNs[0] += HostDiagRing.WARN_ECHO_WINDOW_NS;
                ring.warn("ENTITY_MOUNT_FAIL", "rider=after");

                // Singular suppressed summary (deduped duplicate inside 5 s window).
                ring.warn("ONE_WARN", "same");
                ring.warn("ONE_WARN", "same");
                nowNs[0] += HostDiagRing.WARN_ECHO_WINDOW_NS;
                ring.warn("ONE_WARN", "same");
            } finally {
                System.setErr(prevErr);
            }
            String wt = wb.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
            for (int i = 0; i < HostDiagRing.WARN_ECHO_MAX_PER_WINDOW; i++) {
                checkEq(1, countOccurrences(wt, "[Marrow WARN] ENTITY_MOUNT_FAIL: rider=" + i + " [31m\n"),
                    "i354-warn: emitted #" + i);
            }
            for (int i = HostDiagRing.WARN_ECHO_MAX_PER_WINDOW; i < 12; i++) {
                checkEq(0, countOccurrences(wt, "rider=" + i + " "), "i354-warn: suppressed #" + i);
            }
            checkEq(1, countOccurrences(wt, "[Marrow WARN] OTHER_WARN: independent\n"), "i354-warn: independent code");
            checkEq(0, countOccurrences(wt, "SILENT_WARN"), "i354-warn: recordWithoutEcho silent");
            checkEq(1, countOccurrences(wt,
                "[Marrow WARN] BIG_WARN: " + "w".repeat(HostDiagRing.MAX_ECHO_WARN_CHARS - 3) + "...\n"),
                "i354-warn: bounded to 1024 chars");
            checkEq(1, countOccurrences(wt,
                "[Marrow WARN] ENTITY_MOUNT_FAIL: (suppressed 7 warnings in the last 10s)\n"),
                "i354-warn: plural suppressed summary: " + wt);
            checkEq(1, countOccurrences(wt, "[Marrow WARN] ENTITY_MOUNT_FAIL: rider=after\n"),
                "i354-warn: post-rollover warning");
            checkEq(1, countOccurrences(wt,
                "[Marrow WARN] ONE_WARN: (suppressed 1 warning in the last 10s)\n"),
                "i354-warn: singular suppressed summary: " + wt);

            // Bounded warning echo map (never exceeds MAX_WARN_ECHO_CODES) and clear() resets it.
            ByteArrayOutputStream sink = new ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(sink, true, StandardCharsets.UTF_8));
            try {
                for (int i = 0; i < HostDiagRing.MAX_WARN_ECHO_CODES + 150; i++) {
                    ring.warn("CODE_" + i, "m");
                }
            } finally {
                System.setErr(prevErr);
            }
            checkEq(HostDiagRing.MAX_WARN_ECHO_CODES, ring.trackedWarnEchoCodeCount(),
                "i354-warn: tracked code map bounded");
            ring.clear();
            checkEq(0, ring.trackedWarnEchoCodeCount(), "i354-warn: clear resets tracked code map");

            // 5. init() forwards -Dmarrow.log.level before backend.init() (so on_init sees it),
            //    and does not overwrite an explicit forwardSystemProperties(props) value.
            System.setProperty(HostDiagRing.PROP_LOG_LEVEL, " WARN ");
            MockBackend bInitLvl = new MockBackend();
            final String[] seenAtInit = new String[1];
            bInitLvl.onInit = () -> seenAtInit[0] = bInitLvl.configs.get("log.level");
            HostCoreRuntime rtInitLvl = new HostCoreRuntime(
                bInitLvl, dir.resolve("init-lvl"), HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rtInitLvl.init(0L), "i354-init-lvl: init succeeds");
                checkEq("warn", seenAtInit[0], "i354-init-lvl: log.level forwarded before backend.init");
                checkEq(0, countDiag(rtInitLvl.diagnostics(), "IGNORED_PROPERTY"),
                    "i354-init-lvl: no IGNORED_PROPERTY");
            } finally {
                rtInitLvl.shutdown();
            }
            MockBackend bPreLvl = new MockBackend();
            final String[] seenPreInit = new String[1];
            bPreLvl.onInit = () -> seenPreInit[0] = bPreLvl.configs.get("log.level");
            HostCoreRuntime rtPreLvl = new HostCoreRuntime(
                bPreLvl, dir.resolve("pre-lvl"), HostAbi.MC_26_4_1, true, false, true);
            try {
                java.util.Properties preProps = new java.util.Properties();
                preProps.setProperty("marrow.log.level", "error");
                rtPreLvl.forwardSystemProperties(preProps);
                check(rtPreLvl.init(0L), "i354-pre-lvl: init succeeds");
                checkEq("error", seenPreInit[0], "i354-pre-lvl: explicit forwarded log.level preserved across init");
            } finally {
                rtPreLvl.shutdown();
                System.clearProperty(HostDiagRing.PROP_LOG_LEVEL);
            }

            // 6. HostDiagRing WARN rate limiter ignores hidden WARNs when log.level=error or off
            //    (no tracked slot, no budget consumed, no suppressed summary on rollover).
            for (String hiddenLvl : new String[] { "error", "off" }) {
                final long[] hNow = new long[] { 2_000_000_000L };
                HostDiagRing hRing = new HostDiagRing(64, 5_000L, () -> 1_000L, () -> hNow[0]);
                ByteArrayOutputStream hb = new ByteArrayOutputStream();
                System.setErr(new java.io.PrintStream(hb, true, StandardCharsets.UTF_8));
                try {
                    System.setProperty(HostDiagRing.PROP_LOG_LEVEL, hiddenLvl);
                    for (int i = 0; i < 20; i++) {
                        hRing.warn("HIDDEN_CODE", "h-" + i);
                    }
                    checkEq(0, hRing.trackedWarnEchoCodeCount(),
                        "i354-hidden[" + hiddenLvl + "]: hidden WARNs not tracked");
                    hNow[0] += HostDiagRing.WARN_ECHO_WINDOW_NS;
                    System.setProperty(HostDiagRing.PROP_LOG_LEVEL, "warn");
                    for (int i = 0; i < HostDiagRing.WARN_ECHO_MAX_PER_WINDOW; i++) {
                        hRing.warn("HIDDEN_CODE", "vis-" + i);
                    }
                    // Also check an existing WarnEchoState is untouched by hidden WARNs.
                    hRing.warn("ACTIVE_CODE", "first");
                    System.setProperty(HostDiagRing.PROP_LOG_LEVEL, hiddenLvl);
                    for (int i = 0; i < 20; i++) {
                        hRing.warn("ACTIVE_CODE", "skip-" + i);
                    }
                    System.setProperty(HostDiagRing.PROP_LOG_LEVEL, "warn");
                    for (int i = 1; i < HostDiagRing.WARN_ECHO_MAX_PER_WINDOW; i++) {
                        hRing.warn("ACTIVE_CODE", "rest-" + i);
                    }
                    hNow[0] += HostDiagRing.WARN_ECHO_WINDOW_NS;
                    hRing.warn("ACTIVE_CODE", "after");
                } finally {
                    System.setErr(prevErr);
                    System.clearProperty(HostDiagRing.PROP_LOG_LEVEL);
                }
                String ht = hb.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
                checkEq(0, countOccurrences(ht, "suppressed"),
                    "i354-hidden[" + hiddenLvl + "]: zero suppressed summaries: " + ht);
                checkEq(0, countOccurrences(ht, "h-"),
                    "i354-hidden[" + hiddenLvl + "]: hidden WARNs not printed");
                checkEq(0, countOccurrences(ht, "skip-"),
                    "i354-hidden[" + hiddenLvl + "]: hidden active-code WARNs not printed");
                for (int i = 0; i < HostDiagRing.WARN_ECHO_MAX_PER_WINDOW; i++) {
                    checkEq(1, countOccurrences(ht, "[Marrow WARN] HIDDEN_CODE: vis-" + i + "\n"),
                        "i354-hidden[" + hiddenLvl + "]: full budget vis-" + i);
                }
                for (int i = 1; i < HostDiagRing.WARN_ECHO_MAX_PER_WINDOW; i++) {
                    checkEq(1, countOccurrences(ht, "[Marrow WARN] ACTIVE_CODE: rest-" + i + "\n"),
                        "i354-hidden[" + hiddenLvl + "]: remaining budget rest-" + i);
                }
                checkEq(1, countOccurrences(ht, "[Marrow WARN] ACTIVE_CODE: after\n"),
                    "i354-hidden[" + hiddenLvl + "]: post-rollover active-code WARN");
            }

            // 7. Pre-bootstrap buffering: dedicated server on_init MOD_LOG and host WARN wait for
            //    Bootstrap.wrapStreams(), flush in FIFO order to wrapped streams, while host ERROR prints immediately.
            {
                ByteArrayOutputStream rawOutB = new ByteArrayOutputStream();
                ByteArrayOutputStream rawErrB = new ByteArrayOutputStream();
                ByteArrayOutputStream wrapOutB = new ByteArrayOutputStream();
                ByteArrayOutputStream wrapErrB = new ByteArrayOutputStream();
                java.io.PrintStream rawOut = new java.io.PrintStream(rawOutB, true, StandardCharsets.UTF_8);
                java.io.PrintStream rawErr = new java.io.PrintStream(rawErrB, true, StandardCharsets.UTF_8);
                java.io.PrintStream wrapOut = new java.io.PrintStream(wrapOutB, true, StandardCharsets.UTF_8);
                java.io.PrintStream wrapErr = new java.io.PrintStream(wrapErrB, true, StandardCharsets.UTF_8);
                MockBackend bBoot = new MockBackend();
                HostCoreRuntime rtBoot = new HostCoreRuntime(
                    bBoot, dir.resolve("pre-boot"), HostAbi.MC_26_4_1, true, false, true);
                bBoot.onInit = () -> {
                    rtBoot.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.INFO, -1, "MOD_LOG", "logprobe\tLGP init info"));
                    rtBoot.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.WARN, -1, "MOD_LOG", "logprobe\tLGP init warn"));
                    rtBoot.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.ERROR, -1, "MOD_LOG", "logprobe\tLGP init error"));
                };
                System.setOut(rawOut);
                System.setErr(rawErr);
                try {
                    rtBoot.beginPreBootstrapLogBuffering();
                    rtBoot.beginPreBootstrapLogBuffering(); // idempotent
                    check(rtBoot.ensureServerInitialized(), "i354-boot: ensureServerInitialized");
                    rtBoot.diagnostics().warn("PRE_BOOT_WARN", "before wrap");
                    rtBoot.diagnostics().error("PRE_BOOT_ERR", "immediate");

                    checkEq("", rawOutB.toString(StandardCharsets.UTF_8),
                        "i354-boot: raw stdout stays empty before wrapStreams");
                    String rawErrText = rawErrB.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
                    checkEq("[Marrow ERROR] PRE_BOOT_ERR: immediate\n", rawErrText,
                        "i354-boot: only host ERROR hits raw stderr before wrapStreams");
                    checkEq(4, rtBoot.diagnostics().bufferedPreBootstrapLogCount(),
                        "i354-boot: 3 MOD_LOG + 1 host WARN buffered");

                    // Simulate Bootstrap.wrapStreams() replacing stderr then stdout, then tail hook flushing.
                    System.setErr(wrapErr);
                    rtBoot.drainNativeDiag(); // only stderr replaced so far: must keep buffering
                    checkEq(4, rtBoot.diagnostics().bufferedPreBootstrapLogCount(),
                        "i354-boot: waits until both stdout and stderr are wrapped");
                    System.setOut(wrapOut);
                    rtBoot.flushPreBootstrapLogs();

                    checkEq(0, rtBoot.diagnostics().bufferedPreBootstrapLogCount(),
                        "i354-boot: buffer drained after flush");
                    checkEq("[Marrow/logprobe INFO] LGP init info\n",
                        wrapOutB.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"),
                        "i354-boot: on_init INFO flushed to wrapped stdout");
                    checkEq(
                        "[Marrow/logprobe WARN] LGP init warn\n"
                            + "[Marrow/logprobe ERROR] LGP init error\n"
                            + "[Marrow WARN] PRE_BOOT_WARN: before wrap\n",
                        wrapErrB.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"),
                        "i354-boot: on_init WARN/ERROR and host WARN flushed FIFO to wrapped stderr");

                    // Re-calling beginPreBootstrapLogBuffering() after flush is a no-op; new lines print directly.
                    rtBoot.beginPreBootstrapLogBuffering();
                    rtBoot.diagnostics().warn("POST_BOOT_WARN", "live");
                    checkEq(0, rtBoot.diagnostics().bufferedPreBootstrapLogCount(),
                        "i354-boot: post-flush begin is a no-op");
                    check(wrapErrB.toString(StandardCharsets.UTF_8).contains("[Marrow WARN] POST_BOOT_WARN: live"),
                        "i354-boot: post-flush WARN printed directly");
                    checkEq("", rawOutB.toString(StandardCharsets.UTF_8),
                        "i354-boot: raw stdout never received buffered INFO");
                } finally {
                    rtBoot.shutdown();
                    System.setOut(prevOut);
                    System.setErr(prevErr);
                }
            }

            // 8. Stream-identity auto-flush fallback when both streams change without explicit hook call.
            {
                ByteArrayOutputStream rawOutB = new ByteArrayOutputStream();
                ByteArrayOutputStream rawErrB = new ByteArrayOutputStream();
                ByteArrayOutputStream wrapOutB = new ByteArrayOutputStream();
                ByteArrayOutputStream wrapErrB = new ByteArrayOutputStream();
                MockBackend bAuto = new MockBackend();
                HostCoreRuntime rtAuto = new HostCoreRuntime(
                    bAuto, dir.resolve("auto-boot"), HostAbi.MC_26_4_1, true, false, true);
                System.setOut(new java.io.PrintStream(rawOutB, true, StandardCharsets.UTF_8));
                System.setErr(new java.io.PrintStream(rawErrB, true, StandardCharsets.UTF_8));
                try {
                    rtAuto.beginPreBootstrapLogBuffering();
                    check(rtAuto.init(0L), "i354-auto: init");
                    rtAuto.diagnostics().warn("AUTO_WARN", "first");
                    System.setOut(new java.io.PrintStream(wrapOutB, true, StandardCharsets.UTF_8));
                    System.setErr(new java.io.PrintStream(wrapErrB, true, StandardCharsets.UTF_8));
                    rtAuto.diagnostics().warn("AUTO_WARN", "second");
                    checkEq(0, rtAuto.diagnostics().bufferedPreBootstrapLogCount(), "i354-auto: auto-flushed");
                    checkEq(
                        "[Marrow WARN] AUTO_WARN: first\n[Marrow WARN] AUTO_WARN: second\n",
                        wrapErrB.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"),
                        "i354-auto: FIFO order preserved on auto-flush");
                    checkEq("", rawErrB.toString(StandardCharsets.UTF_8), "i354-auto: raw stderr empty");
                } finally {
                    rtAuto.shutdown();
                    System.setOut(prevOut);
                    System.setErr(prevErr);
                }
            }

            // 9. Early-shutdown flush: if wrapStreams() never runs, shutdown() flushes to raw streams.
            {
                ByteArrayOutputStream rawOutB = new ByteArrayOutputStream();
                ByteArrayOutputStream rawErrB = new ByteArrayOutputStream();
                MockBackend bEarly = new MockBackend();
                HostCoreRuntime rtEarly = new HostCoreRuntime(
                    bEarly, dir.resolve("early-shut"), HostAbi.MC_26_4_1, true, false, true);
                bEarly.onInit = () -> rtEarly.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                    HostDiagRing.Severity.INFO, -1, "MOD_LOG", "crashmod\tstarting up"));
                System.setOut(new java.io.PrintStream(rawOutB, true, StandardCharsets.UTF_8));
                System.setErr(new java.io.PrintStream(rawErrB, true, StandardCharsets.UTF_8));
                try {
                    rtEarly.beginPreBootstrapLogBuffering();
                    check(rtEarly.ensureServerInitialized(), "i354-early: init");
                    rtEarly.diagnostics().warn("EARLY_WARN", "before crash");
                    rtEarly.rings().diag.tryPush(HostCoreRuntime.encodeNativeDiagRecord(
                        HostDiagRing.Severity.ERROR, -1, "MOD_LOG", "crashmod\taborting"));
                    checkEq("", rawOutB.toString(StandardCharsets.UTF_8), "i354-early: buffered before shutdown");
                    rtEarly.shutdown();
                    checkEq(0, rtEarly.diagnostics().bufferedPreBootstrapLogCount(),
                        "i354-early: buffer empty after shutdown");
                    checkEq("[Marrow/crashmod INFO] starting up\n",
                        rawOutB.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"),
                        "i354-early: INFO flushed to raw stdout on shutdown");
                    checkEq(
                        "[Marrow WARN] EARLY_WARN: before crash\n[Marrow/crashmod ERROR] aborting\n",
                        rawErrB.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"),
                        "i354-early: WARN and shutdown MOD_LOG flushed FIFO to raw stderr");
                } finally {
                    rtEarly.shutdown();
                    System.setOut(prevOut);
                    System.setErr(prevErr);
                }
            }

            // 10. Pre-bootstrap buffer is bounded at MAX_PRE_BOOTSTRAP_LOG_LINES (256) with overflow notice.
            for (int extra : new int[] { 1, 5 }) {
                ByteArrayOutputStream rawOutB = new ByteArrayOutputStream();
                ByteArrayOutputStream rawErrB = new ByteArrayOutputStream();
                ByteArrayOutputStream wrapOutB = new ByteArrayOutputStream();
                ByteArrayOutputStream wrapErrB = new ByteArrayOutputStream();
                HostDiagRing ovRing = new HostDiagRing(16, 0L);
                System.setOut(new java.io.PrintStream(rawOutB, true, StandardCharsets.UTF_8));
                System.setErr(new java.io.PrintStream(rawErrB, true, StandardCharsets.UTF_8));
                try {
                    ovRing.beginPreBootstrapLogBuffering();
                    int total = HostDiagRing.MAX_PRE_BOOTSTRAP_LOG_LINES + extra;
                    for (int i = 0; i < total; i++) {
                        ovRing.emitLogLine(false, "[Marrow/m INFO] line-" + i);
                    }
                    checkEq(HostDiagRing.MAX_PRE_BOOTSTRAP_LOG_LINES, ovRing.bufferedPreBootstrapLogCount(),
                        "i354-ov[" + extra + "]: capped at 256");
                    checkEq("", rawOutB.toString(StandardCharsets.UTF_8),
                        "i354-ov[" + extra + "]: nothing leaked to raw stdout");
                    System.setOut(new java.io.PrintStream(wrapOutB, true, StandardCharsets.UTF_8));
                    System.setErr(new java.io.PrintStream(wrapErrB, true, StandardCharsets.UTF_8));
                    ovRing.flushPreBootstrapLogs();
                    String wot = wrapOutB.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
                    String wet = wrapErrB.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
                    checkEq(HostDiagRing.MAX_PRE_BOOTSTRAP_LOG_LINES, countOccurrences(wot, "[Marrow/m INFO] line-"),
                        "i354-ov[" + extra + "]: all 256 kept lines flushed");
                    String noun = extra == 1 ? "line" : "lines";
                    checkEq("[Marrow WARN] PRE_BOOTSTRAP_LOG_OVERFLOW: (dropped " + extra
                        + " pre-bootstrap log " + noun + ")\n", wet,
                        "i354-ov[" + extra + "]: overflow summary emitted");
                } finally {
                    System.setOut(prevOut);
                    System.setErr(prevErr);
                }
            }

            checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i354: ABI_SCHEMA_HASH preserved");
        } finally {
            System.setOut(prevOut);
            System.setErr(prevErr);
            if (prevLevel == null) {
                System.clearProperty(HostDiagRing.PROP_LOG_LEVEL);
            } else {
                System.setProperty(HostDiagRing.PROP_LOG_LEVEL, prevLevel);
            }
        }
    }

    private static void testServerCommandsOfOneHook(Path tmp) throws Exception {
        HostCoreRuntime rt = new HostCoreRuntime(
            new MockBackend(), tmp.resolve("server-cmds"), HostAbi.MC_26_4_1, true, false, true
        );
        try {
            check(rt.init(0L), "server cmds init");
            final DualSpscRing ring = rt.rings().serverCmd;
            final List<Integer> applied = new ArrayList<Integer>();
            final int[] batches = new int[1];
            final boolean[] draining = new boolean[1];
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    draining[0] = rt.isDrainingServerCommands();
                    if (opcode == HostAbi.CMD_BLOCK_BATCH) {
                        batches[0]++;
                        return true;
                    }
                    int number = Xxh64.le32(payload, offset);
                    applied.add(Integer.valueOf(number));
                    if (number < 3000 || number == 9000) {
                        pushNumberedCommand(ring, number == 9000 ? 9000 : number + 3000);
                    }
                    return true;
                }
            });

            byte[] batch = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_BLOCK_BATCH, 0, new byte[4112], 0, 4112);
            for (int i = 0; i < 1024; i++) {
                check(ring.tryPush(batch), "server cmds hold the largest fill box, batch " + i);
            }
            List<Integer> issued = new ArrayList<Integer>();
            for (int i = 0; i < 6000; i++) {
                if (i < 3000) {
                    pushNumberedCommand(ring, i);
                }
                issued.add(Integer.valueOf(i));
            }
            checkEq(1024 + 3000 + 1024, rt.drainServerCommands(), "server cmds apply all of a hook and 1,024 answers");
            checkEq(1024, batches[0], "server cmds apply every batch");
            check(issued.subList(0, 4024).equals(applied), "server cmds keep their order");
            checkEq(1976, rt.drainServerCommands(), "server cmds apply the other answers in the next drain");
            check(issued.equals(applied), "server cmds lose nothing");
            check(ring.isEmpty(), "server cmds leave nothing");
            check(draining[0] && !rt.isDrainingServerCommands(), "server cmds draining is visible only meanwhile");

            pushNumberedCommand(ring, 9000);
            checkEq(1025, rt.drainServerCommands(), "server cmds that answer each other stop");
            check(rt.hasPendingServerCommands(), "server cmds that wait are visible");
            checkEq(1024L + 6000L + 1025L, rt.appliedServerCommands(), "server cmds applied are counted");

            applied.clear();
            rt.onServerStop();
            check(ring.isEmpty() && applied.isEmpty(), "server cmds of a stopped server are dropped, not applied");
            checkEq(1L, countDiagCode(rt, "SERVER_CMDS_DROPPED"), "server cmds dropped at the stop are in the log");
            rt.onServerStop();
            checkEq(1L, countDiagCode(rt, "SERVER_CMDS_DROPPED"), "server cmds: nothing to drop, nothing in the log");
            pushNumberedCommand(ring, 7000);
            checkEq(1, rt.drainServerCommands(), "server cmds of the next world are applied");
            checkEq(7000, applied.get(0).intValue(), "server cmds of the next world come first");

            applied.clear();
            final int[] inTime = new int[1];
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    int number = Xxh64.le32(payload, offset);
                    applied.add(Integer.valueOf(number));
                    if (number == 1) {
                        long preHead = rt.serverCmdHead();
                        for (int i = 0; i < 1500; i++) {
                            pushNumberedCommand(ring, 100 + i);
                        }
                        inTime[0] = rt.drainDeathCommandsForActor(0L, preHead);
                    }
                    return true;
                }
            });
            pushNumberedCommand(ring, 1);
            pushNumberedCommand(ring, 2);
            rt.drainServerCommands();
            checkEq(1500, inTime[0], "server cmds of a death hook are all applied before the loot drops");
            checkEq(1502, applied.size(), "server cmds of a death hook lose nothing");
            checkEq(1599, applied.get(1500).intValue(), "server cmds of a death hook keep their order");
            checkEq(2, applied.get(1501).intValue(), "server cmds that waited come after those of the death hook");

            // Nested death drain parking 1,025 commands queued during the drain leaves serverCmd empty
            // while 1 parked command remains; onServerTick must hold drainEpoch until it drains.
            applied.clear();
            long epBeforeDeferred = rt.componentBridge().drainEpoch();
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    int number = Xxh64.le32(payload, offset);
                    applied.add(Integer.valueOf(number));
                    if (number == 50) {
                        for (int i = 0; i < 1025; i++) {
                            pushNumberedCommand(ring, 10000 + i);
                        }
                        long preHead = rt.serverCmdHead();
                        pushNumberedCommand(ring, 51);
                        checkEq(1, rt.drainDeathCommandsForActor(0L, preHead), "deferred epoch: death cmd runs");
                    }
                    return true;
                }
            });
            pushNumberedCommand(ring, 50);
            rt.onServerTick();
            check(ring.isEmpty(), "deferred epoch: serverCmd ring is empty");
            check(rt.hasPendingServerCommands(), "deferred epoch: 1 parked command remains");
            checkEq(epBeforeDeferred, rt.componentBridge().drainEpoch(), "deferred epoch: drainEpoch held while deferred non-empty");
            checkEq(1 + 1 + 1024, applied.size(), "deferred epoch: trigger, death cmd, and 1,024 parked cmds ran");
            rt.onServerTick();
            check(!rt.hasPendingServerCommands(), "deferred epoch: parked command drained on next tick");
            checkEq(epBeforeDeferred + 1L, rt.componentBridge().drainEpoch(), "deferred epoch: drainEpoch advances once empty");
            checkEq(11024, applied.get(applied.size() - 1).intValue(), "deferred epoch: last parked cmd ran in order");

            // Zero-length records are also discarded cleanly on stop without allocating or looping.
            long droppedBeforeEmpty = countDiagCode(rt, "SERVER_CMDS_DROPPED");
            check(ring.tryPush(new byte[0]), "server cmds push empty record 1 before stop");
            check(ring.tryPush(new byte[0]), "server cmds push empty record 2 before stop");
            rt.onServerStop();
            check(ring.isEmpty(), "server cmds empty records discarded on stop");
            checkEq(droppedBeforeEmpty + 1L, countDiagCode(rt, "SERVER_CMDS_DROPPED"), "server cmds empty records logged as dropped");
        } finally {
            rt.shutdown();
        }
    }

    private static void pushNumberedCommand(DualSpscRing ring, int number) {
        byte[] payload = new byte[20];
        payload[0] = (byte) number;
        payload[1] = (byte) (number >>> 8);
        check(
            ring.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, payload, 0, payload.length)),
            "push server cmd " + number
        );
    }

    private static void testChunkGenEntityTickAndWorldSeed(Path tmp) throws Exception {
        Path dir = tmp.resolve("chunkgen-entitytick");
        Files.createDirectories(dir);

        // 1. dispatchChunkGen packs (cx, cz) into HF_COMBAT_LOOT_POS64, sets HF_DIMENSION_ID,
        //    restores both on exit, and drains server commands outside eventContextLock.
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_CHUNK_GEN | HostAbi.HOOK_SERVER_TICK | HostAbi.HOOK_ENTITY_TICK;
        HostCoreRuntime rt = new HostCoreRuntime(b, dir.resolve("srv"), HostAbi.MC_26_4_1, true, false, true);
        try {
            // Skipped before init.
            checkEq(0, rt.dispatchChunkGen(0, 0, 0), "chunkgen skipped before init");
            checkEq(0, countHook(b, HostAbi.HOOK_CHUNK_GEN), "no HOOK_CHUNK_GEN before init");

            check(rt.init(0L), "chunkgen init");
            b.dispatchedHooks.clear();

            final AtomicInteger seenDim = new AtomicInteger();
            final long[] seenPos64 = new long[1];
            final AtomicInteger drainedCmds = new AtomicInteger();
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    if (opcode == HostAbi.CMD_SET_BLOCK) {
                        drainedCmds.incrementAndGet();
                        return true;
                    }
                    return false;
                }
            });

            OffHeapRegion frame = rt.hostFrame();
            frame.putInt(HostAbi.HF_DIMENSION_ID, 77);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_POS64, 0x1122_3344_5566_7788L);
            b.onDispatch = () -> {
                seenDim.set(frame.getInt(HostAbi.HF_DIMENSION_ID));
                seenPos64[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                byte[] cmd = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, new byte[20], 0, 20);
                rt.rings().serverCmd.tryPush(cmd);
            };

            // Chunk (0, 0) in Nether (-1).
            rt.dispatchChunkGen(-1, 0, 0);
            checkEq(1, countHook(b, HostAbi.HOOK_CHUNK_GEN), "HOOK_CHUNK_GEN fired for (0, 0)");
            checkEq(-1, seenDim.get(), "HOOK_CHUNK_GEN (0, 0) dim");
            checkEq(0L, seenPos64[0], "HOOK_CHUNK_GEN (0, 0) packed pos64 is 0");
            checkEq(77, frame.getInt(HostAbi.HF_DIMENSION_ID), "HF_DIMENSION_ID restored after (0, 0)");
            checkEq(0x1122_3344_5566_7788L, frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64),
                "HF_COMBAT_LOOT_POS64 restored after (0, 0)");
            checkEq(1, drainedCmds.get(), "dispatchChunkGen drained server command for (0, 0)");

            // Negative cx, positive cz: (-3, 7).
            rt.dispatchChunkGen(0, -3, 7);
            long wantNegPos = (-3 & 0xFFFF_FFFFL) | ((7 & 0xFFFF_FFFFL) << 32);
            checkEq(0, seenDim.get(), "HOOK_CHUNK_GEN (-3, 7) dim");
            checkEq(wantNegPos, seenPos64[0], "HOOK_CHUNK_GEN (-3, 7) packed pos64");
            checkEq(-3, (int) seenPos64[0], "HOOK_CHUNK_GEN (-3, 7) low i32 cx");
            checkEq(7, (int) (seenPos64[0] >>> 32), "HOOK_CHUNK_GEN (-3, 7) high i32 cz");
            checkEq(77, frame.getInt(HostAbi.HF_DIMENSION_ID), "HF_DIMENSION_ID restored after (-3, 7)");
            checkEq(0x1122_3344_5566_7788L, frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64),
                "HF_COMBAT_LOOT_POS64 restored after (-3, 7)");
            checkEq(2, drainedCmds.get(), "dispatchChunkGen drained server command for (-3, 7)");

            // Both negative: (-1, -2) in End (1).
            rt.dispatchChunkGen(1, -1, -2);
            checkEq(-1, (int) seenPos64[0], "HOOK_CHUNK_GEN (-1, -2) low i32 cx");
            checkEq(-2, (int) (seenPos64[0] >>> 32), "HOOK_CHUNK_GEN (-1, -2) high i32 cz");
            checkEq(1, seenDim.get(), "HOOK_CHUNK_GEN (-1, -2) dim");

            // 2. HOOK_ENTITY_TICK fires once per onServerTick strictly after HOOK_SERVER_TICK,
            //    with stale HF_COMBAT_LOOT_* cleared during dispatch and restored afterward.
            b.dispatchedHooks.clear();
            drainedCmds.set(0);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_ACTOR, 999L);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_TARGET, 888L);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_HASH, 777L);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_POS64, 666L);
            frame.putByte(HostAbi.HF_COMBAT_LOOT_FLAGS, (byte) 0x5A);
            final long[] etMailbox = new long[5];
            final AtomicInteger srvTickDrainedBeforeEt = new AtomicInteger(-1);
            b.onDispatch = () -> {
                long last = b.dispatchedHooks.get(b.dispatchedHooks.size() - 1).longValue();
                if (last == HostAbi.HOOK_ENTITY_TICK) {
                    srvTickDrainedBeforeEt.set(drainedCmds.get());
                    etMailbox[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                    etMailbox[1] = frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET);
                    etMailbox[2] = frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH);
                    etMailbox[3] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                    etMailbox[4] = frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) & 0xFFL;
                }
                byte[] cmd = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, new byte[20], 0, 20);
                rt.rings().serverCmd.tryPush(cmd);
            };
            rt.onServerTick();
            checkEq(2, b.dispatchedHooks.size(), "onServerTick dispatches SERVER_TICK then ENTITY_TICK");
            checkEq(HostAbi.HOOK_SERVER_TICK, b.dispatchedHooks.get(0).longValue(), "first hook is HOOK_SERVER_TICK");
            checkEq(HostAbi.HOOK_ENTITY_TICK, b.dispatchedHooks.get(1).longValue(), "second hook is HOOK_ENTITY_TICK");
            checkEq(1, srvTickDrainedBeforeEt.get(), "SERVER_TICK commands drained before ENTITY_TICK");
            checkEq(2, drainedCmds.get(), "ENTITY_TICK commands drained after ENTITY_TICK");
            for (int i = 0; i < etMailbox.length; i++) {
                checkEq(0L, etMailbox[i], "HOOK_ENTITY_TICK sees cleared combat/loot mailbox slot " + i);
            }
            checkEq(999L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "ACTOR restored after ENTITY_TICK");
            checkEq(888L, frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET), "TARGET restored after ENTITY_TICK");
            checkEq(777L, frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "HASH restored after ENTITY_TICK");
            checkEq(666L, frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64), "POS64 restored after ENTITY_TICK");
            checkEq(0x5A, frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) & 0xFF, "FLAGS restored after ENTITY_TICK");

            // 3. publishWorldSeed works with agentEnabled=false and encodes unsigned decimal u64.
            check(!rt.isAgentEnabled(), "agentEnabled is false");
            check(rt.publishWorldSeed(0L), "publishWorldSeed(0)");
            checkEq("0", b.configs.get(HostCoreRuntime.CFG_WORLD_SEED), "seed 0 encoded as \"0\"");
            check(rt.publishWorldSeed(-1L), "publishWorldSeed(-1L)");
            checkEq("18446744073709551615", b.configs.get(HostCoreRuntime.CFG_WORLD_SEED),
                "seed -1L encoded as unsigned u64 max");
            b.rejectConfigKey = HostCoreRuntime.CFG_WORLD_SEED;
            check(!rt.publishWorldSeed(123L), "publishWorldSeed returns false on rejection");
            b.rejectConfigKey = null;
        } finally {
            rt.shutdown();
        }
        // Skipped after shutdown.
        int afterCount = countHook(b, HostAbi.HOOK_CHUNK_GEN);
        checkEq(0, rt.dispatchChunkGen(0, 1, 2), "dispatchChunkGen skipped after shutdown");
        checkEq(afterCount, countHook(b, HostAbi.HOOK_CHUNK_GEN), "no HOOK_CHUNK_GEN after shutdown");
        check(!rt.publishWorldSeed(42L), "publishWorldSeed returns false after shutdown");

        // 4. Both hooks stay silent when not in activeHooksMask.
        MockBackend bOff = new MockBackend();
        bOff.hooksMask = HostAbi.HOOK_SERVER_TICK;
        HostCoreRuntime rtOff = new HostCoreRuntime(bOff, dir.resolve("srv-off"), HostAbi.MC_26_4_1, true, false, true);
        try {
            check(rtOff.init(0L), "inactive init");
            bOff.dispatchedHooks.clear();
            checkEq(0, rtOff.dispatchChunkGen(0, 0, 0), "dispatchChunkGen skipped when inactive");
            rtOff.onServerTick();
            checkEq(0, countHook(bOff, HostAbi.HOOK_CHUNK_GEN), "no HOOK_CHUNK_GEN when inactive");
            checkEq(0, countHook(bOff, HostAbi.HOOK_ENTITY_TICK), "no HOOK_ENTITY_TICK when inactive");
            checkEq(1, countHook(bOff, HostAbi.HOOK_SERVER_TICK), "HOOK_SERVER_TICK still fires");
        } finally {
            rtOff.shutdown();
        }
    }

    private static void testSurvivalBlockInteractAndSaveLifecycle(Path tmp) throws Exception {
        check(HostAbi.isCmdWired(HostAbi.CMD_DIRTY_CHUNK), "CMD_DIRTY_CHUNK marked Wired");
        check(HostAbi.isCmdWired(HostAbi.CMD_CONSUME_HELD), "CMD_CONSUME_HELD marked Wired");
        check(HostAbi.isCmdWired(HostAbi.CMD_MARK_SECTION_DIRTY), "CMD_MARK_SECTION_DIRTY marked Wired");

        Path dir = tmp.resolve("survival-lifecycle");
        Files.createDirectories(dir);
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_BLOCK_PLACE
            | HostAbi.HOOK_BLOCK_BREAK
            | HostAbi.HOOK_BLOCK_INTERACT
            | HostAbi.HOOK_ITEM_ACTION
            | HostAbi.HOOK_COMBAT_DAMAGE
            | HostAbi.HOOK_COMMAND_EXEC
            | HostAbi.HOOK_WORLD_SAVE;
        HostCoreRuntime rt = new HostCoreRuntime(b, dir, HostAbi.MC_26_4_1, true, false, false);
        try {
            check(rt.init(0L), "survival: init succeeds");
            OffHeapRegion frame = rt.hostFrame();
            long wrenchHash = Xxh64.hash("laserio:laser_wrench");
            long nodeHash = Xxh64.hash("laserio:laser_node");
            rt.setBlockDefIdResolver(new WorldEventGate.DefIdResolver() {
                @Override public int resolveDefId(Object obj) { return 7; }
                @Override public int resolveStateMeta(Object obj) { return 3; }
            });
            rt.setHeldItemHashResolver(obj -> "wrench".equals(obj) ? wrenchHash : 0L);

            final long[] seenHeld = new long[1];
            final long[] seenActor = new long[1];
            final long[] seenTarget = new long[1];
            final long[] seenPos = new long[1];
            final int[] seenPlayer = new int[3];
            final int[] seenFace = new int[1];
            final int[] seenFlags = new int[1];
            final int[] seenStateMeta = new int[1];
            final int[] seenLevel = new int[1];
            b.onDispatch = () -> {
                seenLevel[0] = frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS);
                seenHeld[0] = frame.getLong(HostAbi.HF_HELD_ITEM_HASH);
                seenActor[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                seenTarget[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET);
                seenPos[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                for (int k = 0; k < 3; k++) {
                    seenPlayer[k] = frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k);
                }
                seenFace[0] = frame.getInt(HostAbi.HF_CLICKED_FACE);
                seenFlags[0] = frame.getInt(HostAbi.HF_INTERACT_FLAGS);
                seenStateMeta[0] = frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS + 4L);
            };

            // 1. Block events write HF_HELD_ITEM_HASH, HF_COMBAT_LOOT_ACTOR, stateMeta, and EV_FLAG_CREATIVE,
            //    and restore previous HF_HELD_ITEM_HASH / HF_COMBAT_LOOT_ACTOR in finally.
            frame.putLong(HostAbi.HF_HELD_ITEM_HASH, 0x1111L);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_ACTOR, 0x2222L);
            int bothExtra = WorldEventGate.EV_FLAG_CREATIVE | WorldEventGate.EV_FLAG_COMMITTED;

            rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_PLACE, 42L, 0, 1, 64, 2, 4, "blk", 0, false, "wrench", bothExtra);
            checkEq(wrenchHash, seenHeld[0], "survival: PLACE writes HF_HELD_ITEM_HASH");
            checkEq(42L, seenActor[0], "survival: PLACE writes HF_COMBAT_LOOT_ACTOR");
            checkEq(4, seenFace[0], "survival: PLACE writes clicked face");
            checkEq(3, seenStateMeta[0], "survival: PLACE writes resolved stateMeta");
            checkEq(WorldEventGate.EV_FLAG_CREATIVE, seenFlags[0], "survival: PLACE keeps creative and strips committed");
            checkEq(0x1111L, frame.getLong(HostAbi.HF_HELD_ITEM_HASH), "survival: PLACE restores HF_HELD_ITEM_HASH");
            checkEq(0x2222L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "survival: PLACE restores HF_COMBAT_LOOT_ACTOR");

            // Empty stack writes 0L (does not leak stale 0x1111L) and restores in finally.
            rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_INTERACT, 43L, 0, 2, 64, 2, 5, "blk", 1, true, "empty", bothExtra);
            checkEq(0L, seenHeld[0], "survival: INTERACT empty stack clears HF_HELD_ITEM_HASH during dispatch");
            checkEq(43L, seenActor[0], "survival: INTERACT writes HF_COMBAT_LOOT_ACTOR");
            checkEq(WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND | WorldEventGate.EV_FLAG_CREATIVE,
                seenFlags[0], "survival: INTERACT keeps sneak/offhand/creative and strips committed");
            checkEq(0x1111L, frame.getLong(HostAbi.HF_HELD_ITEM_HASH), "survival: INTERACT restores HF_HELD_ITEM_HASH");
            checkEq(0x2222L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "survival: INTERACT restores HF_COMBAT_LOOT_ACTOR");

            // Break keeps both creative and committed, and latches OUT_SUPPRESS_VANILLA_DROPS.
            b.nextDispatchRc = HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
            int brkRc = rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_BREAK, 44L, 0, 3, 64, 2, 0, "blk", 0, false, "wrench", bothExtra);
            checkEq(HostAbi.OUT_SUPPRESS_VANILLA_DROPS, brkRc, "survival: BREAK returns OUT_SUPPRESS_VANILLA_DROPS");
            checkEq(wrenchHash, seenHeld[0], "survival: BREAK writes HF_HELD_ITEM_HASH");
            checkEq(44L, seenActor[0], "survival: BREAK writes HF_COMBAT_LOOT_ACTOR");
            checkEq(bothExtra, seenFlags[0], "survival: BREAK keeps creative and committed");
            check(rt.consumeLastBlockBreakSuppressVanillaDrops(), "survival: suppress latch set and consumed");
            check(!rt.consumeLastBlockBreakSuppressVanillaDrops(), "survival: suppress latch is one-shot");
            b.nextDispatchRc = 0;

            // Verify EventRecord.mods on the serverEvent ring matches EV_MOD_CREATIVE / EV_MOD_COMMITTED.
            byte[] evBuf = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
            checkEq(evBuf.length, rt.rings().serverEvent.tryPop(evBuf, 0, evBuf.length), "survival: pop PLACE record");
            int placeMods = (evBuf[2] & 0xFF) | ((evBuf[3] & 0xFF) << 8);
            check((placeMods & HostCoreRuntime.EV_MOD_CREATIVE) != 0 && (placeMods & HostCoreRuntime.EV_MOD_COMMITTED) == 0,
                "survival: PLACE EventRecord.mods has creative only");
            checkEq(evBuf.length, rt.rings().serverEvent.tryPop(evBuf, 0, evBuf.length), "survival: pop INTERACT record");
            int intMods = (evBuf[2] & 0xFF) | ((evBuf[3] & 0xFF) << 8);
            check((intMods & HostCoreRuntime.EV_MOD_CREATIVE) != 0 && (intMods & HostCoreRuntime.EV_MOD_COMMITTED) == 0,
                "survival: INTERACT EventRecord.mods has creative only");
            checkEq(evBuf.length, rt.rings().serverEvent.tryPop(evBuf, 0, evBuf.length), "survival: pop BREAK record");
            int brkMods = (evBuf[2] & 0xFF) | ((evBuf[3] & 0xFF) << 8);
            check((brkMods & HostCoreRuntime.EV_MOD_CREATIVE) != 0 && (brkMods & HostCoreRuntime.EV_MOD_COMMITTED) != 0,
                "survival: BREAK EventRecord.mods has creative and committed");

            // Restores HF_HELD_ITEM_HASH and HF_COMBAT_LOOT_ACTOR even when dispatch throws.
            b.dispatchThrow = new IllegalStateException("boom");
            boolean threw = false;
            try {
                rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_INTERACT, 45L, 0, 4, 64, 2, 1, "blk", 0, false, "wrench", 0);
            } catch (IllegalStateException expected) {
                threw = true;
            } finally {
                b.dispatchThrow = null;
            }
            check(threw || frame.getLong(HostAbi.HF_HELD_ITEM_HASH) == 0x1111L, "survival: throw path completed");
            checkEq(0x1111L, frame.getLong(HostAbi.HF_HELD_ITEM_HASH), "survival: throw restores HF_HELD_ITEM_HASH");
            checkEq(0x2222L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "survival: throw restores HF_COMBAT_LOOT_ACTOR");

            // 1b. Vanilla EV_BLOCK_PLACE stages explicit blockHash + blockStateId, restores in finally,
            //     keeps defId == 0 -> non-zero upgrade, and deduplicates non-zero -> 0 and 0 -> 0.
            {
                final int[] seenExplicitSid = new int[1];
                final int[] seenDim = new int[1];
                final int[] placeCalls = new int[1];
                Runnable prevOnDispatch = b.onDispatch;
                rt.setBlockDefIdResolver(new WorldEventGate.DefIdResolver() {
                    @Override public int resolveDefId(Object obj) { return "vanilla".equals(obj) ? 0 : 7; }
                    @Override public int resolveStateMeta(Object obj) { return "vanilla".equals(obj) ? 0 : 3; }
                });
                b.onDispatch = () -> {
                    placeCalls[0]++;
                    seenTarget[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET);
                    seenExplicitSid[0] = frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS + 8L);
                    seenActor[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                    seenPos[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                    seenDim[0] = frame.getInt(HostAbi.HF_DIMENSION_ID);
                };
                long hiveHash = Xxh64.hash("minecraft:beehive");
                frame.putLong(HostAbi.HF_COMBAT_LOOT_TARGET, 0x3333L);
                frame.putInt(HostAbi.HF_COMBAT_LOOT_DROPS + 8L, 0x4444);
                try {
                    rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_PLACE, 55L, -1, 9, 65, -3, 1,
                        "vanilla", 1, true, "wrench", WorldEventGate.EV_FLAG_CREATIVE, hiveHash, 18432);
                    checkEq(1, placeCalls[0], "i592c: vanilla PLACE dispatched once");
                    checkEq(hiveHash, seenTarget[0], "i592c: vanilla PLACE writes blockHash");
                    checkEq(18432, seenExplicitSid[0], "i592c: vanilla PLACE writes blockStateId");
                    checkEq(55L, seenActor[0], "i592c: vanilla PLACE writes actor playerId");
                    checkEq(-1, seenDim[0], "i592c: vanilla PLACE writes dim");
                    checkEq(WorldEventGate.packBlockPos(9, 65, -3), seenPos[0], "i592c: vanilla PLACE writes pos64");
                    checkEq(0x3333L, frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET), "i592c: restores TARGET");
                    checkEq(0x4444, frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS + 8L), "i592c: restores DROPS+8");

                    // Duplicate vanilla (0 -> 0) dropped; upgrade (0 -> 7) allowed; follow-up (7 -> 0) dropped.
                    rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_PLACE, 55L, -1, 9, 65, -3, 1,
                        "vanilla", 1, true, "wrench", 0, hiveHash, 18432);
                    checkEq(1, placeCalls[0], "i592c: duplicate vanilla PLACE deduped");
                    rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_PLACE, 55L, -1, 9, 65, -3, 1,
                        "blk", 0, false, "wrench", 0);
                    checkEq(2, placeCalls[0], "i592c: defId 0 -> 7 upgrade preserved");
                    checkEq(0, seenExplicitSid[0], "i592c: Marrow PLACE clears DROPS+8 during dispatch");
                    rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_PLACE, 55L, -1, 9, 65, -3, 1,
                        "vanilla", 0, false, "wrench", 0, hiveHash, 18432);
                    checkEq(2, placeCalls[0], "i592c: non-zero -> 0 PLACE deduped");

                    // Client-side vanilla PLACE is dropped.
                    rt.onBlockEvent(true, false, HostAbi.EV_BLOCK_PLACE, 55L, -1, 10, 65, -3, 1,
                        "vanilla", 0, false, "wrench", 0, hiveHash, 18432);
                    checkEq(2, placeCalls[0], "i592c: client-side PLACE dropped");

                    // Drain the two pushed PLACE records (plus any prior throw-path record) cleanly.
                    while (rt.rings().serverEvent.tryPop(evBuf, 0, evBuf.length) > 0) {
                        // drained
                    }
                } finally {
                    frame.putLong(HostAbi.HF_COMBAT_LOOT_TARGET, 0L);
                    frame.putInt(HostAbi.HF_COMBAT_LOOT_DROPS + 8L, 0);
                    b.onDispatch = prevOnDispatch;
                    rt.setBlockDefIdResolver(new WorldEventGate.DefIdResolver() {
                        @Override public int resolveDefId(Object obj) { return 7; }
                        @Override public int resolveStateMeta(Object obj) { return 3; }
                    });
                }
            }

            // 2. Scoped playerDestroy drop suppression (one-shot, nested, position- and level-scoped).
            Object lvlA = new Object();
            Object lvlB = new Object();
            long posA = WorldEventGate.packBlockPos(10, 64, 10);
            long posB = WorldEventGate.packBlockPos(11, 64, 10);
            rt.enterPlayerDestroyScope(lvlA, posA, true);
            rt.enterPlayerDestroyScope(lvlA, posB, false);
            check(!rt.shouldSuppressPlayerDestroyDrops(lvlA, posB), "survival: inner non-suppressed scope returns false");
            check(!rt.shouldSuppressPlayerDestroyDrops(lvlB, posA), "survival: wrong level returns false");
            rt.exitPlayerDestroyScope();
            check(rt.shouldSuppressPlayerDestroyDrops(lvlA, posA), "survival: outer suppressed scope returns true once");
            check(!rt.shouldSuppressPlayerDestroyDrops(lvlA, posA), "survival: outer suppressed scope is one-shot");
            rt.exitPlayerDestroyScope();

            // 3. dispatchItemAction targetBlockHash + (0,0,0) + save/restore + combat/command cleanup.
            frame.putLong(HostAbi.HF_COMBAT_LOOT_TARGET, 0x9999L);
            b.nextDispatchRc = HostAbi.OUT_CANCEL_INTERACT;
            check(rt.dispatchItemAction(50L, 0, 0, 0, 0, 1, 12, 0, false, wrenchHash, 1, "wrench", false, true, nodeHash),
                "survival: dispatchItemAction returns true on OUT_CANCEL_INTERACT");
            checkEq(nodeHash, seenTarget[0], "survival: dispatchItemAction writes targetBlockHash");
            checkEq(0L, seenPos[0], "survival: dispatchItemAction packs (0,0,0) as 0L");
            checkEq(1, seenFace[0], "survival: dispatchItemAction keeps face 1 at (0,0,0)");
            checkEq(0x9999L, frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET), "survival: dispatchItemAction restores prev target");

            b.nextDispatchRc = 0;
            check(!rt.dispatchItemAction(50L, 0, 0, 0, 0, -1, 0, 0, false, wrenchHash, 1, "wrench", true, false, nodeHash),
                "survival: in-air dispatchItemAction returns false when unhandled");
            checkEq(0L, seenTarget[0], "survival: in-air dispatchItemAction zeroes targetBlockHash");
            checkEq(-1, seenFace[0], "survival: in-air dispatchItemAction sets face -1");
            checkEq(0x9999L, frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET), "survival: in-air restores prev target");

            // A use in the air gives the block position of the player, also above the 12 bits of a packed Y.
            // Face -1 still tells it from a use on a block, and the frame gets its old position back.
            int[] before = {7, 8, 9};
            for (int k = 0; k < 3; k++) {
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k, before[k]);
            }
            for (int[] at : new int[][] {{120, 70, -45}, {-30000000, 3000, 29999999}, {5, -3000, 5}, {0, 0, 0}}) {
                rt.dispatchItemAction(50L, 0, at[0], at[1], at[2], -1, 0, 0, false, wrenchHash, 1, "wrench", true, false);
                for (int k = 0; k < 3; k++) {
                    checkEq(at[k], seenPlayer[k], "in-air dispatchItemAction gives the player position, axis " + k);
                    checkEq(before[k], frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k), "in-air restores the position, axis " + k);
                }
                checkEq(0L, seenPos[0], "in-air dispatchItemAction has no block position");
                checkEq(-1, seenFace[0], "in-air dispatchItemAction with a position keeps face -1");
                checkEq(0L, seenTarget[0], "in-air dispatchItemAction with a position has no target block");
            }
            b.dispatchThrow = new IllegalStateException("boom");
            try {
                rt.dispatchItemAction(50L, 0, 1, 2, 3, -1, 0, 0, false, wrenchHash, 1, "wrench", true, false);
            } catch (IllegalStateException expected) {
                // The frame matters here, not who reports the error.
            } finally {
                b.dispatchThrow = null;
            }
            for (int k = 0; k < 3; k++) {
                checkEq(before[k], frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k), "in-air restores the position after a throw, axis " + k);
            }

            // Finishing, holding and releasing an item give the player position the same way.
            int[] uses = {
                HostCoreRuntime.EV_FLAG_ITEM_FINISH_USE, HostCoreRuntime.EV_FLAG_ITEM_USE_TICK, HostCoreRuntime.EV_FLAG_ITEM_RELEASE_USE
            };
            for (int use : uses) {
                for (int[] at : new int[][] {{120, 70, -45}, {-30000000, 3000, 29999999}, {5, -3000, 5}, {0, 0, 0}}) {
                    rt.dispatchItemUseLifecycle(50L, 0, at[0], at[1], at[2], 0, false, false, wrenchHash, 1, 0, use, 12);
                    for (int k = 0; k < 3; k++) {
                        checkEq(at[k], seenPlayer[k], "item use " + use + " gives the player position, axis " + k);
                        checkEq(before[k], frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k), "item use " + use + " restores the position, axis " + k);
                    }
                    checkEq(use, seenFlags[0], "item use " + use + " keeps its flag");
                    checkEq(0L, seenPos[0], "item use " + use + " has no block position");
                    checkEq(-1, seenFace[0], "item use " + use + " has face -1");
                }
                b.dispatchThrow = new IllegalStateException("boom");
                try {
                    rt.dispatchItemUseLifecycle(50L, 0, 1, 2, 3, 0, false, false, wrenchHash, 1, 0, use, 12);
                } catch (IllegalStateException expected) {
                    // The frame matters here, not who reports the error.
                } finally {
                    b.dispatchThrow = null;
                }
                for (int k = 0; k < 3; k++) {
                    checkEq(before[k], frame.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k), "item use " + use + " restores the position after a throw, axis " + k);
                }
            }
            for (int k = 0; k < 3; k++) {
                frame.putInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L * k, 0);
            }

            // 14-arg overload delegates with targetBlockHash = 0L.
            rt.dispatchItemAction(50L, 0, 1, 2, 3, 2, 12, 0, false, wrenchHash, 1, "wrench", false, false);
            checkEq(0L, seenTarget[0], "survival: 14-arg dispatchItemAction defaults targetBlockHash to 0");

            // Untargeted direct dispatch clears HF_COMBAT_LOOT_TARGET.
            rt.dispatch(HostAbi.HOOK_ITEM_ACTION);
            checkEq(0L, seenTarget[0], "survival: untargeted HOOK_ITEM_ACTION clears HF_COMBAT_LOOT_TARGET");
            checkEq(0L, frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET), "survival: untargeted leaves target 0");

            // dispatchCombatDamage clears ACTOR and TARGET in finally; dispatchCommandExec restores ACTOR, HASH, and FLAGS.
            rt.dispatchCombatDamage(71L, 72L, wrenchHash, 5.0f, 0);
            checkEq(71L, seenActor[0], "survival: combat writes actor");
            checkEq(72L, seenTarget[0], "survival: combat writes target");
            checkEq(0L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "survival: combat clears actor in finally");
            checkEq(0L, frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET), "survival: combat clears target in finally");

            // dispatchCombatDamageAmount honors HF_COMBAT_LOOT_OUT_AMT (boost, 0.0f, NaN->0, cancel->-1, trap->orig).
            Runnable savedCombatOnDispatch = b.onDispatch;
            try {
                b.nextDispatchRc = 0;
                b.onDispatch = () -> frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, 9.0f);
                check(rt.dispatchCombatDamageAmount(71L, 72L, wrenchHash, 5.0f, HostCoreRuntime.COMBAT_FLAG_DIRECT) == 9.0f,
                    "combat: dispatchCombatDamageAmount returns modified 9.0f");
                b.onDispatch = () -> frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, 0.0f);
                check(rt.dispatchCombatDamageAmount(71L, 72L, wrenchHash, 5.0f, 0) == 0.0f,
                    "combat: dispatchCombatDamageAmount allows 0.0f");
                b.onDispatch = () -> frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, Float.NaN);
                check(rt.dispatchCombatDamageAmount(71L, 72L, wrenchHash, 5.0f, 0) == 0.0f,
                    "combat: dispatchCombatDamageAmount clamps NaN to 0.0f");
                b.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
                b.onDispatch = () -> frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, 9.0f);
                check(rt.dispatchCombatDamageAmount(71L, 72L, wrenchHash, 5.0f, 0) == -1.0f,
                    "combat: dispatchCombatDamageAmount returns -1.0f on cancel");
                b.nextDispatchRc = -1;
                b.onDispatch = () -> frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, 0.0f);
                check(rt.dispatchCombatDamageAmount(71L, 72L, wrenchHash, 5.0f, 0) == 5.0f,
                    "combat: dispatchCombatDamageAmount preserves input on negative rc");

                // dispatchEffectTick populates and restores mailbox fields, honoring OUT_CANCEL_EVENT.
                long prevMask = b.hooksMask;
                b.hooksMask = prevMask | HostAbi.HOOK_EFFECT_TICK;
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, b.hooksMask);
                rt.dispatch(HostAbi.HOOK_COMBAT_DAMAGE); // refresh cached activeHooksMask
                long[] effSeen = new long[6];
                b.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
                b.onDispatch = () -> {
                    effSeen[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                    effSeen[1] = frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH);
                    effSeen[2] = frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) & 0xFF;
                    effSeen[3] = frame.getShort(HostAbi.HF_COMBAT_LOOT_TICKS_HELD) & 0xFFFF;
                    effSeen[4] = frame.getInt(HostAbi.HF_DIMENSION_ID);
                    effSeen[5] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                };
                frame.putLong(HostAbi.HF_COMBAT_LOOT_ACTOR, 0x1111L);
                frame.putShort(HostAbi.HF_COMBAT_LOOT_TICKS_HELD, (short) 0x2222);
                int prevDimEff = frame.getInt(HostAbi.HF_DIMENSION_ID);
                check(rt.dispatchEffectTick(0x55L, 0xCAFEBABEL, 7, 2, -1, 0x999L),
                    "effect: dispatchEffectTick returns true on OUT_CANCEL_EVENT");
                checkEq(0x55L, effSeen[0], "effect: actor");
                checkEq(0xCAFEBABEL, effSeen[1], "effect: hash");
                checkEq(2L, effSeen[2], "effect: amplifier");
                checkEq(7L, effSeen[3], "effect: defId");
                checkEq(-1L, effSeen[4], "effect: dim");
                checkEq(0x999L, effSeen[5], "effect: pos64");
                checkEq(0x1111L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "effect: restores actor");
                checkEq(0x2222, frame.getShort(HostAbi.HF_COMBAT_LOOT_TICKS_HELD) & 0xFFFF, "effect: restores ticks_held");
                checkEq(prevDimEff, frame.getInt(HostAbi.HF_DIMENSION_ID), "effect: restores dim");
                b.hooksMask = prevMask;
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, prevMask);
                b.nextDispatchRc = 0;
            } finally {
                b.onDispatch = savedCombatOnDispatch;
            }

            frame.putLong(HostAbi.HF_COMBAT_LOOT_ACTOR, 0x3333L);
            frame.putLong(HostAbi.HF_COMBAT_LOOT_HASH, 0x4444L);
            frame.putByte(HostAbi.HF_COMBAT_LOOT_FLAGS, (byte) 0x5A);
            while (rt.rings().serverEvent.tryPop(evBuf, 0, evBuf.length) > 0) { }
            rt.dispatchCommandExec(81L, 2, "/marrow test");
            checkEq(81L, seenActor[0], "survival: command writes actor");
            checkEq(2, seenLevel[0], "survival: command writes the sender's permission level");
            checkEq(0x3333L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "survival: command restores actor in finally");
            checkEq(0x4444L, frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "survival: command restores hash in finally");
            checkEq(0x5A, frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS), "survival: command restores flags in finally");
            check(rt.rings().serverEvent.tryPop(evBuf, 0, evBuf.length) <= 0,
                "survival: a command leaves no record that a later one could be mistaken for");

            // 4. useOn -> use() same-tick / +1-tick consume-once latch.
            rt.recordHandledItemUseOn(10, 0, 100L);
            check(!rt.consumeHandledItemUseOn(10, 1, 100L), "survival: latch isolated by hand");
            check(!rt.consumeHandledItemUseOn(11, 0, 100L), "survival: latch isolated by player");
            check(rt.consumeHandledItemUseOn(10, 0, 100L), "survival: latch suppresses same-tick use()");
            check(!rt.consumeHandledItemUseOn(10, 0, 100L), "survival: latch is consume-once");

            rt.recordHandledItemUseOn(10, 0, 200L);
            check(rt.consumeHandledItemUseOn(10, 0, 201L), "survival: latch suppresses +1-tick boundary use()");

            rt.recordHandledItemUseOn(10, 0, 300L);
            check(!rt.consumeHandledItemUseOn(10, 0, 302L), "survival: latch expires at +2 ticks");

            rt.recordHandledItemUseOn(10, 0, 400L);
            check(!rt.consumeHandledItemUseOn(10, 0, 399L), "survival: latch rejects negative delta");

            rt.recordHandledItemUseOn(10, 0, 500L);
            rt.recordHandledItemUseOn(10, 1, 500L);
            rt.clearHandledItemUseOn(10);
            check(!rt.consumeHandledItemUseOn(10, 0, 500L) && !rt.consumeHandledItemUseOn(10, 1, 500L),
                "survival: clearHandledItemUseOn clears both hands");

            // Offhand suppression latches are isolated, consume-once, expire at +2 ticks, and clear with player.
            rt.recordSuppressedOffhandUse(10, 600L);
            check(!rt.consumeSuppressedOffhandUseOn(11, 600L), "offhand latch isolated by player");
            check(rt.consumeSuppressedOffhandUseOn(10, 600L), "offhand useItemOn suppressed same tick");
            check(!rt.consumeSuppressedOffhandUseOn(10, 600L), "offhand useItemOn consume-once");
            check(rt.consumeSuppressedOffhandUseItem(10, 601L), "offhand useItem suppressed +1 tick");
            check(!rt.consumeSuppressedOffhandUseItem(10, 601L), "offhand useItem consume-once");
            rt.recordSuppressedOffhandUse(10, 610L);
            check(!rt.consumeSuppressedOffhandUseOn(10, 612L), "offhand useItemOn expires at +2 ticks");
            rt.recordSuppressedOffhandUse(10, 620L);
            rt.clearHandledItemUseOn(10);
            check(!rt.consumeSuppressedOffhandUseOn(10, 620L) && !rt.consumeSuppressedOffhandUseItem(10, 620L),
                "clearHandledItemUseOn clears offhand suppression latches");

            for (int i = 0; i < 300; i++) {
                rt.recordHandledItemUseOn(1000 + i, 0, 600L);
            }
            check(rt.consumeHandledItemUseOn(1299, 0, 600L), "survival: bounded latch keeps newest entry");
            rt.recordHandledItemUseOn(12, 0, 700L);
            rt.onBeforeWorldLoad();
            check(!rt.consumeHandledItemUseOn(12, 0, 700L), "survival: onBeforeWorldLoad clears latches");

            // 5. drainServerCommandsForActor scopes actor ID for CMD_CONSUME_HELD and restores on exit.
            final long[] cmdActor = new long[1];
            final int[] cmdCount = new int[1];
            final int[] cmdHand = new int[1];
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    if (opcode == HostAbi.CMD_CONSUME_HELD) {
                        cmdActor[0] = rt.activeServerCommandActor();
                        cmdCount[0] = Xxh64.le32(payload, offset);
                        cmdHand[0] = Xxh64.le32(payload, offset + 4);
                        return true;
                    }
                    return false;
                }
            });
            byte[] consumePayload = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(1).array();
            byte[] consumeBytes = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CONSUME_HELD, 0, consumePayload, 0, consumePayload.length);
            check(rt.rings().serverCmd.tryPush(consumeBytes, 0, consumeBytes.length), "survival: push CMD_CONSUME_HELD");
            rt.drainServerCommandsForActor(9001L);
            checkEq(9001L, cmdActor[0], "survival: CMD_CONSUME_HELD sees bound actor");
            checkEq(2, cmdCount[0], "survival: CMD_CONSUME_HELD count");
            checkEq(1, cmdHand[0], "survival: CMD_CONSUME_HELD hand");
            checkEq(0L, rt.activeServerCommandActor(), "survival: activeServerCommandActor restored to 0");

            // 5b. Re-entrant dispatchCommandExec inside CMD_EXEC (mirroring Commands.performCommand
            // HEAD hook) must not reverse FIFO order or clobber serverCmdScratch; commands emitted during
            // the nested hook drain in the same outer loop after previously queued commands.
            final List<String> execOrder = new ArrayList<>();
            final List<String> scratchAfterHook = new ArrayList<>();
            final int[] nestedDrainCounts = new int[2];
            final long[] actorDuringOuter = new long[1];
            final boolean[] emittedFollowUp = new boolean[1];
            Runnable prevOnDispatch = b.onDispatch;
            b.onDispatch = () -> {
                if (!b.dispatchedHooks.isEmpty()
                    && b.dispatchedHooks.get(b.dispatchedHooks.size() - 1).longValue() == HostAbi.HOOK_COMMAND_EXEC
                    && !emittedFollowUp[0]) {
                    emittedFollowUp[0] = true;
                    byte[] dBytes = "/d".getBytes(StandardCharsets.UTF_8);
                    byte[] dRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, dBytes, 0, dBytes.length);
                    check(rt.rings().serverCmd.tryPush(dRec, 0, dRec.length), "fifo: push nested /d");
                }
            };
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    if (opcode == HostAbi.CMD_EXEC) {
                        String cmd = new String(payload, offset, length, StandardCharsets.UTF_8);
                        // Simulate performCommand HEAD hook firing before the command body runs.
                        rt.dispatchCommandExec(88L, 4, cmd);
                        nestedDrainCounts[0] += rt.drainServerCommands();
                        nestedDrainCounts[1] += rt.drainServerCommandsForActor(99L);
                        // Verify serverCmdScratch still holds this command's bytes (not overwritten by /b or /c).
                        scratchAfterHook.add(new String(payload, offset, length, StandardCharsets.UTF_8));
                        if ("/a".equals(cmd)) {
                            actorDuringOuter[0] = rt.activeServerCommandActor();
                        }
                        execOrder.add(cmd);
                        return true;
                    }
                    return false;
                }
            });
            for (String c : List.of("/a", "/b", "/c")) {
                byte[] cb = c.getBytes(StandardCharsets.UTF_8);
                byte[] rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, cb, 0, cb.length);
                check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "fifo: push " + c);
            }
            int drainedFifo = rt.drainServerCommandsForActor(77L);
            b.onDispatch = prevOnDispatch;
            checkEq(4, drainedFifo, "fifo: outer drain processes /a, /b, /c, and nested /d");
            check(List.of("/a", "/b", "/c", "/d").equals(execOrder),
                "fifo: CMD_EXEC executes in strict FIFO order, got " + execOrder);
            check(List.of("/a", "/b", "/c", "/d").equals(scratchAfterHook),
                "fifo: serverCmdScratch preserved across nested dispatchCommandExec, got " + scratchAfterHook);
            checkEq(0, nestedDrainCounts[0], "fifo: nested drainServerCommands returns 0");
            checkEq(0, nestedDrainCounts[1], "fifo: nested drainServerCommandsForActor returns 0");
            checkEq(77L, actorDuringOuter[0], "fifo: outer activeServerCommandActor preserved across nested hook");
            checkEq(0L, rt.activeServerCommandActor(), "fifo: activeServerCommandActor restored to 0");

            // 6. Single-save shutdown: onWorldSave (from saveAllChunks) -> onServerStop(dir, false) -> onDisconnect.
            AtomicInteger saves = new AtomicInteger();
            b.onDispatch = () -> {
                if (!b.dispatchedHooks.isEmpty()
                    && b.dispatchedHooks.get(b.dispatchedHooks.size() - 1).longValue() == HostAbi.HOOK_WORLD_SAVE) {
                    saves.incrementAndGet();
                }
            };
            Path worldDir = dir.resolve("saves").resolve("w1").toAbsolutePath();
            Files.createDirectories(worldDir);
            rt.onWorldLoad(worldDir);
            rt.onWorldSave(worldDir);
            checkEq(1, saves.get(), "survival: saveAllChunks saves once");
            rt.recordHandledItemUseOn(15, 0, 800L);
            rt.onServerStop(worldDir, false);
            checkEq(1, saves.get(), "survival: onServerStop(dir, false) skips duplicate save");
            check(rt.worldDir() == null, "survival: onServerStop(dir, false) clears worldDir");
            checkEq("", b.configs.get("world_dir"), "survival: onServerStop(dir, false) clears native world_dir");
            check(!rt.consumeHandledItemUseOn(15, 0, 800L), "survival: onServerStop clears useOn latches");
            int cfgAfterStop = b.setConfigCalls.get();
            rt.onServerStop(worldDir, false);
            rt.onDisconnect();
            checkEq(1, saves.get(), "survival: repeat onServerStop and onDisconnect do not save again");
            checkEq(cfgAfterStop, b.setConfigCalls.get(), "survival: repeat stop/disconnect skip redundant world_dir clear");
        } finally {
            rt.shutdown();
        }
    }

    private static void testComponentSerializerBindingAndEpoch(Path tmp) throws Exception {
        Path dir = Files.createDirectory(tmp.resolve("comp-ser-bind"));
        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), dir, HostAbi.MC_26_4_1, true, false, true);
        try {
            check(rt.componentSerializer() == null, "comp-ser: initially null");
            check(!rt.hasModernComponentPatchBridge(), "comp-ser: initially unbound");
            ComponentInternBridge.StackSerializer<String> dummy = new ComponentInternBridge.StackSerializer<String>() {
                @Override
                public byte[] encodeComponents(String stack) {
                    return ComponentInternBridge.emptyPatchBytes();
                }

                @Override
                public String decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
                    return "ok";
                }
            };
            rt.setComponentSerializer(dummy);
            check(rt.componentSerializer() == dummy, "comp-ser: installed");
            check(rt.hasModernComponentPatchBridge(), "comp-ser: bound true");
            long e0 = rt.componentBridgeEpoch();
            rt.onDisconnect();
            check(rt.componentBridgeEpoch() > e0, "comp-ser: epoch advances on disconnect");
            rt.setComponentSerializer(null);
            check(rt.componentSerializer() == null, "comp-ser: cleared");
            check(!rt.hasModernComponentPatchBridge(), "comp-ser: bound false after clear");
        } finally {
            rt.shutdown();
        }
    }

    private static byte[] makeI489Patch(String key, byte[] payload) {
        return ComponentInternBridge.encodePatchChecked(
            Collections.singletonList(ComponentInternBridge.ComponentEntry.present(key, payload)));
    }

    private static int drainMcd1IntoPeer(HostCoreRuntime rt, ComponentInternBridge peer, byte[] scratch) {
        DualSpscRing ring = rt.componentDeltaSpscRing();
        if (ring == null) {
            return 0;
        }
        int count = 0;
        for (;;) {
            int peek = ring.peekLength();
            if (peek < 0) {
                return count;
            }
            byte[] buf = peek <= scratch.length ? scratch : new byte[peek];
            int got = ring.tryPop(buf, 0, buf.length);
            if (got < 0) {
                return count;
            }
            int applied = peer.applyInternDelta(buf, 0, got);
            if (applied == ComponentInternBridge.META_ID_INVALID) {
                throw new AssertionError("i489: peer rejected MCD1 frame len=" + got + " at count=" + count);
            }
            count++;
        }
    }

    private static void testIssue489ComponentInternGraceEvictionAndChurn(Path tmp) throws Exception {
        Path dir = Files.createDirectory(tmp.resolve("i489-intern-evict"));
        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), dir, HostAbi.MC_26_4_1, true, false, true,
            65_536L, 131_072L, 65_536L, new HostDiagRing(256, 0L));
        try {
            ComponentInternBridge bridge = rt.componentBridge();
            checkEq(ComponentInternBridge.DEFAULT_GRACE_EPOCHS, bridge.graceEpochs(),
                "i489: runtime bridge defaults to 2 grace epochs");
            ComponentInternBridge peer = new ComponentInternBridge();
            byte[] deltaScratch = new byte[ComponentInternBridge.PACKET_MAX_PAYLOAD_BYTES];
            long[] ep = new long[1];

            // Register player and capture applied inventory commands.
            long pid = 77L;
            long swordHash = Xxh64.hash("minecraft:diamond_sword");
            rt.playerInvSync().registerPlayer(pid);
            final ArrayList<PlayerInvSync.ValidatedCommand> appliedCmds = new ArrayList<PlayerInvSync.ValidatedCommand>();
            final ArrayList<byte[]> issueWhileDraining = new ArrayList<byte[]>();
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onApplyInventoryCommand(PlayerInvSync.ValidatedCommand command) {
                    appliedCmds.add(command);
                    for (byte[] rec : issueWhileDraining) {
                        if (!rt.rings().serverCmd.tryPush(rec)) {
                            throw new AssertionError("i489: failed pushing backlog cmd");
                        }
                    }
                    issueWhileDraining.clear();
                    return true;
                }
            });

            // Pin 1 still-held slot item (JVM-range) and 1 mod-owned CMD_COMPONENT_INTERN (Blood-range).
            byte[] heldBytes = makeI489Patch(ComponentInternBridge.KEY_CUSTOM_NAME,
                "held-forever".getBytes(StandardCharsets.UTF_8));
            int heldId = bridge.internCanonicalAtEpoch(heldBytes, 0, heldBytes.length, ep);
            long heldEpoch = ep[0];
            int modPinnedId = 0x8000_0489;
            byte[] modBytes = makeI489Patch(ComponentInternBridge.KEY_CUSTOM_NAME,
                "mod-pinned".getBytes(StandardCharsets.UTF_8));
            byte[] ciPayload = HostCoreRuntime.encodeComponentInternPayload(modPinnedId, 0, modBytes);
            byte[] ciRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_COMPONENT_INTERN, 0, ciPayload, 0, ciPayload.length);
            check(rt.rings().serverCmd.tryPush(ciRec), "i489: push CMD_COMPONENT_INTERN");
            rt.onServerTick();
            drainMcd1IntoPeer(rt, peer, deltaScratch);
            checkEq(1, bridge.refCount(modPinnedId), "i489: mod-pinned refCount == 1");

            // 1. Churn 70,000 distinct items through slot 0 across ticks/drains.
            final int total = 70_000;
            int slotMeta = ComponentInternBridge.META_ID_EMPTY;
            long slotEpoch = 0L;
            int firstId = 0;
            byte[] firstBytes = null;
            int prevId = heldId;
            byte[] dmgBuf = new byte[4];
            for (int i = 0; i < total; i++) {
                ComponentInternBridge.putI32Le(dmgBuf, 0, i + 1);
                byte[] patch = makeI489Patch(ComponentInternBridge.KEY_DAMAGE, dmgBuf);
                int id = bridge.internCanonicalAtEpoch(patch, 0, patch.length, ep);
                if (!ComponentInternBridge.isJvmMetaId(id) || id <= prevId) {
                    throw new AssertionError("i489: churn " + i + " bad metaId=" + id + " prev=" + prevId
                        + " size=" + bridge.size() + " pinned=" + bridge.pinnedCount()
                        + " grace=" + bridge.graceCount() + " evictable=" + bridge.evictableCount());
                }
                if (i == 0) {
                    firstId = id;
                    firstBytes = patch;
                }
                if (slotMeta != ComponentInternBridge.META_ID_EMPTY) {
                    if (!bridge.releaseAtEpoch(slotMeta, slotEpoch)) {
                        throw new AssertionError("i489: release failed for slotMeta=" + slotMeta);
                    }
                }
                slotMeta = id;
                slotEpoch = ep[0];
                prevId = id;
                if (i == ComponentInternBridge.DEFAULT_MAX_ENTRIES - 3) {
                    checkEq(0L, bridge.evictedCount(), "i489: zero evictions before table reaches 65,536");
                    checkEq(ComponentInternBridge.DEFAULT_MAX_ENTRIES, bridge.size(), "i489: filled to 65,536");
                }
                if ((i + 1) % 500 == 0) {
                    drainMcd1IntoPeer(rt, peer, deltaScratch);
                    rt.onServerTick();
                }
            }
            drainMcd1IntoPeer(rt, peer, deltaScratch);
            checkEq(ComponentInternBridge.DEFAULT_MAX_ENTRIES, bridge.size(), "i489: bounded at 65,536 entries");
            checkEq(3, bridge.pinnedCount(), "i489: only held + mod-pinned + current slot remain pinned");
            checkEq((long) (total + 2 - ComponentInternBridge.DEFAULT_MAX_ENTRIES), bridge.evictedCount(),
                "i489: exact eviction count after 70,000 items");
            check(Arrays.equals(heldBytes, bridge.lookupBytes(heldId)), "i489: held slot never evicted");
            check(Arrays.equals(modBytes, bridge.lookupBytes(modPinnedId)), "i489: component_intern never evicted");
            check(!bridge.contains(firstId), "i489: oldest released item evicted");
            // Peer reflects every live JVM-range entry (all 65,536 minus 1 Blood-range mod-pinned entry).
            checkEq(ComponentInternBridge.DEFAULT_MAX_ENTRIES - 1, peer.size(), "i489: MCD1 peer size matches JVM entries");
            check(peer.contains(heldId) && peer.contains(slotMeta) && !peer.contains(firstId),
                "i489: MCD1 peer matches live and evicted IDs");

            // 2. Evicted stale meta_id fails closed across set_player_slot, set_carried, and drop_item.
            byte[] badSet = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, swordHash, pid, firstId);
            byte[] badCarry = PlayerInvSync.encodeSetCarriedCmd(1, firstId, swordHash, pid);
            byte[] badDrop = PlayerInvSync.encodeDropItemCmd(1, firstId, swordHash, pid);
            checkEq(PlayerInvSync.RejectReason.UNKNOWN_META_ID,
                PlayerInvSync.validateCommand(HostAbi.CMD_SET_PLAYER_SLOT, pid, badSet, 0, badSet.length, bridge, 1).rejectReason(),
                "i489: set_player_slot rejects evicted meta_id");
            checkEq(PlayerInvSync.RejectReason.UNKNOWN_META_ID,
                PlayerInvSync.validateCommand(HostAbi.CMD_SET_CARRIED, pid, badCarry, 0, badCarry.length, bridge, 1).rejectReason(),
                "i489: set_carried rejects evicted meta_id");
            checkEq(PlayerInvSync.RejectReason.UNKNOWN_META_ID,
                PlayerInvSync.validateCommand(HostAbi.CMD_DROP_ITEM, pid, badDrop, 0, badDrop.length, bridge, 1).rejectReason(),
                "i489: drop_item rejects evicted meta_id");

            // 3. Re-interning evicted bytes assigns a fresh monotonic ID and syncs cleanly to peer.
            int reinterned = bridge.internCanonicalTransient(firstBytes);
            check(reinterned > slotMeta && reinterned != firstId, "i489: re-interned item never aliases evicted ID");
            drainMcd1IntoPeer(rt, peer, deltaScratch);
            check(Arrays.equals(firstBytes, peer.lookupBytes(reinterned)), "i489: peer stores re-interned item");

            // 4. In-flight command referencing a just-released meta_id resolves during the grace window.
            int inFlightId = slotMeta;
            byte[] inFlightBytes = bridge.lookupBytes(inFlightId);
            check(bridge.releaseAtEpoch(inFlightId, slotEpoch), "i489: release in-flight slotMeta");
            byte[] okSet = PlayerInvSync.encodeSetPlayerSlotCmd(2, 1, swordHash, pid, inFlightId);
            byte[] okRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, okSet, 0, okSet.length);
            check(rt.rings().serverCmd.tryPush(okRec), "i489: enqueue in-flight CMD_SET_PLAYER_SLOT");
            // Force another eviction while inFlightId is in grace; inFlightId must survive.
            byte[] extra = makeI489Patch(ComponentInternBridge.KEY_CUSTOM_NAME, "after-release".getBytes(StandardCharsets.UTF_8));
            check(ComponentInternBridge.isJvmMetaId(bridge.internCanonicalTransient(extra)), "i489: insert during grace");
            drainMcd1IntoPeer(rt, peer, deltaScratch);
            rt.onServerTick();
            checkEq(1, appliedCmds.size(), "i489: in-flight command applied during grace window");
            checkEq(inFlightId, appliedCmds.get(0).metaId(), "i489: in-flight command preserved meta_id");
            check(Arrays.equals(inFlightBytes, bridge.lookupBytes(inFlightId)), "i489: in-flight bytes intact");

            // 5. Command-ring backlog (> 1024 records issued while draining) holds drainEpoch until serverCmd drains to empty.
            long epBeforeBacklog = bridge.drainEpoch();
            byte[] noopSet = PlayerInvSync.encodeSetPlayerSlotCmd(3, 0, 0L, pid, 0);
            byte[] noopRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, noopSet, 0, noopSet.length);
            for (int i = 0; i < 1025; i++) {
                issueWhileDraining.add(noopRec);
            }
            check(rt.rings().serverCmd.tryPush(noopRec), "i489: push the command that issues the backlog");
            long oneCommand = rt.rings().serverCmd.usedBytes();
            rt.onServerTick();
            checkEq(oneCommand, rt.rings().serverCmd.usedBytes(), "i489: 1 backlog command remains after tick 1");
            checkEq(epBeforeBacklog, bridge.drainEpoch(), "i489: drainEpoch held while serverCmd non-empty");
            rt.onServerTick();
            check(rt.rings().serverCmd.peekLength() < 0, "i489: backlog drained to empty on tick 2");
            checkEq(epBeforeBacklog + 1L, bridge.drainEpoch(), "i489: drainEpoch advances once serverCmd empties");

            // 6. Same-tick overflow (65,536 unreferenced in-grace entries) fails closed until 2 ticks drain.
            rt.onDisconnect();
            peer.clear();
            checkEq(0, bridge.size(), "i489: disconnect clears bridge");
            checkEq(0L, bridge.drainEpoch(), "i489: disconnect resets drainEpoch");
            check(!bridge.releaseAtEpoch(heldId, heldEpoch), "i489: stale release after disconnect is no-op");
            int sameTickFirst = 0;
            for (int i = 0; i < ComponentInternBridge.DEFAULT_MAX_ENTRIES; i++) {
                ComponentInternBridge.putI32Le(dmgBuf, 0, i + 1);
                byte[] patch = makeI489Patch(ComponentInternBridge.KEY_DAMAGE, dmgBuf);
                int id = bridge.internCanonicalTransient(patch);
                if (!ComponentInternBridge.isJvmMetaId(id)) {
                    throw new AssertionError("i489: same-tick fill failed at " + i);
                }
                if (i == 0) {
                    sameTickFirst = id;
                }
                if ((i + 1) % 500 == 0) {
                    drainMcd1IntoPeer(rt, peer, deltaScratch);
                }
            }
            drainMcd1IntoPeer(rt, peer, deltaScratch);
            ComponentInternBridge.putI32Le(dmgBuf, 0, 999_999);
            byte[] overflowPatch = makeI489Patch(ComponentInternBridge.KEY_DAMAGE, dmgBuf);
            checkEq(ComponentInternBridge.META_ID_INVALID, bridge.internCanonicalTransient(overflowPatch),
                "i489: same-tick 65,537th item fails closed while all entries are in grace");
            check(bridge.contains(sameTickFirst), "i489: same-tick overflow preserves in-grace item");
            rt.onServerTick();
            checkEq(ComponentInternBridge.META_ID_INVALID, bridge.internCanonicalTransient(overflowPatch),
                "i489: still fails closed after only 1 drain tick");
            rt.onServerTick();
            int afterGraceId = bridge.internCanonicalTransient(overflowPatch);
            check(ComponentInternBridge.isJvmMetaId(afterGraceId), "i489: succeeds after 2 drain ticks");
            check(!bridge.contains(sameTickFirst), "i489: oldest evicted once grace elapsed");
            drainMcd1IntoPeer(rt, peer, deltaScratch);
            check(!peer.contains(sameTickFirst) && peer.contains(afterGraceId), "i489: peer matches post-grace eviction");

            // 7. 16 MiB byte-budget eviction (200 x ~100 KiB = ~20 MiB > 16 MiB, well below 65,536 entries).
            rt.onDisconnect();
            peer.clear();
            long evictedBeforeBytes = bridge.evictedCount();
            byte[] bigPayload = new byte[100 * 1024];
            bigPayload[0] = (byte) 0x7F;
            byte[] bigHeld = makeI489Patch("marrow:blob", bigPayload);
            int bigHeldId = bridge.internCanonicalAtEpoch(bigHeld, 0, bigHeld.length, ep);
            bigPayload[0] = (byte) 0x7E;
            byte[] bigMod = makeI489Patch("marrow:blob", bigPayload);
            check(bridge.insertWithId(modPinnedId, bigMod, 0, bigMod.length), "i489: insert big mod-pinned");
            drainMcd1IntoPeer(rt, peer, deltaScratch);
            int bigFirstId = 0;
            int bigPrev = ComponentInternBridge.META_ID_EMPTY;
            long bigPrevEp = 0L;
            for (int i = 0; i < 200; i++) {
                bigPayload[0] = 0;
                ComponentInternBridge.putI32Le(bigPayload, 4, i + 1);
                byte[] patch = makeI489Patch("marrow:blob", bigPayload);
                int id = bridge.internCanonicalAtEpoch(patch, 0, patch.length, ep);
                if (!ComponentInternBridge.isJvmMetaId(id)) {
                    throw new AssertionError("i489: 16 MiB churn failed at " + i + " liveBytes=" + bridge.liveBytes());
                }
                if (i == 0) {
                    bigFirstId = id;
                }
                if (bigPrev != ComponentInternBridge.META_ID_EMPTY) {
                    bridge.releaseAtEpoch(bigPrev, bigPrevEp);
                }
                bigPrev = id;
                bigPrevEp = ep[0];
                drainMcd1IntoPeer(rt, peer, deltaScratch);
                rt.onServerTick();
            }
            check(bridge.liveBytes() <= ComponentInternBridge.DEFAULT_MAX_BYTES,
                "i489: liveBytes stays <= 16 MiB (" + bridge.liveBytes() + ")");
            check(bridge.evictedCount() > evictedBeforeBytes, "i489: byte budget triggered evictions");
            check(bridge.size() < 200, "i489: evicted well before 65,536 entry cap");
            check(!bridge.contains(bigFirstId) && !peer.contains(bigFirstId), "i489: oldest big patch evicted");
            check(bridge.contains(bigHeldId) && bridge.contains(modPinnedId), "i489: big held + mod-pinned kept");
            checkEq(bridge.size() - 1, peer.size(), "i489: peer matches JVM entries after 16 MiB eviction");
        } finally {
            rt.shutdown();
        }

        // 8. Remote client advances drainEpoch on onClientTick; integrated server lets onServerTick own it.
        Path cliDir = Files.createDirectory(tmp.resolve("i489-client-epoch"));
        HostCoreRuntime cli = new HostCoreRuntime(
            NativeBackend.create(), cliDir, HostAbi.MC_26_4_1, true, false, false);
        try {
            checkEq(0L, cli.componentBridge().drainEpoch(), "i489: client initial drainEpoch 0");
            cli.onClientTick();
            checkEq(1L, cli.componentBridge().drainEpoch(), "i489: remote client advances drainEpoch on client tick");
            cli.onServerTick();
            checkEq(2L, cli.componentBridge().drainEpoch(), "i489: integrated server advances drainEpoch on server tick");
            cli.onClientTick();
            checkEq(2L, cli.componentBridge().drainEpoch(), "i489: client tick does not advance while local server active");
            cli.onServerStop();
            checkEq(0L, cli.componentBridge().drainEpoch(), "i489: onServerStop resets drainEpoch");
            cli.onClientTick();
            checkEq(1L, cli.componentBridge().drainEpoch(), "i489: client tick resumes advancing after server stop");
        } finally {
            cli.shutdown();
        }
    }

    private static byte[] encodeAssetReloadWire(long seq, int flags, List<String> updated, List<String> deleted) {
        int size = 16;
        List<byte[]> uBytes = new ArrayList<byte[]>(updated.size());
        for (String s : updated) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            uBytes.add(b);
            size += 4 + b.length;
        }
        List<byte[]> dBytes = new ArrayList<byte[]>(deleted.size());
        for (String s : deleted) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            dBytes.add(b);
            size += 4 + b.length;
        }
        ByteBuffer bb = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt((int) seq);
        bb.putInt(flags);
        bb.putInt(updated.size());
        bb.putInt(deleted.size());
        for (byte[] b : uBytes) {
            bb.putInt(b.length);
            bb.put(b);
        }
        for (byte[] b : dBytes) {
            bb.putInt(b.length);
            bb.put(b);
        }
        return bb.array();
    }

    private static void testIssue294AgentAssetReload(Path tmp) throws Exception {
        // 1. Wire decoder validation.
        check(HostCoreRuntime.decodeAgentAssetReload(null) == null, "i294 null wire rejected");
        check(HostCoreRuntime.decodeAgentAssetReload(new byte[15]) == null, "i294 short wire rejected");
        check(HostCoreRuntime.decodeAgentAssetReload(
            encodeAssetReloadWire(0L, 1, List.of("assets/ember/a.png"), List.of())) == null, "i294 seq 0 rejected");
        check(HostCoreRuntime.decodeAgentAssetReload(
            encodeAssetReloadWire(1L, 4, List.of("assets/ember/a.png"), List.of())) == null, "i294 bad flag rejected");
        HostCoreRuntime.AssetReloadRequest decData = HostCoreRuntime.decodeAgentAssetReload(
            encodeAssetReloadWire(2L, 3, List.of("data/ember/recipe/a.json"), List.of()));
        check(decData != null && decData.reload() && decData.serverData(), "i684 data+reload flags decoded");
        HostCoreRuntime.AssetReloadRequest decDataStage = HostCoreRuntime.decodeAgentAssetReload(
            encodeAssetReloadWire(3L, 2, List.of("data/ember/recipe/a.json"), List.of()));
        check(decDataStage != null && !decDataStage.reload() && decDataStage.serverData(), "i684 data stage flag decoded");
        check(HostCoreRuntime.decodeAgentAssetReload(
            encodeAssetReloadWire(1L, 1, List.of(), List.of())) == null, "i294 empty request rejected");
        byte[] validWire = encodeAssetReloadWire(
            0xFFFF_FFF0L, 1, List.of("assets/ember/lang/en_us.json"), List.of("assets/ember/lang/old.json"));
        HostCoreRuntime.AssetReloadRequest dec = HostCoreRuntime.decodeAgentAssetReload(validWire);
        check(dec != null && dec.seq() == 0xFFFF_FFF0L && dec.reload(), "i294 unsigned seq and reload flag");
        checkEq(1, dec.updated().size(), "i294 updated count");
        checkEq(1, dec.deleted().size(), "i294 deleted count");
        check(HostCoreRuntime.decodeAgentAssetReload(Arrays.copyOf(validWire, validWire.length + 1)) == null,
            "i294 trailing byte rejected");
        check(HostCoreRuntime.decodeAgentAssetReload(Arrays.copyOf(validWire, validWire.length - 1)) == null,
            "i294 truncated string rejected");
        byte[] badUtf8 = encodeAssetReloadWire(1L, 1, List.of("assets/ember/a.png"), List.of());
        badUtf8[badUtf8.length - 1] = (byte) 0xFF;
        check(HostCoreRuntime.decodeAgentAssetReload(badUtf8) == null, "i294 invalid UTF-8 rejected");

        // 2. Agent-disabled runtime skips querying native backend.
        MockBackend offB = new MockBackend();
        HostCoreRuntime offRt = new HostCoreRuntime(offB, tmp.resolve("i294-off"), HostAbi.MC_26_4_1, true, false, false);
        try {
            check(offRt.init(0L), "i294 off init");
            offRt.servicePendingAssetReloads();
            checkEq(0, offB.agentAssetReloadQueries.get(), "i294 agent-off skips query");
        } finally {
            offRt.shutdown();
        }

        // 3. Dedicated server returns reloaded:false with clear reason and never modifies VirtualPackV2.
        MockBackend srvB = new MockBackend();
        Path srvDir = tmp.resolve("i294-srv");
        HostCoreRuntime srvRt = new HostCoreRuntime(srvB, srvDir, HostAbi.MC_26_4_1, true, true, true);
        try {
            check(srvRt.init(0L), "i294 server init");
            srvB.agentAssetReloadResponse = encodeAssetReloadWire(
                7L, 1, List.of("assets/ember/lang/en_us.json"), List.of());
            srvRt.onServerTick();
            String reply = srvB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(reply != null && reply.contains("\"seq\":7") && reply.contains("\"status\":200")
                && reply.contains("\"reloaded\":false") && reply.contains("dedicated server"),
                "i294 dedicated server reports reloaded:false: " + reply);
            checkEq(0, srvRt.getVirtualPack().devAssetOverrideCount(), "i294 dedicated server leaves vpack untouched");
        } finally {
            srvRt.shutdown();
        }

        // 4. Client runtime: stage-only, async reload, delete, not-ready, failure, timeout, traversal, missing, 413, retry.
        MockBackend cliB = new MockBackend();
        Path cliDir = tmp.resolve("i294-cli");
        Path stagedLang = cliDir.resolve(".marrow/dev/assets/ember/lang/en_us.json");
        Files.createDirectories(stagedLang.getParent());
        Files.writeString(stagedLang, "{\"k\":\"v1\"}", StandardCharsets.UTF_8);

        HostCoreRuntime cliRt = new HostCoreRuntime(cliB, cliDir, HostAbi.MC_26_4_1, true, true, false);
        try {
            check(cliRt.init(0L), "i294 client init");
            AtomicInteger reloadCalls = new AtomicInteger();
            final List<java.util.concurrent.CompletableFuture<Void>> futBox =
                new ArrayList<java.util.concurrent.CompletableFuture<Void>>();
            cliRt.setClientResourceReloader(() -> {
                reloadCalls.incrementAndGet();
                return futBox.get(futBox.size() - 1);
            });

            // 4a. reload:false stages override without calling reloader.
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                1L, 0, List.of("assets/ember/lang/en_us.json"), List.of());
            cliRt.servicePendingAssetReloads(1_000_000_000L);
            String r1 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r1 != null && r1.contains("\"seq\":1") && r1.contains("\"staged\":true")
                && r1.contains("\"reloaded\":false"), "i294 stage-only reply: " + r1);
            checkEq(0, reloadCalls.get(), "i294 stage-only skips reloader");
            checkEq("{\"k\":\"v1\"}",
                new String(cliRt.getVirtualPack().getResource("ember", "lang/en_us.json"), StandardCharsets.UTF_8),
                "i294 staged override visible in vpack");

            // 4b. reload:true with async future stays in-flight until completed.
            Files.writeString(stagedLang, "{\"k\":\"v2\"}", StandardCharsets.UTF_8);
            java.util.concurrent.CompletableFuture<Void> f2 = new java.util.concurrent.CompletableFuture<>();
            futBox.add(f2);
            cliB.configs.remove(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                2L, 1, List.of("assets/ember/lang/en_us.json"), List.of());
            cliRt.servicePendingAssetReloads(2_000_000_000L);
            checkEq(1, reloadCalls.get(), "i294 reloader invoked once");
            check(cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT) == null, "i294 still in flight");
            int qBefore = cliB.agentAssetReloadQueries.get();
            cliRt.servicePendingAssetReloads(2_100_000_000L);
            checkEq(qBefore, cliB.agentAssetReloadQueries.get(), "i294 does not poll while reload is in flight");
            f2.complete(null);
            cliRt.servicePendingAssetReloads(2_250_000_000L);
            String r2 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r2 != null && r2.contains("\"seq\":2") && r2.contains("\"reloaded\":true")
                && r2.contains("\"ms\":250"), "i294 async reload success: " + r2);
            checkEq("{\"k\":\"v2\"}",
                new String(cliRt.getVirtualPack().getResource("ember", "lang/en_us.json"), StandardCharsets.UTF_8),
                "i294 updated override v2");

            // 4c. Delete removes override and reloads.
            futBox.add(java.util.concurrent.CompletableFuture.completedFuture(null));
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                3L, 1, List.of(), List.of("assets/ember/lang/en_us.json"));
            cliRt.servicePendingAssetReloads(3_000_000_000L);
            String r3 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r3 != null && r3.contains("\"seq\":3") && r3.contains("\"reloaded\":true")
                && r3.contains("\"deleted\":1"), "i294 delete reload: " + r3);
            check(cliRt.getVirtualPack().getResource("ember", "lang/en_us.json") == null, "i294 override deleted");

            // 4d. Reloader failure -> reloaded:false with message.
            futBox.add(java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("atlas boom")));
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                4L, 1, List.of("assets/ember/lang/en_us.json"), List.of());
            cliRt.servicePendingAssetReloads(4_000_000_000L);
            String r4 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r4 != null && r4.contains("\"seq\":4") && r4.contains("\"reloaded\":false")
                && r4.contains("atlas boom"), "i294 reload failure: " + r4);

            // 4e. Reloader timeout -> reloaded:false with timed out reason.
            futBox.add(new java.util.concurrent.CompletableFuture<>());
            cliB.configs.remove(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                5L, 1, List.of("assets/ember/lang/en_us.json"), List.of());
            long t5 = 5_000_000_000L;
            cliRt.servicePendingAssetReloads(t5);
            check(cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT) == null, "i294 pending before timeout");
            cliRt.servicePendingAssetReloads(t5 + HostCoreRuntime.AGENT_ASSET_RELOAD_TIMEOUT_NANOS);
            String r5 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r5 != null && r5.contains("\"seq\":5") && r5.contains("\"reloaded\":false")
                && r5.contains("timed out"), "i294 timeout reply: " + r5);

            // 4f. Traversal path -> 400, missing file -> 400, oversized file -> 413.
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                6L, 1, List.of("assets/ember/../evil.png"), List.of());
            cliRt.servicePendingAssetReloads(40_000_000_000L);
            String r6 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r6 != null && r6.contains("\"seq\":6") && r6.contains("\"status\":400")
                && r6.contains("\"reloaded\":false"), "i294 traversal 400: " + r6);

            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                7L, 1, List.of("assets/ember/lang/missing.json"), List.of());
            cliRt.servicePendingAssetReloads(41_000_000_000L);
            String r7 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r7 != null && r7.contains("\"seq\":7") && r7.contains("\"status\":400")
                && r7.contains("not found"), "i294 missing 400: " + r7);

            Path big = cliDir.resolve(".marrow/dev/assets/ember/sounds/big.ogg");
            Files.createDirectories(big.getParent());
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(big.toFile(), "rw")) {
                raf.setLength(VirtualPackV2.MAX_DEV_OVERRIDE_FILE_BYTES + 1L);
            }
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                8L, 1, List.of("assets/ember/sounds/big.ogg"), List.of());
            cliRt.servicePendingAssetReloads(42_000_000_000L);
            String r8 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r8 != null && r8.contains("\"seq\":8") && r8.contains("\"status\":413")
                && r8.contains("16 MiB"), "i294 oversized 413: " + r8);
            Files.deleteIfExists(big);

            // 4g. Reloader not installed -> reloaded:false, and transient setConfig rejection retries.
            cliRt.setClientResourceReloader(null);
            cliB.configs.remove(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            cliB.rejectConfigKey = HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT;
            cliB.rejectConfigRc = -4;
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                9L, 1, List.of("assets/ember/lang/en_us.json"), List.of());
            cliRt.servicePendingAssetReloads(43_000_000_000L);
            check(cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT) == null, "i294 queued on -4");
            cliB.rejectConfigKey = null;
            cliRt.servicePendingAssetReloads(44_000_000_000L);
            String r9 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r9 != null && r9.contains("\"seq\":9") && r9.contains("\"reloaded\":false")
                && r9.contains("not ready"), "i294 retried not-ready reply: " + r9);
        } finally {
            cliRt.shutdown();
        }
    }

    private static void testIssue341AgentAssetReloadErrors(Path tmp) throws Exception {
        // 1. AssetReloadResult invariants: sorted, deduplicated, forces reloaded=false, sanitizes/bounds reason.
        String longDirty = "bad\nline\twith\u0000ctrl " + "x".repeat(700);
        HostCoreRuntime.AssetReloadResult res = new HostCoreRuntime.AssetReloadResult(
            1L, 200, true, false, true, 12L, 1, 0, longDirty,
            List.of(
                "assets/devprobe/models/block/z.json",
                "assets/devprobe/models/block/a.json",
                "assets/devprobe/models/block/z.json"
            )
        );
        check(!res.reloaded(), "i341 non-empty failed forces reloaded=false");
        check(res.assetsReloaded(), "i341 preserves assetsReloaded=true");
        check(List.of("assets/devprobe/models/block/a.json", "assets/devprobe/models/block/z.json").equals(res.failed()),
            "i341 failed sorted and deduplicated: " + res.failed());
        check(res.reason().length() <= HostCoreRuntime.MAX_ASSET_RELOAD_REASON_CHARS
            && !res.reason().contains("\n") && !res.reason().contains("\t") && res.reason().indexOf('\0') < 0,
            "i341 reason bounded and control-free: " + res.reason());
        String resJson = res.toJson();
        check(resJson.contains("\"reloaded\":false")
            && resJson.contains("\"assets_reloaded\":true")
            && resJson.contains("\"failed\":[\"assets/devprobe/models/block/a.json\",\"assets/devprobe/models/block/z.json\"]"),
            "i341 toJson encodes failed + assets_reloaded: " + resJson);

        // 2. Direct unit tests for vanilla 26.4.1 reload-time log matcher.
        String sampleLog = String.join("\r\n",
            "[12:00:00] [Render thread/INFO]: [System] [CHAT] [Worker-Main-1/ERROR]: Failed to load model devprobe:models/block/ok.json",
            "[12:00:00] [Worker-Main-1/ERROR]: Failed to load model othermod:models/block/cube.json",
            "[12:00:00] [Worker-Main-1/ERROR]: Failed to load model devprobe:models/block/unchanged.json",
            "[12:00:00] [Worker-Main-1/ERROR]: Failed to load model devprobe:models/block/ok.json.bak",
            "[12:00:00] [Worker-Main-1/WARN]: Missing block model: devprobe:block/ok_top",
            "[12:00:00] [Worker-Main-1/WARN]: Missing block model: mydevprobe:block/ok",
            "[12:00:00] [Worker-Main-1/WARN]: Texture devprobe:block/ok with size 16x16 limits mip level from 4 to 0",
            "[12:00:00] [Worker-Main-1/WARN]: Invalid sounds.json in resourcepack: 'file/other.zip'",
            "[12:00:00] [Worker-Main-1/WARN]: Failed to load translations for en_us from pack file/other.zip",
            "[Worker-Main-2/ERROR]: Failed to load model devprobe:models/block/cube.json",
            "com.google.gson.JsonSyntaxException: Expected elements to be a JsonArray, was \"bad\"",
            "\tat net.minecraft.client.resources.model.ModelManager.load(ModelManager.java:1)",
            "[12:00:01] [Worker-Main-2/WARN]: Missing block model: devprobe:block/cube",
            "[12:00:01] [Worker-Main-2/WARN]: Missing block model: minecraft:block/nope",
            "[12:00:01] [Worker-Main-3/ERROR]: Failed to load blockstate definition devprobe:bad_bs from pack marrow:virtual",
            "[12:00:01] [Worker-Main-3/ERROR]: Couldn't parse item model 'devprobe:items/wand.json' from pack 'marrow:virtual': bad type",
            "[12:00:01] [Worker-Main-3/ERROR]: Using missing texture, unable to load devprobe:block/corrupt",
            "[12:00:01] [Worker-Main-3/ERROR]: Unable to parse metadata from devprobe:block/anim",
            "[12:00:01] [Worker-Main-3/WARN]: Invalid sounds.json in resourcepack: 'marrow:virtual'",
            "[12:00:01] [Worker-Main-3/WARN]: Failed to load translations for en_us from pack marrow:virtual",
            "[12:00:01] [Worker-Main-3/WARN]: Model devprobe:block/loop ignored due to cyclic dependency"
        );
        List<String> changed = List.of(
            "assets/devprobe/models/block/ok.json",
            "assets/devprobe/textures/block/ok.png",
            "assets/devprobe/models/block/cube.json",
            "assets/devprobe/blockstates/cube.json",
            "assets/devprobe/models/block/child.json",
            "assets/devprobe/blockstates/bad_bs.json",
            "assets/devprobe/items/wand.json",
            "assets/devprobe/textures/block/corrupt.png",
            "assets/devprobe/textures/block/anim.png",
            "assets/devprobe/textures/block/anim.png.mcmeta",
            "assets/devprobe/sounds.json",
            "assets/devprobe/lang/en_us.json",
            "assets/devprobe/models/block/loop.json"
        );
        Map<String, List<String>> refs = Map.of(
            "devprobe:block/cube", List.of("assets/devprobe/blockstates/cube.json"),
            "minecraft:block/nope", List.of("assets/devprobe/models/block/child.json")
        );
        java.util.TreeMap<String, String> hits = HostCoreRuntime.matchAssetReloadLogErrors(sampleLog, changed, refs);
        check(!hits.containsKey("assets/devprobe/models/block/ok.json"), "i341 ignores chat spoof and prefix collisions");
        check(!hits.containsKey("assets/devprobe/textures/block/ok.png"), "i341 ignores harmless mipmap warning");
        check(!hits.containsKey("assets/devprobe/blockstates/cube.json"),
            "i341 does not blame blockstate when referenced model itself failed");
        check(!hits.containsKey("assets/devprobe/textures/block/anim.png"),
            "i341 metadata error blames .mcmeta not .png");
        check(hits.get("assets/devprobe/models/block/cube.json") != null
            && hits.get("assets/devprobe/models/block/cube.json").contains("Failed to load model devprobe:models/block/cube.json")
            && hits.get("assets/devprobe/models/block/cube.json").contains("JsonSyntaxException"),
            "i341 captures model error + exception summary: " + hits.get("assets/devprobe/models/block/cube.json"));
        check(hits.containsKey("assets/devprobe/models/block/child.json"), "i341 maps missing parent model to child");
        check(hits.containsKey("assets/devprobe/blockstates/bad_bs.json"), "i341 captures blockstate error");
        check(hits.containsKey("assets/devprobe/items/wand.json"), "i341 captures item model error");
        check(hits.containsKey("assets/devprobe/textures/block/corrupt.png"), "i341 captures corrupt png error");
        check(hits.containsKey("assets/devprobe/textures/block/anim.png.mcmeta"), "i341 captures mcmeta error");
        check(hits.containsKey("assets/devprobe/sounds.json"), "i341 captures marrow:virtual sounds.json error");
        check(hits.containsKey("assets/devprobe/lang/en_us.json"), "i341 captures marrow:virtual lang error");
        check(hits.containsKey("assets/devprobe/models/block/loop.json"), "i341 captures cyclic model error");
        checkEq(9, hits.size(), "i341 exact hit count without unrelated mods");

        // Unrelated pack errors alone do not flag sounds.json or lang/en_us.json.
        String otherPackLog =
            "[12:00:00] [Worker-Main-1/WARN]: Invalid sounds.json in resourcepack: 'file/other.zip'\n"
            + "[12:00:00] [Worker-Main-1/WARN]: Failed to load translations for en_us from pack file/other.zip\n"
            + "[12:00:00] [Worker-Main-1/ERROR]: Failed to load model othermod:models/block/cube.json\n";
        check(HostCoreRuntime.matchAssetReloadLogErrors(
            otherPackLog,
            List.of("assets/devprobe/sounds.json", "assets/devprobe/lang/en_us.json", "assets/devprobe/models/block/cube.json"),
            Map.of()
        ).isEmpty(), "i341 ignores other resourcepack and other mod errors");

        // 3. End-to-end HostCoreRuntime flow: preserve previous good override, mixed batch, logs/latest.log delta.
        MockBackend cliB = new MockBackend();
        Path cliDir = tmp.resolve("i341-cli");
        Path latestLog = cliDir.resolve("logs/latest.log");
        Files.createDirectories(latestLog.getParent());
        // Pre-existing error BEFORE the reload window must be ignored.
        Files.writeString(latestLog,
            "[11:59:59] [Worker-Main-1/ERROR]: Failed to load model devprobe:models/block/cube.json\n",
            StandardCharsets.UTF_8);

        Path cubeFile = cliDir.resolve(".marrow/dev/assets/devprobe/models/block/cube.json");
        Path langFile = cliDir.resolve(".marrow/dev/assets/devprobe/lang/en_us.json");
        Path texFile = cliDir.resolve(".marrow/dev/assets/devprobe/textures/block/cube.png");
        Path metaFile = cliDir.resolve(".marrow/dev/assets/devprobe/textures/block/cube.png.mcmeta");
        Files.createDirectories(cubeFile.getParent());
        Files.createDirectories(langFile.getParent());
        Files.createDirectories(texFile.getParent());

        byte[] goodPng = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBASc4220AAAAASUVORK5CYII="
        );
        String goodCube = "{\"parent\":\"minecraft:block/cube_all\"}";
        Files.writeString(cubeFile, goodCube, StandardCharsets.UTF_8);
        Files.write(texFile, goodPng);

        HostCoreRuntime cliRt = new HostCoreRuntime(cliB, cliDir, HostAbi.MC_26_4_1, true, true, false);
        try {
            check(cliRt.init(0L), "i341 init");
            AtomicInteger reloadCalls = new AtomicInteger();
            final List<java.util.concurrent.CompletableFuture<Void>> futBox =
                new ArrayList<java.util.concurrent.CompletableFuture<Void>>();
            cliRt.setClientResourceReloader(() -> {
                reloadCalls.incrementAndGet();
                return futBox.get(futBox.size() - 1);
            });

            // 3a. Initial valid model + PNG reload succeeds (pre-existing log error before offset is ignored).
            futBox.add(java.util.concurrent.CompletableFuture.completedFuture(null));
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                1L, 1, List.of("assets/devprobe/models/block/cube.json", "assets/devprobe/textures/block/cube.png"), List.of());
            cliRt.servicePendingAssetReloads(1_000_000_000L);
            String r1 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r1 != null && r1.contains("\"reloaded\":true") && !r1.contains("\"failed\""),
                "i341 clean reload ignores prior log error: " + r1);
            checkEq(1, reloadCalls.get(), "i341 reload called once");

            // 3b. Half-saved {"parent": is rejected without overwriting previous good override or calling reloader.
            Files.writeString(cubeFile, "{\"parent\":", StandardCharsets.UTF_8);
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                2L, 1, List.of("assets/devprobe/models/block/cube.json"), List.of());
            cliRt.servicePendingAssetReloads(2_000_000_000L);
            String r2 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r2 != null && r2.contains("\"seq\":2") && r2.contains("\"status\":200")
                && r2.contains("\"reloaded\":false") && r2.contains("\"assets_reloaded\":false")
                && r2.contains("\"failed\":[\"assets/devprobe/models/block/cube.json\"]")
                && r2.contains("invalid JSON in assets/devprobe/models/block/cube.json"),
                "i341 half-saved model rejected: " + r2);
            checkEq(1, reloadCalls.get(), "i341 all-invalid batch skips reloader");
            checkEq(goodCube,
                new String(cliRt.getVirtualPack().getResource("devprobe", "models/block/cube.json"), StandardCharsets.UTF_8),
                "i341 previous good model preserved");

            // 3c. Mixed batch: valid lang + trailing-garbage model + truncated PNG + bad mcmeta.
            Files.writeString(langFile, "{\"block.devprobe.cube\":\"Cube\"}", StandardCharsets.UTF_8);
            Files.writeString(cubeFile, "{} junk", StandardCharsets.UTF_8);
            Files.write(texFile, Arrays.copyOf(goodPng, 16));
            Files.writeString(metaFile, "[]", StandardCharsets.UTF_8);
            futBox.add(java.util.concurrent.CompletableFuture.completedFuture(null));
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                3L, 1,
                List.of(
                    "assets/devprobe/textures/block/cube.png.mcmeta",
                    "assets/devprobe/lang/en_us.json",
                    "assets/devprobe/textures/block/cube.png",
                    "assets/devprobe/models/block/cube.json"
                ),
                List.of());
            cliRt.servicePendingAssetReloads(3_000_000_000L);
            String r3 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r3 != null && r3.contains("\"seq\":3")
                && r3.contains("\"reloaded\":false")
                && r3.contains("\"assets_reloaded\":true")
                && r3.contains("\"applied\":1")
                && r3.contains("\"failed\":[\"assets/devprobe/models/block/cube.json\","
                    + "\"assets/devprobe/textures/block/cube.png\","
                    + "\"assets/devprobe/textures/block/cube.png.mcmeta\"]")
                && r3.contains("(+2 more failed)"),
                "i341 mixed batch reloads valid and lists sorted failed: " + r3);
            checkEq(2, reloadCalls.get(), "i341 mixed batch invokes reloader for valid file");
            checkEq("{\"block.devprobe.cube\":\"Cube\"}",
                new String(cliRt.getVirtualPack().getResource("devprobe", "lang/en_us.json"), StandardCharsets.UTF_8),
                "i341 valid lang applied");
            checkEq(goodCube,
                new String(cliRt.getVirtualPack().getResource("devprobe", "models/block/cube.json"), StandardCharsets.UTF_8),
                "i341 previous good model still preserved");
            check(Arrays.equals(goodPng, cliRt.getVirtualPack().getResource("devprobe", "textures/block/cube.png")),
                "i341 previous good png preserved");
            check(cliRt.getVirtualPack().getResource("devprobe", "textures/block/cube.png.mcmeta") == null,
                "i341 invalid new mcmeta not installed");

            // 3d. Syntactically valid JSON rejected by vanilla during async reload (captured via latest.log delta).
            Files.writeString(cubeFile, "{\"elements\":\"bad\"}", StandardCharsets.UTF_8);
            java.util.concurrent.CompletableFuture<Void> f4 = new java.util.concurrent.CompletableFuture<>();
            futBox.add(f4);
            cliB.configs.remove(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                4L, 1, List.of("assets/devprobe/models/block/cube.json"), List.of());
            cliRt.servicePendingAssetReloads(4_000_000_000L);
            Files.writeString(latestLog,
                "[12:00:04] [Worker-Main-2/ERROR]: Failed to load model othermod:models/block/x.json\n"
                + "[12:00:04] [Worker-Main-2/ERROR]: Failed to load model devprobe:models/block/cube.json\n"
                + "com.google.gson.JsonSyntaxException: Expected elements to be a JsonArray\n",
                StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
            f4.complete(null);
            cliRt.servicePendingAssetReloads(4_500_000_000L);
            String r4 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r4 != null && r4.contains("\"seq\":4")
                && r4.contains("\"reloaded\":false")
                && r4.contains("\"assets_reloaded\":false")
                && r4.contains("\"failed\":[\"assets/devprobe/models/block/cube.json\"]")
                && r4.contains("Failed to load model devprobe:models/block/cube.json")
                && r4.contains("JsonSyntaxException"),
                "i341 reload-time log error captured: " + r4);

            // 3e. Missing parent model (implicit minecraft: namespace) mapped back to changed model file.
            Files.writeString(cubeFile, "{\"parent\":\"block/does_not_exist\"}", StandardCharsets.UTF_8);
            java.util.concurrent.CompletableFuture<Void> f5 = new java.util.concurrent.CompletableFuture<>();
            futBox.add(f5);
            cliB.configs.remove(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                5L, 1, List.of("assets/devprobe/models/block/cube.json"), List.of());
            cliRt.servicePendingAssetReloads(5_000_000_000L);
            Files.writeString(latestLog,
                "[12:00:05] [Worker-Main-2/WARN]: Missing block model: minecraft:block/does_not_exist\n",
                StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
            f5.complete(null);
            cliRt.servicePendingAssetReloads(5_200_000_000L);
            String r5 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r5 != null && r5.contains("\"reloaded\":false")
                && r5.contains("\"failed\":[\"assets/devprobe/models/block/cube.json\"]")
                && r5.contains("minecraft:block/does_not_exist"),
                "i341 missing parent model captured: " + r5);

            // 3f. Saving a fixed model recovers cleanly even if another mod still logs an error.
            Files.writeString(cubeFile, goodCube, StandardCharsets.UTF_8);
            java.util.concurrent.CompletableFuture<Void> f6 = new java.util.concurrent.CompletableFuture<>();
            futBox.add(f6);
            cliB.configs.remove(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                6L, 1, List.of("assets/devprobe/models/block/cube.json"), List.of());
            cliRt.servicePendingAssetReloads(6_000_000_000L);
            Files.writeString(latestLog,
                "[12:00:06] [Worker-Main-2/ERROR]: Failed to load model othermod:models/block/x.json\n",
                StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
            f6.complete(null);
            cliRt.servicePendingAssetReloads(6_100_000_000L);
            String r6 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r6 != null && r6.contains("\"reloaded\":true") && !r6.contains("\"failed\""),
                "i341 fixed model recovers and ignores unrelated mod error: " + r6);

            // 3g. Multi-chunk: chunk 1 stages valid file (reload:false), chunk 2 has only invalid file (reload:true)
            // -> reloader still runs for chunk 1's valid file and reports assets_reloaded:true + chunk 2's failed.
            Files.writeString(langFile, "{\"block.devprobe.cube\":\"Cube v2\"}", StandardCharsets.UTF_8);
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                7L, 0, List.of("assets/devprobe/lang/en_us.json"), List.of());
            cliRt.servicePendingAssetReloads(7_000_000_000L);
            int callsBefore8 = reloadCalls.get();
            Files.writeString(cubeFile, "{\"parent\":", StandardCharsets.UTF_8);
            futBox.add(java.util.concurrent.CompletableFuture.completedFuture(null));
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                8L, 1, List.of("assets/devprobe/models/block/cube.json"), List.of());
            cliRt.servicePendingAssetReloads(7_100_000_000L);
            String r8 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            checkEq(callsBefore8 + 1, reloadCalls.get(), "i341 multi-chunk reloads staged valid file");
            check(r8 != null && r8.contains("\"reloaded\":false")
                && r8.contains("\"assets_reloaded\":true")
                && r8.contains("\"failed\":[\"assets/devprobe/models/block/cube.json\"]"),
                "i341 multi-chunk mixed result: " + r8);

            // 3h. Log rotation (file shrinks during reload) still captures the new error.
            Files.writeString(cubeFile, "{\"elements\":\"bad\"}", StandardCharsets.UTF_8);
            java.util.concurrent.CompletableFuture<Void> f9 = new java.util.concurrent.CompletableFuture<>();
            futBox.add(f9);
            cliB.configs.remove(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                9L, 1, List.of("assets/devprobe/models/block/cube.json"), List.of());
            cliRt.servicePendingAssetReloads(8_000_000_000L);
            Files.writeString(latestLog,
                "[00:00:01] [Worker-Main-1/ERROR]: Failed to load model devprobe:models/block/cube.json\n",
                StandardCharsets.UTF_8);
            f9.complete(null);
            cliRt.servicePendingAssetReloads(8_100_000_000L);
            String r9 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(r9 != null && r9.contains("\"reloaded\":false")
                && r9.contains("\"failed\":[\"assets/devprobe/models/block/cube.json\"]"),
                "i341 rotated log still captured: " + r9);
        } finally {
            cliRt.shutdown();
        }
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i341: ABI_SCHEMA_HASH preserved");
    }

    private static void testIssue684AgentDataReload(Path tmp) throws Exception {
        final int DATA_STAGE = HostCoreRuntime.ASSET_RELOAD_FLAG_DATA;
        final int DATA_RELOAD = HostCoreRuntime.ASSET_RELOAD_FLAG_DATA | HostCoreRuntime.ASSET_RELOAD_FLAG_RELOAD;

        // 1. Log matcher for vanilla 26.4.1 data reload errors (and INFO chat-spoof immunity).
        String logSample = String.join("\n",
            "[12:00:00] [Render thread/INFO]: [CHAT] <p> Registry loading errors:",
            ">> Errors in element ember:spoof:",
            "[12:00:01] [Worker-Main-1/ERROR]: Registry loading errors:",
            "> Errors in registry minecraft:recipe:",
            ">> Errors in element ember:bad_rec:",
            "java.lang.IllegalStateException: Unknown item minecraft:nope",
            ">> Errors in element other:ignored:",
            "java.lang.IllegalStateException: unrelated",
            "[12:00:02] [Worker-Main-2/ERROR]: Couldn't load tag ember:fuel as it is missing following references: minecraft:nope",
            "[12:00:03] [Worker-Main-2/ERROR]: Failed to load function ember:broken",
            "[12:00:04] [Server thread/WARN]: Recipe ember:empty_rec can't be placed due to empty ingredients and will be ignored",
            "[12:00:05] [Server thread/WARN]: Found validation problems in advancement ember:bad_adv: bad ref"
        );
        Map<String, String> hits = HostCoreRuntime.matchAssetReloadLogErrors(
            logSample,
            List.of(
                "data/ember/recipe/spoof.json",
                "data/ember/recipe/bad_rec.json",
                "data/ember/recipe/empty_rec.json",
                "data/ember/tags/item/fuel.json",
                "data/ember/function/broken.mcfunction",
                "data/ember/advancement/bad_adv.json",
                "data/ember/loot_table/blocks/ok.json"
            ),
            Collections.emptyMap()
        );
        check(!hits.containsKey("data/ember/recipe/spoof.json"), "i684 INFO chat line cannot spoof registry error");
        check(!hits.containsKey("data/ember/loot_table/blocks/ok.json"), "i684 unrelated/ok loot table not flagged");
        check(hits.containsKey("data/ember/recipe/bad_rec.json")
            && hits.get("data/ember/recipe/bad_rec.json").contains("Unknown item"), "i684 registry error matched: " + hits);
        check(hits.containsKey("data/ember/tags/item/fuel.json"), "i684 tag error matched");
        check(hits.containsKey("data/ember/function/broken.mcfunction"), "i684 function error matched");
        check(hits.containsKey("data/ember/recipe/empty_rec.json"), "i684 empty-ingredient recipe matched");
        check(hits.containsKey("data/ember/advancement/bad_adv.json"), "i684 advancement error matched");

        // 2. Dedicated server -> 403 dedicated_server_forbidden.
        MockBackend srvB = new MockBackend();
        HostCoreRuntime srvRt = new HostCoreRuntime(srvB, tmp.resolve("i684-srv"), HostAbi.MC_26_4_1, true, true, true);
        try {
            check(srvRt.init(0L), "i684 srv init");
            srvB.agentAssetReloadResponse = encodeAssetReloadWire(
                1L, DATA_RELOAD, List.of("data/ember/recipe/torch.json"), List.of());
            srvRt.onServerTick();
            String rep = srvB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
            check(rep != null && rep.contains("\"status\":403") && rep.contains("dedicated_server_forbidden"),
                "i684 dedicated server 403: " + rep);
            checkEq(0, srvRt.getVirtualPack().devDataOverrideCount(), "i684 srv vpack untouched");
        } finally {
            srvRt.shutdown();
        }

        // 3. Client without -Dmarrow.dev=true -> 403 dev_mode_required.
        String prevDev = System.getProperty(HostCoreRuntime.PROP_DEV);
        try {
            System.clearProperty(HostCoreRuntime.PROP_DEV);
            MockBackend noDevB = new MockBackend();
            HostCoreRuntime noDevRt = new HostCoreRuntime(noDevB, tmp.resolve("i684-nodev"), HostAbi.MC_26_4_1, true, true, false);
            try {
                check(noDevRt.init(0L), "i684 nodev init");
                noDevRt.publishSessionState(true, false);
                noDevB.agentAssetReloadResponse = encodeAssetReloadWire(
                    2L, DATA_RELOAD, List.of("data/ember/recipe/torch.json"), List.of());
                noDevRt.servicePendingAssetReloads(1_000_000_000L);
                String rep = noDevB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(rep != null && rep.contains("\"status\":403") && rep.contains("dev_mode_required"),
                    "i684 missing -Dmarrow.dev=true -> 403: " + rep);
                checkEq(0, noDevRt.getVirtualPack().devDataOverrideCount(), "i684 nodev vpack untouched");
            } finally {
                noDevRt.shutdown();
            }

            // 4. Client with -Dmarrow.dev=true: session gates, allowlist, confinement, stage+reload, rollback, remote clear.
            System.setProperty(HostCoreRuntime.PROP_DEV, "true");
            Path cliDir = tmp.resolve("i684-cli");
            Path recFile = cliDir.resolve(".marrow/dev/data/ember/recipe/torch.json");
            Path tagFile = cliDir.resolve(".marrow/dev/data/ember/tags/item/fuel.json");
            Path fnFile = cliDir.resolve(".marrow/dev/data/ember/function/ping.mcfunction");
            Path logFile = cliDir.resolve("logs/latest.log");
            Files.createDirectories(recFile.getParent());
            Files.createDirectories(tagFile.getParent());
            Files.createDirectories(fnFile.getParent());
            Files.createDirectories(logFile.getParent());
            String recV1 = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:stick\"],\"result\":{\"id\":\"minecraft:torch\",\"count\":2}}";
            String recV2 = "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[\"minecraft:stick\"],\"result\":{\"id\":\"minecraft:torch\",\"count\":8}}";
            String tagV1 = "{\"values\":[\"minecraft:coal\"]}";
            Files.writeString(recFile, recV1, StandardCharsets.UTF_8);
            Files.writeString(tagFile, tagV1, StandardCharsets.UTF_8);
            Files.writeString(fnFile, "say hi\n", StandardCharsets.UTF_8);
            Files.writeString(logFile, "", StandardCharsets.UTF_8);

            MockBackend cliB = new MockBackend();
            HostCoreRuntime cliRt = new HostCoreRuntime(cliB, cliDir, HostAbi.MC_26_4_1, true, true, false);
            try {
                check(cliRt.init(0L), "i684 cli init");
                final String[] gateMsg = new String[] { null };
                AtomicInteger reloadCalls = new AtomicInteger();
                final List<java.util.concurrent.CompletableFuture<Void>> futBox = new ArrayList<>();
                cliRt.setServerDataReloader(() -> gateMsg[0], () -> {
                    reloadCalls.incrementAndGet();
                    return futBox.get(futBox.size() - 1);
                });

                // 4a. Title screen / LAN (local_sp=false, remote=false) -> 403 local_singleplayer_required.
                cliRt.publishSessionState(false, false);
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    10L, DATA_RELOAD, List.of("data/ember/recipe/torch.json"), List.of());
                cliRt.servicePendingAssetReloads(1_000_000_000L);
                String r10 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(r10 != null && r10.contains("\"status\":403") && r10.contains("local_singleplayer_required"),
                    "i684 non-SP -> 403: " + r10);

                // 4b. Remote session -> 403 remote_session_forbidden.
                cliRt.publishSessionState(false, true);
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    11L, DATA_RELOAD, List.of("data/ember/recipe/torch.json"), List.of());
                cliRt.servicePendingAssetReloads(2_000_000_000L);
                String r11 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(r11 != null && r11.contains("\"status\":403") && r11.contains("remote_session_forbidden"),
                    "i684 remote -> 403: " + r11);

                // 4c. Enter unpublished local SP; adapter gate LAN & transient busy.
                cliRt.publishSessionState(true, false);
                gateMsg[0] = "live data/ reload is disabled on LAN-published worlds; restart the game to apply";
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    12L, DATA_RELOAD, List.of("data/ember/recipe/torch.json"), List.of());
                cliRt.servicePendingAssetReloads(3_000_000_000L);
                String r12 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(r12 != null && r12.contains("\"status\":403") && r12.contains("LAN-published"),
                    "i684 LAN gate -> 403: " + r12);

                gateMsg[0] = "server data reloader is not ready";
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    13L, DATA_RELOAD, List.of("data/ember/recipe/torch.json"), List.of());
                cliRt.servicePendingAssetReloads(4_000_000_000L);
                String r13 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(r13 != null && r13.contains("\"status\":200") && r13.contains("\"reloaded\":false")
                    && r13.contains("server data reloader is not ready"), "i684 transient gate -> 200: " + r13);
                gateMsg[0] = null;

                // 4d. Non-reloadable worldgen/dimension/enchantment, traversal, assets/ on data flag, missing, dir-as-file, >16 MiB.
                for (String nr : List.of(
                    "data/ember/worldgen/biome/ash.json",
                    "data/ember/dimension/ash.json",
                    "data/ember/enchantment/spark.json"
                )) {
                    cliB.agentAssetReloadResponse = encodeAssetReloadWire(14L, DATA_RELOAD, List.of(nr), List.of());
                    cliRt.servicePendingAssetReloads(5_000_000_000L);
                    String rNr = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                    check(rNr != null && rNr.contains("\"status\":400") && rNr.contains("non_reloadable_data_path"),
                        "i684 non-reloadable rejected (" + nr + "): " + rNr);
                }
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    15L, DATA_RELOAD, List.of("data/ember/../evil.json"), List.of());
                cliRt.servicePendingAssetReloads(6_000_000_000L);
                check(cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT).contains("invalid_data_path"),
                    "i684 traversal rejected");

                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    16L, DATA_RELOAD, List.of("assets/ember/lang/en_us.json"), List.of());
                cliRt.servicePendingAssetReloads(7_000_000_000L);
                check(cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT).contains("invalid_data_path"),
                    "i684 assets/ rejected on data reload");

                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    17L, DATA_RELOAD, List.of("data/ember/recipe/nope.json"), List.of());
                cliRt.servicePendingAssetReloads(8_000_000_000L);
                check(cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT).contains("missing_data"),
                    "i684 missing staged data -> 400");

                Path dirAsFile = cliDir.resolve(".marrow/dev/data/ember/recipe/dir.json");
                Files.createDirectories(dirAsFile);
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    18L, DATA_RELOAD, List.of("data/ember/recipe/dir.json"), List.of());
                cliRt.servicePendingAssetReloads(9_000_000_000L);
                String r18 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(r18 != null && r18.contains("\"status\":403") && r18.contains("forbidden_path"),
                    "i684 dir-as-file -> 403: " + r18);

                Path big = cliDir.resolve(".marrow/dev/data/ember/structure/big.nbt");
                Files.createDirectories(big.getParent());
                try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(big.toFile(), "rw")) {
                    raf.setLength(VirtualPackV2.MAX_DEV_OVERRIDE_FILE_BYTES + 1L);
                }
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    19L, DATA_RELOAD, List.of("data/ember/structure/big.nbt"), List.of());
                cliRt.servicePendingAssetReloads(10_000_000_000L);
                check(cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT).contains("\"status\":413"),
                    "i684 >16 MiB -> 413");
                Files.deleteIfExists(big);
                checkEq(0, reloadCalls.get(), "i684 rejected requests never invoke reloader");

                // 4e. Stage-only chunk + async reload chunk.
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    20L, DATA_STAGE, List.of("data/ember/tags/item/fuel.json"), List.of());
                cliRt.servicePendingAssetReloads(11_000_000_000L);
                String r20 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(r20 != null && r20.contains("\"staged\":true") && r20.contains("\"reloaded\":false"),
                    "i684 stage-only reply: " + r20);
                checkEq(0, reloadCalls.get(), "i684 stage-only skips reloader");

                java.util.concurrent.CompletableFuture<Void> f21 = new java.util.concurrent.CompletableFuture<>();
                futBox.add(f21);
                cliB.configs.remove(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    21L, DATA_RELOAD, List.of("data/ember/recipe/torch.json"), List.of());
                cliRt.servicePendingAssetReloads(12_000_000_000L);
                checkEq(1, reloadCalls.get(), "i684 reloader called once");
                check(cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT) == null, "i684 in flight");
                f21.complete(null);
                cliRt.servicePendingAssetReloads(12_100_000_000L);
                String r21 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(r21 != null && r21.contains("\"seq\":21") && r21.contains("\"reloaded\":true"),
                    "i684 reload ok: " + r21);
                checkEq(recV1, new String(cliRt.getVirtualPack().getResource(true, "ember", "recipe/torch.json"), StandardCharsets.UTF_8),
                    "i684 recipe v1 active");

                // 4f. Mixed batch: broken tag JSON + valid function -> valid function reloads, prior good tag preserved.
                Files.writeString(tagFile, "{bad", StandardCharsets.UTF_8);
                futBox.add(java.util.concurrent.CompletableFuture.completedFuture(null));
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    22L, DATA_RELOAD,
                    List.of("data/ember/tags/item/fuel.json", "data/ember/function/ping.mcfunction"),
                    List.of());
                cliRt.servicePendingAssetReloads(13_000_000_000L);
                String r22 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(r22 != null && r22.contains("\"reloaded\":false") && r22.contains("\"assets_reloaded\":true")
                    && r22.contains("\"failed\":[\"data/ember/tags/item/fuel.json\"]"),
                    "i684 mixed broken tag + valid fn: " + r22);
                checkEq(tagV1, new String(cliRt.getVirtualPack().getResource(true, "ember", "tags/item/fuel.json"), StandardCharsets.UTF_8),
                    "i684 prior good tag preserved");
                checkEq("say hi\n", new String(cliRt.getVirtualPack().getResource(true, "ember", "function/ping.mcfunction"), StandardCharsets.UTF_8),
                    "i684 valid function installed");

                // 4g. Failed reloadResources future rolls back VirtualPackV2 override and attributes log error.
                Files.writeString(recFile, recV2, StandardCharsets.UTF_8);
                java.util.concurrent.CompletableFuture<Void> f23 = new java.util.concurrent.CompletableFuture<>();
                futBox.add(f23);
                cliB.configs.remove(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    23L, DATA_RELOAD, List.of("data/ember/recipe/torch.json"), List.of());
                cliRt.servicePendingAssetReloads(14_000_000_000L);
                Files.writeString(
                    logFile,
                    "[12:01:00] [Worker-Main-1/ERROR]: Registry loading errors:\n"
                        + "> Errors in registry minecraft:recipe:\n"
                        + ">> Errors in element ember:torch:\n"
                        + "java.lang.IllegalStateException: Bad recipe count\n",
                    StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.APPEND
                );
                f23.completeExceptionally(new IllegalStateException("Failed to load registries due to errors"));
                cliRt.servicePendingAssetReloads(14_200_000_000L);
                String r23 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(r23 != null && r23.contains("\"reloaded\":false") && r23.contains("\"applied\":0")
                    && r23.contains("\"failed\":[\"data/ember/recipe/torch.json\"]")
                    && r23.contains("Bad recipe count"),
                    "i684 failed reload attributes file: " + r23);
                checkEq(recV1, new String(cliRt.getVirtualPack().getResource(true, "ember", "recipe/torch.json"), StandardCharsets.UTF_8),
                    "i684 failed reload rolled back recipe to v1");

                // 4h. Delete override + reloader null rollback.
                futBox.add(java.util.concurrent.CompletableFuture.completedFuture(null));
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    24L, DATA_RELOAD, List.of(), List.of("data/ember/function/ping.mcfunction"));
                cliRt.servicePendingAssetReloads(15_000_000_000L);
                check(cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT).contains("\"reloaded\":true"),
                    "i684 delete reload ok");
                check(cliRt.getVirtualPack().getResource(true, "ember", "function/ping.mcfunction") == null,
                    "i684 deleted dev-only function removed");

                cliRt.setServerDataReloader(null);
                cliB.agentAssetReloadResponse = encodeAssetReloadWire(
                    25L, DATA_RELOAD, List.of("data/ember/recipe/torch.json"), List.of());
                cliRt.servicePendingAssetReloads(16_000_000_000L);
                String r25 = cliB.configs.get(HostCoreRuntime.CFG_AGENT_ASSET_RELOAD_RESULT);
                check(r25 != null && r25.contains("server data reloader is not ready"), "i684 null reloader: " + r25);
                checkEq(recV1, new String(cliRt.getVirtualPack().getResource(true, "ember", "recipe/torch.json"), StandardCharsets.UTF_8),
                    "i684 null reloader rolled back recipe to v1");

                // 4i. Transitioning to a remote session clears dev data overrides but keeps client asset overrides.
                cliRt.getVirtualPack().putDevAssetOverride("assets/ember/lang/en_us.json", "{}".getBytes(StandardCharsets.UTF_8));
                check(cliRt.getVirtualPack().devDataOverrideCount() > 0, "i684 data overrides active before remote join");
                cliRt.publishSessionState(false, true);
                checkEq(0, cliRt.getVirtualPack().devDataOverrideCount(), "i684 remote join clears dev data overrides");
                checkEq(1, cliRt.getVirtualPack().devAssetOverrideCount(), "i684 remote join keeps client asset overrides");
            } finally {
                cliRt.shutdown();
            }
        } finally {
            if (prevDev == null) {
                System.clearProperty(HostCoreRuntime.PROP_DEV);
            } else {
                System.setProperty(HostCoreRuntime.PROP_DEV, prevDev);
            }
        }
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i684: ABI_SCHEMA_HASH preserved");
    }

    private static void testIssue314WorldMetaAndServerAddress(Path tmp) throws Exception {
        // 1. HudBridgeCodec.encodeServerAddress (MHD1_OP_SERVER_ADDRESS = 4).
        checkEq(42892, HudBridgeCodec.MHD1_MAX_RECORD_BYTES, "i314: MHD1_MAX_RECORD_BYTES");
        checkEq(524, HudBridgeCodec.MHD1_SERVER_ADDRESS_MAX_BYTES, "i314: server addr max record 524 B");
        byte[] hbuf = new byte[HudBridgeCodec.MHD1_SERVER_ADDRESS_MAX_BYTES];
        checkEq(0, HudBridgeCodec.encodeServerAddress(new byte[11], 0, ""), "i314: short addr buf rejected");
        int an = HudBridgeCodec.encodeServerAddress(hbuf, 0, "play.example.com:25565");
        checkEq(12 + 22, an, "i314: encoded server address len");
        checkEq(HudBridgeCodec.MHD1_MAGIC, Xxh64.le32(hbuf, 0), "i314: addr magic");
        checkEq(HudBridgeCodec.MHD1_OP_SERVER_ADDRESS, Xxh64.le32(hbuf, 4), "i314: addr op");
        checkEq(22, Xxh64.le32(hbuf, 8), "i314: addr payload len");
        checkEq("play.example.com:25565", new String(hbuf, 12, 22, StandardCharsets.UTF_8), "i314: addr text");
        checkEq(0, HudBridgeCodec.encodeServerAddress(new byte[an - 1], 0, "play.example.com:25565"),
            "i314: 1-byte-short addr buf rejected");
        for (String bad : new String[] { null, "", "a\nb", "a\rb", "a\0b", "a\u007Fb", "a\u0085b" }) {
            int bn = HudBridgeCodec.encodeServerAddress(hbuf, 0, bad);
            checkEq(12, bn, "i314: empty/control addr clears (12 B)");
            checkEq(0, Xxh64.le32(hbuf, 8), "i314: empty/control addr len 0");
        }
        String snow200 = "\u2603".repeat(200);
        int sn = HudBridgeCodec.encodeServerAddress(hbuf, 0, snow200);
        checkEq(12 + 510, sn, "i314: server addr truncated on UTF-8 boundary to 510 B");

        // 2. WorldMetaCodec (MWM1) encoding and sanitization.
        checkEq(4136, WorldMetaCodec.MAX_RECORD_BYTES, "i314: MWM1 max record 4136 B");
        byte[] wbuf = new byte[WorldMetaCodec.MAX_RECORD_BYTES];
        checkEq(0, WorldMetaCodec.encodeWorldInfoSet(new byte[47], 0, 0, 1L, 2L, 0f, 0f, 0, false, -64, 384),
            "i314: short world info rejected");
        checkEq(0, WorldMetaCodec.encodeWorldInfoSet(wbuf, 0, 0, 1L, 2L, 0f, 0f, 0, false, -64, -1),
            "i314: negative height rejected");
        int wn = WorldMetaCodec.encodeWorldInfoSet(
            wbuf, 0, -1, 99_999L, 6_000L, Float.NaN, 2.5f, 99, true, -64, 384
        );
        checkEq(48, wn, "i314: world info set 48 B");
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(wbuf, 0, wn).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        checkEq(WorldMetaCodec.MWM1_MAGIC, bb.getInt(0), "i314: MWM1 magic");
        checkEq(WorldMetaCodec.OP_WORLD_INFO_SET, bb.getInt(4), "i314: OP_WORLD_INFO_SET");
        checkEq(-1, bb.getInt(8), "i314: dim -1");
        checkEq(99_999L, bb.getLong(12), "i314: gameTime");
        checkEq(6_000L, bb.getLong(20), "i314: dayTime");
        check(bb.getFloat(28) == 0.0f, "i314: NaN rain -> 0.0");
        check(bb.getFloat(32) == 1.0f, "i314: >1 thunder -> 1.0");
        checkEq(-64, bb.getInt(36), "i314: minY");
        checkEq(384, bb.getInt(40), "i314: height");
        checkEq(WorldMetaCodec.DIFFICULTY_HARD, bb.get(44) & 0xFF, "i314: difficulty clamped to HARD");
        checkEq(1, bb.get(45) & 0xFF, "i314: hardcore 1");
        check(WorldMetaCodec.clampWeather(Float.POSITIVE_INFINITY) == 0.0f
            && WorldMetaCodec.clampWeather(Float.NEGATIVE_INFINITY) == 0.0f
            && WorldMetaCodec.clampWeather(-0.5f) == 0.0f, "i314: clampWeather non-finite/neg");

        String[] lines = new String[] { "Hello", "", snow200, "hi\uD83D", "Back", null, "", "End" };
        int sLen = WorldMetaCodec.encodeSignSet(wbuf, 0, 0, -1, 64, -17, lines);
        checkEq(40 + 5 + 0 + 510 + 2 + 4 + 0 + 0 + 3, sLen, "i314: sign set total len");
        java.nio.ByteBuffer sb = java.nio.ByteBuffer.wrap(wbuf, 0, sLen).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        checkEq(WorldMetaCodec.OP_SIGN_SET, sb.getInt(4), "i314: OP_SIGN_SET");
        checkEq(5, sb.getShort(24) & 0xFFFF, "i314: line 0 len");
        checkEq(0, sb.getShort(26) & 0xFFFF, "i314: line 1 empty");
        checkEq(510, sb.getShort(28) & 0xFFFF, "i314: line 2 UTF-8 clamped 510");
        checkEq(2, sb.getShort(30) & 0xFFFF, "i314: line 3 trailing high surrogate stripped");
        checkEq(4, sb.getShort(32) & 0xFFFF, "i314: back line 0 len");
        checkEq(3, sb.getShort(38) & 0xFFFF, "i314: back line 3 len");
        checkEq(0, WorldMetaCodec.encodeSignSet(new byte[sLen - 1], 0, 0, 0, 0, 0, lines),
            "i314: short sign buf rejected");
        checkEq(12, WorldMetaCodec.encodeWorldInfoRemove(wbuf, 0, 1), "i314: world info remove 12 B");
        checkEq(24, WorldMetaCodec.encodeSignRemove(wbuf, 0, 0, 1, 2, 3), "i314: sign remove 24 B");
        checkEq(20, WorldMetaCodec.encodeSignClearChunk(wbuf, 0, 0, -1, -2), "i314: sign clear chunk 20 B");
        checkEq(8, WorldMetaCodec.encodeClearAll(wbuf, 0), "i314: clear all 8 B");
        checkEq(8, WorldMetaCodec.encodeSignClearAll(wbuf, 0), "i314: sign clear all 8 B");

        // 3. SignSyncTracker lifecycle, chunk-indexed eviction, and bounds.
        WorldMetaCodec.SignSyncTracker tr = new WorldMetaCodec.SignSyncTracker();
        tr.onChunkLoaded(0, -1, -2);
        tr.onChunkLoaded(0, 0, 0);
        checkEq(2, tr.loadedChunkCount(), "i314: 2 loaded chunks");
        check(tr.updateActive(true) == WorldMetaCodec.SignSyncTracker.ActiveTransition.SCAN,
            "i314: false->true triggers SCAN");
        check(tr.updateActive(true) == WorldMetaCodec.SignSyncTracker.ActiveTransition.NONE,
            "i314: true->true is NONE");
        WorldMetaCodec.SignSyncTracker.BlockKey k1 = new WorldMetaCodec.SignSyncTracker.BlockKey(0, -1, 64, -17);
        WorldMetaCodec.SignSyncTracker.BlockKey k2 = new WorldMetaCodec.SignSyncTracker.BlockKey(0, 2, 64, 3);
        check(tr.markDirty(0, -1, 64, -17), "i314: markDirty k1");
        check(tr.markDirty(0, -2, 64, -18), "i314: markDirty k1b");
        check(tr.canFit(k1, 100), "i314: k1 fits");
        tr.recordPublished(k1, 100, 0x11L);
        tr.recordPublished(k2, 50, 0x22L);
        check(tr.matchesPublished(k1, 100, 0x11L) && !tr.matchesPublished(k1, 100, 0x12L),
            "i314: matchesPublished");
        checkEq(150L, tr.publishedTotalBytes(), "i314: total bytes 150");
        // clearAllBlockEntities drops dirty + published in (-1, -2) and keeps chunk loaded.
        tr.onChunkBlockEntitiesCleared(0, -1, -2);
        check(tr.isChunkLoaded(0, -1, -2), "i314: chunk stays loaded after clearAllBlockEntities");
        checkEq(0, tr.dirtyCount(), "i314: dirty in cleared chunk dropped");
        checkEq(1, tr.publishedCount(), "i314: k1 removed from published");
        checkEq(50L, tr.publishedTotalBytes(), "i314: total bytes 50 after chunk clear");
        checkEq(1, tr.pendingChunkClearCount(), "i314: pending chunk clear queued");
        check(new WorldMetaCodec.SignSyncTracker.ChunkKey(0, -1, -2).equals(tr.pollChunkClear()),
            "i314: polled chunk clear (-1, -2)");
        // Unload (0, 0) removes chunk and queues chunk clear.
        tr.onChunkUnloaded(0, 0, 0);
        check(!tr.isChunkLoaded(0, 0, 0) && tr.publishedCount() == 0 && tr.publishedTotalBytes() == 0L,
            "i314: chunk unload evicts k2");
        check(tr.pollChunkClear() != null, "i314: unload queued chunk clear");
        // 4 MiB byte cap and in-place replacement accounting (1024 * 4096 = 4 MiB).
        for (int i = 0; i < 1024; i++) {
            WorldMetaCodec.SignSyncTracker.BlockKey bk = new WorldMetaCodec.SignSyncTracker.BlockKey(0, i, 0, 0);
            check(tr.canFit(bk, 4096), "i314: 4 KiB sign " + i + " fits");
            tr.recordPublished(bk, 4096, i);
        }
        checkEq((long) WorldMetaCodec.SIGN_MIRROR_MAX_BYTES, tr.publishedTotalBytes(), "i314: exact 4 MiB");
        check(!tr.canFit(new WorldMetaCodec.SignSyncTracker.BlockKey(0, 9999, 0, 0), 1),
            "i314: +1 B past 4 MiB rejected");
        check(tr.canFit(new WorldMetaCodec.SignSyncTracker.BlockKey(0, 0, 0, 0), 4096),
            "i314: in-place same-size update fits at 4 MiB");
        tr.markAllPublishedDirty();
        checkEq(1024, tr.dirtyCount(), "i314: markAllPublishedDirty queues all 1024");
        check(tr.updateActive(false) == WorldMetaCodec.SignSyncTracker.ActiveTransition.DEACTIVATED,
            "i314: deactivation clears tracked signs");
        checkEq(0, tr.publishedCount(), "i314: published 0 after deactivation");
        checkEq(0L, tr.publishedTotalBytes(), "i314: bytes 0 after deactivation");
        check(tr.isChunkLoaded(0, -1, -2), "i314: loadedChunks retained across deactivation");
        // 16,384 sign-count cap and MAX_DIRTY overflow rescan.
        tr.reset();
        checkEq(0, tr.loadedChunkCount(), "i314: reset clears loadedChunks");
        check(tr.updateActive(true) == WorldMetaCodec.SignSyncTracker.ActiveTransition.SCAN, "i314: rescan");
        for (int i = 0; i < WorldMetaCodec.SIGN_MIRROR_MAX_SIGNS; i++) {
            tr.recordPublished(new WorldMetaCodec.SignSyncTracker.BlockKey(0, i, 1, 0), 0, 0L);
        }
        check(!tr.canFit(new WorldMetaCodec.SignSyncTracker.BlockKey(0, 99_999, 1, 0), 0),
            "i314: 16385th sign rejected");
        check(tr.canFit(new WorldMetaCodec.SignSyncTracker.BlockKey(0, 0, 1, 0), 16),
            "i314: in-place update at 16384 signs allowed");
        tr.requestFullScanAfterWorldLoad();
        checkEq(0, tr.publishedCount(), "i314: requestFullScan clears published");
        check(tr.updateActive(true) == WorldMetaCodec.SignSyncTracker.ActiveTransition.SCAN,
            "i314: requestFullScan triggers SCAN");
        for (int i = 0; i < WorldMetaCodec.SignSyncTracker.MAX_DIRTY; i++) {
            check(tr.markDirty(0, i, 2, 0), "i314: dirty " + i);
        }
        check(!tr.markDirty(0, 99_999, 2, 0), "i314: dirty overflow returns false");
        check(tr.updateActive(true) == WorldMetaCodec.SignSyncTracker.ActiveTransition.NONE,
            "i314: overflow waits until dirty drains");
        while (tr.pollDirty() != null) {
            // drain
        }
        check(tr.updateActive(true) == WorldMetaCodec.SignSyncTracker.ActiveTransition.SCAN,
            "i314: overflow triggers SCAN once drained");

        // 4. HostCoreRuntime ring gating, 16 KiB reserve headroom, and clear on world load / disconnect.
        checkEq("marrow.world_meta_ring", HostCoreRuntime.CFG_WORLD_META_RING, "i314: cfg key");
        byte[] wiRec = new byte[WorldMetaCodec.WORLD_INFO_SET_BYTES];
        WorldMetaCodec.encodeWorldInfoSet(wiRec, 0, 0, 10L, 20L, 0.25f, 0.0f, 2, false, -64, 384);
        byte[] addrRec = new byte[64];
        int addrLen = HudBridgeCodec.encodeServerAddress(addrRec, 0, "mc.example.com");
        for (boolean dedicated : new boolean[] { false, true }) {
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                b, tmp.resolve(dedicated ? "i314-srv" : "i314-cli"), HostAbi.MC_26_4_1, true, false, dedicated
            );
            try {
                rt.init(1L);
                check(!rt.publishWorldMetaRecord(wiRec, 0, wiRec.length), "i314: blocked without CAP_WORLD_READ");
                check(!rt.tryPublishWorldMetaSignRecord(wbuf, 0, sLen), "i314: sign blocked without CAP_WORLD_READ");
                check(!rt.publishHudMirrorRecord(addrRec, 0, addrLen), "i314: addr blocked without CAP_HUD");
                rt.hostFrame().putInt(
                    HostCoreRuntime.HF_ACTIVE_CAPS_MASK,
                    (int) (HostAbi.CAP_WORLD_READ | HostAbi.CAP_HUD)
                );
                rt.syncHooksMask();
                check(rt.publishHudMirrorRecord(addrRec, 0, addrLen) == !dedicated,
                    "i314: addr allowed only on client (ded=" + dedicated + ")");
                check(rt.publishWorldMetaRecord(wiRec, 0, wiRec.length),
                    "i314: world info allowed on both sides (ded=" + dedicated + ")");
                if (!dedicated) {
                    // Fill ring with 4 KiB sign records until reserve stops sign pushes.
                    String full512 = "x".repeat(512);
                    String[] big8 = new String[] { full512, full512, full512, full512, full512, full512, full512, full512 };
                    int bigLen = WorldMetaCodec.encodeSignSet(wbuf, 0, 0, 1, 2, 3, big8);
                    int pushed = 0;
                    while (rt.tryPublishWorldMetaSignRecord(wbuf, 0, bigLen)) {
                        pushed++;
                    }
                    check(pushed > 100 && pushed < 130, "i314: sign burst bounded by ring reserve, pushed=" + pushed);
                    DualSpscRing ring = DualSpscRing.attach(rt.worldMetaRing());
                    check(ring.freeBytes() >= WorldMetaCodec.SIGN_RING_RESERVE_BYTES,
                        "i314: >=16 KiB headroom preserved");
                    // WorldInfo still fits inside the reserved headroom.
                    check(rt.publishWorldMetaRecord(wiRec, 0, wiRec.length),
                        "i314: world info succeeds inside reserved headroom");
                    // onBeforeWorldLoad clears unread records and leaves OP_CLEAR_ALL.
                    rt.onBeforeWorldLoad();
                    byte[] pop = new byte[64];
                    checkEq(8, ring.tryPop(pop), "i314: onBeforeWorldLoad pushes 8 B clear");
                    checkEq(WorldMetaCodec.OP_CLEAR_ALL, Xxh64.le32(pop, 4), "i314: OP_CLEAR_ALL on world load");
                    check(ring.tryPop(pop) < 0, "i314: ring empty after popping clear");
                    // onDisconnect also clears and pushes OP_CLEAR_ALL.
                    check(rt.publishWorldMetaRecord(wiRec, 0, wiRec.length), "i314: push before disconnect");
                    rt.onDisconnect();
                    checkEq(8, ring.tryPop(pop), "i314: onDisconnect pushes 8 B clear");
                    checkEq(WorldMetaCodec.OP_CLEAR_ALL, Xxh64.le32(pop, 4), "i314: OP_CLEAR_ALL on disconnect");
                }
            } finally {
                rt.shutdown();
            }
        }
    }

    private static void testIssue351BlockAcksCodecTrackerAndGating(Path tmp) throws Exception {
        // 1. WorldMetaCodec OP_BLOCK_ACKS_SET (16 B) encoding and bounds.
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i351: ABI_SCHEMA_HASH preserved");
        checkEq(7, WorldMetaCodec.OP_BLOCK_ACKS_SET, "i351: OP_BLOCK_ACKS_SET == 7");
        checkEq(16, WorldMetaCodec.BLOCK_ACKS_SET_BYTES, "i351: BLOCK_ACKS_SET_BYTES == 16");
        checkEq(4136, WorldMetaCodec.MAX_RECORD_BYTES, "i351: MAX_RECORD_BYTES unchanged");
        byte[] buf = new byte[32];
        checkEq(0, WorldMetaCodec.encodeBlockAcksSet(null, 0, 1, 1), "i351: null dst rejected");
        checkEq(0, WorldMetaCodec.encodeBlockAcksSet(buf, -1, 1, 1), "i351: neg off rejected");
        checkEq(0, WorldMetaCodec.encodeBlockAcksSet(new byte[15], 0, 1, 1), "i351: short dst rejected");
        checkEq(0, WorldMetaCodec.encodeBlockAcksSet(buf, 17, 1, 1), "i351: short tail rejected");
        checkEq(16, WorldMetaCodec.encodeBlockAcksSet(buf, 4, 42, 39), "i351: encode 16 B at off 4");
        checkEq(WorldMetaCodec.MWM1_MAGIC, Xxh64.le32(buf, 4), "i351: MWM1 magic");
        checkEq(WorldMetaCodec.OP_BLOCK_ACKS_SET, Xxh64.le32(buf, 8), "i351: OP_BLOCK_ACKS_SET");
        checkEq(42, Xxh64.le32(buf, 12), "i351: sent LE");
        checkEq(39, Xxh64.le32(buf, 16), "i351: confirmed LE");
        checkEq(16, WorldMetaCodec.encodeBlockAcksSet(buf, 0, -5, Integer.MIN_VALUE), "i351: neg clamped");
        checkEq(0, Xxh64.le32(buf, 8), "i351: neg sent -> 0");
        checkEq(0, Xxh64.le32(buf, 12), "i351: neg confirmed -> 0");

        // 2. BlockAckTracker lifecycle, clamping, idle dedup, and weak-reference retention.
        WorldMetaCodec.BlockAckTracker tr = new WorldMetaCodec.BlockAckTracker();
        checkEq(0, tr.sent(), "i351: init sent 0");
        checkEq(0, tr.confirmed(), "i351: init confirmed 0");
        check(!tr.needsPublish() && !tr.hasPublishedNonZero(), "i351: init idle");
        Object lvl1 = new Object();
        Object h1 = new Object();
        check(tr.observeLevel(lvl1), "i351: first level observed");
        check(!tr.observeLevel(lvl1), "i351: same level idempotent");
        check(!tr.needsPublish(), "i351: still idle at (0, 0)");
        tr.bindHandler(lvl1, h1);
        check(tr.handlerFor(lvl1) == h1, "i351: handler bound to lvl1");
        tr.updateSent(lvl1, -3);
        checkEq(0, tr.sent(), "i351: negative sent ignored");
        tr.updateSent(lvl1, 5);
        check(tr.needsPublish() && tr.sent() == 5 && tr.confirmed() == 0, "i351: sent 5 pending");
        tr.recordAck(lvl1, h1, 5, 3);
        tr.recordAck(lvl1, h1, 5, 2); // out-of-order lower ack ignored
        tr.recordAck(lvl1, h1, 5, -1); // negative ack ignored
        checkEq((5L << 32) | 3L, tr.snapshot(), "i351: snapshot (5, 3)");
        tr.markPublished(5, 3);
        check(!tr.needsPublish() && tr.hasPublishedNonZero(), "i351: idle after publish");
        tr.updateSent(lvl1, 5);
        check(!tr.needsPublish(), "i351: no churn when unchanged");

        // Dimension change / new ClientLevel resets to (0, 0) and marks publish needed.
        Object lvl2 = new Object();
        Object h2 = new Object();
        check(tr.observeLevel(lvl2), "i351: new level changes identity");
        check(tr.handlerFor(lvl1) == null && tr.handlerFor(lvl2) == null, "i351: old handler dropped");
        checkEq(0L, tr.snapshot(), "i351: reset to (0, 0) on new level");
        check(tr.needsPublish(), "i351: (0, 0) reset needs publish after (5, 3)");
        tr.markPublished(0, 0);
        check(!tr.needsPublish() && !tr.hasPublishedNonZero(), "i351: idle after (0, 0) publish");

        // Stale ack from previous dimension is clamped to current level's sent.
        tr.recordAck(lvl2, h2, 0, 50);
        checkEq(0L, tr.snapshot(), "i351: stale ack at sent=0 clamped to 0");
        tr.recordAck(lvl2, h2, 1, 50);
        checkEq((1L << 32) | 1L, tr.snapshot(), "i351: stale/merged ack at sent=1 clamped to 1");
        tr.updateSent(lvl2, 2);
        checkEq((2L << 32) | 1L, tr.snapshot(), "i351: next action 2 stays unconfirmed");
        tr.markPublished(2, 1);
        tr.markUnpublished();
        check(tr.needsPublish() && !tr.hasPublishedNonZero(), "i351: markUnpublished triggers republish");
        tr.markPublished(2, 1);
        check(tr.observeLevel(null), "i351: null level resets");
        checkEq(0L, tr.snapshot(), "i351: null level -> (0, 0)");
        check(tr.needsPublish(), "i351: null level needs (0, 0) publish");
        tr.resetAll();
        check(!tr.needsPublish() && !tr.hasPublishedNonZero(), "i351: resetAll clears published");

        // WeakReference does not strongly retain an abandoned level/handler.
        Object ephemeralLevel = new Object();
        Object ephemeralHandler = new Object();
        java.lang.ref.WeakReference<Object> weakLvl = new java.lang.ref.WeakReference<>(ephemeralLevel);
        java.lang.ref.WeakReference<Object> weakHdl = new java.lang.ref.WeakReference<>(ephemeralHandler);
        tr.bindHandler(ephemeralLevel, ephemeralHandler);
        ephemeralLevel = null;
        ephemeralHandler = null;
        for (int i = 0; i < 10 && (weakLvl.get() != null || weakHdl.get() != null); i++) {
            System.gc();
            Thread.sleep(10L);
        }
        check(weakLvl.get() == null && weakHdl.get() == null, "i351: level and handler weakly held");

        // 3. HostCoreRuntime gating: CAP_WORLD_READ-only on client, zero HUD leak, blocked on dedicated server.
        byte[] addrRec = new byte[64];
        int addrLen = HudBridgeCodec.encodeServerAddress(addrRec, 0, "mc.example.com");
        byte[] wiRec = new byte[WorldMetaCodec.WORLD_INFO_SET_BYTES];
        WorldMetaCodec.encodeWorldInfoSet(wiRec, 0, 0, 10L, 20L, 0.0f, 0.0f, 1, false, -64, 384);
        for (boolean dedicated : new boolean[] { false, true }) {
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                b, tmp.resolve(dedicated ? "i351-srv" : "i351-cli"), HostAbi.MC_26_4_1, true, false, dedicated
            );
            try {
                rt.init(1L);
                check(!rt.isBlockAckMirrorActive(), "i351: inactive without CAP_WORLD_READ");
                check(!rt.publishBlockAcks(1, 0), "i351: publish blocked without CAP_WORLD_READ");
                checkEq(0L, rt.worldMetaRingAddress(), "i351: worldMeta ring unallocated when inactive");
                checkEq(0L, rt.hudMirrorRingAddress(), "i351: hudMirror ring unallocated when inactive");
                check(rt.clearBlockAcksMirror() == !dedicated, "i351: clear no-op when unallocated on client");
                checkEq(0L, rt.worldMetaRingAddress(), "i351: clear does not allocate ring");

                // Grant CAP_WORLD_READ ONLY (no CAP_HUD).
                rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
                rt.syncHooksMask();
                check(!rt.isHudMirrorActive(), "i351: HUD mirror stays off for .WorldRead-only");
                check(!rt.publishHudMirrorRecord(addrRec, 0, addrLen), "i351: HUD record blocked without CAP_HUD");
                checkEq(0L, rt.hudMirrorRingAddress(), "i351: no HUD ring allocated for .WorldRead-only");
                if (dedicated) {
                    check(!rt.isBlockAckMirrorActive(), "i351: inactive on dedicated server");
                    check(!rt.publishBlockAcks(7, 4), "i351: blocked on dedicated server");
                    check(!rt.clearBlockAcksMirror(), "i351: clear blocked on dedicated server");
                    checkEq(0L, rt.worldMetaRingAddress(), "i351: no ring allocated on dedicated server");
                } else {
                    check(rt.isBlockAckMirrorActive(), "i351: active on client with CAP_WORLD_READ");
                    check(rt.publishBlockAcks(7, 4), "i351: publish (7, 4)");
                    checkEq(0L, rt.hudMirrorRingAddress(), "i351: HUD ring still unallocated after publish");
                    DualSpscRing ring = DualSpscRing.attach(rt.worldMetaRing());
                    byte[] pop = new byte[64];
                    checkEq(16, ring.tryPop(pop), "i351: popped 16 B record");
                    checkEq(WorldMetaCodec.MWM1_MAGIC, Xxh64.le32(pop, 0), "i351: ring magic");
                    checkEq(WorldMetaCodec.OP_BLOCK_ACKS_SET, Xxh64.le32(pop, 4), "i351: ring op");
                    checkEq(7, Xxh64.le32(pop, 8), "i351: ring sent");
                    checkEq(4, Xxh64.le32(pop, 12), "i351: ring confirmed");

                    // clearBlockAcksMirror keeps unread WorldInfo intact and works even after CAP_WORLD_READ drops.
                    check(rt.publishWorldMetaRecord(wiRec, 0, wiRec.length), "i351: push WorldInfo");
                    rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, 0);
                    rt.syncHooksMask();
                    check(!rt.publishBlockAcks(8, 8), "i351: publish blocked after cap drop");
                    check(rt.clearBlockAcksMirror(), "i351: clearBlockAcksMirror works after cap drop");
                    checkEq(WorldMetaCodec.WORLD_INFO_SET_BYTES, ring.tryPop(pop), "i351: WorldInfo preserved");
                    checkEq(16, ring.tryPop(pop), "i351: clear (0, 0) popped");
                    checkEq(WorldMetaCodec.OP_BLOCK_ACKS_SET, Xxh64.le32(pop, 4), "i351: clear op");
                    checkEq(0, Xxh64.le32(pop, 8), "i351: clear sent 0");
                    checkEq(0, Xxh64.le32(pop, 12), "i351: clear confirmed 0");

                    // Sign bursts cannot starve OP_BLOCK_ACKS_SET (16 KiB headroom).
                    rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
                    rt.syncHooksMask();
                    byte[] sbuf = new byte[WorldMetaCodec.MAX_RECORD_BYTES];
                    String full512 = "y".repeat(512);
                    String[] big8 = new String[] { full512, full512, full512, full512, full512, full512, full512, full512 };
                    int bigLen = WorldMetaCodec.encodeSignSet(sbuf, 0, 0, 1, 2, 3, big8);
                    while (rt.tryPublishWorldMetaSignRecord(sbuf, 0, bigLen)) {
                        // fill until reserve stops sign pushes
                    }
                    check(rt.publishBlockAcks(9, 9), "i351: block acks fit inside reserved headroom");

                    // Disconnect clears ring and pushes OP_CLEAR_ALL.
                    rt.onDisconnect();
                    checkEq(8, ring.tryPop(pop), "i351: onDisconnect pushes 8 B clear");
                    checkEq(WorldMetaCodec.OP_CLEAR_ALL, Xxh64.le32(pop, 4), "i351: OP_CLEAR_ALL");
                }
            } finally {
                rt.shutdown();
            }
        }
    }

    private static void testIssue362BlockAppearanceCodecAndGating(Path tmp) throws Exception {
        // 1. ARGB -> RGBA conversion and sRGB <-> linear round-trip.
        checkEq(0x1234_56AB, BlockAppearanceCodec.argbToRgba(0xAB12_3456), "i362: argbToRgba");
        for (int c = 0; c < 256; c++) {
            int rt = BlockAppearanceCodec.linearToSrgbByte(BlockAppearanceCodec.srgbToLinear(c));
            checkEq(c, rt, "i362: sRGB round-trip " + c);
        }

        // 2. Alpha-weighted linear-RGB UV sub-rect averaging (50% black + 50% white -> ~188 sRGB, NOT 128).
        int[] bw = new int[] {
            0x0000_00FF, 0xFFFF_FFFF,
            0xFF00_0000, 0x00FF_00FF, // transparent red must NOT bleed into opaque green!
        };
        BlockAppearanceCodec.SpriteThumb thumb = new BlockAppearanceCodec.SpriteThumb(2, 2, bw, false);
        int topHalf = BlockAppearanceCodec.averageUvRectRgba(thumb, 0.0f, 0.0f, 1.0f, 0.5f);
        int topR = (topHalf >>> 24) & 0xFF;
        check(topR >= 187 && topR <= 189, "i362: linear-RGB 50/50 black+white is ~188, got " + topR);
        checkEq(0xFF, topHalf & 0xFF, "i362: top half opaque alpha");

        int botHalf = BlockAppearanceCodec.averageUvRectRgba(thumb, 0.0f, 0.5f, 1.0f, 1.0f);
        checkEq(0x00, (botHalf >>> 24) & 0xFF, "i362: transparent red ignored (R=0)");
        checkEq(0xFF, (botHalf >>> 16) & 0xFF, "i362: opaque green preserved (G=255)");
        checkEq(0x00, (botHalf >>> 8) & 0xFF, "i362: B=0");
        checkEq(128, botHalf & 0xFF, "i362: 50% coverage alpha=128");

        // Inverted UV rect and fully transparent sub-rect.
        checkEq(topHalf, BlockAppearanceCodec.averageUvRectRgba(thumb, 1.0f, 0.5f, 0.0f, 0.0f), "i362: inverted UV");
        checkEq(0, BlockAppearanceCodec.averageUvRectRgba(thumb, 0.0f, 0.5f, 0.5f, 1.0f), "i362: transparent texel -> 0");

        // Downsample 32x32 ARGB -> 16x16 thumbnail.
        BlockAppearanceCodec.SpriteThumb ds = BlockAppearanceCodec.captureThumbFromArgb(
            32, 32, (x, y) -> (y < 16) ? 0xFFFF_0000 : 0x8000_00FF, true
        );
        check(ds != null && ds.width == 16 && ds.height == 16 && ds.animated, "i362: 32x32 -> 16x16 thumb");
        checkEq(0xFF00_00FF, ds.rgba[0], "i362: top row red RGBA");
        checkEq(0x0000_FF80, ds.rgba[15 * 16], "i362: bottom row half-alpha blue RGBA");

        // 3. 4-sentinel tint classification + 2-pass collision guard for constant tints.
        checkEq(BlockAppearanceCodec.TINT_GRASS, BlockAppearanceCodec.classifyTint(BlockAppearanceCodec.SENTINEL_GRASS), "i362: grass sentinel");
        checkEq(BlockAppearanceCodec.TINT_FOLIAGE, BlockAppearanceCodec.classifyTint(BlockAppearanceCodec.SENTINEL_FOLIAGE), "i362: foliage sentinel");
        checkEq(BlockAppearanceCodec.TINT_DRY_FOLIAGE, BlockAppearanceCodec.classifyTint(BlockAppearanceCodec.SENTINEL_DRY_FOLIAGE), "i362: dry foliage sentinel");
        checkEq(BlockAppearanceCodec.TINT_WATER, BlockAppearanceCodec.classifyTint(BlockAppearanceCodec.SENTINEL_WATER), "i362: water sentinel");
        checkEq(BlockAppearanceCodec.TINT_NONE, BlockAppearanceCodec.classifyTint(0xFF80_A755), "i362: birch constant");
        checkEq(BlockAppearanceCodec.TINT_NONE, BlockAppearanceCodec.classifyTint(0xFF61_9961), "i362: spruce constant");
        checkEq(BlockAppearanceCodec.TINT_NONE, BlockAppearanceCodec.classifyTint(0xFF20_8030), "i362: lily pad constant");
        checkEq(BlockAppearanceCodec.TINT_GRASS,
            BlockAppearanceCodec.classifyTintConfirmed(BlockAppearanceCodec.SENTINEL_GRASS, BlockAppearanceCodec.SENTINEL_GRASS_ALT),
            "i362: confirmed grass");
        checkEq(BlockAppearanceCodec.TINT_NONE,
            BlockAppearanceCodec.classifyTintConfirmed(BlockAppearanceCodec.SENTINEL_GRASS, BlockAppearanceCodec.SENTINEL_GRASS),
            "i362: colliding constant rejected by alt probe");

        // 4. FaceAccumulator separates grass-side dirt base + 25% overlay.
        BlockAppearanceCodec.FaceAccumulator fa = new BlockAppearanceCodec.FaceAccumulator();
        fa.addBase(1.0, BlockAppearanceCodec.srgbToLinear(0x86), BlockAppearanceCodec.srgbToLinear(0x60), BlockAppearanceCodec.srgbToLinear(0x43), 1.0);
        fa.addTinted(BlockAppearanceCodec.TINT_GRASS, 1.0, 1.0, 1.0, 1.0, 0.25);
        checkEq(0x8660_43FF, fa.baseRgba(), "i362: face base dirt");
        checkEq(BlockAppearanceCodec.TINT_GRASS, fa.dominantTintKind(), "i362: face tint kind grass");
        checkEq(0xFFFF_FF40, fa.tintRgba(BlockAppearanceCodec.TINT_GRASS), "i362: face overlay 25% alpha");
        check(Math.abs(fa.effectiveAlpha() - 1.0) < 1e-9, "i362: effective alpha 1.0");

        // 5. MBA1 (64 B records + sorted mod_map) and MBT1 (24 B records) round-trip + header checks.
        BlockAppearanceCodec.StateAppearance s0 = new BlockAppearanceCodec.StateAppearance();
        BlockAppearanceCodec.StateAppearance s1 = new BlockAppearanceCodec.StateAppearance();
        for (int f = 0; f < 6; f++) {
            s1.faceRgba[f] = 0x1020_30FF + (f << 24);
            s1.faceTintRgba[f] = (f == 1) ? 0x9494_94FF : 0;
            s1.faceTintKind[f] = (byte) ((f == 1) ? BlockAppearanceCodec.TINT_GRASS : BlockAppearanceCodec.TINT_NONE);
        }
        s1.renderKind = BlockAppearanceCodec.RENDER_SOLID;
        s1.shapeKind = BlockAppearanceCodec.SHAPE_SLAB_TOP;
        s1.lightEmission = 14;
        s1.lightBlock = 7;
        s1.opacity = 255;
        s1.yMin16 = 8;
        s1.yMax16 = 16;
        s1.flags = BlockAppearanceCodec.FLAG_MASK | 0xE000; // upper reserved bits masked off
        Map<Integer, Integer> modMap = new java.util.HashMap<>();
        modMap.put(9, 1);
        modMap.put(2, 0);
        modMap.put(-1, 0); // filtered
        modMap.put(5, 99); // filtered (OOB)
        modMap.put(HostCoreRuntime.MOD_BLOCK_STATE_BIT, 0); // filtered (bit 30)
        check(BlockAppearanceCodec.encodeMba1(0L, List.of(s0, s1), modMap) == null, "i362: epoch 0 rejected");
        byte[] mba1 = BlockAppearanceCodec.encodeMba1(7L, List.of(s0, s1), modMap);
        check(mba1 != null && BlockAppearanceCodec.hasValidMba1Header(mba1), "i362: MBA1 valid");
        checkEq(32 + 2 * 64 + 2 * 8, mba1.length, "i362: exact MBA1 size");
        checkEq(0x3141_424D, Xxh64.le32(mba1, 0), "i362: MBA1 magic");
        checkEq(7L, Xxh64.le64(mba1, 24), "i362: MBA1 epoch");
        BlockAppearanceCodec.StateAppearance d1 = BlockAppearanceCodec.decodeAppearance(mba1, 32 + 64);
        checkEq(s1.faceRgba[5], d1.faceRgba[5], "i362: faceRgba[E]");
        checkEq(0x9494_94FF, d1.faceTintRgba[1], "i362: faceTintRgba[U]");
        checkEq(BlockAppearanceCodec.TINT_GRASS, d1.faceTintKind[1] & 0xFF, "i362: faceTintKind[U]");
        checkEq(BlockAppearanceCodec.SHAPE_SLAB_TOP, d1.shapeKind, "i362: shapeKind");
        checkEq(14, d1.lightEmission, "i362: lightEmission");
        checkEq(7, d1.lightBlock, "i362: lightBlock");
        checkEq(8, d1.yMin16, "i362: yMin16");
        checkEq(16, d1.yMax16, "i362: yMax16");
        checkEq(BlockAppearanceCodec.FLAG_MASK, d1.flags, "i362: flags masked");
        checkEq(2, Xxh64.le32(mba1, 32 + 128), "i362: mod_map sorted [0].def");
        checkEq(9, Xxh64.le32(mba1, 32 + 136), "i362: mod_map sorted [1].def");
        checkEq(1, Xxh64.le32(mba1, 32 + 140), "i362: mod_map sorted [1].sid");

        byte[] mbt1 = BlockAppearanceCodec.encodeMbt1(8L, List.of(
            new BlockAppearanceCodec.BiomeTintEntry(5, 0xFF6A_7039, 0xFF4C_763C, 0x006A_7039, 0x007B_5334, 0x0061_7B64),
            new BlockAppearanceCodec.BiomeTintEntry(0, 0x0091_BD59, 0x0091_BD59, 0x0077_AB2F, 0x00A3_7546, 0x003F_76E4),
            new BlockAppearanceCodec.BiomeTintEntry(5, 0xFF6A_7039, 0xFF4C_763C, 0x0011_2233, 0x007B_5334, 0x0061_7B64)
        ));
        check(mbt1 != null && BlockAppearanceCodec.hasValidMbt1Header(mbt1), "i362: MBT1 valid");
        checkEq(32 + 2 * 24, mbt1.length, "i362: exact MBT1 size (deduped)");
        checkEq(0x3154_424D, Xxh64.le32(mbt1, 0), "i362: MBT1 magic");
        BlockAppearanceCodec.BiomeTintEntry bt0 = BlockAppearanceCodec.decodeBiomeTint(mbt1, 32);
        BlockAppearanceCodec.BiomeTintEntry bt1 = BlockAppearanceCodec.decodeBiomeTint(mbt1, 56);
        checkEq(0, bt0.biomeId(), "i362: MBT1 sorted [0]");
        checkEq(5, bt1.biomeId(), "i362: MBT1 sorted [1]");
        checkEq(0x006A_7039, bt1.grassRgb(), "i362: MBT1 alpha stripped");
        checkEq(0x004C_763C, bt1.grassAltRgb(), "i362: MBT1 swamp alt");
        checkEq(0x0011_2233, bt1.foliageRgb(), "i362: MBT1 dedup keeps last");
        check(!BlockAppearanceCodec.hasValidMba1Header(Arrays.copyOf(mba1, mba1.length - 1)), "i362: truncated MBA1");
        check(!BlockAppearanceCodec.hasValidMbt1Header(Arrays.copyOf(mbt1, mbt1.length - 1)), "i362: truncated MBT1");

        // 6. HostCoreRuntime gating: client-only + CAP_WORLD_READ required + shutdown clear.
        for (boolean dedicated : new boolean[] { false, true }) {
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                b, tmp.resolve(dedicated ? "i362-srv" : "i362-cli"), HostAbi.MC_26_4_1, true, false, dedicated
            );
            try {
                check(rt.init(1L), "i362: init dedicated=" + dedicated);
                check(!rt.isBlockAppearanceActive(), "i362: inactive without CAP_WORLD_READ");
                check(!rt.publishBlockAppearanceRegion(mba1), "i362: MBA1 blocked without CAP_WORLD_READ");
                check(!rt.publishBiomeTintsRegion(mbt1), "i362: MBT1 blocked without CAP_WORLD_READ");

                rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
                rt.syncHooksMask();
                if (dedicated) {
                    check(!rt.isBlockAppearanceActive(), "i362: inactive on dedicated server");
                    check(!rt.publishBlockAppearanceRegion(mba1), "i362: MBA1 blocked on dedicated server");
                    check(!rt.publishBiomeTintsRegion(mbt1), "i362: MBT1 blocked on dedicated server");
                    check(!rt.hasBlockAppearanceRegion() && !rt.hasBiomeTintsRegion(), "i362: no regions on server");
                } else {
                    check(rt.isBlockAppearanceActive(), "i362: active on client with CAP_WORLD_READ");
                    check(!rt.publishBlockAppearanceRegion(new byte[16]), "i362: bad MBA1 rejected");
                    check(!rt.publishBiomeTintsRegion(new byte[16]), "i362: bad MBT1 rejected");
                    check(rt.publishBlockAppearanceRegion(mba1), "i362: publish MBA1");
                    check(rt.publishBiomeTintsRegion(mbt1), "i362: publish MBT1");
                    OffHeapRegion ar = rt.blockAppearanceRegionForTest();
                    OffHeapRegion tr = rt.biomeTintsRegionForTest();
                    check(ar != null && tr != null, "i362: regions retained");
                    checkEq(Long.toUnsignedString(ar.address()) + ":" + mba1.length,
                        b.configs.get(HostCoreRuntime.CFG_BLOCK_APPEARANCE_REGION), "i362: MBA1 descriptor");
                    checkEq(Long.toUnsignedString(tr.address()) + ":" + mbt1.length,
                        b.configs.get(HostCoreRuntime.CFG_BIOME_TINTS_REGION), "i362: MBT1 descriptor");
                    // Republish and explicit clear of biome tints keeps MBA1.
                    byte[] mba2 = BlockAppearanceCodec.encodeMba1(9L, List.of(s0, s1), modMap);
                    check(rt.publishBlockAppearanceRegion(mba2), "i362: republish MBA1");
                    rt.clearBiomeTintsRegion();
                    check(!rt.hasBiomeTintsRegion() && rt.hasBlockAppearanceRegion(), "i362: clear MBT1 keeps MBA1");
                    checkEq("", b.configs.get(HostCoreRuntime.CFG_BIOME_TINTS_REGION), "i362: MBT1 cleared");
                }
            } finally {
                rt.shutdown();
            }
            if (!dedicated) {
                checkEq("", b.configs.get(HostCoreRuntime.CFG_BLOCK_APPEARANCE_REGION), "i362: MBA1 cleared on shutdown");
                check(!rt.hasBlockAppearanceRegion() && !rt.hasBiomeTintsRegion(), "i362: released on shutdown");
            }
        }
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i362: ABI_SCHEMA_HASH preserved");
    }
    private static void testIssue368WorldIdentityCodecPersistenceAndSpoofBlock(Path tmp) throws Exception {
        // 1. ABI invariant, MWM1 ops 8..10, and dimensionId collision guard.
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i368: ABI_SCHEMA_HASH preserved");
        checkEq(8, WorldMetaCodec.OP_WORLD_IDENTITY_SET, "i368: OP_WORLD_IDENTITY_SET == 8");
        checkEq(9, WorldMetaCodec.OP_DIM_NAME_SET, "i368: OP_DIM_NAME_SET == 9");
        checkEq(10, WorldMetaCodec.OP_DIM_NAME_CLEAR, "i368: OP_DIM_NAME_CLEAR == 10");
        checkEq(56, WorldMetaCodec.WORLD_IDENTITY_WIRE_BYTES, "i368: WorldIdentity wire 56 B");
        checkEq(64, WorldMetaCodec.WORLD_IDENTITY_SET_BYTES, "i368: OP_WORLD_IDENTITY_SET 64 B");
        checkEq(4136, WorldMetaCodec.MAX_RECORD_BYTES, "i368: MAX_RECORD_BYTES unchanged");
        check(McntDefs.DEFAULT_CHANNELS.contains(WorldIdentity.CHANNEL), "i368: marrow:world_id in DEFAULT_CHANNELS");
        checkEq(24, VersionPolicy.HANDSHAKE_BYTES, "i368: MHS1 remains strictly 24 B");

        checkEq(0, WorldIdentity.dimensionIdForKey("minecraft:overworld"), "i368: overworld == 0");
        checkEq(-1, WorldIdentity.dimensionIdForKey("minecraft:the_nether"), "i368: nether == -1");
        checkEq(1, WorldIdentity.dimensionIdForKey("minecraft:the_end"), "i368: end == 1");
        checkEq(-1 ^ 0x4000_0000, WorldIdentity.guardCustomDimensionId(-1), "i368: guard -1");
        checkEq(0x4000_0000, WorldIdentity.guardCustomDimensionId(0), "i368: guard 0");
        checkEq(0x4000_0001, WorldIdentity.guardCustomDimensionId(1), "i368: guard 1");
        checkEq(42, WorldIdentity.guardCustomDimensionId(42), "i368: guard passthrough");
        // "polygenelubricants".hashCode() == Integer.MIN_VALUE; verify non-colliding custom IDs stay exact,
        // and verify a real String whose hashCode() == 0 ("ARcZGUv" or computed) gets XOR-guarded.
        String zeroHashStr = findStringWithHash(0);
        checkEq(0, zeroHashStr.hashCode(), "i368: zeroHashStr.hashCode() == 0");
        checkEq(0x4000_0000, WorldIdentity.dimensionIdForKey(zeroHashStr), "i368: custom hash 0 guarded");
        String oneHashStr = findStringWithHash(1);
        checkEq(0x4000_0001, WorldIdentity.dimensionIdForKey(oneHashStr), "i368: custom hash 1 guarded");
        String negOneHashStr = findStringWithHash(-1);
        checkEq(-1 ^ 0x4000_0000, WorldIdentity.dimensionIdForKey(negOneHashStr), "i368: custom hash -1 guarded");
        checkEq("mymod:aether".hashCode(), WorldIdentity.dimensionIdForKey("mymod:aether"), "i368: custom dim hash");

        // 2. MWM1 encodeWorldIdentitySet, encodeDimNameSet, encodeDimNameClear + bounds/validation.
        byte[] sampleId = new byte[16];
        for (int i = 0; i < 16; i++) sampleId[i] = (byte) (0xA0 + i);
        byte[] rec = new byte[600];
        checkEq(0, WorldMetaCodec.encodeWorldIdentitySet(null, 0, sampleId, 1L, 2L, 3L, 4L, 0, 1, 2, 0), "i368: null dst");
        checkEq(0, WorldMetaCodec.encodeWorldIdentitySet(new byte[63], 0, sampleId, 1L, 2L, 3L, 4L, 0, 1, 2, 0), "i368: short dst");
        checkEq(0, WorldMetaCodec.encodeWorldIdentitySet(rec, 0, new byte[15], 1L, 2L, 3L, 4L, 0, 1, 2, 0), "i368: short id");
        checkEq(0, WorldMetaCodec.encodeWorldIdentitySet(rec, 0, sampleId, 1L, 2L, 3L, 4L, 0, 7, 2, 0), "i368: bad source");
        checkEq(0, WorldMetaCodec.encodeWorldIdentitySet(rec, 0, sampleId, 1L, 2L, 3L, 4L, 0, 1, 3, 0), "i368: bad conf");
        checkEq(0, WorldMetaCodec.encodeWorldIdentitySet(rec, 0, sampleId, 1L, 2L, 3L, 4L, 0, 1, 2, 8), "i368: bad flags");
        long dkh = Xxh64.hash("minecraft:the_nether");
        long dth = Xxh64.hash("minecraft:the_nether");
        checkEq(64, WorldMetaCodec.encodeWorldIdentitySet(rec, 4, sampleId, dkh, dth, 11L, 22L, -1,
            WorldIdentity.SOURCE_REMOTE_MARROW, WorldIdentity.CONFIDENCE_AUTHORITATIVE,
            WorldIdentity.FLAG_IS_FLAT | WorldIdentity.FLAG_HARDCORE), "i368: encode 64 B at off 4");
        checkEq(WorldMetaCodec.MWM1_MAGIC, Xxh64.le32(rec, 4), "i368: MWM1 magic");
        checkEq(WorldMetaCodec.OP_WORLD_IDENTITY_SET, Xxh64.le32(rec, 8), "i368: op 8");
        check(Arrays.equals(sampleId, Arrays.copyOfRange(rec, 12, 28)), "i368: world_id bytes");
        checkEq(dkh, Xxh64.le64(rec, 28), "i368: dim_key_hash");
        checkEq(dth, Xxh64.le64(rec, 36), "i368: dim_type_hash");
        checkEq(11L, Xxh64.le64(rec, 44), "i368: world_epoch");
        checkEq(22L, Xxh64.le64(rec, 52), "i368: dim_epoch");
        checkEq(-1, Xxh64.le32(rec, 60), "i368: dim");
        checkEq(WorldIdentity.SOURCE_REMOTE_MARROW, rec[64] & 0xFF, "i368: source");
        checkEq(WorldIdentity.CONFIDENCE_AUTHORITATIVE, rec[65] & 0xFF, "i368: confidence");
        checkEq(WorldIdentity.FLAG_IS_FLAT | WorldIdentity.FLAG_HARDCORE,
            (rec[66] & 0xFF) | ((rec[67] & 0xFF) << 8), "i368: flags");

        checkEq(0, WorldMetaCodec.encodeDimNameSet(rec, 0, 0, ""), "i368: empty dim name rejected");
        checkEq(0, WorldMetaCodec.encodeDimNameSet(rec, 0, 0, "bad\nname"), "i368: ctrl dim name rejected");
        checkEq(0, WorldMetaCodec.encodeDimNameSet(rec, 0, 0, "a".repeat(513)), "i368: >512 dim name rejected");
        int dnLen = WorldMetaCodec.encodeDimNameSet(rec, 0, -1, "minecraft:the_nether");
        checkEq(16 + "minecraft:the_nether".length(), dnLen, "i368: dim name len");
        checkEq(WorldMetaCodec.OP_DIM_NAME_SET, Xxh64.le32(rec, 4), "i368: op 9");
        checkEq(-1, Xxh64.le32(rec, 8), "i368: dim name dim");
        checkEq("minecraft:the_nether".length(), Xxh64.le32(rec, 12), "i368: dim name u32 len");
        checkEq(8, WorldMetaCodec.encodeDimNameClear(rec, 0), "i368: dim name clear len");
        checkEq(WorldMetaCodec.OP_DIM_NAME_CLEAR, Xxh64.le32(rec, 4), "i368: op 10");

        // 3. MWI1 encode/decode and strict validation.
        java.util.UUID u1 = java.util.UUID.fromString("12345678-9abc-4def-8123-456789abcdef");
        java.util.UUID u2 = java.util.UUID.fromString("fedcba98-7654-4321-8fed-cba987654321");
        check(WorldIdentity.encodeMwi1(null, 0) == null, "i368: MWI1 null rejected");
        check(WorldIdentity.encodeMwi1(new java.util.UUID(0L, 0L), 0) == null, "i368: MWI1 nil rejected");
        check(WorldIdentity.encodeMwi1(u1, 1) == null, "i368: MWI1 nonzero flags rejected");
        byte[] mwi = WorldIdentity.encodeMwi1(u1, 0);
        checkEq(24, mwi.length, "i368: MWI1 24 B");
        checkEq(0x3149_574D, Xxh64.le32(mwi, 0), "i368: MWI1 magic");
        WorldIdentity.Mwi1Frame dec = WorldIdentity.decodeMwi1(mwi);
        check(dec != null && dec.version() == 1 && dec.flags() == 0 && u1.equals(dec.uuid()), "i368: MWI1 roundtrip");
        check(WorldIdentity.decodeMwi1(Arrays.copyOf(mwi, 23)) == null, "i368: MWI1 short rejected");
        check(WorldIdentity.decodeMwi1(Arrays.copyOf(mwi, 25)) == null, "i368: MWI1 long rejected");
        byte[] badVer = mwi.clone(); badVer[4] = 2;
        check(WorldIdentity.decodeMwi1(badVer) == null, "i368: MWI1 bad ver rejected");
        byte[] badFlags = mwi.clone(); badFlags[6] = 1;
        check(WorldIdentity.decodeMwi1(badFlags) == null, "i368: MWI1 bad flags rejected");
        byte[] badMagic = mwi.clone(); badMagic[0] ^= 1;
        check(WorldIdentity.decodeMwi1(badMagic) == null, "i368: MWI1 bad magic rejected");
        byte[] nilFrame = mwi.clone(); Arrays.fill(nilFrame, 8, 24, (byte) 0);
        check(WorldIdentity.decodeMwi1(nilFrame) == null, "i368: MWI1 nil decode rejected");

        // 4. Domain-separated BLAKE3 derivation (no spoofing, proxy backends distinct, vanilla order-independent).
        String keyA = HostCoreRuntime.remoteServerDirKey("play.alpha.example:25565", "Alpha", false, false);
        String keyB = HostCoreRuntime.remoteServerDirKey("play.beta.example:25565", "Beta", false, false);
        byte[] rawLocal = WorldIdentity.uuidToBytes(u1);
        byte[] remA1 = WorldIdentity.deriveRemoteMarrowId(keyA, u1);
        byte[] remB1 = WorldIdentity.deriveRemoteMarrowId(keyB, u1);
        byte[] remA2 = WorldIdentity.deriveRemoteMarrowId(keyA, u2);
        check(!Arrays.equals(rawLocal, remA1), "i368: remote cannot spoof local UUID");
        check(!Arrays.equals(remA1, remB1), "i368: server B cannot spoof server A with same UUID");
        check(!Arrays.equals(remA1, remA2), "i368: proxy backend / reset behind same address differs");
        check(Arrays.equals(remA1, WorldIdentity.deriveRemoteMarrowId(keyA, u1)), "i368: remote derivation deterministic");

        byte[] van1 = WorldIdentity.deriveRemoteVanillaId(
            keyA, List.of("minecraft:the_end", "minecraft:overworld", "minecraft:the_nether"), false, false, 63);
        byte[] van1Reordered = WorldIdentity.deriveRemoteVanillaId(
            keyA, List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"), false, false, 63);
        byte[] vanHc = WorldIdentity.deriveRemoteVanillaId(
            keyA, List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"), true, false, 63);
        byte[] vanFlat = WorldIdentity.deriveRemoteVanillaId(
            keyA, List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"), false, true, 63);
        byte[] vanSea = WorldIdentity.deriveRemoteVanillaId(
            keyA, List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"), false, false, -60);
        byte[] vanB = WorldIdentity.deriveRemoteVanillaId(
            keyB, List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"), false, false, 63);
        check(Arrays.equals(van1, van1Reordered), "i368: vanilla derivation sorts levels");
        check(!Arrays.equals(van1, vanHc), "i368: vanilla differs on hardcore");
        check(!Arrays.equals(van1, vanFlat), "i368: vanilla differs on isFlat");
        check(!Arrays.equals(van1, vanSea), "i368: vanilla differs on seaLevel");
        check(!Arrays.equals(van1, vanB), "i368: vanilla differs on server key");
        check(!Arrays.equals(van1, remA1), "i368: vanilla vs marrow domain separated");

        // 5. Local .marrow/world_id persistence: trailing '.', copy vs rename, path traversal, non-regular file.
        Path saves = tmp.resolve("i368-saves");
        Path orig = saves.resolve("Alpha");
        Files.createDirectories(orig);
        // Simulate Minecraft's LevelResource.ROOT returning "<dir>/.".
        java.util.UUID origId = WorldIdentity.loadOrCreateLocalId(orig.resolve("."), null);
        checkEq(4, origId.version(), "i368: minted UUIDv4");
        check(origId.equals(WorldIdentity.loadOrCreateLocalId(orig, null)), "i368: reopen keeps UUID");
        String persisted = Files.readString(orig.resolve(".marrow").resolve("world_id"), StandardCharsets.UTF_8);
        check(persisted.contains("last_folder=Alpha\n"), "i368: last_folder normalized without dot");

        // Copy Alpha -> AlphaCopy while Alpha still exists with same UUID => mints fresh UUID!
        Path copy = saves.resolve("AlphaCopy");
        Files.createDirectories(copy.resolve(".marrow"));
        Files.copy(orig.resolve(".marrow").resolve("world_id"), copy.resolve(".marrow").resolve("world_id"));
        java.util.UUID copyId = WorldIdentity.loadOrCreateLocalId(copy, null);
        check(!copyId.equals(origId), "i368: copied world mints new UUID");
        check(origId.equals(WorldIdentity.loadOrCreateLocalId(orig, null)), "i368: original keeps UUID after copy");
        check(copyId.equals(WorldIdentity.loadOrCreateLocalId(copy, null)), "i368: copy keeps its new UUID on reopen");

        // Rename Alpha -> AlphaRenamed (sibling Alpha gone) => keeps UUID and updates last_folder!
        Path renamed = saves.resolve("AlphaRenamed");
        Files.move(orig, renamed);
        java.util.UUID renamedId = WorldIdentity.loadOrCreateLocalId(renamed, null);
        check(renamedId.equals(origId), "i368: renamed world keeps UUID");
        String renamedText = Files.readString(renamed.resolve(".marrow").resolve("world_id"), StandardCharsets.UTF_8);
        check(renamedText.contains("last_folder=AlphaRenamed\n"), "i368: rename updates last_folder");

        // Copy into a folder whose last_folder tries path traversal ("../AlphaRenamed") => ignored, not traversed.
        Path trav = saves.resolve("Trav");
        Files.createDirectories(trav.resolve(".marrow"));
        Files.writeString(trav.resolve(".marrow").resolve("world_id"),
            "version=1\nuuid=" + origId + "\nlast_folder=../AlphaRenamed\n", StandardCharsets.UTF_8);
        check(origId.equals(WorldIdentity.loadOrCreateLocalId(trav, null)), "i368: traversal last_folder ignored");
        check(!WorldIdentity.isSafeSingleFolderName(".."), "i368: .. rejected");
        check(!WorldIdentity.isSafeSingleFolderName("a/b"), "i368: slash rejected");
        check(!WorldIdentity.isSafeSingleFolderName("a\\b"), "i368: backslash rejected");
        check(!WorldIdentity.isSafeSingleFolderName("C:foo"), "i368: colon rejected");

        // Non-regular world_id (directory) is refused without crashing or deleting it.
        Path dirTrap = saves.resolve("DirTrap");
        Files.createDirectories(dirTrap.resolve(".marrow").resolve("world_id"));
        java.util.UUID trapId = WorldIdentity.loadOrCreateLocalId(dirTrap, null);
        check(trapId != null && Files.isDirectory(dirTrap.resolve(".marrow").resolve("world_id")),
            "i368: non-regular world_id left untouched");

        // 6. Tracker lifecycle: HANDSHAKE_PENDING 40-tick timeout, MWI1 upgrade, respawn, singleplayer, monotonic epochs.
        WorldIdentity.Tracker tr = new WorldIdentity.Tracker();
        check(!tr.snapshot().isConnected(), "i368: initially disconnected");
        Object lis1 = new Object();
        Object lvl1 = new Object();
        Object lvl2 = new Object();
        WorldIdentity.Snapshot s1 = tr.onRemoteClientLogin(
            lis1, lvl1, keyA, false, false,
            "minecraft:overworld", "minecraft:overworld",
            List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"),
            false, false, 63);
        checkEq(WorldIdentity.SOURCE_REMOTE_VANILLA, s1.source(), "i368: remote vanilla before MWI1");
        checkEq(WorldIdentity.CONFIDENCE_HEURISTIC, s1.confidence(), "i368: heuristic before MWI1");
        checkEq(WorldIdentity.FLAG_HANDSHAKE_PENDING, s1.flags(), "i368: HANDSHAKE_PENDING set");
        checkEq(1L, s1.worldEpoch(), "i368: world_epoch 1");
        checkEq(1L, s1.dimEpoch(), "i368: dim_epoch 1");
        for (int t = 1; t < WorldIdentity.HANDSHAKE_TIMEOUT_TICKS; t++) {
            check(!tr.tickClientHandshake(), "i368: still pending at tick " + t);
            check((tr.snapshot().flags() & WorldIdentity.FLAG_HANDSHAKE_PENDING) != 0, "i368: flag set at tick " + t);
        }
        check(tr.tickClientHandshake(), "i368: expires at tick 40");
        WorldIdentity.Snapshot s1Timeout = tr.snapshot();
        checkEq(0, s1Timeout.flags() & WorldIdentity.FLAG_HANDSHAKE_PENDING, "i368: flag cleared at tick 40");
        checkEq(WorldIdentity.CONFIDENCE_HEURISTIC, s1Timeout.confidence(), "i368: still heuristic after timeout");
        checkEq(1L, s1Timeout.worldEpoch(), "i368: timeout does not bump world_epoch");
        check(!tr.tickClientHandshake(), "i368: tick 41 is no-op");

        // Same-dim same-level respawn does not bump dim_epoch; cross-dim / new ClientLevel does.
        check(!tr.onClientRespawn(lvl1, "minecraft:overworld", "minecraft:overworld", false), "i368: same-level respawn noop");
        check(tr.onClientRespawn(lvl2, "minecraft:the_nether", "minecraft:the_nether", false), "i368: cross-dim respawn");
        checkEq(-1, tr.snapshot().dim(), "i368: respawn dim -1");
        checkEq(2L, tr.snapshot().dimEpoch(), "i368: dim_epoch bumped to 2");
        checkEq(1L, tr.snapshot().worldEpoch(), "i368: world_epoch unchanged on respawn");

        // LAN login + MWI1 upgrade (before timeout) + duplicate ignore + proxy backend swap.
        Object lis2 = new Object();
        WorldIdentity.Snapshot s2 = tr.onRemoteClientLogin(
            lis2, new Object(), keyA, true, false,
            "minecraft:overworld", "minecraft:overworld",
            List.of("minecraft:overworld"), true, true, 0);
        checkEq(WorldIdentity.SOURCE_LAN_VANILLA, s2.source(), "i368: LAN vanilla");
        checkEq(2L, s2.worldEpoch(), "i368: world_epoch 2");
        checkEq(WorldIdentity.FLAG_HANDSHAKE_PENDING | WorldIdentity.FLAG_IS_FLAT | WorldIdentity.FLAG_HARDCORE,
            s2.flags(), "i368: LAN flags");
        check(!tr.onClientMwi1(lis2, badVer), "i368: malformed MWI1 ignored");
        check(tr.onClientMwi1(lis2, WorldIdentity.encodeMwi1(u1, 0)), "i368: MWI1 upgrades");
        WorldIdentity.Snapshot s2Up = tr.snapshot();
        checkEq(WorldIdentity.SOURCE_LAN_MARROW, s2Up.source(), "i368: upgraded to LAN_MARROW");
        checkEq(WorldIdentity.CONFIDENCE_AUTHORITATIVE, s2Up.confidence(), "i368: upgraded to AUTHORITATIVE");
        checkEq(WorldIdentity.FLAG_IS_FLAT | WorldIdentity.FLAG_HARDCORE, s2Up.flags(), "i368: pending cleared, other flags kept");
        checkEq(3L, s2Up.worldEpoch(), "i368: MWI1 bumped world_epoch to 3");
        check(Arrays.equals(remA1, s2Up.worldId()), "i368: MWI1 domain-separated ID");
        check(!tr.onClientMwi1(lis2, WorldIdentity.encodeMwi1(u1, 0)), "i368: duplicate MWI1 ignored");
        checkEq(3L, tr.snapshot().worldEpoch(), "i368: duplicate does not bump epoch");
        check(tr.onClientMwi1(lis2, WorldIdentity.encodeMwi1(u2, 0)), "i368: proxy swap MWI1 applied");
        checkEq(4L, tr.snapshot().worldEpoch(), "i368: proxy swap bumped world_epoch to 4");
        check(Arrays.equals(remA2, tr.snapshot().worldId()), "i368: proxy swap new ID");

        // Early MWI1 arriving before handleLogin for a new listener is buffered and applied on login.
        Object lis3 = new Object();
        check(!tr.onClientMwi1(lis3, WorldIdentity.encodeMwi1(u1, 0)), "i368: early MWI1 buffered");
        WorldIdentity.Snapshot s3 = tr.onRemoteClientLogin(
            lis3, new Object(), keyB, false, false,
            "minecraft:overworld", "minecraft:overworld", List.of("minecraft:overworld"), false, false, 63);
        checkEq(WorldIdentity.SOURCE_REMOTE_MARROW, s3.source(), "i368: buffered MWI1 -> REMOTE_MARROW");
        checkEq(WorldIdentity.CONFIDENCE_AUTHORITATIVE, s3.confidence(), "i368: buffered MWI1 -> AUTHORITATIVE");
        checkEq(0, s3.flags(), "i368: buffered MWI1 has no pending flag");
        check(Arrays.equals(remB1, s3.worldId()), "i368: buffered MWI1 uses keyB");

        // Local server + integrated client login does not double-bump world_epoch, and ignores MWI1.
        tr.clear();
        check(!tr.snapshot().isConnected(), "i368: cleared");
        WorldIdentity.Snapshot sl = tr.onLocalServerLoad(
            u1, "minecraft:overworld", "minecraft:overworld",
            List.of("minecraft:overworld", "minecraft:the_nether"), false, false);
        checkEq(WorldIdentity.SOURCE_LOCAL, sl.source(), "i368: local source");
        check(sl.worldEpoch() > s3.worldEpoch(), "i368: epoch monotonic across disconnect");
        WorldIdentity.Snapshot slc = tr.onLocalClientLogin(
            new Object(), new Object(), null, "minecraft:the_nether", "minecraft:the_nether",
            List.of("minecraft:overworld", "minecraft:the_nether"), false, false);
        checkEq(sl.worldEpoch(), slc.worldEpoch(), "i368: integrated login keeps world_epoch");
        checkEq(sl.dimEpoch() + 1L, slc.dimEpoch(), "i368: integrated login in nether bumps dim_epoch");
        check(!tr.onClientMwi1(new Object(), WorldIdentity.encodeMwi1(u2, 0)), "i368: local ignores MWI1");

        // 7. HostCoreRuntime: publishWorldIdentityRecord (works without CAP_WORLD_READ, rejects other ops),
        //    auto-republish after clearWorldMetaMirror, and marrow:world_id spoof blocking.
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("i368-rt"), HostAbi.MC_26_4_1, true, false, false);
        try {
            rt.init(1L);
            // Spoof prevention on reserved channel marrow:world_id.
            check(!rt.registerNetChannel(WorldIdentity.CHANNEL), "i368: registerNetChannel blocks marrow:world_id");
            check(!rt.isNetChannelAllowed(WorldIdentity.CHANNEL), "i368: isNetChannelAllowed blocks marrow:world_id");
            check(!rt.sendNetS2c(0L, WorldIdentity.CHANNEL, mwi), "i368: sendNetS2c blocks marrow:world_id");
            check(!rt.decodeAndEnqueueRemotePayload(true, 0L, WorldIdentity.CHANNEL, mwi),
                "i368: direct S2C marrow:world_id blocked from PacketArena");
            check(!rt.decodeAndEnqueueRemotePayload(false, 1L, WorldIdentity.CHANNEL, mwi),
                "i368: direct C2S marrow:world_id blocked from PacketArena");
            byte[] rawSpoof = HostCoreRuntime.encodeMarrowRawFrame(WorldIdentity.CHANNEL_HASH, 0, mwi);
            check(!rt.decodeAndEnqueueRemotePayload(true, 0L, HostCoreRuntime.CHANNEL_MARROW_RAW, rawSpoof),
                "i368: marrow:raw spoofed S2C marrow:world_id hash blocked");
            check(!rt.decodeAndEnqueueRemotePayload(false, 1L, HostCoreRuntime.CHANNEL_MARROW_RAW, rawSpoof),
                "i368: marrow:raw spoofed C2S marrow:world_id hash blocked");
            checkEq(HostCoreRuntime.CHANNEL_MARROW_RAW,
                HostCoreRuntime.resolvePacketChannelName(WorldIdentity.CHANNEL_HASH),
                "i368: resolvePacketChannelName never maps to marrow:world_id");

            // publishWorldIdentityRecord rejects non-identity MWM1 ops (e.g. OP_WORLD_INFO_SET).
            byte[] wiRec = new byte[WorldMetaCodec.WORLD_INFO_SET_BYTES];
            WorldMetaCodec.encodeWorldInfoSet(wiRec, 0, 0, 1L, 2L, 0f, 0f, 1, false, -64, 384);
            check(!rt.publishWorldIdentityRecord(wiRec, 0, wiRec.length), "i368: rejects OP_WORLD_INFO_SET");
            checkEq(0L, rt.worldMetaRingAddress(), "i368: rejected push does not allocate ring");

            // Publishes even with activeCapsMask == 0 so runtime keeps world_identity internally (for Cache).
            check(tr.flush(rt), "i368: tracker flushes without CAP_WORLD_READ");
            check(!tr.isDirty(), "i368: tracker clean after flush");
            DualSpscRing ring = DualSpscRing.attach(rt.worldMetaRing());
            byte[] pop = new byte[128];
            checkEq(8, ring.tryPop(pop), "i368: pop OP_DIM_NAME_CLEAR");
            checkEq(WorldMetaCodec.OP_DIM_NAME_CLEAR, Xxh64.le32(pop, 4), "i368: op 10 popped");
            check(ring.tryPop(pop) > 16 && Xxh64.le32(pop, 4) == WorldMetaCodec.OP_DIM_NAME_SET
                && Xxh64.le32(pop, 8) == -1, "i368: sorted dim -1 first");
            check(ring.tryPop(pop) > 16 && Xxh64.le32(pop, 4) == WorldMetaCodec.OP_DIM_NAME_SET
                && Xxh64.le32(pop, 8) == 0, "i368: sorted dim 0 second");
            checkEq(64, ring.tryPop(pop), "i368: pop OP_WORLD_IDENTITY_SET");
            checkEq(WorldMetaCodec.OP_WORLD_IDENTITY_SET, Xxh64.le32(pop, 4), "i368: op 8 popped");
            check(ring.tryPop(pop) < 0, "i368: ring drained");

            // clearWorldMetaMirror advances worldMetaClearSeq -> next flush auto-republishes.
            long seq0 = rt.worldMetaClearSeq();
            rt.clearWorldMetaMirror();
            check(rt.worldMetaClearSeq() == seq0 + 1L, "i368: clearSeq incremented");
            checkEq(8, ring.tryPop(pop), "i368: pop OP_CLEAR_ALL");
            check(tr.flush(rt), "i368: auto-republish after clear");
            checkEq(8, ring.tryPop(pop), "i368: republished OP_DIM_NAME_CLEAR");
            while (ring.tryPop(pop) >= 0) {
                // drain remaining republished records
            }

            // clearAndPublish pushes OP_DIM_NAME_CLEAR + zeroed OP_WORLD_IDENTITY_SET.
            tr.clearAndPublish(rt);
            checkEq(8, ring.tryPop(pop), "i368: clearAndPublish dim clear");
            checkEq(WorldMetaCodec.OP_DIM_NAME_CLEAR, Xxh64.le32(pop, 4), "i368: clear op 10");
            checkEq(64, ring.tryPop(pop), "i368: clearAndPublish zero id");
            checkEq(WorldIdentity.SOURCE_NONE, pop[60] & 0xFF, "i368: cleared source NONE");
            check(WorldIdentity.isAllZero(Arrays.copyOfRange(pop, 8, 24)), "i368: cleared world_id zero");
        } finally {
            rt.shutdown();
        }
    }

    /** Constructs a 7-char ASCII String whose {@link String#hashCode()} equals {@code target} (31^7 > 2^32). */
    private static String findStringWithHash(int target) {
        long base = 0L;
        for (int i = 0; i < 7; i++) base = (base * 31L + '0') & 0xFFFF_FFFFL;
        long rem = (Integer.toUnsignedLong(target) - base) & 0xFFFF_FFFFL;
        char[] chars = new char[7];
        for (int i = 6; i >= 0; i--) {
            chars[i] = (char) ('0' + (int) (rem % 31L));
            rem /= 31L;
        }
        String s = new String(chars);
        if (s.hashCode() != target) {
            throw new AssertionError("findStringWithHash failed for " + target + ": got " + s.hashCode());
        }
        return s;
    }

    private static void testIssue360AtmosphereMrs2AndSeamMask(Path tmp) throws Exception {
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i360: ABI_SCHEMA_HASH preserved");
        checkEq(0x3253_524D, LodBridgeCodec.MRS2_MAGIC, "i360: MRS2 magic");
        check(LodBridgeCodec.MRS2_MAGIC != 0x3153_524D, "i360: MRS2 != MRS1 redstone");
        checkEq(64, LodBridgeCodec.MRS2_HEADER_BYTES, "i360: MRS2 hdr 64 B");
        checkEq(131_072, LodBridgeCodec.MRS2_DATA_BYTES, "i360: MRS2 data 128 KiB");
        checkEq(131_136, LodBridgeCodec.MRS2_TOTAL_BYTES, "i360: MRS2 total 131136 B");
        checkEq(131_072, LodBridgeCodec.SEAM_TEX_BYTES, "i360: seam tex 128 KiB");
        checkEq(108, LodBridgeCodec.MGM1_ATMOSPHERE_INFO_BYTES, "i360: MGM1 op 2 108 B");
        checkEq(36, LodBridgeCodec.MGM1_RENDERED_SECTIONS_EPOCH_BYTES, "i360: MGM1 op 3 36 B");
        checkEq(22, LodBridgeCodec.MRHI_RES_FAR_PLANE, "i360: subop 22");
        checkEq(23, LodBridgeCodec.MRHI_RES_FOG_OVERRIDE, "i360: subop 23");
        checkEq(24, LodBridgeCodec.MRHI_RES_CLOUD_RANGE, "i360: subop 24");
        checkEq(29, LodBridgeCodec.MRHI_RES_ENTITY_POSE, "i456: subop 29");
        checkEq(16, LodBridgeCodec.MRHI_RES_ENTITY_POSE_HDR_BYTES, "i456: pose hdr 16 B");
        checkEq(32, LodBridgeCodec.MRHI_RES_ENTITY_POSE_ENTRY_BYTES, "i456: pose entry 32 B");
        checkEq(2064, LodBridgeCodec.MRHI_RES_ENTITY_POSE_MAX_BYTES, "i456: pose max 2064 B");
        check(LodBridgeCodec.isValidEntityPoseHeader(29, LodBridgeCodec.ENTITY_POSE_FLAG_CLEAR, 0, 0, 16), "i456: clear hdr ok");
        check(!LodBridgeCodec.isValidEntityPoseHeader(29, 2, 0, 0, 16), "i456: bad flag");
        check(!LodBridgeCodec.isValidEntityPoseHeader(29, 0, 1, 1, 48), "i456: bad reserved");
        check(!LodBridgeCodec.isValidEntityPoseHeader(29, 0, 1, 0, 47), "i456: bad len");
        check(!LodBridgeCodec.isValidEntityPoseHeader(29, 0, 65, 0, 16 + 65 * 32), "i456: batch > 64");
        byte[] epBuf = new byte[48];
        checkEq(16, LodBridgeCodec.encodeEntityPoseHeader(epBuf, 0, 0, 1), "i456: encode hdr");
        checkEq(32, LodBridgeCodec.encodeEntityPoseEntry(epBuf, 16, 42, LodBridgeCodec.POSE_PART_HEAD, 0.5f, 99f, -0.25f, 0.125f, -9f, 0f), "i456: encode entry");
        LodBridgeCodec.EntityPoseEntry ep = LodBridgeCodec.decodeEntityPoseEntry(epBuf, 16);
        check(ep != null && ep.entityId() == 42 && ep.part() == 0 && ep.rotY() == LodBridgeCodec.POSE_ROT_MAX_RAD && ep.posY() == -LodBridgeCodec.POSE_POS_MAX_BLOCKS, "i456: decode clamped");
        checkEq(-1, LodBridgeCodec.encodeEntityPoseEntry(epBuf, 16, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f), "i456: reject id 0");
        // #742 MRHI_RES_BANNER_CLOTH (36, 16 B hdr + 172 B * count, max 12 = 2080 B) codec.
        checkEq(36, LodBridgeCodec.MRHI_RES_BANNER_CLOTH, "i742: subop 36");
        checkEq(16, LodBridgeCodec.MRHI_RES_BANNER_CLOTH_HDR_BYTES, "i742: hdr 16 B");
        checkEq(172, LodBridgeCodec.MRHI_RES_BANNER_CLOTH_ENTRY_BYTES, "i742: entry 172 B");
        checkEq(2080, LodBridgeCodec.MRHI_RES_BANNER_CLOTH_MAX_BYTES, "i742: max 2080 B");
        check(LodBridgeCodec.isValidBannerClothHeader(36, LodBridgeCodec.BANNER_CLOTH_FLAG_CLEAR, 0, 0, 16), "i742: clear hdr ok");
        check(!LodBridgeCodec.isValidBannerClothHeader(36, 2, 0, 0, 16), "i742: bad flag");
        check(!LodBridgeCodec.isValidBannerClothHeader(36, 0, 1, 1, 188), "i742: bad reserved");
        check(!LodBridgeCodec.isValidBannerClothHeader(36, 0, 1, 0, 187), "i742: bad len");
        check(!LodBridgeCodec.isValidBannerClothHeader(36, 0, 13, 0, 16 + 13 * 172), "i742: batch > 12");
        byte[] bcBuf = new byte[188];
        float[] bcRows = new float[40];
        bcRows[0] = -4.0f;
        bcRows[39] = 4.0f;
        checkEq(16, LodBridgeCodec.encodeBannerClothHeader(bcBuf, 0, 0, 1), "i742: encode hdr");
        checkEq(172, LodBridgeCodec.encodeBannerClothEntry(bcBuf, 16, -12, 64, 34, bcRows), "i742: encode entry");
        LodBridgeCodec.BannerClothEntry bcDec = LodBridgeCodec.decodeBannerClothEntry(bcBuf, 16);
        check(bcDec != null && bcDec.x() == -12 && bcDec.y() == 64 && bcDec.z() == 34
            && bcDec.rows()[0] == -4.0f && bcDec.rows()[39] == 4.0f, "i742: decode entry");
        bcRows[5] = 4.01f;
        checkEq(-1, LodBridgeCodec.encodeBannerClothEntry(bcBuf, 16, 0, 0, 0, bcRows), "i742: reject > 4.0");
        bcRows[5] = Float.NaN;
        checkEq(-1, LodBridgeCodec.encodeBannerClothEntry(bcBuf, 16, 0, 0, 0, bcRows), "i742: reject NaN");
        // #766 ClientVfxCodec wind field (419) + InterceptedParticle flags mask.
        checkEq(419, ClientVfxCodec.SYNC_OP_SET_CLIENT_PARTICLE_WIND_FIELD, "i766: sync op 419");
        check(ClientVfxCodec.isClientSyncOp(419) && !ClientVfxCodec.isCommonSyncOp(419), "i766: client-only 419");
        checkEq(ClientVfxCodec.PARTICLE_FLAG_OVERRIDE_LIMITER | ClientVfxCodec.PARTICLE_FLAG_ALWAYS_SHOW,
            ClientVfxCodec.INTERCEPTED_PARTICLE_FLAG_MASK, "i766: intercept flag mask");
        check(ClientVfxCodec.isValidParticleWindField(4, 2, 2, new float[8]), "i766: 2x2 ok");
        check(ClientVfxCodec.isValidParticleWindField(0, 0, 0, new float[0]), "i766: empty clear ok");
        check(!ClientVfxCodec.isValidParticleWindField(4, 33, 1, new float[66]), "i766: dim > 32 rejected");
        check(!ClientVfxCodec.isValidParticleWindField(4, 1, 1, new float[] { 4.1f, 0f }), "i766: flow > 4 rejected");
        // #761 MRHI_RES_BLOCK_ENTITY_POSE (37, 16 B hdr + 56 B * count, max 32 = 1808 B) codec.
        checkEq(37, LodBridgeCodec.MRHI_RES_BLOCK_ENTITY_POSE, "i761: subop 37");
        checkEq(16, LodBridgeCodec.MRHI_RES_BLOCK_ENTITY_POSE_HDR_BYTES, "i761: hdr 16 B");
        checkEq(56, LodBridgeCodec.MRHI_RES_BLOCK_ENTITY_POSE_ENTRY_BYTES, "i761: entry 56 B");
        checkEq(1808, LodBridgeCodec.MRHI_RES_BLOCK_ENTITY_POSE_MAX_BYTES, "i761: max 1808 B");
        check(LodBridgeCodec.isValidBlockEntityPoseHeader(37, LodBridgeCodec.BE_POSE_FLAG_CLEAR, 0, 0, 16), "i761: clear hdr ok");
        check(!LodBridgeCodec.isValidBlockEntityPoseHeader(37, 2, 0, 0, 16), "i761: bad flag");
        check(!LodBridgeCodec.isValidBlockEntityPoseHeader(37, 0, 1, 1, 72), "i761: bad reserved");
        check(!LodBridgeCodec.isValidBlockEntityPoseHeader(37, 0, 1, 0, 71), "i761: bad len");
        check(!LodBridgeCodec.isValidBlockEntityPoseHeader(37, 0, 33, 0, 16 + 33 * 56), "i761: batch > 32");
        byte[] bepBuf = new byte[72];
        checkEq(16, LodBridgeCodec.encodeBlockEntityPoseHeader(bepBuf, 0, 0, 1), "i761: encode hdr");
        checkEq(56, LodBridgeCodec.encodeBlockEntityPoseEntry(
            bepBuf, 16, -1, -12, 64, 34, 0.5f, 16.0f, -16.0f, 0f, 0f, 0f, 1.0003f, 16.0f, -0.5f, 0.25f), "i761: encode entry");
        LodBridgeCodec.BlockEntityPoseEntry bepDec = LodBridgeCodec.decodeBlockEntityPoseEntry(bepBuf, 16);
        check(bepDec != null && bepDec.dim() == -1 && bepDec.x() == -12 && bepDec.y() == 64 && bepDec.z() == 34
            && bepDec.pivotY() == 16.0f && Math.abs(bepDec.rotW() - 1.0f) < 1.0e-6f && bepDec.offX() == 16.0f,
            "i761: decode normalized entry");
        checkEq(-1, LodBridgeCodec.encodeBlockEntityPoseEntry(
            bepBuf, 16, 0, 0, 0, 0, 16.01f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f), "i761: reject pivot > 16");
        checkEq(-1, LodBridgeCodec.encodeBlockEntityPoseEntry(
            bepBuf, 16, 0, 0, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, -16.01f, 0f), "i761: reject off < -16");
        checkEq(-1, LodBridgeCodec.encodeBlockEntityPoseEntry(
            bepBuf, 16, 0, 0, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f, 1.001f, 0f, 0f, 0f), "i761: reject non-unit quat");
        checkEq(-1, LodBridgeCodec.encodeBlockEntityPoseEntry(
            bepBuf, 16, 0, 0, 0, 0, 0f, 0f, 0f, 1.0e30f, 0f, 0f, 1f, 0f, 0f, 0f), "i761: reject huge quat");
        checkEq(-1, LodBridgeCodec.encodeBlockEntityPoseEntry(
            bepBuf, 16, 0, 0, 0, 0, Float.NaN, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f), "i761: reject NaN");
        // #640 MRHI_RES_TERRAIN_SUBDIV (33, 16 B) codec.
        checkEq(33, LodBridgeCodec.MRHI_RES_TERRAIN_SUBDIV, "i640: subop 33");
        checkEq(16, LodBridgeCodec.MRHI_RES_TERRAIN_SUBDIV_BYTES, "i640: bytes 16");
        checkEq(0x057E, LodBridgeCodec.TERRAIN_SUBDIV_VALID_MASK, "i640: valid mask 0x057E");
        byte[] tsBuf = new byte[16];
        checkEq(16, LodBridgeCodec.encodeTerrainSubdiv(tsBuf, 0, 0), "i640: encode 0");
        checkEq(0, LodBridgeCodec.decodeTerrainSubdivMask(tsBuf, 0, 16), "i640: decode 0");
        checkEq(16, LodBridgeCodec.encodeTerrainSubdiv(tsBuf, 0, LodBridgeCodec.TERRAIN_SUBDIV_VALID_MASK), "i640: encode foliage");
        checkEq(0x057E, LodBridgeCodec.decodeTerrainSubdivMask(tsBuf, 0, 16), "i640: decode foliage");
        java.nio.ByteBuffer tsBb = java.nio.ByteBuffer.wrap(tsBuf).order(java.nio.ByteOrder.BIG_ENDIAN);
        checkEq(0x057E, LodBridgeCodec.decodeTerrainSubdivMask(tsBb), "i640: decode ByteBuffer ignores caller order");
        checkEq(0, tsBb.position(), "i640: decode ByteBuffer preserves position");
        checkEq(-1, LodBridgeCodec.encodeTerrainSubdiv(tsBuf, 0, 1 << 0), "i640: reject MAT_RIGID");
        checkEq(-1, LodBridgeCodec.encodeTerrainSubdiv(tsBuf, 0, 1 << 7), "i640: reject MAT_LEAVES");
        checkEq(-1, LodBridgeCodec.encodeTerrainSubdiv(tsBuf, 0, 1 << 9), "i640: reject MAT_GROUND_COVER");
        checkEq(-1, LodBridgeCodec.encodeTerrainSubdiv(tsBuf, 1, 0), "i640: reject short dst");
        checkEq(-1, LodBridgeCodec.decodeTerrainSubdivMask(tsBuf, 0, 15), "i640: reject short len");
        tsBuf[8] = 1;
        checkEq(-1, LodBridgeCodec.decodeTerrainSubdivMask(tsBuf, 0, 16), "i640: reject nonzero reserved +8");
        checkEq(-1, LodBridgeCodec.decodeTerrainSubdivMask(java.nio.ByteBuffer.wrap(tsBuf)), "i640: reject nonzero reserved bb");
        tsBuf[8] = 0;
        tsBuf[4] = 1; // MAT_RIGID
        checkEq(-1, LodBridgeCodec.decodeTerrainSubdivMask(tsBuf, 0, 16), "i640: reject invalid mask bit on decode");
        tsBuf[4] = 2;
        tsBuf[0] = 32; // wrong subop
        checkEq(-1, LodBridgeCodec.decodeTerrainSubdivMask(tsBuf, 0, 16), "i640: reject wrong subop");
        checkEq(6, LodBridgeCodec.POSE_PART_ROOT, "i592: POSE_PART_ROOT == 6");
        checkEq(7, LodBridgeCodec.POSE_PART_COUNT, "i592: POSE_PART_COUNT == 7");
        checkEq(32, LodBridgeCodec.encodeEntityPoseEntry(epBuf, 16, 42, LodBridgeCodec.POSE_PART_ROOT, 0f, -99f, 0.25f, 0f, 9f, -0.5f), "i592: encode root entry");
        LodBridgeCodec.EntityPoseEntry epRoot = LodBridgeCodec.decodeEntityPoseEntry(epBuf, 16);
        check(epRoot != null && epRoot.part() == LodBridgeCodec.POSE_PART_ROOT
            && epRoot.rotY() == -LodBridgeCodec.POSE_ROT_MAX_RAD
            && epRoot.posY() == LodBridgeCodec.POSE_POS_MAX_BLOCKS, "i592: decode root clamped");
        checkEq(-1, LodBridgeCodec.encodeEntityPoseEntry(epBuf, 16, 42, 7, 0f, 0f, 0f, 0f, 0f, 0f), "i592: reject part 7");
        checkEq(-1, LodBridgeCodec.encodeEntityPoseEntry(epBuf, 16, 42, 0, Float.NaN, 0f, 0f, 0f, 0f, 0f), "i456: reject NaN");

        // 1. Validation & clamping.
        check(LodBridgeCodec.isValidFarPlane(0.0f) && LodBridgeCodec.isValidFarPlane(32768.0f), "i360: far bounds ok");
        check(!LodBridgeCodec.isValidFarPlane(-0.1f) && !LodBridgeCodec.isValidFarPlane(32768.1f), "i360: far oob");
        check(!LodBridgeCodec.isValidFarPlane(Float.NaN) && !LodBridgeCodec.isValidFarPlane(Float.POSITIVE_INFINITY), "i360: far non-finite");
        checkEq(0, LodBridgeCodec.clampCloudRange(0), "i360: cloud 0");
        checkEq(64, LodBridgeCodec.clampCloudRange(64), "i360: cloud 64");
        checkEq(128, LodBridgeCodec.clampCloudRange(129), "i360: cloud 129 -> 128");
        checkEq(128, LodBridgeCodec.clampCloudRange(-1), "i360: unsigned 0xFFFFFFFF -> 128");

        // 2. MGM1 op 2 (108 B) and op 3 (36 B) encoding + MRHI_RES_FOG_OVERRIDE decode.
        byte[] ab = new byte[LodBridgeCodec.MGM1_ATMOSPHERE_INFO_BYTES];
        checkEq(108, LodBridgeCodec.encodeAtmosphereInfo(
            ab, 0,
            0.75f, 0.84f, 1.0f, 1.0f,
            0.47f, 0.65f, 1.0f, 1.25f,
            0.95f, 0.45f, 0.2f, 0.5f,
            16f, 160f, 172f, 192f,
            192f, 2048f, 192.33f, 0.75f,
            768f, 8192f,
            0xCCFF_EEAA, 12, 48,
            LodBridgeCodec.FOG_TYPE_WATER,
            LodBridgeCodec.ATMO_FLAG_IMPROVED_FOG | LodBridgeCodec.ATMO_FLAG_OIT
        ), "i360: encodeAtmosphereInfo");
        checkEq(LodBridgeCodec.MGM1_MAGIC, LodBridgeCodec.getIntLE(ab, 0), "i360: atmo magic");
        checkEq(LodBridgeCodec.MGM1_OP_ATMOSPHERE_INFO, LodBridgeCodec.getIntLE(ab, 4), "i360: atmo op");
        check(Float.intBitsToFloat(LodBridgeCodec.getIntLE(ab, 8 + 80)) == 768f, "i360: vanilla far off 80");
        check(Float.intBitsToFloat(LodBridgeCodec.getIntLE(ab, 8 + 84)) == 8192f, "i360: active far off 84");
        checkEq(0xCCFF_EEAA, LodBridgeCodec.getIntLE(ab, 8 + 88), "i360: cloud argb off 88");
        checkEq(12, LodBridgeCodec.getShortLE(ab, 8 + 92), "i360: rd off 92");
        checkEq(48, LodBridgeCodec.getShortLE(ab, 8 + 94), "i360: cloud range off 94");
        checkEq(LodBridgeCodec.FOG_TYPE_WATER, ab[8 + 96] & 0xFF, "i360: fogType off 96");
        checkEq(3, ab[8 + 97] & 0xFF, "i360: flags off 97");
        checkEq(0, LodBridgeCodec.getShortLE(ab, 8 + 98), "i360: reserved off 98");

        byte[] eb = new byte[LodBridgeCodec.MGM1_RENDERED_SECTIONS_EPOCH_BYTES];
        checkEq(36, LodBridgeCodec.encodeRenderedSectionsEpoch(eb, 0, 77L, -1, 100, -200, -4, 24, 63), "i360: encode epoch");
        LodBridgeCodec.RenderedSectionsMeta em = LodBridgeCodec.decodeRenderedSectionsEpoch(eb, 0, 36);
        check(em != null && em.epoch() == 77L && em.dim() == -1 && em.centerCx() == 100 && em.centerCz() == -200
            && em.minSectionY() == -4 && em.sectionCount() == 24 && em.radius() == 63 && em.written() == 0,
            "i360: decode epoch");
        check(LodBridgeCodec.decodeRenderedSectionsEpoch(eb, 0, 35) == null, "i360: truncated epoch rejected");

        java.nio.ByteBuffer fb = java.nio.ByteBuffer.allocate(56).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        fb.putInt(0, LodBridgeCodec.MRHI_RES_FOG_OVERRIDE);
        fb.putInt(4, 0);
        fb.putInt(8, LodBridgeCodec.FOG_FLAG_RD_RANGE | LodBridgeCodec.FOG_FLAG_INCLUDE_FLUID);
        fb.putFloat(12, 100f);
        fb.putFloat(16, 2000f);
        fb.putFloat(52, 0.5f);
        LodBridgeCodec.FogOverrideSpec fov = LodBridgeCodec.decodeMrhiFogOverride(fb);
        check(fov != null && fov.fluidMask() == LodBridgeCodec.FOG_FLAG_RD_RANGE && fov.rdEnd() == 2000f,
            "i360: decodeMrhiFogOverride expands INCLUDE_FLUID when flags=0");
        fb.putFloat(12, 3000f); // start > end
        check(LodBridgeCodec.decodeMrhiFogOverride(fb) == null, "i360: inverted RD rejected");
        fb.putFloat(12, 100f);
        fb.putFloat(52, 1.5f); // color_blend > 1
        check(LodBridgeCodec.decodeMrhiFogOverride(fb) == null, "i360: color_blend > 1 rejected");

        // 3. 128x256 RGBA8_UNORM 64-bit texel encoding (every single bit 0..63 across all 8 bytes/2 rows + all 256 byte values).
        long[] masks = new long[LodBridgeCodec.MRS2_GRID_SIZE * LodBridgeCodec.MRS2_GRID_SIZE];
        long patA = 0x8040_2010_0804_0201L;
        long patB = 0xFEDC_BA98_7654_3210L;
        long patC = 0xFFFF_FFFF_FFFF_FFFFL;
        masks[0] = patA;
        masks[64 * 128 + 64] = patB;
        masks[127 * 128 + 127] = patC;
        for (int v = 0; v < 256; v++) {
            masks[10 * 128 + (v & 127)] |= ((long) v) << ((v >= 128) ? 32 : 0);
        }
        java.nio.ByteBuffer tex = java.nio.ByteBuffer.allocate(LodBridgeCodec.SEAM_TEX_BYTES);
        LodBridgeCodec.packSeamMaskRgba8(masks, tex);
        checkEq(LodBridgeCodec.SEAM_TEX_BYTES, tex.remaining(), "i360: packed tex 128 KiB");
        for (int bit = 0; bit < 64; bit++) {
            check(LodBridgeCodec.sampleSeamMaskRgba8(tex, 0, 0, bit) == (((patA >>> bit) & 1L) != 0L), "i360: patA bit " + bit);
            check(LodBridgeCodec.sampleSeamMaskRgba8(tex, 64, 64, bit) == (((patB >>> bit) & 1L) != 0L), "i360: patB bit " + bit);
            check(LodBridgeCodec.sampleSeamMaskRgba8(tex, 127, 127, bit), "i360: patC bit " + bit);
            check(!LodBridgeCodec.sampleSeamMaskRgba8(tex, 1, 0, bit), "i360: zero col bit " + bit);
        }
        for (int v = 0; v < 256; v++) {
            int gx = v & 127;
            int baseBit = v >= 128 ? 32 : 0;
            for (int b = 0; b < 8; b++) {
                check(LodBridgeCodec.sampleSeamMaskRgba8(tex, gx, 10, baseBit + b) == (((v >>> b) & 1) != 0),
                    "i360: UNORM exact byte " + v + " bit " + b);
            }
        }

        // 4. MRS2 RetainedRegion in-place seqlock reuse (zero extra allocs) + dedicated-server denial.
        byte[] snap = new byte[LodBridgeCodec.MRS2_TOTAL_BYTES];
        check(LodBridgeCodec.encodeMrs2Snapshot(snap, 0L, 1L, 0, 10, -20, -4, 24, 12, masks), "i360: encode MRS2");
        for (boolean dedicated : new boolean[] { false, true }) {
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                b, tmp.resolve(dedicated ? "i360-srv" : "i360-cli"), HostAbi.MC_26_4_1, true, false, dedicated
            );
            try {
                rt.init(1L);
                check(rt.renderedSectionsRegionForTest() == null, "i360: MRS2 lazy at init");
                if (dedicated) {
                    check(!rt.publishRenderedSectionsRegion(snap), "i360: dedicated server rejects MRS2");
                    check(rt.renderedSectionsRegionForTest() == null, "i360: dedicated server stays null");
                } else {
                    check(rt.publishRenderedSectionsRegion(snap), "i360: first MRS2 publish");
                    OffHeapRegion r1 = rt.renderedSectionsRegionForTest();
                    check(r1 != null && r1.address() != 0L, "i360: MRS2 allocated");
                    checkEq(2L, r1.loadLongAcquire(LodBridgeCodec.MRS2_OFF_SEQ), "i360: initial even seq=2");
                    checkEq(1L, r1.getLong(16L), "i360: epoch 1");
                    checkEq(patB, r1.getLong(64L + (64L * 128L + 64L) * 8L), "i360: center mask");
                    check(b.configs.get(HostCoreRuntime.CFG_RENDERED_SECTIONS_REGION) != null, "i360: cfg published");

                    // Second publish reuses the exact same OffHeapRegion and advances seqlock 2 -> 4!
                    masks[64 * 128 + 64] = 0x1122_3344_5566_7788L;
                    check(LodBridgeCodec.encodeMrs2Snapshot(snap, 2L, 2L, 0, 11, -20, -4, 24, 12, masks), "i360: encode MRS2 #2");
                    check(rt.publishRenderedSectionsRegion(snap), "i360: second MRS2 publish in-place");
                    OffHeapRegion r2 = rt.renderedSectionsRegionForTest();
                    check(r1 == r2 && r1.address() == r2.address(), "i360: MRS2 reused same region (no leak)");
                    checkEq(4L, r2.loadLongAcquire(LodBridgeCodec.MRS2_OFF_SEQ), "i360: seq=4");
                    checkEq(2L, r2.getLong(16L), "i360: epoch 2");
                    checkEq(11, r2.getInt(28L), "i360: centerCx 11");
                    checkEq(0x1122_3344_5566_7788L, r2.getLong(64L + (64L * 128L + 64L) * 8L), "i360: updated mask");

                    // Clear zeroes epoch/radius in-place and advances seqlock 4 -> 6.
                    rt.clearRenderedSectionsRegion();
                    checkEq(6L, r2.loadLongAcquire(LodBridgeCodec.MRS2_OFF_SEQ), "i360: seq=6 after clear");
                    checkEq(0L, r2.getLong(16L), "i360: epoch 0 after clear");
                    checkEq(LodBridgeCodec.MRS2_MAGIC, r2.getInt(0L), "i360: magic preserved after clear");
                }
            } finally {
                rt.shutdown();
            }
            if (!dedicated) {
                checkEq("", b.configs.get(HostCoreRuntime.CFG_RENDERED_SECTIONS_REGION), "i360: cfg cleared on shutdown");
            }
        }
    }
    private static void testIssue359LodBridgeCodecRingsAndProps(Path tmp) throws Exception {
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i359: ABI_SCHEMA_HASH preserved");
        checkEq(0x3144_4C4D, LodBridgeCodec.MLD1_MAGIC, "i359: MLD1 magic");
        checkEq(0x314D_474D, LodBridgeCodec.MGM1_MAGIC, "i359: MGM1 magic");
        checkEq(80, LodBridgeCodec.DESC_BYTES, "i359: desc 80 B");
        checkEq(96, LodBridgeCodec.UPSERT_HEADER_BYTES, "i359: upsert hdr 96 B");
        checkEq(84, LodBridgeCodec.MEM_INFO_WIRE_BYTES, "i359: mem info 84 B");
        checkEq(100, LodBridgeCodec.MGM1_MEM_INFO_BYTES, "i359: MGM1 mem info 100 B");

        // 1. MLD1 round-trips and validation.
        LodBridgeCodec.RegionDesc d = new LodBridgeCodec.RegionDesc(
            0xDEAD_BEEF_0000_0001L, -1,
            LodBridgeCodec.PASS_TRANSLUCENT, LodBridgeCodec.FMT_QUAD_V16, 7,
            LodBridgeCodec.FLAG_HIDDEN | LodBridgeCodec.FLAG_AUTO_SEAM_MASK | LodBridgeCodec.FLAG_DOUBLE_SIDED,
            29_999_990.5, -64.0, -29_999_980.25,
            2.0f, 0.5f, -1.0f, 0.0f, -2.0f, 256.0f, 384.0f, 256.0f, 64.0f, 4096.0f
        );
        byte[] verts = new byte[64];
        for (int i = 0; i < verts.length; i++) verts[i] = (byte) (i * 3 + 1);
        byte[] buf = new byte[256];
        int upLen = LodBridgeCodec.encodeUpsert(buf, 0, 5, d, verts, 0, verts.length);
        checkEq(160, upLen, "i359: upsert len");
        check(LodBridgeCodec.hasValidMld1Header(buf, 0, upLen), "i359: valid MLD1 header");
        checkEq(LodBridgeCodec.OP_UPSERT, LodBridgeCodec.getIntLE(buf, 4), "i359: op upsert");
        checkEq(5, LodBridgeCodec.getIntLE(buf, 8), "i359: mod slot");
        checkEq(64, LodBridgeCodec.getIntLE(buf, 12), "i359: vert bytes");
        check(d.equals(LodBridgeCodec.decodeDesc(buf, LodBridgeCodec.MLD1_HEADER_BYTES)), "i359: desc round-trip");
        check(LodBridgeCodec.isValidUpsert(d, 64), "i359: valid quad upsert");
        check(LodBridgeCodec.isValidUpsert(d, LodBridgeCodec.MAX_UPSERT_BYTES), "i359: max 16 MiB quad");
        check(!LodBridgeCodec.isValidUpsert(d, 0), "i359: empty rejected");
        check(!LodBridgeCodec.isValidUpsert(d, 48), "i359: 48 B rejected for quad");
        check(!LodBridgeCodec.isValidUpsert(d, LodBridgeCodec.MAX_UPSERT_BYTES + 64), "i359: >16 MiB rejected");

        LodBridgeCodec.RegionDesc dTri = new LodBridgeCodec.RegionDesc(
            0L, 0, 0, LodBridgeCodec.FMT_TRI_V16, 0, 0, 0, 0, 0, 1f, 1f, 0, 0, 0, 1, 1, 1, 0f, 0f);
        check(LodBridgeCodec.isValidUpsert(dTri, 48), "i359: id=0 tri 48 B valid");
        check(!LodBridgeCodec.isValidUpsert(dTri, 64), "i359: tri 64 B rejected");
        LodBridgeCodec.RegionDesc dBad = new LodBridgeCodec.RegionDesc(
            0L, 0, 0, 0, 0, 8, Double.NaN, 0, 0, 1f, 1f, 0, 0, 0, 1, 1, 1, 0f, 0f);
        check(!LodBridgeCodec.isValidUpsert(dBad, 64), "i359: bad flag/NaN rejected");
        checkEq(-1, LodBridgeCodec.encodeUpsert(new byte[159], 0, 0, d, verts, 0, 64), "i359: short dst");

        checkEq(24, LodBridgeCodec.encodeRemove(buf, 0, 3, 99L), "i359: remove len");
        checkEq(99L, LodBridgeCodec.getLongLE(buf, 16), "i359: remove id");
        checkEq(32, LodBridgeCodec.encodeSetVisible(buf, 0, 3, 99L, true, 0.25f), "i359: setVisible len");
        checkEq(1, LodBridgeCodec.getIntLE(buf, 12), "i359: setVisible flag");
        check(Float.intBitsToFloat(LodBridgeCodec.getIntLE(buf, 24)) == 0.25f, "i359: setVisible fade");
        checkEq(16, LodBridgeCodec.encodeClearMod(buf, 0, 7), "i359: clearMod len");
        checkEq(16, LodBridgeCodec.encodeClearAll(buf, 0), "i359: clearAll len");
        checkEq(LodBridgeCodec.ALL_SLOTS, LodBridgeCodec.getIntLE(buf, 8), "i359: clearAll sentinel");

        // 2. MGM1 MEM_INFO round-trip.
        byte[] mb = new byte[LodBridgeCodec.MGM1_MEM_INFO_BYTES];
        checkEq(100, LodBridgeCodec.encodeMemInfo(
            mb, 0, 4, 16L << 30, 3L << 30, 2L << 30, 1234L, 567L, 64L << 20, 8192L,
            16 << 20, 42, 30, 9_876_543_210L,
            LodBridgeCodec.GPU_MEM_FLAG_OS_BUDGET | LodBridgeCodec.GPU_MEM_FLAG_UNIFIED
        ), "i359: encodeMemInfo");
        LodBridgeCodec.MemInfo mi = LodBridgeCodec.decodeMemInfo(mb, 0, 100);
        check(mi != null && mi.worldEpoch() == 4 && mi.deviceBudgetBytes() == (16L << 30)
            && mi.lodTrisDrawn() == 9_876_543_210L && mi.flags() == 3 && mi.reserved() == 0,
            "i359: decodeMemInfo");
        check(LodBridgeCodec.decodeMemInfo(mb, 0, 99) == null, "i359: truncated MGM1 rejected");

        // 3. Budget calculation & property parsing.
        checkEq(512L << 20, LodBridgeCodec.computeLodBudgetBytes(0L, null), "i359: fallback 512 MiB");
        checkEq(1L << 30, LodBridgeCodec.computeLodBudgetBytes(2L << 30, null), "i359: half of 2 GiB");
        checkEq(2L << 30, LodBridgeCodec.computeLodBudgetBytes(16L << 30, null), "i359: capped at 2 GiB");
        checkEq(1024L << 20, LodBridgeCodec.computeLodBudgetBytes(16L << 30, "1024"), "i359: override 1024 MiB");
        checkEq(16L << 20, LodBridgeCodec.computeLodBudgetBytes(16L << 30, "4"), "i359: override clamped min 16 MiB");
        checkEq(2L << 30, LodBridgeCodec.computeLodBudgetBytes(16L << 30, "bad"), "i359: invalid override ignored");
        checkEq(16 << 20, LodBridgeCodec.parseUploadBudgetBytes(null), "i359: default upload 16 MiB");
        checkEq(32 << 20, LodBridgeCodec.parseUploadBudgetBytes("32"), "i359: upload 32 MiB");
        checkEq(16 << 20, LodBridgeCodec.parseUploadBudgetBytes("-5"), "i359: invalid upload ignored");

        // 4. HostCoreRuntime lazy rings, dedicated-server gating, and known host-only properties.
        for (boolean dedicated : new boolean[] { false, true }) {
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(
                b, tmp.resolve(dedicated ? "i359-srv" : "i359-cli"), HostAbi.MC_26_4_1, true, false, dedicated
            );
            try {
                rt.init(1L);
                checkEq(0L, rt.lodCmdRingAddress(), "i359: lodCmd lazy (unallocated at init)");
                checkEq(0L, rt.gpuMetaRingAddress(), "i359: gpuMeta lazy (unallocated at init)");
                checkEq(-1, rt.peekLodCommandLength(), "i359: peek empty when unallocated");
                checkEq(0L, rt.lodCmdRingUsedBytes(), "i359: used 0 when unallocated");
                check(!rt.isRenderCapActive(), "i359: render cap off initially");

                rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_RENDER);
                rt.syncHooksMask();
                if (dedicated) {
                    check(!rt.isRenderCapActive(), "i359: render cap false on dedicated server");
                    check(rt.lodCmdRing() == null, "i359: lodCmd null on dedicated server");
                    check(rt.gpuMetaRing() == null, "i359: gpuMeta null on dedicated server");
                    check(!rt.publishGpuMetaRecord(mb, 0, mb.length), "i359: publishGpuMeta blocked on server");
                } else {
                    check(rt.isRenderCapActive(), "i359: render cap active on client");
                    OffHeapRegion cmdReg = rt.lodCmdRing();
                    OffHeapRegion metaReg = rt.gpuMetaRing();
                    check(cmdReg != null && cmdReg.byteSize() == DualSpscRing.totalBytesForCapacity(32L << 20),
                        "i359: lodCmd 32 MiB");
                    check(metaReg != null && metaReg.byteSize() == DualSpscRing.totalBytesForCapacity(64L << 10),
                        "i359: gpuMeta 64 KiB");
                    check(b.configs.containsKey(HostCoreRuntime.CFG_LOD_CMD_RING), "i359: lodCmd published");
                    check(b.configs.containsKey(HostCoreRuntime.CFG_GPU_META_RING), "i359: gpuMeta published");

                    DualSpscRing cmdRing = DualSpscRing.attach(cmdReg);
                    byte[] clr = new byte[16];
                    LodBridgeCodec.encodeClearMod(clr, 0, 2);
                    check(cmdRing.tryPush(clr), "i359: push MLD1");
                    checkEq(16, rt.peekLodCommandLength(), "i359: peek 16 B");
                    checkEq(20L, rt.lodCmdRingUsedBytes(), "i359: used 20 B (4+16)");
                    byte[] out = new byte[64];
                    checkEq(16, rt.pollLodCommand(out), "i359: poll 16 B");
                    checkEq(LodBridgeCodec.OP_CLEAR_MOD, LodBridgeCodec.getIntLE(out, 4), "i359: polled op");
                    checkEq(-1, rt.peekLodCommandLength(), "i359: empty after poll");

                    check(rt.publishGpuMetaRecord(mb, 0, mb.length), "i359: publish MGM1");
                    DualSpscRing metaRing = DualSpscRing.attach(metaReg);
                    byte[] mp = new byte[128];
                    checkEq(100, metaRing.tryPop(mp), "i359: pop MGM1");
                    check(LodBridgeCodec.decodeMemInfo(mp, 0, 100) != null, "i359: popped MGM1 valid");

                    // Known host-only marrow.lod.* properties stay silent and are not forwarded; typo warns.
                    java.util.Properties props = new java.util.Properties();
                    props.setProperty(LodBridgeCodec.PROP_MAX_VRAM_MB, "1024");
                    props.setProperty(LodBridgeCodec.PROP_UPLOAD_BUDGET_MB, "8");
                    props.setProperty("marrow.lod.max_vram_bm", "512");
                    ByteArrayOutputStream pb = new ByteArrayOutputStream();
                    java.io.PrintStream prevErr = System.err;
                    System.setErr(new java.io.PrintStream(pb, true, StandardCharsets.UTF_8));
                    try {
                        rt.forwardSystemProperties(props);
                    } finally {
                        System.setErr(prevErr);
                    }
                    String pt = pb.toString(StandardCharsets.UTF_8);
                    check(!b.configs.containsKey("lod.max_vram_mb"), "i359: max_vram_mb not forwarded");
                    check(!b.configs.containsKey("lod.upload_budget_mb"), "i359: upload_budget_mb not forwarded");
                    check(!pt.contains("marrow.lod.max_vram_mb"), "i359: max_vram_mb no IGNORED_PROPERTY");
                    check(!pt.contains("marrow.lod.upload_budget_mb"), "i359: upload_budget_mb no IGNORED_PROPERTY");
                    check(pt.contains("marrow.lod.max_vram_bm"), "i359: typo warns");
                }
            } finally {
                rt.shutdown();
            }
        }
    }

    private static void awaitCondition(java.util.function.BooleanSupplier cond, long timeoutMs, String label)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("Timed out waiting for: " + label);
            }
            Thread.sleep(5L);
        }
    }

    private static int countMarrowUdpThreads() {
        int n = 0;
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t != null && t.isAlive() && t.getName().startsWith("marrow-udp-")) {
                n++;
            }
        }
        return n;
    }

    private static void testIssue452LossyNetUdpAndFallback(Path tmp) throws Exception {
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i452: ABI_SCHEMA_HASH preserved");
        checkEq(0x314E_4C4D, LossyNetTransport.MLN1_MAGIC, "i452: MLN1 magic");
        checkEq(0x3143_554D, LossyNetTransport.MUC1_MAGIC, "i452: MUC1 magic");
        checkEq(0x3144_554D, LossyNetTransport.MUD1_MAGIC, "i452: MUD1 magic");
        checkEq("marrow:udp", LossyNetTransport.CHANNEL, "i452: channel name");
        checkEq(1200, LossyNetTransport.MAX_PAYLOAD_BYTES, "i452: max payload 1200 B");
        checkEq(1249, LossyNetTransport.MAX_WIRE_BYTES, "i452: max wire 1249 B");
        checkEq(512L * 1024L, HostCoreRuntime.LOSSY_NET_RING_CAPACITY, "i452: 512 KiB ring cap");
        check(McntDefs.DEFAULT_CHANNELS.contains(LossyNetTransport.CHANNEL), "i452: marrow:udp in DEFAULT_CHANNELS");

        int baseThreads = countMarrowUdpThreads();

        // 1. HostCoreRuntime: off by default, lazy rings, known properties (no IGNORED_PROPERTY), anti-spoofing.
        MockBackend be = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(be, tmp.resolve("i452-rt"), HostAbi.MC_26_4_1, true, false, true);
        try {
            check(!rt.isLossyNetAllocated(), "i452: lossy rings are lazy");
            check(!LossyNetTransport.Policy.defaults().udpEnabled(), "i452: UDP off by default");
            checkEq(0, LossyNetTransport.Policy.defaults().port(), "i452: default port 0");

            java.util.Properties props = new java.util.Properties();
            props.setProperty("marrow.net.udp.port", "24454");
            props.setProperty("marrow.net.udp.bind", "127.0.0.1");
            props.setProperty("marrow.net.udp.host", "voice.example.com");
            props.setProperty("marrow.net.udp.player_pps", "120");
            props.setProperty("marrow.net.udp.player_kbps", "64");
            props.setProperty("marrow.net.udp.server_pps", "5000");
            props.setProperty("marrow.net.udp.server_kbps", "2048");
            props.setProperty("marrow.net.udp.prot_typo", "24454");
            rt.forwardSystemProperties(props);
            int ignored = 0;
            boolean sawTypo = false;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("IGNORED_PROPERTY".equals(e.code())) {
                    ignored++;
                    if (e.message().contains("prot_typo")) {
                        sawTypo = true;
                    }
                }
            }
            checkEq(1, ignored, "i452: only typo triggers IGNORED_PROPERTY");
            check(sawTypo, "i452: typo property flagged");
            LossyNetTransport.Policy pol = rt.lossyNetPolicy();
            check(pol.udpEnabled() && pol.port() == 24454, "i452: port parsed");
            checkEq("127.0.0.1", pol.bindHost(), "i452: bind parsed");
            checkEq("voice.example.com", pol.advertiseHost(), "i452: host parsed");
            checkEq(120, pol.playerPps(), "i452: player_pps parsed");
            checkEq(64L * 1024L, pol.playerBps(), "i452: player_kbps parsed");
            checkEq(5000, pol.serverPps(), "i452: server_pps parsed");
            checkEq(2048L * 1024L, pol.serverBps(), "i452: server_kbps parsed");

            // Invalid port fails closed (disabled); invalid host ignored.
            java.util.Properties badProps = new java.util.Properties();
            badProps.setProperty("marrow.net.udp.port", "99999");
            badProps.setProperty("marrow.net.udp.host", "bad host/evil");
            LossyNetTransport.Policy badPol = LossyNetTransport.Policy.fromProperties(badProps, null);
            check(!badPol.udpEnabled() && badPol.port() == 0, "i452: invalid port fails closed");
            checkEq("", badPol.advertiseHost(), "i452: invalid host rejected");

            // SSRF / unsafe advertise target guard.
            java.net.InetAddress pubIp = java.net.InetAddress.getByName("93.184.216.34");
            java.net.InetAddress loopIp = java.net.InetAddress.getByName("127.0.0.1");
            java.net.InetAddress lanIp = java.net.InetAddress.getByName("192.168.1.10");
            java.net.InetAddress linkIp = java.net.InetAddress.getByName("169.254.169.254");
            java.net.InetAddress mcastIp = java.net.InetAddress.getByName("224.0.0.1");
            java.net.InetAddress bcastIp = java.net.InetAddress.getByName("255.255.255.255");
            java.net.InetAddress anyIp = java.net.InetAddress.getByName("0.0.0.0");
            check(!LossyNetTransport.isAllowedTarget(anyIp, loopIp, false), "i452: wildcard rejected");
            check(!LossyNetTransport.isAllowedTarget(mcastIp, loopIp, false), "i452: multicast rejected");
            check(!LossyNetTransport.isAllowedTarget(bcastIp, loopIp, false), "i452: broadcast rejected");
            check(!LossyNetTransport.isAllowedTarget(loopIp, pubIp, true), "i452: public->loopback rejected");
            check(!LossyNetTransport.isAllowedTarget(linkIp, pubIp, true), "i452: public->link-local rejected");
            check(!LossyNetTransport.isAllowedTarget(lanIp, pubIp, true), "i452: public->LAN rejected");
            check(LossyNetTransport.isAllowedTarget(loopIp, loopIp, true), "i452: loopback->loopback allowed");
            check(LossyNetTransport.isAllowedTarget(pubIp, pubIp, true), "i452: public->public allowed");

            // Anti-spoofing on marrow:udp.
            check(!rt.registerNetChannel(LossyNetTransport.CHANNEL), "i452: cannot register marrow:udp");
            check(!rt.isNetChannelAllowed(LossyNetTransport.CHANNEL), "i452: marrow:udp not a raw mod channel");
            check(!rt.decodeAndEnqueueRemotePayload(false, 1L, LossyNetTransport.CHANNEL, new byte[] { 1 }),
                "i452: direct marrow:udp rejected");
            byte[] spoofRaw = HostCoreRuntime.encodeMarrowRawFrame(LossyNetTransport.CHANNEL_HASH, 1, new byte[] { 1, 2 });
            check(!rt.decodeAndEnqueueRemotePayload(false, 1L, HostCoreRuntime.CHANNEL_MARROW_RAW, spoofRaw),
                "i452: spoofed marrow:udp hash in marrow:raw rejected");

            // Lazy ring round-trip + clearLossyNetRings emits MLN1_RX_RESET.
            rt.ensureLossyNetRings();
            check(rt.isLossyNetAllocated(), "i452: rings allocated");
            byte[] scratch = new byte[LossyNetTransport.MAX_MLN1_RECORD_BYTES];
            checkEq(-1, rt.pollLossyNetTx(scratch), "i452: empty tx returns -1");
            long ep0 = rt.lossyNetResetEpoch();
            rt.clearLossyNetRings();
            checkEq(ep0 + 1L, rt.lossyNetResetEpoch(), "i452: reset epoch bumped");
            DualSpscRing rx = DualSpscRing.attach(rt.lossyNetRxRing());
            byte[] rst = rx.tryPop();
            check(rst != null && rst.length == 8 && rst[5] == LossyNetTransport.MLN1_RX_RESET,
                "i452: clear emits MLN1_RX_RESET");
        } finally {
            rt.shutdown();
        }

        // 2. 256-bit ReplayWindow edge cases (duplicate, out-of-order, word boundary, 256-bit eviction, big jump).
        {
            LossyNetTransport.ReplayWindow rw = new LossyNetTransport.ReplayWindow();
            check(!rw.canAccept(0L) && !rw.canAccept(-1L) && !rw.canAccept(LossyNetTransport.MAX_SEQ + 1L),
                "i452: replay rejects 0/neg/over-max");
            check(rw.accept(1L) && !rw.accept(1L), "i452: seq 1 accepted once");
            check(rw.accept(65L) && !rw.accept(1L) && rw.accept(2L) && !rw.accept(2L),
                "i452: cross-word 64-bit shift preserves seq 1 and accepts seq 2");
            check(rw.accept(129L) && !rw.accept(1L) && !rw.accept(65L), "i452: exact 64-bit shift");
            check(rw.accept(300L), "i452: advance to 300");
            check(!rw.canAccept(44L), "i452: diff 256 is too old");
            check(rw.accept(45L) && !rw.accept(45L), "i452: diff 255 accepted once");
            check(rw.accept(1000L) && !rw.canAccept(300L) && rw.accept(999L), "i452: big jump clears window");
        }

        // 3. Default-off server binds NO socket and spawns NO thread; TCP fallback works & drops oldest when full.
        final long voiceCh = Xxh64.hash("earshot:voice");
        final java.net.InetAddress loopback = java.net.InetAddress.getByName("127.0.0.1");
        try (LossyNetTransport offSrv = new LossyNetTransport(true, LossyNetTransport.Policy.defaults(), null);
             LossyNetTransport offCli = new LossyNetTransport(false, LossyNetTransport.Policy.defaults(), null)) {
            check(!offSrv.startServerFromPolicy(), "i452: startServerFromPolicy stays off when port=0");
            check(!offSrv.isSocketOpen() && !offSrv.isWorkerAlive(), "i452: no socket/thread when off");
            checkEq(baseThreads, countMarrowUdpThreads(), "i452: zero UDP threads when off");
            offSrv.onPeerReady(10, false);
            offCli.onPeerReady(0, false);
            checkEq(LossyNetTransport.TRANSPORT_TCP, offSrv.transportFor(10), "i452: server TCP fallback");
            checkEq(LossyNetTransport.TRANSPORT_TCP, offCli.transportFor(0), "i452: client TCP fallback");
            checkEq(LossyNetTransport.TRANSPORT_NONE, offSrv.transportFor(999), "i452: unknown peer NONE");

            // Oversized and reserved rejected.
            check(!offSrv.sendLossy(10, voiceCh, new byte[1201], 0, 1201), "i452: 1201 B rejected");
            check(!offSrv.sendLossy(10, LossyNetTransport.CHANNEL_HASH, new byte[1], 0, 1), "i452: reserved rejected");

            // Fill TCP fallback queue past 32 while unwritable -> oldest 8 dropped, newest 32 kept.
            for (int i = 0; i < LossyNetTransport.MAX_TCP_FALLBACK_QUEUE_PER_PEER + 8; i++) {
                check(offSrv.sendLossy(10, voiceCh, new byte[] { (byte) i }, 0, 1), "i452: enqueue fallback " + i);
            }
            checkEq(8L, offSrv.stats().droppedFallbackFull(), "i452: 8 oldest fallback frames dropped");
            checkEq(0, offSrv.drainTcpOutbound(pid -> false, (pid, f) -> true), "i452: unwritable holds queue");
            List<byte[]> delivered = new ArrayList<>();
            int drained = offSrv.drainTcpOutbound(pid -> true, (pid, f) -> {
                offCli.onInboundTcp(0, f, false, loopback);
                return true;
            });
            checkEq(LossyNetTransport.MAX_TCP_FALLBACK_QUEUE_PER_PEER, drained, "i452: drained 32 fallback frames");
            offCli.flushRx((rec, len, isData) -> {
                if (isData) {
                    delivered.add(Arrays.copyOfRange(rec, LossyNetTransport.MLN1_DATA_HDR_BYTES, len));
                }
                return true;
            });
            checkEq(32, delivered.size(), "i452: client received 32 fallback frames");
            checkEq(8, delivered.get(0)[0] & 0xFF, "i452: oldest surviving frame is #8");
            checkEq(39, delivered.get(31)[0] & 0xFF, "i452: newest surviving frame is #39");
        }

        // 4. Real loopback UDP (ephemeral port): auth, encrypt/decrypt, tamper, replay, wrong session,
        //    oversized, NAT rebind, keepalive timeout -> TCP fallback, rate limit, key wipe, clean shutdown.
        final java.util.concurrent.atomic.AtomicLong fakeNow = new java.util.concurrent.atomic.AtomicLong(1_000_000_000_000L);
        final LossyNetTransport.Timings timings = new LossyNetTransport.Timings(
            50_000_000L, 200_000_000L, 1_000_000_000L, 3_000_000_000L
        );
        final LossyNetTransport.Policy srvPol = new LossyNetTransport.Policy(
            0, "127.0.0.1", "", 200, 256L * 1024L, 2000, 2048L * 1024L
        );
        LossyNetTransport.WipeableKey srvKeyRef;
        LossyNetTransport.WipeableKey cliKeyRef;
        LossyNetTransport srv = new LossyNetTransport(true, srvPol, timings, fakeNow::get, null);
        LossyNetTransport cli = new LossyNetTransport(false, srvPol, timings, fakeNow::get, null);
        try {
            int udpPort = srv.startServer("127.0.0.1", 0);
            check(udpPort > 0 && srv.isSocketOpen() && srv.isWorkerAlive(), "i452: ephemeral UDP server started");

            // Memory-local peer (singleplayer/LAN host) never gets a UDP offer.
            srv.onPeerReady(1, true);
            checkEq(0, srv.drainTcpOutbound(pid -> true, (pid, f) -> true), "i452: memory peer gets no UDP offer");
            checkEq(LossyNetTransport.TRANSPORT_TCP, srv.transportFor(1), "i452: memory peer stays TCP");

            // Remote player 42 joins -> receives MUC1_OFFER with fresh session_id + 256-bit key.
            srv.onPeerReady(42, false);
            cli.onPeerReady(0, false);
            List<byte[]> offers = new ArrayList<>();
            checkEq(1, srv.drainTcpOutbound(pid -> true, (pid, f) -> {
                if (pid == 42) {
                    offers.add(f.clone());
                }
                return true;
            }), "i452: server emits MUC1_OFFER");
            byte[] offer = offers.get(0);
            checkEq(LossyNetTransport.MUC1_OFFER_FIXED_BYTES, offer.length, "i452: offer len 52 (no adv host)");
            long sessionId = Xxh64.le64(offer, 12);
            byte[] sessionKey = Arrays.copyOfRange(offer, 20, 52);
            check(sessionId != 0L, "i452: non-zero session_id");
            // Server must reject a spoofed C2S MUC1_OFFER.
            long badHdrBefore = srv.stats().droppedBadHeader();
            srv.onInboundTcp(42, offer, false, loopback);
            checkEq(badHdrBefore + 1L, srv.stats().droppedBadHeader(), "i452: C2S MUC1_OFFER dropped");

            // Deliver offer to client -> probe PING/PONG promotes both sides to TRANSPORT_UDP.
            cli.onInboundTcp(0, offer, false, loopback);
            awaitCondition(
                () -> srv.transportFor(42) == LossyNetTransport.TRANSPORT_UDP
                    && cli.transportFor(0) == LossyNetTransport.TRANSPORT_UDP,
                3000L,
                "i452: UDP ping/pong handshake"
            );
            srvKeyRef = srv.sessionKeyForTest(42);
            cliKeyRef = cli.sessionKeyForTest(0);
            check(srvKeyRef != null && !srvKeyRef.isDestroyed(), "i452: server key live");
            check(cliKeyRef != null && !cliKeyRef.isDestroyed(), "i452: client key live");

            // Bidirectional encrypted UDP payload (including max 1200 B and empty 0 B).
            byte[] maxVoice = new byte[LossyNetTransport.MAX_PAYLOAD_BYTES];
            for (int i = 0; i < maxVoice.length; i++) {
                maxVoice[i] = (byte) ((i * 31 + 7) & 0xFF);
            }
            check(cli.sendLossy(0, voiceCh, maxVoice, 0, maxVoice.length), "i452: C2S 1200 B send");
            check(cli.sendLossy(0, voiceCh, new byte[0], 0, 0), "i452: C2S 0 B send");
            byte[] s2cMsg = "hello-udp-voice".getBytes(StandardCharsets.UTF_8);
            check(srv.sendLossy(42, voiceCh, s2cMsg, 0, s2cMsg.length), "i452: S2C send");

            awaitCondition(() -> srv.stats().udpRecvData() >= 2L && cli.stats().udpRecvData() >= 1L,
                3000L, "i452: bidirectional UDP delivery");
            List<byte[]> srvRx = new ArrayList<>();
            List<Byte> srvTr = new ArrayList<>();
            srv.flushRx((rec, len, isData) -> {
                if (isData) {
                    checkEq(LossyNetTransport.TRANSPORT_UDP, rec[7], "i452: MLN1_RX_DATA flagged UDP");
                    checkEq(42, Xxh64.le32(rec, 8), "i452: authenticated sender 42");
                    srvRx.add(Arrays.copyOfRange(rec, LossyNetTransport.MLN1_DATA_HDR_BYTES, len));
                } else if (rec[5] == LossyNetTransport.MLN1_RX_TRANSPORT && Xxh64.le32(rec, 8) == 42) {
                    srvTr.add(Byte.valueOf(rec[12]));
                }
                return true;
            });
            check(srvTr.contains(Byte.valueOf(LossyNetTransport.TRANSPORT_UDP)), "i452: MLN1 UDP transport emitted");
            checkEq(2, srvRx.size(), "i452: server got 2 UDP frames");
            check(Arrays.equals(maxVoice, srvRx.get(0)), "i452: 1200 B payload decrypted intact");
            checkEq(0, srvRx.get(1).length, "i452: 0 B payload decrypted intact");

            List<byte[]> cliRx = new ArrayList<>();
            cli.flushRx((rec, len, isData) -> {
                if (isData) {
                    cliRx.add(Arrays.copyOfRange(rec, LossyNetTransport.MLN1_DATA_HDR_BYTES, len));
                }
                return true;
            });
            checkEq(1, cliRx.size(), "i452: client got 1 UDP frame");
            check(Arrays.equals(s2cMsg, cliRx.get(0)), "i452: S2C payload decrypted intact");

            // Confirm ciphertext on the wire does not contain plaintext.
            byte[] wireSample = LossyNetTransport.sealMud1ForTest(
                sessionKey, LossyNetTransport.DIR_C2S, sessionId, 500L,
                LossyNetTransport.PKT_DATA, voiceCh, "SECRET_VOICE_FRAME".getBytes(StandardCharsets.UTF_8));
            String wireLatin = new String(wireSample, StandardCharsets.ISO_8859_1);
            check(!wireLatin.contains("SECRET_VOICE_FRAME"), "i452: payload is encrypted on wire");

            // Adversarial raw UDP packets: wrong session, wrong dir, oversized, tampered body, tampered tag,
            // forged huge seq (must NOT advance replay window or rebind NAT!), replay, and NAT rebind.
            java.net.InetSocketAddress srvAddr = new java.net.InetSocketAddress(loopback, udpPort);
            java.net.InetSocketAddress origCliAddr = srv.sessionRemoteAddrForTest(42);
            try (java.net.DatagramSocket attacker = new java.net.DatagramSocket(0, loopback);
                 java.net.DatagramSocket rebound = new java.net.DatagramSocket(0, loopback)) {
                // Wrong session ID.
                byte[] wrongSid = LossyNetTransport.sealMud1ForTest(
                    sessionKey, LossyNetTransport.DIR_C2S, sessionId ^ 0x1234L, 501L,
                    LossyNetTransport.PKT_DATA, voiceCh, new byte[] { 1 });
                attacker.send(new java.net.DatagramPacket(wrongSid, wrongSid.length, srvAddr));

                // Wrong direction bit (S2C sent to server).
                byte[] wrongDir = LossyNetTransport.sealMud1ForTest(
                    sessionKey, LossyNetTransport.DIR_S2C, sessionId, 502L,
                    LossyNetTransport.PKT_DATA, voiceCh, new byte[] { 1 });
                attacker.send(new java.net.DatagramPacket(wrongDir, wrongDir.length, srvAddr));

                // Oversized (1250 B > 1249 B) and undersized (10 B < 49 B).
                byte[] huge = new byte[LossyNetTransport.MAX_WIRE_BYTES + 1];
                attacker.send(new java.net.DatagramPacket(huge, huge.length, srvAddr));
                byte[] tiny = new byte[10];
                attacker.send(new java.net.DatagramPacket(tiny, tiny.length, srvAddr));

                // Tampered ciphertext and tampered tag (with huge seq 999_999 to try poisoning replay window).
                byte[] tamperCt = wireSample.clone();
                tamperCt[LossyNetTransport.MUD1_HDR_BYTES + 2] ^= 0x01;
                attacker.send(new java.net.DatagramPacket(tamperCt, tamperCt.length, srvAddr));

                byte[] forgedHighSeq = LossyNetTransport.sealMud1ForTest(
                    sessionKey, LossyNetTransport.DIR_C2S, sessionId, 999_999L,
                    LossyNetTransport.PKT_DATA, voiceCh, new byte[] { 9 });
                forgedHighSeq[forgedHighSeq.length - 1] ^= (byte) 0x80;
                attacker.send(new java.net.DatagramPacket(forgedHighSeq, forgedHighSeq.length, srvAddr));

                awaitCondition(() -> {
                    LossyNetTransport.Stats st = srv.stats();
                    return st.droppedUnknownSession() >= 1L
                        && st.droppedBadHeader() >= badHdrBefore + 2L
                        && st.droppedBadSize() >= 2L
                        && st.droppedAuthFail() >= 2L;
                }, 3000L, "i452: adversarial packets dropped");
                checkEq(origCliAddr, srv.sessionRemoteAddrForTest(42),
                    "i452: unauthenticated packet did NOT rebind NAT");
                checkEq(2L, srv.stats().udpRecvData(), "i452: zero adversarial packets delivered");

                // Freshly authenticated packet (seq 500) from a new port succeeds (proving forged seq 999_999
                // did NOT poison the replay window) and rebinds NAT; replaying seq 500 is dropped!
                rebound.send(new java.net.DatagramPacket(wireSample, wireSample.length, srvAddr));
                awaitCondition(() -> srv.stats().udpRecvData() >= 3L, 3000L, "i452: NAT rebind packet accepted");
                checkEq(rebound.getLocalPort(), srv.sessionRemoteAddrForTest(42).getPort(),
                    "i452: NAT rebound to new authenticated port");
                checkEq(1L, srv.stats().natRebinds(), "i452: natRebinds == 1");

                // Replay seq 500 -> dropped.
                rebound.send(new java.net.DatagramPacket(wireSample, wireSample.length, srvAddr));
                awaitCondition(() -> srv.stats().droppedReplay() >= 1L, 3000L, "i452: replay dropped");

                // Older in-window authenticated packet (seq 499) from attacker port is delivered,
                // but does NOT revert NAT back to the older port.
                byte[] olderOk = LossyNetTransport.sealMud1ForTest(
                    sessionKey, LossyNetTransport.DIR_C2S, sessionId, 499L,
                    LossyNetTransport.PKT_DATA, voiceCh, new byte[] { 7 });
                attacker.send(new java.net.DatagramPacket(olderOk, olderOk.length, srvAddr));
                awaitCondition(() -> srv.stats().udpRecvData() >= 4L, 3000L, "i452: in-window OOO accepted");
                checkEq(rebound.getLocalPort(), srv.sessionRemoteAddrForTest(42).getPort(),
                    "i452: older in-window packet did not revert NAT");

                // Server S2C packet now routes to the rebound socket.
                rebound.setSoTimeout(2000);
                check(srv.sendLossy(42, voiceCh, new byte[] { 0x55 }, 0, 1), "i452: S2C after rebind");
                byte[] rbBuf = new byte[256];
                java.net.DatagramPacket rbPkt = new java.net.DatagramPacket(rbBuf, rbBuf.length);
                rebound.receive(rbPkt);
                check(rbPkt.getLength() >= LossyNetTransport.MIN_WIRE_BYTES, "i452: rebound socket received S2C");
            }

            // Keepalive timeout -> automatic fallback to TCP!
            // Advance fake clock by 4 s (> 3 s timeout).
            fakeNow.addAndGet(4_000_000_000L);
            srv.tick();
            checkEq(LossyNetTransport.TRANSPORT_TCP, srv.transportFor(42), "i452: server fell back to TCP on timeout");
            check(srv.sendLossy(42, voiceCh, "after-timeout".getBytes(StandardCharsets.UTF_8), 0, 13),
                "i452: sendLossy after timeout accepted via TCP fallback");
            List<byte[]> fbFrames = new ArrayList<>();
            checkEq(1, srv.drainTcpOutbound(pid -> true, (pid, f) -> {
                fbFrames.add(f);
                return true;
            }), "i452: timed-out frame drained on TCP fallback");
            checkEq(LossyNetTransport.MUC1_DATA, fbFrames.get(0)[5] & 0xFF, "i452: fallback is MUC1_DATA");

            // Disconnect wipes server session key immediately.
            srv.onPeerDisconnect(42);
            check(srvKeyRef.isZeroed(), "i452: server session key zeroed on disconnect");
            checkEq(0, srv.activeSessionCount(), "i452: zero active server sessions after disconnect");
            Arrays.fill(sessionKey, (byte) 0);
        } finally {
            cli.close();
            srv.close();
        }
        check(cliKeyRef.isZeroed(), "i452: client session key zeroed on close");
        check(!srv.isSocketOpen() && !srv.isWorkerAlive(), "i452: server socket/thread closed");
        check(!cli.isSocketOpen() && !cli.isWorkerAlive(), "i452: client socket/thread closed");

        // 5. Rate limiting (per-player inbound UDP and outbound sendLossy).
        final java.util.concurrent.atomic.AtomicLong rlNow = new java.util.concurrent.atomic.AtomicLong(5_000_000_000L);
        LossyNetTransport.Policy rlPol = new LossyNetTransport.Policy(0, "127.0.0.1", "", 4, 64L * 1024L, 100, 1024L * 1024L);
        try (LossyNetTransport rlSrv = new LossyNetTransport(true, rlPol, timings, rlNow::get, null)) {
            int port = rlSrv.startServer("127.0.0.1", 0);
            rlSrv.onPeerReady(7, false);
            List<byte[]> offers = new ArrayList<>();
            rlSrv.drainTcpOutbound(pid -> true, (pid, f) -> { offers.add(f); return true; });
            byte[] offer = offers.get(0);
            long sid = Xxh64.le64(offer, 12);
            byte[] key = Arrays.copyOfRange(offer, 20, 52);
            try (java.net.DatagramSocket sock = new java.net.DatagramSocket(0, loopback)) {
                java.net.InetSocketAddress dst = new java.net.InetSocketAddress(loopback, port);
                byte[] ping = LossyNetTransport.sealMud1ForTest(key, LossyNetTransport.DIR_C2S, sid, 1L,
                    LossyNetTransport.PKT_PING, 0xCAFEBABEL, null);
                sock.send(new java.net.DatagramPacket(ping, ping.length, dst));
                awaitCondition(() -> rlSrv.transportFor(7) == LossyNetTransport.TRANSPORT_UDP, 3000L, "i452: rl ping");
                // Send 10 authenticated data packets with frozen clock; only 4 may pass (player_pps = 4).
                for (int i = 0; i < 10; i++) {
                    byte[] pkt = LossyNetTransport.sealMud1ForTest(key, LossyNetTransport.DIR_C2S, sid, 2L + i,
                        LossyNetTransport.PKT_DATA, voiceCh, new byte[] { (byte) i });
                    sock.send(new java.net.DatagramPacket(pkt, pkt.length, dst));
                }
                awaitCondition(() -> rlSrv.stats().udpRecvData() + rlSrv.stats().droppedRateLimit() >= 10L,
                    3000L, "i452: rl burst processed");
                checkEq(4L, rlSrv.stats().udpRecvData(), "i452: rl allowed exactly 4 packets");
                checkEq(6L, rlSrv.stats().droppedRateLimit(), "i452: rl dropped 6 excess packets");

                // Outbound rate limit also caps at 4 packets with frozen clock.
                int accepted = 0;
                for (int i = 0; i < 8; i++) {
                    if (rlSrv.sendLossy(7, voiceCh, new byte[] { (byte) i }, 0, 1)) {
                        accepted++;
                    }
                }
                checkEq(4, accepted, "i452: outbound rl allowed exactly 4 packets");
            } finally {
                Arrays.fill(key, (byte) 0);
            }
        }

        // Zero leaked UDP worker threads after all transports close.
        awaitCondition(() -> countMarrowUdpThreads() == baseThreads, 2000L, "i452: zero leaked UDP threads");
    }

    private static void testIssue369BulkNetSchedulerAndPolicy(Path tmp) throws Exception {
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i369: ABI_SCHEMA_HASH preserved");
        checkEq(0x314C_424D, BulkNetScheduler.MBL1_MAGIC, "i369: MBL1 magic");
        checkEq(0x314E_424D, BulkNetScheduler.MBN1_MAGIC, "i369: MBN1 magic");
        checkEq("marrow:bulk", BulkNetScheduler.CHANNEL, "i369: channel name");
        checkEq("marrow.bulk_net_tx_ring", HostCoreRuntime.CFG_BULK_NET_TX_RING, "i369: tx cfg key");
        checkEq("marrow.bulk_net_rx_ring", HostCoreRuntime.CFG_BULK_NET_RX_RING, "i369: rx cfg key");
        checkEq(8L * 1024L * 1024L, HostCoreRuntime.BULK_NET_RING_CAPACITY, "i369: 8 MiB ring cap");
        check(McntDefs.DEFAULT_CHANNELS.contains(BulkNetScheduler.CHANNEL), "i369: marrow:bulk in DEFAULT_CHANNELS");

        // 1. HostCoreRuntime: lazy rings, known properties, anti-spoofing, and reset epoch.
        MockBackend be = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(be, tmp.resolve("i369-rt"), HostAbi.MC_26_4_1, true, false, true);
        try {
            check(!rt.isBulkNetAllocated(), "i369: bulk rings are lazy");
            checkEq(0L, rt.bulkNetTxRingAddress(), "i369: tx addr 0 before ensure");
            checkEq(0L, rt.bulkNetRxRingAddress(), "i369: rx addr 0 before ensure");

            java.util.Properties props = new java.util.Properties();
            props.setProperty("marrow.net.bulk.enabled", "true");
            props.setProperty("marrow.net.bulk.player_kbps", "1024");
            props.setProperty("marrow.net.bulk.server_kbps", "4096");
            props.setProperty("marrow.net.bulk.c2s_kbps", "128");
            props.setProperty("marrow.net.bulk.mod.horizon.enabled", "true");
            props.setProperty("marrow.net.bulk.mod.horizon.player_kbps", "512");
            props.setProperty("marrow.net.bulk.mod.blocked.enabled", "false");
            props.setProperty("marrow.share.enabled", "true");
            props.setProperty("marrow.share.max_radius_chunks", "64");
            props.setProperty("marrow.share.denied_dims", "minecraft:the_nether, 1, mymod:secret");
            props.setProperty("marrow.share.denied_rects", "minecraft:overworld:10,20,5,15; *:100,100,105,105");
            props.setProperty("marrow.net.bulk.enabeld_typo", "true");
            rt.forwardSystemProperties(props);
            int ignoredCount = 0;
            boolean sawTypo = false;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("IGNORED_PROPERTY".equals(e.code())) {
                    ignoredCount++;
                    if (e.message().contains("enabeld_typo")) {
                        sawTypo = true;
                    }
                }
            }
            checkEq(1, ignoredCount, "i369: only typo property triggers IGNORED_PROPERTY");
            check(sawTypo, "i369: typo property flagged");

            BulkNetScheduler.Policy pol = rt.bulkNetPolicy();
            check(pol.bulkEnabled && pol.shareEnabled, "i369: policy flags enabled");
            checkEq(1024L * 1024L, pol.playerBps, "i369: playerBps");
            checkEq(4096L * 1024L, pol.serverBps, "i369: serverBps");
            checkEq(128L * 1024L, pol.c2sBps, "i369: c2sBps");
            checkEq(64, pol.maxShareRadiusChunks, "i369: maxShareRadiusChunks");
            checkEq(512L * 1024L, pol.effectiveModPlayerBps(Xxh64.hash("horizon")), "i369: per-mod playerBps");
            check(!pol.isModEnabled(Xxh64.hash("blocked")), "i369: blocked mod disabled");
            check(pol.isShareAllowed(0, 0, 0, 0, 64, -64), "i369: share within radius");
            check(!pol.isShareAllowed(0, 0, 0, 0, 65, 0), "i369: share beyond radius");
            check(!pol.isShareAllowed(0, 0, 0, 0, 7, 17), "i369: share inside swapped denied rect");
            check(!pol.isShareAllowed(42, 100, 100, 42, 102, 105), "i369: share inside wildcard denied rect");
            check(!pol.isShareAllowed(-1, 0, 0, -1, 0, 0), "i369: nether denied by name");
            check(!pol.isShareAllowed(1, 0, 0, 1, 0, 0), "i369: end denied by id");
            check(!pol.isShareAllowed("mymod:secret".hashCode(), 0, 0, "mymod:secret".hashCode(), 0, 0), "i369: custom dim denied");
            check(!pol.isShareAllowed(0, 0, 0, 2, 0, 0), "i369: cross-dim denied");
            check(!pol.isShareAllowed(0, Integer.MIN_VALUE, 0, 0, Integer.MAX_VALUE, 0), "i369: i32 overflow safe");

            // Anti-spoofing.
            check(!rt.registerNetChannel(BulkNetScheduler.CHANNEL), "i369: cannot register marrow:bulk");
            check(!rt.isNetChannelAllowed(BulkNetScheduler.CHANNEL), "i369: marrow:bulk not a raw mod channel");
            check(!rt.decodeAndEnqueueRemotePayload(false, 1L, BulkNetScheduler.CHANNEL, new byte[] { 1 }), "i369: direct marrow:bulk rejected");
            byte[] spoofRaw = HostCoreRuntime.encodeMarrowRawFrame(BulkNetScheduler.CHANNEL_HASH, 1, new byte[] { 1, 2 });
            check(!rt.decodeAndEnqueueRemotePayload(false, 1L, HostCoreRuntime.CHANNEL_MARROW_RAW, spoofRaw), "i369: spoofed hash in marrow:raw rejected");

            // Lazy ring allocation, TX pollAlloc, RX push reserve, and clearBulkNetRings.
            rt.ensureBulkNetRings();
            check(rt.isBulkNetAllocated(), "i369: rings allocated after ensure");
            DualSpscRing tx = DualSpscRing.attach(rt.bulkNetTxRing());
            DualSpscRing rx = DualSpscRing.attach(rt.bulkNetRxRing());
            checkEq(HostCoreRuntime.BULK_NET_RING_CAPACITY, tx.capacity(), "i369: tx 8 MiB");
            checkEq(HostCoreRuntime.BULK_NET_RING_CAPACITY, rx.capacity(), "i369: rx 8 MiB");
            check(rt.pollBulkNetTx() == null, "i369: empty tx returns null");
            byte[] sample = BulkNetScheduler.encodeMbn1Reset(BulkNetScheduler.SIDE_SERVER);
            check(tx.tryPush(sample), "i369: push sample tx");
            byte[] popped = rt.pollBulkNetTx();
            check(Arrays.equals(sample, popped), "i369: pollBulkNetTx exact");
            // Two 4 MiB data records cannot both fit because of 64 KiB control reserve.
            byte[] fourMib = new byte[4 * 1024 * 1024];
            check(rt.tryPushBulkNetRx(fourMib, true), "i369: first 4 MiB rx fits");
            check(!rt.tryPushBulkNetRx(fourMib, true), "i369: second 4 MiB rx blocked by control reserve");
            check(rt.tryPushBulkNetRx(sample, false), "i369: control record still fits in reserve");
            long ep0 = rt.bulkNetResetEpoch();
            rt.clearBulkNetRings();
            check(rt.bulkNetResetEpoch() == ep0 + 1L, "i369: reset epoch incremented");
            byte[] rst = rx.tryPop();
            check(rst != null && rst.length == 8 && (rst[5] & 0xFF) == BulkNetScheduler.MBN1_RX_RESET
                && (rst[6] & 0xFF) == BulkNetScheduler.SIDE_BOTH, "i369: clear emits RX_RESET(SIDE_BOTH)");
        } finally {
            rt.shutdown();
        }

        // 2. S2C 4 MiB (128 x 32 KiB) & C2S 256 KiB (16 x 16 KiB) fragmentation + reassembly + 0-byte + vanilla untouched.
        long modA = Xxh64.hash("horizon");
        long modB = Xxh64.hash("atlas");
        BulkNetScheduler.Policy fastPol = new BulkNetScheduler.Policy(
            true, true, 16L * 1024L * 1024L, 64L * 1024L * 1024L, 256L * 1024L,
            BulkNetScheduler.S2C_MAX_MSG_BYTES, BulkNetScheduler.C2S_MAX_MSG_BYTES, 256,
            Map.of(), new int[0], List.of());
        BulkNetScheduler srv = new BulkNetScheduler(true, fastPol);
        BulkNetScheduler cli = new BulkNetScheduler(false, BulkNetScheduler.Policy.defaults());
        BulkNetScheduler.LinkState wide = new BulkNetScheduler.LinkState(true, true, 64L * 1024L * 1024L, false);

        // Vanilla peer (never sent MHS1/HELLO): zero frames sent, enqueue returns PEER_MISSING.
        srv.updatePlayerPos(99, 0, 0, 0);
        checkEq(BulkNetScheduler.STATUS_PEER_MISSING, srv.enqueueTx(1L, modA, 99, 1, 0, 0, new byte[10]), "i369: vanilla peer missing");
        List<byte[]> vanillaOut = new ArrayList<>();
        srv.drainTick(1_000_000_000L, 10.0, pid -> wide, (pid, f) -> { if (pid == 99) vanillaOut.add(f); return true; });
        checkEq(0, vanillaOut.size(), "i369: vanilla peer receives zero frames");

        // Handshake between srv (peer 1) and cli (peer 0).
        check(srv.subscribe(modA, 1, true), "i369: srv sub");
        check(cli.subscribe(modA, 1, true), "i369: cli sub");
        srv.onMarrowPeerReady(1, false);
        cli.onMarrowPeerReady(0, false);
        long t = 2_000_000_000L;
        final long tHs = t;
        srv.drainTick(tHs, 10.0, pid -> wide, (pid, f) -> {
            if (pid == 1) check(cli.onInboundFrame(0, f, tHs, false) == BulkNetScheduler.InboundResult.ACCEPTED, "i369: cli accepts srv ctrl");
            return true;
        });
        cli.drainTick(tHs, 0.0, pid -> wide, (pid, f) -> {
            check(srv.onInboundFrame(1, f, tHs, false) == BulkNetScheduler.InboundResult.ACCEPTED, "i369: srv accepts cli hello");
            return true;
        });
        check(srv.peerHasChannel(1, modA, 1) && cli.peerHasChannel(0, modA, 1), "i369: mutual subscription");
        check(!srv.peerHasChannel(1, modA, 2), "i369: unsubscribed channel false");

        // 4 MiB S2C + 0-byte S2C; > 4 MiB rejected.
        byte[] s2cBig = new byte[BulkNetScheduler.S2C_MAX_MSG_BYTES];
        for (int i = 0; i < s2cBig.length; i += 4093) s2cBig[i] = (byte) (i * 31 + 7);
        s2cBig[s2cBig.length - 1] = (byte) 0xAB;
        checkEq(BulkNetScheduler.STATUS_OVER_LIMIT, srv.enqueueTx(2L, modA, 1, 1, 0, 0, new byte[BulkNetScheduler.S2C_MAX_MSG_BYTES + 1]), "i369: >4 MiB rejected");
        checkEq(BulkNetScheduler.STATUS_OK, srv.enqueueTx(3L, modA, 1, 1, 0, 0, s2cBig), "i369: 4 MiB queued");
        checkEq(BulkNetScheduler.STATUS_OK, srv.enqueueTx(4L, modA, 1, 1, 10, 0, new byte[0]), "i369: 0-byte queued");
        int[] s2cDataFrames = new int[1];
        t += 1_000_000_000L;
        final long tS2c = t;
        long sentS2c = srv.drainTick(tS2c, 10.0, pid -> wide, (pid, f) -> {
            if ((f[5] & 0xFF) == BulkNetScheduler.MBL1_OP_DATA) {
                s2cDataFrames[0]++;
                int flen = BulkNetScheduler.le32(f, 36);
                check(flen <= BulkNetScheduler.S2C_FRAG_BYTES, "i369: S2C frag <= 32 KiB");
                check(cli.onInboundFrame(0, f, tS2c, false) == BulkNetScheduler.InboundResult.ACCEPTED, "i369: cli accepts S2C frag");
            }
            return true;
        });
        checkEq((long) s2cBig.length, sentS2c, "i369: all 4 MiB sent");
        checkEq(129, s2cDataFrames[0], "i369: 128 x 32 KiB + 1 empty frame");
        List<byte[]> cliRxData = new ArrayList<>();
        cli.flushRx(new BulkNetScheduler.RxSink() {
            @Override public boolean pushControl(byte[] r) { return true; }
            @Override public boolean pushData(byte[] r) { cliRxData.add(r); return true; }
        });
        checkEq(2, cliRxData.size(), "i369: cli reassembled 2 messages");
        check(Arrays.equals(s2cBig, Arrays.copyOfRange(cliRxData.get(0), 32, cliRxData.get(0).length)), "i369: 4 MiB byte-exact");
        checkEq(32, cliRxData.get(1).length, "i369: 0-byte message delivered");

        // 256 KiB C2S (16 x 16 KiB, every frame < 32,767 B).
        byte[] c2sBig = new byte[BulkNetScheduler.C2S_MAX_MSG_BYTES];
        Arrays.fill(c2sBig, (byte) 0x3C);
        checkEq(BulkNetScheduler.STATUS_OVER_LIMIT, cli.enqueueTx(5L, modA, 0, 1, 0, 0, new byte[BulkNetScheduler.C2S_MAX_MSG_BYTES + 1]), "i369: >256 KiB C2S rejected");
        checkEq(BulkNetScheduler.STATUS_OK, cli.enqueueTx(6L, modA, 0, 1, 0, 0, c2sBig), "i369: 256 KiB C2S queued");
        int[] c2sFrames = new int[1];
        t += 1_000_000_000L;
        final long tC2s = t;
        long sentC2s = cli.drainTick(tC2s, 0.0, pid -> wide, (pid, f) -> {
            if ((f[5] & 0xFF) == BulkNetScheduler.MBL1_OP_DATA) {
                c2sFrames[0]++;
                check(f.length < HostCoreRuntime.MAX_C2S_PAYLOAD_BYTES, "i369: C2S frame < 32,767 B");
                check(BulkNetScheduler.le32(f, 36) == BulkNetScheduler.C2S_FRAG_BYTES, "i369: C2S frag 16 KiB");
                check(srv.onInboundFrame(1, f, tC2s, false) == BulkNetScheduler.InboundResult.ACCEPTED, "i369: srv accepts C2S frag");
            }
            return true;
        });
        checkEq((long) c2sBig.length, sentC2s, "i369: 256 KiB C2S sent");
        checkEq(16, c2sFrames[0], "i369: 16 x 16 KiB C2S frames");
        // Next C2S byte in the same second is rejected by c2s_kbps=256 flood defense!
        byte[] extraC2s = BulkNetScheduler.encodeData(77L, modA, 1, 16, 0, new byte[16], 0, 16);
        check(srv.onInboundFrame(1, extraC2s, tC2s, false) == BulkNetScheduler.InboundResult.REJECTED_RATE_LIMIT, "i369: C2S rate limit enforced");

        // 3. Backpressure, memory-local bypass, token buckets, queue cap, MSPT guard.
        BulkNetScheduler.Policy pacePol = new BulkNetScheduler.Policy(
            true, true, 128L * 1024L, 128L * 1024L, 256L * 1024L,
            BulkNetScheduler.S2C_MAX_MSG_BYTES, BulkNetScheduler.C2S_MAX_MSG_BYTES, 256,
            Map.of(
                modB, new BulkNetScheduler.ModPolicy("atlas", modB, true, true, 32L * 1024L),
                Xxh64.hash("dead"), new BulkNetScheduler.ModPolicy("dead", Xxh64.hash("dead"), false, false, 0L)
            ),
            new int[0], List.of());
        BulkNetScheduler ps = new BulkNetScheduler(true, pacePol);
        byte[] helloAB = BulkNetScheduler.encodeHello(BulkNetScheduler.HELLO_FLAG_RESET,
            List.of(new BulkNetScheduler.SubKey(modA, 1), new BulkNetScheduler.SubKey(modB, 1),
                new BulkNetScheduler.SubKey(Xxh64.hash("dead"), 1)), 0, 3);
        check(ps.onInboundFrame(1, helloAB, 10_000_000_000L, false) == BulkNetScheduler.InboundResult.ACCEPTED, "i369: helloAB");
        checkEq(BulkNetScheduler.STATUS_POLICY_DENIED, ps.enqueueTx(1L, Xxh64.hash("dead"), 1, 1, 0, 0, new byte[8]), "i369: mod kill-switch");
        // 8192 KiB queue cap.
        checkEq(BulkNetScheduler.STATUS_OK, ps.enqueueTx(10L, modA, 1, 1, 0, 0, new byte[4 * 1024 * 1024]), "i369: q 4 MiB");
        checkEq(BulkNetScheduler.STATUS_OK, ps.enqueueTx(11L, modA, 1, 1, 0, 0, new byte[4 * 1024 * 1024]), "i369: q 8 MiB");
        checkEq(BulkNetScheduler.STATUS_OVER_LIMIT, ps.enqueueTx(12L, modA, 1, 1, 0, 0, new byte[1]), "i369: q > 8192 KiB rejected");
        check(ps.cancel(modA, 11L), "i369: cancel 11");

        // Unwritable and exact 16 KiB headroom send 0 bytes.
        checkEq(0L, ps.drainTick(10_000_000_000L, 10.0, pid -> new BulkNetScheduler.LinkState(true, false, 65536L, false), (p, f) -> true), "i369: unwritable 0");
        checkEq(0L, ps.drainTick(11_000_000_000L, 10.0, pid -> new BulkNetScheduler.LinkState(true, true, 16384L, false), (p, f) -> true), "i369: 16 KiB headroom 0");
        // MSPT > 55 pauses; 45 < MSPT <= 55 halves (bucket is full at 128 KiB -> 64 KiB).
        checkEq(0L, ps.drainTick(11_050_000_000L, 60.0, pid -> wide, (p, f) -> true), "i369: MSPT 60 paused");
        checkEq(64L * 1024L, ps.drainTick(11_050_000_000L, 50.0, pid -> wide, (p, f) -> true), "i369: MSPT 50 halved");
        // Remaining 64 KiB, constrained by 48 KiB headroom (48 - 16 = 32 KiB) when mock does not decrement mid-tick.
        long capped = ps.drainTick(11_050_000_000L, 45.0, pid -> new BulkNetScheduler.LinkState(true, true, 48L * 1024L, false), (p, f) -> true);
        checkEq(32L * 1024L, capped, "i369: headroom stops at 16 KiB reserve");
        // Cancel started stream emits MBL1_CANCEL even while MSPT is paused.
        check(ps.cancel(modA, 10L), "i369: cancel started 10");
        boolean[] sawCancel = new boolean[1];
        ps.drainTick(11_050_000_000L, 80.0, pid -> wide, (p, f) -> {
            if ((f[5] & 0xFF) == BulkNetScheduler.MBL1_OP_CANCEL && BulkNetScheduler.le64(f, 8) == 10L) sawCancel[0] = true;
            return true;
        });
        check(sawCancel[0], "i369: MBL1_CANCEL sent for started stream");

        // Per-mod rate limit (32 KiB/s) enforced below player 128 KiB/s.
        checkEq(BulkNetScheduler.STATUS_OK, ps.enqueueTx(20L, modB, 1, 1, 0, 0, new byte[128 * 1024]), "i369: modB queued");
        long modB0 = ps.drainTick(12_000_000_000L, 10.0, pid -> wide, (p, f) -> true);
        check(modB0 <= 32L * 1024L / 20L, "i369: modB initial 1-tick cap");
        long modB1 = ps.drainTick(13_000_000_000L, 10.0, pid -> wide, (p, f) -> true);
        checkEq(32L * 1024L, modB1, "i369: modB 32 KiB/s cap");

        // Memory-local bypasses 128 KiB/s bucket and watermark.
        check(ps.cancel(modB, 0L), "i369: cancel modB");
        checkEq(BulkNetScheduler.STATUS_OK, ps.enqueueTx(21L, modA, 1, 1, 0, 0, new byte[512 * 1024]), "i369: mem queued");
        long memSent = ps.drainTick(13_000_000_000L, 10.0, pid -> new BulkNetScheduler.LinkState(true, true, 0L, true), (p, f) -> true);
        checkEq(512L * 1024L, memSent, "i369: memory-local bypasses rate & watermark");

        // 4. Fair round-robin across players and mods + priority (0..255) within a mod + CANCEL_ON_DIM + disconnect.
        BulkNetScheduler rr = new BulkNetScheduler(true, fastPol);
        rr.onInboundFrame(1, helloAB, 1_000_000_000L, false);
        rr.onInboundFrame(2, helloAB, 1_000_000_000L, false);
        rr.drainTick(1_000_000_000L, 10.0, pid -> wide, (p, f) -> true);
        rr.enqueueTx(100L, modA, 1, 1, 200, 0, new byte[64 * 1024]);
        rr.enqueueTx(101L, modA, 1, 1, 0, 0, new byte[32 * 1024]); // higher priority
        rr.enqueueTx(102L, modB, 1, 1, 50, 0, new byte[64 * 1024]);
        rr.enqueueTx(200L, modA, 2, 1, 10, 0, new byte[64 * 1024]);
        List<String> order = new ArrayList<>();
        rr.drainTick(2_000_000_000L, 10.0, pid -> wide, (p, f) -> {
            if ((f[5] & 0xFF) == BulkNetScheduler.MBL1_OP_DATA) {
                order.add(p + ":" + BulkNetScheduler.le64(f, 8));
            }
            return true;
        });
        // First 4 frames: peer1 modA prio0 (101), peer2 modA (200), peer1 modB (102), peer2 modA (200), then peer1 modA prio200 (100).
        checkEq("1:101", order.get(0), "i369: rr[0] p1 modA high prio");
        checkEq("2:200", order.get(1), "i369: rr[1] p2 modA");
        checkEq("1:102", order.get(2), "i369: rr[2] p1 modB");
        checkEq("2:200", order.get(3), "i369: rr[3] p2 modA");
        checkEq("1:100", order.get(4), "i369: rr[4] p1 modA low prio");

        // CANCEL_ON_DIM + cross-mod cancel + disconnect + modReset + resetWorld.
        rr.updatePlayerPos(1, 0, 0, 0);
        rr.enqueueTx(300L, modA, 1, 1, 0, BulkNetScheduler.BULK_FLAG_CANCEL_ON_DIM, new byte[100]);
        rr.enqueueTx(301L, modA, 1, 1, 0, 0, new byte[100]);
        check(!rr.cancel(modB, 300L), "i369: cross-mod cancel blocked");
        rr.updatePlayerPos(1, -1, 0, 0);
        checkEq(100L, rr.peerQueuedTxBytes(1), "i369: CANCEL_ON_DIM dropped only flagged stream");
        rr.onPeerDisconnect(1);
        checkEq(0L, rr.peerQueuedTxBytes(1), "i369: disconnect clears peer");
        check(rr.subscribe(modA, 9, true), "i369: rr sub");
        rr.resetWorld();
        checkEq(1, rr.localSubscriptionCount(), "i369: resetWorld keeps local subs");
        List<Integer> rxOps = new ArrayList<>();
        rr.flushRx(new BulkNetScheduler.RxSink() {
            @Override public boolean pushControl(byte[] r) { rxOps.add(r[5] & 0xFF); return true; }
            @Override public boolean pushData(byte[] r) { return true; }
        });
        checkEq(BulkNetScheduler.MBN1_RX_RESET, rxOps.get(0).intValue(), "i369: RX_RESET flushed before RX_POLICY");
        checkEq(BulkNetScheduler.MBN1_RX_POLICY, rxOps.get(1).intValue(), "i369: RX_POLICY follows RX_RESET");
        rr.onModReset(modA);
        checkEq(0, rr.localSubscriptionCount(), "i369: onModReset drops mod subs");

        // 5. C2S flood defense: max streams (8), max reassembly (512 KiB), 30s expiry, malformed/dup/oob/mismatch, HELLO bounds.
        BulkNetScheduler.Policy floodPol = new BulkNetScheduler.Policy(
            true, true, 1024L * 1024L, 4096L * 1024L, 16L * 1024L * 1024L,
            BulkNetScheduler.S2C_MAX_MSG_BYTES, BulkNetScheduler.C2S_MAX_MSG_BYTES, 256,
            Map.of(), new int[0], List.of());
        BulkNetScheduler fs = new BulkNetScheduler(true, floodPol);
        fs.subscribe(modA, 1, true);
        long ft = 100_000_000_000L;
        check(fs.onInboundFrame(5, new byte[] { 1, 2, 3 }, ft, false) == BulkNetScheduler.InboundResult.REJECTED_MALFORMED, "i369: short frame");
        check(fs.onInboundFrame(5, BulkNetScheduler.encodePolicy(floodPol), ft, false) == BulkNetScheduler.InboundResult.REJECTED_POLICY, "i369: C2S POLICY rejected");
        check(fs.onInboundFrame(0, helloAB, ft, false) == BulkNetScheduler.InboundResult.REJECTED_UNKNOWN_PEER, "i369: peer 0 rejected on server");
        // 8 concurrent streams OK, 9th rejected.
        for (int i = 1; i <= 8; i++) {
            byte[] f = BulkNetScheduler.encodeData(i, modA, 1, 4096, 0, new byte[1024], 0, 1024);
            check(fs.onInboundFrame(5, f, ft, false) == BulkNetScheduler.InboundResult.ACCEPTED, "i369: stream " + i);
        }
        check(fs.onInboundFrame(5, BulkNetScheduler.encodeData(9, modA, 1, 4096, 0, new byte[1024], 0, 1024), ft, false)
            == BulkNetScheduler.InboundResult.REJECTED_LIMIT, "i369: 9th C2S stream rejected");
        // Duplicate, out-of-bounds, mismatched total_len, and gap.
        check(fs.onInboundFrame(5, BulkNetScheduler.encodeData(1, modA, 1, 4096, 0, new byte[1024], 0, 1024), ft, false)
            == BulkNetScheduler.InboundResult.REJECTED_DUPLICATE, "i369: duplicate frag rejected");
        check(fs.onInboundFrame(5, BulkNetScheduler.encodeData(1, modA, 1, 4096, 4000, new byte[200], 0, 200), ft, false)
            == BulkNetScheduler.InboundResult.REJECTED_SEQUENCE, "i369: oob frag rejected");
        check(fs.onInboundFrame(5, BulkNetScheduler.encodeData(1, modA, 1, 8192, 1024, new byte[1024], 0, 1024), ft, false)
            == BulkNetScheduler.InboundResult.REJECTED_SEQUENCE, "i369: mismatched total_len rejected");
        check(fs.onInboundFrame(5, BulkNetScheduler.encodeData(2, modA, 1, 4096, 2048, new byte[1024], 0, 1024), ft, false)
            == BulkNetScheduler.InboundResult.REJECTED_SEQUENCE, "i369: gap frag rejected");
        // MBL1_CANCEL frees stream 3.
        check(fs.onInboundFrame(5, BulkNetScheduler.encodeCancel(3, false), ft, false) == BulkNetScheduler.InboundResult.ACCEPTED, "i369: cancel rx");
        checkEq(5, fs.peerInFlightRxCount(5), "i369: 5 streams remain");
        // 30 s stale-stream expiry frees remaining 5.
        ft += BulkNetScheduler.STALE_STREAM_TIMEOUT_NANOS;
        fs.drainTick(ft, 10.0, pid -> wide, (p, f) -> true);
        checkEq(0, fs.peerInFlightRxCount(5), "i369: stale streams expired");
        checkEq(0L, fs.peerInFlightRxBytes(5), "i369: stale reassembly bytes freed");
        // Reassembly cap: 2 x 200 KiB = 400 KiB OK, 3rd 200 KiB (600 KiB > 512 KiB) rejected.
        check(fs.onInboundFrame(5, BulkNetScheduler.encodeData(50, modA, 1, 200 * 1024, 0, new byte[1024], 0, 1024), ft, false) == BulkNetScheduler.InboundResult.ACCEPTED, "i369: r1");
        check(fs.onInboundFrame(5, BulkNetScheduler.encodeData(51, modA, 1, 200 * 1024, 0, new byte[1024], 0, 1024), ft, false) == BulkNetScheduler.InboundResult.ACCEPTED, "i369: r2");
        check(fs.onInboundFrame(5, BulkNetScheduler.encodeData(52, modA, 1, 200 * 1024, 0, new byte[1024], 0, 1024), ft, false) == BulkNetScheduler.InboundResult.REJECTED_LIMIT, "i369: >512 KiB reassembly rejected");
        // HELLO > 256/mod rejected atomically; > 4096/peer rejected.
        List<BulkNetScheduler.SubKey> tooManyMod = new ArrayList<>();
        for (int i = 0; i < 257; i++) tooManyMod.add(new BulkNetScheduler.SubKey(modA, i));
        check(fs.onInboundFrame(6, BulkNetScheduler.encodeHello(BulkNetScheduler.HELLO_FLAG_RESET, tooManyMod, 0, 257), ft, false)
            == BulkNetScheduler.InboundResult.REJECTED_LIMIT, "i369: HELLO >256/mod rejected");
        check(!fs.peerHasChannel(6, modA, 0), "i369: rejected HELLO did not mutate state");
        for (int batch = 0; batch < 4; batch++) {
            List<BulkNetScheduler.SubKey> chunk = new ArrayList<>();
            for (int m = 0; m < 4; m++) {
                long mh = 1000L + batch * 4 + m;
                for (int c = 0; c < 256; c++) chunk.add(new BulkNetScheduler.SubKey(mh, c));
            }
            int fl = batch == 0 ? BulkNetScheduler.HELLO_FLAG_RESET : 0;
            check(fs.onInboundFrame(6, BulkNetScheduler.encodeHello(fl, chunk, 0, 1024), ft, false)
                == BulkNetScheduler.InboundResult.ACCEPTED, "i369: HELLO batch " + batch);
        }
        check(fs.onInboundFrame(6, BulkNetScheduler.encodeHello(0, List.of(new BulkNetScheduler.SubKey(9999L, 0)), 0, 1), ft, false)
            == BulkNetScheduler.InboundResult.REJECTED_LIMIT, "i369: HELLO >4096/peer rejected");
    }

    private static void testIssue363And364WorldQueryCodecMcaAndQueue(Path tmp) throws Exception {
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i363: ABI_SCHEMA_HASH preserved");
        checkEq(0x3151_574D, WorldQueryCodec.MWQ1_MAGIC, "i363: MWQ1 magic");
        checkEq(0x3153_544D, WorldQueryCodec.MTS1_MAGIC, "i364: MTS1 magic");
        checkEq(32, WorldQueryCodec.MTS1_HEADER_BYTES, "i364: MTS1 header bytes");
        checkEq(16, WorldQueryCodec.MTS1_RECORD_BYTES, "i364: MTS1 record bytes");
        checkEq(1024, WorldQueryCodec.MTS1_MAX_SAMPLES, "i364: MTS1 max samples");
        checkEq("marrow.world_query_req_ring", HostCoreRuntime.CFG_WORLD_QUERY_REQ_RING, "i363: req cfg key");
        checkEq("marrow.world_query_resp_ring", HostCoreRuntime.CFG_WORLD_QUERY_RESP_RING, "i363: resp cfg key");
        checkEq(1L * 1024L * 1024L, HostCoreRuntime.WORLD_QUERY_REQ_RING_CAPACITY, "i363: 1 MiB req ring");
        checkEq(16L * 1024L * 1024L, HostCoreRuntime.WORLD_QUERY_RESP_RING_CAPACITY, "i363: 16 MiB resp ring");

        // 1. Default concurrency clamp(cpus/4, 1, 2) and policy parsing.
        checkEq(1, WorldQueryCodec.defaultMaxConcurrent(1), "i364: 1 cpu -> 1");
        checkEq(1, WorldQueryCodec.defaultMaxConcurrent(4), "i364: 4 cpu -> 1");
        checkEq(1, WorldQueryCodec.defaultMaxConcurrent(7), "i364: 7 cpu -> 1");
        checkEq(2, WorldQueryCodec.defaultMaxConcurrent(8), "i364: 8 cpu -> 2");
        checkEq(2, WorldQueryCodec.defaultMaxConcurrent(64), "i364: 64 cpu -> 2");

        // 2. HostCoreRuntime lazy rings, known marrow.worldgen_preview.* properties, reserve, and reset.
        MockBackend be = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(be, tmp.resolve("i363-rt"), HostAbi.MC_26_4_1, true, false, true);
        try {
            check(!rt.isWorldQueryAllocated(), "i363: MWQ1 rings are lazy");
            checkEq(0L, rt.worldQueryReqRingAddress(), "i363: req addr 0 before ensure");
            checkEq(0L, rt.worldQueryRespRingAddress(), "i363: resp addr 0 before ensure");

            java.util.Properties props = new java.util.Properties();
            props.setProperty("marrow.worldgen_preview.max_concurrent", "2");
            props.setProperty("marrow.worldgen_preview.max_mspt", "35.0");
            props.setProperty("marrow.worldgen_preview.enabled", "true");
            props.setProperty("marrow.worldgen_preview.bogus_typo", "1");
            rt.forwardSystemProperties(props);
            int ignored = 0;
            boolean sawTypo = false;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("IGNORED_PROPERTY".equals(e.code())) {
                    ignored++;
                    if (e.message().contains("bogus_typo")) {
                        sawTypo = true;
                    }
                }
            }
            checkEq(1, ignored, "i364: only typo property triggers IGNORED_PROPERTY");
            check(sawTypo, "i364: typo property flagged");
            WorldQueryCodec.Policy pol = rt.worldQueryPolicy();
            checkEq(2, pol.maxConcurrent(), "i364: max_concurrent=2");
            check(pol.maxMspt() == 35.0 && pol.enabled(), "i364: max_mspt=35 enabled=true");
            check(!WorldQueryCodec.shouldPauseTerrain(35.0, pol), "i364: 35.0 ms not paused");
            check(WorldQueryCodec.shouldPauseTerrain(35.01, pol), "i364: >35 ms paused");
            check(WorldQueryCodec.shouldPauseTerrain(Double.NaN, pol), "i364: NaN paused");

            rt.ensureWorldQueryRings();
            check(rt.isWorldQueryAllocated(), "i363: MWQ1 rings allocated after ensure");
            DualSpscRing reqRing = DualSpscRing.attach(rt.worldQueryReqRing());
            DualSpscRing respRing = DualSpscRing.attach(rt.worldQueryRespRing());
            checkEq(HostCoreRuntime.WORLD_QUERY_REQ_RING_CAPACITY, reqRing.capacity(), "i363: req 1 MiB");
            checkEq(HostCoreRuntime.WORLD_QUERY_RESP_RING_CAPACITY, respRing.capacity(), "i363: resp 16 MiB");
            check(rt.pollWorldQueryReq() == null, "i363: empty req returns null");

            byte[] scReq = WorldQueryCodec.encodeReqSavedChunk(
                42L, 3, -1, -7, 9, 10, WorldQueryCodec.SAVED_FLAG_ALLOW_UPGRADE | WorldQueryCodec.SAVED_FLAG_NO_LIGHT, 15
            );
            check(reqRing.tryPush(scReq), "i363: push saved chunk req");
            WorldQueryCodec.Request dec = WorldQueryCodec.decodeRequest(rt.pollWorldQueryReq());
            check(dec != null && dec.op() == WorldQueryCodec.REQ_SAVED_CHUNK && dec.id() == 42L
                && dec.modSlot() == 3 && dec.dim() == -1 && dec.x() == -7 && dec.z() == 9
                && dec.param0() == 10 && dec.flags() == 3 && dec.priority() == 15,
                "i363: decoded saved chunk req matches");

            // Non-zero padding or unknown flag rejected.
            byte[] badSc = scReq.clone();
            badSc[33] = 1;
            check(WorldQueryCodec.decodeRequest(badSc) == null, "i363: non-zero pad rejected");
            check(WorldQueryCodec.decodeRequest(
                WorldQueryCodec.encodeReqSavedChunk(1L, 0, 0, 0, 0, 0, 8, 0)) == null,
                "i363: unknown saved chunk flag rejected");

            // Two 8 MiB payload records cannot both fit because of 64 KiB control reserve.
            byte[] eightMib = new byte[8 * 1024 * 1024];
            check(rt.tryPushWorldQueryResp(eightMib, true), "i363: first 8 MiB resp fits");
            check(!rt.tryPushWorldQueryResp(eightMib, true), "i363: second 8 MiB blocked by reserve");
            byte[] smallDone = WorldQueryCodec.encodeRespDone(
                42L, WorldQueryCodec.KIND_SAVED_CHUNK, WorldQueryCodec.STATUS_MISSING,
                0, 0, 0, 0, -1, (short) 0, (short) 0, 0x1234L, null
            );
            check(rt.tryPushWorldQueryResp(smallDone, false), "i363: status record fits in reserve");
            WorldQueryCodec.ResponseHeader sh = WorldQueryCodec.decodeResponseHeader(smallDone);
            check(sh != null && sh.seed() == 0L, "i363: seed stripped for non-terrain response");

            byte[] tsDone = WorldQueryCodec.encodeRespDone(
                43L, WorldQueryCodec.KIND_TERRAIN_SAMPLE, WorldQueryCodec.STATUS_OK,
                0, WorldQueryCodec.MTS1_ACCURACY_BASE_NOISE, 0, WorldQueryCodec.MTS1_FLAG_PREVIEW_ONLY,
                0, (short) 63, (short) -64, 0xCAFE_BABE_1234_5678L, new byte[] { 1, 2, 3 }
            );
            WorldQueryCodec.ResponseHeader th = WorldQueryCodec.decodeResponseHeader(tsDone);
            check(th != null && th.seed() == 0xCAFE_BABE_1234_5678L && th.seaLevel() == 63
                && th.minY() == -64 && th.payloadLen() == 3,
                "i364: terrain response header preserves server-only metadata");

            long epBefore = rt.worldQueryResetEpoch();
            rt.clearWorldQueryRings();
            checkEq(epBefore + 1L, rt.worldQueryResetEpoch(), "i363: reset epoch incremented");
            byte[] rstBuf = new byte[16];
            int rstLen = respRing.tryPop(rstBuf);
            checkEq(WorldQueryCodec.CTRL_HDR_BYTES, rstLen, "i363: RESP_RESET emitted");
            WorldQueryCodec.ResponseHeader rh = WorldQueryCodec.decodeResponseHeader(Arrays.copyOf(rstBuf, rstLen));
            check(rh != null && rh.op() == WorldQueryCodec.RESP_RESET, "i363: RESP_RESET decoded");
        } finally {
            rt.shutdown();
        }

        // 3. MTS1 codec and TerrainSampleReq validation.
        check(WorldQueryCodec.isValidTerrainSampleReq(0, 0, 0, 16, 32, 32, 0), "i364: 32x32 step 16 valid");
        check(!WorldQueryCodec.isValidTerrainSampleReq(0, 0, 0, 16, 33, 32, 0), "i364: >1024 rejected");
        check(!WorldQueryCodec.isValidTerrainSampleReq(0, 0, 0, 3, 4, 4, 0), "i364: step 3 rejected");
        check(!WorldQueryCodec.isValidTerrainSampleReq(Integer.MAX_VALUE, 0, 0, 1, 2, 1, 0), "i364: x overflow rejected");
        check(WorldQueryCodec.isValidTerrainSampleReq(-5, 7, 1, 1, 16, 16, 0), "i364: detail=1 16x16 valid");
        check(!WorldQueryCodec.isValidTerrainSampleReq(0, 0, 1, 2, 16, 16, 0), "i364: detail=1 step 2 rejected");
        check(!WorldQueryCodec.isValidTerrainSampleReq(0, 0, 2, 1, 16, 16, 0), "i364: detail=2 rejected");
        check(WorldQueryCodec.isValidTerrainSampleReq(0, 0, 0, 4, 8, 8, WorldQueryCodec.TERRAIN_FLAG_SKIP_VANILLA),
            "i365: SKIP_VANILLA flag accepted for detail=0");
        check(WorldQueryCodec.isValidTerrainSampleReq(-5, 7, 1, 1, 16, 16, WorldQueryCodec.TERRAIN_FLAG_SKIP_VANILLA),
            "i365: SKIP_VANILLA flag accepted for detail=1");
        check(!WorldQueryCodec.isValidTerrainSampleReq(0, 0, 0, 4, 8, 8, 1),
            "i365: unknown terrain flag bit 1 rejected");
        check(!WorldQueryCodec.isValidTerrainSampleReq(0, 0, 0, 4, 8, 8, WorldQueryCodec.TERRAIN_FLAG_SKIP_VANILLA | 2),
            "i365: SKIP_VANILLA + unknown flag rejected");
        byte[] skipReq = WorldQueryCodec.encodeReqTerrainSample(
            99L, 3, -1, -16, 32, WorldQueryCodec.DETAIL_FAST_GRID, 4, 2, 2,
            WorldQueryCodec.TERRAIN_FLAG_SKIP_VANILLA, 7
        );
        WorldQueryCodec.Request decSkip = WorldQueryCodec.decodeRequest(skipReq);
        check(decSkip != null && decSkip.flags() == WorldQueryCodec.TERRAIN_FLAG_SKIP_VANILLA
            && decSkip.dim() == -1 && decSkip.x() == -16 && decSkip.z() == 32,
            "i365: SKIP_VANILLA MWQ1_REQ_TERRAIN_SAMPLE round-trips");
        byte[] skipDone = WorldQueryCodec.encodeRespDone(
            99L, WorldQueryCodec.KIND_TERRAIN_SAMPLE, WorldQueryCodec.STATUS_OK,
            0, WorldQueryCodec.MTS1_ACCURACY_BASE_NOISE, 0, WorldQueryCodec.MTS1_FLAG_PREVIEW_ONLY,
            -1, (short) 32, (short) 0, 0x0102_0304_0506_0708L, null
        );
        WorldQueryCodec.ResponseHeader skipHdr = WorldQueryCodec.decodeResponseHeader(skipDone);
        check(skipHdr != null && skipHdr.status() == WorldQueryCodec.STATUS_OK && skipHdr.payloadLen() == 0
            && skipHdr.dim() == -1 && skipHdr.seaLevel() == 32 && skipHdr.minY() == 0
            && skipHdr.seed() == 0x0102_0304_0506_0708L,
            "i365: empty-base SKIP_VANILLA RESP_DONE preserves metadata and seed");

        byte[] mts = new byte[WorldQueryCodec.MTS1_HEADER_BYTES + 2 * WorldQueryCodec.MTS1_RECORD_BYTES];
        WorldQueryCodec.writeMts1Header(
            mts, 0, WorldQueryCodec.MTS1_FLAG_PREVIEW_ONLY, -1, -32, 64, 4, 2, 1,
            WorldQueryCodec.MTS1_ACCURACY_BASE_NOISE, (short) 32, (short) -64
        );
        WorldQueryCodec.writeMts1Record(mts, 32, (short) 63, (short) 40, 10, 80, 5);
        WorldQueryCodec.writeMts1Record(mts, 48, (short) -65, (short) -65, 0, 0, 9);
        WorldQueryCodec.Mts1Header mh = WorldQueryCodec.validateMts1(mts, 0, mts.length);
        checkEq(-1, mh.dim(), "i364: MTS1 dim");
        checkEq(-64, mh.minY(), "i364: MTS1 minY");
        WorldQueryCodec.Mts1Sample s0 = WorldQueryCodec.readMts1Sample(mts, 0, 0);
        WorldQueryCodec.Mts1Sample s1 = WorldQueryCodec.readMts1Sample(mts, 0, 1);
        check(s0.surfaceY() == 63 && s0.floorY() == 40 && s0.topState() == 10 && s0.fluidState() == 80 && s0.biomeId() == 5,
            "i364: MTS1 sample 0");
        check(s1.surfaceY() == -65 && s1.floorY() == -65 && s1.biomeId() == 9, "i364: MTS1 sample 1");
        boolean rejectedBadMts = false;
        mts[27] = 1;
        try {
            WorldQueryCodec.validateMts1(mts, 0, mts.length);
        } catch (IllegalArgumentException expected) {
            rejectedBadMts = true;
        }
        check(rejectedBadMts, "i364: MTS1 non-zero reserved rejected");

        // 4. DataVersion classification.
        check(WorldQueryCodec.classifyDataVersion(4800, 4800, 0) == WorldQueryCodec.DataVersionAction.CURRENT,
            "i363: dv current");
        check(WorldQueryCodec.classifyDataVersion(3955, 4800, 0) == WorldQueryCodec.DataVersionAction.OLD_VERSION,
            "i363: dv old without flag");
        check(WorldQueryCodec.classifyDataVersion(3955, 4800, WorldQueryCodec.SAVED_FLAG_ALLOW_UPGRADE)
                == WorldQueryCodec.DataVersionAction.UPGRADE,
            "i363: dv old with ALLOW_UPGRADE");
        check(WorldQueryCodec.classifyDataVersion(-1, 4800, 0) == WorldQueryCodec.DataVersionAction.OLD_VERSION,
            "i363: missing dv treated as old");
        checkEq(0, WorldQueryCodec.sanitizeDataVersionAux(-1), "i363: missing dv aux sanitized to 0");
        check(WorldQueryCodec.classifyDataVersion(9999, 4800, WorldQueryCodec.SAVED_FLAG_ALLOW_UPGRADE)
                == WorldQueryCodec.DataVersionAction.NEWER_VERSION,
            "i363: dv newer rejected even with ALLOW_UPGRADE");

        // 5. Strict r.<rx>.<rz>.mca listing, bad-name/dir/symlink rejection, and 4 KiB header bitmask.
        Path regDir = tmp.resolve("i363-region");
        Files.createDirectories(regDir);
        byte[] mca = new byte[WorldQueryCodec.MCA_HEADER_BYTES];
        // (lx=0, lz=0) -> idx 0, offset=2, count=1
        mca[2] = 2;
        mca[3] = 1;
        // (lx=2, lz=1) -> idx 34, byte off 136, offset=5, count=2
        mca[136 + 2] = 5;
        mca[136 + 3] = 2;
        // (lx=3, lz=1) -> idx 35, offset=5, count=0 (must be ignored)
        mca[140 + 2] = 5;
        mca[140 + 3] = 0;
        // (lx=31, lz=31) -> idx 1023, byte off 4092, offset=10, count=1
        mca[4092 + 2] = 10;
        mca[4092 + 3] = 1;
        Path r00 = regDir.resolve("r.0.0.mca");
        Files.write(r00, mca);
        Files.write(regDir.resolve("r.-2.5.mca"), new byte[0]);
        Files.write(regDir.resolve("r.-2.-1.mca"), new byte[0]);
        Files.write(regDir.resolve("r.10.0.mca"), new byte[0]);
        // Bad names and directory must all be ignored.
        Files.write(regDir.resolve("r.00.0.mca"), new byte[0]);
        Files.write(regDir.resolve("r.-0.0.mca"), new byte[0]);
        Files.write(regDir.resolve("r.+1.0.mca"), new byte[0]);
        Files.write(regDir.resolve("r.9999999999.0.mca"), new byte[0]);
        Files.write(regDir.resolve("r.1.1.mca.tmp"), new byte[0]);
        Files.write(regDir.resolve("r.1.2.mcr"), new byte[0]);
        Files.createDirectories(regDir.resolve("r.3.3.mca"));
        // Symlink (when OS privileges allow creating one) must be rejected.
        boolean createdSymlink = false;
        try {
            Files.createSymbolicLink(regDir.resolve("r.7.7.mca"), r00);
            createdSymlink = true;
        } catch (java.io.IOException | UnsupportedOperationException | SecurityException ignoredSymlink) {
            createdSymlink = false;
        }
        List<WorldQueryCodec.RegionCoord> listed = WorldQueryCodec.listRegionFiles(regDir);
        checkEq(4, listed.size(), "i363: exact 4 valid regular .mca files");
        check(listed.get(0).equals(new WorldQueryCodec.RegionCoord(-2, -1))
            && listed.get(1).equals(new WorldQueryCodec.RegionCoord(-2, 5))
            && listed.get(2).equals(new WorldQueryCodec.RegionCoord(0, 0))
            && listed.get(3).equals(new WorldQueryCodec.RegionCoord(10, 0)),
            "i363: regions sorted ascending (rx, rz)");
        checkEq(32, WorldQueryCodec.encodeRegionList(listed).length, "i363: packed 8 B per region");
        if (createdSymlink) {
            WorldQueryCodec.RegionMaskResult symRes = WorldQueryCodec.readRegionMask(regDir, 7, 7, null);
            check(!symRes.exists(), "i363: symlink .mca not followed");
        }

        byte[] loadedMask = new byte[WorldQueryCodec.REGION_MASK_BYTES];
        WorldQueryCodec.setRegionMaskBit(loadedMask, 5, 6);
        WorldQueryCodec.setRegionMaskBit(loadedMask, 0, 0); // overlaps disk bit
        WorldQueryCodec.RegionMaskResult mr = WorldQueryCodec.readRegionMask(regDir, 0, 0, loadedMask);
        check(mr.exists() && mr.mask128().length == 128 && mr.presentCount() == 4,
            "i363: 4 KiB header OR loaded mask count=4");
        check(WorldQueryCodec.hasRegionMaskBit(mr.mask128(), 0, 0), "i363: bit (0,0)");
        check(WorldQueryCodec.hasRegionMaskBit(mr.mask128(), 2, 1), "i363: bit (2,1)");
        check(!WorldQueryCodec.hasRegionMaskBit(mr.mask128(), 3, 1), "i363: 0-sector ignored");
        check(WorldQueryCodec.hasRegionMaskBit(mr.mask128(), 5, 6), "i363: loaded bit (5,6)");
        check(WorldQueryCodec.hasRegionMaskBit(mr.mask128(), 31, 31), "i363: bit (31,31)");

        // Missing .mca with loaded chunks -> exists; missing .mca without loaded chunks -> missing (and never created!).
        WorldQueryCodec.RegionMaskResult missLoaded = WorldQueryCodec.readRegionMask(regDir, 99, 99, loadedMask);
        check(missLoaded.exists() && missLoaded.presentCount() == 2, "i363: missing .mca returns loaded chunks");
        check(!Files.exists(regDir.resolve("r.99.99.mca")), "i363: readRegionMask never creates .mca");
        WorldQueryCodec.RegionMaskResult missEmpty = WorldQueryCodec.readRegionMask(regDir, 99, 99, null);
        check(!missEmpty.exists() && missEmpty.presentCount() == 0, "i363: missing .mca with no loaded -> missing");

        // 6. QueryQueue: unsigned priority min-heap, id tie-break, eager cancel, caps, and MSPT terrain pause.
        WorldQueryCodec.QueryQueue<String> q = new WorldQueryCodec.QueryQueue<>(2, 3);
        check(q.offer(10L, 1, WorldQueryCodec.KIND_TERRAIN_SAMPLE, 1, "tr-hi") != null, "i364: offer tr-hi");
        check(q.offer(11L, 1, WorldQueryCodec.KIND_SAVED_CHUNK, 50, "io-low") != null, "i363: offer io-low");
        check(q.offer(12L, 1, WorldQueryCodec.KIND_SAVED_CHUNK, 0, "over-mod") == null, "i363: per-mod cap");
        check(q.offer(13L, 2, WorldQueryCodec.KIND_SAVED_CHUNK, 50, "io-low-2") != null, "i363: offer io-low-2");
        check(q.offer(14L, 3, WorldQueryCodec.KIND_SAVED_CHUNK, 0, "over-global") == null, "i363: global cap");

        // While terrain is paused (MSPT > 35 ms), io-low (id 11) beats io-low-2 (id 13) and tr-hi (prio 1) waits!
        WorldQueryCodec.QueuedTask<String> p1 = q.pollNext(true, false);
        check(p1 != null && p1.id() == 11L, "i364: MSPT pause skips terrain and picks lowest id tie-break");
        // Cancel running task 11 marks it cancelled.
        check(q.cancel(11L, 1) && p1.isCancelled(), "i363: cancel marks running task");
        q.finish(p1);
        // Eager cancel of queued task 13.
        check(!q.cancel(13L, 1), "i363: wrong modSlot cannot cancel");
        check(q.cancel(13L, 2), "i363: eager cancel queued task");
        check(q.pollNext(true, false) == null, "i364: only terrain left while paused -> null");
        WorldQueryCodec.QueuedTask<String> p2 = q.pollNext(false, false);
        check(p2 != null && p2.id() == 10L, "i364: terrain dequeues once MSPT drops");
        q.finish(p2);
        checkEq(0, q.queuedSize(), "i363: queue empty");
        checkEq(0, q.runningSize(), "i363: running empty");
    }

    private static void testIssue361ChunkSnapshotCodecAndIngestFlags() {
        checkEq(0x85489C13272F9C82L, HostAbi.ABI_SCHEMA_HASH, "i361: ABI_SCHEMA_HASH preserved");
        checkEq(0x3153_434D, ChunkSnapshotCodec.MAGIC, "i361: MCS1 magic");
        checkEq(32, ChunkSnapshotCodec.HEADER_BYTES, "i361: MCS1 header bytes");
        checkEq(8, ChunkSnapshotCodec.SECTION_HEADER_BYTES, "i361: MCS1 section header bytes");
        checkEq(10, ChunkSnapshotCodec.STATUS_FULL, "i361: MC 26.4.1 ChunkStatus.FULL index");

        int[] pal4 = new int[4096];
        for (int i = 0; i < 4096; i++) pal4[i] = 70_000 + (i % 5);
        int[] pal8 = new int[4096];
        for (int i = 0; i < 4096; i++) pal8[i] = 100_000 + (i % 20);
        int[] pal16 = new int[4096];
        for (int i = 0; i < 4096; i++) pal16[i] = 200_000 + (i % 300);
        int[] raw32 = new int[4096];
        for (int i = 0; i < 4096; i++) raw32[i] = 0x8000_0000 + i;

        byte[] skyMix = new byte[2048];
        skyMix[0] = 0x35;
        skyMix[1] = (byte) 0xF0;
        byte[] blkUni = new byte[2048];
        Arrays.fill(blkUni, (byte) 0x77);
        int[] bioUni = new int[64];
        Arrays.fill(bioUni, 42);
        int[] bioMix = new int[64];
        for (int i = 0; i < 64; i++) bioMix[i] = 500 + i;

        ChunkSnapshotCodec.Encoder enc = new ChunkSnapshotCodec.Encoder();
        byte[] encoded = enc.encodeColumn(
            ChunkSnapshotCodec.FLAG_FROM_LOADED | ChunkSnapshotCodec.FLAG_LIGHT_CORRECT,
            -1, -7, 12, (short) -4,
            ChunkSnapshotCodec.STATUS_FULL,
            ChunkSnapshotCodec.ACCURACY_SAVED_DISK,
            99,
            new ChunkSnapshotCodec.SectionData[] {
                ChunkSnapshotCodec.SectionData.uniform((short) -4, 0x0002_3456, 15, null, 0, blkUni, bioUni),
                ChunkSnapshotCodec.SectionData.ofStates((short) -2, pal4, 0, skyMix, 3, null, bioMix),
                ChunkSnapshotCodec.SectionData.ofStates((short) 0, pal8, 0, null, 0, null, null),
                ChunkSnapshotCodec.SectionData.ofStates((short) 5, pal16, 12, null, 1, null, bioUni),
                ChunkSnapshotCodec.SectionData.ofStates((short) 19, raw32, 15, null, 0, null, null),
            }
        );
        ChunkSnapshotCodec.Header hdr = ChunkSnapshotCodec.validate(encoded, 0, encoded.length);
        checkEq(1, hdr.version(), "i361: version");
        checkEq(-1, hdr.dim(), "i361: dim");
        checkEq(-7, hdr.cx(), "i361: cx");
        checkEq(12, hdr.cz(), "i361: cz");
        checkEq(-4, hdr.minSectionY(), "i361: minSectionY");
        checkEq(5, hdr.sectionCount(), "i361: sectionCount");
        checkEq(99, hdr.generation(), "i361: generation");
        // Verify section 0 collapsed uniform blkUni (0x77 -> blockFill=7) and uniform biome.
        checkEq(ChunkSnapshotCodec.MODE_UNIFORM, encoded[34] & 0xFF, "i361: s0 mode UNIFORM");
        checkEq(ChunkSnapshotCodec.SEC_HAS_BIOMES | ChunkSnapshotCodec.SEC_UNIFORM_BIOME, encoded[35] & 0xFF, "i361: s0 secFlags");
        checkEq(7, encoded[37] & 0xFF, "i361: s0 blockFill collapsed");
        // Verify section 1 is PAL4 at offset 32 + 16 = 48.
        checkEq(ChunkSnapshotCodec.MODE_PAL4, encoded[48 + 2] & 0xFF, "i361: s1 mode PAL4");

        // Reject truncation, trailing byte, bad magic, and OOB PAL4 index.
        boolean rejected = false;
        try { ChunkSnapshotCodec.validate(encoded, 0, encoded.length - 1); } catch (IllegalArgumentException e) { rejected = true; }
        check(rejected, "i361: rejects truncated MCS1");

        byte[] trail = Arrays.copyOf(encoded, encoded.length + 1);
        rejected = false;
        try { ChunkSnapshotCodec.validate(trail, 0, trail.length); } catch (IllegalArgumentException e) { rejected = true; }
        check(rejected, "i361: rejects trailing byte");

        byte[] badMagic = encoded.clone();
        badMagic[0] ^= 1;
        rejected = false;
        try { ChunkSnapshotCodec.validate(badMagic, 0, badMagic.length); } catch (IllegalArgumentException e) { rejected = true; }
        check(rejected, "i361: rejects bad magic");

        byte[] badPal4 = encoded.clone();
        badPal4[48 + 8 + 5 * 4] = 0x05;
        rejected = false;
        try { ChunkSnapshotCodec.validate(badPal4, 0, badPal4.length); } catch (IllegalArgumentException e) { rejected = true; }
        check(rejected, "i361: rejects OOB PAL4 index");

        // Verify packFlags rejects bits outside FLAG_META_MASK and accepts bits 13..15.
        int packed = ChunkIngestBridge.packFlags(
            false, false, false, 15, 0, false,
            ChunkIngestBridge.FLAG_REASON_LIGHT_ONLY | ChunkIngestBridge.FLAG_REASON_BIOME_ONLY | ChunkIngestBridge.FLAG_COLUMN_END
        );
        checkEq(ChunkIngestBridge.FLAG_META_MASK, packed & ChunkIngestBridge.FLAG_META_MASK, "i361: packFlags meta bits");
        rejected = false;
        try { ChunkIngestBridge.packFlags(false, false, false, 0, 0, false, ChunkIngestBridge.FLAG_PLAYER_EDIT); }
        catch (IllegalArgumentException e) { rejected = true; }
        check(rejected, "i361: packFlags rejects non-meta extraFlags");
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static void checkThrowsIae(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError("FAIL (expected IllegalArgumentException): " + msg);
    }

    private static byte[] buildBmodClotWithFourcc(
        int bmodFourcc, int mcCode, int bmodAbi, long sdkSchemaHash, String marrowVer
    ) throws IOException {
        byte[] ver = marrowVer.getBytes(StandardCharsets.UTF_8);
        ByteBuffer mmet = ByteBuffer.allocate(VersionPolicy.MMET_HEADER_BYTES + ver.length)
            .order(ByteOrder.LITTLE_ENDIAN);
        mmet.putInt(0, VersionPolicy.FOURCC_MMET);
        mmet.putInt(4, VersionPolicy.MMET_FORMAT_VERSION);
        mmet.putInt(8, mcCode);
        mmet.putInt(12, bmodAbi);
        mmet.putInt(16, 3);
        mmet.putInt(20, VersionPolicy.NET_ABI_VERSION);
        mmet.putLong(24, sdkSchemaHash);
        mmet.putLong(32, 0L);
        mmet.putInt(40, VersionPolicy.dataVersionForMc(mcCode));
        mmet.putInt(44, ver.length);
        mmet.position(VersionPolicy.MMET_HEADER_BYTES);
        mmet.put(ver);
        byte[] mmetBytes = mmet.array();
        byte[] bmodBytes = "fake-bmod".getBytes(StandardCharsets.US_ASCII);

        int mmetOff = 48;
        int bmodOff = mmetOff + mmetBytes.length;
        byte[] binSec = new byte[bmodOff + bmodBytes.length];
        Xxh64.putLe32(binSec, 0, 2);
        Xxh64.putLe32(binSec, 16, VersionPolicy.FOURCC_MMET);
        Xxh64.putLe32(binSec, 20, mmetOff);
        Xxh64.putLe32(binSec, 24, mmetBytes.length);
        Xxh64.putLe32(binSec, 32, bmodFourcc);
        Xxh64.putLe32(binSec, 36, bmodOff);
        Xxh64.putLe32(binSec, 40, bmodBytes.length);
        System.arraycopy(mmetBytes, 0, binSec, mmetOff, mmetBytes.length);
        System.arraycopy(bmodBytes, 0, binSec, bmodOff, bmodBytes.length);
        return wrapBinAndOptionalMcntClot(binSec, null);
    }

    private static byte[] wrapBinAndOptionalMcntClot(byte[] binSec, byte[] mcnt) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int binOffGran = 0;
        if (binSec != null) {
            binOffGran = out.size() >>> 6;
            out.write(binSec);
            pad64(out);
        }
        int mcntOffGran = 0;
        if (mcnt != null) {
            mcntOffGran = out.size() >>> 6;
            out.write(mcnt);
            pad64(out);
        }
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        int sectCount = mcnt != null ? (HostCoreRuntime.SECT_CONTENT_DEFS + 1) : HostCoreRuntime.CLOT_MIN_SECTIONS;
        Xxh64.putLe32(img, 28, sectCount);
        if (binSec != null) {
            int base = HostCoreRuntime.CLOT_HEADER_BYTES + HostCoreRuntime.SECT_BIN_TABLES * 16;
            Xxh64.putLe32(img, base, binOffGran);
            Xxh64.putLe32(img, base + 4, 1);
            HostCoreRuntime.putLe64(img, base + 8, binSec.length);
        }
        if (mcnt != null) {
            int base = HostCoreRuntime.CLOT_HEADER_BYTES + HostCoreRuntime.SECT_CONTENT_DEFS * 16;
            Xxh64.putLe32(img, base, mcntOffGran);
            Xxh64.putLe32(img, base + 4, 1);
            HostCoreRuntime.putLe64(img, base + 8, mcnt.length);
        }
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static byte[] buildMmetBinSection(int mcCode, long reqHash) {
        byte[] ver = VersionPolicy.MARROW_VERSION.getBytes(StandardCharsets.UTF_8);
        ByteBuffer mmet = ByteBuffer.allocate(VersionPolicy.MMET_HEADER_BYTES + ver.length)
            .order(ByteOrder.LITTLE_ENDIAN);
        mmet.putInt(0, VersionPolicy.FOURCC_MMET);
        mmet.putInt(4, VersionPolicy.MMET_FORMAT_VERSION);
        mmet.putInt(8, mcCode);
        mmet.putInt(12, VersionPolicy.BMOD_ABI_VERSION);
        mmet.putInt(16, 3);
        mmet.putInt(20, VersionPolicy.NET_ABI_VERSION);
        mmet.putLong(24, VersionPolicy.SDK_SCHEMA_HASH);
        mmet.putLong(32, reqHash);
        mmet.putInt(40, VersionPolicy.dataVersionForMc(mcCode));
        mmet.putInt(44, ver.length);
        mmet.position(VersionPolicy.MMET_HEADER_BYTES);
        mmet.put(ver);
        byte[] mb = mmet.array();
        byte[] bin = new byte[32 + mb.length];
        Xxh64.putLe32(bin, 0, 1);
        Xxh64.putLe32(bin, 16, VersionPolicy.FOURCC_MMET);
        Xxh64.putLe32(bin, 20, 32);
        Xxh64.putLe32(bin, 24, mb.length);
        System.arraycopy(mb, 0, bin, 32, mb.length);
        return bin;
    }

    private static byte[] rawOfferFrame(byte[] jsonBytes, int declaredLen) {
        byte[] out = new byte[PackSyncCodec.MPS1_OFFER_FIXED_BYTES + jsonBytes.length];
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, PackSyncCodec.MPS1_MAGIC);
        bb.putShort(4, (short) PackSyncCodec.MPS1_PROTO_VER);
        bb.put(6, (byte) PackSyncCodec.MPS1_MSG_OFFER);
        bb.put(7, (byte) 0);
        bb.putInt(8, 7);
        bb.putInt(12, HostAbi.MC_26_4_1);
        bb.putInt(16, VersionPolicy.BMOD_ABI_VERSION);
        bb.putInt(52, declaredLen);
        System.arraycopy(jsonBytes, 0, out, PackSyncCodec.MPS1_OFFER_FIXED_BYTES, jsonBytes.length);
        return out;
    }

    private static void mountSingleVfsEntry(VirtualPackV2 vp, int slot, String path, String content) {
        byte[] p = path.getBytes(StandardCharsets.UTF_8);
        byte[] d = content.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream arenaOut = new ByteArrayOutputStream();
        arenaOut.write(p, 0, p.length);
        arenaOut.write(d, 0, d.length);
        pad64(arenaOut);
        byte[] vfs = new byte[VirtualPackV2.ASSET_ENTRY_STRIDE];
        HostCoreRuntime.putLe64(vfs, 0, Xxh64.hash(p, 0, p.length, 0L));
        Xxh64.putLe32(vfs, 8, 0);
        Xxh64.putLe32(vfs, 12, p.length);
        HostCoreRuntime.putLe64(vfs, 16, p.length);
        Xxh64.putLe32(vfs, 24, d.length);
        Xxh64.putLe32(vfs, 28, 0);
        vp.mountSlot(slot, vfs, arenaOut.toByteArray());
    }

    private static void testPackSyncCodecRoundTripBoundsAndFuzz() {
        // 1. DEFAULT_CHANNELS membership, uniqueness, and validity.
        check(McntDefs.DEFAULT_CHANNELS.contains("marrow:pack_sync"), "DEFAULT_CHANNELS has marrow:pack_sync");
        check(McntDefs.DEFAULT_CHANNELS.contains("marrow:cfg_sync"), "DEFAULT_CHANNELS has marrow:cfg_sync");
        check(McntDefs.DEFAULT_CHANNELS.contains("marrow:xray"), "DEFAULT_CHANNELS has marrow:xray");
        check(McntDefs.DEFAULT_CHANNELS.contains("marrow:screen"), "DEFAULT_CHANNELS has marrow:screen");
        checkEq(McntDefs.DEFAULT_CHANNELS.size(), Set.copyOf(McntDefs.DEFAULT_CHANNELS).size(),
            "DEFAULT_CHANNELS has no duplicates");
        for (String ch : McntDefs.DEFAULT_CHANNELS) {
            check(McntDefs.isValidChannelId(ch), "valid channel id: " + ch);
        }
        checkEq(0x3153_504D, PackSyncCodec.MPS1_MAGIC, "MPS1 magic");
        checkEq(0x3153_434D, PackSyncCodec.MCS1_CFG_MAGIC, "MCS1 magic");
        checkEq(0x3152_584D, PackSyncCodec.MXR1_MAGIC, "MXR1 magic");
        checkEq(32_792, PackSyncCodec.MXR1_MAX_SNAPSHOT_BYTES, "MXR1 max snapshot bytes == 32,792");

        // 2. MPS1 round-trips and exact byte offsets.
        String hex64A = "a".repeat(64);
        String hex64B = "0123456789abcdef".repeat(4);
        String hex16 = "deadbeef01020304";
        Map<String, String> targets = new LinkedHashMap<>();
        targets.put("windows-x86_64", hex64A);
        targets.put("linux-x86_64", hex64B);
        PackSyncCodec.OfferManifest manifest = new PackSyncCodec.OfferManifest(
            1,
            "Example SMP",
            "optional-pack-id",
            "0.1.0-beta.1+build.01",
            List.of(
                PackSyncCodec.ManifestEntry.registry("enderio", "0.0.5", targets),
                PackSyncCodec.ManifestEntry.dataOnly("smp-decor", "1.0.0", hex64B, 1_048_576),
                PackSyncCodec.ManifestEntry.unlistedBinary("private-mod", "0.1.0", hex16)
            )
        );
        String manifestJson = PackSyncCodec.encodeManifestJson(manifest);
        byte[] offerRaw = PackSyncCodec.encodeOffer(
            0xAABBCCDD, HostAbi.MC_26_4_1, 4,
            0x1111_2222_3333_4444L, 0x5555_6666_7777_8888L,
            0x9999_AAAA_BBBB_CCCCL, VersionPolicy.SDK_SCHEMA_HASH, manifestJson
        );
        checkEq(56 + manifestJson.getBytes(StandardCharsets.UTF_8).length, offerRaw.length, "OFFER exact length");
        check(offerRaw[0] == 'M' && offerRaw[1] == 'P' && offerRaw[2] == 'S' && offerRaw[3] == '1', "OFFER LE magic");
        PackSyncCodec.Offer offer = (PackSyncCodec.Offer) PackSyncCodec.decodeMps1(offerRaw, false);
        checkEq(0xAABBCCDD, offer.nonce(), "OFFER nonce");
        checkEq(HostAbi.MC_26_4_1, offer.mcCode(), "OFFER mcCode");
        checkEq(4, offer.bmodAbi(), "OFFER bmodAbi");
        checkEq(0x1111_2222_3333_4444L, offer.requiredPackHash(), "OFFER requiredPackHash");
        checkEq(0x5555_6666_7777_8888L, offer.canonicalContentHash(), "OFFER canonicalContentHash");
        checkEq(0x9999_AAAA_BBBB_CCCCL, offer.registryIdDigest(), "OFFER registryIdDigest");
        checkEq(VersionPolicy.SDK_SCHEMA_HASH, offer.sdkSchemaHash(), "OFFER sdkSchemaHash");
        checkEq(manifest, offer.manifest(), "OFFER manifest round-trip");
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(offerRaw, true), "OFFER rejected as C2S");

        byte[] helloRaw = PackSyncCodec.encodeHello(42, HostAbi.MC_26_4_1, 4,
            PackSyncCodec.HELLO_FLAG_SUPPORTS_DATA_ONLY | PackSyncCodec.HELLO_FLAG_ALLOW_SOURCE_MODS,
            "windows-x86_64");
        checkEq(25 + 14, helloRaw.length, "HELLO exact length");
        PackSyncCodec.Hello hello = (PackSyncCodec.Hello) PackSyncCodec.decodeMps1(helloRaw, true);
        check(hello.nonce() == 42 && hello.supportsDataOnly() && hello.allowSourceMods()
            && "windows-x86_64".equals(hello.target()), "HELLO round-trip");
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(helloRaw, false), "HELLO rejected as S2C");

        byte[] progRaw = PackSyncCodec.encodeProgress(42, PackSyncCodec.PHASE_DOWNLOADING, 100);
        checkEq(14, progRaw.length, "PROGRESS exact 14 B");
        checkEq(new PackSyncCodec.Progress(42, 3, 100), PackSyncCodec.decodeMps1(progRaw, true), "PROGRESS round-trip");

        byte[] readyRaw = PackSyncCodec.encodeReady(42, 1L, 2L, 3L);
        checkEq(36, readyRaw.length, "READY exact 36 B");
        checkEq(new PackSyncCodec.Ready(42, 1L, 2L, 3L), PackSyncCodec.decodeMps1(readyRaw, true), "READY round-trip");

        byte[] declRaw = PackSyncCodec.encodeDecline(42, PackSyncCodec.DECLINE_ID_MISMATCH, "mismatch");
        checkEq(24, declRaw.length, "DECLINE exact length");
        checkEq(new PackSyncCodec.Decline(42, 5, "mismatch"), PackSyncCodec.decodeMps1(declRaw, true), "DECLINE round-trip");
        byte[] declEmpty = PackSyncCodec.encodeDecline(42, PackSyncCodec.DECLINE_USER_CANCEL, "");
        checkEq(16, declEmpty.length, "DECLINE empty exact 16 B");
        checkEq("", ((PackSyncCodec.Decline) PackSyncCodec.decodeMps1(declEmpty, true)).message(), "DECLINE empty msg");

        byte[] reqRaw = PackSyncCodec.encodeDataReq(42, 255, PackSyncCodec.MPS1_MAX_DATA_ENTRY_BYTES - 1);
        checkEq(18, reqRaw.length, "DATA_REQ exact 18 B");
        checkEq(new PackSyncCodec.DataReq(42, 255, PackSyncCodec.MPS1_MAX_DATA_ENTRY_BYTES - 1),
            PackSyncCodec.decodeMps1(reqRaw, true), "DATA_REQ round-trip");

        byte[] chunkPayload = new byte[] { 0x00, (byte) 0xFF, 0x11, 0x22, 0x33 };
        byte[] chunkRaw = PackSyncCodec.encodeDataChunk(42, 1, 100, 105, chunkPayload);
        checkEq(26 + 5, chunkRaw.length, "DATA_CHUNK exact length");
        PackSyncCodec.DataChunk chunk = (PackSyncCodec.DataChunk) PackSyncCodec.decodeMps1(chunkRaw, false);
        check(chunk.offset() == 100 && chunk.totalSize() == 105 && Arrays.equals(chunkPayload, chunk.bytes()),
            "DATA_CHUNK round-trip");
        byte[] mutated = chunk.bytes();
        mutated[0] = 0x77;
        check(chunk.bytes()[0] == 0x00, "DATA_CHUNK bytes() returns defensive copy");
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(chunkRaw, true), "DATA_CHUNK rejected as C2S");

        // 2b. Path B ENTRY_KIND_SOURCE round-trip, companion assets slots (256..511), and strict rejections.
        PackSyncCodec.OfferManifest srcManifest = new PackSyncCodec.OfferManifest(
            1, "Friends SMP", "", "",
            List.of(
                PackSyncCodec.ManifestEntry.source("tiny_mod", "0.1.0", hex64A.toUpperCase(java.util.Locale.ROOT), 512),
                PackSyncCodec.ManifestEntry.source("art-mod", "1.2.3", hex64A, 1024, hex64B, 2048, List.of("Hud", "InputWrite")),
                PackSyncCodec.ManifestEntry.source("zero-cap", "0.0.1", hex64B, 64, null, 0, List.of())
            )
        );
        check(srcManifest.hasSourceEntries(), "srcManifest.hasSourceEntries()");
        check(!manifest.hasSourceEntries(), "registry/data/unlisted manifest hasSourceEntries() == false");
        String srcJson = PackSyncCodec.encodeManifestJson(srcManifest);
        byte[] srcOfferRaw = PackSyncCodec.encodeOffer(77, HostAbi.MC_26_4_1, 4, 1L, 2L, 3L, 4L, srcJson);
        PackSyncCodec.Offer srcOffer = (PackSyncCodec.Offer) PackSyncCodec.decodeMps1(srcOfferRaw, false);
        checkEq(3, srcOffer.manifest().entries().size(), "source offer entry count");
        checkEq(PackSyncCodec.ENTRY_KIND_SOURCE, srcOffer.manifest().entries().get(0).kind(), "source kind");
        checkEq(hex64A, srcOffer.manifest().entries().get(0).blake3(), "source blake3 lowercased");
        check(!srcOffer.manifest().entries().get(0).hasAssets() && !srcOffer.manifest().entries().get(0).hasCaps(), "source minimal flags");
        check(srcOffer.manifest().entries().get(1).hasAssets() && srcOffer.manifest().entries().get(1).totalTransferBytes() == 3072L, "source assets total");
        checkEq(List.of("Hud", "InputWrite"), srcOffer.manifest().entries().get(1).caps(), "source caps round-trip");
        check(srcOffer.manifest().entries().get(2).hasCaps() && srcOffer.manifest().entries().get(2).caps().isEmpty(), "source explicit empty caps");

        checkEq(256, PackSyncCodec.sourceAssetsEntryIdx(0), "sourceAssetsEntryIdx(0)");
        checkEq(511, PackSyncCodec.sourceAssetsEntryIdx(255), "sourceAssetsEntryIdx(255)");
        check(PackSyncCodec.isSourceAssetsEntryIdx(256) && PackSyncCodec.isSourceAssetsEntryIdx(511), "isSourceAssetsEntryIdx true");
        check(!PackSyncCodec.isSourceAssetsEntryIdx(255) && !PackSyncCodec.isSourceAssetsEntryIdx(512), "isSourceAssetsEntryIdx false");
        checkThrowsIae(() -> PackSyncCodec.sourceAssetsEntryIdx(256), "sourceAssetsEntryIdx(256) rejected");
        byte[] assetReq = PackSyncCodec.encodeDataReq(77, 511, 0);
        checkEq(new PackSyncCodec.DataReq(77, 511, 0), PackSyncCodec.decodeMps1(assetReq, true), "DATA_REQ slot 511 round-trip");
        byte[] assetChunk = PackSyncCodec.encodeDataChunk(77, 511, 0, 5, chunkPayload);
        checkEq(511, ((PackSyncCodec.DataChunk) PackSyncCodec.decodeMps1(assetChunk, false)).entryIdx(), "DATA_CHUNK slot 511 round-trip");
        checkThrowsIae(() -> PackSyncCodec.encodeDataReq(77, 512, 0), "DATA_REQ slot 512 rejected");
        checkThrowsIae(() -> PackSyncCodec.encodeDataChunk(77, 512, 0, 5, chunkPayload), "DATA_CHUNK slot 512 rejected");
        byte[] badSlotReq = assetReq.clone();
        badSlotReq[12] = 0;
        badSlotReq[13] = 2; // 512
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(badSlotReq, true), "DATA_REQ decode slot 512 rejected");

        String[] badSourceManifests = {
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":0}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":33554433}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"assets_blake3\":\"" + hex64B + "\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"assets_size\":10}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"needs_pc_access\":true}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"url\":\"https://evil.example\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"marrow\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"clot_path1\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"con\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"caps\":[\"Host\"]}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"caps\":[\"Fs\"]}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"caps\":[\"NetRaw\"]}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"caps\":[\"Process\"]}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"caps\":[\"Mic\"]}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"caps\":[\"Files\"]}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"caps\":[\".Hud\"]}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"ab\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":10,\"caps\":[\"Hud\",\"Hud\"]}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"data_only\",\"id\":\"d1\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":1},"
                + "{\"kind\":\"source\",\"id\":\"s1\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":33554432,\"assets_blake3\":\"" + hex64B + "\",\"assets_size\":33554432}]}"
        };
        for (int i = 0; i < badSourceManifests.length; i++) {
            final String bm = badSourceManifests[i];
            checkThrowsIae(() -> PackSyncCodec.parseManifestJson(bm), "bad source manifest #" + i);
        }

        // 3. OFFER manifest URL/registry key & schema rejection (including Unicode escapes).
        String[] badManifests = {
            "{\"schema\":1,\"url\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"urls\":[\"https://evil.example\"],\"entries\":[]}",
            "{\"schema\":1,\"URL\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"registry\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"registry_url\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"base_url\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"download_url\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"uri\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"href\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"endpoint\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"mirror\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"\\u0075rl\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"\\u0072egistry\":\"https://evil.example\",\"entries\":[]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"enderio\",\"version\":\"0.0.5\",\"url\":\"https://evil.example\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"enderio\",\"version\":\"0.0.5\",\"target_blake3\":{\"url\":\"" + hex64A + "\"}}]}",
            "{\"schema\":1,\"schema\":1,\"entries\":[]}",
            "{\"schema\":2,\"entries\":[]}",
            "{\"schema\":1.0,\"entries\":[]}",
            "{\"schema\":1,\"extra\":true,\"entries\":[]}",
            "{\"schema\":1,\"entries\":[]} trailing",
            "{\"schema\":1,\"server_name\":\"bad\\u0000name\",\"entries\":[]}",
            "{\"schema\":1,\"server_name\":\"bad\\uD800\",\"entries\":[]}",
            "{\"schema\":1,\"server_name\":\"bad\\nline\",\"entries\":[]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"A\",\"version\":\"1.0.0\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"a\",\"version\":\"1.0.0\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"1bad\",\"version\":\"1.0.0\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"ok\",\"version\":\"v1.0.0\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"ok\",\"version\":\"01.0.0\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"ok\",\"version\":\"1.0\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"ok\",\"version\":\"1.0.0-01\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"ok\",\"version\":\"1.0.0+\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"registry\",\"id\":\"ok\",\"version\":\"1.0.0\"},{\"kind\":\"registry\",\"id\":\"ok\",\"version\":\"1.0.1\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"data_only\",\"id\":\"dp\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":0}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"data_only\",\"id\":\"dp\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":-5}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"data_only\",\"id\":\"dp\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":33554433}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"data_only\",\"id\":\"d1\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":33554432},"
                + "{\"kind\":\"data_only\",\"id\":\"d2\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":33554432},"
                + "{\"kind\":\"data_only\",\"id\":\"d3\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":1}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"data_only\",\"id\":\"dp\",\"version\":\"1.0.0\",\"blake3\":\"xyz\",\"size\":10}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"unlisted_binary\",\"id\":\"ub\",\"version\":\"1.0.0\",\"required_pack_hash\":\"0x" + hex16 + "\"}]}",
            "{\"schema\":1,\"entries\":[{\"kind\":\"source\",\"id\":\"src\",\"version\":\"1.0.0\"}]}",
            "[".repeat(32) + "]".repeat(32),
            "{\"a\":".repeat(20) + "1" + "}".repeat(20),
            "{\"schema\":1,\"entries\":[{\"kind\":\"data_only\",\"id\":\"dp\",\"version\":\"1.0.0\",\"blake3\":\"" + hex64A + "\",\"size\":99999999999999999999999}]}"
        };
        for (int i = 0; i < badManifests.length; i++) {
            final String bm = badManifests[i];
            byte[] jb = bm.getBytes(StandardCharsets.UTF_8);
            checkThrowsIae(() -> PackSyncCodec.decodeMps1(rawOfferFrame(jb, jb.length)), "bad manifest #" + i);
        }
        // > 256 entries rejected.
        StringBuilder many = new StringBuilder("{\"schema\":1,\"entries\":[");
        for (int i = 0; i < 257; i++) {
            if (i > 0) many.append(',');
            many.append("{\"kind\":\"registry\",\"id\":\"mod-").append(i).append("\",\"version\":\"1.0.0\"}");
        }
        many.append("]}");
        checkThrowsIae(() -> PackSyncCodec.parseManifestJson(many.toString()), "manifest > 256 entries rejected");
        // OFFER json_len > 256 KiB and negative/overflowing u32 rejected.
        byte[] okJb = "{\"schema\":1,\"entries\":[]}".getBytes(StandardCharsets.UTF_8);
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(rawOfferFrame(okJb, -1)), "OFFER json_len=0xFFFFFFFF");
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(rawOfferFrame(okJb, Integer.MIN_VALUE)), "OFFER json_len=0x80000000");
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(rawOfferFrame(okJb, Integer.MAX_VALUE)), "OFFER json_len=0x7FFFFFFF");
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(rawOfferFrame(okJb, 262_145)), "OFFER json_len=262145");
        String paddedBig = "{\"schema\":1,\"entries\":[]}" + " ".repeat(PackSyncCodec.MPS1_MAX_MANIFEST_JSON_BYTES);
        checkThrowsIae(() -> PackSyncCodec.encodeOffer(1, HostAbi.MC_26_4_1, 4, 0, 0, 0, 0, paddedBig),
            "OFFER encode > 256 KiB rejected");

        // 4. MPS1 truncation, trailing junk, bad magic/ver/flags, overflow, invalid UTF-8.
        for (byte[] sample : List.of(offerRaw, helloRaw, progRaw, readyRaw, declRaw, reqRaw, chunkRaw)) {
            for (int cut = 0; cut < sample.length; cut++) {
                byte[] trunc = Arrays.copyOf(sample, cut);
                checkThrowsIae(() -> PackSyncCodec.decodeMps1(trunc), "MPS1 trunc len=" + cut);
            }
            byte[] trail = Arrays.copyOf(sample, sample.length + 1);
            checkThrowsIae(() -> PackSyncCodec.decodeMps1(trail), "MPS1 trailing byte");
            byte[] badMagic = sample.clone();
            badMagic[0] ^= 1;
            checkThrowsIae(() -> PackSyncCodec.decodeMps1(badMagic), "MPS1 bad magic");
            byte[] badVer = sample.clone();
            badVer[4] = 2;
            checkThrowsIae(() -> PackSyncCodec.decodeMps1(badVer), "MPS1 bad proto_ver");
            byte[] badFlags = sample.clone();
            badFlags[7] = 1;
            checkThrowsIae(() -> PackSyncCodec.decodeMps1(badFlags), "MPS1 non-zero flags");
        }
        // DATA_CHUNK offset + chunk_len overflow & negative u32.
        byte[] badChunk = chunkRaw.clone();
        Xxh64.putLe32(badChunk, 14, 0xFFFF_FFFE);
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(badChunk), "DATA_CHUNK offset overflow");
        byte[] badChunk2 = chunkRaw.clone();
        Xxh64.putLe32(badChunk2, 18, PackSyncCodec.MPS1_MAX_DATA_ENTRY_BYTES + 1);
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(badChunk2), "DATA_CHUNK total_size > 32 MiB");
        byte[] badChunk3 = chunkRaw.clone();
        Xxh64.putLe32(badChunk3, 22, -1);
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(badChunk3), "DATA_CHUNK chunk_len = 0xFFFFFFFF");
        byte[] badChunk4 = chunkRaw.clone();
        Xxh64.putLe32(badChunk4, 14, 102); // 102 + 5 > 105
        checkThrowsIae(() -> PackSyncCodec.decodeMps1(badChunk4), "DATA_CHUNK offset+len > total_size");
        checkThrowsIae(() -> PackSyncCodec.encodeDataChunk(1, 0, 0, 1_000_000, new byte[PackSyncCodec.MPS1_MAX_DATA_CHUNK_BYTES + 1]),
            "DATA_CHUNK > 512 KiB rejected");
        checkThrowsIae(() -> PackSyncCodec.encodeProgress(1, 0, 50), "PROGRESS phase 0");
        checkThrowsIae(() -> PackSyncCodec.encodeProgress(1, 8, 50), "PROGRESS phase 8");
        checkThrowsIae(() -> PackSyncCodec.encodeProgress(1, 1, 101), "PROGRESS pct 101");
        checkThrowsIae(() -> PackSyncCodec.encodeDecline(1, 9, "x"), "DECLINE reason 9");
        checkThrowsIae(() -> PackSyncCodec.encodeDecline(1, 1, "x".repeat(513)), "DECLINE msg > 512 B");
        checkThrowsIae(() -> PackSyncCodec.encodeHello(1, 260401, 4, 4, "linux-x86_64"), "HELLO bad flags");
        checkThrowsIae(() -> PackSyncCodec.encodeHello(1, 260401, 4, 0, "bad\uD800"), "HELLO lone surrogate");

        byte[][] invalidUtf8 = {
            { (byte) 0xFF },
            { (byte) 0x80 },
            { (byte) 0xC0, (byte) 0xAF },
            { (byte) 0xE2, (byte) 0x82 },
            { (byte) 0xED, (byte) 0xA0, (byte) 0x80 }
        };
        for (int i = 0; i < invalidUtf8.length; i++) {
            byte[] bad = invalidUtf8[i];
            byte[] bh = new byte[25 + bad.length];
            System.arraycopy(helloRaw, 0, bh, 0, 24);
            bh[24] = (byte) bad.length;
            System.arraycopy(bad, 0, bh, 25, bad.length);
            checkThrowsIae(() -> PackSyncCodec.decodeMps1(bh), "HELLO invalid UTF-8 #" + i);

            byte[] bd = new byte[16 + bad.length];
            System.arraycopy(declEmpty, 0, bd, 0, 14);
            bd[14] = (byte) bad.length;
            bd[15] = 0;
            System.arraycopy(bad, 0, bd, 16, bad.length);
            checkThrowsIae(() -> PackSyncCodec.decodeMps1(bd), "DECLINE invalid UTF-8 #" + i);

            byte[] bo = new byte[bad.length + 2];
            bo[0] = '{';
            System.arraycopy(bad, 0, bo, 1, bad.length);
            bo[bo.length - 1] = '}';
            checkThrowsIae(() -> PackSyncCodec.decodeMps1(rawOfferFrame(bo, bo.length)), "OFFER invalid UTF-8 #" + i);
        }

        // 5. MCS1 round-trip & bounds.
        List<PackSyncCodec.Mcs1Entry> sets = List.of(
            new PackSyncCodec.Mcs1Entry("enderio.rate", "64"),
            new PackSyncCodec.Mcs1Entry("enderio.label", "caf\u00E9"),
            new PackSyncCodec.Mcs1Entry("enderio.empty", "")
        );
        List<String> unsets = List.of("enderio.old_key");
        byte[] mcsSnap = PackSyncCodec.encodeMcs1(
            PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT, PackSyncCodec.MCS1_CFG_FLAG_FIRE_RELOAD, 9, sets, unsets
        );
        PackSyncCodec.Mcs1Frame decSnap = PackSyncCodec.decodeMcs1(mcsSnap);
        check(decSnap.msgType() == PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT && decSnap.fireReload()
            && decSnap.gen() == 9 && decSnap.sets().equals(sets) && decSnap.unsets().equals(unsets),
            "MCS1 SNAPSHOT round-trip");
        checkThrowsIae(() -> PackSyncCodec.decodeMcs1(Arrays.copyOf(mcsSnap, mcsSnap.length + 1)), "MCS1 trailing byte");
        checkThrowsIae(() -> PackSyncCodec.decodeMcs1(Arrays.copyOf(mcsSnap, mcsSnap.length - 1)), "MCS1 truncated");
        byte[] mcsBadFlag = mcsSnap.clone();
        mcsBadFlag[7] = 2;
        checkThrowsIae(() -> PackSyncCodec.decodeMcs1(mcsBadFlag), "MCS1 unknown flag");
        checkThrowsIae(() -> PackSyncCodec.encodeMcs1(1, 0, 1, List.of(new PackSyncCodec.Mcs1Entry("a\nb", "1")), List.of()),
            "MCS1 LF in key");
        checkThrowsIae(() -> PackSyncCodec.encodeMcs1(1, 0, 1, List.of(new PackSyncCodec.Mcs1Entry("a\rb", "1")), List.of()),
            "MCS1 CR in key");
        checkThrowsIae(() -> PackSyncCodec.encodeMcs1(1, 0, 1, List.of(new PackSyncCodec.Mcs1Entry("a\0b", "1")), List.of()),
            "MCS1 NUL in key");
        checkThrowsIae(() -> PackSyncCodec.encodeMcs1(1, 0, 1, List.of(new PackSyncCodec.Mcs1Entry("a.b", "1\0002")), List.of()),
            "MCS1 NUL in val");
        checkThrowsIae(() -> PackSyncCodec.encodeMcs1(1, 0, 1, List.of(new PackSyncCodec.Mcs1Entry("k".repeat(257), "1")), List.of()),
            "MCS1 key > 256 B");
        checkThrowsIae(() -> PackSyncCodec.encodeMcs1(1, 0, 1, List.of(new PackSyncCodec.Mcs1Entry("a.b", "v".repeat(16_385))), List.of()),
            "MCS1 val > 16 KiB");
        // DELTA > 256 KiB rejected while SNAPSHOT of ~272 KiB succeeds.
        List<PackSyncCodec.Mcs1Entry> bigSets = new ArrayList<>();
        String v16k = "x".repeat(16_384);
        for (int i = 0; i < 17; i++) {
            bigSets.add(new PackSyncCodec.Mcs1Entry("mod.k" + i, v16k));
        }
        byte[] bigSnap = PackSyncCodec.encodeMcs1(PackSyncCodec.MCS1_CFG_MSG_SNAPSHOT, 0, 1, bigSets, List.of());
        check(bigSnap.length > PackSyncCodec.MCS1_CFG_MAX_DELTA_BYTES, "big SNAPSHOT > 256 KiB");
        checkEq(17, PackSyncCodec.decodeMcs1(bigSnap).sets().size(), "big SNAPSHOT decodes");
        checkThrowsIae(() -> PackSyncCodec.encodeMcs1(PackSyncCodec.MCS1_CFG_MSG_DELTA, 0, 1, bigSets, List.of()),
            "DELTA encode > 256 KiB rejected");
        byte[] bigAsDelta = bigSnap.clone();
        bigAsDelta[6] = (byte) PackSyncCodec.MCS1_CFG_MSG_DELTA;
        checkThrowsIae(() -> PackSyncCodec.decodeMcs1(bigAsDelta), "DELTA decode > 256 KiB rejected");
        // MCS1 invalid UTF-8 in key.
        byte[] mcsBadUtf8 = new byte[16 + 4 + 1];
        ByteBuffer mbb = ByteBuffer.wrap(mcsBadUtf8).order(ByteOrder.LITTLE_ENDIAN);
        mbb.putInt(0, PackSyncCodec.MCS1_CFG_MAGIC);
        mbb.putShort(4, (short) 1);
        mbb.put(6, (byte) 2);
        mbb.putShort(12, (short) 1);
        mbb.putShort(16, (short) 1);
        mbb.putShort(18, (short) 0);
        mcsBadUtf8[20] = (byte) 0xFF;
        checkThrowsIae(() -> PackSyncCodec.decodeMcs1(mcsBadUtf8), "MCS1 invalid UTF-8 key");
        // MCS1 bogus count in tiny frame rejected before allocation.
        byte[] mcsHugeCount = new byte[16];
        ByteBuffer hbb = ByteBuffer.wrap(mcsHugeCount).order(ByteOrder.LITTLE_ENDIAN);
        hbb.putInt(0, PackSyncCodec.MCS1_CFG_MAGIC);
        hbb.putShort(4, (short) 1);
        hbb.put(6, (byte) 1);
        hbb.putShort(12, (short) 4096);
        checkThrowsIae(() -> PackSyncCodec.decodeMcs1(mcsHugeCount), "MCS1 truncated declared count");
        hbb.putShort(12, (short) 4097);
        checkThrowsIae(() -> PackSyncCodec.decodeMcs1(mcsHugeCount), "MCS1 set_count > 4096");

        // 6. MXR1 round-trip & bounds.
        byte[] subRaw = PackSyncCodec.encodeXraySubscribe(true, 128, 0x0F);
        checkEq(12, subRaw.length, "MXR1 SUBSCRIBE exact 12 B");
        PackSyncCodec.XraySubscribe sub = (PackSyncCodec.XraySubscribe) PackSyncCodec.decodeMxr1(subRaw, true);
        check(sub.enabled() && sub.radius() == 128 && sub.domainMask() == 0x0F, "MXR1 SUBSCRIBE round-trip");
        checkEq(48, PackSyncCodec.clampServerRadius(sub.radius()), "MXR1 clampServerRadius high");
        checkEq(8, PackSyncCodec.clampServerRadius(0), "MXR1 clampServerRadius low");
        checkThrowsIae(() -> PackSyncCodec.decodeMxr1(subRaw, false), "MXR1 SUBSCRIBE rejected as S2C");
        byte[] subBadEn = subRaw.clone();
        subBadEn[7] = 2;
        checkThrowsIae(() -> PackSyncCodec.decodeMxr1(subBadEn), "MXR1 SUBSCRIBE enabled=2");
        checkThrowsIae(() -> PackSyncCodec.encodeXraySubscribe(true, 16, 0x10), "MXR1 SUBSCRIBE domain_mask=0x10");

        byte[] denRaw = PackSyncCodec.encodeXrayDenied(PackSyncCodec.MXR1_DENIED_REQUIRES_OP);
        checkEq(8, denRaw.length, "MXR1 DENIED exact 8 B");
        checkEq(new PackSyncCodec.XrayDenied(1), PackSyncCodec.decodeMxr1(denRaw, false), "MXR1 DENIED round-trip");
        checkThrowsIae(() -> PackSyncCodec.decodeMxr1(denRaw, true), "MXR1 DENIED rejected as C2S");
        byte[] denBad = denRaw.clone();
        denBad[7] = 2;
        checkThrowsIae(() -> PackSyncCodec.decodeMxr1(denBad), "MXR1 DENIED reason=2");

        List<PackSyncCodec.XrayPort> maxPorts = new ArrayList<>(512);
        List<PackSyncCodec.XrayEdge> maxEdges = new ArrayList<>(512);
        for (int i = 0; i < 512; i++) {
            maxPorts.add(new PackSyncCodec.XrayPort(
                -100 + i, 64, 200, (i == 0 ? 255 : i % 6), i % 4,
                i % 5, (i & 7), i, i, 0xFFFF_FFFF, i * 10, 0x1234_5678 ^ i
            ));
            maxEdges.add(new PackSyncCodec.XrayEdge(
                i, 64, 0, i + 1, 64, 0, i % 6, 255, i % 4, i % 5, 0x8000_0000 | i
            ));
        }
        byte[] xrMax = PackSyncCodec.encodeXraySnapshot(0x0102_0304_0506_0708L, -1, maxPorts, maxEdges);
        checkEq(32_792, xrMax.length, "MXR1 512+512 SNAPSHOT exact 32,792 B");
        PackSyncCodec.XraySnapshot xrDec = (PackSyncCodec.XraySnapshot) PackSyncCodec.decodeMxr1(xrMax, false);
        check(xrDec.serverTick() == 0x0102_0304_0506_0708L && xrDec.dim() == -1
            && xrDec.ports().equals(maxPorts) && xrDec.edges().equals(maxEdges), "MXR1 max SNAPSHOT round-trip");
        checkThrowsIae(() -> PackSyncCodec.decodeMxr1(Arrays.copyOf(xrMax, xrMax.length + 1)), "MXR1 SNAPSHOT > 32,792");
        List<PackSyncCodec.XrayPort> tooManyPorts = new ArrayList<>(maxPorts);
        tooManyPorts.add(maxPorts.get(0));
        checkThrowsIae(() -> PackSyncCodec.encodeXraySnapshot(1L, 0, tooManyPorts, List.of()), "MXR1 513 ports rejected");
        checkThrowsIae(() -> PackSyncCodec.encodeXraySnapshot(1L, 0,
            List.of(new PackSyncCodec.XrayPort(0, 0, 0, 0, 0, 0, 0, 1001, 0, 0, 0, 0)), List.of()),
            "MXR1 fill_permille 1001");
        checkThrowsIae(() -> PackSyncCodec.encodeXraySnapshot(1L, 0,
            List.of(new PackSyncCodec.XrayPort(0, 0, 0, 6, 0, 0, 0, 0, 0, 0, 0, 0)), List.of()),
            "MXR1 face 6");
        checkThrowsIae(() -> PackSyncCodec.encodeXraySnapshot(1L, 0,
            List.of(new PackSyncCodec.XrayPort(0, 0, 0, 0, 4, 0, 0, 0, 0, 0, 0, 0)), List.of()),
            "MXR1 domain 4");
        checkThrowsIae(() -> PackSyncCodec.encodeXraySnapshot(1L, 0,
            List.of(new PackSyncCodec.XrayPort(0, 0, 0, 0, 0xFF, 0, 0, 0, 0, 0, 0, 0)), List.of()),
            "MXR1 port domain 0xFF rejected");
        checkThrowsIae(() -> PackSyncCodec.encodeXraySnapshot(1L, 0,
            List.of(), List.of(new PackSyncCodec.XrayEdge(0, 0, 0, 1, 0, 0, 0, 1, 0xFF, 0, 0))),
            "MXR1 edge domain 0xFF rejected");
        byte[] xrBadPortDom = PackSyncCodec.encodeXraySnapshot(1L, 0, maxPorts.subList(0, 1), List.of());
        xrBadPortDom[PackSyncCodec.MXR1_SNAPSHOT_HEADER_BYTES + 13] = (byte) 0xFF;
        checkThrowsIae(() -> PackSyncCodec.decodeMxr1(xrBadPortDom), "MXR1 decode rejects port domain 0xFF");
        byte[] xrBadEdgeDom = PackSyncCodec.encodeXraySnapshot(1L, 0, List.of(), maxEdges.subList(0, 1));
        xrBadEdgeDom[PackSyncCodec.MXR1_SNAPSHOT_HEADER_BYTES + 26] = (byte) 0xFF;
        checkThrowsIae(() -> PackSyncCodec.decodeMxr1(xrBadEdgeDom), "MXR1 decode rejects edge domain 0xFF");
        checkThrowsIae(() -> PackSyncCodec.encodeXraySnapshot(1L, 0,
            List.of(new PackSyncCodec.XrayPort(0, 0, 0, 0, 0, 5, 0, 0, 0, 0, 0, 0)), List.of()),
            "MXR1 state 5");
        checkThrowsIae(() -> PackSyncCodec.encodeXraySnapshot(1L, 0,
            List.of(new PackSyncCodec.XrayPort(0, 0, 0, 0, 0, 0, 8, 0, 0, 0, 0, 0)), List.of()),
            "MXR1 port flags 8");

        // 7. Deterministic fuzz: random + header-guided + mutated valid frames must only succeed or throw IAE.
        java.util.SplittableRandom rng = new java.util.SplittableRandom(0x6D6172726F77L);
        byte[][] seeds = { offerRaw, helloRaw, progRaw, readyRaw, declRaw, reqRaw, chunkRaw, mcsSnap, subRaw, denRaw,
            PackSyncCodec.encodeXraySnapshot(1L, 0, maxPorts.subList(0, 2), maxEdges.subList(0, 2)) };
        int[] magics = { PackSyncCodec.MPS1_MAGIC, PackSyncCodec.MCS1_CFG_MAGIC, PackSyncCodec.MXR1_MAGIC };
        for (int i = 0; i < 2_000; i++) {
            byte[] buf;
            if ((i & 1) == 0) {
                byte[] base = seeds[rng.nextInt(seeds.length)];
                int newLen = Math.max(0, base.length + rng.nextInt(-8, 9));
                buf = Arrays.copyOf(base, newLen);
                if (buf.length > 0) {
                    int flips = 1 + rng.nextInt(4);
                    for (int f = 0; f < flips; f++) {
                        buf[rng.nextInt(buf.length)] = (byte) rng.nextInt(256);
                    }
                }
            } else {
                buf = new byte[rng.nextInt(128)];
                rng.nextBytes(buf);
                if (buf.length >= 8 && rng.nextBoolean()) {
                    Xxh64.putLe32(buf, 0, magics[rng.nextInt(magics.length)]);
                    buf[4] = 1;
                    buf[5] = 0;
                    buf[6] = (byte) (1 + rng.nextInt(8));
                    buf[7] = 0;
                }
            }
            try { PackSyncCodec.decodeMps1(buf); } catch (IllegalArgumentException ignored) {}
            try { PackSyncCodec.decodeMcs1(buf); } catch (IllegalArgumentException ignored) {}
            try { PackSyncCodec.decodeMxr1(buf); } catch (IllegalArgumentException ignored) {}
            try {
                PackSyncCodec.parseManifestJson(new String(buf, StandardCharsets.ISO_8859_1));
            } catch (IllegalArgumentException ignored) {}
        }
        check(true, "PackSyncCodec 2,000-iteration fuzz threw only IllegalArgumentException");
    }

    private static final class FfmBytesRecorder {
        final AtomicInteger calls = new AtomicInteger();
        volatile long lastFlags;
        volatile long lastP2;
        volatile long lastLen2;
        volatile byte[] lastKey;
        volatile byte[] lastVal;
        volatile Runnable onCall;

        static int abi() { return HostAbi.ABI_VERSION; }
        static void shutdown() {}
        static int dispatch(long f, long h) { return 0; }
        static int poll(long f) { return 0; }
        static long mmap(long s, long p, long l) { return 0L; }
        static long query(long k, long a, long p, long c) { return 0L; }
        static int lastTrap() { return 0; }

        int setCfg(long flags, long p1, long len1, long p2, long len2) {
            calls.incrementAndGet();
            lastFlags = flags;
            lastP2 = p2;
            lastLen2 = len2;
            lastKey = FfmNativeBackend.copyNativeForTest(p1, (int) len1);
            lastVal = FfmNativeBackend.copyNativeForTest(p2, (int) len2);
            Runnable r = onCall;
            if (r != null) {
                onCall = null;
                r.run();
            }
            return 0;
        }
    }

    private static void testHostSpineCompatFfmMountCliAndControls(Path tmp) throws Exception {
        // 1. VersionPolicy FourCCs + exact parity with packages/sdk/opcodes_gen.blood + strict checkClotCompat.
        checkEq(0x444F_4D42, VersionPolicy.FOURCC_BMOD, "FOURCC_BMOD");
        checkEq(0x4E49_5742, VersionPolicy.FOURCC_BWIN, "FOURCC_BWIN");
        checkEq(0x4341_4D42, VersionPolicy.FOURCC_BMAC, "FOURCC_BMAC");
        checkEq(0x584E_4C42, VersionPolicy.FOURCC_BLNX, "FOURCC_BLNX");
        check(VersionPolicy.isBmodFourcc(VersionPolicy.FOURCC_BMOD), "isBmodFourcc BMOD");
        check(VersionPolicy.isBmodFourcc(VersionPolicy.FOURCC_BWIN), "isBmodFourcc BWIN");
        check(VersionPolicy.isBmodFourcc(VersionPolicy.FOURCC_BMAC), "isBmodFourcc BMAC");
        check(VersionPolicy.isBmodFourcc(VersionPolicy.FOURCC_BLNX), "isBmodFourcc BLNX");
        check(!VersionPolicy.isBmodFourcc(VersionPolicy.FOURCC_MMET), "isBmodFourcc rejects MMET");

        Path opcodesPath = Path.of("packages", "sdk", "opcodes_gen.blood");
        if (!Files.isRegularFile(opcodesPath)) {
            opcodesPath = Path.of("..", "packages", "sdk", "opcodes_gen.blood");
        }
        check(Files.isRegularFile(opcodesPath), "opcodes_gen.blood found for SDK_SCHEMA_HASH parity check");
        {
            String src = Files.readString(opcodesPath, StandardCharsets.UTF_8);
            java.util.regex.Matcher headM = java.util.regex.Pattern
                .compile("pub const SDK_SCHEMA_HASH:\\s*u64\\s*=\\s*0x([0-9A-Fa-f_]+)u64")
                .matcher(src);
            check(headM.find(), "opcodes_gen.blood defines SDK_SCHEMA_HASH");
            long bloodHead = Long.parseUnsignedLong(headM.group(1).replace("_", ""), 16);
            checkEq(bloodHead, VersionPolicy.SDK_SCHEMA_HASH, "VersionPolicy.SDK_SCHEMA_HASH matches opcodes_gen.blood");

            int fnIdx = src.indexOf("pub fn is_compatible_sdk_schema_hash");
            int fnEnd = src.indexOf("_ => false", fnIdx);
            check(fnIdx > 0 && fnEnd > fnIdx, "found is_compatible_sdk_schema_hash body");
            java.util.regex.Matcher armM = java.util.regex.Pattern
                .compile("0x([0-9A-Fa-f_]+)u64\\s*=>\\s*true")
                .matcher(src.substring(fnIdx, fnEnd));
            List<Long> bloodHashes = new ArrayList<>();
            while (armM.find()) {
                bloodHashes.add(Long.parseUnsignedLong(armM.group(1).replace("_", ""), 16));
            }
            long[] javaHashes = VersionPolicy.compatibleSdkSchemaHashes();
            checkEq(bloodHashes.size(), javaHashes.length, "compatible SDK hash count matches opcodes_gen.blood");
            for (int i = 0; i < javaHashes.length; i++) {
                checkEq(bloodHashes.get(i).longValue(), javaHashes[i], "compatible SDK hash[" + i + "] matches");
            }
        }

        checkEq("CLOT_MMET_MISSING", VersionPolicy.checkClotCompat("a.clot", null, HostAbi.MC_26_4_1, true).code(),
            "checkClotCompat fails closed on null meta (bmod)");
        checkEq("CLOT_MMET_MISSING", VersionPolicy.checkClotCompat("a.clot", null, HostAbi.MC_26_4_1, false).code(),
            "checkClotCompat fails closed on null meta (data-only)");
        checkEq("CLOT_MC_MISMATCH", VersionPolicy.checkClotCompat("a.clot",
            new VersionPolicy.ClotMeta(0, 4, 3, 1, VersionPolicy.SDK_SCHEMA_HASH, 0L, 0, "0.3.6"),
            HostAbi.MC_26_4_1, false).code(), "checkClotCompat rejects mcCode=0");
        checkEq("CLOT_ABI_MISMATCH", VersionPolicy.checkClotCompat("a.clot",
            new VersionPolicy.ClotMeta(HostAbi.MC_26_4_1, 0, 3, 1, VersionPolicy.SDK_SCHEMA_HASH, 0L, 5141, "0.3.6"),
            HostAbi.MC_26_4_1, true).code(), "checkClotCompat rejects bmodAbi=0 for bmod");
        checkEq("CLOT_SDK_MISMATCH", VersionPolicy.checkClotCompat("a.clot",
            new VersionPolicy.ClotMeta(HostAbi.MC_26_4_1, 4, 3, 1, 0L, 0L, 5141, "0.3.6"),
            HostAbi.MC_26_4_1, true).code(), "checkClotCompat rejects sdkSchemaHash=0 for bmod");
        checkEq("CLOT_SDK_MISMATCH", VersionPolicy.checkClotCompat("a.clot",
            new VersionPolicy.ClotMeta(HostAbi.MC_26_4_1, 4, 3, 1, 0x8609CD4896C848AFL, 0L, 5141, "0.3.1"),
            HostAbi.MC_26_4_1, true).code(), "checkClotCompat rejects pre-ABI-v4 hash");
        check(VersionPolicy.checkClotCompat("a.clot",
            new VersionPolicy.ClotMeta(HostAbi.MC_26_4_1, 4, 3, 1, 0xE9C0C37F0C3634E2L, 0L, 5141, "0.3.6"),
            HostAbi.MC_26_4_1, true).ok(), "checkClotCompat accepts v0.3.6 additive prefix");
        check(VersionPolicy.checkClotCompat("a.clot",
            new VersionPolicy.ClotMeta(HostAbi.MC_26_4_1, 4, 3, 1, 0xADA51886094E9D5DL, 0L, 5141, "0.3.4"),
            HostAbi.MC_26_4_1, true).ok(), "checkClotCompat accepts oldest ABI v4 prefix");
        check(VersionPolicy.checkClotCompat("data.clot",
            new VersionPolicy.ClotMeta(HostAbi.MC_26_4_1, 0, 0, 1, 0L, 0L, 5141, "0.3.6"),
            HostAbi.MC_26_4_1, false).ok(), "data-only clot ignores bmodAbi/sdkSchemaHash");

        // 2. FfmNativeBackend.setConfigBytes binary safety (NULs, invalid UTF-8, scratch, spill, reentrant).
        java.lang.invoke.MethodHandles.Lookup lk = java.lang.invoke.MethodHandles.lookup();
        FfmBytesRecorder rec = new FfmBytesRecorder();
        java.lang.invoke.MethodHandle mhSetCfg = lk.findVirtual(
            FfmBytesRecorder.class, "setCfg",
            java.lang.invoke.MethodType.methodType(int.class, long.class, long.class, long.class, long.class, long.class)
        ).bindTo(rec);
        FfmNativeBackend ffm = FfmNativeBackend.forTest(
            lk.findStatic(FfmBytesRecorder.class, "abi", java.lang.invoke.MethodType.methodType(int.class)),
            lk.findStatic(FfmBytesRecorder.class, "shutdown", java.lang.invoke.MethodType.methodType(void.class)),
            lk.findStatic(FfmBytesRecorder.class, "dispatch", java.lang.invoke.MethodType.methodType(int.class, long.class, long.class)),
            lk.findStatic(FfmBytesRecorder.class, "poll", java.lang.invoke.MethodType.methodType(int.class, long.class)),
            lk.findStatic(FfmBytesRecorder.class, "mmap", java.lang.invoke.MethodType.methodType(long.class, long.class, long.class, long.class)),
            mhSetCfg,
            lk.findStatic(FfmBytesRecorder.class, "query", java.lang.invoke.MethodType.methodType(long.class, long.class, long.class, long.class, long.class)),
            mhSetCfg,
            lk.findStatic(FfmBytesRecorder.class, "lastTrap", java.lang.invoke.MethodType.methodType(int.class))
        );
        checkEq(-1, ffm.setConfigBytes(null, new byte[] { 1 }), "FFM setConfigBytes null key");
        checkEq(-1, ffm.setConfigBytes("", new byte[] { 1 }), "FFM setConfigBytes empty key");
        checkEq(0, rec.calls.get(), "FFM setConfigBytes invalid keys skipped downcall");

        byte[] rawBin = { 0x00, (byte) 0xFF, (byte) 0xFE, 0x00, (byte) 0x80, (byte) 0xC0, (byte) 0xAF, (byte) 0xED, (byte) 0xA0, (byte) 0x80, 0x00 };
        checkEq(0, ffm.setConfigBytes("marrow.ctl.cfg.server_apply", rawBin), "FFM setConfigBytes 2-arg");
        checkEq(0L, rec.lastFlags, "FFM setConfigBytes 2-arg flags=0");
        check(Arrays.equals("marrow.ctl.cfg.server_apply".getBytes(StandardCharsets.UTF_8), rec.lastKey), "FFM key exact");
        check(Arrays.equals(rawBin, rec.lastVal), "FFM binary payload exact (no UTF-8 mangling or NUL truncation)");

        checkEq(0, ffm.setConfigBytes(0x7L, "marrow.ctl.cfg.server_clear", null), "FFM setConfigBytes null val");
        check(rec.lastFlags == 0x7L && rec.lastP2 == 0L && rec.lastLen2 == 0L, "FFM null val passes (0, 0)");
        checkEq(0, ffm.setConfigBytes(0L, "marrow.ctl.cfg.server_clear", new byte[0]), "FFM setConfigBytes empty val");
        check(rec.lastP2 == 0L && rec.lastLen2 == 0L, "FFM empty val passes (0, 0)");

        // Exact 8 KiB scratch boundary + 16 KiB spill + non-ASCII key + reentrant call.
        byte[] exact8k = new byte[8191];
        for (int i = 0; i < exact8k.length; i++) exact8k[i] = (byte) (i & 0xFF);
        checkEq(0, ffm.setConfigBytes(0L, "k", exact8k), "FFM setConfigBytes exact 8 KiB");
        check(Arrays.equals(exact8k, rec.lastVal), "FFM exact 8 KiB bytes preserved");

        byte[] spill16k = new byte[16_384];
        for (int i = 0; i < spill16k.length; i++) spill16k[i] = (byte) ((i * 31) & 0xFF);
        checkEq(0, ffm.setConfigBytes(0L, "k", spill16k), "FFM setConfigBytes 16 KiB spill");
        check(Arrays.equals(spill16k, rec.lastVal), "FFM 16 KiB spill bytes preserved");

        checkEq(0, ffm.setConfigBytes(0L, "k.\u00E9", rawBin), "FFM setConfigBytes non-ASCII key");
        check(Arrays.equals("k.\u00E9".getBytes(StandardCharsets.UTF_8), rec.lastKey) && Arrays.equals(rawBin, rec.lastVal),
            "FFM non-ASCII key + binary val preserved");

        byte[] innerBin = { 0x00, (byte) 0xAB, 0x00 };
        AtomicReference<byte[]> innerSeen = new AtomicReference<>();
        rec.onCall = () -> {
            ffm.setConfigBytes(0L, "inner", innerBin);
            innerSeen.set(rec.lastVal);
        };
        checkEq(0, ffm.setConfigBytes(0L, "outer", rawBin), "FFM reentrant setConfigBytes");
        check(Arrays.equals(innerBin, innerSeen.get()), "FFM reentrant inner bytes preserved");
        ffm.shutdown();
        checkEq(-1, ffm.setConfigBytes("k", rawBin), "FFM setConfigBytes after shutdown returns -1");

        // 3. QUERY_* 22..31 constants.
        checkEq(22L, HostCoreRuntime.QUERY_CDYLIB_BUDGET, "QUERY_CDYLIB_BUDGET");
        checkEq(23L, HostCoreRuntime.QUERY_PACK_SWAP_STATUS_JSON, "QUERY_PACK_SWAP_STATUS_JSON");
        checkEq(24L, HostCoreRuntime.QUERY_CLOT_SLOT_MCNT, "QUERY_CLOT_SLOT_MCNT");
        checkEq(25L, HostCoreRuntime.QUERY_XRAY_JSON, "QUERY_XRAY_JSON");
        checkEq(26L, HostCoreRuntime.QUERY_XRAY_SNAP, "QUERY_XRAY_SNAP");
        checkEq(27L, HostCoreRuntime.QUERY_TIMELINE_JSON, "QUERY_TIMELINE_JSON");
        checkEq(28L, HostCoreRuntime.QUERY_TIMELINE_ACTION, "QUERY_TIMELINE_ACTION");
        checkEq(29L, HostCoreRuntime.QUERY_AGENT_PACK_LOAD, "QUERY_AGENT_PACK_LOAD");
        checkEq(30L, HostCoreRuntime.QUERY_CLIENT_NOTICE, "QUERY_CLIENT_NOTICE");
        checkEq(31L, HostCoreRuntime.QUERY_PORT_BUS_JSON, "QUERY_PORT_BUS_JSON");

        // 4. mountClots 4 bugfixes + localBaselineClots + packEpoch + reserved channels + VirtualPackV2 digest.
        Path dir = Files.createDirectories(tmp.resolve("host-spine"));
        int[] fourccs = { VersionPolicy.FOURCC_BMOD, VersionPolicy.FOURCC_BWIN, VersionPolicy.FOURCC_BMAC, VersionPolicy.FOURCC_BLNX };
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, dir.resolve("game"), HostAbi.MC_26_4_1, true, false, false);
        try {
            check(!rt.hasLocalBaselineClots(), "baseline unset before first mountClots");
            checkEq(0L, rt.packEpoch(), "initial packEpoch is 0");
            check(rt.init(0L), "init succeeds");
            checkEq("dev=0;auto_confirm=0", b.configs.get(HostCoreRuntime.CTL_DEV_FLAGS), "default dev_flags sent on init");

            // First mount with empty list pins empty 0-mod baseline!
            checkEq(0, rt.mountClots(List.of()), "empty mountClots returns 0");
            check(rt.hasLocalBaselineClots() && rt.localBaselineClots().isEmpty(), "empty baseline pinned");
            long ep1 = rt.packEpoch();
            check(ep1 == 1L, "packEpoch bumped to 1");

            // All 4 BMOD/BWIN/BMAC/BLNX fourccs enforce ABI and sdkSchemaHash.
            java.io.PrintStream prevErr = System.err;
            System.setErr(new java.io.PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            try {
                for (int fc : fourccs) {
                    Path badAbi = dir.resolve("bad-abi-" + Integer.toHexString(fc) + ".clot");
                    Files.write(badAbi, buildBmodClotWithFourcc(fc, HostAbi.MC_26_4_1, 3, VersionPolicy.SDK_SCHEMA_HASH, "0.3.3"));
                    checkEq(0, rt.mountClots(List.of(badAbi)), "bad ABI refused for fourcc 0x" + Integer.toHexString(fc));

                    Path badSdk = dir.resolve("bad-sdk-" + Integer.toHexString(fc) + ".clot");
                    Files.write(badSdk, buildBmodClotWithFourcc(fc, HostAbi.MC_26_4_1, 4, 0xDEAD_BEEF_CAFE_BABEL, "0.3.6"));
                    checkEq(0, rt.mountClots(List.of(badSdk)), "bad SDK hash refused for fourcc 0x" + Integer.toHexString(fc));

                    Path good = dir.resolve("good-" + Integer.toHexString(fc) + ".clot");
                    Files.write(good, buildBmodClotWithFourcc(fc, HostAbi.MC_26_4_1, 4, VersionPolicy.SDK_SCHEMA_HASH, "0.3.6"));
                    b.configs.remove("clot_path");
                    checkEq(1, rt.mountClots(List.of(good)), "valid clot accepted for fourcc 0x" + Integer.toHexString(fc));
                    check(!b.configs.containsKey("clot_path"), "post-init mountClots does not double-mount via clot_path");
                }

                // Corrupt/truncated .clot -> CLOT_MMET_READ_FAIL (fail closed).
                Path corrupt = dir.resolve("corrupt.clot");
                Files.write(corrupt, "not-a-clot".getBytes(StandardCharsets.US_ASCII));
                checkEq(0, rt.mountClots(List.of(corrupt)), "corrupt clot refused");
                check(rt.diagnostics().snapshot().stream().anyMatch(e -> "CLOT_MMET_READ_FAIL".equals(e.code())),
                    "CLOT_MMET_READ_FAIL recorded");

                // Missing MMET -> CLOT_MMET_MISSING (fail closed).
                Path noMmet = dir.resolve("no-mmet.clot");
                Files.write(noMmet, wrapBinAndOptionalMcntClot(null, buildMcnt(new String[] { "demo:x" })));
                checkEq(0, rt.mountClots(List.of(noMmet)), "missing MMET clot refused");
                check(rt.diagnostics().snapshot().stream().anyMatch(e -> "CLOT_MMET_MISSING".equals(e.code())),
                    "CLOT_MMET_MISSING recorded");

                // Malformed MMET (bad format version) -> CLOT_MMET_MISSING (fail closed).
                byte[] badMmetBin = buildMmetBinSection(HostAbi.MC_26_4_1, 0L);
                Xxh64.putLe32(badMmetBin, 36, 99);
                Path badMmet = dir.resolve("bad-mmet.clot");
                Files.write(badMmet, wrapBinAndOptionalMcntClot(badMmetBin, null));
                checkEq(0, rt.mountClots(List.of(badMmet)), "malformed MMET clot refused");

                // Malformed SECT_BIN_TABLES directory count -> CLOT_MMET_READ_FAIL (fail closed).
                byte[] badDir = new byte[16];
                Xxh64.putLe32(badDir, 0, 999);
                Path badDirClot = dir.resolve("bad-dir.clot");
                Files.write(badDirClot, wrapBinAndOptionalMcntClot(badDir, null));
                checkEq(0, rt.mountClots(List.of(badDirClot)), "malformed SECT_BIN_TABLES refused");

                // MMET offset overlapping SECT_BIN_TABLES header/directory -> CLOT_MMET_READ_FAIL (fail closed).
                byte[] overlapBin = buildMmetBinSection(HostAbi.MC_26_4_1, 0L);
                Xxh64.putLe32(overlapBin, 20, 16); // < 16 + 1 * 16 = 32
                Path overlapClot = dir.resolve("overlap-mmet.clot");
                Files.write(overlapClot, wrapBinAndOptionalMcntClot(overlapBin, null));
                checkEq(0, rt.mountClots(List.of(overlapClot)), "MMET overlapping BIN_TABLES directory refused");
            } finally {
                System.setErr(prevErr);
            }

            // Clearing *Defs + McntDefs.clearItemDefs() when remounting a pack with no MCNT.
            Path withMcnt = dir.resolve("with-mcnt.clot");
            Files.write(withMcnt, wrapBinAndOptionalMcntClot(
                buildMmetBinSection(HostAbi.MC_26_4_1, 0x1234L),
                buildMcnt(new String[] { "demo:widget" })
            ));
            checkEq(1, rt.mountClots(List.of(withMcnt)), "mounted MCNT clot");
            check(rt.ensureContentLoaded() && rt.itemDefs().length == 1, "MCNT item loaded");
            check(McntDefs.getItemDef(0) != null, "McntDefs.ITEM_DEFS populated");
            String digestWithReq = rt.getVirtualPack().serverDataDigestHex();
            check(!"00000000000000000000000000000000".equals(digestWithReq), "mountClots updates VirtualPackV2 digest");

            Path noMcnt = dir.resolve("no-mcnt.clot");
            Files.write(noMcnt, wrapBinAndOptionalMcntClot(buildMmetBinSection(HostAbi.MC_26_4_1, 0L), null));
            checkEq(1, rt.mountClots(List.of(noMcnt)), "mounted no-MCNT clot");
            check(!rt.ensureContentLoaded() && !rt.hasContentDefs(), "no-MCNT clears hasContentDefs");
            checkEq(0, rt.itemDefs().length, "no-MCNT clears itemDefs");
            checkEq(0, rt.blockDefs().length, "no-MCNT clears blockDefs");
            checkEq(0, rt.entityDefs().length, "no-MCNT clears entityDefs");
            checkEq(0, rt.effectDefs().length, "no-MCNT clears effectDefs");
            checkEq(0, rt.soundDefs().length, "no-MCNT clears soundDefs");
            checkEq(0, rt.creativeTabDefs().length, "no-MCNT clears creativeTabDefs");
            check(McntDefs.getItemDef(0) == null, "no-MCNT clears McntDefs.ITEM_DEFS");
            check(rt.localBaselineClots().isEmpty(), "baseline stayed empty across subsequent mounts");
            long epBefore = rt.packEpoch();
            checkEq(epBefore + 1L, rt.bumpPackEpoch(), "bumpPackEpoch is strictly monotonic");
            checkEq(epBefore + 1L, rt.packEpoch(), "packEpoch matches bumpPackEpoch");

            // Also test loadContentDefsFromMountedClots clearing pre-existing effects when no MCNT present.
            rt.loadContentDefs(buildMcntWithEffects(new String[] { "demo:glow" }, new long[] { Xxh64.hash("demo:glow") }));
            checkEq(1, rt.effectDefs().length, "effect loaded");
            rt.appendEffectDefs(new McntDefs.EffectDef[] {
                new McntDefs.EffectDef(1, "demo:dash", Xxh64.hash("demo:dash"), 0, 0,
                    0x112233FF, McntDefs.EFF_BENEFICIAL, false, 10, McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT)
            });
            rt.appendEffectDefs(null);
            rt.appendEffectDefs(new McntDefs.EffectDef[0]);
            checkEq(2, rt.effectDefs().length, "appendEffectDefs preserves existing slot and appends");
            checkEq("demo:glow", rt.effectDefs()[0].id, "appendEffectDefs keeps slot 0");
            checkEq("demo:dash", rt.effectDefs()[1].id, "appendEffectDefs places new effect at slot 1");
            rt.appendParticleDefs(new McntDefs.ParticleDef[] {
                new McntDefs.ParticleDef(0, "demo:spark", Xxh64.hash("demo:spark"),
                    0xFFFFFFFF, 0.2f, 0.0f, 20, 0, McntDefs.PART_FLAG_FULLBRIGHT)
            });
            rt.appendParticleDefs(null);
            checkEq(1, rt.particleDefs().length, "appendParticleDefs appends particle");
            checkEq("demo:spark", rt.particleDefs()[0].id(), "appendParticleDefs keeps id");
            boolean nullEffRejected = false;
            try {
                rt.appendEffectDefs(new McntDefs.EffectDef[] { null });
            } catch (NullPointerException expected) {
                nullEffRejected = true;
            }
            check(nullEffRejected && rt.effectDefs().length == 2, "appendEffectDefs rejects null entry atomically");
            boolean nullPrtRejected = false;
            try {
                rt.appendParticleDefs(new McntDefs.ParticleDef[] { null });
            } catch (NullPointerException expected) {
                nullPrtRejected = true;
            }
            check(nullPrtRejected && rt.particleDefs().length == 1, "appendParticleDefs rejects null entry atomically");
            rt.loadContentDefsFromMountedClots();
            checkEq(0, rt.effectDefs().length, "loadContentDefsFromMountedClots clears stale effectDefs when no MCNT");
            checkEq(0, rt.particleDefs().length, "loadContentDefsFromMountedClots clears stale particleDefs when no MCNT");

            // Non-empty baseline recorded on fresh runtime and kept immutable.
            HostCoreRuntime rtBase = new HostCoreRuntime(new MockBackend(), dir.resolve("game2"), HostAbi.MC_26_4_1, true, false, false);
            try {
                checkEq(1, rtBase.mountClots(List.of(withMcnt)), "rtBase initial mount");
                checkEq(List.of(withMcnt.toAbsolutePath()), rtBase.localBaselineClots(), "non-empty baseline recorded");
                rtBase.mountClots(List.of(noMcnt));
                checkEq(List.of(withMcnt.toAbsolutePath()), rtBase.localBaselineClots(), "non-empty baseline preserved");
            } finally {
                rtBase.shutdown();
            }

            // Reserved host channels blocked from mod registration/send/spoofing.
            for (String ch : List.of(PackSyncCodec.CHANNEL_PACK_SYNC, PackSyncCodec.CHANNEL_CFG_SYNC, PackSyncCodec.CHANNEL_XRAY, PackSyncCodec.CHANNEL_SCREEN)) {
                check(!rt.registerNetChannel(ch), "registerNetChannel blocks " + ch);
                check(!rt.isNetChannelAllowed(ch), "isNetChannelAllowed blocks " + ch);
                check(!rt.sendNetS2c(1L, ch, new byte[] { 1 }, 0, 1), "sendNetS2c blocks " + ch);
                check(!rt.decodeAndEnqueueRemotePayload(false, 1L, ch, new byte[] { 1 }), "decodeAndEnqueue blocks direct " + ch);
                byte[] spoofRaw = new byte[(int) HostAbi.PACKET_HEADER_BYTES + 1];
                HostCoreRuntime.putLe64(spoofRaw, 0, Xxh64.hash(ch));
                Xxh64.putLe32(spoofRaw, 12, 1);
                check(!rt.decodeAndEnqueueRemotePayload(false, 1L, McntDefs.CHANNEL_MARROW_RAW, spoofRaw),
                    "decodeAndEnqueue blocks marrow:raw spoof of " + ch);
            }

            // setControl / setControlBytes.
            checkThrowsIae(() -> rt.setControl("marrow.xray", "1"), "setControl rejects non-ctl key");
            checkThrowsIae(() -> rt.setControl("marrow.ctl.", "1"), "setControl rejects bare prefix");
            checkThrowsIae(() -> rt.setControlBytes("marrow.ctl.cfg.server_apply", new byte[HostCoreRuntime.MAX_CONTROL_BYTES + 1]),
                "setControlBytes rejects > 1 MiB");
            checkEq(0, rt.setControl("marrow.ctl.pack.swap_abort", ""), "setControl forwards");
            checkEq("", b.configs.get("marrow.ctl.pack.swap_abort"), "setControl value recorded");
            checkEq(0, rt.setControlBytes("marrow.ctl.cfg.server_apply", rawBin), "setControlBytes forwards");
            check(Arrays.equals(rawBin, b.configBytes.get("marrow.ctl.cfg.server_apply")), "setControlBytes raw bytes preserved");

            // session_state forwarding, dedup, mutual exclusion, reset on disconnect, and graceful unsupported.
            check(rt.publishSessionState(true, false), "session_state local_sp=1");
            checkEq("local_sp=1;remote=0", b.configs.get(HostCoreRuntime.CTL_SESSION_STATE), "session_state SP format");
            check(rt.isLocalSingleplayerSession() && !rt.isRemoteSession(), "session_state SP getters");
            int calls = b.setConfigCalls.get();
            check(rt.publishSessionState(true, false), "session_state dedup ok");
            checkEq(calls, b.setConfigCalls.get(), "session_state dedup skips setConfig");
            check(rt.publishSessionState(true, true), "session_state remote forces local_sp=0");
            checkEq("local_sp=0;remote=1", b.configs.get(HostCoreRuntime.CTL_SESSION_STATE), "session_state remote format");
            check(!rt.isLocalSingleplayerSession() && rt.isRemoteSession(), "session_state remote getters");
            rt.onDisconnect();
            checkEq("local_sp=0;remote=0", b.configs.get(HostCoreRuntime.CTL_SESSION_STATE), "onDisconnect clears session_state");
            b.rejectConfigKey = HostCoreRuntime.CTL_SESSION_STATE;
            b.rejectConfigRc = -2;
            check(!rt.publishSessionState(true, false), "unsupported session_state returns false without throwing");
            b.rejectConfigKey = null;
            check(rt.publishSessionState(true, false), "session_state retries cleanly after rejection clears");

            // Concurrent publishSessionState calls must serialize and keep Java state aligned with native.
            b.sessionStateMaxInFlight.set(0);
            CountDownLatch startGate = new CountDownLatch(1);
            CountDownLatch doneGate = new CountDownLatch(4);
            AtomicReference<Throwable> concErr = new AtomicReference<>();
            for (int t = 0; t < 4; t++) {
                final int tid = t;
                Thread th = new Thread(() -> {
                    try {
                        startGate.await();
                        for (int i = 0; i < 500; i++) {
                            int mode = (i + tid) % 3;
                            rt.publishSessionState(mode == 1, mode == 2);
                        }
                    } catch (Throwable ex) {
                        concErr.compareAndSet(null, ex);
                    } finally {
                        doneGate.countDown();
                    }
                }, "session-state-race-" + t);
                th.start();
            }
            startGate.countDown();
            check(doneGate.await(10, TimeUnit.SECONDS), "concurrent publishSessionState finished");
            check(concErr.get() == null, "concurrent publishSessionState threw nothing: " + concErr.get());
            check(b.sessionStateMaxInFlight.get() <= 1,
                "publishSessionState serialized native setConfig (maxInFlight=" + b.sessionStateMaxInFlight.get() + ")");
            String expectedLast = "local_sp=" + (rt.isLocalSingleplayerSession() ? '1' : '0')
                + ";remote=" + (rt.isRemoteSession() ? '1' : '0');
            checkEq(expectedLast, b.configs.get(HostCoreRuntime.CTL_SESSION_STATE),
                "publishedSessionState matches last native CTL_SESSION_STATE after race");
            check(rt.publishSessionState(true, false), "session_state set before shutdown");

            // VirtualPackV2.serverDataDigestHex() behavior.
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            String d0 = vp.serverDataDigestHex();
            checkEq("00000000000000000000000000000000", d0, "empty vpack digest");
            mountSingleVfsEntry(vp, 0, "data/demo/tags/item/a.json", "{\"values\":[]}");
            String d1 = vp.serverDataDigestHex();
            check(!d1.equals(d0), "data/ changes digest");
            check(d1 == vp.serverDataDigestHex(), "digest cached on IndexSnapshot");
            mountSingleVfsEntry(vp, 1, "assets/demo/lang/en_us.json", "{\"a\":\"b\"}");
            checkEq(d1, vp.serverDataDigestHex(), "assets/ does not change serverDataDigestHex");
            mountSingleVfsEntry(vp, 0, "data/demo/tags/item/a.json", "{\"values\":[\"minecraft:stone\"]}");
            check(!d1.equals(vp.serverDataDigestHex()), "modified data/ changes digest");
        } finally {
            rt.shutdown();
        }
        check(!rt.isLocalSingleplayerSession() && !rt.isRemoteSession(), "shutdown resets publishedSessionState");
        checkEq(-1, rt.setControl("marrow.ctl.pack.swap_abort", ""), "setControl after shutdown returns -1");
        checkEq(-1, rt.setControlBytes("marrow.ctl.cfg.server_apply", rawBin), "setControlBytes after shutdown returns -1");

        // 5. Immutable -Dmarrow.dev and -Dmarrow.dev.auto_confirm + host-only property blocking + older mock rc < 0.
        String prevDev = System.getProperty(HostCoreRuntime.PROP_DEV);
        String prevAuto = System.getProperty(HostCoreRuntime.PROP_DEV_AUTO_CONFIRM);
        try {
            System.setProperty(HostCoreRuntime.PROP_DEV, "true");
            System.setProperty(HostCoreRuntime.PROP_DEV_AUTO_CONFIRM, "1");
            MockBackend bDev = new MockBackend();
            HostCoreRuntime rtDev = new HostCoreRuntime(bDev, dir.resolve("dev-game"), HostAbi.MC_26_4_1, true, false, false);
            try {
                // Mutating system properties after construction must NOT affect rtDev.
                System.setProperty(HostCoreRuntime.PROP_DEV, "false");
                System.clearProperty(HostCoreRuntime.PROP_DEV_AUTO_CONFIRM);
                check(rtDev.isDevMode() && rtDev.isDevAutoConfirm(), "dev flags immutable after startup");
                check(rtDev.init(0L), "dev runtime init");
                checkEq("dev=1;auto_confirm=1", bDev.configs.get(HostCoreRuntime.CTL_DEV_FLAGS),
                    "forwarded dev_flags reflects startup values");
                int before = bDev.setConfigCalls.get();
                check(rtDev.publishDevFlags(), "publishDevFlags idempotent");
                checkEq(before, bDev.setConfigCalls.get(), "publishDevFlags sends only once");

                java.util.Properties props = new java.util.Properties();
                props.setProperty("marrow.dev", "true");
                props.setProperty("marrow.dev.auto_confirm", "true");
                props.setProperty("marrow.cli", dir.resolve("marrow.exe").toString());
                props.setProperty("marrow.registry", "https://marrowmc.com/registry/v1");
                props.setProperty("marrow.allow-source-mods", "false");
                props.setProperty("marrow.packsync.auto", "decline");
                props.setProperty("marrow.server.manifest", "manifest.json");
                props.setProperty("marrow.ctl.dev_flags", "dev=1;auto_confirm=1");
                java.io.PrintStream pe = System.err;
                ByteArrayOutputStream eb = new ByteArrayOutputStream();
                System.setErr(new java.io.PrintStream(eb, true, StandardCharsets.UTF_8));
                try {
                    rtDev.forwardSystemProperties(props);
                } finally {
                    System.setErr(pe);
                }
                String warnText = eb.toString(StandardCharsets.UTF_8);
                check(!bDev.configs.containsKey("dev") && !bDev.configs.containsKey("dev.auto_confirm")
                    && !bDev.configs.containsKey("ctl.dev_flags") && !bDev.configs.containsKey("cli"),
                    "host-only dev/ctl/cli props never forwarded");
                checkEq(1, countOccurrences(warnText, "IGNORED_PROPERTY"),
                    "only marrow.ctl.dev_flags triggers IGNORED_PROPERTY: " + warnText);
                check(warnText.contains("marrow.ctl.dev_flags"), "IGNORED_PROPERTY names marrow.ctl.dev_flags");
            } finally {
                rtDev.shutdown();
            }

            // 5b. -Dmarrow.allow-source-mods=true: strict parsing, default-off, immutable, no IGNORED_PROPERTY,
            //     never forwarded to backend, and fail-closed resolveBloodToolchain().
            check(HostCoreRuntime.parseStrictTrueProperty("true"), "strict true");
            check(HostCoreRuntime.parseStrictTrueProperty(" TRUE "), "strict TRUE trimmed");
            for (String bad : new String[] { null, "", "false", "1", "yes", "on", "true1" }) {
                check(!HostCoreRuntime.parseStrictTrueProperty(bad), "strict true rejects " + bad);
            }
            String prevAllowSrc = System.getProperty(HostCoreRuntime.PROP_ALLOW_SOURCE_MODS);
            try {
                System.clearProperty(HostCoreRuntime.PROP_ALLOW_SOURCE_MODS);
                HostCoreRuntime rtOff = new HostCoreRuntime(new MockBackend(), dir.resolve("src-off"), HostAbi.MC_26_4_1, true, false, false);
                try {
                    check(!rtOff.isAllowSourceMods(), "allow-source-mods default off");
                    System.setProperty(HostCoreRuntime.PROP_ALLOW_SOURCE_MODS, "true");
                    check(!rtOff.isAllowSourceMods(), "allow-source-mods cannot be enabled after startup");
                } finally {
                    rtOff.shutdown();
                }
                System.setProperty(HostCoreRuntime.PROP_ALLOW_SOURCE_MODS, "1");
                HostCoreRuntime rtOne = new HostCoreRuntime(new MockBackend(), dir.resolve("src-one"), HostAbi.MC_26_4_1, true, false, false);
                try {
                    check(!rtOne.isAllowSourceMods(), "allow-source-mods=1 stays off");
                } finally {
                    rtOne.shutdown();
                }
                System.setProperty(HostCoreRuntime.PROP_ALLOW_SOURCE_MODS, "true");
                MockBackend bSrc = new MockBackend();
                HostCoreRuntime rtOn = new HostCoreRuntime(bSrc, dir.resolve("src-on"), HostAbi.MC_26_4_1, true, false, false);
                try {
                    System.setProperty(HostCoreRuntime.PROP_ALLOW_SOURCE_MODS, "false");
                    check(rtOn.isAllowSourceMods(), "allow-source-mods=true immutable after startup");
                    java.util.Properties sp = new java.util.Properties();
                    sp.setProperty(HostCoreRuntime.PROP_ALLOW_SOURCE_MODS, "true");
                    rtOn.forwardSystemProperties(sp);
                    checkEq(0, countDiag(rtOn.diagnostics(), "IGNORED_PROPERTY"),
                        "marrow.allow-source-mods=true emits zero IGNORED_PROPERTY");
                    check(!bSrc.configs.containsKey("allow-source-mods")
                        && !bSrc.configs.containsKey("marrow.allow-source-mods"),
                        "marrow.allow-source-mods never forwarded to backend");
                } finally {
                    rtOn.shutdown();
                }
            } finally {
                if (prevAllowSrc == null) {
                    System.clearProperty(HostCoreRuntime.PROP_ALLOW_SOURCE_MODS);
                } else {
                    System.setProperty(HostCoreRuntime.PROP_ALLOW_SOURCE_MODS, prevAllowSrc);
                }
            }

            boolean isWin = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
            String bloodName = isWin ? "blood.exe" : "blood";
            Path gd = Files.createDirectories(dir.resolve("blood-gd"));
            Path tcBin = Files.createDirectories(dir.resolve("blood-tc"));
            Path goodBlood = Files.writeString(tcBin.resolve(bloodName), "fake-blood");
            goodBlood.toFile().setExecutable(true);
            Path emptyBlood = Files.writeString(tcBin.resolve("empty-" + bloodName), "");
            emptyBlood.toFile().setExecutable(true);
            Path insideGd = Files.writeString(gd.resolve(bloodName), "evil-blood");
            insideGd.toFile().setExecutable(true);
            check(HostCoreRuntime.resolveBloodToolchain(null, null, "", null, null, gd, isWin) == null,
                "resolveBloodToolchain returns null when absent");
            checkEq(goodBlood.toAbsolutePath().normalize(),
                HostCoreRuntime.resolveBloodToolchain(goodBlood.toString(), null, "", null, null, gd, isWin),
                "resolveBloodToolchain finds MARROW_BLOOD");
            check(HostCoreRuntime.resolveBloodToolchain(tcBin.resolve("missing").toString(), null, tcBin.toString(), null, null, gd, isWin) == null,
                "invalid MARROW_BLOOD fails closed without PATH fallback");
            check(HostCoreRuntime.resolveBloodToolchain("relative/" + bloodName, null, tcBin.toString(), null, null, gd, isWin) == null,
                "relative MARROW_BLOOD rejected");
            check(HostCoreRuntime.resolveBloodToolchain(emptyBlood.toString(), null, tcBin.toString(), null, null, gd, isWin) == null,
                "empty MARROW_BLOOD rejected");
            check(HostCoreRuntime.resolveBloodToolchain(insideGd.toString(), null, tcBin.toString(), null, null, gd, isWin) == null,
                "MARROW_BLOOD inside gameDir rejected");
            String sep = isWin ? ";" : ":";
            checkEq(goodBlood.toAbsolutePath().normalize(),
                HostCoreRuntime.resolveBloodToolchain(null, null, "." + sep + gd + sep + tcBin, null, null, gd, isWin),
                "resolveBloodToolchain skips relative and gameDir PATH entries");

            // Older mock rejecting marrow.ctl.dev_flags does not fail init().
            System.clearProperty(HostCoreRuntime.PROP_DEV);
            System.clearProperty(HostCoreRuntime.PROP_DEV_AUTO_CONFIRM);
            MockBackend bOld = new MockBackend();
            bOld.rejectConfigKey = HostCoreRuntime.CTL_DEV_FLAGS;
            bOld.rejectConfigRc = -2;
            HostCoreRuntime rtOld = new HostCoreRuntime(bOld, dir.resolve("old-game"), HostAbi.MC_26_4_1, true, false, true);
            try {
                System.setProperty(HostCoreRuntime.PROP_DEV, "true");
                check(!rtOld.isDevMode(), "false dev flag cannot be flipped true after startup");
                check(rtOld.init(0L), "init succeeds when older mock rejects dev_flags");
                check(rtOld.publishSessionState(true, true), "dedicated server accepts session_state");
                checkEq("local_sp=0;remote=0", bOld.configs.get(HostCoreRuntime.CTL_SESSION_STATE),
                    "dedicated server forces local_sp=0;remote=0");
            } finally {
                rtOld.shutdown();
            }
        } finally {
            if (prevDev != null) System.setProperty(HostCoreRuntime.PROP_DEV, prevDev);
            else System.clearProperty(HostCoreRuntime.PROP_DEV);
            if (prevAuto != null) System.setProperty(HostCoreRuntime.PROP_DEV_AUTO_CONFIRM, prevAuto);
            else System.clearProperty(HostCoreRuntime.PROP_DEV_AUTO_CONFIRM);
        }

        // 6. resolveMarrowCli: -Dmarrow.cli -> <dllDir>/marrow(.exe) -> <dllDir>/../bin/marrow(.exe) -> null.
        Path cliRoot = Files.createDirectories(dir.resolve("cli-root"));
        Path libDir = Files.createDirectories(cliRoot.resolve("lib"));
        Path binDir = Files.createDirectories(cliRoot.resolve("bin"));
        Path gameDir = Files.createDirectories(dir.resolve("cli-game"));
        Path dll = Files.writeString(libDir.resolve("marrow.dll"), "dll");
        Path gameDecoyWin = Files.writeString(gameDir.resolve("marrow.exe"), "decoy");
        Path gameDecoyUnix = Files.writeString(gameDir.resolve("marrow"), "decoy");
        gameDecoyWin.toFile().setExecutable(true);
        gameDecoyUnix.toFile().setExecutable(true);

        check(HostCoreRuntime.resolveMarrowCli(null, null, true) == null, "CLI null when no prop and no dll");
        check(HostCoreRuntime.resolveMarrowCli(null, dll, true) == null, "CLI null when absent (never PATH/gameDir)");
        check(HostCoreRuntime.resolveMarrowCli(null, dll, false) == null, "CLI unix null when absent");

        // ../bin candidate.
        Path binWin = Files.writeString(binDir.resolve("marrow.exe"), "bin");
        Path binUnix = Files.writeString(binDir.resolve("marrow"), "bin");
        binUnix.toFile().setExecutable(true);
        checkEq(binWin.toAbsolutePath().normalize(), HostCoreRuntime.resolveMarrowCli(null, dll, true), "CLI ../bin win");
        checkEq(binUnix.toAbsolutePath().normalize(), HostCoreRuntime.resolveMarrowCli(null, dll, false), "CLI ../bin unix");

        // Sibling beats ../bin.
        Path sibWin = Files.writeString(libDir.resolve("marrow.exe"), "sib");
        Path sibUnix = Files.writeString(libDir.resolve("marrow"), "sib");
        sibUnix.toFile().setExecutable(true);
        checkEq(sibWin.toAbsolutePath().normalize(), HostCoreRuntime.resolveMarrowCli(null, dll, true), "CLI sibling win");
        checkEq(sibUnix.toAbsolutePath().normalize(), HostCoreRuntime.resolveMarrowCli(null, dll, false), "CLI sibling unix");

        // Explicit -Dmarrow.cli beats sibling; missing, directory, or relative fails closed (no fallback!).
        Path explicit = Files.writeString(dir.resolve("custom-marrow.exe"), "exp");
        explicit.toFile().setExecutable(true);
        checkEq(explicit.toAbsolutePath().normalize(),
            HostCoreRuntime.resolveMarrowCli(explicit.toAbsolutePath().toString(), dll, true), "CLI explicit wins");
        check(HostCoreRuntime.resolveMarrowCli(dir.resolve("missing.exe").toAbsolutePath().toString(), dll, true) == null,
            "CLI explicit missing fails closed");
        check(HostCoreRuntime.resolveMarrowCli(libDir.toAbsolutePath().toString(), dll, true) == null,
            "CLI explicit directory fails closed");
        check(HostCoreRuntime.resolveMarrowCli("marrow.exe", dll, true) == null,
            "CLI explicit relative path fails closed");

        // Instance resolveMarrowCli ignores gameDir decoy.
        String prevCli = System.getProperty(HostCoreRuntime.PROP_CLI);
        System.clearProperty(HostCoreRuntime.PROP_CLI);
        HostCoreRuntime rtCli = new HostCoreRuntime(new MockBackend(), gameDir, HostAbi.MC_26_4_1, true, false, false);
        try {
            check(rtCli.resolveMarrowCli() == null, "instance resolveMarrowCli ignores gameDir decoy");
            rtCli.setNativeLibraryPath(dll);
            Path resolved = rtCli.resolveMarrowCli();
            check(resolved != null && resolved.getParent().equals(libDir.toAbsolutePath().normalize()),
                "instance resolveMarrowCli finds sibling of bound native library");
        } finally {
            rtCli.shutdown();
            if (prevCli != null) System.setProperty(HostCoreRuntime.PROP_CLI, prevCli);
        }
    }

    private static final class FfmClotSpanStub {
        volatile byte[] nextSpans;
        volatile long nextQueryRc = -1L;
        volatile Runnable onMmap;
        volatile Runnable onSetCfg;
        volatile Runnable onShutdown;

        static int abi() { return HostAbi.ABI_VERSION; }
        static int dispatch(long f, long h) { return 0; }
        static int poll(long f) { return 0; }
        static int lastTrap() { return 0; }

        void shutdown() {
            Runnable r = onShutdown;
            if (r != null) r.run();
        }

        long mmap(long slot, long p, long len) {
            Runnable r = onMmap;
            if (r != null) r.run();
            return 4096L;
        }

        int setCfg(long flags, long p1, long l1, long p2, long l2) {
            Runnable r = onSetCfg;
            if (r != null) r.run();
            return 0;
        }

        @SuppressWarnings("restricted")
        long query(long kind, long arg, long outAddr, long outCap) {
            if (kind != HostCoreRuntime.QUERY_CLOT_SLOT_SPANS) {
                return -1L;
            }
            byte[] payload = nextSpans;
            if (payload == null) {
                return nextQueryRc;
            }
            if (outAddr != 0L && outCap >= payload.length) {
                java.lang.foreign.MemorySegment dst =
                    java.lang.foreign.MemorySegment.ofAddress(outAddr).reinterpret(outCap);
                java.lang.foreign.MemorySegment.copy(
                    payload, 0, dst, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, payload.length
                );
            }
            return payload.length;
        }
    }

    private static byte[] encodeClotSlotSpans(
        long gen, long vfsAddr, long vfsLen, long vfsElems,
        long arenaAddr, long arenaLen, long mcntAddr, long mcntLen, byte[] digest
    ) {
        ByteBuffer bb = ByteBuffer.allocate(HostCoreRuntime.CLOT_SLOT_SPANS_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bb.putLong(0, gen);
        bb.putLong(8, vfsAddr);
        bb.putLong(16, vfsLen);
        bb.putLong(24, vfsElems);
        bb.putLong(32, arenaAddr);
        bb.putLong(40, arenaLen);
        bb.putLong(48, mcntAddr);
        bb.putLong(56, mcntLen);
        if (digest != null) {
            bb.position(64);
            bb.put(digest, 0, Blake3.DIGEST_LEN);
        }
        return bb.array();
    }

    private static byte[] buildSingleAssetClotWithMmet(String key, byte[] payload, byte[] mcnt, int[] outOffsets)
        throws IOException {
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream arenaOut = new ByteArrayOutputStream();
        int pOff = arenaOut.size();
        arenaOut.write(keyBytes);
        int dOff = arenaOut.size();
        arenaOut.write(payload);
        pad64(arenaOut);
        byte[] arena = arenaOut.toByteArray();

        byte[] vfs = new byte[VirtualPackV2.ASSET_ENTRY_STRIDE];
        HostCoreRuntime.putLe64(vfs, 0, Xxh64.hash(keyBytes, 0, keyBytes.length, 0L));
        Xxh64.putLe32(vfs, 8, pOff);
        Xxh64.putLe32(vfs, 12, keyBytes.length);
        HostCoreRuntime.putLe64(vfs, 16, dOff);
        Xxh64.putLe32(vfs, 24, payload.length);

        byte[] binSec = buildMmetBinSection(HostAbi.MC_26_4_1, 0L);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int vfsOff = out.size();
        out.write(vfs);
        pad64(out);
        int binOff = out.size();
        out.write(binSec);
        pad64(out);
        int arenaOff = out.size();
        out.write(arena);
        pad64(out);
        int mcntOff = 0;
        if (mcnt != null) {
            mcntOff = out.size();
            out.write(mcnt);
            pad64(out);
        }
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        int sectCount = mcnt != null ? (HostCoreRuntime.SECT_CONTENT_DEFS + 1) : HostCoreRuntime.CLOT_MIN_SECTIONS;
        Xxh64.putLe32(img, 28, sectCount);

        int vBase = HostCoreRuntime.CLOT_HEADER_BYTES + VirtualPackV2.SECT_ASSET_VFS * 16;
        Xxh64.putLe32(img, vBase, vfsOff >>> 6);
        Xxh64.putLe32(img, vBase + 4, 1);
        HostCoreRuntime.putLe64(img, vBase + 8, vfs.length);

        int bBase = HostCoreRuntime.CLOT_HEADER_BYTES + HostCoreRuntime.SECT_BIN_TABLES * 16;
        Xxh64.putLe32(img, bBase, binOff >>> 6);
        Xxh64.putLe32(img, bBase + 4, 1);
        HostCoreRuntime.putLe64(img, bBase + 8, binSec.length);

        int aBase = HostCoreRuntime.CLOT_HEADER_BYTES + VirtualPackV2.SECT_DATA_ARENA * 16;
        Xxh64.putLe32(img, aBase, arenaOff >>> 6);
        Xxh64.putLe32(img, aBase + 4, arena.length);
        HostCoreRuntime.putLe64(img, aBase + 8, arena.length);

        if (mcnt != null) {
            int mBase = HostCoreRuntime.CLOT_HEADER_BYTES + HostCoreRuntime.SECT_CONTENT_DEFS * 16;
            Xxh64.putLe32(img, mBase, mcntOff >>> 6);
            Xxh64.putLe32(img, mBase + 4, 1);
            HostCoreRuntime.putLe64(img, mBase + 8, mcnt.length);
        }
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        if (outOffsets != null) {
            outOffsets[0] = vfsOff;
            outOffsets[1] = vfs.length;
            outOffsets[2] = arenaOff;
            outOffsets[3] = arena.length;
        }
        return img;
    }

    private static void testIssue477PlayerMirrorCapAndDiagWiring(Path tmp) throws Exception {
        checkEq(16L * 1024L * 1024L, HostCoreRuntime.ENTITY_MIRROR_RING_CAPACITY,
            "i477: ENTITY_MIRROR_RING_CAPACITY is 16 MiB");
        MockBackend be = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(be, tmp.resolve("i477-srv"), HostAbi.MC_26_4_1, true, false, true);
        check(rt.init(0L), "i477: init");
        try {
            PlayerInvSync inv = rt.playerInvSync();
            checkEq(PlayerInvSync.DEFAULT_PLAYER_CAP, inv.capacity(), "i477: starts at DEFAULT_PLAYER_CAP");
            for (int i = 1; i <= PlayerInvSync.MAX_PLAYERS; i++) {
                check(inv.registerPlayer((1L << 32) | i), "i477: register " + i);
            }
            check(!inv.registerPlayer((1L << 32) | (PlayerInvSync.MAX_PLAYERS + 1L)), "i477: reject 1025th");
            check(!inv.registerPlayer((1L << 32) | (PlayerInvSync.MAX_PLAYERS + 2L)), "i477: reject 1026th");
            int fullWarns = 0;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if (PlayerInvSync.DIAG_PLAYER_MIRROR_FULL.equals(e.code())
                    && e.severity() == HostDiagRing.Severity.WARN) {
                    fullWarns++;
                }
            }
            checkEq(1, fullWarns, "i477: HostCoreRuntime wires edge-triggered PLAYER_MIRROR_FULL WARN");

            // One tick with 120,000 entities of 136 bytes fits without dropping.
            byte[] batch = new byte[16 + 480 * 136];
            for (int i = 0; i < 250; i++) {
                check(rt.publishEntityMirrorBatch(batch, 0, batch.length), "i477: publish batch " + i + " of 480 entities");
            }
        } finally {
            rt.shutdown();
        }
    }

    private static void testIssue410ZeroCopyClotMountAndShutdownOrder(Path tmp) throws Exception {
        checkEq(32L, HostCoreRuntime.QUERY_CLOT_SLOT_SPANS, "i410: QUERY_CLOT_SLOT_SPANS == 32");
        checkEq(96, HostCoreRuntime.CLOT_SLOT_SPANS_BYTES, "i410: CLOT_SLOT_SPANS_BYTES == 96");

        checkEq(0, HostCoreRuntime.parseClotPathConfigSlot("clot_path"), "i410: parse clot_path");
        checkEq(1, HostCoreRuntime.parseClotPathConfigSlot("clot_path.1"), "i410: parse clot_path.1");
        checkEq(255, HostCoreRuntime.parseClotPathConfigSlot("clot_path_255"), "i410: parse clot_path_255");
        checkEq(256, HostCoreRuntime.parseClotPathConfigSlot("clot_path.256"), "i478: parse clot_path.256");
        checkEq(1023, HostCoreRuntime.parseClotPathConfigSlot("clot_path_1023"), "i478: parse clot_path_1023");
        checkEq(-1, HostCoreRuntime.parseClotPathConfigSlot("clot_path.0"), "i410: reject clot_path.0");
        checkEq(-1, HostCoreRuntime.parseClotPathConfigSlot("clot_path.01"), "i410: reject clot_path.01");
        checkEq(-1, HostCoreRuntime.parseClotPathConfigSlot("clot_path.1024"), "i478: reject clot_path.1024");
        checkEq(-1, HostCoreRuntime.parseClotPathConfigSlot("clot_path.10000"), "i478: reject clot_path.10000");
        checkEq(-1, HostCoreRuntime.parseClotPathConfigSlot("clot_path."), "i410: reject clot_path.");
        checkEq(-1, HostCoreRuntime.parseClotPathConfigSlot("clot_path_abc"), "i410: reject clot_path_abc");
        checkEq(-1, HostCoreRuntime.parseClotPathConfigSlot("other"), "i410: reject other");

        Path dir = Files.createDirectories(tmp.resolve("issue-410"));
        int[] offs = new int[4];
        byte[] payload = "zero-copy-hello".getBytes(StandardCharsets.UTF_8);
        byte[] clotBytes = buildSingleAssetClotWithMmet("assets/zc/hello.txt", payload, null, offs);
        byte[] digest = Arrays.copyOfRange(clotBytes, 32, 64);
        Path clotFile = dir.resolve("valid.clot");
        Files.write(clotFile, clotBytes);

        byte[] tampered = clotBytes.clone();
        tampered[tampered.length - 1] ^= 0x01;
        Path tamperedFile = dir.resolve("tampered.clot");
        Files.write(tamperedFile, tampered);

        // 1. Default MockBackend (no native mmap spans, verifiesClotDigest == false):
        //    uses mountClotFile for valid .clot and still rejects tampered .clot via BLAKE3-256.
        MockBackend fallback = new MockBackend();
        HostCoreRuntime rtFb = new HostCoreRuntime(fallback, dir.resolve("game-fb"), HostAbi.MC_26_4_1, true, false, false);
        try {
            checkEq(1, rtFb.mountClots(List.of(clotFile)), "i410: mock fallback mounts valid clot");
            check(!rtFb.getVirtualPack().isSlotOffHeap(0), "i410: mock fallback uses heap mountClotFile");
            check(Arrays.equals(payload, rtFb.getVirtualPack().getResource(false, "zc", "hello.txt")),
                "i410: mock fallback serves asset");
            java.io.PrintStream prevErr = System.err;
            System.setErr(new java.io.PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            try {
                checkEq(0, rtFb.mountClots(List.of(tamperedFile)), "i410: mock fallback rejects tampered clot");
            } finally {
                System.setErr(prevErr);
            }
            check(rtFb.diagnostics().snapshot().stream().anyMatch(e -> "CLOT_MMET_READ_FAIL".equals(e.code())),
                "i410: tampered clot recorded CLOT_MMET_READ_FAIL");
        } finally {
            rtFb.shutdown();
        }

        // 2. Zero-copy MockBackend: verifies OffHeapSlot mount, no-MCNT skip without re-reading disk,
        //    remount/setConfig/shutdown ordering (view closed strictly before backend call), and TOCTOU reject.
        try (java.lang.foreign.Arena backing = java.lang.foreign.Arena.ofShared()) {
            java.lang.foreign.MemorySegment imgSeg = backing.allocate(clotBytes.length, 64L);
            java.lang.foreign.MemorySegment.copy(clotBytes, 0, imgSeg, java.lang.foreign.ValueLayout.JAVA_BYTE, 0L, clotBytes.length);

            List<String> events = new CopyOnWriteArrayList<>();
            AtomicInteger viewSeq = new AtomicInteger();
            AtomicReference<byte[]> viewDigest = new AtomicReference<>(digest);
            AtomicReference<java.lang.foreign.Arena> activeView = new AtomicReference<>();
            MockBackend zc = new MockBackend();
            zc.verifiesDigest = true;
            zc.clotViewSupplier = slot -> {
                int id = viewSeq.incrementAndGet();
                java.lang.foreign.Arena va = java.lang.foreign.Arena.ofShared();
                activeView.set(va);
                OffHeapRegion vfsReg = FfmNativeBackend.wrapReadOnly(imgSeg.address() + offs[0], offs[1], va);
                OffHeapRegion arenaReg = FfmNativeBackend.wrapReadOnly(imgSeg.address() + offs[2], offs[3], va);
                return new NativeBackend.ClotSlotView(id, vfsReg, 1L, arenaReg, null, viewDigest.get().clone(), () -> {
                    if (va.scope().isAlive()) {
                        va.close();
                    }
                    events.add("view-close-" + id);
                });
            };
            zc.onMmapClot = () -> events.add("mmap");
            zc.onSetConfig = () -> events.add("setcfg");
            HostCoreRuntime rt = new HostCoreRuntime(zc, dir.resolve("game-zc"), HostAbi.MC_26_4_1, true, false, false);
            AtomicInteger mountedAtShutdown = new AtomicInteger(-1);
            AtomicBoolean viewAliveAtShutdown = new AtomicBoolean(true);
            zc.onShutdown = () -> {
                mountedAtShutdown.set(rt.getVirtualPack().mountedSlotCount());
                java.lang.foreign.Arena cur = activeView.get();
                viewAliveAtShutdown.set(cur != null && cur.scope().isAlive());
                events.add("backend-shutdown");
            };

            Path deletable = dir.resolve("deletable.clot");
            Files.write(deletable, clotBytes);
            checkEq(1, rt.mountClots(List.of(deletable)), "i410: zero-copy mountClots returns 1");
            check(rt.getVirtualPack().isSlotOffHeap(0), "i410: zero-copy mountClots uses OffHeapSlot");
            // Remove the file on disk to prove neither getResource nor loadContentDefs re-reads it.
            Files.delete(deletable);
            check(Arrays.equals(payload, rt.getVirtualPack().getResource(false, "zc", "hello.txt")),
                "i410: zero-copy asset served from off-heap view");
            rt.loadContentDefsFromMountedClots();
            check(rt.diagnostics().snapshot().stream().noneMatch(e -> "CLOT_MCNT_READ_FAIL".equals(e.code())),
                "i410: no-MCNT native slot skips redundant disk read");

            // Remount closes view 1 before calling backend.mmapClot for view 2.
            events.clear();
            checkEq(1, rt.mountClots(List.of(clotFile)), "i410: remount succeeds");
            check(events.indexOf("view-close-1") >= 0 && events.indexOf("view-close-1") < events.indexOf("mmap"),
                "i410: previous view closed before mmapClot: " + events);

            // setConfig("clot_path", "") unmounts and closes view 2 before backend.setConfig.
            events.clear();
            rt.setConfig("clot_path", "");
            check(events.indexOf("view-close-2") >= 0 && events.indexOf("view-close-2") < events.indexOf("setcfg"),
                "i410: view closed before setConfig(clot_path): " + events);
            checkEq(0, rt.getVirtualPack().mountedSlotCount(), "i410: slot unmounted on setConfig(clot_path)");

            // TOCTOU digest mismatch closes view and rejects mount.
            byte[] wrongDigest = digest.clone();
            wrongDigest[0] ^= 0x7F;
            viewDigest.set(wrongDigest);
            java.io.PrintStream prevErr = System.err;
            System.setErr(new java.io.PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            try {
                checkEq(0, rt.mountClots(List.of(clotFile)), "i410: TOCTOU digest mismatch refused");
            } finally {
                System.setErr(prevErr);
            }
            check(!activeView.get().scope().isAlive(), "i410: mismatched view closed");
            check(rt.diagnostics().snapshot().stream().anyMatch(e -> "CLOT_MOUNT_FAIL".equals(e.code())),
                "i410: TOCTOU mismatch records CLOT_MOUNT_FAIL");

            // Mount again and verify shutdown closes view strictly before backend.shutdown().
            viewDigest.set(digest);
            checkEq(1, rt.mountClots(List.of(clotFile)), "i410: mount before shutdown");
            int lastId = viewSeq.get();
            events.clear();
            rt.shutdown();
            checkEq(0, mountedAtShutdown.get(), "i410: VirtualPackV2 empty inside backend.shutdown()");
            check(!viewAliveAtShutdown.get(), "i410: view Arena closed before backend.shutdown()");
            check(events.indexOf("view-close-" + lastId) >= 0
                && events.indexOf("view-close-" + lastId) < events.indexOf("backend-shutdown"),
                "i410: view closed before backend.shutdown(): " + events);

            // 3. FfmNativeBackend.openClotSlotView bounds validation + direct-call UAF guards.
            FfmClotSpanStub stub = new FfmClotSpanStub();
            java.lang.invoke.MethodHandles.Lookup lk = java.lang.invoke.MethodHandles.lookup();
            java.lang.invoke.MethodHandle mhSetCfg = lk.findVirtual(
                FfmClotSpanStub.class, "setCfg",
                java.lang.invoke.MethodType.methodType(int.class, long.class, long.class, long.class, long.class, long.class)
            ).bindTo(stub);
            FfmNativeBackend ffm = FfmNativeBackend.forTest(
                lk.findStatic(FfmClotSpanStub.class, "abi", java.lang.invoke.MethodType.methodType(int.class)),
                lk.findVirtual(FfmClotSpanStub.class, "shutdown", java.lang.invoke.MethodType.methodType(void.class)).bindTo(stub),
                lk.findStatic(FfmClotSpanStub.class, "dispatch", java.lang.invoke.MethodType.methodType(int.class, long.class, long.class)),
                lk.findStatic(FfmClotSpanStub.class, "poll", java.lang.invoke.MethodType.methodType(int.class, long.class)),
                lk.findVirtual(FfmClotSpanStub.class, "mmap", java.lang.invoke.MethodType.methodType(long.class, long.class, long.class, long.class)).bindTo(stub),
                mhSetCfg,
                lk.findVirtual(FfmClotSpanStub.class, "query", java.lang.invoke.MethodType.methodType(long.class, long.class, long.class, long.class, long.class)).bindTo(stub),
                mhSetCfg,
                lk.findStatic(FfmClotSpanStub.class, "lastTrap", java.lang.invoke.MethodType.methodType(int.class))
            );
            check(ffm.verifiesClotDigest(), "i410: FfmNativeBackend verifiesClotDigest");
            stub.nextSpans = null;
            stub.nextQueryRc = -1L;
            check(ffm.openClotSlotView(0) == null, "i410: unsupported query returns null");
            stub.nextQueryRc = 0L;
            check(ffm.openClotSlotView(0) == null, "i410: unmounted query returns null");

            long va = imgSeg.address() + offs[0];
            long aa = imgSeg.address() + offs[2];
            byte[][] badPayloads = {
                new byte[64],
                encodeClotSlotSpans(0L, va, 32L, 1L, aa, offs[3], 0L, 0L, digest),
                encodeClotSlotSpans(1L, 0L, 32L, 1L, aa, offs[3], 0L, 0L, digest),
                encodeClotSlotSpans(1L, va, 0L, 0L, 0L, 0L, 0L, 0L, digest),
                encodeClotSlotSpans(1L, va, 32L, 2L, aa, offs[3], 0L, 0L, digest),
                encodeClotSlotSpans(1L, va, VirtualPackV2.MAX_SECTION_BYTES + 32L, (VirtualPackV2.MAX_SECTION_BYTES / 32L) + 1L, aa, offs[3], 0L, 0L, digest),
                encodeClotSlotSpans(1L, va, 32L, 1L, 0L, 0L, 0L, 0L, digest),
                encodeClotSlotSpans(1L, va, 32L, 1L, aa, VirtualPackV2.MAX_ARENA_LOAD_BYTES + 64L, 0L, 0L, digest),
                encodeClotSlotSpans(1L, -16L, 32L, 1L, aa, offs[3], 0L, 0L, digest),
            };
            for (int i = 0; i < badPayloads.length; i++) {
                stub.nextSpans = badPayloads[i];
                boolean threw = false;
                try {
                    ffm.openClotSlotView(0);
                } catch (IllegalArgumentException expected) {
                    threw = true;
                }
                check(threw, "i410: FfmNativeBackend rejects malformed span descriptor #" + i);
            }

            // Direct mmapClot, setConfig(clot_path.1), and shutdown close open views before downcall.
            stub.nextSpans = encodeClotSlotSpans(7L, va, offs[1], 1L, aa, offs[3], 0L, 0L, digest);
            NativeBackend.ClotSlotView fv0 = ffm.openClotSlotView(0);
            NativeBackend.ClotSlotView fv1 = ffm.openClotSlotView(1);
            NativeBackend.ClotSlotView fv2 = ffm.openClotSlotView(2);
            check(fv0 != null && !fv0.assetVfs().isClosed(), "i410: fv0 open");
            AtomicBoolean fv0ClosedInMmap = new AtomicBoolean();
            stub.onMmap = () -> fv0ClosedInMmap.set(fv0.assetVfs().isClosed());
            ffm.mmapClot(0L, "next.clot");
            check(fv0ClosedInMmap.get(), "i410: ffm.mmapClot closes slot 0 view before downcall");
            check(!fv1.assetVfs().isClosed(), "i410: slot 1 view untouched by slot 0 mmapClot");

            AtomicBoolean fv1ClosedInCfg = new AtomicBoolean();
            stub.onSetCfg = () -> fv1ClosedInCfg.set(fv1.assetVfs().isClosed());
            ffm.setConfig(0L, "clot_path.1", "");
            check(fv1ClosedInCfg.get(), "i410: ffm.setConfig(clot_path.1) closes slot 1 view before downcall");
            check(!fv2.assetVfs().isClosed(), "i410: slot 2 view untouched by clot_path.1");

            AtomicBoolean fv2ClosedInShutdown = new AtomicBoolean();
            stub.onShutdown = () -> fv2ClosedInShutdown.set(fv2.assetVfs().isClosed());
            ffm.shutdown();
            check(fv2ClosedInShutdown.get(), "i410: ffm.shutdown closes slot 2 view before downcall");
            fv0.close();
            fv1.close();
            fv2.close();
        }

        // 4. Optional real marrow.dll/.so/.dylib FFM smoke test when MARROW_TEST_RT_LIB is provided.
        String rtLib = System.getenv("MARROW_TEST_RT_LIB");
        if (rtLib != null && !rtLib.isBlank() && Files.isRegularFile(Path.of(rtLib.trim()))) {
            byte[] mcnt = buildMcnt(new String[] { "zc:widget" });
            byte[] realClot = buildSingleAssetClotWithMmet("assets/zc/models/block/widget.json",
                "{\"parent\":\"minecraft:block/cube_all\"}".getBytes(StandardCharsets.UTF_8), mcnt, null);
            Path realFile = dir.resolve("real.clot");
            Files.write(realFile, realClot);
            NativeBackend real = NativeBackend.create();
            check(real.bind(Path.of(rtLib.trim()).toAbsolutePath().toString()), "i410-real: bind runtime lib");
            HostCoreRuntime rtReal = new HostCoreRuntime(real, dir.resolve("game-real"), HostAbi.MC_26_4_1, true, false, false);
            try {
                rtReal.verifyNativeAbi();
                checkEq(1, rtReal.mountClots(List.of(realFile)), "i410-real: mountClots succeeds");
                check(rtReal.getVirtualPack().isSlotOffHeap(0), "i410-real: mounted zero-copy OffHeapSlot");
                check(rtReal.getVirtualPack().getResource(false, "zc", "models/block/widget.json") != null,
                    "i410-real: asset served from native mmap");
                check(rtReal.getVirtualPack().getResource(false, "zc", "items/widget.json") != null,
                    "i410-real: MCNT decoded from native mmap span");
                java.io.PrintStream prevErr = System.err;
                System.setErr(new java.io.PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
                try {
                    checkEq(0, rtReal.mountClots(List.of(tamperedFile)), "i410-real: native rejects tampered clot");
                } finally {
                    System.setErr(prevErr);
                }
                checkEq(1, rtReal.mountClots(List.of(realFile)), "i410-real: remount after reject succeeds");
            } finally {
                rtReal.shutdown();
            }
            check(rtReal.getVirtualPack().getResource(false, "zc", "models/block/widget.json") == null,
                "i410-real: getResource null after shutdown");
            System.out.println("[HostCoreRuntimeTest] i410 real native FFM smoke PASS");
        }
    }

    private static void testIssue411ConcurrentServerTickAndChunkGenDoNotStallClient(Path tmp) throws Exception {
        Path dir = tmp.resolve("i411");
        Files.createDirectories(dir);

        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_SERVER_TICK
            | HostAbi.HOOK_CHUNK_GEN
            | HostAbi.HOOK_FRAME_BEGIN
            | HostAbi.HOOK_HUD_2D
            | HostAbi.HOOK_CLIENT_TICK;
        HostCoreRuntime rt = new HostCoreRuntime(b, dir.resolve("sp"), HostAbi.MC_26_4_1, true, false, false);
        try {
            check(rt.init(0L), "i411: init");
            // Allocate ChunkIngestRing and advertise CAP_WORLD_READ so dispatchCore exercises
            // the shared chunk-ingest consumer lock on both server and client hooks.
            OffHeapRegion ring = rt.initChunkIngestRing(65_536L);
            check(ring != null && ring.address() != 0L, "i411: chunkIngestRing allocated");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
            rt.syncHooksMask();
            rt.setClientDimension(0);

            // 1. Slow HOOK_SERVER_TICK must NOT stall onFrameBegin, onHud2d, or onClientTick,
            //    while exclusive Java-side resetChunkIngestRing (write lock) MUST wait.
            final CountDownLatch srvEntered = new CountDownLatch(1);
            final CountDownLatch releaseSrv = new CountDownLatch(1);
            final AtomicBoolean srvDone = new AtomicBoolean(false);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            b.onDispatchHook = (frameAddr, hookBit) -> {
                if (hookBit == HostAbi.HOOK_SERVER_TICK) {
                    srvEntered.countDown();
                    try {
                        if (!releaseSrv.await(10, TimeUnit.SECONDS)) {
                            err.compareAndSet(null, new AssertionError("i411: timed out waiting to release server tick"));
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        err.compareAndSet(null, ie);
                    }
                }
                return 0L;
            };

            Thread srvThread = new Thread(() -> {
                try {
                    rt.onServerTick();
                } catch (Throwable t) {
                    err.compareAndSet(null, t);
                } finally {
                    srvDone.set(true);
                }
            }, "i411-srv-tick");
            srvThread.start();
            check(srvEntered.await(5, TimeUnit.SECONDS), "i411: server entered HOOK_SERVER_TICK");

            final CountDownLatch cliDone = new CountDownLatch(1);
            final AtomicBoolean cliFinishedWhileSrvActive = new AtomicBoolean(false);
            Thread cliThread = new Thread(() -> {
                try {
                    rt.onFrameBegin();
                    rt.onHud2d(0.5f);
                    rt.onClientTick();
                    cliFinishedWhileSrvActive.set(!srvDone.get() && releaseSrv.getCount() == 1L);
                } catch (Throwable t) {
                    err.compareAndSet(null, t);
                } finally {
                    cliDone.countDown();
                }
            }, "i411-cli-frame");
            cliThread.start();
            boolean cliOk = cliDone.await(5, TimeUnit.SECONDS);
            check(cliOk, "i411: client frame+hud+tick completed without waiting for HOOK_SERVER_TICK");
            check(cliFinishedWhileSrvActive.get(), "i411: client finished while HOOK_SERVER_TICK was still active");

            // Exclusive Java-side consumer (resetChunkIngestRing) must block until HOOK_SERVER_TICK exits.
            final AtomicBoolean resetRanEarly = new AtomicBoolean(false);
            final CountDownLatch resetDone = new CountDownLatch(1);
            Thread resetThread = new Thread(() -> {
                try {
                    rt.resetChunkIngestRing();
                    resetRanEarly.set(releaseSrv.getCount() == 1L);
                } catch (Throwable t) {
                    err.compareAndSet(null, t);
                } finally {
                    resetDone.countDown();
                }
            }, "i411-ingest-reset");
            resetThread.start();
            long waitDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(250);
            while (resetThread.getState() != Thread.State.WAITING && System.nanoTime() < waitDeadline) {
                Thread.yield();
            }
            check(resetDone.getCount() == 1L, "i411: resetChunkIngestRing blocked during active HOOK_SERVER_TICK");
            releaseSrv.countDown();
            srvThread.join(5000L);
            check(resetDone.await(5, TimeUnit.SECONDS), "i411: resetChunkIngestRing finished after server tick");
            check(!resetRanEarly.get(), "i411: resetChunkIngestRing waited for HOOK_SERVER_TICK exit");
            check(err.get() == null, "i411: phase 1 no errors: " + err.get());

            // 2. Slow integrated-SP dispatchChunkGen uses a dedicated snapshot HostFrame so it does NOT
            //    hold eventContextLock or clobber client HF_DIMENSION_ID / HF_COMBAT_LOOT_POS64.
            final CountDownLatch cgEntered = new CountDownLatch(1);
            final CountDownLatch releaseCg = new CountDownLatch(1);
            final AtomicInteger cgSeenDim = new AtomicInteger(999);
            final long[] cgSeenPos = new long[1];
            final AtomicBoolean cgUsedSnapshot = new AtomicBoolean(false);
            final AtomicInteger cliFbDim = new AtomicInteger(999);
            final AtomicInteger cliHudDim = new AtomicInteger(999);
            final long primaryAddr = rt.hostFrame().address();
            rt.hostFrame().putLong(HostAbi.HF_COMBAT_LOOT_POS64, 0x1234_5678_9ABC_DEF0L);
            b.onDispatchHook = (frameAddr, hookBit) -> {
                HeapRegion r = b.regionAt(frameAddr);
                if (hookBit == HostAbi.HOOK_CHUNK_GEN) {
                    cgUsedSnapshot.set(frameAddr != primaryAddr);
                    cgSeenDim.set(r.getInt(HostAbi.HF_DIMENSION_ID));
                    cgSeenPos[0] = r.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                    cgEntered.countDown();
                    try {
                        if (!releaseCg.await(10, TimeUnit.SECONDS)) {
                            err.compareAndSet(null, new AssertionError("i411: timed out waiting to release chunkgen"));
                        }
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        err.compareAndSet(null, ie);
                    }
                } else if (hookBit == HostAbi.HOOK_FRAME_BEGIN) {
                    cliFbDim.set(r.getInt(HostAbi.HF_DIMENSION_ID));
                } else if (hookBit == HostAbi.HOOK_HUD_2D) {
                    cliHudDim.set(r.getInt(HostAbi.HF_DIMENSION_ID));
                }
                return 0L;
            };
            Thread cgThread = new Thread(() -> {
                try {
                    rt.dispatchChunkGen(-1, -3, 7);
                } catch (Throwable t) {
                    err.compareAndSet(null, t);
                }
            }, "i411-chunk-gen");
            cgThread.start();
            check(cgEntered.await(5, TimeUnit.SECONDS), "i411: server entered HOOK_CHUNK_GEN");

            final CountDownLatch cliCgDone = new CountDownLatch(1);
            Thread cliCgThread = new Thread(() -> {
                try {
                    rt.onFrameBegin();
                    rt.onHud2d(0.25f);
                } catch (Throwable t) {
                    err.compareAndSet(null, t);
                } finally {
                    cliCgDone.countDown();
                }
            }, "i411-cli-during-cg");
            cliCgThread.start();
            boolean cliCgOk = cliCgDone.await(5, TimeUnit.SECONDS);
            releaseCg.countDown();
            cgThread.join(5000L);
            check(cliCgOk, "i411: client frame+hud completed while HOOK_CHUNK_GEN was active");
            check(cgUsedSnapshot.get(), "i411: integrated-SP dispatchChunkGen used snapshot HostFrame");
            checkEq(-1, cgSeenDim.get(), "i411: HOOK_CHUNK_GEN saw dim -1");
            long wantPos = (-3 & 0xFFFF_FFFFL) | ((7 & 0xFFFF_FFFFL) << 32);
            checkEq(wantPos, cgSeenPos[0], "i411: HOOK_CHUNK_GEN saw packed (-3, 7)");
            checkEq(0, cliFbDim.get(), "i411: HOOK_FRAME_BEGIN saw client dim 0");
            checkEq(0, cliHudDim.get(), "i411: HOOK_HUD_2D saw client dim 0");
            checkEq(0x1234_5678_9ABC_DEF0L, rt.hostFrame().getLong(HostAbi.HF_COMBAT_LOOT_POS64),
                "i411: primary HF_COMBAT_LOOT_POS64 untouched by snapshot dispatchChunkGen");
            check(err.get() == null, "i411: phase 2 no errors: " + err.get());

            // 3. 120-iteration concurrent stress of server tick + chunk gen vs client frame + hud + tick.
            final AtomicInteger dimBleeds = new AtomicInteger(0);
            b.onDispatchHook = (frameAddr, hookBit) -> {
                HeapRegion r = b.regionAt(frameAddr);
                if (hookBit == HostAbi.HOOK_CHUNK_GEN && r.getInt(HostAbi.HF_DIMENSION_ID) != -1) {
                    dimBleeds.incrementAndGet();
                } else if ((hookBit == HostAbi.HOOK_FRAME_BEGIN || hookBit == HostAbi.HOOK_HUD_2D)
                        && r.getInt(HostAbi.HF_DIMENSION_ID) != 0) {
                    dimBleeds.incrementAndGet();
                }
                return 0L;
            };
            final CountDownLatch stressStart = new CountDownLatch(1);
            final CountDownLatch stressDone = new CountDownLatch(2);
            Thread sStress = new Thread(() -> {
                try {
                    stressStart.await();
                    for (int i = 0; i < 120; i++) {
                        rt.onServerTick();
                        rt.dispatchChunkGen(-1, i, -i);
                    }
                } catch (Throwable t) {
                    err.compareAndSet(null, t);
                } finally {
                    stressDone.countDown();
                }
            }, "i411-stress-srv");
            Thread cStress = new Thread(() -> {
                try {
                    stressStart.await();
                    for (int i = 0; i < 120; i++) {
                        rt.onFrameBegin();
                        rt.onHud2d(0.1f);
                        rt.onClientTick();
                    }
                } catch (Throwable t) {
                    err.compareAndSet(null, t);
                } finally {
                    stressDone.countDown();
                }
            }, "i411-stress-cli");
            sStress.start();
            cStress.start();
            stressStart.countDown();
            check(stressDone.await(15, TimeUnit.SECONDS), "i411: 120-iter stress completed without deadlock");
            checkEq(0, dimBleeds.get(), "i411: zero HF_DIMENSION_ID bleed across 120 concurrent iterations");
            check(err.get() == null, "i411: phase 3 no errors: " + err.get());
        } finally {
            rt.shutdown();
        }
    }

    private static void testIssue411ReentrantDispatchSkipsEventContextLock(Path tmp) throws Exception {
        Path dir = tmp.resolve("i411-reentry");
        Files.createDirectories(dir);

        final byte[] xpPayload = new byte[ServerEventCodec.XP_ORB_EVENT_BYTES];
        final int xpLen = ServerEventCodec.encodeXpOrbEvent(
            xpPayload, 0, ServerEventCodec.XP_ORB_EV_PICKUP, ServerEventCodec.REMOVAL_UNKNOWN,
            ServerEventCodec.XP_ORB_FLAG_PLAYER_ALIVE, -1, 7, 0x1_0000_002AL, 0L,
            1.5, 64.0, -2.5, 100, 1, 10, 0, 0, 0, 2, 5
        );

        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_SERVER_TICK
            | HostAbi.HOOK_FRAME_BEGIN
            | HostAbi.HOOK_HUD_2D
            | HostAbi.HOOK_CLIENT_TICK
            | HostAbi.HOOK_COMBAT_DAMAGE
            | HostAbi.HOOK_XP_ORB
            | HostAbi.HOOK_CHUNK_GEN
            | HostAbi.HOOK_CHUNK_LOAD
            | HostAbi.HOOK_COMMAND_EXEC
            | HostAbi.HOOK_CLIENT_COMMAND
            | HostAbi.HOOK_SCREEN_MOUSE
            | HostAbi.HOOK_HUD_PHASE
            | HostAbi.HOOK_EFFECT_TICK
            | HostAbi.HOOK_ITEM_ACTION
            | HostAbi.HOOK_BLOCK_BREAK
            | HostAbi.HOOK_LOOT_MODIFY
            | HostAbi.HOOK_WORLD_LOAD
            | HostAbi.HOOK_WORLD_SAVE
            | HostCoreRuntime.EXT_HOOK_ACTIVE_BIT;
        HostCoreRuntime rt = new HostCoreRuntime(b, dir.resolve("sp"), HostAbi.MC_26_4_1, true, false, false);
        try {
            check(rt.init(0L), "i411r: init");
            OffHeapRegion ring = rt.initChunkIngestRing(65_536L);
            check(ring != null && ring.address() != 0L, "i411r: chunkIngestRing allocated");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
            rt.syncHooksMask();
            rt.setClientDimension(0);

            // Run all 3 concurrency topologies for both dispatchCombatDamage and dispatchServerEvent.
            for (int target = 0; target < 2; target++) {
                final boolean useServerEvent = (target == 1);
                final String tag = useServerEvent ? "serverEvent" : "combatDamage";

                // Case 1: Same-mod (.Both) lock held by server while client holds eventContextLock
                // and blocks waiting on the same mod lock.
                {
                    final java.util.concurrent.locks.ReentrantLock sameModLock =
                        new java.util.concurrent.locks.ReentrantLock();
                    final CountDownLatch srvInMod = new CountDownLatch(1);
                    final CountDownLatch cliAtMod = new CountDownLatch(1);
                    final CountDownLatch srvMayReenter = new CountDownLatch(1);
                    final AtomicInteger nestedCalls = new AtomicInteger();
                    final AtomicBoolean reentryReturnedNoop = new AtomicBoolean(false);
                    final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
                    b.onDispatchHook = (frameAddr, hookBit) -> {
                        if (hookBit == HostAbi.HOOK_SERVER_TICK) {
                            sameModLock.lock();
                            try {
                                srvInMod.countDown();
                                if (!srvMayReenter.await(5, TimeUnit.SECONDS)) {
                                    throw new AssertionError("i411r/" + tag + "/same: wait for client timed out");
                                }
                                if (useServerEvent) {
                                    int rc = rt.dispatchServerEvent(
                                        HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB,
                                        xpPayload, xpLen, -1, 1, 64, -3
                                    );
                                    reentryReturnedNoop.set(rc == 0);
                                } else {
                                    boolean cancelled = rt.dispatchCombatDamage(1L, 2L, 3L, 6.0f, 0);
                                    float amt = rt.dispatchCombatDamageAmount(1L, 2L, 3L, 6.0f, 0);
                                    // setServerDimension and unlistened block events must also not block on eventContextLock.
                                    rt.setServerDimension(-1);
                                    int nb = rt.onBlockEvent(
                                        false, false, HostAbi.EV_NEIGHBOR_CHANGED, 1L, -1, 1, 64, 1, 1, "blk", 0, false, null
                                    );
                                    reentryReturnedNoop.set(!cancelled && amt == 6.0f && nb == 0 && rt.serverDimension() == -1);
                                }
                            } catch (Throwable t) {
                                err.compareAndSet(null, t);
                            } finally {
                                sameModLock.unlock();
                            }
                            return 0L;
                        }
                        if (hookBit == HostAbi.HOOK_FRAME_BEGIN) {
                            cliAtMod.countDown();
                            try {
                                if (!sameModLock.tryLock(5, TimeUnit.SECONDS)) {
                                    throw new AssertionError("i411r/" + tag + "/same: client timed out on mod lock");
                                }
                                sameModLock.unlock();
                            } catch (Throwable t) {
                                err.compareAndSet(null, t);
                            }
                            return 0L;
                        }
                        nestedCalls.incrementAndGet();
                        return HostAbi.OUT_CANCEL_EVENT;
                    };
                    Thread srv = new Thread(() -> {
                        try { rt.onServerTick(); } catch (Throwable t) { err.compareAndSet(null, t); }
                    }, "i411r-same-srv-" + tag);
                    Thread cli = new Thread(() -> {
                        try { rt.onFrameBegin(); } catch (Throwable t) { err.compareAndSet(null, t); }
                    }, "i411r-same-cli-" + tag);
                    srv.start();
                    check(srvInMod.await(5, TimeUnit.SECONDS), "i411r/" + tag + "/same: srv entered mod");
                    cli.start();
                    check(cliAtMod.await(5, TimeUnit.SECONDS), "i411r/" + tag + "/same: cli reached mod lock");
                    long dl = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
                    while (cli.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < dl) {
                        Thread.yield();
                    }
                    srvMayReenter.countDown();
                    srv.join(5000L);
                    cli.join(5000L);
                    check(!srv.isAlive(), "i411r/" + tag + "/same: srv finished without deadlock");
                    check(!cli.isAlive(), "i411r/" + tag + "/same: cli finished without deadlock");
                    check(reentryReturnedNoop.get(), "i411r/" + tag + "/same: re-entry returned safe no-op");
                    checkEq(0, nestedCalls.get(), "i411r/" + tag + "/same: zero nested backend.dispatch");
                    check(err.get() == null, "i411r/" + tag + "/same: no error: " + err.get());
                }

                // Case 2: Different-mod locks; client holds eventContextLock inside HOOK_FRAME_BEGIN
                // while server re-enters from HOOK_SERVER_TICK without waiting on client.
                {
                    final java.util.concurrent.locks.ReentrantLock srvModLock =
                        new java.util.concurrent.locks.ReentrantLock();
                    final java.util.concurrent.locks.ReentrantLock cliModLock =
                        new java.util.concurrent.locks.ReentrantLock();
                    final CountDownLatch srvInMod = new CountDownLatch(1);
                    final CountDownLatch cliInMod = new CountDownLatch(1);
                    final CountDownLatch releaseCli = new CountDownLatch(1);
                    final AtomicInteger nestedCalls = new AtomicInteger();
                    final AtomicBoolean reentryReturnedNoop = new AtomicBoolean(false);
                    final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
                    b.onDispatchHook = (frameAddr, hookBit) -> {
                        if (hookBit == HostAbi.HOOK_SERVER_TICK) {
                            srvModLock.lock();
                            try {
                                srvInMod.countDown();
                                if (!cliInMod.await(5, TimeUnit.SECONDS)) {
                                    throw new AssertionError("i411r/" + tag + "/diff: wait for cli timed out");
                                }
                                if (useServerEvent) {
                                    int rc = rt.dispatchServerEvent(
                                        HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB,
                                        xpPayload, xpLen, -1, 1, 64, -3
                                    );
                                    reentryReturnedNoop.set(rc == 0);
                                } else {
                                    boolean cancelled = rt.dispatchCombatDamage(1L, 2L, 3L, 6.0f, 0);
                                    reentryReturnedNoop.set(!cancelled);
                                }
                            } catch (Throwable t) {
                                err.compareAndSet(null, t);
                            } finally {
                                releaseCli.countDown();
                                srvModLock.unlock();
                            }
                            return 0L;
                        }
                        if (hookBit == HostAbi.HOOK_FRAME_BEGIN) {
                            cliModLock.lock();
                            try {
                                cliInMod.countDown();
                                if (!releaseCli.await(5, TimeUnit.SECONDS)) {
                                    throw new AssertionError("i411r/" + tag + "/diff: cli blocked waiting for srv");
                                }
                            } catch (Throwable t) {
                                err.compareAndSet(null, t);
                            } finally {
                                cliModLock.unlock();
                            }
                            return 0L;
                        }
                        nestedCalls.incrementAndGet();
                        return HostAbi.OUT_CANCEL_EVENT;
                    };
                    Thread srv = new Thread(() -> {
                        try { rt.onServerTick(); } catch (Throwable t) { err.compareAndSet(null, t); }
                    }, "i411r-diff-srv-" + tag);
                    Thread cli = new Thread(() -> {
                        try { rt.onFrameBegin(); } catch (Throwable t) { err.compareAndSet(null, t); }
                    }, "i411r-diff-cli-" + tag);
                    srv.start();
                    check(srvInMod.await(5, TimeUnit.SECONDS), "i411r/" + tag + "/diff: srv entered mod");
                    cli.start();
                    srv.join(5000L);
                    releaseCli.countDown();
                    cli.join(5000L);
                    check(!srv.isAlive(), "i411r/" + tag + "/diff: srv finished without blocking on cli");
                    check(!cli.isAlive(), "i411r/" + tag + "/diff: cli finished cleanly");
                    check(reentryReturnedNoop.get(), "i411r/" + tag + "/diff: re-entry returned safe no-op");
                    checkEq(0, nestedCalls.get(), "i411r/" + tag + "/diff: zero nested backend.dispatch");
                    check(err.get() == null, "i411r/" + tag + "/diff: no error: " + err.get());
                }

                // Case 3: Different-mod + waiting chunkIngestConsumerLock writer (3-thread cycle:
                // server holds readLock, writer waits on writeLock, client holds eventContextLock
                // and queues behind writer on readLock, then server re-enters event dispatcher).
                {
                    final CountDownLatch srvInMod = new CountDownLatch(1);
                    final CountDownLatch srvMayReenter = new CountDownLatch(1);
                    final AtomicInteger nestedCalls = new AtomicInteger();
                    final AtomicBoolean reentryReturnedNoop = new AtomicBoolean(false);
                    final AtomicBoolean cliRan = new AtomicBoolean(false);
                    final AtomicBoolean writerRan = new AtomicBoolean(false);
                    final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
                    b.onDispatchHook = (frameAddr, hookBit) -> {
                        if (hookBit == HostAbi.HOOK_SERVER_TICK) {
                            try {
                                srvInMod.countDown();
                                if (!srvMayReenter.await(5, TimeUnit.SECONDS)) {
                                    throw new AssertionError("i411r/" + tag + "/writer: wait timed out");
                                }
                                if (useServerEvent) {
                                    int rc = rt.dispatchServerEvent(
                                        HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB,
                                        xpPayload, xpLen, -1, 1, 64, -3
                                    );
                                    reentryReturnedNoop.set(rc == 0);
                                } else {
                                    boolean cancelled = rt.dispatchCombatDamage(1L, 2L, 3L, 6.0f, 0);
                                    reentryReturnedNoop.set(!cancelled);
                                }
                            } catch (Throwable t) {
                                err.compareAndSet(null, t);
                            }
                            return 0L;
                        }
                        if (hookBit == HostAbi.HOOK_FRAME_BEGIN) {
                            cliRan.set(true);
                            return 0L;
                        }
                        nestedCalls.incrementAndGet();
                        return HostAbi.OUT_CANCEL_EVENT;
                    };
                    Thread srv = new Thread(() -> {
                        try { rt.onServerTick(); } catch (Throwable t) { err.compareAndSet(null, t); }
                    }, "i411r-wr-srv-" + tag);
                    Thread writer = new Thread(() -> {
                        try {
                            rt.resetChunkIngestRing();
                            writerRan.set(true);
                        } catch (Throwable t) {
                            err.compareAndSet(null, t);
                        }
                    }, "i411r-wr-writer-" + tag);
                    Thread cli = new Thread(() -> {
                        try { rt.onFrameBegin(); } catch (Throwable t) { err.compareAndSet(null, t); }
                    }, "i411r-wr-cli-" + tag);
                    srv.start();
                    check(srvInMod.await(5, TimeUnit.SECONDS), "i411r/" + tag + "/writer: srv entered");
                    writer.start();
                    long wdl = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
                    while (writer.getState() != Thread.State.WAITING && System.nanoTime() < wdl) {
                        Thread.yield();
                    }
                    check(!writerRan.get(), "i411r/" + tag + "/writer: writer queued behind srv readLock");
                    cli.start();
                    long cdl = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
                    while (cli.getState() != Thread.State.WAITING && System.nanoTime() < cdl) {
                        Thread.yield();
                    }
                    check(!cliRan.get(), "i411r/" + tag + "/writer: cli queued behind writer while holding eventContextLock");
                    srvMayReenter.countDown();
                    srv.join(5000L);
                    writer.join(5000L);
                    cli.join(5000L);
                    check(!srv.isAlive(), "i411r/" + tag + "/writer: srv finished without deadlock");
                    check(!writer.isAlive() && writerRan.get(), "i411r/" + tag + "/writer: writer finished");
                    check(!cli.isAlive() && cliRan.get(), "i411r/" + tag + "/writer: cli finished");
                    check(reentryReturnedNoop.get(), "i411r/" + tag + "/writer: re-entry returned safe no-op");
                    checkEq(0, nestedCalls.get(), "i411r/" + tag + "/writer: zero nested backend.dispatch");
                    check(err.get() == null, "i411r/" + tag + "/writer: no error: " + err.get());
                }
            }

            // Warn-once check: 3+ skips each of HOOK_COMBAT_DAMAGE and dispatchServerEvent:1 emit exactly 2 warnings.
            checkEq(2L, countDiagCode(rt, HostCoreRuntime.DIAG_HOOK_REENTRY_SKIPPED),
                "i411r: HOOK_REENTRY_SKIPPED warned once per event kind across 3 topologies");

            // Case 4: Remaining event dispatchers return safe no-ops on re-entry, and a second
            // independent HostCoreRuntime instance on the same thread is NOT suppressed.
            MockBackend b2 = new MockBackend();
            b2.hooksMask = HostAbi.HOOK_COMBAT_DAMAGE;
            HostCoreRuntime rt2 = new HostCoreRuntime(b2, dir.resolve("sp2"), HostAbi.MC_26_4_1, true, false, false);
            try {
                check(rt2.init(0L), "i411r: rt2 init");
                final AtomicInteger rt2Calls = new AtomicInteger();
                b2.onDispatchHook = (fa, hb) -> {
                    rt2Calls.incrementAndGet();
                    return HostAbi.OUT_CANCEL_EVENT;
                };
                final AtomicInteger nested = new AtomicInteger();
                final AtomicBoolean sweepOk = new AtomicBoolean(false);
                final AtomicBoolean rt2Ok = new AtomicBoolean(false);
                final byte[] hpCtx = new byte[HudPhaseCodec.HUD_PHASE_CONTEXT_BYTES];
                b.onDispatchHook = (fa, hb) -> {
                    if (hb != HostAbi.HOOK_SERVER_TICK) {
                        nested.incrementAndGet();
                        return HostAbi.OUT_CANCEL_EVENT;
                    }
                    boolean ok = rt.isInNativeDispatch()
                        && !rt.dispatchCombatDamage(1L, 2L, 3L, 7.5f, 0)
                        && rt.dispatchCombatDamageAmount(1L, 2L, 3L, 7.5f, 0) == 7.5f
                        && rt.dispatchServerEvent(HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, xpPayload, xpLen, 0, 0, 64, 0) == 0
                        && !rt.dispatchCommandExec(1L, 4, "/say hi")
                        && !rt.dispatchClientCommand("marrow_test")
                        && rt.dispatchScreenMouse(MenuScreenCodec.KIND_PRESS_PRE, 0, 0, 0, 1.0, 2.0, 0.0, 0.0) == 0
                        && rt.dispatchHudPhase(hpCtx, null) == 0
                        && !rt.beginEntityEventHit()
                        && rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_HURT, 10L, 1, 0, 0L, 1L, 1, 9L, 8.5f, 0) == 8.5f
                        && rt.dispatchEntityEvent(HostCoreRuntime.ENTITY_EVENT_DEATH, 10L, 1, 0, 0L, 1L, 1, 9L, 8.5f, 0) == 0.0f
                        && rt.dispatchLootModify(
                            new HostCallCodec.LootContextHeader(1L, 0L, 0L, 0L, 0, 0, 0, 0, 0, 0, 0.0f, 0.0, 0.0, 0.0),
                            List.of()
                        ).isEmpty()
                        && !rt.dispatchEffectTick(1L, 2L, 1, 0, 0, 0L)
                        && rt.dispatchPlayerDeath(1L, 0, 0.0, 64.0, 0.0, 9L, 0L, 0L, 0) == 0
                        && rt.dispatchPlayerRespawn(1L, 1L, 0, 0, 0.0, 64.0, 0.0, 0) == 0
                        && !rt.dispatchEntityInteract(1L, 2L, 0, 0L, 0, false, 3L, 1)
                        && !rt.dispatchItemAction(1L, 0, 0, 64, 0, 1, 0, 0, false, 3L, 1, null, false, false, 0L)
                        && !rt.dispatchItemUseLifecycle(1L, 0, 0, 64, 0, 0, false, false, 3L, 1, 0, HostCoreRuntime.EV_FLAG_ITEM_FINISH_USE, 0)
                        && rt.dispatchChunkGen(-1, 2, 3) == 0
                        && rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_BREAK, 1L, 0, 1, 64, 1, 1, "blk", 0, false, null) == 0
                        && rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_PLACE, 1L, 0, 2, 64, 1, 1, "vanilla", 0, false, null, 0, 0xBEE0L, 1234) == 0
                        && rt.dispatch(HostAbi.HOOK_ITEM_ACTION) == 0
                        && rt.dispatch(HostAbi.HOOK_WORLD_LOAD) == 0
                        && rt.onWorldLoad(dir.resolve("w")) == 0
                        && rt.onWorldSave(dir.resolve("w")) == 0
                        && rt.onServerTick() == 0
                        && rt.onClientTick() == 0
                        && rt.onFrameBegin() == 0
                        && rt.onHud2d(0.5f) == 0;
                    rt.onChunkLoadEvent(0, 1, 2, true);
                    sweepOk.set(ok);
                    rt2Ok.set(!rt2.isInNativeDispatch() && rt2.dispatchCombatDamage(1L, 2L, 3L, 4.0f, 0));
                    return 0L;
                };
                rt.onServerTick();
                check(sweepOk.get(), "i411r: all re-entrant dispatchers returned safe no-ops");
                checkEq(0, nested.get(), "i411r: sweep produced zero nested backend.dispatch calls");
                check(rt2Ok.get() && rt2Calls.get() == 1, "i411r: independent HostCoreRuntime unaffected on same thread");
                check(!rt.isInNativeDispatch(), "i411r: flag cleared after normal dispatch");

                // Bounded warning cap: 100 distinct re-entrant serverEvent kinds stay capped at 64 total.
                b.onDispatchHook = (fa, hb) -> {
                    for (int k = 100; k < 200; k++) {
                        rt.dispatchServerEvent(HostAbi.HOOK_XP_ORB, k, xpPayload, xpLen, 0, 0, 64, 0);
                    }
                    return 0L;
                };
                rt.onServerTick();
                long totalReentryWarns = countDiagCode(rt, HostCoreRuntime.DIAG_HOOK_REENTRY_SKIPPED);
                check(totalReentryWarns == 64L,
                    "i411r: HOOK_REENTRY_SKIPPED bounded at 64 distinct kinds, got " + totalReentryWarns);
            } finally {
                rt2.shutdown();
            }

            // Case 5: Thrown exception from backend.dispatch (both draining and non-draining hooks)
            // never leaks nativeDispatchDepth, and subsequent dispatches succeed normally.
            b.onDispatchHook = (fa, hb) -> {
                throw new IllegalStateException("i411r-boom");
            };
            boolean threwSrv = false;
            try {
                rt.onServerTick();
            } catch (IllegalStateException expected) {
                threwSrv = true;
            }
            check(threwSrv, "i411r: draining hook propagated exception");
            check(!rt.isInNativeDispatch(), "i411r: flag cleared after draining hook threw");

            boolean threwHud = false;
            try {
                rt.onHud2d(0.5f);
            } catch (IllegalStateException expected) {
                threwHud = true;
            }
            check(threwHud, "i411r: non-draining hook propagated exception");
            check(!rt.isInNativeDispatch(), "i411r: flag cleared after non-draining hook threw");

            final AtomicInteger afterCalls = new AtomicInteger();
            b.onDispatchHook = (fa, hb) -> {
                afterCalls.incrementAndGet();
                return HostAbi.OUT_CANCEL_EVENT;
            };
            check(rt.dispatchCombatDamage(1L, 2L, 3L, 5.0f, 0), "i411r: dispatchCombatDamage works after throw");
            checkEq(HostAbi.OUT_CANCEL_EVENT,
                rt.dispatchServerEvent(HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, xpPayload, xpLen, 0, 1, 64, 1),
                "i411r: dispatchServerEvent works after throw");
            checkEq(2, afterCalls.get(), "i411r: both post-throw dispatches executed");
        } finally {
            rt.shutdown();
        }
    }

    private static void testDevClotConfinementSingleSlotMountAndNotices(Path tmp) throws Exception {
        // 1. Lexical isSafeDevClotRelPath matrix.
        check(HostCoreRuntime.isSafeDevClotRelPath("foo.clot"), "devclot: foo.clot");
        check(HostCoreRuntime.isSafeDevClotRelPath("revs/grapple/r1.clot"), "devclot: nested");
        check(HostCoreRuntime.isSafeDevClotRelPath("revs/a..b/r2.CLOT"), "devclot: dots in stem + upper ext");
        for (String bad : List.of(
            "", ".clot", "a.dll", "a.clot.bak", "/a.clot", "-a.clot", "a.clot/",
            "../a.clot", "revs/../a.clot", "revs/./a.clot", "revs/.hid/a.clot",
            ".marrow/dev/a.clot", "revs//a.clot", "revs\\a.clot", "C:/a.clot",
            "revs/a:b.clot", "revs/a\nb.clot", "revs/a\0b.clot", "revs/a*.clot",
            "revs/dir /a.clot", "revs/dir./a.clot", "CON.clot", "nul.clot",
            "com0.clot", "COM1.clot", "lpt0.clot", "LPT9.clot", "conin$.clot",
            "conout$.clot", "clock$.clot", "revs/AUX/r1.clot"
        )) {
            check(!HostCoreRuntime.isSafeDevClotRelPath(bad), "devclot rejects: " + bad);
        }
        check(!HostCoreRuntime.isSafeDevClotRelPath(null), "devclot rejects null");

        // 2. Filesystem resolveSafeDevClot (regular file, missing, dir-named-.clot, symlink).
        Path game = tmp.resolve("devclot-game");
        Path revDir = game.resolve(".marrow").resolve("dev").resolve("revs").resolve("grapple");
        Files.createDirectories(revDir);
        byte[] clotBytes = buildSingleAssetClotWithMmet(
            "assets/grapple/lang/en_us.json", "{}".getBytes(StandardCharsets.UTF_8), null, null);
        Path r1 = revDir.resolve("r1.clot");
        Files.write(r1, clotBytes);
        Path resolved = HostCoreRuntime.resolveSafeDevClot(game, "revs/grapple/r1.clot");
        check(resolved != null && resolved.equals(r1.toRealPath()), "devclot resolves valid file");
        check(HostCoreRuntime.resolveSafeDevClot(game, "revs/grapple/missing.clot") == null, "devclot rejects missing");
        Files.createDirectories(game.resolve(".marrow/dev/dir.clot"));
        check(HostCoreRuntime.resolveSafeDevClot(game, "dir.clot") == null, "devclot rejects directory");
        Path outside = tmp.resolve("outside-dev.clot");
        Files.write(outside, clotBytes);
        Path sym = game.resolve(".marrow/dev/sym.clot");
        boolean symCreated = false;
        try {
            Files.createSymbolicLink(sym, outside);
            symCreated = true;
        } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            // Unprivileged Windows without Developer Mode cannot create file symlinks.
        }
        if (symCreated) {
            check(HostCoreRuntime.resolveSafeDevClot(game, "sym.clot") == null, "devclot rejects symlink");
        }

        // 3. probeClotFile detects assets/ vs data/.
        HostCoreRuntime.ClotSlotProbe pAsset = HostCoreRuntime.probeClotFile(r1);
        check(pAsset.mounted() && pAsset.hasAssets() && !pAsset.hasData() && !pAsset.hasMcnt(),
            "probeClotFile detects assets-only clot");
        Path d1 = revDir.resolve("d1.clot");
        Files.write(d1, buildSingleAssetClotWithMmet(
            "data/grapple/recipe/hook.json", "{}".getBytes(StandardCharsets.UTF_8), null, null));
        HostCoreRuntime.ClotSlotProbe pData = HostCoreRuntime.probeClotFile(d1);
        check(pData.mounted() && !pData.hasAssets() && pData.hasData(), "probeClotFile detects data-only clot");
        check(HostCoreRuntime.readClotModIds(null).isEmpty(), "readClotModIds null -> empty");
        check(HostCoreRuntime.readClotModIds(revDir.resolve("missing.clot")).isEmpty(), "readClotModIds missing -> empty");
        {
            // Synthetic 3-mod CLOTIMG1 with non-alphabetical SECT_MOD_TABLE: gamma, alpha, beta.
            byte[] arena = "gammaalphabeta".getBytes(StandardCharsets.UTF_8);
            int mtOff = 320;
            int mtLen = 3 * 32;
            int arOff = 448; // 64-byte aligned after 320 + 96 = 416
            int total = 512;
            java.nio.ByteBuffer cb = java.nio.ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            cb.put("CLOTIMG1".getBytes(StandardCharsets.US_ASCII));
            cb.putInt(8, 1); // version
            cb.putInt(12, 1); // flags
            cb.putLong(16, total);
            cb.putInt(24, 3); // mod_count
            cb.putInt(28, 10); // section_count
            // Section 0 (SECT_MOD_TABLE) dir entry at 64 + 0*16: offGranules(u32), elemCount(u32), byteLen(u64)
            cb.putInt(64, mtOff >>> 6);
            cb.putInt(68, 3);
            cb.putLong(72, mtLen);
            // Section 9 (SECT_DATA_ARENA) dir entry at 64 + 9*16 = 208
            cb.putInt(208, arOff >>> 6);
            cb.putInt(212, arena.length);
            cb.putLong(216, arena.length);
            int[][] spans = { {0, 5}, {5, 5}, {10, 4} };
            for (int mi = 0; mi < 3; mi++) {
                cb.putInt(mtOff + mi * 32, spans[mi][0]);
                cb.putShort(mtOff + mi * 32 + 4, (short) spans[mi][1]);
            }
            cb.position(arOff);
            cb.put(arena);
            Path multi = revDir.resolve("multi_order.clot");
            Files.write(multi, cb.array());
            check(List.of("gamma", "alpha", "beta").equals(HostCoreRuntime.readClotModIds(multi)),
                "readClotModIds preserves SECT_MOD_TABLE topological order");
        }

        // 4. decodeClientNotice strict UTF-8 and severity byte.
        byte[] okMsg = new byte[] { (byte) HostCoreRuntime.CLIENT_NOTICE_OK, 'h', 'i' };
        HostCoreRuntime.ClientNotice cn = HostCoreRuntime.decodeClientNotice(okMsg);
        check(cn != null && cn.level() == HostCoreRuntime.CLIENT_NOTICE_OK && "hi".equals(cn.text()),
            "decodeClientNotice valid");
        check(HostCoreRuntime.decodeClientNotice(new byte[] { 0, (byte) 0xFF }) == null,
            "decodeClientNotice rejects invalid UTF-8");
        check(HostCoreRuntime.decodeClientNotice(new byte[0]) == null, "decodeClientNotice rejects empty");

        // 5. Single-slot VirtualPackV2 mount/unmount + isClientCommandSuppressed + zero-tax gate.
        HostCoreRuntime rt = new HostCoreRuntime(new FfmNativeBackend(), game, HostAbi.MC_26_4_1, true, false, false);
        try {
            check(!rt.isClientCommandSuppressed(), "not suppressed initially");
            rt.enterClientCommandSuppress();
            check(rt.isClientCommandSuppressed(), "suppressed inside scope");
            rt.exitClientCommandSuppress();
            check(!rt.isClientCommandSuppressed(), "unsuppressed after exit");
            check(!rt.shouldPollClientModQueues(), "zero-tax when unbound/0-mod/non-dev/non-agent");
            check(!rt.hasMountedMods(), "no mounted mods initially");

            HostCoreRuntime.ClotSlotProbe mp = rt.mountSingleVirtualPackSlot(3, r1);
            check(mp.mounted() && mp.hasAssets(), "mountSingleVirtualPackSlot mounts slot 3");
            check(rt.hasMountedMods() && rt.mountedClotCount() == 1, "mountedClotCount tracks sparse slot 3");
            check(rt.getVirtualPack().getResource(false, "grapple", "lang/en_us.json") != null,
                "slot 3 serves asset");
            Path prev = rt.unmountVirtualPackSlot(3);
            check(prev != null && prev.equals(r1.toAbsolutePath().normalize()), "unmount returns previous path");
            check(!rt.getVirtualPack().isSlotMounted(3) && rt.mountedClotCount() == 0, "slot 3 unmounted");
            // Re-mount after simulated commit failure.
            check(rt.mountSingleVirtualPackSlot(3, prev).mounted(), "re-mount slot 3 succeeds");
            check(!rt.isAppendModeDirty(), "appendModeDirty initially false");
            rt.setAppendModeDirty(true);
            check(rt.isAppendModeDirty(), "appendModeDirty set");
        } finally {
            rt.shutdown();
        }
    }

    private static void testStreamMinecraftFontsIncludesAccentedSheet(Path tmp) throws Exception {
        Path jar1 = tmp.resolve("mc-fonts-full.jar");
        byte[] asciiBytes = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 1 };
        byte[] nonlatinBytes = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 2 };
        byte[] accentedBytes = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 3 };
        byte[] incBytes = "{\"providers\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] defBytes = "{\"providers\":[{\"type\":\"reference\",\"id\":\"minecraft:include/default\"}]}".getBytes(StandardCharsets.UTF_8);
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar1))) {
            zos.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/textures/font/ascii.png"));
            zos.write(asciiBytes);
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/textures/font/nonlatin_european.png"));
            zos.write(nonlatinBytes);
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/textures/font/accented.png"));
            zos.write(accentedBytes);
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/font/include/default.json"));
            zos.write(incBytes);
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/font/default.json"));
            zos.write(defBytes);
            zos.closeEntry();
        }
        Path jar2 = tmp.resolve("mc-fonts-no-accented.jar");
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar2))) {
            zos.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/textures/font/ascii.png"));
            zos.write(asciiBytes);
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/textures/font/nonlatin_european.png"));
            zos.write(nonlatinBytes);
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/font/include/default.json"));
            zos.write(incBytes);
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("assets/minecraft/font/default.json"));
            zos.write(defBytes);
            zos.closeEntry();
        }

        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("fonts-acc"), HostAbi.MC_26_4_1, true, false, false);
        try {
            rt.init(0L);
            backend.configs.clear();
            int first = rt.streamMinecraftFonts(null, null, jar1);
            check(first >= 4, "streamMinecraftFonts uploads ascii, nonlatin, accented, default.json, jar path");
            check(backend.configs.containsKey(HostCoreRuntime.CFG_MC_FONT_ACCENTED_HEX), "accented.png streamed");
            check(backend.configs.get(HostCoreRuntime.CFG_MC_FONT_ACCENTED_HEX).length() == accentedBytes.length * 2,
                "accented hex length matches bytes");
            int second = rt.streamMinecraftFonts(null, null, jar1);
            checkEq(0, second, "unchanged jar deduplicates accented and other font uploads");
            int cleared = rt.streamMinecraftFonts(null, null, jar2);
            check(cleared >= 1, "missing accented.png clears stale config");
            checkEq("", backend.configs.get(HostCoreRuntime.CFG_MC_FONT_ACCENTED_HEX), "accented config cleared");
        } finally {
            rt.shutdown();
        }
    }

    private static void testIssue676DropItemExBatchMetaPoisonAndFlags(Path tmp) throws Exception {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("i676-drop-ex"), HostAbi.MC_26_4_1, true, false, false);
        try {
            rt.init(0L);
            final List<Long> seenDropExAux = new ArrayList<>();
            final int[] seenOtherSubOp = { 0 };
            final int[] seenClient = { 0 };
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int op, int fl, byte[] p, int off, int len) {
                    if (op == HostAbi.CMD_PLAYER_OP && len >= HostAbi.CMD_PLAYER_OP_MIN_BYTES) {
                        int sub = PlayerOpsCodec.le16(p, off);
                        if (sub == PlayerOpsCodec.SUB_DROP_ITEM_EX && len == PlayerOpsCodec.DROP_ITEM_EX_CMD_BYTES) {
                            seenDropExAux.add(Long.valueOf(PlayerOpsCodec.le64(p, off + 80)));
                        } else {
                            seenOtherSubOp[0]++;
                        }
                    }
                    return true;
                }
            });
            rt.setClientCommandListener((op, fl, p, off, len) -> {
                if (op == HostAbi.CMD_PLAYER_OP) {
                    seenClient[0]++;
                }
                return true;
            });

            int metaId = 0x8000_0676;
            byte[] patch = makeI489Patch(ComponentInternBridge.KEY_CUSTOM_NAME,
                "i676".getBytes(StandardCharsets.UTF_8));
            byte[] goodCi = HostCoreRuntime.encodeComponentInternPayload(metaId, 0, patch);
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_COMPONENT_INTERN, 0, goodCi, 0, goodCi.length)),
                "i676: push good intern");
            rt.drainServerCommands();

            // Corrupt CMD_COMPONENT_INTERN poisons metaId for the remainder of the drain batch.
            byte[] badCi = goodCi.clone();
            badCi[8] ^= 1;
            byte[] dropStateful = new byte[PlayerOpsCodec.DROP_ITEM_EX_CMD_BYTES];
            PlayerOpsCodec.putLe16(dropStateful, 0, PlayerOpsCodec.SUB_DROP_ITEM_EX);
            PlayerOpsCodec.putLe64(dropStateful, 64, 0xA123_4567_89AB_CDEFL);
            PlayerOpsCodec.putLe64(dropStateful, 72, 2L);
            PlayerOpsCodec.putLe64(dropStateful, 80, Integer.toUnsignedLong(metaId));

            byte[] dropPlain = dropStateful.clone();
            PlayerOpsCodec.putLe64(dropPlain, 80, 0L);

            byte[] heal = new byte[12];
            PlayerOpsCodec.putLe16(heal, 0, PlayerOpsCodec.SUB_HEAL);

            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_COMPONENT_INTERN, 0, badCi, 0, badCi.length)),
                "i676: push bad intern");
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 0, dropStateful, 0, dropStateful.length)),
                "i676: push poisoned drop_item_ex");
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 1, dropPlain, 0, dropPlain.length)),
                "i676: push flagged drop_item_ex");
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 0, dropPlain, 0, dropPlain.length)),
                "i676: push plain drop_item_ex");
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 0, heal, 0, heal.length)),
                "i676: push other sub-op");
            rt.drainServerCommands();

            checkEq(1, seenDropExAux.size(), "i676: only plain unflagged drop_item_ex forwarded in poisoned batch");
            checkEq(0L, seenDropExAux.get(0).longValue(), "i676: forwarded plain meta_id == 0");
            checkEq(1, seenOtherSubOp[0], "i676: other CMD_PLAYER_OP sub-op forwarded");

            // Next batch forwards clean stateful drop_item_ex.
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 0, dropStateful, 0, dropStateful.length)),
                "i676: push clean stateful drop_item_ex");
            rt.drainServerCommands();
            checkEq(2, seenDropExAux.size(), "i676: clean batch forwards stateful drop_item_ex");
            checkEq(Integer.toUnsignedLong(metaId), seenDropExAux.get(1).longValue(), "i676: preserves meta_id");

            // clientCmd rejects CMD_PLAYER_OP with CMD_WRONG_DOMAIN.
            check(rt.rings().clientCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 0, dropPlain, 0, dropPlain.length)),
                "i676: push CMD_PLAYER_OP to clientCmd");
            rt.drainClientCommands();
            checkEq(0, seenClient[0], "i676: CMD_PLAYER_OP rejected on clientCmd");

            boolean sawPoison = false;
            boolean sawBadFlags = false;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("DROP_ITEM_EX_POISONED_META".equals(e.code())) {
                    sawPoison = true;
                } else if ("DROP_ITEM_EX_BAD_FLAGS".equals(e.code())) {
                    sawBadFlags = true;
                }
            }
            check(sawPoison, "i676: logged DROP_ITEM_EX_POISONED_META");
            check(sawBadFlags, "i676: logged DROP_ITEM_EX_BAD_FLAGS");
        } finally {
            rt.shutdown();
        }
    }

    private static void testIssue733ServerDrainActionsOrderingCapAndReset(Path tmp) throws Exception {
        Path gd = Files.createDirectories(tmp.resolve("i733-drain-actions"));
        HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), gd, HostAbi.MC_26_4_1, true, false, true);
        try {
            rt.init(0L);
            check(!rt.enqueueServerDrainAction(null), "i733: null action rejected");
            check(!rt.hasPendingServerCommands(), "i733: initially empty");

            java.util.List<String> order = new java.util.ArrayList<>();
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int off, int len) {
                    order.add("cmd:" + opcode);
                    return true;
                }
            });
            byte[] setBlk = new byte[20];
            check(rt.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, setBlk, 0, setBlk.length)),
                "i733: push CMD_SET_BLOCK");
            check(rt.enqueueServerDrainAction(() -> {
                check(!rt.isInNativeDispatch() && !rt.isInHostCall(), "i733: runs outside native dispatch and host call");
                order.add("act:1");
                // Queuing a serverCmd from inside a cascading hook runs in the same drain.
                rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, setBlk, 0, setBlk.length));
            }), "i733: enqueue act 1");
            check(rt.enqueueServerDrainAction(() -> {
                throw new IllegalStateException("boom");
            }), "i733: enqueue throwing act");
            check(rt.enqueueServerDrainAction(() -> order.add("act:2")), "i733: enqueue act 2");
            check(rt.hasPendingServerCommands(), "i733: hasPendingServerCommands true");

            int n = rt.drainServerCommands();
            checkEq(5, n, "i733: drained 2 cmds + 3 actions");
            checkEq(List.of("cmd:" + HostAbi.CMD_SET_BLOCK, "act:1", "cmd:" + HostAbi.CMD_SET_BLOCK, "act:2"),
                order, "i733: FIFO ordering and exception isolation");
            check(!rt.hasPendingServerCommands(), "i733: empty after drain");
            boolean sawFail = false;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("SERVER_DRAIN_ACTION_FAIL".equals(e.code())) {
                    sawFail = true;
                }
            }
            check(sawFail, "i733: logged SERVER_DRAIN_ACTION_FAIL");

            // Recursive re-enqueue is strictly capped at MAX_PENDING_SERVER_DRAIN_ACTIONS per drain.
            int[] ran = { 0 };
            boolean[] rejected = { false };
            Runnable[] chain = new Runnable[1];
            chain[0] = () -> {
                ran[0]++;
                if (!rt.enqueueServerDrainAction(chain[0])) {
                    rejected[0] = true;
                }
            };
            check(rt.enqueueServerDrainAction(chain[0]), "i733: seed chain");
            rt.drainServerCommands();
            checkEq(HostCoreRuntime.MAX_PENDING_SERVER_DRAIN_ACTIONS, ran[0], "i733: chain bounded to cap");
            check(rejected[0], "i733: overflow action returned false");
            check(!rt.hasPendingServerCommands(), "i733: no leftover chain actions");

            // Pre-drain queue cap + clear on onServerStop.
            for (int i = 0; i < HostCoreRuntime.MAX_PENDING_SERVER_DRAIN_ACTIONS; i++) {
                check(rt.enqueueServerDrainAction(() -> ran[0]++), "i733: fill slot " + i);
            }
            check(!rt.enqueueServerDrainAction(() -> ran[0]++), "i733: reject past cap");
            rt.onServerStop();
            check(!rt.hasPendingServerCommands(), "i733: cleared on server stop");
        } finally {
            rt.shutdown();
        }
        check(!rt.enqueueServerDrainAction(() -> {}), "i733: rejected after shutdown");
    }

    private static void testIssue855DeferRingPublishDuringDispatchAndHostCall(Path tmp) throws Exception {
        byte[] mid1 = new byte[ItemDetailsCodec.MID1_HEADER_BYTES];
        int mid1Len = ItemDetailsCodec.encodeControl(mid1, 0, ItemDetailsCodec.OP_CLEAR_SLOT, 42L, 0);
        checkEq(ItemDetailsCodec.MID1_HEADER_BYTES, mid1Len, "i855: encode MID1 control");
        byte[] mem1 = new byte[16];
        mem1[0] = 'M';
        mem1[1] = 'E';
        mem1[2] = 'M';
        mem1[3] = '1';

        // 1. Lazy playerItemDetails and entityMirror ring pushes inside dispatchCommandExec + nested
        //    host_call (matching synthetic_player_act from on_command_exec) defer setConfig until
        //    after native dispatch exits, deduplicate repeated pushes, and preserve queued records.
        {
            Path gd = Files.createDirectories(tmp.resolve("i855-nested"));
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_COMMAND_EXEC | HostAbi.HOOK_ITEM_ACTION | HostAbi.HOOK_SERVER_TICK;
            HostCoreRuntime rt = new HostCoreRuntime(be, gd, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i855/nested: init");
                AtomicBoolean sawInCall = new AtomicBoolean(false);
                AtomicInteger reentrantSetConfig = new AtomicInteger();
                rt.setHostSyncCallHandler((op, in, inLen, out, outCap) -> {
                    check(rt.isInNativeDispatch() && rt.isInHostCall(), "i855/nested: in dispatch and host call");
                    sawInCall.set(true);
                    for (int slot = 0; slot < 3; slot++) {
                        byte[] rec = new byte[ItemDetailsCodec.MID1_HEADER_BYTES];
                        int n = ItemDetailsCodec.encodeControl(rec, 0, ItemDetailsCodec.OP_CLEAR_SLOT, 42L, slot);
                        check(rt.publishPlayerItemDetails(rec, 0, n), "i855/nested: push MID1 slot " + slot);
                    }
                    check(rt.publishEntityMirrorBatch(mem1, 0, mem1.length), "i855/nested: push MEM1 #1");
                    check(rt.publishEntityMirrorBatch(mem1, 0, mem1.length), "i855/nested: push MEM1 #2");
                    check(rt.playerItemDetailsRingAddress() != 0L, "i855/nested: player ring allocated");
                    check(rt.entityMirrorRingAddress() != 0L, "i855/nested: entity ring allocated");
                    check(!be.configs.containsKey(HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING),
                        "i855/nested: player ring not published mid-dispatch");
                    check(!be.configs.containsKey(HostCoreRuntime.CFG_ENTITY_MIRROR_RING),
                        "i855/nested: entity ring not published mid-dispatch");
                    return 0;
                });
                check(be.boundSyncHandler != null, "i855/nested: sync handler bound");
                be.onSetConfig = () -> {
                    if (rt.isInNativeDispatch() || rt.isInHostCall()) {
                        reentrantSetConfig.incrementAndGet();
                    }
                };
                be.onDispatchHook = (fa, hb) -> {
                    if (hb == HostAbi.HOOK_COMMAND_EXEC) {
                        be.rejectConfigKey = HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING;
                        be.rejectConfigRc = -8; // RT_ERR_REENTRANT
                        try {
                            checkEq(0, be.boundSyncHandler.onHostSyncCall(
                                HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, new byte[0], 0, new byte[32], 32),
                                "i855/nested: invoke host sync call");
                        } finally {
                            be.rejectConfigKey = null;
                        }
                    }
                    return 0;
                };

                rt.dispatchCommandExec(1L, 4, "probe");
                check(sawInCall.get(), "i855/nested: sync call ran");
                check(!rt.isInNativeDispatch() && !rt.isInHostCall(), "i855/nested: exited dispatch and host call");
                checkEq(0, reentrantSetConfig.get(), "i855/nested: zero setConfig during dispatch or host call");
                checkEq(0L, countDiagCode(rt, "PLAYER_ITEM_DETAILS_PUBLISH_FAIL"),
                    "i855/nested: zero PLAYER_ITEM_DETAILS_PUBLISH_FAIL");
                checkEq(0L, countDiagCode(rt, "ENTITY_MIRROR_PUBLISH_FAIL"),
                    "i855/nested: zero ENTITY_MIRROR_PUBLISH_FAIL");

                OffHeapRegion pReg = rt.playerItemDetailsRingForTest();
                check(pReg != null, "i855/nested: player ring region present");
                String expectedPlayerCfg = Long.toUnsignedString(pReg.address()) + ":"
                    + Long.toUnsignedString(pReg.byteSize());
                checkEq(expectedPlayerCfg, be.configs.get(HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING),
                    "i855/nested: player ring published post-dispatch");
                String entityCfg = be.configs.get(HostCoreRuntime.CFG_ENTITY_MIRROR_RING);
                check(entityCfg != null && entityCfg.startsWith(Long.toUnsignedString(rt.entityMirrorRingAddress()) + ":"),
                    "i855/nested: entity ring published post-dispatch");
                checkEq(1, Collections.frequency(be.configOrder, HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING),
                    "i855/nested: player ring setConfig deduplicated to 1");
                checkEq(1, Collections.frequency(be.configOrder, HostCoreRuntime.CFG_ENTITY_MIRROR_RING),
                    "i855/nested: entity ring setConfig deduplicated to 1");

                DualSpscRing pRing = DualSpscRing.attach(pReg);
                byte[] popped = new byte[64];
                for (int slot = 0; slot < 3; slot++) {
                    checkEq(ItemDetailsCodec.MID1_HEADER_BYTES, pRing.tryPop(popped),
                        "i855/nested: queued MID1 record " + slot + " retained");
                }
                checkEq(-1, pRing.tryPop(popped), "i855/nested: no extra MID1 records");

                // Subsequent push inside dispatch once already published does not republish setConfig.
                be.onDispatchHook = (fa, hb) -> {
                    check(rt.publishPlayerItemDetails(mid1, 0, mid1Len), "i855/nested: subsequent push");
                    check(rt.publishEntityMirrorBatch(mem1, 0, mem1.length), "i855/nested: subsequent MEM1 push");
                    return 0;
                };
                rt.dispatchCommandExec(1L, 4, "probe2");
                checkEq(1, Collections.frequency(be.configOrder, HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING),
                    "i855/nested: already-published player ring not republished");
                checkEq(1, Collections.frequency(be.configOrder, HostCoreRuntime.CFG_ENTITY_MIRROR_RING),
                    "i855/nested: already-published entity ring not republished");
                checkEq(0, reentrantSetConfig.get(), "i855/nested: still zero re-entrant setConfig");
            } finally {
                be.onSetConfig = null;
                rt.shutdown();
            }
        }

        // 2. Standalone host_call (without enclosing dispatchIfActive) keeps publishPending set so
        //    the next dispatchCoreWithFrame publishes before entering native code, and the queued
        //    deferred task does not issue a duplicate setConfig.
        {
            Path gd = Files.createDirectories(tmp.resolve("i855-standalone-hc"));
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_SERVER_TICK;
            HostCoreRuntime rt = new HostCoreRuntime(be, gd, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i855/hc: init");
                rt.setHostSyncCallHandler((op, in, inLen, out, outCap) -> {
                    check(rt.isInHostCall() && !rt.isInNativeDispatch(), "i855/hc: standalone host call");
                    check(rt.publishPlayerItemDetails(mid1, 0, mid1Len), "i855/hc: push MID1");
                    return 0;
                });
                be.rejectConfigKey = HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING;
                be.rejectConfigRc = -8;
                try {
                    checkEq(0, be.boundSyncHandler.onHostSyncCall(
                        HostCallCodec.HC_SYNTHETIC_PLAYER_ACT, new byte[0], 0, new byte[32], 32),
                        "i855/hc: run sync call");
                } finally {
                    be.rejectConfigKey = null;
                }
                check(!be.configs.containsKey(HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING),
                    "i855/hc: deferred during standalone host call");
                checkEq(0L, countDiagCode(rt, "PLAYER_ITEM_DETAILS_PUBLISH_FAIL"),
                    "i855/hc: zero warning during standalone host call");

                AtomicBoolean visibleInNextHook = new AtomicBoolean(false);
                be.onDispatchHook = (fa, hb) -> {
                    visibleInNextHook.set(be.configs.containsKey(HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING));
                    return 0;
                };
                rt.dispatchIfActive(HostAbi.HOOK_SERVER_TICK);
                check(visibleInNextHook.get(), "i855/hc: published before next native dispatch");
                checkEq(1, Collections.frequency(be.configOrder, HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING),
                    "i855/hc: published exactly once after drain");
            } finally {
                rt.shutdown();
            }
        }

        // 3. Genuine setConfig failures outside dispatch/host_call (and on deferred post-dispatch
        //    flush) are still logged and never silently swallowed, including rc=-8.
        for (int failRc : new int[] { -2, -8 }) {
            Path gd = Files.createDirectories(tmp.resolve("i855-fail-" + (-failRc)));
            MockBackend be = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(be, gd, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i855/fail(" + failRc + "): init");
                be.rejectConfigKey = HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING;
                be.rejectConfigRc = failRc;
                check(rt.publishPlayerItemDetails(mid1, 0, mid1Len), "i855/fail(" + failRc + "): ring push");
                checkEq(1L, countDiagCode(rt, "PLAYER_ITEM_DETAILS_PUBLISH_FAIL"),
                    "i855/fail(" + failRc + "): PLAYER_ITEM_DETAILS_PUBLISH_FAIL logged");
                check(!be.configs.containsKey(HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING),
                    "i855/fail(" + failRc + "): cfg not recorded");

                be.rejectConfigKey = HostCoreRuntime.CFG_ENTITY_MIRROR_RING;
                be.rejectConfigRc = failRc;
                check(rt.publishEntityMirrorBatch(mem1, 0, mem1.length), "i855/fail(" + failRc + "): MEM1 push");
                checkEq(1L, countDiagCode(rt, "ENTITY_MIRROR_PUBLISH_FAIL"),
                    "i855/fail(" + failRc + "): ENTITY_MIRROR_PUBLISH_FAIL logged");
            } finally {
                rt.shutdown();
            }
        }
        {
            Path gd = Files.createDirectories(tmp.resolve("i855-deferred-fail"));
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_SERVER_TICK;
            HostCoreRuntime rt = new HostCoreRuntime(be, gd, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i855/deferred-fail: init");
                be.rejectConfigKey = HostCoreRuntime.CFG_PLAYER_ITEM_DETAILS_RING;
                be.rejectConfigRc = -2;
                be.onDispatchHook = (fa, hb) -> {
                    check(rt.publishPlayerItemDetails(mid1, 0, mid1Len), "i855/deferred-fail: push");
                    checkEq(0L, countDiagCode(rt, "PLAYER_ITEM_DETAILS_PUBLISH_FAIL"),
                        "i855/deferred-fail: not yet attempted mid-dispatch");
                    return 0;
                };
                rt.dispatchIfActive(HostAbi.HOOK_SERVER_TICK);
                checkEq(1L, countDiagCode(rt, "PLAYER_ITEM_DETAILS_PUBLISH_FAIL"),
                    "i855/deferred-fail: genuine post-dispatch failure logged");
            } finally {
                rt.shutdown();
            }
        }
        checkEq(HostCoreRuntime.COMPILED_ABI_SCHEMA_HASH, HostAbi.ABI_SCHEMA_HASH,
            "i855: ABI_SCHEMA_HASH preserved");
    }

    private static void testIssue901AnvilEvalVetoAndPrecedence(Path tmp) throws Exception {
        // 1. Canonical VETO sentinel vs malformed non-veto records.
        check(HostCoreRuntime.AnvilEvalResult.VETO.isVeto(), "i901: VETO.isVeto()");
        check(new HostCoreRuntime.AnvilEvalResult(0L, 0, 0, 0, 0).isVeto(), "i901: all-zero isVeto()");
        check(!new HostCoreRuntime.AnvilEvalResult(0L, 0, 1, 0, 0).isVeto(), "i901: count=1 not veto");
        check(!new HostCoreRuntime.AnvilEvalResult(1L, 0, 0, 0, 0).isVeto(), "i901: itemHash=1 not veto");
        check(!new HostCoreRuntime.AnvilEvalResult(0L, 1, 0, 0, 0).isVeto(), "i901: metaId=1 not veto");
        check(!new HostCoreRuntime.AnvilEvalResult(0L, 0, 0, 1, 0).isVeto(), "i901: xpCost=1 not veto");
        check(!new HostCoreRuntime.AnvilEvalResult(0L, 0, 0, 0, 1).isVeto(), "i901: materialCost=1 not veto");

        // Outside an active dispatch, setActiveAnvilResult fails closed.
        HostCoreRuntime.AnvilEvalResult sword = new HostCoreRuntime.AnvilEvalResult(0x1111L, 3, 1, 2, 1);
        HostCoreRuntime.AnvilEvalResult axe = new HostCoreRuntime.AnvilEvalResult(0x2222L, 0, 1, 5, 2);
        check(!HostCoreRuntime.setActiveAnvilResult(sword), "i901: override rejected outside dispatch");
        check(!HostCoreRuntime.setActiveAnvilResult(HostCoreRuntime.AnvilEvalResult.VETO),
            "i901: veto rejected outside dispatch");

        final long wantWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG | HostCoreRuntime.EXT_HOOK_ID_ANVIL_EVAL;
        final long base = HostAbi.HF_COMBAT_LOOT_MAILBOX;
        final long drillHash = 0xAAAA_BBBB_CCCC_DDDDL;
        final long bookHash = 0x1234_5678_9ABC_DEF0L;

        MockBackend be = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(
            be, tmp.resolve("i901-srv"), HostAbi.MC_26_4_1, true, false, true
        );
        try {
            check(rt.init(0L), "i901: dedicated init");
            int before = be.dispatchedHooks.size();
            check(rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 1, bookHash, 2, 1, "Drill") == null,
                "i901: unsubscribed passes to vanilla");
            checkEq(before, be.dispatchedHooks.size(), "i901: unsubscribed does not dispatch");

            OffHeapRegion frame = rt.hostFrame();
            be.hooksMask = HostCoreRuntime.EXT_HOOK_ACTIVE_BIT;
            frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
            rt.syncHooksMask();
            check(rt.hasActiveExtHooks(), "i901: ext hooks active");

            // Empty left slot skips dispatch.
            before = be.dispatchedHooks.size();
            check(rt.dispatchAnvilEval(7, 7L, 0, 0L, 0, 1, bookHash, 0, 1, "") == null,
                "i901: zero leftHash skipped");
            check(rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 0, bookHash, 0, 1, "") == null,
                "i901: zero leftCount skipped");
            checkEq(before, be.dispatchedHooks.size(), "i901: empty left does not dispatch");

            // Seed all 23 longs (184 B) of the mailbox to verify save/restore.
            for (int i = 0; i < 23; i++) {
                frame.putLong(base + (long) i * 8L, 0x5500_0000_0000_0000L | i);
            }

            // 2. Pass / rename-only (right empty, no call, rc = 0) -> null, MAV1 encoded, mailbox restored.
            be.onDispatchHook = (fa, hb) -> {
                checkEq(wantWord, hb, "i901: MAV1 dispatch word");
                checkEq(HostCoreRuntime.ANVIL_EVAL_MAGIC, frame.getInt(base), "i901: MAV1 magic");
                checkEq(HostCoreRuntime.ANVIL_EVAL_VERSION, frame.getShort(base + 4L) & 0xFFFF, "i901: MAV1 ver");
                checkEq(2, frame.getShort(base + 6L) & 0xFFFF, "i901: rename len");
                checkEq(7, frame.getInt(base + 8L), "i901: playerId");
                checkEq(-1, frame.getInt(base + 12L), "i901: dim");
                checkEq(drillHash, frame.getLong(base + 16L), "i901: leftHash");
                checkEq(4, frame.getInt(base + 24L), "i901: leftMeta");
                checkEq(1, frame.getInt(base + 28L), "i901: leftCount");
                checkEq(0L, frame.getLong(base + 32L), "i901: rightHash empty");
                checkEq(0, frame.getInt(base + 44L), "i901: rightCount empty");
                checkEq((int) 'H', frame.getByte(base + 56L) & 0xFF, "i901: rename[0]");
                checkEq((int) 'i', frame.getByte(base + 57L) & 0xFF, "i901: rename[1]");
                return 0;
            };
            check(rt.dispatchAnvilEval(7, 7L, -1, drillHash, 4, 1, 0L, 0, 0, "Hi") == null,
                "i901: pass returns null");
            for (int i = 0; i < 23; i++) {
                checkEq(0x5500_0000_0000_0000L | i, frame.getLong(base + (long) i * 8L),
                    "i901: mailbox restored[" + i + "]");
            }

            // 3. Custom override and override-then-override (last non-veto wins).
            be.onDispatchHook = (fa, hb) -> {
                check(HostCoreRuntime.setActiveAnvilResult(sword), "i901: set sword");
                return 0;
            };
            checkEq(sword, rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 1, bookHash, 2, 1, null),
                "i901: custom override returned");

            be.onDispatchHook = (fa, hb) -> {
                check(HostCoreRuntime.setActiveAnvilResult(sword), "i901: mod A sword");
                check(HostCoreRuntime.setActiveAnvilResult(axe), "i901: mod B axe");
                return 0;
            };
            checkEq(axe, rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 1, bookHash, 2, 1, null),
                "i901: later non-veto override wins");

            // 4. Core.cancel_event() (OUT_CANCEL_EVENT) alone -> VETO.
            be.onDispatchHook = (fa, hb) -> HostAbi.OUT_CANCEL_EVENT;
            HostCoreRuntime.AnvilEvalResult cancelOnly =
                rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 1, bookHash, 2, 1, null);
            check(cancelOnly != null && cancelOnly.isVeto(), "i901: OUT_CANCEL_EVENT returns VETO");
            checkEq(HostCoreRuntime.AnvilEvalResult.VETO, cancelOnly, "i901: canonical VETO instance");

            // 5. Explicit empty veto via setActiveAnvilResult -> VETO.
            be.onDispatchHook = (fa, hb) -> {
                check(HostCoreRuntime.setActiveAnvilResult(new HostCoreRuntime.AnvilEvalResult(0L, 0, 0, 0, 0)),
                    "i901: set empty veto");
                return 0;
            };
            HostCoreRuntime.AnvilEvalResult emptyVeto =
                rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 1, bookHash, 2, 1, null);
            check(emptyVeto != null && emptyVeto.isVeto(), "i901: explicit empty returns VETO");

            // 6. Multi-mod precedence: veto beats override in either order and via either mechanism.
            be.onDispatchHook = (fa, hb) -> {
                check(HostCoreRuntime.setActiveAnvilResult(sword), "i901: override before veto");
                check(HostCoreRuntime.setActiveAnvilResult(HostCoreRuntime.AnvilEvalResult.VETO),
                    "i901: veto after override");
                return 0;
            };
            checkEq(HostCoreRuntime.AnvilEvalResult.VETO,
                rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 1, bookHash, 2, 1, null),
                "i901: override then veto -> VETO");

            be.onDispatchHook = (fa, hb) -> {
                check(HostCoreRuntime.setActiveAnvilResult(HostCoreRuntime.AnvilEvalResult.VETO),
                    "i901: veto before override");
                check(HostCoreRuntime.setActiveAnvilResult(sword), "i901: override after veto accepted");
                return 0;
            };
            checkEq(HostCoreRuntime.AnvilEvalResult.VETO,
                rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 1, bookHash, 2, 1, null),
                "i901: veto then override -> VETO (sticky)");

            be.onDispatchHook = (fa, hb) -> {
                check(HostCoreRuntime.setActiveAnvilResult(sword), "i901: override with OUT_CANCEL_EVENT");
                return HostAbi.OUT_CANCEL_EVENT;
            };
            checkEq(HostCoreRuntime.AnvilEvalResult.VETO,
                rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 1, bookHash, 2, 1, null),
                "i901: OUT_CANCEL_EVENT beats override");

            // 7. Veto does not leak into subsequent dispatches; null arg rejected; ThreadLocal cleared.
            be.onDispatchHook = (fa, hb) -> {
                check(!HostCoreRuntime.setActiveAnvilResult(null), "i901: null res rejected");
                return 0;
            };
            check(rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 1, 0L, 0, 0, "Renamed") == null,
                "i901: subsequent rename-only pass is null");
            check(!HostCoreRuntime.setActiveAnvilResult(HostCoreRuntime.AnvilEvalResult.VETO),
                "i901: ThreadLocal cleared after dispatch");

            // 8. Negative native dispatch rc fails safe to null (even if veto or override was staged).
            be.onDispatchHook = (fa, hb) -> {
                check(HostCoreRuntime.setActiveAnvilResult(HostCoreRuntime.AnvilEvalResult.VETO),
                    "i901: staged veto before error rc");
                return -1;
            };
            check(rt.dispatchAnvilEval(7, 7L, 0, drillHash, 0, 1, bookHash, 2, 1, null) == null,
                "i901: negative rc returns null");
        } finally {
            rt.shutdown();
        }
        checkEq(HostCoreRuntime.COMPILED_ABI_SCHEMA_HASH, HostAbi.ABI_SCHEMA_HASH,
            "i901: ABI_SCHEMA_HASH preserved");
    }

    private static int countStackFrames(String methodName) {
        int count = 0;
        for (StackTraceElement el : Thread.currentThread().getStackTrace()) {
            if (methodName.equals(el.getMethodName())
                && HostCoreRuntime.class.getName().equals(el.getClassName())) {
                count++;
            }
        }
        return count;
    }

    /**
     * Regression test for #903: back-to-back {@code marrow:feature} placements on a live
     * {@code ServerLevel} defer one {@code EV_BLOCK_PLACE} per placed {@code MarrowBlock} via
     * {@code deferPostDispatch}. Draining those tasks must stay strictly iterative (O(1) stack
     * depth, at most one {@code drainDeferredPostDispatch} frame), preserve FIFO ordering,
     * enforce the 256-task per-drain cap, run outside {@code eventContextLock} (after outer hook
     * mailbox reads/restores), drain on {@code onServerTick} even without {@code HOOK_SERVER_TICK},
     * and recover cleanly from throwing or self-re-enqueueing tasks.
     */
    private static void testIssue903DeferredPostDispatchIterativeAndUnlocked(Path tmp) throws Exception {
        final long featureWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG
            | Integer.toUnsignedLong(HostCoreRuntime.EXT_HOOK_ID_FEATURE_PLACE);
        final long featureHash = Xxh64.hash("test:feature");

        // 1. Three back-to-back dispatchFeaturePlace calls each queuing 150 EV_BLOCK_PLACE events
        //    from inside HC_FEATURE_SET_BLOCK (450 total) drain iteratively in FIFO order, capped
        //    at 256 per drain, with zero nested drainDeferredPostDispatch frames and O(1) stack.
        {
            Path gd = Files.createDirectories(tmp.resolve("i903-burst"));
            MockBackend be = new MockBackend();
            be.hooksMask = HostCoreRuntime.EXT_HOOK_ACTIVE_BIT
                | HostAbi.HOOK_BLOCK_PLACE
                | HostAbi.HOOK_SERVER_TICK;
            HostCoreRuntime rt = new HostCoreRuntime(be, gd, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i903/burst: init");
                OffHeapRegion frame = rt.hostFrame();
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, be.hooksMask);
                rt.syncHooksMask();
                rt.setBlockDefIdResolver(new WorldEventGate.DefIdResolver() {
                    @Override public int resolveDefId(Object obj) { return 7; }
                    @Override public int resolveStateMeta(Object obj) { return 1; }
                });
                AtomicInteger nextX = new AtomicInteger(0);
                AtomicInteger featureCalls = new AtomicInteger(0);
                AtomicInteger maxDrainFrames = new AtomicInteger(0);
                AtomicInteger firstDepth = new AtomicInteger(-1);
                AtomicInteger maxDepth = new AtomicInteger(0);
                AtomicInteger sawNestedFeature = new AtomicInteger(0);
                List<Long> seenPositions = new ArrayList<>();

                rt.setHostSyncCallHandler((op, in, inLen, out, outCap) -> {
                    check(rt.isInHostCall() && rt.isInNativeDispatch(), "i903/burst: in host call + dispatch");
                    // Re-entrant dispatchFeaturePlace inside a host call must fail closed.
                    if (rt.dispatchFeaturePlace(featureHash, 0, 0, 64, 0, 1L, -64, 319, 1, 0, 0L, null) != 0) {
                        sawNestedFeature.incrementAndGet();
                    }
                    int x = nextX.getAndIncrement();
                    rt.onBlockEvent(
                        false, false, HostAbi.EV_BLOCK_PLACE, 0L, 0,
                        x, 64, 7, 1, "blk", 0, false, null, 0
                    );
                    out[0] = 1;
                    return 1;
                });
                be.onDispatchHook = (fa, hb) -> {
                    if (hb == featureWord) {
                        featureCalls.incrementAndGet();
                        byte[] req = new byte[20];
                        byte[] resp = new byte[1];
                        for (int i = 0; i < 150; i++) {
                            checkEq(1, be.boundSyncHandler.onHostSyncCall(
                                HostCallCodec.HC_FEATURE_SET_BLOCK, req, req.length, resp, resp.length),
                                "i903/burst: HC_FEATURE_SET_BLOCK ok");
                        }
                    } else if (hb == HostAbi.HOOK_BLOCK_PLACE) {
                        seenPositions.add(Long.valueOf(frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64)));
                        int frames = countStackFrames("drainDeferredPostDispatch");
                        maxDrainFrames.accumulateAndGet(frames, Math::max);
                        int depth = Thread.currentThread().getStackTrace().length;
                        firstDepth.compareAndSet(-1, depth);
                        maxDepth.accumulateAndGet(depth, Math::max);
                    }
                    return 0;
                };

                for (int f = 0; f < 3; f++) {
                    rt.dispatchFeaturePlace(featureHash, 0, f * 10, 64, 7, 100L + f, -64, 319, f + 1, 0, 0L, null);
                }
                checkEq(3, featureCalls.get(), "i903/burst: 3 features dispatched");
                checkEq(0, sawNestedFeature.get(), "i903/burst: nested feature skipped");
                checkEq(450, nextX.get(), "i903/burst: 450 block writes deferred");
                checkEq(0, seenPositions.size(), "i903/burst: not drained mid-feature");

                // First unlocked dispatchIfActive drains exactly 256 tasks (cap honored, not bypassed).
                rt.dispatchIfActive(HostAbi.HOOK_SERVER_TICK);
                checkEq(256, seenPositions.size(), "i903/burst: first drain capped at 256");
                checkEq(1, maxDrainFrames.get(), "i903/burst: max 1 drainDeferredPostDispatch frame");
                checkEq(firstDepth.get(), maxDepth.get(), "i903/burst: constant O(1) stack depth across 256 events");

                // Second unlocked dispatchIfActive drains the remaining 194 tasks in FIFO order.
                rt.dispatchIfActive(HostAbi.HOOK_SERVER_TICK);
                checkEq(450, seenPositions.size(), "i903/burst: second drain completes all 450");
                checkEq(1, maxDrainFrames.get(), "i903/burst: still max 1 drainDeferredPostDispatch frame");
                for (int i = 0; i < 450; i++) {
                    checkEq(WorldEventGate.packBlockPos(i, 64, 7), seenPositions.get(i).longValue(),
                        "i903/burst: FIFO order at index " + i);
                }
                checkEq(0L, countDiagCode(rt, "DEFERRED_EVENT_FAIL"), "i903/burst: zero DEFERRED_EVENT_FAIL");
                checkEq(0L, countDiagCode(rt, HostCoreRuntime.DIAG_HOOK_REENTRY_SKIPPED),
                    "i903/burst: zero HOOK_REENTRY_SKIPPED");
            } finally {
                rt.shutdown();
            }
        }

        // 2. Standalone host_call (without native dispatch) also rejects dispatchFeaturePlace, and
        //    onServerTick drains deferred tasks even when HOOK_SERVER_TICK is not subscribed.
        {
            Path gd = Files.createDirectories(tmp.resolve("i903-no-tick-hook"));
            MockBackend be = new MockBackend();
            be.hooksMask = HostCoreRuntime.EXT_HOOK_ACTIVE_BIT | HostAbi.HOOK_BLOCK_PLACE;
            HostCoreRuntime rt = new HostCoreRuntime(be, gd, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i903/notick: init");
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, be.hooksMask);
                rt.syncHooksMask();
                AtomicInteger featCount = new AtomicInteger(0);
                be.onDispatchHook = (fa, hb) -> {
                    if (hb == featureWord) featCount.incrementAndGet();
                    return 0;
                };
                rt.setHostSyncCallHandler((op, in, inLen, out, outCap) -> {
                    checkEq(0, rt.dispatchFeaturePlace(featureHash, 0, 0, 64, 0, 1L, -64, 319, 0, 0, 0L, null),
                        "i903/notick: standalone host call skips dispatchFeaturePlace");
                    return 0;
                });
                checkEq(0, be.boundSyncHandler.onHostSyncCall(
                    HostCallCodec.HC_FEATURE_SET_BLOCK, new byte[0], 0, new byte[1], 1),
                    "i903/notick: host call ok");
                checkEq(0, featCount.get(), "i903/notick: feature not dispatched during host call");

                AtomicInteger ran = new AtomicInteger(0);
                for (int i = 0; i < 300; i++) {
                    rt.deferPostDispatch(ran::incrementAndGet);
                }
                rt.onServerTick(null);
                checkEq(256, ran.get(), "i903/notick: tick 1 drains 256 without HOOK_SERVER_TICK");
                rt.onServerTick(null);
                checkEq(300, ran.get(), "i903/notick: tick 2 drains remaining 44");
            } finally {
                rt.shutdown();
            }
        }

        // 3. Deferred tasks run strictly outside eventContextLock and after outer hook mailboxes
        //    are read and restored (dispatchCommandExec and dispatchCombatDamageAmount), including
        //    a deferred EV_BLOCK_PLACE that triggers drainServerCommandsForActor.
        {
            Path gd = Files.createDirectories(tmp.resolve("i903-unlocked"));
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_COMMAND_EXEC | HostAbi.HOOK_COMBAT_DAMAGE | HostAbi.HOOK_BLOCK_PLACE;
            HostCoreRuntime rt = new HostCoreRuntime(be, gd, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i903/unlocked: init");
                OffHeapRegion frame = rt.hostFrame();
                AtomicBoolean heldInCmdDeferred = new AtomicBoolean(true);
                AtomicInteger statusLenInCmdDeferred = new AtomicInteger(-1);
                AtomicBoolean heldInCombatDeferred = new AtomicBoolean(true);
                AtomicBoolean heldInCmdListener = new AtomicBoolean(true);
                AtomicInteger cmdListenerCalls = new AtomicInteger(0);
                rt.setBlockDefIdResolver(new WorldEventGate.DefIdResolver() {
                    @Override public int resolveDefId(Object obj) { return 7; }
                    @Override public int resolveStateMeta(Object obj) { return 0; }
                });
                rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                    @Override
                    public boolean onServerCommand(int opcode, int flags, byte[] payload, int off, int len) {
                        heldInCmdListener.set(rt.holdsEventContextLockForTest());
                        cmdListenerCalls.incrementAndGet();
                        return true;
                    }
                });
                be.onDispatchHook = (fa, hb) -> {
                    if (hb == HostAbi.HOOK_COMMAND_EXEC) {
                        rt.deferPostDispatch(() -> {
                            heldInCmdDeferred.set(rt.holdsEventContextLockForTest());
                            statusLenInCmdDeferred.set(frame.getInt(HostAbi.HF_STATUS_LEN));
                        });
                        rt.deferPostDispatch(() -> rt.onBlockEvent(
                            false, false, HostAbi.EV_BLOCK_PLACE, 0L, 0, 1, 64, 1, 1, "blk", 0, false, null, 0));
                    } else if (hb == HostAbi.HOOK_COMBAT_DAMAGE) {
                        frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, 12.5f);
                        rt.deferPostDispatch(() -> {
                            heldInCombatDeferred.set(rt.holdsEventContextLockForTest());
                            // Would clobber dispatchCombatDamageAmount's return value if drained under the lock.
                            frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, 99.0f);
                        });
                    } else if (hb == HostAbi.HOOK_BLOCK_PLACE) {
                        // Queue a server command handled by drainServerCommandsForActor after onBlockEvent.
                        byte[] cmd = new byte[] { 's', 'a', 'y', '!' };
                        check(rt.rings().serverCmd.tryPush(
                            HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, cmd, 0, cmd.length)),
                            "i903/unlocked: push CMD_EXEC");
                    }
                    return 0;
                };

                rt.dispatchCommandExec(1L, 4, "place feature test:tree");
                check(!heldInCmdDeferred.get(), "i903/unlocked: cmd deferred task outside eventContextLock");
                checkEq(0, statusLenInCmdDeferred.get(), "i903/unlocked: HF_STATUS_LEN restored before drain");
                checkEq(1, cmdListenerCalls.get(), "i903/unlocked: server cmd from deferred block event ran");
                check(!heldInCmdListener.get(), "i903/unlocked: server cmd listener outside eventContextLock");

                float dmg = rt.dispatchCombatDamageAmount(1L, 2L, 0x10L, 5.0f, 0);
                check(dmg == 12.5f, "i903/unlocked: combat outAmt read before deferred task (got " + dmg + ")");
                check(!heldInCombatDeferred.get(), "i903/unlocked: combat deferred task outside eventContextLock");
            } finally {
                rt.shutdown();
            }
        }

        // 4. Throwing task logs DEFERRED_EVENT_FAIL without wedging the guard; self-re-enqueueing
        //    task stops at 256; shutdown clears remaining queued tasks.
        {
            Path gd = Files.createDirectories(tmp.resolve("i903-fault-and-loop"));
            MockBackend be = new MockBackend();
            be.hooksMask = HostAbi.HOOK_SERVER_TICK;
            HostCoreRuntime rt = new HostCoreRuntime(be, gd, HostAbi.MC_26_4_1, true, false, true);
            try {
                check(rt.init(0L), "i903/fault: init");
                AtomicInteger afterThrow = new AtomicInteger(0);
                rt.deferPostDispatch(() -> {
                    rt.dispatchIfActive(HostAbi.HOOK_SERVER_TICK);
                    throw new IllegalStateException("boom");
                });
                rt.deferPostDispatch(afterThrow::incrementAndGet);
                rt.dispatchIfActive(HostAbi.HOOK_SERVER_TICK);
                checkEq(1L, countDiagCode(rt, "DEFERRED_EVENT_FAIL"), "i903/fault: logged DEFERRED_EVENT_FAIL");
                checkEq(1, afterThrow.get(), "i903/fault: subsequent task still ran");

                AtomicInteger selfRuns = new AtomicInteger(0);
                Runnable[] self = new Runnable[1];
                self[0] = () -> {
                    selfRuns.incrementAndGet();
                    rt.deferPostDispatch(self[0]);
                };
                rt.deferPostDispatch(self[0]);
                rt.dispatchIfActive(HostAbi.HOOK_SERVER_TICK);
                checkEq(256, selfRuns.get(), "i903/fault: self-re-enqueueing task capped at 256");
            } finally {
                rt.shutdown();
            }
        }
    }

    private static void deleteRecursive(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}