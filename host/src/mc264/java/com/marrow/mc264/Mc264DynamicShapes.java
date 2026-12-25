package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Dedicated-server-safe per-position multi-AABB {@link VoxelShape} overrides (outline, collision,
 * and raycast/interaction channels, up to {@link HostCallCodec#BLOCK_SHAPE_MAX_BOXES} quarter-pixel
 * boxes) plus optional per-position {@code getCloneItemStack} item-hash overrides for
 * {@link MarrowBlock}s flagged with {@code MBLX_DYNAMIC_SHAPE}.
 *
 * <p>Shapes are composed via {@link Shapes#or} and {@link VoxelShape#optimize()} once on write (or
 * lazily on first lookup so pure codec/table unit tests run on compile-only classpaths without
 * triggering Minecraft {@code <clinit>}), with zero FFM crossings on collision or raycast and a
 * single {@code volatile int} fast-path when unused. Synchronized to remote clients over
 * {@link HostCallCodec#CHANNEL_BLOCK_SYNC} ({@link HostCallCodec#MBS1_BLOCK_SHAPE_SET}).
 */
public final class Mc264DynamicShapes {
    private static final int MBS1_HEADER_BYTES = 8;
    private static final int MBS1_SHAPE_HDR_BYTES = 28;
    private static final int REQ_SHAPE_HDR_BYTES = 32;
    private static final double INV_UNITS_PER_BLOCK = 1.0 / 64.0;

    record DimPos(int dim, long posLong) {}

    /** Immutable quarter-pixel box array (6 shorts per box) with lazily cached {@link VoxelShape}. */
    static final class CachedShape {
        final short[] boxes;
        private volatile VoxelShape built;

        CachedShape(short[] boxes) {
            this.boxes = boxes;
        }

        VoxelShape shape() {
            VoxelShape s = this.built;
            if (s != null) {
                return s;
            }
            s = buildVoxelShape(this.boxes);
            this.built = s;
            return s;
        }
    }

    /** Per-position retained shape and pick-item override. */
    record ShapeEntry(
        int ownerSlot,
        CachedShape outline,
        CachedShape collision,
        CachedShape raycast,
        long pickItemHash
    ) {
        boolean isEmpty() {
            return outline == null && collision == null && raycast == null && pickItemHash == 0L;
        }
    }

    private static final ConcurrentHashMap<DimPos, ShapeEntry> SERVER_SHAPES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<DimPos, ShapeEntry> REMOTE_SHAPES = new ConcurrentHashMap<>();
    private static volatile int serverCount;
    private static volatile int remoteCount;

    private Mc264DynamicShapes() {}

    /** Returns {@code true} when any server or remote-client dynamic block shape is active. */
    public static boolean hasAny() {
        return serverCount != 0 || remoteCount != 0;
    }

    static int serverEntryCount() {
        return serverCount;
    }

    static int remoteEntryCount() {
        return remoteCount;
    }

    /** Clears all server and remote-client dynamic block shapes (world unload / shutdown). */
    public static void reset() {
        SERVER_SHAPES.clear();
        serverCount = 0;
        resetRemoteClient();
    }

    /** Clears only remote-client S2C-mirrored dynamic block shapes (disconnect / reset frame). */
    public static void resetRemoteClient() {
        REMOTE_SHAPES.clear();
        remoteCount = 0;
    }

    /** Clears all server-side dynamic block shapes owned by {@code slot}. Returns {@code true} if changed. */
    static boolean clearSlot(int slot) {
        if (slot < 0 || serverCount == 0) {
            return false;
        }
        boolean removed = SERVER_SHAPES.entrySet().removeIf(e -> e.getValue().ownerSlot() == slot);
        if (removed) {
            serverCount = SERVER_SHAPES.size();
        }
        return removed;
    }

    /** Clears all remote-client dynamic block shapes owned by {@code slot}. */
    static void clearRemoteBySlot(int slot) {
        if (slot < 0 || remoteCount == 0) {
            return;
        }
        if (REMOTE_SHAPES.entrySet().removeIf(e -> e.getValue().ownerSlot() == slot)) {
            remoteCount = REMOTE_SHAPES.size();
        }
    }

    /** Clears the per-position dynamic shape when a {@link MarrowBlock} is removed on the server. */
    static void clearPos(ServerLevel level, int dim, BlockPos pos) {
        if (serverCount == 0 || pos == null) {
            return;
        }
        long pl = pos.asLong();
        ShapeEntry removed = SERVER_SHAPES.remove(new DimPos(dim, pl));
        if (removed != null) {
            serverCount = SERVER_SHAPES.size();
            Mc264Adapter ad = Mc264Adapter.activeAdapter();
            MinecraftServer srv = level != null ? level.getServer() : (ad != null ? ad.server() : null);
            if (ad != null && srv != null && Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
                Mc264CollisionPolicy.broadcastToRemote(ad, srv, encodeShapeFrame(removed.ownerSlot(), dim, pl, 0, null, 0L));
            }
        }
    }

    /**
     * Handles {@link HostCallCodec#HC_SET_BLOCK_SHAPE}.
     * Request (32 + boxCount * 12 B LE):
     * {@code slot:u32, dim:i32, x:i32, y:i32, z:i32, channel_mask:u8, box_count:u8, pad:u16, pick_item_hash:u64, boxes[box_count]}.
     */
    static int handleSetBlockShape(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen < REQ_SHAPE_HDR_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        int channelMask = in[20] & 0xFF;
        int boxCount = in[21] & 0xFF;
        int pad = HostCallCodec.getLe16(in, 22);
        long pickItemHash = HostCallCodec.getLe64(in, 24);
        if (slot < 0 || pad != 0
            || (channelMask & ~HostCallCodec.BLOCK_SHAPE_CH_MASK) != 0
            || boxCount > HostCallCodec.BLOCK_SHAPE_MAX_BOXES
            || (channelMask == 0 && boxCount > 0)
            || inLen != REQ_SHAPE_HDR_BYTES + boxCount * HostCallCodec.BLOCK_SHAPE_BOX_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        short[] boxes = decodeBoxes(in, REQ_SHAPE_HDR_BYTES, boxCount);
        if (boxes == null) {
            out[0] = 0;
            return 1;
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        long posLong = Mc264CollisionPolicy.packPos(x, y, z);
        boolean ok = applyToMap(SERVER_SHAPES, true, slot, dim, posLong, channelMask, boxes, pickItemHash, true);
        if (ok && Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            Mc264CollisionPolicy.broadcastToRemote(
                ad, srv, encodeShapeFrame(slot, dim, posLong, channelMask, boxes, pickItemHash));
        }
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /** Validates and decodes {@code count} 12-byte LE {@code QuarterBox} records into {@code short[count * 6]}. */
    static short[] decodeBoxes(byte[] buf, int off, int count) {
        if (count == 0) {
            return new short[0];
        }
        if (buf == null || count < 0 || count > HostCallCodec.BLOCK_SHAPE_MAX_BOXES
            || off < 0 || buf.length - off < count * HostCallCodec.BLOCK_SHAPE_BOX_BYTES) {
            return null;
        }
        short[] out = new short[count * 6];
        for (int i = 0; i < count; i++) {
            int at = off + i * HostCallCodec.BLOCK_SHAPE_BOX_BYTES;
            short x0 = (short) HostCallCodec.getLe16(buf, at);
            short y0 = (short) HostCallCodec.getLe16(buf, at + 2);
            short z0 = (short) HostCallCodec.getLe16(buf, at + 4);
            short x1 = (short) HostCallCodec.getLe16(buf, at + 6);
            short y1 = (short) HostCallCodec.getLe16(buf, at + 8);
            short z1 = (short) HostCallCodec.getLe16(buf, at + 10);
            if (!isValidBox(x0, y0, z0, x1, y1, z1)) {
                return null;
            }
            int d = i * 6;
            out[d] = x0;
            out[d + 1] = y0;
            out[d + 2] = z0;
            out[d + 3] = x1;
            out[d + 4] = y1;
            out[d + 5] = z1;
        }
        return out;
    }

    /** Returns {@code true} when a quarter-pixel box is inside {@code [-32, 96]} and strictly non-empty. */
    static boolean isValidBox(short x0, short y0, short z0, short x1, short y1, short z1) {
        int lo = HostCallCodec.BLOCK_SHAPE_MIN_COORD;
        int hi = HostCallCodec.BLOCK_SHAPE_MAX_COORD;
        return x0 >= lo && y0 >= lo && z0 >= lo
            && x1 <= hi && y1 <= hi && z1 <= hi
            && x0 < x1 && y0 < y1 && z0 < z1;
    }

    /** Applies an update or clear to {@code map} (package-private for unit tests). */
    static boolean applyToMap(
        ConcurrentHashMap<DimPos, ShapeEntry> map,
        boolean isServer,
        int slot,
        int dim,
        long posLong,
        int channelMask,
        short[] boxes,
        long pickItemHash,
        boolean eagerBuild
    ) {
        DimPos key = new DimPos(dim, posLong);
        boolean hasBoxes = boxes != null && boxes.length > 0;
        if (channelMask == 0 && !hasBoxes && pickItemHash == 0L) {
            if (map.remove(key) != null) {
                updateCount(isServer, map.size());
            }
            return true;
        }
        ShapeEntry prev = map.get(key);
        CachedShape outline = prev != null ? prev.outline() : null;
        CachedShape collision = prev != null ? prev.collision() : null;
        CachedShape raycast = prev != null ? prev.raycast() : null;
        long pick = prev != null ? prev.pickItemHash() : 0L;

        if (channelMask != 0) {
            CachedShape nextShape = hasBoxes ? new CachedShape(boxes) : null;
            if (nextShape != null && eagerBuild) {
                nextShape.shape();
            }
            if ((channelMask & HostCallCodec.BLOCK_SHAPE_CH_OUTLINE) != 0) {
                outline = nextShape;
            }
            if ((channelMask & HostCallCodec.BLOCK_SHAPE_CH_COLLISION) != 0) {
                collision = nextShape;
            }
            if ((channelMask & HostCallCodec.BLOCK_SHAPE_CH_RAYCAST) != 0) {
                raycast = nextShape;
            }
            if (pickItemHash != 0L) {
                pick = pickItemHash;
            } else if (!hasBoxes && outline == null && collision == null && raycast == null) {
                pick = 0L;
            }
        } else {
            // channelMask == 0, empty boxes, non-zero pickItemHash: update pick item only.
            pick = pickItemHash;
        }

        ShapeEntry next = new ShapeEntry(slot, outline, collision, raycast, pick);
        if (next.isEmpty()) {
            if (map.remove(key) != null) {
                updateCount(isServer, map.size());
            }
            return true;
        }
        if (prev == null && map.size() >= HostCallCodec.BLOCK_SHAPE_MAX_ENTRIES) {
            return false;
        }
        map.put(key, next);
        updateCount(isServer, map.size());
        return true;
    }

    /** Test helper applying to the server table without touching {@link Shapes}. */
    static boolean applyServerForTest(int slot, int dim, long posLong, int channelMask, short[] boxes, long pickItemHash) {
        return applyToMap(SERVER_SHAPES, true, slot, dim, posLong, channelMask, boxes, pickItemHash, false);
    }

    static ShapeEntry getServerForTest(int dim, long posLong) {
        return SERVER_SHAPES.get(new DimPos(dim, posLong));
    }

    static ShapeEntry getRemoteForTest(int dim, long posLong) {
        return REMOTE_SHAPES.get(new DimPos(dim, posLong));
    }

    private static void updateCount(boolean isServer, int size) {
        if (isServer) {
            serverCount = size;
        } else {
            remoteCount = size;
        }
    }

    private static VoxelShape buildVoxelShape(short[] boxes) {
        int n = boxes.length / 6;
        if (n <= 0) {
            return Shapes.empty();
        }
        VoxelShape first = boxAt(boxes, 0);
        if (n == 1) {
            return first;
        }
        VoxelShape[] rest = new VoxelShape[n - 1];
        for (int i = 1; i < n; i++) {
            rest[i - 1] = boxAt(boxes, i * 6);
        }
        return Shapes.or(first, rest).optimize();
    }

    private static VoxelShape boxAt(short[] b, int o) {
        return Shapes.box(
            b[o] * INV_UNITS_PER_BLOCK,
            b[o + 1] * INV_UNITS_PER_BLOCK,
            b[o + 2] * INV_UNITS_PER_BLOCK,
            b[o + 3] * INV_UNITS_PER_BLOCK,
            b[o + 4] * INV_UNITS_PER_BLOCK,
            b[o + 5] * INV_UNITS_PER_BLOCK
        );
    }

    private static ShapeEntry lookup(BlockGetter getter, BlockPos pos) {
        if ((serverCount == 0 && remoteCount == 0) || pos == null) {
            return null;
        }
        Level lvl = Mc264CollisionPolicy.levelOf(getter);
        if (lvl == null) {
            return null;
        }
        DimPos dp = new DimPos(Mc264Adapter.dimensionId(lvl), pos.asLong());
        if (lvl.isClientSide() && remoteCount > 0) {
            return REMOTE_SHAPES.get(dp);
        }
        return serverCount > 0 ? SERVER_SHAPES.get(dp) : null;
    }

    /** Returns the cached outline {@link VoxelShape} at {@code (getter, pos)}, or {@code null}. */
    static VoxelShape resolveOutline(BlockGetter getter, BlockPos pos) {
        ShapeEntry e = lookup(getter, pos);
        return (e != null && e.outline() != null) ? e.outline().shape() : null;
    }

    /** Returns the cached collision {@link VoxelShape} at {@code (getter, pos)}, or {@code null}. */
    static VoxelShape resolveCollision(BlockGetter getter, BlockPos pos) {
        ShapeEntry e = lookup(getter, pos);
        return (e != null && e.collision() != null) ? e.collision().shape() : null;
    }

    /** Returns the cached raycast/interaction {@link VoxelShape} at {@code (getter, pos)}, or {@code null}. */
    static VoxelShape resolveRaycast(BlockGetter getter, BlockPos pos) {
        ShapeEntry e = lookup(getter, pos);
        return (e != null && e.raycast() != null) ? e.raycast().shape() : null;
    }

    /** Resolves the per-position {@code getCloneItemStack} override, or {@code null} when unset. */
    static ItemStack resolveCloneItem(LevelReader level, BlockPos pos) {
        if ((serverCount == 0 && remoteCount == 0) || pos == null) {
            return null;
        }
        ShapeEntry e = lookup(level, pos);
        if (e == null || e.pickItemHash() == 0L) {
            return null;
        }
        return Mc264CraftBlockOps.resolveCloneItem(e.pickItemHash());
    }

    // ---- MBS1 S2C sync ----

    /** Encodes one {@link HostCallCodec#MBS1_BLOCK_SHAPE_SET} frame. */
    static byte[] encodeShapeFrame(int slot, int dim, long posLong, int channelMask, short[] boxes, long pickItemHash) {
        int count = boxes != null ? boxes.length / 6 : 0;
        byte[] b = new byte[MBS1_HEADER_BYTES + MBS1_SHAPE_HDR_BYTES + count * HostCallCodec.BLOCK_SHAPE_BOX_BYTES];
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(b, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(b, 6, HostCallCodec.MBS1_BLOCK_SHAPE_SET);
        HostCallCodec.putLe32(b, 8, slot);
        HostCallCodec.putLe32(b, 12, dim);
        HostCallCodec.putLe64(b, 16, posLong);
        b[24] = (byte) (channelMask & 0xFF);
        b[25] = (byte) (count & 0xFF);
        HostCallCodec.putLe16(b, 26, 0);
        HostCallCodec.putLe64(b, 28, pickItemHash);
        for (int i = 0; i < count; i++) {
            int s = i * 6;
            int at = MBS1_HEADER_BYTES + MBS1_SHAPE_HDR_BYTES + i * HostCallCodec.BLOCK_SHAPE_BOX_BYTES;
            HostCallCodec.putLe16(b, at, boxes[s]);
            HostCallCodec.putLe16(b, at + 2, boxes[s + 1]);
            HostCallCodec.putLe16(b, at + 4, boxes[s + 2]);
            HostCallCodec.putLe16(b, at + 6, boxes[s + 3]);
            HostCallCodec.putLe16(b, at + 8, boxes[s + 4]);
            HostCallCodec.putLe16(b, at + 10, boxes[s + 5]);
        }
        return b;
    }

    /** Applies an incoming {@link HostCallCodec#MBS1_BLOCK_SHAPE_SET} frame on a remote client. */
    static boolean onClientFrame(byte[] data, boolean eagerBuild) {
        if (data == null || data.length < MBS1_HEADER_BYTES + MBS1_SHAPE_HDR_BYTES) {
            return false;
        }
        int slot = HostCallCodec.getLe32(data, 8);
        int dim = HostCallCodec.getLe32(data, 12);
        long posLong = HostCallCodec.getLe64(data, 16);
        int channelMask = data[24] & 0xFF;
        int count = data[25] & 0xFF;
        int pad = HostCallCodec.getLe16(data, 26);
        long pickItemHash = HostCallCodec.getLe64(data, 28);
        if (slot < 0 || pad != 0
            || (channelMask & ~HostCallCodec.BLOCK_SHAPE_CH_MASK) != 0
            || count > HostCallCodec.BLOCK_SHAPE_MAX_BOXES
            || (channelMask == 0 && count > 0)
            || data.length != MBS1_HEADER_BYTES + MBS1_SHAPE_HDR_BYTES + count * HostCallCodec.BLOCK_SHAPE_BOX_BYTES) {
            return false;
        }
        short[] boxes = decodeBoxes(data, MBS1_HEADER_BYTES + MBS1_SHAPE_HDR_BYTES, count);
        if (boxes == null) {
            return false;
        }
        return applyToMap(REMOTE_SHAPES, false, slot, dim, posLong, channelMask, boxes, pickItemHash, eagerBuild);
    }

    /** Sends all active server-side dynamic block shapes to a newly joined remote {@code player}. */
    static void syncAllToPlayer(ServerPlayer player) {
        if (serverCount == 0 || player == null || player.connection == null) {
            return;
        }
        var type = MarrowPayload.typeFor(HostCallCodec.CHANNEL_BLOCK_SYNC);
        for (Map.Entry<DimPos, ShapeEntry> me : SERVER_SHAPES.entrySet()) {
            DimPos dp = me.getKey();
            ShapeEntry e = me.getValue();
            CachedShape o = e.outline();
            CachedShape c = e.collision();
            CachedShape r = e.raycast();
            boolean sentPick = false;
            if (o != null) {
                int mask = HostCallCodec.BLOCK_SHAPE_CH_OUTLINE;
                if (c != null && (c == o || Arrays.equals(c.boxes, o.boxes))) {
                    mask |= HostCallCodec.BLOCK_SHAPE_CH_COLLISION;
                    c = null;
                }
                if (r != null && (r == o || Arrays.equals(r.boxes, o.boxes))) {
                    mask |= HostCallCodec.BLOCK_SHAPE_CH_RAYCAST;
                    r = null;
                }
                player.connection.send(new ClientboundCustomPayloadPacket(
                    new MarrowPayload(type, encodeShapeFrame(e.ownerSlot(), dp.dim(), dp.posLong(), mask, o.boxes, e.pickItemHash()))));
                sentPick = true;
            }
            if (c != null) {
                int mask = HostCallCodec.BLOCK_SHAPE_CH_COLLISION;
                if (r != null && (r == c || Arrays.equals(r.boxes, c.boxes))) {
                    mask |= HostCallCodec.BLOCK_SHAPE_CH_RAYCAST;
                    r = null;
                }
                player.connection.send(new ClientboundCustomPayloadPacket(
                    new MarrowPayload(type, encodeShapeFrame(e.ownerSlot(), dp.dim(), dp.posLong(), mask, c.boxes, sentPick ? 0L : e.pickItemHash()))));
                sentPick = true;
            }
            if (r != null) {
                player.connection.send(new ClientboundCustomPayloadPacket(
                    new MarrowPayload(type, encodeShapeFrame(e.ownerSlot(), dp.dim(), dp.posLong(), HostCallCodec.BLOCK_SHAPE_CH_RAYCAST, r.boxes, sentPick ? 0L : e.pickItemHash()))));
                sentPick = true;
            }
            if (!sentPick && e.pickItemHash() != 0L) {
                player.connection.send(new ClientboundCustomPayloadPacket(
                    new MarrowPayload(type, encodeShapeFrame(e.ownerSlot(), dp.dim(), dp.posLong(), 0, null, e.pickItemHash()))));
            }
        }
    }
}
