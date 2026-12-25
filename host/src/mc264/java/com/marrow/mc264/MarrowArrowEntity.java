package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntExtDir;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.ItemSupplier;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe {@link AbstractArrow} backing {@link EntityBase#KIND_ARROW} and
 * {@link EntityBase#KIND_THROWN_WEAPON} entities. Supports {@code potion_contents} tint/particles
 * and post-hurt effects, synced display {@link ItemStack}, custom water inertia, pierce level,
 * bounce, Loyalty-style return steering, {@link ItemEntity} carrying, custom {@link DamageType},
 * per-projectile armor-pierce fraction, and {@code .ProjectileEvent} callbacks.
 */
public final class MarrowArrowEntity extends AbstractArrow implements ItemSupplier {
    private static final int NO_EFFECT_COLOR = -1;
    private static final EntityDataAccessor<Integer> DATA_EFFECT_COLOR =
        SynchedEntityData.defineId(MarrowArrowEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<ItemStack> DATA_DISPLAY_ITEM =
        SynchedEntityData.defineId(MarrowArrowEntity.class, EntityDataSerializers.ITEM_STACK);
    private static final EntityDataAccessor<Boolean> DATA_RETURNING =
        SynchedEntityData.defineId(MarrowArrowEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<String> DATA_TEXTURE =
        SynchedEntityData.defineId(MarrowArrowEntity.class, EntityDataSerializers.STRING);

    private static final MethodHandle SET_PIERCE_LEVEL = initSetPierceLevel();

    private final int defId;
    private final long typeHash;
    private final EntityBase base;
    private final McntExtDir.ProjectileExtraDef extra;

    private float trackedBaseDamage;
    private float waterInertia;
    private float armorPiercePct;
    private long damageTypeHash;
    private int loyaltyLevel;
    private boolean tickHook;
    private boolean dealtDamage;
    private boolean returnedFired;
    private boolean bounceRequested;

    private static MethodHandle initSetPierceLevel() {
        try {
            MethodHandles.Lookup l = MethodHandles.privateLookupIn(AbstractArrow.class, MethodHandles.lookup());
            return l.findVirtual(AbstractArrow.class, "setPierceLevel", MethodType.methodType(void.class, byte.class));
        } catch (ReflectiveOperationException ex) {
            return null;
        }
    }

    public MarrowArrowEntity(
        EntityType<? extends MarrowArrowEntity> type,
        Level level,
        int defId,
        long typeHash,
        EntityBase base,
        McntExtDir.ProjectileExtraDef extra
    ) {
        this.defId = defId;
        this.typeHash = typeHash;
        this.base = base != null ? base : EntityBase.NONE;
        this.extra = extra != null ? extra : McntExtDir.ProjectileExtraDef.DEFAULT;
        super(type, level);
        initDefaults();
    }

    public MarrowArrowEntity(
        EntityType<? extends MarrowArrowEntity> type,
        double x,
        double y,
        double z,
        Level level,
        ItemStack pickupStack,
        ItemStack firedFromWeapon,
        int defId,
        long typeHash,
        EntityBase base,
        McntExtDir.ProjectileExtraDef extra
    ) {
        this.defId = defId;
        this.typeHash = typeHash;
        EntityBase safeBase = base != null ? base : EntityBase.NONE;
        this.base = safeBase;
        this.extra = extra != null ? extra : McntExtDir.ProjectileExtraDef.DEFAULT;
        ItemStack safePickup = (pickupStack != null && !pickupStack.isEmpty())
            ? pickupStack.copyWithCount(1)
            : fallbackPickup(safeBase);
        super(type, x, y, z, level, safePickup, firedFromWeapon);
        initDefaults();
        syncFromPickupStack(safePickup);
    }

    private static ItemStack fallbackPickup(EntityBase b) {
        Item it = Mc264ThrownItem.resolveItem(b.defaultItemHash);
        return new ItemStack((it != null && it != Items.AIR) ? it : Items.ARROW);
    }

    private void initDefaults() {
        this.trackedBaseDamage = base.hitDamage > 0.0f ? base.hitDamage : 2.0f;
        super.setBaseDamage(this.trackedBaseDamage);
        this.waterInertia = extra.waterInertia();
        this.damageTypeHash = extra.damageTypeHash();
        this.tickHook = base.tickHook();
        if (base.noGravity()) {
            this.setNoGravity(true);
        }
        if (base.hitSoundHash != 0L) {
            SoundEvent se = Mc264ThrownItem.resolveSound(base.hitSoundHash);
            if (se != null) this.setSoundEvent(se);
        }
        if (!extra.texture().isEmpty()) {
            this.entityData.set(DATA_TEXTURE, extra.texture());
        }
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_EFFECT_COLOR, Integer.valueOf(NO_EFFECT_COLOR));
        builder.define(DATA_DISPLAY_ITEM, fallbackPickup(this.base));
        builder.define(DATA_RETURNING, Boolean.FALSE);
        builder.define(DATA_TEXTURE, this.extra.texture());
    }

    public int defId() { return defId; }
    public long typeHash() { return typeHash; }
    public EntityBase entityBase() { return base; }
    public McntExtDir.ProjectileExtraDef projExtra() { return extra; }
    public float armorPiercePct() { return armorPiercePct; }
    public void setArmorPiercePct(float pct) { this.armorPiercePct = Float.isFinite(pct) ? Math.clamp(pct, 0.0f, 1.0f) : 0.0f; }
    public void setWaterInertia(float wi) { this.waterInertia = (Float.isFinite(wi) && wi > 0.0f) ? Math.min(1.0f, wi) : this.waterInertia; }
    public void setDamageTypeHash(long h) { this.damageTypeHash = h; }
    public void setLoyaltyLevel(int lvl) { this.loyaltyLevel = Math.clamp(lvl, 0, 10); }
    public void setTickHook(boolean on) { this.tickHook = on; }
    public boolean isReturning() { return Boolean.TRUE.equals(this.entityData.get(DATA_RETURNING)); }
    public void setReturning(boolean on) {
        this.entityData.set(DATA_RETURNING, Boolean.valueOf(on));
        if (on) {
            this.returnedFired = false;
            this.setInGround(false);
        }
    }
    public String syncedTexture() { return this.entityData.get(DATA_TEXTURE); }
    public int effectColor() { return this.entityData.get(DATA_EFFECT_COLOR).intValue(); }
    public boolean isInGroundPublic() { return this.isInGround(); }
    public void setInGroundPublic(boolean v) { this.setInGround(v); }
    public void requestBounce() { this.bounceRequested = true; }

    public void setPierceLevelSafe(byte lvl) {
        if (SET_PIERCE_LEVEL == null || lvl < 0) return;
        try {
            SET_PIERCE_LEVEL.invokeExact((AbstractArrow) this, lvl);
        } catch (Throwable ignored) {
            // Leave default pierce level if inaccessible.
        }
    }

    /** Returns the tracked base damage before any per-hit override. */
    double trackedBaseDamage() {
        return this.trackedBaseDamage;
    }

    @Override
    public void setBaseDamage(double dmg) {
        if (Double.isFinite(dmg) && dmg >= 0.0d) {
            this.trackedBaseDamage = (float) dmg;
            super.setBaseDamage(dmg);
        }
    }

    @Override
    protected void setPickupItemStack(ItemStack stack) {
        super.setPickupItemStack(stack);
        syncFromPickupStack(stack);
    }

    private void syncFromPickupStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        this.entityData.set(DATA_DISPLAY_ITEM, stack.copyWithCount(1));
        PotionContents pc = stack.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY);
        if (pc.equals(PotionContents.EMPTY)) {
            this.entityData.set(DATA_EFFECT_COLOR, Integer.valueOf(NO_EFFECT_COLOR));
        } else {
            this.entityData.set(DATA_EFFECT_COLOR, Integer.valueOf(pc.getColor()));
        }
    }

    @Override
    public ItemStack getItem() {
        ItemStack st = this.entityData.get(DATA_DISPLAY_ITEM);
        return (st != null && !st.isEmpty()) ? st : fallbackPickup(this.base);
    }

    @Override
    protected ItemStack getDefaultPickupItem() {
        return fallbackPickup(this.base);
    }

    @Override
    protected double getDefaultGravity() {
        if (base.noGravity()) return 0.0d;
        return base.gravity > 0.0f ? (double) base.gravity : super.getDefaultGravity();
    }

    @Override
    protected float getWaterInertia() {
        return waterInertia > 0.0f ? waterInertia : super.getWaterInertia();
    }

    @Override
    protected void tickDespawn() {
        if (!base.noDespawn()) {
            super.tickDespawn();
        }
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return passenger instanceof ItemEntity && this.getPassengers().size() < 16;
    }

    @Override
    public void tick() {
        if (this.inGroundTime > 4) {
            this.dealtDamage = true;
        }
        Entity owner = this.getOwner();
        boolean returning = isReturning();
        if (!returning && this.loyaltyLevel > 0 && (this.dealtDamage || this.isNoPhysics()) && owner != null) {
            if (isAcceptableReturnOwner(owner)) {
                setReturning(true);
                returning = true;
            }
        }
        if (returning && owner != null) {
            if (!isAcceptableReturnOwner(owner)) {
                if (this.level() instanceof ServerLevel sl && this.pickup == Pickup.ALLOWED) {
                    this.spawnAtLocation(sl, this.getPickupItem(), 0.1f);
                }
                this.discard();
                return;
            }
            this.setNoPhysics(true);
            Vec3 toOwner = owner.getEyePosition().subtract(this.position());
            int lvl = Math.max(1, this.loyaltyLevel);
            this.setPosRaw(this.getX(), this.getY() + toOwner.y * 0.015d * lvl, this.getZ());
            double accel = 0.05d * lvl;
            this.setDeltaMovement(this.getDeltaMovement().scale(0.95d).add(toOwner.normalize().scale(accel)));
            if (!this.returnedFired && this.level() instanceof ServerLevel sl && toOwner.lengthSqr() <= 1.5d) {
                this.returnedFired = true;
                this.ejectPassengers();
                Mc264Projectiles.dispatchArrowEvent(
                    this, sl, CombatEntityCodec.PROJ_EV_RETURNED, 255, owner,
                    this.position(), 0, 0, 0, 0, 0.0f);
                if (this.isRemoved()) return;
            }
        }

        super.tick();

        if (this.level().isClientSide()) {
            int color = effectColor();
            if (color != NO_EFFECT_COLOR && !this.isInGround()) {
                this.level().addParticle(
                    ColorParticleOption.create(ParticleTypes.ENTITY_EFFECT, color),
                    this.getRandomX(0.5d), this.getRandomY(), this.getRandomZ(0.5d),
                    0.0d, 0.0d, 0.0d);
            }
        } else if (this.tickHook && !this.isRemoved() && this.level() instanceof ServerLevel sl) {
            Mc264Projectiles.dispatchArrowEvent(
                this, sl, CombatEntityCodec.PROJ_EV_TICK, 255, null,
                this.position(), 0, 0, 0, 0, this.trackedBaseDamage);
        }
    }

    private static boolean isAcceptableReturnOwner(Entity owner) {
        return owner.isAlive() && (!(owner instanceof ServerPlayer sp) || !sp.isSpectator());
    }

    @Override
    protected void onHitEntity(EntityHitResult hit) {
        if (hit == null || hit.getEntity() == null) return;
        Entity target = hit.getEntity();
        if (this.level() instanceof ServerLevel sl) {
            float origDmg = this.trackedBaseDamage;
            HostCoreRuntime.ProjectileEventResult res = Mc264Projectiles.dispatchArrowEvent(
                this, sl, CombatEntityCodec.PROJ_EV_HIT_ENTITY, 255, target,
                hit.getLocation(), 0, 0, 0, 0, origDmg);
            if (res.cancelled() || this.isRemoved()) {
                return;
            }
            float effDmg = res.outDamage();
            this.dealtDamage = true;
            if (this.damageTypeHash != 0L) {
                Holder<DamageType> dt = Mc264Projectiles.resolveDamageType(sl.getServer(), this.damageTypeHash);
                if (dt != null) {
                    Entity owner = this.getOwner();
                    DamageSource src = new DamageSource(dt, this, owner != null ? owner : this);
                    if (this.isOnFire()) {
                        target.igniteForSeconds(5.0f);
                    }
                    if (target.hurtServer(sl, src, effDmg)) {
                        if (target instanceof LivingEntity le) {
                            this.doKnockback(le, src);
                            this.doPostHurtEffects(le);
                        }
                        if (this.getPierceLevel() <= 0 && !base.isThrownWeapon()) {
                            this.discard();
                        } else if (base.isThrownWeapon() && this.getPierceLevel() <= 0) {
                            this.setDeltaMovement(this.getDeltaMovement().multiply(-0.01d, -0.1d, -0.01d));
                        }
                    } else {
                        this.setDeltaMovement(this.getDeltaMovement().scale(-0.1d));
                        this.setYRot(this.getYRot() + 180.0f);
                    }
                    return;
                }
            }
            if (effDmg != origDmg) {
                super.setBaseDamage(effDmg);
            }
            try {
                super.onHitEntity(hit);
            } finally {
                if (effDmg != origDmg) {
                    super.setBaseDamage(origDmg);
                }
            }
            return;
        }
        super.onHitEntity(hit);
    }

    @Override
    protected void onHitBlock(BlockHitResult hit) {
        if (hit == null) return;
        if (this.level() instanceof ServerLevel sl) {
            this.bounceRequested = false;
            var bp = hit.getBlockPos();
            int sid = net.minecraft.world.level.block.Block.getId(sl.getBlockState(bp));
            Direction dir = hit.getDirection();
            HostCoreRuntime.ProjectileEventResult res = Mc264Projectiles.dispatchArrowEvent(
                this, sl, CombatEntityCodec.PROJ_EV_HIT_BLOCK, dir.get3DDataValue(), null,
                hit.getLocation(), bp.getX(), bp.getY(), bp.getZ(), sid, this.trackedBaseDamage);
            if (this.isRemoved()) return;
            if (this.bounceRequested || (base.bounce() && !res.cancelled())) {
                this.bounceRequested = false;
                float rest = extra.restitution() > 0.0f ? extra.restitution() : 0.5f;
                this.setDeltaMovement(Mc264Projectiles.reflectVelocity(this.getDeltaMovement(), dir, rest));
                this.needsSync = true;
                return;
            }
            if (res.cancelled()) {
                return;
            }
        }
        super.onHitBlock(hit);
    }

    @Override
    protected void doPostHurtEffects(LivingEntity target) {
        super.doPostHurtEffects(target);
        ItemStack origin = this.getPickupItemStackOrigin();
        if (origin != null && !origin.isEmpty()) {
            PotionContents pc = origin.getOrDefault(DataComponents.POTION_CONTENTS, PotionContents.EMPTY);
            if (pc.hasEffects()) {
                float scale = origin.getOrDefault(DataComponents.POTION_DURATION_SCALE, Float.valueOf(1.0f)).floatValue();
                Entity src = this.getEffectSource();
                pc.forEachEffect(inst -> target.addEffect(inst, src), scale);
            }
        }
        if (this.level() instanceof ServerLevel sl) {
            Mc264Projectiles.dispatchArrowEvent(
                this, sl, CombatEntityCodec.PROJ_EV_POST_HURT, 255, target,
                target.position(), 0, 0, 0, 0, this.trackedBaseDamage);
        }
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput out) {
        super.addAdditionalSaveData(out);
        out.putFloat("marrow_base_dmg", this.trackedBaseDamage);
        out.putFloat("marrow_water_inertia", this.waterInertia);
        out.putFloat("marrow_armor_pierce", this.armorPiercePct);
        out.putLong("marrow_dt_hash", this.damageTypeHash);
        out.putInt("marrow_loyalty", this.loyaltyLevel);
        out.putBoolean("marrow_returning", isReturning());
        out.putBoolean("marrow_dealt_dmg", this.dealtDamage);
        out.putBoolean("marrow_tick_hook", this.tickHook);
        String tex = syncedTexture();
        if (tex != null && !tex.isEmpty()) out.putString("marrow_tex", tex);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput in) {
        super.readAdditionalSaveData(in);
        this.trackedBaseDamage = in.getFloatOr("marrow_base_dmg", this.trackedBaseDamage);
        this.waterInertia = in.getFloatOr("marrow_water_inertia", this.waterInertia);
        this.armorPiercePct = Math.clamp(in.getFloatOr("marrow_armor_pierce", 0.0f), 0.0f, 1.0f);
        this.damageTypeHash = in.getLongOr("marrow_dt_hash", this.damageTypeHash);
        this.loyaltyLevel = Math.clamp(in.getIntOr("marrow_loyalty", 0), 0, 10);
        this.entityData.set(DATA_RETURNING, Boolean.valueOf(in.getBooleanOr("marrow_returning", false)));
        this.dealtDamage = in.getBooleanOr("marrow_dealt_dmg", false);
        this.tickHook = in.getBooleanOr("marrow_tick_hook", base.tickHook());
        String tex = in.getStringOr("marrow_tex", this.extra.texture());
        this.entityData.set(DATA_TEXTURE, tex);
        syncFromPickupStack(this.getPickupItemStackOrigin());
    }
}
