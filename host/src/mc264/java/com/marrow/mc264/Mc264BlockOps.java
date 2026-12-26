package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCallCodec.LootContextHeader;
import com.marrow.hostcore.HostCallCodec.LootEditEntry;
import com.marrow.hostcore.HostCallCodec.LootStackEntry;
import com.marrow.hostcore.HostCallCodec.MbxBlockEntry;
import com.marrow.hostcore.HostCallCodec.MbxFluidEntry;
import com.marrow.hostcore.HostCallCodec.MbxItemMapEntry;
import com.marrow.hostcore.HostCallCodec.MbxPlantEntry;
import com.marrow.hostcore.HostCallCodec.MbxStateEntry;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.WorldEventGate;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.attribute.EnvironmentAttributeReader;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.InfestedBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.PitcherCropBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.pattern.BlockInWorld;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Server-safe Minecraft {@code 26.4.1} block, loot, tag, and placement helpers.
 * Never imports {@code net.minecraft.client.*}; client-only hooks live in
 * {@code Mc264BlockOpsClient}.
 */
public final class Mc264BlockOps {
    private static final ThreadLocal<Boolean> IN_LOOT_MODIFY = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static volatile LootTableIndex cachedLootIndex;
    private static volatile ClientLookup clientLookup;

    /** Server-safe callback returning the active client {@link Level} and {@link Player} on client threads. */
    interface ClientLookup {
        Level levelForDim(int dim);
        Player localPlayer();
        boolean isClientThread();
        default GameType localPlayerGameMode() {
            return null;
        }
    }

    private record LootTableIndex(
        Object holderRef,
        IdentityHashMap<LootTable, Long> hashByTable,
        HashMap<Long, LootTable> tableByHash
    ) {}

    private Mc264BlockOps() {}

    static void setClientLookup(ClientLookup lookup) {
        clientLookup = lookup;
    }

    static void clearCaches() {
        cachedLootIndex = null;
    }

    // -----------------------------------------------------------------------
    // EventHit staging
    // -----------------------------------------------------------------------

    static HostCoreRuntime.EventHitSnapshot stageHit(HostCoreRuntime runtime, BlockPos pos, BlockHitResult hit) {
        if (runtime == null || pos == null || hit == null) {
            return null;
        }
        return stageHit(runtime, pos, hit.getLocation(), hit.isInside());
    }

