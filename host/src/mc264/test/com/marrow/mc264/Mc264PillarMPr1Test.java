package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.Lifecycle;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.gameevent.vibrations.VibrationSystem;

/**
 * Unit tests for Pillar M PR 1: {@code GAP-EXP-00} (3 distinct {@code ENT_NON_LIVING} renderer
 * providers in {@link MappedRegistry}), {@link Mc264MobRenderer}, {@link McntExtDir}
 * ({@code MEXT}/{@code MGEV}/{@code MSEG} + chaining + corrupt rejection), {@code SPAWN_KIND_FINALIZE},
 * {@code MLM1} loot actor offsets, {@link Mc264Wearables#matchesSkinModel}, flag disjointness,
 * {@link MarrowEntity.Hostile}, {@link SpawnEggItem}, and custom {@link GameEvent} vibration frequency.
 */
public final class Mc264PillarMPr1Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static int checks;

    private Mc264PillarMPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarMPr1Test] FAIL: " + msg);
    }

    private static McntDefs.EntityDef entityDef(int defId, String id, float width, float height, int flags) {
        return new McntDefs.EntityDef(
            defId, id, Xxh64.hash(id), 0, 0,
            width, height, height * 0.85f, 20.0f, 0.25f, 2.0f, 0.0f,
            8, 3, McntDefs.SPAWN_MONSTER, flags, 0
        );
    }

    private static void testConstantsAndCodecs() {
        check(PlayerInvSync.PLAYER_FLAG_ON_CLIMBABLE == (1 << 16), "ON_CLIMBABLE bit 16");
        check(PlayerInvSync.PLAYER_FLAG_USING_ITEM == (1 << 17), "USING_ITEM bit 17");
        check(PlayerInvSync.PLAYER_FLAG_SWINGING == (1 << 18), "SWINGING bit 18");
        check(ServerEventCodec.ED_FLAG_PICKUP_DELAY == (1 << 12), "ED_FLAG_PICKUP_DELAY bit 12");
        check(WearablesCodec.ATTACH_FLAG_HURT_OVERLAY == (1 << 5), "ATTACH_FLAG_HURT_OVERLAY bit 5");
        check(WearablesCodec.ATTACH_FLAG_MASK == 0x3F, "ATTACH_FLAG_MASK 0x3F");
        check(HostCoreRuntime.COMBAT_FLAG_PLAIN_ENTITY == (1 << 9), "COMBAT_FLAG_PLAIN_ENTITY bit 9");
        check(McntDefs.ENT_HOSTILE == (1 << 10), "ENT_HOSTILE bit 10");
        check(McntDefs.ENT_PERSISTENT == (1 << 11), "ENT_PERSISTENT bit 11");
        check(McntDefs.ENT_SILENT_DEFAULT_SOUNDS == (1 << 12), "ENT_SILENT_DEFAULT_SOUNDS bit 12");
        check(McntDefs.ENT_MOB_RENDERER == (1 << 13), "ENT_MOB_RENDERER bit 13");
        check(McntDefs.ENT_NO_SHADOW == (1 << 14), "ENT_NO_SHADOW bit 14");
        check(McntDefs.ENT_NO_DROWN == (1 << 15), "ENT_NO_DROWN bit 15");
        check(McntDefs.ENT_NO_FLUID_PUSH == (1 << 16), "ENT_NO_FLUID_PUSH bit 16");
        check(McntDefs.ENT_CAN_RIDE_BOAT == (1 << 17), "ENT_CAN_RIDE_BOAT bit 17");
        check(McntExtDir.MCNT_MEXT_DIR_EXT_OFF == 0x11C, "MEXT dir ext off 0x11C");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_MATCH_COOKING), "SYNC_OP_MATCH_COOKING in range");
        check(PlayerOpsCodec.SUB_SET_CONTAINER_LOOT_TABLE == 24, "SUB_SET_CONTAINER_LOOT_TABLE");
        check(PlayerOpsCodec.SUB_EMIT_GAME_EVENT == 25, "SUB_EMIT_GAME_EVENT");
        check(PlayerOpsCodec.SUB_ENTITY_SET_AABB == 26, "SUB_ENTITY_SET_AABB");
        check(PlayerOpsCodec.SUB_ENTITY_SET_PICK_ITEM == 27, "SUB_ENTITY_SET_PICK_ITEM");
        check(HostCallCodec.MLM1_EDITS_OFF + HostCallCodec.LOOT_MAX_EDITS * 32 <= HostCallCodec.MLM1_THIS_ENTITY_OFF,
            "MLM1 actor offsets do not overlap edits");
        check(HostCallCodec.MLM1_ATTACKER_ENTITY_OFF + 8 <= HostCallCodec.LOOT_MAILBOX_BYTES,
            "MLM1 actor offsets fit inside 16 KiB mailbox");

        // SPAWN_KIND_FINALIZE round-trip.
        byte[] sbuf = new byte[ServerEventCodec.ENTITY_SPAWN_EVENT_BYTES];
        int multBits = Float.floatToRawIntBits(0.625f);
        int n = ServerEventCodec.encodeEntitySpawnEvent(
            sbuf, 0, ServerEventCodec.SPAWN_KIND_FINALIZE, 0, 0,
            ServerEventCodec.SPAWN_FLAG_HARD | ServerEventCodec.SPAWN_FLAG_BABY,
            0, 4242, multBits, Xxh64.hash("minecraft:zombie"), 1.0, 64.0, 2.0);
        check(n == 48, "SPAWN_KIND_FINALIZE encodes 48 B");
        ByteBuffer sb = ByteBuffer.wrap(sbuf).order(ByteOrder.LITTLE_ENDIAN);
        check(sbuf[0] == ServerEventCodec.SPAWN_KIND_FINALIZE, "kind == 4");
        check((sbuf[3] & 0xFF) == (ServerEventCodec.SPAWN_FLAG_HARD | ServerEventCodec.SPAWN_FLAG_BABY), "hard+baby flags");
        check(sb.getInt(8) == 4242, "mob entity id in player_id");
        check(sb.getInt(12) == multBits, "special multiplier bits in pad");

        // Mc264Wearables slim/wide filter (including non-player wide default).
        check(Mc264Wearables.matchesSkinModel(0, false), "unflagged matches wide");
        check(Mc264Wearables.matchesSkinModel(0, true), "unflagged matches slim");
        check(Mc264Wearables.matchesSkinModel(WearablesCodec.ATTACH_FLAG_SLIM_ONLY, true), "slim_only matches slim");
        check(!Mc264Wearables.matchesSkinModel(WearablesCodec.ATTACH_FLAG_SLIM_ONLY, false), "slim_only skips wide/mob");
        check(Mc264Wearables.matchesSkinModel(WearablesCodec.ATTACH_FLAG_WIDE_ONLY, false), "wide_only matches wide/mob");
        check(!Mc264Wearables.matchesSkinModel(WearablesCodec.ATTACH_FLAG_WIDE_ONLY, true), "wide_only skips slim");

        // Distinct provider instances without needing full Bootstrap.
        EntityRendererProvider<MarrowPlainEntity> p1 = Mc264FluidsClient.newPlainNoopRendererProvider();
        EntityRendererProvider<MarrowPlainEntity> p2 = Mc264FluidsClient.newPlainNoopRendererProvider();
        EntityRendererProvider<MarrowPlainEntity> p3 = Mc264FluidsClient.newPlainNoopRendererProvider();
        check(p1 != p2 && p2 != p3 && p1 != p3, "3 plain entity renderer providers are distinct instances");

        check(Enemy.class.isAssignableFrom(MarrowEntity.Hostile.class), "MarrowEntity.Hostile implements Enemy");
        check(!Enemy.class.isAssignableFrom(MarrowEntity.class), "plain MarrowEntity does not implement Enemy");
    }

    private static void testMextParser() {
        byte[] sFart = "artifacts:fart".getBytes(StandardCharsets.UTF_8);
        byte[] sMimic = "artifacts:mimic".getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = sFart.length + sMimic.length;
        int msegOff = (poolOff + poolLen + 7) & ~7;
        int msegLen = 16 + McntExtDir.STRIDE_SPAWN_EGG;
        int mgevOff = (msegOff + msegLen + 7) & ~7;
        int mgevLen = 16 + McntExtDir.STRIDE_GAME_EVENT;
        int mext1Off = (mgevOff + mgevLen + 7) & ~7;
        int mext1Len = 16 + 2 * 16;
        int mext2Off = (mext1Off + mext1Len + 7) & ~7;
        int mext2Len = 16 + 16;
        int total = mext2Off + mext2Len;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mext1Off);
        System.arraycopy(sFart, 0, raw, poolOff, sFart.length);
        System.arraycopy(sMimic, 0, raw, poolOff + sFart.length, sMimic.length);

        long eggHash = Xxh64.hash("artifacts:mimic_spawn_egg");
        long mimicHash = Xxh64.hash("artifacts:mimic");
        bb.putInt(msegOff, McntExtDir.MSEG_MAGIC);
        bb.putInt(msegOff + 4, 1);
        bb.putInt(msegOff + 8, McntExtDir.STRIDE_SPAWN_EGG);
        bb.putInt(msegOff + 12, McntExtDir.MSEG_VERSION);
        bb.putLong(msegOff + 16, eggHash);
        bb.putInt(msegOff + 24, sFart.length);
        bb.putInt(msegOff + 28, sMimic.length);
        bb.putLong(msegOff + 32, mimicHash);

        long fartHash = Xxh64.hash("artifacts:fart");
        bb.putInt(mgevOff, McntExtDir.MGEV_MAGIC);
        bb.putInt(mgevOff + 4, 1);
        bb.putInt(mgevOff + 8, McntExtDir.STRIDE_GAME_EVENT);
        bb.putInt(mgevOff + 12, McntExtDir.MGEV_VERSION);
        bb.putLong(mgevOff + 16, fartHash);
        bb.putInt(mgevOff + 24, 0);
        bb.putInt(mgevOff + 28, sFart.length);
        bb.putShort(mgevOff + 32, (short) 16);
        raw[mgevOff + 34] = 3;

        // Block 1: MSEG + MGEV, chained to block 2 with optional unknown tag.
        bb.putInt(mext1Off, McntExtDir.MEXT_MAGIC);
        bb.putShort(mext1Off + 4, (short) 1);
        bb.putShort(mext1Off + 6, (short) 2);
        bb.putInt(mext1Off + 8, mext2Off);
        bb.putInt(mext1Off + 16, McntExtDir.MSEG_MAGIC);
        bb.putInt(mext1Off + 20, msegOff);
        bb.putInt(mext1Off + 24, msegLen);
        bb.putShort(mext1Off + 28, (short) 1);
        bb.putInt(mext1Off + 32, McntExtDir.MGEV_MAGIC);
        bb.putInt(mext1Off + 36, mgevOff);
        bb.putInt(mext1Off + 40, mgevLen);
        bb.putShort(mext1Off + 44, (short) 1);

        bb.putInt(mext2Off, McntExtDir.MEXT_MAGIC);
        bb.putShort(mext2Off + 4, (short) 1);
        bb.putShort(mext2Off + 6, (short) 1);
        bb.putInt(mext2Off + 16, 0x5A5A_5A5A);
        bb.putInt(mext2Off + 20, total);
        bb.putInt(mext2Off + 24, 0);
        bb.putShort(mext2Off + 28, (short) 1);

        McntExtDir.Parsed parsed = McntExtDir.parse(raw);
        check(parsed.gameEvents().length == 1, "1 game event parsed");
        check("artifacts:fart".equals(parsed.gameEvents()[0].id())
            && parsed.gameEvents()[0].radius() == 16
            && parsed.gameEvents()[0].vibrationFreq() == 3, "fart game event fields");
        check(parsed.spawnEggs().length == 1, "1 spawn egg parsed");
        check(parsed.spawnEggs()[0].itemHash() == eggHash
            && "artifacts:mimic".equals(parsed.spawnEggs()[0].entityId()), "mimic spawn egg fields");

        // Reject unknown REQUIRED tag.
        bb.putShort(mext2Off + 30, (short) McntExtDir.ENTRY_FLAG_REQUIRED);
        boolean rejectedReq = false;
        try { McntExtDir.parse(raw); } catch (IllegalArgumentException expected) { rejectedReq = true; }
        check(rejectedReq, "unknown REQUIRED tag rejected");
        bb.putShort(mext2Off + 30, (short) 0);

        // Reject self-cycle next_off.
        bb.putInt(mext1Off + 8, mext1Off);
        boolean rejectedCycle = false;
        try { McntExtDir.parse(raw); } catch (IllegalArgumentException expected) { rejectedCycle = true; }
        check(rejectedCycle, "self-cycle next_off rejected");
    }

    private static void unfreeze(Registry<?> reg, boolean intrusive) throws Exception {
        Field fr = MappedRegistry.class.getDeclaredField("frozen");
        fr.setAccessible(true);
        fr.setBoolean(reg, false);
        if (intrusive) {
            Field ih = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            ih.set(reg, new IdentityHashMap<>());
        }
    }

    private static void testBootstrappedRegistries() throws Exception {
        unfreeze(BuiltInRegistries.ENTITY_TYPE, true);
        unfreeze(BuiltInRegistries.GAME_EVENT, false);
        unfreeze(BuiltInRegistries.ITEM, true);

        // Mc264MobRenderer shadow radius and distinct provider instances.
        McntDefs.EntityDef mimic = entityDef(0, "artifacts:mimic", 0.9f, 0.9f, McntDefs.ENT_MOB_RENDERER | McntDefs.ENT_HOSTILE);
        McntDefs.EntityDef noShadow = entityDef(1, "artifacts:ghost", 0.9f, 0.9f, McntDefs.ENT_MOB_RENDERER | McntDefs.ENT_NO_SHADOW);
        check(Math.abs(Mc264MobRenderer.shadowRadiusFor(mimic) - 0.45f) < 1e-6f, "mimic shadow radius 0.45");
        check(Mc264MobRenderer.shadowRadiusFor(noShadow) == 0.0f, "ENT_NO_SHADOW shadow radius 0.0");
        check(Mc264MobRenderer.newProvider(mimic) != Mc264MobRenderer.newProvider(mimic), "distinct MobRenderer providers");

        // GAP-EXP-00: register 3 ENT_NON_LIVING entities and bind all 3 into a real MappedRegistry.
        String[] ids = {
            "pm1:photograph_frame",
            "pm1:glass_photograph_frame",
            "pm1:camera_stand"
        };
        for (int i = 0; i < ids.length; i++) {
            McntDefs.EntityDef ed = entityDef(900 + i, ids[i], 0.5f, 0.5f,
                McntDefs.ENT_NON_LIVING | McntDefs.ENT_SUMMONABLE | McntDefs.ENT_SAVEABLE);
            EntityType<MarrowPlainEntity> t = MarrowPlainEntity.register(ed, Identifier.parse(ids[i]));
            check(t != null, "registered plain entity " + ids[i]);
        }
        Mc264BlockExtras.markPlainEntityRegistered();
        ResourceKey<Registry<EntityRendererProvider<?>>> regKey =
            ResourceKey.createRegistryKey(Identifier.parse("pm1:test_entity_renderers"));
        MappedRegistry<EntityRendererProvider<?>> rendererReg = new MappedRegistry<>(regKey, Lifecycle.stable());
        Mc264FluidsClient.registerPlainEntityRenderers(rendererReg);
        rendererReg.freeze();
        for (String id : ids) {
            check(rendererReg.containsKey(Identifier.parse(id)), "renderer registered for " + id);
        }
        check(rendererReg.getValue(Identifier.parse(ids[0])) != rendererReg.getValue(Identifier.parse(ids[1])),
            "distinct renderer provider values 0 vs 1");
        check(rendererReg.getValue(Identifier.parse(ids[1])) != rendererReg.getValue(Identifier.parse(ids[2])),
            "distinct renderer provider values 1 vs 2");

        // MGEV: custom GameEvent + VibrationSystem frequency.
        McntExtDir.GameEventDef fart = new McntExtDir.GameEventDef(
            "pm1:fart", Xxh64.hash("pm1:fart"), 16, 3);
        int added = Mc264EntityCombat.registerGameEvents(new McntExtDir.GameEventDef[] { fart }, null);
        check(added == 1, "registered custom GameEvent pm1:fart");
        ResourceKey<GameEvent> fartKey = ResourceKey.create(Registries.GAME_EVENT, Identifier.parse("pm1:fart"));
        check(BuiltInRegistries.GAME_EVENT.containsKey(fartKey), "GAME_EVENT contains pm1:fart");
        Field byVal = MappedRegistry.class.getDeclaredField("byValue");
        byVal.setAccessible(true);
        java.util.Map<?, ?> bv = (java.util.Map<?, ?>) byVal.get(BuiltInRegistries.GAME_EVENT);
        GameEvent foundGe = null;
        for (java.util.Map.Entry<?, ?> entry : bv.entrySet()) {
            if (entry.getValue() instanceof net.minecraft.core.Holder.Reference<?> hr
                && fartKey.equals(hr.key()) && entry.getKey() instanceof GameEvent ge) {
                foundGe = ge;
                break;
            }
        }
        check(foundGe != null && foundGe.notificationRadius() == 16, "fart radius 16");
        check(VibrationSystem.getGameEventFrequency(fartKey) == 3, "fart vibration frequency 3");
        Mc264EntityCombat.resetGameEventCache();
        check(VibrationSystem.getGameEventFrequency(fartKey) == 0, "resetGameEventCache removes custom frequency");

        // MSEG: SpawnEggItem via Item.Properties.spawns(EntityType<?>).
        EntityType<?> pig = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace("pig"));
        ResourceKey<Item> eggKey = ResourceKey.create(Registries.ITEM, Identifier.parse("pm1:test_pig_egg"));
        final EntityType<?>[] boundType = new EntityType<?>[1];
        Item.Properties props = new Item.Properties() {
            @Override
            public <T> Item.Properties component(net.minecraft.core.component.DataComponentType<T> type, T value) {
                if (type == net.minecraft.core.component.DataComponents.ENTITY_DATA
                    && value instanceof net.minecraft.world.item.component.TypedEntityData<?> ted
                    && ted.type() instanceof EntityType<?> et) {
                    boundType[0] = et;
                }
                return super.component(type, value);
            }
        }.setId(eggKey).spawns(pig);
        SpawnEggItem egg = Registry.register(BuiltInRegistries.ITEM, eggKey, new SpawnEggItem(props));
        check(egg != null && BuiltInRegistries.ITEM.containsKey(eggKey), "SpawnEggItem registered in ITEM");
        check(boundType[0] == pig, "Item.Properties.spawns binds ENTITY_DATA to target EntityType");
    }

    private static byte[] lootTablePayload(int dim, int x, int y, int z, long seed, byte[] idBytes) {
        ByteBuffer b = ByteBuffer.allocate(CombatEntityCodec.SET_CONTAINER_LOOT_TABLE_HDR_BYTES + idBytes.length)
            .order(ByteOrder.LITTLE_ENDIAN);
        b.putShort(0, (short) PlayerOpsCodec.SUB_SET_CONTAINER_LOOT_TABLE);
        b.putShort(2, (short) 0);
        b.putInt(4, 0);
        b.putInt(8, dim);
        b.putInt(12, x);
        b.putInt(16, y);
        b.putInt(20, z);
        b.putLong(24, seed);
        b.putInt(32, idBytes.length);
        if (idBytes.length > 0) {
            System.arraycopy(idBytes, 0, b.array(), 36, idBytes.length);
        }
        return b.array();
    }

    private static byte[] lootTablePayload(int dim, int x, int y, int z, long seed, String tableId) {
        return lootTablePayload(dim, x, y, z, seed, tableId.getBytes(StandardCharsets.UTF_8));
    }

    private static ClassModel readClassModel(String resource) throws IOException {
        try (InputStream in = Mc264PillarMPr1Test.class.getClassLoader().getResourceAsStream(resource)) {
            check(in != null, "class resource present: " + resource);
            return ClassFile.of().parse(in.readAllBytes());
        }
    }

    /**
     * Issue #828 compile-only contract checks: runs unconditionally on the 18-JAR
     * {@code MARROW_MC264_CP} without requiring {@link Bootstrap}.
     */
    private static void testSetContainerLootTableContract() throws IOException {
        Mc264EntityCombat.resetDeferredLootTables();
        check(!Mc264EntityCombat.hasDeferredLootTables(), "i828: deferred loot queue starts empty");

        // Bounds/null guards must fail closed without touching the adapter.
        byte[] sample = lootTablePayload(0, 1, 64, 2, 7L, "lostcities:chests/lostcitychest");
        check(!Mc264EntityCombat.handleSetContainerLootTable(null, null, 0, 36), "i828: null payload rejected");
        check(!Mc264EntityCombat.handleSetContainerLootTable(null, sample, -1, sample.length),
            "i828: negative offset rejected");
        check(!Mc264EntityCombat.handleSetContainerLootTable(null, sample, 1, sample.length),
            "i828: offset overflow rejected");
        check(!Mc264EntityCombat.handleSetContainerLootTable(null, sample, 0, 35),
            "i828: short header rejected");

        ClassModel combat = readClassModel("com/marrow/mc264/Mc264EntityCombat.class");
        Set<String> lootMethods = Set.of(
            "handleSetContainerLootTable",
            "applyLootTableToChunk",
            "flushDeferredLootTablesForChunk",
            "drainDeferredLootTables"
        );
        Set<String> forbiddenNames = Set.of(
            "getChunk",
            "getChunkAt",
            "hasChunk",
            "hasChunkAt",
            "blockEntityChanged",
            "updateNeighbourForOutputSignal"
        );
        Set<String> levelOwners = Set.of(
            "net/minecraft/world/level/Level",
            "net/minecraft/server/level/ServerLevel",
            "net/minecraft/server/level/ServerChunkCache",
            "net/minecraft/world/level/chunk/ChunkSource"
        );
        boolean sawMarkUnsaved = false;
        boolean sawMirrorNotify = false;
        boolean sawSetChanged = false;
        int handleApplyNoNotify = 0;
        int handleApplyNotify = 0;
        int flushApplyNoNotify = 0;
        int flushApplyTotal = 0;
        for (MethodModel mm : combat.methods()) {
            String mn = mm.methodName().stringValue();
            if (!lootMethods.contains(mn) || mm.code().isEmpty()) {
                continue;
            }
            Opcode prevOp = null;
            for (CodeElement el : mm.code().get()) {
                if (el instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    if (levelOwners.contains(owner)) {
                        check(!forbiddenNames.contains(name) && !"getBlockState".equals(name),
                            "i828: " + mn + " must not call " + owner + "." + name);
                    }
                    if ("applyLootTableToChunk".equals(mn)) {
                        if ("net/minecraft/world/level/chunk/LevelChunk".equals(owner) && "markUnsaved".equals(name)) {
                            sawMarkUnsaved = true;
                        } else if ("com/marrow/mc264/Mc264Adapter".equals(owner)
                            && "onBlockEntityChanged".equals(name)) {
                            sawMirrorNotify = true;
                        } else if ("setChanged".equals(name)) {
                            sawSetChanged = true;
                        }
                    } else {
                        check(!"setChanged".equals(name), "i828: " + mn + " must not call setChanged directly");
                    }
                    if ("applyLootTableToChunk".equals(name)) {
                        if ("handleSetContainerLootTable".equals(mn)) {
                            if (prevOp == Opcode.ICONST_0) handleApplyNoNotify++;
                            else if (prevOp == Opcode.ICONST_1) handleApplyNotify++;
                        } else if ("flushDeferredLootTablesForChunk".equals(mn)) {
                            flushApplyTotal++;
                            if (prevOp == Opcode.ICONST_0) flushApplyNoNotify++;
                        }
                    }
                }
                if (el instanceof Instruction ins) {
                    prevOp = ins.opcode();
                }
            }
        }
        check(sawMarkUnsaved, "i828: applyLootTableToChunk calls LevelChunk.markUnsaved");
        check(sawMirrorNotify, "i828: applyLootTableToChunk notifies Mc264Adapter.onBlockEntityChanged");
        check(sawSetChanged, "i828: applyLootTableToChunk retains setChanged outside HOOK_CHUNK_GEN");
        check(handleApplyNoNotify == 2 && handleApplyNotify == 1,
            "i828: handleSetContainerLootTable passes notifyLevel=false for both HOOK_CHUNK_GEN branches and true outside");
        check(flushApplyTotal == 1 && flushApplyNoNotify == 1,
            "i828: flushDeferredLootTablesForChunk passes notifyLevel=false");

        ClassModel adapter = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        Set<String> guardedHooks = Set.of(
            "onLevelChunkUnsavedListenerSet",
            "onLevelChunkSetLoaded",
            "onServerTick",
            "onServerSave",
            "onBeforeServerStop"
        );
        Set<String> seenGuarded = new HashSet<>();
        for (MethodModel mm : adapter.methods()) {
            String mn = mm.methodName().stringValue();
            if (!guardedHooks.contains(mn) || mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement el : mm.code().get()) {
                if (el instanceof InvokeInstruction inv
                    && "hasDeferredChunkGenWrites".equals(inv.name().stringValue())) {
                    seenGuarded.add(mn);
                }
            }
        }
        check(seenGuarded.equals(guardedHooks),
            "i828: all deferred chunk-gen flush/drain hooks check hasDeferredChunkGenWrites: " + seenGuarded);
    }

    /**
     * Isolated so compile-only {@code MARROW_MC264_CP} never loads {@code ServerLevel},
     * {@code ServerChunkCache}, or {@code BlockEntity} subclasses when runtime libs are absent.
     */
    private static final class LootTableRuntimeChecks {
        private LootTableRuntimeChecks() {}

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;
            Set<Long> promoting;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public boolean hasChunk(int cx, int cz) {
                long k = net.minecraft.world.level.ChunkPos.pack(cx, cz);
                return loaded.containsKey(k) || promoting.contains(k);
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx,
                int cz,
                net.minecraft.world.level.chunk.status.ChunkStatus status,
                boolean load
            ) {
                throw new AssertionError("i828: unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubServerLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            StubChunkCache cache;
            net.minecraft.util.RandomSource rng;
            boolean forbidLevelNotify;
            int blockEntityChangedCalls;
            int updateNeighbourCalls;

            StubServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public net.minecraft.server.MinecraftServer getServer() {
                return srv;
            }

            @Override
            public net.minecraft.server.level.ServerChunkCache getChunkSource() {
                return cache;
            }

            @Override
            public net.minecraft.util.RandomSource getRandom() {
                return rng;
            }

            @Override
            public ResourceKey<net.minecraft.world.level.Level> dimension() {
                return net.minecraft.world.level.Level.OVERWORLD;
            }

            @Override
            public boolean isInValidBounds(net.minecraft.core.BlockPos pos) {
                return pos.getY() >= -64 && pos.getY() < 320
                    && pos.getX() >= -30_000_000 && pos.getX() < 30_000_000
                    && pos.getZ() >= -30_000_000 && pos.getZ() < 30_000_000;
            }

            @Override
            public void blockEntityChanged(net.minecraft.core.BlockPos pos) {
                blockEntityChangedCalls++;
                if (forbidLevelNotify) {
                    throw new AssertionError("i828: blockEntityChanged called during chunk gen at " + pos);
                }
            }

            @Override
            public void updateNeighbourForOutputSignal(
                net.minecraft.core.BlockPos pos,
                net.minecraft.world.level.block.Block block
            ) {
                updateNeighbourCalls++;
                if (forbidLevelNotify) {
                    throw new AssertionError("i828: updateNeighbourForOutputSignal called during chunk gen at " + pos);
                }
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("i828: unexpected getChunkAt(" + pos + ")");
            }

            @Override
            public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("i828: unexpected Level.getBlockState(" + pos + ")");
            }
        }

        private static final class StubLevelChunk extends net.minecraft.world.level.chunk.LevelChunk {
            net.minecraft.world.level.Level owner;
            net.minecraft.world.level.ChunkPos pos;
            Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes;
            boolean empty;
            int markUnsavedCalls;

            StubLevelChunk() {
                super(null, null);
            }

            @Override
            public net.minecraft.world.level.Level getLevel() {
                return owner;
            }

            @Override
            public net.minecraft.world.level.ChunkPos getPos() {
                return pos;
            }

            @Override
            public boolean isEmpty() {
                return empty;
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(
                net.minecraft.core.BlockPos p,
                EntityCreationType type
            ) {
                return bes.get(p);
            }

            @Override
            public void markUnsaved() {
                markUnsavedCalls++;
            }
        }

        private static final class CountingChest extends net.minecraft.world.level.block.entity.ChestBlockEntity {
            int setChangedCalls;

            CountingChest(net.minecraft.core.BlockPos pos, net.minecraft.world.level.Level level) {
                super(pos, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState());
                setLevel(level);
            }

            @Override
            public void setChanged() {
                setChangedCalls++;
                super.setChanged();
            }
        }

        private static StubLevelChunk newChunk(
            Method alloc,
            Object unsafe,
            net.minecraft.world.level.Level owner,
            int cx,
            int cz,
            boolean empty
        ) throws Exception {
            StubLevelChunk c = (StubLevelChunk) alloc.invoke(unsafe, StubLevelChunk.class);
            c.owner = owner;
            c.pos = new net.minecraft.world.level.ChunkPos(cx, cz);
            c.bes = new HashMap<>();
            c.empty = empty;
            return c;
        }

        private static void pushPlayerOp(HostCoreRuntime rt, byte[] payload) {
            byte[] rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 0, payload, 0, payload.length);
            check(rt.rings().serverCmd.tryPush(rec, 0, rec.length), "i828: push CMD_PLAYER_OP");
        }

        private static boolean hasDiagCode(HostDiagRing diag, String code) {
            for (HostDiagRing.Entry e : diag.snapshot()) {
                if (code.equals(e.code())) {
                    return true;
                }
            }
            return false;
        }

        private static void deleteRecursive(Path root) {
            if (root == null || !Files.exists(root)) return;
            try (Stream<Path> walk = Files.walk(root)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            } catch (IOException ignored) {}
        }

        static void run() throws Exception {
            Path tmp = Files.createTempDirectory("marrow-mc264-i828-loot-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Field activeField = Mc264Adapter.class.getDeclaredField("active");
            activeField.setAccessible(true);
            Object prevActive = activeField.get(null);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field targetField = Mc264Adapter.class.getDeclaredField("activeChunkGenTarget");
            targetField.setAccessible(true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Mc264EntityCombat.resetDeferredLootTables();
            try {
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                Field unsafeField = unsafeCls.getDeclaredField("theUnsafe");
                unsafeField.setAccessible(true);
                Object unsafe = unsafeField.get(null);
                Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

                net.minecraft.server.MinecraftServer server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
                threadField.setAccessible(true);
                threadField.set(server, Thread.currentThread());

                StubChunkCache cache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.promoting = new HashSet<>();

                StubServerLevel lvl = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
                lvl.srv = server;
                lvl.cache = cache;
                lvl.rng = net.minecraft.util.RandomSource.create(1234L);
                long expectedRandomSeed = net.minecraft.util.RandomSource.create(1234L).nextLong();

                Map<Object, Object> levelMap = new LinkedHashMap<>();
                levelMap.put(net.minecraft.world.level.Level.OVERWORLD, lvl);
                Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
                levelsField.setAccessible(true);
                levelsField.set(server, levelMap);

                serverField.set(adapter, server);
                activeField.set(null, adapter);
                rt.setServerCommandListener(adapter);

                String tableId = "lostcities:chests/lostcitychest";
                ResourceKey<net.minecraft.world.level.storage.loot.LootTable> expectedKey =
                    ResourceKey.create(Registries.LOOT_TABLE, Identifier.parse(tableId));

                // 1. Active promoting chunk during HOOK_CHUNK_GEN (absent from getChunkNow, hasChunk == true).
                StubLevelChunk promoting = newChunk(alloc, unsafe, lvl, 0, 0, false);
                cache.promoting.add(net.minecraft.world.level.ChunkPos.pack(0, 0));
                net.minecraft.core.BlockPos chestPos = new net.minecraft.core.BlockPos(3, 64, 5);
                net.minecraft.core.BlockPos furnacePos = new net.minecraft.core.BlockPos(4, 64, 5);
                CountingChest promotingChest = new CountingChest(chestPos, lvl);
                net.minecraft.world.level.block.entity.FurnaceBlockEntity furnace =
                    new net.minecraft.world.level.block.entity.FurnaceBlockEntity(
                        furnacePos, net.minecraft.world.level.block.Blocks.FURNACE.defaultBlockState());
                furnace.setLevel(lvl);
                promoting.bes.put(chestPos, promotingChest);
                promoting.bes.put(furnacePos, furnace);

                // 2. Loaded neighbor chunk with a border chest adjacent to the promoting chunk (x = 16).
                StubLevelChunk neighbor = newChunk(alloc, unsafe, lvl, 1, 0, false);
                net.minecraft.core.BlockPos borderPos = new net.minecraft.core.BlockPos(16, 64, 5);
                CountingChest borderChest = new CountingChest(borderPos, lvl);
                neighbor.bes.put(borderPos, borderChest);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(1, 0), neighbor);

                lvl.forbidLevelNotify = true;
                targetField.set(adapter, promoting);

                // Explicit seed on promoting chunk.
                pushPlayerOp(rt, lootTablePayload(0, 3, 64, 5, 42L, tableId));
                rt.drainServerCommands();
                check(expectedKey.equals(promotingChest.getLootTable()), "i828: promoting chest loot table set");
                check(promotingChest.getLootTableSeed() == 42L, "i828: promoting chest explicit seed set");
                check(promoting.markUnsavedCalls == 1, "i828: promoting chunk marked unsaved");
                check(promotingChest.setChangedCalls == 0, "i828: promoting chest skipped setChanged");

                // Random seed (seed == 0) on promoting chunk.
                pushPlayerOp(rt, lootTablePayload(0, 3, 64, 5, 0L, tableId));
                rt.drainServerCommands();
                check(expectedKey.equals(promotingChest.getLootTable()), "i828: promoting chest random-seed key set");
                check(promotingChest.getLootTableSeed() == expectedRandomSeed,
                    "i828: promoting chest random seed drawn from level RNG");
                check(promoting.markUnsavedCalls == 2, "i828: promoting chunk marked unsaved on random seed");
                check(promotingChest.setChangedCalls == 0, "i828: random seed skipped setChanged");

                // Clear loot table ("") on promoting chunk.
                pushPlayerOp(rt, lootTablePayload(0, 3, 64, 5, 99L, ""));
                rt.drainServerCommands();
                check(promotingChest.getLootTable() == null && promotingChest.getLootTableSeed() == 0L,
                    "i828: promoting chest loot table cleared");
                check(promoting.markUnsavedCalls == 3, "i828: promoting chunk marked unsaved on clear");

                // Non-container (air + furnace) inside promoting chunk are silent no-ops.
                pushPlayerOp(rt, lootTablePayload(0, 2, 64, 5, 11L, tableId));
                pushPlayerOp(rt, lootTablePayload(0, 4, 64, 5, 11L, tableId));
                rt.drainServerCommands();
                check(promoting.markUnsavedCalls == 3, "i828: non-container in promoting chunk does not dirty chunk");

                // Loaded neighbor border chest during HOOK_CHUNK_GEN skips setChanged (no cross-border scan).
                pushPlayerOp(rt, lootTablePayload(0, 16, 64, 5, 77L, tableId));
                rt.drainServerCommands();
                check(expectedKey.equals(borderChest.getLootTable()) && borderChest.getLootTableSeed() == 77L,
                    "i828: loaded neighbor chest loot table set");
                check(neighbor.markUnsavedCalls == 1 && borderChest.setChangedCalls == 0,
                    "i828: loaded neighbor border chest uses markUnsaved during HOOK_CHUNK_GEN");

                // 3. Unloaded neighbor chunks during HOOK_CHUNK_GEN defer cleanly (even with 0 block writes).
                pushPlayerOp(rt, lootTablePayload(0, 32, 64, 1, 88L, tableId));
                pushPlayerOp(rt, lootTablePayload(0, 48, 64, 2, 89L, tableId));
                rt.drainServerCommands();
                check(Mc264EntityCombat.hasDeferredLootTables(), "i828: unloaded neighbor loot writes deferred");

                targetField.set(adapter, null);

                // Flush (2, 0) via onLevelChunkUnsavedListenerSet while still promoting (forbidLevelNotify = true).
                StubLevelChunk deferredA = newChunk(alloc, unsafe, lvl, 2, 0, false);
                net.minecraft.core.BlockPos defPosA = new net.minecraft.core.BlockPos(32, 64, 1);
                CountingChest defChestA = new CountingChest(defPosA, lvl);
                deferredA.bes.put(defPosA, defChestA);
                cache.promoting.add(net.minecraft.world.level.ChunkPos.pack(2, 0));
                Mc264Adapter.onLevelChunkUnsavedListenerSet(deferredA);
                check(expectedKey.equals(defChestA.getLootTable()) && defChestA.getLootTableSeed() == 88L,
                    "i828: deferred loot-only write flushed on setUnsavedListener");
                check(deferredA.markUnsavedCalls == 1 && defChestA.setChangedCalls == 0,
                    "i828: deferred flush uses markUnsaved without setChanged");
                check(Mc264EntityCombat.hasDeferredLootTables(), "i828: second deferred chunk still queued");

                // Drain (3, 0) once loaded in getChunkNow (still skips setChanged to avoid border chunk loads).
                StubLevelChunk deferredB = newChunk(alloc, unsafe, lvl, 3, 0, false);
                net.minecraft.core.BlockPos defPosB = new net.minecraft.core.BlockPos(48, 64, 2);
                CountingChest defChestB = new CountingChest(defPosB, lvl);
                deferredB.bes.put(defPosB, defChestB);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(3, 0), deferredB);
                Mc264EntityCombat.drainDeferredLootTables(adapter);
                check(expectedKey.equals(defChestB.getLootTable()) && defChestB.getLootTableSeed() == 89L,
                    "i828: drainDeferredLootTables applies queued write once loaded");
                check(deferredB.markUnsavedCalls == 1 && defChestB.setChangedCalls == 0,
                    "i828: drainDeferredLootTables uses markUnsaved without setChanged");
                check(!Mc264EntityCombat.hasDeferredLootTables(), "i828: deferred loot queue drained");

                check(lvl.blockEntityChangedCalls == 0 && lvl.updateNeighbourCalls == 0,
                    "i828: zero Level notifications during HOOK_CHUNK_GEN and deferred flushes");

                // 4. Outside HOOK_CHUNK_GEN: unloaded, empty, and non-container targets are silent no-ops.
                StubLevelChunk emptyChunk = newChunk(alloc, unsafe, lvl, 4, 0, true);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(4, 0), emptyChunk);
                StubLevelChunk liveChunk = newChunk(alloc, unsafe, lvl, 5, 0, false);
                net.minecraft.core.BlockPos liveChestPos = new net.minecraft.core.BlockPos(80, 64, 3);
                net.minecraft.core.BlockPos liveFurnacePos = new net.minecraft.core.BlockPos(81, 64, 3);
                CountingChest liveChest = new CountingChest(liveChestPos, lvl);
                net.minecraft.world.level.block.entity.FurnaceBlockEntity liveFurnace =
                    new net.minecraft.world.level.block.entity.FurnaceBlockEntity(
                        liveFurnacePos, net.minecraft.world.level.block.Blocks.FURNACE.defaultBlockState());
                liveFurnace.setLevel(lvl);
                liveChunk.bes.put(liveChestPos, liveChest);
                liveChunk.bes.put(liveFurnacePos, liveFurnace);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(5, 0), liveChunk);

                lvl.forbidLevelNotify = false;
                pushPlayerOp(rt, lootTablePayload(0, 160, 64, 0, 5L, tableId)); // unloaded (10, 0)
                pushPlayerOp(rt, lootTablePayload(0, 64, 64, 0, 5L, tableId));  // empty (4, 0)
                pushPlayerOp(rt, lootTablePayload(0, 82, 64, 3, 5L, tableId));  // air (null BE)
                pushPlayerOp(rt, lootTablePayload(0, 81, 64, 3, 5L, tableId));  // furnace (non-RandomizableContainer)
                rt.drainServerCommands();
                check(!Mc264EntityCombat.hasDeferredLootTables(),
                    "i828: unloaded chunk outside HOOK_CHUNK_GEN is not deferred");
                check(liveChunk.markUnsavedCalls == 0 && lvl.blockEntityChangedCalls == 0,
                    "i828: non-container outside HOOK_CHUNK_GEN is a no-op");

                // Loaded container outside HOOK_CHUNK_GEN still calls be.setChanged().
                pushPlayerOp(rt, lootTablePayload(0, 80, 64, 3, 123L, tableId));
                rt.drainServerCommands();
                check(expectedKey.equals(liveChest.getLootTable()) && liveChest.getLootTableSeed() == 123L,
                    "i828: live chest loot table set");
                check(liveChest.setChangedCalls == 1
                    && lvl.blockEntityChangedCalls == 1
                    && lvl.updateNeighbourCalls == 1,
                    "i828: live chest outside HOOK_CHUNK_GEN invokes setChanged");

                // Non-zero payload offset works cleanly.
                byte[] valid = lootTablePayload(0, 80, 64, 3, 456L, tableId);
                byte[] padded = new byte[valid.length + 7];
                System.arraycopy(valid, 0, padded, 5, valid.length);
                check(adapter.onServerCommand(HostAbi.CMD_PLAYER_OP, 0, padded, 5, valid.length),
                    "i828: non-zero offset valid payload accepted");
                check(liveChest.getLootTableSeed() == 456L, "i828: non-zero offset payload applied");

                check(!hasDiagCode(rt.diagnostics(), "CMD_SERVER_UNHANDLED"),
                    "i828: zero CMD_SERVER_UNHANDLED on valid commands");
                check(rt.diagnostics().snapshot().isEmpty(),
                    "i828: zero diagnostics on valid commands");

                // 5. Malformed payloads, invalid Identifiers, unknown dim, and out-of-bounds pos fail closed.
                byte[] negSlen = lootTablePayload(0, 80, 64, 3, 1L, "");
                ByteBuffer.wrap(negSlen).order(ByteOrder.LITTLE_ENDIAN).putInt(32, -1);
                byte[] shortSlen = Arrays.copyOf(valid, valid.length - 1);
                byte[] longSlen = Arrays.copyOf(valid, valid.length + 1);
                byte[] overMaxId = new byte[CombatEntityCodec.LOOT_TABLE_ID_MAX_BYTES + 1];
                Arrays.fill(overMaxId, (byte) 'a');
                byte[][] invalid = {
                    Arrays.copyOf(valid, 35),
                    negSlen,
                    shortSlen,
                    longSlen,
                    lootTablePayload(0, 80, 64, 3, 1L, overMaxId),
                    lootTablePayload(0, 80, 64, 3, 1L, "BAD:chests/x"),
                    lootTablePayload(0, 80, 64, 3, 1L, "a:b:c"),
                    lootTablePayload(0, 80, 64, 3, 1L, "lostcities:has space"),
                    lootTablePayload(0, 80, 64, 3, 1L, new byte[] { 'a', ':', (byte) 0xFF }),
                    lootTablePayload(999, 80, 64, 3, 1L, tableId),
                    lootTablePayload(0, 80, -999, 3, 1L, tableId),
                    lootTablePayload(0, 30_000_001, 64, 3, 1L, tableId),
                };
                for (int i = 0; i < invalid.length; i++) {
                    byte[] bad = invalid[i];
                    check(!adapter.onServerCommand(HostAbi.CMD_PLAYER_OP, 0, bad, 0, bad.length),
                        "i828: invalid payload case " + i + " fails closed");
                }
                check(liveChest.getLootTableSeed() == 456L, "i828: invalid payloads leave chest untouched");

                pushPlayerOp(rt, lootTablePayload(0, 80, 64, 3, 1L, "BAD:chests/x"));
                rt.drainServerCommands();
                check(hasDiagCode(rt.diagnostics(), "CMD_SERVER_UNHANDLED"),
                    "i828: invalid Identifier emits CMD_SERVER_UNHANDLED");
            } finally {
                Mc264EntityCombat.resetDeferredLootTables();
                targetField.set(adapter, null);
                serverField.set(adapter, null);
                activeField.set(null, prevActive);
                rt.setServerCommandListener(null);
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        testConstantsAndCodecs();
        testMextParser();
        testSetContainerLootTableContract();
        ClassLoader cl = Mc264PillarMPr1Test.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) { hasRuntime = false; break; }
        }
        if (hasRuntime) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            testBootstrappedRegistries();
            LootTableRuntimeChecks.run();
        }
        System.out.println("[Mc264PillarMPr1Test] PASS (" + checks + " checks, bootstrapped=" + hasRuntime + ")");
    }
}
