package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.locale.Language;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CollectionTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.WritableBookContent;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;

/**
 * Extracts and change-tracks bounded {@code MID1} v1 item-stack details using only common
 * (dedicated-server-safe), public Minecraft {@code 26.4.1} APIs with zero reflection.
 *
 * <p>Uses {@link ItemStack#isSameItemSameComponents(ItemStack, ItemStack)} against shallow
 * count-1 snapshots so count-only changes and unchanged ticks produce zero ring traffic and
 * zero hash-collision misses. Failed ring pushes leave the cached slot untouched so the next
 * tick retries automatically.
 */
final class Mc264ItemDetails {
    private static final int MAX_PLAYERS = 256;
    private static final int MENU_MAX_SLOTS = 512;

    private Mc264ItemDetails() {}

    /** Reusable per-thread encoding scratch buffers, allocated lazily on the first changed stack. */
    static final class EncodeScratch {
        private byte[] recBuf;
        private final byte[] ctrlBuf = new byte[ItemDetailsCodec.MID1_HEADER_BYTES];
        private long[] enchHashes;
        private int[] enchLevels;
        private ArrayList<String> lore;
        private ArrayList<String> pages;

        byte[] ensureRecBuf() {
            if (recBuf == null) {
                recBuf = new byte[ItemDetailsCodec.MID1_MAX_RECORD_BYTES];
                enchHashes = new long[ItemDetailsCodec.MAX_ENCHANTMENTS];
                enchLevels = new int[ItemDetailsCodec.MAX_ENCHANTMENTS];
                lore = new ArrayList<>();
                pages = new ArrayList<>();
            }
            return recBuf;
        }
    }

    private static boolean isExposedComponent(DataComponentType<?> type) {
        return type == DataComponents.MAX_STACK_SIZE
            || type == DataComponents.MAX_DAMAGE
            || type == DataComponents.DAMAGE
            || type == DataComponents.UNBREAKABLE
            || type == DataComponents.CUSTOM_NAME
            || type == DataComponents.LORE
            || type == DataComponents.ENCHANTMENTS
            || type == DataComponents.STORED_ENCHANTMENTS
            || type == DataComponents.ENCHANTMENT_GLINT_OVERRIDE
            || type == DataComponents.POTION_CONTENTS
            || type == DataComponents.WRITTEN_BOOK_CONTENT
            || type == DataComponents.WRITABLE_BOOK_CONTENT;
    }

    private static long holderKeyHash(Holder<?> holder) {
        if (holder == null) {
            return 0L;
        }
        Optional<? extends ResourceKey<?>> key = holder.unwrapKey();
        if (key.isEmpty()) {
            return 0L;
        }
        return Xxh64.hash(key.get().identifier().toString());
    }

    private static void sortEnchantRange(long[] hashes, int[] levels, int from, int to) {
        // Insertion sort: range is at most MAX_ENCHANTMENTS (64), zero allocations.
        for (int i = from + 1; i < to; i++) {
            long h = hashes[i];
            int lv = levels[i];
            int j = i - 1;
            while (j >= from && Long.compareUnsigned(hashes[j], h) > 0) {
                hashes[j + 1] = hashes[j];
                levels[j + 1] = levels[j];
                j--;
            }
            hashes[j + 1] = h;
            levels[j + 1] = lv;
        }
    }

    private static int appendEnchantments(
        ItemEnchantments src,
        long[] hashes,
        int[] levels,
        int count,
        boolean[] hasOther
    ) {
        if (src == null || src.isEmpty()) {
            return count;
        }
        int start = count;
        for (Holder<Enchantment> holder : src.keySet()) {
            long h = holderKeyHash(holder);
            if (h == 0L) {
                hasOther[0] = true;
                continue;
            }
            if (count >= ItemDetailsCodec.MAX_ENCHANTMENTS) {
                hasOther[0] = true;
                break;
            }
            hashes[count] = h;
            levels[count] = Math.max(0, src.getLevel(holder));
            count++;
        }
        if (count - start > 1) {
            sortEnchantRange(hashes, levels, start, count);
        }
        return count;
    }

    static String componentPlain(Component comp, int maxBytes) {
        if (comp == null) {
            return "";
        }
        // Request one extra char so ItemDetailsCodec detects truncation and sets FLAG_HAS_OTHER.
        String s = comp.getString(maxBytes + 1);
        return s != null ? s : "";
    }

