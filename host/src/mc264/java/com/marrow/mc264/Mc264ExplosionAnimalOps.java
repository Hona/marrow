package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe hooks and {@link HostCallCodec} handlers ({@code 165..168}, {@code 172}, {@code 174}) for:
 * <ul>
 *   <li>{@code .ExplosionDetonate} ({@link HostCoreRuntime#EXT_HOOK_ID_EXPLOSION_DETONATE})</li>
 *   <li>{@code WorldRead.animal_can_breed_with} ({@code 151})</li>
 *   <li>{@code WorldWrite.animal_set_in_love} ({@code 152})</li>
 *   <li>{@code WorldWrite.explosion_targets} ({@code 153})</li>
 *   <li>{@code WorldWrite.explosion_remove} ({@code 154})</li>
 *   <li>{@code WorldWrite.entity_set_age} ({@code 172})</li>
 *   <li>{@code WorldWrite.entity_play_ambient_sound} ({@code 174})</li>
 * </ul>
 */
public final class Mc264ExplosionAnimalOps {
    private static final float MIN_HURT_RADIUS = 1.0E-5f;
    private static final int MAX_LOVE_TICKS = 72_000;

    private static final class ActiveExplosion {
        final ServerExplosion owner;
        final BlockPos[] blocks;
        final int[] entityMcIds;
        final long[] entityBits;
        final BitSet removedBlocks;
        final BitSet removedEntities;
        boolean inCallback;
        boolean cancelEntities;
        HashSet<Integer> removedEntityIdSet;

        ActiveExplosion(ServerExplosion owner, BlockPos[] blocks, int[] entityMcIds, long[] entityBits) {
            this.owner = owner;
            this.blocks = blocks;
            this.entityMcIds = entityMcIds;
            this.entityBits = entityBits;
            this.removedBlocks = new BitSet(blocks.length);
            this.removedEntities = new BitSet(entityMcIds.length);
        }
    }

    private static final ThreadLocal<ArrayDeque<ActiveExplosion>> STACK =
        ThreadLocal.withInitial(ArrayDeque::new);

    private Mc264ExplosionAnimalOps() {}

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_ANIMAL_CAN_BREED_WITH -> hcAnimalCanBreedWith(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ANIMAL_SET_IN_LOVE -> hcAnimalSetInLove(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_EXPLOSION_TARGETS -> hcExplosionTargets(in, inLen, out, outCap);
            case HostCallCodec.HC_EXPLOSION_REMOVE -> hcExplosionRemove(in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_SET_AGE -> hcEntitySetAge(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND -> hcEntityPlayAmbientSound(ad, in, inLen, out, outCap);
            default -> HostCallCodec.HC_ERR_UNKNOWN_OP;
        };
    }

    /**
     * {@code beforeInvoke} on {@code ServerExplosion.hurtEntities()} inside {@code ServerExplosion.explode()}.
     * Always pushes a frame (paired with {@link #onExplodeExit()}) when an explosion enters {@code explode()}.
     */
    public static void onBeforeHurtEntities(ServerExplosion exp, List<BlockPos> blocks) {
        if (exp == null || blocks == null) return;
        Mc264Adapter ad = Mc264Adapter.active();
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch()) return;
        ServerLevel sl = exp.level();
        Vec3 c = exp.center();
        float radius = exp.radius();
        Entity src = exp.getDirectSourceEntity();
        if (sl == null || c == null || !Float.isFinite(radius) || radius < 0.0f) return;
        ArrayDeque<ActiveExplosion> st = STACK.get();

        int bCount = Math.min(blocks.size(), HostCallCodec.EXPLOSION_MAX_BLOCKS);
        BlockPos[] bSnap = new BlockPos[bCount];
        for (int i = 0; i < bCount; i++) {
            bSnap[i] = blocks.get(i);
        }

        List<Entity> cand = List.of();
        if (radius >= MIN_HURT_RADIUS) {
            float d = radius * 2.0f;
            int x0 = Mth.floor(c.x - d - 1.0d);
            int x1 = Mth.floor(c.x + d + 1.0d);
            int y0 = Mth.floor(c.y - d - 1.0d);
            int y1 = Mth.floor(c.y + d + 1.0d);
            int z0 = Mth.floor(c.z - d - 1.0d);
            int z1 = Mth.floor(c.z + d + 1.0d);
            cand = sl.getEntities(src, new AABB(x0, y0, z0, x1, y1, z1));
        }
        int eCount = Math.min(cand.size(), HostCallCodec.EXPLOSION_MAX_ENTITIES);
        int[] eIds = new int[eCount];
        long[] eBits = new long[eCount];
        for (int i = 0; i < eCount; i++) {
            int id = cand.get(i).getId();
            eIds[i] = id;
            eBits[i] = Mc264Adapter.liveEntityId(id);
        }

        ActiveExplosion ctx = new ActiveExplosion(exp, bSnap, eIds, eBits);
        ctx.inCallback = true;
        st.push(ctx);
        boolean cancelled;
        try {
            long srcBits = src != null ? Mc264Adapter.liveEntityId(src.getId()) : 0L;
            cancelled = rt.dispatchExplosionDetonate(
                Mc264Adapter.dimensionId(sl), c.x, c.y, c.z, radius, srcBits, bCount, eCount);
        } finally {
            ctx.inCallback = false;
        }

        if (cancelled) {
            blocks.clear();
            ctx.cancelEntities = true;
            return;
        }
        if (!ctx.removedBlocks.isEmpty()) {
            int origSize = blocks.size();
            ArrayList<BlockPos> kept = new ArrayList<>(origSize - ctx.removedBlocks.cardinality());
            for (int i = 0; i < origSize; i++) {
                if (i >= bCount || !ctx.removedBlocks.get(i)) {
                    kept.add(blocks.get(i));
                }
            }
            blocks.clear();
            blocks.addAll(kept);
        }
        if (!ctx.removedEntities.isEmpty()) {
            HashSet<Integer> rem = new HashSet<>(ctx.removedEntities.cardinality() * 2);
            for (int i = ctx.removedEntities.nextSetBit(0); i >= 0; i = ctx.removedEntities.nextSetBit(i + 1)) {
                rem.add(Integer.valueOf(eIds[i]));
            }
            ctx.removedEntityIdSet = rem;
        }
    }

    /** {@code redirectInvoke} on {@code ServerLevel.getEntities(Entity, AABB)} inside {@code ServerExplosion.hurtEntities()}. */
    public static List<Entity> filterHurtEntities(ServerLevel sl, Entity source, AABB box) {
        ArrayDeque<ActiveExplosion> st = STACK.get();
        ActiveExplosion ctx = st.peek();
        if (ctx != null && ctx.cancelEntities) {
            return List.of();
        }
        List<Entity> raw = sl.getEntities(source, box);
        if (ctx == null || ctx.removedEntityIdSet == null || ctx.removedEntityIdSet.isEmpty() || raw.isEmpty()) {
            return raw;
        }
        ArrayList<Entity> kept = new ArrayList<>(raw.size());
        for (Entity e : raw) {
            if (!ctx.removedEntityIdSet.contains(Integer.valueOf(e.getId()))) {
                kept.add(e);
            }
        }
        return kept;
    }

    /** {@code exit} hook on {@code ServerExplosion.explode()} popping the active explosion frame. */
    public static void onExplodeExit(ServerExplosion exp) {
        ArrayDeque<ActiveExplosion> st = STACK.get();
        if (!st.isEmpty() && st.peek().owner == exp) {
            st.pop();
        }
        if (st.isEmpty()) {
            STACK.remove();
        }
    }

    private static ActiveExplosion activeCallback() {
        ActiveExplosion ctx = STACK.get().peek();
        return (ctx != null && ctx.inCallback) ? ctx : null;
    }

    // in: kind:u8@0, pad[3], start:u32@4, max_items:u32@8 (12 B)
    // out: total:u32@0, written:u32@4, entries[written * stride]@8
    private static int hcExplosionTargets(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        int kind = in[0] & 0xFF;
        if (kind != HostCallCodec.EXPLOSION_TARGET_BLOCKS && kind != HostCallCodec.EXPLOSION_TARGET_ENTITIES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        long start = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 4));
        int reqMax = HostCallCodec.getLe32(in, 8);
        if (reqMax < 0) return HostCallCodec.HC_ERR_BAD_ARG;
        HostCallCodec.putLe32(out, 0, 0);
        HostCallCodec.putLe32(out, 4, 0);
        ActiveExplosion ctx = activeCallback();
        if (ctx == null) return 8;
        if (kind == HostCallCodec.EXPLOSION_TARGET_BLOCKS) {
            int total = ctx.blocks.length;
            int maxFit = Math.min(Math.min(reqMax, HostCallCodec.EXPLOSION_TARGETS_PAGE_MAX), (outCap - 8) / 12);
            int w = 0;
            for (long i = start; i < total && w < maxFit; i++) {
                BlockPos bp = ctx.blocks[(int) i];
                int off = 8 + w * 12;
                HostCallCodec.putLe32(out, off, bp.getX());
                HostCallCodec.putLe32(out, off + 4, bp.getY());
                HostCallCodec.putLe32(out, off + 8, bp.getZ());
                w++;
            }
            HostCallCodec.putLe32(out, 0, total);
            HostCallCodec.putLe32(out, 4, w);
            return 8 + w * 12;
        }
        int total = ctx.entityBits.length;
        int maxFit = Math.min(Math.min(reqMax, HostCallCodec.EXPLOSION_TARGETS_PAGE_MAX), (outCap - 8) / 8);
        int w = 0;
        for (long i = start; i < total && w < maxFit; i++) {
            HostCallCodec.putLe64(out, 8 + w * 8, ctx.entityBits[(int) i]);
            w++;
        }
        HostCallCodec.putLe32(out, 0, total);
        HostCallCodec.putLe32(out, 4, w);
        return 8 + w * 8;
    }

    // in: kind:u8@0, pad[3], count:u32@4, indices[count]*4@8 -> out: ok:u8 (1 B)
    private static int hcExplosionRemove(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 8) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        int kind = in[0] & 0xFF;
        int count = HostCallCodec.getLe32(in, 4);
        if ((kind != HostCallCodec.EXPLOSION_TARGET_BLOCKS && kind != HostCallCodec.EXPLOSION_TARGET_ENTITIES)
            || count < 0 || count > HostCallCodec.EXPLOSION_REMOVE_BATCH_MAX
            || inLen != 8 + count * 4) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        ActiveExplosion ctx = activeCallback();
        if (ctx == null) {
            out[0] = 0;
            return 1;
        }
        BitSet bs = kind == HostCallCodec.EXPLOSION_TARGET_BLOCKS ? ctx.removedBlocks : ctx.removedEntities;
        int limit = kind == HostCallCodec.EXPLOSION_TARGET_BLOCKS ? ctx.blocks.length : ctx.entityBits.length;
        for (int i = 0; i < count; i++) {
            int idx = HostCallCodec.getLe32(in, 8 + i * 4);
            if (idx >= 0 && idx < limit) {
                bs.set(idx);
            }
        }
        out[0] = 1;
        return 1;
    }

    // in: entity_bits:u64@0, item_hash:u64@8, meta_id:u32@16 (20 B) -> out: ok:u8 (1 B)
    private static int hcAnimalCanBreedWith(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return 1;
        long entityBits = HostCallCodec.getLe64(in, 0);
        long itemHash = HostCallCodec.getLe64(in, 8);
        int metaId = HostCallCodec.getLe32(in, 16);
        if (entityBits == 0L || metaId == ComponentInternBridge.META_ID_INVALID) return 1;
        Entity ent = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(ent instanceof Animal a) || a.isRemoved() || !a.isAlive()) return 1;
        if (a.getAge() != 0 || !a.canFallInLove() || a.isInLove()) return 1;
        if (a instanceof AbstractHorse horse && !horse.isTamed()) return 1;
        if (itemHash == 0L) {
            out[0] = 1;
            return 1;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) return 1;
        ItemStack stack = metaId == ComponentInternBridge.META_ID_EMPTY
            ? new ItemStack(item, 1)
            : ad.buildItemStack(item, itemHash, 1, metaId, "ANIMAL_BREED_META");
        if (stack == null || stack.isEmpty()) return 1;
        boolean ok;
        if (a instanceof AbstractHorse) {
            ok = stack.is(Items.GOLDEN_CARROT) || stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE);
        } else {
            ok = a.isFood(stack);
        }
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    // in: entity_bits:u64@0, player_id:u32@8, ticks:i32@12 (16 B) -> out: ok:u8 (1 B)
    private static int hcAnimalSetInLove(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        long entityBits = HostCallCodec.getLe64(in, 0);
        int playerId = HostCallCodec.getLe32(in, 8);
        int ticks = HostCallCodec.getLe32(in, 12);
        if (ticks < 0 || ticks > MAX_LOVE_TICKS) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread() || entityBits == 0L) return 1;
        Entity ent = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(ent instanceof Animal a) || a.isRemoved() || !a.isAlive() || a.getAge() != 0) return 1;
        ServerPlayer sp = null;
        if (playerId != 0) {
            for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                if (p.getId() == playerId && !p.isRemoved()) {
                    sp = p;
                    break;
                }
            }
        }
        a.setInLove(sp);
        if (ticks > 0) {
            a.setInLoveTime(ticks);
        }
        out[0] = 1;
        return 1;
    }

    // in: entity_bits:u64@0, age:i32@8 (12 B) -> out: ok:u8 (1 B)
    private static int hcEntitySetAge(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || in.length < 12) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1 || out.length < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        long entityBits = HostCallCodec.getLe64(in, 0);
        int age = HostCallCodec.getLe32(in, 8);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread() || entityBits == 0L) return 1;
        Entity ent = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        out[0] = (byte) (applyEntitySetAge(ent, age) ? 1 : 0);
        return 1;
    }

    static boolean applyEntitySetAge(Entity ent, int age) {
        if (!(ent instanceof AgeableMob am) || am.isRemoved() || !am.isAlive()) return false;
        if (am.level() == null || am.level().isClientSide()) return false;
        if (age < 0 && !am.canBeABaby()) return false;
        am.setAge(age);
        if (age != 0 && am instanceof Animal a) {
            a.resetLove();
        }
        return true;
    }

    // in: entity_bits:u64@0 (8 B) -> out: ok:u8 (1 B)
    private static int hcEntityPlayAmbientSound(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8 || in.length < 8) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1 || out.length < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        long entityBits = HostCallCodec.getLe64(in, 0);
        if (entityBits == 0L || ad == null || ad.isServerStoppingOrStopped()) return 1;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null
            || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 1;
        }
        Entity ent = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        out[0] = (byte) (applyEntityPlayAmbientSound(ent) ? 1 : 0);
        return 1;
    }

    static boolean applyEntityPlayAmbientSound(Entity ent) {
        if (!(ent instanceof Mob mob) || mob.isRemoved() || !mob.isAlive()) return false;
        if (mob.level() == null || mob.level().isClientSide()) return false;
        mob.playAmbientSound();
        return true;
    }
}