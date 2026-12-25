package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

/**
 * Typed Minecraft {@code 26.4.1} {@link PathfinderMob} backing a Marrow-registered entity
 * definition loaded from {@code MCNT} ({@code TBL_ENTITY}) and its optional {@code MSET} seat table.
 *
 * <p>Persists its Marrow definition index and spawn-time transient handle via {@link ValueOutput}
 * and {@link ValueInput} with zero reflection or runtime bytecode generation.
 */
public class MarrowEntity extends PathfinderMob implements MarrowSeatedEntity {
    private static final String KEY_DEF_ID = "marrow_def_id";
    private static final String KEY_TRANSIENT_ID = "marrow_transient_id";
    private static final String KEY_SAVED_SEATS = "marrow_saved_seats";
    private static final float DEG_TO_RAD = 0.017453292f;
    private static final int EMPTY_SEAT = -1;
    private static final int MAX_PACKED_SEATS = 16;
    private static final long SEATS_IN_PASSENGER_ORDER = 0xFEDC_BA98_7654_3210L;
    private static final EntityDataAccessor<Long> PASSENGER_SEATS =
        SynchedEntityData.defineId(MarrowEntity.class, EntityDataSerializers.LONG);

    static {
        if (McntDefs.MAX_ENTITY_SEATS > MAX_PACKED_SEATS) {
            throw new AssertionError(
                "PASSENGER_SEATS packs 4 bits per seat (max " + MAX_PACKED_SEATS
                    + "), but McntDefs.MAX_ENTITY_SEATS=" + McntDefs.MAX_ENTITY_SEATS
            );
        }
    }

    private int marrowDefId;
    private long marrowTransientId;
    private final List<McntDefs.EntitySeat> seats;
    private final boolean noSneakDismount;
    private final boolean saveable;
    private final boolean pushable;
    private final boolean weightless;
    private final boolean persistent;
    private final boolean silentDefaultSounds;
    private final boolean noDrown;
    private final boolean noFluidPush;
    private final int[] seatOccupants = new int[McntDefs.MAX_ENTITY_SEATS];
    private final HashMap<UUID, Integer> savedSeatsByUuid = new HashMap<>();
    private int pendingSeatRiderId = EMPTY_SEAT;
    private int pendingSeatIndex = EMPTY_SEAT;
    private volatile boolean pendingLoadEvent;
    private boolean loadEventFired;
    private boolean deathEventFired;
    private boolean removedEventFired;

    /** Constructs a {@code MarrowEntity} with default Marrow metadata ({@code 0}) and no seats. */
    public MarrowEntity(EntityType<? extends PathfinderMob> type, Level level) {
        this(type, level, 0, 0L, List.of(), false);
    }

    /** Constructs a {@code MarrowEntity} carrying its zero-based {@code defId} and transient ID. */
    public MarrowEntity(EntityType<? extends PathfinderMob> type, Level level, int defId, long transientId) {
        this(type, level, defId, transientId, List.of(), false);
    }

    /** Constructs a {@code MarrowEntity} with declared {@code MSET} seats and dismount policy. */
    public MarrowEntity(
        EntityType<? extends PathfinderMob> type,
        Level level,
        int defId,
        long transientId,
        List<McntDefs.EntitySeat> seats,
        boolean noSneakDismount
    ) {
        this(type, level, defId, transientId, seats, noSneakDismount, McntDefs.ENT_SAVEABLE | McntDefs.ENT_PUSHABLE);
    }

    /** Constructs a {@code MarrowEntity} with declared {@code MSET} seats, dismount policy, and {@code EntityDef.flags}. */
    public MarrowEntity(
        EntityType<? extends PathfinderMob> type,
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
        this.pushable = (flags & McntDefs.ENT_PUSHABLE) != 0;
        this.weightless = (flags & McntDefs.ENT_NO_GRAVITY) != 0;
        this.persistent = (flags & McntDefs.ENT_PERSISTENT) != 0;
        this.silentDefaultSounds = (flags & McntDefs.ENT_SILENT_DEFAULT_SOUNDS) != 0;
        this.noDrown = (flags & McntDefs.ENT_NO_DROWN) != 0;
        this.noFluidPush = (flags & McntDefs.ENT_NO_FLUID_PUSH) != 0;
        Arrays.fill(this.seatOccupants, EMPTY_SEAT);
    }

