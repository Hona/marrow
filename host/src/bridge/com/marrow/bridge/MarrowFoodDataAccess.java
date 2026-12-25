package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto {@code net.minecraft.world.food.FoodData}
 * at class-load time by {@code ClassFileHooker}.
 */
public interface MarrowFoodDataAccess {
    /** Reads {@code FoodData.exhaustionLevel}. */
    float marrow$getExhaustion();

    /** Writes {@code FoodData.exhaustionLevel}. */
    void marrow$setExhaustion(float value);
}
