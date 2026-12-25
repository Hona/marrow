package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.VirtualPackV2;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleResources;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Client-only {@link ParticleProvider} registration and sprite-backed particle implementation for
 * declarative {@code MCNT} {@code TBL_PARTICLE} entries.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES} so dedicated servers never
 * load {@code net.minecraft.client.particle.*} classes.
 */
public final class Mc264Particles {
    private static final int FULL_BRIGHT_LIGHT = 0x00F0_00F0;
    private static final float DEFAULT_QUAD_SIZE = 0.1f;
    private static final int DEFAULT_LIFETIME_TICKS = 20;
    private static final SingleQuadParticle.FacingCameraMode FLAT_HORIZONTAL_MODE =
        (quat, camera, partialTick) -> quat.rotationX((float) (-Math.PI * 0.5));

    private static final VarHandle VH_SPRITE_SETS;
    private static final MethodHandle MH_NEW_MUTABLE_SPRITE_SET;
    private static final MethodHandle MH_REBIND_SPRITE_SET;
    private static final Throwable HANDLE_INIT_ERROR;

    static {
        VarHandle spriteSets = null;
        MethodHandle newSpriteSet = null;
        MethodHandle rebindSpriteSet = null;
        Throwable err = null;
        try {
            MethodHandles.Lookup self = MethodHandles.lookup();
            MethodHandles.Lookup prLookup = MethodHandles.privateLookupIn(ParticleResources.class, self);
            spriteSets = prLookup.findStaticVarHandle(ParticleResources.class, "SPRITE_SETS", Map.class);
            Class<?> mutableCls = Class.forName(
                "net.minecraft.client.particle.ParticleResources$MutableSpriteSet",
                false,
                ParticleResources.class.getClassLoader());
            MethodHandles.Lookup msLookup = MethodHandles.privateLookupIn(mutableCls, self);
            newSpriteSet = msLookup.findConstructor(mutableCls, MethodType.methodType(void.class));
            rebindSpriteSet = msLookup.findVirtual(mutableCls, "rebind", MethodType.methodType(void.class, List.class));
        } catch (ReflectiveOperationException | RuntimeException e) {
            err = e;
        }
        VH_SPRITE_SETS = spriteSets;
        MH_NEW_MUTABLE_SPRITE_SET = newSpriteSet;
        MH_REBIND_SPRITE_SET = rebindSpriteSet;
        HANDLE_INIT_ERROR = err;
    }

    private Mc264Particles() {}

    /**
     * Tail hook for {@link ParticleResources#bootstrap(WritableRegistry)}. Registers a distinct
     * {@link ParticleProvider} (and {@code SPRITE_SETS} slot when {@code assets/<ns>/particles/<path>.json}
     * exists) for every {@code TBL_PARTICLE} registered by {@link Mc264Adapter}.
     */
    public static void onRegisterParticleProviders(WritableRegistry<ParticleProvider<?>> registry) {
        registerParticleProvidersFor(
            registry,
            Mc264Adapter.registeredParticleEntries(),
            Mc264Adapter.activeDiagnostics(),
            Mc264Adapter.activeVirtualPack(),
            false
        );
    }

