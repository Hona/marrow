package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WorldGenCodec;
import com.marrow.hostcore.WorldMetaCodec;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Unit;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Least-privilege {@code WorldWrite.set_sign_text} handler (no {@code .Admin} or
 * {@code BE_NBT_ALLOW_OPERATOR} required). Writes strictly plain {@link Component#literal} text
 * with no JSON parsing, click/hover events, selectors, or operator NBT.
 *
 * <p>Safe in normal server hooks (including immediately after a queued {@code set_block} or
 * {@code fill_box} via FIFO {@link PlayerOpsCodec#SUB_SET_SIGN_TEXT}), in {@code HOOK_CHUNK_GEN}
 * (promoting {@link LevelChunk} or loaded neighbor without {@code setChanged()} or
 * {@code sendBlockUpdated()}), and in {@code HOOK_CHUNK_DECORATE} (worker-thread
 * {@code ProtoChunk} or writable {@code WorldGenRegion} neighbor).
 */
final class Mc264SignOps {
    private Mc264SignOps() {}

    /** Returns {@code true} when {@code state} is a standing, wall, or hanging sign block. */
    static boolean isSignBlockState(BlockState state) {
        return state != null && state.getBlock() instanceof SignBlock;
    }

    /**
     * Returns a copy of {@code cur} with {@code line} replaced in both unfiltered and filtered
     * messages by a plain, unstyled literal component, preserving all other lines (including their
     * existing filtered messages), dye color, and glowing state.
     *
     * <p>Constructs {@link SignText} directly instead of calling {@link SignText#asMutable()},
     * because in Minecraft 26.4.1 {@code SignText.Mutable(SignText)} initializes
     * {@code filteredMessages} from {@code messages} and would drop filtering on untouched lines.
     */
    static SignText withPlainLine(SignText cur, int line, String text) {
        SignText base = cur != null ? cur : SignText.EMPTY;
        List<Component> rawSrc = base.getMessages(false);
        List<Component> filtSrc = base.getMessages(true);
        Component[] raw = new Component[SignText.LINES];
        Component[] filt = new Component[SignText.LINES];
        for (int i = 0; i < SignText.LINES; i++) {
            Component r = (rawSrc != null && i < rawSrc.size() && rawSrc.get(i) != null)
                ? rawSrc.get(i)
                : CommonComponents.EMPTY;
            Component f = (filtSrc != null && i < filtSrc.size() && filtSrc.get(i) != null)
                ? filtSrc.get(i)
                : r;
            raw[i] = r;
            filt[i] = f;
        }
        Component plain = text.isEmpty() ? CommonComponents.EMPTY : Component.literal(text);
        raw[line] = plain;
        filt[line] = plain;
        return new SignText(List.of(raw), List.of(filt), base.getColor(), base.hasGlowingText());
    }

    /**
     * Writes {@code updated} onto {@code slot} without invoking {@code SignBlockEntity.markUpdated()}
     * (which calls {@code setChanged()} and dereferences {@code this.level.sendBlockUpdated} without
     * a null check). Preserves the opposite face, {@code isWaxed}, and any extra
     * {@link BlockEntity#components()} without reflection.
     */
    static void setTextWithoutNotify(SignBlockEntity sign, SignText updated, SignTextSlot slot) {
        DataComponentMap savedExtra = sign.components();
        SignText frontText = slot == SignTextSlot.FRONT ? updated : sign.getText(SignTextSlot.FRONT);
        SignText backText = slot == SignTextSlot.BACK ? updated : sign.getText(SignTextSlot.BACK);
        DataComponentMap.Builder builder = DataComponentMap.builder();
        builder.set(DataComponents.SIGN_TEXT_FRONT, frontText != null ? frontText : SignText.EMPTY);
        builder.set(DataComponents.SIGN_TEXT_BACK, backText != null ? backText : SignText.EMPTY);
        if (sign.isWaxed()) {
            builder.set(DataComponents.WAXED, Unit.INSTANCE);
        }
        sign.applyComponents(builder.build(), DataComponentPatch.EMPTY);
        sign.setComponents(savedExtra);
    }

    /**
     * Applies one plain-text line to a {@link SignBlockEntity} (including
     * {@code HangingSignBlockEntity}) at {@code pos} inside {@code chunk}, returning the updated
     * block entity or {@code null} if absent or removed. Overwrites waxed signs and keeps them
     * waxed.
     */
    static SignBlockEntity applySignTextToChunk(
        ServerLevel lvl,
        ChunkAccess chunk,
        BlockPos pos,
        boolean front,
        int line,
        String text,
        boolean notifyLevel
    ) {
        if (chunk == null || pos == null || text == null || line < 0 || line >= SignText.LINES) {
            return null;
        }
        BlockEntity be = Mc264StagedChunkGen.getOrCreateBlockEntity(chunk, pos);
        if (!(be instanceof SignBlockEntity sign) || sign.isRemoved()) {
            return null;
        }
        SignTextSlot slot = front ? SignTextSlot.FRONT : SignTextSlot.BACK;
        SignText updated = withPlainLine(sign.getText(slot), line, text);
        if (notifyLevel) {
            if (sign.getLevel() != null) {
                // Calls setChanged() and level.sendBlockUpdated(pos, state, state, 3).
                sign.setText(updated, slot);
            } else {
                setTextWithoutNotify(sign, updated, slot);
                sign.setChanged();
                if (lvl != null) {
                    BlockState state = chunk.getBlockState(pos);
                    lvl.sendBlockUpdated(pos, state, state, Block.UPDATE_ALL);
                }
            }
        } else {
            setTextWithoutNotify(sign, updated, slot);
            chunk.markUnsaved();
        }
        return sign;
    }

    private static boolean hasValidFraming(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < WorldGenCodec.SET_SIGN_TEXT_CMD_HDR_BYTES
            || off > buf.length - len) {
            return false;
        }
        int frontByte = buf[off + 24] & 0xFF;
        if (frontByte > 1 || buf[off + 25] != 0 || buf[off + 26] != 0 || buf[off + 27] != 0) {
            return false;
        }
        int slen = PlayerOpsCodec.le32(buf, off + 32);
        return slen >= 0
            && slen <= WorldMetaCodec.SIGN_LINE_MAX_BYTES
            && WorldGenCodec.SET_SIGN_TEXT_CMD_HDR_BYTES + slen == len;
    }

    /**
     * Handles synchronous {@link WorldGenCodec#SYNC_OP_SET_SIGN_TEXT}.
     *
     * <p>Returns {@code -1} on malformed framing, or {@code 1} with {@code out[0]} set to
     * {@link WorldGenCodec#SET_SIGN_TEXT_REJECTED}, {@link WorldGenCodec#SET_SIGN_TEXT_APPLIED},
     * or {@link WorldGenCodec#SET_SIGN_TEXT_QUEUE} (when a pending {@code CMD_SET_BLOCK} or
     * {@code CMD_BLOCK_BATCH} at {@code (dim, x, y, z)} places a sign and the runtime should push
     * {@link PlayerOpsCodec#SUB_SET_SIGN_TEXT} behind it in FIFO order).
     */
    static int syncSetSignText(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        out[0] = WorldGenCodec.SET_SIGN_TEXT_REJECTED;
        if (!hasValidFraming(in, 0, inLen)) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 8);
        int x = PlayerOpsCodec.le32(in, 12);
        int y = PlayerOpsCodec.le32(in, 16);
        int z = PlayerOpsCodec.le32(in, 20);
        boolean front = in[24] == 1;
        int line = PlayerOpsCodec.le32(in, 28);
        int slen = PlayerOpsCodec.le32(in, 32);
        if (line < 0 || line >= WorldMetaCodec.SIGN_LINES) {
            return 1;
        }
        String text = WorldGenCodec.decodeValidSignTextLine(in, WorldGenCodec.SET_SIGN_TEXT_CMD_HDR_BYTES, slen);
        if (text == null || adapter == null || adapter.isServerStoppingOrStopped()) {
            return 1;
        }

        if (Mc264StagedChunkGen.active() != null) {
            ServerLevel lvl = Mc264StagedChunkGen.resolveLevel(adapter, dim);
            if (lvl == null) {
                return 1;
            }
            BlockPos pos = new BlockPos(x, y, z);
            if (!lvl.isInValidBounds(pos)) {
                return 1;
            }
            ChunkAccess chunk = Mc264StagedChunkGen.resolveWritableChunk(adapter, lvl, x >> 4, z >> 4);
            if (chunk == null) {
                return 1;
            }
            SignBlockEntity updated = applySignTextToChunk(lvl, chunk, pos, front, line, text, false);
            if (updated != null) {
                out[0] = WorldGenCodec.SET_SIGN_TEXT_APPLIED;
            }
            return 1;
        }

        if (srv == null || !srv.isSameThread()) {
            return 1;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) {
            return 1;
        }
        int cx = x >> 4;
        int cz = z >> 4;
        LevelChunk activeTarget = adapter.activeChunkGenTarget();
        LevelChunk chunk = null;
        boolean isActiveTarget = false;
        if (activeTarget != null && !activeTarget.isEmpty() && activeTarget.getLevel() == lvl) {
            ChunkPos tp = activeTarget.getPos();
            if (tp.x() == cx && tp.z() == cz) {
                chunk = activeTarget;
                isActiveTarget = true;
            }
        }
        ServerChunkCache cs = lvl.getChunkSource();
        if (chunk == null) {
            if (cs == null) {
                return 1;
            }
            LevelChunk loaded = cs.getChunkNow(cx, cz);
            if (loaded == null || loaded.isEmpty()) {
                return 1;
            }
            chunk = loaded;
        }

        HostCoreRuntime rt = adapter.runtime();
        long pending = rt != null ? rt.findPendingBlockWrite(dim, x, y, z) : -1L;
        if (pending != -1L) {
            BlockState pendingState = adapter.resolveBlockStateQuiet((int) pending);
            if (isSignBlockState(pendingState)) {
                out[0] = WorldGenCodec.SET_SIGN_TEXT_QUEUE;
            }
            return 1;
        }

        boolean inChunkGen = activeTarget != null;
        SignBlockEntity updated = applySignTextToChunk(lvl, chunk, pos, front, line, text, !inChunkGen);
        if (updated == null) {
            return 1;
        }
        if (inChunkGen && cs != null && (!isActiveTarget || adapter.activeChunkGenNotifyClients())) {
            cs.blockChanged(pos);
        }
        adapter.syncServerSignAfterWrite(dim, x, y, z, updated);
        out[0] = WorldGenCodec.SET_SIGN_TEXT_APPLIED;
        return 1;
    }

    /**
     * Handles FIFO-queued {@link PlayerOpsCodec#SUB_SET_SIGN_TEXT} on the server thread after a
     * same-hook {@code CMD_SET_BLOCK} or {@code CMD_BLOCK_BATCH} has placed the sign.
     */
    static boolean handleSetSignText(Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (!hasValidFraming(payload, offset, length)) {
            return false;
        }
        int dim = PlayerOpsCodec.le32(payload, offset + 8);
        int x = PlayerOpsCodec.le32(payload, offset + 12);
        int y = PlayerOpsCodec.le32(payload, offset + 16);
        int z = PlayerOpsCodec.le32(payload, offset + 20);
        boolean front = payload[offset + 24] == 1;
        int line = PlayerOpsCodec.le32(payload, offset + 28);
        int slen = PlayerOpsCodec.le32(payload, offset + 32);
        if (line < 0 || line >= WorldMetaCodec.SIGN_LINES) {
            return false;
        }
        String text = WorldGenCodec.decodeValidSignTextLine(
            payload, offset + WorldGenCodec.SET_SIGN_TEXT_CMD_HDR_BYTES, slen);
        if (text == null || adapter == null) {
            return false;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            return false;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) {
            return false;
        }
        int cx = x >> 4;
        int cz = z >> 4;
        LevelChunk activeTarget = adapter.activeChunkGenTarget();
        LevelChunk chunk = null;
        boolean isActiveTarget = false;
        if (activeTarget != null && !activeTarget.isEmpty() && activeTarget.getLevel() == lvl) {
            ChunkPos tp = activeTarget.getPos();
            if (tp.x() == cx && tp.z() == cz) {
                chunk = activeTarget;
                isActiveTarget = true;
            }
        }
        ServerChunkCache cs = lvl.getChunkSource();
        if (chunk == null && cs != null) {
            LevelChunk loaded = cs.getChunkNow(cx, cz);
            if (loaded != null && !loaded.isEmpty()) {
                chunk = loaded;
            }
        }
        if (chunk == null) {
            // Chunk unloaded before queued command drained; drop any optimistic mirror entry.
            adapter.removeServerSignAfterWrite(dim, x, y, z);
            return true;
        }
        boolean inChunkGen = activeTarget != null;
        SignBlockEntity updated = applySignTextToChunk(lvl, chunk, pos, front, line, text, !inChunkGen);
        if (updated == null) {
            adapter.removeServerSignAfterWrite(dim, x, y, z);
            return true;
        }
        if (inChunkGen && cs != null && (!isActiveTarget || adapter.activeChunkGenNotifyClients())) {
            cs.blockChanged(pos);
        }
        adapter.syncServerSignAfterWrite(dim, x, y, z, updated);
        return true;
    }
}
