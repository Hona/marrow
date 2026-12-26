package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntFunction;
import net.minecraft.advancements.predicates.ItemPredicate;
import net.minecraft.advancements.triggers.SimpleCriterionTrigger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.dispenser.BlockSource;
import net.minecraft.core.dispenser.DispenseBehavior;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.DropperBlock;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

/**
 * Dedicated-server-safe handler for live {@link AttributeInstance} modifiers (with mod-scoped
 * transient cleanup), retained per-entity wearable gameplay traits (zero-alloc fast path),
 * non-player {@link LivingEntity} equipment writes, custom {@code MCRT} {@link SimpleCriterionTrigger}
 * registration/firing, and {@link DispenserBlock} {@code .Dispense} extended-hook interception.
 */
public final class Mc264Attributes {
    private static EquipmentSlot slotForCode(int code) {
        return switch (code) {
            case 0 -> EquipmentSlot.MAINHAND;
            case 1 -> EquipmentSlot.OFFHAND;
            case 2 -> EquipmentSlot.FEET;
            case 3 -> EquipmentSlot.LEGS;
            case 4 -> EquipmentSlot.CHEST;
            case 5 -> EquipmentSlot.HEAD;
            case 6 -> EquipmentSlot.BODY;
            case 7 -> EquipmentSlot.SADDLE;
            default -> null;
        };
    }

    private record ModKey(int entityId, long attrHash, Identifier modId) {}
    private record TraitContrib(int mask, int fortune, int looting) {}
    record MergedTraits(int mask, int fortune, int looting) {}

    private static final class EntityTraitState {
        final HashMap<Integer, TraitContrib> byMod = new HashMap<>();
        volatile MergedTraits merged = new MergedTraits(0, 0, 0);

        void rebuild() {
            int m = 0;
            int f = 0;
            int l = 0;
            for (TraitContrib c : byMod.values()) {
                m |= c.mask;
                f += c.fortune;
                l += c.looting;
            }
            this.merged = new MergedTraits(m, clampBonus(f), clampBonus(l));
        }

        private static int clampBonus(int v) {
            return Math.max(-255, Math.min(255, v));
        }
    }

    /** Custom advancement trigger registered from {@code MCNT} {@code MCRT} entries. */
    public static final class MarrowCriterionTrigger extends SimpleCriterionTrigger<MarrowCriterionTrigger.Instance> {
        /** Trigger JSON instance supporting optional {@code player}, {@code item}, and {@code slot}/{@code tag}. */
        public record Instance(
            Optional<Holder<LootItemCondition>> player,
            Optional<ItemPredicate> item,
            Optional<String> slot,
            Optional<String> tag
        ) implements SimpleCriterionTrigger.SimpleInstance {
            public static final Codec<Instance> CODEC = RecordCodecBuilder.create(inst -> inst.group(
                LootItemCondition.CODEC.optionalFieldOf("player").forGetter(Instance::player),
                ItemPredicate.CODEC.optionalFieldOf("item").forGetter(Instance::item),
                Codec.STRING.optionalFieldOf("slot").forGetter(Instance::slot),
                Codec.STRING.optionalFieldOf("tag").forGetter(Instance::tag)
            ).apply(inst, Instance::new));

            boolean matches(ItemStack stack, String actualTag) {
                if (item.isPresent() && !item.get().test(stack)) {
                    return false;
                }
                if (slot.isPresent() && !slot.get().equals(actualTag)) {
                    return false;
                }
                if (tag.isPresent() && !tag.get().equals(actualTag)) {
                    return false;
                }
                return true;
            }
        }

        @Override
        public Codec<Instance> codec() {
            return Instance.CODEC;
        }

        void fire(ServerPlayer player, ItemStack stack, String tag) {
            this.trigger(player, inst -> inst.matches(stack, tag));
        }
    }

    private static final class DispenseResult {
        boolean set;
        ItemStack stack = ItemStack.EMPTY;
    }

