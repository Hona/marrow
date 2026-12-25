package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.core.MappedRegistry;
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
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockBehaviour;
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

    public static void main(String[] args) throws Exception {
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
            testBlockExtrasDescKeyAndClientLanguage();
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
}