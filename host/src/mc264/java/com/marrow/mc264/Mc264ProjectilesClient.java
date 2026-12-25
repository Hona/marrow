package com.marrow.mc264;

import com.marrow.hostcore.McntExtDir;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.ArrowRenderer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.ThrownItemRenderer;
import net.minecraft.client.renderer.entity.state.ArrowRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Quaternionf;

/**
 * Client-only renderers for {@link MarrowArrowEntity} ({@code ENT_BASE_ARROW} and
 * {@code ENT_BASE_THROWN_WEAPON}) and {@link MarrowFusedThrownEntity} ({@code ENT_BASE_FUSED_THROWN}).
 *
 * <p>Allocates a distinct {@link EntityRendererProvider} instance per entity type so
 * {@code MappedRegistry.register} never rejects duplicate provider identity.
 * Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264ProjectilesClient {
    private static final Identifier DEFAULT_ARROW_TEX =
        Identifier.withDefaultNamespace("textures/entity/projectiles/arrow.png");
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);

    private Mc264ProjectilesClient() {}

    static final class MarrowArrowState extends ArrowRenderState {
        Identifier texture = DEFAULT_ARROW_TEX;
    }

    static final class MarrowArrowRenderer extends ArrowRenderer<MarrowArrowEntity, MarrowArrowState> {
        private final Identifier defaultTex;

        MarrowArrowRenderer(EntityRendererProvider.Context ctx, Identifier defaultTex) {
            super(ctx);
            this.defaultTex = defaultTex != null ? defaultTex : DEFAULT_ARROW_TEX;
        }

        @Override
        public MarrowArrowState createRenderState() {
            MarrowArrowState s = new MarrowArrowState();
            s.texture = defaultTex;
            return s;
        }

        @Override
        public void extractRenderState(MarrowArrowEntity entity, MarrowArrowState state, float partialTick) {
            super.extractRenderState(entity, state, partialTick);
            String synced = entity.syncedTexture();
            Identifier parsed = (synced != null && !synced.isEmpty()) ? Identifier.tryParse(synced) : null;
            state.texture = parsed != null ? parsed : defaultTex;
        }

        @Override
        protected Identifier getTextureLocation(MarrowArrowState state) {
            return state.texture != null ? state.texture : defaultTex;
        }
    }

    static final class ThrownWeaponState extends EntityRenderState {
        final ItemStackRenderState item = new ItemStackRenderState();
        float yRot;
        float xRot;
        float spinDeg;
        boolean inGround;
    }

    static final class MarrowThrownWeaponRenderer extends EntityRenderer<MarrowArrowEntity, ThrownWeaponState> {
        private final ItemModelResolver itemModelResolver;
        private final int renderMode;
        private final float scale;
        private final float spinRate;

        MarrowThrownWeaponRenderer(EntityRendererProvider.Context ctx, int renderMode, float scale, float spinRate) {
            super(ctx);
            this.itemModelResolver = ctx.getItemModelResolver();
            this.renderMode = renderMode;
            this.scale = scale > 0.0f ? scale : 1.0f;
            this.spinRate = spinRate > 0.0f ? spinRate : 30.0f;
        }

        @Override
        public ThrownWeaponState createRenderState() {
            return new ThrownWeaponState();
        }

        @Override
        public void extractRenderState(MarrowArrowEntity entity, ThrownWeaponState state, float partialTick) {
            super.extractRenderState(entity, state, partialTick);
            state.yRot = entity.getYRot(partialTick);
            state.xRot = entity.getXRot(partialTick);
            state.inGround = entity.isInGroundPublic();
            state.spinDeg = state.inGround ? 0.0f : (entity.tickCount + partialTick) * spinRate;
            itemModelResolver.updateForNonLiving(state.item, entity.getItem(), ItemDisplayContext.FIXED, entity);
        }

        @Override
        public void submit(
            ThrownWeaponState state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera
        ) {
            pose.pushPose();
            pose.scale(scale, scale, scale);
            Quaternionf q = new Quaternionf();
            if (renderMode == McntExtDir.PROJ_RENDER_SPIN_YAW_FLAT) {
                q.rotateY((state.yRot + state.spinDeg) * DEG_TO_RAD);
                q.rotateX(90.0f * DEG_TO_RAD);
            } else if (renderMode == McntExtDir.PROJ_RENDER_SPIN_PITCH) {
                q.rotateY((state.yRot - 90.0f) * DEG_TO_RAD);
                q.rotateZ((state.xRot - 45.0f - state.spinDeg) * DEG_TO_RAD);
            } else {
                // ORIENTED: align diagonal 2D/3D item sprite tip along flight vector.
                q.rotateY((state.yRot - 90.0f) * DEG_TO_RAD);
                q.rotateZ((state.xRot - 45.0f) * DEG_TO_RAD);
            }
            pose.rotate(q);
            state.item.submit(pose, collector, state.lightCoords, OverlayTexture.NO_OVERLAY, state.outlineColor);
            pose.popPose();
            super.submit(state, pose, collector, camera);
        }
    }

    private static final class ArrowProvider implements EntityRendererProvider<MarrowArrowEntity> {
        private final Identifier tex;
        ArrowProvider(Identifier tex) { this.tex = tex; }
        @Override public EntityRenderer<MarrowArrowEntity, ?> create(Context ctx) {
            return new MarrowArrowRenderer(ctx, tex);
        }
    }

    private static final class ThrownWeaponProvider implements EntityRendererProvider<MarrowArrowEntity> {
        private final int mode;
        private final float scale;
        private final float spin;
        ThrownWeaponProvider(int mode, float scale, float spin) {
            this.mode = mode; this.scale = scale; this.spin = spin;
        }
        @Override public EntityRenderer<MarrowArrowEntity, ?> create(Context ctx) {
            return new MarrowThrownWeaponRenderer(ctx, mode, scale, spin);
        }
    }

    private static final class FusedProvider implements EntityRendererProvider<MarrowFusedThrownEntity> {
        private final float scale;
        private final boolean fullBright;
        FusedProvider(float scale, boolean fullBright) { this.scale = scale; this.fullBright = fullBright; }
        @Override public EntityRenderer<MarrowFusedThrownEntity, ?> create(Context ctx) {
            return new ThrownItemRenderer<>(ctx, scale, fullBright);
        }
    }

    static void registerAll(WritableRegistry<EntityRendererProvider<?>> registry) {
        if (registry == null) return;
        for (Mc264Projectiles.ArrowEntry e : Mc264Projectiles.sortedArrowEntries()) {
            Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(e.type());
            if (key == null || registry.containsKey(key)) continue;
            if (e.base().isThrownWeapon()) {
                Registry.register(registry, key, new ThrownWeaponProvider(
                    e.extra().renderMode(), e.base().effectiveRenderScale(), e.extra().spinDegPerTick()));
            } else {
                Identifier tex = e.extra().texture().isEmpty() ? null : Identifier.tryParse(e.extra().texture());
                if (tex == null) tex = DEFAULT_ARROW_TEX;
                Registry.register(registry, key, new ArrowProvider(tex));
            }
        }
        for (Mc264Projectiles.FusedEntry e : Mc264Projectiles.sortedFusedEntries()) {
            Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(e.type());
            if (key == null || registry.containsKey(key)) continue;
            Registry.register(registry, key, new FusedProvider(e.base().effectiveRenderScale(), e.base().fullBright()));
        }
    }
}
