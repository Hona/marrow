package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDetailsCodec;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.ToLongFunction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;

/**
 * Server-safe serializer for {@code agent.server_state_json} ({@code GET /state} {@code "server"}).
 *
 * <p>References zero client-only classes so it loads and runs cleanly on dedicated servers as well
 * as integrated singleplayer servers.
 */
final class Mc264ServerState {

    /** Sentinel returned by read-only {@code meta_id} lookups when a valid patch is not interned. */
    static final long META_ID_ABSENT = -1L;
    static final int MAX_CUSTOM_NAME_CHARS = 256;
    static final int MAX_ENCHANTMENTS = ItemDetailsCodec.MAX_ENCHANTMENTS;

    private static final long MAX_U32 = 0xFFFF_FFFFL;
    private static final double DROPPED_ITEM_RADIUS = 16.0;
    private static final double DROPPED_ITEM_RADIUS_SQR = DROPPED_ITEM_RADIUS * DROPPED_ITEM_RADIUS;
    private static final int MAX_DROPPED_ITEMS = 64;
    private static final int MAX_LEVEL_ID_CHARS = 256;
    private static final int OPEN_MENU_JSON_BUDGET = 40_000;
    private static final int OPEN_MENU_TOTAL_BUDGET = 48_000;
    private static final int OPEN_MENU_MAX_SLOTS = 512;

    private Mc264ServerState() {}

    static void publish(MinecraftServer srv, HostCoreRuntime runtime, ToLongFunction<ItemStack> metaLookup) {
        if (srv == null || runtime == null || !runtime.isAgentEnabled() || !runtime.isInitialized()) {
            return;
        }
        runtime.publishServerStateJson(encode(srv, metaLookup));
    }

    static String encode(MinecraftServer srv, ToLongFunction<ItemStack> metaLookup) {
        String levelId = resolveLevelId(srv);
        List<ServerPlayer> players = srv.getPlayerList() != null ? srv.getPlayerList().getPlayers() : List.of();
        int playerCount = players.size();
        ServerPlayer player = playerCount > 0 ? players.get(0) : null;

        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"level_id\":");
        HostCoreRuntime.appendJsonString(sb, levelId);
        sb.append(",\"tick\":").append(srv.getTickCount());
        sb.append(",\"player_count\":").append(playerCount);
        sb.append(",\"player\":");
        if (player == null) {
            sb.append("null");
        } else {
            appendPlayer(sb, player, metaLookup);
        }
        sb.append(",\"dropped_items\":[");
        if (player != null) {
            appendDroppedItems(sb, player, metaLookup);
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String resolveLevelId(MinecraftServer srv) {
        if (srv.getWorldData() != null) {
            String name = srv.getWorldData().getLevelName();
            if (name != null && !name.isBlank()) {
                return capChars(name, MAX_LEVEL_ID_CHARS);
            }
        }
        Path root = srv.getWorldPath(LevelResource.ROOT);
        if (root != null) {
            Path fileName = root.toAbsolutePath().normalize().getFileName();
            if (fileName != null) {
                return capChars(fileName.toString(), MAX_LEVEL_ID_CHARS);
            }
        }
        return "";
    }

    static String capChars(String raw, int maxChars) {
        if (raw.length() <= maxChars) {
            return raw;
        }
        int end = maxChars;
        if (end > 0 && Character.isHighSurrogate(raw.charAt(end - 1))) {
            end--;
        }
        return raw.substring(0, end);
    }

    private static void appendPlayer(StringBuilder sb, ServerPlayer p, ToLongFunction<ItemStack> metaLookup) {
        Inventory inv = p.getInventory();
        GameType mode = p.gameMode();
        String modeName = mode != null ? mode.getName().toLowerCase(Locale.ROOT) : "survival";
        ItemStack carried = p.containerMenu != null ? p.containerMenu.getCarried() : ItemStack.EMPTY;

        sb.append("{\"pos\":[");
        appendFinite(sb, p.getX());
        sb.append(',');
        appendFinite(sb, p.getY());
        sb.append(',');
        appendFinite(sb, p.getZ());
        sb.append("],\"yaw\":");
        appendFinite(sb, p.getYRot());
        sb.append(",\"pitch\":");
        appendFinite(sb, p.getXRot());
        sb.append(",\"game_mode\":");
        HostCoreRuntime.appendJsonString(sb, modeName);
        sb.append(",\"health\":");
        appendFinite(sb, p.getHealth());
        sb.append(",\"food\":").append(p.getFoodData() != null ? p.getFoodData().getFoodLevel() : 0);
        sb.append(",\"flying\":").append(p.getAbilities() != null && p.getAbilities().flying);
        sb.append(",\"selected_slot\":").append(inv != null ? inv.getSelectedSlot() : 0);
        sb.append(",\"carried\":");
        appendStack(sb, carried, metaLookup);
        sb.append(",\"inventory\":[");
        appendInventory(sb, inv, metaLookup);
        sb.append("],\"open_menu\":");
        appendOpenMenu(sb, p.containerMenu, p.containerMenu == p.inventoryMenu, inv, metaLookup);
        sb.append('}');
    }

    static void appendInventory(StringBuilder sb, Container inv, ToLongFunction<ItemStack> metaLookup) {
        if (inv == null) {
            return;
        }
        int size = inv.getContainerSize();
        boolean first = true;
        for (int slot = 0; slot < size; slot++) {
            ItemStack stack = inv.getItem(slot);
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"slot\":").append(slot).append(",\"id\":");
            HostCoreRuntime.appendJsonString(sb, itemId(stack));
            sb.append(",\"count\":").append(stack.getCount());
            appendStackComponents(sb, stack, metaLookup);
            sb.append('}');
        }
    }

