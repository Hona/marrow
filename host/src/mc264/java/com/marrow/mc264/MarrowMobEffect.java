package com.marrow.mc264;

import com.marrow.hostcore.McntDefs;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * Vanilla {@link MobEffect} backing a declarative {@code MCNT} {@code TBL_EFFECT} entry.
 *
 * <p>Dispatches {@code HOOK_EFFECT_TICK} on the server thread according to
 * {@link McntDefs.EffectDef#tickInterval} (or immediately for instantaneous effects).
 */
final class MarrowMobEffect extends MobEffect {
    private final McntDefs.EffectDef def;

    MarrowMobEffect(McntDefs.EffectDef def) {
        super(toCategory(def.category), (def.colorRgba >>> 8) & 0x00FF_FFFF);
        this.def = def;
    }

    static MobEffectCategory toCategory(int category) {
        return switch (category) {
            case McntDefs.EFF_HARMFUL -> MobEffectCategory.HARMFUL;
            case McntDefs.EFF_NEUTRAL -> MobEffectCategory.NEUTRAL;
            default -> MobEffectCategory.BENEFICIAL;
        };
    }

    McntDefs.EffectDef def() {
        return def;
    }

    @Override
    public boolean isInstantaneous() {
        return def.isInstant;
    }

    @Override
    public boolean shouldApplyEffectTickThisTick(int duration, int amplifier) {
        if (def.isInstant) {
            return duration >= 1;
        }
        int interval = def.tickInterval;
        if (interval <= 0) {
            return false;
        }
        return duration % interval == 0;
    }

    @Override
    public boolean applyEffectTick(ServerLevel level, LivingEntity entity, int amplifier) {
        return !Mc264Adapter.onEffectTick(def, level, entity, amplifier);
    }

    @Override
    public void applyInstantaneousEffect(
        ServerLevel level,
        Entity source,
        Entity indirectSource,
        LivingEntity entity,
        int amplifier,
        double health
    ) {
        Mc264Adapter.onEffectTick(def, level, entity, amplifier);
    }
}