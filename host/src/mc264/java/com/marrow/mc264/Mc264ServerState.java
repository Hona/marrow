package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;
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

    private static final double DROPPED_ITEM_RADIUS = 16.0;
    private static final double DROPPED_ITEM_RADIUS_SQR = DROPPED_ITEM_RADIUS * DROPPED_ITEM_RADIUS;
    private static final int MAX_DROPPED_ITEMS = 64;
    private static final int MAX_LEVEL_ID_CHARS = 256;

    private Mc264ServerState() {}

    static void publish(MinecraftServer srv, HostCoreRuntime runtime) {
        if (srv == null || runtime == null || !runtime.isAgentEnabled() || !runtime.isInitialized()) {
            return;
        }
        runtime.publishServerStateJson(encode(srv));
    }

    static String encode(MinecraftServer srv) {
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
            appendPlayer(sb, player);
        }
        sb.append(",\"dropped_items\":[");
        if (player != null) {
            appendDroppedItems(sb, player);
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String resolveLevelId(MinecraftServer srv) {
        if (srv.getWorldData() != null) {
            String name = srv.getWorldData().getLevelName();
            if (name != null && !name.isBlank()) {
                return capLevelId(name);
            }
        }
        Path root = srv.getWorldPath(LevelResource.ROOT);
        if (root != null) {
            Path fileName = root.toAbsolutePath().normalize().getFileName();
            if (fileName != null) {
                return capLevelId(fileName.toString());
            }
        }
        return "";
    }

    private static String capLevelId(String raw) {
        if (raw.length() <= MAX_LEVEL_ID_CHARS) {
            return raw;
        }
        int end = MAX_LEVEL_ID_CHARS;
        if (Character.isHighSurrogate(raw.charAt(end - 1))) {
            end--;
        }
        return raw.substring(0, end);
    }

    private static void appendPlayer(StringBuilder sb, ServerPlayer p) {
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
        appendStack(sb, carried);
        sb.append(",\"inventory\":[");
        if (inv != null) {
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
                sb.append(",\"count\":").append(stack.getCount()).append('}');
            }
        }
        sb.append("],\"open_menu\":");
        appendOpenMenu(sb, p, inv);
        sb.append('}');
    }

    private static final int OPEN_MENU_JSON_BUDGET = 40_000;
    private static final int OPEN_MENU_MAX_SLOTS = 512;

    private static void appendOpenMenu(StringBuilder sb, ServerPlayer p, Inventory inv) {
        AbstractContainerMenu menu = p.containerMenu;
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
        sb.append(",\"is_player_inventory\":").append(menu == p.inventoryMenu);
        sb.append(",\"type\":");
        if (typeId != null) {
            HostCoreRuntime.appendJsonString(sb, typeId);
        } else {
            sb.append("null");
        }
        sb.append(",\"slot_count\":").append(slotCount);
        sb.append(",\"carried\":");
        appendStack(sb, menu.getCarried());
        sb.append(",\"slots\":[");
        boolean first = true;
        boolean truncated = false;
        for (int i = 0; i < slotCount; i++) {
            if (sb.length() - startLen > OPEN_MENU_JSON_BUDGET) {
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
            sb.append('}');
        }
        sb.append(']');
        if (truncated) {
            sb.append(",\"slots_truncated\":true");
        }
        sb.append('}');
    }

    private static void appendDroppedItems(StringBuilder sb, ServerPlayer player) {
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
            sb.append("{\"id\":");
            HostCoreRuntime.appendJsonString(sb, itemId(stack));
            sb.append(",\"count\":").append(stack.getCount());
            sb.append(",\"pos\":[");
            appendFinite(sb, ent.getX());
            sb.append(',');
            appendFinite(sb, ent.getY());
            sb.append(',');
            appendFinite(sb, ent.getZ());
            sb.append("]}");
        }
    }

    static void appendStack(StringBuilder sb, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            sb.append("{\"id\":\"minecraft:air\",\"count\":0}");
            return;
        }
        sb.append("{\"id\":");
        HostCoreRuntime.appendJsonString(sb, itemId(stack));
        sb.append(",\"count\":").append(stack.getCount()).append('}');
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
