package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.Xxh64;
import io.netty.channel.ChannelFutureListener;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe server automation helpers (Pillar O PR 2):
 * <ul>
 *   <li>{@code HC_SYNTHETIC_PLAYER_ACT}: bounded synthetic {@link ServerPlayer} action (never added
 *       to {@code PlayerList}, never saved, advancement triggers cleared, no-op packet listener,
 *       always uses a dedicated {@code [Marrow]} UUID so real players' stats/advancements are never
 *       touched, and synthesized via JDK 25 {@link ClassFile} with zero {@code authlib} compile
 *       dependency).</li>
 *   <li>{@code HC_APPLY_DAMAGE_EX}: damage with optional offline synthetic-player attribution
 *       ({@code LAST_DAMAGE_PLAYER}, player-only loot, XP) and {@code minecraft:looting} level.</li>
 *   <li>{@code HC_PLAYER_ENDER_CHEST_TRANSFER}: atomic {@code MCP1}-preserving Ender Chest transfer.</li>
 *   <li>{@code HC_BLOCK_TOOL_CHECK_FOR} &amp; {@code HC_BLOCK_SPAWN_AFTER_BREAK}.</li>
 *   <li>{@code HC_ENTITY_TELEPORT}: cross-dimension non-player {@link Entity#teleport(TeleportTransition)}.</li>
 * </ul>
 */
public final class Mc264FakePlayer {
    /** Deterministic synthetic UUID for {@code [Marrow]} (never collides with a real player's UUID). */
    public static final UUID SYNTH_UUID =
        UUID.nameUUIDFromBytes("marrow:synthetic_player".getBytes(StandardCharsets.UTF_8));
    public static final String SYNTH_NAME = "[Marrow]";

    private static final double MAX_XZ = 30_000_000.0;
    private static final double MAX_Y = 20_000_000.0;
    private static final int[] ALL_ENDER_SLOTS = buildEnderSlots();
    /** Lazy holder so {@code EquipmentSlot.<clinit>} is not triggered during {@link #reset()} on compile-only classpaths. */
    private static final class EquipHolder {
        static final EquipmentSlot[] EXTRA = {
            EquipmentSlot.OFFHAND, EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD
        };
    }

    private static final ThreadLocal<Boolean> IN_SYNTH = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<ArrayDeque<LivingEntity>> SUPPRESSED_DMG_EX_DROPS = new ThreadLocal<>();
    private static final IdentityHashMap<ServerLevel, ServerPlayer> BY_LEVEL = new IdentityHashMap<>();
    private static final ItemStack[] LOOTING_SWORDS = new ItemStack[HostCallCodec.DMG_EX_MAX_LOOTING + 1];
    private static volatile MinecraftServer cachedSwordServer;
    private static volatile MethodHandle synthCtor;
    private static volatile MethodHandle cookieFactory;
    private static volatile MethodHandle setGameModeMh;

    /** Implemented by the runtime-generated {@code MarrowSyntheticPlayer} subclass. */
    public interface SynthAccess {
        void marrow$setAttackStrengthTicker(int ticks);
    }

    private Mc264FakePlayer() {}

    private static int[] buildEnderSlots() {
        int[] a = new int[27];
        for (int i = 0; i < 27; i++) a[i] = i;
        return a;
    }

    /** Clears cached synthetic players and looting swords on server stop or adapter detach. */
    public static void reset() {
        IN_SYNTH.remove();
        SUPPRESSED_DMG_EX_DROPS.remove();
        synchronized (BY_LEVEL) {
            BY_LEVEL.clear();
        }
        java.util.Arrays.fill(LOOTING_SWORDS, null);
        cachedSwordServer = null;
        Mc264FluidWorldOps.reset();
    }

    /** Returns {@code true} when {@code entity} is a Marrow synthetic player. */
    public static boolean isSyntheticPlayer(Entity entity) {
        return entity instanceof SynthAccess;
    }

    /** Returns {@code true} while the current thread is executing {@code hcSyntheticPlayerAct}. */
    static boolean isInSyntheticAction() {
        return Boolean.TRUE.equals(IN_SYNTH.get());
    }

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_BLOCK_TOOL_CHECK_FOR -> hcBlockToolCheckFor(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_SYNTHETIC_PLAYER_ACT -> hcSyntheticPlayerAct(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_APPLY_DAMAGE_EX -> hcApplyDamageEx(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_PLAYER_ENDER_CHEST_TRANSFER -> hcEnderChestTransfer(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_SPAWN_AFTER_BREAK -> hcBlockSpawnAfterBreak(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_TELEPORT -> hcEntityTeleport(ad, in, inLen, out, outCap);
            default -> Mc264FluidWorldOps.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /** Pure validation helper for {@code SYNTH_ACT_*} and {@code SYNTH_FLAG_*}. */
    static boolean isValidSynthKindAndFlags(int kind, int flags, int face, int maxOverflow) {
        return kind >= HostCallCodec.SYNTH_ACT_USE_ON_BLOCK
            && kind <= HostCallCodec.SYNTH_ACT_ATTACK_ENTITY
            && (flags & ~HostCallCodec.SYNTH_FLAGS_MASK) == 0
            && face >= 0 && face <= 5
            && maxOverflow >= 0 && maxOverflow <= HostCallCodec.SYNTH_MAX_OVERFLOW;
    }

    /** Pure coordinate-bounds check for synthetic actions and teleports. */
    static boolean isValidWorldCoord(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
            && Math.abs(x) <= MAX_XZ && Math.abs(z) <= MAX_XZ && Math.abs(y) <= MAX_Y;
    }

    static boolean isOperatorOnlyItem(Item item) {
        if (item == null || item == Items.AIR) return false;
        if (item == Items.COMMAND_BLOCK || item == Items.REPEATING_COMMAND_BLOCK
            || item == Items.CHAIN_COMMAND_BLOCK || item == Items.STRUCTURE_BLOCK
            || item == Items.JIGSAW || item == Items.TEST_BLOCK
            || item == Items.TEST_INSTANCE_BLOCK || item == Items.COMMAND_BLOCK_MINECART
            || item == Items.DEBUG_STICK) {
            return true;
        }
        return item instanceof BlockItem bi && bi.getBlock() instanceof GameMasterBlock;
    }

    static boolean isOperatorOnlyBlock(ServerLevel sl, BlockPos pos, BlockState state) {
        if (state == null) return true;
        if (state.getBlock() instanceof GameMasterBlock) return true;
        if (state.hasBlockEntity()) {
            BlockEntity be = sl.getBlockEntity(pos);
            if (be != null && be.getType().onlyOpCanSetNbt()) return true;
        }
        return false;
    }

    // -----------------------------------------------------------------------
    // Runtime-generated MarrowSyntheticPlayer (zero authlib compile dep)
    // -----------------------------------------------------------------------

    private static final class NoopConnection extends Connection {
        NoopConnection() {
            super(PacketFlow.SERVERBOUND);
        }
        @Override public void send(Packet<?> packet) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {}
        @Override public void tick() {}
        @Override public void disconnect(Component reason) {}
        @Override public void disconnect(DisconnectionDetails details) {}
        @Override public void disconnectNonBlocking(DisconnectionDetails details) {}
        @Override public boolean isConnected() { return false; }
        @Override public boolean isMemoryConnection() { return true; }
        @Override public void handleDisconnection() {}
        @Override public void handleDisconnectionOnShutdown() {}
    }

    private static final class NoopPacketListener extends ServerGamePacketListenerImpl {
        NoopPacketListener(MinecraftServer srv, Connection conn, ServerPlayer player, CommonListenerCookie cookie) {
            super(srv, conn, player, cookie);
        }
        @Override public void send(Packet<?> packet) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        @Override public void tick() {}
        @Override public boolean isAcceptingMessages() { return false; }
        @Override public void disconnect(Component reason) {}
        @Override public void disconnect(DisconnectionDetails details) {}
        @Override public void disconnectForShutdown() {}
        @Override public void teleport(double x, double y, double z, float yaw, float pitch) {}
        @Override public void teleport(PositionMoveRotation pos, Set<Relative> relatives) {}
    }

    /** Builds the bytecode for {@code com.marrow.mc264.MarrowSyntheticPlayer extends ServerPlayer}. */
    static byte[] buildSyntheticPlayerClassBytes() {
        ClassDesc cdSelf = ClassDesc.of("com.marrow.mc264.MarrowSyntheticPlayer");
        ClassDesc cdSuper = ClassDesc.of("net.minecraft.server.level.ServerPlayer");
        ClassDesc cdLiving = ClassDesc.of("net.minecraft.world.entity.LivingEntity");
        ClassDesc cdAccess = ClassDesc.of("com.marrow.mc264.Mc264FakePlayer$SynthAccess");
        ClassDesc cdGp = ClassDesc.of("com.mojang.authlib.GameProfile");
        ClassDesc cdCookie = ClassDesc.of("net.minecraft.server.network.CommonListenerCookie");
        ClassDesc cdOptInt = ClassDesc.of("java.util.OptionalInt");
        ClassDesc cdGameType = ClassDesc.of("net.minecraft.world.level.GameType");
        int accPub = ClassFile.ACC_PUBLIC;
        return ClassFile.of().build(cdSelf, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withSuperclass(cdSuper);
            cb.withInterfaceSymbols(cdAccess);

            // public MarrowSyntheticPlayer(MinecraftServer, ServerLevel, UUID, String, ClientInformation)
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor(
                "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/server/level/ServerLevel;"
                    + "Ljava/util/UUID;Ljava/lang/String;Lnet/minecraft/server/level/ClientInformation;)V"),
                accPub, code -> {
                    code.aload(0);
                    code.aload(1);
                    code.aload(2);
                    code.new_(cdGp);
                    code.dup();
                    code.aload(3);
                    code.aload(4);
                    code.invokespecial(cdGp, "<init>",
                        MethodTypeDesc.ofDescriptor("(Ljava/util/UUID;Ljava/lang/String;)V"));
                    code.aload(5);
                    code.invokespecial(cdSuper, "<init>", MethodTypeDesc.ofDescriptor(
                        "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/server/level/ServerLevel;"
                            + "Lcom/mojang/authlib/GameProfile;Lnet/minecraft/server/level/ClientInformation;)V"));
                    code.return_();
                });

            // public static CommonListenerCookie createCookie(UUID, String)
            cb.withMethodBody("createCookie", MethodTypeDesc.ofDescriptor(
                "(Ljava/util/UUID;Ljava/lang/String;)Lnet/minecraft/server/network/CommonListenerCookie;"),
                accPub | ClassFile.ACC_STATIC, code -> {
                    code.new_(cdGp);
                    code.dup();
                    code.aload(0);
                    code.aload(1);
                    code.invokespecial(cdGp, "<init>",
                        MethodTypeDesc.ofDescriptor("(Ljava/util/UUID;Ljava/lang/String;)V"));
                    code.iconst_0();
                    code.invokestatic(cdCookie, "createInitial", MethodTypeDesc.ofDescriptor(
                        "(Lcom/mojang/authlib/GameProfile;Z)Lnet/minecraft/server/network/CommonListenerCookie;"));
                    code.areturn();
                });

            // SynthAccess.marrow$setAttackStrengthTicker(int)
            cb.withMethodBody("marrow$setAttackStrengthTicker", MethodTypeDesc.ofDescriptor("(I)V"),
                accPub, code -> {
                    code.aload(0);
                    code.iload(1);
                    code.putfield(cdLiving, "attackStrengthTicker", ClassDesc.ofDescriptor("I"));
                    code.return_();
                });

            // Always survival, never creative/spectator/gamemaster.
            cb.withMethodBody("gameMode", MethodTypeDesc.ofDescriptor("()Lnet/minecraft/world/level/GameType;"),
                accPub, code -> { code.getstatic(cdGameType, "SURVIVAL", cdGameType); code.areturn(); });
            cb.withMethodBody("isSpectator", MethodTypeDesc.ofDescriptor("()Z"),
                accPub, code -> { code.iconst_0(); code.ireturn(); });
            cb.withMethodBody("isCreative", MethodTypeDesc.ofDescriptor("()Z"),
                accPub, code -> { code.iconst_0(); code.ireturn(); });
            cb.withMethodBody("canUseGameMasterBlocks", MethodTypeDesc.ofDescriptor("()Z"),
                accPub, code -> { code.iconst_0(); code.ireturn(); });

            // Never open menus/GUIs, sleep, take damage, die, tick, award stats, or send chat.
            cb.withMethodBody("openMenu", MethodTypeDesc.ofDescriptor(
                "(Lnet/minecraft/world/MenuProvider;)Ljava/util/OptionalInt;"),
                accPub, code -> {
                    code.invokestatic(cdOptInt, "empty", MethodTypeDesc.ofDescriptor("()Ljava/util/OptionalInt;"));
                    code.areturn();
                });
            cb.withMethodBody("hurtServer", MethodTypeDesc.ofDescriptor(
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z"),
                accPub, code -> { code.iconst_0(); code.ireturn(); });
            cb.withMethodBody("startSleeping", MethodTypeDesc.ofDescriptor("(Lnet/minecraft/core/BlockPos;)Z"),
                accPub, code -> { code.iconst_0(); code.ireturn(); });
            String[][] voidNoops = {
                { "tick", "()V" },
                { "doTick", "()V" },
                { "die", "(Lnet/minecraft/world/damagesource/DamageSource;)V" },
                { "awardStat", "(Lnet/minecraft/stats/Stat;I)V" },
                { "onUpdateAbilities", "()V" },
                { "sendSystemMessage", "(Lnet/minecraft/network/chat/Component;)V" },
                { "sendSystemMessage", "(Lnet/minecraft/network/chat/Component;Z)V" },
                { "sendChatMessage", "(Lnet/minecraft/network/chat/OutgoingChatMessage;ZLnet/minecraft/network/chat/ChatType$Bound;)V" },
                { "openTextEdit", "(Lnet/minecraft/world/level/block/entity/SignBlockEntity;Lnet/minecraft/world/level/block/entity/SignTextSlot;)V" },
                { "openItemGui", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)V" },
                { "openHorseInventory", "(Lnet/minecraft/world/entity/animal/equine/AbstractHorse;Lnet/minecraft/world/Container;)V" },
                { "sendMerchantOffers", "(ILnet/minecraft/world/item/trading/MerchantOffers;IIZZ)V" },
            };
            for (String[] m : voidNoops) {
                cb.withMethodBody(m[0], MethodTypeDesc.ofDescriptor(m[1]), accPub, code -> code.return_());
            }
        });
    }

    private static synchronized void ensureSynthHandles() throws Throwable {
        if (synthCtor != null && cookieFactory != null) return;
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        Class<?> cls;
        try {
            cls = Class.forName("com.marrow.mc264.MarrowSyntheticPlayer", false, Mc264FakePlayer.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            cls = lookup.defineClass(buildSyntheticPlayerClassBytes());
        }
        synthCtor = lookup.findConstructor(cls, MethodType.methodType(
            void.class, MinecraftServer.class, ServerLevel.class, UUID.class, String.class, ClientInformation.class));
        cookieFactory = lookup.findStatic(cls, "createCookie", MethodType.methodType(
            CommonListenerCookie.class, UUID.class, String.class));
        try {
            MethodHandles.Lookup gmLookup = MethodHandles.privateLookupIn(ServerPlayerGameMode.class, lookup);
            setGameModeMh = gmLookup.findVirtual(ServerPlayerGameMode.class, "setGameModeForPlayer",
                MethodType.methodType(void.class, GameType.class, GameType.class));
        } catch (Throwable ignored) {
            setGameModeMh = null;
        }
    }

    /** Returns the cached per-{@link ServerLevel} synthetic {@link ServerPlayer} (server thread only). */
    static ServerPlayer getOrCreate(MinecraftServer srv, ServerLevel level) {
        synchronized (BY_LEVEL) {
            ServerPlayer existing = BY_LEVEL.get(level);
            if (existing != null && !existing.isRemoved()) {
                if (existing.getAdvancements() != null) {
                    existing.getAdvancements().clearTriggers();
                }
                return existing;
            }
        }
        try {
            ensureSynthHandles();
            ClientInformation info = ClientInformation.createDefault();
            ServerPlayer sp = (ServerPlayer) synthCtor.invoke(srv, level, SYNTH_UUID, SYNTH_NAME, info);
            CommonListenerCookie cookie = (CommonListenerCookie) cookieFactory.invoke(SYNTH_UUID, SYNTH_NAME);
            sp.connection = new NoopPacketListener(srv, new NoopConnection(), sp, cookie);
            if (setGameModeMh != null) {
                setGameModeMh.invoke(sp.gameMode, GameType.SURVIVAL, (GameType) null);
            } else {
                GameType.SURVIVAL.updatePlayerAbilities(sp.getAbilities());
            }
            if (sp.getAdvancements() != null) {
                sp.getAdvancements().clearTriggers();
            }
            sp.setServerLevel(level);
            synchronized (BY_LEVEL) {
                BY_LEVEL.put(level, sp);
            }
            return sp;
        } catch (Throwable t) {
            throw new IllegalStateException("Failed creating MarrowSyntheticPlayer", t);
        }
    }

    private static void clearSynthInventory(ServerPlayer sp) {
        sp.getInventory().clearContent();
        for (EquipmentSlot es : EquipHolder.EXTRA) {
            sp.setItemSlot(es, ItemStack.EMPTY);
        }
        sp.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        sp.getInventory().setSelectedSlot(0);
        sp.stopUsingItem();
        if (sp.isPassenger()) {
            sp.stopRiding();
        }
    }

    private static boolean mayActAt(MinecraftServer srv, ServerLevel sl, ServerPlayer synth, ServerPlayer owner, BlockPos pos) {
        if (!sl.isInValidBounds(pos) || !sl.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return false;
        if (!sl.getWorldBorder().isWithinBounds(pos)) return false;
        ServerPlayer checker = owner != null ? owner : synth;
        if (srv.isUnderSpawnProtection(sl, pos, checker)) return false;
        return checker.mayInteract(sl, pos);
    }

    private static void writeStack16(Mc264Adapter ad, byte[] out, int off, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            HostCallCodec.putLe64(out, off, 0L);
            HostCallCodec.putLe32(out, off + 8, 0);
            HostCallCodec.putLe32(out, off + 12, 0);
            return;
        }
        Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        long h = id != null ? Xxh64.hash(id.toString()) : 0L;
        int meta = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(stack);
        HostCallCodec.putLe64(out, off, h);
        HostCallCodec.putLe32(out, off + 8, Math.min(99, stack.getCount()));
        HostCallCodec.putLe32(out, off + 12, meta);
    }

    private static int writeSynthReply(
        Mc264Adapter ad, byte[] out, int outCap, int status, int placedSid,
        long fallbackHash, int fallbackCount, int fallbackMeta
    ) {
        if (outCap < 28) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = (byte) status;
        out[1] = 0; out[2] = 0; out[3] = 0;
        HostCallCodec.putLe32(out, 4, 0);
        HostCallCodec.putLe32(out, 8, placedSid);
        HostCallCodec.putLe64(out, 12, fallbackHash);
        HostCallCodec.putLe32(out, 20, fallbackCount);
        HostCallCodec.putLe32(out, 24, fallbackMeta);
        return 28;
    }

    private static int hcSyntheticPlayerAct(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.SYNTH_ACT_REQ_BYTES) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 28) return HostCallCodec.HC_ERR_TOO_SMALL;
        int kind = in[0] & 0xFF;
        int face = in[1] & 0xFF;
        int maxOverflow = HostCallCodec.getLe16(in, 2);
        int flags = HostCallCodec.getLe32(in, 4);
        int dim = HostCallCodec.getLe32(in, 8);
        int hitX = HostCallCodec.getLe32(in, 12);
        int hitY = HostCallCodec.getLe32(in, 16);
        int hitZ = HostCallCodec.getLe32(in, 20);
        long ownerHi = HostCallCodec.getLe64(in, 24);
        long ownerLo = HostCallCodec.getLe64(in, 32);
        double ax = Double.longBitsToDouble(HostCallCodec.getLe64(in, 40));
        double ay = Double.longBitsToDouble(HostCallCodec.getLe64(in, 48));
        double az = Double.longBitsToDouble(HostCallCodec.getLe64(in, 56));
        float yaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 64));
        float pitch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 68));
        double hx = Double.longBitsToDouble(HostCallCodec.getLe64(in, 72));
        double hy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 80));
        double hz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 88));
        long heldHash = HostCallCodec.getLe64(in, 96);
        int heldCount = HostCallCodec.getLe32(in, 104);
        int heldMeta = HostCallCodec.getLe32(in, 108);
        long targetBits = HostCallCodec.getLe64(in, 112);
        long rsv = HostCallCodec.getLe64(in, 120);

        if (rsv != 0L || !isValidSynthKindAndFlags(kind, flags, face, maxOverflow)
            || !isValidWorldCoord(ax, ay, az) || !isValidWorldCoord(hx, hy, hz)
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)
            || heldCount < 0 || heldCount > 99
            || (heldHash != 0L && heldCount > 0 && heldMeta == ComponentInternBridge.META_ID_INVALID)) {
            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread() || isInSyntheticAction()) {
            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
        }
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null) {
            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
        }
        BlockPos actorBp = BlockPos.containing(ax, ay, az);
        if (!sl.hasChunk(actorBp.getX() >> 4, actorBp.getZ() >> 4) || !sl.getWorldBorder().isWithinBounds(ax, az)) {
            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
        }

        ItemStack held = ItemStack.EMPTY;
        if (heldHash != 0L && heldCount > 0) {
            Item item = ad.resolveItemByHash(heldHash);
            if (item == null || item == Items.AIR) {
                return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
            }
            if (isOperatorOnlyItem(item)) {
                return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
            }
            ItemStack built = ad.buildItemStack(item, heldHash, heldCount, heldMeta, "SYNTH_ACT_HELD");
            if (built == null || built.isEmpty()) {
                return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
            }
            held = built.copy();
        }

        ServerPlayer owner = (ownerHi != 0L || ownerLo != 0L)
            ? srv.getPlayerList().getPlayer(new UUID(ownerHi, ownerLo))
            : null;
        ServerPlayer synth = getOrCreate(srv, sl);
        int maxFit = Math.min(maxOverflow, (outCap - 28) / 16);

        ArrayList<Map.Entry<Holder<Attribute>, AttributeModifier>> appliedMods = null;
        int status = HostCallCodec.SYNTH_STATUS_PASS;
        int placedSid = 0;
        try {
            IN_SYNTH.set(Boolean.TRUE);
            try {
                clearSynthInventory(synth);
                synth.setServerLevel(sl);
                float clampedPitch = Math.clamp(pitch, -90.0f, 90.0f);
                synth.setPos(ax, ay, az);
                synth.setYRot(yaw);
                synth.setYHeadRot(yaw);
                synth.setYBodyRot(yaw);
                synth.setXRot(clampedPitch);
                synth.setOldPosAndRot();
                synth.setDeltaMovement(Vec3.ZERO);
                synth.setOnGround(true);
                synth.resetFallDistance();
                synth.setShiftKeyDown((flags & HostCallCodec.SYNTH_FLAG_SNEAKING) != 0);
                synth.setSprinting(false);
                synth.getInventory().setSelectedSlot(0);
                synth.getInventory().setItem(0, held);

                switch (kind) {
                    case HostCallCodec.SYNTH_ACT_USE_ON_BLOCK -> {
                        BlockPos hitBp = new BlockPos(hitX, hitY, hitZ);
                        if (!mayActAt(srv, sl, synth, owner, hitBp)) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                        }
                        BlockState targetState = sl.getBlockState(hitBp);
                        if (isOperatorOnlyBlock(sl, hitBp, targetState)) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                        }
                        Direction dir = Direction.from3DDataValue(face);
                        Vec3 hitVec = new Vec3(hx, hy, hz);
                        boolean miss = (flags & HostCallCodec.SYNTH_FLAG_HIT_MISS) != 0;
                        boolean inside = (flags & HostCallCodec.SYNTH_FLAG_HIT_INSIDE) != 0;
                        BlockHitResult bhr = miss
                            ? BlockHitResult.miss(hitVec, dir, hitBp)
                            : new BlockHitResult(hitVec, dir, hitBp, inside);
                        if ((flags & HostCallCodec.SYNTH_FLAG_BLOCK_ITEM_ONLY) != 0) {
                            if (!(held.getItem() instanceof BlockItem bi)) {
                                status = HostCallCodec.SYNTH_STATUS_PASS;
                            } else {
                                UseOnContext uoc = new UseOnContext(synth, InteractionHand.MAIN_HAND, bhr);
                                BlockPlaceContext bpc = new BlockPlaceContext(uoc);
                                BlockPos placePos = bpc.getClickedPos();
                                if (!mayActAt(srv, sl, synth, owner, placePos)) {
                                    return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                                }
                                if (sl.getBlockState(placePos).canBeReplaced(bpc)) {
                                    InteractionResult ir = bi.useOn(uoc);
                                    if (ir != null && ir.consumesAction()) {
                                        status = HostCallCodec.SYNTH_STATUS_CONSUMED;
                                        placedSid = Block.getId(sl.getBlockState(placePos));
                                    }
                                }
                            }
                        } else {
                            BlockPos adj = hitBp.relative(dir);
                            if (held.getItem() instanceof BlockItem && !targetState.canBeReplaced()
                                && !mayActAt(srv, sl, synth, owner, adj)) {
                                return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                            }
                            InteractionResult ir = miss ? InteractionResult.PASS
                                : synth.gameMode.useItemOn(synth, sl, synth.getMainHandItem(), InteractionHand.MAIN_HAND, bhr);
                            if (ir != null && ir.consumesAction()) {
                                status = HostCallCodec.SYNTH_STATUS_CONSUMED;
                                placedSid = Block.getId(sl.getBlockState(hitBp));
                            } else if ((flags & HostCallCodec.SYNTH_FLAG_FALLBACK_USE_ITEM) != 0) {
                                ItemStack cur = synth.getMainHandItem();
                                if (!cur.isEmpty()) {
                                    InteractionResult ir2 = synth.gameMode.useItem(synth, sl, cur, InteractionHand.MAIN_HAND);
                                    if (ir2 != null && ir2.consumesAction()) {
                                        status = HostCallCodec.SYNTH_STATUS_CONSUMED;
                                    }
                                }
                            }
                        }
                    }
                    case HostCallCodec.SYNTH_ACT_USE_ITEM -> {
                        if (sl.isInValidBounds(actorBp) && !mayActAt(srv, sl, synth, owner, actorBp)) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                        }
                        ItemStack cur = synth.getMainHandItem();
                        if (!cur.isEmpty()) {
                            InteractionResult ir = synth.gameMode.useItem(synth, sl, cur, InteractionHand.MAIN_HAND);
                            if (ir != null && ir.consumesAction()) {
                                status = HostCallCodec.SYNTH_STATUS_CONSUMED;
                            }
                        }
                    }
                    case HostCallCodec.SYNTH_ACT_INTERACT_ENTITY -> {
                        Entity target = ad.resolveTargetEntity(srv, targetBits, (int) targetBits);
                        if (target == null || target.isRemoved() || target == synth || target.level() != sl) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_PASS, 0, heldHash, heldCount, heldMeta);
                        }
                        BlockPos tbp = target.blockPosition();
                        if (!mayActAt(srv, sl, synth, owner, tbp)) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                        }
                        InteractionResult ir = synth.interactOn(target, InteractionHand.MAIN_HAND, new Vec3(hx, hy, hz));
                        if (ir != null && ir.consumesAction()) {
                            status = HostCallCodec.SYNTH_STATUS_CONSUMED;
                        }
                    }
                    case HostCallCodec.SYNTH_ACT_ATTACK_ENTITY -> {
                        Entity target = ad.resolveTargetEntity(srv, targetBits, (int) targetBits);
                        if (target == null || target.isRemoved() || target == synth || target.level() != sl
                            || !target.isAttackable() || target.isSpectator()) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_PASS, 0, heldHash, heldCount, heldMeta);
                        }
                        BlockPos tbp = target.blockPosition();
                        if (!sl.getWorldBorder().isWithinBounds(tbp) || !sl.hasChunk(tbp.getX() >> 4, tbp.getZ() >> 4)) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                        }
                        if (!held.isEmpty()) {
                            final ArrayList<Map.Entry<Holder<Attribute>, AttributeModifier>> mods = new ArrayList<>();
                            appliedMods = mods;
                            held.forEachModifier(EquipmentSlot.MAINHAND, (attr, mod) -> {
                                AttributeInstance inst = synth.getAttributes().getInstance(attr);
                                if (inst != null) {
                                    inst.addOrUpdateTransientModifier(mod);
                                    mods.add(Map.entry(attr, mod));
                                }
                            });
                        }
                        if ((flags & HostCallCodec.SYNTH_FLAG_FULL_COOLDOWN) != 0 && synth instanceof SynthAccess acc) {
                            acc.marrow$setAttackStrengthTicker(1000);
                        }
                        float prevHp = target instanceof LivingEntity le ? le.getHealth() : -1.0f;
                        int prevHurt = target instanceof LivingEntity le ? le.hurtTime : -1;
                        synth.attack(target);
                        boolean hit = !(target instanceof LivingEntity le)
                            || le.getHealth() < prevHp || le.hurtTime != prevHurt || le.isDeadOrDying();
                        status = hit ? HostCallCodec.SYNTH_STATUS_CONSUMED : HostCallCodec.SYNTH_STATUS_PASS;
                    }
                    default -> {
                        return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
                    }
                }
            } catch (RuntimeException ex) {
                if (ad.runtime() != null && ad.runtime().diagnostics() != null) {
                    ad.runtime().diagnostics().warn("SYNTH_ACT_THREW",
                        "synthetic_player_act kind=" + kind + " threw " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                }
                return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_THREW, 0, heldHash, heldCount, heldMeta);
            } finally {
                if (appliedMods != null) {
                    for (Map.Entry<Holder<Attribute>, AttributeModifier> e : appliedMods) {
                        AttributeInstance inst = synth.getAttributes().getInstance(e.getKey());
                        if (inst != null) inst.removeModifier(e.getValue().id());
                    }
                }
            }

            // Collect updated main hand (slot 0) and any overflow stacks (slots 1..35 + offhand + armor).
            Inventory inv = synth.getInventory();
            ItemStack mainAfter = inv.getItem(0).copy();
            ArrayList<ItemStack> overflow = new ArrayList<>();
            int nonEq = inv.getNonEquipmentItems().size();
            for (int i = 1; i < nonEq; i++) {
                ItemStack s = inv.getItem(i);
                if (!s.isEmpty()) overflow.add(s.copy());
            }
            for (EquipmentSlot es : EquipHolder.EXTRA) {
                ItemStack s = synth.getItemBySlot(es);
                if (!s.isEmpty()) overflow.add(s.copy());
            }
            int writeN = Math.min(overflow.size(), maxFit);
            out[0] = (byte) status;
            out[1] = 0; out[2] = 0; out[3] = 0;
            HostCallCodec.putLe32(out, 4, writeN);
            HostCallCodec.putLe32(out, 8, placedSid);
            writeStack16(ad, out, 12, mainAfter);
            for (int i = 0; i < writeN; i++) {
                writeStack16(ad, out, 28 + i * 16, overflow.get(i));
            }
            // Never void overflow stacks beyond the caller's slice.
            for (int i = writeN; i < overflow.size(); i++) {
                ItemEntity ie = new ItemEntity(sl, ax, ay + 0.25, az, overflow.get(i));
                ie.setDefaultPickUpDelay();
                sl.addFreshEntity(ie);
            }
            return 28 + writeN * 16;
        } finally {
            try {
                clearSynthInventory(synth);
            } finally {
                IN_SYNTH.remove();
            }
        }
    }

    // -----------------------------------------------------------------------
    // HC_APPLY_DAMAGE_EX (offline player credit + Looting)
    // -----------------------------------------------------------------------

    private static ItemStack getLootingSword(MinecraftServer srv, int level) {
        if (level <= 0) return ItemStack.EMPTY;
        int lvl = Math.min(level, HostCallCodec.DMG_EX_MAX_LOOTING);
        if (cachedSwordServer != srv) {
            java.util.Arrays.fill(LOOTING_SWORDS, null);
            cachedSwordServer = srv;
        }
        ItemStack cached = LOOTING_SWORDS[lvl];
        if (cached != null) return cached;
        ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
        Optional<Holder.Reference<Enchantment>> loot = srv.registryAccess()
            .lookup(Registries.ENCHANTMENT)
            .flatMap(r -> r.get(Enchantments.LOOTING));
        loot.ifPresent(h -> sword.enchant(h, lvl));
        LOOTING_SWORDS[lvl] = sword;
        return sword;
    }

    private static Holder<DamageType> resolveDamageType(MinecraftServer srv, long hash) {
        if (hash == 0L) return null;
        var regOpt = srv.registryAccess().lookup(Registries.DAMAGE_TYPE);
        if (regOpt.isEmpty()) return null;
        var reg = regOpt.get();
        for (Holder.Reference<DamageType> ref : reg.listElements().toList()) {
            if (Xxh64.hash(ref.key().identifier().toString()) == hash) {
                return ref;
            }
        }
        return null;
    }

    static boolean isValidDamageExArgs(long targetBits, float amount, int flags) {
        return targetBits != 0L && Float.isFinite(amount) && amount >= 0.0f
            && (flags & ~HostCallCodec.DMG_EX_FLAGS_MASK) == 0;
    }

    /**
     * Scopes vanilla death-loot suppression ({@link HostCallCodec#DMG_EX_SUPPRESS_DROPS}) to a
     * non-player {@code target} for the duration of one synchronous {@code hurtServer} call on this
     * thread. Uses identity comparison and stack discipline so nested calls for the same entity stay
     * suppressed until the outermost call exits, and unrelated entities are unaffected.
     */
    static boolean pushSuppressDeathLoot(LivingEntity target) {
        if (target == null || target instanceof Player) {
            return false;
        }
        ArrayDeque<LivingEntity> q = SUPPRESSED_DMG_EX_DROPS.get();
        if (q == null) {
            q = new ArrayDeque<>(2);
            SUPPRESSED_DMG_EX_DROPS.set(q);
        }
        q.addLast(target);
        return true;
    }

    /** Pops one matching {@link #pushSuppressDeathLoot(LivingEntity)} entry by object identity. */
    static void popSuppressDeathLoot(LivingEntity target) {
        if (target == null) {
            return;
        }
        ArrayDeque<LivingEntity> q = SUPPRESSED_DMG_EX_DROPS.get();
        if (q == null || q.isEmpty()) {
            return;
        }
        if (q.peekLast() == target) {
            q.removeLast();
        } else {
            var it = q.descendingIterator();
            while (it.hasNext()) {
                if (it.next() == target) {
                    it.remove();
                    break;
                }
            }
        }
        if (q.isEmpty()) {
            SUPPRESSED_DMG_EX_DROPS.remove();
        }
    }

    /**
     * Returns {@code true} when {@code entity} is a non-player {@link LivingEntity} currently inside
     * a synchronous {@code HC_APPLY_DAMAGE_EX} hit with {@link HostCallCodec#DMG_EX_SUPPRESS_DROPS}.
     */
    static boolean isDeathLootSuppressed(LivingEntity entity) {
        if (entity == null || entity instanceof Player) {
            return false;
        }
        ArrayDeque<LivingEntity> q = SUPPRESSED_DMG_EX_DROPS.get();
        if (q == null || q.isEmpty()) {
            return false;
        }
        for (LivingEntity e : q) {
            if (e == entity) {
                return true;
            }
        }
        return false;
    }

    private static int hcApplyDamageEx(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 36) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        long targetBits = HostCallCodec.getLe64(in, 0);
        long dtHash = HostCallCodec.getLe64(in, 8);
        long attackerBits = HostCallCodec.getLe64(in, 16);
        float amount = Float.intBitsToFloat(HostCallCodec.getLe32(in, 24));
        int flags = HostCallCodec.getLe32(in, 28);
        int looting = Math.min(in[32] & 0xFF, HostCallCodec.DMG_EX_MAX_LOOTING);
        if (!isValidDamageExArgs(targetBits, amount, flags)) {
            return replyBool(out, outCap, false);
        }
        Entity target = ad.resolveTargetEntity(srv, targetBits, (int) targetBits);
        if (target == null || target.isRemoved() || !(target.level() instanceof ServerLevel sl)) {
            return replyBool(out, outCap, false);
        }
        Entity attacker = attackerBits != 0L ? ad.resolveTargetEntity(srv, attackerBits, (int) attackerBits) : null;
        boolean asPlayer = (flags & HostCallCodec.DMG_EX_AS_PLAYER) != 0;
        boolean suppressDrops = (flags & HostCallCodec.DMG_EX_SUPPRESS_DROPS) != 0;
        ServerPlayer synth = null;
        if (attacker == null && asPlayer) {
            synth = getOrCreate(srv, sl);
            synth.setServerLevel(sl);
            synth.setPos(target.getX(), target.getY(), target.getZ());
            synth.setOldPosAndRot();
            attacker = synth;
        }
        Holder<DamageType> dt = resolveDamageType(srv, dtHash);
        DamageSource src;
        if (dt != null) {
            src = attacker != null ? new DamageSource(dt, attacker) : new DamageSource(dt);
        } else if (attacker instanceof Player p) {
            src = sl.damageSources().playerAttack(p);
        } else if (attacker != null) {
            Holder<DamageType> gen = srv.registryAccess().lookup(Registries.DAMAGE_TYPE)
                .flatMap(r -> r.get(DamageTypes.GENERIC)).orElse(null);
            src = gen != null ? new DamageSource(gen, attacker) : sl.damageSources().generic();
        } else {
            src = sl.damageSources().generic();
        }

        int prevTempLoot = 0;
        boolean setTempLoot = false;
        LivingEntity suppressedTarget = null;
        try {
            if (synth != null && looting > 0) {
                synth.getInventory().setSelectedSlot(0);
                synth.getInventory().setItem(0, getLootingSword(srv, looting).copy());
            } else if (attacker instanceof LivingEntity && looting > 0) {
                prevTempLoot = Mc264Attributes.pushTempLootingFloor(looting);
                setTempLoot = true;
            }
            if (asPlayer && target instanceof LivingEntity le && attacker instanceof Player p) {
                le.setLastHurtByPlayer(p, 100);
            }
            if (suppressDrops && target instanceof LivingEntity le && pushSuppressDeathLoot(le)) {
                suppressedTarget = le;
            }
            boolean hurt = target.hurtServer(sl, src, amount);
            return replyBool(out, outCap, hurt);
        } finally {
            if (suppressedTarget != null) {
                popSuppressDeathLoot(suppressedTarget);
            }
            if (synth != null) {
                clearSynthInventory(synth);
            }
            if (setTempLoot) {
                Mc264Attributes.restoreTempLootingFloor(prevTempLoot);
            }
        }
    }

    // -----------------------------------------------------------------------
    // HC_PLAYER_ENDER_CHEST_TRANSFER
    // -----------------------------------------------------------------------

    private static int hcEnderChestTransfer(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 32) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe64(out, 0, 0L);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return 8;
        int playerId = HostCallCodec.getLe32(in, 0);
        int reqSlot = HostCallCodec.getLe16(in, 4);
        int keepPerSlot = HostCallCodec.getLe16(in, 6);
        long itemHash = HostCallCodec.getLe64(in, 8);
        int metaId = HostCallCodec.getLe32(in, 16);
        boolean simulate = in[20] != 0;
        long delta = HostCallCodec.getLe64(in, 24);
        if (playerId == 0 || delta == 0L || itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) {
            return 8;
        }
        if (reqSlot != HostCallCodec.STORAGE_SLOT_ANY && (reqSlot < 0 || reqSlot >= 27)) {
            return 8;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.isSpectator() || isSyntheticPlayer(sp)) {
            return 8;
        }
        PlayerEnderChestContainer ec = sp.getEnderChestInventory();
        if (ec == null || ec.getContainerSize() < 27) return 8;
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) return 8;
        ItemStack template = ad.buildItemStack(item, itemHash, 1, metaId, "ENDER_CHEST_TRANSFER_META");
        if (template == null || template.isEmpty()) return 8;
        int[] slots = reqSlot == HostCallCodec.STORAGE_SLOT_ANY ? ALL_ENDER_SLOTS : new int[] { reqSlot };
        long moved = Mc264PortBeOps.applyContainerDelta(ec, null, slots, template, delta, keepPerSlot, simulate);
        HostCallCodec.putLe64(out, 0, moved);
        return 8;
    }

    // -----------------------------------------------------------------------
    // HC_BLOCK_TOOL_CHECK_FOR & HC_BLOCK_SPAWN_AFTER_BREAK
    // -----------------------------------------------------------------------

    private static int hcBlockToolCheckFor(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe32(out, 0, 0);
        if (ad == null) return 4;
        long itemHash = HostCallCodec.getLe64(in, 0);
        int metaId = HostCallCodec.getLe32(in, 8);
        int stateId = HostCallCodec.getLe32(in, 12);
        if (metaId == ComponentInternBridge.META_ID_INVALID) return 4;
        BlockState state = ad.resolveBlockState(stateId, "block_tool_check_for");
        if (state == null) return 4;
        ItemStack stack = ItemStack.EMPTY;
        if (itemHash != 0L) {
            Item item = ad.resolveItemByHash(itemHash);
            if (item == null || item == Items.AIR) return 4;
            ItemStack built = ad.buildItemStack(item, itemHash, 1, metaId, "BLOCK_TOOL_CHECK_FOR_META");
            if (built == null) return 4;
            stack = built;
        }
        HostCallCodec.putLe32(out, 0, Mc264BlockOps.computeToolCheckMask(stack, state));
        return 4;
    }

    private static int hcBlockSpawnAfterBreak(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 36) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int stateId = HostCallCodec.getLe32(in, 16);
        int toolMeta = HostCallCodec.getLe32(in, 20);
        long toolHash = HostCallCodec.getLe64(in, 24);
        boolean dropXp = in[32] != 0;
        if (stateId == 0 || toolMeta == ComponentInternBridge.META_ID_INVALID) {
            return replyBool(out, outCap, false);
        }
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null) return replyBool(out, outCap, false);
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInValidBounds(pos) || !sl.hasChunk(x >> 4, z >> 4)) {
            return replyBool(out, outCap, false);
        }
        BlockState state = ad.resolveBlockState(stateId, "block_spawn_after_break");
        if (state == null || state.isAir()) return replyBool(out, outCap, false);
        ItemStack tool = ItemStack.EMPTY;
        if (toolHash != 0L) {
            Item item = ad.resolveItemByHash(toolHash);
            if (item != null && item != Items.AIR) {
                ItemStack built = ad.buildItemStack(item, toolHash, 1, toolMeta, "SPAWN_AFTER_BREAK_TOOL");
                if (built == null) return replyBool(out, outCap, false);
                tool = built;
            }
        }
        state.spawnAfterBreak(sl, pos, tool, dropXp, null);
        return replyBool(out, outCap, true);
    }

    // -----------------------------------------------------------------------
    // HC_ENTITY_TELEPORT (cross-dimension non-player TeleportTransition)
    // -----------------------------------------------------------------------

    private static int hcEntityTeleport(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 48) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe64(out, 0, 0L);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return 8;
        long entityBits = HostCallCodec.getLe64(in, 0);
        int dim = HostCallCodec.getLe32(in, 8);
        int flags = HostCallCodec.getLe32(in, 12);
        double x = Double.longBitsToDouble(HostCallCodec.getLe64(in, 16));
        double y = Double.longBitsToDouble(HostCallCodec.getLe64(in, 24));
        double z = Double.longBitsToDouble(HostCallCodec.getLe64(in, 32));
        float yaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        float pitch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 44));
        if (entityBits == 0L || (flags & ~HostCallCodec.ENTITY_TP_FLAGS_MASK) != 0
            || !isValidWorldCoord(x, y, z) || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return 8;
        }
        Entity entity = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (entity == null || entity.isRemoved() || entity instanceof Player
            || !(entity.level() instanceof ServerLevel src)) {
            return 8;
        }
        ServerLevel dst = ad.levelForDim(dim);
        if (dst == null || !dst.getWorldBorder().isWithinBounds(x, z)) return 8;
        if (!entity.canTeleport(src, dst)) return 8;
        Vec3 vel = (flags & HostCallCodec.ENTITY_TP_KEEP_VELOCITY) != 0 ? entity.getDeltaMovement() : Vec3.ZERO;
        float clampedPitch = Math.clamp(pitch, -90.0f, 90.0f);
        TeleportTransition transition = new TeleportTransition(
            dst, new Vec3(x, y, z), vel, yaw, clampedPitch, TeleportTransition.DO_NOTHING);
        Entity result = entity.teleport(transition);
        if (result == null || result.isRemoved()) return 8;
        result.resetFallDistance();
        HostCallCodec.putLe64(out, 0, Mc264Adapter.liveEntityId(result.getId()));
        return 8;
    }
}
