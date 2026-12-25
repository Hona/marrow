package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * Multi-player 42-slot diffing inventory mirror and incoming command validator
 * matching {@code packages/engine/world_mirror/players.blood} and the v2
 * command layouts in {@code packages/core/wire/abi_schema.blood} ({@code HJ-12}).
 *
 * <p>Tracks up to {@link #MAX_PLAYERS} ({@code 1024}) isolated players keyed
 * strictly by {@code playerEntityId: long} ({@code 0L} is reserved as invalid;
 * this class never falls back to index {@code 0}). Storage starts at
 * {@link #DEFAULT_PLAYER_CAP} ({@code 64}) and doubles on demand up to
 * {@link #MAX_PLAYERS} so small servers pay no extra heap memory. Each player
 * holds 42 slots ({@code 0..40} inventory plus {@code 41} cursor-carried stack)
 * and a monotonic per-player {@code invGen} counter incremented only when at
 * least one slot changes in {@code item_hash}, {@code count},
 * {@code max_stack}, or {@code meta_id}.
 */
public final class PlayerInvSync {
    /** Default initial player slot capacity ({@code 64}); doubles on demand up to {@link #MAX_PLAYERS}. */
    public static final int DEFAULT_PLAYER_CAP = 64;
    /**
     * Maximum number of simultaneously mirrored players ({@code 1024}).
     * Shared across all Java host mirror paths and verified against Blood
     * {@code world_mirror.MAX_PLAYERS} in {@code CrossLangWireTest}.
     */
    public static final int MAX_PLAYERS = 1024;
    /** Diagnostic code emitted when online or incoming players exceed {@link #MAX_PLAYERS}. */
    public static final String DIAG_PLAYER_MIRROR_FULL = "PLAYER_MIRROR_FULL";
    /** Number of vanilla inventory slots ({@code 0..8} hotbar, {@code 9..35} main, {@code 36..39} armor, {@code 40} offhand). */
    public static final int PLAYER_INV_SLOTS = 41;
    /** Index of the cursor-carried item stack ({@code 41}). */
    public static final int PLAYER_CARRIED_SLOT = 41;
    /** Total slots stored per player ({@code 42} = {@code 0..40} + carried {@code 41}). */
    public static final int PLAYER_TOTAL_SLOTS = 42;
    /** Maximum UTF-8 byte length stored inline in a player snapshot name ({@code 64}). */
    public static final int PLAYER_NAME_MAX_BYTES = 64;
    /** Maximum valid hotbar slot index ({@code 8}). */
    public static final int PLAYER_MAX_HOTBAR_SLOT = 8;
    /** Default max stack size when a non-empty slot reports {@code max_stack <= 0}. */
    public static final int DEFAULT_MAX_STACK = 64;

    /** Vanilla survival game mode discriminant ({@code 0}). */
    public static final int GAME_MODE_SURVIVAL = 0;
    /** Vanilla creative game mode discriminant ({@code 1}). */
    public static final int GAME_MODE_CREATIVE = 1;
    /** Vanilla adventure game mode discriminant ({@code 2}). */
    public static final int GAME_MODE_ADVENTURE = 2;
    /** Vanilla spectator game mode discriminant ({@code 3}). */
    public static final int GAME_MODE_SPECTATOR = 3;

    /** Serialized little-endian byte size of one {@code MirrorStack} record ({@code 24}). */
    public static final int PLAYER_SLOT_BYTES = 24;
    /** Serialized little-endian byte size of all 42 slots ({@code 1,008}). */
    public static final int PLAYER_INV_SNAPSHOT_BYTES = PLAYER_TOTAL_SLOTS * PLAYER_SLOT_BYTES;
    /** Serialized little-endian byte size of a {@code PlayerSnapshot} header ({@code 136}). */
    public static final int PLAYER_SNAPSHOT_HEADER_BYTES = 136;
    /** Serialized little-endian byte size of a full {@code PlayerSnapshot} with 42 slots ({@code 1,144}). */
    public static final int PLAYER_SNAPSHOT_FULL_BYTES =
            PLAYER_SNAPSHOT_HEADER_BYTES + PLAYER_INV_SNAPSHOT_BYTES;
    /** Header {@code flags} bit indicating 1,008 bytes of 42 slots follow at offset {@code 136}. */
    public static final int PLAYER_SNAP_HAS_INV = 1 << 0;

    /** {@code PlayerVitals.flags} bit 0: player is on the ground. */
    public static final int PLAYER_FLAG_ON_GROUND = 1 << 0;
    /** {@code PlayerVitals.flags} bit 1: player collided horizontally. */
    public static final int PLAYER_FLAG_HORIZONTAL_COLLISION = 1 << 1;
    /** {@code PlayerVitals.flags} bit 2: player is in water. */
    public static final int PLAYER_FLAG_IN_WATER = 1 << 2;
    /** {@code PlayerVitals.flags} bit 3: player is in lava. */
    public static final int PLAYER_FLAG_IN_LAVA = 1 << 3;
    /** {@code PlayerVitals.flags} bit 4: player is sneaking. */
    public static final int PLAYER_FLAG_SNEAKING = 1 << 4;
    /** {@code PlayerVitals.flags} bit 5: player is sprinting. */
    public static final int PLAYER_FLAG_SPRINTING = 1 << 5;
    /** {@code PlayerVitals.flags} bit 6: player is swimming. */
    public static final int PLAYER_FLAG_SWIMMING = 1 << 6;
    /** {@code PlayerVitals.flags} bit 7: player is flying. */
    public static final int PLAYER_FLAG_FLYING = 1 << 7;
    /** {@code PlayerVitals.flags} bit 8: player is sleeping. */
    public static final int PLAYER_FLAG_SLEEPING = 1 << 8;
    /** {@code PlayerVitals.flags} bit 9: player is dead or dying. */
    public static final int PLAYER_FLAG_DEAD = 1 << 9;
    /** {@code PlayerVitals.flags} bit 10: player is jumping. */
    public static final int PLAYER_FLAG_JUMPING = 1 << 10;
    /** {@code PlayerVitals.flags} bit 11: player is invulnerable ({@code Abilities.invulnerable}). */
    public static final int PLAYER_FLAG_INVULNERABLE = 1 << 11;
    /** {@code PlayerVitals.flags} bit 12: player is fully frozen ({@code Entity.isFullyFrozen}). */
    public static final int PLAYER_FLAG_FULLY_FROZEN = 1 << 12;
    /** {@code PlayerVitals.flags} bit 13: player is currently fall-flying / gliding ({@code LivingEntity.isFallFlying}). */
    public static final int PLAYER_FLAG_FALL_FLYING = 1 << 13;
    /** {@code PlayerVitals.flags} bit 14: player's main arm is left ({@code HumanoidArm.LEFT}). */
    public static final int PLAYER_FLAG_LEFT_HANDED = 1 << 14;
    /** {@code PlayerVitals.flags} bit 15: player's eyes are submerged in water ({@code Entity.isUnderWater()}). */
    public static final int PLAYER_FLAG_UNDER_WATER = 1 << 15;
    /** {@code PlayerVitals.flags} bit 16: {@code LivingEntity.onClimbable()}. */
    public static final int PLAYER_FLAG_ON_CLIMBABLE = 1 << 16;
    /** {@code PlayerVitals.flags} bit 17: {@code LivingEntity.isUsingItem()}. */
    public static final int PLAYER_FLAG_USING_ITEM = 1 << 17;
    /** {@code PlayerVitals.flags} bit 18: {@code LivingEntity.isSwinging()}. */
    public static final int PLAYER_FLAG_SWINGING = 1 << 18;

    /** {@code MEM1} header flag bit 10: trailing 24-byte extended player records. */
    public static final int MEM1_FLAG_HAS_PLAYER_EXT = 1 << 10;
    /** Fixed byte size of one {@code MEM1} extended player record ({@code 24}). */
    public static final int PLAYER_EXT_RECORD_BYTES = 24;
    /** {@code MirroredPlayerExt.flags} bit 0: player is a server operator. */
    public static final int PLAYER_EXT_FLAG_IS_OP = 1;
    /** {@code MirroredPlayerExt.flags} bit 1: {@code exhaustion} was read from {@code FoodData}. */
    public static final int PLAYER_EXT_FLAG_HAS_EXHAUSTION = 1 << 1;
    /** {@code MirroredPlayerExt.flags} bit 2: active effect allows eating while full. */
    public static final int PLAYER_EXT_FLAG_CAN_ALWAYS_EAT = 1 << 2;
    /** Bitmask of all defined {@code PLAYER_EXT_FLAG_*} bits. */
    public static final int PLAYER_EXT_FLAG_MASK = 7;

    /** Encodes one 24-byte little-endian {@code MirroredPlayerExt} record into {@code dst} at {@code off}. */
    public static int encodePlayerExtRecord(
        byte[] dst,
        int off,
        long entityId,
        float exhaustion,
        float eyeHeight,
        int permLevel,
        int flags
    ) {
        return encodePlayerExtRecord(dst, off, entityId, exhaustion, eyeHeight, permLevel, flags, 0.0f);
    }

    /** Encodes one 24-byte little-endian {@code MirroredPlayerExt} record including {@code fallDistance} at {@code +20}. */
    public static int encodePlayerExtRecord(
        byte[] dst,
        int off,
        long entityId,
        float exhaustion,
        float eyeHeight,
        int permLevel,
        int flags,
        float fallDistance
    ) {
        if (dst == null || off < 0 || dst.length - off < PLAYER_EXT_RECORD_BYTES || entityId == 0L) {
            return 0;
        }
        float cleanExh = Float.isFinite(exhaustion) && exhaustion >= 0.0f ? exhaustion : 0.0f;
        float cleanEye = Float.isFinite(eyeHeight) && eyeHeight >= 0.0f ? eyeHeight : 0.0f;
        float cleanFall = Float.isFinite(fallDistance) && fallDistance >= 0.0f ? fallDistance : 0.0f;
        int cleanPerm = Math.max(0, Math.min(4, permLevel));
        PlayerOpsCodec.putLe64(dst, off, entityId);
        PlayerOpsCodec.putLe32(dst, off + 8, Float.floatToRawIntBits(cleanExh));
        PlayerOpsCodec.putLe32(dst, off + 12, Float.floatToRawIntBits(cleanEye));
        dst[off + 16] = (byte) cleanPerm;
        dst[off + 17] = (byte) (flags & PLAYER_EXT_FLAG_MASK);
        PlayerOpsCodec.putLe16(dst, off + 18, 0);
        PlayerOpsCodec.putLe32(dst, off + 20, Float.floatToRawIntBits(cleanFall));
        return PLAYER_EXT_RECORD_BYTES;
    }

    /** Unknown or unavailable game mode discriminant ({@code 255}). */
    public static final int GAME_MODE_UNKNOWN = 255;
    /** Crosshair target kind: no hit / miss ({@code 0}). */
    public static final int TARGET_NONE = 0;
    /** Crosshair target kind: block hit ({@code 1}). */
    public static final int TARGET_BLOCK = 1;
    /** Crosshair target kind: entity hit ({@code 2}). */
    public static final int TARGET_ENTITY = 2;
    /** Sentinel face matching {@code prim.FACE_NONE} ({@code 255}). */
    public static final int FACE_NONE = 255;
    /** Maximum active status effects mirrored per player ({@code 64}). */
    public static final int PLAYER_MAX_EFFECTS = 64;
    /** Fixed little-endian byte size of one {@code PlayerVitals} payload ({@code 120}). */
    public static final int PLAYER_VITALS_BYTES = 120;
    /** Fixed little-endian byte size of one {@code MEM1} player vitals record ({@code 128}). */
    public static final int PLAYER_VITALS_RECORD_BYTES = 8 + PLAYER_VITALS_BYTES;
    /** Fixed little-endian byte size of one {@code ActiveEffect} record ({@code 16}). */
    public static final int PLAYER_EFFECT_BYTES = 16;
    /** Fixed little-endian byte size of one per-player {@code MEM1} effects entry header ({@code 12}). */
    public static final int PLAYER_EFFECTS_ENTRY_HEADER_BYTES = 12;
    /** Fixed little-endian byte size of one per-player {@code MEM1} mining entry header ({@code 20}). */
    public static final int PLAYER_MINING_ENTRY_HEADER_BYTES = 20;
    /** Fixed little-endian byte size of one sparse per-slot {@code MEM1} mining override ({@code 12}). */
    public static final int PLAYER_MINING_SLOT_BYTES = 12;

    /** Command opcode for setting a player inventory slot ({@code wire.CMD_SET_PLAYER_SLOT}). */
    public static final int CMD_SET_PLAYER_SLOT = 26;
    /** Command opcode for setting the cursor-carried stack ({@code wire.CMD_SET_CARRIED}). */
    public static final int CMD_SET_CARRIED = 27;
    /** Command opcode for dropping an item stack ({@code wire.CMD_DROP_ITEM}). */
    public static final int CMD_DROP_ITEM = 29;

    /**
     * Exact v2 payload size for {@link #CMD_SET_PLAYER_SLOT} ({@code abi_schema.blood}):
     * {@code slot_id:i32 @ 0, amount:i32 @ 4, item_hash:u64 @ 8, player_entity_id:u64 @ 16, meta_id:u32 @ 24}.
     */
    public static final int CMD_SET_PLAYER_SLOT_BYTES = 28;
    /**
     * Exact v2 payload size for {@link #CMD_SET_CARRIED} ({@code abi_schema.blood}):
     * {@code amount:i32 @ 0, meta_id:u32 @ 4, item_hash:u64 @ 8, player_entity_id:u64 @ 16}.
     */
    public static final int CMD_SET_CARRIED_BYTES = 24;
    /**
     * Exact v2 payload size for {@link #CMD_DROP_ITEM} ({@code abi_schema.blood}):
     * {@code amount:i32 @ 0, meta_id:u32 @ 4, item_hash:u64 @ 8, player_entity_id:u64 @ 16}.
     */
    public static final int CMD_DROP_ITEM_BYTES = 24;

    /**
     * Edge-triggered overflow reporter for player-mirror snapshots capped at {@link #MAX_PLAYERS}.
     *
     * <p>Emits one {@link #DIAG_PLAYER_MIRROR_FULL} {@code WARN} diagnostic when the observed
     * player count first exceeds {@link #MAX_PLAYERS}, one when a strictly higher peak is hit,
     * and one recovery summary when the count drops back to {@link #MAX_PLAYERS} or fewer.
     */
    public static final class OverflowTracker {
        private final String scope;
        private boolean overflowing;
        private int peakObserved;
        private long overflowTicks;

        /** Creates a tracker labeled with {@code scope} (for example {@code "server"} or {@code "client"}). */
        public OverflowTracker(String scope) {
            this.scope = Objects.requireNonNull(scope, "scope");
        }

        /**
         * Observes {@code observedCount} players, emits any edge-triggered
         * {@link #DIAG_PLAYER_MIRROR_FULL} {@code WARN} diagnostic to {@code diag} (when non-null),
         * and returns the clamped count in {@code [0, MAX_PLAYERS]}.
         */
        public int observe(int observedCount, HostDiagRing diag) {
            int total = Math.max(observedCount, 0);
            if (total > MAX_PLAYERS) {
                int omitted = total - MAX_PLAYERS;
                if (overflowTicks < Long.MAX_VALUE) {
                    overflowTicks++;
                }
                if (!overflowing) {
                    overflowing = true;
                    peakObserved = total;
                    if (diag != null) {
                        diag.warn(
                            DIAG_PLAYER_MIRROR_FULL,
                            "Player mirror full (" + scope + "): " + total + " players present, limit is "
                                + MAX_PLAYERS + " (omitting " + omitted
                                + "; omitted players are invisible to mods until count is "
                                + MAX_PLAYERS + " or fewer)"
                        );
                    }
                } else if (total > peakObserved) {
                    peakObserved = total;
                    if (diag != null) {
                        diag.warn(
                            DIAG_PLAYER_MIRROR_FULL,
                            "Player mirror full (" + scope + "): new peak " + total
                                + " players present, limit is " + MAX_PLAYERS
                                + " (omitting " + omitted + ", overflowTicks=" + overflowTicks + ")"
                        );
                    }
                }
                return MAX_PLAYERS;
            }
            if (overflowing) {
                int peak = peakObserved;
                int peakOmitted = peak - MAX_PLAYERS;
                long ticks = overflowTicks;
                overflowing = false;
                peakObserved = 0;
                overflowTicks = 0L;
                if (diag != null) {
                    diag.warn(
                        DIAG_PLAYER_MIRROR_FULL,
                        "Player mirror recovered (" + scope + "): " + total + "/" + MAX_PLAYERS
                            + " players mirrored (peak=" + peak + ", peakOmitted=" + peakOmitted
                            + ", overflowTicks=" + ticks + ")"
                    );
                }
            }
            return total;
        }

        /** Returns {@code true} while the most recent observation exceeded {@link #MAX_PLAYERS}. */
        public boolean isOverflowing() {
            return overflowing;
        }

        /** Returns the peak observed count during the active overflow episode, or {@code 0} when idle. */
        public int peakObserved() {
            return peakObserved;
        }

        /** Returns the number of overflowing observations during the active episode, or {@code 0} when idle. */
        public long overflowTicks() {
            return overflowTicks;
        }

        /** Clears active overflow state without emitting a recovery diagnostic (for world unload/disconnect). */
        public void reset() {
            overflowing = false;
            peakObserved = 0;
            overflowTicks = 0L;
        }
    }

    /** Resolves the maximum stack size for a canonical {@code item_hash}. */
    public interface ItemMaxStackResolver {
        /**
         * Returns the maximum stack size ({@code > 0}) for {@code itemHash}, or
         * {@code <= 0} if {@code itemHash} is unknown or air (rejected fail-closed).
         */
        int maxStackForItem(long itemHash);
    }

    /** Reusable zero-allocation slot buffer passed to {@link SlotReader}. */
    public static final class MutableSlot {
        long itemHash;
        int count;
        int maxStack;
        int metaId;

        MutableSlot() {
        }

        /** Clears this slot to empty. */
        public void clear() {
            itemHash = 0L;
            count = 0;
            maxStack = 0;
            metaId = ComponentInternBridge.META_ID_EMPTY;
        }

        /** Populates this slot with the given stack fields. */
        public void set(long itemHash, int count, int maxStack, int metaId) {
            this.itemHash = itemHash;
            this.count = count;
            this.maxStack = maxStack;
            this.metaId = metaId;
        }
    }

    /** Zero-allocation callback supplying each of a player's 42 slots ({@code 0..41}). */
    public interface SlotReader {
        /** Writes the current stack for {@code slot} into {@code out}. */
        void read(int slot, MutableSlot out);
    }

    /** Immutable normalized {@code MirrorStack} matching {@code world_mirror.MirrorStack}. */
    public static final class MirrorStack {
        /** Shared canonical empty stack constant. */
        public static final MirrorStack EMPTY = new MirrorStack(0L, 0, 0, 0);

        private final long itemHash;
        private final int count;
        private final int maxStack;
        private final int metaId;

        private MirrorStack(long itemHash, int count, int maxStack, int metaId) {
            this.itemHash = itemHash;
            this.count = count;
            this.maxStack = maxStack;
            this.metaId = metaId;
        }

        /** Returns a normalized {@code MirrorStack}. */
        public static MirrorStack of(long itemHash, int count, int maxStack, int metaId) {
            if (itemHash == 0L || count <= 0) {
                return EMPTY;
            }
            int ms = maxStack <= 0 ? DEFAULT_MAX_STACK : maxStack;
            return new MirrorStack(itemHash, count, ms, metaId);
        }

        /** Returns the canonical packed item identifier ({@code 0L} when empty). */
        public long itemHash() {
            return itemHash;
        }

        /** Returns the stack count ({@code 0} when empty). */
        public int count() {
            return count;
        }

        /** Returns the max stack size ({@code 0} when empty). */
        public int maxStack() {
            return maxStack;
        }

        /** Returns the unsigned 32-bit interned component {@code meta_id}. */
        public int metaId() {
            return metaId;
        }

        /** Returns {@code true} when this stack is empty. */
        public boolean isEmpty() {
            return itemHash == 0L || count <= 0;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof MirrorStack)) {
                return false;
            }
            MirrorStack other = (MirrorStack) o;
            return itemHash == other.itemHash
                    && count == other.count
                    && maxStack == other.maxStack
                    && metaId == other.metaId;
        }

        @Override
        public int hashCode() {
            int h = (int) (itemHash ^ (itemHash >>> 32));
            h = 31 * h + count;
            h = 31 * h + maxStack;
            h = 31 * h + metaId;
            return h;
        }
    }

    /** Immutable snapshot of a mirrored player's identity, pose, and {@code invGen}. */
    public static final class PlayerHeader {
        private final long entityId;
        private final long uuidHi;
        private final long uuidLo;
        private final String name;
        private final int dim;
        private final double x;
        private final double y;
        private final double z;
        private final float yaw;
        private final float pitch;
        private final int selectedSlot;
        private final int gameMode;
        private final int invGen;

        PlayerHeader(PlayerEntry e) {
            this.entityId = e.entityId;
            this.uuidHi = e.uuidHi;
            this.uuidLo = e.uuidLo;
            this.name = new String(e.name, 0, e.nameLen, StandardCharsets.UTF_8);
            this.dim = e.dim;
            this.x = e.x;
            this.y = e.y;
            this.z = e.z;
            this.yaw = e.yaw;
            this.pitch = e.pitch;
            this.selectedSlot = e.selectedSlot;
            this.gameMode = e.gameMode;
            this.invGen = e.invGen;
        }

        public long entityId() { return entityId; }
        public long uuidHi() { return uuidHi; }
        public long uuidLo() { return uuidLo; }
        public String name() { return name; }
        public int dim() { return dim; }
        public double x() { return x; }
        public double y() { return y; }
        public double z() { return z; }
        public float yaw() { return yaw; }
        public float pitch() { return pitch; }
        public int selectedSlot() { return selectedSlot; }
        public int gameMode() { return gameMode; }
        public int invGen() { return invGen; }
    }

    /** Predicate testing whether a non-empty {@code meta_id} must be rejected fail-closed. */
    @FunctionalInterface
    public interface IntMetaPredicate {
        /** Returns {@code true} when {@code metaId} is poisoned or otherwise disallowed. */
        boolean test(int metaId);
    }

    /** Failure reason for an incoming inventory command rejected fail-closed. */
    public enum RejectReason {
        NONE,
        UNSUPPORTED_OPCODE,
        INVALID_PAYLOAD_LENGTH,
        INVALID_PLAYER_ID,
        PLAYER_MISMATCH,
        UNKNOWN_PLAYER,
        INVALID_SLOT,
        EMPTY_DROP,
        UNKNOWN_ITEM,
        UNKNOWN_META_ID,
        POISONED_META_ID
    }

    /** Result of validating an incoming {@code CMD_SET_PLAYER_SLOT}, {@code CMD_SET_CARRIED}, or {@code CMD_DROP_ITEM}. */
    public static final class ValidatedCommand {
        private final RejectReason rejectReason;
        private final int opcode;
        private final long playerEntityId;
        private final int slot;
        private final long itemHash;
        private final int count;
        private final int maxStack;
        private final int metaId;
        private final byte[] canonicalMcp1;

        private ValidatedCommand(
                RejectReason rejectReason,
                int opcode,
                long playerEntityId,
                int slot,
                long itemHash,
                int count,
                int maxStack,
                int metaId,
                byte[] canonicalMcp1) {
            this.rejectReason = rejectReason;
            this.opcode = opcode;
            this.playerEntityId = playerEntityId;
            this.slot = slot;
            this.itemHash = itemHash;
            this.count = count;
            this.maxStack = maxStack;
            this.metaId = metaId;
            this.canonicalMcp1 = canonicalMcp1;
        }

        static ValidatedCommand rejected(RejectReason reason, int opcode) {
            return new ValidatedCommand(reason, opcode, 0L, -1, 0L, 0, 0, 0, null);
        }

        static ValidatedCommand accepted(
                int opcode,
                long playerEntityId,
                int slot,
                long itemHash,
                int count,
                int maxStack,
                int metaId,
                byte[] canonicalMcp1) {
            return new ValidatedCommand(
                    RejectReason.NONE, opcode, playerEntityId, slot, itemHash, count, maxStack, metaId, canonicalMcp1);
        }

        /** Returns {@code true} when the command passed every validation check. */
        public boolean isAccepted() {
            return rejectReason == RejectReason.NONE;
        }

        /** Returns {@link RejectReason#NONE} when accepted, or the specific failure reason. */
        public RejectReason rejectReason() {
            return rejectReason;
        }

        public int opcode() { return opcode; }
        public long playerEntityId() { return playerEntityId; }
        /** Target slot: {@code 0..40} for {@code CMD_SET_PLAYER_SLOT}, {@code 41} for {@code CMD_SET_CARRIED}, {@code -1} for {@code CMD_DROP_ITEM}. */
        public int slot() { return slot; }
        public long itemHash() { return itemHash; }
        /** Clamped count in {@code 0..maxStack}. */
        public int count() { return count; }
        public int maxStack() { return maxStack; }
        public int metaId() { return metaId; }
        public boolean isEmptyStack() { return itemHash == 0L || count <= 0; }

        /** Returns a copy of the resolved canonical {@code "MCP1"} bytes, or {@code null} when rejected. */
        public byte[] canonicalMcp1() {
            return canonicalMcp1 == null ? null : Arrays.copyOf(canonicalMcp1, canonicalMcp1.length);
        }
    }

    static final class PlayerEntry {
        long entityId;
        long regId;
        long uuidHi;
        long uuidLo;
        final byte[] name = new byte[PLAYER_NAME_MAX_BYTES];
        int nameLen;
        int dim;
        double x;
        double y;
        double z;
        float yaw;
        float pitch;
        int selectedSlot;
        int gameMode;
        int invGen;
        boolean invDirty;
        final long[] itemHash = new long[PLAYER_TOTAL_SLOTS];
        final int[] count = new int[PLAYER_TOTAL_SLOTS];
        final int[] maxStack = new int[PLAYER_TOTAL_SLOTS];
        final int[] metaId = new int[PLAYER_TOTAL_SLOTS];

        void clear() {
            entityId = 0L;
            regId = 0L;
            uuidHi = 0L;
            uuidLo = 0L;
            Arrays.fill(name, (byte) 0);
            nameLen = 0;
            dim = 0;
            x = 0.0;
            y = 0.0;
            z = 0.0;
            yaw = 0.0f;
            pitch = 0.0f;
            selectedSlot = 0;
            gameMode = GAME_MODE_SURVIVAL;
            invGen = 0;
            invDirty = false;
            Arrays.fill(itemHash, 0L);
            Arrays.fill(count, 0);
            Arrays.fill(maxStack, 0);
            Arrays.fill(metaId, 0);
        }
    }

    private PlayerEntry[] players = new PlayerEntry[DEFAULT_PLAYER_CAP];
    private long[] tableKey = new long[DEFAULT_PLAYER_CAP * 2];
    private short[] tableDense = new short[DEFAULT_PLAYER_CAP * 2];
    private boolean[] tableUsed = new boolean[DEFAULT_PLAYER_CAP * 2];
    private int tableMask = (DEFAULT_PLAYER_CAP * 2) - 1;
    private final MutableSlot scratchSlot = new MutableSlot();
    private final long[] stagedItemHash = new long[PLAYER_TOTAL_SLOTS];
    private final int[] stagedCount = new int[PLAYER_TOTAL_SLOTS];
    private final int[] stagedMaxStack = new int[PLAYER_TOTAL_SLOTS];
    private final int[] stagedMetaId = new int[PLAYER_TOTAL_SLOTS];
    private HostDiagRing diagRing;
    private boolean scanning;
    private long nextRegistrationId;
    private int playerCount;
    private long droppedCount;
    private long episodeDropped;
    private boolean insertOverflowing;

    /** Creates an empty {@code PlayerInvSync} starting at {@link #DEFAULT_PLAYER_CAP} ({@code 64}) slots. */
    public PlayerInvSync() {
        for (int i = 0; i < DEFAULT_PLAYER_CAP; i++) {
            players[i] = new PlayerEntry();
        }
    }

    /** Attaches an optional diagnostic ring for edge-triggered {@link #DIAG_PLAYER_MIRROR_FULL} warnings. */
    public void setDiagnostics(HostDiagRing diagRing) {
        this.diagRing = diagRing;
    }

    /** Returns the number of currently tracked players ({@code 0..MAX_PLAYERS}). */
    public int playerCount() {
        return playerCount;
    }

    /** Returns the currently allocated dense player slot capacity ({@code DEFAULT_PLAYER_CAP..MAX_PLAYERS}). */
    public int capacity() {
        return players.length;
    }

    /** Returns the cumulative number of player insertions rejected at {@link #MAX_PLAYERS}. */
    public long droppedCount() {
        return droppedCount;
    }

    /** Returns {@code true} when an insertion was rejected at {@link #MAX_PLAYERS} and no slot has opened since. */
    public boolean isOverflowing() {
        return insertOverflowing;
    }

    /** Returns {@code true} when {@code playerEntityId} is currently tracked. */
    public boolean hasPlayer(long playerEntityId) {
        return findTableSlot(playerEntityId) >= 0;
    }

    /** Registers {@code playerEntityId} with zeroed metadata if absent. */
    public boolean registerPlayer(long playerEntityId) {
        if (playerEntityId == 0L) {
            return false;
        }
        return findTableSlot(playerEntityId) >= 0 || obtainDense(playerEntityId) >= 0;
    }

    /**
     * Inserts or updates a player's identity and pose keyed by {@code entityId}.
     * Preserves existing 42 inventory slots and {@code invGen} on updates.
     * Rejects {@code entityId == 0L}, non-finite pose values, or a 257th player.
     */
    public boolean upsertPlayer(
            long entityId,
            long uuidHi,
            long uuidLo,
            String name,
            int dim,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            int selectedSlot,
            int gameMode) {
        if (entityId == 0L || !poseFinite(x, y, z, yaw, pitch)) {
            return false;
        }
        int dense = obtainDense(entityId);
        if (dense < 0) {
            return false;
        }
        PlayerEntry e = players[dense];
        e.uuidHi = uuidHi;
        e.uuidLo = uuidLo;
        e.dim = dim;
        e.x = x;
        e.y = y;
        e.z = z;
        e.yaw = yaw;
        e.pitch = pitch;
        e.selectedSlot = clampSelectedSlot(selectedSlot);
        e.gameMode = clampGameMode(gameMode);
        setNameBytes(e, name);
        return true;
    }

    /** Removes only {@code playerEntityId}. Returns {@code true} if present. */
    public boolean removePlayer(long playerEntityId) {
        int ti = findTableSlot(playerEntityId);
        if (ti < 0) {
            return false;
        }
        removeDense(tableDense[ti] & 0xFFFF);
        return true;
    }

    /** Removes all players in dimension {@code dim} and returns how many were removed. */
    public int clearPlayersDim(int dim) {
        int removed = 0;
        int i = 0;
        while (i < playerCount) {
            if (players[i].dim == dim) {
                removeDense(i);
                removed++;
            } else {
                i++;
            }
        }
        return removed;
    }

    /** Clears all mirrored players while retaining pre-allocated storage. */
    public void clearAll() {
        Arrays.fill(tableUsed, false);
        Arrays.fill(tableKey, 0L);
        Arrays.fill(tableDense, (short) 0);
        for (int i = 0; i < playerCount; i++) {
            players[i].clear();
        }
        playerCount = 0;
        insertOverflowing = false;
        episodeDropped = 0L;
    }

    /** Returns an immutable snapshot of {@code playerEntityId}'s header, or {@code null} if absent. */
    public PlayerHeader getPlayerHeader(long playerEntityId) {
        int ti = findTableSlot(playerEntityId);
        return ti < 0 ? null : new PlayerHeader(players[tableDense[ti] & 0xFFFF]);
    }

    /** Returns {@code playerEntityId}'s current {@code invGen} ({@code 0} if absent or unchanged). */
    public int getInvGen(long playerEntityId) {
        int ti = findTableSlot(playerEntityId);
        return ti < 0 ? 0 : players[tableDense[ti] & 0xFFFF].invGen;
    }

    /** Returns {@code true} if {@code playerEntityId}'s inventory has changed since the last clear. */
    public boolean isInvDirty(long playerEntityId) {
        int ti = findTableSlot(playerEntityId);
        return ti >= 0 && players[tableDense[ti] & 0xFFFF].invDirty;
    }

    /** Clears the dirty flag for {@code playerEntityId}. */
    public void clearInvDirty(long playerEntityId) {
        int ti = findTableSlot(playerEntityId);
        if (ti >= 0) {
            players[tableDense[ti] & 0xFFFF].invDirty = false;
        }
    }

    /** Returns slot {@code slot} ({@code 0..41}) for {@code playerEntityId}, or {@code null} if absent/out of range. */
    public MirrorStack getSlot(long playerEntityId, int slot) {
        if (slot < 0 || slot >= PLAYER_TOTAL_SLOTS) {
            return null;
        }
        int ti = findTableSlot(playerEntityId);
        if (ti < 0) {
            return null;
        }
        PlayerEntry e = players[tableDense[ti] & 0xFFFF];
        return MirrorStack.of(e.itemHash[slot], e.count[slot], e.maxStack[slot], e.metaId[slot]);
    }

    /** Returns the cursor-carried stack (slot {@code 41}) for {@code playerEntityId}, or {@code null} if absent. */
    public MirrorStack getCarried(long playerEntityId) {
        return getSlot(playerEntityId, PLAYER_CARRIED_SLOT);
    }

    /**
     * Updates one slot ({@code 0..41}) for {@code playerEntityId}, bumping
     * {@code invGen} and marking dirty only if the normalized stack differs in
     * {@code itemHash}, {@code count}, {@code maxStack}, or {@code metaId}.
     *
     * @return {@code true} when the slot changed and {@code invGen} was bumped
     */
    public boolean syncSlot(long playerEntityId, int slot, long itemHash, int count, int maxStack, int metaId) {
        if (slot < 0 || slot >= PLAYER_TOTAL_SLOTS) {
            return false;
        }
        int ti = findTableSlot(playerEntityId);
        if (ti < 0) {
            return false;
        }
        PlayerEntry e = players[tableDense[ti] & 0xFFFF];
        if (!diffAndStoreSlot(e, slot, itemHash, count, maxStack, metaId)) {
            return false;
        }
        e.invGen = nextInvGen(e.invGen);
        e.invDirty = true;
        return true;
    }

    /**
     * Diffs all 42 slots ({@code 0..41}) for {@code playerEntityId} using
     * {@code reader} with zero allocations. Stages all 42 reads in reusable
     * storage before updating the mirror, so if {@code reader} throws mid-scan
     * the mirrored slots, {@code invGen}, and dirty flag remain unchanged.
     * If {@code reader} removes or replaces the target player mid-scan, the
     * staged values are discarded and {@code false} is returned without
     * mutating any entry. Bumps {@code invGen} at most once per call, and only
     * when at least one slot changed (including {@code metaId}).
     *
     * @return {@code true} when at least one slot changed
     */
    public boolean syncInventory(long playerEntityId, SlotReader reader) {
        Objects.requireNonNull(reader, "reader");
        if (this.scanning) {
            throw new IllegalStateException("re-entrant syncInventory scan is not allowed");
        }
        int ti = findTableSlot(playerEntityId);
        if (ti < 0) {
            return false;
        }
        PlayerEntry e = players[tableDense[ti] & 0xFFFF];
        long startRegId = e.regId;
        MutableSlot scratch = this.scratchSlot;
        long[] sHash = this.stagedItemHash;
        int[] sCount = this.stagedCount;
        int[] sMax = this.stagedMaxStack;
        int[] sMeta = this.stagedMetaId;
        this.scanning = true;
        try {
            for (int s = 0; s < PLAYER_TOTAL_SLOTS; s++) {
                scratch.clear();
                reader.read(s, scratch);
                sHash[s] = scratch.itemHash;
                sCount[s] = scratch.count;
                sMax[s] = scratch.maxStack;
                sMeta[s] = scratch.metaId;
            }
            if (e.entityId != playerEntityId || e.regId != startRegId) {
                return false;
            }
            boolean changed = false;
            for (int s = 0; s < PLAYER_TOTAL_SLOTS; s++) {
                if (diffAndStoreSlot(e, s, sHash[s], sCount[s], sMax[s], sMeta[s])) {
                    changed = true;
                }
            }
            if (changed) {
                e.invGen = nextInvGen(e.invGen);
                e.invDirty = true;
            }
            return changed;
        } finally {
            this.scanning = false;
        }
    }

    /** Copies up to {@code outIds.length} active player entity IDs into {@code outIds}. */
    public int listPlayerIds(long[] outIds) {
        Objects.requireNonNull(outIds, "outIds");
        int take = playerCount < outIds.length ? playerCount : outIds.length;
        for (int i = 0; i < take; i++) {
            outIds[i] = players[i].entityId;
        }
        return take;
    }

    /**
     * Encodes the 42-slot ({@code 1,008}-byte) little-endian inventory snapshot
     * for {@code playerEntityId} matching {@code world_mirror.decode_player_inv_snapshot}.
     *
     * @return {@link #PLAYER_INV_SNAPSHOT_BYTES}, or {@code 0} if absent or buffer too small
     */
    public int encodeInventorySnapshot(long playerEntityId, byte[] dst, int off) {
        if (dst == null || off < 0 || off > dst.length || dst.length - off < PLAYER_INV_SNAPSHOT_BYTES) {
            return 0;
        }
        int ti = findTableSlot(playerEntityId);
        if (ti < 0) {
            return 0;
        }
        writeInventorySlots(players[tableDense[ti] & 0xFFFF], dst, off);
        return PLAYER_INV_SNAPSHOT_BYTES;
    }

    /**
     * Encodes a little-endian {@code PlayerSnapshot} ({@code 136} bytes without
     * inventory, {@code 1,144} bytes with inventory) matching
     * {@code world_mirror.encode_player_snapshot}.
     *
     * @return bytes written, or {@code 0} if absent or buffer too small
     */
    public int encodePlayerSnapshot(long playerEntityId, boolean includeInv, byte[] dst, int off) {
        int need = includeInv ? PLAYER_SNAPSHOT_FULL_BYTES : PLAYER_SNAPSHOT_HEADER_BYTES;
        if (dst == null || off < 0 || off > dst.length || dst.length - off < need) {
            return 0;
        }
        int ti = findTableSlot(playerEntityId);
        if (ti < 0) {
            return 0;
        }
        PlayerEntry e = players[tableDense[ti] & 0xFFFF];
        int nlen = e.nameLen;
        if (nlen > PLAYER_NAME_MAX_BYTES) {
            nlen = PLAYER_NAME_MAX_BYTES;
        }
        ComponentInternBridge.putI64Le(dst, off + 0, e.entityId);
        ComponentInternBridge.putI64Le(dst, off + 8, e.uuidHi);
        ComponentInternBridge.putI64Le(dst, off + 16, e.uuidLo);
        ComponentInternBridge.putI64Le(dst, off + 24, Double.doubleToRawLongBits(e.x));
        ComponentInternBridge.putI64Le(dst, off + 32, Double.doubleToRawLongBits(e.y));
        ComponentInternBridge.putI64Le(dst, off + 40, Double.doubleToRawLongBits(e.z));
        ComponentInternBridge.putI32Le(dst, off + 48, Float.floatToRawIntBits(e.yaw));
        ComponentInternBridge.putI32Le(dst, off + 52, Float.floatToRawIntBits(e.pitch));
        ComponentInternBridge.putI32Le(dst, off + 56, e.dim);
        ComponentInternBridge.putI32Le(dst, off + 60, e.invGen);
        dst[off + 64] = (byte) clampSelectedSlot(e.selectedSlot);
        dst[off + 65] = (byte) clampGameMode(e.gameMode);
        dst[off + 66] = (byte) nlen;
        dst[off + 67] = (byte) (includeInv ? PLAYER_SNAP_HAS_INV : 0);
        for (int i = 0; i < PLAYER_NAME_MAX_BYTES; i++) {
            dst[off + 68 + i] = i < nlen ? e.name[i] : 0;
        }
        ComponentInternBridge.putI32Le(dst, off + 132, 0);
        if (includeInv) {
            writeInventorySlots(e, dst, off + PLAYER_SNAPSHOT_HEADER_BYTES);
        }
        return need;
    }

    /**
     * Decodes a little-endian {@code PlayerSnapshot} matching
     * {@code world_mirror.decode_player_snapshot_at} and upserts the player.
     */
    public boolean decodePlayerSnapshot(byte[] src, int off, int len) {
        if (src == null || !ComponentInternBridge.rangeValid(src, off, len)) {
            return false;
        }
        if (len < PLAYER_SNAPSHOT_HEADER_BYTES) {
            return false;
        }
        long entityId = ComponentInternBridge.getI64Le(src, off + 0);
        if (entityId == 0L) {
            return false;
        }
        long uuidHi = ComponentInternBridge.getI64Le(src, off + 8);
        long uuidLo = ComponentInternBridge.getI64Le(src, off + 16);
        double x = Double.longBitsToDouble(ComponentInternBridge.getI64Le(src, off + 24));
        double y = Double.longBitsToDouble(ComponentInternBridge.getI64Le(src, off + 32));
        double z = Double.longBitsToDouble(ComponentInternBridge.getI64Le(src, off + 40));
        float yaw = Float.intBitsToFloat(ComponentInternBridge.getI32Le(src, off + 48));
        float pitch = Float.intBitsToFloat(ComponentInternBridge.getI32Le(src, off + 52));
        if (!poseFinite(x, y, z, yaw, pitch)) {
            return false;
        }
        int dim = ComponentInternBridge.getI32Le(src, off + 56);
        int invGen = ComponentInternBridge.getI32Le(src, off + 60);
        int rawSel = src[off + 64] & 0xFF;
        int rawGm = src[off + 65] & 0xFF;
        int rawNlen = src[off + 66] & 0xFF;
        if (rawNlen > PLAYER_NAME_MAX_BYTES) {
            rawNlen = PLAYER_NAME_MAX_BYTES;
        }
        int flags = src[off + 67] & 0xFF;
        boolean hasInv = (flags & PLAYER_SNAP_HAS_INV) != 0;
        if (hasInv && len < PLAYER_SNAPSHOT_FULL_BYTES) {
            return false;
        }
        int validNlen = clampUtf8Prefix(src, off + 68, rawNlen);

        boolean isNew = findTableSlot(entityId) < 0;
        int dense = obtainDense(entityId);
        if (dense < 0) {
            return false;
        }
        PlayerEntry e = players[dense];
        e.uuidHi = uuidHi;
        e.uuidLo = uuidLo;
        e.dim = dim;
        e.x = x;
        e.y = y;
        e.z = z;
        e.yaw = yaw;
        e.pitch = pitch;
        e.selectedSlot = clampSelectedSlot(rawSel);
        e.gameMode = clampGameMode(rawGm);
        e.nameLen = validNlen;
        for (int i = 0; i < PLAYER_NAME_MAX_BYTES; i++) {
            e.name[i] = i < validNlen ? src[off + 68 + i] : 0;
        }
        if (hasInv && (isNew || invGen == 0 || e.invGen != invGen)) {
            int invOff = off + PLAYER_SNAPSHOT_HEADER_BYTES;
            for (int s = 0; s < PLAYER_TOTAL_SLOTS; s++) {
                int so = invOff + s * PLAYER_SLOT_BYTES;
                long ih = ComponentInternBridge.getI64Le(src, so + 0);
                int cnt = ComponentInternBridge.getI32Le(src, so + 8);
                int ms = ComponentInternBridge.getI32Le(src, so + 12);
                int mid = ComponentInternBridge.getI32Le(src, so + 16);
                diffAndStoreSlot(e, s, ih, cnt, ms, mid);
            }
            e.invGen = invGen;
        }
        return true;
    }

    /**
     * Validates an incoming v2 {@code CMD_SET_PLAYER_SLOT}, {@code CMD_SET_CARRIED},
     * or {@code CMD_DROP_ITEM} payload against a tracked player in this mirror.
     */
    public ValidatedCommand validateCommandForTrackedPlayer(
            int opcode,
            long targetPlayerEntityId,
            byte[] payload,
            int off,
            int len,
            ComponentInternBridge bridge,
            ItemMaxStackResolver maxStackResolver) {
        return validateCommandForTrackedPlayer(
                opcode, targetPlayerEntityId, payload, off, len, bridge, maxStackResolver, null);
    }

    /**
     * Validates an incoming inventory command for a currently tracked player, optionally rejecting
     * non-empty {@code meta_id} values matched by {@code poisonedFilter} with
     * {@link RejectReason#POISONED_META_ID} before querying {@code bridge}.
     */
    public ValidatedCommand validateCommandForTrackedPlayer(
            int opcode,
            long targetPlayerEntityId,
            byte[] payload,
            int off,
            int len,
            ComponentInternBridge bridge,
            ItemMaxStackResolver maxStackResolver,
            IntMetaPredicate poisonedFilter) {
        if (targetPlayerEntityId == 0L) {
            return ValidatedCommand.rejected(RejectReason.INVALID_PLAYER_ID, opcode);
        }
        if (!hasPlayer(targetPlayerEntityId)) {
            return ValidatedCommand.rejected(RejectReason.UNKNOWN_PLAYER, opcode);
        }
        return validateCommand(
                opcode, targetPlayerEntityId, payload, off, len, bridge, maxStackResolver, poisonedFilter);
    }

    /**
     * Validates an incoming v2 {@code CMD_SET_PLAYER_SLOT} (28 B),
     * {@code CMD_SET_CARRIED} (24 B), or {@code CMD_DROP_ITEM} (24 B) payload.
     *
     * <p>Verifies exact payload length, confirms {@code player_entity_id} is
     * non-zero and equals {@code targetPlayerEntityId}, checks slot bounds
     * ({@code 0..40} for {@code CMD_SET_PLAYER_SLOT}), clamps stack counts to
     * {@code 0..maxStack}, and resolves {@code meta_id} via {@code bridge}. Any
     * unknown {@code meta_id} on a non-empty stack is rejected fail-closed with
     * {@link RejectReason#UNKNOWN_META_ID} instead of stripping components.
     */
    public static ValidatedCommand validateCommand(
            int opcode,
            long targetPlayerEntityId,
            byte[] payload,
            int off,
            int len,
            ComponentInternBridge bridge,
            ItemMaxStackResolver maxStackResolver) {
        return validateCommand(
                opcode, targetPlayerEntityId, payload, off, len, bridge, maxStackResolver, null);
    }

    /**
     * Validates an incoming v2 {@code CMD_SET_PLAYER_SLOT}, {@code CMD_SET_CARRIED}, or
     * {@code CMD_DROP_ITEM} payload, optionally rejecting non-empty {@code meta_id} values matched
     * by {@code poisonedFilter} with {@link RejectReason#POISONED_META_ID} before calling
     * {@link ComponentInternBridge#lookupBytes(int)}.
     */
    public static ValidatedCommand validateCommand(
            int opcode,
            long targetPlayerEntityId,
            byte[] payload,
            int off,
            int len,
            ComponentInternBridge bridge,
            ItemMaxStackResolver maxStackResolver,
            IntMetaPredicate poisonedFilter) {
        if (targetPlayerEntityId == 0L) {
            return ValidatedCommand.rejected(RejectReason.INVALID_PLAYER_ID, opcode);
        }
        if (opcode != CMD_SET_PLAYER_SLOT && opcode != CMD_SET_CARRIED && opcode != CMD_DROP_ITEM) {
            return ValidatedCommand.rejected(RejectReason.UNSUPPORTED_OPCODE, opcode);
        }
        int expectedLen = opcode == CMD_SET_PLAYER_SLOT
                ? CMD_SET_PLAYER_SLOT_BYTES
                : (opcode == CMD_SET_CARRIED ? CMD_SET_CARRIED_BYTES : CMD_DROP_ITEM_BYTES);
        if (payload == null || !ComponentInternBridge.rangeValid(payload, off, len) || len != expectedLen) {
            return ValidatedCommand.rejected(RejectReason.INVALID_PAYLOAD_LENGTH, opcode);
        }

        final int slot;
        final int amount;
        final long itemHash;
        final long cmdPlayerId;
        final int metaId;
        if (opcode == CMD_SET_PLAYER_SLOT) {
            slot = ComponentInternBridge.getI32Le(payload, off + 0);
            amount = ComponentInternBridge.getI32Le(payload, off + 4);
            itemHash = ComponentInternBridge.getI64Le(payload, off + 8);
            cmdPlayerId = ComponentInternBridge.getI64Le(payload, off + 16);
            metaId = ComponentInternBridge.getI32Le(payload, off + 24);
        } else {
            amount = ComponentInternBridge.getI32Le(payload, off + 0);
            metaId = ComponentInternBridge.getI32Le(payload, off + 4);
            itemHash = ComponentInternBridge.getI64Le(payload, off + 8);
            cmdPlayerId = ComponentInternBridge.getI64Le(payload, off + 16);
            slot = opcode == CMD_SET_CARRIED ? PLAYER_CARRIED_SLOT : -1;
        }

        if (cmdPlayerId == 0L) {
            return ValidatedCommand.rejected(RejectReason.INVALID_PLAYER_ID, opcode);
        }
        if (cmdPlayerId != targetPlayerEntityId) {
            return ValidatedCommand.rejected(RejectReason.PLAYER_MISMATCH, opcode);
        }
        if (opcode == CMD_SET_PLAYER_SLOT && (slot < 0 || slot >= PLAYER_INV_SLOTS)) {
            return ValidatedCommand.rejected(RejectReason.INVALID_SLOT, opcode);
        }

        if (amount <= 0 || itemHash == 0L) {
            if (opcode == CMD_DROP_ITEM) {
                return ValidatedCommand.rejected(RejectReason.EMPTY_DROP, opcode);
            }
            return ValidatedCommand.accepted(
                    opcode,
                    cmdPlayerId,
                    slot,
                    0L,
                    0,
                    0,
                    ComponentInternBridge.META_ID_EMPTY,
                    ComponentInternBridge.emptyPatchBytes());
        }

        int maxStack = maxStackResolver == null ? DEFAULT_MAX_STACK : maxStackResolver.maxStackForItem(itemHash);
        if (maxStack <= 0) {
            return ValidatedCommand.rejected(RejectReason.UNKNOWN_ITEM, opcode);
        }
        int clamped = amount > maxStack ? maxStack : amount;

        final byte[] canonical;
        if (metaId == ComponentInternBridge.META_ID_EMPTY) {
            canonical = ComponentInternBridge.emptyPatchBytes();
        } else {
            if (poisonedFilter != null && poisonedFilter.test(metaId)) {
                return ValidatedCommand.rejected(RejectReason.POISONED_META_ID, opcode);
            }
            if (bridge == null) {
                return ValidatedCommand.rejected(RejectReason.UNKNOWN_META_ID, opcode);
            }
            canonical = bridge.lookupBytes(metaId);
            if (canonical == null) {
                return ValidatedCommand.rejected(RejectReason.UNKNOWN_META_ID, opcode);
            }
        }
        return ValidatedCommand.accepted(opcode, cmdPlayerId, slot, itemHash, clamped, maxStack, metaId, canonical);
    }

    /** Convenience overload of {@link #validateCommand} with a fixed {@code maxStack}. */
    public static ValidatedCommand validateCommand(
            int opcode,
            long targetPlayerEntityId,
            byte[] payload,
            int off,
            int len,
            ComponentInternBridge bridge,
            final int maxStack) {
        return validateCommand(
                opcode,
                targetPlayerEntityId,
                payload,
                off,
                len,
                bridge,
                new ItemMaxStackResolver() {
                    @Override
                    public int maxStackForItem(long itemHash) {
                        return maxStack;
                    }
                });
    }

    /**
     * Applies an already-accepted {@link ValidatedCommand} to the matching
     * player's mirror entry (never touching any other player).
     *
     * <p>For {@link #CMD_SET_PLAYER_SLOT} and {@link #CMD_SET_CARRIED}, updates
     * only the target slot and bumps {@code invGen} if it changed. For
     * {@link #CMD_DROP_ITEM}, leaves inventory slots unchanged (the caller
     * spawns the world item entity).
     *
     * @return {@code true} if the command was accepted and the player is tracked
     */
    public boolean applyCommandToMirror(ValidatedCommand cmd) {
        if (cmd == null || !cmd.isAccepted()) {
            return false;
        }
        if (!hasPlayer(cmd.playerEntityId())) {
            return false;
        }
        if (cmd.opcode() == CMD_SET_PLAYER_SLOT || cmd.opcode() == CMD_SET_CARRIED) {
            syncSlot(cmd.playerEntityId(), cmd.slot(), cmd.itemHash(), cmd.count(), cmd.maxStack(), cmd.metaId());
        }
        return true;
    }

    /** Encodes a v2 28-byte {@link #CMD_SET_PLAYER_SLOT} payload. */
    public static byte[] encodeSetPlayerSlotCmd(
            int slotId, int amount, long itemHash, long playerEntityId, int metaId) {
        byte[] out = new byte[CMD_SET_PLAYER_SLOT_BYTES];
        ComponentInternBridge.putI32Le(out, 0, slotId);
        ComponentInternBridge.putI32Le(out, 4, amount);
        ComponentInternBridge.putI64Le(out, 8, itemHash);
        ComponentInternBridge.putI64Le(out, 16, playerEntityId);
        ComponentInternBridge.putI32Le(out, 24, metaId);
        return out;
    }

    /** Encodes a v2 24-byte {@link #CMD_SET_CARRIED} payload. */
    public static byte[] encodeSetCarriedCmd(int amount, int metaId, long itemHash, long playerEntityId) {
        return encodeCarriedOrDropCmd(amount, metaId, itemHash, playerEntityId);
    }

    /** Encodes a v2 24-byte {@link #CMD_DROP_ITEM} payload. */
    public static byte[] encodeDropItemCmd(int amount, int metaId, long itemHash, long playerEntityId) {
        return encodeCarriedOrDropCmd(amount, metaId, itemHash, playerEntityId);
    }

    private static byte[] encodeCarriedOrDropCmd(int amount, int metaId, long itemHash, long playerEntityId) {
        byte[] out = new byte[CMD_SET_CARRIED_BYTES];
        ComponentInternBridge.putI32Le(out, 0, amount);
        ComponentInternBridge.putI32Le(out, 4, metaId);
        ComponentInternBridge.putI64Le(out, 8, itemHash);
        ComponentInternBridge.putI64Le(out, 16, playerEntityId);
        return out;
    }

    /** Encodes one 24-byte normalized {@code MirrorStack} into {@code dst} at {@code off}. */
    public static boolean encodeStackLe(
            byte[] dst, int off, long itemHash, int count, int maxStack, int metaId) {
        if (dst == null || off < 0 || off > dst.length || dst.length - off < PLAYER_SLOT_BYTES) {
            return false;
        }
        if (itemHash == 0L || count <= 0) {
            ComponentInternBridge.putI64Le(dst, off + 0, 0L);
            ComponentInternBridge.putI32Le(dst, off + 8, 0);
            ComponentInternBridge.putI32Le(dst, off + 12, 0);
            ComponentInternBridge.putI32Le(dst, off + 16, 0);
        } else {
            int ms = maxStack <= 0 ? DEFAULT_MAX_STACK : maxStack;
            ComponentInternBridge.putI64Le(dst, off + 0, itemHash);
            ComponentInternBridge.putI32Le(dst, off + 8, count);
            ComponentInternBridge.putI32Le(dst, off + 12, ms);
            ComponentInternBridge.putI32Le(dst, off + 16, metaId);
        }
        ComponentInternBridge.putI32Le(dst, off + 20, 0);
        return true;
    }

    /** Decodes one 24-byte normalized {@code MirrorStack} from {@code src} at {@code off}. */
    public static MirrorStack decodeStackLe(byte[] src, int off) {
        if (src == null || off < 0 || off > src.length || src.length - off < PLAYER_SLOT_BYTES) {
            return MirrorStack.EMPTY;
        }
        long ih = ComponentInternBridge.getI64Le(src, off + 0);
        int cnt = ComponentInternBridge.getI32Le(src, off + 8);
        int ms = ComponentInternBridge.getI32Le(src, off + 12);
        int mid = ComponentInternBridge.getI32Le(src, off + 16);
        return MirrorStack.of(ih, cnt, ms, mid);
    }

    /** Returns the next monotonic non-zero {@code invGen} (skips {@code 0} on {@code u32} wrap). */
    public static int nextInvGen(int current) {
        int next = current + 1;
        return next == 0 ? 1 : next;
    }

    private static void writeInventorySlots(PlayerEntry e, byte[] dst, int off) {
        for (int s = 0; s < PLAYER_TOTAL_SLOTS; s++) {
            encodeStackLe(dst, off + s * PLAYER_SLOT_BYTES, e.itemHash[s], e.count[s], e.maxStack[s], e.metaId[s]);
        }
    }

    private static boolean diffAndStoreSlot(
            PlayerEntry e, int slot, long itemHash, int count, int maxStack, int metaId) {
        long nh;
        int nc;
        int nms;
        int nmid;
        if (itemHash == 0L || count <= 0) {
            nh = 0L;
            nc = 0;
            nms = 0;
            nmid = ComponentInternBridge.META_ID_EMPTY;
        } else {
            nh = itemHash;
            nc = count;
            nms = maxStack <= 0 ? DEFAULT_MAX_STACK : maxStack;
            nmid = metaId;
        }
        if (e.itemHash[slot] == nh
                && e.count[slot] == nc
                && e.maxStack[slot] == nms
                && e.metaId[slot] == nmid) {
            return false;
        }
        e.itemHash[slot] = nh;
        e.count[slot] = nc;
        e.maxStack[slot] = nms;
        e.metaId[slot] = nmid;
        return true;
    }

    /**
     * Encodes one length-prefixed {@code MEM1} player profile name record
     * ({@code name_len: u8} in {@code 0..=64} followed by {@code name_len} valid UTF-8 bytes)
     * into {@code dst} at {@code off}. Lone UTF-16 surrogates are stripped and names longer than
     * {@link #PLAYER_NAME_MAX_BYTES} are clamped on a UTF-8 code-point boundary.
     *
     * @return bytes written ({@code 1..=65}), or {@code 0} if {@code dst} cannot hold the record
     */
    public static int encodePlayerName(String name, byte[] dst, int off) {
        if (dst == null || off < 0 || off >= dst.length) {
            return 0;
        }
        if (name == null || name.isEmpty()) {
            dst[off] = 0;
            return 1;
        }
        String sanitized = ComponentInternBridge.hasLoneSurrogate(name) ? stripLoneSurrogates(name) : name;
        byte[] raw = sanitized.getBytes(StandardCharsets.UTF_8);
        int nlen = clampUtf8Prefix(raw, 0, raw.length);
        int need = 1 + nlen;
        if (dst.length - off < need) {
            return 0;
        }
        dst[off] = (byte) nlen;
        if (nlen > 0) {
            System.arraycopy(raw, 0, dst, off + 1, nlen);
        }
        return need;
    }

    /**
     * Encodes one 128-byte little-endian {@code MEM1} player vitals trailer record
     * ({@code entity_id: u64} + 120-byte {@code PlayerVitals}) into {@code dst} at {@code off}.
     * Clamps negative {@code food}/{@code armor} to {@code 0} and normalizes out-of-range
     * {@code gameMode}, {@code targetKind}, and {@code targetFace} discriminants.
     *
     * @return {@link #PLAYER_VITALS_RECORD_BYTES} ({@code 128}), or {@code 0} if {@code dst} cannot hold it
     */
    public static int encodePlayerVitalsRecord(
        byte[] dst,
        int off,
        long entityId,
        float health,
        float maxHealth,
        float absorption,
        int food,
        float saturation,
        int air,
        int maxAir,
        int armor,
        double vx,
        double vy,
        double vz,
        int flags,
        int gameMode,
        long vehicleId,
        int targetKind,
        double targetX,
        double targetY,
        double targetZ,
        int targetBx,
        int targetBy,
        int targetBz,
        int targetFace,
        long targetEntityId
    ) {
        if (dst == null || off < 0 || dst.length - off < PLAYER_VITALS_RECORD_BYTES) {
            return 0;
        }
        int normGm = (gameMode >= 0 && gameMode <= 3) ? gameMode : GAME_MODE_UNKNOWN;
        int normKind = (targetKind >= TARGET_NONE && targetKind <= TARGET_ENTITY) ? targetKind : TARGET_NONE;
        int normFace = (targetFace >= 0 && targetFace <= 5) ? targetFace : FACE_NONE;
        ComponentInternBridge.putI64Le(dst, off, entityId);
        int p = off + 8;
        ComponentInternBridge.putI32Le(dst, p, Float.floatToRawIntBits(health));
        ComponentInternBridge.putI32Le(dst, p + 4, Float.floatToRawIntBits(maxHealth));
        ComponentInternBridge.putI32Le(dst, p + 8, Float.floatToRawIntBits(absorption));
        ComponentInternBridge.putI32Le(dst, p + 12, Math.max(0, food));
        ComponentInternBridge.putI32Le(dst, p + 16, Float.floatToRawIntBits(saturation));
        ComponentInternBridge.putI32Le(dst, p + 20, air);
        ComponentInternBridge.putI32Le(dst, p + 24, maxAir);
        ComponentInternBridge.putI32Le(dst, p + 28, Math.max(0, armor));
        ComponentInternBridge.putI64Le(dst, p + 32, Double.doubleToRawLongBits(vx));
        ComponentInternBridge.putI64Le(dst, p + 40, Double.doubleToRawLongBits(vy));
        ComponentInternBridge.putI64Le(dst, p + 48, Double.doubleToRawLongBits(vz));
        ComponentInternBridge.putI32Le(dst, p + 56, flags);
        dst[p + 60] = (byte) normGm;
        dst[p + 61] = (byte) normKind;
        dst[p + 62] = (byte) normFace;
        dst[p + 63] = 0;
        ComponentInternBridge.putI64Le(dst, p + 64, vehicleId);
        ComponentInternBridge.putI64Le(dst, p + 72, Double.doubleToRawLongBits(targetX));
        ComponentInternBridge.putI64Le(dst, p + 80, Double.doubleToRawLongBits(targetY));
        ComponentInternBridge.putI64Le(dst, p + 88, Double.doubleToRawLongBits(targetZ));
        ComponentInternBridge.putI32Le(dst, p + 96, targetBx);
        ComponentInternBridge.putI32Le(dst, p + 100, targetBy);
        ComponentInternBridge.putI32Le(dst, p + 104, targetBz);
        ComponentInternBridge.putI32Le(dst, p + 108, 0);
        ComponentInternBridge.putI64Le(dst, p + 112, targetEntityId);
        return PLAYER_VITALS_RECORD_BYTES;
    }

    /**
     * Encodes one 12-byte little-endian per-player {@code MEM1} active effects entry header
     * ({@code entity_id: u64}, {@code effect_count: u16}, {@code pad: u16}).
     *
     * @return {@link #PLAYER_EFFECTS_ENTRY_HEADER_BYTES} ({@code 12}), or {@code 0} on invalid bounds/count
     */
    public static int encodePlayerEffectsEntryHeader(byte[] dst, int off, long entityId, int effectCount) {
        if (dst == null || off < 0 || dst.length - off < PLAYER_EFFECTS_ENTRY_HEADER_BYTES
            || effectCount < 0 || effectCount > PLAYER_MAX_EFFECTS) {
            return 0;
        }
        ComponentInternBridge.putI64Le(dst, off, entityId);
        ComponentInternBridge.putU16Le(dst, off + 8, effectCount);
        ComponentInternBridge.putU16Le(dst, off + 10, 0);
        return PLAYER_EFFECTS_ENTRY_HEADER_BYTES;
    }

    /**
     * Encodes one 16-byte little-endian {@code ActiveEffect} record
     * ({@code effect_hash: u64}, {@code amplifier: u32}, {@code duration_ticks: i32}).
     * Clamps negative {@code amplifier} to {@code 0}; preserves {@code -1} for infinite duration.
     *
     * @return {@link #PLAYER_EFFECT_BYTES} ({@code 16}), or {@code 0} if {@code dst} cannot hold it
     */
    public static int encodePlayerEffect(byte[] dst, int off, long effectHash, int amplifier, int durationTicks) {
        if (dst == null || off < 0 || dst.length - off < PLAYER_EFFECT_BYTES) {
            return 0;
        }
        ComponentInternBridge.putI64Le(dst, off, effectHash);
        ComponentInternBridge.putI32Le(dst, off + 8, Math.max(0, amplifier));
        ComponentInternBridge.putI32Le(dst, off + 12, durationTicks);
        return PLAYER_EFFECT_BYTES;
    }

    /**
     * Encodes one 20-byte little-endian {@code MEM1} per-player mining entry header
     * ({@code entity_id: u64}, {@code base_eff: f32}, {@code base_speed: f32},
     * {@code override_count: u16}, {@code pad: u16}).
     *
     * @return {@link #PLAYER_MINING_ENTRY_HEADER_BYTES} ({@code 20}), or {@code 0} if invalid or too short
     */
    public static int encodePlayerMiningEntryHeader(
        byte[] dst,
        int off,
        long entityId,
        float baseEfficiency,
        float baseBreakSpeed,
        int overrideCount
    ) {
        if (dst == null || off < 0 || dst.length - off < PLAYER_MINING_ENTRY_HEADER_BYTES
            || overrideCount < 0 || overrideCount > PLAYER_TOTAL_SLOTS
            || !Float.isFinite(baseEfficiency) || !Float.isFinite(baseBreakSpeed)) {
            return 0;
        }
        ComponentInternBridge.putI64Le(dst, off, entityId);
        ComponentInternBridge.putI32Le(dst, off + 8, Float.floatToRawIntBits(baseEfficiency));
        ComponentInternBridge.putI32Le(dst, off + 12, Float.floatToRawIntBits(baseBreakSpeed));
        ComponentInternBridge.putU16Le(dst, off + 16, overrideCount);
        ComponentInternBridge.putU16Le(dst, off + 18, 0);
        return PLAYER_MINING_ENTRY_HEADER_BYTES;
    }

    /**
     * Encodes one 12-byte little-endian sparse per-slot mining attribute override
     * ({@code slot: u8}, {@code pad: 3B}, {@code mining_efficiency: f32}, {@code block_break_speed: f32}).
     *
     * @return {@link #PLAYER_MINING_SLOT_BYTES} ({@code 12}), or {@code 0} if invalid or too short
     */
    public static int encodePlayerMiningSlot(
        byte[] dst,
        int off,
        int slot,
        float miningEfficiency,
        float blockBreakSpeed
    ) {
        if (dst == null || off < 0 || dst.length - off < PLAYER_MINING_SLOT_BYTES
            || slot < 0 || slot >= PLAYER_TOTAL_SLOTS
            || !Float.isFinite(miningEfficiency) || !Float.isFinite(blockBreakSpeed)) {
            return 0;
        }
        dst[off] = (byte) slot;
        dst[off + 1] = 0;
        dst[off + 2] = 0;
        dst[off + 3] = 0;
        ComponentInternBridge.putI32Le(dst, off + 4, Float.floatToRawIntBits(miningEfficiency));
        ComponentInternBridge.putI32Le(dst, off + 8, Float.floatToRawIntBits(blockBreakSpeed));
        return PLAYER_MINING_SLOT_BYTES;
    }

    private static void setNameBytes(PlayerEntry e, String name) {
        Arrays.fill(e.name, (byte) 0);
        if (name == null || name.isEmpty()) {
            e.nameLen = 0;
            return;
        }
        String sanitized = ComponentInternBridge.hasLoneSurrogate(name) ? stripLoneSurrogates(name) : name;
        byte[] raw = sanitized.getBytes(StandardCharsets.UTF_8);
        int nlen = clampUtf8Prefix(raw, 0, raw.length);
        System.arraycopy(raw, 0, e.name, 0, nlen);
        e.nameLen = nlen;
    }

    private static String stripLoneSurrogates(String s) {
        int n = s.length();
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < n && Character.isLowSurrogate(s.charAt(i + 1))) {
                    sb.append(c).append(s.charAt(i + 1));
                    i++;
                }
            } else if (!Character.isLowSurrogate(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    static int clampUtf8Prefix(byte[] src, int off, int len) {
        int lim = len > PLAYER_NAME_MAX_BYTES ? PLAYER_NAME_MAX_BYTES : len;
        int i = 0;
        while (i < lim) {
            int b0 = src[off + i] & 0xFF;
            int need;
            if (b0 < 0x80) {
                need = 1;
            } else if (b0 >= 0xC2 && b0 <= 0xDF) {
                need = 2;
            } else if (b0 >= 0xE0 && b0 <= 0xEF) {
                need = 3;
            } else if (b0 >= 0xF0 && b0 <= 0xF4) {
                need = 4;
            } else {
                return i;
            }
            if (i + need > lim || !ComponentInternBridge.isValidUtf8(src, off + i, need)) {
                return i;
            }
            i += need;
        }
        return i;
    }

    private static boolean poseFinite(double x, double y, double z, float yaw, float pitch) {
        return Double.isFinite(x)
                && Double.isFinite(y)
                && Double.isFinite(z)
                && Float.isFinite(yaw)
                && Float.isFinite(pitch);
    }

    private static int clampSelectedSlot(int slot) {
        return Integer.compareUnsigned(slot, PLAYER_MAX_HOTBAR_SLOT) > 0 ? PLAYER_MAX_HOTBAR_SLOT : slot;
    }

    private static int clampGameMode(int mode) {
        return Integer.compareUnsigned(mode, GAME_MODE_SPECTATOR) > 0 ? GAME_MODE_SURVIVAL : mode;
    }

    private static int hashEntityId(long entityId) {
        long z = entityId;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        return (int) z;
    }

    private int findTableSlot(long entityId) {
        if (entityId == 0L) {
            return -1;
        }
        int cap = tableKey.length;
        int mask = tableMask;
        int idx = hashEntityId(entityId) & mask;
        for (int probes = 0; probes < cap; probes++) {
            if (!tableUsed[idx]) {
                return -1;
            }
            if (tableKey[idx] == entityId) {
                return idx;
            }
            idx = (idx + 1) & mask;
        }
        return -1;
    }

    private void growCapacity() {
        int oldCap = players.length;
        int newCap = Math.min(MAX_PLAYERS, oldCap * 2);
        if (newCap <= oldCap) {
            return;
        }
        PlayerEntry[] nextPlayers = Arrays.copyOf(players, newCap);
        for (int i = oldCap; i < newCap; i++) {
            nextPlayers[i] = new PlayerEntry();
        }
        int newTableCap = Integer.highestOneBit((newCap * 2) - 1) << 1;
        int newMask = newTableCap - 1;
        long[] nextKey = new long[newTableCap];
        short[] nextDense = new short[newTableCap];
        boolean[] nextUsed = new boolean[newTableCap];
        for (int i = 0; i < tableKey.length; i++) {
            if (tableUsed[i]) {
                long key = tableKey[i];
                int idx = hashEntityId(key) & newMask;
                while (nextUsed[idx]) {
                    idx = (idx + 1) & newMask;
                }
                nextUsed[idx] = true;
                nextKey[idx] = key;
                nextDense[idx] = tableDense[i];
            }
        }
        players = nextPlayers;
        tableKey = nextKey;
        tableDense = nextDense;
        tableUsed = nextUsed;
        tableMask = newMask;
    }

    private int obtainDense(long entityId) {
        int existing = findTableSlot(entityId);
        if (existing >= 0) {
            return tableDense[existing] & 0xFFFF;
        }
        if (playerCount >= MAX_PLAYERS) {
            if (droppedCount < Long.MAX_VALUE) {
                droppedCount++;
            }
            if (episodeDropped < Long.MAX_VALUE) {
                episodeDropped++;
            }
            if (!insertOverflowing) {
                insertOverflowing = true;
                HostDiagRing diag = this.diagRing;
                if (diag != null) {
                    diag.warn(
                        DIAG_PLAYER_MIRROR_FULL,
                        "PlayerInvSync full (" + playerCount + "/" + MAX_PLAYERS
                            + "); rejected player entityId=" + entityId
                            + " (inventory reads and player slot commands will fail for omitted players)"
                    );
                }
            }
            return -1;
        }
        if (playerCount >= players.length) {
            growCapacity();
        }
        int dense = playerCount++;
        int mask = tableMask;
        int idx = hashEntityId(entityId) & mask;
        while (tableUsed[idx]) {
            idx = (idx + 1) & mask;
        }
        tableUsed[idx] = true;
        tableKey[idx] = entityId;
        tableDense[idx] = (short) dense;
        PlayerEntry e = players[dense];
        e.clear();
        e.entityId = entityId;
        e.regId = ++nextRegistrationId;
        return dense;
    }

    private void removeTableSlot(int hole) {
        int mask = tableMask;
        int cur = hole;
        int next = (cur + 1) & mask;
        while (tableUsed[next]) {
            long key = tableKey[next];
            int home = hashEntityId(key) & mask;
            int distCur = (cur - home) & mask;
            int distNext = (next - home) & mask;
            if (distCur < distNext) {
                tableKey[cur] = key;
                tableDense[cur] = tableDense[next];
                cur = next;
            }
            next = (next + 1) & mask;
        }
        tableUsed[cur] = false;
        tableKey[cur] = 0L;
        tableDense[cur] = 0;
    }

    private void removeDense(int dense) {
        long victimId = players[dense].entityId;
        int ti = findTableSlot(victimId);
        if (ti >= 0) {
            removeTableSlot(ti);
        }
        playerCount--;
        int last = playerCount;
        if (dense != last) {
            PlayerEntry tmp = players[dense];
            players[dense] = players[last];
            players[last] = tmp;
            int mti = findTableSlot(players[dense].entityId);
            if (mti >= 0) {
                tableDense[mti] = (short) dense;
            }
        }
        players[last].clear();
        if (insertOverflowing && playerCount < MAX_PLAYERS) {
            long rejected = episodeDropped;
            insertOverflowing = false;
            episodeDropped = 0L;
            HostDiagRing diag = this.diagRing;
            if (diag != null) {
                diag.warn(
                    DIAG_PLAYER_MIRROR_FULL,
                    "PlayerInvSync recovered (" + playerCount + "/" + MAX_PLAYERS
                        + " players tracked, rejected=" + rejected
                        + ", totalRejected=" + droppedCount + ")"
                );
            }
        }
    }
}