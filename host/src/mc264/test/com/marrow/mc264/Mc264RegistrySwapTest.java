package com.marrow.mc264;

import com.marrow.bridge.MarrowCreativeReset;
import com.marrow.bridge.MarrowIdMapperReset;
import com.marrow.bridge.MarrowListReset;
import com.marrow.bridge.MarrowRegistryReset;
import com.marrow.bridge.MarrowStatTypeReset;
import com.marrow.hostcore.ClassFileHooker;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Msh2ShapeReader;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassHierarchyResolver;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import net.minecraft.SharedConstants;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.multiplayer.SessionSearchTrees;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleResources;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistrySynchronization;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.stats.Stats;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.sounds.BlockSoundSets;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Direct-typed Minecraft {@code 26.4.1} integration tests for {@link Mc264RegistrySwap} and
 * {@link Mc264ClientRegistrySwap} running under the real {@code -javaagent:marrow-agent-core.jar}
 * {@code premain} transformer (without launching the Minecraft game client).
 *
 * <p>Skips cleanly when {@code MARROW_MC264_CP} is a compile-only classpath without Minecraft's
 * runtime dependencies (matching {@link Mc264StackSerializerTest}). Pass the full runtime library
 * classpath via {@code MARROW_MC264_RUNTIME_CP} to execute {@link Bootstrap}.
 */
public final class Mc264RegistrySwapTest {
    private static final String CHILD_FLAG = "--agent-child";
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private Mc264RegistrySwapTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264RegistrySwapTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static Path findAgentJar() {
        Path direct = Path.of("host", "build", "marrow-agent-core.jar");
        if (Files.isRegularFile(direct)) {
            return direct.toAbsolutePath();
        }
        String cp = System.getProperty("java.class.path", "");
        for (String entry : cp.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (entry.endsWith("marrow-agent-core.jar")) {
                Path p = Path.of(entry);
                if (Files.isRegularFile(p)) {
                    return p.toAbsolutePath();
                }
            }
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        boolean isChild = args.length > 0 && CHILD_FLAG.equals(args[0]);
        if (!hasBootstrapRuntimeDeps()) {
            System.out.println(
                "[Mc264RegistrySwapTest] SKIPPED: compile-only MARROW_MC264_CP "
                    + "(set MARROW_MC264_RUNTIME_CP for Bootstrap)"
            );
            return;
        }
        if (isChild) {
            int passed = Runner.runAll();
            System.out.println("[Mc264RegistrySwapTest] PASS (" + passed + " checks)");
            return;
        }
        Path agentJar = findAgentJar();
        if (agentJar == null) {
            throw new IllegalStateException("marrow-agent-core.jar not found for -javaagent test run");
        }
        boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path javaBinDir = Path.of(System.getProperty("java.home"), "bin");
        Path javaBin = javaBinDir.resolve(isWin ? "java.exe" : "java");
        if (isWin) {
            Path javaw = javaBinDir.resolve("javaw.exe");
            if (Files.isRegularFile(javaw)) {
                javaBin = javaw;
            }
        }
        Path tmpGameDir = Files.createTempDirectory("marrow-reg-swap-test-");
        Path childLog = tmpGameDir.resolve("child.log");
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(javaBin.toString());
            cmd.add("--enable-native-access=ALL-UNNAMED");
            cmd.add("-ea");
            cmd.add("-Dmarrow.mc=26.4.1");
            cmd.add("-Dmarrow.headless=true");
            cmd.add("-Dmarrow.agent=false");
            cmd.add("-Dmarrow.server=false");
            cmd.add("-Dmarrow.metal=false");
            cmd.add("-Dmarrow.gamedir=" + tmpGameDir.toAbsolutePath());
            cmd.add("-javaagent:" + agentJar);
            String rawCp = System.getProperty("java.class.path", "");
            List<String> absCp = new ArrayList<>();
            for (String entry : rawCp.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
                if (!entry.isEmpty()) {
                    absCp.add(Path.of(entry).toAbsolutePath().toString());
                }
            }
            cmd.add("-cp");
            cmd.add(String.join(File.pathSeparator, absCp));
            cmd.add(Mc264RegistrySwapTest.class.getName());
            cmd.add(CHILD_FLAG);

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(tmpGameDir.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(childLog.toFile());
            pb.environment().put("ALSOFT_DRIVERS", "null");
            Process proc = pb.start();
            boolean finished = proc.waitFor(180, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                proc.waitFor(10, TimeUnit.SECONDS);
                String partial = Files.isRegularFile(childLog)
                    ? Files.readString(childLog, StandardCharsets.UTF_8) : "";
                throw new AssertionError("Mc264RegistrySwapTest child JVM timed out. Output:\n" + partial);
            }
            String output = Files.isRegularFile(childLog)
                ? Files.readString(childLog, StandardCharsets.UTF_8) : "";
            int exit = proc.exitValue();
            if (exit != 0) {
                throw new AssertionError(
                    "Mc264RegistrySwapTest child JVM exited with " + exit + ". Output:\n" + output);
            }
            for (String line : output.split("\\R")) {
                int idx = line.indexOf("[Mc264RegistrySwapTest]");
                if (idx >= 0) {
                    System.out.println(line.substring(idx));
                }
            }
            if (!output.contains("[Mc264RegistrySwapTest] PASS (")) {
                throw new AssertionError("Missing PASS marker in child JVM output:\n" + output);
            }
        } finally {
            deleteTree(tmpGameDir);
        }
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // Best-effort temp cleanup.
        }
    }

    /** Isolated holder so {@code main} can skip before verifying or initializing Minecraft classes. */
    private static final class Runner {
        private static int checks;

        private Runner() {}

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        private static void checkEq(Object expected, Object actual, String msg) {
            checks++;
            if (!Objects.equals(expected, actual)) {
                throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
            }
        }

        static int runAll() throws Exception {
            testFullClasspathVerify();
            testCanonicalContentHash();

            Mc264Adapter adapter = Mc264Adapter.active();
            check(adapter != null, "HostCoreAgent installed active Mc264Adapter");
            HostCoreRuntime runtime = adapter.runtime();

            // 1. Bootstrap shared registries, then client registries (BuiltinRegistryBuilder.bootStrap runs twice).
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            check(Mc264RegistrySwap.isInstrumented(), "shared registries carry premain reset interfaces");
            check(Stats.BLOCK_MINED instanceof MarrowStatTypeReset, "StatType implements MarrowStatTypeReset");
            check(MarrowCreativeReset.hasTabsResetter(), "CreativeModeTabs registered static resetter");

            Mc264RegistrySwap.VanillaSnapshot snap = Mc264RegistrySwap.vanillaSnapshot();
            check(snap != null, "vanilla snapshot captured before first freeze");
            check(snap.block().intrusive(), "BLOCK snapshot is intrusive");
            check(snap.item().intrusive(), "ITEM snapshot is intrusive");
            check(snap.entityType().intrusive(), "ENTITY_TYPE snapshot is intrusive");
            check(!snap.mobEffect().intrusive(), "MOB_EFFECT snapshot is non-intrusive");
            check(!snap.soundEvent().intrusive(), "SOUND_EVENT snapshot is non-intrusive");
            check(!snap.particleType().intrusive(), "PARTICLE_TYPE snapshot is non-intrusive");
            check(!snap.creativeModeTab().intrusive(), "CREATIVE_MODE_TAB snapshot is non-intrusive");
            check(Mc264RegistrySwap.captureVanillaSnapshotOnce() == snap,
                "captureVanillaSnapshotOnce is idempotent");

            // Built-in marrow:grid density function type is registered before freeze with stable lifecycle.
            ResourceKey<MapCodec<? extends DensityFunction>> gridTypeKey =
                ResourceKey.create(Registries.DENSITY_FUNCTION_TYPE, MarrowGridDensityFunction.TYPE_ID);
            check(BuiltInRegistries.DENSITY_FUNCTION_TYPE.getValue(MarrowGridDensityFunction.TYPE_ID)
                    == MarrowGridDensityFunction.MAP_CODEC,
                "marrow:grid registered in DENSITY_FUNCTION_TYPE before freeze");
            Optional<RegistrationInfo> gridRegInfo = BuiltInRegistries.DENSITY_FUNCTION_TYPE.registrationInfo(gridTypeKey);
            check(gridRegInfo.isPresent() && gridRegInfo.get().lifecycle().equals(Lifecycle.stable()),
                "marrow:grid registered with Lifecycle.stable() (no experimental warning)");
            check(!RegistrySynchronization.isNetworkable(Registries.DENSITY_FUNCTION_TYPE),
                "DENSITY_FUNCTION_TYPE is not synced to clients");
            int vGridTypeId = BuiltInRegistries.DENSITY_FUNCTION_TYPE.getId(MarrowGridDensityFunction.MAP_CODEC);
            int vDfTypeCount = BuiltInRegistries.DENSITY_FUNCTION_TYPE.size();
            check(vGridTypeId >= 0, "marrow:grid has valid numeric registry ID");

            // Second BuiltinRegistryBuilder.bootStrap() call (client registries).
            BuiltInClientRegistries.bootStrap();
            check(BuiltInRegistries.DENSITY_FUNCTION_TYPE.getValue(MarrowGridDensityFunction.TYPE_ID)
                    == MarrowGridDensityFunction.MAP_CODEC
                    && BuiltInRegistries.DENSITY_FUNCTION_TYPE.getId(MarrowGridDensityFunction.MAP_CODEC) == vGridTypeId
                    && BuiltInRegistries.DENSITY_FUNCTION_TYPE.size() == vDfTypeCount,
                "client bootStrap preserves marrow:grid in DENSITY_FUNCTION_TYPE");
            check(Mc264RegistrySwap.vanillaSnapshot() == snap,
                "client bootStrap does not overwrite shared vanilla snapshot");
            Mc264RegistrySwap.RegistrySnapshot erSnap = Mc264ClientRegistrySwap.vanillaEntityRendererSnapshot();
            check(erSnap != null, "ENTITY_RENDERER vanilla snapshot captured");
            check(!erSnap.intrusive(), "ENTITY_RENDERER snapshot is non-intrusive");
            Mc264RegistrySwap.RegistrySnapshot ppSnap = Mc264ClientRegistrySwap.vanillaParticleProviderSnapshot();
            check(ppSnap != null, "PARTICLE_PROVIDER vanilla snapshot captured");
            check(!ppSnap.intrusive(), "PARTICLE_PROVIDER snapshot is non-intrusive");

            // Initialize CreativeModeInventoryScreen to verify its <clinit> registers the screen resetter.
            Class.forName(
                "net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen",
                true,
                Runner.class.getClassLoader()
            );
            check(MarrowCreativeReset.hasScreenResetter(),
                "CreativeModeInventoryScreen registered static resetter");
            check(MarrowCreativeReset.resetScreenState(), "resetScreenState executes cleanly");

            int vBlocks = BuiltInRegistries.BLOCK.size();
            int vItems = BuiltInRegistries.ITEM.size();
            int vEntities = BuiltInRegistries.ENTITY_TYPE.size();
            int vSounds = BuiltInRegistries.SOUND_EVENT.size();
            int vTabs = BuiltInRegistries.CREATIVE_MODE_TAB.size();
            int vRenderers = BuiltInClientRegistries.ENTITY_RENDERER.size();
            int vStates = Block.BLOCK_STATE_REGISTRY.size();
            int vDci = ((MarrowListReset) (Object) BuiltInRegistries.DATA_COMPONENT_INITIALIZERS).marrow$size();
            int vByBlock = Item.BY_BLOCK.size();
            int vEffects = BuiltInRegistries.MOB_EFFECT.size();
            int vParticles = BuiltInRegistries.PARTICLE_TYPE.size();
            int vPartProviders = BuiltInClientRegistries.PARTICLE_PROVIDER.size();
            checkEq(vEffects, snap.mobEffect().count(), "vanilla MOB_EFFECT count");
            checkEq(vParticles, snap.particleType().count(), "vanilla PARTICLE_TYPE count");
            checkEq(vPartProviders, ppSnap.count(), "vanilla PARTICLE_PROVIDER count");

            checkEq(vBlocks, snap.block().count(), "vanilla BLOCK count");
            checkEq(vItems, snap.item().count(), "vanilla ITEM count");
            checkEq(vEntities, snap.entityType().count(), "vanilla ENTITY_TYPE count");
            checkEq(vSounds, snap.soundEvent().count(), "vanilla SOUND_EVENT count");
            checkEq(vTabs, snap.creativeModeTab().count(), "vanilla CREATIVE_MODE_TAB count");
            checkEq(vRenderers, erSnap.count(), "vanilla ENTITY_RENDERER count");
            checkEq(vStates, snap.blockStateCount(), "vanilla BLOCK_STATE_REGISTRY count");
            checkEq(vDci, snap.dataComponentInitializerCount(), "vanilla DATA_COMPONENT_INITIALIZERS count");
            checkEq(vByBlock, snap.byBlockKeys().size(), "vanilla Item.BY_BLOCK count");
            checkEq(0L, Mc264RegistrySwap.computeRegistryIdDigest(), "vanilla registry_id_digest is 0");
            check(!Mc264RegistrySwap.isAppendModeDirty(), "appendModeDirty starts false");

            // Check palette-bit boundary helper directly.
            check(!Mc264RegistrySwap.crossesPaletteBitBoundary(32767, 32768), "32767 -> 32768 stays 15 bits");
            check(Mc264RegistrySwap.crossesPaletteBitBoundary(32768, 32769), "32768 -> 32769 crosses to 16 bits");

            // Build Pack A and Pack B with IDENTICAL table sizes to catch any .size()-only cache bug.
            byte[] packA = new McntBuilder()
                .block("packa:smelter", McntDefs.STATE_FACING | McntDefs.STATE_LIT) // 4 * 2 = 8 states
                .block("packa:crate", 0)                                            // 1 state
                .blockItem("packa:smelter", 0, 0)
                .plainItem("packa:ingot", 64, 0)
                .toolItem("packa:pickaxe", 250, 2, 8.0f, 0)                         // delayedComponent(TOOL)
                .entity("packa:drone")
                .sound("packa:hum", 0.0f, 0)
                .tab("packa:main", "Pack A", 2, 0)
                .build();

            byte[] packB = new McntBuilder()
                .block("packb:kiln", McntDefs.STATE_FACING | McntDefs.STATE_LIT)    // same 8 states
                .block("packb:barrel", 0)                                           // same 1 state
                .blockItem("packb:kiln", 0, 0)
                .plainItem("packb:gear", 64, 0)
                .toolItem("packb:pickaxe", 400, 3, 10.0f, 0)                        // delayedComponent(TOOL)
                .entity("packb:bot")
                .sound("packb:beep", 16.0f, McntDefs.SOUND_FLAG_FIXED_RANGE)
                .tab("packb:main", "Pack B", 2, 0)
                .build();

            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadableLookup = VanillaRegistries.createReloadableLookup(worldLookup);
            // Omit optional PAINTING_VARIANT and INSTRUMENT whose synthetic VanillaRegistries holders lack bound tags.
            HolderLookup.Provider tabLookup = HolderLookup.Provider.create(
                reloadableLookup.listRegistries().filter(
                    r -> !r.key().equals(Registries.PAINTING_VARIANT) && !r.key().equals(Registries.INSTRUMENT)));

            // 2. vanilla -> Pack A
            long epoch0 = runtime.packEpoch();
            runtime.loadContentDefs(packA);
            Mc264RegistrySwap.FullRebuildResult resA = Mc264ClientRegistrySwap.fullRebuild(adapter);
            checkEq(8, resA.registeredCount(), "Pack A registered 8 entries");
            check(resA.registryIdDigest() != 0L, "Pack A digest non-zero");
            check(resA.packEpoch() > epoch0, "Pack A bumped packEpoch");
            check(!Mc264RegistrySwap.isAppendModeDirty(), "fullRebuild keeps appendModeDirty false");
            long digestA = resA.registryIdDigest();

            checkEq(vBlocks + 2, BuiltInRegistries.BLOCK.size(), "Pack A BLOCK size");
            checkEq(vStates + 9, Block.BLOCK_STATE_REGISTRY.size(), "Pack A BLOCK_STATE_REGISTRY size");
            checkEq(vItems + 3, BuiltInRegistries.ITEM.size(), "Pack A ITEM size");
            checkEq(vDci + 3, ((MarrowListReset) (Object) BuiltInRegistries.DATA_COMPONENT_INITIALIZERS).marrow$size(),
                "Pack A DCI size");
            checkEq(vByBlock + 1, Item.BY_BLOCK.size(), "Pack A BY_BLOCK size");
            checkEq(vEntities + 1, BuiltInRegistries.ENTITY_TYPE.size(), "Pack A ENTITY_TYPE size");
            checkEq(vSounds + 1, BuiltInRegistries.SOUND_EVENT.size(), "Pack A SOUND_EVENT size");
            checkEq(vTabs + 1, BuiltInRegistries.CREATIVE_MODE_TAB.size(), "Pack A CREATIVE_MODE_TAB size");
            checkEq(vRenderers + 1, BuiltInClientRegistries.ENTITY_RENDERER.size(), "Pack A ENTITY_RENDERER size");
            check(BuiltInClientRegistries.ENTITY_RENDERER.containsKey(Identifier.parse("packa:drone")),
                "Pack A drone renderer registered");
            check(((MarrowRegistryReset) (Object) BuiltInRegistries.BLOCK).marrow$isFrozen(),
                "BLOCK frozen after fullRebuild");
            check(((MarrowRegistryReset) (Object) BuiltInRegistries.SOUND_EVENT).marrow$isFrozen(),
                "SOUND_EVENT frozen after fullRebuild");
            check(((MarrowRegistryReset) (Object) BuiltInClientRegistries.ENTITY_RENDERER).marrow$isFrozen(),
                "ENTITY_RENDERER frozen after fullRebuild");

            Block smelterA = BuiltInRegistries.BLOCK.getValue(Identifier.parse("packa:smelter"));
            Item ingotA = BuiltInRegistries.ITEM.getValue(Identifier.parse("packa:ingot"));
            Item pickaxeA = BuiltInRegistries.ITEM.getValue(Identifier.parse("packa:pickaxe"));
            EntityType<?> droneA = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse("packa:drone"));
            SoundEvent humA = BuiltInRegistries.SOUND_EVENT.getValue(Identifier.parse("packa:hum"));
            BlockState smelterAState = smelterA.defaultBlockState();
            int smelterAId = BuiltInRegistries.BLOCK.getId(smelterA);
            int smelterAStateId = Block.BLOCK_STATE_REGISTRY.getId(smelterAState);
            int pickaxeAId = BuiltInRegistries.ITEM.getId(pickaxeA);
            int droneAId = BuiltInRegistries.ENTITY_TYPE.getId(droneA);
            int humAId = BuiltInRegistries.SOUND_EVENT.getId(humA);

            // Confirm fullRebuild did NOT prematurely bind Item.components().
            boolean unboundBeforeApply = false;
            try {
                pickaxeA.components();
            } catch (NullPointerException expected) {
                unboundBeforeApply = true;
            }
            check(unboundBeforeApply, "fullRebuild leaves new Item.components() unbound until component sync");

            // Simulate RegistryDataCollector.updateComponents / ReloadableServerResources.
            applyAllPendingComponents(reloadableLookup);
            check(pickaxeA.components().get(DataComponents.TOOL) != null,
                "Pack A delayedComponent(TOOL) bound on packa:pickaxe");

