package com.marrow.hostcore;

/**
 * Pure {@code java.base} unit tests for PR 3 {@link ServerEventCodec} encoders
 * ({@code LivingDeathEvent}, {@code EntityInteractEvent}), {@link PlayerInvSync#encodePlayerExtRecord}
 * {@code fallDistance} field, and {@link HostCoreRuntime#OPEN_SCREEN_FLAG_ITEM_ACTIVATION}.
 */
public final class EntityInspectTest {
    private EntityInspectTest() {}

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("EntityInspectTest failed: " + msg);
        }
    }

    public static void main(String[] args) {
        // 1. LivingDeathEvent (88 B)
        byte[] ld = new byte[ServerEventCodec.LIVING_DEATH_EVENT_BYTES];
        check(ServerEventCodec.encodeLivingDeathEvent(
            ld, 0, 0, 0, 0, 0, 0, 0, 1L, 0L, 0L, 0L, 0L, 0, 0, 0) == 0, "ld reject kind 0");
        check(ServerEventCodec.encodeLivingDeathEvent(
            ld, 0, 4, 0, 0, 0, 0, 0, 1L, 0L, 0L, 0L, 0L, 0, 0, 0) == 0, "ld reject kind 4");
        check(ServerEventCodec.encodeLivingDeathEvent(
            new byte[87], 0, 1, 0, 0, 0, 0, 0, 1L, 0L, 0L, 0L, 0L, 0, 0, 0) == 0, "ld reject short");
        int ln = ServerEventCodec.encodeLivingDeathEvent(
            ld, 0,
            ServerEventCodec.LIVING_DEATH_EV_TOTEM_CHECK,
            0xFFFF,
            -1, 1, 42, 41,
            0x1_0000_002AL, 0x1_0000_0009L, 0x1_0000_000AL,
            0x1122_3344_5566_7788L, 0x8877_6655_4433_2211L,
            1.5, Double.NaN, -64.25
        );
        check(ln == 88, "ld len 88");
        check((ld[0] & 0xFF) == ServerEventCodec.LIVING_DEATH_EV_TOTEM_CHECK, "ld kind");
        check(PlayerOpsCodec.le32(ld, 4) == ServerEventCodec.LIVING_DEATH_FLAG_MASK, "ld flags masked");
        check(PlayerOpsCodec.le32(ld, 8) == -1 && PlayerOpsCodec.le32(ld, 12) == 1, "ld dims");
        check(PlayerOpsCodec.le32(ld, 16) == 42 && PlayerOpsCodec.le32(ld, 20) == 41, "ld pids");
        check(PlayerOpsCodec.le64(ld, 24) == 0x1_0000_002AL, "ld entityId");
        check(PlayerOpsCodec.le64(ld, 48) == 0x1122_3344_5566_7788L, "ld dtHash");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(ld, 64)) == 1.5, "ld x");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(ld, 72)) == 0.0, "ld NaN y");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(ld, 80)) == -64.25, "ld z");

        // 2. EntityInteractEvent (72 B)
        byte[] ei = new byte[ServerEventCodec.ENTITY_INTERACT_EVENT_BYTES];
        check(ServerEventCodec.encodeEntityInteractEvent(
            ei, 0, 0, 0, 0, 0, 1, 2L, 3L, 4L, 0, 1, 0, 0, 0) == 0, "ei reject kind 0");
        check(ServerEventCodec.encodeEntityInteractEvent(
            ei, 0, 3, 0, 0, 0, 1, 2L, 3L, 4L, 0, 1, 0, 0, 0) == 0, "ei reject kind 3");
        int en = ServerEventCodec.encodeEntityInteractEvent(
            ei, 0,
            ServerEventCodec.ENTITY_INTERACT_EV_ITEM_LIVING,
            1, 0xFF, 0, 7,
            0x1_0000_0033L, 0xAAAAL, 0xBBBBL, 12, 3,
            0.25, 0.5, Double.NEGATIVE_INFINITY
        );
        check(en == 72, "ei len 72");
        check((ei[0] & 0xFF) == 2 && (ei[1] & 0xFF) == 1, "ei kind/hand");
        check(PlayerOpsCodec.le32(ei, 4) == ServerEventCodec.ENTITY_INTERACT_FLAG_MASK, "ei flags masked");
        check(PlayerOpsCodec.le64(ei, 16) == 0x1_0000_0033L, "ei target");
        check(PlayerOpsCodec.le32(ei, 40) == 12 && PlayerOpsCodec.le32(ei, 44) == 3, "ei meta/count");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(ei, 64)) == 0.0, "ei -Inf z");

        // 3. PlayerInvSync fallDistance at +20 (24 B preserved)
        byte[] ext = new byte[PlayerInvSync.PLAYER_EXT_RECORD_BYTES];
        check(PlayerInvSync.encodePlayerExtRecord(ext, 0, 0x1_0000_0001L, 1.0f, 1.62f, 2, 3, 12.75f) == 24, "ext len");
        check(Float.intBitsToFloat(PlayerOpsCodec.le32(ext, 20)) == 12.75f, "ext fallDistance");
        check(PlayerInvSync.encodePlayerExtRecord(ext, 0, 0x1_0000_0001L, 0f, 1.62f, 0, 0, Float.NaN) == 24, "ext NaN");
        check(Float.intBitsToFloat(PlayerOpsCodec.le32(ext, 20)) == 0.0f, "ext NaN sanitized");
        check(PlayerInvSync.encodePlayerExtRecord(ext, 0, 0x1_0000_0001L, 0f, 1.62f, 0, 0, -5.0f) == 24, "ext neg");
        check(Float.intBitsToFloat(PlayerOpsCodec.le32(ext, 20)) == 0.0f, "ext neg sanitized");

        // 4. OPEN_SCREEN_FLAG_ITEM_ACTIVATION isolation
        int ia = HostCoreRuntime.OPEN_SCREEN_FLAG_ITEM_ACTIVATION;
        check(ia == (1 << 5), "ia bit 5");
        check(HostCoreRuntime.isItemActivationCommand(ia), "ia valid");
        check(!HostCoreRuntime.isItemActivationCommand(ia | HostCoreRuntime.OPEN_SCREEN_FLAG_OPEN), "ia rejects open");
        check(!HostCoreRuntime.isItemActivationCommand(ia | HostCoreRuntime.OPEN_SCREEN_FLAG_TEXT), "ia rejects text");
        check(!HostCoreRuntime.isScreenTextCommand(ia | HostCoreRuntime.OPEN_SCREEN_FLAG_TEXT), "text rejects ia");
        check(!HostCoreRuntime.closesContainerScreen(ia | HostCoreRuntime.OPEN_SCREEN_FLAG_CLOSE_CONTAINER), "close rejects ia");
        check(HostCoreRuntime.pressedScreenButtons(ia | HostCoreRuntime.OPEN_SCREEN_FLAG_RESPAWN) == 0, "press rejects ia");

        // 5. Mailbox size bounds
        check(ServerEventCodec.LIVING_DEATH_EVENT_BYTES <= ServerEventCodec.MSE1_MAX_PAYLOAD_BYTES, "ld fits MSE1");
        check(ServerEventCodec.ENTITY_INTERACT_EVENT_BYTES <= ServerEventCodec.MSE1_MAX_PAYLOAD_BYTES, "ei fits MSE1");

        // 6. BeehiveInfo (4 B), AngerInfo (16 B), BeeInfo (28 B), and nav/anger helpers
        byte[] bh = new byte[ServerEventCodec.BEEHIVE_INFO_BYTES];
        check(ServerEventCodec.encodeBeehiveInfo(new byte[3], 0, 1, 2, true) == 0, "bh reject short");
        check(ServerEventCodec.encodeBeehiveInfo(bh, 0, 300, -2, true) == 4, "bh len 4");
        check((bh[0] & 0xFF) == 255 && (bh[1] & 0xFF) == 0 && bh[2] == ServerEventCodec.BEEHIVE_FLAG_SEDATED && bh[3] == 0,
            "bh clamped & sedated");

        byte[] ai = new byte[ServerEventCodec.ANGER_INFO_BYTES];
        check(ServerEventCodec.encodeAngerInfo(new byte[15], 0, true, 10, 1L) == 0, "ai reject short");
        check(ServerEventCodec.encodeAngerInfo(ai, 0, true, 450, 0x1_0000_0007L) == 16, "ai len 16");
        check(PlayerOpsCodec.le32(ai, 0) == ServerEventCodec.ANGER_FLAG_IS_ANGRY, "ai angry flag");
        check(PlayerOpsCodec.le32(ai, 4) == 450, "ai remaining");
        check(PlayerOpsCodec.le64(ai, 8) == 0x1_0000_0007L, "ai target");
        check(ServerEventCodec.encodeAngerInfo(ai, 0, false, -9, 0L) == 16 && PlayerOpsCodec.le32(ai, 4) == 0,
            "ai neg remaining clamped");

        byte[] bi = new byte[ServerEventCodec.BEE_INFO_BYTES];
        check(ServerEventCodec.encodeBeeInfo(new byte[27], 0, true, false, false, 0, 0, 0, false, 0, 0, 0) == 0,
            "bi reject short");
        check(ServerEventCodec.encodeBeeInfo(bi, 0, true, true, true, -5, 70, 12, false, 99, 99, 99) == 28, "bi len 28");
        check(PlayerOpsCodec.le32(bi, 0) == (ServerEventCodec.BEE_FLAG_HAS_NECTAR
            | ServerEventCodec.BEE_FLAG_HAS_STUNG | ServerEventCodec.BEE_FLAG_HAS_HIVE), "bi flags");
        check(PlayerOpsCodec.le32(bi, 4) == -5 && PlayerOpsCodec.le32(bi, 8) == 70 && PlayerOpsCodec.le32(bi, 12) == 12,
            "bi hive pos");
        check(PlayerOpsCodec.le32(bi, 16) == 0 && PlayerOpsCodec.le32(bi, 20) == 0 && PlayerOpsCodec.le32(bi, 24) == 0,
            "bi absent flower zeroed");

        check(ServerEventCodec.isValidNavPos(0.0, 64.0, 0.0), "nav valid origin");
        check(!ServerEventCodec.isValidNavPos(Double.NaN, 64.0, 0.0), "nav reject NaN");
        check(!ServerEventCodec.isValidNavPos(0.0, Double.POSITIVE_INFINITY, 0.0), "nav reject Inf");
        check(!ServerEventCodec.isValidNavPos(30_000_000.5, 64.0, 0.0), "nav reject X OOB");
        check(!ServerEventCodec.isValidNavPos(0.0, 20_000_000.5, 0.0), "nav reject Y OOB");
        check(ServerEventCodec.clampNavSpeed(-1.0f) == 0.0f, "speed clamp low");
        check(ServerEventCodec.clampNavSpeed(Float.NaN) == 0.0f, "speed clamp NaN");
        check(ServerEventCodec.clampNavSpeed(1.5f) == 1.5f, "speed keep");
        check(ServerEventCodec.clampNavSpeed(10.0f) == ServerEventCodec.ENTITY_NAV_MAX_SPEED, "speed clamp high");
        check(ServerEventCodec.clampAngerTicks(-1) == 0 && ServerEventCodec.clampAngerTicks(500) == 500
            && ServerEventCodec.clampAngerTicks(Integer.MAX_VALUE) == ServerEventCodec.ENTITY_ANGER_MAX_TICKS,
            "anger ticks clamp");
        check(ServerEventCodec.remainingAngerTicks(-1L, 100L) == 0, "anger end -1");
        check(ServerEventCodec.remainingAngerTicks(100L, 100L) == 0, "anger expired");
        check(ServerEventCodec.remainingAngerTicks(500L, 100L) == 400, "anger remaining 400");
        check(ServerEventCodec.remainingAngerTicks(Long.MAX_VALUE, 0L) == Integer.MAX_VALUE, "anger sat max");
        check(ServerEventCodec.remainingAngerTicks(Long.MAX_VALUE, -10L) == Integer.MAX_VALUE, "anger no overflow");

        // 7. New SYNC_OP_* (13..19) inside PlayerOpsCodec (1..49), disjoint from 1..12, PublishedSlotTable (50..99), HostCallCodec (100..199), DebugScreenCodec (200..299)
        int[] newOps = {
            PlayerOpsCodec.SYNC_OP_BEEHIVE_INFO,
            PlayerOpsCodec.SYNC_OP_ENTITY_ANGER,
            PlayerOpsCodec.SYNC_OP_BEE_INFO,
            PlayerOpsCodec.SYNC_OP_ENTITY_MOVE_TO,
            PlayerOpsCodec.SYNC_OP_ENTITY_STOP_NAV,
            PlayerOpsCodec.SYNC_OP_ENTITY_LOOK_AT,
            PlayerOpsCodec.SYNC_OP_ENTITY_SET_ANGER,
        };
        for (int i = 0; i < newOps.length; i++) {
            int op = newOps[i];
            check(PlayerOpsCodec.isPlayerSyncOp(op), "new sync op in player range: " + op);
            check(op > PlayerOpsCodec.SYNC_OP_ENTITY_ITEM_TAKE, "new sync op > 12: " + op);
            check(!PublishedSlotTable.isContainerSyncOp(op), "new sync op disjoint from container: " + op);
            check(op < HostCallCodec.HC_BLOCK_OPS_BASE, "new sync op < HC_BLOCK_OPS_BASE: " + op);
            check(!DebugScreenCodec.isDebugSyncOp(op), "new sync op disjoint from debug: " + op);
            for (int j = i + 1; j < newOps.length; j++) {
                check(op != newOps[j], "new sync ops unique: " + op);
            }
        }

        // 8. SUB_DROP_ITEM_EX validation and 256-entity fail-closed split cap (#676).
        check(PlayerOpsCodec.DROP_ITEM_EX_CMD_BYTES == 88, "drop_item_ex bytes == 88");
        check(PlayerOpsCodec.DROP_ITEM_EX_MAX_ENTITIES == 256, "drop_item_ex max entities == 256");
        check(PlayerOpsCodec.isValidDropItemExMeta(0L), "meta 0 valid");
        check(PlayerOpsCodec.isValidDropItemExMeta(1L), "meta 1 valid");
        check(PlayerOpsCodec.isValidDropItemExMeta(0x8000_0001L), "blood meta valid");
        check(PlayerOpsCodec.isValidDropItemExMeta(0xFFFF_FFFEL), "meta 0xFFFFFFFE valid");
        check(!PlayerOpsCodec.isValidDropItemExMeta(0xFFFF_FFFFL), "META_ID_INVALID rejected");
        check(!PlayerOpsCodec.isValidDropItemExMeta(0x1_0000_0000L), "aux > u32::MAX rejected");
        check(!PlayerOpsCodec.isValidDropItemExMeta(-1L), "aux -1 rejected");

        check(PlayerOpsCodec.dropItemExEntityCount(0L, 64) == -1, "count 0 rejected");
        check(PlayerOpsCodec.dropItemExEntityCount(-1L, 64) == -1, "count -1 rejected");
        check(PlayerOpsCodec.dropItemExEntityCount((long) Integer.MAX_VALUE + 1L, 64) == -1, "count > i32 rejected");
        check(PlayerOpsCodec.dropItemExEntityCount(1L, 0) == 1, "maxStack 0 clamped to 1");
        check(PlayerOpsCodec.dropItemExEntityCount(256L, 1) == 256, "256 unstackable allowed");
        check(PlayerOpsCodec.dropItemExEntityCount(257L, 1) == -1, "257 unstackable rejected");
        check(PlayerOpsCodec.dropItemExEntityCount(20L, 16) == 2, "20 pearls -> 2 entities");
        check(PlayerOpsCodec.dropItemExEntityCount(256L * 64L, 64) == 256, "16384 stackable allowed");
        check(PlayerOpsCodec.dropItemExEntityCount(256L * 64L + 1L, 64) == -1, "16385 stackable rejected");
        check(PlayerOpsCodec.dropItemExEntityCount(Integer.MAX_VALUE, 64) == -1, "i32 max rejected");

        byte[] dex = new byte[PlayerOpsCodec.DROP_ITEM_EX_CMD_BYTES];
        PlayerOpsCodec.putLe16(dex, 0, PlayerOpsCodec.SUB_DROP_ITEM_EX);
        PlayerOpsCodec.putLe32(dex, 12, -1);
        PlayerOpsCodec.putLe64(dex, 16, Double.doubleToRawLongBits(1.5));
        PlayerOpsCodec.putLe64(dex, 24, Double.doubleToRawLongBits(64.0));
        PlayerOpsCodec.putLe64(dex, 32, Double.doubleToRawLongBits(-2.5));
        PlayerOpsCodec.putLe64(dex, 64, 0xA123_4567_89AB_CDEFL);
        PlayerOpsCodec.putLe64(dex, 72, 256L);
        PlayerOpsCodec.putLe64(dex, 80, 0x8000_0042L);
        check(PlayerOpsCodec.isValidDropItemExPayload(dex, 0, 88), "valid drop_item_ex payload");
        check(!PlayerOpsCodec.isValidDropItemExPayload(null, 0, 88), "null payload rejected");
        check(!PlayerOpsCodec.isValidDropItemExPayload(dex, 0, 87), "short payload rejected");
        check(!PlayerOpsCodec.isValidDropItemExPayload(dex, 1, 88), "oob offset rejected");
        PlayerOpsCodec.putLe16(dex, 2, 1);
        check(!PlayerOpsCodec.isValidDropItemExPayload(dex, 0, 88), "non-zero subFlags rejected");
        PlayerOpsCodec.putLe16(dex, 2, 0);
        PlayerOpsCodec.putLe64(dex, 80, 0xFFFF_FFFFL);
        check(!PlayerOpsCodec.isValidDropItemExPayload(dex, 0, 88), "payload META_ID_INVALID rejected");
        PlayerOpsCodec.putLe64(dex, 80, 0x1_0000_0000L);
        check(!PlayerOpsCodec.isValidDropItemExPayload(dex, 0, 88), "payload aux > u32 rejected");
        PlayerOpsCodec.putLe64(dex, 80, 0L);
        PlayerOpsCodec.putLe64(dex, 40, Double.doubleToRawLongBits(Double.NaN));
        check(!PlayerOpsCodec.isValidDropItemExPayload(dex, 0, 88), "payload NaN vx rejected");
        PlayerOpsCodec.putLe64(dex, 40, 0L);
        PlayerOpsCodec.putLe64(dex, 64, 0L);
        check(!PlayerOpsCodec.isValidDropItemExPayload(dex, 0, 88), "payload zero key rejected");

        // 9. EntityDetails record sizes and ED_FLAG_* bits 0..26 (#1063, #1145).
        check(ServerEventCodec.ENTITY_DETAILS_BYTES == 72, "EntityDetails v1 72 B");
        check(ServerEventCodec.ENTITY_DETAILS_V2_BYTES == 104, "EntityDetails v2 104 B");
        check(ServerEventCodec.ED_FLAG_LEASHED == (1 << 23), "ED_FLAG_LEASHED bit 23");
        check(ServerEventCodec.ED_FLAG_SITTING == (1 << 24), "ED_FLAG_SITTING bit 24");
        check(ServerEventCodec.ED_FLAG_AGE_LOCKED == (1 << 25), "ED_FLAG_AGE_LOCKED bit 25");
        check(ServerEventCodec.ED_FLAG_IN_LOVE == (1 << 26), "ED_FLAG_IN_LOVE bit 26");
        int[] edFlags = {
            ServerEventCodec.ED_FLAG_LIVING,
            ServerEventCodec.ED_FLAG_MOB,
            ServerEventCodec.ED_FLAG_TAMABLE,
            ServerEventCodec.ED_FLAG_TAMED,
            ServerEventCodec.ED_FLAG_AGEABLE,
            ServerEventCodec.ED_FLAG_BABY,
            ServerEventCodec.ED_FLAG_HAS_OWNER,
            ServerEventCodec.ED_FLAG_HAS_HORSE_STATS,
            ServerEventCodec.ED_FLAG_IS_ITEM_FRAME,
            ServerEventCodec.ED_FLAG_HAS_COLLAR,
            ServerEventCodec.ED_FLAG_IS_PLAYER,
            ServerEventCodec.ED_FLAG_SPECTATOR,
            ServerEventCodec.ED_FLAG_PICKUP_DELAY,
            ServerEventCodec.ED_FLAG_IS_PASSENGER,
            ServerEventCodec.ED_FLAG_PISTON_IGNORE,
            ServerEventCodec.ED_FLAG_USING_ITEM,
            ServerEventCodec.ED_FLAG_IN_WATER_OR_RAIN,
            ServerEventCodec.ED_FLAG_SHEARABLE,
            ServerEventCodec.ED_FLAG_IS_ANIMAL,
            ServerEventCodec.ED_FLAG_IS_MINECART,
            ServerEventCodec.ED_FLAG_NO_AI,
            ServerEventCodec.ED_FLAG_NO_GRAVITY,
            ServerEventCodec.ED_FLAG_SILENT,
            ServerEventCodec.ED_FLAG_LEASHED,
            ServerEventCodec.ED_FLAG_SITTING,
            ServerEventCodec.ED_FLAG_AGE_LOCKED,
            ServerEventCodec.ED_FLAG_IN_LOVE,
        };
        int seen = 0;
        for (int i = 0; i < edFlags.length; i++) {
            check(edFlags[i] == (1 << i), "ED_FLAG bit " + i);
            check((seen & edFlags[i]) == 0, "ED_FLAG disjoint bit " + i);
            seen |= edFlags[i];
        }
        check(seen == ((1 << 27) - 1), "ED_FLAG contiguous 0..26");

        // 10. EntityEffect / EntityEffectEx constants and encodeEntityEffectEx (#1159).
        check(ServerEventCodec.ENTITY_EFFECT_BYTES == 20, "EntityEffect 20 B unchanged");
        check(ServerEventCodec.ENTITY_EFFECT_EX_BYTES == 40, "EntityEffectEx 40 B");
        check(ServerEventCodec.ENTITY_MAX_EFFECTS == 64, "ENTITY_MAX_EFFECTS 64");
        check(PlayerOpsCodec.ENTITY_EFFECTS_EX_REQ_BYTES == 12, "ENTITY_EFFECTS_EX_REQ_BYTES 12");
        check(PlayerOpsCodec.ENTITY_EFFECTS_EX_MAX_RESP_BYTES == 2564, "ENTITY_EFFECTS_EX_MAX_RESP_BYTES 2564");
        check(PlayerOpsCodec.ENTITY_EFFECTS_EX_MAX_RESP_BYTES <= 4096, "fits in 4096 B FFM sync scratch");
        check(ServerEventCodec.ENTITY_EFFECT_INFINITE_DURATION == -1, "infinite duration -1");
        check(ServerEventCodec.ENTITY_EFFECT_ELAPSED_UNKNOWN == -1L, "elapsed unknown u64.MAX");
        check(ServerEventCodec.ENTITY_EFFECT_FLAG_HARMFUL == (1 << 4), "HARMFUL bit 4");
        check(ServerEventCodec.ENTITY_EFFECT_FLAG_NEUTRAL == (1 << 5), "NEUTRAL bit 5");
        check(ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_APPLIED_TIME == (1 << 6), "HAS_APPLIED_TIME bit 6");
        check(ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME == (1 << 7), "HAS_UPDATED_TIME bit 7");
        check(ServerEventCodec.ENTITY_EFFECT_EX_FLAG_MASK == 0xFF, "EX_FLAG_MASK 0xFF");
        check(ServerEventCodec.entityEffectCategoryFlag(HostQueryCodec.EFFECT_CAT_BENEFICIAL)
            == ServerEventCodec.ENTITY_EFFECT_FLAG_BENEFICIAL, "cat flag beneficial");
        check(ServerEventCodec.entityEffectCategoryFlag(HostQueryCodec.EFFECT_CAT_HARMFUL)
            == ServerEventCodec.ENTITY_EFFECT_FLAG_HARMFUL, "cat flag harmful");
        check(ServerEventCodec.entityEffectCategoryFlag(HostQueryCodec.EFFECT_CAT_NEUTRAL)
            == ServerEventCodec.ENTITY_EFFECT_FLAG_NEUTRAL, "cat flag neutral");
        check(ServerEventCodec.entityEffectCategoryFlag(3) == 0, "cat flag 3 invalid");
        check(ServerEventCodec.entityEffectCategoryFlag(-1) == 0, "cat flag -1 invalid");

        byte[] eex = new byte[48];
        java.util.Arrays.fill(eex, (byte) 0x5A);
        int fHarm = ServerEventCodec.ENTITY_EFFECT_FLAG_HARMFUL
            | ServerEventCodec.ENTITY_EFFECT_FLAG_AMBIENT
            | ServerEventCodec.ENTITY_EFFECT_FLAG_VISIBLE
            | ServerEventCodec.ENTITY_EFFECT_FLAG_SHOW_ICON
            | ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_APPLIED_TIME
            | ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME;
        check(ServerEventCodec.encodeEntityEffectEx(
            eex, 4, 40, 0x1122_3344_5566_7788L, 2, -1, fHarm,
            HostQueryCodec.EFFECT_CAT_HARMFUL, 1234L, 0L) == 40, "eex encode ok");
        check((eex[3] & 0xFF) == 0x5A && (eex[44] & 0xFF) == 0x5A, "eex guards untouched");
        check(PlayerOpsCodec.le64(eex, 4) == 0x1122_3344_5566_7788L, "eex hash");
        check(PlayerOpsCodec.le32(eex, 12) == 2, "eex amplifier");
        check(PlayerOpsCodec.le32(eex, 16) == -1, "eex infinite duration");
        check(PlayerOpsCodec.le32(eex, 20) == fHarm, "eex flags");
        check(eex[24] == HostQueryCodec.EFFECT_CAT_HARMFUL, "eex category");
        check(eex[25] == 0 && eex[26] == 0 && eex[27] == 0, "eex pad zeroed");
        check(PlayerOpsCodec.le64(eex, 28) == 1234L, "eex applied");
        check(PlayerOpsCodec.le64(eex, 36) == 0L, "eex updated 0 ms");

        // Unknown applied, known updated (NBT-loaded then refreshed).
        int fNeutRef = ServerEventCodec.ENTITY_EFFECT_FLAG_NEUTRAL
            | ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME;
        check(ServerEventCodec.encodeEntityEffectEx(
            eex, 0, 40, 9L, 0, 200, fNeutRef, HostQueryCodec.EFFECT_CAT_NEUTRAL,
            ServerEventCodec.ENTITY_EFFECT_ELAPSED_UNKNOWN, 42L) == 40, "eex nbt-refreshed ok");
        check(PlayerOpsCodec.le64(eex, 24) == -1L && PlayerOpsCodec.le64(eex, 32) == 42L, "eex nbt-refreshed times");

        // Rejections leave dst untouched.
        java.util.Arrays.fill(eex, (byte) 0x77);
        check(ServerEventCodec.encodeEntityEffectEx(null, 0, 40, 1L, 0, 1, fHarm, HostQueryCodec.EFFECT_CAT_HARMFUL, 1L, 1L) == -1, "eex null dst");
        check(ServerEventCodec.encodeEntityEffectEx(eex, -1, 40, 1L, 0, 1, fHarm, HostQueryCodec.EFFECT_CAT_HARMFUL, 1L, 1L) == -1, "eex neg off");
        check(ServerEventCodec.encodeEntityEffectEx(eex, 0, 39, 1L, 0, 1, fHarm, HostQueryCodec.EFFECT_CAT_HARMFUL, 1L, 1L) == -1, "eex short cap");
        check(ServerEventCodec.encodeEntityEffectEx(eex, 9, 40, 1L, 0, 1, fHarm, HostQueryCodec.EFFECT_CAT_HARMFUL, 1L, 1L) == -1, "eex off+cap > len");
        check(ServerEventCodec.encodeEntityEffectEx(eex, Integer.MAX_VALUE, 40, 1L, 0, 1, fHarm, HostQueryCodec.EFFECT_CAT_HARMFUL, 1L, 1L) == -1, "eex overflow");
        check(ServerEventCodec.encodeEntityEffectEx(eex, 0, 40, 1L, 0, 1, fHarm, (byte) 3, 1L, 1L) == -1, "eex bad cat");
        check(ServerEventCodec.encodeEntityEffectEx(eex, 0, 40, 1L, 0, 1, fHarm | 0x100, HostQueryCodec.EFFECT_CAT_HARMFUL, 1L, 1L) == -1, "eex unknown flag");
        check(ServerEventCodec.encodeEntityEffectEx(eex, 0, 40, 1L, 0, 1, fHarm, HostQueryCodec.EFFECT_CAT_BENEFICIAL, 1L, 1L) == -1, "eex cat mismatch");
        check(ServerEventCodec.encodeEntityEffectEx(eex, 0, 40, 1L, 0, 1, fHarm | ServerEventCodec.ENTITY_EFFECT_FLAG_NEUTRAL, HostQueryCodec.EFFECT_CAT_HARMFUL, 1L, 1L) == -1, "eex multi cat");
        check(ServerEventCodec.encodeEntityEffectEx(eex, 0, 40, 1L, 0, 1, fHarm, HostQueryCodec.EFFECT_CAT_HARMFUL, -1L, 1L) == -1, "eex applied mismatch 1");
        check(ServerEventCodec.encodeEntityEffectEx(eex, 0, 40, 1L, 0, 1, fHarm ^ ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_APPLIED_TIME, HostQueryCodec.EFFECT_CAT_HARMFUL, 1L, 1L) == -1, "eex applied mismatch 2");
        check(ServerEventCodec.encodeEntityEffectEx(eex, 0, 40, 1L, 0, 1, fHarm, HostQueryCodec.EFFECT_CAT_HARMFUL, 1L, -1L) == -1, "eex updated mismatch 1");
        check(ServerEventCodec.encodeEntityEffectEx(eex, 0, 40, 1L, 0, 1, fHarm ^ ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME, HostQueryCodec.EFFECT_CAT_HARMFUL, 1L, 1L) == -1, "eex updated mismatch 2");
        for (byte b : eex) {
            check(b == 0x77, "eex untouched on rejection");
        }

        System.out.println("EntityInspectTest: OK");
    }
}
