package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerOpsCodec;
import java.nio.charset.StandardCharsets;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;

/**
 * Pure unit tests for {@link Mc264WorldOps} (SNBT lexical &amp; parsed-tag bounds, forbidden
 * entity/block-entity IDs, Marrow wrapper-key rejection, UTF-8 truncation, world-border wire
 * encoding, horizontal shape-box rotation, and additive {@code BLK_*} / {@code EV_FLAG_*} bits).
 */
public final class Mc264WorldOpsTest {
    private static int checks;

    private Mc264WorldOpsTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264WorldOpsTest] " + msg);
        }
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + " (expected=" + exp + " got=" + got + ")");
    }

    private static void checkNear(float exp, float got, String msg) {
        check(Math.abs(exp - got) < 1e-5f, msg + " (expected=" + exp + " got=" + got + ")");
    }

    public static void main(String[] args) {
        // 1. Additive BLK_* and EV_FLAG_ITEM_CRAFTED bits are disjoint.
        checkEq(1 << 18, McntDefs.BLK_UNBREAKABLE_WHEN_ACTIVE, "BLK_UNBREAKABLE_WHEN_ACTIVE");
        checkEq(1 << 19, McntDefs.BLK_BYPASS_SPAWN_PROTECTION, "BLK_BYPASS_SPAWN_PROTECTION");
        checkEq(1 << 20, McntDefs.BLK_PROTECT_FROM_END_PLATFORM, "BLK_PROTECT_FROM_END_PLATFORM");
        checkEq(1 << 13, HostCoreRuntime.EV_FLAG_ITEM_CRAFTED, "EV_FLAG_ITEM_CRAFTED");
        check((HostCoreRuntime.EV_FLAG_ITEM_CRAFTED & HostCoreRuntime.EV_FLAG_ITEM_STACK_ON_OTHER) == 0,
            "EV_FLAG_ITEM_CRAFTED disjoint");

        // 2. SNBT lexical depth & quote-aware pre-scan.
        check(PlayerOpsCodec.checkSnbtLexicalBounds("{}", 32), "empty compound");
        check(PlayerOpsCodec.checkSnbtLexicalBounds("{a:\"{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{\"}", 4),
            "braces inside quotes ignored");
        check(PlayerOpsCodec.checkSnbtLexicalBounds("{a:'\\\\\\\\',b:\"\\\"{\"}", 2),
            "escaped backslash and quote");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("{a:\"unclosed}", 32), "unclosed quote rejected");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("{{}", 32), "unbalanced open rejected");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("{}}", 32), "unbalanced close rejected");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("[1,2]", 32), "non-compound root rejected");
        String deep32 = "{a:".repeat(31) + "{}" + "}".repeat(31);
        String deep33 = "{a:".repeat(32) + "{}" + "}".repeat(32);
        check(PlayerOpsCodec.checkSnbtLexicalBounds(deep32, 32), "depth 32 allowed");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds(deep33, 32), "depth 33 rejected");

        // 3. Strict UTF-8 + forbidden entity/block-entity IDs (pure, no LogUtils needed).
        check(Mc264WorldOps.decodeStrictUtf8(new byte[] { (byte) 0xFF }, 0, 1) == null, "invalid utf8 rejected");
        check(Mc264WorldOps.isForbiddenEntityId("minecraft:player"), "forbid player");
        check(Mc264WorldOps.isForbiddenEntityId("player"), "forbid bare player");
        check(Mc264WorldOps.isForbiddenEntityId("minecraft:command_block_minecart"), "forbid cmd minecart");
        check(Mc264WorldOps.isForbiddenEntityId("minecraft:spawner_minecart"), "forbid spawner minecart");
        check(!Mc264WorldOps.isForbiddenEntityId("minecraft:zombie"), "allow zombie");
        check(Mc264WorldOps.isForbiddenBlockEntityId("minecraft:command_block"), "forbid cmd block BE");
        check(Mc264WorldOps.isForbiddenBlockEntityId("jigsaw"), "forbid bare jigsaw BE");
        check(!Mc264WorldOps.isForbiddenBlockEntityId("minecraft:chest"), "allow chest BE");

        // 4-5. CompoundTag / TagParser checks (require com.mojang.logging.LogUtils + slf4j on runtime CP).
        boolean ranNbt = false;
        if (hasRuntimeLogging()) {
            runNbtChecks(deep33);
            ranNbt = true;
        }

        // 6. UTF-8 boundary-safe truncation.
        byte[] cjk = "a\u5251b".getBytes(StandardCharsets.UTF_8); // 1 + 3 + 1 = 5 B
        checkEq(1, Mc264WorldOps.truncateUtf8(cjk, 2), "truncate mid-3byte -> 1");
        checkEq(1, Mc264WorldOps.truncateUtf8(cjk, 3), "truncate mid-3byte 3 -> 1");
        checkEq(4, Mc264WorldOps.truncateUtf8(cjk, 4), "truncate after 3byte -> 4");
        checkEq(5, Mc264WorldOps.truncateUtf8(cjk, 10), "truncate full -> 5");

        // 7. WorldBorderInfo wire encoding (80 B) + NaN sanitization.
        byte[] wb = new byte[PlayerOpsCodec.WORLD_BORDER_WIRE_BYTES];
        Mc264WorldOps.encodeWorldBorder(wb, 0, 10.5, -20.25, 100.0, -39.5, -70.25, 60.5, 29.75, Double.NaN, 5.0, 8, 15);
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(wb, 0)) == 10.5, "wb cx");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(wb, 16)) == 100.0, "wb size");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(wb, 56)) == 0.0, "wb NaN sanitized");
        checkEq(8, PlayerOpsCodec.le32(wb, 72), "wb warnBlocks");
        checkEq(15, PlayerOpsCodec.le32(wb, 76), "wb warnTime");

        // 8. BlockShapeBox validation & horizontal rotation.
        check(Mc264WorldOps.isValidShapeBox(0f, 0f, 0f, 1f, 1f, 1f), "unit box valid");
        check(!Mc264WorldOps.isValidShapeBox(0.5f, 0f, 0f, 0.5f, 1f, 1f), "degenerate box invalid");
        check(!Mc264WorldOps.isValidShapeBox(Float.NaN, 0f, 0f, 1f, 1f, 1f), "NaN box invalid");
        check(!Mc264WorldOps.isValidShapeBox(-1.5f, 0f, 0f, 1f, 1f, 1f), "out-of-range box invalid");
        float[] east = Mc264WorldOps.rotateBoxHorizontal(0.25f, 0f, 0f, 0.75f, 1f, 0.5f, 1);
        checkNear(0.5f, east[0], "east x0");
        checkNear(0.25f, east[2], "east z0");
        checkNear(1.0f, east[3], "east x1");
        checkNear(0.75f, east[5], "east z1");
        float[] south = Mc264WorldOps.rotateBoxHorizontal(0.25f, 0f, 0f, 0.75f, 1f, 0.5f, 2);
        checkNear(0.5f, south[2], "south z0");
        checkNear(1.0f, south[5], "south z1");

        System.out.println("[Mc264WorldOpsTest] PASS (" + checks + " checks"
            + (ranNbt ? ", incl. NBT" : "; NBT skipped on compile-only CP") + ")");
    }

    private static boolean hasRuntimeLogging() {
        try {
            Class.forName("com.mojang.logging.LogUtils");
            Class.forName("org.slf4j.LoggerFactory");
            Class.forName("com.mojang.authlib.properties.Property");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void runNbtChecks(String deep33) {
        byte[] empty = new byte[0];
        CompoundTag ec = Mc264WorldOps.parseBoundedSnbt(empty, 0, 0);
        check(ec != null && ec.isEmpty(), "empty snbt -> empty compound");
        byte[] okSnbt = "{foo:1,bar:[2,3],s:\"hi\"}".getBytes(StandardCharsets.UTF_8);
        CompoundTag okTag = Mc264WorldOps.parseBoundedSnbt(okSnbt, 0, okSnbt.length);
        check(okTag != null && okTag.contains("foo") && okTag.contains("bar"), "valid snbt parsed");
        byte[] badDepth = deep33.getBytes(StandardCharsets.UTF_8);
        check(Mc264WorldOps.parseBoundedSnbt(badDepth, 0, badDepth.length) == null, "deep33 parse rejected");
        byte[] huge = new byte[PlayerOpsCodec.SNBT_MAX_BYTES + 1];
        check(Mc264WorldOps.parseBoundedSnbt(huge, 0, huge.length) == null, "oversized snbt rejected");
        byte[] syntaxErr = "{foo:}".getBytes(StandardCharsets.UTF_8);
        check(Mc264WorldOps.parseBoundedSnbt(syntaxErr, 0, syntaxErr.length) == null, "syntax error rejected");

        CompoundTag bigArr = new CompoundTag();
        bigArr.put("x", new IntArrayTag(new int[100_000]));
        check(!Mc264WorldOps.checkTagBudget(bigArr, 32, 2048, 262_144), "big int array exceeds byte budget");
        ListTag many = new ListTag();
        for (int i = 0; i < 10; i++) {
            many.add(new CompoundTag());
        }
        check(!Mc264WorldOps.checkTagBudget(many, 32, 5, 262_144), "node cap enforced");
        check(Mc264WorldOps.checkTagBudget(many, 32, 11, 262_144), "node cap exact pass");

        CompoundTag wrap = new CompoundTag();
        wrap.putString("marrow:mcp1", "x");
        check(Mc264WorldOps.containsMarrowWrapperKey(wrap), "reject marrow:mcp1");
        CompoundTag patchBad = new CompoundTag();
        patchBad.put("minecraft:custom_data", wrap);
        check(!Mc264WorldOps.validateComponentPatchTag(patchBad), "reject patch with marrow:mcp1");
        CompoundTag bed = new CompoundTag();
        bed.putString("id", "minecraft:command_block");
        CompoundTag patchBed = new CompoundTag();
        patchBed.put("minecraft:block_entity_data", bed);
        check(!Mc264WorldOps.validateComponentPatchTag(patchBed), "reject patch with command_block BE");
        CompoundTag patchOk = new CompoundTag();
        CompoundTag cdOk = new CompoundTag();
        cdOk.putString("marrow_other_mcp1", "ok");
        patchOk.put("minecraft:custom_data", cdOk);
        check(Mc264WorldOps.validateComponentPatchTag(patchOk), "allow non-reserved custom_data key");
    }
}
