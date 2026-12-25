package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.Lifecycle;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.IdentityHashMap;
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

    public static void main(String[] args) throws Exception {
        testConstantsAndCodecs();
        testMextParser();
        ClassLoader cl = Mc264PillarMPr1Test.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) { hasRuntime = false; break; }
        }
        if (hasRuntime) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            testBootstrappedRegistries();
        }
        System.out.println("[Mc264PillarMPr1Test] PASS (" + checks + " checks, bootstrapped=" + hasRuntime + ")");
    }
}
