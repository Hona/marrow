package com.marrow.mc264;

import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.cubemob.AbstractCubeMob;
import net.minecraft.world.entity.monster.cubemob.Slime;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe registration and runtime subclasses for {@code MENB} v1 entity bases
 * {@code ENT_BASE_SLIME} ({@link Slime} / {@link AbstractCubeMob}),
 * {@code ENT_BASE_ARMOR_STAND} ({@link ArmorStand}), and
 * {@code ENT_BASE_ITEM_FRAME} ({@link ItemFrame}), plus {@code SYNC_OP_ENTITY_SET_SIZE} and
 * {@link ServerPlayer} self-passenger sync helpers.
 */
public final class Mc264EntityBases {
    /** Minimum valid {@link AbstractCubeMob} size. */
    public static final int MIN_CUBE_SIZE = 1;
    /** Maximum valid {@link AbstractCubeMob} size. */
    public static final int MAX_CUBE_SIZE = 127;

    record SlimeEntry(int defId, long typeHash, Identifier id, EntityType<MarrowSlimeEntity> type, EntityBase base, McntExtDir.EntityExtDef extra) {}
    record StandEntry(int defId, long typeHash, Identifier id, EntityType<MarrowArmorStandEntity> type, EntityBase base, McntExtDir.EntityExtDef extra) {}
    record FrameEntry(int defId, long typeHash, Identifier id, EntityType<MarrowItemFrameEntity> type, EntityBase base, McntExtDir.EntityExtDef extra) {}

    private static final CopyOnWriteArrayList<SlimeEntry> SLIMES = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<StandEntry> STANDS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<FrameEntry> FRAMES = new CopyOnWriteArrayList<>();
    private static final ConcurrentHashMap<Integer, EntityType<?>> BY_DEF_ID = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<EntityType<?>, Integer> ATTR_KINDS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<EntityType<?>, AttributeSupplier> ATTRS = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> ALLOW_PLAYER_VEHICLE = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static volatile boolean hasAny;

    private Mc264EntityBases() {}

    static boolean hasAny() { return hasAny; }
    static List<SlimeEntry> slimes() { return SLIMES.isEmpty() ? List.of() : new ArrayList<>(SLIMES); }
    static List<StandEntry> stands() { return STANDS.isEmpty() ? List.of() : new ArrayList<>(STANDS); }
    static List<FrameEntry> frames() { return FRAMES.isEmpty() ? List.of() : new ArrayList<>(FRAMES); }

    static void reset() {
        SLIMES.clear();
        STANDS.clear();
        FRAMES.clear();
        BY_DEF_ID.clear();
        ATTR_KINDS.clear();
        ATTRS.clear();
        hasAny = false;
    }

    /** Lazily builds and caches the {@link AttributeSupplier} after {@code BuiltInRegistries.ATTRIBUTE} is bound. */
    static AttributeSupplier attributesFor(EntityType<?> type) {
        if (!hasAny || type == null) return null;
        AttributeSupplier cached = ATTRS.get(type);
        if (cached != null) return cached;
        Integer kind = ATTR_KINDS.get(type);
        if (kind == null) return null;
        AttributeSupplier built = switch (kind.intValue()) {
            case EntityBase.KIND_SLIME -> Monster.createMonsterAttributes().build();
            case EntityBase.KIND_ARMOR_STAND -> ArmorStand.createAttributes().build();
            default -> null;
        };
        if (built != null) {
            ATTRS.putIfAbsent(type, built);
        }
        return built;
    }

    static boolean hasAttributes(EntityType<?> type) {
        return hasAny && type != null && ATTR_KINDS.containsKey(type);
    }

    /** Returns {@code true} while {@link #mountEntity} is executing a {@code SYNC_ENTITY_MOUNT} onto a {@link ServerPlayer}. */
    static boolean isPlayerVehicleMountAllowed() {
        return Boolean.TRUE.equals(ALLOW_PLAYER_VEHICLE.get());
    }

