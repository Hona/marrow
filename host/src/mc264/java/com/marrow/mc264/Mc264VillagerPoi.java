package com.marrow.mc264;

import com.google.common.collect.ImmutableSet;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerData;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.trading.TradeSet;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootTable;

/**
 * Dedicated-server-safe pre-freeze registration for {@code MEXT}/{@code MPOI} ({@link PoiType})
 * and {@code MEXT}/{@code MVPR} ({@link VillagerProfession}), plus zero-reflection
 * {@link PoiTypes#forState}, {@link PoiTypes#hasPoi}, and {@code GiveGiftToHero.getLootTableToThrow}
 * tail filters.
 */
public final class Mc264VillagerPoi {
    private static final ConcurrentHashMap<BlockState, Holder<PoiType>> CUSTOM_POI_BY_STATE =
        new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ResourceKey<VillagerProfession>, ResourceKey<LootTable>>
        CUSTOM_HERO_GIFTS = new ConcurrentHashMap<>();
    private static volatile boolean hasCustomPoi;
    private static volatile boolean hasCustomGifts;

    private Mc264VillagerPoi() {}

    /** {@code tailFilterReturn} on {@code PoiTypes.forState(BlockState)}. */
    public static Optional<Holder<PoiType>> filterPoiForState(Optional<Holder<PoiType>> orig, BlockState state) {
        if (!hasCustomPoi || state == null || (orig != null && orig.isPresent())) {
            return orig;
        }
        Holder<PoiType> h = CUSTOM_POI_BY_STATE.get(state);
        return h != null ? Optional.of(h) : orig;
    }

    /** {@code tailFilterReturn} on {@code PoiTypes.hasPoi(BlockState)}. */
    public static boolean filterHasPoi(boolean orig, BlockState state) {
        if (orig || !hasCustomPoi || state == null) {
            return orig;
        }
        return CUSTOM_POI_BY_STATE.containsKey(state);
    }

    /** {@code tailFilterReturn} on {@code GiveGiftToHero.getLootTableToThrow(Villager)}. */
    public static ResourceKey<LootTable> filterHeroGiftLootTable(
        ResourceKey<LootTable> orig, Villager villager
    ) {
        if (!hasCustomGifts || villager == null || villager.isBaby()) {
            return orig;
        }
        VillagerData data = villager.getVillagerData();
        if (data == null || data.profession() == null) {
            return orig;
        }
        Optional<ResourceKey<VillagerProfession>> profKey = data.profession().unwrapKey();
        if (profKey.isEmpty()) {
            return orig;
        }
        return resolveHeroGiftLootTable(orig, false, profKey.get());
    }

    /** Resolves a registered custom Hero of the Village gift loot table for an adult villager profession. */
    static ResourceKey<LootTable> resolveHeroGiftLootTable(
        ResourceKey<LootTable> orig, boolean baby, ResourceKey<VillagerProfession> profKey
    ) {
        if (!hasCustomGifts || baby || profKey == null) {
            return orig;
        }
        ResourceKey<LootTable> custom = CUSTOM_HERO_GIFTS.get(profKey);
        return custom != null ? custom : orig;
    }

    /** Validates and records an optional {@code MVPR} v2 Hero of the Village gift loot table ID. */
    static boolean registerHeroGift(
        ResourceKey<VillagerProfession> profKey, String profId, String lootTableId, HostDiagRing diag
    ) {
        if (lootTableId == null || lootTableId.isEmpty()) {
            return false;
        }
        int colon = lootTableId.indexOf(':');
        if (colon <= 0 || colon >= lootTableId.length() - 1 || lootTableId.indexOf(':', colon + 1) >= 0) {
            if (diag != null) {
                diag.warn("MVPR_GIFT", "Profession " + profId + " has invalid hero_gift_loot_table: " + lootTableId);
            }
            return false;
        }
        Identifier giftId = Identifier.tryParse(lootTableId);
        if (giftId == null) {
            if (diag != null) {
                diag.warn("MVPR_GIFT", "Profession " + profId + " has invalid hero_gift_loot_table: " + lootTableId);
            }
            return false;
        }
        if (profKey == null) {
            return false;
        }
        CUSTOM_HERO_GIFTS.put(profKey, ResourceKey.create(Registries.LOOT_TABLE, giftId));
        hasCustomGifts = true;
        return true;
    }

