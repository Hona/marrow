package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Common (dedicated-server-safe, zero client imports) support for custom Marrow books placed on
 * vanilla {@link LecternBlock} / {@link LecternBlockEntity} via {@code MITX_FLAG_LECTERN_BOOK},
 * {@code marrow:page_count} ({@code u16} LE clamped to {@code 1..=1024}),
 * {@code WorldRead.lectern_get} ({@link ClientMediaCodec#SYNC_OP_LECTERN_GET}), and
 * {@code WorldWrite.lectern_set} ({@link ClientMediaCodec#SYNC_OP_LECTERN_SET}).
 */
public final class Mc264Lectern {
    private static final String DIAG_CODE = "LECTERN_SET_META";
    private static final Set<Item> LECTERN_BOOKS =
        Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static volatile boolean hasAnyLecternBooks;

    private Mc264Lectern() {}

    /** Registers a {@code MITX_FLAG_LECTERN_BOOK} item during {@code MCNT} item registration. */
    public static void registerLecternBook(Item item) {
        if (item == null) {
            return;
        }
        LECTERN_BOOKS.add(item);
        hasAnyLecternBooks = true;
    }

    /** Clears registered lectern-book items (for tests). */
    static void clearRegisteredForTest() {
        LECTERN_BOOKS.clear();
        hasAnyLecternBooks = false;
    }

    /** Returns {@code true} when {@code stack} holds a registered {@code MITX_FLAG_LECTERN_BOOK} item. */
    public static boolean isLecternBook(ItemStack stack) {
        if (!hasAnyLecternBooks || stack == null || stack.isEmpty()) {
            return false;
        }
        return LECTERN_BOOKS.contains(stack.getItem());
    }

    /**
     * Reads the clamped {@code 1..=1024} page count for a {@code MITX_FLAG_LECTERN_BOOK} stack from
     * its {@code MCP1} {@code marrow:page_count} entry (defaults to {@code 1} when absent).
     */
    public static int readCustomPageCount(ItemStack stack) {
        int raw = Mc264ItemComponents.readPageCount(stack);
        if (raw < ClientMediaCodec.LECTERN_PAGE_COUNT_MIN) {
            return ClientMediaCodec.LECTERN_PAGE_COUNT_MIN;
        }
        return Math.min(raw, ClientMediaCodec.LECTERN_PAGE_COUNT_MAX);
    }

    /** {@code TAIL_FILTER_RETURN} hook on {@code LecternBlockEntity.hasBook()Z}. */
    public static boolean filterHasBook(boolean orig, LecternBlockEntity self) {
        if (orig || !hasAnyLecternBooks || self == null) {
            return orig;
        }
        return isLecternBook(self.getBook());
    }

    /** {@code TAIL_FILTER_RETURN} hook on {@code LecternBlockEntity.getPageCount(ItemStack)I}. */
    public static int filterGetPageCount(int orig, ItemStack stack) {
        if (orig > 0 || !hasAnyLecternBooks) {
            return orig;
        }
        return isLecternBook(stack) ? readCustomPageCount(stack) : 0;
    }

    /** {@code REDIRECT_INVOKE} hook on {@code ItemStack.is(TagKey)} inside {@code LecternBlock.useItemOn}. */
    public static boolean isLecternBookOrTag(ItemStack stack, TagKey<Item> tag) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return (tag != null && stack.is(tag)) || isLecternBook(stack);
    }

    /**
     * {@code HEAD_VETO} hook on {@code LecternBlock.openScreen(Level, BlockPos, Player)V}.
     * Skips opening vanilla {@code LecternMenu} for {@code MITX_FLAG_LECTERN_BOOK} items so the
     * owning mod can open its own {@code MarrowScreen} from {@code HOOK_BLOCK_INTERACT}.
     */
    public static boolean shouldSkipVanillaOpenScreen(Level level, BlockPos pos, Player player) {
        if (!hasAnyLecternBooks || level == null || pos == null) {
            return false;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof LecternBlockEntity lectern && isLecternBook(lectern.getBook())) {
            if (player != null) {
                player.awardStat(Stats.INTERACT_WITH_LECTERN);
            }
            return true;
        }
        return false;
    }

    /** Computes the vanilla lectern comparator signal ({@code 0..=15}) for {@code (page, pageCount)}. */
    static int computeRedstoneSignal(int page, int pageCount) {
        if (pageCount <= 0) {
            return 0;
        }
        float f = pageCount > 1 ? (float) page / ((float) pageCount - 1.0f) : 1.0f;
        return (int) Math.floor(f * 14.0f) + 1;
    }

    /** Dispatches {@link ClientMediaCodec#SYNC_OP_LECTERN_GET} and {@link ClientMediaCodec#SYNC_OP_LECTERN_SET}. */
    static int handleSyncCall(
        MinecraftServer server, Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (op == ClientMediaCodec.SYNC_OP_LECTERN_GET) {
            return handleGet(server, ad, in, inLen, out, outCap);
        }
        if (op == ClientMediaCodec.SYNC_OP_LECTERN_SET) {
            return handleSet(server, ad, in, inLen, out, outCap);
        }
        return -1;
    }

    private static int handleGet(
        MinecraftServer server, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != ClientMediaCodec.LECTERN_GET_SYNC_REQ_BYTES
            || out == null || outCap < ClientMediaCodec.LECTERN_GET_SYNC_RESP_BYTES) {
            return -1;
        }
        if (server == null || ad == null || !server.isSameThread()) {
            return 0;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        ServerLevel level = ad.levelForDim(dim);
        if (level == null) {
            return 0;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.isLoaded(pos)) {
            return 0;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof LecternBlockEntity lectern) || !lectern.hasBook()) {
            return 0;
        }
        ItemStack book = lectern.getBook();
        if (book == null || book.isEmpty()) {
            return 0;
        }
        Identifier key = BuiltInRegistries.ITEM.getKey(book.getItem());
        if (key == null) {
            return 0;
        }
        long itemHash = Xxh64.hash(key.toString());
        int metaId = ad.internItemStackMeta(book);
        if (metaId == ComponentInternBridge.META_ID_INVALID) {
            return 0;
        }
        int page = Math.max(0, lectern.getPage());
        int pageCount = (lectern instanceof LecternAccess acc)
            ? Math.max(0, acc.marrow$getPageCount())
            : (isLecternBook(book) ? readCustomPageCount(book) : 0);
        int signal = Math.max(0, Math.min(15, lectern.getRedstoneSignal()));
        putLe64(out, 0, itemHash);
        putLe32(out, 8, metaId);
        putLe32(out, 12, page);
        putLe32(out, 16, pageCount);
        putLe32(out, 20, signal);
        return ClientMediaCodec.LECTERN_GET_SYNC_RESP_BYTES;
    }

    private static int handleSet(
        MinecraftServer server, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != ClientMediaCodec.LECTERN_SET_SYNC_REQ_BYTES
            || out == null || outCap < 1) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        int subOp = in[16] & 0xFF;
        int pad0 = in[17] & 0xFF;
        int pad1 = in[18] & 0xFF;
        int pad2 = in[19] & 0xFF;
        int arg = PlayerOpsCodec.le32(in, 20);
        int playerId = PlayerOpsCodec.le32(in, 24);
        if (pad0 != 0 || pad1 != 0 || pad2 != 0 || !ClientMediaCodec.isValidLecternOp(subOp)) {
            return -1;
        }
        if (server == null || ad == null || !server.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        ServerLevel level = ad.levelForDim(dim);
        if (level == null) {
            out[0] = 0;
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.isLoaded(pos)) {
            out[0] = 0;
            return 1;
        }
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof LecternBlock)) {
            out[0] = 0;
            return 1;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof LecternBlockEntity lectern)) {
            out[0] = 0;
            return 1;
        }
        ServerPlayer player = playerId != 0 ? ad.findServerPlayerOnThread(playerId) : null;
        boolean ok = switch (subOp) {
            case ClientMediaCodec.LECTERN_OP_SET_PAGE -> {
                if (!lectern.hasBook() || arg < 0 || !(lectern instanceof LecternAccess acc)) {
                    yield false;
                }
                acc.marrow$setPage(arg);
                level.updateNeighbourForOutputSignal(pos, state.getBlock());
                yield true;
            }
            case ClientMediaCodec.LECTERN_OP_TAKE_BOOK -> {
                if (!lectern.hasBook()) {
                    yield false;
                }
                ItemStack taken = lectern.getBook().copy();
                lectern.setBook(ItemStack.EMPTY);
                LecternBlock.resetBookState(player, level, pos, state, false);
                if (!taken.isEmpty()) {
                    if (player != null && !player.isRemoved()) {
                        if (!player.getInventory().add(taken)) {
                            Containers.dropItemStack(level, player.getX(), player.getY() + 0.5d, player.getZ(), taken);
                        } else {
                            player.containerMenu.broadcastChanges();
                        }
                    } else {
                        Containers.dropItemStack(level, x + 0.5d, y + 1.0d, z + 0.5d, taken);
                    }
                }
                yield true;
            }
            case ClientMediaCodec.LECTERN_OP_PLACE_FROM_HAND -> {
                if (player == null || player.isRemoved() || (arg != 0 && arg != 1)) {
                    yield false;
                }
                InteractionHand hand = arg == 1 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                ItemStack held = player.getItemInHand(hand);
                if (!isLecternBookOrTag(held, ItemTags.LECTERN_BOOKS)) {
                    yield false;
                }
                boolean placed = LecternBlock.tryPlaceBook(player, level, pos, state, held);
                if (placed) {
                    player.containerMenu.broadcastChanges();
                }
                yield placed;
            }
            case ClientMediaCodec.LECTERN_OP_SET_BOOK_META -> {
                if (!lectern.hasBook() || arg == ComponentInternBridge.META_ID_INVALID) {
                    yield false;
                }
                ItemStack cur = lectern.getBook();
                if (cur == null || cur.isEmpty()) {
                    yield false;
                }
                Item item = cur.getItem();
                Identifier key = BuiltInRegistries.ITEM.getKey(item);
                if (key == null) {
                    yield false;
                }
                ItemStack updated;
                if (arg == ComponentInternBridge.META_ID_EMPTY) {
                    updated = new ItemStack(item, 1);
                } else {
                    HostCoreRuntime rt = ad.hostRuntime();
                    if (rt == null || rt.componentBridge().lookupBytes(arg) == null) {
                        yield false;
                    }
                    updated = ad.buildItemStack(item, Xxh64.hash(key.toString()), 1, arg, DIAG_CODE);
                    if (updated == null || updated.isEmpty()) {
                        yield false;
                    }
                    updated.setCount(1);
                }
                int prevPage = lectern.getPage();
                lectern.setBook(updated);
                if (prevPage > 0 && lectern instanceof LecternAccess acc) {
                    acc.marrow$setPage(prevPage);
                }
                level.updateNeighbourForOutputSignal(pos, state.getBlock());
                yield true;
            }
            default -> false;
        };
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    private static void putLe32(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
        dst[off + 2] = (byte) (v >>> 16);
        dst[off + 3] = (byte) (v >>> 24);
    }

    private static void putLe64(byte[] dst, int off, long v) {
        putLe32(dst, off, (int) v);
        putLe32(dst, off + 4, (int) (v >>> 32));
    }
}