    /**
     * Mounts {@code rider} onto {@code vehicle} for {@code SYNC_ENTITY_MOUNT}, allowing
     * {@link ServerPlayer} vehicles (whose {@code EntityType.canSerialize()} is {@code false})
     * with {@code force = true} and sending {@link ClientboundSetPassengersPacket} back to the
     * carrying player so their own client sees the passenger immediately.
     */
    static boolean mountEntity(Entity rider, Entity vehicle, int seat) {
        if (rider == null || vehicle == null || seat != 0) return false;
        boolean playerVehicle = vehicle instanceof ServerPlayer;
        boolean force = playerVehicle || vehicle.getRootVehicle() instanceof ServerPlayer;
        boolean mounted;
        if (playerVehicle) {
            ALLOW_PLAYER_VEHICLE.set(Boolean.TRUE);
            try {
                mounted = rider.startRiding(vehicle, true, true);
            } finally {
                ALLOW_PLAYER_VEHICLE.set(Boolean.FALSE);
            }
        } else {
            mounted = rider.startRiding(vehicle, force, true);
        }
        if (mounted) {
            sendSelfPassengers(vehicle);
        }
        return mounted;
    }

    /** Sends {@link ClientboundSetPassengersPacket} to {@code vehicle} when it is a {@link ServerPlayer}. */
    static void sendSelfPassengers(Entity vehicle) {
        if (vehicle instanceof ServerPlayer sp && sp.connection != null) {
            sp.connection.send(new ClientboundSetPassengersPacket(sp));
        }
    }

    static void register(McntDefs.EntityDef ed, Identifier parsed, HostCoreRuntime runtime) {
        if (ed == null || ed.base == null || parsed == null) return;
        EntityBase base = ed.base;
        long typeHash = Mc264RegistrySwap.effectiveHash(ed.idHash, ed.id);
        McntExtDir.EntityExtDef ex = runtime != null ? runtime.entityExt(typeHash) : null;
        int defId = ed.defId;
        int track = ed.trackingRange > 0 ? ed.trackingRange : 10;
        int interval = ed.updateInterval > 0 ? ed.updateInterval : 3;
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, parsed);

