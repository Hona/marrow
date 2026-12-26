package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntDefs;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderSet;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.dispenser.BlockSource;
import net.minecraft.core.dispenser.DispenseBehavior;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.Tool;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealSource;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.DropperBlock;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.PushReaction;

/**
 * Server-safe helpers and {@link com.marrow.hostcore.Mc264Hooks} callbacks for Pillar E PR 3:
 * {@code HC_MATCH_CRAFTING}, {@code HC_APPLY_BONEMEAL}, {@code HC_SET_BLOCK_MINING},
 * {@code MBLX} block-extras properties/flammability/campfire smoke, sign {@link BlockEntityType#isValid},
 * {@link DispenserBlock} target interception, and {@link MarrowBlock} runtime mining overrides.
 */
public final class Mc264CraftBlockOps {
    static final int MAX_CUSTOM_RECIPE_HASHES = HostCallCodec.MATCH_CRAFTING_MAX_CUSTOM_RECIPES;
    static final String DIAG_CUSTOM_RECIPE_CAP = "MATCH_CRAFT_CUSTOM_CAP";
    private static final ConcurrentHashMap<Block, Integer> FIRE_ODDS = new ConcurrentHashMap<>();
    private static final Set<Block> CAMPFIRE_SMOKE_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Set<Block> CROP_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Set<Block> EXPLOSION_IMMUNE_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static volatile boolean hasExplosionImmuneBlocks;
    private static final Set<Block> DISPENSER_TARGET_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final ConcurrentHashMap<Block, Long> BLOCK_HASHES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Block, String> BLOCK_DESC_KEYS = new ConcurrentHashMap<>();

    private Mc264CraftBlockOps() {}

    /** Returns {@code true} when {@code block} was registered with {@link McntDefs#BLK_CROP}. */
    static boolean isMarrowCrop(Block block) {
        if (block == null) return false;
        if (block instanceof MarrowBlock mb && mb.isCropFlag()) return true;
        return !CROP_BLOCKS.isEmpty() && CROP_BLOCKS.contains(block);
    }

    /** Returns the {@code IntegerProperty} named {@code "age"} on {@code state}, or {@code null}. */
    static net.minecraft.world.level.block.state.properties.IntegerProperty findAgeProperty(BlockState state) {
        if (state == null) return null;
        for (net.minecraft.world.level.block.state.properties.Property<?> p : state.getProperties()) {
            if ("age".equals(p.getName())
                && p instanceof net.minecraft.world.level.block.state.properties.IntegerProperty ip) {
                return ip;
            }
        }
        return null;
    }

