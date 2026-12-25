package com.marrow.mc264;

import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.ThrownItemRenderer;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

/**
 * Registry, client {@link ThrownItemRenderer} binding, dispenser lookup, and
 * {@code WorldWrite.spawn_projectile} handler for {@link EntityBase#KIND_THROWN_ITEM} entities.
 */
final class Mc264ThrownItem {
    record Entry(int defId, EntityType<MarrowThrownItemEntity> type, EntityBase base) {}

    private static final ConcurrentHashMap<Integer, Entry> BY_DEF_ID = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, Entry> BY_ITEM_HASH = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, Item> ITEM_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, SoundEvent> SOUND_CACHE = new ConcurrentHashMap<>();
    private static volatile Set<Long> pendingDispenseItemHashes = Set.of();

    private Mc264ThrownItem() {}

    static void reset() {
        BY_DEF_ID.clear();
        BY_ITEM_HASH.clear();
        ITEM_CACHE.clear();
        SOUND_CACHE.clear();
        pendingDispenseItemHashes = Set.of();
    }

    /** Pre-scans {@code entities} before item registration so matching items become {@link MarrowProjectileItem}. */
    static void indexDispenseItems(McntDefs.EntityDef[] entities) {
        if (entities == null || entities.length == 0) {
            return;
        }
        HashSet<Long> set = new HashSet<>(pendingDispenseItemHashes);
        for (McntDefs.EntityDef ed : entities) {
            if (ed != null && ed.base != null && ed.base.isThrownItem()
                && ed.base.autoDispense() && ed.base.defaultItemHash != 0L) {
                set.add(Long.valueOf(ed.base.defaultItemHash));
            }
        }
        pendingDispenseItemHashes = set.isEmpty() ? Set.of() : Set.copyOf(set);
    }

    static boolean isDispenseProjectileItem(long itemHash) {
        return itemHash != 0L
            && (pendingDispenseItemHashes.contains(Long.valueOf(itemHash))
                || BY_ITEM_HASH.containsKey(Long.valueOf(itemHash)));
    }

