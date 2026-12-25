package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.block.BeaconBeamBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Dedicated-server-safe helpers and {@code ClassFileHooker} targets for {@code MEXT}/{@code MBX2}
 * block extras v2 and declarative worldgen/registry polish:
 * <ul>
 *   <li>Custom data-driven {@code BlockSoundSet} ({@code data/<ns>/block_sound_set/*.json}) and
 *       {@code speed_factor} on {@link BlockBehaviour.Properties}.</li>
 *   <li>Rainbow / static {@link BeaconBeamBlock} tinting inside {@code BeaconBlockEntity.tick}.</li>
 *   <li>Sheep {@code EatBlockGoal} grazing on {@code MBX2} blocks with {@code graze_revert_hash}.</li>
 *   <li>{@code NetherrackBlock.performBonemeal} spreading adjacent modded {@code #minecraft:nylium}
 *       {@link MarrowBlockBases.MarrowBlockRef} blocks.</li>
 *   <li>3-band {@code SWAMP} {@link Biome#getGrassColor} when {@code grass_color} override is also
 *       present (no vanilla {@code 26.4.1} biome sets both).</li>
 *   <li>Hiding removed/legacy biomes from {@code CreateBuffetWorldScreen} via
 *       {@code data/<ns>/marrow_worldgen/hidden_biomes.json} or {@code #marrow:hidden_from_buffet}.</li>
 *   <li>Zero-overhead-on-hit legacy ID aliases via
 *       {@code data/<ns>/marrow_worldgen/registry_aliases.json}.</li>
 * </ul>
 */
public final class Mc264BlockPolish {
    /** Canonical path (relative to {@code data/<ns>/}) listing biomes hidden from the buffet screen. */
    public static final String HIDDEN_BIOMES_PATH = "marrow_worldgen/hidden_biomes.json";
    /** Canonical path (relative to {@code data/<ns>/}) mapping legacy registry IDs to current IDs. */
    public static final String REGISTRY_ALIASES_PATH = "marrow_worldgen/registry_aliases.json";
    /** Biome tag hiding entries from {@code CreateBuffetWorldScreen}. */
    public static final TagKey<Biome> HIDDEN_FROM_BUFFET_TAG =
        TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("marrow", "hidden_from_buffet"));

    private static final int SWAMP_DARK = 0xFF4C_763C;
    private static final int SWAMP_OLIVE = 0xFF6A_7039;
    private static final double RAINBOW_BEAM_PERIOD = 35.0;
    private static final int MAX_ALIASES_PER_FILE = 4096;

    private static final ConcurrentHashMap<Block, Long> GRAZE_REVERT_BY_BLOCK = new ConcurrentHashMap<>();
    private static final Set<Block> RAINBOW_BEACON_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static volatile boolean hasGrazeBlocks;
    private static volatile boolean hasRainbowBeacons;
    private static volatile boolean hasAliases;
    private static volatile Map<Identifier, Map<Identifier, Identifier>> aliasesByRegistry = Map.of();

    private Mc264BlockPolish() {}

    /** Clears per-block {@code MBX2} indexes and loaded registry aliases on registry reset. */
    public static void reset() {
        GRAZE_REVERT_BY_BLOCK.clear();
        RAINBOW_BEACON_BLOCKS.clear();
        hasGrazeBlocks = false;
        hasRainbowBeacons = false;
        aliasesByRegistry = Map.of();
        hasAliases = false;
    }

    /** Applies {@code MBX2} {@code sound_set} and {@code speed_factor} onto {@code props} before block construction. */
    public static void applyProperties(HostCoreRuntime rt, long blockHash, BlockBehaviour.Properties props) {
        if (rt == null || props == null || blockHash == 0L) return;
        McntExtDir.BlockExt2Def ex2 = rt.blockExt2(blockHash);
        if (ex2 == null) return;
        if (!ex2.soundSetId().isEmpty()) {
            Identifier sid = Identifier.tryParse(ex2.soundSetId());
            if (sid != null) {
                props.sound(ResourceKey.create(Registries.BLOCK_SOUND_SET, sid));
            }
        }
        if (ex2.speedFactor() > 0.0f) {
            props.speedFactor(ex2.speedFactor());
        }
        if (ex2.hasFriction()) {
            props.friction(ex2.friction());
        }
    }

    /** Indexes a newly registered {@link Block}'s {@code MBX2} graze-revert and rainbow-beacon flags. */
    public static void registerBlock(Block blk, long blockHash, HostCoreRuntime rt) {
        if (blk == null || rt == null || blockHash == 0L) return;
        McntExtDir.BlockExt2Def ex2 = rt.blockExt2(blockHash);
        if (ex2 == null) return;
        if (ex2.grazeRevertHash() != 0L) {
            GRAZE_REVERT_BY_BLOCK.put(blk, Long.valueOf(ex2.grazeRevertHash()));
            hasGrazeBlocks = true;
        }
        if (ex2.beaconBeamRainbow()) {
            RAINBOW_BEACON_BLOCKS.add(blk);
            hasRainbowBeacons = true;
        }
    }

    /**
     * {@code REDIRECT_INVOKE} for {@link BeaconBeamBlock#getColor()} inside
     * {@code BeaconBlockEntity.tick}. Computes a smooth time-and-position rainbow color when
     * {@code beam} is flagged {@link McntExtDir#MBX2_BEACON_BEAM_RAINBOW}.
     */
    public static int resolveBeaconBeamColor(BeaconBeamBlock beam, Level level, BlockPos beaconPos) {
        if (hasRainbowBeacons && beam instanceof Block blk && RAINBOW_BEACON_BLOCKS.contains(blk)) {
            long gt = level != null ? level.getGameTime() : 0L;
            int x = beaconPos != null ? beaconPos.getX() : 0;
            int y = beaconPos != null ? beaconPos.getY() : 0;
            int z = beaconPos != null ? beaconPos.getZ() : 0;
            return rainbowBeamArgb(gt, x, y, z);
        }
        return beam.getColor();
    }

    /** Computes the opaque {@code 0xFFRRGGBB} rainbow beacon-beam color for {@code (gameTime, x, y, z)}. */
    public static int rainbowBeamArgb(long gameTime, int x, int y, int z) {
        double hue = ((double) x + (double) y + (double) z + (gameTime / 8.0)) / RAINBOW_BEAM_PERIOD;
        return hsbToArgb(hue, 1.0f, 1.0f);
    }

    /** Pure-Java AWT-free HSB to opaque {@code 0xFFRRGGBB} (safe on dedicated servers). */
    public static int hsbToArgb(double hue, float saturation, float brightness) {
        float s = saturation < 0.0f ? 0.0f : (saturation > 1.0f ? 1.0f : saturation);
        float b = brightness < 0.0f ? 0.0f : (brightness > 1.0f ? 1.0f : brightness);
        if (s == 0.0f || !Double.isFinite(hue)) {
            int g = (int) (b * 255.0f + 0.5f);
            return 0xFF00_0000 | (g << 16) | (g << 8) | g;
        }
        double h = (hue - Math.floor(hue)) * 6.0;
        int sector = (int) h;
        float f = (float) (h - sector);
        float p = b * (1.0f - s);
        float q = b * (1.0f - s * f);
        float t = b * (1.0f - s * (1.0f - f));
        float rf;
        float gf;
        float bf;
        switch (sector) {
            case 0 -> { rf = b; gf = t; bf = p; }
            case 1 -> { rf = q; gf = b; bf = p; }
            case 2 -> { rf = p; gf = b; bf = t; }
            case 3 -> { rf = p; gf = q; bf = b; }
            case 4 -> { rf = t; gf = p; bf = b; }
            default -> { rf = b; gf = p; bf = q; }
        }
        int r = (int) (rf * 255.0f + 0.5f);
        int g = (int) (gf * 255.0f + 0.5f);
        int bl = (int) (bf * 255.0f + 0.5f);
        return 0xFF00_0000 | (r << 16) | (g << 8) | bl;
    }

    /** {@code REDIRECT_INVOKE} for {@code BlockState.is(Blocks.GRASS_BLOCK)} inside {@code EatBlockGoal}. */
    public static boolean isSheepEdibleGrass(BlockState state, Object target) {
        if (target instanceof Block b && state.is(b)) {
            return true;
        }
        return hasGrazeBlocks && target == Blocks.GRASS_BLOCK && GRAZE_REVERT_BY_BLOCK.containsKey(state.getBlock());
    }

    /** {@code REDIRECT_INVOKE} for {@code Level.setBlock(pos, DIRT, 2)} inside {@code EatBlockGoal.tick}. */
    public static boolean setGrazedBlock(Level level, BlockPos pos, BlockState fallbackDirt, int flags) {
        if (hasGrazeBlocks && level != null && pos != null) {
            Block cur = level.getBlockState(pos).getBlock();
            Long revertHash = GRAZE_REVERT_BY_BLOCK.get(cur);
            if (revertHash != null && revertHash.longValue() != 0L) {
                Block revert = resolveBlockByHash(revertHash.longValue());
                if (revert != null && revert != Blocks.AIR) {
                    return level.setBlock(pos, revert.defaultBlockState(), flags);
                }
            }
        }
        return level.setBlock(pos, fallbackDirt, flags);
    }

    private static Block resolveBlockByHash(long hash) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad != null) {
            Block b = ad.registeredBlockByHash(hash);
            if (b != null) return b;
        }
        for (Block b : BuiltInRegistries.BLOCK) {
            Identifier id = BuiltInRegistries.BLOCK.getKey(b);
            if (id != null && Xxh64.hash(id.toString()) == hash) {
                return b;
            }
        }
        return null;
    }

    /**
     * {@code HEAD_VETO} for {@code NetherrackBlock.performBonemeal}. When at least one adjacent
     * block in the {@code 3x3x3} neighborhood is a modded {@code #minecraft:nylium}
     * {@link MarrowBlockBases.MarrowBlockRef}, picks uniformly among all distinct adjacent
     * {@code #minecraft:nylium} blocks (vanilla and modded), spreads it, and returns {@code true}
     * to skip vanilla's crimson/warped-only branch.
     */
    public static boolean onNetherrackBonemeal(ServerLevel level, RandomSource random, BlockPos pos) {
        if (level == null || random == null || pos == null) return false;
        ArrayList<Block> candidates = null;
        boolean sawModded = false;
        BlockPos.MutableBlockPos cur = new BlockPos.MutableBlockPos();
        for (int dy = -1; dy <= 1; dy++) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    cur.set(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                    BlockState st = level.getBlockState(cur);
                    if (!st.is(BlockTags.NYLIUM)) continue;
                    Block blk = st.getBlock();
                    if (blk instanceof MarrowBlockBases.MarrowBlockRef) {
                        sawModded = true;
                    }
                    if (candidates == null) candidates = new ArrayList<>(4);
                    if (!candidates.contains(blk)) candidates.add(blk);
                }
            }
        }
        if (!sawModded || candidates == null || candidates.isEmpty()) {
            return false;
        }
        Block chosen = candidates.get(random.nextInt(candidates.size()));
        level.setBlockAndUpdate(pos, chosen.defaultBlockState());
        return true;
    }

    /**
     * {@code TAIL_FILTER_RETURN} for {@link Biome#getGrassColor(double, double)}. Adds a 3-band
     * {@code SWAMP} grass tint when both {@code grass_color_modifier = "swamp"} and an explicit
     * {@code grass_color} override are set (vanilla {@code 26.4.1} biomes never set both).
     */
    @SuppressWarnings("removal")
    public static int filterGrassColor(int original, Biome biome, double x, double z) {
        if (biome == null) return original;
        BiomeSpecialEffects fx = biome.getSpecialEffects();
        if (fx.grassColorModifier() != BiomeSpecialEffects.GrassColorModifier.SWAMP) {
            return original;
        }
        Optional<Integer> ov = fx.grassColorOverride();
        if (ov.isEmpty()) {
            return original;
        }
        double n = Biome.BIOME_INFO_NOISE.get(x * 0.0225, z * 0.0225);
        return swampThreeBandColor(n, ov.get().intValue());
    }

    static int swampThreeBandColor(double noise, int overrideRgb) {
        if (noise < -0.1) return SWAMP_DARK;
        if (noise < 0.1) return 0xFF00_0000 | (overrideRgb & 0x00FF_FFFF);
        return SWAMP_OLIVE;
    }

    /**
     * {@code REDIRECT_INVOKE} for {@link Registry#listElements()} inside
     * {@code CreateBuffetWorldScreen$BiomeList.filterEntries}. Hides biomes listed in
     * {@code data/<ns>/marrow_worldgen/hidden_biomes.json} or tagged {@code #marrow:hidden_from_buffet}.
     */
    public static Stream<Holder.Reference<Biome>> filterBuffetBiomes(Registry<Biome> registry) {
        return filterBuffetBiomes(registry, Mc264Adapter.activeVirtualPack());
    }

    static Stream<Holder.Reference<Biome>> filterBuffetBiomes(Registry<Biome> registry, VirtualPackV2 vpack) {
        if (registry == null) return Stream.empty();
        Set<Identifier> hidden = loadHiddenBiomes(vpack);
        return registry.listElements().filter(ref -> {
            if (ref == null) return false;
            if (!hidden.isEmpty() && hidden.contains(ref.key().identifier())) return false;
            return !ref.is(HIDDEN_FROM_BUFFET_TAG);
        });
    }

    /** Reads all {@code data/<ns>/marrow_worldgen/hidden_biomes.json} entries from {@code vpack}. */
    public static Set<Identifier> loadHiddenBiomes(VirtualPackV2 vpack) {
        if (vpack == null) return Set.of();
        Set<String> nsSet = vpack.getNamespaces(true);
        if (nsSet.isEmpty()) return Set.of();
        HashSet<Identifier> out = null;
        for (String ns : nsSet) {
            byte[] bytes = vpack.getResource(true, ns, HIDDEN_BIOMES_PATH);
            if (bytes == null) continue;
            try {
                JsonElement root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
                if (!root.isJsonObject()) continue;
                JsonElement arrEl = root.getAsJsonObject().get("biomes");
                if (arrEl == null || !arrEl.isJsonArray()) continue;
                JsonArray arr = arrEl.getAsJsonArray();
                for (JsonElement item : arr) {
                    if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) continue;
                    Identifier id = Identifier.tryParse(item.getAsString());
                    if (id != null) {
                        if (out == null) out = new HashSet<>();
                        out.add(id);
                    }
                }
            } catch (JsonParseException ignored) {
                // Ignore malformed hidden_biomes.json; never break world creation screen.
            }
        }
        return out != null ? Collections.unmodifiableSet(out) : Set.of();
    }

    /** Loads {@code data/<ns>/marrow_worldgen/registry_aliases.json} across all mounted namespaces. */
    public static int loadRegistryAliases(VirtualPackV2 vpack, HostDiagRing diag) {
        if (vpack == null) {
            aliasesByRegistry = Map.of();
            hasAliases = false;
            return 0;
        }
        Set<String> nsSet = vpack.getNamespaces(true);
        if (nsSet.isEmpty()) {
            aliasesByRegistry = Map.of();
            hasAliases = false;
            return 0;
        }
        String[] namespaces = nsSet.toArray(new String[0]);
        Arrays.sort(namespaces);
        HashMap<Identifier, HashMap<Identifier, Identifier>> mut = new HashMap<>();
        int total = 0;
        for (String ns : namespaces) {
            byte[] bytes = vpack.getResource(true, ns, REGISTRY_ALIASES_PATH);
            if (bytes == null) continue;
            String src = "data/" + ns + "/" + REGISTRY_ALIASES_PATH;
            JsonElement rootEl;
            try {
                rootEl = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            } catch (JsonParseException e) {
                if (diag != null) diag.warn("REG_ALIAS_JSON", src + ": malformed JSON: " + e.getMessage());
                continue;
            }
            if (!rootEl.isJsonObject()) continue;
            int fileCount = 0;
            for (Map.Entry<String, JsonElement> regEntry : rootEl.getAsJsonObject().entrySet()) {
                if (!regEntry.getValue().isJsonObject()) continue;
                Identifier regId = normalizeRegistryId(regEntry.getKey());
                if (regId == null) continue;
                HashMap<Identifier, Identifier> map = mut.computeIfAbsent(regId, _ -> new HashMap<>());
                for (Map.Entry<String, JsonElement> kv : regEntry.getValue().getAsJsonObject().entrySet()) {
                    if (fileCount >= MAX_ALIASES_PER_FILE) break;
                    if (!kv.getValue().isJsonPrimitive() || !kv.getValue().getAsJsonPrimitive().isString()) continue;
                    Identifier from = Identifier.tryParse(kv.getKey());
                    Identifier to = Identifier.tryParse(kv.getValue().getAsString());
                    if (from == null || to == null || from.equals(to) || "minecraft".equals(from.getNamespace())) {
                        continue;
                    }
                    if (map.putIfAbsent(from, to) == null) {
                        fileCount++;
                        total++;
                    }
                }
            }
        }
        if (total == 0) {
            aliasesByRegistry = Map.of();
            hasAliases = false;
            return 0;
        }
        // Flatten any 2-hop chains and drop cycles so lookup is always strictly 1-hop.
        HashMap<Identifier, Map<Identifier, Identifier>> frozen = new HashMap<>(mut.size());
        for (Map.Entry<Identifier, HashMap<Identifier, Identifier>> e : mut.entrySet()) {
            HashMap<Identifier, Identifier> raw = e.getValue();
            HashMap<Identifier, Identifier> clean = new HashMap<>(raw.size());
            for (Map.Entry<Identifier, Identifier> kv : raw.entrySet()) {
                Identifier cur = kv.getValue();
                int hops = 0;
                while (raw.containsKey(cur) && hops < 8) {
                    cur = raw.get(cur);
                    hops++;
                }
                if (!cur.equals(kv.getKey()) && !raw.containsKey(cur)) {
                    clean.put(kv.getKey(), cur);
                }
            }
            if (!clean.isEmpty()) {
                frozen.put(e.getKey(), Collections.unmodifiableMap(clean));
            }
        }
        aliasesByRegistry = Collections.unmodifiableMap(frozen);
        hasAliases = !frozen.isEmpty();
        return total;
    }

    private static Identifier normalizeRegistryId(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        return switch (raw) {
            case "block", "blocks" -> Registries.BLOCK.identifier();
            case "item", "items" -> Registries.ITEM.identifier();
            case "entity_type", "entity_types" -> Registries.ENTITY_TYPE.identifier();
            case "biome", "biomes" -> Registries.BIOME.identifier();
            default -> Identifier.tryParse(raw.indexOf(':') >= 0 ? raw : "minecraft:" + raw);
        };
    }

    /** Returns the mapped alias target for {@code (registryId, id)}, or {@code null} when unaliased. */
    public static Identifier resolveAlias(Identifier registryId, Identifier id) {
        if (!hasAliases || registryId == null || id == null) return null;
        Map<Identifier, Identifier> map = aliasesByRegistry.get(registryId);
        return map != null ? map.get(id) : null;
    }

    /** {@code TAIL_FILTER_RETURN} for {@code MappedRegistry.get(Identifier)} (only runs on miss). */
    public static <T> Optional<Holder.Reference<T>> filterRegistryGet(
        Optional<Holder.Reference<T>> original,
        Registry<T> reg,
        Identifier id
    ) {
        if (!hasAliases || original.isPresent() || reg == null || id == null) return original;
        Identifier target = resolveAlias(reg.key().identifier(), id);
        return target != null ? reg.get(target) : original;
    }

    /** {@code TAIL_FILTER_RETURN} for {@code MappedRegistry.getValue(Identifier)} (only runs on miss). */
    public static <T> T filterRegistryGetValue(T original, Registry<T> reg, Identifier id) {
        if (!hasAliases || original != null || reg == null || id == null) return original;
        Identifier target = resolveAlias(reg.key().identifier(), id);
        return target != null ? reg.getValue(target) : null;
    }

    /** {@code TAIL_FILTER_RETURN} for {@code MappedRegistry.get(ResourceKey)} (only runs on miss). */
    public static <T> Optional<Holder.Reference<T>> filterRegistryGetKey(
        Optional<Holder.Reference<T>> original,
        Registry<T> reg,
        ResourceKey<T> key
    ) {
        if (!hasAliases || original.isPresent() || reg == null || key == null) return original;
        Identifier target = resolveAlias(reg.key().identifier(), key.identifier());
        return target != null ? reg.get(target) : original;
    }

    /** {@code TAIL_FILTER_RETURN} for {@code MappedRegistry.getValue(ResourceKey)} (only runs on miss). */
    public static <T> T filterRegistryGetValueKey(T original, Registry<T> reg, ResourceKey<T> key) {
        if (!hasAliases || original != null || reg == null || key == null) return original;
        Identifier target = resolveAlias(reg.key().identifier(), key.identifier());
        return target != null ? reg.getValue(target) : null;
    }

    /** {@code TAIL_FILTER_RETURN} for {@code MappedRegistry.containsKey(Identifier)} (only runs on miss). */
    public static boolean filterRegistryContainsKey(boolean original, Registry<?> reg, Identifier id) {
        if (!hasAliases || original || reg == null || id == null) return original;
        Identifier target = resolveAlias(reg.key().identifier(), id);
        return target != null && reg.containsKey(target);
    }
}