    /** Returns {@code true} when {@code block} was registered with {@link McntDefs#BLK_EXPLOSION_IMMUNE}. */
    static boolean isExplosionImmune(Block block) {
        if (block == null) return false;
        if (block instanceof MarrowBlock mb && mb.isExplosionImmuneFlag()) return true;
        return hasExplosionImmuneBlocks && EXPLOSION_IMMUNE_BLOCKS.contains(block);
    }

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_MATCH_CRAFTING -> hcMatchCrafting(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_APPLY_BONEMEAL -> hcApplyBonemeal(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_SET_BLOCK_MINING -> hcSetBlockMining(ad, in, inLen, out, outCap);
            default -> Mc264BlockExtras.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    /**
     * Applies {@code MBLX} properties (push reaction, offset, random ticks, bounce restitution,
     * description override) to {@code props}. Marks {@link BlockBehaviour.Properties#dynamicShape()}
     * when {@code offsetType} is {@code XZ} or {@code XYZ} and {@code canCollide} is {@code true},
     * as required by Minecraft 26.4.1 {@code BlockStateBase.Cache} during {@code initCache()}.
     */
    static void applyBlockExtrasProperties(
        McntDefs.BlockExtras ex,
        BlockBehaviour.Properties props,
        boolean canCollide
    ) {
        if (ex == null || ex.isNone()) return;
        switch (ex.pushReaction()) {
            case McntDefs.PUSH_PULL -> props.pushReaction(PushReaction.PUSH_PULL);
            case McntDefs.PUSH_POPPED -> props.pushReaction(PushReaction.POPPED);
            case McntDefs.PUSH_IMMOVEABLE -> props.pushReaction(PushReaction.IMMOVEABLE);
            case McntDefs.PUSH_IGNORE_ENTITY -> props.pushReaction(PushReaction.IGNORE_ENTITY);
            case McntDefs.PUSH_ONLY -> props.pushReaction(PushReaction.PUSH);
            default -> {}
        }
        switch (ex.offsetType()) {
            case McntDefs.OFFSET_XZ -> {
                props.offsetType(BlockBehaviour.OffsetType.XZ);
                if (canCollide) props.dynamicShape();
            }
            case McntDefs.OFFSET_XYZ -> {
                props.offsetType(BlockBehaviour.OffsetType.XYZ);
                if (canCollide) props.dynamicShape();
            }
            default -> {}
        }
        if (ex.hasFlag(McntDefs.MBLX_RANDOM_TICKS)) {
            props.randomTicks();
        }
        if (ex.hasFlag(McntDefs.MBLX_IGNITED_BY_LAVA)) {
            props.ignitedByLava();
        }
        if (ex.hasFlag(McntDefs.MBLX_INSTRUMENT_BASS)) {
            props.instrument(net.minecraft.world.level.block.state.properties.NoteBlockInstrument.BASS);
        }
        if (ex.hasFlag(McntDefs.MBLX_FORCE_SOLID_ON)) {
            props.forceSolidOn();
        }
        if (ex.hasFlag(McntDefs.MBLX_NO_LOOT_TABLE)) {
            props.noLootTable();
        }
        if (ex.hasFlag(McntDefs.MBLX_NO_MOB_SPAWN)) {
            props.isValidSpawn((s, w, p, t) -> false);
        }
        if (ex.hasFlag(McntDefs.MBLX_DYNAMIC_SHAPE)) {
            props.dynamicShape();
        }

        if (ex.hasFlag(McntDefs.MBLX_LIGHT_FROM_PROP)) {
            props.lightLevel(state -> {
                if (state.hasProperty(BlockStateProperties.LIT)
                    && !Boolean.TRUE.equals(state.getValue(BlockStateProperties.LIT))) {
                    return 0;
                }
                net.minecraft.world.level.block.state.properties.IntegerProperty levelProp = null;
                for (net.minecraft.world.level.block.state.properties.Property<?> prop : state.getProperties()) {
                    if (prop instanceof net.minecraft.world.level.block.state.properties.IntegerProperty ip) {
                        if ("light".equals(prop.getName())) {
                            return Math.clamp(state.getValue(ip).intValue(), 0, 15);
                        }
                        if ("level".equals(prop.getName())) {
                            levelProp = ip;
                        }
                    }
                }
                return levelProp != null ? Math.clamp(state.getValue(levelProp).intValue(), 0, 15) : 0;
            });
        }
        if (ex.bounceLiving() > 0.0f) {
            props.bounceRestitution(ex.bounceLiving());
        }
        if (!ex.descKey().isEmpty()) {
            props.overrideDescription(ex.descKey());
        }
    }

    /** Returns the explicit {@code MBLX} {@code desc_key} registered for {@code blk}, or {@code ""} when unset. */
    static String blockDescKey(Block blk) {
        if (blk == null) return "";
        String key = BLOCK_DESC_KEYS.get(blk);
        return key != null ? key : "";
    }

    /** Registers {@code FireBlock} ignite/burn odds for a block (shared with {@link Mc264Fluids}). */
    static void registerFireOdds(Block blk, int ignite, int burn) {
        if (blk == null) return;
        FIRE_ODDS.put(blk, (ignite & 0xFFFF) | ((burn & 0xFFFF) << 16));
    }

    /** Records per-block flammability, campfire smoke, and dispenser-target metadata for fast hook lookup. */
    static void registerBlockMetadata(Block blk, long blockHash, McntDefs.BlockDef bd) {
        if (blk == null || bd == null) return;
        BLOCK_HASHES.put(blk, blockHash);
        if ((bd.flags() & McntDefs.BLK_DISPENSER_TARGET) != 0) {
            DISPENSER_TARGET_BLOCKS.add(blk);
        } else {
            DISPENSER_TARGET_BLOCKS.remove(blk);
        }
        McntDefs.BlockExtras ex = bd.extras();
        if (ex != null) {
            Mc264BlockExtras.registerBlockFlags(blk, ex);
            Mc264IndustryOps.registerBlockFlagsHi(blk, ex);
        }
        if (ex != null && (ex.fireIgnite() > 0 || ex.fireBurn() > 0)) {
            registerFireOdds(blk, ex.fireIgnite(), ex.fireBurn());
        } else {
            FIRE_ODDS.remove(blk);
        }
        if (ex != null && ex.hasFlag(McntDefs.MBLX_CAMPFIRE_SIGNAL_SMOKE)) {
            CAMPFIRE_SMOKE_BLOCKS.add(blk);
        } else {
            CAMPFIRE_SMOKE_BLOCKS.remove(blk);
        }
        if ((bd.flags() & McntDefs.BLK_CROP) != 0) {
            CROP_BLOCKS.add(blk);
        } else {
            CROP_BLOCKS.remove(blk);
        }
        if ((bd.flags() & McntDefs.BLK_EXPLOSION_IMMUNE) != 0) {
            EXPLOSION_IMMUNE_BLOCKS.add(blk);
            hasExplosionImmuneBlocks = true;
        } else {
            EXPLOSION_IMMUNE_BLOCKS.remove(blk);
            hasExplosionImmuneBlocks = !EXPLOSION_IMMUNE_BLOCKS.isEmpty();
        }
        if (ex != null && !ex.descKey().isEmpty()) {
            BLOCK_DESC_KEYS.put(blk, ex.descKey());
        } else {
            BLOCK_DESC_KEYS.remove(blk);
        }
    }

    /** Hooked at {@code BlockEntityType.isValid(BlockState)} tail so Marrow signs reuse vanilla sign BEs and renderers. */
    public static boolean filterBlockEntityValid(boolean orig, BlockEntityType<?> self, BlockState state) {
        if (orig || self == null || state == null) return orig;
        Block b = state.getBlock();
        if (self == BlockEntityTypes.SIGN) {
            return b instanceof MarrowBlockBases.MarrowSignRef;
        }
        if (self == BlockEntityTypes.HANGING_SIGN) {
            return b instanceof MarrowBlockBases.MarrowHangingSignRef;
        }
        if (self == BlockEntityTypes.SKULL) {
            return b instanceof MarrowBlockBases.MarrowSkullRef;
        }
        if (self == BlockEntityTypes.CHEST) {
            return b instanceof MarrowBlockBases.MarrowChestRef;
        }
        if (self == BlockEntityTypes.SHULKER_BOX) {
            return b instanceof MarrowBlockBases.MarrowShulkerBoxRef;
        }
        return false;
    }

    /** Hooked at {@code FireBlock.getIgniteOdds(BlockState)} tail. */
    public static int filterFireIgniteOdds(int orig, BlockState state) {
        if (orig > 0 || FIRE_ODDS.isEmpty() || state == null) return orig;
        if (Boolean.TRUE.equals(state.getValueOrElse(BlockStateProperties.WATERLOGGED, Boolean.FALSE))) return 0;
        Integer packed = FIRE_ODDS.get(state.getBlock());
        return packed != null ? (packed & 0xFFFF) : orig;
    }

    /** Hooked at {@code FireBlock.getBurnOdds(BlockState)} tail. */
    public static int filterFireBurnOdds(int orig, BlockState state) {
        if (orig > 0 || FIRE_ODDS.isEmpty() || state == null) return orig;
        if (Boolean.TRUE.equals(state.getValueOrElse(BlockStateProperties.WATERLOGGED, Boolean.FALSE))) return 0;
        Integer packed = FIRE_ODDS.get(state.getBlock());
        return packed != null ? ((packed >>> 16) & 0xFFFF) : orig;
    }

    /** Hooked at {@code CampfireBlock.isSmokeSource(BlockState)} tail. */
    public static boolean filterCampfireSmokeSource(boolean orig, BlockState state) {
        if (orig || CAMPFIRE_SMOKE_BLOCKS.isEmpty() || state == null) return orig;
        return CAMPFIRE_SMOKE_BLOCKS.contains(state.getBlock());
    }

    /**
     * Redirects {@code DispenseBehavior.dispense} inside {@code DispenserBlock.dispenseFrom}.
     * Avoids double-rolling {@code getRandomSlot} when a mod does not cancel, and ignores {@link DropperBlock}.
     */
    public static ItemStack onDispenseBehavior(
        Iterable<DispenseBehavior> behaviors,
        BlockSource source,
        ItemStack stack
    ) {
        if (!DISPENSER_TARGET_BLOCKS.isEmpty() && source != null && stack != null && !stack.isEmpty()) {
            BlockState dispState = source.state();
            if (dispState != null && !(dispState.getBlock() instanceof DropperBlock)
                && dispState.hasProperty(DispenserBlock.FACING)) {
                ServerLevel level = source.level();
                BlockPos dispPos = source.pos();
                Direction facing = dispState.getValue(DispenserBlock.FACING);
                BlockPos targetPos = dispPos.relative(facing);
                if (level != null && level.isInWorldBounds(targetPos)
                    && level.hasChunk(targetPos.getX() >> 4, targetPos.getZ() >> 4)) {
                    BlockState targetState = level.getBlockState(targetPos);
                    Block targetBlk = targetState.getBlock();
                    if (DISPENSER_TARGET_BLOCKS.contains(targetBlk)
                        && targetBlk instanceof MarrowBlockBases.MarrowBlockRef ref) {
                        Mc264Adapter ad = Mc264Adapter.activeAdapter();
                        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
                        if (rt != null && rt.hasActiveExtHooks() && !rt.isInNativeDispatch() && !rt.isInHostCall()) {
                            int slot = 0;
                            DispenserBlockEntity be = source.blockEntity();
                            if (be != null) {
                                int sz = be.getContainerSize();
                                for (int i = 0; i < sz; i++) {
                                    if (be.getItem(i) == stack) {
                                        slot = i;
                                        break;
                                    }
                                }
                            }
                            long itemHash = Mc264PortBeOps.itemHashOf(stack.getItem());
                            int metaId = stack.getComponentsPatch().isEmpty()
                                ? ComponentInternBridge.META_ID_EMPTY
                                : ad.internItemStackMeta(stack);
                            if (itemHash != 0L && metaId != ComponentInternBridge.META_ID_INVALID) {
                                Long bh = BLOCK_HASHES.get(targetBlk);
                                HostCallCodec.BlockEventReply rep = rt.invokeBlockEvent(
                                    HostCallCodec.BEV_DISPENSE,
                                    facing.get3DDataValue(),
                                    slot,
                                    0,
                                    0,
                                    Mc264Adapter.dimensionId(level),
                                    targetPos.getX(), targetPos.getY(), targetPos.getZ(),
                                    dispPos.getX(), dispPos.getY(), dispPos.getZ(),
                                    ref.defId(),
                                    Block.getId(targetState),
                                    bh != null ? bh : 0L,
                                    0L,
                                    itemHash,
                                    stack.getCount(),
                                    metaId
                                );
                                if (rep.cancelled()) {
                                    if (rep.damage() > 0 && stack.isDamageableItem()) {
                                        stack.hurtAndBreak(rep.damage(), level, null, broken -> {});
                                    }
                                    if (rep.shrink() > 0 && !stack.isEmpty()) {
                                        stack.shrink(Math.min(rep.shrink(), stack.getCount()));
                                    }
                                    if (!rep.silent()) {
                                        level.levelEvent(1000, dispPos, 0);
                                        DispenseBehavior.playDefaultAnimation(source, facing);
                                    }
                                    return stack;
                                }
                            }
                        }
                    }
                }
            }
        }
        int dispSlot = 0;
        if (source != null && stack != null) {
            DispenserBlockEntity be = source.blockEntity();
            if (be != null) {
                int sz = be.getContainerSize();
                for (int i = 0; i < sz; i++) {
                    if (be.getItem(i) == stack) {
                        dispSlot = i;
                        break;
                    }
                }
            }
        }
        return Mc264Attributes.onDispense(behaviors, source, stack, dispSlot);
    }

    /** Packs {@code BEV_FLAG_*} bits for an {@link Entity}. */
    static int entityFlags(Entity e) {
        if (e == null) return 0;
        int f = 0;
        if (e.isShiftKeyDown()) f |= HostCallCodec.BEV_FLAG_SNEAKING;
        if (e.fireImmune()) f |= HostCallCodec.BEV_FLAG_FIRE_IMMUNE;
        if (e instanceof LivingEntity) f |= HostCallCodec.BEV_FLAG_LIVING;
        if (e instanceof Player) f |= HostCallCodec.BEV_FLAG_PLAYER;
        if (e.isSteppingCarefully()) f |= HostCallCodec.BEV_FLAG_STEPPING_CAREFULLY;
        if (e.isOnFire()) f |= HostCallCodec.BEV_FLAG_ON_FIRE;
        if (Mc264BlockExtras.hasFrostWalker(e)) f |= HostCallCodec.BEV_FLAG_FROST_WALKER;
        return f;
    }

    private record ActiveMineTarget(long pos64, Direction face) {}
    private static final ThreadLocal<ActiveMineTarget> ACTIVE_MINE_TARGET = new ThreadLocal<>();

    /** Records the last face queried during Creative block-break filtering on the current thread. */
    static void setActiveMineFace(BlockPos pos, Direction dir) {
        if (pos == null || dir == null) {
            ACTIVE_MINE_TARGET.remove();
        } else {
            ACTIVE_MINE_TARGET.set(new ActiveMineTarget(pos.asLong(), dir));
        }
    }

    /** Resolves the front face of a {@link BlockState} using {@code face}, {@code FACING}, or {@code HORIZONTAL_FACING}. */
    static Direction resolveFrontFace(BlockState state) {
        if (state == null) return null;
        for (net.minecraft.world.level.block.state.properties.Property<?> prop : state.getProperties()) {
            if ("face".equals(prop.getName())) {
                Object val = state.getValue(prop);
                String name = val instanceof net.minecraft.util.StringRepresentable sr
                    ? sr.getSerializedName()
                    : String.valueOf(val);
                if ("floor".equalsIgnoreCase(name)) return Direction.UP;
                if ("ceiling".equalsIgnoreCase(name)) return Direction.DOWN;
                break;
            }
        }
        if (state.hasProperty(BlockStateProperties.FACING)) {
            return state.getValue(BlockStateProperties.FACING);
        }
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        }
        return null;
    }

    /** Returns {@code CREATIVE_BREAK} (0), {@code CREATIVE_MINE} (1), or {@code CREATIVE_NO_BREAK} (2) for {@code (state, dir)}. */
    static int creativeBreakMode(HostCoreRuntime rt, BlockState state, Direction dir) {
        if (rt == null || !rt.hasCreativeMiningOverrides() || state == null || dir == null) {
            return HostCoreRuntime.CREATIVE_BREAK;
        }
        Block block = state.getBlock();
        if (!(block instanceof MarrowBlockBases.MarrowBlockRef)) {
            return HostCoreRuntime.CREATIVE_BREAK;
        }
        Identifier id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block);
        if (id == null) return HostCoreRuntime.CREATIVE_BREAK;
        HostCoreRuntime.BlockMiningOverride bov = rt.getBlockMiningOverride(com.marrow.hostcore.Xxh64.hash(id.toString()));
        if (bov == null || !bov.hasCreativeMode()) {
            return HostCoreRuntime.CREATIVE_BREAK;
        }
        Direction front = resolveFrontFace(state);
        return (front != null && front == dir) ? bov.creativeFrontMode() : bov.creativeSideMode();
    }

