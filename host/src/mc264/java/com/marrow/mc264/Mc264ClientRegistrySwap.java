package com.marrow.mc264;

import com.marrow.bridge.MarrowCreativeReset;
import com.marrow.bridge.MarrowRegistryReset;
import com.marrow.hostcore.McntDefs;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntityType;

/**
 * Client-only companion to {@link Mc264RegistrySwap} owning
 * {@link BuiltInClientRegistries#ENTITY_RENDERER},
 * {@link BuiltInClientRegistries#PARTICLE_PROVIDER}, {@code ParticleResources.SPRITE_SETS} and
 * cached {@code ParticleResources.providers} maps, {@code CreativeModeInventoryScreen} static
 * state, and {@link CreativeTabPages#reset()}.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}; never loaded on a
 * dedicated server.
 */
public final class Mc264ClientRegistrySwap {
    private static final Object SNAPSHOT_LOCK = new Object();
    private static volatile Mc264RegistrySwap.RegistrySnapshot vanillaEntityRendererSnapshot;
    private static volatile Mc264RegistrySwap.RegistrySnapshot vanillaParticleProviderSnapshot;
    private static volatile Map<?, ?> particleSpriteSets;
    private static volatile Set<?> vanillaSpriteSetKeys = Set.of();
    private static final CopyOnWriteArrayList<WeakReference<Map<ParticleType<?>, ParticleProvider<?>>>>
        PARTICLE_PROVIDER_LOOKUPS = new CopyOnWriteArrayList<>();

    private Mc264ClientRegistrySwap() {}

    /** Returns the captured vanilla {@code ENTITY_RENDERER} snapshot, or {@code null} if not yet captured. */
    public static Mc264RegistrySwap.RegistrySnapshot vanillaEntityRendererSnapshot() {
        return vanillaEntityRendererSnapshot;
    }

    /** Returns the captured vanilla {@code PARTICLE_PROVIDER} snapshot, or {@code null} if not yet captured. */
    public static Mc264RegistrySwap.RegistrySnapshot vanillaParticleProviderSnapshot() {
        return vanillaParticleProviderSnapshot;
    }

    /**
     * Captures the immutable vanilla-only snapshot of {@code BuiltInClientRegistries.PARTICLE_PROVIDER}
     * and {@code ParticleResources.SPRITE_SETS} keys once at the tail of
     * {@code ParticleResources.bootstrap}, immediately before {@link Mc264Particles} registers mod
     * particle providers.
     */
    public static void captureVanillaParticleProvidersOnce(WritableRegistry<?> registry, Map<?, ?> spriteSets) {
        if (registry == null || vanillaParticleProviderSnapshot != null) {
            return;
        }
        synchronized (SNAPSHOT_LOCK) {
            if (vanillaParticleProviderSnapshot != null) {
                return;
            }
            if (!(registry instanceof MarrowRegistryReset reset) || reset.marrow$isFrozen()) {
                return;
            }
            Mc264RegistrySwap.RegistrySnapshot snap = Mc264RegistrySwap.snapshotRegistry(registry);
            Mc264RegistrySwap.registerVanillaFloor(snap);
            if (spriteSets != null) {
                particleSpriteSets = spriteSets;
                vanillaSpriteSetKeys = Set.copyOf(spriteSets.keySet());
            }
            vanillaParticleProviderSnapshot = snap;
        }
    }

    /**
     * Tail hook for {@code ParticleResources.<init>()}. Tracks the instance's cached
     * {@code providers} lookup map (built once in the constructor and not refreshed by
     * {@code ParticleResources.reload}) via a weak reference so {@link #fullRebuild} and
     * {@link #appendContent} keep live particle spawning in sync without reflection.
     */
    @SuppressWarnings("unchecked")
    public static void onParticleResourcesInit(Map<?, ?> providers) {
        if (providers == null) {
            return;
        }
        Map<ParticleType<?>, ParticleProvider<?>> typed =
            (Map<ParticleType<?>, ParticleProvider<?>>) providers;
        pruneDeadProviderLookups();
        for (WeakReference<Map<ParticleType<?>, ParticleProvider<?>>> ref : PARTICLE_PROVIDER_LOOKUPS) {
            if (ref.get() == typed) {
                return;
            }
        }
        PARTICLE_PROVIDER_LOOKUPS.add(new WeakReference<>(typed));
    }

