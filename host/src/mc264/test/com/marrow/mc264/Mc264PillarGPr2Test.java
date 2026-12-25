package com.marrow.mc264;

import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.component.ItemAttributeModifiers;

/**
 * Unit tests for {@code HOOK_ENTITY_SPAWN} ({@link ServerEventCodec}, {@link Mc264SpawnHooks}),
 * {@code MENB} v1 ({@link EntityBase}), and {@code MITX} {@code ATTACK_KNOCKBACK}.
 */
public final class Mc264PillarGPr2Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static int checks;

    private Mc264PillarGPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(Object exp, Object act, String msg) {
        checks++;
        if (!Objects.equals(exp, act)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + exp + ", actual=" + act + ")");
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarGPr2Test.class.getClassLoader();
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) {
        testSpawnEventCodec();
        testMenbDecode();
        if (hasBootstrapRuntimeDeps()) {
            BootstrapRunner.run();
            System.out.println("[Mc264PillarGPr2Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarGPr2Test] PASS (" + checks + " pure checks; bootstrap skipped on compile-only CP)");
        }
    }

    private static void testSpawnEventCodec() {
        checkEq(1L << 54, HostAbi.HOOK_ENTITY_SPAWN, "HOOK_ENTITY_SPAWN bit 54");
        byte[] buf = new byte[48];
        long h = Xxh64.hash("minecraft:zombie");
        int n = ServerEventCodec.encodeEntitySpawnEvent(
            buf, 0, ServerEventCodec.SPAWN_KIND_VILLAGE_SIEGE, 7, 0,
            ServerEventCodec.SPAWN_FLAG_CHUNK_GEN | 0x100, -1, 12, h, 1.5, 64.0, -3.25);
        checkEq(48, n, "encoded 48 B");
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        checkEq((byte) 3, buf[0], "kind");
        checkEq((byte) 7, buf[1], "reason");
        checkEq((byte) 0, buf[2], "category");
        checkEq((byte) ServerEventCodec.SPAWN_FLAG_CHUNK_GEN, buf[3], "flags masked");
        checkEq(-1, bb.getInt(4), "dim");
        checkEq(12, bb.getInt(8), "playerId");
        checkEq(0, bb.getInt(12), "pad");
        checkEq(h, bb.getLong(16), "typeHash");
        checkEq(1.5, bb.getDouble(24), "x");
        checkEq(64.0, bb.getDouble(32), "y");
        checkEq(-3.25, bb.getDouble(40), "z");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEvent(buf, 0, 99, 0, 0, 0, 0, 0, h, 0, 0, 0), "reject bad kind");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEvent(buf, 0, 0, 19, 0, 0, 0, 0, h, 0, 0, 0), "reject bad reason");
        checkEq(0, ServerEventCodec.encodeEntitySpawnEvent(buf, 0, 0, 0, 8, 0, 0, 0, h, 0, 0, 0), "reject bad cat");
    }

    private static byte[] buildMenbMcnt(int ver, int kind, int particles, long itemHash) {
        byte[] id = "fd:rotten_tomato".getBytes(StandardCharsets.UTF_8);
        int entOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = entOff + McntDefs.STRIDE_ENTITY;
        int menbOff = (poolOff + id.length + 7) & ~7;
        int total = menbOff + EntityBase.HEADER_BYTES + EntityBase.ENTRY_STRIDE;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, EntityBase.CONTENT_FLAG_ENTITY_BASES);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, id.length);
        int dir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_ENTITY * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(dir, entOff);
        bb.putInt(dir + 4, 1);
        bb.putInt(dir + 8, McntDefs.STRIDE_ENTITY);
        bb.putInt(EntityBase.MCNT_MENB_DIR_EXT_OFF, menbOff);

        bb.putLong(entOff, Xxh64.hash("fd:rotten_tomato"));
        bb.putInt(entOff + 8, 0);
        bb.putInt(entOff + 12, id.length);
        bb.putFloat(entOff + 16, 0.25f);
        bb.putFloat(entOff + 20, 0.25f);
        System.arraycopy(id, 0, raw, poolOff, id.length);

        bb.putInt(menbOff, EntityBase.MAGIC);
        bb.putShort(menbOff + 4, (short) ver);
        bb.putShort(menbOff + 6, (short) EntityBase.ENTRY_STRIDE);
        bb.putInt(menbOff + 8, 1);
        int rec = menbOff + EntityBase.HEADER_BYTES;
        bb.putInt(rec, 0);
        raw[rec + 4] = (byte) kind;
        raw[rec + 5] = (byte) particles;
        raw[rec + 6] = (byte) EntityBase.FLAG_FULL_BRIGHT;
        bb.putFloat(rec + 8, 0.0f);
        bb.putFloat(rec + 12, 0.03f);
        bb.putFloat(rec + 16, 1.25f);
        bb.putLong(rec + 24, itemHash);
        bb.putLong(rec + 32, Xxh64.hash("fd:hit"));
        return raw;
    }

    private static void testMenbDecode() {
        long ih = Xxh64.hash("fd:rotten_tomato");
        McntDefs.EntityDef[] defs = McntDefs.parseEntities(buildMenbMcnt(1, EntityBase.KIND_THROWN_ITEM, 12, ih));
        checkEq(1, defs.length, "1 entity");
        check(defs[0].base.isThrownItem(), "isThrownItem");
        checkEq(12, defs[0].base.breakParticleCount, "12 particles");
        check(defs[0].base.fullBright(), "fullBright");
        checkEq(1.25f, defs[0].base.effectiveRenderScale(), "scale");
        checkEq(ih, defs[0].base.defaultItemHash, "defaultItemHash");

        for (byte[] bad : List.of(
            buildMenbMcnt(2, 1, 12, ih),
            buildMenbMcnt(1, 0, 12, ih),
            buildMenbMcnt(1, 1, 65, ih),
            buildMenbMcnt(1, 1, 12, 0L)
        )) {
            boolean threw = false;
            try { McntDefs.parseEntities(bad); } catch (IllegalArgumentException ex) { threw = true; }
            check(threw, "MENB rejects malformed");
        }
    }

    private static final class BootstrapRunner {
        static void run() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            // Enum ordinal parity with packages/sdk/entity_spawn.blood.
            checkEq(19, EntitySpawnReason.values().length, "19 EntitySpawnReason values");
            checkEq(0, EntitySpawnReason.NATURAL.ordinal(), "NATURAL=0");
            checkEq(2, EntitySpawnReason.SPAWNER.ordinal(), "SPAWNER=2");
            checkEq(15, EntitySpawnReason.PATROL.ordinal(), "PATROL=15");
            checkEq(18, EntitySpawnReason.DIMENSION_TRAVEL.ordinal(), "DIMENSION_TRAVEL=18");
            checkEq(8, MobCategory.values().length, "8 MobCategory values");
            checkEq(0, MobCategory.MONSTER.ordinal(), "MONSTER=0");
            checkEq(7, MobCategory.MISC.ordinal(), "MISC=7");

            // Packed entity type categories.
            int z = Mc264SpawnHooks.packEntityTypeCategory(EntityTypes.ZOMBIE) & 0xFF;
            checkEq(MobCategory.MONSTER.ordinal(), z & 0x0F, "zombie MONSTER");
            check((z & Mc264SpawnHooks.ENT_CAT_FLAG_FRIENDLY) == 0, "zombie not friendly");
            check((z & Mc264SpawnHooks.ENT_CAT_FLAG_CAN_SUMMON) != 0, "zombie summonable");
            int c = Mc264SpawnHooks.packEntityTypeCategory(EntityTypes.COW) & 0xFF;
            checkEq(MobCategory.CREATURE.ordinal(), c & 0x0F, "cow CREATURE");
            check((c & Mc264SpawnHooks.ENT_CAT_FLAG_FRIENDLY) != 0, "cow friendly");
            check((c & Mc264SpawnHooks.ENT_CAT_FLAG_PERSISTENT) != 0, "cow persistent");
            int bl = Mc264SpawnHooks.packEntityTypeCategory(EntityTypes.BLAZE) & 0xFF;
            check((bl & Mc264SpawnHooks.ENT_CAT_FLAG_FIRE_IMMUNE) != 0, "blaze fireImmune");

            // Host query matches BuiltInRegistries.ENTITY_TYPE size (probe + full).
            byte[] probe = new byte[4];
            long prc = Mc264SpawnHooks.handleEntityTypeCategoriesQuery(new byte[4], probe);
            checkEq(4L, prc, "probe returns 4 header bytes");
            int total = ByteBuffer.wrap(probe).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
            checkEq(BuiltInRegistries.ENTITY_TYPE.size(), total, "probe total == registry size");
            byte[] full = new byte[4 + total];
            checkEq((long) (4 + total), Mc264SpawnHooks.handleEntityTypeCategoriesQuery(new byte[4], full), "full query");

            // MITX ATTACK_KNOCKBACK -100 milli -> -0.1 modifier on MAINHAND.
            ItemExtras knifeEx = new ItemExtras(
                ItemExtras.FLAG_HAS_ATTACK_KNOCKBACK, 0f, 0, 0, 0, 0, 0, 0, 0, -100,
                "", "", "", "", "", "", "", "", "", List.of(), List.of());
            ItemDef88 knife = new ItemDef88(
                0, "fd:iron_knife", Xxh64.hash("fd:iron_knife"), 0, 0, 1, 14, 250,
                0, ItemDef88.ITEM_WEAPON, 2, 0, 3.5f, -2.0f, 0f, 0f, 0f, 0f,
                0, 0, 0f, 0, 0L, 0, 0, McntDefs.CREATIVE_TAB_UNASSIGNED, 0).withExtras(knifeEx);
            RecProps rp = new RecProps();
            Mc264ItemProps.applyItemProperties(rp, knife, new HostDiagRing());
            ItemAttributeModifiers mods = rp.map.build().get(DataComponents.ATTRIBUTE_MODIFIERS);
            check(mods != null, "knife has ATTRIBUTE_MODIFIERS");
            boolean foundKb = mods.modifiers().stream().anyMatch(e ->
                e.attribute().equals(Attributes.ATTACK_KNOCKBACK)
                    && Math.abs(e.modifier().amount() - (-0.1d)) < 1e-9);
            check(foundKb, "knife has ATTACK_KNOCKBACK -0.1");

            // Runtime jigsaw_pool_add rejects null/invalid args cleanly.
            check(!Mc264WorldgenAdditions.addRuntimePoolAddition(null, "minecraft:a", "b:c", 1, 0, 0L, 0, 0, null),
                "jigsaw rejects null RegistryAccess");
        }

        private static final class RecProps extends Item.Properties {
            final DataComponentMap.Builder map = DataComponentMap.builder();

            @Override
            public <T> Item.Properties component(DataComponentType<T> type, T value) {
                map.set(type, value);
                return super.component(type, value);
            }
        }
    }
}
