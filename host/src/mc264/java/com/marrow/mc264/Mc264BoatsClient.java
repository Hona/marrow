package com.marrow.mc264;

import com.marrow.hostcore.VirtualPackV2;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.monster.zombie.ZombieModel;
import net.minecraft.client.model.object.boat.BoatModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.AbstractBoatRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.ZombieRenderer;
import net.minecraft.client.renderer.entity.layers.EyesLayer;
import net.minecraft.client.renderer.entity.state.BoatRenderState;
import net.minecraft.client.renderer.entity.state.ZombieRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Unit;

/**
 * Client-only entity renderers for {@code ENT_BASE_BOAT}, {@code ENT_BASE_CHEST_BOAT}, and
 * {@code ENT_BASE_ZOMBIE} (with optional emissive {@link EyesLayer}).
 *
 * <p>Allocates a distinct {@link EntityRendererProvider} instance per entity type so
 * {@code MappedRegistry.register} never rejects duplicate provider identity.
 * Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264BoatsClient {
    private Mc264BoatsClient() {}

    /** Registers renderers for all currently registered Marrow boats, chest boats, and zombies. */
    public static void registerAll(WritableRegistry<EntityRendererProvider<?>> registry) {
        if (registry == null) return;
        for (Mc264Boats.RegisteredBoat rb : Mc264Boats.registeredBoats()) {
            if (registry.containsKey(rb.id())) continue;
            final Identifier tex = Mc264Boats.boatTextureFor(rb.id(), rb.chest());
            final boolean chest = rb.chest();
            EntityRendererProvider<net.minecraft.world.entity.vehicle.boat.AbstractBoat> provider =
                ctx -> new MarrowBoatRenderer(ctx, tex, chest);
            Registry.register(registry, rb.id(), provider);
        }
        VirtualPackV2 vpack = Mc264Adapter.activeVirtualPack();
        for (Mc264Boats.RegisteredZombie rz : Mc264Boats.registeredZombies()) {
            if (registry.containsKey(rz.id())) continue;
            final Identifier tex = resolveZombieTexture(rz.id(), rz.texture());
            final Identifier eyes = resolveZombieEyesTexture(rz.id(), rz.eyesTexture(), vpack);
            final float scale = rz.renderScale();
            EntityRendererProvider<net.minecraft.world.entity.monster.zombie.Zombie> provider =
                ctx -> new MarrowZombieRenderer(ctx, tex, eyes, scale);
            Registry.register(registry, rz.id(), provider);
        }
    }

    static Identifier resolveZombieTexture(Identifier entityId, String explicit) {
        if (explicit != null && !explicit.isEmpty()) {
            Identifier parsed = Identifier.tryParse(explicit);
            if (parsed != null) return parsed;
        }
        String p = entityId.getPath();
        return Identifier.fromNamespaceAndPath(entityId.getNamespace(), "textures/entity/" + p + "/" + p + ".png");
    }

    static Identifier resolveZombieEyesTexture(Identifier entityId, String explicit, VirtualPackV2 vpack) {
        if (explicit != null && !explicit.isEmpty()) {
            return Identifier.tryParse(explicit);
        }
        if (vpack != null) {
            String p = entityId.getPath();
            String rel = "textures/entity/" + p + "/" + p + "_eyes.png";
            if (vpack.resourceExists(false, entityId.getNamespace(), rel)) {
                return Identifier.fromNamespaceAndPath(entityId.getNamespace(), rel);
            }
        }
        return null;
    }

    /** {@link AbstractBoatRenderer} backed by {@link BoatModel#createBoatModel()} / {@link BoatModel#createChestBoatModel()}. */
    static final class MarrowBoatRenderer extends AbstractBoatRenderer {
        private final Model.Simple waterPatchModel;
        private final EntityModel<BoatRenderState> model;

        MarrowBoatRenderer(EntityRendererProvider.Context ctx, Identifier texture, boolean chest) {
            super(ctx, texture);
            this.waterPatchModel = new Model.Simple(
                ctx.bakeLayer(ModelLayers.BOAT_WATER_PATCH),
                _ -> RenderTypes.waterMask());
            this.model = new BoatModel(
                (chest ? BoatModel.createChestBoatModel() : BoatModel.createBoatModel()).bakeRoot());
        }

        @Override
        protected EntityModel<BoatRenderState> model() {
            return this.model;
        }

        @Override
        protected void submitTypeAdditions(
            BoatRenderState state,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int lightCoords
        ) {
            if (!state.isUnderWater) {
                collector.submitModel(
                    this.waterPatchModel,
                    Unit.INSTANCE,
                    poseStack,
                    this.texture,
                    lightCoords,
                    OverlayTexture.NO_OVERLAY,
                    state.outlineColor);
            }
        }
    }

    /** {@link ZombieRenderer} with custom body texture, optional emissive {@link EyesLayer}, and render scale. */
    static final class MarrowZombieRenderer extends ZombieRenderer {
        private final Identifier texture;
        private final float renderScale;

        MarrowZombieRenderer(
            EntityRendererProvider.Context ctx,
            Identifier texture,
            Identifier eyesTexture,
            float renderScale
        ) {
            super(ctx);
            this.texture = texture;
            this.renderScale = renderScale > 0.0f ? renderScale : 1.0f;
            if (eyesTexture != null) {
                final RenderType eyeType = RenderTypes.eyes(eyesTexture);
                this.addLayer(new EyesLayer<ZombieRenderState, ZombieModel<ZombieRenderState>>(this) {
                    @Override
                    public RenderType renderType() {
                        return eyeType;
                    }
                });
            }
        }

        @Override
        public Identifier getTextureLocation(ZombieRenderState state) {
            return this.texture;
        }

        @Override
        protected void scale(ZombieRenderState state, PoseStack poseStack) {
            if (this.renderScale != 1.0f) {
                poseStack.scale(this.renderScale, this.renderScale, this.renderScale);
            }
            super.scale(state, poseStack);
        }
    }
}