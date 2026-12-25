package com.marrow.mc264;

import com.google.common.base.Supplier;
import com.google.gson.JsonObject;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;

/**
 * Unit tests for Pillar S PR 1: {@link Mc264WorldgenConfig}, {@link Mc264BiomeRegions},
 * {@link Mc264MaterialRules}, {@code MEXT}/{@code MBTP} v1 procedural HSB block-tint parsing,
 * and {@link Mc264BlockTintsClient} HSB evaluation.
 */
public final class Mc264PillarSPr1Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264PillarSPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarSPr1Test] FAIL: " + msg);
        }
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + ": expected " + exp + " got " + got);
    }

    private static boolean hasRuntimeDeps() {
        ClassLoader cl = Mc264PillarSPr1Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws IOException {
        testWorldgenConfig();
        testMbtpParseAndValidation();
        testHsbTintMath();
        if (hasRuntimeDeps()) {
            BootstrapRunner.runAll();
            System.out.println("[Mc264PillarSPr1Test] PASS (" + checks + " checks, with Bootstrap)");
        } else {
            System.out.println("[Mc264PillarSPr1Test] PASS (" + checks + " compile-cp checks; Bootstrap skipped)");
        }
    }

    private static void testWorldgenConfig() throws IOException {
        Path tmp = Files.createTempDirectory("marrow-wg-cfg-");
        try {
            Path cfgDir = tmp.resolve("config");
            Files.createDirectories(cfgDir);
            String bcfg = "\uFEFF# comment\r\n"
                + "// slash comment\n"
                + "; semi comment\n"
                + "custom_dirts = false\n"
                + "weight_mult_pct: 250\n"
                + "quoted = \"hello\\n\\\"world\\\"\"\n"
                + "[biome]\n"
                + "amber_forest = true\n"
                + "amber_weight = 42\n"
                + "bad_num = nope\n";
            Files.writeString(cfgDir.resolve("regionsunexplored.bcfg"), bcfg, StandardCharsets.UTF_8);
            Files.writeString(cfgDir.resolve("marrow.bcfg"), "secret = true\n", StandardCharsets.UTF_8);

            Mc264WorldgenConfig cfg = Mc264WorldgenConfig.fromGameDir(tmp, null);
            check(!cfg.getBoolean("regionsunexplored.custom_dirts", null, true), "custom_dirts=false");
            check(cfg.getBoolean("regionsunexplored.missing", null, true), "missing default true");
            check(cfg.getBoolean("regionsunexplored.biome.amber_forest", null, false), "section flattened");
            checkEq(42, cfg.getIntClamped("regionsunexplored.biome.amber_weight", null, 10, 0, 100), "int key");
            checkEq(20, cfg.getIntClamped("regionsunexplored.biome.amber_weight", null, 10, 0, 20), "int clamped");
            checkEq(10, cfg.getIntClamped("regionsunexplored.biome.bad_num", null, 10, 0, 100), "bad int fallback");
            checkEq(250, cfg.getIntClamped("weight_mult_pct", "regionsunexplored", 100, 0, 1000), "default modId + colon");
            check("hello\n\"world\"".equals(cfg.getRaw("regionsunexplored.quoted", null)), "quoted escapes");
            check(cfg.getRaw("marrow.secret", null) == null, "marrow.bcfg blocked");
            check(cfg.getRaw("../evil.key", null) == null, "traversal blocked");
            check(cfg.getRaw("BadCase.key", null) == null, "uppercase modId blocked");

            JsonObject gated = new JsonObject();
            gated.addProperty("config_key", "regionsunexplored.custom_dirts");
            check(!cfg.isEnabled(gated, "regions_unexplored"), "gated false");
            gated.addProperty("invert", true);
            check(cfg.isEnabled(gated, "regions_unexplored"), "gated inverted true");

            JsonObject defFalse = new JsonObject();
            defFalse.addProperty("config_key", "regionsunexplored.opt_in");
            defFalse.addProperty("config_default", false);
            check(!cfg.isEnabled(defFalse, "regions_unexplored"), "config_default false");
        } finally {
            Files.deleteIfExists(tmp.resolve("config/regionsunexplored.bcfg"));
            Files.deleteIfExists(tmp.resolve("config/marrow.bcfg"));
            Files.deleteIfExists(tmp.resolve("config"));
            Files.deleteIfExists(tmp);
        }
    }

    private static void testMbtpParseAndValidation() {
        checkEq(0x5054_424D, McntExtDir.MBTP_MAGIC, "MBTP magic");
        checkEq(48, McntExtDir.STRIDE_BLOCK_TINT_PROC, "MBTP stride");
        checkEq(5, McntExtDir.BLOCK_TINT_STATIC_MAX, "BLOCK_TINT_STATIC_MAX");
        checkEq(6, McntExtDir.BLOCK_TINT_HSB_LINEAR, "BLOCK_TINT_HSB_LINEAR");
        checkEq(7, McntExtDir.BLOCK_TINT_HSB_SINE, "BLOCK_TINT_HSB_SINE");
        checkEq(8, McntExtDir.BLOCK_TINT_MAX, "BLOCK_TINT_MAX");

        int hdrEnd = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbtpOff = (hdrEnd + 7) & ~7;
        int mbtpLen = 16 + 2 * McntExtDir.STRIDE_BLOCK_TINT_PROC;
        int mextOff = (mbtpOff + mbtpLen + 7) & ~7;
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        long h = Xxh64.hash("regions_unexplored:prismarite_cluster");
        bb.putInt(mbtpOff, McntExtDir.MBTP_MAGIC);
        bb.putInt(mbtpOff + 4, 2);
        bb.putInt(mbtpOff + 8, McntExtDir.STRIDE_BLOCK_TINT_PROC);
        bb.putInt(mbtpOff + 12, McntExtDir.MBTP_VERSION);

        int r0 = mbtpOff + 16;
        bb.putLong(r0, h);
        bb.put(r0 + 8, (byte) 0);
        bb.put(r0 + 9, (byte) McntExtDir.BLOCK_TINT_HSB_LINEAR);
        bb.putShort(r0 + 10, (short) 0);
        bb.putInt(r0 + 12, 0xFFFF88CC);
        bb.putFloat(r0 + 16, 1.0f);
        bb.putFloat(r0 + 20, 0.0f);
        bb.putFloat(r0 + 24, 1.0f);
        bb.putFloat(r0 + 28, 50.0f);
        bb.putFloat(r0 + 32, 0.25f);
        bb.putFloat(r0 + 36, 0.9f);
        bb.putFloat(r0 + 40, 1.0f);
        bb.putInt(r0 + 44, 0);

        int r1 = r0 + 48;
        bb.putLong(r1, h);
        bb.put(r1 + 8, (byte) 1);
        bb.put(r1 + 9, (byte) McntExtDir.BLOCK_TINT_HSB_SINE);
        bb.putShort(r1 + 10, (short) 0);
        bb.putInt(r1 + 12, 0xFFDDAA33);
        bb.putFloat(r1 + 16, 12.0f);
        bb.putFloat(r1 + 20, 24.0f);
        bb.putFloat(r1 + 24, 1.5f);
        bb.putFloat(r1 + 28, 0.08f);
        bb.putFloat(r1 + 32, 0.12f);
        bb.putFloat(r1 + 36, 0.85f);
        bb.putFloat(r1 + 40, 0.95f);
        bb.putInt(r1 + 44, 0);

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBTP_MAGIC);
        bb.putInt(mextOff + 20, mbtpOff);
        bb.putInt(mextOff + 24, mbtpLen);
        bb.putShort(mextOff + 28, (short) McntExtDir.MBTP_VERSION);
        bb.putShort(mextOff + 30, (short) 0);

        McntExtDir.Parsed p = McntExtDir.parse(raw);
        checkEq(2, p.blockTintProcs().length, "MBTP count");
        checkEq(0, p.blockTints().length, "MBTN empty");
        checkEq(McntExtDir.BLOCK_TINT_HSB_LINEAR, p.blockTintProcs()[0].tintKind(), "MBTP[0] kind");
        check(p.blockTintProcs()[0].p3() == 50.0f, "MBTP[0] period");
        checkEq(McntExtDir.BLOCK_TINT_HSB_SINE, p.blockTintProcs()[1].tintKind(), "MBTP[1] kind");
        check(p.blockTintProcs()[1].p1() == 24.0f, "MBTP[1] sz");

        // Zero period rejected.
        bb.putFloat(r0 + 28, 0.0f);
        expectReject(raw, "MBTP zero period");
        bb.putFloat(r0 + 28, 50.0f);

        // Zero sz rejected.
        bb.putFloat(r1 + 20, 0.0f);
        expectReject(raw, "MBTP zero sz");
        bb.putFloat(r1 + 20, 24.0f);

        // NaN rejected.
        bb.putFloat(r0 + 32, Float.NaN);
        expectReject(raw, "MBTP NaN hue_offset");
        bb.putFloat(r0 + 32, 0.25f);

        // Saturation > 1 rejected.
        bb.putFloat(r0 + 36, 1.01f);
        expectReject(raw, "MBTP sat > 1");
        bb.putFloat(r0 + 36, 0.9f);

        // Non-zero reserved rejected.
        bb.putInt(r0 + 44, 1);
        expectReject(raw, "MBTP non-zero reserved");
        bb.putInt(r0 + 44, 0);

        // Duplicate (hash, tint_index) rejected.
        bb.put(r1 + 8, (byte) 0);
        expectReject(raw, "MBTP duplicate key");
    }

    private static void expectReject(byte[] raw, String label) {
        boolean rejected = false;
        try {
            McntExtDir.parse(raw);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "expected reject: " + label);
    }

    private static void testHsbTintMath() {
        checkEq(0xFFFF0000, Mc264BlockTintsClient.hsbToArgb(0.0, 1.0f, 1.0f), "hue 0 red");
        checkEq(0xFF00FF00, Mc264BlockTintsClient.hsbToArgb(1.0 / 3.0, 1.0f, 1.0f), "hue 1/3 green");
        checkEq(0xFF0000FF, Mc264BlockTintsClient.hsbToArgb(2.0 / 3.0, 1.0f, 1.0f), "hue 2/3 blue");
        checkEq(0xFF0000FF, Mc264BlockTintsClient.hsbToArgb(-1.0 / 3.0, 1.0f, 1.0f), "negative hue wraps");
        checkEq(0xFFFFFFFF, Mc264BlockTintsClient.hsbToArgb(0.4, 0.0f, 1.0f), "sat 0 white");
        checkEq(0xFF000000, Mc264BlockTintsClient.hsbToArgb(0.4, 1.0f, 0.0f), "bri 0 black");

        // Large coordinates remain smooth (double-precision hue before wrapping).
        int c0 = Mc264BlockTintsClient.evalHsbLinear(10_000_000, 64, 0, 1, 0, 1, 50, 0, 0.9f, 1.0f);
        int c1 = Mc264BlockTintsClient.evalHsbLinear(10_000_001, 64, 0, 1, 0, 1, 50, 0, 0.9f, 1.0f);
        int c50 = Mc264BlockTintsClient.evalHsbLinear(10_000_050, 64, 0, 1, 0, 1, 50, 0, 0.9f, 1.0f);
        check(c0 != c1, "adjacent large-coord HSB linear blocks differ");
        checkEq(c0, c50, "HSB linear repeats every period");

        int s0 = Mc264BlockTintsClient.evalHsbSine(0, 0, 12, 24, 1.5, 0.08, 0.12, 0.85f, 0.95f);
        int s1 = Mc264BlockTintsClient.evalHsbSine(10, 5, 12, 24, 1.5, 0.08, 0.12, 0.85f, 0.95f);
        check(s0 != s1, "HSB sine varies with position");
        checkEq(Mc264BlockTintsClient.hsbToArgb(0.12, 0.85f, 0.95f), s0, "HSB sine at origin equals hue_offset");

        McntExtDir.BlockTintProcDef def = new McntExtDir.BlockTintProcDef(
            123L, 0, McntExtDir.BLOCK_TINT_HSB_LINEAR, 0xFF123456, 1f, 0f, 1f, 30f, 0f, 1f, 1f);
        BlockTintSource src = Mc264BlockTintsClient.toProcTintSource(def);
        check(src != null, "toProcTintSource linear non-null");
        checkEq(0xFF123456, src.color(null), "color(state) returns defaultArgb");
        checkEq(0xFF123456, src.colorInWorld(null, null, null), "colorInWorld(null pos) returns defaultArgb");
    }

    private static void testCellularAndEpochSupplier() {
        double a = Mc264BiomeRegions.sampleCellular(12345L, 1370549L, 100, -32, -250, 500, 0, 0.75, 0.35);
        double b = Mc264BiomeRegions.sampleCellular(12345L, 1370549L, 100, 64, -250, 500, 0, 0.75, 0.35);
        double c = Mc264BiomeRegions.sampleCellular(99999L, 1370549L, 100, -32, -250, 500, 0, 0.75, 0.35);
        check(a >= 0.0 && a < 1.0, "cellular in [0, 1)");
        check(a == b, "2D cellular deterministic and Y-independent");
        check(a != c, "cellular varies with world seed");

        int highHits = 0;
        for (int gx = 0; gx < 20; gx++) {
            for (int gz = 0; gz < 20; gz++) {
                double v = Mc264BiomeRegions.sampleCellular(777L, 1370549L, gx * 500 + 13, 0, gz * 500 + 7, 500, 0, 0.75, 0.0);
                check(v >= 0.0 && v < 1.0, "grid cellular in [0, 1)");
                if (v >= 0.9) highHits++;
            }
        }
        check(highHits > 10 && highHits < 100, "cellular [0.9, 1.0) roughly ~10% (got " + highHits + "/400)");

        // 3D cellular varies along Y across cell_height.
        double y0 = Mc264BiomeRegions.sampleCellular(777L, 9L, 0, 0, 0, 64, 32, 0.5, 0.0);
        double y1 = Mc264BiomeRegions.sampleCellular(777L, 9L, 0, 320, 0, 64, 32, 0.5, 0.0);
        check(y0 != y1, "3D cellular varies along Y");

        // Epoch-aware memoizing supplier recomputes only when bumped.
        AtomicInteger calls = new AtomicInteger();
        Supplier<Integer> wrapped = Mc264BiomeRegions.wrapFeaturesPerStep(() -> Integer.valueOf(calls.incrementAndGet()));
        checkEq(1, wrapped.get().intValue(), "first get computes");
        checkEq(1, wrapped.get().intValue(), "second get cached");
        Mc264BiomeRegions.bumpFeatureEpoch();
        checkEq(2, wrapped.get().intValue(), "recomputes after bumpFeatureEpoch");
        checkEq(2, wrapped.get().intValue(), "cached again on new epoch");
    }

    private static final class BootstrapRunner {
        private BootstrapRunner() {}

        static void runAll() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            try {
                McntExtDir.BlockTintProcDef def = new McntExtDir.BlockTintProcDef(
                    123L, 0, McntExtDir.BLOCK_TINT_HSB_LINEAR, 0xFF123456, 1f, 0f, 1f, 30f, 0f, 1f, 1f);
                BlockTintSource src = Mc264BlockTintsClient.toProcTintSource(def);
                checkEq(0xFF00FF00, src.colorInWorld(null, null, new BlockPos(10, 0, 0)), "colorInWorld(10,0,0) green");
                testCellularAndEpochSupplier();
                testMultiModBiomeRegionsAndGating();
                testMultiModMaterialRules();
            } finally {
                Mc264BiomeRegions.reset();
                Mc264MaterialRules.reset();
            }
        }

        private static Biome dummyBiome(int waterColor) {
            return new Biome.BiomeBuilder()
                .hasPrecipitation(true)
                .temperature(0.7f)
                .downfall(0.8f)
                .specialEffects(new BiomeSpecialEffects.Builder().waterColor(waterColor).build())
                .mobSpawnSettings(MobSpawnSettings.EMPTY)
                .generationSettings(BiomeGenerationSettings.EMPTY)
                .build();
        }

        private static void testMultiModBiomeRegionsAndGating() {
            Mc264BiomeRegions.reset();
            MappedRegistry<Biome> biomeReg = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
            Holder.Reference<Biome> forest = reg(biomeReg, "minecraft:forest", dummyBiome(0x111111));
            Holder.Reference<Biome> plains = reg(biomeReg, "minecraft:plains", dummyBiome(0x222222));
            Holder.Reference<Biome> netherWastes = reg(biomeReg, "minecraft:nether_wastes", dummyBiome(0x333333));
            Holder.Reference<Biome> modABiome = reg(biomeReg, "moda:amber_forest", dummyBiome(0x444444));
            Holder.Reference<Biome> modBBiome = reg(biomeReg, "modb:jade_forest", dummyBiome(0x555555));
            Holder.Reference<Biome> modACave = reg(biomeReg, "moda:prism_caves", dummyBiome(0x666666));
            Holder.Reference<Biome> modAInferno = reg(biomeReg, "moda:inferno", dummyBiome(0x777777));
            Holder.Reference<Biome> modANether = reg(biomeReg, "moda:cobalt_wastes", dummyBiome(0x888888));
            Holder.Reference<Biome> disabledBiome = reg(biomeReg, "moda:disabled_forest", dummyBiome(0x999999));

            biomeReg.freeze();
            RegistryAccess access = buildAccess(List.of(biomeReg));
            Climate.ParameterPoint forestPt = Climate.parameters(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f);
            Climate.ParameterPoint plainsPt = Climate.parameters(0.5f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f);
            MultiNoiseBiomeSource ow = MultiNoiseBiomeSource.createFromList(
                new Climate.ParameterList<>(List.of(Pair.of(forestPt, forest), Pair.of(plainsPt, plains))));
            MultiNoiseBiomeSource nether = MultiNoiseBiomeSource.createFromList(
                new Climate.ParameterList<>(List.of(Pair.of(forestPt, netherWastes))));
            // Pre-memoize possibleBiomes() just like WorldOpenFlows does before loadLevel().
            checkEq(2, ow.possibleBiomes().size(), "pre-apply ow possibleBiomes");

            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountSingle(vp, 0, "data/moda/marrow_worldgen/biome_regions.json", """
                {
                  "add_parameters": [
                    {
                      "dimension": "minecraft:overworld",
                      "biome": "moda:prism_caves",
                      "parameters": {
                        "temperature": [-1.0, 1.0],
                        "humidity": [-1.0, 1.0],
                        "continentalness": [-1.0, 1.0],
                        "erosion": [-1.0, 1.0],
                        "depth": [0.8, 1.0],
                        "weirdness": [-1.0, 1.0]
                      }
                    }
                  ],
                  "regions": [
                    { "id": "moda:forests", "dimension": "minecraft:overworld", "weight": 100, "targets": ["minecraft:forest"] },
                    { "id": "moda:nether_r", "dimension": "minecraft:nether", "weight": 200, "targets": ["minecraft:nether_wastes"] }
                  ],
                  "replacements": [
                    { "biome": "moda:amber_forest", "region": "moda:forests", "weight": 10, "climate": { "temperature": [-0.2, 0.2] } },
                    { "biome": "moda:disabled_forest", "region": "moda:forests", "weight": 10, "config_weight_key": "moda.disabled_w" },
                    { "biome": "moda:inferno", "dimension": "minecraft:overworld", "y_range": [-64, -1], "cell_range": [0.9, 1.0], "cell_size": 500, "jitter": 0.75, "warp": 0.0, "salt": 1370549 },
                    { "biome": "moda:cobalt_wastes", "region": "moda:nether_r", "weight": 10 }
                  ]
                }
                """);
            mountSingle(vp, 1, "data/modb/marrow_worldgen/biome_regions.json", """
                {
                  "regions": [
                    { "id": "modb:forests", "dimension": "minecraft:overworld", "weight": 100, "targets": ["minecraft:forest"] }
                  ],
                  "replacements": [
                    { "biome": "modb:jade_forest", "region": "modb:forests", "weight": 10 }
                  ]
                }
                """);

            Mc264WorldgenConfig cfg = Mc264WorldgenConfig.fromMap(Map.of("moda.disabled_w", "0"));
            long epochBefore = Mc264BiomeRegions.featureEpoch();
            Map<Identifier, MultiNoiseBiomeSource> sources = Map.of(
                Identifier.parse("minecraft:overworld"), ow,
                Identifier.parse("minecraft:the_nether"), nether
            );
            Mc264BiomeRegions.ApplyResult res = Mc264BiomeRegions.apply(access, sources, 4242L, vp, cfg, new HostDiagRing());
            checkEq(1, res.parametersAdded(), "1 add_parameters");
            checkEq(3, res.regionsActive(), "3 active regions");
            checkEq(3, res.replacementsActive(), "3 active replacements");
            checkEq(1, res.overlaysActive(), "1 active overlay");
            checkEq(2, res.dimensionsModified(), "2 dims modified");
            checkEq(1, res.disabled(), "1 disabled (weight=0)");
            checkEq(0, res.skipped(), "0 skipped");
            check(Mc264BiomeRegions.featureEpoch() > epochBefore, "feature epoch bumped");

            // Idempotent repeat call.
            Mc264BiomeRegions.ApplyResult rep = Mc264BiomeRegions.apply(access, sources, 4242L, vp, cfg, null);
            checkEq(0, rep.dimensionsModified(), "idempotent repeat");

            Set<Holder<Biome>> owPossible = Mc264BiomeRegions.filterPossibleBiomes(ow.possibleBiomes(), ow);
            check(owPossible.contains(forest) && owPossible.contains(plains), "vanilla biomes kept");
            check(owPossible.contains(modABiome) && owPossible.contains(modBBiome), "both mods in possibleBiomes");
            check(owPossible.contains(modACave) && owPossible.contains(modAInferno), "cave + overlay in possibleBiomes");
            check(!owPossible.contains(disabledBiome), "weight=0 biome omitted from possibleBiomes");

            // add_parameters merged into ParameterList.
            Climate.ParameterList<Holder<Biome>> merged = Mc264BiomeRegions.filterParameters(null, ow);
            check(merged != null && merged.values().size() == 3, "merged ParameterList size 3");
            check(merged.findValue(Climate.target(0f, 0f, 0f, 0f, 0.9f, 0f)) == modACave, "deep target picks prism_caves");

            // Both mods + vanilla generate in the shared forest pool, and results are deterministic.
            Climate.TargetPoint midTp = Climate.target(0f, 0f, 0f, 0f, 0f, 0f);
            Climate.TargetPoint hotTp = Climate.target(0.9f, 0f, 0f, 0f, 0f, 0f);
            int cVanilla = 0;
            int cA = 0;
            int cB = 0;
            int cAHot = 0;
            int cInferno = 0;
            for (int gx = 0; gx < 16; gx++) {
                for (int gz = 0; gz < 16; gz++) {
                    int qx = gx * 128;
                    int qz = gz * 128;
                    Holder<Biome> got = Mc264BiomeRegions.resolveForTest(ow, forest, qx, 16, qz, midTp);
                    Holder<Biome> got2 = Mc264BiomeRegions.resolveForTest(ow, forest, qx, 16, qz, midTp);
                    check(got == got2, "deterministic resolve");
                    if (got == forest) cVanilla++;
                    else if (got == modABiome) cA++;
                    else if (got == modBBiome) cB++;
                    // Hot climate excludes moda:amber_forest.
                    if (Mc264BiomeRegions.resolveForTest(ow, forest, qx, 16, qz, hotTp) == modABiome) cAHot++;
                    // Plains is untouched at surface.
                    check(Mc264BiomeRegions.resolveForTest(ow, plains, qx, 16, qz, midTp) == plains, "plains untouched");
                    // Deep Y can hit inferno overlay.
                    if (Mc264BiomeRegions.resolveForTest(ow, plains, qx, -8, qz, midTp) == modAInferno) cInferno++;
                }
            }
            check(cVanilla > 20 && cA > 20 && cB > 20,
                "vanilla + modA + modB all present: v=" + cVanilla + " a=" + cA + " b=" + cB);
            checkEq(0, cAHot, "climate filter excluded modA when hot");
            check(cInferno > 0 && cInferno < 80, "inferno overlay active at y < 0 (got " + cInferno + "/256)");

            // Nether alias mapped to minecraft:the_nether.
            Set<Holder<Biome>> nPossible = Mc264BiomeRegions.filterPossibleBiomes(nether.possibleBiomes(), nether);
            check(nPossible.contains(modANether), "nether biome injected via minecraft:nether alias");
        }

        private static void testMultiModMaterialRules() {
            Mc264MaterialRules.reset();
            MappedRegistry<MaterialRule> ruleReg = new MappedRegistry<>(Registries.MATERIAL_RULE, Lifecycle.stable());
            BlockRule bedrockFloor = new BlockRule(Blocks.BEDROCK.defaultBlockState());
            BlockRule bedrockRoof = new BlockRule(Blocks.BEDROCK.defaultBlockState());
            BlockRule netherrack = new BlockRule(Blocks.NETHERRACK.defaultBlockState());
            BlockRule endStone = new BlockRule(Blocks.END_STONE.defaultBlockState());
            BlockRule peat = new BlockRule(Blocks.MUD.defaultBlockState());
            BlockRule fallbackDirt = new BlockRule(Blocks.COARSE_DIRT.defaultBlockState());
            BlockRule modBRule = new BlockRule(Blocks.BASALT.defaultBlockState());

            Holder.Reference<MaterialRule> bfH = reg(ruleReg, "minecraft:bedrock_floor", bedrockFloor);
            Holder.Reference<MaterialRule> brH = reg(ruleReg, "minecraft:bedrock_roof", bedrockRoof);
            SequenceRule nether = new SequenceRule(List.of(
                new MaterialRule.HolderHolder(bfH),
                new MaterialRule.HolderHolder(brH),
                netherrack
            ));
            reg(ruleReg, "minecraft:nether", nether);
            Holder.Reference<MaterialRule> endH = reg(ruleReg, "minecraft:end", endStone);
            reg(ruleReg, "moda:peat", peat);
            reg(ruleReg, "moda:fallback_dirt", fallbackDirt);
            reg(ruleReg, "modb:basalt", modBRule);

            ruleReg.freeze();
            RegistryAccess access = buildAccess(List.of(ruleReg));
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountSingle(vp, 0, "data/moda/marrow_worldgen/material_rule_additions.json", """
                {
                  "additions": [
                    { "target": "minecraft:nether", "position": "after_bedrock", "priority": 100, "config_key": "moda.custom_dirts", "rule": "moda:peat" },
                    { "target": "minecraft:nether", "position": "after_bedrock", "priority": 100, "config_key": "moda.custom_dirts", "invert": true, "rule": "moda:fallback_dirt" },
                    { "target": "minecraft:nether", "position": "prepend", "rule": "minecraft:nether" },
                    { "target": "minecraft:end", "position": "prepend", "priority": 50, "rule": { "type": "minecraft:block", "result_state": "minecraft:obsidian" } }
                  ]
                }
                """);
            mountSingle(vp, 1, "data/modb/marrow_worldgen/material_rule_additions.json", """
                {
                  "additions": [
                    { "target": "minecraft:nether", "position": "after_bedrock", "priority": 50, "rule": "modb:basalt" },
                    { "target": "minecraft:nether", "position": "append", "priority": 200, "rule": "modb:basalt" }
                  ]
                }
                """);

            Mc264WorldgenConfig cfg = Mc264WorldgenConfig.fromMap(Map.of("moda.custom_dirts", "false"));
            Mc264MaterialRules.ApplyResult res = Mc264MaterialRules.apply(access, vp, cfg, new HostDiagRing());
            checkEq(4, res.rulesAdded(), "4 rules added");
            checkEq(2, res.targetsModified(), "2 targets modified");
            checkEq(1, res.disabled(), "1 disabled (custom_dirts=false)");
            checkEq(1, res.skipped(), "1 skipped (self-cycle)");

            List<MaterialRule> seq = Mc264MaterialRules.filterSequence(nether.sequence(), nether);
            // Expected: [bedrock_floor, bedrock_roof, modb:basalt (prio 50), moda:fallback_dirt (prio 100, inverted), netherrack, modb:basalt (append)]
            checkEq(6, seq.size(), "merged nether sequence length");
            check(Mc264MaterialRules.isBedrockRule(seq.get(0)) && Mc264MaterialRules.isBedrockRule(seq.get(1)),
                "bedrock floor/roof stay first");
            check(seq.get(2) instanceof MaterialRule.HolderHolder hh && hh.holder().value() == modBRule,
                "prio 50 modb:basalt runs before prio 100");
            check(seq.get(3) instanceof MaterialRule.HolderHolder hh && hh.holder().value() == fallbackDirt,
                "inverted fallback_dirt runs when custom_dirts=false");
            check(seq.get(4) == netherrack, "vanilla netherrack after after_bedrock");
            check(seq.get(5) instanceof MaterialRule.HolderHolder hh && hh.holder().value() == modBRule,
                "append at end");

            // Non-sequence target (minecraft:end) wrapped via filterSettingsRule & overrideHolderCompile.
            Holder<MaterialRule> endFiltered = Mc264MaterialRules.filterSettingsRule(endH);
            check(endFiltered.value() instanceof SequenceRule, "minecraft:end wrapped in SequenceRule");
            RuleEvaluator endEval = Mc264MaterialRules.overrideHolderCompile(new MaterialRule.HolderHolder(endH), null);
            check(endEval != null && endEval.tryApply(0, 64, 0).is(Blocks.OBSIDIAN),
                "inline prepended obsidian rule evaluates first on minecraft:end");

            Mc264MaterialRules.reset();
            checkEq(3, Mc264MaterialRules.filterSequence(nether.sequence(), nether).size(), "reset restores base sequence");
        }

        private static <T> Holder.Reference<T> reg(MappedRegistry<T> r, String id, T val) {
            return r.register(ResourceKey.create(r.key(), Identifier.parse(id)), val, RegistrationInfo.BUILT_IN);
        }

        private static RegistryAccess buildAccess(List<Registry<?>> extra) {
            List<Registry<?>> all = new ArrayList<>();
            for (Registry<?> r : BuiltInRegistries.REGISTRY) {
                all.add(r);
            }
            all.addAll(extra);
            return new RegistryAccess.ImmutableRegistryAccess(all);
        }

        private static void mountSingle(VirtualPackV2 vp, int slot, String path, String content) {
            byte[] p = path.getBytes(StandardCharsets.UTF_8);
            byte[] d = content.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream arena = new ByteArrayOutputStream();
            arena.write(p, 0, p.length);
            arena.write(d, 0, d.length);
            while ((arena.size() & 63) != 0) {
                arena.write(0);
            }
            byte[] vfs = new byte[VirtualPackV2.ASSET_ENTRY_STRIDE];
            ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
            bb.putLong(0, Xxh64.hash(p, 0, p.length, 0L));
            bb.putInt(8, 0);
            bb.putInt(12, p.length);
            bb.putLong(16, p.length);
            bb.putInt(24, d.length);
            bb.putInt(28, 0);
            vp.mountSlot(slot, vfs, arena.toByteArray());
        }
    }
}