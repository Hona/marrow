package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.charset.StandardCharsets;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/**
 * Unit tests for Pillar R PR 2: {@code ED_FLAG_*} bits 15..19, {@code HC_*} 145..153,
 * {@code SYNC_OP_NARRATE = 610}, narrator validation/rate-limit/headless guard,
 * {@link Mc264WorldTelemetry} bad-arg checks, and (with runtime CP) {@code Data.fluid_info},
 * {@code formatPossibleProps}, and {@code encodeComponentsTag} + loot-seed redaction.
 */
public final class Mc264PillarRPr2Test {
    private static int checks;

    private Mc264PillarRPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarRPr2Test] " + msg);
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + ": expected " + exp + " got " + got);
    }

    private static boolean hasClass(String name) {
        try { Class.forName(name, false, Mc264PillarRPr2Test.class.getClassLoader()); return true; }
        catch (Throwable t) { return false; }
    }

    private static void testConstantsAndValidation() {
        checkEq(1 << 15, ServerEventCodec.ED_FLAG_USING_ITEM, "ED_FLAG_USING_ITEM");
        checkEq(1 << 16, ServerEventCodec.ED_FLAG_IN_WATER_OR_RAIN, "ED_FLAG_IN_WATER_OR_RAIN");
        checkEq(1 << 17, ServerEventCodec.ED_FLAG_SHEARABLE, "ED_FLAG_SHEARABLE");
        checkEq(1 << 18, ServerEventCodec.ED_FLAG_IS_ANIMAL, "ED_FLAG_IS_ANIMAL");
        checkEq(1 << 19, ServerEventCodec.ED_FLAG_IS_MINECART, "ED_FLAG_IS_MINECART");

        for (int op = HostCallCodec.HC_ENTITY_SOUNDS; op <= HostCallCodec.HC_FLUID_INFO; op++) {
            check(HostCallCodec.isHostCallOp(op), "isHostCallOp " + op);
        }
        checkEq(155, HostCallCodec.HC_ENTITY_SOUNDS, "HC_ENTITY_SOUNDS");
        checkEq(163, HostCallCodec.HC_FLUID_INFO, "HC_FLUID_INFO");
        checkEq(610, ClientMediaCodec.SYNC_OP_NARRATE, "SYNC_OP_NARRATE");
        check(ClientMediaCodec.isClientSyncOp(610), "610 isClientSyncOp");
        check(!ClientMediaCodec.isClientSyncOp(611), "611 unassigned");
        check(!ClientMediaCodec.isCommonSyncOp(610), "610 not common");

        // Narrate payload validation & rate limit helper (pure, no MC classes).
        byte[] ok = "Hello".getBytes(StandardCharsets.UTF_8);
        check(Mc264ClientVoices.isValidNarrateText(ok, 0, ok.length), "valid narrate text");
        check(!Mc264ClientVoices.isValidNarrateText(ok, 0, 0), "reject empty narrate");
        check(!Mc264ClientVoices.isValidNarrateText(new byte[257], 0, 257), "reject >256 narrate");
        byte[] ctrl = "Hi\n".getBytes(StandardCharsets.UTF_8);
        check(!Mc264ClientVoices.isValidNarrateText(ctrl, 0, ctrl.length), "reject newline narrate");
        byte[] badUtf8 = new byte[] { (byte) 0xFF, (byte) 0xFE };
        check(!Mc264ClientVoices.isValidNarrateText(badUtf8, 0, 2), "reject invalid UTF-8 narrate");
        check(Mc264ClientVoices.tryAcquireNarrateSlot(10_000_000_000L), "first narrate allowed");
        check(!Mc264ClientVoices.tryAcquireNarrateSlot(10_500_000_000L), "within 1s rate-limited");
        check(Mc264ClientVoices.tryAcquireNarrateSlot(11_000_000_000L), "after 1s allowed");
        Mc264ClientVoices.resetNarrateRateLimit();
        check(Mc264ClientVoices.tryAcquireNarrateSlot(11_100_000_000L), "reset clears rate limit");
        Mc264ClientVoices.resetNarrateRateLimit();

        // Bad-arg checks on Mc264WorldTelemetry.
        byte[] out = new byte[64];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcEntitySounds(null, new byte[4], 4, out, 64), "sounds bad len");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264WorldTelemetry.hcEntitySounds(null, new byte[8], 8, out, 16), "sounds small out");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcEntityContainerSlots(null, new byte[8], 8, out, 64), "cont bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcWorldTelemetry(null, new byte[8], 8, out, 64), "wt bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcItemMetaEx(null, new byte[8], 8, out, 64), "meta bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcItemDestroySpeed(null, new byte[8], 8, out, 64), "spd bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcItemComponentsSnbt(null, new byte[8], 8, out, 64), "snbt bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcItemTooltipLinesServer(null, new byte[8], 8, out, 64), "tt bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcBlockPossibleProps(null, new byte[4], 4, out, 64), "props bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcFluidInfo(new byte[4], 4, out, 64), "fluid bad len");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264WorldTelemetry.hcFluidInfo(new byte[8], 8, out, 56), "fluid small out");
    }

    private static void testBootstrapped() {
        if (!hasClass("org.slf4j.LoggerFactory") || !hasClass("io.netty.handler.codec.DecoderException")) {
            System.out.println("[Mc264PillarRPr2Test] skipping Bootstrap checks (compile-only CP)");
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        // FluidInfo: water, lava, empty
        byte[] req = new byte[8];
        byte[] out = new byte[57];
        HostCallCodec.putLe64(req, 0, Xxh64.hash("minecraft:water"));
        checkEq(57, Mc264WorldTelemetry.hcFluidInfo(req, 8, out, 57), "water len");
        checkEq(1, out[0], "water present");
        check(HostCallCodec.getLe32(out, 1) > 0, "water block_state_id > 0");
        checkEq(1000, HostCallCodec.getLe32(out, 5), "water density");
        checkEq(300_000, HostCallCodec.getLe32(out, 13), "water temp_mk");
        checkEq(Xxh64.hash("minecraft:water_bucket"), HostCallCodec.getLe64(out, 17), "water bucket");
        checkEq(Xxh64.hash("minecraft:item.bucket.fill"), HostCallCodec.getLe64(out, 25), "water fill sound");
        checkEq(Xxh64.hash("minecraft:item.bucket.empty"), HostCallCodec.getLe64(out, 33), "water empty sound");
        checkEq(Xxh64.hash("minecraft:block.fire.extinguish"), HostCallCodec.getLe64(out, 41), "water vaporize sound");
        checkEq(0, out[49], "water lum");

        HostCallCodec.putLe64(req, 0, Xxh64.hash("minecraft:lava"));
        checkEq(57, Mc264WorldTelemetry.hcFluidInfo(req, 8, out, 57), "lava len");
        checkEq(1, out[0], "lava present");
        checkEq(3000, HostCallCodec.getLe32(out, 5), "lava density");
        checkEq(6000, HostCallCodec.getLe32(out, 9), "lava viscosity");
        checkEq(1_300_000, HostCallCodec.getLe32(out, 13), "lava temp_mk");
        checkEq(15, out[49], "lava lum");
        checkEq(0, HostCallCodec.getLe64(out, 41), "lava vaporize 0");

        HostCallCodec.putLe64(req, 0, Xxh64.hash("minecraft:empty"));
        checkEq(57, Mc264WorldTelemetry.hcFluidInfo(req, 8, out, 57), "empty len");
        checkEq(0, out[0], "empty absent");

        // Block possible props
        check("".equals(Mc264WorldTelemetry.formatPossibleProps(Blocks.STONE)), "stone stateless");
        String lampProps = Mc264WorldTelemetry.formatPossibleProps(Blocks.REDSTONE_LAMP);
        check(lampProps.contains("lit=true,false\n"), "redstone_lamp lit prop: " + lampProps);

        // Bind item components (after verifying hcFluidInfo is NPE-safe pre-bind) and test SNBT + loot-seed redaction.
        net.minecraft.core.HolderLookup.Provider worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
        net.minecraft.core.HolderLookup.Provider regs = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
        for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
            : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(regs)) {
            p.apply();
        }
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, regs);
        ItemStack pick = new ItemStack(Items.DIAMOND_PICKAXE);
        CompoundTag patch = Mc264WorldTelemetry.encodeComponentsTag(pick, false, ops);
        check(patch != null && patch.isEmpty(), "default pickaxe empty patch");
        CompoundTag full = Mc264WorldTelemetry.encodeComponentsTag(pick, true, ops);
        check(full != null && full.contains("minecraft:max_damage"), "full pickaxe has max_damage");

        CompoundTag root = new CompoundTag();
        CompoundTag loot = new CompoundTag();
        loot.putString("loot_table", "minecraft:chests/simple_dungeon");
        loot.putLong("seed", 123456789L);
        root.put("minecraft:container_loot", loot);
        Mc264WorldTelemetry.redactContainerLootSeed(root);
        check(!loot.contains("seed") && loot.contains("loot_table"), "loot seed redacted");
    }

    public static void main(String[] args) {
        testConstantsAndValidation();
        testBootstrapped();
        System.out.println("[Mc264PillarRPr2Test] PASS (" + checks + " checks)");
    }
}