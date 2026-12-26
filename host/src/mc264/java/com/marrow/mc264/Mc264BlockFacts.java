package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.BlockFactsCodec.StateEntry;
import com.marrow.hostcore.BlockFactsCodec.ToolItemEntry;
import com.marrow.hostcore.BlockFactsCodec.ToolRuleEntry;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.InfestedBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Builds {@code MBF1} block-state registry snapshots, {@code MTL1} item tool-rule tables,
 * and per-slot player mining attribute snapshots using public Minecraft {@code 26.4.1}
 * APIs and woven {@code Mc264Hooks} accessors (zero reflection).
 */
final class Mc264BlockFacts {
    private static final float[] EMPTY_BOXES = new float[0];
    private static final Property<?>[] EMPTY_PROPS = new Property<?>[0];
    private static final BlockPos PROBE_POS_ALT = new BlockPos(1, 2, 3);

    private Mc264BlockFacts() {}

    /**
     * Reusable per-thread scratch state for computing a player's effective
     * {@code MINING_EFFICIENCY} and {@code BLOCK_BREAK_SPEED} for each inventory slot
     * as if that slot's stack were held in {@link EquipmentSlot#MAINHAND}.
     */
    static final class MiningScratch {
        private final AttributeInstance effBase = new AttributeInstance(Attributes.MINING_EFFICIENCY, ignored -> {});
        private final AttributeInstance spdBase = new AttributeInstance(Attributes.BLOCK_BREAK_SPEED, ignored -> {});
        private final AttributeInstance effTmp = new AttributeInstance(Attributes.MINING_EFFICIENCY, ignored -> {});
        private final AttributeInstance spdTmp = new AttributeInstance(Attributes.BLOCK_BREAK_SPEED, ignored -> {});
        private final ArrayList<AttributeModifier> effMods = new ArrayList<>();
        private final ArrayList<AttributeModifier> spdMods = new ArrayList<>();
    }

    private static final class ProbeBlockGetter implements BlockGetter {
        boolean touched;

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            touched = true;
            return EmptyBlockGetter.INSTANCE.getBlockEntity(pos);
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            touched = true;
            return EmptyBlockGetter.INSTANCE.getBlockState(pos);
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            touched = true;
            return EmptyBlockGetter.INSTANCE.getFluidState(pos);
        }

        @Override
        public int getHeight() {
            return EmptyBlockGetter.INSTANCE.getHeight();
        }

