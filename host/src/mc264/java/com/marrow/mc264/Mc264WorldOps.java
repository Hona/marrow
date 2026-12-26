package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WorldMetaCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.EndTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.recipebook.PlaceRecipeHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.clock.ClockTimeMarker;
import net.minecraft.world.clock.ClockTimeMarkers;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.component.DamageResistant;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemCooldowns;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.storage.WorldData;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Server-side Minecraft {@code 26.4.1} handlers for death-event text, world border queries,
 * bounded SNBT entity spawning and item component interning, {@link ItemCooldowns}, runtime
 * {@link MarrowItem}/{@link MarrowBlockItem} properties and {@code onCraftedBy}, reversible
 * default {@link DataComponentMap} overrides, runtime {@link MarrowBlock} shape overrides,
 * and spawn-protection / End-platform block guards.
 */
public final class Mc264WorldOps {
    private static final int MAX_PARSED_NBT_BYTES = 262_144;
    private static final int MAX_PARSED_ENTITY_NBT_BYTES = 1_048_576;
    private static final float SHAPE_COORD_MIN = -1.0f;
    private static final float SHAPE_COORD_MAX = 2.0f;

    private static final Set<String> FORBIDDEN_ENTITY_IDS = Set.of(
        "minecraft:player",
        "minecraft:command_block_minecart",
        "minecraft:spawner_minecart"
    );

    private static final Set<String> FORBIDDEN_BLOCK_ENTITY_IDS = Set.of(
        "minecraft:command_block",
        "minecraft:repeating_command_block",
        "minecraft:chain_command_block",
        "minecraft:structure_block",
        "minecraft:jigsaw",
        "minecraft:test_block",
        "minecraft:test_instance_block"
    );

    /** Active death-event context latched around {@code .PlayerDeath} and {@code HOOK_LIVING_DEATH}. */
    static final class DeathContext {
        final LivingEntity entity;
        final DamageSource source;

        DeathContext(LivingEntity entity, DamageSource source) {
            this.entity = entity;
            this.source = source;
        }
    }

    private static final class CraftContext {
        final ItemStack stack;
        DataComponentPatch stagedPatch;

        CraftContext(ItemStack stack) {
            this.stack = stack;
        }
    }

    private static final ThreadLocal<DeathContext> ACTIVE_DEATH = new ThreadLocal<>();
    private static final ThreadLocal<CraftContext> ACTIVE_CRAFT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> SUPPRESS_MARROW_CRAFT_DISPATCH = new ThreadLocal<>();

    private static final Object OVERRIDE_LOCK = new Object();
    private static final Map<Item, DataComponentMap> ORIGINAL_ITEM_COMPONENTS = new IdentityHashMap<>();
    private static final Map<Integer, Set<Item>> SNBT_ITEMS_BY_SLOT = new java.util.HashMap<>();
    private static final Set<Item> MODIFIED_RUNTIME_ITEMS = ConcurrentHashMap.newKeySet();
    private static final Set<MarrowBlock> MODIFIED_SHAPE_BLOCKS = ConcurrentHashMap.newKeySet();

    private Mc264WorldOps() {}

    // ---- Death-event text context ----

    static DeathContext pushDeathContext(LivingEntity entity, DamageSource source) {
        DeathContext prev = ACTIVE_DEATH.get();
        ACTIVE_DEATH.set(entity != null ? new DeathContext(entity, source) : null);
        return prev;
    }

    static void popDeathContext(DeathContext prev) {
        if (prev != null) {
            ACTIVE_DEATH.set(prev);
        } else {
            ACTIVE_DEATH.remove();
        }
    }

    // ---- Block guard hooks (BLK_BYPASS_SPAWN_PROTECTION, BLK_PROTECT_FROM_END_PLATFORM) ----

    /**
     * Head-veto hook on {@code DedicatedServer.isUnderSpawnProtection(ServerLevel, BlockPos, Player)}.
     * Returning {@code true} makes {@code isUnderSpawnProtection} return {@code false}.
     */
    public static boolean shouldBypassSpawnProtection(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        Block block = level.getBlockState(pos).getBlock();
        return block instanceof MarrowBlock mb && mb.bypassesSpawnProtection();
    }

    /**
     * Redirect hook on {@code BlockState.is(Object)} inside
     * {@code EndPlatformFeature.createEndPlatform(ServerLevelAccessor, BlockPos, boolean)}.
     * Returning {@code true} skips both {@code destroyBlock} and {@code setBlockAndUpdate}.
     */
    public static boolean shouldSkipEndPlatformReplace(BlockState existing, Object targetBlock) {
        if (existing == null) {
            return false;
        }
        if (targetBlock instanceof Block b && existing.is(b)) {
            return true;
        }
        return existing.getBlock() instanceof MarrowBlock mb && mb.isProtectedFromEndPlatform();
    }

    // ---- onCraftedBy dispatch (EV_FLAG_ITEM_CRAFTED) ----

    /** Returns {@code true} for Marrow item subclasses that override {@code Item.onCraftedBy}. */
    static boolean isMarrowCraftedItem(Item item) {
        return item instanceof MarrowItem
            || item instanceof MarrowBlockItem
            || item instanceof MarrowRangedItems.HashedMarrowItem;
    }

    /** Returns the cached registry hash for a Marrow item subclass, or {@code 0L} for other items. */
    static long marrowItemHash(Item item) {
        if (item instanceof MarrowItem mi) {
            return mi.itemHash();
        }
        if (item instanceof MarrowBlockItem mbi) {
            return mbi.itemHash();
        }
        if (item instanceof MarrowRangedItems.HashedMarrowItem hmi) {
            return hmi.marrowItemHash();
        }
        return 0L;
    }

    static boolean isMarrowCraftDispatchSuppressed() {
        return Boolean.TRUE.equals(SUPPRESS_MARROW_CRAFT_DISPATCH.get());
    }

