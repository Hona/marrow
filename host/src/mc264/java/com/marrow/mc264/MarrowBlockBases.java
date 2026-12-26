package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.WorldEventGate;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.util.ColorRGBA;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.ColoredFallingBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.block.state.properties.WoodType;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Minimal typed Minecraft {@code 26.4.1} subclasses of vanilla block classes backing {@code MBLB}
 * {@link McntDefs.BlockBase} entries. Each subclass preserves vanilla placement, connections,
 * waterlogging, collision, and redstone behaviour while forwarding Marrow's block event hooks.
 */
public final class MarrowBlockBases {
    /** Common identity interface implemented by {@link MarrowBlock} and all vanilla-base subclasses. */
    public interface MarrowBlockRef {
        /** Zero-based Marrow content definition ID. */
        int defId();

        /** One-based wire definition ID carried in {@code EventRecord} payloads. */
        int wireDefId();
    }

    /** Marker implemented by Marrow standing and wall signs for {@code BlockEntityTypes.SIGN.isValid}. */
    public interface MarrowSignRef extends MarrowBlockRef {}

    /** Marker implemented by Marrow ceiling and wall hanging signs for {@code BlockEntityTypes.HANGING_SIGN.isValid}. */
    public interface MarrowHangingSignRef extends MarrowBlockRef {}

    /** Marker implemented by Marrow standing and wall skulls for {@code BlockEntityTypes.SKULL.isValid}. */
    public interface MarrowSkullRef extends MarrowBlockRef {}

    /** Common marker for Marrow container block bases supporting {@code container_publish_slot} and {@code comparator_set}. */
    public interface MarrowContainerBaseRef extends MarrowBlockRef {
        /** Returns {@code true} when {@code WorldWrite.comparator_set} overrides vanilla comparator output. */
        boolean hasDynamicAnalogOutput();
        /** Enables {@code WorldWrite.comparator_set} override for this block. */
        void markDynamicAnalogOutput();
    }

    /** Marker implemented by Marrow chests for {@code BlockEntityTypes.CHEST.isValid} and {@code Mc264ChestsClient}. */
    public interface MarrowChestRef extends MarrowContainerBaseRef {
        /** Block identifier resolved through {@code Sheets.CHEST_MAPPER} ({@code entity/chest/<path>[_left|_right]}). */
        net.minecraft.resources.Identifier chestTextureId();
        /** Returns {@code true} when this chest joins into a double chest with the exact same {@link Block}. */
        boolean allowsDouble();
    }

    /** Marker implemented by Marrow shulker boxes for {@code BlockEntityTypes.SHULKER_BOX.isValid} and {@code Mc264ChestsClient}. */
    public interface MarrowShulkerBoxRef extends MarrowContainerBaseRef {
        /** Block identifier resolved through {@code Sheets.SHULKER_MAPPER} ({@code entity/shulker/<path>}). */
        net.minecraft.resources.Identifier shulkerTextureId();
    }

    /** Internal post-construction hook implemented by every vanilla-base subclass in this file. */
    private interface EntityInsideTarget {
        void configureEntityInside(long blockHash, boolean enabled);
    }

    /** Custom {@link net.minecraft.world.level.block.SkullBlock.Type} registered in {@code SkullBlock.Type.TYPES}. */
    public static final class MarrowSkullType implements net.minecraft.world.level.block.SkullBlock.Type {
        private final String name;
        private volatile com.marrow.hostcore.McntExtDir.SkullDef def;

        MarrowSkullType(String name, com.marrow.hostcore.McntExtDir.SkullDef def) {
            this.name = name;
            this.def = def;
        }

        @Override public String getSerializedName() { return name; }
        public com.marrow.hostcore.McntExtDir.SkullDef def() { return def; }
        void setDef(com.marrow.hostcore.McntExtDir.SkullDef def) { this.def = def; }
    }

    private static MarrowSkullType registerSkullType(String id, com.marrow.hostcore.McntExtDir.SkullDef def) {
        synchronized (net.minecraft.world.level.block.SkullBlock.Type.TYPES) {
            net.minecraft.world.level.block.SkullBlock.Type existing =
                net.minecraft.world.level.block.SkullBlock.Type.TYPES.get(id);
            if (existing instanceof MarrowSkullType mst) {
                if (def != null) mst.setDef(def);
                return mst;
            }
            MarrowSkullType created = new MarrowSkullType(id, def);
            net.minecraft.world.level.block.SkullBlock.Type.TYPES.put(id, created);
            return created;
        }
    }

    private static final ConcurrentHashMap<String, WoodType> CUSTOM_WOOD_TYPES = new ConcurrentHashMap<>();

    private MarrowBlockBases() {}

