package com.marrow.mc264;

import com.marrow.bridge.MarrowCampfireAccess;
import com.marrow.bridge.MarrowTrialSpawnerStateDataAccess;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.ContainerTransfer;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.PortMirrorContainer;
import com.marrow.hostcore.Xxh64;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.Nameable;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.WorldlyContainerHolder;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoubleBlockCombiner;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawner;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerStateData;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.loot.LootTable;

/**
 * Server-safe synchronous host-call handlers for vanilla block-entity inspection,
 * container metadata, atomic {@code storage_transfer_ex}, comparator output,
 * sided weak/strong redstone, and mod item-port presence tracking.
 */
final class Mc264PortBeOps {
    private static final int MAX_TEXT_BYTES = 2048;

    private Mc264PortBeOps() {}

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_PORT_INFO -> hcPortInfo(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_CONTAINER_INFO -> hcContainerInfo(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_CONTAINER_NAME -> hcContainerName(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_CAMPFIRE_INFO -> hcCampfireInfo(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_TRIAL_SPAWNER_COOLDOWN_TICKS -> hcTrialSpawnerCooldownTicks(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_SIGN_IS_WAXED -> hcSignIsWaxed(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_CONTAINER_SLOT_GET -> hcContainerSlotGet(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_CONTAINER_SLOT_NAME -> hcContainerSlotName(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_ENTITY_INFO -> hcBlockEntityInfo(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_ENTITIES -> hcBlockEntities(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BEACON_LEVEL -> hcBeaconLevel(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_REDSTONE_SIGNAL -> hcRedstoneSignal(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_COMPARATOR_SIGNAL -> Mc264VirtualRedstone.hcComparatorSignal(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_STORAGE_TRANSFER_EX -> hcStorageTransferEx(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_REDSTONE_SET_SIDED -> hcRedstoneSetSided(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_MOD_ITEM_PORT_MARK -> hcModItemPortMark(ad, in, inLen, out, outCap);
            default -> Mc264CraftBlockOps.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    private record ResolvedContainer(
        Container container,
        BlockState state,
        BlockEntity primaryBe,
        BlockEntity partnerBe,
        BlockPos canonPos,
        boolean isDouble,
        boolean isSided,
        String lootTableId
    ) {
        boolean hasLootTable() {
            return lootTableId != null && !lootTableId.isEmpty();
        }
    }

    static ServerLevel serverLevelOnThread(Mc264Adapter ad, int dim) {
        if (ad == null) {
            return null;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return null;
        }
        return ad.levelForDim(dim);
    }

    private static BlockPos minPos(BlockPos a, BlockPos b) {
        if (a.getX() != b.getX()) return a.getX() < b.getX() ? a : b;
        if (a.getY() != b.getY()) return a.getY() < b.getY() ? a : b;
        return a.getZ() <= b.getZ() ? a : b;
    }

    private static String lootTableString(BlockEntity be) {
        if (be instanceof RandomizableContainer rc) {
            ResourceKey<LootTable> key = rc.getLootTable();
            if (key != null) {
                return key.identifier().toString();
            }
        }
        return "";
    }

    /**
     * Resolves a loaded vanilla (non-Marrow) block container without force-loading
     * neighbor chunks and without ever calling {@code getItem} or {@code unpackLootTable}.
     */
    private static ResolvedContainer resolveVanillaContainer(ServerLevel sl, BlockPos pos) {
        if (sl == null || !sl.isInWorldBounds(pos)) {
            return null;
        }
        LevelChunk chunk = sl.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            return null;
        }
        BlockState state = chunk.getBlockState(pos);
        if (state == null || state.isAir()) {
            return null;
        }
        Block block = state.getBlock();
        if (block instanceof MarrowBlockBases.MarrowBlockRef) {
            return null;
        }
        if (Mc264Adapter.isVanillaWorldlyContainerHolder(block)) {
            WorldlyContainer wc = ((WorldlyContainerHolder) block).getContainer(state, sl, pos);
            if (wc == null) {
                return null;
            }
            return new ResolvedContainer(wc, state, null, null, pos, false, true, "");
        }
        if (!state.hasBlockEntity()) {
            return null;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (!(be instanceof Container container) || be.isRemoved()) {
            return null;
        }
        String lootId = lootTableString(be);
        if (be instanceof ChestBlockEntity && block instanceof ChestBlock chestBlock) {
            BlockPos partnerPos = Mc264Adapter.connectedChestPartner(pos, state);
            if (partnerPos != null) {
                LevelChunk partnerChunk = sl.getChunkSource().getChunkNow(
                    partnerPos.getX() >> 4, partnerPos.getZ() >> 4
                );
                if (partnerChunk != null && !partnerChunk.isEmpty()) {
                    BlockEntity partnerBe = partnerChunk.getBlockEntity(
                        partnerPos, LevelChunk.EntityCreationType.CHECK
                    );
                    if (partnerBe instanceof ChestBlockEntity && !partnerBe.isRemoved()) {
                        if (lootId.isEmpty()) {
                            lootId = lootTableString(partnerBe);
                        }
                        Container combined = ChestBlock.getContainer(chestBlock, state, sl, pos, true);
                        if (combined != null) {
                            return new ResolvedContainer(
                                combined, state, be, partnerBe, minPos(pos, partnerPos),
                                true, combined instanceof WorldlyContainer, lootId
                            );
                        }
                    }
                }
            }
        }
        return new ResolvedContainer(
            container, state, be, null, pos, false, container instanceof WorldlyContainer, lootId
        );
    }

    static long itemHashOf(Item item) {
        if (item == null || item == Items.AIR) {
            return 0L;
        }
        Identifier id = BuiltInRegistries.ITEM.getKey(item);
        return id != null ? Xxh64.hash(id.toString()) : 0L;
    }

    // in: dim:i32, x:i32, y:i32, z:i32, face:u8 (17 B)
    // out: present:u8@0, slot_count:u16@1, flags:u8@3 (1=sided,2=multiblock),
    //      canon_x:i32@4, canon_y:i32@8, canon_z:i32@12, gen:u64@16 (24 B)
    private static int hcPortInfo(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 17) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 24) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int face = in[16] & 0xFF;
        if (!PortMirrorContainer.isValidSide(face)) {
            return 1;
        }
        ServerLevel sl = serverLevelOnThread(ad, dim);
        ResolvedContainer rc = resolveVanillaContainer(sl, new BlockPos(x, y, z));
        if (rc == null || rc.hasLootTable()) {
            return 1;
        }
        int slotCount;
        if (rc.container instanceof WorldlyContainer wc && face != PortMirrorContainer.FACE_NONE) {
            slotCount = wc.getSlotsForFace(Direction.from3DDataValue(face)).length;
        } else {
            slotCount = rc.container.getContainerSize();
        }
        if (slotCount < 0) slotCount = 0;
        if (slotCount > 0xFFFF) slotCount = 0xFFFF;
        int flags = (rc.isSided ? 1 : 0) | (rc.isDouble ? 2 : 0);
        out[0] = 1;
        HostCallCodec.putLe16(out, 1, slotCount);
        out[3] = (byte) flags;
        HostCallCodec.putLe32(out, 4, rc.canonPos.getX());
        HostCallCodec.putLe32(out, 8, rc.canonPos.getY());
        HostCallCodec.putLe32(out, 12, rc.canonPos.getZ());
        HostCallCodec.putLe64(out, 16, 0L);
        return 24;
    }

    // in: dim:i32, x:i32, y:i32, z:i32, player_id:u32 (20 B)
    // out: present:u8@0, pad:3, slot_count:u32@4, flags:u32@8, loot_len:u32@12, loot_utf8@16..
    private static int hcContainerInfo(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 16) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int playerId = HostCallCodec.getLe32(in, 16);
        ServerLevel sl = serverLevelOnThread(ad, dim);
        if (sl == null) {
            return 1;
        }
        ResolvedContainer rc = resolveVanillaContainer(sl, new BlockPos(x, y, z));
        if (rc == null) {
            return 1;
        }
        boolean locked = false;
        boolean canOpen = true;
        ServerPlayer sp = playerId != 0 ? Mc264BlockOps.findServerPlayer(sl.getServer(), playerId) : null;
        if (rc.primaryBe instanceof BaseContainerBlockEntity bc) {
            if (bc.isLocked()) {
                locked = true;
                // In 26.4.1 BaseContainerBlockEntity.canOpen only checks lockKey.canUnlock(player) (silent).
                canOpen = sp != null && bc.canOpen(sp);
            }
        }
        if (rc.partnerBe instanceof BaseContainerBlockEntity pbc) {
            if (pbc.isLocked()) {
                locked = true;
                canOpen = canOpen && sp != null && pbc.canOpen(sp);
            }
        }
        int flags = 0;
        if (rc.hasLootTable()) flags |= HostCallCodec.CONTAINER_FLAG_HAS_LOOT_TABLE;
        if (locked) flags |= HostCallCodec.CONTAINER_FLAG_LOCKED;
        if (canOpen) flags |= HostCallCodec.CONTAINER_FLAG_CAN_OPEN;
        if (rc.isDouble) flags |= HostCallCodec.CONTAINER_FLAG_IS_DOUBLE;
        if (rc.isSided) flags |= HostCallCodec.CONTAINER_FLAG_IS_SIDED;
        Container primaryContainer = rc.primaryBe instanceof Container c ? c : null;
        Container partnerContainer = rc.partnerBe instanceof Container c ? c : null;
        if (isContainerInUse(sl, rc.container, primaryContainer, partnerContainer)) {
            flags |= HostCallCodec.CONTAINER_FLAG_IN_USE;
        }

        int slotCount = Math.max(0, rc.container.getContainerSize());
        byte[] lootBytes = rc.hasLootTable()
            ? rc.lootTableId.getBytes(StandardCharsets.UTF_8)
            : new byte[0];
        int copyLen = Math.min(lootBytes.length, Math.min(MAX_TEXT_BYTES, outCap - 16));
        out[0] = 1;
        out[1] = 0;
        out[2] = 0;
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, slotCount);
        HostCallCodec.putLe32(out, 8, flags);
        HostCallCodec.putLe32(out, 12, lootBytes.length);
        if (copyLen > 0) {
            System.arraycopy(lootBytes, 0, out, 16, copyLen);
        }
        return 16 + copyLen;
    }

    /**
     * Returns {@code true} when any live, connected, non-removed {@link ServerPlayer} in {@code sl}
     * has a non-inventory menu open whose slots reference {@code target}, {@code primary}, or
     * {@code partner} (including either half of a {@link CompoundContainer} double chest).
     * Strictly read-only and allocation-free; never calls {@code getItem} or {@code unpackLootTable}.
     */
    static boolean isContainerInUse(
        ServerLevel sl,
        Container target,
        Container primary,
        Container partner
    ) {
        if (sl == null) {
            return false;
        }
        return isContainerInUse(sl.players(), target, primary, partner);
    }

    static boolean isContainerInUse(
        List<? extends ServerPlayer> players,
        Container target,
        Container primary,
        Container partner
    ) {
        if (players == null || players.isEmpty()
            || (target == null && primary == null && partner == null)) {
            return false;
        }
        for (int i = 0, n = players.size(); i < n; i++) {
            ServerPlayer player = players.get(i);
            if (player == null || player.isRemoved() || player.hasDisconnected() || !player.isAlive()) {
                continue;
            }
            AbstractContainerMenu menu = player.containerMenu;
            if (menu == null || menu == player.inventoryMenu) {
                continue;
            }
            if (menuUsesContainer(menu, target, primary, partner)) {
                return true;
            }
        }
        return false;
    }

    static boolean menuUsesContainer(
        AbstractContainerMenu menu,
        Container target,
        Container primary,
        Container partner
    ) {
        if (menu == null || menu.slots == null
            || (target == null && primary == null && partner == null)) {
            return false;
        }
        List<Slot> slots = menu.slots;
        Container lastSeen = null;
        for (int i = 0, n = slots.size(); i < n; i++) {
            Slot slot = slots.get(i);
            if (slot == null) {
                continue;
            }
            Container sc = slot.container;
            if (sc == null || sc == lastSeen) {
                continue;
            }
            lastSeen = sc;
            if (containerMatches(sc, target, primary, partner)) {
                return true;
            }
        }
        return false;
    }

    static boolean containerMatches(
        Container slotContainer,
        Container target,
        Container primary,
        Container partner
    ) {
        if (slotContainer == null) {
            return false;
        }
        if (slotContainer == target || slotContainer == primary || slotContainer == partner) {
            return true;
        }
        if (slotContainer instanceof CompoundContainer slotCompound) {
            if ((target != null && slotCompound.contains(target))
                || (primary != null && slotCompound.contains(primary))
                || (partner != null && slotCompound.contains(partner))) {
                return true;
            }
        }
        return target instanceof CompoundContainer targetCompound && targetCompound.contains(slotContainer);
    }

    /**
     * Matches vanilla {@code ChestBlock.MENU_PROVIDER_COMBINER} title selection for double chests
     * ({@code first} then {@code second}), returning {@code null} instead of the default
     * {@code container.chestDouble} translation when neither half has a custom name.
     */
    static final DoubleBlockCombiner.Combiner<ChestBlockEntity, Component> CHEST_CUSTOM_NAME_COMBINER =
        new DoubleBlockCombiner.Combiner<>() {
            @Override
            public Component acceptDouble(ChestBlockEntity first, ChestBlockEntity second) {
                if (first != null && !first.isRemoved() && first.hasCustomName() && first.getCustomName() != null) {
                    return first.getDisplayName();
                }
                if (second != null && !second.isRemoved() && second.hasCustomName() && second.getCustomName() != null) {
                    return second.getDisplayName();
                }
                return null;
            }

            @Override
            public Component acceptSingle(ChestBlockEntity single) {
                return singleContainerCustomName(single);
            }

            @Override
            public Component acceptNone() {
                return null;
            }
        };

    /**
     * Returns the custom name component of a single non-removed {@link Container} block entity
     * that implements {@link Nameable}, or {@code null} when unnamed or not a container.
     * Never reads items, unpacks loot tables, or serializes NBT.
     */
    static Component singleContainerCustomName(BlockEntity be) {
        if (!(be instanceof Container) || !(be instanceof Nameable nameable) || be.isRemoved()) {
            return null;
        }
        if (!nameable.hasCustomName()) {
            return null;
        }
        return nameable.getCustomName();
    }

    /**
     * Resolves the custom name component of a loaded vanilla (non-Marrow) block container without
     * force-loading neighbor chunks, reading items, unpacking loot tables, or serializing NBT.
     */
    static Component resolveContainerCustomName(ServerLevel sl, BlockPos pos) {
        if (sl == null || pos == null || !sl.isInWorldBounds(pos)) {
            return null;
        }
        LevelChunk chunk = sl.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            return null;
        }
        BlockState state = chunk.getBlockState(pos);
        if (state == null || state.isAir() || !state.hasBlockEntity()) {
            return null;
        }
        Block block = state.getBlock();
        if (block instanceof MarrowBlockBases.MarrowBlockRef) {
            return null;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (!(be instanceof Container) || be.isRemoved()) {
            return null;
        }
        if (be instanceof ChestBlockEntity && block instanceof ChestBlock chestBlock) {
            BlockPos partnerPos = Mc264Adapter.connectedChestPartner(pos, state);
            if (partnerPos != null && sl.isInWorldBounds(partnerPos)) {
                LevelChunk partnerChunk = sl.getChunkSource().getChunkNow(
                    partnerPos.getX() >> 4, partnerPos.getZ() >> 4
                );
                if (partnerChunk != null && !partnerChunk.isEmpty()) {
                    BlockEntity partnerBe = partnerChunk.getBlockEntity(
                        partnerPos, LevelChunk.EntityCreationType.CHECK
                    );
                    if (partnerBe instanceof ChestBlockEntity && !partnerBe.isRemoved()) {
                        return chestBlock.combine(state, sl, pos, true).apply(CHEST_CUSTOM_NAME_COMBINER);
                    }
                }
            }
        }
        return singleContainerCustomName(be);
    }

    /**
     * Encodes an optional container custom name using {@code encode_opt_str_resp} framing:
     * {@code 0} (1 B) when {@code name == null}, or {@code 1} + {@code len:u32_le} + plain UTF-8
     * (capped at {@link HostCallCodec#CONTAINER_NAME_MAX_BYTES} on a code-point boundary).
     */
    static int encodeContainerName(Component name, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (name == null) {
            out[0] = 0;
            return 1;
        }
        String plain = Mc264ItemDetails.componentPlain(name, HostCallCodec.CONTAINER_NAME_MAX_BYTES);
        byte[] utf8 = ItemDetailsCodec.encodeBoundedUtf8(plain, HostCallCodec.CONTAINER_NAME_MAX_BYTES);
        int need = 5 + utf8.length;
        if (outCap < need) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 1;
        HostCallCodec.putLe32(out, 1, utf8.length);
        if (utf8.length > 0) {
            System.arraycopy(utf8, 0, out, 5, utf8.length);
        }
        return need;
    }

    // in: dim:i32, x:i32, y:i32, z:i32 (16 B)
    // out: 0:u8 (1 B, absent) | 1:u8, len:u32_le, utf8[len] (5 + len B, len <= 512)
    private static int hcContainerName(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != HostCallCodec.CONTAINER_NAME_REQ_WIRE_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        ServerLevel sl = serverLevelOnThread(ad, dim);
        if (sl == null) {
            out[0] = 0;
            return 1;
        }
        Component name = resolveContainerCustomName(sl, new BlockPos(x, y, z));
        return encodeContainerName(name, out, outCap);
    }

    /**
     * Resolves a loaded, non-removed vanilla {@link CampfireBlockEntity} (normal or soul campfire)
     * without loading chunks, creating missing block entities, mutating state, or reading NBT.
     */
    static CampfireBlockEntity resolveCampfire(ServerLevel sl, BlockPos pos) {
        if (sl == null || pos == null || !sl.isInWorldBounds(pos)) {
            return null;
        }
        LevelChunk chunk = sl.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            return null;
        }
        BlockState state = chunk.getBlockState(pos);
        if (state == null || state.isAir() || !state.hasBlockEntity()) {
            return null;
        }
        if (state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef) {
            return null;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (!(be instanceof CampfireBlockEntity campfire) || campfire.isRemoved()) {
            return null;
        }
        return campfire;
    }

    /**
     * Encodes a single-tick 4-slot {@link CampfireBlockEntity} snapshot: {@code 0} (1 B) when
     * absent, removed, not a campfire, or lacking {@link MarrowCampfireAccess}; otherwise
     * {@code 1} + 4 x 32 B slots ({@code item_hash:u64, amount:i64, aux_val:u64,
     * cooking_progress:i32, cooking_time:i32}, 129 B total) in native {@code 0..4} order.
     * Empty slots encode as all zeros (discarding stale timers left by finished items);
     * non-empty slot timers are clamped to {@code >= 0}. Never mutates the block entity,
     * uses reflection, or serializes NBT.
     */
    static int encodeCampfireInfo(Mc264Adapter ad, BlockEntity be, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (!(be instanceof CampfireBlockEntity campfire)
            || campfire.isRemoved()
            || !(campfire instanceof MarrowCampfireAccess access)) {
            out[0] = 0;
            return 1;
        }
        List<ItemStack> items = campfire.getItems();
        int[] progress = access.marrow$getCookingProgress();
        int[] total = access.marrow$getCookingTime();
        if (items == null || progress == null || total == null
            || items.size() < HostCallCodec.CAMPFIRE_SLOTS
            || progress.length < HostCallCodec.CAMPFIRE_SLOTS
            || total.length < HostCallCodec.CAMPFIRE_SLOTS) {
            out[0] = 0;
            return 1;
        }
        if (outCap < HostCallCodec.CAMPFIRE_INFO_RESP_WIRE_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 1;
        for (int i = 0; i < HostCallCodec.CAMPFIRE_SLOTS; i++) {
            int off = 1 + i * HostCallCodec.CAMPFIRE_SLOT_WIRE_BYTES;
            ItemStack stack = items.get(i);
            long hash = 0L;
            int count = 0;
            if (stack != null && !stack.isEmpty()) {
                hash = itemHashOf(stack.getItem());
                count = stack.getCount();
            }
            if (hash == 0L || count <= 0) {
                HostCallCodec.putLe64(out, off, 0L);
                HostCallCodec.putLe64(out, off + 8, 0L);
                HostCallCodec.putLe64(out, off + 16, 0L);
                HostCallCodec.putLe32(out, off + 24, 0);
                HostCallCodec.putLe32(out, off + 28, 0);
                continue;
            }
            int metaId = stack.getComponentsPatch().isEmpty()
                ? ComponentInternBridge.META_ID_EMPTY
                : (ad != null ? ad.internItemStackMeta(stack) : ComponentInternBridge.META_ID_INVALID);
            HostCallCodec.putLe64(out, off, hash);
            HostCallCodec.putLe64(out, off + 8, count);
            HostCallCodec.putLe64(out, off + 16, Integer.toUnsignedLong(metaId));
            HostCallCodec.putLe32(out, off + 24, Math.max(0, progress[i]));
            HostCallCodec.putLe32(out, off + 28, Math.max(0, total[i]));
        }
        return HostCallCodec.CAMPFIRE_INFO_RESP_WIRE_BYTES;
    }

    // in: dim:i32, x:i32, y:i32, z:i32 (16 B)
    // out: 0:u8 (1 B, absent) | 1:u8, 4 * CampfireSlot(32 B) (129 B)
    private static int hcCampfireInfo(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != HostCallCodec.CAMPFIRE_INFO_REQ_WIRE_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        ServerLevel sl = serverLevelOnThread(ad, dim);
        if (sl == null) {
            out[0] = 0;
            return 1;
        }
        CampfireBlockEntity campfire = resolveCampfire(sl, new BlockPos(x, y, z));
        return encodeCampfireInfo(ad, campfire, out, outCap);
    }

    /**
     * Resolves a loaded, non-removed {@link SignBlockEntity} (including
     * {@code HangingSignBlockEntity}) on either a server or client {@link Level} without loading
     * chunks, creating missing block entities, reading NBT or sign text, or mutating state.
     */
    static SignBlockEntity resolveSign(Level lvl, BlockPos pos) {
        if (lvl == null || pos == null || !lvl.isInWorldBounds(pos)) {
            return null;
        }
        LevelChunk chunk = lvl.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            return null;
        }
        BlockState state = chunk.getBlockState(pos);
        if (state == null || state.isAir() || !state.hasBlockEntity()) {
            return null;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (!(be instanceof SignBlockEntity sign) || sign.isRemoved()) {
            return null;
        }
        return sign;
    }

    /**
     * Encodes {@link SignBlockEntity#isWaxed()} into {@code out[0..outCap)}: {@code 0} (1 B) when
     * null, removed, or not a {@link SignBlockEntity}; otherwise {@code 1, 0|1} (2 B). Never reads
     * sign text, serializes NBT, uses reflection, or mutates state.
     */
    static int encodeSignIsWaxed(BlockEntity be, byte[] out, int outCap) {
        if (out == null || outCap < HostCallCodec.SIGN_IS_WAXED_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (!(be instanceof SignBlockEntity sign) || sign.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        out[1] = (byte) (sign.isWaxed() ? 1 : 0);
        return HostCallCodec.SIGN_IS_WAXED_RESP_WIRE_BYTES;
    }

    // in: dim:i32, x:i32, y:i32, z:i32 (16 B)
    // out: 0:u8 (1 B, absent) | 1:u8, waxed:u8 (0|1) (2 B)
    private static int hcSignIsWaxed(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != HostCallCodec.SIGN_IS_WAXED_REQ_WIRE_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < HostCallCodec.SIGN_IS_WAXED_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null) {
            out[0] = 0;
            return 1;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        Level lvl;
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            if (ad.isServerStoppingOrStopped()) {
                out[0] = 0;
                return 1;
            }
            lvl = ad.levelForDim(dim);
        } else {
            HostCoreRuntime rt = ad.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            lvl = Mc264BiomeClimate.clientLevelOnClientThread(dim);
        }
        if (lvl == null) {
            out[0] = 0;
            return 1;
        }
        SignBlockEntity sign = resolveSign(lvl, new BlockPos(x, y, z));
        return encodeSignIsWaxed(sign, out, outCap);
    }

    /**
     * Computes {@code endsAt - now} when strictly within {@code 1..=Integer.MAX_VALUE}, or returns
     * {@code 0} when expired or unrepresentable as a positive {@code int}. Overflow-safe for all
     * signed 64-bit {@code (endsAt, now)} pairs, including negative {@code now}.
     */
    static int computeRemainingCooldownTicks(long endsAt, long now) {
        if (endsAt <= now) {
            return 0;
        }
        if (now < 0L) {
            // now <= -1, so now + Integer.MAX_VALUE cannot overflow Long.MAX_VALUE.
            if (endsAt > now + Integer.MAX_VALUE) {
                return 0;
            }
            return (int) (endsAt - now);
        }
        long diff = endsAt - now;
        if (diff > Integer.MAX_VALUE) {
            return 0;
        }
        return (int) diff;
    }

    /**
     * Resolves a loaded, non-removed vanilla {@link TrialSpawnerBlockEntity} without loading
     * chunks, creating missing block entities, mutating state, or reading NBT.
     */
    static TrialSpawnerBlockEntity resolveTrialSpawner(ServerLevel sl, BlockPos pos) {
        if (sl == null || pos == null || !sl.isInWorldBounds(pos)) {
            return null;
        }
        LevelChunk chunk = sl.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || chunk.isEmpty()) {
            return null;
        }
        BlockState state = chunk.getBlockState(pos);
        if (state == null || state.isAir() || !state.hasBlockEntity()) {
            return null;
        }
        if (state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef) {
            return null;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (!(be instanceof TrialSpawnerBlockEntity spawnerBe) || spawnerBe.isRemoved()) {
            return null;
        }
        return spawnerBe;
    }

    /**
     * Encodes the remaining cooldown ticks of a loaded {@link TrialSpawnerBlockEntity}: {@code 0}
     * (1 B) when absent, removed, not a trial spawner, not in {@link TrialSpawnerState#COOLDOWN},
     * unable to spawn in {@code sl}, lacking {@link MarrowTrialSpawnerStateDataAccess}, expired, or
     * outside {@code 1..=Integer.MAX_VALUE}; otherwise {@code 1} + {@code ticks:i32} LE (5 B).
     * Never mutates the spawner, exposes spawn configuration, uses reflection, or serializes NBT.
     */
    static int encodeTrialSpawnerCooldownTicks(ServerLevel sl, BlockEntity be, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (sl == null || !(be instanceof TrialSpawnerBlockEntity spawnerBe) || spawnerBe.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        TrialSpawner spawner = spawnerBe.getTrialSpawner();
        if (spawner == null || spawner.getState() != TrialSpawnerState.COOLDOWN) {
            out[0] = 0;
            return 1;
        }
        TrialSpawnerStateData data = spawner.getStateData();
        if (!(data instanceof MarrowTrialSpawnerStateDataAccess access)) {
            out[0] = 0;
            return 1;
        }
        if (!spawner.canSpawnInLevel(sl)) {
            out[0] = 0;
            return 1;
        }
        int remaining = computeRemainingCooldownTicks(access.marrow$getCooldownEndsAt(), sl.getGameTime());
        if (remaining <= 0) {
            out[0] = 0;
            return 1;
        }
        if (outCap < HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_RESP_WIRE_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 1;
        HostCallCodec.putLe32(out, 1, remaining);
        return HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_RESP_WIRE_BYTES;
    }

    // in: dim:i32, x:i32, y:i32, z:i32 (16 B)
    // out: 0:u8 (1 B, absent) | 1:u8, ticks:i32 (5 B, strictly positive)
    private static int hcTrialSpawnerCooldownTicks(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null
            || inLen != HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_REQ_WIRE_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        ServerLevel sl = serverLevelOnThread(ad, dim);
        if (sl == null) {
            out[0] = 0;
            return 1;
        }
        TrialSpawnerBlockEntity spawnerBe = resolveTrialSpawner(sl, new BlockPos(x, y, z));
        return encodeTrialSpawnerCooldownTicks(sl, spawnerBe, out, outCap);
    }

    // in: dim:i32, x:i32, y:i32, z:i32, slot:u16 (18 B)
    // out: item_hash:u64@0, amount:i64@8, aux_val:u64@16 (24 B)
    private static int hcContainerSlotGet(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 18) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 24) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe64(out, 0, 0L);
        HostCallCodec.putLe64(out, 8, 0L);
        HostCallCodec.putLe64(out, 16, 0L);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int slot = HostCallCodec.getLe16(in, 16);
        ServerLevel sl = serverLevelOnThread(ad, dim);
        ResolvedContainer rc = resolveVanillaContainer(sl, new BlockPos(x, y, z));
        if (rc == null || rc.hasLootTable()) {
            return 24;
        }
        if (slot < 0 || slot >= rc.container.getContainerSize()) {
            return 24;
        }
        ItemStack stack = rc.container.getItem(slot);
        if (stack == null || stack.isEmpty()) {
            return 24;
        }
        long hash = itemHashOf(stack.getItem());
        if (hash == 0L) {
            return 24;
        }
        int metaId = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(stack);
        HostCallCodec.putLe64(out, 0, hash);
        HostCallCodec.putLe64(out, 8, stack.getCount());
        HostCallCodec.putLe64(out, 16, Integer.toUnsignedLong(metaId));
        return 24;
    }

    // in: dim:i32, x:i32, y:i32, z:i32, slot:u16 (18 B)
    // out: total_len:i32@0 (-1 when absent/empty/loot), utf8@4..
    private static int hcContainerSlotName(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 18) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe32(out, 0, -1);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int slot = HostCallCodec.getLe16(in, 16);
        ServerLevel sl = serverLevelOnThread(ad, dim);
        ResolvedContainer rc = resolveVanillaContainer(sl, new BlockPos(x, y, z));
        if (rc == null || rc.hasLootTable() || slot < 0 || slot >= rc.container.getContainerSize()) {
            return 4;
        }
        ItemStack stack = rc.container.getItem(slot);
        if (stack == null || stack.isEmpty()) {
            return 4;
        }
        String name = stack.getHoverName().getString();
        byte[] utf8 = name != null ? name.getBytes(StandardCharsets.UTF_8) : new byte[0];
        int copyLen = Math.min(utf8.length, Math.min(MAX_TEXT_BYTES, outCap - 4));
        HostCallCodec.putLe32(out, 0, utf8.length);
        if (copyLen > 0) {
            System.arraycopy(utf8, 0, out, 4, copyLen);
        }
        return 4 + copyLen;
    }

    // in: dim:i32, x:i32, y:i32, z:i32 (16 B)
    // out: present:u8@0, pad:7, BlockEntityInfo(64 B)@8..72, text_utf8@72..
    private static int hcBlockEntityInfo(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 72) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        ServerLevel sl = serverLevelOnThread(ad, dim);
        if (sl == null) {
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos)) {
            return 1;
        }
        LevelChunk chunk = sl.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null || chunk.isEmpty()) {
            return 1;
        }
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (be == null || be.isRemoved()) {
            return 1;
        }
        Identifier typeKey = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
        String typeId = typeKey != null ? typeKey.toString() : "";
        long typeHash = typeId.isEmpty() ? 0L : Xxh64.hash(typeId);
        int kind = HostCallCodec.BE_KIND_OTHER;
        int flags = Mc264EntityControl.hasServerTicker(sl, be) ? HostCallCodec.BE_FLAG_HAS_TICKER : 0;
        int d0 = 0, d1 = 0, d2 = 0, d3 = 0;
        long extraHash = 0L;
        long extraHash2 = 0L;
        int extraMetaId = 0;
        String detail = "";

        if (be instanceof BrewingStandBlockEntity bs) {
            kind = HostCallCodec.BE_KIND_BREWING_STAND;
            CompoundTag tag = bs.saveCustomOnly(sl.registryAccess());
            d0 = tag.getIntOr("BrewTime", 0);
            d1 = tag.getIntOr("total_brew_time", 0);
            d2 = tag.getIntOr("Fuel", 0);
            d3 = tag.getIntOr("total_fuel", 0);
            if (d0 > 0) flags |= HostCallCodec.BE_FLAG_ACTIVE;
        } else if (be instanceof AbstractFurnaceBlockEntity fn) {
            kind = HostCallCodec.BE_KIND_FURNACE;
            CompoundTag tag = fn.saveCustomOnly(sl.registryAccess());
            d0 = tag.getIntOr("lit_time_remaining", 0);
            d1 = tag.getIntOr("lit_total_time", 0);
            d2 = tag.getIntOr("cooking_time_spent", 0);
            d3 = tag.getIntOr("cooking_total_time", 0);
            if (d0 > 0) flags |= HostCallCodec.BE_FLAG_ACTIVE;
        } else if (be instanceof SpawnerBlockEntity sp) {
            kind = HostCallCodec.BE_KIND_SPAWNER;
            CompoundTag tag = sp.saveCustomOnly(sl.registryAccess());
            d0 = tag.getShortOr("Delay", (short) 0);
            d1 = tag.getShortOr("MinSpawnDelay", (short) 0);
            d2 = tag.getShortOr("MaxSpawnDelay", (short) 0);
            d3 = tag.getShortOr("SpawnCount", (short) 0);
            String entId = tag.getCompoundOrEmpty("SpawnData").getCompoundOrEmpty("entity").getStringOr("id", "");
            if (!entId.isEmpty()) {
                detail = entId;
                extraHash = Xxh64.hash(entId);
            }
        } else if (be instanceof SkullBlockEntity sk) {
            kind = HostCallCodec.BE_KIND_SKULL;
            ResolvableProfile prof = sk.getOwnerProfile();
            if (prof != null) {
                detail = prof.name().orElse("");
            }
        } else if (be instanceof BeehiveBlockEntity bh) {
            kind = HostCallCodec.BE_KIND_BEEHIVE;
            BlockState st = chunk.getBlockState(pos);
            d0 = bh.getOccupantCount();
            d1 = BeehiveBlockEntity.getHoneyLevel(st);
            boolean sedated = bh.isSedated();
            d2 = sedated ? 1 : 0;
            if (sedated) flags |= HostCallCodec.BE_FLAG_ACTIVE;
        } else if (be instanceof JukeboxBlockEntity jb) {
            kind = HostCallCodec.BE_KIND_JUKEBOX;
            ItemStack disc = jb.getTheItem();
            boolean playing = jb.getSongPlayer() != null && jb.getSongPlayer().isPlaying();
            long ticks = jb.getSongPlayer() != null ? jb.getSongPlayer().getTicksSinceSongStarted() : 0L;
            d0 = (disc != null && !disc.isEmpty()) ? disc.getCount() : 0;
            d1 = playing ? 1 : 0;
            d2 = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, ticks));
            if (disc != null && !disc.isEmpty()) {
                extraHash = itemHashOf(disc.getItem());
                extraMetaId = disc.getComponentsPatch().isEmpty()
                    ? ComponentInternBridge.META_ID_EMPTY
                    : ad.internItemStackMeta(disc);
            }
            if (playing) flags |= HostCallCodec.BE_FLAG_ACTIVE;
        } else if (be instanceof BeaconBlockEntity bcn) {
            kind = HostCallCodec.BE_KIND_BEACON;
            int sections = bcn.getBeamSections().size();
            CompoundTag tag = bcn.saveCustomOnly(sl.registryAccess());
            int rawLevels = Math.max(0, Math.min(4, tag.getIntOr("Levels", 0)));
            int activeLevel = sections > 0 ? rawLevels : 0;
            d0 = activeLevel;
            d1 = rawLevels;
            d2 = sections;
            String prim = tag.getStringOr("primary_effect", "");
            String sec = tag.getStringOr("secondary_effect", "");
            if (!prim.isEmpty()) extraHash = Xxh64.hash(prim);
            if (!sec.isEmpty()) extraHash2 = Xxh64.hash(sec);
            if (sections > 0) flags |= HostCallCodec.BE_FLAG_ACTIVE;
        }

        byte[] typeBytes = typeId.getBytes(StandardCharsets.UTF_8);
        byte[] detailBytes = detail.isEmpty() ? new byte[0] : detail.getBytes(StandardCharsets.UTF_8);
        if (detailBytes.length > 0) {
            flags |= HostCallCodec.BE_FLAG_HAS_DETAIL;
        }
        int totalTextLen = detailBytes.length > 0
            ? typeBytes.length + 1 + detailBytes.length
            : typeBytes.length;

        out[0] = 1;
        for (int i = 1; i < 8; i++) out[i] = 0;
        HostCallCodec.putLe64(out, 8, typeHash);
        HostCallCodec.putLe32(out, 16, kind);
        HostCallCodec.putLe32(out, 20, flags);
        HostCallCodec.putLe32(out, 24, d0);
        HostCallCodec.putLe32(out, 28, d1);
        HostCallCodec.putLe32(out, 32, d2);
        HostCallCodec.putLe32(out, 36, d3);
        HostCallCodec.putLe64(out, 40, extraHash);
        HostCallCodec.putLe64(out, 48, extraHash2);
        HostCallCodec.putLe32(out, 56, extraMetaId);
        HostCallCodec.putLe32(out, 60, typeBytes.length);
        HostCallCodec.putLe32(out, 64, detailBytes.length);
        HostCallCodec.putLe32(out, 68, totalTextLen);

        int room = Math.min(MAX_TEXT_BYTES, outCap - 72);
        int written = 0;
        if (room > 0 && typeBytes.length > 0) {
            int n = Math.min(room, typeBytes.length);
            System.arraycopy(typeBytes, 0, out, 72, n);
            written += n;
        }
        if (detailBytes.length > 0 && written < room) {
            out[72 + written] = (byte) '\n';
            written++;
            if (written < room) {
                int n = Math.min(room - written, detailBytes.length);
                System.arraycopy(detailBytes, 0, out, 72 + written, n);
                written += n;
            }
        }
        return 72 + written;
    }

    // in: dim:i32, cx:i32, cz:i32, offset:u32, max_out:u32 (20 B)
    // out: count:u32@0, BlockEntityPos(x:i32, y:i32, z:i32, state_id:u32)[count]@4..
    private static int hcBlockEntities(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != HostCallCodec.BLOCK_ENTITIES_REQ_WIRE_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (outCap < 4 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        HostCallCodec.putLe32(out, 0, 0);
        int dim = HostCallCodec.getLe32(in, 0);
        int cx = HostCallCodec.getLe32(in, 4);
        int cz = HostCallCodec.getLe32(in, 8);
        long offset = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 12));
        long maxOutRaw = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 16));
        int fit = (outCap - 4) / HostCallCodec.BLOCK_ENTITY_POS_WIRE_BYTES;
        int maxOut = (int) Math.min(maxOutRaw, Math.min(HostCallCodec.BLOCK_ENTITIES_MAX_BATCH, fit));
        if (ad == null || maxOut <= 0) {
            return 4;
        }
        if (cx < -0x0800_0000 || cx > 0x07FF_FFFF || cz < -0x0800_0000 || cz > 0x07FF_FFFF) {
            return 4;
        }
        Level lvl = Mc264BlockOps.resolveLevelForCurrentThread(ad, dim);
        if (lvl == null) {
            return 4;
        }
        LevelChunk chunk = resolveLoadedChunkForRead(ad, lvl, cx, cz);
        if (chunk == null || chunk.isEmpty()) {
            return 4;
        }
        return encodeChunkBlockEntities(chunk, cx, cz, offset, maxOut, out, outCap);
    }

    /**
     * Resolves an already-loaded {@link LevelChunk} on the owning thread without ever triggering
     * synchronous chunk loading or generation. During {@code HOOK_CHUNK_GEN}, returns the active
     * promoting chunk when {@code (lvl, cx, cz)} matches it.
     */
    private static LevelChunk resolveLoadedChunkForRead(Mc264Adapter ad, Level lvl, int cx, int cz) {
        if (lvl instanceof ServerLevel) {
            LevelChunk target = ad.activeChunkGenTarget();
            if (target != null && target.getLevel() == lvl) {
                ChunkPos tp = target.getPos();
                if (tp.x() == cx && tp.z() == cz) {
                    return target;
                }
            }
        }
        return lvl.getChunkSource().getChunkNow(cx, cz);
    }

    /**
     * Encodes one deterministic ascending {@code (y, z, x)} page of block entities in {@code chunk}
     * without mutating {@code blockEntities} or promoting {@code pendingBlockEntities}.
     */
    static int encodeChunkBlockEntities(
        LevelChunk chunk,
        int cx,
        int cz,
        long offset,
        int maxOut,
        byte[] out,
        int outCap
    ) {
        if (chunk == null || chunk.isEmpty()) {
            if (out == null || outCap < 4 || out.length < outCap) {
                return HostCallCodec.HC_ERR_TOO_SMALL;
            }
            HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        return encodeBlockEntitiesFromMaps(
            cx, cz, chunk.getBlockEntitiesPos(), chunk.getBlockEntities(),
            chunk::getBlockState, offset, maxOut, out, outCap
        );
    }

    /**
     * Pure read-only collector backing {@link #encodeChunkBlockEntities}. Never calls
     * {@code LevelChunk.getBlockEntity(pos, ...)} because even {@code CHECK} promotes pending
     * entries and removes {@code isRemoved()} entries from the chunk map.
     */
    static int encodeBlockEntitiesFromMaps(
        int cx,
        int cz,
        Set<BlockPos> allPos,
        Map<BlockPos, BlockEntity> blockEntities,
        Function<BlockPos, BlockState> stateAt,
        long offset,
        int maxOut,
        byte[] out,
        int outCap
    ) {
        if (out == null || outCap < 4 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        HostCallCodec.putLe32(out, 0, 0);
        if (allPos == null || blockEntities == null || stateAt == null || allPos.isEmpty() || maxOut <= 0) {
            return 4;
        }
        if (offset < 0L || offset >= allPos.size()) {
            return 4;
        }
        int cap = Math.min(allPos.size(), HostCallCodec.BLOCK_ENTITIES_SORT_INDEX_LIMIT);
        long[] sortKeys = new long[cap];
        int[] stateIds = new int[cap];
        int count = 0;
        for (BlockPos pos : allPos) {
            if (pos == null) {
                continue;
            }
            int x = pos.getX();
            int z = pos.getZ();
            if ((x >> 4) != cx || (z >> 4) != cz) {
                continue;
            }
            BlockEntity be = blockEntities.get(pos);
            BlockState state;
            if (be != null) {
                if (be.isRemoved()) {
                    continue;
                }
                state = stateAt.apply(pos);
            } else {
                // Pending (unpromoted) entry: include only while the live block still expects a BE.
                state = stateAt.apply(pos);
                if (state == null || !state.hasBlockEntity()) {
                    continue;
                }
            }
            if (count >= cap) {
                break;
            }
            stateIds[count] = Block.getId(state);
            sortKeys[count] = HostCallCodec.packChunkBlockEntitySortKey(x, pos.getY(), z, count);
            count++;
        }
        return HostCallCodec.encodeChunkBlockEntitiesPage(
            cx, cz, sortKeys, stateIds, count, offset, maxOut, out, outCap
        );
    }

    // in: dim:i32, x:i32, y:i32, z:i32 (16 B) -> out: level:i32 (-1 if not loaded beacon, 0..4)
    private static int hcBeaconLevel(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe32(out, 0, -1);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        Level lvl = Mc264BlockOps.resolveLevelForCurrentThread(ad, dim);
        if (lvl == null) {
            return 4;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInWorldBounds(pos) || !lvl.hasChunk(x >> 4, z >> 4)) {
            return 4;
        }
        BlockEntity be = lvl.getBlockEntity(pos);
        if (!(be instanceof BeaconBlockEntity bcn) || be.isRemoved()) {
            return 4;
        }
        if (bcn.getBeamSections().isEmpty()) {
            HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        CompoundTag tag = bcn.saveCustomOnly(lvl.registryAccess());
        int levels = Math.max(0, Math.min(4, tag.getIntOr("Levels", 0)));
        HostCallCodec.putLe32(out, 0, levels);
        return 4;
    }

    // in: dim:i32, x:i32, y:i32, z:i32, face:u8 (17 B) -> out: weak:u8, strong:u8 (2 B)
    private static int hcRedstoneSignal(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 17) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 2) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        out[1] = 0;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int face = in[16] & 0xFF;
        if (!PortMirrorContainer.isValidSide(face)) {
            return 2;
        }
        Level lvl = Mc264BlockOps.resolveLevelForCurrentThread(ad, dim);
        if (lvl == null) {
            return 2;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInWorldBounds(pos) || !lvl.hasChunk(x >> 4, z >> 4)) {
            return 2;
        }
        int weak = 0;
        int strong = 0;
        if (face == PortMirrorContainer.FACE_NONE) {
            for (Direction d : Direction.values()) {
                weak = Math.max(weak, lvl.getSignal(pos, d));
                strong = Math.max(strong, lvl.getDirectSignal(pos, d));
            }
        } else {
            // SignalGetter queries take the direction pointing from the neighbor into pos.
            Direction queryDir = Direction.from3DDataValue(face).getOpposite();
            weak = lvl.getSignal(pos, queryDir);
            strong = lvl.getDirectSignal(pos, queryDir);
        }
        out[0] = (byte) Math.max(0, Math.min(15, weak));
        out[1] = (byte) Math.max(0, Math.min(15, strong));
        return 2;
    }

    // in: dim:i32@0, x:i32@4, y:i32@8, z:i32@12, face:u8@16, simulate:u8@17,
    //     slot:u16@18, keep_per_slot:u16@20, pad:u16@22, item_hash:u64@24,
    //     meta_id:u32@32, pad2:u32@36, signed_delta:i64@40 (48 B)
    // out: moved:i64@0 (8 B)
    private static int hcStorageTransferEx(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 48) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe64(out, 0, 0L);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int face = in[16] & 0xFF;
        boolean simulate = in[17] != 0;
        int reqSlot = HostCallCodec.getLe16(in, 18);
        int keepPerSlot = HostCallCodec.getLe16(in, 20);
        long itemHash = HostCallCodec.getLe64(in, 24);
        int metaId = HostCallCodec.getLe32(in, 32);
        long delta = HostCallCodec.getLe64(in, 40);
        if (delta == 0L || itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID
            || !PortMirrorContainer.isValidSide(face)) {
            return 8;
        }
        ServerLevel sl = serverLevelOnThread(ad, dim);
        BlockPos pos = new BlockPos(x, y, z);
        ResolvedContainer rc = resolveVanillaContainer(sl, pos);
        if (rc == null || rc.hasLootTable()) {
            return 8;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            return 8;
        }
        ItemStack template = ad.buildItemStack(item, itemHash, 1, metaId, "STORAGE_TRANSFER_EX_META");
        if (template == null || template.isEmpty()) {
            return 8;
        }
        Direction dir = face == PortMirrorContainer.FACE_NONE ? null : Direction.from3DDataValue(face);
        final Container target = rc.container;
        int[] slots = Mc264Adapter.accessibleSlots(target, dir);
        if (reqSlot != HostCallCodec.STORAGE_SLOT_ANY) {
            boolean found = false;
            for (int s : slots) {
                if (s == reqSlot) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return 8;
            }
            slots = new int[] { reqSlot };
        }
        long moved = applyContainerDelta(target, dir, slots, template, delta, keepPerSlot, simulate);
        if (!simulate && moved != 0L && ad.runtime().isPortMirrorActive()) {
            ad.markContainerPortDirty(dim, pos, rc.state);
            ad.reconcilePortMirror(dim, x, y, z, face, dir, target);
        }
        HostCallCodec.putLe64(out, 0, moved);
        return 8;
    }

    /** Shared atomic insert/extract helper over a vanilla {@link Container} (preserves components). */
    static long applyContainerDelta(
        Container target,
        Direction dir,
        int[] slots,
        ItemStack template,
        long delta,
        int keepPerSlot,
        boolean simulate
    ) {
        ContainerTransfer.ExternalSlotView view = new ContainerTransfer.ExternalSlotView() {
            @Override
            public boolean isEmpty(int slot) {
                return target.getItem(slot).isEmpty();
            }

            @Override
            public boolean matchesTemplate(int slot) {
                return ItemStack.isSameItemSameComponents(target.getItem(slot), template);
            }

            @Override
            public int count(int slot) {
                return target.getItem(slot).getCount();
            }

            @Override
            public int maxStack(int slot) {
                ItemStack cur = target.getItem(slot);
                ItemStack ref = cur.isEmpty() ? template : cur;
                return Math.min(target.getMaxStackSize(ref), ref.getMaxStackSize());
            }

            @Override
            public boolean canInsert(int slot) {
                if (!target.canPlaceItem(slot, template)) {
                    return false;
                }
                if (target instanceof WorldlyContainer wc && dir != null) {
                    return wc.canPlaceItemThroughFace(slot, template, dir);
                }
                return true;
            }

            @Override
            public boolean canExtract(int slot) {
                if (target instanceof WorldlyContainer wc && dir != null) {
                    return wc.canTakeItemThroughFace(slot, target.getItem(slot), dir);
                }
                return true;
            }

            @Override
            public void grow(int slot, int amount) {
                ItemStack cur = target.getItem(slot);
                cur.grow(amount);
                target.setItem(slot, cur);
            }

            @Override
            public void setTemplate(int slot, int amount) {
                target.setItem(slot, template.copyWithCount(amount));
            }

            @Override
            public int remove(int slot, int amount) {
                return target.removeItem(slot, amount).getCount();
            }

            @Override
            public void markChanged() {
                target.setChanged();
            }
        };
        return ContainerTransfer.applyDelta(view, slots, delta, keepPerSlot, simulate);
    }

    // in: dim:i32, x:i32, y:i32, z:i32, weak[6]:u8@16, strong[6]:u8@22 [, owner_slot:u32@28] (28 or 32 B) -> out: ok:u8 (1 B)
    private static int hcRedstoneSetSided(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 28 && inLen != 32) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        long packed = HostCallCodec.packRedstoneSided(in, 16, in, 22);
        int ownerSlot = inLen == 32 ? HostCallCodec.getLe32(in, 28) : 0;
        if (ownerSlot < 0) return HostCallCodec.HC_ERR_BAD_ARG;
        ServerLevel sl = serverLevelOnThread(ad, dim);
        if (sl == null) {
            out[0] = 0;
            return 1;
        }
        HostCoreRuntime rt = ad.runtime();
        BlockPos pos = new BlockPos(x, y, z);
        if (sl.isInWorldBounds(pos) && sl.hasChunk(x >> 4, z >> 4)) {
            BlockState bs = sl.getBlockState(pos);
            if (bs.getBlock() instanceof MarrowBlock mb) {
                Mc264VirtualRedstone.clearEntryQuiet(dim, x, y, z, ownerSlot);
                long prev = rt.setEmittedRedstoneSided(dim, x, y, z, packed);
                if (packed != 0L) {
                    mb.markDynamicSignalSource();
                }
                if (prev != packed) {
                    sl.updateNeighborsAt(pos, mb, null);
                    for (Direction dir : Direction.values()) {
                        int f = dir.get3DDataValue();
                        if (HostCallCodec.unpackRedstoneStrong(prev, f)
                            != HostCallCodec.unpackRedstoneStrong(packed, f)) {
                            BlockPos nb = pos.relative(dir);
                            if (sl.hasChunk(nb.getX() >> 4, nb.getZ() >> 4)) {
                                sl.updateNeighborsAt(nb, mb, null);
                            }
                        }
                    }
                }
                rt.publishRedstoneSignal(dim, x, y, z, sl.getBestOwnOrNeighbourSignal(pos));
                out[0] = 1;
                return 1;
            }
            if (packed == 0L) {
                rt.setEmittedRedstoneSided(dim, x, y, z, 0L);
            }
            boolean ok = Mc264VirtualRedstone.setSided(sl, dim, pos, bs, ownerSlot, packed);
            out[0] = (byte) (ok ? 1 : 0);
            return 1;
        }
        if (packed == 0L) {
            rt.setEmittedRedstoneSided(dim, x, y, z, 0L);
            Mc264VirtualRedstone.clearEntryQuiet(dim, x, y, z, ownerSlot);
            out[0] = 1;
            return 1;
        }
        rt.setEmittedRedstoneSided(dim, x, y, z, packed);
        out[0] = 1;
        return 1;
    }

    // in: dim:i32, x:i32, y:i32, z:i32, face:u8, op:u8 (0=remove, 1=add, 2=clear all) (18 B) -> out: ok:u8
    private static int hcModItemPortMark(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 18) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int face = in[16] & 0xFF;
        int op = in[17] & 0xFF;
        ad.runtime().markModItemPort(dim, x, y, z, face, op);
        out[0] = 1;
        return 1;
    }
}