    static void appendOpenMenu(
        StringBuilder sb,
        AbstractContainerMenu menu,
        boolean isPlayerInventory,
        Container inv,
        ToLongFunction<ItemStack> metaLookup
    ) {
        if (menu == null) {
            sb.append("null");
            return;
        }
        String typeId = null;
        try {
            MenuType<?> type = menu.getType();
            if (type != null) {
                Identifier key = BuiltInRegistries.MENU.getKey(type);
                if (key != null) {
                    typeId = key.toString();
                }
            }
        } catch (UnsupportedOperationException ignored) {
            // Unregistered menus such as InventoryMenu throw from getType().
        }
        int slotCount = Math.min(menu.slots.size(), OPEN_MENU_MAX_SLOTS);
        int startLen = sb.length();
        sb.append("{\"container_id\":").append(menu.containerId);
        sb.append(",\"state_id\":").append(menu.getStateId());
        sb.append(",\"is_player_inventory\":").append(isPlayerInventory);
        sb.append(",\"type\":");
        if (typeId != null) {
            HostCoreRuntime.appendJsonString(sb, typeId);
        } else {
            sb.append("null");
        }
        sb.append(",\"slot_count\":").append(slotCount);
        sb.append(",\"carried\":");
        appendStack(sb, menu.getCarried(), metaLookup);
        sb.append(",\"slots\":[");
        boolean first = true;
        boolean truncated = false;
        for (int i = 0; i < slotCount; i++) {
            if (sb.length() - startLen > OPEN_MENU_JSON_BUDGET || sb.length() > OPEN_MENU_TOTAL_BUDGET) {
                truncated = true;
                break;
            }
            Slot slot = menu.slots.get(i);
            if (slot == null) {
                continue;
            }
            ItemStack stack = slot.getItem();
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            first = false;
            Slot.Section sec = slot.getSection();
            sb.append("{\"index\":").append(i);
            sb.append(",\"item\":");
            HostCoreRuntime.appendJsonString(sb, itemId(stack));
            sb.append(",\"count\":").append(stack.getCount());
            sb.append(",\"section\":").append(sec != null ? sec.ordinal() : 1);
            sb.append(",\"player_inv\":").append(inv != null && slot.container == inv);
            BundleContents bc = stack.get(DataComponents.BUNDLE_CONTENTS);
            if (bc != null) {
                sb.append(",\"bundle_size\":").append(bc.size());
                sb.append(",\"bundle_selected\":").append(bc.getSelectedItemIndex());
            }
            appendStackComponents(sb, stack, metaLookup);
            sb.append('}');
        }
        sb.append(']');
        if (truncated) {
            sb.append(",\"slots_truncated\":true");
        }
        sb.append('}');
    }

