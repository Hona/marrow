package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.CombatRules;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe registry, sync-op / command handlers, and bytecode hook targets for
 * {@code MENB} custom projectiles ({@code ARROW}, {@code THROWN_WEAPON}, {@code FUSED_THROWN}),
 * {@code WorldWrite.explode}, {@code entity_set_invulnerable_time}, armor-piercing damage,
 * {@code MITX_FLAG_CAN_SWEEP}, attack-strength queries/resets, explicit {@code startUsingItem},
 * and skeleton {@link MarrowRangedItems.MarrowBowItem} AI compatibility.
 */
public final class Mc264Projectiles {
    record ArrowEntry(int defId, long typeHash, EntityType<MarrowArrowEntity> type, EntityBase base, McntExtDir.ProjectileExtraDef extra) {}
    record FusedEntry(int defId, long typeHash, EntityType<MarrowFusedThrownEntity> type, EntityBase base, McntExtDir.ProjectileExtraDef extra) {}

    private static final ConcurrentHashMap<Integer, ArrowEntry> ARROWS_BY_DEF = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, ArrowEntry> ARROWS_BY_HASH = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, FusedEntry> FUSED_BY_DEF = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, FusedEntry> FUSED_BY_HASH = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, Float> ITEM_ARMOR_PIERCE = new ConcurrentHashMap<>();
    private static volatile int armorPierceItemCount;

    private static final class PendingArmorPierce {
        int victimId;
        float pct = -1.0f;
    }
    private static final ThreadLocal<PendingArmorPierce> PENDING_AP = ThreadLocal.withInitial(PendingArmorPierce::new);

    private Mc264Projectiles() {}

    static void reset() {
        ARROWS_BY_DEF.clear();
        ARROWS_BY_HASH.clear();
        FUSED_BY_DEF.clear();
        FUSED_BY_HASH.clear();
        ITEM_ARMOR_PIERCE.clear();
        armorPierceItemCount = 0;
    }

    static void registerItemArmorPierce(long itemHash, float pct) {
        if (itemHash != 0L && Float.isFinite(pct) && pct > 0.0f) {
            ITEM_ARMOR_PIERCE.put(Long.valueOf(itemHash), Float.valueOf(Math.min(1.0f, pct)));
            armorPierceItemCount = ITEM_ARMOR_PIERCE.size();
        }
    }

    static List<ArrowEntry> sortedArrowEntries() {
        if (ARROWS_BY_DEF.isEmpty()) return List.of();
        ArrayList<Integer> keys = new ArrayList<>(ARROWS_BY_DEF.keySet());
        Collections.sort(keys);
        ArrayList<ArrowEntry> out = new ArrayList<>(keys.size());
        for (Integer k : keys) {
            ArrowEntry e = ARROWS_BY_DEF.get(k);
            if (e != null) out.add(e);
        }
        return out;
    }

    static List<FusedEntry> sortedFusedEntries() {
        if (FUSED_BY_DEF.isEmpty()) return List.of();
        ArrayList<Integer> keys = new ArrayList<>(FUSED_BY_DEF.keySet());
        Collections.sort(keys);
        ArrayList<FusedEntry> out = new ArrayList<>(keys.size());
        for (Integer k : keys) {
            FusedEntry e = FUSED_BY_DEF.get(k);
            if (e != null) out.add(e);
        }
        return out;
    }

    static EntityType<?> register(McntDefs.EntityDef ed, Identifier parsed, HostCoreRuntime runtime) {
        EntityBase base = ed.base;
        long typeHash = Xxh64.hash(parsed.toString());
        McntExtDir.ProjectileExtraDef ex = runtime != null ? runtime.projExtra(typeHash) : null;
        if (ex == null) ex = McntExtDir.ProjectileExtraDef.DEFAULT;
        final McntExtDir.ProjectileExtraDef fex = ex;
        final int defId = ed.defId;
        float width = Float.isFinite(ed.width) && ed.width > 0.0f ? ed.width : 0.5f;
        float height = Float.isFinite(ed.height) && ed.height > 0.0f ? ed.height : 0.5f;
        int range = ed.trackingRange > 0 ? ed.trackingRange : 4;
        int interval = ed.updateInterval > 0 ? ed.updateInterval : 10;
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, parsed);