        @Override
        public int getMinY() {
            return EmptyBlockGetter.INSTANCE.getMinY();
        }
    }

    private static final class ProbeCollisionContext implements CollisionContext {
        private final CollisionContext delegate = CollisionContext.empty();
        boolean touched;

        @Override
        public boolean isDescending() {
            touched = true;
            return delegate.isDescending();
        }

        @Override
        public boolean isAbove(VoxelShape shape, BlockPos pos, boolean defaultValue) {
            touched = true;
            return delegate.isAbove(shape, pos, defaultValue);
        }

        @Override
        public boolean isHoldingItem(Item item) {
            touched = true;
            return delegate.isHoldingItem(item);
        }

        @Override
        public boolean alwaysCollideWithFluid() {
            // LiquidBlock checks this on every fluid state; fluids are classified via BLOCK_FLUID_*.
            return delegate.alwaysCollideWithFluid();
        }

        @Override
        public boolean canStandOnFluid(FluidState fluidStateAbove, FluidState fluid) {
            return delegate.canStandOnFluid(fluidStateAbove, fluid);
        }

        @Override
        public VoxelShape getCollisionShape(BlockState state, CollisionGetter collisionGetter, BlockPos pos) {
            touched = true;
            return delegate.getCollisionShape(state, collisionGetter, pos);
        }

        @Override
        public boolean isPlacement() {
            touched = true;
            return delegate.isPlacement();
        }
    }

    private static boolean safeFluidTag(FluidState fs, TagKey<Fluid> tag) {
        try {
            return fs.is(tag);
        } catch (IllegalStateException unbound) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean isTaggedWater(FluidState fs) {
        return safeFluidTag(fs, FluidTags.WATER);
    }

    @SuppressWarnings("deprecation")
    private static boolean isTaggedLava(FluidState fs) {
        return safeFluidTag(fs, FluidTags.LAVA);
    }

    private static <T extends Comparable<T>> String propValueName(BlockState state, Property<T> prop) {
        return prop.getName(state.getValue(prop));
    }

    private static float[] shapeToBoxes(VoxelShape shape, IdentityHashMap<VoxelShape, float[]> cache) {
        if (shape == null || shape.isEmpty()) {
            return EMPTY_BOXES;
        }
        float[] cached = cache.get(shape);
        if (cached != null) {
            return cached;
        }
        List<AABB> aabbs = shape.toAabbs();
        if (aabbs == null || aabbs.isEmpty()) {
            cache.put(shape, EMPTY_BOXES);
            return EMPTY_BOXES;
        }
        float[] out = new float[aabbs.size() * 6];
        int p = 0;
        for (int i = 0; i < aabbs.size(); i++) {
            AABB b = aabbs.get(i);
            out[p++] = (float) b.minX;
            out[p++] = (float) b.minY;
            out[p++] = (float) b.minZ;
            out[p++] = (float) b.maxX;
            out[p++] = (float) b.maxY;
            out[p++] = (float) b.maxZ;
        }
        cache.put(shape, out);
        return out;
    }

    /** Formats a {@link BlockState} as {@code ns:path} or {@code ns:path[k=v,...]} sorted by property name. */
    static String formatStateName(String baseName, BlockState state, Property<?>[] sortedProps, StringBuilder sb) {
        if (sortedProps.length == 0) {
            return baseName;
        }
        sb.setLength(0);
        sb.append(baseName).append('[');
        for (int i = 0; i < sortedProps.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            Property<?> prop = sortedProps[i];
            sb.append(prop.getName()).append('=').append(propValueName(state, prop));
        }
        sb.append(']');
        return sb.toString();
    }

    /**
     * Same answer as {@link Block#isExceptionForConnection} without its {@code #minecraft:shulker_boxes} lookup.
     * A dedicated server builds the block facts before tags are bound, and the lookup throws there.
     */
    static boolean isExceptionForConnection(Block block) {
        return block instanceof LeavesBlock
            || block instanceof ShulkerBoxBlock
            || block == Blocks.BARRIER
            || block == Blocks.CARVED_PUMPKIN
            || block == Blocks.JACK_O_LANTERN
            || block == Blocks.MELON
            || block == Blocks.PUMPKIN;
    }

    /**
     * Returns {@code true} when {@code block} is a door, trapdoor, or fence gate that opens by hand:
     * a {@link DoorBlock} or {@link TrapDoorBlock} whose {@code BlockSetType.canOpenByHand()} is
     * {@code true}, or any {@link FenceGateBlock}. Reads {@code TrapDoorBlock.getType()} through
     * {@link TrapDoorAccess} with zero reflection and without requiring bound tags.
     */
    static boolean opensByHand(Block block) {
        if (block instanceof DoorBlock door) {
            return door.type().canOpenByHand();
        }
        if (block instanceof TrapDoorBlock) {
            return block instanceof TrapDoorAccess td && td.marrow$getType().canOpenByHand();
        }
        return block instanceof FenceGateBlock;
    }

    /** Builds an {@code MBF1} v1 snapshot covering all entries of {@link Block#BLOCK_STATE_REGISTRY}. */
    static byte[] buildMbf1(Map<Integer, Block> registeredBlocksByDefId, boolean fluidTagsBound) {
        int stateCount = Block.BLOCK_STATE_REGISTRY.size();
        int blockCount = BuiltInRegistries.BLOCK.size();
        if (stateCount <= 0 || blockCount <= 0) {
            return null;
        }
        List<StateEntry> entries = new ArrayList<>(stateCount);
        IdentityHashMap<Block, String> baseNames = new IdentityHashMap<>(blockCount);
        IdentityHashMap<Block, Integer> blockIds = new IdentityHashMap<>(blockCount);
        IdentityHashMap<Block, Property<?>[]> sortedPropsByBlock = new IdentityHashMap<>(blockCount);
        IdentityHashMap<VoxelShape, float[]> shapeCache = new IdentityHashMap<>(512);
        ProbeBlockGetter probeGetter = new ProbeBlockGetter();
        ProbeCollisionContext probeCtx = new ProbeCollisionContext();
        StringBuilder sb = new StringBuilder(128);

        for (int i = 0; i < stateCount; i++) {
            BlockState state = Block.BLOCK_STATE_REGISTRY.byId(i);
            if (state == null) {
                entries.add(null);
                continue;
            }
            Block block = state.getBlock();
            String baseName = baseNames.get(block);
            if (baseName == null) {
                Identifier key = BuiltInRegistries.BLOCK.getKey(block);
                baseName = key != null ? key.toString() : "";
                baseNames.put(block, baseName);
            }
            Integer bidObj = blockIds.get(block);
            int blockId;
            if (bidObj == null) {
                blockId = BuiltInRegistries.BLOCK.getId(block);
                blockIds.put(block, Integer.valueOf(blockId));
            } else {
                blockId = bidObj.intValue();
            }
            Property<?>[] sortedProps = sortedPropsByBlock.get(block);
            if (sortedProps == null) {
                Collection<Property<?>> props = state.getProperties();
                if (props.isEmpty()) {
                    sortedProps = EMPTY_PROPS;
                } else {
                    sortedProps = props.toArray(new Property<?>[0]);
                    Arrays.sort(sortedProps, Comparator.comparing(Property::getName));
                }
                sortedPropsByBlock.put(block, sortedProps);
            }

            int flags = BlockFactsCodec.BLOCK_KNOWN;
            FluidState fs = state.getFluidState();
            if (fs != null && !fs.isEmpty()) {
                flags |= BlockFactsCodec.BLOCK_FLUID_ANY;
                if (fs.is(Fluids.WATER) || (fluidTagsBound && isTaggedWater(fs))) {
                    flags |= BlockFactsCodec.BLOCK_FLUID_WATER;
                }
                if (fs.is(Fluids.LAVA) || (fluidTagsBound && isTaggedLava(fs))) {
                    flags |= BlockFactsCodec.BLOCK_FLUID_LAVA;
                }
                if (fs.isSource()) {
                    flags |= BlockFactsCodec.BLOCK_FLUID_SOURCE;
                }
            }
            if (state.canBeReplaced()) {
                flags |= BlockFactsCodec.BLOCK_REPLACEABLE;
            }
            if (block instanceof FallingBlock) {
                flags |= BlockFactsCodec.BLOCK_FALLS;
            }
            if (state.hasBlockEntity()) {
                flags |= BlockFactsCodec.BLOCK_ENTITY;
            }
            if (state.requiresCorrectToolForDrops()) {
                flags |= BlockFactsCodec.BLOCK_NEEDS_TOOL;
            }
            if (block instanceof InfestedBlock) {
                flags |= BlockFactsCodec.BLOCK_INFESTED;
            }
            if (block instanceof CropBlock || Mc264CraftBlockOps.isMarrowCrop(block)) {
                flags |= BlockFactsCodec.BLOCK_CROP;
            }
            if (block instanceof BonemealableBlock) {
                flags |= BlockFactsCodec.BLOCK_BONEMEALABLE;
            }
            if (state.canOcclude()) {
                flags |= BlockFactsCodec.BLOCK_OCCLUDES;
            }
            if (state.isSolidRender()) {
                flags |= BlockFactsCodec.BLOCK_SOLID_RENDER;
            }
            if (state.isAir()) {
                flags |= BlockFactsCodec.BLOCK_AIR;
            }
            if (isExceptionForConnection(block)) {
                flags |= BlockFactsCodec.BLOCK_CONNECT_EXCEPTION;
            }
            if (opensByHand(block)) {
                flags |= BlockFactsCodec.BLOCK_OPENS_BY_HAND;
            }
            try {
                if (state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, net.minecraft.core.Direction.DOWN)) flags |= BlockFactsCodec.BLOCK_STURDY_DOWN;
                if (state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, net.minecraft.core.Direction.UP)) flags |= BlockFactsCodec.BLOCK_STURDY_UP;
                if (state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, net.minecraft.core.Direction.NORTH)) flags |= BlockFactsCodec.BLOCK_STURDY_NORTH;
                if (state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, net.minecraft.core.Direction.SOUTH)) flags |= BlockFactsCodec.BLOCK_STURDY_SOUTH;
                if (state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, net.minecraft.core.Direction.WEST)) flags |= BlockFactsCodec.BLOCK_STURDY_WEST;
                if (state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, net.minecraft.core.Direction.EAST)) flags |= BlockFactsCodec.BLOCK_STURDY_EAST;
                if (state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, net.minecraft.core.Direction.DOWN, net.minecraft.world.level.block.SupportType.CENTER)) flags |= BlockFactsCodec.BLOCK_SUPPORT_CENTER_DOWN;
                if (state.isFaceSturdy(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, net.minecraft.core.Direction.UP, net.minecraft.world.level.block.SupportType.CENTER)) flags |= BlockFactsCodec.BLOCK_SUPPORT_CENTER_UP;
            } catch (RuntimeException ignored) {
                // Context-dependent support shape; leave static sturdy bits clear.
            }

            float hardness = state.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (!Float.isFinite(hardness)) {
                hardness = -1.0f;
            }

            boolean varies = block.hasDynamicShape() || state.hasOffsetFunction();
            probeGetter.touched = false;
            probeCtx.touched = false;
            float[] boxes = EMPTY_BOXES;
            VoxelShape shape = null;
            try {
                shape = state.getCollisionShape(probeGetter, BlockPos.ZERO, probeCtx);
                if (probeGetter.touched || probeCtx.touched) {
                    varies = true;
                }
                boxes = shapeToBoxes(shape, shapeCache);
                if (!varies) {
                    VoxelShape alt = state.getCollisionShape(probeGetter, PROBE_POS_ALT, probeCtx);
                    if (probeGetter.touched || probeCtx.touched) {
                        varies = true;
                    } else if (alt != shape) {
                        float[] altBoxes = shapeToBoxes(alt, shapeCache);
                        if (!Arrays.equals(boxes, altBoxes)) {
                            varies = true;
                        }
                    }
                }
            } catch (RuntimeException ex) {
                varies = true;
                boxes = EMPTY_BOXES;
            }

            probeGetter.touched = false;
            probeCtx.touched = false;
            float[] outlineBoxes = EMPTY_BOXES;
            try {
                VoxelShape outline = state.getShape(probeGetter, BlockPos.ZERO, probeCtx);
                if (probeGetter.touched || probeCtx.touched) {
                    varies = true;
                }
                if (outline != null && Block.isShapeFullBlock(outline)) {
                    flags |= BlockFactsCodec.BLOCK_FULL_CUBE;
                }
                outlineBoxes = shapeToBoxes(outline, shapeCache);
                if (!varies) {
                    VoxelShape altOutline = state.getShape(probeGetter, PROBE_POS_ALT, probeCtx);
                    if (probeGetter.touched || probeCtx.touched) {
                        varies = true;
                    } else if (altOutline != outline) {
                        float[] altBoxes = shapeToBoxes(altOutline, shapeCache);
                        if (!Arrays.equals(outlineBoxes, altBoxes)) {
                            varies = true;
                        }
                    }
                }
            } catch (RuntimeException ex) {
                varies = true;
                outlineBoxes = EMPTY_BOXES;
            }
            try {
                VoxelShape vis = state.getVisualShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, CollisionContext.empty());
                if (vis == null || vis.isEmpty()) {
                    flags |= BlockFactsCodec.BLOCK_VISUAL_EMPTY;
                } else if (vis != shape) {
                    float[] visBoxes = shapeToBoxes(vis, shapeCache);
                    if (!Arrays.equals(visBoxes, boxes) && Arrays.equals(visBoxes, outlineBoxes)) {
                        flags |= BlockFactsCodec.BLOCK_VISUAL_OUTLINE;
                    }
                }
            } catch (RuntimeException ignored) {
                // Context-dependent visual shape; fall back to collision shape.
            }
            if (varies) {
                flags |= BlockFactsCodec.BLOCK_SHAPE_VARIES;
            }

            String name = baseName.isEmpty() ? "" : formatStateName(baseName, state, sortedProps, sb);
            boolean isDefault = state == block.defaultBlockState();
            entries.add(new StateEntry(flags, hardness, blockId, boxes, outlineBoxes, name, isDefault));
        }

        Map<Integer, Integer> modMap = new HashMap<>();
        if (registeredBlocksByDefId != null && !registeredBlocksByDefId.isEmpty()) {
            for (Map.Entry<Integer, Block> me : registeredBlocksByDefId.entrySet()) {
                Block b = me.getValue();
                if (b == null || me.getKey() == null) {
                    continue;
                }
                int sid = Block.getId(b.defaultBlockState());
                if (sid >= 0 && sid < stateCount) {
                    modMap.put(me.getKey(), Integer.valueOf(sid));
                }
            }
        }
        return BlockFactsCodec.encodeMbf1(blockCount, entries, modMap);
    }

    /**
     * Builds an {@code MTL1} v1 snapshot of every registered item's default
     * {@link DataComponents#TOOL} rules once item components and block tags are bound.
     *
     * @return encoded {@code MTL1} bytes, or {@code null} if components or block tags are not bound yet
     */
    static byte[] buildMtl1() {
        int blockCount = BuiltInRegistries.BLOCK.size();
        if (blockCount <= 0 || BuiltInRegistries.BLOCK.getTags().findAny().isEmpty()) {
            return null;
        }
        int words = (int) (((long) blockCount + 63L) / 64L);
        IdentityHashMap<HolderSet<Block>, long[]> setCache = new IdentityHashMap<>(64);
        List<ToolItemEntry> items = new ArrayList<>(64);
        boolean[] anyBound = new boolean[1];

        BuiltInRegistries.ITEM.listElements().forEach(ref -> {
            if (!ref.isBound() || !ref.areComponentsBound()) {
                return;
            }
            anyBound[0] = true;
            Tool tool = ref.components().get(DataComponents.TOOL);
            if (tool == null) {
                return;
            }
            Identifier id = ref.key().identifier();
            long itemHash = Xxh64.hash(id.toString());
            if (itemHash == 0L) {
                return;
            }
            List<Tool.Rule> rawRules = tool.rules();
            List<ToolRuleEntry> rules = new ArrayList<>(rawRules.size());
            for (int i = 0; i < rawRules.size(); i++) {
                Tool.Rule r = rawRules.get(i);
                if (r == null) {
                    continue;
                }
                boolean hasSpeed = r.speed().isPresent();
                boolean hasCorrect = r.correctForDrops().isPresent();
                if (!hasSpeed && !hasCorrect) {
                    continue;
                }
                HolderSet<Block> hs = r.blocks();
                long[] bits = setCache.get(hs);
                if (bits == null) {
                    bits = new long[words];
                    int sz = hs.size();
                    for (int bi = 0; bi < sz; bi++) {
                        Holder<Block> bh = hs.get(bi);
                        if (bh != null && bh.isBound()) {
                            int bid = BuiltInRegistries.BLOCK.getId(bh.value());
                            if (bid >= 0 && bid < blockCount) {
                                bits[bid >>> 6] |= 1L << (bid & 63);
                            }
                        }
                    }
                    setCache.put(hs, bits);
                }
                rules.add(new ToolRuleEntry(
                    bits,
                    hasSpeed,
                    hasSpeed ? r.speed().get().floatValue() : 0.0f,
                    hasCorrect,
                    hasCorrect && r.correctForDrops().get().booleanValue()
                ));
            }
            items.add(new ToolItemEntry(
                itemHash,
                tool.defaultMiningSpeed(),
                tool.canDestroyBlocksInCreative(),
                rules
            ));
        });

        if (!anyBound[0]) {
            return null;
        }
        return BlockFactsCodec.encodeMtl1(blockCount, items);
    }

    /**
     * Encodes one {@code MEM1} player-mining entry for {@code player} at {@code buf[off..]}.
     *
     * @return bytes written, or {@code 0} if {@code buf} lacks space for the header
     */
    static int encodePlayerMiningEntry(Player player, long entityId, MiningScratch sc, byte[] buf, int off) {
        if (player == null || buf == null || off < 0
            || buf.length - off < PlayerInvSync.PLAYER_MINING_ENTRY_HEADER_BYTES) {
            return 0;
        }
        AttributeInstance liveEff = player.getAttribute(Attributes.MINING_EFFICIENCY);
        AttributeInstance liveSpd = player.getAttribute(Attributes.BLOCK_BREAK_SPEED);
        if (liveEff != null) {
            sc.effBase.replaceFrom(liveEff);
        } else {
            sc.effBase.removeModifiers();
            sc.effBase.setBaseValue(0.0);
        }
        if (liveSpd != null) {
            sc.spdBase.replaceFrom(liveSpd);
        } else {
            sc.spdBase.removeModifiers();
            sc.spdBase.setBaseValue(1.0);
        }

        ItemStack mainHand = player.getMainHandItem();
        if (mainHand != null && !mainHand.isEmpty()) {
            mainHand.forEachModifier(EquipmentSlot.MAINHAND, (Holder<Attribute> attr, AttributeModifier mod) -> {
                if (attr.equals(Attributes.MINING_EFFICIENCY)) {
                    sc.effBase.removeModifier(mod.id());
                } else if (attr.equals(Attributes.BLOCK_BREAK_SPEED)) {
                    sc.spdBase.removeModifier(mod.id());
                }
            });
        }
        float baseEff = sanitizeFinite((float) sc.effBase.getValue(), 0.0f);
        float baseSpd = sanitizeFinite((float) sc.spdBase.getValue(), 1.0f);
        float heldEff = liveEff != null ? sanitizeFinite((float) liveEff.getValue(), baseEff) : baseEff;
        float heldSpd = liveSpd != null ? sanitizeFinite((float) liveSpd.getValue(), baseSpd) : baseSpd;

        Inventory inv = player.getInventory();
        int invSize = inv != null ? Math.min(PlayerInvSync.PLAYER_INV_SLOTS, inv.getContainerSize()) : 0;
        int selected = inv != null ? inv.getSelectedSlot() : -1;
        AbstractContainerMenu menu = player.containerMenu;
        int cur = off + PlayerInvSync.PLAYER_MINING_ENTRY_HEADER_BYTES;
        int ovCount = 0;

        for (int s = 0; s < PlayerInvSync.PLAYER_TOTAL_SLOTS; s++) {
            ItemStack st;
            if (s < PlayerInvSync.PLAYER_INV_SLOTS) {
                st = s < invSize ? inv.getItem(s) : ItemStack.EMPTY;
            } else {
                st = menu != null ? menu.getCarried() : ItemStack.EMPTY;
            }
            if (st == null || st.isEmpty()) {
                continue;
            }
            float slotEff = baseEff;
            float slotSpd = baseSpd;
            if (s == selected && st == mainHand) {
                slotEff = heldEff;
                slotSpd = heldSpd;
            } else {
                sc.effMods.clear();
                sc.spdMods.clear();
                st.forEachModifier(EquipmentSlot.MAINHAND, (Holder<Attribute> attr, AttributeModifier mod) -> {
                    if (attr.equals(Attributes.MINING_EFFICIENCY)) {
                        sc.effMods.add(mod);
                    } else if (attr.equals(Attributes.BLOCK_BREAK_SPEED)) {
                        sc.spdMods.add(mod);
                    }
                });
                if (!sc.effMods.isEmpty()) {
                    sc.effTmp.replaceFrom(sc.effBase);
                    for (int m = 0; m < sc.effMods.size(); m++) {
                        sc.effTmp.addOrUpdateTransientModifier(sc.effMods.get(m));
                    }
                    slotEff = sanitizeFinite((float) sc.effTmp.getValue(), baseEff);
                }
                if (!sc.spdMods.isEmpty()) {
                    sc.spdTmp.replaceFrom(sc.spdBase);
                    for (int m = 0; m < sc.spdMods.size(); m++) {
                        sc.spdTmp.addOrUpdateTransientModifier(sc.spdMods.get(m));
                    }
                    slotSpd = sanitizeFinite((float) sc.spdTmp.getValue(), baseSpd);
                }
            }
            if (slotEff != baseEff || slotSpd != baseSpd) {
                if (buf.length - cur < PlayerInvSync.PLAYER_MINING_SLOT_BYTES) {
                    break;
                }
                int w = PlayerInvSync.encodePlayerMiningSlot(buf, cur, s, slotEff, slotSpd);
                if (w > 0) {
                    cur += w;
                    ovCount++;
                }
            }
        }
        sc.effMods.clear();
        sc.spdMods.clear();
        if (PlayerInvSync.encodePlayerMiningEntryHeader(buf, off, entityId, baseEff, baseSpd, ovCount) == 0) {
            return 0;
        }
        return cur - off;
    }

    private static float sanitizeFinite(float v, float fallback) {
        return Float.isFinite(v) ? v : fallback;
    }
}