    private static final ConcurrentHashMap<Integer, EntityTraitState> TRAITS = new ConcurrentHashMap<>();
    private static volatile int activeTraitCount;
    private static volatile int activePhaseCount;
    private static final ConcurrentHashMap<Long, MarrowCriterionTrigger> TRIGGERS = new ConcurrentHashMap<>();
    private static final ThreadLocal<DispenseResult> ACTIVE_DISPENSE = new ThreadLocal<>();
    private static volatile Mc264Adapter boundAdapter;

    private final HostCoreRuntime runtime;
    private final IntFunction<Entity> clientEntityLookup;
    private final Map<Integer, Set<ModKey>> transientBySlot = new HashMap<>();
    private volatile Map<Long, Holder<Attribute>> attrCache = Map.of();
    private volatile int cachedAttrRegSize = -1;

    Mc264Attributes(HostCoreRuntime runtime, IntFunction<Entity> clientEntityLookup) {
        this.runtime = runtime;
        this.clientEntityLookup = clientEntityLookup;
    }

    static void bind(Mc264Adapter adapter) {
        boundAdapter = adapter;
    }

    void reset() {
        transientBySlot.clear();
        TRAITS.clear();
        activeTraitCount = 0;
        activePhaseCount = 0;
        Mc264EntityTraits.resetServer();
        Mc264EntityControl.resetServer();
        Mc264ExplosionAnimalOps.resetPanics();
    }

    static int traitMaskOfId(int entityId) {
        if (activeTraitCount == 0) return 0;
        EntityTraitState st = TRAITS.get(Integer.valueOf(entityId));
        return st != null ? st.merged.mask : 0;
    }

    static int activeTraitCount() {
        return activeTraitCount;
    }

    static int activePhaseCount() {
        return activePhaseCount;
    }

    private static void recountTraits() {
        activeTraitCount = TRAITS.size();
        int p = 0;
        for (EntityTraitState st : TRAITS.values()) {
            if ((st.merged.mask & WearablesCodec.TRAIT_PHASE_WALLS) != 0) p++;
        }
        activePhaseCount = p;
    }

    /** Registers loaded {@code MCRT} custom advancement triggers into {@code BuiltInRegistries.TRIGGER_TYPES}. */
    int registerCriterionTriggers(McntDefs.CriterionTriggerDef[] defs) {
        if (defs == null || defs.length == 0) {
            return 0;
        }
        int count = 0;
        for (McntDefs.CriterionTriggerDef td : defs) {
            Identifier parsed = Identifier.tryParse(td.id());
            if (parsed == null) {
                runtime.diagnostics().warn("MCNT_TRIGGER_ID", "Skipping invalid criterion trigger ID: " + td.id());
                continue;
            }
            if (BuiltInRegistries.TRIGGER_TYPES.containsKey(parsed)) {
                var existing = BuiltInRegistries.TRIGGER_TYPES.getValue(parsed);
                if (existing instanceof MarrowCriterionTrigger mct) {
                    TRIGGERS.put(Long.valueOf(td.idHash()), mct);
                }
                continue;
            }
            MarrowCriterionTrigger trig = new MarrowCriterionTrigger();
            Registry.register(BuiltInRegistries.TRIGGER_TYPES, parsed, trig);
            TRIGGERS.put(Long.valueOf(td.idHash()), trig);
            count++;
        }
        return count;
    }

    private Holder<Attribute> resolveAttribute(long attrHash) {
        int sz = BuiltInRegistries.ATTRIBUTE.size();
        Map<Long, Holder<Attribute>> cache = this.attrCache;
        if (sz != cachedAttrRegSize) {
            Map<Long, Holder<Attribute>> next = new HashMap<>(sz * 2);
            for (Identifier key : BuiltInRegistries.ATTRIBUTE.keySet()) {
                Optional<Holder.Reference<Attribute>> ref = BuiltInRegistries.ATTRIBUTE.get(key);
                if (ref.isPresent()) {
                    next.put(Long.valueOf(Xxh64.hash(key.toString())), ref.get());
                }
            }
            cache = next;
            this.attrCache = next;
            this.cachedAttrRegSize = sz;
        }
        return cache.get(Long.valueOf(attrHash));
    }

