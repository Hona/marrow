package com.marrow.mc264;

import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.MenuScreenCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.FurnaceResultSlot;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.MerchantResultSlot;
import net.minecraft.world.inventory.NonInteractiveResultSlot;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BundleItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.ticks.ContainerSingleItem;

/**
 * Dedicated-server-safe handler for server-side open-{@link AbstractContainerMenu} inspection
 * and atomic, component-preserving slot permutation/move ({@link HostQueryCodec} ops 32..36),
 * plus shared container-classification helpers reused by {@code Mc264ClientMenuEx}.
 *
 * <p>Never imports {@code net.minecraft.client.*}. Never accepts client-supplied
 * {@link ItemStack} payloads; all mutations copy or move existing JVM {@link ItemStack}s
 * so full {@code DataComponentPatch} data is preserved verbatim.
 */
public final class Mc264ServerMenu {
    private Mc264ServerMenu() {}

    /** Collision-free key backed by {@link ItemStack#isSameItemSameComponents(ItemStack, ItemStack)}. */
    static final class StackKey {
        final ItemStack stack;
        final int hash;

        StackKey(ItemStack stack) {
            this.stack = stack;
            this.hash = ItemStack.hashItemAndComponents(stack);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof StackKey other)) {
                return false;
            }
            return this.hash == other.hash
                && ItemStack.isSameItemSameComponents(this.stack, other.stack);
        }
    }

    static long handle(
        int op,
        byte[] in,
        byte[] out,
        IntFunction<ServerPlayer> playerResolver,
        Consumer<ServerPlayer> invChanged
    ) {
        return switch (op) {
            case HostQueryCodec.OP_PLAYER_MENU_INFO -> handleInfo(in, out, playerResolver);
            case HostQueryCodec.OP_PLAYER_MENU_TEXT -> handleText(in, out, playerResolver);
            case HostQueryCodec.OP_PLAYER_MENU_SLOTS -> handleSlots(in, out, playerResolver);
            case HostQueryCodec.OP_PLAYER_MENU_PERMUTE -> handlePermute(in, out, playerResolver, invChanged);
            case HostQueryCodec.OP_PLAYER_MENU_MOVE -> handleMove(in, out, playerResolver, invChanged);
            default -> HostQueryCodec.ERR_NOT_FOUND;
        };
    }

    private static long handleInfo(byte[] in, byte[] out, IntFunction<ServerPlayer> resolver) {
        if (in.length != 8 || out.length < HostQueryCodec.SERVER_MENU_INFO_BYTES || resolver == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int playerId = le32(in, 0);
        int containerId = le32(in, 4);
        ServerPlayer sp = resolver.apply(playerId);
        if (sp == null || sp.isRemoved()) {
            return 0L;
        }
        AbstractContainerMenu menu = resolveMenu(sp, containerId, true);
        if (menu == null) {
            return 0L;
        }
        MinecraftServer srv = sp.level() != null ? sp.level().getServer() : null;
        boolean dedicated = srv != null && srv.isDedicatedServer();
        encodeMenuInfo(menu, sp, menu == sp.inventoryMenu, dedicated, out, 0);
        return HostQueryCodec.SERVER_MENU_INFO_BYTES;
    }

    private static long handleText(byte[] in, byte[] out, IntFunction<ServerPlayer> resolver) {
        if (in.length != 16 || out.length < 4 || resolver == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int playerId = le32(in, 0);
        int containerId = le32(in, 4);
        int kind = in[8] & 0xFF;
        if (in[9] != 0 || in[10] != 0 || in[11] != 0 || kind >= HostQueryCodec.SERVER_MENU_TEXT_KIND_COUNT) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int want = le32(in, 12);
        if (want < 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        ServerPlayer sp = resolver.apply(playerId);
        if (sp == null || sp.isRemoved()) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        AbstractContainerMenu menu = resolveMenu(sp, containerId, true);
        if (menu == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        String text = switch (kind) {
            case HostQueryCodec.SERVER_MENU_TEXT_MENU_CLASS -> menu.getClass().getName();
            case HostQueryCodec.SERVER_MENU_TEXT_CONTAINER_CLASS ->
                resolveContainerRefClass(menu, sp.getInventory()).getName();
            case HostQueryCodec.SERVER_MENU_TEXT_CONTAINER_SUPERS ->
                formatSuperclasses(resolveContainerRefClass(menu, sp.getInventory()), HostQueryCodec.MENU_TEXT_MAX_BYTES);
            default -> "";
        };
        return encodeTextResponse(text, want, out);
    }

    private static long handleSlots(byte[] in, byte[] out, IntFunction<ServerPlayer> resolver) {
        if (in.length != 12 || out.length < 4 || resolver == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int playerId = le32(in, 0);
        int containerId = le32(in, 4);
        int want = le32(in, 8);
        if (want < 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        ServerPlayer sp = resolver.apply(playerId);
        if (sp == null || sp.isRemoved()) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        AbstractContainerMenu menu = resolveMenu(sp, containerId, true);
        if (menu == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        return encodeMenuSlots(menu, sp, sp.getInventory(), want, out);
    }

    private static long handlePermute(
        byte[] in,
        byte[] out,
        IntFunction<ServerPlayer> resolver,
        Consumer<ServerPlayer> invChanged
    ) {
        if (out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        if (in.length < 12) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_BAD_ARGS);
        }
        int playerId = le32(in, 0);
        int containerId = le32(in, 4);
        int pairCount = le32(in, 8);
        if (pairCount < 0 || pairCount > MenuScreenCodec.MENU_MAX_SLOTS || in.length != 12 + pairCount * 4) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_BAD_ARGS);
        }
        if (resolver == null) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_NO_PLAYER);
        }
        ServerPlayer sp = resolver.apply(playerId);
        if (sp == null || sp.isRemoved()) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_NO_PLAYER);
        }
        if (!sp.isAlive() || sp.isSpectator()) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_INVALID_STATE);
        }
        if (containerId < 0) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_NO_MENU);
        }
        AbstractContainerMenu menu = resolveMenu(sp, containerId, false);
        if (menu == null) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_NO_MENU);
        }
        int[] pairs = new int[pairCount * 2];
        for (int i = 0; i < pairs.length; i++) {
            pairs[i] = le16u(in, 12 + i * 2);
        }
        boolean[] touchedInv = new boolean[1];
        int rc = permuteMenu(menu, sp, sp.getInventory(), pairs, touchedInv);
        if (rc > 0 && touchedInv[0] && invChanged != null) {
            invChanged.accept(sp);
        }
        return replyI32(out, rc);
    }

    private static long handleMove(
        byte[] in,
        byte[] out,
        IntFunction<ServerPlayer> resolver,
        Consumer<ServerPlayer> invChanged
    ) {
        if (out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        if (in.length < 20) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_BAD_ARGS);
        }
        int playerId = le32(in, 0);
        int containerId = le32(in, 4);
        int flags = le32(in, 8);
        int threshold = le32(in, 12);
        int srcCount = le16u(in, 16);
        int dstCount = le16u(in, 18);
        if (srcCount > MenuScreenCodec.MENU_MAX_SLOTS
            || dstCount > MenuScreenCodec.MENU_MAX_SLOTS
            || in.length != 20 + (srcCount + dstCount) * 2
            || (flags & ~HostQueryCodec.MENU_MOVE_FLAGS_MASK) != 0) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_BAD_ARGS);
        }
        if (resolver == null) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_NO_PLAYER);
        }
        ServerPlayer sp = resolver.apply(playerId);
        if (sp == null || sp.isRemoved()) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_NO_PLAYER);
        }
        if (!sp.isAlive() || sp.isSpectator()) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_INVALID_STATE);
        }
        if (containerId < 0) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_NO_MENU);
        }
        AbstractContainerMenu menu = resolveMenu(sp, containerId, false);
        if (menu == null) {
            return replyI32(out, HostQueryCodec.MENU_OP_ERR_NO_MENU);
        }
        int[] src = new int[srcCount];
        for (int i = 0; i < srcCount; i++) {
            src[i] = le16u(in, 20 + i * 2);
        }
        int[] dst = new int[dstCount];
        int dstOff = 20 + srcCount * 2;
        for (int i = 0; i < dstCount; i++) {
            dst[i] = le16u(in, dstOff + i * 2);
        }
        boolean[] touchedInv = new boolean[1];
        int rc = moveMenu(menu, sp, sp.getInventory(), src, dst, flags, Integer.toUnsignedLong(threshold), touchedInv);
        if (touchedInv[0] && invChanged != null) {
            invChanged.accept(sp);
        }
        return replyI32(out, rc);
    }

    static AbstractContainerMenu resolveMenu(Player player, int containerId, boolean allowActiveWildcard) {
        if (player == null) {
            return null;
        }
        if (allowActiveWildcard && containerId == -1) {
            return player.containerMenu != null ? player.containerMenu : player.inventoryMenu;
        }
        if (player.containerMenu != null && player.containerMenu.containerId == containerId) {
            return player.containerMenu;
        }
        if (player.inventoryMenu != null && player.inventoryMenu.containerId == containerId) {
            return player.inventoryMenu;
        }
        return null;
    }

    static void encodeMenuInfo(
        AbstractContainerMenu menu,
        Player player,
        boolean isInvMenu,
        boolean isDedicated,
        byte[] out,
        int off
    ) {
        int flags = 0;
        if (player != null && menu.stillValid(player)) {
            flags |= HostQueryCodec.SERVER_MENU_FLAG_STILL_VALID;
        }
        if (isInvMenu) {
            flags |= HostQueryCodec.SERVER_MENU_FLAG_IS_INV_MENU;
        }
        if (isDedicated) {
            flags |= HostQueryCodec.SERVER_MENU_FLAG_IS_DEDICATED;
        }
        long typeHash = menuTypeHash(menu);
        PlayerOpsCodec.putLe32(out, off, menu.containerId);
        PlayerOpsCodec.putLe32(out, off + 4, menu.getStateId());
        PlayerOpsCodec.putLe32(out, off + 8, Math.min(menu.slots.size(), MenuScreenCodec.MENU_MAX_SLOTS));
        PlayerOpsCodec.putLe32(out, off + 12, flags);
        PlayerOpsCodec.putLe64(out, off + 16, typeHash);
    }

    static long menuTypeHash(AbstractContainerMenu menu) {
        MenuType<?> type;
        try {
            type = menu.getType();
        } catch (UnsupportedOperationException ex) {
            return 0L;
        }
        if (type == null) {
            return 0L;
        }
        Identifier key = BuiltInRegistries.MENU.getKey(type);
        return key != null ? Xxh64.hash(key.toString()) : 0L;
    }

    static long encodeMenuSlots(
        AbstractContainerMenu menu,
        Player player,
        Inventory playerInv,
        int want,
        byte[] out
    ) {
        int total = Math.min(menu.slots.size(), MenuScreenCodec.MENU_MAX_SLOTS);
        int maxFit = (out.length - 4) / HostQueryCodec.SERVER_MENU_SLOT_BYTES;
        int n = Math.min(total, Math.min(want, maxFit));
        PlayerOpsCodec.putLe32(out, 0, total);
        if (n <= 0) {
            return 4L;
        }
        IdentityHashMap<Container, Integer> groups = new IdentityHashMap<>();
        int nextGroup = 1;
        Map<StackKey, Long> eqMap = new HashMap<>();
        long nextEq = 1L;
        ItemStack light = Items.LIGHT.getDefaultInstance();
        for (int i = 0; i < n; i++) {
            int off = 4 + i * HostQueryCodec.SERVER_MENU_SLOT_BYTES;
            Slot slot = menu.slots.get(i);
            if (slot == null) {
                Arrays.fill(out, off, off + HostQueryCodec.SERVER_MENU_SLOT_BYTES, (byte) 0);
                putLe16(out, off + 26, 0xFFFF);
                continue;
            }
            Container c = slot.container;
            int group = 0;
            if (c != null) {
                Integer g = groups.get(c);
                if (g == null) {
                    g = Integer.valueOf(nextGroup++);
                    groups.put(c, g);
                }
                group = g.intValue();
            }
            ItemStack stack = slot.getItem();
            if (stack == null) {
                stack = ItemStack.EMPTY;
            }
            long itemHash = 0L;
            long eqId = 0L;
            int count = 0;
            if (!stack.isEmpty()) {
                Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                itemHash = id != null ? Xxh64.hash(id.toString()) : 0L;
                StackKey k = new StackKey(stack);
                Long prev = eqMap.get(k);
                if (prev == null) {
                    prev = Long.valueOf(nextEq++);
                    eqMap.put(k, prev);
                }
                eqId = prev.longValue();
                count = stack.getCount();
            }
            Slot.Section sec = slot.getSection();
            int secOrd = sec != null ? sec.ordinal() : 1;
            int flags = 0;
            if (playerInv != null && c == playerInv) {
                flags |= MenuScreenCodec.SLOT_FLAG_PLAYER_INV;
            }
            if (slot.isActive()) {
                flags |= MenuScreenCodec.SLOT_FLAG_ACTIVE;
            }
            if (slot.isFake()) {
                flags |= MenuScreenCodec.SLOT_FLAG_FAKE;
            }
            if (isResultSlot(slot, sec)) {
                flags |= MenuScreenCodec.SLOT_FLAG_RESULT;
            }
            if (slot instanceof NonInteractiveResultSlot) {
                flags |= MenuScreenCodec.SLOT_FLAG_NON_INTERACTIVE;
            }
            if (player != null && slot.mayPickup(player)) {
                flags |= MenuScreenCodec.SLOT_FLAG_MAY_PICKUP;
            }
            if (sec == Slot.Section.DESTROY_ITEM) {
                flags |= MenuScreenCodec.SLOT_FLAG_DESTROY_ITEM;
            }
            if (!stack.isEmpty() && (stack.getItem() instanceof BundleItem || stack.has(DataComponents.BUNDLE_CONTENTS))) {
                flags |= MenuScreenCodec.SLOT_FLAG_IS_BUNDLE;
            }
            int flagsEx = 0;
            if (c instanceof ContainerSingleItem) {
                flagsEx |= HostQueryCodec.MENU_SLOT_EX_SINGLE_ITEM;
            }
            int cSlot = slot.getContainerSlot();
            if (mayPlaceGeneric(slot, c, cSlot, light)) {
                flagsEx |= HostQueryCodec.MENU_SLOT_EX_MAY_PLACE_GENERIC;
            }
            int maxStack = !stack.isEmpty() ? slot.getMaxStackSize(stack) : slot.getMaxStackSize();
            PlayerOpsCodec.putLe64(out, off, itemHash);
            PlayerOpsCodec.putLe64(out, off + 8, eqId);
            PlayerOpsCodec.putLe32(out, off + 16, Math.max(0, count));
            PlayerOpsCodec.putLe32(out, off + 20, flags);
            putLe16(out, off + 24, clampU16(group));
            putLe16(out, off + 26, cSlot >= 0 && cSlot <= 0xFFFF ? cSlot : 0xFFFF);
            putLe16(out, off + 28, clampU16(maxStack));
            out[off + 30] = (byte) (secOrd & 0xFF);
            out[off + 31] = (byte) (flagsEx & 0xFF);
        }
        return 4L + (long) n * HostQueryCodec.SERVER_MENU_SLOT_BYTES;
    }

    /**
     * Validates and atomically applies a slot bijection {@code [src0, dst0, src1, dst1, ...]}
     * within a single non-null {@link Container} of {@code menu}.
     */
    static int permuteMenu(
        AbstractContainerMenu menu,
        Player player,
        Inventory playerInv,
        int[] pairs,
        boolean[] touchedInv
    ) {
        if (menu == null || pairs == null || (pairs.length & 1) != 0) {
            return HostQueryCodec.MENU_OP_ERR_BAD_ARGS;
        }
        if (player != null && !menu.stillValid(player)) {
            return HostQueryCodec.MENU_OP_ERR_INVALID_STATE;
        }
        int pairCount = pairs.length >>> 1;
        if (pairCount == 0) {
            return 0;
        }
        int slotCount = Math.min(menu.slots.size(), MenuScreenCodec.MENU_MAX_SLOTS);
        if (pairCount > slotCount) {
            return HostQueryCodec.MENU_OP_ERR_BAD_ARGS;
        }
        boolean[] seenSrc = new boolean[slotCount];
        boolean[] seenDst = new boolean[slotCount];
        for (int i = 0; i < pairCount; i++) {
            int s = pairs[i * 2];
            int d = pairs[i * 2 + 1];
            if (s < 0 || s >= slotCount || d < 0 || d >= slotCount) {
                return HostQueryCodec.MENU_OP_ERR_BAD_ARGS;
            }
            if (seenSrc[s] || seenDst[d]) {
                return HostQueryCodec.MENU_OP_ERR_BAD_ARGS;
            }
            seenSrc[s] = true;
            seenDst[d] = true;
        }
        for (int i = 0; i < slotCount; i++) {
            if (seenSrc[i] != seenDst[i]) {
                return HostQueryCodec.MENU_OP_ERR_BAD_ARGS;
            }
        }
        Container shared = null;
        ItemStack[] copies = new ItemStack[pairCount];
        int toWrite = 0;
        for (int i = 0; i < pairCount; i++) {
            int s = pairs[i * 2];
            int d = pairs[i * 2 + 1];
            Slot srcSlot = menu.slots.get(s);
            Slot dstSlot = menu.slots.get(d);
            if (isForbiddenSlot(srcSlot) || isForbiddenSlot(dstSlot)) {
                return HostQueryCodec.MENU_OP_ERR_FORBIDDEN_SLOT;
            }
            if (shared == null) {
                shared = srcSlot.container;
            }
            if (srcSlot.container != shared || dstSlot.container != shared) {
                return HostQueryCodec.MENU_OP_ERR_FORBIDDEN_SLOT;
            }
            if (s == d) {
                continue;
            }
            ItemStack srcItem = srcSlot.getItem();
            if (srcItem == null) {
                srcItem = ItemStack.EMPTY;
            }
            if (!srcItem.isEmpty()) {
                if (player != null && !srcSlot.mayPickup(player)) {
                    return HostQueryCodec.MENU_OP_ERR_FORBIDDEN_SLOT;
                }
                if (!dstSlot.mayPlace(srcItem) || srcItem.getCount() > dstSlot.getMaxStackSize(srcItem)) {
                    return HostQueryCodec.MENU_OP_ERR_FORBIDDEN_SLOT;
                }
                copies[i] = srcItem.copy();
            } else {
                copies[i] = ItemStack.EMPTY;
            }
            toWrite++;
        }
        if (toWrite == 0) {
            return 0;
        }
        menu.suppressRemoteUpdates();
        try {
            for (int i = 0; i < pairCount; i++) {
                int s = pairs[i * 2];
                int d = pairs[i * 2 + 1];
                if (s == d) {
                    continue;
                }
                Slot dstSlot = menu.slots.get(d);
                dstSlot.setByPlayer(copies[i]);
            }
        } finally {
            menu.resumeRemoteUpdates();
        }
        if (shared != null) {
            shared.setChanged();
            menu.slotsChanged(shared);
            if (touchedInv != null && playerInv != null && shared == playerInv) {
                touchedInv[0] = true;
            }
        }
        menu.broadcastChanges();
        return toWrite;
    }

    /**
     * Validates and executes component-preserving {@code collect}, {@code stack_fill}, or
     * {@code transfer} moves via {@link Slot#safeInsert(ItemStack)}.
     */
    static int moveMenu(
        AbstractContainerMenu menu,
        Player player,
        Inventory playerInv,
        int[] srcSlots,
        int[] dstSlots,
        int flags,
        long validateThreshold,
        boolean[] touchedInv
    ) {
        if (menu == null || srcSlots == null || dstSlots == null
            || (flags & ~HostQueryCodec.MENU_MOVE_FLAGS_MASK) != 0) {
            return HostQueryCodec.MENU_OP_ERR_BAD_ARGS;
        }
        if (player != null && !menu.stillValid(player)) {
            return HostQueryCodec.MENU_OP_ERR_INVALID_STATE;
        }
        boolean collectSame = (flags & HostQueryCodec.MENU_MOVE_COLLECT_SAME) != 0;
        boolean allowEmpty = (flags & HostQueryCodec.MENU_MOVE_ALLOW_EMPTY) != 0 && !collectSame;
        boolean reverseSrc = (flags & HostQueryCodec.MENU_MOVE_REVERSE_SRC) != 0;
        boolean valType = (flags & HostQueryCodec.MENU_MOVE_VALIDATE_TYPE) != 0;
        boolean valSize = (flags & HostQueryCodec.MENU_MOVE_VALIDATE_SIZE) != 0;
        boolean abortOnMismatch = (flags & HostQueryCodec.MENU_MOVE_ABORT_ON_MISMATCH) != 0;

        int slotCount = Math.min(menu.slots.size(), MenuScreenCodec.MENU_MAX_SLOTS);
        if (srcSlots.length > slotCount || dstSlots.length > slotCount) {
            return HostQueryCodec.MENU_OP_ERR_BAD_ARGS;
        }
        boolean[] seenSrc = new boolean[slotCount];
        int[] dstPosOf = new int[slotCount];
        Arrays.fill(dstPosOf, -1);
        for (int s : srcSlots) {
            if (s < 0 || s >= slotCount || seenSrc[s]) {
                return HostQueryCodec.MENU_OP_ERR_BAD_ARGS;
            }
            seenSrc[s] = true;
            if (isForbiddenSlot(menu.slots.get(s))) {
                return HostQueryCodec.MENU_OP_ERR_FORBIDDEN_SLOT;
            }
        }
        for (int i = 0; i < dstSlots.length; i++) {
            int d = dstSlots[i];
            if (d < 0 || d >= slotCount || dstPosOf[d] >= 0) {
                return HostQueryCodec.MENU_OP_ERR_BAD_ARGS;
            }
            if (!collectSame && seenSrc[d]) {
                return HostQueryCodec.MENU_OP_ERR_BAD_ARGS;
            }
            dstPosOf[d] = i;
            if (isForbiddenSlot(menu.slots.get(d))) {
                return HostQueryCodec.MENU_OP_ERR_FORBIDDEN_SLOT;
            }
        }
        if (srcSlots.length == 0 || dstSlots.length == 0) {
            return 0;
        }

        Set<Container> touched = Collections.newSetFromMap(new IdentityHashMap<>());
        int movedTotal = 0;
        boolean mismatched = false;
        int passes = allowEmpty ? 2 : 1;

        menu.suppressRemoteUpdates();
        try {
            outer:
            for (int si = 0; si < srcSlots.length; si++) {
                int s = srcSlots[reverseSrc ? (srcSlots.length - 1 - si) : si];
                Slot srcSlot = menu.slots.get(s);
                ItemStack srcItem = srcSlot.getItem();
                if (srcItem == null || srcItem.isEmpty()) {
                    continue;
                }
                if (player != null && !srcSlot.mayPickup(player)) {
                    continue;
                }
                if (collectSame && srcItem.getCount() >= srcSlot.getMaxStackSize(srcItem)) {
                    continue;
                }
                int srcDstPos = dstPosOf[s];
                for (int pass = 0; pass < passes; pass++) {
                    for (int di = 0; di < dstSlots.length; di++) {
                        int d = dstSlots[di];
                        if (d == s) {
                            continue;
                        }
                        if (collectSame && srcDstPos >= 0 && di >= srcDstPos) {
                            continue;
                        }
                        srcItem = srcSlot.getItem();
                        if (srcItem == null || srcItem.isEmpty()) {
                            break;
                        }
                        Slot dstSlot = menu.slots.get(d);
                        ItemStack dstItem = dstSlot.getItem();
                        if (dstItem == null) {
                            dstItem = ItemStack.EMPTY;
                        }
                        if (pass == 0) {
                            if (dstItem.isEmpty() || !ItemStack.isSameItemSameComponents(srcItem, dstItem)) {
                                continue;
                            }
                        } else {
                            if (!dstItem.isEmpty()) {
                                continue;
                            }
                        }
                        if (!dstSlot.mayPlace(srcItem)) {
                            continue;
                        }
                        int beforeSrc = srcItem.getCount();
                        int beforeDst = dstItem.getCount();
                        int space = dstSlot.getMaxStackSize(srcItem) - beforeDst;
                        if (space <= 0) {
                            continue;
                        }
                        int expectedDelta = Math.min(beforeSrc, space);
                        ItemStack expectedSample = valType ? srcItem.copyWithCount(1) : ItemStack.EMPTY;
                        ItemStack moving = srcItem.copy();
                        ItemStack rem = dstSlot.safeInsert(moving);
                        if (rem == null) {
                            rem = ItemStack.EMPTY;
                        }
                        int remCount = rem.isEmpty() ? 0 : rem.getCount();
                        int delta = beforeSrc - remCount;
                        if (delta > 0) {
                            srcSlot.setByPlayer(rem);
                            srcSlot.setChanged();
                            dstSlot.setChanged();
                            touched.add(srcSlot.container);
                            touched.add(dstSlot.container);
                            movedTotal += delta;
                        }
                        if (valType || valSize) {
                            ItemStack afterDst = dstSlot.getItem();
                            ItemStack afterSrc = srcSlot.getItem();
                            int afterDstCount = (afterDst == null || afterDst.isEmpty()) ? 0 : afterDst.getCount();
                            int afterSrcCount = (afterSrc == null || afterSrc.isEmpty()) ? 0 : afterSrc.getCount();
                            boolean bad = false;
                            if (valType && delta > 0) {
                                if (afterDst == null || afterDst.isEmpty()
                                    || !ItemStack.isSameItemSameComponents(afterDst, expectedSample)) {
                                    bad = true;
                                }
                            }
                            if (valSize) {
                                long dstDiff = Math.abs((long) afterDstCount - ((long) beforeDst + expectedDelta));
                                long srcDiff = Math.abs((long) afterSrcCount - ((long) beforeSrc - expectedDelta));
                                if (dstDiff > validateThreshold || srcDiff > validateThreshold) {
                                    bad = true;
                                }
                            }
                            if (bad) {
                                mismatched = true;
                                if (abortOnMismatch) {
                                    break outer;
                                }
                            }
                        }
                    }
                    srcItem = srcSlot.getItem();
                    if (srcItem == null || srcItem.isEmpty()) {
                        break;
                    }
                }
            }
        } finally {
            menu.resumeRemoteUpdates();
        }
        if (!touched.isEmpty()) {
            for (Container c : touched) {
                if (c != null) {
                    c.setChanged();
                    menu.slotsChanged(c);
                    if (touchedInv != null && playerInv != null && c == playerInv) {
                        touchedInv[0] = true;
                    }
                }
            }
            menu.broadcastChanges();
        }
        return mismatched ? HostQueryCodec.MENU_OP_ERR_MISMATCH : movedTotal;
    }

    static boolean isResultSlot(Slot slot, Slot.Section section) {
        return section == Slot.Section.RESULT
            || slot instanceof ResultSlot
            || slot instanceof FurnaceResultSlot
            || slot instanceof MerchantResultSlot
            || slot instanceof NonInteractiveResultSlot
            || slot.container instanceof ResultContainer;
    }

    static boolean isForbiddenSlot(Slot slot) {
        if (slot == null || slot.container == null || slot.isFake()) {
            return true;
        }
        Slot.Section sec = slot.getSection();
        return sec == Slot.Section.DESTROY_ITEM || isResultSlot(slot, sec);
    }

    static boolean mayPlaceGeneric(Slot slot, Container container, int containerSlot, ItemStack probe) {
        if (slot == null || probe == null || !slot.mayPlace(probe)) {
            return false;
        }
        if (slot.hasItem()) {
            return true;
        }
        return container != null && containerSlot >= 0 && container.canPlaceItem(containerSlot, probe);
    }

    static Class<?> resolveContainerRefClass(AbstractContainerMenu menu, Inventory playerInv) {
        if (menu == null) {
            return Object.class;
        }
        List<Slot> slots = menu.slots;
        int n = Math.min(slots.size(), MenuScreenCodec.MENU_MAX_SLOTS);
        for (int i = 0; i < n; i++) {
            Slot s = slots.get(i);
            if (s == null) {
                continue;
            }
            if (s instanceof com.marrow.hostcore.SlotWrapperAccess swa && swa.marrow$targetSlot() instanceof Slot t) {
                s = t;
            }
            Container c = s.container;
            if (c == null || c == playerInv || c instanceof ResultContainer) {
                continue;
            }
            if (c instanceof SimpleContainer || c instanceof ContainerSingleItem) {
                return menu.getClass();
            }
            return c.getClass();
        }
        return menu.getClass();
    }

    static String formatSuperclasses(Class<?> cls, int maxBytes) {
        if (cls == null || maxBytes <= 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int used = 0;
        List<String> lines = new ArrayList<>();
        for (Class<?> cur = cls.getSuperclass(); cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            String name = cur.getName();
            int add = name.getBytes(StandardCharsets.UTF_8).length + (lines.isEmpty() ? 0 : 1);
            if (used + add > maxBytes) {
                break;
            }
            lines.add(name);
            used += add;
        }
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    static long encodeTextResponse(String text, int want, byte[] out) {
        if (text == null || text.isEmpty()) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        int total = Math.min(raw.length, HostQueryCodec.MENU_TEXT_MAX_BYTES);
        // Avoid splitting a multi-byte UTF-8 sequence when clamping to MENU_TEXT_MAX_BYTES.
        while (total > 0 && total < raw.length && (raw[total] & 0xC0) == 0x80) {
            total--;
        }
        int copy = Math.min(total, Math.min(Math.max(0, want), out.length - 4));
        PlayerOpsCodec.putLe32(out, 0, total);
        if (copy > 0) {
            System.arraycopy(raw, 0, out, 4, copy);
        }
        return 4L + copy;
    }

    static long replyI32(byte[] out, int value) {
        PlayerOpsCodec.putLe32(out, 0, value);
        return 4L;
    }

    static int le32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    static int le16u(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    static int clampU16(int v) {
        if (v <= 0) {
            return 0;
        }
        return Math.min(v, 0xFFFF);
    }
}