    /** Returns the zero-based Marrow {@code EntityDef} index. */
    public int marrowDefId() {
        return marrowDefId;
    }

    /** Updates the zero-based Marrow {@code EntityDef} index. */
    public void setMarrowDefId(int defId) {
        this.marrowDefId = defId;
    }

    /** Returns the runtime transient spawn handle, or {@code 0L} when spawned without one. */
    public long marrowTransientId() {
        return marrowTransientId;
    }

    /** Updates the runtime transient spawn handle. */
    public void setMarrowTransientId(long transientId) {
        this.marrowTransientId = transientId;
    }

    /** Returns the immutable declared seat offsets (empty means not rideable). */
    public List<McntDefs.EntitySeat> seats() {
        return seats;
    }

    /** Returns {@code true} when sneaking must not dismount seated players. */
    public boolean noSneakDismount() {
        return noSneakDismount;
    }

    /** Only entities whose definition sets {@code ENT_PUSHABLE} are moved by players, mobs, and minecarts. */
    @Override
    public boolean isPushable() {
        return pushable && super.isPushable();
    }

    /** Read from the definition instead of the saved entity, so a changed definition applies to old worlds. */
    @Override
    public boolean isNoGravity() {
        return weightless || super.isNoGravity();
    }

    /** Hostile {@link MarrowEntity} subclass implementing {@link Enemy} for {@link McntDefs#ENT_HOSTILE}. */
    public static final class Hostile extends MarrowEntity implements Enemy {
        public Hostile(
            EntityType<? extends PathfinderMob> type,
            Level level,
            int defId,
            long transientId,
            List<McntDefs.EntitySeat> seats,
            boolean noSneakDismount,
            int flags
        ) {
            super(type, level, defId, transientId, seats, noSneakDismount, flags);
        }

        @Override
        public SoundSource getSoundSource() {
            return SoundSource.HOSTILE;
        }
    }

    /** Creates {@link Hostile} when {@link McntDefs#ENT_HOSTILE} is set, otherwise a plain {@link MarrowEntity}. */
    public static MarrowEntity create(
        EntityType<? extends PathfinderMob> type,
        Level level,
        int defId,
        long transientId,
        List<McntDefs.EntitySeat> seats,
        boolean noSneakDismount,
        int flags
    ) {
        if ((flags & McntDefs.ENT_HOSTILE) != 0) {
            return new Hostile(type, level, defId, transientId, seats, noSneakDismount, flags);
        }
        return new MarrowEntity(type, level, defId, transientId, seats, noSneakDismount, flags);
    }

    @Override
    public boolean removeWhenFarAway(double distanceToClosestPlayer) {
        return !persistent && super.removeWhenFarAway(distanceToClosestPlayer);
    }

    @Override
    protected SoundEvent getHurtSound(DamageSource source) {
        return silentDefaultSounds ? null : super.getHurtSound(source);
    }

    @Override
    protected SoundEvent getDeathSound() {
        return silentDefaultSounds ? null : super.getDeathSound();
    }

    @Override
    public boolean canBreatheUnderwater() {
        return noDrown || super.canBreatheUnderwater();
    }

    @Override
    protected int decreaseAirSupply(int currentAir) {
        return noDrown ? currentAir : super.decreaseAirSupply(currentAir);
    }

    @Override
    public boolean isPushedByFluid() {
        return !noFluidPush && super.isPushedByFluid();
    }

    /** Returns {@code true} when this entity carries {@code ENT_SAVEABLE} and a serializable type. */
    public boolean isSaveable() {
        return saveable;
    }

