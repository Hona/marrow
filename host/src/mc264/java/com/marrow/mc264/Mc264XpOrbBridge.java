package com.marrow.mc264;

import com.marrow.bridge.MarrowXpOrbAccess;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.enchantment.EnchantedItemInUse;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Common (dedicated-server-safe) Minecraft {@code 26.4.1} bridge for {@code HOOK_XP_ORB},
 * reflection-free {@link ExperienceOrb} accessors, overflow-safe XP/Mending batch absorption,
 * {@code ExperienceOrb.award}, and mod-scoped per-entity {@code DataComponents.CUSTOM_DATA}.
 */
public final class Mc264XpOrbBridge {
    /** Compound key inside {@code Entity}'s {@code DataComponents.CUSTOM_DATA} holding per-mod byte arrays. */
    public static final String CUSTOM_DATA_MODS_KEY = "marrow:mods";
    private static final int MENDING_PROBE_CAP = 1_000_000;
    private static final int MENDING_MAX_STALL_ITERS = 64;
    private static final int MENDING_MAX_REPAIR_STEPS_PER_ORB = 64;

    private final HostCoreRuntime runtime;
    private final byte[] eventScratch = new byte[ServerEventCodec.XP_ORB_EVENT_BYTES];
    // Pinned server-thread active orbs during HOOK_XP_ORB dispatch + synchronous drain (e.g. onTrackingStart).
    private ExperienceOrb activeOrbA;
    private ExperienceOrb activeOrbB;

    Mc264XpOrbBridge(HostCoreRuntime runtime) {
        this.runtime = runtime;
    }

    /** Returns a pinned active {@link ExperienceOrb} matching {@code mcId}, or {@code null}. */
    ExperienceOrb findActiveOrb(int mcId) {
        ExperienceOrb a = this.activeOrbA;
        if (a != null && a.getId() == mcId) {
            return a;
        }
        ExperienceOrb b = this.activeOrbB;
        if (b != null && b.getId() == mcId) {
            return b;
        }
        return null;
    }

    void reset() {
        this.activeOrbA = null;
        this.activeOrbB = null;
    }

    private static boolean hasMarrowEntityData(Entity e) {
        CustomData cd = e.get(DataComponents.CUSTOM_DATA);
        if (cd == null || cd.isEmpty()) {
            return false;
        }
        Optional<CompoundTag> mods = cd.copyTag().getCompound(CUSTOM_DATA_MODS_KEY);
        return mods.isPresent() && !mods.get().isEmpty();
    }

    private static int orbAge(ExperienceOrb orb) {
        return orb instanceof MarrowXpOrbAccess acc ? acc.marrow$getAge() : 0;
    }

    private static int orbCount(ExperienceOrb orb) {
        return orb instanceof MarrowXpOrbAccess acc ? acc.marrow$getCount() : 1;
    }

    private static int orbHealth(ExperienceOrb orb) {
        return orb instanceof MarrowXpOrbAccess acc ? acc.marrow$getHealth() : 5;
    }

    private static int removalReasonCode(Entity.RemovalReason reason) {
        if (reason == null) {
            return ServerEventCodec.REMOVAL_UNKNOWN;
        }
        return switch (reason) {
            case KILLED -> 0;
            case DISCARDED -> 1;
            case UNLOADED_TO_CHUNK -> 2;
            case UNLOADED_WITH_PLAYER -> 3;
            case CHANGED_DIMENSION -> 4;
        };
    }

    private int dispatchPinned(
        ExperienceOrb a,
        ExperienceOrb b,
        int kind,
        int removalReason,
        int flags,
        int dim,
        int playerId,
        double x,
        double y,
        double z,
        int otherVal,
        int otherCnt,
        int otherAge,
        int playerXpDelay,
        long actorId,
        boolean alwaysDrain
    ) {
        int effFlags = flags | (hasMarrowEntityData(a) ? ServerEventCodec.XP_ORB_FLAG_HAS_ENTITY_DATA : 0);
        int len = ServerEventCodec.encodeXpOrbEvent(
            eventScratch, 0,
            kind, removalReason, effFlags, dim, playerId,
            Mc264Adapter.liveEntityId(a.getId()),
            b != null ? Mc264Adapter.liveEntityId(b.getId()) : 0L,
            x, y, z,
            a.getValue(), orbCount(a), orbAge(a),
            otherVal, otherCnt, otherAge,
            playerXpDelay, orbHealth(a)
        );
        if (len != ServerEventCodec.XP_ORB_EVENT_BYTES) {
            return 0;
        }
        ExperienceOrb prevA = this.activeOrbA;
        ExperienceOrb prevB = this.activeOrbB;
        this.activeOrbA = a;
        this.activeOrbB = b;
        BlockPos pos = BlockPos.containing(x, y, z);
        try {
            int out = runtime.dispatchServerEvent(
                HostAbi.HOOK_XP_ORB, ServerEventCodec.KIND_XP_ORB, eventScratch, len, dim,
                pos.getX(), pos.getY(), pos.getZ()
            );
            if (alwaysDrain || (out & HostAbi.OUT_CANCEL_EVENT) != 0) {
                runtime.drainServerCommandsForActor(actorId);
            }
            return out;
        } finally {
            this.activeOrbA = prevA;
            this.activeOrbB = prevB;
        }
    }

