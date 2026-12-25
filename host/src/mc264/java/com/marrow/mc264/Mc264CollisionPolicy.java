package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Dedicated-server-safe per-entity selective block collision policies, per-position blast-resistance
 * overrides (including Wither, Ender Dragon, and dangerous Wither skull immunity), and
 * {@code marrow:block_sync} ({@code MBS1}) S2C synchronization for remote clients.
 *
 * <p>Collision evaluation runs in pure Java on both server and client with zero FFM crossings and a
 * single {@code volatile int} fast-path when unused. Static initialization avoids touching Minecraft
 * {@code <clinit>} so codec/table unit tests run on compile-only classpaths.
 */
public final class Mc264CollisionPolicy {
    private static final int MBS1_HEADER_BYTES = 8;
    private static final int MBS1_IMITATE_REC_BYTES = 28;
    private static final int MBS1_SYNC_CHUNK = 1024;
    private static final int MAX_REMOTE_POLICIES = 16_384;

    /** Lazy holder so {@code Shapes.<clinit>} is only touched on actual collision queries. */
    private static final class ShapeHolder {
        static final VoxelShape INSET = Shapes.box(0.002, 0.002, 0.002, 0.998, 0.998, 0.998);
    }

    /** One ordered 24-byte collision rule. */
    public record Rule(int matchKind, boolean solid, long keyHi, long keyLo) {}

    /** One mod-slot-scoped collision policy. */
    public record Policy(int ownerSlot, int policyId, int flags, Rule[] rules) {
        public boolean defaultSolid() {
            return (flags & HostCallCodec.COLL_POLICY_DEFAULT_SOLID) != 0;
        }
        public boolean insetContact() {
            return (flags & HostCallCodec.COLL_POLICY_INSET_CONTACT) != 0;
        }
    }

    record PolicyKey(int ownerSlot, int policyId) {}
    record DimPos(int dim, long posLong) {}
    record BlastEntry(int ownerSlot, float resistance, int flags) {
        boolean noEntityDestroy() {
            return (flags & HostCallCodec.BLAST_FLAG_NO_ENTITY_DESTROY) != 0;
        }
    }

    /** Outcome of {@link #evaluate(BlockGetter, BlockPos, CollisionContext)}. */
    public enum Verdict {
        NONE,
        PASS,
        SOLID,
        SOLID_INSET
    }

    private static final ConcurrentHashMap<PolicyKey, Policy> POLICIES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Integer> POLICY_COUNT_BY_SLOT = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<DimPos, PolicyKey> BLOCK_POLICIES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<DimPos, BlastEntry> BLAST_OVERRIDES = new ConcurrentHashMap<>();

    private static final ConcurrentHashMap<PolicyKey, Policy> REMOTE_POLICIES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<DimPos, PolicyKey> REMOTE_BLOCK_POLICIES = new ConcurrentHashMap<>();

    private static volatile int blockPolicyCount;
    private static volatile int remoteBlockPolicyCount;
    private static volatile int blastCount;
    private static volatile int noEntityDestroyCount;

    private Mc264CollisionPolicy() {}

    /** Packs {@code (x, y, z)} matching {@link BlockPos#asLong(int, int, int)} without MC {@code <clinit>}. */
    static long packPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    /** Extracts the owning {@link Level} from a {@link BlockGetter} (including {@link LevelChunk}). */
    static Level levelOf(BlockGetter getter) {
        if (getter instanceof Level lvl) return lvl;
        if (getter instanceof LevelChunk lc) return lc.getLevel();
        return null;
    }

    /** Returns the {@code 0.002}-inset full-block {@link VoxelShape} used by {@code COLL_POLICY_INSET_CONTACT}. */
    public static VoxelShape insetShape() {
        return ShapeHolder.INSET;
    }

    /** Returns {@code true} when any server or remote-client block collision policy is active. */
    public static boolean hasAnyBlockPolicies() {
        return blockPolicyCount != 0 || remoteBlockPolicyCount != 0;
    }

    static int serverPolicyCount() { return POLICIES.size(); }
    static int serverBlockPolicyCount() { return blockPolicyCount; }
    static int remotePolicyCount() { return REMOTE_POLICIES.size(); }
    static int remoteBlockPolicyCount() { return remoteBlockPolicyCount; }
    static int blastOverrideCount() { return blastCount; }

    /** Clears all server and remote-client collision policies and blast-resistance overrides. */
    public static void reset() {
        POLICIES.clear();
        POLICY_COUNT_BY_SLOT.clear();
        BLOCK_POLICIES.clear();
        BLAST_OVERRIDES.clear();
        blockPolicyCount = 0;
        blastCount = 0;
        noEntityDestroyCount = 0;
        Mc264DynamicShapes.reset();
        Mc264EntityCarrier.reset();
        resetRemoteClient();
    }