    /** Returns a concise diagnostic reason after {@link #mountInSeat(Entity, int)} returns {@code false}. */
    @Override
    public String describeMountFailure(Entity rider, int seat) {
        if (rider == null) {
            return "null rider";
        }
        if (rider == this) {
            return "self-mount";
        }
        if (seats.isEmpty()) {
            return "entity declares no seats";
        }
        if (seat < 0 || seat >= seats.size()) {
            return "seat out of range";
        }
        int occ = seatOccupants[seat];
        if (occ != EMPTY_SEAT && occ != rider.getId()) {
            return "seat occupied by entity " + occ;
        }
        if (rider.isRemoved() || this.isRemoved()) {
            return "rider or vehicle removed";
        }
        if (rider.isShiftKeyDown()) {
            return "rider is sneaking";
        }
        if (!canAddPassenger(rider)) {
            return "vehicle seats full";
        }
        return "startRiding rejected (boarding cooldown, cycle, or vehicle gate)";
    }

    /**
     * Mounts {@code rider} into zero-based {@code seat}, or moves {@code rider} if already seated
     * on this entity. Rejects null, self-mount, out-of-range seats, and seats held by another rider.
     */
    public boolean mountInSeat(Entity rider, int seat) {
        if (rider == null || rider == this || seat < 0 || seat >= seats.size()) {
            return false;
        }
        pruneStaleSeatOccupants();
        int riderId = rider.getId();
        int current = seatOccupants[seat];
        if (current != EMPTY_SEAT && current != riderId) {
            return false;
        }
        if (rider.getVehicle() == this) {
            clearSeatFor(riderId);
            seatOccupants[seat] = riderId;
            UUID uuid = rider.getUUID();
            if (uuid != null) {
                savedSeatsByUuid.remove(uuid);
            }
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

    /** Returns the zero-based seat index occupied by {@code passenger}, or {@code -1} if absent. */
    public int seatIndexOf(Entity passenger) {
        if (passenger == null || seats.isEmpty()) {
            return EMPTY_SEAT;
        }
        int order = getPassengers().indexOf(passenger);
        if (level().isClientSide()) {
            if (order < 0 || order >= MAX_PACKED_SEATS || this.entityData == null) {
                return order;
            }
            Long packed = this.entityData.get(PASSENGER_SEATS);
            if (packed == null) {
                return order;
            }
            int seat = (int) ((packed.longValue() >>> (order * 4)) & 0xFL);
            return seat < seats.size() ? seat : order;
        }
        return serverSeatIndexOf(passenger, order);
    }

    private int serverSeatIndexOf(Entity passenger, int fallbackOrder) {
        int pid = passenger.getId();
        int n = seats.size();
        for (int i = 0; i < n; i++) {
            if (seatOccupants[i] == pid) {
                return i;
            }
        }
        return fallbackOrder;
    }

    private long packPassengerSeats() {
        if (seats.isEmpty()) {
            return SEATS_IN_PASSENGER_ORDER;
        }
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
        return packed;
    }

    private void syncPassengerSeats() {
        if (this.entityData == null || level().isClientSide()) {
            return;
        }
        long packed = packPassengerSeats();
        Long current = this.entityData.get(PASSENGER_SEATS);
        if (current == null || current.longValue() != packed) {
            this.entityData.set(PASSENGER_SEATS, packed);
            this.needsSync = true;
        }
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(PASSENGER_SEATS, SEATS_IN_PASSENGER_ORDER);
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
            for (Entity passenger : getPassengers()) {
                positionRider(passenger);
            }
        }
    }

    /** Returns the Minecraft entity ID occupying {@code seat}, or {@code -1} when empty/out of range. */
    @Override
    public int seatOccupantId(int seat) {
        if (seat < 0 || seat >= seats.size()) {
            return EMPTY_SEAT;
        }
        return seatOccupants[seat];
    }

    private void clearSeatFor(int entityId) {
        int n = seats.size();
        for (int i = 0; i < n; i++) {
            if (seatOccupants[i] == entityId) {
                seatOccupants[i] = EMPTY_SEAT;
            }
        }
    }

    private void pruneStaleSeatOccupants() {
        List<Entity> passengers = getPassengers();
        int n = seats.size();
        for (int i = 0; i < n; i++) {
            int occ = seatOccupants[i];
            if (occ == EMPTY_SEAT) {
                continue;
            }
            boolean present = false;
            for (int p = 0; p < passengers.size(); p++) {
                if (passengers.get(p).getId() == occ) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                seatOccupants[i] = EMPTY_SEAT;
            }
        }
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return !seats.isEmpty() && getPassengers().size() < seats.size();
    }

    @Override
    protected void addPassenger(Entity passenger) {
        super.addPassenger(passenger);
        if (passenger == null || seats.isEmpty()) {
            return;
        }
        pruneStaleSeatOccupants();
        int pid = passenger.getId();
        clearSeatFor(pid);
        UUID uuid = passenger.getUUID();
        Integer saved = uuid != null ? savedSeatsByUuid.remove(uuid) : null;
        if (pid == pendingSeatRiderId && pendingSeatIndex >= 0 && pendingSeatIndex < seats.size()
            && seatOccupants[pendingSeatIndex] == EMPTY_SEAT) {
            seatOccupants[pendingSeatIndex] = pid;
            syncPassengerSeats();
            return;
        }
        if (saved != null && saved >= 0 && saved < seats.size() && seatOccupants[saved] == EMPTY_SEAT) {
            seatOccupants[saved] = pid;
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
        int idx = seatIndexOf(passenger);
        int clamped = Math.clamp(idx, 0, seats.size() - 1);
        McntDefs.EntitySeat seat = seats.get(clamped);
        // LivingEntity.getPassengerRidingPosition adds this vector directly without rotating;
        // match EntityAttachments.transformPoint by rotating by -yRot * DEG_TO_RAD.
        return new Vec3(seat.x() * scale, seat.y() * scale, seat.z() * scale)
            .yRot(-this.getYRot() * DEG_TO_RAD);
    }

    /** Marks this entity as freshly instantiated via {@code EntitySpawnReason.LOAD} on the server. */
    void markLoadedFromSave() {
        if (!this.loadEventFired && !this.isRemoved()) {
            this.pendingLoadEvent = true;
        }
    }

    /**
     * Consumes the pending {@code ENTITY_EVENT_LOADED} flag at most once after tracking begins.
     * Returns {@code true} only for the first tracking start of a save-loaded entity.
     */
    boolean consumePendingLoadEvent() {
        if (!this.pendingLoadEvent || this.loadEventFired || this.isRemoved()) {
            return false;
        }
        this.pendingLoadEvent = false;
        this.loadEventFired = true;
        return true;
    }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        HostCoreRuntime hitRt = Mc264Adapter.beginMarrowEntityHurt();
        if (hitRt == null) {
            return super.hurtServer(level, source, amount);
        }
        try {
            float filtered = Mc264Adapter.onMarrowEntityHurt(this, level, source, amount);
            if (filtered < 0.0f) {
                return false;
            }
            return super.hurtServer(level, source, filtered);
        } finally {
            Mc264Adapter.endMarrowEntityHurt(hitRt, source);
        }
    }

    @Override
    public void die(DamageSource source) {
        boolean shouldFire = !this.deathEventFired && !this.isRemoved() && !this.dead
            && this.level() instanceof ServerLevel;
        if (shouldFire) {
            this.deathEventFired = true;
        }
        super.die(source);
        if (shouldFire && this.level() instanceof ServerLevel serverLevel) {
            Mc264Adapter.onMarrowEntityDeath(this, serverLevel, source);
        }
    }

    @Override
    public void onRemoval(RemovalReason reason) {
        super.onRemoval(reason);
        this.pendingLoadEvent = false;
        RemovalReason effective = this.getRemovalReason();
        if (effective == null) {
            effective = reason;
        }
        if (!this.removedEventFired
            && effective != null
            && effective.shouldDestroy()
            && this.level() instanceof ServerLevel serverLevel) {
            this.removedEventFired = true;
            Mc264Adapter.onMarrowEntityRemoved(this, serverLevel);
        }
    }

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (this.level().isClientSide() || player == null) {
            return super.mobInteract(player, hand);
        }
        Mc264Adapter adapter = Mc264Adapter.activeAdapter();
        if (adapter == null) {
            return super.mobInteract(player, hand);
        }
        HostCoreRuntime runtime = adapter.hostRuntime();
        long gameTime = this.level().getGameTime();
        if (hand == InteractionHand.OFF_HAND && runtime.consumeSuppressedOffhandUseOn(player.getId(), gameTime)) {
            return InteractionResult.CONSUME;
        }
        if (Mc264Adapter.onEntityInteract(this, player, hand)) {
            return Mc264EntityInspect.recordHandledEntityInteract(runtime, player, hand, gameTime);
        }
        return super.mobInteract(player, hand);
    }

