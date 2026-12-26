package com.marrow.hostcore;

import java.io.File;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The {@code 26.4.1} adapter must load on a dedicated server, whose jar has no client classes. Naming one in a method
 * is fine as long as the method never runs there, but the JVM verifies a class as a whole, and it loads any class whose
 * place in the hierarchy it has to know, such as a {@code ClientLevel} passed as a {@code Level}.
 */
public final class DedicatedServerTest {
    private static final String ADAPTER_PKG = "com/marrow/mc264/";
    private static final List<String> CLIENT_ONLY = List.of(
        "net/minecraft/client/",
        "com/mojang/blaze3d/",
        "com/mojang/renderpearl/",
        "com/mojang/realmsclient/",
        "org/lwjgl/"
    );

    /** Top-level {@code com.marrow.mc264} classes that are only ever loaded on a client. */
    private static final Set<String> CLIENT_ONLY_ADAPTER_CLASSES = Set.of(
        "AnimatedSpriteAccel",
        "CreativeTabPages",
        "EntityCullBridge",
        "HudCacheBridge",
        "LightPass",
        "LightShaders",
        "MarrowPackConsentScreen",
        "MarrowScreen",
        "Mc264AgentDriver",
        "Mc264Atmosphere",
        "Mc264BlockAppearance",
        "Mc264BlockOpsClient",
        "Mc264BlockTintsClient",
        "Mc264BoatsClient",
        "Mc264ClientCommands",
        "Mc264ClientMenuEx",
        "Mc264EmiMenu",
        "Mc264ClientRecipes",
        "Mc264ClientRegistrySwap",
        "Mc264Keybinds",
        "Mc264ModMeta",
        "Mc264ScreenHooks",
        "Mc264ContainerScreen",
        "Mc264DebugScreen",
        "Mc264EntityPose",
        "Mc264BannerCloth",
        "Mc264BlockEntityPose",
        "Mc264ClientParticles",
        "AnvilScreenAccess",
        "ChatScreenAccess",
        "GuiGraphicsBlitAccess",
        "Mc264HeldCanvas",
        "Mc264ClientVoices",
        "Mc264FrameReadback",
        "Mc264WeatherControl",
        "Mc264Clipboard",
        "Mc264DetachedCamera",
        "Mc264EntityItemRenderer",
        "Mc264FluidBoxModel",
        "Mc264FluidsClient",
        "Mc264MobRenderer",
        "Mc264EntityCarrierClient",
        "Mc264EntityTraitsClient",
        "Mc264ProjectilesClient",
        "Mc264EntityBasesClient",
        "BlockEntityRenderStateAccess",
        "Mc264ChestsClient",
        "Mc264SkullsClient",
        "Mc264Wearables",
        "Mc264HeldItemTint",
        "Mc264HostAssets",
        "Mc264HudPhases",
        "Mc264ItemTooltips",
        "Mc264LodRenderer",
        "Mc264PackLoadHost",
        "Mc264PackSyncClient",
        "Mc264MimicModels",
        "Mc264LayeredItemModel",
        "Mc264ArmorLayers",
        "MarrowConcentricRingsSource",
        "Mc264ConnectedModels",
        "Mc264ConnectedRadiusModel",
        "Mc264Particles",
        "Mc264PlayerTab",
        "Mc264ScreenFlags",
        "Mc264ScreenText",
        "Mc264TooltipBridge",
        "Mc264SeamMask",
        "Mc264WorldIdentityClient",
        "Mc264BlockScene",
        "Mc264WorldItemText",
        "Passes",
        "RenderpearlBuiltinPipelines",
        "RenderpearlFrameAccel",
        "RenderpearlItemIconBaker",
        "RenderpearlMrhiReplayer",
        "RenderpearlTerrainAccel",
        "RenderpearlVulkanAccel",
        "RenderpearlWorldBridge",
        "TerrainMaterialClassifier",
        "TerrainShaderAccel",
        "TerrainShaderHooks",
        "TerrainStrandSubdivider",
        "TerrainSwOccluder"
    );

