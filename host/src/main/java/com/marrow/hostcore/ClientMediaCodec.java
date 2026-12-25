package com.marrow.hostcore;

/**
 * Pure {@code java.base} constants and wire-layout helpers for client-side creative-tab variant
 * stacks, per-mod-slot stoppable/looping {@code SoundEvent} voices, and client-predicted
 * {@code LocalPlayer} velocity.
 *
 * <p>Owns the canonical {@code CFG_HOST_SYNC_CALL} reserved range {@code 600..699}
 * (verified across Java and Blood by {@code SyncOpRegistryTest}).
 */
public final class ClientMediaCodec {
    private ClientMediaCodec() {}

    /** Inclusive start of the {@link ClientMediaCodec} {@code CFG_HOST_SYNC_CALL} range. */
    public static final int CLIENT_MEDIA_SYNC_OP_BASE = 600;
    /** Inclusive end of the {@link ClientMediaCodec} {@code CFG_HOST_SYNC_CALL} range. */
    public static final int CLIENT_MEDIA_SYNC_OP_END = 699;

    // ---- Client-only sync ops (600..603; 604..649 reserved for client media/capture/canvas) ----

    /** Replace, append, or clear component-bearing variant stacks and optional icon on an owned mod tab. */
    public static final int SYNC_OP_CREATIVE_TAB_SET_STACKS = 600;
    /** Start, modulate, or stop a per-mod-slot client {@code SoundEvent} voice handle. */
    public static final int SYNC_OP_CLIENT_SOUND_VOICE = 601;
    /** Apply bounded client-side {@code LocalPlayer} velocity prediction (server stays authoritative). */
    public static final int SYNC_OP_LOCAL_PLAYER_SET_VELOCITY = 602;
    /** Thread-safely clear one mod slot's creative-tab overrides, client voices, captures, and look sensitivity. */
    public static final int SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT = 603;
    /** Enqueue an async, fence-polled, pre-HUD world framebuffer RGBA8 readback request. */
    public static final int SYNC_OP_CAPTURE_WORLD_REQUEST = 604;
    /** Poll or read a chunk of a completed pre-HUD world framebuffer RGBA8 readback. */
    public static final int SYNC_OP_CAPTURE_WORLD_POLL = 605;
    /** Set or clear one mod slot's look-sensitivity multiplier ({@code [0.01, 4.0]}). */
    public static final int SYNC_OP_SET_LOOK_SENSITIVITY = 606;

    /** Maximum mod slot index (exclusive), matching {@code runtime.MAX_MOD_SLOTS}. */
    public static final int MAX_MOD_SLOTS = 1024;

    // ---- Creative-tab variant stacks (SYNC_OP_CREATIVE_TAB_SET_STACKS) ----

    /** Fixed header byte length of {@link #SYNC_OP_CREATIVE_TAB_SET_STACKS}. */
    public static final int CREATIVE_TAB_SYNC_HDR_BYTES = 36;
    /** Byte stride of one {@code (item_hash:u64, meta_id:u32, flags:u32)} entry. */
    public static final int CREATIVE_TAB_STACK_BYTES = 16;
    /** Maximum variant stacks accepted per {@link #SYNC_OP_CREATIVE_TAB_SET_STACKS} call. */
    public static final int MAX_CREATIVE_TAB_STACKS = 1024;
    /** Maximum NUL-separated UTF-8 allowed-namespace bytes in {@link #SYNC_OP_CREATIVE_TAB_SET_STACKS}. */
    public static final int MAX_CREATIVE_TAB_NS_BYTES = 1024;

    /** Skip the tab's bare {@code MCNT} item list and display only the supplied stacks (in order). */
    public static final int CREATIVE_TAB_FLAG_REPLACE = 1 << 0;
    /** Clear the override for {@code tab_hash} (or all overrides owned by caller when {@code tab_hash == 0}). */
    public static final int CREATIVE_TAB_FLAG_CLEAR = 1 << 1;
    /** Bitmask of all valid {@code Ui.creative_tab_set_stacks} {@code flags}. */
    public static final int CREATIVE_TAB_FLAG_MASK = CREATIVE_TAB_FLAG_REPLACE | CREATIVE_TAB_FLAG_CLEAR;

    /** Show entry only in the parent tab (omit from the Creative search tab). */
    public static final int CREATIVE_TAB_STACK_PARENT_ONLY = 1 << 0;
    /** Show entry only in the Creative search tab (omit from the parent tab). */
    public static final int CREATIVE_TAB_STACK_SEARCH_ONLY = 1 << 1;
    /** Bitmask of all valid per-entry {@code CreativeTabStack.flags} (cannot set both bits at once). */
    public static final int CREATIVE_TAB_STACK_FLAG_MASK =
        CREATIVE_TAB_STACK_PARENT_ONLY | CREATIVE_TAB_STACK_SEARCH_ONLY;