    /** Evaluates runtime per-block and per-position overrides for {@link MarrowBlock#getDestroyProgress}. */
    static float computeDestroyProgress(
        HostCoreRuntime rt,
        long blockHash,
        BlockState state,
        Player player,
        BlockGetter level,
        BlockPos pos,
        float defaultProgress
    ) {
        if (rt == null || player == null) return defaultProgress;
        HostCoreRuntime.BlockMiningOverride bov = rt.getBlockMiningOverride(blockHash);
        HostCoreRuntime.PosMiningOverride pov = null;
        if (level instanceof Level lvl && pos != null) {
            pov = rt.getPosMiningOverride(Mc264Adapter.dimensionId(lvl), pos.getX(), pos.getY(), pos.getZ());
        }
        if (bov == null && pov == null) return defaultProgress;
        if ((bov != null && bov.hasPerm()) || (pov != null && pov.hasPerm())) {
            int perm = Mc264PlayerOps.permissionLevel(player.permissions());
            if (bov != null && bov.hasPerm() && perm < bov.minPermLevel()) return 0.0f;
            if (pov != null && pov.hasPerm() && perm < pov.minPermLevel()) return 0.0f;
        }
        if (bov != null && bov.hasCreativeMode() && player.getAbilities().instabuild && pos != null) {
            ActiveMineTarget amt = ACTIVE_MINE_TARGET.get();
            if (amt != null && amt.pos64() == pos.asLong()) {
                Direction front = resolveFrontFace(state);
                int mode = (front != null && front == amt.face()) ? bov.creativeFrontMode() : bov.creativeSideMode();
                if (mode == HostCoreRuntime.CREATIVE_NO_BREAK) {
                    return 0.0f;
                }
            }
        }
        float prog = defaultProgress;
        if (bov != null && !bov.keepHardness()) {
            float h = bov.hardness();
            if (h < 0.0f) return 0.0f;
            if (h == 0.0f) {
                prog = 1.0f;
            } else {
                boolean correct = bov.hasTier()
                    ? meetsToolTier(player, state, bov.minToolTier())
                    : player.hasCorrectToolForDrops(state);
                int div = correct ? 30 : 100;
                prog = player.getDestroySpeed(state) / h / (float) div;
            }
        } else if (bov != null && bov.hasTier() && level != null && pos != null) {
            float h = state.getDestroySpeed(level, pos);
            if (h < 0.0f) return 0.0f;
            if (h == 0.0f) {
                prog = 1.0f;
            } else {
                int div = meetsToolTier(player, state, bov.minToolTier()) ? 30 : 100;
                prog = player.getDestroySpeed(state) / h / (float) div;
            }
        }
        if (pov != null) {
            if (pov.speedMult() <= 0.0f) return 0.0f;
            prog *= pov.speedMult();
        }
        return Float.isFinite(prog) && prog >= 0.0f ? prog : 0.0f;
    }