    static EntityType<MarrowThrownItemEntity> register(McntDefs.EntityDef ed, Identifier parsed) {
        EntityBase base = ed.base;
        float width = Float.isFinite(ed.width) && ed.width > 0.0f ? ed.width : 0.25f;
        float height = Float.isFinite(ed.height) && ed.height > 0.0f ? ed.height : 0.25f;
        int defId = ed.defId;
        EntityType.Builder<MarrowThrownItemEntity> builder = EntityType.Builder.<MarrowThrownItemEntity>of(
            (t, lvl) -> new MarrowThrownItemEntity(t, lvl, defId, base), MobCategory.MISC)
            .sized(width, height)
            .clientTrackingRange(ed.trackingRange > 0 ? ed.trackingRange : 4)
            .updateInterval(ed.updateInterval > 0 ? ed.updateInterval : 10);
        if ((ed.flags & McntDefs.ENT_FIRE_IMMUNE) != 0) {
            builder.fireImmune();
        }
        if ((ed.flags & McntDefs.ENT_SUMMONABLE) == 0) {
            builder.noSummon();
        }
        if ((ed.flags & McntDefs.ENT_SAVEABLE) == 0) {
            builder.noSave();
        }
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, parsed);
        EntityType<MarrowThrownItemEntity> built;
        boolean prev = SharedConstants.CHECK_DATA_FIXER_SCHEMA;
        SharedConstants.CHECK_DATA_FIXER_SCHEMA = false;
        try {
            built = builder.build(key);
        } finally {
            SharedConstants.CHECK_DATA_FIXER_SCHEMA = prev;
        }
        EntityType<MarrowThrownItemEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, built);
        Entry entry = new Entry(defId, type, base);
        BY_DEF_ID.put(Integer.valueOf(defId), entry);
        if (base.autoDispense() && base.defaultItemHash != 0L) {
            BY_ITEM_HASH.putIfAbsent(Long.valueOf(base.defaultItemHash), entry);
        }
        return type;
    }

    static boolean spawnAt(ServerLevel lvl, int defId, double x, double y, double z) {
        Entry e = BY_DEF_ID.get(Integer.valueOf(defId));
        if (e == null || lvl == null) {
            return false;
        }
        Item defItem = resolveItem(e.base().defaultItemHash);
        ItemStack stack = new ItemStack((defItem != null && defItem != Items.AIR) ? defItem : Items.SNOWBALL);
        MarrowThrownItemEntity ent = new MarrowThrownItemEntity(e.type(), x, y, z, lvl, stack, e.defId(), e.base());
        return lvl.addFreshEntity(ent);
    }

    static MarrowThrownItemEntity createForItemHash(long itemHash, Level level, double x, double y, double z, ItemStack stack) {
        Entry e = BY_ITEM_HASH.get(Long.valueOf(itemHash));
        if (e == null || level == null) {
            return null;
        }
        return new MarrowThrownItemEntity(e.type(), x, y, z, level, stack, e.defId(), e.base());
    }

    /** Handles {@link PlayerOpsCodec#SUB_SPAWN_PROJECTILE} (60 B). */
    static boolean handleSpawnProjectile(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] payload,
        int offset,
        int length
    ) {
        if (srv == null || adapter == null || length != PlayerOpsCodec.SPAWN_PROJECTILE_CMD_BYTES) {
            return false;
        }
        int defId = PlayerOpsCodec.le32(payload, offset + 8);
        int ownerId = PlayerOpsCodec.le32(payload, offset + 12);
        int dim = PlayerOpsCodec.le32(payload, offset + 16);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 20));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 28));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 36));
        float yaw = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 44));
        float pitch = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 48));
        float speed = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 52));
        float inaccuracy = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 56));
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)
            || !Float.isFinite(speed) || speed < 0.0f
            || !Float.isFinite(inaccuracy) || inaccuracy < 0.0f) {
            return false;
        }
        Entry e = BY_DEF_ID.get(Integer.valueOf(defId));
        ServerLevel lvl = adapter.levelForDim(dim);
        if (e == null || lvl == null) {
            return false;
        }
        Item defItem = resolveItem(e.base().defaultItemHash);
        ItemStack stack = new ItemStack((defItem != null && defItem != Items.AIR) ? defItem : Items.SNOWBALL);
        MarrowThrownItemEntity proj = new MarrowThrownItemEntity(e.type(), x, y, z, lvl, stack, e.defId(), e.base());
        Entity owner = ownerId != 0 ? lvl.getEntity(ownerId) : null;
        if (owner != null) {
            proj.setOwner(owner);
            proj.shootFromRotation(owner, pitch, yaw, 0.0f, speed, inaccuracy);
        } else {
            float rad = (float) (Math.PI / 180.0);
            double dx = -Mth.sin(yaw * rad) * Mth.cos(pitch * rad);
            double dy = -Mth.sin(pitch * rad);
            double dz = Mth.cos(yaw * rad) * Mth.cos(pitch * rad);
            proj.shoot(dx, dy, dz, speed, inaccuracy);
        }
        return lvl.addFreshEntity(proj);
    }

    static Item resolveItem(long hash) {
        if (hash == 0L) {
            return null;
        }
        Long key = Long.valueOf(hash);
        Item cached = ITEM_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        for (Item item : BuiltInRegistries.ITEM) {
            Identifier id = BuiltInRegistries.ITEM.getKey(item);
            if (id != null && Xxh64.hash(id.toString()) == hash) {
                ITEM_CACHE.put(key, item);
                return item;
            }
        }
        return null;
    }

    static SoundEvent resolveSound(long hash) {
        if (hash == 0L) {
            return null;
        }
        Long key = Long.valueOf(hash);
        SoundEvent cached = SOUND_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        for (SoundEvent se : BuiltInRegistries.SOUND_EVENT) {
            Identifier id = BuiltInRegistries.SOUND_EVENT.getKey(se);
            if (id != null && Xxh64.hash(id.toString()) == hash) {
                SOUND_CACHE.put(key, se);
                return se;
            }
        }
        return null;
    }

    /** Client-only holder so dedicated servers never load {@link ThrownItemRenderer}. */
    static final class ClientRenderers {
        private ClientRenderers() {}

        private static final class Provider implements EntityRendererProvider<MarrowThrownItemEntity> {
            private final float scale;
            private final boolean fullBright;

            Provider(float scale, boolean fullBright) {
                this.scale = scale;
                this.fullBright = fullBright;
            }
            @Override
            public EntityRenderer<MarrowThrownItemEntity, ?> create(EntityRendererProvider.Context ctx) {
                return new ThrownItemRenderer<>(ctx, scale, fullBright);
            }
        }

        static void registerAll(WritableRegistry<EntityRendererProvider<?>> registry) {
            if (registry == null || BY_DEF_ID.isEmpty()) {
                return;
            }
            ArrayList<Integer> ids = new ArrayList<>(BY_DEF_ID.keySet());
            Collections.sort(ids);
            for (Integer id : ids) {
                Entry e = BY_DEF_ID.get(id);
                if (e == null) {
                    continue;
                }
                Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(e.type());
                if (key != null && !registry.containsKey(key)) {
                    // Allocate a distinct instance per entity type (MappedRegistry rejects duplicate values).
                    Registry.register(registry, key, new Provider(e.base().effectiveRenderScale(), e.base().fullBright()));
                }
            }
        }
    }
}