    // ---- Client SoundEvent voices (SYNC_OP_CLIENT_SOUND_VOICE) ----

    /** Fixed byte length of {@link #SYNC_OP_CLIENT_SOUND_VOICE}. */
    public static final int CLIENT_VOICE_SYNC_REQ_BYTES = 56;
    /** Maximum concurrent active client voices owned by one mod slot. */
    public static final int CLIENT_VOICE_MAX_PER_SLOT = 32;
    /** Valid {@code flags} mask for {@code Ui.play_client_sound_voice}. */
    public static final int CLIENT_VOICE_FLAG_MASK =
        HostAbi.SOUND_LOOP | HostAbi.SOUND_UPDATE | HostAbi.SOUND_STOP | HostAbi.SOUND_UI_2D;
    /** Maximum accepted volume multiplier for a client voice (clamped to {@code [0, 64]}). */
    public static final float CLIENT_VOICE_MAX_VOLUME = 64.0f;
    /** Maximum accepted pitch multiplier for a client voice (clamped to {@code [0, 8]}). */
    public static final float CLIENT_VOICE_MAX_PITCH = 8.0f;

    // ---- LocalPlayer velocity prediction (SYNC_OP_LOCAL_PLAYER_SET_VELOCITY) ----

    /** Fixed byte length of {@link #SYNC_OP_LOCAL_PLAYER_SET_VELOCITY}. */
    public static final int LOCAL_VEL_REQ_BYTES = 16;
    /** Replace {@code LocalPlayer} delta movement with clamped {@code (vx, vy, vz)}. */
    public static final int LOCAL_VEL_SET = 1 << 0;
    /** Add clamped {@code (vx, vy, vz)} to {@code LocalPlayer} delta movement and clamp the result. */
    public static final int LOCAL_VEL_ADD = 1 << 1;
    /** Call {@code LocalPlayer.stopFallFlying()} when currently fall-flying. */
    public static final int LOCAL_VEL_STOP_FALL_FLYING = 1 << 2;
    /** Call {@code LocalPlayer.resetFallDistance()} on the client player. */
    public static final int LOCAL_VEL_RESET_FALL_DISTANCE = 1 << 3;
    /** Bitmask of all valid {@code InputWrite.local_player_set_velocity} flags. */
    public static final int LOCAL_VEL_FLAG_MASK =
        LOCAL_VEL_SET | LOCAL_VEL_ADD | LOCAL_VEL_STOP_FALL_FLYING | LOCAL_VEL_RESET_FALL_DISTANCE;
    /** Per-axis velocity clamp matching vanilla packet bounds ({@code [-3.9, 3.9]} blocks/tick). */
    public static final double LOCAL_VEL_MAX_COMPONENT = 3.9d;

    // ---- Pre-HUD world framebuffer readback (SYNC_OP_CAPTURE_WORLD_REQUEST / POLL) ----

