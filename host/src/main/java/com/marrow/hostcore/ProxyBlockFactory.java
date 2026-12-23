package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure Java 8 JVMS-4.1 bytecode subclass generator and runtime dispatch helper for Marrow proxy
 * blocks across Minecraft 1.7.10, 1.21.1, and 26.1.2.
 *
 * <p>Emits Java 8 (major version {@code 52}, minor {@code 0}) classfiles with verified
 * {@code StackMapTable} attributes and zero dependency on ASM, Mixin, or {@code java.lang.classfile}.
 *
 * <p>Generated classes:
 * <ul>
 *   <li>{@code com/marrow/generated/ProxyBlock_26_1_2} and {@code ProxyBlock_1_21_1}: extend
 *       {@code Block}, implement {@code WorldlyContainerHolder}, and additionally implement
 *       {@code SimpleWaterloggedBlock} (plus {@code getFluidState}) when waterlogging is enabled.</li>
 *   <li>{@code com/marrow/generated/ProxyBlock_1_7_10}: extends {@code Block} ({@code aji}) and
 *       implements {@code ITileEntityProvider} ({@code akw}), pairing with
 *       {@code com/marrow/generated/ProxyTile_1_7_10} (extending {@code TileEntity} {@code aor} and
 *       implementing {@code ISidedInventory} {@code rl}).</li>
 * </ul>
 */
public final class ProxyBlockFactory {
    /** Packed Minecraft version tag for 1.7.10. */
    public static final int MC_1_7_10 = HostAbi.MC_1_7_10;
    /** Packed Minecraft version tag for 1.21.1. */
    public static final int MC_1_21_1 = HostAbi.MC_1_21_1;
    /** Packed Minecraft version tag for 26.1.2. */
    public static final int MC_26_1_2 = HostAbi.MC_26_1_2;

    /** Classfile major version emitted by this factory (Java SE 8 = 52). */
    public static final int CLASS_MAJOR_JAVA_8 = 52;
    /** Internal package prefix for generated proxy classes. */
    public static final String GENERATED_PACKAGE = "com/marrow/generated/";
    /** Public final instance field storing the Marrow block definition index. */
    public static final String FIELD_DEF_ID = "marrowDefId";
    /**
     * Sentinel returned by {@link #getCollisionBox17} when AABB construction fails so the generated
     * 1.7.10 override delegates to {@code super}. Distinct from {@code null}, which denotes an
     * explicitly empty collision shape.
     */
    public static final Object COLLISION_BOX_17_FALLBACK = new Object();

    /** {@code MarrowBridge.interactionResult} code for {@code CONSUME}. */
    public static final int INTERACT_CODE_CONSUME = 0;
    /** {@code MarrowBridge.interactionResult} code for {@code FAIL}. */
    public static final int INTERACT_CODE_FAIL = 1;
    /** {@code MarrowBridge.interactionResult} code for {@code InteractionResult.SUCCESS}. */
    public static final int INTERACT_CODE_SUCCESS = 2;
    /** {@code MarrowBridge.interactionResult} code for {@code ItemInteractionResult.SUCCESS}. */
    public static final int INTERACT_CODE_ITEM_SUCCESS = 3;

    // BlockDef.flags (packages/game/content/defs.blood)
    public static final int BLK_REQUIRES_TOOL = 1 << 0;
    public static final int BLK_OPAQUE = 1 << 1;
    public static final int BLK_TICKLESS = 1 << 2;
    public static final int BLK_REPLACEABLE = 1 << 3;
    public static final int BLK_WATERLOGGABLE = 1 << 4;
    public static final int BLK_SUB_BOX_SHAPE = 1 << 5;
    public static final int BLK_EMITS_REDSTONE = 1 << 6;

    // BlockDef.render_layer (packages/game/content/defs.blood)
    public static final int RENDER_SOLID = 0;
    public static final int RENDER_CUTOUT = 1;
    public static final int RENDER_TRANSLUCENT = 2;

    // BlockDef.state_bits (packages/game/content/defs.blood)
    public static final int STATE_FACING = 1 << 0;
    public static final int STATE_LIT = 1 << 1;
    public static final int STATE_TIER = 1 << 2;
    public static final int STATE_AXIS = 1 << 3;
    public static final int STATE_OPEN = 1 << 4;
    public static final int STATE_POWERED = 1 << 5;
    public static final int STATE_WATERLOGGED = 1 << 6;
    public static final int STATE_ACTIVE = 1 << 7;
    public static final int STATE_FACING_6 = 1 << 8;

    // StatePropSpec.kind (packages/game/content/defs.blood)
    public static final int PROP_BOOL = 0;
    public static final int PROP_INT = 1;
    public static final int PROP_ENUM = 2;
    public static final int PROP_DIR = 3;
    public static final int PROP_AXIS = 4;

    // MCNT v1 / MBSP v1 constants (packages/game/content/{lib,defs,codec}.blood)
    public static final int MCNT_MAGIC = ItemDef88.MCNT_MAGIC;
    public static final int MCNT_VERSION = ItemDef88.MCNT_VERSION;
    public static final int MCNT_HEADER_BYTES = ItemDef88.MCNT_HEADER_BYTES;
    public static final int MCNT_DIR_ENTRY_BYTES = ItemDef88.MCNT_DIR_ENTRY_BYTES;
    public static final int MCNT_TABLE_COUNT = ItemDef88.MCNT_TABLE_COUNT;
    public static final int MCNT_HEADER_AND_DIR_BYTES = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
    public static final int MCNT_FLAG_BLOCK_SHAPES_V2 = Msh2ShapeReader.MCNT_FLAG_BLOCK_SHAPES_V2;
    public static final int MCNT_FLAG_BLOCK_STATE_PROPS = 1 << 3;
    public static final int TBL_BLOCK = 0;
    public static final int TBL_ITEM = 1;
    public static final int TBL_STATE_PROP = 15;
    public static final int STRIDE_BLOCK = 48;
    public static final int STRIDE_STATE_PROP = 32;
    public static final int MBSP_MAGIC = 0x5053424D;
    public static final int MBSP_HEADER_BYTES = 16;
    public static final int MBSP_ENTRY_BYTES = 8;
    public static final int MBSP_INDEX_BYTES = 4;
    public static final int MBSP_MAX_INDEX_COUNT = 65535;
    public static final int MBSP_MAX_BLOCK_PROPS = 255;

    private static final int MCNT_MSH2_DIR_EXT_OFF = MCNT_HEADER_BYTES + TBL_ITEM * MCNT_DIR_ENTRY_BYTES + 12;
    private static final int MCNT_MBSP_DIR_EXT_OFF = MCNT_HEADER_BYTES + TBL_STATE_PROP * MCNT_DIR_ENTRY_BYTES + 12;
    private static final String[] EMPTY_STRINGS = new String[0];
    private static final int[] EMPTY_INTS = new int[0];
    private static final StatePropDef[] EMPTY_PROPS = new StatePropDef[0];
    private static final double[][] FULL_CUBE_BLOCK = new double[][] { { 0.0, 0.0, 0.0, 1.0, 1.0, 1.0 } };

    static final String INTERNAL_BRIDGE = "com/marrow/bridge/MarrowBridge";
    static final String INTERNAL_FACTORY = "com/marrow/hostcore/ProxyBlockFactory";

    // Runtime state (thread-safe; reset via resetRuntimeStateForTest).
    private static final ThreadLocal<Integer> PENDING_DEF_ID = new ThreadLocal<Integer>();
    private static final ThreadLocal<BoundStateProps> PENDING_INIT_PROPS =
            new ThreadLocal<BoundStateProps>();
    private static final ConcurrentHashMap<Integer, SymbolTable> SYMBOLS_BY_VERSION =
            new ConcurrentHashMap<Integer, SymbolTable>();
    private static final ConcurrentHashMap<Integer, BlockStateSpec> BLOCK_STATES =
            new ConcurrentHashMap<Integer, BlockStateSpec>();
    private static final ConcurrentHashMap<Integer, BoundStateProps> BOUND_STATE_PROPS =
            new ConcurrentHashMap<Integer, BoundStateProps>();
    private static final Map<Class<?>, VanillaStateReflectCache> STATE_REFLECT_CACHE =
            new WeakHashMap<Class<?>, VanillaStateReflectCache>();
    private static volatile VanillaStateReflectCache lastStateReflectCache;
    private static final ConcurrentHashMap<Integer, Boolean> ANALOG_SIGNALS =
            new ConcurrentHashMap<Integer, Boolean>();
    private static final ConcurrentHashMap<Integer, Boolean> CUSTOM_LOADER_BLOCKS =
            new ConcurrentHashMap<Integer, Boolean>();
    private static final Object NO_METHOD_SENTINEL = new Object();
    private static final Map<Class<?>, ConcurrentHashMap<String, Object>> NO_OCCLUSION_METHOD_CACHE =
            new WeakHashMap<Class<?>, ConcurrentHashMap<String, Object>>();
    private static final String MOJANG_BLOCK = "net/minecraft/world/level/block/Block";
    private static final String MOJANG_BLOCK_STATE =
            "net/minecraft/world/level/block/state/BlockState";
    private static final String MOJANG_STATE_HOLDER =
            "net/minecraft/world/level/block/state/StateHolder";
    private static final String MOJANG_PROPERTY =
            "net/minecraft/world/level/block/state/properties/Property";
    private static final String MOJANG_BLOCK_STATE_PROPERTIES =
            "net/minecraft/world/level/block/state/properties/BlockStateProperties";
    private static final String MOJANG_USE_ON_CONTEXT =
            "net/minecraft/world/item/context/UseOnContext";
    private static final String MOJANG_BLOCK_PLACE_CONTEXT =
            "net/minecraft/world/item/context/BlockPlaceContext";
    private static final String MOJANG_DIRECTION = "net/minecraft/core/Direction";
    private static final String MOJANG_DIRECTION_AXIS = "net/minecraft/core/Direction$Axis";
    private static final String MOJANG_ITEM_BLOCK_RENDER_TYPES =
            "net/minecraft/client/renderer/ItemBlockRenderTypes";
    private static final String MOJANG_RENDER_TYPE = "net/minecraft/client/renderer/RenderType";
    private static final String MOJANG_CHUNK_SECTION_LAYER =
            "net/minecraft/client/renderer/chunk/ChunkSectionLayer";
    private static final String[] AXIS_NAMES = { "x", "y", "z" };
    private static final String[] DIR6_NAMES = { "down", "up", "north", "south", "west", "east" };
    private static final String[] DIR4_NAMES = { "north", "south", "west", "east" };

    private static final String[] NON_OCCLUDING_ID_TOKENS = {
        "disk_drive", "cable", "importer", "exporter", "external_storage",
        "fluid_tank", "capacitor_bank", "energy_cube", "wind_generator",
        "laser_node", "laser_connector", "conduit", "glass", "quartz",
        "bars", "cold_fire", "pipe", "tube", "transporter", "solar"
    };
    private static final String[] TRANSLUCENT_ID_TOKENS = {
        "glass", "quartz"
    };
    private static final String[] CUTOUT_ID_TOKENS = {
        "fluid_tank", "laser_node", "laser_connector", "bars", "cold_fire",
        "cable", "conduit"
    };
    // Scoped by defining parent ClassLoader with WeakReference values so generated child loaders
    // never retain their parent loader and distinct loaders never share StringRepresentable enums.
    private static final Map<ClassLoader, ConcurrentHashMap<String, WeakReference<Class<?>>>> ENUM_CACHE =
            new WeakHashMap<ClassLoader, ConcurrentHashMap<String, WeakReference<Class<?>>>>();
    private static final class ShapeCacheEpoch {
        final int bridgeGen;
        final int msh2Gen;
        final ConcurrentHashMap<Long, Object> map = new ConcurrentHashMap<Long, Object>();

        ShapeCacheEpoch(int bridgeGen, int msh2Gen) {
            this.bridgeGen = bridgeGen;
            this.msh2Gen = msh2Gen;
        }

        boolean matches(int bridgeGen, int msh2Gen) {
            return this.bridgeGen == bridgeGen && this.msh2Gen == msh2Gen;
        }
    }

    private static final Object SHAPE_CACHE_LOCK = new Object();
    private static final AtomicInteger MSH2_GENERATION = new AtomicInteger(1);
    private static volatile ShapeCacheEpoch shapeCacheEpoch = new ShapeCacheEpoch(0, 0);

    private static volatile Msh2ShapeReader shapeReader;
    private static volatile PortMirrorContainer.Store portStore;
    private static volatile PropertyResolver propertyResolver;
    private static volatile ShapeBuilder shapeBuilder;
    private static volatile PlacementHandler placementHandler;
    private static volatile PosResolver posResolver;
    private static volatile StackCodec stackCodec;
    private static volatile StateExtractor stateExtractor;
    private static volatile FluidHandler fluidHandler;
    private static volatile TileEntityFactory17 tileEntityFactory17;
    private static volatile Class<?> cachedTileClass17;

    private ProxyBlockFactory() {}

    /** Returns the canonical version suffix used in generated proxy class names. */
    public static String versionSuffix(int mcCode) {
        if (mcCode == MC_1_7_10) {
            return "1_7_10";
        }
        if (mcCode == MC_1_21_1) {
            return "1_21_1";
        }
        if (mcCode == MC_26_1_2) {
            return "26_1_2";
        }
        return Integer.toString(mcCode);
    }

    /** Returns the default JVM internal name {@code com/marrow/generated/ProxyBlock_<ver>}. */
    public static String defaultClassName(int mcCode) {
        return GENERATED_PACKAGE + "ProxyBlock_" + versionSuffix(mcCode);
    }

    /** Returns the default JVM internal name for the passive 1.7.10 {@code ISidedInventory} tile entity. */
    public static String defaultTileClassName17() {
        return GENERATED_PACKAGE + "ProxyTile_1_7_10";
    }

    /** Generates a proxy block classfile for {@code mcCode} using built-in symbol defaults. */
    public static byte[] generate(int mcCode, boolean waterlogged) {
        return generate(BlockSpec.builder(mcCode).waterlogged(waterlogged).build());
    }

    /** Generates a proxy block classfile for {@code mcCode}, resolving symbols through {@code symbols}. */
    public static byte[] generate(int mcCode, SymbolTable symbols, boolean waterlogged) {
        return generate(BlockSpec.builder(mcCode)
                .symbols(BlockSymbols.forVersion(mcCode, symbols))
                .waterlogged(waterlogged)
                .build());
    }

    /** Generates a JVMS-4.1 Java 8 (major 52) proxy block classfile from {@code spec}. */
    public static byte[] generate(BlockSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (spec.mcCode == MC_1_7_10) {
            return generateBlock17(spec);
        }
        return generateBlockModern(spec);
    }

    /** Generates the passive 1.7.10 {@code TileEntity} subclass implementing {@code ISidedInventory}. */
    public static byte[] generatePassiveTile17(SymbolTable symbols) {
        return generatePassiveTile17(defaultTileClassName17(), BlockSymbols.forVersion(MC_1_7_10, symbols));
    }

    /** Generates a passive 1.7.10 {@code TileEntity} subclass implementing {@code ISidedInventory}. */
    public static byte[] generatePassiveTile17(String internalName, BlockSymbols s) {
        Objects.requireNonNull(internalName, "internalName");
        Objects.requireNonNull(s, "symbols");
        String self = toInternal(internalName);
        ClassWriter8 cw = new ClassWriter8(self, s.tileEntity17, new String[] { s.sidedInventory17 },
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");

        // public <init>()V -> this.marrowDefId = 0; super();
        CodeBuilder8 c0 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "()V");
        c0.aload(0).iconst(0).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).invokespecial(s.tileEntity17, "<init>", "()V").vreturn().finish();

