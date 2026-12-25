package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.EndTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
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

    private static final Object OVERRIDE_LOCK = new Object();
    private static final Map<Item, DataComponentMap> ORIGINAL_ITEM_COMPONENTS = new IdentityHashMap<>();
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

    static void onItemCraftedBy(HostCoreRuntime runtime, ItemStack stack, Player player, long itemHash) {
        if (runtime == null || stack == null || stack.isEmpty() || !(player instanceof ServerPlayer sp)) {
            return;
        }
        if (sp.level().isClientSide() || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return;
        }
        int metaId = ad.internItemStackMeta(stack);
        BlockPos pos = sp.blockPosition();
        CraftContext prev = ACTIVE_CRAFT.get();
        CraftContext ctx = new CraftContext(stack);
        ACTIVE_CRAFT.set(ctx);
        try {
            runtime.dispatchItemUseLifecycle(
                sp.getId(),
                Mc264Adapter.dimensionId(sp.level()),
                pos.getX(), pos.getY(), pos.getZ(),
                0,
                sp.isShiftKeyDown(),
                sp.isCreative(),
                itemHash,
                stack.getCount(),
                metaId,
                HostCoreRuntime.EV_FLAG_ITEM_CRAFTED,
                0
            );
            if (ctx.stagedPatch != null) {
                stack.applyComponents(ctx.stagedPatch);
            }
        } finally {
            if (prev != null) {
                ACTIVE_CRAFT.set(prev);
            } else {
                ACTIVE_CRAFT.remove();
            }
        }
    }

    // ---- Cleanup / reversible restore ----

    /** Restores all runtime item default-component overrides, item runtime props, and block shape overrides. */
    static void resetAll() {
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

    // ---- Sync-op dispatcher (PlayerOpsCodec 20..27, server thread) ----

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
                syncItemSetDefaultComponents(adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_BLOCK_SET_SHAPE_OVERRIDE ->
                syncBlockSetShapeOverride(in, inLen, out, outCap);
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

    private static int syncPlayerItemCooldown(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (inLen != 16 || outCap < 4) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int pad = PlayerOpsCodec.le32(in, 4);
        long itemHash = PlayerOpsCodec.le64(in, 8);
        if (pad != 0 || itemHash == 0L) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        ServerPlayer sp = findPlayer(srv, mcId);
        Item item = adapter.resolveItemByHash(itemHash);
        if (sp == null || item == null || item == Items.AIR) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        float pct = sp.getCooldowns().getCooldownPercent(new ItemStack(item), 0.0f);
        if (!Float.isFinite(pct) || pct < 0.0f) {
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

    private static int internSnbt(
        MinecraftServer srv, Mc264Adapter adapter, int baseMetaId, int kind, byte[] buf, int off, int len
    ) {
        CompoundTag parsed = parseBoundedSnbt(buf, off, len);
        if (parsed == null) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (parsed.isEmpty()) {
            return baseMetaId;
        }
        DataComponentPatch patch;
        if (kind == PlayerOpsCodec.SNBT_ITEM_CUSTOM_DATA) {
            if (containsMarrowWrapperKey(parsed)) {
                return ComponentInternBridge.META_ID_INVALID;
            }
            patch = DataComponentPatch.builder()
                .set(DataComponents.CUSTOM_DATA, CustomData.of(parsed))
                .build();
        } else {
            if (!validateComponentPatchTag(parsed)) {
                return ComponentInternBridge.META_ID_INVALID;
            }
            RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, srv.registryAccess());
            DataResult<DataComponentPatch> dec = DataComponentPatch.CODEC.parse(ops, parsed);
            patch = dec.result().orElse(null);
            if (patch == null) {
                return ComponentInternBridge.META_ID_INVALID;
            }
            CustomData cd = patch.split().added().get(DataComponents.CUSTOM_DATA);
            if (cd != null && containsMarrowWrapperKey(cd.copyTag())) {
                return ComponentInternBridge.META_ID_INVALID;
            }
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
        if (pad != 0 || itemHash == 0L || (mask & ~PlayerOpsCodec.ITEM_RT_MASK) != 0 || enabledByte > 1) {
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

    private static int syncItemSetDefaultComponents(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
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
        if (pad != 0 || itemHash == 0L || (mask & ~PlayerOpsCodec.ITEM_DEFAULT_MASK) != 0 || alwaysEat > 1) {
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
        out[0] = (byte) (applyItemDefaultComponents(item, mask, maxStack, nutrition, saturation, alwaysEat != 0) ? 1 : 0);
        return 1;
    }

    static boolean applyItemDefaultComponents(
        Item item, int mask, int maxStack, int nutrition, float saturation, boolean canAlwaysEat
    ) {
        if (item == null || item == Items.AIR) {
            return false;
        }
        Holder.Reference<Item> ref = itemHolder(item);
        if (ref == null || !ref.isBound() || !ref.areComponentsBound()) {
            return false;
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
            ORIGINAL_ITEM_COMPONENTS.putIfAbsent(item, current);
            DataComponentMap.Builder b = DataComponentMap.builder().addAll(current);
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0) {
                b.set(DataComponents.MAX_STACK_SIZE, Integer.valueOf(maxStack));
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FOOD) != 0) {
                b.set(DataComponents.FOOD, new FoodProperties(nutrition, saturation, canAlwaysEat));
            }
            ref.bindComponents(b.build());
            return true;
        }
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

    static boolean handleSpawnEntityNbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length
    ) {
        if (srv == null || adapter == null || payload == null
            || length < PlayerOpsCodec.SPAWN_ENTITY_NBT_HDR_BYTES) {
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
            || PlayerOpsCodec.SPAWN_ENTITY_NBT_HDR_BYTES + snbtLen != length
            || typeHash == 0L
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return false;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            return false;
        }
        BlockPos bp = BlockPos.containing(x, y, z);
        if (!lvl.isInWorldBounds(bp) || !lvl.hasChunk(bp.getX() >> 4, bp.getZ() >> 4)) {
            return false;
        }
        EntityType<?> type = resolveEntityTypeByHash(typeHash);
        if (!isAllowedSpawnEntityType(type)) {
            return false;
        }
        Identifier typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        if (typeKey == null) {
            return false;
        }
        CompoundTag tag = parseBoundedSnbt(payload, offset + PlayerOpsCodec.SPAWN_ENTITY_NBT_HDR_BYTES, snbtLen);
        if (tag == null) {
            return false;
        }
        boolean wasEmpty = tag.isEmpty();
        int[] entityCount = { 1 };
        if (!sanitizeEntityTag(tag, typeKey.toString(), entityCount, 0)) {
            return false;
        }
        Entity ent;
        try {
            ent = EntityType.loadEntityRecursive(type, tag, lvl, EntitySpawnReason.TRIGGERED, e -> {
                e.setUUID(UUID.randomUUID());
                e.snapTo(x, y, z, e.getYRot(), e.getXRot());
                return e;
            });
        } catch (RuntimeException e) {
            return false;
        }
        if (ent == null) {
            return false;
        }
        if (wasEmpty && ent instanceof Mob mob) {
            mob.finalizeSpawn(lvl, lvl.getCurrentDifficultyAt(bp), EntitySpawnReason.TRIGGERED, null);
        }
        if (!lvl.tryAddFreshEntityWithPassengers(ent)) {
            return false;
        }
        if (transientId != 0L) {
            adapter.bindTransientEntity(srv, transientId, ent.getId());
        }
        return true;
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
        if (len < 0 || len > PlayerOpsCodec.SNBT_MAX_BYTES) {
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
        if (tag == null || !checkTagBudget(tag, PlayerOpsCodec.SNBT_MAX_DEPTH, PlayerOpsCodec.SNBT_MAX_NODES, MAX_PARSED_NBT_BYTES)) {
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

    private static boolean sanitizeEntityTag(CompoundTag tag, String forcedId, int[] totalEntities, int depth) {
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
