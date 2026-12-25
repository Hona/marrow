package com.marrow.mc264;

import com.marrow.hostcore.McntExtDir;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.client.model.object.skull.PiglinHeadModel;
import net.minecraft.client.model.object.skull.SkullModel;
import net.minecraft.client.model.object.skull.SkullModelBase;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.SkullBlock;

/**
 * Client-only {@code SkullBlockRenderer} hooks for {@link MarrowBlockBases.MarrowSkullType}
 * ({@code BLOCK_BASE_SKULL} / {@code BLOCK_BASE_WALL_SKULL} + {@code MEXT}/{@code MSKL}).
 *
 * <p>Because {@code CustomHeadLayer} and {@code SkullSpecialRenderer} both delegate to
 * {@code SkullBlockRenderer.createModel}, {@code getSkullRenderType}, and {@code submitSkull},
 * placed floor/wall skulls, worn heads, and 3D inventory/hand items all share one path.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264SkullsClient {
    private static final int FULL_BRIGHT = 0x00F0_00F0;
    private static final Identifier FALLBACK_TEX =
        Identifier.withDefaultNamespace("textures/entity/skeleton/skeleton.png");

    private record OverlaySpec(RenderType renderType, boolean emissive) {}

    private static final Map<SkullModelBase, OverlaySpec> OVERLAY_BY_MODEL =
        Collections.synchronizedMap(new WeakHashMap<>());

    private Mc264SkullsClient() {}

    /** {@code HEAD_OVERRIDE_REF} on {@code SkullBlockRenderer.createModel(EntityModelSet, SkullBlock$Type)}. */
    public static SkullModelBase createModel(EntityModelSet modelSet, SkullBlock.Type type) {
        if (!(type instanceof MarrowBlockBases.MarrowSkullType mst)) {
            return null;
        }
        McntExtDir.SkullDef def = mst.def();
        int preset = def != null ? def.preset() : McntExtDir.SKULL_PRESET_MOB;
        boolean noHat = def != null && def.noHat();
        int tw = def != null ? def.texW() : 0;
        int th = def != null ? def.texH() : 0;
        SkullModelBase model = buildModel(modelSet, preset, noHat, tw, th);
        if (def != null && !def.overlayTexture().isEmpty()) {
            Identifier ovId = Identifier.tryParse(def.overlayTexture());
            if (ovId != null) {
                RenderType ovRt = def.overlayEmissive()
                    ? RenderTypes.eyes(ovId)
                    : RenderTypes.entityCutoutZOffset(ovId);
                OVERLAY_BY_MODEL.put(model, new OverlaySpec(ovRt, def.overlayEmissive()));
            }
        }
        return model;
    }

    /** {@code HEAD_OVERRIDE_REF} on {@code SkullBlockRenderer.getSkullRenderType(SkullBlock$Type, Identifier)}. */
    public static RenderType getSkullRenderType(SkullBlock.Type type, Identifier textureOverride) {
        if (!(type instanceof MarrowBlockBases.MarrowSkullType mst)) {
            return null;
        }
        McntExtDir.SkullDef def = mst.def();
        boolean hasOverlay = def != null && !def.overlayTexture().isEmpty();
        Identifier resolved = textureOverride;
        if (resolved == null) {
            resolved = (def != null && !def.texture().isEmpty())
                ? Identifier.tryParse(def.texture())
                : null;
        }
        if (resolved == null) {
            resolved = FALLBACK_TEX;
        }
        // Use un-biased entityCutout when an overlay is attached so RenderTypes.eyes (GREATER_THAN_OR_EQUAL,
        // no depth bias) and entityCutoutZOffset overlays are not occluded by the base pass.
        return hasOverlay
            ? RenderTypes.entityCutout(resolved)
            : RenderTypes.entityCutoutZOffset(resolved);
    }

    /** {@code TAIL} on {@code SkullBlockRenderer.submitSkull} submitting an optional overlay/emissive pass. */
    public static void onSubmitSkullTail(
        float animationPos,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int lightCoords,
        SkullModelBase model
    ) {
        if (model == null || collector == null || poseStack == null || OVERLAY_BY_MODEL.isEmpty()) {
            return;
        }
        OverlaySpec ov = OVERLAY_BY_MODEL.get(model);
        if (ov == null) {
            return;
        }
        SkullModelBase.State st = new SkullModelBase.State();
        st.animationPos = animationPos;
        int light = ov.emissive() ? FULL_BRIGHT : lightCoords;
        collector.order(1).submitModel(
            model, st, poseStack, ov.renderType(), light, OverlayTexture.NO_OVERLAY, 0);
    }

    static LayerDefinition buildSpiderLayer(int tw, int th) {
        int w = tw > 0 ? tw : 64;
        int h = th > 0 ? th : 32;
        MeshDefinition mesh = new MeshDefinition();
        mesh.getRoot().addOrReplaceChild(
            "head",
            CubeListBuilder.create().texOffs(32, 4).addBox(-4.0f, -8.0f, -4.0f, 8.0f, 8.0f, 8.0f),
            PartPose.ZERO);
        return LayerDefinition.create(mesh, w, h);
    }

    static SkullModelBase buildModel(EntityModelSet modelSet, int preset, boolean noHat, int tw, int th) {
        return switch (preset) {
            case McntExtDir.SKULL_PRESET_HUMANOID -> {
                int w = tw > 0 ? tw : 64;
                int h = th > 0 ? th : 64;
                MeshDefinition mesh = SkullModel.createHeadModel();
                if (!noHat) {
                    mesh.getRoot().getChild("head").addOrReplaceChild(
                        "hat",
                        CubeListBuilder.create().texOffs(32, 0)
                            .addBox(-4.0f, -8.0f, -4.0f, 8.0f, 8.0f, 8.0f, new CubeDeformation(0.25f)),
                        PartPose.ZERO);
                }
                yield new SkullModel(LayerDefinition.create(mesh, w, h).bakeRoot());
            }
            case McntExtDir.SKULL_PRESET_PIGLIN -> {
                if (modelSet != null && (tw == 0 || tw == 64) && (th == 0 || th == 64)) {
                    yield new PiglinHeadModel(modelSet.bakeLayer(ModelLayers.PIGLIN_HEAD));
                }
                int w = tw > 0 ? tw : 64;
                int h = th > 0 ? th : 64;
                yield new PiglinHeadModel(LayerDefinition.create(PiglinHeadModel.createHeadModel(), w, h).bakeRoot());
            }
            case McntExtDir.SKULL_PRESET_ILLAGER -> {
                int w = tw > 0 ? tw : 64;
                int h = th > 0 ? th : 64;
                MeshDefinition mesh = new MeshDefinition();
                PartDefinition head = mesh.getRoot().addOrReplaceChild(
                    "head",
                    CubeListBuilder.create().texOffs(0, 0).addBox(-4.0f, -10.0f, -4.0f, 8.0f, 10.0f, 8.0f),
                    PartPose.ZERO);
                head.addOrReplaceChild(
                    "nose",
                    CubeListBuilder.create().texOffs(24, 0).addBox(-1.0f, -1.0f, -6.0f, 2.0f, 4.0f, 2.0f),
                    PartPose.offset(0.0f, -2.0f, 0.0f));
                yield new SkullModel(LayerDefinition.create(mesh, w, h).bakeRoot());
            }
            case McntExtDir.SKULL_PRESET_WITCH -> {
                int w = tw > 0 ? tw : 64;
                int h = th > 0 ? th : 128;
                MeshDefinition mesh = new MeshDefinition();
                PartDefinition head = mesh.getRoot().addOrReplaceChild(
                    "head",
                    CubeListBuilder.create().texOffs(0, 0).addBox(-4.0f, -10.0f, -4.0f, 8.0f, 10.0f, 8.0f),
                    PartPose.ZERO);
                PartDefinition nose = head.addOrReplaceChild(
                    "nose",
                    CubeListBuilder.create().texOffs(24, 0).addBox(-1.0f, -1.0f, -6.0f, 2.0f, 4.0f, 2.0f),
                    PartPose.offset(0.0f, -2.0f, 0.0f));
                nose.addOrReplaceChild(
                    "mole",
                    CubeListBuilder.create().texOffs(0, 0)
                        .addBox(0.0f, 3.0f, -6.75f, 1.0f, 1.0f, 1.0f, new CubeDeformation(-0.25f)),
                    PartPose.offset(0.0f, -2.0f, 0.0f));
                PartDefinition hat = head.addOrReplaceChild(
                    "hat",
                    CubeListBuilder.create().texOffs(0, 64).addBox(0.0f, 0.0f, 0.0f, 10.0f, 2.0f, 10.0f),
                    PartPose.offset(-5.0f, -10.03125f, -5.0f));
                PartDefinition hat2 = hat.addOrReplaceChild(
                    "hat2",
                    CubeListBuilder.create().texOffs(0, 76).addBox(0.0f, 0.0f, 0.0f, 7.0f, 4.0f, 7.0f),
                    PartPose.offsetAndRotation(1.75f, -4.0f, 2.0f, -0.05235988f, 0.0f, 0.02617994f));
                PartDefinition hat3 = hat2.addOrReplaceChild(
                    "hat3",
                    CubeListBuilder.create().texOffs(0, 87).addBox(0.0f, 0.0f, 0.0f, 4.0f, 4.0f, 4.0f),
                    PartPose.offsetAndRotation(1.75f, -4.0f, 2.0f, -0.10471976f, 0.0f, 0.05235988f));
                hat3.addOrReplaceChild(
                    "hat4",
                    CubeListBuilder.create().texOffs(0, 95)
                        .addBox(0.0f, 0.0f, 0.0f, 1.0f, 2.0f, 1.0f, new CubeDeformation(0.25f)),
                    PartPose.offsetAndRotation(1.75f, -2.0f, 2.0f, -0.20943952f, 0.0f, 0.10471976f));
                yield new SkullModel(LayerDefinition.create(mesh, w, h).bakeRoot());
            }
            case McntExtDir.SKULL_PRESET_ENDERMAN -> {
                int w = tw > 0 ? tw : 64;
                int h = th > 0 ? th : 32;
                MeshDefinition mesh = SkullModel.createHeadModel();
                mesh.getRoot().getChild("head").addOrReplaceChild(
                    "jaw",
                    CubeListBuilder.create().texOffs(0, 16)
                        .addBox(-4.0f, -8.0f, -4.0f, 8.0f, 8.0f, 8.0f, new CubeDeformation(-0.5f)),
                    PartPose.ZERO);
                yield new SkullModel(LayerDefinition.create(mesh, w, h).bakeRoot());
            }
            case McntExtDir.SKULL_PRESET_SPIDER -> new SkullModel(buildSpiderLayer(tw, th).bakeRoot());
            default -> {
                int w = tw > 0 ? tw : 64;
                int h = th > 0 ? th : 32;
                yield new SkullModel(LayerDefinition.create(SkullModel.createHeadModel(), w, h).bakeRoot());
            }
        };
    }
}