    /** Head-veto (returns {@code true} on veto) on {@code ExperienceOrb.tryMergeToExisting}. */
    public static boolean onTryMergeToExisting(ServerLevel level, Vec3 pos, int value) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || level == null || pos == null || value <= 0) {
            return false;
        }
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_XP_ORB) == 0L) {
            return false;
        }
        List<ExperienceOrb> candidates = level.getEntities(
            EntityTypeTest.forClass(ExperienceOrb.class),
            AABB.ofSize(pos, 1.0, 1.0, 1.0),
            Entity::isAlive
        );
        if (candidates.isEmpty()) {
            return false;
        }
        int dim = Mc264Adapter.dimensionId(level);
        Mc264XpOrbBridge bridge = ad.xpOrbBridge();
        for (int i = 0; i < candidates.size(); i++) {
            ExperienceOrb orb = candidates.get(i);
            if (orb == null || !orb.isAlive()) {
                continue;
            }
            int out = bridge.dispatchPinned(
                orb, null,
                ServerEventCodec.XP_ORB_EV_TRY_MERGE_SPAWN,
                ServerEventCodec.REMOVAL_UNKNOWN,
                0, dim, 0,
                pos.x, pos.y, pos.z,
                value, 1, 0, 0,
                0L, true
            );
            if ((out & HostAbi.OUT_CANCEL_EVENT) != 0) {
                return true;
            }
        }
        return false;
    }

    /** Head-veto (returns {@code true} on veto) on {@code ExperienceOrb.canMerge(ExperienceOrb)}. */
    public static boolean onCanMerge(ExperienceOrb self, ExperienceOrb other) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || self == null || other == null || self.level().isClientSide()) {
            return false;
        }
        if ((ad.runtime().activeHooksMask() & HostAbi.HOOK_XP_ORB) == 0L) {
            return false;
        }
        return self != other && self.isAlive() && other.isAlive();
    }

    /** Head-veto on {@code ExperienceOrb.merge(ExperienceOrb)}. */
    public static boolean onMerge(ExperienceOrb self, ExperienceOrb other) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || self == null || other == null || self.level().isClientSide()) {
            return false;
        }
        if ((ad.runtime().activeHooksMask() & HostAbi.HOOK_XP_ORB) == 0L) {
            return false;
        }
        if (self == other || self.isRemoved() || other.isRemoved()) {
            return true;
        }
        boolean vanillaOk = !other.isRemoved()
            && ((other.getId() - self.getId()) % 40 == 0)
            && other.getValue() == self.getValue();
        int flags = vanillaOk ? ServerEventCodec.XP_ORB_FLAG_VANILLA_CAN_MERGE : 0;
        int dim = Mc264Adapter.dimensionId(self.level());
        int out = ad.xpOrbBridge().dispatchPinned(
            self, other,
            ServerEventCodec.XP_ORB_EV_MERGE,
            ServerEventCodec.REMOVAL_UNKNOWN,
            flags, dim, 0,
            self.getX(), self.getY(), self.getZ(),
            other.getValue(), orbCount(other), orbAge(other), 0,
            0L, true
        );
        if ((out & HostAbi.OUT_CANCEL_EVENT) != 0) {
            return true;
        }
        // Skip vanilla merge when we widened canMerge for a cross-value/cross-group pair and no mod claimed it.
        return !vanillaOk;
    }

    /** Head-veto on {@code ExperienceOrb.playerTouch(Player)}. */
    public static boolean onPlayerTouch(ExperienceOrb orb, Player player) {
        if (!(player instanceof ServerPlayer sp) || orb == null || orb.isRemoved()) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || (ad.runtime().activeHooksMask() & HostAbi.HOOK_XP_ORB) == 0L) {
            return false;
        }
        int flags = (sp.isAlive() ? ServerEventCodec.XP_ORB_FLAG_PLAYER_ALIVE : 0)
            | (sp.isSpectator() ? ServerEventCodec.XP_ORB_FLAG_PLAYER_SPECTATOR : 0);
        int dim = Mc264Adapter.dimensionId(orb.level());
        int out = ad.xpOrbBridge().dispatchPinned(
            orb, null,
            ServerEventCodec.XP_ORB_EV_PICKUP,
            ServerEventCodec.REMOVAL_UNKNOWN,
            flags, dim, sp.getId(),
            orb.getX(), orb.getY(), orb.getZ(),
            0, 0, 0, sp.takeXpDelay,
            Mc264Adapter.liveEntityId(sp.getId()), true
        );
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    /** Head hook on {@code ServerLevel$EntityCallbacks.onTrackingStart(Entity)}. */
    public static void onTrackingStart(Entity entity) {
        if (!(entity instanceof ExperienceOrb orb)) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || (ad.runtime().activeHooksMask() & HostAbi.HOOK_XP_ORB) == 0L) {
            return;
        }
        int dim = Mc264Adapter.dimensionId(orb.level());
        ad.xpOrbBridge().dispatchPinned(
            orb, null,
            ServerEventCodec.XP_ORB_EV_TRACK_START,
            ServerEventCodec.REMOVAL_UNKNOWN,
            0, dim, 0,
            orb.getX(), orb.getY(), orb.getZ(),
            0, 0, 0, 0,
            0L, true
        );
    }

    /** Head hook on {@code ServerLevel$EntityCallbacks.onTrackingEnd(Entity)}. */
    public static void onTrackingEnd(Entity entity) {
        if (!(entity instanceof ExperienceOrb orb)) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || (ad.runtime().activeHooksMask() & HostAbi.HOOK_XP_ORB) == 0L) {
            return;
        }
        int dim = Mc264Adapter.dimensionId(orb.level());
        ad.xpOrbBridge().dispatchPinned(
            orb, null,
            ServerEventCodec.XP_ORB_EV_TRACK_END,
            removalReasonCode(orb.getRemovalReason()),
            0, dim, 0,
            orb.getX(), orb.getY(), orb.getZ(),
            0, 0, 0, 0,
            0L, true
        );
    }

    /**
     * Grants (or deducts) raw XP points while guarding vanilla {@code Player.giveExperiencePoints}'s
     * 32-bit {@code iadd} overflow on both {@code totalExperience} and {@code score}.
     */
    public static void giveExperiencePointsSafe(ServerPlayer sp, int delta) {
        if (sp == null || delta == 0) {
            return;
        }
        int safeDelta = delta;
        if (safeDelta > 0) {
            int curTotal = Math.max(0, sp.totalExperience);
            if (curTotal > Integer.MAX_VALUE - safeDelta) {
                safeDelta = Integer.MAX_VALUE - curTotal;
            }
            if (safeDelta <= 0) {
                return;
            }
            int prevScore = sp.getScore();
            boolean scoreWouldOverflow = prevScore > 0 && prevScore > Integer.MAX_VALUE - safeDelta;
            sp.giveExperiencePoints(safeDelta);
            if (scoreWouldOverflow) {
                sp.setScore(Integer.MAX_VALUE);
            }
        } else {
            if (sp.totalExperience < 0) {
                sp.totalExperience = 0;
            }
            sp.giveExperiencePoints(safeDelta);
        }
    }

    /**
     * Grants (or deducts) whole XP levels while guarding 32-bit {@code experienceLevel + delta}
     * overflow on positive deltas and preserving vanilla's {@code experienceProgress} semantics.
     */
    public static void giveExperienceLevelsSafe(ServerPlayer sp, int delta) {
        if (sp == null || delta == 0) {
            return;
        }
        int safeDelta = delta;
        if (safeDelta > 0 && sp.experienceLevel > 0 && sp.experienceLevel > Integer.MAX_VALUE - safeDelta) {
            safeDelta = Integer.MAX_VALUE - sp.experienceLevel;
        }
        if (safeDelta != 0) {
            sp.giveExperienceLevels(safeDelta);
        }
    }

    /** Executes {@code SUB_TAKE_ENTITY}: broadcasts vanilla pickup animation before {@code discard()}. */
    boolean handleTakeEntity(MinecraftServer srv, Mc264Adapter adapter, ServerPlayer sp, byte[] payload, int offset, int length) {
        if (length != 20) {
            return false;
        }
        long rawId = PlayerOpsCodec.le64(payload, offset + 8);
        int amount = PlayerOpsCodec.le32(payload, offset + 16);
        if (amount <= 0) {
            return false;
        }
        Entity target = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (target != null && !target.isRemoved() && sp.isAlive() && !sp.isSpectator()) {
            sp.take(target, amount);
        }
        return true;
    }

    /** Executes {@code SUB_SET_XP_DELAY}: updates {@code Player.takeXpDelay}. */
    boolean handleSetXpDelay(ServerPlayer sp, byte[] payload, int offset, int length) {
        if (length != 12) {
            return false;
        }
        int ticks = PlayerOpsCodec.le32(payload, offset + 8);
        if (ticks < 0) {
            return false;
        }
        sp.takeXpDelay = ticks;
        return true;
    }

    /** Executes {@code SUB_SPAWN_XP_ORB}: spawns/merges orbs via {@code ExperienceOrb.award}. */
    boolean handleSpawnXpOrb(Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (length != 40) {
            return false;
        }
        int dim = PlayerOpsCodec.le32(payload, offset + 8);
        int amount = PlayerOpsCodec.le32(payload, offset + 12);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 16));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 24));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 32));
        if (amount <= 0 || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return false;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl != null) {
            ExperienceOrb.award(lvl, new Vec3(x, y, z), amount);
        }
        return true;
    }

    /** Saturating unsigned addition capped at {@link Long#MAX_VALUE}. */
    static long satAdd(long a, long b) {
        if (b <= 0L) {
            return a;
        }
        return a > Long.MAX_VALUE - b ? Long.MAX_VALUE : a + b;
    }

    /** Saturating product of positive {@code value} and unsigned {@code count} capped at {@link Long#MAX_VALUE}. */
    static long satMulUnsigned(int value, long unsignedCount) {
        if (value <= 0 || unsignedCount == 0L) {
            return 0L;
        }
        if (unsignedCount < 0L) {
            return Long.MAX_VALUE;
        }
        return unsignedCount > Long.MAX_VALUE / value ? Long.MAX_VALUE : unsignedCount * value;
    }

    /**
     * Executes {@code player_absorb_xp_batch}: runs {@code REPAIR_WITH_XP} (Mending) across each
     * {@code (value, count)} bucket with {@code long} math and {@code O(1)} fast-forward once no
     * damaged repairable item remains, then awards leftover + {@code directXp} once.
     */
    boolean handleAbsorbXpBatch(
        ServerPlayer sp,
        Mc264Adapter adapter,
        byte[] payload,
        int offset,
        int length
    ) {
        if (length < 20) {
            return false;
        }
        int bucketCount = PlayerOpsCodec.le32(payload, offset + 8);
        long directXpRaw = PlayerOpsCodec.le64(payload, offset + 12);
        if (bucketCount < 0 || bucketCount > ServerEventCodec.XP_ABSORB_MAX_BUCKETS
            || 20 + bucketCount * 12 != length) {
            return false;
        }
        for (int bi = 0; bi < bucketCount; bi++) {
            int at = offset + 20 + bi * 12;
            if (PlayerOpsCodec.le32(payload, at) <= 0 || PlayerOpsCodec.le64(payload, at + 4) == 0L) {
                return false;
            }
        }
        if (sp == null || !sp.isAlive() || sp.isSpectator()) {
            return true;
        }
        long toGive = directXpRaw < 0L ? Long.MAX_VALUE : directXpRaw;
        boolean mendingDone = false;
        boolean repairedAny = false;
        int stallCount = 0;
        ServerLevel level = sp.level();

        for (int bi = 0; bi < bucketCount; bi++) {
            int at = offset + 20 + bi * 12;
            int value = PlayerOpsCodec.le32(payload, at);
            long remCount = PlayerOpsCodec.le64(payload, at + 4);
            if (value <= 0 || remCount == 0L) {
                return false;
            }
            if (mendingDone) {
                toGive = satAdd(toGive, satMulUnsigned(value, remCount));
                continue;
            }
            while (remCount != 0L) {
                Optional<EnchantedItemInUse> first = EnchantmentHelper.getRandomItemWith(
                    EnchantmentEffectComponents.REPAIR_WITH_XP, sp, ItemStack::isDamaged
                );
                if (first.isEmpty()) {
                    toGive = satAdd(toGive, satMulUnsigned(value, remCount));
                    mendingDone = true;
                    break;
                }
                int rem = value;
                boolean orbProgressed = false;
                Optional<EnchantedItemInUse> pick = first;
                int steps = 0;
                while (rem > 0 && pick.isPresent() && steps < MENDING_MAX_REPAIR_STEPS_PER_ORB) {
                    steps++;
                    ItemStack stack = pick.get().itemStack();
                    int dmg = stack.getDamageValue();
                    if (dmg <= 0) {
                        break;
                    }
                    // Avoid MutableFloat f32 precision loss / f2i saturation on huge orbs.
                    int probe = Math.min(rem, Math.min(Math.max(dmg, MENDING_PROBE_CAP), 16_777_216));
                    int xpToRepair = EnchantmentHelper.modifyDurabilityToRepairFromXp(level, stack, probe);
                    int toRepair = Math.min(Math.max(0, xpToRepair), dmg);
                    if (toRepair <= 0) {
                        // Degenerate 0x custom enchantment: matches vanilla bytecode 69-99.
                        rem = 0;
                        break;
                    }
                    stack.setDamageValue(dmg - toRepair);
                    repairedAny = true;
                    orbProgressed = true;
                    long consumed = ((long) toRepair * (long) probe) / (long) xpToRepair;
                    if (consumed <= 0L && toRepair < dmg) {
                        consumed = 1L;
                    }
                    rem = (int) Math.max(0L, (long) rem - consumed);
                    if (rem > 0) {
                        pick = EnchantmentHelper.getRandomItemWith(
                            EnchantmentEffectComponents.REPAIR_WITH_XP, sp, ItemStack::isDamaged
                        );
                    }
                }
                if (rem > 0) {
                    toGive = satAdd(toGive, rem);
                }
                remCount--;
                if (!orbProgressed) {
                    stallCount++;
                    if (stallCount >= MENDING_MAX_STALL_ITERS) {
                        toGive = satAdd(toGive, satMulUnsigned(value, remCount));
                        mendingDone = true;
                        break;
                    }
                } else {
                    stallCount = 0;
                }
            }
        }

        if (repairedAny) {
            sp.inventoryMenu.broadcastChanges();
            adapter.forceRepublishServerPlayerInventory(sp, Mc264Adapter.liveEntityId(sp.getId()));
        }
        if (toGive > 0L) {
            int grant = (int) Math.min(toGive, Integer.MAX_VALUE);
            giveExperiencePointsSafe(sp, grant);
        }
        return true;
    }

    /** Handles synchronous {@code XP_ORB_GET/SET} and {@code ENTITY_DATA_GET/SET} upcalls on the server thread. */
    int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        return switch (op) {
            case PlayerOpsCodec.SYNC_OP_XP_ORB_GET -> syncXpOrbGet(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_XP_ORB_SET -> syncXpOrbSet(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_DATA_GET -> syncEntityDataGet(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_DATA_SET -> syncEntityDataSet(srv, adapter, in, inLen, out, outCap);
            default -> -1;
        };
    }

    private int syncXpOrbGet(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8 || outCap < 17) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (!(e instanceof ExperienceOrb orb)) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, orb.getValue());
        PlayerOpsCodec.putLe32(out, 5, orbCount(orb));
        PlayerOpsCodec.putLe32(out, 9, orbAge(orb));
        PlayerOpsCodec.putLe32(out, 13, orbHealth(orb));
        return 17;
    }

    private int syncXpOrbSet(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 24 || outCap < 1) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        int value = PlayerOpsCodec.le32(in, 8);
        int count = PlayerOpsCodec.le32(in, 12);
        int age = PlayerOpsCodec.le32(in, 16);
        int mask = PlayerOpsCodec.le32(in, 20);
        if (mask == 0 || (mask & ~ServerEventCodec.XP_ORB_SET_MASK) != 0) {
            out[0] = 0;
            return 1;
        }
        if (((mask & ServerEventCodec.XP_ORB_SET_VALUE) != 0 && value < 0)
            || ((mask & ServerEventCodec.XP_ORB_SET_COUNT) != 0 && count < 1)
            || ((mask & ServerEventCodec.XP_ORB_SET_AGE) != 0 && (age < 0 || age > 32767))) {
            out[0] = 0;
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (!(e instanceof ExperienceOrb orb) || !(orb instanceof MarrowXpOrbAccess acc)) {
            out[0] = 0;
            return 1;
        }
        if ((mask & ServerEventCodec.XP_ORB_SET_VALUE) != 0) {
            acc.marrow$setValue(value);
        }
        if ((mask & ServerEventCodec.XP_ORB_SET_COUNT) != 0) {
            acc.marrow$setCount(count);
        }
        if ((mask & ServerEventCodec.XP_ORB_SET_AGE) != 0) {
            acc.marrow$setAge(age);
        }
        out[0] = 1;
        return 1;
    }

    // Req: entity_id: u64 @ 0, mod_len: u16 @ 8, pad: u16 @ 10, mod_utf8 @ 12
    // Resp: status_or_total: i64 @ 0, copied: u32 @ 8, bytes[copied] @ 12
    private int syncEntityDataGet(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 12 || outCap < 12) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        int modLen = PlayerOpsCodec.le16(in, 8);
        if (modLen <= 0 || modLen > ServerEventCodec.MOD_ID_MAX_BYTES || 12 + modLen != inLen) {
            PlayerOpsCodec.putLe64(out, 0, -2L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (e == null) {
            PlayerOpsCodec.putLe64(out, 0, -2L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        String modId = new String(in, 12, modLen, StandardCharsets.UTF_8);
        CustomData cd = e.get(DataComponents.CUSTOM_DATA);
        if (cd == null || cd.isEmpty()) {
            PlayerOpsCodec.putLe64(out, 0, -1L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        Optional<CompoundTag> modsOpt = cd.copyTag().getCompound(CUSTOM_DATA_MODS_KEY);
        if (modsOpt.isEmpty()) {
            PlayerOpsCodec.putLe64(out, 0, -1L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        Optional<byte[]> blobOpt = modsOpt.get().getByteArray(modId);
        if (blobOpt.isEmpty()) {
            PlayerOpsCodec.putLe64(out, 0, -1L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        byte[] blob = blobOpt.get();
        int copied = Math.min(blob.length, outCap - 12);
        PlayerOpsCodec.putLe64(out, 0, blob.length);
        PlayerOpsCodec.putLe32(out, 8, copied);
        if (copied > 0) {
            System.arraycopy(blob, 0, out, 12, copied);
        }
        return 12 + copied;
    }

    // Req: entity_id: u64 @ 0, mod_len: u16 @ 8, pad: u16 @ 10, data_len: u32 @ 12, mod_utf8 @ 16, data @ 16+mod_len
    private int syncEntityDataSet(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 16 || outCap < 1) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        int modLen = PlayerOpsCodec.le16(in, 8);
        int dataLen = PlayerOpsCodec.le32(in, 12);
        if (modLen <= 0 || modLen > ServerEventCodec.MOD_ID_MAX_BYTES
            || dataLen < 0 || dataLen > ServerEventCodec.ENTITY_DATA_MAX_BYTES
            || 16 + modLen + dataLen != inLen) {
            out[0] = 0;
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (e == null) {
            out[0] = 0;
            return 1;
        }
        String modId = new String(in, 16, modLen, StandardCharsets.UTF_8);
        CustomData cur = e.get(DataComponents.CUSTOM_DATA);
        CompoundTag root = (cur != null && !cur.isEmpty()) ? cur.copyTag() : new CompoundTag();
        if (dataLen == 0) {
            Optional<CompoundTag> modsOpt = root.getCompound(CUSTOM_DATA_MODS_KEY);
            if (modsOpt.isPresent()) {
                CompoundTag mods = modsOpt.get();
                mods.remove(modId);
                if (mods.isEmpty()) {
                    root.remove(CUSTOM_DATA_MODS_KEY);
                } else {
                    root.put(CUSTOM_DATA_MODS_KEY, mods);
                }
                e.setComponent(DataComponents.CUSTOM_DATA, root.isEmpty() ? CustomData.EMPTY : CustomData.of(root));
            }
            out[0] = 1;
            return 1;
        }
        byte[] copy = new byte[dataLen];
        System.arraycopy(in, 16 + modLen, copy, 0, dataLen);
        CompoundTag mods = root.getCompoundOrEmpty(CUSTOM_DATA_MODS_KEY).copy();
        mods.putByteArray(modId, copy);
        root.put(CUSTOM_DATA_MODS_KEY, mods);
        e.setComponent(DataComponents.CUSTOM_DATA, CustomData.of(root));
        out[0] = 1;
        return 1;
    }
}