    static boolean hasParticleSpriteSet(ResourceKey<ParticleProvider<?>> key) {
        Map<?, ?> map = particleSpriteSets;
        return map != null && key != null && map.containsKey(key);
    }

    static int particleSpriteSetCount() {
        Map<?, ?> map = particleSpriteSets;
        return map != null ? map.size() : 0;
    }

    private static void pruneDeadProviderLookups() {
        PARTICLE_PROVIDER_LOOKUPS.removeIf(ref -> ref.get() == null);
    }

    private static void syncParticleProviderLookups() {
        if (PARTICLE_PROVIDER_LOOKUPS.isEmpty()) {
            return;
        }
        pruneDeadProviderLookups();
        if (PARTICLE_PROVIDER_LOOKUPS.isEmpty()) {
            return;
        }
        Registry<ParticleProvider<?>> ppReg = BuiltInClientRegistries.PARTICLE_PROVIDER;
        for (WeakReference<Map<ParticleType<?>, ParticleProvider<?>>> ref : PARTICLE_PROVIDER_LOOKUPS) {
            Map<ParticleType<?>, ParticleProvider<?>> map = ref.get();
            if (map == null) {
                continue;
            }
            map.clear();
            for (ParticleType<?> type : BuiltInRegistries.PARTICLE_TYPE) {
                Identifier id = BuiltInRegistries.PARTICLE_TYPE.getKey(type);
                if (id == null) {
                    continue;
                }
                ParticleProvider<?> provider = ppReg.getValue(id);
                if (provider != null) {
                    map.put(type, provider);
                }
            }
        }
    }

    private static void pruneModParticleSpriteSets() {
        Map<?, ?> map = particleSpriteSets;
        if (map != null) {
            map.keySet().retainAll(vanillaSpriteSetKeys);
        }
    }

    /**
     * Captures the immutable vanilla-only snapshot of {@code BuiltInClientRegistries.ENTITY_RENDERER}
     * once at the start of {@link Mc264Adapter#onRegisterEntityRenderers}, before Marrow adds any
     * placeholder renderer providers.
     */
    public static void captureVanillaEntityRenderersOnce(Registry<?> registry) {
        if (registry == null || vanillaEntityRendererSnapshot != null) {
            return;
        }
        synchronized (SNAPSHOT_LOCK) {
            if (vanillaEntityRendererSnapshot != null) {
                return;
            }
            if (!(registry instanceof MarrowRegistryReset reset) || reset.marrow$isFrozen()) {
                return;
            }
            Mc264RegistrySwap.RegistrySnapshot snap = Mc264RegistrySwap.snapshotRegistry(registry);
            Mc264RegistrySwap.registerVanillaFloor(snap);
            vanillaEntityRendererSnapshot = snap;
        }
    }

    /** Returns {@code true} when {@code mc} has an active {@link LoadingOverlay}. */
    public static boolean hasActiveLoadingOverlay(Minecraft mc) {
        return mc != null && mc.gui != null && mc.gui.overlay() instanceof LoadingOverlay;
    }

    /**
     * Returns {@code true} when the client is safe for a {@code FULL_REBUILD}: no loaded level,
     * no running integrated server, and no active {@link LoadingOverlay}.
     */
    public static boolean canFullRebuild(Minecraft mc) {
        return mc == null
            || (mc.level == null && mc.getSingleplayerServer() == null && !hasActiveLoadingOverlay(mc));
    }

    /**
     * Runs a full shared + client registry rebuild after verifying {@link #canFullRebuild(Minecraft)}
     * against {@code adapter}'s attached {@link Minecraft} instance (if any).
     */
    public static Mc264RegistrySwap.FullRebuildResult fullRebuild(Mc264Adapter adapter) {
        Objects.requireNonNull(adapter, "adapter");
        return fullRebuild(adapter, adapter.clientInstance());
    }

    /**
     * Runs a full shared + client registry rebuild after verifying {@link #canFullRebuild(Minecraft)}.
     */
    public static Mc264RegistrySwap.FullRebuildResult fullRebuild(Mc264Adapter adapter, Minecraft mc) {
        Objects.requireNonNull(adapter, "adapter");
        if (!canFullRebuild(mc)) {
            throw new IllegalStateException(
                "Cannot run fullRebuild while a level, IntegratedServer, or LoadingOverlay is active");
        }
        return Mc264RegistrySwap.fullRebuild(
            adapter,
            () -> resetClient(adapter),
            Mc264ClientRegistrySwap::resetClientToVanilla
        );
    }