    /** Clears only remote-client S2C-mirrored collision policies and block imitates on disconnect. */
    public static void resetRemoteClient() {
        REMOTE_POLICIES.clear();
        REMOTE_BLOCK_POLICIES.clear();
        remoteBlockPolicyCount = 0;
        Mc264BlockExtras.resetRemoteClient();
        Mc264BlockLifecycle.resetRemoteClient();
        Mc264DynamicShapes.resetRemoteClient();
        Mc264EntityCarrier.resetRemoteClient();
    }

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_SET_COLLISION_POLICY -> hcSetCollisionPolicy(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_SET_BLOCK_COLLISION_POLICY -> hcSetBlockCollisionPolicy(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_SET_BLOCK_BLAST_RESISTANCE -> hcSetBlockBlastResistance(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_POLICY_CLEAR_SLOT -> hcClearSlot(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_SET_BLOCK_FLAG_OVERRIDE -> Mc264BlockLifecycle.hcSetBlockFlagOverride(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_SET_BLOCK_SHAPE -> Mc264DynamicShapes.handleSetBlockShape(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_SET_CARRIER -> Mc264EntityCarrier.hcEntitySetCarrier(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_BIND_HOME -> Mc264CreakingHeart.hcEntityBindHome(ad, in, inLen, out, outCap);
            default -> Mc264FakePlayer.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static int replyU32(byte[] out, int outCap, int val) {
        if (out == null || outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe32(out, 0, val);
        return 4;
    }

    private static int hcSetCollisionPolicy(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 16) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        int slot = HostCallCodec.getLe32(in, 0);
        int policyId = HostCallCodec.getLe32(in, 4);
        int flags = HostCallCodec.getLe32(in, 8);
        int ruleCount = HostCallCodec.getLe32(in, 12);
        if (slot < 0 || policyId == 0 || (flags & ~HostCallCodec.COLL_POLICY_FLAGS_MASK) != 0
            || ruleCount < 0 || ruleCount > HostCallCodec.COLL_POLICY_MAX_RULES
            || inLen != 16 + ruleCount * HostCallCodec.COLL_RULE_BYTES) {
            return replyBool(out, outCap, false);
        }
        Rule[] rules = decodeRules(in, 16, ruleCount);
        if (rules == null) return replyBool(out, outCap, false);
        boolean ok = setPolicyServer(slot, policyId, flags, rules);
        if (ok) {
            broadcastToRemote(ad, srv, encodePolicySet(slot, policyId, flags, rules));
        }
        return replyBool(out, outCap, ok);
    }

    static Rule[] decodeRules(byte[] in, int off, int count) {
        if (count < 0 || count > HostCallCodec.COLL_POLICY_MAX_RULES) return null;
        if (off < 0 || in.length - off < count * HostCallCodec.COLL_RULE_BYTES) return null;
        Rule[] rules = new Rule[count];
        for (int i = 0; i < count; i++) {
            int at = off + i * HostCallCodec.COLL_RULE_BYTES;
            int kind = in[at] & 0xFF;
            int solid = in[at + 1] & 0xFF;
            int pad = HostCallCodec.getLe16(in, at + 2);
            int rsv = HostCallCodec.getLe32(in, at + 4);
            if (kind > HostCallCodec.COLL_MATCH_MAX || solid > 1 || pad != 0 || rsv != 0) {
                return null;
            }
            long keyHi = HostCallCodec.getLe64(in, at + 8);
            long keyLo = HostCallCodec.getLe64(in, at + 16);
            rules[i] = new Rule(kind, solid == 1, keyHi, keyLo);
        }
        return rules;
    }

    static boolean setPolicyServer(int slot, int policyId, int flags, Rule[] rules) {
        if (slot < 0 || policyId == 0 || (flags & ~HostCallCodec.COLL_POLICY_FLAGS_MASK) != 0 || rules == null) {
            return false;
        }
        if (rules.length > HostCallCodec.COLL_POLICY_MAX_RULES) return false;
        PolicyKey key = new PolicyKey(slot, policyId);
        if (rules.length == 0) {
            if (POLICIES.remove(key) != null) {
                POLICY_COUNT_BY_SLOT.computeIfPresent(slot, (_, c) -> c <= 1 ? null : c - 1);
            }
            if (blockPolicyCount > 0) {
                BLOCK_POLICIES.entrySet().removeIf(e -> key.equals(e.getValue()));
                blockPolicyCount = BLOCK_POLICIES.size();
            }
            return true;
        }
        if (!POLICIES.containsKey(key)) {
            int cur = POLICY_COUNT_BY_SLOT.getOrDefault(slot, 0);
            if (cur >= HostCallCodec.COLL_POLICY_MAX_PER_SLOT) return false;
            Policy prev = POLICIES.put(key, new Policy(slot, policyId, flags, rules.clone()));
            if (prev == null) {
                POLICY_COUNT_BY_SLOT.merge(slot, 1, Integer::sum);
            }
            return true;
        }
        POLICIES.put(key, new Policy(slot, policyId, flags, rules.clone()));
        return true;
    }

    private static int hcSetBlockCollisionPolicy(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 16) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return replyU32(out, outCap, 0);
        int slot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int policyId = HostCallCodec.getLe32(in, 8);
        int count = HostCallCodec.getLe32(in, 12);
        if (slot < 0 || count <= 0 || count > HostCallCodec.COLL_POLICY_BATCH_MAX
            || inLen != 16 + count * 12) {
            return replyU32(out, outCap, 0);
        }
        long[] packed = new long[count];
        for (int i = 0; i < count; i++) {
            int at = 16 + i * 12;
            packed[i] = packPos(
                HostCallCodec.getLe32(in, at),
                HostCallCodec.getLe32(in, at + 4),
                HostCallCodec.getLe32(in, at + 8));
        }
        long[] changed = setBlockPoliciesServer(slot, dim, policyId, packed);
        int applied = changed.length;
        if (applied > 0 && hasRemotePlayers(ad, srv)) {
            for (int off = 0; off < applied; off += MBS1_SYNC_CHUNK) {
                int n = Math.min(MBS1_SYNC_CHUNK, applied - off);
                broadcastToRemote(ad, srv, encodeBlockPolicySet(slot, dim, policyId, changed, off, n));
            }
        }
        return replyU32(out, outCap, applied);
    }

    static long[] setBlockPoliciesServer(int slot, int dim, int policyId, long[] packedPositions) {
        if (slot < 0 || packedPositions == null || packedPositions.length == 0) return new long[0];
        PolicyKey pk = policyId != 0 ? new PolicyKey(slot, policyId) : null;
        if (pk != null && !POLICIES.containsKey(pk)) return new long[0];
        long[] out = new long[packedPositions.length];
        int n = 0;
        for (long posLong : packedPositions) {
            DimPos dp = new DimPos(dim, posLong);
            if (pk == null) {
                PolicyKey cur = BLOCK_POLICIES.get(dp);
                if (cur != null && cur.ownerSlot() == slot && BLOCK_POLICIES.remove(dp, cur)) {
                    out[n++] = posLong;
                }
            } else {
                PolicyKey cur = BLOCK_POLICIES.get(dp);
                if (cur == null && BLOCK_POLICIES.size() >= HostCallCodec.COLL_POLICY_MAX_BLOCKS) {
                    continue;
                }
                BLOCK_POLICIES.put(dp, pk);
                out[n++] = posLong;
            }
        }
        blockPolicyCount = BLOCK_POLICIES.size();
        return n == out.length ? out : java.util.Arrays.copyOf(out, n);
    }

    private static int hcSetBlockBlastResistance(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 28) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        int slot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        float res = Float.intBitsToFloat(HostCallCodec.getLe32(in, 20));
        int flags = HostCallCodec.getLe32(in, 24);
        return replyBool(out, outCap, setBlastResistanceServer(slot, dim, x, y, z, res, flags));
    }

    static boolean setBlastResistanceServer(int slot, int dim, int x, int y, int z, float resistance, int flags) {
        if (!Float.isFinite(resistance) || (flags & ~HostCallCodec.BLAST_FLAGS_MASK) != 0) {
            return false;
        }
        DimPos dp = new DimPos(dim, packPos(x, y, z));
        if (resistance < 0.0f) {
            if (BLAST_OVERRIDES.remove(dp) != null) {
                recountBlast();
            }
            return true;
        }
        if (!BLAST_OVERRIDES.containsKey(dp) && BLAST_OVERRIDES.size() >= HostCallCodec.BLAST_RESISTANCE_MAX_ENTRIES) {
            return false;
        }
        float clamped = Math.min(resistance, HostCallCodec.BLAST_RESISTANCE_MAX);
        BLAST_OVERRIDES.put(dp, new BlastEntry(slot, clamped, flags));
        recountBlast();
        return true;
    }

    private static void recountBlast() {
        blastCount = BLAST_OVERRIDES.size();
        if (blastCount == 0) {
            noEntityDestroyCount = 0;
            return;
        }
        int ned = 0;
        for (BlastEntry e : BLAST_OVERRIDES.values()) {
            if (e.noEntityDestroy()) ned++;
        }
        noEntityDestroyCount = ned;
    }

    private static int hcClearSlot(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 4) return HostCallCodec.HC_ERR_BAD_ARG;
        int slot = HostCallCodec.getLe32(in, 0);
        clearSlot(ad, slot);
        return replyBool(out, outCap, true);
    }

    /** Thread-safely clears all collision policies, bindings, blast overrides, and imitates owned by {@code slot}. */
    public static void clearSlot(Mc264Adapter ad, int slot) {
        if (slot < 0) return;
        boolean changed = false;
        if (POLICIES.keySet().removeIf(k -> k.ownerSlot() == slot)) {
            changed = true;
        }
        POLICY_COUNT_BY_SLOT.remove(slot);
        if (blockPolicyCount > 0 && BLOCK_POLICIES.entrySet().removeIf(e -> e.getValue().ownerSlot() == slot)) {
            blockPolicyCount = BLOCK_POLICIES.size();
            changed = true;
        }
        if (blastCount > 0 && BLAST_OVERRIDES.entrySet().removeIf(e -> e.getValue().ownerSlot() == slot)) {
            recountBlast();
        }
        if (Mc264BlockExtras.clearImitatesBySlot(slot)) {
            changed = true;
        }
        if (Mc264BlockLifecycle.clearFlagOverridesBySlot(slot)) {
            changed = true;
        }
        Mc264CreakingHeart.clearSlot(slot);
        if (Mc264DynamicShapes.clearSlot(slot)) {
            changed = true;
        }
        if (Mc264EntityCarrier.clearSlot(slot)) {
            changed = true;
        }
        Mc264VirtualRedstone.clearSlot(ad, slot);
        if (changed && ad != null) {
            MinecraftServer srv = ad.server();
            if (srv != null) {
                if (srv.isSameThread()) {
                    broadcastToRemote(ad, srv, encodeClearSlot(slot));
                } else {
                    srv.execute(() -> broadcastToRemote(ad, srv, encodeClearSlot(slot)));
                }
            }
        }
    }

    /** Clears per-position collision-policy and blast-resistance overrides when a {@link MarrowBlock} is removed. */
    static void clearPos(ServerLevel level, int dim, BlockPos pos) {
        if (pos == null) return;
        long pl = pos.asLong();
        DimPos dp = new DimPos(dim, pl);
        if (blockPolicyCount > 0) {
            PolicyKey removed = BLOCK_POLICIES.remove(dp);
            if (removed != null) {
                blockPolicyCount = BLOCK_POLICIES.size();
                Mc264Adapter ad = Mc264Adapter.activeAdapter();
                MinecraftServer srv = level != null ? level.getServer() : (ad != null ? ad.server() : null);
                if (ad != null && srv != null && hasRemotePlayers(ad, srv)) {
                    broadcastToRemote(ad, srv, encodeBlockPolicySet(removed.ownerSlot(), dim, 0, new long[] { pl }, 0, 1));
                }
            }
        }
        if (blastCount > 0 && BLAST_OVERRIDES.remove(dp) != null) {
            recountBlast();
        }
        Mc264DynamicShapes.clearPos(level, dim, pos);
    }

    // -----------------------------------------------------------------------
    // Pure-Java collision evaluation (zero FFM crossing)
    // -----------------------------------------------------------------------

    /** Evaluates the selective collision policy bound at {@code (level, pos)} for {@code ctx}. */
    public static Verdict evaluate(BlockGetter getter, BlockPos pos, CollisionContext ctx) {
        if ((blockPolicyCount == 0 && remoteBlockPolicyCount == 0) || pos == null) {
            return Verdict.NONE;
        }
        Level lvl = levelOf(getter);
        if (lvl == null) return Verdict.NONE;
        int dim = Mc264Adapter.dimensionId(lvl);
        DimPos dp = new DimPos(dim, pos.asLong());
        Policy policy;
        if (lvl.isClientSide() && remoteBlockPolicyCount > 0) {
            PolicyKey pk = REMOTE_BLOCK_POLICIES.get(dp);
            policy = pk != null ? REMOTE_POLICIES.get(pk) : null;
        } else if (blockPolicyCount > 0) {
            PolicyKey pk = BLOCK_POLICIES.get(dp);
            policy = pk != null ? POLICIES.get(pk) : null;
        } else {
            return Verdict.NONE;
        }
        if (policy == null) return Verdict.NONE;
        Entity entity = ctx instanceof EntityCollisionContext ecc ? ecc.getEntity() : null;
        return evaluatePolicy(policy, entity);
    }

    /** Evaluates {@code policy} for {@code entity} (nullable). */
    public static Verdict evaluatePolicy(Policy policy, Entity entity) {
        if (policy == null) return Verdict.NONE;
        boolean solid;
        if (entity == null) {
            solid = policy.defaultSolid();
        } else {
            boolean matched = false;
            boolean res = false;
            for (Rule r : policy.rules()) {
                if (matchesEntity(r, entity)) {
                    matched = true;
                    res = r.solid();
                    break;
                }
            }
            solid = matched ? res : policy.defaultSolid();
        }
        if (!solid) return Verdict.PASS;
        return policy.insetContact() ? Verdict.SOLID_INSET : Verdict.SOLID;
    }

    private static boolean matchesEntity(Rule r, Entity entity) {
        return switch (r.matchKind()) {
            case HostCallCodec.COLL_MATCH_ALL -> true;
            case HostCallCodec.COLL_MATCH_HOSTILE -> entity instanceof Enemy;
            case HostCallCodec.COLL_MATCH_PASSIVE -> entity instanceof Mob && !(entity instanceof Enemy);
            case HostCallCodec.COLL_MATCH_PLAYER -> entity instanceof Player;
            case HostCallCodec.COLL_MATCH_PLAYER_NAME_HASH -> {
                if (!(entity instanceof Player p)) yield false;
                String name = p.getScoreboardName();
                yield name != null && Xxh64.hash(name) == r.keyLo();
            }
            case HostCallCodec.COLL_MATCH_PLAYER_UUID -> {
                if (!(entity instanceof Player p)) yield false;
                UUID u = p.getUUID();
                yield u != null && u.getMostSignificantBits() == r.keyHi() && u.getLeastSignificantBits() == r.keyLo();
            }
            case HostCallCodec.COLL_MATCH_ITEM_ENTITY -> entity instanceof ItemEntity;
            case HostCallCodec.COLL_MATCH_NON_LIVING -> !(entity instanceof LivingEntity);
            case HostCallCodec.COLL_MATCH_PROJECTILE -> entity instanceof Projectile;
            default -> false;
        };
    }

    // -----------------------------------------------------------------------
    // Explosion resistance & boss block-destruction hooks
    // -----------------------------------------------------------------------

    static boolean isEntityDestroyBlocked(int dim, long posLong) {
        if (noEntityDestroyCount == 0) return false;
        BlastEntry e = BLAST_OVERRIDES.get(new DimPos(dim, posLong));
        return e != null && e.noEntityDestroy();
    }

    static boolean isEntityDestroyBlocked(BlockGetter getter, BlockPos pos) {
        if (noEntityDestroyCount == 0 || pos == null) return false;
        Level lvl = levelOf(getter);
        if (lvl == null) return false;
        return isEntityDestroyBlocked(Mc264Adapter.dimensionId(lvl), pos.asLong());
    }

    static float lookupBlastResistance(int dim, long posLong) {
        if (blastCount == 0) return -1.0f;
        BlastEntry e = BLAST_OVERRIDES.get(new DimPos(dim, posLong));
        return e != null ? e.resistance() : -1.0f;
    }

    /** {@code tailFilterReturn} on {@code ExplosionDamageCalculator.getBlockExplosionResistance}. */
    @SuppressWarnings("unchecked")
    public static Optional<Float> filterExplosionResistance(
        Optional<Float> orig,
        BlockGetter getter,
        BlockPos pos,
        BlockState state,
        FluidState fluid
    ) {
        if ((blastCount == 0 && !Mc264BlockExtras.hasAnyImitates()) || pos == null || state == null || state.isAir()) {
            return orig;
        }
        Level lvl = levelOf(getter);
        if (lvl == null) return orig;
        int dim = Mc264Adapter.dimensionId(lvl);
        long pl = pos.asLong();
        float override = -1.0f;
        if (blastCount > 0) {
            BlastEntry e = BLAST_OVERRIDES.get(new DimPos(dim, pl));
            if (e != null) override = e.resistance();
        }
        if (override < 0.0f && state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef) {
            override = Mc264BlockExtras.resolveImitateExplosionResistance(lvl, dim, pl, state.getBlock());
        }
        if (override < 0.0f) return orig;
        float fluidRes = (fluid != null && !fluid.isEmpty()) ? fluid.getExplosionResistance() : 0.0f;
        return Optional.of(Float.valueOf(Math.max(override, fluidRes)));
    }

    /** {@code tailFilterReturn} on {@code ExplosionDamageCalculator.shouldBlockExplode} for {@code BLK_EXPLOSION_IMMUNE}. */
    public static boolean filterShouldBlockExplode(boolean orig, BlockState state) {
        if (!orig || state == null) return orig;
        return !Mc264CraftBlockOps.isExplosionImmune(state.getBlock());
    }

    /** {@code tailFilterReturn} on {@code WitherSkull.getBlockExplosionResistance}. */
    public static float filterWitherSkullResistance(float orig, BlockGetter getter, BlockPos pos, float preClamp) {
        if (noEntityDestroyCount == 0 || pos == null) return orig;
        return isEntityDestroyBlocked(getter, pos) ? Math.max(orig, preClamp) : orig;
    }

    /** {@code redirectInvoke} on {@code ServerLevel.destroyBlock} inside {@code WitherBoss.customServerAiStep}. */
    public static boolean onWitherDestroyBlock(ServerLevel level, BlockPos pos, boolean drop, Entity entity) {
        if (level == null || pos == null) return false;
        if (isEntityDestroyBlocked(level, pos)) return false;
        return level.destroyBlock(pos, drop, entity);
    }

    /** {@code redirectInvoke} on {@code ServerLevel.removeBlock} inside {@code EnderDragon.checkWalls}. */
    public static boolean onDragonRemoveBlock(ServerLevel level, BlockPos pos, boolean movedByPiston) {
        if (level == null || pos == null) return false;
        if (isEntityDestroyBlocked(level, pos)) return false;
        return level.removeBlock(pos, movedByPiston);
    }

    // -----------------------------------------------------------------------
    // S2C marrow:block_sync (MBS1) protocol
    // -----------------------------------------------------------------------

    static boolean hasRemotePlayers(Mc264Adapter ad, MinecraftServer srv) {
        if (ad == null || srv == null || srv.getPlayerList() == null) return false;
        List<ServerPlayer> players = srv.getPlayerList().getPlayers();
        if (players.isEmpty()) return false;
        if (ad.runtime().isDedicatedServer()) return true;
        for (int i = 0; i < players.size(); i++) {
            ServerPlayer sp = players.get(i);
            if (sp != null && sp.connection != null && !srv.isSingleplayerOwner(sp.nameAndId())) {
                return true;
            }
        }
        return false;
    }

    static void broadcastToRemote(Mc264Adapter ad, MinecraftServer srv, byte[] frame) {
        if (ad == null || srv == null || frame == null || srv.getPlayerList() == null) return;
        boolean dedicated = ad.runtime().isDedicatedServer();
        ClientboundCustomPayloadPacket pkt = null;
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp == null || sp.connection == null) continue;
            if (!dedicated && srv.isSingleplayerOwner(sp.nameAndId())) continue;
            if (pkt == null) {
                pkt = new ClientboundCustomPayloadPacket(
                    new MarrowPayload(MarrowPayload.typeFor(HostCallCodec.CHANNEL_BLOCK_SYNC), frame));
            }
            sp.connection.send(pkt);
        }
    }

    static void broadcastImitateDelta(Mc264Adapter ad, int dim, long posLong, int stateId, float maxProg, int flags, int ownerSlot) {
        if (ad == null) return;
        MinecraftServer srv = ad.server();
        if (!hasRemotePlayers(ad, srv)) return;
        byte[] frame = new byte[MBS1_HEADER_BYTES + 2 + MBS1_IMITATE_REC_BYTES];
        writeHeader(frame, HostCallCodec.MBS1_IMITATE_SET);
        putLe16(frame, MBS1_HEADER_BYTES, 1);
        writeImitateRec(frame, MBS1_HEADER_BYTES + 2, dim, posLong, stateId, maxProg, flags, ownerSlot);
        broadcastToRemote(ad, srv, frame);
    }

    /** Sends all active block imitates and collision policies to a newly joined remote {@code player}. */
    static void syncAllToPlayer(Mc264Adapter ad, ServerPlayer player) {
        if (ad == null || player == null || player.connection == null) return;
        MinecraftServer srv = ad.server() != null ? ad.server() : player.level().getServer();
        if (srv == null) return;
        if (!ad.runtime().isDedicatedServer() && srv.isSingleplayerOwner(player.nameAndId())) {
            return;
        }
        sendOne(player, encodeResetAll());
        for (Policy p : POLICIES.values()) {
            sendOne(player, encodePolicySet(p.ownerSlot(), p.policyId(), p.flags(), p.rules()));
        }
        if (blockPolicyCount > 0) {
            record Group(int slot, int dim, int policyId) {}
            HashMap<Group, ArrayList<Long>> grouped = new HashMap<>();
            for (Map.Entry<DimPos, PolicyKey> e : BLOCK_POLICIES.entrySet()) {
                Group g = new Group(e.getValue().ownerSlot(), e.getKey().dim(), e.getValue().policyId());
                grouped.computeIfAbsent(g, _ -> new ArrayList<>()).add(e.getKey().posLong());
            }
            for (Map.Entry<Group, ArrayList<Long>> ge : grouped.entrySet()) {
                ArrayList<Long> list = ge.getValue();
                long[] arr = new long[list.size()];
                for (int i = 0; i < arr.length; i++) arr[i] = list.get(i).longValue();
                Group g = ge.getKey();
                for (int off = 0; off < arr.length; off += MBS1_SYNC_CHUNK) {
                    int n = Math.min(MBS1_SYNC_CHUNK, arr.length - off);
                    sendOne(player, encodeBlockPolicySet(g.slot(), g.dim(), g.policyId(), arr, off, n));
                }
            }
        }
        List<Mc264BlockExtras.ImitateSnapshot> ims = Mc264BlockExtras.snapshotImitates();
        for (int off = 0; off < ims.size(); off += MBS1_SYNC_CHUNK) {
            int n = Math.min(MBS1_SYNC_CHUNK, ims.size() - off);
            byte[] frame = new byte[MBS1_HEADER_BYTES + 2 + n * MBS1_IMITATE_REC_BYTES];
            writeHeader(frame, HostCallCodec.MBS1_IMITATE_SET);
            putLe16(frame, MBS1_HEADER_BYTES, n);
            for (int i = 0; i < n; i++) {
                Mc264BlockExtras.ImitateSnapshot s = ims.get(off + i);
                int sid = s.state() != null ? Block.getId(s.state()) : 0;
                writeImitateRec(frame, MBS1_HEADER_BYTES + 2 + i * MBS1_IMITATE_REC_BYTES,
                    s.dim(), s.posLong(), sid, s.maxDestroyProgress(), s.flags(), s.ownerSlot());
            }
            sendOne(player, frame);
        }
        Mc264DynamicShapes.syncAllToPlayer(player);
        List<Mc264BlockLifecycle.FlagOverrideSnapshot> fos = Mc264BlockLifecycle.snapshotFlagOverrides();
        for (int i = 0; i < fos.size(); i++) {
            Mc264BlockLifecycle.FlagOverrideSnapshot f = fos.get(i);
            sendOne(player, encodeBlockFlagSet(f.slot(), f.blockHash(), f.disabledMask()));
        }
    }

    static void broadcastBlockFlagDelta(Mc264Adapter ad, int slot, long blockHash, int disabledMask) {
        if (ad == null) return;
        MinecraftServer srv = ad.server();
        if (!hasRemotePlayers(ad, srv)) return;
        broadcastToRemote(ad, srv, encodeBlockFlagSet(slot, blockHash, disabledMask));
    }

    static byte[] encodeBlockFlagSet(int slot, long blockHash, int disabledMask) {
        byte[] b = new byte[MBS1_HEADER_BYTES + 16];
        writeHeader(b, HostCallCodec.MBS1_BLOCK_FLAG_SET);
        HostCallCodec.putLe32(b, 8, slot);
        HostCallCodec.putLe64(b, 12, blockHash);
        HostCallCodec.putLe32(b, 20, disabledMask);
        return b;
    }

    static void sendOne(ServerPlayer player, byte[] frame) {
        player.connection.send(new ClientboundCustomPayloadPacket(
            new MarrowPayload(MarrowPayload.typeFor(HostCallCodec.CHANNEL_BLOCK_SYNC), frame)));
    }

    private static void writeHeader(byte[] b, int kind) {
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        putLe16(b, 4, HostCallCodec.MBS1_VERSION);
        putLe16(b, 6, kind);
    }

    private static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void writeImitateRec(byte[] b, int off, int dim, long posLong, int stateId, float maxProg, int flags, int ownerSlot) {
        HostCallCodec.putLe32(b, off, dim);
        HostCallCodec.putLe64(b, off + 4, posLong);
        HostCallCodec.putLe32(b, off + 12, stateId);
        HostCallCodec.putLe32(b, off + 16, Float.floatToRawIntBits(maxProg));
        HostCallCodec.putLe32(b, off + 20, flags);
        HostCallCodec.putLe32(b, off + 24, ownerSlot);
    }

    static byte[] encodePolicySet(int slot, int policyId, int flags, Rule[] rules) {
        int cnt = rules != null ? rules.length : 0;
        byte[] b = new byte[MBS1_HEADER_BYTES + 14 + cnt * HostCallCodec.COLL_RULE_BYTES];
        writeHeader(b, HostCallCodec.MBS1_POLICY_SET);
        HostCallCodec.putLe32(b, 8, slot);
        HostCallCodec.putLe32(b, 12, policyId);
        HostCallCodec.putLe32(b, 16, flags);
        putLe16(b, 20, cnt);
        for (int i = 0; i < cnt; i++) {
            Rule r = rules[i];
            int at = 22 + i * HostCallCodec.COLL_RULE_BYTES;
            b[at] = (byte) r.matchKind();
            b[at + 1] = (byte) (r.solid() ? 1 : 0);
            HostCallCodec.putLe64(b, at + 8, r.keyHi());
            HostCallCodec.putLe64(b, at + 16, r.keyLo());
        }
        return b;
    }

    static byte[] encodeBlockPolicySet(int slot, int dim, int policyId, long[] pos, int off, int len) {
        byte[] b = new byte[MBS1_HEADER_BYTES + 14 + len * 8];
        writeHeader(b, HostCallCodec.MBS1_BLOCK_POLICY_SET);
        HostCallCodec.putLe32(b, 8, slot);
        HostCallCodec.putLe32(b, 12, dim);
        HostCallCodec.putLe32(b, 16, policyId);
        putLe16(b, 20, len);
        for (int i = 0; i < len; i++) {
            HostCallCodec.putLe64(b, 22 + i * 8, pos[off + i]);
        }
        return b;
    }

    static byte[] encodeClearSlot(int slot) {
        byte[] b = new byte[MBS1_HEADER_BYTES + 4];
        writeHeader(b, HostCallCodec.MBS1_CLEAR_SLOT);
        HostCallCodec.putLe32(b, 8, slot);
        return b;
    }

    static byte[] encodeResetAll() {
        byte[] b = new byte[MBS1_HEADER_BYTES];
        writeHeader(b, HostCallCodec.MBS1_RESET_ALL);
        return b;
    }

    /** Applies an inbound S2C {@code marrow:block_sync} ({@code MBS1}) frame on a remote client. */
    public static boolean onClientPayload(Mc264Adapter ad, byte[] data) {
        if (data == null || data.length < MBS1_HEADER_BYTES) return false;
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION) {
            return false;
        }
        int kind = HostCallCodec.getLe16(data, 6);
        switch (kind) {
            case HostCallCodec.MBS1_RESET_ALL -> {
                if (data.length != MBS1_HEADER_BYTES) return false;
                resetRemoteClient();
                return true;
            }
            case HostCallCodec.MBS1_CLEAR_SLOT -> {
                if (data.length != MBS1_HEADER_BYTES + 4) return false;
                int slot = HostCallCodec.getLe32(data, 8);
                REMOTE_POLICIES.keySet().removeIf(k -> k.ownerSlot() == slot);
                REMOTE_BLOCK_POLICIES.entrySet().removeIf(e -> e.getValue().ownerSlot() == slot);
                remoteBlockPolicyCount = REMOTE_BLOCK_POLICIES.size();
                Mc264BlockExtras.clearRemoteImitatesBySlot(slot);
                Mc264BlockLifecycle.clearRemoteFlagOverridesBySlot(slot);
                Mc264DynamicShapes.clearRemoteBySlot(slot);
                Mc264EntityCarrier.clearRemoteBySlot(slot);
                return true;
            }
            case HostCallCodec.MBS1_POLICY_SET -> {
                if (data.length < MBS1_HEADER_BYTES + 14) return false;
                int slot = HostCallCodec.getLe32(data, 8);
                int policyId = HostCallCodec.getLe32(data, 12);
                int flags = HostCallCodec.getLe32(data, 16);
                int cnt = HostCallCodec.getLe16(data, 20);
                if (slot < 0 || policyId == 0 || (flags & ~HostCallCodec.COLL_POLICY_FLAGS_MASK) != 0
                    || cnt > HostCallCodec.COLL_POLICY_MAX_RULES
                    || data.length != 22 + cnt * HostCallCodec.COLL_RULE_BYTES) {
                    return false;
                }
                PolicyKey pk = new PolicyKey(slot, policyId);
                if (cnt == 0) {
                    REMOTE_POLICIES.remove(pk);
                    REMOTE_BLOCK_POLICIES.entrySet().removeIf(e -> pk.equals(e.getValue()));
                    remoteBlockPolicyCount = REMOTE_BLOCK_POLICIES.size();
                    return true;
                }
                Rule[] rules = decodeRules(data, 22, cnt);
                if (rules == null) return false;
                if (!REMOTE_POLICIES.containsKey(pk) && REMOTE_POLICIES.size() >= MAX_REMOTE_POLICIES) {
                    return false;
                }
                REMOTE_POLICIES.put(pk, new Policy(slot, policyId, flags, rules));
                return true;
            }
            case HostCallCodec.MBS1_BLOCK_POLICY_SET -> {
                if (data.length < MBS1_HEADER_BYTES + 14) return false;
                int slot = HostCallCodec.getLe32(data, 8);
                int dim = HostCallCodec.getLe32(data, 12);
                int policyId = HostCallCodec.getLe32(data, 16);
                int cnt = HostCallCodec.getLe16(data, 20);
                if (slot < 0 || cnt > HostCallCodec.COLL_POLICY_BATCH_MAX || data.length != 22 + cnt * 8) {
                    return false;
                }
                PolicyKey pk = policyId != 0 ? new PolicyKey(slot, policyId) : null;
                for (int i = 0; i < cnt; i++) {
                    DimPos dp = new DimPos(dim, HostCallCodec.getLe64(data, 22 + i * 8));
                    if (pk == null) {
                        REMOTE_BLOCK_POLICIES.remove(dp);
                    } else if (REMOTE_BLOCK_POLICIES.containsKey(dp)
                        || REMOTE_BLOCK_POLICIES.size() < HostCallCodec.COLL_POLICY_MAX_BLOCKS) {
                        REMOTE_BLOCK_POLICIES.put(dp, pk);
                    }
                }
                remoteBlockPolicyCount = REMOTE_BLOCK_POLICIES.size();
                return true;
            }
            case HostCallCodec.MBS1_IMITATE_SET -> {
                if (data.length < MBS1_HEADER_BYTES + 2) return false;
                int cnt = HostCallCodec.getLe16(data, 8);
                if (cnt > MBS1_SYNC_CHUNK || data.length != 10 + cnt * MBS1_IMITATE_REC_BYTES) {
                    return false;
                }
                for (int i = 0; i < cnt; i++) {
                    int at = 10 + i * MBS1_IMITATE_REC_BYTES;
                    int dim = HostCallCodec.getLe32(data, at);
                    long pl = HostCallCodec.getLe64(data, at + 4);
                    int sid = HostCallCodec.getLe32(data, at + 12);
                    float maxProg = Float.intBitsToFloat(HostCallCodec.getLe32(data, at + 16));
                    int flags = HostCallCodec.getLe32(data, at + 20);
                    int slot = HostCallCodec.getLe32(data, at + 24);
                    Mc264BlockExtras.applyRemoteImitate(ad, dim, pl, sid, maxProg, flags, slot);
                }
                return true;
            }
            case HostCallCodec.MBS1_BLOCK_FLAG_SET -> {
                if (data.length != MBS1_HEADER_BYTES + 16) return false;
                int slot = HostCallCodec.getLe32(data, 8);
                long blockHash = HostCallCodec.getLe64(data, 12);
                int disabledMask = HostCallCodec.getLe32(data, 20);
                return Mc264BlockLifecycle.applyRemoteFlagMask(slot, blockHash, disabledMask);
            }
            case HostCallCodec.MBS1_BLOCK_SHAPE_SET -> {
                return Mc264DynamicShapes.onClientFrame(data, ad != null);
            }
            case HostCallCodec.MBS1_CARRIER_SET -> {
                return Mc264EntityCarrier.applyRemotePayload(data);
            }
            default -> {
                return false;
            }
        }
    }
}