    /**
     * Returns the stack's {@code CUSTOM_DATA} as SNBT for {@code ITEM_TEXT_CUSTOM_DATA}, without the entries
     * Marrow keeps there, or {@code null} when nothing is left. Stops soon after
     * {@link ItemDetailsCodec#MAX_TOTAL_TEXT_BYTES}, which the codec then reports as too large.
     */
    static String customDataSnbt(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) {
            return null;
        }
        CompoundTag tag = data.copyTag();
        if (tag.keySet().removeIf(Mc264ItemDetails::isMarrowDataKey) && tag.isEmpty()) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        appendSnbt(out, tag);
        return out.toString();
    }

    /** Matches {@code marrow:mcp1} and the {@code marrow_mcp1} family of {@code custom_data.blood}. */
    private static boolean isMarrowDataKey(String key) {
        return key.equals(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG)
            || key.startsWith("marrow_") && key.endsWith("mcp1");
    }

    /**
     * Appends {@code tag} in the form {@code nbt.parse_snbt} reads. {@link Tag#toString()} is no option: it
     * has no size limit and prints lists of mixed types and control characters that parser rejects.
     */
    private static void appendSnbt(StringBuilder out, Tag tag) {
        if (tag instanceof CompoundTag compound) {
            out.append('{');
            String sep = "";
            for (String key : new TreeSet<>(compound.keySet())) {
                if (out.length() > ItemDetailsCodec.MAX_TOTAL_TEXT_BYTES) {
                    return;
                }
                out.append(sep);
                appendQuoted(out, key);
                out.append(':');
                appendSnbt(out, compound.get(key));
                sep = ",";
            }
            out.append('}');
        } else if (tag instanceof CollectionTag list) {
            out.append(list instanceof ByteArrayTag ? "[B;"
                : list instanceof IntArrayTag ? "[I;"
                : list instanceof LongArrayTag ? "[L;" : "[");
            // Like the binary format, a list of mixed types holds its non-compounds as {"":value}.
            boolean compounds = list instanceof ListTag
                && (list.stream().map(Tag::getId).distinct().limit(2).count() > 1
                    || !list.isEmpty() && list.get(0) instanceof CompoundTag);
            String sep = "";
            for (Tag element : list) {
                if (out.length() > ItemDetailsCodec.MAX_TOTAL_TEXT_BYTES) {
                    return;
                }
                out.append(sep);
                boolean wrap = compounds
                    && !(element instanceof CompoundTag c && (c.size() != 1 || !c.contains("")));
                if (wrap) {
                    out.append("{\"\":");
                }
                appendSnbt(out, element);
                if (wrap) {
                    out.append('}');
                }
                sep = ",";
            }
            out.append(']');
        } else if (tag instanceof StringTag string) {
            appendQuoted(out, string.value());
        } else {
            out.append(tag);
        }
    }

    private static void appendQuoted(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < ' ') {
                out.append("\\u").append(HexFormat.of().toHexDigits(c));
            } else {
                if (c == '"' || c == '\\') {
                    out.append('\\');
                }
                out.append(c);
            }
        }
        out.append('"');
    }

    private static int encodeStack(
        EncodeScratch sc, long ownerId, int slot, ItemStack stack, String customData
    ) {
        byte[] dst = sc.ensureRecBuf();
        sc.lore.clear();
        sc.pages.clear();
        boolean[] extra = new boolean[1];

        int maxStack = Math.max(0, stack.getMaxStackSize());
        int maxDamage = Math.max(0, stack.getMaxDamage());
        int damage = maxDamage > 0 ? Math.max(0, stack.getDamageValue()) : 0;
        int flags = 0;

        if (stack.has(DataComponents.UNBREAKABLE)) {
            flags |= ItemDetailsCodec.FLAG_UNBREAKABLE;
        }
        if (stack.hasFoil()) {
            flags |= ItemDetailsCodec.FLAG_GLINT;
        }
        net.minecraft.world.item.equipment.Equippable eq = stack.get(DataComponents.EQUIPPABLE);
        if (eq != null) {
            int slotCode = switch (eq.slot()) {
                case HEAD -> ItemDetailsCodec.EQUIP_HEAD;
                case CHEST -> ItemDetailsCodec.EQUIP_CHEST;
                case LEGS -> ItemDetailsCodec.EQUIP_LEGS;
                case FEET -> ItemDetailsCodec.EQUIP_FEET;
                case BODY -> ItemDetailsCodec.EQUIP_BODY;
                case SADDLE -> ItemDetailsCodec.EQUIP_SADDLE;
                case MAINHAND, OFFHAND -> ItemDetailsCodec.EQUIP_HAND;
            };
            flags |= (slotCode << ItemDetailsCodec.FLAG_EQUIP_SLOT_SHIFT) & ItemDetailsCodec.FLAG_EQUIP_SLOT_MASK;
        }

        String displayName = componentPlain(stack.getHoverName(), ItemDetailsCodec.MAX_NAME_BYTES);
        // Read DataComponents.CUSTOM_NAME directly because ItemStack.getCustomName() falls back
        // to WrittenBookContent.title() even when the book was not renamed.
        Component customComp = stack.get(DataComponents.CUSTOM_NAME);
        String customName = "";
        if (customComp != null) {
            flags |= ItemDetailsCodec.FLAG_CUSTOM_NAME;
            customName = componentPlain(customComp, ItemDetailsCodec.MAX_NAME_BYTES);
        }

        int enchCount = appendEnchantments(
            stack.get(DataComponents.ENCHANTMENTS), sc.enchHashes, sc.enchLevels, 0, extra
        );
        ItemEnchantments stored = stack.get(DataComponents.STORED_ENCHANTMENTS);
        if (stored != null && !stored.isEmpty()) {
            flags |= ItemDetailsCodec.FLAG_STORED_ENCHANTS;
            enchCount = appendEnchantments(stored, sc.enchHashes, sc.enchLevels, enchCount, extra);
        }

        long potionHash = 0L;
        PotionContents potion = stack.get(DataComponents.POTION_CONTENTS);
        if (potion != null) {
            Optional<Holder<Potion>> base = potion.potion();
            if (base.isPresent()) {
                potionHash = holderKeyHash(base.get());
                if (potionHash == 0L) {
                    extra[0] = true;
                }
            }
            if (!potion.customEffects().isEmpty()
                || potion.customColor().isPresent()
                || potion.customName().isPresent()) {
                extra[0] = true;
            }
        }

        ItemLore lore = stack.get(DataComponents.LORE);
        if (lore != null) {
            List<Component> lines = lore.lines();
            int n = lines.size();
            int lim = Math.min(n, ItemDetailsCodec.MAX_LORE_LINES);
            if (n > lim) {
                extra[0] = true;
            }
            for (int i = 0; i < lim; i++) {
                sc.lore.add(componentPlain(lines.get(i), ItemDetailsCodec.MAX_LORE_LINE_BYTES));
            }
        }

        String bookTitle = "";
        String bookAuthor = "";
        WrittenBookContent written = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
        WritableBookContent writable = stack.get(DataComponents.WRITABLE_BOOK_CONTENT);
        if (written != null) {
            Filterable<String> title = written.title();
            if (title != null && title.raw() != null) {
                bookTitle = title.raw();
            }
            if (written.author() != null) {
                bookAuthor = written.author();
            }
            List<Filterable<Component>> pages = written.pages();
            int n = pages.size();
            int lim = Math.min(n, ItemDetailsCodec.MAX_BOOK_PAGES);
            if (n > lim) {
                extra[0] = true;
            }
            for (int i = 0; i < lim; i++) {
                Filterable<Component> fp = pages.get(i);
                sc.pages.add(fp != null ? componentPlain(fp.raw(), ItemDetailsCodec.MAX_BOOK_PAGE_BYTES) : "");
            }
            if (writable != null && !writable.pages().isEmpty()) {
                extra[0] = true;
            }
        } else if (writable != null) {
            List<Filterable<String>> pages = writable.pages();
            int n = pages.size();
            int lim = Math.min(n, ItemDetailsCodec.MAX_BOOK_PAGES);
            if (n > lim) {
                extra[0] = true;
            }
            for (int i = 0; i < lim; i++) {
                Filterable<String> fp = pages.get(i);
                String raw = fp != null ? fp.raw() : null;
                sc.pages.add(raw != null ? raw : "");
            }
        }

        if (!extra[0]) {
            DataComponentPatch patch = stack.getComponentsPatch();
            if (!patch.isEmpty()) {
                DataComponentPatch.SplitResult split = patch.split();
                for (DataComponentType<?> t : split.added().keySet()) {
                    if (!isExposedComponent(t)) {
                        extra[0] = true;
                        break;
                    }
                }
                if (!extra[0]) {
                    for (DataComponentType<?> t : split.removed()) {
                        if (!isExposedComponent(t)) {
                            extra[0] = true;
                            break;
                        }
                    }
                }
            }
        }
        if (extra[0]) {
            flags |= ItemDetailsCodec.FLAG_HAS_OTHER;
        }

        int len = ItemDetailsCodec.encodeSet(
            dst,
            ownerId,
            slot,
            maxStack,
            damage,
            maxDamage,
            flags,
            potionHash,
            sc.enchHashes,
            sc.enchLevels,
            enchCount,
            displayName,
            customName,
            bookTitle,
            bookAuthor,
            sc.lore,
            sc.pages,
            customData,
            false
        );
        sc.lore.clear();
        sc.pages.clear();
        return len;
    }

    /**
     * Encodes the 36-byte {@code ItemDetails} summary for {@code stack} into {@code dst[off..off+36]}
     * by reusing {@link #encodeStack} so counts and {@code FLAG_HAS_OTHER} match {@code MID1} identically.
     */
    static boolean encodeSummary(EncodeScratch sc, ItemStack stack, byte[] dst, int off) {
        if (sc == null || stack == null || stack.isEmpty()) {
            return false;
        }
        // The summary has no text, and custom data already sets FLAG_HAS_OTHER as a patched component.
        int len = encodeStack(sc, 0L, 0, stack, null);
        return len > 0
            && ItemDetailsCodec.copySummaryFromMid1Set(sc.recBuf, len, dst, off) == ItemDetailsCodec.SUMMARY_BYTES;
    }

    static boolean sameStackDetails(ItemStack prev, ItemStack cur) {
        boolean prevEmpty = prev == null || prev.isEmpty();
        boolean curEmpty = cur == null || cur.isEmpty();
        if (prevEmpty || curEmpty) {
            return prevEmpty && curEmpty;
        }
        return ItemStack.isSameItemSameComponents(prev, cur);
    }

    /** Change-tracking publisher for player inventories ({@code 0..41}, including carried slot {@code 41}). */
    static final class PlayerTracker {
        private final HashMap<Long, ItemStack[]> tracked = new HashMap<>();
        private final HashSet<Long> seen = new HashSet<>();
        private final EncodeScratch scratch = new EncodeScratch();
        private Language lastLanguage;
        private boolean pendingClearAll;

        private boolean flushPendingClearAll(HostCoreRuntime runtime) {
            if (!pendingClearAll) {
                return true;
            }
            if (runtime.playerItemDetailsRingAddress() == 0L) {
                pendingClearAll = false;
                return true;
            }
            int n = ItemDetailsCodec.encodeControl(scratch.ctrlBuf, 0, ItemDetailsCodec.OP_CLEAR_ALL, 0L, 0);
            if (n > 0 && runtime.publishPlayerItemDetails(scratch.ctrlBuf, 0, n)) {
                pendingClearAll = false;
                return true;
            }
            return false;
        }

        private void checkLanguage() {
            Language lang = Language.getInstance();
            if (lastLanguage != lang) {
                if (lastLanguage != null && !tracked.isEmpty()) {
                    for (ItemStack[] arr : tracked.values()) {
                        Arrays.fill(arr, null);
                    }
                    pendingClearAll = true;
                }
                lastLanguage = lang;
            }
        }

        void syncPlayers(List<? extends Player> players, HostCoreRuntime runtime) {
            if (runtime == null || !runtime.isInitialized()) {
                return;
            }
            checkLanguage();
            if (!flushPendingClearAll(runtime)) {
                return;
            }
            seen.clear();
            int pCount = players != null ? Math.min(players.size(), MAX_PLAYERS) : 0;
            for (int i = 0; i < pCount; i++) {
                Player p = players.get(i);
                if (p == null) {
                    continue;
                }
                long eid = Mc264Adapter.liveEntityId(p.getId());
                if (eid == 0L) {
                    continue;
                }
                seen.add(Long.valueOf(eid));
                syncOne(p, eid, runtime);
            }
            if (!tracked.isEmpty()) {
                Iterator<Map.Entry<Long, ItemStack[]>> it = tracked.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<Long, ItemStack[]> entry = it.next();
                    if (!seen.contains(entry.getKey())) {
                        long eid = entry.getKey().longValue();
                        int n = ItemDetailsCodec.encodeControl(
                            scratch.ctrlBuf, 0, ItemDetailsCodec.OP_CLEAR_OWNER, eid, 0
                        );
                        if (runtime.playerItemDetailsRingAddress() == 0L
                            || (n > 0 && runtime.publishPlayerItemDetails(scratch.ctrlBuf, 0, n))) {
                            it.remove();
                        }
                    }
                }
            }
            seen.clear();
        }

        void syncSinglePlayer(Player player, long eid, boolean pruneOthers, HostCoreRuntime runtime) {
            if (player == null || eid == 0L || runtime == null || !runtime.isInitialized()) {
                return;
            }
            checkLanguage();
            if (!flushPendingClearAll(runtime)) {
                return;
            }
            if (pruneOthers && !tracked.isEmpty()) {
                Iterator<Map.Entry<Long, ItemStack[]>> it = tracked.entrySet().iterator();
                while (it.hasNext()) {
                    long other = it.next().getKey().longValue();
                    if (other != eid) {
                        int n = ItemDetailsCodec.encodeControl(
                            scratch.ctrlBuf, 0, ItemDetailsCodec.OP_CLEAR_OWNER, other, 0
                        );
                        if (runtime.playerItemDetailsRingAddress() == 0L
                            || (n > 0 && runtime.publishPlayerItemDetails(scratch.ctrlBuf, 0, n))) {
                            it.remove();
                        }
                    }
                }
            }
            syncOne(player, eid, runtime);
        }

        private void syncOne(Player player, long eid, HostCoreRuntime runtime) {
            Long key = Long.valueOf(eid);
            ItemStack[] prev = tracked.get(key);
            Inventory inv = player.getInventory();
            int invSize = inv != null ? Math.min(PlayerInvSync.PLAYER_INV_SLOTS, inv.getContainerSize()) : 0;
            AbstractContainerMenu menu = player.containerMenu;
            for (int s = 0; s < PlayerInvSync.PLAYER_TOTAL_SLOTS; s++) {
                ItemStack cur;
                if (s < PlayerInvSync.PLAYER_INV_SLOTS) {
                    cur = s < invSize ? inv.getItem(s) : ItemStack.EMPTY;
                } else {
                    cur = menu != null ? menu.getCarried() : ItemStack.EMPTY;
                }
                ItemStack old = prev != null ? prev[s] : null;
                if (sameStackDetails(old, cur)) {
                    continue;
                }
                if (cur == null || cur.isEmpty()) {
                    int n = ItemDetailsCodec.encodeControl(
                        scratch.ctrlBuf, 0, ItemDetailsCodec.OP_CLEAR_SLOT, eid, s
                    );
                    if (n > 0 && runtime.publishPlayerItemDetails(scratch.ctrlBuf, 0, n)) {
                        if (prev != null) {
                            prev[s] = null;
                        }
                    }
                } else {
                    int n = encodeStack(scratch, eid, s, cur, customDataSnbt(cur));
                    if (n > 0 && runtime.publishPlayerItemDetails(scratch.recBuf, 0, n)) {
                        if (prev == null) {
                            prev = new ItemStack[PlayerInvSync.PLAYER_TOTAL_SLOTS];
                            tracked.put(key, prev);
                        }
                        prev[s] = cur.copyWithCount(1);
                    }
                }
            }
        }

        void removePlayer(long eid, HostCoreRuntime runtime) {
            Long key = Long.valueOf(eid);
            if (!tracked.containsKey(key)) {
                return;
            }
            if (runtime == null || runtime.playerItemDetailsRingAddress() == 0L) {
                tracked.remove(key);
                return;
            }
            int n = ItemDetailsCodec.encodeControl(scratch.ctrlBuf, 0, ItemDetailsCodec.OP_CLEAR_OWNER, eid, 0);
            if (n > 0 && runtime.publishPlayerItemDetails(scratch.ctrlBuf, 0, n)) {
                tracked.remove(key);
            }
        }

        void onInactive(HostCoreRuntime runtime) {
            if (!tracked.isEmpty()) {
                tracked.clear();
                pendingClearAll = true;
            }
            if (pendingClearAll && runtime != null) {
                flushPendingClearAll(runtime);
            }
        }

        void resetLocal() {
            tracked.clear();
            seen.clear();
            lastLanguage = null;
            pendingClearAll = false;
        }
    }

    /** Change-tracking publisher for the local client's currently open {@link AbstractContainerMenu}. */
    static final class MenuTracker {
        private final EncodeScratch scratch = new EncodeScratch();
        private ItemStack[] slots;
        private boolean active;
        private int lastContainerId;
        private int lastSlotCount;
        private Language lastLanguage;
        private boolean pendingClearAll;

        private boolean flushPendingClearAll(HostCoreRuntime runtime) {
            if (!pendingClearAll) {
                return true;
            }
            if (runtime.menuItemDetailsRingAddress() == 0L) {
                pendingClearAll = false;
                return true;
            }
            int n = ItemDetailsCodec.encodeControl(scratch.ctrlBuf, 0, ItemDetailsCodec.OP_CLEAR_ALL, 0L, 0);
            if (n > 0 && runtime.publishMenuItemDetails(scratch.ctrlBuf, 0, n)) {
                pendingClearAll = false;
                return true;
            }
            return false;
        }

        void syncMenu(AbstractContainerMenu menu, int slotCount, HostCoreRuntime runtime) {
            if (menu == null || runtime == null || !runtime.isInitialized()) {
                return;
            }
            int cid = menu.containerId;
            int sc = Math.max(0, Math.min(slotCount, MENU_MAX_SLOTS));
            Language lang = Language.getInstance();
            if (!active || lastContainerId != cid || lastLanguage != lang) {
                if (active) {
                    if (slots != null) {
                        Arrays.fill(slots, 0, lastSlotCount, null);
                    }
                    pendingClearAll = true;
                }
                active = true;
                lastContainerId = cid;
                lastSlotCount = 0;
                lastLanguage = lang;
            }
            if (!flushPendingClearAll(runtime)) {
                return;
            }
            long ownerId = Integer.toUnsignedLong(cid);
            for (int i = 0; i < sc; i++) {
                Slot slotObj = menu.slots.get(i);
                ItemStack cur = slotObj != null ? slotObj.getItem() : ItemStack.EMPTY;
                ItemStack old = (slots != null && i < slots.length) ? slots[i] : null;
                if (sameStackDetails(old, cur)) {
                    continue;
                }
                if (cur == null || cur.isEmpty()) {
                    int n = ItemDetailsCodec.encodeControl(
                        scratch.ctrlBuf, 0, ItemDetailsCodec.OP_CLEAR_SLOT, ownerId, i
                    );
                    if (n > 0 && runtime.publishMenuItemDetails(scratch.ctrlBuf, 0, n)) {
                        if (slots != null) {
                            slots[i] = null;
                        }
                    }
                } else {
                    int n = encodeStack(scratch, ownerId, i, cur, customDataSnbt(cur));
                    if (n > 0 && runtime.publishMenuItemDetails(scratch.recBuf, 0, n)) {
                        if (slots == null) {
                            slots = new ItemStack[MENU_MAX_SLOTS];
                        }
                        slots[i] = cur.copyWithCount(1);
                    }
                }
            }
            int newTrackedCount = sc;
            if (slots != null && lastSlotCount > sc) {
                for (int i = sc; i < lastSlotCount; i++) {
                    if (slots[i] != null) {
                        int n = ItemDetailsCodec.encodeControl(
                            scratch.ctrlBuf, 0, ItemDetailsCodec.OP_CLEAR_SLOT, ownerId, i
                        );
                        if (n > 0 && runtime.publishMenuItemDetails(scratch.ctrlBuf, 0, n)) {
                            slots[i] = null;
                        } else {
                            newTrackedCount = Math.max(newTrackedCount, i + 1);
                        }
                    }
                }
            }
            lastSlotCount = newTrackedCount;
        }

        void onClosedOrInactive(HostCoreRuntime runtime) {
            if (active) {
                if (slots != null) {
                    Arrays.fill(slots, 0, lastSlotCount, null);
                }
                active = false;
                lastSlotCount = 0;
                pendingClearAll = true;
            }
            if (pendingClearAll && runtime != null) {
                flushPendingClearAll(runtime);
            }
        }

        void resetLocal() {
            if (slots != null) {
                Arrays.fill(slots, null);
            }
            active = false;
            lastContainerId = 0;
            lastSlotCount = 0;
            lastLanguage = null;
            pendingClearAll = false;
        }
    }
}