    /** Returns {@code true} when {@code minTier} is in {@link McntDefs#TOOL_TIER_HAND}..{@link McntDefs#TOOL_TIER_MAX}. */
    static boolean isValidToolTier(int minTier) {
        return minTier >= McntDefs.TOOL_TIER_HAND && minTier <= McntDefs.TOOL_TIER_MAX;
    }

    /**
     * Maps a canonical {@link McntDefs} {@code TOOL_TIER_*} value ({@code 1..=5}, matching
     * {@code BlockDef.min_tool_tier}) to a vanilla pickaxe exemplar block, or {@code null} for
     * {@link McntDefs#TOOL_TIER_HAND} and out-of-range tiers.
     */
    static Block toolTierExemplar(int minTier) {
        return switch (minTier) {
            case McntDefs.TOOL_TIER_WOOD -> Blocks.STONE;               // requires tool (wood/gold+)
            case McntDefs.TOOL_TIER_STONE -> Blocks.IRON_ORE;           // needs_stone_tool (stone/copper+)
            case McntDefs.TOOL_TIER_IRON -> Blocks.DIAMOND_ORE;         // needs_iron_tool
            case McntDefs.TOOL_TIER_DIAMOND -> Blocks.OBSIDIAN;         // needs_diamond_tool
            case McntDefs.TOOL_TIER_NETHERITE -> Blocks.ANCIENT_DEBRIS; // needs_diamond_tool + netherite check
            default -> null;
        };
    }