    int handleSyncCall(MinecraftServer srv, Mc264Adapter adapter, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (op == WearablesCodec.SYNC_OP_ATTR_VALUE) {
            return opAttrValue(srv, adapter, in, inLen, out, outCap);
        }
        if (op == WearablesCodec.SYNC_OP_ATTR_BASE_VALUE) {
            return opAttrBaseValue(srv, adapter, in, inLen, out, outCap);
        }
        if (op == WearablesCodec.SYNC_OP_ENTITY_EQUIP_MASK) {
            return opEntityEquipMask(srv, adapter, in, inLen, out, outCap);
        }
        if (srv == null || !srv.isSameThread()) {
            return -1;
        }
        return switch (op) {
            case WearablesCodec.SYNC_OP_ATTR_MOD_SET -> opAttrModSet(srv, adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_ATTR_MOD_REMOVE -> opAttrModRemove(srv, adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_ENTITY_TRAITS_SET -> opEntityTraitsSet(srv, adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_ENTITY_TRAIT_SCALAR_SET -> opEntityTraitScalarSet(srv, adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_ENTITY_EQUIP_SET -> opEntityEquipSet(srv, adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_TRIGGER_CRITERION -> opTriggerCriterion(srv, adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_ATTRS_CLEAR_SLOT -> {
                if (inLen != 4) yield -1;
                clearSlot(srv, adapter, WearablesCodec.le32(in, 0));
                yield replyBool(out, outCap, true);
            }
            case WearablesCodec.SYNC_OP_DISPENSE_SET_RESULT -> opDispenseSetResult(adapter, in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (outCap < 1) return -1;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private LivingEntity resolveLiving(MinecraftServer srv, Mc264Adapter adapter, long entityBits) {
        if (entityBits == 0L) return null;
        if (srv != null && srv.isSameThread()) {
            Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
            return e instanceof LivingEntity le ? le : null;
        }
        if (clientEntityLookup != null) {
            Entity e = clientEntityLookup.apply((int) entityBits);
            return e instanceof LivingEntity le ? le : null;
        }
        return null;
    }

    private int opAttrValue(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16 || outCap < 9) return -1;
        out[0] = 0;
        WearablesCodec.putLe64(out, 1, 0L);
        long entityBits = WearablesCodec.le64(in, 0);
        long attrHash = WearablesCodec.le64(in, 8);
        LivingEntity le = resolveLiving(srv, adapter, entityBits);
        Holder<Attribute> attr = resolveAttribute(attrHash);
        if (le == null || attr == null) return 9;
        AttributeInstance inst = le.getAttribute(attr);
        if (inst == null) return 9;
        double val = inst.getValue();
        if (!Double.isFinite(val)) return 9;
        out[0] = 1;
        WearablesCodec.putLe64(out, 1, Double.doubleToRawLongBits(val));
        return 9;
    }

    private int opAttrBaseValue(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16 || outCap < 9) return -1;
        out[0] = 0;
        WearablesCodec.putLe64(out, 1, 0L);
        long entityBits = WearablesCodec.le64(in, 0);
        long attrHash = WearablesCodec.le64(in, 8);
        if (entityBits == 0L || attrHash == 0L) return 9;
        LivingEntity le = resolveLiving(srv, adapter, entityBits);
        return encodeAttrBaseValue(le, resolveAttribute(attrHash), out, outCap);
    }

    /**
     * Encodes a 9-byte {@code Option<f64>} reply containing the unmodified base value of
     * {@code attr} on {@code e} without instantiating a missing {@link AttributeInstance} or
     * throwing {@link IllegalArgumentException}. Returns {@code out[0] = 0} for null, removed,
     * or non-living entities, absent/unregistered attributes, or non-finite values.
     */
    static int encodeAttrBaseValue(Entity e, Holder<Attribute> attr, byte[] out, int outCap) {
        if (outCap < 9) return -1;
        out[0] = 0;
        WearablesCodec.putLe64(out, 1, 0L);
        if (!(e instanceof LivingEntity le) || le.isRemoved() || attr == null) return 9;
        AttributeMap map = le.getAttributes();
        if (map == null || !map.hasAttribute(attr)) return 9;
        double val = map.getBaseValue(attr);
        if (!Double.isFinite(val)) return 9;
        out[0] = 1;
        WearablesCodec.putLe64(out, 1, Double.doubleToRawLongBits(val));
        return 9;
    }

    private int opAttrModSet(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 32) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        long attrHash = WearablesCodec.le64(in, 12);
        double amount = Double.longBitsToDouble(WearablesCodec.le64(in, 20));
        int opCode = in[28] & 0xFF;
        int permByte = in[29] & 0xFF;
        int idLen = WearablesCodec.le16u(in, 30);
        if (!Double.isFinite(amount) || opCode > WearablesCodec.ATTR_OP_MAX || permByte > 1
            || idLen <= 0 || idLen > WearablesCodec.MAX_ID_BYTES || inLen != 32 + idLen) {
            return replyBool(out, outCap, false);
        }
        Identifier modId = Identifier.tryParse(new String(in, 32, idLen, StandardCharsets.UTF_8));
        if (modId == null) return replyBool(out, outCap, false);
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof LivingEntity le)) return replyBool(out, outCap, false);
        Holder<Attribute> attr = resolveAttribute(attrHash);
        if (attr == null) return replyBool(out, outCap, false);
        AttributeInstance inst = le.getAttribute(attr);
        if (inst == null) return replyBool(out, outCap, false);
        AttributeModifier.Operation op = switch (opCode) {
            case WearablesCodec.ATTR_OP_ADD_MULTIPLIED_BASE -> AttributeModifier.Operation.ADD_MULTIPLIED_BASE;
            case WearablesCodec.ATTR_OP_ADD_MULTIPLIED_TOTAL -> AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL;
            default -> AttributeModifier.Operation.ADD_VALUE;
        };
        AttributeModifier modifier = new AttributeModifier(modId, amount, op);
        if (permByte == 1) {
            inst.addOrReplacePermanentModifier(modifier);
            Set<ModKey> tracked = transientBySlot.get(Integer.valueOf(modSlot));
            if (tracked != null) tracked.remove(new ModKey(le.getId(), attrHash, modId));
        } else {
            Set<ModKey> tracked = transientBySlot.computeIfAbsent(Integer.valueOf(modSlot), k -> new java.util.HashSet<>());
            ModKey mk = new ModKey(le.getId(), attrHash, modId);
            if (!tracked.contains(mk) && tracked.size() >= WearablesCodec.MAX_MODIFIERS_PER_SLOT) {
                return replyBool(out, outCap, false);
            }
            inst.addOrUpdateTransientModifier(modifier);
            tracked.add(mk);
        }
        return replyBool(out, outCap, true);
    }

    private int opAttrModRemove(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 22) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        long attrHash = WearablesCodec.le64(in, 12);
        int idLen = WearablesCodec.le16u(in, 20);
        if (idLen <= 0 || idLen > WearablesCodec.MAX_ID_BYTES || inLen != 22 + idLen) {
            return replyBool(out, outCap, false);
        }
        Identifier modId = Identifier.tryParse(new String(in, 22, idLen, StandardCharsets.UTF_8));
        if (modId == null) return replyBool(out, outCap, false);
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof LivingEntity le)) return replyBool(out, outCap, false);
        Set<ModKey> tracked = transientBySlot.get(Integer.valueOf(modSlot));
        if (tracked != null) tracked.remove(new ModKey(le.getId(), attrHash, modId));
        Holder<Attribute> attr = resolveAttribute(attrHash);
        if (attr == null) return replyBool(out, outCap, false);
        AttributeInstance inst = le.getAttribute(attr);
        if (inst == null) return replyBool(out, outCap, false);
        return replyBool(out, outCap, inst.removeModifier(modId));
    }

    static boolean setTraitsForTest(int modSlot, int entityId, int setMask, int clearMask, int fortune, int looting) {
        if ((setMask & ~WearablesCodec.TRAIT_MASK) != 0 || (clearMask & ~WearablesCodec.TRAIT_MASK) != 0) {
            return false;
        }
        Integer eKey = Integer.valueOf(entityId);
        if (!TRAITS.containsKey(eKey) && TRAITS.size() >= WearablesCodec.MAX_TRACKED_ENTITIES) {
            return false;
        }
        EntityTraitState st = TRAITS.computeIfAbsent(eKey, k -> new EntityTraitState());
        synchronized (st) {
            Integer mKey = Integer.valueOf(modSlot);
            TraitContrib prev = st.byMod.get(mKey);
            int curMask = prev != null ? prev.mask : 0;
            int nextMask = (curMask & ~clearMask) | setMask;
            if (nextMask == 0 && fortune == 0 && looting == 0) {
                st.byMod.remove(mKey);
            } else {
                st.byMod.put(mKey, new TraitContrib(nextMask, fortune, looting));
            }
            st.rebuild();
            if (st.byMod.isEmpty()) {
                TRAITS.remove(eKey, st);
            }
        }
        recountTraits();
        return true;
    }

    static void clearAllTraitsForTest() {
        TRAITS.clear();
        activeTraitCount = 0;
        activePhaseCount = 0;
    }

    private int opEntityTraitsSet(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 24) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        int setMask = WearablesCodec.le32(in, 12);
        int clearMask = WearablesCodec.le32(in, 16);
        int fortune = WearablesCodec.le16s(in, 20);
        int looting = WearablesCodec.le16s(in, 22);
        if (entityBits == 0L) return replyBool(out, outCap, false);
        int eid = (int) entityBits;
        boolean ok = setTraitsForTest(modSlot, eid, setMask, clearMask, fortune, looting);
        if (ok) {
            Mc264EntityTraits.syncEntityToTrackers(srv, adapter, eid);
        }
        return replyBool(out, outCap, ok);
    }