    @Override
    public boolean saveAsPassenger(ValueOutput out) {
        return saveable && super.saveAsPassenger(out);
    }

    @Override
    public boolean save(ValueOutput out) {
        return saveable && super.save(out);
    }

    /**
     * Non-saveable entities return {@code false} so vanilla never saves them as a player's
     * {@code RootVehicle}, never removes them or their saveable mob passengers with
     * {@code UNLOADED_WITH_PLAYER} on disconnect, and still routes them through
     * {@code PersistentEntitySectionManager.storeChunkSections} (via inherited
     * {@link #shouldBeSaved()}) so chunk unloads evict them without leaking and
     * {@link Mc264Adapter#onStoreChunkEntities} preserves saveable mob passengers.
     * {@link #countPlayerPassengers()} stays unchanged for {@code TickRateManager}.
     */
    @Override
    public boolean hasExactlyOnePlayerPassenger() {
        return saveable && super.hasExactlyOnePlayerPassenger();
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out);
        out.putInt(KEY_DEF_ID, marrowDefId);
        if (marrowTransientId != 0L) {
            out.putLong(KEY_TRANSIENT_ID, marrowTransientId);
        }
        if (!seats.isEmpty()) {
            pruneStaleSeatOccupants();
            List<Entity> passengers = getPassengers();
            if (!passengers.isEmpty()) {
                ValueOutput.ValueOutputList list = out.childrenList(KEY_SAVED_SEATS);
                for (int i = 0; i < passengers.size(); i++) {
                    Entity p = passengers.get(i);
                    int seat = serverSeatIndexOf(p, i);
                    UUID uuid = p.getUUID();
                    if (seat >= 0 && seat < seats.size() && uuid != null) {
                        ValueOutput entry = list.addChild();
                        entry.putInt("seat", seat);
                        entry.putLong("u0", uuid.getMostSignificantBits());
                        entry.putLong("u1", uuid.getLeastSignificantBits());
                    }
                }
                if (list.isEmpty()) {
                    out.discard(KEY_SAVED_SEATS);
                }
            }
        }
    }

    @Override
    protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in);
        this.marrowDefId = in.getIntOr(KEY_DEF_ID, this.marrowDefId);
        this.marrowTransientId = in.getLongOr(KEY_TRANSIENT_ID, 0L);
        savedSeatsByUuid.clear();
        if (!seats.isEmpty()) {
            int maxEntries = seats.size();
            for (ValueInput entry : in.childrenListOrEmpty(KEY_SAVED_SEATS)) {
                if (savedSeatsByUuid.size() >= maxEntries) {
                    break;
                }
                int seat = entry.getIntOr("seat", EMPTY_SEAT);
                long u0 = entry.getLongOr("u0", 0L);
                long u1 = entry.getLongOr("u1", 0L);
                if (seat >= 0 && seat < maxEntries && (u0 != 0L || u1 != 0L)) {
                    savedSeatsByUuid.put(new UUID(u0, u1), seat);
                }
            }
        }
    }
}