    /**
     * Returns {@code true} when {@code stack} alone satisfies canonical {@code minTier}
     * ({@link McntDefs#TOOL_TIER_HAND}..{@link McntDefs#TOOL_TIER_NETHERITE}). Fails closed for
     * out-of-range tiers.
     */
    static boolean stackMeetsToolTier(ItemStack stack, int minTier) {
        if (minTier == McntDefs.TOOL_TIER_HAND) return true;
        if (stack == null || stack.isEmpty() || !isValidToolTier(minTier)) return false;
        Block exemplar = toolTierExemplar(minTier);
        if (exemplar == null || !stack.isCorrectToolForDrops(exemplar.defaultBlockState())) {
            return false;
        }
        return minTier < McntDefs.TOOL_TIER_NETHERITE || isNetheriteTool(stack);
    }

    /**
     * Evaluates whether {@code player} satisfies canonical {@code minTier}
     * ({@link McntDefs#TOOL_TIER_HAND}..{@link McntDefs#TOOL_TIER_NETHERITE}, matching
     * {@code BlockDef.min_tool_tier} and {@code TRAIT_STAT_BASE_HARVEST_TIER}) against the
     * vanilla pickaxe exemplar for that tier. Fails closed for out-of-range tiers.
     */
    static boolean meetsToolTier(Player player, BlockState state, int minTier) {
        if (minTier == McntDefs.TOOL_TIER_HAND) return true;
        if (player == null || !isValidToolTier(minTier)) return false;
        Block exemplar = toolTierExemplar(minTier);
        if (exemplar == null) return false;
        BlockState exemplarState = exemplar.defaultBlockState();
        if (minTier < McntDefs.TOOL_TIER_NETHERITE) {
            return player.hasCorrectToolForDrops(exemplarState);
        }
        ItemStack held = player.getMainHandItem();
        if (held != null && !held.isEmpty()
            && held.isCorrectToolForDrops(exemplarState)
            && isNetheriteTool(held)) {
            return true;
        }
        Mc264EntityTraits.MergedScalars sc = Mc264EntityTraits.scalarsOf(player);
        return sc != null && sc.baseHarvestTier() >= McntDefs.TOOL_TIER_NETHERITE
            && player.hasCorrectToolForDrops(exemplarState);
    }

    /**
     * Returns {@code true} when {@code stack}'s {@link DataComponents#TOOL} carries a
     * {@code deniesDrops} rule for {@link BlockTags#INCORRECT_FOR_NETHERITE_TOOL} (emitted by
     * both vanilla {@code ToolMaterial.NETHERITE} and {@link Mc264ItemProps} for
     * {@code harvest_tier >= 4}).
     */
    static boolean isNetheriteTool(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Tool tool = stack.get(DataComponents.TOOL);
        if (tool == null) return false;
        for (Tool.Rule rule : tool.rules()) {
            if (rule.correctForDrops().isPresent()
                && !rule.correctForDrops().get().booleanValue()
                && rule.blocks() instanceof HolderSet.Named<Block> named
                && named.key().equals(BlockTags.INCORRECT_FOR_NETHERITE_TOOL)) {
                return true;
            }
        }
        return false;
    }

