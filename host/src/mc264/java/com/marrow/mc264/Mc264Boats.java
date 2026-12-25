package com.marrow.mc264;

import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.Xxh64;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnPlacementType;
import net.minecraft.world.entity.SpawnPlacementTypes;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.fish.WaterAnimal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.entity.vehicle.boat.ChestBoat;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Dedicated-server-safe registration and runtime helpers for {@code MENB} custom boats
 * ({@link EntityBase#KIND_BOAT}, {@link EntityBase#KIND_CHEST_BOAT}), custom {@link Zombie}
 * mobs ({@link EntityBase#KIND_ZOMBIE} + optional {@code MEXT}/{@code MZMB}), and declarative
 * {@code MEXT}/{@code MSPN} {@link SpawnPlacements}.
 *
 * <p>Contains zero {@code net.minecraft.client.*} references; client renderers live in
 * {@link Mc264BoatsClient}.
 */
public final class Mc264Boats {
    /** Registered boat/chest-boat metadata consumed by {@link Mc264BoatsClient}. */
    record RegisteredBoat(Identifier id, EntityType<? extends AbstractBoat> type, boolean chest, long dropItemHash, boolean autoDispense) {}

    /** Registered custom {@link Zombie} metadata consumed by {@link Mc264BoatsClient}. */
    record RegisteredZombie(
        Identifier id,
        EntityType<MarrowZombieEntity> type,
        String texture,
        String eyesTexture,
        int flags,
        int soundPreset,
        float renderScale
    ) {}

    private static final CopyOnWriteArrayList<RegisteredBoat> BOATS = new CopyOnWriteArrayList<>();
    private static final ConcurrentHashMap<Long, RegisteredBoat> BOAT_BY_ITEM_HASH = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<RegisteredZombie> ZOMBIES = new CopyOnWriteArrayList<>();
    private static final ConcurrentHashMap<EntityType<?>, McntDefs.EntityDef> ZOMBIE_DEFS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<EntityType<?>, AttributeSupplier> ZOMBIE_ATTRS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, EntityType<?>> BY_DEF_ID = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<EntityType<?>> REGISTERED_SPAWN_TYPES = new CopyOnWriteArrayList<>();

    private static final VarHandle VH_SPAWN_DATA;
    private static final MethodHandle MH_SPAWN_REGISTER;
    private static final Throwable SPAWN_HANDLE_ERR;

    static {
        VarHandle vh = null;
        MethodHandle mh = null;
        Throwable err = null;
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(SpawnPlacements.class, MethodHandles.lookup());
            vh = lookup.findStaticVarHandle(SpawnPlacements.class, "DATA_BY_TYPE", Map.class);
            mh = lookup.findStatic(
                SpawnPlacements.class,
                "register",
                MethodType.methodType(
                    void.class,
                    EntityType.class,
                    SpawnPlacementType.class,
                    Heightmap.Types.class,
                    SpawnPlacements.SpawnPredicate.class));
        } catch (ReflectiveOperationException | RuntimeException e) {
            err = e;
        }
        VH_SPAWN_DATA = vh;
        MH_SPAWN_REGISTER = mh;
        SPAWN_HANDLE_ERR = err;
    }

    private Mc264Boats() {}

    /** Clears all tracked boat, zombie, and spawn-placement registrations on registry reset. */
    @SuppressWarnings("unchecked")
    public static void reset() {
        BOATS.clear();
        BOAT_BY_ITEM_HASH.clear();
        ZOMBIES.clear();
        ZOMBIE_DEFS.clear();
        ZOMBIE_ATTRS.clear();
        BY_DEF_ID.clear();
        if (VH_SPAWN_DATA != null && !REGISTERED_SPAWN_TYPES.isEmpty()) {
            Map<EntityType<?>, ?> map = (Map<EntityType<?>, ?>) VH_SPAWN_DATA.get();
            if (map != null) {
                for (EntityType<?> t : REGISTERED_SPAWN_TYPES) {
                    map.remove(t);
                }
            }
        }
        REGISTERED_SPAWN_TYPES.clear();
    }

    /** Registers a {@code KIND_BOAT} or {@code KIND_CHEST_BOAT} {@link EntityType} and indexes its drop item hash. */
    public static EntityType<? extends AbstractBoat> registerBoat(McntDefs.EntityDef ed, Identifier id) {
        boolean chest = ed.base.isChestBoat();
        long dropHash = ed.base.defaultItemHash;
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, id);
        EntityType<? extends AbstractBoat> type;
        if (chest) {
            EntityType.Builder<ChestBoat> b = EntityType.Builder.<ChestBoat>of(
                (t, lvl) -> new ChestBoat(t, lvl, () -> resolveDropItem(dropHash, true)),
                MobCategory.MISC
            ).noLootTable().sized(1.375f, 0.5625f).eyeHeight(0.5625f).clientTrackingRange(10);
            type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, buildNoDfu(b, key));
        } else {
            EntityType.Builder<Boat> b = EntityType.Builder.<Boat>of(
                (t, lvl) -> new Boat(t, lvl, () -> resolveDropItem(dropHash, false)),
                MobCategory.MISC
            ).noLootTable().sized(1.375f, 0.5625f).eyeHeight(0.5625f).clientTrackingRange(10);
            type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, buildNoDfu(b, key));
        }
        RegisteredBoat rb = new RegisteredBoat(id, type, chest, dropHash, ed.base.autoDispense());
        BOATS.add(rb);
        if (dropHash != 0L) {
            BOAT_BY_ITEM_HASH.put(Long.valueOf(dropHash), rb);
        }
        BY_DEF_ID.put(Integer.valueOf(ed.defId), type);
        return type;
    }

    /** Registers a {@code KIND_ZOMBIE} {@link EntityType} and builds its {@link AttributeSupplier}. */
    public static EntityType<MarrowZombieEntity> registerZombie(
        McntDefs.EntityDef ed,
        Identifier id,
        HostCoreRuntime runtime
    ) {
        long effHash = Mc264RegistrySwap.effectiveHash(ed.idHash, ed.id);
        McntExtDir.ZombieDef zd = runtime != null ? runtime.zombieDef(effHash) : null;
        int zFlags = zd != null ? zd.flags() : 0;
        int zSound = zd != null ? zd.soundPreset() : McntExtDir.ZOMBIE_SOUND_ZOMBIE;
        String tex = zd != null ? zd.texture() : "";
        String eyes = zd != null ? zd.eyesTexture() : "";

        float w = (Float.isFinite(ed.width) && ed.width > 0.0f) ? ed.width : 0.6f;
        float h = (Float.isFinite(ed.height) && ed.height > 0.0f) ? ed.height : 1.95f;
        float eye = (Float.isFinite(ed.eyeHeight) && ed.eyeHeight > 0.0f) ? ed.eyeHeight : 1.74f;
        int range = ed.trackingRange > 0 ? ed.trackingRange : 8;

        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, id);
        EntityType.Builder<MarrowZombieEntity> b = EntityType.Builder.<MarrowZombieEntity>of(
            (t, lvl) -> new MarrowZombieEntity(t, lvl, zFlags, zSound),
            MobCategory.MONSTER
        ).sized(w, h).eyeHeight(eye).clientTrackingRange(range);
        if ((ed.flags & McntDefs.ENT_FIRE_IMMUNE) != 0) {
            b.fireImmune();
        }
        EntityType<MarrowZombieEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, buildNoDfu(b, key));
        // Defer Zombie.createAttributes() until first lookup after BuiltInRegistries.ATTRIBUTE freezes.
        ZOMBIE_DEFS.put(type, ed);

        ZOMBIES.add(new RegisteredZombie(id, type, tex, eyes, zFlags, zSound, ed.base.effectiveRenderScale()));
        BY_DEF_ID.put(Integer.valueOf(ed.defId), type);
        return type;
    }

    /** Returns the paired boat {@link EntityType} for an item's {@code xxh64("ns:path", 0)}, or {@code null}. */
    public static EntityType<? extends AbstractBoat> boatEntityForItem(long itemHash) {
        if (itemHash == 0L || BOAT_BY_ITEM_HASH.isEmpty()) return null;
        RegisteredBoat rb = BOAT_BY_ITEM_HASH.get(Long.valueOf(itemHash));
        return rb != null ? rb.type() : null;
    }

    /** Returns {@code true} when the boat item matching {@code itemHash} should bind {@code DispenseBehaviorIds.BOAT}. */
    public static boolean autoDispenseForItem(long itemHash) {
        RegisteredBoat rb = BOAT_BY_ITEM_HASH.get(Long.valueOf(itemHash));
        return rb != null && rb.autoDispense();
    }

    /** Lazily builds and returns the {@link AttributeSupplier} for a registered {@code KIND_ZOMBIE} type, or {@code null}. */
    public static AttributeSupplier zombieAttributesFor(EntityType<?> type) {
        if (type == null || ZOMBIE_DEFS.isEmpty()) return null;
        AttributeSupplier cached = ZOMBIE_ATTRS.get(type);
        if (cached != null) return cached;
        McntDefs.EntityDef ed = ZOMBIE_DEFS.get(type);
        if (ed == null) return null;
        AttributeSupplier.Builder ab = Zombie.createAttributes();
        if (Float.isFinite(ed.maxHp) && ed.maxHp > 0.0f) ab.add(Attributes.MAX_HEALTH, ed.maxHp);
        if (Float.isFinite(ed.moveSpeed) && ed.moveSpeed > 0.0f) ab.add(Attributes.MOVEMENT_SPEED, ed.moveSpeed);
        if (Float.isFinite(ed.attackDmg) && ed.attackDmg > 0.0f) ab.add(Attributes.ATTACK_DAMAGE, ed.attackDmg);
        if (Float.isFinite(ed.armor) && ed.armor > 0.0f) ab.add(Attributes.ARMOR, ed.armor);
        AttributeSupplier built = ab.build();
        AttributeSupplier prev = ZOMBIE_ATTRS.putIfAbsent(type, built);
        return prev != null ? prev : built;
    }

    /** Returns {@code true} when {@code type} is a registered {@code KIND_ZOMBIE} type. */
    public static boolean hasZombieAttributes(EntityType<?> type) {
        return type != null && !ZOMBIE_DEFS.isEmpty() && ZOMBIE_DEFS.containsKey(type);
    }

    private static <T extends Entity> EntityType<T> buildNoDfu(EntityType.Builder<T> b, ResourceKey<EntityType<?>> key) {
        boolean prev = SharedConstants.CHECK_DATA_FIXER_SCHEMA;
        SharedConstants.CHECK_DATA_FIXER_SCHEMA = false;
        try {
            return b.build(key);
        } finally {
            SharedConstants.CHECK_DATA_FIXER_SCHEMA = prev;
        }
    }

    /** Spawns a registered boat, chest boat, or zombie by {@code defId} (for {@code WorldWrite.spawn_entity}). */
    public static boolean spawnAt(ServerLevel lvl, int defId, double x, double y, double z) {
        if (lvl == null || BY_DEF_ID.isEmpty()) return false;
        EntityType<?> type = BY_DEF_ID.get(Integer.valueOf(defId));
        if (type == null) return false;
        Entity ent = type.create(lvl, EntitySpawnReason.COMMAND);
        if (ent == null) return false;
        ent.setPos(x, y, z);
        return lvl.addFreshEntity(ent);
    }

    /** Resolves the canonical boat texture {@link Identifier} for an entity ID (e.g. {@code ns:baobab_boat -> ns:textures/entity/boat/baobab.png}). */
    public static Identifier boatTextureFor(Identifier entityId, boolean chest) {
        String path = entityId.getPath();
        String suffix = chest ? "_chest_boat" : "_boat";
        String wood = (path.endsWith(suffix) && path.length() > suffix.length())
            ? path.substring(0, path.length() - suffix.length())
            : path;
        String dir = chest ? "textures/entity/chest_boat/" : "textures/entity/boat/";
        return Identifier.fromNamespaceAndPath(entityId.getNamespace(), dir + wood + ".png");
    }

    /** Applies all loaded {@code MEXT}/{@code MSPN} {@link SpawnPlacements} for non-vanilla entity types. */
    @SuppressWarnings("unchecked")
    public static int applySpawnPlacements(McntExtDir.SpawnPlacementDef[] defs, HostDiagRing diag) {
        if (defs == null || defs.length == 0) return 0;
        if (VH_SPAWN_DATA == null || MH_SPAWN_REGISTER == null) {
            if (diag != null) {
                diag.warn("MSPN_HANDLE_FAIL", "SpawnPlacements handles unavailable: " + SPAWN_HANDLE_ERR);
            }
            return 0;
        }
        Map<EntityType<?>, ?> map = (Map<EntityType<?>, ?>) VH_SPAWN_DATA.get();
        if (map == null) return 0;
        ConcurrentHashMap<Long, EntityType<?>> byHash = new ConcurrentHashMap<>();
        for (EntityType<?> et : BuiltInRegistries.ENTITY_TYPE) {
            Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(et);
            if (id != null && !"minecraft".equals(id.getNamespace())) {
                byHash.put(Long.valueOf(Xxh64.hash(id.toString())), et);
            }
        }
        int applied = 0;
        for (McntExtDir.SpawnPlacementDef d : defs) {
            if (d == null || d.entityHash() == 0L) continue;
            EntityType<?> et = byHash.get(Long.valueOf(d.entityHash()));
            if (et == null) continue;
            SpawnPlacementType pt = toPlacementType(d.placementType());
            Heightmap.Types hm = toHeightmap(d.heightmap());
            SpawnPlacements.SpawnPredicate<Mob> pred = toPredicate(d.predicate());
            if (pt == null || hm == null || pred == null) continue;
            map.remove(et);
            try {
                MH_SPAWN_REGISTER.invoke((EntityType<Mob>) et, pt, hm, pred);
                REGISTERED_SPAWN_TYPES.addIfAbsent(et);
                applied++;
            } catch (Throwable t) {
                if (diag != null) {
                    diag.warn("MSPN_REGISTER_FAIL", "Failed registering SpawnPlacement for "
                        + BuiltInRegistries.ENTITY_TYPE.getKey(et) + ": " + t.getMessage());
                }
            }
        }
        return applied;
    }

    static SpawnPlacementType toPlacementType(int code) {
        return switch (code) {
            case McntExtDir.SPAWN_PLACE_ON_GROUND -> SpawnPlacementTypes.ON_GROUND;
            case McntExtDir.SPAWN_PLACE_IN_WATER -> SpawnPlacementTypes.IN_WATER;
            case McntExtDir.SPAWN_PLACE_IN_LAVA -> SpawnPlacementTypes.IN_LAVA;
            case McntExtDir.SPAWN_PLACE_NO_RESTRICTIONS -> SpawnPlacementTypes.NO_RESTRICTIONS;
            default -> null;
        };
    }

    static Heightmap.Types toHeightmap(int code) {
        return switch (code) {
            case McntExtDir.SPAWN_HM_MOTION_BLOCKING_NO_LEAVES -> Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
            case McntExtDir.SPAWN_HM_MOTION_BLOCKING -> Heightmap.Types.MOTION_BLOCKING;
            case McntExtDir.SPAWN_HM_WORLD_SURFACE_WG -> Heightmap.Types.WORLD_SURFACE_WG;
            case McntExtDir.SPAWN_HM_WORLD_SURFACE -> Heightmap.Types.WORLD_SURFACE;
            case McntExtDir.SPAWN_HM_OCEAN_FLOOR_WG -> Heightmap.Types.OCEAN_FLOOR_WG;
            case McntExtDir.SPAWN_HM_OCEAN_FLOOR -> Heightmap.Types.OCEAN_FLOOR;
            default -> null;
        };
    }

    @SuppressWarnings("unchecked")
    static SpawnPlacements.SpawnPredicate<Mob> toPredicate(int code) {
        return switch (code) {
            case McntExtDir.SPAWN_PRED_MOB -> Mob::checkMobSpawnRules;
            case McntExtDir.SPAWN_PRED_MONSTER -> Monster::checkMonsterSpawnRules;
            case McntExtDir.SPAWN_PRED_ANIMAL -> (t, lvl, r, pos, rng) ->
                Animal.checkAnimalSpawnRules((EntityType<? extends Animal>) (EntityType<?>) t, lvl, r, pos, rng);
            case McntExtDir.SPAWN_PRED_WATER_CREATURE -> (t, lvl, r, pos, rng) ->
                WaterAnimal.checkSurfaceWaterAnimalSpawnRules((EntityType<? extends WaterAnimal>) (EntityType<?>) t, lvl, r, pos, rng);
            case McntExtDir.SPAWN_PRED_ANY_LIGHT_MONSTER -> (t, lvl, r, pos, rng) ->
                Monster.checkAnyLightMonsterSpawnRules((EntityType<? extends Monster>) (EntityType<?>) t, lvl, r, pos, rng);
            case McntExtDir.SPAWN_PRED_SURFACE_MONSTER -> Monster::checkSurfaceMonstersSpawnRules;
            default -> null;
        };
    }

    static boolean spawnHandlesReady() {
        return VH_SPAWN_DATA != null && MH_SPAWN_REGISTER != null;
    }

    static List<RegisteredBoat> registeredBoats() {
        return new ArrayList<>(BOATS);
    }

    static List<RegisteredZombie> registeredZombies() {
        return new ArrayList<>(ZOMBIES);
    }

    private static Item resolveDropItem(long itemHash, boolean chest) {
        Item it = Mc264ThrownItem.resolveItem(itemHash);
        if (it != null && it != Items.AIR) {
            return it;
        }
        return chest ? Items.OAK_CHEST_BOAT : Items.OAK_BOAT;
    }

    /** Custom {@link Zombie} subclass backing {@link EntityBase#KIND_ZOMBIE} and {@code MEXT}/{@code MZMB}. */
    public static final class MarrowZombieEntity extends Zombie {
        private final boolean noSunBurn;
        private final boolean noBaby;
        private final boolean noWaterConvert;
        private final int soundPreset;

        public MarrowZombieEntity(EntityType<? extends Zombie> type, Level level, int flags, int soundPreset) {
            super(type, level);
            this.noSunBurn = (flags & McntExtDir.ZOMBIE_FLAG_NO_SUN_BURN) != 0;
            this.noBaby = (flags & McntExtDir.ZOMBIE_FLAG_NO_BABY) != 0;
            this.noWaterConvert = (flags & McntExtDir.ZOMBIE_FLAG_NO_WATER_CONVERT) != 0;
            this.soundPreset = soundPreset;
        }

        @Override
        protected boolean isSunSensitive() {
            return !noSunBurn;
        }

        @Override
        protected boolean convertsInWater() {
            return !noWaterConvert;
        }

        @Override
        public boolean isBaby() {
            return !noBaby && super.isBaby();
        }

        @Override
        public void setBaby(boolean baby) {
            if (!noBaby) {
                super.setBaby(baby);
            }
        }

        @Override
        protected SoundEvent getAmbientSound() {
            return switch (soundPreset) {
                case McntExtDir.ZOMBIE_SOUND_HUSK -> SoundEvents.HUSK_AMBIENT;
                case McntExtDir.ZOMBIE_SOUND_DROWNED -> SoundEvents.DROWNED_AMBIENT;
                case McntExtDir.ZOMBIE_SOUND_ZOMBIFIED_PIGLIN -> SoundEvents.ZOMBIFIED_PIGLIN_AMBIENT;
                default -> super.getAmbientSound();
            };
        }

        @Override
        protected SoundEvent getHurtSound(DamageSource source) {
            return switch (soundPreset) {
                case McntExtDir.ZOMBIE_SOUND_HUSK -> SoundEvents.HUSK_HURT;
                case McntExtDir.ZOMBIE_SOUND_DROWNED -> SoundEvents.DROWNED_HURT;
                case McntExtDir.ZOMBIE_SOUND_ZOMBIFIED_PIGLIN -> SoundEvents.ZOMBIFIED_PIGLIN_HURT;
                default -> super.getHurtSound(source);
            };
        }

        @Override
        protected SoundEvent getDeathSound() {
            return switch (soundPreset) {
                case McntExtDir.ZOMBIE_SOUND_HUSK -> SoundEvents.HUSK_DEATH;
                case McntExtDir.ZOMBIE_SOUND_DROWNED -> SoundEvents.DROWNED_DEATH;
                case McntExtDir.ZOMBIE_SOUND_ZOMBIFIED_PIGLIN -> SoundEvents.ZOMBIFIED_PIGLIN_DEATH;
                default -> super.getDeathSound();
            };
        }

        @Override
        protected SoundEvent getStepSound() {
            return switch (soundPreset) {
                case McntExtDir.ZOMBIE_SOUND_HUSK -> SoundEvents.HUSK_STEP;
                case McntExtDir.ZOMBIE_SOUND_DROWNED -> SoundEvents.DROWNED_STEP;
                default -> super.getStepSound();
            };
        }
    }
}