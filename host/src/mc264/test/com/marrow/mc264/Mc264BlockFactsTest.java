package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.marrow.hostcore.BlockFactsCodec;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;

/** Builds block facts at the point where a dedicated server does: blocks are registered, tags are not bound. */
public final class Mc264BlockFactsTest {
    private static int checks;

    private Mc264BlockFactsTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) throws Exception {
        check(BlockFactsCodec.BLOCK_OPENS_BY_HAND == (1 << 28), "BLOCK_OPENS_BY_HAND == 1<<28");
        check((BlockFactsCodec.BLOCK_OPENS_BY_HAND & 0x0FFF_FFFF) == 0,
            "BLOCK_OPENS_BY_HAND is disjoint from bits 0..27");
        if (Mc264BlockFactsTest.class.getClassLoader().getResource("org/slf4j/LoggerFactory.class") == null) {
            System.out.println("[Mc264BlockFactsTest] PASS (bootstrap skipped, " + checks + " checks)");
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        byte[] facts = testBuildBeforeTagsAreBound();
        testOpensByHandBeforeTagsAreBound(facts);
        testConnectionExceptionsMatchVanilla();
        System.out.println("[Mc264BlockFactsTest] PASS (" + checks + " checks, trapDoorAccessWoven="
            + (Blocks.OAK_TRAPDOOR instanceof TrapDoorAccess) + ")");
    }

    private static byte[] testBuildBeforeTagsAreBound() throws Exception {
        Field tags = Holder.Reference.class.getDeclaredField("tags");
        tags.setAccessible(true);
        for (Block block : BuiltInRegistries.BLOCK) {
            tags.set(BuiltInRegistries.BLOCK.wrapAsHolder(block), null);
        }
        boolean tagsBound = true;
        try {
            Block.isExceptionForConnection(Blocks.STONE.defaultBlockState());
        } catch (IllegalStateException unbound) {
            tagsBound = false;
        }
        check(!tagsBound, "tags are not bound, as before a dedicated server freezes its registries");
        byte[] facts = Mc264BlockFacts.buildMbf1(Map.of(), false);
        check(facts != null && facts.length > Block.BLOCK_STATE_REGISTRY.size(), "block facts are built without tags");
        return facts;
    }

    private static boolean hasOpensByHand(ByteBuffer buf, Block block) {
        int sid = Block.BLOCK_STATE_REGISTRY.getId(block.defaultBlockState());
        int flags = buf.getInt(BlockFactsCodec.MBF1_HEADER_BYTES + sid * 16);
        return (flags & BlockFactsCodec.BLOCK_OPENS_BY_HAND) != 0;
    }

    private static void testOpensByHandBeforeTagsAreBound(byte[] facts) {
        ByteBuffer buf = ByteBuffer.wrap(facts).order(ByteOrder.LITTLE_ENDIAN);
        check(hasOpensByHand(buf, Blocks.OAK_DOOR), "OAK_DOOR opens by hand without bound tags");
        for (Block copperDoor : Blocks.COPPER_DOOR.asList()) {
            check(hasOpensByHand(buf, copperDoor),
                BuiltInRegistries.BLOCK.getKey(copperDoor) + " opens by hand without bound tags");
        }
        check(!hasOpensByHand(buf, Blocks.IRON_DOOR), "IRON_DOOR does not open by hand");
        check(hasOpensByHand(buf, Blocks.OAK_FENCE_GATE), "OAK_FENCE_GATE opens by hand without bound tags");
        check(!hasOpensByHand(buf, Blocks.IRON_TRAPDOOR), "IRON_TRAPDOOR does not open by hand");
        check(!hasOpensByHand(buf, Blocks.STONE), "STONE does not open by hand");
        // Full -javaagent coverage (including MarrowBlockBases) runs in Mc264RegistrySwapTest;
        // also verify vanilla trapdoors here when launched with -javaagent:marrow-agent-core.jar.
        if (Blocks.OAK_TRAPDOOR instanceof TrapDoorAccess) {
            check(hasOpensByHand(buf, Blocks.OAK_TRAPDOOR), "OAK_TRAPDOOR opens by hand without bound tags");
            for (Block copperTd : Blocks.COPPER_TRAPDOOR.asList()) {
                check(hasOpensByHand(buf, copperTd),
                    BuiltInRegistries.BLOCK.getKey(copperTd) + " opens by hand without bound tags");
            }
        }
    }

    private static void testConnectionExceptionsMatchVanilla() throws Exception {
        Set<Block> shulkerBoxes = new HashSet<>();
        String tag = "/data/minecraft/tags/block/shulker_boxes.json";
        try (InputStream in = Block.class.getResourceAsStream(tag)) {
            for (JsonElement id : JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonArray("values")) {
                shulkerBoxes.add(BuiltInRegistries.BLOCK.getValue(Identifier.parse(id.getAsString())));
            }
        }
        check(shulkerBoxes.size() == 17, "vanilla tag lists 17 shulker boxes, got " + shulkerBoxes.size());
        Set<Block> named = Set.of(
            Blocks.BARRIER, Blocks.CARVED_PUMPKIN, Blocks.JACK_O_LANTERN, Blocks.MELON, Blocks.PUMPKIN);
        for (Block block : BuiltInRegistries.BLOCK) {
            boolean vanilla = block instanceof LeavesBlock || named.contains(block) || shulkerBoxes.contains(block);
            check(Mc264BlockFacts.isExceptionForConnection(block) == vanilla,
                "connection exception of " + BuiltInRegistries.BLOCK.getKey(block) + " is " + vanilla);
        }
    }
}