        if (base.isFusedThrown()) {
            EntityType.Builder<MarrowFusedThrownEntity> b = EntityType.Builder
                .<MarrowFusedThrownEntity>of((t, lvl) -> new MarrowFusedThrownEntity(t, lvl, defId, typeHash, base, fex), MobCategory.MISC)
                .sized(width, height).clientTrackingRange(range).updateInterval(interval);
            applyCommonFlags(b, ed.flags);
            EntityType<MarrowFusedThrownEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, buildNoDfu(b, key));
            FusedEntry entry = new FusedEntry(defId, typeHash, type, base, fex);
            FUSED_BY_DEF.put(Integer.valueOf(defId), entry);
            FUSED_BY_HASH.put(Long.valueOf(typeHash), entry);
            return type;
        }
        EntityType.Builder<MarrowArrowEntity> b = EntityType.Builder
            .<MarrowArrowEntity>of((t, lvl) -> new MarrowArrowEntity(t, lvl, defId, typeHash, base, fex), MobCategory.MISC)
            .sized(width, height).eyeHeight(height * 0.26f).clientTrackingRange(range).updateInterval(interval);
        applyCommonFlags(b, ed.flags);
        EntityType<MarrowArrowEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, buildNoDfu(b, key));
        ArrowEntry entry = new ArrowEntry(defId, typeHash, type, base, fex);
        ARROWS_BY_DEF.put(Integer.valueOf(defId), entry);
        ARROWS_BY_HASH.put(Long.valueOf(typeHash), entry);
        return type;
    }

    private static void applyCommonFlags(EntityType.Builder<?> b, int flags) {
        if ((flags & McntDefs.ENT_FIRE_IMMUNE) != 0) b.fireImmune();
        if ((flags & McntDefs.ENT_SUMMONABLE) == 0) b.noSummon();
        if ((flags & McntDefs.ENT_SAVEABLE) == 0) b.noSave();
    }

    private static <T extends Entity> EntityType<T> buildNoDfu(EntityType.Builder<T> b, ResourceKey<EntityType<?>> key) {
        boolean prev = SharedConstants.CHECK_DATA_FIXER_SCHEMA;
        SharedConstants.CHECK_DATA_FIXER_SCHEMA = false;
        try {
            return b.build(key);
        } finally {
            SharedConstants.CHECK_DATA_FIXER_SCHEMA = prev;
        }
    }

    static MarrowArrowEntity createArrowByTypeHash(
        long typeHash, Level level, double x, double y, double z, ItemStack ammo, ItemStack weapon
    ) {
        ArrowEntry e = ARROWS_BY_HASH.get(Long.valueOf(typeHash));
        if (e == null || level == null) return null;
        return new MarrowArrowEntity(e.type(), x, y, z, level, ammo, weapon, e.defId(), e.typeHash(), e.base(), e.extra());
    }

    static Holder<DamageType> resolveDamageType(MinecraftServer srv, long dtHash) {
        if (srv == null || dtHash == 0L) return null;
        Optional<Registry<DamageType>> regOpt = srv.registryAccess().lookup(Registries.DAMAGE_TYPE);
        if (regOpt.isEmpty()) return null;
        Registry<DamageType> reg = regOpt.get();
        for (var entry : reg.entrySet()) {
            if (Xxh64.hash(entry.getKey().identifier().toString()) == dtHash) {
                return reg.getOrThrow(entry.getKey());
            }
        }
        return null;
    }

    static Vec3 reflectVelocity(Vec3 v, Direction face, float restitution) {
        float r = Float.isFinite(restitution) ? Math.clamp(restitution, 0.0f, 1.0f) : 0.5f;
        double damp = 0.8d;
        return switch (face.getAxis()) {
            case X -> new Vec3(-v.x * r, v.y * damp, v.z * damp);
            case Y -> new Vec3(v.x * damp, -v.y * r, v.z * damp);
            case Z -> new Vec3(v.x * damp, v.y * damp, -v.z * r);
        };
    }

    // -----------------------------------------------------------------------
    // .ProjectileEvent dispatch helpers
    // -----------------------------------------------------------------------

    static HostCoreRuntime.ProjectileEventResult dispatchArrowEvent(
        MarrowArrowEntity proj, ServerLevel sl, int kind, int face, Entity target,
        Vec3 pos, int bx, int by, int bz, int blockStateId, float damage
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !ad.runtime().hasActiveExtHooks()) {
            return new HostCoreRuntime.ProjectileEventResult(false, damage);
        }
        int flags = (proj.isInGroundPublic() ? CombatEntityCodec.PROJ_EV_FLAG_IN_GROUND : 0)
            | (proj.isInWater() ? CombatEntityCodec.PROJ_EV_FLAG_IN_WATER : 0)
            | (proj.isCritArrow() ? CombatEntityCodec.PROJ_EV_FLAG_CRIT : 0)
            | (proj.isReturning() ? CombatEntityCodec.PROJ_EV_FLAG_RETURNING : 0)
            | (proj.isOnFire() ? CombatEntityCodec.PROJ_EV_FLAG_ON_FIRE : 0);
        return dispatchCommon(ad, sl, proj, proj.defId(), proj.typeHash(), kind, face, flags,
            proj.getOwner(), target, proj.getPickupItemStackOrigin(), proj.getWeaponItem(),
            pos, bx, by, bz, blockStateId, damage);
    }

    static HostCoreRuntime.ProjectileEventResult dispatchFusedEvent(
        MarrowFusedThrownEntity proj, ServerLevel sl, int kind, int face, Entity target,
        Vec3 pos, int bx, int by, int bz, int blockStateId, float damage
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !ad.runtime().hasActiveExtHooks()) {
            return new HostCoreRuntime.ProjectileEventResult(false, damage);
        }
        int flags = (proj.onGround() ? CombatEntityCodec.PROJ_EV_FLAG_IN_GROUND : 0)
            | (proj.isInWater() ? CombatEntityCodec.PROJ_EV_FLAG_IN_WATER : 0)
            | (proj.isOnFire() ? CombatEntityCodec.PROJ_EV_FLAG_ON_FIRE : 0);
        return dispatchCommon(ad, sl, proj, proj.defId(), proj.typeHash(), kind, face, flags,
            proj.getOwner(), target, proj.getItem(), null,
            pos, bx, by, bz, blockStateId, damage);
    }

    private static HostCoreRuntime.ProjectileEventResult dispatchCommon(
        Mc264Adapter ad, ServerLevel sl, Entity proj, int defId, long typeHash,
        int kind, int face, int flags, Entity owner, Entity target,
        ItemStack item, ItemStack weapon, Vec3 pos, int bx, int by, int bz, int blockStateId, float damage
    ) {
        long ih = 0L;
        int im = 0;
        if (item != null && !item.isEmpty()) {
            ih = Mc264PortBeOps.itemHashOf(item.getItem());
            if (!item.getComponentsPatch().isEmpty()) {
                int m = ad.internItemStackMeta(item);
                if (m != ComponentInternBridge.META_ID_INVALID) im = m;
            }
        }
        long wh = 0L;
        int wm = 0;
        if (weapon != null && !weapon.isEmpty()) {
            wh = Mc264PortBeOps.itemHashOf(weapon.getItem());
            if (!weapon.getComponentsPatch().isEmpty()) {
                int m = ad.internItemStackMeta(weapon);
                if (m != ComponentInternBridge.META_ID_INVALID) wm = m;
            }
        }
        return ad.runtime().dispatchProjectileEvent(
            kind, face, flags, Mc264Adapter.dimensionId(sl),
            Mc264Adapter.liveEntityId(proj.getId()), damage,
            owner != null ? Mc264Adapter.liveEntityId(owner.getId()) : 0L,
            target != null ? Mc264Adapter.liveEntityId(target.getId()) : 0L,
            typeHash, ih, im, defId,
            pos.x, pos.y, pos.z, bx, by, bz, blockStateId, proj.tickCount,
            wh, wm);
    }

    // -----------------------------------------------------------------------
    // Sync ops (502..505) & queued CMD_PLAYER_OP handlers (28..30)
    // -----------------------------------------------------------------------

    static int syncSpawnProjectileEx(MinecraftServer srv, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != CombatEntityCodec.PROJ_SPAWN_SPEC_BYTES || outCap < 8) return -2;
        PlayerOpsCodec.putLe64(out, 0, 0L);
        if (srv == null || !srv.isSameThread() || ad == null) return 8;
        int defId = PlayerOpsCodec.le32(in, 0);
        int dim = PlayerOpsCodec.le32(in, 4);
        long typeHash = PlayerOpsCodec.le64(in, 8);
        long ownerBits = PlayerOpsCodec.le64(in, 16);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 32));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 40));
        double vx = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 48));
        double vy = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 56));
        double vz = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 64));
        long itemHash = PlayerOpsCodec.le64(in, 72);
        long weaponHash = PlayerOpsCodec.le64(in, 80);
        long dtHash = PlayerOpsCodec.le64(in, 88);
        int metaId = PlayerOpsCodec.le32(in, 96);
        int weaponMetaId = PlayerOpsCodec.le32(in, 100);
        float inaccuracy = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 104));
        float baseDmg = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 108));
        float waterInertia = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 112));
        int pierce = in[116] & 0xFF;
        int pickup = in[117] & 0xFF;
        int loyalty = in[118] & 0xFF;
        int flags = in[119] & 0xFF;
        int fireSecs = PlayerOpsCodec.le16(in, 120);
        int fuseTicks = PlayerOpsCodec.le16(in, 122);
        float armorPierce = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 124));

        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)
            || !Float.isFinite(inaccuracy) || inaccuracy < 0.0f
            || !Float.isFinite(baseDmg) || baseDmg < 0.0f
            || !Float.isFinite(waterInertia) || waterInertia < 0.0f || waterInertia > 1.0f
            || !Float.isFinite(armorPierce) || armorPierce < 0.0f || armorPierce > 1.0f
            || pierce > 127 || pickup > 2 || (flags & ~CombatEntityCodec.PROJ_SPAWN_FLAGS_MASK) != 0) {
            return 8;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) return 8;
        Entity owner = ownerBits != 0L ? ad.resolveTargetEntity(srv, ownerBits, (int) ownerBits) : null;
        ItemStack itemStack = buildOptionalStack(ad, itemHash, metaId, "PROJ_SPAWN_ITEM");
        ItemStack weaponStack = buildOptionalStack(ad, weaponHash, weaponMetaId, "PROJ_SPAWN_WEAPON");

        ArrowEntry ae = typeHash != 0L ? ARROWS_BY_HASH.get(Long.valueOf(typeHash)) : ARROWS_BY_DEF.get(Integer.valueOf(defId));
        if (ae != null) {
            MarrowArrowEntity ent = new MarrowArrowEntity(
                ae.type(), x, y, z, lvl, itemStack, weaponStack, ae.defId(), ae.typeHash(), ae.base(), ae.extra());
            if (owner != null) ent.setOwner(owner);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_USE_DEF_DAMAGE) == 0) ent.setBaseDamage(baseDmg);
            if (waterInertia > 0.0f) ent.setWaterInertia(waterInertia);
            if (dtHash != 0L) ent.setDamageTypeHash(dtHash);
            if (pierce > 0) ent.setPierceLevelSafe((byte) pierce);
            ent.pickup = AbstractArrow.Pickup.byOrdinal(pickup);
            if (loyalty > 0) ent.setLoyaltyLevel(loyalty);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_CRIT) != 0) ent.setCritArrow(true);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_NO_PHYSICS) != 0) ent.setNoPhysics(true);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_NO_GRAVITY) != 0) ent.setNoGravity(true);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_RETURNING) != 0) ent.setReturning(true);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_TICK_HOOK) != 0) ent.setTickHook(true);
            if (fireSecs > 0) ent.igniteForSeconds(fireSecs);
            if (armorPierce > 0.0f) ent.setArmorPiercePct(armorPierce);
            applyVelocity(ent, vx, vy, vz, inaccuracy);
            if (lvl.addFreshEntity(ent)) {
                PlayerOpsCodec.putLe64(out, 0, Mc264Adapter.liveEntityId(ent.getId()));
            }
            return 8;
        }

        FusedEntry fe = typeHash != 0L ? FUSED_BY_HASH.get(Long.valueOf(typeHash)) : FUSED_BY_DEF.get(Integer.valueOf(defId));
        if (fe != null) {
            ItemStack st = itemStack;
            if (st == null || st.isEmpty()) {
                Item defIt = Mc264ThrownItem.resolveItem(fe.base().defaultItemHash);
                st = new ItemStack((defIt != null && defIt != Items.AIR) ? defIt : Items.TNT);
            }
            MarrowFusedThrownEntity ent = new MarrowFusedThrownEntity(
                fe.type(), x, y, z, lvl, st, fe.defId(), fe.typeHash(), fe.base(), fe.extra());
            if (owner != null) ent.setOwner(owner);
            if (fuseTicks > 0) ent.setFuseTicks(fuseTicks);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_NO_GRAVITY) != 0) ent.setNoGravity(true);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_TICK_HOOK) != 0) ent.setTickHook(true);
            if (fireSecs > 0) ent.igniteForSeconds(fireSecs);
            applyVelocity(ent, vx, vy, vz, inaccuracy);
            if (lvl.addFreshEntity(ent)) {
                PlayerOpsCodec.putLe64(out, 0, Mc264Adapter.liveEntityId(ent.getId()));
            }
            return 8;
        }
        return 8;
    }

    private static ItemStack buildOptionalStack(Mc264Adapter ad, long hash, int metaId, String diag) {
        if (hash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) return null;
        Item it = ad.resolveItemByHash(hash);
        if (it == null || it == Items.AIR) return null;
        return ad.buildItemStack(it, hash, 1, metaId, diag);
    }

    private static void applyVelocity(Projectile proj, double vx, double vy, double vz, float inaccuracy) {
        double speed = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (speed > 1e-6d) {
            proj.shoot(vx, vy, vz, (float) Math.min(speed, 16.0d), inaccuracy);
        } else {
            proj.setDeltaMovement(Vec3.ZERO);
        }
    }

    static int syncProjectileSetState(MinecraftServer srv, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != CombatEntityCodec.PROJ_SET_STATE_BYTES || outCap < 1) return -2;
        out[0] = 0;
        if (srv == null || !srv.isSameThread() || ad == null) return 1;
        long eid = PlayerOpsCodec.le64(in, 0);
        int mask = PlayerOpsCodec.le32(in, 8);
        int flags = PlayerOpsCodec.le32(in, 12);
        double vx = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 16));
        double vy = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        double vz = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 32));
        long carryBits = PlayerOpsCodec.le64(in, 40);
        if (eid == 0L || mask == 0 || (mask & ~CombatEntityCodec.PROJ_STATE_MASK) != 0
            || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
            return 1;
        }
        Entity e = ad.resolveTargetEntity(srv, eid, (int) eid);
        if (!(e instanceof Projectile)) return 1;
        if ((mask & CombatEntityCodec.PROJ_STATE_NO_PHYSICS) != 0) {
            boolean on = (flags & CombatEntityCodec.PROJ_STATE_NO_PHYSICS) != 0;
            if (e instanceof AbstractArrow aa) aa.setNoPhysics(on);
            else e.noPhysics = on;
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_NO_GRAVITY) != 0) {
            e.setNoGravity((flags & CombatEntityCodec.PROJ_STATE_NO_GRAVITY) != 0);
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_CRIT) != 0 && e instanceof AbstractArrow aa) {
            aa.setCritArrow((flags & CombatEntityCodec.PROJ_STATE_CRIT) != 0);
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_IN_GROUND) != 0 && e instanceof MarrowArrowEntity ma) {
            ma.setInGroundPublic((flags & CombatEntityCodec.PROJ_STATE_IN_GROUND) != 0);
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_RETURNING) != 0 && e instanceof MarrowArrowEntity ma) {
            ma.setReturning((flags & CombatEntityCodec.PROJ_STATE_RETURNING) != 0);
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_VELOCITY) != 0) {
            e.setDeltaMovement(Math.clamp(vx, -16.0d, 16.0d), Math.clamp(vy, -16.0d, 16.0d), Math.clamp(vz, -16.0d, 16.0d));
            e.needsSync = true;
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_BOUNCE) != 0) {
            if (e instanceof MarrowArrowEntity ma) ma.requestBounce();
            else if (e instanceof MarrowFusedThrownEntity mf) mf.requestBounce();
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_CARRY_ENTITY) != 0) {
            if (carryBits == 0L) {
                e.ejectPassengers();
            } else {
                Entity cargo = ad.resolveTargetEntity(srv, carryBits, (int) carryBits);
                if (cargo != null && cargo != e && cargo.level() == e.level() && !(cargo instanceof ServerPlayer)) {
                    cargo.startRiding(e, true, false);
                }
            }
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_DISCARD) != 0) {
            e.ejectPassengers();
            e.discard();
        }
        out[0] = 1;
        return 1;
    }

    static int syncPlayerAttackStrength(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != 8 || outCap < 4) return -2;
        int pid = PlayerOpsCodec.le32(in, 0);
        float adj = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 4));
        float val = 0.0f;
        if (srv != null && pid != 0 && Float.isFinite(adj)) {
            ServerPlayer sp = findPlayer(srv, pid);
            if (sp != null) {
                val = sp.getAttackStrengthScale(adj);
            }
        }
        PlayerOpsCodec.putLe32(out, 0, Float.floatToRawIntBits(val));
        return 4;
    }

    static int syncPlayerStartUsingItem(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != 8 || outCap < 1) return -2;
        out[0] = 0;
        if (srv == null || !srv.isSameThread()) return 1;
        int pid = PlayerOpsCodec.le32(in, 0);
        int hand = in[4] & 0xFF;
        ServerPlayer sp = findPlayer(srv, pid);
        if (sp == null) return 1;
        if (hand == CombatEntityCodec.USE_HAND_STOP) {
            sp.stopUsingItem();
            out[0] = 1;
        } else if (hand == CombatEntityCodec.USE_HAND_MAIN) {
            sp.startUsingItem(InteractionHand.MAIN_HAND);
            out[0] = 1;
        } else if (hand == CombatEntityCodec.USE_HAND_OFF) {
            sp.startUsingItem(InteractionHand.OFF_HAND);
            out[0] = 1;
        }
        return 1;
    }

    private static ServerPlayer findPlayer(MinecraftServer srv, int mcId) {
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp.getId() == mcId) return sp;
        }
        return null;
    }

    static boolean handleSetInvulnTime(MinecraftServer srv, Mc264Adapter ad, byte[] payload, int off, int len) {
        if (srv == null || ad == null || len != CombatEntityCodec.SET_INVULN_CMD_BYTES) return false;
        long eid = PlayerOpsCodec.le64(payload, off + 8);
        int ticks = Math.clamp(PlayerOpsCodec.le32(payload, off + 16), 0, 6000);
        Entity e = ad.resolveTargetEntity(srv, eid, (int) eid);
        if (e == null) return true;
        applyInvulnTime(e, ticks);
        return true;
    }

    static void applyInvulnTime(Entity e, int ticks) {
        if (e instanceof LivingEntity le) {
            le.damageCooldownTime = ticks;
        } else {
            e.setInvulnerableTime(ticks);
        }
    }

    // -----------------------------------------------------------------------
    // Armor-pierce, sweep, and skeleton bow AI hook callbacks
    // -----------------------------------------------------------------------

    static void stageArmorPierce(int victimId, float pct) {
        PendingArmorPierce p = PENDING_AP.get();
        p.victimId = victimId;
        p.pct = (Float.isFinite(pct) && pct >= 0.0f && pct <= 1.0f) ? pct : -1.0f;
    }

    static void clearArmorPierce(int victimId) {
        PendingArmorPierce p = PENDING_AP.get();
        if (p.victimId == victimId) {
            p.victimId = 0;
            p.pct = -1.0f;
        }
    }

    /** {@code LivingEntity.getDamageAfterArmorAbsorb} redirectInvoke on {@code CombatRules.getDamageAfterAbsorb}. */
    public static float applyArmorPierceAbsorb(
        LivingEntity victim, float amount, DamageSource source, float armor, float toughness
    ) {
        float pct = -1.0f;
        PendingArmorPierce p = PENDING_AP.get();
        if (victim != null && p.victimId == victim.getId() && p.pct >= 0.0f) {
            pct = p.pct;
            p.victimId = 0;
            p.pct = -1.0f;
        } else if (source != null) {
            if (source.getDirectEntity() instanceof MarrowArrowEntity ma && ma.armorPiercePct() > 0.0f) {
                pct = ma.armorPiercePct();
            } else if (armorPierceItemCount != 0) {
                ItemStack w = source.getWeaponItem();
                if (w != null && !w.isEmpty()) {
                    Float f = ITEM_ARMOR_PIERCE.get(Long.valueOf(Mc264PortBeOps.itemHashOf(w.getItem())));
                    if (f != null) pct = f.floatValue();
                }
            }
        }
        if (pct <= 0.0f || amount <= 0.0f) {
            return CombatRules.getDamageAfterAbsorb(victim, amount, source, armor, toughness);
        }
        return splitArmorPierce(victim, amount, source, armor, toughness, Math.min(1.0f, pct));
    }

    static float splitArmorPierce(
        LivingEntity victim, float amount, DamageSource source, float armor, float toughness, float pct
    ) {
        if (pct >= 1.0f) return amount;
        float piercing = amount * pct;
        float normal = amount - piercing;
        return CombatRules.getDamageAfterAbsorb(victim, normal, source, armor, toughness) + piercing;
    }

    /** {@code Player.isSweepAttack} redirectInvoke on {@code ItemStack.is(TagKey)}. */
    public static boolean canItemSweep(ItemStack stack, TagKey<Item> tag) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.is(tag)) return true;
        Item it = stack.getItem();
        if (it instanceof MarrowItem mi) return mi.isCanSweep();
        if (it instanceof MarrowRangedItems.HashedMarrowItem hm) return hm.marrowCanSweep();
        return false;
    }

    /** Redirect for {@code ProjectileUtil.getWeaponHoldingHand} in skeleton bow AI. */
    public static InteractionHand getBowHoldingHand(LivingEntity entity, Item expected) {
        if (expected == Items.BOW && entity != null) {
            if (entity.getMainHandItem().getItem() instanceof BowItem) return InteractionHand.MAIN_HAND;
            if (entity.getOffhandItem().getItem() instanceof BowItem) return InteractionHand.OFF_HAND;
        }
        return ProjectileUtil.getWeaponHoldingHand(entity, expected);
    }

    /** Redirect for {@code ItemStack.is(Object)} in {@code AbstractSkeleton.reassessWeaponGoal}. */
    public static boolean isBowStack(ItemStack stack, Object expected) {
        if (stack == null || stack.isEmpty()) return false;
        if (expected == Items.BOW && stack.getItem() instanceof MarrowRangedItems.MarrowBowItem) return true;
        return expected instanceof Item it && stack.is(it);
    }

    /** {@code AbstractSkeleton.canUseNonMeleeWeapon} tailFilterReturn. */
    public static boolean filterCanUseNonMeleeWeapon(boolean orig, ItemStack stack) {
        return orig || (stack != null && stack.getItem() instanceof MarrowRangedItems.MarrowBowItem);
    }

    /** {@code RangedBowAttackGoal.isHoldingBow} tailFilterReturn. */
    public static boolean filterIsHoldingBow(boolean orig, Monster mob) {
        if (orig || mob == null) return orig;
        return mob.getMainHandItem().getItem() instanceof MarrowRangedItems.MarrowBowItem
            || mob.getOffhandItem().getItem() instanceof MarrowRangedItems.MarrowBowItem;
    }
}
