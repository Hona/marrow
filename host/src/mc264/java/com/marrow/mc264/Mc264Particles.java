package com.marrow.mc264;

import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.VirtualPackV2;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.Map;
import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleProvider;
import net.minecraft.client.particle.ParticleResources;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SpriteSet;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;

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

    private static final VarHandle VH_SPRITE_SETS;
    private static final MethodHandle MH_NEW_MUTABLE_SPRITE_SET;
    private static final Throwable HANDLE_INIT_ERROR;

    static {
        VarHandle spriteSets = null;
        MethodHandle newSpriteSet = null;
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
        } catch (ReflectiveOperationException | RuntimeException e) {
            err = e;
        }
        VH_SPRITE_SETS = spriteSets;
        MH_NEW_MUTABLE_SPRITE_SET = newSpriteSet;
        HANDLE_INIT_ERROR = err;
    }

    private Mc264Particles() {}

    /**
     * Tail hook for {@link ParticleResources#bootstrap(WritableRegistry)}. Registers a distinct
     * {@link ParticleProvider} (and {@code SPRITE_SETS} slot when {@code assets/<ns>/particles/<path>.json}
     * exists) for every {@code TBL_PARTICLE} registered by {@link Mc264Adapter}.
     */
    @SuppressWarnings("unchecked")
    public static void onRegisterParticleProviders(WritableRegistry<ParticleProvider<?>> registry) {
        if (registry == null) {
            return;
        }
        Map<SimpleParticleType, McntDefs.ParticleDef> entries = Mc264Adapter.registeredParticleEntries();
        if (entries.isEmpty()) {
            return;
        }
        HostDiagRing diag = Mc264Adapter.activeDiagnostics();
        VirtualPackV2 vpack = Mc264Adapter.activeVirtualPack();
        Map<Object, Object> spriteSets = null;
        if (VH_SPRITE_SETS != null && MH_NEW_MUTABLE_SPRITE_SET != null) {
            spriteSets = (Map<Object, Object>) VH_SPRITE_SETS.get();
        } else if (diag != null) {
            diag.warn("MCNT_PARTICLE_HANDLE_FAIL",
                "ParticleResources sprite-set handles unavailable: " + HANDLE_INIT_ERROR);
        }

        for (Map.Entry<SimpleParticleType, McntDefs.ParticleDef> e : entries.entrySet()) {
            SimpleParticleType type = e.getKey();
            McntDefs.ParticleDef def = e.getValue();
            Identifier id = BuiltInRegistries.PARTICLE_TYPE.getKey(type);
            if (id == null) {
                continue;
            }
            ResourceKey<ParticleProvider<?>> key = ResourceKey.create(ClientRegistries.PARTICLE_PROVIDER, id);
            if (registry.containsKey(key)) {
                continue;
            }
            boolean hasDesc = vpack != null
                && vpack.resourceExists(false, id.getNamespace(), "particles/" + id.getPath() + ".json");
            SpriteSet spriteSet = null;
            if (hasDesc && spriteSets != null) {
                try {
                    Object created = MH_NEW_MUTABLE_SPRITE_SET.invoke();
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
            Registry.register(registry, key, new MarrowSpriteParticleProvider(def, spriteSet));
        }
    }

    /** Returns {@code true} when {@code ParticleResources} private handles resolved cleanly. */
    static boolean handlesReady() {
        return VH_SPRITE_SETS != null && MH_NEW_MUTABLE_SPRITE_SET != null;
    }

    private static final class MarrowSpriteParticleProvider implements ParticleProvider<SimpleParticleType> {
        private final McntDefs.ParticleDef def;
        private final SpriteSet sprites;

        MarrowSpriteParticleProvider(McntDefs.ParticleDef def, SpriteSet sprites) {
            this.def = def;
            this.sprites = sprites;
        }

        @Override
        public Particle createParticle(
            SimpleParticleType type,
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
            TextureAtlasSprite first = sprites.first();
            if (first == null) {
                return null;
            }
            return new MarrowSpriteParticle(level, x, y, z, xd, yd, zd, first, sprites, def);
        }
    }

    private static final class MarrowSpriteParticle extends SingleQuadParticle {
        private final SpriteSet sprites;
        private final boolean fullbright;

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
            McntDefs.ParticleDef def
        ) {
            super(level, x, y, z, xd, yd, zd, initialSprite);
            this.sprites = sprites;
            this.fullbright = (def.flags() & McntDefs.PART_FLAG_FULLBRIGHT) != 0;
            this.hasPhysics = (def.flags() & McntDefs.PART_FLAG_PHYSICS) != 0;
            this.quadSize = Float.isFinite(def.size()) && def.size() > 0.0f ? def.size() : DEFAULT_QUAD_SIZE;
            this.gravity = Float.isFinite(def.gravity()) ? def.gravity() : 0.0f;
            this.lifetime = def.lifetimeTicks() > 0 ? def.lifetimeTicks() : DEFAULT_LIFETIME_TICKS;
            int rgba = def.colorRgba();
            this.rCol = ((rgba >>> 24) & 0xFF) / 255.0f;
            this.gCol = ((rgba >>> 16) & 0xFF) / 255.0f;
            this.bCol = ((rgba >>> 8) & 0xFF) / 255.0f;
            this.alpha = (rgba & 0xFF) / 255.0f;
            this.setParticleSpeed(xd, yd, zd);
            if (sprites.size() > 1) {
                this.setSpriteFromAge(sprites);
            }
        }

        @Override
        public void tick() {
            super.tick();
            if (!this.removed && this.sprites.size() > 1) {
                this.setSpriteFromAge(this.sprites);
            }
        }

        @Override
        protected Layer getLayer() {
            return this.alpha < 1.0f ? Layer.TRANSLUCENT : Layer.bySprite(this.sprite);
        }

        @Override
        protected int getLightCoords(float partialTick) {
            return this.fullbright ? FULL_BRIGHT_LIGHT : super.getLightCoords(partialTick);
        }
    }
}