    /** Applies vanilla-expected {@link BlockBehaviour.Properties} defaults for {@code kind}. */
    static void applyBaseProperties(int kind, BlockBehaviour.Properties props) {
        switch (kind) {
            case McntDefs.BLOCK_BASE_WALL, McntDefs.BLOCK_BASE_FENCE_GATE -> props.forceSolidOn();
            case McntDefs.BLOCK_BASE_PANE, McntDefs.BLOCK_BASE_TRAPDOOR -> props.noOcclusion();
            case McntDefs.BLOCK_BASE_DOOR -> props.noOcclusion().pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_BUTTON, McntDefs.BLOCK_BASE_PRESSURE_PLATE ->
                props.noCollision().pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_STANDING_SIGN, McntDefs.BLOCK_BASE_WALL_SIGN,
                 McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN ->
                props.forceSolidOn().noCollision();
            case McntDefs.BLOCK_BASE_WALL_HANGING_SIGN ->
                props.forceSolidOn();
            case McntDefs.BLOCK_BASE_SKULL, McntDefs.BLOCK_BASE_WALL_SKULL ->
                props.noOcclusion()
                    .instrument(net.minecraft.world.level.block.state.properties.NoteBlockInstrument.CUSTOM_HEAD)
                    .pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_FLOWER_POT ->
                props.noOcclusion().pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_CHEST ->
                props.noOcclusion();
            case McntDefs.BLOCK_BASE_SHULKER_BOX ->
                props.forceSolidOn().dynamicShape().noOcclusion()
                    .isSuffocating((st, lvl, pos) ->
                        !(lvl.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity sbe)
                            || sbe.isClosed())
                    .pushReaction(PushReaction.POPPED);
            default -> {}
        }
    }

    /**
     * Returns whether a block of {@code kind} can return a non-empty collision shape during
     * {@code BlockStateBase.initCache()}. Accounts for vanilla 26.4.1 bases that force
     * {@code noCollision()} and bases that override {@code getCollisionShape} without checking
     * {@code BlockBehaviour.hasCollision}.
     */
    static boolean hasCollisionShape(int kind, boolean propsHaveCollision) {
        return switch (kind) {
            case McntDefs.BLOCK_BASE_BUTTON, McntDefs.BLOCK_BASE_PRESSURE_PLATE,
                 McntDefs.BLOCK_BASE_STANDING_SIGN, McntDefs.BLOCK_BASE_WALL_SIGN,
                 McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN -> false;
            case McntDefs.BLOCK_BASE_WALL, McntDefs.BLOCK_BASE_FENCE,
                 McntDefs.BLOCK_BASE_FENCE_GATE, McntDefs.BLOCK_BASE_PANE,
                 McntDefs.BLOCK_BASE_WALL_HANGING_SIGN, McntDefs.BLOCK_BASE_SKULL -> true;
            default -> propsHaveCollision;
        };
    }

    /**
     * Picks a vanilla {@link BlockSetType} from the block's extras, tool mask, sound set, and
     * minimum tool tier.
     */
    static BlockSetType blockSetTypeFor(McntDefs.BlockDef bd) {
        if (bd.extras() != null && bd.extras().hasFlag(McntDefs.MBLX_BLOCK_SET_IRON)) {
            return BlockSetType.IRON;
        }
        if (bd.isWoodLike()) {
            return woodTypeFor(bd).setType();
        }
        int kind = bd.base().kind();
        if ((kind == McntDefs.BLOCK_BASE_DOOR || kind == McntDefs.BLOCK_BASE_TRAPDOOR)
            && (bd.toolKindMask() & McntDefs.TOOL_PICKAXE) != 0
            && bd.minToolTier() >= 2) {
            return BlockSetType.IRON;
        }
        return BlockSetType.STONE;
    }

    /**
     * Picks a vanilla {@link WoodType} from the block's {@code BlockSound} for
     * {@link FenceGateBlock} and wood-like {@link BlockSetType} blocks.
     *
     * <p>In Minecraft {@code 26.4.1}, {@code CRIMSON} and {@code WARPED} share identical
     * {@code NETHER_WOOD_*} sound events and {@link BlockSetType} flags, while all other wood
     * species (including {@code PALE_OAK} and {@code POPLAR}) share {@code DEFAULT_WOOD} and
     * {@code OAK} sounds.
     */
    static WoodType woodTypeFor(McntDefs.BlockDef bd) {
        return switch (bd.sound()) {
            case McntDefs.BLOCK_SOUND_CHERRY_WOOD -> WoodType.CHERRY;
            case McntDefs.BLOCK_SOUND_BAMBOO_WOOD, McntDefs.BLOCK_SOUND_BAMBOO -> WoodType.BAMBOO;
            case McntDefs.BLOCK_SOUND_NETHER_WOOD -> WoodType.CRIMSON;
            default -> WoodType.OAK;
        };
    }

