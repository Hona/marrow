package com.marrow.mc264;

import com.marrow.bridge.MarrowCreativeReset;
import com.marrow.bridge.MarrowIdMapperReset;
import com.marrow.bridge.MarrowListReset;
import com.marrow.bridge.MarrowRegistryReset;
import com.marrow.bridge.MarrowStatTypeReset;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Msh2ShapeReader;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.objects.ObjectList;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.stats.StatType;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Server-safe, zero-reflection Minecraft {@code 26.4.1} registry hot-swap engine.
 *
 * <p>Supports two modes over the {@code com.marrow.bridge} reset interfaces injected by
 * {@code Mc264Hooks} at initial class load:
 * <ul>
 *   <li>{@link #fullRebuild(Mc264Adapter)} reverts the seven shared {@link BuiltInRegistries}
 *       mutated by Marrow ({@code BLOCK}, {@code ITEM}, {@code ENTITY_TYPE}, {@code MOB_EFFECT},
 *       {@code SOUND_EVENT}, {@code PARTICLE_TYPE}, {@code CREATIVE_MODE_TAB}),
 *       {@link Block#BLOCK_STATE_REGISTRY},
 *       {@link BuiltInRegistries#DATA_COMPONENT_INITIALIZERS}, and {@link Item#BY_BLOCK} to the
 *       immutable vanilla snapshot, re-registers the active {@code MCNT} content in canonical
 *       order, binds tags to empty, and re-freezes. Never calls {@code Item.components()} or
 *       builds {@code VCAT}.</li>
 *   <li>{@link #appendContent} unfreezes only registries receiving brand-new {@code id_hash}
 *       entries across all seven shared registries with zero truncation (preserving every existing
 *       {@code wireDefId()} and {@code BlockState} numeric ID), fails closed before mutating on
 *       {@code state_bits} / block-base changes, incompatible {@code TBL_EFFECT} /
 *       {@code TBL_PARTICLE} edits or non-Marrow conflicts, or {@link Mth#ceillog2(int)}
 *       palette-bit boundary crossings, saves and restores live {@code allTags} across
 *       {@code freeze()}, and binds {@link DataComponentInitializers.PendingComponents} for newly
 *       appended entries.</li>
 * </ul>
 *
 * <p>Contains zero {@code net.minecraft.client.*} references. Client-only
 * {@code BuiltInClientRegistries.ENTITY_RENDERER}, {@code BuiltInClientRegistries.PARTICLE_PROVIDER},
 * {@code ParticleResources}, {@code CreativeModeInventoryScreen}, and {@code CreativeTabPages}
 * handling lives in {@link Mc264ClientRegistrySwap}.
 */
public final class Mc264RegistrySwap {
    private static final long APPEND_BARRIER_TIMEOUT_MS = 30_000L;
    private static final long APPEND_BARRIER_SLICE_MS = 100L;
    private static final long APPEND_BARRIER_GRACE_MS = 5_000L;
    private static final long STATE_COUNT_OVERFLOW = (long) Integer.MAX_VALUE + 1L;
    private static final int BARRIER_PENDING = 0;
    private static final int BARRIER_RUNNING = 1;
    private static final int BARRIER_CANCELLED = 2;

    private static final Object SNAPSHOT_LOCK = new Object();
    private static final Object SWAP_LOCK = new Object();
    private static final ConcurrentHashMap<String, Integer> VANILLA_FLOOR_BY_KEY = new ConcurrentHashMap<>();

    private static volatile VanillaSnapshot vanillaSnapshot;
    private static volatile boolean appendModeDirty;

    private Mc264RegistrySwap() {}

    /** Immutable pre-freeze snapshot of a single {@link MappedRegistry}. */
    public record RegistrySnapshot(
        String key,
        int count,
        boolean intrusive,
        Object lifecycle,
        Set<?> frozenTagKeys
    ) {
        public RegistrySnapshot {
            Objects.requireNonNull(key, "key");
            if (count < 0) {
                throw new IllegalArgumentException("count must be non-negative: " + count);
            }
            frozenTagKeys = frozenTagKeys == null ? Set.of() : frozenTagKeys;
        }
    }

    /** Immutable vanilla-only snapshot of all shared registries and side tables mutated by Marrow. */
    public record VanillaSnapshot(
        RegistrySnapshot block,
        RegistrySnapshot item,
        RegistrySnapshot entityType,
        RegistrySnapshot mobEffect,
        RegistrySnapshot potion,
        RegistrySnapshot soundEvent,
        RegistrySnapshot particleType,
        RegistrySnapshot creativeModeTab,
        int blockStateCount,
        int dataComponentInitializerCount,
        Set<Block> byBlockKeys
    ) {
        public VanillaSnapshot {
            Objects.requireNonNull(block, "block");
            Objects.requireNonNull(item, "item");
            Objects.requireNonNull(entityType, "entityType");
            Objects.requireNonNull(mobEffect, "mobEffect");
            Objects.requireNonNull(potion, "potion");
            Objects.requireNonNull(soundEvent, "soundEvent");
            Objects.requireNonNull(particleType, "particleType");
            Objects.requireNonNull(creativeModeTab, "creativeModeTab");
            Objects.requireNonNull(byBlockKeys, "byBlockKeys");
        }
    }

    /** Outcome of a {@link #fullRebuild} transition. */
    public record FullRebuildResult(
        int registeredCount,
        int prunedStats,
        long packEpoch,
        long registryIdDigest
    ) {}

    /**
     * Parsed single-slot {@code MCNT} payload (with optional {@code MSHP}/{@code MSH2} shapes,
     * {@code MBSP} flag, and slot-local {@code MITM} {@link McntDefs.ItemMeta} entries).
     */
    public record SlotContent(
        McntDefs.BlockDef[] blocks,
        ItemDef88[] items,
        McntDefs.EntityDef[] entities,
        McntDefs.EffectDef[] effects,
        McntDefs.SoundDef[] sounds,
        McntDefs.ParticleDef[] particles,
        McntDefs.CreativeTabDef[] creativeTabs,
        Msh2ShapeReader shapes,
        boolean hasMbsp,
        Map<Integer, McntDefs.ItemMeta> itemMeta,
        Map<Integer, List<McntDefs.ItemTooltipLine>> itemTooltips
    ) {
        /** Empty slot content with zero entries. */
        public static final SlotContent EMPTY = new SlotContent(
            new McntDefs.BlockDef[0],
            new ItemDef88[0],
            new McntDefs.EntityDef[0],
            new McntDefs.EffectDef[0],
            new McntDefs.SoundDef[0],
            new McntDefs.ParticleDef[0],
            new McntDefs.CreativeTabDef[0],
            null,
            false,
            Map.of(),
            Map.of()
        );

        public SlotContent {
            blocks = blocks == null ? new McntDefs.BlockDef[0] : blocks.clone();
            items = items == null ? new ItemDef88[0] : items.clone();
            entities = entities == null ? new McntDefs.EntityDef[0] : entities.clone();
            effects = effects == null ? new McntDefs.EffectDef[0] : effects.clone();
            sounds = sounds == null ? new McntDefs.SoundDef[0] : sounds.clone();
            particles = particles == null ? new McntDefs.ParticleDef[0] : particles.clone();
            creativeTabs = creativeTabs == null ? new McntDefs.CreativeTabDef[0] : creativeTabs.clone();
            itemMeta = itemMeta == null ? Map.of() : Map.copyOf(itemMeta);
            itemTooltips = itemTooltips == null ? Map.of() : Map.copyOf(itemTooltips);
        }

        /** Convenience constructor without {@code TBL_EFFECT} or {@code TBL_PARTICLE} tables. */
        public SlotContent(
            McntDefs.BlockDef[] blocks,
            ItemDef88[] items,
            McntDefs.EntityDef[] entities,
            McntDefs.SoundDef[] sounds,
            McntDefs.CreativeTabDef[] creativeTabs,
            Msh2ShapeReader shapes,
            boolean hasMbsp,
            Map<Integer, McntDefs.ItemMeta> itemMeta,
            Map<Integer, List<McntDefs.ItemTooltipLine>> itemTooltips
        ) {
            this(blocks, items, entities, null, sounds, null, creativeTabs, shapes, hasMbsp, itemMeta, itemTooltips);
        }

        /** Convenience constructor without effects, particles, or {@code MTTP} static item tooltips. */
        public SlotContent(
            McntDefs.BlockDef[] blocks,
            ItemDef88[] items,
            McntDefs.EntityDef[] entities,
            McntDefs.SoundDef[] sounds,
            McntDefs.CreativeTabDef[] creativeTabs,
            Msh2ShapeReader shapes,
            boolean hasMbsp,
            Map<Integer, McntDefs.ItemMeta> itemMeta
        ) {
            this(blocks, items, entities, sounds, creativeTabs, shapes, hasMbsp, itemMeta, Map.of());
        }

        /** Convenience constructor without effects, particles, or {@code MITM} item metadata. */
        public SlotContent(
            McntDefs.BlockDef[] blocks,
            ItemDef88[] items,
            McntDefs.EntityDef[] entities,
            McntDefs.SoundDef[] sounds,
            McntDefs.CreativeTabDef[] creativeTabs,
            Msh2ShapeReader shapes,
            boolean hasMbsp
        ) {
            this(blocks, items, entities, sounds, creativeTabs, shapes, hasMbsp, Map.of());
        }

        /** Returns {@code true} when all seven registry tables are empty. */
        public boolean isEmpty() {
            return blocks.length == 0
                && items.length == 0
                && entities.length == 0
                && effects.length == 0
                && sounds.length == 0
                && particles.length == 0
                && creativeTabs.length == 0;
        }

        /** Returns the set of all declared {@code namespace:path} IDs across all seven tables. */
        public Set<String> allIds() {
            LinkedHashSet<String> out = new LinkedHashSet<>();
            for (McntDefs.BlockDef b : blocks) {
                if (!b.id().isEmpty()) {
                    out.add(b.id());
                }
            }
            for (ItemDef88 it : items) {
                if (!it.id.isEmpty()) {
                    out.add(it.id);
                }
            }
            for (McntDefs.EntityDef e : entities) {
                if (!e.id.isEmpty()) {
                    out.add(e.id);
                }
            }
            for (McntDefs.EffectDef ef : effects) {
                if (!ef.id.isEmpty()) {
                    out.add(ef.id);
                }
            }
            for (McntDefs.SoundDef s : sounds) {
                if (!s.id().isEmpty()) {
                    out.add(s.id());
                }
            }
            for (McntDefs.ParticleDef p : particles) {
                if (!p.id().isEmpty()) {
                    out.add(p.id());
                }
            }
            for (McntDefs.CreativeTabDef t : creativeTabs) {
                if (!t.id().isEmpty()) {
                    out.add(t.id());
                }
            }
            return Collections.unmodifiableSet(out);
        }
    }

    /** Outcome of an {@link #appendContent} operation. */
    public record AppendResult(
        boolean ok,
        boolean needsRestart,
        String reason,
        int addedBlocks,
        int addedItems,
        int addedEntities,
        int addedEffects,
        int addedSounds,
        int addedParticles,
        int addedTabs,
        int addedBlockStates,
        List<String> retainedIds,
        List<EntityType<MarrowEntity>> newEntities,
        List<ParticleType<?>> newParticles,
        long packEpoch,
        long registryIdDigest
    ) {
        public AppendResult {
            reason = reason == null ? "" : reason;
            retainedIds = retainedIds == null ? List.of() : List.copyOf(retainedIds);
            newEntities = newEntities == null ? List.of() : List.copyOf(newEntities);
            newParticles = newParticles == null ? List.of() : List.copyOf(newParticles);
        }

        /** Total number of newly registered entries across all seven shared registries. */
        public int totalAdded() {
            return addedBlocks + addedItems + addedEntities + addedEffects + addedSounds + addedParticles + addedTabs;
        }

        static AppendResult rejected(boolean needsRestart, String reason, List<String> retainedIds, long packEpoch) {
            return new AppendResult(
                false, needsRestart, reason, 0, 0, 0, 0, 0, 0, 0, 0,
                retainedIds, List.of(), List.of(), packEpoch,
                vanillaSnapshot != null ? computeRegistryIdDigest() : 0L
            );
        }
    }

    /** Canonical {@code (id, version)} pair for a {@code .Both}-sided mod. */
    public record ModIdVersion(String id, String version) {
        public ModIdVersion {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(version, "version");
        }
    }

    // -----------------------------------------------------------------------
    // Snapshot capture and instrumentation checks
    // -----------------------------------------------------------------------

    /**
     * Returns {@code true} when {@link MappedRegistry}, {@link Block#BLOCK_STATE_REGISTRY}, and
     * {@link BuiltInRegistries#DATA_COMPONENT_INITIALIZERS} carry the {@code premain}-injected
     * reset interfaces.
     */
    public static boolean isInstrumented() {
        return BuiltInRegistries.BLOCK instanceof MarrowRegistryReset
            && Block.BLOCK_STATE_REGISTRY instanceof MarrowIdMapperReset
            && BuiltInRegistries.DATA_COMPONENT_INITIALIZERS instanceof MarrowListReset;
    }

    /** Returns the captured vanilla-only snapshot, or {@code null} if not yet captured. */
    public static VanillaSnapshot vanillaSnapshot() {
        return vanillaSnapshot;
    }

    /** Returns {@code true} when {@link #appendContent} has mutated registries since the last {@link #fullRebuild}. */
    public static boolean isAppendModeDirty() {
        return appendModeDirty;
    }

    /**
     * Captures the immutable vanilla-only snapshot of the five shared registries and side tables
     * exactly once, before {@link Mc264Adapter#registerLoadedContent()} runs.
     *
     * <p>Safe across {@code BuiltinRegistryBuilder.bootStrap()} running twice on the client (once
     * for {@link BuiltInRegistries}, once for {@code BuiltInClientRegistries}). Returns
     * {@code null} when running without the {@code premain} bytecode transformer or before
     * {@link BuiltInRegistries#BLOCK} is populated.
     */
    public static VanillaSnapshot captureVanillaSnapshotOnce() {
        VanillaSnapshot existing = vanillaSnapshot;
        if (existing != null) {
            return existing;
        }
        synchronized (SNAPSHOT_LOCK) {
            if (vanillaSnapshot != null) {
                return vanillaSnapshot;
            }
            if (BuiltInRegistries.BLOCK.size() == 0 || !isInstrumented()) {
                return null;
            }
            RegistrySnapshot block = snapshotRegistry(BuiltInRegistries.BLOCK);
            RegistrySnapshot item = snapshotRegistry(BuiltInRegistries.ITEM);
            RegistrySnapshot entityType = snapshotRegistry(BuiltInRegistries.ENTITY_TYPE);
            RegistrySnapshot mobEffect = snapshotRegistry(BuiltInRegistries.MOB_EFFECT);
            RegistrySnapshot potion = snapshotRegistry(BuiltInRegistries.POTION);
            Mc264FlowerPots.captureVanillaOnce();
            RegistrySnapshot soundEvent = snapshotRegistry(BuiltInRegistries.SOUND_EVENT);
            RegistrySnapshot particleType = snapshotRegistry(BuiltInRegistries.PARTICLE_TYPE);
            RegistrySnapshot creativeTab = snapshotRegistry(BuiltInRegistries.CREATIVE_MODE_TAB);
            int stateCount = requireIdMapperReset(Block.BLOCK_STATE_REGISTRY).marrow$backingSize();
            int dciCount = requireListReset(BuiltInRegistries.DATA_COMPONENT_INITIALIZERS).marrow$size();
            Set<Block> byBlock = Collections.newSetFromMap(new IdentityHashMap<>(Item.BY_BLOCK.size() * 2));
            byBlock.addAll(Item.BY_BLOCK.keySet());
            VanillaSnapshot snap = new VanillaSnapshot(
                block, item, entityType, mobEffect, potion, soundEvent, particleType, creativeTab,
                stateCount, dciCount, Collections.unmodifiableSet(byBlock)
            );
            registerVanillaFloor(block);
            registerVanillaFloor(item);
            registerVanillaFloor(entityType);
            registerVanillaFloor(mobEffect);
            registerVanillaFloor(potion);
            registerVanillaFloor(soundEvent);
            registerVanillaFloor(particleType);
            registerVanillaFloor(creativeTab);
            vanillaSnapshot = snap;
            return snap;
        }
    }

    static void registerVanillaFloor(RegistrySnapshot snap) {
        if (snap != null) {
            VANILLA_FLOOR_BY_KEY.putIfAbsent(snap.key(), Integer.valueOf(snap.count()));
        }
    }

    /** Captures a pre-freeze snapshot of {@code registry}. Fails closed if already frozen or unpatched. */
    public static RegistrySnapshot snapshotRegistry(Registry<?> registry) {
        Objects.requireNonNull(registry, "registry");
        MarrowRegistryReset reset = requireRegistryReset(registry);
        String key = registry.key().identifier().toString();
        if (reset.marrow$isFrozen()) {
            throw new IllegalStateException("Cannot capture vanilla snapshot after registry is frozen: " + key);
        }
        return new RegistrySnapshot(
            key,
            registry.size(),
            reset.marrow$isIntrusive(),
            reset.marrow$lifecycle(),
            reset.marrow$frozenTagKeys()
        );
    }

    static VanillaSnapshot requireVanillaSnapshot() {
        VanillaSnapshot snap = vanillaSnapshot;
        if (snap == null) {
            if (!isInstrumented()) {
                throw new IllegalStateException(
                    "Registry hot-swap unavailable: MappedRegistry/IdMapper/DataComponentInitializers "
                        + "were not transformed by HostCoreAgent in premain");
            }
            throw new IllegalStateException("Vanilla registry snapshot was not captured before first freeze");
        }
        return snap;
    }

    // -----------------------------------------------------------------------
    // Low-level registry lifecycle helpers (shared with Mc264ClientRegistrySwap)
    // -----------------------------------------------------------------------

    /**
     * Reverts {@code registry} in place to {@code snap} and leaves it unfrozen for registration.
     * Rejects mismatched registry keys and snapshots that would truncate below a captured vanilla
     * count (protecting vanilla entries and {@code DefaultedMappedRegistry.defaultValue}).
     */
    public static void revertAndUnfreeze(Registry<?> registry, RegistrySnapshot snap) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(snap, "snap");
        String actualKey = registry.key().identifier().toString();
        if (!actualKey.equals(snap.key())) {
            throw new IllegalArgumentException(
                "Registry snapshot key mismatch: expected " + actualKey + ", got " + snap.key());
        }
        Integer floor = VANILLA_FLOOR_BY_KEY.get(actualKey);
        if (floor != null && snap.count() < floor.intValue()) {
            throw new IllegalArgumentException(
                "Refusing to truncate registry " + actualKey + " below vanilla count: "
                    + snap.count() + " < " + floor.intValue());
        }
        requireRegistryReset(registry).marrow$revertAndUnfreeze(
            snap.count(), snap.intrusive(), snap.lifecycle(), snap.frozenTagKeys());
    }

    /** Binds all {@code frozenTags} entries to empty and freezes {@code registry}. */
    public static void freezeWithEmptyTags(Registry<?> registry) {
        Objects.requireNonNull(registry, "registry");
        if (!(registry instanceof MappedRegistry<?> mapped)) {
            throw new IllegalArgumentException("Expected MappedRegistry, got " + registry.getClass().getName());
        }
        mapped.bindAllTagsToEmpty();
        mapped.freeze();
    }

    /**
     * Unfreezes {@code registry} with zero truncation ({@code keepCount = registry.size()}) and
     * returns its previously bound {@code allTags} opaque handle (or {@code null} if unbound).
     */
    public static Object unfreezeForAppend(Registry<?> registry, boolean intrusive) {
        Objects.requireNonNull(registry, "registry");
        MarrowRegistryReset reset = requireRegistryReset(registry);
        Object savedTags = reset.marrow$captureBoundTags();
        reset.marrow$revertAndUnfreeze(registry.size(), intrusive, null, null);
        return savedTags;
    }

    /**
     * Freezes {@code registry} after an append-only registration, binding only newly created
     * unbound {@code frozenTags} to empty and restoring {@code savedTags} (plus per-holder tags).
     */
    public static void freezeAfterAppend(Registry<?> registry, Object savedTags) {
        Objects.requireNonNull(registry, "registry");
        MarrowRegistryReset reset = requireRegistryReset(registry);
        reset.marrow$bindUnboundFrozenTagsToEmpty();
        registry.freeze();
        reset.marrow$restoreBoundTags(savedTags);
    }

    /** Rebuilds {@code registry}'s lazy {@code DataComponentLookup} from its current {@code byId} list. */
    public static void refreshComponentLookup(Registry<?> registry) {
        Objects.requireNonNull(registry, "registry");
        requireRegistryReset(registry).marrow$rebuildComponentLookup();
    }

    /** Prunes cached entries whose keys are no longer registered across every {@link StatType}. */
    public static int pruneAllStatTypes() {
        int removed = 0;
        for (StatType<?> statType : BuiltInRegistries.STAT_TYPE) {
            if (!(statType instanceof MarrowStatTypeReset reset)) {
                throw new IllegalStateException(
                    "StatType was not transformed with MarrowStatTypeReset in premain");
            }
            removed += reset.marrow$pruneUnregistered();
        }
        return removed;
    }

    // -----------------------------------------------------------------------
    // Mode 1: FULL_REBUILD
    // -----------------------------------------------------------------------

    /**
     * Performs a full rebuild of the five shared registries and side tables from the content
     * currently loaded in {@code adapter.runtime()}.
     *
     * <p>On a client, call {@link Mc264ClientRegistrySwap#fullRebuild(Mc264Adapter)} (or follow
     * this call with {@link Mc264ClientRegistrySwap#resetClient(Mc264Adapter)}) so
     * {@code ENTITY_RENDERER}, {@code CreativeModeInventoryScreen}, and {@code CreativeTabPages}
     * are also reset.
     */
    public static FullRebuildResult fullRebuild(Mc264Adapter adapter) {
        return fullRebuild(adapter, null, null);
    }

    /**
     * Performs a full rebuild of the five shared registries, invoking {@code afterSharedRebuild}
     * (when non-null) while holding the swap lock right after freezing shared registries and
     * before bumping {@code packEpoch}. If either shared rebuild or {@code afterSharedRebuild}
     * throws, shared registries are rolled back to frozen vanilla.
     */
    public static FullRebuildResult fullRebuild(Mc264Adapter adapter, Runnable afterSharedRebuild) {
        return fullRebuild(adapter, afterSharedRebuild, null);
    }

    /**
     * Performs a full rebuild of the five shared registries, invoking {@code afterSharedRebuild}
     * on success and {@code onRollback} when rolling back to frozen vanilla after any failure so
     * shared and client registries never diverge.
     */
    public static FullRebuildResult fullRebuild(
        Mc264Adapter adapter,
        Runnable afterSharedRebuild,
        Runnable onRollback
    ) {
        Objects.requireNonNull(adapter, "adapter");
        VanillaSnapshot snap = requireVanillaSnapshot();
        synchronized (SWAP_LOCK) {
            int registered;
            int pruned;
            try {
                adapter.resetForFullRegistryRebuild();
                revertSharedToVanilla(snap);
                registered = adapter.registerLoadedContent();
                freezeAllSharedWithEmptyTags();
                pruned = pruneAllStatTypes();
                MarrowCreativeReset.resetTabsCache();
                if (afterSharedRebuild != null) {
                    afterSharedRebuild.run();
                }
            } catch (RuntimeException | Error failure) {
                // Roll back each registry and cleanup step independently so one failure cannot
                // leave remaining registries unfrozen or split-brain with client state.
                rollbackSharedToVanillaIsolated(failure, adapter, snap);
                appendModeDirty = false;
                runRollbackStep(failure, Mc264RegistrySwap::pruneAllStatTypes);
                runRollbackStep(failure, MarrowCreativeReset::resetTabsCache);
                if (onRollback != null) {
                    runRollbackStep(failure, onRollback);
                }
                runRollbackStep(failure, () -> {
                    adapter.runtime().bumpPackEpoch();
                    adapter.invalidateRegistryCachesForAppend();
                });
                throw failure;
            }
            appendModeDirty = false;
            long epoch = adapter.runtime().bumpPackEpoch();
            adapter.invalidateRegistryCachesForAppend();
            long digest = computeRegistryIdDigest();
            return new FullRebuildResult(registered, pruned, epoch, digest);
        }
    }

    private static void rollbackSharedToVanillaIsolated(
        Throwable primary,
        Mc264Adapter adapter,
        VanillaSnapshot snap
    ) {
        runRollbackStep(primary, adapter::resetForFullRegistryRebuild);
        runRollbackStep(primary, () -> Item.BY_BLOCK.keySet().retainAll(snap.byBlockKeys()));
        rollbackRegistryToVanilla(primary, BuiltInRegistries.BLOCK, snap.block());
        runRollbackStep(primary,
            () -> requireIdMapperReset(Block.BLOCK_STATE_REGISTRY).marrow$truncate(snap.blockStateCount()));
        rollbackRegistryToVanilla(primary, BuiltInRegistries.ITEM, snap.item());
        runRollbackStep(primary,
            () -> requireListReset(BuiltInRegistries.DATA_COMPONENT_INITIALIZERS)
                .marrow$truncate(snap.dataComponentInitializerCount()));
        rollbackRegistryToVanilla(primary, BuiltInRegistries.ENTITY_TYPE, snap.entityType());
        runRollbackStep(primary, Mc264FlowerPots::revertToVanilla);
        runRollbackStep(primary, Mc264VanillaBlockLight::revertToVanilla);
        rollbackRegistryToVanilla(primary, BuiltInRegistries.POTION, snap.potion());
        rollbackRegistryToVanilla(primary, BuiltInRegistries.MOB_EFFECT, snap.mobEffect());
        rollbackRegistryToVanilla(primary, BuiltInRegistries.SOUND_EVENT, snap.soundEvent());
        rollbackRegistryToVanilla(primary, BuiltInRegistries.PARTICLE_TYPE, snap.particleType());
        rollbackRegistryToVanilla(primary, BuiltInRegistries.CREATIVE_MODE_TAB, snap.creativeModeTab());
    }

    private static void rollbackRegistryToVanilla(Throwable primary, Registry<?> registry, RegistrySnapshot snap) {
        runRollbackStep(primary, () -> {
            revertAndUnfreeze(registry, snap);
            freezeWithEmptyTags(registry);
        });
        runRollbackStep(primary, () -> {
            if (!requireRegistryReset(registry).marrow$isFrozen()) {
                freezeWithEmptyTags(registry);
            }
        });
    }

    private static void rollbackAppendRegistry(
        Throwable primary,
        Registry<?> registry,
        int preCount,
        boolean intrusive,
        Object preLifecycle,
        Set<?> preFrozenTags,
        Object savedTags
    ) {
        runRollbackStep(primary, () -> {
            requireRegistryReset(registry).marrow$revertAndUnfreeze(preCount, intrusive, preLifecycle, preFrozenTags);
            freezeAfterAppend(registry, savedTags);
        });
        runRollbackStep(primary, () -> {
            if (!requireRegistryReset(registry).marrow$isFrozen()) {
                freezeAfterAppend(registry, savedTags);
            }
        });
    }

    static void runRollbackStep(Throwable primary, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException | Error rollbackErr) {
            primary.addSuppressed(rollbackErr);
        }
    }

    private static void revertSharedToVanilla(VanillaSnapshot snap) {
        Item.BY_BLOCK.keySet().retainAll(snap.byBlockKeys());
        revertAndUnfreeze(BuiltInRegistries.BLOCK, snap.block());
        revertAndUnfreeze(BuiltInRegistries.ITEM, snap.item());
        revertAndUnfreeze(BuiltInRegistries.ENTITY_TYPE, snap.entityType());
        Mc264FlowerPots.revertToVanilla();
        Mc264VanillaBlockLight.revertToVanilla();
        revertAndUnfreeze(BuiltInRegistries.POTION, snap.potion());
        revertAndUnfreeze(BuiltInRegistries.MOB_EFFECT, snap.mobEffect());
        revertAndUnfreeze(BuiltInRegistries.SOUND_EVENT, snap.soundEvent());
        revertAndUnfreeze(BuiltInRegistries.PARTICLE_TYPE, snap.particleType());
        revertAndUnfreeze(BuiltInRegistries.CREATIVE_MODE_TAB, snap.creativeModeTab());
        requireIdMapperReset(Block.BLOCK_STATE_REGISTRY).marrow$truncate(snap.blockStateCount());
        requireListReset(BuiltInRegistries.DATA_COMPONENT_INITIALIZERS)
            .marrow$truncate(snap.dataComponentInitializerCount());
    }

    private static void freezeAllSharedWithEmptyTags() {
        freezeWithEmptyTags(BuiltInRegistries.BLOCK);
        freezeWithEmptyTags(BuiltInRegistries.ITEM);
        freezeWithEmptyTags(BuiltInRegistries.ENTITY_TYPE);
        freezeWithEmptyTags(BuiltInRegistries.MOB_EFFECT);
        freezeWithEmptyTags(BuiltInRegistries.POTION);
        freezeWithEmptyTags(BuiltInRegistries.SOUND_EVENT);
        freezeWithEmptyTags(BuiltInRegistries.PARTICLE_TYPE);
        freezeWithEmptyTags(BuiltInRegistries.CREATIVE_MODE_TAB);
    }

    // -----------------------------------------------------------------------
    // Mode 2: APPEND_ONLY
    // -----------------------------------------------------------------------

    /**
     * Parses a single slot's raw {@code SECT_CONTENT_DEFS} ({@code MCNT} v1) bytes, including
     * optional {@code MBLB}, {@code MSET}, {@code MSHP}, {@code MSH2}, and the {@code MBSP} flag.
     * Returns {@link SlotContent#EMPTY} for empty input or a valid {@code MTAG} v1 tag table,
     * and throws {@link IllegalArgumentException} on corrupt or unknown payloads.
     */
    public static SlotContent parseMcnt(byte[] mcntRaw) {
        if (mcntRaw == null || mcntRaw.length == 0 || HostCoreRuntime.isValidMtagV1(mcntRaw)) {
            return SlotContent.EMPTY;
        }
        if (mcntRaw.length < ItemDef88.MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("MCNT too short: " + mcntRaw.length);
        }
        int magic = readLe32(mcntRaw, 0);
        if (magic != ItemDef88.MCNT_MAGIC) {
            throw new IllegalArgumentException("Invalid MCNT magic: 0x" + Integer.toHexString(magic));
        }
        int flags = readLe32(mcntRaw, 8);
        McntDefs.BlockDef[] blocks = McntDefs.decodeBlocksFromMcnt(mcntRaw, 0);
        ItemDef88[] items = ItemDef88.decodeTableFromMcnt(mcntRaw, 0);
        McntDefs.EntityDef[] entities = McntDefs.parseEntities(mcntRaw, 0);
        McntDefs.EffectDef[] effects = McntDefs.parseEffects(mcntRaw, 0);
        McntDefs.SoundDef[] sounds = McntDefs.parseSounds(mcntRaw, 0);
        McntDefs.ParticleDef[] particles = McntDefs.parseParticles(mcntRaw, 0);
        McntDefs.CreativeTabDef[] tabs = McntDefs.parseCreativeTabs(mcntRaw, 0);
        Msh2ShapeReader shapes = Msh2ShapeReader.parseAllFromMcnt(mcntRaw);
        Map<Integer, McntDefs.ItemMeta> itemMeta = McntDefs.parseItemMeta(mcntRaw, items.length, 0);
        Map<Integer, List<McntDefs.ItemTooltipLine>> itemTooltips = McntDefs.parseItemTooltips(mcntRaw, items.length, 0);
        boolean hasMbsp = (flags & McntDefs.MCNT_FLAG_BLOCK_STATE_PROPS) != 0;
        return new SlotContent(
            blocks, items, entities, effects, sounds, particles, tabs, shapes, hasMbsp, itemMeta, itemTooltips);
    }

    /**
     * Queries a single mounted {@code .clot} slot's {@code MCNT} section via
     * {@link HostCoreRuntime#QUERY_CLOT_SLOT_MCNT} ({@code 24}) and parses it.
     *
     * <p>Fails closed with {@link IllegalStateException} when the native backend is unbound, when
     * the sizing probe returns a negative error code, or when a non-empty section cannot be read.
     * Only a probe result of {@code 0} or a valid {@code MTAG} v1 table returns {@link SlotContent#EMPTY}.
     */
    public static SlotContent querySlotContent(HostCoreRuntime runtime, int clotSlot) {
        Objects.requireNonNull(runtime, "runtime");
        if (clotSlot < 0 || clotSlot >= HostCoreRuntime.MAX_CLOT_SLOTS) {
            throw new IllegalArgumentException(
                "clotSlot out of range 0.." + (HostCoreRuntime.MAX_CLOT_SLOTS - 1) + ": " + clotSlot);
        }
        NativeBackend backend = runtime.backend();
        if (backend == null || !backend.isBound()) {
            throw new IllegalStateException(
                "Cannot query MCNT for clot slot " + clotSlot + ": native backend is not bound");
        }
        long need = backend.query(HostCoreRuntime.QUERY_CLOT_SLOT_MCNT, clotSlot, 0L, 0L);
        if (need < 0L) {
            throw new IllegalStateException(
                "QUERY_CLOT_SLOT_MCNT failed for slot " + clotSlot + " (rc=" + need + ")");
        }
        if (need == 0L) {
            return SlotContent.EMPTY;
        }
        byte[] raw = runtime.queryBytes(HostCoreRuntime.QUERY_CLOT_SLOT_MCNT, clotSlot);
        if (raw == null || raw.length == 0) {
            throw new IllegalStateException(
                "QUERY_CLOT_SLOT_MCNT returned no bytes for slot " + clotSlot
                    + " (expected " + need + " bytes)");
        }
        SlotContent parsed = parseMcnt(raw);
        if (raw.length >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES
            && readLe32(raw, 0) == ItemDef88.MCNT_MAGIC) {
            try {
                com.marrow.hostcore.McntExtDir.Parsed ext = com.marrow.hostcore.McntExtDir.parse(raw);
                runtime.mergeSpawnEggDefs(ext.spawnEggs());
                runtime.mergeExtCombatDefs(ext);
                runtime.mergeExtBlockDefs(ext);
            } catch (IllegalArgumentException ex) {
                if (runtime.diagnostics() != null) {
                    runtime.diagnostics().warn("MCNT_MEXT_INVALID", "Ignoring malformed slot MEXT: " + ex.getMessage());
                }
            }
        }
        return parsed;
    }

    /**
     * Returns {@code true} when growing {@link Block#BLOCK_STATE_REGISTRY} from
     * {@code oldStateCount} to {@code newStateCount} changes {@link Mth#ceillog2(int)}.
     */
    public static boolean crossesPaletteBitBoundary(int oldStateCount, int newStateCount) {
        if (oldStateCount < 0 || newStateCount < oldStateCount) {
            throw new IllegalArgumentException(
                "Invalid state counts: old=" + oldStateCount + ", new=" + newStateCount);
        }
        return Mth.ceillog2(newStateCount) != Mth.ceillog2(oldStateCount);
    }

    /**
     * Computes the exact number of {@link BlockState} entries that {@code bd} will add to
     * {@link Block#BLOCK_STATE_REGISTRY} (including {@link McntDefs#STATE_DOUBLE_HALF} and custom
     * {@code MBSP} {@link McntDefs.StatePropDef} properties), without instantiating the block.
     * Saturates at {@link Integer#MAX_VALUE} on overflow.
     */
    public static int expectedStateCount(McntDefs.BlockDef bd) {
        return (int) Math.min(expectedStateCountLong(bd), Integer.MAX_VALUE);
    }

    private static long expectedStateCountLong(McntDefs.BlockDef bd) {
        Objects.requireNonNull(bd, "bd");
        if (!bd.base().isNone()) {
            Block exemplar = switch (bd.base().kind()) {
                case McntDefs.BLOCK_BASE_STAIRS -> Blocks.STONE_STAIRS;
                case McntDefs.BLOCK_BASE_SLAB -> Blocks.STONE_SLAB;
                case McntDefs.BLOCK_BASE_WALL -> Blocks.COBBLESTONE_WALL;
                case McntDefs.BLOCK_BASE_FENCE -> Blocks.OAK_FENCE;
                case McntDefs.BLOCK_BASE_FENCE_GATE -> Blocks.OAK_FENCE_GATE;
                case McntDefs.BLOCK_BASE_PANE -> Blocks.IRON_BARS;
                case McntDefs.BLOCK_BASE_DOOR -> Blocks.OAK_DOOR;
                case McntDefs.BLOCK_BASE_TRAPDOOR -> Blocks.OAK_TRAPDOOR;
                case McntDefs.BLOCK_BASE_BUTTON -> Blocks.STONE_BUTTON;
                case McntDefs.BLOCK_BASE_PRESSURE_PLATE -> Blocks.STONE_PRESSURE_PLATE;
                case McntDefs.BLOCK_BASE_PILLAR -> Blocks.OAK_LOG;
                case McntDefs.BLOCK_BASE_STANDING_SIGN -> Blocks.OAK_SIGN;
                case McntDefs.BLOCK_BASE_WALL_SIGN -> Blocks.OAK_WALL_SIGN;
                case McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN -> Blocks.OAK_HANGING_SIGN;
                case McntDefs.BLOCK_BASE_WALL_HANGING_SIGN -> Blocks.OAK_WALL_HANGING_SIGN;
                case McntDefs.BLOCK_BASE_SKULL -> Blocks.SKELETON_SKULL;
                case McntDefs.BLOCK_BASE_WALL_SKULL -> Blocks.SKELETON_WALL_SKULL;
                case McntDefs.BLOCK_BASE_FLOWER_POT -> Blocks.POTTED_POPPY;
                case McntDefs.BLOCK_BASE_FALLING -> Blocks.GRAVEL;
                case McntDefs.BLOCK_BASE_CHEST -> Blocks.CHEST;
                case McntDefs.BLOCK_BASE_SHULKER_BOX -> Blocks.SHULKER_BOX;
                default -> throw new IllegalArgumentException(
                    "Unsupported MBLB block base kind " + bd.base().kind() + " for '" + bd.id() + "'");
            };
            return exemplar.getStateDefinition().getPossibleStates().size();
        }
        int bits = bd.stateBits();
        long count = 1L;
        if ((bits & McntDefs.STATE_FACING_6) != 0) {
            count *= 6L;
        } else if ((bits & McntDefs.STATE_FACING) != 0) {
            count *= 4L;
        }
        if ((bits & McntDefs.STATE_LIT) != 0) {
            count *= 2L;
        }
        if ((bits & McntDefs.STATE_TIER) != 0) {
            count *= 4L;
        }
        if ((bits & McntDefs.STATE_AXIS) != 0) {
            count *= 3L;
        }
        if ((bits & McntDefs.STATE_OPEN) != 0) {
            count *= 2L;
        }
        if ((bits & McntDefs.STATE_POWERED) != 0) {
            count *= 2L;
        }
        if ((bits & McntDefs.STATE_WATERLOGGED) != 0) {
            count *= 2L;
        }
        if ((bits & McntDefs.STATE_ACTIVE) != 0) {
            count *= 2L;
        }
        if ((bits & McntDefs.STATE_DOUBLE_HALF) != 0) {
            count *= 2L;
        }
        List<McntDefs.StatePropDef> defs = bd.stateProps();
        if (!defs.isEmpty()) {
            // Mirror MarrowBlock.buildCustomProps filtering and duplicate-name skipping exactly.
            HashSet<String> used = new HashSet<>();
            for (McntDefs.StatePropDef sp : defs) {
                if (sp == null) {
                    continue;
                }
                String name = sp.propName();
                if (!McntDefs.isValidPropertyToken(name)
                    || McntDefs.stateBitNameForProperty(bits, name) != null
                    || !used.add(name)) {
                    continue;
                }
                int card = customPropCardinality(sp);
                if (card <= 0) {
                    used.remove(name);
                    continue;
                }
                if (count > STATE_COUNT_OVERFLOW / card) {
                    count = STATE_COUNT_OVERFLOW;
                } else {
                    count *= card;
                }
            }
        }
        return count;
    }

    private static int customPropCardinality(McntDefs.StatePropDef sp) {
        return switch (sp.kind()) {
            case McntDefs.PROP_BOOL -> 2;
            case McntDefs.PROP_INT ->
                (sp.valueCount() >= 1 && sp.valueCount() <= 256 && sp.minVal() >= 0) ? sp.valueCount() : 0;
            case McntDefs.PROP_ENUM -> {
                List<String> vals = sp.enumValues();
                if (vals.isEmpty() || vals.size() > 256) {
                    yield 0;
                }
                for (String v : vals) {
                    if (!McntDefs.isValidPropertyToken(v)) {
                        yield 0;
                    }
                }
                yield sp.isDoubleBlockHalf() ? 2 : vals.size();
            }
            case McntDefs.PROP_DIR -> 6;
            case McntDefs.PROP_AXIS -> 3;
            default -> 0;
        };
    }

    /** Convenience overload of {@link #appendContent} without prior-revision IDs or entity callback. */
    public static AppendResult appendContent(
        Mc264Adapter adapter,
        SlotContent slot,
        MinecraftServer server,
        HolderLookup.Provider componentLookupProvider
    ) {
        return appendContent(adapter, slot, List.of(), server, componentLookupProvider, null);
    }

    /** Convenience overload of {@link #appendContent} without a client entity-renderer callback. */
    public static AppendResult appendContent(
        Mc264Adapter adapter,
        SlotContent slot,
        Collection<String> previousSlotIds,
        MinecraftServer server,
        HolderLookup.Provider componentLookupProvider
    ) {
        return appendContent(adapter, slot, previousSlotIds, server, componentLookupProvider, null);
    }

    /**
     * Appends only brand-new {@code id_hash} entries from {@code slot} without truncating or
     * renumbering any existing registry entry or {@link BlockState}.
     *
     * <p>Rejects dedicated servers, published (LAN/multiplayer) servers, and stopped servers
     * unconditionally (re-checked on the server thread). When {@code server} is non-null and the
     * caller is off the server thread, executes inside a bounded {@code server.submit(...)}
     * barrier (up to 30 s, aborting early if the server stops); runs inline when already on the
     * server thread to avoid deadlock. Callers with an attached client must invoke this method
     * from the render thread.
     */
    public static AppendResult appendContent(
        Mc264Adapter adapter,
        SlotContent slot,
        Collection<String> previousSlotIds,
        MinecraftServer server,
        HolderLookup.Provider componentLookupProvider,
        Consumer<List<EntityType<MarrowEntity>>> onNewEntities
    ) {
        return appendContent(
            adapter, slot, previousSlotIds, server, componentLookupProvider, onNewEntities, null, null);
    }

    /**
     * Full {@link #appendContent} overload accepting optional client callbacks for newly appended
     * entities and particles plus an optional {@code onRollback} hook invoked inside the isolated
     * rollback boundary if any step (including a later callback) throws.
     */
    public static AppendResult appendContent(
        Mc264Adapter adapter,
        SlotContent slot,
        Collection<String> previousSlotIds,
        MinecraftServer server,
        HolderLookup.Provider componentLookupProvider,
        Consumer<List<EntityType<MarrowEntity>>> onNewEntities,
        Consumer<Map<ParticleType<?>, McntDefs.ParticleDef>> onNewParticles,
        Runnable onRollback
    ) {
        Objects.requireNonNull(adapter, "adapter");
        SlotContent effectiveSlot = slot == null ? SlotContent.EMPTY : slot;
        List<String> retained = computeRetainedIds(previousSlotIds, effectiveSlot);
        String serverErr = validateAppendServer(adapter, server);
        if (serverErr != null) {
            return AppendResult.rejected(false, serverErr, retained, adapter.runtime().packEpoch());
        }
        if (server != null && !server.isSameThread()) {
            AtomicInteger state = new AtomicInteger(BARRIER_PENDING);
            CompletableFuture<AppendResult> future = server.submit(() -> {
                if (!state.compareAndSet(BARRIER_PENDING, BARRIER_RUNNING)) {
                    return AppendResult.rejected(
                        false,
                        "Registry append barrier was cancelled before execution",
                        retained,
                        adapter.runtime().packEpoch()
                    );
                }
                String recheckErr = validateAppendServer(adapter, server);
                if (recheckErr != null) {
                    return AppendResult.rejected(false, recheckErr, retained, adapter.runtime().packEpoch());
                }
                HolderLookup.Provider p = componentLookupProvider != null
                    ? componentLookupProvider
                    : server.registryAccess();
                return appendContentLocked(
                    adapter, effectiveSlot, retained, p, onNewEntities, onNewParticles, onRollback);
            });
            return awaitAppendBarrier(adapter, server, future, state, retained);
        }
        HolderLookup.Provider provider = componentLookupProvider != null
            ? componentLookupProvider
            : (server != null ? server.registryAccess() : null);
        return appendContentLocked(
            adapter, effectiveSlot, retained, provider, onNewEntities, onNewParticles, onRollback);
    }

    private static String validateAppendServer(Mc264Adapter adapter, MinecraftServer server) {
        if (adapter.runtime().isDedicatedServer()) {
            return "appendContent is not allowed on a dedicated server";
        }
        if (server != null) {
            if (server.isDedicatedServer()) {
                return "appendContent is not allowed on a dedicated server";
            }
            if (server.isPublished()) {
                return "appendContent is only allowed in unpublished singleplayer";
            }
            if (!server.isRunning() || server.isStopped()) {
                return "IntegratedServer is not running; cannot append registry content";
            }
        }
        return null;
    }

    private static AppendResult awaitAppendBarrier(
        Mc264Adapter adapter,
        MinecraftServer server,
        CompletableFuture<AppendResult> future,
        AtomicInteger state,
        List<String> retained
    ) {
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(APPEND_BARRIER_TIMEOUT_MS);
        while (true) {
            long remNs = deadlineNs - System.nanoTime();
            if (remNs <= 0L) {
                return abortOrFinishBarrier(
                    adapter, future, state, retained,
                    "Timed out waiting for IntegratedServer registry append barrier after "
                        + APPEND_BARRIER_TIMEOUT_MS + " ms");
            }
            long waitMs = Math.max(1L, Math.min(APPEND_BARRIER_SLICE_MS, TimeUnit.NANOSECONDS.toMillis(remNs)));
            try {
                return future.get(waitMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                if (!server.isRunning() || server.isStopped()) {
                    return abortOrFinishBarrier(
                        adapter, future, state, retained,
                        "IntegratedServer stopped before executing registry append barrier");
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                if (state.compareAndSet(BARRIER_PENDING, BARRIER_CANCELLED)) {
                    future.cancel(false);
                }
                return AppendResult.rejected(
                    false,
                    "Interrupted while waiting for IntegratedServer registry append barrier",
                    retained,
                    adapter.runtime().packEpoch()
                );
            } catch (ExecutionException ee) {
                throw unwrapExecutionException(ee);
            }
        }
    }

    private static AppendResult abortOrFinishBarrier(
        Mc264Adapter adapter,
        CompletableFuture<AppendResult> future,
        AtomicInteger state,
        List<String> retained,
        String reason
    ) {
        if (state.compareAndSet(BARRIER_PENDING, BARRIER_CANCELLED)) {
            future.cancel(false);
            return AppendResult.rejected(false, reason, retained, adapter.runtime().packEpoch());
        }
        // Server thread already entered the mutation; wait briefly for it to complete cleanly.
        try {
            return future.get(APPEND_BARRIER_GRACE_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            return AppendResult.rejected(
                false, reason + " (in-flight task still running)", retained, adapter.runtime().packEpoch());
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return AppendResult.rejected(false, reason + " (interrupted)", retained, adapter.runtime().packEpoch());
        } catch (ExecutionException ee) {
            throw unwrapExecutionException(ee);
        }
    }

    private static RuntimeException unwrapExecutionException(ExecutionException ee) {
        Throwable cause = ee.getCause();
        if (cause instanceof RuntimeException re) {
            return re;
        }
        if (cause instanceof Error err) {
            throw err;
        }
        return new IllegalStateException("Registry append barrier failed", cause);
    }

    private record PendingBlock(int localIdx, McntDefs.BlockDef rebased, Identifier id, long hash) {}
    private record PendingItem(int localIdx, ItemDef88 raw, int assignedDefId, Identifier id, long hash) {}
    private record PendingEntity(McntDefs.EntityDef rebased, Identifier id, long hash) {}
    private record PendingEffect(McntDefs.EffectDef rebased, Identifier id, long hash) {}
    private record PendingSound(McntDefs.SoundDef rebased, Identifier id, long hash) {}
    private record PendingParticle(McntDefs.ParticleDef rebased, Identifier id, long hash) {}

    private static AppendResult appendContentLocked(
        Mc264Adapter adapter,
        SlotContent slot,
        List<String> retainedIds,
        HolderLookup.Provider componentLookupProvider,
        Consumer<List<EntityType<MarrowEntity>>> onNewEntities,
        Consumer<Map<ParticleType<?>, McntDefs.ParticleDef>> onNewParticles,
        Runnable onRollback
    ) {
        VanillaSnapshot snap = requireVanillaSnapshot();
        synchronized (SWAP_LOCK) {
            long currentEpoch = adapter.runtime().packEpoch();
            Mc264Adapter.AppendCheckpoint checkpoint = adapter.captureAppendCheckpoint();

            // 1. Validate blocks and assign defIds in slot table order before mutating anything.
            McntDefs.BlockDef[] slotBlocks = slot.blocks();
            HashMap<String, McntDefs.BlockDef> newBlocksById = new HashMap<>();
            HashSet<Long> seenBlockHashes = new HashSet<>();
            ArrayList<PendingBlock> pendingBlocks = new ArrayList<>();
            int nextBlockDef = checkpoint.nextBlockDefId();
            long newStatesToAdd = 0L;

            for (int i = 0; i < slotBlocks.length; i++) {
                McntDefs.BlockDef bd = slotBlocks[i];
                Identifier parsed = Identifier.tryParse(bd.id());
                if (parsed == null) {
                    adapter.runtime().diagnostics().warn("MCNT_BLOCK_ID", "Skipping invalid block ID: " + bd.id());
                    continue;
                }
                long hash = effectiveHash(bd.idHash(), bd.id());
                if (!seenBlockHashes.add(hash)) {
                    continue;
                }
                Block existing = adapter.registeredBlockByHash(hash);
                if (existing == null && BuiltInRegistries.BLOCK.containsKey(parsed)) {
                    existing = BuiltInRegistries.BLOCK.getValue(parsed);
                }
                if (existing != null) {
                    String mismatch = checkExistingBlockCompat(adapter, bd, hash, existing);
                    if (mismatch != null) {
                        return AppendResult.rejected(true, mismatch, retainedIds, currentEpoch);
                    }
                    continue;
                }
                long stateCount = expectedStateCountLong(bd);
                newStatesToAdd = Math.min(STATE_COUNT_OVERFLOW, newStatesToAdd + stateCount);
                int assignedDefId = nextBlockDef++;
                McntDefs.BlockDef rebased = rebaseBlockDef(bd, assignedDefId);
                pendingBlocks.add(new PendingBlock(i, rebased, parsed, hash));
                newBlocksById.put(bd.id(), rebased);
            }

            // Validate Stairs.of targets before mutating any registry.
            for (PendingBlock pb : pendingBlocks) {
                McntDefs.BlockDef bd = pb.rebased();
                if (bd.base().kind() != McntDefs.BLOCK_BASE_STAIRS) {
                    continue;
                }
                String of = bd.base().of();
                if (of.equals(bd.id())) {
                    return AppendResult.rejected(
                        false, "Stairs block '" + bd.id() + "' cannot reference itself", retainedIds, currentEpoch);
                }
                McntDefs.BlockDef pendingTarget = newBlocksById.get(of);
                if (pendingTarget != null) {
                    if (pendingTarget.base().kind() == McntDefs.BLOCK_BASE_STAIRS) {
                        return AppendResult.rejected(
                            false,
                            "Stairs block '" + bd.id() + "' cannot reference stairs block '" + of + "'",
                            retainedIds, currentEpoch);
                    }
                    continue;
                }
                Identifier ofId = Identifier.tryParse(of);
                if (ofId == null || !BuiltInRegistries.BLOCK.containsKey(ofId)) {
                    return AppendResult.rejected(
                        false,
                        "Stairs block '" + bd.id() + "' references missing base block '" + of + "'",
                        retainedIds, currentEpoch);
                }
                if (BuiltInRegistries.BLOCK.getValue(ofId) instanceof StairBlock) {
                    return AppendResult.rejected(
                        false,
                        "Stairs block '" + bd.id() + "' cannot reference stairs block '" + of + "'",
                        retainedIds, currentEpoch);
                }
            }

            // 2. Palette-bit guard: prevent SimpleBitStorage overflow in live chunks.
            int oldStateCount = Block.BLOCK_STATE_REGISTRY.size();
            if (newStatesToAdd > 0L) {
                long newTotal = (long) oldStateCount + newStatesToAdd;
                if (newTotal > Integer.MAX_VALUE || crossesPaletteBitBoundary(oldStateCount, (int) newTotal)) {
                    int oldBits = Mth.ceillog2(oldStateCount);
                    String newBits = newTotal > Integer.MAX_VALUE
                        ? ">31"
                        : Integer.toString(Mth.ceillog2((int) newTotal));
                    return AppendResult.rejected(
                        true,
                        "Appending " + newStatesToAdd + " block states crosses palette-bit boundary: "
                            + oldStateCount + " (" + oldBits + " bits) -> " + newTotal + " (" + newBits + " bits)",
                        retainedIds,
                        currentEpoch
                    );
                }
            }

            // 3. Collect brand-new items, entities, sounds, and creative tabs (skipping existing id_hashes).
            ItemDef88[] slotItems = slot.items();
            HashSet<Long> seenItemHashes = new HashSet<>();
            ArrayList<PendingItem> pendingItems = new ArrayList<>();
            int nextItemDef = checkpoint.nextItemDefId();
            for (int i = 0; i < slotItems.length; i++) {
                ItemDef88 it = slotItems[i];
                Identifier parsed = Identifier.tryParse(it.id);
                if (parsed == null) {
                    adapter.runtime().diagnostics().warn("MCNT_ITEM_ID", "Skipping invalid item ID: " + it.id);
                    continue;
                }
                long hash = effectiveHash(it.idHash, it.id);
                if (!seenItemHashes.add(hash)) {
                    continue;
                }
                if (adapter.registeredItemByHash(hash) != null || BuiltInRegistries.ITEM.containsKey(parsed)) {
                    continue;
                }
                pendingItems.add(new PendingItem(i, it, nextItemDef++, parsed, hash));
            }

            McntDefs.EntityDef[] slotEntities = slot.entities();
            HashSet<Long> seenEntityHashes = new HashSet<>();
            ArrayList<PendingEntity> pendingEntities = new ArrayList<>();
            int nextEntityDef = checkpoint.nextEntityDefId();
            for (McntDefs.EntityDef ed : slotEntities) {
                Identifier parsed = Identifier.tryParse(ed.id);
                if (parsed == null) {
                    adapter.runtime().diagnostics().warn("MCNT_ENTITY_ID", "Skipping invalid entity ID: " + ed.id);
                    continue;
                }
                long hash = effectiveHash(ed.idHash, ed.id);
                if (!seenEntityHashes.add(hash)) {
                    continue;
                }
                if (adapter.registeredEntityByHash(hash) != null
                    || BuiltInRegistries.ENTITY_TYPE.containsKey(parsed)) {
                    continue;
                }
                pendingEntities.add(new PendingEntity(rebaseEntityDef(ed, nextEntityDef++), parsed, hash));
            }

            McntDefs.EffectDef[] slotEffects = slot.effects();
            HashSet<Long> seenEffectHashes = new HashSet<>();
            ArrayList<PendingEffect> pendingEffects = new ArrayList<>();
            int nextEffectDef = checkpoint.nextEffectDefId();
            for (McntDefs.EffectDef ed : slotEffects) {
                Identifier parsed = Identifier.tryParse(ed.id);
                if (parsed == null) {
                    adapter.runtime().diagnostics().warn("MCNT_EFFECT_ID", "Skipping invalid effect ID: " + ed.id);
                    continue;
                }
                long hash = effectiveHash(ed.idHash, ed.id);
                if (!seenEffectHashes.add(hash)) {
                    continue;
                }
                McntDefs.EffectDef prev = adapter.registeredEffectDefByHash(hash);
                MobEffect existing = BuiltInRegistries.MOB_EFFECT.containsKey(parsed)
                    ? BuiltInRegistries.MOB_EFFECT.getValue(parsed)
                    : null;
                if (prev != null || existing != null) {
                    String mismatch = checkExistingEffectCompat(ed, prev, existing);
                    if (mismatch != null) {
                        return AppendResult.rejected(true, mismatch, retainedIds, currentEpoch);
                    }
                    continue;
                }
                pendingEffects.add(new PendingEffect(rebaseEffectDef(ed, nextEffectDef++), parsed, hash));
            }

            McntDefs.SoundDef[] slotSounds = slot.sounds();
            HashSet<Long> seenSoundHashes = new HashSet<>();
            ArrayList<PendingSound> pendingSounds = new ArrayList<>();
            int nextSoundDef = checkpoint.nextSoundDefId();
            for (McntDefs.SoundDef sd : slotSounds) {
                Identifier parsed = Identifier.tryParse(sd.id());
                if (parsed == null) {
                    adapter.runtime().diagnostics().warn("MCNT_SOUND_ID", "Skipping invalid sound ID: " + sd.id());
                    continue;
                }
                long hash = effectiveHash(sd.idHash(), sd.id());
                if (!seenSoundHashes.add(hash)) {
                    continue;
                }
                if (adapter.hasRegisteredSoundHash(hash) || BuiltInRegistries.SOUND_EVENT.containsKey(parsed)) {
                    continue;
                }
                pendingSounds.add(new PendingSound(rebaseSoundDef(sd, nextSoundDef++), parsed, hash));
            }

            McntDefs.ParticleDef[] slotParticles = slot.particles();
            HashSet<Long> seenParticleHashes = new HashSet<>();
            ArrayList<PendingParticle> pendingParticles = new ArrayList<>();
            ArrayList<PendingParticle> skippedConfigParticles = new ArrayList<>();
            ArrayList<McntDefs.ParticleDef> allNewParticleDefs = new ArrayList<>();
            int nextParticleDef = checkpoint.nextParticleDefId();
            for (McntDefs.ParticleDef pd : slotParticles) {
                Identifier parsed = Identifier.tryParse(pd.id());
                if (parsed == null) {
                    adapter.runtime().diagnostics().warn("MCNT_PARTICLE_ID", "Skipping invalid particle ID: " + pd.id());
                    continue;
                }
                long hash = effectiveHash(pd.idHash(), pd.id());
                if (!seenParticleHashes.add(hash)) {
                    continue;
                }
                McntDefs.ParticleDef prev = adapter.registeredParticleDefByHash(hash);
                ParticleType<?> existing = BuiltInRegistries.PARTICLE_TYPE.containsKey(parsed)
                    ? BuiltInRegistries.PARTICLE_TYPE.getValue(parsed)
                    : null;
                if (prev != null || existing != null) {
                    if (prev == null && existing != null) {
                        prev = adapter.registeredParticleDef(existing);
                    }
                    String mismatch = checkExistingParticleCompat(pd, prev);
                    if (mismatch != null) {
                        return AppendResult.rejected(true, mismatch, retainedIds, currentEpoch);
                    }
                    continue;
                }
                McntDefs.ParticleDef rebased = rebaseParticleDef(pd, nextParticleDef++);
                allNewParticleDefs.add(rebased);
                if (adapter.isParticleConfigDisabled(rebased, parsed)) {
                    skippedConfigParticles.add(new PendingParticle(rebased, parsed, hash));
                } else {
                    pendingParticles.add(new PendingParticle(rebased, parsed, hash));
                }
            }

            McntDefs.CreativeTabDef[] slotTabs = slot.creativeTabs();
            boolean hasNewTab = false;
            boolean hasDeclaredDefaultTab = false;
            HashSet<Long> seenTabHashes = new HashSet<>();
            for (McntDefs.CreativeTabDef td : slotTabs) {
                Identifier parsed = Identifier.tryParse(td.id());
                if (parsed == null) {
                    continue;
                }
                if (McntDefs.DEFAULT_CREATIVE_TAB_ID.equals(td.id())) {
                    hasDeclaredDefaultTab = true;
                }
                long hash = effectiveHash(td.idHash(), td.id());
                if (!seenTabHashes.add(hash)) {
                    continue;
                }
                if (adapter.registeredTabByHash(hash) == null
                    && !BuiltInRegistries.CREATIVE_MODE_TAB.containsKey(parsed)) {
                    hasNewTab = true;
                }
            }
            boolean hasUnassignedNewItem = false;
            for (PendingItem pi : pendingItems) {
                int tid = pi.raw().tabId;
                if (tid == McntDefs.CREATIVE_TAB_HIDDEN) {
                    continue;
                }
                if (tid < 0 || tid >= slotTabs.length || Identifier.tryParse(slotTabs[tid].id()) == null) {
                    hasUnassignedNewItem = true;
                    break;
                }
            }
            Identifier fallbackTabId = Identifier.parse(McntDefs.DEFAULT_CREATIVE_TAB_ID);
            boolean needFallbackTab = hasUnassignedNewItem
                && !hasDeclaredDefaultTab
                && !BuiltInRegistries.CREATIVE_MODE_TAB.containsKey(fallbackTabId);
            boolean needTabUnfreeze = hasNewTab || needFallbackTab;

            if (pendingBlocks.isEmpty() && pendingItems.isEmpty() && pendingEntities.isEmpty()
                && pendingEffects.isEmpty() && pendingSounds.isEmpty() && pendingParticles.isEmpty()
                && !needTabUnfreeze) {
                if (!skippedConfigParticles.isEmpty()) {
                    for (PendingParticle pp : skippedConfigParticles) {
                        adapter.recordSkippedParticleDef(pp.rebased(), pp.hash());
                    }
                    adapter.runtime().appendParticleDefs(allNewParticleDefs.toArray(new McntDefs.ParticleDef[0]));
                }
                long epoch = currentEpoch;
                if (!retainedIds.isEmpty()) {
                    appendModeDirty = true;
                    epoch = adapter.runtime().bumpPackEpoch();
                    adapter.invalidateRegistryCachesForAppend();
                }
                return new AppendResult(
                    true, false, "", 0, 0, 0, 0, 0, 0, 0, 0,
                    retainedIds, List.of(), List.of(), epoch, computeRegistryIdDigest()
                );
            }

            // 4. Snapshot pre-append sizes for rollback on unexpected registration error, then unfreeze.
            int preBlockCount = BuiltInRegistries.BLOCK.size();
            int preItemCount = BuiltInRegistries.ITEM.size();
            int preEntityCount = BuiltInRegistries.ENTITY_TYPE.size();
            int preEffectCount = BuiltInRegistries.MOB_EFFECT.size();
            int preSoundCount = BuiltInRegistries.SOUND_EVENT.size();
            int preParticleCount = BuiltInRegistries.PARTICLE_TYPE.size();
            int preTabCount = BuiltInRegistries.CREATIVE_MODE_TAB.size();
            int preStateBacking = requireIdMapperReset(Block.BLOCK_STATE_REGISTRY).marrow$backingSize();
            int preDciCount = requireListReset(BuiltInRegistries.DATA_COMPONENT_INITIALIZERS).marrow$size();
            Object preBlockLc = requireRegistryReset(BuiltInRegistries.BLOCK).marrow$lifecycle();
            Object preItemLc = requireRegistryReset(BuiltInRegistries.ITEM).marrow$lifecycle();
            Object preEntityLc = requireRegistryReset(BuiltInRegistries.ENTITY_TYPE).marrow$lifecycle();
            Object preEffectLc = requireRegistryReset(BuiltInRegistries.MOB_EFFECT).marrow$lifecycle();
            Object preSoundLc = requireRegistryReset(BuiltInRegistries.SOUND_EVENT).marrow$lifecycle();
            Object preParticleLc = requireRegistryReset(BuiltInRegistries.PARTICLE_TYPE).marrow$lifecycle();
            Object preTabLc = requireRegistryReset(BuiltInRegistries.CREATIVE_MODE_TAB).marrow$lifecycle();
            Set<?> preBlockFrozenTags = requireRegistryReset(BuiltInRegistries.BLOCK).marrow$frozenTagKeys();
            Set<?> preItemFrozenTags = requireRegistryReset(BuiltInRegistries.ITEM).marrow$frozenTagKeys();
            Set<?> preEntityFrozenTags = requireRegistryReset(BuiltInRegistries.ENTITY_TYPE).marrow$frozenTagKeys();
            Set<?> preEffectFrozenTags = requireRegistryReset(BuiltInRegistries.MOB_EFFECT).marrow$frozenTagKeys();
            Set<?> preSoundFrozenTags = requireRegistryReset(BuiltInRegistries.SOUND_EVENT).marrow$frozenTagKeys();
            Set<?> preParticleFrozenTags = requireRegistryReset(BuiltInRegistries.PARTICLE_TYPE).marrow$frozenTagKeys();
            Set<?> preTabFrozenTags = requireRegistryReset(BuiltInRegistries.CREATIVE_MODE_TAB).marrow$frozenTagKeys();

            boolean needBlockUnfreeze = !pendingBlocks.isEmpty();
            boolean needItemUnfreeze = !pendingItems.isEmpty();
            boolean needEntityUnfreeze = !pendingEntities.isEmpty();
            boolean needEffectUnfreeze = !pendingEffects.isEmpty();
            boolean needSoundUnfreeze = !pendingSounds.isEmpty();
            boolean needParticleUnfreeze = !pendingParticles.isEmpty();

            boolean unfrozeBlock = false;
            boolean unfrozeItem = false;
            boolean unfrozeEntity = false;
            boolean unfrozeEffect = false;
            boolean unfrozeSound = false;
            boolean unfrozeParticle = false;
            boolean unfrozeTab = false;
            Object savedBlockTags = null;
            Object savedItemTags = null;
            Object savedEntityTags = null;
            Object savedEffectTags = null;
            Object savedSoundTags = null;
            Object savedParticleTags = null;
            Object savedTabTags = null;

            ArrayList<Block> addedBlocks = new ArrayList<>(pendingBlocks.size());
            ArrayList<Item> addedItems = new ArrayList<>(pendingItems.size());
            ArrayList<ItemDef88> addedItemDefs = new ArrayList<>(pendingItems.size());
            ArrayList<EntityType<MarrowEntity>> addedEntities = new ArrayList<>(pendingEntities.size());
            ArrayList<McntDefs.EffectDef> addedEffectDefs = new ArrayList<>(pendingEffects.size());
            LinkedHashMap<ParticleType<?>, McntDefs.ParticleDef> addedParticles =
                new LinkedHashMap<>(Math.max(4, pendingParticles.size() * 2));
            IdentityHashMap<Block, Item> prevByBlock = new IdentityHashMap<>();
            Set<Object> newValues = Collections.newSetFromMap(new IdentityHashMap<>());
            int addedSounds = 0;
            int addedTabs = 0;

            try {
                if (needBlockUnfreeze) {
                    savedBlockTags = unfreezeForAppend(BuiltInRegistries.BLOCK, snap.block().intrusive());
                    unfrozeBlock = true;
                }
                if (needItemUnfreeze) {
                    savedItemTags = unfreezeForAppend(BuiltInRegistries.ITEM, snap.item().intrusive());
                    unfrozeItem = true;
                }
                if (needEntityUnfreeze) {
                    savedEntityTags = unfreezeForAppend(BuiltInRegistries.ENTITY_TYPE, snap.entityType().intrusive());
                    unfrozeEntity = true;
                }
                if (needEffectUnfreeze) {
                    savedEffectTags = unfreezeForAppend(BuiltInRegistries.MOB_EFFECT, snap.mobEffect().intrusive());
                    unfrozeEffect = true;
                }
                if (needSoundUnfreeze) {
                    savedSoundTags = unfreezeForAppend(BuiltInRegistries.SOUND_EVENT, snap.soundEvent().intrusive());
                    unfrozeSound = true;
                }
                if (needParticleUnfreeze) {
                    savedParticleTags = unfreezeForAppend(
                        BuiltInRegistries.PARTICLE_TYPE, snap.particleType().intrusive());
                    unfrozeParticle = true;
                }
                if (needTabUnfreeze) {
                    savedTabTags = unfreezeForAppend(
                        BuiltInRegistries.CREATIVE_MODE_TAB, snap.creativeModeTab().intrusive());
                    unfrozeTab = true;
                }
                // 4a. Blocks: non-stairs first, then stairs (defIds already assigned in slot order).
                HashMap<String, Block> localBlocksById = new HashMap<>(Math.max(16, pendingBlocks.size() * 2));
                Msh2ShapeReader slotShapes = slot.shapes();
                for (int pass = 0; pass < 2; pass++) {
                    boolean stairsPass = pass == 1;
                    for (PendingBlock pb : pendingBlocks) {
                        boolean isStairs = McntDefs.blockBaseRefsBlock(pb.rebased().base().kind());
                        if (isStairs != stairsPass) {
                            continue;
                        }
                        Msh2ShapeReader blockShapes = remapBlockShapes(
                            slotShapes, pb.localIdx(), pb.rebased().defId());
                        Block blk = adapter.registerBlockDef(pb.rebased(), pb.id(), blockShapes, localBlocksById);
                        localBlocksById.put(pb.rebased().id(), blk);
                        addedBlocks.add(blk);
                        newValues.add(blk);
                    }
                }

                // 4b. Build slot-local item map (resolved by id_hash) for creative-tab icon lookup.
                HashMap<Integer, Item> itemsByLocalIdx = new HashMap<>(Math.max(16, slotItems.length * 2));
                for (int i = 0; i < slotItems.length; i++) {
                    ItemDef88 it = slotItems[i];
                    long h = effectiveHash(it.idHash, it.id);
                    Item existing = adapter.registeredItemByHash(h);
                    if (existing == null) {
                        Identifier parsed = Identifier.tryParse(it.id);
                        if (parsed != null && BuiltInRegistries.ITEM.containsKey(parsed)) {
                            existing = BuiltInRegistries.ITEM.getValue(parsed);
                        }
                    }
                    if (existing != null) {
                        itemsByLocalIdx.put(i, existing);
                    }
                }

                // 4b2. Mob effects (before items so item consumable/potion lookups see new effects).
                for (PendingEffect pe : pendingEffects) {
                    MobEffect effect = adapter.registerEffectDef(pe.rebased(), pe.id());
                    addedEffectDefs.add(pe.rebased());
                    newValues.add(effect);
                }

                // 4c-pre. Entities (registered before items so MSEG SpawnEggItem can resolve EntityType).
                for (PendingEntity pe : pendingEntities) {
                    McntDefs.EntityDef ed = pe.rebased();
                    if (ed.base != null && ed.base.isAnyBoat()) {
                        newValues.add(Mc264Boats.registerBoat(ed, pe.id()));
                    } else if (ed.base != null && ed.base.isZombie()) {
                        newValues.add(Mc264Boats.registerZombie(ed, pe.id(), adapter.runtime()));
                    } else {
                        EntityType<MarrowEntity> type = adapter.registerEntityDef(ed, pe.id());
                        addedEntities.add(type);
                        newValues.add(type);
                    }
                }

                // 4c. Items: resolve paired block_id by id_hash; keep slot-local tab_id for tab resolution below.
                ArrayList<Mc264Adapter.RegisteredModItem> newModItems = new ArrayList<>(pendingItems.size());
                for (PendingItem pi : pendingItems) {
                    ItemDef88 raw = pi.raw();
                    Block paired = null;
                    Block localCand = localBlocksById.get(raw.id);
                    if (Mc264ItemProps.canImplicitlyPairBlock(localCand)) {
                        paired = localCand;
                    } else if (localCand == null && BuiltInRegistries.BLOCK.containsKey(pi.id())) {
                        Block regCand = BuiltInRegistries.BLOCK.getValue(pi.id());
                        if (Mc264ItemProps.canImplicitlyPairBlock(regCand)) {
                            paired = regCand;
                        }
                    }
                    if (paired == null && raw.category == ItemDef88.ITEM_BLOCK_ITEM
                        && raw.blockId >= 0 && raw.blockId < slotBlocks.length) {
                        McntDefs.BlockDef targetBd = slotBlocks[raw.blockId];
                        long targetHash = effectiveHash(targetBd.idHash(), targetBd.id());
                        paired = adapter.registeredBlockByHash(targetHash);
                        if (paired == null) {
                            Identifier targetId = Identifier.tryParse(targetBd.id());
                            if (targetId != null && BuiltInRegistries.BLOCK.containsKey(targetId)) {
                                paired = BuiltInRegistries.BLOCK.getValue(targetId);
                            }
                        }
                    }
                    int resolvedBlockDefId = paired instanceof MarrowBlockBases.MarrowBlockRef ref
                        ? ref.defId()
                        : raw.blockId;
                    if (paired != null && !prevByBlock.containsKey(paired)) {
                        prevByBlock.put(paired, Item.BY_BLOCK.get(paired));
                    }
                    ItemDef88 rebased = rebaseItemDef(raw, pi.assignedDefId(), resolvedBlockDefId, raw.tabId);
                    McntDefs.ItemMeta meta = slot.itemMeta().get(Integer.valueOf(pi.localIdx()));
                    List<McntDefs.ItemTooltipLine> tips = slot.itemTooltips().getOrDefault(Integer.valueOf(pi.localIdx()), List.of());
                    Item regItem = adapter.registerItemDef(rebased, pi.id(), paired, meta, tips);
                    itemsByLocalIdx.put(pi.localIdx(), regItem);
                    addedItems.add(regItem);
                    addedItemDefs.add(rebased);
                    newValues.add(regItem);
                    newModItems.add(new Mc264Adapter.RegisteredModItem(rebased, regItem));
                }
                Mc264ItemProps.resolveDeferredCraftRemainders(adapter.runtime().diagnostics());

                // 4e. Sounds.
                if (!pendingSounds.isEmpty()) {
                    McntDefs.SoundDef[] soundArr = new McntDefs.SoundDef[pendingSounds.size()];
                    for (int i = 0; i < pendingSounds.size(); i++) {
                        soundArr[i] = pendingSounds.get(i).rebased();
                    }
                    addedSounds = adapter.registerLoadedSounds(soundArr);
                }

                // 4e2. Particles (plus config-gated-off skips recorded inside the checkpoint).
                for (PendingParticle pp : pendingParticles) {
                    ParticleType<?> type = adapter.registerParticleDef(pp.rebased(), pp.id());
                    addedParticles.put(type, pp.rebased());
                    newValues.add(type);
                }
                for (PendingParticle pp : skippedConfigParticles) {
                    adapter.recordSkippedParticleDef(pp.rebased(), pp.hash());
                }

                // 4f. Creative tabs: resolve icon_item_id and tab_id by id_hash via slot-local indices.
                if (slotTabs.length > 0 || !newModItems.isEmpty()) {
                    int nextTabDef = checkpoint.nextTabDefId();
                    McntDefs.CreativeTabDef[] resolvedTabs = new McntDefs.CreativeTabDef[slotTabs.length];
                    HashMap<Integer, Integer> localTabToKey = new HashMap<>(Math.max(8, slotTabs.length * 2));
                    for (int i = 0; i < slotTabs.length; i++) {
                        McntDefs.CreativeTabDef td = slotTabs[i];
                        long tabHash = effectiveHash(td.idHash(), td.id());
                        Identifier parsed = Identifier.tryParse(td.id());
                        boolean exists = adapter.registeredTabByHash(tabHash) != null
                            || (parsed != null && BuiltInRegistries.CREATIVE_MODE_TAB.containsKey(parsed));
                        // Assign a unique non-negative lookup key (global defId for new tabs).
                        int keyId = exists ? (0x4000_0000 + i) : nextTabDef++;
                        localTabToKey.put(i, keyId);
                        int iconKey = (td.iconItemId() >= 0 && td.iconItemId() < slotItems.length)
                            ? td.iconItemId()
                            : McntDefs.CREATIVE_TAB_ICON_NONE;
                        resolvedTabs[i] = new McntDefs.CreativeTabDef(
                            keyId, td.id(), td.idHash(), td.title(), iconKey, td.sortOrder(), td.flags());
                    }
                    ArrayList<Mc264Adapter.RegisteredModItem> tabMappedItems = new ArrayList<>(newModItems.size());
                    for (Mc264Adapter.RegisteredModItem ri : newModItems) {
                        int localTab = ri.def().tabId;
                        int mappedTab;
                        if (localTab == McntDefs.CREATIVE_TAB_HIDDEN) {
                            mappedTab = McntDefs.CREATIVE_TAB_HIDDEN;
                        } else {
                            Integer mapped = localTabToKey.get(localTab);
                            mappedTab = mapped != null ? mapped : McntDefs.CREATIVE_TAB_UNASSIGNED;
                        }
                        tabMappedItems.add(new Mc264Adapter.RegisteredModItem(
                            ri.def().withTabId(mappedTab), ri.item()));
                    }
                    addedTabs = adapter.registerLoadedCreativeTabs(
                        resolvedTabs, itemsByLocalIdx, tabMappedItems, true);
                }

                // 5. Re-freeze unfrozen registries while preserving live allTags.
                if (unfrozeBlock) {
                    freezeAfterAppend(BuiltInRegistries.BLOCK, savedBlockTags);
                }
                if (unfrozeItem) {
                    freezeAfterAppend(BuiltInRegistries.ITEM, savedItemTags);
                }
                if (unfrozeEntity) {
                    freezeAfterAppend(BuiltInRegistries.ENTITY_TYPE, savedEntityTags);
                }
                if (unfrozeEffect) {
                    freezeAfterAppend(BuiltInRegistries.MOB_EFFECT, savedEffectTags);
                }
                if (unfrozeSound) {
                    freezeAfterAppend(BuiltInRegistries.SOUND_EVENT, savedSoundTags);
                }
                if (unfrozeParticle) {
                    freezeAfterAppend(BuiltInRegistries.PARTICLE_TYPE, savedParticleTags);
                }
                if (unfrozeTab) {
                    freezeAfterAppend(BuiltInRegistries.CREATIVE_MODE_TAB, savedTabTags);
                }

                // 6. Bind DataComponentInitializers for newly registered holders, refresh
                // componentLookup, and notify client entity-renderer registration inside the
                // rollback boundary so any failure reverts all appended entries cleanly.
                if (unfrozeSound) {
                    for (int i = preSoundCount; i < BuiltInRegistries.SOUND_EVENT.size(); i++) {
                        Object ev = BuiltInRegistries.SOUND_EVENT.byId(i);
                        if (ev != null) {
                            newValues.add(ev);
                        }
                    }
                }
                if (unfrozeTab) {
                    for (int i = preTabCount; i < BuiltInRegistries.CREATIVE_MODE_TAB.size(); i++) {
                        Object tab = BuiltInRegistries.CREATIVE_MODE_TAB.byId(i);
                        if (tab != null) {
                            newValues.add(tab);
                        }
                    }
                }
                if (componentLookupProvider != null && !newValues.isEmpty()) {
                    bindPendingComponentsForNewEntries(componentLookupProvider, newValues);
                }
                if (unfrozeItem) {
                    refreshComponentLookup(BuiltInRegistries.ITEM);
                }
                if (unfrozeBlock) {
                    refreshComponentLookup(BuiltInRegistries.BLOCK);
                }
                if (unfrozeEntity) {
                    refreshComponentLookup(BuiltInRegistries.ENTITY_TYPE);
                }
                if (unfrozeEffect) {
                    refreshComponentLookup(BuiltInRegistries.MOB_EFFECT);
                }
                if (unfrozeSound) {
                    refreshComponentLookup(BuiltInRegistries.SOUND_EVENT);
                }
                if (unfrozeParticle) {
                    refreshComponentLookup(BuiltInRegistries.PARTICLE_TYPE);
                }
                if (unfrozeTab) {
                    refreshComponentLookup(BuiltInRegistries.CREATIVE_MODE_TAB);
                }
                if (!addedEntities.isEmpty() && onNewEntities != null) {
                    onNewEntities.accept(List.copyOf(addedEntities));
                }
                if (!addedParticles.isEmpty() && onNewParticles != null) {
                    onNewParticles.accept(Collections.unmodifiableMap(new LinkedHashMap<>(addedParticles)));
                }
            } catch (RuntimeException | Error failure) {
                runRollbackStep(failure, () -> {
                    for (Map.Entry<Block, Item> e : prevByBlock.entrySet()) {
                        if (e.getValue() == null) {
                            Item.BY_BLOCK.remove(e.getKey());
                        } else {
                            Item.BY_BLOCK.put(e.getKey(), e.getValue());
                        }
                    }
                    for (Block b : addedBlocks) {
                        Item.BY_BLOCK.remove(b);
                    }
                });
                if (unfrozeBlock) {
                    rollbackAppendRegistry(
                        failure, BuiltInRegistries.BLOCK, preBlockCount,
                        snap.block().intrusive(), preBlockLc, preBlockFrozenTags, savedBlockTags);
                    runRollbackStep(failure,
                        () -> requireIdMapperReset(Block.BLOCK_STATE_REGISTRY).marrow$truncate(preStateBacking));
                }
                if (unfrozeItem) {
                    rollbackAppendRegistry(
                        failure, BuiltInRegistries.ITEM, preItemCount,
                        snap.item().intrusive(), preItemLc, preItemFrozenTags, savedItemTags);
                    runRollbackStep(failure,
                        () -> requireListReset(BuiltInRegistries.DATA_COMPONENT_INITIALIZERS)
                            .marrow$truncate(preDciCount));
                }
                if (unfrozeEntity) {
                    rollbackAppendRegistry(
                        failure, BuiltInRegistries.ENTITY_TYPE, preEntityCount,
                        snap.entityType().intrusive(), preEntityLc, preEntityFrozenTags, savedEntityTags);
                }
                if (unfrozeEffect) {
                    rollbackAppendRegistry(
                        failure, BuiltInRegistries.MOB_EFFECT, preEffectCount,
                        snap.mobEffect().intrusive(), preEffectLc, preEffectFrozenTags, savedEffectTags);
                }
                if (unfrozeSound) {
                    rollbackAppendRegistry(
                        failure, BuiltInRegistries.SOUND_EVENT, preSoundCount,
                        snap.soundEvent().intrusive(), preSoundLc, preSoundFrozenTags, savedSoundTags);
                }
                if (unfrozeParticle) {
                    rollbackAppendRegistry(
                        failure, BuiltInRegistries.PARTICLE_TYPE, preParticleCount,
                        snap.particleType().intrusive(), preParticleLc, preParticleFrozenTags, savedParticleTags);
                }
                if (unfrozeTab) {
                    rollbackAppendRegistry(
                        failure, BuiltInRegistries.CREATIVE_MODE_TAB, preTabCount,
                        snap.creativeModeTab().intrusive(), preTabLc, preTabFrozenTags, savedTabTags);
                }
                if (onRollback != null) {
                    runRollbackStep(failure, onRollback);
                }
                runRollbackStep(failure, () -> adapter.restoreAppendCheckpoint(checkpoint));
                throw failure;
            }

            // Publish newly appended ItemDef88, EffectDef, and ParticleDef metadata into HostCoreRuntime.
            if (!addedItemDefs.isEmpty()) {
                int baseDef = checkpoint.nextItemDefId();
                ItemDef88[] relative = new ItemDef88[addedItemDefs.size()];
                for (int i = 0; i < addedItemDefs.size(); i++) {
                    relative[i] = addedItemDefs.get(i).withDefId(i);
                }
                adapter.runtime().loadItemDefs(relative, baseDef);
            }
            if (!addedEffectDefs.isEmpty()) {
                adapter.runtime().appendEffectDefs(addedEffectDefs.toArray(new McntDefs.EffectDef[0]));
                adapter.refreshAlwaysEatEffects();
            }
            if (!allNewParticleDefs.isEmpty()) {
                adapter.runtime().appendParticleDefs(allNewParticleDefs.toArray(new McntDefs.ParticleDef[0]));
            }

            if (!addedItems.isEmpty() || addedTabs > 0) {
                MarrowCreativeReset.resetTabsCache();
            }

            int addedStates = Block.BLOCK_STATE_REGISTRY.size() - oldStateCount;
            int totalAdded = addedBlocks.size() + addedItems.size() + addedEntities.size()
                + addedEffectDefs.size() + addedSounds + addedParticles.size() + addedTabs;
            long epoch = currentEpoch;
            if (totalAdded > 0 || !retainedIds.isEmpty()) {
                appendModeDirty = true;
                epoch = adapter.runtime().bumpPackEpoch();
                adapter.invalidateRegistryCachesForAppend();
            }
            return new AppendResult(
                true, false, "",
                addedBlocks.size(), addedItems.size(), addedEntities.size(),
                addedEffectDefs.size(), addedSounds, addedParticles.size(), addedTabs,
                addedStates, retainedIds, addedEntities, List.copyOf(addedParticles.keySet()),
                epoch, computeRegistryIdDigest()
            );
        }
    }

    private static void bindPendingComponentsForNewEntries(
        HolderLookup.Provider provider,
        Set<Object> newValues
    ) {
        List<DataComponentInitializers.PendingComponents<?>> built =
            BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(provider);
        for (DataComponentInitializers.PendingComponents<?> pending : built) {
            ResourceKey<?> key = pending.key();
            if (key.equals(Registries.ITEM)
                || key.equals(Registries.BLOCK)
                || key.equals(Registries.ENTITY_TYPE)
                || key.equals(Registries.MOB_EFFECT)
                || key.equals(Registries.POTION)
                || key.equals(Registries.SOUND_EVENT)
                || key.equals(Registries.PARTICLE_TYPE)
                || key.equals(Registries.CREATIVE_MODE_TAB)) {
                applyMatching(pending, newValues);
            }
        }
    }

    private static <T> void applyMatching(
        DataComponentInitializers.PendingComponents<T> pending,
        Set<Object> newValues
    ) {
        pending.forEach((ref, map) -> {
            if (ref.isBound() && newValues.contains(ref.value())) {
                ref.bindComponents(map);
            }
        });
    }

    private static String checkExistingBlockCompat(
        Mc264Adapter adapter,
        McntDefs.BlockDef incoming,
        long hash,
        Block existing
    ) {
        McntDefs.BlockDef prev = adapter.registeredBlockDefByHash(hash);
        if (existing instanceof MarrowBlock mb) {
            if (!incoming.base().isNone()) {
                return "Block '" + incoming.id() + "' changed base kind from NONE to " + incoming.base().kind();
            }
            if (mb.stateBits() != incoming.stateBits()) {
                return "Block '" + incoming.id() + "' changed state_bits from 0x"
                    + Integer.toHexString(mb.stateBits()) + " to 0x" + Integer.toHexString(incoming.stateBits());
            }
            if (prev != null) {
                return checkBlockDefExtCompat(prev, incoming);
            }
            if ((incoming.flags() & McntDefs.BLK_DOUBLE_TALL) != 0 || !incoming.stateProps().isEmpty()) {
                return "Block '" + incoming.id() + "' changed double_tall or MBSP state properties";
            }
            long existingStates = existing.getStateDefinition().getPossibleStates().size();
            long incomingStates = expectedStateCountLong(incoming);
            if (existingStates != incomingStates) {
                return "Block '" + incoming.id() + "' changed state count from "
                    + existingStates + " to " + incomingStates;
            }
            return null;
        }
        if (prev != null) {
            if (prev.base().kind() != incoming.base().kind()) {
                return "Block '" + incoming.id() + "' changed base kind from "
                    + prev.base().kind() + " to " + incoming.base().kind();
            }
            if (prev.base().kind() == McntDefs.BLOCK_BASE_CHEST
                && prev.base().isDoubleChest() != incoming.base().isDoubleChest()) {
                return "Block '" + incoming.id() + "' changed chest double flag from "
                    + prev.base().isDoubleChest() + " to " + incoming.base().isDoubleChest();
            }
            if (prev.stateBits() != incoming.stateBits()) {
                return "Block '" + incoming.id() + "' changed state_bits from 0x"
                    + Integer.toHexString(prev.stateBits()) + " to 0x" + Integer.toHexString(incoming.stateBits());
            }
            return checkBlockDefExtCompat(prev, incoming);
        }
        long existingStates = existing.getStateDefinition().getPossibleStates().size();
        long incomingStates = expectedStateCountLong(incoming);
        if (existingStates != incomingStates) {
            return "Block '" + incoming.id() + "' changed state count from "
                + existingStates + " to " + incomingStates;
        }
        return null;
    }

    private static String checkBlockDefExtCompat(McntDefs.BlockDef prev, McntDefs.BlockDef incoming) {
        if (((prev.flags() ^ incoming.flags()) & McntDefs.BLK_DOUBLE_TALL) != 0) {
            return "Block '" + incoming.id() + "' changed BLK_DOUBLE_TALL flag";
        }
        if (((prev.flags() ^ incoming.flags()) & McntDefs.BLK_AIR) != 0) {
            return "Block '" + incoming.id() + "' changed BLK_AIR flag";
        }
        if (!sameStateProps(prev.stateProps(), incoming.stateProps())) {
            return "Block '" + incoming.id() + "' changed MBSP state properties";
        }
        return null;
    }

    private static boolean sameStateProps(
        List<McntDefs.StatePropDef> a,
        List<McntDefs.StatePropDef> b
    ) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            McntDefs.StatePropDef pa = a.get(i);
            McntDefs.StatePropDef pb = b.get(i);
            // Ignore slot-local propIdx so adding an unrelated block's property does not force restart.
            if (pa.kind() != pb.kind()
                || pa.bitWidth() != pb.bitWidth()
                || pa.valueCount() != pb.valueCount()
                || pa.minVal() != pb.minVal()
                || pa.defaultVal() != pb.defaultVal()
                || pa.idHash() != pb.idHash()
                || !pa.id().equals(pb.id())
                || !pa.propName().equals(pb.propName())
                || !pa.enumValues().equals(pb.enumValues())) {
                return false;
            }
        }
        return true;
    }

    private static String checkExistingEffectCompat(
        McntDefs.EffectDef incoming,
        McntDefs.EffectDef prev,
        MobEffect existing
    ) {
        if (existing != null && !(existing instanceof MarrowMobEffect)) {
            return "Status effect '" + incoming.id + "' conflicts with existing non-Marrow effect";
        }
        McntDefs.EffectDef baseline = prev;
        if (baseline == null && existing instanceof MarrowMobEffect mme) {
            baseline = mme.def();
        }
        if (baseline == null) {
            return "Status effect '" + incoming.id + "' conflicts with existing non-Marrow effect";
        }
        return checkEffectDefCompat(baseline, incoming);
    }

    static String checkEffectDefCompat(McntDefs.EffectDef prev, McntDefs.EffectDef incoming) {
        if (!prev.id.equals(incoming.id)) {
            return "Status effect '" + incoming.id + "' hash collides with existing '" + prev.id + "'";
        }
        if (prev.category != incoming.category) {
            return "Status effect '" + incoming.id + "' changed category from "
                + prev.category + " to " + incoming.category;
        }
        if (prev.colorRgba != incoming.colorRgba) {
            return "Status effect '" + incoming.id + "' changed color_rgba from 0x"
                + Integer.toHexString(prev.colorRgba) + " to 0x" + Integer.toHexString(incoming.colorRgba);
        }
        if (prev.isInstant != incoming.isInstant) {
            return "Status effect '" + incoming.id + "' changed is_instant from "
                + prev.isInstant + " to " + incoming.isInstant;
        }
        if (prev.tickInterval != incoming.tickInterval) {
            return "Status effect '" + incoming.id + "' changed tick_interval from "
                + prev.tickInterval + " to " + incoming.tickInterval;
        }
        if (prev.flags != incoming.flags) {
            return "Status effect '" + incoming.id + "' changed flags from 0x"
                + Integer.toHexString(prev.flags) + " to 0x" + Integer.toHexString(incoming.flags);
        }
        return null;
    }

    private static String checkExistingParticleCompat(McntDefs.ParticleDef incoming, McntDefs.ParticleDef prev) {
        if (prev == null) {
            return "Particle type '" + incoming.id() + "' conflicts with existing non-Marrow particle";
        }
        return checkParticleDefCompat(prev, incoming);
    }

    static String checkParticleDefCompat(McntDefs.ParticleDef prev, McntDefs.ParticleDef incoming) {
        if (!prev.id().equals(incoming.id())) {
            return "Particle type '" + incoming.id() + "' hash collides with existing '" + prev.id() + "'";
        }
        if (prev.flags() != incoming.flags()) {
            return "Particle type '" + incoming.id() + "' changed flags from 0x"
                + Integer.toHexString(prev.flags()) + " to 0x" + Integer.toHexString(incoming.flags());
        }
        if (prev.colorRgba() != incoming.colorRgba()) {
            return "Particle type '" + incoming.id() + "' changed color_rgba from 0x"
                + Integer.toHexString(prev.colorRgba()) + " to 0x" + Integer.toHexString(incoming.colorRgba());
        }
        if (Float.compare(prev.size(), incoming.size()) != 0) {
            return "Particle type '" + incoming.id() + "' changed size from "
                + prev.size() + " to " + incoming.size();
        }
        if (Float.compare(prev.gravity(), incoming.gravity()) != 0) {
            return "Particle type '" + incoming.id() + "' changed gravity from "
                + prev.gravity() + " to " + incoming.gravity();
        }
        if (prev.lifetimeTicks() != incoming.lifetimeTicks()) {
            return "Particle type '" + incoming.id() + "' changed lifetime_ticks from "
                + prev.lifetimeTicks() + " to " + incoming.lifetimeTicks();
        }
        if (prev.texId() != incoming.texId()) {
            return "Particle type '" + incoming.id() + "' changed tex_id from "
                + prev.texId() + " to " + incoming.texId();
        }
        return null;
    }

    private static List<String> computeRetainedIds(Collection<String> previousSlotIds, SlotContent slot) {
        if (previousSlotIds == null || previousSlotIds.isEmpty()) {
            return List.of();
        }
        Set<String> next = slot.allIds();
        TreeSet<String> retained = new TreeSet<>();
        for (String id : previousSlotIds) {
            if (id != null && !id.isEmpty() && !next.contains(id)) {
                retained.add(id);
            }
        }
        return List.copyOf(retained);
    }

    private static Msh2ShapeReader remapBlockShapes(Msh2ShapeReader slotShapes, int localIdx, int targetDefId) {
        if (slotShapes == null || !slotShapes.hasAnyShape(localIdx)) {
            return null;
        }
        if (targetDefId == localIdx) {
            return slotShapes;
        }
        // Encode a minimal CRC-sealed MSH2 frame for this single block (avoids O(N^2) full-table copies).
        int[] stateKeys = slotShapes.stateKeysForBlock(localIdx);
        Arrays.sort(stateKeys);
        record Entry(int stateKey, int channel, Msh2ShapeReader.QuarterBox[] boxes) {}
        ArrayList<Entry> entries = new ArrayList<>();
        int totalBoxes = 0;
        for (int sk : stateKeys) {
            for (int ch = 0; ch < Msh2ShapeReader.CHANNEL_COUNT; ch++) {
                Msh2ShapeReader.QuarterBox[] boxes = slotShapes.lookupQuarterBoxes(localIdx, sk, ch);
                if (boxes != null) {
                    entries.add(new Entry(sk, ch, boxes));
                    totalBoxes += boxes.length;
                }
            }
        }
        if (entries.isEmpty()) {
            return null;
        }
        int poolOff = Msh2ShapeReader.HEADER_BYTES + entries.size() * Msh2ShapeReader.INDEX_ENTRY_BYTES;
        int crcOff = poolOff + totalBoxes * Msh2ShapeReader.BOX_BYTES;
        byte[] buf = new byte[crcOff + Msh2ShapeReader.CRC_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, Msh2ShapeReader.MAGIC);
        bb.putShort(4, (short) Msh2ShapeReader.VERSION);
        bb.putShort(6, (short) 0);
        bb.putInt(8, entries.size());
        bb.putInt(12, totalBoxes);
        int boxCursor = 0;
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            int rec = Msh2ShapeReader.HEADER_BYTES + i * Msh2ShapeReader.INDEX_ENTRY_BYTES;
            bb.putInt(rec, targetDefId);
            bb.putShort(rec + 4, (short) e.stateKey());
            bb.put(rec + 6, (byte) e.channel());
            bb.put(rec + 7, (byte) 0);
            int cnt = e.boxes().length;
            bb.putInt(rec + 8, cnt == 0 ? 0 : boxCursor);
            bb.putInt(rec + 12, cnt);
            for (Msh2ShapeReader.QuarterBox qb : e.boxes()) {
                int at = poolOff + boxCursor * Msh2ShapeReader.BOX_BYTES;
                bb.putShort(at, qb.minX);
                bb.putShort(at + 2, qb.minY);
                bb.putShort(at + 4, qb.minZ);
                bb.putShort(at + 6, qb.maxX);
                bb.putShort(at + 8, qb.maxY);
                bb.putShort(at + 10, qb.maxZ);
                boxCursor++;
            }
        }
        CRC32 crc = new CRC32();
        crc.update(buf, 0, crcOff);
        bb.putInt(crcOff, (int) crc.getValue());
        return Msh2ShapeReader.parse(buf);
    }

    // -----------------------------------------------------------------------
    // Deterministic digests (XXH64, seed 0)
    // -----------------------------------------------------------------------

    /**
     * Computes {@code registry_id_digest} (XXH64, seed {@code 0}) over the network-synced
     * numeric-ID tables in fixed order: {@code minecraft:block}, {@code minecraft:item},
     * {@code minecraft:entity_type}, {@code minecraft:sound_event},
     * {@link Block#BLOCK_STATE_REGISTRY}, and (when either contains entries above vanilla)
     * {@code minecraft:mob_effect} and {@code minecraft:particle_type}, including each table's
     * {@code vanillaCount} and every entry added at index {@code >= vanillaCount}.
     *
     * <p>Returns {@code 0L} when zero entries are registered above the vanilla snapshot (and
     * maps an accidental {@code 0L} hash of non-empty additions to {@code 1L}).
     */
    public static long computeRegistryIdDigest() {
        VanillaSnapshot snap = requireVanillaSnapshot();
        int blockSize = BuiltInRegistries.BLOCK.size();
        int itemSize = BuiltInRegistries.ITEM.size();
        int entitySize = BuiltInRegistries.ENTITY_TYPE.size();
        int soundSize = BuiltInRegistries.SOUND_EVENT.size();
        int stateSize = Block.BLOCK_STATE_REGISTRY.size();
        int mobEffectSize = BuiltInRegistries.MOB_EFFECT.size();
        int potionSize = BuiltInRegistries.POTION.size();
        int particleSize = BuiltInRegistries.PARTICLE_TYPE.size();
        if (blockSize == snap.block().count()
            && itemSize == snap.item().count()
            && entitySize == snap.entityType().count()
            && soundSize == snap.soundEvent().count()
            && stateSize == snap.blockStateCount()
            && mobEffectSize == snap.mobEffect().count()
            && potionSize == snap.potion().count()
            && particleSize == snap.particleType().count()) {
            return 0L;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        appendRegistryDigest(out, "minecraft:block", BuiltInRegistries.BLOCK, snap.block().count());
        appendRegistryDigest(out, "minecraft:item", BuiltInRegistries.ITEM, snap.item().count());
        appendRegistryDigest(out, "minecraft:entity_type", BuiltInRegistries.ENTITY_TYPE, snap.entityType().count());
        appendRegistryDigest(out, "minecraft:sound_event", BuiltInRegistries.SOUND_EVENT, snap.soundEvent().count());

        int vanillaStates = snap.blockStateCount();
        if (stateSize < vanillaStates) {
            throw new IllegalStateException(
                "BLOCK_STATE_REGISTRY shrank below vanilla count: " + stateSize + " < " + vanillaStates);
        }
        writeU32Le(out, vanillaStates);
        writeU32Le(out, stateSize - vanillaStates);
        Block cachedBlock = null;
        IdentityHashMap<BlockState, Integer> cachedStateIdx = null;
        for (int s = vanillaStates; s < stateSize; s++) {
            BlockState state = Block.BLOCK_STATE_REGISTRY.byId(s);
            if (state == null) {
                throw new IllegalStateException("Null BlockState at ID " + s + " in BLOCK_STATE_REGISTRY");
            }
            Block block = state.getBlock();
            if (block != cachedBlock) {
                List<BlockState> possible = block.getStateDefinition().getPossibleStates();
                IdentityHashMap<BlockState, Integer> idxMap = new IdentityHashMap<>(possible.size() * 2);
                for (int k = 0; k < possible.size(); k++) {
                    idxMap.put(possible.get(k), k);
                }
                cachedBlock = block;
                cachedStateIdx = idxMap;
            }
            Integer stateIndex = cachedStateIdx.get(state);
            if (stateIndex == null) {
                throw new IllegalStateException("BlockState at ID " + s + " missing from owning block definition");
            }
            int blockId = BuiltInRegistries.BLOCK.getId(block);
            writeU32Le(out, s);
            writeU32Le(out, blockId);
            writeU32Le(out, stateIndex.intValue());
        }
        if (mobEffectSize != snap.mobEffect().count() || particleSize != snap.particleType().count()) {
            appendRegistryDigest(out, "minecraft:mob_effect", BuiltInRegistries.MOB_EFFECT, snap.mobEffect().count());
            appendRegistryDigest(
                out, "minecraft:particle_type", BuiltInRegistries.PARTICLE_TYPE, snap.particleType().count());
        }
        if (potionSize != snap.potion().count()) {
            appendRegistryDigest(out, "minecraft:potion", BuiltInRegistries.POTION, snap.potion().count());
        }
        byte[] bytes = out.toByteArray();
        long h = Xxh64.hash(bytes, 0, bytes.length, 0L);
        return h == 0L ? 1L : h;
    }

    private static <T> void appendRegistryDigest(
        ByteArrayOutputStream out,
        String regKey,
        Registry<T> registry,
        int vanillaCount
    ) {
        int size = registry.size();
        if (size < vanillaCount) {
            throw new IllegalStateException(
                "Registry " + regKey + " shrank below vanilla count: " + size + " < " + vanillaCount);
        }
        byte[] regKeyBytes = regKey.getBytes(StandardCharsets.UTF_8);
        writeBytesWithLen(out, regKeyBytes);
        writeU32Le(out, vanillaCount);
        writeU32Le(out, size - vanillaCount);
        for (int i = vanillaCount; i < size; i++) {
            Optional<Holder.Reference<T>> holder = registry.get(i);
            if (holder.isEmpty()) {
                throw new IllegalStateException("Missing holder at ID " + i + " in " + regKey);
            }
            writeBytesWithLen(out, regKeyBytes);
            writeU32Le(out, i);
            writeBytesWithLen(out, holder.get().key().identifier().toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * Computes {@code canonical_content_hash} (XXH64, seed {@code 0}) over sorted {@code .Both}
     * {@code (id, version)} pairs followed by merged {@code SECT_CONTENT_DEFS} bytes, so a
     * single fused {@code pack.clot} matches a multi-{@code .clot} layout with identical content.
     *
     * <p>Valid {@code MTAG} v1 payloads (returned by {@code QUERY_CLOT_SECTION} when no mounted
     * slot carries {@code MCNT}) are treated as empty {@code MCNT} so contentless and
     * client-only mods do not skew the hash; corrupt or unknown bytes remain hashed.
     *
     * <p>Returns {@code 0L} when both inputs are empty (and maps an accidental {@code 0L} hash
     * of non-empty input to {@code 1L}).
     */
    public static long computeCanonicalContentHash(Collection<ModIdVersion> bothMods, byte[] mergedMcntBytes) {
        int mcntLen = (mergedMcntBytes == null || HostCoreRuntime.isValidMtagV1(mergedMcntBytes))
            ? 0 : mergedMcntBytes.length;
        if ((bothMods == null || bothMods.isEmpty()) && mcntLen == 0) {
            return 0L;
        }
        ArrayList<ModIdVersion> sorted = bothMods == null ? new ArrayList<>() : new ArrayList<>(bothMods);
        sorted.sort(Comparator.comparing(ModIdVersion::id).thenComparing(ModIdVersion::version));
        byte[][] idBytes = new byte[sorted.size()][];
        byte[][] verBytes = new byte[sorted.size()][];
        int total = 8; // u32 modCount + u32 mcntLen
        for (int i = 0; i < sorted.size(); i++) {
            ModIdVersion mv = Objects.requireNonNull(sorted.get(i), "bothMods entry");
            idBytes[i] = mv.id().getBytes(StandardCharsets.UTF_8);
            verBytes[i] = mv.version().getBytes(StandardCharsets.UTF_8);
            total = Math.addExact(total, Math.addExact(8, Math.addExact(idBytes[i].length, verBytes[i].length)));
        }
        total = Math.addExact(total, mcntLen);
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            bb.putInt(idBytes[i].length);
            bb.put(idBytes[i]);
            bb.putInt(verBytes[i].length);
            bb.put(verBytes[i]);
        }
        bb.putInt(mcntLen);
        if (mcntLen > 0) {
            bb.put(mergedMcntBytes, 0, mcntLen);
        }
        long h = Xxh64.hash(buf, 0, buf.length, 0L);
        return h == 0L ? 1L : h;
    }

    // -----------------------------------------------------------------------
    // Static bytecode-trampoline helpers invoked by Mc264Hooks-injected methods
    // -----------------------------------------------------------------------

    /** Returns an unmodifiable identity-backed copy of {@code map.keySet()}. */
    public static Set<?> copyIdentityKeySet(Map<?, ?> map) {
        if (map == null || map.isEmpty()) {
            return Set.of();
        }
        Set<Object> copy = Collections.newSetFromMap(new IdentityHashMap<>(map.size() * 2));
        copy.addAll(map.keySet());
        return Collections.unmodifiableSet(copy);
    }

    /**
     * Truncates {@link MappedRegistry}'s backing collections to {@code keepCount}, drops stray
     * unbound {@code byKey} entries absent from {@code byLocation}, and retains only
     * {@code keepFrozenTags} in {@code frozenTags} when non-null.
     *
     * <p>{@code byIdObj} and {@code toIdObj} are typed as {@link Object} so offline
     * {@code ClassFile.verify} without {@code fastutil} on the resolver classpath succeeds with
     * zero hierarchy errors.
     */
    public static void truncateRegistryBacking(
        int keepCount,
        Object byIdObj,
        Object toIdObj,
        Map<?, ?> byLocation,
        Map<?, ?> byKey,
        Map<?, ?> byValue,
        Map<?, ?> registrationInfos,
        Map<?, ?> frozenTags,
        Set<?> keepFrozenTags
    ) {
        ObjectList<?> byId = (ObjectList<?>) byIdObj;
        Reference2IntMap<?> toId = (Reference2IntMap<?>) toIdObj;
        int size = byId.size();
        if (keepCount < 0 || keepCount > size) {
            throw new IllegalArgumentException(
                "keepCount out of bounds: " + keepCount + " (registry size " + size + ")");
        }
        Set<Holder.Reference<?>> unboundRemoved = null;
        for (int i = size - 1; i >= keepCount; i--) {
            Object rawRef = byId.remove(i);
            if (!(rawRef instanceof Holder.Reference<?> ref)) {
                continue;
            }
            ResourceKey<?> key = ref.key();
            if (key != null) {
                byLocation.remove(key.identifier());
                byKey.remove(key);
                registrationInfos.remove(key);
            }
            if (ref.isBound()) {
                Object val = ref.value();
                toId.removeInt(val);
                byValue.remove(val);
            } else {
                if (unboundRemoved == null) {
                    unboundRemoved = Collections.newSetFromMap(new IdentityHashMap<>());
                }
                unboundRemoved.add(ref);
            }
        }
        if (unboundRemoved != null) {
            Iterator<? extends Map.Entry<?, ?>> it = byValue.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<?, ?> entry = it.next();
                if (unboundRemoved.contains(entry.getValue())) {
                    toId.removeInt(entry.getKey());
                    it.remove();
                }
            }
        }
        if (byKey.size() != byLocation.size()) {
            Iterator<?> it = byKey.keySet().iterator();
            while (it.hasNext()) {
                Object k = it.next();
                if (k instanceof ResourceKey<?> rk && !byLocation.containsKey(rk.identifier())) {
                    registrationInfos.remove(rk);
                    it.remove();
                }
            }
        }
        if (keepFrozenTags != null && frozenTags != null) {
            frozenTags.keySet().retainAll(keepFrozenTags);
        }
    }

    /** Truncates {@code IdMapper.idToT} to {@code keepCount} and removes dropped entries from {@code tToId}. */
    public static void truncateIdMapperBacking(int keepCount, List<?> idToT, Object toIdObj) {
        Reference2IntMap<?> tToId = (Reference2IntMap<?>) toIdObj;
        int size = idToT.size();
        if (keepCount < 0 || keepCount > size) {
            throw new IllegalArgumentException(
                "keepCount out of bounds: " + keepCount + " (IdMapper size " + size + ")");
        }
        for (int i = size - 1; i >= keepCount; i--) {
            Object val = idToT.remove(i);
            if (val != null) {
                tToId.removeInt(val);
            }
        }
    }

    /** Truncates {@code list} in place to {@code keepCount} elements. */
    public static void truncateList(List<?> list, int keepCount) {
        int size = list.size();
        if (keepCount < 0 || keepCount > size) {
            throw new IllegalArgumentException(
                "keepCount out of bounds: " + keepCount + " (list size " + size + ")");
        }
        if (keepCount < size) {
            list.subList(keepCount, size).clear();
        }
    }

    /**
     * Removes entries from {@code StatType.map} whose key is no longer present in {@code registry}.
     * Uses {@link Registry#getResourceKey(Object)} because {@code DefaultedMappedRegistry}
     * overrides {@code getId} and {@code getKey} to fall back to the default entry.
     */
    @SuppressWarnings("unchecked")
    public static int pruneStatTypeMap(Registry<?> registry, Map<?, ?> map) {
        if (registry == null || map == null || map.isEmpty()) {
            return 0;
        }
        Registry<Object> rawReg = (Registry<Object>) registry;
        int removed = 0;
        Iterator<?> it = map.keySet().iterator();
        while (it.hasNext()) {
            Object key = it.next();
            if (rawReg.getResourceKey(key).isEmpty()) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    // -----------------------------------------------------------------------
    // Internal helpers
    // -----------------------------------------------------------------------

    static long effectiveHash(long declaredHash, String id) {
        return declaredHash != 0L ? declaredHash : Xxh64.hash(id);
    }

    private static MarrowRegistryReset requireRegistryReset(Registry<?> registry) {
        if (!(registry instanceof MarrowRegistryReset reset)) {
            throw new IllegalStateException(
                "Registry " + registry.key().identifier()
                    + " was not transformed with MarrowRegistryReset in premain");
        }
        return reset;
    }

    private static MarrowIdMapperReset requireIdMapperReset(Object mapper) {
        if (!(mapper instanceof MarrowIdMapperReset reset)) {
            throw new IllegalStateException("IdMapper was not transformed with MarrowIdMapperReset in premain");
        }
        return reset;
    }

    private static MarrowListReset requireListReset(Object listOwner) {
        if (!(listOwner instanceof MarrowListReset reset)) {
            throw new IllegalStateException(
                "DataComponentInitializers was not transformed with MarrowListReset in premain");
        }
        return reset;
    }

    private static McntDefs.BlockDef rebaseBlockDef(McntDefs.BlockDef bd, int newDefId) {
        if (bd.defId() == newDefId) {
            return bd;
        }
        return new McntDefs.BlockDef(
            newDefId, bd.id(), bd.idHash(), bd.hardness(), bd.blastRes(), bd.lightLevel(),
            bd.minToolTier(), bd.renderLayer(), bd.toolKindMask(), bd.stateBits(), bd.flags(),
            bd.modelId(), bd.lootTableId(), bd.mapColor(), bd.base(), bd.stateProps(), bd.sound(), bd.extras()
        );
    }

    private static ItemDef88 rebaseItemDef(ItemDef88 it, int newDefId, int newBlockId, int newTabId) {
        return new ItemDef88(
            newDefId, it.id, it.idHash, it.nameOff, it.nameLen, it.maxStack, it.enchantability,
            it.durability, it.rarity, it.category, it.harvestTier, it.armorSlot, it.attackDamage,
            it.attackSpeed, it.miningSpeed, it.armorDefense, it.armorToughness, it.knockbackRes,
            it.nutrition, it.reserved54, it.saturation, it.flags, it.energyCap,
            newBlockId, it.modelId, newTabId, it.reserved84
        ).withExtras(it.extras).withDisplay(it.display);
    }

    private static McntDefs.EntityDef rebaseEntityDef(McntDefs.EntityDef ed, int newDefId) {
        if (ed.defId == newDefId) {
            return ed;
        }
        return new McntDefs.EntityDef(
            newDefId, ed.id, ed.idHash, ed.nameOff, ed.nameLen, ed.width, ed.height, ed.eyeHeight,
            ed.maxHp, ed.moveSpeed, ed.attackDmg, ed.armor, ed.trackingRange, ed.updateInterval,
            ed.spawnGroup, ed.flags, ed.modelId, ed.seats, ed.noSneakDismount, ed.base
        );
    }

    private static McntDefs.EffectDef rebaseEffectDef(McntDefs.EffectDef ed, int newDefId) {
        if (ed.defId == newDefId) {
            return ed;
        }
        return new McntDefs.EffectDef(
            newDefId, ed.id, ed.idHash, ed.nameOff, ed.nameLen,
            ed.colorRgba, ed.category, ed.isInstant, ed.tickInterval, ed.flags
        );
    }

    private static McntDefs.SoundDef rebaseSoundDef(McntDefs.SoundDef sd, int newDefId) {
        if (sd.defId() == newDefId) {
            return sd;
        }
        return new McntDefs.SoundDef(
            newDefId, sd.id(), sd.idHash(), sd.subtitle(), sd.volume(), sd.pitch(), sd.range(), sd.flags()
        );
    }

    private static McntDefs.ParticleDef rebaseParticleDef(McntDefs.ParticleDef pd, int newDefId) {
        if (pd.defId() == newDefId) {
            return pd;
        }
        return new McntDefs.ParticleDef(
            newDefId, pd.id(), pd.idHash(), pd.colorRgba(), pd.size(),
            pd.gravity(), pd.lifetimeTicks(), pd.texId(), pd.flags()
        );
    }

    private static int readLe32(byte[] d, int i) {
        return (d[i] & 0xFF)
            | ((d[i + 1] & 0xFF) << 8)
            | ((d[i + 2] & 0xFF) << 16)
            | ((d[i + 3] & 0xFF) << 24);
    }

    private static void writeU32Le(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    private static void writeBytesWithLen(ByteArrayOutputStream out, byte[] bytes) {
        writeU32Le(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }
}