    /**
     * Reverts and re-populates {@link BuiltInClientRegistries#ENTITY_RENDERER} (when bootstrapped),
     * resets {@code CreativeModeInventoryScreen.selectedTab} and {@code CONTAINER}, and calls
     * {@link CreativeTabPages#reset()}.
     */
    @SuppressWarnings("unchecked")
    public static void resetClient(Mc264Adapter adapter) {
        Objects.requireNonNull(adapter, "adapter");
        Mc264RegistrySwap.RegistrySnapshot snap = vanillaEntityRendererSnapshot;
        if (snap != null) {
            Registry<EntityRendererProvider<?>> reg = BuiltInClientRegistries.ENTITY_RENDERER;
            if (!(reg instanceof WritableRegistry<?>)) {
                throw new IllegalStateException("BuiltInClientRegistries.ENTITY_RENDERER is not a WritableRegistry");
            }
            WritableRegistry<EntityRendererProvider<?>> writable =
                (WritableRegistry<EntityRendererProvider<?>>) reg;
            try {
                Mc264RegistrySwap.revertAndUnfreeze(reg, snap);
                adapter.registerAllEntityRenderers(writable);
                Mc264RegistrySwap.freezeWithEmptyTags(reg);
            } catch (RuntimeException | Error failure) {
                Mc264RegistrySwap.runRollbackStep(failure, () -> {
                    Mc264RegistrySwap.revertAndUnfreeze(reg, snap);
                    Mc264RegistrySwap.freezeWithEmptyTags(reg);
                });
                Mc264RegistrySwap.runRollbackStep(failure, MarrowCreativeReset::resetScreenState);
                Mc264RegistrySwap.runRollbackStep(failure, CreativeTabPages::reset);
                throw failure;
            }
        }
        Mc264RegistrySwap.RegistrySnapshot ppSnap = vanillaParticleProviderSnapshot;
        if (ppSnap != null) {
            Registry<ParticleProvider<?>> ppReg = BuiltInClientRegistries.PARTICLE_PROVIDER;
            if (!(ppReg instanceof WritableRegistry<?>)) {
                throw new IllegalStateException("BuiltInClientRegistries.PARTICLE_PROVIDER is not a WritableRegistry");
            }
            WritableRegistry<ParticleProvider<?>> ppWritable = (WritableRegistry<ParticleProvider<?>>) ppReg;
            try {
                pruneModParticleSpriteSets();
                Mc264RegistrySwap.revertAndUnfreeze(ppReg, ppSnap);
                Mc264Particles.onRegisterParticleProviders(ppWritable);
                Mc264RegistrySwap.freezeWithEmptyTags(ppReg);
                syncParticleProviderLookups();
            } catch (RuntimeException | Error failure) {
                Mc264RegistrySwap.runRollbackStep(failure, Mc264ClientRegistrySwap::resetClientToVanilla);
                throw failure;
            }
        }
        Mc264BlockTintsClient.applyFromAdapter(adapter);
        Mc264LayeredItemModel.onModelsReloaded();
        Mc264EntityItemRenderer.reset();
        Mc264ArmorLayers.onModelsReloaded();
        Mc264ConnectedModels.onModelsReloaded();
        Mc264ConnectedRadiusModel.onModelsReloaded();
        MarrowCreativeReset.resetScreenState();
        CreativeTabPages.reset();
    }