    /**
     * Called from {@link MarrowItem}, {@link MarrowBlockItem}, and {@link MarrowRangedItems}
     * {@code onCraftedBy} overrides. Suppressed when entered through
     * {@link #onItemStackCraftedBy} or {@link #onCraftingMenuQuickCraft} so each craft fires once
     * with the exact crafted amount while direct pre-move calls (such as
     * {@code CraftingMenu.quickMoveStack}) can still patch the live stack via
     * {@code item_crafted_set_meta}.
     */
    static void onItemCraftedBy(HostCoreRuntime runtime, ItemStack stack, Player player, long itemHash) {
        if (runtime == null || stack == null || stack.isEmpty() || itemHash == 0L
            || !(player instanceof ServerPlayer sp)) {
            return;
        }
        if (sp.level().isClientSide() || runtime.isInNativeDispatch()
            || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L
            || isMarrowCraftDispatchSuppressed()) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return;
        }
        dispatchItemCrafted(ad, runtime, stack, sp, itemHash, stack.getCount(), true);
    }

    /**
     * {@code redirectInvoke} hook replacing {@code Item.onCraftedBy(ItemStack, Player)} inside
     * {@code ItemStack.onCraftedBy(Player, int)}. Runs {@code item.onCraftedBy} first so
     * {@code onCraftedPostProcess} (for example {@code MapItem}) completes before {@code meta_id}
     * is interned, then dispatches {@link HostCoreRuntime#EV_FLAG_ITEM_CRAFTED} once with the exact
     * {@code amount} for both vanilla and Marrow items (skipping {@code amount <= 0}, such as
     * {@code FurnaceResultSlot}/{@code MerchantResultSlot} post-quick-move {@code onTake}).
     * {@code item_crafted_set_meta} remains restricted to Marrow item subclasses.
     */
    public static void onItemStackCraftedBy(Item item, ItemStack stack, Player player, int amount) {
        if (item == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        HostCoreRuntime runtime = ad != null ? ad.runtime() : null;
        if (runtime == null || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L
            || stack == null || stack.isEmpty() || !(player instanceof ServerPlayer sp)
            || sp.level().isClientSide()) {
            item.onCraftedBy(stack, player);
            return;
        }
        if (isMarrowCraftedItem(item)) {
            boolean alreadySuppressed = isMarrowCraftDispatchSuppressed();
            if (!alreadySuppressed) {
                SUPPRESS_MARROW_CRAFT_DISPATCH.set(Boolean.TRUE);
            }
            try {
                item.onCraftedBy(stack, player);
            } finally {
                if (!alreadySuppressed) {
                    SUPPRESS_MARROW_CRAFT_DISPATCH.remove();
                }
            }
            if (alreadySuppressed || amount <= 0 || stack.isEmpty() || runtime.isInNativeDispatch()) {
                return;
            }
            long itemHash = marrowItemHash(item);
            if (itemHash == 0L) {
                return;
            }
            dispatchItemCrafted(ad, runtime, stack, sp, itemHash, amount, true);
            return;
        }
        item.onCraftedBy(stack, player);
        if (amount <= 0 || stack.isEmpty() || runtime.isInNativeDispatch()) {
            return;
        }
        long itemHash = Mc264PortBeOps.itemHashOf(item);
        if (itemHash == 0L) {
            return;
        }
        dispatchItemCrafted(ad, runtime, stack, sp, itemHash, amount, false);
    }

    /**
     * {@code redirectInvoke} hook replacing {@code Slot.onQuickCraft(ItemStack, ItemStack)} inside
     * {@code CraftingMenu.quickMoveStack}. Suppresses the duplicate Marrow-item
     * {@link HostCoreRuntime#EV_FLAG_ITEM_CRAFTED} dispatch on the pre-move copy because
     * {@code CraftingMenu.quickMoveStack} already invoked {@code Item.onCraftedBy} on the live
     * stack before {@code moveItemStackTo}; vanilla items and {@code Stats.ITEM_CRAFTED} still run
     * normally.
     */
    public static void onCraftingMenuQuickCraft(Slot slot, ItemStack remaining, ItemStack original) {
        if (slot == null) {
            return;
        }
        if (original == null || original.isEmpty() || !isMarrowCraftedItem(original.getItem())) {
            slot.onQuickCraft(remaining, original);
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        onCraftingMenuQuickCraft(ad != null ? ad.runtime() : null, slot, remaining, original);
    }

    static void onCraftingMenuQuickCraft(
        HostCoreRuntime runtime,
        Slot slot,
        ItemStack remaining,
        ItemStack original
    ) {
        if (slot == null) {
            return;
        }
        if (runtime == null || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L
            || original == null || original.isEmpty() || !isMarrowCraftedItem(original.getItem())) {
            slot.onQuickCraft(remaining, original);
            return;
        }
        boolean alreadySuppressed = isMarrowCraftDispatchSuppressed();
        if (!alreadySuppressed) {
            SUPPRESS_MARROW_CRAFT_DISPATCH.set(Boolean.TRUE);
        }
        try {
            slot.onQuickCraft(remaining, original);
        } finally {
            if (!alreadySuppressed) {
                SUPPRESS_MARROW_CRAFT_DISPATCH.remove();
            }
        }
    }

    private static void dispatchItemCrafted(
        Mc264Adapter ad,
        HostCoreRuntime runtime,
        ItemStack stack,
        ServerPlayer sp,
        long itemHash,
        int count,
        boolean allowSetMeta
    ) {
        if (count <= 0 || itemHash == 0L || runtime.isInNativeDispatch()) {
            return;
        }
        int metaId = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(stack);
        BlockPos pos = sp.blockPosition();
        Mc264Adapter.refreshActingPlayer(sp);
        dispatchItemCraftedRaw(
            runtime,
            stack,
            sp.getId(),
            Mc264Adapter.dimensionId(sp.level()),
            pos.getX(), pos.getY(), pos.getZ(),
            sp.isShiftKeyDown(),
            sp.isCreative(),
            itemHash,
            count,
            metaId,
            allowSetMeta
        );
    }

    static boolean dispatchItemCraftedRaw(
        HostCoreRuntime runtime,
        ItemStack stack,
        long playerEntityId,
        int dimId,
        int x,
        int y,
        int z,
        boolean sneaking,
        boolean creative,
        long itemHash,
        int count,
        int metaId,
        boolean allowSetMeta
    ) {
        if (runtime == null || itemHash == 0L || count <= 0 || runtime.isInNativeDispatch()
            || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L) {
            return false;
        }
        CraftContext prev = ACTIVE_CRAFT.get();
        CraftContext ctx = (allowSetMeta && stack != null) ? new CraftContext(stack) : null;
        if (ctx != null) {
            ACTIVE_CRAFT.set(ctx);
        } else if (prev != null) {
            ACTIVE_CRAFT.remove();
        }
        try {
            runtime.dispatchItemUseLifecycle(
                playerEntityId,
                dimId,
                x, y, z,
                0,
                sneaking,
                creative,
                itemHash,
                count,
                metaId,
                HostCoreRuntime.EV_FLAG_ITEM_CRAFTED,
                count
            );
            if (ctx != null && ctx.stagedPatch != null) {
                stack.applyComponents(ctx.stagedPatch);
            }
            return true;
        } finally {
            if (prev != null) {
                ACTIVE_CRAFT.set(prev);
            } else if (ctx != null) {
                ACTIVE_CRAFT.remove();
            }
        }
    }

    /**
     * {@code afterInvoke} hook inside {@code ItemStack.applyDamage} right after {@code Consumer.accept(copy)}.
     * Dispatches {@link HostCoreRuntime#EV_FLAG_ITEM_BROKEN} on {@code HOOK_ITEM_ACTION} for Marrow items
     * with the pre-shrink copy's interned {@code meta_id}.
     */
    public static void onItemBroken(ItemStack brokenCopy, ServerPlayer sp) {
        if (sp == null || brokenCopy == null || brokenCopy.isEmpty() || sp.level().isClientSide()) {
            return;
        }
        long itemHash = marrowItemHash(brokenCopy.getItem());
        if (itemHash == 0L) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return;
        }
        HostCoreRuntime runtime = ad.runtime();
        if (runtime == null || runtime.isInNativeDispatch()
            || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L) {
            return;
        }
        int metaId = ComponentInternBridge.META_ID_EMPTY;
        if (!brokenCopy.getComponentsPatch().isEmpty()) {
            // ItemStack.applyDamage sets damage >= maxDamage before copying; clamp a scratch copy to
            // maxDamage - 1 so ItemStack component validation preserves custom_data / MCP1 / enchants.
            ItemStack toIntern = brokenCopy;
            int maxDmg = brokenCopy.getMaxDamage();
            if (brokenCopy.isDamageableItem() && maxDmg > 0 && brokenCopy.getDamageValue() >= maxDmg) {
                toIntern = brokenCopy.copy();
                toIntern.setDamageValue(maxDmg - 1);
            }
            if (!toIntern.getComponentsPatch().isEmpty()) {
                metaId = ad.internItemStackMeta(toIntern);
            }
        }
        BlockPos pos = sp.blockPosition();
        Mc264Adapter.refreshActingPlayer(sp);
        runtime.dispatchItemUseLifecycle(
            sp.getId(),
            Mc264Adapter.dimensionId(sp.level()),
            pos.getX(), pos.getY(), pos.getZ(),
            0,
            sp.isShiftKeyDown(),
            sp.isCreative(),
            itemHash,
            brokenCopy.getCount(),
            metaId,
            HostCoreRuntime.EV_FLAG_ITEM_BROKEN,
            0
        );
    }

    // ---- Cleanup / reversible restore ----

    /** Restores all runtime item default-component overrides, item runtime props, and block shape overrides. */
    static void resetAll() {
        Mc264CropQueryOps.reset();
        synchronized (OVERRIDE_LOCK) {
            for (Map.Entry<Item, DataComponentMap> e : ORIGINAL_ITEM_COMPONENTS.entrySet()) {
                try {
                    Holder.Reference<Item> ref = itemHolder(e.getKey());
                    if (ref != null && ref.isBound()) {
                        ref.bindComponents(e.getValue());
                    }
                } catch (RuntimeException ignored) {
                    // Best-effort restore during shutdown/unload.
                }
            }
            ORIGINAL_ITEM_COMPONENTS.clear();
            SNBT_ITEMS_BY_SLOT.clear();
        }
        for (Item item : MODIFIED_RUNTIME_ITEMS) {
            if (item instanceof MarrowItem mi) {
                mi.resetRuntimeProps();
            } else if (item instanceof MarrowBlockItem mbi) {
                mbi.resetRuntimeProps();
            }
        }
        MODIFIED_RUNTIME_ITEMS.clear();
        for (MarrowBlock mb : MODIFIED_SHAPE_BLOCKS) {
            mb.clearShapeOverride();
        }
        MODIFIED_SHAPE_BLOCKS.clear();
    }

    // ---- Sync-op dispatcher (PlayerOpsCodec 20..29, 32; server thread, plus client-thread cooldown read) ----

    static int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        return switch (op) {
            case PlayerOpsCodec.SYNC_OP_DEATH_EVENT_TEXT ->
                syncDeathEventText(srv, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_WORLD_BORDER ->
                syncWorldBorder(adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_ITEM_COOLDOWN ->
                syncPlayerItemCooldown(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_COMPONENT_INTERN_SNBT ->
                syncComponentInternSnbt(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ITEM_SET_RUNTIME_PROPS ->
                syncItemSetRuntimeProps(adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ITEM_CRAFTED_SET_META ->
                syncItemCraftedSetMeta(adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS ->
                syncItemSetDefaultComponents(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_BLOCK_SET_SHAPE_OVERRIDE ->
                syncBlockSetShapeOverride(in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_OPEN_VANILLA_MENU ->
                syncOpenVanillaMenu(srv, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_COMPONENT_SET_CONTAINER ->
                syncComponentSetContainer(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT ->
                syncSpawnEntityNbt(srv, adapter, in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static int syncDeathEventText(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 4 || outCap < 12) {
            return -1;
        }
        int kind = in[0] & 0xFF;
        if (in[1] != 0 || in[2] != 0 || in[3] != 0 || kind > PlayerOpsCodec.DEATH_TEXT_MSG_ID) {
            PlayerOpsCodec.putLe64(out, 0, -2L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        DeathContext ctx = ACTIVE_DEATH.get();
        if (ctx == null || ctx.entity == null) {
            PlayerOpsCodec.putLe64(out, 0, -1L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        String text;
        if (kind == PlayerOpsCodec.DEATH_TEXT_MSG_ID) {
            if (ctx.source == null) {
                PlayerOpsCodec.putLe64(out, 0, -1L);
                PlayerOpsCodec.putLe32(out, 8, 0);
                return 12;
            }
            text = ctx.source.getMsgId();
        } else {
            Component comp = ctx.source != null
                ? ctx.source.getLocalizedDeathMessage(ctx.entity)
                : ctx.entity.getCombatTracker().getDeathMessage();
            if (comp == null) {
                PlayerOpsCodec.putLe64(out, 0, -1L);
                PlayerOpsCodec.putLe32(out, 8, 0);
                return 12;
            }
            if (kind == PlayerOpsCodec.DEATH_TEXT_PLAIN) {
                text = comp.getString();
            } else {
                RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, srv.registryAccess());
                DataResult<JsonElement> enc = ComponentSerialization.CODEC.encodeStart(ops, comp);
                JsonElement el = enc.result().orElse(null);
                if (el == null) {
                    PlayerOpsCodec.putLe64(out, 0, -1L);
                    PlayerOpsCodec.putLe32(out, 8, 0);
                    return 12;
                }
                text = el.toString();
            }
        }
        if (text == null) {
            text = "";
        }
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        int total = truncateUtf8(raw, Math.min(raw.length, PlayerOpsCodec.DEATH_TEXT_MAX_BYTES));
        int copied = Math.min(total, outCap - 12);
        PlayerOpsCodec.putLe64(out, 0, total);
        PlayerOpsCodec.putLe32(out, 8, copied);
        if (copied > 0) {
            System.arraycopy(raw, 0, out, 12, copied);
        }
        return 12 + copied;
    }

    static int truncateUtf8(byte[] utf8, int maxLen) {
        if (utf8 == null || maxLen <= 0) {
            return 0;
        }
        if (maxLen >= utf8.length) {
            return utf8.length;
        }
        int end = maxLen;
        while (end > 0 && (utf8[end] & 0xC0) == 0x80) {
            end--;
        }
        return end;
    }

    private static int syncWorldBorder(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 4 || outCap < 1 + PlayerOpsCodec.WORLD_BORDER_WIRE_BYTES) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            out[0] = 0;
            return 1;
        }
        WorldBorder wb = lvl.getWorldBorder();
        if (wb == null) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        encodeWorldBorder(
            out, 1,
            wb.getCenterX(), wb.getCenterZ(), wb.getSize(),
            wb.getMinX(), wb.getMinZ(), wb.getMaxX(), wb.getMaxZ(),
            wb.getDamagePerBlock(), wb.getSafeZone(),
            wb.getWarningBlocks(), wb.getWarningTime()
        );
        return 1 + PlayerOpsCodec.WORLD_BORDER_WIRE_BYTES;
    }

    static void encodeWorldBorder(
        byte[] dst, int off,
        double cx, double cz, double size,
        double minX, double minZ, double maxX, double maxZ,
        double dmgPerBlock, double safeZone,
        int warnBlocks, int warnTime
    ) {
        PlayerOpsCodec.putLe64(dst, off, Double.doubleToRawLongBits(safeF64(cx)));
        PlayerOpsCodec.putLe64(dst, off + 8, Double.doubleToRawLongBits(safeF64(cz)));
        PlayerOpsCodec.putLe64(dst, off + 16, Double.doubleToRawLongBits(safeF64(size)));
        PlayerOpsCodec.putLe64(dst, off + 24, Double.doubleToRawLongBits(safeF64(minX)));
        PlayerOpsCodec.putLe64(dst, off + 32, Double.doubleToRawLongBits(safeF64(minZ)));
        PlayerOpsCodec.putLe64(dst, off + 40, Double.doubleToRawLongBits(safeF64(maxX)));
        PlayerOpsCodec.putLe64(dst, off + 48, Double.doubleToRawLongBits(safeF64(maxZ)));
        PlayerOpsCodec.putLe64(dst, off + 56, Double.doubleToRawLongBits(safeF64(dmgPerBlock)));
        PlayerOpsCodec.putLe64(dst, off + 64, Double.doubleToRawLongBits(safeF64(safeZone)));
        PlayerOpsCodec.putLe32(dst, off + 72, warnBlocks);
        PlayerOpsCodec.putLe32(dst, off + 76, warnTime);
    }

    private static double safeF64(double v) {
        return Double.isFinite(v) ? v : 0.0;
    }

    static int syncPlayerItemCooldown(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 16 || in.length < 16 || outCap < 4 || out.length < 4) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int pad = PlayerOpsCodec.le32(in, 4);
        long itemHash = PlayerOpsCodec.le64(in, 8);
        boolean onServerThread = srv != null && srv.isSameThread();
        if (!onServerThread) {
            if (adapter == null) {
                return -1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer() || !Mc264BlockOps.isClientThread()) {
                return -1;
            }
        }
        if (pad != 0 || itemHash == 0L || adapter == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        Player player;
        if (onServerThread) {
            player = (mcId != 0 && srv.getPlayerList() != null) ? findPlayer(srv, mcId) : null;
        } else {
            player = Mc264BlockOps.resolveClientLocalPlayer(mcId);
        }
        if (player == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        Holder.Reference<Item> ref = itemHolder(item);
        if (ref == null || !ref.isBound() || !ref.areComponentsBound()) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        ItemCooldowns cds = player.getCooldowns();
        float pct = cds != null ? cds.getCooldownPercent(new ItemStack(item), 0.0f) : 0.0f;
        if (!Float.isFinite(pct) || pct <= 0.0f) {
            pct = 0.0f;
        } else if (pct > 1.0f) {
            pct = 1.0f;
        }
        PlayerOpsCodec.putLe32(out, 0, Float.floatToRawIntBits(pct));
        return 4;
    }

    private static int syncComponentInternSnbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (inLen < 12 || outCap < 4) {
            return -1;
        }
        int baseMetaId = PlayerOpsCodec.le32(in, 0);
        int kind = in[4] & 0xFF;
        int snbtLen = PlayerOpsCodec.le32(in, 8);
        if (in[5] != 0 || in[6] != 0 || in[7] != 0
            || baseMetaId == ComponentInternBridge.META_ID_INVALID
            || (kind != PlayerOpsCodec.SNBT_ITEM_CUSTOM_DATA && kind != PlayerOpsCodec.SNBT_ITEM_COMPONENTS)
            || snbtLen < 0 || snbtLen > PlayerOpsCodec.SNBT_MAX_BYTES
            || 12 + snbtLen != inLen) {
            PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
            return 4;
        }
        int result = internSnbt(srv, adapter, baseMetaId, kind, in, 12, snbtLen);
        PlayerOpsCodec.putLe32(out, 0, result);
        return 4;
    }

    /**
     * Parses and validates a bounded SNBT compound as either {@code minecraft:custom_data} or a
     * {@link DataComponentPatch} against {@code registries}. Returns {@link DataComponentPatch#EMPTY}
     * for {@code {}}, or {@code null} on malformed or forbidden input.
     */
    static DataComponentPatch parseComponentPatchSnbt(
        net.minecraft.core.HolderLookup.Provider registries, int kind, byte[] buf, int off, int len
    ) {
        if (registries == null) {
            return null;
        }
        CompoundTag parsed = parseBoundedSnbt(buf, off, len);
        if (parsed == null) {
            return null;
        }
        if (parsed.isEmpty()) {
            return DataComponentPatch.EMPTY;
        }
        if (kind == PlayerOpsCodec.SNBT_ITEM_CUSTOM_DATA) {
            if (containsMarrowWrapperKey(parsed)) {
                return null;
            }
            return DataComponentPatch.builder()
                .set(DataComponents.CUSTOM_DATA, CustomData.of(parsed))
                .build();
        }
        if (kind != PlayerOpsCodec.SNBT_ITEM_COMPONENTS || !validateComponentPatchTag(parsed)) {
            return null;
        }
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, registries);
        DataResult<DataComponentPatch> dec = DataComponentPatch.CODEC.parse(ops, parsed);
        DataComponentPatch patch = dec.result().orElse(null);
        if (patch == null) {
            return null;
        }
        CustomData cd = patch.split().added().get(DataComponents.CUSTOM_DATA);
        if (cd != null && containsMarrowWrapperKey(cd.copyTag())) {
            return null;
        }
        return patch;
    }

    private static int internSnbt(
        MinecraftServer srv, Mc264Adapter adapter, int baseMetaId, int kind, byte[] buf, int off, int len
    ) {
        DataComponentPatch patch = parseComponentPatchSnbt(srv.registryAccess(), kind, buf, off, len);
        if (patch == null) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (patch.isEmpty()) {
            return baseMetaId;
        }
        byte[] overlay;
        try {
            overlay = adapter.stackSerializer().encodePatch(patch);
        } catch (RuntimeException e) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        return adapter.itemComponents().mergeAndIntern(baseMetaId, overlay);
    }

    private static int syncItemSetRuntimeProps(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16 || outCap < 1) {
            return -1;
        }
        long itemHash = PlayerOpsCodec.le64(in, 0);
        int useTicks = PlayerOpsCodec.le32(in, 8);
        int mask = in[12] & 0xFF;
        int enabledByte = in[13] & 0xFF;
        int pad = PlayerOpsCodec.le16(in, 14);
        int nestBits = mask & PlayerOpsCodec.ITEM_RT_CONTAINER_NEST_MASK;
        int indBoth = PlayerOpsCodec.ITEM_RT_INDESTRUCTIBLE_ON | PlayerOpsCodec.ITEM_RT_INDESTRUCTIBLE_OFF;
        if (pad != 0 || itemHash == 0L || (mask & ~PlayerOpsCodec.ITEM_RT_MASK) != 0 || enabledByte > 1
            || (nestBits != 0 && (nestBits & (nestBits - 1)) != 0)
            || (mask & indBoth) == indBoth) {
            out[0] = 0;
            return 1;
        }
        if ((mask & PlayerOpsCodec.ITEM_RT_USE_DURATION) != 0
            && (useTicks < -1 || useTicks > PlayerOpsCodec.ITEM_USE_DURATION_MAX_TICKS)) {
            out[0] = 0;
            return 1;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        boolean ok = false;
        if (item instanceof MarrowItem mi) {
            if (mask == 0) {
                mi.resetRuntimeProps();
                MODIFIED_RUNTIME_ITEMS.remove(mi);
            } else {
                mi.setRuntimeProps(mask, useTicks, enabledByte != 0);
                MODIFIED_RUNTIME_ITEMS.add(mi);
            }
            ok = true;
        } else if (item instanceof MarrowBlockItem mbi) {
            if (mask == 0) {
                mbi.resetRuntimeProps();
                MODIFIED_RUNTIME_ITEMS.remove(mbi);
            } else {
                mbi.setRuntimeProps(mask, useTicks, enabledByte != 0);
                MODIFIED_RUNTIME_ITEMS.add(mbi);
            }
            ok = true;
        }
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static int syncItemCraftedSetMeta(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 4 || outCap < 1) {
            return -1;
        }
        int metaId = PlayerOpsCodec.le32(in, 0);
        CraftContext ctx = ACTIVE_CRAFT.get();
        if (ctx == null || ctx.stack == null || ctx.stack.isEmpty()
            || metaId == ComponentInternBridge.META_ID_INVALID) {
            out[0] = 0;
            return 1;
        }
        if (metaId == ComponentInternBridge.META_ID_EMPTY) {
            ctx.stagedPatch = DataComponentPatch.EMPTY;
            out[0] = 1;
            return 1;
        }
        if (adapter == null || adapter.runtime() == null || adapter.stackSerializer() == null) {
            out[0] = 0;
            return 1;
        }
        byte[] raw = adapter.runtime().componentBridge().lookupBytes(metaId);
        if (raw == null) {
            out[0] = 0;
            return 1;
        }
        DataComponentPatch patch = adapter.stackSerializer().decodePatch(raw);
        if (patch == null) {
            out[0] = 0;
            return 1;
        }
        ItemStack probe = ctx.stack.copyWithCount(1);
        try {
            probe.applyComponents(patch);
        } catch (RuntimeException e) {
            out[0] = 0;
            return 1;
        }
        if (ItemStack.validateStrict(probe).error().isPresent()) {
            out[0] = 0;
            return 1;
        }
        ctx.stagedPatch = patch;
        out[0] = 1;
        return 1;
    }

    static boolean isValidItemDefaultMask(int mask) {
        if ((mask & ~PlayerOpsCodec.ITEM_DEFAULT_MASK) != 0) {
            return false;
        }
        int eqBoth = PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE | PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE;
        if ((mask & eqBoth) == eqBoth) {
            return false;
        }
        int fireBoth = PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE | PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE;
        return (mask & fireBoth) != fireBoth;
    }

    private static int syncItemSetDefaultComponents(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (inLen != 20 || outCap < 1) {
            return -1;
        }
        long itemHash = PlayerOpsCodec.le64(in, 0);
        int nutrition = PlayerOpsCodec.le32(in, 8);
        float saturation = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 12));
        int mask = in[16] & 0xFF;
        int maxStack = in[17] & 0xFF;
        int alwaysEat = in[18] & 0xFF;
        int pad = in[19] & 0xFF;
        if (pad != 0 || itemHash == 0L || !isValidItemDefaultMask(mask) || alwaysEat > 1) {
            out[0] = 0;
            return 1;
        }
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0
            && (maxStack < 1 || maxStack > PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK_CAP)) {
            out[0] = 0;
            return 1;
        }
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FOOD) != 0
            && (nutrition < 0 || nutrition > PlayerOpsCodec.ITEM_DEFAULT_MAX_NUTRITION
                || !Float.isFinite(saturation) || saturation < 0.0f
                || saturation > PlayerOpsCodec.ITEM_DEFAULT_MAX_SATURATION)) {
            out[0] = 0;
            return 1;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            out[0] = 0;
            return 1;
        }
        HolderLookup.Provider regs = srv != null ? srv.registryAccess() : null;
        out[0] = (byte) (applyItemDefaultComponents(item, mask, maxStack, nutrition, saturation, alwaysEat != 0, regs) ? 1 : 0);
        return 1;
    }

    static boolean applyItemDefaultComponents(
        Item item, int mask, int maxStack, int nutrition, float saturation, boolean canAlwaysEat
    ) {
        return applyItemDefaultComponents(item, mask, maxStack, nutrition, saturation, canAlwaysEat, null);
    }

    static boolean applyItemDefaultComponents(
        Item item,
        int mask,
        int maxStack,
        int nutrition,
        float saturation,
        boolean canAlwaysEat,
        HolderLookup.Provider registries
    ) {
        if (item == null || item == Items.AIR || !isValidItemDefaultMask(mask)) {
            return false;
        }
        Holder.Reference<Item> ref = itemHolder(item);
        if (ref == null || !ref.isBound() || !ref.areComponentsBound()) {
            return false;
        }
        DamageResistant fireRes = null;
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE) != 0) {
            if (registries == null) {
                return false;
            }
            Optional<? extends HolderLookup.RegistryLookup<DamageType>> dtLookup = registries.lookup(Registries.DAMAGE_TYPE);
            if (dtLookup.isEmpty()) {
                return false;
            }
            Optional<HolderSet.Named<DamageType>> fireTag = dtLookup.get().get(DamageTypeTags.IS_FIRE);
            if (fireTag.isEmpty()) {
                return false;
            }
            fireRes = new DamageResistant(fireTag.get());
        }
        synchronized (OVERRIDE_LOCK) {
            if (mask == 0) {
                DataComponentMap orig = ORIGINAL_ITEM_COMPONENTS.remove(item);
                if (orig != null) {
                    ref.bindComponents(orig);
                }
                return true;
            }
            DataComponentMap current = ref.components();
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0
                && maxStack > 1 && current.has(DataComponents.MAX_DAMAGE)) {
                return false;
            }
            DataComponentMap orig = ORIGINAL_ITEM_COMPONENTS.putIfAbsent(item, current);
            if (orig == null) {
                orig = current;
            }
            DataComponentMap.Builder b = DataComponentMap.builder().addAll(current);
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0) {
                b.set(DataComponents.MAX_STACK_SIZE, Integer.valueOf(maxStack));
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FOOD) != 0) {
                b.set(DataComponents.FOOD, new FoodProperties(nutrition, saturation, canAlwaysEat));
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE) != 0) {
                b.set(DataComponents.EQUIPPABLE, null);
            } else if ((mask & PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE) != 0) {
                b.set(DataComponents.EQUIPPABLE, orig.get(DataComponents.EQUIPPABLE));
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE) != 0) {
                b.set(DataComponents.DAMAGE_RESISTANT, fireRes);
            } else if ((mask & PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE) != 0) {
                b.set(DataComponents.DAMAGE_RESISTANT, null);
            }
            ref.bindComponents(b.build());
            return true;
        }
    }

    /** Restores default {@link DataComponentMap} overrides applied via SNBT by {@code modSlot}. */
    static void clearDefaultComponentOverridesForSlot(int modSlot) {
        synchronized (OVERRIDE_LOCK) {
            Set<Item> items = SNBT_ITEMS_BY_SLOT.remove(Integer.valueOf(modSlot));
            if (items == null || items.isEmpty()) return;
            for (Item item : items) {
                DataComponentMap orig = ORIGINAL_ITEM_COMPONENTS.remove(item);
                if (orig != null) {
                    try {
                        Holder.Reference<Item> ref = itemHolder(item);
                        if (ref != null && ref.isBound()) {
                            ref.bindComponents(orig);
                        }
                    } catch (RuntimeException ignored) {
                        // Best-effort restore on mod unload/quarantine.
                    }
                }
            }
        }
    }

    /**
     * Handles {@link com.marrow.hostcore.CombatEntityCodec#SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS_SNBT}:
     * merges a bounded SNBT {@link DataComponentPatch} onto an item's default {@link DataComponentMap}
     * (or restores original defaults when {@code snbt} is empty).
     */
    static int syncItemSetDefaultComponentsSnbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen < 16 || outCap < 1) {
            return -2;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long itemHash = PlayerOpsCodec.le64(in, 4);
        int snbtLen = PlayerOpsCodec.le32(in, 12);
        if (srv == null || !srv.isSameThread() || adapter == null || itemHash == 0L
            || snbtLen < 0 || snbtLen > PlayerOpsCodec.SNBT_MAX_BYTES || 16 + snbtLen != inLen) {
            out[0] = 0;
            return 1;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            out[0] = 0;
            return 1;
        }
        boolean ok = applyItemDefaultComponentsSnbt(modSlot, item, in, 16, snbtLen, srv.registryAccess());
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    static boolean applyItemDefaultComponentsSnbt(
        int modSlot, Item item, byte[] buf, int off, int len, HolderLookup.Provider registries
    ) {
        if (item == null || item == Items.AIR || registries == null) {
            return false;
        }
        Holder.Reference<Item> ref = itemHolder(item);
        if (ref == null || !ref.isBound() || !ref.areComponentsBound()) {
            return false;
        }
        if (len == 0) {
            synchronized (OVERRIDE_LOCK) {
                DataComponentMap orig = ORIGINAL_ITEM_COMPONENTS.remove(item);
                if (orig != null) {
                    ref.bindComponents(orig);
                }
                Set<Item> owned = SNBT_ITEMS_BY_SLOT.get(Integer.valueOf(modSlot));
                if (owned != null) {
                    owned.remove(item);
                    if (owned.isEmpty()) SNBT_ITEMS_BY_SLOT.remove(Integer.valueOf(modSlot));
                }
            }
            return true;
        }
        CompoundTag parsed = parseBoundedSnbt(buf, off, len);
        if (parsed == null || !validateComponentPatchTag(parsed)) {
            return false;
        }
        if (parsed.isEmpty()) {
            return true;
        }
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, registries);
        DataComponentPatch patch = DataComponentPatch.CODEC.parse(ops, parsed).result().orElse(null);
        if (patch == null) {
            return false;
        }
        CustomData cd = patch.split().added().get(DataComponents.CUSTOM_DATA);
        if (cd != null && containsMarrowWrapperKey(cd.copyTag())) {
            return false;
        }
        synchronized (OVERRIDE_LOCK) {
            DataComponentMap current = ref.components();
            net.minecraft.core.component.PatchedDataComponentMap patched =
                net.minecraft.core.component.PatchedDataComponentMap.fromPatch(current, patch);
            DataComponentMap.Builder b = DataComponentMap.builder().addAll(patched);
            Integer maxDmg = patched.get(DataComponents.MAX_DAMAGE);
            Integer maxStack = patched.get(DataComponents.MAX_STACK_SIZE);
            if (maxDmg != null) {
                if (maxDmg.intValue() <= 0 || (maxStack != null && maxStack.intValue() > 1)) {
                    return false;
                }
                if (!patched.has(DataComponents.DAMAGE)) {
                    b.set(DataComponents.DAMAGE, Integer.valueOf(0));
                }
            }
            DataComponentMap next = b.build();
            boolean hadOrig = ORIGINAL_ITEM_COMPONENTS.containsKey(item);
            if (!hadOrig) {
                ORIGINAL_ITEM_COMPONENTS.put(item, current);
            }
            ref.bindComponents(next);
            try {
                if (ItemStack.validateStrict(new ItemStack(ref, 1)).error().isPresent()) {
                    ref.bindComponents(current);
                    if (!hadOrig) ORIGINAL_ITEM_COMPONENTS.remove(item);
                    return false;
                }
            } catch (RuntimeException ex) {
                ref.bindComponents(current);
                if (!hadOrig) ORIGINAL_ITEM_COMPONENTS.remove(item);
                return false;
            }
            SNBT_ITEMS_BY_SLOT
                .computeIfAbsent(Integer.valueOf(modSlot), k -> java.util.Collections.newSetFromMap(new IdentityHashMap<>()))
                .add(item);
            return true;
        }
    }

    private static int syncOpenVanillaMenu(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8 || outCap < 1) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int kind = in[4] & 0xFF;
        if (in[5] != 0 || in[6] != 0 || in[7] != 0
            || srv == null || !srv.isSameThread()
            || (kind != PlayerOpsCodec.VANILLA_MENU_ENDER_CHEST && kind != PlayerOpsCodec.VANILLA_MENU_CRAFTING)) {
            out[0] = 0;
            return 1;
        }
        ServerPlayer sp = findPlayer(srv, mcId);
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.isSpectator()) {
            out[0] = 0;
            return 1;
        }
        if (kind == PlayerOpsCodec.VANILLA_MENU_CRAFTING) {
            OptionalInt cid = sp.openMenu(new SimpleMenuProvider(
                (syncId, inv, p) -> {
                    if (p != sp) return null;
                    return new net.minecraft.world.inventory.CraftingMenu(
                        syncId, inv,
                        net.minecraft.world.inventory.ContainerLevelAccess.create(sp.level(), sp.blockPosition())
                    ) {
                        @Override
                        public boolean stillValid(Player viewer) {
                            return viewer == sp && !sp.isRemoved() && sp.isAlive() && !sp.isSpectator();
                        }
                    };
                },
                Component.translatable("container.crafting")
            ));
            out[0] = (byte) (cid.isPresent() ? 1 : 0);
            return 1;
        }
        // Owner-only: always bind sp's own PlayerEnderChestContainer. Clear activeChest inside
        // createMenu (after ServerPlayer.openMenu closes any prior container so an open Ender
        // Chest block still decrements its viewer count) so a stale block cannot close the menu.
        PlayerEnderChestContainer ec = sp.getEnderChestInventory();
        OptionalInt id = sp.openMenu(new SimpleMenuProvider(
            (syncId, inv, p) -> {
                if (p != sp) {
                    return null;
                }
                ec.setActiveChest(null);
                return ChestMenu.threeRows(syncId, inv, ec);
            },
            Component.translatable("container.enderchest")
        ));
        out[0] = (byte) (id.isPresent() ? 1 : 0);
        return 1;
    }

    private static int syncComponentSetContainer(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (inLen < 8 || outCap < 4) {
            return -1;
        }
        int baseMetaId = PlayerOpsCodec.le32(in, 0);
        int count = PlayerOpsCodec.le32(in, 4);
        if (srv == null || !srv.isSameThread() || adapter == null
            || baseMetaId == ComponentInternBridge.META_ID_INVALID
            || count < 0 || count > PlayerOpsCodec.CONTAINER_SET_MAX_SLOTS
            || 8 + count * PlayerOpsCodec.CONTAINER_SLOT_BYTES != inLen) {
            PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
            return 4;
        }
        if (count == 0) {
            int cleared = adapter.itemComponents().setContainerAndIntern(baseMetaId, null);
            PlayerOpsCodec.putLe32(out, 0, cleared);
            return 4;
        }
        long[] seen = new long[4];
        int[] slotIdx = new int[count];
        ItemStack[] stacks = new ItemStack[count];
        int maxSlot = 0;
        for (int i = 0; i < count; i++) {
            int off = 8 + i * PlayerOpsCodec.CONTAINER_SLOT_BYTES;
            int slot = (in[off] & 0xFF) | ((in[off + 1] & 0xFF) << 8);
            int cnt = PlayerOpsCodec.le32(in, off + 4);
            long itemHash = PlayerOpsCodec.le64(in, off + 8);
            int metaId = PlayerOpsCodec.le32(in, off + 16);
            int pad0 = PlayerOpsCodec.le32(in, off + 28);
            if (pad0 != 0 || slot >= PlayerOpsCodec.CONTAINER_SET_MAX_SLOTS
                || cnt < 1 || cnt > PlayerOpsCodec.CONTAINER_SET_MAX_COUNT
                || itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) {
                PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
                return 4;
            }
            int word = slot >>> 6;
            long bit = 1L << (slot & 63);
            if ((seen[word] & bit) != 0L) {
                PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
                return 4;
            }
            seen[word] |= bit;
            Item item = adapter.resolveItemByHash(itemHash);
            if (item == null || item == Items.AIR) {
                PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
                return 4;
            }
            ItemStack st = adapter.buildItemStack(item, itemHash, cnt, metaId, "COMP_SET_CONTAINER_META");
            if (st == null || st.isEmpty() || cnt > st.getMaxStackSize()) {
                PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
                return 4;
            }
            slotIdx[i] = slot;
            stacks[i] = st;
            if (slot > maxSlot) {
                maxSlot = slot;
            }
        }
        List<ItemStack> items = new ArrayList<>(maxSlot + 1);
        for (int i = 0; i <= maxSlot; i++) {
            items.add(ItemStack.EMPTY);
        }
        for (int i = 0; i < count; i++) {
            items.set(slotIdx[i], stacks[i]);
        }
        ItemContainerContents contents;
        try {
            contents = ItemContainerContents.fromItems(items);
        } catch (RuntimeException e) {
            PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
            return 4;
        }
        int res = adapter.itemComponents().setContainerAndIntern(baseMetaId, contents);
        PlayerOpsCodec.putLe32(out, 0, res);
        return 4;
    }

    /**
     * Redirect target for {@code FirstPersonHandsAndItems.shouldInstantlyReplaceVisibleItem}:
     * suppresses the held-item re-equip bob when components update on the same
     * {@code MITX_FLAG_NO_REEQUIP_ANIM} Marrow item (never imports client classes).
     */
    public static boolean matchesIgnoringReequip(
        ItemStack oldStack, ItemStack newStack, Predicate<DataComponentType<?>> ignored
    ) {
        if (ItemStack.matchesIgnoringComponents(oldStack, newStack, ignored)) {
            return true;
        }
        if (oldStack == null || newStack == null || oldStack.isEmpty() || newStack.isEmpty()) {
            return false;
        }
        Item item = oldStack.getItem();
        if (item != newStack.getItem()) {
            return false;
        }
        if (item instanceof MarrowItem mi) {
            return mi.isNoReequipAnim();
        }
        if (item instanceof MarrowBlockItem mbi) {
            return mbi.isNoReequipAnim();
        }
        return false;
    }

    /**
     * Redirect target for {@code MultiPlayerGameMode.sameDestroyTarget}: preserves block-breaking
     * progress when components update on the same {@code MITX_FLAG_NO_BREAK_RESET} Marrow item
     * (never imports client classes).
     */
    public static boolean isSameItemForDestroy(ItemStack current, ItemStack destroying) {
        if (ItemStack.isSameItemSameComponents(current, destroying)) {
            return true;
        }
        if (current == null || destroying == null || current.isEmpty() || destroying.isEmpty()) {
            return false;
        }
        Item item = current.getItem();
        if (item != destroying.getItem()) {
            return false;
        }
        if (item instanceof MarrowItem mi) {
            return mi.isNoBreakReset();
        }
        if (item instanceof MarrowBlockItem mbi) {
            return mbi.isNoBreakReset();
        }
        return false;
    }

    /**
     * Redirect target for {@code ServerPlaceRecipe.placeRecipe}: preserves shaped width and height
     * for {@link MarrowCustomRecipe} instances that declare optional shaped display metadata.
     */
    public static <T> void placeRecipeInGrid(
        int gridWidth,
        int gridHeight,
        Recipe<?> recipe,
        Iterable<T> ingredients,
        PlaceRecipeHelper.Output<T> output
    ) {
        if (recipe instanceof MarrowCustomRecipe mcr && mcr.hasShapedDisplay()) {
            PlaceRecipeHelper.placeRecipe(
                gridWidth, gridHeight, mcr.displayWidth(), mcr.displayHeight(), ingredients, output
            );
            return;
        }
        PlaceRecipeHelper.placeRecipe(gridWidth, gridHeight, recipe, ingredients, output);
    }

    /**
     * Parses a non-negative integer {@code /time set} argument (with optional {@code t}, {@code s},
     * or {@code d} suffix), returning {@code -1L} when {@code arg} is not a plain integer tick value.
     */
    static long parseTimeSetTicks(String arg) {
        if (arg == null || arg.isEmpty()) {
            return -1L;
        }
        int end = arg.length();
        long mult = 1L;
        char last = arg.charAt(end - 1);
        if (last == 't' || last == 's' || last == 'd') {
            mult = last == 't' ? 1L : (last == 's' ? 20L : 24_000L);
            end--;
        }
        if (end <= 0 || end > 10) {
            return -1L;
        }
        long acc = 0L;
        for (int i = 0; i < end; i++) {
            char c = arg.charAt(i);
            if (c < '0' || c > '9') {
                return -1L;
            }
            acc = acc * 10L + (c - '0');
            if (acc > Integer.MAX_VALUE) {
                return -1L;
            }
        }
        long total = acc * mult;
        return total <= Integer.MAX_VALUE ? total : -1L;
    }

    /**
     * Makes {@code CMD_EXEC} {@code /time set <ticks|marker>} idempotent on Minecraft {@code 26.4.1},
     * where {@code TimeCommand.setTotalTicks} throws {@code ERROR_ALREADY_AT_TIME} (and
     * {@code setTimeToTimeMarker} fails on {@code NOT_MOVED}) when the default clock is already at
     * the requested time (for example {@code world.time: 6000} on a paused flatworld initialized at
     * {@code 6000}). Returns {@code true} only when handled cleanly; returns {@code false} so vanilla
     * {@code TimeCommand} executes and reports any real change or error.
     */
    static boolean tryHandleIdempotentTimeSet(MinecraftServer srv, String cmd) {
        if (srv == null || cmd == null) {
            return false;
        }
        String bare = cmd.trim();
        if (bare.startsWith("/")) {
            bare = bare.substring(1).trim();
        }
        if (!bare.startsWith("time set ")) {
            return false;
        }
        String arg = bare.substring("time set ".length()).trim();
        if (arg.isEmpty() || arg.indexOf(' ') >= 0 || arg.indexOf('	') >= 0) {
            return false;
        }
        ServerLevel lvl = srv.createCommandSourceStack().getLevel();
        if (lvl == null) {
            return false;
        }
        Optional<Holder<WorldClock>> clkOpt = lvl.dimensionType().defaultClock();
        if (clkOpt.isEmpty()) {
            return false;
        }
        Holder<WorldClock> clock = clkOpt.get();
        ServerClockManager mgr = srv.clockManager();
        long ticks = parseTimeSetTicks(arg);
        if (ticks >= 0L) {
            return mgr.getInstance(clock).totalTicks() == ticks;
        }
        char first = arg.charAt(0);
        if (first >= '0' && first <= '9' || first == '-' || first == '+') {
            return false;
        }
        Identifier id = Identifier.tryParse(arg);
        if (id == null) {
            return false;
        }
        ResourceKey<ClockTimeMarker> markerKey = ResourceKey.create(ClockTimeMarkers.ROOT_ID, id);
        ServerClockManager.MoveResult res = mgr.moveToTimeMarker(clock, markerKey);
        return res == ServerClockManager.MoveResult.NOT_MOVED
            || res == ServerClockManager.MoveResult.MOVED;
    }

    /**
     * Parses a canonical {@code [/]difficulty <peaceful|easy|normal|hard>} command into its
     * vanilla {@link Difficulty#getId()} ({@code 0..3}, matching {@link WorldMetaCodec}).
     * Mirrors {@code Commands.trimOptionalPrefix} (strips at most one leading {@code '/'} without
     * trimming whitespace) and returns {@code -1} for bare {@code /difficulty} queries, unknown or
     * uppercase literals, extra whitespace, or trailing tokens so vanilla {@code DifficultyCommand}
     * handles them and reports any real syntax error.
     */
    static int parseDifficultySetId(String cmd) {
        if (cmd == null) {
            return -1;
        }
        String bare = cmd.startsWith("/") ? cmd.substring(1) : cmd;
        if (!bare.startsWith("difficulty ")) {
            return -1;
        }
        String arg = bare.substring("difficulty ".length());
        return switch (arg) {
            case "peaceful" -> WorldMetaCodec.DIFFICULTY_PEACEFUL;
            case "easy" -> WorldMetaCodec.DIFFICULTY_EASY;
            case "normal" -> WorldMetaCodec.DIFFICULTY_NORMAL;
            case "hard" -> WorldMetaCodec.DIFFICULTY_HARD;
            default -> -1;
        };
    }

    /**
     * Returns {@code true} when {@code cmd} is a canonical {@code /difficulty <level>} command
     * whose target ID matches {@code currentId} ({@code 0..3}).
     */
    static boolean isIdempotentDifficulty(int currentId, String cmd) {
        int targetId = parseDifficultySetId(cmd);
        return targetId >= 0 && targetId == currentId;
    }

    /**
     * Makes {@code CMD_EXEC} {@code /difficulty <peaceful|easy|normal|hard>} idempotent on
     * Minecraft {@code 26.4.1}, where {@code DifficultyCommand.setDifficulty} throws
     * {@code ERROR_ALREADY_SAME_DIFFICULTY} (result {@code 0}) when the world is already at the
     * requested difficulty (for example {@code world.difficulty: normal} on a staged world, an
     * existing {@code --world} save, or a repeated scenario in a shared JVM). Returns {@code true}
     * only when the current world difficulty already matches; returns {@code false} so vanilla
     * {@code DifficultyCommand} executes and reports any real change, query, or error.
     */
    static boolean tryHandleIdempotentDifficulty(MinecraftServer srv, String cmd) {
        if (srv == null || cmd == null) {
            return false;
        }
        int targetId = parseDifficultySetId(cmd);
        if (targetId < 0) {
            return false;
        }
        WorldData data = srv.getWorldData();
        if (data == null) {
            return false;
        }
        Difficulty current = data.getDifficulty();
        return current != null && current.getId() == targetId;
    }

    private static int syncBlockSetShapeOverride(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 12 || outCap < 1) {
            return -1;
        }
        long blockHash = PlayerOpsCodec.le64(in, 0);
        int count = PlayerOpsCodec.le32(in, 8);
        if (blockHash == 0L || count < 0 || count > PlayerOpsCodec.BLOCK_SHAPE_MAX_BOXES
            || 12 + count * PlayerOpsCodec.BLOCK_SHAPE_BOX_BYTES != inLen) {
            out[0] = 0;
            return 1;
        }
        Block block = resolveBlockByHash(blockHash);
        if (!(block instanceof MarrowBlock mb)) {
            out[0] = 0;
            return 1;
        }
        if (count == 0) {
            mb.clearShapeOverride();
            MODIFIED_SHAPE_BLOCKS.remove(mb);
            out[0] = 1;
            return 1;
        }
        float[] coords = new float[count * 6];
        for (int i = 0; i < count; i++) {
            int base = 12 + i * PlayerOpsCodec.BLOCK_SHAPE_BOX_BYTES;
            float x0 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base));
            float y0 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base + 4));
            float z0 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base + 8));
            float x1 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base + 12));
            float y1 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base + 16));
            float z1 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base + 20));
            if (!isValidShapeBox(x0, y0, z0, x1, y1, z1)) {
                out[0] = 0;
                return 1;
            }
            int ci = i * 6;
            coords[ci] = x0;
            coords[ci + 1] = y0;
            coords[ci + 2] = z0;
            coords[ci + 3] = x1;
            coords[ci + 4] = y1;
            coords[ci + 5] = z1;
        }
        VoxelShape[] rotated = buildRotatedShapes(coords, count);
        mb.setShapeOverride(rotated);
        MODIFIED_SHAPE_BLOCKS.add(mb);
        out[0] = 1;
        return 1;
    }

    static boolean isValidShapeBox(float x0, float y0, float z0, float x1, float y1, float z1) {
        return Float.isFinite(x0) && Float.isFinite(y0) && Float.isFinite(z0)
            && Float.isFinite(x1) && Float.isFinite(y1) && Float.isFinite(z1)
            && x0 >= SHAPE_COORD_MIN && y0 >= SHAPE_COORD_MIN && z0 >= SHAPE_COORD_MIN
            && x1 <= SHAPE_COORD_MAX && y1 <= SHAPE_COORD_MAX && z1 <= SHAPE_COORD_MAX
            && x0 < x1 && y0 < y1 && z0 < z1;
    }

    /**
     * Rotates a north-facing box array clockwise around Y into {@code [NORTH, EAST, SOUTH, WEST]}
     * (matching {@code Direction.get2DDataValue()} order: 0=S, 1=W, 2=N, 3=E).
     */
    static float[] rotateBoxHorizontal(float x0, float y0, float z0, float x1, float y1, float z1, int cwSteps) {
        return switch (cwSteps & 3) {
            case 0 -> new float[] { x0, y0, z0, x1, y1, z1 }; // NORTH
            case 1 -> new float[] { 1.0f - z1, y0, x0, 1.0f - z0, y1, x1 }; // EAST
            case 2 -> new float[] { 1.0f - x1, y0, 1.0f - z1, 1.0f - x0, y1, 1.0f - z0 }; // SOUTH
            default -> new float[] { z0, y0, 1.0f - x1, z1, y1, 1.0f - x0 }; // WEST
        };
    }

    private static VoxelShape[] buildRotatedShapes(float[] coords, int count) {
        // Indexed by Direction.get2DDataValue(): 0=SOUTH(2), 1=WEST(3), 2=NORTH(0), 3=EAST(1).
        int[] stepsFor2d = { 2, 3, 0, 1 };
        VoxelShape[] out = new VoxelShape[4];
        for (int d = 0; d < 4; d++) {
            VoxelShape acc = Shapes.empty();
            for (int i = 0; i < count; i++) {
                int ci = i * 6;
                float[] r = rotateBoxHorizontal(
                    coords[ci], coords[ci + 1], coords[ci + 2],
                    coords[ci + 3], coords[ci + 4], coords[ci + 5],
                    stepsFor2d[d]
                );
                acc = Shapes.or(acc, Shapes.box(r[0], r[1], r[2], r[3], r[4], r[5]));
            }
            out[d] = acc.optimize();
        }
        return out;
    }

    // ---- Queued CMD_PLAYER_OP handlers (SUB_SPAWN_ENTITY_NBT, SUB_SET_ITEM_COOLDOWN) ----

    static boolean handleSetItemCooldown(
        Mc264Adapter adapter, ServerPlayer sp, byte[] payload, int offset, int length
    ) {
        if (adapter == null || sp == null || length != PlayerOpsCodec.SET_ITEM_COOLDOWN_CMD_BYTES) {
            return false;
        }
        long itemHash = PlayerOpsCodec.le64(payload, offset + 8);
        int ticks = PlayerOpsCodec.le32(payload, offset + 16);
        if (itemHash == 0L || ticks > PlayerOpsCodec.ITEM_COOLDOWN_MAX_TICKS) {
            return false;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            return false;
        }
        ItemStack probe = new ItemStack(item);
        ItemCooldowns cds = sp.getCooldowns();
        if (ticks <= 0) {
            cds.removeCooldown(cds.getCooldownGroup(probe));
        } else {
            cds.addCooldown(probe, ticks);
        }
        return true;
    }

    static int syncSpawnEntityNbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null
            || inLen < PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES || inLen > in.length
            || outCap < PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES
            || out.length < PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES) {
            return -1;
        }
        int snbtLen = PlayerOpsCodec.le32(in, 4);
        if (snbtLen < 0 || snbtLen > CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES
            || PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES + snbtLen != inLen) {
            return -1;
        }
        PlayerOpsCodec.putLe64(out, 0, 0L);
        if (!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(in, inLen)
            || srv == null || adapter == null || !srv.isSameThread()) {
            return PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 8));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 16));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        long typeHash = PlayerOpsCodec.le64(in, 32);
        Entity ent = spawnEntityNbt(
            srv, adapter, dim, x, y, z, typeHash,
            in, PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES, snbtLen,
            CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES
        );
        if (ent == null) {
            return PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES;
        }
        HostCoreRuntime rt = adapter.runtime();
        if (rt != null && rt.isEntityMirrorActive()) {
            adapter.streamSingleEntity(ent);
        }
        PlayerOpsCodec.putLe64(out, 0, Mc264Adapter.liveEntityId(ent.getId()));
        return PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES;
    }

    static boolean handleSpawnEntityNbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length
    ) {
        if (srv == null || adapter == null || payload == null || offset < 0
            || length < PlayerOpsCodec.SPAWN_ENTITY_NBT_HDR_BYTES
            || offset > payload.length - length) {
            return false;
        }
        int dim = PlayerOpsCodec.le32(payload, offset + 8);
        int snbtLen = PlayerOpsCodec.le32(payload, offset + 12);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 16));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 24));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 32));
        long typeHash = PlayerOpsCodec.le64(payload, offset + 40);
        long transientId = PlayerOpsCodec.le64(payload, offset + 48);
        if (snbtLen < 0 || snbtLen > PlayerOpsCodec.SNBT_MAX_BYTES
            || PlayerOpsCodec.SPAWN_ENTITY_NBT_HDR_BYTES + snbtLen != length) {
            return false;
        }
        Entity ent = spawnEntityNbt(
            srv, adapter, dim, x, y, z, typeHash,
            payload, offset + PlayerOpsCodec.SPAWN_ENTITY_NBT_HDR_BYTES, snbtLen,
            PlayerOpsCodec.SNBT_MAX_BYTES
        );
        if (ent == null) {
            return false;
        }
        if (transientId != 0L) {
            adapter.bindTransientEntity(srv, transientId, ent.getId());
        }
        return true;
    }

    private static Entity spawnEntityNbt(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int dim,
        double x,
        double y,
        double z,
        long typeHash,
        byte[] buf,
        int snbtOff,
        int snbtLen,
        int maxSnbtBytes
    ) {
        if (srv == null || adapter == null || buf == null || snbtOff < 0
            || snbtLen < 0 || snbtLen > maxSnbtBytes || snbtOff > buf.length - snbtLen
            || typeHash == 0L
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return null;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            return null;
        }
        BlockPos bp = BlockPos.containing(x, y, z);
        if (!lvl.isInWorldBounds(bp) || !lvl.hasChunk(bp.getX() >> 4, bp.getZ() >> 4)) {
            return null;
        }
        EntityType<?> type = resolveEntityTypeByHash(typeHash);
        if (!isAllowedSpawnEntityType(type)) {
            return null;
        }
        Identifier typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        if (typeKey == null || isForbiddenEntityId(typeKey.toString())) {
            return null;
        }
        CompoundTag tag = parseBoundedSnbt(
            buf, snbtOff, snbtLen, maxSnbtBytes,
            PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES, MAX_PARSED_ENTITY_NBT_BYTES
        );
        if (tag == null) {
            return null;
        }
        boolean wasEmpty = tag.isEmpty();
        int[] entityCount = { 1 };
        if (!sanitizeEntityTag(tag, typeKey.toString(), entityCount, 0)) {
            return null;
        }
        Entity ent;
        try {
            ent = EntityType.loadEntityRecursive(type, tag, lvl, EntitySpawnReason.TRIGGERED, e -> {
                e.setUUID(UUID.randomUUID());
                e.snapTo(x, y, z, e.getYRot(), e.getXRot());
                return e;
            });
        } catch (RuntimeException e) {
            return null;
        }
        if (ent == null) {
            return null;
        }
        if (wasEmpty && ent instanceof Mob mob) {
            mob.finalizeSpawn(lvl, lvl.getCurrentDifficultyAt(bp), EntitySpawnReason.TRIGGERED, null);
        }
        if (!lvl.tryAddFreshEntityWithPassengers(ent)) {
            return null;
        }
        return ent;
    }

    // ---- Bounded SNBT parsing & safety validators ----

    static String decodeStrictUtf8(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 0 || off > buf.length - len) {
            return null;
        }
        if (len == 0) {
            return "";
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(buf, off, len))
                .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    static CompoundTag parseBoundedSnbt(byte[] buf, int off, int len) {
        return parseBoundedSnbt(
            buf, off, len,
            PlayerOpsCodec.SNBT_MAX_BYTES,
            PlayerOpsCodec.SNBT_MAX_NODES,
            MAX_PARSED_NBT_BYTES
        );
    }

    static CompoundTag parseBoundedEntitySnbt(byte[] buf, int off, int len) {
        return parseBoundedSnbt(
            buf, off, len,
            CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES,
            PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES,
            MAX_PARSED_ENTITY_NBT_BYTES
        );
    }

    private static CompoundTag parseBoundedSnbt(
        byte[] buf, int off, int len, int maxBytes, int maxNodes, int maxParsedBytes
    ) {
        if (len < 0 || len > maxBytes) {
            return null;
        }
        String s = decodeStrictUtf8(buf, off, len);
        if (s == null) {
            return null;
        }
        String trimmed = s.trim();
        if (trimmed.isEmpty()) {
            return new CompoundTag();
        }
        if (!PlayerOpsCodec.checkSnbtLexicalBounds(trimmed, PlayerOpsCodec.SNBT_MAX_DEPTH)) {
            return null;
        }
        CompoundTag tag;
        try {
            tag = TagParser.parseCompoundFully(trimmed);
        } catch (CommandSyntaxException | RuntimeException e) {
            return null;
        }
        if (tag == null || !checkTagBudget(tag, PlayerOpsCodec.SNBT_MAX_DEPTH, maxNodes, maxParsedBytes)) {
            return null;
        }
        return tag;
    }

    /** Iterative depth, node-count, and byte-size audit on a parsed NBT {@link Tag}. */
    static boolean checkTagBudget(Tag root, int maxDepth, int maxNodes, int maxBytes) {
        if (root == null || root instanceof EndTag) {
            return false;
        }
        ArrayDeque<Tag> stack = new ArrayDeque<>();
        ArrayDeque<Integer> depths = new ArrayDeque<>();
        stack.push(root);
        depths.push(Integer.valueOf(1));
        int nodes = 0;
        long bytes = 0L;
        while (!stack.isEmpty()) {
            Tag cur = stack.pop();
            int depth = depths.pop().intValue();
            if (cur == null || cur instanceof EndTag || depth > maxDepth) {
                return false;
            }
            nodes++;
            if (nodes > maxNodes) {
                return false;
            }
            if (cur instanceof CompoundTag ct) {
                bytes += 48L;
                for (String k : ct.keySet()) {
                    bytes += 28L + 2L * k.length();
                    if (bytes > maxBytes) {
                        return false;
                    }
                    Tag child = ct.get(k);
                    if (child == null || child instanceof EndTag) {
                        return false;
                    }
                    stack.push(child);
                    depths.push(Integer.valueOf(depth + 1));
                }
            } else if (cur instanceof ListTag lt) {
                bytes += 36L;
                int sz = lt.size();
                if (nodes + sz > maxNodes) {
                    return false;
                }
                for (int i = 0; i < sz; i++) {
                    Tag child = lt.get(i);
                    if (child == null || child instanceof EndTag) {
                        return false;
                    }
                    stack.push(child);
                    depths.push(Integer.valueOf(depth + 1));
                }
            } else {
                bytes += Math.max(0, cur.sizeInBytes());
            }
            if (bytes > maxBytes) {
                return false;
            }
        }
        return true;
    }

    static boolean isForbiddenEntityId(String rawId) {
        if (rawId == null || rawId.isEmpty()) {
            return true;
        }
        String norm = rawId.indexOf(':') >= 0 ? rawId : "minecraft:" + rawId;
        return FORBIDDEN_ENTITY_IDS.contains(norm);
    }

    static boolean isForbiddenBlockEntityId(String rawId) {
        if (rawId == null || rawId.isEmpty()) {
            return false;
        }
        String norm = rawId.indexOf(':') >= 0 ? rawId : "minecraft:" + rawId;
        return FORBIDDEN_BLOCK_ENTITY_IDS.contains(norm);
    }

    private static boolean isAllowedSpawnEntityType(EntityType<?> type) {
        if (type == null || !type.canSummon()) {
            return false;
        }
        return type != EntityTypes.PLAYER
            && type != EntityTypes.COMMAND_BLOCK_MINECART
            && type != EntityTypes.SPAWNER_MINECART;
    }

    static boolean sanitizeEntityTag(CompoundTag tag, String forcedId, int[] totalEntities, int depth) {
        if (depth > PlayerOpsCodec.SNBT_MAX_PASSENGERS_TOTAL) {
            return false;
        }
        tag.putString("id", forcedId);
        tag.remove("UUID");
        tag.remove("Pos");
        if (tag.contains("Passengers")) {
            Tag rawPass = tag.get("Passengers");
            if (!(rawPass instanceof ListTag list)) {
                return false;
            }
            for (int i = 0; i < list.size(); i++) {
                Tag elem = list.get(i);
                if (!(elem instanceof CompoundTag ptag)) {
                    return false;
                }
                totalEntities[0]++;
                if (totalEntities[0] > PlayerOpsCodec.SNBT_MAX_PASSENGERS_TOTAL) {
                    return false;
                }
                String pid = ptag.getStringOr("id", "");
                if (isForbiddenEntityId(pid)) {
                    return false;
                }
                Identifier pKey = Identifier.tryParse(pid);
                if (pKey == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(pKey)) {
                    return false;
                }
                EntityType<?> pType = BuiltInRegistries.ENTITY_TYPE.getValue(pKey);
                if (!isAllowedSpawnEntityType(pType)) {
                    return false;
                }
                if (!sanitizeEntityTag(ptag, pKey.toString(), totalEntities, depth + 1)) {
                    return false;
                }
            }
        }
        return true;
    }

    static boolean containsMarrowWrapperKey(CompoundTag tag) {
        if (tag == null) {
            return false;
        }
        for (String k : tag.keySet()) {
            if (Mc264ItemDetails.isMarrowDataKey(k)) {
                return true;
            }
        }
        return false;
    }

    static boolean validateComponentPatchTag(CompoundTag patchTag) {
        for (String k : patchTag.keySet()) {
            String norm = k.startsWith("!") ? k.substring(1) : k;
            if (norm.indexOf(':') < 0) {
                norm = "minecraft:" + norm;
            }
            Tag val = patchTag.get(k);
            if ("minecraft:custom_data".equals(norm) && val instanceof CompoundTag cd) {
                if (containsMarrowWrapperKey(cd)) {
                    return false;
                }
            } else if ("minecraft:block_entity_data".equals(norm) && val instanceof CompoundTag bed) {
                if (isForbiddenBlockEntityId(bed.getStringOr("id", ""))) {
                    return false;
                }
            } else if ("minecraft:entity_data".equals(norm) && val instanceof CompoundTag ed) {
                String eid = ed.getStringOr("id", "");
                if (!eid.isEmpty() && isForbiddenEntityId(eid)) {
                    return false;
                }
            }
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private static Holder.Reference<Item> itemHolder(Item item) {
        return item.builtInRegistryHolder();
    }

    private static ServerPlayer findPlayer(MinecraftServer srv, int mcId) {
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp.getId() == mcId) {
                return sp;
            }
        }
        return null;
    }

    private static EntityType<?> resolveEntityTypeByHash(long hash) {
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            if (Mc264SpawnHooks.entityTypeHash(type) == hash) {
                return type;
            }
        }
        return null;
    }

    private static Block resolveBlockByHash(long hash) {
        for (Block block : BuiltInRegistries.BLOCK) {
            Identifier key = BuiltInRegistries.BLOCK.getKey(block);
            if (key != null && Xxh64.hash(key.toString()) == hash) {
                return block;
            }
        }
        return null;
    }
}