        if (base.isSlime()) {
            float w = ed.width > 0.0f ? ed.width : 0.52f;
            float h = ed.height > 0.0f ? ed.height : 0.52f;
            MobCategory cat = (ex != null && ex.passive()) ? MobCategory.CREATURE : MobCategory.MONSTER;
            EntityType.Builder<MarrowSlimeEntity> b = EntityType.Builder
                .<MarrowSlimeEntity>of((t, lvl) -> new MarrowSlimeEntity(t, lvl, defId, typeHash, base, ex), cat)
                .sized(w, h)
                .eyeHeight(ed.eyeHeight > 0.0f ? ed.eyeHeight : h * 0.625f)
                .clientTrackingRange(track)
                .updateInterval(interval);
            if ((ed.flags & McntDefs.ENT_FIRE_IMMUNE) != 0) b.fireImmune();
            EntityType<MarrowSlimeEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, Mc264Projectiles.buildNoDfu(b, key));
            ATTR_KINDS.put(type, Integer.valueOf(EntityBase.KIND_SLIME));
            SLIMES.add(new SlimeEntry(defId, typeHash, parsed, type, base, ex));
            BY_DEF_ID.put(Integer.valueOf(defId), type);
            hasAny = true;
        } else if (base.isArmorStand()) {
            float w = ed.width > 0.0f ? ed.width : 0.5f;
            float h = ed.height > 0.0f ? ed.height : 1.975f;
            EntityType.Builder<MarrowArmorStandEntity> b = EntityType.Builder
                .<MarrowArmorStandEntity>of((t, lvl) -> new MarrowArmorStandEntity(t, lvl, defId, typeHash, base, ex), MobCategory.MISC)
                .sized(w, h)
                .eyeHeight(ed.eyeHeight > 0.0f ? ed.eyeHeight : h * 0.9f)
                .clientTrackingRange(track)
                .updateInterval(interval);
            if ((ed.flags & McntDefs.ENT_FIRE_IMMUNE) != 0 || (ex != null && ex.explosionImmune())) b.fireImmune();
            EntityType<MarrowArmorStandEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, Mc264Projectiles.buildNoDfu(b, key));
            ATTR_KINDS.put(type, Integer.valueOf(EntityBase.KIND_ARMOR_STAND));
            STANDS.add(new StandEntry(defId, typeHash, parsed, type, base, ex));
            BY_DEF_ID.put(Integer.valueOf(defId), type);
            hasAny = true;
        } else if (base.isItemFrame()) {
            float w = ed.width > 0.0f ? ed.width : 0.5f;
            float h = ed.height > 0.0f ? ed.height : 0.5f;
            EntityType.Builder<MarrowItemFrameEntity> b = EntityType.Builder
                .<MarrowItemFrameEntity>of((t, lvl) -> new MarrowItemFrameEntity(t, lvl, defId, typeHash, base, ex), MobCategory.MISC)
                .sized(w, h)
                .eyeHeight(0.0f)
                .clientTrackingRange(track)
                .updateInterval(Integer.MAX_VALUE);
            if ((ed.flags & McntDefs.ENT_FIRE_IMMUNE) != 0 || (ex != null && ex.explosionImmune())) b.fireImmune();
            EntityType<MarrowItemFrameEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, Mc264Projectiles.buildNoDfu(b, key));
            FRAMES.add(new FrameEntry(defId, typeHash, parsed, type, base, ex));
            BY_DEF_ID.put(Integer.valueOf(defId), type);
            hasAny = true;
        }
    }

    static Entity spawnAt(ServerLevel lvl, int defId, double x, double y, double z) {
        if (!hasAny || lvl == null) return null;
        EntityType<?> type = BY_DEF_ID.get(Integer.valueOf(defId));
        if (type == null) return null;
        Entity e = type.create(lvl, EntitySpawnReason.COMMAND);
        if (e == null) return null;
        e.snapTo(x, y, z, 0.0f, 0.0f);
        if (e instanceof MarrowSlimeEntity ms) {
            ms.finalizeSpawn(lvl, lvl.getCurrentDifficultyAt(BlockPos.containing(x, y, z)), EntitySpawnReason.COMMAND, null);
        }
        return lvl.addFreshEntity(e) ? e : null;
    }

    /** Handles {@code CombatEntityCodec.SYNC_OP_ENTITY_SET_SIZE} ({@code 16 B -> 1 B}). */
    static int syncEntitySetSize(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != 16 || in.length < 16 || outCap < 1 || out.length < 1) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        int size = PlayerOpsCodec.le32(in, 8);
        int resetRaw = PlayerOpsCodec.le32(in, 12);
        if (rawId == 0L || size < MIN_CUBE_SIZE || size > MAX_CUBE_SIZE || (resetRaw != 0 && resetRaw != 1)) {
            return -1;
        }
        out[0] = 0;
        if (srv == null || adapter == null) return 1;
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (e instanceof AbstractCubeMob cube && !cube.isRemoved()) {
            cube.setSize(size, resetRaw != 0);
            out[0] = 1;
        }
        return 1;
    }

    static Item resolveItemByHash(long hash) {
        if (hash == 0L) return null;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad != null) {
            Item it = ad.resolveItemByHash(hash);
            if (it != null && it != Items.AIR) return it;
        }
        return null;
    }

    /** Custom {@link Slime} ({@link AbstractCubeMob}) entity for {@code ENT_BASE_SLIME}. */
    public static final class MarrowSlimeEntity extends Slime {
        private final int defId;
        private final long typeHash;
        private final EntityBase base;
        private final McntExtDir.EntityExtDef extra;
        private volatile ParticleOptions cachedParticle;
        private volatile boolean particleResolved;

        public MarrowSlimeEntity(
            EntityType<? extends Slime> type, Level level,
            int defId, long typeHash, EntityBase base, McntExtDir.EntityExtDef extra
        ) {
            super(type, level);
            this.defId = defId;
            this.typeHash = typeHash;
            this.base = base;
            this.extra = extra;
            if (extra != null && extra.defaultSize() > 0) {
                this.setSize(extra.defaultSize(), true);
            }
            if (extra != null && extra.passive()) {
                this.targetSelector.removeAllGoals(g -> true);
            }
        }

        public int marrowDefId() { return defId; }
        public long marrowTypeHash() { return typeHash; }
        public EntityBase marrowBase() { return base; }
        public McntExtDir.EntityExtDef marrowExtra() { return extra; }

        @Override
        protected boolean canDealDamage() {
            if (extra != null && extra.passive()) return false;
            return super.canDealDamage();
        }

        @Override
        protected int getSplitCount() {
            if (extra != null && extra.noSplit()) return 0;
            return super.getSplitCount();
        }

        @Override
        protected ParticleOptions getParticleType() {
            if (!particleResolved) {
                ParticleOptions resolved = null;
                if (extra != null && !extra.auxId().isEmpty()) {
                    Identifier pid = Identifier.tryParse(extra.auxId());
                    if (pid != null) {
                        Optional<ParticleType<?>> opt = BuiltInRegistries.PARTICLE_TYPE.getOptional(pid);
                        if (opt.isPresent() && opt.get() instanceof SimpleParticleType spt) {
                            resolved = spt;
                        }
                    }
                }
                cachedParticle = resolved;
                particleResolved = true;
            }
            return cachedParticle != null ? cachedParticle : ParticleTypes.ITEM_SLIME;
        }

        @Override
        public SpawnGroupData finalizeSpawn(
            ServerLevelAccessor level, DifficultyInstance diff, EntitySpawnReason reason, SpawnGroupData data
        ) {
            SpawnGroupData out = super.finalizeSpawn(level, diff, reason, data);
            if (extra != null) {
                if (extra.defaultSize() > 0) {
                    this.setSize(extra.defaultSize(), true);
                } else if (extra.minSize() > 0 || extra.maxSize() > 0) {
                    int lo = extra.minSize() > 0 ? extra.minSize() : 1;
                    int hi = extra.maxSize() > 0 ? extra.maxSize() : Math.max(lo, 4);
                    int cur = this.getSize();
                    int clamped = Math.clamp(cur, lo, hi);
                    if (clamped != cur) this.setSize(clamped, true);
                }
            }
            return out;
        }

        @Override
        protected void readAdditionalSaveData(ValueInput in) {
            super.readAdditionalSaveData(in);
            if (extra != null && extra.defaultSize() > 0 && in.getInt("Size").isEmpty()) {
                this.setSize(extra.defaultSize(), true);
            }
        }
    }

    /** Custom {@link ArmorStand} entity for {@code ENT_BASE_ARMOR_STAND}. */
    public static final class MarrowArmorStandEntity extends ArmorStand {
        private static final EquipmentSlot[] CHECK_SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET,
            EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND
        };

        private final int defId;
        private final long typeHash;
        private final EntityBase base;
        private final McntExtDir.EntityExtDef extra;

        public MarrowArmorStandEntity(
            EntityType<? extends ArmorStand> type, Level level,
            int defId, long typeHash, EntityBase base, McntExtDir.EntityExtDef extra
        ) {
            super(type, level);
            this.defId = defId;
            this.typeHash = typeHash;
            this.base = base;
            this.extra = extra;
            if (extra != null) {
                if (extra.small()) {
                    byte cur = this.entityData.get(DATA_CLIENT_FLAGS).byteValue();
                    this.entityData.set(DATA_CLIENT_FLAGS, Byte.valueOf((byte) (cur | CLIENT_FLAG_SMALL)));
                }
                if (extra.showArms()) this.setShowArms(true);
                if (extra.noBasePlate()) this.setNoBasePlate(true);
            }
        }

        public int marrowDefId() { return defId; }
        public long marrowTypeHash() { return typeHash; }
        public McntExtDir.EntityExtDef marrowExtra() { return extra; }

        /** Returns {@code true} when any armor or hand slot holds a non-empty stack. */
        public boolean isDressed() {
            for (EquipmentSlot s : CHECK_SLOTS) {
                if (!this.getItemBySlot(s).isEmpty()) return true;
            }
            return false;
        }

        @Override
        public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
            if (extra != null && extra.explosionImmune() && source != null
                && (source.is(DamageTypeTags.IS_EXPLOSION) || source.is(DamageTypeTags.IS_FIRE))) {
                return false;
            }
            return super.hurtServer(level, source, amount);
        }

        @Override
        protected void readAdditionalSaveData(ValueInput in) {
            super.readAdditionalSaveData(in);
            if (extra != null) {
                if (extra.small() && in.getBooleanOr("Small", true)) {
                    byte cur = this.entityData.get(DATA_CLIENT_FLAGS).byteValue();
                    this.entityData.set(DATA_CLIENT_FLAGS, Byte.valueOf((byte) (cur | CLIENT_FLAG_SMALL)));
                }
                if (extra.showArms() && in.getBooleanOr("ShowArms", true)) {
                    this.setShowArms(true);
                }
                if (extra.noBasePlate() && in.getBooleanOr("NoBasePlate", true)) {
                    this.setNoBasePlate(true);
                }
            }
        }

        @Override
        public ItemStack getPickResult() {
            Item drop = base != null ? resolveItemByHash(base.defaultItemHash) : null;
            return drop != null ? new ItemStack(drop) : super.getPickResult();
        }
    }

    /** Custom {@link ItemFrame} entity for {@code ENT_BASE_ITEM_FRAME} (8 or 16 rotations, reverse, fullbright, clear, immune). */
    public static final class MarrowItemFrameEntity extends ItemFrame {
        private static final EntityDataAccessor<Integer> DATA_ROT16 =
            SynchedEntityData.defineId(MarrowItemFrameEntity.class, EntityDataSerializers.INT);

        private final int defId;
        private final long typeHash;
        private final EntityBase base;
        private final McntExtDir.EntityExtDef extra;

        public MarrowItemFrameEntity(
            EntityType<? extends ItemFrame> type, Level level,
            int defId, long typeHash, EntityBase base, McntExtDir.EntityExtDef extra
        ) {
            super(type, level);
            this.defId = defId;
            this.typeHash = typeHash;
            this.base = base;
            this.extra = extra;
        }

        public int marrowDefId() { return defId; }
        public long marrowTypeHash() { return typeHash; }
        public McntExtDir.EntityExtDef marrowExtra() { return extra; }
        public boolean has16Rotations() { return extra != null && extra.rotations16(); }
        public boolean isReverseRotation() { return extra != null && extra.reverseRotation(); }

        @Override
        protected void defineSynchedData(SynchedEntityData.Builder builder) {
            super.defineSynchedData(builder);
            builder.define(DATA_ROT16, Integer.valueOf(0));
        }

        @Override
        public int getRotation() {
            return has16Rotations() ? this.entityData.get(DATA_ROT16).intValue() : super.getRotation();
        }

        @Override
        public void setRotation(int rot) {
            if (has16Rotations()) {
                int r = Math.floorMod(rot, 16);
                this.entityData.set(DATA_ROT16, Integer.valueOf(r));
                super.setRotation(r / 2);
                if (!this.level().isClientSide() && this.pos != null) {
                    this.level().updateNeighbourForOutputSignal(this.pos, Blocks.AIR);
                }
            } else {
                super.setRotation(Math.floorMod(rot, 8));
            }
        }

        @Override
        public int getAnalogOutput() {
            if (this.getItem().isEmpty()) return 0;
            if (has16Rotations()) {
                return Math.min(15, (this.getRotation() % 16) + 1);
            }
            return super.getAnalogOutput();
        }

        @Override
        public InteractionResult interact(Player player, InteractionHand hand, Vec3 hitPos) {
            if (!this.getItem().isEmpty() && isReverseRotation()) {
                if (!this.level().isClientSide()) {
                    this.playSound(this.getRotateItemSound(), 1.0f, 1.0f);
                    this.setRotation(this.getRotation() - 1);
                }
                return InteractionResult.SUCCESS;
            }
            return super.interact(player, hand, hitPos);
        }

        @Override
        protected void addAdditionalSaveData(ValueOutput out) {
            super.addAdditionalSaveData(out);
            if (has16Rotations()) {
                out.putInt("MarrowRot16", this.entityData.get(DATA_ROT16).intValue());
            }
        }

        @Override
        protected void readAdditionalSaveData(ValueInput in) {
            super.readAdditionalSaveData(in);
            if (has16Rotations()) {
                int r = Math.floorMod(in.getIntOr("MarrowRot16", super.getRotation() * 2), 16);
                this.entityData.set(DATA_ROT16, Integer.valueOf(r));
            }
        }

        @Override
        public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
            if (extra != null && extra.explosionImmune() && source != null
                && (source.is(DamageTypeTags.IS_EXPLOSION) || source.is(DamageTypeTags.IS_FIRE))) {
                return false;
            }
            return super.hurtServer(level, source, amount);
        }

        @Override
        protected ItemStack getFrameItemStack() {
            Item drop = base != null ? resolveItemByHash(base.defaultItemHash) : null;
            return drop != null ? new ItemStack(drop) : super.getFrameItemStack();
        }

        @Override
        public void setDirection(Direction dir) {
            super.setDirection(dir);
        }
    }
}