    /** Fixed byte length of {@link #SYNC_OP_CAPTURE_WORLD_REQUEST}. */
    public static final int CAPTURE_REQ_SYNC_BYTES = 24;
    /** Fixed byte length of {@link #SYNC_OP_CAPTURE_WORLD_POLL} request. */
    public static final int CAPTURE_POLL_SYNC_REQ_BYTES = 24;
    /** Fixed byte length of {@link #SYNC_OP_CAPTURE_WORLD_POLL} response header ({@code i64 + u32}). */
    public static final int CAPTURE_POLL_SYNC_RESP_HDR_BYTES = 12;
    /** Maximum payload bytes returned in one {@link #SYNC_OP_CAPTURE_WORLD_POLL} chunk (512 KiB). */
    public static final int CAPTURE_POLL_MAX_CHUNK_BYTES = 524_288;
    /** Poll flag bit 0: consume and free the completed capture once {@code offset + n >= total}. */
    public static final int CAPTURE_POLL_FLAG_CONSUME = 1 << 0;
    /** Output payload header byte length ({@code width:u32, height:u32} LE). */
    public static final int CAPTURE_HDR_BYTES = 8;
    /** Capture stage: after {@code renderLevel}, world items, and {@code post_pass}; strictly pre-hand and pre-HUD. */
    public static final int CAPTURE_STAGE_WORLD_POST = 0;
    /** Crop mode: full framebuffer (aspect-preserving downsample to {@code <= maxW x maxH}). */
    public static final int CAPTURE_CROP_FULL = 0;
    /** Crop mode: centered square of side {@code min(fbW, fbH)}. */
    public static final int CAPTURE_CROP_CENTER_SQUARE = 1;
    /** Capture flag: also hide first-person hand on the capture frame. */
    public static final int CAPTURE_FLAG_HIDE_HAND = 1 << 0;
    /** Capture flag: hide the targeted block outline while the capture is queued. */
    public static final int CAPTURE_FLAG_HIDE_OUTLINE = 1 << 1;
    /** Capture flag: marks a single-frame pose capture (paired with {@code Gpu.set_detached_camera}). */
    public static final int CAPTURE_FLAG_SINGLE_FRAME_POSE = 1 << 2;
    /** Bitmask of all valid {@code Gpu.capture_world_request} flags. */
    public static final int CAPTURE_FLAG_MASK =
        CAPTURE_FLAG_HIDE_HAND | CAPTURE_FLAG_HIDE_OUTLINE | CAPTURE_FLAG_SINGLE_FRAME_POSE;
    /** Maximum output width or height in pixels ({@code 1024 x 1024 x 4 = 4 MiB}). */
    public static final int CAPTURE_MAX_DIM = 1024;
    /** Maximum concurrent queued/in-flight/unconsumed captures per mod slot. */
    public static final int CAPTURE_MAX_IN_FLIGHT_PER_SLOT = 2;
    /** Maximum concurrent tracked captures across all mod slots. */
    public static final int CAPTURE_MAX_IN_FLIGHT_TOTAL = 8;
    /** Poll error: unknown, wrong-owner, already consumed, or cancelled request. */
    public static final long CAPTURE_ERR_NOT_FOUND = -1L;
    /** Poll error: GPU/format failure. */
    public static final long CAPTURE_ERR_FAILED = -2L;
    /** Poll error: request expired before completion or consumption. */
    public static final long CAPTURE_ERR_EXPIRED = -3L;
    /** Poll error: caller buffer is non-empty and smaller than required (not consumed). */
    public static final long CAPTURE_ERR_TOO_SMALL = -4L;

    // ---- Look sensitivity scale (SYNC_OP_SET_LOOK_SENSITIVITY) ----

    /** Fixed byte length of {@link #SYNC_OP_SET_LOOK_SENSITIVITY}. */
    public static final int LOOK_SENS_SYNC_REQ_BYTES = 8;
    /** Minimum accepted look-sensitivity multiplier. */
    public static final float LOOK_SENS_MIN = 0.01f;
    /** Maximum accepted look-sensitivity multiplier. */
    public static final float LOOK_SENS_MAX = 4.0f;

    /** Returns {@code true} when {@code op} is a client-only {@link ClientMediaCodec} sync op. */
    public static boolean isClientSyncOp(int op) {
        return op >= SYNC_OP_CREATIVE_TAB_SET_STACKS && op <= SYNC_OP_SET_LOOK_SENSITIVITY;
    }

    /** Returns {@code true} when capture request arguments are within bounds. */
    public static boolean isValidCaptureRequest(int stage, int cropMode, int maxW, int maxH, int flags) {
        return stage == CAPTURE_STAGE_WORLD_POST
            && (cropMode == CAPTURE_CROP_FULL || cropMode == CAPTURE_CROP_CENTER_SQUARE)
            && maxW >= 1 && maxW <= CAPTURE_MAX_DIM
            && maxH >= 1 && maxH <= CAPTURE_MAX_DIM
            && (flags & ~CAPTURE_FLAG_MASK) == 0;
    }

    /** Returns {@code true} when {@code scale} is finite and in {@code [0.01, 4.0]}. */
    public static boolean isValidLookSensitivity(float scale) {
        return Float.isFinite(scale) && scale >= LOOK_SENS_MIN && scale <= LOOK_SENS_MAX;
    }

    /** Returns {@code true} when {@code flags} is a valid {@code CreativeTabStack.flags} value. */
    public static boolean isValidStackFlags(int flags) {
        return (flags & ~CREATIVE_TAB_STACK_FLAG_MASK) == 0
            && flags != CREATIVE_TAB_STACK_FLAG_MASK;
    }

    /** Returns {@code true} when {@code flags} is a valid {@code local_player_set_velocity} mask. */
    public static boolean isValidLocalVelFlags(int flags) {
        if (flags == 0 || (flags & ~LOCAL_VEL_FLAG_MASK) != 0) {
            return false;
        }
        return (flags & (LOCAL_VEL_SET | LOCAL_VEL_ADD)) != (LOCAL_VEL_SET | LOCAL_VEL_ADD);
    }

    /** Clamps a finite velocity component into {@code [-3.9, 3.9]}. */
    public static double clampVelocity(double v) {
        if (v > LOCAL_VEL_MAX_COMPONENT) {
            return LOCAL_VEL_MAX_COMPONENT;
        }
        if (v < -LOCAL_VEL_MAX_COMPONENT) {
            return -LOCAL_VEL_MAX_COMPONENT;
        }
        return v;
    }
}
