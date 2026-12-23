package com.marrow.hostcore;

import com.marrow.hostcore.SyntheticMvmap.MvEntry;
import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.HostNetPayloadBridge.DecodedPayload;
import com.marrow.hostcore.MarrowPayloadFactory.PayloadClasses;
import java.util.concurrent.locks.LockSupport;
import com.marrow.hostcore.PortMirrorContainer.Slot;
import com.marrow.hostcore.PortMirrorContainer.Store;
import com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import com.marrow.hostcore.ProxyBlockFactory.BlockSpec;
import com.marrow.hostcore.ProxyBlockFactory.BlockStateSpec;
import com.marrow.hostcore.ProxyBlockFactory.BlockSymbols;
import com.marrow.hostcore.ProxyBlockFactory.ClassWriter8;
import com.marrow.hostcore.ProxyBlockFactory.FluidHandler;
import com.marrow.hostcore.ProxyBlockFactory.PlacementHandler;
import com.marrow.hostcore.ProxyBlockFactory.PosResolver;
import com.marrow.hostcore.ProxyBlockFactory.PropertyResolver;
import com.marrow.hostcore.ProxyBlockFactory.ShapeBuilder;
import com.marrow.hostcore.ProxyBlockFactory.StackCodec;
import com.marrow.hostcore.ProxyBlockFactory.StateExtractor;
import com.marrow.hostcore.ProxyBlockFactory.StatePropDef;
import com.marrow.hostcore.ProxyBlockFactory.StatePropTable;
import com.marrow.hostcore.ProxyBlockFactory.TileEntityFactory17;
import com.marrow.hostcore.ProxyItemFactory.AttributeSpec;
import com.marrow.hostcore.ProxyItemFactory.BoundItemSpec;
import com.marrow.hostcore.ProxyItemFactory.EnergyProvider;
import com.marrow.hostcore.ProxyItemFactory.EquippableSpec;
import com.marrow.hostcore.ProxyItemFactory.FoodSpec;
import com.marrow.hostcore.ProxyItemFactory.ItemActionEvent;
import com.marrow.hostcore.ProxyItemFactory.ItemActionHandler;
import com.marrow.hostcore.ProxyItemFactory.ItemKind;
import com.marrow.hostcore.ProxyItemFactory.ItemSpec;
import com.marrow.hostcore.ProxyItemFactory.ItemSymbols;
import com.marrow.hostcore.ProxyItemFactory.PropertiesTarget;
import com.marrow.hostcore.ProxyItemFactory.ToolSpec;
import com.marrow.hostcore.ProxyItemFactory.UseOnTarget;
import com.marrow.hostcore.ProxyItemFactory.UseOnTargetListener;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.CRC32;

import static com.marrow.hostcore.HostAbi.HOOK_BLOCK_BREAK;
import static com.marrow.hostcore.HostAbi.HOOK_BLOCK_INTERACT;
import static com.marrow.hostcore.HostAbi.HOOK_BLOCK_PLACE;
import static com.marrow.hostcore.HostAbi.HOOK_ITEM_ACTION;
import static com.marrow.hostcore.HostAbi.MC_1_21_1;
import static com.marrow.hostcore.HostAbi.MC_1_7_10;
import static com.marrow.hostcore.HostAbi.MC_26_1_2;
import static com.marrow.hostcore.HostAbi.OUT_CANCEL_EVENT;
import static com.marrow.hostcore.HostAbi.OUT_CANCEL_INTERACT;

/**
 * Pure Java 8 standalone test suite for {@link ProxyBlockFactory} and {@link ProxyItemFactory}.
 *
 * <p>On JDK 24+, verifies every generated classfile via {@code java.lang.classfile.ClassFile#verify}
 * using reflection with a real hierarchy resolver covering both synthetic test bases and canonical
 * Minecraft 1.7.10, 1.21.1, and 26.1.2 class hierarchies.
 */
public final class ProxyFactoryTest {
    private static int passed;
    private static int verifiedClassfiles;
    private static volatile Object gcKeepAlive;

    private ProxyFactoryTest() {}

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors("expected-test-failure", "expected-vme", "asLong boom", "FakeBrokenAabb17.a(");
        Verifier24 verifier = Verifier24.create();
        try {
            testCanonicalClassfilesAndVerification(verifier);
            testGeneratedStringRepresentableEnum(verifier);
            testMcntMbspStatePropParserAndAdversarial();
            testSyntheticBlock26Runtime(verifier);
            testSyntheticBlock121Runtime(verifier);
            testSyntheticBlockAndTile17Runtime(verifier);
            testItemDef88All88BytesBinding();
            testSyntheticItem26Runtime(verifier);
            testSyntheticItem121And17Runtime(verifier);
            testMarrowBridgePatchPlanLinkageAndExtraDispatcher();
            testProxyBlockPreSuperFieldInit(verifier);
            testItemActionLogicalSideGuard(verifier);
            testEnumCacheScopedByClassLoader();
            testPayloadFactoryReleasesRetiredChildClassLoader();
            testClientRenderLayers(verifier);
            testDefaultBlockStateRegistration(verifier);
            testExplicitMbspDefaultOverridesStateBits(verifier);
            testAxisPlacementFromClickedFace();
            testCustomDirectionPlacementOrientation();
            testMc21PatchPlanGbufferHooks(verifier);
            testUseOnTargetExtractionAndDispatch(verifier);
            testUntargetedItemUseClearsPriorTarget(verifier);
            testHostNetPayloadBridge();
            testVanillaRegistryCatalogBlockLookups();
            testStbVorbisDecoderPreservesPcmPositionOnFree();
            testCollisionBox17EmptyVsFallback(verifier);
            testCreativeTabDefIdZeroRoutesToTools();
            testMsh2EmbeddedBlockIndexBounds();
            testShapeCacheReloadDoesNotRetainStaleGeometry();
            testSoundBufferInvalidationOnReplaceAndPackReload();
        } finally {
            resetAll();
        }
        String spec = System.getProperty("java.specification.version", "8");
        if (verifier != null) {
            check(verifiedClassfiles >= 20, "expected >= 20 verified classfiles, got " + verifiedClassfiles);
            System.out.println("[ProxyFactoryTest] PASS: " + passed + " checks, "
                    + verifiedClassfiles + " classfiles verified via ClassFile.of().verify() (JDK " + spec + ")");
        } else {
            System.out.println("[ProxyFactoryTest] PASS: " + passed + " checks (JRE " + spec
                    + ", ClassFile API unavailable)");
        }
    }

    private static void resetAll() {
        ProxyBlockFactory.resetRuntimeStateForTest();
        ProxyItemFactory.resetRuntimeStateForTest();
        MarrowBridge.dispatcher = null;
        MarrowBridge.extraDispatcher = null;
        MarrowBridge.hooks17 = null;
        MarrowBridge.errorSink = null;
        MarrowBridge.activeHooksMask = 0L;
        MarrowBridge.clearBlockShapes();
        MarrowBridge.resetErrorsForTest();
    }

    // -----------------------------------------------------------------------
    // 1. Canonical 1.7.10 / 1.21.1 / 26.1.2 classfile structure + verification
    // -----------------------------------------------------------------------

    private static void testCanonicalClassfilesAndVerification(Verifier24 verifier) throws Exception {
        SymbolTable id26 = SymbolTable.identity(MC_26_1_2);

        byte[] blk26Plain = ProxyBlockFactory.generate(MC_26_1_2, id26, false);
        ClassInfo i26p = parseClass(blk26Plain);
        eq(52, i26p.major, "ProxyBlock_26_1_2 major == 52");
        eq(0, i26p.minor, "ProxyBlock_26_1_2 minor == 0");
        eq("com/marrow/generated/ProxyBlock_26_1_2", i26p.thisName, "26.1.2 internal name");
        eq("net/minecraft/world/level/block/Block", i26p.superName, "26.1.2 super");
        check(i26p.interfaces.equals(Collections.singletonList("net/minecraft/world/WorldlyContainerHolder")),
                "26.1.2 plain implements WorldlyContainerHolder only");
        check(i26p.hasPublicFinalIntField("marrowDefId"), "26.1.2 marrowDefId field");
        check(i26p.methods.containsKey("getAnalogOutputSignal:(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)I"),
                "26.1.2 getAnalogOutputSignal has 4-arg signature with Direction");
        check(!i26p.methods.containsKey("getFluidState:(Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/material/FluidState;"),
                "26.1.2 plain omits getFluidState");
        check(i26p.methodHasStackMap("useItemOn"), "26.1.2 useItemOn has StackMapTable");
        check(i26p.methodHasStackMap("useWithoutItem"), "26.1.2 useWithoutItem has StackMapTable");
        check(i26p.methodHasStackMap("getContainer"), "26.1.2 getContainer has StackMapTable");
        check(i26p.methodHasStackMap("getShape"), "26.1.2 getShape has StackMapTable");
        check(i26p.methodHasStackMap("getStateForPlacement"), "26.1.2 getStateForPlacement has StackMapTable");
        verify(verifier, "ProxyBlock_26_1_2(plain)", blk26Plain);

        byte[] blk26Wl = ProxyBlockFactory.generate(MC_26_1_2, id26, true);
        ClassInfo i26w = parseClass(blk26Wl);
        eq(52, i26w.major, "ProxyBlock_26_1_2 wl major == 52");
        check(i26w.interfaces.contains("net/minecraft/world/WorldlyContainerHolder"), "26.1.2 wl has holder");
        check(i26w.interfaces.contains("net/minecraft/world/level/block/SimpleWaterloggedBlock"), "26.1.2 wl has SimpleWaterloggedBlock");
        check(i26w.methods.containsKey("getFluidState:(Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/material/FluidState;"),
                "26.1.2 wl emits getFluidState");
        verify(verifier, "ProxyBlock_26_1_2(wl)", blk26Wl);

        byte[] blk121Plain = ProxyBlockFactory.generate(MC_1_21_1, null, false);
        ClassInfo i121p = parseClass(blk121Plain);
        eq("com/marrow/generated/ProxyBlock_1_21_1", i121p.thisName, "1.21.1 internal name");
        eq("dfy", i121p.superName, "1.21.1 super dfy");
        check(i121p.interfaces.equals(Collections.singletonList("bre")), "1.21.1 plain implements bre");
        check(i121p.methods.containsKey("a:(Ldtc;Ldcw;Ljd;)I"), "1.21.1 getAnalogOutputSignal is 3-arg a(dtc,dcw,jd)I");
        check(i121p.methods.containsKey("c_:(Ldtc;)Z"), "1.21.1 hasAnalogOutputSignal is c_(dtc)Z");
        check(i121p.methods.containsKey("a:(Lcuq;Ldtc;Ldcw;Ljd;Lcmx;Lbqq;Lewy;)Lbqt;"), "1.21.1 useItemOn returns bqt");
        verify(verifier, "ProxyBlock_1_21_1(plain)", blk121Plain);

        byte[] blk121Wl = ProxyBlockFactory.generate(MC_1_21_1, null, true);
        ClassInfo i121w = parseClass(blk121Wl);
        check(i121w.interfaces.contains("dna"), "1.21.1 wl implements dna (SimpleWaterloggedBlock)");
        check(i121w.methods.containsKey("b_:(Ldtc;)Lepe;"), "1.21.1 wl emits b_(dtc)epe");
        verify(verifier, "ProxyBlock_1_21_1(wl)", blk121Wl);

        byte[] blk17 = ProxyBlockFactory.generate(MC_1_7_10, null, false);
        ClassInfo i17 = parseClass(blk17);
        eq("com/marrow/generated/ProxyBlock_1_7_10", i17.thisName, "1.7.10 internal name");
        eq("aji", i17.superName, "1.7.10 super aji");
        check(i17.interfaces.equals(Collections.singletonList("akw")), "1.7.10 implements akw (ITileEntityProvider)");
        check(i17.methods.containsKey("a:(Lahb;I)Laor;"), "1.7.10 createNewTileEntity");
        check(i17.methods.containsKey("M:()Z"), "1.7.10 hasComparatorInputOverride");
        check(i17.methods.containsKey("g:(Lahb;IIII)I"), "1.7.10 getComparatorInputOverride");
        verify(verifier, "ProxyBlock_1_7_10", blk17);

        byte[] tile17 = ProxyBlockFactory.generatePassiveTile17(null);
        ClassInfo it17 = parseClass(tile17);
        eq("com/marrow/generated/ProxyTile_1_7_10", it17.thisName, "1.7.10 tile internal name");
        eq("aor", it17.superName, "1.7.10 tile super aor");
        check(it17.interfaces.equals(Collections.singletonList("rl")), "1.7.10 tile implements rl (ISidedInventory)");
        check(it17.methods.containsKey("h:()V"), "1.7.10 tile no-op updateEntity");
        check(it17.methods.containsKey("c:(I)[I"), "1.7.10 tile getSlotsForFace");
        verify(verifier, "ProxyTile_1_7_10", tile17);

        byte[] item26 = ProxyItemFactory.generate(MC_26_1_2, id26);
        ClassInfo ii26 = parseClass(item26);
        eq(52, ii26.major, "ProxyItem_26_1_2 major == 52");
        eq("com/marrow/generated/ProxyItem_26_1_2", ii26.thisName, "ProxyItem_26_1_2 name");
        eq("net/minecraft/world/item/Item", ii26.superName, "ProxyItem_26_1_2 super");
        check(ii26.hasPublicFinalIntField("marrowDefId"), "ProxyItem_26_1_2 marrowDefId");
        check(ii26.methodHasStackMap("use"), "ProxyItem_26_1_2 use has StackMapTable");
        check(ii26.methodHasStackMap("useOn"), "ProxyItem_26_1_2 useOn has StackMapTable");
        check(ii26.methodHasStackMap("isFoil"), "ProxyItem_26_1_2 isFoil has StackMapTable");
        check(ii26.methodHasStackMap("getBarWidth"), "ProxyItem_26_1_2 getBarWidth has StackMapTable");
        verify(verifier, "ProxyItem_26_1_2", item26);

        byte[] item121 = ProxyItemFactory.generate(MC_1_21_1, null);
        verify(verifier, "ProxyItem_1_21_1", item121);
        byte[] item17 = ProxyItemFactory.generate(MC_1_7_10, null);
        verify(verifier, "ProxyItem_1_7_10", item17);

        verify(verifier, "ProxyBlockItem_26_1_2", ProxyItemFactory.generateBlockItem(MC_26_1_2, id26));
        verify(verifier, "ProxyBlockItem_1_21_1", ProxyItemFactory.generateBlockItem(MC_1_21_1, null));
        verify(verifier, "ProxyBlockItem_1_7_10", ProxyItemFactory.generateBlockItem(MC_1_7_10, null));

        byte[] armor26 = ProxyItemFactory.generateArmorItem(MC_26_1_2, id26);
        eq("net/minecraft/world/item/Item", parseClass(armor26).superName, "26.1.2 armor extends Item (EQUIPPABLE)");
        verify(verifier, "ProxyArmorItem_26_1_2", armor26);

        byte[] armor121 = ProxyItemFactory.generateArmorItem(MC_1_21_1, null);
        ClassInfo ia121 = parseClass(armor121);
        eq("csf", ia121.superName, "1.21.1 armor extends csf (ArmorItem)");
        check(ia121.methods.containsKey("k:()I"), "1.21.1 armor getDefense override");
        check(ia121.methods.containsKey("l:()F"), "1.21.1 armor getToughness override");
        verify(verifier, "ProxyArmorItem_1_21_1", armor121);

        byte[] armor17 = ProxyItemFactory.generateArmorItem(MC_1_7_10, null);
        eq("abb", parseClass(armor17).superName, "1.7.10 armor extends abb (ItemArmor)");
        verify(verifier, "ProxyArmorItem_1_7_10", armor17);
    }

    // -----------------------------------------------------------------------
    // 2. Generated StringRepresentable enum for PROP_ENUM
    // -----------------------------------------------------------------------

    private static void testGeneratedStringRepresentableEnum(Verifier24 verifier) throws Exception {
        String ename = "com/marrow/generated/TestModeEnum";
        String iface = FakeStringRep.class.getName().replace('.', '/');
        byte[] bytes = ProxyBlockFactory.generateStringRepresentableEnum(
                ename, iface, "getSerializedName", new String[] { "idle", "2fast", "active", "active" });
        verify(verifier, "TestModeEnum", bytes);
        Class<?> cls = ProxyBlockFactory.defineClass(ProxyFactoryTest.class.getClassLoader(), ename, bytes);
        check(cls.isEnum(), "generated class is enum");
        check(FakeStringRep.class.isAssignableFrom(cls), "generated enum implements StringRepresentable");
        Object[] consts = cls.getEnumConstants();
        eq(4, consts.length, "4 enum constants");
        eq("IDLE", ((Enum<?>) consts[0]).name(), "const 0 name");
        eq("_2FAST", ((Enum<?>) consts[1]).name(), "const 1 digit prefix");
        eq("ACTIVE", ((Enum<?>) consts[2]).name(), "const 2 name");
        eq("ACTIVE_2", ((Enum<?>) consts[3]).name(), "const 3 deduplicated name");
        eq("idle", ((FakeStringRep) consts[0]).getSerializedName(), "const 0 serialized");
        eq("2fast", ((FakeStringRep) consts[1]).getSerializedName(), "const 1 serialized");
        Object[] viaValues = (Object[]) cls.getMethod("values").invoke(null);
        eq(4, viaValues.length, "values() length");
        check(cls.getMethod("valueOf", String.class).invoke(null, "IDLE") == consts[0], "valueOf matches");
    }

    // -----------------------------------------------------------------------
    // 3. MCNT v1 TBL_STATE_PROP + MBSP parser + adversarial checks
    // -----------------------------------------------------------------------

    private static void testMcntMbspStatePropParserAndAdversarial() {
        byte[] mcnt = buildMcntWithMbsp(
                new int[] { ProxyBlockFactory.STATE_FACING, ProxyBlockFactory.STATE_WATERLOGGED },
                new int[] { ProxyBlockFactory.BLK_EMITS_REDSTONE, ProxyBlockFactory.BLK_WATERLOGGABLE },
                new PropInput[] {
                    new PropInput("mekanism:mode", "off,low,high", ProxyBlockFactory.PROP_ENUM, 2, 3, 0, 1),
                    new PropInput("mekanism:heat", "", ProxyBlockFactory.PROP_INT, 3, 5, 1, 0),
                    new PropInput("mekanism:active", "", ProxyBlockFactory.PROP_BOOL, 1, 2, 0, 0),
                },
                new int[][] {
                    { 0, 0, 2 }, // block 0 -> mode, active
                    { 1, 1 },    // block 1 -> heat
                });

        StatePropTable tbl = ProxyBlockFactory.parseStatePropsFromMcnt(mcnt);
        eq(3, tbl.propertyCount(), "3 state props");
        eq(2, tbl.blockCount(), "2 blocks");
        eq(2, tbl.linkedBlockCount(), "2 linked blocks");
        eq(ProxyBlockFactory.STATE_FACING, tbl.blockStateBits(0), "blk 0 stateBits");
        eq(ProxyBlockFactory.BLK_EMITS_REDSTONE, tbl.blockFlags(0), "blk 0 flags");

        StatePropDef[] b0 = tbl.propertiesForBlock(0);
        eq(2, b0.length, "blk 0 has 2 MBSP props");
        eq("mode", b0[0].propertyName, "blk 0 prop 0 short name");
        eq("mekanism:mode", b0[0].fullId, "blk 0 prop 0 fullId");
        eq(ProxyBlockFactory.PROP_ENUM, b0[0].kind, "blk 0 prop 0 kind");
        check(Arrays.equals(new String[] { "off", "low", "high" }, b0[0].enumValues), "blk 0 prop 0 enum values");
        eq(1, b0[0].defaultVal, "blk 0 prop 0 defaultVal");
        eq("active", b0[1].propertyName, "blk 0 prop 1 short name");

        StatePropDef[] b1 = tbl.propertiesForBlock(1);
        eq(1, b1.length, "blk 1 has 1 MBSP prop");
        eq("heat", b1[0].propertyName, "blk 1 prop 0 name");
        eq(1, b1[0].minVal, "blk 1 prop 0 minVal");
        eq(5, b1[0].valueCount, "blk 1 prop 0 valueCount");

        // Adversarial: bad MBSP magic
        int mbspOff = le32(mcnt, ProxyBlockFactory.MCNT_HEADER_BYTES + 15 * 16 + 12);
        byte[] badMagic = mcnt.clone();
        badMagic[mbspOff] = 'X';
        expectIllegalArg(badMagic, "bad MBSP magic");

        // Adversarial: unaligned MBSP offset
        byte[] unaligned = mcnt.clone();
        putU32Le(unaligned, ProxyBlockFactory.MCNT_HEADER_BYTES + 15 * 16 + 12, mbspOff + 4);
        expectIllegalArg(unaligned, "unaligned MBSP offset");

        // Adversarial: non-zero reserved byte on entry 0
        byte[] badRes = mcnt.clone();
        badRes[mbspOff + 16 + 7] = 1;
        expectIllegalArg(badRes, "non-zero MBSP reserved byte");

        // Adversarial: out-of-order block_idx
        byte[] unsorted = mcnt.clone();
        putU32Le(unsorted, mbspOff + 16 + 0, 1);
        putU32Le(unsorted, mbspOff + 16 + 8, 0);
        expectIllegalArg(unsorted, "unsorted MBSP block_idx");

        // Adversarial: property index out of bounds
        byte[] badIdx = mcnt.clone();
        putU32Le(badIdx, mbspOff + 16 + 16, 99);
        expectIllegalArg(badIdx, "OOB MBSP property index");

        // Adversarial: MBSP overlaps MSH2
        byte[] overlap = mcnt.clone();
        putU32Le(overlap, 8, ProxyBlockFactory.MCNT_FLAG_BLOCK_STATE_PROPS | ProxyBlockFactory.MCNT_FLAG_BLOCK_SHAPES_V2);
        putU32Le(overlap, ProxyBlockFactory.MCNT_HEADER_BYTES + 16 + 12, mbspOff);
        expectIllegalArg(overlap, "MBSP overlapping MSH2");
    }

    private static void expectIllegalArg(byte[] mcnt, String label) {
        try {
            ProxyBlockFactory.parseStatePropsFromMcnt(mcnt);
            throw new AssertionError("expected IllegalArgumentException for: " + label);
        } catch (IllegalArgumentException expected) {
            passed++;
        }
    }

    // -----------------------------------------------------------------------
    // 4. Runtime synthetic ProxyBlock_26_1_2 (plain + waterlogged)
    // -----------------------------------------------------------------------

    private static void testSyntheticBlock26Runtime(Verifier24 verifier) throws Exception {
        resetAll();
        BlockSymbols syms = syntheticBlockSymbols(MC_26_1_2);
        byte[] plainBytes = ProxyBlockFactory.generate(BlockSpec.builder(MC_26_1_2)
                .className("com/marrow/generated/SynthBlock_26")
                .waterlogged(false)
                .symbols(syms)
                .build());
        byte[] wlBytes = ProxyBlockFactory.generate(BlockSpec.builder(MC_26_1_2)
                .className("com/marrow/generated/SynthBlock_26_WL")
                .waterlogged(true)
                .symbols(syms)
                .build());
        verify(verifier, "SynthBlock_26", plainBytes);
        verify(verifier, "SynthBlock_26_WL", wlBytes);

        ClassLoader cl = ProxyFactoryTest.class.getClassLoader();
        Class<?> plainCls = ProxyBlockFactory.defineClass(cl, "com.marrow.generated.SynthBlock_26", plainBytes);
        Class<?> wlCls = ProxyBlockFactory.defineClass(cl, "com.marrow.generated.SynthBlock_26_WL", wlBytes);

        check(FakeWorldlyContainerHolder.class.isAssignableFrom(plainCls), "plain implements holder");
        check(!FakeSimpleWaterloggedBlock.class.isAssignableFrom(plainCls), "plain omits waterlogged iface");
        check(FakeSimpleWaterloggedBlock.class.isAssignableFrom(wlCls), "wl implements SimpleWaterloggedBlock");

        Field fDef = plainCls.getField("marrowDefId");
        int mods = fDef.getModifiers();
        check(Modifier.isPublic(mods) && Modifier.isFinal(mods) && fDef.getType() == int.class,
                "marrowDefId is public final int");

        // Dynamic MCNT MBSP state properties registered before ctor runs!
        byte[] mcnt = buildMcntWithMbsp(
                new int[] { ProxyBlockFactory.STATE_FACING | ProxyBlockFactory.STATE_LIT,
                            ProxyBlockFactory.STATE_FACING_6 | ProxyBlockFactory.STATE_WATERLOGGED },
                new int[] { ProxyBlockFactory.BLK_EMITS_REDSTONE, ProxyBlockFactory.BLK_WATERLOGGABLE },
                new PropInput[] {
                    new PropInput("laserio:channel", "", ProxyBlockFactory.PROP_INT, 4, 16, 0, 0),
                    new PropInput("laserio:mode", "in,out,stock", ProxyBlockFactory.PROP_ENUM, 2, 3, 0, 0),
                },
                new int[][] { { 0, 0, 1 }, { 1, 0 } });
        ProxyBlockFactory.registerStatePropsFromMcnt(mcnt);
        ProxyBlockFactory.setPropertyResolver(new PropertyResolver() {
            @Override
            public Object resolve(StatePropDef def, int versionTag) {
                return new FakeProperty(def.propertyName, def.kind);
            }
        });

        FakeBlock blk0;
        ProxyBlockFactory.beginBlockInit(0);
        try {
            blk0 = (FakeBlock) plainCls.getConstructor(FakeBlockProps.class, int.class)
                    .newInstance(new FakeBlockProps(), Integer.valueOf(0));
        } finally {
            ProxyBlockFactory.endBlockInit();
        }
        eq(0, fDef.getInt(blk0), "blk0 marrowDefId == 0");
        check(blk0.recordedProps.contains("channel"), "blk0 has MBSP channel prop");
        check(blk0.recordedProps.contains("mode"), "blk0 has MBSP mode prop");
        check(blk0.recordedProps.contains("facing"), "blk0 has facing prop");
        check(blk0.recordedProps.contains("lit"), "blk0 has lit prop");
        eq(4, blk0.recordedProps.size(), "blk0 exact 4 deduplicated props");

        FakeBlock blk1;
        ProxyBlockFactory.beginBlockInit(1);
        try {
            blk1 = (FakeBlock) wlCls.getConstructor(FakeBlockProps.class, int.class)
                    .newInstance(new FakeBlockProps(), Integer.valueOf(1));
        } finally {
            ProxyBlockFactory.endBlockInit();
        }
        eq(1, wlCls.getField("marrowDefId").getInt(blk1), "blk1 marrowDefId == 1");
        check(blk1.recordedProps.contains("waterlogged"), "blk1 has waterlogged prop");

        // getStateForPlacement (FACING opposite of look + WATERLOGGED)
        ProxyBlockFactory.setPlacementHandler(new PlacementHandler() {
            @Override
            public Object computePlacementState(
                    Object block, int defId, BlockStateSpec spec, Object baseState, Object context, int versionTag) {
                FakeBlockState st = new FakeBlockState(((FakeBlockState) baseState).block,
                        ((FakeBlockState) baseState).facing, ((FakeBlockState) baseState).waterlogged);
                FakePlaceContext ctx = (FakePlaceContext) context;
                int sb = spec != null ? spec.stateBits : 0;
                int f = ProxyBlockFactory.computePlacementFacing(sb, ctx.nearestLook, ctx.horizontalLook);
                if (f >= 0) {
                    st.facing = f;
                }
                if (spec != null && spec.isWaterlogged()) {
                    st.waterlogged = ctx.inWater;
                }
                return st;
            }
        });
        FakeBlockState p0 = blk0.getStateForPlacement(
                new FakePlaceContext(Msh2ShapeReader.FACE_UP, Msh2ShapeReader.FACE_NORTH, true));
        eq(Msh2ShapeReader.FACE_SOUTH, p0.facing, "4-way placement flips NORTH -> SOUTH");
        check(!p0.waterlogged, "plain block stays dry");

        FakeBlockState p1 = blk1.getStateForPlacement(
                new FakePlaceContext(Msh2ShapeReader.FACE_DOWN, Msh2ShapeReader.FACE_EAST, true));
        eq(Msh2ShapeReader.FACE_UP, p1.facing, "6-way placement flips DOWN -> UP");
        check(p1.waterlogged, "waterlogged block set waterlogged=true in water");

        FakeBlockState p1Dry = blk1.getStateForPlacement(
                new FakePlaceContext(Msh2ShapeReader.FACE_WEST, Msh2ShapeReader.FACE_WEST, false));
        eq(Msh2ShapeReader.FACE_EAST, p1Dry.facing, "6-way placement flips WEST -> EAST");
        check(!p1Dry.waterlogged, "waterlogged block stays dry out of water");

        blk0.returnNullPlacement = true;
        check(blk0.getStateForPlacement(new FakePlaceContext(2, 2, false)) == null,
                "getStateForPlacement propagates null from super");
        blk0.returnNullPlacement = false;

        // getFluidState on waterlogged block
        final FakeFluidState waterSource = new FakeFluidState("water_source");
        ProxyBlockFactory.setFluidHandler(new FluidHandler() {
            @Override
            public Object getFluidState(Object block, int defId, Object state, int versionTag) {
                return ((FakeBlockState) state).waterlogged ? waterSource : null;
            }
        });
        check(blk1.getFluidState(p1) == waterSource, "waterlogged=true returns water_source");
        check(blk1.getFluidState(p1Dry) == FakeFluidState.EMPTY, "waterlogged=false delegates to super EMPTY");

        // getShape / getCollisionShape -> Msh2ShapeReader rotated per-state compound VoxelShape
        byte[] msh2Bytes = buildMsh2Fixture();
        byte[] badEmptyMsh2 = msh2Bytes.clone();
        putU32Le(badEmptyMsh2, 40, 2);
        CRC32 badEmptyCrc = new CRC32();
        badEmptyCrc.update(badEmptyMsh2, 0, badEmptyMsh2.length - 4);
        putU32Le(badEmptyMsh2, badEmptyMsh2.length - 4, (int) badEmptyCrc.getValue());
        check(!Msh2ShapeReader.verify(badEmptyMsh2), "MSH2 verify rejects first_box=2 with box_count=0");
        check(Msh2ShapeReader.tryParse(badEmptyMsh2) == null, "MSH2 tryParse rejects first_box=2 with box_count=0");
        try {
            Msh2ShapeReader.parse(badEmptyMsh2);
            throw new AssertionError("expected IllegalArgumentException for MSH2 first_box=2 with box_count=0");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage() != null && expected.getMessage().contains("first_box"),
                    "MSH2 empty-span rejection cites first_box");
        }
        Msh2ShapeReader reader = Msh2ShapeReader.parse(msh2Bytes);
        ProxyBlockFactory.setShapeReader(reader);
        ProxyBlockFactory.setStateExtractor(new StateExtractor() {
            @Override public int stateKey(int defId, Object state, int versionTag) {
                return Msh2ShapeReader.STATE_DEFAULT;
            }
            @Override public int facing(int defId, Object state, int versionTag) {
                return ((FakeBlockState) state).facing;
            }
        });
        ProxyBlockFactory.setShapeBuilder(new ShapeBuilder() {
            @Override public Object empty() { return new FakeVoxelShape(new double[0][]); }
            @Override public Object box(double[] b) { return new FakeVoxelShape(new double[][] { b.clone() }); }
            @Override public Object union(Object a, Object b) {
                double[][] aa = ((FakeVoxelShape) a).boxes;
                double[][] bb = ((FakeVoxelShape) b).boxes;
                double[][] out = new double[aa.length + bb.length][];
                System.arraycopy(aa, 0, out, 0, aa.length);
                System.arraycopy(bb, 0, out, aa.length, bb.length);
                return new FakeVoxelShape(out);
            }
        });
        FakeVoxelShape sNorth = blk0.getShape(new FakeBlockState(blk0, Msh2ShapeReader.FACE_NORTH, false),
                new FakeBlockGetter(), new FakeBlockPos(0, 0, 0), new FakeCollisionContext());
        eq(2, sNorth.boxes.length, "compound outline shape has 2 boxes");
        // Box 0: quarter-pixel (0, 0, 0)..(32, 64, 16) = (0, 0, 0)..(0.5, 1.0, 0.25)
        approx(0.0, sNorth.boxes[0][0], "north box0 minX");
        approx(0.5, sNorth.boxes[0][3], "north box0 maxX");
        approx(0.25, sNorth.boxes[0][5], "north box0 maxZ");

        FakeVoxelShape sEast = blk0.getShape(new FakeBlockState(blk0, Msh2ShapeReader.FACE_EAST, false),
                new FakeBlockGetter(), new FakeBlockPos(0, 0, 0), new FakeCollisionContext());
        eq(2, sEast.boxes.length, "rotated EAST outline shape has 2 boxes");
        // Rotated NORTH->EAST: x' = 1 - z, z' = x => x in [0.75, 1.0], z in [0.0, 0.5]
        approx(0.75, sEast.boxes[0][0], "east box0 minX");
        approx(1.0, sEast.boxes[0][3], "east box0 maxX");
        approx(0.0, sEast.boxes[0][2], "east box0 minZ");
        approx(0.5, sEast.boxes[0][5], "east box0 maxZ");

        // Explicit empty collision shape on blk0 (0 boxes, never falls back to outline!)
        FakeVoxelShape c0 = blk0.getCollisionShape(new FakeBlockState(blk0, Msh2ShapeReader.FACE_NORTH, false),
                new FakeBlockGetter(), new FakeBlockPos(0, 0, 0), new FakeCollisionContext());
        eq(0, c0.boxes.length, "explicit empty collision shape has 0 boxes");

        // blk1 absent from MSH2 -> falls back to MarrowBridge.getBlockShapeBox (pixels -> blocks)
        MarrowBridge.registerBlockShape(1, 2.0, 0.0, 2.0, 14.0, 8.0, 14.0);
        FakeVoxelShape s1 = blk1.getShape(new FakeBlockState(blk1, Msh2ShapeReader.FACE_NORTH, false),
                new FakeBlockGetter(), new FakeBlockPos(0, 0, 0), new FakeCollisionContext());
        eq(1, s1.boxes.length, "fallback single box");
        approx(0.125, s1.boxes[0][0], "fallback minX 2/16");
        approx(0.5, s1.boxes[0][4], "fallback maxY 8/16");

        // getContainer + PortMirrorContainer + hasAnalogOutputSignal + getAnalogOutputSignal
        Store store = new Store();
        ProxyBlockFactory.setPortStore(store);
        ProxyBlockFactory.setPosResolver(new PosResolver() {
            @Override public int[] resolve(Object level, Object pos, int versionTag) {
                FakeBlockPos p = (FakeBlockPos) pos;
                return new int[] { 0, p.x, p.y, p.z };
            }
        });
        ProxyBlockFactory.setStackCodec(new FakeStackCodec());
        FakeBlockPos pos = new FakeBlockPos(10, 64, -5);
        FakeWorldlyContainerHolder holder = (FakeWorldlyContainerHolder) blk0;
        check(holder.getContainer(p0, new FakeLevelAccessor(), pos) == null, "no port -> getContainer null");
        check(blk0.hasAnalogOutputSignal(p0), "blk0 has BLK_EMITS_REDSTONE -> hasAnalogOutputSignal true");
        check(!blk1.hasAnalogOutputSignal(p1), "blk1 has no redstone flag -> hasAnalogOutputSignal false");
        eq(0, blk0.getAnalogOutputSignal(p0, new FakeLevel(), pos, FakeDirection.NORTH), "no port -> comparator 0");

        long ironHash = Xxh64.hash("minecraft:iron_ingot", 0L);
        PortMirrorContainer port = store.setPort(0, 10, 64, -5, PortMirrorContainer.FACE_NONE, 0,
                new Slot[] {
                    Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, ironHash, 32, 64, 0),
                    Slot.item(1, PortMirrorContainer.PORT_DIR_INSERT, 0L, 0, 64, 0),
                });
        // (0.5 + 0.0) / 2 = 0.25 -> floor(0.25 * 14) + 1 = 4
        eq(port.getComparatorLevel(), blk0.getAnalogOutputSignal(p0, new FakeLevel(), pos, FakeDirection.EAST),
                "comparator matches PortMirrorContainer.getComparatorLevel()");
        eq(4, blk0.getAnalogOutputSignal(p0, new FakeLevel(), pos, null), "comparator == 4 at 25% fill");

        FakeWorldlyContainer wc = holder.getContainer(p0, new FakeLevelAccessor(), pos);
        check(wc != null, "getContainer returns live wrapper");
        check(ProxyBlockFactory.unwrapPortContainer(wc) == port, "unwrap returns backing PortMirrorContainer");
        eq(2, wc.getContainerSize(), "wrapper size == 2");
        check(!wc.isEmpty(), "wrapper not empty");
        check(Arrays.equals(new int[] { 0, 1 }, wc.getSlotsForFace(FakeDirection.UP)), "slotsForFace UP");
        check(wc.canPlaceItemThroughFace(1, new FakeItemStack(ironHash, 4), FakeDirection.NORTH), "canPlace slot 1");
        check(!wc.canTakeItemThroughFace(1, new FakeItemStack(ironHash, 1), FakeDirection.DOWN), "cannot extract empty/insert-only slot 1");
        check(wc.canTakeItemThroughFace(0, new FakeItemStack(ironHash, 1), FakeDirection.DOWN), "canTake slot 0");
        FakeItemStack taken = wc.removeItem(0, 16);
        eq(16, taken.count, "removeItem took 16");
        eq(16L, port.getSlot(0).amount, "backing PortMirrorContainer decremented to 16");
        wc.setItem(1, new FakeItemStack(ironHash, 64));
        eq(64L, port.getSlot(1).amount, "setItem updated slot 1 to 64");
        eq(port.getComparatorLevel(), blk0.getAnalogOutputSignal(p0, new FakeLevel(), pos, FakeDirection.NORTH),
                "comparator updated after setItem");

        // useItemOn & useWithoutItem -> MarrowBridge.onBlockInteract
        final int[] interactReturn = new int[1];
        final int[] interactCalls = new int[1];
        final Object[] lastArgs = new Object[5];
        final int[] lifecycleCalls = new int[2];
        MarrowBridge.dispatcher = new StubDispatcher() {
            @Override
            public int onBlockInteract(int defId, Object stack, Object state, Object level,
                    Object p, Object player, Object hand, Object hit, int tag) {
                interactCalls[0]++;
                lastArgs[0] = Integer.valueOf(defId);
                lastArgs[1] = stack;
                lastArgs[2] = hand;
                lastArgs[3] = Integer.valueOf(tag);
                return interactReturn[0];
            }
            @Override
            public Object interactionResult(int code, int tag) {
                if (code == 2 || code == 3) return FakeInteractionResult.SUCCESS;
                if (code == 0) return FakeInteractionResult.CONSUME;
                return FakeInteractionResult.FAIL;
            }
            @Override
            public void onBlockPlace(int defId, Object st, Object lv, Object p, Object pl, Object sk, int tag) {
                lifecycleCalls[0]++;
            }
            @Override
            public void onBlockBreak(int defId, Object st, Object lv, Object p, boolean moved, int tag) {
                lifecycleCalls[1]++;
            }
        };

        FakeItemStack handStack = new FakeItemStack(ironHash, 1);
        FakeInteractionHand hand = FakeInteractionHand.MAIN_HAND;
        FakeBlockHitResult hit = new FakeBlockHitResult();
        FakePlayer player = new FakePlayer(handStack);
        FakeLevel level = new FakeLevel();

        // Hook bit clear -> super, zero calls
        MarrowBridge.activeHooksMask = 0L;
        interactReturn[0] = OUT_CANCEL_INTERACT;
        check(blk0.useItemOn(handStack, p0, level, pos, player, hand, hit) == FakeInteractionResult.PASS,
                "hook bit clear -> useItemOn returns super PASS");
        eq(0, interactCalls[0], "hook bit clear -> dispatcher not called");

        // Hook bit set: OUT_CANCEL_INTERACT -> SUCCESS, OUT_CANCEL_EVENT -> CONSUME, 0 -> PASS
        MarrowBridge.activeHooksMask = HOOK_BLOCK_INTERACT | HOOK_BLOCK_PLACE | HOOK_BLOCK_BREAK;
        interactReturn[0] = OUT_CANCEL_INTERACT;
        check(blk0.useItemOn(handStack, p0, level, pos, player, hand, hit) == FakeInteractionResult.SUCCESS,
                "useItemOn OUT_CANCEL_INTERACT -> SUCCESS");
        check(lastArgs[1] == handStack && lastArgs[2] == hand && Integer.valueOf(MC_26_1_2).equals(lastArgs[3]),
                "useItemOn forwards stack, hand, tag");

        interactReturn[0] = OUT_CANCEL_EVENT;
        check(blk0.useItemOn(handStack, p0, level, pos, player, hand, hit) == FakeInteractionResult.CONSUME,
                "useItemOn OUT_CANCEL_EVENT -> CONSUME");

        interactReturn[0] = 0;
        check(blk0.useItemOn(handStack, p0, level, pos, player, hand, hit) == FakeInteractionResult.PASS,
                "useItemOn 0 -> super PASS");

        interactReturn[0] = OUT_CANCEL_INTERACT;
        check(blk0.useWithoutItem(p0, level, pos, player, hit) == FakeInteractionResult.SUCCESS,
                "useWithoutItem OUT_CANCEL_INTERACT -> SUCCESS");
        check(lastArgs[1] == null && lastArgs[2] == null, "useWithoutItem passes null stack/hand to onBlockInteract");

        interactReturn[0] = OUT_CANCEL_EVENT;
        check(blk0.useWithoutItem(p0, level, pos, player, hit) == FakeInteractionResult.CONSUME,
                "useWithoutItem OUT_CANCEL_EVENT -> CONSUME");

        interactReturn[0] = 0;
        check(blk0.useWithoutItem(p0, level, pos, player, hit) == FakeInteractionResult.PASS,
                "useWithoutItem 0 -> super PASS");

        blk0.setPlacedBy(level, pos, p0, player, handStack);
        blk0.affectNeighborsAfterRemoval(p0, new FakeServerLevel(), pos, false);
        eq(1, lifecycleCalls[0], "setPlacedBy fires onBlockPlace");
        eq(1, lifecycleCalls[1], "affectNeighborsAfterRemoval fires onBlockBreak");
        eq(0L, MarrowBridge.errorCount(), "zero MarrowBridge errors in 26.1.2 block test");
    }

    // -----------------------------------------------------------------------
    // 5. Runtime synthetic ProxyBlock_1_21_1 (ItemInteractionResult safety + 3-arg comparator + onRemove)
    // -----------------------------------------------------------------------

    private static void testSyntheticBlock121Runtime(Verifier24 verifier) throws Exception {
        resetAll();
        BlockSymbols syms = syntheticBlockSymbols(MC_1_21_1);
        byte[] bytes = ProxyBlockFactory.generate(BlockSpec.builder(MC_1_21_1)
                .className("com/marrow/generated/SynthBlock_121")
                .waterlogged(true)
                .symbols(syms)
                .build());
        verify(verifier, "SynthBlock_121", bytes);
        Class<?> cls = ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.SynthBlock_121", bytes);
        FakeBlock121 blk = (FakeBlock121) cls.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(7));
        eq(7, cls.getField("marrowDefId").getInt(blk), "1.21.1 marrowDefId == 7");

        Store store = new Store();
        store.setPort(0, 1, 2, 3, PortMirrorContainer.FACE_NONE, 7,
                new Slot[] { Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 123L, 64, 64, 0) });
        ProxyBlockFactory.setPortStore(store);
        ProxyBlockFactory.setPosResolver(new PosResolver() {
            @Override public int[] resolve(Object level, Object pos, int tag) {
                FakeBlockPos p = (FakeBlockPos) pos;
                return new int[] { 0, p.x, p.y, p.z };
            }
        });
        FakeBlockState st = new FakeBlockState(blk, 2, false);
        FakeLevel lv = new FakeLevel();
        FakeBlockPos pos = new FakeBlockPos(1, 2, 3);
        eq(15, blk.a(st, lv, pos), "1.21.1 3-arg getAnalogOutputSignal == 15 when full");

        // Simulate AdapterRegistry returning InteractionResult (wrong type for bqt) on code=0
        final int[] ret = new int[] { OUT_CANCEL_EVENT };
        final int[] breaks = new int[1];
        MarrowBridge.activeHooksMask = HOOK_BLOCK_INTERACT | HOOK_BLOCK_BREAK;
        MarrowBridge.dispatcher = new StubDispatcher() {
            @Override
            public int onBlockInteract(int d, Object s, Object st0, Object l, Object p, Object pl, Object h, Object hr, int t) {
                return ret[0];
            }
            @Override
            public Object interactionResult(int code, int tag) {
                if (code == 3) return FakeItemInteractionResult.SUCCESS;
                return FakeInteractionResult.CONSUME; // mismatched type for bqt
            }
            @Override
            public void onBlockBreak(int d, Object st0, Object l, Object p, boolean moved, int t) {
                breaks[0]++;
            }
        };
        check(blk.a(new FakeItemStack(1L, 1), st, lv, pos, new FakePlayer(null), FakeInteractionHand.MAIN_HAND,
                new FakeBlockHitResult()) == FakeItemInteractionResult.CONSUME,
                "1.21.1 useItemOn OUT_CANCEL_EVENT safely resolves FakeItemInteractionResult.CONSUME");
        ret[0] = OUT_CANCEL_INTERACT;
        check(blk.a(new FakeItemStack(1L, 1), st, lv, pos, new FakePlayer(null), FakeInteractionHand.MAIN_HAND,
                new FakeBlockHitResult()) == FakeItemInteractionResult.SUCCESS,
                "1.21.1 useItemOn OUT_CANCEL_INTERACT returns SUCCESS");

        // onRemove skips onBlockBreak when newState has same block instance
        blk.a(st, lv, pos, new FakeBlockState(blk, 3, true), false);
        eq(0, breaks[0], "1.21.1 onRemove same-block state change skips onBlockBreak");
        blk.a(st, lv, pos, new FakeBlockState(null, 2, false), false);
        eq(1, breaks[0], "1.21.1 onRemove different block fires onBlockBreak");
    }

    // -----------------------------------------------------------------------
    // 6. Runtime synthetic ProxyBlock_1_7_10 + ProxyTile_1_7_10
    // -----------------------------------------------------------------------

    private static void testSyntheticBlockAndTile17Runtime(Verifier24 verifier) throws Exception {
        resetAll();
        BlockSymbols syms = BlockSymbols.forVersion(MC_1_7_10, null).toBuilder()
                .block(FakeBlock17.class.getName())
                .material17(FakeMaterial17.class.getName())
                .world17(FakeLevel.class.getName())
                .blockAccess17(FakeBlockGetter.class.getName())
                .aabb17(FakeAabb17.class.getName())
                .tileEntity17(FakeTile17.class.getName())
                .tileEntityProvider17(FakeTileProvider17.class.getName())
                .sidedInventory17(FakeSidedInv17.class.getName())
                .player(FakePlayer.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .build();
        byte[] blkBytes = ProxyBlockFactory.generate(BlockSpec.builder(MC_1_7_10)
                .className("com/marrow/generated/SynthBlock_17")
                .symbols(syms)
                .build());
        byte[] tileBytes = ProxyBlockFactory.generatePassiveTile17("com/marrow/generated/SynthTile_17", syms);
        verify(verifier, "SynthBlock_17", blkBytes);
        verify(verifier, "SynthTile_17", tileBytes);

        ClassLoader cl = ProxyFactoryTest.class.getClassLoader();
        Class<?> blkCls = ProxyBlockFactory.defineClass(cl, "com.marrow.generated.SynthBlock_17", blkBytes);
        final Class<?> tileCls = ProxyBlockFactory.defineClass(cl, "com.marrow.generated.SynthTile_17", tileBytes);

        ProxyBlockFactory.setTileEntityFactory17(new TileEntityFactory17() {
            @Override public Object create(int defId, Object world, int meta, Class<?> base) {
                try {
                    return tileCls.getConstructor(int.class).newInstance(Integer.valueOf(defId));
                } catch (ReflectiveOperationException e) {
                    throw new RuntimeException(e);
                }
            }
        });

        FakeBlock17 blk = (FakeBlock17) blkCls.getConstructor(FakeMaterial17.class, int.class, boolean.class, int.class)
                .newInstance(new FakeMaterial17(), Integer.valueOf(9), Boolean.FALSE, Integer.valueOf(1));
        check(!blk.c(), "1.7.10 isOpaqueCube false");
        check(!blk.d(), "1.7.10 renderAsNormalBlock false");
        eq(1, blk.w(), "1.7.10 renderPass 1");
        check(FakeTileProvider17.class.isAssignableFrom(blkCls), "1.7.10 implements ITileEntityProvider");

        FakeTile17 tile = ((FakeTileProvider17) blk).a(new FakeLevel(), 0);
        tile.c = 4; tile.d = 5; tile.e = 6;
        check(tile instanceof FakeSidedInv17, "1.7.10 tile implements ISidedInventory");
        eq(9, tileCls.getField("marrowDefId").getInt(tile), "1.7.10 tile marrowDefId == 9");
        tile.h(); // no-op passive updateEntity

        Store store = new Store();
        store.setPort(0, 4, 5, 6, PortMirrorContainer.FACE_NONE, 9,
                new Slot[] { Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 777L, 32, 64, 0) });
        ProxyBlockFactory.setPortStore(store);
        ProxyBlockFactory.setStackCodec(new FakeStackCodec());
        ProxyBlockFactory.registerAnalogSignal(9, true);

        FakeSidedInv17 inv = (FakeSidedInv17) tile;
        eq(1, inv.a(), "1.7.10 inv size == 1");
        check(Arrays.equals(new int[] { 0 }, inv.c(1)), "1.7.10 getSlotsForFace");
        check(inv.b(0, new FakeItemStack(777L, 1), 0), "1.7.10 canExtract");
        FakeItemStack dec = inv.a(0, 10);
        eq(10, dec.count, "1.7.10 decrStackSize 10");
        check(blk.M(), "1.7.10 hasComparatorInputOverride true");
        eq(store.getComparatorLevel(0, 4, 5, 6, PortMirrorContainer.FACE_NONE),
                blk.g(new FakeLevel(), 4, 5, 6, 2), "1.7.10 comparator level matches");

        MarrowBridge.activeHooksMask = HOOK_BLOCK_INTERACT;
        MarrowBridge.dispatcher = new StubDispatcher() {
            @Override public int onBlockInteract(int d, Object s, Object st, Object l, Object p, Object pl, Object h, Object hr, int t) {
                return d == 9 && t == MC_1_7_10 ? OUT_CANCEL_INTERACT : 0;
            }
        };
        check(blk.a(new FakeLevel(), 4, 5, 6, new FakePlayer(null), 1, 0f, 0f, 0f),
                "1.7.10 onBlockActivated returns true on OUT_CANCEL_INTERACT");
    }

    // -----------------------------------------------------------------------
    // 7. Full 88-byte ItemDef88 binding
    // -----------------------------------------------------------------------

    private static void testItemDef88All88BytesBinding() throws Exception {
        long hash = Xxh64.hash("mekanism:mekasuit_helmet", 0L);
        ItemDef88 full = new ItemDef88(
                42, "mekanism:mekasuit_helmet", hash,
                16, 24,
                80, // maxStack
                22, // enchantability
                0,  // durability (0 -> uses maxStack)
                ItemDef88.RARITY_EPIC,
                ItemDef88.ITEM_ARMOR,
                4,  // harvestTier
                ItemDef88.ARMOR_HEAD,
                7.5f,  // attackDamage
                -2.4f, // attackSpeed
                12.5f, // miningSpeed
                8.0f,  // armorDefense
                3.0f,  // armorToughness
                0.25f, // knockbackRes
                6,     // nutrition
                0x1234, // reserved54
                0.8f,  // saturation
                ItemDef88.ITEM_FIREPROOF | ItemDef88.ITEM_GLINT | ItemDef88.ITEM_STACKABLE_META,
                1_000_000L, // energyCap
                99,    // blockId
                777,   // modelId
                5,     // tabId
                0x56789ABC); // reserved84

        byte[] raw88 = full.toBytes();
        eq(88, raw88.length, "ItemDef88 encoded length == 88");
        ItemDef88 round = ItemDef88.decodeRecord(raw88, 0, 42, "mekanism:mekasuit_helmet");
        check(full.equals(round), "ItemDef88 88-byte round-trip equals");

        BoundItemSpec b26 = ProxyItemFactory.bindSpec(round, MC_26_1_2);
        eq(80, b26.effectiveMaxStack, "26.1.2 maxStack 80 (<= 99)");
        eq(0, b26.effectiveMaxDamage, "26.1.2 durability 0");
        eq(22, b26.enchantability, "enchantability 22");
        eq("EPIC", b26.rarityName, "rarity EPIC");
        eq(4, b26.harvestTier, "harvestTier 4");
        eq(ItemDef88.ARMOR_HEAD, b26.armorSlot, "armorSlot HEAD");
        check(b26.fireproof && b26.glint && b26.stackableMeta, "all 3 flag bits bound");
        check(b26.hasEnergyBar && b26.energyCap == 1_000_000L, "energyCap bound");
        eq(99, b26.blockId, "blockId bound");
        eq(777, b26.modelId, "modelId bound");
        eq(5, b26.tabId, "tabId bound");
        eq(0x1234, b26.reserved54, "reserved54 preserved");
        eq(0x56789ABC, b26.reserved84, "reserved84 preserved");
        eq(5, b26.attributes.size(), "all 5 attribute modifiers present");
        check(b26.tool != null && b26.tool.miningSpeed == 12.5f && b26.tool.harvestTier == 4, "TOOL bound");
        check(b26.food != null && b26.food.nutrition == 6 && Math.abs(b26.food.effectiveSaturation - 9.6f) < 1e-4f,
                "FOOD bound");
        check(b26.usesEquippableComponent && !b26.usesArmorSubclass, "26.1.2 uses EQUIPPABLE");
        eq("mekasuit", b26.equippable.assetName, "armorAssetName strips _helmet");
        eq("mekanism", b26.equippable.namespace, "equippable namespace");
        eq("HEAD", b26.equippable.slotName, "equippable slot HEAD");

        BoundItemSpec b121 = ProxyItemFactory.bindSpec(round, MC_1_21_1);
        check(!b121.usesEquippableComponent && b121.usesArmorSubclass, "1.21.1 uses ArmorItem subclass");
        eq(80, b121.effectiveMaxStack, "1.21.1 maxStack 80");

        BoundItemSpec b17 = ProxyItemFactory.bindSpec(round, MC_1_7_10);
        check(!b17.usesEquippableComponent && b17.usesArmorSubclass, "1.7.10 uses ItemArmor subclass");
        eq(64, b17.effectiveMaxStack, "1.7.10 maxStack clamped to 64");
        eq(0, b17.equippable.armorType17, "1.7.10 HEAD -> armorType 0");

        // Unsigned durability 0xFFFFFFFF clamps to Integer.MAX_VALUE and forces stack=1
        ItemDef88 durable = new ItemDef88(1, "marrow:pick", 1L, 0, 0, 64, 0, -1, 0,
                ItemDef88.ITEM_TOOL, 3, 0, Float.NaN, Float.POSITIVE_INFINITY, 6.0f, 0f, 0f, 2.5f,
                0, 0, Float.NaN, 0, 0L, 0, 0, 0, 0);
        BoundItemSpec bd = ProxyItemFactory.bindSpec(durable, MC_26_1_2);
        eq(Integer.MAX_VALUE, bd.effectiveMaxDamage, "unsigned durability 0xFFFFFFFF -> Integer.MAX_VALUE");
        eq(1, bd.effectiveMaxStack, "durable item forces stack=1");
        eq(0, bd.attributes.size(), "NaN/Inf attack stats omitted");

        // maxStack clamping boundaries (0 -> 64, 1 -> 1, 200 -> 99 on 1.21.1/26.1.2, 64 on 1.7.10)
        // and food effectiveSaturation finite clamp on Float.MAX_VALUE * nutrition * 2.
        ItemDef88 zeroStack = new ItemDef88(2, "marrow:z", 2L, 0, 0, 0, 0, 0, 0,
                ItemDef88.ITEM_PLAIN, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f,
                0, 0, 0f, 0, 0L, 0, 0, 0, 0);
        eq(64, ProxyItemFactory.bindSpec(zeroStack, MC_26_1_2).effectiveMaxStack, "maxStack 0 defaults to 64");
        ItemDef88 overStack = new ItemDef88(3, "marrow:big", 3L, 0, 0, 200, 0, 0, 0,
                ItemDef88.ITEM_FOOD, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f,
                10, 0, Float.MAX_VALUE, 0, 0L, 0, 0, 0, 0);
        BoundItemSpec bo26 = ProxyItemFactory.bindSpec(overStack, MC_26_1_2);
        eq(99, bo26.effectiveMaxStack, "26.1.2 maxStack 200 clamped to 99");
        eq(99, ProxyItemFactory.bindSpec(overStack, MC_1_21_1).effectiveMaxStack, "1.21.1 maxStack 200 clamped to 99");
        eq(64, ProxyItemFactory.bindSpec(overStack, MC_1_7_10).effectiveMaxStack, "1.7.10 maxStack 200 clamped to 64");
        check(bo26.food != null && Float.isFinite(bo26.food.effectiveSaturation), "food effectiveSaturation stays finite");
        check(bo26.food != null && Float.isFinite(bo26.food.nutrition * bo26.food.saturationModifier * 2.0f),
                "food saturationModifier clamped so nutrition * modifier * 2 stays finite");
        check(ProxyItemFactory.clampSaturationModifier(6, 0.8f) == 0.8f, "normal saturationModifier preserved");
        check(ProxyItemFactory.clampSaturationModifier(10, Float.NaN) == 0.0f, "NaN saturationModifier -> 0");
        check(ProxyItemFactory.clampSaturationModifier(10, Float.POSITIVE_INFINITY) == 0.0f, "+Inf saturationModifier -> 0");
        check(ProxyItemFactory.clampSaturationModifier(10, -2.0f) == 0.0f, "negative saturationModifier -> 0");
        check(ProxyItemFactory.clampSaturationModifier(0, Float.MAX_VALUE) == Float.MAX_VALUE,
                "nutrition=0 leaves finite saturationModifier finite");
        int[] bigNuts = { 1, 2, 10, 20, Integer.MAX_VALUE, Integer.MIN_VALUE };
        for (int ni = 0; ni < bigNuts.length; ni++) {
            int nut = bigNuts[ni];
            float clamped = ProxyItemFactory.clampSaturationModifier(nut, Float.MAX_VALUE);
            long absNut = Math.abs((long) nut);
            check(clamped > 0.0f && Float.isFinite(clamped), "clamped modifier positive finite for nut=" + nut);
            check(Float.isFinite(((float) absNut * clamped) * 2.0f)
                    && Float.isFinite(((float) absNut * 2.0f) * clamped),
                    "clamped modifier prevents overflow for nut=" + nut);
        }
        verifyFoodBuilderReceivesClampedModifier();

        // applyPropertiesToTarget delivers every section
        final List<String> log = new ArrayList<String>();
        ProxyItemFactory.applyPropertiesToTarget(new PropertiesTarget() {
            @Override public void durability(int d) { log.add("dur:" + d); }
            @Override public void stacksTo(int s) { log.add("stack:" + s); }
            @Override public void rarity(int o, String n) { log.add("rar:" + n); }
            @Override public void enchantable(int e) { log.add("ench:" + e); }
            @Override public void fireResistant() { log.add("fire"); }
            @Override public void glintOverride(boolean g) { log.add("glint:" + g); }
            @Override public void attributeModifiers(List<AttributeSpec> a) { log.add("attr:" + a.size()); }
            @Override public void tool(ToolSpec t) { log.add("tool:" + t.miningSpeed); }
            @Override public void food(FoodSpec f) { log.add("food:" + f.nutrition); }
            @Override public void equippable(EquippableSpec e) { log.add("eq:" + e.slotName); }
        }, round, MC_26_1_2);
        check(log.contains("stack:80") && log.contains("rar:EPIC") && log.contains("ench:22")
                && log.contains("fire") && log.contains("glint:true") && log.contains("attr:5")
                && log.contains("tool:12.5") && log.contains("food:6") && log.contains("eq:HEAD"),
                "applyPropertiesToTarget delivered all components: " + log);
    }

    private static void verifyFoodBuilderReceivesClampedModifier() throws Exception {
        final String self = "net/minecraft/world/food/FoodProperties$Builder";
        ClassWriter8 cw = new ClassWriter8(self, "java/lang/Object", null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC, "lastNutrition", "I");
        cw.addField(ClassWriter8.ACC_PUBLIC, "lastMod", "F");
        cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "()V")
                .aload(0).invokespecial("java/lang/Object", "<init>", "()V").vreturn().finish();
        cw.method(ClassWriter8.ACC_PUBLIC, "nutrition", "(I)L" + self + ";")
                .aload(0).iload(1).putfield(self, "lastNutrition", "I").aload(0).areturn().finish();
        cw.method(ClassWriter8.ACC_PUBLIC, "saturationModifier", "(F)L" + self + ";")
                .aload(0).fload(1).putfield(self, "lastMod", "F").aload(0).areturn().finish();
        cw.method(ClassWriter8.ACC_PUBLIC, "build", "()Ljava/lang/Object;")
                .aload(0).areturn().finish();
        final byte[] bytes = cw.toByteArray();
        ClassLoader cl = new ClassLoader(null) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                if ("net.minecraft.world.food.FoodProperties$Builder".equals(name)) {
                    return defineClass(name, bytes, 0, bytes.length);
                }
                throw new ClassNotFoundException(name);
            }
        };
        int[] nuts = { 10, Integer.MAX_VALUE };
        for (int i = 0; i < nuts.length; i++) {
            int nut = nuts[i];
            FoodSpec raw = new FoodSpec(nut, Float.MAX_VALUE, Float.MAX_VALUE, false);
            Object built = ProxyItemFactory.buildVanillaFood(cl, false, raw);
            check(built != null, "buildVanillaFood returned stub for nut=" + nut);
            float passedMod = built.getClass().getField("lastMod").getFloat(built);
            int passedNut = built.getClass().getField("lastNutrition").getInt(built);
            eq(nut, passedNut, "buildVanillaFood forwarded nutrition=" + nut);
            check(passedMod < Float.MAX_VALUE && Float.isFinite(passedNut * passedMod * 2.0f),
                    "buildVanillaFood clamped raw FoodSpec modifier for nut=" + nut);
        }
    }

    // -----------------------------------------------------------------------
    // 8. Runtime synthetic ProxyItem_26_1_2 (glint, energy bar, mining speed, HOOK_ITEM_ACTION)
    // -----------------------------------------------------------------------

    private static void testSyntheticItem26Runtime(Verifier24 verifier) throws Exception {
        resetAll();
        ItemSymbols syms = ItemSymbols.forVersion(MC_26_1_2, null).toBuilder()
                .item(FakeItem.class.getName())
                .itemProperties(FakeItemProps.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .blockState(FakeBlockState.class.getName())
                .level(FakeLevel.class.getName())
                .player(FakePlayer.class.getName())
                .interactionHand(FakeInteractionHand.class.getName())
                .useOnContext(FakeUseOnContext.class.getName())
                .interactionResult(FakeInteractionResult.class.getName())
                .build();
        byte[] bytes = ProxyItemFactory.generate(ItemSpec.builder(MC_26_1_2)
                .className("com/marrow/generated/SynthItem_26")
                .symbols(syms)
                .build());
        verify(verifier, "SynthItem_26", bytes);
        Class<?> cls = ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.SynthItem_26", bytes);

        long u64Max = 0xFFFFFFFFFFFFFFFFL;
        ItemDef88 powered = new ItemDef88(10, "marrow:drill", 100L, 0, 0, 1, 15, 0,
                ItemDef88.RARITY_RARE, ItemDef88.ITEM_TOOL, 4, 0, 5.0f, -2.8f, 14.0f,
                0f, 0f, 0f, 0, 0, 0f, ItemDef88.ITEM_GLINT, u64Max, 0, 0, 0, 0);
        ItemDef88 plain = new ItemDef88(11, "marrow:stick", 101L, 0, 0, 64, 0, 0,
                0, ItemDef88.ITEM_PLAIN, 0, 0, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0);
        ProxyItemFactory.registerItemDef(powered);
        ProxyItemFactory.registerItemDef(plain);

        FakeItem itPowered = (FakeItem) cls.getConstructor(FakeItemProps.class, int.class)
                .newInstance(new FakeItemProps(), Integer.valueOf(10));
        FakeItem itPlain = (FakeItem) cls.getConstructor(FakeItemProps.class, int.class)
                .newInstance(new FakeItemProps(), Integer.valueOf(11));
        eq(10, cls.getField("marrowDefId").getInt(itPowered), "item marrowDefId == 10");
        check(cls.getMethod("marrowDef").invoke(itPowered) == powered, "marrowDef() returns registered ItemDef88");

        FakeItemStack st = new FakeItemStack(100L, 1);
        check(itPowered.isFoil(st), "glint item isFoil == true");
        check(!itPlain.isFoil(st), "plain item delegates isFoil -> false");
        approx(14.0, itPowered.getDestroySpeed(st, null), "tool getDestroySpeed == 14.0");
        approx(1.0, itPlain.getDestroySpeed(st, null), "plain getDestroySpeed -> super 1.0");

        // Energy bar (including unsigned 64-bit capacity!)
        final long[] stored = new long[1];
        ProxyItemFactory.setEnergyProvider(new EnergyProvider() {
            @Override public long getStoredEnergy(int defId, Object stack) { return stored[0]; }
        });
        check(itPowered.isBarVisible(st), "powered item shows energy bar");
        check(!itPlain.isBarVisible(st), "unpowered item delegates isBarVisible -> false");
        eq(-42, itPlain.getBarWidth(st), "unpowered getBarWidth -> super -42");

        stored[0] = 0L;
        eq(0, itPowered.getBarWidth(st), "empty energy bar width == 0");
        eq(0xFF3333, itPowered.getBarColor(st), "empty energy bar color == red");

        stored[0] = 0x8000000000000000L; // 50% of u64 max
        eq(7, itPowered.getBarWidth(st), "half u64 max energy bar width == 7");
        eq(0xFFCC00, itPowered.getBarColor(st), "half energy bar color == amber");

        stored[0] = u64Max;
        eq(13, itPowered.getBarWidth(st), "full u64 max energy bar width == 13");
        eq(0x00E5FF, itPowered.getBarColor(st), "full energy bar color == cyan");

        // use / useOn -> HOOK_ITEM_ACTION
        final int[] hookHits = new int[1];
        final int[] actionRet = new int[1];
        final List<Integer> actionKinds = new ArrayList<Integer>();
        MarrowBridge.dispatcher = new StubDispatcher() {
            @Override public int onHook(long bit) {
                if (bit == HOOK_ITEM_ACTION) hookHits[0]++;
                return 0;
            }
        };
        ProxyItemFactory.setItemActionHandler(new ItemActionHandler() {
            @Override public int onItemAction(ItemActionEvent ev) {
                actionKinds.add(Integer.valueOf(ev.actionKind));
                return actionRet[0];
            }
        });

        FakeLevel lv = new FakeLevel();
        FakePlayer pl = new FakePlayer(st);
        MarrowBridge.activeHooksMask = 0L;
        actionRet[0] = OUT_CANCEL_INTERACT;
        check(itPowered.use(lv, pl, FakeInteractionHand.MAIN_HAND) == FakeInteractionResult.PASS,
                "HOOK_ITEM_ACTION clear -> use returns super PASS");
        eq(0, hookHits[0], "hook not invoked when mask bit clear");

        MarrowBridge.activeHooksMask = HOOK_ITEM_ACTION;
        check(itPowered.use(lv, pl, FakeInteractionHand.MAIN_HAND) == FakeInteractionResult.SUCCESS,
                "use OUT_CANCEL_INTERACT -> SUCCESS");
        actionRet[0] = OUT_CANCEL_EVENT;
        check(itPowered.useOn(new FakeUseOnContext()) == FakeInteractionResult.CONSUME,
                "useOn OUT_CANCEL_EVENT -> CONSUME");
        actionRet[0] = 0;
        check(itPowered.useOn(new FakeUseOnContext()) == FakeInteractionResult.PASS,
                "useOn 0 -> super PASS");
        eq(3, hookHits[0], "HOOK_ITEM_ACTION fired 3 times");
        check(actionKinds.equals(Arrays.asList(
                Integer.valueOf(ProxyItemFactory.ACTION_USE),
                Integer.valueOf(ProxyItemFactory.ACTION_USE_ON),
                Integer.valueOf(ProxyItemFactory.ACTION_USE_ON))), "action kinds recorded");
    }

    // -----------------------------------------------------------------------
    // 9. Runtime synthetic ProxyArmorItem_1_21_1 & ProxyItem_1_7_10 / ProxyArmorItem_1_7_10
    // -----------------------------------------------------------------------

    private static void testSyntheticItem121And17Runtime(Verifier24 verifier) throws Exception {
        resetAll();
        ItemDef88 chest = new ItemDef88(20, "marrow:steel_chestplate", 200L, 0, 0, 1, 18, 400,
                ItemDef88.RARITY_UNCOMMON, ItemDef88.ITEM_ARMOR, 0, ItemDef88.ARMOR_CHEST,
                0f, 0f, 0f, 6.0f, 1.5f, 0.1f, 0, 0, 0f, ItemDef88.ITEM_GLINT, 0L, 0, 0, 0, 0);
        ProxyItemFactory.registerItemDef(chest);

        ItemSymbols s121 = ItemSymbols.forVersion(MC_1_21_1, null).toBuilder()
                .armorItem121(FakeArmor121.class.getName())
                .holder121(FakeHolder121.class.getName())
                .armorType121(FakeArmorType121.class.getName())
                .itemProperties(FakeItemProps.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .blockState(FakeBlockState.class.getName())
                .level(FakeLevel.class.getName())
                .player(FakePlayer.class.getName())
                .interactionHand(FakeInteractionHand.class.getName())
                .useOnContext(FakeUseOnContext.class.getName())
                .interactionResult(FakeInteractionResult.class.getName())
                .interactionResultHolder121(FakeResultHolder121.class.getName())
                .build();
        byte[] a121Bytes = ProxyItemFactory.generate(ItemSpec.builder(MC_1_21_1)
                .kind(ItemKind.ARMOR)
                .className("com/marrow/generated/SynthArmor_121")
                .symbols(s121)
                .build());
        verify(verifier, "SynthArmor_121", a121Bytes);
        Class<?> a121Cls = ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.SynthArmor_121", a121Bytes);
        FakeArmor121 a121 = (FakeArmor121) a121Cls.getConstructor(
                FakeHolder121.class, FakeArmorType121.class, FakeItemProps.class, int.class)
                .newInstance(new FakeHolder121(), new FakeArmorType121(), new FakeItemProps(), Integer.valueOf(20));
        eq(6, a121.k(), "1.21.1 armor getDefense == 6");
        approx(1.5, a121.l(), "1.21.1 armor getToughness == 1.5");
        eq(18, a121.g(), "1.21.1 armor getEnchantmentValue == 18");
        check(a121.d_(new FakeItemStack(200L, 1)), "1.21.1 armor isFoil == true");

        ItemSymbols s17 = ItemSymbols.forVersion(MC_1_7_10, null).toBuilder()
                .item(FakeItem17.class.getName())
                .armorItem17(FakeArmor17.class.getName())
                .armorMaterial17(FakeArmorMat17.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .block(FakeBlock17.class.getName())
                .world17(FakeLevel.class.getName())
                .player(FakePlayer.class.getName())
                .build();
        byte[] a17Bytes = ProxyItemFactory.generate(ItemSpec.builder(MC_1_7_10)
                .kind(ItemKind.ARMOR)
                .className("com/marrow/generated/SynthArmor_17")
                .symbols(s17)
                .build());
        verify(verifier, "SynthArmor_17", a17Bytes);
        Class<?> a17Cls = ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.SynthArmor_17", a17Bytes);
        FakeArmor17 a17 = (FakeArmor17) a17Cls.getConstructor(
                FakeArmorMat17.class, int.class, int.class, int.class)
                .newInstance(new FakeArmorMat17(), Integer.valueOf(0), Integer.valueOf(1), Integer.valueOf(20));
        ProxyItemFactory.applyItem17(a17, chest);
        eq(1, a17.maxStack, "1.7.10 durable armor maxStack == 1");
        eq(400, a17.maxDamage, "1.7.10 armor maxDamage == 400");
        eq(18, a17.c(), "1.7.10 armor enchantability == 18");
        check(a17.e(new FakeItemStack(200L, 1)), "1.7.10 armor hasEffect == true");

        MarrowBridge.activeHooksMask = HOOK_ITEM_ACTION;
        ProxyItemFactory.setItemActionHandler(new ItemActionHandler() {
            @Override public int onItemAction(ItemActionEvent ev) { return OUT_CANCEL_INTERACT; }
        });
        check(a17.a(new FakeItemStack(200L, 1), new FakePlayer(null), new FakeLevel(), 1, 2, 3, 1, 0f, 0f, 0f),
                "1.7.10 onItemUse returns true on OUT_CANCEL_INTERACT");
    }

    // -----------------------------------------------------------------------
    // 10. MarrowBridge patch-plan linkage & ExtraDispatcher dispatch/error handling
    // -----------------------------------------------------------------------

    private static void testMarrowBridgePatchPlanLinkageAndExtraDispatcher() {
        resetAll();
        Set<String> bridgeMethods = new HashSet<String>();
        Method[] declared = MarrowBridge.class.getDeclaredMethods();
        for (int i = 0; i < declared.length; i++) {
            Method m = declared[i];
            int mod = m.getModifiers();
            if (Modifier.isPublic(mod) && Modifier.isStatic(mod)) {
                bridgeMethods.add(m.getName() + jvmMethodDescriptor(m));
            }
        }

        String[] requiredSeven = new String[] {
            "onSectionDirty(Ljava/lang/Object;IIII)V",
            "onGuiRender(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V",
            "onKey(JIIII)Z",
            "onChar(JII)Z",
            "onMouseMove(JDD)V",
            "onMouseButton(JIII)Z",
            "onScroll(JDD)Z"
        };
        for (int i = 0; i < requiredSeven.length; i++) {
            check(bridgeMethods.contains(requiredSeven[i]),
                    "MarrowBridge exposes public static " + requiredSeven[i]);
        }

        SymbolTable id = SymbolTable.identity(MC_26_1_2);
        int mc21Refs = 0;
        int mc17Refs = 0;
        boolean[] flags = new boolean[] { false, true };
        for (int hi = 0; hi < flags.length; hi++) {
            for (int di = 0; di < flags.length; di++) {
                boolean headless = flags[hi];
                boolean dedicated = flags[di];
                Mc21PatchPlan plan21 = Mc21PatchPlan.resolve(id, headless, dedicated, null);
                check(plan21.totalHooks() > 0, "Mc21PatchPlan resolves hooks (headless=" + headless + ", ded=" + dedicated + ")");
                check(plan21.unresolvedRequired().isEmpty(), "Mc21PatchPlan has zero unresolved required hooks");
                check(plan21.unresolvedOptional().isEmpty(), "Mc21PatchPlan has zero unresolved optional hooks");
                List<Mc21PatchPlan.ClassPlan> cps = plan21.classPlans();
                for (int ci = 0; ci < cps.size(); ci++) {
                    List<MethodHook> hooks = cps.get(ci).methodHooks();
                    for (int ki = 0; ki < hooks.size(); ki++) {
                        MethodHook h = hooks.get(ki);
                        if (Mc21PatchPlan.BRIDGE_CLASS.equals(h.targetOwner)) {
                            String sig = h.targetName + h.targetDesc;
                            check(bridgeMethods.contains(sig), "Mc21PatchPlan target exists on MarrowBridge: " + sig);
                            mc21Refs++;
                        }
                    }
                }

                Mc17PatchPlan plan17 = Mc17PatchPlan.resolve(id, headless, dedicated);
                check(plan17.totalResolvedHooks() > 0, "Mc17PatchPlan resolves hooks (headless=" + headless + ", ded=" + dedicated + ")");
                check(plan17.requiredUnresolved().isEmpty(), "Mc17PatchPlan has zero unresolved required hooks");
                check(plan17.optionalUnresolved().isEmpty(), "Mc17PatchPlan has zero unresolved optional hooks");
                List<Mc17PatchPlan.HookSpec> specs = plan17.allSpecs();
                for (int si = 0; si < specs.size(); si++) {
                    MethodHook h = specs.get(si).methodHook;
                    if (h != null && Mc17PatchPlan.BRIDGE_CLASS.equals(h.targetOwner)) {
                        String sig = h.targetName + h.targetDesc;
                        check(bridgeMethods.contains(sig), "Mc17PatchPlan target exists on MarrowBridge: " + sig);
                        mc17Refs++;
                    }
                }
            }
        }
        check(mc21Refs >= 60, "expected >= 60 Mc21PatchPlan MarrowBridge references across modes, got " + mc21Refs);
        check(mc17Refs >= 40, "expected >= 40 Mc17PatchPlan MarrowBridge references across modes, got " + mc17Refs);

        // Null extraDispatcher: safe no-op returning false with zero errors.
        MarrowBridge.setExtraDispatcher(null);
        MarrowBridge.onSectionDirty("lr", 1, 2, 3, MC_1_21_1);
        MarrowBridge.onGuiRender("gui", "gfx", "dt", MC_1_21_1);
        check(!MarrowBridge.onKey(1L, 65, 30, 1, 2), "onKey null extraDispatcher -> false");
        check(!MarrowBridge.onChar(1L, 'A', 2), "onChar null extraDispatcher -> false");
        MarrowBridge.onMouseMove(1L, 12.5d, 34.5d);
        check(!MarrowBridge.onMouseButton(1L, 0, 1, 0), "onMouseButton null extraDispatcher -> false");
        check(!MarrowBridge.onScroll(1L, 0.25d, -1.0d), "onScroll null extraDispatcher -> false");
        eq(0L, MarrowBridge.errorCount(), "null extraDispatcher emits zero errors");

        // Default ExtraDispatcher interface methods compile and act as no-ops returning false.
        MarrowBridge.setExtraDispatcher(new MarrowBridge.ExtraDispatcher() {});
        MarrowBridge.onSectionDirty("lr", 0, 0, 0, MC_1_21_1);
        MarrowBridge.onGuiRender("gui", "gfx", "dt", MC_1_21_1);
        check(!MarrowBridge.onKey(1L, 65, 30, 1, 0), "default ExtraDispatcher.onKey -> false");
        check(!MarrowBridge.onChar(1L, 'B', 0), "default ExtraDispatcher.onChar -> false");
        MarrowBridge.onMouseMove(1L, 0.0d, 0.0d);
        check(!MarrowBridge.onMouseButton(1L, 0, 1, 0), "default ExtraDispatcher.onMouseButton -> false");
        check(!MarrowBridge.onScroll(1L, 0.0d, 1.0d), "default ExtraDispatcher.onScroll -> false");

        // Forwarding with exact arguments even when activeHooksMask == 0.
        final List<String> calls = new ArrayList<String>();
        final boolean[] veto = new boolean[] { true };
        MarrowBridge.activeHooksMask = 0L;
        MarrowBridge.setExtraDispatcher(new MarrowBridge.ExtraDispatcher() {
            @Override
            public void onSectionDirty(Object lr, int sx, int sy, int sz, int tag) {
                calls.add("dirty:" + lr + ":" + sx + "," + sy + "," + sz + ":" + tag);
            }
            @Override
            public void onGuiRender(Object gui, Object gfx, Object dt, int tag) {
                calls.add("gui:" + gui + ":" + gfx + ":" + dt + ":" + tag);
            }
            @Override
            public boolean onKey(long w, int k, int sc, int a, int m) {
                calls.add("key:" + w + ":" + k + ":" + sc + ":" + a + ":" + m);
                return veto[0];
            }
            @Override
            public boolean onChar(long w, int cp, int m) {
                calls.add("char:" + w + ":" + cp + ":" + m);
                return veto[0];
            }
            @Override
            public void onMouseMove(long w, double x, double y) {
                calls.add("move:" + w + ":" + x + ":" + y);
            }
            @Override
            public boolean onMouseButton(long w, int b, int a, int m) {
                calls.add("btn:" + w + ":" + b + ":" + a + ":" + m);
                return veto[0];
            }
            @Override
            public boolean onScroll(long w, double dx, double dy) {
                calls.add("scroll:" + w + ":" + dx + ":" + dy);
                return veto[0];
            }
        });
        MarrowBridge.onSectionDirty("LR", 3, -1, 5, MC_1_21_1);
        MarrowBridge.onGuiRender("G", "X", "D", MC_1_21_1);
        check(MarrowBridge.onKey(99L, 256, 1, 1, 4), "onKey forwards true");
        veto[0] = false;
        check(!MarrowBridge.onChar(99L, 66, 1), "onChar forwards false");
        MarrowBridge.onMouseMove(99L, 10.5d, 20.5d);
        veto[0] = true;
        check(MarrowBridge.onMouseButton(99L, 1, 1, 2), "onMouseButton forwards true");
        check(MarrowBridge.onScroll(99L, 0.5d, -2.5d), "onScroll forwards true");
        eq(7, calls.size(), "all 7 ExtraDispatcher callbacks received");
        eq("dirty:LR:3,-1,5:" + MC_1_21_1, calls.get(0), "onSectionDirty args");
        eq("gui:G:X:D:" + MC_1_21_1, calls.get(1), "onGuiRender args");
        eq("key:99:256:1:1:4", calls.get(2), "onKey args");
        eq("char:99:66:1", calls.get(3), "onChar args");
        eq("move:99:10.5:20.5", calls.get(4), "onMouseMove args");
        eq("btn:99:1:1:2", calls.get(5), "onMouseButton args");
        eq("scroll:99:0.5:-2.5", calls.get(6), "onScroll args");

        // Error reporting and VirtualMachineError rethrow across all 7 delegates.
        final List<String> errHooks = new ArrayList<String>();
        MarrowBridge.errorSink = new MarrowBridge.ErrorSink() {
            @Override
            public void onHookError(String hook, Throwable error) {
                errHooks.add(hook + ":" + error.getClass().getSimpleName());
            }
        };
        final Throwable[] toThrow = new Throwable[1];
        MarrowBridge.setExtraDispatcher(new MarrowBridge.ExtraDispatcher() {
            private RuntimeException boom() {
                if (toThrow[0] instanceof RuntimeException) throw (RuntimeException) toThrow[0];
                if (toThrow[0] instanceof Error) throw (Error) toThrow[0];
                throw new RuntimeException(toThrow[0]);
            }
            @Override public void onSectionDirty(Object lr, int sx, int sy, int sz, int tag) { throw boom(); }
            @Override public void onGuiRender(Object gui, Object gfx, Object dt, int tag) { throw boom(); }
            @Override public boolean onKey(long w, int k, int sc, int a, int m) { throw boom(); }
            @Override public boolean onChar(long w, int cp, int m) { throw boom(); }
            @Override public void onMouseMove(long w, double x, double y) { throw boom(); }
            @Override public boolean onMouseButton(long w, int b, int a, int m) { throw boom(); }
            @Override public boolean onScroll(long w, double dx, double dy) { throw boom(); }
        });
        toThrow[0] = new IllegalStateException("expected-test-failure");
        MarrowBridge.onSectionDirty(null, 0, 0, 0, MC_1_21_1);
        MarrowBridge.onGuiRender(null, null, null, MC_1_21_1);
        check(!MarrowBridge.onKey(1L, 0, 0, 0, 0), "onKey returns false on exception");
        check(!MarrowBridge.onChar(1L, 0, 0), "onChar returns false on exception");
        MarrowBridge.onMouseMove(1L, 0d, 0d);
        check(!MarrowBridge.onMouseButton(1L, 0, 0, 0), "onMouseButton returns false on exception");
        check(!MarrowBridge.onScroll(1L, 0d, 0d), "onScroll returns false on exception");
        eq(7L, MarrowBridge.errorCount(), "7 non-fatal hook errors counted");
        eq(7, errHooks.size(), "7 non-fatal hook errors sent to errorSink");

        toThrow[0] = new UnknownError("expected-vme");
        int vmeCaught = 0;
        for (int i = 0; i < 7; i++) {
            try {
                switch (i) {
                    case 0: MarrowBridge.onSectionDirty(null, 0, 0, 0, MC_1_21_1); break;
                    case 1: MarrowBridge.onGuiRender(null, null, null, MC_1_21_1); break;
                    case 2: MarrowBridge.onKey(1L, 0, 0, 0, 0); break;
                    case 3: MarrowBridge.onChar(1L, 0, 0); break;
                    case 4: MarrowBridge.onMouseMove(1L, 0d, 0d); break;
                    case 5: MarrowBridge.onMouseButton(1L, 0, 0, 0); break;
                    default: MarrowBridge.onScroll(1L, 0d, 0d); break;
                }
            } catch (VirtualMachineError e) {
                vmeCaught++;
            }
        }
        eq(7, vmeCaught, "all 7 ExtraDispatcher delegates rethrow VirtualMachineError");
        eq(14, errHooks.size(), "VirtualMachineError also reported to errorSink before rethrow");
    }

    private static String jvmMethodDescriptor(Method m) {
        StringBuilder sb = new StringBuilder("(");
        Class<?>[] pt = m.getParameterTypes();
        for (int i = 0; i < pt.length; i++) {
            appendJvmType(sb, pt[i]);
        }
        sb.append(')');
        appendJvmType(sb, m.getReturnType());
        return sb.toString();
    }

    private static void appendJvmType(StringBuilder sb, Class<?> c) {
        if (c == void.class) sb.append('V');
        else if (c == boolean.class) sb.append('Z');
        else if (c == byte.class) sb.append('B');
        else if (c == char.class) sb.append('C');
        else if (c == short.class) sb.append('S');
        else if (c == int.class) sb.append('I');
        else if (c == long.class) sb.append('J');
        else if (c == float.class) sb.append('F');
        else if (c == double.class) sb.append('D');
        else if (c.isArray()) sb.append(c.getName().replace('.', '/'));
        else sb.append('L').append(c.getName().replace('.', '/')).append(';');
    }

    // -----------------------------------------------------------------------
    // 11. Pre-super field initialization in generated ProxyBlock_* constructors
    // -----------------------------------------------------------------------

    private static void testProxyBlockPreSuperFieldInit(Verifier24 verifier) throws Exception {
        resetAll();
        ProxyBlockFactory.setPropertyResolver(new PropertyResolver() {
            @Override
            public Object resolve(StatePropDef def, int versionTag) {
                return new FakeProperty(def.propertyName, def.kind);
            }
        });
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(17, ProxyBlockFactory.STATE_LIT, 0, null));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(23, ProxyBlockFactory.STATE_POWERED, 0, null));

        // 26.1.2: construct WITHOUT beginBlockInit(); createBlockStateDefinition must see marrowDefId == 17.
        byte[] b26 = ProxyBlockFactory.generate(BlockSpec.builder(MC_26_1_2)
                .className("com/marrow/generated/PreSuperBlock_26")
                .symbols(syntheticBlockSymbols(MC_26_1_2))
                .build());
        verify(verifier, "PreSuperBlock_26", b26);
        Class<?> c26 = ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.PreSuperBlock_26", b26);
        FakeBlock blk17 = (FakeBlock) c26.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(17));
        check(blk17.recordedProps.contains("lit"), "26.1.2 pre-super marrowDefId 17 populates lit without beginBlockInit");
        eq(1, blk17.recordedProps.size(), "26.1.2 pre-super marrowDefId 17 has exact 1 prop");
        FakeBlock blk0 = (FakeBlock) c26.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(0));
        eq(0, blk0.recordedProps.size(), "26.1.2 pre-super marrowDefId 0 does not inherit def 17 props");

        // Explicit beginBlockInit override remains compatible.
        ProxyBlockFactory.beginBlockInit(23);
        FakeBlock blkOverride;
        try {
            blkOverride = (FakeBlock) c26.getConstructor(FakeBlockProps.class, int.class)
                    .newInstance(new FakeBlockProps(), Integer.valueOf(0));
        } finally {
            ProxyBlockFactory.endBlockInit();
        }
        check(blkOverride.recordedProps.contains("powered"), "explicit beginBlockInit override still works");

        // 1.21.1: construct WITHOUT beginBlockInit(); createBlockStateDefinition (a) must see marrowDefId == 23.
        byte[] b121 = ProxyBlockFactory.generate(BlockSpec.builder(MC_1_21_1)
                .className("com/marrow/generated/PreSuperBlock_121")
                .symbols(syntheticBlockSymbols(MC_1_21_1))
                .build());
        verify(verifier, "PreSuperBlock_121", b121);
        Class<?> c121 = ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.PreSuperBlock_121", b121);
        FakeBlock121 blk23 = (FakeBlock121) c121.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(23));
        check(blk23.recordedProps.contains("powered"), "1.21.1 pre-super marrowDefId 23 populates powered without beginBlockInit");
        eq(1, blk23.recordedProps.size(), "1.21.1 pre-super marrowDefId 23 has exact 1 prop");

        // 1.7.10: super.<init> calls isOpaqueCube() (c), renderAsNormalBlock() (d), getRenderBlockPass() (w).
        BlockSymbols syms17 = BlockSymbols.forVersion(MC_1_7_10, null).toBuilder()
                .block(FakeBlock17.class.getName())
                .material17(FakeMaterial17.class.getName())
                .world17(FakeLevel.class.getName())
                .blockAccess17(FakeBlockGetter.class.getName())
                .aabb17(FakeAabb17.class.getName())
                .tileEntity17(FakeTile17.class.getName())
                .tileEntityProvider17(FakeTileProvider17.class.getName())
                .sidedInventory17(FakeSidedInv17.class.getName())
                .player(FakePlayer.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .build();
        byte[] b17 = ProxyBlockFactory.generate(BlockSpec.builder(MC_1_7_10)
                .className("com/marrow/generated/PreSuperBlock_17")
                .symbols(syms17)
                .build());
        verify(verifier, "PreSuperBlock_17", b17);
        Class<?> c17 = ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.PreSuperBlock_17", b17);

        FakeBlock17 opaque4 = (FakeBlock17) c17.getConstructor(FakeMaterial17.class, int.class, boolean.class, int.class)
                .newInstance(new FakeMaterial17(), Integer.valueOf(41), Boolean.TRUE, Integer.valueOf(0));
        check(opaque4.cachedOpaque, "1.7.10 opaque=true visible during super.<init>");
        eq(255, opaque4.cachedLightOpacity, "1.7.10 opaque=true caches lightOpacity 255 in super.<init>");
        check(opaque4.cachedNormal, "1.7.10 opaque=true renderAsNormalBlock visible during super.<init>");
        eq(0, opaque4.cachedRenderPass, "1.7.10 renderPass 0 visible during super.<init>");

        FakeBlock17 trans4 = (FakeBlock17) c17.getConstructor(FakeMaterial17.class, int.class, boolean.class, int.class)
                .newInstance(new FakeMaterial17(), Integer.valueOf(42), Boolean.FALSE, Integer.valueOf(1));
        check(!trans4.cachedOpaque, "1.7.10 opaque=false visible during super.<init>");
        eq(0, trans4.cachedLightOpacity, "1.7.10 opaque=false caches lightOpacity 0 in super.<init>");
        check(!trans4.cachedNormal, "1.7.10 opaque=false renderAsNormalBlock visible during super.<init>");
        eq(1, trans4.cachedRenderPass, "1.7.10 renderPass 1 visible during super.<init>");

        FakeBlock17 opaque2 = (FakeBlock17) c17.getConstructor(FakeMaterial17.class, int.class)
                .newInstance(new FakeMaterial17(), Integer.valueOf(43));
        check(opaque2.cachedOpaque, "1.7.10 2-arg ctor defaults opaque=true during super.<init>");
        eq(255, opaque2.cachedLightOpacity, "1.7.10 2-arg ctor caches lightOpacity 255 in super.<init>");

        // Verify ProxyTile_1_7_10 also assigns marrowDefId before super.<init>.
        byte[] t17 = ProxyBlockFactory.generatePassiveTile17("com/marrow/generated/PreSuperTile_17", syms17);
        verify(verifier, "PreSuperTile_17", t17);
        Class<?> tc17 = ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.PreSuperTile_17", t17);
        FakeTile17 tile55 = (FakeTile17) tc17.getConstructor(int.class).newInstance(Integer.valueOf(55));
        eq(55, tc17.getField("marrowDefId").getInt(tile55), "1.7.10 tile marrowDefId == 55");
    }

    // -----------------------------------------------------------------------
    // 12. ProxyItemFactory logical-side guard for server-only HOOK_ITEM_ACTION
    // -----------------------------------------------------------------------

    private static void testItemActionLogicalSideGuard(Verifier24 verifier) throws Exception {
        resetAll();
        final int[] hookHits = new int[1];
        final int[] handlerHits = new int[1];
        MarrowBridge.activeHooksMask = HOOK_ITEM_ACTION;
        MarrowBridge.dispatcher = new StubDispatcher() {
            @Override
            public int onHook(long bit) {
                if (bit == HOOK_ITEM_ACTION) {
                    hookHits[0]++;
                }
                return 0;
            }
        };
        ProxyItemFactory.setItemActionHandler(new ItemActionHandler() {
            @Override
            public int onItemAction(ItemActionEvent ev) {
                handlerHits[0]++;
                return OUT_CANCEL_INTERACT;
            }
        });

        check(!ProxyItemFactory.isClientSide(null, MC_26_1_2), "null level is not client side");
        check(!ProxyItemFactory.isClientSide(new FakeLevel(), MC_26_1_2), "bare FakeLevel defaults to server side");

        // 26.1.2: Level.isClientSide() method and UseOnContext.getLevel().
        ItemSymbols s26 = ItemSymbols.forVersion(MC_26_1_2, null).toBuilder()
                .item(FakeItem.class.getName())
                .itemProperties(FakeItemProps.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .blockState(FakeBlockState.class.getName())
                .level(FakeLevel.class.getName())
                .player(FakePlayer.class.getName())
                .interactionHand(FakeInteractionHand.class.getName())
                .useOnContext(FakeUseOnContext.class.getName())
                .interactionResult(FakeInteractionResult.class.getName())
                .build();
        byte[] b26 = ProxyItemFactory.generate(ItemSpec.builder(MC_26_1_2)
                .className("com/marrow/generated/SideItem_26")
                .symbols(s26)
                .build());
        verify(verifier, "SideItem_26", b26);
        FakeItem item26 = (FakeItem) ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.SideItem_26", b26)
                .getConstructor(FakeItemProps.class, int.class)
                .newInstance(new FakeItemProps(), Integer.valueOf(1));
        FakeItemStack st = new FakeItemStack(1L, 1);
        FakePlayer pl = new FakePlayer(st);

        check(item26.use(new FakeSideLevel26(true), pl, FakeInteractionHand.MAIN_HAND) == FakeInteractionResult.PASS,
                "26.1.2 client use skips HOOK_ITEM_ACTION");
        check(item26.useOn(new FakeSideUseOnContext26(new FakeSideLevel26(true))) == FakeInteractionResult.PASS,
                "26.1.2 client useOn skips HOOK_ITEM_ACTION");
        eq(0, hookHits[0], "26.1.2 client side produces 0 HOOK_ITEM_ACTION dispatches");
        eq(0, handlerHits[0], "26.1.2 client side produces 0 ItemActionHandler calls");

        check(item26.use(new FakeSideLevel26(false), pl, FakeInteractionHand.MAIN_HAND) == FakeInteractionResult.SUCCESS,
                "26.1.2 server use dispatches HOOK_ITEM_ACTION");
        check(item26.useOn(new FakeSideUseOnContext26(new FakeSideLevel26(false))) == FakeInteractionResult.SUCCESS,
                "26.1.2 server useOn dispatches HOOK_ITEM_ACTION");
        eq(2, hookHits[0], "26.1.2 server side dispatches 2 HOOK_ITEM_ACTION calls");
        eq(2, handlerHits[0], "26.1.2 server side invokes handler twice");

        // 1.21.1: default obfuscated field B and UseOnContext.q().
        ItemSymbols s121 = ItemSymbols.forVersion(MC_1_21_1, null).toBuilder()
                .armorItem121(FakeArmor121.class.getName())
                .holder121(FakeHolder121.class.getName())
                .armorType121(FakeArmorType121.class.getName())
                .itemProperties(FakeItemProps.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .blockState(FakeBlockState.class.getName())
                .level(FakeLevel.class.getName())
                .player(FakePlayer.class.getName())
                .interactionHand(FakeInteractionHand.class.getName())
                .useOnContext(FakeUseOnContext.class.getName())
                .interactionResult(FakeInteractionResult.class.getName())
                .interactionResultHolder121(FakeResultHolder121.class.getName())
                .build();
        byte[] b121 = ProxyItemFactory.generate(ItemSpec.builder(MC_1_21_1)
                .kind(ItemKind.ARMOR)
                .className("com/marrow/generated/SideItem_121")
                .symbols(s121)
                .build());
        verify(verifier, "SideItem_121", b121);
        FakeArmor121 item121 = (FakeArmor121) ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.SideItem_121", b121)
                .getConstructor(FakeHolder121.class, FakeArmorType121.class, FakeItemProps.class, int.class)
                .newInstance(new FakeHolder121(), new FakeArmorType121(), new FakeItemProps(), Integer.valueOf(2));

        eq("PASS", item121.a(new FakeSideLevel121(true), pl, FakeInteractionHand.MAIN_HAND).kind,
                "1.21.1 client use skips HOOK_ITEM_ACTION");
        check(item121.a(new FakeSideUseOnContext121(new FakeSideLevel121(true))) == FakeInteractionResult.PASS,
                "1.21.1 client useOn skips HOOK_ITEM_ACTION");
        eq(2, hookHits[0], "1.21.1 client side does not increment hookHits");

        eq("SUCCESS", item121.a(new FakeSideLevel121(false), pl, FakeInteractionHand.MAIN_HAND).kind,
                "1.21.1 server use dispatches HOOK_ITEM_ACTION");
        check(item121.a(new FakeSideUseOnContext121(new FakeSideLevel121(false))) == FakeInteractionResult.SUCCESS,
                "1.21.1 server useOn dispatches HOOK_ITEM_ACTION");
        eq(4, hookHits[0], "1.21.1 server side dispatches 2 HOOK_ITEM_ACTION calls");

        // 1.21.1: SymbolTable-mapped custom field & UseOnContext.getLevel (plus subclass shadowing base field).
        String customLvlInt = FakeSideLevel121Custom.class.getName().replace('.', '/');
        String customUocInt = FakeSideUseOnContext121Custom.class.getName().replace('.', '/');
        SymbolTable custom121 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/level/Level", customLvlInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/world/level/Level\tisClientSide", "customClient", "Z", SymbolTable.KIND_FIELD),
                new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", customUocInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetLevel\t()Lnet/minecraft/world/level/Level;",
                        "fetchWorld", "()L" + customLvlInt + ";", SymbolTable.KIND_METHOD)
        )));
        ProxyItemFactory.setSymbols(MC_1_21_1, custom121);
        eq("PASS", item121.a(new FakeSideLevel121Custom(true), pl, FakeInteractionHand.MAIN_HAND).kind,
                "1.21.1 SymbolTable-mapped client use skipped");
        check(item121.a(new FakeSideUseOnContext121Custom(new FakeSideLevel121Custom(true))) == FakeInteractionResult.PASS,
                "1.21.1 SymbolTable-mapped client useOn skipped");
        eq(4, hookHits[0], "1.21.1 mapped client side does not increment hookHits");
        // Subclass shadows customClient=true while base Level.customClient=false -> must read base (server).
        eq("SUCCESS", item121.a(new FakeSideLevel121ShadowSub(false, true), pl, FakeInteractionHand.MAIN_HAND).kind,
                "1.21.1 SymbolTable-mapped base field ignores shadowed subclass field");
        eq(5, hookHits[0], "1.21.1 mapped server shadow sub increments hookHits");

        // 1.7.10: World.isRemote field (E) and SymbolTable-mapped customRemote.
        ItemSymbols s17 = ItemSymbols.forVersion(MC_1_7_10, null).toBuilder()
                .item(FakeItem17.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .block(FakeBlock17.class.getName())
                .world17(FakeLevel.class.getName())
                .player(FakePlayer.class.getName())
                .build();
        byte[] b17 = ProxyItemFactory.generate(ItemSpec.builder(MC_1_7_10)
                .className("com/marrow/generated/SideItem_17")
                .symbols(s17)
                .build());
        verify(verifier, "SideItem_17", b17);
        FakeItem17 item17 = (FakeItem17) ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.SideItem_17", b17)
                .getConstructor(int.class)
                .newInstance(Integer.valueOf(3));
        item17.a(st, new FakeSideWorld17(true), pl);
        check(!item17.a(st, pl, new FakeSideWorld17(true), 0, 64, 0, 1, 0f, 0f, 0f),
                "1.7.10 client onItemUse skips HOOK_ITEM_ACTION");
        eq(5, hookHits[0], "1.7.10 client side does not increment hookHits");
        item17.a(st, new FakeSideWorld17(false), pl);
        check(item17.a(st, pl, new FakeSideWorld17(false), 0, 64, 0, 1, 0f, 0f, 0f),
                "1.7.10 server onItemUse dispatches HOOK_ITEM_ACTION");
        eq(7, hookHits[0], "1.7.10 server side increments hookHits twice");

        String customW17Int = FakeSideWorld17Custom.class.getName().replace('.', '/');
        SymbolTable custom17 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_7_10, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/World", customW17Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/world/World\tisRemote", "customRemote", "Z", SymbolTable.KIND_FIELD)
        )));
        ProxyItemFactory.setSymbols(MC_1_7_10, custom17);
        check(!item17.a(st, pl, new FakeSideWorld17Custom(true), 0, 64, 0, 1, 0f, 0f, 0f),
                "1.7.10 SymbolTable-mapped client onItemUse skipped");
        eq(7, hookHits[0], "1.7.10 mapped client does not increment hookHits");
        check(item17.a(st, pl, new FakeSideWorld17Custom(false), 0, 64, 0, 1, 0f, 0f, 0f),
                "1.7.10 SymbolTable-mapped server onItemUse dispatched");
        eq(8, hookHits[0], "1.7.10 mapped server increments hookHits");
    }

    // -----------------------------------------------------------------------
    // 20. UseOnContext target extraction, per-SymbolTable caching & dispatch
    // -----------------------------------------------------------------------

    private static void testUseOnTargetExtractionAndDispatch(Verifier24 verifier) throws Exception {
        resetAll();

        // 1. Fail-closed on null inputs and 1.7.10 passed to the 3-arg UseOnContext overload.
        check(!UseOnTarget.EMPTY.hasHitPos, "EMPTY.hasHitPos is false");
        eq(-1, UseOnTarget.EMPTY.face, "EMPTY.face is -1");
        eq(0, UseOnTarget.EMPTY.hand, "EMPTY.hand is 0");
        check(!UseOnTarget.EMPTY.sneaking, "EMPTY.sneaking is false");
        eq(0L, UseOnTarget.EMPTY.pos64(), "EMPTY.pos64 is 0L");
        eq(0, UseOnTarget.EMPTY.interactFlags(), "EMPTY.interactFlags is 0");
        check(!ProxyItemFactory.extractUseOnTarget(MC_26_1_2, null, new FakeUseOnContext()).hasHitPos,
                "null SymbolTable fails closed");
        check(!ProxyItemFactory.extractUseOnTarget(MC_26_1_2, SymbolTable.identity(MC_26_1_2), null).hasHitPos,
                "null UseOnContext fails closed");
        check(!ProxyItemFactory.extractUseOnTarget(MC_1_7_10, SymbolTable.identity(MC_26_1_2), new FakeUseOnContext()).hasHitPos,
                "MC_1_7_10 fails closed on 3-arg UseOnContext overload");

        // 2. 1.21.1 mapped SymbolTable: mirrors builtin.blood (no UseOnContext.getItemInHand or
        //    isSecondaryUseActive; resolves stack via LivingEntity.getMainHandItem/getOffhandItem
        //    and sneak via Entity.isShiftKeyDown; resolves pos via BlockPos.asLong).
        String uoc121Int = internalName(FakeMappedUoc.class);
        String bp121Int = internalName(FakeMappedBlockPos.class);
        String dir121Int = internalName(FakeMappedDirection.class);
        String ent121Int = internalName(FakeMappedEntity.class);
        String liv121Int = internalName(FakeMappedLiving.class);
        String pl121Int = internalName(FakeMappedPlayer.class);
        String lvl121Int = internalName(FakeSideLevel121Custom.class);
        String stInt = internalName(FakeItemStack.class);
        String handInt = internalName(FakeInteractionHand.class);

        SymbolTable sym121 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", uoc121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/BlockPos", bp121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/Direction", dir121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/entity/Entity", ent121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/entity/LivingEntity", liv121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/entity/player/Player", pl121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/level/Level", lvl121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/item/ItemStack", stInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/InteractionHand", handInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/world/level/Level\tisClientSide", "customClient", "Z", SymbolTable.KIND_FIELD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedPos\t()Lnet/minecraft/core/BlockPos;",
                        "readPos", "()L" + bp121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedFace\t()Lnet/minecraft/core/Direction;",
                        "readFace", "()L" + dir121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetPlayer\t()Lnet/minecraft/world/entity/player/Player;",
                        "readPlayer", "()L" + pl121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetHand\t()Lnet/minecraft/world/InteractionHand;",
                        "readHand", "()L" + handInt + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetLevel\t()Lnet/minecraft/world/level/Level;",
                        "readLevel", "()L" + lvl121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/BlockPos\tasLong\t()J", "packed", "()J", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/Direction\tget3DDataValue\t()I", "faceIdx", "()I", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/entity/Entity\tisShiftKeyDown\t()Z", "shiftDown", "()Z", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/entity/LivingEntity\tgetMainHandItem\t()Lnet/minecraft/world/item/ItemStack;",
                        "mainStack", "()L" + stInt + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/entity/LivingEntity\tgetOffhandItem\t()Lnet/minecraft/world/item/ItemStack;",
                        "offStack", "()L" + stInt + ";", SymbolTable.KIND_METHOD)
        )));

        FakeSideLevel121Custom srv121 = new FakeSideLevel121Custom(false);
        FakeSideLevel121Custom cli121 = new FakeSideLevel121Custom(true);
        FakeItemStack wrenchMain = new FakeItemStack(0x1111L, 1);
        FakeItemStack wrenchOff = new FakeItemStack(0x2222L, 1);
        FakeMappedPlayer sneakingPlayer = new FakeMappedPlayer(true, wrenchMain, wrenchOff);
        FakeMappedPlayer standingPlayer = new FakeMappedPlayer(false, wrenchMain, wrenchOff);

        // Negative coords (-17, 64, -3), negative Y (-17, -64, -3), origin (0, 0, 0), and 26/12/26 bounds.
        int[][] coords = new int[][] {
            { -17, 64, -3 },
            { -17, -64, -3 },
            { 0, 0, 0 },
            { -33554432, -2048, -33554432 },
            { 33554431, 2047, 33554431 }
        };
        for (int i = 0; i < coords.length; i++) {
            int cx = coords[i][0];
            int cy = coords[i][1];
            int cz = coords[i][2];
            FakeMappedUoc ctx = new FakeMappedUoc(
                    new FakeMappedBlockPos(cx, cy, cz, false),
                    new FakeMappedDirection(i % 6),
                    sneakingPlayer,
                    FakeInteractionHand.MAIN_HAND,
                    srv121,
                    null,
                    false);
            UseOnTarget t = ProxyItemFactory.extractUseOnTarget(MC_1_21_1, sym121, ctx);
            check(t.hasHitPos, "coord[" + i + "] hasHitPos");
            eq(cx, t.x, "coord[" + i + "] x");
            eq(cy, t.y, "coord[" + i + "] y");
            eq(cz, t.z, "coord[" + i + "] z");
            // BlockPos.asLong layout: 26-bit X, 26-bit Z, 12-bit Y.
            long packed = t.pos64();
            eq(cx, (int) (packed >> 38), "coord[" + i + "] pos64 roundtrip x");
            eq(cy, (int) ((packed << 52) >> 52), "coord[" + i + "] pos64 roundtrip y");
            eq(cz, (int) ((packed << 26) >> 38), "coord[" + i + "] pos64 roundtrip z");
            check(t.level == srv121, "coord[" + i + "] level");
            check(t.player == sneakingPlayer, "coord[" + i + "] player");
            check(t.itemStack == wrenchMain, "coord[" + i + "] main hand stack via LivingEntity");
            eq(UseOnTarget.HAND_MAIN, t.hand, "coord[" + i + "] main hand");
            check(t.sneaking, "coord[" + i + "] sneaking true via Entity.isShiftKeyDown");
            eq(1, t.interactFlags(), "coord[" + i + "] interactFlags == 1 (sneak, main)");
        }

        // All 6 valid faces (0..5) and invalid faces (-1, 6, 99).
        for (int f = 0; f <= 5; f++) {
            FakeMappedUoc ctx = new FakeMappedUoc(
                    new FakeMappedBlockPos(-17, 64, -3, false),
                    new FakeMappedDirection(f),
                    standingPlayer,
                    FakeInteractionHand.OFF_HAND,
                    srv121,
                    null,
                    false);
            UseOnTarget t = ProxyItemFactory.extractUseOnTarget(MC_1_21_1, sym121, ctx);
            eq(f, t.face, "1.21.1 face " + f);
            eq(UseOnTarget.HAND_OFF, t.hand, "1.21.1 offhand " + f);
            check(!t.sneaking, "1.21.1 sneaking false " + f);
            eq(2, t.interactFlags(), "1.21.1 interactFlags == 2 (stand, offhand)");
            check(t.itemStack == wrenchOff, "1.21.1 offhand stack via LivingEntity");
        }
        int[] badFaces = new int[] { -1, 6, 99 };
        for (int i = 0; i < badFaces.length; i++) {
            FakeMappedUoc ctx = new FakeMappedUoc(
                    new FakeMappedBlockPos(1, 2, 3, false),
                    new FakeMappedDirection(badFaces[i]),
                    sneakingPlayer,
                    FakeInteractionHand.OFF_HAND,
                    srv121,
                    null,
                    false);
            UseOnTarget t = ProxyItemFactory.extractUseOnTarget(MC_1_21_1, sym121, ctx);
            check(t.hasHitPos, "bad face still keeps valid pos");
            eq(UseOnTarget.FACE_NONE, t.face, "out-of-range face " + badFaces[i] + " -> -1");
            eq(3, t.interactFlags(), "sneak + offhand interactFlags == 3");
        }

        // 3. Per-SymbolTable caching: steady-state calls perform zero rebinds, and distinct
        //    SymbolTable instances mapping alternate methods on the SAME class stay isolated.
        int bindsAfterWarm = ProxyItemFactory.useOnBindCountForTest();
        FakeMappedUoc warmCtx = new FakeMappedUoc(
                new FakeMappedBlockPos(-17, 64, -3, false),
                new FakeMappedDirection(4),
                sneakingPlayer,
                FakeInteractionHand.MAIN_HAND,
                srv121,
                null,
                false);
        for (int i = 0; i < 50; i++) {
            UseOnTarget t = ProxyItemFactory.extractUseOnTarget(MC_1_21_1, sym121, warmCtx);
            eq(-17, t.x, "cached x");
            eq(4, t.face, "cached face");
        }
        eq(bindsAfterWarm, ProxyItemFactory.useOnBindCountForTest(),
                "50 repeated extractUseOnTarget calls perform 0 rebinds");

        FakeItemStack directStack = new FakeItemStack(0x3333L, 1);
        SymbolTable sym121Alt = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", uoc121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/BlockPos", bp121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/Direction", dir121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/item/ItemStack", stInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedPos\t()Lnet/minecraft/core/BlockPos;",
                        "altPos", "()L" + bp121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedFace\t()Lnet/minecraft/core/Direction;",
                        "readFace", "()L" + dir121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetItemInHand\t()Lnet/minecraft/world/item/ItemStack;",
                        "directStack", "()L" + stInt + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tisSecondaryUseActive\t()Z",
                        "secondaryUse", "()Z", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/BlockPos\tgetX\t()I", "cx", "()I", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/BlockPos\tgetY\t()I", "cy", "()I", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/BlockPos\tgetZ\t()I", "cz", "()I", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/Direction\tget3DDataValue\t()I", "faceIdx", "()I", SymbolTable.KIND_METHOD)
        )));
        FakeMappedUoc altCtx = new FakeMappedUoc(
                new FakeMappedBlockPos(-17, 64, -3, false),
                new FakeMappedDirection(2),
                standingPlayer,
                FakeInteractionHand.MAIN_HAND,
                srv121,
                directStack,
                true);
        UseOnTarget altT = ProxyItemFactory.extractUseOnTarget(MC_1_21_1, sym121Alt, altCtx);
        check(altT.hasHitPos, "alt SymbolTable getX/Y/Z hasHitPos");
        eq(100, altT.x, "alt SymbolTable reads altPos.cx");
        eq(-5, altT.y, "alt SymbolTable reads altPos.cy");
        eq(200, altT.z, "alt SymbolTable reads altPos.cz");
        eq(2, altT.face, "alt SymbolTable face");
        check(altT.itemStack == directStack, "alt SymbolTable reads UseOnContext.getItemInHand directly");
        check(altT.sneaking, "alt SymbolTable reads UseOnContext.isSecondaryUseActive directly");
        int bindsAfterAlt = ProxyItemFactory.useOnBindCountForTest();
        check(bindsAfterAlt > bindsAfterWarm, "distinct SymbolTable bound its own handles");
        // Switch back to sym121 and back to sym121Alt: zero additional binds.
        eq(-17, ProxyItemFactory.extractUseOnTarget(MC_1_21_1, sym121, warmCtx).x, "switch back to sym121");
        eq(100, ProxyItemFactory.extractUseOnTarget(MC_1_21_1, sym121Alt, altCtx).x, "switch back to sym121Alt");
        eq(bindsAfterAlt, ProxyItemFactory.useOnBindCountForTest(), "switching between cached SymbolTables does not rebind");

        // 4. Vec3i.getX/Y/Z fallback and Player.isShiftKeyDown fallback.
        SymbolTable symVec3i = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", uoc121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/BlockPos", bp121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/Vec3i", bp121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/entity/player/Player", pl121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedPos\t()Lnet/minecraft/core/BlockPos;",
                        "readPos", "()L" + bp121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetPlayer\t()Lnet/minecraft/world/entity/player/Player;",
                        "readPlayer", "()L" + pl121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/Vec3i\tgetX\t()I", "cx", "()I", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/Vec3i\tgetY\t()I", "cy", "()I", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/Vec3i\tgetZ\t()I", "cz", "()I", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/entity/player/Player\tisShiftKeyDown\t()Z", "shiftDown", "()Z", SymbolTable.KIND_METHOD)
        )));
        UseOnTarget v3t = ProxyItemFactory.extractUseOnTarget(MC_1_21_1, symVec3i, warmCtx);
        check(v3t.hasHitPos, "Vec3i fallback hasHitPos");
        eq(-17, v3t.x, "Vec3i x");
        eq(64, v3t.y, "Vec3i y");
        eq(-3, v3t.z, "Vec3i z");
        check(v3t.sneaking, "Player.isShiftKeyDown fallback");

        // 5. Missing-symbol, null-return, throwing-asLong, wrong-return-type, and unrelated-class fail-closed checks.
        SymbolTable symNoPos = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", uoc121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/Direction", dir121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedFace\t()Lnet/minecraft/core/Direction;",
                        "readFace", "()L" + dir121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/Direction\tget3DDataValue\t()I", "faceIdx", "()I", SymbolTable.KIND_METHOD)
        )));
        UseOnTarget noPosT = ProxyItemFactory.extractUseOnTarget(MC_1_21_1, symNoPos, warmCtx);
        check(!noPosT.hasHitPos, "missing getClickedPos fails closed with hasHitPos == false");
        eq(0, noPosT.x, "missing getClickedPos x == 0");
        eq(4, noPosT.face, "missing getClickedPos still preserves mapped face");
        check(noPosT.itemStack == null, "missing stack symbols -> null");
        check(!noPosT.sneaking, "missing sneak symbols -> false");
        int bindsNoPos = ProxyItemFactory.useOnBindCountForTest();
        for (int i = 0; i < 10; i++) {
            check(!ProxyItemFactory.extractUseOnTarget(MC_1_21_1, symNoPos, warmCtx).hasHitPos, "neg-cached");
        }
        eq(bindsNoPos, ProxyItemFactory.useOnBindCountForTest(), "missing-symbol negative lookup is cached");

        SymbolTable symPartialXyz = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", uoc121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/BlockPos", bp121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedPos\t()Lnet/minecraft/core/BlockPos;",
                        "readPos", "()L" + bp121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/BlockPos\tgetX\t()I", "cx", "()I", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/BlockPos\tgetY\t()I", "cy", "()I", SymbolTable.KIND_METHOD)
        )));
        check(!ProxyItemFactory.extractUseOnTarget(MC_1_21_1, symPartialXyz, warmCtx).hasHitPos,
                "partial getX/getY without getZ fails closed");

        SymbolTable symWrongRet = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", uoc121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/BlockPos", bp121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedPos\t()Lnet/minecraft/core/BlockPos;",
                        "notAPos", "()L" + bp121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/BlockPos\tasLong\t()J", "packed", "()J", SymbolTable.KIND_METHOD)
        )));
        check(!ProxyItemFactory.extractUseOnTarget(MC_1_21_1, symWrongRet, warmCtx).hasHitPos,
                "wrong return type on getClickedPos fails closed");

        // Null BlockPos return and throwing BlockPos.asLong().
        FakeMappedUoc nullPosCtx = new FakeMappedUoc(null, new FakeMappedDirection(1), sneakingPlayer,
                FakeInteractionHand.MAIN_HAND, srv121, null, false);
        check(!ProxyItemFactory.extractUseOnTarget(MC_1_21_1, sym121, nullPosCtx).hasHitPos,
                "null getClickedPos() return fails closed");
        FakeMappedUoc throwPosCtx = new FakeMappedUoc(new FakeMappedBlockPos(1, 2, 3, true),
                new FakeMappedDirection(1), sneakingPlayer, FakeInteractionHand.MAIN_HAND, srv121, null, false);
        check(!ProxyItemFactory.extractUseOnTarget(MC_1_21_1, sym121, throwPosCtx).hasHitPos,
                "throwing BlockPos.asLong() fails closed");

        // Unrelated runtime class rejected by non-identity SymbolTable.
        check(!ProxyItemFactory.extractUseOnTarget(MC_1_21_1, sym121, new FakeUseOnContext()).hasHitPos,
                "unrelated class rejected against mapped UseOnContext");

        // Missing getOffhandItem must not leak getMainHandItem when hand is OFF_HAND.
        SymbolTable symNoOff = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", uoc121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/entity/LivingEntity", liv121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/entity/player/Player", pl121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/InteractionHand", handInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/item/ItemStack", stInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetPlayer\t()Lnet/minecraft/world/entity/player/Player;",
                        "readPlayer", "()L" + pl121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetHand\t()Lnet/minecraft/world/InteractionHand;",
                        "readHand", "()L" + handInt + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/entity/LivingEntity\tgetMainHandItem\t()Lnet/minecraft/world/item/ItemStack;",
                        "mainStack", "()L" + stInt + ";", SymbolTable.KIND_METHOD)
        )));
        FakeMappedUoc offCtx = new FakeMappedUoc(null, null, sneakingPlayer, FakeInteractionHand.OFF_HAND, srv121, null, false);
        UseOnTarget noOffT = ProxyItemFactory.extractUseOnTarget(MC_1_21_1, symNoOff, offCtx);
        eq(UseOnTarget.HAND_OFF, noOffT.hand, "offhand detected");
        check(noOffT.itemStack == null, "missing getOffhandItem does not return main-hand stack");

        // Missing Direction.get3DDataValue fails closed to -1 (does not guess Enum.ordinal()).
        SymbolTable symNoDir3d = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", uoc121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/BlockPos", bp121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/Direction", dir121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedPos\t()Lnet/minecraft/core/BlockPos;",
                        "readPos", "()L" + bp121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedFace\t()Lnet/minecraft/core/Direction;",
                        "readFace", "()L" + dir121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/BlockPos\tasLong\t()J", "packed", "()J", SymbolTable.KIND_METHOD)
        )));
        UseOnTarget noDirT = ProxyItemFactory.extractUseOnTarget(MC_1_21_1, symNoDir3d, warmCtx);
        check(noDirT.hasHitPos, "missing Direction.get3DDataValue keeps hasHitPos");
        eq(UseOnTarget.FACE_NONE, noDirT.face, "missing Direction.get3DDataValue fails closed to -1");

        // 6. 26.1.2 identity mode (both full UseOnContext and minimal context falling back to player).
        SymbolTable id26 = SymbolTable.identity(MC_26_1_2);
        FakeSideLevel26 srv26 = new FakeSideLevel26(false);
        FakeSideLevel26 cli26 = new FakeSideLevel26(true);
        FakePlayer26Rich pl26 = new FakePlayer26Rich(true, wrenchMain, wrenchOff);
        FakeUoc26Rich uoc26 = new FakeUoc26Rich(
                new FakeBlockPos26(-17, 64, -3), FakeDirection.WEST, pl26,
                FakeInteractionHand.OFF_HAND, srv26, directStack, true);
        UseOnTarget t26 = ProxyItemFactory.extractUseOnTarget(MC_26_1_2, id26, uoc26);
        check(t26.hasHitPos, "26.1.2 hasHitPos");
        eq(-17, t26.x, "26.1.2 x");
        eq(64, t26.y, "26.1.2 y");
        eq(-3, t26.z, "26.1.2 z");
        eq(4, t26.face, "26.1.2 WEST == 4");
        eq(UseOnTarget.HAND_OFF, t26.hand, "26.1.2 offhand");
        check(t26.sneaking, "26.1.2 sneaking");
        check(t26.itemStack == directStack, "26.1.2 direct getItemInHand");
        check(t26.level == srv26, "26.1.2 level");
        check(t26.player == pl26, "26.1.2 player");

        // Minimal 26.1.2 context without getItemInHand or isSecondaryUseActive -> uses player + getX/Y/Z.
        FakeUoc26Minimal min26 = new FakeUoc26Minimal(
                new FakeBlockPos26Xyz(-17, 64, -3), FakeDirection.EAST, pl26,
                FakeInteractionHand.MAIN_HAND, srv26);
        UseOnTarget tm26 = ProxyItemFactory.extractUseOnTarget(MC_26_1_2, id26, min26);
        check(tm26.hasHitPos, "26.1.2 minimal hasHitPos");
        eq(-17, tm26.x, "26.1.2 minimal x");
        eq(64, tm26.y, "26.1.2 minimal y");
        eq(-3, tm26.z, "26.1.2 minimal z");
        eq(5, tm26.face, "26.1.2 EAST == 5");
        check(tm26.sneaking, "26.1.2 minimal sneak via player.isShiftKeyDown");
        check(tm26.itemStack == wrenchMain, "26.1.2 minimal stack via player.getMainHandItem");

        // 7. 1.7.10 direct coordinate overload (all 6 faces, invalid side, sneaking via SymbolTable).
        String ent17Int = internalName(FakeEntity17.class);
        SymbolTable sym17 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_7_10, Arrays.asList(
                new MvEntry("C\tnet/minecraft/entity/Entity", ent17Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/entity/Entity\tisSneaking\t()Z", "crouching", "()Z", SymbolTable.KIND_METHOD)
        )));
        FakeSideWorld17 w17 = new FakeSideWorld17(false);
        FakeEntity17 pl17Sneak = new FakeEntity17(true);
        FakeEntity17 pl17Stand = new FakeEntity17(false);
        for (int s = 0; s <= 5; s++) {
            UseOnTarget t17 = ProxyItemFactory.extractUseOnTarget(sym17, wrenchMain, pl17Sneak, w17, -17, 64, -3, s);
            check(t17.hasHitPos, "1.7.10 hasHitPos");
            eq(-17, t17.x, "1.7.10 x");
            eq(64, t17.y, "1.7.10 y");
            eq(-3, t17.z, "1.7.10 z");
            eq(s, t17.face, "1.7.10 side " + s);
            eq(UseOnTarget.HAND_MAIN, t17.hand, "1.7.10 main hand");
            check(t17.sneaking, "1.7.10 sneaking true");
            check(t17.level == w17, "1.7.10 world");
            check(t17.player == pl17Sneak, "1.7.10 player");
            check(t17.itemStack == wrenchMain, "1.7.10 stack");
        }
        check(!ProxyItemFactory.extractUseOnTarget(sym17, wrenchMain, pl17Stand, w17, 0, 0, 0, 1).sneaking,
                "1.7.10 sneaking false");
        check(!ProxyItemFactory.extractUseOnTarget(null, wrenchMain, pl17Sneak, w17, 1, 2, 3, 1).sneaking,
                "1.7.10 null SymbolTable -> sneaking false");
        eq(UseOnTarget.FACE_NONE,
                ProxyItemFactory.extractUseOnTarget(sym17, wrenchMain, pl17Stand, w17, 1, 2, 3, 7).face,
                "1.7.10 invalid side -> -1");

        // 8. End-to-end dispatch through emitted ProxyItem bytecode subclasses (verified via ClassFile.of().verify()).
        resetAll();
        ItemDef88 wrenchDef = new ItemDef88(42, "marrow:test_wrench", 0xABCD_1234L, 0, 0, 1, 0, 0,
                ItemDef88.RARITY_COMMON, ItemDef88.ITEM_TOOL, 0, ItemDef88.ARMOR_NONE,
                0f, 0f, 1.0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0);
        ProxyItemFactory.registerItemDef(wrenchDef);
        ProxyItemFactory.setSymbols(MC_1_21_1, sym121);
        ProxyItemFactory.setSymbols(MC_26_1_2, id26);

        ItemSymbols s26 = ItemSymbols.forVersion(MC_26_1_2, null).toBuilder()
                .item(FakeItem.class.getName())
                .itemProperties(FakeItemProps.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .blockState(FakeBlockState.class.getName())
                .level(FakeLevel.class.getName())
                .player(FakePlayer.class.getName())
                .interactionHand(FakeInteractionHand.class.getName())
                .useOnContext(FakeUseOnContext.class.getName())
                .interactionResult(FakeInteractionResult.class.getName())
                .build();
        byte[] b26 = ProxyItemFactory.generate(ItemSpec.builder(MC_26_1_2)
                .className("com/marrow/generated/UseOnTargetItem_26")
                .symbols(s26)
                .build());
        verify(verifier, "UseOnTargetItem_26", b26);
        final FakeItem item26 = (FakeItem) ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.UseOnTargetItem_26", b26)
                .getConstructor(FakeItemProps.class, int.class)
                .newInstance(new FakeItemProps(), Integer.valueOf(42));

        ItemSymbols s121 = ItemSymbols.forVersion(MC_1_21_1, null).toBuilder()
                .armorItem121(FakeArmor121.class.getName())
                .holder121(FakeHolder121.class.getName())
                .armorType121(FakeArmorType121.class.getName())
                .itemProperties(FakeItemProps.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .blockState(FakeBlockState.class.getName())
                .level(FakeLevel.class.getName())
                .player(FakePlayer.class.getName())
                .interactionHand(FakeInteractionHand.class.getName())
                .useOnContext(FakeUseOnContext.class.getName())
                .interactionResult(FakeInteractionResult.class.getName())
                .interactionResultHolder121(FakeResultHolder121.class.getName())
                .build();
        byte[] b121 = ProxyItemFactory.generate(ItemSpec.builder(MC_1_21_1)
                .kind(ItemKind.ARMOR)
                .className("com/marrow/generated/UseOnTargetItem_121")
                .symbols(s121)
                .build());
        verify(verifier, "UseOnTargetItem_121", b121);
        FakeArmor121 item121 = (FakeArmor121) ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.UseOnTargetItem_121", b121)
                .getConstructor(FakeHolder121.class, FakeArmorType121.class, FakeItemProps.class, int.class)
                .newInstance(new FakeHolder121(), new FakeArmorType121(), new FakeItemProps(), Integer.valueOf(42));

        // Passing sym17 to ItemSymbols.forVersion auto-registers it for dispatchItemUseOn17.
        ItemSymbols s17 = ItemSymbols.forVersion(MC_1_7_10, sym17).toBuilder()
                .item(FakeItem17.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .block(FakeBlock17.class.getName())
                .world17(FakeLevel.class.getName())
                .player(FakePlayer.class.getName())
                .build();
        byte[] b17 = ProxyItemFactory.generate(ItemSpec.builder(MC_1_7_10)
                .className("com/marrow/generated/UseOnTargetItem_17")
                .symbols(s17)
                .build());
        verify(verifier, "UseOnTargetItem_17", b17);
        FakeItem17 item17 = (FakeItem17) ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.UseOnTargetItem_17", b17)
                .getConstructor(int.class)
                .newInstance(Integer.valueOf(42));

        final List<String> order = new ArrayList<String>();
        final UseOnTarget[] seenListener = new UseOnTarget[1];
        final UseOnTarget[] seenHook = new UseOnTarget[1];
        final ItemActionEvent[] seenEvent = new ItemActionEvent[1];
        final int[] listenerRet = new int[] { OUT_CANCEL_INTERACT };
        final int[] hookRet = new int[1];
        final boolean[] throwInListener = new boolean[1];
        final boolean[] nestedCall = new boolean[1];

        ProxyItemFactory.setUseOnTargetListener(new UseOnTargetListener() {
            @Override
            public int onUseOn(int defId, long idHash, UseOnTarget target, Object useOnContext, int versionTag) {
                order.add("listener");
                eq(42, defId, "listener defId");
                eq(0xABCD_1234L, idHash, "listener idHash");
                seenListener[0] = target;
                check(ProxyItemFactory.currentUseOnTarget() == target, "currentUseOnTarget active in listener");
                if (throwInListener[0]) {
                    throw new IllegalStateException("boom");
                }
                return listenerRet[0];
            }
        });
        MarrowBridge.dispatcher = new StubDispatcher() {
            @Override
            public int onHook(long hookBit) {
                if (hookBit == HOOK_ITEM_ACTION) {
                    order.add("hook");
                    seenHook[0] = ProxyItemFactory.currentUseOnTarget();
                    if (nestedCall[0]) {
                        nestedCall[0] = false;
                        UseOnTarget outer = ProxyItemFactory.currentUseOnTarget();
                        FakeUoc26Rich innerCtx = new FakeUoc26Rich(
                                new FakeBlockPos26(9, 10, 11), FakeDirection.UP, pl26,
                                FakeInteractionHand.MAIN_HAND, srv26, wrenchMain, false);
                        item26.useOn(innerCtx);
                        check(ProxyItemFactory.currentUseOnTarget() == outer, "nested useOn restores outer target");
                    }
                }
                return hookRet[0];
            }
        };
        ProxyItemFactory.setItemActionHandler(new ItemActionHandler() {
            @Override
            public int onItemAction(ItemActionEvent ev) {
                order.add("handler");
                seenEvent[0] = ev;
                check(ProxyItemFactory.currentUseOnTarget() == ev.target, "currentUseOnTarget active in handler");
                return 0;
            }
        });
        MarrowBridge.activeHooksMask = HOOK_ITEM_ACTION;

        // 1.21.1 server useOn: listener -> hook -> handler, single getLevel() read.
        FakeMappedUoc dispatchCtx121 = new FakeMappedUoc(
                new FakeMappedBlockPos(-17, 64, -3, false),
                new FakeMappedDirection(3),
                sneakingPlayer,
                FakeInteractionHand.OFF_HAND,
                srv121,
                null,
                false);
        check(ProxyItemFactory.currentUseOnTarget() == null, "currentUseOnTarget null before dispatch");
        check(item121.a(dispatchCtx121) == FakeInteractionResult.SUCCESS,
                "1.21.1 listener OUT_CANCEL_INTERACT -> SUCCESS");
        check(ProxyItemFactory.currentUseOnTarget() == null, "currentUseOnTarget null after dispatch");
        eq(1, dispatchCtx121.levelCalls, "1.21.1 dispatchItemUseOn calls getLevel() once");
        check(order.equals(Arrays.asList("listener", "hook", "handler")), "dispatch order listener -> hook -> handler");
        check(seenListener[0] == seenHook[0], "hook sees same UseOnTarget as listener");
        eq(-17, seenEvent[0].x, "1.21.1 event x");
        eq(64, seenEvent[0].y, "1.21.1 event y");
        eq(-3, seenEvent[0].z, "1.21.1 event z");
        eq(3, seenEvent[0].side, "1.21.1 event side");
        check(seenEvent[0].hand == FakeInteractionHand.OFF_HAND, "1.21.1 event hand object");
        check(seenEvent[0].player == sneakingPlayer, "1.21.1 event player");
        check(seenEvent[0].stack == wrenchOff, "1.21.1 event stack");
        check(seenEvent[0].target == seenListener[0], "1.21.1 event.target");

        // 1.21.1 client useOn: skips listener, hook, handler, and getClickedPos.
        order.clear();
        FakeMappedUoc clientCtx121 = new FakeMappedUoc(
                new FakeMappedBlockPos(1, 2, 3, false),
                new FakeMappedDirection(0),
                sneakingPlayer,
                FakeInteractionHand.MAIN_HAND,
                cli121,
                null,
                false);
        check(item121.a(clientCtx121) == FakeInteractionResult.PASS, "1.21.1 client useOn -> PASS");
        eq(0, order.size(), "1.21.1 client useOn triggers no callbacks");
        eq(0, clientCtx121.posCalls, "1.21.1 client useOn does not read getClickedPos");

        // 26.1.2 server useOn with OUT_CANCEL_EVENT -> CONSUME, plus nested call restoration.
        order.clear();
        listenerRet[0] = OUT_CANCEL_EVENT;
        nestedCall[0] = true;
        check(item26.useOn(uoc26) == FakeInteractionResult.CONSUME,
                "26.1.2 listener OUT_CANCEL_EVENT -> CONSUME");
        check(ProxyItemFactory.currentUseOnTarget() == null, "currentUseOnTarget cleared after nested dispatch");

        // 26.1.2 client useOn skips callbacks.
        order.clear();
        FakeUoc26Rich cliUoc26 = new FakeUoc26Rich(
                new FakeBlockPos26(1, 2, 3), FakeDirection.UP, pl26,
                FakeInteractionHand.MAIN_HAND, cli26, directStack, false);
        check(item26.useOn(cliUoc26) == FakeInteractionResult.PASS, "26.1.2 client useOn -> PASS");
        eq(0, order.size(), "26.1.2 client useOn triggers no callbacks");

        // 1.7.10 server onItemUse forwards UseOnTarget with sneaking resolved via auto-registered sym17.
        order.clear();
        listenerRet[0] = OUT_CANCEL_INTERACT;
        check(item17.a(wrenchMain, pl17Sneak, w17, -17, 64, -3, 5, 0.5f, 0.5f, 0.5f),
                "1.7.10 onItemUse OUT_CANCEL_INTERACT -> true");
        check(order.equals(Arrays.asList("listener", "hook", "handler")), "1.7.10 dispatch order");
        check(seenListener[0].hasHitPos, "1.7.10 target hasHitPos");
        eq(-17, seenListener[0].x, "1.7.10 target x");
        eq(64, seenListener[0].y, "1.7.10 target y");
        eq(-3, seenListener[0].z, "1.7.10 target z");
        eq(5, seenListener[0].face, "1.7.10 target face");
        check(seenListener[0].sneaking, "1.7.10 target sneaking");
        check(ProxyItemFactory.currentUseOnTarget() == null, "1.7.10 currentUseOnTarget cleared");

        // Exception inside listener still clears ThreadLocal currentUseOnTarget.
        throwInListener[0] = true;
        boolean caught = false;
        try {
            item26.useOn(uoc26);
        } catch (IllegalStateException expected) {
            caught = true;
        }
        check(caught, "listener exception propagates");
        check(ProxyItemFactory.currentUseOnTarget() == null, "currentUseOnTarget cleared after exception");
        throwInListener[0] = false;

        // resetRuntimeStateForTest clears UseOnTargetListener.
        ProxyItemFactory.resetRuntimeStateForTest();
        MarrowBridge.activeHooksMask = HOOK_ITEM_ACTION;
        order.clear();
        ProxyItemFactory.setItemActionHandler(new ItemActionHandler() {
            @Override
            public int onItemAction(ItemActionEvent ev) {
                order.add("handlerOnly");
                return 0;
            }
        });
        item26.useOn(uoc26);
        check(order.equals(Arrays.asList("hook", "handlerOnly")), "resetRuntimeStateForTest clears listener");

        testUseOnSymbolSnapshotIsolation(item121, sym121, sneakingPlayer, cli121, srv121);
    }

    private static void testUseOnSymbolSnapshotIsolation(
            final FakeArmor121 item121,
            SymbolTable sym121,
            FakeMappedPlayer player,
            FakeSideLevel121Custom cli121,
            FakeSideLevel121Custom srv121) throws Exception {
        resetAll();
        ProxyItemFactory.registerItemDef(new ItemDef88(42, "marrow:test_wrench", 0xABCD_1234L, 0, 0, 1, 0, 0,
                ItemDef88.RARITY_COMMON, ItemDef88.ITEM_TOOL, 0, ItemDef88.ARMOR_NONE,
                0f, 0f, 1.0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0));
        final List<String> order = Collections.synchronizedList(new ArrayList<String>());
        final UseOnTarget[] seenTarget = new UseOnTarget[1];
        ProxyItemFactory.setUseOnTargetListener(new UseOnTargetListener() {
            @Override
            public int onUseOn(int defId, long idHash, UseOnTarget target, Object useOnContext, int versionTag) {
                order.add("listener");
                seenTarget[0] = target;
                return OUT_CANCEL_INTERACT;
            }
        });
        MarrowBridge.dispatcher = new StubDispatcher() {
            @Override
            public int onHook(long hookBit) {
                if (hookBit == HOOK_ITEM_ACTION) {
                    order.add("hook");
                }
                return 0;
            }
        };
        ProxyItemFactory.setItemActionHandler(new ItemActionHandler() {
            @Override
            public int onItemAction(ItemActionEvent ev) {
                order.add("handler");
                return 0;
            }
        });
        MarrowBridge.activeHooksMask = HOOK_ITEM_ACTION;

        // 1. Clearing symbols while paused inside readLevel must still skip all client callbacks
        //    (both on a cold level class and when already warmed), without poisoning the null entry.
        FakeSideLevel121Cold coldClient = new FakeSideLevel121Cold(true);
        FakeSideLevel121Custom[] levelsToTest = new FakeSideLevel121Custom[] { coldClient, cli121 };
        for (int i = 0; i < levelsToTest.length; i++) {
            order.clear();
            ProxyItemFactory.setSymbols(MC_1_21_1, sym121);
            final CountDownLatch entered = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            final FakeMappedUoc pausingCtx = new FakeMappedUoc(
                    new FakeMappedBlockPos(1, 2, 3, false),
                    new FakeMappedDirection(0),
                    player,
                    FakeInteractionHand.MAIN_HAND,
                    levelsToTest[i],
                    null,
                    false) {
                @Override
                public FakeSideLevel121Custom readLevel() {
                    FakeSideLevel121Custom lvl = super.readLevel();
                    entered.countDown();
                    try {
                        release.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                    return lvl;
                }
            };
            final Object[] res = new Object[1];
            final Throwable[] err = new Throwable[1];
            Thread worker = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        res[0] = item121.a(pausingCtx);
                    } catch (Throwable t) {
                        err[0] = t;
                    }
                }
            }, "proxy-item-sym-clear-" + i);
            worker.start();
            try {
                check(entered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "worker entered readLevel before symbol clear");
                ProxyItemFactory.setSymbols(MC_1_21_1, null);
            } finally {
                release.countDown();
            }
            worker.join(HostSuite.HANG_SECONDS * 1_000L);
            check(!worker.isAlive(), "worker thread finished after symbol clear");
            check(err[0] == null, "worker threw no error after symbol clear");
            check(res[0] == FakeInteractionResult.PASS, "client useOn returns PASS when symbols cleared mid-dispatch");
            eq(0, order.size(), "client useOn skips listener, hook, and handler when symbols cleared mid-dispatch");
            eq(0, pausingCtx.posCalls, "client useOn does not read getClickedPos when symbols cleared mid-dispatch");
            check(!ProxyItemFactory.isClientSide(levelsToTest[i], MC_1_21_1),
                    "in-flight mapped snapshot does not poison null SymbolTable side cache");
        }

        // 2. Replacing symbols with an alternate table mapping isClientSide to a false field
        //    mid-dispatch still honors the captured snapshot and keeps both cache entries isolated.
        String dualLvlInt = internalName(FakeSideLevel121Dual.class);
        SymbolTable symAltSide = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/level/Level", dualLvlInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/world/level/Level\tisClientSide", "altClient", "Z", SymbolTable.KIND_FIELD)
        )));
        FakeSideLevel121Dual dualLevel = new FakeSideLevel121Dual(true, false);
        order.clear();
        ProxyItemFactory.setSymbols(MC_1_21_1, sym121);
        final CountDownLatch swapEntered = new CountDownLatch(1);
        final CountDownLatch swapRelease = new CountDownLatch(1);
        final FakeMappedUoc swapCtx = new FakeMappedUoc(
                new FakeMappedBlockPos(4, 5, 6, false),
                new FakeMappedDirection(1),
                player,
                FakeInteractionHand.MAIN_HAND,
                dualLevel,
                null,
                false) {
            @Override
            public FakeSideLevel121Custom readLevel() {
                FakeSideLevel121Custom lvl = super.readLevel();
                swapEntered.countDown();
                try {
                    swapRelease.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return lvl;
            }
        };
        final Object[] swapRes = new Object[1];
        final Throwable[] swapErr = new Throwable[1];
        Thread swapWorker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    swapRes[0] = item121.a(swapCtx);
                } catch (Throwable t) {
                    swapErr[0] = t;
                }
            }
        }, "proxy-item-sym-swap");
        swapWorker.start();
        try {
            check(swapEntered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "worker entered readLevel before symbol swap");
            ProxyItemFactory.setSymbols(MC_1_21_1, symAltSide);
        } finally {
            swapRelease.countDown();
        }
        swapWorker.join(HostSuite.HANG_SECONDS * 1_000L);
        check(!swapWorker.isAlive(), "worker thread finished after symbol swap");
        check(swapErr[0] == null, "worker threw no error after symbol swap");
        check(swapRes[0] == FakeInteractionResult.PASS, "client useOn returns PASS when symbols swapped mid-dispatch");
        eq(0, order.size(), "client useOn skips callbacks when symbols swapped mid-dispatch");
        check(!ProxyItemFactory.isClientSide(dualLevel, MC_1_21_1),
                "subsequent lookup sees replacement SymbolTable mapping");
        ProxyItemFactory.setSymbols(MC_1_21_1, sym121);
        check(ProxyItemFactory.isClientSide(dualLevel, MC_1_21_1),
                "restoring original SymbolTable retains its isolated side mapping");

        // 3. Fallback resolveContextLevel path also passes the same SymbolTable snapshot to isClientSide.
        //    FakeSideUseOnContext121Custom.fetchWorld() returns FakeLevel (not FakeSideLevel121Custom),
        //    so strict UseOnContextHandles skips it and dispatch uses resolveContextLevel.
        String customLvlInt = internalName(FakeSideLevel121Custom.class);
        String customUocInt = internalName(FakeSideUseOnContext121Custom.class);
        SymbolTable symFallback = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/level/Level", customLvlInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/world/level/Level\tisClientSide", "customClient", "Z", SymbolTable.KIND_FIELD),
                new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", customUocInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetLevel\t()Lnet/minecraft/world/level/Level;",
                        "fetchWorld", "()L" + customLvlInt + ";", SymbolTable.KIND_METHOD)
        )));
        order.clear();
        ProxyItemFactory.setSymbols(MC_1_21_1, symFallback);
        final CountDownLatch fbEntered = new CountDownLatch(1);
        final CountDownLatch fbRelease = new CountDownLatch(1);
        final FakeSideUseOnContext121Custom fbCtx = new FakeSideUseOnContext121Custom(new FakeSideLevel121Cold(true)) {
            @Override
            public FakeLevel fetchWorld() {
                FakeLevel lvl = super.fetchWorld();
                fbEntered.countDown();
                try {
                    fbRelease.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return lvl;
            }
        };
        final Object[] fbRes = new Object[1];
        final Throwable[] fbErr = new Throwable[1];
        Thread fbWorker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    fbRes[0] = item121.a(fbCtx);
                } catch (Throwable t) {
                    fbErr[0] = t;
                }
            }
        }, "proxy-item-sym-fallback");
        fbWorker.start();
        try {
            check(fbEntered.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "worker entered fetchWorld before symbol clear");
            ProxyItemFactory.setSymbols(MC_1_21_1, null);
        } finally {
            fbRelease.countDown();
        }
        fbWorker.join(HostSuite.HANG_SECONDS * 1_000L);
        check(!fbWorker.isAlive(), "fallback worker finished");
        check(fbErr[0] == null, "fallback worker threw no error");
        check(fbRes[0] == FakeInteractionResult.PASS, "fallback context path skips client callbacks after clear");
        eq(0, order.size(), "fallback context path triggers no callbacks after clear");

        // 4. Server dispatch paused inside readLevel while symbols are cleared still extracts with its snapshot.
        order.clear();
        seenTarget[0] = null;
        ProxyItemFactory.setSymbols(MC_1_21_1, sym121);
        FakeMappedUoc srvClearingCtx = new FakeMappedUoc(
                new FakeMappedBlockPos(11, 22, 33, false),
                new FakeMappedDirection(2),
                player,
                FakeInteractionHand.MAIN_HAND,
                srv121,
                null,
                false) {
            @Override
            public FakeSideLevel121Custom readLevel() {
                FakeSideLevel121Custom lvl = super.readLevel();
                ProxyItemFactory.setSymbols(MC_1_21_1, null);
                return lvl;
            }
        };
        check(item121.a(srvClearingCtx) == FakeInteractionResult.SUCCESS,
                "server useOn still completes with snapshot after mid-dispatch clear");
        check(order.equals(Arrays.asList("listener", "hook", "handler")),
                "server useOn invokes all callbacks after mid-dispatch clear");
        check(seenTarget[0] != null && seenTarget[0].hasHitPos && seenTarget[0].x == 11,
                "server useOn extracts target coordinates from captured snapshot");

        // 5. Same class across distinct version tags with null SymbolTable stays isolated, and a
        //    collected SymbolTable never collides with a null SymbolTable cache lookup.
        ProxyItemFactory.setSymbols(MC_1_7_10, null);
        ProxyItemFactory.setSymbols(MC_1_21_1, null);
        ProxyItemFactory.setSymbols(MC_26_1_2, null);
        FakeSideLevelMultiTag multi = new FakeSideLevelMultiTag(true, false, true);
        check(ProxyItemFactory.isClientSide(multi, MC_1_7_10), "null-table 1.7.10 reads isRemote=true");
        check(!ProxyItemFactory.isClientSide(multi, MC_1_21_1), "null-table 1.21.1 reads B=false");
        check(ProxyItemFactory.isClientSide(multi, MC_26_1_2), "null-table 26.1.2 reads isClientSide()=true");

        FakeSideLevel121Gc gcLevel = new FakeSideLevel121Gc(true);
        WeakReference<SymbolTable> gcSymRef = installAndCheckEphemeralSideSymbols(gcLevel);
        for (int attempt = 0; attempt < 20 && gcSymRef.get() != null; attempt++) {
            System.gc();
            try {
                Thread.sleep(10L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        check(!ProxyItemFactory.isClientSide(gcLevel, MC_1_21_1),
                "null SymbolTable lookup never matches a cleared WeakSymCache entry");
        ProxyItemFactory.resetRuntimeStateForTest();
    }

    private static final class RecordedItemMailbox {
        int calls;
        int defId = -1;
        long idHash = -1L;
        int actorId = -1;
        UseOnTarget target;
        Object useOnContext;
        int versionTag = -1;
        boolean hasHitPos;
        long pos64 = -1L;
        int face = 99;
        int hand = -1;
        boolean sneaking;
        int interactFlags = -1;
        Object player;
        Object stack;

        void record(int defId, long idHash, UseOnTarget target, Object useOnContext, int versionTag) {
            this.calls++;
            this.defId = defId;
            this.idHash = idHash;
            this.target = target;
            this.useOnContext = useOnContext;
            this.versionTag = versionTag;
            this.hasHitPos = target.hasHitPos;
            this.pos64 = target.pos64();
            this.face = target.face;
            this.hand = target.hand;
            this.sneaking = target.sneaking;
            this.interactFlags = target.interactFlags();
            this.player = target.player;
            this.stack = target.itemStack;
            this.actorId = (target.player instanceof FakeActorHolder)
                    ? ((FakeActorHolder) target.player).actorId()
                    : 0;
        }
    }

    private static void testUntargetedItemUseClearsPriorTarget(Verifier24 verifier) throws Exception {
        resetAll();
        try {
            // 1. UseOnTarget.untargeted factory invariants.
            check(UseOnTarget.untargeted(UseOnTarget.HAND_MAIN, false, null, null, null) == UseOnTarget.EMPTY,
                    "untargeted all-default reuses UseOnTarget.EMPTY");
            FakeLevel dummyLevel = new FakeLevel();
            FakeItemStack dummyStack = new FakeItemStack(7L, 3);
            FakePlayer dummyPlayer = new FakePlayer(dummyStack);
            UseOnTarget offSneak = UseOnTarget.untargeted(
                    UseOnTarget.HAND_OFF, true, dummyLevel, dummyPlayer, dummyStack);
            check(!offSneak.hasHitPos, "untargeted hasHitPos is false");
            eq(0, offSneak.x, "untargeted x == 0");
            eq(0, offSneak.y, "untargeted y == 0");
            eq(0, offSneak.z, "untargeted z == 0");
            eq(0L, offSneak.pos64(), "untargeted pos64 == 0L");
            eq(UseOnTarget.FACE_NONE, offSneak.face, "untargeted face == -1");
            eq(UseOnTarget.HAND_OFF, offSneak.hand, "untargeted hand == HAND_OFF");
            check(offSneak.sneaking, "untargeted sneaking == true");
            eq(3, offSneak.interactFlags(), "untargeted interactFlags == 3");
            check(offSneak.level == dummyLevel, "untargeted level preserved");
            check(offSneak.player == dummyPlayer, "untargeted player preserved");
            check(offSneak.itemStack == dummyStack, "untargeted itemStack preserved");
            eq(UseOnTarget.HAND_MAIN,
                    UseOnTarget.untargeted(99, false, null, null, null).hand,
                    "untargeted clamps invalid positive hand to HAND_MAIN");
            eq(UseOnTarget.HAND_MAIN,
                    UseOnTarget.untargeted(-2, false, null, null, null).hand,
                    "untargeted clamps invalid negative hand to HAND_MAIN");
            check(UseOnTarget.untargeted(UseOnTarget.HAND_OFF, false, null, null, null) != UseOnTarget.EMPTY,
                    "untargeted offhand does not alias EMPTY");

            // 2. Register item X (61), item Y (62), and zero-hash item Z (0).
            final long hashX = 0x1111_AAAA_0000_0001L;
            final long hashY = 0x2222_BBBB_0000_0002L;
            ProxyItemFactory.registerItemDef(new ItemDef88(61, "marrow:item_x", hashX, 0, 0, 1, 0, 0,
                    ItemDef88.RARITY_COMMON, ItemDef88.ITEM_TOOL, 0, ItemDef88.ARMOR_NONE,
                    0f, 0f, 1.0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0));
            ProxyItemFactory.registerItemDef(new ItemDef88(62, "marrow:item_y", hashY, 0, 0, 1, 0, 0,
                    ItemDef88.RARITY_COMMON, ItemDef88.ITEM_TOOL, 0, ItemDef88.ARMOR_NONE,
                    0f, 0f, 1.0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0));
            ProxyItemFactory.registerItemDef(new ItemDef88(0, "marrow:item_z", 0L, 0, 0, 1, 0, 0,
                    ItemDef88.RARITY_COMMON, ItemDef88.ITEM_TOOL, 0, ItemDef88.ARMOR_NONE,
                    0f, 0f, 1.0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0));

            String uoc121Int = internalName(FakeActorUoc121.class);
            String bp121Int = internalName(FakeMappedBlockPos.class);
            String dir121Int = internalName(FakeMappedDirection.class);
            String pl121Int = internalName(FakeActorPlayer121.class);
            String lvl121Int = internalName(FakeSideLevel121Custom.class);
            String stInt = internalName(FakeItemStack.class);
            String handInt = internalName(FakeInteractionHand.class);
            final SymbolTable sym121 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/world/item/context/UseOnContext", uoc121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/BlockPos", bp121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction", dir121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/entity/Entity", pl121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/entity/LivingEntity", pl121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/entity/player/Player", pl121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/level/Level", lvl121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/item/ItemStack", stInt, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/InteractionHand", handInt, "", SymbolTable.KIND_CLASS),
                    new MvEntry("F\tnet/minecraft/world/level/Level\tisClientSide", "customClient", "Z", SymbolTable.KIND_FIELD),
                    new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedPos\t()Lnet/minecraft/core/BlockPos;",
                            "readPos", "()L" + bp121Int + ";", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedFace\t()Lnet/minecraft/core/Direction;",
                            "readFace", "()L" + dir121Int + ";", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetPlayer\t()Lnet/minecraft/world/entity/player/Player;",
                            "readPlayer", "()L" + pl121Int + ";", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetHand\t()Lnet/minecraft/world/InteractionHand;",
                            "readHand", "()L" + handInt + ";", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetLevel\t()Lnet/minecraft/world/level/Level;",
                            "readLevel", "()L" + lvl121Int + ";", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/core/BlockPos\tasLong\t()J", "packed", "()J", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/core/Direction\tget3DDataValue\t()I", "faceIdx", "()I", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/entity/Entity\tisShiftKeyDown\t()Z", "shiftDown", "()Z", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/entity/LivingEntity\tgetMainHandItem\t()Lnet/minecraft/world/item/ItemStack;",
                            "mainStack", "()L" + stInt + ";", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/entity/LivingEntity\tgetOffhandItem\t()Lnet/minecraft/world/item/ItemStack;",
                            "offStack", "()L" + stInt + ";", SymbolTable.KIND_METHOD)
            )));
            final SymbolTable id26 = SymbolTable.identity(MC_26_1_2);
            final SymbolTable sym17 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_7_10, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/entity/Entity", internalName(FakeEntity17.class), "", SymbolTable.KIND_CLASS),
                    new MvEntry("M\tnet/minecraft/entity/Entity\tisSneaking\t()Z", "crouching", "()Z", SymbolTable.KIND_METHOD)
            )));

            ProxyItemFactory.setSymbols(MC_1_21_1, sym121);
            ProxyItemFactory.setSymbols(MC_26_1_2, id26);
            ProxyItemFactory.setSymbols(MC_1_7_10, sym17);

            ItemSymbols s121 = ItemSymbols.forVersion(MC_1_21_1, null).toBuilder()
                    .armorItem121(FakeArmor121.class.getName())
                    .holder121(FakeHolder121.class.getName())
                    .armorType121(FakeArmorType121.class.getName())
                    .itemProperties(FakeItemProps.class.getName())
                    .itemStack(FakeItemStack.class.getName())
                    .blockState(FakeBlockState.class.getName())
                    .level(FakeLevel.class.getName())
                    .player(FakePlayer.class.getName())
                    .interactionHand(FakeInteractionHand.class.getName())
                    .useOnContext(FakeUseOnContext.class.getName())
                    .interactionResult(FakeInteractionResult.class.getName())
                    .interactionResultHolder121(FakeResultHolder121.class.getName())
                    .build();
            byte[] b121 = ProxyItemFactory.generate(ItemSpec.builder(MC_1_21_1)
                    .kind(ItemKind.ARMOR)
                    .className("com/marrow/generated/UntargetedUseItem_121")
                    .symbols(s121)
                    .build());
            verify(verifier, "UntargetedUseItem_121", b121);
            Class<?> cls121 = ProxyBlockFactory.defineClass(
                    ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.UntargetedUseItem_121", b121);
            Constructor<?> ctor121 = cls121.getConstructor(
                    FakeHolder121.class, FakeArmorType121.class, FakeItemProps.class, int.class);
            FakeArmor121 itemX121 = (FakeArmor121) ctor121.newInstance(
                    new FakeHolder121(), new FakeArmorType121(), new FakeItemProps(), Integer.valueOf(61));
            FakeArmor121 itemY121 = (FakeArmor121) ctor121.newInstance(
                    new FakeHolder121(), new FakeArmorType121(), new FakeItemProps(), Integer.valueOf(62));
            FakeArmor121 itemZ121 = (FakeArmor121) ctor121.newInstance(
                    new FakeHolder121(), new FakeArmorType121(), new FakeItemProps(), Integer.valueOf(0));

            ItemSymbols s26 = ItemSymbols.forVersion(MC_26_1_2, null).toBuilder()
                    .item(FakeItem.class.getName())
                    .itemProperties(FakeItemProps.class.getName())
                    .itemStack(FakeItemStack.class.getName())
                    .blockState(FakeBlockState.class.getName())
                    .level(FakeLevel.class.getName())
                    .player(FakePlayer.class.getName())
                    .interactionHand(FakeInteractionHand.class.getName())
                    .useOnContext(FakeUseOnContext.class.getName())
                    .interactionResult(FakeInteractionResult.class.getName())
                    .build();
            byte[] b26 = ProxyItemFactory.generate(ItemSpec.builder(MC_26_1_2)
                    .className("com/marrow/generated/UntargetedUseItem_26")
                    .symbols(s26)
                    .build());
            verify(verifier, "UntargetedUseItem_26", b26);
            Class<?> cls26 = ProxyBlockFactory.defineClass(
                    ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.UntargetedUseItem_26", b26);
            Constructor<?> ctor26 = cls26.getConstructor(FakeItemProps.class, int.class);
            FakeItem itemX26 = (FakeItem) ctor26.newInstance(new FakeItemProps(), Integer.valueOf(61));
            final FakeItem itemY26 = (FakeItem) ctor26.newInstance(new FakeItemProps(), Integer.valueOf(62));
            FakeItem itemZ26 = (FakeItem) ctor26.newInstance(new FakeItemProps(), Integer.valueOf(0));

            ItemSymbols s17 = ItemSymbols.forVersion(MC_1_7_10, sym17).toBuilder()
                    .item(FakeItem17.class.getName())
                    .itemStack(FakeItemStack.class.getName())
                    .block(FakeBlock17.class.getName())
                    .world17(FakeLevel.class.getName())
                    .player(FakePlayer.class.getName())
                    .build();
            byte[] b17 = ProxyItemFactory.generate(ItemSpec.builder(MC_1_7_10)
                    .className("com/marrow/generated/UntargetedUseItem_17")
                    .symbols(s17)
                    .build());
            verify(verifier, "UntargetedUseItem_17", b17);
            Class<?> cls17 = ProxyBlockFactory.defineClass(
                    ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.UntargetedUseItem_17", b17);
            Constructor<?> ctor17 = cls17.getConstructor(int.class);
            FakeItem17 itemX17 = (FakeItem17) ctor17.newInstance(Integer.valueOf(61));
            FakeItem17 itemY17 = (FakeItem17) ctor17.newInstance(Integer.valueOf(62));
            FakeItem17 itemZ17 = (FakeItem17) ctor17.newInstance(Integer.valueOf(0));

            final FakeItemStack stackX = new FakeItemStack(hashX, 1);
            final FakeItemStack stackYMain = new FakeItemStack(hashY, 4);
            final FakeItemStack stackYOff = new FakeItemStack(hashY, 2);
            final FakeItemStack stackZ = new FakeItemStack(0L, 1);
            final FakeItemStack fallbackSentinel = new FakeItemStack(0xDEADL, 9);
            final long blockPos = UseOnTarget.packPos64(-17, 64, -3);

            final RecordedItemMailbox mailbox = new RecordedItemMailbox();
            final List<String> order = new ArrayList<String>();
            final UseOnTarget[] hookTarget = new UseOnTarget[1];
            final int[] hookActor = new int[1];
            final long[] hookHash = new long[1];
            final long[] hookPos = new long[1];
            final int[] hookFace = new int[1];
            final boolean[] hookHasHit = new boolean[1];
            final ItemActionEvent[] lastEvent = new ItemActionEvent[1];
            final int[] listenerRet = new int[] { OUT_CANCEL_INTERACT };
            final boolean[] throwInListener = new boolean[1];
            final Runnable[] hookSideEffect = new Runnable[1];

            ProxyItemFactory.setUseOnTargetListener(new UseOnTargetListener() {
                @Override
                public int onUseOn(int defId, long idHash, UseOnTarget target, Object useOnContext, int versionTag) {
                    order.add("listener");
                    check(target != null, "listener receives non-null UseOnTarget");
                    check(ProxyItemFactory.currentUseOnTarget() == target,
                            "currentUseOnTarget matches listener target");
                    if (throwInListener[0]) {
                        throw new IllegalStateException("untargeted-listener-boom");
                    }
                    mailbox.record(defId, idHash, target, useOnContext, versionTag);
                    return listenerRet[0];
                }
            });
            MarrowBridge.dispatcher = new StubDispatcher() {
                @Override
                public int onHook(long hookBit) {
                    if (hookBit == HOOK_ITEM_ACTION) {
                        order.add("hook");
                        hookTarget[0] = ProxyItemFactory.currentUseOnTarget();
                        hookActor[0] = mailbox.actorId;
                        hookHash[0] = mailbox.idHash;
                        hookPos[0] = mailbox.pos64;
                        hookFace[0] = mailbox.face;
                        hookHasHit[0] = mailbox.hasHitPos;
                        if (hookSideEffect[0] != null) {
                            Runnable r = hookSideEffect[0];
                            hookSideEffect[0] = null;
                            r.run();
                        }
                    }
                    return 0;
                }
            };
            ProxyItemFactory.setItemActionHandler(new ItemActionHandler() {
                @Override
                public int onItemAction(ItemActionEvent ev) {
                    order.add("handler");
                    lastEvent[0] = ev;
                    check(ProxyItemFactory.currentUseOnTarget() == ev.target,
                            "currentUseOnTarget matches ItemActionEvent.target");
                    return 0;
                }
            });
            MarrowBridge.activeHooksMask = HOOK_ITEM_ACTION;

            // 3. 1.21.1: A uses X on block -> B uses Y in air (mainhand, offhand sneak, actor 0, null actor, client, pass-through).
            FakeSideLevel121Custom srv121 = new FakeSideLevel121Custom(false);
            FakeSideLevel121Custom cli121 = new FakeSideLevel121Custom(true);
            FakeActorPlayer121 playerA121 = new FakeActorPlayer121(101, true, stackX, stackX, fallbackSentinel);
            FakeActorPlayer121 playerB121 = new FakeActorPlayer121(202, false, stackYMain, stackYOff, fallbackSentinel);
            FakeActorPlayer121 playerBSneak121 = new FakeActorPlayer121(202, true, stackYMain, stackYOff, fallbackSentinel);
            FakeActorPlayer121 playerZero121 = new FakeActorPlayer121(0, false, stackZ, null, fallbackSentinel);
            FakeActorUoc121 ctxA121 = new FakeActorUoc121(
                    new FakeMappedBlockPos(-17, 64, -3, false), new FakeMappedDirection(3),
                    playerA121, FakeInteractionHand.OFF_HAND, srv121);

            check(itemX121.a(ctxA121) == FakeInteractionResult.SUCCESS, "1.21.1 A useOn(X) -> SUCCESS");
            eq(101, mailbox.actorId, "1.21.1 mailbox primed with A");
            eq(hashX, mailbox.idHash, "1.21.1 mailbox primed with X");
            eq(blockPos, mailbox.pos64, "1.21.1 mailbox primed with blockPos");
            eq(3, mailbox.face, "1.21.1 mailbox primed with face 3");

            order.clear();
            FakeResultHolder121 resB121 = itemY121.a(srv121, playerB121, FakeInteractionHand.MAIN_HAND);
            eq("SUCCESS", resB121.kind, "1.21.1 B use(Y) -> SUCCESS");
            check(resB121.stack == stackYMain, "1.21.1 B use(Y) result holder carries mapped main stack");
            check(order.equals(Arrays.asList("listener", "hook", "handler")),
                    "1.21.1 use order is listener -> hook -> handler");
            eq(202, hookActor[0], "1.21.1 hook sees B actor");
            eq(hashY, hookHash[0], "1.21.1 hook sees Y hash");
            check(!hookHasHit[0], "1.21.1 hook sees hasHitPos == false");
            eq(0L, hookPos[0], "1.21.1 hook sees pos64 == 0L");
            eq(UseOnTarget.FACE_NONE, hookFace[0], "1.21.1 hook sees face == -1");
            check(mailbox.useOnContext == null, "1.21.1 use passes null useOnContext");
            eq(MC_1_21_1, mailbox.versionTag, "1.21.1 use versionTag");
            eq(UseOnTarget.HAND_MAIN, mailbox.hand, "1.21.1 use main hand");
            check(!mailbox.sneaking, "1.21.1 use standing");
            eq(0, mailbox.interactFlags, "1.21.1 use interactFlags == 0");
            check(mailbox.player == playerB121, "1.21.1 use target player == B");
            check(mailbox.stack == stackYMain, "1.21.1 use target stack == stackYMain");
            check(hookTarget[0] == mailbox.target, "1.21.1 hook target matches listener target");
            eq(ProxyItemFactory.ACTION_USE, lastEvent[0].actionKind, "1.21.1 handler actionKind == ACTION_USE");
            check(lastEvent[0].target == mailbox.target, "1.21.1 handler target matches listener target");
            check(ProxyItemFactory.currentUseOnTarget() == null, "1.21.1 currentUseOnTarget cleared");

            // 1.21.1 offhand sneaking use.
            order.clear();
            listenerRet[0] = OUT_CANCEL_EVENT;
            FakeResultHolder121 resBOff121 = itemY121.a(srv121, playerBSneak121, FakeInteractionHand.OFF_HAND);
            eq("CONSUME", resBOff121.kind, "1.21.1 offhand use OUT_CANCEL_EVENT -> CONSUME");
            check(resBOff121.stack == stackYOff, "1.21.1 offhand use carries mapped off stack");
            eq(UseOnTarget.HAND_OFF, mailbox.hand, "1.21.1 offhand hand index");
            check(mailbox.sneaking, "1.21.1 offhand sneaking");
            eq(3, mailbox.interactFlags, "1.21.1 offhand sneaking flags == 3");
            check(!mailbox.hasHitPos && mailbox.face == -1 && mailbox.pos64 == 0L,
                    "1.21.1 offhand use has no block hit");

            // 1.21.1 actor 0 + zero itemHash clears A's block hit.
            listenerRet[0] = OUT_CANCEL_INTERACT;
            itemX121.a(ctxA121);
            order.clear();
            itemZ121.a(srv121, playerZero121, FakeInteractionHand.MAIN_HAND);
            check(order.equals(Arrays.asList("listener", "hook", "handler")), "1.21.1 actor 0 order");
            eq(0, mailbox.defId, "1.21.1 actor 0 defId == 0");
            eq(0L, mailbox.idHash, "1.21.1 actor 0 idHash == 0L");
            eq(0, mailbox.actorId, "1.21.1 actor 0 actorId == 0");
            check(mailbox.player == playerZero121, "1.21.1 actor 0 player reference");
            check(!hookHasHit[0] && hookPos[0] == 0L && hookFace[0] == -1, "1.21.1 actor 0 clears prior hit");

            // 1.21.1 null player + unregistered defId clears A's block hit.
            itemX121.a(ctxA121);
            order.clear();
            listenerRet[0] = 0;
            check(ProxyItemFactory.dispatchItemUse(
                    999, srv121, null, FakeInteractionHand.MAIN_HAND, MC_1_21_1, FakeResultHolder121.class) == null,
                    "1.21.1 null-player pass-through returns null");
            check(order.equals(Arrays.asList("listener", "hook", "handler")), "1.21.1 null-player order");
            eq(0L, mailbox.idHash, "1.21.1 unregistered defId idHash == 0L");
            eq(0, mailbox.actorId, "1.21.1 null-player actorId == 0");
            check(mailbox.player == null && mailbox.stack == null, "1.21.1 null-player player/stack null");
            check(!hookHasHit[0] && hookPos[0] == 0L && hookFace[0] == -1, "1.21.1 null-player clears prior hit");

            // 1.21.1 mapped empty mainStack (null) does not fall back to FakePlayer.b(), and null hand skips stack read.
            FakeActorPlayer121 emptyMain121 = new FakeActorPlayer121(303, true, null, stackYOff, fallbackSentinel);
            listenerRet[0] = OUT_CANCEL_INTERACT;
            itemY121.a(srv121, emptyMain121, FakeInteractionHand.MAIN_HAND);
            check(mailbox.stack == null, "1.21.1 mapped null mainStack does not fall back to fallbackHeld");
            check(mailbox.sneaking, "1.21.1 emptyMain sneaking preserved");
            ProxyItemFactory.dispatchItemUse(62, srv121, playerBSneak121, null, MC_1_21_1, FakeResultHolder121.class);
            eq(UseOnTarget.HAND_MAIN, mailbox.hand, "1.21.1 null hand defaults to HAND_MAIN");
            check(mailbox.stack == null, "1.21.1 null hand skips held stack lookup");
            check(mailbox.sneaking, "1.21.1 null hand still resolves sneaking");

            // 1.21.1 client use skips listener, hook, handler and preserves prior mailbox.
            itemX121.a(ctxA121);
            int callsBeforeCli121 = mailbox.calls;
            order.clear();
            eq("PASS", itemY121.a(cli121, playerB121, FakeInteractionHand.MAIN_HAND).kind, "1.21.1 client use -> PASS");
            eq(0, order.size(), "1.21.1 client use triggers no callbacks");
            eq(callsBeforeCli121, mailbox.calls, "1.21.1 client use does not touch mailbox");
            eq(blockPos, mailbox.pos64, "1.21.1 client use leaves prior mailbox intact");

            // 4. 26.1.2: A uses X on block -> B uses Y in air (mainhand, offhand sneak, actor 0, null actor, client, pass-through).
            final FakeSideLevel26 srv26 = new FakeSideLevel26(false);
            FakeSideLevel26 cli26 = new FakeSideLevel26(true);
            FakeActorPlayer26 playerA26 = new FakeActorPlayer26(101, true, stackX, stackX);
            final FakeActorPlayer26 playerB26 = new FakeActorPlayer26(202, false, stackYMain, stackYOff);
            FakeActorPlayer26 playerBSneak26 = new FakeActorPlayer26(202, true, stackYMain, stackYOff);
            FakeActorPlayer26 playerZero26 = new FakeActorPlayer26(0, false, stackZ, null);
            FakeUoc26Rich ctxA26 = new FakeUoc26Rich(
                    new FakeBlockPos26(-17, 64, -3), FakeDirection.SOUTH,
                    playerA26, FakeInteractionHand.OFF_HAND, srv26, stackX, true);

            check(itemX26.useOn(ctxA26) == FakeInteractionResult.SUCCESS, "26.1.2 A useOn(X) -> SUCCESS");
            eq(101, mailbox.actorId, "26.1.2 mailbox primed with A");
            eq(blockPos, mailbox.pos64, "26.1.2 mailbox primed with blockPos");

            order.clear();
            listenerRet[0] = 0;
            check(itemY26.use(srv26, playerB26, FakeInteractionHand.MAIN_HAND) == FakeInteractionResult.PASS,
                    "26.1.2 B use(Y) pass-through -> PASS");
            check(order.equals(Arrays.asList("listener", "hook", "handler")),
                    "26.1.2 use order is listener -> hook -> handler");
            eq(202, hookActor[0], "26.1.2 hook sees B actor");
            eq(hashY, hookHash[0], "26.1.2 hook sees Y hash");
            check(!hookHasHit[0] && hookPos[0] == 0L && hookFace[0] == -1, "26.1.2 hook sees cleared hit");
            check(mailbox.useOnContext == null, "26.1.2 use passes null useOnContext");
            eq(MC_26_1_2, mailbox.versionTag, "26.1.2 use versionTag");
            check(mailbox.stack == stackYMain, "26.1.2 use target stack == stackYMain");
            check(ProxyItemFactory.currentUseOnTarget() == null, "26.1.2 currentUseOnTarget cleared");

            // 26.1.2 offhand sneaking use.
            listenerRet[0] = OUT_CANCEL_INTERACT;
            check(itemY26.use(srv26, playerBSneak26, FakeInteractionHand.OFF_HAND) == FakeInteractionResult.SUCCESS,
                    "26.1.2 offhand use -> SUCCESS");
            eq(UseOnTarget.HAND_OFF, mailbox.hand, "26.1.2 offhand hand index");
            check(mailbox.sneaking, "26.1.2 offhand sneaking");
            eq(3, mailbox.interactFlags, "26.1.2 offhand flags == 3");
            check(mailbox.stack == stackYOff, "26.1.2 offhand stack == stackYOff");

            // 26.1.2 actor 0 and null actor.
            itemX26.useOn(ctxA26);
            itemZ26.use(srv26, playerZero26, FakeInteractionHand.MAIN_HAND);
            eq(0, mailbox.actorId, "26.1.2 actor 0 actorId == 0");
            eq(0L, mailbox.idHash, "26.1.2 actor 0 idHash == 0L");
            check(!hookHasHit[0] && hookPos[0] == 0L && hookFace[0] == -1, "26.1.2 actor 0 clears prior hit");

            itemX26.useOn(ctxA26);
            listenerRet[0] = 0;
            ProxyItemFactory.dispatchItemUse(
                    999, srv26, null, FakeInteractionHand.MAIN_HAND, MC_26_1_2, FakeInteractionResult.class);
            eq(0, mailbox.actorId, "26.1.2 null-player actorId == 0");
            eq(0L, mailbox.idHash, "26.1.2 unregistered idHash == 0L");
            check(mailbox.player == null && mailbox.stack == null, "26.1.2 null-player player/stack null");
            check(!hookHasHit[0] && hookPos[0] == 0L && hookFace[0] == -1, "26.1.2 null-player clears prior hit");

            // 26.1.2 client use skips callbacks.
            listenerRet[0] = OUT_CANCEL_INTERACT;
            itemX26.useOn(ctxA26);
            order.clear();
            check(itemY26.use(cli26, playerB26, FakeInteractionHand.MAIN_HAND) == FakeInteractionResult.PASS,
                    "26.1.2 client use -> PASS");
            eq(0, order.size(), "26.1.2 client use triggers no callbacks");
            eq(blockPos, mailbox.pos64, "26.1.2 client use leaves prior mailbox intact");

            // 5. 1.7.10: A calls onItemUse(X, blockPos) -> B calls onItemRightClick(Y) (standing, sneak, actor 0, null actor, client).
            FakeSideWorld17 srv17 = new FakeSideWorld17(false);
            FakeSideWorld17 cli17 = new FakeSideWorld17(true);
            FakeActorEntity17 playerA17 = new FakeActorEntity17(101, true);
            FakeActorEntity17 playerB17 = new FakeActorEntity17(202, false);
            FakeActorEntity17 playerBSneak17 = new FakeActorEntity17(202, true);
            FakeActorEntity17 playerZero17 = new FakeActorEntity17(0, false);

            check(itemX17.a(stackX, playerA17, srv17, -17, 64, -3, 3, 0.5f, 0.5f, 0.5f),
                    "1.7.10 A onItemUse(X) -> true");
            eq(101, mailbox.actorId, "1.7.10 mailbox primed with A");
            eq(blockPos, mailbox.pos64, "1.7.10 mailbox primed with blockPos");
            eq(3, mailbox.face, "1.7.10 mailbox primed with face 3");

            order.clear();
            check(itemY17.a(stackYMain, srv17, playerB17) == stackYMain, "1.7.10 B onItemRightClick(Y) returns stack");
            check(order.equals(Arrays.asList("listener", "hook", "handler")),
                    "1.7.10 onItemRightClick order is listener -> hook -> handler");
            eq(202, hookActor[0], "1.7.10 hook sees B actor");
            eq(hashY, hookHash[0], "1.7.10 hook sees Y hash");
            check(!hookHasHit[0] && hookPos[0] == 0L && hookFace[0] == -1, "1.7.10 hook sees cleared hit");
            check(mailbox.useOnContext == null, "1.7.10 onItemRightClick passes null useOnContext");
            eq(MC_1_7_10, mailbox.versionTag, "1.7.10 versionTag");
            eq(UseOnTarget.HAND_MAIN, mailbox.hand, "1.7.10 hand is HAND_MAIN");
            check(!mailbox.sneaking, "1.7.10 standing sneaking == false");
            check(mailbox.stack == stackYMain, "1.7.10 stack preserved");
            check(ProxyItemFactory.currentUseOnTarget() == null, "1.7.10 currentUseOnTarget cleared");

            itemY17.a(stackYMain, srv17, playerBSneak17);
            check(mailbox.sneaking, "1.7.10 sneaking resolved via SymbolTable");
            eq(1, mailbox.interactFlags, "1.7.10 sneaking interactFlags == 1");
            check(!mailbox.hasHitPos && mailbox.face == -1 && mailbox.pos64 == 0L,
                    "1.7.10 sneaking onItemRightClick has no hit");

            itemX17.a(stackX, playerA17, srv17, -17, 64, -3, 3, 0.5f, 0.5f, 0.5f);
            itemZ17.a(stackZ, srv17, playerZero17);
            eq(0, mailbox.actorId, "1.7.10 actor 0 actorId == 0");
            eq(0L, mailbox.idHash, "1.7.10 actor 0 idHash == 0L");
            check(!hookHasHit[0] && hookPos[0] == 0L && hookFace[0] == -1, "1.7.10 actor 0 clears prior hit");

            itemX17.a(stackX, playerA17, srv17, -17, 64, -3, 3, 0.5f, 0.5f, 0.5f);
            listenerRet[0] = 0;
            check(!ProxyItemFactory.dispatchItemUse17(999, stackYMain, srv17, null),
                    "1.7.10 null-player pass-through returns false");
            eq(0, mailbox.actorId, "1.7.10 null-player actorId == 0");
            eq(0L, mailbox.idHash, "1.7.10 unregistered idHash == 0L");
            check(mailbox.player == null && mailbox.stack == stackYMain, "1.7.10 null-player preserves stack arg");
            check(!hookHasHit[0] && hookPos[0] == 0L && hookFace[0] == -1, "1.7.10 null-player clears prior hit");

            listenerRet[0] = OUT_CANCEL_INTERACT;
            itemX17.a(stackX, playerA17, srv17, -17, 64, -3, 3, 0.5f, 0.5f, 0.5f);
            order.clear();
            check(itemY17.a(stackYMain, cli17, playerB17) == stackYMain, "1.7.10 client returns stack");
            eq(0, order.size(), "1.7.10 client onItemRightClick triggers no callbacks");
            eq(blockPos, mailbox.pos64, "1.7.10 client leaves prior mailbox intact");

            // 6. Nested untargeted use inside useOn restores outer ThreadLocal target.
            final boolean[] nestedChecked = new boolean[1];
            hookSideEffect[0] = new Runnable() {
                @Override
                public void run() {
                    UseOnTarget outer = ProxyItemFactory.currentUseOnTarget();
                    check(outer != null && outer.hasHitPos, "outer useOn target hasHitPos");
                    itemY26.use(srv26, playerB26, FakeInteractionHand.MAIN_HAND);
                    check(!mailbox.hasHitPos && mailbox.actorId == 202, "inner use saw untargeted target");
                    check(ProxyItemFactory.currentUseOnTarget() == outer,
                            "nested untargeted use restores outer useOn target");
                    nestedChecked[0] = true;
                }
            };
            itemX26.useOn(ctxA26);
            check(nestedChecked[0], "nested untargeted use ran");
            check(ProxyItemFactory.currentUseOnTarget() == null, "currentUseOnTarget null after nested use");

            // 7. Listener exception during untargeted use still clears ThreadLocal.
            throwInListener[0] = true;
            boolean caught = false;
            try {
                itemY26.use(srv26, playerB26, FakeInteractionHand.MAIN_HAND);
            } catch (IllegalStateException expected) {
                caught = true;
            }
            check(caught, "listener exception propagates from untargeted use");
            check(ProxyItemFactory.currentUseOnTarget() == null, "currentUseOnTarget cleared after exception");
            throwInListener[0] = false;

            // 8. Single-snapshot SymbolTable isolation during dispatchItemUse (clearing inside isClientSide).
            String lvlMethodInt = internalName(FakeSideLevel121Method.class);
            SymbolTable sym121Method = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/world/level/Level", lvlMethodInt, "", SymbolTable.KIND_CLASS),
                    new MvEntry("M\tnet/minecraft/world/level/Level\tisClientSide\t()Z",
                            "queryClientSide", "()Z", SymbolTable.KIND_METHOD),
                    new MvEntry("C\tnet/minecraft/world/entity/Entity", pl121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/entity/LivingEntity", pl121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/entity/player/Player", pl121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/item/ItemStack", stInt, "", SymbolTable.KIND_CLASS),
                    new MvEntry("M\tnet/minecraft/world/entity/Entity\tisShiftKeyDown\t()Z",
                            "shiftDown", "()Z", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/entity/LivingEntity\tgetMainHandItem\t()Lnet/minecraft/world/item/ItemStack;",
                            "mainStack", "()L" + stInt + ";", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/entity/LivingEntity\tgetOffhandItem\t()Lnet/minecraft/world/item/ItemStack;",
                            "offStack", "()L" + stInt + ";", SymbolTable.KIND_METHOD)
            )));
            ProxyItemFactory.setSymbols(MC_1_21_1, sym121Method);
            FakeSideLevel121Method clearingLvl = new FakeSideLevel121Method(false, new Runnable() {
                @Override
                public void run() {
                    ProxyItemFactory.setSymbols(MC_1_21_1, null);
                }
            });
            itemY121.a(clearingLvl, playerBSneak121, FakeInteractionHand.OFF_HAND);
            check(mailbox.sneaking, "mid-dispatch symbol clear keeps snapshot sneaking");
            check(mailbox.stack == stackYOff, "mid-dispatch symbol clear keeps snapshot offhand stack");
            check(!mailbox.hasHitPos && mailbox.face == -1, "mid-dispatch symbol clear emits untargeted target");

            // 9. Null SymbolTable still emits untargeted target and falls back to readHeldStack.
            ProxyItemFactory.setSymbols(MC_26_1_2, null);
            itemY26.use(srv26, new FakePlayer(stackYMain), FakeInteractionHand.MAIN_HAND);
            check(!mailbox.hasHitPos && mailbox.face == -1 && mailbox.pos64 == 0L,
                    "null SymbolTable 26.1.2 use emits untargeted target");
            check(mailbox.stack == stackYMain, "null SymbolTable 26.1.2 use falls back to readHeldStack");
            eq(0, mailbox.actorId, "null SymbolTable non-holder player reports actorId 0");
        } finally {
            resetAll();
        }
    }

    private static WeakReference<SymbolTable> installAndCheckEphemeralSideSymbols(FakeSideLevel121Gc level)
            throws IOException {
        String clsInt = internalName(FakeSideLevel121Gc.class);
        SymbolTable ephemeral = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/level/Level", clsInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/world/level/Level\tisClientSide", "customClient", "Z", SymbolTable.KIND_FIELD)
        )));
        ProxyItemFactory.setSymbols(MC_1_21_1, ephemeral);
        check(ProxyItemFactory.isClientSide(level, MC_1_21_1), "ephemeral SymbolTable resolves customClient=true");
        ProxyItemFactory.setSymbols(MC_1_21_1, null);
        return new WeakReference<SymbolTable>(ephemeral);
    }

    private static String internalName(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    // -----------------------------------------------------------------------
    // 13. StringRepresentable enum cache scoped per defining ClassLoader
    // -----------------------------------------------------------------------

    private static void testEnumCacheScopedByClassLoader() throws Exception {
        resetAll();
        StatePropDef modeProp = new StatePropDef(
                0, 1L, "marrow:mode", "mode", ProxyBlockFactory.PROP_ENUM, 1, 2, (short) 0, 0,
                new String[] { "idle", "run" });
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(77, 0, 0, new StatePropDef[] { modeProp }));

        IsolatedEnumLoader loaderA = new IsolatedEnumLoader();
        IsolatedEnumLoader loaderB = new IsolatedEnumLoader();
        Class<?> srA = loaderA.loadClass("net.minecraft.util.StringRepresentable");
        Class<?> srB = loaderB.loadClass("net.minecraft.util.StringRepresentable");
        check(srA != srB, "isolated loaders define distinct StringRepresentable interfaces");

        Class<?> builderClsA = loaderA.loadClass("net.minecraft.world.level.block.state.StateDefinition$Builder");
        Class<?> builderClsB = loaderB.loadClass("net.minecraft.world.level.block.state.StateDefinition$Builder");

        Object bA1 = builderClsA.getDeclaredConstructor().newInstance();
        ProxyBlockFactory.initBlockState(null, 77, bA1, MC_26_1_2);
        Class<?> enumA1 = (Class<?>) ((Object[]) builderClsA.getField("last").get(bA1))[0];

        Object bA2 = builderClsA.getDeclaredConstructor().newInstance();
        ProxyBlockFactory.initBlockState(null, 77, bA2, MC_26_1_2);
        Class<?> enumA2 = (Class<?>) ((Object[]) builderClsA.getField("last").get(bA2))[0];

        check(enumA1 != null && enumA1.isEnum(), "loaderA enum generated");
        check(enumA1 == enumA2, "same loader reuses cached StringRepresentable enum");
        check(srA.isAssignableFrom(enumA1), "loaderA enum implements loaderA StringRepresentable");
        check(enumA1.getClassLoader().getParent() == loaderA, "loaderA enum child loader parents loaderA");

        Object bB = builderClsB.getDeclaredConstructor().newInstance();
        ProxyBlockFactory.initBlockState(null, 77, bB, MC_26_1_2);
        Class<?> enumB = (Class<?>) ((Object[]) builderClsB.getField("last").get(bB))[0];

        check(enumB != null && enumB.isEnum(), "loaderB enum generated");
        check(enumB != enumA1, "distinct loaders never share generated StringRepresentable enum");
        check(srB.isAssignableFrom(enumB), "loaderB enum implements loaderB StringRepresentable");
        check(!srA.isAssignableFrom(enumB), "loaderB enum does not implement loaderA StringRepresentable");
        check(!srB.isAssignableFrom(enumA1), "loaderA enum does not implement loaderB StringRepresentable");
        check(enumB.getClassLoader().getParent() == loaderB, "loaderB enum child loader parents loaderB");
    }

    // -----------------------------------------------------------------------
    // 13b. MarrowPayloadFactory releases retired child ClassLoaders
    // -----------------------------------------------------------------------

    public static final class SharedPayloadType {}

    public interface SharedPayloadIface {
        SharedPayloadType type();
    }

    public interface SharedStreamCodec {
        Object decode(Object buf);
        void encode(Object buf, Object value);
    }

    public static final class SharedPayloadBuf {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private byte[] readable = new byte[0];
        private int pos;

        public int readableBytes() { return readable.length - pos; }
        public void readBytes(byte[] dst) {
            System.arraycopy(readable, pos, dst, 0, dst.length);
            pos += dst.length;
        }
        public void writeBytes(byte[] src) {
            out.write(src, 0, src.length);
            readable = out.toByteArray();
        }
    }

    private static volatile Object loaderKeepAlive;

    private static final class DisposablePayloadLoader extends ClassLoader {
        private final String bufBinaryName;
        private final byte[] bufBytes;

        DisposablePayloadLoader(ClassLoader parent, String bufInternalName) {
            super(parent);
            this.bufBinaryName = bufInternalName.replace('/', '.');
            this.bufBytes = buildDisposableBufClass(bufInternalName);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (bufBinaryName.equals(name)) {
                return defineClass(name, bufBytes, 0, bufBytes.length);
            }
            throw new ClassNotFoundException(name);
        }

        private static byte[] buildDisposableBufClass(String internalName) {
            ClassWriter8 cw = new ClassWriter8(internalName, "java/lang/Object", null,
                    ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
            cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "()V")
                    .aload(0).invokespecial("java/lang/Object", "<init>", "()V").vreturn().finish();
            cw.method(ClassWriter8.ACC_PUBLIC, "readableBytes", "()I")
                    .iconst(0).ireturn().finish();
            cw.method(ClassWriter8.ACC_PUBLIC, "readBytes", "([B)V")
                    .vreturn().finish();
            cw.method(ClassWriter8.ACC_PUBLIC, "writeBytes", "([B)V")
                    .vreturn().finish();
            return cw.toByteArray();
        }
    }

    private static final class EmptyChildLoader extends ClassLoader {
        EmptyChildLoader(ClassLoader parent) {
            super(parent);
        }
    }

    private static final class DisposablePayloadRefs {
        final WeakReference<ClassLoader> loaderRef;
        final WeakReference<Class<?>> bufRef;
        final WeakReference<PayloadClasses> pcRef;
        final WeakReference<ClassLoader> definingLoaderRef;
        final WeakReference<Class<?>> payloadClassRef;

        DisposablePayloadRefs(
                ClassLoader loader,
                Class<?> bufClass,
                PayloadClasses pc) {
            this.loaderRef = new WeakReference<ClassLoader>(loader);
            this.bufRef = new WeakReference<Class<?>>(bufClass);
            this.pcRef = new WeakReference<PayloadClasses>(pc);
            this.definingLoaderRef = new WeakReference<ClassLoader>(pc.definingLoader);
            this.payloadClassRef = new WeakReference<Class<?>>(pc.payloadClass);
        }

        boolean allCleared() {
            return loaderRef.get() == null
                    && bufRef.get() == null
                    && pcRef.get() == null
                    && definingLoaderRef.get() == null
                    && payloadClassRef.get() == null;
        }
    }

    private static PayloadClasses defineSharedPayload(ClassLoader loader, String bufInternalName) {
        return MarrowPayloadFactory.definePayloadClasses(
                loader,
                SharedPayloadIface.class.getName().replace('.', '/'),
                SharedPayloadType.class.getName().replace('.', '/'),
                SharedStreamCodec.class.getName().replace('.', '/'),
                bufInternalName,
                "type",
                "decode",
                "encode",
                "readableBytes",
                "readBytes",
                "writeBytes");
    }

    private static WeakReference<PayloadClasses> defineAndDropPayloadRef(
            ClassLoader loader, String bufInternalName) {
        PayloadClasses first = defineSharedPayload(loader, bufInternalName);
        PayloadClasses second = defineSharedPayload(loader, bufInternalName);
        check(first == second, "repeated definePayloadClasses while alive returns same holder");
        check(first.payloadClass == second.payloadClass, "repeated lookup keeps payloadClass identity");
        check(first.codecClass == second.codecClass, "repeated lookup keeps codecClass identity");
        check(first.definingLoader.getParent() == loader, "generated definingLoader parents caller loader");
        return new WeakReference<PayloadClasses>(first);
    }

    private static DisposablePayloadRefs exerciseAndDropDisposableLoader(String bufInternalName)
            throws Exception {
        ClassLoader parent = ProxyFactoryTest.class.getClassLoader();
        DisposablePayloadLoader loader = new DisposablePayloadLoader(parent, bufInternalName);
        Class<?> bufCls = loader.loadClass(bufInternalName.replace('/', '.'));
        check(bufCls.getClassLoader() == loader, "disposable loader defines distinct bufClass");

        WeakReference<PayloadClasses> pcRef = defineAndDropPayloadRef(loader, bufInternalName);
        pulseGc(4, 10L);
        PayloadClasses liveAfterGc = defineSharedPayload(loader, bufInternalName);
        check(pcRef.get() != null, "live disposable loader retains cached PayloadClasses across GC");
        check(liveAfterGc == pcRef.get(), "lookup after GC returns exact cached PayloadClasses");
        check(liveAfterGc.payloadClass.isInstance(
                        MarrowPayloadFactory.newPayload(new SharedPayloadType(), new byte[] { 1, 2, 3 })),
                "newPayload uses live cached payloadClass after GC");
        check(liveAfterGc.codecClass.isInstance(
                        MarrowPayloadFactory.newCodec(new SharedPayloadType())),
                "newCodec uses live cached codecClass after GC");
        eq(1, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                "one cached entry while disposable loader is live");
        eq(1, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                "one cached bucket while disposable loader is live");
        check(MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                "latest set while disposable loader is live");

        return new DisposablePayloadRefs(loader, bufCls, liveAfterGc);
    }

    private static DisposablePayloadRefs exerciseConcurrentChildLoader(
            String bufInternalName, PayloadClasses keepAlivePc) throws Exception {
        ClassLoader parent = ProxyFactoryTest.class.getClassLoader();
        DisposablePayloadLoader other = new DisposablePayloadLoader(parent, bufInternalName);
        Class<?> otherBuf = other.loadClass(bufInternalName.replace('/', '.'));
        PayloadClasses otherPc = defineSharedPayload(other, bufInternalName);
        check(otherPc != keepAlivePc, "second live disposable loader produces distinct PayloadClasses");
        check(otherPc.payloadClass != keepAlivePc.payloadClass,
                "second live disposable loader produces distinct payloadClass");
        check(otherPc.codecClass != keepAlivePc.codecClass,
                "second live disposable loader produces distinct codecClass");
        check(otherPc.definingLoader.getParent() == other, "second definingLoader parents second loader");
        eq(2, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                "two cached entries while both disposable loaders are live");
        eq(1, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                "same contract name shares one bucket");
        check(MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                "latest points to second disposable loader");
        return new DisposablePayloadRefs(other, otherBuf, otherPc);
    }

    private static DisposablePayloadRefs exerciseSecondAndThirdLoaders(String bufInternalName)
            throws Exception {
        ClassLoader parent = ProxyFactoryTest.class.getClassLoader();
        DisposablePayloadLoader second = new DisposablePayloadLoader(parent, bufInternalName);
        Class<?> secondBuf = second.loadClass(bufInternalName.replace('/', '.'));
        PayloadClasses secondPc = defineSharedPayload(second, bufInternalName);
        check(secondPc.definingLoader.getParent() == second, "replacement loader parents definingLoader");
        eq(1, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                "one entry after defining replacement disposable loader");

        DisposablePayloadRefs thirdRefs = exerciseConcurrentChildLoader(bufInternalName, secondPc);
        awaitClearedAndCount(thirdRefs, 1, true);
        check(thirdRefs.allCleared(), "retired third disposable loader and generated classes collected");
        eq(1, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                "only second disposable loader remains cached after third retires");
        eq(1, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                "bucket remains while second disposable loader is live");
        check(!MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                "latest cleared when third disposable loader retires");

        PayloadClasses secondAgain = defineSharedPayload(second, bufInternalName);
        check(secondAgain == secondPc, "second disposable loader still hits cached PayloadClasses");
        check(MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                "latest restored after hitting second disposable loader");
        return new DisposablePayloadRefs(second, secondBuf, secondPc);
    }

    private static DisposablePayloadRefs exerciseEmptyChildLoader() {
        ClassLoader parent = ProxyFactoryTest.class.getClassLoader();
        EmptyChildLoader empty = new EmptyChildLoader(parent);
        String sharedBufName = SharedPayloadBuf.class.getName().replace('.', '/');
        PayloadClasses first = defineSharedPayload(empty, sharedBufName);
        PayloadClasses second = defineSharedPayload(empty, sharedBufName);
        check(first == second, "empty child loader hits cache while PayloadClasses is retained");
        check(first.definingLoader.getParent() == empty, "empty child loader is parent of definingLoader");
        return new DisposablePayloadRefs(empty, SharedPayloadBuf.class, first);
    }

    private static void awaitUnanchoredPayloadCollected(WeakReference<?> ref, int expectedEntries) {
        for (int i = 0; i < 120; i++) {
            if (ref.get() == null
                    && MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class) == expectedEntries) {
                return;
            }
            pulseGc(1, 15L);
        }
    }

    private static void awaitLoaderCollected(WeakReference<ClassLoader> loaderRef) {
        for (int i = 0; i < 120; i++) {
            if (loaderRef.get() == null
                    && MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class) == 0
                    && !MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class)) {
                return;
            }
            pulseGc(1, 15L);
        }
    }

    private static void assertRoundTrip(
            ClassLoader expectedParent, SharedPayloadType token, byte[] sample,
            SharedStreamCodec codec, Object payload, String label) {
        check(codec.getClass().getClassLoader().getParent() == expectedParent,
                label + ": recreated codec loader parents live EmptyChildLoader");
        check(payload.getClass().getClassLoader() == codec.getClass().getClassLoader(),
                label + ": payload and codec share recreated PayloadClassLoader");
        check(((SharedPayloadIface) payload).type() == token, label + ": payload.type() identity");
        check(MarrowPayloadFactory.extractType(payload) == token, label + ": extractType identity");
        check(Arrays.equals(sample, MarrowPayloadFactory.extractData(payload)), label + ": extractData bytes");

        SharedPayloadBuf buf = new SharedPayloadBuf();
        codec.encode(buf, payload);
        eq(sample.length, buf.readableBytes(), label + ": encoded byte count");
        Object decoded = codec.decode(buf);
        eq(0, buf.readableBytes(), label + ": buffer fully drained");
        check(decoded.getClass() == payload.getClass(), label + ": decoded class matches payload class");
        check(((SharedPayloadIface) decoded).type() == token, label + ": decoded.type() identity");
        check(MarrowPayloadFactory.extractType(decoded) == token, label + ": decoded extractType identity");
        check(Arrays.equals(sample, MarrowPayloadFactory.extractData(decoded)), label + ": decoded extractData bytes");
    }

    private static WeakReference<ClassLoader> verifyRecreatedCodecFirst(
            EmptyChildLoader empty, SharedPayloadType token, byte[] sample) {
        SharedStreamCodec codec = (SharedStreamCodec) MarrowPayloadFactory.newCodec(token);
        Object payload = MarrowPayloadFactory.newPayload(token, sample);
        assertRoundTrip(empty, token, sample, codec, payload, "codec-first");
        eq(1, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                "recreated entry cached while codec is live");
        eq(1, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                "recreated bucket cached while codec is live");
        check(MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                "latest set after codec-first recreation");
        return new WeakReference<ClassLoader>(codec.getClass().getClassLoader());
    }

    private static DisposablePayloadRefs verifyRecreatedPayloadFirst(
            EmptyChildLoader empty, String sharedBufName, SharedPayloadType token, byte[] sample) {
        Object payload = MarrowPayloadFactory.newPayload(token, sample);
        SharedStreamCodec codec = (SharedStreamCodec) MarrowPayloadFactory.newCodec(token);
        assertRoundTrip(empty, token, sample, codec, payload, "payload-first");
        PayloadClasses cached = defineSharedPayload(empty, sharedBufName);
        check(cached.payloadClass == payload.getClass(),
                "definePayloadClasses hits entry recreated by newPayload");
        check(cached.codecClass == codec.getClass(),
                "definePayloadClasses codecClass matches entry recreated by newPayload");
        eq(1, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                "recreated payload-first entry count is 1");
        return new DisposablePayloadRefs(empty, SharedPayloadBuf.class, cached);
    }

    private static DisposablePayloadRefs exerciseLiveEmptyChildLoaderAndDrop() {
        ClassLoader parent = ProxyFactoryTest.class.getClassLoader();
        String sharedBufName = SharedPayloadBuf.class.getName().replace('.', '/');
        EmptyChildLoader empty = new EmptyChildLoader(parent);
        loaderKeepAlive = empty;
        try {
            WeakReference<PayloadClasses> pcRef = defineAndDropPayloadRef(empty, sharedBufName);
            awaitUnanchoredPayloadCollected(pcRef, 0);
            check(pcRef.get() == null, "unanchored PayloadClasses collected while EmptyChildLoader stays live");
            check(empty.getParent() == parent, "EmptyChildLoader remains strongly reachable");
            eq(0, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                    "byKey entry count drops to 0 after unanchored PayloadClasses GC");
            eq(0, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                    "byKey bucket count drops to 0 after unanchored PayloadClasses GC");
            check(MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "latest recipe remains registered while EmptyChildLoader stays live");

            SharedPayloadType token = new SharedPayloadType();
            byte[] sampleA = new byte[] { 0, 1, 42, -1, 127, -128 };
            WeakReference<ClassLoader> recreatedLoaderRef = verifyRecreatedCodecFirst(empty, token, sampleA);

            awaitUnanchoredPayloadCollected(recreatedLoaderRef, 0);
            check(recreatedLoaderRef.get() == null,
                    "recreated PayloadClassLoader collected once codec and payload are dropped");
            check(MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "latest recipe survives repeated unanchored GC while EmptyChildLoader stays live");

            byte[] sampleB = new byte[] { 9, 8, 7, 6 };
            return verifyRecreatedPayloadFirst(empty, sharedBufName, token, sampleB);
        } finally {
            loaderKeepAlive = null;
        }
    }

    private static WeakReference<ClassLoader> exerciseRecipeOnlyEmptyChildDrop() {
        ClassLoader parent = ProxyFactoryTest.class.getClassLoader();
        String sharedBufName = SharedPayloadBuf.class.getName().replace('.', '/');
        EmptyChildLoader empty = new EmptyChildLoader(parent);
        loaderKeepAlive = empty;
        try {
            WeakReference<PayloadClasses> pcRef = defineAndDropPayloadRef(empty, sharedBufName);
            awaitUnanchoredPayloadCollected(pcRef, 0);
            check(pcRef.get() == null, "recipe-only test: unanchored PayloadClasses collected");
            eq(0, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                    "recipe-only test: byKey entry count is 0 before loader drop");
            check(MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "recipe-only test: latest recipe retained before loader drop");
            return new WeakReference<ClassLoader>(empty);
        } finally {
            loaderKeepAlive = null;
        }
    }

    private static WeakReference<PayloadClasses> defineCachedUnanchoredAndSwitch(
            EmptyChildLoader empty, String sharedBufName, DisposablePayloadLoader other, String otherBufName) {
        PayloadClasses emptyPc = defineSharedPayload(empty, sharedBufName);
        PayloadClasses otherPc = defineSharedPayload(other, otherBufName);
        check(otherPc != emptyPc, "distinct loader takes latest before cache-hit switch back");
        PayloadClasses emptyAgain = defineSharedPayload(empty, sharedBufName);
        check(emptyAgain == emptyPc, "cache hit returns retained unanchored PayloadClasses");
        return new WeakReference<PayloadClasses>(emptyPc);
    }

    private static WeakReference<ClassLoader> exerciseCacheHitRestoreAndCrossLoaderExtract(
            String otherBufName) {
        ClassLoader parent = ProxyFactoryTest.class.getClassLoader();
        String sharedBufName = SharedPayloadBuf.class.getName().replace('.', '/');
        EmptyChildLoader empty = new EmptyChildLoader(parent);
        DisposablePayloadLoader other = new DisposablePayloadLoader(parent, otherBufName);
        SharedPayloadType token = new SharedPayloadType();
        byte[] priorBytes = new byte[] { 11, 22, 33 };
        loaderKeepAlive = empty;
        try {
            defineSharedPayload(other, otherBufName);
            Object priorPayload = MarrowPayloadFactory.newPayload(token, priorBytes);
            WeakReference<PayloadClasses> emptyPcRef =
                    defineCachedUnanchoredAndSwitch(empty, sharedBufName, other, otherBufName);

            awaitUnanchoredPayloadCollected(emptyPcRef, 1);
            check(emptyPcRef.get() == null, "unanchored PayloadClasses collected after cache-hit switch back");
            check(MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "cache hit restored unanchored recipe as latest");

            byte[] nextBytes = new byte[] { 44, 55 };
            Object recreatedPayload = MarrowPayloadFactory.newPayload(token, nextBytes);
            check(recreatedPayload.getClass().getClassLoader().getParent() == empty,
                    "recreated payload after cache-hit switch uses EmptyChildLoader");
            check(recreatedPayload.getClass() != priorPayload.getClass(),
                    "recreated payload class differs from prior loader payload class");
            check(Arrays.equals(nextBytes, MarrowPayloadFactory.extractData(recreatedPayload)),
                    "extractData reads recreated payload bytes");
            check(Arrays.equals(priorBytes, MarrowPayloadFactory.extractData(priorPayload)),
                    "extractData still reads prior loader payload bytes after recreation");
            check(MarrowPayloadFactory.extractType(priorPayload) == token,
                    "extractType still reads prior loader payload type after recreation");
            return new WeakReference<ClassLoader>(empty);
        } finally {
            loaderKeepAlive = null;
        }
    }

    private static WeakReference<ClassLoader> exerciseAnchoredSupersedesUnanchored(String bufName)
            throws Exception {
        ClassLoader parent = ProxyFactoryTest.class.getClassLoader();
        String sharedBufName = SharedPayloadBuf.class.getName().replace('.', '/');
        EmptyChildLoader staleEmpty = new EmptyChildLoader(parent);
        loaderKeepAlive = staleEmpty;
        try {
            WeakReference<PayloadClasses> pcRef = defineAndDropPayloadRef(staleEmpty, sharedBufName);
            awaitUnanchoredPayloadCollected(pcRef, 0);
            check(pcRef.get() == null, "superseded unanchored PayloadClasses collected");
            check(MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "unanchored recipe active before anchored replacement");

            DisposablePayloadRefs anchoredRefs = exerciseAndDropDisposableLoader(bufName);
            awaitClearedAndCount(anchoredRefs, 0, true);
            check(anchoredRefs.allCleared(), "superseding anchored loader collected");
            check(!MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "retiring superseding anchored loader does not resurrect stale unanchored recipe");
            assertStaticLookupThrows();
            return new WeakReference<ClassLoader>(staleEmpty);
        } finally {
            loaderKeepAlive = null;
        }
    }

    private static void assertStaticLookupThrows() {
        boolean payloadThrew = false;
        try {
            MarrowPayloadFactory.newPayload(new SharedPayloadType(), new byte[0]);
        } catch (IllegalStateException expected) {
            payloadThrew = true;
        }
        check(payloadThrew, "newPayload throws IllegalStateException when no latest registration is active");

        boolean codecThrew = false;
        try {
            MarrowPayloadFactory.newCodec(new SharedPayloadType());
        } catch (IllegalStateException expected) {
            codecThrew = true;
        }
        check(codecThrew, "newCodec throws IllegalStateException when no latest registration is active");
    }

    private static DisposablePayloadRefs exerciseCrossBucketLoader(
            String bufInternalName, int expectedEntries, int expectedBuckets) throws Exception {
        ClassLoader parent = ProxyFactoryTest.class.getClassLoader();
        DisposablePayloadLoader loader = new DisposablePayloadLoader(parent, bufInternalName);
        Class<?> bufCls = loader.loadClass(bufInternalName.replace('/', '.'));
        PayloadClasses pc = defineSharedPayload(loader, bufInternalName);
        for (int i = 0; i < 60; i++) {
            if (MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class) == expectedEntries
                    && MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class) == expectedBuckets) {
                break;
            }
            pulseGc(1, 10L);
        }
        eq(expectedEntries, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                "entry count after defining " + bufInternalName);
        eq(expectedBuckets, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                "bucket count after defining " + bufInternalName);
        return new DisposablePayloadRefs(loader, bufCls, pc);
    }

    private static void pulseGc(int rounds, long sleepMs) {
        for (int i = 0; i < rounds; i++) {
            byte[] pressure = new byte[256 * 1024];
            gcKeepAlive = pressure;
            gcKeepAlive = null;
            System.gc();
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private static void awaitClearedAndCount(
            DisposablePayloadRefs refs, int expectedEntries, boolean checkBufCleared) {
        for (int i = 0; i < 120; i++) {
            boolean refsCleared = refs.loaderRef.get() == null
                    && refs.pcRef.get() == null
                    && refs.definingLoaderRef.get() == null
                    && refs.payloadClassRef.get() == null
                    && (!checkBufCleared || refs.bufRef.get() == null);
            if (refsCleared
                    && MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class) == expectedEntries) {
                return;
            }
            pulseGc(1, 15L);
        }
    }

    private static void awaitRefsCleared(DisposablePayloadRefs refs) {
        for (int i = 0; i < 120; i++) {
            if (refs.allCleared()) {
                return;
            }
            pulseGc(1, 15L);
        }
    }

    private static void testPayloadFactoryReleasesRetiredChildClassLoader() throws Exception {
        String bufName = "com/marrow/test/DisposablePayloadBuf";
        MarrowPayloadFactory.clearForTest(SharedPayloadType.class, SharedPayloadBuf.class);
        try {
            // 1. Live disposable loader caches across GC, then releases completely when dropped.
            DisposablePayloadRefs firstRefs = exerciseAndDropDisposableLoader(bufName);
            awaitClearedAndCount(firstRefs, 0, true);
            check(firstRefs.loaderRef.get() == null, "first disposable ClassLoader collected");
            check(firstRefs.bufRef.get() == null, "first disposable bufClass collected");
            check(firstRefs.pcRef.get() == null, "first PayloadClasses collected");
            check(firstRefs.definingLoaderRef.get() == null, "first PayloadClassLoader collected");
            check(firstRefs.payloadClassRef.get() == null, "first generated payloadClass collected");
            eq(0, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                    "byKey entry count drops to 0 after retirement");
            eq(0, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                    "byKey bucket count drops to 0 after retirement");
            check(!MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "latest cleared after retirement");

            boolean retiredThrew = false;
            try {
                MarrowPayloadFactory.newPayload(new SharedPayloadType(), new byte[0]);
            } catch (IllegalStateException expected) {
                retiredThrew = true;
            }
            check(retiredThrew, "newPayload throws IllegalStateException after retired latest is cleared");

            // 2. Subsequent and concurrent disposable loaders work and yield distinct generated classes.
            DisposablePayloadRefs secondRefs = exerciseSecondAndThirdLoaders(bufName);
            awaitClearedAndCount(secondRefs, 0, true);
            check(secondRefs.allCleared(), "second disposable loader collected");
            eq(0, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                    "byKey entry count drops to 0 after second loader retires");
            eq(0, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                    "byKey bucket count drops to 0 after second loader retires");
            check(!MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "latest cleared after second loader retires");

            // 3. Cross-bucket ReferenceQueue pruning drops a retired bucket when a new contract is defined.
            DisposablePayloadRefs altARefs = exerciseCrossBucketLoader(
                    "com/marrow/test/DisposablePayloadBufA", 1, 1);
            awaitRefsCleared(altARefs);
            check(altARefs.allCleared(), "cross-bucket loader A collected");
            DisposablePayloadRefs altBRefs = exerciseCrossBucketLoader(
                    "com/marrow/test/DisposablePayloadBufB", 1, 1);
            awaitClearedAndCount(altBRefs, 0, true);
            check(altBRefs.allCleared(), "cross-bucket loader B collected");
            eq(0, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                    "cross-bucket cleanup leaves 0 buckets");

            // 4. Empty child loader delegating all classes to parent is not pinned by parent Type.
            DisposablePayloadRefs emptyRefs = exerciseEmptyChildLoader();
            awaitClearedAndCount(emptyRefs, 0, false);
            check(emptyRefs.loaderRef.get() == null, "empty disposable child ClassLoader collected");
            check(emptyRefs.pcRef.get() == null, "empty child PayloadClasses collected");
            check(emptyRefs.definingLoaderRef.get() == null, "empty child PayloadClassLoader collected");
            eq(0, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                    "empty child loader entry count drops to 0");
            eq(0, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                    "empty child loader bucket count drops to 0");
            check(!MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "empty child loader latest cleared");

            // 5. Same-loader contract stays strongly anchored across GC while parent loader lives.
            ClassLoader parent = ProxyFactoryTest.class.getClassLoader();
            String sharedBufName = SharedPayloadBuf.class.getName().replace('.', '/');
            WeakReference<PayloadClasses> parentPcRef = defineAndDropPayloadRef(parent, sharedBufName);
            pulseGc(4, 10L);
            PayloadClasses parentPc = defineSharedPayload(parent, sharedBufName);
            check(parentPcRef.get() != null, "parent-loader PayloadClasses stays cached across GC");
            check(parentPc == parentPcRef.get(), "parent-loader lookup returns same holder after GC");
            check(parentPc.payloadClass.isInstance(
                            MarrowPayloadFactory.newPayload(new SharedPayloadType(), new byte[] { 7 })),
                    "parent-loader newPayload remains usable after GC");

            // 6. Live EmptyChildLoader recreates unanchored registration after PayloadClasses GC,
            // then collects and evicts to 0 once dropped.
            MarrowPayloadFactory.clearForTest(SharedPayloadType.class, SharedPayloadBuf.class);
            DisposablePayloadRefs liveEmptyRefs = exerciseLiveEmptyChildLoaderAndDrop();
            awaitClearedAndCount(liveEmptyRefs, 0, false);
            awaitLoaderCollected(liveEmptyRefs.loaderRef);
            check(liveEmptyRefs.loaderRef.get() == null, "live EmptyChildLoader collected after drop");
            check(liveEmptyRefs.pcRef.get() == null, "recreated PayloadClasses collected after drop");
            check(liveEmptyRefs.definingLoaderRef.get() == null,
                    "recreated PayloadClassLoader collected after drop");
            check(liveEmptyRefs.payloadClassRef.get() == null,
                    "recreated generated payloadClass collected after drop");
            eq(0, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                    "entry count drops to 0 after EmptyChildLoader drop");
            eq(0, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                    "bucket count drops to 0 after EmptyChildLoader drop");
            check(!MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "latest cleared after EmptyChildLoader drop");
            assertStaticLookupThrows();

            // 7. Dropping EmptyChildLoader while only its unanchored recipe remains clears latest.
            WeakReference<ClassLoader> recipeOnlyLoaderRef = exerciseRecipeOnlyEmptyChildDrop();
            awaitLoaderCollected(recipeOnlyLoaderRef);
            check(recipeOnlyLoaderRef.get() == null, "recipe-only EmptyChildLoader collected");
            eq(0, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                    "recipe-only drop leaves 0 entries");
            eq(0, MarrowPayloadFactory.cachedBucketCountForTest(SharedPayloadType.class),
                    "recipe-only drop leaves 0 buckets");
            check(!MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "recipe-only drop clears latest");
            assertStaticLookupThrows();

            // 8. Cache hit restores unanchored recipe, and extractData handles payloads from prior loaders.
            WeakReference<ClassLoader> restoredLoaderRef =
                    exerciseCacheHitRestoreAndCrossLoaderExtract("com/marrow/test/DisposablePayloadBufC");
            awaitLoaderCollected(restoredLoaderRef);
            check(restoredLoaderRef.get() == null, "cache-hit restored EmptyChildLoader collected");
            eq(0, MarrowPayloadFactory.cachedEntryCountForTest(SharedPayloadType.class),
                    "cache-hit restore test leaves 0 entries");
            check(!MarrowPayloadFactory.hasLatestForTest(SharedPayloadType.class),
                    "cache-hit restore test clears latest");

            // 9. Anchored registration clears prior unanchored recipe when it retires.
            WeakReference<ClassLoader> supersededLoaderRef =
                    exerciseAnchoredSupersedesUnanchored("com/marrow/test/DisposablePayloadBufD");
            awaitLoaderCollected(supersededLoaderRef);
            check(supersededLoaderRef.get() == null, "superseded EmptyChildLoader collected");
        } finally {
            loaderKeepAlive = null;
            MarrowPayloadFactory.clearForTest(SharedPayloadType.class, SharedPayloadBuf.class);
        }
    }

    // -----------------------------------------------------------------------
    // 14. Client render-layer resolution, 1.21.1 / 26.1.2 application, 1.7.10 pass
    // -----------------------------------------------------------------------

    private static void testClientRenderLayers(Verifier24 verifier) throws Exception {
        resetAll();
        // Token-based classification and explicit renderLayer precedence.
        eq(ProxyBlockFactory.RENDER_CUTOUT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "fluid_tank"),
                "fluid_tank resolves to CUTOUT");
        eq(ProxyBlockFactory.RENDER_CUTOUT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "enderio:fluid_tank"),
                "enderio:fluid_tank resolves to CUTOUT");
        eq(ProxyBlockFactory.RENDER_CUTOUT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "EnderIO:Pressurized_Fluid_Tank"),
                "case-insensitive fluid_tank resolves to CUTOUT");
        eq(ProxyBlockFactory.RENDER_CUTOUT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "laserio:laser_node"),
                "laser_node resolves to CUTOUT");
        eq(ProxyBlockFactory.RENDER_CUTOUT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "enderio:dark_steel_bars"),
                "bars resolves to CUTOUT");
        eq(ProxyBlockFactory.RENDER_CUTOUT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "enderio:cold_fire"),
                "cold_fire resolves to CUTOUT");
        eq(ProxyBlockFactory.RENDER_CUTOUT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "refinedstorage:cable"),
                "cable resolves to CUTOUT");
        eq(ProxyBlockFactory.RENDER_CUTOUT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "enderio:conduit"),
                "conduit resolves to CUTOUT");

        eq(ProxyBlockFactory.RENDER_TRANSLUCENT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "dark_clear_glass"),
                "dark_clear_glass resolves to TRANSLUCENT");
        eq(ProxyBlockFactory.RENDER_TRANSLUCENT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "enderio:dark_clear_glass"),
                "enderio:dark_clear_glass resolves to TRANSLUCENT");
        eq(ProxyBlockFactory.RENDER_TRANSLUCENT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "enderio:fused_quartz"),
                "fused_quartz resolves to TRANSLUCENT");

        eq(ProxyBlockFactory.RENDER_SOLID,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "dark_steel_block"),
                "dark_steel_block resolves to SOLID");
        eq(ProxyBlockFactory.RENDER_SOLID,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, "enderio:dark_steel_block"),
                "enderio:dark_steel_block resolves to SOLID");
        eq(ProxyBlockFactory.RENDER_SOLID,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, ""),
                "empty id resolves to SOLID");
        eq(ProxyBlockFactory.RENDER_SOLID,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_SOLID, null),
                "null id resolves to SOLID");

        eq(ProxyBlockFactory.RENDER_TRANSLUCENT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_TRANSLUCENT, "enderio:fluid_tank"),
                "explicit TRANSLUCENT overrides fluid_tank token");
        eq(ProxyBlockFactory.RENDER_CUTOUT,
                ProxyBlockFactory.resolveClientRenderLayer(ProxyBlockFactory.RENDER_CUTOUT, "enderio:dark_steel_block"),
                "explicit CUTOUT overrides solid id");

        check(ProxyBlockFactory.isNonOccludingBlockId("enderio:cold_fire"), "cold_fire is non-occluding");
        eq(ProxyBlockFactory.RENDER_SOLID, ProxyBlockFactory.resolveClientRenderLayer(999),
                "unregistered defId resolves to SOLID");

        int opaque = ProxyBlockFactory.BLK_OPAQUE | ProxyBlockFactory.BLK_REQUIRES_TOOL;
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                101, 0, opaque, null, "enderio:fluid_tank", ProxyBlockFactory.RENDER_SOLID));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                102, 0, opaque, null, "enderio:dark_clear_glass", ProxyBlockFactory.RENDER_SOLID));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                103, 0, opaque, null, "enderio:dark_steel_block", ProxyBlockFactory.RENDER_SOLID));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                104, 0, opaque, null, "enderio:cold_fire", ProxyBlockFactory.RENDER_SOLID));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                105, 0, opaque, null, "mymod:tinted_stone", ProxyBlockFactory.RENDER_TRANSLUCENT));

        eq(ProxyBlockFactory.RENDER_CUTOUT, ProxyBlockFactory.resolveClientRenderLayer(101), "def 101 CUTOUT");
        eq(ProxyBlockFactory.RENDER_TRANSLUCENT, ProxyBlockFactory.resolveClientRenderLayer(102), "def 102 TRANSLUCENT");
        eq(ProxyBlockFactory.RENDER_SOLID, ProxyBlockFactory.resolveClientRenderLayer(103), "def 103 SOLID");
        check(ProxyBlockFactory.requiresNoOcclusion(104), "cold_fire requires noOcclusion");
        eq(ProxyBlockFactory.RENDER_TRANSLUCENT, ProxyBlockFactory.resolveClientRenderLayer(105), "def 105 TRANSLUCENT");

        ClassLoader cl = ProxyFactoryTest.class.getClassLoader();
        FakeRenderBlock tankBlk = new FakeRenderBlock("fluid_tank");
        FakeRenderBlock glassBlk = new FakeRenderBlock("dark_clear_glass");
        FakeRenderBlock steelBlk = new FakeRenderBlock("dark_steel_block");

        // 1.21.1 via SymbolTable-mapped setRenderLayer(Block, RenderType) with obfuscated member names.
        FakeIbrtSet121.reset();
        String blkInt = FakeRenderBlock.class.getName().replace('.', '/');
        String rtInt = FakeRenderType121.class.getName().replace('.', '/');
        String ibrtSetInt = FakeIbrtSet121.class.getName().replace('.', '/');
        SymbolTable symsSet121 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/level/block/Block", blkInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/client/renderer/RenderType", rtInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/client/renderer/ItemBlockRenderTypes", ibrtSetInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/client/renderer/RenderType\tcutout\t()Lnet/minecraft/client/renderer/RenderType;",
                        "mkCut", "()L" + rtInt + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/client/renderer/RenderType\ttranslucent\t()Lnet/minecraft/client/renderer/RenderType;",
                        "mkTrans", "()L" + rtInt + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/client/renderer/ItemBlockRenderTypes\tsetRenderLayer\t(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/client/renderer/RenderType;)V",
                        "putLayer", "(L" + blkInt + ";L" + rtInt + ";)V", SymbolTable.KIND_METHOD)
        )));
        HostDiagRing diag = new HostDiagRing();
        check(ProxyBlockFactory.applyClientRenderLayer(tankBlk, 101, MC_1_21_1, symsSet121, cl, diag),
                "1.21.1 setRenderLayer applied for fluid_tank");
        check(ProxyBlockFactory.applyClientRenderLayer(glassBlk, 102, MC_1_21_1, symsSet121, null, diag),
                "1.21.1 setRenderLayer applied for dark_clear_glass with null loader");
        check(!ProxyBlockFactory.applyClientRenderLayer(steelBlk, 103, MC_1_21_1, symsSet121, cl, diag),
                "1.21.1 setRenderLayer skipped for solid dark_steel_block");
        check(FakeIbrtSet121.layers.get(tankBlk) == FakeRenderType121.CUTOUT,
                "1.21.1 fluid_tank mapped to RenderType.cutout()");
        check(FakeIbrtSet121.layers.get(glassBlk) == FakeRenderType121.TRANSLUCENT,
                "1.21.1 dark_clear_glass mapped to RenderType.translucent()");
        check(!FakeIbrtSet121.layers.containsKey(steelBlk), "1.21.1 solid block absent from setRenderLayer map");
        eq(2, FakeIbrtSet121.layers.size(), "1.21.1 setRenderLayer recorded 2 blocks");
        eq(0, diag.size(), "1.21.1 setRenderLayer happy path logs zero diagnostics");

        // Type mismatch against setRenderLayer fails safely and logs WARN.
        check(!ProxyBlockFactory.applyClientRenderLayer(new Object(), 101, MC_1_21_1, symsSet121, cl, diag),
                "1.21.1 setRenderLayer rejects incompatible block type");
        check(diag.size() == 1 && diag.snapshot().get(0).severity() == HostDiagRing.Severity.WARN,
                "1.21.1 setRenderLayer type mismatch records WARN");

        // 1.21.1 via private static final TYPE_BY_BLOCK Map (matches vanilla 1.21.1 without setRenderLayer).
        FakeIbrtMap121.reset();
        String ibrtMapInt = FakeIbrtMap121.class.getName().replace('.', '/');
        SymbolTable symsMap121 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/client/renderer/RenderType", rtInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/client/renderer/ItemBlockRenderTypes", ibrtMapInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/client/renderer/ItemBlockRenderTypes\tTYPE_BY_BLOCK",
                        "mapField", "Ljava/util/Map;", SymbolTable.KIND_FIELD),
                new MvEntry("M\tnet/minecraft/client/renderer/RenderType\tcutout\t()Lnet/minecraft/client/renderer/RenderType;",
                        "mkCut", "()L" + rtInt + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/client/renderer/RenderType\ttranslucent\t()Lnet/minecraft/client/renderer/RenderType;",
                        "mkTrans", "()L" + rtInt + ";", SymbolTable.KIND_METHOD)
        )));
        Map<Integer, Object> batch = new LinkedHashMap<Integer, Object>();
        batch.put(Integer.valueOf(101), tankBlk);
        batch.put(Integer.valueOf(102), glassBlk);
        batch.put(Integer.valueOf(103), steelBlk);
        HostDiagRing mapDiag = new HostDiagRing();
        eq(2, ProxyBlockFactory.applyAllClientRenderLayers(batch, MC_1_21_1, symsMap121, cl, mapDiag),
                "1.21.1 applyAllClientRenderLayers via TYPE_BY_BLOCK applies 2 blocks");
        check(FakeIbrtMap121.get(tankBlk) == FakeRenderType121.CUTOUT,
                "1.21.1 TYPE_BY_BLOCK tank == CUTOUT");
        check(FakeIbrtMap121.get(glassBlk) == FakeRenderType121.TRANSLUCENT,
                "1.21.1 TYPE_BY_BLOCK glass == TRANSLUCENT");
        eq(2, FakeIbrtMap121.size(), "1.21.1 TYPE_BY_BLOCK size == 2");
        eq(0, mapDiag.size(), "1.21.1 TYPE_BY_BLOCK happy path logs zero diagnostics");

        // Unmodifiable TYPE_BY_BLOCK map fails safely with WARN.
        String ibrtRoInt = FakeIbrtReadOnly121.class.getName().replace('.', '/');
        SymbolTable symsRo121 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/client/renderer/RenderType", rtInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/client/renderer/ItemBlockRenderTypes", ibrtRoInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/client/renderer/ItemBlockRenderTypes\tTYPE_BY_BLOCK",
                        "mapField", "Ljava/util/Map;", SymbolTable.KIND_FIELD),
                new MvEntry("M\tnet/minecraft/client/renderer/RenderType\tcutout\t()Lnet/minecraft/client/renderer/RenderType;",
                        "mkCut", "()L" + rtInt + ";", SymbolTable.KIND_METHOD)
        )));
        HostDiagRing roDiag = new HostDiagRing();
        check(!ProxyBlockFactory.applyClientRenderLayer(tankBlk, 101, MC_1_21_1, symsRo121, cl, roDiag),
                "1.21.1 unmodifiable TYPE_BY_BLOCK returns false");
        check(roDiag.size() == 1 && roDiag.snapshot().get(0).severity() == HostDiagRing.Severity.WARN,
                "1.21.1 unmodifiable TYPE_BY_BLOCK records WARN");

        // 26.1.2 via ChunkSectionLayer enum constants (CUTOUT / TRANSLUCENT) with synthetic registry.
        FakeIbrt26.reset();
        String cslInt = FakeChunkSectionLayer26.class.getName().replace('.', '/');
        String ibrt26Int = FakeIbrt26.class.getName().replace('.', '/');
        SymbolTable syms26 = SymbolTable.parse(SyntheticMvmap.encode(MC_26_1_2, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/level/block/Block", blkInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/client/renderer/chunk/ChunkSectionLayer", cslInt, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/client/renderer/ItemBlockRenderTypes", ibrt26Int, "", SymbolTable.KIND_CLASS)
        )));
        HostDiagRing diag26 = new HostDiagRing();
        eq(2, ProxyBlockFactory.applyAllClientRenderLayers(batch, MC_26_1_2, syms26, cl, diag26),
                "26.1.2 applyAllClientRenderLayers applies 2 blocks");
        check(FakeIbrt26.layers.get(tankBlk) == FakeChunkSectionLayer26.CUTOUT,
                "26.1.2 fluid_tank mapped to ChunkSectionLayer.CUTOUT");
        check(FakeIbrt26.layers.get(glassBlk) == FakeChunkSectionLayer26.TRANSLUCENT,
                "26.1.2 dark_clear_glass mapped to ChunkSectionLayer.TRANSLUCENT");
        eq(0, diag26.size(), "26.1.2 synthetic happy path logs zero diagnostics");

        // 26.1.2 identity SymbolTable without ItemBlockRenderTypes class (matches vanilla 26.1.2) fails safely.
        HostDiagRing absent26Diag = new HostDiagRing();
        eq(0, ProxyBlockFactory.applyAllClientRenderLayers(batch, MC_26_1_2, SymbolTable.identity(MC_26_1_2), cl, absent26Diag),
                "26.1.2 absent ItemBlockRenderTypes returns 0 without throwing");
        check(absent26Diag.size() == 1 && absent26Diag.snapshot().get(0).severity() == HostDiagRing.Severity.INFO,
                "26.1.2 absent ItemBlockRenderTypes records single INFO diagnostic");

        // Null inputs, empty maps, unmapped 1.21.1 table, and 1.7.10 no-op.
        check(!ProxyBlockFactory.applyClientRenderLayer(null, 101, MC_1_21_1, symsSet121, cl, null),
                "null block returns false");
        check(!ProxyBlockFactory.applyClientRenderLayer(tankBlk, 101, MC_1_21_1, null, cl, null),
                "null SymbolTable returns false");
        eq(0, ProxyBlockFactory.applyAllClientRenderLayers(null, MC_1_21_1, symsSet121, cl, null),
                "null map returns 0");
        eq(0, ProxyBlockFactory.applyAllClientRenderLayers(Collections.<Integer, Object>emptyMap(), MC_1_21_1, symsSet121, cl, null),
                "empty map returns 0");
        HostDiagRing unmappedDiag = new HostDiagRing();
        SymbolTable empty121 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Collections.<MvEntry>emptyList()));
        check(!ProxyBlockFactory.applyClientRenderLayer(tankBlk, 101, MC_1_21_1, empty121, cl, unmappedDiag),
                "unmapped 1.21.1 SymbolTable returns false");
        check(unmappedDiag.size() == 1 && unmappedDiag.snapshot().get(0).severity() == HostDiagRing.Severity.INFO,
                "unmapped 1.21.1 SymbolTable records INFO");
        HostDiagRing diag17 = new HostDiagRing();
        check(!ProxyBlockFactory.applyClientRenderLayer(glassBlk, 102, MC_1_7_10, empty121, cl, diag17),
                "1.7.10 applyClientRenderLayer returns false cleanly");
        eq(0, diag17.size(), "1.7.10 applyClientRenderLayer logs zero diagnostics");

        // 1.7.10 resolveRenderPass17 + generated getRenderBlockPass() returning 1 for translucent blocks.
        eq(1, ProxyBlockFactory.resolveRenderPass17(102, 0), "1.7.10 dark_clear_glass pass == 1");
        eq(1, ProxyBlockFactory.resolveRenderPass17(105, 0), "1.7.10 explicit translucent pass == 1");
        eq(0, ProxyBlockFactory.resolveRenderPass17(101, 0), "1.7.10 fluid_tank cutout stays pass 0");

        // Explicit RENDER_TRANSLUCENT / RENDER_CUTOUT batch covering Ender IO blocks on 1.21.1 and 26.1.2.
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                110, 0, 0, null, "enderio:void_chassis", ProxyBlockFactory.RENDER_TRANSLUCENT));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                111, 0, 0, null, "enderio:ensouled_chassis", ProxyBlockFactory.RENDER_TRANSLUCENT));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                112, ProxyBlockFactory.STATE_FACING, 0, null, "enderio:enderface", ProxyBlockFactory.RENDER_TRANSLUCENT));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                113, ProxyBlockFactory.STATE_FACING, 0, null, "enderio:fluid_tank", ProxyBlockFactory.RENDER_TRANSLUCENT));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                114, ProxyBlockFactory.STATE_AXIS, 0, null, "enderio:soul_chain", ProxyBlockFactory.RENDER_CUTOUT));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                115, ProxyBlockFactory.STATE_FACING, 0, null, "enderio:enchanter", ProxyBlockFactory.RENDER_CUTOUT));
        FakeRenderBlock bVoid = new FakeRenderBlock("void_chassis");
        FakeRenderBlock bEnsouled = new FakeRenderBlock("ensouled_chassis");
        FakeRenderBlock bEnderface = new FakeRenderBlock("enderface");
        FakeRenderBlock bFluidTank = new FakeRenderBlock("fluid_tank_explicit");
        FakeRenderBlock bSoulChain = new FakeRenderBlock("soul_chain");
        FakeRenderBlock bEnchanter = new FakeRenderBlock("enchanter");
        Map<Integer, Object> eioBatch = new LinkedHashMap<Integer, Object>();
        eioBatch.put(Integer.valueOf(110), bVoid);
        eioBatch.put(Integer.valueOf(111), bEnsouled);
        eioBatch.put(Integer.valueOf(112), bEnderface);
        eioBatch.put(Integer.valueOf(113), bFluidTank);
        eioBatch.put(Integer.valueOf(114), bSoulChain);
        eioBatch.put(Integer.valueOf(115), bEnchanter);
        FakeIbrtMap121.reset();
        eq(6, ProxyBlockFactory.applyAllClientRenderLayers(eioBatch, MC_1_21_1, symsMap121, cl, new HostDiagRing()),
                "1.21.1 applyAllClientRenderLayers applies all 6 explicit Ender IO blocks");
        check(FakeIbrtMap121.get(bVoid) == FakeRenderType121.TRANSLUCENT, "1.21.1 void_chassis -> TRANSLUCENT");
        check(FakeIbrtMap121.get(bEnsouled) == FakeRenderType121.TRANSLUCENT, "1.21.1 ensouled_chassis -> TRANSLUCENT");
        check(FakeIbrtMap121.get(bEnderface) == FakeRenderType121.TRANSLUCENT, "1.21.1 enderface -> TRANSLUCENT");
        check(FakeIbrtMap121.get(bFluidTank) == FakeRenderType121.TRANSLUCENT, "1.21.1 explicit fluid_tank -> TRANSLUCENT");
        check(FakeIbrtMap121.get(bSoulChain) == FakeRenderType121.CUTOUT, "1.21.1 soul_chain -> CUTOUT");
        check(FakeIbrtMap121.get(bEnchanter) == FakeRenderType121.CUTOUT, "1.21.1 enchanter -> CUTOUT");
        FakeIbrt26.reset();
        eq(6, ProxyBlockFactory.applyAllClientRenderLayers(eioBatch, MC_26_1_2, syms26, cl, new HostDiagRing()),
                "26.1.2 applyAllClientRenderLayers applies all 6 explicit Ender IO blocks");
        check(FakeIbrt26.layers.get(bVoid) == FakeChunkSectionLayer26.TRANSLUCENT, "26.1.2 void_chassis -> TRANSLUCENT");
        check(FakeIbrt26.layers.get(bEnsouled) == FakeChunkSectionLayer26.TRANSLUCENT, "26.1.2 ensouled_chassis -> TRANSLUCENT");
        check(FakeIbrt26.layers.get(bEnderface) == FakeChunkSectionLayer26.TRANSLUCENT, "26.1.2 enderface -> TRANSLUCENT");
        check(FakeIbrt26.layers.get(bFluidTank) == FakeChunkSectionLayer26.TRANSLUCENT, "26.1.2 explicit fluid_tank -> TRANSLUCENT");
        check(FakeIbrt26.layers.get(bSoulChain) == FakeChunkSectionLayer26.CUTOUT, "26.1.2 soul_chain -> CUTOUT");
        check(FakeIbrt26.layers.get(bEnchanter) == FakeChunkSectionLayer26.CUTOUT, "26.1.2 enchanter -> CUTOUT");
        eq(0, ProxyBlockFactory.resolveRenderPass17(103, 0), "1.7.10 dark_steel_block stays pass 0");
        eq(1, ProxyBlockFactory.resolveRenderPass17(999, 1), "1.7.10 explicit requested pass 1 preserved");

        BlockSymbols syms17 = BlockSymbols.forVersion(MC_1_7_10, null).toBuilder()
                .block(FakeBlock17.class.getName())
                .material17(FakeMaterial17.class.getName())
                .world17(FakeLevel.class.getName())
                .blockAccess17(FakeBlockGetter.class.getName())
                .aabb17(FakeAabb17.class.getName())
                .tileEntity17(FakeTile17.class.getName())
                .tileEntityProvider17(FakeTileProvider17.class.getName())
                .sidedInventory17(FakeSidedInv17.class.getName())
                .player(FakePlayer.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .build();
        byte[] b17 = ProxyBlockFactory.generate(BlockSpec.builder(MC_1_7_10)
                .className("com/marrow/generated/RenderPassBlock_17")
                .symbols(syms17)
                .build());
        verify(verifier, "RenderPassBlock_17", b17);
        Class<?> c17 = ProxyBlockFactory.defineClass(cl, "com.marrow.generated.RenderPassBlock_17", b17);

        FakeBlock17 glass17 = (FakeBlock17) c17.getConstructor(FakeMaterial17.class, int.class)
                .newInstance(new FakeMaterial17(), Integer.valueOf(102));
        eq(1, glass17.w(), "1.7.10 generated glass getRenderBlockPass() == 1");
        eq(1, glass17.cachedRenderPass, "1.7.10 generated glass cachedRenderPass == 1 during super.<init>");
        check(!glass17.c(), "1.7.10 generated glass isOpaqueCube() == false");

        FakeBlock17 tank17 = (FakeBlock17) c17.getConstructor(FakeMaterial17.class, int.class)
                .newInstance(new FakeMaterial17(), Integer.valueOf(101));
        eq(0, tank17.w(), "1.7.10 generated fluid_tank getRenderBlockPass() == 0");
        check(!tank17.c(), "1.7.10 generated fluid_tank isOpaqueCube() == false");

        FakeBlock17 tinted17 = (FakeBlock17) c17.getConstructor(FakeMaterial17.class, int.class, boolean.class, int.class)
                .newInstance(new FakeMaterial17(), Integer.valueOf(105), Boolean.TRUE, Integer.valueOf(0));
        eq(1, tinted17.w(), "1.7.10 generated explicit translucent getRenderBlockPass() == 1");
        check(!tinted17.c(), "1.7.10 generated explicit translucent isOpaqueCube() == false");

        FakeBlock17 steel17 = (FakeBlock17) c17.getConstructor(FakeMaterial17.class, int.class)
                .newInstance(new FakeMaterial17(), Integer.valueOf(103));
        eq(0, steel17.w(), "1.7.10 generated dark_steel_block getRenderBlockPass() == 0");
        check(steel17.c(), "1.7.10 generated dark_steel_block isOpaqueCube() == true");
    }

    public static final class FakeRenderBlock {
        public final String id;
        public FakeRenderBlock(String id) { this.id = id; }
    }

    public static final class FakeRenderType121 {
        public static final FakeRenderType121 CUTOUT = new FakeRenderType121("cutout");
        public static final FakeRenderType121 TRANSLUCENT = new FakeRenderType121("translucent");
        public final String name;
        private FakeRenderType121(String name) { this.name = name; }
        public static FakeRenderType121 mkCut() { return CUTOUT; }
        public static FakeRenderType121 mkTrans() { return TRANSLUCENT; }
    }

    public static final class FakeIbrtSet121 {
        static final Map<Object, Object> layers = new HashMap<Object, Object>();
        static void reset() { layers.clear(); }
        public static void putLayer(FakeRenderBlock block, FakeRenderType121 type) { layers.put(block, type); }
    }

    public static final class FakeIbrtMap121 {
        private static final Map<Object, Object> mapField = new HashMap<Object, Object>();
        static void reset() { mapField.clear(); }
        static Object get(Object key) { return mapField.get(key); }
        static int size() { return mapField.size(); }
    }

    public static final class FakeIbrtReadOnly121 {
        @SuppressWarnings("unused")
        private static final Map<Object, Object> mapField = Collections.emptyMap();
    }

    public enum FakeChunkSectionLayer26 {
        SOLID, CUTOUT, TRANSLUCENT
    }

    public static final class FakeIbrt26 {
        static final Map<Object, Object> layers = new HashMap<Object, Object>();
        static void reset() { layers.clear(); }
        public static void setRenderLayer(FakeRenderBlock block, FakeChunkSectionLayer26 layer) {
            layers.put(block, layer);
        }
    }

    private static final class IsolatedEnumLoader extends ClassLoader {
        private final Map<String, byte[]> defs = new HashMap<String, byte[]>();

        IsolatedEnumLoader() throws IOException {
            super(null);
            defs.put("net.minecraft.util.StringRepresentable", buildStringRepInterface());
            defs.put("net.minecraft.world.level.block.state.properties.BlockStateProperties",
                    buildEmptyClass("net/minecraft/world/level/block/state/properties/BlockStateProperties"));
            defs.put("net.minecraft.world.level.block.state.properties.EnumProperty",
                    buildEnumPropertyStub());
            defs.put("net.minecraft.world.level.block.state.StateDefinition$Builder",
                    buildStateBuilderStub());
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] raw = defs.get(name);
            if (raw != null) {
                return defineClass(name, raw, 0, raw.length);
            }
            throw new ClassNotFoundException(name);
        }

        private static byte[] buildStringRepInterface() throws IOException {
            ClassWriter8 cw = new ClassWriter8("net/minecraft/util/StringRepresentable",
                    "java/lang/Object", null, 0x0601); // ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT
            ByteArrayOutputStream rec = new ByteArrayOutputStream(8);
            DataOutputStream d = new DataOutputStream(rec);
            d.writeShort(0x0401); // ACC_PUBLIC | ACC_ABSTRACT
            d.writeShort(cw.cpUtf8("getSerializedName"));
            d.writeShort(cw.cpUtf8("()Ljava/lang/String;"));
            d.writeShort(0);
            cw.finishMethod(rec.toByteArray());
            return cw.toByteArray();
        }

        private static byte[] buildEmptyClass(String internal) {
            ClassWriter8 cw = new ClassWriter8(internal, "java/lang/Object", null,
                    ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
            cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "()V")
                    .aload(0).invokespecial("java/lang/Object", "<init>", "()V").vreturn().finish();
            return cw.toByteArray();
        }

        private static byte[] buildEnumPropertyStub() {
            String self = "net/minecraft/world/level/block/state/properties/EnumProperty";
            ClassWriter8 cw = new ClassWriter8(self, "java/lang/Object", null,
                    ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
            cw.method(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_STATIC, "create",
                    "(Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Object;")
                    .aload(1).areturn().finish();
            return cw.toByteArray();
        }

        private static byte[] buildStateBuilderStub() {
            String self = "net/minecraft/world/level/block/state/StateDefinition$Builder";
            ClassWriter8 cw = new ClassWriter8(self, "java/lang/Object", null,
                    ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
            cw.addField(ClassWriter8.ACC_PUBLIC, "last", "[Ljava/lang/Object;");
            cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "()V")
                    .aload(0).invokespecial("java/lang/Object", "<init>", "()V").vreturn().finish();
            cw.method(ClassWriter8.ACC_PUBLIC, "add", "([Ljava/lang/Object;)V")
                    .aload(0).aload(1).putfield(self, "last", "[Ljava/lang/Object;").vreturn().finish();
            return cw.toByteArray();
        }
    }

    private static void testDefaultBlockStateRegistration(Verifier24 verifier) throws Exception {
        resetAll();

        // Pure serialized default resolution across all StatePropSpec kinds and bounds.
        eq("y", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(-1, 0L, "axis", "axis", ProxyBlockFactory.PROP_AXIS, 2, 3, (short) 0, 1, null)),
                "STATE_AXIS defaultVal=1 resolves to y");
        eq("x", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(-1, 0L, "axis", "axis", ProxyBlockFactory.PROP_AXIS, 2, 3, (short) 0, 0, null)),
                "PROP_AXIS defaultVal=0 resolves to x");
        eq("z", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(-1, 0L, "axis", "axis", ProxyBlockFactory.PROP_AXIS, 2, 3, (short) 0, 2, null)),
                "PROP_AXIS defaultVal=2 resolves to z");
        check(ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(-1, 0L, "axis", "axis", ProxyBlockFactory.PROP_AXIS, 2, 3, (short) 0, 3, null)) == null,
                "PROP_AXIS out-of-range defaultVal returns null");
        eq("north", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(-1, 0L, "facing", "facing", ProxyBlockFactory.PROP_DIR, 2, 4, (short) 0, 0, null)),
                "4-way facing defaultVal=0 resolves to north");
        eq("north", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(-1, 0L, "facing", "facing", ProxyBlockFactory.PROP_DIR, 3, 6, (short) 0, 2, null)),
                "6-way facing defaultVal=2 resolves to north");
        eq("north", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(0, 1L, "refinedstorage:direction", "direction", ProxyBlockFactory.PROP_DIR, 3, 6,
                        (short) 0, 0, new String[] { "north", "south", "east", "west", "up", "down" })),
                "PROP_DIR with explicit CSV honors enumValues[defaultVal]");
        eq("false", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(-1, 0L, "lit", "lit", ProxyBlockFactory.PROP_BOOL, 1, 2, (short) 0, 0, null)),
                "PROP_BOOL defaultVal=0 resolves to false");
        eq("true", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(-1, 0L, "enabled", "enabled", ProxyBlockFactory.PROP_BOOL, 1, 2, (short) 0, 1, null)),
                "PROP_BOOL defaultVal=1 resolves to true");
        eq("false", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(0, 1L, "test:flag", "flag", ProxyBlockFactory.PROP_BOOL, 1, 2,
                        (short) 0, 1, new String[] { "true", "false" })),
                "PROP_BOOL honors explicit CSV ordering");
        eq("3", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(0, 1L, "test:heat", "heat", ProxyBlockFactory.PROP_INT, 3, 5, (short) 1, 2, null)),
                "PROP_INT applies minVal + defaultVal");
        check(ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(0, 1L, "test:heat", "heat", ProxyBlockFactory.PROP_INT, 3, 5, (short) 1, 5, null)) == null,
                "PROP_INT out-of-range defaultVal returns null");
        eq("default", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(0, 1L, "enderio:io_mode", "io_mode", ProxyBlockFactory.PROP_ENUM, 3, 6,
                        (short) 0, 5, new String[] { "none", "pull", "push", "pull_push", "disabled", "default" })),
                "enderio:io_mode defaultVal=5 resolves to default");
        eq("inactive", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(0, 1L, "refinedstorage:state", "state", ProxyBlockFactory.PROP_ENUM, 2, 3,
                        (short) 0, 2, new String[] { "active", "error", "inactive" })),
                "refinedstorage:state defaultVal=2 resolves to inactive");
        eq("bottom", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(0, 1L, "test:half", "half", ProxyBlockFactory.PROP_ENUM, 1, 2,
                        (short) 0, 1, new String[] { "top", "bottom" })),
                "PROP_ENUM half defaultVal=1 resolves to bottom");
        eq("lower", ProxyBlockFactory.resolveDefaultSerializedName(
                new StatePropDef(0, 1L, "enderio_door:half", "half", ProxyBlockFactory.PROP_ENUM, 1, 2,
                        (short) 0, 0, new String[] { "lower", "upper" })),
                "enderio_door:half defaultVal=0 resolves to lower");

        // Shared synthetic Property resolver mirroring vanilla StateDefinition.any() ordering
        // (BooleanProperty starts at TRUE, Axis starts at X, 6-way Direction starts at DOWN).
        final Map<String, DefProp> propPool = new HashMap<String, DefProp>();
        propPool.put("axis", new DefProp("axis", new String[] { "x", "y", "z" },
                new Comparable<?>[] { DefAxis.X, DefAxis.Y, DefAxis.Z }));
        propPool.put("facing4", new DefProp("facing", new String[] { "north", "south", "west", "east" },
                new Comparable<?>[] { FakeDirection.NORTH, FakeDirection.SOUTH, FakeDirection.WEST, FakeDirection.EAST }));
        propPool.put("facing6", new DefProp("facing", new String[] { "down", "up", "north", "south", "west", "east" },
                new Comparable<?>[] { FakeDirection.DOWN, FakeDirection.UP, FakeDirection.NORTH,
                        FakeDirection.SOUTH, FakeDirection.WEST, FakeDirection.EAST }));
        propPool.put("direction", new DefProp("direction", new String[] { "down", "up", "north", "south", "west", "east" },
                new Comparable<?>[] { FakeDirection.DOWN, FakeDirection.UP, FakeDirection.NORTH,
                        FakeDirection.SOUTH, FakeDirection.WEST, FakeDirection.EAST }));
        propPool.put("lit", DefProp.boolProp("lit"));
        propPool.put("powered", DefProp.boolProp("powered"));
        propPool.put("waterlogged", DefProp.boolProp("waterlogged"));
        propPool.put("open", DefProp.boolProp("open"));
        propPool.put("active", DefProp.boolProp("active"));
        propPool.put("enabled", DefProp.boolProp("enabled"));
        propPool.put("north", DefProp.boolProp("north"));
        propPool.put("tier", DefProp.intProp("tier", 0, 3));
        propPool.put("heat", DefProp.intProp("heat", 1, 5));
        propPool.put("io_mode", DefProp.strProp("io_mode",
                new String[] { "none", "pull", "push", "pull_push", "disabled", "default" }));
        propPool.put("state", DefProp.strProp("state", new String[] { "active", "error", "inactive" }));
        propPool.put("half_tb", DefProp.strProp("half", new String[] { "top", "bottom" }));
        propPool.put("half_lu", DefProp.strProp("half", new String[] { "lower", "upper" }));

        ProxyBlockFactory.setPropertyResolver(new PropertyResolver() {
            @Override
            public Object resolve(StatePropDef def, int versionTag) {
                if ("facing".equals(def.propertyName)) {
                    return def.valueCount <= 4 ? propPool.get("facing4") : propPool.get("facing6");
                }
                if ("enderio_trapdoor:half".equals(def.fullId)) {
                    return propPool.get("half_tb");
                }
                if ("enderio_door:half".equals(def.fullId)) {
                    return propPool.get("half_lu");
                }
                return propPool.get(def.propertyName);
            }
        });

        // 26.1.2 generated ProxyBlock constructor invokes registerDefaultState with declared defaults.
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                201, ProxyBlockFactory.STATE_AXIS, ProxyBlockFactory.BLK_SUB_BOX_SHAPE,
                null, "enderio:soul_chain", ProxyBlockFactory.RENDER_CUTOUT));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                202,
                ProxyBlockFactory.STATE_FACING | ProxyBlockFactory.STATE_LIT | ProxyBlockFactory.STATE_POWERED
                        | ProxyBlockFactory.STATE_WATERLOGGED | ProxyBlockFactory.STATE_OPEN
                        | ProxyBlockFactory.STATE_ACTIVE | ProxyBlockFactory.STATE_TIER,
                0, null, "test:all_flags", ProxyBlockFactory.RENDER_SOLID));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                203, ProxyBlockFactory.STATE_FACING_6, 0, null, "test:facing6", ProxyBlockFactory.RENDER_SOLID));
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                204, ProxyBlockFactory.STATE_FACING | ProxyBlockFactory.STATE_OPEN, 0,
                new StatePropDef[] {
                    new StatePropDef(0, 1L, "enderio:io_mode", "io_mode", ProxyBlockFactory.PROP_ENUM, 3, 6,
                            (short) 0, 5, new String[] { "none", "pull", "push", "pull_push", "disabled", "default" }),
                    new StatePropDef(1, 2L, "refinedstorage:state", "state", ProxyBlockFactory.PROP_ENUM, 2, 3,
                            (short) 0, 2, new String[] { "active", "error", "inactive" }),
                    new StatePropDef(2, 3L, "refinedstorage:direction", "direction", ProxyBlockFactory.PROP_DIR, 3, 6,
                            (short) 0, 0, new String[] { "north", "south", "east", "west", "up", "down" }),
                    new StatePropDef(3, 4L, "test:enabled", "enabled", ProxyBlockFactory.PROP_BOOL, 1, 2,
                            (short) 0, 1, new String[] { "false", "true" }),
                    new StatePropDef(4, 5L, "enderio_trapdoor:half", "half", ProxyBlockFactory.PROP_ENUM, 1, 2,
                            (short) 0, 1, new String[] { "top", "bottom" }),
                    new StatePropDef(5, 6L, "test:heat", "heat", ProxyBlockFactory.PROP_INT, 3, 5, (short) 1, 2, null),
                    new StatePropDef(6, 7L, "enderio:north", "north", ProxyBlockFactory.PROP_BOOL, 1, 2,
                            (short) 0, 0, new String[] { "false", "true" }),
                }, "test:mbsp_combo", ProxyBlockFactory.RENDER_SOLID));
        // Already at initial values (facing4=north, tier=0, half_lu=lower) -> registerDefaultState not re-invoked.
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                205, ProxyBlockFactory.STATE_FACING | ProxyBlockFactory.STATE_TIER, 0,
                new StatePropDef[] {
                    new StatePropDef(0, 1L, "enderio_door:half", "half", ProxyBlockFactory.PROP_ENUM, 1, 2,
                            (short) 0, 0, new String[] { "lower", "upper" }),
                }, "test:already_default", ProxyBlockFactory.RENDER_SOLID));
        // Disallowed vertical default "down" on horizontal-only facing4 is safely skipped (no IllegalArgumentException).
        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                206, 0, 0,
                new StatePropDef[] {
                    new StatePropDef(0, 1L, "test:facing", "facing", ProxyBlockFactory.PROP_DIR, 2, 4,
                            (short) 0, 0, new String[] { "down" }),
                }, "test:invalid_horiz", ProxyBlockFactory.RENDER_SOLID));

        BlockSymbols syms26 = syntheticBlockSymbols(MC_26_1_2).toBuilder()
                .block(DefBlock26.class.getName())
                .blockState(DefState.class.getName())
                .stateBuilder(DefBuilder26.class.getName())
                .build();
        byte[] bytes26 = ProxyBlockFactory.generate(BlockSpec.builder(MC_26_1_2)
                .className("com/marrow/generated/DefStateBlock_26")
                .symbols(syms26)
                .build());
        verify(verifier, "DefStateBlock_26", bytes26);
        Class<?> cls26 = ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.DefStateBlock_26", bytes26);

        DefBlock26 chain26 = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(201));
        check(chain26.defaultBlockState().get("axis") == DefAxis.Y,
                "26.1.2 enderio:soul_chain defaults to axis=Y (not X)");
        eq(1, chain26.registerCalls, "26.1.2 soul_chain calls registerDefaultState once after super.<init>");

        DefBlock26 allFlags26 = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(202));
        check(allFlags26.defaultBlockState().get("facing") == FakeDirection.NORTH, "26.1.2 facing4 -> NORTH");
        check(Boolean.FALSE.equals(allFlags26.defaultBlockState().get("lit")), "26.1.2 lit -> false");
        check(Boolean.FALSE.equals(allFlags26.defaultBlockState().get("powered")), "26.1.2 powered -> false");
        check(Boolean.FALSE.equals(allFlags26.defaultBlockState().get("waterlogged")), "26.1.2 waterlogged -> false");
        check(Boolean.FALSE.equals(allFlags26.defaultBlockState().get("open")), "26.1.2 open -> false");
        check(Boolean.FALSE.equals(allFlags26.defaultBlockState().get("active")), "26.1.2 active -> false");
        eq(0, ((Integer) allFlags26.defaultBlockState().get("tier")).intValue(), "26.1.2 tier -> 0");
        eq(1, allFlags26.registerCalls, "26.1.2 allFlags calls registerDefaultState once");

        DefBlock26 f6 = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(203));
        check(f6.defaultBlockState().get("facing") == FakeDirection.NORTH, "26.1.2 facing6 -> NORTH (not DOWN)");

        DefBlock26 combo = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(204));
        eq("default", (String) combo.defaultBlockState().get("io_mode"), "26.1.2 io_mode -> default");
        eq("inactive", (String) combo.defaultBlockState().get("state"), "26.1.2 state -> inactive");
        check(combo.defaultBlockState().get("direction") == FakeDirection.NORTH, "26.1.2 direction -> NORTH");
        check(Boolean.TRUE.equals(combo.defaultBlockState().get("enabled")), "26.1.2 enabled -> true");
        eq("bottom", (String) combo.defaultBlockState().get("half"), "26.1.2 trapdoor half -> bottom");
        eq(3, ((Integer) combo.defaultBlockState().get("heat")).intValue(), "26.1.2 heat -> 3");
        check(Boolean.FALSE.equals(combo.defaultBlockState().get("north")), "26.1.2 north -> false");
        check(Boolean.FALSE.equals(combo.defaultBlockState().get("open")), "26.1.2 builtin open -> false");

        DefBlock26 unchanged = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(205));
        eq("lower", (String) unchanged.defaultBlockState().get("half"), "26.1.2 door half -> lower");
        eq(0, unchanged.registerCalls, "26.1.2 unchanged defaults skip redundant registerDefaultState");

        DefBlock26 badHoriz = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(206));
        check(badHoriz.defaultBlockState().get("facing") == FakeDirection.NORTH,
                "26.1.2 disallowed down on horizontal facing4 stays NORTH");
        eq(0, badHoriz.registerCalls, "26.1.2 skipped disallowed value does not call registerDefaultState");

        // beginBlockInit override still governs default-state registration.
        ProxyBlockFactory.beginBlockInit(201);
        DefBlock26 overridden;
        try {
            overridden = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                    .newInstance(new FakeBlockProps(), Integer.valueOf(0));
        } finally {
            ProxyBlockFactory.endBlockInit();
        }
        check(overridden.defaultBlockState().get("axis") == DefAxis.Y,
                "26.1.2 beginBlockInit override applies axis=Y");

        // Direct applyDefaultBlockState helper works when PENDING_INIT_PROPS is empty, and skips unknown properties.
        DefBlock26 manual = new DefBlock26(new FakeBlockProps());
        DefBuilder26 mb = new DefBuilder26();
        mb.add(propPool.get("axis"));
        manual.seedFrom(mb.props);
        check(manual.defaultBlockState().get("axis") == DefAxis.X, "manual initial state is X");
        check(ProxyBlockFactory.applyDefaultBlockState(manual, 201, MC_26_1_2, SymbolTable.identity(MC_26_1_2)),
                "direct applyDefaultBlockState updates axis to Y");
        check(manual.defaultBlockState().get("axis") == DefAxis.Y, "manual updated state is Y");
        check(!ProxyBlockFactory.applyDefaultBlockState(manual, 203, MC_26_1_2, SymbolTable.identity(MC_26_1_2)),
                "direct applyDefaultBlockState skips absent facing property");

        // 1.21.1 with obfuscated symbols resolved strictly through SymbolTable (Property.getValue omitted,
        // exercising unique (String) -> Optional discovery on the mapped Property base class).
        String blk121Int = DefBlock121.class.getName().replace('.', '/');
        String st121Int = DefState121.class.getName().replace('.', '/');
        String bld121Int = DefBuilder121.class.getName().replace('.', '/');
        String prop121Int = DefProp121.class.getName().replace('.', '/');
        String axis121Int = DefAxis121.class.getName().replace('.', '/');
        SymbolTable sym121 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\tnet/minecraft/world/level/block/Block", blk121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/level/block/state/BlockState", st121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/level/block/state/StateDefinition$Builder", bld121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/world/level/block/state/properties/Property", prop121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/Direction$Axis", axis121Int, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/core/Direction$Axis\tY", "constY", "L" + axis121Int + ";", SymbolTable.KIND_FIELD),
                new MvEntry("M\tnet/minecraft/world/level/block/Block\tdefaultBlockState\t()Lnet/minecraft/world/level/block/state/BlockState;",
                        "getDef", "()L" + st121Int + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/level/block/Block\tregisterDefaultState\t(Lnet/minecraft/world/level/block/state/BlockState;)V",
                        "putDef", "(L" + st121Int + ";)V", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\thasProperty\t(Lnet/minecraft/world/level/block/state/properties/Property;)Z",
                        "hasP", "(L" + prop121Int + ";)Z", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\tsetValue\t(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                        "setP", "(L" + prop121Int + ";Ljava/lang/Comparable;)Ljava/lang/Object;", SymbolTable.KIND_METHOD)
        )));
        final DefProp121 axisP121 = new DefProp121("axis", new String[] { "x", "y", "z" },
                new Comparable<?>[] { DefAxis121.constX, DefAxis121.constY, DefAxis121.constZ }, true);
        final DefProp121 openP121 = new DefProp121("open", new String[] { "true", "false" },
                new Comparable<?>[] { Boolean.TRUE, Boolean.FALSE }, true);
        final DefProp121 activeP121 = new DefProp121("active", new String[] { "true", "false" },
                new Comparable<?>[] { Boolean.TRUE, Boolean.FALSE }, true);
        ProxyBlockFactory.setPropertyResolver(new PropertyResolver() {
            @Override
            public Object resolve(StatePropDef def, int versionTag) {
                if (versionTag == MC_1_21_1) {
                    if ("axis".equals(def.propertyName)) {
                        return axisP121;
                    }
                    if ("open".equals(def.propertyName)) {
                        return openP121;
                    }
                    if ("active".equals(def.propertyName)) {
                        return activeP121;
                    }
                }
                return propPool.get(def.propertyName);
            }
        });
        BlockSymbols syms121 = BlockSymbols.forVersion(MC_1_21_1, sym121).toBuilder()
                .blockProperties(FakeBlockProps.class.getName())
                .blockPos(FakeBlockPos.class.getName())
                .blockGetter(FakeBlockGetter.class.getName())
                .levelAccessor(FakeLevelAccessor.class.getName())
                .level(FakeLevel.class.getName())
                .serverLevel(FakeServerLevel.class.getName())
                .collisionContext(FakeCollisionContext.class.getName())
                .voxelShape(FakeVoxelShape.class.getName())
                .blockPlaceContext(FakePlaceContext.class.getName())
                .fluidState(FakeFluidState.class.getName())
                .worldlyContainer(FakeWorldlyContainer.class.getName())
                .worldlyContainerHolder(FakeWorldlyContainerHolder121.class.getName())
                .simpleWaterloggedBlock(FakeSimpleWaterloggedBlock.class.getName())
                .direction(FakeDirection.class.getName())
                .player(FakePlayer.class.getName())
                .livingEntity(FakeLivingEntity.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .interactionHand(FakeInteractionHand.class.getName())
                .blockHitResult(FakeBlockHitResult.class.getName())
                .interactionResult(FakeInteractionResult.class.getName())
                .itemInteractionResult(FakeItemInteractionResult.class.getName())
                .build();
        eq("getDef", syms121.mDefaultBlockState, "1.21.1 SymbolTable maps mDefaultBlockState");
        eq("putDef", syms121.mRegisterDefaultState, "1.21.1 SymbolTable maps mRegisterDefaultState");
        eq("hasP", syms121.mHasProperty, "1.21.1 SymbolTable maps mHasProperty");
        eq("setP", syms121.mSetValue, "1.21.1 SymbolTable maps mSetValue");
        check(BlockSymbols.forVersion(MC_1_21_1, null).mRegisterDefaultState == null,
                "1.21.1 without SymbolTable leaves mRegisterDefaultState null (no hardcoded obfuscated literal)");
        byte[] bytes121 = ProxyBlockFactory.generate(BlockSpec.builder(MC_1_21_1)
                .className("com/marrow/generated/DefStateBlock_121")
                .symbols(syms121)
                .build());
        verify(verifier, "DefStateBlock_121", bytes121);
        Class<?> cls121 = ProxyBlockFactory.defineClass(
                ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.DefStateBlock_121", bytes121);

        ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                207, ProxyBlockFactory.STATE_AXIS | ProxyBlockFactory.STATE_OPEN | ProxyBlockFactory.STATE_ACTIVE,
                0, null, "test:obf121", ProxyBlockFactory.RENDER_CUTOUT));
        DefBlock121 blk121 = (DefBlock121) cls121.getConstructor(FakeBlockProps.class, int.class)
                .newInstance(new FakeBlockProps(), Integer.valueOf(207));
        check(blk121.getDef().get("axis") == DefAxis121.constY,
                "1.21.1 obfuscated block resolves axis=Y via unique (String)->Optional");
        check(Boolean.FALSE.equals(blk121.getDef().get("open")), "1.21.1 obfuscated open -> false");
        check(Boolean.FALSE.equals(blk121.getDef().get("active")), "1.21.1 obfuscated active -> false");
        eq(1, blk121.registerCalls, "1.21.1 obfuscated block calls protected putDef once");

        // When Property has no (String)->Optional method, falls back to SymbolTable Direction$Axis field.
        final DefBlock121 noParseBlk = new DefBlock121(new FakeBlockProps());
        noParseBlk.seedFrom(Collections.<DefNoParseProp121>singletonList(new DefNoParseProp121("axis", DefAxis121.constX)));
        ProxyBlockFactory.setPropertyResolver(new PropertyResolver() {
            @Override
            public Object resolve(StatePropDef def, int versionTag) {
                return noParseBlk.getDef().firstProp();
            }
        });
        check(ProxyBlockFactory.applyDefaultBlockState(noParseBlk, 201, MC_1_21_1, sym121),
                "1.21.1 fallback resolves Direction$Axis.Y via SymbolTable field");
        check(noParseBlk.getDef().get("axis") == DefAxis121.constY,
                "1.21.1 fallback sets axis=constY");

        // 1.7.10 has no BlockState and keeps metadata 0 (vertical Y-axis) for STATE_AXIS.
        check(!ProxyBlockFactory.applyDefaultBlockState(manual, 201, MC_1_7_10, sym121),
                "1.7.10 applyDefaultBlockState is a clean no-op");
        eq(0, ProxyBlockFactory.onBlockPlaced17(201, null, 0, 0, 0, 1, 0f, 0f, 0f, 0),
                "1.7.10 onBlockPlaced17 preserves metadata 0 for STATE_AXIS");
    }

    private static void testExplicitMbspDefaultOverridesStateBits(Verifier24 verifier) throws Exception {
        resetAll();
        try {
            // Regression for 555e7bb: explicit MBSP defaults win over builtin STATE_* flags
            // regardless of boolean value ordering or whether StateDefinition.any() starts true or false.
            final DefProp litTrueFirst = DefProp.boolProp("lit");
            final DefProp litFalseFirst = new DefProp("lit", new String[] { "false", "true" },
                    new Comparable<?>[] { Boolean.FALSE, Boolean.TRUE });
            final DefProp poweredFalseFirst = new DefProp("powered", new String[] { "false", "true" },
                    new Comparable<?>[] { Boolean.FALSE, Boolean.TRUE });
            final DefProp waterloggedFalseFirst = new DefProp("waterlogged", new String[] { "false", "true" },
                    new Comparable<?>[] { Boolean.FALSE, Boolean.TRUE });
            final DefProp facing6 = new DefProp("facing",
                    new String[] { "down", "up", "north", "south", "west", "east" },
                    new Comparable<?>[] { FakeDirection.DOWN, FakeDirection.UP, FakeDirection.NORTH,
                            FakeDirection.SOUTH, FakeDirection.WEST, FakeDirection.EAST });
            final DefProp facing4 = new DefProp("facing",
                    new String[] { "north", "south", "west", "east" },
                    new Comparable<?>[] { FakeDirection.NORTH, FakeDirection.SOUTH, FakeDirection.WEST,
                            FakeDirection.EAST });
            final boolean[] useFalseFirstLit = new boolean[] { false };
            ProxyBlockFactory.setPropertyResolver(new PropertyResolver() {
                @Override
                public Object resolve(StatePropDef def, int versionTag) {
                    if ("lit".equals(def.propertyName)) {
                        return useFalseFirstLit[0] ? litFalseFirst : litTrueFirst;
                    }
                    if ("powered".equals(def.propertyName)) {
                        return poweredFalseFirst;
                    }
                    if ("waterlogged".equals(def.propertyName)) {
                        return waterloggedFalseFirst;
                    }
                    if ("facing".equals(def.propertyName)) {
                        return def.valueCount <= 4 ? facing4 : facing6;
                    }
                    return null;
                }
            });

            ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                    220, ProxyBlockFactory.STATE_LIT, 0,
                    new StatePropDef[] {
                        new StatePropDef(0, 1L, "test:lit", "lit", ProxyBlockFactory.PROP_BOOL, 1, 2,
                                (short) 0, 1, new String[] { "false", "true" }),
                    }, "test:lit_override", ProxyBlockFactory.RENDER_SOLID));
            ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                    221,
                    ProxyBlockFactory.STATE_LIT | ProxyBlockFactory.STATE_POWERED
                            | ProxyBlockFactory.STATE_WATERLOGGED | ProxyBlockFactory.STATE_FACING_6,
                    ProxyBlockFactory.BLK_WATERLOGGABLE,
                    new StatePropDef[] {
                        new StatePropDef(0, 1L, "test:lit", "lit", ProxyBlockFactory.PROP_BOOL, 1, 2,
                                (short) 0, 1, new String[] { "false", "true" }),
                        new StatePropDef(1, 2L, "test:powered", "powered", ProxyBlockFactory.PROP_BOOL, 1, 2,
                                (short) 0, 1, new String[] { "false", "true" }),
                        new StatePropDef(2, 3L, "test:waterlogged", "waterlogged", ProxyBlockFactory.PROP_BOOL, 1, 2,
                                (short) 0, 1, new String[] { "false", "true" }),
                        new StatePropDef(3, 4L, "test:facing", "facing", ProxyBlockFactory.PROP_DIR, 3, 6,
                                (short) 0, 3, new String[] { "down", "up", "north", "south", "west", "east" }),
                    }, "test:all_builtin_overrides", ProxyBlockFactory.RENDER_SOLID));
            ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                    222, ProxyBlockFactory.STATE_FACING, 0,
                    new StatePropDef[] {
                        new StatePropDef(0, 1L, "test:facing", "facing", ProxyBlockFactory.PROP_DIR, 2, 4,
                                (short) 0, 3, new String[] { "north", "south", "west", "east" }),
                    }, "test:facing4_override", ProxyBlockFactory.RENDER_SOLID));

            BlockSymbols syms26 = syntheticBlockSymbols(MC_26_1_2).toBuilder()
                    .block(DefBlock26.class.getName())
                    .blockState(DefState.class.getName())
                    .stateBuilder(DefBuilder26.class.getName())
                    .build();
            byte[] bytes26 = ProxyBlockFactory.generate(BlockSpec.builder(MC_26_1_2)
                    .className("com/marrow/generated/DefOverrideBlock_26")
                    .symbols(syms26)
                    .build());
            verify(verifier, "DefOverrideBlock_26", bytes26);
            Class<?> cls26 = ProxyBlockFactory.defineClass(
                    ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.DefOverrideBlock_26", bytes26);

            // Vanilla BooleanProperty ordering (true, false): any() starts true, explicit lit=true kept without extra register.
            useFalseFirstLit[0] = false;
            ProxyBlockFactory.beginBlockInit(220);
            DefBlock26 litKeep;
            try {
                litKeep = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                        .newInstance(new FakeBlockProps(), Integer.valueOf(220));
            } finally {
                ProxyBlockFactory.endBlockInit();
            }
            check(Boolean.TRUE.equals(litKeep.defaultBlockState().get("lit")),
                    "26.1.2 explicit MBSP lit=true wins over STATE_LIT when any() seeds true");
            eq(0, litKeep.registerCalls, "26.1.2 unchanged explicit lit=true skips redundant registerDefaultState");
            check(!ProxyBlockFactory.applyDefaultBlockState(litKeep, 220, MC_26_1_2, SymbolTable.identity(MC_26_1_2)),
                    "26.1.2 direct applyDefaultBlockState is idempotent on explicit lit=true");
            check(Boolean.TRUE.equals(litKeep.defaultBlockState().get("lit")),
                    "26.1.2 direct applyDefaultBlockState does not revert explicit lit=true to false");

            // Reversed ordering (false, true): any() starts false, explicit lit=true promotes default state.
            useFalseFirstLit[0] = true;
            DefBlock26 litFlip = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                    .newInstance(new FakeBlockProps(), Integer.valueOf(220));
            check(Boolean.TRUE.equals(litFlip.defaultBlockState().get("lit")),
                    "26.1.2 explicit MBSP lit=true wins over STATE_LIT when any() seeds false");
            eq(1, litFlip.registerCalls, "26.1.2 flipped explicit lit=true registers default state once");

            // If an external caller overwrites lit back to false, applyDefaultBlockState restores explicit lit=true.
            litFlip.registerDefaultState(litFlip.defaultBlockState().setValue(litFalseFirst, Boolean.FALSE));
            check(Boolean.FALSE.equals(litFlip.defaultBlockState().get("lit")), "setup clobbered lit to false");
            check(ProxyBlockFactory.applyDefaultBlockState(litFlip, 220, MC_26_1_2, SymbolTable.identity(MC_26_1_2)),
                    "26.1.2 applyDefaultBlockState restores clobbered explicit lit=true");
            check(Boolean.TRUE.equals(litFlip.defaultBlockState().get("lit")),
                    "26.1.2 restored explicit lit=true after external clobber");

            DefBlock26 allOv = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                    .newInstance(new FakeBlockProps(), Integer.valueOf(221));
            check(Boolean.TRUE.equals(allOv.defaultBlockState().get("lit")), "26.1.2 override lit -> true");
            check(Boolean.TRUE.equals(allOv.defaultBlockState().get("powered")), "26.1.2 override powered -> true");
            check(Boolean.TRUE.equals(allOv.defaultBlockState().get("waterlogged")), "26.1.2 override waterlogged -> true");
            check(allOv.defaultBlockState().get("facing") == FakeDirection.SOUTH, "26.1.2 override facing6 -> SOUTH");

            DefBlock26 f4Ov = (DefBlock26) cls26.getConstructor(FakeBlockProps.class, int.class)
                    .newInstance(new FakeBlockProps(), Integer.valueOf(222));
            check(f4Ov.defaultBlockState().get("facing") == FakeDirection.EAST, "26.1.2 override facing4 -> EAST");

            // Obfuscated SymbolTable-mapped 1.21.1 matches the same explicit-override semantics.
            String blk121Int = DefBlock121.class.getName().replace('.', '/');
            String st121Int = DefState121.class.getName().replace('.', '/');
            String bld121Int = DefBuilder121.class.getName().replace('.', '/');
            String prop121Int = DefProp121.class.getName().replace('.', '/');
            SymbolTable sym121 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/world/level/block/Block", blk121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/level/block/state/BlockState", st121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/level/block/state/StateDefinition$Builder", bld121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/Property", prop121Int, "", SymbolTable.KIND_CLASS),
                    new MvEntry("M\tnet/minecraft/world/level/block/Block\tdefaultBlockState\t()Lnet/minecraft/world/level/block/state/BlockState;",
                            "getDef", "()L" + st121Int + ";", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/level/block/Block\tregisterDefaultState\t(Lnet/minecraft/world/level/block/state/BlockState;)V",
                            "putDef", "(L" + st121Int + ";)V", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\thasProperty\t(Lnet/minecraft/world/level/block/state/properties/Property;)Z",
                            "hasP", "(L" + prop121Int + ";)Z", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\tsetValue\t(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                            "setP", "(L" + prop121Int + ";Ljava/lang/Comparable;)Ljava/lang/Object;", SymbolTable.KIND_METHOD)
            )));
            final DefProp121 lit121 = new DefProp121("lit", new String[] { "false", "true" },
                    new Comparable<?>[] { Boolean.FALSE, Boolean.TRUE }, true);
            ProxyBlockFactory.setPropertyResolver(new PropertyResolver() {
                @Override
                public Object resolve(StatePropDef def, int versionTag) {
                    return "lit".equals(def.propertyName) ? lit121 : null;
                }
            });
            BlockSymbols syms121 = BlockSymbols.forVersion(MC_1_21_1, sym121).toBuilder()
                    .blockProperties(FakeBlockProps.class.getName())
                    .blockPos(FakeBlockPos.class.getName())
                    .blockGetter(FakeBlockGetter.class.getName())
                    .levelAccessor(FakeLevelAccessor.class.getName())
                    .level(FakeLevel.class.getName())
                    .serverLevel(FakeServerLevel.class.getName())
                    .collisionContext(FakeCollisionContext.class.getName())
                    .voxelShape(FakeVoxelShape.class.getName())
                    .blockPlaceContext(FakePlaceContext.class.getName())
                    .fluidState(FakeFluidState.class.getName())
                    .worldlyContainer(FakeWorldlyContainer.class.getName())
                    .worldlyContainerHolder(FakeWorldlyContainerHolder121.class.getName())
                    .simpleWaterloggedBlock(FakeSimpleWaterloggedBlock.class.getName())
                    .direction(FakeDirection.class.getName())
                    .player(FakePlayer.class.getName())
                    .livingEntity(FakeLivingEntity.class.getName())
                    .itemStack(FakeItemStack.class.getName())
                    .interactionHand(FakeInteractionHand.class.getName())
                    .blockHitResult(FakeBlockHitResult.class.getName())
                    .interactionResult(FakeInteractionResult.class.getName())
                    .itemInteractionResult(FakeItemInteractionResult.class.getName())
                    .build();
            byte[] bytes121 = ProxyBlockFactory.generate(BlockSpec.builder(MC_1_21_1)
                    .className("com/marrow/generated/DefOverrideBlock_121")
                    .symbols(syms121)
                    .build());
            verify(verifier, "DefOverrideBlock_121", bytes121);
            Class<?> cls121 = ProxyBlockFactory.defineClass(
                    ProxyFactoryTest.class.getClassLoader(), "com.marrow.generated.DefOverrideBlock_121", bytes121);
            DefBlock121 blk121 = (DefBlock121) cls121.getConstructor(FakeBlockProps.class, int.class)
                    .newInstance(new FakeBlockProps(), Integer.valueOf(220));
            check(Boolean.TRUE.equals(blk121.getDef().get("lit")),
                    "1.21.1 explicit MBSP lit=true wins over STATE_LIT");
            check(!ProxyBlockFactory.applyDefaultBlockState(blk121, 220, MC_1_21_1, sym121),
                    "1.21.1 direct applyDefaultBlockState is idempotent on explicit lit=true");
        } finally {
            resetAll();
        }
    }

    private static void testMc21PatchPlanGbufferHooks(Verifier24 verifier) throws Exception {
        // 1. Verify onRenderLevelBegin attaches AFTER RenderSystem.clear(int, boolean), not at HEAD.
        Mc21PatchPlan idPlan = Mc21PatchPlan.resolve(SymbolTable.identity(MC_26_1_2), false, false, null);
        check(idPlan.unresolvedRequired().isEmpty(), "Mc21PatchPlan identity 0 unresolved required");
        check(idPlan.unresolvedOptional().isEmpty(), "Mc21PatchPlan identity 0 unresolved optional");
        Mc21PatchPlan.ClassPlan lrPlan = idPlan.classPlanByMojang(Mc21PatchPlan.MOJANG_LEVEL_RENDERER);
        check(lrPlan != null, "Mc21PatchPlan targets LevelRenderer");
        boolean foundBeginAfterClear = false;
        boolean foundEndTail = false;
        if (lrPlan != null) {
            for (Mc21PatchPlan.ResolvedHook rh : lrPlan.hooks()) {
                MethodHook h = rh.hook();
                if ("onRenderLevelBegin".equals(h.targetName)) {
                    check(h.point == ClassFilePatcherV2.Point.AFTER_INVOKE,
                            "onRenderLevelBegin must be AFTER_INVOKE (not HEAD), got " + h.point);
                    eq(Mc21PatchPlan.MOJANG_RENDER_SYSTEM, h.matchOwner,
                            "onRenderLevelBegin matches RenderSystem");
                    eq("clear", h.matchName, "onRenderLevelBegin matches clear");
                    eq("(IZ)V", h.matchDesc, "onRenderLevelBegin matches (IZ)V");
                    foundBeginAfterClear = true;
                } else if ("onRenderLevelEnd".equals(h.targetName)) {
                    check(h.point == ClassFilePatcherV2.Point.TAIL, "onRenderLevelEnd is TAIL");
                    foundEndTail = true;
                }
            }
        }
        check(foundBeginAfterClear, "LevelRenderer has onRenderLevelBegin after RenderSystem.clear");
        check(foundEndTail, "LevelRenderer has onRenderLevelEnd tail");

        // 2. Execute patched synthetic LevelRenderer and GlStateManager (normal + throw).
        String lrName = "com/marrow/generated/SynthLevelRenderer21";
        String glName = "com/marrow/generated/SynthGlStateManager21";
        String traceInt = SynthGbufferTrace.class.getName().replace('.', '/');
        String lrDesc = "(Ljava/lang/Object;ZLjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;"
                + "Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";

        ClassWriter8 lrCw = new ClassWriter8(lrName, "java/lang/Object", null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        lrCw.method(ClassWriter8.ACC_PUBLIC, "<init>", "()V")
                .aload(0).invokespecial("java/lang/Object", "<init>", "()V").vreturn().finish();
        lrCw.method(ClassWriter8.ACC_PUBLIC, "renderLevel", lrDesc)
                .ldcString("before").invokestatic(traceInt, "log", "(Ljava/lang/String;)V")
                .iconst(16640).iconst(0)
                .invokestatic(Mc21PatchPlan.MOJANG_RENDER_SYSTEM, "clear", "(IZ)V")
                .ldcString("after").invokestatic(traceInt, "log", "(Ljava/lang/String;)V")
                .vreturn().finish();
        byte[] rawLr = lrCw.toByteArray();

        ClassWriter8 glCw = new ClassWriter8(glName, "java/lang/Object", null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        glCw.method(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_STATIC, "_drawElements", "(IIIJ)V")
                .iload(0).iload(1).iload(2)
                .invokestatic(traceInt, "draw", "(III)V")
                .vreturn().finish();
        byte[] rawGl = glCw.toByteArray();

        ClassWriter8 rsCw = new ClassWriter8(Mc21PatchPlan.MOJANG_RENDER_SYSTEM, "java/lang/Object", null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        rsCw.method(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_STATIC, "clear", "(IZ)V")
                .iload(0).iload(1)
                .invokestatic(traceInt, "clear", "(IZ)V")
                .vreturn().finish();
        final byte[] rawRs = rsCw.toByteArray();

        ClassWriter8 matCw = new ClassWriter8("org/joml/Matrix4f", "java/lang/Object", null,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        matCw.method(ClassWriter8.ACC_PUBLIC, "<init>", "()V")
                .aload(0).invokespecial("java/lang/Object", "<init>", "()V").vreturn().finish();
        final byte[] rawMat = matCw.toByteArray();

        SymbolTable synSym = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                new MvEntry("C\t" + Mc21PatchPlan.MOJANG_LEVEL_RENDERER, lrName, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\t" + Mc21PatchPlan.MOJANG_DELTA_TRACKER, "java/lang/Object", "", SymbolTable.KIND_CLASS),
                new MvEntry("C\t" + Mc21PatchPlan.MOJANG_CAMERA, "java/lang/Object", "", SymbolTable.KIND_CLASS),
                new MvEntry("C\t" + Mc21PatchPlan.MOJANG_GAME_RENDERER, "java/lang/Object", "", SymbolTable.KIND_CLASS),
                new MvEntry("C\t" + Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, "java/lang/Object", "", SymbolTable.KIND_CLASS),
                new MvEntry("M\t" + Mc21PatchPlan.MOJANG_LEVEL_RENDERER + "\trenderLevel\t"
                        + "(L" + Mc21PatchPlan.MOJANG_DELTA_TRACKER + ";ZL" + Mc21PatchPlan.MOJANG_CAMERA
                        + ";L" + Mc21PatchPlan.MOJANG_GAME_RENDERER + ";L" + Mc21PatchPlan.MOJANG_LIGHT_TEXTURE
                        + ";Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
                        "renderLevel", lrDesc, SymbolTable.KIND_METHOD),
                new MvEntry("C\t" + Mc21PatchPlan.MOJANG_GL_STATE_MANAGER, glName, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\t" + Mc21PatchPlan.MOJANG_GL_STATE_MANAGER + "\t_drawElements\t(IIIJ)V",
                        "_drawElements", "(IIIJ)V", SymbolTable.KIND_METHOD)
        )));
        Mc21PatchPlan synPlan = Mc21PatchPlan.resolve(synSym, false, false, null);
        final byte[] patchedLr = synPlan.patch(lrName, rawLr);
        final byte[] patchedGl = synPlan.patch(glName, rawGl);
        check(patchedLr != null && patchedLr.length > rawLr.length, "synthetic LevelRenderer patched");
        check(patchedGl != null && patchedGl.length > rawGl.length, "synthetic GlStateManager patched");
        check(Mc21PatchPlan.patchDrawElementsFinally(patchedGl, "_drawElements") == null,
                "patchDrawElementsFinally is idempotent on already-wrapped class");
        verify(verifier, "SynthLevelRenderer21", patchedLr);
        verify(verifier, "SynthGlStateManager21", patchedGl);

        final Map<String, byte[]> defs = new HashMap<String, byte[]>();
        defs.put(lrName.replace('/', '.'), patchedLr);
        defs.put(glName.replace('/', '.'), patchedGl);
        defs.put(Mc21PatchPlan.MOJANG_RENDER_SYSTEM.replace('/', '.'), rawRs);
        defs.put("org.joml.Matrix4f", rawMat);
        ClassLoader cl = new ClassLoader(ProxyFactoryTest.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] b = defs.get(name);
                if (b != null) {
                    return defineClass(name, b, 0, b.length);
                }
                return super.findClass(name);
            }
        };

        MarrowBridge.GbufferListener prevListener = MarrowBridge.gbufferListener;
        boolean prevIntercept = MarrowBridge.gbufferInterceptActive;
        boolean prevSwapped = MarrowBridge.gbufferDrawSwapped;
        boolean prevLock = MarrowBridge.gbufferFboLockActive;
        boolean prevScoped = MarrowBridge.gbufferDrawScopedSwap;
        MarrowBridge.Dispatcher prevDisp = MarrowBridge.dispatcher;
        MarrowBridge.dispatcher = null;
        MarrowBridge.resetErrorsForTest();
        SynthGbufferTrace.reset();
        try {
            MarrowBridge.setGbufferListener(new MarrowBridge.GbufferListener() {
                @Override
                public void onRenderLevelBegin() {
                    MarrowBridge.gbufferFboLockActive = true;
                    SynthGbufferTrace.log("onRenderLevelBegin");
                }
                @Override
                public void onRenderLevelEnd() {
                    MarrowBridge.gbufferFboLockActive = false;
                    SynthGbufferTrace.log("onRenderLevelEnd");
                }
                @Override
                public void onBeforeDraw() {
                    MarrowBridge.gbufferDrawSwapped = true;
                    SynthGbufferTrace.log("onBeforeDraw");
                }
                @Override
                public void onAfterDraw() {
                    MarrowBridge.gbufferDrawSwapped = false;
                    SynthGbufferTrace.log("onAfterDraw");
                }
            });

            Class<?> lrCls = cl.loadClass(lrName.replace('/', '.'));
            Object lrInst = lrCls.getConstructor().newInstance();
            Class<?> matCls = cl.loadClass("org.joml.Matrix4f");
            Method mRender = lrCls.getMethod("renderLevel", Object.class, boolean.class,
                    Object.class, Object.class, Object.class, matCls, matCls);
            mRender.invoke(lrInst, null, Boolean.FALSE, null, null, null, null, null);
            eq("[before, clear:16640:false, onRenderLevelBegin, after, onRenderLevelEnd]",
                    SynthGbufferTrace.EVENTS.toString(),
                    "onRenderLevelBegin runs immediately after RenderSystem.clear and before post-clear code");

            Class<?> glCls = cl.loadClass(glName.replace('/', '.'));
            Method mDraw = glCls.getMethod("_drawElements", int.class, int.class, int.class, long.class);
            MarrowBridge.gbufferInterceptActive = true;

            SynthGbufferTrace.reset();
            mDraw.invoke(null, Integer.valueOf(4), Integer.valueOf(36), Integer.valueOf(5125), Long.valueOf(0L));
            eq("[onBeforeDraw, draw:4:36:5125, onAfterDraw]",
                    SynthGbufferTrace.EVENTS.toString(),
                    "_drawElements normal return runs onBeforeDraw -> draw -> onAfterDraw");
            check(!MarrowBridge.gbufferDrawSwapped, "gbufferDrawSwapped cleared after normal draw");

            SynthGbufferTrace.reset();
            SynthGbufferTrace.failNext = new IllegalStateException("draw boom");
            Throwable caught = null;
            try {
                mDraw.invoke(null, Integer.valueOf(4), Integer.valueOf(12), Integer.valueOf(5125), Long.valueOf(0L));
            } catch (java.lang.reflect.InvocationTargetException ite) {
                caught = ite.getCause();
            }
            check(caught instanceof IllegalStateException && "draw boom".equals(caught.getMessage()),
                    "_drawElements exception propagates unchanged");
            eq("[onBeforeDraw, draw:4:12:5125, onAfterDraw]",
                    SynthGbufferTrace.EVENTS.toString(),
                    "_drawElements exceptional exit still invokes onAfterDraw via finally handler");
            check(!MarrowBridge.gbufferDrawSwapped, "gbufferDrawSwapped cleared after throwing draw");
            eq(0L, MarrowBridge.errorCount(), "zero MarrowBridge errors during Mc21PatchPlan gbuffer hook test");
        } finally {
            SynthGbufferTrace.reset();
            MarrowBridge.setGbufferListener(prevListener);
            MarrowBridge.gbufferInterceptActive = prevIntercept;
            MarrowBridge.gbufferDrawSwapped = prevSwapped;
            MarrowBridge.gbufferFboLockActive = prevLock;
            MarrowBridge.gbufferDrawScopedSwap = prevScoped;
            MarrowBridge.dispatcher = prevDisp;
            MarrowBridge.resetErrorsForTest();
        }
    }

    public static final class SynthGbufferTrace {
        static final List<String> EVENTS = new ArrayList<String>();
        static RuntimeException failNext;

        static void reset() {
            EVENTS.clear();
            failNext = null;
        }

        public static void log(String msg) {
            EVENTS.add(msg);
        }

        public static void clear(int mask, boolean checkError) {
            EVENTS.add("clear:" + mask + ":" + checkError);
        }

        public static void draw(int mode, int count, int type) {
            EVENTS.add("draw:" + mode + ":" + count + ":" + type);
            RuntimeException ex = failNext;
            if (ex != null) {
                failNext = null;
                throw ex;
            }
        }
    }

    private static void testAxisPlacementFromClickedFace() throws Exception {
        resetAll();
        try {
            // 26.1.2: SymbolTable maps synthetic classes while identity mode supplies Mojang field/method names.
            SymbolTable sym26 = SymbolTable.parse(SyntheticMvmap.encode(MC_26_1_2, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/BlockStateProperties",
                            AxisBsp26.class.getName().replace('.', '/'), "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/Property",
                            DefProp.class.getName().replace('.', '/'), "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction",
                            AxisDir26.class.getName().replace('.', '/'), "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction$Axis",
                            DefAxis.class.getName().replace('.', '/'), "", SymbolTable.KIND_CLASS)
            )));
            ProxyBlockFactory.setSymbols(MC_26_1_2, sym26);
            ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                    301, ProxyBlockFactory.STATE_AXIS, ProxyBlockFactory.BLK_SUB_BOX_SHAPE,
                    null, "enderio:soul_chain", ProxyBlockFactory.RENDER_CUTOUT));
            ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                    302, 0, 0, null, "test:plain", ProxyBlockFactory.RENDER_SOLID));

            DefState baseY26 = new DefState(Collections.<DefProp, Comparable<?>>singletonMap(AxisBsp26.AXIS, DefAxis.Y));
            DefState baseX26 = new DefState(Collections.<DefProp, Comparable<?>>singletonMap(AxisBsp26.AXIS, DefAxis.X));

            check(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseY26, new AxisPlaceCtx26(AxisDir26.EAST), MC_26_1_2)).get("axis") == DefAxis.X,
                    "26.1.2 STATE_AXIS EAST -> X");
            check(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseY26, new AxisPlaceCtx26(AxisDir26.WEST), MC_26_1_2)).get("axis") == DefAxis.X,
                    "26.1.2 STATE_AXIS WEST -> X");
            check(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseX26, new AxisPlaceCtx26(AxisDir26.UP), MC_26_1_2)).get("axis") == DefAxis.Y,
                    "26.1.2 STATE_AXIS UP -> Y");
            check(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseX26, new AxisPlaceCtx26(AxisDir26.DOWN), MC_26_1_2)).get("axis") == DefAxis.Y,
                    "26.1.2 STATE_AXIS DOWN -> Y");
            check(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseY26, new AxisPlaceCtx26(AxisDir26.NORTH), MC_26_1_2)).get("axis") == DefAxis.Z,
                    "26.1.2 STATE_AXIS NORTH -> Z");
            check(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseY26, new AxisPlaceCtx26(AxisDir26.SOUTH), MC_26_1_2)).get("axis") == DefAxis.Z,
                    "26.1.2 STATE_AXIS SOUTH -> Z");
            check(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseX26, new AxisPlaceCtx26(null), MC_26_1_2)).get("axis") == DefAxis.Y,
                    "26.1.2 STATE_AXIS null clicked face falls back to Y");

            DefProp otherProp = DefProp.boolProp("lit");
            DefState noAxis = new DefState(Collections.<DefProp, Comparable<?>>singletonMap(otherProp, Boolean.FALSE));
            check(ProxyBlockFactory.getStateForPlacement(
                    null, 301, noAxis, new AxisPlaceCtx26(AxisDir26.EAST), MC_26_1_2) == noAxis,
                    "26.1.2 STATE_AXIS skips state lacking axis property");
            check(ProxyBlockFactory.getStateForPlacement(
                    null, 302, baseY26, new AxisPlaceCtx26(AxisDir26.EAST), MC_26_1_2) == baseY26,
                    "26.1.2 block without STATE_AXIS keeps baseState");
            check(ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseY26, new AxisPlaceCtx26(AxisDir26.EAST), MC_1_7_10) == baseY26,
                    "1.7.10 getStateForPlacement is a clean no-op");

            // 1.21.1: obfuscated symbols resolved strictly via SymbolTable (UseOnContext.getClickedFace + Direction.getAxis).
            String bsp121 = AxisBsp121.class.getName().replace('.', '/');
            String prop121 = DefProp121.class.getName().replace('.', '/');
            String dir121 = AxisDir121.class.getName().replace('.', '/');
            String axis121 = DefAxis121.class.getName().replace('.', '/');
            SymbolTable sym121Full = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/BlockStateProperties",
                            bsp121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("F\tnet/minecraft/world/level/block/state/properties/BlockStateProperties\tAXIS",
                            "fldAxis", "L" + prop121 + ";", SymbolTable.KIND_FIELD),
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/Property",
                            prop121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction", dir121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction$Axis", axis121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("F\tnet/minecraft/core/Direction$Axis\tY", "constY", "L" + axis121 + ";", SymbolTable.KIND_FIELD),
                    new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\thasProperty\t(Lnet/minecraft/world/level/block/state/properties/Property;)Z",
                            "hasP", "(L" + prop121 + ";)Z", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\tsetValue\t(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                            "setP", "(L" + prop121 + ";Ljava/lang/Comparable;)Ljava/lang/Object;", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedFace\t()Lnet/minecraft/core/Direction;",
                            "clickedF", "()L" + dir121 + ";", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/core/Direction\tgetAxis\t()Lnet/minecraft/core/Direction$Axis;",
                            "dirAxis", "()L" + axis121 + ";", SymbolTable.KIND_METHOD)
            )));
            ProxyBlockFactory.setSymbols(MC_1_21_1, sym121Full);

            DefState121 baseY121 = new DefState121(Collections.<Object, Comparable<?>>singletonMap(AxisBsp121.fldAxis, DefAxis121.constY));
            DefState121 baseX121 = new DefState121(Collections.<Object, Comparable<?>>singletonMap(AxisBsp121.fldAxis, DefAxis121.constX));
            DefState121 baseZ121 = new DefState121(Collections.<Object, Comparable<?>>singletonMap(AxisBsp121.fldAxis, DefAxis121.constZ));

            check(((DefState121) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseY121, new AxisPlaceCtx121(AxisDir121.D_EAST), MC_1_21_1)).get("axis") == DefAxis121.constX,
                    "1.21.1 obfuscated STATE_AXIS EAST -> constX");
            check(((DefState121) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseX121, new AxisPlaceCtx121(AxisDir121.D_UP), MC_1_21_1)).get("axis") == DefAxis121.constY,
                    "1.21.1 obfuscated STATE_AXIS UP -> constY");
            check(((DefState121) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseY121, new AxisPlaceCtx121(AxisDir121.D_SOUTH), MC_1_21_1)).get("axis") == DefAxis121.constZ,
                    "1.21.1 obfuscated STATE_AXIS SOUTH -> constZ");

            // 1.21.1: fallback to BlockPlaceContext.getClickedFace mapping when UseOnContext lacks the entry.
            SymbolTable sym121Bpc = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/BlockStateProperties",
                            bsp121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("F\tnet/minecraft/world/level/block/state/properties/BlockStateProperties\tAXIS",
                            "fldAxis", "L" + prop121 + ";", SymbolTable.KIND_FIELD),
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/Property",
                            prop121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction", dir121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction$Axis", axis121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("F\tnet/minecraft/core/Direction$Axis\tY", "constY", "L" + axis121 + ";", SymbolTable.KIND_FIELD),
                    new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\thasProperty\t(Lnet/minecraft/world/level/block/state/properties/Property;)Z",
                            "hasP", "(L" + prop121 + ";)Z", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\tsetValue\t(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                            "setP", "(L" + prop121 + ";Ljava/lang/Comparable;)Ljava/lang/Object;", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/item/context/BlockPlaceContext\tgetClickedFace\t()Lnet/minecraft/core/Direction;",
                            "clickedF", "()L" + dir121 + ";", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/core/Direction\tgetAxis\t()Lnet/minecraft/core/Direction$Axis;",
                            "dirAxis", "()L" + axis121 + ";", SymbolTable.KIND_METHOD)
            )));
            ProxyBlockFactory.setSymbols(MC_1_21_1, sym121Bpc);
            check(((DefState121) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseY121, new AxisPlaceCtx121(AxisDir121.D_WEST), MC_1_21_1)).get("axis") == DefAxis121.constX,
                    "1.21.1 BlockPlaceContext.getClickedFace mapping WEST -> constX");

            // 1.21.1: unmapped getClickedFace falls back cleanly to Direction$Axis.Y.
            SymbolTable sym121NoFace = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/BlockStateProperties",
                            bsp121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("F\tnet/minecraft/world/level/block/state/properties/BlockStateProperties\tAXIS",
                            "fldAxis", "L" + prop121 + ";", SymbolTable.KIND_FIELD),
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/Property",
                            prop121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction$Axis", axis121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("F\tnet/minecraft/core/Direction$Axis\tY", "constY", "L" + axis121 + ";", SymbolTable.KIND_FIELD),
                    new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\thasProperty\t(Lnet/minecraft/world/level/block/state/properties/Property;)Z",
                            "hasP", "(L" + prop121 + ";)Z", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\tsetValue\t(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                            "setP", "(L" + prop121 + ";Ljava/lang/Comparable;)Ljava/lang/Object;", SymbolTable.KIND_METHOD)
            )));
            ProxyBlockFactory.setSymbols(MC_1_21_1, sym121NoFace);
            check(((DefState121) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseX121, new AxisPlaceCtx121(AxisDir121.D_EAST), MC_1_21_1)).get("axis") == DefAxis121.constY,
                    "1.21.1 unmapped getClickedFace falls back from constX to constY");

            // 1.21.1: unmapped Direction.getAxis falls back cleanly to Direction$Axis.Y.
            SymbolTable sym121NoAxis = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/BlockStateProperties",
                            bsp121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("F\tnet/minecraft/world/level/block/state/properties/BlockStateProperties\tAXIS",
                            "fldAxis", "L" + prop121 + ";", SymbolTable.KIND_FIELD),
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/Property",
                            prop121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction", dir121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction$Axis", axis121, "", SymbolTable.KIND_CLASS),
                    new MvEntry("F\tnet/minecraft/core/Direction$Axis\tY", "constY", "L" + axis121 + ";", SymbolTable.KIND_FIELD),
                    new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\thasProperty\t(Lnet/minecraft/world/level/block/state/properties/Property;)Z",
                            "hasP", "(L" + prop121 + ";)Z", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/level/block/state/StateHolder\tsetValue\t(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                            "setP", "(L" + prop121 + ";Ljava/lang/Comparable;)Ljava/lang/Object;", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/item/context/UseOnContext\tgetClickedFace\t()Lnet/minecraft/core/Direction;",
                            "clickedF", "()L" + dir121 + ";", SymbolTable.KIND_METHOD)
            )));
            ProxyBlockFactory.setSymbols(MC_1_21_1, sym121NoAxis);
            check(((DefState121) ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseZ121, new AxisPlaceCtx121(AxisDir121.D_NORTH), MC_1_21_1)).get("axis") == DefAxis121.constY,
                    "1.21.1 unmapped Direction.getAxis falls back from constZ to constY");

            // 1.21.1: missing BlockStateProperties.AXIS or null SymbolTable preserves default baseState (constY).
            SymbolTable sym121NoProp = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/BlockStateProperties",
                            bsp121, "", SymbolTable.KIND_CLASS)
            )));
            ProxyBlockFactory.setSymbols(MC_1_21_1, sym121NoProp);
            check(ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseY121, new AxisPlaceCtx121(AxisDir121.D_EAST), MC_1_21_1) == baseY121,
                    "1.21.1 unmapped BlockStateProperties.AXIS preserves default baseState");

            ProxyBlockFactory.setSymbols(MC_1_21_1, null);
            check(ProxyBlockFactory.getStateForPlacement(
                    null, 301, baseY121, new AxisPlaceCtx121(AxisDir121.D_EAST), MC_1_21_1) == baseY121,
                    "1.21.1 null SymbolTable preserves default baseState");
        } finally {
            resetAll();
        }
    }

    private static void testCustomDirectionPlacementOrientation() throws Exception {
        resetAll();
        try {
            // 1.21.1-style obfuscated symbols for StateHolder + UseOnContext + Direction + Property.
            String propCls = DefProp.class.getName().replace('.', '/');
            String dirCls = AxisDir26.class.getName().replace('.', '/');
            String bspCls = AxisBsp26.class.getName().replace('.', '/');
            SymbolTable sym = SymbolTable.parse(SyntheticMvmap.encode(MC_26_1_2, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/BlockStateProperties",
                            bspCls, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/level/block/state/properties/Property",
                            propCls, "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Direction",
                            dirCls, "", SymbolTable.KIND_CLASS)
            )));
            ProxyBlockFactory.setSymbols(MC_26_1_2, sym);

            final DefProp propDir6 = new DefProp("direction",
                    new String[] { "down", "up", "north", "south", "west", "east" },
                    new Comparable<?>[] { DirVal.DOWN, DirVal.UP, DirVal.NORTH, DirVal.SOUTH, DirVal.WEST, DirVal.EAST });
            final DefProp propH4 = new DefProp("direction",
                    new String[] { "north", "east", "south", "west" },
                    new Comparable<?>[] { "north", "east", "south", "west" });
            final DefProp propBi12 = new DefProp("direction",
                    new String[] { "north", "east", "south", "west",
                            "up_north", "up_east", "up_south", "up_west",
                            "down_north", "down_east", "down_south", "down_west" },
                    new Comparable<?>[] { "north", "east", "south", "west",
                            "up_north", "up_east", "up_south", "up_west",
                            "down_north", "down_east", "down_south", "down_west" });

            StatePropDef def6 = new StatePropDef(0, 1L, "refinedstorage:direction", "direction",
                    ProxyBlockFactory.PROP_DIR, 3, 6, (short) 0, 2,
                    new String[] { "north", "south", "east", "west", "up", "down" });
            StatePropDef defH4 = new StatePropDef(1, 2L, "refinedstorage_h4:direction", "direction",
                    ProxyBlockFactory.PROP_ENUM, 2, 4, (short) 0, 0,
                    new String[] { "north", "east", "south", "west" });
            StatePropDef defBi12 = new StatePropDef(2, 3L, "refinedstorage_bi:direction", "direction",
                    ProxyBlockFactory.PROP_ENUM, 4, 12, (short) 0, 0,
                    new String[] { "north", "east", "south", "west",
                            "up_north", "up_east", "up_south", "up_west",
                            "down_north", "down_east", "down_south", "down_west" });

            ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                    401, 0, 0, new StatePropDef[] { def6 }, "refinedstorage:importer", ProxyBlockFactory.RENDER_CUTOUT));
            ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                    402, 0, 0, new StatePropDef[] { defH4 }, "refinedstorage:disk_drive", ProxyBlockFactory.RENDER_SOLID));
            ProxyBlockFactory.registerBlockState(new BlockStateSpec(
                    403, 0, 0, new StatePropDef[] { defBi12 }, "refinedstorage:grid", ProxyBlockFactory.RENDER_SOLID));

            ProxyBlockFactory.setPropertyResolver(new PropertyResolver() {
                @Override
                public Object resolve(StatePropDef def, int versionTag) {
                    if (def == def6) {
                        return propDir6;
                    }
                    if (def == defH4) {
                        return propH4;
                    }
                    if (def == defBi12) {
                        return propBi12;
                    }
                    return null;
                }
            });

            DefState base6 = new DefState(Collections.<DefProp, Comparable<?>>singletonMap(propDir6, DirVal.NORTH));
            DefState baseH4 = new DefState(Collections.<DefProp, Comparable<?>>singletonMap(propH4, "north"));
            DefState baseBi12 = new DefState(Collections.<DefProp, Comparable<?>>singletonMap(propBi12, "north"));

            // 6-way importer: clicked east face -> opposite west; clicked up face -> opposite down.
            DirPlaceCtx ctxEastNorth = new DirPlaceCtx(DirVal.EAST, DirVal.NORTH);
            check(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 401, base6, ctxEastNorth, MC_26_1_2)).get("direction") == DirVal.WEST,
                    "6-way direction uses getClickedFace().getOpposite() (EAST -> WEST)");
            DirPlaceCtx ctxUpWest = new DirPlaceCtx(DirVal.UP, DirVal.WEST);
            check(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 401, base6, ctxUpWest, MC_26_1_2)).get("direction") == DirVal.DOWN,
                    "6-way direction uses getClickedFace().getOpposite() (UP -> DOWN)");

            // 4-way disk_drive & 12-way BiDirection grid: player looking north -> opposite south.
            check("south".equals(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 402, baseH4, ctxEastNorth, MC_26_1_2)).get("direction")),
                    "4-way direction uses getHorizontalDirection().getOpposite() (NORTH -> south)");
            check("south".equals(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 403, baseBi12, ctxEastNorth, MC_26_1_2)).get("direction")),
                    "12-way BiDirection uses getHorizontalDirection().getOpposite() (NORTH -> south)");
            check("east".equals(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 403, baseBi12, ctxUpWest, MC_26_1_2)).get("direction")),
                    "12-way BiDirection ignores vertical clicked face (WEST -> east)");

            // Explicit custom PlacementHandler result takes precedence; null falls through.
            final DefState overrideState = new DefState(Collections.<DefProp, Comparable<?>>singletonMap(propH4, "west"));
            ProxyBlockFactory.setPlacementHandler(new PlacementHandler() {
                @Override
                public Object computePlacementState(
                        Object block, int defId, BlockStateSpec spec, Object baseState, Object ctx, int versionTag) {
                    return defId == 402 ? overrideState : null;
                }
            });
            check(ProxyBlockFactory.getStateForPlacement(
                    null, 402, baseH4, ctxEastNorth, MC_26_1_2) == overrideState,
                    "explicit PlacementHandler non-null result is preserved");
            check(((DefState) ProxyBlockFactory.getStateForPlacement(
                    null, 401, base6, ctxEastNorth, MC_26_1_2)).get("direction") == DirVal.WEST,
                    "null PlacementHandler result falls through to direction orientation");
        } finally {
            resetAll();
        }
    }

    public enum DirVal {
        DOWN(0), UP(1), NORTH(2), SOUTH(3), WEST(4), EAST(5);
        private final int data3d;
        DirVal(int data3d) { this.data3d = data3d; }
        public int get3DDataValue() { return data3d; }
        public DirVal getOpposite() {
            switch (this) {
                case DOWN: return UP;
                case UP: return DOWN;
                case NORTH: return SOUTH;
                case SOUTH: return NORTH;
                case WEST: return EAST;
                default: return WEST;
            }
        }
    }

    public static final class DirPlaceCtx {
        private final DirVal clicked;
        private final DirVal horizontal;
        public DirPlaceCtx(DirVal clicked, DirVal horizontal) {
            this.clicked = clicked;
            this.horizontal = horizontal;
        }
        public DirVal getClickedFace() { return clicked; }
        public DirVal getHorizontalDirection() { return horizontal; }
    }

    public static final class AxisBsp26 {
        public static final DefProp AXIS = new DefProp("axis", new String[] { "x", "y", "z" },
                new Comparable<?>[] { DefAxis.X, DefAxis.Y, DefAxis.Z });
    }

    public enum AxisDir26 {
        DOWN(DefAxis.Y), UP(DefAxis.Y), NORTH(DefAxis.Z), SOUTH(DefAxis.Z), WEST(DefAxis.X), EAST(DefAxis.X);
        private final DefAxis axis;
        AxisDir26(DefAxis axis) { this.axis = axis; }
        public DefAxis getAxis() { return axis; }
    }

    public static class AxisUseOnCtx26 {
        private final AxisDir26 face;
        public AxisUseOnCtx26(AxisDir26 face) { this.face = face; }
        public AxisDir26 getClickedFace() { return face; }
    }

    public static final class AxisPlaceCtx26 extends AxisUseOnCtx26 {
        public AxisPlaceCtx26(AxisDir26 face) { super(face); }
    }

    public static final class AxisBsp121 {
        public static final DefProp121 fldAxis = new DefProp121("axis", new String[] { "x", "y", "z" },
                new Comparable<?>[] { DefAxis121.constX, DefAxis121.constY, DefAxis121.constZ }, true);
    }

    public enum AxisDir121 {
        D_DOWN(DefAxis121.constY), D_UP(DefAxis121.constY),
        D_NORTH(DefAxis121.constZ), D_SOUTH(DefAxis121.constZ),
        D_WEST(DefAxis121.constX), D_EAST(DefAxis121.constX);
        private final DefAxis121 axis;
        AxisDir121(DefAxis121 axis) { this.axis = axis; }
        public DefAxis121 dirAxis() { return axis; }
    }

    public static class AxisUseOnCtx121 {
        private final AxisDir121 face;
        public AxisUseOnCtx121(AxisDir121 face) { this.face = face; }
        public AxisDir121 clickedF() { return face; }
    }

    public static final class AxisPlaceCtx121 extends AxisUseOnCtx121 {
        public AxisPlaceCtx121(AxisDir121 face) { super(face); }
    }

    public enum DefAxis { X, Y, Z }
    public enum DefAxis121 { constX, constY, constZ }

    public static final class DefProp {
        public final String name;
        private final String[] names;
        private final Comparable<?>[] values;
        public DefProp(String name, String[] names, Comparable<?>[] values) {
            this.name = name; this.names = names; this.values = values;
        }
        static DefProp boolProp(String name) {
            return new DefProp(name, new String[] { "true", "false" },
                    new Comparable<?>[] { Boolean.TRUE, Boolean.FALSE });
        }
        static DefProp intProp(String name, int min, int max) {
            int n = max - min + 1;
            String[] ns = new String[n];
            Comparable<?>[] vs = new Comparable<?>[n];
            for (int i = 0; i < n; i++) {
                ns[i] = Integer.toString(min + i);
                vs[i] = Integer.valueOf(min + i);
            }
            return new DefProp(name, ns, vs);
        }
        static DefProp strProp(String name, String[] vals) {
            return new DefProp(name, vals, vals);
        }
        Comparable<?> firstValue() { return values[0]; }
        public Optional<Comparable<?>> getValue(String s) {
            if (s == null) return Optional.empty();
            String low = s.toLowerCase(Locale.ROOT);
            for (int i = 0; i < names.length; i++) {
                if (names[i].equals(low)) return Optional.<Comparable<?>>of(values[i]);
            }
            return Optional.empty();
        }
    }

    public static final class DefBuilder26 {
        final List<DefProp> props = new ArrayList<DefProp>();
        public DefBuilder26 add(DefProp... arr) {
            for (int i = 0; i < arr.length; i++) props.add(arr[i]);
            return this;
        }
    }

    public static final class DefState {
        private final Map<DefProp, Comparable<?>> values;
        DefState(Map<DefProp, Comparable<?>> values) { this.values = values; }
        public boolean hasProperty(DefProp p) { return values.containsKey(p); }
        public DefState setValue(DefProp p, Comparable<?> v) {
            if (!values.containsKey(p)) throw new IllegalArgumentException("missing " + p.name);
            Comparable<?> cur = values.get(p);
            if (cur == v || (cur != null && cur.equals(v))) return this;
            Map<DefProp, Comparable<?>> next = new LinkedHashMap<DefProp, Comparable<?>>(values);
            next.put(p, v);
            return new DefState(next);
        }
        Object get(String name) {
            for (Map.Entry<DefProp, Comparable<?>> e : values.entrySet()) {
                if (e.getKey().name.equals(name)) return e.getValue();
            }
            return null;
        }
    }

    public static class DefBlock26 {
        private DefState defState;
        public int registerCalls;
        @SuppressWarnings("this-escape")
        public DefBlock26(FakeBlockProps props) {
            DefBuilder26 b = new DefBuilder26();
            createBlockStateDefinition(b);
            seedFrom(b.props);
        }
        void seedFrom(List<DefProp> ps) {
            Map<DefProp, Comparable<?>> m = new LinkedHashMap<DefProp, Comparable<?>>();
            for (int i = 0; i < ps.size(); i++) m.put(ps.get(i), ps.get(i).firstValue());
            this.defState = new DefState(m);
        }
        protected void createBlockStateDefinition(DefBuilder26 b) {}
        public final DefState defaultBlockState() { return defState; }
        protected final void registerDefaultState(DefState s) { this.defState = s; this.registerCalls++; }
        public DefState getStateForPlacement(FakePlaceContext ctx) { return defState; }
        protected FakeVoxelShape getShape(DefState s, FakeBlockGetter g, FakeBlockPos p, FakeCollisionContext c) { return null; }
        protected FakeVoxelShape getCollisionShape(DefState s, FakeBlockGetter g, FakeBlockPos p, FakeCollisionContext c) { return null; }
        protected boolean hasAnalogOutputSignal(DefState s) { return false; }
        protected int getAnalogOutputSignal(DefState s, FakeLevel l, FakeBlockPos p, FakeDirection d) { return 0; }
        protected FakeFluidState getFluidState(DefState s) { return FakeFluidState.EMPTY; }
        protected FakeInteractionResult useItemOn(FakeItemStack i, DefState s, FakeLevel l, FakeBlockPos p, FakePlayer pl, FakeInteractionHand h, FakeBlockHitResult hr) { return FakeInteractionResult.PASS; }
        protected FakeInteractionResult useWithoutItem(DefState s, FakeLevel l, FakeBlockPos p, FakePlayer pl, FakeBlockHitResult hr) { return FakeInteractionResult.PASS; }
        public void setPlacedBy(FakeLevel l, FakeBlockPos p, DefState s, FakeLivingEntity e, FakeItemStack i) {}
        protected void affectNeighborsAfterRemoval(DefState s, FakeServerLevel l, FakeBlockPos p, boolean m) {}
    }

    public static class DefProp121 {
        public final String name;
        private final String[] names;
        private final Comparable<?>[] values;
        private final boolean parseEnabled;
        public DefProp121(String name, String[] names, Comparable<?>[] values, boolean parseEnabled) {
            this.name = name; this.names = names; this.values = values; this.parseEnabled = parseEnabled;
        }
        Comparable<?> firstValue() { return values[0]; }
        public Optional<Comparable<?>> parseVal(String s) {
            if (!parseEnabled || s == null) return Optional.empty();
            for (int i = 0; i < names.length; i++) {
                if (names[i].equals(s)) return Optional.<Comparable<?>>of(values[i]);
            }
            return Optional.empty();
        }
    }

    public static final class DefNoParseProp121 {
        public final String name;
        private final Comparable<?> initial;
        public DefNoParseProp121(String name, Comparable<?> initial) { this.name = name; this.initial = initial; }
        Comparable<?> firstValue() { return initial; }
    }

    public static final class DefBuilder121 {
        final List<DefProp121> props = new ArrayList<DefProp121>();
        public DefBuilder121 a(DefProp121... arr) {
            for (int i = 0; i < arr.length; i++) props.add(arr[i]);
            return this;
        }
    }

    public static final class DefState121 {
        private final Map<Object, Comparable<?>> values;
        DefState121(Map<Object, Comparable<?>> values) { this.values = values; }
        public boolean hasP(Object p) { return values.containsKey(p); }
        public Object setP(Object p, Comparable<?> v) {
            if (!values.containsKey(p)) throw new IllegalArgumentException("missing prop");
            Comparable<?> cur = values.get(p);
            if (cur == v || (cur != null && cur.equals(v))) return this;
            Map<Object, Comparable<?>> next = new LinkedHashMap<Object, Comparable<?>>(values);
            next.put(p, v);
            return new DefState121(next);
        }
        Object firstProp() { return values.isEmpty() ? null : values.keySet().iterator().next(); }
        Object get(String name) {
            for (Map.Entry<Object, Comparable<?>> e : values.entrySet()) {
                Object k = e.getKey();
                if ((k instanceof DefProp121 && ((DefProp121) k).name.equals(name))
                        || (k instanceof DefNoParseProp121 && ((DefNoParseProp121) k).name.equals(name))) {
                    return e.getValue();
                }
            }
            return null;
        }
    }

    public static class DefBlock121 {
        private DefState121 defState;
        public int registerCalls;
        @SuppressWarnings("this-escape")
        public DefBlock121(FakeBlockProps props) {
            DefBuilder121 b = new DefBuilder121();
            a(b);
            seedFrom(b.props);
        }
        void seedFrom(List<?> ps) {
            Map<Object, Comparable<?>> m = new LinkedHashMap<Object, Comparable<?>>();
            for (int i = 0; i < ps.size(); i++) {
                Object p = ps.get(i);
                Comparable<?> v = (p instanceof DefProp121)
                        ? ((DefProp121) p).firstValue()
                        : ((DefNoParseProp121) p).firstValue();
                m.put(p, v);
            }
            this.defState = new DefState121(m);
        }
        protected void a(DefBuilder121 b) {}
        public final DefState121 getDef() { return defState; }
        public float putDef() { return 1.0f; } // overload mirroring 1.21.1 Block.getFriction() vs registerDefaultState(BlockState)
        protected final void putDef(DefState121 s) { this.defState = s; this.registerCalls++; }
        public DefState121 a(FakePlaceContext ctx) { return defState; }
        protected FakeVoxelShape a(DefState121 s, FakeBlockGetter g, FakeBlockPos p, FakeCollisionContext c) { return null; }
        protected FakeVoxelShape b(DefState121 s, FakeBlockGetter g, FakeBlockPos p, FakeCollisionContext c) { return null; }
        protected boolean c_(DefState121 s) { return false; }
        protected int a(DefState121 s, FakeLevel l, FakeBlockPos p) { return 0; }
        protected FakeFluidState b_(DefState121 s) { return FakeFluidState.EMPTY; }
        protected FakeItemInteractionResult a(FakeItemStack i, DefState121 s, FakeLevel l, FakeBlockPos p, FakePlayer pl, FakeInteractionHand h, FakeBlockHitResult hr) { return FakeItemInteractionResult.PASS; }
        protected FakeInteractionResult a(DefState121 s, FakeLevel l, FakeBlockPos p, FakePlayer pl, FakeBlockHitResult hr) { return FakeInteractionResult.PASS; }
        public void a(FakeLevel l, FakeBlockPos p, DefState121 s, FakeLivingEntity e, FakeItemStack i) {}
        protected void a(DefState121 s, FakeLevel l, FakeBlockPos p, DefState121 ns, boolean m) {}
    }

    // -----------------------------------------------------------------------
    // Helpers: synthetic symbol wiring, MCNT/MSH2 builders, minimal classfile reader, Verifier24
    // -----------------------------------------------------------------------

    private static BlockSymbols syntheticBlockSymbols(int mcCode) {
        if (mcCode == MC_1_21_1) {
            return BlockSymbols.forVersion(MC_1_21_1, null).toBuilder()
                    .block(FakeBlock121.class.getName())
                    .blockProperties(FakeBlockProps.class.getName())
                    .blockState(FakeBlockState.class.getName())
                    .blockPos(FakeBlockPos.class.getName())
                    .blockGetter(FakeBlockGetter.class.getName())
                    .levelAccessor(FakeLevelAccessor.class.getName())
                    .level(FakeLevel.class.getName())
                    .serverLevel(FakeServerLevel.class.getName())
                    .collisionContext(FakeCollisionContext.class.getName())
                    .voxelShape(FakeVoxelShape.class.getName())
                    .stateBuilder(FakeStateBuilder121.class.getName())
                    .blockPlaceContext(FakePlaceContext.class.getName())
                    .fluidState(FakeFluidState.class.getName())
                    .worldlyContainer(FakeWorldlyContainer.class.getName())
                    .worldlyContainerHolder(FakeWorldlyContainerHolder121.class.getName())
                    .simpleWaterloggedBlock(FakeSimpleWaterloggedBlock.class.getName())
                    .direction(FakeDirection.class.getName())
                    .player(FakePlayer.class.getName())
                    .livingEntity(FakeLivingEntity.class.getName())
                    .itemStack(FakeItemStack.class.getName())
                    .interactionHand(FakeInteractionHand.class.getName())
                    .blockHitResult(FakeBlockHitResult.class.getName())
                    .interactionResult(FakeInteractionResult.class.getName())
                    .itemInteractionResult(FakeItemInteractionResult.class.getName())
                    .build();
        }
        return BlockSymbols.forVersion(MC_26_1_2, null).toBuilder()
                .block(FakeBlock.class.getName())
                .blockProperties(FakeBlockProps.class.getName())
                .blockState(FakeBlockState.class.getName())
                .blockPos(FakeBlockPos.class.getName())
                .blockGetter(FakeBlockGetter.class.getName())
                .levelAccessor(FakeLevelAccessor.class.getName())
                .level(FakeLevel.class.getName())
                .serverLevel(FakeServerLevel.class.getName())
                .collisionContext(FakeCollisionContext.class.getName())
                .voxelShape(FakeVoxelShape.class.getName())
                .stateBuilder(FakeStateBuilder.class.getName())
                .blockPlaceContext(FakePlaceContext.class.getName())
                .fluidState(FakeFluidState.class.getName())
                .worldlyContainer(FakeWorldlyContainer.class.getName())
                .worldlyContainerHolder(FakeWorldlyContainerHolder.class.getName())
                .simpleWaterloggedBlock(FakeSimpleWaterloggedBlock.class.getName())
                .direction(FakeDirection.class.getName())
                .player(FakePlayer.class.getName())
                .livingEntity(FakeLivingEntity.class.getName())
                .itemStack(FakeItemStack.class.getName())
                .interactionHand(FakeInteractionHand.class.getName())
                .blockHitResult(FakeBlockHitResult.class.getName())
                .interactionResult(FakeInteractionResult.class.getName())
                .itemInteractionResult(FakeInteractionResult.class.getName())
                .build();
    }

    private static final class PropInput {
        final String name;
        final String values;
        final int kind, bits, count, min, def;
        PropInput(String name, String values, int kind, int bits, int count, int min, int def) {
            this.name = name; this.values = values; this.kind = kind;
            this.bits = bits; this.count = count; this.min = min; this.def = def;
        }
    }

    private static byte[] buildMcntWithMbsp(int[] stateBits, int[] flags, PropInput[] props, int[][] links) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] nOff = new int[props.length];
        int[] nLen = new int[props.length];
        int[] vOff = new int[props.length];
        int[] vLen = new int[props.length];
        for (int i = 0; i < props.length; i++) {
            byte[] nb = props[i].name.getBytes(StandardCharsets.UTF_8);
            nOff[i] = pool.size(); nLen[i] = nb.length; pool.write(nb, 0, nb.length);
            byte[] vb = props[i].values.getBytes(StandardCharsets.UTF_8);
            vOff[i] = pool.size(); vLen[i] = vb.length; pool.write(vb, 0, vb.length);
        }
        int poolOff = 320;
        int poolLen = pool.size();
        int blkOff = align8(poolOff + poolLen);
        int blkLen = stateBits.length * 48;
        int spOff = align8(blkOff + blkLen);
        int spLen = props.length * 32;
        int mbspOff = align8(spOff + spLen);
        int totalIdx = 0;
        for (int i = 0; i < links.length; i++) totalIdx += links[i].length - 1;
        int mbspLen = 16 + links.length * 8 + totalIdx * 4;
        int total = mbspOff + mbspLen;

        byte[] out = new byte[total];
        putU32Le(out, 0, ProxyBlockFactory.MCNT_MAGIC);
        putU32Le(out, 4, 1);
        putU32Le(out, 8, ProxyBlockFactory.MCNT_FLAG_BLOCK_STATE_PROPS);
        putU32Le(out, 12, 16);
        putU32Le(out, 16, total);
        putU32Le(out, 24, poolOff);
        putU32Le(out, 28, poolLen);
        // TBL_BLOCK = 0
        putU32Le(out, 64, blkOff);
        putU32Le(out, 68, stateBits.length);
        putU32Le(out, 72, 48);
        // TBL_STATE_PROP = 15
        int d15 = 64 + 15 * 16;
        putU32Le(out, d15, spOff);
        putU32Le(out, d15 + 4, props.length);
        putU32Le(out, d15 + 8, 32);
        putU32Le(out, d15 + 12, mbspOff);

        System.arraycopy(pool.toByteArray(), 0, out, poolOff, poolLen);
        for (int i = 0; i < stateBits.length; i++) {
            int at = blkOff + i * 48;
            putU16Le(out, at + 30, stateBits[i]);
            putU32Le(out, at + 32, flags[i]);
        }
        for (int i = 0; i < props.length; i++) {
            int at = spOff + i * 32;
            long h = Xxh64.hash(props[i].name, 0L);
            putU32Le(out, at, (int) h);
            putU32Le(out, at + 4, (int) (h >>> 32));
            putU32Le(out, at + 8, nOff[i]);
            putU32Le(out, at + 12, nLen[i]);
            putU32Le(out, at + 16, vOff[i]);
            putU32Le(out, at + 20, vLen[i]);
            out[at + 24] = (byte) props[i].kind;
            out[at + 25] = (byte) props[i].bits;
            putU16Le(out, at + 26, props[i].count);
            putU16Le(out, at + 28, props[i].min);
            putU16Le(out, at + 30, props[i].def);
        }
        putU32Le(out, mbspOff, ProxyBlockFactory.MBSP_MAGIC);
        putU32Le(out, mbspOff + 4, links.length);
        putU32Le(out, mbspOff + 8, 8);
        putU32Le(out, mbspOff + 12, totalIdx);
        int cursor = 0;
        int idxBase = mbspOff + 16 + links.length * 8;
        for (int i = 0; i < links.length; i++) {
            int rec = mbspOff + 16 + i * 8;
            int cnt = links[i].length - 1;
            putU32Le(out, rec, links[i][0]);
            putU16Le(out, rec + 4, cursor);
            out[rec + 6] = (byte) cnt;
            out[rec + 7] = 0;
            for (int k = 0; k < cnt; k++) {
                putU32Le(out, idxBase + (cursor + k) * 4, links[i][k + 1]);
            }
            cursor += cnt;
        }
        return out;
    }

    private static byte[] buildMsh2Fixture() {
        // 2 entries:
        //   (blk=0, STATE_DEFAULT, OUTLINE=0) -> 2 boxes: [0,0,0..32,64,16], [16,16,16..48,48,48]
        //   (blk=0, STATE_DEFAULT, COLLISION=1) -> 0 boxes (explicit empty)
        int entries = 2;
        int boxes = 2;
        int bodyLen = 16 + entries * 16 + boxes * 12;
        byte[] out = new byte[bodyLen + 4];
        putU32Le(out, 0, Msh2ShapeReader.MAGIC);
        putU16Le(out, 4, 1);
        putU16Le(out, 6, 0);
        putU32Le(out, 8, entries);
        putU32Le(out, 12, boxes);
        // entry 0
        putU32Le(out, 16, 0);
        putU16Le(out, 20, Msh2ShapeReader.STATE_DEFAULT);
        out[22] = (byte) Msh2ShapeReader.OUTLINE;
        out[23] = 0;
        putU32Le(out, 24, 0);
        putU32Le(out, 28, 2);
        // entry 1
        putU32Le(out, 32, 0);
        putU16Le(out, 36, Msh2ShapeReader.STATE_DEFAULT);
        out[38] = (byte) Msh2ShapeReader.COLLISION;
        out[39] = 0;
        putU32Le(out, 40, 0);
        putU32Le(out, 44, 0);
        // box 0
        int p = 48;
        putU16Le(out, p, 0); putU16Le(out, p + 2, 0); putU16Le(out, p + 4, 0);
        putU16Le(out, p + 6, 32); putU16Le(out, p + 8, 64); putU16Le(out, p + 10, 16);
        // box 1
        p = 60;
        putU16Le(out, p, 16); putU16Le(out, p + 2, 16); putU16Le(out, p + 4, 16);
        putU16Le(out, p + 6, 48); putU16Le(out, p + 8, 48); putU16Le(out, p + 10, 48);
        CRC32 crc = new CRC32();
        crc.update(out, 0, bodyLen);
        putU32Le(out, bodyLen, (int) crc.getValue());
        return out;
    }

    private static int align8(int v) { return (v + 7) & ~7; }
    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8) | ((d[i + 2] & 0xFF) << 16) | ((d[i + 3] & 0xFF) << 24);
    }
    private static void putU16Le(byte[] d, int i, int v) { d[i] = (byte) v; d[i + 1] = (byte) (v >>> 8); }
    private static void putU32Le(byte[] d, int i, int v) {
        d[i] = (byte) v; d[i + 1] = (byte) (v >>> 8); d[i + 2] = (byte) (v >>> 16); d[i + 3] = (byte) (v >>> 24);
    }

    private static void verify(Verifier24 v, String label, byte[] bytes) throws Exception {
        if (v == null) return;
        List<VerifyError> errs = v.verify(bytes);
        if (!errs.isEmpty()) {
            throw new AssertionError("ClassFile.verify failed for " + label + ": " + errs);
        }
        verifiedClassfiles++;
    }

    private static final class ClassInfo {
        final int minor, major;
        final String thisName, superName;
        final List<String> interfaces = new ArrayList<String>();
        final Map<String, Integer> fields = new HashMap<String, Integer>();
        final Map<String, Boolean> methods = new LinkedHashMap<String, Boolean>();
        ClassInfo(int minor, int major, String thisName, String superName) {
            this.minor = minor; this.major = major; this.thisName = thisName; this.superName = superName;
        }
        boolean hasPublicFinalIntField(String name) {
            Integer f = fields.get(name + ":I");
            return f != null && Modifier.isPublic(f.intValue()) && Modifier.isFinal(f.intValue());
        }
        boolean methodHasStackMap(String prefix) {
            for (Map.Entry<String, Boolean> e : methods.entrySet()) {
                if (e.getKey().startsWith(prefix + ":") && Boolean.TRUE.equals(e.getValue())) return true;
            }
            return false;
        }
    }

    private static ClassInfo parseClass(byte[] bytes) throws IOException {
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(bytes));
        eq(0xCAFEBABE, d.readInt(), "class magic");
        int minor = d.readUnsignedShort();
        int major = d.readUnsignedShort();
        int cpCount = d.readUnsignedShort();
        String[] utf8 = new String[cpCount];
        int[] clsName = new int[cpCount];
        for (int i = 1; i < cpCount; i++) {
            int tag = d.readUnsignedByte();
            switch (tag) {
                case 1: utf8[i] = d.readUTF(); break;
                case 3: case 4: d.readInt(); break;
                case 5: case 6: d.readLong(); i++; break;
                case 7: clsName[i] = d.readUnsignedShort(); break;
                case 8: case 16: d.readUnsignedShort(); break;
                case 9: case 10: case 11: case 12: case 18: d.readInt(); break;
                case 15: d.readUnsignedByte(); d.readUnsignedShort(); break;
                default: throw new IOException("unknown cp tag " + tag);
            }
        }
        d.readUnsignedShort(); // access
        String thisN = utf8[clsName[d.readUnsignedShort()]];
        int supI = d.readUnsignedShort();
        String supN = supI == 0 ? null : utf8[clsName[supI]];
        ClassInfo info = new ClassInfo(minor, major, thisN, supN);
        int ic = d.readUnsignedShort();
        for (int i = 0; i < ic; i++) info.interfaces.add(utf8[clsName[d.readUnsignedShort()]]);
        int fc = d.readUnsignedShort();
        for (int i = 0; i < fc; i++) {
            int af = d.readUnsignedShort();
            String fn = utf8[d.readUnsignedShort()];
            String fd = utf8[d.readUnsignedShort()];
            info.fields.put(fn + ":" + fd, Integer.valueOf(af));
            skipAttrs(d);
        }
        int mc = d.readUnsignedShort();
        for (int i = 0; i < mc; i++) {
            d.readUnsignedShort();
            String mn = utf8[d.readUnsignedShort()];
            String md = utf8[d.readUnsignedShort()];
            boolean hasSmt = false;
            int ac = d.readUnsignedShort();
            for (int a = 0; a < ac; a++) {
                String an = utf8[d.readUnsignedShort()];
                int al = d.readInt();
                if ("Code".equals(an)) {
                    d.readUnsignedShort(); d.readUnsignedShort();
                    int cl = d.readInt();
                    d.skipBytes(cl);
                    int el = d.readUnsignedShort();
                    d.skipBytes(el * 8);
                    int cac = d.readUnsignedShort();
                    for (int ca = 0; ca < cac; ca++) {
                        String can = utf8[d.readUnsignedShort()];
                        int cal = d.readInt();
                        if ("StackMapTable".equals(can)) hasSmt = true;
                        d.skipBytes(cal);
                    }
                } else {
                    d.skipBytes(al);
                }
            }
            info.methods.put(mn + ":" + md, Boolean.valueOf(hasSmt));
        }
        return info;
    }

    private static void skipAttrs(DataInputStream d) throws IOException {
        int ac = d.readUnsignedShort();
        for (int a = 0; a < ac; a++) {
            d.readUnsignedShort();
            d.skipBytes(d.readInt());
        }
    }

    private static final class Verifier24 {
        private final Object classFile;
        private final Method verifyMethod;
        private Verifier24(Object cf, Method vm) { this.classFile = cf; this.verifyMethod = vm; }

        static Verifier24 create() throws ReflectiveOperationException {
            Class<?> cfCls;
            try {
                cfCls = Class.forName("java.lang.classfile.ClassFile");
            } catch (ClassNotFoundException e) {
                String spec = System.getProperty("java.specification.version", "8");
                if (!spec.startsWith("1.") && Integer.parseInt(spec) >= 24) {
                    throw new IllegalStateException("JDK " + spec + " missing java.lang.classfile.ClassFile", e);
                }
                return null;
            }
            Class<?> chrCls = Class.forName("java.lang.classfile.ClassHierarchyResolver");
            Class<?> optCls = Class.forName("java.lang.classfile.ClassFile$Option");
            Class<?> chrOptCls = Class.forName("java.lang.classfile.ClassFile$ClassHierarchyResolverOption");
            Class<?> cdCls = Class.forName("java.lang.constant.ClassDesc");
            Method ofInt = cdCls.getMethod("ofInternalName", String.class);

            Object cdObj = ofInt.invoke(null, "java/lang/Object");
            Set<Object> ifaces = new HashSet<Object>();
            String[] ifaceNames = {
                "net/minecraft/world/WorldlyContainer", "net/minecraft/world/WorldlyContainerHolder",
                "net/minecraft/world/level/block/SimpleWaterloggedBlock", "net/minecraft/world/InteractionResult",
                "net/minecraft/world/level/BlockGetter", "net/minecraft/world/level/LevelAccessor",
                "brd", "bre", "dna", "dcc", "dcx", "akw", "rl", "ahl"
            };
            for (int i = 0; i < ifaceNames.length; i++) ifaces.add(ofInt.invoke(null, ifaceNames[i]));

            Map<Object, Object> supers = new HashMap<Object, Object>();
            String[] objs = {
                "net/minecraft/world/level/block/Block",
                "net/minecraft/world/level/block/state/BlockBehaviour$Properties",
                "net/minecraft/world/level/block/state/BlockState",
                "net/minecraft/core/BlockPos",
                "net/minecraft/world/level/Level",
                "net/minecraft/server/level/ServerLevel",
                "net/minecraft/world/phys/shapes/CollisionContext",
                "net/minecraft/world/phys/shapes/VoxelShape",
                "net/minecraft/world/level/block/state/StateDefinition$Builder",
                "net/minecraft/world/item/context/BlockPlaceContext",
                "net/minecraft/world/level/material/FluidState",
                "net/minecraft/core/Direction",
                "net/minecraft/world/entity/player/Player",
                "net/minecraft/world/entity/LivingEntity",
                "net/minecraft/world/item/ItemStack",
                "net/minecraft/world/InteractionHand",
                "net/minecraft/world/phys/BlockHitResult",
                "net/minecraft/world/item/Item",
                "net/minecraft/world/item/Item$Properties",
                "net/minecraft/world/item/context/UseOnContext",
                "dfy", "dtb$d", "dtc", "jd", "dcw", "aqu", "exh", "exv", "dtd$a", "cyd", "epe",
                "ji", "cmx", "btn", "cuq", "bqq", "ewy", "bqr", "bqt", "bqs",
                "cul", "cul$a", "cyf", "jm", "csf$a",
                "aji", "awt", "ahb", "azt", "aor", "yz", "add", "adb", "abd"
            };
            for (int i = 0; i < objs.length; i++) supers.put(ofInt.invoke(null, objs[i]), cdObj);
            supers.put(ofInt.invoke(null, "net/minecraft/world/item/BlockItem"), ofInt.invoke(null, "net/minecraft/world/item/Item"));
            supers.put(ofInt.invoke(null, "cso"), ofInt.invoke(null, "cul"));
            supers.put(ofInt.invoke(null, "csf"), ofInt.invoke(null, "cul"));
            supers.put(ofInt.invoke(null, "abh"), ofInt.invoke(null, "adb"));
            supers.put(ofInt.invoke(null, "abb"), ofInt.invoke(null, "adb"));

            Object def = chrCls.getMethod("defaultResolver").invoke(null);
            Object res = chrCls.getMethod("ofResourceParsing", ClassLoader.class)
                    .invoke(null, ProxyFactoryTest.class.getClassLoader());
            Object mcRes = chrCls.getMethod("of", Collection.class, Map.class).invoke(null, ifaces, supers);
            Method orElse = chrCls.getMethod("orElse", chrCls);
            Object combined = orElse.invoke(orElse.invoke(def, res), mcRes);
            Object opt = chrOptCls.getMethod("of", chrCls).invoke(null, combined);
            Object optArr = Array.newInstance(optCls, 1);
            Array.set(optArr, 0, opt);
            Object cf = cfCls.getMethod("of", optArr.getClass()).invoke(null, optArr);
            return new Verifier24(cf, cfCls.getMethod("verify", byte[].class));
        }

        @SuppressWarnings("unchecked")
        List<VerifyError> verify(byte[] bytes) throws ReflectiveOperationException {
            return (List<VerifyError>) verifyMethod.invoke(classFile, new Object[] { bytes });
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void eq(int expected, int actual, String msg) {
        if (expected != actual) throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        passed++;
    }

    private static void eq(long expected, long actual, String msg) {
        if (expected != actual) throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        passed++;
    }

    private static void eq(String expected, String actual, String msg) {
        if (!expected.equals(actual)) throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        passed++;
    }

    private static void approx(double expected, double actual, String msg) {
        if (Math.abs(expected - actual) > 1e-6) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
        passed++;
    }

    // -----------------------------------------------------------------------
    // Synthetic Minecraft base classes (26.1.2, 1.21.1, 1.7.10)
    // -----------------------------------------------------------------------

    public interface FakeStringRep { String getSerializedName(); }
    public static class FakeBlockProps {}
    public static class FakeProperty {
        public final String name; public final int kind;
        public FakeProperty(String name, int kind) { this.name = name; this.kind = kind; }
    }
    public static class FakeStateBuilder {
        final List<String> names = new ArrayList<String>();
        public FakeStateBuilder add(FakeProperty... props) {
            for (int i = 0; i < props.length; i++) names.add(props[i].name);
            return this;
        }
    }
    public static class FakeStateBuilder121 {
        final List<String> names = new ArrayList<String>();
        public FakeStateBuilder121 a(FakeProperty... props) {
            for (int i = 0; i < props.length; i++) names.add(props[i].name);
            return this;
        }
    }
    public static class FakeBlockState {
        public final Object block;
        public int facing;
        public boolean waterlogged;
        public FakeBlockState(Object block, int facing, boolean waterlogged) {
            this.block = block; this.facing = facing; this.waterlogged = waterlogged;
        }
        public FakeBlock121 b() { return block instanceof FakeBlock121 ? (FakeBlock121) block : null; }
    }
    public static class FakeBlockPos {
        public final int x, y, z;
        public FakeBlockPos(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
    }
    public static class FakeBlockGetter {}
    public static class FakeLevelAccessor {}
    public static class FakeLevel {}
    public static class FakeServerLevel {}
    public static class FakeCollisionContext {}
    public static class FakeVoxelShape {
        public final double[][] boxes;
        public FakeVoxelShape(double[][] boxes) { this.boxes = boxes; }
    }
    public static class FakePlaceContext {
        public final int nearestLook, horizontalLook;
        public final boolean inWater;
        public FakePlaceContext(int nearestLook, int horizontalLook, boolean inWater) {
            this.nearestLook = nearestLook; this.horizontalLook = horizontalLook; this.inWater = inWater;
        }
    }
    public static class FakeFluidState {
        public static final FakeFluidState EMPTY = new FakeFluidState("empty");
        public final String kind;
        public FakeFluidState(String kind) { this.kind = kind; }
    }
    public enum FakeDirection { DOWN, UP, NORTH, SOUTH, WEST, EAST; public int get3DDataValue() { return ordinal(); } public int d() { return ordinal(); } }
    public static class FakeLivingEntity {}
    public static class FakePlayer extends FakeLivingEntity {
        public final FakeItemStack held;
        public FakePlayer(FakeItemStack held) { this.held = held; }
        public FakeItemStack b(FakeInteractionHand h) { return held; }
        public FakeItemStack getItemInHand(FakeInteractionHand h) { return held; }
    }
    public static class FakeItemStack {
        public final long hash; public final int count;
        public FakeItemStack(long hash, int count) { this.hash = hash; this.count = count; }
    }
    public enum FakeInteractionHand { MAIN_HAND, OFF_HAND }
    public static class FakeBlockHitResult {}
    public enum FakeInteractionResult { SUCCESS, CONSUME, PASS, FAIL }
    public enum FakeItemInteractionResult { SUCCESS, CONSUME, PASS, FAIL }
    public static class FakeResultHolder121 {
        public final String kind; public final Object stack;
        public FakeResultHolder121(String kind, Object stack) { this.kind = kind; this.stack = stack; }
        public static FakeResultHolder121 a(Object s) { return new FakeResultHolder121("SUCCESS", s); }
        public static FakeResultHolder121 b(Object s) { return new FakeResultHolder121("CONSUME", s); }
    }
    public interface FakeSimpleWaterloggedBlock {}
    public interface FakeWorldlyContainer {
        int getContainerSize();
        boolean isEmpty();
        FakeItemStack getItem(int slot);
        FakeItemStack removeItem(int slot, int count);
        void setItem(int slot, FakeItemStack stack);
        void setChanged();
        int[] getSlotsForFace(FakeDirection d);
        boolean canPlaceItemThroughFace(int slot, FakeItemStack stack, FakeDirection d);
        boolean canTakeItemThroughFace(int slot, FakeItemStack stack, FakeDirection d);
    }
    public interface FakeWorldlyContainerHolder {
        FakeWorldlyContainer getContainer(FakeBlockState s, FakeLevelAccessor l, FakeBlockPos p);
    }
    public interface FakeWorldlyContainerHolder121 {
        FakeWorldlyContainer a(FakeBlockState s, FakeLevelAccessor l, FakeBlockPos p);
    }
    public static class FakeBlock {
        public final List<String> recordedProps;
        public boolean returnNullPlacement;
        @SuppressWarnings("this-escape")
        public FakeBlock(FakeBlockProps props) {
            FakeStateBuilder b = new FakeStateBuilder();
            createBlockStateDefinition(b);
            this.recordedProps = b.names;
        }
        protected void createBlockStateDefinition(FakeStateBuilder b) {}
        public FakeBlockState getStateForPlacement(FakePlaceContext ctx) {
            return returnNullPlacement ? null : new FakeBlockState(this, Msh2ShapeReader.FACE_NORTH, false);
        }
        protected FakeVoxelShape getShape(FakeBlockState s, FakeBlockGetter g, FakeBlockPos p, FakeCollisionContext c) { return null; }
        protected FakeVoxelShape getCollisionShape(FakeBlockState s, FakeBlockGetter g, FakeBlockPos p, FakeCollisionContext c) { return null; }
        protected boolean hasAnalogOutputSignal(FakeBlockState s) { return false; }
        protected int getAnalogOutputSignal(FakeBlockState s, FakeLevel l, FakeBlockPos p, FakeDirection d) { return 0; }
        protected FakeFluidState getFluidState(FakeBlockState s) { return FakeFluidState.EMPTY; }
        protected FakeInteractionResult useItemOn(FakeItemStack i, FakeBlockState s, FakeLevel l, FakeBlockPos p, FakePlayer pl, FakeInteractionHand h, FakeBlockHitResult hr) { return FakeInteractionResult.PASS; }
        protected FakeInteractionResult useWithoutItem(FakeBlockState s, FakeLevel l, FakeBlockPos p, FakePlayer pl, FakeBlockHitResult hr) { return FakeInteractionResult.PASS; }
        public void setPlacedBy(FakeLevel l, FakeBlockPos p, FakeBlockState s, FakeLivingEntity e, FakeItemStack i) {}
        protected void affectNeighborsAfterRemoval(FakeBlockState s, FakeServerLevel l, FakeBlockPos p, boolean m) {}
    }
    public static class FakeBlock121 {
        public final List<String> recordedProps;
        @SuppressWarnings("this-escape")
        public FakeBlock121(FakeBlockProps props) {
            FakeStateBuilder121 b = new FakeStateBuilder121();
            a(b);
            this.recordedProps = b.names;
        }
        protected void a(FakeStateBuilder121 b) {}
        public FakeBlockState a(FakePlaceContext ctx) { return new FakeBlockState(this, 2, false); }
        protected FakeVoxelShape a(FakeBlockState s, FakeBlockGetter g, FakeBlockPos p, FakeCollisionContext c) { return null; }
        protected FakeVoxelShape b(FakeBlockState s, FakeBlockGetter g, FakeBlockPos p, FakeCollisionContext c) { return null; }
        protected boolean c_(FakeBlockState s) { return false; }
        protected int a(FakeBlockState s, FakeLevel l, FakeBlockPos p) { return 0; }
        protected FakeFluidState b_(FakeBlockState s) { return FakeFluidState.EMPTY; }
        protected FakeItemInteractionResult a(FakeItemStack i, FakeBlockState s, FakeLevel l, FakeBlockPos p, FakePlayer pl, FakeInteractionHand h, FakeBlockHitResult hr) { return FakeItemInteractionResult.PASS; }
        protected FakeInteractionResult a(FakeBlockState s, FakeLevel l, FakeBlockPos p, FakePlayer pl, FakeBlockHitResult hr) { return FakeInteractionResult.PASS; }
        public void a(FakeLevel l, FakeBlockPos p, FakeBlockState s, FakeLivingEntity e, FakeItemStack i) {}
        protected void a(FakeBlockState s, FakeLevel l, FakeBlockPos p, FakeBlockState ns, boolean m) {}
    }
    public static class FakeMaterial17 {}
    public static class FakeAabb17 {
        public final double[] b;
        public FakeAabb17(double[] b) { this.b = b; }
        public static FakeAabb17 a(double x0, double y0, double z0, double x1, double y1, double z1) {
            return new FakeAabb17(new double[] { x0, y0, z0, x1, y1, z1 });
        }
    }
    public static class FakeTile17 {
        public int c, d, e;
        public void h() {}
    }
    public interface FakeTileProvider17 { FakeTile17 a(FakeLevel w, int meta); }
    public interface FakeSidedInv17 {
        int[] c(int side);
        boolean a(int slot, FakeItemStack s, int side);
        boolean b(int slot, FakeItemStack s, int side);
        int a();
        FakeItemStack a(int slot);
        FakeItemStack a(int slot, int cnt);
        FakeItemStack a_(int slot);
        void a(int slot, FakeItemStack s);
        String b();
        boolean k_();
        int d();
        void e();
        boolean a(FakePlayer p);
        void f();
        void l_();
        boolean b(int slot, FakeItemStack s);
    }
    public static class FakeBlock17 {
        public final boolean cachedOpaque;
        public final int cachedLightOpacity;
        public final boolean cachedNormal;
        public final int cachedRenderPass;
        @SuppressWarnings("this-escape")
        public FakeBlock17(FakeMaterial17 m) {
            boolean op = this.c();
            this.cachedOpaque = op;
            this.cachedLightOpacity = op ? 255 : 0;
            this.cachedNormal = this.d();
            this.cachedRenderPass = this.w();
        }
        public boolean c() { return true; }
        public boolean d() { return true; }
        public int w() { return 0; }
        public boolean M() { return false; }
        public int g(FakeLevel w, int x, int y, int z, int side) { return 0; }
        public int a(FakeLevel w, int x, int y, int z, int side, float hx, float hy, float hz, int meta) { return meta; }
        public void a(FakeBlockGetter w, int x, int y, int z) {}
        public FakeAabb17 a(FakeLevel w, int x, int y, int z) { return null; }
        public boolean a(FakeLevel w, int x, int y, int z, FakePlayer p, int side, float hx, float hy, float hz) { return false; }
        public void b(FakeLevel w, int x, int y, int z) {}
        public void a(FakeLevel w, int x, int y, int z, FakeBlock17 old, int meta) {}
    }
    public static class FakeItemProps {}
    public static class FakeUseOnContext {}
    public static class FakeSideLevel26 extends FakeLevel {
        private final boolean client;
        public FakeSideLevel26(boolean client) { this.client = client; }
        public boolean isClientSide() { return client; }
    }
    public static class FakeSideUseOnContext26 extends FakeUseOnContext {
        private final FakeLevel level;
        public FakeSideUseOnContext26(FakeLevel level) { this.level = level; }
        public FakeLevel getLevel() { return level; }
    }
    public static class FakeSideLevel121 extends FakeLevel {
        public final boolean B;
        public FakeSideLevel121(boolean client) { this.B = client; }
    }
    public static class FakeSideUseOnContext121 extends FakeUseOnContext {
        private final FakeLevel level;
        public FakeSideUseOnContext121(FakeLevel level) { this.level = level; }
        public FakeLevel q() { return level; }
    }
    public static class FakeSideLevel121Custom extends FakeLevel {
        public final boolean customClient;
        public FakeSideLevel121Custom(boolean client) { this.customClient = client; }
    }
    public static class FakeSideLevel121Cold extends FakeSideLevel121Custom {
        public FakeSideLevel121Cold(boolean client) { super(client); }
    }
    public static class FakeSideLevel121Gc extends FakeSideLevel121Custom {
        public FakeSideLevel121Gc(boolean client) { super(client); }
    }
    public static class FakeSideLevel121Dual extends FakeSideLevel121Custom {
        public final boolean altClient;
        public FakeSideLevel121Dual(boolean customClient, boolean altClient) {
            super(customClient);
            this.altClient = altClient;
        }
    }
    public static class FakeSideLevelMultiTag extends FakeLevel {
        public final boolean isRemote;
        public final boolean B;
        private final boolean clientMethod;
        public FakeSideLevelMultiTag(boolean isRemote, boolean field121, boolean clientMethod) {
            this.isRemote = isRemote;
            this.B = field121;
            this.clientMethod = clientMethod;
        }
        public boolean isClientSide() { return clientMethod; }
    }
    public static class FakeSideLevel121ShadowSub extends FakeSideLevel121Custom {
        public final boolean customClient;
        public FakeSideLevel121ShadowSub(boolean baseClient, boolean subClient) {
            super(baseClient);
            this.customClient = subClient;
        }
    }
    public static class FakeSideUseOnContext121Custom extends FakeUseOnContext {
        private final FakeLevel level;
        public FakeSideUseOnContext121Custom(FakeLevel level) { this.level = level; }
        public FakeLevel fetchWorld() { return level; }
    }
    public static class FakeSideWorld17 extends FakeLevel {
        public final boolean E;
        public FakeSideWorld17(boolean remote) { this.E = remote; }
    }
    public static class FakeSideWorld17Custom extends FakeLevel {
        public final boolean customRemote;
        public FakeSideWorld17Custom(boolean remote) { this.customRemote = remote; }
    }
    public static class FakeItem {
        public FakeItem(FakeItemProps p) {}
        public boolean isFoil(FakeItemStack s) { return false; }
        public boolean isBarVisible(FakeItemStack s) { return false; }
        public int getBarWidth(FakeItemStack s) { return -42; }
        public int getBarColor(FakeItemStack s) { return -99; }
        public float getDestroySpeed(FakeItemStack s, FakeBlockState st) { return 1.0f; }
        public FakeInteractionResult use(FakeLevel l, FakePlayer p, FakeInteractionHand h) { return FakeInteractionResult.PASS; }
        public FakeInteractionResult useOn(FakeUseOnContext c) { return FakeInteractionResult.PASS; }
    }
    public static class FakeHolder121 {}
    public static class FakeArmorType121 {}
    public static class FakeArmor121 {
        public FakeArmor121(FakeHolder121 h, FakeArmorType121 t, FakeItemProps p) {}
        public boolean d_(FakeItemStack s) { return false; }
        public boolean d(FakeItemStack s) { return false; }
        public int e(FakeItemStack s) { return 0; }
        public int f(FakeItemStack s) { return 0; }
        public float a(FakeItemStack s, FakeBlockState st) { return 1.0f; }
        public int g() { return 0; }
        public FakeResultHolder121 a(FakeLevel l, FakePlayer p, FakeInteractionHand h) { return new FakeResultHolder121("PASS", p.held); }
        public FakeInteractionResult a(FakeUseOnContext c) { return FakeInteractionResult.PASS; }
        public int k() { return 0; }
        public float l() { return 0f; }
    }
    public static class FakeItem17 {
        public int maxStack = 64, maxDamage = 0;
        public FakeItem17 e(int s) { this.maxStack = s; return this; }
        protected FakeItem17 f(int d) { this.maxDamage = d; return this; }
        public boolean e(FakeItemStack s) { return false; }
        public float a(FakeItemStack s, FakeBlock17 b) { return 1.0f; }
        public int c() { return 0; }
        public FakeItemStack a(FakeItemStack s, FakeLevel w, FakePlayer p) { return s; }
        public boolean a(FakeItemStack s, FakePlayer p, FakeLevel w, int x, int y, int z, int side, float hx, float hy, float hz) { return false; }
    }
    public static class FakeArmorMat17 {}
    public static class FakeArmor17 extends FakeItem17 {
        public FakeArmor17(FakeArmorMat17 m, int r, int t) {}
    }

    public static class FakeMappedBlockPos {
        private final int x;
        private final int y;
        private final int z;
        private final boolean explode;

        public FakeMappedBlockPos(int x, int y, int z, boolean explode) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.explode = explode;
        }

        public long packed() {
            if (explode) {
                throw new RuntimeException("asLong boom");
            }
            return UseOnTarget.packPos64(x, y, z);
        }

        public int cx() { return x; }
        public int cy() { return y; }
        public int cz() { return z; }
    }

    public static class FakeMappedDirection {
        private final int idx;
        public FakeMappedDirection(int idx) { this.idx = idx; }
        public int faceIdx() { return idx; }
    }

    public static class FakeMappedEntity extends FakeLivingEntity {
        private final boolean shift;
        public FakeMappedEntity(boolean shift) { this.shift = shift; }
        public boolean shiftDown() { return shift; }
    }

    public static class FakeMappedLiving extends FakeMappedEntity {
        private final FakeItemStack main;
        private final FakeItemStack off;

        public FakeMappedLiving(boolean shift, FakeItemStack main, FakeItemStack off) {
            super(shift);
            this.main = main;
            this.off = off;
        }

        public FakeItemStack mainStack() { return main; }
        public FakeItemStack offStack() { return off; }
    }

    public static class FakeMappedPlayer extends FakeMappedLiving {
        public FakeMappedPlayer(boolean shift, FakeItemStack main, FakeItemStack off) {
            super(shift, main, off);
        }
    }

    public static class FakeMappedUoc extends FakeUseOnContext {
        private final FakeMappedBlockPos pos;
        private final FakeMappedDirection face;
        private final FakeMappedPlayer player;
        private final FakeInteractionHand hand;
        private final FakeSideLevel121Custom level;
        private final FakeItemStack stack;
        private final boolean secondary;
        public int levelCalls;
        public int posCalls;

        public FakeMappedUoc(
                FakeMappedBlockPos pos,
                FakeMappedDirection face,
                FakeMappedPlayer player,
                FakeInteractionHand hand,
                FakeSideLevel121Custom level,
                FakeItemStack stack,
                boolean secondary) {
            this.pos = pos;
            this.face = face;
            this.player = player;
            this.hand = hand;
            this.level = level;
            this.stack = stack;
            this.secondary = secondary;
        }

        public FakeMappedBlockPos readPos() { posCalls++; return pos; }
        public FakeMappedBlockPos altPos() { return new FakeMappedBlockPos(100, -5, 200, false); }
        public String notAPos() { return "wrong"; }
        public FakeMappedDirection readFace() { return face; }
        public FakeMappedPlayer readPlayer() { return player; }
        public FakeInteractionHand readHand() { return hand; }
        public FakeSideLevel121Custom readLevel() { levelCalls++; return level; }
        public FakeItemStack directStack() { return stack; }
        public boolean secondaryUse() { return secondary; }
    }

    public static class FakeBlockPos26 {
        private final long packed;
        public FakeBlockPos26(int x, int y, int z) { this.packed = UseOnTarget.packPos64(x, y, z); }
        public long asLong() { return packed; }
    }

    public static class FakeBlockPos26Xyz {
        private final int x;
        private final int y;
        private final int z;
        public FakeBlockPos26Xyz(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
        public int getX() { return x; }
        public int getY() { return y; }
        public int getZ() { return z; }
    }

    public static class FakePlayer26Rich extends FakePlayer {
        private final boolean shift;
        private final FakeItemStack off;
        public FakePlayer26Rich(boolean shift, FakeItemStack main, FakeItemStack off) {
            super(main);
            this.shift = shift;
            this.off = off;
        }
        public boolean isShiftKeyDown() { return shift; }
        public FakeItemStack getMainHandItem() { return held; }
        public FakeItemStack getOffhandItem() { return off; }
    }

    public static class FakeUoc26Rich extends FakeUseOnContext {
        private final FakeBlockPos26 pos;
        private final FakeDirection face;
        private final FakePlayer26Rich player;
        private final FakeInteractionHand hand;
        private final FakeSideLevel26 level;
        private final FakeItemStack stack;
        private final boolean secondary;

        public FakeUoc26Rich(
                FakeBlockPos26 pos, FakeDirection face, FakePlayer26Rich player,
                FakeInteractionHand hand, FakeSideLevel26 level, FakeItemStack stack, boolean secondary) {
            this.pos = pos; this.face = face; this.player = player;
            this.hand = hand; this.level = level; this.stack = stack; this.secondary = secondary;
        }
        public FakeBlockPos26 getClickedPos() { return pos; }
        public FakeDirection getClickedFace() { return face; }
        public FakePlayer26Rich getPlayer() { return player; }
        public FakeInteractionHand getHand() { return hand; }
        public FakeSideLevel26 getLevel() { return level; }
        public FakeItemStack getItemInHand() { return stack; }
        public boolean isSecondaryUseActive() { return secondary; }
    }

    public static class FakeUoc26Minimal extends FakeUseOnContext {
        private final FakeBlockPos26Xyz pos;
        private final FakeDirection face;
        private final FakePlayer26Rich player;
        private final FakeInteractionHand hand;
        private final FakeSideLevel26 level;

        public FakeUoc26Minimal(
                FakeBlockPos26Xyz pos, FakeDirection face, FakePlayer26Rich player,
                FakeInteractionHand hand, FakeSideLevel26 level) {
            this.pos = pos; this.face = face; this.player = player; this.hand = hand; this.level = level;
        }
        public FakeBlockPos26Xyz getClickedPos() { return pos; }
        public FakeDirection getClickedFace() { return face; }
        public FakePlayer26Rich getPlayer() { return player; }
        public FakeInteractionHand getHand() { return hand; }
        public FakeSideLevel26 getLevel() { return level; }
    }

    public static class FakeEntity17 extends FakePlayer {
        private final boolean sneak;
        public FakeEntity17(boolean sneak) { super(null); this.sneak = sneak; }
        public boolean crouching() { return sneak; }
    }

    public interface FakeActorHolder {
        int actorId();
    }

    public static class FakeActorPlayer121 extends FakePlayer implements FakeActorHolder {
        private final int id;
        private final boolean shift;
        private final FakeItemStack main;
        private final FakeItemStack off;

        public FakeActorPlayer121(
                int id, boolean shift, FakeItemStack main, FakeItemStack off, FakeItemStack fallbackHeld) {
            super(fallbackHeld);
            this.id = id;
            this.shift = shift;
            this.main = main;
            this.off = off;
        }

        @Override public int actorId() { return id; }
        public boolean shiftDown() { return shift; }
        public FakeItemStack mainStack() { return main; }
        public FakeItemStack offStack() { return off; }
    }

    public static class FakeActorUoc121 extends FakeUseOnContext {
        private final FakeMappedBlockPos pos;
        private final FakeMappedDirection face;
        private final FakeActorPlayer121 player;
        private final FakeInteractionHand hand;
        private final FakeSideLevel121Custom level;

        public FakeActorUoc121(
                FakeMappedBlockPos pos, FakeMappedDirection face, FakeActorPlayer121 player,
                FakeInteractionHand hand, FakeSideLevel121Custom level) {
            this.pos = pos;
            this.face = face;
            this.player = player;
            this.hand = hand;
            this.level = level;
        }

        public FakeMappedBlockPos readPos() { return pos; }
        public FakeMappedDirection readFace() { return face; }
        public FakeActorPlayer121 readPlayer() { return player; }
        public FakeInteractionHand readHand() { return hand; }
        public FakeSideLevel121Custom readLevel() { return level; }
    }

    public static class FakeActorPlayer26 extends FakePlayer26Rich implements FakeActorHolder {
        private final int id;

        public FakeActorPlayer26(int id, boolean shift, FakeItemStack main, FakeItemStack off) {
            super(shift, main, off);
            this.id = id;
        }

        @Override public int actorId() { return id; }
    }

    public static class FakeActorEntity17 extends FakeEntity17 implements FakeActorHolder {
        private final int id;

        public FakeActorEntity17(int id, boolean sneak) {
            super(sneak);
            this.id = id;
        }

        @Override public int actorId() { return id; }
    }

    public static class FakeSideLevel121Method extends FakeLevel {
        private final boolean client;
        private final Runnable onCheck;

        public FakeSideLevel121Method(boolean client, Runnable onCheck) {
            this.client = client;
            this.onCheck = onCheck;
        }

        public boolean queryClientSide() {
            if (onCheck != null) {
                onCheck.run();
            }
            return client;
        }
    }

    private static final class FakeStackCodec implements StackCodec {
        @Override public Object emptyStack(int tag) { return new FakeItemStack(0L, 0); }
        @Override public Object toStack(Slot slot, int tag) { return new FakeItemStack(slot.resourceHash, (int) slot.amount); }
        @Override public long[] fromStack(Object stack, int tag) {
            if (!(stack instanceof FakeItemStack)) return null;
            FakeItemStack s = (FakeItemStack) stack;
            return s.count <= 0 ? null : new long[] { s.hash, 0L, s.count };
        }
    }

    private abstract static class StubDispatcher implements MarrowBridge.Dispatcher {
        @Override public int onHook(long hookBit) { return 0; }
        @Override public void onInit(Object mc, int versionTag) {}
        @Override public void onTick(Object mc, int versionTag) {}
        @Override public void onShutdown(Object mc) {}
        @Override public void onResize(Object target, int w, int h) {}
        @Override public void onFrameBegin(Object mc) {}
        @Override public void onFrameEnd(Object mc) {}
        @Override public void onWorldPost(Object target, Object mv, Object proj, int versionTag) {}
        @Override public void onHud(Object target, float partialTick, int versionTag) {}
        @Override public void onServerTick(Object server) {}
        @Override public void onPlayerJoin(Object player) {}
        @Override public void onPlayerLeave(Object player) {}
        @Override public void onNetC2S(Object packet) {}
    }

    // -----------------------------------------------------------------------
    // 21. HostNetPayloadBridge (1.21.1 ResourceLocation & 26.1.2 Identifier)
    // -----------------------------------------------------------------------

    public static final class NetLoc21 {
        private final String ns;
        private final String path;

        private NetLoc21(String ns, String path) {
            this.ns = ns;
            this.path = path;
        }

        public static NetLoc21 ofPair(String ns, String path) {
            return new NetLoc21(ns, path);
        }

        public String nsPart() { return ns; }
        public String pathPart() { return path; }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof NetLoc21)) return false;
            NetLoc21 other = (NetLoc21) o;
            return ns.equals(other.ns) && path.equals(other.path);
        }

        @Override
        public int hashCode() { return 31 * ns.hashCode() + path.hashCode(); }

        @Override
        public String toString() { return ns + ":" + path; }
    }

    public static final class NetType21 {
        private final NetLoc21 loc;

        public NetType21(NetLoc21 loc) { this.loc = loc; }
        public NetLoc21 loc() { return loc; }
    }

    public interface NetPayload21 {
        NetType21 kind();
    }

    public interface NetCodec21 {
        Object decode(Object buf);
        void encode(Object buf, Object value);
    }

    public static final class NetTypeAndCodec21 {
        public final NetType21 type;
        public final NetCodec21 codec;

        public NetTypeAndCodec21(NetType21 type, NetCodec21 codec) {
            this.type = type;
            this.codec = codec;
        }
    }

    public static class NetBuf21 {
        private byte[] buf = new byte[0];
        private int rpos;

        public int readableBytes() { return buf.length - rpos; }

        public NetBuf21 pull(byte[] dst) {
            System.arraycopy(buf, rpos, dst, 0, dst.length);
            rpos += dst.length;
            return this;
        }

        public NetBuf21 push(byte[] src) {
            buf = src.clone();
            rpos = 0;
            return this;
        }
    }

    public interface NetPacket21 {}

    public static final class NetClientbound21 implements NetPacket21 {
        private final NetPayload21 inner;

        public NetClientbound21(NetPayload21 inner) { this.inner = inner; }
        public NetPayload21 body() { return inner; }
    }

    public static final class NetServerbound21 implements NetPacket21 {
        private final NetPayload21 inner;

        public NetServerbound21(NetPayload21 inner) { this.inner = inner; }
        public NetPayload21 body() { return inner; }
    }

    public static final class NetForeignPayload21 implements NetPayload21 {
        private final NetType21 type;
        public NetForeignPayload21(NetType21 type) { this.type = type; }
        @Override public NetType21 kind() { return type; }
    }

    public static class NetServerCommon21 {
        final List<NetPacket21> sent = new ArrayList<NetPacket21>();
        public void emit(NetPacket21 pkt) { sent.add(pkt); }
    }

    public static final class NetServerGame21 extends NetServerCommon21 {}

    public static class NetClientCommon21 {
        final List<NetPacket21> sent = new ArrayList<NetPacket21>();
        public void transmit(NetPacket21 pkt) { sent.add(pkt); }
    }

    public static final class NetConn21 {
        final List<NetPacket21> sent = new ArrayList<NetPacket21>();
        public void writePkt(NetPacket21 pkt) { sent.add(pkt); }
    }

    public static final class NetThrowingServer21 extends NetServerCommon21 {
        private final RuntimeException runtimeErr;
        private final Error err;

        NetThrowingServer21(RuntimeException runtimeErr, Error err) {
            this.runtimeErr = runtimeErr;
            this.err = err;
        }

        @Override
        public void emit(NetPacket21 pkt) {
            if (runtimeErr != null) throw runtimeErr;
            throw err;
        }
    }

    public static final class NetUnmappedSender21 {
        public void send(NetPacket21 pkt) {
            throw new AssertionError("must not invoke unmapped send on 1.21.1");
        }
    }

    public static final class NetId26 {
        private final String ns;
        private final String path;

        private NetId26(String ns, String path) {
            this.ns = ns;
            this.path = path;
        }

        public static NetId26 fromNamespaceAndPath(String ns, String path) {
            return new NetId26(ns, path);
        }

        public String getNamespace() { return ns; }
        public String getPath() { return path; }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof NetId26)) return false;
            NetId26 other = (NetId26) o;
            return ns.equals(other.ns) && path.equals(other.path);
        }

        @Override
        public int hashCode() { return 31 * ns.hashCode() + path.hashCode(); }

        @Override
        public String toString() { return ns + ":" + path; }
    }

    public static final class NetType26 {
        private final NetId26 id;
        public NetType26(NetId26 id) { this.id = id; }
        public NetId26 id() { return id; }
    }

    public interface NetPayload26 {
        NetType26 type();
    }

    public interface NetCodec26 {
        Object decode(Object buf);
        void encode(Object buf, Object value);
    }

    public static final class NetBuf26 {
        private byte[] buf = new byte[0];
        private int rpos;

        public int readableBytes() { return buf.length - rpos; }

        public NetBuf26 readBytes(byte[] dst) {
            System.arraycopy(buf, rpos, dst, 0, dst.length);
            rpos += dst.length;
            return this;
        }

        public NetBuf26 writeBytes(byte[] src) {
            buf = src.clone();
            rpos = 0;
            return this;
        }
    }

    public interface NetPacket26 {}

    public static final class NetClientbound26 implements NetPacket26 {
        private final NetPayload26 payload;
        public NetClientbound26(NetPayload26 payload) { this.payload = payload; }
        public NetPayload26 payload() { return payload; }
    }

    public static final class NetServerbound26 implements NetPacket26 {
        private final NetPayload26 payload;
        public NetServerbound26(NetPayload26 payload) { this.payload = payload; }
        public NetPayload26 payload() { return payload; }
    }

    public static final class NetCustomSender26 {
        final List<NetPacket26> sent = new ArrayList<NetPacket26>();
        public void send(NetPacket26 pkt) { sent.add(pkt); }
    }

    private static final class NetDisposableLoader extends ClassLoader {
        private final String bufBinary;
        private final byte[] bufBytes;
        private final String listenerBinary;
        private final byte[] listenerBytes;

        NetDisposableLoader(ClassLoader parent, String bufInternal, String listenerInternal) {
            super(parent);
            this.bufBinary = bufInternal.replace('/', '.');
            this.bufBytes = buildBuf(bufInternal);
            this.listenerBinary = listenerInternal.replace('/', '.');
            this.listenerBytes = buildListener(listenerInternal);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (bufBinary.equals(name)) {
                return defineClass(name, bufBytes, 0, bufBytes.length);
            }
            if (listenerBinary.equals(name)) {
                return defineClass(name, listenerBytes, 0, listenerBytes.length);
            }
            throw new ClassNotFoundException(name);
        }

        private static byte[] buildBuf(String internal) {
            ClassWriter8 cw = new ClassWriter8(internal, internalName(NetBuf21.class), null,
                    ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
            cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "()V")
                    .aload(0).invokespecial(internalName(NetBuf21.class), "<init>", "()V").vreturn().finish();
            return cw.toByteArray();
        }

        private static byte[] buildListener(String internal) {
            ClassWriter8 cw = new ClassWriter8(internal, internalName(NetServerCommon21.class), null,
                    ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
            cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "()V")
                    .aload(0).invokespecial(internalName(NetServerCommon21.class), "<init>", "()V").vreturn().finish();
            return cw.toByteArray();
        }
    }

    private static List<MvEntry> buildNetEntries21(
            String bufInternal, boolean includeOptionalSenders, boolean includeTypeAndCodec) {
        String loc = internalName(NetLoc21.class);
        String typ = internalName(NetType21.class);
        String pay = internalName(NetPayload21.class);
        String cod = internalName(NetCodec21.class);
        String tac = internalName(NetTypeAndCodec21.class);
        String pkt = internalName(NetPacket21.class);
        String cb = internalName(NetClientbound21.class);
        String sb = internalName(NetServerbound21.class);
        String sc = internalName(NetServerCommon21.class);
        String cc = internalName(NetClientCommon21.class);
        String cn = internalName(NetConn21.class);

        String mLoc = "net/minecraft/resources/ResourceLocation";
        String mPay = "net/minecraft/network/protocol/common/custom/CustomPacketPayload";
        String mTyp = mPay + "$Type";
        String mTac = mPay + "$TypeAndCodec";
        String mCod = "net/minecraft/network/codec/StreamCodec";
        String mBuf = "net/minecraft/network/FriendlyByteBuf";
        String mPkt = "net/minecraft/network/protocol/Packet";
        String mCb = "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket";
        String mSb = "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket";
        String mSc = "net/minecraft/server/network/ServerCommonPacketListenerImpl";
        String mCc = "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl";
        String mCn = "net/minecraft/network/Connection";

        List<MvEntry> e = new ArrayList<MvEntry>();
        e.add(new MvEntry("C\t" + mLoc, loc, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mPay, pay, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mTyp, typ, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mCod, cod, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mBuf, bufInternal, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mPkt, pkt, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mCb, cb, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mSb, sb, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mSc, sc, "", SymbolTable.KIND_CLASS));

        e.add(new MvEntry("M\t" + mLoc + "\tfromNamespaceAndPath\t(Ljava/lang/String;Ljava/lang/String;)L" + mLoc + ";",
                "ofPair", "(Ljava/lang/String;Ljava/lang/String;)L" + loc + ";", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mLoc + "\tgetNamespace\t()Ljava/lang/String;",
                "nsPart", "()Ljava/lang/String;", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mLoc + "\tgetPath\t()Ljava/lang/String;",
                "pathPart", "()Ljava/lang/String;", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mPay + "\ttype\t()L" + mTyp + ";",
                "kind", "()L" + typ + ";", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mTyp + "\t<init>\t(L" + mLoc + ";)V",
                "<init>", "(L" + loc + ";)V", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mTyp + "\tid\t()L" + mLoc + ";",
                "loc", "()L" + loc + ";", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mCb + "\t<init>\t(L" + mPay + ";)V",
                "<init>", "(L" + pay + ";)V", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mCb + "\tpayload\t()L" + mPay + ";",
                "body", "()L" + pay + ";", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mSb + "\t<init>\t(L" + mPay + ";)V",
                "<init>", "(L" + pay + ";)V", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mSb + "\tpayload\t()L" + mPay + ";",
                "body", "()L" + pay + ";", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mBuf + "\treadBytes\t([B)L" + mBuf + ";",
                "pull", "([B)L" + internalName(NetBuf21.class) + ";", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mBuf + "\twriteBytes\t([B)L" + mBuf + ";",
                "push", "([B)L" + internalName(NetBuf21.class) + ";", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mSc + "\tsend\t(L" + mPkt + ";)V",
                "emit", "(L" + pkt + ";)V", SymbolTable.KIND_METHOD));

        if (includeOptionalSenders) {
            e.add(new MvEntry("C\t" + mCc, cc, "", SymbolTable.KIND_CLASS));
            e.add(new MvEntry("C\t" + mCn, cn, "", SymbolTable.KIND_CLASS));
            e.add(new MvEntry("M\t" + mCc + "\tsend\t(L" + mPkt + ";)V",
                    "transmit", "(L" + pkt + ";)V", SymbolTable.KIND_METHOD));
            e.add(new MvEntry("M\t" + mCn + "\tsend\t(L" + mPkt + ";)V",
                    "writePkt", "(L" + pkt + ";)V", SymbolTable.KIND_METHOD));
        }
        if (includeTypeAndCodec) {
            e.add(new MvEntry("C\t" + mTac, tac, "", SymbolTable.KIND_CLASS));
            e.add(new MvEntry("M\t" + mTac + "\t<init>\t(L" + mTyp + ";L" + mCod + ";)V",
                    "<init>", "(L" + typ + ";L" + cod + ";)V", SymbolTable.KIND_METHOD));
        }
        return e;
    }

    private static SymbolTable buildNetSymbols26(boolean includeIdGetters) throws IOException {
        String id = internalName(NetId26.class);
        String typ = internalName(NetType26.class);
        String pay = internalName(NetPayload26.class);
        String cod = internalName(NetCodec26.class);
        String buf = internalName(NetBuf26.class);
        String pkt = internalName(NetPacket26.class);
        String cb = internalName(NetClientbound26.class);
        String sb = internalName(NetServerbound26.class);

        String mId = "net/minecraft/resources/Identifier";
        String mPay = "net/minecraft/network/protocol/common/custom/CustomPacketPayload";
        String mTyp = mPay + "$Type";
        String mCod = "net/minecraft/network/codec/StreamCodec";
        String mBuf = "net/minecraft/network/FriendlyByteBuf";
        String mPkt = "net/minecraft/network/protocol/Packet";
        String mCb = "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket";
        String mSb = "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket";

        List<MvEntry> e = new ArrayList<MvEntry>();
        e.add(new MvEntry("C\t" + mId, id, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mPay, pay, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mTyp, typ, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mCod, cod, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mBuf, buf, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mPkt, pkt, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mCb, cb, "", SymbolTable.KIND_CLASS));
        e.add(new MvEntry("C\t" + mSb, sb, "", SymbolTable.KIND_CLASS));

        e.add(new MvEntry("M\t" + mId + "\tfromNamespaceAndPath\t(Ljava/lang/String;Ljava/lang/String;)L" + mId + ";",
                "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)L" + id + ";", SymbolTable.KIND_METHOD));
        if (includeIdGetters) {
            e.add(new MvEntry("M\t" + mId + "\tgetNamespace\t()Ljava/lang/String;",
                    "getNamespace", "()Ljava/lang/String;", SymbolTable.KIND_METHOD));
            e.add(new MvEntry("M\t" + mId + "\tgetPath\t()Ljava/lang/String;",
                    "getPath", "()Ljava/lang/String;", SymbolTable.KIND_METHOD));
        }
        e.add(new MvEntry("M\t" + mPay + "\ttype\t()L" + mTyp + ";",
                "type", "()L" + typ + ";", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mTyp + "\t<init>\t(L" + mId + ";)V",
                "<init>", "(L" + id + ";)V", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mTyp + "\tid\t()L" + mId + ";",
                "id", "()L" + id + ";", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mCb + "\t<init>\t(L" + mPay + ";)V",
                "<init>", "(L" + pay + ";)V", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mCb + "\tpayload\t()L" + mPay + ";",
                "payload", "()L" + pay + ";", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mSb + "\t<init>\t(L" + mPay + ";)V",
                "<init>", "(L" + pay + ";)V", SymbolTable.KIND_METHOD));
        e.add(new MvEntry("M\t" + mSb + "\tpayload\t()L" + mPay + ";",
                "payload", "()L" + pay + ";", SymbolTable.KIND_METHOD));
        return SymbolTable.parse(SyntheticMvmap.encode(MC_26_1_2, e));
    }

    private static boolean diagContains(HostDiagRing diag, String code) {
        for (HostDiagRing.Entry entry : diag.snapshot()) {
            if (code.equals(entry.code())) {
                return true;
            }
        }
        return false;
    }

    private static void testHostNetPayloadBridge() throws Exception {
        ClassLoader cl = ProxyFactoryTest.class.getClassLoader();
        eq(256, HostNetPayloadBridge.MAX_CHANNELS, "MAX_CHANNELS is 256");
        eq(130_800, HostNetPayloadBridge.MAX_PAYLOAD_BYTES, "MAX_PAYLOAD_BYTES matches MarrowPayloadFactory");

        List<MvEntry> full21 = buildNetEntries21(internalName(NetBuf21.class), true, true);
        SymbolTable sym21 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, full21));
        SymbolTable sym21Min = SymbolTable.parse(
                SyntheticMvmap.encode(MC_1_21_1, buildNetEntries21(internalName(NetBuf21.class), false, false)));
        SymbolTable sym26 = buildNetSymbols26(true);
        SymbolTable sym26ToStr = buildNetSymbols26(false);

        MarrowPayloadFactory.clearForTest(NetType21.class, NetBuf21.class, NetType26.class, NetBuf26.class);
        try {
            // 1. bind() fail-closed on 1.7.10, unsupported versions, null symbols, missing symbols.
            HostDiagRing diag = new HostDiagRing();
            check(HostNetPayloadBridge.bind(MC_1_7_10, sym21, cl, diag) == null,
                    "bind returns null on 1.7.10");
            check(diagContains(diag, HostNetPayloadBridge.DIAG_UNSUPPORTED_VERSION),
                    "1.7.10 bind logs DIAG_UNSUPPORTED_VERSION");
            check(HostNetPayloadBridge.bind(11202, sym21, cl, diag) == null,
                    "bind returns null on unsupported 1.12.2");
            check(HostNetPayloadBridge.bind(-1, sym21, cl, diag) == null,
                    "bind returns null on negative version");
            check(HostNetPayloadBridge.bind(MC_1_21_1, null, cl, diag) == null,
                    "bind returns null on null SymbolTable");
            check(HostNetPayloadBridge.bind(MC_26_1_2, SymbolTable.identity(MC_26_1_2), cl, diag) == null,
                    "bind returns null when 26.1.2 identity classes are absent");

            String[] requiredKeys = {
                "C\tnet/minecraft/resources/ResourceLocation",
                "C\tnet/minecraft/network/protocol/common/custom/CustomPacketPayload$Type",
                "C\tnet/minecraft/network/protocol/Packet",
                "C\tnet/minecraft/network/protocol/common/ClientboundCustomPayloadPacket",
                "C\tnet/minecraft/network/protocol/common/ServerboundCustomPayloadPacket",
                "C\tnet/minecraft/network/codec/StreamCodec",
                "C\tnet/minecraft/network/FriendlyByteBuf",
                "M\tnet/minecraft/resources/ResourceLocation\tfromNamespaceAndPath\t"
                        + "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;",
                "M\tnet/minecraft/network/protocol/common/ServerboundCustomPayloadPacket\tpayload\t"
                        + "()Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;"
            };
            for (int i = 0; i < requiredKeys.length; i++) {
                String drop = requiredKeys[i];
                List<MvEntry> trimmed = new ArrayList<MvEntry>();
                for (MvEntry entry : full21) {
                    if (!drop.equals(entry.key)) {
                        trimmed.add(entry);
                    }
                }
                HostDiagRing missDiag = new HostDiagRing();
                SymbolTable partial = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, trimmed));
                check(HostNetPayloadBridge.bind(MC_1_21_1, partial, cl, missDiag) == null,
                        "bind fails closed when missing " + drop);
                check(diagContains(missDiag, HostNetPayloadBridge.DIAG_BIND_MISSING),
                        "missing symbol logs DIAG_BIND_MISSING for " + drop);
            }

            // 2. Bind succeeds with null diag and with minimal (server-only) send mappings.
            HostNetPayloadBridge b21 = HostNetPayloadBridge.bind(MC_1_21_1, sym21, cl, diag);
            check(b21 != null, "1.21.1 bind succeeds");
            eq(MC_1_21_1, b21.mcVersion(), "1.21.1 mcVersion");
            check(b21.isBoundToLoader(cl), "1.21.1 loader matches");

            HostNetPayloadBridge b21Min = HostNetPayloadBridge.bind(MC_1_21_1, sym21Min, cl, null);
            check(b21Min != null, "1.21.1 minimal bind succeeds with null diag");
            check(b21Min.createTypeAndCodec("marrow:raw") == null,
                    "createTypeAndCodec returns null when TypeAndCodec is unmapped");

            HostNetPayloadBridge b26 = HostNetPayloadBridge.bind(MC_26_1_2, sym26, cl, diag);
            check(b26 != null, "26.1.2 bind succeeds");
            eq(MC_26_1_2, b26.mcVersion(), "26.1.2 mcVersion");

            HostNetPayloadBridge b26Str = HostNetPayloadBridge.bind(MC_26_1_2, sym26ToStr, cl, diag);
            check(b26Str != null, "26.1.2 bind succeeds without getNamespace/getPath");

            // 3. Strict namespace:path validation and Type caching.
            String[] badChannels = {
                null, "", "marrow", "marrow:", ":raw", "marrow:a:b", "Marrow:raw",
                "marrow:Raw", "marrow/sub:raw", "marrow:raw space", "marrow:raw\\x",
                "marrow:raw\n", "marrow:raw\u00e9", " marrow:raw"
            };
            Map<Object, Object> codecMap = new HashMap<Object, Object>();
            for (int i = 0; i < badChannels.length; i++) {
                String bad = badChannels[i];
                check(!HostNetPayloadBridge.isValidChannelId(bad), "invalid channel rejected: " + bad);
                check(b21.getOrCreatePayloadType(bad) == null, "1.21.1 type null for bad channel: " + bad);
                check(b21.createStreamCodec(bad) == null, "1.21.1 codec null for bad channel: " + bad);
                check(b21.wrapClientboundPacket(bad, new byte[1]) == null, "1.21.1 cb null for bad channel: " + bad);
                check(b21.wrapServerboundPacket(bad, new byte[1]) == null, "1.21.1 sb null for bad channel: " + bad);
                check(!b21.registerCodecIntoMap(codecMap, bad), "1.21.1 map reject bad channel: " + bad);
                check(b26.getOrCreatePayloadType(bad) == null, "26.1.2 type null for bad channel: " + bad);
            }
            // Null/oversized payload must not consume a channel cache slot.
            check(b21.wrapClientboundPacket("marrow:unused_null", null) == null, "null cb data rejected");
            check(b21.wrapServerboundPacket("marrow:unused_big", new byte[130_801]) == null, "130801 B sb rejected");
            check(b21.wrapClientboundPacket("marrow:unused_big2", new byte[130_801]) == null, "130801 B cb rejected");
            check(!b21.registerCodecIntoMap(null, "marrow:unused_map"), "null map rejected");
            eq(0, b21.cachedChannelCount(), "rejected channels/payloads do not consume cache slots");

            String[] goodChannels = { "marrow:raw", "marrow:a/b/c", "mod_1.2-beta:path_0-9.x/y", "a:b" };
            for (int i = 0; i < goodChannels.length; i++) {
                String good = goodChannels[i];
                check(HostNetPayloadBridge.isValidChannelId(good), "valid channel accepted: " + good);
                Object t21a = b21.getOrCreatePayloadType(good);
                Object t21b = b21.getOrCreatePayloadType(good);
                check(t21a instanceof NetType21 && t21a == t21b, "1.21.1 Type cached by identity: " + good);
                Object t26a = b26.getOrCreatePayloadType(good);
                Object t26b = b26.getOrCreatePayloadType(good);
                check(t26a instanceof NetType26 && t26a == t26b, "26.1.2 Type cached by identity: " + good);
            }
            eq(goodChannels.length, b21.cachedChannelCount(), "1.21.1 cached count matches unique channels");

            // 4. StreamCodec, TypeAndCodec, and registerCodecIntoMap (mutable vs unmodifiable).
            Object tacObj = b21.createTypeAndCodec("marrow:raw");
            check(tacObj instanceof NetTypeAndCodec21, "createTypeAndCodec returns mapped TypeAndCodec");
            NetTypeAndCodec21 tac = (NetTypeAndCodec21) tacObj;
            check(tac.type == b21.getOrCreatePayloadType("marrow:raw"), "TypeAndCodec shares cached Type");
            check(tac.codec != null, "TypeAndCodec holds generated StreamCodec");

            check(b21.registerCodecIntoMap(codecMap, "marrow:raw"), "registerCodecIntoMap succeeds on mutable map");
            NetLoc21 expectedKey = NetLoc21.ofPair("marrow", "raw");
            check(codecMap.get(expectedKey) instanceof NetCodec21, "codec map keyed by ResourceLocation");
            Map<Object, Object> frozen = Collections.unmodifiableMap(new HashMap<Object, Object>());
            HostDiagRing mapDiag = new HostDiagRing();
            HostNetPayloadBridge b21Map = HostNetPayloadBridge.bind(MC_1_21_1, sym21, cl, mapDiag);
            check(!b21Map.registerCodecIntoMap(frozen, "marrow:raw"),
                    "registerCodecIntoMap returns false on unmodifiable map");
            check(diagContains(mapDiag, HostNetPayloadBridge.DIAG_CODEC_MAP_FAIL),
                    "unmodifiable map logs DIAG_CODEC_MAP_FAIL");

            // 5. Byte-exact wrap/unwrap round-trip (0 B, sample, 130,800 B) + immutability + codec wire round-trip.
            byte[] empty = new byte[0];
            byte[] sample = new byte[256];
            for (int i = 0; i < sample.length; i++) {
                sample[i] = (byte) (i ^ 0x5A);
            }
            byte[] maxBuf = new byte[HostNetPayloadBridge.MAX_PAYLOAD_BYTES];
            for (int i = 0; i < maxBuf.length; i++) {
                maxBuf[i] = (byte) ((i * 31 + 17) & 0xFF);
            }
            byte[][] cases = { empty, sample, maxBuf };
            for (int i = 0; i < cases.length; i++) {
                byte[] src = cases[i].clone();
                Object cb21 = b21.wrapClientboundPacket("marrow:a/b/c", src);
                Object sb21 = b21.wrapServerboundPacket("marrow:a/b/c", src);
                Object cb26 = b26.wrapClientboundPacket("marrow:a/b/c", src);
                Object sb26 = b26.wrapServerboundPacket("marrow:a/b/c", src);
                if (src.length > 0) {
                    src[0] ^= (byte) 0xFF;
                    src[src.length - 1] ^= (byte) 0xFF;
                }
                assertDecodedEquals(b21.unwrapPacket(cb21), "marrow:a/b/c", cases[i], "1.21.1 cb len=" + cases[i].length);
                assertDecodedEquals(b21.unwrapPacket(sb21), "marrow:a/b/c", cases[i], "1.21.1 sb len=" + cases[i].length);
                assertDecodedEquals(b26.unwrapPacket(cb26), "marrow:a/b/c", cases[i], "26.1.2 cb len=" + cases[i].length);
                assertDecodedEquals(b26.unwrapPacket(sb26), "marrow:a/b/c", cases[i], "26.1.2 sb len=" + cases[i].length);
            }

            // toString() fallback when getNamespace/getPath are unmapped (1.21.1 non-identity) and 26.1.2 identity.
            List<MvEntry> noIdGetters21 = new ArrayList<MvEntry>();
            for (MvEntry entry : full21) {
                if (!entry.key.contains("\tgetNamespace\t") && !entry.key.contains("\tgetPath\t")) {
                    noIdGetters21.add(entry);
                }
            }
            HostNetPayloadBridge b21Str = HostNetPayloadBridge.bind(
                    MC_1_21_1, SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, noIdGetters21)), cl, diag);
            check(b21Str != null, "1.21.1 bind succeeds without getNamespace/getPath");
            Object sb21StrPkt = b21Str.wrapServerboundPacket("mod_1.2-beta:path_0-9.x/y", sample);
            assertDecodedEquals(b21Str.unwrapPacket(sb21StrPkt), "mod_1.2-beta:path_0-9.x/y", sample, "1.21.1 toString");
            Object sb26StrPkt = b26Str.wrapServerboundPacket("mod_1.2-beta:path_0-9.x/y", sample);
            assertDecodedEquals(b26Str.unwrapPacket(sb26StrPkt), "mod_1.2-beta:path_0-9.x/y", sample, "26.1.2 identity");

            // StreamCodec encode/decode round-trip into unwrapPacket.
            NetCodec21 wireCodec21 = (NetCodec21) b21.createStreamCodec("marrow:raw");
            NetClientbound21 wrapped21 = (NetClientbound21) b21.wrapClientboundPacket("marrow:raw", maxBuf);
            NetBuf21 wireBuf21 = new NetBuf21();
            wireCodec21.encode(wireBuf21, wrapped21.body());
            eq(maxBuf.length, wireBuf21.readableBytes(), "encoded 130,800 B payload size");
            NetPayload21 decodedPay21 = (NetPayload21) wireCodec21.decode(wireBuf21);
            assertDecodedEquals(b21.unwrapPacket(new NetServerbound21(decodedPay21)),
                    "marrow:raw", maxBuf, "1.21.1 codec wire round-trip");

            NetCodec26 wireCodec26 = (NetCodec26) b26.createStreamCodec("marrow:raw");
            NetServerbound26 wrapped26 = (NetServerbound26) b26.wrapServerboundPacket("marrow:raw", sample);
            NetBuf26 wireBuf26 = new NetBuf26();
            wireCodec26.encode(wireBuf26, wrapped26.payload());
            NetPayload26 decodedPay26 = (NetPayload26) wireCodec26.decode(wireBuf26);
            assertDecodedEquals(b26.unwrapPacket(new NetClientbound26(decodedPay26)),
                    "marrow:raw", sample, "26.1.2 codec wire round-trip");

            // 6. DecodedPayload immutability and equals/hashCode/validation.
            DecodedPayload dp1 = new DecodedPayload("marrow:raw", sample);
            byte[] view = dp1.data();
            view[0] ^= (byte) 0xFF;
            check(Arrays.equals(sample, dp1.data()), "DecodedPayload.data() returns defensive copy");
            eq(sample.length, dp1.length(), "DecodedPayload.length()");
            DecodedPayload dp2 = new DecodedPayload("marrow:raw", sample.clone());
            check(dp1.equals(dp2) && dp1.hashCode() == dp2.hashCode(), "DecodedPayload value equality");
            check(dp1.toString().contains("marrow:raw"), "DecodedPayload.toString includes channel");
            boolean dpRejected = false;
            try { new DecodedPayload(null, empty); } catch (IllegalArgumentException ex) { dpRejected = true; }
            check(dpRejected, "DecodedPayload rejects null channel");
            dpRejected = false;
            try { new DecodedPayload("marrow:raw", null); } catch (IllegalArgumentException ex) { dpRejected = true; }
            check(dpRejected, "DecodedPayload rejects null data");
            dpRejected = false;
            try { new DecodedPayload("marrow:raw", new byte[130_801]); } catch (IllegalArgumentException ex) { dpRejected = true; }
            check(dpRejected, "DecodedPayload rejects oversized data");

            // 7. Non-Marrow / unknown / null packets unwrap to null without warning spam.
            HostDiagRing unwrapDiag = new HostDiagRing();
            HostNetPayloadBridge b21Unwrap = HostNetPayloadBridge.bind(MC_1_21_1, sym21, cl, unwrapDiag);
            check(b21Unwrap.unwrapPacket(null) == null, "unwrap null -> null");
            check(b21Unwrap.unwrapPacket("not-a-packet") == null, "unwrap unrelated -> null");
            check(b21Unwrap.unwrapPacket(new NetClientbound21(null)) == null, "unwrap null inner -> null");
            check(b21Unwrap.unwrapPacket(new NetServerbound21(
                    new NetForeignPayload21(new NetType21(expectedKey)))) == null,
                    "unwrap foreign CustomPacketPayload -> null");
            check(b21Unwrap.unwrapPacket(wrapped26) == null, "unwrap cross-version packet -> null");
            eq(0, unwrapDiag.size(), "normal non-Marrow unwrap emits no diagnostics");

            // 8. MAX_CHANNELS = 256 cap.
            HostDiagRing capDiag = new HostDiagRing();
            HostNetPayloadBridge capBridge = HostNetPayloadBridge.bind(MC_1_21_1, sym21, cl, capDiag);
            Object firstType = null;
            Object lastType = null;
            for (int i = 0; i < HostNetPayloadBridge.MAX_CHANNELS; i++) {
                Object t = capBridge.getOrCreatePayloadType("marrow:ch_" + i);
                check(t != null, "channel " + i + " accepted within cap");
                if (i == 0) firstType = t;
                if (i == HostNetPayloadBridge.MAX_CHANNELS - 1) lastType = t;
            }
            eq(256, capBridge.cachedChannelCount(), "cache filled to 256");
            check(capBridge.getOrCreatePayloadType("marrow:ch_256") == null, "257th channel rejected");
            check(capBridge.createStreamCodec("marrow:ch_256") == null, "257th codec rejected");
            check(capBridge.wrapClientboundPacket("marrow:ch_256", empty) == null, "257th cb rejected");
            check(capBridge.wrapServerboundPacket("marrow:ch_256", empty) == null, "257th sb rejected");
            check(!capBridge.registerCodecIntoMap(codecMap, "marrow:ch_256"), "257th map insert rejected");
            check(diagContains(capDiag, HostNetPayloadBridge.DIAG_CHANNEL_LIMIT),
                    "257th channel logs DIAG_CHANNEL_LIMIT");
            eq(256, capBridge.cachedChannelCount(), "cache stays at 256 after rejection");
            check(capBridge.getOrCreatePayloadType("marrow:ch_0") == firstType,
                    "existing ch_0 still returned at cap");
            check(capBridge.getOrCreatePayloadType("marrow:ch_255") == lastType,
                    "existing ch_255 still returned at cap");
            check(capBridge.wrapClientboundPacket("marrow:ch_255", sample) != null,
                    "existing ch_255 still wraps at cap");

            // 9. sendPacket: normal, cached repeat, null/wrong-type, throwing, non-VM Error, VMError, 1.21.1 vs 26.1.2.
            NetServerGame21 srvListener = new NetServerGame21();
            NetClientCommon21 cliListener = new NetClientCommon21();
            NetConn21 conn = new NetConn21();
            check(!b21.sendPacket(null, wrapped21), "sendPacket null listener -> false");
            check(!b21.sendPacket(srvListener, null), "sendPacket null packet -> false");
            check(!b21.sendPacket(srvListener, "not-a-packet"), "sendPacket non-Packet -> false");
            check(b21.sendPacket(srvListener, wrapped21), "sendPacket ServerGameListener #1");
            check(b21.sendPacket(srvListener, wrapped21), "sendPacket ServerGameListener #2 (cached)");
            eq(2, srvListener.sent.size(), "ServerGameListener received 2 packets");
            check(b21.sendPacket(cliListener, wrapped21), "sendPacket ClientCommonListener");
            eq(1, cliListener.sent.size(), "ClientCommonListener received 1 packet");
            check(b21.sendPacket(conn, wrapped21), "sendPacket Connection");
            eq(1, conn.sent.size(), "Connection received 1 packet");
            check(!b21.sendPacket(new NetUnmappedSender21(), wrapped21),
                    "1.21.1 rejects unmapped listener even with send(Packet)");
            check(!b21Min.sendPacket(conn, wrapped21),
                    "minimal 1.21.1 bridge rejects unmapped Connection.send");
            check(b21Min.sendPacket(srvListener, wrapped21),
                    "minimal 1.21.1 bridge still sends via mapped ServerCommonPacketListenerImpl");

            HostDiagRing sendDiag = new HostDiagRing();
            HostNetPayloadBridge b21Send = HostNetPayloadBridge.bind(MC_1_21_1, sym21, cl, sendDiag);
            check(!b21Send.sendPacket(new NetThrowingServer21(new IllegalStateException("boom"), null), wrapped21),
                    "throwing RuntimeException listener returns false");
            check(!b21Send.sendPacket(new NetThrowingServer21(null, new AssertionError("non-vm")), wrapped21),
                    "throwing non-VM Error listener returns false");
            check(diagContains(sendDiag, HostNetPayloadBridge.DIAG_SEND_FAIL),
                    "throwing listener logs DIAG_SEND_FAIL");

            VirtualMachineError vmErr = new VirtualMachineError("synthetic-oom") {
                private static final long serialVersionUID = 1L;
            };
            boolean vmPropagated = false;
            try {
                b21Send.sendPacket(new NetThrowingServer21(null, vmErr), wrapped21);
            } catch (VirtualMachineError caught) {
                vmPropagated = (caught == vmErr);
            }
            check(vmPropagated, "VirtualMachineError propagates out of sendPacket");

            // 26.1.2 identity mode discovers public send(Packet) on unmapped concrete sender and caches it.
            NetCustomSender26 sender26 = new NetCustomSender26();
            check(b26.sendPacket(sender26, wrapped26), "26.1.2 identity send #1");
            check(b26.sendPacket(sender26, wrapped26), "26.1.2 identity send #2");
            eq(2, sender26.sent.size(), "26.1.2 sender received 2 packets");

            // 10. ClassLoader isolation: retired child ClassLoader and bridge remain GC-collectible.
            WeakReference<?>[] refs = exerciseDisposableNetBridge(cl);
            for (int i = 0; i < 120; i++) {
                if (refs[0].get() == null && refs[1].get() == null) {
                    break;
                }
                gcKeepAlive = new byte[64 * 1024];
                gcKeepAlive = null;
                System.gc();
                LockSupport.parkNanos(10_000_000L);
            }
            check(refs[0].get() == null, "retired HostNetPayloadBridge collected");
            check(refs[1].get() == null, "retired child ClassLoader collected");
        } finally {
            MarrowPayloadFactory.clearForTest(NetType21.class, NetBuf21.class, NetType26.class, NetBuf26.class);
        }
    }

    private static WeakReference<?>[] exerciseDisposableNetBridge(ClassLoader parent) throws Exception {
        String bufInternal = "com/marrow/test/DisposableNetBuf21";
        String listenerInternal = "com/marrow/test/DisposableNetListener21";
        NetDisposableLoader loader = new NetDisposableLoader(parent, bufInternal, listenerInternal);
        SymbolTable sym = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, buildNetEntries21(bufInternal, false, false)));
        HostNetPayloadBridge bridge = HostNetPayloadBridge.bind(MC_1_21_1, sym, loader, null);
        check(bridge != null, "disposable child bridge bound");
        check(bridge.isBoundToLoader(loader), "disposable child bridge matches loader");
        Object pkt = bridge.wrapClientboundPacket("marrow:gc", new byte[] { 7, 8, 9 });
        Class<?> listenerCls = loader.loadClass(listenerInternal.replace('/', '.'));
        Object listener = listenerCls.getConstructor().newInstance();
        check(bridge.sendPacket(listener, pkt), "disposable child listener send succeeds");
        assertDecodedEquals(bridge.unwrapPacket(pkt), "marrow:gc", new byte[] { 7, 8, 9 }, "disposable unwrap");
        return new WeakReference<?>[] {
            new WeakReference<HostNetPayloadBridge>(bridge),
            new WeakReference<ClassLoader>(loader)
        };
    }

    private static void assertDecodedEquals(
            DecodedPayload decoded, String expectedChannel, byte[] expectedBytes, String label) {
        check(decoded != null, label + ": decoded must not be null");
        eq(expectedChannel, decoded.channelId(), label + ": channelId");
        byte[] actual = decoded.data();
        check(Arrays.equals(expectedBytes, actual), label + ": payload bytes exact");
        if (actual.length > 0) {
            actual[0] ^= (byte) 0xAA;
            check(Arrays.equals(expectedBytes, decoded.data()), label + ": decoded data immutable");
        }
    }

    // -----------------------------------------------------------------------
    // 22. VanillaRegistryCatalog read-only block lookup helpers
    // -----------------------------------------------------------------------

    public static final class VrcBlock17 {
        public static final VrcBlockReg17 REG = new VrcBlockReg17();
        public final String name;
        public VrcBlock17(String name) { this.name = name; }
    }

    public static final class VrcBlockReg17 {
        private final Map<String, VrcBlock17> byName = new LinkedHashMap<String, VrcBlock17>();
        private final Map<Object, Integer> byObj = new LinkedHashMap<Object, Integer>();

        void put(int id, String name, VrcBlock17 blk) {
            String key = name.indexOf(':') < 0 ? ("minecraft:" + name) : name;
            byName.put(key, blk);
            byObj.put(blk, Integer.valueOf(id));
        }

        public boolean hasKey(String k) {
            String key = k.indexOf(':') < 0 ? ("minecraft:" + k) : k;
            return byName.containsKey(key);
        }

        public Object lookup(String k) {
            String key = k.indexOf(':') < 0 ? ("minecraft:" + k) : k;
            return byName.get(key);
        }

        public int idOf(Object obj) {
            Integer v = byObj.get(obj);
            return v != null ? v.intValue() : -1;
        }
    }

    public static final class VrcBuiltIn21 {
        public static final VrcDefaultedReg21 BLOCKS = new VrcDefaultedReg21();
    }

    public static final class VrcDefaultedReg21 {
        final Object air = "block_air_21";
        final Object stone = "block_stone_21";

        public boolean has(NetLoc21 id) {
            return NetLoc21.ofPair("minecraft", "air").equals(id)
                    || NetLoc21.ofPair("minecraft", "stone").equals(id);
        }

        public Object fetch(NetLoc21 id) {
            if (NetLoc21.ofPair("minecraft", "stone").equals(id)) return stone;
            return air; // DefaultedRegistry returns air for missing keys.
        }

        public int rawId(Object val) {
            if (val == air) return 0;
            if (val == stone) return 1;
            return -1;
        }
    }

    public static final class VrcBuiltIn26 {
        public static final VrcDefaultedReg26 BLOCK = new VrcDefaultedReg26();
    }

    public static final class VrcDefaultedReg26 {
        final Object air = "block_air_26";
        final Object deepslate = "block_deepslate_26";

        public boolean containsKey(NetId26 id) {
            return NetId26.fromNamespaceAndPath("minecraft", "air").equals(id)
                    || NetId26.fromNamespaceAndPath("minecraft", "deepslate").equals(id);
        }

        public Object getValue(NetId26 id) {
            if (NetId26.fromNamespaceAndPath("minecraft", "deepslate").equals(id)) return deepslate;
            return air;
        }

        public Optional<Object> get(NetId26 id) {
            return Optional.of(getValue(id));
        }

        public int getId(Object val) {
            if (val == air) return 0;
            if (val == deepslate) return 42;
            return -1;
        }
    }

    private static void testVanillaRegistryCatalogBlockLookups() throws Exception {
        ClassLoader cl = ProxyFactoryTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();

        // 1.7.10
        VrcBlock17 air17 = new VrcBlock17("air");
        VrcBlock17 stone17 = new VrcBlock17("stone");
        VrcBlock17.REG.put(0, "air", air17);
        VrcBlock17.REG.put(1, "minecraft:stone", stone17);
        String b17 = internalName(VrcBlock17.class);
        String r17 = internalName(VrcBlockReg17.class);
        SymbolTable sym17 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_7_10, Arrays.asList(
                new MvEntry("C\tnet/minecraft/block/Block", b17, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/block/Block\tblockRegistry", "REG", "L" + r17 + ";", SymbolTable.KIND_FIELD),
                new MvEntry("C\tnet/minecraft/util/RegistryNamespaced", r17, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/util/RegistryNamespaced\tcontainsKey\t(Ljava/lang/String;)Z",
                        "hasKey", "(Ljava/lang/String;)Z", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/util/RegistryNamespaced\tgetObject\t(Ljava/lang/String;)Ljava/lang/Object;",
                        "lookup", "(Ljava/lang/String;)Ljava/lang/Object;", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/util/RegistryNamespaced\tgetIDForObject\t(Ljava/lang/Object;)I",
                        "idOf", "(Ljava/lang/Object;)I", SymbolTable.KIND_METHOD)
        )));
        check(VanillaRegistryCatalog.findBlockByKey(MC_1_7_10, null, cl, "minecraft:stone", diag) == null,
                "null SymbolTable returns null");
        check(!VanillaRegistryCatalog.hasBlock(MC_1_7_10, sym17, cl, "minecraft:Stone", diag),
                "invalid uppercase key rejected");
        check(VanillaRegistryCatalog.hasBlock(MC_1_7_10, sym17, cl, "minecraft:stone", diag), "1.7.10 has stone");
        check(VanillaRegistryCatalog.findBlockByKey(MC_1_7_10, sym17, cl, "stone", diag) == stone17,
                "1.7.10 bare key resolves stone");
        eq(1, VanillaRegistryCatalog.lookupBlockId(MC_1_7_10, sym17, cl, "minecraft:stone", diag), "1.7.10 stone id");
        eq(0, VanillaRegistryCatalog.lookupBlockId(MC_1_7_10, sym17, cl, "minecraft:air", diag), "1.7.10 air id");
        check(!VanillaRegistryCatalog.hasBlock(MC_1_7_10, sym17, cl, "minecraft:missing", diag), "1.7.10 missing false");
        check(VanillaRegistryCatalog.findBlockByKey(MC_1_7_10, sym17, cl, "minecraft:missing", diag) == null,
                "1.7.10 missing null");
        eq(-1, VanillaRegistryCatalog.lookupBlockId(MC_1_7_10, sym17, cl, "minecraft:missing", diag),
                "1.7.10 missing id -1");

        // 1.21.1 (DefaultedRegistry returns air on missing keys; containsKey must gate it)
        String loc21 = internalName(NetLoc21.class);
        String bi21 = internalName(VrcBuiltIn21.class);
        String reg21 = internalName(VrcDefaultedReg21.class);
        List<MvEntry> v21 = Arrays.asList(
                new MvEntry("C\tnet/minecraft/core/registries/BuiltInRegistries", bi21, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/core/registries/BuiltInRegistries\tBLOCK", "BLOCKS", "L" + reg21 + ";", SymbolTable.KIND_FIELD),
                new MvEntry("C\tnet/minecraft/core/Registry", reg21, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/IdMap", reg21, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/resources/ResourceLocation", loc21, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/resources/ResourceLocation\tfromNamespaceAndPath\t"
                        + "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;",
                        "ofPair", "(Ljava/lang/String;Ljava/lang/String;)L" + loc21 + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/Registry\tcontainsKey\t(Lnet/minecraft/resources/ResourceLocation;)Z",
                        "has", "(L" + loc21 + ";)Z", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/Registry\tget\t(Lnet/minecraft/resources/ResourceLocation;)Ljava/lang/Object;",
                        "fetch", "(L" + loc21 + ";)Ljava/lang/Object;", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/IdMap\tgetId\t(Ljava/lang/Object;)I",
                        "rawId", "(Ljava/lang/Object;)I", SymbolTable.KIND_METHOD)
        );
        SymbolTable sym21 = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, v21));
        check(VanillaRegistryCatalog.hasBlock(MC_1_21_1, sym21, cl, "minecraft:stone", diag), "1.21.1 has stone");
        check(VanillaRegistryCatalog.findBlockByKey(MC_1_21_1, sym21, cl, "stone", diag) == VrcBuiltIn21.BLOCKS.stone,
                "1.21.1 finds stone");
        eq(1, VanillaRegistryCatalog.lookupBlockId(MC_1_21_1, sym21, cl, "minecraft:stone", diag), "1.21.1 stone id");
        check(VanillaRegistryCatalog.findBlockByKey(MC_1_21_1, sym21, cl, "minecraft:air", diag) == VrcBuiltIn21.BLOCKS.air,
                "1.21.1 finds explicit air");
        eq(0, VanillaRegistryCatalog.lookupBlockId(MC_1_21_1, sym21, cl, "minecraft:air", diag), "1.21.1 air id");
        check(!VanillaRegistryCatalog.hasBlock(MC_1_21_1, sym21, cl, "minecraft:missing", diag),
                "1.21.1 missing is false (not defaulted air)");
        check(VanillaRegistryCatalog.findBlockByKey(MC_1_21_1, sym21, cl, "minecraft:missing", diag) == null,
                "1.21.1 missing is null (not defaulted air)");
        eq(-1, VanillaRegistryCatalog.lookupBlockId(MC_1_21_1, sym21, cl, "minecraft:missing", diag),
                "1.21.1 missing id -1");

        // Missing containsKey on modern DefaultedRegistry fails closed.
        List<MvEntry> v21NoContains = new ArrayList<MvEntry>();
        for (MvEntry entry : v21) {
            if (!entry.key.contains("\tcontainsKey\t")) {
                v21NoContains.add(entry);
            }
        }
        SymbolTable sym21NoContains = SymbolTable.parse(SyntheticMvmap.encode(MC_1_21_1, v21NoContains));
        check(!VanillaRegistryCatalog.hasBlock(MC_1_21_1, sym21NoContains, cl, "minecraft:stone", diag),
                "1.21.1 without containsKey fails closed");
        check(VanillaRegistryCatalog.findBlockByKey(MC_1_21_1, sym21NoContains, cl, "minecraft:stone", diag) == null,
                "1.21.1 findBlockByKey without containsKey fails closed");

        // 26.1.2 (Identifier + getValue preferred over get->Optional)
        String id26 = internalName(NetId26.class);
        String bi26 = internalName(VrcBuiltIn26.class);
        String reg26 = internalName(VrcDefaultedReg26.class);
        SymbolTable sym26 = SymbolTable.parse(SyntheticMvmap.encode(MC_26_1_2, Arrays.asList(
                new MvEntry("C\tnet/minecraft/core/registries/BuiltInRegistries", bi26, "", SymbolTable.KIND_CLASS),
                new MvEntry("F\tnet/minecraft/core/registries/BuiltInRegistries\tBLOCK", "BLOCK", "L" + reg26 + ";", SymbolTable.KIND_FIELD),
                new MvEntry("C\tnet/minecraft/core/Registry", reg26, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/core/IdMap", reg26, "", SymbolTable.KIND_CLASS),
                new MvEntry("C\tnet/minecraft/resources/Identifier", id26, "", SymbolTable.KIND_CLASS),
                new MvEntry("M\tnet/minecraft/resources/Identifier\tfromNamespaceAndPath\t"
                        + "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/Identifier;",
                        "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)L" + id26 + ";", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/Registry\tcontainsKey\t(Lnet/minecraft/resources/Identifier;)Z",
                        "containsKey", "(L" + id26 + ";)Z", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/Registry\tgetValue\t(Lnet/minecraft/resources/Identifier;)Ljava/lang/Object;",
                        "getValue", "(L" + id26 + ";)Ljava/lang/Object;", SymbolTable.KIND_METHOD),
                new MvEntry("M\tnet/minecraft/core/IdMap\tgetId\t(Ljava/lang/Object;)I",
                        "getId", "(Ljava/lang/Object;)I", SymbolTable.KIND_METHOD)
        )));
        check(VanillaRegistryCatalog.hasBlock(MC_26_1_2, sym26, cl, "minecraft:deepslate", diag),
                "26.1.2 has deepslate");
        check(VanillaRegistryCatalog.findBlockByKey(MC_26_1_2, sym26, cl, "deepslate", diag) == VrcBuiltIn26.BLOCK.deepslate,
                "26.1.2 finds deepslate (unwrapped, not Optional)");
        eq(42, VanillaRegistryCatalog.lookupBlockId(MC_26_1_2, sym26, cl, "minecraft:deepslate", diag),
                "26.1.2 deepslate id");
        eq(0, VanillaRegistryCatalog.lookupBlockId(MC_26_1_2, sym26, cl, "minecraft:air", diag),
                "26.1.2 air id");
        check(!VanillaRegistryCatalog.hasBlock(MC_26_1_2, sym26, cl, "minecraft:missing", diag),
                "26.1.2 missing is false");
        check(VanillaRegistryCatalog.findBlockByKey(MC_26_1_2, sym26, cl, "minecraft:missing", diag) == null,
                "26.1.2 missing is null");
        eq(-1, VanillaRegistryCatalog.lookupBlockId(MC_26_1_2, sym26, cl, "minecraft:missing", diag),
                "26.1.2 missing id -1");
    }

    // -----------------------------------------------------------------------
    // 24. Host core correctness regressions (STB free, 1.7.10 empty collision,
    //     CreativeTabBridge defId 0, embedded MSH2 block index bounds)
    // -----------------------------------------------------------------------

    public static final class StbFreeStubs {
        static ByteBuffer allocInput;
        static IntBuffer allocChannels;
        static IntBuffer allocRate;
        static ShortBuffer allocPcm;
        static int intAllocCount;
        static ShortBuffer freedPcm;
        static int freedPcmPos = -1;
        static int freedPcmLimit = -1;
        static int freedPcmCount;
        static final List<Buffer> freedBuffers = new ArrayList<Buffer>();
        static final List<Integer> freedBufferPositions = new ArrayList<Integer>();

        static void reset() {
            allocInput = null;
            allocChannels = null;
            allocRate = null;
            allocPcm = null;
            intAllocCount = 0;
            freedPcm = null;
            freedPcmPos = -1;
            freedPcmLimit = -1;
            freedPcmCount = 0;
            freedBuffers.clear();
            freedBufferPositions.clear();
        }

        public static ByteBuffer memAlloc(int size) {
            allocInput = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
            return allocInput;
        }

        public static IntBuffer memAllocInt(int count) {
            IntBuffer buf = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
            if (intAllocCount++ == 0) {
                allocChannels = buf;
            } else {
                allocRate = buf;
            }
            return buf;
        }

        public static void memFree(Buffer buf) {
            freedBuffers.add(buf);
            freedBufferPositions.add(Integer.valueOf(buf.position()));
        }

        public static void libcFree(ShortBuffer buf) {
            freedPcm = buf;
            freedPcmPos = buf.position();
            freedPcmLimit = buf.limit();
            freedPcmCount++;
        }

        public static ShortBuffer stbDecode(ByteBuffer in, IntBuffer ch, IntBuffer rate) {
            ch.put(0, 2);
            rate.put(0, 48000);
            allocPcm = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).asShortBuffer();
            allocPcm.put(0, (short) 1000);
            allocPcm.put(1, (short) -2000);
            allocPcm.put(2, (short) 30000);
            allocPcm.put(3, (short) -30000);
            return allocPcm;
        }
    }

    private static void testStbVorbisDecoderPreservesPcmPositionOnFree() throws Exception {
        StbFreeStubs.reset();
        try {
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandle hAlloc = pub.findStatic(StbFreeStubs.class, "memAlloc",
                    MethodType.methodType(ByteBuffer.class, int.class));
            MethodHandle hAllocInt = pub.findStatic(StbFreeStubs.class, "memAllocInt",
                    MethodType.methodType(IntBuffer.class, int.class));
            MethodHandle hFree = pub.findStatic(StbFreeStubs.class, "memFree",
                    MethodType.methodType(void.class, Buffer.class));
            MethodHandle hLibcFree = pub.findStatic(StbFreeStubs.class, "libcFree",
                    MethodType.methodType(void.class, ShortBuffer.class));
            MethodHandle hDecode = pub.findStatic(StbFreeStubs.class, "stbDecode",
                    MethodType.methodType(ShortBuffer.class, ByteBuffer.class, IntBuffer.class, IntBuffer.class));

            Constructor<SoundCommandQueue.StbVorbisOggDecoder> ctor =
                    SoundCommandQueue.StbVorbisOggDecoder.class.getDeclaredConstructor(
                            MethodHandle.class, MethodHandle.class, MethodHandle.class,
                            MethodHandle.class, MethodHandle.class, HostDiagRing.class);
            ctor.setAccessible(true);
            SoundCommandQueue.StbVorbisOggDecoder decoder = ctor.newInstance(
                    hAlloc, hAllocInt, hFree, hLibcFree, hDecode, new HostDiagRing());

            check(decoder.decode(new byte[] { 'R', 'I', 'F', 'F' }) == null,
                    "non-Ogg payload rejected before native allocation");
            eq(0, StbFreeStubs.freedPcmCount, "non-Ogg payload does not free pcm");
            eq(0, StbFreeStubs.freedBuffers.size(), "non-Ogg payload does not allocate input");

            byte[] fakeOgg = new byte[] { 'O', 'g', 'g', 'S', 0, 1, 2, 3 };
            SoundCommandQueue.PcmAudio audio = decoder.decode(fakeOgg);
            check(audio != null, "STB decode returns PcmAudio");
            eq(2, audio.channels, "decoded stereo channels");
            eq(16, audio.bitsPerSample, "decoded 16-bit PCM");
            eq(48000, audio.sampleRate, "decoded sample rate");
            ShortBuffer got = ByteBuffer.wrap(audio.copyBytes()).order(ByteOrder.nativeOrder()).asShortBuffer();
            eq(4, got.remaining(), "decoded sample count");
            eq(1000, got.get(0), "decoded sample 0");
            eq(-2000, got.get(1), "decoded sample 1");
            eq(30000, got.get(2), "decoded sample 2");
            eq(-30000, got.get(3), "decoded sample 3");

            eq(1, StbFreeStubs.freedPcmCount, "libcFree invoked exactly once");
            check(StbFreeStubs.freedPcm == StbFreeStubs.allocPcm, "libcFree receives original pcm buffer");
            eq(0, StbFreeStubs.freedPcmPos, "pcm position remains at allocation base 0 when freed");
            eq(4, StbFreeStubs.freedPcmLimit, "pcm limit preserved when freed");
            eq(3, StbFreeStubs.freedBuffers.size(), "input, channels, and sampleRate buffers freed");
            check(StbFreeStubs.freedBuffers.contains(StbFreeStubs.allocInput), "input buffer freed");
            check(StbFreeStubs.freedBuffers.contains(StbFreeStubs.allocChannels), "channels buffer freed");
            check(StbFreeStubs.freedBuffers.contains(StbFreeStubs.allocRate), "sampleRate buffer freed");
            for (int i = 0; i < StbFreeStubs.freedBufferPositions.size(); i++) {
                eq(0, StbFreeStubs.freedBufferPositions.get(i).intValue(),
                        "native buffer " + i + " freed at position 0");
            }
        } finally {
            StbFreeStubs.reset();
        }
    }

    public static class FakeBlock17SuperAabb extends FakeBlock17 {
        public static final FakeAabb17 SUPER_SENTINEL =
                new FakeAabb17(new double[] { 9.0, 9.0, 9.0, 10.0, 10.0, 10.0 });
        public int superCollisionCalls;

        public FakeBlock17SuperAabb(FakeMaterial17 m) {
            super(m);
        }

        @Override
        public FakeAabb17 a(FakeLevel w, int x, int y, int z) {
            superCollisionCalls++;
            return SUPER_SENTINEL;
        }
    }

    public static class FakeBrokenAabb17 {}

    public static class FakeNullFactoryAabb17 {
        public static FakeNullFactoryAabb17 a(
                double x0, double y0, double z0, double x1, double y1, double z1) {
            return null;
        }
    }

    public static class FakeBlock17BrokenAabb {
        public static final FakeBrokenAabb17 SUPER_SENTINEL = new FakeBrokenAabb17();
        public int superCollisionCalls;

        public FakeBlock17BrokenAabb(FakeMaterial17 m) {}
        public boolean c() { return true; }
        public boolean d() { return true; }
        public int w() { return 0; }
        public boolean M() { return false; }
        public int g(FakeLevel w, int x, int y, int z, int side) { return 0; }
        public int a(FakeLevel w, int x, int y, int z, int side, float hx, float hy, float hz, int meta) { return meta; }
        public void a(FakeBlockGetter w, int x, int y, int z) {}
        public FakeBrokenAabb17 a(FakeLevel w, int x, int y, int z) {
            superCollisionCalls++;
            return SUPER_SENTINEL;
        }
        public boolean a(FakeLevel w, int x, int y, int z, FakePlayer p, int side, float hx, float hy, float hz) {
            return false;
        }
        public void b(FakeLevel w, int x, int y, int z) {}
        public void a(FakeLevel w, int x, int y, int z, FakeBlock17BrokenAabb old, int meta) {}
    }

    private static byte[] buildCollision17Msh2Fixture() {
        // 4 entries, 2 boxes:
        //   (blk=0, DEFAULT, OUTLINE)   -> box 0: full cube [0,0,0..64,64,64]
        //   (blk=0, DEFAULT, COLLISION) -> 0 boxes (explicit empty)
        //   (blk=1, DEFAULT, OUTLINE)   -> box 0: full cube [0,0,0..64,64,64]
        //   (blk=1, DEFAULT, COLLISION) -> box 1: slab [16,0,16..48,32,48]
        int entries = 4;
        int boxes = 2;
        int bodyLen = 16 + entries * 16 + boxes * 12;
        byte[] out = new byte[bodyLen + 4];
        putU32Le(out, 0, Msh2ShapeReader.MAGIC);
        putU16Le(out, 4, Msh2ShapeReader.VERSION);
        putU16Le(out, 6, 0);
        putU32Le(out, 8, entries);
        putU32Le(out, 12, boxes);

        int[] eBlk = new int[] { 0, 0, 1, 1 };
        int[] eCh = new int[] {
            Msh2ShapeReader.OUTLINE, Msh2ShapeReader.COLLISION,
            Msh2ShapeReader.OUTLINE, Msh2ShapeReader.COLLISION
        };
        int[] eFirst = new int[] { 0, 0, 0, 1 };
        int[] eCnt = new int[] { 1, 0, 1, 1 };
        for (int i = 0; i < entries; i++) {
            int rec = 16 + i * 16;
            putU32Le(out, rec, eBlk[i]);
            putU16Le(out, rec + 4, Msh2ShapeReader.STATE_DEFAULT);
            out[rec + 6] = (byte) eCh[i];
            out[rec + 7] = 0;
            putU32Le(out, rec + 8, eFirst[i]);
            putU32Le(out, rec + 12, eCnt[i]);
        }
        int p = 16 + entries * 16;
        putU16Le(out, p, 0); putU16Le(out, p + 2, 0); putU16Le(out, p + 4, 0);
        putU16Le(out, p + 6, 64); putU16Le(out, p + 8, 64); putU16Le(out, p + 10, 64);
        p += 12;
        putU16Le(out, p, 16); putU16Le(out, p + 2, 0); putU16Le(out, p + 4, 16);
        putU16Le(out, p + 6, 48); putU16Le(out, p + 8, 32); putU16Le(out, p + 10, 48);
        CRC32 crc = new CRC32();
        crc.update(out, 0, bodyLen);
        putU32Le(out, bodyLen, (int) crc.getValue());
        return out;
    }

    private static void testCollisionBox17EmptyVsFallback(Verifier24 verifier) throws Exception {
        resetAll();
        try {
            ProxyBlockFactory.setShapeReader(Msh2ShapeReader.parse(buildCollision17Msh2Fixture()));
            ClassLoader cl = ProxyFactoryTest.class.getClassLoader();

            BlockSymbols symsOk = BlockSymbols.forVersion(MC_1_7_10, null).toBuilder()
                    .block(FakeBlock17SuperAabb.class.getName())
                    .material17(FakeMaterial17.class.getName())
                    .world17(FakeLevel.class.getName())
                    .blockAccess17(FakeBlockGetter.class.getName())
                    .aabb17(FakeAabb17.class.getName())
                    .tileEntity17(FakeTile17.class.getName())
                    .tileEntityProvider17(FakeTileProvider17.class.getName())
                    .sidedInventory17(FakeSidedInv17.class.getName())
                    .player(FakePlayer.class.getName())
                    .itemStack(FakeItemStack.class.getName())
                    .build();
            byte[] okBytes = ProxyBlockFactory.generate(BlockSpec.builder(MC_1_7_10)
                    .className("com/marrow/generated/SynthBlock_17_ColOk")
                    .symbols(symsOk)
                    .build());
            verify(verifier, "SynthBlock_17_ColOk", okBytes);
            Class<?> okCls = ProxyBlockFactory.defineClass(cl, "com.marrow.generated.SynthBlock_17_ColOk", okBytes);

            Constructor<?> okCtor = okCls.getConstructor(FakeMaterial17.class, int.class, boolean.class, int.class);
            FakeBlock17SuperAabb okEmpty = (FakeBlock17SuperAabb) okCtor.newInstance(
                    new FakeMaterial17(), Integer.valueOf(0), Boolean.FALSE, Integer.valueOf(0));
            FakeBlock17SuperAabb okSolid = (FakeBlock17SuperAabb) okCtor.newInstance(
                    new FakeMaterial17(), Integer.valueOf(1), Boolean.FALSE, Integer.valueOf(0));

            FakeLevel world = new FakeLevel();
            check(okEmpty.a(world, 10, 20, 30) == null,
                    "1.7.10 explicit empty COLLISION returns null directly");
            eq(0, okEmpty.superCollisionCalls,
                    "1.7.10 explicit empty COLLISION does not invoke super fallback");

            FakeAabb17 solidBox = okSolid.a(world, 10, 20, 30);
            check(solidBox != null && solidBox != FakeBlock17SuperAabb.SUPER_SENTINEL,
                    "1.7.10 non-empty COLLISION returns computed AABB");
            check(Arrays.equals(solidBox.b, new double[] { 10.25, 20.0, 30.25, 10.75, 20.5, 30.75 }),
                    "1.7.10 non-empty COLLISION coordinates translated to block position");
            eq(0, okSolid.superCollisionCalls, "1.7.10 non-empty COLLISION does not invoke super");

            BlockSymbols symsFail = BlockSymbols.forVersion(MC_1_7_10, null).toBuilder()
                    .block(FakeBlock17BrokenAabb.class.getName())
                    .material17(FakeMaterial17.class.getName())
                    .world17(FakeLevel.class.getName())
                    .blockAccess17(FakeBlockGetter.class.getName())
                    .aabb17(FakeBrokenAabb17.class.getName())
                    .tileEntity17(FakeTile17.class.getName())
                    .tileEntityProvider17(FakeTileProvider17.class.getName())
                    .sidedInventory17(FakeSidedInv17.class.getName())
                    .player(FakePlayer.class.getName())
                    .itemStack(FakeItemStack.class.getName())
                    .build();
            byte[] failBytes = ProxyBlockFactory.generate(BlockSpec.builder(MC_1_7_10)
                    .className("com/marrow/generated/SynthBlock_17_ColFail")
                    .symbols(symsFail)
                    .build());
            verify(verifier, "SynthBlock_17_ColFail", failBytes);
            Class<?> failCls = ProxyBlockFactory.defineClass(
                    cl, "com.marrow.generated.SynthBlock_17_ColFail", failBytes);

            Constructor<?> failCtor = failCls.getConstructor(FakeMaterial17.class, int.class, boolean.class, int.class);
            FakeBlock17BrokenAabb failEmpty = (FakeBlock17BrokenAabb) failCtor.newInstance(
                    new FakeMaterial17(), Integer.valueOf(0), Boolean.FALSE, Integer.valueOf(0));
            FakeBlock17BrokenAabb failSolid = (FakeBlock17BrokenAabb) failCtor.newInstance(
                    new FakeMaterial17(), Integer.valueOf(1), Boolean.FALSE, Integer.valueOf(0));

            check(failEmpty.a(world, 10, 20, 30) == null,
                    "1.7.10 empty COLLISION returns null without touching AABB factory");
            eq(0, failEmpty.superCollisionCalls,
                    "1.7.10 empty COLLISION does not invoke super on broken AABB class");

            check(failSolid.a(world, 10, 20, 30) == FakeBlock17BrokenAabb.SUPER_SENTINEL,
                    "1.7.10 AABB factory failure invokes super fallback");
            eq(1, failSolid.superCollisionCalls, "1.7.10 AABB factory failure increments super call count");

            check(ProxyBlockFactory.getCollisionBox17(okEmpty, 0, world, 0, 0, 0, FakeAabb17.class) == null,
                    "trampoline returns null for explicit empty COLLISION");
            check(ProxyBlockFactory.getCollisionBox17(okSolid, 1, world, 0, 0, 0, null)
                    == ProxyBlockFactory.COLLISION_BOX_17_FALLBACK,
                    "trampoline returns fallback sentinel when aabbClass is null");
            check(ProxyBlockFactory.getCollisionBox17(okSolid, 1, world, 0, 0, 0, FakeBrokenAabb17.class)
                    == ProxyBlockFactory.COLLISION_BOX_17_FALLBACK,
                    "trampoline returns fallback sentinel on missing factory method");
            check(ProxyBlockFactory.getCollisionBox17(okSolid, 1, world, 0, 0, 0, FakeNullFactoryAabb17.class)
                    == ProxyBlockFactory.COLLISION_BOX_17_FALLBACK,
                    "trampoline returns fallback sentinel when factory returns null");
        } finally {
            resetAll();
        }
    }

    public interface CtabZeroItemLike {}

    public static final class CtabZeroItem implements CtabZeroItemLike {
        public final String name;
        public final int marrowDefId;

        public CtabZeroItem(String name, int defId) {
            this.name = name;
            this.marrowDefId = defId;
        }

        public CtabZeroStack defaultStack() {
            return new CtabZeroStack(this);
        }
    }

    public static final class CtabZeroStack {
        public static final CtabZeroStack EMPTY = new CtabZeroStack(null);
        public final CtabZeroItem item;

        public CtabZeroStack(CtabZeroItem item) {
            this.item = item;
        }

        public CtabZeroItem itemOf() {
            return item;
        }

        public boolean empty() {
            return item == null;
        }
    }

    public static final class CtabZeroId {
        public final String value;

        public CtabZeroId(String value) {
            this.value = value;
        }

        @Override
        public String toString() {
            return value;
        }
    }

    public static final class CtabZeroResourceKey {
        public final CtabZeroId id;

        public CtabZeroResourceKey(String id) {
            this.id = new CtabZeroId(id);
        }

        public CtabZeroId loc() {
            return id;
        }
    }

    public static final class CtabZeroRegistry implements Iterable<CtabZeroTab> {
        private final CtabZeroResourceKey key;
        private final LinkedHashMap<String, CtabZeroTab> entries = new LinkedHashMap<String, CtabZeroTab>();
        private final IdentityHashMap<Object, CtabZeroId> reverse = new IdentityHashMap<Object, CtabZeroId>();

        public CtabZeroRegistry(String key) {
            this.key = new CtabZeroResourceKey(key);
        }

        public void put(String id, CtabZeroTab tab) {
            entries.put(id, tab);
            reverse.put(tab, new CtabZeroId(id));
        }

        public CtabZeroResourceKey regKey() {
            return key;
        }

        public CtabZeroId keyOf(Object value) {
            return reverse.get(value);
        }

        @Override
        public Iterator<CtabZeroTab> iterator() {
            return entries.values().iterator();
        }
    }

    public enum CtabZeroVis { PARENT_AND_SEARCH_TABS, PARENT_TAB_ONLY, SEARCH_TAB_ONLY }
    public static final class CtabZeroParams {}
    public interface CtabZeroOutput { void emit(CtabZeroStack stack, CtabZeroVis vis); }
    public interface CtabZeroGenerator { void generate(CtabZeroParams params, CtabZeroOutput output); }

    public static final class CtabZeroTab {
        public Collection<CtabZeroStack> items = new ArrayList<CtabZeroStack>();
        public Set<CtabZeroStack> searchItems = new LinkedHashSet<CtabZeroStack>();
        public CtabZeroGenerator generator = new CtabZeroGenerator() {
            @Override
            public void generate(CtabZeroParams params, CtabZeroOutput output) {}
        };
    }

    public static final class CtabZeroBuiltIn {
        public static CtabZeroRegistry TABS;
    }

    public static final class CtabZeroTabs {
        public static CtabZeroParams CACHED;
        public static CtabZeroTab SEARCH;
    }

    private static boolean ctabContains(Collection<CtabZeroStack> stacks, CtabZeroItem target) {
        for (CtabZeroStack s : stacks) {
            if (s != null && s.item == target) {
                return true;
            }
        }
        return false;
    }

    private static ItemDef88 makeSimpleItemDef(int defId, String id, int category) {
        return new ItemDef88(
                defId, id, Xxh64.hash(id, 0L), 0, 0,
                64, 0, 0, ItemDef88.RARITY_COMMON, category,
                0, ItemDef88.ARMOR_NONE, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0);
    }

    private static void runCreativeTabDefIdZeroCase(
            int mcVersion, String idMojangInternal, String keyMethodName, String label) throws IOException {
        ProxyItemFactory.resetRuntimeStateForTest();
        try {
            ProxyItemFactory.registerItemDef(makeSimpleItemDef(0, "testmod:zero_wrench", ItemDef88.ITEM_TOOL));
            ProxyItemFactory.registerItemDef(makeSimpleItemDef(1, "testmod:one_ingot", ItemDef88.ITEM_PLAIN));

            CtabZeroItem wrench = new CtabZeroItem("testmod:zero_wrench", 0);
            CtabZeroItem ingot = new CtabZeroItem("testmod:one_ingot", 1);
            CtabZeroItem unassigned = new CtabZeroItem("testmod:unassigned", -1);

            CtabZeroTab tabTools = new CtabZeroTab();
            CtabZeroTab tabIng = new CtabZeroTab();
            CtabZeroTab tabSearch = new CtabZeroTab();
            CtabZeroRegistry reg = new CtabZeroRegistry("minecraft:creative_mode_tab");
            reg.put("minecraft:tools_and_utilities", tabTools);
            reg.put("minecraft:ingredients", tabIng);
            reg.put("minecraft:search", tabSearch);

            CtabZeroBuiltIn.TABS = reg;
            CtabZeroTabs.CACHED = new CtabZeroParams();
            CtabZeroTabs.SEARCH = tabSearch;

            String pfx = internalName(ProxyFactoryTest.class) + "$CtabZero";
            SymbolTable syms = SymbolTable.parse(SyntheticMvmap.encode(mcVersion, Arrays.asList(
                    new MvEntry("C\tnet/minecraft/core/registries/BuiltInRegistries", pfx + "BuiltIn", "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/core/Registry", pfx + "Registry", "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/resources/ResourceKey", pfx + "ResourceKey", "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\t" + idMojangInternal, pfx + "Id", "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/item/CreativeModeTabs", pfx + "Tabs", "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/item/Item", pfx + "Item", "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/level/ItemLike", pfx + "ItemLike", "", SymbolTable.KIND_CLASS),
                    new MvEntry("C\tnet/minecraft/world/item/ItemStack", pfx + "Stack", "", SymbolTable.KIND_CLASS),
                    new MvEntry("F\tnet/minecraft/world/item/ItemStack\tEMPTY", "EMPTY", "L" + pfx + "Stack;", SymbolTable.KIND_FIELD),
                    new MvEntry("M\tnet/minecraft/resources/ResourceKey\t" + keyMethodName + "\t()L" + idMojangInternal + ";",
                            "loc", "()L" + pfx + "Id;", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/core/Registry\tgetKey\t(Ljava/lang/Object;)L" + idMojangInternal + ";",
                            "keyOf", "(Ljava/lang/Object;)L" + pfx + "Id;", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/item/Item\tgetDefaultInstance\t()Lnet/minecraft/world/item/ItemStack;",
                            "defaultStack", "()L" + pfx + "Stack;", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/item/ItemStack\tgetItem\t()Lnet/minecraft/world/item/Item;",
                            "itemOf", "()L" + pfx + "Item;", SymbolTable.KIND_METHOD),
                    new MvEntry("M\tnet/minecraft/world/item/ItemStack\tisEmpty\t()Z",
                            "empty", "()Z", SymbolTable.KIND_METHOD)
            )));

            int added = CreativeTabBridge.populateCreativeTabs(
                    mcVersion, syms, Arrays.<Object>asList(wrench, ingot, unassigned),
                    new HostDiagRing(), ProxyFactoryTest.class.getClassLoader());
            eq(3, added, label + " adds all 3 items");
            check(ctabContains(tabTools.items, wrench), label + " defId=0 tool routed to tools_and_utilities");
            check(!ctabContains(tabIng.items, wrench), label + " defId=0 tool not placed in ingredients");
            check(ctabContains(tabIng.items, ingot), label + " defId=1 plain item routed to ingredients");
            check(ctabContains(tabIng.items, unassigned), label + " negative defId skipped to ingredients");
            check(!ctabContains(tabTools.items, unassigned), label + " negative defId not routed to tools");
        } finally {
            CtabZeroBuiltIn.TABS = null;
            CtabZeroTabs.CACHED = null;
            CtabZeroTabs.SEARCH = null;
            ProxyItemFactory.resetRuntimeStateForTest();
        }
    }

    private static void testCreativeTabDefIdZeroRoutesToTools() throws IOException {
        runCreativeTabDefIdZeroCase(MC_1_21_1, "net/minecraft/resources/ResourceLocation", "location", "1.21.1");
        runCreativeTabDefIdZeroCase(MC_26_1_2, "net/minecraft/resources/Identifier", "identifier", "26.1.2");
    }

    private static byte[] buildMsh2ForBlockIndices(int... blockIndices) {
        int entries = blockIndices.length;
        int boxes = entries > 0 ? 1 : 0;
        int bodyLen = 16 + entries * 16 + boxes * 12;
        byte[] out = new byte[bodyLen + 4];
        putU32Le(out, 0, Msh2ShapeReader.MAGIC);
        putU16Le(out, 4, Msh2ShapeReader.VERSION);
        putU16Le(out, 6, 0);
        putU32Le(out, 8, entries);
        putU32Le(out, 12, boxes);
        for (int i = 0; i < entries; i++) {
            int rec = 16 + i * 16;
            putU32Le(out, rec, blockIndices[i]);
            putU16Le(out, rec + 4, Msh2ShapeReader.STATE_DEFAULT);
            out[rec + 6] = (byte) Msh2ShapeReader.OUTLINE;
            out[rec + 7] = 0;
            putU32Le(out, rec + 8, 0);
            putU32Le(out, rec + 12, 1);
        }
        if (boxes == 1) {
            int p = 16 + entries * 16;
            putU16Le(out, p, 0); putU16Le(out, p + 2, 0); putU16Le(out, p + 4, 0);
            putU16Le(out, p + 6, 64); putU16Le(out, p + 8, 64); putU16Le(out, p + 10, 64);
        }
        CRC32 crc = new CRC32();
        crc.update(out, 0, bodyLen);
        putU32Le(out, bodyLen, (int) crc.getValue());
        return out;
    }

    private static byte[] wrapMsh2InMcnt(int blockCount, byte[] msh2) {
        int headerAndDir = 320;
        int blkOff = blockCount > 0 ? headerAndDir : 0;
        int blkLen = blockCount * 48;
        int msh2Off = align8(headerAndDir + blkLen);
        int total = msh2Off + msh2.length;
        byte[] out = new byte[total];
        putU32Le(out, 0, ProxyBlockFactory.MCNT_MAGIC);
        putU32Le(out, 4, 1);
        putU32Le(out, 8, Msh2ShapeReader.MCNT_FLAG_BLOCK_SHAPES_V2);
        putU32Le(out, 12, 16);
        putU32Le(out, 16, total);
        putU32Le(out, 20, 0);
        // TBL_BLOCK = 0
        putU32Le(out, 64, blkOff);
        putU32Le(out, 68, blockCount);
        putU32Le(out, 72, 48);
        // TBL_ITEM = 1 extension slot stores the embedded MSH2 offset.
        putU32Le(out, 64 + 16 + 12, msh2Off);
        System.arraycopy(msh2, 0, out, msh2Off, msh2.length);
        return out;
    }

    private static void expectIllegalArgMcnt(final byte[] mcnt, String msg) {
        try {
            Msh2ShapeReader.parseFromMcnt(mcnt);
            throw new AssertionError("FAIL: expected IllegalArgumentException: " + msg);
        } catch (IllegalArgumentException expected) {
            passed++;
        }
    }

    private static void testMsh2EmbeddedBlockIndexBounds() {
        byte[] msh2Blk0 = buildMsh2ForBlockIndices(0);
        Msh2ShapeReader ok1 = Msh2ShapeReader.parseFromMcnt(wrapMsh2InMcnt(1, msh2Blk0));
        check(ok1 != null && ok1.entryCount() == 1, "embedded MSH2 block 0 accepted for blockCount=1");
        double[][] b0 = ok1.lookupOutline(0, Msh2ShapeReader.STATE_DEFAULT);
        check(b0 != null && b0.length == 1, "embedded MSH2 block 0 lookup succeeds");

        byte[] msh2Blk1 = buildMsh2ForBlockIndices(1);
        expectIllegalArgMcnt(wrapMsh2InMcnt(1, msh2Blk1),
                "embedded MSH2 block 1 rejected for blockCount=1");
        check(Msh2ShapeReader.verify(msh2Blk1), "standalone MSH2 verify accepts block 1 without MCNT");
        check(Msh2ShapeReader.parse(msh2Blk1).lookupOutline(1, Msh2ShapeReader.STATE_DEFAULT) != null,
                "standalone MSH2 parse accepts block 1 without MCNT");

        expectIllegalArgMcnt(wrapMsh2InMcnt(0, msh2Blk0),
                "embedded MSH2 block 0 rejected for blockCount=0");

        byte[] msh2Empty = buildMsh2ForBlockIndices();
        Msh2ShapeReader okEmpty = Msh2ShapeReader.parseFromMcnt(wrapMsh2InMcnt(0, msh2Empty));
        check(okEmpty != null && okEmpty.entryCount() == 0,
                "empty embedded MSH2 accepted for blockCount=0");

        byte[] msh2HighBit = buildMsh2ForBlockIndices(0, -1);
        expectIllegalArgMcnt(wrapMsh2InMcnt(1, msh2HighBit),
                "embedded MSH2 unsigned 0xFFFFFFFF block index rejected for blockCount=1");
        check(Msh2ShapeReader.parse(msh2HighBit).lookupOutline(-1, Msh2ShapeReader.STATE_DEFAULT) != null,
                "standalone MSH2 parse accepts unsigned 0xFFFFFFFF block index");

        byte[] msh2ZeroOne = buildMsh2ForBlockIndices(0, 1);
        Msh2ShapeReader ok2 = Msh2ShapeReader.parseFromMcnt(wrapMsh2InMcnt(2, msh2ZeroOne));
        check(ok2 != null && ok2.entryCount() == 2, "embedded MSH2 blocks [0, 1] accepted for blockCount=2");

        byte[] msh2ZeroTwo = buildMsh2ForBlockIndices(0, 2);
        expectIllegalArgMcnt(wrapMsh2InMcnt(2, msh2ZeroTwo),
                "embedded MSH2 blocks [0, 2] rejected for blockCount=2");

        // Nonempty TBL_BLOCK must use stride 48 before its count is accepted.
        byte[] zeroStride = wrapMsh2InMcnt(0, msh2Blk0);
        putU32Le(zeroStride, 64, 0);
        putU32Le(zeroStride, 68, 1);
        putU32Le(zeroStride, 72, 0);
        try {
            Msh2ShapeReader.parseFromMcnt(zeroStride);
            throw new AssertionError("FAIL: expected IllegalArgumentException: TBL_BLOCK stride 0 with count 1");
        } catch (IllegalArgumentException expected) {
            String msg = expected.getMessage() == null ? "" : expected.getMessage();
            check(msg.contains("TBL_BLOCK") && msg.contains("stride"),
                    "TBL_BLOCK stride 0 rejection cites stride: " + msg);
        }

        byte[] zeroStrideEmptyMsh2 = wrapMsh2InMcnt(0, msh2Empty);
        putU32Le(zeroStrideEmptyMsh2, 64, 0);
        putU32Le(zeroStrideEmptyMsh2, 68, 1);
        putU32Le(zeroStrideEmptyMsh2, 72, 0);
        expectIllegalArgMcnt(zeroStrideEmptyMsh2,
                "nonempty TBL_BLOCK with stride 0 rejected even for empty MSH2");

        byte[] hugeCountZeroStride = wrapMsh2InMcnt(0, msh2Blk0);
        putU32Le(hugeCountZeroStride, 64, 0);
        putU32Le(hugeCountZeroStride, 68, -1);
        putU32Le(hugeCountZeroStride, 72, 0);
        expectIllegalArgMcnt(hugeCountZeroStride,
                "nonempty TBL_BLOCK with unsigned count 0xFFFFFFFF and stride 0 rejected");

        int[] badStrides = { 1, 16, 47, 49, 64, 96 };
        for (int s : badStrides) {
            int msh2Off = align8(320 + s);
            byte[] bad = new byte[msh2Off + msh2Blk0.length];
            putU32Le(bad, 0, ProxyBlockFactory.MCNT_MAGIC);
            putU32Le(bad, 4, 1);
            putU32Le(bad, 8, Msh2ShapeReader.MCNT_FLAG_BLOCK_SHAPES_V2);
            putU32Le(bad, 12, 16);
            putU32Le(bad, 16, bad.length);
            putU32Le(bad, 64, 320);
            putU32Le(bad, 68, 1);
            putU32Le(bad, 72, s);
            putU32Le(bad, 64 + 16 + 12, msh2Off);
            System.arraycopy(msh2Blk0, 0, bad, msh2Off, msh2Blk0.length);
            expectIllegalArgMcnt(bad, "nonempty TBL_BLOCK with stride " + s + " rejected");
        }

        // Empty TBL_BLOCK with stride 0 remains accepted when MSH2 is empty, and rejects block 0.
        byte[] emptyZeroStride = wrapMsh2InMcnt(0, msh2Empty);
        putU32Le(emptyZeroStride, 72, 0);
        Msh2ShapeReader okEmptyZero = Msh2ShapeReader.parseFromMcnt(emptyZeroStride);
        check(okEmptyZero != null && okEmptyZero.entryCount() == 0,
                "empty TBL_BLOCK with stride 0 accepted for empty MSH2");

        byte[] emptyZeroStrideBlk0 = wrapMsh2InMcnt(0, msh2Blk0);
        putU32Le(emptyZeroStrideBlk0, 72, 0);
        expectIllegalArgMcnt(emptyZeroStrideBlk0,
                "empty TBL_BLOCK with stride 0 rejects embedded MSH2 block 0");
    }

    private static byte[] buildTwoBlockCollisionMsh2(int b0MaxQ, int b1MaxQ) {
        int entries = 2;
        int boxes = 2;
        int bodyLen = 16 + entries * 16 + boxes * 12;
        byte[] out = new byte[bodyLen + 4];
        putU32Le(out, 0, Msh2ShapeReader.MAGIC);
        putU16Le(out, 4, Msh2ShapeReader.VERSION);
        putU16Le(out, 6, 0);
        putU32Le(out, 8, entries);
        putU32Le(out, 12, boxes);
        for (int i = 0; i < 2; i++) {
            int rec = 16 + i * 16;
            putU32Le(out, rec, i);
            putU16Le(out, rec + 4, Msh2ShapeReader.STATE_DEFAULT);
            out[rec + 6] = (byte) Msh2ShapeReader.COLLISION;
            out[rec + 7] = 0;
            putU32Le(out, rec + 8, i);
            putU32Le(out, rec + 12, 1);
        }
        int p0 = 16 + entries * 16;
        putU16Le(out, p0, 0); putU16Le(out, p0 + 2, 0); putU16Le(out, p0 + 4, 0);
        putU16Le(out, p0 + 6, b0MaxQ); putU16Le(out, p0 + 8, b0MaxQ); putU16Le(out, p0 + 10, b0MaxQ);
        int p1 = p0 + 12;
        putU16Le(out, p1, 0); putU16Le(out, p1 + 2, 0); putU16Le(out, p1 + 4, 0);
        putU16Le(out, p1 + 6, b1MaxQ); putU16Le(out, p1 + 8, b1MaxQ); putU16Le(out, p1 + 10, b1MaxQ);
        CRC32 crc = new CRC32();
        crc.update(out, 0, bodyLen);
        putU32Le(out, bodyLen, (int) crc.getValue());
        return out;
    }

    private static void testShapeCacheReloadDoesNotRetainStaleGeometry() throws Exception {
        resetAll();
        try {
            // 1. Concurrent setShapeReader reload while Thread A is paused mid-build for block 0.
            final Msh2ShapeReader oldReader = Msh2ShapeReader.parse(buildTwoBlockCollisionMsh2(16, 32));
            final Msh2ShapeReader newReader = Msh2ShapeReader.parse(buildTwoBlockCollisionMsh2(48, 32));
            final CountDownLatch enteredOldBuild = new CountDownLatch(1);
            final CountDownLatch allowOldBuildFinish = new CountDownLatch(1);
            final AtomicInteger oldBlock0Builds = new AtomicInteger();
            final AtomicInteger newBlock0Builds = new AtomicInteger();
            final AtomicReference<Throwable> workerErr = new AtomicReference<Throwable>();
            final AtomicReference<Object> workerResult = new AtomicReference<Object>();

            ProxyBlockFactory.setShapeReader(oldReader);
            ProxyBlockFactory.setShapeBuilder(new ShapeBuilder() {
                @Override public Object empty() { return new FakeVoxelShape(new double[0][]); }
                @Override public Object box(double[] b) {
                    if (Math.abs(b[3] - 0.25) < 1e-6 && oldBlock0Builds.incrementAndGet() == 1) {
                        enteredOldBuild.countDown();
                        try {
                            if (!allowOldBuildFinish.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS)) {
                                throw new AssertionError("timed out waiting to finish old shape build");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(e);
                        }
                    } else if (Math.abs(b[3] - 0.75) < 1e-6) {
                        newBlock0Builds.incrementAndGet();
                    }
                    return new FakeVoxelShape(new double[][] { b.clone() });
                }
                @Override public Object union(Object a, Object b) { return a; }
            });

            Thread worker = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        workerResult.set(ProxyBlockFactory.resolveShape(
                                null, 0, null, Msh2ShapeReader.COLLISION, MC_1_21_1));
                    } catch (Throwable t) {
                        workerErr.set(t);
                    }
                }
            }, "shape-cache-reload-test");
            worker.start();
            check(enteredOldBuild.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "worker entered old shape build");

            // Reload reader and resolve block 1 so the current cache epoch advances before worker finishes.
            ProxyBlockFactory.setShapeReader(newReader);
            FakeVoxelShape blk1 = (FakeVoxelShape) ProxyBlockFactory.resolveShape(
                    null, 1, null, Msh2ShapeReader.COLLISION, MC_1_21_1);
            approx(0.5, blk1.boxes[0][3], "block 1 resolves on new epoch");

            allowOldBuildFinish.countDown();
            worker.join(HostSuite.HANG_SECONDS * 1_000L);
            check(!worker.isAlive(), "worker exited cleanly");
            check(workerErr.get() == null, "worker threw no error: " + workerErr.get());
            check(workerResult.get() != null, "worker returned old shape");

            FakeVoxelShape afterReload = (FakeVoxelShape) ProxyBlockFactory.resolveShape(
                    null, 0, null, Msh2ShapeReader.COLLISION, MC_1_21_1);
            approx(0.75, afterReload.boxes[0][3], "block 0 returns new collision shape after reload");
            eq(1, newBlock0Builds.get(), "new block 0 built once");
            FakeVoxelShape cached = (FakeVoxelShape) ProxyBlockFactory.resolveShape(
                    null, 0, null, Msh2ShapeReader.COLLISION, MC_1_21_1);
            check(cached == afterReload, "subsequent lookup hits new epoch cache");
            eq(1, newBlock0Builds.get(), "cached new block 0 not rebuilt");

            // 2. Concurrent setShapeBuilder reload while worker is paused mid-build.
            final CountDownLatch enteredBuilder = new CountDownLatch(1);
            final CountDownLatch allowBuilder = new CountDownLatch(1);
            final AtomicReference<Throwable> builderErr = new AtomicReference<Throwable>();
            ProxyBlockFactory.setShapeBuilder(new ShapeBuilder() {
                @Override public Object empty() { return "old-empty"; }
                @Override public Object box(double[] b) {
                    if (Math.abs(b[3] - 0.75) < 1e-6) {
                        enteredBuilder.countDown();
                        try {
                            allowBuilder.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return "old-builder-shape";
                }
                @Override public Object union(Object a, Object b) { return a; }
            });
            Thread bWorker = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        ProxyBlockFactory.resolveShape(null, 0, null, Msh2ShapeReader.COLLISION, MC_1_21_1);
                    } catch (Throwable t) {
                        builderErr.set(t);
                    }
                }
            }, "shape-builder-reload-test");
            bWorker.start();
            check(enteredBuilder.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "builder worker paused");
            ProxyBlockFactory.setShapeBuilder(new ShapeBuilder() {
                @Override public Object empty() { return "new-empty"; }
                @Override public Object box(double[] b) { return "new-builder-shape"; }
                @Override public Object union(Object a, Object b) { return a; }
            });
            allowBuilder.countDown();
            bWorker.join(HostSuite.HANG_SECONDS * 1_000L);
            check(builderErr.get() == null, "builder worker threw no error: " + builderErr.get());
            eq("new-builder-shape",
                    String.valueOf(ProxyBlockFactory.resolveShape(null, 0, null, Msh2ShapeReader.COLLISION, MC_1_21_1)),
                    "setShapeBuilder does not retain stale shape from in-flight build");
        } finally {
            resetAll();
        }
    }

    private static final class RecordingOpenAlBackend implements SoundCommandQueue.OpenAlBackend {
        boolean hasContext = true;
        int nextSourceId = 1;
        int nextBufferId = 1;
        int genBufferCalls;
        int deleteBufferCalls;
        int failNextDeleteBufferCalls;
        int failDeleteBufferId;
        int nextError = SoundCommandQueue.AL_NO_ERROR;
        int deleteBufferErrorCode = SoundCommandQueue.AL_NO_ERROR;
        int deleteBufferErrorId;
        boolean stickyError;
        int bufferDataErrorCode = SoundCommandQueue.AL_NO_ERROR;
        int failNextBufferDataCalls;
        final Set<Integer> liveBuffers = new LinkedHashSet<Integer>();
        final Set<Integer> deletedBuffers = new LinkedHashSet<Integer>();
        final Map<Integer, byte[]> uploadedByBuffer = new HashMap<Integer, byte[]>();
        final Map<Integer, Integer> sourceBuffer = new HashMap<Integer, Integer>();
        final Map<Integer, Integer> sourceState = new HashMap<Integer, Integer>();

        private void requireCtx() {
            if (!hasContext) {
                throw new AssertionError("OpenAL called without active context");
            }
        }

        @Override public boolean hasCurrentContext() { return hasContext; }

        @Override public int genSource() {
            requireCtx();
            int id = nextSourceId++;
            sourceBuffer.put(Integer.valueOf(id), Integer.valueOf(0));
            sourceState.put(Integer.valueOf(id), Integer.valueOf(SoundCommandQueue.AL_INITIAL));
            return id;
        }

        @Override public void deleteSource(int source) {
            requireCtx();
            sourceBuffer.remove(Integer.valueOf(source));
            sourceState.remove(Integer.valueOf(source));
        }

        @Override public int genBuffer() {
            requireCtx();
            genBufferCalls++;
            int id = nextBufferId++;
            liveBuffers.add(Integer.valueOf(id));
            return id;
        }

        private void latchError(int code) {
            if (nextError == SoundCommandQueue.AL_NO_ERROR) {
                nextError = code;
            }
        }

        @Override public void deleteBuffer(int buffer) {
            requireCtx();
            deleteBufferCalls++;
            if (failDeleteBufferId != 0 && failDeleteBufferId == buffer) {
                throw new RuntimeException("transient deleteBuffer failure for " + buffer);
            }
            if (failNextDeleteBufferCalls > 0) {
                failNextDeleteBufferCalls--;
                throw new RuntimeException("transient deleteBuffer failure");
            }
            if (deleteBufferErrorCode != SoundCommandQueue.AL_NO_ERROR
                    && (deleteBufferErrorId == 0 || deleteBufferErrorId == buffer)) {
                int err = deleteBufferErrorCode;
                if (deleteBufferErrorId == 0) {
                    deleteBufferErrorCode = SoundCommandQueue.AL_NO_ERROR;
                }
                latchError(err);
                return;
            }
            for (Integer attached : sourceBuffer.values()) {
                if (attached.intValue() == buffer) {
                    throw new AssertionError("deleted buffer " + buffer + " while still attached");
                }
            }
            liveBuffers.remove(Integer.valueOf(buffer));
            deletedBuffers.add(Integer.valueOf(buffer));
        }

        @Override public void bufferData(int buffer, int format, ByteBuffer pcm, int sampleRate) {
            requireCtx();
            if (failNextBufferDataCalls > 0) {
                failNextBufferDataCalls--;
                throw new RuntimeException("transient bufferData failure");
            }
            if (bufferDataErrorCode != SoundCommandQueue.AL_NO_ERROR) {
                latchError(bufferDataErrorCode);
                bufferDataErrorCode = SoundCommandQueue.AL_NO_ERROR;
                return;
            }
            byte[] copy = new byte[pcm.remaining()];
            pcm.duplicate().get(copy);
            uploadedByBuffer.put(Integer.valueOf(buffer), copy);
        }

        @Override public void sourcei(int source, int param, int value) {
            requireCtx();
            if (param == SoundCommandQueue.AL_BUFFER) {
                sourceBuffer.put(Integer.valueOf(source), Integer.valueOf(value));
            }
        }

        @Override public void sourcef(int source, int param, float value) { requireCtx(); }
        @Override public void source3f(int source, int param, float v1, float v2, float v3) { requireCtx(); }

        @Override public void sourcePlay(int source) {
            requireCtx();
            sourceState.put(Integer.valueOf(source), Integer.valueOf(SoundCommandQueue.AL_PLAYING));
        }

        @Override public void sourceStop(int source) {
            requireCtx();
            sourceState.put(Integer.valueOf(source), Integer.valueOf(SoundCommandQueue.AL_STOPPED));
        }

        @Override public int getSourcei(int source, int param) {
            requireCtx();
            if (param == SoundCommandQueue.AL_SOURCE_STATE) {
                Integer st = sourceState.get(Integer.valueOf(source));
                return st != null ? st.intValue() : SoundCommandQueue.AL_STOPPED;
            }
            return 0;
        }

        @Override public int getError() {
            requireCtx();
            int err = nextError;
            if (!stickyError) {
                nextError = SoundCommandQueue.AL_NO_ERROR;
            }
            return err;
        }
    }

    private static void eqResult(
            SoundCommandQueue.DispatchResult expected, SoundCommandQueue.DispatchResult actual, String msg) {
        check(expected == actual, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static SoundCommandQueue.SoundCommand oggCmd(long hash, long voiceId, boolean stop) {
        int flags = stop ? SoundCommandQueue.SOUND_STOP : 0;
        return new SoundCommandQueue.SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, flags, hash, voiceId,
                SoundCommandQueue.CATEGORY_MASTER, 0f, 0f, 0f, 1f, 1f, true, false, false, stop);
    }

    private static byte[][] buildSimpleVfsPair(String[] paths, String[] contents) {
        int n = paths.length;
        final long[] hashes = new long[n];
        byte[][] pathBytes = new byte[n][];
        byte[][] dataBytes = new byte[n][];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            pathBytes[i] = paths[i].getBytes(StandardCharsets.UTF_8);
            dataBytes[i] = contents[i].getBytes(StandardCharsets.UTF_8);
            hashes[i] = Xxh64.hash(pathBytes[i], 0, pathBytes[i].length, 0L);
            order[i] = Integer.valueOf(i);
        }
        Arrays.sort(order, new Comparator<Integer>() {
            @Override public int compare(Integer a, Integer b) {
                int c = Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]);
                return c != 0 ? c : Integer.compare(a.intValue(), b.intValue());
            }
        });
        ByteArrayOutputStream arenaOut = new ByteArrayOutputStream();
        int[] pOffs = new int[n];
        long[] dOffs = new long[n];
        for (int i = 0; i < n; i++) {
            int idx = order[i].intValue();
            pOffs[i] = arenaOut.size();
            arenaOut.write(pathBytes[idx], 0, pathBytes[idx].length);
            dOffs[i] = arenaOut.size();
            arenaOut.write(dataBytes[idx], 0, dataBytes[idx].length);
        }
        while ((arenaOut.size() & 63) != 0) {
            arenaOut.write(0);
        }
        byte[] vfs = new byte[n * VirtualPackV2.ASSET_ENTRY_STRIDE];
        for (int i = 0; i < n; i++) {
            int idx = order[i].intValue();
            HostCoreRuntime.putLe64(vfs, i * 8, hashes[idx]);
            Xxh64.putLe32(vfs, 8 * n + i * 4, pOffs[i]);
            Xxh64.putLe32(vfs, 12 * n + i * 4, pathBytes[idx].length);
            HostCoreRuntime.putLe64(vfs, 16 * n + i * 8, dOffs[i]);
            Xxh64.putLe32(vfs, 24 * n + i * 4, dataBytes[idx].length);
            Xxh64.putLe32(vfs, 28 * n + i * 4, 0);
        }
        return new byte[][] { vfs, arenaOut.toByteArray() };
    }

    private static void testSoundBufferInvalidationOnReplaceAndPackReload() throws Exception {
        RecordingOpenAlBackend al = new RecordingOpenAlBackend();
        SoundCommandQueue.MinecraftSoundDispatcher disp = SoundCommandQueue.MinecraftSoundDispatcher.forOpenAl(al, null);
        SoundCommandQueue.OpenAlSourcePool pool = disp.getOpenAlPool();
        disp.setOggDecoder(new SoundCommandQueue.OggDecoder() {
            @Override public SoundCommandQueue.PcmAudio decode(byte[] encodedBytes) {
                return SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, encodedBytes);
            }
        });

        // 1. Replacing registered PCM retires the old buffer safely while active voices finish.
        long pcmHash = Xxh64.hash("demo:sounds/pcm.ogg");
        byte[] pcmBytes1 = new byte[] { 11, 12, 13, 14 };
        byte[] pcmBytes2 = new byte[] { 21, 22, 23, 24 };
        disp.registerPcmAsset(pcmHash, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, pcmBytes1));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, disp.dispatch(oggCmd(pcmHash, 1L, false)), "play pcm v1");
        int buf1 = al.nextBufferId - 1;
        check(Arrays.equals(pcmBytes1, al.uploadedByBuffer.get(Integer.valueOf(buf1))), "buf1 has pcm v1");
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, disp.dispatch(oggCmd(pcmHash, 2L, false)), "play pcm v1 cached");
        eq(1, al.genBufferCalls, "second play reuses cached buf1");

        disp.registerPcmAsset(pcmHash, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, pcmBytes2));
        check(!pool.hasCachedBuffer(pcmHash), "pcm replacement invalidates cached hash");
        eq(1, pool.pendingDeleteBufferCount(), "active buf1 deferred to pendingDeleteBuffers");
        check(al.liveBuffers.contains(Integer.valueOf(buf1)), "active buf1 remains alive");

        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, disp.dispatch(oggCmd(pcmHash, 3L, false)), "play pcm v2");
        int buf2 = al.nextBufferId - 1;
        check(buf2 != buf1, "replacement allocates new OpenAL buffer");
        check(Arrays.equals(pcmBytes2, al.uploadedByBuffer.get(Integer.valueOf(buf2))), "buf2 has pcm v2");
        check(al.liveBuffers.contains(Integer.valueOf(buf1)), "buf1 still alive while voices 1 and 2 play");

        disp.dispatch(oggCmd(pcmHash, 1L, true));
        check(al.liveBuffers.contains(Integer.valueOf(buf1)), "buf1 still alive while voice 2 plays");
        disp.dispatch(oggCmd(pcmHash, 2L, true));
        check(al.deletedBuffers.contains(Integer.valueOf(buf1)), "buf1 deleted once all voices detach");
        eq(0, pool.pendingDeleteBufferCount(), "pending delete drained after detach");
        disp.dispatch(oggCmd(pcmHash, 3L, true));

        // 2. Replacing raw encoded audio invalidates and deletes after stopped source reclamation.
        long rawHash = Xxh64.hash("demo:sounds/raw.ogg");
        byte[] raw1 = new byte[] { 31, 32 };
        byte[] raw2 = new byte[] { 41, 42 };
        disp.registerAudioAsset(rawHash, raw1);
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, disp.dispatch(oggCmd(rawHash, 4L, false)), "play raw v1");
        int rawBuf1 = al.nextBufferId - 1;
        int rawSrc1 = 0;
        for (Map.Entry<Integer, Integer> e : al.sourceBuffer.entrySet()) {
            if (e.getValue().intValue() == rawBuf1) {
                rawSrc1 = e.getKey().intValue();
                break;
            }
        }
        check(rawSrc1 != 0, "found source attached to rawBuf1");
        disp.registerAudioAsset(rawHash, raw2);
        eq(1, pool.pendingDeleteBufferCount(), "rawBuf1 deferred while playing");
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, disp.dispatch(oggCmd(rawHash, 5L, false)), "play raw v2");
        int rawBuf2 = al.nextBufferId - 1;
        check(Arrays.equals(raw2, al.uploadedByBuffer.get(Integer.valueOf(rawBuf2))), "rawBuf2 has decoded raw v2");
        al.sourceState.put(Integer.valueOf(rawSrc1), Integer.valueOf(SoundCommandQueue.AL_STOPPED));
        eq(1, disp.reclaimStoppedSources(), "stopped raw source reclaimed");
        check(al.deletedBuffers.contains(Integer.valueOf(rawBuf1)), "rawBuf1 deleted on reclaim");
        disp.dispatch(oggCmd(rawHash, 5L, true));

        // 3. Replacing without a current OpenAL context does not invoke AL10 until context returns.
        al.hasContext = false;
        disp.registerPcmAsset(pcmHash, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 51, 52 }));
        eq(1, pool.pendingDeleteBufferCount(), "buf2 queued for deletion without AL context");
        check(!al.deletedBuffers.contains(Integer.valueOf(buf2)), "buf2 not deleted while no AL context");
        al.hasContext = true;
        disp.reclaimStoppedSources();
        check(al.deletedBuffers.contains(Integer.valueOf(buf2)), "buf2 deleted once AL context returns");
        eq(0, pool.pendingDeleteBufferCount(), "pending deletes empty after context flush");

        // 4. Concurrent replacement during resolution cannot cache stale PCM.
        final long raceHash = Xxh64.hash("demo:sounds/race.ogg");
        final byte[] staleBytes = new byte[] { 61, 62 };
        final byte[] freshBytes = new byte[] { 71, 72 };
        final CountDownLatch enteredResolve = new CountDownLatch(1);
        final CountDownLatch allowResolve = new CountDownLatch(1);
        final AtomicReference<Throwable> resolveErr = new AtomicReference<Throwable>();
        disp.setPcmAssetResolver(new SoundCommandQueue.PcmAssetResolver() {
            @Override public SoundCommandQueue.PcmAudio resolvePcm(long assetHash, String resolvedId) {
                if (assetHash == raceHash) {
                    enteredResolve.countDown();
                    try {
                        allowResolve.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, staleBytes);
                }
                return null;
            }
        });
        Thread rWorker = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    disp.dispatch(oggCmd(raceHash, 6L, false));
                } catch (Throwable t) {
                    resolveErr.set(t);
                }
            }
        }, "sound-replace-race-test");
        rWorker.start();
        check(enteredResolve.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "resolver paused");
        disp.registerPcmAsset(raceHash, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, freshBytes));
        allowResolve.countDown();
        rWorker.join(HostSuite.HANG_SECONDS * 1_000L);
        check(resolveErr.get() == null, "resolver worker threw no error: " + resolveErr.get());
        int raceBuf = al.nextBufferId - 1;
        check(Arrays.equals(freshBytes, al.uploadedByBuffer.get(Integer.valueOf(raceBuf))),
                "concurrent replacement uploads fresh PCM instead of stale");
        disp.shutdown();

        // 5. indexVirtualPack invalidates replaced and removed pack hashes while keeping unrelated assets.
        VirtualPackV2 vp = new VirtualPackV2(MC_26_1_2);
        byte[][] packV1 = buildSimpleVfsPair(
                new String[] { "assets/demo/sounds/hum.ogg", "assets/demo/sounds/gone.ogg" },
                new String[] { "v1", "g1" });
        vp.mountSlot(0, packV1[0], packV1[1]);

        RecordingOpenAlBackend alPack = new RecordingOpenAlBackend();
        SoundCommandQueue.MinecraftSoundDispatcher packDisp = SoundCommandQueue.MinecraftSoundDispatcher.bind(
                SymbolTable.identity(MC_26_1_2), ProxyFactoryTest.class.getClassLoader(),
                MethodHandles.publicLookup(), null, vp, alPack, null);
        packDisp.setOggDecoder(new SoundCommandQueue.OggDecoder() {
            @Override public SoundCommandQueue.PcmAudio decode(byte[] encodedBytes) {
                return SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, encodedBytes);
            }
        });
        long stayHash = Xxh64.hash("other:stay");
        packDisp.registerPcmAsset(stayHash, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 81, 82 }));
        long humHash = Xxh64.hash("demo:sounds/hum.ogg");
        long goneHash = Xxh64.hash("demo:sounds/gone.ogg");

        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, packDisp.dispatch(oggCmd(stayHash, 10L, false)), "play stay");
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, packDisp.dispatch(oggCmd(humHash, 11L, false)), "play hum v1");
        int humBuf1 = alPack.nextBufferId - 1;
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, packDisp.dispatch(oggCmd(goneHash, 12L, false)), "play gone");
        int goneBuf = alPack.nextBufferId - 1;
        packDisp.dispatch(oggCmd(goneHash, 12L, true));

        byte[][] packV2 = buildSimpleVfsPair(
                new String[] { "assets/demo/sounds/hum.ogg" },
                new String[] { "v2" });
        vp.mountSlot(0, packV2[0], packV2[1]);
        packDisp.indexVirtualPack(vp);

        check(packDisp.getOpenAlPool().hasCachedBuffer(stayHash), "unrelated registered asset stays cached");
        check(!packDisp.getOpenAlPool().hasCachedBuffer(humHash), "reloaded pack sound invalidated");
        check(!packDisp.getOpenAlPool().hasCachedBuffer(goneHash), "removed pack sound invalidated");
        check(alPack.deletedBuffers.contains(Integer.valueOf(goneBuf)), "unattached removed pack buffer deleted");
        check(alPack.liveBuffers.contains(Integer.valueOf(humBuf1)), "active humBuf1 retained while voice 11 plays");
        eqResult(SoundCommandQueue.DispatchResult.FAILED, packDisp.dispatch(oggCmd(goneHash, 13L, false)),
                "removed pack sound does not replay stale buffer");
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, packDisp.dispatch(oggCmd(humHash, 14L, false)), "play hum v2");
        int humBuf2 = alPack.nextBufferId - 1;
        check(Arrays.equals("v2".getBytes(StandardCharsets.UTF_8), alPack.uploadedByBuffer.get(Integer.valueOf(humBuf2))),
                "hum v2 uploads replacement bytes");
        packDisp.dispatch(oggCmd(humHash, 11L, true));
        check(alPack.deletedBuffers.contains(Integer.valueOf(humBuf1)), "humBuf1 deleted after voice 11 stops");
        packDisp.shutdown();

        // 6. Retry exhaustion on repeated same-hash invalidations returns FAILED without caching stale PCM.
        RecordingOpenAlBackend alRetry = new RecordingOpenAlBackend();
        final SoundCommandQueue.MinecraftSoundDispatcher retryDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.forOpenAl(alRetry, null);
        SoundCommandQueue.OpenAlSourcePool retryPool = retryDisp.getOpenAlPool();
        final long exhaustHash = Xxh64.hash("demo:sounds/exhaust.ogg");
        final byte[] staleExhaust = new byte[] { 91, 92 };
        final byte[] freshExhaust = new byte[] { 93, 94 };
        final AtomicInteger resolveCalls = new AtomicInteger();
        retryDisp.registerAudioAsset(exhaustHash, new byte[] { 1 });
        retryDisp.setOggDecoder(new SoundCommandQueue.OggDecoder() {
            @Override public SoundCommandQueue.PcmAudio decode(byte[] encodedBytes) {
                int call = resolveCalls.incrementAndGet();
                if (call <= 4) {
                    if (call < 4) {
                        retryDisp.registerAudioAsset(exhaustHash, new byte[] { (byte) (call + 1) });
                    } else {
                        retryDisp.registerAudioAsset(exhaustHash, freshExhaust);
                    }
                    return SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, staleExhaust);
                }
                return SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, encodedBytes);
            }
        });
        int genBeforeExhaust = alRetry.genBufferCalls;
        eqResult(SoundCommandQueue.DispatchResult.FAILED,
                retryDisp.dispatch(oggCmd(exhaustHash, 20L, false)),
                "retry exhaustion returns FAILED");
        eq(4, resolveCalls.get(), "exactly 4 guarded resolution attempts ran");
        eq(genBeforeExhaust, alRetry.genBufferCalls, "retry exhaustion does not allocate a buffer");
        check(!retryPool.hasCachedBuffer(exhaustHash), "retry exhaustion does not cache stale audio");
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED,
                retryDisp.dispatch(oggCmd(exhaustHash, 21L, false)),
                "subsequent play after contention succeeds with fresh audio");
        int freshBuf = alRetry.nextBufferId - 1;
        check(Arrays.equals(freshExhaust, alRetry.uploadedByBuffer.get(Integer.valueOf(freshBuf))),
                "subsequent play uploads fresh bytes instead of stale");
        retryDisp.shutdown();

        // 6b. Unrelated sound updates and unrelated pack reloads do not retry or drop playback of A.
        RecordingOpenAlBackend alScoped = new RecordingOpenAlBackend();
        VirtualPackV2 vpScoped = new VirtualPackV2(MC_26_1_2);
        byte[][] scopedV1 = buildSimpleVfsPair(
                new String[] { "assets/demo/sounds/other.ogg" },
                new String[] { "ov1" });
        vpScoped.mountSlot(0, scopedV1[0], scopedV1[1]);
        final SoundCommandQueue.MinecraftSoundDispatcher scopedDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.bind(
                        SymbolTable.identity(MC_26_1_2), ProxyFactoryTest.class.getClassLoader(),
                        MethodHandles.publicLookup(), null, vpScoped, alScoped, null);
        scopedDisp.indexVirtualPack(vpScoped);
        final long unrelatedHash = Xxh64.hash("demo:sounds/unrelated.ogg");
        final long cachedOtherHash = Xxh64.hash("demo:sounds/cached_other.ogg");
        scopedDisp.registerPcmAsset(cachedOtherHash, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 5 }));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED,
                scopedDisp.dispatch(oggCmd(cachedOtherHash, 22L, false)), "prime cachedOther");
        scopedDisp.dispatch(oggCmd(cachedOtherHash, 22L, true));
        final long targetA = Xxh64.hash("demo:sounds/target_a.ogg");
        final byte[] targetABytes = new byte[] { 77, 78 };
        final AtomicInteger scopedCalls = new AtomicInteger();
        final VirtualPackV2 vpScopedRef = vpScoped;
        scopedDisp.setPcmAssetResolver(new SoundCommandQueue.PcmAssetResolver() {
            @Override public SoundCommandQueue.PcmAudio resolvePcm(long assetHash, String resolvedId) {
                if (assetHash == targetA) {
                    scopedCalls.incrementAndGet();
                    for (int i = 0; i < 4; i++) {
                        scopedDisp.registerPcmAsset(unrelatedHash,
                                SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { (byte) (i + 1) }));
                    }
                    scopedDisp.registerPcmAsset(cachedOtherHash,
                            SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 6 }));
                    scopedDisp.indexVirtualPack(vpScopedRef);
                    return SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, targetABytes);
                }
                return null;
            }
        });
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED,
                scopedDisp.dispatch(oggCmd(targetA, 23L, false)),
                "unrelated updates during decode do not drop targetA");
        eq(1, scopedCalls.get(), "unrelated updates do not trigger retries for targetA");
        int targetABuf = alScoped.nextBufferId - 1;
        check(Arrays.equals(targetABytes, alScoped.uploadedByBuffer.get(Integer.valueOf(targetABuf))),
                "targetA uploads expected bytes on first decode");
        scopedDisp.shutdown();

        // 7. indexVirtualPack invalidates explicit sound hash aliases for replaced and removed pack paths.
        VirtualPackV2 vpAlias = new VirtualPackV2(MC_26_1_2);
        byte[][] aliasV1 = buildSimpleVfsPair(
                new String[] { "assets/demo/sounds/hum.ogg", "assets/demo/sounds/gone.ogg" },
                new String[] { "av1", "ag1" });
        vpAlias.mountSlot(0, aliasV1[0], aliasV1[1]);
        RecordingOpenAlBackend alAlias = new RecordingOpenAlBackend();
        SoundCommandQueue.MinecraftSoundDispatcher aliasDisp = SoundCommandQueue.MinecraftSoundDispatcher.bind(
                SymbolTable.identity(MC_26_1_2), ProxyFactoryTest.class.getClassLoader(),
                MethodHandles.publicLookup(), null, vpAlias, alAlias, null);
        aliasDisp.setOggDecoder(new SoundCommandQueue.OggDecoder() {
            @Override public SoundCommandQueue.PcmAudio decode(byte[] encodedBytes) {
                return SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, encodedBytes);
            }
        });
        long aliasHum = 42L;
        long aliasHumFull = 43L;
        long aliasGone = 44L;
        long aliasStay = 45L;
        aliasDisp.registerSoundId(aliasHum, "demo:sounds/hum.ogg");
        aliasDisp.registerSoundId(aliasHumFull, "assets/demo/sounds/hum.ogg");
        aliasDisp.registerSoundId(aliasGone, "demo:sounds/gone.ogg");
        aliasDisp.registerSoundId(aliasStay, "other:sounds/stay.ogg");
        aliasDisp.registerPcmAsset(aliasStay, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 7, 8 }));

        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, aliasDisp.dispatch(oggCmd(aliasHum, 30L, false)), "play alias hum v1");
        int aliasHumBuf1 = alAlias.nextBufferId - 1;
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, aliasDisp.dispatch(oggCmd(aliasHumFull, 31L, false)), "play alias full hum v1");
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, aliasDisp.dispatch(oggCmd(aliasGone, 32L, false)), "play alias gone v1");
        aliasDisp.dispatch(oggCmd(aliasGone, 32L, true));
        int aliasGoneBuf = alAlias.nextBufferId - 1;
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, aliasDisp.dispatch(oggCmd(aliasStay, 33L, false)), "play alias stay");

        byte[][] aliasV2 = buildSimpleVfsPair(
                new String[] { "assets/demo/sounds/hum.ogg" },
                new String[] { "av2" });
        vpAlias.mountSlot(0, aliasV2[0], aliasV2[1]);
        aliasDisp.indexVirtualPack(vpAlias);

        SoundCommandQueue.OpenAlSourcePool aliasPool = aliasDisp.getOpenAlPool();
        check(!aliasPool.hasCachedBuffer(aliasHum), "colon alias invalidated on pack reload");
        check(!aliasPool.hasCachedBuffer(aliasHumFull), "assets-prefixed alias invalidated on pack reload");
        check(!aliasPool.hasCachedBuffer(aliasGone), "removed pack path alias invalidated on pack reload");
        check(alAlias.deletedBuffers.contains(Integer.valueOf(aliasGoneBuf)), "stopped removed alias buffer deleted");
        check(aliasPool.hasCachedBuffer(aliasStay), "unrelated alias stays cached across pack reload");
        eqResult(SoundCommandQueue.DispatchResult.FAILED, aliasDisp.dispatch(oggCmd(aliasGone, 34L, false)),
                "removed alias does not replay stale buffer");
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, aliasDisp.dispatch(oggCmd(aliasHum, 35L, false)), "play alias hum v2");
        int aliasHumBuf2 = alAlias.nextBufferId - 1;
        check(Arrays.equals("av2".getBytes(StandardCharsets.UTF_8), alAlias.uploadedByBuffer.get(Integer.valueOf(aliasHumBuf2))),
                "alias hum v2 plays replacement bytes");
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, aliasDisp.dispatch(oggCmd(aliasHumFull, 36L, false)), "play alias full hum v2");
        int aliasHumFullBuf2 = alAlias.nextBufferId - 1;
        check(Arrays.equals("av2".getBytes(StandardCharsets.UTF_8), alAlias.uploadedByBuffer.get(Integer.valueOf(aliasHumFullBuf2))),
                "alias full hum v2 plays replacement bytes");
        aliasDisp.dispatch(oggCmd(aliasHum, 30L, true));
        check(alAlias.deletedBuffers.contains(Integer.valueOf(aliasHumBuf1)), "previous alias buffer deleted once voice stops");
        aliasDisp.shutdown();

        // 8. Transient deleteBuffer failure retains pending buffer ID for subsequent flush and shutdown.
        RecordingOpenAlBackend alDel = new RecordingOpenAlBackend();
        SoundCommandQueue.MinecraftSoundDispatcher delDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.forOpenAl(alDel, null);
        SoundCommandQueue.OpenAlSourcePool delPool = delDisp.getOpenAlPool();
        long delHashA = Xxh64.hash("demo:sounds/del_a.ogg");
        long delHashB = Xxh64.hash("demo:sounds/del_b.ogg");
        delDisp.registerPcmAsset(delHashA, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 1 }));
        delDisp.registerPcmAsset(delHashB, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 2 }));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, delDisp.dispatch(oggCmd(delHashA, 40L, false)), "play delA");
        int delBufA = alDel.nextBufferId - 1;
        delDisp.dispatch(oggCmd(delHashA, 40L, true));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, delDisp.dispatch(oggCmd(delHashB, 41L, false)), "play delB");
        int delBufB = alDel.nextBufferId - 1;
        delDisp.dispatch(oggCmd(delHashB, 41L, true));

        alDel.failNextDeleteBufferCalls = 1;
        delDisp.registerPcmAsset(delHashA, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 3 }));
        check(!delPool.hasCachedBuffer(delHashA), "delA evicted from cache despite transient delete failure");
        eq(1, delPool.pendingDeleteBufferCount(), "failed delete retains delBufA in pendingDeleteBuffers");
        check(alDel.liveBuffers.contains(Integer.valueOf(delBufA)), "delBufA still live after failed delete");
        check(!alDel.deletedBuffers.contains(Integer.valueOf(delBufA)), "delBufA not marked deleted after failed delete");

        delDisp.reclaimStoppedSources();
        eq(0, delPool.pendingDeleteBufferCount(), "subsequent flush removes delBufA once deletion succeeds");
        check(alDel.deletedBuffers.contains(Integer.valueOf(delBufA)), "delBufA deleted on retry flush");

        // Also verify shutdown frees a buffer whose prior flush failed while letting siblings flush normally.
        delDisp.registerPcmAsset(delHashA, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 4 }));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, delDisp.dispatch(oggCmd(delHashA, 42L, false)), "play delA v2");
        int delBufA2 = alDel.nextBufferId - 1;
        delDisp.dispatch(oggCmd(delHashA, 42L, true));

        alDel.failDeleteBufferId = delBufA2;
        delDisp.registerPcmAsset(delHashA, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 5 }));
        delDisp.registerPcmAsset(delHashB, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 6 }));
        check(alDel.deletedBuffers.contains(Integer.valueOf(delBufB)), "sibling delBufB still deleted during partial failure");
        check(!alDel.deletedBuffers.contains(Integer.valueOf(delBufA2)), "delBufA2 retained while failing");
        eq(1, delPool.pendingDeleteBufferCount(), "only delBufA2 remains pending");
        alDel.failDeleteBufferId = 0;
        delDisp.shutdown();
        check(alDel.deletedBuffers.contains(Integer.valueOf(delBufA2)), "shutdown frees retained delBufA2");
        eq(0, delPool.pendingDeleteBufferCount(), "pending deletes empty after shutdown");
        check(alDel.liveBuffers.isEmpty(), "no live buffers leaked after shutdown");

        // 9. Native AL errors on deleteBuffer: prior error drain, retryable retention, and non-retryable drop.
        RecordingOpenAlBackend alErr = new RecordingOpenAlBackend();
        HostDiagRing errDiag = new HostDiagRing();
        SoundCommandQueue.MinecraftSoundDispatcher errDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.forOpenAl(alErr, errDiag);
        SoundCommandQueue.OpenAlSourcePool errPool = errDisp.getOpenAlPool();
        long errHashA = Xxh64.hash("demo:sounds/err_a.ogg");
        long errHashB = Xxh64.hash("demo:sounds/err_b.ogg");
        long errHashC = Xxh64.hash("demo:sounds/err_c.ogg");
        errDisp.registerPcmAsset(errHashA, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 1 }));
        errDisp.registerPcmAsset(errHashB, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 2 }));
        errDisp.registerPcmAsset(errHashC, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 3 }));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, errDisp.dispatch(oggCmd(errHashA, 50L, false)), "play errA");
        int errBufA = alErr.nextBufferId - 1;
        errDisp.dispatch(oggCmd(errHashA, 50L, true));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, errDisp.dispatch(oggCmd(errHashB, 51L, false)), "play errB");
        int errBufB = alErr.nextBufferId - 1;
        errDisp.dispatch(oggCmd(errHashB, 51L, true));

        // 9a. Prior unrelated AL error before a succeeding deleteBuffer is cleared without retaining the buffer.
        alErr.nextError = SoundCommandQueue.AL_INVALID_VALUE;
        errDisp.registerPcmAsset(errHashA, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 4 }));
        eq(0, errPool.pendingDeleteBufferCount(), "prior AL error does not falsely retain deleted buffer");
        check(alErr.deletedBuffers.contains(Integer.valueOf(errBufA)), "errBufA deleted after draining prior error");
        eq(SoundCommandQueue.AL_NO_ERROR, alErr.nextError, "prior AL error cleared");
        check(diagContains(errDiag, "SOUND_AL_ERROR"), "prior AL error logged to HostDiagRing");

        // 9b. Prior AL error + AL_INVALID_OPERATION from deleteBuffer retains ID and does not poison next play.
        alErr.nextError = SoundCommandQueue.AL_INVALID_VALUE;
        alErr.deleteBufferErrorId = errBufB;
        alErr.deleteBufferErrorCode = SoundCommandQueue.AL_INVALID_OPERATION;
        errDisp.registerPcmAsset(errHashB, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 5 }));
        eq(1, errPool.pendingDeleteBufferCount(), "AL_INVALID_OPERATION retains errBufB in retry queue");
        check(alErr.liveBuffers.contains(Integer.valueOf(errBufB)), "errBufB remains live after AL_INVALID_OPERATION");
        eq(SoundCommandQueue.AL_NO_ERROR, alErr.nextError, "deleteBuffer AL error consumed before next play");
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, errDisp.dispatch(oggCmd(errHashC, 52L, false)),
                "subsequent play does not consume deleteBuffer AL_INVALID_OPERATION");
        errDisp.dispatch(oggCmd(errHashC, 52L, true));
        alErr.deleteBufferErrorCode = SoundCommandQueue.AL_NO_ERROR;
        alErr.deleteBufferErrorId = 0;
        errDisp.reclaimStoppedSources();
        eq(0, errPool.pendingDeleteBufferCount(), "errBufB flushed once AL_INVALID_OPERATION clears");
        check(alErr.deletedBuffers.contains(Integer.valueOf(errBufB)), "errBufB deleted on retry");

        // 9c. Non-retryable AL_INVALID_NAME drops the buffer ID instead of retrying forever.
        int errBufC = alErr.nextBufferId - 1;
        alErr.deleteBufferErrorId = errBufC;
        alErr.deleteBufferErrorCode = SoundCommandQueue.AL_INVALID_NAME;
        errDisp.registerPcmAsset(errHashC, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 6 }));
        eq(0, errPool.pendingDeleteBufferCount(), "non-retryable AL_INVALID_NAME drops errBufC");
        eq(SoundCommandQueue.AL_NO_ERROR, alErr.nextError, "AL_INVALID_NAME cleared");
        int delCallsAfterDrop = alErr.deleteBufferCalls;
        errDisp.reclaimStoppedSources();
        eq(delCallsAfterDrop, alErr.deleteBufferCalls, "dropped AL_INVALID_NAME buffer is not retried");
        alErr.deleteBufferErrorCode = SoundCommandQueue.AL_NO_ERROR;
        alErr.deleteBufferErrorId = 0;
        errDisp.shutdown();

        // 10. Detached eviction and failed upload cleanup enqueue buffers on delete failure.
        RecordingOpenAlBackend alEvict = new RecordingOpenAlBackend();
        SoundCommandQueue.MinecraftSoundDispatcher evictDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.forOpenAl(alEvict, 4, 1, null);
        SoundCommandQueue.OpenAlSourcePool evictPool = evictDisp.getOpenAlPool();
        long evA = Xxh64.hash("demo:sounds/ev_a.ogg");
        long evB = Xxh64.hash("demo:sounds/ev_b.ogg");
        long evC = Xxh64.hash("demo:sounds/ev_c.ogg");
        long evD = Xxh64.hash("demo:sounds/ev_d.ogg");
        long evE = Xxh64.hash("demo:sounds/ev_e.ogg");
        evictDisp.registerPcmAsset(evA, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 1 }));
        evictDisp.registerPcmAsset(evB, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 2 }));
        evictDisp.registerPcmAsset(evC, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 3 }));
        evictDisp.registerPcmAsset(evD, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 4 }));
        evictDisp.registerPcmAsset(evE, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 5 }));

        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, evictDisp.dispatch(oggCmd(evA, 60L, false)), "play evA");
        int evBufA = alEvict.nextBufferId - 1;
        evictDisp.dispatch(oggCmd(evA, 60L, true));
        alEvict.failNextDeleteBufferCalls = 1;
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, evictDisp.dispatch(oggCmd(evB, 61L, false)),
                "play evB succeeds despite transient delete exception during evA eviction");
        int evBufB = alEvict.nextBufferId - 1;
        eq(1, evictPool.pendingDeleteBufferCount(), "evBufA queued after eviction delete exception");
        check(alEvict.liveBuffers.contains(Integer.valueOf(evBufA)), "evBufA still live until retried");
        evictDisp.reclaimStoppedSources();
        eq(0, evictPool.pendingDeleteBufferCount(), "reclaim frees evicted evBufA");
        check(alEvict.deletedBuffers.contains(Integer.valueOf(evBufA)), "evBufA deleted on reclaim");

        // Eviction delete returning AL_INVALID_OPERATION is also queued and freed on retry.
        evictDisp.dispatch(oggCmd(evB, 61L, true));
        alEvict.deleteBufferErrorId = evBufB;
        alEvict.deleteBufferErrorCode = SoundCommandQueue.AL_INVALID_OPERATION;
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, evictDisp.dispatch(oggCmd(evC, 62L, false)),
                "play evC succeeds despite AL_INVALID_OPERATION during evB eviction");
        eq(1, evictPool.pendingDeleteBufferCount(), "evBufB queued after eviction AL_INVALID_OPERATION");
        alEvict.deleteBufferErrorCode = SoundCommandQueue.AL_NO_ERROR;
        alEvict.deleteBufferErrorId = 0;
        evictDisp.reclaimStoppedSources();
        check(alEvict.deletedBuffers.contains(Integer.valueOf(evBufB)), "evBufB deleted on reclaim");

        // Failed upload via AL error enqueues buffer when cleanup delete fails.
        evictDisp.dispatch(oggCmd(evC, 62L, true));
        int failedUploadBuf1 = alEvict.nextBufferId;
        alEvict.bufferDataErrorCode = SoundCommandQueue.AL_OUT_OF_MEMORY;
        alEvict.failDeleteBufferId = failedUploadBuf1;
        eqResult(SoundCommandQueue.DispatchResult.FAILED, evictDisp.dispatch(oggCmd(evD, 63L, false)),
                "evD returns FAILED on bufferData AL error");
        eq(1, evictPool.pendingDeleteBufferCount(), "failedUploadBuf1 queued when cleanup delete fails");
        alEvict.failDeleteBufferId = 0;
        evictDisp.reclaimStoppedSources();
        eq(0, evictPool.pendingDeleteBufferCount(), "failedUploadBuf1 freed on reclaim");
        check(alEvict.deletedBuffers.contains(Integer.valueOf(failedUploadBuf1)), "failedUploadBuf1 deleted");

        // Failed upload via exception enqueues buffer when cleanup delete fails, freed on shutdown.
        int failedUploadBuf2 = alEvict.nextBufferId;
        alEvict.failNextBufferDataCalls = 1;
        alEvict.failDeleteBufferId = failedUploadBuf2;
        eqResult(SoundCommandQueue.DispatchResult.FAILED, evictDisp.dispatch(oggCmd(evE, 64L, false)),
                "evE returns FAILED on bufferData exception");
        eq(1, evictPool.pendingDeleteBufferCount(), "failedUploadBuf2 queued when cleanup delete fails");
        alEvict.failDeleteBufferId = 0;
        evictDisp.shutdown();
        check(alEvict.deletedBuffers.contains(Integer.valueOf(failedUploadBuf2)), "failedUploadBuf2 freed on shutdown");
        check(alEvict.liveBuffers.isEmpty(), "no live buffers leaked after eviction/upload failure tests");

        // 11. Rebinding registerSoundId invalidates cached buffer and in-flight decode.
        VirtualPackV2 vpRebind = new VirtualPackV2(MC_26_1_2);
        byte[][] rebindV1 = buildSimpleVfsPair(
                new String[] { "assets/demo/sounds/a.ogg", "assets/demo/sounds/c.ogg" },
                new String[] { "aaa", "ccc" });
        vpRebind.mountSlot(0, rebindV1[0], rebindV1[1]);
        RecordingOpenAlBackend alRebind = new RecordingOpenAlBackend();
        final SoundCommandQueue.MinecraftSoundDispatcher rebindDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.bind(
                        SymbolTable.identity(MC_26_1_2), ProxyFactoryTest.class.getClassLoader(),
                        MethodHandles.publicLookup(), null, vpRebind, alRebind, null);
        rebindDisp.setOggDecoder(new SoundCommandQueue.OggDecoder() {
            @Override public SoundCommandQueue.PcmAudio decode(byte[] encodedBytes) {
                return SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, encodedBytes);
            }
        });
        SoundCommandQueue.OpenAlSourcePool rebindPool = rebindDisp.getOpenAlPool();
        rebindDisp.indexVirtualPack(vpRebind);
        rebindDisp.registerSoundId(42L, "demo:sounds/a.ogg");
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, rebindDisp.dispatch(oggCmd(42L, 70L, false)), "play alias a");
        int rebindBufA = alRebind.nextBufferId - 1;
        rebindDisp.dispatch(oggCmd(42L, 70L, true));
        // Re-registering the identical ID keeps the cached buffer.
        rebindDisp.registerSoundId(42L, "demo:sounds/a.ogg");
        check(rebindPool.hasCachedBuffer(42L), "identical registerSoundId retains cached buffer");
        // Rebinding to a different (missing) ID invalidates 42 even before pack removal.
        rebindDisp.registerSoundId(42L, "demo:sounds/b.ogg");
        check(!rebindPool.hasCachedBuffer(42L), "rebinding registerSoundId invalidates cached buffer");
        check(alRebind.deletedBuffers.contains(Integer.valueOf(rebindBufA)), "detached rebindBufA deleted");
        vpRebind.unmountSlot(0);
        rebindDisp.indexVirtualPack(vpRebind);
        eqResult(SoundCommandQueue.DispatchResult.FAILED, rebindDisp.dispatch(oggCmd(42L, 71L, false)),
                "rebound missing alias does not replay removed sound a");

        // In-flight decode rejects stale bytes when registerSoundId rebinds during decode.
        vpRebind.mountSlot(0, rebindV1[0], rebindV1[1]);
        rebindDisp.registerSoundId(42L, "demo:sounds/a.ogg");
        final CountDownLatch enteredDecode = new CountDownLatch(1);
        final CountDownLatch releaseDecode = new CountDownLatch(1);
        final AtomicReference<SoundCommandQueue.DispatchResult> rebindResult =
                new AtomicReference<SoundCommandQueue.DispatchResult>();
        final AtomicReference<Throwable> rebindErr = new AtomicReference<Throwable>();
        rebindDisp.setOggDecoder(new SoundCommandQueue.OggDecoder() {
            @Override public SoundCommandQueue.PcmAudio decode(byte[] encodedBytes) {
                if (Arrays.equals("aaa".getBytes(StandardCharsets.UTF_8), encodedBytes)) {
                    enteredDecode.countDown();
                    try {
                        releaseDecode.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, encodedBytes);
            }
        });
        int genBeforeRebindRace = alRebind.genBufferCalls;
        Thread rebindWorker = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    rebindResult.set(rebindDisp.dispatch(oggCmd(42L, 72L, false)));
                } catch (Throwable t) {
                    rebindErr.set(t);
                }
            }
        }, "sound-rebind-race-test");
        rebindWorker.start();
        check(enteredDecode.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "rebind decoder paused");
        rebindDisp.registerSoundId(42L, "demo:sounds/missing.ogg");
        releaseDecode.countDown();
        rebindWorker.join(HostSuite.HANG_SECONDS * 1_000L);
        check(rebindErr.get() == null, "rebind worker threw no error: " + rebindErr.get());
        eqResult(SoundCommandQueue.DispatchResult.FAILED, rebindResult.get(),
                "in-flight decode returns FAILED after rebinding to missing alias");
        eq(genBeforeRebindRace, alRebind.genBufferCalls, "stale decode after rebind allocates no buffer");
        check(!rebindPool.hasCachedBuffer(42L), "stale decode after rebind is not cached");
        rebindDisp.shutdown();

        // 12. Null result from stale decode retries when same-hash epoch changed, and fails once otherwise.
        RecordingOpenAlBackend alNull = new RecordingOpenAlBackend();
        HostDiagRing nullDiag = new HostDiagRing();
        final SoundCommandQueue.MinecraftSoundDispatcher nullDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.forOpenAl(alNull, nullDiag);
        final long nullHashX = Xxh64.hash("demo:sounds/null_race_x.ogg");
        final byte[] freshNullPcm = new byte[] { 42, 43, 44 };
        nullDisp.registerAudioAsset(nullHashX, new byte[] { 1, 2 });
        final CountDownLatch enteredNullDecode = new CountDownLatch(1);
        final CountDownLatch releaseNullDecode = new CountDownLatch(1);
        final AtomicInteger nullDecodeCalls = new AtomicInteger();
        final AtomicReference<SoundCommandQueue.DispatchResult> nullRaceResult =
                new AtomicReference<SoundCommandQueue.DispatchResult>();
        final AtomicReference<Throwable> nullRaceErr = new AtomicReference<Throwable>();
        nullDisp.setOggDecoder(new SoundCommandQueue.OggDecoder() {
            @Override public SoundCommandQueue.PcmAudio decode(byte[] encodedBytes) {
                nullDecodeCalls.incrementAndGet();
                enteredNullDecode.countDown();
                try {
                    releaseNullDecode.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }
        });
        Thread nullWorker = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    nullRaceResult.set(nullDisp.dispatch(oggCmd(nullHashX, 80L, false)));
                } catch (Throwable t) {
                    nullRaceErr.set(t);
                }
            }
        }, "sound-null-decode-race-test");
        nullWorker.start();
        check(enteredNullDecode.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "null decoder paused");
        nullDisp.registerPcmAsset(nullHashX, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, freshNullPcm));
        releaseNullDecode.countDown();
        nullWorker.join(HostSuite.HANG_SECONDS * 1_000L);
        check(nullRaceErr.get() == null, "null decode race worker threw no error: " + nullRaceErr.get());
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, nullRaceResult.get(),
                "stale null decode retries and plays newly registered PCM");
        eq(1, nullDecodeCalls.get(), "old decoder ran once before retry picked up registered PCM");
        int nullBufX = alNull.nextBufferId - 1;
        check(Arrays.equals(freshNullPcm, alNull.uploadedByBuffer.get(Integer.valueOf(nullBufX))),
                "uploaded buffer matches replacement PCM");

        // 12b. Null decode with only an unrelated-hash invalidation fails immediately on attempt 1.
        final long nullHashY = Xxh64.hash("demo:sounds/null_race_y.ogg");
        final long nullHashOther = Xxh64.hash("demo:sounds/null_race_other.ogg");
        final AtomicInteger yCalls = new AtomicInteger();
        nullDisp.registerAudioAsset(nullHashY, new byte[] { 9 });
        nullDisp.setOggDecoder(new SoundCommandQueue.OggDecoder() {
            @Override public SoundCommandQueue.PcmAudio decode(byte[] encodedBytes) {
                yCalls.incrementAndGet();
                nullDisp.registerPcmAsset(nullHashOther, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 7 }));
                return null;
            }
        });
        eqResult(SoundCommandQueue.DispatchResult.FAILED, nullDisp.dispatch(oggCmd(nullHashY, 81L, false)),
                "null decode without same-hash change returns FAILED");
        eq(1, yCalls.get(), "unrelated invalidation does not retry null decode");

        // 12c. Repeated null decodes with same-hash invalidation exhaust the 4-attempt budget.
        final long nullHashZ = Xxh64.hash("demo:sounds/null_race_z.ogg");
        final AtomicInteger zCalls = new AtomicInteger();
        nullDisp.registerAudioAsset(nullHashZ, new byte[] { 10 });
        nullDisp.setOggDecoder(new SoundCommandQueue.OggDecoder() {
            @Override public SoundCommandQueue.PcmAudio decode(byte[] encodedBytes) {
                int c = zCalls.incrementAndGet();
                nullDisp.registerAudioAsset(nullHashZ, new byte[] { (byte) (10 + c) });
                return null;
            }
        });
        eqResult(SoundCommandQueue.DispatchResult.FAILED, nullDisp.dispatch(oggCmd(nullHashZ, 82L, false)),
                "repeated invalidated null decodes exhaust retries and fail");
        eq(4, zCalls.get(), "invalidated null decodes bounded to 4 attempts");
        check(diagContains(nullDiag, "SOUND_OGG_RETRY_EXHAUSTED"), "exhausted null decodes logged warning");

        // 12d. Concurrent shutdown while decoder blocks and returns null exits without retrying.
        final long nullHashShut = Xxh64.hash("demo:sounds/null_race_shut.ogg");
        final AtomicInteger shutCalls = new AtomicInteger();
        nullDisp.registerAudioAsset(nullHashShut, new byte[] { 11 });
        nullDisp.setOggDecoder(new SoundCommandQueue.OggDecoder() {
            @Override public SoundCommandQueue.PcmAudio decode(byte[] encodedBytes) {
                shutCalls.incrementAndGet();
                nullDisp.shutdown();
                return null;
            }
        });
        eqResult(SoundCommandQueue.DispatchResult.FAILED, nullDisp.dispatch(oggCmd(nullHashShut, 83L, false)),
                "null decode after concurrent shutdown returns FAILED");
        eq(1, shutCalls.get(), "null decode after concurrent shutdown does not retry");

        // 13. Shutdown retains retryable buffer deletes for bounded retry across repeated shutdown() calls.
        RecordingOpenAlBackend alShut = new RecordingOpenAlBackend();
        HostDiagRing shutDiag = new HostDiagRing();
        SoundCommandQueue.MinecraftSoundDispatcher shutDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.forOpenAl(alShut, shutDiag);
        SoundCommandQueue.OpenAlSourcePool shutPool = shutDisp.getOpenAlPool();
        long sHashA = Xxh64.hash("demo:sounds/shut_a.ogg");
        long sHashB = Xxh64.hash("demo:sounds/shut_b.ogg");
        long sHashC = Xxh64.hash("demo:sounds/shut_c.ogg");
        shutDisp.registerPcmAsset(sHashA, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 1 }));
        shutDisp.registerPcmAsset(sHashB, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 2 }));
        shutDisp.registerPcmAsset(sHashC, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 3 }));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, shutDisp.dispatch(oggCmd(sHashA, 90L, false)), "play sA");
        int sBufA = alShut.nextBufferId - 1;
        shutDisp.dispatch(oggCmd(sHashA, 90L, true));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, shutDisp.dispatch(oggCmd(sHashB, 91L, false)), "play sB");
        int sBufB = alShut.nextBufferId - 1;
        shutDisp.dispatch(oggCmd(sHashB, 91L, true));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, shutDisp.dispatch(oggCmd(sHashC, 92L, false)), "play sC");
        int sBufC = alShut.nextBufferId - 1;
        shutDisp.dispatch(oggCmd(sHashC, 92L, true));

        // 13a. Move sBufC into pendingDeleteBuffers, then fail sBufA (cached) with AL_INVALID_OPERATION on 1st shutdown.
        alShut.deleteBufferErrorId = sBufC;
        alShut.deleteBufferErrorCode = SoundCommandQueue.AL_INVALID_OPERATION;
        shutDisp.registerPcmAsset(sHashC, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 4 }));
        eq(1, shutPool.pendingDeleteBufferCount(), "sBufC staged in pendingDeleteBuffers");
        alShut.deleteBufferErrorId = sBufA;
        alShut.deleteBufferErrorCode = SoundCommandQueue.AL_INVALID_OPERATION;
        shutDisp.shutdown();
        check(shutDisp.isShutdown(), "dispatcher marked shutdown");
        eq(0, shutPool.cachedBufferCount(), "buffer cache cleared on shutdown");
        check(alShut.deletedBuffers.contains(Integer.valueOf(sBufB)), "sibling sBufB deleted on 1st shutdown");
        check(alShut.deletedBuffers.contains(Integer.valueOf(sBufC)), "pending sBufC deleted on 1st shutdown");
        check(alShut.liveBuffers.contains(Integer.valueOf(sBufA)), "failing sBufA still live after 1st shutdown");
        eq(1, shutPool.pendingDeleteBufferCount(), "failing sBufA retained for shutdown retry");

        // Clear AL_INVALID_OPERATION and call dispatcher.shutdown() a second time.
        int delCallsBeforeRetry = alShut.deleteBufferCalls;
        alShut.deleteBufferErrorCode = SoundCommandQueue.AL_NO_ERROR;
        alShut.deleteBufferErrorId = 0;
        shutDisp.shutdown();
        check(alShut.deletedBuffers.contains(Integer.valueOf(sBufA)), "sBufA deleted on 2nd dispatcher shutdown");
        eq(0, shutPool.pendingDeleteBufferCount(), "pending deletes empty after retry shutdown");
        eq(delCallsBeforeRetry + 1, alShut.deleteBufferCalls, "only retained sBufA retried on 2nd shutdown");
        check(alShut.liveBuffers.isEmpty(), "no live buffers remain after retry shutdown");

        // Third shutdown is a complete no-op.
        int delCallsAfterClean = alShut.deleteBufferCalls;
        shutDisp.shutdown();
        eq(delCallsAfterClean, alShut.deleteBufferCalls, "3rd shutdown is a no-op once clean");

        // 13b. Persistent AL_INVALID_OPERATION is bounded by MAX_SHUTDOWN_DELETE_RETRIES and then dropped.
        RecordingOpenAlBackend alBound = new RecordingOpenAlBackend();
        HostDiagRing boundDiag = new HostDiagRing();
        SoundCommandQueue.MinecraftSoundDispatcher boundDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.forOpenAl(alBound, boundDiag);
        SoundCommandQueue.OpenAlSourcePool boundPool = boundDisp.getOpenAlPool();
        long bHash = Xxh64.hash("demo:sounds/shut_bound.ogg");
        boundDisp.registerPcmAsset(bHash, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 5 }));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, boundDisp.dispatch(oggCmd(bHash, 93L, false)), "play b");
        int bBuf = alBound.nextBufferId - 1;
        alBound.deleteBufferErrorId = bBuf;
        alBound.deleteBufferErrorCode = SoundCommandQueue.AL_INVALID_OPERATION;
        boundDisp.shutdown();
        eq(1, boundPool.pendingDeleteBufferCount(), "persistent failure retained after initial shutdown");
        int maxRetries = SoundCommandQueue.OpenAlSourcePool.MAX_SHUTDOWN_DELETE_RETRIES;
        for (int r = 1; r < maxRetries; r++) {
            boundDisp.shutdown();
            eq(1, boundPool.pendingDeleteBufferCount(), "retained before reaching retry cap r=" + r);
        }
        boundDisp.shutdown();
        eq(0, boundPool.pendingDeleteBufferCount(), "dropped after reaching MAX_SHUTDOWN_DELETE_RETRIES");
        int callsAfterDrop = alBound.deleteBufferCalls;
        boundDisp.shutdown();
        eq(callsAfterDrop, alBound.deleteBufferCalls, "no further deletes after bounded retry exhaustion");
        check(diagContains(boundDiag, "SOUND_AL_SHUTDOWN_FAILED"), "bounded retry drop logged warning");

        // 13c. Non-retryable AL_INVALID_NAME on shutdown drops immediately; context loss clears retained IDs.
        RecordingOpenAlBackend alNonRetry = new RecordingOpenAlBackend();
        SoundCommandQueue.MinecraftSoundDispatcher nonRetryDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.forOpenAl(alNonRetry, null);
        long nrHash = Xxh64.hash("demo:sounds/shut_nr.ogg");
        nonRetryDisp.registerPcmAsset(nrHash, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 6 }));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, nonRetryDisp.dispatch(oggCmd(nrHash, 94L, false)), "play nr");
        alNonRetry.deleteBufferErrorId = alNonRetry.nextBufferId - 1;
        alNonRetry.deleteBufferErrorCode = SoundCommandQueue.AL_INVALID_NAME;
        nonRetryDisp.shutdown();
        eq(0, nonRetryDisp.getOpenAlPool().pendingDeleteBufferCount(), "AL_INVALID_NAME dropped immediately on shutdown");
        int nrCalls = alNonRetry.deleteBufferCalls;
        nonRetryDisp.shutdown();
        eq(nrCalls, alNonRetry.deleteBufferCalls, "non-retryable shutdown not retried");

        RecordingOpenAlBackend alLost = new RecordingOpenAlBackend();
        HostDiagRing lostDiag = new HostDiagRing();
        SoundCommandQueue.MinecraftSoundDispatcher lostDisp =
                SoundCommandQueue.MinecraftSoundDispatcher.forOpenAl(alLost, lostDiag);
        long lostHash = Xxh64.hash("demo:sounds/shut_lost.ogg");
        lostDisp.registerPcmAsset(lostHash, SoundCommandQueue.PcmAudio.ofPcm8(1, 8000, new byte[] { 7 }));
        eqResult(SoundCommandQueue.DispatchResult.DISPATCHED, lostDisp.dispatch(oggCmd(lostHash, 95L, false)), "play lost");
        alLost.deleteBufferErrorId = alLost.nextBufferId - 1;
        alLost.deleteBufferErrorCode = SoundCommandQueue.AL_INVALID_OPERATION;
        lostDisp.shutdown();
        eq(1, lostDisp.getOpenAlPool().pendingDeleteBufferCount(), "retained before context loss");
        alLost.hasContext = false;
        int lostCalls = alLost.deleteBufferCalls;
        lostDisp.shutdown();
        eq(0, lostDisp.getOpenAlPool().pendingDeleteBufferCount(), "cleared when context lost before retry");
        eq(lostCalls, alLost.deleteBufferCalls, "no native delete called after context loss");
        check(diagContains(lostDiag, "SOUND_AL_SHUTDOWN_NO_CONTEXT"), "context loss on retry logged warning");
    }
}
