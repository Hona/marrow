package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.Weighted;
import net.minecraft.util.random.WeightedList;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.world.Containers;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.Shearable;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.crafting.BrewingInput;
import net.minecraft.world.item.crafting.BrewingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe handlers and zero-tax hook callbacks for Pillar P PR 4
 * ({@code GAP-IF-03..08}): {@code entity_xp_reward}, {@code match_brewing},
 * {@code item_potion_effects}, {@code biome_mobs_at}, {@code item_fireworks_info},
 * {@code entity_shear} (with optional direct-to-buffer {@link ItemEntity} capture),
 * {@code roll_loot_table}, {@code enchant_item_random}, {@code set_block_destroy_progress},
 * {@code player_spin_attack}, {@code MBLX_HI_STICKY_SLIME}, and
 * {@code MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL}.
 */
public final class Mc264IndustryOps {
    private static final Set<Block> STICKY_SLIME_BLOCKS = ConcurrentHashMap.newKeySet();
    private static volatile boolean hasAnyStickySlime;
    private static final Set<Block> FUNGUS_BASE_BLOCKS = ConcurrentHashMap.newKeySet();
    private static volatile boolean hasAnyFungusBase;

    private static volatile boolean capturingShearDrops;
    private static final ThreadLocal<List<ItemStack>> SHEAR_CAPTURE = new ThreadLocal<>();

    private Mc264IndustryOps() {}

    /** Registers {@code MBLX} {@code flags_hi} block traits (called from {@link Mc264CraftBlockOps#registerBlockMetadata}). */
    static void registerBlockFlagsHi(Block blk, McntDefs.BlockExtras ex) {
        if (blk == null || ex == null) return;
        if (ex.hasFlagHi(McntDefs.MBLX_HI_STICKY_SLIME)) {
            STICKY_SLIME_BLOCKS.add(blk);
            hasAnyStickySlime = true;
        } else {
            STICKY_SLIME_BLOCKS.remove(blk);
        }
        if (ex.hasFlagHi(McntDefs.MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL)) {
            FUNGUS_BASE_BLOCKS.add(blk);
            hasAnyFungusBase = true;
        } else {
            FUNGUS_BASE_BLOCKS.remove(blk);
        }
    }

