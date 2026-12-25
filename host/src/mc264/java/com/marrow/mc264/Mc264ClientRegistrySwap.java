package com.marrow.mc264;

import com.marrow.bridge.MarrowCreativeReset;
import com.marrow.bridge.MarrowRegistryReset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntityType;

/**
 * Client-only companion to {@link Mc264RegistrySwap} owning
 * {@link BuiltInClientRegistries#ENTITY_RENDERER}, {@code CreativeModeInventoryScreen} static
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
            } catch (RuntimeException | Error failure) {
                Mc264RegistrySwap.runRollbackStep(failure, Mc264ClientRegistrySwap::resetClientToVanilla);
                throw failure;
            }
        }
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
     * newly added entities, and resetting {@link CreativeTabPages} when items or tabs were added.
     * Callers with an attached client must invoke this method from the render thread.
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
        Mc264RegistrySwap.AppendResult result = Mc264RegistrySwap.appendContent(
            adapter, slot, previousSlotIds, server, componentLookupProvider,
            newEntities -> appendEntityRenderers(adapter, newEntities)
        );
        if (result.ok() && (result.addedItems() > 0 || result.addedTabs() > 0)) {
            CreativeTabPages.reset();
        }
        return result;
    }

    /**
     * Registers placeholder {@link EntityRendererProvider} instances for {@code newEntities}
     * without truncating existing {@link BuiltInClientRegistries#ENTITY_RENDERER} entries.
     */
    @SuppressWarnings("unchecked")
    public static void appendEntityRenderers(Mc264Adapter adapter, List<EntityType<MarrowEntity>> newEntities) {
        Objects.requireNonNull(adapter, "adapter");
        Mc264RegistrySwap.RegistrySnapshot snap = vanillaEntityRendererSnapshot;
        if (snap == null || newEntities == null || newEntities.isEmpty()) {
            return;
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
                Object tagsToRestore = savedTags;
                Mc264RegistrySwap.runRollbackStep(failure, () -> {
                    reset.marrow$revertAndUnfreeze(preCount, snap.intrusive(), preLifecycle, preFrozenTags);
                    Mc264RegistrySwap.freezeAfterAppend(reg, tagsToRestore);
                });
                Mc264RegistrySwap.runRollbackStep(failure, () -> {
                    if (!reset.marrow$isFrozen()) {
                        Mc264RegistrySwap.freezeAfterAppend(reg, tagsToRestore);
                    }
                });
            }
            throw failure;
        }
    }
}
