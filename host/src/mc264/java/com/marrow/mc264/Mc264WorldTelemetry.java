package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ItemDetailsCodec;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.DataResult;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.npc.InventoryCarrier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.ContainerEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.saveddata.WeatherData;

/**
 * Common, dedicated-server-safe read-only host-call handlers for:
 * <ul>
 *   <li>{@link HostCallCodec#HC_ENTITY_SOUNDS} ({@code WorldRead.entity_sounds})</li>
 *   <li>{@link HostCallCodec#HC_ENTITY_CONTAINER_SLOTS} ({@code WorldRead.entity_container_slots})</li>
 *   <li>{@link HostCallCodec#HC_WORLD_TELEMETRY} ({@code WorldRead.world_telemetry})</li>
 *   <li>{@link HostCallCodec#HC_ITEM_META_EX} ({@code WorldRead.item_meta_ex})</li>
 *   <li>{@link HostCallCodec#HC_ITEM_DESTROY_SPEED} ({@code WorldRead.item_destroy_speed})</li>
 *   <li>{@link HostCallCodec#HC_ITEM_COMPONENTS_SNBT} ({@code WorldRead.item_components_snbt})</li>
 *   <li>{@link HostCallCodec#HC_ITEM_TOOLTIP_LINES_SERVER} ({@code WorldRead.item_tooltip_lines_server})</li>
 *   <li>{@link HostCallCodec#HC_BLOCK_POSSIBLE_PROPS} ({@code WorldRead.block_possible_props})</li>
 *   <li>{@link HostCallCodec#HC_FLUID_INFO} ({@code Data.fluid_info})</li>
 * </ul>
 */
public final class Mc264WorldTelemetry {
    private static final long ERR_UNAVAILABLE = -1L;
    private static final long ERR_TOO_LARGE = -2L;

