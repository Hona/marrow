package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntExtDir;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe bouncing, fused {@link ThrowableItemProjectile} backing
 * {@link EntityBase#KIND_FUSED_THROWN} (for example dynamite). Bounces off blocks using
 * {@code MPRJ.restitution}, spawns smoke/flame sparks, counts down {@code fuseTicks}, and fires
 * {@link CombatEntityCodec#PROJ_EV_FUSE_EXPIRED} when the fuse hits zero.
 */
public final class MarrowFusedThrownEntity extends ThrowableItemProjectile {
    private static final int DEFAULT_FUSE_TICKS = 60;

    private final int defId;
    private final long typeHash;
    private final EntityBase base;
    private final McntExtDir.ProjectileExtraDef extra;
    private int fuseTicks;
    private boolean tickHook;
    private boolean bounceRequested;

    public MarrowFusedThrownEntity(
        EntityType<? extends MarrowFusedThrownEntity> type,
        Level level,
        int defId,
        long typeHash,
        EntityBase base,
        McntExtDir.ProjectileExtraDef extra
    ) {
        this.defId = defId;
        this.typeHash = typeHash;
        EntityBase safeBase = base != null ? base : EntityBase.NONE;
        McntExtDir.ProjectileExtraDef safeExtra = extra != null ? extra : McntExtDir.ProjectileExtraDef.DEFAULT;
        this.base = safeBase;
        this.extra = safeExtra;
        this.fuseTicks = safeExtra.fuseTicks() > 0 ? safeExtra.fuseTicks() : DEFAULT_FUSE_TICKS;
        this.tickHook = safeBase.tickHook();
        super(type, level);
    }

    public MarrowFusedThrownEntity(
        EntityType<? extends MarrowFusedThrownEntity> type,
        double x,
        double y,
        double z,
        Level level,
        ItemStack stack,
        int defId,
        long typeHash,
        EntityBase base,
        McntExtDir.ProjectileExtraDef extra
    ) {
        this.defId = defId;
        this.typeHash = typeHash;
        EntityBase safeBase = base != null ? base : EntityBase.NONE;
        McntExtDir.ProjectileExtraDef safeExtra = extra != null ? extra : McntExtDir.ProjectileExtraDef.DEFAULT;
        this.base = safeBase;
        this.extra = safeExtra;
        this.fuseTicks = safeExtra.fuseTicks() > 0 ? safeExtra.fuseTicks() : DEFAULT_FUSE_TICKS;
        this.tickHook = safeBase.tickHook();
        super(type, x, y, z, level, stack);
    }

    public int defId() { return defId; }
    public long typeHash() { return typeHash; }
    public void setFuseTicks(int ticks) { if (ticks > 0) this.fuseTicks = ticks; }
    public int fuseTicks() { return fuseTicks; }
    public void setTickHook(boolean on) { this.tickHook = on; }
    public void requestBounce() { this.bounceRequested = true; }

    @Override
    protected Item getDefaultItem() {
        Item it = Mc264ThrownItem.resolveItem(base.defaultItemHash);
        return (it != null && it != Items.AIR) ? it : Items.TNT;
    }

    @Override
    protected double getDefaultGravity() {
        if (base.noGravity()) return 0.0d;
        return base.gravity > 0.0f ? (double) base.gravity : super.getDefaultGravity();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.isRemoved()) return;
        if (this.level().isClientSide()) {
            this.level().addParticle(ParticleTypes.SMOKE, this.getX(), this.getY() + 0.2d, this.getZ(), 0.0d, 0.02d, 0.0d);
            if ((this.tickCount & 1) == 0) {
                this.level().addParticle(ParticleTypes.FLAME, this.getX(), this.getY() + 0.2d, this.getZ(), 0.0d, 0.01d, 0.0d);
            }
            return;
        }
        if (!(this.level() instanceof ServerLevel sl)) return;
        if (this.tickHook) {
            Mc264Projectiles.dispatchFusedEvent(
                this, sl, CombatEntityCodec.PROJ_EV_TICK, 255, null,
                this.position(), 0, 0, 0, 0, base.hitDamage);
            if (this.isRemoved()) return;
        }
        this.fuseTicks--;
        if (this.fuseTicks <= 0) {
            Mc264Projectiles.dispatchFusedEvent(
                this, sl, CombatEntityCodec.PROJ_EV_FUSE_EXPIRED, 255, null,
                this.position(), 0, 0, 0, 0, base.hitDamage);
            if (!this.isRemoved()) {
                this.discard();
            }
        }
    }

    @Override
    protected void onHitEntity(EntityHitResult hit) {
        if (hit == null || hit.getEntity() == null) return;
        Entity target = hit.getEntity();
        if (this.level() instanceof ServerLevel sl) {
            HostCoreRuntime.ProjectileEventResult res = Mc264Projectiles.dispatchFusedEvent(
                this, sl, CombatEntityCodec.PROJ_EV_HIT_ENTITY, 255, target,
                hit.getLocation(), 0, 0, 0, 0, base.hitDamage);
            if (res.cancelled() || this.isRemoved()) return;
            if (res.outDamage() > 0.0f) {
                target.hurtServer(sl, this.damageSources().thrown(this, this.getOwner()), res.outDamage());
            }
            this.setDeltaMovement(this.getDeltaMovement().scale(-0.2d));
            this.needsSync = true;
        }
    }

    @Override
    protected void onHitBlock(BlockHitResult hit) {
        if (hit == null) return;
        Direction dir = hit.getDirection();
        float rest = extra.restitution() > 0.0f ? extra.restitution() : 0.45f;
        if (this.level() instanceof ServerLevel sl) {
            this.bounceRequested = false;
            var bp = hit.getBlockPos();
            int sid = Block.getId(sl.getBlockState(bp));
            HostCoreRuntime.ProjectileEventResult res = Mc264Projectiles.dispatchFusedEvent(
                this, sl, CombatEntityCodec.PROJ_EV_HIT_BLOCK, dir.get3DDataValue(), null,
                hit.getLocation(), bp.getX(), bp.getY(), bp.getZ(), sid, base.hitDamage);
            if (this.isRemoved() || (res.cancelled() && !this.bounceRequested)) return;
            if (base.hitSoundHash != 0L && this.getDeltaMovement().lengthSqr() > 0.02d) {
                SoundEvent se = Mc264ThrownItem.resolveSound(base.hitSoundHash);
                if (se != null) {
                    sl.playSound(null, this.getX(), this.getY(), this.getZ(), se, SoundSource.NEUTRAL, 0.5f, 1.0f);
                }
            }
        }
        Vec3 bounced = Mc264Projectiles.reflectVelocity(this.getDeltaMovement(), dir, rest);
        if (dir == Direction.UP && Math.abs(bounced.y) < 0.06d) {
            bounced = new Vec3(bounced.x * 0.7d, 0.0d, bounced.z * 0.7d);
            this.setOnGround(true);
        }
        Vec3 loc = hit.getLocation();
        this.setPos(
            loc.x + dir.getStepX() * 0.02d,
            loc.y + dir.getStepY() * 0.02d,
            loc.z + dir.getStepZ() * 0.02d);
        this.setDeltaMovement(bounced);
        this.needsSync = true;
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out);
        out.putInt("marrow_fuse", this.fuseTicks);
        out.putBoolean("marrow_tick_hook", this.tickHook);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in);
        this.fuseTicks = Math.max(1, in.getIntOr("marrow_fuse", this.fuseTicks));
        this.tickHook = in.getBooleanOr("marrow_tick_hook", base.tickHook());
    }
}
