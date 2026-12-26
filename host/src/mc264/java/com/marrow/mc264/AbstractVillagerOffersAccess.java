package com.marrow.mc264;

import net.minecraft.world.item.trading.MerchantOffers;

/**
 * Zero-reflection accessor interface woven onto
 * {@code net.minecraft.world.entity.npc.villager.AbstractVillager} by {@code Mc264Hooks} to read
 * its protected {@code offers} field directly without invoking {@code getOffers()} (which lazily
 * allocates and populates trades). Common (safe on dedicated servers; zero client imports).
 */
public interface AbstractVillagerOffersAccess {
    /** Reads protected {@code AbstractVillager.offers}, returning {@code null} when uninitialized. */
    MerchantOffers marrow$getRawOffers();
}