    // in: dim:i32@0, w:u8@4, h:u8@5, req_flags:u8@6, reserved:u8@7, grid[9]*16@8 (152 B)
    // out (matched): 1@0, pad[7], result:16@8, remainders[9]*16@24 (168 B)
    // out (unmatched): 0@0, resp_flags:u8@1, left:u8@2, top:u8@3, tw:u8@4, th:u8@5,
    //                  written:u16@6, total_active:u32@8, reserved:u32@12, hashes[written]*8@16
    private static int hcMatchCrafting(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 152 || in.length < 152) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 168 || out.length < outCap) return HostCallCodec.HC_ERR_TOO_SMALL;
        int dim = HostCallCodec.getLe32(in, 0);
        int w = in[4] & 0xFF;
        int h = in[5] & 0xFF;
        int reqFlags = in[6] & 0xFF;
        if (w <= 0 || h <= 0 || w > 3 || h > 3) return HostCallCodec.HC_ERR_BAD_ARG;
        if ((reqFlags & ~HostCallCodec.MATCH_CRAFTING_REQ_FLAGS_MASK) != 0 || in[7] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        boolean vanillaOnly = (reqFlags & HostCallCodec.MATCH_CRAFTING_REQ_VANILLA_ONLY) != 0;
        boolean customOnly = (reqFlags & HostCallCodec.MATCH_CRAFTING_REQ_CUSTOM_ONLY) != 0;
        boolean willGrow = (reqFlags & HostCallCodec.MATCH_CRAFTING_REQ_WILL_GROW) != 0;
        if (vanillaOnly && customOnly) return HostCallCodec.HC_ERR_BAD_ARG;

        int hdr = HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES;
        Arrays.fill(out, 0, hdr, (byte) 0);
        if (ad == null) {
            return hdr;
        }
        ServerLevel sl = Mc264PortBeOps.serverLevelOnThread(ad, dim);
        MinecraftServer srv = ad.server();
        if (sl == null || srv == null || srv.getRecipeManager() == null) {
            return hdr;
        }

        int left = 0;
        int top = 0;
        int tw = 0;
        int th = 0;
        if (!customOnly) {
            int n = w * h;
            List<ItemStack> items = new ArrayList<>(n);
            boolean any = false;
            for (int i = 0; i < n; i++) {
                int off = 8 + i * 16;
                long ih = HostCallCodec.getLe64(in, off);
                int cnt = HostCallCodec.getLe32(in, off + 8);
                int meta = HostCallCodec.getLe32(in, off + 12);
                if (ih == 0L || cnt <= 0) {
                    items.add(ItemStack.EMPTY);
                } else {
                    ItemStack st = MarrowCustomRecipe.buildCraftStack(
                        ad, new HostCallCodec.CraftStack(ih, cnt, meta), "MATCH_CRAFT_IN_META");
                    if (st.isEmpty()) {
                        return hdr;
                    }
                    items.add(st);
                    any = true;
                }
            }
            if (!any) return hdr;
            CraftingInput.Positioned pos = CraftingInput.ofPositioned(w, h, items);
            CraftingInput trimmed = pos.input();
            if (trimmed.isEmpty()) return hdr;
            left = pos.left();
            top = pos.top();
            tw = trimmed.width();
            th = trimmed.height();

            // Note: MarrowCustomRecipe.matches returns false while isInNativeDispatch() is true;
            // if no vanilla recipe matches, we return loaded custom recipe hashes so Blood evaluates
            // them in-process without JVM-to-Blood re-entrancy.
            Optional<RecipeHolder<CraftingRecipe>> found =
                srv.getRecipeManager().getRecipeFor(RecipeType.CRAFTING, trimmed, sl);
            if (found.isPresent()) {
                CraftingRecipe rec = found.get().value();
                ItemStack result = rec.assemble(trimmed);
                if (result != null && !result.isEmpty()) {
                    long rh = Mc264PortBeOps.itemHashOf(result.getItem());
                    int rm = result.getComponentsPatch().isEmpty()
                        ? ComponentInternBridge.META_ID_EMPTY
                        : ad.internItemStackMeta(result);
                    if (rh == 0L || rm == ComponentInternBridge.META_ID_INVALID) {
                        return hdr;
                    }
                    Arrays.fill(out, 0, 168, (byte) 0);
                    out[0] = 1;
                    HostCallCodec.putLe64(out, 8, rh);
                    HostCallCodec.putLe32(out, 16, result.getCount());
                    HostCallCodec.putLe32(out, 20, rm);
                    NonNullList<ItemStack> rems = rec.getRemainingItems(trimmed);
                    for (int r = 0; r < th; r++) {
                        for (int c = 0; c < tw; c++) {
                            int ri = r * tw + c;
                            if (ri >= rems.size()) break;
                            ItemStack rs = rems.get(ri);
                            if (rs == null || rs.isEmpty()) continue;
                            long sh = Mc264PortBeOps.itemHashOf(rs.getItem());
                            int sm = rs.getComponentsPatch().isEmpty()
                                ? ComponentInternBridge.META_ID_EMPTY
                                : ad.internItemStackMeta(rs);
                            if (sh == 0L || sm == ComponentInternBridge.META_ID_INVALID) continue;
                            int dst = (top + r) * w + (left + c);
                            int doff = 24 + dst * 16;
                            HostCallCodec.putLe64(out, doff, sh);
                            HostCallCodec.putLe32(out, doff + 8, rs.getCount());
                            HostCallCodec.putLe32(out, doff + 12, sm);
                        }
                    }
                    return 168;
                }
            }
            if (vanillaOnly) {
                return hdr;
            }
        }
        HostCoreRuntime rt = ad.runtime();
        HostDiagRing diag = rt != null ? rt.diagnostics() : null;
        return writeCustomRecipeHashes(
            srv.getRecipeManager().getRecipes(), left, top, tw, th, willGrow, out, outCap, diag);
    }

    /** Returns how many 8-byte custom recipe hashes fit in an unmatched {@code HC_MATCH_CRAFTING} buffer. */
    static int maxCustomRecipeHashesForBuffer(int outCap) {
        int hdr = HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES;
        if (outCap <= hdr) {
            return 0;
        }
        return Math.min(MAX_CUSTOM_RECIPE_HASHES, (outCap - hdr) / 8);
    }

    /**
     * Collects active {@link MarrowCustomRecipe} hashes from {@code recipes} into an unmatched
     * {@code HC_MATCH_CRAFTING} response, counting all active recipes so callers can grow past
     * the initial scratch buffer and emitting {@link #DIAG_CUSTOM_RECIPE_CAP} if any are dropped.
     */
    static int writeCustomRecipeHashes(
        Iterable<? extends RecipeHolder<?>> recipes,
        int left,
        int top,
        int tw,
        int th,
        boolean willGrow,
        byte[] out,
        int outCap,
        HostDiagRing diag
    ) {
        int hdr = HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES;
        if (out == null || outCap < hdr || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int maxH = maxCustomRecipeHashesForBuffer(outCap);
        int written = 0;
        int totalActive = 0;
        if (recipes != null) {
            for (RecipeHolder<?> holder : recipes) {
                if (holder != null
                    && holder.value() instanceof MarrowCustomRecipe mcr
                    && !mcr.isInactiveForCrafting()) {
                    if (written < maxH) {
                        HostCallCodec.putLe64(out, hdr + written * 8, mcr.recipeHash());
                        written++;
                    }
                    if (totalActive < Integer.MAX_VALUE) {
                        totalActive++;
                    }
                }
            }
        }
        return finishUnmatchedCustomReply(out, outCap, left, top, tw, th, written, totalActive, willGrow, diag);
    }

    /**
     * Writes the 16-byte unmatched {@code HC_MATCH_CRAFTING} header for {@code written} hashes
     * already stored at offset 16, and warns under {@link #DIAG_CUSTOM_RECIPE_CAP} on overflow.
     */
    static int finishUnmatchedCustomReply(
        byte[] out,
        int outCap,
        int left,
        int top,
        int tw,
        int th,
        int written,
        int totalActive,
        boolean willGrow,
        HostDiagRing diag
    ) {
        int hdr = HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES;
        if (out == null || outCap < hdr || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int maxH = maxCustomRecipeHashesForBuffer(outCap);
        if (written < 0 || written > maxH || totalActive < written) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        boolean truncated = totalActive > written;
        boolean capExceeded = totalActive > MAX_CUSTOM_RECIPE_HASHES;
        int flags = 0;
        if (truncated) {
            flags |= HostCallCodec.MATCH_CRAFTING_RESP_TRUNCATED;
        }
        if (capExceeded) {
            flags |= HostCallCodec.MATCH_CRAFTING_RESP_CAP_EXCEEDED;
        }
        out[0] = 0;
        out[1] = (byte) flags;
        out[2] = (byte) left;
        out[3] = (byte) top;
        out[4] = (byte) tw;
        out[5] = (byte) th;
        HostCallCodec.putLe16(out, 6, written);
        HostCallCodec.putLe32(out, 8, totalActive);
        HostCallCodec.putLe32(out, 12, 0);
        if (capExceeded || (truncated && !willGrow)) {
            warnCustomRecipeTruncation(diag, written, totalActive, maxH, capExceeded, willGrow);
        }
        return hdr + written * 8;
    }

    private static void warnCustomRecipeTruncation(
        HostDiagRing diag,
        int written,
        int totalActive,
        int maxH,
        boolean capExceeded,
        boolean willGrow
    ) {
        int kept = (capExceeded && willGrow) ? MAX_CUSTOM_RECIPE_HASHES : written;
        int dropped = totalActive - kept;
        String msg = capExceeded
            ? "HC_MATCH_CRAFTING active marrow:custom_crafting count " + totalActive
                + " exceeds hard cap " + MAX_CUSTOM_RECIPE_HASHES
                + " (keeping " + kept + ", dropping " + dropped
                + "); excess recipes will not match in WorldRead.match_crafting"
            : "HC_MATCH_CRAFTING response buffer held " + written + " of " + totalActive
                + " active marrow:custom_crafting recipes (buffer cap " + maxH
                + ", dropping " + dropped + ")";
        if (diag != null) {
            diag.warn(DIAG_CUSTOM_RECIPE_CAP, msg);
        } else {
            System.err.println("[Marrow WARN] " + DIAG_CUSTOM_RECIPE_CAP + ": " + msg);
        }
    }

    // in: dim:i32, x:i32, y:i32, z:i32 (16 B) -> out: ok:u8 (1 B)
    private static int hcApplyBonemeal(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        int dim = HostCallCodec.getLe32(in, 0);
        BlockPos pos = new BlockPos(HostCallCodec.getLe32(in, 4), HostCallCodec.getLe32(in, 8), HostCallCodec.getLe32(in, 12));
        ServerLevel sl = Mc264PortBeOps.serverLevelOnThread(ad, dim);
        if (sl == null || !sl.isInWorldBounds(pos) || !sl.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return 1;
        }
        BlockState state = sl.getBlockState(pos);
        if (!(state.getBlock() instanceof BonemealableBlock bm) || state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef) {
            return 1;
        }
        if (!bm.isValidBonemealTarget(sl, pos, state, BonemealSource.INTERACTION)) {
            return 1;
        }
        if (bm.isBonemealSuccess(sl, sl.getRandom(), pos, state, BonemealSource.INTERACTION)) {
            bm.performBonemeal(sl, sl.getRandom(), pos, state, BonemealSource.INTERACTION);
            out[0] = 1;
        }
        return 1;
    }

    // in: kind:u8, flags:u8, tier:u8, perm:u8, value:f32, block_hash:u64, dim:i32, x:i32, y:i32, z:i32 (32 B)
    private static int hcSetBlockMining(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 32) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        MinecraftServer srv = ad.server();
        HostCoreRuntime rt = ad.runtime();
        if (srv == null || !srv.isSameThread() || rt == null) {
            return 1;
        }
        return applySetBlockMining(rt, in, inLen, out, outCap);
    }

    /** Validates and applies a 32-byte {@code HC_SET_BLOCK_MINING} payload to {@code rt} (caller verifies server thread). */
    static int applySetBlockMining(HostCoreRuntime rt, byte[] in, int inLen, byte[] out, int outCap) {
        if (rt == null || in == null || inLen != 32 || in.length < 32) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1 || out.length < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        int kind = in[0] & 0xFF;
        int flags = in[1] & 0xFF;
        int tier = in[2] & 0xFF;
        int perm = in[3] & 0xFF;
        float val = Float.intBitsToFloat(HostCallCodec.getLe32(in, 4));
        long blockHash = HostCallCodec.getLe64(in, 8);
        int dim = HostCallCodec.getLe32(in, 16);
        int x = HostCallCodec.getLe32(in, 20);
        int y = HostCallCodec.getLe32(in, 24);
        int z = HostCallCodec.getLe32(in, 28);
        if ((flags & ~HostCallCodec.MINING_FLAGS_MASK) != 0 || !isValidToolTier(tier) || perm > 4) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        boolean clear = (flags & HostCallCodec.MINING_FLAG_CLEAR) != 0;
        boolean hasTier = (flags & HostCallCodec.MINING_FLAG_SET_TIER) != 0;
        boolean hasPerm = (flags & HostCallCodec.MINING_FLAG_SET_PERM) != 0;
        if (kind == HostCallCodec.MINING_KIND_BLOCK) {
            if (blockHash == 0L || (!clear && !Float.isFinite(val))) return HostCallCodec.HC_ERR_BAD_ARG;
            boolean mineF = (flags & HostCallCodec.MINING_FLAG_CREATIVE_MINE_FRONT) != 0;
            boolean noBrkF = (flags & HostCallCodec.MINING_FLAG_CREATIVE_NO_BREAK_FRONT) != 0;
            boolean mineS = (flags & HostCallCodec.MINING_FLAG_CREATIVE_MINE_SIDE) != 0;
            boolean noBrkS = (flags & HostCallCodec.MINING_FLAG_CREATIVE_NO_BREAK_SIDE) != 0;
            if ((mineF && noBrkF) || (mineS && noBrkS)) return HostCallCodec.HC_ERR_BAD_ARG;
            int frontMode = noBrkF ? HostCoreRuntime.CREATIVE_NO_BREAK
                : (mineF ? HostCoreRuntime.CREATIVE_MINE : HostCoreRuntime.CREATIVE_BREAK);
            int sideMode = noBrkS ? HostCoreRuntime.CREATIVE_NO_BREAK
                : (mineS ? HostCoreRuntime.CREATIVE_MINE : HostCoreRuntime.CREATIVE_BREAK);
            boolean keepHardness = (flags & HostCallCodec.MINING_FLAG_KEEP_HARDNESS) != 0;
            rt.setBlockMiningOverride(blockHash, clear ? null
                : new HostCoreRuntime.BlockMiningOverride(val, tier, perm, hasTier, hasPerm, frontMode, sideMode, keepHardness));
            out[0] = 1;
            return 1;
        }
        if (kind == HostCallCodec.MINING_KIND_POS) {
            if ((flags & HostCallCodec.MINING_FLAG_BLOCK_ONLY_MASK) != 0) return HostCallCodec.HC_ERR_BAD_ARG;
            if (!clear && (!Float.isFinite(val) || val < 0.0f)) return HostCallCodec.HC_ERR_BAD_ARG;
            rt.setPosMiningOverride(dim, x, y, z, clear ? null
                : new HostCoreRuntime.PosMiningOverride(val, perm, hasPerm));
            out[0] = 1;
            return 1;
        }
        return HostCallCodec.HC_ERR_BAD_ARG;
    }

    /** Resolves a pick-block clone item stack from {@code cloneItemHash}, or {@code null} to keep default. */
    static ItemStack resolveCloneItem(long cloneItemHash) {
        if (cloneItemHash == 0L) return null;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return null;
        Item item = ad.resolveItemByHash(cloneItemHash);
        return item != null ? new ItemStack(item) : null;
    }
}