    /**
     * Registers a distinct {@link ParticleProvider} for each entry in {@code entries} not already
     * present in {@code registry}. Every allocated {@code MutableSpriteSet} is pre-bound to an
     * empty list so spawning before {@code ParticleResources.reload} completes returns {@code null}
     * instead of throwing {@link NullPointerException}.
     *
     * <p>When {@code alwaysAllocateSpriteSet} is {@code true} (mid-world {@code APPEND_ONLY} loads,
     * where {@code VirtualPackV2} mounts the staged {@code .clot} after registry append), a
     * {@code SPRITE_SETS} slot is always allocated so the subsequent
     * {@code Minecraft.reloadResourcePacks()} binds {@code assets/<ns>/particles/<path>.json}.
     */
    @SuppressWarnings("unchecked")
    static void registerParticleProvidersFor(
        WritableRegistry<ParticleProvider<?>> registry,
        Map<ParticleType<?>, McntDefs.ParticleDef> entries,
        HostDiagRing diag,
        VirtualPackV2 vpack,
        boolean alwaysAllocateSpriteSet
    ) {
        if (registry == null || entries == null || entries.isEmpty()) {
            return;
        }
        Map<Object, Object> spriteSets = null;
        if (handlesReady()) {
            spriteSets = (Map<Object, Object>) VH_SPRITE_SETS.get();
        } else if (diag != null) {
            diag.warn("MCNT_PARTICLE_HANDLE_FAIL",
                "ParticleResources sprite-set handles unavailable: " + HANDLE_INIT_ERROR);
        }

        for (Map.Entry<ParticleType<?>, McntDefs.ParticleDef> e : entries.entrySet()) {
            ParticleType<?> type = e.getKey();
            McntDefs.ParticleDef def = e.getValue();
            if (type == null || def == null) {
                continue;
            }
            Identifier id = BuiltInRegistries.PARTICLE_TYPE.getKey(type);
            if (id == null) {
                continue;
            }
            ResourceKey<ParticleProvider<?>> key = ResourceKey.create(ClientRegistries.PARTICLE_PROVIDER, id);
            if (registry.containsKey(key)) {
                continue;
            }
            boolean hasDesc = alwaysAllocateSpriteSet || (vpack != null
                && vpack.resourceExists(false, id.getNamespace(), "particles/" + id.getPath() + ".json"));
            SpriteSet spriteSet = null;
            if (hasDesc && spriteSets != null) {
                try {
                    Object created = MH_NEW_MUTABLE_SPRITE_SET.invoke();
                    MH_REBIND_SPRITE_SET.invoke(created, List.of());
                    spriteSets.put(key, created);
                    spriteSet = (SpriteSet) created;
                } catch (Throwable t) {
                    if (diag != null) {
                        diag.warn("MCNT_PARTICLE_SPRITE_FAIL",
                            "Failed allocating MutableSpriteSet for " + id + ": " + t);
                    }
                }
            } else if (!hasDesc && diag != null) {
                diag.warn("MCNT_PARTICLE_NO_SPRITES",
                    "Missing assets/" + id.getNamespace() + "/particles/" + id.getPath()
                        + ".json for TBL_PARTICLE " + id + "; registering empty provider");
            }
            // MappedRegistry rejects duplicate value references, so allocate one provider per type.
            Registry.register(registry, key, new MarrowSpriteParticleProvider<>(def, spriteSet));
        }
    }

    /**
     * Emits {@code MCNT_PARTICLE_NO_SPRITES} warnings for newly appended particles whose mounted
     * {@link VirtualPackV2} still lacks {@code assets/<ns>/particles/<path>.json}.
     */
    static void warnMissingParticleDescriptions(HostCoreRuntime runtime, List<ParticleType<?>> types) {
        if (runtime == null || types == null || types.isEmpty()) {
            return;
        }
        HostDiagRing diag = runtime.diagnostics();
        VirtualPackV2 vpack = runtime.getVirtualPack();
        if (diag == null || vpack == null) {
            return;
        }
        for (ParticleType<?> type : types) {
            Identifier id = type != null ? BuiltInRegistries.PARTICLE_TYPE.getKey(type) : null;
            if (id != null && !vpack.resourceExists(false, id.getNamespace(), "particles/" + id.getPath() + ".json")) {
                diag.warn("MCNT_PARTICLE_NO_SPRITES",
                    "Missing assets/" + id.getNamespace() + "/particles/" + id.getPath()
                        + ".json for TBL_PARTICLE " + id + "; provider stays empty until supplied");
            }
        }
    }

    /** Returns {@code true} when {@code ParticleResources} private handles resolved cleanly. */
    static boolean handlesReady() {
        return VH_SPRITE_SETS != null && MH_NEW_MUTABLE_SPRITE_SET != null && MH_REBIND_SPRITE_SET != null;
    }

    private static final class MarrowSpriteParticleProvider<T extends ParticleOptions> implements ParticleProvider<T> {
        private final McntDefs.ParticleDef def;
        private final SpriteSet sprites;

        MarrowSpriteParticleProvider(McntDefs.ParticleDef def, SpriteSet sprites) {
            this.def = def;
            this.sprites = sprites;
        }

        @Override
        public Particle createParticle(
            T opts,
            ClientLevel level,
            double x,
            double y,
            double z,
            double xd,
            double yd,
            double zd,
            RandomSource random
        ) {
            if (sprites == null || sprites.size() <= 0) {
                return null;
            }
            boolean randomSprite = (def.flags() & McntDefs.PART_FLAG_RANDOM_SPRITE) != 0;
            TextureAtlasSprite initial = (randomSprite && random != null) ? sprites.get(random) : sprites.first();
            if (initial == null) {
                return null;
            }
            BlockState blockState = opts instanceof BlockParticleOption bpo ? bpo.getState() : null;
            net.minecraft.core.particles.ColorParticleOption colorOpt =
                opts instanceof net.minecraft.core.particles.ColorParticleOption cpo ? cpo : null;
            return new MarrowSpriteParticle(level, x, y, z, xd, yd, zd, initial, sprites, def, blockState, colorOpt);
        }
    }

