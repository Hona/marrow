package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/**
 * Unit tests for Pillar H PR 3: {@code TBL_FLUID} + {@code MFLX} v1 parsing, additive
 * {@code MBLX}/{@code ENT_*}/{@code BlockFacts}/{@code TOOL_CHECK}/{@code PARTICLE_FLAG}/
 * {@code COMBAT_FLAG}/{@code PLAYER_FLAG} constants, {@code level_event} allowlist, and
 * (with full runtime CP) 4-way {@code north/east/south/west} rotation/mirroring and
 * {@code MarrowPlainEntity} non-living hierarchy.
 */
public final class Mc264PillarHPr3Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static int checks;

    private Mc264PillarHPr3Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        testConstants();
        testFluidAndMflxParse();

        ClassLoader cl = Mc264PillarHPr3Test.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) { hasRuntime = false; break; }
        }
        if (hasRuntime) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            testFourWayRotateMirror();
            check(!net.minecraft.world.entity.LivingEntity.class.isAssignableFrom(MarrowPlainEntity.class),
                "MarrowPlainEntity must not extend LivingEntity");
            System.out.println("[Mc264PillarHPr3Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarHPr3Test] PASS (" + checks + " checks, bootstrap skipped)");
        }
    }

    private static void testConstants() {
        check(McntDefs.MCNT_MFLX_DIR_EXT_OFF == 0x0CC, "MFLX dir ext off == 0x0CC");
        check(McntDefs.MCNT_FLAG_FLUID_EXTRAS == (1 << 15), "MCNT_FLAG_FLUID_EXTRAS == 1<<15");
        check(McntDefs.ENT_NON_LIVING == (1 << 7) && McntDefs.ENT_NO_PHYSICS == (1 << 8) && McntDefs.ENT_INVULNERABLE == (1 << 9),
            "ENT_* bits 7..9");
        check(McntDefs.MBLX_FLAGS_MASK == (1 << 18) - 1, "MBLX_FLAGS_MASK 18 bits");
        check(BlockFactsCodec.BLOCK_STURDY_DOWN == (1 << 15) && BlockFactsCodec.BLOCK_CONNECT_EXCEPTION == (1 << 23),
            "BlockFacts sturdy/center/exception bits 15..23");
        check(HostCallCodec.TOOL_CHECK_FAST_TOOL == 16 && HostCallCodec.TOOL_CHECK_DAMAGE_MASK == 0xFF00,
            "TOOL_CHECK_FAST_TOOL & damage mask");
        check(ServerEventCodec.PARTICLE_FLAG_BLOCK == (1 << 2), "PARTICLE_FLAG_BLOCK bit 2");
        check(HostCoreRuntime.COMBAT_FLAG_ITEM_ENTITY == (1 << 8), "COMBAT_FLAG_ITEM_ENTITY bit 8");
        check(HostCoreRuntime.EXT_HOOK_ID_CLIENT_BLOCK_BREAK == 9, "EXT_HOOK_ID_CLIENT_BLOCK_BREAK == 9");
        check(PlayerInvSync.PLAYER_FLAG_LEFT_HANDED == (1 << 14), "PLAYER_FLAG_LEFT_HANDED bit 14");
        check(Mc264BlockExtras.isAllowedLevelEvent(2001) && Mc264BlockExtras.isAllowedLevelEvent(1009), "level_event allows 2001/1009");
        check(!Mc264BlockExtras.isAllowedLevelEvent(9999), "level_event rejects 9999");
        check((Mc264BlockExtras.SET_BLOCK_FLAGS_MASK & (2 | 16)) == (2 | 16), "set_block_flags allows 2|16");
    }

    private static void testFluidAndMflxParse() {
        String id = "decorative_blocks:thatch";
        String still = "decorative_blocks:block/thatch_still";
        byte[] idB = id.getBytes(StandardCharsets.UTF_8);
        byte[] stB = still.getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = idB.length + stB.length;
        int tblOff = (poolOff + poolLen + 7) & ~7;
        int mflxOff = (tblOff + McntDefs.STRIDE_FLUID + 7) & ~7;
        int total = mflxOff + McntDefs.MFLX_HEADER_BYTES + McntDefs.STRIDE_FLUID_EXTRAS;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntDefs.MCNT_FLAG_FLUID_EXTRAS);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        System.arraycopy(idB, 0, raw, poolOff, idB.length);
        System.arraycopy(stB, 0, raw, poolOff + idB.length, stB.length);
        int fDir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_FLUID * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(fDir, tblOff);
        bb.putInt(fDir + 4, 1);
        bb.putInt(fDir + 8, McntDefs.STRIDE_FLUID);
        bb.putInt(McntDefs.MCNT_MFLX_DIR_EXT_OFF, mflxOff);

        long h = Xxh64.hash(id);
        bb.putLong(tblOff, h);
        bb.putInt(tblOff + 8, 0);
        bb.putInt(tblOff + 12, idB.length);
        bb.putInt(tblOff + 16, 0xAC8D08FF);
        bb.putInt(tblOff + 20, 200);
        bb.putInt(tblOff + 24, 2000);
        bb.putInt(tblOff + 28, 300000);

        bb.putInt(mflxOff, McntDefs.MFLX_MAGIC);
        bb.putInt(mflxOff + 4, 1);
        bb.putInt(mflxOff + 8, McntDefs.STRIDE_FLUID_EXTRAS);
        bb.putInt(mflxOff + 12, McntDefs.MFLX_VERSION);
        int rec = mflxOff + McntDefs.MFLX_HEADER_BYTES;
        bb.putLong(rec, h);
        bb.putInt(rec + 24, idB.length);
        bb.putInt(rec + 28, stB.length);
        bb.putInt(rec + 48, McntDefs.MFLX_NO_BUCKET_PICKUP | McntDefs.MFLX_DRAPE_DOWN_ONLY);
        raw[rec + 52] = 2;
        raw[rec + 53] = 4;
        bb.putShort(rec + 54, (short) 8);
        bb.putFloat(rec + 56, 100.0f);
        bb.putFloat(rec + 60, 0.2f);
        bb.putInt(rec + 64, 0xAC8D08FF);
        bb.putFloat(rec + 68, 0.25f);
        bb.putFloat(rec + 72, 1.0f);
        bb.putShort(rec + 76, (short) 60);
        bb.putShort(rec + 78, (short) 80);

        McntDefs.FluidDef[] defs = McntDefs.parseFluids(raw, 0);
        check(defs.length == 1 && defs[0].id().equals(id) && defs[0].density() == 200, "TBL_FLUID decoded");
        McntDefs.FluidExtras ex = defs[0].extras();
        check(ex.stillTex().equals(still) && ex.slopeFindDist() == 2 && ex.dropOff() == 4 && ex.tickDelay() == 8, "MFLX flow fields");
        check(ex.fireIgnite() == 60 && ex.fireBurn() == 80 && ex.hasFlag(McntDefs.MFLX_DRAPE_DOWN_ONLY), "MFLX fire & drape flags");

        raw[rec + 53] = 0;
        boolean rejected = false;
        try { McntDefs.parseFluids(raw, 0); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "MFLX rejects dropOff == 0");
    }

    private static void testFourWayRotateMirror() {
        BlockState s = Blocks.OAK_FENCE.defaultBlockState().setValue(BlockStateProperties.NORTH, Boolean.TRUE);
        BlockState r90 = Mc264BlockExtras.rotateFourWay(s, Rotation.CLOCKWISE_90);
        check(!r90.getValue(BlockStateProperties.NORTH) && r90.getValue(BlockStateProperties.EAST), "rotate CW90 N->E");
        BlockState m = Mc264BlockExtras.mirrorFourWay(s, Mirror.LEFT_RIGHT);
        check(!m.getValue(BlockStateProperties.NORTH) && m.getValue(BlockStateProperties.SOUTH), "mirror LR N->S");
    }
}