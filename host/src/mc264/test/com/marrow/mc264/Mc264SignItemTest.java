package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.Xxh64;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.HangingSignItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.StandingAndWallBlockItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HangingSignBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Verifies sign item registration parity between boot-time {@link Mc264ItemProps#registerModItem}
 * and hot-join {@link Mc264Adapter#registerItemDef}, {@code defaultTextColor} propagation to paired
 * wall signs, and {@code setPlacedBy} restoration of {@code defaultTextColor} after
 * {@code SignBlockEntity.applyImplicitComponents}.
 */
public final class Mc264SignItemTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264SignItemTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264SignItemTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    public static void main(String[] args) throws Exception {
        if (!hasBootstrapRuntimeDeps()) {
            System.out.println("[Mc264SignItemTest] SKIPPED: compile-only MARROW_MC264_CP");
            return;
        }
        BootstrapRunner.run();
        System.out.println("[Mc264SignItemTest] PASS (" + checks + " checks)");
    }

    private static final class BootstrapRunner {
        private static final class StubSignLevel extends ClientLevel {
            boolean clientSide;
            BlockEntity be;
            int updates;

            StubSignLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override
            public boolean isClientSide() {
                return clientSide;
            }

            @Override
            public BlockEntity getBlockEntity(BlockPos pos) {
                return be;
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return Blocks.AIR.defaultBlockState();
            }

            @Override
            public void blockEntityChanged(BlockPos pos) {
                // No chunk storage in unit test.
            }

            @Override
            public void updateNeighbourForOutputSignal(BlockPos pos, Block block) {
                // No neighbor chunks in unit test.
            }

            @Override
            public void sendBlockUpdated(BlockPos pos, BlockState oldState, BlockState newState, int flags) {
                updates++;
            }

            @Override
            public ResourceKey<Level> dimension() {
                return Level.OVERWORLD;
            }
        }

        private static void unfreeze(Object reg) throws Exception {
            Field fr = MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            fr.setBoolean(reg, false);
            Field ih = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            ih.set(reg, new IdentityHashMap<>());
        }

        private static BlockBehaviour.Properties blockProps(String id) {
            return BlockBehaviour.Properties.of()
                .setId(ResourceKey.create(Registries.BLOCK, Identifier.parse(id)));
        }

        private static McntDefs.BlockDef signBlockDef(int defId, String id, int kind, String of, int param) {
            return new McntDefs.BlockDef(
                defId, id, Xxh64.hash(id), 1.0f, 1.0f, 0, 0, 0,
                McntDefs.TOOL_AXE, 0, 0, 0, 0, 0,
                new McntDefs.BlockBase(kind, 0, of, param)
            );
        }

        private static ItemDef88 itemDef(int defId, String id, int blockDefId, int mitxFlags, String aliasBlockId) {
            ItemDef88 base = new ItemDef88(
                defId, id, Xxh64.hash(id), 0, 0, 16, 0, 0, 0, ItemDef88.ITEM_BLOCK_ITEM, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f,
                0, 0L, blockDefId, 0, McntDefs.CREATIVE_TAB_UNASSIGNED, 0
            );
            if (mitxFlags == 0 && aliasBlockId.isEmpty()) {
                return base;
            }
            ItemExtras ex = new ItemExtras(
                mitxFlags, 0f, 0, 0, 0, ItemExtras.USE_ANIM_NONE, 0, 0, 0,
                "", "", "", "", aliasBlockId, "", "", "", "", List.of(), List.of()
            );
            return base.withExtras(ex);
        }

        private static void bindEmpty(String id) {
            BuiltInRegistries.ITEM.getOrThrow(ResourceKey.create(Registries.ITEM, Identifier.parse(id)))
                .bindComponents(DataComponentMap.EMPTY);
        }

        private static StubSignLevel newStubLevel() throws Exception {
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            return (StubSignLevel) Class.forName("sun.misc.Unsafe")
                .getMethod("allocateInstance", Class.class).invoke(unsafe, StubSignLevel.class);
        }

        private static void verifyPlacedByColor(
            String label,
            Block signBlock,
            boolean hanging,
            Item signItem,
            StubSignLevel lvl
        ) {
            BlockPos pos = new BlockPos(5, 64, 10);
            BlockState vanillaState = hanging
                ? Blocks.OAK_HANGING_SIGN.defaultBlockState()
                : Blocks.OAK_SIGN.defaultBlockState();

            // 1. Plain stack: applyComponentsFromItemStack resets both faces to BLACK; setPlacedBy restores WHITE.
            SignBlockEntity sbe = hanging
                ? new HangingSignBlockEntity(pos, vanillaState)
                : new SignBlockEntity(pos, vanillaState);
            sbe.setLevel(lvl);
            lvl.be = sbe;
            lvl.clientSide = false;
            lvl.updates = 0;
            ItemStack plain = new ItemStack(signItem);
            sbe.setText(SignText.EMPTY.withColor(DyeColor.WHITE), SignTextSlot.FRONT);
            sbe.applyComponentsFromItemStack(plain);
            checkEq(DyeColor.BLACK, sbe.getText(SignTextSlot.FRONT).getColor(), label + " vanilla applyImplicitComponents resets front to BLACK");
            lvl.updates = 0;
            signBlock.setPlacedBy(lvl, pos, signBlock.defaultBlockState(), null, plain);
            checkEq(DyeColor.WHITE, sbe.getText(SignTextSlot.FRONT).getColor(), label + " setPlacedBy restores front WHITE");
            checkEq(DyeColor.WHITE, sbe.getText(SignTextSlot.BACK).getColor(), label + " setPlacedBy restores back WHITE");
            check(lvl.updates >= 2, label + " setPlacedBy calls markUpdated for both faces");

            // 2. Explicit SIGN_TEXT_FRONT (even BLACK) is preserved; absent SIGN_TEXT_BACK still gets WHITE.
            SignBlockEntity sbeExplicit = hanging
                ? new HangingSignBlockEntity(pos, vanillaState)
                : new SignBlockEntity(pos, vanillaState);
            sbeExplicit.setLevel(lvl);
            lvl.be = sbeExplicit;
            ItemStack explicitFront = new ItemStack(signItem);
            explicitFront.set(DataComponents.SIGN_TEXT_FRONT, SignText.EMPTY.withColor(DyeColor.YELLOW));
            sbeExplicit.applyComponentsFromItemStack(explicitFront);
            signBlock.setPlacedBy(lvl, pos, signBlock.defaultBlockState(), null, explicitFront);
            checkEq(DyeColor.YELLOW, sbeExplicit.getText(SignTextSlot.FRONT).getColor(), label + " preserves explicit front YELLOW");
            checkEq(DyeColor.WHITE, sbeExplicit.getText(SignTextSlot.BACK).getColor(), label + " defaults absent back to WHITE");

            ItemStack explicitBlack = new ItemStack(signItem);
            explicitBlack.set(DataComponents.SIGN_TEXT_FRONT, SignText.EMPTY);
            explicitBlack.set(DataComponents.SIGN_TEXT_BACK, SignText.EMPTY);
            sbeExplicit.applyComponentsFromItemStack(explicitBlack);
            signBlock.setPlacedBy(lvl, pos, signBlock.defaultBlockState(), null, explicitBlack);
            checkEq(DyeColor.BLACK, sbeExplicit.getText(SignTextSlot.FRONT).getColor(), label + " preserves explicit front BLACK");
            checkEq(DyeColor.BLACK, sbeExplicit.getText(SignTextSlot.BACK).getColor(), label + " preserves explicit back BLACK");

            // 3. Client-side setPlacedBy does not mutate the block entity.
            lvl.clientSide = true;
            lvl.updates = 0;
            signBlock.setPlacedBy(lvl, pos, signBlock.defaultBlockState(), null, plain);
            checkEq(DyeColor.BLACK, sbeExplicit.getText(SignTextSlot.FRONT).getColor(), label + " client-side is no-op");
            checkEq(0, lvl.updates, label + " client-side triggers no updates");
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            unfreeze(BuiltInRegistries.BLOCK);
            unfreeze(BuiltInRegistries.ITEM);

            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), Files.createTempDirectory("mc264-sign-item"),
                HostAbi.MC_26_4_1, true, false, true
            );
            try {
                // 1. Create standing/wall and ceiling/wall-hanging sign pairs via MarrowBlockBases.create.
                var ss = (MarrowBlockBases.MarrowStandingSignBlock) MarrowBlockBases.create(
                    signBlockDef(0, "sg:red_sign", McntDefs.BLOCK_BASE_STANDING_SIGN, "sg:canvas_red", 0x80),
                    blockProps("sg:red_sign"), null, rt);
                var ws = (MarrowBlockBases.MarrowWallSignBlock) MarrowBlockBases.create(
                    signBlockDef(1, "sg:red_wall_sign", McntDefs.BLOCK_BASE_WALL_SIGN, "sg:red_sign", 0),
                    blockProps("sg:red_wall_sign"), ss.defaultBlockState(), rt);
                var cs = (MarrowBlockBases.MarrowCeilingHangingSignBlock) MarrowBlockBases.create(
                    signBlockDef(2, "sg:red_hanging_sign", McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN, "sg:canvas_red", 0x80),
                    blockProps("sg:red_hanging_sign"), null, rt);
                var whs = (MarrowBlockBases.MarrowWallHangingSignBlock) MarrowBlockBases.create(
                    signBlockDef(3, "sg:red_wall_hanging_sign", McntDefs.BLOCK_BASE_WALL_HANGING_SIGN, "sg:red_hanging_sign", 0),
                    blockProps("sg:red_wall_hanging_sign"), cs.defaultBlockState(), rt);
                var solo = (MarrowBlockBases.MarrowStandingSignBlock) MarrowBlockBases.create(
                    signBlockDef(4, "sg:solo_sign", McntDefs.BLOCK_BASE_STANDING_SIGN, "sg:canvas_red", 0),
                    blockProps("sg:solo_sign"), null, rt);

                checkEq("sg/canvas_red", ss.type().name(), "standing sign WoodType.name()");
                checkEq("sg/canvas_red", ws.type().name(), "wall sign inherits WoodType");
                checkEq(ws, ss.pairedWallBlock(), "standing sign links pairedWallBlock");
                checkEq(whs, cs.pairedWallBlock(), "ceiling hanging sign links pairedWallBlock");
                checkEq(DyeColor.WHITE, ss.defaultTextColor, "standing sign defaultTextColor WHITE");
                checkEq(DyeColor.WHITE, ws.defaultTextColor, "wall sign inherits defaultTextColor WHITE");
                checkEq(DyeColor.WHITE, cs.defaultTextColor, "ceiling hanging sign defaultTextColor WHITE");
                checkEq(DyeColor.WHITE, whs.defaultTextColor, "wall hanging sign inherits defaultTextColor WHITE");
                checkEq(DyeColor.BLACK, solo.defaultTextColor, "unset param defaults to BLACK");

                // 2. Boot-time Mc264ItemProps.registerModItem.
                Map<String, Block> byId = new LinkedHashMap<>();
                byId.put("sg:red_sign", ss);
                byId.put("sg:red_wall_sign", ws);
                byId.put("sg:red_hanging_sign", cs);
                byId.put("sg:red_wall_hanging_sign", whs);
                byId.put("sg:solo_sign", solo);

                Item bootSign = Mc264ItemProps.registerModItem(
                    itemDef(0, "sg:red_sign", 0, 0, ""), Identifier.parse("sg:red_sign"), byId, Map.of(), rt);
                Item bootHanging = Mc264ItemProps.registerModItem(
                    itemDef(1, "sg:red_hanging_sign", 2, 0, ""), Identifier.parse("sg:red_hanging_sign"), byId, Map.of(), rt);
                Item bootSolo = Mc264ItemProps.registerModItem(
                    itemDef(2, "sg:solo_sign", 4, 0, ""), Identifier.parse("sg:solo_sign"), byId, Map.of(), rt);
                Item bootAlias = Mc264ItemProps.registerModItem(
                    itemDef(3, "sg:red_sign_alias", 0, ItemExtras.FLAG_USE_ITEM_DESC_PREFIX, "sg:red_sign"),
                    Identifier.parse("sg:red_sign_alias"), byId, Map.of(), rt);
                bindEmpty("sg:red_sign");
                bindEmpty("sg:red_hanging_sign");
                bindEmpty("sg:solo_sign");
                bindEmpty("sg:red_sign_alias");

                check(bootSign instanceof StandingAndWallBlockItem && !(bootSign instanceof HangingSignItem),
                    "registerModItem standing sign is StandingAndWallBlockItem (got " + bootSign.getClass().getSimpleName() + ")");
                check(bootHanging instanceof HangingSignItem,
                    "registerModItem hanging sign is HangingSignItem (got " + bootHanging.getClass().getSimpleName() + ")");
                check(bootSolo instanceof MarrowBlockItem,
                    "registerModItem unpaired standing sign falls back to MarrowBlockItem");
                checkEq(bootSign, Item.BY_BLOCK.get(ss), "boot BY_BLOCK standing sign");
                checkEq(bootSign, Item.BY_BLOCK.get(ws), "boot BY_BLOCK wall sign (not overwritten by alias)");
                checkEq(bootHanging, Item.BY_BLOCK.get(cs), "boot BY_BLOCK ceiling hanging sign");
                checkEq(bootHanging, Item.BY_BLOCK.get(whs), "boot BY_BLOCK wall hanging sign");
                checkEq("block.sg.red_sign", bootSign.getDescriptionId(), "boot sign default block desc prefix");
                checkEq("item.sg.red_sign_alias", bootAlias.getDescriptionId(), "boot sign honors FLAG_USE_ITEM_DESC_PREFIX");
                check(!new ItemStack(bootSign).has(DataComponents.SIGN_TEXT_FRONT), "boot sign leaves SIGN_TEXT_FRONT unset");
                check(!new ItemStack(bootSign).has(DataComponents.SIGN_TEXT_BACK), "boot sign leaves SIGN_TEXT_BACK unset");

                // 3. Hot-join Mc264Adapter.registerItemDef uses the same helper and preserves MITX flags.
                var joinSs = (MarrowBlockBases.MarrowStandingSignBlock) MarrowBlockBases.create(
                    signBlockDef(10, "sg:join_sign", McntDefs.BLOCK_BASE_STANDING_SIGN, "sg:canvas_red", 0x80),
                    blockProps("sg:join_sign"), null, rt);
                var joinWs = (MarrowBlockBases.MarrowWallSignBlock) MarrowBlockBases.create(
                    signBlockDef(11, "sg:join_wall_sign", McntDefs.BLOCK_BASE_WALL_SIGN, "sg:join_sign", 0),
                    blockProps("sg:join_wall_sign"), joinSs.defaultBlockState(), rt);
                var joinCs = (MarrowBlockBases.MarrowCeilingHangingSignBlock) MarrowBlockBases.create(
                    signBlockDef(12, "sg:join_hanging_sign", McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN, "sg:canvas_red", 0x80),
                    blockProps("sg:join_hanging_sign"), null, rt);
                var joinWhs = (MarrowBlockBases.MarrowWallHangingSignBlock) MarrowBlockBases.create(
                    signBlockDef(13, "sg:join_wall_hanging_sign", McntDefs.BLOCK_BASE_WALL_HANGING_SIGN, "sg:join_hanging_sign", 0),
                    blockProps("sg:join_wall_hanging_sign"), joinCs.defaultBlockState(), rt);

                Mc264Adapter adapter = new Mc264Adapter(rt);
                Item joinSign = adapter.registerItemDef(
                    itemDef(10, "sg:join_sign", 10, ItemExtras.FLAG_USE_ITEM_DESC_PREFIX, ""),
                    Identifier.parse("sg:join_sign"), joinSs, null);
                Item joinHanging = adapter.registerItemDef(
                    itemDef(11, "sg:join_hanging_sign", 12, 0, ""),
                    Identifier.parse("sg:join_hanging_sign"), joinCs, null);
                bindEmpty("sg:join_sign");
                bindEmpty("sg:join_hanging_sign");

                check(joinSign instanceof StandingAndWallBlockItem && !(joinSign instanceof HangingSignItem),
                    "registerItemDef standing sign is StandingAndWallBlockItem");
                check(joinHanging instanceof HangingSignItem,
                    "registerItemDef hanging sign is HangingSignItem");
                checkEq(joinSign, Item.BY_BLOCK.get(joinSs), "join BY_BLOCK standing sign");
                checkEq(joinSign, Item.BY_BLOCK.get(joinWs), "join BY_BLOCK wall sign");
                checkEq(joinHanging, Item.BY_BLOCK.get(joinCs), "join BY_BLOCK ceiling hanging sign");
                checkEq(joinHanging, Item.BY_BLOCK.get(joinWhs), "join BY_BLOCK wall hanging sign");
                checkEq("item.sg.join_sign", joinSign.getDescriptionId(), "join sign honors FLAG_USE_ITEM_DESC_PREFIX");
                checkEq("block.sg.join_hanging_sign", joinHanging.getDescriptionId(), "join hanging sign default block desc prefix");

                // 4. setPlacedBy restores defaultTextColor across all 4 sign subclasses.
                StubSignLevel lvl = newStubLevel();
                verifyPlacedByColor("standing", ss, false, bootSign, lvl);
                verifyPlacedByColor("wall", ws, false, bootSign, lvl);
                verifyPlacedByColor("ceiling_hanging", cs, true, bootHanging, lvl);
                verifyPlacedByColor("wall_hanging", whs, true, bootHanging, lvl);
            } finally {
                rt.shutdown();
            }
        }
    }
}