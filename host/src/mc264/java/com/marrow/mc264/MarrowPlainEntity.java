package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.McntDefs;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Dedicated-server-safe non-living {@link Entity} backing {@code MCNT} {@code TBL_ENTITY} entries
 * flagged with {@link McntDefs#ENT_NON_LIVING} (seat anchors, markers, and static rideable props).
 *
 * <p>Unlike {@link MarrowEntity}, this class does not extend {@code LivingEntity}: it requires no
 * {@code DefaultAttributes}, has zero mob AI/living tick overhead, and always returns {@code false}
 * from {@link #showVehicleHealth()} so mount hearts never cover the player's hunger bar.
 */
public final class MarrowPlainEntity extends Entity implements MarrowSeatedEntity {
    private static final String KEY_DEF_ID = "marrow_def_id";
    private static final String KEY_TRANSIENT_ID = "marrow_transient_id";
    private static final String KEY_HAS_AABB = "marrow_has_aabb";
    private static final String KEY_AABB_MIN_X = "marrow_aabb_min_x";
    private static final String KEY_AABB_MIN_Y = "marrow_aabb_min_y";
    private static final String KEY_AABB_MIN_Z = "marrow_aabb_min_z";
    private static final String KEY_AABB_MAX_X = "marrow_aabb_max_x";
    private static final String KEY_AABB_MAX_Y = "marrow_aabb_max_y";
    private static final String KEY_AABB_MAX_Z = "marrow_aabb_max_z";
    private static final String KEY_PICK_ITEM = "marrow_pick_item";
    private static final double DEFAULT_GRAVITY = 0.08d;
    private static final Vector3fc ZERO_VEC = new Vector3f(0.0f, 0.0f, 0.0f);
    private static final float DEG_TO_RAD = 0.017453292f;
    private static final int EMPTY_SEAT = -1;
    private static final int MAX_PACKED_SEATS = 16;
    private static final long SEATS_IN_PASSENGER_ORDER = 0xFEDC_BA98_7654_3210L;
    private static final EntityDataAccessor<Long> PASSENGER_SEATS =
        SynchedEntityData.defineId(MarrowPlainEntity.class, EntityDataSerializers.LONG);
    private static final EntityDataAccessor<Boolean> HAS_CUSTOM_AABB =
        SynchedEntityData.defineId(MarrowPlainEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Vector3fc> AABB_MIN =
        SynchedEntityData.defineId(MarrowPlainEntity.class, EntityDataSerializers.VECTOR3);
    private static final EntityDataAccessor<Vector3fc> AABB_MAX =
        SynchedEntityData.defineId(MarrowPlainEntity.class, EntityDataSerializers.VECTOR3);
    private static final EntityDataAccessor<ItemStack> PICK_ITEM =
        SynchedEntityData.defineId(MarrowPlainEntity.class, EntityDataSerializers.ITEM_STACK);

    private static final ConcurrentHashMap<Integer, EntityType<MarrowPlainEntity>> BY_DEF_ID = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<EntityType<MarrowPlainEntity>, McntDefs.EntityDef> DEFS_BY_TYPE = new ConcurrentHashMap<>();

    private int marrowDefId;
    private long marrowTransientId;
    private final List<McntDefs.EntitySeat> seats;
    private final boolean noSneakDismount;
    private final boolean saveable;
    private final boolean pushable;
    private final boolean weightless;
    private final boolean noPhysicsFlag;
    private final boolean invulnerableFlag;
    private final boolean noFluidPush;
    private final boolean canRideBoat;
    private final int[] seatOccupants = new int[McntDefs.MAX_ENTITY_SEATS];
    private int pendingSeatRiderId = EMPTY_SEAT;
    private int pendingSeatIndex = EMPTY_SEAT;

    /** Constructs a {@code MarrowPlainEntity} with declared {@code MSET} seats and {@code EntityDef.flags}. */
    public MarrowPlainEntity(
        EntityType<? extends MarrowPlainEntity> type,
        Level level,
        int defId,
        long transientId,
        List<McntDefs.EntitySeat> seats,
        boolean noSneakDismount,
        int flags
    ) {
        super(type, level);
        this.marrowDefId = defId;
        this.marrowTransientId = transientId;
        this.seats = seats == null ? List.of() : List.copyOf(seats);
        this.noSneakDismount = noSneakDismount;
        this.saveable = (flags & McntDefs.ENT_SAVEABLE) != 0 && type != null && type.canSerialize();
        this.noPhysicsFlag = (flags & McntDefs.ENT_NO_PHYSICS) != 0;
        this.invulnerableFlag = (flags & McntDefs.ENT_INVULNERABLE) != 0;
        this.noFluidPush = (flags & McntDefs.ENT_NO_FLUID_PUSH) != 0 || this.noPhysicsFlag;
        this.canRideBoat = (flags & McntDefs.ENT_CAN_RIDE_BOAT) != 0 && !this.noPhysicsFlag;
        this.pushable = (flags & McntDefs.ENT_PUSHABLE) != 0 && !this.noPhysicsFlag;
        this.weightless = (flags & McntDefs.ENT_NO_GRAVITY) != 0 || this.noPhysicsFlag;
        this.noPhysics = this.noPhysicsFlag;
        Arrays.fill(this.seatOccupants, EMPTY_SEAT);
    }

    /** Registers a non-living {@code EntityDef} in {@code BuiltInRegistries.ENTITY_TYPE}. */
    static EntityType<MarrowPlainEntity> register(McntDefs.EntityDef ed, Identifier parsed) {
        float width = Float.isFinite(ed.width) && ed.width > 0.0f ? ed.width : 0.001f;
        float height = Float.isFinite(ed.height) && ed.height > 0.0f ? ed.height : 0.001f;
        int defId = ed.defId;
        List<McntDefs.EntitySeat> seats = ed.seats;
        boolean noSneak = ed.noSneakDismount;
        boolean saveable = (ed.flags & McntDefs.ENT_SAVEABLE) != 0;
        int flags = ed.flags;
        EntityType.Builder<MarrowPlainEntity> builder = EntityType.Builder.<MarrowPlainEntity>of(
            (t, lvl) -> new MarrowPlainEntity(t, lvl, defId, 0L, seats, noSneak, flags),
            MobCategory.MISC
        ).sized(width, height);
        if (Float.isFinite(ed.eyeHeight) && ed.eyeHeight > 0.0f) {
            builder.eyeHeight(ed.eyeHeight);
        }
        if (ed.trackingRange > 0) {
            builder.clientTrackingRange(ed.trackingRange);
        }
        if (ed.updateInterval > 0) {
            builder.updateInterval(ed.updateInterval);
        }
        if ((flags & McntDefs.ENT_FIRE_IMMUNE) != 0) {
            builder.fireImmune();
        }
        if ((flags & McntDefs.ENT_SUMMONABLE) == 0) {
            builder.noSummon();
        }
        if (!saveable) {
            builder.noSave();
        }
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, parsed);
        EntityType<MarrowPlainEntity> built;
        boolean prev = SharedConstants.CHECK_DATA_FIXER_SCHEMA;
        SharedConstants.CHECK_DATA_FIXER_SCHEMA = false;
        try {
            built = builder.build(key);
        } finally {
            SharedConstants.CHECK_DATA_FIXER_SCHEMA = prev;
        }
        EntityType<MarrowPlainEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, built);
        BY_DEF_ID.put(Integer.valueOf(defId), type);
        DEFS_BY_TYPE.put(type, ed);
        return type;
    }

    /** Spawns a registered {@code MarrowPlainEntity} at {@code (x, y, z)}, or returns {@code null} if unknown/failed. */
    static MarrowPlainEntity spawnAt(ServerLevel lvl, int defId, double x, double y, double z, long transientId) {
        EntityType<MarrowPlainEntity> type = BY_DEF_ID.get(Integer.valueOf(defId));
        if (type == null) {
            return null;
        }
        McntDefs.EntityDef ed = DEFS_BY_TYPE.get(type);
        MarrowPlainEntity ent = ed != null
            ? new MarrowPlainEntity(type, lvl, defId, transientId, ed.seats, ed.noSneakDismount, ed.flags)
            : new MarrowPlainEntity(type, lvl, defId, transientId, List.of(), false, McntDefs.ENT_NON_LIVING);
        ent.setPos(x, y, z);
        return lvl.addFreshEntity(ent) ? ent : null;
    }

    /** Returns registered {@code MarrowPlainEntity} types in deterministic {@code defId} order. */
    static List<EntityType<MarrowPlainEntity>> registeredTypes() {
        if (BY_DEF_ID.isEmpty()) {
            return List.of();
        }
        ArrayList<Integer> ids = new ArrayList<>(BY_DEF_ID.keySet());
        Collections.sort(ids);
        ArrayList<EntityType<MarrowPlainEntity>> out = new ArrayList<>(ids.size());
        for (Integer id : ids) {
            EntityType<MarrowPlainEntity> t = BY_DEF_ID.get(id);
            if (t != null) out.add(t);
        }
        return out;
    }

    @Override
    public int marrowDefId() {
        return marrowDefId;
    }

    @Override
    public List<McntDefs.EntitySeat> seats() {
        return seats;
    }

    @Override
    public boolean isSaveable() {
        return saveable;
    }

    @Override
    public boolean noSneakDismount() {
        return noSneakDismount;
    }

    @Override
    public boolean showVehicleHealth() {
        return false;
    }

    @Override
    public boolean isPickable() {
        return !noPhysicsFlag && !isRemoved();
    }

    @Override
    public boolean isPushable() {
        return pushable && !isRemoved();
    }

    @Override
    public boolean isNoGravity() {
        return weightless || super.isNoGravity();
    }

    @Override
    public boolean isPushedByFluid() {
        return !noFluidPush && super.isPushedByFluid();
    }

    @Override
    protected double getDefaultGravity() {
        return DEFAULT_GRAVITY;
    }

    @Override
    public void tick() {
        super.tick();
        if (noPhysicsFlag || isRemoved()) {
            return;
        }
        if (!isPassenger() && !isNoGravity()) {
            applyGravity();
            Vec3 vel = getDeltaMovement();
            if (vel.x != 0.0d || vel.y != 0.0d || vel.z != 0.0d) {
                move(MoverType.SELF, vel);
                Vec3 after = getDeltaMovement();
                double hDrag = onGround() ? 0.6d : 0.98d;
                setDeltaMovement(after.x * hDrag, after.y * 0.98d, after.z * hDrag);
            }
        }
        if (canRideBoat && !isPassenger() && !level().isClientSide()) {
            List<AbstractBoat> boats = level().getEntitiesOfClass(
                AbstractBoat.class,
                getBoundingBox().inflate(0.2d, -0.01d, 0.2d),
                b -> !b.isRemoved() && getBbWidth() < b.getBbWidth()
            );
            for (int i = 0; i < boats.size(); i++) {
                if (startRiding(boats.get(i), false, true)) {
                    break;
                }
            }
        }
    }

    /** Sets (or clears when all six values are {@code 0.0}) a synced relative bounding box clamped to {@code [-4, 4]}. */
    public boolean setCustomAabb(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
            || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)
            || minX > maxX || minY > maxY || minZ > maxZ) {
            return false;
        }
        if (minX == 0.0d && minY == 0.0d && minZ == 0.0d && maxX == 0.0d && maxY == 0.0d && maxZ == 0.0d) {
            this.entityData.set(HAS_CUSTOM_AABB, Boolean.FALSE);
            this.entityData.set(AABB_MIN, ZERO_VEC);
            this.entityData.set(AABB_MAX, ZERO_VEC);
            setBoundingBox(makeBoundingBox());
            return true;
        }
        double lim = CombatEntityCodec.ENTITY_AABB_MAX_EXTENT;
        float x0 = (float) Math.clamp(minX, -lim, lim);
        float y0 = (float) Math.clamp(minY, -lim, lim);
        float z0 = (float) Math.clamp(minZ, -lim, lim);
        float x1 = (float) Math.clamp(maxX, -lim, lim);
        float y1 = (float) Math.clamp(maxY, -lim, lim);
        float z1 = (float) Math.clamp(maxZ, -lim, lim);
        this.entityData.set(AABB_MIN, new Vector3f(x0, y0, z0));
        this.entityData.set(AABB_MAX, new Vector3f(x1, y1, z1));
        this.entityData.set(HAS_CUSTOM_AABB, Boolean.TRUE);
        setBoundingBox(makeBoundingBox());
        return true;
    }

    /** Returns {@code true} when a custom relative bounding box is active. */
    public boolean hasCustomAabb() {
        return this.entityData != null && Boolean.TRUE.equals(this.entityData.get(HAS_CUSTOM_AABB));
    }

    @Override
    protected AABB makeBoundingBox(Vec3 pos) {
        if (this.entityData != null && Boolean.TRUE.equals(this.entityData.get(HAS_CUSTOM_AABB))) {
            Vector3fc mn = this.entityData.get(AABB_MIN);
            Vector3fc mx = this.entityData.get(AABB_MAX);
            if (mn != null && mx != null) {
                return new AABB(
                    pos.x + mn.x(), pos.y + mn.y(), pos.z + mn.z(),
                    pos.x + mx.x(), pos.y + mx.y(), pos.z + mx.z()
                );
            }
        }
        return super.makeBoundingBox(pos);
    }

    /** Sets (or clears when empty) the synced {@link ItemStack} returned by {@link #getPickResult()}. */
    public void setPickItem(ItemStack stack) {
        this.entityData.set(PICK_ITEM, stack == null || stack.isEmpty() ? ItemStack.EMPTY : stack.copyWithCount(1));
    }

    @Override
    public ItemStack getPickResult() {
        if (this.entityData == null) {
            return null;
        }
        ItemStack stack = this.entityData.get(PICK_ITEM);
        return stack == null || stack.isEmpty() ? null : stack.copy();
    }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        if (invulnerableFlag || isRemoved()) {
            return false;
        }
        float filtered = Mc264EntityCombat.onPlainEntityHurt(this, level, source, amount);
        if (filtered > 0.0f && !isRemoved()) {
            this.discard();
            return true;
        }
        return false;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(PASSENGER_SEATS, SEATS_IN_PASSENGER_ORDER);
        builder.define(HAS_CUSTOM_AABB, Boolean.FALSE);
        builder.define(AABB_MIN, ZERO_VEC);
        builder.define(AABB_MAX, ZERO_VEC);
        builder.define(PICK_ITEM, ItemStack.EMPTY);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput in) {
        this.marrowDefId = in.getIntOr(KEY_DEF_ID, this.marrowDefId);
        this.marrowTransientId = in.getLongOr(KEY_TRANSIENT_ID, this.marrowTransientId);
        if (in.getBooleanOr(KEY_HAS_AABB, false)) {
            setCustomAabb(
                in.getFloatOr(KEY_AABB_MIN_X, 0.0f),
                in.getFloatOr(KEY_AABB_MIN_Y, 0.0f),
                in.getFloatOr(KEY_AABB_MIN_Z, 0.0f),
                in.getFloatOr(KEY_AABB_MAX_X, 0.0f),
                in.getFloatOr(KEY_AABB_MAX_Y, 0.0f),
                in.getFloatOr(KEY_AABB_MAX_Z, 0.0f)
            );
        }
        in.read(KEY_PICK_ITEM, ItemStack.CODEC).ifPresent(this::setPickItem);
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput out) {
        out.putInt(KEY_DEF_ID, this.marrowDefId);
        if (this.marrowTransientId != 0L) {
            out.putLong(KEY_TRANSIENT_ID, this.marrowTransientId);
        }
        if (hasCustomAabb()) {
            Vector3fc mn = this.entityData.get(AABB_MIN);
            Vector3fc mx = this.entityData.get(AABB_MAX);
            if (mn != null && mx != null) {
                out.putBoolean(KEY_HAS_AABB, true);
                out.putFloat(KEY_AABB_MIN_X, mn.x());
                out.putFloat(KEY_AABB_MIN_Y, mn.y());
                out.putFloat(KEY_AABB_MIN_Z, mn.z());
                out.putFloat(KEY_AABB_MAX_X, mx.x());
                out.putFloat(KEY_AABB_MAX_Y, mx.y());
                out.putFloat(KEY_AABB_MAX_Z, mx.z());
            }
        }
        ItemStack pick = this.entityData.get(PICK_ITEM);
        if (pick != null && !pick.isEmpty()) {
            out.store(KEY_PICK_ITEM, ItemStack.CODEC, pick);
        }
    }

    @Override
    public int seatOccupantId(int seat) {
        return (seat < 0 || seat >= seats.size()) ? EMPTY_SEAT : seatOccupants[seat];
    }

    @Override
    public String describeMountFailure(Entity rider, int seat) {
        if (rider == null) return "null rider";
        if (rider == this) return "self-mount";
        if (seats.isEmpty()) return "entity declares no seats";
        if (seat < 0 || seat >= seats.size()) return "seat out of range";
        int occ = seatOccupants[seat];
        if (occ != EMPTY_SEAT && occ != rider.getId()) return "seat occupied by entity " + occ;
        if (rider.isRemoved() || this.isRemoved()) return "rider or vehicle removed";
        if (rider.isShiftKeyDown()) return "rider is sneaking";
        if (!canAddPassenger(rider)) return "vehicle seats full";
        return "startRiding rejected";
    }

    @Override
    public boolean mountInSeat(Entity rider, int seat) {
        if (rider == null || rider == this || seat < 0 || seat >= seats.size()) {
            return false;
        }
        pruneStaleSeatOccupants();
        int riderId = rider.getId();
        int cur = seatOccupants[seat];
        if (cur != EMPTY_SEAT && cur != riderId) {
            return false;
        }
        if (rider.getVehicle() == this) {
            clearSeatFor(riderId);
            seatOccupants[seat] = riderId;
            positionRider(rider);
            syncPassengerSeats();
            return true;
        }
        pendingSeatRiderId = riderId;
        pendingSeatIndex = seat;
        try {
            return rider.startRiding(this, false, true);
        } finally {
            pendingSeatRiderId = EMPTY_SEAT;
            pendingSeatIndex = EMPTY_SEAT;
        }
    }

    private int seatIndexOf(Entity passenger) {
        if (passenger == null || seats.isEmpty()) return EMPTY_SEAT;
        int order = getPassengers().indexOf(passenger);
        if (level().isClientSide()) {
            if (order < 0 || order >= MAX_PACKED_SEATS || this.entityData == null) return order;
            Long packed = this.entityData.get(PASSENGER_SEATS);
            if (packed == null) return order;
            int seat = (int) ((packed.longValue() >>> (order * 4)) & 0xFL);
            return seat < seats.size() ? seat : order;
        }
        return serverSeatIndexOf(passenger, order);
    }

    private int serverSeatIndexOf(Entity passenger, int fallbackOrder) {
        int pid = passenger.getId();
        for (int i = 0; i < seats.size(); i++) {
            if (seatOccupants[i] == pid) return i;
        }
        return fallbackOrder;
    }

    private void syncPassengerSeats() {
        if (this.entityData == null || level().isClientSide()) return;
        List<Entity> passengers = getPassengers();
        int limit = Math.min(passengers.size(), Math.min(seats.size(), MAX_PACKED_SEATS));
        long packed = SEATS_IN_PASSENGER_ORDER;
        for (int i = 0; i < limit; i++) {
            int seat = serverSeatIndexOf(passengers.get(i), i);
            if (seat >= 0 && seat < MAX_PACKED_SEATS) {
                int shift = i * 4;
                packed = (packed & ~(0xFL << shift)) | ((long) seat << shift);
            }
        }
        Long cur = this.entityData.get(PASSENGER_SEATS);
        if (cur == null || cur.longValue() != packed) {
            this.entityData.set(PASSENGER_SEATS, packed);
            this.needsSync = true;
        }
    }

    @Override
    public void updateDataBeforeSync() {
        super.updateDataBeforeSync();
        if (!seats.isEmpty()) {
            pruneStaleSeatOccupants();
            syncPassengerSeats();
        }
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (PASSENGER_SEATS.equals(key) && level().isClientSide()) {
            for (Entity p : getPassengers()) {
                positionRider(p);
            }
        } else if (HAS_CUSTOM_AABB.equals(key) || AABB_MIN.equals(key) || AABB_MAX.equals(key)) {
            setBoundingBox(makeBoundingBox());
        }
    }

    private void clearSeatFor(int entityId) {
        for (int i = 0; i < seats.size(); i++) {
            if (seatOccupants[i] == entityId) seatOccupants[i] = EMPTY_SEAT;
        }
    }

    private void pruneStaleSeatOccupants() {
        List<Entity> passengers = getPassengers();
        for (int i = 0; i < seats.size(); i++) {
            int occ = seatOccupants[i];
            if (occ == EMPTY_SEAT) continue;
            boolean present = false;
            for (int p = 0; p < passengers.size(); p++) {
                if (passengers.get(p).getId() == occ) { present = true; break; }
            }
            if (!present) seatOccupants[i] = EMPTY_SEAT;
        }
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return !seats.isEmpty() && getPassengers().size() < seats.size();
    }

    @Override
    protected void addPassenger(Entity passenger) {
        super.addPassenger(passenger);
        if (passenger == null || seats.isEmpty()) return;
        pruneStaleSeatOccupants();
        int pid = passenger.getId();
        clearSeatFor(pid);
        if (pid == pendingSeatRiderId && pendingSeatIndex >= 0 && pendingSeatIndex < seats.size()
            && seatOccupants[pendingSeatIndex] == EMPTY_SEAT) {
            seatOccupants[pendingSeatIndex] = pid;
            syncPassengerSeats();
            return;
        }
        for (int i = 0; i < seats.size(); i++) {
            if (seatOccupants[i] == EMPTY_SEAT) {
                seatOccupants[i] = pid;
                syncPassengerSeats();
                return;
            }
        }
        syncPassengerSeats();
    }

    @Override
    protected void removePassenger(Entity passenger) {
        super.removePassenger(passenger);
        if (passenger != null) {
            clearSeatFor(passenger.getId());
            syncPassengerSeats();
        }
    }

    @Override
    protected Vec3 getPassengerAttachmentPoint(Entity passenger, EntityDimensions dimensions, float scale) {
        if (seats.isEmpty()) {
            return super.getPassengerAttachmentPoint(passenger, dimensions, scale);
        }
        int clamped = Math.clamp(seatIndexOf(passenger), 0, seats.size() - 1);
        McntDefs.EntitySeat seat = seats.get(clamped);
        return new Vec3(seat.x() * scale, seat.y() * scale, seat.z() * scale)
            .yRot(-this.getYRot() * DEG_TO_RAD);
    }
}