    /**
     * Resolves a vanilla or custom {@link WoodType} for a sign {@code "ns:path"} identifier.
     * Custom IDs use {@code "ns/path"} as {@link WoodType#name()} so {@code SignEditScreen}'s
     * {@code Identifier.withDefaultNamespace("textures/gui/signs/" + name + ".png")} stays valid
     * and matches {@code VirtualPackV2}'s aliased GUI texture path.
     */
    static WoodType woodTypeForSign(String woodTypeId) {
        if (woodTypeId == null || woodTypeId.isEmpty()) return WoodType.OAK;
        String key = woodTypeId;
        if (key.startsWith("minecraft:")) {
            return switch (key.substring("minecraft:".length())) {
                case "spruce" -> WoodType.SPRUCE;
                case "birch" -> WoodType.BIRCH;
                case "acacia" -> WoodType.ACACIA;
                case "cherry" -> WoodType.CHERRY;
                case "jungle" -> WoodType.JUNGLE;
                case "dark_oak" -> WoodType.DARK_OAK;
                case "pale_oak" -> WoodType.PALE_OAK;
                case "poplar" -> WoodType.POPLAR;
                case "crimson" -> WoodType.CRIMSON;
                case "warped" -> WoodType.WARPED;
                case "mangrove" -> WoodType.MANGROVE;
                case "bamboo" -> WoodType.BAMBOO;
                default -> WoodType.OAK;
            };
        }
        int colon = key.indexOf(':');
        String safeName = colon > 0 ? (key.substring(0, colon) + "/" + key.substring(colon + 1)) : key;
        return CUSTOM_WOOD_TYPES.computeIfAbsent(safeName, n -> new WoodType(n, BlockSetType.DEFAULT_WOOD));
    }

    private static DyeColor resolveSignColor(int colorId) {
        return (colorId >= 0 && colorId <= 15) ? DyeColor.byId(colorId) : DyeColor.BLACK;
    }

    private static void applyDefaultSignColor(Level level, BlockPos pos, BlockState state, BlockState oldState, DyeColor color) {
        if (color == null || color == DyeColor.BLACK || level.isClientSide() || oldState.is(state.getBlock())) {
            return;
        }
        if (level.getBlockEntity(pos) instanceof SignBlockEntity sbe) {
            sbe.setText(sbe.getText(SignTextSlot.FRONT).withColor(color), SignTextSlot.FRONT);
            sbe.setText(sbe.getText(SignTextSlot.BACK).withColor(color), SignTextSlot.BACK);
        }
    }

    /**
     * Re-applies {@code color} after {@code BlockItem.updateBlockEntityComponents} resets a freshly
     * placed {@link SignBlockEntity} to {@code SignText.EMPTY} (black), preserving any face that
     * {@code stack} explicitly supplies via {@link DataComponents#SIGN_TEXT_FRONT} or
     * {@link DataComponents#SIGN_TEXT_BACK}.
     */
    static void applyDefaultSignColorOnPlacedBy(
        Level level,
        BlockPos pos,
        LivingEntity placer,
        ItemStack stack,
        DyeColor color
    ) {
        if (color == null || color == DyeColor.BLACK || level.isClientSide()) {
            return;
        }
        if (!(level.getBlockEntity(pos) instanceof SignBlockEntity sbe)) {
            return;
        }
        boolean changed = false;
        if (stack == null || !stack.has(DataComponents.SIGN_TEXT_FRONT)) {
            var front = sbe.getText(SignTextSlot.FRONT);
            if (front.getColor() != color) {
                sbe.setText(front.withColor(color), SignTextSlot.FRONT);
                changed = true;
            }
        }
        if (stack == null || !stack.has(DataComponents.SIGN_TEXT_BACK)) {
            var back = sbe.getText(SignTextSlot.BACK);
            if (back.getColor() != color) {
                sbe.setText(back.withColor(color), SignTextSlot.BACK);
                changed = true;
            }
        }
        // ServerPlayer.openTextEdit sends ClientboundBlockUpdatePacket and ClientboundOpenSignEditorPacket
        // immediately, before ChunkHolder flushes sendBlockUpdated's block-entity update. Send the block
        // state and block-entity packet first so AbstractSignEditScreen reads the default color on open.
        if (changed && placer instanceof ServerPlayer sp && sp.connection != null) {
            sp.connection.send(new ClientboundBlockUpdatePacket(level, pos));
            sp.connection.send(sbe.getUpdatePacket());
        }
    }

