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
import net.minecraft.core.component.BlockTransformer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.locale.Language;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.ShortTag;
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
import net.minecraft.world.item.component.BlockTransformers;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
import net.minecraft.world.item.consume_effects.ConsumeEffect;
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
    private static final int MENU_MAX_SLOTS = 512;
    /** Maximum emitted SNBT container nesting depth (matches {@code Mc264StackSerializer.MAX_NBT_DEPTH}). */
    static final int MAX_CUSTOM_DATA_DEPTH = 64;

    private Mc264ItemDetails() {}

    /** Reusable per-thread encoding scratch buffers, allocated lazily on the first changed stack. */
    static final class EncodeScratch {
        private byte[] recBuf;
        private final byte[] ctrlBuf = new byte[ItemDetailsCodec.MID1_HEADER_BYTES];
        private final boolean[] customDataTooLarge = new boolean[1];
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
            || type == DataComponents.WRITABLE_BOOK_CONTENT
            || type == DataComponents.BLOCK_TRANSFORMER
            || type == DataComponents.TOOLTIP_DISPLAY
            || type == DataComponents.FOOD
            || type == DataComponents.CONSUMABLE;
    }


    static int encodeEnchantments(ItemStack stack, long[] hashes, int[] levels) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        boolean[] extra = new boolean[1];
        int n = appendEnchantments(stack.get(DataComponents.ENCHANTMENTS), hashes, levels, 0, extra);
        ItemEnchantments stored = stack.get(DataComponents.STORED_ENCHANTMENTS);
        if (stored != null && !stored.isEmpty()) {
            n = appendEnchantments(stored, hashes, levels, n, extra);
        }
        return n;
    }

    static byte[] encodeTextField(ItemStack stack, int kind, int index) {
        if (stack == null || stack.isEmpty() || index < 0) {
            return null;
        }
        return switch (kind) {
            case 0 -> index == 0
                ? ItemDetailsCodec.encodeBoundedUtf8(componentPlain(stack.getHoverName(), ItemDetailsCodec.MAX_NAME_BYTES), ItemDetailsCodec.MAX_NAME_BYTES)
                : null;
            case 1 -> {
                if (index != 0) yield null;
                Component c = stack.get(DataComponents.CUSTOM_NAME);
                yield c != null
                    ? ItemDetailsCodec.encodeBoundedUtf8(componentPlain(c, ItemDetailsCodec.MAX_NAME_BYTES), ItemDetailsCodec.MAX_NAME_BYTES)
                    : null;
            }
            case 2 -> {
                ItemLore lore = stack.get(DataComponents.LORE);
                if (lore == null || index >= ItemDetailsCodec.MAX_LORE_LINES || index >= lore.lines().size()) yield null;
                yield ItemDetailsCodec.encodeBoundedUtf8(
                    componentPlain(lore.lines().get(index), ItemDetailsCodec.MAX_LORE_LINE_BYTES),
                    ItemDetailsCodec.MAX_LORE_LINE_BYTES);
            }
            case 3 -> {
                if (index != 0) yield null;
                WrittenBookContent wb = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
                if (wb == null || wb.title() == null || wb.title().raw() == null) yield null;
                yield ItemDetailsCodec.encodeBoundedUtf8(wb.title().raw(), ItemDetailsCodec.MAX_TITLE_BYTES);
            }
            case 4 -> {
                if (index != 0) yield null;
                WrittenBookContent wb = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
                if (wb == null || wb.author() == null) yield null;
                yield ItemDetailsCodec.encodeBoundedUtf8(wb.author(), ItemDetailsCodec.MAX_AUTHOR_BYTES);
            }
            case 5 -> {
                if (index >= ItemDetailsCodec.MAX_BOOK_PAGES) yield null;
                WrittenBookContent wb = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
                if (wb != null) {
                    if (index >= wb.pages().size()) yield null;
                    Filterable<Component> fp = wb.pages().get(index);
                    yield ItemDetailsCodec.encodeBoundedUtf8(
                        fp != null ? componentPlain(fp.raw(), ItemDetailsCodec.MAX_BOOK_PAGE_BYTES) : "",
                        ItemDetailsCodec.MAX_BOOK_PAGE_BYTES);
                }
                WritableBookContent wr = stack.get(DataComponents.WRITABLE_BOOK_CONTENT);
                if (wr == null || index >= wr.pages().size()) yield null;
                Filterable<String> fp = wr.pages().get(index);
                String raw = (fp != null && fp.raw() != null) ? fp.raw() : "";
                yield ItemDetailsCodec.encodeBoundedUtf8(raw, ItemDetailsCodec.MAX_BOOK_PAGE_BYTES);
            }
            case 6 -> {
                if (index != 0) yield null;
                boolean[] tooLarge = new boolean[1];
                String snbt = customDataSnbt(stack, tooLarge);
                if (tooLarge[0] || snbt == null) yield null;
                byte[] raw = snbt.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                yield raw.length <= ItemDetailsCodec.MAX_TOTAL_TEXT_BYTES ? raw : null;
            }
            default -> null;
        };
    }

    private static boolean hasUnexposedConsumeEffects(Consumable cons) {
        int total = 0;
        for (ConsumeEffect ce : cons.onConsumeEffects()) {
            if (!(ce instanceof ApplyStatusEffectsConsumeEffect ase)) {
                return true;
            }
            total += ase.effects().size();
            if (total > com.marrow.hostcore.HostQueryCodec.MAX_CONSUME_EFFECTS) {
                return true;
            }
        }
        return false;
    }

    static long holderKeyHash(Holder<?> holder) {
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
     * Marrow keeps there, or {@code null} when absent, empty after stripping Marrow's entries, or rejected
     * by the {@link ItemDetailsCodec#MAX_TOTAL_TEXT_BYTES} UTF-8 cap or {@link #MAX_CUSTOM_DATA_DEPTH}
     * nesting cap (in which case {@code tooLarge[0]} is set to {@code true}).
     */
    static String customDataSnbt(ItemStack stack, boolean[] tooLarge) {
        if (tooLarge != null) {
            tooLarge[0] = false;
        }
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) {
            return null;
        }
        if (data.isEmpty()) {
            return "{}";
        }
        CompoundTag tag = data.copyTag();
        if (tag.keySet().removeIf(Mc264ItemDetails::isMarrowDataKey) && tag.isEmpty()) {
            return null;
        }
        SnbtWriter writer = new SnbtWriter(ItemDetailsCodec.MAX_TOTAL_TEXT_BYTES);
        if (!writer.appendTag(tag, 0)) {
            if (tooLarge != null) {
                tooLarge[0] = true;
            }
            return null;
        }
        return writer.out.toString();
    }

    /** Matches {@code marrow:mcp1} and the exact wrapper keys of {@code custom_data.blood}. */
    static boolean isMarrowDataKey(String key) {
        return switch (key) {
            case Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG,
                "marrow_mcp1",
                "marrow_rs_mcp1",
                "marrow_eio_mcp1",
                "marrow_lio_mcp1",
                "marrow_mek_mcp1" -> true;
            default -> false;
        };
    }

    /**
     * Bounded SNBT writer producing the exact form {@code nbt.parse_snbt} reads. {@link Tag#toString()}
     * is not used because it has no UTF-8 byte or depth limit and prints mixed lists and control
     * characters that {@code nbt.parse_snbt} rejects.
     */
    private static final class SnbtWriter {
        private final StringBuilder out = new StringBuilder();
        private final int maxUtf8Bytes;
        private int utf8Bytes;

        private SnbtWriter(int maxUtf8Bytes) {
            this.maxUtf8Bytes = maxUtf8Bytes;
        }

        private boolean appendAscii(char c) {
            if (utf8Bytes >= maxUtf8Bytes) {
                return false;
            }
            out.append(c);
            utf8Bytes++;
            return true;
        }

        private boolean appendAscii(String s) {
            int n = s.length();
            if (n > maxUtf8Bytes - utf8Bytes) {
                return false;
            }
            out.append(s);
            utf8Bytes += n;
            return true;
        }

        private boolean appendTag(Tag tag, int depth) {
            if (tag == null) {
                return false;
            }
            if (tag instanceof CompoundTag compound) {
                if (depth >= MAX_CUSTOM_DATA_DEPTH || !appendAscii('{')) {
                    return false;
                }
                int size = compound.size();
                if (size > 0) {
                    // Minimum 5 bytes per entry: `"":0` plus `,` (or closing `}` on the last entry).
                    if (size > (maxUtf8Bytes - utf8Bytes) / 5) {
                        return false;
                    }
                    boolean first = true;
                    for (String key : new TreeSet<>(compound.keySet())) {
                        if (!first && !appendAscii(',')) {
                            return false;
                        }
                        first = false;
                        if (!appendQuoted(key) || !appendAscii(':') || !appendTag(compound.get(key), depth + 1)) {
                            return false;
                        }
                    }
                }
                return appendAscii('}');
            }
            if (tag instanceof ByteArrayTag bytes) {
                byte[] arr = bytes.getAsByteArray();
                if (!appendAscii("[B;") || arr.length > (maxUtf8Bytes - utf8Bytes) / 3) {
                    return false;
                }
                for (int i = 0; i < arr.length; i++) {
                    if ((i > 0 && !appendAscii(','))
                        || !appendAscii(Byte.toString(arr[i]))
                        || !appendAscii('b')) {
                        return false;
                    }
                }
                return appendAscii(']');
            }
            if (tag instanceof IntArrayTag ints) {
                int[] arr = ints.getAsIntArray();
                if (!appendAscii("[I;") || arr.length > (maxUtf8Bytes - utf8Bytes) / 2) {
                    return false;
                }
                for (int i = 0; i < arr.length; i++) {
                    if ((i > 0 && !appendAscii(',')) || !appendAscii(Integer.toString(arr[i]))) {
                        return false;
                    }
                }
                return appendAscii(']');
            }
            if (tag instanceof LongArrayTag longs) {
                long[] arr = longs.getAsLongArray();
                if (!appendAscii("[L;") || arr.length > (maxUtf8Bytes - utf8Bytes) / 3) {
                    return false;
                }
                for (int i = 0; i < arr.length; i++) {
                    if ((i > 0 && !appendAscii(','))
                        || !appendAscii(Long.toString(arr[i]))
                        || !appendAscii('L')) {
                        return false;
                    }
                }
                return appendAscii(']');
            }
            if (tag instanceof ListTag list) {
                if (depth >= MAX_CUSTOM_DATA_DEPTH || !appendAscii('[')) {
                    return false;
                }
                int size = list.size();
                if (size > 0) {
                    // Minimum 2 bytes per element: `0` plus `,` (or closing `]` on the last element).
                    if (size > (maxUtf8Bytes - utf8Bytes) / 2) {
                        return false;
                    }
                    // Like vanilla's binary format, a compound or mixed-type list wraps non-compounds
                    // and single-`""`-key compounds as {"":value}.
                    boolean compounds = false;
                    byte firstId = 0;
                    for (int i = 0; i < size; i++) {
                        Tag el = list.get(i);
                        if (el == null) {
                            return false;
                        }
                        byte id = el.getId();
                        if (i == 0) {
                            firstId = id;
                            if (id == Tag.TAG_COMPOUND) {
                                compounds = true;
                                break;
                            }
                        } else if (id != firstId) {
                            compounds = true;
                            break;
                        }
                    }
                    for (int i = 0; i < size; i++) {
                        if (i > 0 && !appendAscii(',')) {
                            return false;
                        }
                        Tag element = list.get(i);
                        if (element == null) {
                            return false;
                        }
                        boolean wrap = compounds
                            && !(element instanceof CompoundTag c && (c.size() != 1 || !c.contains("")));
                        int childDepth = depth + 1;
                        if (wrap) {
                            if (childDepth >= MAX_CUSTOM_DATA_DEPTH || !appendAscii("{\"\":")) {
                                return false;
                            }
                            childDepth++;
                        }
                        if (!appendTag(element, childDepth)) {
                            return false;
                        }
                        if (wrap && !appendAscii('}')) {
                            return false;
                        }
                    }
                }
                return appendAscii(']');
            }
            if (tag instanceof StringTag string) {
                return appendQuoted(string.value());
            }
            if (tag instanceof ByteTag b) {
                return appendAscii(Byte.toString(b.value())) && appendAscii('b');
            }
            if (tag instanceof ShortTag s) {
                return appendAscii(Short.toString(s.value())) && appendAscii('s');
            }
            if (tag instanceof IntTag n) {
                return appendAscii(Integer.toString(n.value()));
            }
            if (tag instanceof LongTag l) {
                return appendAscii(Long.toString(l.value())) && appendAscii('L');
            }
            if (tag instanceof FloatTag f) {
                return appendAscii(Float.toString(f.value())) && appendAscii('f');
            }
            if (tag instanceof DoubleTag d) {
                return appendAscii(Double.toString(d.value())) && appendAscii('d');
            }
            // Fail closed on EndTag or any unexpected Tag implementation.
            return false;
        }

        private boolean appendQuoted(String s) {
            if (s == null || !appendAscii('"')) {
                return false;
            }
            // Every UTF-16 char emits at least one UTF-8 byte, plus one byte for the closing quote.
            if (s.length() >= maxUtf8Bytes - utf8Bytes) {
                return false;
            }
            HexFormat hex = HexFormat.of();
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c < ' ' || c == 0x7F) {
                    if (6 > maxUtf8Bytes - utf8Bytes) {
                        return false;
                    }
                    out.append("\\u").append(hex.toHexDigits(c));
                    utf8Bytes += 6;
                } else if (c == '"' || c == '\\') {
                    if (2 > maxUtf8Bytes - utf8Bytes) {
                        return false;
                    }
                    out.append('\\').append(c);
                    utf8Bytes += 2;
                } else if (c < 0x80) {
                    if (!appendAscii(c)) {
                        return false;
                    }
                } else if (c < 0x800) {
                    if (2 > maxUtf8Bytes - utf8Bytes) {
                        return false;
                    }
                    out.append(c);
                    utf8Bytes += 2;
                } else if (Character.isHighSurrogate(c)) {
                    if (i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                        if (4 > maxUtf8Bytes - utf8Bytes) {
                            return false;
                        }
                        out.append(c).append(s.charAt(++i));
                        utf8Bytes += 4;
                    } else if (!appendAscii('?')) {
                        return false;
                    }
                } else if (Character.isLowSurrogate(c)) {
                    if (!appendAscii('?')) {
                        return false;
                    }
                } else {
                    if (3 > maxUtf8Bytes - utf8Bytes) {
                        return false;
                    }
                    out.append(c);
                    utf8Bytes += 3;
                }
            }
            return appendAscii('"');
        }
    }

    private static int encodeStack(
        EncodeScratch sc, long ownerId, int slot, ItemStack stack, boolean includeCustomData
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
        TooltipDisplay tooltipDisplay = stack.get(DataComponents.TOOLTIP_DISPLAY);
        if (tooltipDisplay != null && tooltipDisplay.hideTooltip()) {
            flags |= ItemDetailsCodec.FLAG_HIDE_TOOLTIP;
        }
        if (stack.has(DataComponents.CONTAINER)) {
            flags |= ItemDetailsCodec.FLAG_HAS_CONTAINER;
        }
        if (stack.has(DataComponents.BUNDLE_CONTENTS)) {
            flags |= ItemDetailsCodec.FLAG_HAS_BUNDLE;
        }
        if (stack.has(DataComponents.CONTAINER_LOOT)) {
            flags |= ItemDetailsCodec.FLAG_HAS_LOOT_TABLE;
        }
        if (stack.has(DataComponents.BLOCK_ENTITY_DATA)) {
            flags |= ItemDetailsCodec.FLAG_HAS_BLOCK_ENTITY_DATA;
        }
        if (stack.has(DataComponents.GLIDER)) {
            flags |= ItemDetailsCodec.FLAG_GLIDER;
        }
        if (stack.has(DataComponents.DEATH_PROTECTION)) {
            flags |= ItemDetailsCodec.FLAG_DEATH_PROTECTION;
        }
        if (net.minecraft.world.item.enchantment.EnchantmentHelper.has(
                stack, net.minecraft.world.item.enchantment.EnchantmentEffectComponents.PREVENT_ARMOR_CHANGE)) {
            flags |= ItemDetailsCodec.FLAG_PREVENT_ARMOR_CHANGE;
        }
        if (net.minecraft.world.item.enchantment.EnchantmentHelper.has(
                stack, net.minecraft.world.item.enchantment.EnchantmentEffectComponents.PREVENT_EQUIPMENT_DROP)) {
            flags |= ItemDetailsCodec.FLAG_PREVENT_EQUIPMENT_DROP;
        }
        if (!stack.getItem().canFitInsideContainerItems() || Mc264ItemComponents.isBlockedFromContainer(stack)) {
            flags |= ItemDetailsCodec.FLAG_NO_CONTAINER_NEST;
        }
        Holder<BlockTransformer> transformer = stack.get(DataComponents.BLOCK_TRANSFORMER);
        if (transformer != null) {
            if (transformer.is(BlockTransformers.SHOVEL)) {
                flags |= ItemDetailsCodec.FLAG_TRANSFORMER_SHOVEL;
            } else if (transformer.is(BlockTransformers.AXE)) {
                flags |= ItemDetailsCodec.FLAG_TRANSFORMER_AXE;
            } else if (transformer.is(BlockTransformers.HOE)) {
                flags |= ItemDetailsCodec.FLAG_TRANSFORMER_HOE;
            } else if (transformer.is(BlockTransformers.HONEYCOMB)) {
                flags |= ItemDetailsCodec.FLAG_TRANSFORMER_HONEYCOMB;
            } else {
                extra[0] = true;
            }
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
                    if (t == DataComponents.TOOLTIP_DISPLAY && tooltipDisplay != null
                        && (!tooltipDisplay.hiddenComponents().isEmpty()
                            || tooltipDisplay.splitLines() != TooltipDisplay.DEFAULT.splitLines())) {
                        extra[0] = true;
                        break;
                    }
                    if (t == DataComponents.CONSUMABLE) {
                        Consumable cons = stack.get(DataComponents.CONSUMABLE);
                        if (cons != null && hasUnexposedConsumeEffects(cons)) {
                            extra[0] = true;
                            break;
                        }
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

        String customData = null;
        sc.customDataTooLarge[0] = false;
        if (includeCustomData) {
            customData = customDataSnbt(stack, sc.customDataTooLarge);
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
            sc.customDataTooLarge[0],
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
        int len = encodeStack(sc, 0L, 0, stack, false);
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
        private final PlayerInvSync.OverflowTracker overflowTracker =
            new PlayerInvSync.OverflowTracker("item-details");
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
            int pCount = overflowTracker.observe(players != null ? players.size() : 0, runtime.diagnostics());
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
                    int n = encodeStack(scratch, eid, s, cur, true);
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
            overflowTracker.reset();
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
                    int n = encodeStack(scratch, ownerId, i, cur, true);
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
