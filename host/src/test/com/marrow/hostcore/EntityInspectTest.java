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

        System.out.println("EntityInspectTest: OK");
    }
}