    private static void appendDroppedItems(
        StringBuilder sb,
        ServerPlayer player,
        ToLongFunction<ItemStack> metaLookup
    ) {
        ServerLevel level = player.level();
        if (level == null) {
            return;
        }
        AABB box = AABB.ofSize(
            player.position(),
            DROPPED_ITEM_RADIUS * 2.0,
            DROPPED_ITEM_RADIUS * 2.0,
            DROPPED_ITEM_RADIUS * 2.0);
        List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class, box);
        int emitted = 0;
        for (int i = 0; i < items.size() && emitted < MAX_DROPPED_ITEMS; i++) {
            ItemEntity ent = items.get(i);
            if (ent == null || !ent.isAlive() || ent.distanceToSqr(player) > DROPPED_ITEM_RADIUS_SQR) {
                continue;
            }
            ItemStack stack = ent.getItem();
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            if (emitted > 0) {
                sb.append(',');
            }
            emitted++;
            appendDroppedItem(sb, stack, ent.getX(), ent.getY(), ent.getZ(), metaLookup);
        }
    }

    static void appendDroppedItem(
        StringBuilder sb,
        ItemStack stack,
        double x,
        double y,
        double z,
        ToLongFunction<ItemStack> metaLookup
    ) {
        sb.append("{\"id\":");
        HostCoreRuntime.appendJsonString(sb, itemId(stack));
        sb.append(",\"count\":").append(stack.getCount());
        appendStackComponents(sb, stack, metaLookup);
        sb.append(",\"pos\":[");
        appendFinite(sb, x);
        sb.append(',');
        appendFinite(sb, y);
        sb.append(',');
        appendFinite(sb, z);
        sb.append("]}");
    }

    static void appendStack(StringBuilder sb, ItemStack stack, ToLongFunction<ItemStack> metaLookup) {
        if (stack == null || stack.isEmpty()) {
            sb.append("{\"id\":\"minecraft:air\",\"count\":0}");
            return;
        }
        sb.append("{\"id\":");
        HostCoreRuntime.appendJsonString(sb, itemId(stack));
        sb.append(",\"count\":").append(stack.getCount());
        appendStackComponents(sb, stack, metaLookup);
        sb.append('}');
    }

    /**
     * Appends additive, bounded component fields ({@code meta_id}, {@code damage},
     * {@code enchantments}, {@code custom_name}) for a non-empty {@link ItemStack}.
     *
     * <p>{@code meta_id} is emitted as an unsigned 32-bit integer: {@code 0} for an empty patch,
     * the live interned ID when {@code metaLookup} finds one, or {@code 4294967295} when invalid or
     * uninternable. It is omitted when a valid non-empty patch is not currently interned so reads
     * never mutate the intern table or falsely match {@code meta_id == 0}.
     */
    static void appendStackComponents(StringBuilder sb, ItemStack stack, ToLongFunction<ItemStack> metaLookup) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        long metaId;
        if (stack.getComponentsPatch().isEmpty()) {
            metaId = 0L;
        } else if (metaLookup != null) {
            metaId = metaLookup.applyAsLong(stack);
        } else {
            metaId = META_ID_ABSENT;
        }
        if (metaId >= 0L && metaId <= MAX_U32) {
            sb.append(",\"meta_id\":").append(metaId);
        }
        if (stack.isDamageableItem() || stack.has(DataComponents.DAMAGE)) {
            int damage;
            if (stack.has(DataComponents.MAX_DAMAGE)) {
                damage = stack.getDamageValue();
            } else {
                Integer raw = stack.get(DataComponents.DAMAGE);
                damage = raw != null ? Math.max(0, raw.intValue()) : 0;
            }
            sb.append(",\"damage\":").append(damage);
        }
        appendEnchantments(sb, stack.get(DataComponents.ENCHANTMENTS));
        Component customName = stack.get(DataComponents.CUSTOM_NAME);
        if (customName != null) {
            String raw = customName.getString(MAX_CUSTOM_NAME_CHARS + 1);
            sb.append(",\"custom_name\":");
            HostCoreRuntime.appendJsonString(sb, capChars(raw != null ? raw : "", MAX_CUSTOM_NAME_CHARS));
        }
    }

    private static void appendEnchantments(StringBuilder sb, ItemEnchantments ench) {
        if (ench == null || ench.isEmpty()) {
            return;
        }
        if (ench.size() == 1) {
            for (Holder<Enchantment> holder : ench.keySet()) {
                String id = enchantmentId(holder);
                int level = holder != null ? ench.getLevel(holder) : 0;
                if (id != null && level > 0) {
                    sb.append(",\"enchantments\":{");
                    HostCoreRuntime.appendJsonString(sb, id);
                    sb.append(':').append(level).append('}');
                }
                return;
            }
            return;
        }
        TreeMap<String, Integer> sorted = null;
        for (Holder<Enchantment> holder : ench.keySet()) {
            String id = enchantmentId(holder);
            if (id == null) {
                continue;
            }
            int level = ench.getLevel(holder);
            if (level <= 0) {
                continue;
            }
            if (sorted == null) {
                sorted = new TreeMap<>();
            }
            sorted.put(id, Integer.valueOf(level));
            if (sorted.size() > MAX_ENCHANTMENTS) {
                sorted.pollLastEntry();
            }
        }
        if (sorted == null || sorted.isEmpty()) {
            return;
        }
        sb.append(",\"enchantments\":{");
        boolean first = true;
        for (Map.Entry<String, Integer> entry : sorted.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            HostCoreRuntime.appendJsonString(sb, entry.getKey());
            sb.append(':').append(entry.getValue().intValue());
        }
        sb.append('}');
    }

    private static String enchantmentId(Holder<Enchantment> holder) {
        if (holder == null) {
            return null;
        }
        Optional<ResourceKey<Enchantment>> key = holder.unwrapKey();
        if (key.isEmpty()) {
            return null;
        }
        return key.get().identifier().toString();
    }

    static String itemId(ItemStack stack) {
        Identifier key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return key != null ? key.toString() : "minecraft:air";
    }

    static void appendFinite(StringBuilder sb, double value) {
        if (!Double.isFinite(value) || value == 0.0) {
            sb.append("0.0");
            return;
        }
        sb.append(value);
    }
}
