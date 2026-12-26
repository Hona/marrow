package com.marrow.mc264;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.ShulkerBoxRenderer;
import net.minecraft.client.renderer.blockentity.state.ChestRenderState;
import net.minecraft.client.renderer.blockentity.state.ShulkerBoxRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.sprite.SpriteId;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

/**
 * Client-only {@code ChestRenderer} and {@code ShulkerBoxRenderer} hooks for
 * {@link MarrowBlockBases.MarrowChestRef} ({@code BLOCK_BASE_CHEST}) and
 * {@link MarrowBlockBases.MarrowShulkerBoxRef} ({@code BLOCK_BASE_SHULKER_BOX}).
 *
 * <p>Vanilla {@code 26.4.1}'s {@code atlases/chests.json} and {@code atlases/shulker_boxes.json}
 * use {@code minecraft:directory} sprite sources over {@code entity/chest} and
 * {@code entity/shulker} across all namespaces, so mod textures at
 * {@code assets/<ns>/textures/entity/chest/<path>.png} (plus {@code _left.png} and
 * {@code _right.png} for double chests) and
 * {@code assets/<ns>/textures/entity/shulker/<path>.png} are stitched automatically and resolved
 * via {@link Sheets#CHEST_MAPPER} and {@link Sheets#SHULKER_MAPPER} with zero OpenGL and zero
 * reflection.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264ChestsClient {
    private record ChestSprites(SpriteId single, SpriteId left, SpriteId right) {
        SpriteId select(ChestType type) {
            if (type == null) return single;
            return switch (type) {
                case LEFT -> left;
                case RIGHT -> right;
                case SINGLE -> single;
            };
        }
    }

    private static final ConcurrentHashMap<Identifier, ChestSprites> CHEST_SPRITES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Identifier, SpriteId> SHULKER_SPRITES = new ConcurrentHashMap<>();

    private Mc264ChestsClient() {}

    /** Resolves and caches the stitched {@link Sheets#CHEST_SHEET} {@link SpriteId} for {@code id} and {@code type}. */
    public static SpriteId chestSpriteFor(Identifier id, ChestType type) {
        ChestSprites sprites = CHEST_SPRITES.computeIfAbsent(id, key -> new ChestSprites(
            Sheets.CHEST_MAPPER.apply(key),
            Sheets.CHEST_MAPPER.apply(key.withSuffix("_left")),
            Sheets.CHEST_MAPPER.apply(key.withSuffix("_right"))
        ));
        return sprites.select(type);
    }

    /** Resolves and caches the stitched {@link Sheets#SHULKER_SHEET} {@link SpriteId} for {@code id}. */
    public static SpriteId shulkerSpriteFor(Identifier id) {
        return SHULKER_SPRITES.computeIfAbsent(id, Sheets.SHULKER_MAPPER::apply);
    }

    /**
     * {@code REDIRECT_INVOKE} replacing {@code Sheets.chooseSprite} inside
     * {@code ChestRenderer.submit}. Keeps vanilla's {@code ChestModel}, cubic lid curve,
     * double-chest brightness/openness combining, and crumbling overlay while substituting the
     * mod's chest sprite (and skipping vanilla's seasonal Christmas override on mod chests).
     */
    public static SpriteId chooseChestSprite(
        ChestRenderState.ChestMaterialType material,
        ChestType type,
        ChestRenderState state
    ) {
        if (state instanceof BlockEntityRenderStateAccess acc) {
            BlockState bs = acc.marrow$getBlockState();
            if (bs != null && bs.getBlock() instanceof MarrowBlockBases.MarrowChestRef ref) {
                ChestType effective = ref.allowsDouble() ? type : ChestType.SINGLE;
                return chestSpriteFor(ref.chestTextureId(), effective);
            }
        }
        return Sheets.chooseSprite(material, type);
    }

    /**
     * {@code HEAD_VETO} on {@code ShulkerBoxRenderer.submit}. For {@link MarrowBlockBases.MarrowShulkerBoxRef}
     * blocks, delegates straight into vanilla's {@link ShulkerBoxRenderer#modelTransform} and
     * {@link ShulkerBoxRenderer#submit} with the mod's stitched shulker-box sprite and returns
     * {@code true}. Returns {@code false} for all vanilla shulker boxes.
     */
    public static boolean submitCustomShulkerBox(
        ShulkerBoxRenderer self,
        ShulkerBoxRenderState state,
        PoseStack poseStack,
        SubmitNodeCollector collector
    ) {
        if (self == null || poseStack == null || collector == null
            || !(state instanceof BlockEntityRenderStateAccess acc)) {
            return false;
        }
        BlockState bs = acc.marrow$getBlockState();
        if (bs == null || !(bs.getBlock() instanceof MarrowBlockBases.MarrowShulkerBoxRef ref)) {
            return false;
        }
        SpriteId sprite = shulkerSpriteFor(ref.shulkerTextureId());
        poseStack.pushPose();
        try {
            poseStack.mulPose(ShulkerBoxRenderer.modelTransform(state.direction));
            self.submit(
                poseStack,
                collector,
                state.lightCoords,
                OverlayTexture.NO_OVERLAY,
                state.progress,
                state.breakProgress,
                sprite,
                0
            );
        } finally {
            poseStack.popPose();
        }
        return true;
    }
}