    private Mc264WorldTelemetry() {}

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_ENTITY_SOUNDS -> hcEntitySounds(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_CONTAINER_SLOTS -> hcEntityContainerSlots(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_WORLD_TELEMETRY -> hcWorldTelemetry(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ITEM_META_EX -> hcItemMetaEx(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ITEM_DESTROY_SPEED -> hcItemDestroySpeed(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ITEM_COMPONENTS_SNBT -> hcItemComponentsSnbt(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ITEM_TOOLTIP_LINES_SERVER -> hcItemTooltipLinesServer(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_POSSIBLE_PROPS -> hcBlockPossibleProps(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_FLUID_INFO -> hcFluidInfo(in, inLen, out, outCap);
            default -> Mc264ExplosionAnimalOps.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    static long soundHash(SoundEvent ev) {
        if (ev == null) return 0L;
        Identifier key = BuiltInRegistries.SOUND_EVENT.getKey(ev);
        if (key == null) key = ev.location();
        return key != null ? Xxh64.hash(key.toString()) : 0L;
    }

    private static int writeTextStatus(byte[] out, long status) {
        HostCallCodec.putLe64(out, 0, status);
        HostCallCodec.putLe32(out, 8, 0);
        return 12;
    }

    private static int writeTextReply(byte[] out, int outCap, int reqMax, byte[] utf8) {
        int total = utf8.length;
        int copyN = Math.min(total, Math.min(Math.max(0, reqMax), outCap - 12));
        HostCallCodec.putLe64(out, 0, total);
        HostCallCodec.putLe32(out, 8, copyN);
        if (copyN > 0) {
            System.arraycopy(utf8, 0, out, 12, copyN);
        }
        return 12 + copyN;
    }

    // in: entity_id:u64 (8 B) -> out: ok:u8, hurt:u64, death:u64 (17 B)
    static int hcEntitySounds(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 17) return HostCallCodec.HC_ERR_TOO_SMALL;
        Arrays.fill(out, 0, 17, (byte) 0);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return 17;
        long rawId = HostCallCodec.getLe64(in, 0);
        Entity e = ad.resolveTargetEntity(srv, rawId, (int) rawId);
        if (!(e instanceof LivingEntity le) || !(le instanceof LivingEntitySoundAccess acc)) {
            return 17;
        }
        SoundEvent hurt = acc.marrow$getHurtSound(le.damageSources().generic());
        SoundEvent death = acc.marrow$getDeathSound();
        out[0] = 1;
        HostCallCodec.putLe64(out, 1, soundHash(hurt));
        HostCallCodec.putLe64(out, 9, soundHash(death));
        return 17;
    }

    // in: entity_id:u64, start:u32, max_count:u32 (16 B) -> out: total:i32, count:u32, stacks[count]*16
    static int hcEntityContainerSlots(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe32(out, 0, -1);
        HostCallCodec.putLe32(out, 4, 0);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return 8;
        long rawId = HostCallCodec.getLe64(in, 0);
        long startU = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 8));
        int reqMax = HostCallCodec.getLe32(in, 12);
        if (reqMax < 0) reqMax = HostCallCodec.ENTITY_CONTAINER_MAX_PAGE;
        Entity e = ad.resolveTargetEntity(srv, rawId, (int) rawId);
        if (e == null) return 8;
        if (e instanceof Player) {
            HostCallCodec.putLe32(out, 0, 0);
            return 8;
        }
        List<ItemStack> rawList = null;
        Container container = null;
        if (e instanceof ContainerEntity ce) {
            // Read backing list directly so unopened loot tables are never unpacked on a read-only query.
            rawList = ce.getItemStacks();
        } else if (e instanceof Container c) {
            container = c;
        } else if (e instanceof InventoryCarrier ic) {
            container = ic.getInventory();
        } else if (e instanceof HorseInventoryAccess ha) {
            container = ha.marrow$getInventory();
        }
        int total = rawList != null ? rawList.size() : (container != null ? container.getContainerSize() : 0);
        HostCallCodec.putLe32(out, 0, total);
        if (total <= 0 || startU >= total) return 8;
        int start = (int) startU;
        int room = (outCap - 8) / 16;
        int cap = Math.min(Math.min(reqMax, HostCallCodec.ENTITY_CONTAINER_MAX_PAGE), room);
        int count = Math.min(cap, total - start);
        HostCallCodec.putLe32(out, 4, count);
        for (int i = 0; i < count; i++) {
            ItemStack st = rawList != null ? rawList.get(start + i) : container.getItem(start + i);
            int at = 8 + i * 16;
            if (st == null || st.isEmpty()) {
                HostCallCodec.putLe64(out, at, 0L);
                HostCallCodec.putLe32(out, at + 8, 0);
                HostCallCodec.putLe32(out, at + 12, 0);
            } else {
                long ih = Mc264PortBeOps.itemHashOf(st.getItem());
                int meta = ad.internItemStackMeta(st);
                if (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID) {
                    HostCallCodec.putLe64(out, at, 0L);
                    HostCallCodec.putLe32(out, at + 8, 0);
                    HostCallCodec.putLe32(out, at + 12, 0);
                } else {
                    HostCallCodec.putLe64(out, at, ih);
                    HostCallCodec.putLe32(out, at + 8, Math.max(0, st.getCount()));
                    HostCallCodec.putLe32(out, at + 12, meta);
                }
            }
        }
        return 8 + count * 16;
    }

    // in: dim:i32 (4 B) -> out: ok:u8, pad:u8, copy_len:u16, rain:i32, thunder:i32, clear:i32, avg_ns:i64, name_len:u32, utf8[copy_len]
    static int hcWorldTelemetry(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 4) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 28) return HostCallCodec.HC_ERR_TOO_SMALL;
        Arrays.fill(out, 0, 28, (byte) 0);
        int dim = HostCallCodec.getLe32(in, 0);
        ServerLevel sl = Mc264PortBeOps.serverLevelOnThread(ad, dim);
        if (sl == null) return 28;
        MinecraftServer srv = sl.getServer();
        WeatherData wd = sl.getWeatherData();
        int rain = wd != null ? wd.getRainTime() : 0;
        int thunder = wd != null ? wd.getThunderTime() : 0;
        int clear = wd != null ? wd.getClearWeatherTime() : 0;
        long avgNs = Math.max(0L, srv.getAverageTickTimeNanos());
        String rawName = srv.getWorldData() != null ? srv.getWorldData().getLevelName() : "";
        byte[] nameUtf8 = ItemDetailsCodec.encodeBoundedUtf8(
            rawName != null ? rawName : "", HostCallCodec.WORLD_TELEMETRY_NAME_MAX_BYTES);
        int copyN = Math.min(nameUtf8.length, outCap - 28);
        out[0] = 1;
        out[1] = 0;
        out[2] = (byte) (copyN & 0xFF);
        out[3] = (byte) ((copyN >>> 8) & 0xFF);
        HostCallCodec.putLe32(out, 4, rain);
        HostCallCodec.putLe32(out, 8, thunder);
        HostCallCodec.putLe32(out, 12, clear);
        HostCallCodec.putLe64(out, 16, avgNs);
        HostCallCodec.putLe32(out, 24, nameUtf8.length);
        if (copyN > 0) {
            System.arraycopy(nameUtf8, 0, out, 28, copyN);
        }
        return 28 + copyN;
    }

    @SuppressWarnings("deprecation")
    private static boolean areComponentsBound(Item item) {
        if (item == null || item == Items.AIR) return false;
        net.minecraft.core.Holder.Reference<Item> ref = item.builtInRegistryHolder();
        return ref != null && ref.isBound() && ref.areComponentsBound();
    }

    private static ItemStack resolveStack(Mc264Adapter ad, long itemHash, int metaId, String tag) {
        if (ad == null || itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) return null;
        Item item = ad.resolveItemByHash(itemHash);
        if (!areComponentsBound(item)) return null;
        return ad.buildItemStack(item, itemHash, 1, metaId, tag);
    }

    // in: item_hash:u64, meta_id:u32 (12 B) -> out: ok:u8, rarity:u8, enchantable:u8, pad:u8, repair_cost:i32 (8 B)
    static int hcItemMetaEx(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        Arrays.fill(out, 0, 8, (byte) 0);
        ItemStack stack = resolveStack(ad, HostCallCodec.getLe64(in, 0), HostCallCodec.getLe32(in, 8), "ITEM_META_EX");
        if (stack == null || stack.isEmpty()) return 8;
        Rarity r = stack.getRarity();
        int rar = r != null ? Math.clamp(r.ordinal(), 0, 3) : 0;
        Integer rc = stack.get(DataComponents.REPAIR_COST);
        out[0] = 1;
        out[1] = (byte) rar;
        out[2] = (byte) (stack.isEnchantable() ? 1 : 0);
        HostCallCodec.putLe32(out, 4, rc != null ? rc.intValue() : 0);
        return 8;
    }

    // in: item_hash:u64, meta_id:u32, state_id:u32 (16 B) -> out: speed_f32_bits:u32 (4 B)
    static int hcItemDestroySpeed(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe32(out, 0, 0);
        if (ad == null) return 4;
        long itemHash = HostCallCodec.getLe64(in, 0);
        int metaId = HostCallCodec.getLe32(in, 8);
        int stateId = HostCallCodec.getLe32(in, 12);
        if (metaId == ComponentInternBridge.META_ID_INVALID) return 4;
        BlockState state = ad.resolveBlockState(stateId, "item_destroy_speed");
        if (state == null) return 4;
        ItemStack stack = ItemStack.EMPTY;
        if (itemHash != 0L) {
            ItemStack built = resolveStack(ad, itemHash, metaId, "ITEM_DESTROY_SPEED");
            if (built == null) return 4;
            stack = built;
        }
        float spd = stack.getDestroySpeed(state);
        if (!Float.isFinite(spd) || spd < 0.0f) spd = 0.0f;
        HostCallCodec.putLe32(out, 0, Float.floatToRawIntBits(spd));
        return 4;
    }

    /** Redacts {@code minecraft:container_loot.seed} in-place so read-only SNBT queries cannot leak loot seeds. */
    static void redactContainerLootSeed(CompoundTag root) {
        if (root == null) return;
        Tag loot = root.get("minecraft:container_loot");
        if (loot instanceof CompoundTag ct) {
            ct.remove("seed");
        }
    }

    /** Encodes a stack's component patch or full non-transient component map into a {@link CompoundTag}. */
    static CompoundTag encodeComponentsTag(ItemStack stack, boolean includeDefaults, RegistryOps<Tag> ops) {
        if (!includeDefaults) {
            DataComponentPatch patch = stack.getComponentsPatch();
            if (patch.isEmpty()) return new CompoundTag();
            DataResult<Tag> res = DataComponentPatch.CODEC.encodeStart(ops, patch);
            Tag t = res.result().orElse(null);
            if (!(t instanceof CompoundTag ct)) return null;
            CompoundTag copy = ct.copy();
            redactContainerLootSeed(copy);
            return copy;
        }
        CompoundTag out = new CompoundTag();
        for (TypedDataComponent<?> tc : stack.getComponents()) {
            DataComponentType<?> type = tc.type();
            if (type == null || type.isTransient() || type.codec() == null) continue;
            Identifier id = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(type);
            if (id == null) continue;
            Tag val = tc.encodeValue(ops).result().orElse(null);
            if (val != null) {
                out.put(id.toString(), val.copy());
            }
        }
        redactContainerLootSeed(out);
        return out;
    }

    // in: item_hash:u64, meta_id:u32, include_defaults:u8, pad[3], req_max:u32 (20 B) -> out: total:i64, copy_len:u32, utf8
    static int hcItemComponentsSnbt(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 12) return HostCallCodec.HC_ERR_TOO_SMALL;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return writeTextStatus(out, ERR_UNAVAILABLE);
        int inc = in[12] & 0xFF;
        if (inc > 1) return HostCallCodec.HC_ERR_BAD_ARG;
        int reqMax = HostCallCodec.getLe32(in, 16);
        ItemStack stack = resolveStack(ad, HostCallCodec.getLe64(in, 0), HostCallCodec.getLe32(in, 8), "ITEM_COMPONENTS_SNBT");
        if (stack == null || stack.isEmpty()) return writeTextStatus(out, ERR_UNAVAILABLE);
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, srv.registryAccess());
        CompoundTag tag = encodeComponentsTag(stack, inc == 1, ops);
        if (tag == null) return writeTextStatus(out, ERR_UNAVAILABLE);
        String snbt = tag.toString();
        if (snbt.length() > HostCallCodec.ITEM_COMPONENTS_SNBT_MAX_BYTES) {
            return writeTextStatus(out, ERR_TOO_LARGE);
        }
        byte[] utf8 = snbt.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > HostCallCodec.ITEM_COMPONENTS_SNBT_MAX_BYTES) {
            return writeTextStatus(out, ERR_TOO_LARGE);
        }
        return writeTextReply(out, outCap, reqMax, utf8);
    }