    static HostCoreRuntime.EventHitSnapshot stageHit(HostCoreRuntime runtime, BlockPos pos, Vec3 loc, boolean inside) {
        if (runtime == null || pos == null || loc == null) {
            return null;
        }
        float hx = clamp01((float) (loc.x - pos.getX()));
        float hy = clamp01((float) (loc.y - pos.getY()));
        float hz = clamp01((float) (loc.z - pos.getZ()));
        return runtime.pushEventHit(hx, hy, hz, inside);
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0.5f;
        }
        return Math.clamp(v, 0.0f, 1.0f);
    }

    private static Vec3 faceCenter(BlockPos pos, Direction dir) {
        double cx = pos.getX() + 0.5d;
        double cy = pos.getY() + 0.5d;
        double cz = pos.getZ() + 0.5d;
        if (dir != null) {
            cx += dir.getStepX() * 0.5d;
            cy += dir.getStepY() * 0.5d;
            cz += dir.getStepZ() * 0.5d;
        }
        return new Vec3(cx, cy, cz);
    }

    // -----------------------------------------------------------------------
    // ITEM_USE_FIRST (before block useItemOn / useWithoutItem)
    // -----------------------------------------------------------------------

    static InteractionResult tryDispatchItemUseFirst(
        Mc264Adapter ad,
        ServerPlayer player,
        ServerLevel sl,
        ItemStack stack,
        InteractionHand hand,
        BlockHitResult hit,
        BlockState state,
        long gameTime
    ) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        int itemFlags = 0;
        Item item = stack.getItem();
        if (item instanceof MarrowItem mi) {
            itemFlags = mi.itemFlags();
        } else if (item instanceof MarrowBlockItem mbi) {
            itemFlags = mbi.itemFlags();
        } else {
            return null;
        }
        if ((itemFlags & ItemDef88.ITEM_USE_FIRST) == 0) {
            return null;
        }
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L) {
            return null;
        }
        BlockPos pos = hit.getBlockPos();
        Direction face = hit.getDirection();
        Identifier itemId = BuiltInRegistries.ITEM.getKey(item);
        long itemHash = itemId != null ? Xxh64.hash(itemId.toString()) : 0L;
        Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
        int handOrdinal = hand.ordinal();
        HostCoreRuntime.EventHitSnapshot prevHit = stageHit(rt, pos, hit);
        boolean handled;
        try {
            handled = rt.dispatchItemAction(
                player.getId(),
                Mc264Adapter.dimensionId(sl),
                pos.getX(), pos.getY(), pos.getZ(),
                face != null ? face.get3DDataValue() : 0,
                Block.getId(state),
                handOrdinal,
                player.isCrouching() || player.isShiftKeyDown(),
                itemHash,
                stack.getCount(),
                stack,
                false,
                player.isCreative(),
                blockHash,
                WorldEventGate.EV_FLAG_USE_FIRST
            );
        } finally {
            rt.popEventHit(prevHit);
        }
        if (!handled) {
            return null;
        }
        rt.recordHandledItemUseOn(player.getId(), handOrdinal, gameTime);
        if (hand == InteractionHand.MAIN_HAND) {
            rt.recordSuppressedOffhandUse(player.getId(), gameTime);
        }
        Mc264Adapter.resendInteractState(player, sl, pos, face);
        return InteractionResult.SUCCESS_SERVER;
    }

    // -----------------------------------------------------------------------
    // HOOK_BLOCK_ATTACK (ServerPlayerGameMode.handleBlockBreakAction)
    // -----------------------------------------------------------------------

    /**
     * Head-veto hook on {@code ServerPlayerGameMode.handleBlockBreakAction}.
     * Fires cancellable {@link HostAbi#HOOK_BLOCK_ATTACK} on {@code START_DESTROY_BLOCK}
     * with exact server-clipped sub-block hit coordinates.
     */
    public static boolean onBeforeBlockBreakAction(
        ServerLevel level,
        ServerPlayer player,
        GameType gameType,
        BlockPos pos,
        ServerboundPlayerActionPacket.Action action,
        Direction dir,
        int maxBuildHeight,
        int sequence
    ) {
        if (action == ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK) {
            Mc264Adapter adStop = Mc264Adapter.activeAdapter();
            if (adStop != null && level != null && player != null && pos != null
                && player.getAbilities().instabuild && adStop.runtime().hasCreativeMiningOverrides()
                && level.isInWorldBounds(pos) && level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                BlockState st = level.getBlockState(pos);
                int mode = Mc264CraftBlockOps.creativeBreakMode(adStop.runtime(), st, dir);
                if (mode == HostCoreRuntime.CREATIVE_NO_BREAK) {
                    if (player.connection != null) {
                        player.connection.send(new ClientboundBlockUpdatePacket(pos, st));
                        player.connection.ackBlockChangesUpTo(sequence);
                    }
                    return true;
                }
                if (mode == HostCoreRuntime.CREATIVE_MINE) {
                    Mc264CraftBlockOps.setActiveMineFace(pos, dir);
                }
            }
            return false;
        }
        if (action != ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || level == null || player == null || pos == null) {
            return false;
        }
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_BLOCK_ATTACK) == 0L || rt.isInHostCall()) {
            return false;
        }
        if (gameType == GameType.SPECTATOR) {
            return false;
        }
        if (!player.isWithinBlockInteractionRange(pos, 1.0d) || pos.getY() > maxBuildHeight) {
            return false;
        }
        if (!level.isInWorldBounds(pos) || !level.getWorldBorder().isWithinBounds(pos)) {
            return false;
        }
        MinecraftServer srv = level.getServer();
        if (srv != null && srv.isUnderSpawnProtection(level, pos, player)) {
            return false;
        }
        if (gameType != null && player.blockActionRestricted(level, pos, gameType)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || !state.getBlock().isEnabled(level.enabledFeatures())) {
            return false;
        }
        // Clip the player's eye ray against the block's outline shape for exact sub-block hit UV.
        Vec3 eye = player.getEyePosition();
        double reach = player.blockInteractionRange() + 1.5d;
        Vec3 end = eye.add(player.getViewVector(1.0f).scale(reach));
        BlockHitResult clipped = null;
        try {
            VoxelShape shape = state.getShape(level, pos, CollisionContext.of(player));
            if (shape != null && !shape.isEmpty()) {
                clipped = shape.clip(eye, end, pos);
            }
        } catch (RuntimeException ignored) {
            clipped = null;
        }
        Vec3 hitLoc = clipped != null ? clipped.getLocation() : faceCenter(pos, dir);
        boolean inside = clipped != null && clipped.isInside();
        Direction effDir = dir != null ? dir : (clipped != null ? clipped.getDirection() : Direction.NORTH);

        Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
        int flags = player.isCreative() ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        boolean sneaking = player.isCrouching() || player.isShiftKeyDown();
        ItemStack held = player.getMainHandItem();

        HostCoreRuntime.EventHitSnapshot prevHit = stageHit(rt, pos, hitLoc, inside);
        int rc;
        try {
            rc = rt.onBlockEvent(
                false,
                false,
                HostAbi.EV_BLOCK_ATTACK,
                player.getId(),
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                effDir.get3DDataValue(),
                state,
                0,
                sneaking,
                held != null ? held : ItemStack.EMPTY,
                flags,
                blockHash
            );
        } finally {
            rt.popEventHit(prevHit);
        }
        if ((rc & (HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_CANCEL_INTERACT)) != 0) {
            if (player.connection != null) {
                player.connection.send(new ClientboundBlockUpdatePacket(pos, level.getBlockState(pos)));
                player.connection.ackBlockChangesUpTo(sequence);
            }
            if (player.inventoryMenu != null) {
                player.inventoryMenu.sendAllDataToRemote();
            }
            return true;
        }
        return false;
    }

    /**
     * Head hook on {@code LevelChunk.removeBlockEntity(BlockPos)}: fires a committed passive
     * {@link HostAbi#EV_BLOCK_BREAK} for vanilla block entities removed outside a player destroy
     * (for example explosions, pistons, or {@code /setblock}) when {@link HostAbi#HOOK_BLOCK_BREAK}
     * is subscribed. Chunk unload calls {@code clearAllBlockEntities}, not {@code removeBlockEntity}.
     */
    public static void onBeforeRemoveBlockEntity(LevelChunk chunk, BlockPos pos) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || chunk == null || pos == null || chunk.isEmpty()) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_BLOCK_BREAK) == 0L) {
            return;
        }
        Level level = chunk.getLevel();
        if (!(level instanceof ServerLevel sl)) {
            return;
        }
        MinecraftServer srv = sl.getServer();
        if (srv != null && !srv.isSameThread()) {
            return;
        }
        if (rt.isInBlockPlaceRollback()) {
            return;
        }
        long pos64 = WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ());
        if (rt.isInPlayerDestroyScope(sl, pos64)) {
            return;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (be == null) {
            return;
        }
        BlockState state = be.getBlockState();
        if (state == null || state.isAir() || state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef) {
            return;
        }
        Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        long blockHash = blockId != null ? Xxh64.hash(blockId.toString()) : 0L;
        // LevelChunk.setBlockState invokes removeBlockEntity before markUnsaved.
        Mc264Adapter.markServerSectionDirty(sl, pos);
        rt.onBlockEvent(
            false,
            true,
            HostAbi.EV_BLOCK_BREAK,
            0L,
            Mc264Adapter.dimensionId(sl),
            pos.getX(), pos.getY(), pos.getZ(),
            0,
            state,
            0,
            false,
            ItemStack.EMPTY,
            WorldEventGate.EV_FLAG_COMMITTED,
            blockHash
        );
    }

    // -----------------------------------------------------------------------
    // CMD_DROP_BLOCK_LOOT
    // -----------------------------------------------------------------------

    static boolean handleDropBlockLoot(Mc264Adapter ad, byte[] payload, int offset, int length) {
        HostCoreRuntime rt = ad.runtime();
        if (payload == null || length != HostAbi.CMD_DROP_BLOCK_LOOT_BYTES
            || offset < 0 || offset > payload.length - length) {
            rt.diagnostics().warn("CMD_DROP_LOOT_BAD", "Dropped malformed CMD_DROP_BLOCK_LOOT len=" + length);
            return false;
        }
        int dim = HostCallCodec.getLe32(payload, offset);
        int x = HostCallCodec.getLe32(payload, offset + 4);
        int y = HostCallCodec.getLe32(payload, offset + 8);
        int z = HostCallCodec.getLe32(payload, offset + 12);
        int stateId = HostCallCodec.getLe32(payload, offset + 16);
        int playerId = HostCallCodec.getLe32(payload, offset + 20);
        int toolSlot = HostCallCodec.getLe16(payload, offset + 24);
        int reserved = HostCallCodec.getLe16(payload, offset + 26);
        int subtractCount = HostCallCodec.getLe32(payload, offset + 28);
        long subtractItemHash = HostCallCodec.getLe64(payload, offset + 32);
        int flags = HostCallCodec.getLe32(payload, offset + 40);
        int reserved2 = HostCallCodec.getLe32(payload, offset + 44);
        if (reserved != 0 || reserved2 != 0 || (flags & ~HostCallCodec.DROP_LOOT_FLAGS_MASK) != 0) {
            rt.diagnostics().warn("CMD_DROP_LOOT_BAD", "Dropped CMD_DROP_BLOCK_LOOT with invalid flags/reserved");
            return false;
        }
        if (toolSlot > 40 && toolSlot < HostCallCodec.TOOL_SLOT_OFFHAND) {
            rt.diagnostics().warn("CMD_DROP_LOOT_BAD", "Dropped CMD_DROP_BLOCK_LOOT with invalid toolSlot=" + toolSlot);
            return false;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            rt.diagnostics().warn("CMD_DROP_LOOT_NO_LEVEL", "CMD_DROP_BLOCK_LOOT unknown dim=" + dim);
            return false;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInWorldBounds(pos) || !lvl.isLoaded(pos)) {
            return false;
        }
        ServerPlayer player = playerId != 0 ? findServerPlayer(lvl.getServer(), playerId) : null;
        if ((flags & HostCallCodec.DROP_LOOT_CHECK_MAY_INTERACT) != 0 && playerId != 0) {
            if (player == null || !lvl.getWorldBorder().isWithinBounds(pos) || !player.mayInteract(lvl, pos)) {
                return false;
            }
        }
        BlockState state = stateId == 0 ? lvl.getBlockState(pos) : ad.resolveBlockState(stateId, "CMD_DROP_BLOCK_LOOT");
        if (state == null || state.isAir()) {
            return false;
        }
        ItemStack tool = resolveToolStack(rt, player, toolSlot);
        BlockEntity be = (flags & HostCallCodec.DROP_LOOT_INCLUDE_BE) != 0 ? lvl.getBlockEntity(pos) : null;
        List<ItemStack> drops = Block.getDrops(state, lvl, pos, be, player, tool);

        Item subtractItem = null;
        if (subtractCount > 0) {
            if ((flags & HostCallCodec.DROP_LOOT_SUBTRACT_CLONE) != 0) {
                try {
                    ItemStack clone = state.getCloneItemStack(lvl, pos, true);
                    if (clone != null && !clone.isEmpty()) {
                        subtractItem = clone.getItem();
                    }
                } catch (RuntimeException ignored) {
                    subtractItem = null;
                }
            } else if (subtractItemHash != 0L) {
                subtractItem = ad.resolveItemByHash(subtractItemHash);
            }
        }
        long remSub = (subtractItem != null && subtractItem != Items.AIR)
            ? Integer.toUnsignedLong(subtractCount)
            : 0L;
        boolean toInv = (flags & HostCallCodec.DROP_LOOT_TO_PLAYER_INV) != 0 && player != null;
        boolean allowDrops = Boolean.TRUE.equals(lvl.getGameRules().get(GameRules.BLOCK_DROPS));
        if (allowDrops && drops != null) {
            for (ItemStack raw : drops) {
                if (raw == null || raw.isEmpty()) {
                    continue;
                }
                ItemStack stack = raw.copy();
                if (remSub > 0L && stack.getItem() == subtractItem) {
                    int take = (int) Math.min(remSub, stack.getCount());
                    stack.shrink(take);
                    remSub -= take;
                    if (stack.isEmpty()) {
                        continue;
                    }
                }
                if (toInv) {
                    player.getInventory().add(stack);
                }
                if (!stack.isEmpty()) {
                    Block.popResource(lvl, pos, stack);
                }
            }
        }
        if ((flags & HostCallCodec.DROP_LOOT_SPAWN_AFTER_BREAK) != 0) {
            boolean dropXp = (flags & HostCallCodec.DROP_LOOT_DROP_XP) != 0;
            state.spawnAfterBreak(lvl, pos, tool, dropXp, player);
        }
        return true;
    }

    private static ItemStack resolveToolStack(HostCoreRuntime rt, Player player, int toolSlot) {
        if (player == null || toolSlot == HostCallCodec.TOOL_SLOT_NONE) {
            return ItemStack.EMPTY;
        }
        Inventory inv = player.getInventory();
        int resolvedSlot;
        if (toolSlot == HostCallCodec.TOOL_SLOT_MAINHAND) {
            resolvedSlot = inv.getSelectedSlot();
        } else if (toolSlot == HostCallCodec.TOOL_SLOT_OFFHAND) {
            resolvedSlot = Inventory.SLOT_OFFHAND;
        } else {
            resolvedSlot = toolSlot;
        }
        if (rt != null && resolvedSlot >= 0) {
            Object snap = rt.lookupPreDamageSlotSnapshot(player.getId(), resolvedSlot);
            if (snap instanceof ItemStack snapStack) {
                return snapStack;
            }
        }
        if (toolSlot == HostCallCodec.TOOL_SLOT_MAINHAND) {
            return player.getMainHandItem();
        }
        if (toolSlot == HostCallCodec.TOOL_SLOT_OFFHAND) {
            return player.getOffhandItem();
        }
        if (toolSlot >= 0 && toolSlot < inv.getContainerSize()) {
            return inv.getItem(toolSlot);
        }
        return ItemStack.EMPTY;
    }

    // -----------------------------------------------------------------------
    // HOOK_LOOT_MODIFY (LootTable.getRandomItemsRaw)
    // -----------------------------------------------------------------------

    /**
     * Head-veto hook on {@code LootTable.getRandomItemsRaw(LootContext, Consumer)}.
     * Zero-tax when {@link HostAbi#HOOK_LOOT_MODIFY} is unsubscribed or during nested rolls.
     */
    public static boolean onLootTableGetRandomItemsRaw(
        LootTable table,
        LootContext ctx,
        Consumer<ItemStack> consumer
    ) {
        if (Boolean.TRUE.equals(IN_LOOT_MODIFY.get())) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || table == null || ctx == null || consumer == null) {
            return false;
        }
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_LOOT_MODIFY) == 0L || rt.isInHostCall()) {
            return false;
        }
        ServerLevel level = ctx.getLevel();
        if (level == null) {
            return false;
        }
        MinecraftServer srv = level.getServer();
        if (srv != null && !srv.isSameThread()) {
            return false;
        }
        IN_LOOT_MODIFY.set(Boolean.TRUE);
        try {
            ArrayList<ItemStack> collected = new ArrayList<>();
            table.getRandomItemsRaw(ctx, collected::add);

            LootTableIndex index = getLootTableIndex(srv);
            long tableHash = 0L;
            if (index != null) {
                Long th = index.hashByTable().get(table);
                if (th != null) {
                    tableHash = th.longValue();
                }
            }
            int flags = 0;
            long entityTypeHash = 0L;
            Entity thisEnt = ctx.getOptional(LootContextParams.THIS_ENTITY);
            if (thisEnt != null) {
                flags |= HostCallCodec.LOOT_FLAG_HAS_ENTITY;
                if (thisEnt.isOnFire()) {
                    flags |= HostCallCodec.LOOT_FLAG_ENTITY_ON_FIRE;
                }
                Identifier ek = BuiltInRegistries.ENTITY_TYPE.getKey(thisEnt.getType());
                if (ek != null) {
                    entityTypeHash = Xxh64.hash(ek.toString());
                }
            }
            Player lastPlayer = ctx.getOptional(LootContextParams.LAST_DAMAGE_PLAYER);
            Entity attacker = ctx.getOptional(LootContextParams.ATTACKING_ENTITY);
            if (lastPlayer != null || attacker instanceof Player) {
                flags |= HostCallCodec.LOOT_FLAG_KILLER_IS_PLAYER;
            }
            long blockHash = 0L;
            int blockStateId = 0;
            BlockState bs = ctx.getOptional(LootContextParams.BLOCK_STATE);
            if (bs != null) {
                flags |= HostCallCodec.LOOT_FLAG_HAS_BLOCK;
                blockStateId = Block.getId(bs);
                Identifier bk = BuiltInRegistries.BLOCK.getKey(bs.getBlock());
                if (bk != null) {
                    blockHash = Xxh64.hash(bk.toString());
                }
            }
            ItemInstance toolInst = ctx.getOptional(LootContextParams.TOOL);
            if (toolInst == null && attacker instanceof LivingEntity le) {
                ItemStack mh = le.getMainHandItem();
                if (!mh.isEmpty()) {
                    toolInst = mh;
                }
            }
            long toolHash = 0L;
            int fortune = 0;
            int looting = 0;
            int silk = 0;
            if (toolInst != null) {
                Item toolItem = toolInst.typeHolder().value();
                if (toolItem != null && toolItem != Items.AIR) {
                    flags |= HostCallCodec.LOOT_FLAG_HAS_TOOL;
                    Identifier tk = BuiltInRegistries.ITEM.getKey(toolItem);
                    if (tk != null) {
                        toolHash = Xxh64.hash(tk.toString());
                    }
                    Optional<Registry<Enchantment>> enchReg = level.registryAccess().lookup(Registries.ENCHANTMENT);
                    if (enchReg.isPresent()) {
                        fortune = enchLevel(enchReg.get(), Enchantments.FORTUNE, toolInst);
                        looting = enchLevel(enchReg.get(), Enchantments.LOOTING, toolInst);
                        silk = enchLevel(enchReg.get(), Enchantments.SILK_TOUCH, toolInst);
                        if (silk > 0) {
                            flags |= HostCallCodec.LOOT_FLAG_SILK_TOUCH;
                        }
                    }
                }
            }
            double ox = 0.0d, oy = 0.0d, oz = 0.0d;
            Vec3 origin = ctx.getOptional(LootContextParams.ORIGIN);
            if (origin != null) {
                flags |= HostCallCodec.LOOT_FLAG_HAS_ORIGIN;
                ox = origin.x;
                oy = origin.y;
                oz = origin.z;
            }
            int snapN = Math.min(collected.size(), HostCallCodec.LOOT_MAX_STACKS);
            ArrayList<LootStackEntry> snap = new ArrayList<>(snapN);
            for (int i = 0; i < snapN; i++) {
                ItemStack s = collected.get(i);
                if (s == null || s.isEmpty()) {
                    continue;
                }
                Identifier ik = BuiltInRegistries.ITEM.getKey(s.getItem());
                long ih = ik != null ? Xxh64.hash(ik.toString()) : 0L;
                int metaId = s.getComponentsPatch().isEmpty()
                    ? ComponentInternBridge.META_ID_EMPTY
                    : ad.internItemStackMeta(s);
                snap.add(new LootStackEntry(ih, s.getCount(), metaId));
            }
            LootContextHeader hdr = new LootContextHeader(
                tableHash, entityTypeHash, toolHash, blockHash, blockStateId, flags,
                fortune, looting, silk, Mc264Adapter.dimensionId(level), ctx.getLuck(), ox, oy, oz
            );
            long thisEid = thisEnt != null ? Mc264Adapter.liveEntityId(thisEnt.getId()) : 0L;
            Entity atkActor = attacker != null ? attacker : lastPlayer;
            long atkEid = atkActor != null ? Mc264Adapter.liveEntityId(atkActor.getId()) : 0L;
            List<LootEditEntry> edits = rt.dispatchLootModify(hdr, snap, thisEid, atkEid);
            if (!edits.isEmpty()) {
                applyLootEdits(ad, ctx, index, collected, edits);
            }
            for (int i = 0; i < collected.size(); i++) {
                ItemStack s = collected.get(i);
                if (s != null && !s.isEmpty()) {
                    consumer.accept(s);
                }
            }
            return true;
        } finally {
            IN_LOOT_MODIFY.set(Boolean.FALSE);
        }
    }

    private static int enchLevel(Registry<Enchantment> reg, ResourceKey<Enchantment> key, ItemInstance tool) {
        return reg.get(key).map(h -> EnchantmentHelper.getItemEnchantmentLevel(h, tool)).orElse(0);
    }

    /** Resolves a reloadable server {@link LootTable} by {@code xxh64("ns:path", 0)}, or {@code null}. */
    static LootTable resolveLootTableByHash(MinecraftServer srv, long tableHash) {
        if (srv == null || tableHash == 0L) return null;
        LootTableIndex idx = getLootTableIndex(srv);
        return idx != null ? idx.tableByHash().get(Long.valueOf(tableHash)) : null;
    }

    private static LootTableIndex getLootTableIndex(MinecraftServer srv) {
        if (srv == null) {
            return null;
        }
        ReloadableServerRegistries.Holder holder = srv.reloadableRegistries();
        if (holder == null) {
            return null;
        }
        LootTableIndex cur = cachedLootIndex;
        if (cur != null && cur.holderRef() == holder) {
            return cur;
        }
        IdentityHashMap<LootTable, Long> byTable = new IdentityHashMap<>();
        HashMap<Long, LootTable> byHash = new HashMap<>();
        Optional<? extends HolderLookup.RegistryLookup<LootTable>> lookup = holder.lookup().lookup(Registries.LOOT_TABLE);
        lookup.ifPresent(reg -> reg.listElements().forEach(ref -> {
            if (ref.isBound()) {
                LootTable lt = ref.value();
                long h = Xxh64.hash(ref.key().identifier().toString());
                byTable.put(lt, Long.valueOf(h));
                byHash.put(Long.valueOf(h), lt);
            }
        }));
        LootTableIndex built = new LootTableIndex(holder, byTable, byHash);
        cachedLootIndex = built;
        return built;
    }

    private static void applyLootEdits(
        Mc264Adapter ad,
        LootContext ctx,
        LootTableIndex index,
        ArrayList<ItemStack> stacks,
        List<LootEditEntry> edits
    ) {
        for (LootEditEntry e : edits) {
            if (e.flags() != 0) {
                continue;
            }
            switch (e.op()) {
                case HostCallCodec.LOOT_EDIT_ADD -> {
                    if (e.count() <= 0 || e.count() > 4096 || e.aHash() == 0L) {
                        continue;
                    }
                    Item item = ad.resolveItemByHash(e.aHash());
                    appendBuiltStacks(ad, stacks, item, e.aHash(), e.count(), e.metaId());
                }
                case HostCallCodec.LOOT_EDIT_ADD_TABLE -> {
                    if (index == null || e.aHash() == 0L) {
                        continue;
                    }
                    LootTable sub = index.tableByHash().get(Long.valueOf(e.aHash()));
                    if (sub != null) {
                        sub.getRandomItemsRaw(ctx, stacks::add);
                    }
                }
                case HostCallCodec.LOOT_EDIT_REPLACE -> {
                    Item from = ad.resolveItemByHash(e.aHash());
                    if (from == null || from == Items.AIR) {
                        continue;
                    }
                    Item to = e.bHash() != 0L ? ad.resolveItemByHash(e.bHash()) : null;
                    ArrayList<ItemStack> next = new ArrayList<>(stacks.size());
                    for (ItemStack s : stacks) {
                        if (s != null && !s.isEmpty() && s.getItem() == from) {
                            if (to != null && to != Items.AIR) {
                                int cnt = e.count() == 0 ? s.getCount() : Math.min(e.count(), 4096);
                                appendBuiltStacks(ad, next, to, e.bHash(), cnt, e.metaId());
                            }
                        } else if (s != null && !s.isEmpty()) {
                            next.add(s);
                        }
                    }
                    stacks.clear();
                    stacks.addAll(next);
                }
                case HostCallCodec.LOOT_EDIT_REMOVE -> {
                    Item target = ad.resolveItemByHash(e.aHash());
                    if (target == null || target == Items.AIR) {
                        continue;
                    }
                    boolean all = e.count() == 0;
                    long rem = Integer.toUnsignedLong(e.count());
                    for (int i = 0; i < stacks.size(); i++) {
                        ItemStack s = stacks.get(i);
                        if (s != null && !s.isEmpty() && s.getItem() == target && (all || rem > 0L)) {
                            if (all) {
                                stacks.set(i, ItemStack.EMPTY);
                            } else {
                                int take = (int) Math.min(rem, s.getCount());
                                ItemStack copy = s.copy();
                                copy.shrink(take);
                                stacks.set(i, copy);
                                rem -= take;
                            }
                        }
                    }
                }
                case HostCallCodec.LOOT_EDIT_CLEAR -> stacks.clear();
                default -> {}
            }
        }
    }

    private static void appendBuiltStacks(
        Mc264Adapter ad,
        ArrayList<ItemStack> dst,
        Item item,
        long itemHash,
        int totalCount,
        int metaId
    ) {
        if (item == null || item == Items.AIR || totalCount <= 0) {
            return;
        }
        int rem = totalCount;
        while (rem > 0) {
            ItemStack sample = ad.buildItemStack(item, itemHash, 1, metaId, "LOOT_MODIFY_META");
            if (sample == null || sample.isEmpty()) {
                return;
            }
            int max = Math.max(1, sample.getMaxStackSize());
            int take = Math.min(rem, max);
            sample.setCount(take);
            dst.add(sample);
            rem -= take;
        }
    }

    // -----------------------------------------------------------------------
    // Named MTAG v1 collection
    // -----------------------------------------------------------------------

    /** Canonical registry ID for {@link Registries#ENCHANTMENT} in {@code MTAG_FLAG_CUSTOM}. */
    static final String MTAG_REG_ENCHANTMENT = "minecraft:enchantment";
    /** Canonical registry ID for {@link Registries#STRUCTURE} in {@code MTAG_FLAG_CUSTOM}. */
    static final String MTAG_REG_STRUCTURE = "minecraft:worldgen/structure";

    /**
     * Returns {@code true} when {@code reg} has bound tags and contains at least one tag.
     * Returns {@code false} when {@code reg} is {@code null}, empty, or still unbound before
     * {@code PendingTags.apply()} (where {@code MappedRegistry.getTags()} throws
     * {@link IllegalStateException}).
     */
    static boolean hasBoundTags(Registry<?> reg) {
        if (reg == null) {
            return false;
        }
        try (java.util.stream.Stream<? extends HolderSet.Named<?>> stream = reg.getTags()) {
            return stream.findAny().isPresent();
        } catch (IllegalStateException unbound) {
            return false;
        }
    }

    /**
     * Collects bound tags of {@code reg} as {@code tagHash -> memberHashes}, recording names under
     * bare {@code tagHash}. Returns {@code null} if {@code reg}'s tags are not yet bound.
     */
    static <T> Map<Long, long[]> collectRegistryTags(Registry<T> reg, Map<Long, String> namesOut) {
        return collectRegistryTags(reg, namesOut, 0L);
    }

    /**
     * Collects bound tags of {@code reg} as {@code tagHash -> memberHashes}. When
     * {@code namesOut} is non-null, records each {@code "ns:path"} tag name under {@code tagHash}
     * (when {@code customRegistryHash == 0L}) or
     * {@link HostCoreRuntime#mtagCustomTagKey(long, long)} (when {@code customRegistryHash != 0L}).
     *
     * <p>Returns an empty map when {@code reg} is {@code null} or bound with zero tags, and returns
     * {@code null} (without modifying {@code namesOut}) when {@code reg}'s tags are not yet bound
     * before {@code PendingTags.apply()} so callers can defer publishing and retry later.
     */
    static <T> Map<Long, long[]> collectRegistryTags(
        Registry<T> reg,
        Map<Long, String> namesOut,
        long customRegistryHash
    ) {
        Map<Long, long[]> out = new HashMap<>();
        if (reg == null) {
            return out;
        }
        Map<Long, String> stagedNames = namesOut != null ? new HashMap<>() : null;
        try (java.util.stream.Stream<HolderSet.Named<T>> stream = reg.getTags()) {
            java.util.Iterator<HolderSet.Named<T>> it = stream.iterator();
            while (it.hasNext()) {
                HolderSet.Named<T> named = it.next();
                if (named == null || !named.isBound()) {
                    continue;
                }
                String tagStr = named.key().location().toString();
                long tagHash = Xxh64.hash(tagStr);
                if (tagHash == 0L) {
                    continue;
                }
                int sz = named.size();
                long[] members = new long[sz];
                int n = 0;
                for (int i = 0; i < sz; i++) {
                    Holder<T> h = named.get(i);
                    Optional<ResourceKey<T>> rk = h.unwrapKey();
                    if (rk.isPresent()) {
                        members[n++] = Xxh64.hash(rk.get().identifier().toString());
                    } else if (h.isBound()) {
                        Identifier key = reg.getKey(h.value());
                        if (key != null) {
                            members[n++] = Xxh64.hash(key.toString());
                        }
                    }
                }
                if (n < members.length) {
                    members = java.util.Arrays.copyOf(members, n);
                }
                out.put(Long.valueOf(tagHash), members);
                if (stagedNames != null) {
                    long nameKey = customRegistryHash != 0L
                        ? HostCoreRuntime.mtagCustomTagKey(customRegistryHash, tagHash)
                        : tagHash;
                    stagedNames.putIfAbsent(Long.valueOf(nameKey), tagStr);
                }
            }
        } catch (IllegalStateException unbound) {
            // MappedRegistry throws "Tags not bound" before PendingTags.apply() / bindTags().
            return null;
        }
        if (namesOut != null && stagedNames != null) {
            for (Map.Entry<Long, String> e : stagedNames.entrySet()) {
                namesOut.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    /**
     * Collects dynamic {@code MTAG_FLAG_CUSTOM} registries ({@link Registries#ENCHANTMENT} and
     * {@link Registries#STRUCTURE}) present in {@code access}. Absent registries (such as
     * {@code Registries.STRUCTURE} on a remote client, which is not in
     * {@code RegistryDataLoader.SYNCHRONIZED_REGISTRIES}) are skipped cleanly. Returns {@code null}
     * if a present registry has unbound tags so the caller defers publishing and retries.
     */
    static Map<Long, Map<Long, long[]>> collectCustomRegistryTags(
        RegistryAccess access,
        Map<Long, String> tagNames
    ) {
        Map<Long, Map<Long, long[]>> custom = new HashMap<>();
        if (access == null) {
            return custom;
        }
        Registry<?> enchReg = access.lookup(Registries.ENCHANTMENT).orElse(null);
        if (enchReg != null) {
            Map<Long, long[]> enchantments = collectRegistryTags(enchReg, null);
            if (enchantments == null) {
                return null;
            }
            if (!enchantments.isEmpty()) {
                custom.put(Long.valueOf(Xxh64.hash(MTAG_REG_ENCHANTMENT)), enchantments);
            }
        }
        Registry<?> structReg = access.lookup(Registries.STRUCTURE).orElse(null);
        if (structReg != null) {
            long structRegHash = Xxh64.hash(MTAG_REG_STRUCTURE);
            Map<Long, long[]> structures = collectRegistryTags(structReg, tagNames, structRegHash);
            if (structures == null) {
                return null;
            }
            if (!structures.isEmpty()) {
                custom.put(Long.valueOf(structRegHash), structures);
            }
        }
        return custom;
    }

    // -----------------------------------------------------------------------
    // MBX1 v1 snapshot builder (block meta, plant facts, BlockItem map)
    // -----------------------------------------------------------------------

    static boolean areItemComponentsBound() {
        try {
            return BuiltInRegistries.ITEM.listElements().anyMatch(ref -> ref.isBound() && ref.areComponentsBound());
        } catch (RuntimeException ex) {
            return false;
        }
    }

    static byte[] buildMbx1(RegistryAccess access, boolean componentsBound) {
        int stateCount = Block.BLOCK_STATE_REGISTRY.size();
        int blockCount = BuiltInRegistries.BLOCK.size();
        if (stateCount <= 0 || blockCount <= 0) {
            return null;
        }
        RegistryAccess effAccess = access != null
            ? access
            : RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        ProbeLevelReader probe = new ProbeLevelReader(effAccess);

        ArrayList<MbxBlockEntry> blocks = new ArrayList<>(blockCount);
        IdentityHashMap<Block, Integer> blockIdMap = new IdentityHashMap<>(blockCount * 2);
        IdentityHashMap<CropBlock, IntegerProperty> cropAgeProps = new IdentityHashMap<>();
        for (int bid = 0; bid < blockCount; bid++) {
            Block b = BuiltInRegistries.BLOCK.byId(bid);
            if (b == null) {
                blocks.add(new MbxBlockEntry(0L, 0L, 0L, HostCallCodec.MBX1_HOST_SELF, "", 0));
                continue;
            }
            blockIdMap.put(b, Integer.valueOf(bid));
            Identifier bk = BuiltInRegistries.BLOCK.getKey(b);
            long blockHash = bk != null ? Xxh64.hash(bk.toString()) : 0L;
            Item asItem = b.asItem();
            long blockItemHash = itemHashOrZero(asItem);
            long cloneItemHash = blockItemHash;
            if (componentsBound) {
                try {
                    ItemStack clone = b.defaultBlockState().getCloneItemStack(probe, BlockPos.ZERO, false);
                    if (clone != null && !clone.isEmpty()) {
                        cloneItemHash = itemHashOrZero(clone.getItem());
                    }
                } catch (Throwable ignored) {
                    // Some blocks query a live BlockEntity or chunk; keep block.asItem().
                }
            }
            int hostSid = HostCallCodec.MBX1_HOST_SELF;
            int metaFlags = 0;
            if (b instanceof InfestedBlock inf) {
                metaFlags |= HostCallCodec.BLOCK_META_INFESTED;
                Block host = inf.getHostBlock();
                if (host != null) {
                    hostSid = Block.getId(host.defaultBlockState());
                }
            }
            if (classifyPlantKind(b) != HostCallCodec.PLANT_NONE) {
                metaFlags |= HostCallCodec.BLOCK_META_PLANT;
            }
            if (b instanceof BonemealableBlock) {
                metaFlags |= HostCallCodec.BLOCK_META_BONEMEALABLE;
            }
            String clsName = b.getClass().getSimpleName();
            if (clsName.isEmpty()) {
                clsName = b.getClass().getName();
            }
            net.minecraft.world.level.material.MapColor mc = b.defaultMapColor();
            int mapColorId = mc != null ? (mc.id & 0x3F) : 0;
            blocks.add(new MbxBlockEntry(blockHash, blockItemHash, cloneItemHash, hostSid, clsName, metaFlags, mapColorId));
        }

        IdentityHashMap<Fluid, Integer> fluidIdxMap = new IdentityHashMap<>();
        ArrayList<MbxFluidEntry> fluids = new ArrayList<>();
        ArrayList<MbxStateEntry> states = new ArrayList<>(stateCount);
        ArrayList<MbxPlantEntry> plants = new ArrayList<>(256);

        for (int sid = 0; sid < stateCount; sid++) {
            BlockState st = Block.BLOCK_STATE_REGISTRY.byId(sid);
            if (st == null) {
                states.add(null);
                continue;
            }
            Block b = st.getBlock();
            Integer bidObj = blockIdMap.get(b);
            int bid = bidObj != null ? bidObj.intValue() : BuiltInRegistries.BLOCK.getId(b);
            if (bid < 0 || bid >= blockCount) {
                states.add(null);
                continue;
            }
            int sfl = HostCallCodec.MBX1_STATE_KNOWN;
            int fidx = 0;
            FluidState fs = st.getFluidState();
            if (fs != null && !fs.isEmpty()) {
                sfl |= HostCallCodec.MBX1_STATE_HAS_FLUID;
                if (fs.isSource()) {
                    sfl |= HostCallCodec.MBX1_STATE_FLUID_SOURCE;
                }
                Fluid fl = fs.getType();
                if (fl != null && fl != Fluids.EMPTY) {
                    Integer existing = fluidIdxMap.get(fl);
                    if (existing == null && fluids.size() < HostCallCodec.MBX1_MAX_FLUIDS) {
                        Identifier fk = BuiltInRegistries.FLUID.getKey(fl);
                        long fh = fk != null ? Xxh64.hash(fk.toString()) : 0L;
                        long bh = 0L;
                        try {
                            ResourceKey<Item> bucketKey = fl.getBucket();
                            if (bucketKey != null && !bucketKey.identifier().equals(Identifier.withDefaultNamespace("air"))) {
                                bh = Xxh64.hash(bucketKey.identifier().toString());
                            }
                        } catch (RuntimeException ignored) {
                            bh = 0L;
                        }
                        fluids.add(new MbxFluidEntry(fh, bh));
                        existing = Integer.valueOf(fluids.size());
                        fluidIdxMap.put(fl, existing);
                    }
                    if (existing != null) {
                        fidx = existing.intValue();
                    }
                }
            }
            int light = Math.clamp(st.getLightEmission(), 0, 15);
            states.add(new MbxStateEntry(bid, light, sfl, fidx));

            MbxPlantEntry pe = buildPlantEntry(sid, st, b, cropAgeProps);
            if (pe != null) {
                plants.add(pe);
            }
        }

        ArrayList<MbxItemMapEntry> itemMap = new ArrayList<>();
        for (Item item : BuiltInRegistries.ITEM) {
            if (item instanceof BlockItem bi) {
                Block b = bi.getBlock();
                if (b == null) {
                    continue;
                }
                long ih = itemHashOrZero(item);
                int dsid = Block.getId(b.defaultBlockState());
                if (ih != 0L && dsid >= 0 && dsid < stateCount) {
                    itemMap.add(new MbxItemMapEntry(ih, dsid));
                }
            }
        }
        return HostCallCodec.encodeMbx1(blocks, states, fluids, plants, itemMap);
    }

    private static int classifyPlantKind(Block b) {
        if (b instanceof CropBlock || Mc264CraftBlockOps.isMarrowCrop(b)) return HostCallCodec.PLANT_CROP;
        if (b instanceof CocoaBlock) return HostCallCodec.PLANT_COCOA;
        if (b instanceof NetherWartBlock) return HostCallCodec.PLANT_NETHER_WART;
        if (b instanceof SugarCaneBlock) return HostCallCodec.PLANT_SUGAR_CANE;
        if (b instanceof CactusBlock) return HostCallCodec.PLANT_CACTUS;
        if (b instanceof SweetBerryBushBlock) return HostCallCodec.PLANT_BERRY_BUSH;
        if (b instanceof PitcherCropBlock || b instanceof StemBlock) return HostCallCodec.PLANT_OTHER_AGED;
        return HostCallCodec.PLANT_NONE;
    }

    private static MbxPlantEntry buildPlantEntry(
        int sid,
        BlockState st,
        Block b,
        IdentityHashMap<CropBlock, IntegerProperty> cropAgeProps
    ) {
        int kind = classifyPlantKind(b);
        if (kind == HostCallCodec.PLANT_NONE) {
            return null;
        }
        boolean bonemeal = b instanceof BonemealableBlock;
        int age = 0;
        int maxAge = 0;
        boolean mature = false;
        int replantSid = 0;
        try {
            if (b instanceof CropBlock crop) {
                age = crop.getAge(st);
                maxAge = crop.getMaxAge();
                mature = crop.isMaxAge(st);
                IntegerProperty ageProp = findCropAgeProperty(crop, st, cropAgeProps);
                if (ageProp != null && st.hasProperty(ageProp)) {
                    int minVal = ageProp.getPossibleValues().getFirst().intValue();
                    replantSid = Block.getId(st.setValue(ageProp, Integer.valueOf(minVal)));
                } else {
                    BlockState s0 = crop.getStateForAge(0);
                    if (s0 != null && s0.getBlock() == crop) {
                        replantSid = Block.getId(s0);
                    }
                }
            } else if (Mc264CraftBlockOps.isMarrowCrop(b)) {
                IntegerProperty ageProp = Mc264CraftBlockOps.findAgeProperty(st);
                if (ageProp != null) {
                    age = st.getValue(ageProp).intValue();
                    int minVal = ageProp.getPossibleValues().getFirst().intValue();
                    maxAge = ageProp.getPossibleValues().getLast().intValue();
                    mature = age >= maxAge;
                    replantSid = Block.getId(st.setValue(ageProp, Integer.valueOf(minVal)));
                } else {
                    age = 0;
                    maxAge = 0;
                    mature = true;
                    replantSid = sid;
                }
            } else if (b instanceof CocoaBlock) {
                age = st.getValue(CocoaBlock.AGE);
                maxAge = CocoaBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(CocoaBlock.AGE, 0));
            } else if (b instanceof NetherWartBlock) {
                age = st.getValue(NetherWartBlock.AGE);
                maxAge = NetherWartBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(NetherWartBlock.AGE, 0));
            } else if (b instanceof SugarCaneBlock) {
                age = st.getValue(SugarCaneBlock.AGE);
                maxAge = 15;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(SugarCaneBlock.AGE, 0));
            } else if (b instanceof CactusBlock) {
                age = st.getValue(CactusBlock.AGE);
                maxAge = CactusBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(CactusBlock.AGE, 0));
            } else if (b instanceof SweetBerryBushBlock) {
                age = st.getValue(SweetBerryBushBlock.AGE);
                maxAge = SweetBerryBushBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(SweetBerryBushBlock.AGE, 1));
            } else if (b instanceof PitcherCropBlock) {
                age = st.getValue(PitcherCropBlock.AGE);
                maxAge = PitcherCropBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(PitcherCropBlock.AGE, 0));
            } else if (b instanceof StemBlock) {
                age = st.getValue(StemBlock.AGE);
                maxAge = StemBlock.MAX_AGE;
                mature = age >= maxAge;
                replantSid = Block.getId(st.setValue(StemBlock.AGE, 0));
            }
        } catch (RuntimeException ex) {
            return null;
        }
        int flags = (mature ? HostCallCodec.MBX1_PLANT_MATURE : 0)
            | (bonemeal ? HostCallCodec.MBX1_PLANT_BONEMEALABLE : 0);
        return new MbxPlantEntry(sid, replantSid, age, maxAge, kind, flags);
    }

    /** Zero-reflection detection of a {@link CropBlock}'s age property (including renamed properties). */
    private static IntegerProperty findCropAgeProperty(
        CropBlock crop,
        BlockState sample,
        IdentityHashMap<CropBlock, IntegerProperty> cache
    ) {
        if (cache.containsKey(crop)) {
            return cache.get(crop);
        }
        IntegerProperty found = null;
        try {
            BlockState s0 = crop.getStateForAge(0);
            BlockState s1 = crop.getStateForAge(1);
            if (s0 != null && s1 != null && s0.getBlock() == crop && s1.getBlock() == crop) {
                for (Property<?> p : s0.getProperties()) {
                    if (p instanceof IntegerProperty ip && !s0.getValue(ip).equals(s1.getValue(ip))) {
                        found = ip;
                        break;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            found = null;
        }
        if (found == null) {
            for (Property<?> p : sample.getProperties()) {
                if (p instanceof IntegerProperty ip && "age".equals(ip.getName())) {
                    found = ip;
                    break;
                }
            }
        }
        cache.put(crop, found);
        return found;
    }

    private static long itemHashOrZero(Item item) {
        if (item == null || item == Items.AIR) {
            return 0L;
        }
        Identifier k = BuiltInRegistries.ITEM.getKey(item);
        return k != null ? Xxh64.hash(k.toString()) : 0L;
    }

    // -----------------------------------------------------------------------
    // Synchronous FFM host_call dispatcher (Blood -> Java)
    // -----------------------------------------------------------------------

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (ad == null) {
            return HostCallCodec.HC_ERR_UNBOUND;
        }
        return switch (op) {
            case HostCallCodec.HC_BLOCK_PLACEMENT_STATE -> hcBlockPlacementState(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_PLACE_BLOCK_AS -> hcPlaceBlockAs(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_TOOL_CHECK -> hcBlockToolCheck(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_DESTROY_INFO -> hcBlockDestroyInfo(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_FEATURE_GET_BLOCK -> Mc264CustomFeatures.hcFeatureGetBlock(in, inLen, out, outCap);
            case HostCallCodec.HC_FEATURE_SET_BLOCK -> Mc264CustomFeatures.hcFeatureSetBlock(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_PLACE_FEATURE -> Mc264CustomFeatures.hcPlaceFeature(ad, in, inLen, out, outCap);
            default -> Mc264PortBeOps.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    private static int hcBlockPlacementState(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 48) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        int playerId = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        int face = in[20] & 0xFF;
        float hx = Float.intBitsToFloat(HostCallCodec.getLe32(in, 24));
        float hy = Float.intBitsToFloat(HostCallCodec.getLe32(in, 28));
        float hz = Float.intBitsToFloat(HostCallCodec.getLe32(in, 32));
        long itemHash = HostCallCodec.getLe64(in, 40);
        HostCallCodec.putLe32(out, 0, 0);
        HostCallCodec.putLe32(out, 4, 0);
        if (face > 5 || itemHash == 0L || !Float.isFinite(hx) || !Float.isFinite(hy) || !Float.isFinite(hz)) {
            return 8;
        }
        Level level = resolveLevelForCurrentThread(ad, dim);
        if (level == null) {
            return 8;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)) {
            return 8;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (!(item instanceof BlockItem bi)) {
            return 8;
        }
        Player player = resolvePlayerForLevel(level, playerId);
        Direction dir = Direction.from3DDataValue(face);
        ItemStack stack = new ItemStack(item);
        Vec3 loc = new Vec3(x + clamp01(hx), y + clamp01(hy), z + clamp01(hz));
        BlockHitResult hit = new BlockHitResult(loc, dir, pos, false);
        BlockPlaceContext ctx = new TargetBlockPlaceContext(level, player, InteractionHand.MAIN_HAND, stack, hit);
        if (!ctx.canPlace()) {
            return 8;
        }
        BlockState existing = level.getBlockState(pos);
        if (!existing.canBeReplaced(ctx)) {
            return 8;
        }
        BlockState placed = computePlacementState(bi, ctx, level, pos);
        if (placed == null || !placed.canSurvive(level, pos)) {
            return 8;
        }
        CollisionContext cc = player != null ? CollisionContext.of(player) : CollisionContext.empty();
        if (!level.isUnobstructed(placed, pos, cc)) {
            return 8;
        }
        HostCallCodec.putLe32(out, 0, 1);
        HostCallCodec.putLe32(out, 4, Block.getId(placed));
        return 8;
    }

    private static BlockState computePlacementState(BlockItem bi, BlockPlaceContext ctx, Level level, BlockPos pos) {
        BlockPlaceContext updated = bi.updatePlacementContext(ctx);
        if (updated == null) {
            return null;
        }
        if (bi instanceof StandingAndWallBlockItem) {
            IdentityHashMap<Block, Item> map = new IdentityHashMap<>(2);
            bi.registerBlocks(map, bi);
            Block wall = null;
            for (Block candidate : map.keySet()) {
                if (candidate != bi.getBlock()) {
                    wall = candidate;
                    break;
                }
            }
            if (wall != null) {
                BlockState wallState = wall.getStateForPlacement(updated);
                BlockState standState = bi.getBlock().getStateForPlacement(updated);
                for (Direction d : updated.getNearestLookingDirections()) {
                    if (d == Direction.UP) {
                        continue;
                    }
                    BlockState cand = d == Direction.DOWN ? standState : wallState;
                    if (cand != null && cand.canSurvive(level, pos)) {
                        return cand;
                    }
                }
                if (standState != null && standState.canSurvive(level, pos)) {
                    return standState;
                }
                return wallState;
            }
        }
        return bi.getBlock().getStateForPlacement(updated);
    }

    /**
     * Vanilla's Adventure mode rule from {@code ItemStack.useOn}: a player who may not build can still place an item whose
     * {@code minecraft:can_place_on} matches the block it goes against. The caller does not say which block that was, so any
     * of the six neighbors of {@code pos} counts.
     */
    static boolean mayPlaceInAdventure(LevelReader level, BlockPos pos, Item item, ItemStack... hands) {
        if (item == null || item == Items.AIR) {
            return false;
        }
        for (ItemStack held : hands) {
            if (!held.is(item)) {
                continue;
            }
            for (Direction dir : Direction.values()) {
                if (held.canPlaceOnBlockInAdventureMode(new BlockInWorld(level, pos.relative(dir), false))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int hcPlaceBlockAs(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 32) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return 1;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        int stateId = HostCallCodec.getLe32(in, 20);
        long itemHash = HostCallCodec.getLe64(in, 24);
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null || stateId == 0) {
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos) || !sl.getWorldBorder().isWithinBounds(pos) || !sl.isLoaded(pos)) {
            return 1;
        }
        ServerPlayer sp = null;
        if (playerId != 0) {
            sp = findServerPlayer(srv, playerId);
            if (sp == null || !sp.mayInteract(sl, pos)) {
                return 1;
            }
        }
        Item item = itemHash != 0L ? ad.resolveItemByHash(itemHash) : null;
        if (sp != null && !sp.mayBuild()
            && (sp.isSpectator() || !mayPlaceInAdventure(sl, pos, item, sp.getMainHandItem(), sp.getOffhandItem()))) {
            return 1;
        }
        BlockState state = ad.resolveBlockState(stateId, "place_block_as");
        if (state == null || state.isAir() || !state.canSurvive(sl, pos)) {
            return 1;
        }
        if (!sl.setBlock(pos, state, Block.UPDATE_ALL)) {
            return 1;
        }
        ItemStack stack = (item != null && item != Items.AIR) ? new ItemStack(item) : ItemStack.EMPTY;
        state.getBlock().setPlacedBy(sl, pos, state, sp, stack);
        if (sp != null && item != null && item != Items.AIR) {
            sp.awardStat(Stats.ITEM_USED.get(item));
        }
        out[0] = 1;
        return 1;
    }

    private static int hcBlockToolCheck(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 12) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        int playerId = HostCallCodec.getLe32(in, 0);
        int slot = HostCallCodec.getLe32(in, 4);
        int stateId = HostCallCodec.getLe32(in, 8);
        HostCallCodec.putLe32(out, 0, 0);
        BlockState state = ad.resolveBlockState(stateId, "block_tool_check");
        if (state == null) {
            return 4;
        }
        Player player = null;
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            player = findServerPlayer(srv, playerId);
        } else {
            ClientLookup cl = clientLookup;
            if (cl != null && cl.isClientThread()) {
                Player lp = cl.localPlayer();
                if (lp != null && (playerId == 0 || lp.getId() == playerId)) {
                    player = lp;
                }
            }
        }
        if (player == null) {
            return 4;
        }
        ItemStack stack;
        if (slot == HostCallCodec.TOOL_SLOT_MAINHAND) {
            stack = player.getMainHandItem();
        } else if (slot >= 0 && slot < player.getInventory().getContainerSize()) {
            stack = player.getInventory().getItem(slot);
        } else {
            return 4;
        }
        HostCallCodec.putLe32(out, 0, computeToolCheckMask(stack, state));
        return 4;
    }

    /**
     * Read-only handler for {@link HostCallCodec#HC_BLOCK_DESTROY_INFO}
     * ({@code WorldRead.block_destroy_info}). Evaluates vanilla
     * {@code Player.blockActionRestricted(level, pos, gameType)} and
     * {@code BlockState.getDestroyProgress(player, level, pos)} for a loaded block in the
     * player's own level without loading chunks, exposing NBT, or mutating world state.
     *
     * <p>On the server thread, resolves an explicit non-zero {@link ServerPlayer} entity ID and
     * refuses stopping/stopped servers. On the client thread (non-dedicated hosts only), accepts
     * {@code 0} ({@code LOCAL_PLAYER_ID}) or the local player's entity ID and reads
     * {@code MultiPlayerGameMode.getPlayerMode()} through {@link ClientLookup}.
     */
    static int hcBlockDestroyInfo(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.BLOCK_DESTROY_INFO_REQ_WIRE_BYTES
            || in.length < HostCallCodec.BLOCK_DESTROY_INFO_REQ_WIRE_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < HostCallCodec.BLOCK_DESTROY_INFO_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null) {
            return HostCallCodec.HC_ERR_UNBOUND;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);

        MinecraftServer srv = ad.server();
        Player player;
        Level level;
        GameType gameType;
        if (srv != null && srv.isSameThread()) {
            if (ad.isServerStoppingOrStopped() || playerId == 0 || srv.getPlayerList() == null) {
                out[0] = 0;
                return 1;
            }
            ServerPlayer sp = findServerPlayer(srv, playerId);
            if (sp == null || sp.isRemoved()) {
                out[0] = 0;
                return 1;
            }
            level = ad.levelForDim(dim);
            gameType = sp.gameMode != null ? sp.gameMode.getGameModeForPlayer() : null;
            player = sp;
        } else {
            HostCoreRuntime rt = ad.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            ClientLookup cl = clientLookup;
            if (cl == null || !cl.isClientThread()) {
                out[0] = 0;
                return 1;
            }
            Player lp = cl.localPlayer();
            if (lp == null || lp.isRemoved() || (playerId != 0 && lp.getId() != playerId)) {
                out[0] = 0;
                return 1;
            }
            level = cl.levelForDim(dim);
            gameType = cl.localPlayerGameMode();
            player = lp;
        }
        return encodeBlockDestroyInfo(player, level, gameType, new BlockPos(x, y, z), out, outCap);
    }

    /**
     * Evaluates and encodes {@link HostCallCodec#HC_BLOCK_DESTROY_INFO} for an already-resolved
     * {@code player}, {@code level}, {@code gameType}, and {@code pos} without loading chunks.
     * Returns {@code 1} with {@code out[0] == 0} when any precondition fails (missing/removed
     * player, null level or game type, mismatched {@code player.level() != level}, out-of-bounds
     * position, or unloaded/empty chunk).
     */
    static int encodeBlockDestroyInfo(
        Player player, Level level, GameType gameType, BlockPos pos, byte[] out, int outCap
    ) {
        if (out == null || outCap < HostCallCodec.BLOCK_DESTROY_INFO_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (player == null || player.isRemoved() || level == null || gameType == null || pos == null
            || player.level() != level || !level.isInWorldBounds(pos)) {
            out[0] = 0;
            return 1;
        }
        net.minecraft.world.level.chunk.ChunkSource cs = level.getChunkSource();
        if (cs == null) {
            out[0] = 0;
            return 1;
        }
        LevelChunk chunk = cs.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        BlockState state = chunk.getBlockState(pos);
        if (state == null) {
            out[0] = 0;
            return 1;
        }
        // Player.blockActionRestricted constructs BlockInWorld(level, pos, false) and only checks
        // the already-verified loaded chunk above; it never force-loads chunks.
        boolean restricted = player.blockActionRestricted(level, pos, gameType);
        float rawProgress = state.getDestroyProgress(player, level, pos);
        return HostCallCodec.encodeBlockDestroyInfo(out, 0, outCap, Block.getId(state), rawProgress, restricted);
    }

    /** Computes the {@code TOOL_CHECK_*} bitmask for an arbitrary {@code stack} and {@code state}. */
    static int computeToolCheckMask(ItemStack stack, BlockState state) {
        boolean needs = state.requiresCorrectToolForDrops();
        boolean correct = stack != null && !stack.isEmpty() && stack.isCorrectToolForDrops(state);
        float hardness = state.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        boolean breakable = Float.isFinite(hardness) && hardness >= 0.0f;
        boolean canHarvest = breakable && (!needs || correct);
        boolean fast = stack != null && !stack.isEmpty() && stack.getDestroySpeed(state) > 1.0f;
        int dmgPerBlock = 0;
        if (stack != null && !stack.isEmpty()) {
            net.minecraft.world.item.component.Tool tool = stack.get(net.minecraft.core.component.DataComponents.TOOL);
            if (tool != null && tool.damagePerBlock() > 0) {
                dmgPerBlock = Math.min(255, tool.damagePerBlock());
            }
        }
        return HostCallCodec.TOOL_CHECK_KNOWN
            | (canHarvest ? HostCallCodec.TOOL_CHECK_CAN_HARVEST : 0)
            | (correct ? HostCallCodec.TOOL_CHECK_ITEM_CORRECT : 0)
            | (needs ? HostCallCodec.TOOL_CHECK_NEEDS_TOOL : 0)
            | (fast ? HostCallCodec.TOOL_CHECK_FAST_TOOL : 0)
            | (dmgPerBlock << HostCallCodec.TOOL_CHECK_DAMAGE_SHIFT);
    }

    /** Filters {@code Abilities.instabuild} in {@code ServerPlayerGameMode.handleBlockBreakAction}. */
    public static boolean filterCreativeInstabuild(boolean original, ServerLevel level, BlockPos pos, Direction dir) {
        if (!original || level == null || pos == null || dir == null) return original;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return true;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasCreativeMiningOverrides()) return true;
        BlockState state = level.getBlockState(pos);
        int mode = Mc264CraftBlockOps.creativeBreakMode(rt, state, dir);
        if (mode != HostCoreRuntime.CREATIVE_BREAK) {
            Mc264CraftBlockOps.setActiveMineFace(pos, dir);
            return false;
        }
        return true;
    }

    /** Returns the active client level's {@link RegistryAccess} when on a client, or {@code null}. */
    static RegistryAccess clientRegistryAccess() {
        ClientLookup cl = clientLookup;
        if (cl == null) return null;
        Player p = cl.localPlayer();
        return p != null ? p.registryAccess() : null;
    }

    /** Returns {@code true} when a client lookup is installed and the caller is on the client thread. */
    static boolean isClientThread() {
        ClientLookup cl = clientLookup;
        return cl != null && cl.isClientThread();
    }

    /**
     * Returns the active client's local {@link Player} when called on the client thread and
     * {@code playerId} is {@code 0} ({@code LOCAL_PLAYER_ID}) or matches {@code lp.getId()},
     * or {@code null} otherwise.
     */
    static Player resolveClientLocalPlayer(int playerId) {
        ClientLookup cl = clientLookup;
        if (cl == null || !cl.isClientThread()) {
            return null;
        }
        Player lp = cl.localPlayer();
        if (lp != null && (playerId == 0 || lp.getId() == playerId)) {
            return lp;
        }
        return null;
    }

    static Level resolveLevelForCurrentThread(Mc264Adapter ad, int dim) {
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            return ad.levelForDim(dim);
        }
        ClientLookup cl = clientLookup;
        if (cl != null && cl.isClientThread()) {
            return cl.levelForDim(dim);
        }
        return null;
    }

    private static Player resolvePlayerForLevel(Level level, int playerId) {
        if (level instanceof ServerLevel sl) {
            return findServerPlayer(sl.getServer(), playerId);
        }
        ClientLookup cl = clientLookup;
        if (cl != null) {
            Player lp = cl.localPlayer();
            if (lp != null && (playerId == 0 || lp.getId() == playerId)) {
                return lp;
            }
        }
        return null;
    }

    static ServerPlayer findServerPlayer(MinecraftServer srv, int playerId) {
        if (srv == null) {
            return null;
        }
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (playerId == 0 || sp.getId() == playerId) {
                return sp;
            }
        }
        return null;
    }

    /** {@link BlockPlaceContext} exposing the protected constructor with {@code replaceClicked = true}. */
    private static final class TargetBlockPlaceContext extends BlockPlaceContext {
        TargetBlockPlaceContext(Level level, Player player, InteractionHand hand, ItemStack stack, BlockHitResult hit) {
            super(level, player, hand, stack, hit);
            this.replaceClicked = true;
        }
    }

    /** Minimal, non-loading {@link LevelReader} for static {@code getCloneItemStack} probing. */
    private static final class ProbeLevelReader implements LevelReader {
        private static final WorldBorder EMPTY_BORDER = new WorldBorder();
        private final RegistryAccess access;

        ProbeLevelReader(RegistryAccess access) {
            this.access = access;
        }

        @Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) { return null; }
        @SuppressWarnings("deprecation")
        @Override public boolean hasChunk(int x, int z) { return false; }
        @Override public int getHeight(Heightmap.Types type, int x, int z) { return 0; }
        @Override public int getSkyDarken() { return 0; }
        @Override public Holder<Biome> getUncachedBiome(int x, int y, int z) { return null; }
        @Override public boolean isClientSide() { return false; }
        @Override public int getSeaLevel() { return 63; }
        @Override public DimensionType dimensionType() { return null; }
        @Override public RegistryAccess registryAccess() { return access; }
        @Override public FeatureFlagSet enabledFeatures() { return FeatureFlagSet.of(); }
        @Override public EnvironmentAttributeReader environmentAttributes() { return null; }
        @Override public LevelLightEngine getLightEngine() { return null; }
        @Override public WorldBorder getWorldBorder() { return EMPTY_BORDER; }
        @Override public BlockGetter getChunkForCollisions(int x, int z) { return EmptyBlockGetter.INSTANCE; }
        @Override public List<VoxelShape> getEntityCollisions(Entity e, AABB box) { return List.of(); }
        @Override public Holder<Biome> getBiome(int x, int y, int z) { return null; }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) { return EmptyBlockGetter.INSTANCE.getBlockState(pos); }
        @Override public FluidState getFluidState(BlockPos pos) { return EmptyBlockGetter.INSTANCE.getFluidState(pos); }
        @Override public int getHeight() { return EmptyBlockGetter.INSTANCE.getHeight(); }
        @Override public int getMinY() { return EmptyBlockGetter.INSTANCE.getMinY(); }
    }
}