    private static final class MarrowSpriteParticle extends SingleQuadParticle {
        private final SpriteSet sprites;
        private final boolean fullbright;
        private final boolean flatHorizontal;
        private final boolean randomSprite;
        private final boolean fadeHalf;
        private final boolean forceTranslucent;
        private final float baseAlpha;

        MarrowSpriteParticle(
            ClientLevel level,
            double x,
            double y,
            double z,
            double xd,
            double yd,
            double zd,
            TextureAtlasSprite initialSprite,
            SpriteSet sprites,
            McntDefs.ParticleDef def,
            BlockState blockState,
            net.minecraft.core.particles.ColorParticleOption colorOpt
        ) {
            super(level, x, y, z, xd, yd, zd, initialSprite);
            int flags = def.flags();
            this.sprites = sprites;
            this.fullbright = (flags & McntDefs.PART_FLAG_FULLBRIGHT) != 0;
            this.flatHorizontal = (flags & McntDefs.PART_FLAG_FLAT_HORIZONTAL) != 0;
            this.randomSprite = (flags & McntDefs.PART_FLAG_RANDOM_SPRITE) != 0;
            this.fadeHalf = (flags & McntDefs.PART_FLAG_FADE_HALF) != 0;
            this.forceTranslucent = (flags & McntDefs.PART_FLAG_TRANSLUCENT) != 0;
            this.hasPhysics = (flags & McntDefs.PART_FLAG_PHYSICS) != 0;
            this.quadSize = Float.isFinite(def.size()) && def.size() > 0.0f ? def.size() : DEFAULT_QUAD_SIZE;
            this.gravity = Float.isFinite(def.gravity()) ? def.gravity() : 0.0f;
            this.lifetime = def.lifetimeTicks() > 0 ? def.lifetimeTicks() : DEFAULT_LIFETIME_TICKS;
            int rgba = def.colorRgba();
            this.rCol = ((rgba >>> 24) & 0xFF) / 255.0f;
            this.gCol = ((rgba >>> 16) & 0xFF) / 255.0f;
            this.bCol = ((rgba >>> 8) & 0xFF) / 255.0f;
            float a0 = (rgba & 0xFF) / 255.0f;
            if (colorOpt != null) {
                this.rCol *= colorOpt.getRed();
                this.gCol *= colorOpt.getGreen();
                this.bCol *= colorOpt.getBlue();
                a0 *= colorOpt.getAlpha();
            }
            this.baseAlpha = a0;
            this.alpha = this.baseAlpha;
            if ((flags & McntDefs.PART_FLAG_BIOME_WATER_TINT) != 0 && level != null) {
                int rgb = BiomeColors.getAverageWaterColor(level, BlockPos.containing(x, y, z));
                multiplyRgb(rgb);
            }
            if ((flags & McntDefs.PART_FLAG_BLOCK_TINT) != 0 && level != null && blockState != null && !blockState.isAir()) {
                Minecraft mc = Minecraft.getInstance();
                BlockColors colors = mc != null ? mc.getBlockColors() : null;
                BlockTintSource src = colors != null ? colors.getTintSource(blockState, 0) : null;
                if (src != null) {
                    multiplyRgb(src.colorInWorld(blockState, level, BlockPos.containing(x, y, z)));
                }
            }
            this.setParticleSpeed(xd, yd, zd);
            if (!this.randomSprite && sprites.size() > 1) {
                this.setSpriteFromAge(sprites);
            }
        }

        private void multiplyRgb(int rgb) {
            this.rCol *= ((rgb >>> 16) & 0xFF) / 255.0f;
            this.gCol *= ((rgb >>> 8) & 0xFF) / 255.0f;
            this.bCol *= (rgb & 0xFF) / 255.0f;
        }

        @Override
        public FacingCameraMode getFacingCameraMode() {
            return this.flatHorizontal ? FLAT_HORIZONTAL_MODE : super.getFacingCameraMode();
        }

        @Override
        public void tick() {
            super.tick();
            if (!this.removed) {
                if (!this.randomSprite && this.sprites.size() > 1) {
                    this.setSpriteFromAge(this.sprites);
                }
                if (this.fadeHalf && this.lifetime > 0 && this.age > this.lifetime / 2) {
                    float rem = 1.0f - (float) (this.age - this.lifetime / 2) / (float) this.lifetime;
                    this.alpha = Math.max(0.0f, this.baseAlpha * rem);
                }
            }
        }

        @Override
        protected Layer getLayer() {
            return (this.forceTranslucent || this.fadeHalf || this.alpha < 1.0f)
                ? Layer.TRANSLUCENT
                : Layer.bySprite(this.sprite);
        }

        @Override
        protected int getLightCoords(float partialTick) {
            return this.fullbright ? FULL_BRIGHT_LIGHT : super.getLightCoords(partialTick);
        }
    }
}
