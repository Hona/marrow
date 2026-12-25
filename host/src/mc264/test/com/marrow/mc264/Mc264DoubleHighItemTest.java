package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.Xxh64;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class Mc264DoubleHighItemTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264DoubleHighItemTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264DoubleHighItemTest.class.getClassLoader();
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
            System.out.println("[Mc264DoubleHighItemTest] SKIPPED: compile-only MARROW_MC264_CP");
            return;
        }
        BootstrapRunner.run();
        System.out.println("[Mc264DoubleHighItemTest] PASS (" + checks + " checks)");
    }

    private static final class BootstrapRunner {
        private static final class RecordingLevel extends ClientLevel {
            boolean waterAbove;
            final List<BlockPos> placedPos = new ArrayList<>();
            final List<BlockState> placedState = new ArrayList<>();
            final List<Integer> placedFlags = new ArrayList<>();

            RecordingLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return Blocks.AIR.defaultBlockState();
            }

            @Override
            public boolean isWaterAt(BlockPos pos) {
                return waterAbove;
            }

            @Override
            public boolean setBlock(BlockPos pos, BlockState state, int flags) {
                placedPos.add(pos);
                placedState.add(state);
                placedFlags.add(flags);
                return true;
            }
        }

        private static final class TestPlaceContext extends BlockPlaceContext {
            TestPlaceContext(Level level, BlockPos pos, ItemStack stack) {
                super(level, null, InteractionHand.MAIN_HAND, stack,
                    new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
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

        private static BlockBehaviour.Properties props(String name) {
            return BlockBehaviour.Properties.of().setId(ResourceKey.create(Registries.BLOCK, Identifier.parse("dh:" + name)));
        }

        private static ItemDef88 def(int id, String name, int mitxFlags) {
            ItemDef88 base = new ItemDef88(
                id, name, Xxh64.hash(name), 0, 0, 1, 0, 0, 0, ItemDef88.ITEM_BLOCK_ITEM, 0, 0,
                0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f,
                ItemDef88.ITEM_NO_ANVIL | ItemDef88.ITEM_NO_CONTAINER_NEST, 0L, id, 0,
                McntDefs.CREATIVE_TAB_UNASSIGNED, 0
            );
            ItemExtras ex = new ItemExtras(
                mitxFlags, 0f, 0, 40, 0, ItemExtras.USE_ANIM_BOW, 0, 0, 0,
                "", "", "", "", "", "", "", "", "", List.of(), List.of()
            );
            return base.withExtras(ex).withDisplay(new ItemDisplay(
                new ItemDisplay.BarDef(
                    ItemDisplay.BAR_VIS_ALWAYS, ItemDisplay.BAR_COLOR_FIXED_RGB, 0, 100L, 0x336699, "m:v", "", ""
                ),
                List.of()
            ));
        }

        private static void bindEmpty(Identifier id) {
            BuiltInRegistries.ITEM.getOrThrow(ResourceKey.create(Registries.ITEM, id))
                .bindComponents(DataComponentMap.EMPTY);
        }

        private static void verifyItem(String label, Item it) {
            ItemStack stack = new ItemStack(it);
            check(it instanceof MarrowBlockItem, label + " is MarrowBlockItem (got " + it.getClass().getSimpleName() + ")");
            check(Mc264ItemDisplay.isNoAnvil(stack), label + " honors ITEM_NO_ANVIL");
            check(!it.canFitInsideContainerItems(), label + " honors ITEM_NO_CONTAINER_NEST");
            check(it.isBarVisible(stack), label + " honors custom bar");
            checkEq(40, it.getUseDuration(stack, null), label + " honors continuous use duration");
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            unfreeze(BuiltInRegistries.BLOCK);
            unfreeze(BuiltInRegistries.ITEM);

            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), Files.createTempDirectory("mc264-double-high"),
                HostAbi.MC_26_4_1, true, false, true
            );
            try {
                Map<String, Block> byId = new LinkedHashMap<>();
                Block cube = new MarrowBlock(0, props("cube"), true, null, null, rt);
                Block door = new MarrowBlockBases.MarrowDoorBlock(1, BlockSetType.STONE, props("door"), rt, null);
                Block tall = new MarrowBlock(2, props("tall"), true, null, null, rt);
                byId.put("dh:cube", cube);
                byId.put("dh:door", door);
                byId.put("dh:tall", tall);

                Item cubeItem = Mc264ItemProps.registerModItem(def(0, "dh:cube", 0), Identifier.parse("dh:cube"), byId, Map.of(), rt);
                Item doorItem = Mc264ItemProps.registerModItem(def(1, "dh:door", 0), Identifier.parse("dh:door"), byId, Map.of(), rt);
                Item tallItem = Mc264ItemProps.registerModItem(def(2, "dh:tall", ItemExtras.FLAG_DOUBLE_HIGH), Identifier.parse("dh:tall"), byId, Map.of(), rt);
                bindEmpty(Identifier.parse("dh:cube"));
                bindEmpty(Identifier.parse("dh:door"));
                bindEmpty(Identifier.parse("dh:tall"));

                verifyItem("registerModItem cube", cubeItem);
                verifyItem("registerModItem door", doorItem);
                verifyItem("registerModItem double_high", tallItem);

                Mc264Adapter adapter = new Mc264Adapter(rt);
                Item joinDoor = adapter.registerItemDef(def(3, "dh:join_door", 0), Identifier.parse("dh:join_door"), door, null);
                Item joinTall = adapter.registerItemDef(def(4, "dh:join_tall", ItemExtras.FLAG_DOUBLE_HIGH), Identifier.parse("dh:join_tall"), tall, null);
                bindEmpty(Identifier.parse("dh:join_door"));
                bindEmpty(Identifier.parse("dh:join_tall"));

                verifyItem("registerItemDef door", joinDoor);
                verifyItem("registerItemDef double_high", joinTall);

                Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                RecordingLevel lvl = (RecordingLevel) Class.forName("sun.misc.Unsafe")
                    .getMethod("allocateInstance", Class.class).invoke(unsafe, RecordingLevel.class);
                Field placedPosF = RecordingLevel.class.getDeclaredField("placedPos");
                placedPosF.setAccessible(true);
                placedPosF.set(lvl, new ArrayList<BlockPos>());
                Field placedStateF = RecordingLevel.class.getDeclaredField("placedState");
                placedStateF.setAccessible(true);
                placedStateF.set(lvl, new ArrayList<BlockState>());
                Field placedFlagsF = RecordingLevel.class.getDeclaredField("placedFlags");
                placedFlagsF.setAccessible(true);
                placedFlagsF.set(lvl, new ArrayList<Integer>());

                Method placeBlock = BlockItem.class.getDeclaredMethod("placeBlock", BlockPlaceContext.class, BlockState.class);
                placeBlock.setAccessible(true);

                BlockPos origin = new BlockPos(10, 64, 10);
                lvl.waterAbove = false;
                TestPlaceContext ctxAir = new TestPlaceContext(lvl, origin, new ItemStack(doorItem));
                check(Boolean.TRUE.equals(placeBlock.invoke(doorItem, ctxAir, door.defaultBlockState())), "placeBlock air succeeds");
                checkEq(2, lvl.placedPos.size(), "placeBlock writes above and target block");
                checkEq(origin.above(), lvl.placedPos.get(0), "first setBlock clears above");
                checkEq(Blocks.AIR.defaultBlockState(), lvl.placedState.get(0), "above cleared to AIR when dry");
                checkEq(27, lvl.placedFlags.get(0), "above cleared with vanilla flag 27");
                checkEq(origin, lvl.placedPos.get(1), "second setBlock places lower state");
                checkEq(door.defaultBlockState(), lvl.placedState.get(1), "lower state placed");

                lvl.placedPos.clear();
                lvl.placedState.clear();
                lvl.placedFlags.clear();
                lvl.waterAbove = true;
                TestPlaceContext ctxWater = new TestPlaceContext(lvl, origin, new ItemStack(doorItem));
                check(Boolean.TRUE.equals(placeBlock.invoke(doorItem, ctxWater, door.defaultBlockState())), "placeBlock water succeeds");
                checkEq(Blocks.WATER.defaultBlockState(), lvl.placedState.get(0), "above cleared to WATER when submerged");
                checkEq(27, lvl.placedFlags.get(0), "water clear uses vanilla flag 27");
            } finally {
                rt.shutdown();
            }
        }
    }
}
