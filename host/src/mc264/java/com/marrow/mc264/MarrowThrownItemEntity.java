package com.marrow.mc264;

import com.marrow.hostcore.EntityBase;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Typed Minecraft {@code 26.4.1} {@link ThrowableItemProjectile} backing an {@code MCNT}
 * {@code MENB} {@link EntityBase#KIND_THROWN_ITEM} entity definition.
 */
public final class MarrowThrownItemEntity extends ThrowableItemProjectile {
    private final EntityBase base;
    private final int defId;

    public MarrowThrownItemEntity(
        EntityType<? extends MarrowThrownItemEntity> type,
        Level level,
        int defId,
        EntityBase base
    ) {
        // Assign before super() (JDK 25 JEP 513): Entity.<init> calls defineSynchedData -> getDefaultItem().
        this.defId = defId;
        this.base = base != null ? base : EntityBase.NONE;
        super(type, level);
    }

    public MarrowThrownItemEntity(
        EntityType<? extends MarrowThrownItemEntity> type,
        double x,
        double y,
        double z,
        Level level,
        ItemStack stack,
        int defId,
        EntityBase base
    ) {
        this.defId = defId;
        this.base = base != null ? base : EntityBase.NONE;
        super(type, x, y, z, level, stack);
    }

    /** Zero-based Marrow {@code TBL_ENTITY} definition ID. */
    public int defId() {
        return defId;
    }

    @Override
    protected Item getDefaultItem() {
        Item resolved = Mc264ThrownItem.resolveItem(base.defaultItemHash);
        return (resolved != null && resolved != Items.AIR) ? resolved : Items.SNOWBALL;
    }

    @Override
    protected double getDefaultGravity() {
        if (base.noGravity()) {
            return 0.0d;
        }
        return base.gravity > 0.0f ? (double) base.gravity : super.getDefaultGravity();
    }

    @Override
    protected void onHitEntity(EntityHitResult hit) {
        super.onHitEntity(hit);
        if (this.level() instanceof ServerLevel sl && hit != null) {
            Entity target = hit.getEntity();
            if (target != null) {
                target.hurtServer(sl, this.damageSources().thrown(this, this.getOwner()), base.hitDamage);
            }
        }
    }

    @Override
    protected void onHit(HitResult hit) {
        super.onHit(hit);
        if (this.level() instanceof ServerLevel sl) {
            if (base.breakParticleCount > 0) {
                ItemStack stack = this.getItem();
                if (stack == null || stack.isEmpty()) {
                    stack = new ItemStack(getDefaultItem());
                }
                if (!stack.isEmpty()) {
                    ItemParticleOption opt = new ItemParticleOption(
                        ParticleTypes.ITEM, ItemStackTemplate.fromNonEmptyStack(stack));
                    sl.sendParticles(opt, this.getX(), this.getY(), this.getZ(),
                        base.breakParticleCount, 0.0d, 0.0d, 0.0d, 0.08d);
                }
            }
            if (base.hitSoundHash != 0L) {
                SoundEvent sound = Mc264ThrownItem.resolveSound(base.hitSoundHash);
                if (sound != null) {
                    sl.playSound(null, this.getX(), this.getY(), this.getZ(),
                        sound, SoundSource.NEUTRAL, 1.0f, 1.0f);
                }
            }
            this.discard();
        }
    }
}