    private DedicatedServerTest() {}

    private static boolean clientOnly(String internalName) {
        String base = stripArray(internalName);
        return CLIENT_ONLY.stream().anyMatch(base::startsWith);
    }

    private static boolean clientOnlyAdapter(String internalName) {
        String base = stripArray(internalName);
        if (!base.startsWith(ADAPTER_PKG)) {
            return false;
        }
        String rel = base.substring(ADAPTER_PKG.length());
        if (rel.startsWith("metal/") || rel.startsWith("bloodstream/")) {
            return true;
        }
        int dollar = rel.indexOf('$');
        String top = dollar >= 0 ? rel.substring(0, dollar) : rel;
        return CLIENT_ONLY_ADAPTER_CLASSES.contains(top);
    }

    private static boolean blockedOnServer(String internalName) {
        return clientOnly(internalName) || clientOnlyAdapter(internalName);
    }

    private static boolean hasClientSupertype(ClassModel type) {
        return type.superclass().map(ClassEntry::asInternalName).filter(DedicatedServerTest::blockedOnServer).isPresent()
            || type.interfaces().stream().map(ClassEntry::asInternalName).anyMatch(DedicatedServerTest::blockedOnServer);
    }

    /** Client classes that verifying {@code type} loads, each with the method that needs it. */
    private static Set<String> loadedByVerifier(ClassModel type, ClassHierarchyResolver game) {
        Set<String> found = new TreeSet<>();
        for (MethodModel method : type.methods()) {
            ClassHierarchyResolver recording = desc -> {
                String name = internalName(desc);
                if (blockedOnServer(name)) {
                    found.add(method.methodName().stringValue() + " needs " + name);
                }
                return game.getClassInfo(desc);
            };
            ClassFile verifier = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(recording));
            verifier.verify(verifier.transformClass(type, (builder, element) -> {
                if (!(element instanceof MethodModel other) || other == method) {
                    builder.with(element);
                }
            }));
        }
        return found;
    }

    /** Client classes that initializing or constructing {@code type} references directly. */
    private static Set<String> usedByInitializers(ClassModel type) {
        Set<String> found = new TreeSet<>();
        for (MethodModel method : type.methods()) {
            String name = method.methodName().stringValue();
            if (!name.startsWith("<") || method.code().isEmpty()) {
                continue;
            }
            boolean isClinit = "<clinit>".equals(name);
            for (CodeElement element : method.code().get()) {
                String used = switch (element) {
                    case NewObjectInstruction i -> i.className().asInternalName();
                    case NewReferenceArrayInstruction i -> i.componentType().asInternalName();
                    case NewMultiArrayInstruction i -> i.arrayType().asInternalName();
                    case TypeCheckInstruction i -> i.type().asInternalName();
                    case FieldInstruction i -> i.owner().asInternalName();
                    case InvokeInstruction i -> i.owner().asInternalName();
                    case ConstantInstruction i when i.constantValue() instanceof ClassDesc cd -> internalName(cd);
                    default -> null;
                };
                if (used == null) {
                    continue;
                }
                String base = stripArray(used);
                // <init> may guard a client-only adapter helper (such as RenderpearlWorldBridge) behind
                // isDedicatedServer(), which verifyLiveLifecycle checks directly; <clinit> cannot.
                if (clientOnly(base) || (isClinit && clientOnlyAdapter(base))) {
                    found.add(name + " uses " + base);
                }
            }
        }
        return found;
    }

    private static String internalName(ClassDesc desc) {
        return stripArray(desc.descriptorString());
    }

    private static String stripArray(String nameOrDesc) {
        int i = 0;
        while (i < nameOrDesc.length() && nameOrDesc.charAt(i) == '[') {
            i++;
        }
        String rest = nameOrDesc.substring(i);
        if (rest.length() >= 2 && rest.charAt(0) == 'L' && rest.charAt(rest.length() - 1) == ';') {
            return rest.substring(1, rest.length() - 1);
        }
        return rest;
    }

    private static void verifyServerHookTargets() {
        Set<String> serverTargets = Mc264Hooks.targetClasses(true);
        for (String target : serverTargets) {
            if (clientOnly(target)) {
                throw new AssertionError("Mc264Hooks targets client-only class on dedicated server: " + target);
            }
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_SERVER_PLAYER_GAME_MODE)
            || !serverTargets.contains(Mc264Hooks.CLS_BLOCK_ITEM)
            || !serverTargets.contains(Mc264Hooks.CLS_SERVER_PLAYER)
            || !serverTargets.contains(Mc264Hooks.CLS_CONNECTION)
            || !serverTargets.contains(Mc264Hooks.CLS_SERVER_CONFIG_NET)
            || serverTargets.contains(Mc264Hooks.CLS_CLIENT_CONFIG_NET)) {
            throw new AssertionError("Mc264Hooks must target ServerPlayerGameMode, ServerPlayer, Connection, and ServerConfigurationPacketListenerImpl (and skip ClientConfigurationPacketListenerImpl) on dedicated server");
        }
        for (String containerCls : List.of(
            Mc264Hooks.CLS_BLOCK_ENTITY,
            Mc264Hooks.CLS_BASE_CONTAINER_BLOCK_ENTITY,
            Mc264Hooks.CLS_ABSTRACT_FURNACE_BLOCK_ENTITY,
            Mc264Hooks.CLS_BREWING_STAND_BLOCK_ENTITY,
            Mc264Hooks.CLS_HOPPER_BLOCK_ENTITY,
            Mc264Hooks.CLS_DISPENSER_BLOCK_ENTITY,
            Mc264Hooks.CLS_CHISELED_BOOKSHELF_BLOCK_ENTITY,
            Mc264Hooks.CLS_LIST_BACKED_CONTAINER,
            Mc264Hooks.CLS_DECORATED_POT_BLOCK_ENTITY,
            Mc264Hooks.CLS_JUKEBOX_BLOCK_ENTITY,
            Mc264Hooks.CLS_SPAWNER_BLOCK_ENTITY,
            Mc264Hooks.CLS_BASE_SPAWNER,
            Mc264Hooks.CLS_TRIAL_SPAWNER
        )) {
            if (!serverTargets.contains(containerCls)) {
                throw new AssertionError("Mc264Hooks must target container class on dedicated server: " + containerCls);
            }
        }
        for (String swapCls : List.of(
            Mc264Hooks.CLS_MAPPED_REGISTRY,
            Mc264Hooks.CLS_ID_MAPPER,
            Mc264Hooks.CLS_DATA_COMPONENT_INITIALIZERS,
            Mc264Hooks.CLS_STAT_TYPE,
            Mc264Hooks.CLS_CREATIVE_MODE_TABS
        )) {
            if (!serverTargets.contains(swapCls)) {
                throw new AssertionError("Mc264Hooks must target registry-swap class on dedicated server: " + swapCls);
            }
        }
        if (serverTargets.contains(Mc264Hooks.CLS_CREATIVE_SCREEN)) {
            throw new AssertionError("Mc264Hooks must not target CreativeModeInventoryScreen on dedicated server");
        }
        if (serverTargets.contains(Mc264Hooks.CLS_SUGGESTION_BOX)) {
            throw new AssertionError("Mc264Hooks must not target SuggestionBox on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_TRAP_DOOR_BLOCK)) {
            throw new AssertionError("Mc264Hooks must target TrapDoorBlock on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_TADPOLE)) {
            throw new AssertionError("Mc264Hooks must target Tadpole on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_CAMPFIRE_BLOCK_ENTITY)) {
            throw new AssertionError("Mc264Hooks must target CampfireBlockEntity on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_TRIAL_SPAWNER_STATE_DATA)) {
            throw new AssertionError("Mc264Hooks must target TrialSpawnerStateData on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_ABSTRACT_VILLAGER)) {
            throw new AssertionError("Mc264Hooks must target AbstractVillager on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_VILLAGER)) {
            throw new AssertionError("Mc264Hooks must target Villager on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_MOB_EFFECT_INSTANCE)) {
            throw new AssertionError("Mc264Hooks must target MobEffectInstance on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_ARMADILLO)) {
            throw new AssertionError("Mc264Hooks must target Armadillo on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_ZOMBIE_VILLAGER)) {
            throw new AssertionError("Mc264Hooks must target ZombieVillager on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_ITEM_DISPLAY)) {
            throw new AssertionError("Mc264Hooks must target Display$ItemDisplay on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_BLOCK_DISPLAY)) {
            throw new AssertionError("Mc264Hooks must target Display$BlockDisplay on dedicated server");
        }
        if (!serverTargets.contains(Mc264Hooks.CLS_SERVER_MAIN)
            || serverTargets.contains(Mc264Hooks.CLS_CLIENT_MAIN)) {
            throw new AssertionError("Mc264Hooks must target server.Main and skip client.main.Main on dedicated server");
        }
        if (!Mc264RenderAccelHooks.targetClasses(true).isEmpty()) {
            throw new AssertionError("Mc264RenderAccelHooks must not target any class on a dedicated server");
        }
        if (!Mc264TerrainHooks.targetClasses(true).isEmpty()) {
            throw new AssertionError("Mc264TerrainHooks must not target any class on a dedicated server");
        }
        if (!Mc264SceneHooks.targetClasses(true).isEmpty()) {
            throw new AssertionError("Mc264SceneHooks must not target any class on a dedicated server");
        }
    }

    /**
     * Loads, constructs, installs, and uninstalls {@code Mc264Adapter} inside an isolated class loader that refuses
     * every client-only game and adapter class, exercising the real JVM verifier and initializers.
     */
    private static void verifyLiveLifecycle(List<URL> urls) throws Exception {
        Path tmpDir = Files.createTempDirectory("marrow-ded-test");
        try (URLClassLoader serverLoader = new URLClassLoader(
            urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader()
        ) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (blockedOnServer(name.replace('.', '/'))) {
                    throw new ClassNotFoundException("blocked client-only class on dedicated server: " + name);
                }
                return super.loadClass(name, resolve);
            }
        }) {
            Class<?> nbCls = Class.forName("com.marrow.hostcore.NativeBackend", true, serverLoader);
            Method createNb = nbCls.getDeclaredMethod("create");
            createNb.setAccessible(true);
            Object backend = createNb.invoke(null);

            Class<?> rtCls = Class.forName("com.marrow.hostcore.HostCoreRuntime", true, serverLoader);
            Constructor<?> rtCtor = rtCls.getDeclaredConstructor(
                nbCls, Path.class, int.class, boolean.class, boolean.class, boolean.class);
            rtCtor.setAccessible(true);
            Object rt = rtCtor.newInstance(backend, tmpDir, HostAbi.MC_26_4_1, false, false, true);
            try {
                Class<?> cscCls = Class.forName("com.marrow.hostcore.ChunkSnapshotCodec", true, serverLoader);
                if (cscCls.getField("MAGIC").getInt(null) != ChunkSnapshotCodec.MAGIC) {
                    throw new AssertionError("ChunkSnapshotCodec.MAGIC mismatch on dedicated server");
                }
                if (!Mc264Hooks.hooksFor(Mc264Hooks.CLS_CLIENT_CHUNK_CACHE, true).isEmpty()) {
                    throw new AssertionError("Dedicated server must not hook ClientChunkCache");
                }
                Class<?> wiCls = Class.forName("com.marrow.mc264.Mc264WorldIdentity", true, serverLoader);
                Object wi = wiCls.getConstructor().newInstance();
                if (wiCls.getMethod("tracker").invoke(wi) == null) {
                    throw new AssertionError("Mc264WorldIdentity.tracker must be non-null on dedicated server");
                }
                Class<?> swapCls = Class.forName("com.marrow.mc264.Mc264RegistrySwap", true, serverLoader);
                if (swapCls.getMethod("vanillaSnapshot").invoke(null) != null) {
                    throw new AssertionError("Mc264RegistrySwap.vanillaSnapshot must start null on dedicated server");
                }
                Class<?> adCls = Class.forName("com.marrow.mc264.Mc264Adapter", true, serverLoader);
                Object adapter = adCls.getConstructor(rtCls).newInstance(rt);
                Class<?> iface = Class.forName("com.marrow.hostcore.HostAdapter", true, serverLoader);
                if (!iface.isInstance(adapter)) {
                    throw new AssertionError("Mc264Adapter must implement HostAdapter");
                }
                Method getSer = rtCls.getMethod("componentSerializer");
                Method hasBridge = rtCls.getMethod("hasModernComponentPatchBridge");
                iface.getMethod("install").invoke(adapter);
                if (getSer.invoke(rt) == null || !Boolean.TRUE.equals(hasBridge.invoke(rt))) {
                    throw new AssertionError("Mc264Adapter.install must register componentSerializer on dedicated server");
                }
                // Use MethodHandles.findStatic (like invokestatic) so we resolve only this entrypoint
                // instead of Class.getMethod, which eagerly resolves every client-only method signature.
                Class<?> containerCls = Class.forName("net.minecraft.world.Container", true, serverLoader);
                java.lang.invoke.MethodHandle onContainerChanged = java.lang.invoke.MethodHandles.publicLookup()
                    .findStatic(adCls, "onContainerBlockEntityChanged",
                        java.lang.invoke.MethodType.methodType(void.class, containerCls));
                Class<?> bulkCls = Class.forName("com.marrow.mc264.Mc264BulkNet", true, serverLoader);
                Class<?> connCls = Class.forName("net.minecraft.network.Connection", false, serverLoader);
                Class<?> ctxCls = Class.forName("io.netty.channel.ChannelHandlerContext", false, serverLoader);
                Class<?> spCls = Class.forName("net.minecraft.server.level.ServerPlayer", false, serverLoader);
                java.lang.invoke.MethodHandle onChAct = java.lang.invoke.MethodHandles.publicLookup()
                    .findStatic(bulkCls, "onChannelActive",
                        java.lang.invoke.MethodType.methodType(void.class, connCls, ctxCls));
                java.lang.invoke.MethodHandle onChInact = java.lang.invoke.MethodHandles.publicLookup()
                    .findStatic(bulkCls, "onChannelInactive",
                        java.lang.invoke.MethodType.methodType(void.class, connCls, ctxCls));
                java.lang.invoke.MethodHandle onPlace = java.lang.invoke.MethodHandles.publicLookup()
                    .findStatic(bulkCls, "onPlaceNewPlayer",
                        java.lang.invoke.MethodType.methodType(void.class, connCls, spCls));
                java.lang.invoke.MethodHandle getBulk = java.lang.invoke.MethodHandles.publicLookup()
                    .findVirtual(adCls, "bulkNet", java.lang.invoke.MethodType.methodType(bulkCls));
                Class<?> lossyCls = Class.forName("com.marrow.mc264.Mc264LossyNet", true, serverLoader);
                java.lang.invoke.MethodHandle getLossy = java.lang.invoke.MethodHandles.publicLookup()
                    .findVirtual(adCls, "lossyNet", java.lang.invoke.MethodType.methodType(lossyCls));
                Class<?> wqCodecCls = Class.forName("com.marrow.hostcore.WorldQueryCodec", true, serverLoader);
                if (wqCodecCls.getField("MWQ1_MAGIC").getInt(null) != WorldQueryCodec.MWQ1_MAGIC) {
                    throw new AssertionError("WorldQueryCodec.MWQ1_MAGIC mismatch on dedicated server");
                }
                Class<?> wqCls = Class.forName("com.marrow.mc264.Mc264WorldQuery", true, serverLoader);
                Class<?> slCls = Class.forName("net.minecraft.server.level.ServerLevel", false, serverLoader);
                Class<?> lsaCls = Class.forName("net.minecraft.world.level.storage.LevelStorageSource$LevelStorageAccess", false, serverLoader);
                java.lang.invoke.MethodHandle onCmInit = java.lang.invoke.MethodHandles.publicLookup()
                    .findStatic(wqCls, "onChunkMapInit",
                        java.lang.invoke.MethodType.methodType(void.class, slCls, lsaCls));
                java.lang.invoke.MethodHandle getWq = java.lang.invoke.MethodHandles.publicLookup()
                    .findVirtual(adCls, "worldQuery", java.lang.invoke.MethodType.methodType(wqCls));
                try {
                    onCmInit.invokeWithArguments(new Object[] { null, null });
                    Object ln = getLossy.invoke(adapter);
                    if (ln == null || lossyCls.getMethod("serverTransport").invoke(ln) == null
                        || lossyCls.getMethod("clientTransport").invoke(ln) != null) {
                        throw new AssertionError("Mc264LossyNet on dedicated server must have serverTransport only");
                    }
                    Object wq = getWq.invoke(adapter);
                    if (wq == null) {
                        throw new AssertionError("Mc264Adapter.worldQuery must be non-null on dedicated server");
                    }
                    try (java.io.InputStream wqIn = serverLoader.getResourceAsStream("com/marrow/mc264/Mc264WorldQuery.class")) {
                        if (wqIn == null) {
                            throw new AssertionError("Missing Mc264WorldQuery.class");
                        }
                        byte[] wqBytes = wqIn.readAllBytes();
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(wqBytes).methods()) {
                            if (mm.code().isEmpty()) continue;
                            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                    String sig = inv.owner().asInternalName() + "." + inv.name().stringValue();
                                    if ("net/minecraft/world/level/chunk/storage/SerializableChunkData.read".equals(sig)
                                        || "net/minecraft/world/level/chunk/storage/SimpleRegionStorage.write".equals(sig)
                                        || "net/minecraft/server/level/ChunkMap.write".equals(sig)) {
                                        throw new AssertionError("Mc264WorldQuery must never call " + sig);
                                    }
                                }
                            }
                        }
                    }
                    Class.forName("com.marrow.mc264.Mc264ItemComponents", true, serverLoader);
                    try (java.io.InputStream icIn = serverLoader.getResourceAsStream("com/marrow/mc264/Mc264ItemComponents.class")) {
                        if (icIn == null) {
                            throw new AssertionError("Missing Mc264ItemComponents.class");
                        }
                        byte[] icBytes = icIn.readAllBytes();
                        for (java.lang.classfile.MethodModel mm : java.lang.classfile.ClassFile.of().parse(icBytes).methods()) {
                            if (mm.code().isEmpty()) continue;
                            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                    String sig = inv.owner().asInternalName() + "." + inv.name().stringValue();
                                    if ("net/minecraft/world/item/component/SeededContainerLoot.seed".equals(sig)) {
                                        throw new AssertionError("Mc264ItemComponents must never call " + sig);
                                    }
                                }
                            }
                        }
                    }
                    onChAct.invokeWithArguments(new Object[] { null, null });
                    onChInact.invokeWithArguments(new Object[] { null, null });
                    onPlace.invokeWithArguments(new Object[] { null, null });
                    Object bn = getBulk.invoke(adapter);
                    if (bn == null || bulkCls.getMethod("serverScheduler").invoke(bn) == null
                        || bulkCls.getMethod("clientScheduler").invoke(bn) != null) {
                        throw new AssertionError("Mc264BulkNet on dedicated server must have serverScheduler only");
                    }
                    onContainerChanged.invokeWithArguments(new Object[] { null });
                    // Queue a MOD_LOG record and verify Mc264Adapter.uninstall drains it before shutdown.
                    Class<?> sevCls = Class.forName("com.marrow.hostcore.HostDiagRing$Severity", true, serverLoader);
                    Object infoSev = sevCls.getField("INFO").get(null);
                    byte[] modLogRec = (byte[]) rtCls.getMethod(
                        "encodeNativeDiagRecord", sevCls, int.class, String.class, String.class
                    ).invoke(null, infoSev, -1, "MOD_LOG", "dedmod\tuninstall-drain");
                    Object ringsObj = rtCls.getMethod("rings").invoke(rt);
                    Object diagRingObj = ringsObj.getClass().getField("diag").get(ringsObj);
                    if (!Boolean.TRUE.equals(diagRingObj.getClass().getMethod("tryPush", byte[].class)
                        .invoke(diagRingObj, (Object) modLogRec))) {
                        throw new AssertionError("Failed pushing MOD_LOG into dedicated-server diag ring");
                    }
                    java.io.PrintStream prevOut = System.out;
                    java.io.ByteArrayOutputStream capOut = new java.io.ByteArrayOutputStream();
                    System.setOut(new java.io.PrintStream(capOut, true, java.nio.charset.StandardCharsets.UTF_8));
                    try {
                        iface.getMethod("uninstall").invoke(adapter);
                    } finally {
                        System.setOut(prevOut);
                    }
                    String drained = capOut.toString(java.nio.charset.StandardCharsets.UTF_8);
                    if (!drained.contains("[Marrow/dedmod INFO] uninstall-drain")) {
                        throw new AssertionError("Mc264Adapter.uninstall must drain pending MOD_LOG, got: " + drained);
                    }
                    onContainerChanged.invokeWithArguments(new Object[] { null });
                } catch (Throwable t) {
                    throw new AssertionError("onContainerBlockEntityChanged failed on dedicated server", t);
                }
                if (getSer.invoke(rt) != null || Boolean.TRUE.equals(hasBridge.invoke(rt))) {
                    throw new AssertionError("Mc264Adapter.uninstall must clear componentSerializer");
                }
            } finally {
                rtCls.getMethod("shutdown").invoke(rt);
            }
        } finally {
            try (Stream<Path> files = Files.walk(tmpDir)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(file);
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        verifyServerHookTargets();
        Path agentClasses = Path.of("host", "build", "core-classes-agent");
        Path bridgeClasses = Path.of("host", "build", "core-classes-bridge");
        Path dir = agentClasses.resolve("com").resolve("marrow").resolve("mc264");
        String gameJars = System.getenv("MARROW_MC264_CP");
        if (!Files.isDirectory(dir) || gameJars == null || gameJars.isBlank()) {
            System.out.println("[DedicatedServerTest] SKIPPED: com.marrow.mc264 was not compiled");
            return;
        }
        List<URL> urls = new ArrayList<>();
        if (Files.isDirectory(bridgeClasses)) {
            urls.add(bridgeClasses.toUri().toURL());
        }
        urls.add(agentClasses.toUri().toURL());
        for (String jar : gameJars.split(Pattern.quote(File.pathSeparator))) {
            String trimmed = jar.trim();
            if (!trimmed.isEmpty()) {
                Path p = Path.of(trimmed);
                if (Files.exists(p)) {
                    urls.add(p.toUri().toURL());
                }
            }
        }
        int checked = 0;
        List<String> failures = new ArrayList<>();
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
             DirectoryStream<Path> classes = Files.newDirectoryStream(dir, "*.class")) {
            ClassHierarchyResolver game = ClassHierarchyResolver.ofResourceParsing(loader).cached();
            for (Path file : classes) {
                ClassModel type = ClassFile.of().parse(Files.readAllBytes(file));
                // A dedicated server never loads client-only adapter helpers or subclasses of client types.
                if (clientOnlyAdapter(type.thisClass().asInternalName()) || hasClientSupertype(type)) {
                    continue;
                }
                checked++;
                for (String need : loadedByVerifier(type, game)) {
                    failures.add(file.getFileName() + ": " + need);
                }
                for (String use : usedByInitializers(type)) {
                    failures.add(file.getFileName() + ": " + use);
                }
            }
        }
        if (checked == 0 || !failures.isEmpty()) {
            throw new AssertionError("a dedicated server cannot load the adapter:\n  " + String.join("\n  ", failures));
        }
        verifyLiveLifecycle(urls);
        System.out.println("[DedicatedServerTest] PASS (" + checked + " classes + live lifecycle)");
    }
}