    /** Instantiates the vanilla-base {@link Block} subclass for {@code bd}. */
    static Block create(
        McntDefs.BlockDef bd,
        BlockBehaviour.Properties props,
        BlockState stairBaseState,
        HostCoreRuntime runtime
    ) {
        int defId = bd.defId();
        int kind = bd.base().kind();
        long blockHash = Mc264RegistrySwap.effectiveHash(bd.idHash(), bd.id());
        boolean entityInsideEvent = bd.extras() != null && bd.extras().hasFlag(McntDefs.MBLX_ENTITY_INSIDE_EVENT);
        // Door, trapdoor, button, pressure plate, and fence gate constructors overwrite props.sound(...)
        // with their BlockSetType/WoodType sound set. Keep an explicit non-default BlockSound instead,
        // while leaving default (STONE = 0) blocks on their existing BlockSetType/WoodType sound.
        Optional<ResourceKey<BlockSoundSet>> soundOverride = bd.sound() != McntDefs.BLOCK_SOUND_STONE
            ? Optional.of(Mc264Adapter.resolveBlockSound(bd.sound()))
            : null;
        Block block = switch (kind) {
            case McntDefs.BLOCK_BASE_STAIRS -> {
                if (stairBaseState == null) {
                    throw new IllegalStateException("Stairs block '" + bd.id() + "' missing resolved base state");
                }
                yield new MarrowStairBlock(defId, stairBaseState, props, runtime);
            }
            case McntDefs.BLOCK_BASE_SLAB -> new MarrowSlabBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_WALL -> new MarrowWallBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_FENCE -> new MarrowFenceBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_FENCE_GATE ->
                new MarrowFenceGateBlock(defId, woodTypeFor(bd), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_PANE -> new MarrowPaneBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_DOOR ->
                new MarrowDoorBlock(defId, blockSetTypeFor(bd), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_TRAPDOOR ->
                new MarrowTrapDoorBlock(defId, blockSetTypeFor(bd), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_BUTTON -> {
                BlockSetType setType = blockSetTypeFor(bd);
                int ticks = setType.canButtonBeActivatedByArrows() ? 30 : 20;
                yield new MarrowButtonBlock(defId, setType, ticks, props, runtime, soundOverride);
            }
            case McntDefs.BLOCK_BASE_PRESSURE_PLATE ->
                new MarrowPressurePlateBlock(defId, blockSetTypeFor(bd), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_PILLAR -> new MarrowPillarBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_STANDING_SIGN ->
                new MarrowStandingSignBlock(defId, woodTypeForSign(bd.base().of()), resolveSignColor(bd.base().defaultTextColorId()), props, runtime);
            case McntDefs.BLOCK_BASE_WALL_SIGN -> {
                Block parent = stairBaseState != null ? stairBaseState.getBlock() : null;
                WoodType wt = parent instanceof SignBlock sb ? sb.type() : WoodType.OAK;
                DyeColor col = parent instanceof MarrowStandingSignBlock ms ? ms.defaultTextColor : DyeColor.BLACK;
                MarrowWallSignBlock ws = new MarrowWallSignBlock(defId, wt, col, props, runtime);
                if (parent instanceof MarrowStandingSignBlock ms) ms.setPairedWallBlock(ws);
                yield ws;
            }
            case McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN ->
                new MarrowCeilingHangingSignBlock(defId, woodTypeForSign(bd.base().of()), resolveSignColor(bd.base().defaultTextColorId()), props, runtime);
            case McntDefs.BLOCK_BASE_WALL_HANGING_SIGN -> {
                Block parent = stairBaseState != null ? stairBaseState.getBlock() : null;
                WoodType wt = parent instanceof SignBlock sb ? sb.type() : WoodType.OAK;
                DyeColor col = parent instanceof MarrowCeilingHangingSignBlock mc ? mc.defaultTextColor : DyeColor.BLACK;
                MarrowWallHangingSignBlock ws = new MarrowWallHangingSignBlock(defId, wt, col, props, runtime);
                if (parent instanceof MarrowCeilingHangingSignBlock mc) mc.setPairedWallBlock(ws);
                yield ws;
            }
            case McntDefs.BLOCK_BASE_SKULL -> {
                com.marrow.hostcore.McntExtDir.SkullDef skDef = runtime != null ? runtime.skullDef(blockHash) : null;
                MarrowSkullType st = registerSkullType(bd.id(), skDef);
                net.minecraft.resources.Identifier noteSound =
                    (skDef != null && !skDef.noteBlockSound().isEmpty())
                        ? net.minecraft.resources.Identifier.tryParse(skDef.noteBlockSound())
                        : null;
                yield new MarrowSkullBlock(defId, st, noteSound, props, runtime);
            }
            case McntDefs.BLOCK_BASE_WALL_SKULL -> {
                Block parent = stairBaseState != null ? stairBaseState.getBlock() : null;
                net.minecraft.world.level.block.SkullBlock.Type st =
                    parent instanceof net.minecraft.world.level.block.AbstractSkullBlock asb
                        ? asb.getType()
                        : net.minecraft.world.level.block.SkullBlock.Types.SKELETON;
                net.minecraft.resources.Identifier noteSound =
                    parent instanceof MarrowSkullBlock ms ? ms.noteBlockSound() : null;
                MarrowWallSkullBlock ws = new MarrowWallSkullBlock(defId, st, noteSound, props, runtime);
                if (parent instanceof MarrowSkullBlock ms) ms.setPairedWallBlock(ws);
                yield ws;
            }
            case McntDefs.BLOCK_BASE_FLOWER_POT -> {
                if (stairBaseState == null) {
                    throw new IllegalStateException("FlowerPot block '" + bd.id() + "' missing resolved potted plant block");
                }
                if (stairBaseState.getBlock() instanceof net.minecraft.world.level.block.FlowerPotBlock) {
                    throw new IllegalStateException("FlowerPot block '" + bd.id() + "' cannot reference another flower pot");
                }
                Mc264FlowerPots.captureVanillaOnce();
                yield new MarrowFlowerPotBlock(defId, stairBaseState.getBlock(), props, runtime);
            }
            case McntDefs.BLOCK_BASE_FALLING ->
                new MarrowFallingBlock(defId, bd.base().dustColorRgb(), props, runtime);
            case McntDefs.BLOCK_BASE_CHEST ->
                new MarrowChestBlock(
                    defId,
                    net.minecraft.resources.Identifier.parse(bd.id()),
                    bd.base().isDoubleChest(),
                    (bd.flags() & McntDefs.BLK_HAS_COMPARATOR) != 0,
                    props,
                    runtime);
            case McntDefs.BLOCK_BASE_SHULKER_BOX ->
                new MarrowShulkerBoxBlock(
                    defId,
                    net.minecraft.resources.Identifier.parse(bd.id()),
                    (bd.flags() & McntDefs.BLK_HAS_COMPARATOR) != 0,
                    props,
                    runtime);
            default -> throw new IllegalArgumentException("Unsupported MBLB block base kind " + kind + " for '" + bd.id() + "'");
        };
        ((EntityInsideTarget) block).configureEntityInside(blockHash, entityInsideEvent);
        return block;
    }

    static boolean fireInteract(
        HostCoreRuntime runtime,
        Block self,
        BlockState state,
        Level level,
        BlockPos pos,
        Player player,
        BlockHitResult hit,
        int hand,
        ItemStack stack
    ) {
        if (runtime == null) {
            return false;
        }
        int flags = (player != null && player.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        HostCoreRuntime.EventHitSnapshot prevHit = level.isClientSide() ? null : Mc264BlockOps.stageHit(runtime, pos, hit);
        int rc;
        try {
            rc = runtime.onBlockEvent(
                level.isClientSide(),
                false,
                HostAbi.EV_BLOCK_INTERACT,
                player != null ? player.getId() : 0L,
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                hit.getDirection().get3DDataValue(),
                state != null ? state : self,
                hand,
                player != null && player.isShiftKeyDown(),
                stack,
                flags
            );
        } finally {
            if (!level.isClientSide()) {
                runtime.popEventHit(prevHit);
            }
        }
        if ((rc & MarrowBlock.INTERACT_CANCEL_MASK) != 0) {
            if (!level.isClientSide()) {
                Mc264Adapter.noteBlockInteractCancelled();
                if (player != null) {
                    long gt = level.getGameTime();
                    if (stack != null && !stack.isEmpty()) {
                        runtime.recordHandledItemUseOn(player.getId(), hand, gt);
                    }
                    if (hand == 0) {
                        runtime.recordSuppressedOffhandUse(player.getId(), gt);
                    }
                }
            }
            return true;
        }
        return false;
    }

    static boolean firePlaced(
        HostCoreRuntime runtime,
        Block self,
        BlockState state,
        Level level,
        BlockPos pos,
        LivingEntity placer,
        ItemStack stack
    ) {
        int face = MarrowBlock.resolvePlacedFace(state);
        if (runtime == null) {
            return false;
        }
        boolean clientSide = level.isClientSide();
        if (!clientSide) {
            Mc264Adapter.freezeBlockItemPlaceCapture(level, pos);
        }
        int flags = (placer instanceof Player p && p.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        long actorId = placer != null ? placer.getId() : 0L;
        int rc = runtime.onBlockEvent(
            clientSide,
            false,
            HostAbi.EV_BLOCK_PLACE,
            actorId,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            face,
            state != null ? state : self,
            0,
            placer != null && placer.isShiftKeyDown(),
            stack,
            flags
        );
        return !clientSide
            && HostCoreRuntime.isEventCancelled(rc)
            && Mc264Adapter.markBlockItemPlaceCancelled(level, pos, actorId);
    }

    static void firePlayerBreak(
        HostCoreRuntime runtime,
        Block self,
        BlockState state,
        Level level,
        BlockPos pos,
        Player player
    ) {
        if (runtime == null) {
            return;
        }
        int flags = (player != null && player.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        if (player != null && state != null && player.hasCorrectToolForDrops(state)) {
            flags |= WorldEventGate.EV_FLAG_CAN_HARVEST;
        }
        runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_BLOCK_BREAK,
            player != null ? player.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            0,
            state != null ? state : self,
            0,
            player != null && player.isShiftKeyDown(),
            player != null ? player.getMainHandItem() : ItemStack.EMPTY,
            flags
        );
    }

    static boolean suppressPlayerDestroy(
        HostCoreRuntime runtime,
        Block self,
        ServerLevel level,
        ServerPlayer player,
        BlockPos pos
    ) {
        if (runtime != null && pos != null
            && runtime.shouldSuppressPlayerDestroyDrops(
                level, WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ()))) {
            if (player != null) {
                player.awardStat(Stats.BLOCK_MINED.get(self));
                player.causeFoodExhaustion(0.005f);
            }
            return true;
        }
        return false;
    }

    static void fireRemoved(HostCoreRuntime runtime, Block self, ServerLevel level, BlockPos pos) {
        if (level != null && pos != null) {
            Mc264CollisionPolicy.clearPos(level, Mc264Adapter.dimensionId(level), pos);
        }
        if (runtime == null) {
            return;
        }
        // LevelChunk.setBlockState invokes affectNeighborsAfterRemoval before markUnsaved.
        Mc264Adapter.markServerSectionDirty(level, pos);
        if (!runtime.isInBlockPlaceRollback()) {
            runtime.onBlockEvent(
                false, true, HostAbi.EV_BLOCK_BREAK, 0L,
                Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
                0, self, 0, false, ItemStack.EMPTY
            );
        }
    }

    static void fireNeighbor(HostCoreRuntime runtime, Block self, Level level, BlockPos pos) {
        if (runtime == null || level.isClientSide()) {
            return;
        }
        runtime.onBlockEvent(
            false, false, HostAbi.EV_NEIGHBOR_CHANGED, 0L,
            Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
            0, self, 0, false, ItemStack.EMPTY
        );
    }

    private static VoxelShape applyCollisionPolicy(
        Block self, BlockGetter level, BlockPos pos, CollisionContext ctx, VoxelShape base
    ) {
        if (!Mc264CollisionPolicy.hasAnyBlockPolicies()) {
            return base;
        }
        Mc264CollisionPolicy.Verdict v = Mc264CollisionPolicy.evaluate(
            level, pos, Mc264CollisionPolicy.blockHashOf(self), ctx);
        if (v == Mc264CollisionPolicy.Verdict.PASS) return Shapes.empty();
        if (v == Mc264CollisionPolicy.Verdict.SOLID_INSET) return Mc264CollisionPolicy.insetShape();
        if (v == Mc264CollisionPolicy.Verdict.SOLID) return base.isEmpty() ? Shapes.block() : base;
        return base;
    }

    private static void clearContainerBaseState(HostCoreRuntime runtime, Block self, ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) {
            return;
        }
        if (runtime != null) {
            int dim = Mc264Adapter.dimensionId(level);
            if (runtime.setEmittedComparator(dim, pos.getX(), pos.getY(), pos.getZ(), 0) != 0) {
                level.updateNeighbourForOutputSignal(pos, self);
            }
        }
        Mc264Adapter.onMarrowBlockRemoved(level, pos);
    }

    static final class MarrowChestBlock extends net.minecraft.world.level.block.ChestBlock
            implements MarrowChestRef, net.minecraft.world.WorldlyContainerHolder, EntityInsideTarget {
        private final int defId;
        private final net.minecraft.resources.Identifier textureId;
        private final boolean allowDouble;
        private final HostCoreRuntime runtime;
        private volatile boolean dynamicAnalogOutput;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;

        MarrowChestBlock(
            int defId,
            net.minecraft.resources.Identifier textureId,
            boolean allowDouble,
            boolean hasComparator,
            BlockBehaviour.Properties props,
            HostCoreRuntime runtime
        ) {
            super(
                () -> net.minecraft.world.level.block.entity.BlockEntityTypes.CHEST,
                net.minecraft.sounds.SoundEvents.CHEST_OPEN,
                net.minecraft.sounds.SoundEvents.CHEST_CLOSE,
                props
            );
            this.defId = defId;
            this.textureId = textureId;
            this.allowDouble = allowDouble;
            this.dynamicAnalogOutput = hasComparator;
            this.runtime = runtime;
        }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override public net.minecraft.resources.Identifier chestTextureId() { return textureId; }
        @Override public boolean allowsDouble() { return allowDouble; }
        @Override public boolean hasDynamicAnalogOutput() { return dynamicAnalogOutput; }
        @Override public void markDynamicAnalogOutput() { this.dynamicAnalogOutput = true; }

        @Override public boolean chestCanConnectTo(BlockState state) {
            return allowDouble && state != null && state.is(this);
        }

        @Override public BlockState getStateForPlacement(net.minecraft.world.item.context.BlockPlaceContext ctx) {
            BlockState placed = super.getStateForPlacement(ctx);
            if (!allowDouble && placed != null) {
                return placed.setValue(TYPE, net.minecraft.world.level.block.state.properties.ChestType.SINGLE);
            }
            return placed;
        }

        @Override protected BlockState updateShape(
            BlockState state,
            net.minecraft.world.level.LevelReader level,
            net.minecraft.world.level.ScheduledTickAccess ticks,
            BlockPos pos,
            net.minecraft.core.Direction dir,
            BlockPos neighborPos,
            BlockState neighborState,
            net.minecraft.util.RandomSource random
        ) {
            BlockState next = super.updateShape(state, level, ticks, pos, dir, neighborPos, neighborState, random);
            if (!allowDouble && next.hasProperty(TYPE)
                && next.getValue(TYPE) != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
                return next.setValue(TYPE, net.minecraft.world.level.block.state.properties.ChestType.SINGLE);
            }
            return next;
        }

        @Override public net.minecraft.world.level.block.DoubleBlockCombiner.NeighborCombineResult<
            ? extends net.minecraft.world.level.block.entity.ChestBlockEntity> combine(
            BlockState state, Level level, BlockPos pos, boolean ignoreBlocked
        ) {
            BlockState eff = (!allowDouble && state.hasProperty(TYPE))
                ? state.setValue(TYPE, net.minecraft.world.level.block.state.properties.ChestType.SINGLE)
                : state;
            return super.combine(eff, level, pos, ignoreBlocked);
        }

        @Override public net.minecraft.world.WorldlyContainer getContainer(
            BlockState state, net.minecraft.world.level.LevelAccessor level, BlockPos pos
        ) {
            if (!(level instanceof ServerLevel sl) || pos == null) {
                return null;
            }
            if (runtime != null) {
                net.minecraft.world.WorldlyContainer pub = Mc264Adapter.getPublishedContainer(sl, pos);
                if (pub != null) return pub;
                net.minecraft.world.WorldlyContainer port = MarrowPortWorldlyContainer.forBlock(runtime, sl, pos);
                if (port != null) return port;
            }
            return Mc264PublishedContainers.wrapAsWorldly(
                net.minecraft.world.level.block.ChestBlock.getContainer(this, state, sl, pos, true));
        }

        @Override protected int getAnalogOutputSignal(
            BlockState state, Level level, BlockPos pos, net.minecraft.core.Direction direction
        ) {
            if (dynamicAnalogOutput) {
                if (runtime == null || level == null || level.isClientSide() || pos == null) return 0;
                return Math.clamp(
                    runtime.getEmittedComparator(Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ()),
                    0, 15);
            }
            return super.getAnalogOutputSignal(state, level, pos, direction);
        }

        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY)
                ? InteractionResult.SUCCESS_SERVER
                : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m);
            clearContainerBaseState(runtime, this, l, p);
            fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowShulkerBoxBlock extends net.minecraft.world.level.block.ShulkerBoxBlock
            implements MarrowShulkerBoxRef, net.minecraft.world.WorldlyContainerHolder, EntityInsideTarget {
        private final int defId;
        private final net.minecraft.resources.Identifier textureId;
        private final HostCoreRuntime runtime;
        private volatile boolean dynamicAnalogOutput;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;

        MarrowShulkerBoxBlock(
            int defId,
            net.minecraft.resources.Identifier textureId,
            boolean hasComparator,
            BlockBehaviour.Properties props,
            HostCoreRuntime runtime
        ) {
            super(null, props);
            this.defId = defId;
            this.textureId = textureId;
            this.dynamicAnalogOutput = hasComparator;
            this.runtime = runtime;
        }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override public net.minecraft.resources.Identifier shulkerTextureId() { return textureId; }
        @Override public boolean hasDynamicAnalogOutput() { return dynamicAnalogOutput; }
        @Override public void markDynamicAnalogOutput() { this.dynamicAnalogOutput = true; }

        @Override public net.minecraft.world.WorldlyContainer getContainer(
            BlockState state, net.minecraft.world.level.LevelAccessor level, BlockPos pos
        ) {
            if (!(level instanceof ServerLevel sl) || pos == null) {
                return null;
            }
            if (runtime != null) {
                net.minecraft.world.WorldlyContainer pub = Mc264Adapter.getPublishedContainer(sl, pos);
                if (pub != null) return pub;
                net.minecraft.world.WorldlyContainer port = MarrowPortWorldlyContainer.forBlock(runtime, sl, pos);
                if (port != null) return port;
            }
            return sl.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity sbe
                ? sbe : null;
        }

        @Override protected int getAnalogOutputSignal(
            BlockState state, Level level, BlockPos pos, net.minecraft.core.Direction direction
        ) {
            if (dynamicAnalogOutput) {
                if (runtime == null || level == null || level.isClientSide() || pos == null) return 0;
                return Math.clamp(
                    runtime.getEmittedComparator(Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ()),
                    0, 15);
            }
            return super.getAnalogOutputSignal(state, level, pos, direction);
        }

        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY)
                ? InteractionResult.SUCCESS_SERVER
                : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m);
            clearContainerBaseState(runtime, this, l, p);
            fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowFallingBlock extends ColoredFallingBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final boolean hasExplicitDustColor;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        MarrowFallingBlock(int defId, int dustColorRgb, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(new ColorRGBA(dustColorRgb >= 0 ? (0xFF00_0000 | (dustColorRgb & McntDefs.BLOCK_BASE_DUST_COLOR_MAX)) : 0), props);
            this.defId = defId;
            this.hasExplicitDustColor = dustColorRgb >= 0;
            this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override public int getDustColor(BlockState s, BlockGetter l, BlockPos p) {
            return hasExplicitDustColor ? super.getDustColor(s, l, p) : s.getMapColor(l, p).col;
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowFlowerPotBlock extends net.minecraft.world.level.block.FlowerPotBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        MarrowFlowerPotBlock(int defId, Block potted, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(potted, props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowStairBlock extends StairBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        MarrowStairBlock(int defId, BlockState baseState, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(baseState, props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowSlabBlock extends SlabBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        MarrowSlabBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowWallBlock extends WallBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        MarrowWallBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowFenceBlock extends FenceBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        MarrowFenceBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowFenceGateBlock extends FenceGateBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowFenceGateBlock(int defId, WoodType woodType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(woodType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowPaneBlock extends IronBarsBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        MarrowPaneBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowDoorBlock extends DoorBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowDoorBlock(int defId, BlockSetType setType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowTrapDoorBlock extends TrapDoorBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowTrapDoorBlock(int defId, BlockSetType setType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowButtonBlock extends ButtonBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowButtonBlock(int defId, BlockSetType setType, int ticks, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, ticks, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowPressurePlateBlock extends PressurePlateBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowPressurePlateBlock(int defId, BlockSetType setType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowPillarBlock extends RotatedPillarBlock implements MarrowBlockRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        MarrowPillarBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowStandingSignBlock extends StandingSignBlock implements MarrowSignRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        final DyeColor defaultTextColor;
        private volatile Block pairedWallBlock;
        MarrowStandingSignBlock(int defId, WoodType wt, DyeColor color, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(wt, props); this.defId = defId; this.defaultTextColor = color; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        Block pairedWallBlock() { return pairedWallBlock; }
        void setPairedWallBlock(Block wall) { this.pairedWallBlock = wall; }
        @Override protected void onPlace(BlockState s, Level l, BlockPos p, BlockState old, boolean m) {
            super.onPlace(s, l, p, old, m); applyDefaultSignColor(l, p, s, old, defaultTextColor);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            applyDefaultSignColorOnPlacedBy(l, p, pl, st, defaultTextColor);
            if (!firePlaced(runtime, this, s, l, p, pl, st) && l.getBlockState(p).is(this)) {
                super.setPlacedBy(l, p, s, pl, st);
            }
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowWallSignBlock extends WallSignBlock implements MarrowSignRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        final DyeColor defaultTextColor;
        MarrowWallSignBlock(int defId, WoodType wt, DyeColor color, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(wt, props); this.defId = defId; this.defaultTextColor = color; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected void onPlace(BlockState s, Level l, BlockPos p, BlockState old, boolean m) {
            super.onPlace(s, l, p, old, m); applyDefaultSignColor(l, p, s, old, defaultTextColor);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            applyDefaultSignColorOnPlacedBy(l, p, pl, st, defaultTextColor);
            if (!firePlaced(runtime, this, s, l, p, pl, st) && l.getBlockState(p).is(this)) {
                super.setPlacedBy(l, p, s, pl, st);
            }
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowCeilingHangingSignBlock extends CeilingHangingSignBlock implements MarrowHangingSignRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        final DyeColor defaultTextColor;
        private volatile Block pairedWallBlock;
        MarrowCeilingHangingSignBlock(int defId, WoodType wt, DyeColor color, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(wt, props); this.defId = defId; this.defaultTextColor = color; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        Block pairedWallBlock() { return pairedWallBlock; }
        void setPairedWallBlock(Block wall) { this.pairedWallBlock = wall; }
        @Override protected void onPlace(BlockState s, Level l, BlockPos p, BlockState old, boolean m) {
            super.onPlace(s, l, p, old, m); applyDefaultSignColor(l, p, s, old, defaultTextColor);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            applyDefaultSignColorOnPlacedBy(l, p, pl, st, defaultTextColor);
            if (!firePlaced(runtime, this, s, l, p, pl, st) && l.getBlockState(p).is(this)) {
                super.setPlacedBy(l, p, s, pl, st);
            }
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowWallHangingSignBlock extends WallHangingSignBlock implements MarrowHangingSignRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        final DyeColor defaultTextColor;
        MarrowWallHangingSignBlock(int defId, WoodType wt, DyeColor color, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(wt, props); this.defId = defId; this.defaultTextColor = color; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected void onPlace(BlockState s, Level l, BlockPos p, BlockState old, boolean m) {
            super.onPlace(s, l, p, old, m); applyDefaultSignColor(l, p, s, old, defaultTextColor);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            applyDefaultSignColorOnPlacedBy(l, p, pl, st, defaultTextColor);
            if (!firePlaced(runtime, this, s, l, p, pl, st) && l.getBlockState(p).is(this)) {
                super.setPlacedBy(l, p, s, pl, st);
            }
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowSkullBlock extends net.minecraft.world.level.block.SkullBlock implements MarrowSkullRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private final net.minecraft.resources.Identifier noteBlockSound;
        private volatile Block pairedWallBlock;
        MarrowSkullBlock(
            int defId, net.minecraft.world.level.block.SkullBlock.Type type,
            net.minecraft.resources.Identifier noteBlockSound,
            BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(type, props);
            this.defId = defId;
            this.noteBlockSound = noteBlockSound;
            this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        net.minecraft.resources.Identifier noteBlockSound() { return noteBlockSound; }
        Block pairedWallBlock() { return pairedWallBlock; }
        void setPairedWallBlock(Block wall) { this.pairedWallBlock = wall; }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }

    static final class MarrowWallSkullBlock extends net.minecraft.world.level.block.WallSkullBlock implements MarrowSkullRef, EntityInsideTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private final net.minecraft.resources.Identifier noteBlockSound;
        MarrowWallSkullBlock(
            int defId, net.minecraft.world.level.block.SkullBlock.Type type,
            net.minecraft.resources.Identifier noteBlockSound,
            BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(type, props);
            this.defId = defId;
            this.noteBlockSound = noteBlockSound;
            this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        net.minecraft.resources.Identifier noteBlockSound() { return noteBlockSound; }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
    }
}
