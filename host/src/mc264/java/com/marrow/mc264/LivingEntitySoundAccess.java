package com.marrow.mc264;

import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.damagesource.DamageSource;

/**
 * Zero-reflection accessor interface woven onto {@code net.minecraft.world.entity.LivingEntity}
 * by {@code Mc264Hooks} to invoke protected {@code getHurtSound(DamageSource)} and
 * {@code getDeathSound()} polymorphically. Common (safe on dedicated servers).
 */
public interface LivingEntitySoundAccess {
    /** Invokes {@code LivingEntity.getHurtSound(DamageSource)} (virtual dispatch to subclasses). */
    SoundEvent marrow$getHurtSound(DamageSource source);

    /** Invokes {@code LivingEntity.getDeathSound()} (virtual dispatch to subclasses). */
    SoundEvent marrow$getDeathSound();
}