        // public <init>(I)V -> this.marrowDefId = defId; super();
        CodeBuilder8 c1 = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "(I)V");
        c1.aload(0).iload(1).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).invokespecial(s.tileEntity17, "<init>", "()V").vreturn().finish();

        // public void updateEntity() -> no-op passive tile
        CodeBuilder8 upd = cw.method(ClassWriter8.ACC_PUBLIC, s.mTileUpdate17, "()V");
        upd.vreturn().finish();

        String isDesc = "L" + s.itemStack + ";";
        String plDesc = "L" + s.player + ";";

        // ISidedInventory: getSlotsForFace(int) -> int[]
        cw.method(ClassWriter8.ACC_PUBLIC, s.mSidedSlots17, "(I)[I")
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").iload(1)
                .invokestatic(INTERNAL_FACTORY, "tile17SlotsForFace", "(Ljava/lang/Object;II)[I")
                .areturn().finish();

        // ISidedInventory: canInsertItem(int, ItemStack, int) -> boolean
        cw.method(ClassWriter8.ACC_PUBLIC, s.mSidedCanInsert17, "(I" + isDesc + "I)Z")
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").iload(1).aload(2).iload(3)
                .invokestatic(INTERNAL_FACTORY, "tile17CanInsert", "(Ljava/lang/Object;IILjava/lang/Object;I)Z")
                .ireturn().finish();

        // ISidedInventory: canExtractItem(int, ItemStack, int) -> boolean
        cw.method(ClassWriter8.ACC_PUBLIC, s.mSidedCanExtract17, "(I" + isDesc + "I)Z")
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").iload(1).aload(2).iload(3)
                .invokestatic(INTERNAL_FACTORY, "tile17CanExtract", "(Ljava/lang/Object;IILjava/lang/Object;I)Z")
                .ireturn().finish();

        // IInventory: getSizeInventory() -> int
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvSize17, "()I")
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I")
                .invokestatic(INTERNAL_FACTORY, "tile17Size", "(Ljava/lang/Object;I)I")
                .ireturn().finish();

        // IInventory: getStackInSlot(int) -> ItemStack
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvGet17, "(I)" + isDesc)
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").iload(1)
                .invokestatic(INTERNAL_FACTORY, "tile17GetStack", "(Ljava/lang/Object;II)Ljava/lang/Object;")
                .checkcast(s.itemStack).areturn().finish();

        // IInventory: decrStackSize(int, int) -> ItemStack
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvDecr17, "(II)" + isDesc)
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").iload(1).iload(2)
                .invokestatic(INTERNAL_FACTORY, "tile17DecrStack", "(Ljava/lang/Object;III)Ljava/lang/Object;")
                .checkcast(s.itemStack).areturn().finish();

        // IInventory: getStackInSlotOnClosing(int) -> ItemStack
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvClosing17, "(I)" + isDesc)
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").iload(1)
                .invokestatic(INTERNAL_FACTORY, "tile17RemoveClosing", "(Ljava/lang/Object;II)Ljava/lang/Object;")
                .checkcast(s.itemStack).areturn().finish();

        // IInventory: setInventorySlotContents(int, ItemStack) -> void
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvSet17, "(I" + isDesc + ")V")
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").iload(1).aload(2)
                .invokestatic(INTERNAL_FACTORY, "tile17SetStack", "(Ljava/lang/Object;IILjava/lang/Object;)V")
                .vreturn().finish();

        // IInventory: getInventoryName() -> String
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvName17, "()Ljava/lang/String;")
                .aload(0).getfield(self, FIELD_DEF_ID, "I")
                .invokestatic(INTERNAL_FACTORY, "tile17Name", "(I)Ljava/lang/String;")
                .areturn().finish();

        // IInventory: hasCustomInventoryName() -> boolean
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvHasCustomName17, "()Z")
                .iconst(0).ireturn().finish();

        // IInventory: getInventoryStackLimit() -> int
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvStackLimit17, "()I")
                .iconst(64).ireturn().finish();

        // IInventory: markDirty() -> void
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvMarkDirty17, "()V")
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I")
                .invokestatic(INTERNAL_FACTORY, "tile17MarkDirty", "(Ljava/lang/Object;I)V")
                .vreturn().finish();

        // IInventory: isUseableByPlayer(EntityPlayer) -> boolean
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvUseable17, "(" + plDesc + ")Z")
                .iconst(1).ireturn().finish();

        // IInventory: openInventory() / closeInventory() -> void
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvOpen17, "()V").vreturn().finish();
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvClose17, "()V").vreturn().finish();

        // IInventory: isItemValidForSlot(int, ItemStack) -> boolean
        cw.method(ClassWriter8.ACC_PUBLIC, s.mInvValid17, "(I" + isDesc + ")Z")
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").iload(1).aload(2)
                .invokestatic(INTERNAL_FACTORY, "tile17IsValid", "(Ljava/lang/Object;IILjava/lang/Object;)Z")
                .ireturn().finish();

        return cw.toByteArray();
    }

    /**
     * Generates a Java 8 {@code enum} implementing Minecraft's {@code StringRepresentable} interface
     * for {@link #PROP_ENUM} block-state properties declared in {@code TBL_STATE_PROP}.
     */
    public static byte[] generateStringRepresentableEnum(
            String internalName,
            String stringRepIface,
            String getSerializedNameMethod,
            String[] values) {
        Objects.requireNonNull(internalName, "internalName");
        Objects.requireNonNull(stringRepIface, "stringRepIface");
        Objects.requireNonNull(getSerializedNameMethod, "getSerializedNameMethod");
        if (values == null || values.length == 0) {
            throw new IllegalArgumentException("enum property requires at least one value");
        }
        String self = toInternal(internalName);
        String selfDesc = "L" + self + ";";
        String arrDesc = "[" + selfDesc;
        String iface = toInternal(stringRepIface);
        ClassWriter8 cw = new ClassWriter8(self, "java/lang/Enum", new String[] { iface },
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL | ClassWriter8.ACC_SUPER | ClassWriter8.ACC_ENUM);

        String[] constNames = new String[values.length];
        Map<String, Integer> seen = new HashMap<String, Integer>();
        for (int i = 0; i < values.length; i++) {
            String base = sanitizeEnumConst(values[i], i);
            Integer prev = seen.get(base);
            String cname;
            if (prev == null) {
                cname = base;
                seen.put(base, Integer.valueOf(1));
            } else {
                int n = prev.intValue() + 1;
                seen.put(base, Integer.valueOf(n));
                cname = base + "_" + n;
            }
            constNames[i] = cname;
            cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_STATIC
                    | ClassWriter8.ACC_FINAL | ClassWriter8.ACC_ENUM, cname, selfDesc);
        }
        cw.addField(ClassWriter8.ACC_PRIVATE | ClassWriter8.ACC_FINAL, "serializedName", "Ljava/lang/String;");
        cw.addField(ClassWriter8.ACC_PRIVATE | ClassWriter8.ACC_STATIC
                | ClassWriter8.ACC_FINAL | ClassWriter8.ACC_SYNTHETIC, "$VALUES", arrDesc);

        // private <init>(String name, int ordinal, String serialized)
        cw.method(ClassWriter8.ACC_PRIVATE, "<init>", "(Ljava/lang/String;ILjava/lang/String;)V")
                .aload(0).aload(1).iload(2)
                .invokespecial("java/lang/Enum", "<init>", "(Ljava/lang/String;I)V")
                .aload(0).aload(3).putfield(self, "serializedName", "Ljava/lang/String;")
                .vreturn().finish();

        // static <clinit>()V
        CodeBuilder8 cl = cw.method(ClassWriter8.ACC_STATIC, "<clinit>", "()V");
        for (int i = 0; i < values.length; i++) {
            cl.newObj(self).dup().ldcString(constNames[i]).iconst(i).ldcString(values[i])
                    .invokespecial(self, "<init>", "(Ljava/lang/String;ILjava/lang/String;)V")
                    .putstatic(self, constNames[i], selfDesc);
        }
        cl.iconst(values.length).anewarray(self);
        for (int i = 0; i < values.length; i++) {
            cl.dup().iconst(i).getstatic(self, constNames[i], selfDesc).aastore();
        }
        cl.putstatic(self, "$VALUES", arrDesc).vreturn().finish();

        // public static Self[] values()
        cw.method(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_STATIC, "values", "()" + arrDesc)
                .getstatic(self, "$VALUES", arrDesc)
                .invokevirtual(arrDesc, "clone", "()Ljava/lang/Object;")
                .checkcast(arrDesc).areturn().finish();

        // public static Self valueOf(String)
        cw.method(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_STATIC, "valueOf", "(Ljava/lang/String;)" + selfDesc)
                .ldcClass(self).aload(0)
                .invokestatic("java/lang/Enum", "valueOf", "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/Enum;")
                .checkcast(self).areturn().finish();

        // public String getSerializedName()
        cw.method(ClassWriter8.ACC_PUBLIC, getSerializedNameMethod, "()Ljava/lang/String;")
                .aload(0).getfield(self, "serializedName", "Ljava/lang/String;")
                .areturn().finish();

        return cw.toByteArray();
    }

    /**
     * Defines {@code bytecode} in a child {@link ClassLoader} of {@code parent}, delegating
     * {@code com.marrow.hostcore.*} to this factory's loader so isolated game/test loaders can
     * still link the runtime trampolines.
     */
    public static Class<?> defineClass(ClassLoader parent, final String name, final byte[] bytecode) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(bytecode, "bytecode");
        final String binaryName = name.replace('/', '.');
        final ClassLoader factoryLoader = ProxyBlockFactory.class.getClassLoader();
        ClassLoader effectiveParent = parent != null ? parent : factoryLoader;
        return new ProxyChildClassLoader(effectiveParent, factoryLoader).define(binaryName, bytecode);
    }

    /** Reusable defining loader that bridges {@code com.marrow.hostcore.*} to the hostcore loader. */
    public static final class ProxyChildClassLoader extends ClassLoader {
        private final ClassLoader hostcoreLoader;

        public ProxyChildClassLoader(ClassLoader parent, ClassLoader hostcoreLoader) {
            super(parent);
            this.hostcoreLoader = hostcoreLoader;
        }

        /** Defines one generated class inside this loader. */
        public Class<?> define(String binaryName, byte[] bytecode) {
            return defineClass(binaryName, bytecode, 0, bytecode.length);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (hostcoreLoader != null && name.startsWith("com.marrow.hostcore.")) {
                return hostcoreLoader.loadClass(name);
            }
            throw new ClassNotFoundException(name);
        }
    }

    private static byte[] generateBlockModern(BlockSpec spec) {
        BlockSymbols s = spec.symbols;
        String self = toInternal(spec.className);
        int tag = spec.mcCode;
        boolean is121 = (tag == MC_1_21_1);

        String[] ifaces = spec.waterlogged
                ? new String[] { s.worldlyContainerHolder, s.simpleWaterloggedBlock }
                : new String[] { s.worldlyContainerHolder };

        ClassWriter8 cw = new ClassWriter8(self, s.block, ifaces,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");

        String propD = "L" + s.blockProperties + ";";
        String stD = "L" + s.blockState + ";";
        String posD = "L" + s.blockPos + ";";
        String bgD = "L" + s.blockGetter + ";";
        String laD = "L" + s.levelAccessor + ";";
        String lvlD = "L" + s.level + ";";
        String slD = "L" + s.serverLevel + ";";
        String ccD = "L" + s.collisionContext + ";";
        String vsD = "L" + s.voxelShape + ";";
        String bldD = "L" + s.stateBuilder + ";";
        String ctxD = "L" + s.blockPlaceContext + ";";
        String fsD = "L" + s.fluidState + ";";
        String wcD = "L" + s.worldlyContainer + ";";
        String dirD = "L" + s.direction + ";";
        String plD = "L" + s.player + ";";
        String leD = "L" + s.livingEntity + ";";
        String isD = "L" + s.itemStack + ";";
        String handD = "L" + s.interactionHand + ";";
        String bhrD = "L" + s.blockHitResult + ";";
        String irD = "L" + s.interactionResult + ";";
        String iirD = "L" + s.itemInteractionResult + ";";

        // public <init>(BlockBehaviour$Properties, int)
        // Assign declared marrowDefId before super.<init> (valid in JVMS 4.10.1.9.putfield on
        // uninitializedThis for fields of the current class) so vanilla Block.<init> calling
        // createBlockStateDefinition sees the real defId without requiring beginBlockInit().
        // After super.<init> builds stateDefinition and seeds defaultBlockState with
        // StateDefinition.any(), apply declared property defaults via registerDefaultState.
        CodeBuilder8 ctor = cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "(" + propD + "I)V");
        ctor.aload(0).iload(2).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).aload(1).iload(2);
        pushStringOrNull(ctor, s.mNoOcclusion);
        ctor.invokestatic(INTERNAL_FACTORY, "applyNoOcclusion",
                        "(Ljava/lang/Object;ILjava/lang/String;)Ljava/lang/Object;")
                .checkcast(s.blockProperties)
                .invokespecial(s.block, "<init>", "(" + propD + ")V")
                .aload(0).iload(2).iconst(tag);
        pushStringOrNull(ctor, s.mDefaultBlockState);
        pushStringOrNull(ctor, s.mRegisterDefaultState);
        pushStringOrNull(ctor, s.mHasProperty);
        pushStringOrNull(ctor, s.mSetValue);
        ctor.invokestatic(INTERNAL_FACTORY, "applyDefaultBlockState",
                        "(Ljava/lang/Object;IILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V")
                .vreturn().finish();

        // protected void createBlockStateDefinition(StateDefinition$Builder)
        cw.method(ClassWriter8.ACC_PROTECTED, s.mCreateStateDef, "(" + bldD + ")V")
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").aload(1).iconst(tag)
                .invokestatic(INTERNAL_FACTORY, "initBlockState", "(Ljava/lang/Object;ILjava/lang/Object;I)V")
                .vreturn().finish();

        // public BlockState getStateForPlacement(BlockPlaceContext)
        String placeDesc = "(" + ctxD + ")" + stD;
        CodeBuilder8 place = cw.method(ClassWriter8.ACC_PUBLIC, s.mGetStateForPlacement, placeDesc);
        Label placeNull = new Label();
        place.aload(0).aload(1).invokespecial(s.block, s.mGetStateForPlacement, placeDesc)
                .astore(2)
                .aload(2).ifnull(placeNull)
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").aload(2).aload(1).iconst(tag)
                .invokestatic(INTERNAL_FACTORY, "getStateForPlacement",
                        "(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/Object;I)Ljava/lang/Object;")
                .checkcast(s.blockState).areturn()
                .bind(placeNull).aconstNull().areturn().finish();

        // protected VoxelShape getShape(BlockState, BlockGetter, BlockPos, CollisionContext)
        String shapeDesc = "(" + stD + bgD + posD + ccD + ")" + vsD;
        emitShapeMethod(cw, self, s.block, s.voxelShape, s.mGetShape, shapeDesc,
                Msh2ShapeReader.OUTLINE, tag);

        // protected VoxelShape getCollisionShape(BlockState, BlockGetter, BlockPos, CollisionContext)
        emitShapeMethod(cw, self, s.block, s.voxelShape, s.mGetCollisionShape, shapeDesc,
                Msh2ShapeReader.COLLISION, tag);

        // public VoxelShape marrowShape() (default outline shape convenience)
        cw.method(ClassWriter8.ACC_PUBLIC, "marrowShape", "()" + vsD)
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aconstNull().iconst(Msh2ShapeReader.OUTLINE).iconst(tag)
                .invokestatic(INTERNAL_FACTORY, "resolveShape",
                        "(Ljava/lang/Object;ILjava/lang/Object;II)Ljava/lang/Object;")
                .checkcast(s.voxelShape).areturn().finish();

        // public WorldlyContainer getContainer(BlockState, LevelAccessor, BlockPos)
        String contDesc = "(" + stD + laD + posD + ")" + wcD;
        CodeBuilder8 gc = cw.method(ClassWriter8.ACC_PUBLIC, s.mGetContainer, contDesc);
        Label gcRet = new Label();
        gc.aload(0).getfield(self, FIELD_DEF_ID, "I").aload(1).aload(2).aload(3)
                .invokestatic(INTERNAL_BRIDGE, "getProxyContainer",
                        "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;")
                .dup().ifnonnull(gcRet)
                .pop()
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aload(1).aload(2).aload(3).iconst(tag).ldcClass(s.worldlyContainer)
                .invokestatic(INTERNAL_FACTORY, "getOrWrapContainer",
                        "(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;ILjava/lang/Class;)Ljava/lang/Object;")
                .bind(gcRet).checkcast(s.worldlyContainer).areturn().finish();

        if (spec.emitAnalogOutput) {
            // protected boolean hasAnalogOutputSignal(BlockState)
            cw.method(ClassWriter8.ACC_PROTECTED, s.mHasAnalogOutput, "(" + stD + ")Z")
                    .aload(0).getfield(self, FIELD_DEF_ID, "I")
                    .invokestatic(INTERNAL_FACTORY, "hasAnalogOutputSignal", "(I)Z")
                    .ireturn().finish();

            // protected int getAnalogOutputSignal(...)
            if (is121) {
                cw.method(ClassWriter8.ACC_PROTECTED, s.mGetAnalogOutput, "(" + stD + lvlD + posD + ")I")
                        .aload(0).getfield(self, FIELD_DEF_ID, "I")
                        .aload(1).aload(2).aload(3).aconstNull().iconst(tag)
                        .invokestatic(INTERNAL_FACTORY, "getAnalogOutputSignal",
                                "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)I")
                        .ireturn().finish();
            } else {
                cw.method(ClassWriter8.ACC_PROTECTED, s.mGetAnalogOutput, "(" + stD + lvlD + posD + dirD + ")I")
                        .aload(0).getfield(self, FIELD_DEF_ID, "I")
                        .aload(1).aload(2).aload(3).aload(4).iconst(tag)
                        .invokestatic(INTERNAL_FACTORY, "getAnalogOutputSignal",
                                "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)I")
                        .ireturn().finish();
            }
        }

        if (spec.waterlogged) {
            // protected FluidState getFluidState(BlockState)
            String fluidDesc = "(" + stD + ")" + fsD;
            CodeBuilder8 fl = cw.method(ClassWriter8.ACC_PROTECTED, s.mGetFluidState, fluidDesc);
            Label flPass = new Label();
            fl.aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").aload(1).iconst(tag)
                    .invokestatic(INTERNAL_FACTORY, "getFluidState",
                            "(Ljava/lang/Object;ILjava/lang/Object;I)Ljava/lang/Object;")
                    .dup().ifnull(flPass)
                    .checkcast(s.fluidState).areturn()
                    .bind(flPass).pop()
                    .aload(0).aload(1).invokespecial(s.block, s.mGetFluidState, fluidDesc)
                    .areturn().finish();
        }

        // protected ItemInteractionResult/InteractionResult useItemOn(ItemStack, BlockState, Level, BlockPos, Player, InteractionHand, BlockHitResult)
        String useItemDesc = "(" + isD + stD + lvlD + posD + plD + handD + bhrD + ")" + iirD;
        emitInteractMethod(cw, self, s.block, s.itemInteractionResult, s.mUseItemOn, useItemDesc, true, tag);

        // protected InteractionResult useWithoutItem(BlockState, Level, BlockPos, Player, BlockHitResult)
        String useNoItemDesc = "(" + stD + lvlD + posD + plD + bhrD + ")" + irD;
        emitInteractMethod(cw, self, s.block, s.interactionResult, s.mUseWithoutItem, useNoItemDesc, false, tag);

        if (spec.emitLifecycleHooks) {
            // public void setPlacedBy(Level, BlockPos, BlockState, LivingEntity, ItemStack)
            String placedDesc = "(" + lvlD + posD + stD + leD + isD + ")V";
            CodeBuilder8 pb = cw.method(ClassWriter8.ACC_PUBLIC, s.mSetPlacedBy, placedDesc);
            Label pbDone = new Label();
            pb.getstatic(INTERNAL_BRIDGE, "activeHooksMask", "J")
                    .ldcLong(HostAbi.HOOK_BLOCK_PLACE).land().lconst0().lcmp().ifeq(pbDone)
                    .aload(0).getfield(self, FIELD_DEF_ID, "I")
                    .aload(3).aload(1).aload(2).aload(4).aload(5).iconst(tag)
                    .invokestatic(INTERNAL_BRIDGE, "onBlockPlace",
                            "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V")
                    .bind(pbDone)
                    .aload(0).aload(1).aload(2).aload(3).aload(4).aload(5)
                    .invokespecial(s.block, s.mSetPlacedBy, placedDesc)
                    .vreturn().finish();

            // protected void onRemove (1.21.1) / affectNeighborsAfterRemoval (26.1.2)
            String remDesc = is121
                    ? "(" + stD + lvlD + posD + stD + "Z)V"
                    : "(" + stD + slD + posD + "Z)V";
            CodeBuilder8 rm = cw.method(ClassWriter8.ACC_PROTECTED, s.mOnRemove, remDesc);
            Label rmDone = new Label();
            rm.getstatic(INTERNAL_BRIDGE, "activeHooksMask", "J")
                    .ldcLong(HostAbi.HOOK_BLOCK_BREAK).land().lconst0().lcmp().ifeq(rmDone);
            if (is121) {
                Label rmFire = new Label();
                rm.aload(4).ifnull(rmFire)
                        .aload(4).invokevirtual(s.blockState, s.mStateGetBlock, "()L" + s.block + ";")
                        .aload(0).ifAcmpeq(rmDone)
                        .bind(rmFire);
            }
            rm.aload(0).getfield(self, FIELD_DEF_ID, "I")
                    .aload(1).aload(2).aload(3).iload(is121 ? 5 : 4).iconst(tag)
                    .invokestatic(INTERNAL_BRIDGE, "onBlockBreak",
                            "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;ZI)V")
                    .bind(rmDone)
                    .aload(0).aload(1).aload(2).aload(3);
            if (is121) {
                rm.aload(4).iload(5);
            } else {
                rm.iload(4);
            }
            rm.invokespecial(s.block, s.mOnRemove, remDesc).vreturn().finish();
        }

        return cw.toByteArray();
    }

    private static void emitShapeMethod(
            ClassWriter8 cw,
            String self,
            String superCls,
            String voxelShape,
            String methodName,
            String desc,
            int channel,
            int tag) {
        CodeBuilder8 b = cw.method(ClassWriter8.ACC_PROTECTED, methodName, desc);
        Label pass = new Label();
        b.aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aload(1).iconst(channel).iconst(tag)
                .invokestatic(INTERNAL_FACTORY, "resolveShape",
                        "(Ljava/lang/Object;ILjava/lang/Object;II)Ljava/lang/Object;")
                .dup().ifnull(pass)
                .checkcast(voxelShape).areturn()
                .bind(pass).pop()
                .aload(0).aload(1).aload(2).aload(3).aload(4)
                .invokespecial(superCls, methodName, desc)
                .areturn().finish();
    }

    private static void emitInteractMethod(
            ClassWriter8 cw,
            String self,
            String superCls,
            String retType,
            String methodName,
            String desc,
            boolean isItemOn,
            int tag) {
        CodeBuilder8 b = cw.method(ClassWriter8.ACC_PROTECTED, methodName, desc);
        Label succ = new Label();
        Label resolve = new Label();
        Label popPass = new Label();
        Label pass = new Label();

        b.getstatic(INTERNAL_BRIDGE, "activeHooksMask", "J")
                .ldcLong(HostAbi.HOOK_BLOCK_INTERACT).land().lconst0().lcmp().ifeq(pass)
                .aload(0).getfield(self, FIELD_DEF_ID, "I");
        if (isItemOn) {
            b.aload(1).aload(2).aload(3).aload(4).aload(5).aload(6).aload(7);
        } else {
            b.aconstNull().aload(1).aload(2).aload(3).aload(4).aconstNull().aload(5);
        }
        b.iconst(tag)
                .invokestatic(INTERNAL_BRIDGE, "onBlockInteract",
                        "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)I")
                .dup().iconst(HostAbi.OUT_CANCEL_INTERACT).iand().ifne(succ)
                .iconst(HostAbi.OUT_CANCEL_EVENT).iand().ifeq(pass)
                .iconst(INTERACT_CODE_CONSUME).gotoLabel(resolve)
                .bind(succ).pop().iconst(isItemOn ? INTERACT_CODE_ITEM_SUCCESS : INTERACT_CODE_SUCCESS)
                .bind(resolve)
                .iconst(isItemOn ? 1 : 0).iconst(tag).ldcClass(retType)
                .invokestatic(INTERNAL_FACTORY, "resolveInteractionResult", "(IZILjava/lang/Class;)Ljava/lang/Object;")
                .dup().ifnull(popPass)
                .checkcast(retType).areturn()
                .bind(popPass).pop()
                .bind(pass)
                .aload(0);
        int argCount = isItemOn ? 7 : 5;
        for (int i = 1; i <= argCount; i++) {
            b.aload(i);
        }
        b.invokespecial(superCls, methodName, desc).areturn().finish();
    }

    private static byte[] generateBlock17(BlockSpec spec) {
        BlockSymbols s = spec.symbols;
        String self = toInternal(spec.className);
        String[] ifaces = new String[] { s.tileEntityProvider17 };
        ClassWriter8 cw = new ClassWriter8(self, s.block, ifaces,
                ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_SUPER);
        cw.addField(ClassWriter8.ACC_PUBLIC | ClassWriter8.ACC_FINAL, FIELD_DEF_ID, "I");
        cw.addField(ClassWriter8.ACC_PRIVATE | ClassWriter8.ACC_FINAL, "marrowOpaque", "Z");
        cw.addField(ClassWriter8.ACC_PRIVATE | ClassWriter8.ACC_FINAL, "marrowRenderPass", "I");

        String matD = "L" + s.material17 + ";";
        String wD = "L" + s.world17 + ";";
        String baD = "L" + s.blockAccess17 + ";";
        String aabbD = "L" + s.aabb17 + ";";
        String teD = "L" + s.tileEntity17 + ";";
        String plD = "L" + s.player + ";";
        String blkD = "L" + s.block + ";";

        // public <init>(Material, int)
        cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "(" + matD + "I)V")
                .aload(0).aload(1).iload(2).iconst(1).iconst(0)
                .invokespecial(self, "<init>", "(" + matD + "IZI)V")
                .vreturn().finish();

        // public <init>(Material, int, boolean, int)
        // Assign declared proxy fields before super.<init> so 1.7.10 Block.<init> sees the true
        // marrowOpaque value via isOpaqueCube() when caching opaque and lightOpacity (aji.r).
        cw.method(ClassWriter8.ACC_PUBLIC, "<init>", "(" + matD + "IZI)V")
                .aload(0).iload(2).putfield(self, FIELD_DEF_ID, "I")
                .aload(0).iload(2).iload(3)
                .invokestatic(INTERNAL_FACTORY, "resolveOpaque17", "(IZ)Z")
                .putfield(self, "marrowOpaque", "Z")
                .aload(0).iload(2).iload(4)
                .invokestatic(INTERNAL_FACTORY, "resolveRenderPass17", "(II)I")
                .putfield(self, "marrowRenderPass", "I")
                .aload(0).aload(1).invokespecial(s.block, "<init>", "(" + matD + ")V")
                .vreturn().finish();

        // isOpaqueCube / renderAsNormalBlock / getRenderBlockPass
        cw.method(ClassWriter8.ACC_PUBLIC, s.mOpaque17, "()Z")
                .aload(0).getfield(self, "marrowOpaque", "Z").ireturn().finish();
        cw.method(ClassWriter8.ACC_PUBLIC, s.mNormal17, "()Z")
                .aload(0).getfield(self, "marrowOpaque", "Z").ireturn().finish();
        cw.method(ClassWriter8.ACC_PUBLIC, s.mRenderPass17, "()I")
                .aload(0).getfield(self, "marrowRenderPass", "I").ireturn().finish();

        // ITileEntityProvider: createNewTileEntity(World, int) -> TileEntity
        cw.method(ClassWriter8.ACC_PUBLIC, s.mCreateTile17, "(" + wD + "I)" + teD)
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I").aload(1).iload(2).ldcClass(s.tileEntity17)
                .invokestatic(INTERNAL_FACTORY, "createTileEntity17",
                        "(Ljava/lang/Object;ILjava/lang/Object;ILjava/lang/Class;)Ljava/lang/Object;")
                .checkcast(s.tileEntity17).areturn().finish();

        // hasComparatorInputOverride() -> boolean
        cw.method(ClassWriter8.ACC_PUBLIC, s.mHasAnalogOutput, "()Z")
                .aload(0).getfield(self, FIELD_DEF_ID, "I")
                .invokestatic(INTERNAL_FACTORY, "hasAnalogOutputSignal", "(I)Z")
                .ireturn().finish();

        // getComparatorInputOverride(World, int, int, int, int) -> int
        cw.method(ClassWriter8.ACC_PUBLIC, s.mGetAnalogOutput, "(" + wD + "IIII)I")
                .aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aload(1).iload(2).iload(3).iload(4).iload(5)
                .invokestatic(INTERNAL_FACTORY, "getAnalogOutputSignal17", "(ILjava/lang/Object;IIII)I")
                .ireturn().finish();

        // onBlockPlaced(World, int, int, int, int, float, float, float, int) -> int
        cw.method(ClassWriter8.ACC_PUBLIC, s.mOnBlockPlaced17, "(" + wD + "IIIIFFFI)I")
                .aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aload(1).iload(2).iload(3).iload(4).iload(5)
                .fload(6).fload(7).fload(8).iload(9)
                .invokestatic(INTERNAL_FACTORY, "onBlockPlaced17", "(ILjava/lang/Object;IIIIFFFI)I")
                .ireturn().finish();

        // setBlockBoundsBasedOnState(IBlockAccess, int, int, int) -> void
        cw.method(ClassWriter8.ACC_PUBLIC, s.mSetBounds17, "(" + baD + "III)V")
                .aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aload(1).iload(2).iload(3).iload(4)
                .invokestatic(INTERNAL_FACTORY, "updateBounds17", "(Ljava/lang/Object;ILjava/lang/Object;III)V")
                .vreturn().finish();

        // getCollisionBoundingBoxFromPool(World, int, int, int) -> AxisAlignedBB
        String colDesc = "(" + wD + "III)" + aabbD;
        CodeBuilder8 col = cw.method(ClassWriter8.ACC_PUBLIC, s.mGetCollision17, colDesc);
        Label colPass = new Label();
        col.aload(0).aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aload(1).iload(2).iload(3).iload(4).ldcClass(s.aabb17)
                .invokestatic(INTERNAL_FACTORY, "getCollisionBox17",
                        "(Ljava/lang/Object;ILjava/lang/Object;IIILjava/lang/Class;)Ljava/lang/Object;")
                .dup().getstatic(INTERNAL_FACTORY, "COLLISION_BOX_17_FALLBACK", "Ljava/lang/Object;")
                .ifAcmpeq(colPass)
                .checkcast(s.aabb17).areturn()
                .bind(colPass).pop()
                .aload(0).aload(1).iload(2).iload(3).iload(4)
                .invokespecial(s.block, s.mGetCollision17, colDesc)
                .areturn().finish();

        // onBlockActivated(World, int, int, int, EntityPlayer, int, float, float, float) -> boolean
        CodeBuilder8 act = cw.method(ClassWriter8.ACC_PUBLIC, s.mOnActivated17, "(" + wD + "III" + plD + "IFFF)Z");
        Label actPass = new Label();
        act.getstatic(INTERNAL_BRIDGE, "activeHooksMask", "J")
                .ldcLong(HostAbi.HOOK_BLOCK_INTERACT).land().lconst0().lcmp().ifeq(actPass)
                .aload(0).getfield(self, FIELD_DEF_ID, "I")
                .aconstNull().aconstNull().aload(1);
        emitIntPosArray(act, 2, 3, 4);
        act.aload(5).aconstNull().iload(6)
                .invokestatic("java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;")
                .iconst(MC_1_7_10)
                .invokestatic(INTERNAL_BRIDGE, "onBlockInteract",
                        "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)I")
                .invokestatic(INTERNAL_BRIDGE, "isInteractCancelled", "(I)Z")
                .ireturn()
                .bind(actPass).iconst(0).ireturn().finish();

        if (spec.emitLifecycleHooks) {
            // onBlockAdded(World, int, int, int) -> void
            CodeBuilder8 add = cw.method(ClassWriter8.ACC_PUBLIC, s.mOnAdded17, "(" + wD + "III)V");
            Label addDone = new Label();
            add.getstatic(INTERNAL_BRIDGE, "activeHooksMask", "J")
                    .ldcLong(HostAbi.HOOK_BLOCK_PLACE).land().lconst0().lcmp().ifeq(addDone)
                    .aload(0).getfield(self, FIELD_DEF_ID, "I").aconstNull().aload(1);
            emitIntPosArray(add, 2, 3, 4);
            add.aconstNull().aconstNull().iconst(MC_1_7_10)
                    .invokestatic(INTERNAL_BRIDGE, "onBlockPlace",
                            "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;I)V")
                    .bind(addDone).vreturn().finish();

            // breakBlock(World, int, int, int, Block, int) -> void
            String brkDesc = "(" + wD + "III" + blkD + "I)V";
            CodeBuilder8 brk = cw.method(ClassWriter8.ACC_PUBLIC, s.mBreakBlock17, brkDesc);
            Label brkDone = new Label();
            brk.getstatic(INTERNAL_BRIDGE, "activeHooksMask", "J")
                    .ldcLong(HostAbi.HOOK_BLOCK_BREAK).land().lconst0().lcmp().ifeq(brkDone)
                    .aload(0).getfield(self, FIELD_DEF_ID, "I").aload(5).aload(1);
            emitIntPosArray(brk, 2, 3, 4);
            brk.iconst(0).iconst(MC_1_7_10)
                    .invokestatic(INTERNAL_BRIDGE, "onBlockBreak",
                            "(ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;ZI)V")
                    .bind(brkDone)
                    .aload(0).aload(1).iload(2).iload(3).iload(4).aload(5).iload(6)
                    .invokespecial(s.block, s.mBreakBlock17, brkDesc)
                    .vreturn().finish();
        }

        return cw.toByteArray();
    }

    private static void emitIntPosArray(CodeBuilder8 b, int xLocal, int yLocal, int zLocal) {
        b.iconst(3).newarray(ClassWriter8.T_INT)
                .dup().iconst(0).iload(xLocal).iastore()
                .dup().iconst(1).iload(yLocal).iastore()
                .dup().iconst(2).iload(zLocal).iastore();
    }

    // -----------------------------------------------------------------------
    // MCNT v1 TBL_STATE_PROP + trailing MBSP linkage reader
    // -----------------------------------------------------------------------

    /**
     * Parses {@code TBL_STATE_PROP} (table 15, stride 32) and the optional trailing 8-byte-aligned
     * {@code MBSP} CSR linkage table from an {@code MCNT} v1 binary image, matching
     * {@code packages/game/content/codec.blood}.
     *
     * @throws IllegalArgumentException if the MCNT envelope, {@code TBL_STATE_PROP}, or {@code MBSP} is invalid
     */
    public static StatePropTable parseStatePropsFromMcnt(byte[] raw) {
        if (raw == null || raw.length < MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("invalid MCNT: truncated header");
        }
        if (le32(raw, 0) != MCNT_MAGIC) {
            throw new IllegalArgumentException("invalid MCNT: bad magic");
        }
        if (le32(raw, 4) != MCNT_VERSION) {
            throw new IllegalArgumentException("invalid MCNT: unsupported version");
        }
        int hdrFlags = le32(raw, 8);
        if (le32(raw, 12) != MCNT_TABLE_COUNT) {
            throw new IllegalArgumentException("invalid MCNT: bad table count");
        }
        long total = le64(raw, 16);
        if (total < MCNT_HEADER_AND_DIR_BYTES || total > raw.length) {
            throw new IllegalArgumentException("invalid MCNT: bad total length");
        }
        long poolOff = Integer.toUnsignedLong(le32(raw, 24));
        long poolLen = Integer.toUnsignedLong(le32(raw, 28));
        checkMcntRange(poolOff, poolLen, total, "string pool");
        long maxEnd = poolLen > 0L ? poolOff + poolLen : MCNT_HEADER_AND_DIR_BYTES;

        long blkOff = 0L;
        long blkCnt = 0L;
        long spOff = 0L;
        long spCnt = 0L;
        for (int t = 0; t < MCNT_TABLE_COUNT; t++) {
            int base = MCNT_HEADER_BYTES + t * MCNT_DIR_ENTRY_BYTES;
            long off = Integer.toUnsignedLong(le32(raw, base));
            long cnt = Integer.toUnsignedLong(le32(raw, base + 4));
            long stride = Integer.toUnsignedLong(le32(raw, base + 8));
            if (stride != 0L && cnt > total / stride) {
                throw new IllegalArgumentException("invalid MCNT: table " + t + " size overflow");
            }
            long bytes = cnt * stride;
            checkMcntRange(off, bytes, total, "table " + t);
            if (bytes > 0L && off + bytes > maxEnd) {
                maxEnd = off + bytes;
            }
            if (t == TBL_BLOCK) {
                if (cnt > 0L && stride != STRIDE_BLOCK) {
                    throw new IllegalArgumentException("invalid MCNT: bad TBL_BLOCK stride " + stride);
                }
                blkOff = off;
                blkCnt = cnt;
            } else if (t == TBL_STATE_PROP) {
                if (cnt > 0L && stride != STRIDE_STATE_PROP) {
                    throw new IllegalArgumentException("invalid MCNT: bad TBL_STATE_PROP stride " + stride);
                }
                spOff = off;
                spCnt = cnt;
            }
        }

        int po = (int) poolOff;
        int pl = (int) poolLen;
        int propCount = (int) spCnt;
        StatePropDef[] props = propCount == 0 ? EMPTY_PROPS : new StatePropDef[propCount];
        for (int i = 0; i < propCount; i++) {
            int at = (int) spOff + i * STRIDE_STATE_PROP;
            long idHash = le64(raw, at);
            int nameOff = le32(raw, at + 8);
            int nameLen = le32(raw, at + 12);
            int valOff = le32(raw, at + 16);
            int valLen = le32(raw, at + 20);
            int kind = raw[at + 24] & 0xFF;
            int bitWidth = raw[at + 25] & 0xFF;
            int valueCount = le16u(raw, at + 26);
            short minVal = (short) le16u(raw, at + 28);
            int defaultVal = le16u(raw, at + 30);
            String fullId = readUtf8Checked(raw, po, pl, nameOff, nameLen);
            String valuesCsv = readUtf8Checked(raw, po, pl, valOff, valLen);
            String[] enumValues = splitCsv(valuesCsv);
            props[i] = new StatePropDef(i, idHash, fullId, shortPropName(fullId),
                    kind, bitWidth, valueCount, minVal, defaultVal, enumValues);
        }

        int blockCount = (int) blkCnt;
        int[] blockStateBits = new int[blockCount];
        int[] blockFlags = new int[blockCount];
        String[] blockIds = new String[blockCount];
        int[] blockRenderLayers = new int[blockCount];
        for (int bi = 0; bi < blockCount; bi++) {
            int at = (int) blkOff + bi * STRIDE_BLOCK;
            int nameOff = le32(raw, at + 8);
            int nameLen = le32(raw, at + 12);
            if (nameLen > 0 && nameOff >= 0 && nameOff <= pl && nameLen <= pl - nameOff
                    && isValidUtf8(raw, po + nameOff, nameLen)) {
                blockIds[bi] = new String(raw, po + nameOff, nameLen, StandardCharsets.UTF_8);
            } else {
                blockIds[bi] = "";
            }
            blockRenderLayers[bi] = raw[at + 26] & 0xFF;
            blockStateBits[bi] = le16u(raw, at + 30);
            blockFlags[bi] = le32(raw, at + 32);
        }

        Map<Integer, StatePropDef[]> blockProps = new LinkedHashMap<Integer, StatePropDef[]>();
        if ((hdrFlags & MCNT_FLAG_BLOCK_STATE_PROPS) != 0) {
            long msh2Start = -1L;
            long msh2End = -1L;
            if ((hdrFlags & MCNT_FLAG_BLOCK_SHAPES_V2) != 0) {
                long mOff = Integer.toUnsignedLong(le32(raw, MCNT_MSH2_DIR_EXT_OFF));
                if (mOff >= MCNT_HEADER_AND_DIR_BYTES && mOff <= total - Msh2ShapeReader.MIN_BYTES) {
                    long mEntries = Integer.toUnsignedLong(le32(raw, (int) mOff + 8));
                    long mBoxes = Integer.toUnsignedLong(le32(raw, (int) mOff + 12));
                    msh2Start = mOff;
                    msh2End = mOff + Msh2ShapeReader.HEADER_BYTES
                            + mEntries * Msh2ShapeReader.INDEX_ENTRY_BYTES
                            + mBoxes * Msh2ShapeReader.BOX_BYTES
                            + Msh2ShapeReader.CRC_BYTES;
                }
            }

            long extOff = Integer.toUnsignedLong(le32(raw, MCNT_MBSP_DIR_EXT_OFF));
            if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total
                    || MBSP_HEADER_BYTES > total - extOff) {
                throw new IllegalArgumentException("invalid MCNT: MBSP offset out of bounds");
            }
            int base = (int) extOff;
            if (le32(raw, base) != MBSP_MAGIC) {
                throw new IllegalArgumentException("invalid MBSP: bad magic");
            }
            long entryCount = Integer.toUnsignedLong(le32(raw, base + 4));
            int stride = le32(raw, base + 8);
            if (stride != MBSP_ENTRY_BYTES) {
                throw new IllegalArgumentException("invalid MBSP: bad stride " + stride);
            }
            long indexCount = Integer.toUnsignedLong(le32(raw, base + 12));
            if (entryCount > blkCnt || indexCount > MBSP_MAX_INDEX_COUNT) {
                throw new IllegalArgumentException("invalid MBSP: counts out of bounds");
            }
            long mbspLen = MBSP_HEADER_BYTES + entryCount * MBSP_ENTRY_BYTES + indexCount * MBSP_INDEX_BYTES;
            if (mbspLen > total - extOff) {
                throw new IllegalArgumentException("invalid MBSP: exceeds MCNT total length");
            }
            if (msh2Start >= 0L && extOff < msh2End && extOff + mbspLen > msh2Start) {
                throw new IllegalArgumentException("invalid MCNT: MBSP overlaps MSH2");
            }

            int entriesOff = base + MBSP_HEADER_BYTES;
            int idxPoolOff = entriesOff + (int) entryCount * MBSP_ENTRY_BYTES;
            int[] pool = new int[(int) indexCount];
            for (int pi = 0; pi < pool.length; pi++) {
                long pidx = Integer.toUnsignedLong(le32(raw, idxPoolOff + pi * MBSP_INDEX_BYTES));
                if (pidx >= spCnt) {
                    throw new IllegalArgumentException("invalid MBSP: property index out of range " + pidx);
                }
                pool[pi] = (int) pidx;
            }

            long prevBlk = -1L;
            for (int ei = 0; ei < (int) entryCount; ei++) {
                int rec = entriesOff + ei * MBSP_ENTRY_BYTES;
                long curBlk = Integer.toUnsignedLong(le32(raw, rec));
                if (curBlk >= blkCnt || (ei > 0 && curBlk <= prevBlk)) {
                    throw new IllegalArgumentException("invalid MBSP: block index out of order or range " + curBlk);
                }
                int pStart = le16u(raw, rec + 4);
                int pCnt = raw[rec + 6] & 0xFF;
                int reserved = raw[rec + 7] & 0xFF;
                if (reserved != 0) {
                    throw new IllegalArgumentException("invalid MBSP: non-zero reserved byte at entry " + ei);
                }
                if (pCnt == 0 && pStart != 0) {
                    throw new IllegalArgumentException("invalid MBSP: non-zero start for empty span at entry " + ei);
                }
                if (pCnt > MBSP_MAX_BLOCK_PROPS || pStart > pool.length || pCnt > pool.length - pStart) {
                    throw new IllegalArgumentException("invalid MBSP: span out of bounds at entry " + ei);
                }
                StatePropDef[] linked = pCnt == 0 ? EMPTY_PROPS : new StatePropDef[pCnt];
                for (int k = 0; k < pCnt; k++) {
                    linked[k] = props[pool[pStart + k]];
                }
                blockProps.put(Integer.valueOf((int) curBlk), linked);
                prevBlk = curBlk;
            }
        }

        return new StatePropTable(props, blockStateBits, blockFlags, blockIds, blockRenderLayers, blockProps);
    }

    // -----------------------------------------------------------------------
    // Runtime registration and configuration API
    // -----------------------------------------------------------------------

    /**
     * Sets an optional thread-local pending {@code defId} override visible during {@code Block.<init>}.
     * Generated {@code ProxyBlock_*} constructors assign {@code marrowDefId} before calling
     * {@code super.<init>}, so callers only need this to override {@code defId} explicitly.
     */
    public static void beginBlockInit(int defId) {
        PENDING_DEF_ID.set(Integer.valueOf(defId));
        PENDING_INIT_PROPS.remove();
    }

    /** Clears the thread-local pending {@code defId} after {@code Block.<init>} completes. */
    public static void endBlockInit() {
        PENDING_DEF_ID.remove();
        PENDING_INIT_PROPS.remove();
    }

    /**
     * Installs or clears the {@link SymbolTable} used for runtime default-state binding on
     * {@code mcCode} (populated automatically by {@link BlockSymbols#forVersion}).
     */
    public static void setSymbols(int mcCode, SymbolTable symbols) {
        Integer key = Integer.valueOf(mcCode);
        if (symbols == null) {
            SYMBOLS_BY_VERSION.remove(key);
        } else {
            SYMBOLS_BY_VERSION.put(key, symbols);
        }
    }

    /** Registers dynamic block-state metadata for {@code spec.defId}. */
    public static void registerBlockState(BlockStateSpec spec) {
        Objects.requireNonNull(spec, "spec");
        BLOCK_STATES.put(Integer.valueOf(spec.defId), spec);
        BOUND_STATE_PROPS.remove(Integer.valueOf(spec.defId));
        if ((spec.flags & BLK_EMITS_REDSTONE) != 0) {
            ANALOG_SIGNALS.put(Integer.valueOf(spec.defId), Boolean.TRUE);
        }
    }

    /** Returns the registered {@link BlockStateSpec} for {@code defId}, or {@code null} if absent. */
    public static BlockStateSpec getBlockStateSpec(int defId) {
        return BLOCK_STATES.get(Integer.valueOf(defId));
    }

    /** Parses and registers every block's state bits, flags, ID, render layer, and {@code MBSP} properties from {@code mcntRaw}. */
    public static StatePropTable registerStatePropsFromMcnt(byte[] mcntRaw) {
        StatePropTable table = parseStatePropsFromMcnt(mcntRaw);
        for (int bi = 0; bi < table.blockCount(); bi++) {
            int sb = table.blockStateBits(bi);
            int fl = table.blockFlags(bi);
            String id = table.blockId(bi);
            int rl = table.blockRenderLayer(bi);
            StatePropDef[] props = table.propertiesForBlock(bi);
            if (sb != 0 || fl != 0 || props.length > 0 || !id.isEmpty() || rl != RENDER_SOLID) {
                registerBlockState(new BlockStateSpec(bi, sb, fl, props, id, rl));
            }
        }
        return table;
    }

    /** Marks {@code defId} as backed by a custom model loader so {@code noOcclusion()} is enforced. */
    public static void registerCustomLoaderBlock(int defId) {
        CUSTOM_LOADER_BLOCKS.put(Integer.valueOf(defId), Boolean.TRUE);
    }

    private static String blockIdPathLower(String blockId) {
        if (blockId == null || blockId.isEmpty()) {
            return "";
        }
        int col = blockId.indexOf(':');
        return (col >= 0 ? blockId.substring(col + 1) : blockId).toLowerCase(Locale.ROOT);
    }

    private static boolean containsAnyToken(String path, String[] tokens) {
        for (int i = 0; i < tokens.length; i++) {
            if (path.contains(tokens[i])) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns {@code true} when {@code blockId} matches a known non-occluding block family
     * (such as {@code disk_drive}, {@code cable}, {@code fluid_tank}, {@code capacitor_bank},
     * {@code energy_cube}, {@code wind_generator}, {@code conduit}, {@code glass}, or {@code bars}).
     */
    public static boolean isNonOccludingBlockId(String blockId) {
        String path = blockIdPathLower(blockId);
        return !path.isEmpty() && containsAnyToken(path, NON_OCCLUDING_ID_TOKENS);
    }

    /**
     * Resolves the effective client render layer ({@link #RENDER_SOLID}, {@link #RENDER_CUTOUT},
     * or {@link #RENDER_TRANSLUCENT}) from an explicit {@code renderLayer} and block identifier.
     *
     * <p>An explicit {@link #RENDER_CUTOUT} or {@link #RENDER_TRANSLUCENT} value is preserved.
     * Otherwise known translucent tokens ({@code glass}, {@code quartz}) resolve to
     * {@link #RENDER_TRANSLUCENT} and cutout tokens ({@code fluid_tank}, {@code laser_node},
     * {@code laser_connector}, {@code bars}, {@code cold_fire}, {@code cable}, {@code conduit})
     * resolve to {@link #RENDER_CUTOUT}.
     */
    public static int resolveClientRenderLayer(int explicitRenderLayer, String blockId) {
        if (explicitRenderLayer == RENDER_CUTOUT || explicitRenderLayer == RENDER_TRANSLUCENT) {
            return explicitRenderLayer;
        }
        String path = blockIdPathLower(blockId);
        if (path.isEmpty()) {
            return RENDER_SOLID;
        }
        if (containsAnyToken(path, TRANSLUCENT_ID_TOKENS)) {
            return RENDER_TRANSLUCENT;
        }
        if (containsAnyToken(path, CUTOUT_ID_TOKENS)) {
            return RENDER_CUTOUT;
        }
        return RENDER_SOLID;
    }

    /**
     * Resolves the effective client render layer ({@link #RENDER_SOLID}, {@link #RENDER_CUTOUT},
     * or {@link #RENDER_TRANSLUCENT}) for a registered block {@code defId}.
     */
    public static int resolveClientRenderLayer(int defId) {
        BlockStateSpec spec = BLOCK_STATES.get(Integer.valueOf(defId));
        if (spec == null) {
            return RENDER_SOLID;
        }
        return resolveClientRenderLayer(spec.renderLayer, spec.blockId);
    }

    /**
     * Applies the resolved non-solid client render layer for one proxy {@code block} using only
     * {@link SymbolTable}-resolved Mojang symbols (no hardcoded obfuscated names).
     *
     * <p>On 1.21.1, resolves {@code RenderType.cutout()} or {@code RenderType.translucent()} and
     * registers the block through {@code ItemBlockRenderTypes.setRenderLayer} when mapped or by
     * inserting into {@code ItemBlockRenderTypes.TYPE_BY_BLOCK}. On 26.1.2+, resolves
     * {@code ChunkSectionLayer.CUTOUT} or {@code ChunkSectionLayer.TRANSLUCENT} and applies it
     * through {@code ItemBlockRenderTypes} when present (returning {@code false} safely when the
     * class is absent, such as on vanilla 26.1.2 or dedicated servers). On 1.7.10, render passes
     * are supplied per block by {@link #resolveRenderPass17(int, int)} in the generated
     * {@code getRenderBlockPass()} override.
     *
     * @return {@code true} if a non-solid layer was registered; {@code false} for solid blocks,
     *     1.7.10, or when the target registry is absent or unavailable
     */
    public static boolean applyClientRenderLayer(
            Object block, int defId, int mcVersion, SymbolTable syms, ClassLoader loader, HostDiagRing diag) {
        if (block == null || syms == null) {
            return false;
        }
        int layer = resolveClientRenderLayer(defId);
        if (layer == RENDER_SOLID) {
            return false;
        }
        ClassLoader useLoader = resolveLayerClassLoader(loader, block);
        ClientRenderTarget target = resolveClientRenderTarget(mcVersion, syms, useLoader, diag);
        return target != null && target.apply(block, layer, diag);
    }

    /**
     * Applies resolved non-solid client render layers for every {@code (defId, block)} entry in
     * {@code blocks}, resolving the target render-layer registry at most once.
     *
     * @return number of blocks whose non-solid render layer was applied
     */
    public static int applyAllClientRenderLayers(
            Map<Integer, Object> blocks, int mcVersion, SymbolTable syms, ClassLoader loader, HostDiagRing diag) {
        if (blocks == null || blocks.isEmpty() || syms == null) {
            return 0;
        }
        ClientRenderTarget target = null;
        boolean targetLookedUp = false;
        int applied = 0;
        for (Map.Entry<Integer, Object> entry : blocks.entrySet()) {
            Integer defId = entry.getKey();
            Object block = entry.getValue();
            if (defId == null || block == null) {
                continue;
            }
            int layer = resolveClientRenderLayer(defId.intValue());
            if (layer == RENDER_SOLID) {
                continue;
            }
            if (!targetLookedUp) {
                targetLookedUp = true;
                ClassLoader useLoader = resolveLayerClassLoader(loader, block);
                target = resolveClientRenderTarget(mcVersion, syms, useLoader, diag);
                if (target == null) {
                    return 0;
                }
            }
            if (target.apply(block, layer, diag)) {
                applied++;
            }
        }
        return applied;
    }

    private static ClassLoader resolveLayerClassLoader(ClassLoader loader, Object block) {
        if (loader != null) {
            return loader;
        }
        ClassLoader blockLoader = block.getClass().getClassLoader();
        return blockLoader != null ? blockLoader : ProxyBlockFactory.class.getClassLoader();
    }

    private static ClientRenderTarget resolveClientRenderTarget(
            int mcVersion, SymbolTable syms, ClassLoader loader, HostDiagRing diag) {
        boolean useChunkSectionLayer;
        if (mcVersion == MC_1_21_1) {
            useChunkSectionLayer = false;
        } else if (mcVersion >= SymbolTable.IDENTITY_MIN_MC_CODE) {
            useChunkSectionLayer = true;
        } else {
            return null;
        }
        String ibrtInternal = syms.findClass(MOJANG_ITEM_BLOCK_RENDER_TYPES);
        if (ibrtInternal == null || ibrtInternal.isEmpty()) {
            reportRenderLayer(diag, false, "PROXY_RENDER_LAYER_UNMAPPED",
                    "Missing class mapping for " + MOJANG_ITEM_BLOCK_RENDER_TYPES, null);
            return null;
        }
        Class<?> ibrtClass = loadClassForRenderLayer(ibrtInternal, loader, diag);
        if (ibrtClass == null) {
            return null;
        }
        String layerMojang = useChunkSectionLayer ? MOJANG_CHUNK_SECTION_LAYER : MOJANG_RENDER_TYPE;
        Method setMethod = resolveSetRenderLayerMethod(ibrtClass, syms, loader, layerMojang, diag);
        Map<Object, Object> typeMap = null;
        if (setMethod == null) {
            typeMap = resolveTypeByBlockMap(ibrtClass, syms, diag);
        }
        if (setMethod == null && typeMap == null) {
            reportRenderLayer(diag, false, "PROXY_RENDER_LAYER_UNAVAILABLE",
                    "Neither setRenderLayer nor TYPE_BY_BLOCK is available on " + ibrtClass.getName(), null);
            return null;
        }
        return new ClientRenderTarget(useChunkSectionLayer, syms, loader, setMethod, typeMap);
    }

    private static Class<?> loadClassForRenderLayer(String internalName, ClassLoader loader, HostDiagRing diag) {
        String binaryName = internalName.replace('/', '.');
        try {
            return Class.forName(binaryName, false, loader);
        } catch (ClassNotFoundException e) {
            reportRenderLayer(diag, false, "PROXY_RENDER_LAYER_UNAVAILABLE",
                    "Client render-layer class absent: " + binaryName, null);
            return null;
        } catch (LinkageError | SecurityException e) {
            reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_LOAD_FAIL",
                    "Failed loading client render-layer class " + binaryName, e);
            return null;
        }
    }

    private static Method resolveSetRenderLayerMethod(
            Class<?> ibrtClass, SymbolTable syms, ClassLoader loader, String layerMojang, HostDiagRing diag) {
        String mojangDesc = "(L" + MOJANG_BLOCK + ";L" + layerMojang + ";)V";
        SymbolTable.Entry entry = syms.findMethod(MOJANG_ITEM_BLOCK_RENDER_TYPES, "setRenderLayer", mojangDesc);
        if (entry == null || entry.name().isEmpty()) {
            return null;
        }
        Class<?>[] params;
        try {
            if (!entry.desc().isEmpty() && !entry.isIdentity()) {
                MethodType mt = MethodType.fromMethodDescriptorString(entry.desc(), loader);
                params = mt.parameterArray();
            } else {
                String blkInternal = syms.findClass(MOJANG_BLOCK);
                String layerInternal = syms.findClass(layerMojang);
                if (blkInternal == null || layerInternal == null) {
                    return null;
                }
                params = new Class<?>[] {
                    Class.forName(blkInternal.replace('/', '.'), false, loader),
                    Class.forName(layerInternal.replace('/', '.'), false, loader)
                };
            }
        } catch (ClassNotFoundException | TypeNotPresentException | IllegalArgumentException e) {
            return null;
        } catch (LinkageError | SecurityException e) {
            reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_BIND_FAIL",
                    "Failed resolving setRenderLayer parameter types on " + ibrtClass.getName(), e);
            return null;
        }
        if (params.length != 2) {
            return null;
        }
        Method m = findStaticMethod(ibrtClass, entry.name(), params);
        if (m == null) {
            return null;
        }
        try {
            ensureAccessible(m, m.getModifiers(), m.getDeclaringClass());
            return m;
        } catch (RuntimeException e) {
            reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_BIND_FAIL",
                    "Cannot access setRenderLayer on " + ibrtClass.getName(), e);
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> resolveTypeByBlockMap(
            Class<?> ibrtClass, SymbolTable syms, HostDiagRing diag) {
        SymbolTable.Entry entry = syms.findField(MOJANG_ITEM_BLOCK_RENDER_TYPES, "TYPE_BY_BLOCK");
        if (entry == null || entry.name().isEmpty()) {
            return null;
        }
        Field f = findStaticField(ibrtClass, entry.name());
        if (f == null) {
            return null;
        }
        try {
            ensureAccessible(f, f.getModifiers(), f.getDeclaringClass());
            Object raw = f.get(null);
            if (raw instanceof Map<?, ?>) {
                return (Map<Object, Object>) raw;
            }
            if (raw != null) {
                reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_MAP_TYPE",
                        "TYPE_BY_BLOCK is not a Map: " + raw.getClass().getName(), null);
            }
            return null;
        } catch (Exception | LinkageError e) {
            reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_MAP_FAIL",
                    "Failed reading TYPE_BY_BLOCK on " + ibrtClass.getName(), e);
            return null;
        }
    }

    private static Field findStaticField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers())) {
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
                // Walk superclass chain when field is declared on a parent type.
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Method findStaticMethod(Class<?> cls, String name, Class<?>... params) {
        Class<?> c = cls;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                if (Modifier.isStatic(m.getModifiers())) {
                    return m;
                }
            } catch (NoSuchMethodException ignored) {
                // Walk superclass chain when method is declared on a parent type.
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static void ensureAccessible(AccessibleObject obj, int modifiers, Class<?> owner) {
        if (!Modifier.isPublic(modifiers) || !Modifier.isPublic(owner.getModifiers())) {
            obj.setAccessible(true);
        }
    }

    private static void reportRenderLayer(
            HostDiagRing diag, boolean warn, String code, String message, Throwable err) {
        Throwable cause = (err instanceof InvocationTargetException && err.getCause() != null)
                ? err.getCause() : err;
        String full = cause != null ? (message + ": " + cause) : message;
        if (diag != null) {
            if (warn) {
                diag.warn(code, full);
            } else {
                diag.info(code, full);
            }
        } else if (warn) {
            System.err.println("[Marrow] ProxyBlockFactory." + code + ": " + full);
        }
    }

    private static final class ClientRenderTarget {
        private final boolean useChunkSectionLayer;
        private final SymbolTable syms;
        private final ClassLoader loader;
        private final Method setRenderLayer;
        private final Map<Object, Object> typeByBlock;
        private boolean layerClassLookedUp;
        private Class<?> layerClass;
        private boolean cutoutLookedUp;
        private Object cutoutValue;
        private boolean translucentLookedUp;
        private Object translucentValue;

        ClientRenderTarget(
                boolean useChunkSectionLayer,
                SymbolTable syms,
                ClassLoader loader,
                Method setRenderLayer,
                Map<Object, Object> typeByBlock) {
            this.useChunkSectionLayer = useChunkSectionLayer;
            this.syms = syms;
            this.loader = loader;
            this.setRenderLayer = setRenderLayer;
            this.typeByBlock = typeByBlock;
        }

        boolean apply(Object block, int layer, HostDiagRing diag) {
            Object value = resolveValue(layer, diag);
            if (value == null) {
                return false;
            }
            if (setRenderLayer != null) {
                Class<?>[] pts = setRenderLayer.getParameterTypes();
                if (!pts[0].isInstance(block) || !pts[1].isInstance(value)) {
                    reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_TYPE_MISMATCH",
                            "setRenderLayer expects (" + pts[0].getName() + ", " + pts[1].getName()
                                    + "), got (" + block.getClass().getName() + ", "
                                    + value.getClass().getName() + ")", null);
                    return false;
                }
                try {
                    setRenderLayer.invoke(null, block, value);
                    return true;
                } catch (Exception | LinkageError e) {
                    reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_APPLY_FAIL",
                            "setRenderLayer invocation failed for layer " + layer, e);
                    return false;
                }
            }
            if (typeByBlock != null) {
                try {
                    synchronized (typeByBlock) {
                        typeByBlock.put(block, value);
                    }
                    return true;
                } catch (RuntimeException e) {
                    reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_APPLY_FAIL",
                            "TYPE_BY_BLOCK.put failed for layer " + layer, e);
                    return false;
                }
            }
            return false;
        }

        private Object resolveValue(int layer, HostDiagRing diag) {
            if (layer == RENDER_TRANSLUCENT) {
                if (!translucentLookedUp) {
                    translucentLookedUp = true;
                    translucentValue = loadLayerConstant(true, diag);
                }
                return translucentValue;
            }
            if (layer == RENDER_CUTOUT) {
                if (!cutoutLookedUp) {
                    cutoutLookedUp = true;
                    cutoutValue = loadLayerConstant(false, diag);
                }
                return cutoutValue;
            }
            return null;
        }

        private Object loadLayerConstant(boolean translucent, HostDiagRing diag) {
            String ownerMojang = useChunkSectionLayer ? MOJANG_CHUNK_SECTION_LAYER : MOJANG_RENDER_TYPE;
            if (!layerClassLookedUp) {
                layerClassLookedUp = true;
                String internal = syms.findClass(ownerMojang);
                if (internal == null || internal.isEmpty()) {
                    reportRenderLayer(diag, false, "PROXY_RENDER_LAYER_UNMAPPED",
                            "Missing class mapping for " + ownerMojang, null);
                    return null;
                }
                layerClass = loadClassForRenderLayer(internal, loader, diag);
            }
            if (layerClass == null) {
                return null;
            }
            try {
                if (useChunkSectionLayer) {
                    String fieldName = translucent ? "TRANSLUCENT" : "CUTOUT";
                    SymbolTable.Entry entry = syms.findField(MOJANG_CHUNK_SECTION_LAYER, fieldName);
                    if (entry == null || entry.name().isEmpty()) {
                        reportRenderLayer(diag, false, "PROXY_RENDER_LAYER_UNMAPPED",
                                "Missing field mapping for " + MOJANG_CHUNK_SECTION_LAYER + "." + fieldName, null);
                        return null;
                    }
                    Field f = findStaticField(layerClass, entry.name());
                    if (f == null) {
                        reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_MISSING",
                                "Missing static field " + layerClass.getName() + "." + entry.name(), null);
                        return null;
                    }
                    ensureAccessible(f, f.getModifiers(), f.getDeclaringClass());
                    return f.get(null);
                }
                String methodName = translucent ? "translucent" : "cutout";
                String desc = "()L" + MOJANG_RENDER_TYPE + ";";
                SymbolTable.Entry entry = syms.findMethod(MOJANG_RENDER_TYPE, methodName, desc);
                if (entry == null || entry.name().isEmpty()) {
                    reportRenderLayer(diag, false, "PROXY_RENDER_LAYER_UNMAPPED",
                            "Missing method mapping for " + MOJANG_RENDER_TYPE + "." + methodName, null);
                    return null;
                }
                Method m = findStaticMethod(layerClass, entry.name());
                if (m == null) {
                    reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_MISSING",
                            "Missing static method " + layerClass.getName() + "." + entry.name() + "()", null);
                    return null;
                }
                ensureAccessible(m, m.getModifiers(), m.getDeclaringClass());
                return m.invoke(null);
            } catch (Exception | LinkageError e) {
                reportRenderLayer(diag, true, "PROXY_RENDER_LAYER_LOAD_FAIL",
                        "Failed resolving render-layer constant on " + layerClass.getName(), e);
                return null;
            }
        }
    }

    /**
     * Returns {@code true} when a block definition must disable occlusion ({@code noOcclusion()})
     * to prevent culling adjacent faces and causing X-ray holes.
     */
    public static boolean requiresNoOcclusion(
            int flags, int renderLayer, String blockId, boolean nonFullShape, boolean customLoader) {
        return (flags & BLK_OPAQUE) == 0
                || (flags & BLK_SUB_BOX_SHAPE) != 0
                || renderLayer == RENDER_CUTOUT
                || renderLayer == RENDER_TRANSLUCENT
                || nonFullShape
                || customLoader
                || isNonOccludingBlockId(blockId);
    }

    /**
     * Returns {@code true} when the registered metadata or {@code MSH2} shape for {@code defId}
     * requires {@code BlockBehaviour.Properties.noOcclusion()}.
     */
    public static boolean requiresNoOcclusion(int defId) {
        Integer key = Integer.valueOf(defId);
        boolean customLoader = CUSTOM_LOADER_BLOCKS.containsKey(key);
        Msh2ShapeReader sr = shapeReader;
        boolean hasMsh2 = sr != null && sr.hasShape(defId, Msh2ShapeReader.STATE_DEFAULT, Msh2ShapeReader.OUTLINE);
        BlockStateSpec spec = BLOCK_STATES.get(key);
        if (spec != null) {
            return requiresNoOcclusion(spec.flags, spec.renderLayer, spec.blockId, hasMsh2, customLoader);
        }
        return customLoader || hasMsh2;
    }

    /**
     * Called from generated modern proxy block constructors immediately before {@code super(props)}.
     * Invokes the mapped {@code BlockBehaviour.Properties.noOcclusion()} method when {@code defId}
     * requires non-occluding rendering, returning {@code props} (or its returned instance).
     */
    public static Object applyNoOcclusion(Object props, int defId, String methodName) {
        if (props == null || methodName == null || methodName.isEmpty() || !requiresNoOcclusion(defId)) {
            return props;
        }
        Method m = resolveNoOcclusionMethod(props.getClass(), methodName);
        if (m == null) {
            return props;
        }
        try {
            Object updated = m.invoke(props);
            return updated != null ? updated : props;
        } catch (ReflectiveOperationException e) {
            logWarn("applyNoOcclusion(" + methodName + ")", e);
            return props;
        }
    }

    /**
     * Called from generated 1.7.10 proxy block constructors to clear {@code isOpaqueCube()} for
     * blocks whose registered metadata marks them non-occluding.
     */
    public static boolean resolveOpaque17(int defId, boolean requestedOpaque) {
        if (!requestedOpaque) {
            return false;
        }
        Integer key = Integer.valueOf(defId);
        if (CUSTOM_LOADER_BLOCKS.containsKey(key)) {
            return false;
        }
        BlockStateSpec spec = BLOCK_STATES.get(key);
        if (spec != null && ((spec.flags & BLK_SUB_BOX_SHAPE) != 0
                || spec.renderLayer == RENDER_CUTOUT
                || spec.renderLayer == RENDER_TRANSLUCENT
                || isNonOccludingBlockId(spec.blockId))) {
            return false;
        }
        return true;
    }

    /**
     * Called from generated 1.7.10 proxy block constructors to supply the
     * {@code Block.getRenderBlockPass()} value ({@code 1} for translucent blocks, otherwise
     * {@code requestedPass}).
     */
    public static int resolveRenderPass17(int defId, int requestedPass) {
        if (requestedPass == 1) {
            return 1;
        }
        return resolveClientRenderLayer(defId) == RENDER_TRANSLUCENT ? 1 : requestedPass;
    }

    private static Method resolveNoOcclusionMethod(Class<?> cls, String methodName) {
        ConcurrentHashMap<String, Object> byName;
        synchronized (NO_OCCLUSION_METHOD_CACHE) {
            byName = NO_OCCLUSION_METHOD_CACHE.get(cls);
            if (byName == null) {
                byName = new ConcurrentHashMap<String, Object>();
                NO_OCCLUSION_METHOD_CACHE.put(cls, byName);
            }
        }
        Object cached = byName.get(methodName);
        if (cached != null) {
            return cached == NO_METHOD_SENTINEL ? null : (Method) cached;
        }
        Method found = null;
        try {
            Method candidate = cls.getMethod(methodName);
            Class<?> rt = candidate.getReturnType();
            if (rt == void.class || rt.isAssignableFrom(cls) || cls.isAssignableFrom(rt)) {
                found = candidate;
            }
        } catch (NoSuchMethodException e) {
            found = null;
        }
        byName.put(methodName, found != null ? found : NO_METHOD_SENTINEL);
        return found;
    }

    /** Enables or disables redstone comparator output reporting for {@code defId}. */
    public static void registerAnalogSignal(int defId, boolean enabled) {
        ANALOG_SIGNALS.put(Integer.valueOf(defId), Boolean.valueOf(enabled));
    }

    /** Installs the active {@link Msh2ShapeReader} and invalidates the compound shape cache. */
    public static void setShapeReader(Msh2ShapeReader reader) {
        shapeReader = reader;
        rotateShapeCache();
    }

    private static void rotateShapeCache() {
        synchronized (SHAPE_CACHE_LOCK) {
            int msh2Gen = MSH2_GENERATION.incrementAndGet();
            shapeCacheEpoch = new ShapeCacheEpoch(MarrowBridge.shapeGeneration, msh2Gen);
        }
    }

    private static ShapeCacheEpoch currentShapeCacheEpoch() {
        ShapeCacheEpoch epoch = shapeCacheEpoch;
        int bridgeGen = MarrowBridge.shapeGeneration;
        int msh2Gen = MSH2_GENERATION.get();
        if (epoch.matches(bridgeGen, msh2Gen)) {
            return epoch;
        }
        synchronized (SHAPE_CACHE_LOCK) {
            epoch = shapeCacheEpoch;
            bridgeGen = MarrowBridge.shapeGeneration;
            msh2Gen = MSH2_GENERATION.get();
            if (!epoch.matches(bridgeGen, msh2Gen)) {
                epoch = new ShapeCacheEpoch(bridgeGen, msh2Gen);
                shapeCacheEpoch = epoch;
            }
            return epoch;
        }
    }

    /** Returns the installed {@link Msh2ShapeReader}, or {@code null} when unset. */
    public static Msh2ShapeReader getShapeReader() {
        return shapeReader;
    }

    /** Installs the active {@link PortMirrorContainer.Store} backing {@code getContainer} and comparators. */
    public static void setPortStore(PortMirrorContainer.Store store) {
        portStore = store;
    }

    /** Returns the installed {@link PortMirrorContainer.Store}, or {@code null} when unset. */
    public static PortMirrorContainer.Store getPortStore() {
        return portStore;
    }

    /** Installs an optional resolver mapping {@link StatePropDef} to runtime {@code Property} objects. */
    public static void setPropertyResolver(PropertyResolver resolver) {
        propertyResolver = resolver;
    }

    /** Installs an optional builder turning block-space boxes into runtime {@code VoxelShape} objects. */
    public static void setShapeBuilder(ShapeBuilder builder) {
        shapeBuilder = builder;
        rotateShapeCache();
    }

    /** Installs an optional placement handler for {@code getStateForPlacement}. */
    public static void setPlacementHandler(PlacementHandler handler) {
        placementHandler = handler;
    }

    /** Installs an optional resolver extracting {@code [dim, x, y, z]} from level/pos objects. */
    public static void setPosResolver(PosResolver resolver) {
        posResolver = resolver;
    }

    /** Installs an optional codec converting between {@link PortMirrorContainer.Slot} and {@code ItemStack}. */
    public static void setStackCodec(StackCodec codec) {
        stackCodec = codec;
    }

    /** Installs an optional extractor reading {@code (stateKey, face)} from a {@code BlockState}. */
    public static void setStateExtractor(StateExtractor extractor) {
        stateExtractor = extractor;
    }

    /** Installs an optional fluid handler for {@code getFluidState} on waterlogged proxy blocks. */
    public static void setFluidHandler(FluidHandler handler) {
        fluidHandler = handler;
    }

    /** Installs an optional 1.7.10 tile entity factory. */
    public static void setTileEntityFactory17(TileEntityFactory17 factory) {
        tileEntityFactory17 = factory;
    }

    /** Clears all mutable registries and callbacks (intended for unit tests). */
    public static void resetRuntimeStateForTest() {
        PENDING_DEF_ID.remove();
        PENDING_INIT_PROPS.remove();
        SYMBOLS_BY_VERSION.clear();
        BLOCK_STATES.clear();
        BOUND_STATE_PROPS.clear();
        synchronized (STATE_REFLECT_CACHE) {
            STATE_REFLECT_CACHE.clear();
        }
        lastStateReflectCache = null;
        ANALOG_SIGNALS.clear();
        CUSTOM_LOADER_BLOCKS.clear();
        synchronized (NO_OCCLUSION_METHOD_CACHE) {
            NO_OCCLUSION_METHOD_CACHE.clear();
        }
        synchronized (ENUM_CACHE) {
            ENUM_CACHE.clear();
        }
        shapeReader = null;
        portStore = null;
        propertyResolver = null;
        shapeBuilder = null;
        placementHandler = null;
        posResolver = null;
        stackCodec = null;
        stateExtractor = null;
        fluidHandler = null;
        tileEntityFactory17 = null;
        cachedTileClass17 = null;
        rotateShapeCache();
    }

    // -----------------------------------------------------------------------
    // Pure logic helpers (facing, shapes, container unwrapping)
    // -----------------------------------------------------------------------

    /** Returns the opposite canonical face index ({@code 0..=5}). */
    public static int oppositeFace(int face) {
        switch (face) {
            case Msh2ShapeReader.FACE_DOWN: return Msh2ShapeReader.FACE_UP;
            case Msh2ShapeReader.FACE_UP: return Msh2ShapeReader.FACE_DOWN;
            case Msh2ShapeReader.FACE_NORTH: return Msh2ShapeReader.FACE_SOUTH;
            case Msh2ShapeReader.FACE_SOUTH: return Msh2ShapeReader.FACE_NORTH;
            case Msh2ShapeReader.FACE_WEST: return Msh2ShapeReader.FACE_EAST;
            case Msh2ShapeReader.FACE_EAST: return Msh2ShapeReader.FACE_WEST;
            default: return Msh2ShapeReader.FACE_NORTH;
        }
    }

    /**
     * Computes the placed facing index ({@code 0..=5}) from {@code stateBits}, the player's
     * nearest looking direction (for 6-way {@link #STATE_FACING_6}), and horizontal direction
     * (for 4-way {@link #STATE_FACING}). Returns {@code -1} when neither facing bit is set.
     */
    public static int computePlacementFacing(int stateBits, int nearestLookingFace, int horizontalFace) {
        if ((stateBits & STATE_FACING_6) != 0) {
            return oppositeFace(nearestLookingFace);
        }
        if ((stateBits & STATE_FACING) != 0) {
            int f = oppositeFace(horizontalFace);
            return (f >= Msh2ShapeReader.FACE_NORTH && f <= Msh2ShapeReader.FACE_EAST)
                    ? f : Msh2ShapeReader.FACE_NORTH;
        }
        return -1;
    }

    /**
     * Resolves the rotated block-space {@code double[N][6]} boxes for {@code (defId, stateKey, face, channel)}.
     *
     * <p>Queries the installed {@link Msh2ShapeReader} first (distinguishing an explicit empty
     * shape {@code length == 0} from absent {@code null}, and never crossing channels). When the
     * lookup hits a {@link Msh2ShapeReader#STATE_DEFAULT} entry and {@code face != FACE_NORTH}, each
     * box is rotated around {@code (0.5, 0.5, 0.5)} from {@code FACE_NORTH} to {@code face}. When
     * {@code MSH2} has no entry for the block/channel, falls back to
     * {@link MarrowBridge#getBlockShapeBox(int)} (converted from {@code 0..16} pixels to block units).
     */
    public static double[][] resolveShapeBoxes(int defId, int stateKey, int face, int channel) {
        int clampedFace = (face >= 0 && face < Msh2ShapeReader.FACE_COUNT) ? face : Msh2ShapeReader.FACE_NORTH;
        Msh2ShapeReader reader = shapeReader;
        if (reader != null) {
            double[][] boxes = reader.lookup(defId, stateKey, channel);
            if (boxes != null) {
                if (boxes.length == 0) {
                    return boxes;
                }
                boolean fromDefault = (stateKey == Msh2ShapeReader.STATE_DEFAULT)
                        || (boxes == reader.lookup(defId, Msh2ShapeReader.STATE_DEFAULT, channel));
                if (fromDefault && clampedFace != Msh2ShapeReader.FACE_NORTH) {
                    double[][] rotated = new double[boxes.length][];
                    for (int i = 0; i < boxes.length; i++) {
                        rotated[i] = Msh2ShapeReader.rotateFacing(boxes[i], Msh2ShapeReader.FACE_NORTH, clampedFace);
                    }
                    return rotated;
                }
                return boxes;
            }
        }
        double[] px = MarrowBridge.getBlockShapeBox(defId);
        if (px == null || px.length < 6) {
            return FULL_CUBE_BLOCK;
        }
        double[] blk = new double[] {
            px[0] / 16.0, px[1] / 16.0, px[2] / 16.0,
            px[3] / 16.0, px[4] / 16.0, px[5] / 16.0
        };
        if (clampedFace != Msh2ShapeReader.FACE_NORTH) {
            blk = Msh2ShapeReader.rotateFacing(blk, Msh2ShapeReader.FACE_NORTH, clampedFace);
        }
        return new double[][] { blk };
    }

    /** Returns the primary {@link PortMirrorContainer} backing a wrapper returned by {@code getContainer}, or {@code null}. */
    public static PortMirrorContainer unwrapPortContainer(Object wrapper) {
        if (wrapper == null || !Proxy.isProxyClass(wrapper.getClass())) {
            return null;
        }
        InvocationHandler h = Proxy.getInvocationHandler(wrapper);
        if (h instanceof PortContainerHandler) {
            return ((PortContainerHandler) h).primaryPort();
        }
        return null;
    }

    // -----------------------------------------------------------------------
    // Bytecode trampoline entrypoints (invoked directly by generated classes)
    // -----------------------------------------------------------------------

    /** Trampoline invoked by {@code ProxyBlock.createBlockStateDefinition}. */
    public static void initBlockState(Object block, int defId, Object builder, int tag) {
        if (builder == null) {
            return;
        }
        Integer pending = PENDING_DEF_ID.get();
        int resolvedDef = pending != null ? pending.intValue() : defId;
        BlockStateSpec spec = BLOCK_STATES.get(Integer.valueOf(resolvedDef));
        if (spec == null) {
            MarrowBridge.initBlockState(builder, tag);
            return;
        }
        List<StatePropDef> allDefs = collectEffectiveStateProps(spec);
        if (allDefs.isEmpty()) {
            MarrowBridge.initBlockState(builder, tag);
            return;
        }
        ClassLoader cl = builder.getClass().getClassLoader();
        List<StatePropDef> boundDefs = new ArrayList<StatePropDef>(allDefs.size());
        List<Object> props = new ArrayList<Object>(allDefs.size());
        for (int i = 0; i < allDefs.size(); i++) {
            StatePropDef def = allDefs.get(i);
            Object p = resolveRuntimeProperty(def, cl, tag);
            if (p != null) {
                boundDefs.add(def);
                props.add(p);
            }
        }
        if (props.isEmpty()) {
            MarrowBridge.initBlockState(builder, tag);
            return;
        }
        if (block != null) {
            BoundStateProps bound = new BoundStateProps(block, boundDefs, props);
            PENDING_INIT_PROPS.set(bound);
            BOUND_STATE_PROPS.put(Integer.valueOf(resolvedDef), bound);
        }
        addPropertiesToBuilder(builder, props, tag);
    }

    /**
     * Trampoline invoked by generated modern proxy block constructors immediately after
     * {@code super(props)}. Applies every declared {@link StatePropDef#defaultVal} (including
     * builtin {@code STATE_*} defaults such as {@code axis=y}, {@code facing=north}, and
     * {@code false} for boolean flags) and calls the mapped {@code Block.registerDefaultState}
     * when the resulting state differs from {@code defaultBlockState()}.
     */
    public static void applyDefaultBlockState(
            Object block,
            int defId,
            int tag,
            String defaultStateMethod,
            String registerDefaultStateMethod,
            String hasPropertyMethod,
            String setValueMethod) {
        BoundStateProps pending = takePendingInitProps(block);
        if (block == null || tag == MC_1_7_10) {
            return;
        }
        if (isNullOrEmpty(defaultStateMethod) || isNullOrEmpty(registerDefaultStateMethod)
                || isNullOrEmpty(setValueMethod)) {
            return;
        }
        applyDefaultBlockStateInternal(
                block, defId, tag, resolveSymbolsForTag(tag), pending,
                defaultStateMethod, registerDefaultStateMethod, hasPropertyMethod, setValueMethod);
    }

    /**
     * Applies declared {@link StatePropDef#defaultVal} defaults to {@code block} using only
     * {@link SymbolTable}-resolved Mojang symbols (no hardcoded obfuscated names).
     *
     * @return {@code true} if {@code registerDefaultState} was called with an updated state
     */
    public static boolean applyDefaultBlockState(Object block, int defId, int mcVersion, SymbolTable syms) {
        BoundStateProps pending = takePendingInitProps(block);
        if (block == null || mcVersion == MC_1_7_10) {
            return false;
        }
        SymbolTable useSyms = syms != null ? syms : resolveSymbolsForTag(mcVersion);
        if (useSyms == null) {
            return false;
        }
        String mDef = symMethod(useSyms, MOJANG_BLOCK, "defaultBlockState",
                "()L" + MOJANG_BLOCK_STATE + ";", null);
        String mReg = symMethod(useSyms, MOJANG_BLOCK, "registerDefaultState",
                "(L" + MOJANG_BLOCK_STATE + ";)V", null);
        String mHas = symMethod(useSyms, MOJANG_STATE_HOLDER, "hasProperty",
                "(L" + MOJANG_PROPERTY + ";)Z", null);
        String mSet = symMethod(useSyms, MOJANG_STATE_HOLDER, "setValue",
                "(L" + MOJANG_PROPERTY + ";Ljava/lang/Comparable;)Ljava/lang/Object;", null);
        if (isNullOrEmpty(mDef) || isNullOrEmpty(mReg) || isNullOrEmpty(mSet)) {
            return false;
        }
        return applyDefaultBlockStateInternal(
                block, defId, mcVersion, useSyms, pending, mDef, mReg, mHas, mSet);
    }

    /** Trampoline invoked by {@code ProxyBlock.getStateForPlacement}. */
    public static Object getStateForPlacement(Object block, int defId, Object baseState, Object ctx, int tag) {
        if (baseState == null || ctx == null) {
            return baseState;
        }
        BlockStateSpec spec = BLOCK_STATES.get(Integer.valueOf(defId));
        PlacementHandler handler = placementHandler;
        if (handler != null) {
            Object custom = handler.computePlacementState(block, defId, spec, baseState, ctx, tag);
            if (custom != null) {
                return custom;
            }
        }
        int sb = spec != null ? effectiveStateBits(spec) : 0;
        if (sb == 0 && (spec == null || !specHasCustomDirectionProp(spec))) {
            return baseState;
        }
        return applyVanillaPlacement(baseState, ctx, spec, sb, tag);
    }

    private static final ThreadLocal<int[]> LAST_PLACED_SIDE_17 = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[] { -1, 0, 0, 0, -1 };
        }
    };

    /**
     * Consumes the clicked face ({@code 0..5}) recorded by {@link #onBlockPlaced17} on the current
     * thread for {@code (defId, x, y, z)}, returning {@code 0} when no matching placement is active.
     */
    public static int consumePlacedSide17(int defId, int x, int y, int z) {
        int[] slot = LAST_PLACED_SIDE_17.get();
        int side = slot[4];
        if (side >= 0 && side <= 5 && slot[0] == defId && slot[1] == x && slot[2] == y && slot[3] == z) {
            slot[4] = -1;
            return side;
        }
        return 0;
    }

    /** Trampoline invoked by 1.7.10 {@code ProxyBlock_1_7_10.onBlockPlaced}. */
    public static int onBlockPlaced17(
            int defId, Object world, int x, int y, int z, int side,
            float hitX, float hitY, float hitZ, int meta) {
        if (side >= 0 && side <= 5) {
            int[] slot = LAST_PLACED_SIDE_17.get();
            slot[0] = defId;
            slot[1] = x;
            slot[2] = y;
            slot[3] = z;
            slot[4] = side;
        }
        BlockStateSpec spec = BLOCK_STATES.get(Integer.valueOf(defId));
        if (spec == null) {
            return meta & 15;
        }
        int sb = effectiveStateBits(spec);
        int facing = computePlacementFacing(sb, oppositeFace(side), oppositeFace(side));
        if (facing >= 0) {
            return (meta & ~7) | (facing & 7);
        }
        return meta & 15;
    }

    /** Trampoline invoked by waterlogged {@code ProxyBlock.getFluidState}. */
    public static Object getFluidState(Object block, int defId, Object state, int tag) {
        FluidHandler fh = fluidHandler;
        if (fh != null) {
            return fh.getFluidState(block, defId, state, tag);
        }
        if (state == null) {
            return null;
        }
        VanillaStateReflectCache rc = resolveStateReflectCache(state.getClass(), tag);
        if (rc == null || rc.hasProp == null || rc.getVal == null || rc.waterloggedProp == null) {
            return null;
        }
        try {
            if (!Boolean.TRUE.equals(rc.hasProp.invoke(state, rc.waterloggedProp))) {
                return null;
            }
            if (!Boolean.TRUE.equals(rc.getVal.invoke(state, rc.waterloggedProp))) {
                return null;
            }
            return rc.waterSourceFluid;
        } catch (ReflectiveOperationException e) {
            logWarn("getFluidState", e);
            return null;
        }
    }

    /** Trampoline invoked by {@code ProxyBlock.getShape} and {@code getCollisionShape}. */
    public static Object resolveShape(Object block, int defId, Object state, int channel, int tag) {
        ShapeCacheEpoch epoch = currentShapeCacheEpoch();
        ConcurrentHashMap<Long, Object> cache = epoch.map;
        int stateKey = Msh2ShapeReader.STATE_DEFAULT;
        int face = Msh2ShapeReader.FACE_NORTH;
        if (state != null) {
            StateExtractor ex = stateExtractor;
            if (ex != null) {
                stateKey = ex.stateKey(defId, state, tag);
                face = ex.facing(defId, state, tag);
            } else {
                face = extractVanillaFacing(defId, state, tag);
            }
        }
        int clampedFace = (face >= 0 && face < Msh2ShapeReader.FACE_COUNT) ? face : Msh2ShapeReader.FACE_NORTH;
        long key = ((long) defId << 32)
                | ((stateKey & 0xFFFFL) << 16)
                | ((clampedFace & 0xFL) << 8)
                | (channel & 0xFFL);
        Long cacheKey = Long.valueOf(key);
        Object cached = cache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        double[][] boxes = resolveShapeBoxes(defId, stateKey, clampedFace, channel);
        Object built = buildVoxelShape(block, boxes, tag);
        if (built != null
                && epoch.matches(MarrowBridge.shapeGeneration, MSH2_GENERATION.get())
                && cache.size() < 65536) {
            Object prev = cache.putIfAbsent(cacheKey, built);
            if (prev != null) {
                return prev;
            }
        }
        return built;
    }

    /** Trampoline invoked by 1.7.10 {@code setBlockBoundsBasedOnState}. */
    public static void updateBounds17(Object block, int defId, Object world, int x, int y, int z) {
        if (block == null) {
            return;
        }
        double[][] boxes = resolveShapeBoxes(defId, Msh2ShapeReader.STATE_DEFAULT,
                Msh2ShapeReader.FACE_NORTH, Msh2ShapeReader.OUTLINE);
        if (boxes.length == 0) {
            return;
        }
        double[] b = unionAabb(boxes);
        try {
            Method m = findMethod(block.getClass(), "a",
                    float.class, float.class, float.class, float.class, float.class, float.class);
            if (m != null) {
                m.setAccessible(true);
                m.invoke(block,
                        Float.valueOf((float) b[0]), Float.valueOf((float) b[1]), Float.valueOf((float) b[2]),
                        Float.valueOf((float) b[3]), Float.valueOf((float) b[4]), Float.valueOf((float) b[5]));
            }
        } catch (ReflectiveOperationException e) {
            logWarn("updateBounds17", e);
        }
    }

    /**
     * Trampoline invoked by 1.7.10 {@code getCollisionBoundingBoxFromPool}.
     *
     * <p>Returns {@code null} for an explicit zero-box {@code COLLISION} shape, and
     * {@link #COLLISION_BOX_17_FALLBACK} when AABB construction fails so the generated override
     * invokes {@code super}.
     */
    public static Object getCollisionBox17(
            Object block, int defId, Object world, int x, int y, int z, Class<?> aabbClass) {
        if (aabbClass == null) {
            return COLLISION_BOX_17_FALLBACK;
        }
        double[][] boxes = resolveShapeBoxes(defId, Msh2ShapeReader.STATE_DEFAULT,
                Msh2ShapeReader.FACE_NORTH, Msh2ShapeReader.COLLISION);
        if (boxes.length == 0) {
            return null;
        }
        double[] b = unionAabb(boxes);
        try {
            Method m = aabbClass.getMethod("a",
                    double.class, double.class, double.class, double.class, double.class, double.class);
            Object built = m.invoke(null,
                    Double.valueOf(x + b[0]), Double.valueOf(y + b[1]), Double.valueOf(z + b[2]),
                    Double.valueOf(x + b[3]), Double.valueOf(y + b[4]), Double.valueOf(z + b[5]));
            return built != null ? built : COLLISION_BOX_17_FALLBACK;
        } catch (ReflectiveOperationException e) {
            logWarn("getCollisionBox17", e);
            return COLLISION_BOX_17_FALLBACK;
        }
    }

    /** Trampoline invoked by {@code ProxyBlock.getContainer} when {@code MarrowBridge.getProxyContainer} returns null. */
    public static Object getOrWrapContainer(
            Object block, int defId, Object state, Object level, Object pos, int tag, Class<?> containerIface) {
        PortMirrorContainer.Store store = portStore;
        if (store == null || containerIface == null || !containerIface.isInterface()) {
            return null;
        }
        int[] coords = resolveCoords(level, pos, tag);
        if (coords == null) {
            return null;
        }
        PortMirrorContainer[] ports = store.getPortsAtBlock(coords[0], coords[1], coords[2], coords[3]);
        boolean any = false;
        for (int i = 0; i < ports.length; i++) {
            if (ports[i] != null) {
                any = true;
                break;
            }
        }
        if (!any) {
            return null;
        }
        ClassLoader cl = containerIface.getClassLoader();
        if (cl == null) {
            cl = ProxyBlockFactory.class.getClassLoader();
        }
        return Proxy.newProxyInstance(cl, new Class<?>[] { containerIface },
                new PortContainerHandler(store, coords[0], coords[1], coords[2], coords[3], tag));
    }

    /** Trampoline invoked by 1.7.10 {@code ITileEntityProvider.createNewTileEntity}. */
    public static Object createTileEntity17(
            Object block, int defId, Object world, int meta, Class<?> tileBaseClass) {
        TileEntityFactory17 f = tileEntityFactory17;
        if (f != null) {
            return f.create(defId, world, meta, tileBaseClass);
        }
        if (tileBaseClass == null) {
            return null;
        }
        try {
            Class<?> cls = cachedTileClass17;
            if (cls == null || !tileBaseClass.isAssignableFrom(cls)) {
                byte[] bytes = generatePassiveTile17(defaultTileClassName17(),
                        BlockSymbols.forVersion(MC_1_7_10, null)
                                .toBuilder()
                                .tileEntity17(toInternal(tileBaseClass.getName()))
                                .build());
                cls = defineClass(tileBaseClass.getClassLoader(), defaultTileClassName17(), bytes);
                cachedTileClass17 = cls;
            }
            return cls.getConstructor(int.class).newInstance(Integer.valueOf(defId));
        } catch (ReflectiveOperationException e) {
            logWarn("createTileEntity17", e);
            return null;
        }
    }

    /** Trampoline invoked by {@code hasAnalogOutputSignal} and 1.7.10 {@code hasComparatorInputOverride}. */
    public static boolean hasAnalogOutputSignal(int defId) {
        Boolean explicit = ANALOG_SIGNALS.get(Integer.valueOf(defId));
        if (explicit != null) {
            return explicit.booleanValue();
        }
        BlockStateSpec spec = BLOCK_STATES.get(Integer.valueOf(defId));
        return spec != null && (spec.flags & BLK_EMITS_REDSTONE) != 0;
    }

    /** Trampoline invoked by {@code getAnalogOutputSignal} on 1.21.1 and 26.1.2. */
    public static int getAnalogOutputSignal(
            int defId, Object state, Object level, Object pos, Object direction, int tag) {
        PortMirrorContainer.Store store = portStore;
        if (store == null) {
            return 0;
        }
        int[] coords = resolveCoords(level, pos, tag);
        if (coords == null) {
            return 0;
        }
        return queryComparatorLevel(store, coords[0], coords[1], coords[2], coords[3],
                direction == null ? -1 : extractDirectionFace(direction, tag));
    }

    /** Trampoline invoked by 1.7.10 {@code getComparatorInputOverride}. */
    public static int getAnalogOutputSignal17(int defId, Object world, int x, int y, int z, int side) {
        PortMirrorContainer.Store store = portStore;
        if (store == null) {
            return 0;
        }
        int dim = 0;
        PosResolver pr = posResolver;
        if (pr != null) {
            int[] c = pr.resolve(world, new int[] { x, y, z }, MC_1_7_10);
            if (c != null && c.length >= 4) {
                dim = c[0];
            }
        }
        return queryComparatorLevel(store, dim, x, y, z, side);
    }

    /**
     * Resolves an {@code InteractionResult} or {@code ItemInteractionResult} constant matching
     * {@code code} ({@link #INTERACT_CODE_SUCCESS}, {@link #INTERACT_CODE_ITEM_SUCCESS}, or
     * {@link #INTERACT_CODE_CONSUME}), checking {@link MarrowBridge#interactionResult(int, int)}
     * first and verifying {@code expectedType.isInstance(r)} before falling back to the enum field.
     */
    public static Object resolveInteractionResult(int code, boolean isItemOn, int tag, Class<?> expectedType) {
        Object fromBridge = MarrowBridge.interactionResult(code, tag);
        if (fromBridge != null && (expectedType == null || expectedType.isInstance(fromBridge))) {
            return fromBridge;
        }
        if (expectedType == null) {
            return null;
        }
        boolean isSuccess = (code == INTERACT_CODE_SUCCESS || code == INTERACT_CODE_ITEM_SUCCESS);
        String[] candidates;
        if (isSuccess) {
            candidates = new String[] { "SUCCESS", "a" };
        } else if (code == INTERACT_CODE_CONSUME) {
            candidates = (tag == MC_1_21_1 && isItemOn)
                    ? new String[] { "CONSUME", "b" }
                    : new String[] { "CONSUME", "c" };
        } else {
            candidates = new String[] { "FAIL", "f" };
        }
        for (int i = 0; i < candidates.length; i++) {
            try {
                Field f = expectedType.getField(candidates[i]);
                if (Modifier.isStatic(f.getModifiers())) {
                    Object val = f.get(null);
                    if (expectedType.isInstance(val)) {
                        return val;
                    }
                }
            } catch (NoSuchFieldException ignoredMissingField) {
                // Try next mapped candidate field name.
            } catch (IllegalAccessException e) {
                logWarn("resolveInteractionResult", e);
            }
        }
        return null;
    }

    // -----------------------------------------------------------------------
    // 1.7.10 passive TileEntity ISidedInventory trampolines
    // -----------------------------------------------------------------------

    public static int[] tile17SlotsForFace(Object tile, int defId, int side) {
        PortMirrorContainer p = tile17Port(tile, side);
        return p == null ? EMPTY_INTS : p.getSlotsForFace(side);
    }

    public static boolean tile17CanInsert(Object tile, int defId, int slot, Object stack, int side) {
        PortMirrorContainer p = tile17Port(tile, side);
        if (p == null) {
            return false;
        }
        long[] info = decodeStack(stack, MC_1_7_10);
        return info != null && p.canPlaceItemThroughFace(slot, info[0], (int) info[1], side);
    }

    public static boolean tile17CanExtract(Object tile, int defId, int slot, Object stack, int side) {
        PortMirrorContainer p = tile17Port(tile, side);
        if (p == null) {
            return false;
        }
        long[] info = decodeStack(stack, MC_1_7_10);
        if (info == null || info[0] == 0L) {
            return p.canTakeItemThroughFace(slot, side);
        }
        return p.canTakeItemThroughFace(slot, info[0], (int) info[1], side);
    }

    public static int tile17Size(Object tile, int defId) {
        PortMirrorContainer p = tile17Primary(tile);
        return p == null ? 0 : p.getContainerSize();
    }

    public static Object tile17GetStack(Object tile, int defId, int slot) {
        PortMirrorContainer p = tile17Primary(tile);
        StackCodec codec = stackCodec;
        if (p == null || codec == null) {
            return null;
        }
        PortMirrorContainer.Slot s = p.getSlot(slot);
        return (s == null || s.isEmpty()) ? codec.emptyStack(MC_1_7_10) : codec.toStack(s, MC_1_7_10);
    }

    public static Object tile17DecrStack(Object tile, int defId, int slot, int count) {
        PortMirrorContainer p = tile17Primary(tile);
        StackCodec codec = stackCodec;
        if (p == null || codec == null || count <= 0) {
            return null;
        }
        PortMirrorContainer.Slot before = p.getSlot(slot);
        if (before == null || before.isEmpty()) {
            return codec.emptyStack(MC_1_7_10);
        }
        long taken = p.extractThroughFace(slot, count, p.getSide());
        if (taken <= 0L) {
            return codec.emptyStack(MC_1_7_10);
        }
        return codec.toStack(before.withContents(before.resourceHash, taken, before.metaId, before.generation),
                MC_1_7_10);
    }

    public static Object tile17RemoveClosing(Object tile, int defId, int slot) {
        PortMirrorContainer p = tile17Primary(tile);
        if (p == null) {
            return null;
        }
        PortMirrorContainer.Slot s = p.getSlot(slot);
        return s == null ? null : tile17DecrStack(tile, defId, slot, (int) Math.min(Integer.MAX_VALUE, s.amount));
    }

    public static void tile17SetStack(Object tile, int defId, int slot, Object stack) {
        PortMirrorContainer p = tile17Primary(tile);
        if (p == null) {
            return;
        }
        applySetStack(p, slot, stack, MC_1_7_10);
    }

    public static String tile17Name(int defId) {
        return "container.marrow." + defId;
    }

    public static void tile17MarkDirty(Object tile, int defId) {
        PortMirrorContainer p = tile17Primary(tile);
        if (p != null) {
            p.markDirty();
        }
    }

    public static boolean tile17IsValid(Object tile, int defId, int slot, Object stack) {
        return tile17CanInsert(tile, defId, slot, stack, PortMirrorContainer.FACE_NONE);
    }

    private static PortMirrorContainer tile17Port(Object tile, int side) {
        PortMirrorContainer.Store store = portStore;
        if (store == null || tile == null) {
            return null;
        }
        int[] c = resolveTileCoords17(tile);
        return c == null ? null : store.getOrFallbackPort(c[0], c[1], c[2], c[3], side);
    }

    private static PortMirrorContainer tile17Primary(Object tile) {
        PortMirrorContainer.Store store = portStore;
        if (store == null || tile == null) {
            return null;
        }
        int[] c = resolveTileCoords17(tile);
        if (c == null) {
            return null;
        }
        PortMirrorContainer unsided = store.getPort(c[0], c[1], c[2], c[3], PortMirrorContainer.FACE_NONE);
        if (unsided != null) {
            return unsided;
        }
        for (int f = 0; f < PortMirrorContainer.FACE_COUNT; f++) {
            PortMirrorContainer p = store.getPort(c[0], c[1], c[2], c[3], f);
            if (p != null) {
                return p;
            }
        }
        return null;
    }

    private static int[] resolveTileCoords17(Object tile) {
        PosResolver pr = posResolver;
        if (pr != null) {
            int[] c = pr.resolve(null, tile, MC_1_7_10);
            if (c != null && c.length >= 4) {
                return c;
            }
        }
        try {
            Class<?> cls = tile.getClass();
            int x = cls.getField("c").getInt(tile);
            int y = cls.getField("d").getInt(tile);
            int z = cls.getField("e").getInt(tile);
            return new int[] { 0, x, y, z };
        } catch (ReflectiveOperationException e) {
            logWarn("resolveTileCoords17", e);
            return null;
        }
    }

    // -----------------------------------------------------------------------
    // Internal reflection and container proxy helpers
    // -----------------------------------------------------------------------

    private static int effectiveStateBits(BlockStateSpec spec) {
        int sb = spec.stateBits;
        if ((spec.flags & BLK_WATERLOGGABLE) != 0) {
            sb |= STATE_WATERLOGGED;
        }
        if ((sb & STATE_FACING_6) != 0) {
            sb &= ~STATE_FACING;
        }
        return sb;
    }

    private static List<StatePropDef> collectEffectiveStateProps(BlockStateSpec spec) {
        LinkedHashMap<String, StatePropDef> byName = new LinkedHashMap<String, StatePropDef>();
        for (int i = 0; i < spec.props.length; i++) {
            StatePropDef p = spec.props[i];
            if (p != null && !p.propertyName.isEmpty() && !byName.containsKey(p.propertyName)) {
                byName.put(p.propertyName, p);
            }
        }
        int sb = effectiveStateBits(spec);
        addBuiltinIfSet(byName, sb, STATE_FACING_6, "facing", PROP_DIR, 6, 0, 2);
        addBuiltinIfSet(byName, sb, STATE_FACING, "facing", PROP_DIR, 4, 0, 0);
        addBuiltinIfSet(byName, sb, STATE_LIT, "lit", PROP_BOOL, 2, 0, 0);
        addBuiltinIfSet(byName, sb, STATE_POWERED, "powered", PROP_BOOL, 2, 0, 0);
        addBuiltinIfSet(byName, sb, STATE_WATERLOGGED, "waterlogged", PROP_BOOL, 2, 0, 0);
        addBuiltinIfSet(byName, sb, STATE_OPEN, "open", PROP_BOOL, 2, 0, 0);
        addBuiltinIfSet(byName, sb, STATE_AXIS, "axis", PROP_AXIS, 3, 0, 1);
        addBuiltinIfSet(byName, sb, STATE_ACTIVE, "active", PROP_BOOL, 2, 0, 0);
        addBuiltinIfSet(byName, sb, STATE_TIER, "tier", PROP_INT, 4, 0, 0);
        return new ArrayList<StatePropDef>(byName.values());
    }

    private static void addBuiltinIfSet(
            Map<String, StatePropDef> byName, int sb, int bit,
            String name, int kind, int count, int minVal, int defVal) {
        if ((sb & bit) != 0 && !byName.containsKey(name)) {
            byName.put(name, new StatePropDef(-1, 0L, name, name, kind,
                    32 - Integer.numberOfLeadingZeros(Math.max(1, count - 1)),
                    count, (short) minVal, defVal, EMPTY_STRINGS));
        }
    }

    private static Object resolveRuntimeProperty(StatePropDef def, ClassLoader cl, int tag) {
        PropertyResolver custom = propertyResolver;
        if (custom != null) {
            Object resolved = custom.resolve(def, tag);
            if (resolved != null) {
                return resolved;
            }
        }
        if (cl == null) {
            return null;
        }
        boolean is121 = (tag == MC_1_21_1);
        try {
            Class<?> bspC = Class.forName(
                    is121 ? "dts" : "net.minecraft.world.level.block.state.properties.BlockStateProperties",
                    true, cl);
            if (def.kind == PROP_DIR) {
                if ("facing".equals(def.propertyName)) {
                    String f = def.valueCount <= 4
                            ? (is121 ? "R" : "HORIZONTAL_FACING")
                            : (is121 ? "P" : "FACING");
                    return bspC.getField(f).get(null);
                }
                if (is121) {
                    Class<?> dpC = Class.forName("dtw", true, cl);
                    return dpC.getMethod("a", String.class).invoke(null, def.propertyName);
                }
                Class<?> epC = Class.forName("net.minecraft.world.level.block.state.properties.EnumProperty", true, cl);
                Class<?> dirC = Class.forName("net.minecraft.core.Direction", true, cl);
                return epC.getMethod("create", String.class, Class.class).invoke(null, def.propertyName, dirC);
            }
            if (def.kind == PROP_AXIS) {
                if ("axis".equals(def.propertyName)) {
                    return bspC.getField(is121 ? "I" : "AXIS").get(null);
                }
                Class<?> epC = Class.forName(
                        is121 ? "dua" : "net.minecraft.world.level.block.state.properties.EnumProperty", true, cl);
                Class<?> axisC = Class.forName(
                        is121 ? "ji$a" : "net.minecraft.core.Direction$Axis", true, cl);
                return epC.getMethod(is121 ? "a" : "create", String.class, Class.class)
                        .invoke(null, def.propertyName, axisC);
            }
            if (def.kind == PROP_BOOL) {
                if ("lit".equals(def.propertyName)) {
                    return bspC.getField(is121 ? "r" : "LIT").get(null);
                }
                if ("powered".equals(def.propertyName)) {
                    return bspC.getField(is121 ? "w" : "POWERED").get(null);
                }
                if ("waterlogged".equals(def.propertyName)) {
                    return bspC.getField(is121 ? "C" : "WATERLOGGED").get(null);
                }
                if ("open".equals(def.propertyName)) {
                    return bspC.getField(is121 ? "u" : "OPEN").get(null);
                }
                Class<?> bpC = Class.forName(
                        is121 ? "dtt" : "net.minecraft.world.level.block.state.properties.BooleanProperty", true, cl);
                return bpC.getMethod(is121 ? "a" : "create", String.class).invoke(null, def.propertyName);
            }
            if (def.kind == PROP_INT) {
                int max = def.minVal + Math.max(1, def.valueCount) - 1;
                Class<?> ipC = Class.forName(
                        is121 ? "duc" : "net.minecraft.world.level.block.state.properties.IntegerProperty", true, cl);
                return ipC.getMethod(is121 ? "a" : "create", String.class, int.class, int.class)
                        .invoke(null, def.propertyName, Integer.valueOf(def.minVal), Integer.valueOf(max));
            }
            if (def.kind == PROP_ENUM && def.enumValues.length > 0) {
                String srIface = is121 ? "azk" : "net/minecraft/util/StringRepresentable";
                String srMethod = is121 ? "c" : "getSerializedName";
                String cacheKey = tag + "|" + def.propertyName + "|" + joinCsv(def.enumValues);
                Class<?> enumCls = getOrDefineEnum(cl, cacheKey, srIface, srMethod, def.enumValues);
                Class<?> epC = Class.forName(
                        is121 ? "dua" : "net.minecraft.world.level.block.state.properties.EnumProperty", true, cl);
                return epC.getMethod(is121 ? "a" : "create", String.class, Class.class)
                        .invoke(null, def.propertyName, enumCls);
            }
        } catch (ReflectiveOperationException e) {
            logWarn("resolveRuntimeProperty(" + def.propertyName + ")", e);
        }
        return null;
    }

    private static ConcurrentHashMap<String, WeakReference<Class<?>>> enumCacheFor(ClassLoader loader) {
        ClassLoader key = loader != null ? loader : ProxyBlockFactory.class.getClassLoader();
        synchronized (ENUM_CACHE) {
            ConcurrentHashMap<String, WeakReference<Class<?>>> perLoader = ENUM_CACHE.get(key);
            if (perLoader == null) {
                perLoader = new ConcurrentHashMap<String, WeakReference<Class<?>>>();
                ENUM_CACHE.put(key, perLoader);
            }
            return perLoader;
        }
    }

    private static Class<?> getOrDefineEnum(
            ClassLoader cl, String cacheKey, String srIface, String srMethod, String[] values) {
        ConcurrentHashMap<String, WeakReference<Class<?>>> loaderCache = enumCacheFor(cl);
        WeakReference<Class<?>> existingRef = loaderCache.get(cacheKey);
        Class<?> existing = existingRef != null ? existingRef.get() : null;
        if (existing != null) {
            return existing;
        }
        synchronized (loaderCache) {
            existingRef = loaderCache.get(cacheKey);
            existing = existingRef != null ? existingRef.get() : null;
            if (existing != null) {
                return existing;
            }
            long h = Xxh64.hash(cacheKey, 0L);
            String ename = GENERATED_PACKAGE + "PropEnum_" + Long.toHexString(h);
            byte[] bytes = generateStringRepresentableEnum(ename, srIface, srMethod, values);
            Class<?> created = defineClass(cl, ename, bytes);
            loaderCache.put(cacheKey, new WeakReference<Class<?>>(created));
            return created;
        }
    }

    private static void addPropertiesToBuilder(Object builder, List<Object> props, int tag) {
        String targetName = (tag == MC_1_21_1) ? "a" : "add";
        Method[] methods = builder.getClass().getMethods();
        Method chosen = null;
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (!m.getName().equals(targetName)) {
                continue;
            }
            Class<?>[] pt = m.getParameterTypes();
            if (pt.length == 1 && pt[0].isArray()) {
                chosen = m;
                break;
            }
        }
        if (chosen == null) {
            return;
        }
        try {
            Class<?> comp = chosen.getParameterTypes()[0].getComponentType();
            Object arr = Array.newInstance(comp, props.size());
            for (int i = 0; i < props.size(); i++) {
                Array.set(arr, i, props.get(i));
            }
            chosen.invoke(builder, arr);
        } catch (ReflectiveOperationException e) {
            logWarn("addPropertiesToBuilder", e);
        }
    }

    private static void pushStringOrNull(CodeBuilder8 cb, String value) {
        if (value != null) {
            cb.ldcString(value);
        } else {
            cb.aconstNull();
        }
    }

    private static boolean isNullOrEmpty(String s) {
        return s == null || s.isEmpty();
    }

    private static final class BoundStateProps {
        final WeakReference<Object> blockRef;
        final List<StatePropDef> defs;
        final List<Object> props;

        BoundStateProps(Object block, List<StatePropDef> defs, List<Object> props) {
            this.blockRef = new WeakReference<Object>(block);
            this.defs = defs;
            this.props = props;
        }
    }

    private static BoundStateProps takePendingInitProps(Object block) {
        BoundStateProps pending = PENDING_INIT_PROPS.get();
        if (pending == null) {
            return null;
        }
        Object owner = pending.blockRef.get();
        if (owner == null || owner == block) {
            PENDING_INIT_PROPS.remove();
        }
        return owner == block ? pending : null;
    }

    private static SymbolTable resolveSymbolsForTag(int tag) {
        SymbolTable installed = SYMBOLS_BY_VERSION.get(Integer.valueOf(tag));
        if (installed != null) {
            return installed;
        }
        return tag >= SymbolTable.IDENTITY_MIN_MC_CODE ? SymbolTable.identity(tag) : null;
    }

    private static boolean applyDefaultBlockStateInternal(
            Object block,
            int defId,
            int tag,
            SymbolTable syms,
            BoundStateProps pending,
            String defaultStateMethod,
            String registerDefaultStateMethod,
            String hasPropertyMethod,
            String setValueMethod) {
        Integer pendingDef = PENDING_DEF_ID.get();
        int resolvedDef = pendingDef != null ? pendingDef.intValue() : defId;
        List<StatePropDef> defs;
        List<Object> props;
        if (pending != null) {
            defs = pending.defs;
            props = pending.props;
        } else {
            BlockStateSpec spec = BLOCK_STATES.get(Integer.valueOf(resolvedDef));
            if (spec == null) {
                return false;
            }
            List<StatePropDef> allDefs = collectEffectiveStateProps(spec);
            if (allDefs.isEmpty()) {
                return false;
            }
            ClassLoader cl = block.getClass().getClassLoader();
            defs = new ArrayList<StatePropDef>(allDefs.size());
            props = new ArrayList<Object>(allDefs.size());
            for (int i = 0; i < allDefs.size(); i++) {
                StatePropDef d = allDefs.get(i);
                Object p = resolveRuntimeProperty(d, cl, tag);
                if (p != null) {
                    defs.add(d);
                    props.add(p);
                }
            }
        }
        if (defs.isEmpty()) {
            return false;
        }
        Class<?> blockCls = block.getClass();
        Method mDefault = findNoArgNonVoidMethod(blockCls, defaultStateMethod);
        if (mDefault == null) {
            return false;
        }
        Object initial;
        try {
            ensureAccessible(mDefault, mDefault.getModifiers(), mDefault.getDeclaringClass());
            initial = mDefault.invoke(block);
        } catch (ReflectiveOperationException | RuntimeException e) {
            logWarn("applyDefaultBlockState.defaultBlockState", e);
            return false;
        }
        if (initial == null) {
            return false;
        }
        Class<?> stateCls = initial.getClass();
        Method mRegister = findSingleArgVoidMethod(blockCls, registerDefaultStateMethod, stateCls);
        if (mRegister == null) {
            return false;
        }
        ClassLoader cl = stateCls.getClassLoader();
        if (cl == null) {
            cl = blockCls.getClassLoader();
        }
        Class<?> propertyBaseClass = resolveOptionalClass(syms, MOJANG_PROPERTY, cl);
        Method mHasProp = isNullOrEmpty(hasPropertyMethod)
                ? null
                : findPropertyPredicateMethod(stateCls, hasPropertyMethod, propertyBaseClass);
        Method mSetVal = findSetValueMethod(stateCls, setValueMethod, propertyBaseClass);
        if (mSetVal == null) {
            return false;
        }
        try {
            ensureAccessible(mRegister, mRegister.getModifiers(), mRegister.getDeclaringClass());
            ensureAccessible(mSetVal, mSetVal.getModifiers(), mSetVal.getDeclaringClass());
            if (mHasProp != null) {
                ensureAccessible(mHasProp, mHasProp.getModifiers(), mHasProp.getDeclaringClass());
            }
        } catch (RuntimeException e) {
            logWarn("applyDefaultBlockState.access", e);
            return false;
        }
        Class<?> stateParam = mRegister.getParameterTypes()[0];
        Class<?> hasPropParam = mHasProp != null ? mHasProp.getParameterTypes()[0] : null;
        Class<?> propParam = mSetVal.getParameterTypes()[0];
        Class<?> valParam = mSetVal.getParameterTypes()[1];
        Object current = initial;
        boolean changed = false;
        int n = Math.min(defs.size(), props.size());
        for (int i = 0; i < n; i++) {
            StatePropDef def = defs.get(i);
            Object prop = props.get(i);
            if (def == null || prop == null || !propParam.isInstance(prop)) {
                continue;
            }
            if (mHasProp != null) {
                if (!hasPropParam.isInstance(prop)) {
                    continue;
                }
                try {
                    if (!Boolean.TRUE.equals(mHasProp.invoke(current, prop))) {
                        continue;
                    }
                } catch (ReflectiveOperationException e) {
                    logWarn("applyDefaultBlockState.hasProperty(" + def.propertyName + ")", e);
                    continue;
                }
            }
            Object val = resolveDefaultValue(def, prop, propertyBaseClass, syms, cl);
            if (val == null || !valParam.isInstance(val)) {
                continue;
            }
            try {
                Object next = mSetVal.invoke(current, prop, val);
                if (next != null && stateParam.isInstance(next) && next != current) {
                    current = next;
                    changed = true;
                }
            } catch (ReflectiveOperationException e) {
                logWarn("applyDefaultBlockState.setValue(" + def.propertyName + ")", e);
            }
        }
        if (!changed) {
            return false;
        }
        try {
            mRegister.invoke(block, current);
            return true;
        } catch (ReflectiveOperationException e) {
            logWarn("applyDefaultBlockState.registerDefaultState", e);
            return false;
        }
    }

    /** Returns the canonical serialized default string for {@code def}, or {@code null} if invalid. */
    static String resolveDefaultSerializedName(StatePropDef def) {
        if (def == null || def.defaultVal < 0) {
            return null;
        }
        int idx = def.defaultVal;
        if (def.kind == PROP_BOOL) {
            if (idx < def.enumValues.length) {
                String raw = def.enumValues[idx];
                if ("true".equalsIgnoreCase(raw)) {
                    return "true";
                }
                if ("false".equalsIgnoreCase(raw)) {
                    return "false";
                }
            }
            return idx != 0 ? "true" : "false";
        }
        if (def.kind == PROP_INT) {
            int count = Math.max(1, def.valueCount);
            if (idx >= count) {
                return null;
            }
            return Integer.toString(def.minVal + idx);
        }
        if (def.kind == PROP_ENUM) {
            return idx < def.enumValues.length ? def.enumValues[idx] : null;
        }
        if (def.kind == PROP_AXIS) {
            if (idx < def.enumValues.length) {
                return def.enumValues[idx].toLowerCase(Locale.ROOT);
            }
            return idx < AXIS_NAMES.length ? AXIS_NAMES[idx] : null;
        }
        if (def.kind == PROP_DIR) {
            if (idx < def.enumValues.length) {
                return def.enumValues[idx].toLowerCase(Locale.ROOT);
            }
            String[] table = def.valueCount <= 4 ? DIR4_NAMES : DIR6_NAMES;
            return idx < table.length ? table[idx] : null;
        }
        return null;
    }

    private static Object resolveDefaultValue(
            StatePropDef def,
            Object prop,
            Class<?> propertyBaseClass,
            SymbolTable syms,
            ClassLoader cl) {
        String serialized = resolveDefaultSerializedName(def);
        if (isNullOrEmpty(serialized)) {
            return null;
        }
        Method parseMethod = resolvePropertyParseMethod(prop.getClass(), propertyBaseClass, syms);
        if (parseMethod != null) {
            try {
                ensureAccessible(parseMethod, parseMethod.getModifiers(), parseMethod.getDeclaringClass());
                Object parsed = parseMethod.invoke(prop, serialized);
                if (parsed instanceof Optional<?>) {
                    Optional<?> opt = (Optional<?>) parsed;
                    return opt.isPresent() ? opt.get() : null;
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                logWarn("resolveDefaultValue(" + def.propertyName + ")", e);
            }
        }
        if (def.kind == PROP_BOOL) {
            return Boolean.valueOf("true".equals(serialized));
        }
        if (def.kind == PROP_INT) {
            return Integer.valueOf(def.minVal + def.defaultVal);
        }
        if (def.kind == PROP_AXIS) {
            return readMappedEnumConstant(syms, cl, MOJANG_DIRECTION_AXIS, serialized.toUpperCase(Locale.ROOT));
        }
        if (def.kind == PROP_DIR) {
            return readMappedEnumConstant(syms, cl, MOJANG_DIRECTION, serialized.toUpperCase(Locale.ROOT));
        }
        if (def.kind == PROP_ENUM) {
            return resolveEnumConstantByProperty(prop, propertyBaseClass, syms, serialized, def.defaultVal);
        }
        return null;
    }

    private static Method resolvePropertyParseMethod(
            Class<?> propCls, Class<?> propertyBaseClass, SymbolTable syms) {
        String mapped = syms != null
                ? symMethod(syms, MOJANG_PROPERTY, "getValue", "(Ljava/lang/String;)Ljava/util/Optional;", null)
                : null;
        Class<?> searchBase = (propertyBaseClass != null && propertyBaseClass.isAssignableFrom(propCls))
                ? propertyBaseClass
                : propCls;
        if (!isNullOrEmpty(mapped)) {
            Method m = findOptionalStringMethodByName(searchBase, mapped);
            if (m != null) {
                return m;
            }
        }
        if (propertyBaseClass != null && propertyBaseClass.isAssignableFrom(propCls)) {
            Method unique = findUniqueOptionalStringMethod(propertyBaseClass);
            if (unique != null) {
                return unique;
            }
        }
        Method byMojang = findOptionalStringMethodByName(propCls, "getValue");
        if (byMojang != null) {
            return byMojang;
        }
        return findUniqueOptionalStringMethod(propCls);
    }

    private static Method findOptionalStringMethodByName(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            Method[] methods = c.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!Modifier.isStatic(m.getModifiers())
                        && Modifier.isPublic(m.getModifiers())
                        && !m.isBridge()
                        && !m.isSynthetic()
                        && m.getName().equals(name)
                        && m.getReturnType() == Optional.class) {
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt.length == 1 && pt[0] == String.class) {
                        return m;
                    }
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Method findUniqueOptionalStringMethod(Class<?> cls) {
        Method found = null;
        Method[] methods = cls.getDeclaredMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (!Modifier.isStatic(m.getModifiers())
                    && Modifier.isPublic(m.getModifiers())
                    && !m.isBridge()
                    && !m.isSynthetic()
                    && m.getReturnType() == Optional.class) {
                Class<?>[] pt = m.getParameterTypes();
                if (pt.length == 1 && pt[0] == String.class) {
                    if (found != null) {
                        return null;
                    }
                    found = m;
                }
            }
        }
        return found;
    }

    private static Object resolveEnumConstantByProperty(
            Object prop, Class<?> propertyBaseClass, SymbolTable syms, String serialized, int index) {
        Class<?> searchBase = (propertyBaseClass != null && propertyBaseClass.isAssignableFrom(prop.getClass()))
                ? propertyBaseClass
                : prop.getClass();
        String mapped = syms != null
                ? symMethod(syms, MOJANG_PROPERTY, "getValueClass", "()Ljava/lang/Class;", null)
                : null;
        Method mCls = !isNullOrEmpty(mapped) ? findNoArgNonVoidMethod(searchBase, mapped) : null;
        if (mCls == null || mCls.getReturnType() != Class.class) {
            mCls = findUniqueNoArgPublicMethod(searchBase, Class.class, "getClass");
        }
        if (mCls == null) {
            return resolveEnumFromPossibleValues(prop, searchBase, serialized, index);
        }
        try {
            ensureAccessible(mCls, mCls.getModifiers(), mCls.getDeclaringClass());
            Object raw = mCls.invoke(prop);
            if (raw instanceof Class<?> && ((Class<?>) raw).isEnum()) {
                Class<?> enumCls = (Class<?>) raw;
                Object exact = enumValueOf(enumCls, sanitizeEnumConst(serialized, index));
                if (exact != null) {
                    return exact;
                }
                Object upper = enumValueOf(enumCls, serialized.toUpperCase(Locale.ROOT));
                if (upper != null) {
                    return upper;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            logWarn("resolveEnumConstantByProperty", e);
        }
        return resolveEnumFromPossibleValues(prop, searchBase, serialized, index);
    }

    private static Object resolveEnumFromPossibleValues(
            Object prop, Class<?> searchBase, String serialized, int index) {
        Method mVals = findUniqueNoArgPublicMethod(searchBase, Collection.class, null);
        if (mVals == null) {
            return null;
        }
        try {
            ensureAccessible(mVals, mVals.getModifiers(), mVals.getDeclaringClass());
            Object raw = mVals.invoke(prop);
            if (!(raw instanceof Collection<?>)) {
                return null;
            }
            String sanitized = sanitizeEnumConst(serialized, index);
            for (Object item : (Collection<?>) raw) {
                if (item instanceof Enum<?>) {
                    String en = ((Enum<?>) item).name();
                    if (en.equals(sanitized) || en.equalsIgnoreCase(serialized)) {
                        return item;
                    }
                } else if (item != null && serialized.equalsIgnoreCase(item.toString())) {
                    return item;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            logWarn("resolveEnumFromPossibleValues", e);
        }
        return null;
    }

    private static Method findUniqueNoArgPublicMethod(Class<?> cls, Class<?> returnBase, String excludeName) {
        Method found = null;
        Method[] methods = cls.getDeclaredMethods();
        for (int i = 0; i < methods.length; i++) {
            Method m = methods[i];
            if (!Modifier.isStatic(m.getModifiers())
                    && Modifier.isPublic(m.getModifiers())
                    && !m.isBridge()
                    && !m.isSynthetic()
                    && m.getParameterTypes().length == 0
                    && returnBase.isAssignableFrom(m.getReturnType())
                    && (excludeName == null || !excludeName.equals(m.getName()))) {
                if (found != null) {
                    return null;
                }
                found = m;
            }
        }
        return found;
    }

    private static Object readMappedEnumConstant(
            SymbolTable syms, ClassLoader cl, String mojangClass, String constName) {
        Class<?> cls = resolveOptionalClass(syms, mojangClass, cl);
        if (cls == null) {
            return null;
        }
        if (syms != null) {
            SymbolTable.Entry fe = syms.findField(mojangClass, constName);
            if (fe != null && !fe.name().isEmpty()) {
                Field f = findStaticField(cls, fe.name());
                if (f != null) {
                    try {
                        ensureAccessible(f, f.getModifiers(), f.getDeclaringClass());
                        Object val = f.get(null);
                        if (val != null) {
                            return val;
                        }
                    } catch (ReflectiveOperationException | RuntimeException e) {
                        logWarn("readMappedEnumConstant(" + constName + ")", e);
                    }
                }
            }
        }
        return cls.isEnum() ? enumValueOf(cls, constName) : null;
    }

    private static Object enumValueOf(Class<?> enumCls, String name) {
        Object[] constants = enumCls.getEnumConstants();
        if (constants == null || name == null) {
            return null;
        }
        for (int i = 0; i < constants.length; i++) {
            if (constants[i] instanceof Enum<?> && name.equals(((Enum<?>) constants[i]).name())) {
                return constants[i];
            }
        }
        return null;
    }

    private static Class<?> resolveOptionalClass(SymbolTable syms, String mojang, ClassLoader cl) {
        if (syms == null || isNullOrEmpty(mojang) || cl == null) {
            return null;
        }
        String internal = syms.findClass(mojang);
        if (isNullOrEmpty(internal)) {
            return null;
        }
        try {
            return Class.forName(internal.replace('/', '.'), false, cl);
        } catch (ClassNotFoundException | LinkageError | SecurityException e) {
            return null;
        }
    }

    private static Method findNoArgNonVoidMethod(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            Method[] methods = c.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!Modifier.isStatic(m.getModifiers())
                        && !m.isBridge()
                        && !m.isSynthetic()
                        && m.getName().equals(name)
                        && m.getParameterTypes().length == 0
                        && m.getReturnType() != void.class) {
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Method findSingleArgVoidMethod(Class<?> cls, String name, Class<?> argCls) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            Method[] methods = c.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!Modifier.isStatic(m.getModifiers())
                        && !m.isBridge()
                        && !m.isSynthetic()
                        && m.getName().equals(name)
                        && m.getReturnType() == void.class) {
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt.length == 1 && pt[0].isAssignableFrom(argCls)) {
                        return m;
                    }
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Method findPropertyPredicateMethod(Class<?> cls, String name, Class<?> propertyBaseClass) {
        Method fallback = null;
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            Method[] methods = c.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!Modifier.isStatic(m.getModifiers())
                        && !m.isBridge()
                        && !m.isSynthetic()
                        && m.getName().equals(name)
                        && m.getReturnType() == boolean.class) {
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt.length == 1) {
                        if (propertyBaseClass != null
                                && (pt[0].isAssignableFrom(propertyBaseClass)
                                        || propertyBaseClass.isAssignableFrom(pt[0]))) {
                            return m;
                        }
                        if (fallback == null) {
                            fallback = m;
                        }
                    }
                }
            }
            c = c.getSuperclass();
        }
        return fallback;
    }

    private static Method findSetValueMethod(Class<?> cls, String name, Class<?> propertyBaseClass) {
        Method fallback = null;
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            Method[] methods = c.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!Modifier.isStatic(m.getModifiers())
                        && !m.isBridge()
                        && !m.isSynthetic()
                        && m.getName().equals(name)
                        && m.getReturnType() != void.class) {
                    Class<?>[] pt = m.getParameterTypes();
                    if (pt.length == 2
                            && (pt[1] == Comparable.class || pt[1] == Object.class
                                    || Comparable.class.isAssignableFrom(pt[1]))) {
                        if (propertyBaseClass != null
                                && (pt[0].isAssignableFrom(propertyBaseClass)
                                        || propertyBaseClass.isAssignableFrom(pt[0]))) {
                            return m;
                        }
                        if (fallback == null) {
                            fallback = m;
                        }
                    }
                }
            }
            c = c.getSuperclass();
        }
        return fallback;
    }

    private static boolean isDirectionEnumDef(StatePropDef def) {
        if (def == null || def.kind != PROP_ENUM || def.enumValues.length < 4) {
            return false;
        }
        boolean hasN = false;
        boolean hasS = false;
        boolean hasE = false;
        boolean hasW = false;
        for (int i = 0; i < def.enumValues.length; i++) {
            String v = def.enumValues[i];
            if (v == null) {
                continue;
            }
            if ("north".equalsIgnoreCase(v)) {
                hasN = true;
            } else if ("south".equalsIgnoreCase(v)) {
                hasS = true;
            } else if ("east".equalsIgnoreCase(v)) {
                hasE = true;
            } else if ("west".equalsIgnoreCase(v)) {
                hasW = true;
            }
        }
        return hasN && hasS && hasE && hasW;
    }

    private static boolean directionDefAllowsVertical(StatePropDef def) {
        if (def == null) {
            return false;
        }
        if (def.enumValues.length > 0) {
            for (int i = 0; i < def.enumValues.length; i++) {
                String v = def.enumValues[i];
                if ("up".equalsIgnoreCase(v) || "down".equalsIgnoreCase(v)) {
                    return true;
                }
            }
            return false;
        }
        return def.kind == PROP_DIR && def.valueCount > 4;
    }

    private static boolean isPlacementDirectionProp(StatePropDef def) {
        if (def == null) {
            return false;
        }
        if (!"direction".equals(def.propertyName) && !"facing".equals(def.propertyName)) {
            return false;
        }
        return def.kind == PROP_DIR || isDirectionEnumDef(def);
    }

    private static boolean specHasCustomDirectionProp(BlockStateSpec spec) {
        if (spec == null || spec.props.length == 0) {
            return false;
        }
        for (int i = 0; i < spec.props.length; i++) {
            if (isPlacementDirectionProp(spec.props[i])) {
                return true;
            }
        }
        return false;
    }

    private static Object findBoundProperty(int defId, String propName) {
        BoundStateProps bound = BOUND_STATE_PROPS.get(Integer.valueOf(defId));
        if (bound == null) {
            return null;
        }
        int n = Math.min(bound.defs.size(), bound.props.size());
        for (int i = 0; i < n; i++) {
            StatePropDef d = bound.defs.get(i);
            if (d != null && propName.equals(d.propertyName)) {
                return bound.props.get(i);
            }
        }
        return null;
    }

    private static Method findPublicNoArgMethod(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Method m = c.getMethod(name);
                if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() != void.class) {
                    return m;
                }
            } catch (NoSuchMethodException ignored) {
                // Continue walking hierarchy.
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Object invokePlacementDirection(Object ctx, SymbolTable syms, ClassLoader cl, boolean sixWay, boolean is121)
            throws ReflectiveOperationException {
        String dirDesc = "()L" + MOJANG_DIRECTION + ";";
        Class<?> ctxCls = ctx.getClass();
        Class<?> dirCls = syms != null ? resolveOptionalClass(syms, MOJANG_DIRECTION, cl) : null;
        String mojangName = sixWay ? "getClickedFace" : "getHorizontalDirection";
        String fallbackName = sixWay ? (is121 ? "k" : "getClickedFace") : (is121 ? "g" : "getHorizontalDirection");
        Method mDir = null;
        if (syms != null) {
            mDir = resolveNoArgMethod(ctxCls, syms, MOJANG_USE_ON_CONTEXT, mojangName, dirDesc, dirCls);
            if (mDir == null) {
                mDir = resolveNoArgMethod(ctxCls, syms, MOJANG_BLOCK_PLACE_CONTEXT, mojangName, dirDesc, dirCls);
            }
        }
        if (mDir == null) {
            mDir = findPublicNoArgMethod(ctxCls, fallbackName);
        }
        if (mDir == null) {
            return null;
        }
        ensureAccessible(mDir, mDir.getModifiers(), mDir.getDeclaringClass());
        Object dir = mDir.invoke(ctx);
        if (dir == null) {
            return null;
        }
        Method mOpp = syms != null
                ? resolveNoArgMethod(dir.getClass(), syms, MOJANG_DIRECTION, "getOpposite", dirDesc, dirCls)
                : null;
        if (mOpp == null) {
            mOpp = findPublicNoArgMethod(dir.getClass(), is121 ? "g" : "getOpposite");
        }
        if (mOpp == null) {
            return null;
        }
        ensureAccessible(mOpp, mOpp.getModifiers(), mOpp.getDeclaringClass());
        return mOpp.invoke(dir);
    }

    private static Object applyCustomDirectionPlacement(
            Object state, Object ctx, BlockStateSpec spec, int sb, int tag, ClassLoader cl) {
        if (spec == null || !specHasCustomDirectionProp(spec)) {
            return state;
        }
        boolean is121 = (tag == MC_1_21_1);
        ClassLoader useCl = cl != null ? cl : ctx.getClass().getClassLoader();
        SymbolTable syms = resolveSymbolsForTag(tag);
        Class<?> propCls = syms != null ? resolveOptionalClass(syms, MOJANG_PROPERTY, useCl) : null;
        if (propCls == null && useCl != null) {
            try {
                propCls = Class.forName(
                        is121 ? "duf" : "net.minecraft.world.level.block.state.properties.Property",
                        true, useCl);
            } catch (ClassNotFoundException ignored) {
                propCls = null;
            }
        }
        String mHasName = syms != null
                ? symMethod(syms, MOJANG_STATE_HOLDER, "hasProperty", "(L" + MOJANG_PROPERTY + ";)Z",
                        is121 ? "b" : "hasProperty")
                : (is121 ? "b" : "hasProperty");
        String mSetName = syms != null
                ? symMethod(syms, MOJANG_STATE_HOLDER, "setValue",
                        "(L" + MOJANG_PROPERTY + ";Ljava/lang/Comparable;)Ljava/lang/Object;",
                        is121 ? "a" : "setValue")
                : (is121 ? "a" : "setValue");
        Class<?> stateCls = state.getClass();
        Method hasProp = findPropertyPredicateMethod(stateCls, mHasName, propCls);
        Method setVal = findSetValueMethod(stateCls, mSetName, propCls);
        if (setVal == null) {
            return state;
        }
        Class<?> hasPropParam = hasProp != null ? hasProp.getParameterTypes()[0] : null;
        Class<?> propParam = setVal.getParameterTypes()[0];
        Class<?> valParam = setVal.getParameterTypes()[1];
        Object current = state;
        for (int i = 0; i < spec.props.length; i++) {
            StatePropDef def = spec.props[i];
            if (!isPlacementDirectionProp(def)) {
                continue;
            }
            if ("facing".equals(def.propertyName) && (sb & (STATE_FACING_6 | STATE_FACING)) != 0) {
                continue;
            }
            Object prop = findBoundProperty(spec.defId, def.propertyName);
            if (prop == null) {
                prop = resolveRuntimeProperty(def, useCl, tag);
            }
            if (prop == null || !propParam.isInstance(prop)) {
                continue;
            }
            try {
                if (hasProp != null && hasPropParam.isInstance(prop)) {
                    ensureAccessible(hasProp, hasProp.getModifiers(), hasProp.getDeclaringClass());
                    if (!Boolean.TRUE.equals(hasProp.invoke(current, prop))) {
                        continue;
                    }
                }
                boolean sixWay = directionDefAllowsVertical(def);
                Object opp = invokePlacementDirection(ctx, syms, useCl, sixWay, is121);
                if (opp == null) {
                    continue;
                }
                Object val = null;
                if (def.kind == PROP_DIR && valParam.isInstance(opp)) {
                    val = opp;
                }
                if (val == null || def.kind == PROP_ENUM) {
                    int faceIdx = extractDirectionFace(opp, tag);
                    String serialized = (faceIdx >= 0 && faceIdx < DIR6_NAMES.length)
                            ? DIR6_NAMES[faceIdx]
                            : null;
                    if (!isNullOrEmpty(serialized)) {
                        Method parseMethod = resolvePropertyParseMethod(prop.getClass(), propCls, syms);
                        if (parseMethod != null) {
                            ensureAccessible(parseMethod, parseMethod.getModifiers(), parseMethod.getDeclaringClass());
                            Object parsed = parseMethod.invoke(prop, serialized);
                            if (parsed instanceof Optional<?>) {
                                Optional<?> opt = (Optional<?>) parsed;
                                if (opt.isPresent()) {
                                    val = opt.get();
                                }
                            }
                        }
                        if (val == null && def.kind == PROP_ENUM) {
                            val = resolveEnumConstantByProperty(prop, propCls, syms, serialized, -1);
                        }
                        if (val == null && def.kind == PROP_DIR && syms != null) {
                            val = readMappedEnumConstant(syms, useCl, MOJANG_DIRECTION,
                                    serialized.toUpperCase(Locale.ROOT));
                        }
                    }
                }
                if (val != null && valParam.isInstance(val)) {
                    ensureAccessible(setVal, setVal.getModifiers(), setVal.getDeclaringClass());
                    Object updated = setVal.invoke(current, prop, val);
                    if (updated != null) {
                        current = updated;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                logWarn("applyVanillaPlacement.direction(" + def.propertyName + ")", e);
            }
        }
        return current;
    }

    private static Object applyVanillaPlacement(
            Object baseState, Object ctx, BlockStateSpec spec, int sb, int tag) {
        if (tag == MC_1_7_10) {
            return baseState;
        }
        boolean is121 = (tag == MC_1_21_1);
        ClassLoader cl = baseState.getClass().getClassLoader();
        Object state = baseState;
        if ((sb & (STATE_FACING_6 | STATE_FACING | STATE_WATERLOGGED)) != 0) {
            try {
                Class<?> bspC = Class.forName(
                        is121 ? "dts" : "net.minecraft.world.level.block.state.properties.BlockStateProperties",
                        true, cl);
                Class<?> propC = Class.forName(
                        is121 ? "duf" : "net.minecraft.world.level.block.state.properties.Property",
                        true, cl);
                Method hasProp = state.getClass().getMethod(is121 ? "b" : "hasProperty", propC);
                Method setVal = state.getClass().getMethod(is121 ? "a" : "setValue", propC, Comparable.class);

                if ((sb & STATE_FACING_6) != 0) {
                    Object facingProp = bspC.getField(is121 ? "P" : "FACING").get(null);
                    if (Boolean.TRUE.equals(hasProp.invoke(state, facingProp))) {
                        Object dir = ctx.getClass().getMethod(is121 ? "d" : "getNearestLookingDirection").invoke(ctx);
                        Object opp = dir.getClass().getMethod(is121 ? "g" : "getOpposite").invoke(dir);
                        state = setVal.invoke(state, facingProp, opp);
                    }
                } else if ((sb & STATE_FACING) != 0) {
                    Object hProp = bspC.getField(is121 ? "R" : "HORIZONTAL_FACING").get(null);
                    if (Boolean.TRUE.equals(hasProp.invoke(state, hProp))) {
                        Object dir = ctx.getClass().getMethod(is121 ? "g" : "getHorizontalDirection").invoke(ctx);
                        Object opp = dir.getClass().getMethod(is121 ? "g" : "getOpposite").invoke(dir);
                        state = setVal.invoke(state, hProp, opp);
                    }
                }
                if ((sb & STATE_WATERLOGGED) != 0) {
                    Object wlProp = bspC.getField(is121 ? "C" : "WATERLOGGED").get(null);
                    if (Boolean.TRUE.equals(hasProp.invoke(state, wlProp))) {
                        Object lvl = ctx.getClass().getMethod(is121 ? "q" : "getLevel").invoke(ctx);
                        Object pos = ctx.getClass().getMethod(is121 ? "a" : "getClickedPos").invoke(ctx);
                        Class<?> posC = Class.forName(is121 ? "jd" : "net.minecraft.core.BlockPos", true, cl);
                        Object fs = lvl.getClass().getMethod(is121 ? "b_" : "getFluidState", posC).invoke(lvl, pos);
                        Object ft = fs.getClass().getMethod(is121 ? "a" : "getType").invoke(fs);
                        Class<?> fluidsC = Class.forName(
                                is121 ? "epf" : "net.minecraft.world.level.material.Fluids", true, cl);
                        Object water = fluidsC.getField(is121 ? "c" : "WATER").get(null);
                        state = setVal.invoke(state, wlProp, Boolean.valueOf(ft == water));
                    }
                }
            } catch (ReflectiveOperationException e) {
                logWarn("applyVanillaPlacement", e);
            }
        }
        if ((sb & STATE_AXIS) != 0) {
            state = applyVanillaAxisPlacement(state, ctx, tag, cl);
        }
        if (spec != null) {
            state = applyCustomDirectionPlacement(state, ctx, spec, sb, tag, cl);
        }
        return state;
    }

    private static Object applyVanillaAxisPlacement(Object state, Object ctx, int tag, ClassLoader cl) {
        SymbolTable syms = resolveSymbolsForTag(tag);
        if (syms == null) {
            return state;
        }
        ClassLoader useCl = cl != null ? cl : ctx.getClass().getClassLoader();
        if (useCl == null) {
            return state;
        }
        Class<?> bspCls = resolveOptionalClass(syms, MOJANG_BLOCK_STATE_PROPERTIES, useCl);
        SymbolTable.Entry axisField = syms.findField(MOJANG_BLOCK_STATE_PROPERTIES, "AXIS");
        if (bspCls == null || axisField == null || isNullOrEmpty(axisField.name())) {
            return state;
        }
        Class<?> propCls = resolveOptionalClass(syms, MOJANG_PROPERTY, useCl);
        String mHasName = symMethod(syms, MOJANG_STATE_HOLDER, "hasProperty",
                "(L" + MOJANG_PROPERTY + ";)Z", null);
        String mSetName = symMethod(syms, MOJANG_STATE_HOLDER, "setValue",
                "(L" + MOJANG_PROPERTY + ";Ljava/lang/Comparable;)Ljava/lang/Object;", null);
        if (isNullOrEmpty(mHasName) || isNullOrEmpty(mSetName)) {
            return state;
        }
        Class<?> stateCls = state.getClass();
        Method hasProp = findPropertyPredicateMethod(stateCls, mHasName, propCls);
        Method setVal = findSetValueMethod(stateCls, mSetName, propCls);
        if (hasProp == null || setVal == null) {
            return state;
        }
        try {
            Field fAxis = findStaticField(bspCls, axisField.name());
            if (fAxis == null) {
                return state;
            }
            ensureAccessible(fAxis, fAxis.getModifiers(), fAxis.getDeclaringClass());
            Object axisProp = fAxis.get(null);
            if (axisProp == null) {
                return state;
            }
            ensureAccessible(hasProp, hasProp.getModifiers(), hasProp.getDeclaringClass());
            if (!Boolean.TRUE.equals(hasProp.invoke(state, axisProp))) {
                return state;
            }
            Object axis = resolveClickedFaceAxis(ctx, syms, useCl);
            if (axis == null) {
                axis = readMappedEnumConstant(syms, useCl, MOJANG_DIRECTION_AXIS, "Y");
            }
            if (axis == null) {
                return state;
            }
            ensureAccessible(setVal, setVal.getModifiers(), setVal.getDeclaringClass());
            Object updated = setVal.invoke(state, axisProp, axis);
            return updated != null ? updated : state;
        } catch (ReflectiveOperationException | RuntimeException e) {
            logWarn("applyVanillaPlacement.axis", e);
            return state;
        }
    }

    private static Object resolveClickedFaceAxis(Object ctx, SymbolTable syms, ClassLoader cl)
            throws ReflectiveOperationException {
        String faceDesc = "()L" + MOJANG_DIRECTION + ";";
        Class<?> ctxCls = ctx.getClass();
        Class<?> dirCls = resolveOptionalClass(syms, MOJANG_DIRECTION, cl);
        Method mFace = resolveNoArgMethod(ctxCls, syms, MOJANG_USE_ON_CONTEXT, "getClickedFace", faceDesc, dirCls);
        if (mFace == null) {
            mFace = resolveNoArgMethod(ctxCls, syms, MOJANG_BLOCK_PLACE_CONTEXT, "getClickedFace", faceDesc, dirCls);
        }
        if (mFace == null) {
            return null;
        }
        ensureAccessible(mFace, mFace.getModifiers(), mFace.getDeclaringClass());
        Object face = mFace.invoke(ctx);
        if (face == null) {
            return null;
        }
        String axisDesc = "()L" + MOJANG_DIRECTION_AXIS + ";";
        Class<?> axisCls = resolveOptionalClass(syms, MOJANG_DIRECTION_AXIS, cl);
        Method mAxis = resolveNoArgMethod(face.getClass(), syms, MOJANG_DIRECTION, "getAxis", axisDesc, axisCls);
        if (mAxis == null) {
            return null;
        }
        ensureAccessible(mAxis, mAxis.getModifiers(), mAxis.getDeclaringClass());
        return mAxis.invoke(face);
    }

    private static Method resolveNoArgMethod(
            Class<?> targetCls,
            SymbolTable syms,
            String mojangOwner,
            String mojangName,
            String mojangDesc,
            Class<?> expectedReturn) {
        String mapped = symMethod(syms, mojangOwner, mojangName, mojangDesc, null);
        if (isNullOrEmpty(mapped)) {
            return null;
        }
        Method fallback = null;
        Class<?> c = targetCls;
        while (c != null && c != Object.class) {
            Method[] methods = c.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!Modifier.isStatic(m.getModifiers())
                        && !m.isBridge()
                        && !m.isSynthetic()
                        && m.getName().equals(mapped)
                        && m.getParameterTypes().length == 0
                        && m.getReturnType() != void.class) {
                    if (expectedReturn != null
                            && (expectedReturn.isAssignableFrom(m.getReturnType())
                                    || m.getReturnType().isAssignableFrom(expectedReturn))) {
                        return m;
                    }
                    if (fallback == null) {
                        fallback = m;
                    }
                }
            }
            c = c.getSuperclass();
        }
        return fallback;
    }

    private static final class VanillaStateReflectCache {
        final WeakReference<Class<?>> stateClsRef;
        final int tag;
        final Method hasProp;
        final Method getVal;
        final Object facingProp;
        final Object hFacingProp;
        final Object waterloggedProp;
        final Object waterSourceFluid;
        final Method dir3dValue;

        VanillaStateReflectCache(
                Class<?> stateCls, int tag, Method hasProp, Method getVal,
                Object facingProp, Object hFacingProp, Object waterloggedProp,
                Object waterSourceFluid, Method dir3dValue) {
            this.stateClsRef = new WeakReference<Class<?>>(stateCls);
            this.tag = tag;
            this.hasProp = hasProp;
            this.getVal = getVal;
            this.facingProp = facingProp;
            this.hFacingProp = hFacingProp;
            this.waterloggedProp = waterloggedProp;
            this.waterSourceFluid = waterSourceFluid;
            this.dir3dValue = dir3dValue;
        }
    }

    private static VanillaStateReflectCache resolveStateReflectCache(Class<?> stateCls, int tag) {
        VanillaStateReflectCache fast = lastStateReflectCache;
        if (fast != null && fast.tag == tag && fast.stateClsRef.get() == stateCls) {
            return fast;
        }
        synchronized (STATE_REFLECT_CACHE) {
            VanillaStateReflectCache cached = STATE_REFLECT_CACHE.get(stateCls);
            if (cached != null && cached.tag == tag) {
                lastStateReflectCache = cached;
                return cached;
            }
            VanillaStateReflectCache built = buildStateReflectCache(stateCls, tag);
            if (built != null) {
                STATE_REFLECT_CACHE.put(stateCls, built);
                lastStateReflectCache = built;
            }
            return built;
        }
    }

    private static VanillaStateReflectCache buildStateReflectCache(Class<?> stateCls, int tag) {
        boolean is121 = (tag == MC_1_21_1);
        ClassLoader cl = stateCls.getClassLoader();
        try {
            Class<?> bspC = Class.forName(
                    is121 ? "dts" : "net.minecraft.world.level.block.state.properties.BlockStateProperties",
                    true, cl);
            Class<?> propC = Class.forName(
                    is121 ? "duf" : "net.minecraft.world.level.block.state.properties.Property",
                    true, cl);
            Method hasProp = stateCls.getMethod(is121 ? "b" : "hasProperty", propC);
            Method getVal = stateCls.getMethod(is121 ? "c" : "getValue", propC);
            Object facingProp = bspC.getField(is121 ? "P" : "FACING").get(null);
            Object hFacingProp = bspC.getField(is121 ? "R" : "HORIZONTAL_FACING").get(null);
            Object wlProp = null;
            Object waterSource = null;
            try {
                wlProp = bspC.getField(is121 ? "C" : "WATERLOGGED").get(null);
                Class<?> fluidsC = Class.forName(
                        is121 ? "epf" : "net.minecraft.world.level.material.Fluids",
                        true, cl);
                Object water = fluidsC.getField(is121 ? "c" : "WATER").get(null);
                if (water != null) {
                    waterSource = water.getClass().getMethod(is121 ? "a" : "getSource", boolean.class)
                            .invoke(water, Boolean.FALSE);
                }
            } catch (ReflectiveOperationException ignored) {
                wlProp = null;
                waterSource = null;
            }
            Method dir3d = null;
            try {
                Class<?> dirC = Class.forName(is121 ? "ji" : "net.minecraft.core.Direction", true, cl);
                dir3d = dirC.getMethod(is121 ? "d" : "get3DDataValue");
            } catch (ReflectiveOperationException ignored) {
                dir3d = null;
            }
            return new VanillaStateReflectCache(
                    stateCls, tag, hasProp, getVal, facingProp, hFacingProp, wlProp, waterSource, dir3d);
        } catch (ReflectiveOperationException e) {
            logWarn("buildStateReflectCache", e);
            return null;
        }
    }

    private static int faceIndexFromName(String name) {
        if (name == null) {
            return -1;
        }
        String low = name.toLowerCase(Locale.ROOT);
        for (int i = 0; i < DIR6_NAMES.length; i++) {
            if (DIR6_NAMES[i].equals(low)) {
                return i;
            }
        }
        return -1;
    }

    private static int extractVanillaFacing(int defId, Object state, int tag) {
        BlockStateSpec spec = BLOCK_STATES.get(Integer.valueOf(defId));
        if (spec != null && (spec.stateBits & (STATE_FACING | STATE_FACING_6)) == 0
                && !specHasCustomDirectionProp(spec)) {
            return Msh2ShapeReader.FACE_NORTH;
        }
        VanillaStateReflectCache rc = resolveStateReflectCache(state.getClass(), tag);
        if (rc == null || rc.hasProp == null || rc.getVal == null) {
            return Msh2ShapeReader.FACE_NORTH;
        }
        try {
            if (rc.facingProp != null && Boolean.TRUE.equals(rc.hasProp.invoke(state, rc.facingProp))) {
                Object dir = rc.getVal.invoke(state, rc.facingProp);
                return extractDirectionFaceCached(dir, rc.dir3dValue, tag);
            }
            if (rc.hFacingProp != null && Boolean.TRUE.equals(rc.hasProp.invoke(state, rc.hFacingProp))) {
                Object dir = rc.getVal.invoke(state, rc.hFacingProp);
                return extractDirectionFaceCached(dir, rc.dir3dValue, tag);
            }
            if (spec != null) {
                for (int i = 0; i < spec.props.length; i++) {
                    StatePropDef def = spec.props[i];
                    if (!isPlacementDirectionProp(def)) {
                        continue;
                    }
                    Object prop = findBoundProperty(defId, def.propertyName);
                    if (prop != null && Boolean.TRUE.equals(rc.hasProp.invoke(state, prop))) {
                        Object raw = rc.getVal.invoke(state, prop);
                        if (raw != null) {
                            if (def.kind == PROP_DIR) {
                                return extractDirectionFaceCached(raw, rc.dir3dValue, tag);
                            }
                            int byName = faceIndexFromName(raw instanceof Enum<?> ? ((Enum<?>) raw).name() : raw.toString());
                            if (byName >= 0) {
                                return byName;
                            }
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException e) {
            logWarn("extractVanillaFacing", e);
        }
        return Msh2ShapeReader.FACE_NORTH;
    }

    private static int extractDirectionFaceCached(Object dir, Method dir3dValue, int tag) {
        if (dir == null) {
            return PortMirrorContainer.FACE_NONE;
        }
        if (dir3dValue != null && dir3dValue.getDeclaringClass().isInstance(dir)) {
            try {
                Object val = dir3dValue.invoke(dir);
                if (val instanceof Number) {
                    return ((Number) val).intValue();
                }
            } catch (ReflectiveOperationException ignored) {
                // Fall through to generic lookup.
            }
        }
        return extractDirectionFace(dir, tag);
    }

    private static int extractDirectionFace(Object dir, int tag) {
        if (dir == null) {
            return PortMirrorContainer.FACE_NONE;
        }
        if (dir instanceof Number) {
            return ((Number) dir).intValue();
        }
        try {
            String name = (tag == MC_1_21_1) ? "d" : "get3DDataValue";
            Object val = dir.getClass().getMethod(name).invoke(dir);
            if (val instanceof Number) {
                return ((Number) val).intValue();
            }
        } catch (ReflectiveOperationException e) {
            if (dir instanceof Enum<?>) {
                return ((Enum<?>) dir).ordinal();
            }
            logWarn("extractDirectionFace", e);
        }
        return PortMirrorContainer.FACE_NONE;
    }

    private static Object buildVoxelShape(Object block, double[][] boxes, int tag) {
        ShapeBuilder custom = shapeBuilder;
        if (custom != null) {
            if (boxes.length == 0) {
                return custom.empty();
            }
            Object acc = custom.box(boxes[0]);
            for (int i = 1; i < boxes.length; i++) {
                acc = custom.union(acc, custom.box(boxes[i]));
            }
            return acc;
        }
        ClassLoader cl = block != null ? block.getClass().getClassLoader() : ProxyBlockFactory.class.getClassLoader();
        boolean is121 = (tag == MC_1_21_1);
        try {
            Class<?> shapesC = Class.forName(
                    is121 ? "exs" : "net.minecraft.world.phys.shapes.Shapes", true, cl);
            Class<?> vsC = Class.forName(
                    is121 ? "exv" : "net.minecraft.world.phys.shapes.VoxelShape", true, cl);
            if (boxes.length == 0) {
                return shapesC.getMethod(is121 ? "a" : "empty").invoke(null);
            }
            Method mCreate = shapesC.getMethod(is121 ? "b" : "create",
                    double.class, double.class, double.class, double.class, double.class, double.class);
            Method mOr = shapesC.getMethod(is121 ? "a" : "or", vsC, vsC);
            double[] b0 = boxes[0];
            Object acc = mCreate.invoke(null,
                    Double.valueOf(b0[0]), Double.valueOf(b0[1]), Double.valueOf(b0[2]),
                    Double.valueOf(b0[3]), Double.valueOf(b0[4]), Double.valueOf(b0[5]));
            for (int i = 1; i < boxes.length; i++) {
                double[] bi = boxes[i];
                Object next = mCreate.invoke(null,
                        Double.valueOf(bi[0]), Double.valueOf(bi[1]), Double.valueOf(bi[2]),
                        Double.valueOf(bi[3]), Double.valueOf(bi[4]), Double.valueOf(bi[5]));
                acc = mOr.invoke(null, acc, next);
            }
            return acc;
        } catch (ReflectiveOperationException e) {
            logWarn("buildVoxelShape", e);
            return null;
        }
    }

    private static int[] resolveCoords(Object level, Object pos, int tag) {
        PosResolver pr = posResolver;
        if (pr != null) {
            int[] c = pr.resolve(level, pos, tag);
            if (c != null && c.length >= 4) {
                return c;
            }
        }
        if (pos == null) {
            return null;
        }
        if (pos instanceof int[] && ((int[]) pos).length >= 3) {
            int[] a = (int[]) pos;
            return new int[] { 0, a[0], a[1], a[2] };
        }
        boolean is121 = (tag == MC_1_21_1);
        try {
            int x = ((Number) pos.getClass().getMethod(is121 ? "u" : "getX").invoke(pos)).intValue();
            int y = ((Number) pos.getClass().getMethod(is121 ? "v" : "getY").invoke(pos)).intValue();
            int z = ((Number) pos.getClass().getMethod(is121 ? "w" : "getZ").invoke(pos)).intValue();
            return new int[] { 0, x, y, z };
        } catch (ReflectiveOperationException e) {
            logWarn("resolveCoords", e);
            return null;
        }
    }

    private static int queryComparatorLevel(PortMirrorContainer.Store store, int dim, int x, int y, int z, int face) {
        if (PortMirrorContainer.isValidSide(face)) {
            PortMirrorContainer p = store.getOrFallbackPort(dim, x, y, z, face);
            if (p != null) {
                return clampComparator(p.getComparatorLevel());
            }
        }
        PortMirrorContainer unsided = store.getPort(dim, x, y, z, PortMirrorContainer.FACE_NONE);
        if (unsided != null) {
            return clampComparator(unsided.getComparatorLevel());
        }
        int best = 0;
        for (int f = 0; f < PortMirrorContainer.FACE_COUNT; f++) {
            int lvl = store.getComparatorLevel(dim, x, y, z, f);
            if (lvl > best) {
                best = lvl;
            }
        }
        return clampComparator(best);
    }

    private static int clampComparator(int level) {
        if (level < 0) {
            return 0;
        }
        return level > PortMirrorContainer.REDSTONE_MAX ? PortMirrorContainer.REDSTONE_MAX : level;
    }

    private static long[] decodeStack(Object stack, int tag) {
        StackCodec codec = stackCodec;
        if (codec == null) {
            return null;
        }
        return codec.fromStack(stack, tag);
    }

    private static void applySetStack(PortMirrorContainer p, int slot, Object stack, int tag) {
        PortMirrorContainer.Slot cur = p.getSlot(slot);
        if (cur == null) {
            return;
        }
        long[] info = decodeStack(stack, tag);
        if (info == null || info[0] == 0L || info[2] <= 0L) {
            p.setSlot(slot, cur.withContents(cur.isFiltered() ? cur.resourceHash : 0L, 0L,
                    cur.isFiltered() ? cur.metaId : 0, cur.generation));
            return;
        }
        long cap = cur.capacity > 0L ? cur.capacity : 64L;
        long amt = Math.min(cap, info[2]);
        p.setSlot(slot, cur.withContents(info[0], amt, (int) info[1], cur.generation));
    }

    private static final class PortContainerHandler implements InvocationHandler {
        private final PortMirrorContainer.Store store;
        private final int dim;
        private final int x;
        private final int y;
        private final int z;
        private final int tag;

        PortContainerHandler(PortMirrorContainer.Store store, int dim, int x, int y, int z, int tag) {
            this.store = store;
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.tag = tag;
        }

        PortMirrorContainer primaryPort() {
            PortMirrorContainer unsided = store.getPort(dim, x, y, z, PortMirrorContainer.FACE_NONE);
            if (unsided != null) {
                return unsided;
            }
            for (int f = 0; f < PortMirrorContainer.FACE_COUNT; f++) {
                PortMirrorContainer p = store.getPort(dim, x, y, z, f);
                if (p != null) {
                    return p;
                }
            }
            return null;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            int n = args == null ? 0 : args.length;
            if ("equals".equals(name) && n == 1) {
                return Boolean.valueOf(proxy == args[0]);
            }
            if ("hashCode".equals(name) && n == 0) {
                return Integer.valueOf(System.identityHashCode(proxy));
            }
            if ("toString".equals(name) && n == 0) {
                return "MarrowPortContainer(" + dim + "," + x + "," + y + "," + z + ")";
            }
            if (("getSlotsForFace".equals(name) || (tag == MC_1_21_1 && "a".equals(name)))
                    && n == 1 && method.getReturnType() == int[].class) {
                int face = extractDirectionFace(args[0], tag);
                PortMirrorContainer p = store.getOrFallbackPort(dim, x, y, z, face);
                return p == null ? EMPTY_INTS : p.getSlotsForFace(face);
            }
            if (("canPlaceItemThroughFace".equals(name) || (tag == MC_1_21_1 && "a".equals(name)))
                    && n == 3 && method.getReturnType() == boolean.class) {
                int slot = ((Integer) args[0]).intValue();
                int face = extractDirectionFace(args[2], tag);
                PortMirrorContainer p = store.getOrFallbackPort(dim, x, y, z, face);
                if (p == null) {
                    return Boolean.FALSE;
                }
                long[] info = decodeStack(args[1], tag);
                return Boolean.valueOf(info != null && p.canPlaceItemThroughFace(slot, info[0], (int) info[1], face));
            }
            if (("canTakeItemThroughFace".equals(name) || (tag == MC_1_21_1 && "b".equals(name)))
                    && n == 3 && method.getReturnType() == boolean.class) {
                int slot = ((Integer) args[0]).intValue();
                int face = extractDirectionFace(args[2], tag);
                PortMirrorContainer p = store.getOrFallbackPort(dim, x, y, z, face);
                if (p == null) {
                    return Boolean.FALSE;
                }
                long[] info = decodeStack(args[1], tag);
                if (info == null || info[0] == 0L) {
                    return Boolean.valueOf(p.canTakeItemThroughFace(slot, face));
                }
                return Boolean.valueOf(p.canTakeItemThroughFace(slot, info[0], (int) info[1], face));
            }
            PortMirrorContainer primary = primaryPort();
            if (("getContainerSize".equals(name) || (tag == MC_1_21_1 && "b".equals(name)))
                    && n == 0 && method.getReturnType() == int.class) {
                return Integer.valueOf(primary == null ? 0 : primary.getContainerSize());
            }
            if (("isEmpty".equals(name) || (tag == MC_1_21_1 && "c".equals(name)))
                    && n == 0 && method.getReturnType() == boolean.class) {
                if (primary == null) {
                    return Boolean.TRUE;
                }
                int sz = primary.getContainerSize();
                for (int i = 0; i < sz; i++) {
                    PortMirrorContainer.Slot s = primary.getSlot(i);
                    if (s != null && !s.isEmpty()) {
                        return Boolean.FALSE;
                    }
                }
                return Boolean.TRUE;
            }
            if (("getItem".equals(name) || (tag == MC_1_21_1 && "a".equals(name)))
                    && n == 1 && method.getParameterTypes()[0] == int.class) {
                int slot = ((Integer) args[0]).intValue();
                StackCodec codec = stackCodec;
                if (codec == null) {
                    return null;
                }
                PortMirrorContainer.Slot s = primary == null ? null : primary.getSlot(slot);
                return (s == null || s.isEmpty()) ? codec.emptyStack(tag) : codec.toStack(s, tag);
            }
            if (("removeItem".equals(name) || (tag == MC_1_21_1 && "a".equals(name)))
                    && n == 2 && method.getParameterTypes()[0] == int.class
                    && method.getParameterTypes()[1] == int.class) {
                int slot = ((Integer) args[0]).intValue();
                int count = ((Integer) args[1]).intValue();
                return extractAsStack(primary, slot, count, tag);
            }
            if (("removeItemNoUpdate".equals(name) || (tag == MC_1_21_1 && "b".equals(name)))
                    && n == 1 && method.getParameterTypes()[0] == int.class) {
                int slot = ((Integer) args[0]).intValue();
                PortMirrorContainer.Slot s = primary == null ? null : primary.getSlot(slot);
                int amt = s == null ? 0 : (int) Math.min(Integer.MAX_VALUE, s.amount);
                return extractAsStack(primary, slot, amt, tag);
            }
            if (("setItem".equals(name) || (tag == MC_1_21_1 && "a".equals(name)))
                    && n == 2 && method.getReturnType() == void.class) {
                if (primary != null) {
                    applySetStack(primary, ((Integer) args[0]).intValue(), args[1], tag);
                }
                return null;
            }
            if (("setChanged".equals(name) || (tag == MC_1_21_1 && "e".equals(name))) && n == 0) {
                if (primary != null) {
                    primary.markDirty();
                }
                return null;
            }
            if (("stillValid".equals(name) || (tag == MC_1_21_1 && "a".equals(name)))
                    && n == 1 && method.getReturnType() == boolean.class) {
                return Boolean.valueOf(primary != null);
            }
            if (("clearContent".equals(name) || (tag == MC_1_21_1 && "a".equals(name)))
                    && n == 0 && method.getReturnType() == void.class) {
                if (primary != null) {
                    int sz = primary.getContainerSize();
                    for (int i = 0; i < sz; i++) {
                        PortMirrorContainer.Slot s = primary.getSlot(i);
                        if (s != null) {
                            primary.setSlot(i, s.withContents(0L, 0L, 0, s.generation));
                        }
                    }
                }
                return null;
            }
            if ("getMaxStackSize".equals(name) || (tag == MC_1_21_1 && "al_".equals(name))) {
                return Integer.valueOf(64);
            }
            if ("canPlaceItem".equals(name) || (tag == MC_1_21_1 && "b".equals(name))) {
                if (n == 2 && method.getReturnType() == boolean.class) {
                    if (primary == null) {
                        return Boolean.FALSE;
                    }
                    long[] info = decodeStack(args[1], tag);
                    return Boolean.valueOf(info != null
                            && primary.canPlaceItemThroughFace(((Integer) args[0]).intValue(),
                                    info[0], (int) info[1], primary.getSide()));
                }
            }
            if ("iterator".equals(name) && n == 0) {
                return Collections.emptyIterator();
            }
            if ("getEntitiesWithContainerOpen".equals(name) && n == 0) {
                return Collections.emptyList();
            }
            return defaultReturnValue(method.getReturnType());
        }

        private static Object extractAsStack(PortMirrorContainer p, int slot, int count, int tag) {
            StackCodec codec = stackCodec;
            if (codec == null) {
                return null;
            }
            if (p == null || count <= 0) {
                return codec.emptyStack(tag);
            }
            PortMirrorContainer.Slot before = p.getSlot(slot);
            if (before == null || before.isEmpty()) {
                return codec.emptyStack(tag);
            }
            long taken = p.extractThroughFace(slot, count, p.getSide());
            if (taken <= 0L) {
                return codec.emptyStack(tag);
            }
            return codec.toStack(
                    before.withContents(before.resourceHash, taken, before.metaId, before.generation), tag);
        }
    }

    private static Object defaultReturnValue(Class<?> rt) {
        if (rt == void.class || !rt.isPrimitive()) {
            return null;
        }
        if (rt == boolean.class) {
            return Boolean.FALSE;
        }
        if (rt == int.class) {
            return Integer.valueOf(0);
        }
        if (rt == long.class) {
            return Long.valueOf(0L);
        }
        if (rt == float.class) {
            return Float.valueOf(0.0f);
        }
        if (rt == double.class) {
            return Double.valueOf(0.0d);
        }
        if (rt == byte.class) {
            return Byte.valueOf((byte) 0);
        }
        if (rt == short.class) {
            return Short.valueOf((short) 0);
        }
        if (rt == char.class) {
            return Character.valueOf('\0');
        }
        return null;
    }

    private static double[] unionAabb(double[][] boxes) {
        double minX = boxes[0][0];
        double minY = boxes[0][1];
        double minZ = boxes[0][2];
        double maxX = boxes[0][3];
        double maxY = boxes[0][4];
        double maxZ = boxes[0][5];
        for (int i = 1; i < boxes.length; i++) {
            double[] b = boxes[i];
            if (b[0] < minX) minX = b[0];
            if (b[1] < minY) minY = b[1];
            if (b[2] < minZ) minZ = b[2];
            if (b[3] > maxX) maxX = b[3];
            if (b[4] > maxY) maxY = b[4];
            if (b[5] > maxZ) maxZ = b[5];
        }
        return new double[] { minX, minY, minZ, maxX, maxY, maxZ };
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        Class<?> c = cls;
        while (c != null) {
            try {
                return c.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static void logWarn(String op, Throwable err) {
        Throwable cause = (err instanceof InvocationTargetException && err.getCause() != null)
                ? err.getCause() : err;
        System.err.println("[Marrow] ProxyBlockFactory." + op + ": " + cause);
    }

    static String toInternal(String name) {
        return name.replace('.', '/');
    }

    static String symClass(SymbolTable symbols, String mojang, String fallback) {
        if (symbols != null) {
            String found = symbols.findClass(mojang);
            if (found != null && !found.isEmpty()) {
                return found;
            }
        }
        return fallback;
    }

    static String symMethod(SymbolTable symbols, String owner, String mojang, String desc, String fallback) {
        if (symbols != null) {
            SymbolTable.Entry e = symbols.findMethod(owner, mojang, desc);
            if (e != null && !e.name().isEmpty()) {
                return e.name();
            }
        }
        return fallback;
    }

    private static String shortPropName(String fullId) {
        if (fullId == null || fullId.isEmpty()) {
            return "";
        }
        int col = fullId.indexOf(':');
        return col >= 0 ? fullId.substring(col + 1) : fullId;
    }

    private static String[] splitCsv(String csv) {
        if (csv == null || csv.isEmpty()) {
            return EMPTY_STRINGS;
        }
        String[] parts = csv.split(",", -1);
        List<String> out = new ArrayList<String>(parts.length);
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i].trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out.isEmpty() ? EMPTY_STRINGS : out.toArray(new String[out.size()]);
    }

    private static String joinCsv(String[] values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(values[i]);
        }
        return sb.toString();
    }

    private static String sanitizeEnumConst(String raw, int index) {
        StringBuilder sb = new StringBuilder();
        if (raw != null) {
            for (int i = 0; i < raw.length(); i++) {
                char c = Character.toUpperCase(raw.charAt(i));
                if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                    sb.append(c);
                } else {
                    sb.append('_');
                }
            }
        }
        if (sb.length() == 0) {
            return "V_" + index;
        }
        char first = sb.charAt(0);
        if (first >= '0' && first <= '9') {
            sb.insert(0, '_');
        }
        return sb.toString();
    }

    private static void checkMcntRange(long off, long len, long total, String name) {
        if ((len > 0L && (off < MCNT_HEADER_AND_DIR_BYTES || off > total || len > total - off))
                || (len == 0L && off != 0L && (off < MCNT_HEADER_AND_DIR_BYTES || off > total))) {
            throw new IllegalArgumentException("invalid MCNT: " + name + " out of bounds");
        }
    }

    private static String readUtf8Checked(byte[] buf, int poolOff, int poolLen, int off, int len) {
        if (len == 0) {
            return "";
        }
        long o = Integer.toUnsignedLong(off);
        long l = Integer.toUnsignedLong(len);
        if (o > poolLen || l > poolLen - o) {
            throw new IllegalArgumentException("invalid MCNT: string pool slice out of bounds");
        }
        int start = poolOff + (int) o;
        int n = (int) l;
        if (!isValidUtf8(buf, start, n)) {
            throw new IllegalArgumentException("invalid MCNT: invalid UTF-8 in string pool");
        }
        return new String(buf, start, n, StandardCharsets.UTF_8);
    }

    private static boolean isValidUtf8(byte[] buf, int off, int len) {
        int i = off;
        int end = off + len;
        while (i < end) {
            int b0 = buf[i] & 0xFF;
            if (b0 < 0x80) {
                i++;
            } else if (b0 >= 0xC2 && b0 <= 0xDF) {
                if (i + 1 >= end || (buf[i + 1] & 0xC0) != 0x80) return false;
                i += 2;
            } else if (b0 == 0xE0) {
                if (i + 2 >= end) return false;
                int b1 = buf[i + 1] & 0xFF;
                if (b1 < 0xA0 || b1 > 0xBF || (buf[i + 2] & 0xC0) != 0x80) return false;
                i += 3;
            } else if ((b0 >= 0xE1 && b0 <= 0xEC) || (b0 >= 0xEE && b0 <= 0xEF)) {
                if (i + 2 >= end || (buf[i + 1] & 0xC0) != 0x80 || (buf[i + 2] & 0xC0) != 0x80) return false;
                i += 3;
            } else if (b0 == 0xED) {
                if (i + 2 >= end) return false;
                int b1 = buf[i + 1] & 0xFF;
                if (b1 < 0x80 || b1 > 0x9F || (buf[i + 2] & 0xC0) != 0x80) return false;
                i += 3;
            } else if (b0 == 0xF0) {
                if (i + 3 >= end) return false;
                int b1 = buf[i + 1] & 0xFF;
                if (b1 < 0x90 || b1 > 0xBF || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) return false;
                i += 4;
            } else if (b0 >= 0xF1 && b0 <= 0xF3) {
                if (i + 3 >= end || (buf[i + 1] & 0xC0) != 0x80
                        || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) return false;
                i += 4;
            } else if (b0 == 0xF4) {
                if (i + 3 >= end) return false;
                int b1 = buf[i + 1] & 0xFF;
                if (b1 < 0x80 || b1 > 0x8F || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) return false;
                i += 4;
            } else {
                return false;
            }
        }
        return true;
    }

    private static int le16u(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
                | ((d[i + 1] & 0xFF) << 8)
                | ((d[i + 2] & 0xFF) << 16)
                | ((d[i + 3] & 0xFF) << 24);
    }

    private static long le64(byte[] d, int i) {
        return (le32(d, i) & 0xFFFFFFFFL) | ((le32(d, i + 4) & 0xFFFFFFFFL) << 32);
    }

    // -----------------------------------------------------------------------
    // Public data types and callback interfaces
    // -----------------------------------------------------------------------

    /** Resolves one {@link StatePropDef} into a runtime {@code Property} object. */
    public interface PropertyResolver {
        Object resolve(StatePropDef def, int versionTag);
    }

    /** Constructs runtime compound {@code VoxelShape} instances from block-space {@code double[6]} boxes. */
    public interface ShapeBuilder {
        Object empty();
        Object box(double[] blockBox);
        Object union(Object a, Object b);
    }

    /** Computes a placed {@code BlockState} from a placement context. */
    public interface PlacementHandler {
        Object computePlacementState(
                Object block, int defId, BlockStateSpec spec, Object baseState, Object context, int versionTag);
    }

    /** Resolves {@code [dim, x, y, z]} from a level and position (or 1.7.10 tile entity). */
    public interface PosResolver {
        int[] resolve(Object level, Object posOrTile, int versionTag);
    }

    /** Converts between {@link PortMirrorContainer.Slot} and runtime {@code ItemStack} objects. */
    public interface StackCodec {
        Object emptyStack(int versionTag);
        Object toStack(PortMirrorContainer.Slot slot, int versionTag);
        /** Returns {@code [resourceHash, metaId, count]}, or {@code null} for an empty stack. */
        long[] fromStack(Object stack, int versionTag);
    }

    /** Extracts {@code (stateKey, face)} from a runtime {@code BlockState}. */
    public interface StateExtractor {
        int stateKey(int defId, Object state, int versionTag);
        int facing(int defId, Object state, int versionTag);
    }

    /** Resolves the {@code FluidState} for a waterlogged proxy block (return {@code null} for {@code super}). */
    public interface FluidHandler {
        Object getFluidState(Object block, int defId, Object state, int versionTag);
    }

    /** Constructs passive 1.7.10 {@code TileEntity} instances for {@code ITileEntityProvider}. */
    public interface TileEntityFactory17 {
        Object create(int defId, Object world, int meta, Class<?> tileBaseClass);
    }

    /** Decoded {@code TBL_STATE_PROP} specification (32-byte wire record). */
    public static final class StatePropDef {
        public final int index;
        public final long idHash;
        public final String fullId;
        public final String propertyName;
        public final int kind;
        public final int bitWidth;
        public final int valueCount;
        public final short minVal;
        public final int defaultVal;
        public final String[] enumValues;

        public StatePropDef(
                int index, long idHash, String fullId, String propertyName,
                int kind, int bitWidth, int valueCount, short minVal, int defaultVal, String[] enumValues) {
            this.index = index;
            this.idHash = idHash;
            this.fullId = fullId == null ? "" : fullId;
            this.propertyName = propertyName == null ? "" : propertyName;
            this.kind = kind & 0xFF;
            this.bitWidth = bitWidth & 0xFF;
            this.valueCount = valueCount & 0xFFFF;
            this.minVal = minVal;
            this.defaultVal = defaultVal & 0xFFFF;
            this.enumValues = enumValues == null ? EMPTY_STRINGS : enumValues.clone();
        }
    }

    /** Decoded {@code TBL_STATE_PROP} + {@code MBSP} table for an {@code MCNT} v1 blob. */
    public static final class StatePropTable {
        private final StatePropDef[] properties;
        private final int[] blockStateBits;
        private final int[] blockFlags;
        private final String[] blockIds;
        private final int[] blockRenderLayers;
        private final Map<Integer, StatePropDef[]> blockProps;

        StatePropTable(
                StatePropDef[] properties,
                int[] blockStateBits,
                int[] blockFlags,
                String[] blockIds,
                int[] blockRenderLayers,
                Map<Integer, StatePropDef[]> blockProps) {
            this.properties = properties;
            this.blockStateBits = blockStateBits;
            this.blockFlags = blockFlags;
            this.blockIds = blockIds;
            this.blockRenderLayers = blockRenderLayers;
            this.blockProps = blockProps;
        }

        public int propertyCount() {
            return properties.length;
        }

        public StatePropDef property(int index) {
            return properties[index];
        }

        public int blockCount() {
            return blockStateBits.length;
        }

        public int blockStateBits(int blockIdx) {
            return blockStateBits[blockIdx];
        }

        public int blockFlags(int blockIdx) {
            return blockFlags[blockIdx];
        }

        public String blockId(int blockIdx) {
            return blockIds[blockIdx];
        }

        public int blockRenderLayer(int blockIdx) {
            return blockRenderLayers[blockIdx];
        }

        public int linkedBlockCount() {
            return blockProps.size();
        }

        public StatePropDef[] propertiesForBlock(int blockIdx) {
            StatePropDef[] arr = blockProps.get(Integer.valueOf(blockIdx));
            return arr == null ? EMPTY_PROPS : arr.clone();
        }
    }

    /** Registered state bits, flags, ID, render layer, and linked {@code MBSP} properties for one block {@code defId}. */
    public static final class BlockStateSpec {
        public final int defId;
        public final int stateBits;
        public final int flags;
        public final StatePropDef[] props;
        public final String blockId;
        public final int renderLayer;

        public BlockStateSpec(int defId, int stateBits, int flags, StatePropDef[] props) {
            this(defId, stateBits, flags, props, "", RENDER_SOLID);
        }

        public BlockStateSpec(
                int defId, int stateBits, int flags, StatePropDef[] props, String blockId, int renderLayer) {
            this.defId = defId;
            this.stateBits = stateBits;
            this.flags = flags;
            this.props = props == null ? EMPTY_PROPS : props.clone();
            this.blockId = blockId != null ? blockId : "";
            this.renderLayer = renderLayer;
        }

        /** Returns true when this block should carry {@code SimpleWaterloggedBlock} and {@code getFluidState}. */
        public boolean isWaterlogged() {
            return (flags & BLK_WATERLOGGABLE) != 0 || (stateBits & STATE_WATERLOGGED) != 0;
        }
    }

    /** Immutable configuration for {@link #generate(BlockSpec)}. */
    public static final class BlockSpec {
        public final int mcCode;
        public final String className;
        public final boolean waterlogged;
        public final boolean emitAnalogOutput;
        public final boolean emitLifecycleHooks;
        public final BlockSymbols symbols;

        private BlockSpec(Builder b) {
            this.mcCode = b.mcCode;
            this.className = b.className != null ? b.className : defaultClassName(b.mcCode);
            this.waterlogged = b.waterlogged;
            this.emitAnalogOutput = b.emitAnalogOutput;
            this.emitLifecycleHooks = b.emitLifecycleHooks;
            this.symbols = b.symbols != null ? b.symbols : BlockSymbols.forVersion(b.mcCode, null);
        }

        public static Builder builder(int mcCode) {
            return new Builder(mcCode);
        }

        public static final class Builder {
            private final int mcCode;
            private String className;
            private boolean waterlogged;
            private boolean emitAnalogOutput = true;
            private boolean emitLifecycleHooks = true;
            private BlockSymbols symbols;

            private Builder(int mcCode) {
                this.mcCode = mcCode;
            }

            public Builder className(String className) {
                this.className = className;
                return this;
            }

            public Builder waterlogged(boolean waterlogged) {
                this.waterlogged = waterlogged;
                return this;
            }

            public Builder emitAnalogOutput(boolean emitAnalogOutput) {
                this.emitAnalogOutput = emitAnalogOutput;
                return this;
            }

            public Builder emitLifecycleHooks(boolean emitLifecycleHooks) {
                this.emitLifecycleHooks = emitLifecycleHooks;
                return this;
            }

            public Builder symbols(BlockSymbols symbols) {
                this.symbols = symbols;
                return this;
            }

            public BlockSpec build() {
                return new BlockSpec(this);
            }
        }
    }

    /**
     * Resolved internal JVM class and method names for emitting a proxy block across 1.7.10,
     * 1.21.1, or 26.1.2 (or against synthetic base classes in unit tests).
     */
    public static final class BlockSymbols {
        public final String block;
        public final String blockProperties;
        public final String blockState;
        public final String blockPos;
        public final String blockGetter;
        public final String levelAccessor;
        public final String level;
        public final String serverLevel;
        public final String collisionContext;
        public final String voxelShape;
        public final String stateBuilder;
        public final String blockPlaceContext;
        public final String fluidState;
        public final String worldlyContainer;
        public final String worldlyContainerHolder;
        public final String simpleWaterloggedBlock;
        public final String direction;
        public final String player;
        public final String livingEntity;
        public final String itemStack;
        public final String interactionHand;
        public final String blockHitResult;
        public final String interactionResult;
        public final String itemInteractionResult;

        // 1.7.10 types
        public final String material17;
        public final String world17;
        public final String blockAccess17;
        public final String aabb17;
        public final String tileEntity17;
        public final String tileEntityProvider17;
        public final String sidedInventory17;

        // Modern method names
        public final String mCreateStateDef;
        public final String mGetStateForPlacement;
        public final String mGetShape;
        public final String mGetCollisionShape;
        public final String mGetContainer;
        public final String mHasAnalogOutput;
        public final String mGetAnalogOutput;
        public final String mGetFluidState;
        public final String mUseItemOn;
        public final String mUseWithoutItem;
        public final String mSetPlacedBy;
        public final String mOnRemove;
        public final String mStateGetBlock;
        public final String mNoOcclusion;
        public final String mDefaultBlockState;
        public final String mRegisterDefaultState;
        public final String mHasProperty;
        public final String mSetValue;

        // 1.7.10 method names
        public final String mOpaque17;
        public final String mNormal17;
        public final String mRenderPass17;
        public final String mCreateTile17;
        public final String mOnBlockPlaced17;
        public final String mSetBounds17;
        public final String mGetCollision17;
        public final String mOnActivated17;
        public final String mOnAdded17;
        public final String mBreakBlock17;
        public final String mTileUpdate17;
        public final String mSidedSlots17;
        public final String mSidedCanInsert17;
        public final String mSidedCanExtract17;
        public final String mInvSize17;
        public final String mInvGet17;
        public final String mInvDecr17;
        public final String mInvClosing17;
        public final String mInvSet17;
        public final String mInvName17;
        public final String mInvHasCustomName17;
        public final String mInvStackLimit17;
        public final String mInvMarkDirty17;
        public final String mInvUseable17;
        public final String mInvOpen17;
        public final String mInvClose17;
        public final String mInvValid17;

        private BlockSymbols(Builder b) {
            this.block = b.block;
            this.blockProperties = b.blockProperties;
            this.blockState = b.blockState;
            this.blockPos = b.blockPos;
            this.blockGetter = b.blockGetter;
            this.levelAccessor = b.levelAccessor;
            this.level = b.level;
            this.serverLevel = b.serverLevel;
            this.collisionContext = b.collisionContext;
            this.voxelShape = b.voxelShape;
            this.stateBuilder = b.stateBuilder;
            this.blockPlaceContext = b.blockPlaceContext;
            this.fluidState = b.fluidState;
            this.worldlyContainer = b.worldlyContainer;
            this.worldlyContainerHolder = b.worldlyContainerHolder;
            this.simpleWaterloggedBlock = b.simpleWaterloggedBlock;
            this.direction = b.direction;
            this.player = b.player;
            this.livingEntity = b.livingEntity;
            this.itemStack = b.itemStack;
            this.interactionHand = b.interactionHand;
            this.blockHitResult = b.blockHitResult;
            this.interactionResult = b.interactionResult;
            this.itemInteractionResult = b.itemInteractionResult;
            this.material17 = b.material17;
            this.world17 = b.world17;
            this.blockAccess17 = b.blockAccess17;
            this.aabb17 = b.aabb17;
            this.tileEntity17 = b.tileEntity17;
            this.tileEntityProvider17 = b.tileEntityProvider17;
            this.sidedInventory17 = b.sidedInventory17;
            this.mCreateStateDef = b.mCreateStateDef;
            this.mGetStateForPlacement = b.mGetStateForPlacement;
            this.mGetShape = b.mGetShape;
            this.mGetCollisionShape = b.mGetCollisionShape;
            this.mGetContainer = b.mGetContainer;
            this.mHasAnalogOutput = b.mHasAnalogOutput;
            this.mGetAnalogOutput = b.mGetAnalogOutput;
            this.mGetFluidState = b.mGetFluidState;
            this.mUseItemOn = b.mUseItemOn;
            this.mUseWithoutItem = b.mUseWithoutItem;
            this.mSetPlacedBy = b.mSetPlacedBy;
            this.mOnRemove = b.mOnRemove;
            this.mStateGetBlock = b.mStateGetBlock;
            this.mNoOcclusion = b.mNoOcclusion;
            this.mDefaultBlockState = b.mDefaultBlockState;
            this.mRegisterDefaultState = b.mRegisterDefaultState;
            this.mHasProperty = b.mHasProperty;
            this.mSetValue = b.mSetValue;
            this.mOpaque17 = b.mOpaque17;
            this.mNormal17 = b.mNormal17;
            this.mRenderPass17 = b.mRenderPass17;
            this.mCreateTile17 = b.mCreateTile17;
            this.mOnBlockPlaced17 = b.mOnBlockPlaced17;
            this.mSetBounds17 = b.mSetBounds17;
            this.mGetCollision17 = b.mGetCollision17;
            this.mOnActivated17 = b.mOnActivated17;
            this.mOnAdded17 = b.mOnAdded17;
            this.mBreakBlock17 = b.mBreakBlock17;
            this.mTileUpdate17 = b.mTileUpdate17;
            this.mSidedSlots17 = b.mSidedSlots17;
            this.mSidedCanInsert17 = b.mSidedCanInsert17;
            this.mSidedCanExtract17 = b.mSidedCanExtract17;
            this.mInvSize17 = b.mInvSize17;
            this.mInvGet17 = b.mInvGet17;
            this.mInvDecr17 = b.mInvDecr17;
            this.mInvClosing17 = b.mInvClosing17;
            this.mInvSet17 = b.mInvSet17;
            this.mInvName17 = b.mInvName17;
            this.mInvHasCustomName17 = b.mInvHasCustomName17;
            this.mInvStackLimit17 = b.mInvStackLimit17;
            this.mInvMarkDirty17 = b.mInvMarkDirty17;
            this.mInvUseable17 = b.mInvUseable17;
            this.mInvOpen17 = b.mInvOpen17;
            this.mInvClose17 = b.mInvClose17;
            this.mInvValid17 = b.mInvValid17;
        }

        /** Resolves default verified symbols for {@code mcCode}, overlaid by {@code st} when non-null. */
        public static BlockSymbols forVersion(int mcCode, SymbolTable st) {
            if (st != null) {
                setSymbols(mcCode, st);
            }
            Builder b = new Builder();
            if (mcCode == MC_1_7_10) {
                b.block = symClass(st, "net/minecraft/block/Block", "aji");
                b.material17 = symClass(st, "net/minecraft/block/material/Material", "awt");
                b.world17 = symClass(st, "net/minecraft/world/World", "ahb");
                b.blockAccess17 = symClass(st, "net/minecraft/world/IBlockAccess", "ahl");
                b.aabb17 = symClass(st, "net/minecraft/util/AxisAlignedBB", "azt");
                b.tileEntity17 = symClass(st, "net/minecraft/tileentity/TileEntity", "aor");
                b.tileEntityProvider17 = symClass(st, "net/minecraft/block/ITileEntityProvider", "akw");
                b.sidedInventory17 = symClass(st, "net/minecraft/inventory/ISidedInventory", "rl");
                b.player = symClass(st, "net/minecraft/entity/player/EntityPlayer", "yz");
                b.itemStack = symClass(st, "net/minecraft/item/ItemStack", "add");
                b.mHasAnalogOutput = "M";
                b.mGetAnalogOutput = "g";
                b.mOpaque17 = "c";
                b.mNormal17 = "d";
                b.mRenderPass17 = "w";
                b.mCreateTile17 = "a";
                b.mOnBlockPlaced17 = "a";
                b.mSetBounds17 = "a";
                b.mGetCollision17 = "a";
                b.mOnActivated17 = "a";
                b.mOnAdded17 = "b";
                b.mBreakBlock17 = "a";
                b.mTileUpdate17 = "h";
                b.mSidedSlots17 = "c";
                b.mSidedCanInsert17 = "a";
                b.mSidedCanExtract17 = "b";
                b.mInvSize17 = "a";
                b.mInvGet17 = "a";
                b.mInvDecr17 = "a";
                b.mInvClosing17 = "a_";
                b.mInvSet17 = "a";
                b.mInvName17 = "b";
                b.mInvHasCustomName17 = "k_";
                b.mInvStackLimit17 = "d";
                b.mInvMarkDirty17 = "e";
                b.mInvUseable17 = "a";
                b.mInvOpen17 = "f";
                b.mInvClose17 = "l_";
                b.mInvValid17 = "b";
                return new BlockSymbols(b);
            }
            boolean is121 = (mcCode == MC_1_21_1);
            String mBlk = "net/minecraft/world/level/block/Block";
            String mBh = "net/minecraft/world/level/block/state/BlockBehaviour";
            String mWch = "net/minecraft/world/WorldlyContainerHolder";
            b.block = symClass(st, mBlk, is121 ? "dfy" : mBlk);
            b.blockProperties = symClass(st, mBh + "$Properties", is121 ? "dtb$d" : mBh + "$Properties");
            b.blockState = symClass(st, "net/minecraft/world/level/block/state/BlockState",
                    is121 ? "dtc" : "net/minecraft/world/level/block/state/BlockState");
            b.blockPos = symClass(st, "net/minecraft/core/BlockPos",
                    is121 ? "jd" : "net/minecraft/core/BlockPos");
            b.blockGetter = symClass(st, "net/minecraft/world/level/BlockGetter",
                    is121 ? "dcc" : "net/minecraft/world/level/BlockGetter");
            b.levelAccessor = symClass(st, "net/minecraft/world/level/LevelAccessor",
                    is121 ? "dcx" : "net/minecraft/world/level/LevelAccessor");
            b.level = symClass(st, "net/minecraft/world/level/Level",
                    is121 ? "dcw" : "net/minecraft/world/level/Level");
            b.serverLevel = symClass(st, "net/minecraft/server/level/ServerLevel",
                    is121 ? "aqu" : "net/minecraft/server/level/ServerLevel");
            b.collisionContext = symClass(st, "net/minecraft/world/phys/shapes/CollisionContext",
                    is121 ? "exh" : "net/minecraft/world/phys/shapes/CollisionContext");
            b.voxelShape = symClass(st, "net/minecraft/world/phys/shapes/VoxelShape",
                    is121 ? "exv" : "net/minecraft/world/phys/shapes/VoxelShape");
            b.stateBuilder = symClass(st, "net/minecraft/world/level/block/state/StateDefinition$Builder",
                    is121 ? "dtd$a" : "net/minecraft/world/level/block/state/StateDefinition$Builder");
            b.blockPlaceContext = symClass(st, "net/minecraft/world/item/context/BlockPlaceContext",
                    is121 ? "cyd" : "net/minecraft/world/item/context/BlockPlaceContext");
            b.fluidState = symClass(st, "net/minecraft/world/level/material/FluidState",
                    is121 ? "epe" : "net/minecraft/world/level/material/FluidState");
            b.worldlyContainer = symClass(st, "net/minecraft/world/WorldlyContainer",
                    is121 ? "brd" : "net/minecraft/world/WorldlyContainer");
            b.worldlyContainerHolder = symClass(st, mWch, is121 ? "bre" : mWch);
            b.simpleWaterloggedBlock = symClass(st, "net/minecraft/world/level/block/SimpleWaterloggedBlock",
                    is121 ? "dna" : "net/minecraft/world/level/block/SimpleWaterloggedBlock");
            b.direction = symClass(st, "net/minecraft/core/Direction",
                    is121 ? "ji" : "net/minecraft/core/Direction");
            b.player = symClass(st, "net/minecraft/world/entity/player/Player",
                    is121 ? "cmx" : "net/minecraft/world/entity/player/Player");
            b.livingEntity = symClass(st, "net/minecraft/world/entity/LivingEntity",
                    is121 ? "btn" : "net/minecraft/world/entity/LivingEntity");
            b.itemStack = symClass(st, "net/minecraft/world/item/ItemStack",
                    is121 ? "cuq" : "net/minecraft/world/item/ItemStack");
            b.interactionHand = symClass(st, "net/minecraft/world/InteractionHand",
                    is121 ? "bqq" : "net/minecraft/world/InteractionHand");
            b.blockHitResult = symClass(st, "net/minecraft/world/phys/BlockHitResult",
                    is121 ? "ewy" : "net/minecraft/world/phys/BlockHitResult");
            b.interactionResult = symClass(st, "net/minecraft/world/InteractionResult",
                    is121 ? "bqr" : "net/minecraft/world/InteractionResult");
            b.itemInteractionResult = is121
                    ? symClass(st, "net/minecraft/world/ItemInteractionResult", "bqt")
                    : b.interactionResult;

            b.mCreateStateDef = symMethod(st, mBlk, "createBlockStateDefinition",
                    "(Lnet/minecraft/world/level/block/state/StateDefinition$Builder;)V",
                    is121 ? "a" : "createBlockStateDefinition");
            b.mGetStateForPlacement = symMethod(st, mBlk, "getStateForPlacement",
                    "(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/level/block/state/BlockState;",
                    is121 ? "a" : "getStateForPlacement");
            b.mGetShape = symMethod(st, mBh, "getShape",
                    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;",
                    is121 ? "a" : "getShape");
            b.mGetCollisionShape = symMethod(st, mBh, "getCollisionShape",
                    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;",
                    is121 ? "b" : "getCollisionShape");
            b.mGetContainer = symMethod(st, mWch, "getContainer",
                    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/WorldlyContainer;",
                    is121 ? "a" : "getContainer");
            b.mHasAnalogOutput = symMethod(st, mBh, "hasAnalogOutputSignal",
                    "(Lnet/minecraft/world/level/block/state/BlockState;)Z",
                    is121 ? "c_" : "hasAnalogOutputSignal");
            b.mGetAnalogOutput = is121
                    ? symMethod(st, mBh, "getAnalogOutputSignal",
                            "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)I", "a")
                    : symMethod(st, mBh, "getAnalogOutputSignal",
                            "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)I",
                            "getAnalogOutputSignal");
            b.mGetFluidState = symMethod(st, mBh, "getFluidState",
                    "(Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/material/FluidState;",
                    is121 ? "b_" : "getFluidState");
            b.mUseItemOn = is121
                    ? symMethod(st, mBh, "useItemOn",
                            "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/ItemInteractionResult;", "a")
                    : symMethod(st, mBh, "useItemOn",
                            "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
                            "useItemOn");
            b.mUseWithoutItem = symMethod(st, mBh, "useWithoutItem",
                    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
                    is121 ? "a" : "useWithoutItem");
            b.mSetPlacedBy = symMethod(st, mBlk, "setPlacedBy",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;)V",
                    is121 ? "a" : "setPlacedBy");
            b.mOnRemove = is121
                    ? symMethod(st, mBh, "onRemove",
                            "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)V", "a")
                    : symMethod(st, mBh, "affectNeighborsAfterRemoval",
                            "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Z)V",
                            "affectNeighborsAfterRemoval");
            b.mStateGetBlock = symMethod(st, mBh + "$BlockStateBase", "getBlock",
                    "()Lnet/minecraft/world/level/block/Block;",
                    is121 ? "b" : "getBlock");
            b.mNoOcclusion = symMethod(st, mBh + "$Properties", "noOcclusion",
                    "()L" + mBh + "$Properties;",
                    is121 ? null : "noOcclusion");
            b.mDefaultBlockState = symMethod(st, mBlk, "defaultBlockState",
                    "()L" + MOJANG_BLOCK_STATE + ";",
                    is121 ? null : "defaultBlockState");
            b.mRegisterDefaultState = symMethod(st, mBlk, "registerDefaultState",
                    "(L" + MOJANG_BLOCK_STATE + ";)V",
                    is121 ? null : "registerDefaultState");
            b.mHasProperty = symMethod(st, MOJANG_STATE_HOLDER, "hasProperty",
                    "(L" + MOJANG_PROPERTY + ";)Z",
                    is121 ? null : "hasProperty");
            b.mSetValue = symMethod(st, MOJANG_STATE_HOLDER, "setValue",
                    "(L" + MOJANG_PROPERTY + ";Ljava/lang/Comparable;)Ljava/lang/Object;",
                    is121 ? null : "setValue");
            return new BlockSymbols(b);
        }

        public Builder toBuilder() {
            Builder b = new Builder();
            b.block = block; b.blockProperties = blockProperties; b.blockState = blockState;
            b.blockPos = blockPos; b.blockGetter = blockGetter; b.levelAccessor = levelAccessor;
            b.level = level; b.serverLevel = serverLevel; b.collisionContext = collisionContext;
            b.voxelShape = voxelShape; b.stateBuilder = stateBuilder; b.blockPlaceContext = blockPlaceContext;
            b.fluidState = fluidState; b.worldlyContainer = worldlyContainer;
            b.worldlyContainerHolder = worldlyContainerHolder; b.simpleWaterloggedBlock = simpleWaterloggedBlock;
            b.direction = direction; b.player = player; b.livingEntity = livingEntity;
            b.itemStack = itemStack; b.interactionHand = interactionHand; b.blockHitResult = blockHitResult;
            b.interactionResult = interactionResult; b.itemInteractionResult = itemInteractionResult;
            b.material17 = material17; b.world17 = world17; b.blockAccess17 = blockAccess17;
            b.aabb17 = aabb17; b.tileEntity17 = tileEntity17; b.tileEntityProvider17 = tileEntityProvider17;
            b.sidedInventory17 = sidedInventory17;
            b.mCreateStateDef = mCreateStateDef; b.mGetStateForPlacement = mGetStateForPlacement;
            b.mGetShape = mGetShape; b.mGetCollisionShape = mGetCollisionShape;
            b.mGetContainer = mGetContainer; b.mHasAnalogOutput = mHasAnalogOutput;
            b.mGetAnalogOutput = mGetAnalogOutput; b.mGetFluidState = mGetFluidState;
            b.mUseItemOn = mUseItemOn; b.mUseWithoutItem = mUseWithoutItem;
            b.mSetPlacedBy = mSetPlacedBy; b.mOnRemove = mOnRemove; b.mStateGetBlock = mStateGetBlock;
            b.mNoOcclusion = mNoOcclusion;
            b.mDefaultBlockState = mDefaultBlockState; b.mRegisterDefaultState = mRegisterDefaultState;
            b.mHasProperty = mHasProperty; b.mSetValue = mSetValue;
            b.mOpaque17 = mOpaque17; b.mNormal17 = mNormal17; b.mRenderPass17 = mRenderPass17;
            b.mCreateTile17 = mCreateTile17; b.mOnBlockPlaced17 = mOnBlockPlaced17;
            b.mSetBounds17 = mSetBounds17; b.mGetCollision17 = mGetCollision17;
            b.mOnActivated17 = mOnActivated17; b.mOnAdded17 = mOnAdded17; b.mBreakBlock17 = mBreakBlock17;
            b.mTileUpdate17 = mTileUpdate17; b.mSidedSlots17 = mSidedSlots17;
            b.mSidedCanInsert17 = mSidedCanInsert17; b.mSidedCanExtract17 = mSidedCanExtract17;
            b.mInvSize17 = mInvSize17; b.mInvGet17 = mInvGet17; b.mInvDecr17 = mInvDecr17;
            b.mInvClosing17 = mInvClosing17; b.mInvSet17 = mInvSet17; b.mInvName17 = mInvName17;
            b.mInvHasCustomName17 = mInvHasCustomName17; b.mInvStackLimit17 = mInvStackLimit17;
            b.mInvMarkDirty17 = mInvMarkDirty17; b.mInvUseable17 = mInvUseable17;
            b.mInvOpen17 = mInvOpen17; b.mInvClose17 = mInvClose17; b.mInvValid17 = mInvValid17;
            return b;
        }

        public static final class Builder {
            String block, blockProperties, blockState, blockPos, blockGetter, levelAccessor, level, serverLevel;
            String collisionContext, voxelShape, stateBuilder, blockPlaceContext, fluidState;
            String worldlyContainer, worldlyContainerHolder, simpleWaterloggedBlock, direction;
            String player, livingEntity, itemStack, interactionHand, blockHitResult;
            String interactionResult, itemInteractionResult;
            String material17, world17, blockAccess17, aabb17, tileEntity17, tileEntityProvider17, sidedInventory17;
            String mCreateStateDef, mGetStateForPlacement, mGetShape, mGetCollisionShape;
            String mGetContainer, mHasAnalogOutput, mGetAnalogOutput, mGetFluidState;
            String mUseItemOn, mUseWithoutItem, mSetPlacedBy, mOnRemove, mStateGetBlock, mNoOcclusion;
            String mDefaultBlockState, mRegisterDefaultState, mHasProperty, mSetValue;
            String mOpaque17, mNormal17, mRenderPass17, mCreateTile17, mOnBlockPlaced17;
            String mSetBounds17, mGetCollision17, mOnActivated17, mOnAdded17, mBreakBlock17;
            String mTileUpdate17, mSidedSlots17, mSidedCanInsert17, mSidedCanExtract17;
            String mInvSize17, mInvGet17, mInvDecr17, mInvClosing17, mInvSet17, mInvName17;
            String mInvHasCustomName17, mInvStackLimit17, mInvMarkDirty17, mInvUseable17;
            String mInvOpen17, mInvClose17, mInvValid17;

            public Builder block(String v) { this.block = toInternal(v); return this; }
            public Builder blockProperties(String v) { this.blockProperties = toInternal(v); return this; }
            public Builder blockState(String v) { this.blockState = toInternal(v); return this; }
            public Builder blockPos(String v) { this.blockPos = toInternal(v); return this; }
            public Builder blockGetter(String v) { this.blockGetter = toInternal(v); return this; }
            public Builder levelAccessor(String v) { this.levelAccessor = toInternal(v); return this; }
            public Builder level(String v) { this.level = toInternal(v); return this; }
            public Builder serverLevel(String v) { this.serverLevel = toInternal(v); return this; }
            public Builder collisionContext(String v) { this.collisionContext = toInternal(v); return this; }
            public Builder voxelShape(String v) { this.voxelShape = toInternal(v); return this; }
            public Builder stateBuilder(String v) { this.stateBuilder = toInternal(v); return this; }
            public Builder blockPlaceContext(String v) { this.blockPlaceContext = toInternal(v); return this; }
            public Builder fluidState(String v) { this.fluidState = toInternal(v); return this; }
            public Builder worldlyContainer(String v) { this.worldlyContainer = toInternal(v); return this; }
            public Builder worldlyContainerHolder(String v) { this.worldlyContainerHolder = toInternal(v); return this; }
            public Builder simpleWaterloggedBlock(String v) { this.simpleWaterloggedBlock = toInternal(v); return this; }
            public Builder direction(String v) { this.direction = toInternal(v); return this; }
            public Builder player(String v) { this.player = toInternal(v); return this; }
            public Builder livingEntity(String v) { this.livingEntity = toInternal(v); return this; }
            public Builder itemStack(String v) { this.itemStack = toInternal(v); return this; }
            public Builder interactionHand(String v) { this.interactionHand = toInternal(v); return this; }
            public Builder blockHitResult(String v) { this.blockHitResult = toInternal(v); return this; }
            public Builder interactionResult(String v) { this.interactionResult = toInternal(v); return this; }
            public Builder itemInteractionResult(String v) { this.itemInteractionResult = toInternal(v); return this; }
            public Builder material17(String v) { this.material17 = toInternal(v); return this; }
            public Builder world17(String v) { this.world17 = toInternal(v); return this; }
            public Builder blockAccess17(String v) { this.blockAccess17 = toInternal(v); return this; }
            public Builder aabb17(String v) { this.aabb17 = toInternal(v); return this; }
            public Builder tileEntity17(String v) { this.tileEntity17 = toInternal(v); return this; }
            public Builder tileEntityProvider17(String v) { this.tileEntityProvider17 = toInternal(v); return this; }
            public Builder sidedInventory17(String v) { this.sidedInventory17 = toInternal(v); return this; }
            public Builder mCreateStateDef(String v) { this.mCreateStateDef = v; return this; }
            public Builder mGetStateForPlacement(String v) { this.mGetStateForPlacement = v; return this; }
            public Builder mGetShape(String v) { this.mGetShape = v; return this; }
            public Builder mGetCollisionShape(String v) { this.mGetCollisionShape = v; return this; }
            public Builder mGetContainer(String v) { this.mGetContainer = v; return this; }
            public Builder mHasAnalogOutput(String v) { this.mHasAnalogOutput = v; return this; }
            public Builder mGetAnalogOutput(String v) { this.mGetAnalogOutput = v; return this; }
            public Builder mGetFluidState(String v) { this.mGetFluidState = v; return this; }
            public Builder mUseItemOn(String v) { this.mUseItemOn = v; return this; }
            public Builder mUseWithoutItem(String v) { this.mUseWithoutItem = v; return this; }
            public Builder mSetPlacedBy(String v) { this.mSetPlacedBy = v; return this; }
            public Builder mOnRemove(String v) { this.mOnRemove = v; return this; }
            public Builder mStateGetBlock(String v) { this.mStateGetBlock = v; return this; }
            public Builder mNoOcclusion(String v) { this.mNoOcclusion = v; return this; }
            public Builder mDefaultBlockState(String v) { this.mDefaultBlockState = v; return this; }
            public Builder mRegisterDefaultState(String v) { this.mRegisterDefaultState = v; return this; }
            public Builder mHasProperty(String v) { this.mHasProperty = v; return this; }
            public Builder mSetValue(String v) { this.mSetValue = v; return this; }

            public BlockSymbols build() {
                return new BlockSymbols(this);
            }
        }
    }

    // -----------------------------------------------------------------------
    // Package-private JVMS-4.1 Java 8 classfile emitter (shared with ProxyItemFactory)
    // -----------------------------------------------------------------------

    static final class Label {
        int pc = -1;
        final List<Integer> patches = new ArrayList<Integer>();
        VType[] locals;
        VType[] stack;
    }

    static final class VType {
        static final int TAG_TOP = 0;
        static final int TAG_INTEGER = 1;
        static final int TAG_FLOAT = 2;
        static final int TAG_DOUBLE = 3;
        static final int TAG_LONG = 4;
        static final int TAG_NULL = 5;
        static final int TAG_UNINIT_THIS = 6;
        static final int TAG_OBJECT = 7;

        static final VType TOP = new VType(TAG_TOP, null);
        static final VType INT = new VType(TAG_INTEGER, null);
        static final VType FLOAT = new VType(TAG_FLOAT, null);
        static final VType DOUBLE = new VType(TAG_DOUBLE, null);
        static final VType LONG = new VType(TAG_LONG, null);
        static final VType NULL = new VType(TAG_NULL, null);
        static final VType UNINIT_THIS = new VType(TAG_UNINIT_THIS, null);
        static final VType OBJECT = new VType(TAG_OBJECT, "java/lang/Object");

        final int tag;
        final String internalName;

        private VType(int tag, String internalName) {
            this.tag = tag;
            this.internalName = internalName;
        }

        static VType object(String internalName) {
            return "java/lang/Object".equals(internalName) ? OBJECT : new VType(TAG_OBJECT, internalName);
        }

        static VType fromDescriptor(String desc) {
            char c = desc.charAt(0);
            switch (c) {
                case 'Z': case 'B': case 'C': case 'S': case 'I': return INT;
                case 'F': return FLOAT;
                case 'D': return DOUBLE;
                case 'J': return LONG;
                case 'L': return object(desc.substring(1, desc.length() - 1));
                case '[': return object(desc);
                default: throw new IllegalArgumentException("unsupported descriptor: " + desc);
            }
        }

        boolean isWide() {
            return tag == TAG_LONG || tag == TAG_DOUBLE;
        }

        boolean isRef() {
            return tag == TAG_OBJECT || tag == TAG_NULL || tag == TAG_UNINIT_THIS;
        }

        static VType merge(VType a, VType b) {
            if (a == null || b == null || a == TOP || b == TOP) {
                return TOP;
            }
            if (a.equals(b)) {
                return a;
            }
            if (a == NULL && b.isRef()) {
                return b;
            }
            if (b == NULL && a.isRef()) {
                return a;
            }
            if (a.isRef() && b.isRef()) {
                return OBJECT;
            }
            return TOP;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof VType)) return false;
            VType v = (VType) o;
            return tag == v.tag && Objects.equals(internalName, v.internalName);
        }

        @Override
        public int hashCode() {
            return 31 * tag + (internalName == null ? 0 : internalName.hashCode());
        }
    }

    static final class ClassWriter8 {
        static final int ACC_PUBLIC = 0x0001;
        static final int ACC_PRIVATE = 0x0002;
        static final int ACC_PROTECTED = 0x0004;
        static final int ACC_STATIC = 0x0008;
        static final int ACC_FINAL = 0x0010;
        static final int ACC_SUPER = 0x0020;
        static final int ACC_SYNTHETIC = 0x1000;
        static final int ACC_ENUM = 0x4000;
        static final int T_INT = 10;

        final String thisName;
        final String superName;
        private final int access;
        private final int thisIdx;
        private final int superIdx;
        private final int[] ifaceIdx;
        private final ByteArrayOutputStream cpBytes = new ByteArrayOutputStream(1024);
        private final DataOutputStream cp = new DataOutputStream(cpBytes);
        private int cpCount = 1;
        private final Map<String, Integer> utf8Pool = new HashMap<String, Integer>();
        private final Map<Integer, Integer> intPool = new HashMap<Integer, Integer>();
        private final Map<Float, Integer> floatPool = new HashMap<Float, Integer>();
        private final Map<Long, Integer> longPool = new HashMap<Long, Integer>();
        private final Map<String, Integer> classPool = new HashMap<String, Integer>();
        private final Map<String, Integer> stringPool = new HashMap<String, Integer>();
        private final Map<String, Integer> natPool = new HashMap<String, Integer>();
        private final Map<String, Integer> refPool = new HashMap<String, Integer>();
        private final List<int[]> fields = new ArrayList<int[]>();
        private final List<byte[]> methods = new ArrayList<byte[]>();

        ClassWriter8(String thisName, String superName, String[] interfaces, int access) {
            this.thisName = thisName;
            this.superName = superName;
            this.access = access;
            this.thisIdx = cpClass(thisName);
            this.superIdx = cpClass(superName);
            if (interfaces == null || interfaces.length == 0) {
                this.ifaceIdx = EMPTY_INTS;
            } else {
                this.ifaceIdx = new int[interfaces.length];
                for (int i = 0; i < interfaces.length; i++) {
                    this.ifaceIdx[i] = cpClass(interfaces[i]);
                }
            }
        }

        void addField(int flags, String name, String desc) {
            fields.add(new int[] { flags, cpUtf8(name), cpUtf8(desc) });
        }

        CodeBuilder8 method(int flags, String name, String desc) {
            return new CodeBuilder8(this, flags, name, desc);
        }

        void finishMethod(byte[] methodRecord) {
            methods.add(methodRecord);
        }

        int cpUtf8(String s) {
            Integer ex = utf8Pool.get(s);
            if (ex != null) return ex.intValue();
            try {
                cp.writeByte(1);
                cp.writeUTF(s);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            int idx = cpCount++;
            utf8Pool.put(s, Integer.valueOf(idx));
            return idx;
        }

        int cpInt(int v) {
            Integer key = Integer.valueOf(v);
            Integer ex = intPool.get(key);
            if (ex != null) return ex.intValue();
            try {
                cp.writeByte(3);
                cp.writeInt(v);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            int idx = cpCount++;
            intPool.put(key, Integer.valueOf(idx));
            return idx;
        }

        int cpFloat(float v) {
            Float key = Float.valueOf(v);
            Integer ex = floatPool.get(key);
            if (ex != null) return ex.intValue();
            try {
                cp.writeByte(4);
                cp.writeInt(Float.floatToRawIntBits(v));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            int idx = cpCount++;
            floatPool.put(key, Integer.valueOf(idx));
            return idx;
        }

        int cpLong(long v) {
            Long key = Long.valueOf(v);
            Integer ex = longPool.get(key);
            if (ex != null) return ex.intValue();
            try {
                cp.writeByte(5);
                cp.writeLong(v);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            int idx = cpCount;
            cpCount += 2;
            longPool.put(key, Integer.valueOf(idx));
            return idx;
        }

        int cpClass(String internal) {
            Integer ex = classPool.get(internal);
            if (ex != null) return ex.intValue();
            int u = cpUtf8(internal);
            try {
                cp.writeByte(7);
                cp.writeShort(u);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            int idx = cpCount++;
            classPool.put(internal, Integer.valueOf(idx));
            return idx;
        }

        int cpString(String s) {
            Integer ex = stringPool.get(s);
            if (ex != null) return ex.intValue();
            int u = cpUtf8(s);
            try {
                cp.writeByte(8);
                cp.writeShort(u);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            int idx = cpCount++;
            stringPool.put(s, Integer.valueOf(idx));
            return idx;
        }

        int cpNat(String name, String desc) {
            String key = name + '\0' + desc;
            Integer ex = natPool.get(key);
            if (ex != null) return ex.intValue();
            int n = cpUtf8(name);
            int d = cpUtf8(desc);
            try {
                cp.writeByte(12);
                cp.writeShort(n);
                cp.writeShort(d);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            int idx = cpCount++;
            natPool.put(key, Integer.valueOf(idx));
            return idx;
        }

        int cpMemberRef(int tag, String owner, String name, String desc) {
            String key = tag + "\0" + owner + "\0" + name + "\0" + desc;
            Integer ex = refPool.get(key);
            if (ex != null) return ex.intValue();
            int c = cpClass(owner);
            int nat = cpNat(name, desc);
            try {
                cp.writeByte(tag);
                cp.writeShort(c);
                cp.writeShort(nat);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            int idx = cpCount++;
            refPool.put(key, Integer.valueOf(idx));
            return idx;
        }

        byte[] toByteArray() {
            if (cpCount > 65535) {
                throw new IllegalStateException("constant pool overflow: " + cpCount);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(cpBytes.size() + 512);
            DataOutputStream d = new DataOutputStream(out);
            try {
                d.writeInt(0xCAFEBABE);
                d.writeShort(0);
                d.writeShort(CLASS_MAJOR_JAVA_8);
                d.writeShort(cpCount);
                cpBytes.writeTo(d);
                d.writeShort(access);
                d.writeShort(thisIdx);
                d.writeShort(superIdx);
                d.writeShort(ifaceIdx.length);
                for (int i = 0; i < ifaceIdx.length; i++) {
                    d.writeShort(ifaceIdx[i]);
                }
                d.writeShort(fields.size());
                for (int i = 0; i < fields.size(); i++) {
                    int[] f = fields.get(i);
                    d.writeShort(f[0]);
                    d.writeShort(f[1]);
                    d.writeShort(f[2]);
                    d.writeShort(0);
                }
                d.writeShort(methods.size());
                for (int i = 0; i < methods.size(); i++) {
                    d.write(methods.get(i));
                }
                d.writeShort(0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            return out.toByteArray();
        }
    }

    static final class CodeBuilder8 {
        private final ClassWriter8 cw;
        private final int access;
        private final String name;
        private final String desc;
        private final ByteArrayOutputStream code = new ByteArrayOutputStream(128);
        private final List<VType> locals = new ArrayList<VType>();
        private final List<VType> stack = new ArrayList<VType>();
        private final List<Label> boundLabels = new ArrayList<Label>();
        private int stackDepth = 0;
        private int maxStack = 0;
        private int maxLocals = 0;
        private boolean reachable = true;

        CodeBuilder8(ClassWriter8 cw, int access, String name, String desc) {
            this.cw = cw;
            this.access = access;
            this.name = name;
            this.desc = desc;
            if ((access & ClassWriter8.ACC_STATIC) == 0) {
                locals.add("<init>".equals(name) ? VType.UNINIT_THIS : VType.object(cw.thisName));
            }
            List<VType> params = parseParamTypes(desc);
            for (int i = 0; i < params.size(); i++) {
                VType p = params.get(i);
                locals.add(p);
                if (p.isWide()) {
                    locals.add(VType.TOP);
                }
            }
            this.maxLocals = locals.size();
        }

        private void push(VType t) {
            stack.add(t);
            stackDepth += t.isWide() ? 2 : 1;
            if (stackDepth > maxStack) {
                maxStack = stackDepth;
            }
        }

        private VType popType() {
            VType t = stack.remove(stack.size() - 1);
            stackDepth -= t.isWide() ? 2 : 1;
            return t;
        }

        private void setLocal(int idx, VType t) {
            while (locals.size() <= idx + (t.isWide() ? 1 : 0)) {
                locals.add(VType.TOP);
            }
            locals.set(idx, t);
            if (t.isWide()) {
                locals.set(idx + 1, VType.TOP);
            }
            int needed = idx + (t.isWide() ? 2 : 1);
            if (needed > maxLocals) {
                maxLocals = needed;
            }
        }

        private VType getLocal(int idx) {
            VType t = locals.get(idx);
            int needed = idx + (t.isWide() ? 2 : 1);
            if (needed > maxLocals) {
                maxLocals = needed;
            }
            return t;
        }

        private void u1(int v) {
            code.write(v & 0xFF);
        }

        private void u2(int v) {
            code.write((v >>> 8) & 0xFF);
            code.write(v & 0xFF);
        }

        private void recordBranchTarget(Label l) {
            VType[] curL = trimmedLocalsArray();
            VType[] curS = stack.toArray(new VType[stack.size()]);
            if (l.locals == null) {
                l.locals = curL;
                l.stack = curS;
            } else {
                int len = Math.min(l.locals.length, curL.length);
                VType[] merged = new VType[len];
                for (int i = 0; i < len; i++) {
                    merged[i] = VType.merge(l.locals[i], curL[i]);
                }
                l.locals = trimTrailingTop(merged);
                if (l.stack.length != curS.length) {
                    throw new IllegalStateException("stack height mismatch at label in " + name + desc);
                }
                VType[] ms = new VType[curS.length];
                for (int i = 0; i < curS.length; i++) {
                    ms[i] = VType.merge(l.stack[i], curS[i]);
                }
                l.stack = ms;
            }
        }

        private VType[] trimmedLocalsArray() {
            return trimTrailingTop(locals.toArray(new VType[locals.size()]));
        }

        private static VType[] trimTrailingTop(VType[] arr) {
            int end = arr.length;
            while (end > 0 && arr[end - 1] == VType.TOP && !(end >= 2 && arr[end - 2].isWide())) {
                end--;
            }
            return end == arr.length ? arr : Arrays.copyOf(arr, end);
        }

        private CodeBuilder8 branch(int opcode, Label target) {
            recordBranchTarget(target);
            int opPc = code.size();
            u1(opcode);
            if (target.pc >= 0) {
                int rel = target.pc - opPc;
                checkBranchOffset(rel);
                u2(rel);
            } else {
                target.patches.add(Integer.valueOf(opPc));
                u2(0);
            }
            return this;
        }

        private static void checkBranchOffset(int rel) {
            if (rel < Short.MIN_VALUE || rel > Short.MAX_VALUE) {
                throw new IllegalStateException("branch offset overflow: " + rel);
            }
        }

        CodeBuilder8 bind(Label l) {
            if (l.pc >= 0) {
                throw new IllegalStateException("label already bound in " + name + desc);
            }
            l.pc = code.size();
            if (reachable) {
                recordBranchTarget(l);
            } else if (l.locals == null) {
                l.locals = trimmedLocalsArray();
                l.stack = stack.toArray(new VType[stack.size()]);
            }
            locals.clear();
            for (int i = 0; i < l.locals.length; i++) {
                locals.add(l.locals[i]);
            }
            stack.clear();
            stackDepth = 0;
            for (int i = 0; i < l.stack.length; i++) {
                push(l.stack[i]);
            }
            reachable = true;
            boundLabels.add(l);
            return this;
        }

        CodeBuilder8 aconstNull() { u1(0x01); push(VType.NULL); return this; }
        CodeBuilder8 lconst0() { u1(0x09); push(VType.LONG); return this; }
        CodeBuilder8 fconst0() { u1(0x0B); push(VType.FLOAT); return this; }

        CodeBuilder8 iconst(int v) {
            if (v >= -1 && v <= 5) {
                u1(0x03 + v);
            } else if (v >= Byte.MIN_VALUE && v <= Byte.MAX_VALUE) {
                u1(0x10);
                u1(v);
            } else if (v >= Short.MIN_VALUE && v <= Short.MAX_VALUE) {
                u1(0x11);
                u2(v);
            } else {
                ldcIndex(cw.cpInt(v));
            }
            push(VType.INT);
            return this;
        }

        CodeBuilder8 ldcFloat(float v) {
            if (Float.floatToRawIntBits(v) == 0) {
                u1(0x0B);
            } else {
                ldcIndex(cw.cpFloat(v));
            }
            push(VType.FLOAT);
            return this;
        }

        CodeBuilder8 ldcLong(long v) {
            if (v == 0L) {
                u1(0x09);
            } else if (v == 1L) {
                u1(0x0A);
            } else {
                u1(0x14);
                u2(cw.cpLong(v));
            }
            push(VType.LONG);
            return this;
        }

        CodeBuilder8 ldcString(String s) {
            ldcIndex(cw.cpString(s));
            push(VType.object("java/lang/String"));
            return this;
        }

        CodeBuilder8 ldcClass(String internal) {
            ldcIndex(cw.cpClass(internal));
            push(VType.object("java/lang/Class"));
            return this;
        }

        private void ldcIndex(int idx) {
            if (idx <= 255) {
                u1(0x12);
                u1(idx);
            } else {
                u1(0x13);
                u2(idx);
            }
        }

        CodeBuilder8 iload(int idx) {
            if (idx <= 3) u1(0x1A + idx); else { u1(0x15); u1(idx); }
            push(getLocal(idx));
            return this;
        }

        CodeBuilder8 fload(int idx) {
            if (idx <= 3) u1(0x22 + idx); else { u1(0x17); u1(idx); }
            push(getLocal(idx));
            return this;
        }

        CodeBuilder8 aload(int idx) {
            if (idx <= 3) u1(0x2A + idx); else { u1(0x19); u1(idx); }
            push(getLocal(idx));
            return this;
        }

        CodeBuilder8 istore(int idx) {
            VType t = popType();
            if (idx <= 3) u1(0x3B + idx); else { u1(0x36); u1(idx); }
            setLocal(idx, t);
            return this;
        }

        CodeBuilder8 astore(int idx) {
            VType t = popType();
            if (idx <= 3) u1(0x4B + idx); else { u1(0x3A); u1(idx); }
            setLocal(idx, t);
            return this;
        }

        CodeBuilder8 iastore() { u1(0x4F); popType(); popType(); popType(); return this; }
        CodeBuilder8 aastore() { u1(0x53); popType(); popType(); popType(); return this; }
        CodeBuilder8 pop() { u1(0x57); popType(); return this; }

        CodeBuilder8 dup() {
            VType t = stack.get(stack.size() - 1);
            if (t.isWide()) {
                throw new IllegalStateException("dup on wide category-2 value");
            }
            u1(0x59);
            push(t);
            return this;
        }

        CodeBuilder8 iand() { u1(0x7E); popType(); popType(); push(VType.INT); return this; }
        CodeBuilder8 land() { u1(0x7F); popType(); popType(); push(VType.LONG); return this; }
        CodeBuilder8 lcmp() { u1(0x94); popType(); popType(); push(VType.INT); return this; }
        CodeBuilder8 fcmpl() { u1(0x95); popType(); popType(); push(VType.INT); return this; }

        CodeBuilder8 ifeq(Label l) { popType(); return branch(0x99, l); }
        CodeBuilder8 ifne(Label l) { popType(); return branch(0x9A, l); }
        CodeBuilder8 iflt(Label l) { popType(); return branch(0x9B, l); }
        CodeBuilder8 ifle(Label l) { popType(); return branch(0x9E, l); }
        CodeBuilder8 ifAcmpeq(Label l) { popType(); popType(); return branch(0xA5, l); }
        CodeBuilder8 ifnull(Label l) { popType(); return branch(0xC6, l); }
        CodeBuilder8 ifnonnull(Label l) { popType(); return branch(0xC7, l); }

        CodeBuilder8 gotoLabel(Label l) {
            branch(0xA7, l);
            reachable = false;
            return this;
        }

        CodeBuilder8 ireturn() { u1(0xAC); popType(); reachable = false; return this; }
        CodeBuilder8 freturn() { u1(0xAE); popType(); reachable = false; return this; }
        CodeBuilder8 areturn() { u1(0xB0); popType(); reachable = false; return this; }
        CodeBuilder8 vreturn() { u1(0xB1); reachable = false; return this; }

        CodeBuilder8 getstatic(String owner, String fname, String fdesc) {
            u1(0xB2);
            u2(cw.cpMemberRef(9, owner, fname, fdesc));
            push(VType.fromDescriptor(fdesc));
            return this;
        }

        CodeBuilder8 putstatic(String owner, String fname, String fdesc) {
            u1(0xB3);
            u2(cw.cpMemberRef(9, owner, fname, fdesc));
            popType();
            return this;
        }

        CodeBuilder8 getfield(String owner, String fname, String fdesc) {
            u1(0xB4);
            u2(cw.cpMemberRef(9, owner, fname, fdesc));
            popType();
            push(VType.fromDescriptor(fdesc));
            return this;
        }

        CodeBuilder8 putfield(String owner, String fname, String fdesc) {
            u1(0xB5);
            u2(cw.cpMemberRef(9, owner, fname, fdesc));
            popType();
            popType();
            return this;
        }

        CodeBuilder8 invokevirtual(String owner, String mname, String mdesc) {
            return invoke(0xB6, 10, owner, mname, mdesc, false);
        }

        CodeBuilder8 invokespecial(String owner, String mname, String mdesc) {
            return invoke(0xB7, 10, owner, mname, mdesc, false);
        }

        CodeBuilder8 invokestatic(String owner, String mname, String mdesc) {
            return invoke(0xB8, 10, owner, mname, mdesc, true);
        }

        private CodeBuilder8 invoke(int op, int refTag, String owner, String mname, String mdesc, boolean isStatic) {
            u1(op);
            u2(cw.cpMemberRef(refTag, owner, mname, mdesc));
            List<VType> params = parseParamTypes(mdesc);
            for (int i = 0; i < params.size(); i++) {
                popType();
            }
            if (!isStatic) {
                VType recv = popType();
                if ("<init>".equals(mname) && recv == VType.UNINIT_THIS) {
                    VType initObj = VType.object(cw.thisName);
                    for (int i = 0; i < locals.size(); i++) {
                        if (locals.get(i) == VType.UNINIT_THIS) {
                            locals.set(i, initObj);
                        }
                    }
                    for (int i = 0; i < stack.size(); i++) {
                        if (stack.get(i) == VType.UNINIT_THIS) {
                            stack.set(i, initObj);
                        }
                    }
                }
            }
            String ret = mdesc.substring(mdesc.indexOf(')') + 1);
            if (!"V".equals(ret)) {
                push(VType.fromDescriptor(ret));
            }
            return this;
        }

        CodeBuilder8 newObj(String internal) {
            u1(0xBB);
            u2(cw.cpClass(internal));
            // Used only in linear <clinit> enum construction before invokespecial (no intervening branches).
            push(VType.object(internal));
            return this;
        }

        CodeBuilder8 newarray(int atype) {
            u1(0xBC);
            u1(atype);
            popType();
            push(VType.object("[I"));
            return this;
        }

        CodeBuilder8 anewarray(String internal) {
            u1(0xBD);
            u2(cw.cpClass(internal));
            popType();
            push(VType.object(internal.startsWith("[") ? "[" + internal : "[L" + internal + ";"));
            return this;
        }

        CodeBuilder8 checkcast(String internal) {
            u1(0xC0);
            u2(cw.cpClass(internal));
            popType();
            push(VType.object(internal));
            return this;
        }

        void finish() {
            byte[] raw = code.toByteArray();
            // Deduplicate bound labels sharing the same bytecode offset.
            Map<Integer, Label> byPc = new LinkedHashMap<Integer, Label>();
            for (int i = 0; i < boundLabels.size(); i++) {
                Label l = boundLabels.get(i);
                for (int j = 0; j < l.patches.size(); j++) {
                    int opPc = l.patches.get(j).intValue();
                    int rel = l.pc - opPc;
                    checkBranchOffset(rel);
                    raw[opPc + 1] = (byte) ((rel >>> 8) & 0xFF);
                    raw[opPc + 2] = (byte) (rel & 0xFF);
                }
                if (l.patches.isEmpty()) {
                    continue;
                }
                byPc.put(Integer.valueOf(l.pc), l);
            }

            byte[] smtAttr = buildStackMapTable(byPc);
            int codeAttrName = cw.cpUtf8("Code");
            int smtAttrName = smtAttr != null ? cw.cpUtf8("StackMapTable") : 0;
            int nameIdx = cw.cpUtf8(name);
            int descIdx = cw.cpUtf8(desc);

            ByteArrayOutputStream rec = new ByteArrayOutputStream(raw.length + 64);
            DataOutputStream d = new DataOutputStream(rec);
            try {
                d.writeShort(access);
                d.writeShort(nameIdx);
                d.writeShort(descIdx);
                d.writeShort(1); // Code attribute
                int codeAttrLen = 2 + 2 + 4 + raw.length + 2 + 2
                        + (smtAttr != null ? (6 + smtAttr.length) : 0);
                d.writeShort(codeAttrName);
                d.writeInt(codeAttrLen);
                d.writeShort(maxStack);
                d.writeShort(maxLocals);
                d.writeInt(raw.length);
                d.write(raw);
                d.writeShort(0); // exception_table_length
                if (smtAttr != null) {
                    d.writeShort(1);
                    d.writeShort(smtAttrName);
                    d.writeInt(smtAttr.length);
                    d.write(smtAttr);
                } else {
                    d.writeShort(0);
                }
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            cw.finishMethod(rec.toByteArray());
        }

        private byte[] buildStackMapTable(Map<Integer, Label> byPc) {
            if (byPc.isEmpty()) {
                return null;
            }
            int[] pcs = new int[byPc.size()];
            int k = 0;
            for (Integer pc : byPc.keySet()) {
                pcs[k++] = pc.intValue();
            }
            Arrays.sort(pcs);

            ByteArrayOutputStream out = new ByteArrayOutputStream(64);
            DataOutputStream d = new DataOutputStream(out);
            try {
                d.writeShort(pcs.length);
                int prevPc = -1;
                for (int i = 0; i < pcs.length; i++) {
                    int pc = pcs[i];
                    int delta = (prevPc < 0) ? pc : (pc - prevPc - 1);
                    Label l = byPc.get(Integer.valueOf(pc));
                    List<VType> locEntries = collapseWide(l.locals);
                    d.writeByte(255); // full_frame
                    d.writeShort(delta);
                    d.writeShort(locEntries.size());
                    for (int li = 0; li < locEntries.size(); li++) {
                        writeVType(d, locEntries.get(li));
                    }
                    d.writeShort(l.stack.length);
                    for (int si = 0; si < l.stack.length; si++) {
                        writeVType(d, l.stack[si]);
                    }
                    prevPc = pc;
                }
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            return out.toByteArray();
        }

        private static List<VType> collapseWide(VType[] slotIndexed) {
            List<VType> out = new ArrayList<VType>(slotIndexed.length);
            int i = 0;
            while (i < slotIndexed.length) {
                VType t = slotIndexed[i];
                out.add(t);
                i += t.isWide() ? 2 : 1;
            }
            return out;
        }

        private void writeVType(DataOutputStream d, VType t) throws IOException {
            d.writeByte(t.tag);
            if (t.tag == VType.TAG_OBJECT) {
                d.writeShort(cw.cpClass(t.internalName));
            }
        }

        private static List<VType> parseParamTypes(String mdesc) {
            List<VType> out = new ArrayList<VType>();
            int i = 1;
            int end = mdesc.indexOf(')');
            while (i < end) {
                int start = i;
                while (mdesc.charAt(i) == '[') {
                    i++;
                }
                if (mdesc.charAt(i) == 'L') {
                    i = mdesc.indexOf(';', i) + 1;
                } else {
                    i++;
                }
                out.add(VType.fromDescriptor(mdesc.substring(start, i)));
            }
            return out;
        }
    }
}