    static boolean hasCustomHeroGifts() {
        return hasCustomGifts;
    }

    static void resetHeroGiftsForTest() {
        hasCustomGifts = false;
        CUSTOM_HERO_GIFTS.clear();
    }

    /** Registers {@code MEXT}/{@code MPOI} {@link PoiType} entries before {@code BuiltInRegistries} freeze. */
    static int registerPoiTypes(McntExtDir.PoiTypeDef[] defs, HostDiagRing diag) {
        if (defs == null || defs.length == 0) return 0;
        int count = 0;
        for (McntExtDir.PoiTypeDef def : defs) {
            if (def == null) continue;
            Identifier id = Identifier.tryParse(def.id());
            if (id == null) {
                if (diag != null) diag.warn("MPOI_ID", "Skipping invalid POI type ID: " + def.id());
                continue;
            }
            if (BuiltInRegistries.POINT_OF_INTEREST_TYPE.containsKey(id)) {
                continue;
            }
            Set<BlockState> states = new LinkedHashSet<>();
            boolean bad = false;
            for (String raw : def.blocksCsv().split(",")) {
                String token = raw.trim();
                if (token.isEmpty()) continue;
                Identifier bid = Identifier.tryParse(token);
                if (bid == null || !BuiltInRegistries.BLOCK.containsKey(bid)) {
                    if (diag != null) diag.warn("MPOI_BLOCK", "POI " + def.id() + " references unknown block " + token);
                    bad = true;
                    break;
                }
                Block blk = BuiltInRegistries.BLOCK.getValue(bid);
                if (blk == null || blk == Blocks.AIR) {
                    if (diag != null) diag.warn("MPOI_BLOCK", "POI " + def.id() + " cannot bind air block " + token);
                    bad = true;
                    break;
                }
                for (BlockState st : blk.getStateDefinition().getPossibleStates()) {
                    if (PoiTypes.hasPoi(st) || CUSTOM_POI_BY_STATE.containsKey(st)) {
                        if (diag != null) {
                            diag.warn("MPOI_CONFLICT", "POI " + def.id() + " conflicts on block state " + st);
                        }
                        bad = true;
                        break;
                    }
                    states.add(st);
                }
                if (bad) break;
            }
            if (bad || states.isEmpty()) {
                if (!bad && diag != null) diag.warn("MPOI_EMPTY", "POI " + def.id() + " resolved to 0 block states");
                continue;
            }
            ResourceKey<PoiType> key = ResourceKey.create(Registries.POINT_OF_INTEREST_TYPE, id);
            ImmutableSet<BlockState> frozen = ImmutableSet.copyOf(states);
            Holder.Reference<PoiType> holder = Registry.registerForHolder(
                BuiltInRegistries.POINT_OF_INTEREST_TYPE,
                key,
                new PoiType(frozen, def.maxTickets(), def.validRange()));
            for (BlockState st : frozen) {
                CUSTOM_POI_BY_STATE.put(st, holder);
            }
            hasCustomPoi = true;
            count++;
        }
        return count;
    }

