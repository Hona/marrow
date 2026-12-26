package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Msh2ShapeReader;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.NestMembersAttribute;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongToIntFunction;
import java.util.function.Predicate;
import java.util.zip.CRC32;
import net.minecraft.SharedConstants;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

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

    public static void main(String[] args) throws Exception {
        testConstants();
        testFluidAndMflxParse();
        testBlockBasesEntityInsideBytecode();

        ClassLoader cl = Mc264PillarHPr3Test.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) { hasRuntime = false; break; }
        }
        if (hasRuntime) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            testFourWayRotateMirror();
            testBlockExtrasDescKeyAndClientLanguage();
            testBlockExtrasOffsetTypeDynamicShape();
            testBlockExtrasSkylightDampenWhenActive();
            EntityInsideRuntime.run();
            testAnimatedGuiSpriteFrameDims();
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
        check(McntDefs.MBLX_FLAGS_MASK == 0xFFFF_FFFF, "MBLX_FLAGS_MASK 32 bits");
        check(McntDefs.MBLX_FLAGS_HI_MASK == 7, "MBLX_FLAGS_HI_MASK matches assigned high bits");
        check(McntDefs.MBLX_VERSION == 1 && McntDefs.STRIDE_BLOCK_EXTRAS == 48, "MBLX v1 48B");
        check(McntDefs.MBLX_VERSION_V2 == 2 && McntDefs.STRIDE_BLOCK_EXTRAS_V2 == 56, "MBLX v2 56B");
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
        check(!MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_BUTTON, true), "button base never collides");
        check(!MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_STANDING_SIGN, true), "standing sign base never collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_WALL, false), "wall base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_FENCE, false), "fence base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_FENCE_GATE, false), "fence gate base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_PANE, false), "pane base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_WALL_HANGING_SIGN, false), "wall hanging sign base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_SKULL, false), "skull base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_PILLAR, true)
            && !MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_PILLAR, false), "pillar base follows props collision");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_FALLING, true)
            && !MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_FALLING, false), "falling base follows props collision");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_CHEST, true)
            && !MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_CHEST, false), "chest base follows props collision");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_SHULKER_BOX, true)
            && !MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_SHULKER_BOX, false), "shulker base follows props collision");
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

        // Issue #961: MFLX still_tex/flow_tex map to ResourceManager PNG paths for MSPR publishing.
        McntDefs.FluidExtras tcEx = new McntDefs.FluidExtras(
            Xxh64.hash("tconstruct:ichor"), 0L, 0L,
            "tconstruct:block/fluid/slime/ichor/still",
            "tconstruct:block/fluid/slime/ichor/flowing_inverted",
            "", McntDefs.MFLX_NO_TINT | McntDefs.MFLX_INVERTED_FLOW,
            2, 2, 30, 100.0f, 0.0f, 0, 0.25f, 1.0f, 0, 0);
        McntDefs.FluidExtras badEx = new McntDefs.FluidExtras(
            Xxh64.hash("demo:bad"), 0L, 0L,
            "nocolon", "demo:block/../escape", "", 0,
            4, 1, 5, 100.0f, 1.0f, 0, 0.25f, 1.0f, 0, 0);
        McntDefs.FluidDef[] sampleDefs = new McntDefs.FluidDef[] {
            new McntDefs.FluidDef(0, "tconstruct:ichor", tcEx.fluidHash(), 0xFFFF_FFFF, -1600, 10000, 1_000_000, 0, true, 0, tcEx),
            new McntDefs.FluidDef(1, "demo:plain", Xxh64.hash("demo:plain"), 0x1122_33FF, 1000, 1000, 300_000, 0, false, 0, McntDefs.FluidExtras.DEFAULT),
            new McntDefs.FluidDef(2, "demo:bad", badEx.fluidHash(), 0xFFFF_FFFF, 1000, 1000, 300_000, 0, false, 0, badEx),
        };
        check(tcEx.hasFlag(McntDefs.MFLX_NO_TINT), "MFLX_NO_TINT flag");
        check(Mc264HostAssets.mflxFluidTextureIds(sampleDefs).equals(List.of(
            "tconstruct:textures/block/fluid/slime/ichor/still.png",
            "tconstruct:textures/block/fluid/slime/ichor/flowing_inverted.png"
        )), "mflxFluidTextureIds resolves valid MFLX sprites and skips empty/invalid");
        check(Mc264HostAssets.mflxFluidTextureIds(null).isEmpty(), "mflxFluidTextureIds null safe");

        raw[rec + 53] = 0;
        boolean rejected = false;
        try { McntDefs.parseFluids(raw, 0); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "MFLX rejects dropOff == 0");
    }

    private static void testAnimatedGuiSpriteFrameDims() throws Exception {
        ClassLoader cl = Mc264PillarHPr3Test.class.getClassLoader();
        // Real 26.4.1 animated GUI sprites (square and non-square) and static heart sprite.
        check(readJarAnimDims(cl, "assets/minecraft/textures/gui/sprites/hud/locator_bar_arrow_down.png")
            == com.marrow.hostcore.HostAssetsCodec.packFrameDims(7, 5), "locator_bar_arrow_down -> 7x5");
        check(readJarAnimDims(cl, "assets/minecraft/textures/gui/sprites/icon/music_notes.png")
            == com.marrow.hostcore.HostAssetsCodec.packFrameDims(16, 16), "music_notes -> 16x16");
        check(readJarAnimDims(cl, "assets/minecraft/textures/gui/sprites/realm_status/expires_soon.png")
            == com.marrow.hostcore.HostAssetsCodec.packFrameDims(10, 28), "expires_soon -> 10x28");
        check(readJarAnimDims(cl, "assets/minecraft/textures/gui/sprites/widget/loading.png")
            == com.marrow.hostcore.HostAssetsCodec.packFrameDims(5, 2), "loading -> 5x2");
        try (java.io.InputStream in = cl.getResourceAsStream("assets/minecraft/textures/gui/sprites/hud/heart/full.png")) {
            check(in != null, "heart/full.png present in 26.4.1 jar");
            byte[] heart = in.readAllBytes();
            check(com.marrow.hostcore.HostAssetsCodec.peekPngDimensions(heart) == ((9L << 32) | 9L), "heart/full.png is 9x9");
            check(Mc264HostAssets.computeAnimatedFrameDims(null, heart) == 0, "null anim -> 0");
            // Single-frame 9x9 animation returns 0 (no crop needed).
            var single = new net.minecraft.client.resources.metadata.animation.AnimationMetadataSection(
                Optional.empty(), Optional.of(9), Optional.of(9), 1, false);
            check(Mc264HostAssets.computeAnimatedFrameDims(single, heart) == 0, "single-frame -> 0");
            // Non-divisible frame size returns 0.
            var bad = new net.minecraft.client.resources.metadata.animation.AnimationMetadataSection(
                Optional.empty(), Optional.of(4), Optional.of(4), 1, false);
            check(Mc264HostAssets.computeAnimatedFrameDims(bad, heart) == 0, "non-divisible -> 0");
            // Multi-column 2x2 animated grid (18x18 with 9x9 frames).
            byte[] grid18 = new byte[] {
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
                0, 0, 0, 13, 'I', 'H', 'D', 'R',
                0, 0, 0, 18, 0, 0, 0, 18
            };
            check(Mc264HostAssets.computeAnimatedFrameDims(single, grid18)
                == com.marrow.hostcore.HostAssetsCodec.packFrameDims(9, 9), "18x18 grid -> 9x9");
        }
    }

    private static int readJarAnimDims(ClassLoader cl, String pngPath) throws Exception {
        byte[] png;
        try (java.io.InputStream in = cl.getResourceAsStream(pngPath)) {
            check(in != null, pngPath + " present");
            png = in.readAllBytes();
        }
        try (java.io.InputStream metaIn = cl.getResourceAsStream(pngPath + ".mcmeta")) {
            check(metaIn != null, pngPath + ".mcmeta present");
            var meta = net.minecraft.server.packs.resources.ResourceMetadata.fromJsonStream(metaIn);
            var anim = meta.getSection(net.minecraft.client.resources.metadata.animation.AnimationMetadataSection.TYPE);
            check(anim.isPresent(), pngPath + " has animation metadata");
            return Mc264HostAssets.computeAnimatedFrameDims(anim.get(), png);
        }
    }

    private static void testFourWayRotateMirror() {
        BlockState s = Blocks.OAK_FENCE.defaultBlockState().setValue(BlockStateProperties.NORTH, Boolean.TRUE);
        BlockState r90 = Mc264BlockExtras.rotateFourWay(s, Rotation.CLOCKWISE_90);
        check(!r90.getValue(BlockStateProperties.NORTH) && r90.getValue(BlockStateProperties.EAST), "rotate CW90 N->E");
        BlockState m = Mc264BlockExtras.mirrorFourWay(s, Mirror.LEFT_RIGHT);
        check(!m.getValue(BlockStateProperties.NORTH) && m.getValue(BlockStateProperties.SOUTH), "mirror LR N->S");
    }

    private static final class SpyItemProps extends Item.Properties {
        String mode = "unchanged";
        String overrideKey;

        @Override
        public Item.Properties overrideDescription(String key) {
            this.mode = "override";
            this.overrideKey = key;
            return super.overrideDescription(key);
        }

        @Override
        public Item.Properties useBlockDescriptionPrefix() {
            this.mode = "block_prefix";
            return super.useBlockDescriptionPrefix();
        }

        @Override
        public Item.Properties useItemDescriptionPrefix() {
            this.mode = "item_prefix";
            return super.useItemDescriptionPrefix();
        }
    }

    private static ItemExtras itemExtrasWith(int flags, String blockId, String descKey) {
        return new ItemExtras(
            flags, 0f, 0, 0, 0, 0, 0, 0, 0,
            "", "", "", "", blockId, "", "", "", descKey,
            List.of(), List.of()
        );
    }

    private static void mountSingleEntry(VirtualPackV2 vp, int slot, String path, String json) {
        byte[] pb = path.getBytes(StandardCharsets.UTF_8);
        byte[] db = json.getBytes(StandardCharsets.UTF_8);
        byte[] arena = new byte[pb.length + db.length];
        System.arraycopy(pb, 0, arena, 0, pb.length);
        System.arraycopy(db, 0, arena, pb.length, db.length);
        byte[] vfs = new byte[VirtualPackV2.ASSET_ENTRY_STRIDE];
        ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
        bb.putLong(0, Xxh64.hash(pb, 0, pb.length, 0L));
        bb.putInt(8, 0);
        bb.putInt(12, pb.length);
        bb.putLong(16, pb.length);
        bb.putInt(24, db.length);
        vp.mountSlot(slot, vfs, arena);
    }

    private static void testBlockExtrasDescKeyAndClientLanguage() throws Exception {
        Field fr = MappedRegistry.class.getDeclaredField("frozen");
        fr.setAccessible(true);
        fr.setBoolean(BuiltInRegistries.BLOCK, false);
        Field ih = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
        ih.setAccessible(true);
        ih.set(BuiltInRegistries.BLOCK, new IdentityHashMap<>());

        McntDefs.BlockExtras glassEx = new McntDefs.BlockExtras(
            0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "block.enderio.clear_glass");
        McntDefs.BlockDef glassDef = new McntDefs.BlockDef(
            0, "enderio:clear_glass_a", Xxh64.hash("enderio:clear_glass_a"),
            1.5f, 6.0f, 0, 0, 0, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
            McntDefs.BlockBase.NONE, List.of(), 0, glassEx);
        ResourceKey<Block> glassKey = ResourceKey.create(
            Registries.BLOCK, Identifier.fromNamespaceAndPath("enderio", "clear_glass_a"));
        BlockBehaviour.Properties glassProps = Mc264Adapter.buildBlockProperties(glassDef).setId(glassKey);
        Block glassBlk = new Block(glassProps);
        check("block.enderio.clear_glass".equals(glassBlk.getDescriptionId()),
            "BlockExtras.desc_key overrides Block.getDescriptionId()");
        check(glassBlk.getName().getContents() instanceof TranslatableContents tc
            && "block.enderio.clear_glass".equals(tc.getKey()),
            "Block.getName() uses overridden translation key");

        McntDefs.BlockDef plainDef = new McntDefs.BlockDef(
            1, "enderio:plain_glass", Xxh64.hash("enderio:plain_glass"),
            1.5f, 6.0f, 0, 0, 0, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
            McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE);
        ResourceKey<Block> plainKey = ResourceKey.create(
            Registries.BLOCK, Identifier.fromNamespaceAndPath("enderio", "plain_glass"));
        Block plainBlk = new Block(Mc264Adapter.buildBlockProperties(plainDef).setId(plainKey));
        check("block.enderio.plain_glass".equals(plainBlk.getDescriptionId()),
            "empty BlockExtras.desc_key keeps default block.<ns>.<path>");

        // Paired BlockItem description inheritance in 26.4.1 (BlockItem does not override getDescriptionId).
        Mc264CraftBlockOps.registerBlockMetadata(glassBlk, glassDef.idHash(), glassDef);
        Mc264CraftBlockOps.registerBlockMetadata(plainBlk, plainDef.idHash(), plainDef);

        SpyItemProps pNull = new SpyItemProps();
        Mc264ItemProps.applyBlockItemDescription(pNull, glassBlk, null, "enderio:clear_glass_a");
        check("override".equals(pNull.mode) && "block.enderio.clear_glass".equals(pNull.overrideKey),
            "primary BlockItem (null extras) inherits BlockExtras.desc_key");

        SpyItemProps pEmpty = new SpyItemProps();
        Mc264ItemProps.applyBlockItemDescription(pEmpty, glassBlk, itemExtrasWith(0, "", ""), "enderio:clear_glass_a");
        check("override".equals(pEmpty.mode) && "block.enderio.clear_glass".equals(pEmpty.overrideKey),
            "primary BlockItem (empty descKey) inherits BlockExtras.desc_key");

        SpyItemProps pExplicit = new SpyItemProps();
        pExplicit.overrideDescription("item.enderio.custom_glass");
        Mc264ItemProps.applyBlockItemDescription(
            pExplicit, glassBlk, itemExtrasWith(0, "", "item.enderio.custom_glass"), "enderio:clear_glass_a");
        check("override".equals(pExplicit.mode) && "item.enderio.custom_glass".equals(pExplicit.overrideKey),
            "explicit ItemExtras.desc_key wins over BlockExtras.desc_key");

        SpyItemProps pItemPfx = new SpyItemProps();
        Mc264ItemProps.applyBlockItemDescription(
            pItemPfx, glassBlk, itemExtrasWith(ItemExtras.FLAG_USE_ITEM_DESC_PREFIX, "", ""), "enderio:clear_glass_a");
        check("item_prefix".equals(pItemPfx.mode), "FLAG_USE_ITEM_DESC_PREFIX wins over BlockExtras.desc_key");

        SpyItemProps pAlias = new SpyItemProps();
        Mc264ItemProps.applyBlockItemDescription(
            pAlias, glassBlk, itemExtrasWith(0, "enderio:clear_glass_a", ""), "enderio:glass_alias");
        check("block_prefix".equals(pAlias.mode), "secondary alias item keeps useBlockDescriptionPrefix");

        SpyItemProps pPlain = new SpyItemProps();
        Mc264ItemProps.applyBlockItemDescription(pPlain, plainBlk, null, "enderio:plain_glass");
        check("block_prefix".equals(pPlain.mode), "plain block keeps useBlockDescriptionPrefix");

        // Real 26.4.1 ClientLanguage.loadFrom + MarrowPackResources over 2 colliding VirtualPackV2 slots.
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        mountSingleEntry(vp, 0, "assets/enderio/lang/en_us.json",
            "{\"block.enderio.overlay\":\"Overlay\",\"block.enderio.shared\":\"Slot0\"}");
        mountSingleEntry(vp, 1, "assets/enderio/lang/en_us.json",
            "{\"block.enderio.clear_glass\":\"Quite Clear Glass\",\"block.enderio.shared\":\"Slot1\"}");
        PackLocationInfo loc = new PackLocationInfo(
            MarrowPackResources.PACK_ID, Component.literal("Marrow"), PackSource.BUILT_IN, Optional.empty());
        MarrowPackResources pack = new MarrowPackResources(loc, vp);
        Map<String, String> listed = new LinkedHashMap<>();
        pack.listResources(PackType.CLIENT_RESOURCES, "enderio", "lang", (id, sup) -> {
            try (var in = sup.get()) {
                listed.put(id.toString(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        });
        check(listed.get("enderio:lang/en_us.json") != null
            && listed.get("enderio:lang/en_us.json").contains("Quite Clear Glass")
            && listed.get("enderio:lang/en_us.json").contains("Overlay"),
            "MarrowPackResources.listResources emits merged lang");
        try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(pack))) {
            ClientLanguage cl = ClientLanguage.loadFrom(rm, List.of("en_us"), false);
            check("Quite Clear Glass".equals(cl.getOrDefault(glassBlk.getDescriptionId())),
                "ClientLanguage resolves overridden block desc_key from slot 1");
            check("Overlay".equals(cl.getOrDefault("block.enderio.overlay")),
                "ClientLanguage resolves overlay key from slot 0");
            check("Slot0".equals(cl.getOrDefault("block.enderio.shared")),
                "ClientLanguage preserves slot-0 precedence on duplicate key");
        }
    }

    private static McntDefs.BlockDef offsetBlockDef(
        int defId, String id, int flags, int offsetType, McntDefs.BlockBase base
    ) {
        McntDefs.BlockExtras ex = new McntDefs.BlockExtras(
            0, 0, offsetType, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "");
        return new McntDefs.BlockDef(
            defId, id, Xxh64.hash(id),
            1.5f, 3.0f, 0, 0, 0, 0, 0, flags, 0, 0, 0,
            base, List.of(), 0, ex);
    }

    /** Builds an MSH2 table for {@code defId} with a {@code [4,0,4]..[12,16,12]} outline and optional matching collision box. */
    private static Msh2ShapeReader buildSpikeMsh2(int defId, boolean withCollision) {
        int entryCount = 2;
        int boxCount = withCollision ? 2 : 1;
        int poolOff = Msh2ShapeReader.HEADER_BYTES + entryCount * Msh2ShapeReader.INDEX_ENTRY_BYTES;
        int crcOff = poolOff + boxCount * Msh2ShapeReader.BOX_BYTES;
        byte[] raw = new byte[crcOff + Msh2ShapeReader.CRC_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, Msh2ShapeReader.MAGIC);
        bb.putShort(4, (short) Msh2ShapeReader.VERSION);
        bb.putShort(6, (short) 0);
        bb.putInt(8, entryCount);
        bb.putInt(12, boxCount);

        int e0 = Msh2ShapeReader.HEADER_BYTES;
        bb.putInt(e0, defId);
        bb.putShort(e0 + 4, (short) Msh2ShapeReader.STATE_DEFAULT);
        bb.put(e0 + 6, (byte) Msh2ShapeReader.OUTLINE);
        bb.put(e0 + 7, (byte) 0);
        bb.putInt(e0 + 8, 0);
        bb.putInt(e0 + 12, 1);

        int e1 = e0 + Msh2ShapeReader.INDEX_ENTRY_BYTES;
        bb.putInt(e1, defId);
        bb.putShort(e1 + 4, (short) Msh2ShapeReader.STATE_DEFAULT);
        bb.put(e1 + 6, (byte) Msh2ShapeReader.COLLISION);
        bb.put(e1 + 7, (byte) 0);
        bb.putInt(e1 + 8, withCollision ? 1 : 0);
        bb.putInt(e1 + 12, withCollision ? 1 : 0);

        for (int i = 0; i < boxCount; i++) {
            int bo = poolOff + i * Msh2ShapeReader.BOX_BYTES;
            bb.putShort(bo, (short) 16);
            bb.putShort(bo + 2, (short) 0);
            bb.putShort(bo + 4, (short) 16);
            bb.putShort(bo + 6, (short) 48);
            bb.putShort(bo + 8, (short) 64);
            bb.putShort(bo + 10, (short) 48);
        }
        CRC32 crc = new CRC32();
        crc.update(raw, 0, crcOff);
        bb.putInt(crcOff, (int) crc.getValue());
        return Msh2ShapeReader.parse(raw);
    }

    private static boolean near(double a, double b) {
        return Math.abs(a - b) < 1.0e-9;
    }

    private static void checkSpikeBounds(VoxelShape shape, Vec3 off, String label) {
        check(!shape.isEmpty(), label + " non-empty");
        check(near(shape.min(Direction.Axis.X), 0.25 + off.x)
            && near(shape.max(Direction.Axis.X), 0.75 + off.x)
            && near(shape.min(Direction.Axis.Y), 0.0 + off.y)
            && near(shape.max(Direction.Axis.Y), 1.0 + off.y)
            && near(shape.min(Direction.Axis.Z), 0.25 + off.z)
            && near(shape.max(Direction.Axis.Z), 0.75 + off.z),
            label + " matches [0.25,0,0.25]..[0.75,1,0.75] + offset");
    }

    /** Regression test for #814: colliding MBLX offset_type blocks must set Properties.dynamicShape(). */
    private static void testBlockExtrasOffsetTypeDynamicShape() throws Exception {
        // BuiltInRegistries.BLOCK was unfrozen by testBlockExtrasDescKeyAndClientLanguage().
        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), Files.createTempDirectory("mc264-offset-dyn"),
            HostAbi.MC_26_4_1, true, false, true
        );
        try {
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Map<String, Block> local = new LinkedHashMap<>();

            // 1. Colliding MarrowBlock with OFFSET_XZ and MSH2 [4,0,4]..[12,16,12] (e.g. redstone_spike).
            McntDefs.BlockDef xzDef = offsetBlockDef(
                10, "ru_test:redstone_spike", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XZ, McntDefs.BlockBase.NONE);
            Block xzBlk = adapter.registerBlockDef(
                xzDef, Identifier.parse(xzDef.id()), buildSpikeMsh2(10, true), local);
            BlockState xzState = xzBlk.defaultBlockState();
            check(xzBlk.hasDynamicShape(), "colliding OFFSET_XZ sets dynamicShape");
            check(xzState.hasOffsetFunction(), "colliding OFFSET_XZ keeps offsetFunction");
            BlockPos xzPos = new BlockPos(3, 64, 7);
            Vec3 xzOff = xzState.getOffset(xzPos);
            check((xzOff.x != 0.0 || xzOff.z != 0.0) && xzOff.y == 0.0, "OFFSET_XZ produces non-zero horizontal offset");
            checkSpikeBounds(xzState.getShape(EmptyBlockGetter.INSTANCE, xzPos), xzOff, "OFFSET_XZ outline");
            checkSpikeBounds(xzState.getCollisionShape(EmptyBlockGetter.INSTANCE, xzPos), xzOff, "OFFSET_XZ collision");
            check(!xzState.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, xzPos), "OFFSET_XZ spike not full block");

            // 2. Colliding MarrowBlock with OFFSET_XYZ and MSH2 [4,0,4]..[12,16,12].
            McntDefs.BlockDef xyzDef = offsetBlockDef(
                11, "ru_test:icicle_xyz", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XYZ, McntDefs.BlockBase.NONE);
            Block xyzBlk = adapter.registerBlockDef(
                xyzDef, Identifier.parse(xyzDef.id()), buildSpikeMsh2(11, true), local);
            BlockState xyzState = xyzBlk.defaultBlockState();
            check(xyzBlk.hasDynamicShape(), "colliding OFFSET_XYZ sets dynamicShape");
            check(xyzState.hasOffsetFunction(), "colliding OFFSET_XYZ keeps offsetFunction");
            BlockPos xyzPos = null;
            Vec3 xyzOff = Vec3.ZERO;
            for (int x = 1; x < 64; x++) {
                BlockPos cand = new BlockPos(x, 64, 7);
                Vec3 off = xyzState.getOffset(cand);
                if (off.x != 0.0 && off.y != 0.0 && off.z != 0.0) {
                    xyzPos = cand;
                    xyzOff = off;
                    break;
                }
            }
            check(xyzPos != null, "found BlockPos with non-zero OFFSET_XYZ on all axes");
            checkSpikeBounds(xyzState.getShape(EmptyBlockGetter.INSTANCE, xyzPos), xyzOff, "OFFSET_XYZ outline");
            checkSpikeBounds(xyzState.getCollisionShape(EmptyBlockGetter.INSTANCE, xyzPos), xyzOff, "OFFSET_XYZ collision");

            // 3. Colliding MarrowBlock with OFFSET_NONE stays statically cached and unshifted.
            McntDefs.BlockDef noneDef = offsetBlockDef(
                12, "ru_test:static_spike", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_NONE, McntDefs.BlockBase.NONE);
            Block noneBlk = adapter.registerBlockDef(
                noneDef, Identifier.parse(noneDef.id()), buildSpikeMsh2(12, true), local);
            check(!noneBlk.hasDynamicShape(), "OFFSET_NONE does not set dynamicShape");
            check(!noneBlk.defaultBlockState().hasOffsetFunction(), "OFFSET_NONE has no offsetFunction");
            checkSpikeBounds(
                noneBlk.defaultBlockState().getCollisionShape(EmptyBlockGetter.INSTANCE, xzPos),
                Vec3.ZERO, "OFFSET_NONE collision");

            // 4. Non-colliding (BLK_NO_COLLISION, BLK_AIR, and empty MSH2 collision) keep static empty cache.
            McntDefs.BlockDef flowerDef = offsetBlockDef(
                13, "ru_test:flower_xz", McntDefs.BLK_NO_COLLISION | McntDefs.BLK_TICKLESS,
                McntDefs.OFFSET_XZ, McntDefs.BlockBase.NONE);
            Block flowerBlk = adapter.registerBlockDef(
                flowerDef, Identifier.parse(flowerDef.id()), buildSpikeMsh2(13, true), local);
            check(!flowerBlk.hasDynamicShape(), "BLK_NO_COLLISION + OFFSET_XZ stays non-dynamic");
            check(flowerBlk.defaultBlockState().hasOffsetFunction(), "BLK_NO_COLLISION + OFFSET_XZ keeps offsetFunction");
            check(flowerBlk.defaultBlockState().getCollisionShape(EmptyBlockGetter.INSTANCE, xzPos).isEmpty(),
                "BLK_NO_COLLISION + OFFSET_XZ collision is empty");
            check(!flowerBlk.defaultBlockState().hasLargeCollisionShape(),
                "BLK_NO_COLLISION + OFFSET_XZ keeps cached non-large collision");
            checkSpikeBounds(
                flowerBlk.defaultBlockState().getShape(EmptyBlockGetter.INSTANCE, xzPos),
                Vec3.ZERO, "BLK_NO_COLLISION + OFFSET_XZ outline stays unshifted");

            McntDefs.BlockDef grassDef = offsetBlockDef(
                14, "ru_test:grass_xyz", McntDefs.BLK_NO_COLLISION | McntDefs.BLK_TICKLESS,
                McntDefs.OFFSET_XYZ, McntDefs.BlockBase.NONE);
            Block grassBlk = adapter.registerBlockDef(grassDef, Identifier.parse(grassDef.id()), null, local);
            check(!grassBlk.hasDynamicShape(), "BLK_NO_COLLISION + OFFSET_XYZ stays non-dynamic");

            McntDefs.BlockDef airDef = offsetBlockDef(
                15, "ru_test:air_xz", McntDefs.BLK_AIR | McntDefs.BLK_TICKLESS,
                McntDefs.OFFSET_XZ, McntDefs.BlockBase.NONE);
            Block airBlk = adapter.registerBlockDef(airDef, Identifier.parse(airDef.id()), null, local);
            check(!airBlk.hasDynamicShape(), "BLK_AIR + OFFSET_XZ stays non-dynamic");

            McntDefs.BlockDef emptyColDef = offsetBlockDef(
                16, "ru_test:empty_col_xz", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XZ, McntDefs.BlockBase.NONE);
            Block emptyColBlk = adapter.registerBlockDef(
                emptyColDef, Identifier.parse(emptyColDef.id()), buildSpikeMsh2(16, false), local);
            check(!emptyColBlk.hasDynamicShape(), "empty MSH2 collision + OFFSET_XZ stays non-dynamic");
            check(emptyColBlk.defaultBlockState().getCollisionShape(EmptyBlockGetter.INSTANCE, xzPos).isEmpty(),
                "empty MSH2 collision + OFFSET_XZ collision is empty");

            // 5. MarrowBlockBases: colliding, unconditionally-colliding (even with BLK_NO_COLLISION), and non-colliding.
            McntDefs.BlockDef pillarDef = offsetBlockDef(
                17, "ru_test:pillar_xz", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XZ,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_PILLAR, 0, ""));
            Block pillarBlk = adapter.registerBlockDef(pillarDef, Identifier.parse(pillarDef.id()), null, local);
            check(pillarBlk.hasDynamicShape(), "pillar base + OFFSET_XZ sets dynamicShape");

            McntDefs.BlockDef wallDef = offsetBlockDef(
                18, "ru_test:wall_nc_xz", McntDefs.BLK_NO_COLLISION | McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XZ,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_WALL, 0, ""));
            Block wallBlk = adapter.registerBlockDef(wallDef, Identifier.parse(wallDef.id()), null, local);
            check(wallBlk.hasDynamicShape(), "wall base + BLK_NO_COLLISION + OFFSET_XZ sets dynamicShape");

            McntDefs.BlockDef buttonDef = offsetBlockDef(
                19, "ru_test:button_xz", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XZ,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BUTTON, 0, ""));
            Block buttonBlk = adapter.registerBlockDef(buttonDef, Identifier.parse(buttonDef.id()), null, local);
            check(!buttonBlk.hasDynamicShape(), "button base + OFFSET_XZ stays non-dynamic");

            // 6. Negative control: omitting dynamicShape() on a colliding OFFSET_XZ block still triggers 26.4.1's crash.
            ResourceKey<Block> badKey = ResourceKey.create(Registries.BLOCK, Identifier.parse("ru_test:raw_bad_xz"));
            Block badBlk = Registry.register(
                BuiltInRegistries.BLOCK,
                badKey,
                new MarrowBlock(
                    20,
                    BlockBehaviour.Properties.of().offsetType(BlockBehaviour.OffsetType.XZ).setId(badKey),
                    false,
                    Block.box(4, 0, 4, 12, 16, 12),
                    Block.box(4, 0, 4, 12, 16, 12),
                    rt
                )
            );
            boolean threw = false;
            try {
                badBlk.defaultBlockState().initCache();
            } catch (IllegalStateException expected) {
                threw = expected.getMessage() != null && expected.getMessage().contains("dynamicShape");
            }
            check(threw, "26.4.1 initCache rejects colliding OFFSET_XZ without dynamicShape");
        } finally {
            rt.shutdown();
        }
    }

    private static McntDefs.BlockDef skylightBlockDef(
        int defId, String id, int stateBits, int blockFlags, int mblxFlags,
        List<McntDefs.StatePropDef> stateProps
    ) {
        McntDefs.BlockExtras ex = new McntDefs.BlockExtras(
            mblxFlags, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "");
        return new McntDefs.BlockDef(
            defId, id, Xxh64.hash(id),
            1.5f, 6.0f, 0, 0, 0, 0, stateBits, blockFlags, 0, 0, 0,
            McntDefs.BlockBase.NONE, stateProps, 0, ex);
    }

    private static BooleanProperty requireBoolProp(Block block, String name, String label) {
        Property<?> prop = block.getStateDefinition().getProperty(name);
        check(prop instanceof BooleanProperty, label + " exposes BooleanProperty " + name);
        return (BooleanProperty) prop;
    }

    private static void checkLightState(
        MarrowBlock block, BlockState state, boolean expectSkylight, int expectDampen, String label
    ) {
        check(state.propagatesSkylightDown() == expectSkylight,
            label + " cached propagatesSkylightDown expected " + expectSkylight
                + " got " + state.propagatesSkylightDown());
        check(state.getLightDampening() == expectDampen,
            label + " cached getLightDampening expected " + expectDampen
                + " got " + state.getLightDampening());
        check(block.propagatesSkylightDown(state) == expectSkylight,
            label + " direct propagatesSkylightDown expected " + expectSkylight
                + " got " + block.propagatesSkylightDown(state));
        check(block.getLightDampening(state) == expectDampen,
            label + " direct getLightDampening expected " + expectDampen
                + " got " + block.getLightDampening(state));
    }

    /** Regression test for #832: propagatesSkylightDown must return false when MBLX_LIGHT_DAMPEN_WHEN_ACTIVE is active/opaque. */
    private static void testBlockExtrasSkylightDampenWhenActive() throws Exception {
        // BuiltInRegistries.BLOCK was unfrozen by testBlockExtrasDescKeyAndClientLanguage().
        BlockState tinted = Blocks.TINTED_GLASS.defaultBlockState();
        check(!tinted.propagatesSkylightDown() && tinted.getLightDampening() == 15,
            "vanilla TINTED_GLASS baseline blocks skylight with dampening 15");

        int bothFlags = McntDefs.MBLX_PROPAGATES_SKYLIGHT | McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE;
        McntDefs.StatePropDef opaqueDef = new McntDefs.StatePropDef(
            0, "sky_test:opaque", "opaque", Xxh64.hash("sky_test:opaque"),
            McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());

        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), Files.createTempDirectory("mc264-sky-dampen"),
            HostAbi.MC_26_4_1, true, false, true
        );
        try {
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Map<String, Block> local = new LinkedHashMap<>();

            // 1. Translucent/non-opaque full cube with opaque bool prop.
            McntDefs.BlockDef shieldDef = skylightBlockDef(
                100, "sky_test:shield_translucent", 0, McntDefs.BLK_TICKLESS, bothFlags, List.of(opaqueDef));
            MarrowBlock shield = (MarrowBlock) adapter.registerBlockDef(
                shieldDef, Identifier.parse(shieldDef.id()), null, local);
            BooleanProperty shieldOpaque = requireBoolProp(shield, "opaque", "shield_translucent");
            BlockState shieldClear = shield.defaultBlockState().setValue(shieldOpaque, Boolean.FALSE);
            BlockState shieldDark = shield.defaultBlockState().setValue(shieldOpaque, Boolean.TRUE);
            checkLightState(shield, shieldClear, true, 0, "shield_translucent opaque=false");
            checkLightState(shield, shieldDark, false, 15, "shield_translucent opaque=true");
            check(LightEngine.hasDifferentLightProperties(shieldClear, shieldDark),
                "shield_translucent toggle changes LightEngine light properties");

            // 2. BLK_OPAQUE full cube (e.g. shielding_solid) with opaque bool prop.
            McntDefs.BlockDef solidDef = skylightBlockDef(
                101, "sky_test:shield_solid", 0, McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS,
                bothFlags, List.of(opaqueDef));
            MarrowBlock solid = (MarrowBlock) adapter.registerBlockDef(
                solidDef, Identifier.parse(solidDef.id()), null, local);
            BooleanProperty solidOpaque = requireBoolProp(solid, "opaque", "shield_solid");
            checkLightState(solid, solid.defaultBlockState().setValue(solidOpaque, Boolean.FALSE),
                true, 0, "shield_solid opaque=false");
            checkLightState(solid, solid.defaultBlockState().setValue(solidOpaque, Boolean.TRUE),
                false, 15, "shield_solid opaque=true");

            // 3. STATE_ACTIVE toggle with both flags.
            McntDefs.BlockDef activeDef = skylightBlockDef(
                102, "sky_test:dark_glass_active", McntDefs.STATE_ACTIVE, McntDefs.BLK_TICKLESS,
                bothFlags, List.of());
            MarrowBlock activeBlk = (MarrowBlock) adapter.registerBlockDef(
                activeDef, Identifier.parse(activeDef.id()), null, local);
            checkLightState(activeBlk, activeBlk.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.FALSE),
                true, 0, "dark_glass_active active=false");
            checkLightState(activeBlk, activeBlk.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.TRUE),
                false, 15, "dark_glass_active active=true");

            // 4. Both STATE_ACTIVE and opaque bool prop: either true blocks skylight.
            McntDefs.BlockDef dualDef = skylightBlockDef(
                103, "sky_test:shield_dual", McntDefs.STATE_ACTIVE, McntDefs.BLK_TICKLESS,
                bothFlags, List.of(opaqueDef));
            MarrowBlock dual = (MarrowBlock) adapter.registerBlockDef(
                dualDef, Identifier.parse(dualDef.id()), null, local);
            BooleanProperty dualOpaque = requireBoolProp(dual, "opaque", "shield_dual");
            checkLightState(dual, dual.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.FALSE).setValue(dualOpaque, Boolean.FALSE),
                true, 0, "shield_dual active=false,opaque=false");
            checkLightState(dual, dual.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.TRUE).setValue(dualOpaque, Boolean.FALSE),
                false, 15, "shield_dual active=true,opaque=false");
            checkLightState(dual, dual.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.FALSE).setValue(dualOpaque, Boolean.TRUE),
                false, 15, "shield_dual active=false,opaque=true");
            checkLightState(dual, dual.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.TRUE).setValue(dualOpaque, Boolean.TRUE),
                false, 15, "shield_dual active=true,opaque=true");

            // 5. Waterlogged subclass: waterlogged blocks skylight even when opaque=false.
            McntDefs.BlockDef wlDef = skylightBlockDef(
                104, "sky_test:shield_waterlogged", McntDefs.STATE_WATERLOGGED, McntDefs.BLK_TICKLESS,
                bothFlags, List.of(opaqueDef));
            MarrowBlock wl = (MarrowBlock) adapter.registerBlockDef(
                wlDef, Identifier.parse(wlDef.id()), null, local);
            BooleanProperty wlOpaque = requireBoolProp(wl, "opaque", "shield_waterlogged");
            checkLightState(wl, wl.defaultBlockState()
                .setValue(wlOpaque, Boolean.FALSE).setValue(BlockStateProperties.WATERLOGGED, Boolean.FALSE),
                true, 0, "shield_waterlogged opaque=false,wl=false");
            checkLightState(wl, wl.defaultBlockState()
                .setValue(wlOpaque, Boolean.FALSE).setValue(BlockStateProperties.WATERLOGGED, Boolean.TRUE),
                false, 0, "shield_waterlogged opaque=false,wl=true");
            checkLightState(wl, wl.defaultBlockState()
                .setValue(wlOpaque, Boolean.TRUE).setValue(BlockStateProperties.WATERLOGGED, Boolean.FALSE),
                false, 15, "shield_waterlogged opaque=true,wl=false");
            checkLightState(wl, wl.defaultBlockState()
                .setValue(wlOpaque, Boolean.TRUE).setValue(BlockStateProperties.WATERLOGGED, Boolean.TRUE),
                false, 15, "shield_waterlogged opaque=true,wl=true");

            // 6. MBLX_LIGHT_DAMPEN_WHEN_ACTIVE without MBLX_PROPAGATES_SKYLIGHT:
            //    non-full-cube, BLK_AIR, and full-cube variants.
            McntDefs.BlockDef partialDef = skylightBlockDef(
                105, "sky_test:partial_dampen", McntDefs.STATE_ACTIVE, McntDefs.BLK_TICKLESS,
                McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE, List.of());
            MarrowBlock partial = (MarrowBlock) adapter.registerBlockDef(
                partialDef, Identifier.parse(partialDef.id()), buildSpikeMsh2(105, true), local);
            checkLightState(partial, partial.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.FALSE),
                true, 0, "partial_dampen active=false");
            checkLightState(partial, partial.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.TRUE),
                false, 15, "partial_dampen active=true");

            McntDefs.BlockDef airDef = skylightBlockDef(
                106, "sky_test:air_dampen", McntDefs.STATE_ACTIVE,
                McntDefs.BLK_AIR | McntDefs.BLK_TICKLESS,
                McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE, List.of());
            MarrowBlock airBlk = (MarrowBlock) adapter.registerBlockDef(
                airDef, Identifier.parse(airDef.id()), null, local);
            checkLightState(airBlk, airBlk.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.FALSE),
                true, 0, "air_dampen active=false");
            checkLightState(airBlk, airBlk.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.TRUE),
                false, 15, "air_dampen active=true");

            McntDefs.BlockDef fullOnlyDef = skylightBlockDef(
                107, "sky_test:full_dampen_only", 0, McntDefs.BLK_TICKLESS,
                McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE, List.of(opaqueDef));
            MarrowBlock fullOnly = (MarrowBlock) adapter.registerBlockDef(
                fullOnlyDef, Identifier.parse(fullOnlyDef.id()), null, local);
            BooleanProperty fullOpaque = requireBoolProp(fullOnly, "opaque", "full_dampen_only");
            checkLightState(fullOnly, fullOnly.defaultBlockState().setValue(fullOpaque, Boolean.FALSE),
                false, 0, "full_dampen_only opaque=false");
            checkLightState(fullOnly, fullOnly.defaultBlockState().setValue(fullOpaque, Boolean.TRUE),
                false, 15, "full_dampen_only opaque=true");

            // 7. MBLX_PROPAGATES_SKYLIGHT alone: initCache() still caches skylight=true and dampening=0
            //    even when active=true and opaque=true.
            McntDefs.BlockDef clearOnlyDef = skylightBlockDef(
                108, "sky_test:clear_only", McntDefs.STATE_ACTIVE, McntDefs.BLK_TICKLESS,
                McntDefs.MBLX_PROPAGATES_SKYLIGHT, List.of(opaqueDef));
            MarrowBlock clearOnly = (MarrowBlock) adapter.registerBlockDef(
                clearOnlyDef, Identifier.parse(clearOnlyDef.id()), null, local);
            BooleanProperty clearOpaque = requireBoolProp(clearOnly, "opaque", "clear_only");
            checkLightState(clearOnly, clearOnly.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.FALSE).setValue(clearOpaque, Boolean.FALSE),
                true, 0, "clear_only active=false,opaque=false");
            checkLightState(clearOnly, clearOnly.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.TRUE).setValue(clearOpaque, Boolean.TRUE),
                true, 0, "clear_only active=true,opaque=true");

            // 8. Non-boolean "opaque" property is ignored cleanly.
            McntDefs.StatePropDef intOpaqueDef = new McntDefs.StatePropDef(
                0, "sky_test:opaque_int", "opaque", Xxh64.hash("sky_test:opaque_int"),
                McntDefs.PROP_INT, 1, 2, 0, 0, List.of());
            McntDefs.BlockDef intDef = skylightBlockDef(
                109, "sky_test:int_opaque", 0, McntDefs.BLK_TICKLESS, bothFlags, List.of(intOpaqueDef));
            MarrowBlock intBlk = (MarrowBlock) adapter.registerBlockDef(
                intDef, Identifier.parse(intDef.id()), null, local);
            Property<?> rawInt = intBlk.getStateDefinition().getProperty("opaque");
            check(rawInt instanceof IntegerProperty, "int_opaque exposes IntegerProperty opaque");
            IntegerProperty intOpaque = (IntegerProperty) rawInt;
            checkLightState(intBlk, intBlk.defaultBlockState().setValue(intOpaque, 0),
                true, 0, "int_opaque opaque=0");
            checkLightState(intBlk, intBlk.defaultBlockState().setValue(intOpaque, 1),
                true, 0, "int_opaque opaque=1");
        } finally {
            rt.shutdown();
        }
    }

    private static final String ENTITY_INSIDE_DESC =
        "(Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/entity/Entity;"
            + "Lnet/minecraft/world/entity/InsideBlockEffectApplier;Z)V";

    private static ClassModel parseClassResource(ClassLoader cl, String internalName) throws Exception {
        try (InputStream in = cl.getResourceAsStream(internalName + ".class")) {
            check(in != null, "class resource present: " + internalName);
            return ClassFile.of().parse(in.readAllBytes());
        }
    }

    private static MethodModel findMethod(ClassModel cm, String name, String desc) {
        for (MethodModel mm : cm.methods()) {
            if (mm.methodName().equalsString(name) && (desc == null || mm.methodType().equalsString(desc))) {
                return mm;
            }
        }
        return null;
    }

    /**
     * Compile-classpath regression test for #1067: every concrete {@link MarrowBlockBases} block
     * subclass must implement {@code EntityInsideTarget} and override 26.4.1's
     * {@code BlockBehaviour.entityInside}, calling {@code super.entityInside} before the shared
     * {@code MarrowBlock.fireEntityInside} helper.
     */
    private static void testBlockBasesEntityInsideBytecode() throws Exception {
        ClassLoader cl = Mc264PillarHPr3Test.class.getClassLoader();
        ClassModel bb = parseClassResource(cl, "net/minecraft/world/level/block/state/BlockBehaviour");
        check(findMethod(bb, "entityInside", ENTITY_INSIDE_DESC) != null,
            "26.4.1 BlockBehaviour.entityInside matches expected descriptor");

        String targetIface = "com/marrow/mc264/MarrowBlockBases$EntityInsideTarget";
        Set<String> refIfaces = Set.of(
            "com/marrow/mc264/MarrowBlockBases$MarrowBlockRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowSignRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowHangingSignRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowSkullRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowChestRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowShulkerBoxRef"
        );

        ClassModel bases = parseClassResource(cl, "com/marrow/mc264/MarrowBlockBases");
        MethodModel createMm = findMethod(bases, "create", null);
        check(createMm != null && createMm.code().isPresent(), "MarrowBlockBases.create present");
        boolean createConfigures = false;
        for (CodeElement el : createMm.code().orElseThrow()) {
            if (el instanceof InvokeInstruction inv
                && inv.opcode() == Opcode.INVOKEINTERFACE
                && inv.owner().asInternalName().equals(targetIface)
                && inv.name().equalsString("configureEntityInside")) {
                createConfigures = true;
            }
        }
        check(createConfigures, "MarrowBlockBases.create calls EntityInsideTarget.configureEntityInside");

        NestMembersAttribute nest = bases.findAttribute(Attributes.nestMembers()).orElse(null);
        check(nest != null, "MarrowBlockBases has NestMembers attribute");
        List<String> subclasses = new ArrayList<>();
        for (ClassEntry member : nest.nestMembers()) {
            String name = member.asInternalName();
            ClassModel cm = parseClassResource(cl, name);
            if (cm.flags().has(AccessFlag.INTERFACE) || cm.flags().has(AccessFlag.ABSTRACT)) {
                continue;
            }
            String superName = cm.superclass().map(ClassEntry::asInternalName).orElse("");
            boolean isRef = false;
            boolean isTarget = false;
            for (ClassEntry iface : cm.interfaces()) {
                String in = iface.asInternalName();
                if (refIfaces.contains(in)) isRef = true;
                if (targetIface.equals(in)) isTarget = true;
            }
            if (!isRef && !superName.startsWith("net/minecraft/world/level/block/")) {
                continue;
            }
            subclasses.add(name);
            check(isTarget, name + " implements EntityInsideTarget");
            checkEntityInsideDelegates(cm, superName, name);
        }
        check(subclasses.size() == McntDefs.BLOCK_BASE_MAX,
            "checked all " + McntDefs.BLOCK_BASE_MAX + " MarrowBlockBases subclasses (got " + subclasses.size() + ")");

        ClassModel mb = parseClassResource(cl, "com/marrow/mc264/MarrowBlock");
        String mbSuper = mb.superclass().map(ClassEntry::asInternalName).orElse("");
        checkEntityInsideDelegates(mb, mbSuper, "com/marrow/mc264/MarrowBlock");
    }

    private static void checkEntityInsideDelegates(ClassModel cm, String superName, String label) {
        MethodModel mm = findMethod(cm, "entityInside", ENTITY_INSIDE_DESC);
        check(mm != null && mm.code().isPresent(), label + " overrides entityInside");
        int idx = 0;
        int superIdx = -1;
        int helperIdx = -1;
        boolean directInvoke = false;
        for (CodeElement el : mm.code().orElseThrow()) {
            if (el instanceof InvokeInstruction inv) {
                String owner = inv.owner().asInternalName();
                String name = inv.name().stringValue();
                if (inv.opcode() == Opcode.INVOKESPECIAL
                    && owner.equals(superName)
                    && name.equals("entityInside")
                    && inv.type().equalsString(ENTITY_INSIDE_DESC)) {
                    superIdx = idx;
                } else if (inv.opcode() == Opcode.INVOKESTATIC
                    && owner.equals("com/marrow/mc264/MarrowBlock")
                    && name.equals("fireEntityInside")) {
                    helperIdx = idx;
                } else if (name.equals("invokeBlockEvent")) {
                    directInvoke = true;
                }
                idx++;
            }
        }
        check(superIdx >= 0, label + ".entityInside calls super.entityInside");
        check(helperIdx > superIdx, label + ".entityInside calls MarrowBlock.fireEntityInside after super.entityInside");
        check(!directInvoke, label + ".entityInside does not duplicate invokeBlockEvent");
    }

    /**
     * Full-runtime regression test for #1067, isolated in a nested class so the 18-jar
     * compile-only classpath never links {@code ServerLevel} or {@code ClientLevel}.
     */
    private static final class EntityInsideRuntime {
        private record CapturedEvent(
            int magic, int version, int kind, int face, int slot, int aux, int flags,
            int dim, int x, int y, int z, int srcX, int srcY, int srcZ,
            int defId, int stateId, long blockHash, long entityId,
            long itemHash, int itemCount, int itemMeta
        ) {}

        private static final class StubBlockEventBackend implements NativeBackend {
            private final NativeBackend delegate;
            private final Map<Long, OffHeapRegion> regions = new HashMap<>();
            OffHeapRegion blockEventRegion;
            LongToIntFunction onDispatch = hb -> 0;

            StubBlockEventBackend(NativeBackend delegate) {
                this.delegate = delegate;
            }

            @Override public String backendName() { return delegate.backendName(); }
            @Override public long hostCapBit() { return delegate.hostCapBit(); }
            @Override public boolean bind(String absDllPath) { return true; }
            @Override public boolean isBound() { return true; }
            @Override public OffHeapRegion allocAligned(long bytes, long align) {
                OffHeapRegion reg = delegate.allocAligned(bytes, align);
                if (reg != null) regions.put(reg.address(), reg);
                return reg;
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
            @Override public void shutdown() {}
            @Override public int dispatch(long frameAddr, long hookBit) { return onDispatch.applyAsInt(hookBit); }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) {
                if (HostCoreRuntime.CFG_BLOCK_EVENT_REGION.equals(key) && val != null) {
                    int colon = val.indexOf(':');
                    if (colon > 0) {
                        long addr = Long.parseUnsignedLong(val.substring(0, colon));
                        blockEventRegion = regions.get(addr);
                    }
                }
                return 0;
            }
            @Override public long query(long kind, long arg, long outAddr, long outCap) {
                if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                    delegate.storeLongRelease(outAddr, HostAbi.ABI_SCHEMA_HASH);
                    return 8L;
                }
                return -1L;
            }
            @Override public int threadEnter() { return 0; }
            @Override public void threadLeave() {}
            @Override public int lastTrap() { return 0; }
            @Override public void releaseFence() { delegate.releaseFence(); }
            @Override public void acquireFence() { delegate.acquireFence(); }
            @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
            @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
        }

        private static final class StubServerLevel extends net.minecraft.server.level.ServerLevel {
            int entityQueryCount;
            int nextEntityId;

            StubServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public int getNextEntityId() {
                return ++nextEntityId;
            }

            @Override
            public <T extends net.minecraft.world.entity.Entity> List<T> getEntitiesOfClass(
                Class<T> cls, net.minecraft.world.phys.AABB box, Predicate<? super T> filter
            ) {
                entityQueryCount++;
                return List.of();
            }

            @Override
            public <T extends net.minecraft.world.entity.Entity> List<T> getEntitiesOfClass(
                Class<T> cls, net.minecraft.world.phys.AABB box
            ) {
                entityQueryCount++;
                return List.of();
            }
        }

        private static <T> T allocUnsafe(Object unsafe, Class<T> type) throws Exception {
            return type.cast(Class.forName("sun.misc.Unsafe")
                .getMethod("allocateInstance", Class.class).invoke(unsafe, type));
        }

        private static void setField(Object target, Class<?> owner, String name, Object value) throws Exception {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        }

        private static McntDefs.BlockBase baseForKind(int kind, String prefix, String plantId) {
            return switch (kind) {
                case McntDefs.BLOCK_BASE_STAIRS -> new McntDefs.BlockBase(kind, 0, "minecraft:stone");
                case McntDefs.BLOCK_BASE_STANDING_SIGN, McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN ->
                    new McntDefs.BlockBase(kind, 0, "minecraft:oak");
                case McntDefs.BLOCK_BASE_WALL_SIGN ->
                    new McntDefs.BlockBase(kind, 0, prefix + McntDefs.BLOCK_BASE_STANDING_SIGN);
                case McntDefs.BLOCK_BASE_WALL_HANGING_SIGN ->
                    new McntDefs.BlockBase(kind, 0, prefix + McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN);
                case McntDefs.BLOCK_BASE_WALL_SKULL ->
                    new McntDefs.BlockBase(kind, 0, prefix + McntDefs.BLOCK_BASE_SKULL);
                case McntDefs.BLOCK_BASE_FLOWER_POT -> new McntDefs.BlockBase(kind, 0, plantId);
                case McntDefs.BLOCK_BASE_FALLING -> new McntDefs.BlockBase(
                    kind, 0, "", McntDefs.BLOCK_BASE_FALLING_DUST_COLOR_SET, 0xDBD3A0);
                default -> new McntDefs.BlockBase(kind, 0, "");
            };
        }

        private static McntDefs.BlockDef makeDef(
            int defId, String id, long idHash, McntDefs.BlockBase base, boolean entityInside, int toolKindMask
        ) {
            int mblxFlags = entityInside ? McntDefs.MBLX_ENTITY_INSIDE_EVENT : 0;
            McntDefs.BlockExtras ex = new McntDefs.BlockExtras(
                mblxFlags, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "");
            return new McntDefs.BlockDef(
                defId, id, idHash,
                1.5f, 6.0f, 0, 0, 0, toolKindMask, 0, McntDefs.BLK_TICKLESS, 0, 0, 0,
                base, List.of(), 0, ex);
        }

        private static void assertCaptured(
            CapturedEvent ev, McntDefs.BlockDef bd, BlockState state, BlockPos pos,
            int wantDim, int wantFlags, long wantEntityId, String label
        ) {
            long wantHash = Xxh64.hash(bd.id());
            check(ev.magic() == HostCallCodec.BLOCK_EVENT_MAILBOX_MAGIC
                && ev.version() == HostCallCodec.BLOCK_EVENT_MAILBOX_VERSION, label + " mailbox header");
            check(ev.kind() == HostCallCodec.BEV_ENTITY_INSIDE, label + " kind == BEV_ENTITY_INSIDE");
            check(ev.face() == 255 && ev.slot() == 0 && ev.aux() == 0, label + " face/slot/aux");
            check(ev.flags() == wantFlags, label + " entity flags expected " + wantFlags + " got " + ev.flags());
            check(ev.dim() == wantDim, label + " dim expected " + wantDim + " got " + ev.dim());
            check(ev.x() == pos.getX() && ev.y() == pos.getY() && ev.z() == pos.getZ(), label + " pos");
            check(ev.srcX() == pos.getX() && ev.srcY() == pos.getY() && ev.srcZ() == pos.getZ(), label + " srcPos");
            check(ev.defId() == bd.defId(), label + " zero-based defId expected " + bd.defId() + " got " + ev.defId());
            check(ev.stateId() == Block.getId(state), label + " stateId");
            check(ev.blockHash() == wantHash, label + " blockHash");
            check(ev.entityId() == wantEntityId, label + " entityId");
            check(ev.itemHash() == 0L && ev.itemCount() == 0 && ev.itemMeta() == 0, label + " empty item fields");
        }

        static void run() throws Exception {
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            StubBlockEventBackend be = new StubBlockEventBackend(NativeBackend.create());
            List<CapturedEvent> events = new ArrayList<>();
            long wantHookWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG
                | Integer.toUnsignedLong(HostCoreRuntime.EXT_HOOK_ID_BLOCK_EVENT);
            be.onDispatch = hb -> {
                if (hb == wantHookWord) {
                    OffHeapRegion r = be.blockEventRegion;
                    check(r != null, "i1067: block event mailbox region published");
                    long b = 8L;
                    events.add(new CapturedEvent(
                        r.getIntLE(0L), r.getIntLE(4L),
                        r.getByte(b) & 0xFF, r.getByte(b + 1L) & 0xFF,
                        r.getByte(b + 2L) & 0xFF, r.getByte(b + 3L) & 0xFF,
                        r.getIntLE(b + 4L), r.getIntLE(b + 8L),
                        r.getIntLE(b + 12L), r.getIntLE(b + 16L), r.getIntLE(b + 20L),
                        r.getIntLE(b + 24L), r.getIntLE(b + 28L), r.getIntLE(b + 32L),
                        r.getIntLE(b + 36L), r.getIntLE(b + 40L),
                        r.getLongLE(b + 48L), r.getLongLE(b + 56L),
                        r.getLongLE(b + 64L), r.getIntLE(b + 72L), r.getIntLE(b + 76L)
                    ));
                }
                return 0;
            };

            HostCoreRuntime rt = new HostCoreRuntime(
                be, Files.createTempDirectory("mc264-i1067"),
                HostAbi.MC_26_4_1, true, false, true
            );
            try {
                check(rt.init(0L), "i1067: runtime init");
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.syncHooksMask();
                check(rt.hasActiveExtHooks(), "i1067: ext hooks active");

                StubServerLevel sl = allocUnsafe(unsafe, StubServerLevel.class);
                setField(sl, net.minecraft.world.level.Level.class, "isClientSide", false);
                setField(sl, net.minecraft.world.level.Level.class, "random",
                    net.minecraft.util.RandomSource.create(1067L));
                setField(sl, net.minecraft.world.level.Level.class, "dimension",
                    net.minecraft.world.level.Level.OVERWORLD);

                net.minecraft.client.multiplayer.ClientLevel clientLevel =
                    allocUnsafe(unsafe, net.minecraft.client.multiplayer.ClientLevel.class);
                setField(clientLevel, net.minecraft.world.level.Level.class, "isClientSide", true);
                setField(clientLevel, net.minecraft.world.level.Level.class, "random",
                    net.minecraft.util.RandomSource.create(1068L));
                setField(clientLevel, net.minecraft.world.level.Level.class, "dimension",
                    net.minecraft.world.level.Level.OVERWORLD);

                net.minecraft.world.entity.Marker entity = new net.minecraft.world.entity.Marker(
                    net.minecraft.world.entity.EntityTypes.MARKER, sl);
                entity.setId(777);
                entity.setShiftKeyDown(true);
                int wantFlags = Mc264CraftBlockOps.entityFlags(entity);
                check((wantFlags & HostCallCodec.BEV_FLAG_SNEAKING) != 0, "i1067: sneaking flag set on test entity");
                long wantEntityId = Mc264Adapter.liveEntityId(777);
                BlockPos pos = new BlockPos(12, 64, -34);
                var noop = net.minecraft.world.entity.InsideBlockEffectApplier.NOOP;

                Mc264Adapter adapter = new Mc264Adapter(rt);
                Map<String, Block> local = new LinkedHashMap<>();

                // Plain MarrowBlock baseline (also reused as potted target for FLOWER_POT).
                McntDefs.BlockDef plainOnDef = makeDef(
                    200, "ei_test:plain_on", Xxh64.hash("ei_test:plain_on"),
                    McntDefs.BlockBase.NONE, true, 0);
                Block plainOn = adapter.registerBlockDef(plainOnDef, Identifier.parse(plainOnDef.id()), null, local);
                local.put(plainOnDef.id(), plainOn);
                events.clear();
                plainOn.defaultBlockState().entityInside(sl, pos, entity, noop, true);
                check(events.size() == 1, "i1067: plain MarrowBlock emits 1 BEV_ENTITY_INSIDE");
                assertCaptured(events.get(0), plainOnDef, plainOn.defaultBlockState(), pos,
                    0, wantFlags, wantEntityId, "i1067: plain_on");

                McntDefs.BlockDef plainOffDef = makeDef(
                    300, "ei_test:plain_off", Xxh64.hash("ei_test:plain_off"),
                    McntDefs.BlockBase.NONE, false, 0);
                Block plainOff = adapter.registerBlockDef(plainOffDef, Identifier.parse(plainOffDef.id()), null, local);
                local.put(plainOffDef.id(), plainOff);
                events.clear();
                plainOff.defaultBlockState().entityInside(sl, pos, entity, noop, true);
                check(events.isEmpty(), "i1067: unflagged plain MarrowBlock emits 0 events");

                // All 19 MBLB block bases (1..=BLOCK_BASE_MAX), flagged and unflagged.
                Set<Class<?>> seenClasses = new HashSet<>();
                Block flaggedFence = null;
                for (int kind = 1; kind <= McntDefs.BLOCK_BASE_MAX; kind++) {
                    // Use TOOL_AXE on BUTTON so it gets a wood BlockSetType (arrow-activated)
                    // and exercises ButtonBlock.entityInside -> checkPressed -> getEntitiesOfClass.
                    int toolMask = kind == McntDefs.BLOCK_BASE_BUTTON ? McntDefs.TOOL_AXE : 0;
                    boolean expectsVanillaQuery = kind == McntDefs.BLOCK_BASE_BUTTON
                        || kind == McntDefs.BLOCK_BASE_PRESSURE_PLATE;

                    String onId = "ei_test:on_" + kind;
                    // Leave idHash == 0 on FENCE to also verify effectiveHash(0, id) fallback.
                    long onHash = kind == McntDefs.BLOCK_BASE_FENCE ? 0L : Xxh64.hash(onId);
                    McntDefs.BlockDef onDef = makeDef(
                        200 + kind, onId, onHash,
                        baseForKind(kind, "ei_test:on_", plainOnDef.id()), true, toolMask);
                    Block onBlk = adapter.registerBlockDef(onDef, Identifier.parse(onId), null, local);
                    local.put(onId, onBlk);
                    seenClasses.add(onBlk.getClass());
                    if (kind == McntDefs.BLOCK_BASE_FENCE) flaggedFence = onBlk;

                    BlockState onState = onBlk.defaultBlockState();
                    String onLabel = "i1067: " + onBlk.getClass().getSimpleName() + " (kind=" + kind + ", flagged)";

                    events.clear();
                    int queriesBefore = sl.entityQueryCount;
                    onState.entityInside(sl, pos, entity, noop, true);
                    check(events.size() == 1, onLabel + " emits 1 BEV_ENTITY_INSIDE (got " + events.size() + ")");
                    assertCaptured(events.get(0), onDef, onState, pos, 0, wantFlags, wantEntityId, onLabel);
                    if (expectsVanillaQuery) {
                        check(sl.entityQueryCount == queriesBefore + 1,
                            onLabel + " preserves vanilla super.entityInside");
                    }

                    // Client-side and null-entity guards.
                    events.clear();
                    onState.entityInside(clientLevel, pos, entity, noop, true);
                    check(events.isEmpty(), onLabel + " ignores client level");

                    events.clear();
                    onState.entityInside(sl, pos, null, noop, true);
                    check(events.isEmpty(), onLabel + " ignores null entity");

                    // Unflagged counterpart must not emit, while still preserving vanilla super.entityInside.
                    String offId = "ei_test:off_" + kind;
                    McntDefs.BlockDef offDef = makeDef(
                        300 + kind, offId, Xxh64.hash(offId),
                        baseForKind(kind, "ei_test:off_", plainOffDef.id()), false, toolMask);
                    Block offBlk = adapter.registerBlockDef(offDef, Identifier.parse(offId), null, local);
                    local.put(offId, offBlk);
                    String offLabel = "i1067: " + offBlk.getClass().getSimpleName() + " (kind=" + kind + ", unflagged)";

                    events.clear();
                    int offQueriesBefore = sl.entityQueryCount;
                    offBlk.defaultBlockState().entityInside(sl, pos, entity, noop, true);
                    check(events.isEmpty(), offLabel + " emits 0 events");
                    if (expectsVanillaQuery) {
                        check(sl.entityQueryCount == offQueriesBefore + 1,
                            offLabel + " preserves vanilla super.entityInside");
                    }
                }

                // Confirm every concrete Block subclass declared in MarrowBlockBases was exercised.
                Set<Class<?>> expectedClasses = new HashSet<>();
                for (Class<?> dc : MarrowBlockBases.class.getDeclaredClasses()) {
                    if (Block.class.isAssignableFrom(dc)) {
                        expectedClasses.add(dc);
                    }
                }
                check(expectedClasses.size() == McntDefs.BLOCK_BASE_MAX && seenClasses.equals(expectedClasses),
                    "i1067: exercised every MarrowBlockBases Block subclass (" + seenClasses.size() + ")");

                // Non-overworld dimension ID propagates cleanly.
                check(flaggedFence != null, "i1067: flaggedFence registered");
                setField(sl, net.minecraft.world.level.Level.class, "dimension",
                    net.minecraft.world.level.Level.NETHER);
                events.clear();
                flaggedFence.defaultBlockState().entityInside(sl, pos, entity, noop, false);
                check(events.size() == 1 && events.get(0).dim() == -1,
                    "i1067: nether dimension ID (-1) propagated");

                // Inactive ext hooks suppress dispatch.
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
                rt.syncHooksMask();
                check(!rt.hasActiveExtHooks(), "i1067: ext hooks cleared");
                events.clear();
                flaggedFence.defaultBlockState().entityInside(sl, pos, entity, noop, true);
                check(events.isEmpty(), "i1067: no dispatch when ext hooks inactive");

                // Null runtime guard.
                ResourceKey<Block> nullRtKey = ResourceKey.create(
                    Registries.BLOCK, Identifier.parse("ei_test:null_rt_fence"));
                McntDefs.BlockDef nullRtDef = makeDef(
                    400, "ei_test:null_rt_fence", Xxh64.hash("ei_test:null_rt_fence"),
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_FENCE, 0, ""), true, 0);
                Block nullRtFence = MarrowBlockBases.create(
                    nullRtDef, BlockBehaviour.Properties.of().setId(nullRtKey), null, null);
                nullRtFence.defaultBlockState().entityInside(sl, pos, entity, noop, true);
                check(events.isEmpty(), "i1067: null runtime is a safe no-op");
            } finally {
                rt.shutdown();
            }
        }
    }
}