    /**
     * Reverts {@link BuiltInClientRegistries#ENTITY_RENDERER} and
     * {@link BuiltInClientRegistries#PARTICLE_PROVIDER} (plus {@code ParticleResources.SPRITE_SETS})
     * to their frozen vanilla snapshots (when bootstrapped), and resets
     * {@code CreativeModeInventoryScreen} and {@link CreativeTabPages}, isolating each step so one
     * error cannot skip the others.
     */
    public static void resetClientToVanilla() {
        Throwable first = null;
        Mc264RegistrySwap.RegistrySnapshot snap = vanillaEntityRendererSnapshot;
        if (snap != null) {
            try {
                Registry<EntityRendererProvider<?>> reg = BuiltInClientRegistries.ENTITY_RENDERER;
                Mc264RegistrySwap.revertAndUnfreeze(reg, snap);
                Mc264RegistrySwap.freezeWithEmptyTags(reg);
            } catch (RuntimeException | Error err) {
                first = err;
            }
        }
        Mc264RegistrySwap.RegistrySnapshot ppSnap = vanillaParticleProviderSnapshot;
        if (ppSnap != null) {
            try {
                pruneModParticleSpriteSets();
                Registry<ParticleProvider<?>> ppReg = BuiltInClientRegistries.PARTICLE_PROVIDER;
                Mc264RegistrySwap.revertAndUnfreeze(ppReg, ppSnap);
                Mc264RegistrySwap.freezeWithEmptyTags(ppReg);
                syncParticleProviderLookups();
            } catch (RuntimeException | Error err) {
                if (first == null) first = err; else first.addSuppressed(err);
            }
        }
        try {
            MarrowCreativeReset.resetScreenState();
        } catch (RuntimeException | Error err) {
            if (first == null) first = err; else first.addSuppressed(err);
        }
        try {
            CreativeTabPages.reset();
        } catch (RuntimeException | Error err) {
            if (first == null) first = err; else first.addSuppressed(err);
        }
        Mc264LayeredItemModel.onModelsReloaded();
        Mc264EntityItemRenderer.reset();
        Mc264ArmorLayers.onModelsReloaded();
        Mc264ConnectedModels.reset();
        Mc264ConnectedRadiusModel.reset();
        if (first instanceof RuntimeException re) {
            throw re;
        }
        if (first instanceof Error err) {
            throw err;
        }
    }

    /**
     * Runs an append-only registry update on the client, guarding against an active
     * {@link LoadingOverlay}, registering placeholder {@code ENTITY_RENDERER} entries for any
     * newly added entities and {@code PARTICLE_PROVIDER} / {@code SPRITE_SETS} /
     * {@code ParticleResources.providers} entries for any newly added particles, and resetting
     * {@link CreativeTabPages} when items or tabs were added. Callers with an attached client must
     * invoke this method from the render thread.
     */
    public static Mc264RegistrySwap.AppendResult appendContent(
        Mc264Adapter adapter,
        Mc264RegistrySwap.SlotContent slot,
        Collection<String> previousSlotIds,
        MinecraftServer server,
        HolderLookup.Provider componentLookupProvider
    ) {
        Objects.requireNonNull(adapter, "adapter");
        Minecraft mc = adapter.clientInstance();
        if (hasActiveLoadingOverlay(mc)) {
            return Mc264RegistrySwap.AppendResult.rejected(
                false,
                "Cannot append registry content while LoadingOverlay is active",
                List.of(),
                adapter.runtime().packEpoch()
            );
        }
        Runnable[] rollbacks = new Runnable[2];
        Mc264RegistrySwap.AppendResult result = Mc264RegistrySwap.appendContent(
            adapter, slot, previousSlotIds, server, componentLookupProvider,
            newEntities -> rollbacks[0] = appendEntityRenderersWithRollback(adapter, newEntities),
            newParticles -> rollbacks[1] = appendParticleProvidersWithRollback(adapter, newParticles),
            () -> runClientRollbacks(rollbacks)
        );
        if (result.ok()) {
            Mc264BlockTintsClient.applyFromAdapter(adapter);
            Mc264ConnectedModels.onModelsReloaded();
            Mc264ConnectedRadiusModel.onModelsReloaded();
        }
        if (result.ok() && (result.addedItems() > 0 || result.addedTabs() > 0)) {
            CreativeTabPages.reset();
        }
        return result;
    }

    static void runClientRollbacks(Runnable[] rollbacks) {
        Throwable first = null;
        for (int i = rollbacks.length - 1; i >= 0; i--) {
            Runnable rb = rollbacks[i];
            if (rb == null) {
                continue;
            }
            rollbacks[i] = null;
            try {
                rb.run();
            } catch (RuntimeException | Error err) {
                if (first == null) first = err; else first.addSuppressed(err);
            }
        }
        if (first instanceof RuntimeException re) {
            throw re;
        }
        if (first instanceof Error err) {
            throw err;
        }
    }

    /**
     * Registers placeholder {@link EntityRendererProvider} instances for {@code newEntities}
     * without truncating existing {@link BuiltInClientRegistries#ENTITY_RENDERER} entries.
     */
    public static void appendEntityRenderers(Mc264Adapter adapter, List<EntityType<MarrowEntity>> newEntities) {
        appendEntityRenderersWithRollback(adapter, newEntities);
    }

