package com.marrow.mc264;

import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.server.level.ServerPlayer;

/**
 * Exact 64-bit integer Minecraft experience math for {@code CMD_PLAYER_XP}.
 *
 * <p>Replaces vanilla {@code Player.giveExperiencePoints}'s {@code float} accumulation loop, which
 * lands 45 of 101 exact levels in {@code 0..=100} on {@code L - 1} (for example {@code 550} XP
 * landing on level {@code 19} instead of {@code 20}), duplicates XP above {@code 2^24}, and
 * depends on {@code Player.totalExperience} (which vanilla enchanting and negative
 * {@code giveExperienceLevels} never decrement).
 */
final class Mc264XpOps {
    /** Highest level whose cumulative XP fits in a signed 32-bit integer ({@code 2_147_407_943}). */
    static final int MAX_I32_XP_LEVEL = 21_863;
    private static final long MAX_SAFE_FORMULA_LEVEL = 1_000_000_000L;

    private Mc264XpOps() {}

    /** Exact XP needed to advance from {@code level} to {@code level + 1}, matching {@code Player.getXpNeededForNextLevel}. */
    static long xpNeededForNextLevel(int level) {
        long l = Math.max(0L, (long) level);
        if (l >= 31L) {
            return 9L * l - 158L;
        }
        if (l >= 16L) {
            return 5L * l - 38L;
        }
        return 2L * l + 7L;
    }

    /** Exact cumulative XP required to reach {@code level} at {@code 0.0f} progress. */
    static long xpForLevel(int level) {
        if (level <= 0) {
            return 0L;
        }
        long l = level;
        if (l <= 16L) {
            return l * l + 6L * l;
        }
        if (l <= 31L) {
            return (5L * l * l - 81L * l + 720L) / 2L;
        }
        if (l > MAX_SAFE_FORMULA_LEVEL) {
            return Long.MAX_VALUE / 4L;
        }
        return (9L * l * l - 325L * l + 4440L) / 2L;
    }

    /** Reconstructs exact total XP from {@code (level, progress)} without trusting drifting {@code totalExperience}. */
    static long totalXpFromLevelAndProgress(int level, float progress) {
        int safeLevel = Math.max(0, level);
        long base = xpForLevel(safeLevel);
        if (safeLevel > MAX_SAFE_FORMULA_LEVEL) {
            return base;
        }
        float clamped = Float.isFinite(progress) ? Math.clamp(progress, 0.0f, 1.0f) : 0.0f;
        long need = xpNeededForNextLevel(safeLevel);
        long rem = Math.round((double) clamped * (double) need);
        return base + Math.clamp(rem, 0L, need);
    }

    /** Computes the exact level in {@code 0..=21863} for {@code totalXp} in {@code O(log L)} steps. */
    static int levelForTotalXp(int totalXp) {
        if (totalXp <= 0) {
            return 0;
        }
        long target = totalXp;
        int lo = 0;
        int hi = MAX_I32_XP_LEVEL;
        while (lo < hi) {
            int mid = lo + (hi - lo + 1) / 2;
            if (xpForLevel(mid) <= target) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    /** Computes {@code clamp(cur + delta, 0, Integer.MAX_VALUE)} from {@code (level, progress)}. */
    static int computeNextTotalXp(int level, float progress, int delta) {
        long cur = totalXpFromLevelAndProgress(level, progress);
        return (int) Math.clamp(cur + (long) delta, 0L, (long) Integer.MAX_VALUE);
    }

    /**
     * Returns the first multiple of 5 strictly above {@code max(0, oldLevel)} and at most
     * {@code newLevel}, or {@code 0} when no vanilla {@code PLAYER_LEVELUP} milestone was crossed.
     */
    static int firstLevelUpSoundMilestone(int oldLevel, int newLevel) {
        int base = Math.max(0, oldLevel);
        if (newLevel <= base) {
            return 0;
        }
        long nextMult5 = ((long) (base / 5) + 1L) * 5L;
        return nextMult5 <= (long) newLevel ? (int) nextMult5 : 0;
    }

    /** Computes an overflow-safe {@code Player.increaseScore} delta matching the actual XP change. */
    static int computeClampedScoreDelta(int currentScore, long curXp, int nextXp) {
        long applied = (long) nextXp - Math.clamp(curXp, 0L, (long) Integer.MAX_VALUE);
        long nextScore = Math.clamp((long) currentScore + applied, (long) Integer.MIN_VALUE, (long) Integer.MAX_VALUE);
        return (int) (nextScore - (long) currentScore);
    }

    /**
     * Applies a signed raw-XP delta to {@code sp} using exact integer level/remainder math,
     * preserving overflow-clamped {@code increaseScore} and sending an experience packet when
     * level, progress, or {@code totalExperience} changed.
     *
     * @return the resulting clamped total XP in {@code 0..=Integer.MAX_VALUE}
     */
    static int applyAddExperiencePoints(ServerPlayer sp, int delta) {
        if (sp == null) {
            return 0;
        }
        long cur = totalXpFromLevelAndProgress(sp.experienceLevel, sp.experienceProgress);
        if (delta == 0) {
            return (int) Math.clamp(cur, 0L, (long) Integer.MAX_VALUE);
        }
        int next = (int) Math.clamp(cur + (long) delta, 0L, (long) Integer.MAX_VALUE);
        int lvl = levelForTotalXp(next);
        int rem = next - (int) xpForLevel(lvl);
        int oldLvl = sp.experienceLevel;
        float oldProg = sp.experienceProgress;
        int oldTotal = sp.totalExperience;

        int scoreDelta = computeClampedScoreDelta(sp.getScore(), cur, next);
        // Preserve the death-screen Score when a death hook clears a dying player's XP.
        if (scoreDelta != 0 && !(scoreDelta < 0 && sp.isDeadOrDying())) {
            sp.increaseScore(scoreDelta);
        }
        int milestone = firstLevelUpSoundMilestone(oldLvl, lvl);
        if (milestone > 0) {
            // Step through the first crossed multiple of 5 via vanilla giveExperienceLevels so
            // SoundEvents.PLAYER_LEVELUP and Player.lastLevelUpTime match vanilla without reflection.
            int baseLvl = Math.max(0, oldLvl);
            if (oldLvl < 0) {
                sp.setExperienceLevels(0);
            }
            sp.giveExperienceLevels(milestone - baseLvl);
        }
        sp.setExperienceLevels(lvl);
        sp.setExperiencePoints(rem);
        sp.totalExperience = next;
        if (sp.connection != null
            && (oldTotal != next || oldLvl != sp.experienceLevel || Float.compare(oldProg, sp.experienceProgress) != 0)) {
            sp.connection.send(new ClientboundSetExperiencePacket(
                sp.experienceProgress, sp.totalExperience, sp.experienceLevel));
        }
        return next;
    }
}