    // in: item_hash:u64, meta_id:u32, player_id:u32, advanced:u8, pad[3], req_max:u32 (24 B) -> out: total:i64, copy_len:u32, utf8
    static int hcItemTooltipLinesServer(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 24) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 12) return HostCallCodec.HC_ERR_TOO_SMALL;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return writeTextStatus(out, ERR_UNAVAILABLE);
        int adv = in[16] & 0xFF;
        if (adv > 1) return HostCallCodec.HC_ERR_BAD_ARG;
        int playerId = HostCallCodec.getLe32(in, 12);
        int reqMax = HostCallCodec.getLe32(in, 20);
        ItemStack stack = resolveStack(ad, HostCallCodec.getLe64(in, 0), HostCallCodec.getLe32(in, 8), "ITEM_TOOLTIP_SERVER");
        if (stack == null || stack.isEmpty()) return writeTextStatus(out, ERR_UNAVAILABLE);
        ServerPlayer player = playerId != 0 ? ad.findServerPlayerOnThread(playerId) : null;
        ServerLevel level = player != null ? player.level() : srv.overworld();
        Item.TooltipContext ctx = level != null
            ? Item.TooltipContext.of(level)
            : Item.TooltipContext.of(srv.registryAccess());
        TooltipFlag flag = adv == 1 ? TooltipFlag.ADVANCED : TooltipFlag.NORMAL;
        List<Component> lines = stack.getTooltipLines(ctx, player, flag);
        StringBuilder sb = new StringBuilder();
        if (lines != null) {
            for (int i = 0; i < lines.size(); i++) {
                if (i > 0) sb.append('\n');
                Component c = lines.get(i);
                if (c != null) sb.append(c.getString());
                if (sb.length() > HostCallCodec.ITEM_TOOLTIP_SERVER_MAX_BYTES) break;
            }
        }
        byte[] utf8 = ItemDetailsCodec.encodeBoundedUtf8(sb.toString(), HostCallCodec.ITEM_TOOLTIP_SERVER_MAX_BYTES);
        return writeTextReply(out, outCap, reqMax, utf8);
    }

    /** Formats {@code "name=v1,v2,...\n"} for every property in {@code block.getStateDefinition()}. */
    static String formatPossibleProps(Block block) {
        Collection<Property<?>> props = block.getStateDefinition().getProperties();
        if (props.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Property<?> p : props) {
            appendPropertyLine(sb, p);
        }
        return sb.toString();
    }

    private static <T extends Comparable<T>> void appendPropertyLine(StringBuilder sb, Property<T> prop) {
        sb.append(prop.getName()).append('=');
        List<T> vals = prop.getPossibleValues();
        for (int i = 0; i < vals.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(prop.getName(vals.get(i)));
        }
        sb.append('\n');
    }

    // in: state_id:u32, req_max:u32 (8 B) -> out: total:i64, copy_len:u32, utf8
    static int hcBlockPossibleProps(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 12) return HostCallCodec.HC_ERR_TOO_SMALL;
        if (ad == null) return writeTextStatus(out, ERR_UNAVAILABLE);
        int stateId = HostCallCodec.getLe32(in, 0);
        int reqMax = HostCallCodec.getLe32(in, 4);
        BlockState state = ad.resolveBlockState(stateId, "block_possible_props");
        if (state == null) return writeTextStatus(out, ERR_UNAVAILABLE);
        String text = formatPossibleProps(state.getBlock());
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > HostCallCodec.BLOCK_POSSIBLE_PROPS_MAX_BYTES) {
            return writeTextStatus(out, ERR_TOO_LARGE);
        }
        return writeTextReply(out, outCap, reqMax, utf8);
    }

    // in: fluid_hash:u64 (8 B) -> out: ok:u8 + FluidInfo (56 B) = 57 B
    static int hcFluidInfo(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 57) return HostCallCodec.HC_ERR_TOO_SMALL;
        Arrays.fill(out, 0, 57, (byte) 0);
        long hash = HostCallCodec.getLe64(in, 0);
        Fluid f = Mc264FluidWorldOps.resolveFluid(hash);
        if (f == null || f == Fluids.EMPTY) return 57;

        int blockStateId = 0;
        int blockLight = 0;
        FluidState fs = f instanceof FlowingFluid ff ? ff.getSource() : f.defaultFluidState();
        if (fs != null && !fs.isEmpty()) {
            BlockState bs = fs.createLegacyBlock();
            if (bs != null && !bs.isAir()) {
                int sid = Block.getId(bs);
                if (sid > 0) blockStateId = sid;
                blockLight = Math.clamp(bs.getLightEmission(), 0, 15);
            }
        }
        long bucketHash = Mc264FluidWorldOps.bucketHashFor(f);
        int rarity = 0;
        ResourceKey<Item> bKey = f.getBucket();
        if (bKey != null) {
            Optional<Item> bItem = BuiltInRegistries.ITEM.getOptional(bKey);
            if (bItem.isPresent() && areComponentsBound(bItem.get())) {
                Rarity r = bItem.get().components().get(DataComponents.RARITY);
                if (r != null) rarity = Math.clamp(r.ordinal(), 0, 3);
            }
        }
        long pickupHash = f.getPickupSound().map(Mc264WorldTelemetry::soundHash).orElse(0L);
        boolean isLava = f == Fluids.LAVA;
        int density;
        int viscosity;
        int tempMk;
        int luminosity;
        boolean isGas;
        if (f instanceof Mc264Fluids.MarrowFlowingFluid mf) {
            McntDefs.FluidDef fd = mf.def();
            density = fd.density();
            viscosity = Math.max(0, fd.viscosity());
            tempMk = Math.max(0, fd.tempMk());
            luminosity = Math.clamp(fd.luminosity(), 0, 15);
            isGas = fd.isGas();
        } else if (isLava) {
            density = 3000;
            viscosity = 6000;
            tempMk = 1_300_000;
            luminosity = 15;
            isGas = false;
        } else {
            density = 1000;
            viscosity = 1000;
            tempMk = 300_000;
            luminosity = blockLight;
            isGas = false;
        }
        long emptyHash = bucketHash == 0L ? 0L
            : soundHash(isLava ? SoundEvents.BUCKET_EMPTY_LAVA : SoundEvents.BUCKET_EMPTY);
        long vaporizeHash = isLava ? 0L : soundHash(SoundEvents.FIRE_EXTINGUISH);

        out[0] = 1;
        HostCallCodec.putLe32(out, 1, blockStateId);
        HostCallCodec.putLe32(out, 5, density);
        HostCallCodec.putLe32(out, 9, viscosity);
        HostCallCodec.putLe32(out, 13, tempMk);
        HostCallCodec.putLe64(out, 17, bucketHash);
        HostCallCodec.putLe64(out, 25, pickupHash);
        HostCallCodec.putLe64(out, 33, emptyHash);
        HostCallCodec.putLe64(out, 41, vaporizeHash);
        out[49] = (byte) luminosity;
        out[50] = (byte) (isGas ? 1 : 0);
        out[51] = (byte) rarity;
        return 57;
    }
}