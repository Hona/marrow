package com.marrow.mc264;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Typed Minecraft {@code 26.4.1} {@link PathfinderMob} backing a Marrow-registered entity
 * definition loaded from {@code MCNT} ({@code TBL_ENTITY}).
 *
 * <p>Persists its Marrow definition index and spawn-time transient handle via {@link ValueOutput}
 * and {@link ValueInput} with zero reflection or runtime bytecode generation.
 */
public final class MarrowEntity extends PathfinderMob {
    private static final String KEY_DEF_ID = "marrow_def_id";
    private static final String KEY_TRANSIENT_ID = "marrow_transient_id";

    private int marrowDefId;
    private long marrowTransientId;

    /** Constructs a {@code MarrowEntity} with default Marrow metadata ({@code 0}). */
    public MarrowEntity(EntityType<? extends PathfinderMob> type, Level level) {
        this(type, level, 0, 0L);
    }

    /** Constructs a {@code MarrowEntity} carrying its zero-based {@code defId} and transient ID. */
    public MarrowEntity(EntityType<? extends PathfinderMob> type, Level level, int defId, long transientId) {
        super(type, level);
        this.marrowDefId = defId;
        this.marrowTransientId = transientId;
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

    @Override
    protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out);
        out.putInt(KEY_DEF_ID, marrowDefId);
        if (marrowTransientId != 0L) {
            out.putLong(KEY_TRANSIENT_ID, marrowTransientId);
        }
    }

    @Override
    protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in);
        this.marrowDefId = in.getIntOr(KEY_DEF_ID, this.marrowDefId);
        this.marrowTransientId = in.getLongOr(KEY_TRANSIENT_ID, 0L);
    }
}