    static int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        return switch (op) {
            case CombatEntityCodec.SYNC_OP_ENTITY_XP_REWARD -> syncEntityXpReward(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_MATCH_BREWING -> syncMatchBrewing(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ITEM_POTION_EFFECTS -> syncItemPotionEffects(adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_BIOME_MOBS_AT -> syncBiomeMobsAt(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ITEM_FIREWORKS_INFO -> syncItemFireworksInfo(adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENTITY_SHEAR -> syncEntityShear(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ROLL_LOOT_TABLE -> syncRollLootTable(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENCHANT_ITEM_RANDOM -> syncEnchantItemRandom(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_SET_BLOCK_DESTROY_PROGRESS -> syncSetBlockDestroyProgress(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_PLAYER_SPIN_ATTACK -> syncPlayerSpinAttack(srv, in, inLen, out, outCap);
            default -> -3;
        };
    }

    // --- 517: WorldRead.entity_xp_reward (12 B: entity:u64, as_player:u8, pad:3 -> 4 B i32) ---
    static int syncEntityXpReward(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 12 || in.length < 12 || outCap < 4 || out.length < 4) {
            return -2;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int asPlayerByte = in[8] & 0xFF;
        if (asPlayerByte > 1 || in[9] != 0 || in[10] != 0 || in[11] != 0) return -2;
        if (entityBits == 0L || srv == null || adapter == null || !srv.isSameThread()) {
            return replyI32(out, -1);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof LivingEntity le) || le.isRemoved() || !(le.level() instanceof ServerLevel sl)) {
            return replyI32(out, -1);
        }
        Entity attacker = null;
        if (asPlayerByte == 1) {
            ServerPlayer synth = Mc264FakePlayer.getOrCreate(srv, sl);
            if (synth != null) {
                synth.setServerLevel(sl);
                synth.setPos(le.getX(), le.getY(), le.getZ());
                attacker = synth;
            }
        }
        int xp;
        try {
            xp = Math.max(0, le.getExperienceReward(sl, attacker));
        } catch (RuntimeException ex) {
            return replyI32(out, -1);
        }
        return replyI32(out, xp);
    }

    // --- 518: WorldRead.match_brewing (36 B: dim:i32, in:16B, reagent:16B -> 16 B stack) ---
    static int syncMatchBrewing(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 36 || in.length < 36 || outCap < 16 || out.length < 16) {
            return -2;
        }
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return replyEmptyStack(out);
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        long inHash = PlayerOpsCodec.le64(in, 4);
        int inCnt = PlayerOpsCodec.le32(in, 12);
        int inMeta = PlayerOpsCodec.le32(in, 16);
        long rgHash = PlayerOpsCodec.le64(in, 20);
        int rgCnt = PlayerOpsCodec.le32(in, 28);
        int rgMeta = PlayerOpsCodec.le32(in, 32);
        if (inHash == 0L || rgHash == 0L || inCnt <= 0 || rgCnt <= 0) {
            return replyEmptyStack(out);
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) return replyEmptyStack(out);
        ItemStack inSt = buildStack(adapter, inHash, Math.min(inCnt, 64), inMeta, "MATCH_BREW_IN_META");
        ItemStack rgSt = buildStack(adapter, rgHash, Math.min(rgCnt, 64), rgMeta, "MATCH_BREW_RG_META");
        if (inSt.isEmpty() || rgSt.isEmpty()) {
            return replyEmptyStack(out);
        }
        BrewingInput bi = new BrewingInput(inSt, rgSt);
        Optional<RecipeHolder<BrewingRecipe>> opt;
        try {
            opt = srv.getRecipeManager().getRecipeFor(RecipeType.BREWING, bi, sl);
        } catch (RuntimeException ex) {
            return replyEmptyStack(out);
        }
        if (opt.isEmpty()) return replyEmptyStack(out);
        ItemStack res = opt.get().value().assemble(bi);
        return replyStack(adapter, out, res);
    }

    // --- 519: WorldRead.item_potion_effects (16 B: item_hash:u64, meta_id:u32, max:u32 -> 4 + 20*N B) ---
    static int syncItemPotionEffects(
        Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 16 || in.length < 16 || outCap < 4 || out.length < 4) {
            return -2;
        }
        long itemHash = PlayerOpsCodec.le64(in, 0);
        int metaId = PlayerOpsCodec.le32(in, 8);
        int reqMax = PlayerOpsCodec.le32(in, 12);
        if (adapter == null || itemHash == 0L || reqMax <= 0 || metaId == ComponentInternBridge.META_ID_INVALID) {
            return replyI32(out, 0);
        }
        ItemStack st = buildStack(adapter, itemHash, 1, metaId, "ITEM_POTION_EFF_META");
        if (st.isEmpty()) return replyI32(out, 0);
        PotionContents pc = st.get(DataComponents.POTION_CONTENTS);
        if (pc == null) return replyI32(out, 0);
        int cap = Math.min(Math.min(reqMax, ServerEventCodec.ENTITY_MAX_EFFECTS),
            (Math.min(outCap, out.length) - 4) / ServerEventCodec.ENTITY_EFFECT_BYTES);
        int written = 0;
        for (MobEffectInstance inst : pc.getAllEffects()) {
            if (written >= cap) break;
            if (inst == null) continue;
            Holder<MobEffect> holder = inst.getEffect();
            if (holder == null) continue;
            Optional<ResourceKey<MobEffect>> key = holder.unwrapKey();
            long hash = key.isPresent() ? Xxh64.hash(key.get().identifier().toString()) : 0L;
            if (hash == 0L) {
                Identifier id = BuiltInRegistries.MOB_EFFECT.getKey(holder.value());
                if (id != null) hash = Xxh64.hash(id.toString());
            }
            if (hash == 0L) continue;
            int flags = 0;
            if (holder.value().isBeneficial()) flags |= ServerEventCodec.ENTITY_EFFECT_FLAG_BENEFICIAL;
            if (inst.isAmbient()) flags |= ServerEventCodec.ENTITY_EFFECT_FLAG_AMBIENT;
            if (inst.isVisible()) flags |= ServerEventCodec.ENTITY_EFFECT_FLAG_VISIBLE;
            if (inst.showIcon()) flags |= ServerEventCodec.ENTITY_EFFECT_FLAG_SHOW_ICON;
            int at = 4 + written * ServerEventCodec.ENTITY_EFFECT_BYTES;
            PlayerOpsCodec.putLe64(out, at, hash);
            PlayerOpsCodec.putLe32(out, at + 8, inst.getAmplifier());
            PlayerOpsCodec.putLe32(out, at + 12, inst.getDuration());
            PlayerOpsCodec.putLe32(out, at + 16, flags);
            written++;
        }
        PlayerOpsCodec.putLe32(out, 0, written);
        return 4 + written * ServerEventCodec.ENTITY_EFFECT_BYTES;
    }

    // --- 520: WorldRead.biome_mobs_at (24 B: dim,x,y,z:i32, cat:u8, pad:3, max:u32 -> 4 + 16*N B) ---
    static int syncBiomeMobsAt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 24 || in.length < 24 || outCap < 4 || out.length < 4) {
            return -2;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        int catId = in[16] & 0xFF;
        if (in[17] != 0 || in[18] != 0 || in[19] != 0 || catId > CombatEntityCodec.MOB_CAT_MAX) {
            return -2;
        }
        int reqMax = PlayerOpsCodec.le32(in, 20);
        if (srv == null || adapter == null || !srv.isSameThread() || reqMax <= 0) {
            return replyI32(out, 0);
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) return replyI32(out, 0);
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos) || !sl.hasChunk(x >> 4, z >> 4)) {
            return replyI32(out, 0);
        }
        MobCategory cat = resolveMobCategory(catId);
        if (cat == null) return replyI32(out, 0);
        WeightedList<MobSpawnSettings.SpawnerData> wl;
        try {
            wl = sl.getChunkSource().getGenerator().getMobsAt(sl, sl.structureManager(), cat, pos);
        } catch (RuntimeException ex) {
            return replyI32(out, 0);
        }
        if (wl == null) return replyI32(out, 0);
        List<Weighted<MobSpawnSettings.SpawnerData>> entries = wl.unwrap();
        int cap = Math.min(Math.min(reqMax, CombatEntityCodec.BIOME_MOBS_MAX_OUT),
            (Math.min(outCap, out.length) - 4) / CombatEntityCodec.MOB_SPAWN_ENTRY_BYTES);
        int written = 0;
        for (int i = 0; i < entries.size() && written < cap; i++) {
            Weighted<MobSpawnSettings.SpawnerData> w = entries.get(i);
            if (w == null || w.value() == null || w.value().type() == null) continue;
            Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(w.value().type());
            if (id == null) continue;
            IntProvider cnt = w.value().count();
            int minC = cnt != null ? Math.clamp(cnt.minInclusive(), 0, 65_535) : 1;
            int maxC = cnt != null ? Math.clamp(cnt.maxInclusive(), minC, 65_535) : minC;
            int at = 4 + written * CombatEntityCodec.MOB_SPAWN_ENTRY_BYTES;
            HostCallCodec.putLe64(out, at, Xxh64.hash(id.toString()));
            HostCallCodec.putLe32(out, at + 8, Math.max(0, w.weight()));
            HostCallCodec.putLe16(out, at + 12, minC);
            HostCallCodec.putLe16(out, at + 14, maxC);
            written++;
        }
        HostCallCodec.putLe32(out, 0, written);
        return 4 + written * CombatEntityCodec.MOB_SPAWN_ENTRY_BYTES;
    }

    static MobCategory resolveMobCategory(int catId) {
        return switch (catId) {
            case CombatEntityCodec.MOB_CAT_MONSTER -> MobCategory.MONSTER;
            case CombatEntityCodec.MOB_CAT_CREATURE -> MobCategory.CREATURE;
            case CombatEntityCodec.MOB_CAT_AMBIENT -> MobCategory.AMBIENT;
            case CombatEntityCodec.MOB_CAT_AXOLOTLS -> MobCategory.AXOLOTLS;
            case CombatEntityCodec.MOB_CAT_UNDERGROUND_WATER_CREATURE -> MobCategory.UNDERGROUND_WATER_CREATURE;
            case CombatEntityCodec.MOB_CAT_WATER_CREATURE -> MobCategory.WATER_CREATURE;
            case CombatEntityCodec.MOB_CAT_WATER_AMBIENT -> MobCategory.WATER_AMBIENT;
            case CombatEntityCodec.MOB_CAT_MISC -> MobCategory.MISC;
            default -> null;
        };
    }

    // --- 521: WorldRead.item_fireworks_info (12 B: item_hash:u64, meta_id:u32 -> 12 B) ---
    // out: present:u8@0, flight:u8@1, explosions:u16@2, colors:u16@4, fade_colors:u16@6, trails:u16@8, twinkles:u16@10
    static int syncItemFireworksInfo(
        Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 12 || in.length < 12
            || outCap < CombatEntityCodec.FIREWORKS_INFO_BYTES || out.length < CombatEntityCodec.FIREWORKS_INFO_BYTES) {
            return -2;
        }
        java.util.Arrays.fill(out, 0, CombatEntityCodec.FIREWORKS_INFO_BYTES, (byte) 0);
        long itemHash = PlayerOpsCodec.le64(in, 0);
        int metaId = PlayerOpsCodec.le32(in, 8);
        if (adapter == null || itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) {
            return CombatEntityCodec.FIREWORKS_INFO_BYTES;
        }
        ItemStack st = buildStack(adapter, itemHash, 1, metaId, "ITEM_FIREWORKS_META");
        if (st.isEmpty()) return CombatEntityCodec.FIREWORKS_INFO_BYTES;
        Fireworks fw = st.get(DataComponents.FIREWORKS);
        if (fw == null) return CombatEntityCodec.FIREWORKS_INFO_BYTES;
        int colors = 0;
        int fades = 0;
        int trails = 0;
        int twinkles = 0;
        List<FireworkExplosion> exps = fw.explosions();
        for (int i = 0; i < exps.size(); i++) {
            FireworkExplosion ex = exps.get(i);
            if (ex == null) continue;
            colors += ex.colors().size();
            fades += ex.fadeColors().size();
            if (ex.hasTrail()) trails++;
            if (ex.hasTwinkle()) twinkles++;
        }
        out[0] = 1;
        out[1] = (byte) Math.clamp(fw.flightDuration(), 0, 255);
        HostCallCodec.putLe16(out, 2, Math.clamp(exps.size(), 0, 65_535));
        HostCallCodec.putLe16(out, 4, Math.clamp(colors, 0, 65_535));
        HostCallCodec.putLe16(out, 6, Math.clamp(fades, 0, 65_535));
        HostCallCodec.putLe16(out, 8, Math.clamp(trails, 0, 65_535));
        HostCallCodec.putLe16(out, 10, Math.clamp(twinkles, 0, 65_535));
        return CombatEntityCodec.FIREWORKS_INFO_BYTES;
    }

    // --- 522: WorldWrite.entity_shear (28 B: entity:u64, tool_h:u64, tool_m:u32, capture:u8, pad:3, max:u32 -> 4 B i32 + 16*N) ---
    static int syncEntityShear(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 28 || in.length < 28 || outCap < 4 || out.length < 4) {
            return -2;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        long toolHash = PlayerOpsCodec.le64(in, 8);
        int toolMeta = PlayerOpsCodec.le32(in, 16);
        int capByte = in[20] & 0xFF;
        if (capByte > 1 || in[21] != 0 || in[22] != 0 || in[23] != 0) return -2;
        int reqMax = Math.max(0, PlayerOpsCodec.le32(in, 24));
        if (entityBits == 0L || srv == null || adapter == null || !srv.isSameThread()) {
            return replyI32(out, -1);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof Shearable sh) || e.isRemoved() || !(e.level() instanceof ServerLevel sl)
            || !sh.readyForShearing()) {
            return replyI32(out, -1);
        }
        ItemStack tool = toolHash == 0L
            ? new ItemStack(Items.SHEARS)
            : buildStack(adapter, toolHash, 1, toolMeta, "ENTITY_SHEAR_TOOL_META");
        if (tool.isEmpty()) {
            tool = new ItemStack(Items.SHEARS);
        }
        boolean capture = capByte == 1;
        if (!capture) {
            sh.shear(sl, SoundSource.BLOCKS, tool);
            return replyI32(out, 0);
        }
        ArrayList<ItemStack> captured = new ArrayList<>(4);
        List<ItemStack> prev = SHEAR_CAPTURE.get();
        SHEAR_CAPTURE.set(captured);
        capturingShearDrops = true;
        try {
            sh.shear(sl, SoundSource.BLOCKS, tool);
        } finally {
            if (prev == null) {
                SHEAR_CAPTURE.remove();
                capturingShearDrops = false;
            } else {
                SHEAR_CAPTURE.set(prev);
            }
        }
        int maxSlots = Math.min(Math.min(reqMax, HostCallCodec.LOOT_MAX_STACKS),
            (Math.min(outCap, out.length) - 4) / 16);
        int written = 0;
        for (int i = 0; i < captured.size(); i++) {
            ItemStack s = captured.get(i);
            if (s == null || s.isEmpty()) continue;
            if (written < maxSlots && writeLootStack(adapter, out, 4 + written * 16, s)) {
                written++;
            } else {
                // Never silently void overflow drops when caller buffer is smaller than shear output.
                Containers.dropItemStack(sl, e.getX(), e.getY(), e.getZ(), s);
            }
        }
        HostCallCodec.putLe32(out, 0, written);
        return 4 + written * 16;
    }