    @SuppressWarnings("unchecked")
    static Runnable appendEntityRenderersWithRollback(
        Mc264Adapter adapter,
        List<EntityType<MarrowEntity>> newEntities
    ) {
        Objects.requireNonNull(adapter, "adapter");
        Mc264RegistrySwap.RegistrySnapshot snap = vanillaEntityRendererSnapshot;
        if (snap == null || newEntities == null || newEntities.isEmpty()) {
            return null;
        }
        Registry<EntityRendererProvider<?>> reg = BuiltInClientRegistries.ENTITY_RENDERER;
        if (!(reg instanceof WritableRegistry<?>)) {
            throw new IllegalStateException("BuiltInClientRegistries.ENTITY_RENDERER is not a WritableRegistry");
        }
        WritableRegistry<EntityRendererProvider<?>> writable =
            (WritableRegistry<EntityRendererProvider<?>>) reg;
        if (!(reg instanceof MarrowRegistryReset reset)) {
            throw new IllegalStateException(
                "BuiltInClientRegistries.ENTITY_RENDERER was not transformed with MarrowRegistryReset in premain");
        }
        int preCount = reg.size();
        Object preLifecycle = reset.marrow$lifecycle();
        Set<?> preFrozenTags = reset.marrow$frozenTagKeys();
        boolean unfroze = false;
        Object savedTags = null;
        try {
            savedTags = Mc264RegistrySwap.unfreezeForAppend(reg, snap.intrusive());
            unfroze = true;
            adapter.registerEntityRenderersFor(writable, newEntities);
            Mc264RegistrySwap.freezeAfterAppend(reg, savedTags);
        } catch (RuntimeException | Error failure) {
            if (unfroze) {
                rollbackClientRegistry(failure, reg, reset, preCount, snap.intrusive(),
                    preLifecycle, preFrozenTags, savedTags);
            }
            throw failure;
        }
        Object tagsToRestore = savedTags;
        return () -> {
            RuntimeException holder = new RuntimeException("ENTITY_RENDERER append rollback");
            rollbackClientRegistry(holder, reg, reset, preCount, snap.intrusive(),
                preLifecycle, preFrozenTags, tagsToRestore);
            rethrowSuppressed(holder);
        };
    }

    /**
     * Registers {@link ParticleProvider} instances (plus empty-initialized
     * {@code ParticleResources.SPRITE_SETS} slots and live {@code ParticleResources.providers}
     * entries) for {@code newParticles} without truncating existing
     * {@link BuiltInClientRegistries#PARTICLE_PROVIDER} entries.
     */
    public static void appendParticleProviders(
        Mc264Adapter adapter,
        Map<ParticleType<?>, McntDefs.ParticleDef> newParticles
    ) {
        appendParticleProvidersWithRollback(adapter, newParticles);
    }

    @SuppressWarnings("unchecked")
    static Runnable appendParticleProvidersWithRollback(
        Mc264Adapter adapter,
        Map<ParticleType<?>, McntDefs.ParticleDef> newParticles
    ) {
        Objects.requireNonNull(adapter, "adapter");
        Mc264RegistrySwap.RegistrySnapshot snap = vanillaParticleProviderSnapshot;
        if (snap == null || newParticles == null || newParticles.isEmpty()) {
            return null;
        }
        Registry<ParticleProvider<?>> reg = BuiltInClientRegistries.PARTICLE_PROVIDER;
        if (!(reg instanceof WritableRegistry<?>)) {
            throw new IllegalStateException("BuiltInClientRegistries.PARTICLE_PROVIDER is not a WritableRegistry");
        }
        WritableRegistry<ParticleProvider<?>> writable = (WritableRegistry<ParticleProvider<?>>) reg;
        if (!(reg instanceof MarrowRegistryReset reset)) {
            throw new IllegalStateException(
                "BuiltInClientRegistries.PARTICLE_PROVIDER was not transformed with MarrowRegistryReset in premain");
        }
        int preCount = reg.size();
        Object preLifecycle = reset.marrow$lifecycle();
        Set<?> preFrozenTags = reset.marrow$frozenTagKeys();
        Map<?, ?> spriteSets = particleSpriteSets;
        Set<?> preSpriteKeys = spriteSets != null ? Set.copyOf(spriteSets.keySet()) : null;
        ArrayList<Map.Entry<ParticleType<?>, ParticleProvider<?>>> addedLookups =
            new ArrayList<>(newParticles.size());
        boolean unfroze = false;
        Object savedTags = null;
        try {
            savedTags = Mc264RegistrySwap.unfreezeForAppend(reg, snap.intrusive());
            unfroze = true;
            Mc264Particles.registerParticleProvidersFor(
                writable,
                newParticles,
                adapter.runtime().diagnostics(),
                adapter.runtime().getVirtualPack(),
                true
            );
            Mc264RegistrySwap.freezeAfterAppend(reg, savedTags);
            if (!PARTICLE_PROVIDER_LOOKUPS.isEmpty()) {
                pruneDeadProviderLookups();
                for (ParticleType<?> type : newParticles.keySet()) {
                    Identifier id = type != null ? BuiltInRegistries.PARTICLE_TYPE.getKey(type) : null;
                    if (id == null) {
                        continue;
                    }
                    ParticleProvider<?> provider = reg.getValue(id);
                    if (provider == null) {
                        continue;
                    }
                    if (reg.getId(provider) >= preCount) {
                        addedLookups.add(Map.entry(type, provider));
                    }
                    for (WeakReference<Map<ParticleType<?>, ParticleProvider<?>>> ref : PARTICLE_PROVIDER_LOOKUPS) {
                        Map<ParticleType<?>, ParticleProvider<?>> map = ref.get();
                        if (map != null) {
                            map.putIfAbsent(type, provider);
                        }
                    }
                }
            }
        } catch (RuntimeException | Error failure) {
            rollbackParticleProviders(failure, reg, reset, unfroze, preCount, snap.intrusive(),
                preLifecycle, preFrozenTags, savedTags, spriteSets, preSpriteKeys, addedLookups);
            throw failure;
        }
        Object tagsToRestore = savedTags;
        return () -> {
            RuntimeException holder = new RuntimeException("PARTICLE_PROVIDER append rollback");
            rollbackParticleProviders(holder, reg, reset, true, preCount, snap.intrusive(),
                preLifecycle, preFrozenTags, tagsToRestore, spriteSets, preSpriteKeys, addedLookups);
            rethrowSuppressed(holder);
        };
    }

