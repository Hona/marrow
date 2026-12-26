package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.marrow.bridge.MarrowFoodDataAccess;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HudBridgeCodec;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PackSyncCodec;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ScreenMetaCodec;
import com.marrow.hostcore.ScreenMetaCodec.ScreenFrame;
import com.marrow.hostcore.VersionPolicy;
import com.marrow.hostcore.WorldMetaCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.KeybindContents;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.StrictJsonParser;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.players.PlayerList;
import net.minecraft.stats.StatFormatter;
import net.minecraft.stats.Stats;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Portal;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleTypeVisitor;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Common (dedicated-server-safe) Minecraft {@code 26.4.1} bridge for extended player vitals,
 * {@code GameRules}, world-border/spawn-protection bounds, Ender Chest revision/slot reads,
 * custom statistics, {@code EFF_FLAG_ALLOW_ALWAYS_EAT}, and {@link HostAbi#CMD_PLAYER_OP}.
 *
 * <p>Contains zero client-only references so {@code DedicatedServerTest} passes cleanly.
 */
public final class Mc264PlayerOps {
    private static final int MEM1_MAGIC = 0x314D_454D;
    private static final int MEM1_HEADER_BYTES = 16;
    private static final int MEM1_PLAYER_EXT_HEADER_BYTES = 4;
    private static final int MEM1_TARGET_BATCH_BYTES = 61440;

    private static volatile Set<Identifier> alwaysEatEffects = Collections.emptySet();
    private static volatile Set<Identifier> preventTeleportEffects = Collections.emptySet();
    private static final ThreadLocal<int[]> LOCAL_USE_BLOCK_DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    private final HostCoreRuntime runtime;
    private final Int2LongOpenHashMap gameRuleHashes = new Int2LongOpenHashMap();
    private final Int2LongOpenHashMap dimBoundsHashes = new Int2LongOpenHashMap();
    private final IntOpenHashSet seenDims = new IntOpenHashSet();
    private final IdentityHashMap<PlayerEnderChestContainer, Long> enderChestOwners = new IdentityHashMap<>();
    private final Long2LongOpenHashMap enderChestRevs = new Long2LongOpenHashMap();
    private final Long2LongOpenHashMap publishedEnderChestRevs = new Long2LongOpenHashMap();
    private final Int2ObjectOpenHashMap<OpenMenuEntry> openMenus = new Int2ObjectOpenHashMap<>();
    private final ConcurrentHashMap<UUID, Long> screenPeers = new ConcurrentHashMap<>();
    private int lastScreenToken;
    private boolean pendingUseValid;
    private int pendingUsePlayerId;
    private int pendingUseDim;
    private int pendingUseX;
    private int pendingUseY;
    private int pendingUseZ;
    private final Long2ObjectOpenHashMap<Block> blocksByHash = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Identifier> customStatsByHash = new Long2ObjectOpenHashMap<>();
    private final ArrayList<RuleEntry> ruleScratch = new ArrayList<>(64);
    private byte[] metaScratch;
    private int cachedBlockRegSize = -1;
    private int cachedCustomStatRegSize = -1;

    private record RuleEntry(long hash, int value, int kind) {}

    Mc264PlayerOps(HostCoreRuntime runtime) {
        this.runtime = runtime;
    }

    private byte[] ensureMetaScratch() {
        if (metaScratch == null) {
            metaScratch = new byte[WorldMetaCodec.MAX_RECORD_BYTES];
        }
        return metaScratch;
    }

    /** Registers loaded {@code MCST} custom statistics into {@code BuiltInRegistries.CUSTOM_STAT} before freeze. */
    int registerCustomStats(McntDefs.CustomStatDef[] defs) {
        if (defs == null || defs.length == 0) {
            return 0;
        }
        int count = 0;
        for (McntDefs.CustomStatDef sd : defs) {
            Identifier parsed = Identifier.tryParse(sd.id());
            if (parsed == null) {
                runtime.diagnostics().warn("MCNT_STAT_ID", "Skipping invalid custom stat ID: " + sd.id());
                continue;
            }
            StatFormatter fmt = switch (sd.formatter()) {
                case McntDefs.STAT_FMT_DIVIDE_BY_TEN -> StatFormatter.DIVIDE_BY_TEN;
                case McntDefs.STAT_FMT_DISTANCE -> StatFormatter.DISTANCE;
                case McntDefs.STAT_FMT_TIME -> StatFormatter.TIME;
                default -> StatFormatter.DEFAULT;
            };
            if (!BuiltInRegistries.CUSTOM_STAT.containsKey(parsed)) {
                Registry.register(BuiltInRegistries.CUSTOM_STAT, parsed, parsed);
                count++;
            }
            Stats.CUSTOM.get(parsed, fmt);
        }
        if (count > 0) {
            cachedCustomStatRegSize = -1;
        }
        return count;
    }

    /** Registers loaded {@code MGRL} custom game rules into {@code BuiltInRegistries.GAME_RULE} before freeze. */
    int registerGameRules(McntDefs.GameRuleDef[] defs) {
        if (defs == null || defs.length == 0) {
            return 0;
        }
        int count = 0;
        for (McntDefs.GameRuleDef rd : defs) {
            Identifier parsed = Identifier.tryParse(rd.id());
            if (parsed == null) {
                runtime.diagnostics().warn("MCNT_GAMERULE_ID", "Skipping invalid custom game rule ID: " + rd.id());
                continue;
            }
            if (BuiltInRegistries.GAME_RULE.containsKey(parsed)) {
                continue;
            }
            net.minecraft.world.level.gamerules.GameRuleCategory cat = switch (rd.category()) {
                case McntDefs.GAME_RULE_CAT_PLAYER -> net.minecraft.world.level.gamerules.GameRuleCategory.PLAYER;
                case McntDefs.GAME_RULE_CAT_MOBS -> net.minecraft.world.level.gamerules.GameRuleCategory.MOBS;
                case McntDefs.GAME_RULE_CAT_SPAWNING -> net.minecraft.world.level.gamerules.GameRuleCategory.SPAWNING;
                case McntDefs.GAME_RULE_CAT_DROPS -> net.minecraft.world.level.gamerules.GameRuleCategory.DROPS;
                case McntDefs.GAME_RULE_CAT_UPDATES -> net.minecraft.world.level.gamerules.GameRuleCategory.UPDATES;
                case McntDefs.GAME_RULE_CAT_CHAT -> net.minecraft.world.level.gamerules.GameRuleCategory.CHAT;
                default -> net.minecraft.world.level.gamerules.GameRuleCategory.MISC;
            };
            if (rd.kind() == McntDefs.GAME_RULE_KIND_BOOL) {
                GameRule<Boolean> rule = new GameRule<>(
                    cat,
                    net.minecraft.world.level.gamerules.GameRuleType.BOOL,
                    net.minecraft.commands.arguments.BooleanArgument.INSTANCE,
                    GameRuleTypeVisitor::visitBoolean,
                    com.mojang.serialization.Codec.BOOL,
                    b -> Boolean.TRUE.equals(b) ? 1 : 0,
                    Boolean.valueOf(rd.defaultValue() != 0),
                    net.minecraft.world.flag.FeatureFlagSet.of()
                );
                Registry.register(BuiltInRegistries.GAME_RULE, parsed, rule);
                count++;
            } else if (rd.kind() == McntDefs.GAME_RULE_KIND_INT) {
                net.minecraft.advancements.predicates.MinMaxBounds.Bounds<Integer> bounds =
                    net.minecraft.advancements.predicates.MinMaxBounds.Bounds.between(
                        Integer.valueOf(rd.minValue()),
                        Integer.valueOf(rd.maxValue())
                    );
                GameRule<Integer> rule = new GameRule<>(
                    cat,
                    net.minecraft.world.level.gamerules.GameRuleType.INT,
                    new net.minecraft.commands.arguments.IntegerArgument(bounds),
                    GameRuleTypeVisitor::visitInteger,
                    net.minecraft.util.ExtraCodecs.inRange(com.mojang.serialization.Codec.INT, bounds.asRange()),
                    Integer::intValue,
                    Integer.valueOf(rd.defaultValue()),
                    net.minecraft.world.flag.FeatureFlagSet.of()
                );
                Registry.register(BuiltInRegistries.GAME_RULE, parsed, rule);
                count++;
            }
        }
        return count;
    }

    /** Rebuilds the zero-tax set of {@code EffectDef} IDs carrying {@link McntDefs#EFF_FLAG_ALLOW_ALWAYS_EAT}. */
    void refreshAlwaysEatEffects(McntDefs.EffectDef[] defs) {
        if (defs == null || defs.length == 0) {
            alwaysEatEffects = Collections.emptySet();
            preventTeleportEffects = Collections.emptySet();
            return;
        }
        Set<Identifier> next = null;
        Set<Identifier> nextNoTp = null;
        for (McntDefs.EffectDef ed : defs) {
            if (ed == null) continue;
            if ((ed.flags & McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT) != 0) {
                Identifier id = Identifier.tryParse(ed.id);
                if (id != null) {
                    if (next == null) next = new HashSet<>();
                    next.add(id);
                }
            }
            if ((ed.flags & McntDefs.EFF_FLAG_PREVENT_TELEPORT) != 0) {
                Identifier id = Identifier.tryParse(ed.id);
                if (id != null) {
                    if (nextNoTp == null) nextNoTp = new HashSet<>();
                    nextNoTp.add(id);
                }
            }
        }
        alwaysEatEffects = next != null ? Set.copyOf(next) : Collections.emptySet();
        preventTeleportEffects = nextNoTp != null ? Set.copyOf(nextNoTp) : Collections.emptySet();
    }

    boolean hasPreventTeleportEffect(Identifier id) {
        return id != null && preventTeleportEffects.contains(id);
    }

    /**
     * Zero-FFM head-veto hook for {@code Enderman.teleport(DDD)Z}, {@code Shulker.teleportSomewhere()Z},
     * and {@code TeleportRandomlyConsumeEffect.apply}. Returns {@code true} to cancel the teleport.
     */
    public static boolean shouldPreventTeleport(net.minecraft.world.entity.LivingEntity entity) {
        Set<Identifier> blocked = preventTeleportEffects;
        if (blocked.isEmpty() || entity == null) {
            return false;
        }
        for (MobEffectInstance inst : entity.getActiveEffects()) {
            Optional<ResourceKey<MobEffect>> key = inst.getEffect().unwrapKey();
            if (key.isPresent() && blocked.contains(key.get().identifier())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Zero-FFM head-veto hook for {@code ThrownEnderpearl.onHit(HitResult)}. Discards the pearl
     * server-side without teleporting, dealing fall damage, or spawning an endermite when its owner
     * carries an active {@link McntDefs#EFF_FLAG_PREVENT_TELEPORT} effect.
     */
    public static boolean shouldPreventEnderPearlHit(
        net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl pearl
    ) {
        if (preventTeleportEffects.isEmpty() || pearl == null || pearl.level().isClientSide()) {
            return false;
        }
        if (pearl.getOwner() instanceof net.minecraft.world.entity.LivingEntity owner
            && shouldPreventTeleport(owner)) {
            pearl.discard();
            return true;
        }
        return false;
    }

    boolean hasAlwaysEatEffect(Identifier id) {
        return id != null && alwaysEatEffects.contains(id);
    }

    /**
     * Head-veto hook on {@code Player.canEat(boolean)}. Returns {@code true} (forcing {@code canEat}
     * to return {@code true}) when the player has any active effect with {@code EFF_FLAG_ALLOW_ALWAYS_EAT}.
     */
    public static boolean shouldAllowAlwaysEat(Player player) {
        Set<Identifier> allowed = alwaysEatEffects;
        if (allowed.isEmpty() || player == null) {
            return false;
        }
        for (MobEffectInstance inst : player.getActiveEffects()) {
            Optional<ResourceKey<MobEffect>> key = inst.getEffect().unwrapKey();
            if (key.isPresent() && allowed.contains(key.get().identifier())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tail hook on {@code SimpleContainer.setChanged()} and {@code SimpleContainer.removeItemNoUpdate(int)}.
     * Fast-exits on non-Ender-Chest containers and bumps the owning player's monotonic revision.
     */
    public static void onSimpleContainerChanged(SimpleContainer container) {
        if (!(container instanceof PlayerEnderChestContainer ec)) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return;
        }
        MinecraftServer srv = ad.currentServer();
        if (srv == null || !srv.isSameThread()) {
            return;
        }
        ad.playerOps().bumpEnderChest(ec);
    }

    private void bumpEnderChest(PlayerEnderChestContainer ec) {
        Long eidObj = enderChestOwners.get(ec);
        if (eidObj == null) {
            return;
        }
        long eid = eidObj.longValue();
        long prev = enderChestRevs.get(eid);
        long next = prev <= 0L ? 1L : prev + 1L;
        enderChestRevs.put(eid, next);
    }

    /** Reads {@code FoodData.exhaustionLevel} via the injected {@link MarrowFoodDataAccess} interface. */
    public static float readExhaustion(FoodData foodData) {
        if (foodData instanceof MarrowFoodDataAccess acc) {
            float v = acc.marrow$getExhaustion();
            return Float.isFinite(v) && v >= 0.0f ? v : 0.0f;
        }
        return 0.0f;
    }

    /** Writes {@code FoodData.exhaustionLevel} via the injected {@link MarrowFoodDataAccess} interface. */
    public static boolean writeExhaustion(FoodData foodData, float value) {
        if (!(foodData instanceof MarrowFoodDataAccess acc) || !Float.isFinite(value)) {
            return false;
        }
        float clamped = Math.max(0.0f, Math.min(40.0f, value));
        acc.marrow$setExhaustion(clamped);
        return true;
    }

    /** Maps a {@link PermissionSet} to vanilla's {@code 0..=4} command permission level. */
    public static int permissionLevel(PermissionSet permissions) {
        if (permissions == null) {
            return 0;
        }
        return permissions.hasPermission(Permissions.COMMANDS_OWNER) ? 4
            : permissions.hasPermission(Permissions.COMMANDS_ADMIN) ? 3
            : permissions.hasPermission(Permissions.COMMANDS_GAMEMASTER) ? 2
            : permissions.hasPermission(Permissions.COMMANDS_MODERATOR) ? 1
            : 0;
    }

    /** Publishes {@code MEM1_FLAG_HAS_PLAYER_EXT} records for {@code players}. */
    void publishPlayerExt(
        List<? extends Player> players,
        byte[] buf,
        int tick,
        int sourceFlags,
        MinecraftServer srv
    ) {
        int pCount = Math.min(players.size(), PlayerInvSync.MAX_PLAYERS);
        if (pCount <= 0) {
            return;
        }
        int maxPerBatch = (MEM1_TARGET_BATCH_BYTES - MEM1_HEADER_BYTES - MEM1_PLAYER_EXT_HEADER_BYTES)
            / PlayerInvSync.PLAYER_EXT_RECORD_BYTES;
        if (maxPerBatch <= 0) {
            return;
        }
        PlayerList playerList = srv != null ? srv.getPlayerList() : null;
        int idx = 0;
        while (idx < pCount) {
            int n = Math.min(maxPerBatch, pCount - idx);
            int pos = MEM1_HEADER_BYTES + MEM1_PLAYER_EXT_HEADER_BYTES;
            int written = 0;
            for (int i = 0; i < n; i++) {
                Player p = players.get(idx + i);
                if (p == null) {
                    continue;
                }
                long eid = Mc264Adapter.liveEntityId(p.getId());
                FoodData fd = p.getFoodData();
                boolean hasExh = fd instanceof MarrowFoodDataAccess;
                float exh = hasExh ? readExhaustion(fd) : 0.0f;
                float eye = p.getEyeHeight();
                int perm = permissionLevel(p.permissions());
                int extFlags = 0;
                if (hasExh) {
                    extFlags |= PlayerInvSync.PLAYER_EXT_FLAG_HAS_EXHAUSTION;
                }
                if (playerList != null && p instanceof ServerPlayer sp && playerList.isOp(sp.nameAndId())) {
                    extFlags |= PlayerInvSync.PLAYER_EXT_FLAG_IS_OP;
                }
                if (shouldAllowAlwaysEat(p)) {
                    extFlags |= PlayerInvSync.PLAYER_EXT_FLAG_CAN_ALWAYS_EAT;
                }
                float fall = Double.isFinite(p.fallDistance) && p.fallDistance > 0.0
                    ? (float) Math.min(p.fallDistance, Float.MAX_VALUE)
                    : 0.0f;
                int w = PlayerInvSync.encodePlayerExtRecord(buf, pos, eid, exh, eye, perm, extFlags, fall);
                if (w > 0) {
                    pos += w;
                    written++;
                }
            }
            if (written > 0) {
                PlayerOpsCodec.putLe32(buf, 0, MEM1_MAGIC);
                PlayerOpsCodec.putLe16(buf, 4, sourceFlags | PlayerInvSync.MEM1_FLAG_HAS_PLAYER_EXT);
                PlayerOpsCodec.putLe16(buf, 6, 0);
                PlayerOpsCodec.putLe32(buf, 8, 0);
                PlayerOpsCodec.putLe32(buf, 12, tick);
                PlayerOpsCodec.putLe16(buf, MEM1_HEADER_BYTES, written);
                PlayerOpsCodec.putLe16(buf, MEM1_HEADER_BYTES + 2, 0);
                runtime.publishEntityMirrorBatch(buf, 0, pos);
            }
            idx += n;
        }
    }

    /** Tracks a joining player's Ender Chest and publishes its initial revision ({@code >= 1}). */
    void onPlayerJoin(ServerPlayer player) {
        if (player == null) {
            return;
        }
        screenPeers.putIfAbsent(player.getUUID(), serverTick(player) + VersionPolicy.handshakeTimeoutTicks());
        long eid = Mc264Adapter.liveEntityId(player.getId());
        PlayerEnderChestContainer ec = player.getEnderChestInventory();
        if (ec != null) {
            enderChestOwners.put(ec, Long.valueOf(eid));
            if (enderChestRevs.get(eid) <= 0L) {
                enderChestRevs.put(eid, 1L);
            }
            if (runtime.isWorldReadActive()) {
                publishEnderChestRevIfDirty(eid);
            }
        }
    }

    /** Untracks a leaving player's Ender Chest and clears its mirrored revision. */
    void onPlayerLeave(ServerPlayer player) {
        if (player == null) {
            return;
        }
        int pid = player.getId();
        openMenus.remove(pid);
        screenPeers.remove(player.getUUID());
        if (pendingUseValid && pendingUsePlayerId == pid) {
            endUseItemOn();
        }
        long eid = Mc264Adapter.liveEntityId(pid);
        PlayerEnderChestContainer ec = player.getEnderChestInventory();
        if (ec != null) {
            enderChestOwners.remove(ec);
        }
        enderChestRevs.remove(eid);
        if (publishedEnderChestRevs.remove(eid) != 0L && runtime.isWorldReadActive()) {
            byte[] buf = ensureMetaScratch();
            int len = WorldMetaCodec.encodeEnderChestRev(buf, 0, eid, 0L);
            if (len > 0) {
                runtime.publishWorldMetaRecord(buf, 0, len);
            }
        }
    }

    /** Resets change-tracking hashes when {@code WorldRead} deactivates or world meta is cleared. */
    void resetPublishedMeta() {
        gameRuleHashes.clear();
        dimBoundsHashes.clear();
        seenDims.clear();
        publishedEnderChestRevs.clear();
    }

    /** Reusable per-player server-side vanilla container menu state (server thread only). */
    private static final class OpenMenuEntry {
        boolean vanillaOpen;
        boolean hasPos;
        int containerId;
        int vanillaGen;
        int menuSeq;
        int screenToken;
        int dim;
        int x;
        int y;
        int z;
    }

    private static int nextMenuSeq(int cur) {
        int next = cur + 1;
        return next == 0 ? 1 : next;
    }

    private static int nextVanillaGen(int cur) {
        return (cur <= 0 || cur >= 0x7FFF_FFFF) ? 1 : cur + 1;
    }

    private OpenMenuEntry getOrCreateOpenMenu(int playerId) {
        OpenMenuEntry e = openMenus.get(playerId);
        if (e == null) {
            e = new OpenMenuEntry();
            openMenus.put(playerId, e);
        }
        return e;
    }

    /** Scopes the clicked block position across a single vanilla {@code ServerPlayerGameMode.useItemOn}. */
    void beginUseItemOn(int playerId, int dim, int x, int y, int z) {
        pendingUseValid = true;
        pendingUsePlayerId = playerId;
        pendingUseDim = dim;
        pendingUseX = x;
        pendingUseY = y;
        pendingUseZ = z;
    }

    /** Clears any scoped {@code useItemOn} block position when {@code useItemOn} exits. */
    void endUseItemOn() {
        pendingUseValid = false;
        pendingUsePlayerId = 0;
    }

    /** Returns {@code true} when the scoped {@code useItemOn} hint matches the given tuple. */
    boolean hasPendingUseItemOn(int playerId, int dim, int x, int y, int z) {
        return pendingUseValid
            && pendingUsePlayerId == playerId
            && pendingUseDim == dim
            && pendingUseX == x
            && pendingUseY == y
            && pendingUseZ == z;
    }

    /** Returns {@code true} when a scoped {@code useItemOn} hint is currently active. */
    boolean isPendingUseItemOnValid() {
        return pendingUseValid;
    }

    /** Records a newly initialized non-inventory vanilla {@code AbstractContainerMenu} for {@code player}. */
    void onInitMenu(ServerPlayer player, AbstractContainerMenu menu) {
        if (player == null || menu == null || menu == player.inventoryMenu) {
            return;
        }
        int pid = player.getId();
        boolean hasPos = false;
        int dim = player.level() != null ? Mc264Adapter.dimensionId(player.level()) : 0;
        int x = 0;
        int y = 0;
        int z = 0;
        Inventory inv = player.getInventory();
        Container ender = player.getEnderChestInventory();
        Container lastSeen = null;
        for (int i = 0, n = menu.slots.size(); i < n; i++) {
            Slot slot = menu.slots.get(i);
            if (slot == null) {
                continue;
            }
            Container sc = slot.container;
            if (sc == null || sc == lastSeen || sc == inv || sc == ender) {
                continue;
            }
            lastSeen = sc;
            if (sc instanceof BlockEntity be && !be.isRemoved() && be.getLevel() instanceof ServerLevel sl) {
                BlockPos bp = be.getBlockPos();
                if (bp != null) {
                    hasPos = true;
                    dim = Mc264Adapter.dimensionId(sl);
                    x = bp.getX();
                    y = bp.getY();
                    z = bp.getZ();
                    break;
                }
            }
        }
        if (!hasPos && pendingUseValid && pendingUsePlayerId == pid) {
            hasPos = true;
            dim = pendingUseDim;
            x = pendingUseX;
            y = pendingUseY;
            z = pendingUseZ;
        }
        recordVanillaMenuOpen(pid, menu.containerId, hasPos, dim, x, y, z);
    }

    /** Package-private core of {@link #onInitMenu} for direct unit testing without a live server. */
    void recordVanillaMenuOpen(int playerId, int containerId, boolean hasPos, int dim, int x, int y, int z) {
        OpenMenuEntry e = getOrCreateOpenMenu(playerId);
        e.vanillaOpen = true;
        e.hasPos = hasPos;
        e.containerId = containerId & 0xFFFF;
        e.vanillaGen = nextVanillaGen(e.vanillaGen);
        e.menuSeq = nextMenuSeq(e.menuSeq);
        e.dim = dim;
        e.x = hasPos ? x : 0;
        e.y = hasPos ? y : 0;
        e.z = hasPos ? z : 0;
    }

    /** Clears a player's active vanilla container menu and bumps their invalidation sequence. */
    void onCloseContainer(ServerPlayer player) {
        if (player == null) {
            return;
        }
        recordMenuClosed(player.getId());
    }

    /** Package-private core of {@link #onCloseContainer} and {@link #onPlayerDie}. */
    void recordMenuClosed(int playerId) {
        OpenMenuEntry e = getOrCreateOpenMenu(playerId);
        e.vanillaOpen = false;
        e.hasPos = false;
        e.containerId = 0;
        e.dim = 0;
        e.x = 0;
        e.y = 0;
        e.z = 0;
        e.screenToken = 0;
        e.menuSeq = nextMenuSeq(e.menuSeq);
    }

    /** Invalidates any tracked open menu when {@code player} dies. */
    void onPlayerDie(ServerPlayer player) {
        if (player == null) {
            return;
        }
        recordMenuClosed(player.getId());
    }

    /** Clears the old player's tracked menu and invalidates the respawned player's menu state. */
    void onPlayerRespawn(ServerPlayer newPlayer, ServerPlayer oldPlayer) {
        if (oldPlayer != null && (newPlayer == null || oldPlayer.getId() != newPlayer.getId())) {
            int oldId = oldPlayer.getId();
            openMenus.remove(oldId);
            if (pendingUseValid && pendingUsePlayerId == oldId) {
                endUseItemOn();
            }
        }
        if (newPlayer != null) {
            recordMenuClosed(newPlayer.getId());
        }
    }

    private static long serverTick(ServerPlayer player) {
        MinecraftServer srv = player.level() != null ? player.level().getServer() : null;
        return srv != null ? Integer.toUnsignedLong(srv.getTickCount()) : 0L;
    }

    /** Remembers that the game of {@code player} can show mod screens. It may say so while they still join. */
    void onScreenClient(ServerPlayer player) {
        screenPeers.put(player.getUUID(), Long.MAX_VALUE);
    }

    /** Whether the game of {@code player} can show mod screens, or joined so recently that it may still say so. */
    private boolean canShowScreens(ServerPlayer player) {
        Long until = screenPeers.get(player.getUUID());
        return until != null && !VersionPolicy.isHandshakeExpired(serverTick(player), until);
    }

    /** Strictly decodes one 32-byte {@link PlayerOpsCodec#SUB_SCREEN} command payload, or {@code null}. */
    static ScreenFrame decodeScreenCommand(int subFlags, byte[] payload, int offset, int length, int token) {
        if (payload == null || offset < 0 || length != PlayerOpsCodec.SCREEN_CMD_BYTES
            || offset > payload.length - length || (subFlags & ~1) != 0
            || PlayerOpsCodec.le16(payload, offset + 10) != 0) {
            return null;
        }
        boolean open = subFlags == 1;
        int screenId = PlayerOpsCodec.le16(payload, offset + 8);
        int dim = PlayerOpsCodec.le32(payload, offset + 12);
        long pos64 = PlayerOpsCodec.le64(payload, offset + 16);
        long ownerModHash = PlayerOpsCodec.le64(payload, offset + 24);
        if (open ? screenId >= ScreenMetaCodec.BUILTIN_SCREEN_MIN
            : (screenId != 0 || dim != 0 || pos64 != 0L || ownerModHash != 0L)) {
            return null;
        }
        return new ScreenFrame(open, open ? token : 0, screenId, dim, pos64, ownerModHash);
    }

    private boolean handleScreen(ServerPlayer sp, int subFlags, byte[] payload, int offset, int length) {
        ScreenFrame parsed = decodeScreenCommand(subFlags, payload, offset, length, 0);
        if (parsed == null) {
            return false;
        }
        if (sp.connection == null || !canShowScreens(sp)) {
            return true;
        }
        int token = parsed.open() ? recordScreenOpened(sp.getId()) : 0;
        if (!parsed.open()) {
            OpenMenuEntry e = openMenus.get(sp.getId());
            if (e != null) {
                e.screenToken = 0;
            }
        }
        ScreenFrame frame = parsed.open()
            ? new ScreenFrame(true, token, parsed.screenId(), parsed.dim(), parsed.pos64(), parsed.ownerModHash())
            : parsed;
        sp.connection.send(new ClientboundCustomPayloadPacket(
            new MarrowPayload(MarrowPayload.typeFor(PackSyncCodec.CHANNEL_SCREEN), frame.encode())
        ));
        return true;
    }

    /** Remembers a mod screen sent to {@code playerId} and returns its non-zero token. */
    int recordScreenOpened(int playerId) {
        lastScreenToken = nextMenuSeq(lastScreenToken);
        getOrCreateOpenMenu(playerId).screenToken = lastScreenToken;
        return lastScreenToken;
    }

    /**
     * Invalidates the mod screen of {@code playerId} once their game has closed it. A late answer about an
     * older screen changes nothing.
     */
    void onScreenClosed(int playerId, int token) {
        OpenMenuEntry e = openMenus.get(playerId);
        if (e != null && token != 0 && e.screenToken == token) {
            e.screenToken = 0;
            e.menuSeq = nextMenuSeq(e.menuSeq);
        }
    }

    /** Clears all tracked per-player open-menu entries across a world load. */
    void onWorldLoad() {
        openMenus.clear();
        endUseItemOn();
    }

    /** Strictly read-only, zero-allocation handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_OPEN_MENU}. */
    private int syncPlayerOpenMenu(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != PlayerOpsCodec.PLAYER_OPEN_MENU_REQ_BYTES
            || outCap < PlayerOpsCodec.PLAYER_OPEN_MENU_RESP_BYTES) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null || sp.isRemoved()) {
            return 0;
        }
        AbstractContainerMenu menu = sp.containerMenu;
        boolean liveVanilla = menu != null && menu != sp.inventoryMenu;
        int liveCid = liveVanilla ? (menu.containerId & 0xFFFF) : 0;
        int fallbackDim = (liveVanilla && sp.level() != null) ? Mc264Adapter.dimensionId(sp.level()) : 0;
        boolean screens = canShowScreens(sp);
        int n = encodeTrackedOpenMenu(sp.getId(), liveVanilla, liveCid, fallbackDim, !screens, out, outCap);
        if (n > 0 && screens) {
            out[0] |= (byte) PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_SCREENS;
        }
        return n;
    }

    /** Package-private read-only encoder shared with {@link #syncPlayerOpenMenu}. */
    int encodeTrackedOpenMenu(
        int playerId,
        boolean liveVanilla,
        int liveContainerId,
        int fallbackDim,
        byte[] out,
        int outCap
    ) {
        return encodeTrackedOpenMenu(playerId, liveVanilla, liveContainerId, fallbackDim, false, out, outCap);
    }

    /**
     * Package-private strictly read-only encoder. When {@code expireScreen} is {@code true} and a remote
     * mod-screen token is still recorded, reports the next sequence without mutating {@link OpenMenuEntry}
     * so {@link PlayerOpsCodec#SYNC_OP_PLAYER_OPEN_MENU} stays side-effect-free during Forecast/Coalesce.
     */
    int encodeTrackedOpenMenu(
        int playerId,
        boolean liveVanilla,
        int liveContainerId,
        int fallbackDim,
        boolean expireScreen,
        byte[] out,
        int outCap
    ) {
        OpenMenuEntry e = openMenus.get(playerId);
        int menuSeq = e != null ? e.menuSeq : 0;
        if (expireScreen && e != null && e.screenToken != 0) {
            menuSeq = nextMenuSeq(menuSeq);
        }
        if (!liveVanilla) {
            return PlayerOpsCodec.encodePlayerOpenMenu(out, 0, outCap, 0, 0, 0, menuSeq, 0, 0, 0, 0);
        }
        int cid = liveContainerId & 0xFFFF;
        if (e != null && e.vanillaOpen && e.containerId == cid) {
            int flags = PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN
                | (e.hasPos ? PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_HAS_POS : 0);
            return PlayerOpsCodec.encodePlayerOpenMenu(
                out, 0, outCap, flags, e.containerId, e.vanillaGen, menuSeq, e.dim, e.x, e.y, e.z
            );
        }
        return PlayerOpsCodec.encodePlayerOpenMenu(
            out, 0, outCap, PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN,
            cid, 1, menuSeq, fallbackDim, 0, 0, 0
        );
    }

    /** Clears all server-scoped state on server stop. */
    void onServerStop() {
        resetPublishedMeta();
        enderChestOwners.clear();
        enderChestRevs.clear();
        openMenus.clear();
        screenPeers.clear();
        endUseItemOn();
    }

    /** Clears static hooks when the adapter detaches. */
    void onDetach() {
        onServerStop();
        alwaysEatEffects = Collections.emptySet();
        preventTeleportEffects = Collections.emptySet();
    }

    /** Synchronizes change-tracked per-dimension {@code GameRules}, bounds, and Ender Chest revisions. */
    void syncServerMeta(MinecraftServer srv) {
        if (srv == null || !runtime.isWorldReadActive()) {
            return;
        }
        byte[] buf = ensureMetaScratch();
        seenDims.clear();
        DedicatedServer ded = srv instanceof DedicatedServer d ? d : null;
        boolean dedHasOps = ded != null && !ded.getPlayerList().getOps().isEmpty();
        int dedRadius = ded != null ? Math.max(0, ded.spawnProtectionRadius()) : 0;

        for (ServerLevel level : srv.getAllLevels()) {
            int dim = Mc264Adapter.dimensionId(level);
            seenDims.add(dim);
            syncDimGameRules(level, dim, buf);
            syncDimBounds(level, dim, dedHasOps, dedRadius, buf);
        }
        // Prune unloaded dimensions from local hash caches (WorldInfo remove already clears native side).
        gameRuleHashes.keySet().removeIf(d -> !seenDims.contains(d));
        dimBoundsHashes.keySet().removeIf(d -> !seenDims.contains(d));
        seenDims.clear();

        // Bind any newly respawned/joined ServerPlayer Ender Chest and publish dirty revisions.
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            long eid = Mc264Adapter.liveEntityId(sp.getId());
            PlayerEnderChestContainer ec = sp.getEnderChestInventory();
            if (ec == null) {
                continue;
            }
            Long prevOwner = enderChestOwners.get(ec);
            if (prevOwner == null || prevOwner.longValue() != eid) {
                enderChestOwners.put(ec, Long.valueOf(eid));
                long prevRev = enderChestRevs.get(eid);
                enderChestRevs.put(eid, prevRev <= 0L ? 1L : prevRev + 1L);
            }
            publishEnderChestRevIfDirty(eid);
        }
    }

    private void publishEnderChestRevIfDirty(long eid) {
        long rev = enderChestRevs.get(eid);
        if (rev <= 0L || publishedEnderChestRevs.get(eid) == rev) {
            return;
        }
        byte[] buf = ensureMetaScratch();
        int len = WorldMetaCodec.encodeEnderChestRev(buf, 0, eid, rev);
        if (len > 0 && runtime.publishWorldMetaRecord(buf, 0, len)) {
            publishedEnderChestRevs.put(eid, rev);
        }
    }

    private void syncDimGameRules(ServerLevel level, int dim, byte[] buf) {
        GameRules rules = level.getGameRules();
        if (rules == null) {
            return;
        }
        ruleScratch.clear();
        rules.visitGameRuleTypes(new GameRuleTypeVisitor() {
            @Override
            public void visitBoolean(GameRule<Boolean> rule) {
                Identifier id = rule.getIdentifier();
                if (id == null) {
                    return;
                }
                Boolean v = rules.get(rule);
                ruleScratch.add(new RuleEntry(
                    Xxh64.hash(id.toString()),
                    Boolean.TRUE.equals(v) ? 1 : 0,
                    WorldMetaCodec.GAME_RULE_KIND_BOOL
                ));
            }

            @Override
            public void visitInteger(GameRule<Integer> rule) {
                Identifier id = rule.getIdentifier();
                if (id == null) {
                    return;
                }
                Integer v = rules.get(rule);
                ruleScratch.add(new RuleEntry(
                    Xxh64.hash(id.toString()),
                    v != null ? v.intValue() : 0,
                    WorldMetaCodec.GAME_RULE_KIND_INT
                ));
            }
        });
        long digest = 0x9E37_79B9_7F4A_7C15L ^ ruleScratch.size();
        for (int i = 0; i < ruleScratch.size(); i++) {
            RuleEntry e = ruleScratch.get(i);
            long mix = e.hash() ^ (Integer.toUnsignedLong(e.value()) * 0xBF58_476D_1CE4_E5B9L) ^ ((long) e.kind() << 56);
            digest = Long.rotateLeft(digest ^ mix, 27) * 0x94D0_49BB_1331_11EBL + 0x52DCE729L;
        }
        if (gameRuleHashes.containsKey(dim) && gameRuleHashes.get(dim) == digest) {
            return;
        }
        int total = ruleScratch.size();
        int idx = 0;
        boolean first = true;
        boolean allOk = true;
        do {
            int n = Math.min(WorldMetaCodec.GAME_RULES_MAX_BATCH, total - idx);
            int flags = first ? WorldMetaCodec.GAME_RULES_FLAG_REPLACE : 0;
            WorldMetaCodec.encodeGameRulesHeader(buf, 0, dim, n, flags);
            for (int i = 0; i < n; i++) {
                RuleEntry e = ruleScratch.get(idx + i);
                WorldMetaCodec.encodeGameRuleEntry(
                    buf,
                    WorldMetaCodec.GAME_RULES_SET_HEADER_BYTES + i * WorldMetaCodec.GAME_RULE_ENTRY_BYTES,
                    e.hash(),
                    e.value(),
                    e.kind()
                );
            }
            int len = WorldMetaCodec.GAME_RULES_SET_HEADER_BYTES + n * WorldMetaCodec.GAME_RULE_ENTRY_BYTES;
            if (!runtime.publishWorldMetaRecord(buf, 0, len)) {
                allOk = false;
                break;
            }
            first = false;
            idx += n;
        } while (idx < total);
        if (allOk) {
            gameRuleHashes.put(dim, digest);
        }
    }

    private void syncDimBounds(ServerLevel level, int dim, boolean dedHasOps, int dedRadius, byte[] buf) {
        WorldBorder wb = level.getWorldBorder();
        if (wb == null) {
            return;
        }
        int flags = 0;
        int sx = 0;
        int sz = 0;
        int radius = 0;
        if (dedHasOps && dedRadius > 0) {
            LevelData.RespawnData rd = level.getRespawnData();
            if (rd != null && level.dimension() == rd.dimension()) {
                BlockPos sp = rd.pos();
                if (sp != null) {
                    flags = WorldMetaCodec.DIM_BOUNDS_FLAG_SPAWN_PROT_ACTIVE;
                    sx = sp.getX();
                    sz = sp.getZ();
                    radius = dedRadius;
                }
            }
        }
        int len = WorldMetaCodec.encodeDimBoundsSet(
            buf, 0, dim, flags,
            wb.getMinX(), wb.getMinZ(), wb.getMaxX(), wb.getMaxZ(),
            level.getMinY(), level.getHeight(),
            sx, sz, radius
        );
        if (len <= 0) {
            return;
        }
        long h = Xxh64.hash(buf, 0, len, 0L);
        if (dimBoundsHashes.containsKey(dim) && dimBoundsHashes.get(dim) == h) {
            return;
        }
        if (runtime.publishWorldMetaRecord(buf, 0, len)) {
            dimBoundsHashes.put(dim, h);
        }
    }

    private static ServerPlayer findPlayerByMcId(MinecraftServer srv, int mcId) {
        if (srv == null || mcId == 0) {
            return null;
        }
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp.getId() == mcId) {
                return sp;
            }
        }
        return null;
    }

    /** Executes one {@link HostAbi#CMD_PLAYER_OP} record on the server thread. */
    boolean handlePlayerOp(MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (srv == null || length < HostAbi.CMD_PLAYER_OP_MIN_BYTES) {
            return false;
        }
        int subOp = PlayerOpsCodec.le16(payload, offset);
        int subFlags = PlayerOpsCodec.le16(payload, offset + 2);
        int mcId = PlayerOpsCodec.le32(payload, offset + 4);
        if (subOp == PlayerOpsCodec.SUB_MESSAGE) {
            return handleMessage(srv, mcId, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SPAWN_XP_ORB) {
            return adapter.xpOrbBridge().handleSpawnXpOrb(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SPAWN_PARTICLE) {
            return adapter.entityInspect().handleSpawnParticle(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_DROP_ITEM_EX) {
            return adapter.entityInspect().handleDropItemEx(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_HEAL) {
            return adapter.entityInspect().handleEntityHeal(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_SET_FIRE) {
            return adapter.entityInspect().handleEntitySetFire(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_KNOCKBACK) {
            return adapter.entityInspect().handleEntityKnockback(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SPAWN_PROJECTILE) {
            return Mc264ThrownItem.handleSpawnProjectile(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_JIGSAW_POOL_ADD) {
            return Mc264WorldgenAdditions.handleJigsawPoolAdd(srv, payload, offset, length, Mc264Adapter.activeDiagnostics());
        }
        if (subOp == PlayerOpsCodec.SUB_SPAWN_ENTITY_NBT) {
            return Mc264WorldOps.handleSpawnEntityNbt(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SET_CONTAINER_LOOT_TABLE) {
            return Mc264EntityCombat.handleSetContainerLootTable(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SET_SPAWNER_ENTITY) {
            return Mc264SpawnerOps.handleSetSpawnerEntity(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SET_SIGN_TEXT) {
            return Mc264SignOps.handleSetSignText(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_EMIT_GAME_EVENT) {
            return Mc264EntityCombat.handleEmitGameEvent(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_SET_AABB) {
            return Mc264EntityCombat.handleEntitySetAabb(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_SET_PICK_ITEM) {
            return Mc264EntityCombat.handleEntitySetPickItem(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_SET_INVULN_TIME) {
            return Mc264Projectiles.handleSetInvulnTime(srv, adapter, payload, offset, length);
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null) {
            // Player disconnected between hook emission and drain; treat as consumed.
            return true;
        }
        return switch (subOp) {
            case PlayerOpsCodec.SUB_SCREEN -> handleScreen(sp, subFlags, payload, offset, length);
            case PlayerOpsCodec.SUB_SET_ITEM_COOLDOWN ->
                Mc264WorldOps.handleSetItemCooldown(adapter, sp, payload, offset, length);
            case PlayerOpsCodec.SUB_PLAYER_RESET_ATTACK_STRENGTH -> {
                if (length != 8) yield false;
                sp.resetAttackStrengthTicker();
                yield true;
            }
            case PlayerOpsCodec.SUB_ADD_EXHAUSTION -> {
                if (length != 12) {
                    yield false;
                }
                float delta = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 8));
                if (Float.isFinite(delta) && delta > 0.0f) {
                    sp.causeFoodExhaustion(delta);
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_SET_FOOD -> {
                if (length != 20) {
                    yield false;
                }
                int mask = subFlags;
                if ((mask & ~PlayerOpsCodec.FOOD_MASK_ALL) != 0 || (mask & PlayerOpsCodec.FOOD_MASK_FIELDS) == 0) {
                    yield false;
                }
                int food = PlayerOpsCodec.le32(payload, offset + 8);
                float sat = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 12));
                float exh = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 16));
                boolean isAdd = (mask & PlayerOpsCodec.FOOD_MASK_ADD) != 0;
                FoodData fd = sp.getFoodData();
                if ((mask & PlayerOpsCodec.FOOD_MASK_FOOD) != 0) {
                    long nf = isAdd ? ((long) fd.getFoodLevel() + food) : food;
                    if (isAdd || (food >= 0 && food <= 20)) {
                        fd.setFoodLevel((int) Math.max(0L, Math.min(20L, nf)));
                    }
                }
                if ((mask & PlayerOpsCodec.FOOD_MASK_SATURATION) != 0 && Float.isFinite(sat)) {
                    if (isAdd) {
                        float cap = fd.getFoodLevel();
                        fd.setSaturation(Math.max(0.0f, Math.min(cap, fd.getSaturationLevel() + sat)));
                    } else if (sat >= 0.0f) {
                        fd.setSaturation(Math.min(20.0f, sat));
                    }
                }
                if ((mask & PlayerOpsCodec.FOOD_MASK_EXHAUSTION) != 0 && Float.isFinite(exh)) {
                    float next = isAdd ? (readExhaustion(fd) + exh) : exh;
                    if (isAdd || exh >= 0.0f) {
                        writeExhaustion(fd, next);
                    }
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_HEAL -> {
                if (length != 12) {
                    yield false;
                }
                float amount = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 8));
                if (Float.isFinite(amount) && amount > 0.0f) {
                    sp.heal(Math.min(amount, sp.getMaxHealth()));
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_SET_HEALTH -> {
                if (length != 12) {
                    yield false;
                }
                float health = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 8));
                if (Float.isFinite(health) && health >= 0.0f) {
                    sp.setHealth(Math.min(health, sp.getMaxHealth()));
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_CLEAR_EFFECTS -> {
                if (length != 8) {
                    yield false;
                }
                sp.removeAllEffects();
                yield true;
            }
            case PlayerOpsCodec.SUB_CLEAR_FIRE -> {
                if (length != 8) {
                    yield false;
                }
                sp.clearFire();
                yield true;
            }
            case PlayerOpsCodec.SUB_SWING -> {
                if (length != 12) {
                    yield false;
                }
                int handCode = payload[offset + 8] & 0xFF;
                if (handCode > PlayerOpsCodec.HAND_OFF) {
                    yield false;
                }
                InteractionHand hand = handCode == PlayerOpsCodec.HAND_OFF
                    ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                ItemStack held = sp.getItemInHand(hand);
                SwingAnimation anim = held != null ? held.getInteractAnimation() : null;
                sp.swing(hand, anim != null ? anim : SwingAnimation.DEFAULT, true);
                yield true;
            }
            case PlayerOpsCodec.SUB_AWARD_STAT -> {
                if (length != 24) {
                    yield false;
                }
                int statType = payload[offset + 8] & 0xFF;
                int amount = PlayerOpsCodec.le32(payload, offset + 12);
                long targetHash = PlayerOpsCodec.le64(payload, offset + 16);
                if (amount > 0 && targetHash != 0L) {
                    awardStat(sp, adapter, statType, targetHash, amount);
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_GRANT_ADVANCEMENT -> {
                if (length < 12) {
                    yield false;
                }
                int advLen = PlayerOpsCodec.le16(payload, offset + 8);
                int critLen = PlayerOpsCodec.le16(payload, offset + 10);
                if (advLen == 0
                    || advLen > PlayerOpsCodec.ADVANCEMENT_STR_MAX_BYTES
                    || critLen > PlayerOpsCodec.ADVANCEMENT_STR_MAX_BYTES
                    || 12 + advLen + critLen != length) {
                    yield false;
                }
                String advId = new String(payload, offset + 12, advLen, StandardCharsets.UTF_8);
                String crit = critLen > 0
                    ? new String(payload, offset + 12 + advLen, critLen, StandardCharsets.UTF_8)
                    : "";
                Identifier ident = Identifier.tryParse(advId);
                if (ident == null) {
                    yield true;
                }
                AdvancementHolder holder = srv.getAdvancements().get(ident);
                if (holder == null) {
                    yield true;
                }
                if (crit.isEmpty()) {
                    AdvancementProgress prog = sp.getAdvancements().getOrStartProgress(holder);
                    if (!prog.isDone()) {
                        List<String> rem = new ArrayList<>();
                        for (String c : prog.getRemainingCriteria()) {
                            rem.add(c);
                        }
                        for (String c : rem) {
                            sp.getAdvancements().award(holder, c);
                        }
                    }
                } else {
                    sp.getAdvancements().award(holder, crit);
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_TAKE_ENTITY ->
                adapter.xpOrbBridge().handleTakeEntity(srv, adapter, sp, payload, offset, length);
            case PlayerOpsCodec.SUB_SET_XP_DELAY ->
                adapter.xpOrbBridge().handleSetXpDelay(sp, payload, offset, length);
            case PlayerOpsCodec.SUB_ABSORB_XP_BATCH ->
                adapter.xpOrbBridge().handleAbsorbXpBatch(sp, adapter, payload, offset, length);
            default -> false;
        };
    }

    private boolean handleMessage(MinecraftServer srv, int mcId, byte[] payload, int offset, int length) {
        if (length < 12) {
            return false;
        }
        int kind = payload[offset + 8] & 0xFF;
        int fmt = payload[offset + 9] & 0xFF;
        int textLen = PlayerOpsCodec.le16(payload, offset + 10);
        if (textLen > PlayerOpsCodec.MSG_MAX_BYTES || 12 + textLen != length) {
            return false;
        }
        if (kind != HudBridgeCodec.MSG_KIND_SYSTEM && kind != HudBridgeCodec.MSG_KIND_ACTIONBAR) {
            return false;
        }
        String text = new String(payload, offset + 12, textLen, StandardCharsets.UTF_8);
        Component comp = buildComponent(srv, fmt, text);
        if (comp == null) {
            return true;
        }
        if (mcId == 0) {
            if (kind == HudBridgeCodec.MSG_KIND_SYSTEM) {
                srv.sendSystemMessage(comp);
            }
            return true;
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null) {
            return true;
        }
        boolean overlay = kind == HudBridgeCodec.MSG_KIND_ACTIONBAR;
        sp.sendSystemMessage(comp, overlay);
        return true;
    }

    private Component buildComponent(MinecraftServer srv, int fmt, String text) {
        return switch (fmt) {
            case PlayerOpsCodec.MSG_FMT_LITERAL -> Component.literal(text);
            case PlayerOpsCodec.MSG_FMT_TRANSLATABLE -> Component.translatable(text);
            case PlayerOpsCodec.MSG_FMT_JSON -> parseJsonComponent(
                srv.registryAccess().createSerializationContext(JsonOps.INSTANCE),
                text,
                false,
                runtime != null ? runtime.diagnostics() : null,
                "PLAYER_MSG_JSON_REJECTED",
                "PLAYER_MSG_JSON_BAD"
            );
            default -> null;
        };
    }

    /**
     * Parses and validates a strictly local client-only JSON text component for
     * {@code Ui.add_client_message(..., kind | MSG_FLAG_JSON)}. Never resolves
     * {@code nbt}, {@code selector}, or {@code score} contents.
     */
    static Component parseClientJsonComponent(DynamicOps<JsonElement> ops, String text, HostDiagRing diag) {
        return parseJsonComponent(ops, text, true, diag, "CMD_LOCAL_MSG_JSON_REJECTED", "CMD_LOCAL_MSG_JSON_BAD");
    }

    /**
     * Shared strict RFC 8259 JSON text component parser for server {@code MSG_FLAG_JSON}
     * ({@code allowClientClicks == false}, all click events rejected) and local client
     * {@code Ui.add_client_message} ({@code allowClientClicks == true}, allowlisted click events
     * and {@code text}/{@code translatable}/{@code keybind} contents only).
     */
    static Component parseJsonComponent(
        DynamicOps<JsonElement> ops,
        String text,
        boolean allowClientClicks,
        HostDiagRing diag,
        String rejectCode,
        String badCode
    ) {
        if (text == null || text.isEmpty()) {
            if (diag != null) {
                diag.warn(badCode, "Malformed JSON message: empty input");
            }
            return null;
        }
        if (!withinJsonNestingDepth(text, PlayerOpsCodec.JSON_COMPONENT_MAX_DEPTH)) {
            if (diag != null) {
                diag.warn(rejectCode, "Rejected JSON message exceeding depth limit");
            }
            return null;
        }
        final JsonElement elem;
        try {
            elem = StrictJsonParser.parse(text);
        } catch (JsonParseException e) {
            if (diag != null) {
                diag.warn(badCode, "Malformed JSON message: " + e.getMessage());
            }
            return null;
        }
        if (elem == null || elem.isJsonNull()) {
            if (diag != null) {
                diag.warn(badCode, "Malformed JSON message: null root");
            }
            return null;
        }
        int[] nodes = new int[1];
        boolean safe = allowClientClicks
            ? isSafeClientJsonComponent(elem, 0, nodes)
            : isSafeJsonComponent(elem, 0, nodes);
        if (!safe) {
            if (diag != null) {
                diag.warn(
                    rejectCode,
                    allowClientClicks
                        ? "Rejected local JSON client message with disallowed click_event/content or exceeding limits"
                        : "Rejected JSON player message containing click_event or exceeding depth/node limit"
                );
            }
            return null;
        }
        DynamicOps<JsonElement> effectiveOps = ops != null ? ops : JsonOps.INSTANCE;
        DataResult<Component> res = ComponentSerialization.CODEC.parse(effectiveOps, elem);
        Component comp = res.result().orElse(null);
        if (comp == null) {
            if (diag != null) {
                String reason = res.error().map(DataResult.Error::message).orElse("invalid component");
                diag.warn(badCode, "Malformed JSON message: " + reason);
            }
            return null;
        }
        if (allowClientClicks && !isSafeClientComponent(comp, 0, new int[1])) {
            if (diag != null) {
                diag.warn(rejectCode, "Rejected decoded local JSON client message with disallowed click_event/content");
            }
            return null;
        }
        return comp;
    }

    /**
     * Linear, zero-allocation bracket-depth pre-scan preventing {@link StackOverflowError} inside
     * Gson on deeply nested input. Allows {@code maxDepth + 1} open containers because the root
     * container sits at depth {@code 0}; exact depth is enforced on the parsed tree.
     */
    static boolean withinJsonNestingDepth(String text, int maxDepth) {
        if (text == null || maxDepth < 0) {
            return false;
        }
        int limit = maxDepth + 1;
        int open = 0;
        boolean inString = false;
        boolean escaped = false;
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{' || c == '[') {
                open++;
                if (open > limit) {
                    return false;
                }
            } else if ((c == '}' || c == ']') && open > 0) {
                open--;
            }
        }
        return true;
    }

    private static boolean enterJsonNode(int depth, int[] nodes) {
        if (depth > PlayerOpsCodec.JSON_COMPONENT_MAX_DEPTH || nodes[0] >= PlayerOpsCodec.JSON_COMPONENT_MAX_NODES) {
            return false;
        }
        nodes[0]++;
        return true;
    }

    /** Rejects server JSON components with {@code click_event}/{@code clickEvent} or excessive depth/node count. */
    static boolean isSafeJsonComponent(JsonElement elem, int depth) {
        return isSafeJsonComponent(elem, depth, new int[1]);
    }

    private static boolean isSafeJsonComponent(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes)) {
            return false;
        }
        if (elem == null || elem.isJsonNull() || elem.isJsonPrimitive()) {
            return true;
        }
        if (elem.isJsonArray()) {
            JsonArray arr = elem.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                if (!isSafeJsonComponent(arr.get(i), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        if (elem.isJsonObject()) {
            JsonObject obj = elem.getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                String k = entry.getKey();
                if ("click_event".equals(k) || "clickEvent".equals(k)) {
                    return false;
                }
                if (!isSafeJsonComponent(entry.getValue(), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * Pre-codec validator for local client JSON text components. Enforces depth/node bounds,
     * restricts component contents to {@code text}/{@code translatable}/{@code keybind} (before
     * {@code ComponentSerialization.CODEC} can compile {@code nbt}/{@code selector}/{@code score}),
     * and enforces the recursive {@code click_event} allowlist across the entire JSON tree.
     */
    static boolean isSafeClientJsonComponent(JsonElement elem) {
        return isSafeClientJsonComponent(elem, 0, new int[1]);
    }

    private static boolean isSafeClientJsonComponent(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes) || elem == null || elem.isJsonNull()) {
            return false;
        }
        if (elem.isJsonPrimitive()) {
            return elem.getAsJsonPrimitive().isString();
        }
        if (elem.isJsonArray()) {
            JsonArray arr = elem.getAsJsonArray();
            if (arr.isEmpty()) {
                return false;
            }
            for (int i = 0; i < arr.size(); i++) {
                if (!isSafeClientJsonComponent(arr.get(i), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        if (!elem.isJsonObject()) {
            return false;
        }
        JsonObject obj = elem.getAsJsonObject();
        String explicitType = null;
        boolean hasText = false;
        boolean hasTranslate = false;
        boolean hasKeybind = false;
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            String k = entry.getKey();
            JsonElement v = entry.getValue();
            switch (k) {
                case "clickEvent", "hoverEvent", "nbt", "selector", "score", "object" -> {
                    return false;
                }
                case "type" -> {
                    if (!isJsonString(v) || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    explicitType = v.getAsString();
                    if (!"text".equals(explicitType)
                        && !"translatable".equals(explicitType)
                        && !"keybind".equals(explicitType)) {
                        return false;
                    }
                }
                case "text" -> {
                    if (!isJsonString(v) || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    hasText = true;
                }
                case "translate" -> {
                    if (!isJsonString(v) || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    hasTranslate = true;
                }
                case "keybind" -> {
                    if (!isJsonString(v) || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    hasKeybind = true;
                }
                case "fallback", "insertion" -> {
                    if (!isJsonString(v) || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                }
                case "with" -> {
                    if (v == null || !v.isJsonArray() || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    JsonArray arr = v.getAsJsonArray();
                    for (int i = 0; i < arr.size(); i++) {
                        JsonElement el = arr.get(i);
                        if (el == null || el.isJsonNull()) {
                            return false;
                        }
                        if (el.isJsonPrimitive()) {
                            if (!enterJsonNode(depth + 2, nodes)) {
                                return false;
                            }
                        } else if (!isSafeClientJsonComponent(el, depth + 2, nodes)) {
                            return false;
                        }
                    }
                }
                case "extra" -> {
                    if (v == null || !v.isJsonArray() || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    JsonArray arr = v.getAsJsonArray();
                    if (arr.isEmpty()) {
                        return false;
                    }
                    for (int i = 0; i < arr.size(); i++) {
                        if (!isSafeClientJsonComponent(arr.get(i), depth + 2, nodes)) {
                            return false;
                        }
                    }
                }
                case "click_event" -> {
                    if (!isSafeClientClickEventJson(v, depth + 1, nodes)) {
                        return false;
                    }
                }
                case "hover_event" -> {
                    if (!isSafeClientHoverEventJson(v, depth + 1, nodes)) {
                        return false;
                    }
                }
                default -> {
                    if (!isSafeClientJsonAny(v, depth + 1, nodes)) {
                        return false;
                    }
                }
            }
        }
        if (explicitType != null) {
            return switch (explicitType) {
                case "text" -> hasText;
                case "translatable" -> hasTranslate;
                case "keybind" -> hasKeybind;
                default -> false;
            };
        }
        return hasText || hasTranslate || hasKeybind;
    }

    private static boolean isSafeClientJsonAny(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes)) {
            return false;
        }
        if (elem == null || elem.isJsonNull() || elem.isJsonPrimitive()) {
            return true;
        }
        if (elem.isJsonArray()) {
            JsonArray arr = elem.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                if (!isSafeClientJsonAny(arr.get(i), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        if (elem.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : elem.getAsJsonObject().entrySet()) {
                String k = entry.getKey();
                if ("clickEvent".equals(k)) {
                    return false;
                }
                if ("click_event".equals(k)) {
                    if (!isSafeClientClickEventJson(entry.getValue(), depth + 1, nodes)) {
                        return false;
                    }
                } else if (!isSafeClientJsonAny(entry.getValue(), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean isSafeClientClickEventJson(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes) || elem == null || !elem.isJsonObject()) {
            return false;
        }
        JsonObject obj = elem.getAsJsonObject();
        if (obj.size() != 2) {
            return false;
        }
        JsonElement actEl = obj.get("action");
        if (!isJsonString(actEl) || !enterJsonNode(depth + 1, nodes) || !enterJsonNode(depth + 1, nodes)) {
            return false;
        }
        return switch (actEl.getAsString()) {
            case "copy_to_clipboard" -> isJsonString(obj.get("value"));
            case "suggest_command" -> {
                JsonElement cmd = obj.get("command");
                yield isJsonString(cmd) && isAllowedChatString(cmd.getAsString());
            }
            case "open_url" -> {
                JsonElement url = obj.get("url");
                yield isJsonString(url) && isSafeClientHttpUrl(url.getAsString());
            }
            case "change_page" -> isPositiveJsonInt(obj.get("page"));
            default -> false;
        };
    }

    private static boolean isSafeClientHoverEventJson(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes) || elem == null || !elem.isJsonObject()) {
            return false;
        }
        JsonObject obj = elem.getAsJsonObject();
        JsonElement actEl = obj.get("action");
        if (!isJsonString(actEl)) {
            return false;
        }
        String action = actEl.getAsString();
        boolean hasValue = false;
        boolean hasId = false;
        boolean hasUuid = false;
        boolean hasName = false;
        boolean hasCount = false;
        boolean hasComponents = false;
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            String k = entry.getKey();
            JsonElement v = entry.getValue();
            switch (k) {
                case "action" -> {
                    if (!enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                }
                case "value" -> {
                    if (!isSafeClientJsonComponent(v, depth + 1, nodes)) {
                        return false;
                    }
                    hasValue = true;
                }
                case "name" -> {
                    if (!isSafeClientJsonComponent(v, depth + 1, nodes)) {
                        return false;
                    }
                    hasName = true;
                }
                case "id" -> {
                    if (!isJsonString(v) || v.getAsString().isEmpty() || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    hasId = true;
                }
                case "uuid" -> {
                    if (!enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    if (isJsonString(v)) {
                        if (v.getAsString().isEmpty()) {
                            return false;
                        }
                    } else if (v != null && v.isJsonArray()) {
                        JsonArray arr = v.getAsJsonArray();
                        if (arr.size() != 4) {
                            return false;
                        }
                        for (int i = 0; i < 4; i++) {
                            if (!enterJsonNode(depth + 2, nodes) || !isJsonInt32(arr.get(i))) {
                                return false;
                            }
                        }
                    } else {
                        return false;
                    }
                    hasUuid = true;
                }
                case "count" -> {
                    if (!enterJsonNode(depth + 1, nodes) || !isPositiveJsonInt(v)) {
                        return false;
                    }
                    hasCount = true;
                }
                case "components" -> {
                    if (v == null || !v.isJsonObject() || !isSafeClientJsonAny(v, depth + 1, nodes)) {
                        return false;
                    }
                    hasComponents = true;
                }
                default -> {
                    return false;
                }
            }
        }
        return switch (action) {
            case "show_text" -> hasValue && !hasId && !hasUuid && !hasName && !hasCount && !hasComponents;
            case "show_entity" -> hasId && hasUuid && !hasValue && !hasCount && !hasComponents;
            case "show_item" -> hasId && !hasValue && !hasUuid && !hasName;
            default -> false;
        };
    }

    /**
     * Post-codec validator for a decoded local client {@link Component} tree (defense in depth).
     * Allows only {@link PlainTextContents}, {@link TranslatableContents}, and
     * {@link KeybindContents}, and only {@link ClickEvent.CopyToClipboard},
     * {@link ClickEvent.SuggestCommand}, {@link ClickEvent.ChangePage}, and {@code http}/{@code https}
     * {@link ClickEvent.OpenUrl}.
     */
    static boolean isSafeClientComponent(Component comp) {
        return isSafeClientComponent(comp, 0, new int[1]);
    }

    private static boolean isSafeClientComponent(Component comp, int depth, int[] nodes) {
        if (comp == null || !enterJsonNode(depth, nodes)) {
            return false;
        }
        Style style = comp.getStyle();
        if (style != null) {
            ClickEvent ce = style.getClickEvent();
            if (ce != null && !isSafeClientClickEvent(ce)) {
                return false;
            }
            HoverEvent he = style.getHoverEvent();
            if (he != null) {
                boolean hoverOk = switch (he) {
                    case HoverEvent.ShowText st -> isSafeClientComponent(st.value(), depth + 1, nodes);
                    case HoverEvent.ShowEntity se -> se.entity() != null
                        && (se.entity().name.isEmpty()
                            || isSafeClientComponent(se.entity().name.get(), depth + 1, nodes));
                    case HoverEvent.ShowItem _ -> true;
                    default -> false;
                };
                if (!hoverOk) {
                    return false;
                }
            }
        }
        ComponentContents contents = comp.getContents();
        if (contents instanceof PlainTextContents || contents instanceof KeybindContents) {
            // Safe, local-only contents.
        } else if (contents instanceof TranslatableContents tc) {
            for (Object arg : tc.getArgs()) {
                if (arg instanceof Component c) {
                    if (!isSafeClientComponent(c, depth + 1, nodes)) {
                        return false;
                    }
                } else if (!enterJsonNode(depth + 1, nodes)) {
                    return false;
                }
            }
        } else {
            return false;
        }
        for (Component sib : comp.getSiblings()) {
            if (!isSafeClientComponent(sib, depth + 1, nodes)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeClientClickEvent(ClickEvent ce) {
        return switch (ce) {
            case ClickEvent.CopyToClipboard c -> c.value() != null;
            case ClickEvent.SuggestCommand sc -> sc.command() != null && isAllowedChatString(sc.command());
            case ClickEvent.ChangePage cp -> cp.page() > 0;
            case ClickEvent.OpenUrl ou -> ou.uri() != null && isSafeClientHttpUrl(ou.uri().toString());
            default -> false;
        };
    }

    static boolean isSafeClientHttpUrl(String raw) {
        URI uri = ScreenMetaCodec.parseSafeConfirmUri(raw);
        if (uri == null || uri.getScheme() == null) {
            return false;
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        return "http".equals(scheme) || "https".equals(scheme);
    }

    private static boolean isJsonString(JsonElement el) {
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString();
    }

    private static boolean isAllowedChatString(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\u00a7' || c < ' ' || c == 127) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPositiveJsonInt(JsonElement el) {
        if (el == null || !el.isJsonPrimitive()) {
            return false;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (!p.isNumber()) {
            return false;
        }
        String raw = p.getAsString();
        if (raw.isEmpty() || raw.length() > 10 || raw.charAt(0) == '0') {
            return false;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        long v = Long.parseLong(raw);
        return v >= 1L && v <= Integer.MAX_VALUE;
    }

    private static boolean isJsonInt32(JsonElement el) {
        if (el == null || !el.isJsonPrimitive()) {
            return false;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (!p.isNumber()) {
            return false;
        }
        String raw = p.getAsString();
        int i = (!raw.isEmpty() && raw.charAt(0) == '-') ? 1 : 0;
        if (i >= raw.length() || raw.length() - i > 10) {
            return false;
        }
        for (int j = i; j < raw.length(); j++) {
            char c = raw.charAt(j);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        long v = Long.parseLong(raw);
        return v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE;
    }

    private void awardStat(ServerPlayer sp, Mc264Adapter adapter, int statType, long targetHash, int amount) {
        switch (statType) {
            case PlayerOpsCodec.STAT_BLOCK_MINED -> {
                Block b = resolveBlockByHash(targetHash);
                if (b != null && b != Blocks.AIR) {
                    sp.awardStat(Stats.BLOCK_MINED.get(b), amount);
                }
            }
            case PlayerOpsCodec.STAT_ITEM_USED,
                 PlayerOpsCodec.STAT_ITEM_CRAFTED,
                 PlayerOpsCodec.STAT_ITEM_BROKEN,
                 PlayerOpsCodec.STAT_ITEM_PICKED_UP,
                 PlayerOpsCodec.STAT_ITEM_DROPPED -> {
                Item item = adapter.resolveItemByHash(targetHash);
                if (item == null || item == Items.AIR) {
                    return;
                }
                switch (statType) {
                    case PlayerOpsCodec.STAT_ITEM_USED -> sp.awardStat(Stats.ITEM_USED.get(item), amount);
                    case PlayerOpsCodec.STAT_ITEM_CRAFTED -> sp.awardStat(Stats.ITEM_CRAFTED.get(item), amount);
                    case PlayerOpsCodec.STAT_ITEM_BROKEN -> sp.awardStat(Stats.ITEM_BROKEN.get(item), amount);
                    case PlayerOpsCodec.STAT_ITEM_PICKED_UP -> sp.awardStat(Stats.ITEM_PICKED_UP.get(item), amount);
                    case PlayerOpsCodec.STAT_ITEM_DROPPED -> sp.awardStat(Stats.ITEM_DROPPED.get(item), amount);
                    default -> {}
                }
            }
            case PlayerOpsCodec.STAT_CUSTOM -> {
                Identifier id = resolveCustomStatByHash(targetHash);
                if (id != null) {
                    sp.awardStat(Stats.CUSTOM.get(id), amount);
                }
            }
            default -> {}
        }
    }

    private Block resolveBlockByHash(long hash) {
        int size = BuiltInRegistries.BLOCK.size();
        if (size != cachedBlockRegSize) {
            blocksByHash.clear();
            for (Identifier key : BuiltInRegistries.BLOCK.keySet()) {
                blocksByHash.put(Xxh64.hash(key.toString()), BuiltInRegistries.BLOCK.getValue(key));
            }
            cachedBlockRegSize = size;
        }
        return blocksByHash.get(hash);
    }

    private Identifier resolveCustomStatByHash(long hash) {
        int size = BuiltInRegistries.CUSTOM_STAT.size();
        if (size != cachedCustomStatRegSize) {
            customStatsByHash.clear();
            for (Identifier key : BuiltInRegistries.CUSTOM_STAT.keySet()) {
                Identifier val = BuiltInRegistries.CUSTOM_STAT.getValue(key);
                if (val != null) {
                    customStatsByHash.put(Xxh64.hash(key.toString()), val);
                }
            }
            cachedCustomStatRegSize = size;
        }
        return customStatsByHash.get(hash);
    }

    /** Dispatches a synchronous host upcall from native code (server thread, plus client-safe reads). */
    int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (op == PlayerOpsCodec.SYNC_OP_PLAYER_TEAM) {
            return Mc264Teams.handleSyncCall(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT) {
            return Mc264EntityInspect.syncEntityEyeHeight(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE) {
            return Mc264EntityInspect.syncEntityBlockState(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_VILLAGER_INFO) {
            return Mc264EntityInspect.syncVillagerInfo(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING) {
            return Mc264EntityInspect.syncZombieVillagerConverting(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO) {
            return Mc264EntityInspect.syncEntityPoseInfo(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE) {
            return Mc264EntityInspect.syncCopperGolemWeatherState(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_PLAYER_ITEM_COOLDOWN) {
            return Mc264WorldOps.syncPlayerItemCooldown(srv, adapter, in, inLen, out, outCap);
        }
        if (srv == null || !srv.isSameThread()) {
            return -1;
        }
        return switch (op) {
            case PlayerOpsCodec.SYNC_OP_DAMAGE_PLAYER_ITEM ->
                syncDamagePlayerItem(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENDER_CHEST_SLOTS ->
                syncEnderChestSlots(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_OPEN_MENU ->
                syncPlayerOpenMenu(srv, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE ->
                syncPlayerSetGameMode(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK ->
                syncPlayerUseBlock(srv, adapter, this, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN ->
                syncPlayerRespawn(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK ->
                Mc264EntityInspect.syncVillagerRestock(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS ->
                Mc264EntityInspect.syncZombieVillagerConversionTicks(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED ->
                Mc264EntityInspect.syncCopperGolemIsWaxed(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX ->
                Mc264EntityInspect.syncEntityEffectsEx(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER ->
                Mc264EntityInspect.syncEntityDropTimer(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_XP_ORB_GET,
                 PlayerOpsCodec.SYNC_OP_XP_ORB_SET,
                 PlayerOpsCodec.SYNC_OP_ENTITY_DATA_GET,
                 PlayerOpsCodec.SYNC_OP_ENTITY_DATA_SET ->
                adapter.xpOrbBridge().handleSyncCall(srv, adapter, op, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_DETAILS,
                 PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS,
                 PlayerOpsCodec.SYNC_OP_ENTITY_DISPLAY_NAME,
                 PlayerOpsCodec.SYNC_OP_USERNAME_FOR_UUID,
                 PlayerOpsCodec.SYNC_OP_BLOCK_SOUNDS,
                 PlayerOpsCodec.SYNC_OP_ENTITY_ITEM_TAKE,
                 PlayerOpsCodec.SYNC_OP_BEEHIVE_INFO,
                 PlayerOpsCodec.SYNC_OP_ENTITY_ANGER,
                 PlayerOpsCodec.SYNC_OP_BEE_INFO,
                 PlayerOpsCodec.SYNC_OP_ENTITY_MOVE_TO,
                 PlayerOpsCodec.SYNC_OP_ENTITY_STOP_NAV,
                 PlayerOpsCodec.SYNC_OP_ENTITY_LOOK_AT,
                 PlayerOpsCodec.SYNC_OP_ENTITY_SET_ANGER ->
                adapter.entityInspect().handleSyncCall(srv, adapter, op, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_DEATH_EVENT_TEXT,
                 PlayerOpsCodec.SYNC_OP_WORLD_BORDER,
                 PlayerOpsCodec.SYNC_OP_COMPONENT_INTERN_SNBT,
                 PlayerOpsCodec.SYNC_OP_ITEM_SET_RUNTIME_PROPS,
                 PlayerOpsCodec.SYNC_OP_ITEM_CRAFTED_SET_META,
                 PlayerOpsCodec.SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS,
                 PlayerOpsCodec.SYNC_OP_BLOCK_SET_SHAPE_OVERRIDE,
                 PlayerOpsCodec.SYNC_OP_OPEN_VANILLA_MENU,
                 PlayerOpsCodec.SYNC_OP_COMPONENT_SET_CONTAINER,
                 PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT ->
                Mc264WorldOps.handleSyncCall(srv, adapter, op, in, inLen, out, outCap);
            default -> -1;
        };
    }

    /** Maps a {@code GAME_MODE_*} wire code ({@code 0..3}) to {@link GameType}, or {@code null} if invalid. */
    static GameType gameTypeForCode(int mode) {
        return switch (mode) {
            case PlayerInvSync.GAME_MODE_SURVIVAL -> GameType.SURVIVAL;
            case PlayerInvSync.GAME_MODE_CREATIVE -> GameType.CREATIVE;
            case PlayerInvSync.GAME_MODE_ADVENTURE -> GameType.ADVENTURE;
            case PlayerInvSync.GAME_MODE_SPECTATOR -> GameType.SPECTATOR;
            default -> null;
        };
    }

    /**
     * Applies {@code target} to a live, connected {@link ServerPlayer}. Returns {@code true}
     * idempotently when the player is already in {@code target} without sending duplicate packets,
     * and {@code false} for null, removed, synthetic, or disconnected players.
     */
    static boolean applyPlayerSetGameMode(ServerPlayer sp, GameType target) {
        if (sp == null || target == null || sp.isRemoved() || sp.gameMode == null
            || sp.connection == null || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return false;
        }
        if (sp.gameMode.getGameModeForPlayer() == target) {
            return true;
        }
        return sp.setGameMode(target);
    }

    /** Synchronous server-thread handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_SET_GAME_MODE}. */
    static int syncPlayerSetGameMode(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.PLAYER_SET_GAME_MODE_REQ_BYTES || in.length < inLen
            || out == null || outCap < PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES
            || out.length < PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES) {
            return -1;
        }
        if (srv == null || !srv.isSameThread() || adapter == null
            || adapter.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(adapter)) {
            out[0] = 0;
            return PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int rawMode = in[4] & 0xFF;
        GameType target = gameTypeForCode(rawMode);
        if (target == null || srv.getPlayerList() == null) {
            out[0] = 0;
            return PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES;
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        GameType before = (sp != null && sp.gameMode != null) ? sp.gameMode.getGameModeForPlayer() : null;
        boolean ok = applyPlayerSetGameMode(sp, target);
        if (ok && before != target) {
            adapter.publishServerPlayerVitals(sp);
        }
        out[0] = (byte) (ok ? 1 : 0);
        return PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES;
    }

    /** Maps a {@code FACE_*} wire code ({@code 0..5}) to {@link Direction}, or {@code null} if invalid. */
    static Direction directionForFace(int face) {
        return switch (face) {
            case 0 -> Direction.DOWN;
            case 1 -> Direction.UP;
            case 2 -> Direction.NORTH;
            case 3 -> Direction.SOUTH;
            case 4 -> Direction.WEST;
            case 5 -> Direction.EAST;
            default -> null;
        };
    }

    /** Builds a {@link BlockHitResult} at the exact center of {@code dir} on {@code pos}. */
    static BlockHitResult faceCenterHit(BlockPos pos, Direction dir) {
        Vec3 loc = new Vec3(
            pos.getX() + 0.5d + dir.getStepX() * 0.5d,
            pos.getY() + 0.5d + dir.getStepY() * 0.5d,
            pos.getZ() + 0.5d + dir.getStepZ() * 0.5d
        );
        return new BlockHitResult(loc, dir, pos, false);
    }

    /** Returns the active fallback {@code player_use_block} depth when no {@link HostCoreRuntime} is attached. */
    static int localUseBlockDepth() {
        return LOCAL_USE_BLOCK_DEPTH.get()[0];
    }

    /**
     * Runs {@code action} inside the bounded {@link PlayerOpsCodec#PLAYER_USE_BLOCK_MAX_DEPTH}
     * re-entrancy guard while saving and restoring any outer scoped {@code useItemOn} menu-position
     * hint on {@code ops}. Returns {@code false} without invoking {@code action} on depth overflow.
     */
    static boolean runGuardedPlayerUseBlock(HostCoreRuntime rt, Mc264PlayerOps ops, BooleanSupplier action) {
        if (action == null) {
            return false;
        }
        if (rt != null) {
            if (!rt.tryEnterPlayerUseBlock()) {
                return false;
            }
        } else {
            int[] slot = LOCAL_USE_BLOCK_DEPTH.get();
            if (slot[0] >= PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH) {
                return false;
            }
            slot[0]++;
        }
        boolean prevValid = false;
        int prevPid = 0;
        int prevDim = 0;
        int prevX = 0;
        int prevY = 0;
        int prevZ = 0;
        if (ops != null) {
            prevValid = ops.pendingUseValid;
            prevPid = ops.pendingUsePlayerId;
            prevDim = ops.pendingUseDim;
            prevX = ops.pendingUseX;
            prevY = ops.pendingUseY;
            prevZ = ops.pendingUseZ;
        }
        try {
            return action.getAsBoolean();
        } finally {
            if (ops != null) {
                ops.pendingUseValid = prevValid;
                ops.pendingUsePlayerId = prevPid;
                ops.pendingUseDim = prevDim;
                ops.pendingUseX = prevX;
                ops.pendingUseY = prevY;
                ops.pendingUseZ = prevZ;
            }
            if (rt != null) {
                rt.exitPlayerUseBlock();
            } else {
                int[] slot = LOCAL_USE_BLOCK_DEPTH.get();
                if (slot[0] > 0) {
                    slot[0]--;
                }
            }
        }
    }

    /**
     * Uses the loaded block at {@code pos} on {@code dir} for {@code sp} via
     * {@code ServerPlayerGameMode.useItemOn} with {@link ItemStack#EMPTY} and
     * {@link InteractionHand#MAIN_HAND}.
     *
     * <p>Passing {@link ItemStack#EMPTY} prevents {@code ItemStack.useOn} (no held block placement
     * or tool use), while vanilla {@code useItemOn} still reads the player's real hands for
     * {@code isSecondaryUseActive()}, {@code BlockState.useItemOn}, and container locks
     * ({@code LockCode.canUnlock}). Spectators may open {@code MenuProvider}s without modifying
     * blocks, matching vanilla, while spectator {@link Portal} right-click teleportation is refused
     * so a synchronous host call never triggers a cross-dimension chunk load.
     */
    static boolean applyPlayerUseBlock(
        HostCoreRuntime rt,
        Mc264PlayerOps ops,
        ServerPlayer sp,
        ServerLevel sl,
        BlockPos pos,
        Direction dir
    ) {
        if (sp == null || sl == null || pos == null || dir == null
            || sp.isRemoved() || !sp.isAlive() || sp.gameMode == null
            || sp.connection == null || sp.hasDisconnected()
            || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return false;
        }
        if (sp.level() != sl) {
            return false;
        }
        if (!sl.isInWorldBounds(pos)
            || !sl.getWorldBorder().isWithinBounds(pos)
            || !sl.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        if (!sl.mayInteract(sp, pos)) {
            return false;
        }
        if (!sp.isWithinBlockInteractionRange(pos, ServerPlayer.BLOCK_INTERACTION_DISTANCE_VERIFICATION_BUFFER)) {
            return false;
        }
        if (sp.isSpectator()) {
            BlockState state = sl.getBlockState(pos);
            if (state.getBlock() instanceof Portal && state.getMenuProvider(sl, pos) == null) {
                return false;
            }
        }
        return runGuardedPlayerUseBlock(rt, ops, () -> {
            BlockHitResult hit = faceCenterHit(pos, dir);
            InteractionResult res = sp.gameMode.useItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
            return res != null && res.consumesAction();
        });
    }

    /** Synchronous server-thread handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_USE_BLOCK}. */
    static int syncPlayerUseBlock(
        MinecraftServer srv,
        Mc264Adapter adapter,
        Mc264PlayerOps ops,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.PLAYER_USE_BLOCK_REQ_BYTES || in.length < inLen
            || out == null || outCap < PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES
            || out.length < PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES) {
            return -1;
        }
        out[0] = 0;
        if (srv == null || !srv.isSameThread() || adapter == null
            || adapter.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(adapter)) {
            return PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int dim = PlayerOpsCodec.le32(in, 4);
        int x = PlayerOpsCodec.le32(in, 8);
        int y = PlayerOpsCodec.le32(in, 12);
        int z = PlayerOpsCodec.le32(in, 16);
        int rawFace = in[20] & 0xFF;
        Direction dir = directionForFace(rawFace);
        if (dir == null || srv.getPlayerList() == null) {
            return PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES;
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) {
            return PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES;
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        boolean ok = applyPlayerUseBlock(adapter.runtime(), ops, sp, sl, new BlockPos(x, y, z), dir);
        out[0] = (byte) (ok ? 1 : 0);
        return PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES;
    }

    /**
     * Strictly read-only, server-thread handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_RESPAWN}.
     * Reads {@link ServerPlayer#getRespawnConfig()} without loading chunks (checking dimension
     * registration via {@link MinecraftServer#getLevel}, a pure map lookup). Returns
     * {@link PlayerOpsCodec#PLAYER_RESPAWN_RESP_BYTES} when present, {@code 0} when absent or
     * refused (unknown/removed/synthetic player, unknown/unmapped dimension, off-thread, or
     * stopping/stopped server), or {@code -1} for invalid request/response buffers.
     */
    static int syncPlayerRespawn(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.PLAYER_RESPAWN_REQ_BYTES || in.length < inLen
            || out == null || outCap < PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES
            || out.length < PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES) {
            return -1;
        }
        if (srv == null || !srv.isSameThread() || adapter == null
            || adapter.isServerStoppingOrStopped() || srv.getPlayerList() == null) {
            return 0;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null || sp.isRemoved() || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return 0;
        }
        ServerPlayer.RespawnConfig cfg = sp.getRespawnConfig();
        if (cfg == null) {
            return 0;
        }
        LevelData.RespawnData rd = cfg.respawnData();
        if (rd == null || rd.globalPos() == null) {
            return 0;
        }
        ResourceKey<Level> dimKey = rd.dimension();
        if (dimKey == null || dimKey.identifier() == null || srv.getLevel(dimKey) == null) {
            return 0;
        }
        return encodePlayerRespawnConfig(cfg, out, outCap);
    }

    /**
     * Encodes an already dimension-verified {@link ServerPlayer.RespawnConfig} into {@code out}.
     * Returns {@link PlayerOpsCodec#PLAYER_RESPAWN_RESP_BYTES} on success, or {@code 0} when any
     * required field is null, {@code out} is too small, or {@code yaw}/{@code pitch} is non-finite.
     */
    static int encodePlayerRespawnConfig(ServerPlayer.RespawnConfig cfg, byte[] out, int outCap) {
        if (cfg == null || out == null || outCap < PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES
            || out.length < PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES) {
            return 0;
        }
        LevelData.RespawnData rd = cfg.respawnData();
        if (rd == null || rd.globalPos() == null) {
            return 0;
        }
        ResourceKey<Level> dimKey = rd.dimension();
        BlockPos pos = rd.pos();
        if (dimKey == null || dimKey.identifier() == null || pos == null) {
            return 0;
        }
        float yaw = rd.yaw();
        float pitch = rd.pitch();
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return 0;
        }
        int dim = Mc264WorldIdentity.dimensionId(dimKey);
        int n = PlayerOpsCodec.encodePlayerRespawn(
            out, 0, Math.min(outCap, out.length),
            dim, pos.getX(), pos.getY(), pos.getZ(), yaw, pitch, cfg.forced()
        );
        return n > 0 ? n : 0;
    }

    private int syncDamagePlayerItem(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (inLen != PlayerOpsCodec.SYNC_DAMAGE_REQ_BYTES || outCap < PlayerOpsCodec.SYNC_DAMAGE_RESP_BYTES) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int rawSlot = PlayerOpsCodec.le16(in, 4);
        long amountU = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 8));
        if (amountU == 0L) {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, false, false, 0, 0, 0, 0L, 0, 0, 0);
        }
        int amount = (int) Math.min(amountU, Integer.MAX_VALUE);
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null) {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, false, false, 0, 0, 0, 0L, 0, 0, 0);
        }
        Inventory inv = sp.getInventory();
        int selected = inv.getSelectedSlot();
        int slot;
        if (rawSlot == PlayerOpsCodec.SLOT_MAIN_HAND) {
            slot = selected;
        } else if (rawSlot == PlayerOpsCodec.SLOT_OFF_HAND) {
            slot = Inventory.SLOT_OFFHAND;
        } else if (rawSlot >= 0 && rawSlot < PlayerInvSync.PLAYER_INV_SLOTS) {
            slot = rawSlot;
        } else {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, false, false, 0, 0, 0, 0L, 0, 0, 0);
        }
        ItemStack stack = inv.getItem(slot);
        if (stack == null || stack.isEmpty() || !stack.isDamageableItem()) {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, false, false, slot, 0, 0, 0L, 0, 0, 0);
        }
        int maxDmg = Math.max(0, stack.getMaxDamage());
        if (maxDmg == 0) {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, false, false, slot, 0, 0, 0L, 0, 0, 0);
        }
        if (sp.hasInfiniteMaterials()) {
            int rem = Math.max(0, maxDmg - stack.getDamageValue());
            return PlayerOpsCodec.encodeDamageResponse(
                out, 0, false, false, slot, rem, maxDmg,
                adapter.itemHash(stack.getItem()), stack.getCount(), stack.getMaxStackSize(),
                adapter.internItemStackMeta(stack)
            );
        }
        EquipmentSlot eq = null;
        if (slot == selected) {
            eq = EquipmentSlot.MAINHAND;
        } else if (slot == Inventory.SLOT_OFFHAND) {
            eq = EquipmentSlot.OFFHAND;
        } else {
            eq = Inventory.EQUIPMENT_SLOT_MAPPING.get(slot);
        }
        ItemStack preDamage = adapter.runtime().hasPendingServerCommands() ? stack.copy() : null;
        if (eq != null) {
            stack.hurtAndBreak(amount, sp, eq);
        } else {
            stack.hurtAndBreak(amount, sp.level(), sp, broken -> {
                if (broken != null && !broken.isEmpty()) {
                    sp.awardStat(Stats.ITEM_BROKEN.get(broken.getItem()));
                }
            });
        }
        ItemStack after = inv.getItem(slot);
        boolean broke = after == null || after.isEmpty();
        if (preDamage != null && (broke
            || after.getDamageValue() != preDamage.getDamageValue()
            || after.getCount() != preDamage.getCount())) {
            adapter.runtime().recordPreDamageSlotSnapshot(sp.getId(), slot, preDamage);
        }
        if (broke) {
            inv.setItem(slot, ItemStack.EMPTY);
        } else {
            inv.setChanged();
        }
        adapter.forceRepublishServerPlayerInventory(sp, Mc264Adapter.liveEntityId(sp.getId()));
        if (broke) {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, true, true, slot, 0, maxDmg, 0L, 0, 0, 0);
        }
        int afterMax = Math.max(0, after.getMaxDamage());
        int rem = Math.max(0, afterMax - after.getDamageValue());
        return PlayerOpsCodec.encodeDamageResponse(
            out, 0, true, false, slot, rem, afterMax,
            adapter.itemHash(after.getItem()), after.getCount(), after.getMaxStackSize(),
            adapter.internItemStackMeta(after)
        );
    }

    private int syncEnderChestSlots(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (inLen != PlayerOpsCodec.SYNC_ENDER_REQ_BYTES || outCap < 8) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int reqMax = PlayerOpsCodec.le32(in, 4);
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            PlayerOpsCodec.putLe32(out, 4, 0);
            return 8;
        }
        PlayerEnderChestContainer ec = sp.getEnderChestInventory();
        if (ec == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            PlayerOpsCodec.putLe32(out, 4, 0);
            return 8;
        }
        int total = Math.min(PlayerOpsCodec.ENDER_CHEST_SLOTS, ec.getContainerSize());
        int want = Math.max(0, Math.min(total, reqMax));
        int fit = (outCap - 8) / PlayerOpsCodec.CONTAINER_SLOT_BYTES;
        int written = Math.min(want, fit);
        PlayerOpsCodec.putLe32(out, 0, total);
        PlayerOpsCodec.putLe32(out, 4, written);
        for (int i = 0; i < written; i++) {
            ItemStack st = ec.getItem(i);
            int at = 8 + i * PlayerOpsCodec.CONTAINER_SLOT_BYTES;
            if (st == null || st.isEmpty()) {
                PlayerOpsCodec.encodeContainerSlot(out, at, i, 0, 0, 0L, 0, 0, 0);
                continue;
            }
            int flags = 0;
            if (st.hasFoil()) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_GLINT;
            }
            if (st.has(DataComponents.UNBREAKABLE)) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_UNBREAKABLE;
            }
            if (st.has(DataComponents.CONTAINER)) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_HAS_CONTAINER;
            }
            if (st.has(DataComponents.BUNDLE_CONTENTS)) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_HAS_BUNDLE;
            }
            if (st.has(DataComponents.CONTAINER_LOOT)) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_HAS_LOOT_TABLE;
            }
            TooltipDisplay td = st.get(DataComponents.TOOLTIP_DISPLAY);
            if (td != null && td.hideTooltip()) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_HIDE_TOOLTIP;
            }
            int maxDmg = st.getMaxDamage();
            int dmg = maxDmg > 0 ? st.getDamageValue() : 0;
            int metaId = adapter.internItemStackMeta(st);
            PlayerOpsCodec.encodeContainerSlot(
                out, at, i, flags, st.getCount(), adapter.itemHash(st.getItem()), metaId, dmg, maxDmg
            );
        }
        return 8 + written * PlayerOpsCodec.CONTAINER_SLOT_BYTES;
    }
}
