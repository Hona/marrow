package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Client-only Minecraft {@code 26.4.1} hooks for {@code MultiPlayerGameMode}:
 * Creative instant-break prediction deferral for {@code HOOK_BLOCK_ATTACK} blocks
 * and active mining-progress mirroring ({@code WorldRead.break_progress}).
 */
public final class Mc264BlockOpsClient {
    private static boolean lastActive;
    private static int lastX;
    private static int lastY;
    private static int lastZ;
    private static int lastProgressBits;

    private Mc264BlockOpsClient() {}

    static void installLookup() {
        Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
            @Override
            public Level levelForDim(int dim) {
                Minecraft mc = Minecraft.getInstance();
                ClientLevel lvl = mc != null ? mc.level : null;
                if (lvl == null || Mc264Adapter.dimensionId(lvl) != dim) {
                    return null;
                }
                return lvl;
            }

            @Override
            public Player localPlayer() {
                Minecraft mc = Minecraft.getInstance();
                return mc != null ? mc.player : null;
            }

            @Override
            public boolean isClientThread() {
                Minecraft mc = Minecraft.getInstance();
                return mc != null && mc.isSameThread();
            }
        });
    }

    /**
     * Head-veto hook on {@code MultiPlayerGameMode.destroyBlock(BlockPos)}.
     * When a Creative player left-clicks a {@code MarrowBlockRef} while {@link HostAbi#HOOK_BLOCK_ATTACK}
     * is active (or a block declares {@code BLK_ATTACK_INTERACT}), skips local client-side break
     * prediction so the block never flicker-breaks; {@code startDestroyBlock} still transmits
     * {@code START_DESTROY_BLOCK} to the server, which either cancels or confirms the break.
     */
    public static boolean shouldDeferClientDestroyBlock(Minecraft mc, BlockPos pos) {
        if (mc == null || pos == null) {
            return false;
        }
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || !player.getAbilities().instabuild) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        Block block = state.getBlock();
        if (!(block instanceof MarrowBlockBases.MarrowBlockRef)) {
            return false;
        }
        if (ad.isAttackInteractBlock(block)) {
            return true;
        }
        return (ad.runtime().activeHooksMask() & HostAbi.HOOK_BLOCK_ATTACK) != 0L;
    }

    /**
     * Tail hook on {@code MultiPlayerGameMode.{tick,startDestroyBlock,continueDestroyBlock,stopDestroyBlock}}.
     * Publishes {@code MWM1_OP_BREAK_PROGRESS_SET} only when the tuple changes.
     */
    public static void onClientDestroyProgress(boolean isDestroying, BlockPos pos, float progress) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        boolean active = isDestroying && pos != null && Float.isFinite(progress) && progress > 0.0f;
        int x = active ? pos.getX() : 0;
        int y = active ? pos.getY() : 0;
        int z = active ? pos.getZ() : 0;
        float clamped = active ? Math.clamp(progress, 0.0f, 1.0f) : 0.0f;
        int bits = active ? Float.floatToRawIntBits(clamped) : 0;
        if (active == lastActive && x == lastX && y == lastY && z == lastZ && bits == lastProgressBits) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt.publishBreakProgress(active, x, y, z, clamped)) {
            lastActive = active;
            lastX = x;
            lastY = y;
            lastZ = z;
            lastProgressBits = bits;
        }
    }

    static void resetBreakProgress(HostCoreRuntime rt) {
        if (lastActive && rt != null && !rt.isShutdown()) {
            rt.clearBreakProgressMirror();
        }
        lastActive = false;
        lastX = 0;
        lastY = 0;
        lastZ = 0;
        lastProgressBits = 0;
    }
}