    /** Registers {@code MEXT}/{@code MVPR} {@link VillagerProfession} entries before {@code BuiltInRegistries} freeze. */
    static int registerVillagerProfessions(McntExtDir.VillagerProfDef[] defs, HostDiagRing diag) {
        if (defs == null || defs.length == 0) return 0;
        int count = 0;
        for (McntExtDir.VillagerProfDef def : defs) {
            if (def == null) continue;
            Identifier id = Identifier.tryParse(def.id());
            Identifier poiId = Identifier.tryParse(def.poiId());
            if (id == null || poiId == null) {
                if (diag != null) diag.warn("MVPR_ID", "Skipping invalid villager profession " + def.id() + " (poi=" + def.poiId() + ")");
                continue;
            }
            if (BuiltInRegistries.VILLAGER_PROFESSION.containsKey(id)) {
                continue;
            }
            if (!BuiltInRegistries.POINT_OF_INTEREST_TYPE.containsKey(poiId)) {
                if (diag != null) diag.warn("MVPR_POI", "Profession " + def.id() + " references unknown POI " + def.poiId());
                continue;
            }
            SoundEvent workSound = null;
            if (!def.workSoundId().isEmpty()) {
                Identifier sid = Identifier.tryParse(def.workSoundId());
                if (sid != null && BuiltInRegistries.SOUND_EVENT.containsKey(sid)) {
                    // SOUND_EVENT uses standalone holders that bind during freeze(); avoid getValue() on unbound refs.
                    Optional<Holder.Reference<SoundEvent>> sref = BuiltInRegistries.SOUND_EVENT.get(sid);
                    workSound = (sref.isPresent() && sref.get().isBound())
                        ? sref.get().value()
                        : SoundEvent.createVariableRangeEvent(sid);
                } else if (diag != null) {
                    diag.warn("MVPR_SOUND", "Profession " + def.id() + " references unknown work_sound " + def.workSoundId());
                }
            }
            String nameKey = def.nameKey().isEmpty()
                ? "entity.minecraft.villager." + id.getNamespace() + "." + id.getPath().replace('/', '.')
                : def.nameKey();
            Int2ObjectMap<ResourceKey<TradeSet>> trades = parseTradeSets(def.id(), def.tradeSetsCsv(), diag);
            ResourceKey<PoiType> poiKey = ResourceKey.create(Registries.POINT_OF_INTEREST_TYPE, poiId);
            Predicate<Holder<PoiType>> poiPred = h -> h != null && h.is(poiKey);
            ResourceKey<VillagerProfession> key = ResourceKey.create(Registries.VILLAGER_PROFESSION, id);
            Registry.register(
                BuiltInRegistries.VILLAGER_PROFESSION,
                key,
                new VillagerProfession(
                    Component.translatable(nameKey),
                    poiPred,
                    poiPred,
                    ImmutableSet.of(),
                    ImmutableSet.of(),
                    workSound,
                    trades));
            registerHeroGift(key, def.id(), def.heroGiftLootTable(), diag);
            count++;
        }
        return count;
    }

    /** Parses {@code "1=ns:a,2=ns:b"} (levels {@code 1..=5}) into an unmodifiable {@link Int2ObjectMap}. */
    private static Int2ObjectMap<ResourceKey<TradeSet>> parseTradeSets(String profId, String csv, HostDiagRing diag) {
        if (csv == null || csv.isEmpty()) return Int2ObjectMaps.emptyMap();
        Int2ObjectOpenHashMap<ResourceKey<TradeSet>> map = new Int2ObjectOpenHashMap<>();
        for (String raw : csv.split(",")) {
            String token = raw.trim();
            if (token.isEmpty()) continue;
            int eq = token.indexOf('=');
            if (eq <= 0 || eq >= token.length() - 1) {
                if (diag != null) diag.warn("MVPR_TRADE", "Profession " + profId + " has invalid trade_set entry: " + token);
                continue;
            }
            int lvl;
            try {
                lvl = Integer.parseInt(token.substring(0, eq).trim());
            } catch (NumberFormatException ex) {
                if (diag != null) diag.warn("MVPR_TRADE", "Profession " + profId + " has invalid trade level: " + token);
                continue;
            }
            Identifier tsId = Identifier.tryParse(token.substring(eq + 1).trim());
            if (lvl < 1 || lvl > 5 || tsId == null) {
                if (diag != null) diag.warn("MVPR_TRADE", "Profession " + profId + " has out-of-range/invalid trade_set: " + token);
                continue;
            }
            map.put(lvl, ResourceKey.create(Registries.TRADE_SET, tsId));
        }
        return map.isEmpty() ? Int2ObjectMaps.emptyMap() : Int2ObjectMaps.unmodifiable(map);
    }
}