    private int opEntityTraitScalarSet(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 20) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        int stat = WearablesCodec.le16u(in, 12);
        int pad = WearablesCodec.le16u(in, 14);
        float value = Float.intBitsToFloat(WearablesCodec.le32(in, 16));
        if (entityBits == 0L || pad != 0) return replyBool(out, outCap, false);
        int eid = (int) entityBits;
        boolean ok = Mc264EntityTraits.setScalar(modSlot, eid, stat, value);
        if (ok) {
            Mc264EntityTraits.syncEntityToTrackers(srv, adapter, eid);
        }
        return replyBool(out, outCap, ok);
    }

    private int opEntityEquipMask(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8 || outCap < 2) return -1;
        out[0] = 0;
        out[1] = 0;
        LivingEntity le = resolveLiving(srv, adapter, WearablesCodec.le64(in, 0));
        if (le == null) return 2;
        int mask = 0;
        for (int i = 0; i < WearablesCodec.EQUIP_SLOT_COUNT; i++) {
            EquipmentSlot es = slotForCode(i);
            if (es != null && le.canUseSlot(es)) {
                mask |= (1 << i);
            }
        }
        out[0] = 1;
        out[1] = (byte) mask;
        return 2;
    }

    private int opEntityEquipSet(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 28) return -1;
        long entityBits = WearablesCodec.le64(in, 0);
        int slotCode = in[8] & 0xFF;
        int count = WearablesCodec.le32(in, 12);
        long itemHash = WearablesCodec.le64(in, 16);
        int metaId = WearablesCodec.le32(in, 24);
        EquipmentSlot slot = slotForCode(slotCode);
        if (slot == null || count < 0 || count > 99) {
            return replyBool(out, outCap, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof LivingEntity le)) return replyBool(out, outCap, false);
        if (count == 0 || itemHash == 0L) {
            le.setItemSlot(slot, ItemStack.EMPTY);
            return replyBool(out, outCap, true);
        }
        if (!le.canUseSlot(slot)) {
            return replyBool(out, outCap, false);
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) return replyBool(out, outCap, false);
        ItemStack stack = adapter.buildItemStack(item, itemHash, count, metaId, "EQUIP_SET_META");
        if (stack == null) return replyBool(out, outCap, false);
        le.setItemSlot(slot, stack);
        return replyBool(out, outCap, true);
    }

    private int opTriggerCriterion(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 26) return -1;
        int playerId = WearablesCodec.le32(in, 0);
        long trigHash = WearablesCodec.le64(in, 4);
        long itemHash = WearablesCodec.le64(in, 12);
        int metaId = WearablesCodec.le32(in, 20);
        int tagLen = WearablesCodec.le16u(in, 24);
        if (tagLen > WearablesCodec.MAX_TAG_BYTES || inLen != 26 + tagLen) {
            return replyBool(out, outCap, false);
        }
        MarrowCriterionTrigger trig = TRIGGERS.get(Long.valueOf(trigHash));
        if (trig == null) return replyBool(out, outCap, false);
        Entity e = adapter.resolveTargetEntity(srv, Mc264Adapter.liveEntityId(playerId), playerId);
        if (!(e instanceof ServerPlayer sp)) return replyBool(out, outCap, false);
        ItemStack stack = ItemStack.EMPTY;
        if (itemHash != 0L) {
            Item item = adapter.resolveItemByHash(itemHash);
            if (item != null && item != Items.AIR) {
                ItemStack built = adapter.buildItemStack(item, itemHash, 1, metaId, "CRITERION_META");
                stack = built != null ? built : new ItemStack(item);
            }
        }
        String tag = tagLen == 0 ? "" : new String(in, 26, tagLen, StandardCharsets.UTF_8);
        trig.fire(sp, stack, tag);
        return replyBool(out, outCap, true);
    }

    private int opDispenseSetResult(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16) return -1;
        DispenseResult cur = ACTIVE_DISPENSE.get();
        if (cur == null) return replyBool(out, outCap, false);
        long itemHash = WearablesCodec.le64(in, 0);
        int metaId = WearablesCodec.le32(in, 8);
        int count = WearablesCodec.le32(in, 12);
        if (count < 0 || count > 99) return replyBool(out, outCap, false);
        if (count == 0 || itemHash == 0L) {
            cur.stack = ItemStack.EMPTY;
            cur.set = true;
            return replyBool(out, outCap, true);
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) return replyBool(out, outCap, false);
        ItemStack built = adapter.buildItemStack(item, itemHash, count, metaId, "DISPENSE_RESULT_META");
        if (built == null) return replyBool(out, outCap, false);
        cur.stack = built;
        cur.set = true;
        return replyBool(out, outCap, true);
    }

    void clearSlot(MinecraftServer srv, Mc264Adapter adapter, int modSlot) {
        Integer mKey = Integer.valueOf(modSlot);
        Set<ModKey> tracked = transientBySlot.remove(mKey);
        if (tracked != null && srv != null && adapter != null) {
            for (ModKey mk : tracked) {
                Entity e = adapter.resolveTargetEntity(srv, Mc264Adapter.liveEntityId(mk.entityId), mk.entityId);
                if (e instanceof LivingEntity le) {
                    Holder<Attribute> attr = resolveAttribute(mk.attrHash);
                    if (attr != null) {
                        AttributeInstance inst = le.getAttribute(attr);
                        if (inst != null) inst.removeModifier(mk.modId);
                    }
                }
            }
        }
        java.util.HashSet<Integer> touched = new java.util.HashSet<>(clearTraitsForSlot(modSlot));
        touched.addAll(Mc264EntityTraits.clearScalarsForSlot(modSlot));
        for (Integer eid : touched) {
            Mc264EntityTraits.syncEntityToTrackers(srv, adapter, eid.intValue());
        }
        Mc264WorldOps.clearDefaultComponentOverridesForSlot(modSlot);
        Mc264EntityControl.clearSlot(srv, adapter, modSlot);
    }

    static java.util.List<Integer> clearTraitsForSlot(int modSlot) {
        if (activeTraitCount == 0) return java.util.List.of();
        Integer mKey = Integer.valueOf(modSlot);
        java.util.ArrayList<Integer> touched = new java.util.ArrayList<>();
        for (Map.Entry<Integer, EntityTraitState> e : TRAITS.entrySet()) {
            EntityTraitState st = e.getValue();
            synchronized (st) {
                if (st.byMod.remove(mKey) != null) {
                    st.rebuild();
                    touched.add(e.getKey());
                    if (st.byMod.isEmpty()) TRAITS.remove(e.getKey(), st);
                }
            }
        }
        recountTraits();
        return touched;
    }

    // -----------------------------------------------------------------------
    // Zero-tax ClassFileHooker callbacks
    // -----------------------------------------------------------------------

    /** Called from {@code ServerLevel$EntityCallbacks.onTrackingEnd} to evict removed entities. */
    public static void onServerEntityTrackingEnd(Entity entity) {
        if (entity == null) return;
        int eid = entity.getId();
        if (activeTraitCount != 0 && TRAITS.remove(Integer.valueOf(eid)) != null) {
            recountTraits();
        }
        Mc264EntityTraits.removeEntity(eid);
        Mc264EntityControl.removeEntity(eid);
        Mc264ExplosionAnimalOps.removeEntity(eid);
        Mc264Adapter ad = boundAdapter;
        if (ad != null && ad.attributes() != null && !ad.attributes().transientBySlot.isEmpty()) {
            for (Set<ModKey> set : ad.attributes().transientBySlot.values()) {
                set.removeIf(mk -> mk.entityId == eid);
            }
        }
    }

    private static MergedTraits traitsOf(Entity entity) {
        if (entity == null) return null;
        if (activeTraitCount != 0) {
            EntityTraitState st = TRAITS.get(Integer.valueOf(entity.getId()));
            if (st != null) return st.merged;
        }
        if (Mc264EntityTraits.activeRemoteCount() != 0 && entity.level() != null && entity.level().isClientSide()) {
            int rm = Mc264EntityTraits.remoteTraitMaskOf(entity.getId());
            if (rm != 0) return new MergedTraits(rm, 0, 0);
        }
        return null;
    }

    /** {@code PiglinAi.isWearingSafeArmor} tailFilterReturn. */
    public static boolean filterPiglinSafe(boolean orig, LivingEntity entity) {
        MergedTraits t = traitsOf(entity);
        if (t == null) return orig;
        if ((t.mask & WearablesCodec.TRAIT_DENY_PIGLIN) != 0) return false;
        if ((t.mask & WearablesCodec.TRAIT_PIGLIN_SAFE) != 0) return true;
        return orig;
    }

    /** {@code PowderSnowBlock.canEntityWalkOnPowderSnow} tailFilterReturn. */
    public static boolean filterWalkOnPowderSnow(boolean orig, Entity entity) {
        MergedTraits t = traitsOf(entity);
        if (t == null) return orig;
        if ((t.mask & WearablesCodec.TRAIT_DENY_SNOW) != 0) return false;
        if ((t.mask & WearablesCodec.TRAIT_WALK_ON_SNOW) != 0) return true;
        return orig;
    }

    /** {@code LivingEntity.canFreeze} tailFilterReturn. */
    public static boolean filterCanFreeze(boolean orig, LivingEntity entity) {
        MergedTraits t = traitsOf(entity);
        if (t == null) return orig;
        if ((t.mask & WearablesCodec.TRAIT_FORCE_FREEZE) != 0) return true;
        if ((t.mask & WearablesCodec.TRAIT_NO_FREEZE) != 0) return false;
        return orig;
    }

    /** {@code LivingEntity.canGlide} tailFilterReturn. */
    public static boolean filterCanGlide(boolean orig, LivingEntity entity) {
        if (orig || (activeTraitCount == 0 && Mc264EntityTraits.activeRemoteCount() == 0) || entity == null) return orig;
        MergedTraits t = traitsOf(entity);
        if (t == null || (t.mask & WearablesCodec.TRAIT_CAN_GLIDE) == 0) return false;
        return !entity.onGround() && !entity.isPassenger() && !entity.hasEffect(MobEffects.LEVITATION);
    }

    /** {@code LivingEntity.isLookingAtMe} tailFilterReturn (checks {@code TRAIT_GAZE_DISGUISED} on the viewer). */
    public static boolean filterIsLookingAtMe(boolean orig, LivingEntity viewer) {
        if (!orig || (activeTraitCount == 0 && Mc264EntityTraits.activeRemoteCount() == 0)) return orig;
        MergedTraits t = traitsOf(viewer);
        return t == null || (t.mask & WearablesCodec.TRAIT_GAZE_DISGUISED) == 0;
    }

    /** {@code ApplyBonusCount.run} redirectInvoke on {@code EnchantmentHelper.getItemEnchantmentLevel}. */
    public static int getBonusEnchantmentLevel(Holder<Enchantment> ench, ItemInstance tool, LootContext ctx) {
        int base = EnchantmentHelper.getItemEnchantmentLevel(ench, tool);
        if (activeTraitCount == 0 || ench == null || ctx == null || !ench.is(Enchantments.FORTUNE)) {
            return base;
        }
        MergedTraits t = traitsOf(ctx.getOptional(LootContextParams.THIS_ENTITY));
        return t == null ? base : Math.max(0, base + t.fortune);
    }

    /** {@code EnchantedCountIncreaseFunction.run} redirectInvoke on {@code EnchantmentHelper.getEnchantmentLevel}. */
    private static final ThreadLocal<int[]> TEMP_LOOTING_FLOOR = ThreadLocal.withInitial(() -> new int[1]);

    static int pushTempLootingFloor(int level) {
        int[] box = TEMP_LOOTING_FLOOR.get();
        int prev = box[0];
        box[0] = Math.max(prev, level);
        return prev;
    }

    static void restoreTempLootingFloor(int prev) {
        TEMP_LOOTING_FLOOR.get()[0] = prev;
    }

    public static int getLootingEnchantmentLevel(Holder<Enchantment> ench, LivingEntity attacker) {
        int base = EnchantmentHelper.getEnchantmentLevel(ench, attacker);
        if (ench == null || !ench.is(Enchantments.LOOTING)) {
            return base;
        }
        int floor = TEMP_LOOTING_FLOOR.get()[0];
        if (floor > base) base = floor;
        if (activeTraitCount == 0) {
            return base;
        }
        MergedTraits t = traitsOf(attacker);
        return t == null ? base : Math.max(0, base + t.looting);
    }

    /** {@code DispenserBlock.dispenseFrom} redirectInvoke on {@code DispenseBehavior.dispense}. */
    public static ItemStack onDispense(
        Iterable<DispenseBehavior> behaviors,
        BlockSource source,
        ItemStack stack,
        int slot
    ) {
        Mc264Adapter ad = boundAdapter;
        if (ad == null || source == null || stack == null || stack.isEmpty() || !ad.runtimeInstance().hasActiveExtHooks()) {
            return DispenseBehavior.dispense(behaviors, source, stack);
        }
        ServerLevel level = source.level();
        BlockPos pos = source.pos();
        Direction facing = source.state().hasProperty(DispenserBlock.FACING)
            ? source.state().getValue(DispenserBlock.FACING)
            : Direction.NORTH;
        Identifier itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        long itemHash = itemId != null ? Xxh64.hash(itemId.toString()) : 0L;
        int metaId = ad.internItemStackMeta(stack);
        boolean isDropper = source.state().getBlock() instanceof DropperBlock;
        DispenseResult prev = ACTIVE_DISPENSE.get();
        DispenseResult cur = new DispenseResult();
        ACTIVE_DISPENSE.set(cur);
        int rc;
        try {
            rc = ad.runtimeInstance().dispatchDispense(
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                facing.get3DDataValue(),
                slot,
                itemHash,
                metaId,
                stack.getCount(),
                isDropper ? HostCoreRuntime.DISPENSE_FLAG_DROPPER : 0
            );
        } finally {
            if (prev != null) ACTIVE_DISPENSE.set(prev); else ACTIVE_DISPENSE.remove();
        }
        if ((rc & HostAbi.OUT_CANCEL_EVENT) != 0 || cur.set) {
            return cur.set ? cur.stack : stack;
        }
        return DispenseBehavior.dispense(behaviors, source, stack);
    }
}