    private static void rollbackParticleProviders(
        Throwable primary,
        Registry<?> reg,
        MarrowRegistryReset reset,
        boolean unfroze,
        int preCount,
        boolean intrusive,
        Object preLifecycle,
        Set<?> preFrozenTags,
        Object savedTags,
        Map<?, ?> spriteSets,
        Set<?> preSpriteKeys,
        List<Map.Entry<ParticleType<?>, ParticleProvider<?>>> addedLookups
    ) {
        if (!addedLookups.isEmpty()) {
            Mc264RegistrySwap.runRollbackStep(primary, () -> {
                for (WeakReference<Map<ParticleType<?>, ParticleProvider<?>>> ref : PARTICLE_PROVIDER_LOOKUPS) {
                    Map<ParticleType<?>, ParticleProvider<?>> map = ref.get();
                    if (map == null) {
                        continue;
                    }
                    for (Map.Entry<ParticleType<?>, ParticleProvider<?>> e : addedLookups) {
                        map.remove(e.getKey(), e.getValue());
                    }
                }
            });
        }
        if (spriteSets != null && preSpriteKeys != null) {
            Mc264RegistrySwap.runRollbackStep(primary, () -> spriteSets.keySet().retainAll(preSpriteKeys));
        }
        if (unfroze) {
            rollbackClientRegistry(primary, reg, reset, preCount, intrusive, preLifecycle, preFrozenTags, savedTags);
        }
    }

    private static void rollbackClientRegistry(
        Throwable primary,
        Registry<?> reg,
        MarrowRegistryReset reset,
        int preCount,
        boolean intrusive,
        Object preLifecycle,
        Set<?> preFrozenTags,
        Object savedTags
    ) {
        Mc264RegistrySwap.runRollbackStep(primary, () -> {
            reset.marrow$revertAndUnfreeze(preCount, intrusive, preLifecycle, preFrozenTags);
            Mc264RegistrySwap.freezeAfterAppend(reg, savedTags);
        });
        Mc264RegistrySwap.runRollbackStep(primary, () -> {
            if (!reset.marrow$isFrozen()) {
                Mc264RegistrySwap.freezeAfterAppend(reg, savedTags);
            }
        });
    }

    private static void rethrowSuppressed(RuntimeException holder) {
        Throwable[] sup = holder.getSuppressed();
        if (sup.length == 0) {
            return;
        }
        Throwable first = sup[0];
        for (int i = 1; i < sup.length; i++) {
            first.addSuppressed(sup[i]);
        }
        if (first instanceof RuntimeException re) {
            throw re;
        }
        if (first instanceof Error err) {
            throw err;
        }
        throw holder;
    }
}