    // --- 523: WorldWrite.roll_loot_table (72 B -> 4 B u32 + 16*N) ---
    // in: dim:i32@0, param_set:u8@4, pad:3@5, table_h:u64@8, ox,oy,oz:f64@16, entity:u64@40,
    //     tool_h:u64@48, tool_m:u32@56, luck:f32@60, flags:u32@64, max:u32@68
    static int syncRollLootTable(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 72 || in.length < 72 || outCap < 4 || out.length < 4) {
            return -2;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int paramSet = in[4] & 0xFF;
        if (in[5] != 0 || in[6] != 0 || in[7] != 0 || paramSet > CombatEntityCodec.LOOT_SET_MAX) {
            return -2;
        }
        long tableHash = PlayerOpsCodec.le64(in, 8);
        double ox = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 16));
        double oy = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        double oz = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 32));
        long entityBits = PlayerOpsCodec.le64(in, 40);
        long toolHash = PlayerOpsCodec.le64(in, 48);
        int toolMeta = PlayerOpsCodec.le32(in, 56);
        float luck = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 60));
        int flags = PlayerOpsCodec.le32(in, 64);
        int reqMax = PlayerOpsCodec.le32(in, 68);
        if ((flags & ~CombatEntityCodec.LOOT_ROLL_FLAGS_MASK) != 0
            || !Double.isFinite(ox) || !Double.isFinite(oy) || !Double.isFinite(oz)
            || !Float.isFinite(luck)) {
            return -2;
        }
        if (srv == null || adapter == null || !srv.isSameThread() || reqMax <= 0) {
            return replyI32(out, 0);
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) return replyI32(out, 0);
        Entity ent = entityBits != 0L ? adapter.resolveTargetEntity(srv, entityBits, (int) entityBits) : null;
        if (ent != null && ent.isRemoved()) ent = null;

        LootTable table;
        if (tableHash == 0L) {
            if (paramSet != CombatEntityCodec.LOOT_SET_ENTITY || ent == null) {
                return replyI32(out, 0);
            }
            Optional<ResourceKey<LootTable>> keyOpt = ent.getLootTable();
            if (keyOpt.isEmpty()) return replyI32(out, 0);
            table = srv.reloadableRegistries().getLootTable(keyOpt.get());
        } else {
            table = Mc264BlockOps.resolveLootTableByHash(srv, tableHash);
        }
        if (table == null || table == LootTable.EMPTY) {
            return replyI32(out, 0);
        }
        ItemStack tool = toolHash != 0L
            ? buildStack(adapter, toolHash, 1, toolMeta, "ROLL_LOOT_TOOL_META")
            : ItemStack.EMPTY;
        Vec3 origin = new Vec3(ox, oy, oz);
        boolean asPlayer = (flags & CombatEntityCodec.LOOT_ROLL_AS_PLAYER) != 0;
        LootParams.Builder b = new LootParams.Builder(sl)
            .withParameter(LootContextParams.ORIGIN, origin)
            .withLuck(Math.clamp(luck, -1024.0f, 1024.0f));
        ServerPlayer synth = null;
        boolean gaveSynthTool = false;
        try {
            LootParams params;
            switch (paramSet) {
                case CombatEntityCodec.LOOT_SET_CHEST -> {
                    if (ent != null) b.withOptionalParameter(LootContextParams.THIS_ENTITY, ent);
                    params = b.create(LootContextParamSets.CHEST);
                }
                case CombatEntityCodec.LOOT_SET_FISHING -> {
                    ItemStack rod = tool.isEmpty() ? new ItemStack(Items.FISHING_ROD) : tool;
                    b.withParameter(LootContextParams.TOOL, rod);
                    if (ent != null) b.withOptionalParameter(LootContextParams.THIS_ENTITY, ent);
                    params = b.create(LootContextParamSets.FISHING);
                }
                case CombatEntityCodec.LOOT_SET_ENTITY -> {
                    if (ent == null) return replyI32(out, 0);
                    b.withParameter(LootContextParams.THIS_ENTITY, ent);
                    DamageSource ds;
                    if (asPlayer) {
                        synth = Mc264FakePlayer.getOrCreate(srv, sl);
                        if (synth != null) {
                            synth.setServerLevel(sl);
                            synth.setPos(ox, oy, oz);
                            if (!tool.isEmpty()) {
                                synth.getInventory().setSelectedSlot(0);
                                synth.getInventory().setItem(0, tool.copy());
                                gaveSynthTool = true;
                            }
                            ds = sl.damageSources().playerAttack(synth);
                            b.withOptionalParameter(LootContextParams.ATTACKING_ENTITY, synth);
                            b.withOptionalParameter(LootContextParams.DIRECT_ATTACKING_ENTITY, synth);
                            b.withOptionalParameter(LootContextParams.LAST_DAMAGE_PLAYER, synth);
                        } else {
                            ds = sl.damageSources().generic();
                        }
                    } else {
                        ds = sl.damageSources().generic();
                    }
                    b.withParameter(LootContextParams.DAMAGE_SOURCE, ds);
                    params = b.create(LootContextParamSets.ENTITY);
                }
                case CombatEntityCodec.LOOT_SET_GIFT -> {
                    Entity giver = ent;
                    if (giver == null) {
                        synth = Mc264FakePlayer.getOrCreate(srv, sl);
                        if (synth == null) return replyI32(out, 0);
                        synth.setServerLevel(sl);
                        synth.setPos(ox, oy, oz);
                        giver = synth;
                    }
                    b.withParameter(LootContextParams.THIS_ENTITY, giver);
                    params = b.create(LootContextParamSets.GIFT);
                }
                default -> {
                    return replyI32(out, 0);
                }
            }
            List<ItemStack> drops = table.getRandomItems(params);
            int maxSlots = Math.min(Math.min(reqMax, HostCallCodec.LOOT_MAX_STACKS),
                (Math.min(outCap, out.length) - 4) / 16);
            int written = 0;
            for (int i = 0; i < drops.size() && written < maxSlots; i++) {
                ItemStack s = drops.get(i);
                if (s != null && !s.isEmpty() && writeLootStack(adapter, out, 4 + written * 16, s)) {
                    written++;
                }
            }
            HostCallCodec.putLe32(out, 0, written);
            return 4 + written * 16;
        } catch (RuntimeException ex) {
            return replyI32(out, 0);
        } finally {
            if (gaveSynthTool && synth != null) {
                synth.getInventory().setItem(0, ItemStack.EMPTY);
            }
        }
    }

    // --- 524: WorldWrite.enchant_item_random (40 B: dim:i32, stack:16B, level:i32, tag_h:u64, seed:u64 -> 16 B) ---
    static int syncEnchantItemRandom(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 40 || in.length < 40 || outCap < 16 || out.length < 16) {
            return -2;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        long itemHash = PlayerOpsCodec.le64(in, 4);
        int count = PlayerOpsCodec.le32(in, 12);
        int metaId = PlayerOpsCodec.le32(in, 16);
        int level = PlayerOpsCodec.le32(in, 20);
        long tagHash = PlayerOpsCodec.le64(in, 24);
        long seed = PlayerOpsCodec.le64(in, 32);
        if (srv == null || adapter == null || !srv.isSameThread()
            || itemHash == 0L || count <= 0 || level <= 0) {
            return replyEmptyStack(out);
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) return replyEmptyStack(out);
        ItemStack st = buildStack(adapter, itemHash, 1, metaId, "ENCHANT_RAND_IN_META");
        if (st.isEmpty() || (!st.isEnchantable() && !st.is(Items.BOOK))) {
            return replyEmptyStack(out);
        }
        Optional<HolderSet<Enchantment>> pool = Optional.empty();
        if (tagHash != 0L) {
            Optional<Registry<Enchantment>> regOpt = sl.registryAccess().lookup(Registries.ENCHANTMENT);
            if (regOpt.isEmpty()) return replyEmptyStack(out);
            HolderSet.Named<Enchantment> matched = regOpt.get().listTags()
                .filter(named -> Xxh64.hash(named.key().location().toString()) == tagHash)
                .findFirst()
                .orElse(null);
            if (matched == null) return replyEmptyStack(out);
            pool = Optional.of(matched);
        }
        int clampedLvl = Math.min(level, CombatEntityCodec.ENCHANT_LEVEL_MAX);
        RandomSource rng = seed != 0L ? RandomSource.create(seed) : sl.getRandom();
        ItemStack res;
        try {
            res = EnchantmentHelper.enchantItem(rng, st, clampedLvl, sl.registryAccess(), pool);
        } catch (RuntimeException ex) {
            return replyEmptyStack(out);
        }
        if (res == null || res.isEmpty()) return replyEmptyStack(out);
        ItemEnchantments stored = res.getOrDefault(DataComponents.STORED_ENCHANTMENTS, ItemEnchantments.EMPTY);
        if (!res.isEnchanted() && stored.isEmpty()) {
            return replyEmptyStack(out);
        }
        return replyStack(adapter, out, res);
    }

    // --- 525: WorldWrite.set_block_destroy_progress (24 B: dim,breaker,x,y,z,stage:i32 -> 1 B bool) ---
    static int syncSetBlockDestroyProgress(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 24 || in.length < 24 || outCap < 1 || out.length < 1) {
            return -2;
        }
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int breakerId = PlayerOpsCodec.le32(in, 4);
        int x = PlayerOpsCodec.le32(in, 8);
        int y = PlayerOpsCodec.le32(in, 12);
        int z = PlayerOpsCodec.le32(in, 16);
        int stage = normalizeDestroyStage(PlayerOpsCodec.le32(in, 20));
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) return replyBool(out, false);
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos)) return replyBool(out, false);
        sl.destroyBlockProgress(breakerId, pos, stage);
        return replyBool(out, true);
    }

    static int normalizeDestroyStage(int stage) {
        return (stage < 0 || stage > 9) ? -1 : stage;
    }

    // --- 526: WorldWrite.player_spin_attack (12 B: player_id:u32, ticks:i32, damage:f32 -> 1 B bool) ---
    static int syncPlayerSpinAttack(
        MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 12 || in.length < 12 || outCap < 1 || out.length < 1) {
            return -2;
        }
        int playerId = PlayerOpsCodec.le32(in, 0);
        int ticks = PlayerOpsCodec.le32(in, 4);
        float damage = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 8));
        if (playerId == 0 || ticks <= 0 || !Float.isFinite(damage) || damage < 0.0f) {
            return replyBool(out, false);
        }
        if (srv == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        ServerPlayer sp = null;
        for (ServerPlayer cand : srv.getPlayerList().getPlayers()) {
            if (cand.getId() == playerId) {
                sp = cand;
                break;
            }
        }
        if (sp == null || sp.isRemoved()) return replyBool(out, false);
        int clampedTicks = Math.min(ticks, CombatEntityCodec.SPIN_ATTACK_MAX_TICKS);
        float clampedDmg = Math.min(damage, CombatEntityCodec.SPIN_ATTACK_MAX_DAMAGE);
        sp.startAutoSpinAttack(clampedTicks, clampedDmg, sp.getMainHandItem());
        return replyBool(out, true);
    }

    // -----------------------------------------------------------------------
    // Zero-tax ClassFileHooker callbacks (common: server + client)
    // -----------------------------------------------------------------------

    /**
     * {@code ServerLevel.addFreshEntity(Entity)} HEAD veto hook: captures {@link ItemEntity} drops
     * only while {@link #syncEntityShear} is actively shearing with {@code capture_drops = true}.
     */
    public static boolean onServerLevelAddFreshEntity(Entity entity) {
        if (!capturingShearDrops || !(entity instanceof ItemEntity ie)) {
            return false;
        }
        List<ItemStack> sink = SHEAR_CAPTURE.get();
        if (sink == null) return false;
        ItemStack st = ie.getItem();
        if (st != null && !st.isEmpty()) {
            sink.add(st.copy());
        }
        return true;
    }

    /** {@code PistonStructureResolver.isSticky(BlockState)} tailFilterReturn ({@code MBLX_HI_STICKY_SLIME}). */
    static boolean isStickySlime(BlockState state) {
        return hasAnyStickySlime && state != null && STICKY_SLIME_BLOCKS.contains(state.getBlock());
    }

    public static boolean filterPistonIsSticky(boolean orig, BlockState state) {
        if (orig || !hasAnyStickySlime || state == null) return orig;
        return STICKY_SLIME_BLOCKS.contains(state.getBlock());
    }

    /**
     * {@code PistonStructureResolver.canStickToEachOther(BlockState, BlockState)} tailFilterReturn:
     * treats {@code MBLX_HI_STICKY_SLIME} blocks like vanilla {@code SLIME_BLOCK} (does not stick to
     * {@code HONEY_BLOCK}; sticks to non-sticky blocks, {@code SLIME_BLOCK}, and other sticky-slime blocks).
     */
    public static boolean filterPistonCanStick(boolean orig, BlockState a, BlockState b) {
        if (!orig || !hasAnyStickySlime || a == null || b == null) return orig;
        boolean aSlime = STICKY_SLIME_BLOCKS.contains(a.getBlock());
        boolean bSlime = STICKY_SLIME_BLOCKS.contains(b.getBlock());
        if ((aSlime && b.is(Blocks.HONEY_BLOCK)) || (bSlime && a.is(Blocks.HONEY_BLOCK))) {
            return false;
        }
        return true;
    }

    /**
     * Redirect for {@code BlockState.is(Object)} in {@code NetherFungusBlock.isValidBonemealTarget}
     * and {@code HugeFungusFeature.place} ({@code MBLX_HI_SUSTAIN_FUNGUS_BONEMEAL}).
     */
    public static boolean isValidFungusBase(BlockState below, Object requiredBlock) {
        if (below == null) return false;
        if (requiredBlock instanceof Block b && below.is(b)) return true;
        return hasAnyFungusBase && FUNGUS_BASE_BLOCKS.contains(below.getBlock());
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static ItemStack buildStack(Mc264Adapter ad, long itemHash, int count, int metaId, String diag) {
        if (itemHash == 0L || count <= 0 || metaId == ComponentInternBridge.META_ID_INVALID) {
            return ItemStack.EMPTY;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) return ItemStack.EMPTY;
        ItemStack st = ad.buildItemStack(item, itemHash, count, metaId, diag);
        return st != null ? st : ItemStack.EMPTY;
    }

    private static boolean writeLootStack(Mc264Adapter ad, byte[] out, int off, ItemStack s) {
        long ih = Mc264PortBeOps.itemHashOf(s.getItem());
        if (ih == 0L) return false;
        int metaId = s.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(s);
        if (metaId == ComponentInternBridge.META_ID_INVALID) return false;
        HostCallCodec.putLe64(out, off, ih);
        HostCallCodec.putLe32(out, off + 8, s.getCount());
        HostCallCodec.putLe32(out, off + 12, metaId);
        return true;
    }

    private static int replyStack(Mc264Adapter ad, byte[] out, ItemStack s) {
        if (s == null || s.isEmpty() || !writeLootStack(ad, out, 0, s)) {
            return replyEmptyStack(out);
        }
        return 16;
    }

    private static int replyEmptyStack(byte[] out) {
        java.util.Arrays.fill(out, 0, 16, (byte) 0);
        return 16;
    }

    private static int replyI32(byte[] out, int val) {
        HostCallCodec.putLe32(out, 0, val);
        return 4;
    }

    private static int replyBool(byte[] out, boolean ok) {
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }
}