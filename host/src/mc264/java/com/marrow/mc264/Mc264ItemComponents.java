package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.DataResult;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.SeededContainerLoot;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.item.component.UseRemainder;
import net.minecraft.world.item.consume_effects.ApplyStatusEffectsConsumeEffect;
import net.minecraft.world.item.consume_effects.ConsumeEffect;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;

/**
 * Dedicated-server-safe synchronous item data-component ({@code MCP1}) query, validation,
 * loot-seed redaction, sibling-preserving merge, and atomic container-extraction bridge for
 * Minecraft {@code 26.4.1}.
 *
 * <p>Intentionally contains zero {@code net.minecraft.client.*} references; client-only
 * {@link HostQueryCodec#OP_MENU_ITEM_META} is supplied via an injected callback when not on a
 * dedicated server.
 */
public final class Mc264ItemComponents implements HostQueryCodec.Handler {
    private static final String LECTERN_BOOK_KEY = "Book";
    private static final int MAX_BUNDLE_SEL_CACHE = 128;
    private static final long HASH_CUSTOM_DATA = Xxh64.hash(ComponentInternBridge.KEY_CUSTOM_DATA);
    private static final long HASH_BAR = Xxh64.hash(ComponentInternBridge.KEY_BAR);
    private static final long HASH_PAGE_COUNT = Xxh64.hash(ComponentInternBridge.KEY_PAGE_COUNT);

    /** Client-injected dynamic item-name resolver (null on dedicated servers). */
    @FunctionalInterface
    interface DynamicNameResolver {
        Component resolve(ItemStack stack, long itemHash);
    }

    private static final class StackClickSession {
        final long selfHash;
        final int selfMeta;
        final int selfCount;
        final long otherHash;
        final int otherMeta;
        final int otherCount;
        final int playerId;
        final int containerId;
        final int slotIndex;
        final byte kind;
        final byte action;
        final int flags;
        final Slot slot;
        final boolean allowMod;
        boolean hasResult;
        ItemStack newSelf = ItemStack.EMPTY;
        ItemStack newOther = ItemStack.EMPTY;

        StackClickSession(
            long selfHash, int selfMeta, int selfCount,
            long otherHash, int otherMeta, int otherCount,
            int playerId, int containerId, int slotIndex,
            byte kind, byte action, int flags, Slot slot, boolean allowMod
        ) {
            this.selfHash = selfHash;
            this.selfMeta = selfMeta;
            this.selfCount = selfCount;
            this.otherHash = otherHash;
            this.otherMeta = otherMeta;
            this.otherCount = otherCount;
            this.playerId = playerId;
            this.containerId = containerId;
            this.slotIndex = slotIndex;
            this.kind = kind;
            this.action = action;
            this.flags = flags;
            this.slot = slot;
            this.allowMod = allowMod;
        }
    }

    private static volatile DynamicNameResolver activeNameResolver;
    private volatile HostQueryCodec.Handler clientTooltipHandler;
    private volatile HostQueryCodec.Handler clientMenuHandler;
    private final ThreadLocal<StackClickSession> activeStackClick = new ThreadLocal<>();

    private final HostCoreRuntime runtime;
    private final Mc264StackSerializer serializer;
    private final Supplier<HolderLookup.Provider> registries;
    private final LongFunction<Item> itemResolver;
    private final ToIntFunction<ItemStack> stackInterner;
    private final IntFunction<ServerPlayer> serverPlayerResolver;
    private final Consumer<ServerPlayer> serverPlayerInvChanged;
    private final IntUnaryOperator clientMenuMetaSupplier;

    private final ThreadLocal<Mc264ItemDetails.EncodeScratch> detailScratch =
        ThreadLocal.withInitial(Mc264ItemDetails.EncodeScratch::new);
    private final Object bundleSelLock = new Object();
    private final LinkedHashMap<Integer, Integer> bundleSelectedByMeta =
        new LinkedHashMap<>(32, 0.75f, true) {
            private static final long serialVersionUID = 1L;
            @Override
            protected boolean removeEldestEntry(Map.Entry<Integer, Integer> eldest) {
                return size() > MAX_BUNDLE_SEL_CACHE;
            }
        };

    Mc264ItemComponents(
        HostCoreRuntime runtime,
        Mc264StackSerializer serializer,
        Supplier<HolderLookup.Provider> registries,
        LongFunction<Item> itemResolver,
        ToIntFunction<ItemStack> stackInterner,
        IntFunction<ServerPlayer> serverPlayerResolver,
        Consumer<ServerPlayer> serverPlayerInvChanged,
        IntUnaryOperator clientMenuMetaSupplier
    ) {
        this.runtime = runtime;
        this.serializer = serializer;
        this.registries = registries;
        this.itemResolver = itemResolver;
        this.stackInterner = stackInterner;
        this.serverPlayerResolver = serverPlayerResolver;
        this.serverPlayerInvChanged = serverPlayerInvChanged;
        this.clientMenuMetaSupplier = clientMenuMetaSupplier;
    }

    /** Installs or clears the client-only tooltip {@link HostQueryCodec.Handler} (ops 14..22). */
    void setClientTooltipHandler(HostQueryCodec.Handler handler) {
        this.clientTooltipHandler = handler;
    }

    /** Installs or clears the client-only extended menu {@link HostQueryCodec.Handler} (ops 28..31, 37). */
    void setClientMenuHandler(HostQueryCodec.Handler handler) {
        this.clientMenuHandler = handler;
    }

    /** Installs or clears the client-only dynamic {@code Item.getName} resolver. */
    void setDynamicNameResolver(DynamicNameResolver resolver) {
        activeNameResolver = resolver;
    }

    /** Resolves a client-side dynamic display name for a Marrow item, or {@code null} to keep default. */
    static Component resolveDynamicName(HostCoreRuntime runtime, ItemStack stack, long itemHash) {
        if (runtime == null || runtime.isDedicatedServer()) {
            return null;
        }
        DynamicNameResolver r = activeNameResolver;
        return r != null ? r.resolve(stack, itemHash) : null;
    }

    /** Clears transient client-side bundle selection state on world/epoch reset. */
    void clearCaches() {
        synchronized (bundleSelLock) {
            bundleSelectedByMeta.clear();
        }
    }

