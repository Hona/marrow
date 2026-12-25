package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto {@code net.minecraft.world.entity.ExperienceOrb}
 * at class-load time by {@code ClassFileHooker}.
 */
public interface MarrowXpOrbAccess {
    /** Reads {@code ExperienceOrb.age}. */
    int marrow$getAge();

    /** Writes {@code ExperienceOrb.age}. */
    void marrow$setAge(int value);

    /** Reads {@code ExperienceOrb.count}. */
    int marrow$getCount();

    /** Writes {@code ExperienceOrb.count}. */
    void marrow$setCount(int value);

    /** Reads {@code ExperienceOrb.health}. */
    int marrow$getHealth();

    /** Writes {@code ExperienceOrb.health}. */
    void marrow$setHealth(int value);

    /** Invokes private {@code ExperienceOrb.setValue(int)} to update synced {@code DATA_VALUE}. */
    void marrow$setValue(int value);
}
