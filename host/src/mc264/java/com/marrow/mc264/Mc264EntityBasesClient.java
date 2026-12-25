package com.marrow.mc264;

import com.marrow.hostcore.McntExtDir;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.monster.slime.SlimeModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.AbstractCubeMobRenderer;
import net.minecraft.client.renderer.entity.ArmorStandRenderer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.ItemFrameRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.state.ArmorStandRenderState;
import net.minecraft.client.renderer.entity.state.ItemFrameRenderState;
import net.minecraft.client.renderer.entity.state.SlimeRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;

/**
 * Client-only renderers for {@link Mc264EntityBases} ({@code ENT_BASE_SLIME},
 * {@code ENT_BASE_ARMOR_STAND}, and {@code ENT_BASE_ITEM_FRAME}).
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264EntityBasesClient {
    private Mc264EntityBasesClient() {}

    private static Identifier resolveEntityTex(Identifier entityId, McntExtDir.EntityExtDef ex, Identifier fallback) {
        if (ex != null && !ex.texture().isEmpty()) {
            Identifier id = Identifier.tryParse(ex.texture());
            if (id != null) {
                String p = id.getPath();
                if (!p.endsWith(".png")) p = p + ".png";
                if (!p.startsWith("textures/")) p = "textures/" + p;
                return Identifier.fromNamespaceAndPath(id.getNamespace(), p);
            }
        }
        if (fallback != null) return fallback;
        return Identifier.fromNamespaceAndPath(
            entityId.getNamespace(), "textures/entity/" + entityId.getPath() + ".png");
    }

    /** Registers distinct {@link EntityRendererProvider} instances for all custom entity bases. */
    public static void registerAll(WritableRegistry<EntityRendererProvider<?>> registry) {
        if (registry == null || !Mc264EntityBases.hasAny()) return;
        for (Mc264EntityBases.SlimeEntry e : Mc264EntityBases.slimes()) {
            if (!registry.containsKey(e.id())) {
                Identifier tex = resolveEntityTex(e.id(), e.extra(), null);
                boolean outer = e.extra() == null || !e.extra().noOuterLayer();
                boolean fullBright = e.base().fullBright() || (e.extra() != null && e.extra().fullBright());
                int tint = (e.extra() != null && e.extra().tintArgb() != 0) ? e.extra().tintArgb() : -1;
                float scale = (e.extra() != null && e.extra().modelScale() > 0.0f) ? e.extra().modelScale() : e.base().effectiveRenderScale();
                Registry.register(registry, e.id(), new SlimeProvider(tex, outer, fullBright, tint, scale));
            }
        }
        for (Mc264EntityBases.StandEntry e : Mc264EntityBases.stands()) {
            if (!registry.containsKey(e.id())) {
                Identifier tex = resolveEntityTex(e.id(), e.extra(), ArmorStandRenderer.DEFAULT_SKIN_LOCATION);
                boolean fullBright = e.base().fullBright() || (e.extra() != null && e.extra().fullBright());
                boolean hideDressed = e.extra() != null && e.extra().hideWhenOccupied();
                float scale = (e.extra() != null && e.extra().modelScale() > 0.0f) ? e.extra().modelScale() : e.base().effectiveRenderScale();
                Registry.register(registry, e.id(), new StandProvider(tex, fullBright, hideDressed, scale));
            }
        }
        for (Mc264EntityBases.FrameEntry e : Mc264EntityBases.frames()) {
            if (!registry.containsKey(e.id())) {
                boolean fullBright = e.base().fullBright() || (e.extra() != null && e.extra().fullBright());
                boolean hideFilled = e.extra() != null && e.extra().hideWhenOccupied();
                boolean rot16 = e.extra() != null && e.extra().rotations16();
                boolean showName = e.extra() != null && e.extra().showNameAlways();
                Identifier frameBlockId = (e.extra() != null && !e.extra().texture().isEmpty()) ? Identifier.tryParse(e.extra().texture()) : null;
                Registry.register(registry, e.id(), new FrameProvider(fullBright, hideFilled, rot16, showName, frameBlockId));
            }
        }
    }

    private static final class SlimeProvider implements EntityRendererProvider<Mc264EntityBases.MarrowSlimeEntity> {
        private final Identifier tex;
        private final boolean outer;
        private final boolean fullBright;
        private final int tint;
        private final float scale;

        SlimeProvider(Identifier tex, boolean outer, boolean fullBright, int tint, float scale) {
            this.tex = tex; this.outer = outer; this.fullBright = fullBright; this.tint = tint; this.scale = scale;
        }

        @Override
        public EntityRenderer<Mc264EntityBases.MarrowSlimeEntity, ?> create(Context ctx) {
            return new MarrowSlimeRenderer(ctx, tex, outer, fullBright, tint, scale);
        }
    }

    private static final class StandProvider implements EntityRendererProvider<ArmorStand> {
        private final Identifier tex;
        private final boolean fullBright;
        private final boolean hideDressed;
        private final float scale;

        StandProvider(Identifier tex, boolean fullBright, boolean hideDressed, float scale) {
            this.tex = tex; this.fullBright = fullBright; this.hideDressed = hideDressed; this.scale = scale;
        }

        @Override
        public EntityRenderer<ArmorStand, ?> create(Context ctx) {
            return new MarrowArmorStandRenderer(ctx, tex, fullBright, hideDressed, scale);
        }
    }

    private static final class FrameProvider implements EntityRendererProvider<Mc264EntityBases.MarrowItemFrameEntity> {
        private final boolean fullBright;
        private final boolean hideFilled;
        private final boolean rot16;
        private final boolean showName;
        private final Identifier frameBlockId;

        FrameProvider(boolean fullBright, boolean hideFilled, boolean rot16, boolean showName, Identifier frameBlockId) {
            this.fullBright = fullBright; this.hideFilled = hideFilled; this.rot16 = rot16; this.showName = showName;
            this.frameBlockId = frameBlockId;
        }

        @Override
        public EntityRenderer<Mc264EntityBases.MarrowItemFrameEntity, ?> create(Context ctx) {
            return new MarrowItemFrameRenderer(ctx, fullBright, hideFilled, rot16, showName, frameBlockId);
        }
    }

    /** Custom-textured translucent outer gel layer (vanilla {@code SlimeOuterLayer} hardcodes {@code SLIME_LOCATION}). */
    private static final class MarrowSlimeOuterLayer extends RenderLayer<SlimeRenderState, SlimeModel> {
        private final SlimeModel outerModel;
        private final Identifier texture;
        private final int tint;

        MarrowSlimeOuterLayer(
            RenderLayerParent<SlimeRenderState, SlimeModel> parent,
            EntityModelSet models,
            Identifier texture,
            int tint
        ) {
            super(parent);
            this.outerModel = new SlimeModel(models.bakeLayer(ModelLayers.SLIME_OUTER));
            this.texture = texture;
            this.tint = tint;
        }

        @Override
        public void submit(
            PoseStack poseStack, SubmitNodeCollector collector, int packedLight,
            SlimeRenderState state, float yRot, float xRot
        ) {
            boolean outlineOnly = state.appearsGlowing() && state.isInvisible;
            if (state.isInvisible && !outlineOnly) return;
            int overlay = LivingEntityRenderer.getOverlayCoords(state, 0.0f);
            RenderType rt = outlineOnly ? RenderTypes.outline(texture) : RenderTypes.entityTranslucent(texture);
            collector.order(1).submitModel(
                this.outerModel, state, poseStack, rt, packedLight, overlay,
                outlineOnly ? -1 : this.tint, null, state.outlineColor
            );
        }
    }

    /** {@link AbstractCubeMobRenderer} for {@link Mc264EntityBases.MarrowSlimeEntity}. */
    static final class MarrowSlimeRenderer
        extends AbstractCubeMobRenderer<Mc264EntityBases.MarrowSlimeEntity, SlimeRenderState, SlimeModel> {
        private final Identifier texture;
        private final boolean fullBright;
        private final int tint;
        private final float extraScale;

        MarrowSlimeRenderer(EntityRendererProvider.Context ctx, Identifier texture, boolean outer, boolean fullBright, int tint, float extraScale) {
            super(ctx, new SlimeModel(ctx.bakeLayer(ModelLayers.SLIME)));
            this.texture = texture;
            this.fullBright = fullBright;
            this.tint = tint;
            this.extraScale = extraScale;
            if (outer) {
                this.addLayer(new MarrowSlimeOuterLayer(this, ctx.getModelSet(), texture, tint));
            }
        }

        @Override
        protected void scale(SlimeRenderState state, PoseStack poseStack) {
            this.downscaleSlightly(poseStack);
            super.scale(state, poseStack);
            if (this.extraScale != 1.0f) {
                poseStack.scale(this.extraScale, this.extraScale, this.extraScale);
            }
        }

        @Override
        protected int getModelTint(SlimeRenderState state) {
            return this.tint;
        }

        @Override
        protected int getBlockLightLevel(Mc264EntityBases.MarrowSlimeEntity entity, BlockPos pos) {
            return this.fullBright ? 15 : super.getBlockLightLevel(entity, pos);
        }

        @Override
        public Identifier getTextureLocation(SlimeRenderState state) {
            return this.texture;
        }

        @Override
        public SlimeRenderState createRenderState() {
            return new SlimeRenderState();
        }
    }

    /** {@link ArmorStandRenderer} with custom texture, fullbright, scale, and hide-when-dressed support. */
    static final class MarrowArmorStandRenderer extends ArmorStandRenderer {
        private final Identifier texture;
        private final boolean fullBright;
        private final boolean hideDressed;
        private final float extraScale;

        MarrowArmorStandRenderer(EntityRendererProvider.Context ctx, Identifier texture, boolean fullBright, boolean hideDressed, float extraScale) {
            super(ctx);
            this.texture = texture;
            this.fullBright = fullBright;
            this.hideDressed = hideDressed;
            this.extraScale = extraScale;
        }

        @Override
        public Identifier getTextureLocation(ArmorStandRenderState state) {
            return this.texture;
        }

        @Override
        public void extractRenderState(ArmorStand entity, ArmorStandRenderState state, float partialTick) {
            super.extractRenderState(entity, state, partialTick);
            if (this.hideDressed && entity instanceof Mc264EntityBases.MarrowArmorStandEntity ms && ms.isDressed()) {
                state.isInvisible = true;
            }
            if (this.fullBright) {
                state.lightCoords = LightCoordsUtil.FULL_BRIGHT;
            }
        }

        @Override
        protected void scale(ArmorStandRenderState state, PoseStack poseStack) {
            super.scale(state, poseStack);
            if (this.extraScale != 1.0f) {
                poseStack.scale(this.extraScale, this.extraScale, this.extraScale);
            }
        }

        @Override
        protected int getBlockLightLevel(ArmorStand entity, BlockPos pos) {
            return this.fullBright ? 15 : super.getBlockLightLevel(entity, pos);
        }
    }

    /** {@link ItemFrameRenderer} supporting fullbright, hide-when-filled, 16-step rotation, and always-shown name. */
    static final class MarrowItemFrameRenderer extends ItemFrameRenderer<Mc264EntityBases.MarrowItemFrameEntity> {
        private final boolean fullBright;
        private final boolean hideFilled;
        private final boolean rot16;
        private final boolean showName;
        private final Identifier frameBlockId;
        private final net.minecraft.client.renderer.block.BlockModelResolver frameBlockResolver;

        MarrowItemFrameRenderer(EntityRendererProvider.Context ctx, boolean fullBright, boolean hideFilled, boolean rot16, boolean showName, Identifier frameBlockId) {
            super(ctx);
            this.fullBright = fullBright;
            this.hideFilled = hideFilled;
            this.rot16 = rot16;
            this.showName = showName;
            this.frameBlockId = frameBlockId;
            this.frameBlockResolver = ctx.getBlockModelResolver();
        }

        @Override
        protected int getBlockLightLevel(Mc264EntityBases.MarrowItemFrameEntity entity, BlockPos pos) {
            return this.fullBright ? 15 : super.getBlockLightLevel(entity, pos);
        }

        @Override
        protected boolean shouldShowName(Mc264EntityBases.MarrowItemFrameEntity entity, double distSq) {
            if (this.showName && !entity.getItem().isEmpty() && distSq <= 64.0) {
                return true;
            }
            return super.shouldShowName(entity, distSq);
        }

        @Override
        public void extractRenderState(
            Mc264EntityBases.MarrowItemFrameEntity entity, ItemFrameRenderState state, float partialTick
        ) {
            super.extractRenderState(entity, state, partialTick);
            if (this.fullBright) {
                state.isGlowFrame = true;
                state.lightCoords = LightCoordsUtil.FULL_BRIGHT;
            }
            if (this.hideFilled && !entity.getItem().isEmpty()) {
                state.isInvisible = true;
                state.frameModel.clear();
            } else if (!state.isInvisible && this.frameBlockId != null && this.frameBlockResolver != null) {
                var ob = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getOptional(this.frameBlockId);
                if (ob.isPresent() && ob.get() != net.minecraft.world.level.block.Blocks.AIR) {
                    this.frameBlockResolver.update(state.frameModel, ob.get().defaultBlockState(), BLOCK_DISPLAY_CONTEXT);
                }
            }
        }

        @Override
        public void submit(
            ItemFrameRenderState state, PoseStack poseStack,
            SubmitNodeCollector collector, CameraRenderState camera
        ) {
            if (!this.rot16 || state.mapId != null || state.item.isEmpty()) {
                super.submit(state, poseStack, collector, camera);
                return;
            }
            // 16-step (22.5 deg) non-map framed item submission matching ItemFrameRenderer's pose math.
            poseStack.pushPose();
            Direction dir = state.direction;
            Vec3 off = this.getRenderOffset(state);
            poseStack.translate(-off.x(), -off.y(), -off.z());
            poseStack.translate(dir.getStepX() * 0.46875d, dir.getStepY() * 0.46875d, dir.getStepZ() * 0.46875d);
            float xRot;
            float yRot;
            if (dir.getAxis().isHorizontal()) {
                xRot = 0.0f;
                yRot = 180.0f - dir.toYRot();
            } else {
                xRot = -90.0f * dir.getAxisDirection().getStep();
                yRot = 180.0f;
            }
            poseStack.rotateDegrees(Axis.XP, xRot);
            poseStack.rotateDegrees(Axis.YP, yRot);
            if (!state.frameModel.isEmpty()) {
                poseStack.pushPose();
                poseStack.translate(-0.5f, -0.5f, -0.5f);
                state.frameModel.submitWithZOffset(
                    poseStack, collector, state.lightCoords, OverlayTexture.NO_OVERLAY, state.outlineColor);
                poseStack.popPose();
            }
            poseStack.translate(0.0f, 0.0f, state.isInvisible ? 0.5f : 0.4375f);
            poseStack.rotateDegrees(Axis.ZP, state.rotation * 360.0f / 16.0f);
            poseStack.scale(0.5f, 0.5f, 0.5f);
            int itemLight = state.isGlowFrame ? LightCoordsUtil.FULL_BRIGHT : state.lightCoords;
            state.item.submit(poseStack, collector, itemLight, OverlayTexture.NO_OVERLAY, state.outlineColor);
            poseStack.popPose();
            // Submit name tag if present without double-drawing frame/item.
            if (state.nameTag != null) {
                this.submitNameDisplay(state, poseStack, collector, camera);
            }
        }
    }
}