    /** Records a live {@link BundleContents#getSelectedItemIndex()} (transient, omitted from CODEC). */
    void noteBundleSelection(int metaId, ItemStack stack) {
        if (metaId == ComponentInternBridge.META_ID_EMPTY
            || metaId == ComponentInternBridge.META_ID_INVALID
            || stack == null || stack.isEmpty()) {
            return;
        }
        BundleContents bc = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bc == null) {
            return;
        }
        int sel = bc.getSelectedItemIndex();
        synchronized (bundleSelLock) {
            if (sel == BundleContents.NO_SELECTED_ITEM_INDEX || sel < 0) {
                bundleSelectedByMeta.remove(Integer.valueOf(metaId));
            } else {
                bundleSelectedByMeta.put(Integer.valueOf(metaId), Integer.valueOf(sel));
            }
        }
    }

    private int lookupBundleSelection(int metaId, int fallback) {
        synchronized (bundleSelLock) {
            Integer v = bundleSelectedByMeta.get(Integer.valueOf(metaId));
            return v != null ? v.intValue() : fallback;
        }
    }

    @Override
    public long handle(int op, byte[] in, byte[] out) {
        return switch (op) {
            case HostQueryCodec.OP_COMPONENT_READ -> handleComponentRead(in, out);
            case HostQueryCodec.OP_ITEM_CONTAINER_INFO -> handleContainerInfo(in, out);
            case HostQueryCodec.OP_ITEM_CONTAINER_SLOTS -> handleContainerSlots(in, out);
            case HostQueryCodec.OP_ITEM_CONTAINER_LOOT_TABLE -> handleContainerLootTable(in, out);
            case HostQueryCodec.OP_ITEM_FOOD -> handleItemFood(in, out);
            case HostQueryCodec.OP_ITEM_CONSUME_EFFECTS -> handleItemConsumeEffects(in, out);
            case HostQueryCodec.OP_ITEM_DETAILS_FOR -> handleItemDetailsFor(in, out);
            case HostQueryCodec.OP_ITEM_ENCHANTMENTS_FOR -> handleItemEnchantmentsFor(in, out);
            case HostQueryCodec.OP_ITEM_TEXT_FOR -> handleItemTextFor(in, out);
            case HostQueryCodec.OP_MENU_ITEM_META -> handleMenuItemMeta(in, out);
            case HostQueryCodec.OP_COMPONENT_INTERN_CLIENT -> handleComponentInternClient(in, out);
            case HostQueryCodec.OP_COMPONENT_MERGE -> handleComponentMerge(in, out);
            case HostQueryCodec.OP_PLAYER_SLOT_CONTAINER_EXTRACT -> handlePlayerSlotContainerExtract(in, out);
            case HostQueryCodec.OP_TOOLTIP_CONTEXT,
                 HostQueryCodec.OP_TOOLTIP_SUPPRESS,
                 HostQueryCodec.OP_TOOLTIP_ADD_LINE,
                 HostQueryCodec.OP_TOOLTIP_ADD_COMPONENT,
                 HostQueryCodec.OP_TOOLTIP_SET_NAME,
                 HostQueryCodec.OP_TOOLTIP_PLACED_RECT,
                 HostQueryCodec.OP_TOOLTIP_LOCK_SLOT,
                 HostQueryCodec.OP_ITEM_TOOLTIP_LINES,
                 HostQueryCodec.OP_TOOLTIP_SHOW_ITEM -> {
                HostQueryCodec.Handler h = this.clientTooltipHandler;
                yield h != null ? h.handle(op, in, out) : HostQueryCodec.ERR_NOT_FOUND;
            }
            case HostQueryCodec.OP_ITEM_STACK_CLICK_CONTEXT -> handleStackClickContext(in, out);
            case HostQueryCodec.OP_ITEM_STACK_CLICK_SET_RESULT -> handleStackClickSetResult(in, out);
            case HostQueryCodec.OP_ENTITY_TYPE_CATEGORIES -> Mc264SpawnHooks.handleEntityTypeCategoriesQuery(in, out);
            case HostQueryCodec.OP_MENU_SLOT_META_EX,
                 HostQueryCodec.OP_MENU_SLOT_MAY_PLACE,
                 HostQueryCodec.OP_MENU_SCREEN_TEXT,
                 HostQueryCodec.OP_MENU_ITEM_CREATIVE_ORDER,
                 HostQueryCodec.OP_MENU_CREATIVE_APPLY,
                 HostQueryCodec.OP_CREATIVE_TAB_STACKS,
                 HostQueryCodec.OP_COMPONENT_INTERN_SNBT_CLIENT,
                 HostQueryCodec.OP_MENU_SELECTABLE_RECIPES -> {
                HostQueryCodec.Handler h = this.clientMenuHandler;
                yield h != null ? h.handle(op, in, out) : HostQueryCodec.ERR_NOT_FOUND;
            }
            case HostQueryCodec.OP_PLAYER_MENU_INFO,
                 HostQueryCodec.OP_PLAYER_MENU_TEXT,
                 HostQueryCodec.OP_PLAYER_MENU_SLOTS,
                 HostQueryCodec.OP_PLAYER_MENU_PERMUTE,
                 HostQueryCodec.OP_PLAYER_MENU_MOVE ->
                Mc264ServerMenu.handle(op, in, out, serverPlayerResolver, serverPlayerInvChanged);
            default -> HostQueryCodec.ERR_NOT_FOUND;
        };
    }

    // -----------------------------------------------------------------------
    // 1. OP_COMPONENT_READ (and export with loot-seed redaction)
    // -----------------------------------------------------------------------

    private long handleComponentRead(byte[] in, byte[] out) {
        if (in.length != HostQueryCodec.COMPONENT_READ_REQ_BYTES
            || out.length < HostQueryCodec.COMPONENT_READ_RESP_HDR_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int metaId = le32(in, 0);
        int flags = le32(in, 4);
        long compHash = le64(in, 8);
        long offset = Integer.toUnsignedLong(le32(in, 16));
        int maxBytes = le32(in, 20);
        if ((flags & ~HostQueryCodec.COMPONENT_READ_FLAG_REDACT_LOOT_SEED) != 0 || maxBytes < 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        boolean redact = (flags & HostQueryCodec.COMPONENT_READ_FLAG_REDACT_LOOT_SEED) != 0;
        if (metaId == ComponentInternBridge.META_ID_INVALID) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        byte[] mcp1;
        if (metaId == ComponentInternBridge.META_ID_EMPTY) {
            if (compHash != 0L) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            mcp1 = ComponentInternBridge.emptyPatchBytes();
        } else {
            mcp1 = runtime.componentBridge().lookupBytes(metaId);
            if (mcp1 == null) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            if (mcp1.length > ComponentInternBridge.MAX_PATCH_BYTES) {
                return HostQueryCodec.ERR_OVERSIZED;
            }
            if (redact) {
                byte[] sanitized = sanitizeForExport(mcp1);
                if (sanitized == null) {
                    return HostQueryCodec.ERR_OVERSIZED;
                }
                mcp1 = sanitized;
            }
        }
        byte[] src = mcp1;
        int srcOff = 0;
        int srcLen = mcp1.length;
        if (compHash != 0L) {
            int[] span = findCanonicalEntrySpan(mcp1, compHash);
            if (span == null) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            srcOff = span[0];
            srcLen = span[1];
        }
        long stamp = Xxh64.hash(mcp1, 0, mcp1.length, runtime.componentBridgeEpoch());
        int fit = Math.min(maxBytes, out.length - HostQueryCodec.COMPONENT_READ_RESP_HDR_BYTES);
        int copyN = 0;
        if (offset < srcLen && fit > 0) {
            copyN = (int) Math.min((long) fit, (long) srcLen - offset);
            System.arraycopy(src, srcOff + (int) offset, out, HostQueryCodec.COMPONENT_READ_RESP_HDR_BYTES, copyN);
        }
        putLe64(out, 0, srcLen);
        putLe64(out, 8, stamp);
        putLe32(out, 16, copyN);
        return HostQueryCodec.COMPONENT_READ_RESP_HDR_BYTES + copyN;
    }

    /**
     * Validates container nesting depth and recursively strips {@code SeededContainerLoot.seed}
     * from a canonical {@code MCP1} blob. Returns {@code null} on invalid/oversized/too-deep input.
     */
    byte[] sanitizeForExport(byte[] canonicalMcp1) {
        if (canonicalMcp1 == null || canonicalMcp1.length > ComponentInternBridge.MAX_PATCH_BYTES) {
            return null;
        }
        if (!mayContainContainerOrLoot(canonicalMcp1)) {
            return canonicalMcp1;
        }
        DataComponentPatch patch = serializer.decodePatch(canonicalMcp1);
        if (patch == null) {
            return null;
        }
        HolderLookup.Provider regs = registries.get();
        if (!checkContainerDepth(patch, regs, HostQueryCodec.MAX_CONTAINER_DEPTH, HostQueryCodec.MAX_CONTAINER_TOTAL_ITEMS)) {
            return null;
        }
        DataComponentPatch redacted = redactLootSeeds(patch, regs);
        if (redacted == patch) {
            return canonicalMcp1;
        }
        try {
            byte[] re = serializer.encodePatch(redacted);
            return (re != null && re.length <= ComponentInternBridge.MAX_PATCH_BYTES) ? re : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    // -----------------------------------------------------------------------
    // 2..4. Container / bundle / loot-table / lectern Book queries
    // -----------------------------------------------------------------------

    private long handleContainerInfo(byte[] in, byte[] out) {
        if (in.length != 4 || out.length < HostQueryCodec.CONTAINER_INFO_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int metaId = le32(in, 0);
        if (metaId == ComponentInternBridge.META_ID_EMPTY || metaId == ComponentInternBridge.META_ID_INVALID) {
            return 0L;
        }
        byte[] mcp1 = runtime.componentBridge().lookupBytes(metaId);
        if (mcp1 == null) {
            return 0L;
        }
        DataComponentPatch patch = serializer.decodePatch(mcp1);
        if (patch == null) {
            return 0L;
        }
        DataComponentMap added = patch.split().added();
        HolderLookup.Provider regs = registries.get();
        int flags = 0;
        int slotCount = 0;
        int nonEmpty = 0;
        int selected = -1;
        int lootBytes = 0;
        int customDataBytes = 0;

        TooltipDisplay td = added.get(DataComponents.TOOLTIP_DISPLAY);
        if (td != null && td.hideTooltip()) {
            flags |= HostQueryCodec.CI_HIDE_TOOLTIP;
        }
        int[] cdSpan = findCanonicalEntrySpan(mcp1, HASH_CUSTOM_DATA);
        if (cdSpan != null) {
            flags |= HostQueryCodec.CI_HAS_CUSTOM_DATA;
            customDataBytes = cdSpan[1];
        }
        SeededContainerLoot loot = added.get(DataComponents.CONTAINER_LOOT);
        if (loot != null) {
            flags |= HostQueryCodec.CI_HAS_LOOT_TABLE;
            byte[] lt = encodeLootTableId(loot);
            lootBytes = lt.length;
        }
        ItemContainerContents container = added.get(DataComponents.CONTAINER);
        BundleContents bundle = added.get(DataComponents.BUNDLE_CONTENTS);
        TypedEntityData<BlockEntityType<?>> bed = added.get(DataComponents.BLOCK_ENTITY_DATA);
        if (bed != null) {
            flags |= HostQueryCodec.CI_HAS_BLOCK_ENTITY_DATA;
        }
        ItemStack book = bed != null ? decodeLecternBook(bed, regs) : ItemStack.EMPTY;
        if (!book.isEmpty()) {
            flags |= HostQueryCodec.CI_HAS_BLOCK_ENTITY_BOOK;
        }
        if (container != null) {
            flags |= HostQueryCodec.CI_HAS_CONTAINER;
            int sz = Math.max(0, container.size());
            slotCount = Math.min(sz, HostQueryCodec.MAX_CONTAINER_SLOTS);
            if (sz > HostQueryCodec.MAX_CONTAINER_SLOTS) {
                flags |= HostQueryCodec.CI_TRUNCATED;
            }
            if (slotCount > 0) {
                NonNullList<ItemStack> items = NonNullList.withSize(slotCount, ItemStack.EMPTY);
                container.copyInto(items);
                for (int i = 0; i < slotCount; i++) {
                    if (!items.get(i).isEmpty()) {
                        nonEmpty++;
                    }
                }
            }
        }
        if (bundle != null) {
            flags |= HostQueryCodec.CI_HAS_BUNDLE;
            if (container == null) {
                int sz = Math.max(0, bundle.size());
                slotCount = Math.min(sz, HostQueryCodec.MAX_CONTAINER_SLOTS);
                if (sz > HostQueryCodec.MAX_CONTAINER_SLOTS) {
                    flags |= HostQueryCodec.CI_TRUNCATED;
                }
                nonEmpty = slotCount;
            }
            int sel = lookupBundleSelection(metaId, bundle.getSelectedItemIndex());
            selected = (sel >= 0 && sel < bundle.size()) ? sel : -1;
        }
        if (container == null && bundle == null && !book.isEmpty()) {
            slotCount = 1;
            nonEmpty = 1;
        }
        if (!checkContainerDepth(patch, regs, HostQueryCodec.MAX_CONTAINER_DEPTH, HostQueryCodec.MAX_CONTAINER_TOTAL_ITEMS)) {
            flags |= HostQueryCodec.CI_TRUNCATED;
        }

        putLe32(out, 0, flags);
        putLe32(out, 4, slotCount);
        putLe32(out, 8, nonEmpty);
        putLe32(out, 12, selected);
        putLe32(out, 16, lootBytes);
        putLe32(out, 20, customDataBytes);
        return HostQueryCodec.CONTAINER_INFO_BYTES;
    }

    private long handleContainerSlots(byte[] in, byte[] out) {
        if (in.length != 12 || out.length < 8) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int metaId = le32(in, 0);
        long start = Integer.toUnsignedLong(le32(in, 4));
        int reqMax = le32(in, 8);
        if (metaId == ComponentInternBridge.META_ID_EMPTY
            || metaId == ComponentInternBridge.META_ID_INVALID
            || reqMax < 0) {
            return 0L;
        }
        byte[] mcp1 = runtime.componentBridge().lookupBytes(metaId);
        if (mcp1 == null) {
            return 0L;
        }
        DataComponentPatch patch = serializer.decodePatch(mcp1);
        if (patch == null) {
            return 0L;
        }
        int fit = (out.length - 8) / HostQueryCodec.CONTAINER_SLOT_BYTES;
        int maxOut = Math.min(Math.min(reqMax, HostQueryCodec.MAX_CONTAINER_SLOTS), fit);
        DataComponentMap added = patch.split().added();
        HolderLookup.Provider regs = registries.get();

        ItemContainerContents container = added.get(DataComponents.CONTAINER);
        BundleContents bundle = added.get(DataComponents.BUNDLE_CONTENTS);
        int total = 0;
        int copied = 0;
        if (container != null) {
            int sz = Math.min(Math.max(0, container.size()), HostQueryCodec.MAX_CONTAINER_SLOTS);
            if (sz > 0) {
                NonNullList<ItemStack> items = NonNullList.withSize(sz, ItemStack.EMPTY);
                container.copyInto(items);
                for (int i = 0; i < sz; i++) {
                    ItemStack child = items.get(i);
                    if (child.isEmpty()) {
                        continue;
                    }
                    if (total >= start && copied < maxOut) {
                        encodeContainerSlot(out, 8 + copied * HostQueryCodec.CONTAINER_SLOT_BYTES, i, child, regs);
                        copied++;
                    }
                    total++;
                }
            }
        } else if (bundle != null) {
            List<ItemStackTemplate> items = bundle.items();
            int sz = Math.min(items.size(), HostQueryCodec.MAX_CONTAINER_SLOTS);
            for (int i = 0; i < sz; i++) {
                ItemStackTemplate tpl = items.get(i);
                if (tpl == null || tpl.count() <= 0) {
                    continue;
                }
                if (total >= start && copied < maxOut) {
                    ItemStack child = tpl.create();
                    if (!child.isEmpty()) {
                        encodeContainerSlot(out, 8 + copied * HostQueryCodec.CONTAINER_SLOT_BYTES, i, child, regs);
                        copied++;
                    }
                }
                total++;
            }
        } else {
            TypedEntityData<BlockEntityType<?>> bed = added.get(DataComponents.BLOCK_ENTITY_DATA);
            ItemStack book = bed != null ? decodeLecternBook(bed, regs) : ItemStack.EMPTY;
            if (!book.isEmpty()) {
                total = 1;
                if (start == 0L && maxOut > 0) {
                    encodeContainerSlot(out, 8, 0, book, regs);
                    copied = 1;
                }
            }
        }
        putLe32(out, 0, total);
        putLe32(out, 4, copied);
        return 8L + (long) copied * HostQueryCodec.CONTAINER_SLOT_BYTES;
    }

    private void encodeContainerSlot(byte[] out, int off, int slotIdx, ItemStack child, HolderLookup.Provider regs) {
        int flags = 0;
        if (child.hasFoil()) {
            flags |= HostQueryCodec.CS_GLINT;
        }
        if (child.has(DataComponents.UNBREAKABLE)) {
            flags |= HostQueryCodec.CS_UNBREAKABLE;
        }
        if (child.has(DataComponents.CONTAINER)) {
            flags |= HostQueryCodec.CS_HAS_CONTAINER;
        }
        if (child.has(DataComponents.BUNDLE_CONTENTS)) {
            flags |= HostQueryCodec.CS_HAS_BUNDLE;
        }
        if (child.has(DataComponents.CONTAINER_LOOT)) {
            flags |= HostQueryCodec.CS_HAS_LOOT_TABLE;
        }
        TooltipDisplay td = child.get(DataComponents.TOOLTIP_DISPLAY);
        if (td != null && td.hideTooltip()) {
            flags |= HostQueryCodec.CS_HIDE_TOOLTIP;
        }
        int childMeta;
        DataComponentPatch cp = child.getComponentsPatch();
        if (cp.isEmpty()) {
            childMeta = ComponentInternBridge.META_ID_EMPTY;
        } else if (!checkContainerDepth(cp, regs, HostQueryCodec.MAX_CONTAINER_DEPTH - 1, HostQueryCodec.MAX_CONTAINER_TOTAL_ITEMS)) {
            flags |= HostQueryCodec.CS_DEPTH_LIMITED;
            childMeta = ComponentInternBridge.META_ID_INVALID;
        } else {
            childMeta = stackInterner.applyAsInt(child);
        }
        int maxDmg = Math.max(0, child.getMaxDamage());
        int dmg = maxDmg > 0 ? Math.max(0, child.getDamageValue()) : 0;
        putLe16(out, off, slotIdx & 0xFFFF);
        putLe16(out, off + 2, flags & 0xFFFF);
        putLe32(out, off + 4, Math.max(0, child.getCount()));
        putLe64(out, off + 8, hashOfItem(child.getItem()));
        putLe32(out, off + 16, childMeta);
        putLe32(out, off + 20, dmg);
        putLe32(out, off + 24, maxDmg);
        putLe32(out, off + 28, 0);
    }

    private long handleContainerLootTable(byte[] in, byte[] out) {
        if (in.length != 4 || out.length < 8) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int metaId = le32(in, 0);
        if (metaId == ComponentInternBridge.META_ID_EMPTY || metaId == ComponentInternBridge.META_ID_INVALID) {
            return 0L;
        }
        byte[] mcp1 = runtime.componentBridge().lookupBytes(metaId);
        if (mcp1 == null) {
            return 0L;
        }
        DataComponentPatch patch = serializer.decodePatch(mcp1);
        if (patch == null) {
            return 0L;
        }
        SeededContainerLoot loot = patch.split().added().get(DataComponents.CONTAINER_LOOT);
        if (loot == null) {
            return 0L;
        }
        // Strictly expose only lootTable().identifier(); never call seed() or unpack loot.
        byte[] utf8 = encodeLootTableId(loot);
        int copyN = Math.min(utf8.length, out.length - 8);
        putLe32(out, 0, utf8.length);
        putLe32(out, 4, copyN);
        if (copyN > 0) {
            System.arraycopy(utf8, 0, out, 8, copyN);
        }
        return 8L + copyN;
    }

    private static byte[] encodeLootTableId(SeededContainerLoot loot) {
        if (loot == null || loot.lootTable() == null || loot.lootTable().identifier() == null) {
            return new byte[0];
        }
        return ItemDetailsCodec.encodeBoundedUtf8(
            loot.lootTable().identifier().toString(), HostQueryCodec.MAX_LOOT_TABLE_BYTES);
    }

    static ItemStack decodeLecternBook(TypedEntityData<BlockEntityType<?>> bed, HolderLookup.Provider regs) {
        if (bed == null || !bed.contains(LECTERN_BOOK_KEY) || regs == null) {
            return ItemStack.EMPTY;
        }
        CompoundTag tag = bed.copyTagWithoutId();
        Tag bookTag = tag.get(LECTERN_BOOK_KEY);
        if (bookTag == null) {
            return ItemStack.EMPTY;
        }
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, regs);
        DataResult<ItemStack> res = ItemStack.CODEC.parse(ops, bookTag);
        return res.result().filter(s -> !s.isEmpty()).orElse(ItemStack.EMPTY);
    }

    // -----------------------------------------------------------------------
    // 5..6. Food / consumable queries
    // -----------------------------------------------------------------------

    private long handleItemFood(byte[] in, byte[] out) {
        if (in.length != 12 || out.length < HostQueryCodec.FOOD_INFO_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        ItemStack stack = resolveStack(le64(in, 0), le32(in, 8));
        if (stack == null || stack.isEmpty()) {
            return 0L;
        }
        return encodeFoodInfo(stack, out, 0) ? HostQueryCodec.FOOD_INFO_BYTES : 0L;
    }

    static boolean encodeFoodInfo(ItemStack stack, byte[] out, int off) {
        FoodProperties food = stack.get(DataComponents.FOOD);
        Consumable cons = stack.get(DataComponents.CONSUMABLE);
        if (food == null && cons == null) {
            return false;
        }
        int flags = 0;
        int nutrition = 0;
        float saturation = 0.0f;
        if (food != null) {
            flags |= HostQueryCodec.FOOD_HAS_FOOD;
            nutrition = food.nutrition();
            saturation = Float.isFinite(food.saturation()) ? food.saturation() : 0.0f;
            if (food.canAlwaysEat()) {
                flags |= HostQueryCodec.FOOD_CAN_ALWAYS_EAT;
            }
        }
        float consumeSec = 0.0f;
        int anim = 0;
        int effCount = 0;
        if (cons != null) {
            flags |= HostQueryCodec.FOOD_HAS_CONSUMABLE;
            consumeSec = Float.isFinite(cons.consumeSeconds()) && cons.consumeSeconds() >= 0.0f
                ? cons.consumeSeconds() : 0.0f;
            anim = useAnimCode(cons.animation());
            if (cons.hasConsumeParticles()) {
                flags |= HostQueryCodec.FOOD_HAS_CONSUME_PARTICLES;
            }
            for (ConsumeEffect ce : cons.onConsumeEffects()) {
                if (!(ce instanceof ApplyStatusEffectsConsumeEffect ase)) {
                    flags |= HostQueryCodec.FOOD_HAS_OTHER_EFFECT;
                    continue;
                }
                for (MobEffectInstance inst : ase.effects()) {
                    if (inst == null) {
                        continue;
                    }
                    Holder<MobEffect> h = inst.getEffect();
                    if (h != null && h.isBound() && h.value().getCategory() == MobEffectCategory.HARMFUL) {
                        flags |= HostQueryCodec.FOOD_HAS_HARMFUL_EFFECT;
                    }
                    if (effCount < HostQueryCodec.MAX_CONSUME_EFFECTS) {
                        effCount++;
                    } else {
                        flags |= HostQueryCodec.FOOD_EFFECTS_TRUNCATED;
                    }
                }
            }
        }
        TooltipDisplay td = stack.get(DataComponents.TOOLTIP_DISPLAY);
        if (td != null && td.hideTooltip()) {
            flags |= HostQueryCodec.FOOD_HIDE_TOOLTIP;
        }
        long remHash = 0L;
        UseRemainder rem = stack.get(DataComponents.USE_REMAINDER);
        if (rem != null && rem.convertInto() != null && rem.convertInto().item() != null) {
            remHash = Mc264ItemDetails.holderKeyHash(rem.convertInto().item());
        }
        putLe32(out, off, flags);
        putLe32(out, off + 4, nutrition);
        putLe32(out, off + 8, Float.floatToRawIntBits(saturation));
        putLe32(out, off + 12, Float.floatToRawIntBits(consumeSec));
        putLe32(out, off + 16, effCount);
        putLe32(out, off + 20, anim);
        putLe64(out, off + 24, remHash);
        return true;
    }

    private long handleItemConsumeEffects(byte[] in, byte[] out) {
        if (in.length != 16 || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        ItemStack stack = resolveStack(le64(in, 0), le32(in, 8));
        int reqMax = le32(in, 12);
        if (stack == null || stack.isEmpty() || reqMax <= 0) {
            return 0L;
        }
        Consumable cons = stack.get(DataComponents.CONSUMABLE);
        if (cons == null) {
            return 0L;
        }
        int fit = (out.length - 4) / HostQueryCodec.CONSUME_EFFECT_BYTES;
        int limit = Math.min(Math.min(reqMax, HostQueryCodec.MAX_CONSUME_EFFECTS), fit);
        int written = 0;
        List<ConsumeEffect> list = cons.onConsumeEffects();
        outer:
        for (int gi = 0; gi < list.size(); gi++) {
            ConsumeEffect ce = list.get(gi);
            if (!(ce instanceof ApplyStatusEffectsConsumeEffect ase)) {
                continue;
            }
            float prob = Float.isFinite(ase.probability()) ? Math.clamp(ase.probability(), 0.0f, 1.0f) : 0.0f;
            byte groupIdx = (byte) Math.min(gi, 255);
            for (MobEffectInstance inst : ase.effects()) {
                if (inst == null) {
                    continue;
                }
                if (written >= limit) {
                    break outer;
                }
                Holder<MobEffect> h = inst.getEffect();
                long eh = Mc264ItemDetails.holderKeyHash(h);
                byte cat = HostQueryCodec.EFFECT_CAT_NEUTRAL;
                if (h != null && h.isBound()) {
                    cat = switch (h.value().getCategory()) {
                        case BENEFICIAL -> HostQueryCodec.EFFECT_CAT_BENEFICIAL;
                        case HARMFUL -> HostQueryCodec.EFFECT_CAT_HARMFUL;
                        case NEUTRAL -> HostQueryCodec.EFFECT_CAT_NEUTRAL;
                    };
                }
                int off = 4 + written * HostQueryCodec.CONSUME_EFFECT_BYTES;
                putLe64(out, off, eh);
                putLe32(out, off + 8, Math.max(0, inst.getAmplifier()));
                putLe32(out, off + 12, inst.getDuration());
                putLe32(out, off + 16, Float.floatToRawIntBits(prob));
                out[off + 20] = cat;
                out[off + 21] = groupIdx;
                putLe16(out, off + 22, 0);
                written++;
            }
        }
        putLe32(out, 0, written);
        return 4L + (long) written * HostQueryCodec.CONSUME_EFFECT_BYTES;
    }

    static int useAnimCode(ItemUseAnimation anim) {
        if (anim == null) {
            return 0;
        }
        return switch (anim) {
            case NONE -> 0;
            case EAT -> 1;
            case DRINK -> 2;
            case BLOCK -> 3;
            case BOW -> 4;
            case TRIDENT -> 5;
            case CROSSBOW -> 6;
            case SPYGLASS -> 7;
            case TOOT_HORN -> 8;
            case BRUSH -> 9;
            case BUNDLE -> 10;
            case SPEAR -> 11;
        };
    }

    // -----------------------------------------------------------------------
    // 7..9. Arbitrary (item_hash, meta_id) ItemDetails / enchantments / text
    // -----------------------------------------------------------------------

    private long handleItemDetailsFor(byte[] in, byte[] out) {
        if (in.length != 12 || out.length < ItemDetailsCodec.SUMMARY_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        ItemStack stack = resolveStack(le64(in, 0), le32(in, 8));
        if (stack == null || stack.isEmpty()) {
            return 0L;
        }
        return Mc264ItemDetails.encodeSummary(detailScratch.get(), stack, out, 0)
            ? ItemDetailsCodec.SUMMARY_BYTES : 0L;
    }

    private long handleItemEnchantmentsFor(byte[] in, byte[] out) {
        if (in.length != 16 || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        ItemStack stack = resolveStack(le64(in, 0), le32(in, 8));
        int reqMax = le32(in, 12);
        if (stack == null || stack.isEmpty() || reqMax <= 0) {
            return 0L;
        }
        long[] hashes = new long[ItemDetailsCodec.MAX_ENCHANTMENTS];
        int[] levels = new int[ItemDetailsCodec.MAX_ENCHANTMENTS];
        int total = Mc264ItemDetails.encodeEnchantments(stack, hashes, levels);
        int fit = (out.length - 4) / ItemDetailsCodec.MID1_ENCHANT_BYTES;
        int n = Math.min(Math.min(total, reqMax), fit);
        putLe32(out, 0, n);
        for (int i = 0; i < n; i++) {
            int off = 4 + i * ItemDetailsCodec.MID1_ENCHANT_BYTES;
            putLe64(out, off, hashes[i]);
            putLe32(out, off + 8, levels[i]);
        }
        return 4L + (long) n * ItemDetailsCodec.MID1_ENCHANT_BYTES;
    }

    private long handleItemTextFor(byte[] in, byte[] out) {
        if (in.length != 24 || out.length < 8) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        ItemStack stack = resolveStack(le64(in, 0), le32(in, 8));
        int kind = in[12] & 0xFF;
        int index = le32(in, 16);
        int reqMax = le32(in, 20);
        if (stack == null || stack.isEmpty() || reqMax < 0) {
            return 0L;
        }
        byte[] utf8 = Mc264ItemDetails.encodeTextField(stack, kind, index);
        if (utf8 == null) {
            return 0L;
        }
        int copyN = Math.min(utf8.length, Math.min(reqMax, out.length - 8));
        putLe32(out, 0, utf8.length);
        putLe32(out, 4, copyN);
        if (copyN > 0) {
            System.arraycopy(utf8, 0, out, 8, copyN);
        }
        return 8L + copyN;
    }

    // -----------------------------------------------------------------------
    // 10..11. Client menu slot meta_id & bounded client-side MCP1 intern
    // -----------------------------------------------------------------------

    private long handleMenuItemMeta(byte[] in, byte[] out) {
        if (in.length != 4 || out.length < 4 || runtime.isDedicatedServer() || clientMenuMetaSupplier == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int metaId = clientMenuMetaSupplier.applyAsInt(le32(in, 0));
        putLe32(out, 0, metaId);
        return 4L;
    }

    private long handleComponentInternClient(byte[] in, byte[] out) {
        if (out.length < 4 || runtime.isDedicatedServer()) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int id = internClientPatch(in);
        putLe32(out, 0, id);
        return 4L;
    }

    int internClientPatch(byte[] mcp1) {
        if (mcp1 == null
            || mcp1.length < ComponentInternBridge.PATCH_HEADER_BYTES
            || mcp1.length > HostQueryCodec.CLIENT_INTERN_MAX_BYTES
            || !ComponentInternBridge.isValidCanonicalPatch(mcp1, 0, mcp1.length)) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (Arrays.equals(mcp1, ComponentInternBridge.emptyPatchBytes())) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        DataComponentPatch patch = serializer.decodePatch(mcp1);
        if (patch == null) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        HolderLookup.Provider regs = registries.get();
        if (!checkContainerDepth(patch, regs, HostQueryCodec.MAX_CONTAINER_DEPTH, HostQueryCodec.MAX_CONTAINER_TOTAL_ITEMS)) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        byte[] toIntern = mcp1;
        DataComponentPatch redacted = redactLootSeeds(patch, regs);
        if (redacted != patch) {
            try {
                toIntern = serializer.encodePatch(redacted);
            } catch (IllegalArgumentException ex) {
                return ComponentInternBridge.META_ID_INVALID;
            }
            if (toIntern == null || toIntern.length > HostQueryCodec.CLIENT_INTERN_MAX_BYTES) {
                return ComponentInternBridge.META_ID_INVALID;
            }
        }
        return runtime.componentBridge().internCanonical(toIntern);
    }

    /**
     * Merges a canonical {@code MCP1} overlay onto {@code baseMetaId} and interns the result via
     * {@link #internClientPatch(byte[])} (enforcing {@link HostQueryCodec#CLIENT_INTERN_MAX_BYTES},
     * container nesting depth, and loot-seed redaction).
     */
    int mergeAndInternClient(int baseMetaId, byte[] overlay) {
        if (runtime.isDedicatedServer()
            || baseMetaId == ComponentInternBridge.META_ID_INVALID
            || overlay == null
            || overlay.length > HostQueryCodec.CLIENT_INTERN_MAX_BYTES
            || !ComponentInternBridge.isValidCanonicalPatch(overlay, 0, overlay.length)) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (baseMetaId == ComponentInternBridge.META_ID_EMPTY) {
            return internClientPatch(overlay);
        }
        byte[] base = runtime.componentBridge().lookupBytes(baseMetaId);
        if (base == null) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        byte[] merged = mergeCanonicalMcp1(base, overlay);
        if (merged == null || merged.length > HostQueryCodec.CLIENT_INTERN_MAX_BYTES) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        return internClientPatch(merged);
    }

    // -----------------------------------------------------------------------
    // 12..13. Sibling-preserving MCP1 merge & atomic container extraction
    // -----------------------------------------------------------------------

    private long handleComponentMerge(byte[] in, byte[] out) {
        if (in.length < 4 + ComponentInternBridge.PATCH_HEADER_BYTES || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int baseMetaId = le32(in, 0);
        byte[] overlay = Arrays.copyOfRange(in, 4, in.length);
        int id = mergeAndIntern(baseMetaId, overlay);
        if (id == ComponentInternBridge.META_ID_INVALID) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        putLe32(out, 0, id);
        return 4L;
    }

    int mergeAndIntern(int baseMetaId, byte[] overlay) {
        if (baseMetaId == ComponentInternBridge.META_ID_INVALID
            || overlay == null
            || overlay.length > ComponentInternBridge.MAX_PATCH_BYTES
            || !ComponentInternBridge.isValidCanonicalPatch(overlay, 0, overlay.length)) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        byte[] base;
        if (baseMetaId == ComponentInternBridge.META_ID_EMPTY) {
            base = ComponentInternBridge.emptyPatchBytes();
        } else {
            base = runtime.componentBridge().lookupBytes(baseMetaId);
            if (base == null) {
                return ComponentInternBridge.META_ID_INVALID;
            }
        }
        byte[] merged = mergeCanonicalMcp1(base, overlay);
        if (merged == null) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (Arrays.equals(merged, ComponentInternBridge.emptyPatchBytes())) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        DataComponentPatch patch = serializer.decodePatch(merged);
        if (patch == null) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (!checkContainerDepth(patch, registries.get(), HostQueryCodec.MAX_CONTAINER_DEPTH, HostQueryCodec.MAX_CONTAINER_TOTAL_ITEMS)) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        return runtime.componentBridge().internCanonicalTransient(merged);
    }

    /**
     * Writes {@code contents} as {@code minecraft:container} (or removes {@code minecraft:container}
     * from the patch when {@code contents == null} or empty) onto {@code baseMetaId}, preserving all
     * sibling {@code MCP1} entries. Enforces {@link ComponentInternBridge#DELTA_MAX_PAYLOAD_BYTES}
     * and {@link #checkContainerDepth}, returning a transient {@code meta_id} or
     * {@link ComponentInternBridge#META_ID_INVALID} on error.
     */
    int setContainerAndIntern(int baseMetaId, ItemContainerContents contents) {
        if (baseMetaId == ComponentInternBridge.META_ID_INVALID) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        byte[] base;
        if (baseMetaId == ComponentInternBridge.META_ID_EMPTY) {
            base = ComponentInternBridge.emptyPatchBytes();
        } else {
            base = runtime.componentBridge().lookupBytes(baseMetaId);
            if (base == null) {
                return ComponentInternBridge.META_ID_INVALID;
            }
        }
        boolean clear = contents == null || contents == ItemContainerContents.EMPTY || contents.size() == 0;
        byte[] merged;
        if (clear) {
            if (baseMetaId == ComponentInternBridge.META_ID_EMPTY) {
                return ComponentInternBridge.META_ID_EMPTY;
            }
            List<ComponentEntry> baseEntries = ComponentInternBridge.decodePatch(base, 0, base.length);
            if (baseEntries == null) {
                return ComponentInternBridge.META_ID_INVALID;
            }
            ArrayList<ComponentEntry> kept = new ArrayList<>(baseEntries.size());
            boolean removed = false;
            for (ComponentEntry e : baseEntries) {
                if (ComponentInternBridge.KEY_CONTAINER.equals(e.keyId())) {
                    removed = true;
                } else {
                    kept.add(e);
                }
            }
            if (!removed) {
                return base.length <= ComponentInternBridge.DELTA_MAX_PAYLOAD_BYTES
                    ? baseMetaId
                    : ComponentInternBridge.META_ID_INVALID;
            }
            if (kept.isEmpty()) {
                return ComponentInternBridge.META_ID_EMPTY;
            }
            merged = ComponentInternBridge.encodePatchChecked(kept);
        } else {
            DataComponentPatch overlayPatch = DataComponentPatch.builder()
                .set(DataComponents.CONTAINER, contents)
                .build();
            byte[] overlay;
            try {
                overlay = serializer.encodePatch(overlayPatch);
            } catch (RuntimeException e) {
                return ComponentInternBridge.META_ID_INVALID;
            }
            if (overlay == null || overlay.length > ComponentInternBridge.DELTA_MAX_PAYLOAD_BYTES) {
                return ComponentInternBridge.META_ID_INVALID;
            }
            merged = mergeCanonicalMcp1(base, overlay);
        }
        if (merged == null || merged.length > ComponentInternBridge.DELTA_MAX_PAYLOAD_BYTES) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (Arrays.equals(merged, ComponentInternBridge.emptyPatchBytes())) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        DataComponentPatch patch = serializer.decodePatch(merged);
        if (patch == null) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (!checkContainerDepth(patch, registries.get(), HostQueryCodec.MAX_CONTAINER_DEPTH, HostQueryCodec.MAX_CONTAINER_TOTAL_ITEMS)) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        return runtime.componentBridge().internCanonicalTransient(merged);
    }

    private long handlePlayerSlotContainerExtract(byte[] in, byte[] out) {
        if (in.length != HostQueryCodec.CONTAINER_EXTRACT_REQ_BYTES || out.length < 8) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int playerId = le32(in, 0);
        int slot = le16u(in, 4);
        int pad = le16u(in, 6);
        long itemHash = le64(in, 8);
        int targetMeta = le32(in, 16);
        int maxCount = le32(in, 20);
        if (pad != 0 || slot >= PlayerInvSync.PLAYER_INV_SLOTS || itemHash == 0L
            || targetMeta == ComponentInternBridge.META_ID_INVALID || maxCount <= 0
            || serverPlayerResolver == null) {
            return 0L;
        }
        ServerPlayer sp = serverPlayerResolver.apply(playerId);
        if (sp == null || sp.isRemoved()) {
            return 0L;
        }
        Inventory inv = sp.getInventory();
        if (inv == null || slot >= inv.getContainerSize()) {
            return 0L;
        }
        ItemStack holder = inv.getItem(slot);
        int extracted = extractFromContainerStack(holder, itemHash, targetMeta, maxCount);
        if (extracted <= 0) {
            putLe32(out, 0, 0);
            putLe32(out, 4, ComponentInternBridge.META_ID_EMPTY);
            return 8L;
        }
        inv.setChanged();
        if (sp.containerMenu != null) {
            sp.containerMenu.broadcastChanges();
        }
        int newMeta = stackInterner.applyAsInt(holder);
        if (serverPlayerInvChanged != null) {
            serverPlayerInvChanged.accept(sp);
        }
        putLe32(out, 0, extracted);
        putLe32(out, 4, newMeta);
        return 8L;
    }

    /**
     * Atomically extracts up to {@code maxCount} items matching exact {@code (itemHash, targetMeta)}
     * from a {@code count == 1} {@code CONTAINER} or {@code BUNDLE_CONTENTS} stack in place,
     * preserving all other child slots and all sibling components on {@code holder}.
     */
    int extractFromContainerStack(ItemStack holder, long itemHash, int targetMeta, int maxCount) {
        if (holder == null || holder.isEmpty() || holder.getCount() != 1
            || maxCount <= 0 || itemHash == 0L
            || targetMeta == ComponentInternBridge.META_ID_INVALID
            || holder.has(DataComponents.CONTAINER_LOOT)) {
            return 0;
        }
        Item wantItem = itemResolver.apply(itemHash);
        if (wantItem == null || wantItem == Items.AIR) {
            return 0;
        }
        ItemStack wantProto = null;
        if (targetMeta != ComponentInternBridge.META_ID_EMPTY) {
            wantProto = resolveStack(itemHash, targetMeta);
            if (wantProto == null || wantProto.isEmpty()) {
                return 0;
            }
        }
        ItemContainerContents container = holder.get(DataComponents.CONTAINER);
        if (container != null) {
            int sz = Math.min(Math.max(0, container.size()), ItemContainerContents.MAX_SIZE);
            if (sz == 0) {
                return 0;
            }
            NonNullList<ItemStack> items = NonNullList.withSize(sz, ItemStack.EMPTY);
            container.copyInto(items);
            int rem = maxCount;
            int taken = 0;
            for (int i = 0; i < sz && rem > 0; i++) {
                ItemStack cur = items.get(i);
                if (!matchesExtractTarget(cur, wantItem, wantProto)) {
                    continue;
                }
                int take = Math.min(cur.getCount(), rem);
                cur.shrink(take);
                if (cur.isEmpty()) {
                    items.set(i, ItemStack.EMPTY);
                }
                rem -= take;
                taken += take;
            }
            if (taken > 0) {
                holder.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items));
            }
            return taken;
        }
        BundleContents bundle = holder.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null && !bundle.isEmpty()) {
            List<ItemStackTemplate> src = bundle.items();
            ArrayList<ItemStackTemplate> next = new ArrayList<>(src.size());
            int rem = maxCount;
            int taken = 0;
            for (ItemStackTemplate tpl : src) {
                if (tpl == null || tpl.count() <= 0) {
                    continue;
                }
                if (rem > 0) {
                    ItemStack cur = tpl.create();
                    if (matchesExtractTarget(cur, wantItem, wantProto)) {
                        int take = Math.min(tpl.count(), rem);
                        int left = tpl.count() - take;
                        if (left > 0) {
                            next.add(tpl.withCount(left));
                        }
                        rem -= take;
                        taken += take;
                        continue;
                    }
                }
                next.add(tpl);
            }
            if (taken > 0) {
                holder.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(next));
            }
            return taken;
        }
        return 0;
    }

    private static boolean matchesExtractTarget(ItemStack cur, Item wantItem, ItemStack wantProto) {
        if (cur == null || cur.isEmpty() || cur.getItem() != wantItem) {
            return false;
        }
        if (wantProto == null) {
            return cur.getComponentsPatch().isEmpty();
        }
        return ItemStack.isSameItemSameComponents(cur, wantProto);
    }

    // -----------------------------------------------------------------------
    // LivingEntity.completeUsingItem hook + custom marrow:bar + use lifecycle
    // -----------------------------------------------------------------------

    /**
     * Hook target replacing {@code ItemStack.finishUsingItem} inside
     * {@code LivingEntity.completeUsingItem()}. Fires {@link HostAbi#HOOK_ITEM_ACTION} with
     * {@link HostCoreRuntime#EV_FLAG_ITEM_FINISH_USE} for both vanilla and Marrow consumables.
     */
    public static ItemStack onFinishUsingItem(ItemStack stack, Level level, LivingEntity entity) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || level == null || level.isClientSide()
            || !(entity instanceof Player player) || stack == null || stack.isEmpty()) {
            return stack.finishUsingItem(level, entity);
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L) {
            return stack.finishUsingItem(level, entity);
        }
        InteractionHand hand = player.getUsedItemHand();
        long itemHash = hashOfItem(stack.getItem());
        int count = stack.getCount();
        int metaId = ad.internItemStackMeta(stack);
        ItemStack result = stack.finishUsingItem(level, entity);
        ItemStack handBefore = player.getItemInHand(hand);
        BlockPos pos = player.blockPosition();
        rt.dispatchItemUseLifecycle(
            player.getId(),
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            hand.ordinal(),
            player.isShiftKeyDown(),
            player.isCreative(),
            itemHash,
            count,
            metaId,
            HostCoreRuntime.EV_FLAG_ITEM_FINISH_USE,
            0
        );
        ItemStack handAfter = player.getItemInHand(hand);
        if (handAfter != handBefore) {
            return handAfter;
        }
        return result;
    }

    /** Dispatches {@code EV_FLAG_ITEM_USE_TICK} or {@code EV_FLAG_ITEM_RELEASE_USE} for Marrow items. */
    static boolean dispatchUseLifecycle(
        HostCoreRuntime runtime,
        Level level,
        LivingEntity entity,
        ItemStack stack,
        long itemHash,
        int lifecycleFlag,
        int remainingTicks
    ) {
        if (runtime == null || level == null || level.isClientSide()
            || !(entity instanceof Player player)
            || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        int metaId = (ad != null && stack != null) ? ad.internItemStackMeta(stack) : ComponentInternBridge.META_ID_EMPTY;
        InteractionHand hand = player.getUsedItemHand();
        BlockPos pos = player.blockPosition();
        return runtime.dispatchItemUseLifecycle(
            player.getId(),
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            hand != null ? hand.ordinal() : 0,
            player.isShiftKeyDown(),
            player.isCreative(),
            itemHash,
            stack != null ? stack.getCount() : 0,
            metaId,
            lifecycleFlag,
            remainingTicks
        );
    }

    /**
     * Reads an optional {@code marrow:bar} component from {@code stack}'s {@code custom_data["marrow:mcp1"]}.
     * Returns {@code (width << 24) | (rgb & 0x00FFFFFF)} where {@code width in 0..13}, or {@code -1} when absent.
     */
    static int readCustomBar(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return -1;
        }
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd == null || cd.isEmpty()) {
            return -1;
        }
        CompoundTag tag = cd.copyTag();
        Optional<byte[]> rawOpt = tag.getByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG);
        if (rawOpt.isEmpty()) {
            return -1;
        }
        byte[] raw = rawOpt.get();
        int[] span = findCanonicalEntrySpan(raw, HASH_BAR);
        if (span == null || span[1] != ComponentInternBridge.BAR_PAYLOAD_BYTES) {
            return -1;
        }
        int width = raw[span[0]] & 0xFF;
        if (width > 13) {
            return -1;
        }
        int rgb = le32(raw, span[0] + 1) & 0x00FF_FFFF;
        return (width << 24) | rgb;
    }

    /**
     * Reads the {@code MCP1} {@code marrow:page_count} {@code u16} LE value from {@code stack},
     * returning {@code -1} when absent or malformed (caller clamps to {@code 1..=1024}).
     */
    static int readPageCount(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return -1;
        }
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd == null || cd.isEmpty()) {
            return -1;
        }
        CompoundTag tag = cd.copyTag();
        Optional<byte[]> rawOpt = tag.getByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG);
        if (rawOpt.isEmpty()) {
            return -1;
        }
        byte[] raw = rawOpt.get();
        int[] span = findCanonicalEntrySpan(raw, HASH_PAGE_COUNT);
        if (span == null || span[1] != ComponentInternBridge.PAGE_COUNT_PAYLOAD_BYTES) {
            return -1;
        }
        return (raw[span[0]] & 0xFF) | ((raw[span[0] + 1] & 0xFF) << 8);
    }

    // -----------------------------------------------------------------------
    // Depth-bound check, recursive loot-seed redaction, and MCP1 merge
    // -----------------------------------------------------------------------

    /**
     * Returns {@code true} when {@code patch} contains no nested {@code CONTAINER},
     * {@code BUNDLE_CONTENTS}, or lectern {@code BLOCK_ENTITY_DATA.Book} deeper than
     * {@code maxDepth} and visits at most {@code maxTotalItems} child stacks.
     */
    static boolean checkContainerDepth(
        DataComponentPatch patch,
        HolderLookup.Provider regs,
        int maxDepth,
        int maxTotalItems
    ) {
        if (patch == null || patch.isEmpty()) {
            return true;
        }
        int[] budget = new int[] { Math.max(0, maxTotalItems) };
        return checkPatchDepth(patch, regs, 0, maxDepth, budget);
    }

    private static boolean checkPatchDepth(
        DataComponentPatch patch,
        HolderLookup.Provider regs,
        int depth,
        int maxDepth,
        int[] budget
    ) {
        if (patch == null || patch.isEmpty()) {
            return true;
        }
        DataComponentMap added = patch.split().added();
        ItemContainerContents container = added.get(DataComponents.CONTAINER);
        if (container != null && container.size() > 0) {
            if (depth >= maxDepth) {
                return false;
            }
            for (ItemStackTemplate tpl : container.nonEmptyItems()) {
                if (tpl == null) {
                    continue;
                }
                if (--budget[0] < 0) {
                    return false;
                }
                if (!checkPatchDepth(tpl.components(), regs, depth + 1, maxDepth, budget)) {
                    return false;
                }
            }
        }
        BundleContents bundle = added.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null && !bundle.isEmpty()) {
            if (depth >= maxDepth) {
                return false;
            }
            for (ItemStackTemplate tpl : bundle.items()) {
                if (tpl == null) {
                    continue;
                }
                if (--budget[0] < 0) {
                    return false;
                }
                if (!checkPatchDepth(tpl.components(), regs, depth + 1, maxDepth, budget)) {
                    return false;
                }
            }
        }
        TypedEntityData<BlockEntityType<?>> bed = added.get(DataComponents.BLOCK_ENTITY_DATA);
        if (bed != null && bed.contains(LECTERN_BOOK_KEY)) {
            if (depth >= maxDepth) {
                return false;
            }
            ItemStack book = decodeLecternBook(bed, regs);
            if (!book.isEmpty()) {
                if (--budget[0] < 0) {
                    return false;
                }
                if (!checkPatchDepth(book.getComponentsPatch(), regs, depth + 1, maxDepth, budget)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Recursively strips {@code SeededContainerLoot.seed} (replacing with {@code 0L}) across
     * {@code patch} and any nested {@code CONTAINER} / {@code BUNDLE_CONTENTS} / lectern {@code Book}.
     * Returns {@code patch} unchanged when no {@code CONTAINER_LOOT} was present.
     */
    static DataComponentPatch redactLootSeeds(DataComponentPatch patch, HolderLookup.Provider regs) {
        if (patch == null || patch.isEmpty()) {
            return patch;
        }
        DataComponentPatch.SplitResult split = patch.split();
        DataComponentMap added = split.added();
        boolean changed = false;
        SeededContainerLoot loot = added.get(DataComponents.CONTAINER_LOOT);
        SeededContainerLoot newLoot = loot;
        if (loot != null) {
            newLoot = new SeededContainerLoot(loot.lootTable(), 0L);
            if (!newLoot.equals(loot)) {
                changed = true;
            }
        }
        ItemContainerContents container = added.get(DataComponents.CONTAINER);
        ItemContainerContents newContainer = container;
        if (container != null && container.size() > 0) {
            int sz = Math.min(container.size(), ItemContainerContents.MAX_SIZE);
            NonNullList<ItemStack> items = NonNullList.withSize(sz, ItemStack.EMPTY);
            container.copyInto(items);
            boolean cChanged = false;
            for (int i = 0; i < sz; i++) {
                ItemStack s = items.get(i);
                if (s.isEmpty()) {
                    continue;
                }
                DataComponentPatch cp = s.getComponentsPatch();
                DataComponentPatch rcp = redactLootSeeds(cp, regs);
                if (rcp != cp) {
                    items.set(i, new ItemStackTemplate(s.typeHolder(), s.getCount(), rcp).create());
                    cChanged = true;
                }
            }
            if (cChanged) {
                newContainer = ItemContainerContents.fromItems(items);
                changed = true;
            }
        }
        BundleContents bundle = added.get(DataComponents.BUNDLE_CONTENTS);
        BundleContents newBundle = bundle;
        if (bundle != null && !bundle.isEmpty()) {
            List<ItemStackTemplate> src = bundle.items();
            ArrayList<ItemStackTemplate> next = new ArrayList<>(src.size());
            boolean bChanged = false;
            for (ItemStackTemplate tpl : src) {
                DataComponentPatch cp = tpl.components();
                DataComponentPatch rcp = redactLootSeeds(cp, regs);
                if (rcp != cp) {
                    next.add(new ItemStackTemplate(tpl.item(), tpl.count(), rcp));
                    bChanged = true;
                } else {
                    next.add(tpl);
                }
            }
            if (bChanged) {
                newBundle = new BundleContents(next);
                changed = true;
            }
        }
        TypedEntityData<BlockEntityType<?>> bed = added.get(DataComponents.BLOCK_ENTITY_DATA);
        TypedEntityData<BlockEntityType<?>> newBed = bed;
        if (bed != null && bed.contains("LootTableSeed")) {
            CompoundTag copy = bed.copyTagWithoutId();
            copy.remove("LootTableSeed");
            newBed = TypedEntityData.of(bed.type(), copy);
            changed = true;
        }
        if (!changed) {
            return patch;
        }
        DataComponentPatch.Builder b = DataComponentPatch.builder();
        for (TypedDataComponent<?> tc : added) {
            copyTyped(b, tc);
        }
        for (DataComponentType<?> rem : split.removed()) {
            b.remove(rem);
        }
        if (newLoot != null) {
            b.set(DataComponents.CONTAINER_LOOT, newLoot);
        }
        if (newContainer != null) {
            b.set(DataComponents.CONTAINER, newContainer);
        }
        if (newBundle != null) {
            b.set(DataComponents.BUNDLE_CONTENTS, newBundle);
        }
        if (newBed != null) {
            b.set(DataComponents.BLOCK_ENTITY_DATA, newBed);
        }
        return b.build();
    }

    private static <T> void copyTyped(DataComponentPatch.Builder b, TypedDataComponent<T> tc) {
        b.set(tc.type(), tc.value());
    }

    /**
     * Merges canonical {@code overlay} {@code MCP1} entries onto canonical {@code base} {@code MCP1},
     * preserving all untouched sibling entries. Returns {@code null} on invalid or oversized input.
     */
    static byte[] mergeCanonicalMcp1(byte[] base, byte[] overlay) {
        if (base == null || overlay == null) {
            return null;
        }
        List<ComponentEntry> baseEntries = ComponentInternBridge.decodePatch(base, 0, base.length);
        List<ComponentEntry> overEntries = ComponentInternBridge.decodePatch(overlay, 0, overlay.length);
        if (baseEntries == null || overEntries == null) {
            return null;
        }
        LinkedHashMap<String, ComponentEntry> map = new LinkedHashMap<>(baseEntries.size() + overEntries.size());
        for (ComponentEntry e : baseEntries) {
            map.put(e.keyId(), e);
        }
        for (ComponentEntry e : overEntries) {
            map.put(e.keyId(), e);
        }
        if (map.size() > ComponentInternBridge.MAX_PATCH_ENTRIES) {
            return null;
        }
        return ComponentInternBridge.encodePatchChecked(new ArrayList<>(map.values()));
    }

    private static boolean mayContainContainerOrLoot(byte[] mcp1) {
        return findCanonicalEntrySpan(mcp1, Xxh64.hash(ComponentInternBridge.KEY_CONTAINER_LOOT)) != null
            || findCanonicalEntrySpan(mcp1, Xxh64.hash(ComponentInternBridge.KEY_CONTAINER)) != null
            || findCanonicalEntrySpan(mcp1, Xxh64.hash(ComponentInternBridge.KEY_BUNDLE_CONTENTS)) != null
            || findCanonicalEntrySpan(mcp1, Xxh64.hash(ComponentInternBridge.KEY_BLOCK_ENTITY_DATA)) != null;
    }

    /** Returns {@code {payloadOff, payloadLen}} for a present entry matching {@code keyHash}, or {@code null}. */
    static int[] findCanonicalEntrySpan(byte[] raw, long keyHash) {
        if (raw == null || !ComponentInternBridge.isValidCanonicalPatch(raw, 0, raw.length)) {
            return null;
        }
        int count = le32(raw, 8);
        int pos = ComponentInternBridge.PATCH_HEADER_BYTES;
        for (int i = 0; i < count; i++) {
            long kh = le64(raw, pos);
            int klen = le16u(raw, pos + 8);
            int eflags = raw[pos + 10] & 0xFF;
            int plen = le32(raw, pos + 12);
            int valOff = pos + ComponentInternBridge.PATCH_ENTRY_HEADER_BYTES + klen;
            int cmp = Long.compareUnsigned(kh, keyHash);
            if (cmp == 0) {
                return (eflags & ComponentInternBridge.ENTRY_FLAG_REMOVED) != 0 ? null : new int[] { valOff, plen };
            }
            if (cmp > 0) {
                return null;
            }
            pos = valOff + plen;
        }
        return null;
    }

    // -----------------------------------------------------------------------
    // Container nesting guard & server-authoritative bundle-style slot stacking
    // -----------------------------------------------------------------------

    /**
     * Head-veto hook for {@code ShulkerBoxSlot.mayPlace}, {@code BundleContents.canItemBeInBundle},
     * and {@code ShulkerBoxBlockEntity.canPlaceItemThroughFace}. Returns {@code true} to forbid
     * placing {@code stack} inside a vanilla container item.
     */
    public static boolean isBlockedFromContainer(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        Item item = stack.getItem();
        int flags;
        byte nestOv;
        if (item instanceof MarrowItem mi) {
            flags = mi.itemFlags();
            nestOv = mi.containerNestOverride();
        } else if (item instanceof MarrowBlockItem mbi) {
            flags = mbi.itemFlags();
            nestOv = mbi.containerNestOverride();
        } else {
            return false;
        }
        if (nestOv == 1) return false;
        if (nestOv == 2) return true;
        return isBlockedFromContainerFlags(flags, item.canFitInsideContainerItems(), !stack.getComponentsPatch().isEmpty());
    }

    static boolean isBlockedFromContainerFlags(int flags, boolean canFit, boolean hasPatch) {
        if ((flags & ItemDef88.ITEM_NO_CONTAINER_NEST) != 0 || !canFit) {
            return true;
        }
        return (flags & ItemDef88.ITEM_NO_CONTAINER_WHEN_META) != 0 && hasPatch;
    }

    /** Dispatches {@code overrideOtherStackedOnMe} or {@code overrideStackedOnOther} on the server. */
    static boolean dispatchStackClick(
        HostCoreRuntime runtime,
        ItemStack self,
        ItemStack other,
        Slot slot,
        ClickAction action,
        Player player,
        SlotAccess carriedAccess,
        long selfHash,
        boolean onMe
    ) {
        if (runtime == null || self == null || self.isEmpty() || slot == null || action == null
            || !(player instanceof ServerPlayer sp) || player.level().isClientSide() || selfHash == 0L) {
            return false;
        }
        if ((runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L) {
            return false;
        }
        if (!slot.allowModification(sp)) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || ad.itemComponents() == null) {
            return false;
        }
        return ad.itemComponents().runStackClick(self, other, slot, action, sp, carriedAccess, selfHash, onMe);
    }

    boolean runStackClick(
        ItemStack self,
        ItemStack other,
        Slot slot,
        ClickAction action,
        ServerPlayer sp,
        SlotAccess carriedAccess,
        long selfHash,
        boolean onMe
    ) {
        if (activeStackClick.get() != null) {
            return false;
        }
        int selfMeta = stackInterner.applyAsInt(self);
        boolean otherEmpty = other == null || other.isEmpty();
        long otherHash = otherEmpty ? 0L : hashOfItem(other.getItem());
        int otherMeta = otherEmpty ? ComponentInternBridge.META_ID_EMPTY : stackInterner.applyAsInt(other);
        int otherCount = otherEmpty ? 0 : other.getCount();
        AbstractContainerMenu menu = sp.containerMenu;
        int cid = menu != null ? menu.containerId : -1;
        byte kind = onMe ? HostQueryCodec.STACK_CLICK_ON_ME : HostQueryCodec.STACK_CLICK_ON_OTHER;
        byte act = action == ClickAction.SECONDARY
            ? HostQueryCodec.CLICK_ACTION_SECONDARY : HostQueryCodec.CLICK_ACTION_PRIMARY;
        int flags = HostQueryCodec.STACK_CLICK_FLAG_ALLOW_MOD
            | (sp.isCreative() ? HostQueryCodec.STACK_CLICK_FLAG_CREATIVE : 0)
            | (onMe ? HostQueryCodec.STACK_CLICK_FLAG_SELF_IN_SLOT : 0);
        StackClickSession session = new StackClickSession(
            selfHash, selfMeta, self.getCount(),
            otherHash, otherMeta, otherCount,
            sp.getId(), cid, slot.index, kind, act, flags, slot, true
        );
        int evFlag = onMe ? HostCoreRuntime.EV_FLAG_ITEM_STACK_ON_ME : HostCoreRuntime.EV_FLAG_ITEM_STACK_ON_OTHER;
        boolean cancelled;
        activeStackClick.set(session);
        try {
            BlockPos pos = sp.blockPosition();
            cancelled = runtime.dispatchItemUseLifecycle(
                sp.getId(),
                Mc264Adapter.dimensionId(sp.level()),
                pos.getX(), pos.getY(), pos.getZ(),
                act,
                sp.isShiftKeyDown(),
                sp.isCreative(),
                selfHash,
                self.getCount(),
                selfMeta,
                evFlag,
                Math.max(0, slot.index)
            );
        } finally {
            activeStackClick.remove();
        }
        if (!session.hasResult) {
            return cancelled;
        }
        if (!applyStackClickResult(session, self, slot, sp, carriedAccess, menu)) {
            return false;
        }
        slot.setChanged();
        if (menu != null) {
            menu.broadcastFullState();
        }
        if (serverPlayerInvChanged != null) {
            serverPlayerInvChanged.accept(sp);
        }
        return true;
    }

    private static boolean applyStackClickResult(
        StackClickSession session,
        ItemStack origSelf,
        Slot slot,
        ServerPlayer sp,
        SlotAccess carriedAccess,
        AbstractContainerMenu menu
    ) {
        if (session.kind == HostQueryCodec.STACK_CLICK_ON_ME) {
            if (carriedAccess == null) {
                return false;
            }
            if (!session.newSelf.isEmpty() && !slot.mayPlace(session.newSelf)) {
                return false;
            }
            ItemStack prevSlot = slot.getItem().copy();
            slot.setByPlayer(session.newSelf);
            if (!carriedAccess.set(session.newOther)) {
                slot.setByPlayer(prevSlot);
                return false;
            }
            return true;
        }
        if (menu == null || menu.getCarried() != origSelf) {
            return false;
        }
        if (!session.newOther.isEmpty() && !slot.mayPlace(session.newOther)) {
            return false;
        }
        slot.setByPlayer(session.newOther);
        menu.setCarried(session.newSelf);
        return sp != null;
    }

    /** Package-private test hook to execute {@code body} inside a synthetic slot-stacking session. */
    ItemStack[] withTestStackClickSession(
        ItemStack self, ItemStack other, Slot slot, byte kind, byte action, boolean allowMod, Runnable body
    ) {
        int selfMeta = self.isEmpty() ? 0 : stackInterner.applyAsInt(self);
        int otherMeta = other.isEmpty() ? 0 : stackInterner.applyAsInt(other);
        int flags = (allowMod ? HostQueryCodec.STACK_CLICK_FLAG_ALLOW_MOD : 0)
            | (kind == HostQueryCodec.STACK_CLICK_ON_ME ? HostQueryCodec.STACK_CLICK_FLAG_SELF_IN_SLOT : 0);
        StackClickSession s = new StackClickSession(
            hashOfItem(self.getItem()), selfMeta, self.getCount(),
            other.isEmpty() ? 0L : hashOfItem(other.getItem()), otherMeta, other.getCount(),
            1, 0, slot != null ? slot.index : 0, kind, action, flags, slot, allowMod
        );
        activeStackClick.set(s);
        try {
            body.run();
        } finally {
            activeStackClick.remove();
        }
        return s.hasResult ? new ItemStack[] { s.newSelf, s.newOther } : null;
    }

    private long handleStackClickContext(byte[] in, byte[] out) {
        StackClickSession s = activeStackClick.get();
        if (s == null || in.length != 0 || out.length < HostQueryCodec.STACK_CLICK_CTX_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        putLe64(out, 0, s.selfHash);
        putLe32(out, 8, s.selfMeta);
        putLe32(out, 12, s.selfCount);
        putLe64(out, 16, s.otherHash);
        putLe32(out, 24, s.otherMeta);
        putLe32(out, 28, s.otherCount);
        putLe32(out, 32, s.playerId);
        putLe32(out, 36, s.containerId);
        putLe32(out, 40, s.slotIndex);
        out[44] = s.kind;
        out[45] = s.action;
        putLe16(out, 46, s.flags & HostQueryCodec.STACK_CLICK_FLAG_MASK);
        return HostQueryCodec.STACK_CLICK_CTX_BYTES;
    }

    private long handleStackClickSetResult(byte[] in, byte[] out) {
        if (out.length < 1) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        StackClickSession s = activeStackClick.get();
        if (in.length == 0) {
            if (s != null) {
                s.hasResult = false;
                s.newSelf = ItemStack.EMPTY;
                s.newOther = ItemStack.EMPTY;
            }
            out[0] = 1;
            return 1L;
        }
        if (in.length != HostQueryCodec.STACK_CLICK_RESULT_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        if (s == null || !s.allowMod) {
            out[0] = 0;
            return 1L;
        }
        ItemStack ns = resolveResultStack(le64(in, 0), le32(in, 8), le32(in, 12));
        ItemStack no = resolveResultStack(le64(in, 16), le32(in, 24), le32(in, 28));
        if (ns == null || no == null) {
            out[0] = 0;
            return 1L;
        }
        ItemStack intoSlot = s.kind == HostQueryCodec.STACK_CLICK_ON_ME ? ns : no;
        if (!intoSlot.isEmpty() && s.slot != null && !s.slot.mayPlace(intoSlot)) {
            out[0] = 0;
            return 1L;
        }
        s.newSelf = ns;
        s.newOther = no;
        s.hasResult = true;
        out[0] = 1;
        return 1L;
    }

    private ItemStack resolveResultStack(long itemHash, int metaId, int count) {
        if (itemHash == 0L || count == 0) {
            return (itemHash == 0L && count == 0 && metaId == ComponentInternBridge.META_ID_EMPTY)
                ? ItemStack.EMPTY : null;
        }
        if (count < 0 || count > 99 || metaId == ComponentInternBridge.META_ID_INVALID) {
            return null;
        }
        ItemStack stack = resolveStack(itemHash, metaId);
        if (stack == null || stack.isEmpty() || count > stack.getMaxStackSize()) {
            return null;
        }
        stack.setCount(count);
        return stack;
    }

    ItemStack resolveStack(long itemHash, int metaId) {
        if (itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) {
            return null;
        }
        Item item = itemResolver.apply(itemHash);
        if (item == null || item == Items.AIR) {
            return null;
        }
        if (metaId == ComponentInternBridge.META_ID_EMPTY) {
            return new ItemStack(item, 1);
        }
        byte[] mcp1 = runtime.componentBridge().lookupBytes(metaId);
        if (mcp1 == null) {
            return null;
        }
        if (Arrays.equals(mcp1, ComponentInternBridge.emptyPatchBytes())) {
            return new ItemStack(item, 1);
        }
        return serializer.decodeStack(item, 1, metaId, mcp1);
    }

    static long hashOfItem(Item item) {
        if (item == null || item == Items.AIR) {
            return 0L;
        }
        Identifier id = BuiltInRegistries.ITEM.getKey(item);
        return id != null ? Xxh64.hash(id.toString()) : 0L;
    }

    private static int le16u(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
            | ((d[i + 1] & 0xFF) << 8)
            | ((d[i + 2] & 0xFF) << 16)
            | ((d[i + 3] & 0xFF) << 24);
    }

    private static long le64(byte[] d, int i) {
        return (le32(d, i) & 0xFFFF_FFFFL) | ((le32(d, i + 4) & 0xFFFF_FFFFL) << 32);
    }

    private static void putLe16(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void putLe32(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
        d[i + 2] = (byte) ((v >>> 16) & 0xFF);
        d[i + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void putLe64(byte[] d, int i, long v) {
        putLe32(d, i, (int) v);
        putLe32(d, i + 4, (int) (v >>> 32));
    }
}