            // Warm adapter caches, StatType caches, and CreativeModeTabs.CACHED_PARAMETERS.
            check(adapter.resolveItemByHash(Xxh64.hash("packa:ingot")) == ingotA, "Pack A item cache hit");
            check(adapter.resolveSoundByHash(Xxh64.hash("packa:hum")) == humA, "Pack A sound cache hit");
            Stats.BLOCK_MINED.get(Blocks.STONE);
            Stats.BLOCK_MINED.get(smelterA);
            Stats.ITEM_USED.get(pickaxeA);
            Stats.ENTITY_KILLED.get(droneA);
            check(Stats.BLOCK_MINED.contains(smelterA), "StatType cached smelterA");
            check(CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup),
                "CreativeModeTabs builds Pack A tabs");
            check(!CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup),
                "CreativeModeTabs caches parameters on repeat call");

            // 3. Pack A -> Pack B (identical registry sizes!)
            runtime.loadContentDefs(packB);
            Mc264RegistrySwap.FullRebuildResult resB = Mc264ClientRegistrySwap.fullRebuild(adapter);
            checkEq(8, resB.registeredCount(), "Pack B registered 8 entries");
            check(resB.registryIdDigest() != 0L && resB.registryIdDigest() != digestA,
                "Pack B digest differs from Pack A");
            check(resB.packEpoch() > resA.packEpoch(), "Pack B bumped packEpoch");
            checkEq(3, resB.prunedStats(), "Pack A stats pruned (block + item + entity)");
            check(!Stats.BLOCK_MINED.contains(smelterA), "smelterA pruned from BLOCK_MINED");
            check(!Stats.ITEM_USED.contains(pickaxeA), "pickaxeA pruned from ITEM_USED");
            check(!Stats.ENTITY_KILLED.contains(droneA), "droneA pruned from ENTITY_KILLED");
            check(Stats.BLOCK_MINED.contains(Blocks.STONE), "vanilla STONE stat retained");

            check(!BuiltInRegistries.BLOCK.containsKey(Identifier.parse("packa:smelter")), "packa:smelter removed");
            check(!BuiltInRegistries.ITEM.containsKey(Identifier.parse("packa:pickaxe")), "packa:pickaxe removed");
            check(!BuiltInRegistries.ENTITY_TYPE.containsKey(Identifier.parse("packa:drone")), "packa:drone removed");
            check(!BuiltInRegistries.SOUND_EVENT.containsKey(Identifier.parse("packa:hum")), "packa:hum removed");
            check(!BuiltInRegistries.CREATIVE_MODE_TAB.containsKey(Identifier.parse("packa:main")),
                "packa:main tab removed");
            check(!BuiltInClientRegistries.ENTITY_RENDERER.containsKey(Identifier.parse("packa:drone")),
                "packa:drone renderer removed");
            check(BuiltInClientRegistries.ENTITY_RENDERER.containsKey(Identifier.parse("packb:bot")),
                "packb:bot renderer registered");
            check(!Item.BY_BLOCK.containsKey(smelterA), "smelterA removed from Item.BY_BLOCK");
            checkEq(-1, Block.BLOCK_STATE_REGISTRY.getId(smelterAState),
                "old smelterA BlockState removed from BLOCK_STATE_REGISTRY");
            check(BuiltInRegistries.BLOCK.getResourceKey(smelterA).isEmpty(),
                "old smelterA identity removed from BLOCK.byValue");
            checkEq(vDci + 3, ((MarrowListReset) (Object) BuiltInRegistries.DATA_COMPONENT_INITIALIZERS).marrow$size(),
                "Pack B DCI truncated and repopulated without accumulating Pack A");

            // Same-size cache invalidation proof (packEpoch-keyed, not .size()-keyed).
            Item gearB = BuiltInRegistries.ITEM.getValue(Identifier.parse("packb:gear"));
            SoundEvent beepB = BuiltInRegistries.SOUND_EVENT.getValue(Identifier.parse("packb:beep"));
            check(adapter.resolveItemByHash(Xxh64.hash("packa:ingot")) == null,
                "stale packa:ingot evicted despite identical ITEM.size()");
            check(adapter.resolveItemByHash(Xxh64.hash("packb:gear")) == gearB,
                "packb:gear resolved despite identical ITEM.size()");
            check(adapter.resolveSoundByHash(Xxh64.hash("packa:hum")) == null,
                "stale packa:hum evicted despite identical SOUND_EVENT.size()");
            check(adapter.resolveSoundByHash(Xxh64.hash("packb:beep")) == beepB,
                "packb:beep resolved despite identical SOUND_EVENT.size()");

            // DATA_COMPONENT_INITIALIZERS.build must NOT crash on removed Pack A items.
            applyAllPendingComponents(reloadableLookup);
            Item pickaxeB = BuiltInRegistries.ITEM.getValue(Identifier.parse("packb:pickaxe"));
            check(pickaxeB.components().get(DataComponents.TOOL) != null,
                "Pack B delayedComponent(TOOL) bound cleanly after removing Pack A");
            check(CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup),
                "CreativeModeTabs.CACHED_PARAMETERS was cleared on fullRebuild");

            // 4. Pack B -> vanilla (0 mod entries, exact original sizes & digest 0)
            runtime.clearContentDefs();
            Mc264RegistrySwap.FullRebuildResult resV = Mc264ClientRegistrySwap.fullRebuild(adapter);
            checkEq(0, resV.registeredCount(), "vanilla rebuild registered 0 entries");
            checkEq(0L, resV.registryIdDigest(), "vanilla rebuild digest is 0");
            assertExactVanillaSizes(vBlocks, vItems, vEntities, vSounds, vTabs, vRenderers, vStates, vDci, vByBlock,
                "after Pack B -> vanilla");
            applyAllPendingComponents(reloadableLookup);

            // 5. vanilla -> Pack A (exact identical registry_id_digest and numeric IDs!)
            runtime.loadContentDefs(packA);
            Mc264RegistrySwap.FullRebuildResult resA2 = Mc264ClientRegistrySwap.fullRebuild(adapter);
            checkEq(digestA, resA2.registryIdDigest(), "Pack A rebuild produces identical registry_id_digest");
            MarrowBlock smelterA2 = (MarrowBlock) BuiltInRegistries.BLOCK.getValue(Identifier.parse("packa:smelter"));
            MarrowBlock crateA2 = (MarrowBlock) BuiltInRegistries.BLOCK.getValue(Identifier.parse("packa:crate"));
            Item pickaxeA2 = BuiltInRegistries.ITEM.getValue(Identifier.parse("packa:pickaxe"));
            EntityType<?> droneA2 = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse("packa:drone"));
            SoundEvent humA2 = BuiltInRegistries.SOUND_EVENT.getValue(Identifier.parse("packa:hum"));
            check(smelterA2 != smelterA, "Pack A rebuild creates fresh Block instance");
            checkEq(smelterAId, BuiltInRegistries.BLOCK.getId(smelterA2), "smelter numeric ID matches");
            // Comparator analog output stays off until marked, then reads live through BlockStateBase.
            check(!crateA2.defaultBlockState().hasAnalogOutputSignal(), "MarrowBlock analog output off by default");
            check(!smelterA2.defaultBlockState().hasAnalogOutputSignal(), "sibling MarrowBlock analog output off");
            crateA2.markDynamicAnalogOutput();
            check(crateA2.defaultBlockState().hasAnalogOutputSignal(), "MarrowBlock analog output on after mark");
            check(!smelterA2.defaultBlockState().hasAnalogOutputSignal(), "sibling MarrowBlock stays off");
            checkEq(0, crateA2.getAnalogOutputSignal(
                crateA2.defaultBlockState(), null, BlockPos.ZERO, net.minecraft.core.Direction.NORTH),
                "getAnalogOutputSignal returns 0 on null level");
            check(crateA2.getContainer(crateA2.defaultBlockState(), null, BlockPos.ZERO) == null,
                "getContainer returns null on non-ServerLevel");
            checkEq(smelterAStateId, Block.BLOCK_STATE_REGISTRY.getId(smelterA2.defaultBlockState()),
                "smelter default BlockState ID matches");
            checkEq(pickaxeAId, BuiltInRegistries.ITEM.getId(pickaxeA2), "pickaxe numeric ID matches");
            checkEq(droneAId, BuiltInRegistries.ENTITY_TYPE.getId(droneA2), "drone numeric ID matches");
            checkEq(humAId, BuiltInRegistries.SOUND_EVENT.getId(humA2), "hum numeric ID matches");
            int droneRendererId = BuiltInClientRegistries.ENTITY_RENDERER.getId(
                BuiltInClientRegistries.ENTITY_RENDERER.getValue(Identifier.parse("packa:drone")));

            // Record every Pack A BlockState ID and wireDefId before appendContent.
            int smelterWireDef = smelterA2.wireDefId();
            int crateWireDef = crateA2.wireDefId();
            List<BlockState> smelterStates = smelterA2.getStateDefinition().getPossibleStates();
            int[] smelterStateIds = new int[smelterStates.size()];
            for (int i = 0; i < smelterStates.size(); i++) {
                smelterStateIds[i] = Block.BLOCK_STATE_REGISTRY.getId(smelterStates.get(i));
            }
            int crateStateId = Block.BLOCK_STATE_REGISTRY.getId(crateA2.defaultBlockState());

            // Bind live tags (both a vanilla tag and a custom datapack tag) and components.
            applyAllPendingComponents(reloadableLookup);
            TagKey<Block> customTag = TagKey.create(Registries.BLOCK, Identifier.parse("packa:machines"));
            Holder<Block> stoneHolder = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.STONE);
            Holder<Block> smelterHolder = BuiltInRegistries.BLOCK.wrapAsHolder(smelterA2);
            BuiltInRegistries.BLOCK.prepareTagReload(new TagLoader.LoadResult<>(
                Registries.BLOCK,
                Map.of(
                    BlockTags.MINEABLE_WITH_PICKAXE, List.of(stoneHolder, smelterHolder),
                    customTag, List.of(smelterHolder)
                )
            )).apply();
            check(smelterHolder.is(BlockTags.MINEABLE_WITH_PICKAXE), "live vanilla tag bound before append");
            check(smelterHolder.is(customTag), "live custom tag bound before append");

            // 6. appendContent happy path: skip existing packa:crate, add grapple:* with MSH2 shape + tool + entity + sound + tab.
            byte[] grappleMsh2 = buildSingleBoxMsh2(1, Msh2ShapeReader.STATE_DEFAULT, Msh2ShapeReader.OUTLINE,
                8, 0, 8, 56, 32, 56); // half-height inset box on slot-local block index 1 (grapple:anchor)
            byte[] grappleR1 = new McntBuilder()
                .block("packa:crate", 0)                        // local 0: already registered, same state_bits -> skip
                .block("grapple:anchor", McntDefs.STATE_FACING) // local 1: new, 4 states -> global defId 2
                .blockItem("grapple:anchor", 1, 0)              // local 0: paired by id
                .toolItem("grapple:hook", 128, 2, 6.0f, 0)      // local 1: delayedComponent(TOOL)
                .entity("grapple:bolt")
                .sound("grapple:zip", 0.0f, 0)
                .tab("grapple:tab", "Grapple", 1, 0)            // icon = local item 1 (grapple:hook)
                .msh2(grappleMsh2)
                .build();

            Mc264RegistrySwap.SlotContent grappleSlot1 = Mc264RegistrySwap.parseMcnt(grappleR1);
            check(grappleSlot1.shapes() != null && grappleSlot1.shapes().hasAnyShape(1),
                "parseMcnt extracts embedded MSH2 shapes");
            long preAppendEpoch = runtime.packEpoch();
            Mc264RegistrySwap.AppendResult app1 = Mc264ClientRegistrySwap.appendContent(
                adapter,
                grappleSlot1,
                List.of("grapple:old_removed", "grapple:hook"),
                null,
                reloadableLookup
            );
            check(app1.ok() && !app1.needsRestart(), "appendContent r1 succeeded: " + app1.reason());
            checkEq(1, app1.addedBlocks(), "appendContent r1 added 1 block (skipped packa:crate)");
            checkEq(4, app1.addedBlockStates(), "appendContent r1 added 4 block states");
            checkEq(2, app1.addedItems(), "appendContent r1 added 2 items");
            checkEq(1, app1.addedEntities(), "appendContent r1 added 1 entity");
            checkEq(1, app1.addedSounds(), "appendContent r1 added 1 sound");
            checkEq(1, app1.addedTabs(), "appendContent r1 added 1 tab");
            checkEq(List.of("grapple:old_removed"), app1.retainedIds(), "removed ID reported in retainedIds");
            check(app1.packEpoch() > preAppendEpoch, "appendContent bumped packEpoch");
            check(Mc264RegistrySwap.isAppendModeDirty(), "appendContent set appendModeDirty = true");

            // Existing Pack A instances, wireDefIds, and BlockState IDs are 100% unchanged.
            check(BuiltInRegistries.BLOCK.getValue(Identifier.parse("packa:smelter")) == smelterA2,
                "smelter instance preserved across append");
            check(BuiltInRegistries.BLOCK.getValue(Identifier.parse("packa:crate")) == crateA2,
                "crate instance preserved across append");
            checkEq(smelterWireDef, smelterA2.wireDefId(), "smelter wireDefId preserved");
            checkEq(crateWireDef, crateA2.wireDefId(), "crate wireDefId preserved");
            checkEq(smelterAId, BuiltInRegistries.BLOCK.getId(smelterA2), "smelter numeric ID preserved");
            for (int i = 0; i < smelterStates.size(); i++) {
                checkEq(smelterStateIds[i], Block.BLOCK_STATE_REGISTRY.getId(smelterStates.get(i)),
                    "smelter BlockState[" + i + "] ID preserved");
            }
            checkEq(crateStateId, Block.BLOCK_STATE_REGISTRY.getId(crateA2.defaultBlockState()),
                "crate BlockState ID preserved");

            // New block defId, remapped MSH2 shape, and paired BlockItem.
            MarrowBlock anchor = (MarrowBlock) BuiltInRegistries.BLOCK.getValue(Identifier.parse("grapple:anchor"));
            checkEq(2, anchor.defId(), "grapple:anchor assigned next defId 2");
            checkEq(3, anchor.wireDefId(), "grapple:anchor wireDefId is 3");
            VoxelShape anchorShape = anchor.defaultBlockState().getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            check(!Block.isShapeFullBlock(anchorShape) && Math.abs(anchorShape.max(net.minecraft.core.Direction.Axis.Y) - 0.5) < 1e-6,
                "grapple:anchor MSH2 shape remapped from localIdx 1 to defId 2");
            Item anchorItem = BuiltInRegistries.ITEM.getValue(Identifier.parse("grapple:anchor"));
            check(Item.BY_BLOCK.get(anchor) == anchorItem, "grapple:anchor paired in Item.BY_BLOCK");

            // New tool item has PendingComponents bound and ITEM.componentLookup() refreshed.
            Item hook = BuiltInRegistries.ITEM.getValue(Identifier.parse("grapple:hook"));
            check(hook.components().get(DataComponents.TOOL) != null,
                "appendContent bound delayedComponent(TOOL) on grapple:hook");
            boolean inLookup = BuiltInRegistries.ITEM.componentLookup().findAll(DataComponents.TOOL).stream()
                .anyMatch(h -> h.value() == hook);
            check(inLookup, "ITEM.componentLookup() refreshed to include grapple:hook");

            // Live tags preserved across unfreeze/freeze.
            check(stoneHolder.is(BlockTags.MINEABLE_WITH_PICKAXE), "STONE kept live MINEABLE_WITH_PICKAXE tag");
            check(smelterHolder.is(BlockTags.MINEABLE_WITH_PICKAXE), "smelter kept live MINEABLE_WITH_PICKAXE tag");
            check(smelterHolder.is(customTag), "smelter kept live custom tag");
            check(BuiltInRegistries.BLOCK.get(customTag).isPresent()
                    && BuiltInRegistries.BLOCK.get(customTag).get().size() == 1,
                "BLOCK.get(customTag) preserved after append");
            Holder<Block> anchorHolder = BuiltInRegistries.BLOCK.wrapAsHolder(anchor);
            check(!anchorHolder.is(customTag), "new anchor block starts without custom tag");

            // Client ENTITY_RENDERER preserved existing ID and registered new entity.
            check(BuiltInClientRegistries.ENTITY_RENDERER.containsKey(Identifier.parse("grapple:bolt")),
                "grapple:bolt renderer appended");
            checkEq(droneRendererId,
                BuiltInClientRegistries.ENTITY_RENDERER.getId(
                    BuiltInClientRegistries.ENTITY_RENDERER.getValue(Identifier.parse("packa:drone"))),
                "packa:drone renderer ID preserved");

            // 6b. appendContent r2: merge new item into existing grapple:tab + cross-ref block_id by id_hash.
            byte[] grappleR2 = new McntBuilder()
                .block("grapple:anchor", McntDefs.STATE_FACING) // local 0: existing
                .blockItem("grapple:anchor_kit", 0, 0)          // different ID, resolves block_id=0 -> grapple:anchor
                .plainItem("grapple:hook_v2", 1, 0)             // joins existing grapple:tab
                .tab("grapple:tab", "Grapple", 1, 0)            // existing tab
                .build();
            Mc264RegistrySwap.AppendResult app2 = Mc264ClientRegistrySwap.appendContent(
                adapter, Mc264RegistrySwap.parseMcnt(grappleR2), grappleSlot1.allIds(), null, reloadableLookup);
            check(app2.ok() && !app2.needsRestart(), "appendContent r2 succeeded: " + app2.reason());
            checkEq(0, app2.addedBlocks(), "r2 added 0 blocks");
            checkEq(2, app2.addedItems(), "r2 added 2 items");
            checkEq(0, app2.addedTabs(), "r2 reused existing grapple:tab");
            check(app2.retainedIds().contains("grapple:hook"), "r2 reported omitted grapple:hook as retained");
            Item anchorKit = BuiltInRegistries.ITEM.getValue(Identifier.parse("grapple:anchor_kit"));
            check(anchorKit instanceof MarrowBlockItem mbi && mbi.getBlock() == anchor,
                "grapple:anchor_kit resolved block_id by id_hash to existing grapple:anchor");
            check(CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup),
                "CreativeModeTabs rebuilds after appendContent r2");
            CreativeModeTab grappleTab = BuiltInRegistries.CREATIVE_MODE_TAB.getValue(Identifier.parse("grapple:tab"));
            Item hookV2 = BuiltInRegistries.ITEM.getValue(Identifier.parse("grapple:hook_v2"));
            boolean tabHasHookV2 = grappleTab.getDisplayItems().stream()
                .map(ItemStack::getItem).anyMatch(it -> it == hookV2);
            check(tabHasHookV2, "existing grapple:tab includes newly appended grapple:hook_v2");

            // Issue #1153: patched CreativeModeTabs + custom mod creative tab items sync into
            // SessionSearchTrees, and missing searchTrees / failed rebuild clears CACHED_PARAMETERS.
            boolean searchHasHookV2 = CreativeModeTabs.searchTab().getDisplayItems().stream()
                .map(ItemStack::getItem).anyMatch(it -> it == hookV2);
            check(searchHasHookV2, "i1153: searchTab includes custom-tab mod item grapple:hook_v2");
            long ep1153 = MarrowCreativeReset.tabsResetEpoch();
            boolean rebuiltNullTrees = CreativeModeTabs.tryRebuildTabContents(
                FeatureFlags.DEFAULT_FLAGS, true, tabLookup);
            check(rebuiltNullTrees, "i1153: rebuild true before null-searchTrees finish");
            Mc264EmiMenu.finishCreativeTabRebuild(
                null, FeatureFlags.DEFAULT_FLAGS, false, tabLookup, rebuiltNullTrees, false, ep1153);
            check(CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup),
                "i1153: null searchTrees cleared patched CreativeModeTabs.CACHED_PARAMETERS");
            Mc264EmiMenu.finishCreativeTabRebuild(
                null, FeatureFlags.DEFAULT_FLAGS, false, tabLookup, false, true,
                MarrowCreativeReset.tabsResetEpoch());
            check(CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup),
                "i1153: rebuildFailed cleared patched CreativeModeTabs.CACHED_PARAMETERS");
            // Swap ENCHANTMENT for a frozen empty registry so ItemEnchantments.getTagOrEmpty does
            // not dereference synthetic unbound VanillaRegistries tags (minecraft:tooltip_order).
            net.minecraft.core.MappedRegistry<net.minecraft.world.item.enchantment.Enchantment> emptyEnch =
                new net.minecraft.core.MappedRegistry<>(Registries.ENCHANTMENT, com.mojang.serialization.Lifecycle.stable());
            emptyEnch.freeze();
            HolderLookup.Provider searchLookup = HolderLookup.Provider.create(
                java.util.stream.Stream.concat(
                    tabLookup.listRegistries().filter(r -> !r.key().equals(Registries.ENCHANTMENT)),
                    java.util.stream.Stream.of(emptyEnch)));
            SessionSearchTrees modSearchTrees = new SessionSearchTrees();
            long epMod = MarrowCreativeReset.tabsResetEpoch();
            boolean rebuiltMod = CreativeModeTabs.tryRebuildTabContents(
                FeatureFlags.DEFAULT_FLAGS, true, searchLookup);
            Mc264EmiMenu.finishCreativeTabRebuild(
                modSearchTrees, FeatureFlags.DEFAULT_FLAGS, false, searchLookup, rebuiltMod, false, epMod);
            check(modSearchTrees.creativeNameSearch().search("hook_v2").stream()
                    .anyMatch(st -> st.getItem() == hookV2),
                "i1153: creativeNameSearch finds mod item grapple:hook_v2 by path");
            check(modSearchTrees.creativeNameSearch().search("grapple:hook_v2").stream()
                    .anyMatch(st -> st.getItem() == hookV2),
                "i1153: creativeNameSearch finds mod item grapple:hook_v2 by id");
            check(modSearchTrees.creativeNameSearch().search("stone").stream()
                    .anyMatch(st -> st.getItem() == net.minecraft.world.item.Items.STONE),
                "i1153: creativeNameSearch still finds vanilla stone with mod tabs loaded");
            Mc264EmiMenu.reset();

            // 7. appendContent fail-closed on state_bits change.
            int blocksBeforeFail = BuiltInRegistries.BLOCK.size();
            int statesBeforeFail = Block.BLOCK_STATE_REGISTRY.size();
            long epochBeforeFail = runtime.packEpoch();
            byte[] badStateBits = new McntBuilder()
                .block("grapple:should_not_exist", 0)
                .block("packa:smelter", McntDefs.STATE_FACING_6) // changed from STATE_FACING | STATE_LIT
                .build();
            Mc264RegistrySwap.AppendResult failBits = Mc264ClientRegistrySwap.appendContent(
                adapter, Mc264RegistrySwap.parseMcnt(badStateBits), List.of(), null, reloadableLookup);
            check(!failBits.ok() && failBits.needsRestart(), "state_bits change fails closed with needsRestart=true");
            checkEq(blocksBeforeFail, BuiltInRegistries.BLOCK.size(), "BLOCK unchanged after state_bits reject");
            checkEq(statesBeforeFail, Block.BLOCK_STATE_REGISTRY.size(),
                "BLOCK_STATE_REGISTRY unchanged after state_bits reject");
            checkEq(epochBeforeFail, runtime.packEpoch(), "packEpoch unchanged after state_bits reject");
            check(!BuiltInRegistries.BLOCK.containsKey(Identifier.parse("grapple:should_not_exist")),
                "sibling block not registered on state_bits reject");

            // 8. appendContent fail-closed on Mth.ceillog2 palette-bit boundary crossing.
            int oldBits = Mth.ceillog2(statesBeforeFail);
            int limit = 1 << oldBits;
            int needed = (limit - statesBeforeFail) + 1;
            int allStateBits = McntDefs.STATE_FACING_6 | McntDefs.STATE_LIT | McntDefs.STATE_TIER
                | McntDefs.STATE_AXIS | McntDefs.STATE_OPEN | McntDefs.STATE_POWERED
                | McntDefs.STATE_WATERLOGGED | McntDefs.STATE_ACTIVE; // 6*2*4*3*2*2*2*2 = 2304 states/block
            int perBlock = 2304;
            int blockCountNeeded = (needed + perBlock - 1) / perBlock;
            McntBuilder overflowBuilder = new McntBuilder();
            for (int i = 0; i < blockCountNeeded; i++) {
                overflowBuilder.block("overflow:b" + i, allStateBits);
            }
            Mc264RegistrySwap.SlotContent overflowSlot = Mc264RegistrySwap.parseMcnt(overflowBuilder.build());
            checkEq(perBlock, Mc264RegistrySwap.expectedStateCount(overflowSlot.blocks()[0]),
                "expectedStateCount matches 2304 for all stateBits");
            check(Mth.ceillog2(statesBeforeFail + blockCountNeeded * perBlock) > oldBits,
                "overflow slot genuinely crosses ceillog2 boundary");
            Mc264RegistrySwap.AppendResult failPalette = Mc264ClientRegistrySwap.appendContent(
                adapter, overflowSlot, List.of(), null, reloadableLookup);
            check(!failPalette.ok() && failPalette.needsRestart(),
                "palette-bit crossing fails closed with needsRestart=true");
            checkEq(blocksBeforeFail, BuiltInRegistries.BLOCK.size(), "BLOCK unchanged after palette reject");
            checkEq(statesBeforeFail, Block.BLOCK_STATE_REGISTRY.size(),
                "BLOCK_STATE_REGISTRY unchanged after palette reject");
            checkEq(epochBeforeFail, runtime.packEpoch(), "packEpoch unchanged after palette reject");
            check(!BuiltInRegistries.BLOCK.containsKey(Identifier.parse("overflow:b0")),
                "overflow:b0 not registered on palette reject");

            // 9. Disconnect restore: fullRebuild back to vanilla clears appendModeDirty and restores exact sizes.
            runtime.clearContentDefs();
            Mc264RegistrySwap.FullRebuildResult resRestore = Mc264ClientRegistrySwap.fullRebuild(adapter);
            check(!Mc264RegistrySwap.isAppendModeDirty(), "fullRebuild clears appendModeDirty");
            checkEq(0L, resRestore.registryIdDigest(), "restored vanilla digest is 0");
            assertExactVanillaSizes(vBlocks, vItems, vEntities, vSounds, vTabs, vRenderers, vStates, vDci, vByBlock,
                "after append -> vanilla restore");
            checkEq(vStates, ((MarrowIdMapperReset) (Object) Block.BLOCK_STATE_REGISTRY).marrow$backingSize(),
                "IdMapper backing size matches vanilla after restore");
            check(BuiltInRegistries.DENSITY_FUNCTION_TYPE.getValue(MarrowGridDensityFunction.TYPE_ID)
                    == MarrowGridDensityFunction.MAP_CODEC
                    && BuiltInRegistries.DENSITY_FUNCTION_TYPE.getId(MarrowGridDensityFunction.MAP_CODEC) == vGridTypeId
                    && BuiltInRegistries.DENSITY_FUNCTION_TYPE.size() == vDfTypeCount,
                "fullRebuild preserves marrow:grid in DENSITY_FUNCTION_TYPE");

            // 9b. appendContent with targetDefId < localIdx (vanilla block skipped at localIdx 0) remaps MSH2 shape.
            byte[] remapMsh2 = buildSingleBoxMsh2(1, Msh2ShapeReader.STATE_DEFAULT, Msh2ShapeReader.OUTLINE,
                0, 0, 0, 64, 16, 64); // quarter-height (0.25) box at localIdx 1
            byte[] remapPack = new McntBuilder()
                .block("minecraft:stone", 0) // local 0: existing vanilla block (1 state) -> skipped
                .block("remap:quarter", 0)   // local 1: assigned global defId 0 (< localIdx 1)
                .msh2(remapMsh2)
                .build();
            Mc264RegistrySwap.AppendResult appRemap = Mc264ClientRegistrySwap.appendContent(
                adapter, Mc264RegistrySwap.parseMcnt(remapPack), List.of(), null, reloadableLookup);
            check(appRemap.ok() && appRemap.addedBlocks() == 1, "remap append succeeded");
            MarrowBlock quarter = (MarrowBlock) BuiltInRegistries.BLOCK.getValue(Identifier.parse("remap:quarter"));
            checkEq(0, quarter.defId(), "remap:quarter assigned defId 0 (< localIdx 1)");
            VoxelShape qShape = quarter.defaultBlockState().getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            check(Math.abs(qShape.max(net.minecraft.core.Direction.Axis.Y) - 0.25) < 1e-6,
                "MSH2 shape remapped accurately when targetDefId < localIdx");

            // 9c. appendContent with MBLB BLOCK_BASE_SLAB matches expectedStateCount and rejects base-kind change.
            McntDefs.BlockDef slabDef = new McntDefs.BlockDef(
                0, "remap:slab", Xxh64.hash("remap:slab"), 2.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""));
            int expectedSlabStates = Mc264RegistrySwap.expectedStateCount(slabDef);
            Mc264RegistrySwap.AppendResult appSlab = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { slabDef }, null, null, null, null, null, false),
                List.of(), null, reloadableLookup);
            check(appSlab.ok() && appSlab.addedBlocks() == 1, "slab append succeeded");
            checkEq(expectedSlabStates, appSlab.addedBlockStates(), "slab added exact expectedStateCount states");
            McntDefs.BlockDef changedBase = new McntDefs.BlockDef(
                0, "remap:quarter", Xxh64.hash("remap:quarter"), 2.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""));
            Mc264RegistrySwap.AppendResult failBase = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { changedBase }, null, null, null, null, null, false),
                List.of(), null, reloadableLookup);
            check(!failBase.ok() && failBase.needsRestart(), "base-kind change fails closed with needsRestart=true");

            // 9d. MBSP + STATE_DOUBLE_HALF state counting, rebaseBlockDef preservation, and compat guards.
            McntDefs.StatePropDef mossyProp = new McntDefs.StatePropDef(
                0, "ext:mossy", "mossy", Xxh64.hash("ext:mossy"), McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            McntDefs.StatePropDef ageProp = new McntDefs.StatePropDef(
                1, "ext:age", "age", Xxh64.hash("ext:age"), McntDefs.PROP_INT, 2, 3, 0, 0, List.of());
            McntDefs.StatePropDef modeProp = new McntDefs.StatePropDef(
                2, "ext:mode", "mode", Xxh64.hash("ext:mode"), McntDefs.PROP_ENUM, 2, 3, 0, 0,
                List.of("idle", "run", "halt"));
            McntDefs.StatePropDef dupHalfProp = new McntDefs.StatePropDef(
                3, "ext:half", "half", Xxh64.hash("ext:half"), McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            // STATE_DOUBLE_HALF (2) * mossy (2) * age (3) * mode (3) = 36 (dupHalf skipped because "half" is used).
            McntDefs.BlockDef waystoneDef = new McntDefs.BlockDef(
                0, "ext:waystone", Xxh64.hash("ext:waystone"), 3.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0, McntDefs.STATE_DOUBLE_HALF, McntDefs.BLK_OPAQUE | McntDefs.BLK_DOUBLE_TALL,
                0, 0, 0, McntDefs.BlockBase.NONE, List.of(mossyProp, ageProp, modeProp, dupHalfProp));
            checkEq(36, Mc264RegistrySwap.expectedStateCount(waystoneDef),
                "expectedStateCount includes STATE_DOUBLE_HALF + MBSP and skips duplicate half");
            // nextBlockDefId is currently 2 (remap:quarter=0, remap:slab=1), so rebaseBlockDef runs with newDefId != 0.
            Mc264RegistrySwap.AppendResult appWay = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { waystoneDef }, null, null, null, null, null, true),
                List.of(), null, reloadableLookup);
            check(appWay.ok() && appWay.addedBlocks() == 1, "MBSP block append succeeded: " + appWay.reason());
            checkEq(36, appWay.addedBlockStates(), "rebaseBlockDef preserved MBSP stateProps (36 states)");
            Block waystoneBlk = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:waystone"));
            check(waystoneBlk.getStateDefinition().getProperty("mossy") != null
                    && waystoneBlk.getStateDefinition().getProperty("age") != null
                    && waystoneBlk.getStateDefinition().getProperty("mode") != null
                    && waystoneBlk.getStateDefinition().getProperty("half") != null,
                "rebased MBSP block exposes all custom properties + half");

            // Identical MBSP props with shifted slot-local propIdx must be accepted (skipped, no restart).
            McntDefs.StatePropDef mossyShifted = new McntDefs.StatePropDef(
                9, "ext:mossy", "mossy", Xxh64.hash("ext:mossy"), McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            McntDefs.BlockDef waystoneShifted = new McntDefs.BlockDef(
                0, "ext:waystone", Xxh64.hash("ext:waystone"), 3.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0, McntDefs.STATE_DOUBLE_HALF, McntDefs.BLK_OPAQUE | McntDefs.BLK_DOUBLE_TALL,
                0, 0, 0, McntDefs.BlockBase.NONE, List.of(mossyShifted, ageProp, modeProp, dupHalfProp));
            Mc264RegistrySwap.AppendResult appWaySame = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { waystoneShifted }, null, null, null, null, null, true),
                List.of(), null, reloadableLookup);
            check(appWaySame.ok() && !appWaySame.needsRestart() && appWaySame.addedBlocks() == 0,
                "unchanged MBSP props with shifted propIdx skipped cleanly");

            // Changed MBSP stateProps fails closed with needsRestart=true.
            McntDefs.BlockDef waystoneChangedProps = new McntDefs.BlockDef(
                0, "ext:waystone", Xxh64.hash("ext:waystone"), 3.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0, McntDefs.STATE_DOUBLE_HALF, McntDefs.BLK_OPAQUE | McntDefs.BLK_DOUBLE_TALL,
                0, 0, 0, McntDefs.BlockBase.NONE, List.of(mossyProp, ageProp));
            Mc264RegistrySwap.AppendResult failProps = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { waystoneChangedProps }, null, null, null, null, null, true),
                List.of(), null, reloadableLookup);
            check(!failProps.ok() && failProps.needsRestart(), "MBSP stateProps change returns needsRestart=true");

            // Changed BLK_DOUBLE_TALL fails closed with needsRestart=true.
            McntDefs.BlockDef waystoneChangedTall = new McntDefs.BlockDef(
                0, "ext:waystone", Xxh64.hash("ext:waystone"), 3.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0, McntDefs.STATE_DOUBLE_HALF, McntDefs.BLK_OPAQUE,
                0, 0, 0, McntDefs.BlockBase.NONE, List.of(mossyProp, ageProp, modeProp, dupHalfProp));
            Mc264RegistrySwap.AppendResult failTall = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { waystoneChangedTall }, null, null, null, null, null, true),
                List.of(), null, reloadableLookup);
            check(!failTall.ok() && failTall.needsRestart(), "BLK_DOUBLE_TALL change returns needsRestart=true");

            // Huge MBSP product (256^4) saturates cleanly and fails closed on palette-bit guard.
            McntDefs.BlockDef mbspHuge = new McntDefs.BlockDef(
                0, "ext:huge", Xxh64.hash("ext:huge"), 1.0f, 1.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0, McntDefs.BlockBase.NONE,
                List.of(
                    new McntDefs.StatePropDef(0, "ext:p0", "p0", 1L, McntDefs.PROP_INT, 8, 256, 0, 0, List.of()),
                    new McntDefs.StatePropDef(1, "ext:p1", "p1", 2L, McntDefs.PROP_INT, 8, 256, 0, 0, List.of()),
                    new McntDefs.StatePropDef(2, "ext:p2", "p2", 3L, McntDefs.PROP_INT, 8, 256, 0, 0, List.of()),
                    new McntDefs.StatePropDef(3, "ext:p3", "p3", 4L, McntDefs.PROP_INT, 8, 256, 0, 0, List.of())
                ));
            checkEq(Integer.MAX_VALUE, Mc264RegistrySwap.expectedStateCount(mbspHuge),
                "expectedStateCount saturates on MBSP overflow");
            Mc264RegistrySwap.AppendResult failHuge = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { mbspHuge }, null, null, null, null, null, true),
                List.of(), null, reloadableLookup);
            check(!failHuge.ok() && failHuge.needsRestart(), "MBSP overflow caught by palette-bit guard");

            // 9d1. Scoped TBL_STATE_PROP IDs (ns:scope/name) allow distinct same-name properties on
            // different blocks in one namespace, reject scope swaps without restart, and fail closed
            // when a single MarrowBlock receives two distinct entries sharing a derived propName.
            McntDefs.StatePropDef northBool = new McntDefs.StatePropDef(
                0, "ext:north", McntDefs.parseStatePropName("ext:north"),
                Xxh64.hash("ext:north"), McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            McntDefs.StatePropDef northChannel = new McntDefs.StatePropDef(
                1, "ext:channel/north", McntDefs.parseStatePropName("ext:channel/north"),
                Xxh64.hash("ext:channel/north"), McntDefs.PROP_ENUM, 2, 3, 0, 0,
                List.of("none", "in", "out"));
            McntDefs.BlockDef platformDef = new McntDefs.BlockDef(
                0, "ext:platform", Xxh64.hash("ext:platform"), 1.5f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
                McntDefs.BlockBase.NONE, List.of(northBool));
            McntDefs.BlockDef channelDef = new McntDefs.BlockDef(
                1, "ext:seared_channel", Xxh64.hash("ext:seared_channel"), 1.5f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
                McntDefs.BlockBase.NONE, List.of(northChannel));
            checkEq(2, Mc264RegistrySwap.expectedStateCount(platformDef), "platform bool north -> 2 states");
            checkEq(3, Mc264RegistrySwap.expectedStateCount(channelDef), "channel enum north -> 3 states");
            Mc264RegistrySwap.AppendResult appScoped = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { platformDef, channelDef }, null, null, null, null, null, true),
                List.of(), null, reloadableLookup);
            check(appScoped.ok() && appScoped.addedBlocks() == 2 && appScoped.addedBlockStates() == 5,
                "scoped same-name MBSP blocks appended cleanly: " + appScoped.reason());
            Block platformBlk = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:platform"));
            Block channelBlk = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:seared_channel"));
            net.minecraft.world.level.block.state.properties.Property<?> platNorth =
                platformBlk.getStateDefinition().getProperty("north");
            net.minecraft.world.level.block.state.properties.Property<?> chanNorth =
                channelBlk.getStateDefinition().getProperty("north");
            check(platNorth instanceof net.minecraft.world.level.block.state.properties.BooleanProperty,
                "ext:platform binds north as BooleanProperty");
            check(chanNorth instanceof MarrowBlock.MarrowEnumProperty
                    && chanNorth.getPossibleValues().size() == 3,
                "ext:seared_channel binds channel/north as 3-value MarrowEnumProperty named north");

            McntDefs.StatePropDef northOtherScope = new McntDefs.StatePropDef(
                1, "ext:other/north", McntDefs.parseStatePropName("ext:other/north"),
                Xxh64.hash("ext:other/north"), McntDefs.PROP_ENUM, 2, 3, 0, 0,
                List.of("none", "in", "out"));
            McntDefs.BlockDef channelRescoped = new McntDefs.BlockDef(
                0, "ext:seared_channel", Xxh64.hash("ext:seared_channel"), 1.5f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
                McntDefs.BlockBase.NONE, List.of(northOtherScope));
            Mc264RegistrySwap.AppendResult failRescope = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { channelRescoped }, null, null, null, null, null, true),
                List.of(), null, reloadableLookup);
            check(!failRescope.ok() && failRescope.needsRestart(),
                "changing scoped TBL_STATE_PROP id returns needsRestart=true");

            boolean dupMarrowBlockThrew = false;
            try {
                MarrowBlock.create(
                    999, 0, false, false, List.of(northBool, northChannel),
                    net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
                        .setId(ResourceKey.create(Registries.BLOCK, Identifier.parse("ext:dup_north"))),
                    false,
                    net.minecraft.world.phys.shapes.Shapes.block(),
                    net.minecraft.world.phys.shapes.Shapes.block(),
                    null, runtime);
            } catch (IllegalArgumentException expected) {
                dupMarrowBlockThrew = true;
            }
            check(dupMarrowBlockThrew,
                "MarrowBlock.create fails closed on distinct stateProps sharing derived propName");

            // 9d1b. Issue #985: MBSP properties matching a block's built-in stateBits are skipped
            // quietly, while conflicting stateBits overlaps, invalid tokens, repeated custom
            // entries, and unsupported kinds still emit MCNT_STATE_PROP_SKIP.
            runtime.diagnostics().clear();
            McntDefs.StatePropDef i985Active = new McntDefs.StatePropDef(
                0, "i985_mek:active", "active", Xxh64.hash("i985_mek:active"),
                McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            McntDefs.StatePropDef i985Facing4 = new McntDefs.StatePropDef(
                1, "i985_mek:facing", "facing", Xxh64.hash("i985_mek:facing"),
                McntDefs.PROP_DIR, 2, 4, 0, 0, List.of());
            McntDefs.StatePropDef i985Powered = new McntDefs.StatePropDef(
                2, "i985_rs:powered", "powered", Xxh64.hash("i985_rs:powered"),
                McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            McntDefs.StatePropDef i985Lit = new McntDefs.StatePropDef(
                3, "i985_eio:lit", "lit", Xxh64.hash("i985_eio:lit"),
                McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            McntDefs.StatePropDef i985Water = new McntDefs.StatePropDef(
                4, "i985_eio:waterlogged", "waterlogged", Xxh64.hash("i985_eio:waterlogged"),
                McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            McntDefs.StatePropDef i985Io = new McntDefs.StatePropDef(
                5, "i985_eio:io_mode", "io_mode", Xxh64.hash("i985_eio:io_mode"),
                McntDefs.PROP_ENUM, 1, 2, 0, 0, List.of("none", "push"));
            McntDefs.StatePropDef i985Facing6 = new McntDefs.StatePropDef(
                6, "i985_lio:facing", "facing", Xxh64.hash("i985_lio:facing"),
                McntDefs.PROP_DIR, 3, 6, 0, 2, List.of());
            McntDefs.StatePropDef i985Axis = new McntDefs.StatePropDef(
                7, "i985_ext:axis", "axis", Xxh64.hash("i985_ext:axis"),
                McntDefs.PROP_AXIS, 2, 3, 0, 1, List.of());
            McntDefs.StatePropDef i985Open = new McntDefs.StatePropDef(
                8, "i985_ext:open", "open", Xxh64.hash("i985_ext:open"),
                McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            McntDefs.StatePropDef i985TierInt = new McntDefs.StatePropDef(
                9, "i985_ext:tier", "tier", Xxh64.hash("i985_ext:tier"),
                McntDefs.PROP_INT, 2, 4, 0, 0, List.of());
            McntDefs.StatePropDef i985HalfLu = new McntDefs.StatePropDef(
                10, "i985_ext:half", "half", Xxh64.hash("i985_ext:half"),
                McntDefs.PROP_ENUM, 1, 2, 0, 0, List.of("lower", "upper"));
            // 4 * 2 * 2 * 2 * 2 * 2 = 128 states (io_mode is the only custom prop added).
            McntDefs.BlockDef i985Machine = new McntDefs.BlockDef(
                0, "ext:i985_machine", Xxh64.hash("ext:i985_machine"), 2.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0,
                McntDefs.STATE_FACING | McntDefs.STATE_ACTIVE | McntDefs.STATE_POWERED
                    | McntDefs.STATE_LIT | McntDefs.STATE_WATERLOGGED,
                McntDefs.BLK_OPAQUE, 0, 0, 0, McntDefs.BlockBase.NONE,
                List.of(i985Facing4, i985Active, i985Powered, i985Lit, i985Water, i985Io));
            // 6 * 3 * 2 = 36 states.
            McntDefs.BlockDef i985Pipe = new McntDefs.BlockDef(
                1, "ext:i985_pipe", Xxh64.hash("ext:i985_pipe"), 2.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0,
                McntDefs.STATE_FACING_6 | McntDefs.STATE_FACING | McntDefs.STATE_AXIS | McntDefs.STATE_OPEN,
                McntDefs.BLK_OPAQUE, 0, 0, 0, McntDefs.BlockBase.NONE,
                List.of(i985Facing6, i985Axis, i985Open));
            // 4 * 2 = 8 states.
            McntDefs.BlockDef i985Pillar = new McntDefs.BlockDef(
                2, "ext:i985_pillar", Xxh64.hash("ext:i985_pillar"), 2.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0,
                McntDefs.STATE_TIER | McntDefs.STATE_DOUBLE_HALF,
                McntDefs.BLK_OPAQUE, 0, 0, 0, McntDefs.BlockBase.NONE,
                List.of(i985TierInt, i985HalfLu));
            checkEq(128, Mc264RegistrySwap.expectedStateCount(i985Machine), "i985 machine expected 128 states");
            checkEq(36, Mc264RegistrySwap.expectedStateCount(i985Pipe), "i985 pipe expected 36 states");
            checkEq(8, Mc264RegistrySwap.expectedStateCount(i985Pillar), "i985 pillar expected 8 states");
            Mc264RegistrySwap.AppendResult appI985Ok = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { i985Machine, i985Pipe, i985Pillar },
                    null, null, null, null, null, true),
                List.of(), null, reloadableLookup);
            check(appI985Ok.ok() && appI985Ok.addedBlocks() == 3 && appI985Ok.addedBlockStates() == 172,
                "i985 compatible overlap blocks appended: " + appI985Ok.reason());
            List<String> i985QuietSkips = runtime.diagnostics().snapshot().stream()
                .filter(e -> "MCNT_STATE_PROP_SKIP".equals(e.code()))
                .map(HostDiagRing.Entry::message)
                .toList();
            check(i985QuietSkips.isEmpty(),
                "i985 compatible stateBits duplicates emit 0 MCNT_STATE_PROP_SKIP, got: " + i985QuietSkips);
            Block i985MachineBlk = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i985_machine"));
            check(i985MachineBlk.getStateDefinition().getProperty("facing")
                    == net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING
                    && i985MachineBlk.getStateDefinition().getProperty("active") == MarrowBlock.ACTIVE
                    && i985MachineBlk.getStateDefinition().getProperty("powered")
                        == net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED
                    && i985MachineBlk.getStateDefinition().getProperty("io_mode") instanceof MarrowBlock.MarrowEnumProperty,
                "i985 machine keeps built-in stateBits properties and adds io_mode");
            Block i985PipeBlk = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i985_pipe"));
            check(i985PipeBlk.getStateDefinition().getProperty("facing")
                    == net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING,
                "i985 pipe keeps 6-way FACING");

            // Conflicting stateBits overlaps, invalid token, repeated custom entry, and bad kind still warn.
            runtime.diagnostics().clear();
            McntDefs.StatePropDef i985MekTier = new McntDefs.StatePropDef(
                0, "i985_mek:tier", "tier", Xxh64.hash("i985_mek:tier"),
                McntDefs.PROP_ENUM, 3, 5, 0, 0,
                List.of("basic", "advanced", "elite", "ultimate", "creative"));
            McntDefs.StatePropDef i985EioTier = new McntDefs.StatePropDef(
                1, "i985_eio:tier", "tier", Xxh64.hash("i985_eio:tier"),
                McntDefs.PROP_ENUM, 2, 4, 0, 0,
                List.of("simple", "basic", "advanced", "vibrant"));
            McntDefs.StatePropDef i985BadFacing = new McntDefs.StatePropDef(
                2, "i985_bad:facing", "facing", Xxh64.hash("i985_bad:facing"),
                McntDefs.PROP_DIR, 3, 6, 0, 0, List.of());
            McntDefs.StatePropDef i985LitTrue = new McntDefs.StatePropDef(
                3, "i985_bad:lit", "lit", Xxh64.hash("i985_bad:lit"),
                McntDefs.PROP_BOOL, 1, 2, 0, 1, List.of());
            McntDefs.StatePropDef i985HalfBt = new McntDefs.StatePropDef(
                4, "i985_bad:half", "half", Xxh64.hash("i985_bad:half"),
                McntDefs.PROP_ENUM, 1, 2, 0, 0, List.of("bottom", "top"));
            McntDefs.StatePropDef i985BadToken = new McntDefs.StatePropDef(
                5, "i985_bad:Bad", "Bad", Xxh64.hash("i985_bad:Bad"),
                McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            McntDefs.StatePropDef i985DupCustom = new McntDefs.StatePropDef(
                6, "i985_bad:flag", "flag", Xxh64.hash("i985_bad:flag"),
                McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            McntDefs.StatePropDef i985BadKind = new McntDefs.StatePropDef(
                7, "i985_bad:weird", "weird", Xxh64.hash("i985_bad:weird"),
                99, 1, 2, 0, 0, List.of());
            // 4 * 4 * 2 * 2 = 64 states (all 4 conflicting MBSP entries skipped).
            McntDefs.BlockDef i985ConflictA = new McntDefs.BlockDef(
                0, "ext:i985_conflict_a", Xxh64.hash("ext:i985_conflict_a"), 2.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0,
                McntDefs.STATE_TIER | McntDefs.STATE_FACING | McntDefs.STATE_LIT | McntDefs.STATE_DOUBLE_HALF,
                McntDefs.BLK_OPAQUE, 0, 0, 0, McntDefs.BlockBase.NONE,
                List.of(i985MekTier, i985BadFacing, i985LitTrue, i985HalfBt));
            // 4 (STATE_TIER) * 2 (flag once) = 8 states.
            McntDefs.BlockDef i985ConflictB = new McntDefs.BlockDef(
                1, "ext:i985_conflict_b", Xxh64.hash("ext:i985_conflict_b"), 2.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, 0,
                McntDefs.STATE_TIER,
                McntDefs.BLK_OPAQUE, 0, 0, 0, McntDefs.BlockBase.NONE,
                List.of(i985EioTier, i985BadToken, i985DupCustom, i985DupCustom, i985BadKind));
            checkEq(64, Mc264RegistrySwap.expectedStateCount(i985ConflictA), "i985 conflict A expected 64 states");
            checkEq(8, Mc264RegistrySwap.expectedStateCount(i985ConflictB), "i985 conflict B expected 8 states");
            Mc264RegistrySwap.AppendResult appI985Warn = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { i985ConflictA, i985ConflictB },
                    null, null, null, null, null, true),
                List.of(), null, reloadableLookup);
            check(appI985Warn.ok() && appI985Warn.addedBlocks() == 2 && appI985Warn.addedBlockStates() == 72,
                "i985 conflicting blocks appended with built-in props kept: " + appI985Warn.reason());
            List<String> i985WarnMsgs = runtime.diagnostics().snapshot().stream()
                .filter(e -> "MCNT_STATE_PROP_SKIP".equals(e.code()))
                .map(HostDiagRing.Entry::message)
                .toList();
            checkEq(8, i985WarnMsgs.size(), "i985 emits 8 MCNT_STATE_PROP_SKIP warnings, got: " + i985WarnMsgs);
            check(i985WarnMsgs.stream().anyMatch(m -> m.contains("i985_mek:tier") && m.contains("STATE_TIER")),
                "i985 warns on 5-value enum tier vs STATE_TIER");
            check(i985WarnMsgs.stream().anyMatch(m -> m.contains("i985_eio:tier") && m.contains("STATE_TIER")),
                "i985 warns on 4-value enum tier vs STATE_TIER");
            check(i985WarnMsgs.stream().anyMatch(m -> m.contains("i985_bad:facing") && m.contains("STATE_FACING")),
                "i985 warns on 6-way facing vs STATE_FACING");
            check(i985WarnMsgs.stream().anyMatch(m -> m.contains("i985_bad:lit") && m.contains("STATE_LIT")),
                "i985 warns on default=true lit vs STATE_LIT");
            check(i985WarnMsgs.stream().anyMatch(m -> m.contains("i985_bad:half") && m.contains("STATE_DOUBLE_HALF")),
                "i985 warns on bottom/top half vs STATE_DOUBLE_HALF");
            check(i985WarnMsgs.stream().anyMatch(m -> m.contains("i985_bad:Bad")),
                "i985 warns on invalid property token");
            check(i985WarnMsgs.stream().anyMatch(m -> m.contains("i985_bad:flag")),
                "i985 warns on repeated custom property");
            check(i985WarnMsgs.stream().anyMatch(m -> m.contains("i985_bad:weird") && m.contains("kind=99")),
                "i985 warns on unsupported property kind");
            check(BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i985_conflict_a"))
                    .getStateDefinition().getProperty("tier") == MarrowBlock.TIER,
                "i985 conflict A keeps built-in MarrowBlock.TIER");

            // Distinct MBSP entries sharing a stateBits-owned propName still fail closed (#781).
            boolean dupOwnedThrew = false;
            McntDefs.StatePropDef i985ActiveOther = new McntDefs.StatePropDef(
                1, "i985_mek:alt/active", "active", Xxh64.hash("i985_mek:alt/active"),
                McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
            try {
                MarrowBlock.create(
                    1000, McntDefs.STATE_ACTIVE, false, false, List.of(i985Active, i985ActiveOther),
                    net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
                        .setId(ResourceKey.create(Registries.BLOCK, Identifier.parse("ext:i985_dup_active"))),
                    false,
                    net.minecraft.world.phys.shapes.Shapes.block(),
                    net.minecraft.world.phys.shapes.Shapes.block(),
                    null, runtime);
            } catch (IllegalArgumentException expected) {
                dupOwnedThrew = true;
            }
            check(dupOwnedThrew,
                "i985 distinct MBSP entries sharing a stateBits-owned propName still fail closed");

            // 9d2. BlockSound 1:1 parity with vanilla 26.4.1 BlockSoundSets, buildBlockProperties,
            // rebaseBlockDef preservation, and BlockSetType door override.
            java.util.Set<ResourceKey<?>> vanillaSounds = new java.util.LinkedHashSet<>();
            for (java.lang.reflect.Field f : BlockSoundSets.class.getFields()) {
                int mod = f.getModifiers();
                if (java.lang.reflect.Modifier.isStatic(mod) && java.lang.reflect.Modifier.isFinal(mod)
                        && f.getType() == ResourceKey.class) {
                    vanillaSounds.add((ResourceKey<?>) f.get(null));
                }
            }
            java.util.Set<ResourceKey<BlockSoundSet>> mappedSounds = new java.util.LinkedHashSet<>();
            for (int sid = McntDefs.BLOCK_SOUND_STONE; sid <= McntDefs.BLOCK_SOUND_MAX; sid++) {
                ResourceKey<BlockSoundSet> rk = Mc264Adapter.resolveBlockSound(sid);
                check(rk != null, "resolveBlockSound non-null for " + sid);
                check(mappedSounds.add(rk), "resolveBlockSound unique for " + sid);
            }
            checkEq(vanillaSounds.size(), mappedSounds.size(),
                "BlockSound covers every vanilla 26.4.1 BlockSoundSets constant");
            check(vanillaSounds.equals(mappedSounds),
                "BlockSound matches vanilla 26.4.1 BlockSoundSets 1:1");
            check(Mc264Adapter.resolveBlockSound(McntDefs.BLOCK_SOUND_STONE) == BlockSoundSets.STONE,
                "BLOCK_SOUND_STONE -> BlockSoundSets.STONE");
            check(Mc264Adapter.resolveBlockSound(McntDefs.BLOCK_SOUND_WOOD) == BlockSoundSets.WOOD,
                "BLOCK_SOUND_WOOD -> BlockSoundSets.WOOD");
            check(Mc264Adapter.resolveBlockSound(McntDefs.BLOCK_SOUND_GLASS) == BlockSoundSets.GLASS,
                "BLOCK_SOUND_GLASS -> BlockSoundSets.GLASS");
            boolean badResolveThrew = false;
            try {
                Mc264Adapter.resolveBlockSound(McntDefs.BLOCK_SOUND_MAX + 1);
            } catch (IllegalArgumentException expected) {
                badResolveThrew = true;
            }
            check(badResolveThrew, "resolveBlockSound rejects BLOCK_SOUND_MAX + 1");

            McntDefs.BlockDef woodBlkDef = new McntDefs.BlockDef(
                0, "ext:oak_drawer", Xxh64.hash("ext:oak_drawer"), 2.0f, 3.0f, 0, 0,
                McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
                McntDefs.BlockBase.NONE, List.of(), McntDefs.BLOCK_SOUND_WOOD);
            McntDefs.BlockDef cherryDoorDef = new McntDefs.BlockDef(
                1, "ext:cherry_door", Xxh64.hash("ext:cherry_door"), 3.0f, 3.0f, 0, 0,
                McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                McntDefs.BLOCK_SOUND_CHERRY_WOOD);
            McntDefs.BlockDef defaultWoodDoorDef = new McntDefs.BlockDef(
                2, "ext:plain_wood_door", Xxh64.hash("ext:plain_wood_door"), 3.0f, 3.0f, 0, 0,
                McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                McntDefs.BLOCK_SOUND_STONE);
            Mc264RegistrySwap.AppendResult appSounds = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { woodBlkDef, cherryDoorDef, defaultWoodDoorDef },
                    null, null, null, null, null, false),
                List.of(), null, reloadableLookup);
            check(appSounds.ok() && appSounds.addedBlocks() == 3,
                "BlockSound blocks append succeeded: " + appSounds.reason());
            check(waystoneBlk.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.STONE)),
                "default block keeps BlockSoundSets.STONE");
            check(BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:oak_drawer"))
                    .defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.WOOD)),
                "rebased wood block uses BlockSoundSets.WOOD");
            check(BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:cherry_door"))
                    .defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.CHERRY_WOOD)),
                "door with explicit sound uses CHERRY_WOOD");
            check(BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:plain_wood_door"))
                    .defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.WOOD)),
                "wood-like door with default sound keeps BlockSetType.DEFAULT_WOOD sound");

            // 9d2b. Wood BlockSound -> BlockSetType / WoodType (#1048).
            {
                var bstCherry = net.minecraft.world.level.block.state.properties.BlockSetType.CHERRY;
                var bstBamboo = net.minecraft.world.level.block.state.properties.BlockSetType.BAMBOO;
                var bstCrimson = net.minecraft.world.level.block.state.properties.BlockSetType.CRIMSON;
                var bstWarped = net.minecraft.world.level.block.state.properties.BlockSetType.WARPED;
                var bstWood = net.minecraft.world.level.block.state.properties.BlockSetType.DEFAULT_WOOD;
                var bstStone = net.minecraft.world.level.block.state.properties.BlockSetType.STONE;
                var bstIron = net.minecraft.world.level.block.state.properties.BlockSetType.IRON;
                var wtOak = net.minecraft.world.level.block.state.properties.WoodType.OAK;
                var wtCherry = net.minecraft.world.level.block.state.properties.WoodType.CHERRY;
                var wtBamboo = net.minecraft.world.level.block.state.properties.WoodType.BAMBOO;
                var wtCrimson = net.minecraft.world.level.block.state.properties.WoodType.CRIMSON;
                var wtWarped = net.minecraft.world.level.block.state.properties.WoodType.WARPED;

                check(bstCrimson.equals(bstWarped),
                    "i1048 26.4.1 BlockSetType.CRIMSON and WARPED share identical flags and SoundEvents");
                check(wtCrimson.fenceGateOpen() == wtWarped.fenceGateOpen()
                        && wtCrimson.fenceGateClose() == wtWarped.fenceGateClose(),
                    "i1048 26.4.1 WoodType.CRIMSON and WARPED share identical fence gate SoundEvents");

                McntDefs.BlockExtras ironExtras = new McntDefs.BlockExtras(
                    McntDefs.MBLX_BLOCK_SET_IRON, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "", 0);

                // Direct mapping checks, including non-wood, pickaxe tier, and MBLX_BLOCK_SET_IRON precedence.
                int[][] woodCases = {
                    { McntDefs.BLOCK_SOUND_CHERRY_WOOD, 0 },
                    { McntDefs.BLOCK_SOUND_BAMBOO_WOOD, 1 },
                    { McntDefs.BLOCK_SOUND_BAMBOO, 1 },
                    { McntDefs.BLOCK_SOUND_NETHER_WOOD, 2 },
                    { McntDefs.BLOCK_SOUND_WOOD, 3 },
                    { McntDefs.BLOCK_SOUND_STONE, 3 },
                    { McntDefs.BLOCK_SOUND_GLASS, 3 },
                    { McntDefs.BLOCK_SOUND_STEM, 3 },
                    { McntDefs.BLOCK_SOUND_COPPER, 3 },
                    { McntDefs.BLOCK_SOUND_IRON, 3 },
                };
                net.minecraft.world.level.block.state.properties.BlockSetType[] wantBst =
                    { bstCherry, bstBamboo, bstCrimson, bstWood };
                net.minecraft.world.level.block.state.properties.WoodType[] wantWt =
                    { wtCherry, wtBamboo, wtCrimson, wtOak };
                for (int[] wc : woodCases) {
                    McntDefs.BlockDef d = new McntDefs.BlockDef(
                        0, "ext:i1048_probe", Xxh64.hash("ext:i1048_probe"), 2.0f, 3.0f, 0, 0,
                        McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TRAPDOOR, 0, ""), List.of(), wc[0]);
                    check(MarrowBlockBases.blockSetTypeFor(d) == wantBst[wc[1]],
                        "i1048 blockSetTypeFor wood sound " + wc[0]);
                    check(MarrowBlockBases.woodTypeFor(d) == wantWt[wc[1]],
                        "i1048 woodTypeFor sound " + wc[0]);
                }

                McntDefs.BlockDef ironFlagCherry = new McntDefs.BlockDef(
                    0, "ext:i1048_iron_flag", Xxh64.hash("ext:i1048_iron_flag"), 3.0f, 3.0f, 0, 0,
                    McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TRAPDOOR, 0, ""), List.of(),
                    McntDefs.BLOCK_SOUND_CHERRY_WOOD, ironExtras);
                check(MarrowBlockBases.blockSetTypeFor(ironFlagCherry) == bstIron,
                    "i1048 MBLX_BLOCK_SET_IRON overrides wood BlockSound");

                McntDefs.BlockDef pickTier1Cherry = new McntDefs.BlockDef(
                    0, "ext:i1048_pick1", Xxh64.hash("ext:i1048_pick1"), 3.0f, 3.0f, 0, 1,
                    McntDefs.RENDER_CUTOUT, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                    McntDefs.BLOCK_SOUND_CHERRY_WOOD);
                McntDefs.BlockDef pickTier2CherryDoor = new McntDefs.BlockDef(
                    0, "ext:i1048_pick2_door", Xxh64.hash("ext:i1048_pick2_door"), 5.0f, 5.0f, 0, 2,
                    McntDefs.RENDER_CUTOUT, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                    McntDefs.BLOCK_SOUND_CHERRY_WOOD);
                McntDefs.BlockDef pickTier2CherryPlate = new McntDefs.BlockDef(
                    0, "ext:i1048_pick2_plate", Xxh64.hash("ext:i1048_pick2_plate"), 0.5f, 0.5f, 0, 2,
                    McntDefs.RENDER_SOLID, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_PRESSURE_PLATE, 0, ""), List.of(),
                    McntDefs.BLOCK_SOUND_CHERRY_WOOD);
                McntDefs.BlockDef axeAndPickCherry = new McntDefs.BlockDef(
                    0, "ext:i1048_axepick", Xxh64.hash("ext:i1048_axepick"), 3.0f, 3.0f, 0, 0,
                    McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE | McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TRAPDOOR, 0, ""), List.of(),
                    McntDefs.BLOCK_SOUND_CHERRY_WOOD);
                McntDefs.BlockDef noToolCherry = new McntDefs.BlockDef(
                    0, "ext:i1048_notool", Xxh64.hash("ext:i1048_notool"), 0.5f, 0.5f, 0, 0,
                    McntDefs.RENDER_SOLID, 0, 0, 0, 0, 0, 0,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BUTTON, 0, ""), List.of(),
                    McntDefs.BLOCK_SOUND_CHERRY_WOOD);
                McntDefs.BlockDef pickTier1Copper = new McntDefs.BlockDef(
                    0, "ext:i1048_copper", Xxh64.hash("ext:i1048_copper"), 3.0f, 6.0f, 0, 1,
                    McntDefs.RENDER_CUTOUT, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                    McntDefs.BLOCK_SOUND_COPPER);
                McntDefs.BlockDef pickTier1Iron = new McntDefs.BlockDef(
                    0, "ext:i1048_iron1", Xxh64.hash("ext:i1048_iron1"), 3.0f, 6.0f, 0, 1,
                    McntDefs.RENDER_CUTOUT, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                    McntDefs.BLOCK_SOUND_IRON);
                check(MarrowBlockBases.blockSetTypeFor(pickTier1Cherry) == bstStone,
                    "i1048 TOOL_PICKAXE tier 1 keeps STONE even with CHERRY_WOOD sound");
                check(MarrowBlockBases.blockSetTypeFor(pickTier2CherryDoor) == bstIron,
                    "i1048 TOOL_PICKAXE tier 2 door keeps IRON (canOpenByHand=false)");
                check(MarrowBlockBases.blockSetTypeFor(pickTier2CherryPlate) == bstStone,
                    "i1048 TOOL_PICKAXE tier 2 plate keeps STONE");
                check(MarrowBlockBases.blockSetTypeFor(axeAndPickCherry) == bstStone,
                    "i1048 TOOL_AXE|TOOL_PICKAXE is not wood-like and keeps STONE");
                check(MarrowBlockBases.blockSetTypeFor(noToolCherry) == bstStone,
                    "i1048 toolKindMask=0 keeps STONE");
                check(MarrowBlockBases.blockSetTypeFor(pickTier1Copper) == bstStone,
                    "i1048 TOOL_PICKAXE tier 1 COPPER door stays STONE");
                check(MarrowBlockBases.blockSetTypeFor(pickTier1Iron) == bstStone
                        && bstStone.canOpenByHand(),
                    "i1048 TOOL_PICKAXE tier 1 IRON sound door keeps STONE and canOpenByHand");

                // End-to-end appendContent checks across door, trapdoor, button, pressure plate, and fence gate.
                var cherryDoorBlk = (net.minecraft.world.level.block.DoorBlock)
                    BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:cherry_door"));
                var plainDoorBlk = (net.minecraft.world.level.block.DoorBlock)
                    BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:plain_wood_door"));
                check(cherryDoorBlk.type() == bstCherry
                        && cherryDoorBlk.type().doorOpen() == net.minecraft.sounds.SoundEvents.CHERRY_WOOD_DOOR_OPEN
                        && cherryDoorBlk.type().doorClose() == net.minecraft.sounds.SoundEvents.CHERRY_WOOD_DOOR_CLOSE,
                    "i1048 ext:cherry_door uses BlockSetType.CHERRY open/close sounds");
                check(plainDoorBlk.type() == bstWood,
                    "i1048 ext:plain_wood_door keeps BlockSetType.DEFAULT_WOOD");

                McntDefs.BlockDef[] setDefs = {
                    new McntDefs.BlockDef(0, "ext:i1048_bamboo_wood_door", Xxh64.hash("ext:i1048_bamboo_wood_door"),
                        3.0f, 3.0f, 0, 0, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_BAMBOO_WOOD),
                    new McntDefs.BlockDef(1, "ext:i1048_glass_wood_door", Xxh64.hash("ext:i1048_glass_wood_door"),
                        3.0f, 3.0f, 0, 0, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_GLASS),
                    new McntDefs.BlockDef(2, "ext:i1048_cherry_trapdoor", Xxh64.hash("ext:i1048_cherry_trapdoor"),
                        3.0f, 3.0f, 0, 0, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TRAPDOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_CHERRY_WOOD),
                    new McntDefs.BlockDef(3, "ext:i1048_bamboo_trapdoor", Xxh64.hash("ext:i1048_bamboo_trapdoor"),
                        3.0f, 3.0f, 0, 0, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TRAPDOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_BAMBOO),
                    new McntDefs.BlockDef(4, "ext:i1048_nether_trapdoor", Xxh64.hash("ext:i1048_nether_trapdoor"),
                        3.0f, 3.0f, 0, 0, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TRAPDOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_NETHER_WOOD),
                    new McntDefs.BlockDef(5, "ext:i1048_cherry_button", Xxh64.hash("ext:i1048_cherry_button"),
                        0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BUTTON, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_CHERRY_WOOD),
                    new McntDefs.BlockDef(6, "ext:i1048_bamboo_button", Xxh64.hash("ext:i1048_bamboo_button"),
                        0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BUTTON, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_BAMBOO_WOOD),
                    new McntDefs.BlockDef(7, "ext:i1048_nether_button", Xxh64.hash("ext:i1048_nether_button"),
                        0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BUTTON, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_NETHER_WOOD),
                    new McntDefs.BlockDef(8, "ext:i1048_iron_cherry_button", Xxh64.hash("ext:i1048_iron_cherry_button"),
                        0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BUTTON, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_CHERRY_WOOD, ironExtras),
                    new McntDefs.BlockDef(9, "ext:i1048_stone_button", Xxh64.hash("ext:i1048_stone_button"),
                        0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BUTTON, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_STONE),
                    new McntDefs.BlockDef(10, "ext:i1048_nether_plate", Xxh64.hash("ext:i1048_nether_plate"),
                        0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_PRESSURE_PLATE, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_NETHER_WOOD),
                    new McntDefs.BlockDef(11, "ext:i1048_cherry_gate", Xxh64.hash("ext:i1048_cherry_gate"),
                        2.0f, 3.0f, 0, 0, McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_FENCE_GATE, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_CHERRY_WOOD),
                    new McntDefs.BlockDef(12, "ext:i1048_bamboo_gate", Xxh64.hash("ext:i1048_bamboo_gate"),
                        2.0f, 3.0f, 0, 0, McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_FENCE_GATE, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_BAMBOO),
                    new McntDefs.BlockDef(13, "ext:i1048_nether_gate", Xxh64.hash("ext:i1048_nether_gate"),
                        2.0f, 3.0f, 0, 0, McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_FENCE_GATE, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_NETHER_WOOD),
                    new McntDefs.BlockDef(14, "ext:i1048_plain_gate", Xxh64.hash("ext:i1048_plain_gate"),
                        2.0f, 3.0f, 0, 0, McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_FENCE_GATE, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_STONE),
                };
                Mc264RegistrySwap.AppendResult appI1048 = Mc264ClientRegistrySwap.appendContent(
                    adapter,
                    new Mc264RegistrySwap.SlotContent(setDefs, null, null, null, null, null, false),
                    List.of(), null, reloadableLookup);
                check(appI1048.ok() && appI1048.addedBlocks() == setDefs.length,
                    "i1048 wood-set blocks append succeeded: " + appI1048.reason());

                java.lang.reflect.Field tdType =
                    net.minecraft.world.level.block.TrapDoorBlock.class.getDeclaredField("type");
                tdType.setAccessible(true);
                java.lang.reflect.Field btnType =
                    net.minecraft.world.level.block.ButtonBlock.class.getDeclaredField("type");
                btnType.setAccessible(true);
                java.lang.reflect.Field btnTicks =
                    net.minecraft.world.level.block.ButtonBlock.class.getDeclaredField("ticksToStayPressed");
                btnTicks.setAccessible(true);
                java.lang.reflect.Field plateType =
                    net.minecraft.world.level.block.BasePressurePlateBlock.class.getDeclaredField("type");
                plateType.setAccessible(true);
                java.lang.reflect.Field gateType =
                    net.minecraft.world.level.block.FenceGateBlock.class.getDeclaredField("type");
                gateType.setAccessible(true);

                var bambooDoor = (net.minecraft.world.level.block.DoorBlock)
                    BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_bamboo_wood_door"));
                var glassDoor = (net.minecraft.world.level.block.DoorBlock)
                    BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_glass_wood_door"));
                check(bambooDoor.type() == bstBamboo
                        && bambooDoor.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.BAMBOO_WOOD)),
                    "i1048 bamboo_wood door uses BlockSetType.BAMBOO and BAMBOO_WOOD");
                check(glassDoor.type() == bstWood
                        && glassDoor.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.GLASS)),
                    "i1048 explicit non-wood sound still overrides BlockSetType.DEFAULT_WOOD break/place sound");

                Block cherryTd = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_cherry_trapdoor"));
                Block bambooTd = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_bamboo_trapdoor"));
                Block netherTd = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_nether_trapdoor"));
                check(tdType.get(cherryTd) == bstCherry
                        && bstCherry.trapdoorOpen() == net.minecraft.sounds.SoundEvents.CHERRY_WOOD_TRAPDOOR_OPEN
                        && cherryTd.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.CHERRY_WOOD)),
                    "i1048 cherry trapdoor uses BlockSetType.CHERRY");
                check(tdType.get(bambooTd) == bstBamboo
                        && bstBamboo.trapdoorOpen() == net.minecraft.sounds.SoundEvents.BAMBOO_WOOD_TRAPDOOR_OPEN
                        && bambooTd.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.BAMBOO)),
                    "i1048 BAMBOO trapdoor uses BlockSetType.BAMBOO while keeping BAMBOO break/place sound");
                check(tdType.get(netherTd) == bstCrimson
                        && bstCrimson.trapdoorOpen() == net.minecraft.sounds.SoundEvents.NETHER_WOOD_TRAPDOOR_OPEN
                        && netherTd.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.NETHER_WOOD)),
                    "i1048 nether trapdoor uses BlockSetType.CRIMSON");

                Block cherryBtn = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_cherry_button"));
                Block bambooBtn = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_bamboo_button"));
                Block netherBtn = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_nether_button"));
                Block ironCherryBtn = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_iron_cherry_button"));
                Block stoneBtn = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_stone_button"));
                check(btnType.get(cherryBtn) == bstCherry, "i1048 cherry button uses BlockSetType.CHERRY");
                checkEq(30, btnTicks.getInt(cherryBtn), "i1048 cherry button stays pressed 30 ticks");
                check(btnType.get(bambooBtn) == bstBamboo, "i1048 bamboo button uses BlockSetType.BAMBOO");
                checkEq(30, btnTicks.getInt(bambooBtn), "i1048 bamboo button stays pressed 30 ticks");
                check(btnType.get(netherBtn) == bstCrimson, "i1048 nether button uses BlockSetType.CRIMSON");
                checkEq(30, btnTicks.getInt(netherBtn), "i1048 nether button stays pressed 30 ticks");
                check(btnType.get(ironCherryBtn) == bstIron, "i1048 MBLX_BLOCK_SET_IRON button uses IRON");
                checkEq(20, btnTicks.getInt(ironCherryBtn), "i1048 MBLX_BLOCK_SET_IRON button stays pressed 20 ticks");
                check(btnType.get(stoneBtn) == bstStone, "i1048 stone button uses STONE");
                checkEq(20, btnTicks.getInt(stoneBtn), "i1048 stone button stays pressed 20 ticks");

                Block netherPlate = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_nether_plate"));
                check(plateType.get(netherPlate) == bstCrimson
                        && bstCrimson.pressurePlateClickOn()
                            == net.minecraft.sounds.SoundEvents.NETHER_WOOD_PRESSURE_PLATE_CLICK_ON
                        && netherPlate.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.NETHER_WOOD)),
                    "i1048 nether pressure plate uses BlockSetType.CRIMSON");

                Block cherryGate = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_cherry_gate"));
                Block bambooGate = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_bamboo_gate"));
                Block netherGate = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_nether_gate"));
                Block plainGate = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1048_plain_gate"));
                check(gateType.get(cherryGate) == wtCherry
                        && wtCherry.fenceGateOpen() == net.minecraft.sounds.SoundEvents.CHERRY_WOOD_FENCE_GATE_OPEN
                        && cherryGate.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.CHERRY_WOOD)),
                    "i1048 cherry fence gate uses WoodType.CHERRY");
                check(gateType.get(bambooGate) == wtBamboo
                        && wtBamboo.fenceGateOpen() == net.minecraft.sounds.SoundEvents.BAMBOO_WOOD_FENCE_GATE_OPEN
                        && bambooGate.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.BAMBOO)),
                    "i1048 BAMBOO fence gate uses WoodType.BAMBOO while keeping BAMBOO break/place sound");
                check(gateType.get(netherGate) == wtCrimson
                        && wtCrimson.fenceGateOpen() == net.minecraft.sounds.SoundEvents.NETHER_WOOD_FENCE_GATE_OPEN
                        && netherGate.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.NETHER_WOOD)),
                    "i1048 nether fence gate uses WoodType.CRIMSON");
                check(gateType.get(plainGate) == wtOak
                        && plainGate.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.WOOD)),
                    "i1048 default-sound fence gate keeps WoodType.OAK and WOOD sound");

                // 9d1b. BLOCK_OPENS_BY_HAND (#1104): vanilla and MarrowBlockBases doors, trapdoors, and fence gates.
                McntDefs.BlockDef[] openDefs = {
                    new McntDefs.BlockDef(0, "ext:i1104_iron_flag_door", Xxh64.hash("ext:i1104_iron_flag_door"),
                        3.0f, 3.0f, 0, 0, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_CHERRY_WOOD, ironExtras),
                    new McntDefs.BlockDef(1, "ext:i1104_iron_flag_trapdoor", Xxh64.hash("ext:i1104_iron_flag_trapdoor"),
                        3.0f, 3.0f, 0, 0, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TRAPDOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_CHERRY_WOOD, ironExtras),
                    new McntDefs.BlockDef(2, "ext:i1104_tier2_door", Xxh64.hash("ext:i1104_tier2_door"),
                        5.0f, 5.0f, 0, 2, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_IRON),
                    new McntDefs.BlockDef(3, "ext:i1104_tier2_trapdoor", Xxh64.hash("ext:i1104_tier2_trapdoor"),
                        5.0f, 5.0f, 0, 2, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TRAPDOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_IRON),
                    new McntDefs.BlockDef(4, "ext:i1104_tier1_door", Xxh64.hash("ext:i1104_tier1_door"),
                        3.0f, 6.0f, 0, 1, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_STONE),
                    new McntDefs.BlockDef(5, "ext:i1104_tier1_trapdoor", Xxh64.hash("ext:i1104_tier1_trapdoor"),
                        3.0f, 6.0f, 0, 1, McntDefs.RENDER_CUTOUT, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TRAPDOOR, 0, ""), List.of(),
                        McntDefs.BLOCK_SOUND_STONE),
                };
                Mc264RegistrySwap.AppendResult appI1104 = Mc264ClientRegistrySwap.appendContent(
                    adapter,
                    new Mc264RegistrySwap.SlotContent(openDefs, null, null, null, null, null, false),
                    List.of(), null, reloadableLookup);
                check(appI1104.ok() && appI1104.addedBlocks() == openDefs.length,
                    "i1104 door/trapdoor blocks append succeeded: " + appI1104.reason());

                Block ironFlagDoor = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1104_iron_flag_door"));
                Block ironFlagTd = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1104_iron_flag_trapdoor"));
                Block tier2Door = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1104_tier2_door"));
                Block tier2Td = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1104_tier2_trapdoor"));
                Block tier1Door = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1104_tier1_door"));
                Block tier1Td = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:i1104_tier1_trapdoor"));

                Block copperTd = Blocks.COPPER_TRAPDOOR.asList().getFirst();
                check(Blocks.OAK_TRAPDOOR instanceof TrapDoorAccess
                        && Blocks.IRON_TRAPDOOR instanceof TrapDoorAccess
                        && copperTd instanceof TrapDoorAccess
                        && cherryTd instanceof TrapDoorAccess
                        && ironFlagTd instanceof TrapDoorAccess,
                    "i1104 TrapDoorAccess is woven onto vanilla and MarrowTrapDoorBlock");
                check(((TrapDoorAccess) Blocks.OAK_TRAPDOOR).marrow$getType() == bstWood
                        && ((TrapDoorAccess) Blocks.IRON_TRAPDOOR).marrow$getType() == bstIron
                        && ((TrapDoorAccess) copperTd).marrow$getType()
                            == net.minecraft.world.level.block.state.properties.BlockSetType.COPPER
                        && ((TrapDoorAccess) cherryTd).marrow$getType() == bstCherry
                        && ((TrapDoorAccess) ironFlagTd).marrow$getType() == bstIron,
                    "i1104 TrapDoorAccess.marrow$getType returns exact BlockSetType");

                int openBit = com.marrow.hostcore.BlockFactsCodec.BLOCK_OPENS_BY_HAND;
                check(openBit == (1 << 28) && (openBit & 0x0FFF_FFFF) == 0,
                    "i1104 BLOCK_OPENS_BY_HAND is bit 28 and disjoint from bits 0..27");
                byte[] openMbf1 = Mc264BlockFacts.buildMbf1(
                    Map.of(0, ironFlagDoor, 1, cherryTd, 2, ironFlagTd, 3, cherryGate), false);
                check(openMbf1 != null, "i1104 buildMbf1 succeeded");
                ByteBuffer openBuf = ByteBuffer.wrap(openMbf1).order(ByteOrder.LITTLE_ENDIAN);
                int hdrBytes = com.marrow.hostcore.BlockFactsCodec.MBF1_HEADER_BYTES;
                java.util.function.Predicate<Block> mbfOpens = blk -> {
                    int sid = Block.BLOCK_STATE_REGISTRY.getId(blk.defaultBlockState());
                    return (openBuf.getInt(hdrBytes + sid * 16) & openBit) != 0;
                };

                List<Block> wantOpenList = new ArrayList<>(List.of(
                    Blocks.OAK_DOOR, Blocks.OAK_TRAPDOOR, Blocks.OAK_FENCE_GATE,
                    cherryDoorBlk, plainDoorBlk, bambooDoor, cherryTd, bambooTd, netherTd,
                    tier1Door, tier1Td, cherryGate, plainGate
                ));
                wantOpenList.addAll(Blocks.COPPER_DOOR.asList());
                wantOpenList.addAll(Blocks.COPPER_TRAPDOOR.asList());
                for (Block wantOpen : wantOpenList) {
                    check(mbfOpens.test(wantOpen),
                        "i1104 BLOCK_OPENS_BY_HAND set for " + BuiltInRegistries.BLOCK.getKey(wantOpen));
                }
                for (Block wantClosed : List.of(
                    Blocks.IRON_DOOR, Blocks.IRON_TRAPDOOR, Blocks.STONE, Blocks.OAK_BUTTON, Blocks.OAK_FENCE,
                    ironFlagDoor, ironFlagTd, tier2Door, tier2Td, cherryBtn, ironCherryBtn, netherPlate
                )) {
                    check(!mbfOpens.test(wantClosed),
                        "i1104 BLOCK_OPENS_BY_HAND clear for " + BuiltInRegistries.BLOCK.getKey(wantClosed));
                }

                // Every state of every registered block (vanilla + mod) matches vanilla hand-open semantics.
                int checkedOpenBlocks = 0;
                int checkedRedstoneOnly = 0;
                for (Block blk : BuiltInRegistries.BLOCK) {
                    boolean expected;
                    if (blk instanceof net.minecraft.world.level.block.DoorBlock d) {
                        expected = d.type().canOpenByHand();
                        if (expected) checkedOpenBlocks++; else checkedRedstoneOnly++;
                    } else if (blk instanceof net.minecraft.world.level.block.TrapDoorBlock) {
                        expected = ((net.minecraft.world.level.block.state.properties.BlockSetType) tdType.get(blk))
                            .canOpenByHand();
                        if (expected) checkedOpenBlocks++; else checkedRedstoneOnly++;
                    } else if (blk instanceof net.minecraft.world.level.block.FenceGateBlock) {
                        expected = true;
                        checkedOpenBlocks++;
                    } else {
                        expected = false;
                    }
                    for (BlockState st : blk.getStateDefinition().getPossibleStates()) {
                        int sid = Block.BLOCK_STATE_REGISTRY.getId(st);
                        boolean actual = (openBuf.getInt(hdrBytes + sid * 16) & openBit) != 0;
                        if (actual != expected) {
                            check(false, "i1104 BLOCK_OPENS_BY_HAND mismatch for " + st + ": expected " + expected);
                        }
                    }
                }
                check(checkedOpenBlocks > 30 && checkedRedstoneOnly >= 6,
                    "i1104 scanned all doors/trapdoors/gates (open=" + checkedOpenBlocks
                        + ", redstoneOnly=" + checkedRedstoneOnly + ")");
            }

            // 9d2. MBLB BLOCK_BASE_FALLING (#994): state count, dust color, sound, push reaction, BLOCK_FALLS, compat guard.
            int sandMapCol = net.minecraft.world.level.material.MapColor.SAND.col;
            McntDefs.BlockDef fallDefaultDef = new McntDefs.BlockDef(
                0, "ext:dust", Xxh64.hash("ext:dust"), 0.4f, 0.4f, 0, 0,
                McntDefs.RENDER_SOLID, McntDefs.TOOL_SHOVEL, 0, McntDefs.BLK_OPAQUE, 0, 0,
                0xFF00_0000 | sandMapCol,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_FALLING, 0, ""), List.of(),
                McntDefs.BLOCK_SOUND_SAND);
            McntDefs.BlockDef fallColoredDef = new McntDefs.BlockDef(
                1, "ext:silt", Xxh64.hash("ext:silt"), 0.5f, 0.5f, 0, 0,
                McntDefs.RENDER_SOLID, McntDefs.TOOL_SHOVEL, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_FALLING, 0, "",
                    McntDefs.BLOCK_BASE_FALLING_DUST_COLOR_SET, 0xDBD3A0),
                List.of(), McntDefs.BLOCK_SOUND_SAND);
            McntDefs.BlockDef fallBlackDef = new McntDefs.BlockDef(
                2, "ext:ash", Xxh64.hash("ext:ash"), 0.6f, 0.6f, 0, 0,
                McntDefs.RENDER_SOLID, McntDefs.TOOL_SHOVEL, 0, McntDefs.BLK_OPAQUE, 0, 0,
                0xFF00_0000 | sandMapCol,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_FALLING, 0, "",
                    McntDefs.BLOCK_BASE_FALLING_DUST_COLOR_SET, 0x000000),
                List.of(), McntDefs.BLOCK_SOUND_GRAVEL);
            checkEq(1, Mc264RegistrySwap.expectedStateCount(fallDefaultDef), "falling expectedStateCount == 1");
            Mc264RegistrySwap.AppendResult appFall = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { fallDefaultDef, fallColoredDef, fallBlackDef },
                    null, null, null, null, null, false),
                List.of(), null, reloadableLookup);
            check(appFall.ok() && appFall.addedBlocks() == 3 && appFall.addedBlockStates() == 3,
                "falling blocks append succeeded with 3 states: " + appFall.reason());
            Block dustBlk = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:dust"));
            Block siltBlk = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:silt"));
            Block ashBlk = BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:ash"));
            check(dustBlk instanceof MarrowBlockBases.MarrowFallingBlock
                    && dustBlk instanceof net.minecraft.world.level.block.ColoredFallingBlock
                    && dustBlk instanceof net.minecraft.world.level.block.FallingBlock
                    && dustBlk instanceof net.minecraft.world.level.block.Fallable
                    && dustBlk instanceof MarrowBlockBases.MarrowBlockRef,
                "ext:dust extends ColoredFallingBlock/FallingBlock/Fallable and implements MarrowBlockRef");
            checkEq(sandMapCol,
                ((net.minecraft.world.level.block.FallingBlock) dustBlk)
                    .getDustColor(dustBlk.defaultBlockState(), EmptyBlockGetter.INSTANCE, BlockPos.ZERO),
                "default falling dust color uses resolved MapColor.col");
            checkEq(0xFFDBD3A0,
                ((net.minecraft.world.level.block.FallingBlock) siltBlk)
                    .getDustColor(siltBlk.defaultBlockState(), EmptyBlockGetter.INSTANCE, BlockPos.ZERO),
                "explicit falling dust color stored as opaque ARGB ColorRGBA");
            checkEq(0xFF000000,
                ((net.minecraft.world.level.block.FallingBlock) ashBlk)
                    .getDustColor(ashBlk.defaultBlockState(), EmptyBlockGetter.INSTANCE, BlockPos.ZERO),
                "explicit black falling dust color overrides non-black MapColor");
            check(dustBlk.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.SAND))
                    && ashBlk.defaultBlockState().getSounds().equals(Optional.of(BlockSoundSets.GRAVEL)),
                "falling blocks preserve explicit BlockSound");
            check(dustBlk.defaultBlockState().getPistonPushReaction()
                    == Blocks.GRAVEL.defaultBlockState().getPistonPushReaction(),
                "falling block keeps vanilla gravel piston push reaction");
            byte[] fallMbf1 = Mc264BlockFacts.buildMbf1(Map.of(), false);
            int dustSid = Block.BLOCK_STATE_REGISTRY.getId(dustBlk.defaultBlockState());
            int drawerSid = Block.BLOCK_STATE_REGISTRY.getId(
                BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:oak_drawer")).defaultBlockState());
            ByteBuffer mbfBuf = ByteBuffer.wrap(fallMbf1).order(ByteOrder.LITTLE_ENDIAN);
            int dustFlags = mbfBuf.getInt(com.marrow.hostcore.BlockFactsCodec.MBF1_HEADER_BYTES + dustSid * 16);
            int drawerFlags = mbfBuf.getInt(com.marrow.hostcore.BlockFactsCodec.MBF1_HEADER_BYTES + drawerSid * 16);
            check((dustFlags & com.marrow.hostcore.BlockFactsCodec.BLOCK_FALLS) != 0,
                "Mc264BlockFacts reports BLOCK_FALLS for MarrowFallingBlock");
            check((drawerFlags & com.marrow.hostcore.BlockFactsCodec.BLOCK_FALLS) == 0,
                "Mc264BlockFacts does not report BLOCK_FALLS for plain MarrowBlock");
            McntDefs.BlockDef fallToPlain = new McntDefs.BlockDef(
                0, "ext:dust", Xxh64.hash("ext:dust"), 0.4f, 0.4f, 0, 0,
                McntDefs.RENDER_SOLID, McntDefs.TOOL_SHOVEL, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
                McntDefs.BlockBase.NONE);
            Mc264RegistrySwap.AppendResult failFallChange = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { fallToPlain }, null, null, null, null, null, false),
                List.of(), null, reloadableLookup);
            check(!failFallChange.ok() && failFallChange.needsRestart(),
                "changing BLOCK_BASE_FALLING to NONE fails closed with needsRestart=true");

            // 9d3. MBLB BLOCK_BASE_CHEST & BLOCK_BASE_SHULKER_BOX (#1095): state counts, joining, shapes,
            //      BlockEntityType.isValid, lid event animation, item nesting, sprites, and compat guard.
            McntDefs.BlockDef singleChestDef = new McntDefs.BlockDef(
                0, "ext:iron_chest", Xxh64.hash("ext:iron_chest"), 3.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, McntDefs.TOOL_PICKAXE, 1, McntDefs.BLK_REQUIRES_TOOL, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_CHEST, 0, ""), List.of(),
                McntDefs.BLOCK_SOUND_METAL);
            McntDefs.BlockDef doubleChestADef = new McntDefs.BlockDef(
                1, "ext:spruce_chest", Xxh64.hash("ext:spruce_chest"), 2.5f, 2.5f, 0, 0,
                McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_CHEST, 0, "", McntDefs.BLOCK_BASE_CHEST_DOUBLE),
                List.of(), McntDefs.BLOCK_SOUND_WOOD);
            McntDefs.BlockDef doubleChestBDef = new McntDefs.BlockDef(
                2, "ext:birch_chest", Xxh64.hash("ext:birch_chest"), 2.5f, 2.5f, 0, 0,
                McntDefs.RENDER_SOLID, McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_CHEST, 0, "", McntDefs.BLOCK_BASE_CHEST_DOUBLE),
                List.of(), McntDefs.BLOCK_SOUND_WOOD);
            McntDefs.BlockDef shulkerDef = new McntDefs.BlockDef(
                3, "ext:iron_shulker", Xxh64.hash("ext:iron_shulker"), 2.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, McntDefs.TOOL_PICKAXE, 0, 0, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SHULKER_BOX, 0, ""), List.of(),
                McntDefs.BLOCK_SOUND_METAL);
            checkEq(24, Mc264RegistrySwap.expectedStateCount(singleChestDef), "single chest expectedStateCount == 24");
            checkEq(24, Mc264RegistrySwap.expectedStateCount(doubleChestADef), "double chest expectedStateCount == 24");
            checkEq(6, Mc264RegistrySwap.expectedStateCount(shulkerDef), "shulker box expectedStateCount == 6");
            ItemDef88[] csItems = Mc264RegistrySwap.parseMcnt(
                new McntBuilder()
                    .blockItem("ext:iron_chest", 0, McntDefs.CREATIVE_TAB_HIDDEN)
                    .blockItem("ext:iron_shulker", 3, McntDefs.CREATIVE_TAB_HIDDEN)
                    .build()).items();
            Mc264RegistrySwap.AppendResult appCs = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { singleChestDef, doubleChestADef, doubleChestBDef, shulkerDef },
                    csItems, null, null, null, null, false),
                List.of(), null, reloadableLookup);
            check(appCs.ok() && appCs.addedBlocks() == 4 && appCs.addedBlockStates() == 78 && appCs.addedItems() == 2,
                "chest/shulker blocks + items append succeeded with 78 states: " + appCs.reason());

            MarrowBlockBases.MarrowChestBlock ironChest =
                (MarrowBlockBases.MarrowChestBlock) BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:iron_chest"));
            MarrowBlockBases.MarrowChestBlock spruceChest =
                (MarrowBlockBases.MarrowChestBlock) BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:spruce_chest"));
            MarrowBlockBases.MarrowChestBlock birchChest =
                (MarrowBlockBases.MarrowChestBlock) BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:birch_chest"));
            MarrowBlockBases.MarrowShulkerBoxBlock ironShulker =
                (MarrowBlockBases.MarrowShulkerBoxBlock) BuiltInRegistries.BLOCK.getValue(Identifier.parse("ext:iron_shulker"));

            // Double-chest joining: only double-enabled, only exact same Block, never vanilla or another mod chest.
            check(!ironChest.allowsDouble() && !ironChest.chestCanConnectTo(ironChest.defaultBlockState()),
                "single-only chest never connects to itself");
            check(spruceChest.allowsDouble() && spruceChest.chestCanConnectTo(spruceChest.defaultBlockState()),
                "double chest connects to exact same Block");
            check(!spruceChest.chestCanConnectTo(birchChest.defaultBlockState())
                    && !spruceChest.chestCanConnectTo(ironChest.defaultBlockState())
                    && !spruceChest.chestCanConnectTo(Blocks.CHEST.defaultBlockState())
                    && !((net.minecraft.world.level.block.ChestBlock) Blocks.CHEST)
                        .chestCanConnectTo(spruceChest.defaultBlockState()),
                "double chest never connects to different mod chest or vanilla oak chest");
            // 14x14x14 single chest voxel shape matches vanilla ChestBlock.
            check(ironChest.defaultBlockState().getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).bounds()
                    .equals(Blocks.CHEST.defaultBlockState().getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).bounds()),
                "MarrowChestBlock single shape matches vanilla 14x14x14 ChestBlock");
            check(ironShulker.defaultBlockState().getValue(net.minecraft.world.level.block.ShulkerBoxBlock.FACING)
                    == net.minecraft.core.Direction.UP
                    && ironShulker.getStateDefinition().getPossibleStates().size() == 6
                    && ironShulker.defaultBlockState().getPistonPushReaction()
                        == Blocks.SHULKER_BOX.defaultBlockState().getPistonPushReaction(),
                "MarrowShulkerBoxBlock has 6-way facing and vanilla POPPED push reaction");

            // BlockEntityType.isValid filter accepts Marrow chests/shulkers only on their matching vanilla BE type.
            check(Mc264CraftBlockOps.filterBlockEntityValid(false,
                    net.minecraft.world.level.block.entity.BlockEntityTypes.CHEST, ironChest.defaultBlockState())
                && Mc264CraftBlockOps.filterBlockEntityValid(false,
                    net.minecraft.world.level.block.entity.BlockEntityTypes.CHEST, spruceChest.defaultBlockState())
                && !Mc264CraftBlockOps.filterBlockEntityValid(false,
                    net.minecraft.world.level.block.entity.BlockEntityTypes.CHEST, ironShulker.defaultBlockState())
                && Mc264CraftBlockOps.filterBlockEntityValid(false,
                    net.minecraft.world.level.block.entity.BlockEntityTypes.SHULKER_BOX, ironShulker.defaultBlockState())
                && !Mc264CraftBlockOps.filterBlockEntityValid(false,
                    net.minecraft.world.level.block.entity.BlockEntityTypes.SHULKER_BOX, ironChest.defaultBlockState()),
                "filterBlockEntityValid routes CHEST and SHULKER_BOX strictly");

            // Lid animation via vanilla triggerEvent(1, open ? 1 : 0) and HC_BLOCK_LID_SET wire validation.
            net.minecraft.world.level.block.entity.ChestBlockEntity cbe =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState());
            check(Mc264BlockExtras.supportsBlockLid(cbe), "supportsBlockLid accepts ChestBlockEntity");
            check(cbe.triggerEvent(1, 1), "ChestBlockEntity accepts lid open event 1");
            net.minecraft.world.level.block.entity.ChestBlockEntity.lidAnimateTick(null, BlockPos.ZERO, Blocks.CHEST.defaultBlockState(), cbe);
            check(cbe.getOpenNess(1.0f) > 0.0f, "ChestLidController interpolates open after lidAnimateTick");
            check(cbe.triggerEvent(1, 0), "ChestBlockEntity accepts lid close event 0");
            net.minecraft.world.level.block.entity.ChestBlockEntity.lidAnimateTick(null, BlockPos.ZERO, Blocks.CHEST.defaultBlockState(), cbe);
            check(cbe.getOpenNess(1.0f) == 0.0f, "ChestLidController closes back to 0");
            net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity sbe =
                new net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity(null, BlockPos.ZERO, Blocks.SHULKER_BOX.defaultBlockState());
            check(Mc264BlockExtras.supportsBlockLid(sbe) && !Mc264BlockExtras.supportsBlockLid(null),
                "supportsBlockLid accepts ShulkerBoxBlockEntity and rejects null");
            check(sbe.triggerEvent(1, 1)
                    && sbe.getAnimationStatus() == net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity.AnimationStatus.OPENING,
                "ShulkerBoxBlockEntity enters OPENING on event (1, 1)");
            check(sbe.triggerEvent(1, 0)
                    && sbe.getAnimationStatus() == net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity.AnimationStatus.CLOSING,
                "ShulkerBoxBlockEntity enters CLOSING on event (1, 0)");

            byte[] lidOut = new byte[1];
            byte[] lidReq = new byte[com.marrow.hostcore.HostCallCodec.BLOCK_LID_SET_REQ_WIRE_BYTES];
            lidReq[16] = 1;
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockExtras.handleHostCall(null, com.marrow.hostcore.HostCallCodec.HC_BLOCK_LID_SET, new byte[16], 16, lidOut, 1),
                "HC_BLOCK_LID_SET rejects 16 B request");
            byte[] badLidReq = lidReq.clone();
            badLidReq[16] = 2;
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264BlockExtras.handleHostCall(null, com.marrow.hostcore.HostCallCodec.HC_BLOCK_LID_SET, badLidReq, 17, lidOut, 1),
                "HC_BLOCK_LID_SET rejects open=2");
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264BlockExtras.handleHostCall(null, com.marrow.hostcore.HostCallCodec.HC_BLOCK_LID_SET, lidReq, 17, lidOut, 0),
                "HC_BLOCK_LID_SET rejects outCap=0");
            checkEq(1,
                Mc264BlockExtras.handleHostCall(null, com.marrow.hostcore.HostCallCodec.HC_BLOCK_LID_SET, lidReq, 17, lidOut, 1),
                "HC_BLOCK_LID_SET with null adapter returns 1 B");
            checkEq(0, lidOut[0] & 0xFF, "HC_BLOCK_LID_SET with null adapter returns false");

            // Shulker MarrowBlockItem cannot nest inside container items by default; chest can.
            Item shulkerItem = BuiltInRegistries.ITEM.getValue(Identifier.parse("ext:iron_shulker"));
            Item chestItem = BuiltInRegistries.ITEM.getValue(Identifier.parse("ext:iron_chest"));
            check(shulkerItem instanceof MarrowBlockItem && chestItem instanceof MarrowBlockItem
                    && !shulkerItem.canFitInsideContainerItems() && chestItem.canFitInsideContainerItems(),
                "MarrowShulkerBoxBlock item rejects container nesting by default while chest allows it");

            // DelegatingWorldlyContainer exposes all 27/54 slots for vanilla hopper interop.
            net.minecraft.world.WorldlyContainer wrapped27 = Mc264PublishedContainers.wrapAsWorldly(cbe);
            check(wrapped27 != null && wrapped27.getSlotsForFace(net.minecraft.core.Direction.UP).length == 27
                    && Mc264PublishedContainers.wrapAsWorldly(sbe) == sbe
                    && Mc264PublishedContainers.wrapAsWorldly(null) == null,
                "wrapAsWorldly wraps ChestBlockEntity (27 slots), passes through ShulkerBoxBlockEntity, and preserves null");

            // Client sprite mapping matches vanilla 26.4.1 chests/shulker_boxes directory atlases.
            net.minecraft.client.resources.model.sprite.SpriteId spSingle =
                Mc264ChestsClient.chestSpriteFor(spruceChest.chestTextureId(),
                    net.minecraft.world.level.block.state.properties.ChestType.SINGLE);
            net.minecraft.client.resources.model.sprite.SpriteId spLeft =
                Mc264ChestsClient.chestSpriteFor(spruceChest.chestTextureId(),
                    net.minecraft.world.level.block.state.properties.ChestType.LEFT);
            net.minecraft.client.resources.model.sprite.SpriteId spRight =
                Mc264ChestsClient.chestSpriteFor(spruceChest.chestTextureId(),
                    net.minecraft.world.level.block.state.properties.ChestType.RIGHT);
            net.minecraft.client.resources.model.sprite.SpriteId spShulker =
                Mc264ChestsClient.shulkerSpriteFor(ironShulker.shulkerTextureId());
            check(spSingle.atlasLocation().equals(net.minecraft.client.renderer.Sheets.CHEST_SHEET)
                    && spSingle.texture().equals(Identifier.parse("ext:entity/chest/spruce_chest"))
                    && spLeft.texture().equals(Identifier.parse("ext:entity/chest/spruce_chest_left"))
                    && spRight.texture().equals(Identifier.parse("ext:entity/chest/spruce_chest_right"))
                    && spShulker.atlasLocation().equals(net.minecraft.client.renderer.Sheets.SHULKER_SHEET)
                    && spShulker.texture().equals(Identifier.parse("ext:entity/shulker/iron_shulker")),
                "Mc264ChestsClient maps chest/double/shulker SpriteIds to vanilla directory atlases");

            // Compat guard: toggling chest double flag requires restart.
            McntDefs.BlockDef singleToDouble = new McntDefs.BlockDef(
                0, "ext:iron_chest", Xxh64.hash("ext:iron_chest"), 3.0f, 6.0f, 0, 0,
                McntDefs.RENDER_SOLID, McntDefs.TOOL_PICKAXE, 1, McntDefs.BLK_REQUIRES_TOOL, 0, 0, 0,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_CHEST, 0, "", McntDefs.BLOCK_BASE_CHEST_DOUBLE),
                List.of(), McntDefs.BLOCK_SOUND_METAL);
            Mc264RegistrySwap.AppendResult failDblChange = Mc264ClientRegistrySwap.appendContent(
                adapter,
                new Mc264RegistrySwap.SlotContent(
                    new McntDefs.BlockDef[] { singleToDouble }, null, null, null, null, null, false),
                List.of(), null, reloadableLookup);
            check(!failDblChange.ok() && failDblChange.needsRestart(),
                "changing BLOCK_BASE_CHEST double flag fails closed with needsRestart=true");

            // 9e. MITM item metadata parsed by parseMcnt and applied in appendContent.
            byte[] mitmPack = new McntBuilder()
                .toolItem("ext:wrench", 100, 2, 5.0f, McntDefs.CREATIVE_TAB_HIDDEN)
                .itemMeta(0, "minecraft:iron_ingot", "", "")
                .build();
            Mc264RegistrySwap.SlotContent mitmSlot = Mc264RegistrySwap.parseMcnt(mitmPack);
            check(mitmSlot.itemMeta().containsKey(0)
                    && "minecraft:iron_ingot".equals(mitmSlot.itemMeta().get(0).repairIngredient()),
                "parseMcnt decodes slot-local MITM itemMeta");
            Mc264RegistrySwap.AppendResult appMitm = Mc264ClientRegistrySwap.appendContent(
                adapter, mitmSlot, List.of(), null, reloadableLookup);
            check(appMitm.ok() && appMitm.addedItems() == 1, "MITM item append succeeded");
            Item wrench = BuiltInRegistries.ITEM.getValue(Identifier.parse("ext:wrench"));
            check(wrench.components().get(DataComponents.REPAIRABLE) != null,
                "appendContent applied slot-local MITM repairIngredient via registerItemDef");

            // 9f. MBSP header flag + fail-closed querySlotContent (bounds + unbound backend).
            byte[] mbspRaw = new McntBuilder().build();
            mbspRaw[8] |= (byte) McntDefs.MCNT_FLAG_BLOCK_STATE_PROPS;
            check(Mc264RegistrySwap.parseMcnt(mbspRaw).hasMbsp(), "parseMcnt preserves MBSP header flag");
            boolean badSlotThrew = false;
            try {
                Mc264RegistrySwap.querySlotContent(runtime, HostCoreRuntime.MAX_CLOT_SLOTS);
            } catch (IllegalArgumentException expected) {
                badSlotThrew = true;
            }
            check(badSlotThrew, "querySlotContent rejects slot >= MAX_CLOT_SLOTS (1024)");
            if (runtime.backend() == null || !runtime.backend().isBound()) {
                boolean unboundThrew = false;
                try {
                    Mc264RegistrySwap.querySlotContent(runtime, 0);
                } catch (IllegalStateException expected) {
                    unboundThrew = true;
                }
                check(unboundThrew, "querySlotContent fails closed when native backend is unbound");
            }

            // 10. vanillaCreativeTabItems: stays out of creativeTabItems and resets on fullRebuild.
            Identifier buildingBlocksId = Identifier.parse("minecraft:building_blocks");
            CreativeModeTab buildingBlocksTab = BuiltInRegistries.CREATIVE_MODE_TAB.getValue(buildingBlocksId);
            byte[] vanillaTabPack = new McntBuilder()
                .plainItem("vtab:brick", 64, 0)
                .tab("minecraft:building_blocks", "Building Blocks", 0, 0)
                .build();
            runtime.loadContentDefs(vanillaTabPack);
            Mc264ClientRegistrySwap.fullRebuild(adapter);
            applyAllPendingComponents(reloadableLookup);
            Item vtabBrick = BuiltInRegistries.ITEM.getValue(Identifier.parse("vtab:brick"));
            List<Item> vtabList = adapter.vanillaCreativeTabItemsFor(buildingBlocksId);
            check(vtabList != null && vtabList.contains(vtabBrick),
                "fullRebuild records vanilla-tab item in vanillaCreativeTabItems");
            check(!adapter.hasModCreativeTabItems(buildingBlocksTab),
                "fullRebuild does not duplicate vanilla-tab item into creativeTabItems");
            // Append a second item into the same vanilla tab.
            byte[] vanillaTabAppend = new McntBuilder()
                .plainItem("vtab:tile", 64, 0)
                .tab("minecraft:building_blocks", "Building Blocks", 0, 0)
                .build();
            Mc264RegistrySwap.AppendResult appVtab = Mc264ClientRegistrySwap.appendContent(
                adapter, Mc264RegistrySwap.parseMcnt(vanillaTabAppend), List.of(), null, reloadableLookup);
            check(appVtab.ok() && appVtab.addedTabs() == 0 && appVtab.addedItems() == 1,
                "appendContent adds item to existing vanilla tab without creating a tab");
            check(adapter.vanillaCreativeTabItemsFor(buildingBlocksId).size() == 2
                    && !adapter.hasModCreativeTabItems(buildingBlocksTab),
                "appendContent keeps vanilla-tab items strictly in vanillaCreativeTabItems");
            // Full rebuild back to vanilla clears vanillaCreativeTabItems.
            runtime.clearContentDefs();
            Mc264ClientRegistrySwap.fullRebuild(adapter);
            check(adapter.vanillaCreativeTabItemsFor(buildingBlocksId) == null,
                "fullRebuild clears vanillaCreativeTabItems");
            assertExactVanillaSizes(vBlocks, vItems, vEntities, vSounds, vTabs, vRenderers, vStates, vDci, vByBlock,
                "after vanillaCreativeTabItems reset");

            // 11. fullRebuild rollback on exception (shared registration failure AND afterSharedRebuild failure).
            // Seed Pack A + appendModeDirty + StatType + CACHED_PARAMETERS + ENTITY_RENDERER first.
            runtime.loadContentDefs(packA);
            Mc264ClientRegistrySwap.fullRebuild(adapter);
            applyAllPendingComponents(reloadableLookup);
            Block seededSmelter = BuiltInRegistries.BLOCK.getValue(Identifier.parse("packa:smelter"));
            Stats.BLOCK_MINED.get(seededSmelter);
            Mc264ClientRegistrySwap.appendContent(
                adapter,
                Mc264RegistrySwap.parseMcnt(new McntBuilder().plainItem("seed:extra", 1, McntDefs.CREATIVE_TAB_HIDDEN).build()),
                List.of(), null, reloadableLookup);
            check(Mc264RegistrySwap.isAppendModeDirty(), "appendModeDirty seeded true before failed fullRebuild");
            check(CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup),
                "CACHED_PARAMETERS warmed before failed fullRebuild");
            long epochPreBadRebuild = runtime.packEpoch();

            // bad:first registers in pass 0; bad:stairs references minecraft:stone_stairs and throws in pass 1.
            byte[] badStairsPack = new McntBuilder()
                .block("bad:first", 0)
                .block("bad:stairs", 0)
                .stairsBase(1, "minecraft:stone_stairs")
                .build();
            runtime.loadContentDefs(badStairsPack);
            boolean badRebuildThrew = false;
            try {
                Mc264ClientRegistrySwap.fullRebuild(adapter);
            } catch (IllegalStateException expected) {
                badRebuildThrew = true;
            }
            check(badRebuildThrew, "fullRebuild throws on invalid stairs base");
            assertExactVanillaSizes(vBlocks, vItems, vEntities, vSounds, vTabs, vRenderers, vStates, vDci, vByBlock,
                "after failed shared fullRebuild rollback");
            assertAllSixFrozen("after failed shared fullRebuild rollback");
            check(!Mc264RegistrySwap.isAppendModeDirty(), "failed fullRebuild clears appendModeDirty");
            check(!Stats.BLOCK_MINED.contains(seededSmelter), "failed fullRebuild prunes stale StatType entries");
            check(runtime.packEpoch() > epochPreBadRebuild, "failed fullRebuild bumps packEpoch");
            check(CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup),
                "failed fullRebuild clears CreativeModeTabs.CACHED_PARAMETERS");

            // 11b. afterSharedRebuild throwing rolls back shared AND client registries (no split-brain).
            runtime.loadContentDefs(packA);
            long epochPreHookFail = runtime.packEpoch();
            boolean hookFailThrew = false;
            try {
                Mc264RegistrySwap.fullRebuild(
                    adapter,
                    () -> {
                        Mc264ClientRegistrySwap.resetClient(adapter);
                        throw new IllegalStateException("synthetic client reset failure");
                    },
                    Mc264ClientRegistrySwap::resetClientToVanilla
                );
            } catch (IllegalStateException expected) {
                hookFailThrew = true;
            }
            check(hookFailThrew, "fullRebuild propagates afterSharedRebuild failure");
            assertExactVanillaSizes(vBlocks, vItems, vEntities, vSounds, vTabs, vRenderers, vStates, vDci, vByBlock,
                "after failed afterSharedRebuild rollback");
            assertAllSixFrozen("after failed afterSharedRebuild rollback");
            check(runtime.packEpoch() > epochPreHookFail, "afterSharedRebuild rollback bumps packEpoch");
            runtime.clearContentDefs();

            // 12. appendContent rollback when componentLookupProvider, onNewEntities, or onNewParticles throws.
            ParticleResources liveParticleResources = new ParticleResources();
            int vSpriteSets = Mc264ClientRegistrySwap.particleSpriteSetCount();
            check(vSpriteSets > 0, "vanilla ParticleResources.SPRITE_SETS captured");
            TagKey<Block> rbTag = TagKey.create(Registries.BLOCK, Identifier.parse("rb:keep"));
            BuiltInRegistries.BLOCK.prepareTagReload(new TagLoader.LoadResult<>(
                Registries.BLOCK, Map.of(rbTag, List.of(stoneHolder))
            )).apply();
            Holder<MobEffect> speedHolder = BuiltInRegistries.MOB_EFFECT
                .get(Identifier.parse("minecraft:speed")).orElseThrow();
            TagKey<MobEffect> rbEffTag = TagKey.create(Registries.MOB_EFFECT, Identifier.parse("rb:keep_eff"));
            BuiltInRegistries.MOB_EFFECT.prepareTagReload(new TagLoader.LoadResult<>(
                Registries.MOB_EFFECT, Map.of(rbEffTag, List.of(speedHolder))
            )).apply();
            Holder<ParticleType<?>> flameHolder = BuiltInRegistries.PARTICLE_TYPE
                .get(Identifier.parse("minecraft:flame")).orElseThrow();
            TagKey<ParticleType<?>> rbPrtTag = TagKey.create(Registries.PARTICLE_TYPE, Identifier.parse("rb:keep_prt"));
            BuiltInRegistries.PARTICLE_TYPE.prepareTagReload(new TagLoader.LoadResult<>(
                Registries.PARTICLE_TYPE, Map.of(rbPrtTag, List.of(flameHolder))
            )).apply();
            HolderLookup.Provider throwingLookup = new HolderLookup.Provider() {
                @Override
                public Stream<ResourceKey<? extends Registry<?>>> listRegistryKeys() {
                    throw new IllegalStateException("synthetic component lookup failure");
                }

                @Override
                public <T> Optional<? extends HolderLookup.RegistryLookup<T>> lookup(
                    ResourceKey<? extends Registry<? extends T>> key
                ) {
                    throw new IllegalStateException("synthetic component lookup failure");
                }
            };
            byte[] rbSlotBytes = new McntBuilder()
                .block("rb:blk", McntDefs.STATE_LIT)
                .blockItem("rb:blk", 0, 0)
                .plainItem("rb:vitem", 16, 1)
                .entity("rb:ent")
                .effect("rb:eff", 0x112233FF, McntDefs.EFF_BENEFICIAL, false, 20, McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT)
                .sound("rb:snd", 0.0f, 0)
                .particle("rb:prt", 0x445566FF, 0.25f, 0.0f, 15, McntDefs.PART_FLAG_FULLBRIGHT)
                .tab("rb:tab", "RB", 0, 0)
                .tab("minecraft:building_blocks", "Building Blocks", 1, 0)
                .build();
            Mc264RegistrySwap.SlotContent rbSlot = Mc264RegistrySwap.parseMcnt(rbSlotBytes);
            ResourceKey<ParticleProvider<?>> rbPrtKey =
                ResourceKey.create(ClientRegistries.PARTICLE_PROVIDER, Identifier.parse("rb:prt"));
            long epochPreRb = runtime.packEpoch();
            boolean compFailThrew = false;
            try {
                Mc264ClientRegistrySwap.appendContent(adapter, rbSlot, List.of(), null, throwingLookup);
            } catch (IllegalStateException expected) {
                compFailThrew = true;
            }
            check(compFailThrew, "appendContent propagates componentLookupProvider failure");
            assertExactVanillaSizes(vBlocks, vItems, vEntities, vSounds, vTabs, vRenderers, vStates, vDci, vByBlock,
                "after appendContent componentLookupProvider rollback");
            assertAllSixFrozen("after appendContent componentLookupProvider rollback");
            check(!Mc264RegistrySwap.isAppendModeDirty(), "appendModeDirty stays false after append rollback");
            checkEq(epochPreRb, runtime.packEpoch(), "packEpoch unchanged after append rollback");
            check(adapter.vanillaCreativeTabItemsFor(buildingBlocksId) == null,
                "vanillaCreativeTabItems restored after append rollback");
            checkEq(0, runtime.effectDefs().length, "runtime.effectDefs unchanged after append rollback");
            checkEq(0, runtime.particleDefs().length, "runtime.particleDefs unchanged after append rollback");
            check(Mc264Adapter.registeredParticleEntries().isEmpty(),
                "registeredParticles restored after append rollback");
            check(!adapter.hasAlwaysEatEffect(Identifier.parse("rb:eff")),
                "alwaysEatEffects unchanged after append rollback");
            checkEq(vSpriteSets, Mc264ClientRegistrySwap.particleSpriteSetCount(),
                "SPRITE_SETS unchanged after append rollback");
            check(stoneHolder.is(rbTag), "live BLOCK tags preserved after append rollback");
            check(speedHolder.is(rbEffTag), "live MOB_EFFECT tags preserved after append rollback");
            check(flameHolder.is(rbPrtTag), "live PARTICLE_TYPE tags preserved after append rollback");

            // 12b. appendContent rollback when onNewEntities throws.
            boolean entCbThrew = false;
            try {
                Mc264RegistrySwap.appendContent(
                    adapter, rbSlot, List.of(), null, reloadableLookup,
                    ents -> { throw new IllegalStateException("synthetic entity renderer failure"); });
            } catch (IllegalStateException expected) {
                entCbThrew = true;
            }
            check(entCbThrew, "appendContent propagates onNewEntities failure");
            assertExactVanillaSizes(vBlocks, vItems, vEntities, vSounds, vTabs, vRenderers, vStates, vDci, vByBlock,
                "after appendContent onNewEntities rollback");
            assertAllSixFrozen("after appendContent onNewEntities rollback");
            check(!Mc264RegistrySwap.isAppendModeDirty(), "appendModeDirty stays false after onNewEntities rollback");
            checkEq(epochPreRb, runtime.packEpoch(), "packEpoch unchanged after onNewEntities rollback");
            check(Mc264Adapter.registeredParticleEntries().isEmpty(),
                "registeredParticles restored after onNewEntities rollback");
            checkEq(0, runtime.effectDefs().length, "effectDefs unchanged after onNewEntities rollback");
            checkEq(0, runtime.particleDefs().length, "particleDefs unchanged after onNewEntities rollback");

            // 12c. appendContent rollback when onNewParticles throws AFTER ENTITY_RENDERER and
            // PARTICLE_PROVIDER / SPRITE_SETS / ParticleResources.providers were appended.
            boolean prtCbThrew = false;
            Runnable[] testRbs = new Runnable[2];
            SimpleParticleType[] capturedRbPrt = new SimpleParticleType[1];
            try {
                Mc264RegistrySwap.appendContent(
                    adapter, rbSlot, List.of(), null, reloadableLookup,
                    ents -> testRbs[0] = Mc264ClientRegistrySwap.appendEntityRenderersWithRollback(adapter, ents),
                    prts -> {
                        testRbs[1] = Mc264ClientRegistrySwap.appendParticleProvidersWithRollback(adapter, prts);
                        capturedRbPrt[0] = (SimpleParticleType) prts.keySet().iterator().next();
                        check(Mc264ClientRegistrySwap.hasParticleSpriteSet(rbPrtKey),
                            "SPRITE_SETS populated before synthetic failure");
                        check(liveParticleResources.getProvider(capturedRbPrt[0]) != null,
                            "ParticleResources.providers populated before synthetic failure");
                        throw new IllegalStateException("synthetic particle provider failure");
                    },
                    () -> Mc264ClientRegistrySwap.runClientRollbacks(testRbs));
            } catch (IllegalStateException expected) {
                prtCbThrew = true;
            }
            check(prtCbThrew, "appendContent propagates onNewParticles failure");
            assertExactVanillaSizes(vBlocks, vItems, vEntities, vSounds, vTabs, vRenderers, vStates, vDci, vByBlock,
                "after appendContent onNewParticles rollback");
            assertAllSixFrozen("after appendContent onNewParticles rollback");
            check(!Mc264ClientRegistrySwap.hasParticleSpriteSet(rbPrtKey)
                    && Mc264ClientRegistrySwap.particleSpriteSetCount() == vSpriteSets,
                "SPRITE_SETS rolled back after onNewParticles failure");
            check(capturedRbPrt[0] != null && liveParticleResources.getProvider(capturedRbPrt[0]) == null,
                "ParticleResources.providers rolled back after onNewParticles failure");
            check(Mc264Adapter.registeredParticleEntries().isEmpty(),
                "registeredParticles restored after onNewParticles rollback");
            check(adapter.registeredEffectDefByHash(Xxh64.hash("rb:eff")) == null,
                "registeredEffectDefsByHash restored after onNewParticles rollback");
            check(adapter.registeredParticleDefByHash(Xxh64.hash("rb:prt")) == null,
                "registeredParticleDefsByHash restored after onNewParticles rollback");
            check(!Mc264RegistrySwap.isAppendModeDirty(), "appendModeDirty stays false after onNewParticles rollback");
            checkEq(epochPreRb, runtime.packEpoch(), "packEpoch unchanged after onNewParticles rollback");
            check(speedHolder.is(rbEffTag), "live MOB_EFFECT tags preserved after onNewParticles rollback");
            check(flameHolder.is(rbPrtTag), "live PARTICLE_TYPE tags preserved after onNewParticles rollback");

            // 13. appendContent rejects dedicated-server runtime even when server == null.
            Path dedDir = Files.createTempDirectory("marrow-reg-swap-ded-");
            HostCoreRuntime dedRt = new HostCoreRuntime(
                NativeBackend.create(), dedDir, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter dedAdapter = new Mc264Adapter(dedRt);
                Mc264RegistrySwap.AppendResult dedRes = Mc264RegistrySwap.appendContent(
                    dedAdapter, rbSlot, null, reloadableLookup);
                check(!dedRes.ok() && !dedRes.needsRestart(),
                    "appendContent rejects dedicated-server runtime when server == null");
            } finally {
                dedRt.shutdown();
                deleteTree(dedDir);
            }

            // 13b. fullRebuild with TBL_EFFECT + TBL_PARTICLE (and client PARTICLE_PROVIDER) swaps and digests cleanly.
            byte[] fxPackA = new McntBuilder()
                .effect("fxa:glow", 0x00FFAA00, 0, false)
                .particle("fxa:spark", 0xFFFFAAFF, 0.2f, -0.01f, 30, McntDefs.PART_FLAG_FULLBRIGHT)
                .build();
            byte[] fxPackB = new McntBuilder()
                .effect("fxb:chill", 0x0000AAFF, 1, false)
                .particle("fxb:ember", 0xFF5500FF, 0.15f, 0.02f, 20, 0)
                .build();
            runtime.loadContentDefs(fxPackA);
            Mc264RegistrySwap.FullRebuildResult resFxA = Mc264ClientRegistrySwap.fullRebuild(adapter);
            checkEq(2, resFxA.registeredCount(), "fxPackA registered effect + particle");
            check(resFxA.registryIdDigest() != 0L, "effect/particle-only pack has non-zero registry_id_digest");
            checkEq(vEffects + 1, BuiltInRegistries.MOB_EFFECT.size(), "fxPackA MOB_EFFECT size");
            checkEq(vParticles + 1, BuiltInRegistries.PARTICLE_TYPE.size(), "fxPackA PARTICLE_TYPE size");
            checkEq(vPartProviders + 1, BuiltInClientRegistries.PARTICLE_PROVIDER.size(),
                "fxPackA PARTICLE_PROVIDER size");
            check(BuiltInRegistries.MOB_EFFECT.containsKey(Identifier.parse("fxa:glow")), "fxa:glow registered");
            check(BuiltInRegistries.PARTICLE_TYPE.containsKey(Identifier.parse("fxa:spark")), "fxa:spark registered");
            check(BuiltInClientRegistries.PARTICLE_PROVIDER.containsKey(Identifier.parse("fxa:spark")),
                "fxa:spark provider registered");
            checkEq(1, Mc264Adapter.registeredParticleEntries().size(), "fxPackA registeredParticles tracked");
            assertAllSixFrozen("after fxPackA fullRebuild");

            runtime.loadContentDefs(fxPackB);
            Mc264RegistrySwap.FullRebuildResult resFxB = Mc264ClientRegistrySwap.fullRebuild(adapter);
            check(resFxB.registryIdDigest() != 0L && resFxB.registryIdDigest() != resFxA.registryIdDigest(),
                "fxPackB digest differs from fxPackA");
            check(!BuiltInRegistries.MOB_EFFECT.containsKey(Identifier.parse("fxa:glow"))
                    && BuiltInRegistries.MOB_EFFECT.containsKey(Identifier.parse("fxb:chill")),
                "MOB_EFFECT swapped fxa:glow -> fxb:chill");
            check(!BuiltInRegistries.PARTICLE_TYPE.containsKey(Identifier.parse("fxa:spark"))
                    && BuiltInRegistries.PARTICLE_TYPE.containsKey(Identifier.parse("fxb:ember")),
                "PARTICLE_TYPE swapped fxa:spark -> fxb:ember");
            check(!BuiltInClientRegistries.PARTICLE_PROVIDER.containsKey(Identifier.parse("fxa:spark"))
                    && BuiltInClientRegistries.PARTICLE_PROVIDER.containsKey(Identifier.parse("fxb:ember")),
                "PARTICLE_PROVIDER swapped fxa:spark -> fxb:ember");
            checkEq(1, Mc264Adapter.registeredParticleEntries().size(), "fxPackB replaced registeredParticles");

            runtime.clearContentDefs();
            Mc264RegistrySwap.FullRebuildResult resFxV = Mc264ClientRegistrySwap.fullRebuild(adapter);
            checkEq(0L, resFxV.registryIdDigest(), "digest returns to 0 after clearing effects and particles");
            checkEq(vEffects, BuiltInRegistries.MOB_EFFECT.size(), "MOB_EFFECT restored to vanilla");
            checkEq(vParticles, BuiltInRegistries.PARTICLE_TYPE.size(), "PARTICLE_TYPE restored to vanilla");
            checkEq(vPartProviders, BuiltInClientRegistries.PARTICLE_PROVIDER.size(),
                "PARTICLE_PROVIDER restored to vanilla");
            check(Mc264Adapter.registeredParticleEntries().isEmpty(), "registeredParticles cleared on vanilla restore");

            // 13c. Mid-world APPEND_ONLY with TBL_EFFECT + TBL_PARTICLE (happy path, live tags,
            // ParticleResources lookup, pre-bound empty MutableSpriteSet, retainedIds, fail-closed
            // edits/conflicts, and PART_FLAG_CONFIG_GATED).
            runtime.loadContentDefs(fxPackA);
            Mc264RegistrySwap.FullRebuildResult resFxSeed = Mc264ClientRegistrySwap.fullRebuild(adapter);
            MobEffect glowEff = BuiltInRegistries.MOB_EFFECT.getValue(Identifier.parse("fxa:glow"));
            SimpleParticleType sparkPrt =
                (SimpleParticleType) BuiltInRegistries.PARTICLE_TYPE.getValue(Identifier.parse("fxa:spark"));
            int glowNumId = BuiltInRegistries.MOB_EFFECT.getId(glowEff);
            int sparkNumId = BuiltInRegistries.PARTICLE_TYPE.getId(sparkPrt);
            int sparkProvNumId = BuiltInClientRegistries.PARTICLE_PROVIDER.getId(
                BuiltInClientRegistries.PARTICLE_PROVIDER.getValue(Identifier.parse("fxa:spark")));
            check(liveParticleResources.getProvider(sparkPrt) != null,
                "fullRebuild syncs live ParticleResources.providers for fxa:spark");

            Holder<MobEffect> glowHolder = BuiltInRegistries.MOB_EFFECT.wrapAsHolder(glowEff);
            TagKey<MobEffect> liveEffTag = TagKey.create(Registries.MOB_EFFECT, Identifier.parse("fxa:buffs"));
            BuiltInRegistries.MOB_EFFECT.prepareTagReload(new TagLoader.LoadResult<>(
                Registries.MOB_EFFECT, Map.of(liveEffTag, List.of(glowHolder))
            )).apply();
            Holder<ParticleType<?>> sparkHolder = BuiltInRegistries.PARTICLE_TYPE.wrapAsHolder(sparkPrt);
            TagKey<ParticleType<?>> livePrtTag = TagKey.create(Registries.PARTICLE_TYPE, Identifier.parse("fxa:sparks"));
            BuiltInRegistries.PARTICLE_TYPE.prepareTagReload(new TagLoader.LoadResult<>(
                Registries.PARTICLE_TYPE, Map.of(livePrtTag, List.of(sparkHolder))
            )).apply();

            int preAppSpriteSets = Mc264ClientRegistrySwap.particleSpriteSetCount();
            long preFxEpoch = runtime.packEpoch();
            byte[] fxApp1Bytes = new McntBuilder()
                .effect("fxa:glow", 0x00FFAA00, 0, false)
                .effect("fxc:feast", 0x22CC44FF, McntDefs.EFF_BENEFICIAL, false, 10, McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT)
                .particle("fxa:spark", 0xFFFFAAFF, 0.2f, -0.01f, 30, McntDefs.PART_FLAG_FULLBRIGHT)
                .particle("fxc:mote", 0x88EEFFFF, 0.12f, -0.02f, 24, McntDefs.PART_FLAG_FULLBRIGHT)
                .particle("fxc:chip", 0xFFFFFFFF, 0.1f, 0.5f, 16, McntDefs.PART_FLAG_BLOCK_STATE)
                .build();
            Mc264RegistrySwap.SlotContent fxApp1Slot = Mc264RegistrySwap.parseMcnt(fxApp1Bytes);
            Mc264RegistrySwap.AppendResult fxApp1 = Mc264ClientRegistrySwap.appendContent(
                adapter, fxApp1Slot, List.of(), null, reloadableLookup);
            check(fxApp1.ok() && !fxApp1.needsRestart(), "fxApp1 succeeded: " + fxApp1.reason());
            checkEq(1, fxApp1.addedEffects(), "fxApp1 added 1 effect (skipped identical fxa:glow)");
            checkEq(2, fxApp1.addedParticles(), "fxApp1 added 2 particles (skipped identical fxa:spark)");
            checkEq(3, fxApp1.totalAdded(), "fxApp1 totalAdded is 3");
            checkEq(2, fxApp1.newParticles().size(), "fxApp1 reports 2 newParticles");
            check(fxApp1.packEpoch() > preFxEpoch, "fxApp1 bumped packEpoch");
            check(fxApp1.registryIdDigest() != resFxSeed.registryIdDigest(), "fxApp1 updated registryIdDigest");
            check(Mc264RegistrySwap.isAppendModeDirty(), "fxApp1 set appendModeDirty");
            assertAllSixFrozen("after fxApp1 appendContent");

            // Existing numeric IDs and live bound tags preserved.
            checkEq(glowNumId, BuiltInRegistries.MOB_EFFECT.getId(glowEff), "fxa:glow numeric ID preserved");
            checkEq(sparkNumId, BuiltInRegistries.PARTICLE_TYPE.getId(sparkPrt), "fxa:spark numeric ID preserved");
            checkEq(sparkProvNumId, BuiltInClientRegistries.PARTICLE_PROVIDER.getId(
                BuiltInClientRegistries.PARTICLE_PROVIDER.getValue(Identifier.parse("fxa:spark"))),
                "fxa:spark provider numeric ID preserved");
            check(glowHolder.is(liveEffTag), "live MOB_EFFECT tag preserved across append");
            check(sparkHolder.is(livePrtTag), "live PARTICLE_TYPE tag preserved across append");

            // Rebased defIds, runtime tables, and EFF_FLAG_ALLOW_ALWAYS_EAT refreshed.
            MobEffect feastEff = BuiltInRegistries.MOB_EFFECT.getValue(Identifier.parse("fxc:feast"));
            check(feastEff instanceof MarrowMobEffect mme && mme.def().defId == 1,
                "fxc:feast registered as MarrowMobEffect with rebased defId=1");
            checkEq(2, runtime.effectDefs().length, "runtime.effectDefs includes appended effect");
            checkEq("fxa:glow", runtime.effectDefs()[0].id, "runtime.effectDefs[0] stays fxa:glow");
            checkEq("fxc:feast", runtime.effectDefs()[1].id, "runtime.effectDefs[1] is fxc:feast");
            checkEq(1, runtime.effectDefs()[1].defId, "runtime.effectDefs[1].defId is 1");
            check(adapter.hasAlwaysEatEffect(Identifier.parse("fxc:feast")),
                "appendContent refreshed EFF_FLAG_ALLOW_ALWAYS_EAT for fxc:feast");
            checkEq(3, runtime.particleDefs().length, "runtime.particleDefs includes appended particles");
            checkEq(1, runtime.particleDefs()[1].defId(), "runtime.particleDefs[1].defId is 1");
            checkEq(2, runtime.particleDefs()[2].defId(), "runtime.particleDefs[2].defId is 2");

            // Client PARTICLE_PROVIDER, SPRITE_SETS, live ParticleResources.providers, and NPE-safe empty SpriteSet.
            SimpleParticleType motePrt =
                (SimpleParticleType) BuiltInRegistries.PARTICLE_TYPE.getValue(Identifier.parse("fxc:mote"));
            ParticleType<?> chipPrt = BuiltInRegistries.PARTICLE_TYPE.getValue(Identifier.parse("fxc:chip"));
            int chipNumId = BuiltInRegistries.PARTICLE_TYPE.getId(chipPrt);
            check(chipPrt instanceof Mc264BiomeClimate.MarrowBlockParticleType,
                "fxc:chip registered as MarrowBlockParticleType");
            ResourceKey<ParticleProvider<?>> moteKey =
                ResourceKey.create(ClientRegistries.PARTICLE_PROVIDER, Identifier.parse("fxc:mote"));
            ResourceKey<ParticleProvider<?>> chipKey =
                ResourceKey.create(ClientRegistries.PARTICLE_PROVIDER, Identifier.parse("fxc:chip"));
            check(Mc264ClientRegistrySwap.hasParticleSpriteSet(moteKey)
                    && Mc264ClientRegistrySwap.hasParticleSpriteSet(chipKey),
                "SPRITE_SETS slots pre-allocated for appended particles before VirtualPackV2 mount");
            checkEq(preAppSpriteSets + 2, Mc264ClientRegistrySwap.particleSpriteSetCount(),
                "SPRITE_SETS grew by 2");
            ParticleProvider<SimpleParticleType> moteProv = liveParticleResources.getProvider(motePrt);
            check(moteProv != null && moteProv == BuiltInClientRegistries.PARTICLE_PROVIDER.getValue(moteKey),
                "live ParticleResources.getProvider returns newly appended fxc:mote provider");
            check(moteProv.createParticle(motePrt, null, 0, 0, 0, 0, 0, 0, null) == null,
                "pre-reload createParticle returns null safely without NPE");

            // Dropping fxc:chip in r2 retains its ID as a tombstone without renumbering.
            byte[] fxApp2Bytes = new McntBuilder()
                .effect("fxa:glow", 0x00FFAA00, 0, false)
                .effect("fxc:feast", 0x22CC44FF, McntDefs.EFF_BENEFICIAL, false, 10, McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT)
                .particle("fxa:spark", 0xFFFFAAFF, 0.2f, -0.01f, 30, McntDefs.PART_FLAG_FULLBRIGHT)
                .particle("fxc:mote", 0x88EEFFFF, 0.12f, -0.02f, 24, McntDefs.PART_FLAG_FULLBRIGHT)
                .build();
            Mc264RegistrySwap.AppendResult fxApp2 = Mc264ClientRegistrySwap.appendContent(
                adapter, Mc264RegistrySwap.parseMcnt(fxApp2Bytes), fxApp1Slot.allIds(), null, reloadableLookup);
            check(fxApp2.ok() && fxApp2.totalAdded() == 0, "fxApp2 unchanged/drop succeeded with 0 added");
            checkEq(List.of("fxc:chip"), fxApp2.retainedIds(), "fxApp2 reports dropped fxc:chip in retainedIds");
            checkEq(chipNumId, BuiltInRegistries.PARTICLE_TYPE.getId(chipPrt), "retained fxc:chip keeps numeric ID");

            // Fail-closed (needsRestart=true, zero mutation) on incompatible edits and vanilla conflicts.
            long epochBeforeReject = runtime.packEpoch();
            long digestBeforeReject = Mc264RegistrySwap.computeRegistryIdDigest();
            int effSizeBefore = BuiltInRegistries.MOB_EFFECT.size();
            int prtSizeBefore = BuiltInRegistries.PARTICLE_TYPE.size();
            int ppSizeBefore = BuiltInClientRegistries.PARTICLE_PROVIDER.size();
            List<byte[]> badFxPacks = List.of(
                new McntBuilder()
                    .effect("fxd:never", 0x010203FF, 0, false)
                    .effect("fxc:feast", 0x22CC44FF, McntDefs.EFF_HARMFUL, false, 10, McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT)
                    .build(),
                new McntBuilder()
                    .effect("fxc:feast", 0x99CC44FF, McntDefs.EFF_BENEFICIAL, false, 10, McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT)
                    .build(),
                new McntBuilder()
                    .effect("fxc:feast", 0x22CC44FF, McntDefs.EFF_BENEFICIAL, true, 10, McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT)
                    .build(),
                new McntBuilder()
                    .effect("fxc:feast", 0x22CC44FF, McntDefs.EFF_BENEFICIAL, false, 5, McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT)
                    .build(),
                new McntBuilder()
                    .effect("fxc:feast", 0x22CC44FF, McntDefs.EFF_BENEFICIAL, false, 10, 0)
                    .build(),
                new McntBuilder()
                    .particle("fxd:never_p", 0xFFFFFFFF, 0.1f, 0.0f, 10, 0)
                    .particle("fxc:mote", 0x88EEFFFF, 0.12f, -0.02f, 24, McntDefs.PART_FLAG_BLOCK_STATE)
                    .build(),
                new McntBuilder()
                    .particle("fxc:mote", 0x88EEFFFF, 0.5f, -0.02f, 24, McntDefs.PART_FLAG_FULLBRIGHT)
                    .build(),
                new McntBuilder()
                    .effect("minecraft:speed", 0x00FF00FF, McntDefs.EFF_BENEFICIAL, false)
                    .build(),
                new McntBuilder()
                    .particle("minecraft:flame", 0xFF8800FF, 0.1f, 0.0f, 20, 0)
                    .build()
            );
            for (int bi = 0; bi < badFxPacks.size(); bi++) {
                Mc264RegistrySwap.AppendResult rej = Mc264ClientRegistrySwap.appendContent(
                    adapter, Mc264RegistrySwap.parseMcnt(badFxPacks.get(bi)), List.of(), null, reloadableLookup);
                check(!rej.ok() && rej.needsRestart(),
                    "badFxPacks[" + bi + "] rejected with needsRestart=true: " + rej.reason());
            }
            checkEq(effSizeBefore, BuiltInRegistries.MOB_EFFECT.size(), "MOB_EFFECT unchanged after rejected edits");
            checkEq(prtSizeBefore, BuiltInRegistries.PARTICLE_TYPE.size(), "PARTICLE_TYPE unchanged after rejected edits");
            checkEq(ppSizeBefore, BuiltInClientRegistries.PARTICLE_PROVIDER.size(),
                "PARTICLE_PROVIDER unchanged after rejected edits");
            checkEq(epochBeforeReject, runtime.packEpoch(), "packEpoch unchanged after rejected edits");
            checkEq(digestBeforeReject, Mc264RegistrySwap.computeRegistryIdDigest(),
                "digest unchanged after rejected edits");
            checkEq(2, runtime.effectDefs().length, "runtime.effectDefs unchanged after rejected edits");
            checkEq(3, runtime.particleDefs().length, "runtime.particleDefs unchanged after rejected edits");

            // PART_FLAG_CONFIG_GATED respects config/<ns>.bcfg registerParticles = false.
            Path cfgDir = runtime.gameDir().resolve("config");
            Files.createDirectories(cfgDir);
            Files.writeString(cfgDir.resolve("fxgated.bcfg"), "registerParticles = false\n", StandardCharsets.UTF_8);
            byte[] gatedBytes = new McntBuilder()
                .particle("fxgated:dust", 0xCCCCCCFF, 0.1f, 0.0f, 10, McntDefs.PART_FLAG_CONFIG_GATED)
                .build();
            Mc264RegistrySwap.AppendResult gatedRes = Mc264ClientRegistrySwap.appendContent(
                adapter, Mc264RegistrySwap.parseMcnt(gatedBytes), List.of(), null, reloadableLookup);
            check(gatedRes.ok() && gatedRes.addedParticles() == 0, "config-gated particle skipped cleanly");
            check(!BuiltInRegistries.PARTICLE_TYPE.containsKey(Identifier.parse("fxgated:dust")),
                "config-gated particle not added to PARTICLE_TYPE");
            checkEq(4, runtime.particleDefs().length, "config-gated particle defId slot tracked in runtime");
            Mc264RegistrySwap.AppendResult gatedAgain = Mc264ClientRegistrySwap.appendContent(
                adapter, Mc264RegistrySwap.parseMcnt(gatedBytes), List.of(), null, reloadableLookup);
            check(gatedAgain.ok() && gatedAgain.addedParticles() == 0, "identical config-gated re-append succeeds");
            byte[] gatedEdited = new McntBuilder()
                .particle("fxgated:dust", 0xCCCCCCFF, 0.1f, 0.0f, 10, 0)
                .build();
            Mc264RegistrySwap.AppendResult gatedRej = Mc264ClientRegistrySwap.appendContent(
                adapter, Mc264RegistrySwap.parseMcnt(gatedEdited), List.of(), null, reloadableLookup);
            check(!gatedRej.ok() && gatedRej.needsRestart(),
                "removing PART_FLAG_CONFIG_GATED on existing particle requires restart");

            // APPEND_ONLY must not implicitly pair a standalone item with a same-ID LiquidBlock
            // (for example a fluid block already in BuiltInRegistries.BLOCK), while still pairing
            // normal same-ID blocks.
            Identifier waterId = Identifier.parse("minecraft:water");
            check(!BuiltInRegistries.ITEM.containsKey(waterId), "vanilla has no minecraft:water item");
            check(!Item.BY_BLOCK.containsKey(Blocks.WATER), "vanilla has no BY_BLOCK entry for Blocks.WATER");
            byte[] liqAppBytes = new McntBuilder()
                .block("liqtest:crate", 0)
                .plainItem("minecraft:water", 64, McntDefs.CREATIVE_TAB_HIDDEN)
                .plainItem("liqtest:crate", 64, McntDefs.CREATIVE_TAB_HIDDEN)
                .build();
            Mc264RegistrySwap.AppendResult liqApp = Mc264ClientRegistrySwap.appendContent(
                adapter, Mc264RegistrySwap.parseMcnt(liqAppBytes), List.of(), null, reloadableLookup);
            check(liqApp.ok() && liqApp.addedBlocks() == 1 && liqApp.addedItems() == 2,
                "appendContent with same-ID LiquidBlock item succeeded: " + liqApp.reason());
            Item appendedWaterItem = BuiltInRegistries.ITEM.getValue(waterId);
            check(appendedWaterItem instanceof MarrowItem,
                "appendContent keeps same-ID LiquidBlock item as MarrowItem (got "
                    + appendedWaterItem.getClass().getSimpleName() + ")");
            check(!(appendedWaterItem instanceof net.minecraft.world.item.BlockItem),
                "appendContent does not wrap same-ID LiquidBlock item in BlockItem");
            checkEq("item.minecraft.water", appendedWaterItem.getDescriptionId(),
                "appendContent same-ID LiquidBlock item uses item.* description key");
            check(!Item.BY_BLOCK.containsKey(Blocks.WATER),
                "appendContent does not insert LiquidBlock into Item.BY_BLOCK");
            Block liqCrateBlock = BuiltInRegistries.BLOCK.getValue(Identifier.parse("liqtest:crate"));
            Item liqCrateItem = BuiltInRegistries.ITEM.getValue(Identifier.parse("liqtest:crate"));
            check(liqCrateItem instanceof MarrowBlockItem,
                "appendContent still implicitly pairs same-ID normal block with item");
            checkEq(liqCrateItem, Item.BY_BLOCK.get(liqCrateBlock),
                "appendContent still records normal block in Item.BY_BLOCK");

            // Restore cleanly to vanilla.
            runtime.clearContentDefs();
            Mc264RegistrySwap.FullRebuildResult resFxClean = Mc264ClientRegistrySwap.fullRebuild(adapter);
            checkEq(0L, resFxClean.registryIdDigest(), "digest 0 after restoring from fxApp1");
            check(!Mc264RegistrySwap.isAppendModeDirty(), "appendModeDirty cleared after fxApp1 restore");
            checkEq(vSpriteSets, Mc264ClientRegistrySwap.particleSpriteSetCount(),
                "SPRITE_SETS restored to vanilla after fxApp1");
            check(liveParticleResources.getProvider(motePrt) == null
                    && liveParticleResources.getProvider(sparkPrt) == null,
                "live ParticleResources.providers pruned on vanilla restore");
            check(!adapter.hasAlwaysEatEffect(Identifier.parse("fxc:feast")),
                "alwaysEatEffects cleared on vanilla restore");
            assertExactVanillaSizes(vBlocks, vItems, vEntities, vSounds, vTabs, vRenderers, vStates, vDci, vByBlock,
                "after fxApp1 vanilla restore");
            assertAllSixFrozen("after fxApp1 vanilla restore");
            check(BuiltInRegistries.DENSITY_FUNCTION_TYPE.getValue(MarrowGridDensityFunction.TYPE_ID)
                    == MarrowGridDensityFunction.MAP_CODEC
                    && BuiltInRegistries.DENSITY_FUNCTION_TYPE.getId(MarrowGridDensityFunction.MAP_CODEC) == vGridTypeId
                    && BuiltInRegistries.DENSITY_FUNCTION_TYPE.size() == vDfTypeCount,
                "marrow:grid preserved after repeated fullRebuild cycles");

            // Real DensityFunctions.DIRECT_CODEC dispatch & round-trip against active VirtualPackV2.
            VirtualPackV2 activeVp = runtime.getVirtualPack();
            int gridSlot = VirtualPackV2.MAX_SLOTS - 1;
            byte[] gridPath = "data/gridtest/marrow_worldgen/h.bin".getBytes(StandardCharsets.UTF_8);
            byte[] gridBytes = new byte[] { 5, (byte) 200, 12, 64 };
            ByteArrayOutputStream gridArena = new ByteArrayOutputStream();
            gridArena.writeBytes(gridPath);
            gridArena.writeBytes(gridBytes);
            byte[] gridVfs = new byte[VirtualPackV2.ASSET_ENTRY_STRIDE];
            ByteBuffer gridBb = ByteBuffer.wrap(gridVfs).order(ByteOrder.LITTLE_ENDIAN);
            gridBb.putLong(0, Xxh64.hash(gridPath, 0, gridPath.length, 0L));
            gridBb.putInt(8, 0);
            gridBb.putInt(12, gridPath.length);
            gridBb.putLong(16, gridPath.length);
            gridBb.putInt(24, gridBytes.length);
            gridBb.putInt(28, 0);
            activeVp.mountSlot(gridSlot, gridVfs, gridArena.toByteArray());
            try {
                JsonElement inJson = JsonParser.parseString(
                    "{\"type\":\"marrow:grid\",\"file\":\"gridtest:h.bin\",\"width\":2,\"height\":2,\"outside\":-1}"
                );
                DensityFunction decoded = DensityFunctions.DIRECT_CODEC.parse(JsonOps.INSTANCE, inJson).getOrThrow();
                check(decoded instanceof MarrowGridDensityFunction,
                    "DensityFunctions.DIRECT_CODEC dispatches marrow:grid");
                check(decoded.compileSampler(null).sampleValue(SamplerContext.EMPTY_UNCACHED, 1, 80, 0) == 200.0f,
                    "dispatched marrow:grid reads mounted VirtualPackV2");
                JsonElement reencoded = DensityFunctions.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow();
                check("marrow:grid".equals(reencoded.getAsJsonObject().get("type").getAsString()),
                    "DIRECT_CODEC encodes type=marrow:grid");
                DensityFunction reparsed = DensityFunctions.DIRECT_CODEC.parse(JsonOps.INSTANCE, reencoded).getOrThrow();
                check(decoded.equals(reparsed), "DIRECT_CODEC round-trips marrow:grid");
            } finally {
                activeVp.unmountSlot(gridSlot);
            }

            // 14. revertAndUnfreeze rejects wrong key and count < vanillaCount; invalid keepCount stays frozen.
            boolean wrongKeyThrew = false;
            try {
                Mc264RegistrySwap.revertAndUnfreeze(BuiltInRegistries.BLOCK, snap.item());
            } catch (IllegalArgumentException expected) {
                wrongKeyThrew = true;
            }
            check(wrongKeyThrew, "revertAndUnfreeze rejects mismatched registry key");
            boolean belowVanillaThrew = false;
            try {
                Mc264RegistrySwap.RegistrySnapshot tooSmall = new Mc264RegistrySwap.RegistrySnapshot(
                    snap.block().key(), snap.block().count() - 1, true, snap.block().lifecycle(),
                    snap.block().frozenTagKeys());
                Mc264RegistrySwap.revertAndUnfreeze(BuiltInRegistries.BLOCK, tooSmall);
            } catch (IllegalArgumentException expected) {
                belowVanillaThrew = true;
            }
            check(belowVanillaThrew, "revertAndUnfreeze rejects BLOCK count < vanillaCount");
            boolean belowVanillaErThrew = false;
            try {
                Mc264RegistrySwap.RegistrySnapshot tooSmallEr = new Mc264RegistrySwap.RegistrySnapshot(
                    erSnap.key(), erSnap.count() - 1, false, erSnap.lifecycle(), erSnap.frozenTagKeys());
                Mc264RegistrySwap.revertAndUnfreeze(BuiltInClientRegistries.ENTITY_RENDERER, tooSmallEr);
            } catch (IllegalArgumentException expected) {
                belowVanillaErThrew = true;
            }
            check(belowVanillaErThrew, "revertAndUnfreeze rejects ENTITY_RENDERER count < vanillaCount");
            boolean badKeepThrew = false;
            try {
                ((MarrowRegistryReset) (Object) BuiltInRegistries.BLOCK)
                    .marrow$revertAndUnfreeze(vBlocks + 1, true, null, null);
            } catch (IllegalArgumentException expected) {
                badKeepThrew = true;
            }
            check(badKeepThrew, "marrow$revertAndUnfreeze rejects keepCount > size");
            assertAllSixFrozen("after rejected revertAndUnfreeze calls");
            assertExactVanillaSizes(vBlocks, vItems, vEntities, vSounds, vTabs, vRenderers, vStates, vDci, vByBlock,
                "after rejected revertAndUnfreeze calls");

            // 15. MEXT/MVBL vanilla block light overrides: apply, per-state restore, remote-vanilla
            //     suppression, pack swap, higher-value-wins merge, rollback, and canonical hash.
            testVanillaBlockLightLifecycle(adapter, runtime);

            return checks;
        }

        private static byte[] buildMvblOnlyMcnt(String[] ids, int[] lights) {
            ByteArrayOutputStream pool = new ByteArrayOutputStream();
            int n = ids.length;
            int[] offs = new int[n];
            int[] lens = new int[n];
            long[] hashes = new long[n];
            Integer[] order = new Integer[n];
            for (int i = 0; i < n; i++) {
                byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
                offs[i] = pool.size();
                lens[i] = b.length;
                pool.writeBytes(b);
                hashes[i] = Xxh64.hash(ids[i]);
                order[i] = Integer.valueOf(i);
            }
            java.util.Arrays.sort(order, (a, b) -> Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]));
            byte[] poolBytes = pool.toByteArray();
            int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
            int mvblOff = (poolOff + poolBytes.length + 7) & ~7;
            int mvblLen = 16 + n * com.marrow.hostcore.McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT;
            int mextOff = (mvblOff + mvblLen + 7) & ~7;
            int total = mextOff + com.marrow.hostcore.McntExtDir.MEXT_HEADER_BYTES
                + com.marrow.hostcore.McntExtDir.MEXT_ENTRY_BYTES;
            byte[] raw = new byte[total];
            ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0, ItemDef88.MCNT_MAGIC);
            bb.putInt(4, ItemDef88.MCNT_VERSION);
            bb.putInt(8, 1 | com.marrow.hostcore.McntExtDir.MCNT_FLAG_EXT_DIR);
            bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
            bb.putLong(16, total);
            bb.putInt(24, poolOff);
            bb.putInt(28, poolBytes.length);
            System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
            bb.putInt(com.marrow.hostcore.McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
            bb.putInt(mvblOff, com.marrow.hostcore.McntExtDir.MVBL_MAGIC);
            bb.putInt(mvblOff + 4, n);
            bb.putInt(mvblOff + 8, com.marrow.hostcore.McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT);
            bb.putInt(mvblOff + 12, com.marrow.hostcore.McntExtDir.MVBL_VERSION);
            for (int i = 0; i < n; i++) {
                int s = order[i].intValue();
                int at = mvblOff + 16 + i * com.marrow.hostcore.McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT;
                bb.putLong(at, hashes[s]);
                bb.putInt(at + 8, offs[s]);
                bb.putInt(at + 12, lens[s]);
                raw[at + 16] = (byte) lights[s];
            }
            bb.putInt(mextOff, com.marrow.hostcore.McntExtDir.MEXT_MAGIC);
            bb.putShort(mextOff + 4, (short) com.marrow.hostcore.McntExtDir.MEXT_VERSION);
            bb.putShort(mextOff + 6, (short) 1);
            bb.putInt(mextOff + 16, com.marrow.hostcore.McntExtDir.MVBL_MAGIC);
            bb.putInt(mextOff + 20, mvblOff);
            bb.putInt(mextOff + 24, mvblLen);
            bb.putShort(mextOff + 28, (short) com.marrow.hostcore.McntExtDir.MVBL_VERSION);
            return raw;
        }

        private static void testVanillaBlockLightLifecycle(Mc264Adapter adapter, HostCoreRuntime runtime) {
            check(Mc264VanillaBlockLight.isInstrumented(),
                "i1071 BlockStateBase carries MarrowBlockStateLightAccess under -javaagent");
            BlockState tfState = Blocks.TORCHFLOWER.defaultBlockState();
            BlockState airState = Blocks.AIR.defaultBlockState();
            BlockState lampOff = Blocks.REDSTONE_LAMP.defaultBlockState()
                .setValue(BlockStateProperties.LIT, Boolean.FALSE);
            BlockState lampOn = Blocks.REDSTONE_LAMP.defaultBlockState()
                .setValue(BlockStateProperties.LIT, Boolean.TRUE);
            int origTf = tfState.getLightEmission();
            int origAir = airState.getLightEmission();
            int origLampOff = lampOff.getLightEmission();
            int origLampOn = lampOn.getLightEmission();
            check(origTf == 0 && origAir == 0 && origLampOff == 0 && origLampOn == 15,
                "i1071 vanilla baseline light levels (tf=0, air=0, lamp=0/15)");

            try {
                byte[] mcntA = buildMvblOnlyMcnt(
                    new String[] { "minecraft:torchflower", "minecraft:redstone_lamp", "minecraft:no_such_block_1071" },
                    new int[] { 10, 7, 14 });
                byte[] mcntB = buildMvblOnlyMcnt(
                    new String[] { "minecraft:torchflower" },
                    new int[] { 4 });
                byte[] mcntC = buildMvblOnlyMcnt(
                    new String[] { "minecraft:torchflower" },
                    new int[] { 12 });

                long hEmpty = Mc264RegistrySwap.computeCanonicalContentHash(List.of(), null);
                long hA = Mc264RegistrySwap.computeCanonicalContentHash(List.of(), mcntA);
                long hB = Mc264RegistrySwap.computeCanonicalContentHash(List.of(), mcntB);
                check(hEmpty == 0L && hA != 0L && hB != 0L && hA != hB,
                    "i1071 canonical_content_hash distinguishes MVBL-only MCNT payloads");

                // Apply pack A via fullRebuild.
                runtime.loadContentDefs(mcntA);
                Mc264RegistrySwap.FullRebuildResult resA = Mc264ClientRegistrySwap.fullRebuild(adapter);
                check(resA.registeredCount() == 0 && resA.registryIdDigest() == 0L,
                    "i1071 MVBL-only fullRebuild adds zero registry IDs");
                check(tfState.getLightEmission() == 10, "i1071 torchflower light == 10");
                check(lampOff.getLightEmission() == 7 && lampOn.getLightEmission() == 7,
                    "i1071 all redstone_lamp states overridden to 7");
                check(airState.getLightEmission() == 0,
                    "i1071 unknown minecraft: ID does not mutate DefaultedRegistry AIR");
                check(Mc264VanillaBlockLight.activeOverrides().equals(
                        Map.of("minecraft:torchflower", 10, "minecraft:redstone_lamp", 7)),
                    "i1071 activeOverrides records only known vanilla blocks");

                // Suppress for remote vanilla server: restores exact per-state originals and survives fullRebuild.
                check(Mc264VanillaBlockLight.suppressForRemoteVanilla(), "i1071 suppressForRemoteVanilla changed");
                check(tfState.getLightEmission() == origTf
                        && lampOff.getLightEmission() == origLampOff
                        && lampOn.getLightEmission() == origLampOn,
                    "i1071 suppress restores exact per-state vanilla light");
                check(Mc264VanillaBlockLight.modifiedStateCount() == 0, "i1071 zero modified states while suppressed");
                Mc264ClientRegistrySwap.fullRebuild(adapter);
                check(tfState.getLightEmission() == origTf && lampOn.getLightEmission() == origLampOn,
                    "i1071 fullRebuild keeps vanilla light while suppressed for remote vanilla server");

                // Clearing suppression (disconnect from vanilla / same-pack Marrow join) re-applies local overrides.
                Mc264VanillaBlockLight.clearRemoteVanillaSuppression(
                    runtime.vanillaBlockLightDefs(), runtime.diagnostics());
                check(tfState.getLightEmission() == 10 && lampOff.getLightEmission() == 7,
                    "i1071 clearRemoteVanillaSuppression re-applies overrides");

                // Swap to pack B (torchflower=4, redstone_lamp removed).
                runtime.loadContentDefs(mcntB);
                Mc264ClientRegistrySwap.fullRebuild(adapter);
                check(tfState.getLightEmission() == 4, "i1071 pack swap updates torchflower to 4");
                check(lampOff.getLightEmission() == origLampOff && lampOn.getLightEmission() == origLampOn,
                    "i1071 pack swap restores removed redstone_lamp per-state originals");

                // Higher-value-wins merge when combining pack B (4) and pack C (12), then B (4) again.
                runtime.mergeExtBlockDefs(com.marrow.hostcore.McntExtDir.parse(mcntC));
                runtime.mergeExtBlockDefs(com.marrow.hostcore.McntExtDir.parse(mcntB));
                Mc264ClientRegistrySwap.fullRebuild(adapter);
                check(tfState.getLightEmission() == 12, "i1071 merged MVBL keeps higher value 12");

                // Rollback during failed fullRebuild restores original vanilla values.
                boolean threw = false;
                try {
                    Mc264RegistrySwap.fullRebuild(adapter, () -> {
                        throw new IllegalStateException("synthetic MVBL rollback");
                    });
                } catch (IllegalStateException expected) {
                    threw = true;
                }
                check(threw, "i1071 failed fullRebuild propagates");
                check(tfState.getLightEmission() == origTf && Mc264VanillaBlockLight.modifiedStateCount() == 0,
                    "i1071 failed fullRebuild rollback restores vanilla light");

                // Re-apply, then clearContentDefs + fullRebuild (disconnect / unload to vanilla).
                Mc264ClientRegistrySwap.fullRebuild(adapter);
                check(tfState.getLightEmission() == 12, "i1071 re-applied before clear");
                runtime.clearContentDefs();
                Mc264ClientRegistrySwap.fullRebuild(adapter);
                check(tfState.getLightEmission() == origTf
                        && lampOff.getLightEmission() == origLampOff
                        && lampOn.getLightEmission() == origLampOn
                        && Mc264VanillaBlockLight.modifiedStateCount() == 0
                        && Mc264VanillaBlockLight.activeOverrides().isEmpty(),
                    "i1071 clearContentDefs + fullRebuild restores all vanilla lights");
            } finally {
                runtime.clearContentDefs();
                Mc264VanillaBlockLight.reset();
            }
        }

        private static void testFullClasspathVerify() throws IOException {
            ClassLoader cl = Runner.class.getClassLoader();
            ClassHierarchyResolver resolver = ClassFileHooker.resolverFor(cl);
            List<String> common = List.of(
                Mc264Hooks.CLS_MAPPED_REGISTRY,
                Mc264Hooks.CLS_ID_MAPPER,
                Mc264Hooks.CLS_DATA_COMPONENT_INITIALIZERS,
                Mc264Hooks.CLS_STAT_TYPE,
                Mc264Hooks.CLS_CREATIVE_MODE_TABS,
                Mc264Hooks.CLS_BLOCK_STATE_BASE
            );
            for (String internal : common) {
                byte[] raw = readResource(cl, internal + ".class");
                for (boolean ded : new boolean[] { false, true }) {
                    byte[] patched = Mc264Hooks.patchClass(internal, raw, ded, resolver);
                    check(patched != null, "patched " + internal + " (ded=" + ded + ")");
                    List<VerifyError> errs = ClassFileHooker.verify(patched, resolver);
                    check(errs.isEmpty(),
                        "0 ClassFile.verify errors on " + internal + " (ded=" + ded + "): " + errs);
                }
            }
            byte[] screenRaw = readResource(cl, Mc264Hooks.CLS_CREATIVE_SCREEN + ".class");
            byte[] screenPatched = Mc264Hooks.patchClass(Mc264Hooks.CLS_CREATIVE_SCREEN, screenRaw, false, resolver);
            check(screenPatched != null, "patched CreativeModeInventoryScreen (client)");
            List<VerifyError> screenErrs = ClassFileHooker.verify(screenPatched, resolver);
            check(screenErrs.isEmpty(),
                "0 ClassFile.verify errors on CreativeModeInventoryScreen: " + screenErrs);
            byte[] prRaw = readResource(cl, Mc264Hooks.CLS_PARTICLE_RESOURCES + ".class");
            byte[] prPatched = Mc264Hooks.patchClass(Mc264Hooks.CLS_PARTICLE_RESOURCES, prRaw, false, resolver);
            check(prPatched != null, "patched ParticleResources (client)");
            List<VerifyError> prErrs = ClassFileHooker.verify(prPatched, resolver);
            check(prErrs.isEmpty(), "0 ClassFile.verify errors on ParticleResources: " + prErrs);
        }

        private static byte[] readResource(ClassLoader cl, String res) throws IOException {
            try (InputStream in = cl.getResourceAsStream(res)) {
                if (in == null) {
                    throw new IOException("Missing classpath resource: " + res);
                }
                return in.readAllBytes();
            }
        }

        private static void testCanonicalContentHash() {
            checkEq(0L, Mc264RegistrySwap.computeCanonicalContentHash(List.of(), new byte[0]),
                "empty canonical_content_hash is 0");
            checkEq(0L, Mc264RegistrySwap.computeCanonicalContentHash(null, null),
                "null canonical_content_hash is 0");
            byte[] mcnt = "MCNT-sample".getBytes(StandardCharsets.UTF_8);
            var a = new Mc264RegistrySwap.ModIdVersion("alpha", "1.0.0");
            var b = new Mc264RegistrySwap.ModIdVersion("beta", "2.3.4");
            long h1 = Mc264RegistrySwap.computeCanonicalContentHash(List.of(a, b), mcnt);
            long h2 = Mc264RegistrySwap.computeCanonicalContentHash(List.of(b, a), mcnt);
            check(h1 != 0L && h1 == h2, "canonical_content_hash is independent of mod order");
            long hVer = Mc264RegistrySwap.computeCanonicalContentHash(
                List.of(a, new Mc264RegistrySwap.ModIdVersion("beta", "2.3.5")), mcnt);
            check(hVer != h1, "canonical_content_hash changes on version change");
            long hMcnt = Mc264RegistrySwap.computeCanonicalContentHash(
                List.of(a, b), "MCNT-other".getBytes(StandardCharsets.UTF_8));
            check(hMcnt != h1, "canonical_content_hash changes on MCNT change");
            long hSplit1 = Mc264RegistrySwap.computeCanonicalContentHash(
                List.of(new Mc264RegistrySwap.ModIdVersion("ab", "c")), null);
            long hSplit2 = Mc264RegistrySwap.computeCanonicalContentHash(
                List.of(new Mc264RegistrySwap.ModIdVersion("a", "bc")), null);
            check(hSplit1 != hSplit2, "canonical_content_hash avoids id/version boundary collision");
        }

        private static void applyAllPendingComponents(HolderLookup.Provider lookup) {
            for (DataComponentInitializers.PendingComponents<?> pending
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(lookup)) {
                pending.apply();
            }
        }

        private static void assertAllSixFrozen(String label) {
            check(((MarrowRegistryReset) (Object) BuiltInRegistries.BLOCK).marrow$isFrozen(),
                "BLOCK frozen " + label);
            check(((MarrowRegistryReset) (Object) BuiltInRegistries.ITEM).marrow$isFrozen(),
                "ITEM frozen " + label);
            check(((MarrowRegistryReset) (Object) BuiltInRegistries.ENTITY_TYPE).marrow$isFrozen(),
                "ENTITY_TYPE frozen " + label);
            check(((MarrowRegistryReset) (Object) BuiltInRegistries.SOUND_EVENT).marrow$isFrozen(),
                "SOUND_EVENT frozen " + label);
            check(((MarrowRegistryReset) (Object) BuiltInRegistries.CREATIVE_MODE_TAB).marrow$isFrozen(),
                "CREATIVE_MODE_TAB frozen " + label);
            check(((MarrowRegistryReset) (Object) BuiltInRegistries.MOB_EFFECT).marrow$isFrozen(),
                "MOB_EFFECT frozen " + label);
            check(((MarrowRegistryReset) (Object) BuiltInRegistries.PARTICLE_TYPE).marrow$isFrozen(),
                "PARTICLE_TYPE frozen " + label);
            check(((MarrowRegistryReset) (Object) BuiltInClientRegistries.ENTITY_RENDERER).marrow$isFrozen(),
                "ENTITY_RENDERER frozen " + label);
            check(((MarrowRegistryReset) (Object) BuiltInClientRegistries.PARTICLE_PROVIDER).marrow$isFrozen(),
                "PARTICLE_PROVIDER frozen " + label);
        }

        private static void assertExactVanillaSizes(
            int vBlocks, int vItems, int vEntities, int vSounds, int vTabs,
            int vRenderers, int vStates, int vDci, int vByBlock, String label
        ) {
            checkEq(vBlocks, BuiltInRegistries.BLOCK.size(), "BLOCK size " + label);
            checkEq(vItems, BuiltInRegistries.ITEM.size(), "ITEM size " + label);
            checkEq(vEntities, BuiltInRegistries.ENTITY_TYPE.size(), "ENTITY_TYPE size " + label);
            checkEq(vSounds, BuiltInRegistries.SOUND_EVENT.size(), "SOUND_EVENT size " + label);
            checkEq(vTabs, BuiltInRegistries.CREATIVE_MODE_TAB.size(), "CREATIVE_MODE_TAB size " + label);
            checkEq(vRenderers, BuiltInClientRegistries.ENTITY_RENDERER.size(), "ENTITY_RENDERER size " + label);
            checkEq(vStates, Block.BLOCK_STATE_REGISTRY.size(), "BLOCK_STATE_REGISTRY size " + label);
            checkEq(vDci, ((MarrowListReset) (Object) BuiltInRegistries.DATA_COMPONENT_INITIALIZERS).marrow$size(),
                "DCI size " + label);
            checkEq(vByBlock, Item.BY_BLOCK.size(), "Item.BY_BLOCK size " + label);
            Mc264RegistrySwap.VanillaSnapshot vs = Mc264RegistrySwap.vanillaSnapshot();
            checkEq(vs.mobEffect().count(), BuiltInRegistries.MOB_EFFECT.size(), "MOB_EFFECT size " + label);
            checkEq(vs.particleType().count(), BuiltInRegistries.PARTICLE_TYPE.size(), "PARTICLE_TYPE size " + label);
            Mc264RegistrySwap.RegistrySnapshot pps = Mc264ClientRegistrySwap.vanillaParticleProviderSnapshot();
            checkEq(pps.count(), BuiltInClientRegistries.PARTICLE_PROVIDER.size(), "PARTICLE_PROVIDER size " + label);
        }

        private static byte[] buildSingleBoxMsh2(
            int blockIdx, int stateKey, int channel,
            int minX, int minY, int minZ, int maxX, int maxY, int maxZ
        ) {
            int poolOff = Msh2ShapeReader.HEADER_BYTES + Msh2ShapeReader.INDEX_ENTRY_BYTES;
            int crcOff = poolOff + Msh2ShapeReader.BOX_BYTES;
            byte[] buf = new byte[crcOff + Msh2ShapeReader.CRC_BYTES];
            ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0, Msh2ShapeReader.MAGIC);
            bb.putShort(4, (short) Msh2ShapeReader.VERSION);
            bb.putShort(6, (short) 0);
            bb.putInt(8, 1);
            bb.putInt(12, 1);
            int rec = Msh2ShapeReader.HEADER_BYTES;
            bb.putInt(rec, blockIdx);
            bb.putShort(rec + 4, (short) stateKey);
            bb.put(rec + 6, (byte) channel);
            bb.put(rec + 7, (byte) 0);
            bb.putInt(rec + 8, 0);
            bb.putInt(rec + 12, 1);
            bb.putShort(poolOff, (short) minX);
            bb.putShort(poolOff + 2, (short) minY);
            bb.putShort(poolOff + 4, (short) minZ);
            bb.putShort(poolOff + 6, (short) maxX);
            bb.putShort(poolOff + 8, (short) maxY);
            bb.putShort(poolOff + 10, (short) maxZ);
            CRC32 crc = new CRC32();
            crc.update(buf, 0, crcOff);
            bb.putInt(crcOff, (int) crc.getValue());
            return buf;
        }
    }

    /** Minimal {@code MCNT} v1 binary encoder for test packs. */
    private static final class McntBuilder {
        private record Blk(String id, int stateBits) {}
        private record Itm(String id, int maxStack, int durability, int category, int harvestTier,
                           float miningSpeed, int blockId, int tabId) {}
        private record Ent(String id) {}
        private record Eff(String id, int color, int category, boolean instant, int tickInterval, int flags) {}
        private record Snd(String id, float range, int flags) {}
        private record Prt(String id, int colorRgba, float size, float gravity, int lifetime, int flags) {}
        private record Tab(String id, String title, int iconItemId, int sortOrder) {}
        private record Base(int blockIdx, int kind, String of) {}
        private record Meta(int itemIdx, String repair, String asset, String sound) {}

        private final List<Blk> blocks = new ArrayList<>();
        private final List<Itm> items = new ArrayList<>();
        private final List<Ent> entities = new ArrayList<>();
        private final List<Eff> effects = new ArrayList<>();
        private final List<Snd> sounds = new ArrayList<>();
        private final List<Prt> particles = new ArrayList<>();
        private final List<Tab> tabs = new ArrayList<>();
        private final List<Base> bases = new ArrayList<>();
        private final List<Meta> metas = new ArrayList<>();
        private byte[] msh2;

        McntBuilder block(String id, int stateBits) {
            blocks.add(new Blk(id, stateBits));
            return this;
        }

        McntBuilder plainItem(String id, int maxStack, int tabId) {
            items.add(new Itm(id, maxStack, 0, ItemDef88.ITEM_PLAIN, 0, 0.0f, -1, tabId));
            return this;
        }

        McntBuilder blockItem(String id, int blockId, int tabId) {
            items.add(new Itm(id, 64, 0, ItemDef88.ITEM_BLOCK_ITEM, 0, 0.0f, blockId, tabId));
            return this;
        }

        McntBuilder toolItem(String id, int durability, int harvestTier, float miningSpeed, int tabId) {
            items.add(new Itm(id, 1, durability, ItemDef88.ITEM_TOOL, harvestTier, miningSpeed, -1, tabId));
            return this;
        }

        McntBuilder entity(String id) {
            entities.add(new Ent(id));
            return this;
        }

        McntBuilder effect(String id, int color, int category, boolean instant) {
            return effect(id, color, category, instant, 0, 0);
        }

        McntBuilder effect(String id, int color, int category, boolean instant, int tickInterval, int flags) {
            effects.add(new Eff(id, color, category, instant, tickInterval, flags));
            return this;
        }

        McntBuilder sound(String id, float range, int flags) {
            sounds.add(new Snd(id, range, flags));
            return this;
        }

        McntBuilder particle(String id, int colorRgba, float size, float gravity, int lifetime, int flags) {
            particles.add(new Prt(id, colorRgba, size, gravity, lifetime, flags));
            return this;
        }

        McntBuilder tab(String id, String title, int iconItemId, int sortOrder) {
            tabs.add(new Tab(id, title, iconItemId, sortOrder));
            return this;
        }

        McntBuilder msh2(byte[] msh2Bytes) {
            this.msh2 = msh2Bytes;
            return this;
        }

        McntBuilder stairsBase(int blockIdx, String of) {
            bases.add(new Base(blockIdx, McntDefs.BLOCK_BASE_STAIRS, of));
            return this;
        }

        McntBuilder itemMeta(int itemIdx, String repair, String asset, String sound) {
            metas.add(new Meta(itemIdx, repair, asset, sound));
            return this;
        }

        byte[] build() {
            ByteArrayOutputStream pool = new ByteArrayOutputStream();
            int cursor = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
            int blkOff = cursor;
            cursor += blocks.size() * McntDefs.STRIDE_BLOCK;
            int itmOff = cursor;
            cursor += items.size() * ItemDef88.STRIDE;
            int entOff = cursor;
            cursor += entities.size() * McntDefs.STRIDE_ENTITY;
            int effOff = cursor;
            cursor += effects.size() * McntDefs.STRIDE_EFFECT;
            int sndOff = cursor;
            cursor += sounds.size() * McntDefs.STRIDE_SOUND;
            int prtOff = cursor;
            cursor += particles.size() * McntDefs.STRIDE_PARTICLE;
            int tabOff = cursor;
            cursor += tabs.size() * McntDefs.STRIDE_CREATIVE_TAB;
            int poolOff = cursor;

            int[][] blkStr = new int[blocks.size()][];
            for (int i = 0; i < blocks.size(); i++) blkStr[i] = addStr(pool, blocks.get(i).id());
            int[][] itmStr = new int[items.size()][];
            for (int i = 0; i < items.size(); i++) itmStr[i] = addStr(pool, items.get(i).id());
            int[][] entStr = new int[entities.size()][];
            for (int i = 0; i < entities.size(); i++) entStr[i] = addStr(pool, entities.get(i).id());
            int[][] effStr = new int[effects.size()][];
            for (int i = 0; i < effects.size(); i++) effStr[i] = addStr(pool, effects.get(i).id());
            int[][] sndStr = new int[sounds.size()][];
            for (int i = 0; i < sounds.size(); i++) sndStr[i] = addStr(pool, sounds.get(i).id());
            int[][] prtStr = new int[particles.size()][];
            for (int i = 0; i < particles.size(); i++) prtStr[i] = addStr(pool, particles.get(i).id());
            int[][] tabIdStr = new int[tabs.size()][];
            int[][] tabTitleStr = new int[tabs.size()][];
            for (int i = 0; i < tabs.size(); i++) {
                tabIdStr[i] = addStr(pool, tabs.get(i).id());
                tabTitleStr[i] = addStr(pool, tabs.get(i).title());
            }

            int[][] baseOfStr = new int[bases.size()][];
            for (int i = 0; i < bases.size(); i++) baseOfStr[i] = addStr(pool, bases.get(i).of());
            int[][] metaRepStr = new int[metas.size()][];
            int[][] metaAstStr = new int[metas.size()][];
            int[][] metaSndStr = new int[metas.size()][];
            for (int i = 0; i < metas.size(); i++) {
                metaRepStr[i] = addStr(pool, metas.get(i).repair());
                metaAstStr[i] = addStr(pool, metas.get(i).asset());
                metaSndStr[i] = addStr(pool, metas.get(i).sound());
            }

            byte[] poolBytes = pool.toByteArray();
            int total = poolOff + poolBytes.length;
            int msh2Off = 0;
            int mblbOff = 0;
            int mitmOff = 0;
            int flags = 0;
            if (msh2 != null && msh2.length > 0) {
                msh2Off = (total + 7) & ~7;
                total = msh2Off + msh2.length;
                flags |= Msh2ShapeReader.MCNT_FLAG_BLOCK_SHAPES_V2;
            }
            if (!bases.isEmpty()) {
                mblbOff = (total + 7) & ~7;
                total = mblbOff + McntDefs.MBLB_HEADER_BYTES + bases.size() * McntDefs.STRIDE_BLOCK_BASE;
                flags |= McntDefs.MCNT_FLAG_BLOCK_BASES;
            }
            if (!metas.isEmpty()) {
                mitmOff = (total + 7) & ~7;
                total = mitmOff + McntDefs.MITM_HEADER_BYTES + metas.size() * McntDefs.STRIDE_ITEM_META;
                flags |= McntDefs.MCNT_FLAG_ITEM_META;
            }

            ByteBuffer bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0, ItemDef88.MCNT_MAGIC);
            bb.putInt(4, ItemDef88.MCNT_VERSION);
            bb.putInt(8, flags);
            bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
            bb.putLong(16, total);
            bb.putInt(24, poolOff);
            bb.putInt(28, poolBytes.length);

            putDir(bb, McntDefs.TBL_BLOCK, blkOff, blocks.size(), McntDefs.STRIDE_BLOCK, 0);
            putDir(bb, ItemDef88.TBL_ITEM, itmOff, items.size(), ItemDef88.STRIDE, msh2Off);
            putDir(bb, McntDefs.TBL_FLUID, 0, 0, 0, mblbOff);
            putDir(bb, McntDefs.TBL_CHEMICAL, 0, 0, 0, mitmOff);
            putDir(bb, McntDefs.TBL_ENTITY, entOff, entities.size(), McntDefs.STRIDE_ENTITY, 0);
            putDir(bb, McntDefs.TBL_EFFECT, effOff, effects.size(), McntDefs.STRIDE_EFFECT, 0);
            putDir(bb, McntDefs.TBL_SOUND, sndOff, sounds.size(), McntDefs.STRIDE_SOUND, 0);
            putDir(bb, McntDefs.TBL_PARTICLE, prtOff, particles.size(), McntDefs.STRIDE_PARTICLE, 0);
            putDir(bb, McntDefs.TBL_CREATIVE_TAB, tabOff, tabs.size(), McntDefs.STRIDE_CREATIVE_TAB, 0);
            putDir(bb, McntDefs.TBL_KEYBIND, 0, 0, McntDefs.STRIDE_KEYBIND, 0);

            for (int i = 0; i < blocks.size(); i++) {
                Blk b = blocks.get(i);
                int at = blkOff + i * McntDefs.STRIDE_BLOCK;
                bb.putLong(at, Xxh64.hash(b.id()));
                bb.putInt(at + 8, blkStr[i][0]);
                bb.putInt(at + 12, blkStr[i][1]);
                bb.putFloat(at + 16, 2.0f);
                bb.putFloat(at + 20, 6.0f);
                bb.putShort(at + 30, (short) b.stateBits());
                bb.putInt(at + 32, McntDefs.BLK_OPAQUE);
            }
            for (int i = 0; i < items.size(); i++) {
                Itm it = items.get(i);
                int at = itmOff + i * ItemDef88.STRIDE;
                bb.putLong(at + ItemDef88.OFF_ID_HASH, Xxh64.hash(it.id()));
                bb.putInt(at + ItemDef88.OFF_NAME_OFF, itmStr[i][0]);
                bb.putInt(at + ItemDef88.OFF_NAME_LEN, itmStr[i][1]);
                bb.putShort(at + ItemDef88.OFF_MAX_STACK, (short) it.maxStack());
                bb.putInt(at + ItemDef88.OFF_DURABILITY, it.durability());
                bb.put(at + ItemDef88.OFF_CATEGORY, (byte) it.category());
                bb.put(at + ItemDef88.OFF_HARVEST_TIER, (byte) it.harvestTier());
                bb.putFloat(at + ItemDef88.OFF_MINING_SPEED, it.miningSpeed());
                bb.putInt(at + ItemDef88.OFF_BLOCK_ID, it.blockId());
                bb.putInt(at + ItemDef88.OFF_TAB_ID, it.tabId());
            }
            for (int i = 0; i < entities.size(); i++) {
                Ent e = entities.get(i);
                int at = entOff + i * McntDefs.STRIDE_ENTITY;
                bb.putLong(at, Xxh64.hash(e.id()));
                bb.putInt(at + 8, entStr[i][0]);
                bb.putInt(at + 12, entStr[i][1]);
                bb.putFloat(at + 16, 0.8f);
                bb.putFloat(at + 20, 0.8f);
                bb.putFloat(at + 28, 20.0f);
                bb.putInt(at + 48, McntDefs.ENT_SUMMONABLE | McntDefs.ENT_SAVEABLE);
            }
            for (int i = 0; i < effects.size(); i++) {
                Eff ef = effects.get(i);
                int at = effOff + i * McntDefs.STRIDE_EFFECT;
                bb.putLong(at, Xxh64.hash(ef.id()));
                bb.putInt(at + 8, effStr[i][0]);
                bb.putInt(at + 12, effStr[i][1]);
                bb.putInt(at + 16, ef.color());
                bb.put(at + 20, (byte) ef.category());
                bb.put(at + 21, (byte) (ef.instant() ? 1 : 0));
                bb.putInt(at + 24, ef.tickInterval());
                bb.putInt(at + 28, ef.flags());
            }
            for (int i = 0; i < particles.size(); i++) {
                Prt p = particles.get(i);
                int at = prtOff + i * McntDefs.STRIDE_PARTICLE;
                bb.putLong(at, Xxh64.hash(p.id()));
                bb.putInt(at + 8, prtStr[i][0]);
                bb.putInt(at + 12, prtStr[i][1]);
                bb.putInt(at + 16, p.colorRgba());
                bb.putFloat(at + 20, p.size());
                bb.putFloat(at + 24, p.gravity());
                bb.putShort(at + 28, (short) p.lifetime());
                bb.putInt(at + 32, 0);
                bb.putInt(at + 36, p.flags());
            }
            for (int i = 0; i < sounds.size(); i++) {
                Snd s = sounds.get(i);
                int at = sndOff + i * McntDefs.STRIDE_SOUND;
                bb.putLong(at, Xxh64.hash(s.id()));
                bb.putInt(at + 8, sndStr[i][0]);
                bb.putInt(at + 12, sndStr[i][1]);
                bb.putFloat(at + 24, 1.0f);
                bb.putFloat(at + 28, 1.0f);
                bb.putFloat(at + 32, s.range());
                bb.putInt(at + 36, s.flags());
            }
            for (int i = 0; i < tabs.size(); i++) {
                Tab t = tabs.get(i);
                int at = tabOff + i * McntDefs.STRIDE_CREATIVE_TAB;
                bb.putLong(at, Xxh64.hash(t.id()));
                bb.putInt(at + 8, tabIdStr[i][0]);
                bb.putInt(at + 12, tabIdStr[i][1]);
                bb.putInt(at + 16, tabTitleStr[i][0]);
                bb.putInt(at + 20, tabTitleStr[i][1]);
                bb.putInt(at + 24, t.iconItemId());
                bb.putShort(at + 28, (short) t.sortOrder());
            }
            bb.position(poolOff);
            bb.put(poolBytes);
            if (msh2Off > 0) {
                bb.position(msh2Off);
                bb.put(msh2);
            }
            if (mblbOff > 0) {
                bb.putInt(mblbOff, McntDefs.MBLB_MAGIC);
                bb.putInt(mblbOff + 4, bases.size());
                bb.putInt(mblbOff + 8, McntDefs.STRIDE_BLOCK_BASE);
                bb.putInt(mblbOff + 12, McntDefs.MBLB_VERSION);
                for (int i = 0; i < bases.size(); i++) {
                    Base b = bases.get(i);
                    int rec = mblbOff + McntDefs.MBLB_HEADER_BYTES + i * McntDefs.STRIDE_BLOCK_BASE;
                    bb.putInt(rec, b.blockIdx());
                    bb.put(rec + 4, (byte) b.kind());
                    bb.put(rec + 5, (byte) 0);
                    bb.putShort(rec + 6, (short) 0);
                    bb.putInt(rec + 8, baseOfStr[i][0]);
                    bb.putInt(rec + 12, baseOfStr[i][1]);
                }
            }
            if (mitmOff > 0) {
                bb.putInt(mitmOff, McntDefs.MITM_MAGIC);
                bb.putInt(mitmOff + 4, metas.size());
                bb.putInt(mitmOff + 8, McntDefs.STRIDE_ITEM_META);
                bb.putInt(mitmOff + 12, McntDefs.MITM_VERSION);
                for (int i = 0; i < metas.size(); i++) {
                    Meta m = metas.get(i);
                    int rec = mitmOff + McntDefs.MITM_HEADER_BYTES + i * McntDefs.STRIDE_ITEM_META;
                    bb.putInt(rec, m.itemIdx());
                    bb.putInt(rec + 4, 0);
                    bb.putInt(rec + 8, metaRepStr[i][0]);
                    bb.putInt(rec + 12, metaRepStr[i][1]);
                    bb.putInt(rec + 16, metaAstStr[i][0]);
                    bb.putInt(rec + 20, metaAstStr[i][1]);
                    bb.putInt(rec + 24, metaSndStr[i][0]);
                    bb.putInt(rec + 28, metaSndStr[i][1]);
                }
            }
            return bb.array();
        }

        private static void putDir(ByteBuffer bb, int tbl, int off, int count, int stride, int ext) {
            int d = ItemDef88.MCNT_HEADER_BYTES + tbl * ItemDef88.MCNT_DIR_ENTRY_BYTES;
            bb.putInt(d, count > 0 ? off : 0);
            bb.putInt(d + 4, count);
            bb.putInt(d + 8, stride);
            bb.putInt(d + 12, ext);
        }

        private static int[] addStr(ByteArrayOutputStream pool, String s) {
            if (s == null || s.isEmpty()) {
                return new int[] { 0, 0 };
            }
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            int off = pool.size();
            pool.write(b, 0, b.length);
            return new int[] { off, b.length };
        }
    }
}
